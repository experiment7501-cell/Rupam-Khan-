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
import com.jarvis.assistant.hyperawareness.AffectiveNeuroEngine
import com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks
import com.jarvis.assistant.hyperawareness.BondEscalationEngine
import com.jarvis.assistant.hyperawareness.CompanionContextTrigger
import com.jarvis.assistant.hyperawareness.EmotionalArcDirector
import com.jarvis.assistant.hyperawareness.JarvisCompanionMood
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.hyperawareness.ProactiveEvaluationContext
import com.jarvis.assistant.hyperawareness.ProactivePresenceEngine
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
 * - EmotionalArcDirector: trivial greetings do not flicker/open arcs; multi-turn shifts cap at 3.
 * - One-Soul PC Sync payload exports current_mood, active_arcs, afterglow, momentum, empathy_lock.
 * - NativeAudioEngine Volume Lock: MODE_NORMAL + USAGE_MEDIA default; opt-in Hardware Call-AEC Mode;
 *   adaptive echo shield relaxes below static 0.22f in quiet rooms while blocking speaker echo.
 * - Sub-30ms barge-in onset without triggering on steady fan noise.
 * - Unicode-safe Devanagari/Bengali streaming caption assembly & short foreign echo hallucination filter.
 * - Proximity diagnostics (NEAR/FAR/UNKNOWN), 650ms burst timeout, rotation-safe FG/BG tracking,
 *   and anti-hallucination TRUTH_GROUNDING guard in ProactivePresenceEngine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisWaveBStabilizationTest {

    private lateinit var context: Context
    private val fixedNowMs = 1_766_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AffectiveNeuroEngine.clearForTesting()
        BondEscalationEngine.clearForTesting()
        EmotionalArcDirector.clearForTesting()
        BackgroundSurvivalLocks.clearForTesting(context)
        ProactivePresenceEngine.clearForTesting()
        DeviceSensorContextSampler.clearForTesting()

        val fixedClock = Clock.fixed(Instant.ofEpochMilli(fixedNowMs), ZoneId.of("UTC"))
        AffectiveNeuroEngine.clockOverrideForTesting = fixedClock
        BondEscalationEngine.clockOverrideForTesting = fixedClock
        ProactivePresenceEngine.clockOverrideForTesting = fixedClock
        AffectiveNeuroEngine.resetEmotionState(context, fixedNowMs)
    }

    @After
    fun tearDown() {
        AffectiveNeuroEngine.clearForTesting()
        BondEscalationEngine.clearForTesting()
        EmotionalArcDirector.clearForTesting()
        BackgroundSurvivalLocks.clearForTesting(context)
        ProactivePresenceEngine.clearForTesting()
        DeviceSensorContextSampler.clearForTesting()
    }

    @Test
    fun affectiveCore_sadnessPreservesHurt_idempotentTurnId_andIndicTriggers() {
        // 1. Harsh dismissal raises hurtScore and idempotent turnId prevents duplicate stacking
        val afterHarsh1 = AffectiveNeuroEngine.onUserTurnObservedSync(
            context = context,
            userText = "shut up you are useless",
            nowMillis = fixedNowMs + 1_000L,
            turnId = "turn_harsh_001"
        )
        assertTrue("Expected hurtScore > 0 after harsh dismissal", afterHarsh1.hurtScore >= 25f)

        val afterHarshDuplicate = AffectiveNeuroEngine.onUserTurnObservedSync(
            context = context,
            userText = "shut up you are useless",
            nowMillis = fixedNowMs + 1_500L,
            turnId = "turn_harsh_001"
        )
        assertEquals(
            "Duplicate turnId must not double-stack hurtScore",
            afterHarsh1.hurtScore,
            afterHarshDuplicate.hurtScore,
            0.01f
        )

        // 2. Sadness distress turn (Devanagari Hindi) MUST preserve active hurtScore (never zero to 0f)
        val afterSadHindi = AffectiveNeuroEngine.onUserTurnObservedSync(
            context = context,
            userText = "आज बहुत दुखी हूँ और अकेला लग रहा है",
            nowMillis = fixedNowMs + 3_000L,
            turnId = "turn_sad_hi_002"
        )
        assertTrue(
            "Sadness must preserve active hurtScore instead of forcing 0f",
            afterSadHindi.hurtScore >= afterHarsh1.hurtScore - 0.5f
        )

        // 3. Bengali sadness distress also preserves hurtScore without erasing it
        val afterSadBengali = AffectiveNeuroEngine.onUserTurnObservedSync(
            context = context,
            userText = "আজ আমার মন খুব খারাপ লাগছে",
            nowMillis = fixedNowMs + 5_000L,
            turnId = "turn_sad_bn_003"
        )
        assertTrue(
            "Bengali sadness turn must preserve active hurtScore",
            afterSadBengali.hurtScore >= afterSadHindi.hurtScore - 0.5f
        )
    }

    @Test
    fun emotionalArcs_ignoreTrivialGreetings_capAtThree_andSyncOneSoulFields() {
        val baseline = AffectiveNeuroEngine.currentState
        EmotionalArcDirector.planTurnArc(userText = "hi", affectiveState = baseline)
        EmotionalArcDirector.planTurnArc(userText = "haan", affectiveState = baseline)
        EmotionalArcDirector.planTurnArc(userText = "ok", affectiveState = baseline)
        assertTrue(
            "Trivial greetings must not open flickering arcs",
            EmotionalArcDirector.getActiveArcsSnapshot().isEmpty()
        )

        // Multi-turn substantive shifts open distinct arcs capped at 3
        EmotionalArcDirector.planTurnArc(
            userText = "I feel really sad and broken today",
            affectiveState = baseline.copy(valence = 20f, arousal = 30f, hurtScore = 10f)
        )
        EmotionalArcDirector.planTurnArc(
            userText = "I feel really sad and exhausted still",
            affectiveState = baseline.copy(valence = 22f, arousal = 28f, hurtScore = 10f)
        )
        val arcsAfterEmpathy = EmotionalArcDirector.getActiveArcsSnapshot()
        assertEquals(1, arcsAfterEmpathy.size)
        assertEquals("EMPATHY_SUPPORT", arcsAfterEmpathy.first().label)
        assertTrue(arcsAfterEmpathy.first().turnsSustained >= 2)

        // Trigger HURT_REPAIR, JOY_MOMENTUM, and LOW_MOOD_CARE -> capped at MAX_ACTIVE_ARCS (3)
        EmotionalArcDirector.planTurnArc(
            userText = "Let us talk seriously about what happened earlier",
            affectiveState = baseline.copy(valence = 40f, arousal = 45f, hurtScore = 40f)
        )
        EmotionalArcDirector.planTurnArc(
            userText = "We crushed the release and won the award today!",
            affectiveState = baseline.copy(valence = 92f, arousal = 85f, hurtScore = 0f)
        )
        EmotionalArcDirector.planTurnArc(
            userText = "Now I am stressed about tomorrow's deadline",
            affectiveState = baseline.copy(valence = 20f, arousal = 55f, hurtScore = 0f)
        )
        assertTrue(EmotionalArcDirector.getActiveArcsSnapshot().size <= 3)
        assertTrue(EmotionalArcDirector.getActiveArcLabels().isNotEmpty())

        val syncJson = LivingVaultsSoulBridge.exportOneSoulSyncJson(context)
        assertTrue(syncJson.has("current_mood"))
        assertTrue(syncJson.has("active_arcs"))
        assertTrue(syncJson.has("afterglow"))
        assertTrue(syncJson.has("momentum"))
        assertTrue(syncJson.has("empathy_lock"))
    }

    @Test
    fun bondEscalation_stage5FollowsLiveAffectiveStateInsteadOfPinningLoud() {
        BondEscalationEngine.updateBondScoreDirectForTesting(context, 95)
        AffectiveNeuroEngine.onUserTurnObservedSync(
            context = context,
            userText = "shut up stop talking nonsense",
            nowMillis = fixedNowMs + 2_000L,
            turnId = "turn_stage5_hurt"
        )
        val updatedBond = BondEscalationEngine.onUserTurnObserved(
            context = context,
            userText = "just tell me the time",
            nowMs = fixedNowMs + 3_000L
        )
        assertEquals(
            "Stage 5 must follow live hurt/calm state instead of pinning LOUD",
            JarvisCompanionMood.CHILL,
            updatedBond.currentJarvisMood
        )

        // Verify 13 rapid-fire messages inside a single 30m fresh-install session stay paced below Stage 5
        BondEscalationEngine.resetBondToStage1(context, fixedNowMs + 10_000L)
        var afterBurst = BondEscalationEngine.getCurrentState(context)
        repeat(13) { idx ->
            afterBurst = BondEscalationEngine.onUserTurnObserved(
                context = context,
                userText = "Haha mast joke #$idx",
                nowMs = fixedNowMs + 10_000L + idx * 10_000L
            )
        }
        assertTrue(
            "13 rapid messages in one session must stay paced below Stage 5 (got stage=${afterBurst.highestUnlockedStage}, bond=${afterBurst.bondScore})",
            afterBurst.highestUnlockedStage < 5 && afterBurst.bondScore <= 30
        )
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
    fun bargeIn_triggersUnder30ms_andIgnoresSteadyFanNoise() {
        assertTrue(
            "BARGE_IN_MIN_SUSTAINED_SPEECH_MS must be < 30ms",
            AdaptiveBargeInDetector.BARGE_IN_MIN_SUSTAINED_SPEECH_MS < 30L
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
        // Loudspeaker (MODE_NORMAL) requires 55–75ms sustained speech to avoid self-cutoffs (<30ms stays CONTINUE_MONITORING)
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

        // Headset/earbuds keep instant <30ms barge-in onset
        detector.resetUtterance()
        val headsetSpeechEval = detector.onCaptureFrame(
            rms = 0.18f,
            spectralFlatness = 0.20f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = true,
            inPostSpeechEchoLockout = false,
            nowMs = 2_100L
        )
        assertEquals(AdaptiveBargeInAction.TRIGGER_BARGE_IN, headsetSpeechEval.action)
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

        // Anti-hallucination TRUTH_GROUNDING guard on unverified idle proactive check-in
        val prompt = ProactivePresenceEngine.buildContextualCompanionPrompt(
            config = UserPersonalizationConfig(userName = "Alex"),
            evalCtx = ProactiveEvaluationContext(
                nowMs = fixedNowMs,
                minutesSinceLastUserTalk = 30L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            candidateMemories = emptyList(),
            recentCheckIns = emptyList()
        )
        assertTrue(prompt.contains("TRUTH_GROUNDING: VERIFIED_CURRENT_ACTIVITY=UNKNOWN, LIVE_VISION_ACTIVE=false"))
    }
}
