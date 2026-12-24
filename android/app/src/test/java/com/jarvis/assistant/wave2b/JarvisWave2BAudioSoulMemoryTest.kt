package com.jarvis.assistant.wave2b

import android.media.AudioManager
import android.media.MediaRecorder
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.MoodContagionEngine
import com.jarvis.assistant.hyperawareness.MoodContagionOutcome
import com.jarvis.assistant.hyperawareness.UserEnergyBucket
import com.jarvis.assistant.voice.AdaptiveBargeInAction
import com.jarvis.assistant.voice.AdaptiveBargeInDetector
import com.jarvis.assistant.voice.CallAndFocusPreemptionMonitor
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.SpeechConfidenceFilter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Wave 2B deterministic, zero-Thread.sleep() JVM unit tests locking:
 * 1. Turn-boundary stale transcript reset (Turn 1 "hmm" never blocks Turn 2 real speech).
 * 2. Ported Hinglish/Benglish/English SpeechConfidenceFilter & LiveTranscriptSanitizer wiring.
 * 3. AudioFX OEM double-processing guard, BT routing fallback timeout & phone-call collision guard.
 * 4. SupervisorJob child-failure isolation for service survival.
 * 5. Living Soul MoodContagionEngine pure state continuity & clamping.
 */
class JarvisWave2BAudioSoulMemoryTest {

    @Before
    fun setUp() {
        MoodContagionEngine.resetForTesting()
    }

    @After
    fun tearDown() {
        MoodContagionEngine.resetForTesting()
    }

