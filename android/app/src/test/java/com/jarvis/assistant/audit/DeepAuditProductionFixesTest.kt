package com.jarvis.assistant.audit

import android.content.Context
import android.media.AudioAttributes
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.AudioSessionCoordinator
import com.jarvis.assistant.hyperawareness.ConversationalHyperAwarenessEngine
import com.jarvis.assistant.hyperawareness.DirectedSpeechGate
import com.jarvis.assistant.hyperawareness.JarvisGlobalArbitrator
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessState
import com.jarvis.assistant.hyperawareness.MemoryTopicHasher
import com.jarvis.assistant.hyperawareness.Phase4DryRunSimulator
import com.jarvis.assistant.hyperawareness.ProactiveCheckInOutcome
import com.jarvis.assistant.hyperawareness.ProactiveCheckInRecord
import com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
import com.jarvis.assistant.reminders.JarvisPrimaryVoiceEngine
import com.jarvis.assistant.reminders.ReminderVoiceCacheManager
import com.jarvis.assistant.reminders.ReminderVoiceSynthesizer
import com.jarvis.assistant.speech.OfflineCommandRouter
import com.jarvis.assistant.voice.OfflineTtsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeepAuditProductionFixesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanAllState()
    }

    @After
    fun tearDown() {
        cleanAllState()
    }

    private fun cleanAllState() {
        val appCtx = context.applicationContext
        ConversationalHyperAwarenessEngine.clearForTesting()
        VoiceHardwareResilienceManager.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = null
        JarvisPrimaryVoiceEngine.clearTestingOverrides()
        JarvisAutonomousDatabase.getInstance(appCtx).clearAllData()
        runBlocking {
            UserConfigRepository.getInstance(appCtx).resetToDefaults()
        }
    }

    // ── Fix 1: Instant Zero-Talk Barge-In & Action Stop Distinction ──

    @Test
    fun bargeIn_multilingualHoldCuesTriggerSilentHold_whileActionStopCommandsStillRoute() {
        val holdCues = listOf(
            "chup",
            "chup raho",
            "chup ho ja",
            "chup kar",
            "chup koro",
            "ruk",
            "ruk ja",
            "ruko",
            "shant",
            "bas kar",
            "stop",
            "stop talking",
            "stop speaking",
            "stop it",
            "hold on",
            "quiet",
            "thamo",
            "चुप",
            "चुप रहो",
            "रुक जा",
            "शांत",
            "बस कर",
            "চুপ",
            "থামো"
        )
        for (cue in holdCues) {
            assertTrue("Expected hold cue for \"$cue\"", DirectedSpeechGate.isHoldOrSilenceCue(cue))
            assertNull(
                "OfflineCommandRouter must suppress hold cue \"$cue\"",
                OfflineCommandRouter.parse(cue, AssistantLanguage.ENGLISH)
            )
        }

        // Action commands containing "stop" must NOT be hijacked as silence hold
        val actionStops = listOf(
            "stop music",
            "stop the song",
            "stop timer",
            "stop alarm",
            "stop playback",
            "stop spotify"
        )
        for (cmd in actionStops) {
            assertFalse("Action command \"$cmd\" must NOT trigger silence hold", DirectedSpeechGate.isHoldOrSilenceCue(cmd))
        }
        val stopMusicIntent = OfflineCommandRouter.parse("stop music", AssistantLanguage.ENGLISH)
        assertNotNull("stop music must still route to media control", stopMusicIntent)
        assertEquals("control_device", stopMusicIntent?.toolName)
        assertEquals("media_play_pause", stopMusicIntent?.args?.optString("action"))

        // Live FSM transition -> SILENT_HOLD suppresses audio output, then "oye jarvis" resumes
        val sandbox = ConversationalHyperAwarenessEngine.createIsolatedSandbox()
        sandbox.resetToActiveDialogue("test_init")
        val holdDecision = sandbox.onIncomingSpeech("chup raho")
        assertEquals(LiveVoiceAwarenessState.SILENT_HOLD, holdDecision.stateAfter)
        assertTrue(holdDecision.shouldFlushTtsAndCancelJobImmediately)
        assertFalse(holdDecision.shouldForwardToLlm)
        assertTrue(sandbox.shouldSuppressAssistantAudioOutput())

        val wakeDecision = sandbox.onIncomingSpeech("oye jarvis")
        assertEquals(LiveVoiceAwarenessState.ACTIVE_DIALOGUE, wakeDecision.stateAfter)
        assertTrue(wakeDecision.shouldForwardToLlm)
        assertFalse(sandbox.shouldSuppressAssistantAudioOutput())
    }

    @Test
    fun llmControlTagAndSpokenNoiseFilter_suppressesEmbeddedSilentTagsAndHoldNoise() {
        val midSentenceHold = DirectedSpeechGate.parseAndStripLlmResponse("Okay [SILENT_HOLD]")
        assertFalse(midSentenceHold.shouldSpeak)
        assertEquals("", midSentenceHold.cleanedText)
        assertEquals(com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HOLD, midSentenceHold.tag)

        val midHumanTalk = DirectedSpeechGate.parseAndStripLlmResponse("Wait [SILENT_HUMAN_TALK] sure")
        assertFalse(midHumanTalk.shouldSpeak)
        assertEquals("", midHumanTalk.cleanedText)
        assertEquals(com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HUMAN_TALK, midHumanTalk.tag)

        assertTrue(DirectedSpeechGate.isSpokenHoldNoiseOnly("hold"))
        assertTrue(DirectedSpeechGate.isSpokenHoldNoiseOnly("static"))
        assertTrue(DirectedSpeechGate.isSpokenHoldNoiseOnly("Silent hold."))
        assertFalse(DirectedSpeechGate.isSpokenHoldNoiseOnly("Hold on, I checked your calendar and found two meetings."))
    }

    // ── Fix 3: Original JARVIS Voice Unification & Safe Fallback ──

    @Test
    fun primaryVoiceEngine_usesOriginalJarvisWavWithRetry_andOnlyFallsBackOnFailure() = runBlocking {
        assertTrue(
            "Reminder live fallback timeout must allow mobile neural TTS (>= 8000ms)",
            ReminderVoiceCacheManager.LIVE_FALLBACK_TIMEOUT_MS >= 8_000
        )

        val synthAttempts = AtomicInteger(0)
        val wavPlays = AtomicInteger(0)
        val ttsFallbacks = AtomicInteger(0)
        val chimeFallbacks = AtomicInteger(0)
        val fakeWav = ByteArray(2048) { idx -> if (idx < 4) "RIFF"[idx].code.toByte() else 0x33 }

        // First attempt fails transiently, retry succeeds -> MUST speak Original Voice WAV with 0 local TTS
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? {
                return if (synthAttempts.incrementAndGet() == 1) null else fakeWav
            }
        }
        JarvisPrimaryVoiceEngine.wavPlaybackOverrideForTesting = { bytes, attrs ->
            wavPlays.incrementAndGet()
            bytes.size == 2048 && attrs.usage == AudioAttributes.USAGE_ASSISTANT
        }
        JarvisPrimaryVoiceEngine.ttsFallbackOverrideForTesting = { _, _, _ ->
            ttsFallbacks.incrementAndGet()
            true
        }
        JarvisPrimaryVoiceEngine.chimeFallbackOverrideForTesting = {
            chimeFallbacks.incrementAndGet()
            true
        }

        val resPrimary = JarvisPrimaryVoiceEngine.speakScript(
            context = context,
            script = "Sir, here is your 5-second test reminder.",
            languageOverride = AssistantLanguage.ENGLISH
        )
        assertTrue(resPrimary.spoken)
        assertEquals(JarvisPrimaryVoiceEngine.VoicePlaybackPath.ORIGINAL_JARVIS_WAV, resPrimary.path)
        assertEquals(2, synthAttempts.get())
        assertEquals(1, wavPlays.get())
        assertEquals(0, ttsFallbacks.get())
        assertNull("AudioSessionCoordinator owner must be released cleanly", AudioSessionCoordinator.activeOwner)

        // Both attempts fail -> strictly falls back to last-resort local TTS with diagnostic reason
        synthAttempts.set(0)
        wavPlays.set(0)
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? {
                synthAttempts.incrementAndGet()
                return null
            }
        }

        val resFallback = JarvisPrimaryVoiceEngine.speakScript(
            context = context,
            script = "Sir, offline reminder check.",
            languageOverride = AssistantLanguage.HINGLISH
        )
        assertTrue(resFallback.spoken)
        assertEquals(JarvisPrimaryVoiceEngine.VoicePlaybackPath.OFFLINE_CHIME_NOTIFICATION_FALLBACK, resFallback.path)
        assertEquals(2, synthAttempts.get())
        assertEquals(0, wavPlays.get())
        assertEquals(0, ttsFallbacks.get())
        assertEquals(1, chimeFallbacks.get())
        assertTrue(resFallback.diagnosticReason.contains("original_voice_synthesis_unavailable"))

        // Cancelled handle skips synthesis & playback cleanly
        val cancelledHandle = JarvisPrimaryVoiceEngine.PlaybackHandle().apply { cancel() }
        val resCancelled = JarvisPrimaryVoiceEngine.speakScript(
            context = context,
            script = "Should not play",
            handle = cancelledHandle
        )
        assertFalse(resCancelled.spoken)
        assertEquals(JarvisPrimaryVoiceEngine.VoicePlaybackPath.SKIPPED_OR_CANCELLED, resCancelled.path)
        JarvisPrimaryVoiceEngine.chimeFallbackOverrideForTesting = null
    }

    // ── Fix 4: SocialReceptivityScore Stuck 0 -> 70 Recovery & SQLite v17 ──

    @Test
    fun socialReceptivityScore_defaultsTo70_recoversStuckZeroWithoutDismissals_andPreservesRealZero() = runBlocking {
        assertEquals(17, JarvisAutonomousDatabase.DB_VERSION)
        assertEquals(70, UserPersonalizationConfig().socialReceptivityScore)

        val db = JarvisAutonomousDatabase.getInstance(context)
        assertFalse(db.hasAnyCompanionDismissalHistory())

        // Reset singleton via syncPrefs + clean DB -> simulate stuck score = 0 with NO dismissals
        val syncPrefs = context.getSharedPreferences("jarvis_autoreply_sync_prefs_v1", Context.MODE_PRIVATE)
        syncPrefs.edit()
            .clear()
            .putInt("phase4_social_receptivity_score", 0)
            .remove("phase4_zero_receptivity_migrated_v1")
            .commit()

        val repoClass = UserConfigRepository::class.java
        val instanceField = repoClass.getDeclaredField("INSTANCE").apply { isAccessible = true }
        instanceField.set(null, null)

        val recoveredRepo = UserConfigRepository.getInstance(context)
        delay(250L)
        assertEquals(
            "Stuck 0/100 without any dismissal history must auto-recover to 70",
            70,
            recoveredRepo.currentConfig.socialReceptivityScore
        )

        // Reset both DataStore and syncPrefs cleanly, then record a real TOLD_CHUP dismissal + score = 0
        recoveredRepo.resetToDefaults()
        delay(100L)
        db.recordProactiveCheckIn(
            ProactiveCheckInRecord(
                id = "chk_dismiss_1",
                topicHash = MemoryTopicHasher.encodeWithVibePrefix("abc123", null),
                contextTrigger = "IDLE",
                openerText = "Hey Sir",
                userOutcome = ProactiveCheckInOutcome.TOLD_CHUP,
                timestampMillis = System.currentTimeMillis()
            )
        )
        assertTrue(db.hasAnyCompanionDismissalHistory())

        syncPrefs.edit()
            .putInt("phase4_social_receptivity_score", 0)
            .remove("phase4_zero_receptivity_migrated_v1")
            .commit()
        instanceField.set(null, null)

        val penalizedRepo = UserConfigRepository.getInstance(context)
        delay(250L)
        assertEquals(
            "Score 0 with real dismissal history must remain respected at 0",
            0,
            penalizedRepo.currentConfig.socialReceptivityScore
        )
    }

    // ── Fix 5: OfflineTtsManager Callback Safety & 6/6 Simulator Regression Check ──

    @Test
    fun offlineTtsManager_neverDropsOverwrittenOrStoppedOnDoneCallbacks_andSimulatorPassesAll6() {
        val tts = OfflineTtsManager(context)
        val firstDone = AtomicInteger(0)
        val secondDone = AtomicInteger(0)
        tts.speak("First test phrase", AssistantLanguage.ENGLISH) {
            firstDone.incrementAndGet()
        }
        tts.speak("Second test phrase", AssistantLanguage.ENGLISH) {
            secondDone.incrementAndGet()
        }
        tts.stop()
        tts.shutdown()

        assertEquals("Overwritten pre-init callback must still be invoked", 1, firstDone.get())
        assertEquals("Stopped/shutdown callback must still be invoked cleanly", 1, secondDone.get())

        val simResults = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals(6, simResults.size)
        for (res in simResults) {
            assertTrue("Scenario ${res.scenario.shortTitle} failed: ${res.summary}", res.passed)
        }
    }
}
