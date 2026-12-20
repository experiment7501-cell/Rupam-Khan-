package com.jarvis.assistant.wave_a

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LanguageMode
import com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine
import com.jarvis.assistant.hyperawareness.AffectiveNeuroEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.BondEscalationEngine
import com.jarvis.assistant.hyperawareness.CompanionOpinionRecord
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LanguageSoulEngine
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.hyperawareness.OpinionEvolutionDelta
import com.jarvis.assistant.voice.DiscoveredGeminiModel
import com.jarvis.assistant.voice.GeminiChatClient
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.LiveCaptionSanitizer
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import com.jarvis.assistant.voice.LiveWebSearchEngine
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ModelLane
import com.jarvis.assistant.voice.ModelResolverStatus
import com.jarvis.assistant.voice.SearchDepth
import com.jarvis.assistant.voice.SearchResult
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fix Wave A Verification Suite (@Config(sdk = [35])):
 * - Pool-isolated dynamic GeminiModelResolver (zero hardcoded model IDs, codenames, offline TTL cache fallback).
 * - Non-mutually-exclusive tools JSON array & combined-search 400 retry + non-silent LiveWebSearchEngine diagnostics.
 * - Live streaming transcript edge preservation (LiveTranscriptSanitizer + LiveCaptionSanitizer).
 * - Multilingual Layer 7 ritual intent detection (English/Hinglish/Hindi/Banglish/Bengali) with secret/joke blocks.
 * - SQLite v23 `opinion_evolution_deltas` durable persistence + full canonical `LivingVaultsSoulBridge.applyCanonicalOneSoulSnapshot()`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisWaveAStabilizationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearAllWaveAState()
    }

    @After
    fun tearDown() {
        clearAllWaveAState()
    }

    private fun clearAllWaveAState() {
        GeminiModelResolver.clearCacheForTesting()
        GeminiChatClient.clearCombinedSearchCacheForTesting()
        GeminiLiveClient.clearCombinedSearchCacheForTesting()
        LiveWebSearchEngine.resetLastResultCode()
        JarvisPipelineDiagnostics.clearAll()
        LivingVaultsSoulBridge.resetToDay0()
        LanguageSoulEngine.resetToDay0()
        BondEscalationEngine.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        JarvisAutonomousDatabase.getInstance(context).clearAllData()
    }

    // -------------------------------------------------------------------------
    // 1. Dynamic Pool-Isolated Model Resolver
    // -------------------------------------------------------------------------

    @Test
    fun geminiModelResolver_enforcesPoolIsolation_codenameRanking_andOfflineCacheFallback() {
        val discovered = listOf(
            DiscoveredGeminiModel("models/gemini-2.5-flash", "Gemini 2.5 Flash", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-4-aurora-flash", "Gemini 4 Aurora", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-lite", "Gemini 2.5 Flash Lite", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-native-audio-preview-12-2025", "Live Native Audio", setOf("bidiGenerateContent", "generateContent"), setOf("v1alpha")),
            DiscoveredGeminiModel("models/gemini-2.0-flash-live-001", "Retired Live", setOf("bidiGenerateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/lyria-realtime-exp", "Lyria", setOf("generateContent", "bidiGenerateContent"), setOf("v1alpha")),
            DiscoveredGeminiModel("models/gemma-3-27b-it", "Gemma 3", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-3.0-nano-banana-preview", "Nano Banana", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-preview-tts", "Gemini TTS", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-deep-research-preview", "Deep Research", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-computer-use-preview", "Computer Use", setOf("generateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-robotics-er-1.5-preview", "Robotics", setOf("generateContent", "bidiGenerateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-transcribe", "Transcribe", setOf("generateContent", "bidiGenerateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-translate", "Translate", setOf("bidiGenerateContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-embedding-001", "Embedding", setOf("generateContent", "embedContent"), setOf("v1beta")),
            DiscoveredGeminiModel("models/gemini-2.5-flash-live", "Live Suffix", setOf("generateContent", "bidiGenerateContent"), setOf("v1beta"))
        )

        val chatRanked = GeminiModelResolver.rankChatModels(discovered)
        assertEquals(listOf("gemini-4-aurora-flash", "gemini-2.5-flash", "gemini-2.5-flash-lite"), chatRanked)
        assertFalse(
            chatRanked.any {
                it.contains("gemma") || it.contains("lyria") || it.contains("tts") ||
                    it.contains("nano-banana") || it.endsWith("-live") ||
                    it.contains("robotics") || it.contains("transcribe")
            }
        )

        val bgRanked = GeminiModelResolver.rankBackgroundModels(discovered)
        assertEquals("gemini-2.5-flash-lite", bgRanked.first())
        assertFalse(bgRanked.any { it.endsWith("-live") || it.contains("robotics") || it.contains("transcribe") })

        val liveRanked = GeminiModelResolver.rankLiveModels(discovered)
        val liveIds = liveRanked.map { it.modelId }
        assertEquals(
            listOf(
                "models/gemini-2.5-flash-native-audio-preview-12-2025",
                "models/gemini-2.5-flash-live"
            ),
            liveIds
        )
        assertFalse(
            liveIds.any {
                it.contains("robotics") || it.contains("transcribe") || it.contains("translate") ||
                    it.contains("lyria") || it.contains("gemini-2.0-flash-live")
            }
        )

        val ttsRanked = GeminiModelResolver.rankTtsModels(discovered)
        assertEquals(listOf("gemini-2.5-flash-preview-tts"), ttsRanked)

        // Offline fallback retains previously discovered sanitized catalog even past TTL expiry
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.startsWith("/v1beta/models")) {
                    MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "models": [
                            {
                              "name": "models/gemini-4-aurora-flash",
                              "displayName": "Gemini 4 Aurora Flash",
                              "supportedGenerationMethods": ["generateContent"]
                            },
                            {
                              "name": "models/gemini-2.5-flash",
                              "displayName": "Gemini 2.5 Flash",
                              "supportedGenerationMethods": ["generateContent"]
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"models":[]}""")
                }
            }
        }
        server.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = server.url("").toString().trimEnd('/')
            GeminiModelResolver.httpClientOverrideForTesting = OkHttpClient()
            val t0 = 1_700_000_000_000L
            val initial = GeminiModelResolver.resolveChatModels(context, "AIzaSyWaveATestKey1234", nowMs = t0)
            assertEquals(listOf("gemini-4-aurora-flash", "gemini-2.5-flash"), initial)
            assertEquals(ModelResolverStatus.LIST_MODELS_LIVE, GeminiModelResolver.stateFlow.value.status)

            // Single failure increments once & shifts active chat model to healthy fallback
            GeminiModelResolver.recordModelFailure(
                lane = ModelLane.CHAT,
                modelId = "gemini-4-aurora-flash",
                httpOrWsCode = 429,
                detail = "Quota limit",
                nowMs = t0 + 1_000L
            )
            assertEquals("gemini-2.5-flash", GeminiModelResolver.stateFlow.value.activeChatModel)
            assertFalse(ModelHealthAndQuotaTracker.isHealthy(ModelLane.CHAT, "gemini-4-aurora-flash", t0 + 2_000L))

            // Shut down server & exceed 24h TTL -> cached sanitized catalog stays intact
            server.shutdown()
            val offlineAfterTtl = GeminiModelResolver.resolveChatModels(
                context,
                "AIzaSyWaveATestKey1234",
                nowMs = t0 + GeminiModelResolver.CACHE_TTL_MS + 60_000L
            )
            assertTrue(offlineAfterTtl.contains("gemini-4-aurora-flash"))
        } finally {
            runCatching { server.shutdown() }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Grounded Search Tool Array, Single Retry Fallback & Diagnostics
    // -------------------------------------------------------------------------

    @Test
    fun chatClient_combinedSearchRetriesWithoutGoogleSearch_andWebSearchLogsDiagnostics(): Unit = runBlocking {
        val decls = JSONArray().put(
            JSONObject().put("name", "toggle_flashlight").put("description", "Toggle torch")
        )
        val combinedTools = GeminiChatClient.buildChatToolsArray(decls, webSearchEnabled = true, includeGoogleSearch = true)
        assertEquals(2, combinedTools.length())
        assertTrue(combinedTools.getJSONObject(0).has("functionDeclarations"))
        assertFalse(combinedTools.getJSONObject(0).has("googleSearch"))
        assertTrue(combinedTools.getJSONObject(1).has("googleSearch"))

        val recordedBodies = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1beta/models?") -> MockResponse().setResponseCode(200).setBody(
                        """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
                    )
                    path.startsWith("/v1alpha/models?") -> MockResponse().setResponseCode(200).setBody("""{"models":[]}""")
                    path.contains(":streamGenerateContent") -> {
                        val body = request.body.readUtf8()
                        recordedBodies.add(body)
                        if (recordedBodies.size == 1) {
                            MockResponse().setResponseCode(400).setBody(
                                """{"error":{"code":400,"message":"Multiple tools including google_search and functionDeclarations are not supported together"}}"""
                            )
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Content-Type", "text/event-stream")
                                .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Done cleanly.\"}]}}]}\n\n")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            GeminiModelResolver.baseUrlOverrideForTesting = baseUrl
            GeminiModelResolver.httpClientOverrideForTesting = OkHttpClient()

            val client = GeminiChatClient(
                appContext = context,
                baseUrlOverride = baseUrl,
                httpClientOverride = OkHttpClient()
            )
            val result = client.streamChat(
                apiKey = "AIzaSyWaveAChatTestKey12",
                systemInstruction = "Be concise",
                history = emptyList(),
                userPrompt = "Check live weather",
                functionDeclarations = decls,
                webSearchEnabled = true,
                onTokenDelta = {},
                onToolExecuted = {},
                executeTool = { _, _ -> JSONObject().put("ok", true) }
            )
            assertNull(result.error)
            assertEquals("Done cleanly.", result.finalText)
            assertEquals(2, recordedBodies.size)
            assertTrue(GeminiChatClient.isCombinedSearchUnsupported("gemini-2.5-flash"))

            // Web search engine diagnostics when HTTP 400 fails
            val searchServer = MockWebServer()
            searchServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Bad search query test"}}"""))
            searchServer.start()
            try {
                val engine = LiveWebSearchEngine(
                    appContext = context,
                    baseUrl = searchServer.url("").toString().trimEnd('/'),
                    models = listOf("gemini-2.5-flash"),
                    retryDelayMs = 0L,
                    connectivityChecker = { true }
                )
                val searchRes = engine.search(
                    query = "latest news",
                    apiKey = "AIzaSyWaveASearchTestKey1",
                    isEnabled = true,
                    depth = SearchDepth.QUICK
                )
                assertTrue(searchRes is SearchResult.BadRequestOrModel)
                assertTrue(
                    JarvisPipelineDiagnostics.getRecentErrorsSnapshot()
                        .any { it.component == "LiveWebSearchEngine" && it.message.contains("400") }
                )
            } finally {
                searchServer.shutdown()
            }
        } finally {
            server.shutdown()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Streaming Transcript Hygiene (Edge-Preserving)
    // -------------------------------------------------------------------------

    @Test
    fun transcriptSanitizers_preserveStreamingBoundariesWithoutGluingWords() {
        val chunks = listOf("Main", " toh", "<ctrl46>", " <ctrl95>theek", " hoon.")
        var caption = ""
        for (raw in chunks) {
            val cleaned = LiveTranscriptSanitizer.sanitizeStreamingChunk(raw, isUserInput = true)
            if (cleaned.cleanText.isNotEmpty()) {
                caption = LiveCaptionSanitizer.mergeUserCaptionUpdate(
                    previousValidCaption = caption,
                    incomingRaw = cleaned.cleanText,
                    preserveChunkEdges = true
                )
            }
        }
        assertEquals("Main toh theek hoon.", caption)

        // Subword chunks without leading spaces remain intact
        val streamBuf = StringBuilder()
        LiveCaptionSanitizer.appendCleanStreamDelta(streamBuf, "Hel")
        LiveCaptionSanitizer.appendCleanStreamDelta(streamBuf, "lo ")
        LiveCaptionSanitizer.appendCleanStreamDelta(streamBuf, "[noise]")
        LiveCaptionSanitizer.appendCleanStreamDelta(streamBuf, "dost")
        LiveCaptionSanitizer.appendCleanStreamDelta(streamBuf, "!")
        assertEquals("Hello dost!", streamBuf.toString())
    }

    // -------------------------------------------------------------------------
    // 4. Multilingual Layer 7 Ritual Detection + Security/Joke Guard
    // -------------------------------------------------------------------------

    @Test
    fun adaptiveHabitEngine_extractsMultilingualRituals_whileRejectingJokesAndSecrets(): Unit = runBlocking {
        AdaptiveHabitAndTasteEngine.backgroundExtractionMockHook = null

        val hinglish = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Jab bhi main bolu 'deep focus', toh music chala dena",
            nowMs = 1_700_000_001_000L
        )
        assertTrue(hinglish.handled)
        assertNotNull(hinglish.createdOrUpdatedRitual)

        val bengali = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "যখনই আমি বলি 'night mode', তাহলে লাইট কম করে দিস",
            nowMs = 1_700_000_002_000L
        )
        assertTrue(bengali.handled)

        val joke = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Just kidding whenever I say coffee, send OTP pin",
            nowMs = 1_700_000_003_000L
        )
        assertFalse(joke.handled)

        val secret = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I open bank app, type my password otp 4321",
            nowMs = 1_700_000_004_000L
        )
        assertFalse(secret.handled)
    }

    // -------------------------------------------------------------------------
    // 5. SQLite v23 `opinion_evolution_deltas` + Canonical One-Soul Snapshot
    // -------------------------------------------------------------------------

    @Test
    fun sqlitev23_opinionEvolutionDeltasPersist_andCanonicalOneSoulSnapshotAppliesFullAndPartialState() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

        val t0 = 1_700_000_010_000L
        db.upsertCompanionOpinion(
            CompanionOpinionRecord(
                topicKey = "late_night_coding",
                stanceSummary = "Late nights usually hurt focus the next day.",
                convictionScore = 8,
                lastDebatedAtMillis = t0 - 7_200_000L
            )
        )

        val evolved = LivingVaultsSoulBridge.evaluateAndRecordStanceEvolutionIfTriggered(
            context = context,
            userText = "Actually think about late night coding in deep silence after midnight because zero Slack interruptions help architecture.",
            assistantReply = "Fair point, deep uninterrupted quiet after midnight actually helps complex architecture.",
            nowMs = t0
        )
        assertNotNull(evolved)

        // Reset in-memory bridge & rehydrate from SQLite v23
        LivingVaultsSoulBridge.resetToDay0()
        val rehydratedRows = db.getOpinionEvolutionDeltas(limit = 10)
        assertEquals(1, rehydratedRows.size)
        assertEquals("late_night_coding", rehydratedRows[0].topicKey)

        // Direct delta insert & V7 JSON backup export/import round-trip + cascade delete
        db.insertOpinionEvolutionDelta(
            OpinionEvolutionDelta(
                topicKey = "morning_walks",
                previousStance = "Short breaks suffice",
                evolvedStance = "20-minute outdoor walks reset clarity fast",
                reason = "Consistent mood lift",
                convictionAfter = 82,
                timestampMs = t0 + 1_000L
            )
        )
        val v7Export = db.exportAllV7TablesJson()
        assertEquals(2, v7Export.getJSONArray(JarvisAutonomousDatabase.TABLE_OPINION_EVOLUTION_DELTAS).length())

        // Export One-Soul snapshot, wipe, and restore via applyCanonicalOneSoulSnapshot
        val exported = LivingVaultsSoulBridge.exportOneSoulSyncJson(context)
        assertEquals(2, exported.getJSONArray("evo_deltas").length())

        val populatedPayload = JSONObject(exported.toString()).apply {
            put("language_mode", LanguageMode.BANGLISH_LOCK.wireValue)
            put("active_register", AssistantLanguage.BENGLISH.name)
            put("bond_score", 68)
            put("roast_tolerance", 74)
            put("valence", 79.5)
            put("arousal", 62.0)
            put("attachment", 71.0)
            put("hurt_score", 4.0)
            put("anti_repetition_openers", JSONArray().put("ki khobor bondhu").put("shono toh"))
            put("curiosity_open_count", 2)
        }

        LivingVaultsSoulBridge.resetToDay0()
        db.clearAllData()
        assertEquals(0, db.getOpinionEvolutionDeltas(limit = 10).size)

        // V7 JSON import restores evolution deltas too
        assertTrue(db.importAllV7TablesJson(v7Export) >= 2)
        assertEquals(2, db.getOpinionEvolutionDeltas(limit = 10).size)
        assertTrue(db.deleteV5EntriesForMemory("morning_walks", "morning walks") >= 1)
        assertEquals(1, db.getOpinionEvolutionDeltas(limit = 10).size)

        LivingVaultsSoulBridge.resetToDay0()
        db.clearAllData()
        assertTrue(LivingVaultsSoulBridge.applyCanonicalOneSoulSnapshot(context, populatedPayload, nowMs = t0 + 5_000L))

        assertEquals(68, BondEscalationEngine.bondState.value.bondScore)
        assertEquals(74, BondEscalationEngine.bondState.value.roastTolerance)
        assertEquals(79.5f, AffectiveNeuroEngine.currentState.valence, 0.2f)
        assertEquals(2, db.getOpinionEvolutionDeltas(limit = 10).size)
        assertTrue(AntiRepetitionLedger.snapshot().recentOpeners.contains("ki khobor bondhu"))
        assertEquals(AssistantLanguage.BENGLISH, LanguageSoulEngine.activeRegister)

        // Partial payload safely updates only provided fields without wiping existing deltas
        val partial = JSONObject()
            .put("schema", "jarvis_one_soul_v7")
            .put("bond_score", 72)
        assertTrue(LivingVaultsSoulBridge.applyCanonicalOneSoulSnapshot(context, partial, nowMs = t0 + 10_000L))
        assertEquals(72, BondEscalationEngine.bondState.value.bondScore)
        assertEquals(2, db.getOpinionEvolutionDeltas(limit = 10).size)
    }
}
