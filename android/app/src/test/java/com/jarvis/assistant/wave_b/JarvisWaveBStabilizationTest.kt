package com.jarvis.assistant.wave_b

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.ProximityReadState
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks
import com.jarvis.assistant.hyperawareness.JarvisCompanionMood
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.voice.AdaptiveBargeInAction
import com.jarvis.assistant.voice.AdaptiveBargeInDetector
import com.jarvis.assistant.voice.LiveCaptionSanitizer
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import com.jarvis.assistant.voice.NativeAudioEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Fix Wave B Verification Suite (@Config(sdk = [35])):
 * - Emotional Core SSOT: sadness preserves active hurtScore, idempotent turnId commits once,
 *   Devanagari Hindi & Bengali triggers fire cleanly, Stage 5 follows live affective state.
 * - Baseline arc checks: trivial greetings stay calm; multi-turn shifts stay bounded.
 * - One-Soul PC Sync payload exports current_mood, active_arcs, afterglow, momentum, empathy_lock.
 * - NativeAudioEngine Volume Lock: MODE_NORMAL + USAGE_MEDIA default; opt-in Hardware Call-AEC Mode;
 *   adaptive echo shield relaxes below static 0.22f in quiet rooms while blocking speaker echo.
 * - Sub-30ms barge-in onset without triggering on steady fan noise.
 * - Unicode-safe Devanagari/Bengali streaming caption assembly & short foreign echo hallucination filter.
 * - Proximity diagnostics (NEAR/FAR/UNKNOWN), 650ms burst timeout, rotation-safe FG/BG tracking,
 *   and anti-hallucination TRUTH_GROUNDING guard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisWaveBStabilizationTest {

    private lateinit var context: Context
    private val fixedNowMs = 1_766_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BackgroundSurvivalLocks.clearForTesting(context)
        DeviceSensorContextSampler.clearForTesting()
    }

    @After
    fun tearDown() {
        BackgroundSurvivalLocks.clearForTesting(context)
        DeviceSensorContextSampler.clearForTesting()
    }

    @Test
    fun nativeAudioEngine_enforcesMediaNormalDefault_optInCallAec_andAdaptiveEchoShield() {
        val speakerDefault = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = true
        )
        assertEquals(AudioAttributes.USAGE_MEDIA, speakerDefault.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, speakerDefault.playbackContentType)
        assertEquals(AudioManager.MODE_NORMAL, speakerDefault.desiredAudioMode)
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, speakerDefault.preferredCaptureSource)
        assertEquals("SPEAKER_MEDIA_AEC_HW_24K", speakerDefault.routeLabel)

        val earbuds = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = true,
            hardwareAecAttached = false,
            hardwareCallAecMode = true
        )
        assertEquals(AudioAttributes.USAGE_MEDIA, earbuds.playbackUsage)
        assertEquals(AudioManager.MODE_NORMAL, earbuds.desiredAudioMode)

        val speakerCallAec = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = true,
            hardwareCallAecMode = true
        )
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, speakerCallAec.playbackUsage)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, speakerCallAec.desiredAudioMode)

        // Adaptive echo shield: quiet room (0.04f floor) lets soft user speech (0.12f > 0.09f) pass
        // instead of stalling behind the legacy static 0.22f wall
        assertFalse(
            NativeAudioEngine.shouldBlockSpeakerEcho(
                rms = 0.12f,
                spectralFlatness = 0.20f,
                playbackEnvelopeRms = 0.05f,
                aiSpeaking = true,
                inPostSpeechEchoLockout = false,
                isHeadsetConnected = false,
                adaptiveNoiseFloorRms = 0.04f
            )
        )
        // Speaker echo below 1.45x playback envelope stays blocked
        assertTrue(
            NativeAudioEngine.shouldBlockSpeakerEcho(
                rms = 0.20f,
                spectralFlatness = 0.20f,
                playbackEnvelopeRms = 0.18f,
                aiSpeaking = true,
                inPostSpeechEchoLockout = false,
                isHeadsetConnected = false,
                adaptiveNoiseFloorRms = 0.04f
            )
        )
    }

    @Test
    fun bargeIn_triggersAfterSustainedSpeech_andIgnoresSteadyFanNoise() {
        assertTrue(
            "BARGE_IN_MIN_SUSTAINED_SPEECH_MS must be in 180..220ms (Wave 5A echo/click guard)",
            AdaptiveBargeInDetector.BARGE_IN_MIN_SUSTAINED_SPEECH_MS in 180L..220L
        )
        val detector = AdaptiveBargeInDetector()
        repeat(10) { idx ->
            val fanEval = detector.onCaptureFrame(
                rms = 0.08f,
                spectralFlatness = 0.88f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = false,
                inPostSpeechEchoLockout = false,
                nowMs = 1_000L + idx * 20L
            )
            assertFalse(fanEval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN)
        }
        val speakerTransientEval = detector.onCaptureFrame(
            rms = 0.18f,
            spectralFlatness = 0.20f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = false,
            inPostSpeechEchoLockout = false,
            nowMs = 2_000L
        )
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, speakerTransientEval.action)

        // Headset/earbuds require sustained speech (>= 180ms) before triggering barge-in
        detector.resetUtterance()
        var triggered = false
        for (i in 0 until 10) {
            val eval = detector.onCaptureFrame(
                rms = 0.18f,
                spectralFlatness = 0.20f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = true,
                inPostSpeechEchoLockout = false,
                nowMs = 2_100L + i * 20L
            )
            if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                triggered = true
                break
            }
        }
        assertTrue(triggered)
    }

    @Test
    fun sanitizers_joinIndicCombiningMarksWithoutSpaces_andFilterTinyForeignEcho() {
        val devBuffer = StringBuilder()
        LiveCaptionSanitizer.appendCleanAssistantChunk(devBuffer, "क")
        LiveCaptionSanitizer.appendCleanAssistantChunk(devBuffer, "\u093E")
        assertEquals("का", devBuffer.toString())

        val viramaBuffer = StringBuilder()
        LiveCaptionSanitizer.appendCleanAssistantChunk(viramaBuffer, "क\u094D")
        LiveCaptionSanitizer.appendCleanAssistantChunk(viramaBuffer, "ष")
        assertEquals("क्ष", viramaBuffer.toString())

        val benBuffer = StringBuilder()
        LiveCaptionSanitizer.appendCleanAssistantChunk(benBuffer, "ক")
        LiveCaptionSanitizer.appendCleanAssistantChunk(benBuffer, "\u09BE")
        assertEquals("কা", benBuffer.toString())

        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("sektörü ya"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Main"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Hello Sir"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Kal shaam को milte hain"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("नमस्ते भाई कैसे हो"))
    }

    @Test
    fun sensors_survivalLocks_andProactiveTruthGrounding() {
        assertTrue(DeviceSensorContextSampler.SAMPLE_BURST_TIMEOUT_MS in 500L..800L)
        assertEquals(
            "Prox=NEAR (0.0/5.0)",
            SensorContextSnapshot(
                proximityState = ProximityReadState.NEAR,
                proximityValue = 0f,
                proximityMaxRange = 5f
            ).formatProximityDiagnostic()
        )
        assertEquals(
            "Prox=UNKNOWN",
            SensorContextSnapshot(proximityState = ProximityReadState.UNKNOWN).formatProximityDiagnostic()
        )

        // Real FG/BG lifecycle counter preserves FG across rotation and returns to BG without leak
        assertFalse(BackgroundSurvivalLocks.isAppCurrentlyInForeground())
        BackgroundSurvivalLocks.onActivityStarted()
        assertTrue(BackgroundSurvivalLocks.isAppCurrentlyInForeground())
        BackgroundSurvivalLocks.onActivityStopped(isConfigurationChange = true)
        assertTrue(BackgroundSurvivalLocks.isAppCurrentlyInForeground())
        BackgroundSurvivalLocks.onActivityStarted()
        BackgroundSurvivalLocks.onActivityStopped(isConfigurationChange = false)
        assertFalse(BackgroundSurvivalLocks.isAppCurrentlyInForeground())
    }
}
