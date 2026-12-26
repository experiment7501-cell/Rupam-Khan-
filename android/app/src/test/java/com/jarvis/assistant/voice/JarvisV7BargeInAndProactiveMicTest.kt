package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.hyperawareness.DirectedSpeechClassification
import com.jarvis.assistant.hyperawareness.DirectedSpeechGate
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.UnifiedConversationMemory
import com.jarvis.assistant.hyperawareness.UnifiedDialogueSurface
import com.jarvis.assistant.pcautomation.PcTunnelBackgroundGuardian
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV7BargeInAndProactiveMicTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
        ProactiveFollowUpMicController.clearForTesting(context)
        SilentHoldMuteController.clearForTesting()
        UnifiedConversationMemory.clearForTesting(context)
        PcTunnelBackgroundGuardian.resetForTesting()
        ZeroTouchPcTunnel.getInstance(context).unpairAndWipe()
        ZeroTouchPcTunnel.resetForTesting()
    }

    @After
    fun tearDown() {
        ProactiveFollowUpMicController.clearForTesting(context)
        SilentHoldMuteController.clearForTesting()
        UnifiedConversationMemory.clearForTesting(context)
        PcTunnelBackgroundGuardian.resetForTesting()
        ZeroTouchPcTunnel.resetForTesting()
    }

    @Test
    fun pcmRingBuffer_enforces512KbEvenAlignmentWraparoundAndShortTurnPreRollBypass() {
        val ring = PcmRingBuffer()
        assertEquals(524_288, ring.capacityBytes)

        // Odd-sized chunks (3 + 3 bytes) produce strict even-byte aligned output without half-sample distortion
        val firstWritten = ring.write(byteArrayOf(0x01, 0x02, 0x03))
        assertEquals(2, firstWritten)
        assertEquals(2, ring.bufferedBytes)

        // Pre-roll requires >= 4320 bytes unless turnComplete == true (short 1-word reply "Haan"/"Hmm")
        assertFalse(PcmRingBuffer.shouldStartPlayback(bufferedBytes = 2_400, preRollBytes = NativeAudioEngine.PRE_ROLL_TARGET_BYTES, turnComplete = false))
        assertTrue(PcmRingBuffer.shouldStartPlayback(bufferedBytes = 2_400, preRollBytes = NativeAudioEngine.PRE_ROLL_TARGET_BYTES, turnComplete = true))
        assertTrue(PcmRingBuffer.shouldStartPlayback(bufferedBytes = NativeAudioEngine.PRE_ROLL_TARGET_BYTES, preRollBytes = NativeAudioEngine.PRE_ROLL_TARGET_BYTES, turnComplete = false))

        val secondWritten = ring.write(byteArrayOf(0x04, 0x05, 0x06))
        assertEquals(4, secondWritten)
        assertEquals(6, ring.bufferedBytes)

        val out = ByteArray(6)
        val readCount = ring.readBlocking(out, maxBytes = 6, waitTimeoutMs = 50L)
        assertEquals(6, readCount)
        assertEquals(0, readCount and 1)
        assertEquals(0x01.toByte(), out[0])
        assertEquals(0x02.toByte(), out[1])
        assertEquals(0x03.toByte(), out[2])
        assertEquals(0x04.toByte(), out[3])
        assertEquals(0x05.toByte(), out[4])
        assertEquals(0x06.toByte(), out[5])

        // Overflow drops cleanly aligned 2-byte frames and increments overflowDroppedBytes
        val smallRing = PcmRingBuffer(capacityBytes = 4096)
        val bigBurst = ByteArray(5000) { (it % 127).toByte() }
        val inserted = smallRing.write(bigBurst)
        assertEquals(4096, inserted)
        assertTrue(smallRing.overflowDroppedBytes >= 904L)
        assertEquals(0L, smallRing.overflowDroppedBytes and 1L)
    }

    @Test
    fun monotonicDrainTracker_handles32BitWraparoundAndEnforcesDrainCeiling() {
        val tracker = MonotonicFrameDrainTracker(sampleRateHz = 24_000, bytesPerFrame = 2, drainCeilingMarginMs = 180L)
        val startHead = 0xFFFF_FE00.toInt()
        tracker.resetForNewUtterance(currentRawHeadPosition = startHead, nowMs = 1_000L)

        // Write 2400 bytes = 1200 frames = 50ms of audio
        tracker.onFramesWritten(bytesWritten = 2400, nowMs = 1_000L)
        assertEquals(50L, tracker.currentWrittenDurationMs())

        // Simulate 32-bit playbackHeadPosition crossing 0xFFFF_FFFF -> 0x0000_02B0 (0x200 + 0x2B0 = 1200 frames)
        val wrappedHead = 0x0000_02B0
        assertFalse(tracker.isDrainComplete(ringBufferedBytes = 2, turnComplete = true, rawHeadPosition = wrappedHead, nowMs = 1_050L))
        assertTrue(tracker.isDrainComplete(ringBufferedBytes = 0, turnComplete = true, rawHeadPosition = wrappedHead, nowMs = 1_050L))
        assertEquals(1.0f, tracker.currentPlayedFraction(wrappedHead), 0.01f)

        // Even if hardware playbackHeadPosition stalls completely, drain ceiling completes at duration + 180ms
        tracker.resetForNewUtterance(currentRawHeadPosition = 0, nowMs = 2_000L)
        tracker.onFramesWritten(bytesWritten = 4800, nowMs = 2_000L) // 100ms audio -> ceiling = 280ms
        assertFalse(tracker.isDrainComplete(ringBufferedBytes = 0, turnComplete = true, rawHeadPosition = 100, nowMs = 2_250L))
        assertTrue(tracker.isDrainComplete(ringBufferedBytes = 0, turnComplete = true, rawHeadPosition = 100, nowMs = 2_280L))
    }

    @Test
    fun dualAudioRoute_separatesEarbudsMediaNormalModeFromSpeakerCommunicationHwAec() {
        val earbuds = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = true, hardwareAecAttached = false)
        assertEquals(AudioAttributes.USAGE_MEDIA, earbuds.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, earbuds.playbackContentType)
        assertEquals(AudioManager.MODE_NORMAL, earbuds.desiredAudioMode)
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, earbuds.preferredCaptureSource)
        assertEquals(0L, earbuds.postSpeechEchoLockoutMs)

        val speakerHw = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = false, hardwareAecAttached = true)
        assertEquals(AudioAttributes.USAGE_MEDIA, speakerHw.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, speakerHw.playbackContentType)
        assertEquals(AudioManager.MODE_NORMAL, speakerHw.desiredAudioMode)
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, speakerHw.preferredCaptureSource)
        assertEquals(120L, speakerHw.postSpeechEchoLockoutMs)

        val speakerCallAec = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = true,
            hardwareCallAecMode = true
        )
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, speakerCallAec.playbackUsage)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, speakerCallAec.desiredAudioMode)

        val speakerSw = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = false, hardwareAecAttached = false)
        assertEquals(180L, speakerSw.postSpeechEchoLockoutMs)

        // Confirm micro fade-in (4ms) & fade-out (6ms) constants & ramps
        assertEquals(4, NativeAudioEngine.FADE_IN_MS)
        assertEquals(6, NativeAudioEngine.FADE_OUT_MS)
    }

    @Test
    fun adaptiveBargeIn_ignoresFanNoiseAndShortBackchannelsTriggersOnQuietSpeechAndRecordsTruncatedTurn() = runBlocking {
        val detector = AdaptiveBargeInDetector()

        // 1. Steady high-flatness fan noise while JARVIS speaks -> updates noise floor cleanly without triggering barge-in
        repeat(15) { idx ->
            val eval = detector.onCaptureFrame(
                rms = 0.08f,
                spectralFlatness = 0.85f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = false,
                inPostSpeechEchoLockout = false,
                nowMs = 1_000L + idx * 20L
            )
            assertFalse(eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN)
        }

        // 2. Quiet soft tonal speech rising cleanly above adaptive floor + echo residual sustains >= 200ms -> TRIGGER_BARGE_IN
        var triggered = false
        for (idx in 0 until 12) {
            val eval = detector.onCaptureFrame(
                rms = 0.16f,
                spectralFlatness = 0.25f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = false,
                inPostSpeechEchoLockout = false,
                nowMs = 2_000L + idx * 20L
            )
            if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                triggered = true
                assertTrue(eval.latencySinceOnsetMs >= 180L)
            }
        }
        assertTrue(triggered)

        // 3. Short conversational backchannels (<240ms) are ignored so JARVIS completes its thought
        assertTrue(AdaptiveBargeInDetector.isIgnorableShortBackchannel("hmm", 160L))
        assertTrue(AdaptiveBargeInDetector.isIgnorableShortBackchannel("haan", 180L))
        assertTrue(AdaptiveBargeInDetector.isIgnorableShortBackchannel("accha", 210L))
        assertFalse(AdaptiveBargeInDetector.isIgnorableShortBackchannel("haan wait stop that", 320L))
        assertFalse(AdaptiveBargeInDetector.isIgnorableShortBackchannel("hmm", 310L))

        // 4. Truncated word-boundary progress & memory recording appends `[interrupted]` cleanly
        val savedTurn = UnifiedConversationMemory.recordInterruptedAssistantTurn(
            surface = UnifiedDialogueSurface.LIVE_VOICE,
            fullGeneratedText = "Aaj ka weather thoda cloudy rahega aur shaam ko barish ho sakti hai",
            playedFraction = 0.48f,
            timestampMs = 5_000L
        )
        assertNotNull(savedTurn)
        assertTrue(savedTurn!!.text.contains("[interrupted]"))
        assertFalse(savedTurn.text.contains("barish ho sakti"))
    }

    @Test
    fun liveCaptionSanitizer_dropsNoiseTagsPreservesValidSpeechAndRepairsWordSpacing() {
        assertTrue(LiveCaptionSanitizer.shouldDropNoiseOnlyTranscript("<noise>"))
        assertTrue(LiveCaptionSanitizer.shouldDropNoiseOnlyTranscript("  [noise]  "))
        assertTrue(LiveCaptionSanitizer.shouldDropNoiseOnlyTranscript("(inaudible)"))
        assertEquals("Kal subah 8 baje alarm laga de", LiveCaptionSanitizer.sanitizeCaptionChunk("<noise> Kal subah 8 baje alarm laga de [cough]"))

        // Noise chunk must NOT wipe prior valid user speech
        val preserved = LiveCaptionSanitizer.mergeUserCaptionUpdate(
            previousValidCaption = "Check my laptop battery",
            incomingRaw = "<noise>"
        )
        assertEquals("Check my laptop battery", preserved)

        // Fragmented streaming assistant tokens join cleanly without glued/double spaces
        val sb = StringBuilder()
        assertFalse(LiveCaptionSanitizer.appendCleanAssistantChunk(sb, "[noise]"))
        assertTrue(LiveCaptionSanitizer.appendCleanAssistantChunk(sb, "Sure,"))
        assertTrue(LiveCaptionSanitizer.appendCleanAssistantChunk(sb, "checking"))
        assertTrue(LiveCaptionSanitizer.appendCleanAssistantChunk(sb, "now."))
        assertEquals("Sure, checking now.", sb.toString())

        // Wave 5C-2 elderly/Hinglish-safe patient Server VAD tuning (300ms prefix / 1100ms silence)
        assertEquals(300, GeminiLiveClient.DEFAULT_PREFIX_PADDING_MS)
        assertEquals(1100, GeminiLiveClient.DEFAULT_SILENCE_DURATION_MS)
    }

    @Test
    fun proactiveAutoMic_3PathsWatchdogNoiseShieldBargeInAndCallPreemption() {
        var fakeClockMs = 10_000L
        ProactiveFollowUpMicController.clockOverrideForTesting = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.ofEpochMilli(fakeClockMs)
        }

        val micOpenedCount = AtomicInteger(0)
        val promotedCount = AtomicInteger(0)
        val expiredReasons = mutableListOf<String>()

        // Path A: Foreground unlocked opens 10s listening window automatically
        val pathASnap = ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
            context = context,
            spokenText = "Hey, lunch break ho gaya kya?",
            isAppInForeground = true,
            isDeviceLocked = false,
            isLiveFgsAlreadyRunning = false,
            canDrawOverlaysOverride = false,
            openMicSession = { micOpenedCount.incrementAndGet() },
            onPromoteToActive = { promotedCount.incrementAndGet() },
            onExpireOrCancel = { reason -> expiredReasons.add(reason) }
        )
        assertEquals(ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING, pathASnap.state)
        assertEquals(ProactiveMicLaunchPath.PATH_A_ARMED_STANDBY, pathASnap.activePath)
        assertEquals(1, micOpenedCount.get())

        // Acoustic Noise Shield: Steady fan noise for 9s must NOT refresh or promote 10s timer
        fakeClockMs = 19_000L
        val promotedByFan = ProactiveFollowUpMicController.evaluateFollowUpSpeechFrame(
            rms = 0.09f,
            spectralFlatness = 0.85f,
            adaptiveNoiseFloorRms = 0.05f,
            frameDurationMs = 20L
        )
        assertFalse("Steady fan noise must not promote 10s proactive follow-up window", promotedByFan)
        assertEquals(ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING, ProactiveFollowUpMicController.snapshot.value.state)

        // At 10.0s deadline, watchdog expires cleanly back to STANDBY
        fakeClockMs = 20_000L
        assertTrue("Watchdog tick at 10.0s must expire listening window", ProactiveFollowUpMicController.checkWatchdogTick(context))
        assertEquals(ProactiveFollowUpState.STANDBY, ProactiveFollowUpMicController.snapshot.value.state)
        assertTrue("Expected timeout reason proactive_10s_silence_timeout, got $expiredReasons", expiredReasons.contains("proactive_10s_silence_timeout"))

        // Speaking-time barge-in during PROACTIVE_SPEAKING jumps straight to ACTIVE_CONVERSATION
        ProactiveFollowUpMicController.onProactiveSpeechStarted()
        assertEquals(ProactiveFollowUpState.PROACTIVE_SPEAKING, ProactiveFollowUpMicController.snapshot.value.state)
        assertTrue("Barge-in during PROACTIVE_SPEAKING must promote immediately", ProactiveFollowUpMicController.onBargeInDuringProactiveSpeaking { promotedCount.incrementAndGet() })
        assertEquals(ProactiveFollowUpState.ACTIVE_CONVERSATION, ProactiveFollowUpMicController.snapshot.value.state)

        // Path B: Backgrounded + overlay permission -> shows floating overlay without illegal FGS
        ProactiveFollowUpMicController.clearForTesting(context)
        val pathBSnap = ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
            context = context,
            spokenText = "Reminder check-in",
            isAppInForeground = false,
            isDeviceLocked = false,
            isLiveFgsAlreadyRunning = false,
            canDrawOverlaysOverride = true
        )
        assertEquals(ProactiveMicLaunchPath.PATH_B_FLOATING_OVERLAY, pathBSnap.activePath)
        assertTrue("Path B floating overlay must be marked shown when overlay permission is granted (snap=$pathBSnap)", pathBSnap.overlayShown)

        // Call preemption immediately returns active follow-up to STANDBY
        ProactiveFollowUpMicController.simulateCallPreemptionForTesting(context, reason = "phone_call_active")
        assertEquals(ProactiveFollowUpState.STANDBY, ProactiveFollowUpMicController.snapshot.value.state)
        assertFalse("Floating overlay must dismiss immediately upon call preemption", ProactivePulseOverlayManager.isOverlayVisible.value)

        // Path C: Backgrounded + no overlay -> ZERO illegal FGS crash; notification launches direct live mic
        ProactiveFollowUpMicController.clearForTesting(context)
        val pathCSnap = ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
            context = context,
            spokenText = "Evening check-in",
            isAppInForeground = false,
            isDeviceLocked = false,
            isLiveFgsAlreadyRunning = false,
            canDrawOverlaysOverride = false
        )
        assertEquals(ProactiveMicLaunchPath.PATH_C_NOTIFICATION_TAP, pathCSnap.activePath)
        assertTrue("Path C Reply to JARVIS notification must be posted cleanly", pathCSnap.notificationPosted)
        val launchIntent = ProactiveFollowUpMicController.buildDirectMicLaunchIntent(context, "Evening check-in")
        assertTrue("Direct live mic extra must be set on Path C notification intent", launchIntent.getBooleanExtra(ProactiveFollowUpMicController.EXTRA_OPEN_DIRECT_LIVE_MIC, false))
    }

    @Test
    fun silentHoldMute_handlesThreeLanguagesZeroTxZeroTtsAndJarvisOrTapWake() {
        // 3-language explicit mute cues (Hinglish, Benglish, English)
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("chup karo"))
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("ek minute chup"))
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("thodi der shaant raho"))
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("ektu chup koro"))
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("be quiet for a bit"))
        assertTrue(DirectedSpeechGate.isExplicitSilentMuteCommand("mute"))

        // Must NOT hijack normal action commands
        assertFalse(DirectedSpeechGate.isExplicitSilentMuteCommand("mute music"))
        assertFalse(DirectedSpeechGate.isExplicitSilentMuteCommand("stop timer"))
        assertEquals(DirectedSpeechClassification.HOLD_OR_SILENCE_CUE, DirectedSpeechGate.evaluateStage1Local("ektu chup koro").classification)

        val audioEngine = NativeAudioEngine(context)
        val muted = SilentHoldMuteController.maybeTriggerFromTranscript(
            context = context,
            transcript = "thodi der shaant raho",
            audioEngine = audioEngine
        )
        assertTrue(muted)
        val holdSnap = SilentHoldMuteController.snapshot.value
        assertTrue(holdSnap.isPaused)
        assertEquals(0, holdSnap.uplinkBytesSentAfterMute)
        assertEquals(0, holdSnap.ttsRepliesSpokenOnMute)
        assertEquals("Paused — call 'Jarvis' or tap when ready", holdSnap.quietPillText)
        assertTrue(SilentHoldMuteController.shouldBlockAudioUplink())

        // Ambient speech without "Jarvis" must NOT wake silent hold
        assertFalse(SilentHoldMuteController.maybeWakeFromPhrase("chai bana lo bhai", audioEngine))
        assertTrue(SilentHoldMuteController.snapshot.value.isPaused)

        // Saying "Jarvis" wakes cleanly
        assertTrue(SilentHoldMuteController.maybeWakeFromPhrase("Jarvis", audioEngine))
        assertFalse(SilentHoldMuteController.snapshot.value.isPaused)
        assertFalse(SilentHoldMuteController.shouldBlockAudioUplink())

        // Quiet pill tap also wakes cleanly
        SilentHoldMuteController.triggerVerbalMute(context, triggerPhrase = "chup karo", audioEngine = audioEngine)
        assertTrue(SilentHoldMuteController.snapshot.value.isPaused)
        SilentHoldMuteController.wakeFromTapOrPhrase(wakeSource = "quiet_pill_tap", audioEngine = audioEngine)
        assertFalse(SilentHoldMuteController.snapshot.value.isPaused)
    }

    @Test
    fun pcTunnelGuardian_registersNetworkCallbackUnpairedAndBuildsBatteryIntent() {
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        assertFalse(tunnel.snapshot.value.networkCallbackRegistered)

        // Even with credentials == null (unpaired), armGuardian & boot broadcast register NetworkCallback (NetCB=ON)
        PcTunnelBackgroundGuardian.armGuardian(context, skipWorkManagerForTesting = true)
        assertTrue(tunnel.snapshot.value.networkCallbackRegistered)

        PcTunnelBackgroundGuardian.unregisterNetworkCallback(context)
        PcTunnelBackgroundGuardian.handleGuardianBroadcast(
            context = context,
            action = Intent.ACTION_BOOT_COMPLETED,
            skipWorkManager = true
        )
        assertTrue(tunnel.snapshot.value.networkCallbackRegistered)

        // Unrestricted battery intent targets package optimization request (or valid settings fallback)
        val batteryIntent = PcTunnelBackgroundGuardian.buildUnrestrictedBatteryIntent(context)
        val validActions = setOf(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        )
        assertTrue(validActions.contains(batteryIntent.action))

        // Diagnostics snapshot cleanly carries Wave 2 underrun & barge-in counters
        JarvisPipelineDiagnostics.recordAudioUnderrunCount(2)
        JarvisPipelineDiagnostics.recordBargeInEvent(latencyMs = 95L)
        val diag = JarvisPipelineDiagnostics.lastTurnSnapshot.value
        assertEquals(2, diag.underrunCount)
        assertEquals(1, diag.bargeInCount)
        assertEquals(95L, diag.lastBargeInLatencyMs)
    }
}
