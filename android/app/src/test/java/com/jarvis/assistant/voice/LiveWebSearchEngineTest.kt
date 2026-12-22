package com.jarvis.assistant.voice

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic verification for Phase 2 + Enhancement 2:
 * - Strict `isEnabled = false` gate with zero HTTP calls and zero cache hits
 * - Fast offline pre-check (`NetworkOffline`) with zero OkHttp traffic
 * - Clean Gemini Flash REST payload: ONLY `contents` + `"tools": [{"googleSearch": {}}]`,
 *   ZERO `functionDeclarations`, ZERO `responseMimeType`, ZERO deprecated `googleSearchRetrieval`
 * - `depth = QUICK | DEEP` prompt differentiation and separate cache buckets
 * - 5-minute TTL + 20-entry LRU cache (injectable clock, zero Thread.sleep)
 * - Grounding chunks parsing + URL deduplication
 * - Single retry on HTTP 503, plus exact classification for 401/429/empty
 * - Non-interrupting mid-call Live `clientContent` status update (zero duplicate `setup`)
 */
class LiveWebSearchEngineTest {

    private lateinit var server: MockWebServer
    private val validTestApiKey = "AIzaSyTestKeyForMockWebServer1234567890"
    private val fakeClockMs = AtomicLong(1_765_400_000_000L)
    private val fakeOnline = AtomicBoolean(true)

    @Before
    fun setUp() {
        LiveWebSearchEngine.resetLastResultCode()
        server = MockWebServer()
        server.start()
        fakeClockMs.set(1_765_400_000_000L)
        fakeOnline.set(true)
    }

    @After
    fun tearDown() {
        LiveWebSearchEngine.resetLastResultCode()
        server.shutdown()
    }

    private fun newEngine(
        models: List<String> = listOf("gemini-3.8-flash"),
        maxCacheEntries: Int = 20,
        cacheTtlMs: Long = LiveWebSearchEngine.DEFAULT_CACHE_TTL_MS
    ): LiveWebSearchEngine {
        val fastClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .build()
        return LiveWebSearchEngine(
            appContext = null,
            baseUrl = server.url("/").toString().trimEnd('/'),
            models = models,
            retryDelayMs = 0L,
            cacheTtlMs = cacheTtlMs,
            maxCacheEntries = maxCacheEntries,
            nowMsProvider = { fakeClockMs.get() },
            zoneIdProvider = { ZoneId.of("Asia/Kolkata") },
            connectivityChecker = { fakeOnline.get() },
            okHttpClient = fastClient
        )
    }

    private fun groundedResponseJson(
        text: String,
        vararg sources: Pair<String, String>,
        queries: List<String> = emptyList()
    ): String {
        val chunks = sources.joinToString(",") { (title, url) ->
            """{"web":{"title":"$title","uri":"$url"}}"""
        }
        val queryJson = queries.joinToString(",") { q -> "\"$q\"" }
        return """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [{"text": "$text"}]
                  },
                  "groundingMetadata": {
                    "webSearchQueries": [$queryJson],
                    "groundingChunks": [$chunks]
                  }
                }
              ]
            }
        """.trimIndent()
    }

    @Test
    fun disabledInSettings_blocksImmediatelyWithZeroHttpTraffic() = runBlocking {
        val engine = newEngine()
        val result = engine.search(
            query = "IPL score today",
            apiKey = validTestApiKey,
            isEnabled = false
        )
        assertTrue(result is SearchResult.DisabledInSettings)
        assertEquals(0, server.requestCount)
        assertEquals("DISABLED_IN_SETTINGS", LiveWebSearchEngine.lastResultCode.value)
        assertFalse(result.toToolJson("IPL score today").optBoolean("ok", true))
    }

    @Test
    fun offlinePreCheck_failsFastWithZeroHttpRequests() = runBlocking {
        fakeOnline.set(false)
        val engine = newEngine()

        val result = engine.search(
            query = "Kolkata weather today",
            apiKey = validTestApiKey,
            isEnabled = true
        )
        assertTrue(result is SearchResult.NetworkOffline)
        assertEquals(0, server.requestCount)
        assertEquals("NETWORK_OFFLINE", LiveWebSearchEngine.lastResultCode.value)
    }

