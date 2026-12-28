package com.music.bitchord.playback.smart

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Analysis results kept on disk, so a track is measured once and stays measured.
 *
 * ## Why this exists
 *
 * Analysis was in memory only, which meant every app start threw away
 * everything and every track had to earn its result again — from audio that may
 * no longer be on disk to earn it from. Two things conspire against re-earning
 * it:
 *
 *  - The analyzer needs a track's opening, contiguously, and the cache evicts
 *    openings first because they are read once and never touched again. See
 *    [com.music.bitchord.playback.DynamicLruCacheEvictor], which now holds them
 *    back — but only within a budget, and only for tracks played recently.
 *  - Even with the bytes present, analysis costs a decode plus two model
 *    inferences, several seconds, and it has to finish *before* the transition
 *    that wants it. Losing that work to a restart means the next few
 *    transitions after every launch are plain crossfades.
 *
 * Neither applies to a result already computed. The audio is a means to the
 * numbers, and the numbers are small.
 *
 * ## Shape
 *
 * One file per track, named by cache key rather than written into a single
 * index, so a write cannot corrupt anything but its own entry and a prune is a
 * file delete. Coordinates are seconds on the track's own timeline, which are
 * identical across renditions of the same recording — the whole reason an
 * analysis is worth keeping in the first place.
 *
 * Only fields the planner reads are stored, and the curves are rounded to
 * milliseconds: they are the bulk of the payload and nothing downstream can
 * tell the difference.
 */
