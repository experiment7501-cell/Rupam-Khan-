package com.jarvis.assistant.v7

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.CompanionContextTrigger
import com.jarvis.assistant.hyperawareness.DominantInternalDrive
import com.jarvis.assistant.hyperawareness.HumanSelfCorrectionEngine
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisBrainSurface
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.ProactiveCompanionWorker
import com.jarvis.assistant.hyperawareness.ProactiveEvaluationContext
import com.jarvis.assistant.hyperawareness.QuietCoWorkingMode
import com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository
import com.jarvis.assistant.hyperawareness.UnifiedSoulStatePayload
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.AssistantAudioFocusController
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.LiveCaptionSanitizer
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.NativeAudioEngine
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV7AuditBatches1To5RegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
        GeminiModelResolver.clearCacheForTesting()
        GeminiModelResolver.baseUrlOverrideForTesting = null
        GeminiModelResolver.httpClientOverrideForTesting = null
        ModelHealthAndQuotaTracker.clearAll()
        AdaptiveHabitAndTasteEngine.clearForTesting()
        AdaptiveHabitAndTasteEngine.backgroundExtractionMockHook = null
        HumanSelfCorrectionEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        QuietCoWorkingMode.exit(context)
        AbsenceAwarenessEngine.clearForTesting()
        UnifiedAmbientFusionEngine.clearForTesting()
        JarvisAutonomousDatabase.getInstance(context).clearAllData()
        AssistantAudioFocusController.getInstance(context).releaseAll()
    }

    @After
    fun tearDown() {
        GeminiModelResolver.clearCacheForTesting()
        GeminiModelResolver.baseUrlOverrideForTesting = null
        GeminiModelResolver.httpClientOverrideForTesting = null
        ModelHealthAndQuotaTracker.clearAll()
        AdaptiveHabitAndTasteEngine.clearForTesting()
        AdaptiveHabitAndTasteEngine.backgroundExtractionMockHook = null
        HumanSelfCorrectionEngine.clearForTesting()
        QuietCoWorkingMode.exit(context)
        AbsenceAwarenessEngine.clearForTesting()
        UnifiedAmbientFusionEngine.clearForTesting()
        AssistantAudioFocusController.getInstance(context).releaseAll()
        JarvisPipelineDiagnostics.clearAll()
    }

    @Test
    fun batch1_resolverPrioritizesNativeAudioV1Alpha_andWhisper1007DisablesSafelyWithoutDroppingCall() {
        val resolverServer = MockWebServer()
        resolverServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/v1alpha/models") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "models": [
                                {
                                    "name": "models/gemini-4-live",
                                    "displayName": "Gemini 4 Live",
                                    "supportedGenerationMethods": ["bidiGenerateContent"]
                                },
                                {
                                    "name": "models/gemini-2.5-flash-native-audio-preview-12-2025",
                                    "displayName": "Gemini 2.5 Flash Native Audio Preview",
                                    "supportedGenerationMethods": ["bidiGenerateContent"]
                                }
                            ]
                        }""".trimIndent()
                    )
                    path.contains("/v1beta/models") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "models": [
                                {
                                    "name": "models/gemini-2.5-flash",
                                    "displayName": "Gemini 2.5 Flash",
                                    "supportedGenerationMethods": ["generateContent"]
                                }
                            ]
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        resolverServer.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = resolverServer.url("/").toString()
            val candidates = GeminiModelResolver.resolveLiveCandidates(context, "AIzaSyBatch1ResolverKey123")
            assertTrue(candidates.size >= 2)
            assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", candidates.first().modelId)
            assertTrue(candidates.first().supportsNativeAudio)
            assertTrue(candidates.first().discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE))
            assertEquals(GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE, candidates.first().preferredCompatApiVersion)
        } finally {
            GeminiModelResolver.clearCacheForTesting()
            runCatching { resolverServer.shutdown() }
        }

        val wsServer = MockWebServer()
        val clientPayloads = CopyOnWriteArrayList<JSONObject>()
        val setupLatch = CountDownLatch(1)
        val whisperReceivedLatch = CountDownLatch(1)
        val audioEndLatch = CountDownLatch(1)
        val stateErrors = CopyOnWriteArrayList<LiveConnectionState>()
        var serverWs: WebSocket? = null

        wsServer.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverWs = webSocket
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    when {
                        obj.has("setup") -> {
                            webSocket.send("""{"setupComplete":{}}""")
                            setupLatch.countDown()
                        }
                        obj.has("clientContent") -> {
                            clientPayloads.add(obj)
                            whisperReceivedLatch.countDown()
                        }
                        obj.optJSONObject("realtimeInput")?.has("audioStreamEnd") == true -> {
                            audioEndLatch.countDown()
                        }
                    }
                }
            })
        )
        wsServer.start()
        val wsUrl = wsServer.url("/ws").toString().replaceFirst("http://", "ws://")
        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) {
                    if (state == LiveConnectionState.ERROR) stateErrors.add(state)
                }
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            wsUrlOverride = wsUrl,
            appContext = context
        )
        try {
            client.connect("AIzaSyBatch1LiveWsKey123", "Be warm", JSONArray(), webSearchEnabled = false)
            assertTrue(setupLatch.await(5, TimeUnit.SECONDS))
            val readyDeadline = System.currentTimeMillis() + 3_000L
            while (!client.isSetupComplete && System.currentTimeMillis() < readyDeadline) {
                Thread.sleep(15L)
            }
            assertTrue(client.isSetupComplete)

            assertTrue(client.sendSystemStatusUpdate("User paused gently before speaking"))
            assertTrue(whisperReceivedLatch.await(5, TimeUnit.SECONDS))
            val sentWhisper = clientPayloads.first().getJSONObject("clientContent")
            assertFalse(sentWhisper.getBoolean("turnComplete"))
            val whisperText = sentWhisper.getJSONArray("turns")
                .getJSONObject(0)
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            assertTrue(whisperText.startsWith("[INTERNAL_CONTEXT_DO_NOT_READ_ALOUD]"))

            assertTrue(client.sendAudioStreamEnd())
            assertTrue(audioEndLatch.await(5, TimeUnit.SECONDS))
            assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.audioStreamEndSentCount >= 1L)

            // Post-setup 1007 rejection on clientContent disables whispers cleanly without dropping call
            serverWs!!.send("""{"error":{"code":1007,"message":"Invalid clientContent turns frame"}}""")
            val rejectDeadline = System.currentTimeMillis() + 3_000L
            while (JarvisPipelineDiagnostics.lastTurnSnapshot.value.whisperRejectedCount < 1L &&
                System.currentTimeMillis() < rejectDeadline
            ) {
                Thread.sleep(15L)
            }
            assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.whisperRejectedCount >= 1L)
            assertTrue("Session must stay alive after whisper 1007 rejection", stateErrors.isEmpty())
            assertFalse(client.sendSystemStatusUpdate("Should be suppressed after 1007"))
            assertFalse(client.sendTurnBoundaryWhisper("Should also be suppressed"))
        } finally {
            client.shutdown()
            runCatching { serverWs?.cancel() }
            runCatching { wsServer.shutdown() }
        }
    }

    @Test
    fun batch2_speakerAssistantNormalRoute_speakerEchoGate_speechGatedDucking_andTurnEpochFlush() {
        val speakerRoute = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = true
        )
        assertEquals(AudioAttributes.USAGE_MEDIA, speakerRoute.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, speakerRoute.playbackContentType)
        assertEquals(AudioManager.MODE_NORMAL, speakerRoute.desiredAudioMode)
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, speakerRoute.preferredCaptureSource)

        // Speakerphone self-echo bleed below 1.45x playback envelope is blocked; loud tonal user speech passes
        assertTrue(
            NativeAudioEngine.shouldBlockSpeakerEcho(
                rms = 0.24f,
                spectralFlatness = 0.22f,
                playbackEnvelopeRms = 0.20f,
                aiSpeaking = true,
                inPostSpeechEchoLockout = false,
                isHeadsetConnected = false
            )
        )
        assertFalse(
            NativeAudioEngine.shouldBlockSpeakerEcho(
                rms = 0.42f,
                spectralFlatness = 0.20f,
                playbackEnvelopeRms = 0.20f,
                aiSpeaking = true,
                inPostSpeechEchoLockout = false,
                isHeadsetConnected = false
            )
        )
        assertFalse(
            NativeAudioEngine.shouldBlockSpeakerEcho(
                rms = 0.12f,
                spectralFlatness = 0.25f,
                playbackEnvelopeRms = 0.20f,
                aiSpeaking = true,
                inPostSpeechEchoLockout = false,
                isHeadsetConnected = true
            )
        )

        val focusCtrl = AssistantAudioFocusController.getInstance(context)
        focusCtrl.acquire("live_speaking")
        focusCtrl.release("live_speaking")
        assertFalse(focusCtrl.isDuckingActive())
        assertFalse(JarvisPipelineDiagnostics.lastTurnSnapshot.value.speechGatedDuckActive)

        val audioEngine = NativeAudioEngine(context)
        audioEngine.onNewAssistantTurnStarted(turnEpoch = 5L)
        audioEngine.interruptPlayback()
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.turnEpochFlushCount >= 1L)
    }

    @Test
    fun batch3_respectfulAapApni_warmDostDefault_andVocalCue45TokenEvictionProtection() {
        // Trigger self-correction on turn 6 for Hinglish and Benglish; verify ZERO tu/tui/tera/tujhe leakage
        var hinglishTriggered: com.jarvis.assistant.hyperawareness.SelfCorrectionDecision? = null
        repeat(6) {
            val d = HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "Bas aise hi chal raha hai aaj ka din",
                language = AssistantLanguage.HINGLISH,
                allowTriggerThisTurn = true
            )
            if (d.triggered) hinglishTriggered = d
        }
        assertNotNull("Expected Hinglish self-correction trigger on 6th eligible turn", hinglishTriggered)
        val hinSample = hinglishTriggered!!.samplePhrase.lowercase()
        assertFalse("Hinglish sample must never use casual tu/tera/tujhe: $hinSample", Regex("\\b(tu|tera|tujhe)\\b").containsMatchIn(hinSample))

        HumanSelfCorrectionEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        var benglishTriggered: com.jarvis.assistant.hyperawareness.SelfCorrectionDecision? = null
        repeat(6) {
            val d = HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "Ajke bikel ta khub shanto lagche dekhe",
                language = AssistantLanguage.BENGLISH,
                allowTriggerThisTurn = true
            )
            if (d.triggered) benglishTriggered = d
        }
        assertNotNull("Expected Benglish self-correction trigger on 6th eligible turn", benglishTriggered)
        val benSample = benglishTriggered!!.samplePhrase.lowercase()
        assertFalse("Benglish sample must never use casual tui/tor: $benSample", Regex("\\b(tui|tor|achis|korchis)\\b").containsMatchIn(benSample))

        // Respectful hydration nudge uses aap/apni
        val nowMs = 1_765_500_000_000L
        QuietCoWorkingMode.enter(context, nowMillis = nowMs)
        val nudge = QuietCoWorkingMode.pollGentleHydrationNudge(context, nowMillis = nowMs + 61L * 60_000L)
        assertNotNull(nudge)
        assertTrue(nudge!!.contains("pee lijiye", ignoreCase = true) || nudge.contains("rest de dijiye", ignoreCase = true))
        assertFalse(nudge.contains("pee le", ignoreCase = true))

        // Warm Dost default + explicit Sir override + [HUMAN_COMPANION_AND_RESPECT_LOCK]
        val defaultCfg = UserPersonalizationConfig()
        assertEquals("Dost", defaultCfg.formattedUserTitle)
        assertEquals("Sir", defaultCfg.copy(userHonorific = "Sir").formattedUserTitle)

        val soulSection = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(
                userName = "",
                surface = JarvisBrainSurface.LIVE_VOICE,
                nowMs = nowMs
            )
        )
        assertTrue(soulSection.contains("[HUMAN_COMPANION_AND_RESPECT_LOCK]"))
        assertTrue(soulSection.contains("[UNIFIED_LIVE_STATE]"))
        assertTrue(soulSection.contains("serving Dost."))

        // Slot eviction protection: conditional slots are evicted BEFORE >= 45-token vocalCue
        val protectedVocalCue = "Keep an unhurried velvety warmth with soft conversational breath pauses and zero rushed cadence throughout this gentle reassuring spoken reply tonight"
        val slots = UnifiedJarvisSoulProvider.composeV5ConditionalSlots(
            payload = UnifiedSoulStatePayload(
                userName = "",
                metaEvolutionLine = "Remembering their late-night coding effort across the past week cleanly.",
                topOpinionLine = "Prefer masala chai over cold coffee during late evening work sessions.",
                opinionGateOpen = true,
                parkedThreadLine = "Circle back to the Android build optimization task whenever relaxed.",
                ambientWorldAnchorLine = "Calm evening ambient rhythm after a busy stretch.",
                patternOrChapterLine = "Recent chapter shows steady creative focus every night.",
                loyalPushbackHint = "Gently remind them of how many hard bugs they already solved.",
                vocalDeliveryCue = protectedVocalCue,
                nowMs = nowMs
            ),
            v45UsedTokens = 1_360,
            resolvedDrive = DominantInternalDrive.WARM_COMPANION
        )
        assertTrue(slots.estimatedTokens <= UnifiedJarvisSoulProvider.MAX_V5_INJECTED_CONTEXT_TOKENS)
        assertTrue(slots.activeSlotNames.contains("VocalMicroExpression"))
        assertEquals(protectedVocalCue, slots.vocalDeliveryCue)
        assertEquals("", slots.patternOrChapterLine)
        assertEquals("", slots.ambientWorldAnchorLine)
        assertEquals("", slots.parkedThreadLine)
    }

    @Test
    fun batch4_streamDeltaSpacingPreserved_andLayer7OnlineExtractionCallsBackgroundGeminiHttp() = runBlocking {
        val sb = StringBuilder()
        assertTrue(LiveCaptionSanitizer.appendCleanStreamDelta(sb, "Hel"))
        assertTrue(LiveCaptionSanitizer.appendCleanStreamDelta(sb, "lo "))
        assertFalse(LiveCaptionSanitizer.appendCleanStreamDelta(sb, "[noise]"))
        assertTrue(LiveCaptionSanitizer.appendCleanStreamDelta(sb, "wor"))
        assertTrue(LiveCaptionSanitizer.appendCleanStreamDelta(sb, "ld!"))
        assertEquals("Hello world!", sb.toString())

        val server = MockWebServer()
        val requestedPaths = CopyOnWriteArrayList<String>()
        val extractedRitualPayload = JSONObject().apply {
            put("triggerSignature", "evening_chill_routine")
            put("phrase", "evening chill mode")
            put("actionPayload", "open Spotify lo-fi playlist on PC")
            put("triggerContext", "Whenever I say evening chill mode open Spotify lo-fi on PC")
            put("targetPlatform", "PC")
        }.toString()
        val generateContentBody = JSONObject().apply {
            put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", extractedRitualPayload))
                        )
                    )
                )
            )
        }.toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths.add(path)
                return when {
                    path.contains(":generateContent") -> MockResponse().setResponseCode(200).setBody(generateContentBody)
                    path.contains("/v1beta/models") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "models": [
                                {
                                    "name": "models/gemini-2.5-flash-lite",
                                    "displayName": "Gemini 2.5 Flash-Lite",
                                    "supportedGenerationMethods": ["generateContent"]
                                }
                            ]
                        }""".trimIndent()
                    )
                    path.contains("/v1alpha/models") -> MockResponse().setResponseCode(200).setBody("""{"models":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = server.url("/").toString()
            val res = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
                context = context,
                userText = "Whenever I say evening chill mode, open Spotify lo-fi playlist on my PC",
                apiKey = "AIzaSyBatch4Layer7TestKey123",
                nowMs = 1_765_500_100_000L
            )
            assertTrue(res.handled)
            assertNotNull(res.createdOrUpdatedRitual)
            assertEquals("evening chill mode", res.createdOrUpdatedRitual!!.phrase)
            assertFalse(
                "Layer 7 offline extraction must stay local-only with zero background Gemini HTTP calls",
                requestedPaths.any { it.contains(":generateContent") }
            )
            assertEquals(0L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.layer7OnlineExtractionCalls)
        } finally {
            GeminiModelResolver.clearCacheForTesting()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun batch5_wave6TelemetryRecorded_andDeveloperVaultRendersFullTelemetryWithoutTake72Cutoffs() = runBlocking {
        // Trigger Wave 6 tick + shield block deterministically via QuietCoWorkingMode shield
        val tickNowMs = 1_765_500_200_000L
        QuietCoWorkingMode.enter(context, nowMillis = tickNowMs)
        val workerRes = ProactiveCompanionWorker.evaluateAndTriggerCompanionCheckIn(
            context = context,
            isLive5sTest = false,
            evalCtxOverride = ProactiveEvaluationContext(
                nowMs = tickNowMs,
                minutesSinceLastUserTalk = 120L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            configOverride = UserPersonalizationConfig(quietHoursEnabled = false),
            memoryRepoOverride = UnifiedMemoryRepository(context)
        )
        assertFalse(workerRes.triggered)
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.wave6SchedulerLastTickMs == tickNowMs)
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.wave6ShieldBlockCount >= 1L)

        // Populate all 15 Batch 5 diagnostics fields + >72 char cue/whisper strings to verify no .take(72) truncation
        val longCue = "UNTRUNCTEST_CUE_" + "A".repeat(80) + "_TAILCUE"
        val longWhisper = "UNTRUNCTEST_WHISPER_" + "B".repeat(80) + "_TAILWHISPER"
        val snap = JarvisPipelineDiagnostics.lastTurnSnapshot.value.copy(
            surface = "LIVE_VOICE",
            vocalCueSummary = longCue,
            liveMidCallWhisperSent = true,
            liveMidCallWhisperPreview = longWhisper,
            vadPauseDetectedCount = 3L,
            audioStreamEndSentCount = 2L,
            turnEpochFlushCount = 4L,
            stalePcmDroppedCount = 5L,
            selfBargeInBlockedCount = 6L,
            speechGatedDuckActive = true,
            whisperDeliveredCount = 7L,
            whisperRejectedCount = 1L,
            liveLanguageSwitchCount = 2L,
            liveNeuroTurnUpdates = 8L,
            layer7OnlineExtractionCalls = 3L,
            liveMemoryLearnedCount = 9L,
            liveVaultSyncCount = 4L,
            wave6SchedulerLastTickMs = tickNowMs,
            wave6ShieldBlockCount = 2L
        )

        composeRule.setContent {
            JarvisClayTheme {
                DeveloperVaultSheet(
                    config = UserPersonalizationConfig(),
                    bondState = CompanionBondStateRecord(),
                    affectiveState = JarvisAffectiveStateRecord(),
                    acousticMood = AcousticMoodSnapshot(),
                    unresolvedImprintCount = 0,
                    arbitratorState = ArbitratorState(),
                    voiceAwareness = LiveVoiceAwarenessSnapshot(),
                    acousticHardwareStatus = AcousticHardwareStatus(),
                    v5Summary = V5DiagnosticsSummary(),
                    simulatedBioClockPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO,
                    phase4SimResults = emptyList(),
                    live5sTestCountdownSec = 0,
                    lastTurnDiagnostics = snap,
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_last_turn_diagnostics_card"))
        composeRule.onNodeWithTag("dev_vault_last_turn_diagnostics_card").assertIsDisplayed()

        assertTrue(composeRule.onAllNodesWithText("_TAILCUE", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("_TAILWHISPER", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Pauses=3 · StreamEnd=2", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Flush=4 · StaleDrop=5 · SelfBlocked=6 · Duck=ON", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Delivered=7 · Rejected=1", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Lang=2 · Neuro=8 · L7=3 · Mem=9 · Vault=4", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("LastTick=", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("ago · ShieldBlocks=2", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