    @Test
    fun staleBackchannelFromTurn1NeverBlocksTurn2RealSpeech() {
        val detector = AdaptiveBargeInDetector()

        // Turn 1 begins: AI starts speaking in quiet room (transitions wasAiSpeaking false -> true).
        val turn1Start = detector.onCaptureFrame(
            rms = 0.02f,
            spectralFlatness = 0.90f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = true,
            inPostSpeechEchoLockout = false,
            nowMs = 980L
        )
        assertEquals(AdaptiveBargeInAction.NO_SPEECH, turn1Start.action)

        // During active AI Turn 1, user gives a short passive "hmm" backchannel (< 240ms).
        detector.setActivePartialTranscript("hmm")
        val turn1Eval = detector.onCaptureFrame(
            rms = 0.35f,
            spectralFlatness = 0.15f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = true,
            inPostSpeechEchoLockout = false,
            nowMs = 1_000L
        )
        assertEquals(AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL, turn1Eval.action)

        // Turn boundary: AI stops speaking (turn ends) -> stale partial transcript MUST clear.
        val silentEval = detector.onCaptureFrame(
            rms = 0.02f,
            spectralFlatness = 0.90f,
            frameDurationMs = 20L,
            aiSpeaking = false,
            isHeadsetConnected = true,
            inPostSpeechEchoLockout = false,
            nowMs = 2_000L
        )
        assertEquals(AdaptiveBargeInAction.NO_SPEECH, silentEval.action)
        assertEquals("", detector.currentActivePartialTranscript())

        // Even if a stale "hmm" leaked in while AI was silent, Turn 2 start (false -> true) MUST clear it.
        detector.setActivePartialTranscript("hmm")

        // Turn 2: AI starts speaking again -> stale partial transcript cleared immediately,
        // and sustained real headset speech (>= 180ms) triggers barge-in cleanly.
        var triggered = false
        for (i in 0 until 10) {
            val eval = detector.onCaptureFrame(
                rms = 0.38f,
                spectralFlatness = 0.12f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = true,
                inPostSpeechEchoLockout = false,
                nowMs = 3_000L + i * 20L
            )
            if (i == 0) {
                assertEquals("", detector.currentActivePartialTranscript())
            }
            if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                triggered = true
                break
            }
        }
        assertTrue(triggered)
    }

    @Test
    fun explicitResetUtteranceClearsActivePartialTranscript() {
        val detector = AdaptiveBargeInDetector()
        detector.setActivePartialTranscript("haan")
        assertEquals("haan", detector.currentActivePartialTranscript())
        detector.resetUtterance()
        assertEquals("", detector.currentActivePartialTranscript())
    }

    @Test
    fun speechConfidenceFilterRejectsFillersAndMusicLyrics() {
        assertTrue(SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination("uh"))
        assertTrue(SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination("hmm..."))
        assertTrue(SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination("[music]"))
        assertTrue(SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination("la la la la"))
        assertFalse(SpeechConfidenceFilter.shouldAdmitUserTranscript("[music]", mediaActive = false))
        assertFalse(SpeechConfidenceFilter.shouldAdmitUserTranscript("la la la", mediaActive = true))
        assertFalse(
            SpeechConfidenceFilter.shouldAcceptBackgroundUtterance(
                text = "like and share subscribe to our channel",
                mediaActive = true
            )
        )
    }

    @Test
    fun speechConfidenceFilterAlwaysAcceptsUrgentCommandsAndRespectsNegationOverride() {
        assertTrue(SpeechConfidenceFilter.shouldAdmitUserTranscript("stop", mediaActive = true))
        assertTrue(SpeechConfidenceFilter.shouldAdmitUserTranscript("ruko", mediaActive = true))
        assertTrue(SpeechConfidenceFilter.shouldAdmitUserTranscript("band karo", mediaActive = true))
        assertTrue(SpeechConfidenceFilter.shouldAdmitUserTranscript("haan call karo", mediaActive = true))
        assertTrue(SpeechConfidenceFilter.shouldAdmitUserTranscript("বন্ধ করো", mediaActive = true))

        // Law 6: Negation ALWAYS overrides confirmation
        assertTrue(SpeechConfidenceFilter.isNegativeCancelUtterance("haan mat bhejo"))
        assertFalse(SpeechConfidenceFilter.isAffirmativeConfirmationUtterance("haan mat bhejo"))
        assertTrue(SpeechConfidenceFilter.isAffirmativeConfirmationUtterance("haan"))
        assertTrue(SpeechConfidenceFilter.isAffirmativeConfirmationUtterance("ok"))
    }

    @Test
    fun liveTranscriptSanitizerDropsMusicHallucinationOnUserInputOnly() {
        val dropped = LiveTranscriptSanitizer.sanitize("la la la la", isUserInput = true)
        assertEquals("", dropped.cleanText)
        assertTrue(dropped.droppedAsControlOnly)

        val urgent = LiveTranscriptSanitizer.sanitize("ruko", isUserInput = true)
        assertEquals("ruko", urgent.cleanText)
        assertFalse(urgent.droppedAsControlOnly)
    }

    @Test
    fun audioFxGuardAvoidsDoubleProcessingOnVoiceCommunicationWithActiveHwAec() {
        assertFalse(
            NativeAudioEngine.shouldAttachSoftwareNoiseAndAgc(
                audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                hardwareAecActive = true
            )
        )
        assertTrue(
            NativeAudioEngine.shouldAttachSoftwareNoiseAndAgc(
                audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
                hardwareAecActive = true
            )
        )
        assertTrue(
            NativeAudioEngine.shouldAttachSoftwareNoiseAndAgc(
                audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                hardwareAecActive = false
            )
        )
    }

    @Test
    fun bluetoothRoutingFallbackTriggersOnFailureOrTimeoutOnly() {
        assertTrue(
            NativeAudioEngine.shouldFallbackBluetoothToSpeaker(
                setDeviceSucceeded = false,
                elapsedWaitMs = 0L
            )
        )
        assertFalse(
            NativeAudioEngine.shouldFallbackBluetoothToSpeaker(
                setDeviceSucceeded = true,
                elapsedWaitMs = 3_000L
            )
        )
        assertTrue(
            NativeAudioEngine.shouldFallbackBluetoothToSpeaker(
                setDeviceSucceeded = true,
                elapsedWaitMs = NativeAudioEngine.BT_ROUTING_TIMEOUT_MS
            )
        )
    }

    @Test
    fun callPreemptionClassifierProtectsActiveCallsAndAllowsMediaCoexist() {
        assertTrue(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_IN_CALL,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertTrue(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_RINGTONE,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            CallAndFocusPreemptionMonitor.PreemptionAction.HARD_PAUSE_CALL,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_IN_CALL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            CallAndFocusPreemptionMonitor.PreemptionAction.ENTER_MEDIA_COEXIST,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
    }

    @Test
    fun supervisorJobIsolatesSingleChildFailureInServiceRuntime() = runBlocking {
        var caughtMessage: String? = null
        val handler = CoroutineExceptionHandler { _, throwable ->
            caughtMessage = throwable.message
        }
        val supervisorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)

        val failing = supervisorScope.async {
            throw IllegalStateException("transient audio fault")
        }
        val healthy = supervisorScope.async { "alive" }

        assertEquals("alive", healthy.await())
        val failedResult = runCatching { failing.await() }
        assertTrue(failedResult.isFailure)
        assertTrue(caughtMessage == null || caughtMessage == "transient audio fault")
    }

    @Test
    fun moodContagionApplyHelperUpdatesOnlyWhenAlignedAndClampsBounds() {
        val base = JarvisAffectiveStateRecord(valence = 50f, arousal = 50f)

        val unaligned = MoodContagionOutcome(
            aligned = false,
            consecutiveTurns = 1,
            bucket = UserEnergyBucket.HIGH_UPBEAT,
            appliedValenceDelta = 10f,
            appliedArousalDelta = 10f
        )
        assertEquals(base, MoodContagionEngine.applyOutcomeToAffectiveState(base, unaligned, nowMs = 9_999L))

        val aligned = MoodContagionOutcome(
            aligned = true,
            consecutiveTurns = 2,
            bucket = UserEnergyBucket.HIGH_UPBEAT,
            appliedValenceDelta = 60f,
            appliedArousalDelta = 60f
        )
        val updated = MoodContagionEngine.applyOutcomeToAffectiveState(base, aligned, nowMs = 12_345L)
        assertEquals(100f, updated.valence, 0.001f)
        assertEquals(100f, updated.arousal, 0.001f)
        assertEquals(12_345L, updated.lastInteractionAtMillis)
    }
}
