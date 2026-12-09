package com.jarvis.assistant.calling

import com.jarvis.assistant.autopilot.CallAudioProfile
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.calling.audio.HalfDuplexMicGate
import com.jarvis.assistant.calling.audio.MicGateState
import com.jarvis.assistant.calling.bridge.CallCoordinatorStage
import com.jarvis.assistant.calling.bridge.CallLifecycleStateMachine
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.voice.AssistantPersonality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for:
 * 1. Clean-slate user identity: strictly addresses user as "Sir" (never "User Sir") until user sets/tells their name.
 * 2. Opt-in messaging app whitelist defaults (`emptySet()`) and Quiet Hours evaluation (midnight wrap-safe).
 * 3. Single-counted `HalfDuplexMicGate` echo suppression without double-counting mute lock.
 * 4. `CallLifecycleStateMachine` anti-zombie transitions & mid-call handback back to AI.
 */
class AutonomousCallAndAutoReplyEngineTest {

    @Test
    fun `clean slate identity addresses user strictly as Sir until user provides their name`() {
        val defaultCfg = UserPersonalizationConfig()
        assertEquals("", defaultCfg.userName)
        assertEquals("Sir", defaultCfg.formattedUserTitle)
        assertFalse(defaultCfg.formattedUserTitle.contains("User", ignoreCase = true))

        val promptBlank = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        assertTrue(promptBlank.contains("serving Sir."))
        assertTrue(promptBlank.contains("CLEAN SLATE"))
        assertTrue(promptBlank.contains("set_user_name"))
        assertFalse(promptBlank.contains("serving User"))

        val namedCfg = defaultCfg.copy(userName = "Aarav", userHonorific = "Sir")
        assertEquals("Aarav Sir", namedCfg.formattedUserTitle)
    }

    @Test
    fun `monitored messaging apps default to opt-in empty set and quiet hours handles overnight wrap`() {
        val cfg = UserPersonalizationConfig()
        assertTrue(cfg.whitelistedPackages.isEmpty())
        assertEquals("all", cfg.callFilterMode)
        assertEquals(8, cfg.outgoingPickupFallbackSeconds)
        assertEquals(CallAudioProfile.MEDIA_AEC_BYPASS, cfg.callAudioProfile)
        assertEquals(17, UserPersonalizationConfig.MONITORED_MESSAGING_APP_CATALOG.size)

        val quietCfg = cfg.copy(quietHoursEnabled = true, quietHoursStartHour = 23, quietHoursEndHour = 7)
        assertTrue(quietCfg.isWithinQuietHours(23))
        assertTrue(quietCfg.isWithinQuietHours(2))
        assertFalse(quietCfg.isWithinQuietHours(7))
        assertFalse(quietCfg.isWithinQuietHours(14))
    }

    @Test
    fun `HalfDuplexMicGate suppresses echo while queued or draining and reopens after tail cooldown`() {
        var now = 1000L
        val gate = HalfDuplexMicGate(tailCooldownMs = 450L, timeProviderMs = { now })

        // markPlaybackQueued closes gate without incrementing totalPcmFramesWritten
        gate.markPlaybackQueued(now)
        assertEquals(0L, gate.getTotalPcmFramesWritten())
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 0, queuedChunksPending = 1, nowMs = now))

        // Actual write increments totalPcmFramesWritten once
        gate.onPlaybackFramesEnqueuedOrWritten(frameCount = 4800, nowMs = now)
        assertEquals(4800L, gate.getTotalPcmFramesWritten())
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 1200, queuedChunksPending = 0, nowMs = now + 50L))

        // Hardware finishes draining -> still within 450ms tail cooldown
        now += 200L
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 4800, queuedChunksPending = 0, nowMs = now))

        // After tail cooldown elapses -> gate reopens cleanly (never stuck muted!)
        now += 500L
        assertEquals(MicGateState.LISTENING, gate.currentGateState(playbackHeadPositionRaw = 4800, queuedChunksPending = 0, nowMs = now))
    }

    @Test
    fun `CallLifecycleStateMachine supports incoming countdown, AI active, takeover, handback, and clean reset`() {
        val sm = CallLifecycleStateMachine()
        assertEquals(CallCoordinatorStage.IDLE, sm.stage)

        assertTrue(sm.onIncomingCountdown("call-1", "Caller", "+919876543210", CallingMode.FULL_AI_ASSISTANT))
        assertEquals(CallCoordinatorStage.INCOMING_COUNTDOWN, sm.stage)
        assertTrue(sm.onAnswering("call-1"))
        assertEquals(CallCoordinatorStage.ANSWERING, sm.stage)
        assertTrue(sm.onAiActivated("call-1", CallingMode.FULL_AI_ASSISTANT))
        assertEquals(CallCoordinatorStage.AI_ACTIVE, sm.stage)
        assertTrue(sm.onHumanTakeover("call-1"))
        assertEquals(CallCoordinatorStage.HUMAN_TAKEOVER, sm.stage)
        assertTrue(sm.onExplicitAiHandback("call-1"))
        assertEquals(CallCoordinatorStage.AI_ACTIVE, sm.stage)
        assertTrue(sm.onTearingDown("call-1"))
        assertEquals(CallCoordinatorStage.TEARING_DOWN, sm.stage)
        assertTrue(sm.onDisconnected("call-1"))
        assertEquals(CallCoordinatorStage.DISCONNECTED, sm.stage)
        sm.resetToIdle()
        assertEquals(CallCoordinatorStage.IDLE, sm.stage)
    }
}
