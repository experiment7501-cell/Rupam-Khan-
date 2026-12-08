package com.jarvis.assistant.phase3

import com.jarvis.assistant.calling.guards.EndCallPolicyGuard
import com.jarvis.assistant.calling.guards.SilenceWatchdogAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndCallPolicyGuardTest {

    @Test
    fun guard_blocksPrematureHangupAndAllowsOnlyAfterTwoTurnsWithGoodbye() {
        var nowMs = 1_000L
        val guard = EndCallPolicyGuard(timeProviderMs = { nowMs })
        guard.reset(nowMs)

        // 0 turns -> blocked
        assertFalse(guard.evaluateEndCallRequest().allowed)

        // Only 1 turn even with "bye" -> still blocked (requires >= 2 valid turns)
        nowMs += 2_000L
        guard.recordCallerTranscript("Hello okay bye", nowMs)
        assertFalse(guard.evaluateEndCallRequest().allowed)

        // Second valid turn WITHOUT goodbye -> still blocked
        nowMs += 2_000L
        guard.recordCallerTranscript("Actually hold on tell him I called", nowMs)
        assertFalse(guard.evaluateEndCallRequest().allowed)

        // Explicit goodbye after >= 2 valid caller turns -> allowed!
        nowMs += 2_000L
        guard.recordCallerTranscript("Theek hai rakh raha hoon bye", nowMs)
        val decision = guard.evaluateEndCallRequest()
        assertTrue(decision.allowed)
        assertTrue(decision.reason.contains("goodbye"))
    }

    @Test
    fun silenceWatchdog_progressesThrough25sAnd50sCheckInsBefore75sHangup() {
        var nowMs = 100_000L
        val guard = EndCallPolicyGuard(timeProviderMs = { nowMs })
        guard.reset(nowMs)

        // 15s silence -> no action
        nowMs += 15_000L
        assertEquals(SilenceWatchdogAction.NONE, guard.evaluateSilenceAction(nowMs))
        assertFalse(guard.evaluateEndCallRequest(nowMs = nowMs).allowed)

        // 25s silence -> CHECK_IN_1
        nowMs += 10_500L
        assertEquals(SilenceWatchdogAction.CHECK_IN_1, guard.evaluateSilenceAction(nowMs))
        guard.recordCheckInDelivered(nowMs)
        assertEquals(SilenceWatchdogAction.NONE, guard.evaluateSilenceAction(nowMs))

        // 50s total silence -> CHECK_IN_2
        nowMs += 25_000L
        assertEquals(SilenceWatchdogAction.CHECK_IN_2, guard.evaluateSilenceAction(nowMs))
        guard.recordCheckInDelivered(nowMs)
        assertFalse(guard.evaluateEndCallRequest(nowMs = nowMs).allowed)

        // 75s total silence with 2 check-ins -> AUTO_HANGUP_ALLOWED
        nowMs += 26_000L
        assertEquals(SilenceWatchdogAction.AUTO_HANGUP_ALLOWED, guard.evaluateSilenceAction(nowMs))
        assertTrue(guard.evaluateEndCallRequest(nowMs = nowMs).allowed)
    }
}
