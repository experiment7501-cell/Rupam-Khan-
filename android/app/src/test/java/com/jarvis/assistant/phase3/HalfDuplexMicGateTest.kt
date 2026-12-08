package com.jarvis.assistant.phase3

import com.jarvis.assistant.calling.audio.HalfDuplexMicGate
import com.jarvis.assistant.calling.audio.MicGateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HalfDuplexMicGateTest {

    @Test
    fun echoGate_suppressesDuringPlaybackHeadDrainingAnd450msTailCooldown() {
        var clockMs = 10_000L
        val gate = HalfDuplexMicGate(tailCooldownMs = 450L, timeProviderMs = { clockMs })

        assertEquals(MicGateState.LISTENING, gate.currentGateState(playbackHeadPositionRaw = 0))

        // Enqueue 4800 frames (200ms @ 24kHz)
        gate.onPlaybackFramesEnqueuedOrWritten(4800, nowMs = clockMs)
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 2400, nowMs = clockMs))

        // Even while suppressed, captured mic samples must come out zeroed
        val loudEchoMic = ShortArray(320) { 12_000 }
        val suppressedFrame = gate.processCaptureFrame(loudEchoMic, 320, playbackHeadPositionRaw = 3600, nowMs = clockMs)
        assertEquals(MicGateState.ECHO_SUPPRESSED, suppressedFrame.gateState)
        assertTrue(suppressedFrame.processedCallerShorts.all { it == 0.toShort() })
        assertTrue(suppressedFrame.uplinkPcm16Le.all { it == 0.toByte() })
        assertFalse(suppressedFrame.callerSpeechDetected)

        // Playback head catches up completely -> still within 450ms acoustic tail cooldown!
        clockMs += 100L
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 4800, nowMs = clockMs))

        clockMs += 250L // total 350ms < 450ms
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = 4800, nowMs = clockMs))

        // After 450ms cooldown expires -> cleanly opens LISTENING window
        clockMs += 200L // total 550ms >= 450ms
        assertEquals(MicGateState.LISTENING, gate.currentGateState(playbackHeadPositionRaw = 4800, nowMs = clockMs))
    }

    @Test
    fun echoGate_handlesUnsigned32BitPlaybackHeadWrapAroundAndSoftLimitsPeaks() {
        var clockMs = 50_000L
        val gate = HalfDuplexMicGate(tailCooldownMs = 450L, preAmpGain = 2.2f, timeProviderMs = { clockMs })

        // Write 3_000_000_000L frames (exceeds signed Int.MAX_VALUE)
        gate.onPlaybackFramesEnqueuedOrWritten(1_500_000_000, nowMs = clockMs)
        gate.onPlaybackFramesEnqueuedOrWritten(1_500_000_000, nowMs = clockMs)

        // Signed negative Int bit pattern representing 2_500_000_000 unsigned -> still draining (< 3B)
        val headBelow = 2_500_000_000L.toInt()
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = headBelow, nowMs = clockMs))

        // Head catches up to 3_000_000_000L unsigned (negative as signed Int) + 500ms passed -> LISTENING
        val headCaughtUp = 3_000_000_000L.toInt()
        assertEquals(MicGateState.ECHO_SUPPRESSED, gate.currentGateState(playbackHeadPositionRaw = headCaughtUp, nowMs = clockMs))
        clockMs += 500L
        assertEquals(MicGateState.LISTENING, gate.currentGateState(playbackHeadPositionRaw = headCaughtUp, nowMs = clockMs))

        // During listening, a high-amplitude sine-like alternation gets boosted + soft-limited without hard overflow wrap
        val callerWave = ShortArray(320) { idx -> if (idx % 2 == 0) 20_000 else -20_000 }
        val result = gate.processCaptureFrame(callerWave, 320, playbackHeadPositionRaw = headCaughtUp, nowMs = clockMs)
        assertEquals(MicGateState.LISTENING, result.gateState)
        assertTrue(result.callerSpeechDetected)
        assertTrue(result.processedCallerShorts.all { abs(it.toInt()) <= 32767 })
    }
}