class AnalysisStore(
    /**
     * Where analyses are kept, resolved lazily.
     *
     * A directory rather than a platform handle: on Android this used to be a
     * [android.content.Context], resolved late because the playback service
     * builds its analyzer before it has a base context. The desktop has no such
     * problem and no such type, so both now pass a directory and the laziness
     * stays where it was.
     */
    private val directoryOf: () -> java.io.File,
) {

    /**
     * Resolved on first use, not at construction. [TrackAnalyzer] is a field
     * initializer on the playback service, which runs before the service has a
     * base context attached — asking for [Context.getFilesDir] there returns
     * null and takes the whole process down before it can start.
     */
    private val directory by lazy { File(directoryOf(), DIRECTORY) }

    /**
     * Track ids known to have no file, so a track analysed in neither this
     * session nor a previous one does not hit the filesystem on every tick.
     * Only ever grows within a session, and a write clears the entry.
     */
    private val known = ConcurrentHashMap<String, Boolean>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Reads [trackId]'s stored analysis, or null when there isn't one. */
    fun load(trackId: String): TrackAnalysis? = loadByCacheKey(trackId, trackId)?.analysis

    /**
     * Batch lookup across memory/disk cache using fallback keys:
     * `ISRC -> normalized artist+title -> trackId`.
     *
     * Prefers a full `"local"` analysis over a `"metadata"` analysis if both exist,
     * and reports active negative-cache markers (`unavailableUntilMs > nowMs`).
     */
    fun loadBatch(
        requests: List<CacheLookupRequest>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, CacheLookupResult> {
        if (requests.isEmpty()) return emptyMap()
        val out = HashMap<String, CacheLookupResult>(requests.size)
        for (req in requests) {
            if (req.trackId.isBlank() || out.containsKey(req.trackId)) continue
            val keys = lookupKeysFor(req)
            var bestAnalysis: TrackAnalysis? = null
            var negativelyCached = false
            for (key in keys) {
                val entry = loadByCacheKey(key, req.trackId, nowMs) ?: continue
                if (entry.analysis != null && entry.analysis.isUsable) {
                    if (bestAnalysis == null || (bestAnalysis.isMetadataOnly && !entry.analysis.isMetadataOnly)) {
                        bestAnalysis = entry.analysis
                    }
                    if (!bestAnalysis.isMetadataOnly) break
                }
                if (entry.isNegativelyCached) {
                    negativelyCached = true
                }
            }
            if (bestAnalysis != null) {
                out[req.trackId] = CacheLookupResult(analysis = bestAnalysis, isNegativelyCached = false)
            } else if (negativelyCached) {
                out[req.trackId] = CacheLookupResult(analysis = null, isNegativelyCached = true)
            }
        }
        return out
    }

    private fun loadByCacheKey(
        cacheKey: String,
        targetTrackId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CacheLookupResult? {
        if (cacheKey.isBlank()) return null
        if (known[cacheKey] == false) return null
        val file = File(directory, fileNameFor(cacheKey))
        if (!file.exists()) {
            known[cacheKey] = false
            return null
        }
        return runCatching {
            val stored = json.decodeFromString(Stored.serializer(), file.readText())
            // An entry from an older build may hold numbers computed a different
            // way, and a wrong beat grid is worse than none — so it is dropped
            // and re-earned rather than migrated.
            require(stored.version == SCHEMA_VERSION) { "schema ${stored.version}" }
            if (stored.bpm > 0.0) {
                CacheLookupResult(analysis = stored.toAnalysis(targetTrackId), isNegativelyCached = false)
            } else if (stored.unavailableUntilMs > nowMs) {
                CacheLookupResult(analysis = null, isNegativelyCached = true)
            } else {
                // Expired negative-cache entry: delete quietly so caller can retry.
                file.delete()
                known[cacheKey] = false
                null
            }
        }
            .onFailure {
                // A half-written or outdated file is worth exactly nothing and
                // costs a re-analysis to replace, so it goes rather than being
                // returned as a partly-filled result.
                AnalysisLog.warn("Discarding unreadable analysis for $cacheKey", it)
                file.delete()
                known[cacheKey] = false
            }
            .getOrNull()
    }

    /**
     * Stores [analysis]. Silently does nothing for a result with no usable
     * tempo: a failure is cheap to rediscover and worth rediscovering, since
     * the reason for it is usually missing bytes rather than the track itself.
     *
     * Never overwrites an existing full `"local"` analysis with a `"metadata"` one.
     */
    fun save(
        trackId: String,
        analysis: TrackAnalysis,
        isrc: String? = null,
        artist: String? = null,
        title: String? = null,
    ) {
        if (trackId.isBlank() || !analysis.isUsable) return
        val stored = Stored.of(analysis)
        val keys = buildList {
            add(trackId)
            isrcKey(isrc)?.let(::add)
            normalizedTrackKey(artist, title)?.let(::add)
        }.distinct()
        for (key in keys) {
            if (analysis.isMetadataOnly) {
                val existing = loadByCacheKey(key, trackId)?.analysis
                if (existing != null && existing.isUsable && !existing.isMetadataOnly) continue
            }
            writeStored(key, stored)
        }
        prune()
    }

    /**
     * Records a negative-cache expiration (`unavailableUntilMs`) when a metadata provider
     * marks a track as terminally unavailable with `retry_after_days`.
     */
    fun saveNegativeCache(
        request: CacheLookupRequest,
        retryAfterDays: Int,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (retryAfterDays <= 0) return
        val untilMs = nowMs + retryAfterDays.toLong() * MILLIS_PER_DAY
        val marker = Stored(
            version = SCHEMA_VERSION,
            source = TrackAnalysis.SOURCE_METADATA,
            unavailableUntilMs = untilMs,
        )
        val keys = lookupKeysFor(request)
        for (key in keys) {
            // Never overwrite an already usable analysis with a negative-cache marker.
            val existing = loadByCacheKey(key, request.trackId, nowMs)?.analysis
            if (existing != null && existing.isUsable) continue
            writeStored(key, marker)
        }
        prune()
    }

    private fun writeStored(cacheKey: String, stored: Stored) {
        runCatching {
            directory.mkdirs()
            val file = File(directory, fileNameFor(cacheKey))
            // Written aside and moved into place, so a kill mid-write leaves the old entry
            // rather than a truncated one.
            val temporary = File(directory, file.name + ".tmp")
            try {
                temporary.writeText(json.encodeToString(Stored.serializer(), stored))
                moveInto(temporary, file)
            } finally {
                // A no-op once the move has taken it.
                temporary.delete()
            }
            known[cacheKey] = true
        }.onFailure { AnalysisLog.warn("Could not store analysis for $cacheKey", it) }
    }

    /**
     * Atomic where the filesystem allows it, replacing where it does not.
     *
     * Not `File.renameTo`: on Windows that fails outright when the destination exists, so
     * re-analysing a track would quietly leave the old entry in place.
     */
    private fun moveInto(temporary: File, file: File) {
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Keeps the directory under [MAX_ENTRIES], oldest first.
     *
     * Cheap because it only lists when the count is plausibly over — a
     * directory listing per save would otherwise be a filesystem walk on every
     * analysis.
     */
    private fun prune() {
        val files = directory.listFiles() ?: return
        if (files.size <= MAX_ENTRIES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_ENTRIES)
            .forEach { it.delete() }
    }

    /** Hashed rather than used raw: a track id is not guaranteed to be a legal filename. */
    private fun fileNameFor(trackId: String): String = "${trackId.hashCode().toUInt()}_${trackId.length}.json"

    /**
     * The persisted subset, kept separate from [TrackAnalysis] so that adding a
     * field to the in-memory type is not silently a schema change.
     *
     * [version] is checked on read through [ignoreUnknownKeys] plus an explicit
     * comparison: an entry written by an older build may hold numbers computed a
     * different way, and a wrong beat grid is worse than no beat grid.
     */
    @Serializable
    private data class Stored(
        val version: Int = SCHEMA_VERSION,
        val duration: Double = 0.0,
        val bpm: Double = 0.0,
        val beatInterval: Double = 0.0,
        val beatConfidence: Double = 0.0,
        val firstBeat: Double = 0.0,
        val downbeats: List<Double> = emptyList(),
        val phraseBoundaries: List<Double> = emptyList(),
        val key: String = "",
        val keyConfidence: Double = 0.0,
        val audibleStartTime: Double? = null,
        val pickupTime: Double? = null,
        val introEndTime: Double = 0.0,
        val outroStartTime: Double = 0.0,
        val contentEndTime: Double = 0.0,
        val mixInTime: Double = 0.0,
        val mixOutTime: Double = 0.0,
        val mixInCandidates: List<StoredCue> = emptyList(),
        val mixOutCandidates: List<StoredCue> = emptyList(),
        val energyCurve: List<StoredEnergy> = emptyList(),
        val lowEnergyCurve: List<StoredEnergy> = emptyList(),
        val vocalActivityMask: List<Double> = emptyList(),
        val vocalProbability: Double = 0.0,
        val headBeats: StoredBeats? = null,
        val tailBeats: StoredBeats? = null,
        val vocalWindows: List<StoredCurve> = emptyList(),
        val levelWindows: List<StoredCurve> = emptyList(),
        val source: String = TrackAnalysis.SOURCE_LOCAL,
        val unavailableUntilMs: Long = 0L,
    ) {
        fun toAnalysis(trackId: String) = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = duration,
            bpm = bpm,
            beatInterval = beatInterval,
            beatConfidence = beatConfidence,
            firstBeat = firstBeat,
            downbeats = downbeats,
            phraseBoundaries = phraseBoundaries,
            key = key,
            keyConfidence = keyConfidence,
            audibleStartTime = audibleStartTime,
            pickupTime = pickupTime,
            introEndTime = introEndTime,
            outroStartTime = outroStartTime,
            contentEndTime = contentEndTime,
            mixInTime = mixInTime,
            mixOutTime = mixOutTime,
            mixInCandidates = mixInCandidates.map { it.toCue() },
            mixOutCandidates = mixOutCandidates.map { it.toCue() },
            energyCurve = energyCurve.map { it.toSample() },
            lowEnergyCurve = lowEnergyCurve.map { it.toSample() },
            vocalActivityMask = vocalActivityMask,
            vocalProbability = vocalProbability,
            headBeats = headBeats?.toSide(),
            tailBeats = tailBeats?.toSide(),
            vocalWindows = vocalWindows.map { it.toWindow() },
            levelWindows = levelWindows.map { it.toWindow() },
            source = source,
        )

        companion object {
            fun of(analysis: TrackAnalysis) = Stored(
                duration = analysis.duration,
                bpm = analysis.bpm,
                beatInterval = analysis.beatInterval,
                beatConfidence = analysis.beatConfidence,
                firstBeat = analysis.firstBeat,
                downbeats = analysis.downbeats.map(::round),
                phraseBoundaries = analysis.phraseBoundaries.map(::round),
                key = analysis.key,
                keyConfidence = analysis.keyConfidence,
                audibleStartTime = analysis.audibleStartTime,
                pickupTime = analysis.pickupTime,
                introEndTime = analysis.introEndTime,
                outroStartTime = analysis.outroStartTime,
                contentEndTime = analysis.contentEndTime,
                mixInTime = analysis.mixInTime,
                mixOutTime = analysis.mixOutTime,
                mixInCandidates = analysis.mixInCandidates.map(StoredCue::of),
                mixOutCandidates = analysis.mixOutCandidates.map(StoredCue::of),
                energyCurve = analysis.energyCurve.map(StoredEnergy::of),
                lowEnergyCurve = analysis.lowEnergyCurve.map(StoredEnergy::of),
                vocalActivityMask = analysis.vocalActivityMask.map(::round),
                vocalProbability = analysis.vocalProbability,
                headBeats = analysis.headBeats?.let(StoredBeats::of),
                tailBeats = analysis.tailBeats?.let(StoredBeats::of),
                vocalWindows = analysis.vocalWindows.map(StoredCurve::of),
                levelWindows = analysis.levelWindows.map(StoredCurve::of),
                source = analysis.source,
            )
        }
    }

    @Serializable
    private data class StoredCue(val time: Double, val score: Double, val type: String) {
        fun toCue() = MixCandidate(time = time, score = score, type = type)

        companion object {
            fun of(cue: MixCandidate) = StoredCue(round(cue.time), round(cue.score), cue.type)
        }
    }

    @Serializable
    private data class StoredBeats(
        val beats: List<Double>,
        val downbeats: List<Double>,
        val bpm: Double,
        val confidence: Double,
    ) {
        fun toSide() = BeatSide(beats, downbeats, bpm, confidence)

        companion object {
            fun of(side: BeatSide) = StoredBeats(
                side.beats.map(::round),
                side.downbeats.map(::round),
                side.bpm,
                round(side.confidence),
            )
        }
    }

    /**
     * Values in hundredths, clamped to 0..1: the mask is a soft estimate and the
     * level is only ever compared with itself, and this keeps a window to a few
     * kilobytes.
     */
    @Serializable
    private data class StoredCurve(val startTime: Double, val frameRate: Double, val values: List<Int>) {
        fun toWindow() = CurveWindow(startTime, frameRate, FloatArray(values.size) { values[it] / 100f })

        companion object {
            fun of(window: CurveWindow) = StoredCurve(
                round(window.startTime),
                window.frameRate,
                window.values.map { (it.coerceIn(0f, 1f) * 100).roundToInt() },
            )
        }
    }

    @Serializable
    private data class StoredEnergy(val time: Double, val energy: Double) {
        fun toSample() = EnergySample(time = time, energy = energy)

        companion object {
            fun of(sample: EnergySample) = StoredEnergy(round(sample.time), round(sample.energy))
        }
    }

    companion object {
        private const val DIRECTORY = "smart_analysis"

        /**
         * Bump whenever a stored number starts being computed differently.
         * Entries from an older schema are ignored rather than migrated: a
         * re-analysis costs seconds, and a beat grid interpreted under the wrong
         * assumptions is silently wrong for the life of the file.
         */
        private const val SCHEMA_VERSION = 3

        /** A few thousand tracks' worth, at tens of kilobytes each. */
        private const val MAX_ENTRIES = 2_000

        private const val MILLIS_PER_DAY = 86_400_000L

        /** Milliseconds is finer than anything downstream distinguishes. */
        private fun round(value: Double): Double =
            if (value.isFinite()) Math.round(value * 1000.0) / 1000.0 else 0.0

        /** Fallback key order: ISRC -> normalized artist+title -> trackId. */
        internal fun lookupKeysFor(req: CacheLookupRequest): List<String> = buildList(3) {
            isrcKey(req.isrc)?.let(::add)
            normalizedTrackKey(req.artist, req.title)?.let(::add)
            if (req.trackId.isNotBlank()) add(req.trackId)
        }.distinct()

        internal fun isrcKey(isrc: String?): String? {
            val cleaned = isrc?.trim()?.uppercase()?.filter { it.isLetterOrDigit() }
            return if (!cleaned.isNullOrEmpty() && cleaned.length == 12) "isrc:$cleaned" else null
        }

        internal fun normalizedTrackKey(artist: String?, title: String?): String? {
            val a = normalizeToken(artist)
            val t = normalizeToken(title)
            if (a.isEmpty() || t.isEmpty()) return null
            return "meta:$a|$t"
        }

        private fun normalizeToken(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val nfd = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
            val sb = StringBuilder(nfd.length)
            var lastSpace = true
            for (ch in nfd) {
                if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
                val lower = ch.lowercaseChar()
                if (lower.isLetterOrDigit()) {
                    sb.append(lower)
                    lastSpace = false
                } else if (!lastSpace) {
                    sb.append(' ')
                    lastSpace = true
                }
            }
            return sb.toString().trim()
        }
    }
}

data class CacheLookupRequest(
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val isrc: String? = null,
)

data class CacheLookupResult(
    val analysis: TrackAnalysis?,
    val isNegativelyCached: Boolean = false,
)
