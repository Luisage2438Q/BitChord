package com.music.bitchord.playback.smart

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * FreqBlog `POST /bulk` metadata provider for fast batch BPM, Camelot key, and energy lookup.
 *
 * Strict compliance with FreqBlog OpenAPI & Free-tier limits:
 * - Chunks requests to at most [MAX_BATCH_SIZE] (50) items per call.
 * - Always sends `"track"` and `"artist"` (plus `"isrc"` when available) on every item.
 * - Enforces at most [MAX_CONCURRENT_REQUESTS] (2) `/bulk` calls in flight.
 * - Honors `429` + `Retry-After` with bounded backoff and opens a circuit-breaker cooldown
 *   when monthly quota appears exhausted so Automix falls back cleanly without stalling.
 * - Never throws unhandled exceptions on timeouts, malformed JSON, or blank API keys.
 */
class FreqBlogBpmKeyProvider(
    private val apiKeyProvider: () -> String,
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val client: OkHttpClient = defaultClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
) : BpmKeyMetadataProvider {

    private val inFlightLimit = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val cooldownUntilMs = AtomicLong(0L)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    /** True while the rate-limit / quota circuit-breaker is currently open. */
    val isInCooldown: Boolean
        get() = clock() < cooldownUntilMs.get()

    override suspend fun resolveBatch(queries: List<BpmKeyQuery>): Map<String, BpmKeyMetadata> {
        if (queries.isEmpty()) return emptyMap()
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return emptyMap()
        if (isInCooldown) return emptyMap()

        // Deduplicate by trackId while preserving order, and skip items with no usable query.
        val validQueries = queries
            .distinctBy { it.trackId }
            .filter { it.trackId.isNotBlank() && (it.track.isNotBlank() || it.artist.isNotBlank()) }
        if (validQueries.isEmpty()) return emptyMap()

        val chunks = validQueries.chunked(MAX_BATCH_SIZE)
        val merged = LinkedHashMap<String, BpmKeyMetadata>(validQueries.size)

        val chunkResults = coroutineScope {
            chunks.map { chunk ->
                async(Dispatchers.IO) {
                    inFlightLimit.withPermit {
                        if (isInCooldown) {
                            emptyMap()
                        } else {
                            executeChunk(chunk, apiKey)
                        }
                    }
                }
            }.awaitAll()
        }

        for (part in chunkResults) {
            merged.putAll(part)
        }
        return merged
    }

    private suspend fun executeChunk(
        chunk: List<BpmKeyQuery>,
        apiKey: String,
    ): Map<String, BpmKeyMetadata> {
        val payload = chunk.map { q ->
            val cleanIsrc = q.isrc?.trim()?.takeIf { it.isNotEmpty() }
            BulkRequestItem(
                track = q.track.trim(),
                artist = q.artist.trim(),
                isrc = cleanIsrc,
            )
        }
        val bodyText = runCatching {
            json.encodeToString(ListSerializer(BulkRequestItem.serializer()), payload)
        }.getOrNull() ?: return emptyMap()

        var attempt = 0
        while (attempt <= MAX_429_RETRIES) {
            if (isInCooldown) return emptyMap()
            val request = Request.Builder()
                .url(endpointUrl)
                .header("X-Api-Key", apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(bodyText.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val response = try {
                withContext(Dispatchers.IO) {
                    client.newCall(request).execute()
                }
            } catch (error: Throwable) {
                AnalysisLog.warn("FreqBlog /bulk request failed", error)
                return emptyMap()
            }

            response.use { res ->
                val code = res.code
                val responseBody = runCatching { res.body?.string().orEmpty() }.getOrDefault("")

                if (code == 429) {
                    val retryAfterSec = res.header("Retry-After")?.trim()?.toLongOrNull()
                    val looksMonthlyExhausted = responseBody.contains("quota", ignoreCase = true) ||
                        responseBody.contains("monthly", ignoreCase = true) ||
                        responseBody.contains("over_limit", ignoreCase = true) ||
                        (retryAfterSec != null && retryAfterSec > MAX_RETRY_AFTER_WAIT_SEC)

                    if (looksMonthlyExhausted) {
                        val cooldownMs = retryAfterSec?.let { it * 1000L }
                            ?.coerceIn(MIN_COOLDOWN_MS, MAX_QUOTA_COOLDOWN_MS)
                            ?: QUOTA_COOLDOWN_MS
                        openCooldown(cooldownMs)
                        return emptyMap()
                    }

                    if (attempt < MAX_429_RETRIES) {
                        val waitMs = ((retryAfterSec ?: DEFAULT_429_BACKOFF_SEC) * 1000L)
                            .coerceIn(250L, MAX_RETRY_AFTER_WAIT_SEC * 1000L)
                        attempt++
                        delayFn(waitMs)
                        return@use
                    } else {
                        openCooldown(SHORT_RATE_LIMIT_COOLDOWN_MS)
                        return emptyMap()
                    }
                }

                if (code == 401 || code == 403) {
                    // Invalid or revoked API key: cool down so we don't hammer the endpoint.
                    openCooldown(QUOTA_COOLDOWN_MS)
                    return emptyMap()
                }

                if (code !in 200..299 || responseBody.isBlank()) {
                    return emptyMap()
                }

                return parseBulkResponse(chunk, responseBody)
            }
        }
        return emptyMap()
    }

    internal fun parseBulkResponse(
        chunk: List<BpmKeyQuery>,
        rawBody: String,
    ): Map<String, BpmKeyMetadata> {
        val parsed = runCatching {
            json.decodeFromString(BulkResponse.serializer(), rawBody)
        }.onFailure {
            AnalysisLog.warn("FreqBlog /bulk malformed JSON", it)
        }.getOrNull() ?: return emptyMap()

        val results = parsed.results ?: return emptyMap()
        val out = LinkedHashMap<String, BpmKeyMetadata>(results.size)
        var overLimitCount = 0

        val count = minOf(chunk.size, results.size)
        for (i in 0 until count) {
            val query = chunk[i]
            val item = results[i]

            if (item.found && item.result != null) {
                val bpm = item.result.bpm?.takeIf { it.isFinite() && it > 0f }
                val camelot = item.result.camelot?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                val energy = item.result.energy?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                if (bpm != null) {
                    out[query.trackId] = BpmKeyMetadata(
                        bpm = bpm,
                        camelotKey = camelot,
                        energy = energy,
                    )
                }
            } else {
                val status = item.backfillStatus?.lowercase()
                if (status == "unavailable" && item.terminal == true) {
                    val ttlDays = (item.retryAfterDays ?: DEFAULT_NEGATIVE_CACHE_DAYS).coerceAtLeast(1)
                    out[query.trackId] = BpmKeyMetadata(
                        bpm = null,
                        camelotKey = null,
                        energy = null,
                        retryAfterDays = ttlDays,
                        terminalUnavailable = true,
                    )
                } else if (status == "over_limit") {
                    overLimitCount++
                }
                // null, queued, processing, deferred, over_limit, invalid_no_query -> unresolved
            }
        }

        if (overLimitCount > 0 && out.isEmpty()) {
            openCooldown(QUOTA_COOLDOWN_MS)
        }

        return out
    }

    private fun openCooldown(durationMs: Long) {
        val target = clock() + durationMs
        while (true) {
            val current = cooldownUntilMs.get()
            if (current >= target) return
            if (cooldownUntilMs.compareAndSet(current, target)) return
        }
    }

    @Serializable
    private data class BulkRequestItem(
        val track: String,
        val artist: String,
        val isrc: String? = null,
    )

    @Serializable
    private data class BulkResponse(
        val results: List<BulkResultItem>? = null,
    )

    @Serializable
    private data class BulkResultItem(
        val found: Boolean = false,
        val result: BulkTrackFeatures? = null,
        @SerialName("backfill_status")
        val backfillStatus: String? = null,
        val terminal: Boolean? = null,
        @SerialName("retry_after_days")
        val retryAfterDays: Int? = null,
    )

    @Serializable
    private data class BulkTrackFeatures(
        val bpm: Float? = null,
        val camelot: String? = null,
        val energy: Float? = null,
    )

    companion object {
        const val DEFAULT_ENDPOINT_URL = "https://api.freqblog.com/bulk"
        const val MAX_BATCH_SIZE = 50
        const val MAX_CONCURRENT_REQUESTS = 2

        private const val MAX_429_RETRIES = 1
        private const val DEFAULT_429_BACKOFF_SEC = 2L
        private const val MAX_RETRY_AFTER_WAIT_SEC = 5L
        private const val DEFAULT_NEGATIVE_CACHE_DAYS = 14

        private const val MIN_COOLDOWN_MS = 60_000L
        private const val SHORT_RATE_LIMIT_COOLDOWN_MS = 2 * 60_000L
        private const val QUOTA_COOLDOWN_MS = 30 * 60_000L
        private const val MAX_QUOTA_COOLDOWN_MS = 6 * 60 * 60_000L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }
}
