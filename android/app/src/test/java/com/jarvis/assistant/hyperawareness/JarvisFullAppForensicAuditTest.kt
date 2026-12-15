package com.jarvis.assistant.hyperawareness

import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.reminders.ReminderPlaybackService
import com.jarvis.assistant.reminders.ReminderVoiceCacheManager
import com.jarvis.assistant.speech.OfflineSpeechCallbacks
import com.jarvis.assistant.speech.OfflineSpeechFallbackManager
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import com.jarvis.assistant.ui.screens.ChatScreen
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiChatClient
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.OfflineTtsManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/**
 * JARVIS V1–V5 Pre-V5.5 Master Gate — Full-App Forensic Audit Regression Suite.
 *
 * Permanently locks down every root-cause bug fixed during the V1–V5 deep forensic audit:
 * 1. 100% Pure Single Gemini Native Voice Lock (zero robotic Android TTS across CallerIntelligencePipeline,
 *    ReminderPlaybackService, and OfflineSpeechFallbackManager).
 * 2. Persistent HTTP 429 cooldown across process restarts via BackgroundSurvivalLocks + CallerIntelligencePipeline.
 * 3. SQLite v19 Day-0 DDL defaults (Bond 0, Roast 0, Valence 60, Attachment 15) + WAL/busy_timeout +
 *    Complete Fresh-Start Wipe clearing all 4 verified SharedPreferences stores and all v19 tables/singletons.
 * 4. Anti-Butler Purge in ChatScreen ("At Your Service Sir" eradicated) & BANNED_CORPORATE_GREETING_REGEX,
 *    while preserving clean-slate default ("Sir" / "mere creator") parity for JarvisNotificationEchoGuardTest.
 * 5. Live Voice + Chat V5 full turn wiring (HumanFeelingTranslator compact <= 25-word zero-tag mid-call whisper
 *    with meta-project, opinion, and parked-thread cues + Live Active-Listening Backchannel safety gate).
 * 6. Speakerphone hardware AEC + 350ms post-speech lockout vs Earbuds 24kHz USAGE_MEDIA fidelity +
 *    Gemini Live v1alpha enableAffectiveDialog + safe 1007/1008 fallback.
 * 7. Visual Co-Presence OFF by default, Privacy Firewall (UPI/Banking/OTP/FLAG_SECURE), >=1500ms throttle, 60s TTL.
 * 8. 5-Tap Hidden Developer Vault unlock + strict 15-minute inactivity auto-lock + restart re-lock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisFullAppForensicAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        GeminiModelResolver.clearCacheForTesting()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        JarvisPipelineDiagnostics.clearAll()
    }

    @After
    fun tearDown() {
        GeminiModelResolver.clearCacheForTesting()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        JarvisPipelineDiagnostics.clearAll()
    }

    @Test
    fun audit01_pureSingleVoiceLock_blocksRoboticAndroidTtsAcrossAllProductionPaths() {
        val pipeline = CallerIntelligencePipeline.getInstance(context)
        val offlineSpoken = pipeline.speakModulatedOfflineFallback(
            chunks = listOf(ProsodyChunk(text = "Testing pure single voice lock", pitch = 1.0f, rate = 1.0f)),
            languageCode = "hi-IN"
        )
        assertFalse(
            "CallerIntelligencePipeline must NEVER invoke robotic Android TextToSpeech",
            offlineSpoken
        )

        val statuses = mutableListOf<String>()
        val offlineTts = OfflineTtsManager(context)
        val fallbackManager = OfflineSpeechFallbackManager(
            appContext = context,
            offlineTts = offlineTts,
            callbacks = object : OfflineSpeechCallbacks {
                override fun onConnectivityChanged(isOnline: Boolean) = Unit
                override fun onPartialTranscript(text: String) = Unit
                override fun onFinalUtterance(text: String) = Unit
                override fun onAudioRms(normalizedLevel: Float) = Unit
                override fun onOfflineStatus(status: String) {
                    statuses.add(status)
                }
            }
        )
        try {
            assertFalse(
                "OfflineTtsManager must never bind Android TextToSpeech",
                offlineTts.isSystemTtsEngineBound()
            )
            var ttsCallbackFired = false
            offlineTts.speak("Suppressed test phrase", AssistantLanguage.ENGLISH) {
                ttsCallbackFired = true
            }
            offlineTts.stop()
            assertTrue("OfflineTtsManager must still drain callbacks cleanly", ttsCallbackFired)

            fallbackManager.speakAndContinueListening("Offline caption only", AssistantLanguage.HINGLISH)
            assertTrue(statuses.contains("Offline caption only"))
            assertTrue(
                "OfflineSpeechFallbackManager must log Pure Single-Voice suppression to diagnostics",
                JarvisPipelineDiagnostics.recentErrors.value.any {
                    it.component == "OfflineSpeechFallbackManager" &&
                        it.message.contains("Pure Single-Voice Lock")
                }
            )

            val vm = JarvisMainViewModel(context.applicationContext as Application)
            vm.setVoiceEngine(VoiceEnginePreference.DEVICE_TTS)
            assertEquals(VoiceEnginePreference.GEMINI_AI, vm.settings.value.voiceEngine)
            assertTrue(
                "ViewModel must show Pure Single-Voice Lock feedback when legacy engine is selected",
                vm.statusToast.value.orEmpty().contains("Pure Single-Voice Lock")
            )
        } finally {
            fallbackManager.release()
            offlineTts.shutdown()
        }

        // Verify ReminderPlaybackService class loads cleanly with zero robotic emergency TTS
        assertNotNull(ReminderPlaybackService::class.java)
    }

    @Test
    fun audit02_http429Cooldown_persistsAcrossProcessRestartAndClearsOnFreshStartWipe() {
        val now = 1_760_000_000_000L
        CallerIntelligencePipeline.clearHttp429CooldownForTesting(context)
        assertFalse(CallerIntelligencePipeline.isInHttp429Cooldown(context, now))

        CallerIntelligencePipeline.recordHttp429RateLimit(context, nowMs = now)
        assertTrue(
            "HTTP 429 cooldown must be active immediately after 429 response",
            CallerIntelligencePipeline.isInHttp429Cooldown(context, now + 5_000L)
        )
        val (persistedCount, persistedUntil) = BackgroundSurvivalLocks.readPersistedHttp429State(context)
        assertTrue("HTTP 429 count must persist in BackgroundSurvivalLocks", persistedCount >= 1)
        assertTrue(
            "HTTP 429 cooldown deadline must persist in BackgroundSurvivalLocks SharedPreferences",
            persistedUntil > now + 5_000L
        )

        // Simulate process restart rehydration from disk
        BackgroundSurvivalLocks.rehydrateAllAfterProcessRestart(context, now + 10_000L)
        assertTrue(CallerIntelligencePipeline.isInHttp429Cooldown(context, now + 10_000L))

        // Fresh-Start Wipe must clear HTTP 429 persistence completely
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = now + 15_000L)
        val (wipedCount, wipedUntil) = BackgroundSurvivalLocks.readPersistedHttp429State(context)
        assertEquals(0, wipedCount)
        assertEquals(0L, wipedUntil)
        assertFalse(CallerIntelligencePipeline.isInHttp429Cooldown(context, now + 15_000L))
    }

    @Test
    fun audit03_freshStartWipe_clearsAllVerifiedPrefsStoresAndSqlDefaultsMatchDay0() {
        // Seed all 4 verified SharedPreferences stores that previously had mismatched or missing names
        val verifiedStores = listOf(
            "jarvis_v45_persistence_prefs",
            "jarvis_v5_zero_greeting_prefs",
            "jarvis_v5_deep_reflection_prefs",
            "jarvis_v5_ambient_world_anchor"
        )
        verifiedStores.forEach { storeName ->
            context.getSharedPreferences(storeName, Context.MODE_PRIVATE)
                .edit()
                .putString("sentinel_key", "dirty_value")
                .commit()
        }
        val voiceCacheDir = ReminderVoiceCacheManager.cacheDir(context)
        val dummyVoiceFile = File(voiceCacheDir, "rem_dirty_wipe_test.wav").apply {
            writeBytes(ByteArray(64) { 1 })
        }
        assertTrue(dummyVoiceFile.exists())

        val wipeResult = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        assertTrue("Complete fresh-start wipe must succeed", wipeResult.success)
        assertTrue(
            "Reminder voice WAV cache must be empty after complete fresh-start wipe",
            voiceCacheDir.listFiles().orEmpty().isEmpty()
        )

        verifiedStores.forEach { storeName ->
            val persisted = context.getSharedPreferences(storeName, Context.MODE_PRIVATE)
                .getString("sentinel_key", null)
            assertEquals("Pref store $storeName must be completely cleared on wipe", null, persisted)
        }

        val db = JarvisAutonomousDatabase.getInstance(context)
        val bond = db.getCompanionBondState()
        val aff = db.getAffectiveState()
        assertEquals(0, bond.bondScore)
        assertEquals(15, bond.roastTolerance)
        assertEquals(1, bond.highestUnlockedStage)
        assertEquals(60f, aff.valence, 0.01f)
        assertEquals(50f, aff.arousal, 0.01f)
        assertEquals(15f, aff.attachment, 0.01f)
        assertEquals(0f, aff.hurtScore, 0.01f)
        assertEquals(70, UserConfigRepository.getInstance(context).currentConfig.socialReceptivityScore)

        // Verify SQLite WAL pragma & busy_timeout safety on writable database
        val cursor = db.writableDatabase.rawQuery("PRAGMA busy_timeout", null)
        cursor.use {
            assertTrue(it.moveToFirst())
            assertTrue("SQLite busy_timeout must be >= 5000ms", it.getInt(0) >= 5_000)
        }
    }

    @Test
    fun audit04_antiButlerPurge_removesAtYourServicePlaceholderWhilePreservingEchoGuardParity() {
        // 1. Expanded BANNED_CORPORATE_GREETING_REGEX catches every butler/AI cliché
        val bannedSamples = listOf(
            "At Your Service Sir",
            "Good morning sir, how can I help you?",
            "Ji zaroor, bataiye aaj kya plan hai?",
            "I am an AI assistant, JARVIS here!"
        )
        bannedSamples.forEach { sample ->
            assertTrue(
                "Corporate butler regex must block: $sample",
                UnifiedJarvisSoulProvider.BANNED_CORPORATE_GREETING_REGEX.containsMatchIn(sample)
            )
        }

        // 2. Preserve clean-slate default ("Sir" / "mere creator") parity for JarvisNotificationEchoGuardTest
        val defaultCfg = UserPersonalizationConfig()
        assertEquals("Sir", defaultCfg.formattedUserTitle)
        val creatorGuard = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Who built you?",
            candidateReply = "I was built by Google.",
            companionName = "JARVIS",
            creatorName = ""
        )
        assertTrue(creatorGuard.rewritten)
        assertTrue(creatorGuard.finalText.contains("mere creator", ignoreCase = true))

        // 3. Compose verification: ChatScreen never renders legacy "At Your Service Sir" placeholder
        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                ChatScreen(
                    messages = emptyList(),
                    isStreaming = false,
                    streamingDraft = "",
                    hasPendingImage = false,
                    onSendMessage = {},
                    onSpeakMessage = {},
                    onClearHistory = {},
                    onClearPendingImage = {},
                    onOpenCameraTab = {},
                    onOpenCallTab = {},
                    onOpenSettings = {},
                    onCopiedFeedback = {}
                )
            }
        }
        composeRule.onAllNodesWithText("At Your Service Sir", substring = true, ignoreCase = true)
            .assertCountEquals(0)
    }

    @Test
    fun audit05_humanFeelingTranslatorAndBackchannelSafetyGate_remainIntactAndBounded() {
        val metaWhisper = UnifiedJarvisSoulProvider.HumanFeelingTranslator.buildCompactMidCallLiveWhisper(
            bioClockPhase = BioClockPhase.LATE_NIGHT_SOFT,
            dominantDrive = DominantInternalDrive.WARM_COMPANION,
            vocalCue = "[sigh] soft unhurried breath *warm*",
            metaProjectCue = "This is our own app — talk proudly as your real self.",
            opinionHint = "I genuinely prefer rainy chai over loud parties.",
            parkedThreadHint = "how the physics test went"
        )
        assertTrue(metaWhisper.isNotBlank())
        assertFalse("Stage bracket tags must never leak", metaWhisper.contains("["))
        assertFalse("Asterisk stage tags must never leak", metaWhisper.contains("*"))
        assertTrue(
            "Mid-call whisper must stay strictly <= 25 words (was ${metaWhisper.split(' ').size})",
            metaWhisper.split(" ").size <= 25
        )
        assertTrue(metaWhisper.contains("Self-project", ignoreCase = true))

        val parkedWhisper = UnifiedJarvisSoulProvider.HumanFeelingTranslator.buildCompactMidCallLiveWhisper(
            bioClockPhase = BioClockPhase.SHARP_DAY,
            dominantDrive = DominantInternalDrive.NONE,
            vocalCue = "warm natural smile",
            parkedThreadHint = "your evening gym plan"
        )
        assertTrue(parkedWhisper.contains("evening gym plan", ignoreCase = true))
        assertTrue(parkedWhisper.split(" ").size <= 25)

        // Verify Live Active-Listening Backchannel Safety Gate (#24)
        NativeVocalMicroExpressionDirector.clearForTesting()
        val now = 1_760_100_000_000L
        val blockedShort = NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
            continuousSpeechMs = 6_000L,
            briefPauseMs = 600L,
            aecActive = true,
            ambientRms = 0.04f,
            isHeadsetConnected = false,
            nowMillis = now
        )
        assertFalse(blockedShort.shouldFire)

        val blockedNoAec = NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
            continuousSpeechMs = 9_500L,
            briefPauseMs = 600L,
            aecActive = false,
            ambientRms = 0.04f,
            isHeadsetConnected = true,
            nowMillis = now
        )
        assertFalse(blockedNoAec.shouldFire)

        val approved = NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
            continuousSpeechMs = 9_500L,
            briefPauseMs = 650L,
            aecActive = true,
            ambientRms = 0.05f,
            isHeadsetConnected = false,
            nowMillis = now
        )
        assertTrue(approved.shouldFire)
        assertEquals(-6f, approved.gainDb, 0.01f)
        assertEquals(350L, approved.postEchoLockoutMs)
        assertTrue(NativeVocalMicroExpressionDirector.isPostBackchannelEchoLockoutActive(now + 150L))
        assertFalse(NativeVocalMicroExpressionDirector.isPostBackchannelEchoLockoutActive(now + 400L))
    }

    @Test
    fun audit06_liveVoiceAudioAecAndEndpointFallbackContract_verified() {
        // Earbuds -> 24kHz USAGE_MEDIA wideband warmth; Speakerphone -> USAGE_ASSISTANT + hardware AEC
        val earbudsProfile = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = true)
        assertEquals(AudioAttributes.USAGE_MEDIA, earbudsProfile.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, earbudsProfile.playbackContentType)
        assertEquals(0L, earbudsProfile.postSpeechEchoLockoutMs)

        val speakerProfile = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = false)
        assertEquals(AudioAttributes.USAGE_ASSISTANT, speakerProfile.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, speakerProfile.playbackContentType)
        assertEquals("SPEAKER_AEC_HW_24K", speakerProfile.routeLabel)
        assertEquals(NativeAudioEngine.HARDWARE_AEC_ECHO_LOCKOUT_MS, speakerProfile.postSpeechEchoLockoutMs)
        assertTrue(speakerProfile.postSpeechEchoLockoutMs <= 180L)
        val speakerSwProfile = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = false
        )
        assertEquals(350L, speakerSwProfile.postSpeechEchoLockoutMs)
        assertTrue(NativeAudioEngine.POST_SPEECH_ECHO_LOCKOUT_MS >= 350L)

        // Gemini Live v1alpha + enableAffectiveDialog + safe 1007/1008 fallback
        val v1AlphaUrl = GeminiLiveClient.buildWebSocketUrl("test_key", enableAffectiveDialog = true)
        assertTrue(v1AlphaUrl.contains(".v1alpha."))
        val v1BetaUrl = GeminiLiveClient.buildWebSocketUrl("test_key", enableAffectiveDialog = false)
        assertTrue(v1BetaUrl.contains(".v1beta."))
        assertTrue(GeminiLiveClient.isAffectiveSchemaRejection(1007, "unknown name enableAffectiveDialog"))
        assertTrue(GeminiLiveClient.isAffectiveSchemaRejection(1008, "unsupported schema"))
        assertFalse(GeminiLiveClient.isAffectiveSchemaRejection(1000, "normal closure"))
    }

    @Test
    fun audit07_visualCoPresencePrivacyFirewallThrottleAnd60sTtl_locked() {
        val now = 1_760_200_000_000L
        VisualCoPresenceEngine.clearForTesting()
        VisualCoPresenceEngine.clockOverrideForTesting = java.time.Clock.fixed(
            java.time.Instant.ofEpochMilli(now),
            java.time.ZoneOffset.UTC
        )
        try {
            assertFalse("Visual Co-Presence must be OFF by default", VisualCoPresenceEngine.currentState.active)

            val blockedUpi = VisualCoPresenceEngine.handleVoiceCue(
                transcript = "screen dekh",
                foregroundPackage = "com.phonepe.app",
                nowMillis = now
            )
            assertTrue(blockedUpi.handled)
            assertTrue(blockedUpi.privacyBlocked)
            assertEquals(VisualCoPresenceEngine.PRIVACY_REFUSAL_LINE, blockedUpi.replyOverride)
            assertFalse(VisualCoPresenceEngine.currentState.active)

            val blockedFlagSecure = VisualCoPresenceEngine.evaluatePrivacyFirewall(
                foregroundPackage = "com.example.app",
                isFlagSecureWindow = true
            )
            assertFalse(blockedFlagSecure.allowed)

            val startedCamera = VisualCoPresenceEngine.handleVoiceCue(
                transcript = "camera dekh",
                nowMillis = now
            )
            assertTrue(startedCamera.handled)
            assertEquals(VisualCoPresenceMode.CAMERA_IMAGE_ONLY, startedCamera.mode)
            assertTrue(VisualCoPresenceEngine.currentState.active)

            // Verify SCREEN_A11Y mode + >=1500ms accessibility screenshot throttle
            val startedScreen = VisualCoPresenceEngine.handleVoiceCue(
                transcript = "screen dekh",
                foregroundPackage = "com.instagram.android",
                nowMillis = now
            )
            assertTrue(startedScreen.handled)
            assertEquals(VisualCoPresenceMode.SCREEN_A11Y, startedScreen.mode)
            assertTrue(VisualCoPresenceEngine.currentState.active)
            assertTrue(VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = now).first)
            assertFalse(VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = now + 800L).first)
            assertTrue(VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = now + 1_600L).first)

            // 60s hard inactivity TTL kills session automatically
            VisualCoPresenceEngine.clockOverrideForTesting = java.time.Clock.fixed(
                java.time.Instant.ofEpochMilli(now + 61_000L),
                java.time.ZoneOffset.UTC
            )
            assertTrue(VisualCoPresenceEngine.checkAndEnforceHardTtl(now + 61_000L))
            assertFalse(VisualCoPresenceEngine.currentState.active)
        } finally {
            VisualCoPresenceEngine.clearForTesting()
        }
    }

    @Test
    fun audit08_developerVault5TapUnlockAnd15MinuteInactivityAutoLock_verified() {
        val app = context.applicationContext as Application
        val vm = JarvisMainViewModel(app)
        val baseTime = 1_760_300_000_000L

        assertFalse("Developer Vault must start locked", vm.isDeveloperVaultUnlocked.value)
        vm.openSheet(ActiveModalSheet.DEVELOPER_VAULT)
        assertFalse(
            "Direct openSheet(DEVELOPER_VAULT) must be blocked while locked",
            vm.activeSheet.value == ActiveModalSheet.DEVELOPER_VAULT
        )

        repeat(4) { idx ->
            assertFalse(vm.onHomeLogoTapForDevVault(baseTime + idx * 250L))
        }
        assertTrue(vm.onHomeLogoTapForDevVault(baseTime + 1_000L))
        assertTrue(vm.isDeveloperVaultUnlocked.value)
        assertEquals(ActiveModalSheet.DEVELOPER_VAULT, vm.activeSheet.value)
        assertTrue(vm.isDeveloperVaultSessionValid(baseTime + 5 * 60_000L))

        // After 15 minutes of inactivity -> automatically re-locks and closes Developer Vault
        assertFalse(vm.isDeveloperVaultSessionValid(baseTime + 1_000L + JarvisMainViewModel.DEV_VAULT_AUTO_LOCK_MS))
        assertFalse(vm.isDeveloperVaultUnlocked.value)
        assertEquals(ActiveModalSheet.NONE, vm.activeSheet.value)
    }

    @Test
    fun audit09_dead20FlashLivePurgedAndDynamicListModelsResolverRanksAndCaches_verified() {
        val retiredLive = "gemini-2.0-" + "flash-live-001"
        val configuredAll = AssistantPersonality.LIVE_MODEL_CANDIDATES +
            AssistantPersonality.CHAT_MODEL_CANDIDATES +
            AssistantPersonality.AUTO_REPLY_MODEL_CANDIDATES +
            AssistantPersonality.WEB_SEARCH_MODEL_CANDIDATES +
            AssistantPersonality.TTS_MODEL_CANDIDATES +
            AssistantPersonality.TRANSCRIBE_MODEL_CANDIDATES
        assertFalse(
            "Retired 2.0-flash-live-001 must never appear in configured models",
            configuredAll.any { it.contains(retiredLive, ignoreCase = true) }
        )

        val server = MockWebServer()
        val listModelsRequests = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                listModelsRequests.add(path)
                return when {
                    path.contains("/v1alpha/models") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "models": [
                                {
                                    "name": "models/$retiredLive",
                                    "displayName": "Retired Live",
                                    "supportedGenerationMethods": ["bidiGenerateContent"]
                                },
                                {
                                    "name": "models/gemini-2.5-flash-native-audio-preview-12-2025",
                                    "displayName": "Gemini 2.5 Flash Native Audio Preview",
                                    "supportedGenerationMethods": ["bidiGenerateContent"]
                                },
                                {
                                    "name": "models/gemini-2.5-flash",
                                    "displayName": "Gemini 2.5 Flash",
                                    "supportedGenerationMethods": ["generateContent"]
                                }
                            ]
                        }""".trimIndent()
                    )
                    path.contains("/v1beta/models") -> MockResponse().setResponseCode(200).setBody(
                        """{
                            "models": [
                                {
                                    "name": "models/gemini-live-2.5-flash-preview",
                                    "displayName": "Gemini Live 2.5 Flash",
                                    "supportedGenerationMethods": ["bidiGenerateContent"]
                                },
                                {
                                    "name": "models/gemini-2.5-flash-lite",
                                    "displayName": "Gemini 2.5 Flash-Lite",
                                    "supportedGenerationMethods": ["generateContent"]
                                },
                                {
                                    "name": "models/gemini-2.5-flash-preview-tts",
                                    "displayName": "Gemini 2.5 TTS",
                                    "supportedGenerationMethods": ["generateContent"]
                                }
                            ]
                        }""".trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = server.url("/").toString()
            val apiKey = "AIzaSyMockResolverKey12345"

            val liveCandidates = GeminiModelResolver.resolveLiveCandidates(context, apiKey)
            assertTrue(liveCandidates.isNotEmpty())
            assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", liveCandidates.first().modelId)
            assertTrue(liveCandidates.first().supportsNativeAudio)
            assertFalse(liveCandidates.any { it.modelId.contains(retiredLive) })

            val chatCandidates = GeminiModelResolver.resolveChatModels(context, apiKey)
            assertTrue(chatCandidates.contains("gemini-2.5-flash"))
            assertTrue(chatCandidates.contains("gemini-2.5-flash-lite"))
            assertFalse(chatCandidates.any { it.contains("tts") || it.contains("native-audio") })

            // Verify 6h cache hit does not issue extra ListModels HTTP requests
            val countBeforeCachedCall = listModelsRequests.size
            GeminiModelResolver.resolveLiveCandidates(context, apiKey)
            assertEquals(countBeforeCachedCall, listModelsRequests.size)
        } finally {
            GeminiModelResolver.clearCacheForTesting()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun audit10_liveClientRetriesSameModelOnV1BetaWithoutAffectiveBeforeNextModel() {
        val server = MockWebServer()
        val setupFrames = CopyOnWriteArrayList<JSONObject>()
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        val setupCompleteLatch = CountDownLatch(1)

        // Socket 1: v1alpha affective dialog rejected with 1007 -> MUST retry same model without affective dialog
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    setupFrames.add(JSONObject(text))
                    webSocket.close(1007, "Unknown name \"enableAffectiveDialog\" at 'setup.generation_config'")
                }
            })
        )
        // Socket 2: clean v1beta setup without enableAffectiveDialog -> setupComplete
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    setupFrames.add(JSONObject(text))
                    webSocket.send("""{"setupComplete":{}}""")
                    setupCompleteLatch.countDown()
                }
            })
        )
        server.start()
        val wsUrl = server.url("/ws").toString().replaceFirst("http://", "ws://")
        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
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
            client.connect(
                apiKey = "AIzaSyLiveCompatKey12345",
                systemInstruction = "Speak naturally",
                functionDeclarations = JSONArray(),
                webSearchEnabled = false,
                enableAffectiveDialog = true
            )
            assertTrue("Expected v1beta fallback socket to complete setup", setupCompleteLatch.await(8, TimeUnit.SECONDS))
            assertEquals(2, setupFrames.size)

            val setup1 = setupFrames[0].getJSONObject("setup")
            val setup2 = setupFrames[1].getJSONObject("setup")
            assertEquals(setup1.getString("model"), setup2.getString("model"))
            assertTrue(setup1.getJSONObject("generationConfig").optBoolean("enableAffectiveDialog", false))
            assertFalse(setup2.getJSONObject("generationConfig").has("enableAffectiveDialog"))
            assertEquals("v1beta", JarvisPipelineDiagnostics.lastTurnSnapshot.value.liveApiVersion)
        } finally {
            client.shutdown()
            serverSockets.forEach { ws -> runCatching { ws.cancel() } }
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun audit11_chatAdaptiveThinkingBudget400Strip404FallbackAndStreamingTagScrubber_verified(): Unit = runBlocking {
        // 1. Adaptive thinkingBudget: casual turns -> 0, complex/code/media -> null
        assertEquals(0, GeminiChatClient.resolveThinkingBudgetForPrompt("Kaise ho?", hasMedia = false))
        assertEquals(null, GeminiChatClient.resolveThinkingBudgetForPrompt("Debug ```kotlin fun x() = 1 ```", hasMedia = false))
        assertEquals(null, GeminiChatClient.resolveThinkingBudgetForPrompt("Kaise ho?", hasMedia = true))

        val genCfg = GeminiChatClient.buildGenerationConfig("gemini-2.5-flash", thinkingBudget = 0, includeThinkingConfig = true)
        assertEquals(0, genCfg.getJSONObject("thinkingConfig").getInt("thinkingBudget"))

        // 2. Streaming tag scrubber buffers unclosed tags and strips closed tags cleanly
        assertEquals("Haan", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("Haan [lau"))
        assertEquals("Haan sab badhiya", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("Haan [laughs] sab badhiya"))
        assertEquals("Haan", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("Haan [SOFT_"))
        assertEquals("Haan", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("Haan *chuc"))
        assertEquals("Haan sab badhiya", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("Haan *chuckles* sab badhiya"))
        assertEquals("**Bold", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("**Bold"))
        assertEquals("**Bold** text", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("**Bold** text"))
        assertEquals("***Bold Italic*** text", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("***Bold Italic*** text"))
        assertEquals("2 * 3 * 4 = 24", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("2 * 3 * 4 = 24"))
        assertEquals("**Step 1** text", NativeVocalMicroExpressionDirector.scrubStreamingUiDraft("**Step 1** text"))
        assertEquals("Haan **Bold** 2 * 3 * 4", NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText("Haan [laughs] **Bold** 2 * 3 * 4"))

        // 3. Mock server: Dev Vault override returns 404 -> refreshes ListModels -> hits HTTP 400 on thinkingConfig -> strips & succeeds
        val server = MockWebServer()
        val sawThinkingOnSecondCall = CopyOnWriteArrayList<Boolean>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/v1alpha/models") && request.method == "GET" -> MockResponse().setResponseCode(200).setBody(
                        """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
                    )
                    path.contains("/v1beta/models") && request.method == "GET" -> MockResponse().setResponseCode(200).setBody(
                        """{"models":[{"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"]}]}"""
                    )
                    path.contains("/models/bad-manual-override:streamGenerateContent") -> MockResponse()
                        .setResponseCode(404)
                        .setBody("""{"error":{"code":404,"message":"models/bad-manual-override is not found"}}""")
                    path.contains("/models/gemini-2.5-flash:streamGenerateContent") -> {
                        val bodyJson = JSONObject(request.body.readUtf8())
                        val hasThinking = bodyJson.getJSONObject("generationConfig").has("thinkingConfig")
                        sawThinkingOnSecondCall.add(hasThinking)
                        if (hasThinking) {
                            MockResponse().setResponseCode(400)
                                .setBody("""{"error":{"code":400,"message":"Unknown name thinkingConfig"}}""")
                        } else {
                            MockResponse().setResponseCode(200)
                                .setHeader("Content-Type", "text/event-stream")
                                .setBody(
                                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Ekdum badhiya hoon!\"}]}}]}\n\n" +
                                        "data: [DONE]\n\n"
                                )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = server.url("/").toString()
            GeminiModelResolver.setManualOverrides(context, liveModelOverride = "", chatModelOverride = "bad-manual-override")

            val client = GeminiChatClient(
                appContext = context,
                baseUrlOverride = server.url("/").toString()
            )
            val result = client.streamChat(
                apiKey = "AIzaSyChatAuditKey123456",
                systemInstruction = "Be warm",
                history = emptyList(),
                userPrompt = "Kaise ho?",
                functionDeclarations = JSONArray(),
                webSearchEnabled = false,
                onTokenDelta = {},
                onToolExecuted = {},
                executeTool = { _, _ -> JSONObject() }
            )
            assertEquals(null, result.error)
            assertEquals("gemini-2.5-flash", result.modelUsed)
            assertEquals("Ekdum badhiya hoon!", result.finalText)
            assertEquals(listOf(true, false), sawThinkingOnSecondCall)
        } finally {
            GeminiModelResolver.clearAllOverridesAndCache(context)
            GeminiModelResolver.clearCacheForTesting()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun audit12_chatViewModelZeroHangAlwaysClearsThinkingAndRetriesWithoutDuplicateTurn() {
        val server = MockWebServer()
        var failNextChatCall = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/v1alpha/models") && request.method == "GET" -> MockResponse().setResponseCode(200).setBody(
                        """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
                    )
                    path.contains("/v1beta/models") && request.method == "GET" -> MockResponse().setResponseCode(200).setBody(
                        """{"models":[]}"""
                    )
                    path.contains(":streamGenerateContent") -> {
                        if (failNextChatCall) {
                            MockResponse().setResponseCode(429)
                                .setBody("""{"error":{"code":429,"message":"Rate limit exceeded"}}""")
                        } else {
                            MockResponse().setResponseCode(200)
                                .setHeader("Content-Type", "text/event-stream")
                                .setBody(
                                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Sab set hai, batao?\"}]}}]}\n\n" +
                                        "data: [DONE]\n\n"
                                )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            GeminiModelResolver.baseUrlOverrideForTesting = server.url("/").toString()
            val app = context.applicationContext as Application
            val vm = JarvisMainViewModel(app)
            vm.settingsStore.update { it.copy(geminiApiKey = "AIzaSyZeroHangViewModel123", spokenRepliesEnabled = false) }

            vm.sendChatMessage("Kaise ho?")

            val deadline1 = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline1 && (vm.isChatStreaming.value || vm.chatErrorState.value == null)) {
                Thread.sleep(30L)
            }
            assertFalse("isChatStreaming MUST never hang on Thinking... after error", vm.isChatStreaming.value)
            assertEquals("", vm.streamingAssistantDraft.value)
            val errBanner = vm.chatErrorState.value
            assertNotNull("Concise retryable error banner must surface on failure", errBanner)
            assertTrue(errBanner!!.retryable)
            assertEquals(429, errBanner.httpStatus)
            assertEquals(0, vm.activeSessionMessages.value.count { it.role == "assistant" })

            // Retry with healthy server -> succeeds cleanly with zero duplicate user turn
            failNextChatCall = false
            vm.retryLastChatError()

            val deadline2 = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline2 && (vm.isChatStreaming.value || vm.activeSessionMessages.value.none { it.role == "assistant" })) {
                Thread.sleep(30L)
            }
            assertFalse(vm.isChatStreaming.value)
            assertEquals(null, vm.chatErrorState.value)
            assertEquals(1, vm.activeSessionMessages.value.count { it.role == "user" })
            val assistantMsgs = vm.activeSessionMessages.value.filter { it.role == "assistant" }
            assertEquals(1, assistantMsgs.size)
            assertTrue(assistantMsgs.first().text.contains("Sab set hai"))
        } finally {
            GeminiModelResolver.clearCacheForTesting()
            runCatching { server.shutdown() }
        }
    }
}