    @Test
    fun groundedSearch_sendsCleanGoogleSearchOnlyPayloadAndDeduplicatesSources() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    groundedResponseJson(
                        "Kolkata is 29C and partly cloudy today.",
                        "IMD Weather" to "https://mausam.imd.gov.in/kolkata",
                        "IMD Duplicate" to "https://mausam.imd.gov.in/kolkata",
                        "AccuWeather" to "https://accuweather.com/kolkata",
                        queries = listOf("Kolkata weather today", "Kolkata weather today", "Kolkata humidity")
                    )
                )
        )
        val engine = newEngine()
        val result = engine.search(
            query = "Kolkata weather",
            apiKey = validTestApiKey,
            isEnabled = true,
            locationHint = "Kolkata, India",
            depth = SearchDepth.QUICK
        )

        assertTrue("Expected Success, got $result", result is SearchResult.Success)
        val success = result as SearchResult.Success
        assertFalse(success.fromCache)
        assertEquals(SearchDepth.QUICK, success.depth)
        assertEquals("Kolkata is 29C and partly cloudy today.", success.summary)
        assertEquals(2, success.sources.size)
        assertEquals(listOf("Kolkata weather today", "Kolkata humidity"), success.webSearchQueries)
        assertEquals("https://mausam.imd.gov.in/kolkata", success.sources[0].url)
        assertEquals("https://accuweather.com/kolkata", success.sources[1].url)
        assertEquals(2, success.toToolJson("Kolkata weather").getJSONArray("webSearchQueries").length())
        assertEquals("SUCCESS", LiveWebSearchEngine.lastResultCode.value)

        // Inspect exact HTTP payload sent to Gemini Flash
        val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertTrue(recorded.path!!.contains("/v1beta/models/gemini-3.8-flash:generateContent"))
        val bodyJson = JSONObject(recorded.body.readUtf8())
        assertTrue(bodyJson.has("contents"))
        assertTrue(bodyJson.has("tools"))
        assertFalse("Must NOT include generationConfig/responseMimeType", bodyJson.has("generationConfig"))

        val tools = bodyJson.getJSONArray("tools")
        assertEquals(1, tools.length())
        val toolObj = tools.getJSONObject(0)
        assertTrue("Must declare googleSearch", toolObj.has("googleSearch"))
        assertFalse("Must NOT mix functionDeclarations", toolObj.has("functionDeclarations"))
        assertFalse("Must NOT use deprecated googleSearchRetrieval", toolObj.has("googleSearchRetrieval"))

        val promptText = bodyJson.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue("Text location_hint should be passed", promptText.contains("Location context: Kolkata, India"))
        assertTrue("Quick depth should request concise spoken answer", promptText.contains("spoken-ready"))
    }

    @Test
    fun cache_hitsWithinTtlSeparatesQuickVsDeepExpiresAfter5MinAndCapsAt20Lru() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Quick gold price 78k")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Deep gold price analysis")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Fresh gold price after TTL")))

        val engine = newEngine(maxCacheEntries = 20, cacheTtlMs = 5 * 60 * 1000L)

        // 1. First QUICK query hits network
        val r1 = engine.search("  Gold  Price  Today ", validTestApiKey, true, depth = SearchDepth.QUICK)
        assertTrue(r1 is SearchResult.Success && !r1.fromCache)
        assertEquals(1, server.requestCount)

        // 2. Normalized repeat QUICK query hits cache with zero extra HTTP call
        fakeClockMs.addAndGet(60_000L)
        val r2 = engine.search("gold price today", validTestApiKey, true, depth = SearchDepth.QUICK)
        assertTrue(r2 is SearchResult.Success && r2.fromCache)
        assertEquals("Quick gold price 78k", (r2 as SearchResult.Success).summary)
        assertEquals(1, server.requestCount)
        assertEquals("SUCCESS_CACHE", LiveWebSearchEngine.lastResultCode.value)

        // 3. Same query with DEEP depth uses separate cache bucket and requests thorough summary
        val rDeep = engine.search("gold price today", validTestApiKey, true, depth = SearchDepth.DEEP)
        assertTrue(rDeep is SearchResult.Success && !rDeep.fromCache && rDeep.depth == SearchDepth.DEEP)
        assertEquals(2, server.requestCount)
        val deepReqBody = server.takeRequest(1, TimeUnit.SECONDS) // consume r1
        assertTrue(deepReqBody != null)
        val actualDeepReq = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertTrue(actualDeepReq.body.readUtf8().contains("thorough, accurate, structured"))

        // 4. Advance past 5-minute TTL -> cache expires and fetches fresh answer
        fakeClockMs.addAndGet(5 * 60 * 1000L + 1L)
        val rExpired = engine.search("gold price today", validTestApiKey, true, depth = SearchDepth.QUICK)
        assertTrue(rExpired is SearchResult.Success && !rExpired.fromCache)
        assertEquals("Fresh gold price after TTL", (rExpired as SearchResult.Success).summary)
        assertEquals(3, server.requestCount)

        // 5. Verify LRU cap at 20 entries
        val smallLruEngine = newEngine(maxCacheEntries = 20)
        for (i in 1..25) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Answer $i")))
            val res = smallLruEngine.search("query item $i", validTestApiKey, true)
            assertTrue(res is SearchResult.Success)
        }
        assertEquals(20, smallLruEngine.cacheSize())
    }

    @Test
    fun retryAndHttpErrorClassification_handles503Retry401And429Cleanly() = runBlocking {
        // 503 on primary model falls back cleanly to 2nd candidate model -> succeeds (MAX_SEARCH_ATTEMPTS = 2)
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Service busy"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Recovered after 503")))

        val engine = newEngine(models = listOf("gemini-3.8-flash", "gemini-3.8-flash-lite"))
        val recovered = engine.search("retry test", validTestApiKey, true)
        assertTrue(recovered is SearchResult.Success)
        assertEquals("Recovered after 503", (recovered as SearchResult.Success).summary)
        assertEquals(2, server.requestCount)

        // 401 -> InvalidApiKey immediately without retry
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"API key invalid"}}"""))
        val unauthorized = engine.search("auth test", validTestApiKey, true)
        assertTrue(unauthorized is SearchResult.InvalidApiKey)
        assertEquals(3, server.requestCount)

        // 429 on model 1 cools down ONLY model 1 and falls back cleanly once to healthy model 2 (max 2 attempts)
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(groundedResponseJson("Recovered on fallback model")))
        val isolated = engine.search("per model isolation test", validTestApiKey, true)
        assertTrue(isolated is SearchResult.Success)
        assertEquals("Recovered on fallback model", (isolated as SearchResult.Success).summary)
        assertEquals(5, server.requestCount)

        // When remaining healthy model ALSO hits 429, follow-up search fails fast with 0 HTTP calls and plain language
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit"}}"""))
        val allBlocked = engine.search("quota exhaust test", validTestApiKey, true)
        assertTrue(allBlocked is SearchResult.QuotaExceeded)
        assertEquals(6, server.requestCount)
        assertFalse((allBlocked as SearchResult.QuotaExceeded).message.contains("429"))

        val blockedFollowUp = engine.search("quota follow up", validTestApiKey, true)
        assertTrue(blockedFollowUp is SearchResult.QuotaExceeded)
        assertEquals(6, server.requestCount)
    }

    @Test
    fun liveMidCallStatusUpdate_usesNonInterruptingClientContentWithoutDuplicateSetup() {
        val payload = GeminiLiveClient.buildSystemStatusUpdatePayload(
            "[SETTINGS_UPDATE] WEB_SEARCH_STATUS=OFF_IN_SETTINGS. Do NOT call perform_web_search."
        )
        assertTrue(payload.has("clientContent"))
        assertFalse("Must NEVER send duplicate setup frame mid-call", payload.has("setup"))
        val cc = payload.getJSONObject("clientContent")
        assertFalse("Status update must be non-interrupting (turnComplete=false)", cc.getBoolean("turnComplete"))

        // Verify Live declarations keep perform_web_search declared when includeWebSearchDeclarationAlways=true,
        // while Text Chat omits it when webSearchEnabled=false
        val liveDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = emptyList(),
            webSearchEnabled = false,
            includeWebSearchDeclarationAlways = true
        )
        val chatDeclsWhenOff = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = emptyList(),
            webSearchEnabled = false,
            includeWebSearchDeclarationAlways = false
        )
        val liveNames = (0 until liveDecls.length()).map { liveDecls.getJSONObject(it).getString("name") }
        val chatOffNames = (0 until chatDeclsWhenOff.length()).map { chatDeclsWhenOff.getJSONObject(it).getString("name") }

        assertTrue("Live setup keeps perform_web_search declared", liveNames.contains("perform_web_search"))
        assertFalse("Text Chat omits perform_web_search when OFF", chatOffNames.contains("perform_web_search"))

        // Verify perform_web_search includes optional depth parameter and text-only location_hint
        val searchDecl = (0 until liveDecls.length())
            .map { liveDecls.getJSONObject(it) }
            .first { it.getString("name") == "perform_web_search" }
        val props = searchDecl.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("query"))
        assertTrue(props.has("location_hint"))
        assertTrue(props.has("depth"))
    }
}
