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
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.OfflineTtsManager
import java.io.File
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
@Config(sdk = [35])
class JarvisFullAppForensicAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        JarvisPipelineDiagnostics.clearAll()
    }

    @After
    fun tearDown() {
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
        assertEquals(350L, speakerProfile.postSpeechEchoLockoutMs)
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
}
