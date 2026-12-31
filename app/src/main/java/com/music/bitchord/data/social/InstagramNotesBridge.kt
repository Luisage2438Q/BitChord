package com.music.bitchord.data.social

import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Experimental webhook bridge that sends BitGuapito's currently playing track
 * to a user-configured server (e.g. a local PC or cloud endpoint that mirrors
 * playback into Spotify API for Instagram Notes).
 *
 * Completely non-blocking and silent on failure so playback is never affected.
 */
object InstagramNotesBridge {
    private const val TAG = "InstagramNotesBridge"
    private const val TIMEOUT_SECONDS = 5L
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastSignature: String? = null

    /** Normalizes and validates a user-supplied HTTP(S) endpoint URL. */
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            trimmed
        } else {
            null
        }
    }

    /** Sends the current track state to the configured bridge server in the background. */
    fun sendNowPlaying(
        song: Song,
        positionMs: Long,
        durationMs: Long?,
        isPlaying: Boolean,
    ) {
        if (!AppSettings.instagramNotesBridgeEnabled.value) return
        val url = normalizeUrl(AppSettings.instagramNotesBridgeServerUrl.value) ?: return
        val token = AppSettings.instagramNotesBridgeToken.value.trim()
        val signature = "${song.title}|${song.artist}|$isPlaying"
        if (signature == lastSignature) return
        lastSignature = signature

        val payload = JSONObject().apply {
            put("source", "bitguapito")
            put("event", "now_playing")
            put("title", song.title)
            put("artist", song.artist)
            put("album", song.album ?: "")
            put("durationMs", durationMs ?: 0L)
            put("positionMs", positionMs.coerceAtLeast(0L))
            put("isPlaying", isPlaying)
            put("timestampMs", System.currentTimeMillis())
        }

        scope.launch {
            postJson(url, token, payload).onFailure { error ->
                Log.d(TAG, "Bridge sync skipped: ${error.message}")
            }
        }
    }

    /** Sends a lightweight test ping so the user can verify their server URL from Settings. */
    suspend fun testConnection(rawUrl: String, rawToken: String): Result<Int> = withContext(Dispatchers.IO) {
        val url = normalizeUrl(rawUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("URL inválida (usa http:// o https://)"))
        val payload = JSONObject().apply {
            put("source", "bitguapito")
            put("event", "ping")
            put("timestampMs", System.currentTimeMillis())
        }
        postJson(url, rawToken.trim(), payload)
    }

    private fun postJson(url: String, token: String, payload: JSONObject): Result<Int> = runCatching {
        val client = Http.client.newBuilder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        val builder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (token.isNotEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                error("HTTP ${response.code}")
            }
            response.code
        }
    }
}
