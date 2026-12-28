package com.music.bitchord.playback.smart

/**
 * Input query for resolving catalog BPM, Camelot key, and energy metadata.
 */
data class BpmKeyQuery(
    val trackId: String,
    val track: String,
    val artist: String,
    val isrc: String? = null,
)

/**
 * Metadata result returned by a [BpmKeyMetadataProvider].
 *
 * When [terminalUnavailable] is true, the track should be negatively cached for
 * [retryAfterDays] days so we avoid redundant lookups.
 */
data class BpmKeyMetadata(
    val bpm: Float?,
    val camelotKey: String?,
    val energy: Float?,
    val retryAfterDays: Int? = null,
    val terminalUnavailable: Boolean = false,
) {
    val hasUsableTempo: Boolean get() = bpm != null && bpm.isFinite() && bpm > 0f
}

/**
 * Pluggable metadata provider for batch BPM / Camelot key / energy resolution.
 */
interface BpmKeyMetadataProvider {
    suspend fun resolveBatch(queries: List<BpmKeyQuery>): Map<String, BpmKeyMetadata>
}
