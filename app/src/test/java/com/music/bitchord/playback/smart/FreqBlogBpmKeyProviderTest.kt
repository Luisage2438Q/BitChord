package com.music.bitchord.playback.smart

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class FreqBlogBpmKeyProviderTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun chunksRequestsToMax50AndAlwaysSendsTrackAndArtist() = runBlocking {
        // 75 queries -> must split into 50 + 25.
        val queries = (1..75).map { idx ->
            BpmKeyQuery(
                trackId = "id-$idx",
                track = "Track $idx",
                artist = "Artist $idx",
                isrc = if (idx % 2 == 0) "USRC176078%02d".format(idx % 100) else null,
            )
        }

        fun makeResponse(count: Int): String {
            val items = (1..count).joinToString(",") {
                """{"found":true,"result":{"bpm":124.0,"camelot":"8A","energy":0.75}}"""
            }
            return """{"results":[$items]}"""
        }

        // Chunks are dispatched concurrently, so match response size to the request body.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val count = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonArray.size
                return MockResponse().setResponseCode(200).setBody(makeResponse(count))
            }
        }

        val provider = FreqBlogBpmKeyProvider(
            apiKeyProvider = { "test-api-key" },
            endpointUrl = server.url("/bulk").toString(),
        )

        val result = provider.resolveBatch(queries)
        assertEquals(75, result.size)
        assertEquals(2, server.requestCount)

        val sizes = mutableListOf<Int>()
        repeat(2) {
            val req = server.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("test-api-key", req.getHeader("X-Api-Key"))
            val arr = Json.parseToJsonElement(req.body.readUtf8()).jsonArray
            sizes.add(arr.size)
            for (el in arr) {
                val obj = el.jsonObject
                assertTrue("track must always be present", obj["track"]?.jsonPrimitive?.content?.isNotBlank() == true)
                assertTrue("artist must always be present", obj["artist"]?.jsonPrimitive?.content?.isNotBlank() == true)
            }
        }
        assertEquals(listOf(25, 50), sizes.sorted())
    }

    @Test
    fun parsesFoundUnavailableAndTransientStatusesGracefully() = runBlocking {
        val body = """
            {
              "results": [
                {"found": true, "result": {"bpm": 128.5, "camelot": "4A", "energy": 0.82}},
                {"found": false, "backfill_status": "unavailable", "terminal": true, "retry_after_days": 30},
                {"found": false, "backfill_status": "queued", "terminal": false},
                {"found": false, "backfill_status": null}
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val queries = listOf(
            BpmKeyQuery("t1", "Song 1", "Artist 1"),
            BpmKeyQuery("t2", "Song 2", "Artist 2"),
            BpmKeyQuery("t3", "Song 3", "Artist 3"),
            BpmKeyQuery("t4", "Song 4", "Artist 4"),
        )
        val provider = FreqBlogBpmKeyProvider(
            apiKeyProvider = { "test-api-key" },
            endpointUrl = server.url("/bulk").toString(),
        )

        val result = provider.resolveBatch(queries)
        val hit = result["t1"]
        assertNotNull(hit)
        assertEquals(128.5f, hit!!.bpm!!, 0.01f)
        assertEquals("4A", hit.camelotKey)
        assertEquals(0.82f, hit.energy!!, 0.01f)
        assertFalse(hit.terminalUnavailable)

        val unavailable = result["t2"]
        assertNotNull(unavailable)
        assertTrue(unavailable!!.terminalUnavailable)
        assertEquals(30, unavailable.retryAfterDays)
        assertNull(unavailable.bpm)

        assertNull("queued should be treated as unresolved", result["t3"])
        assertNull("null status should be treated as unresolved", result["t4"])
    }

    @Test
    fun honors429RetryAfterAndOpensQuotaCircuitBreaker() = runBlocking {
        var nowMs = 1_000_000L
        val delays = mutableListOf<Long>()

        // 1. Short Retry-After (1s) -> retries once and succeeds.
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "1"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"results":[{"found":true,"result":{"bpm":120.0,"camelot":"9B","energy":0.6}}]}"""),
        )

        val provider = FreqBlogBpmKeyProvider(
            apiKeyProvider = { "test-api-key" },
            endpointUrl = server.url("/bulk").toString(),
            clock = { nowMs },
            delayFn = { ms ->
                delays.add(ms)
                nowMs += ms
            },
        )

        val first = provider.resolveBatch(listOf(BpmKeyQuery("t1", "Song 1", "Artist 1")))
        assertEquals(1, first.size)
        assertEquals(listOf(1_000L), delays)
        assertFalse(provider.isInCooldown)

        // 2. Monthly quota exhausted 429 -> opens cooldown circuit-breaker; subsequent call skips network.
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "3600")
                .setBody("""{"error":"monthly quota exceeded"}"""),
        )
        val exhausted = provider.resolveBatch(listOf(BpmKeyQuery("t2", "Song 2", "Artist 2")))
        assertTrue(exhausted.isEmpty())
        assertTrue(provider.isInCooldown)

        val countBeforeSkip = server.requestCount
        val skipped = provider.resolveBatch(listOf(BpmKeyQuery("t3", "Song 3", "Artist 3")))
        assertTrue(skipped.isEmpty())
        assertEquals("Cooldown must skip network requests", countBeforeSkip, server.requestCount)
    }

    @Test
    fun blankApiKeyReturnsEmptyWithoutNetworkCalls() = runBlocking {
        val provider = FreqBlogBpmKeyProvider(
            apiKeyProvider = { "   " },
            endpointUrl = server.url("/bulk").toString(),
        )
        val result = provider.resolveBatch(listOf(BpmKeyQuery("t1", "Song 1", "Artist 1")))
        assertTrue(result.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun analysisStoreSupportsNormalizedFallbackAndNegativeCacheTtl() {
        val dir = Files.createTempDirectory("analysis-store-test").toFile()
        try {
            val store = AnalysisStore { dir }
            val metaAnalysis = TrackAnalysis(
                status = TrackAnalysis.STATUS_READY,
                trackId = "yt-aac-id",
                bpm = 126.0,
                key = "4A",
                keyConfidence = 0.85,
                source = TrackAnalysis.SOURCE_METADATA,
            )
            store.save(
                trackId = "yt-aac-id",
                analysis = metaAnalysis,
                isrc = "USRC17607839",
                artist = "Daft Punk",
                title = "Around the World",
            )

            // Different trackId (e.g. quality upgrade AAC -> FLAC) hits via ISRC and normalized artist+title.
            val batch = store.loadBatch(
                listOf(
                    CacheLookupRequest(
                        trackId = "flac-upgrade-id",
                        title = "Around the World",
                        artist = "Daft Punk",
                        isrc = "USRC17607839",
                    ),
                ),
            )
            val hit = batch["flac-upgrade-id"]?.analysis
            assertNotNull(hit)
            assertEquals(126.0, hit!!.bpm, 0.01)
            assertEquals("4A", hit.key)
            assertTrue(hit.isMetadataOnly)

            // Negative cache honors TTL.
            val now = 10_000_000L
            val missingReq = CacheLookupRequest(trackId = "rare-id", title = "Obscure Track", artist = "Unknown")
            store.saveNegativeCache(missingReq, retryAfterDays = 7, nowMs = now)
            val negHit = store.loadBatch(listOf(missingReq), nowMs = now + 1_000L)["rare-id"]
            assertTrue(negHit?.isNegativelyCached == true)
            assertNull(negHit?.analysis)

            // Expired negative cache returns empty.
            val expiredHit = store.loadBatch(listOf(missingReq), nowMs = now + 8L * 86_400_000L)["rare-id"]
            assertNull(expiredHit)
        } finally {
            dir.deleteRecursively()
        }
    }
}
