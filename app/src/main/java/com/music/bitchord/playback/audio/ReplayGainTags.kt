package com.music.bitchord.playback.audio

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight reader for `REPLAYGAIN_TRACK_GAIN` tags embedded in local FLAC
 * Vorbis Comment metadata blocks. Zero external dependencies.
 *
 * Results are cached by file path so the audio thread never touches disk.
 */
object ReplayGainTags {
    private const val FLAC_MAGIC = 0x664C6143 // "fLaC"
    private const val BLOCK_TYPE_VORBIS_COMMENT = 4
    private const val MAX_COMMENT_LENGTH = 1024 * 1024
    private const val KEY_TRACK_GAIN = "REPLAYGAIN_TRACK_GAIN="

    private val cache = ConcurrentHashMap<String, Float>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** Returns the cached ReplayGain track gain in dB for [key], or null if unknown/absent. */
    fun cachedGainDbFor(key: String?): Float? {
        if (key.isNullOrBlank()) return null
        return cache[key]
    }

    /**
     * Parses `REPLAYGAIN_TRACK_GAIN` from a local FLAC file at [filePath] and
     * caches the result under [cacheKey] (defaults to [filePath]).
     * Safe to call from a background/IO thread.
     */
    fun preload(filePath: String?, cacheKey: String? = filePath): Float? {
        if (filePath.isNullOrBlank() || cacheKey.isNullOrBlank()) return null
        cache[cacheKey]?.let { return it }
        if (missing.contains(cacheKey)) return null

        val path = filePath.removePrefix("file://")
        val file = File(path)
        if (!file.isFile || !file.name.endsWith(".flac", ignoreCase = true)) {
            missing.add(cacheKey)
            return null
        }

        val parsed = runCatching { readFlacTrackGainDb(file) }.getOrNull()
        if (parsed != null) {
            cache[cacheKey] = parsed
        } else {
            missing.add(cacheKey)
        }
        return parsed
    }

    /** Parses the `REPLAYGAIN_TRACK_GAIN` value string (e.g. `"-4.23 dB"` or `"+1.5"`). */
    internal fun parseGainDb(raw: String): Float? {
        val cleaned = raw.trim()
            .removeSuffix("dB")
            .removeSuffix("db")
            .removeSuffix("DB")
            .trim()
            .replace(',', '.')
        val value = cleaned.toFloatOrNull() ?: return null
        return if (value.isFinite()) value else null
    }

    private fun readFlacTrackGainDb(file: File): Float? = RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 8) return null
        val magic = raf.readInt()
        if (magic != FLAC_MAGIC) return null

        while (raf.filePointer + 4 <= raf.length()) {
            val header = raf.readInt()
            val isLast = (header ushr 31) != 0
            val blockType = (header ushr 24) and 0x7F
            val length = header and 0x00FFFFFF

            if (blockType == BLOCK_TYPE_VORBIS_COMMENT && length in 8..MAX_COMMENT_LENGTH) {
                val payload = ByteArray(length)
                raf.readFully(payload)
                return parseVorbisCommentGain(payload)
            }

            if (isLast) break
            val nextPos = raf.filePointer + length
            if (nextPos > raf.length()) break
            raf.seek(nextPos)
        }
        null
    }

    private fun parseVorbisCommentGain(bytes: ByteArray): Float? {
        var offset = 0
        if (offset + 4 > bytes.size) return null
        val vendorLen = readLeInt(bytes, offset)
        offset += 4
        if (vendorLen < 0 || offset + vendorLen + 4 > bytes.size) return null
        offset += vendorLen

        val count = readLeInt(bytes, offset)
        offset += 4
        if (count < 0) return null

        for (i in 0 until count) {
            if (offset + 4 > bytes.size) break
            val entryLen = readLeInt(bytes, offset)
            offset += 4
            if (entryLen < 0 || offset + entryLen > bytes.size) break
            val entry = String(bytes, offset, entryLen, Charsets.UTF_8)
            offset += entryLen
            if (entry.startsWith(KEY_TRACK_GAIN, ignoreCase = true)) {
                return parseGainDb(entry.substring(KEY_TRACK_GAIN.length))
            }
        }
        return null
    }

    private fun readLeInt(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
}
