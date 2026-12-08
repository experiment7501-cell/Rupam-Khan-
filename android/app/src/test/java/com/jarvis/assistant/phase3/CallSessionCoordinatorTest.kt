package com.jarvis.assistant.phase3

import com.jarvis.assistant.calling.bridge.CallCoordinatorStage
import com.jarvis.assistant.calling.bridge.CallLifecycleStateMachine
import com.jarvis.assistant.data.CallingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSessionCoordinatorTest {

    @Test
    fun stateMachine_enforcesLifecycleAndAtomicPerCallIdLocks() {
        val sm = CallLifecycleStateMachine()
        assertEquals(CallCoordinatorStage.IDLE, sm.stage)

        // First RINGING accepted; duplicate RINGING for same callId rejected cleanly
        assertTrue(sm.onRinging("call_101", "Sunita Devi", "+919876543210", CallingMode.FULL_AI_ASSISTANT))
        assertEquals(CallCoordinatorStage.RINGING, sm.stage)
        assertFalse(sm.onRinging("call_101", "Sunita Devi", "+919876543210", CallingMode.FULL_AI_ASSISTANT))

        // Smart Announce cannot enter AI_ACTIVE
        assertFalse(sm.onAiActivated("call_101", CallingMode.SMART_DIAL_AND_ANNOUNCE))
        assertEquals(CallCoordinatorStage.RINGING, sm.stage)

        // Full AI Assistant activates once per callId
        assertTrue(sm.onAiActivated("call_101", CallingMode.FULL_AI_ASSISTANT))
        assertEquals(CallCoordinatorStage.AI_ACTIVE, sm.stage)
        assertFalse(sm.onAiActivated("call_101", CallingMode.FULL_AI_ASSISTANT))

        // Greeting and recording claim locks succeed strictly once per callId
        assertTrue(sm.claimGreetingOnce("call_101"))
        assertFalse(sm.claimGreetingOnce("call_101"))
        assertTrue(sm.claimRecordingOnce("call_101"))
        assertFalse(sm.claimRecordingOnce("call_101"))

        // Mismatched callId takeover rejected; matching callId accepted
        assertFalse(sm.onHumanTakeover("other_call"))
        assertTrue(sm.onHumanTakeover("call_101"))
        assertEquals(CallCoordinatorStage.HUMAN_TAKEOVER, sm.stage)

        // Cannot re-enter AI_ACTIVE for the same taken-over callId automatically
        assertFalse(sm.onAiActivated("call_101", CallingMode.FULL_AI_ASSISTANT))

        // Disconnect & reset
        assertTrue(sm.onDisconnected("call_101"))
        assertEquals(CallCoordinatorStage.DISCONNECTED, sm.stage)
        assertFalse(sm.onDisconnected("call_101"))
        sm.resetToIdle()
        assertEquals(CallCoordinatorStage.IDLE, sm.stage)
    }

    @Test
    fun smartDialAndAnnounce_claimsCallerAnnouncementOncePerCallId() {
        val sm = CallLifecycleStateMachine()
        assertTrue(sm.onRinging("call_202", "Rahul", "+919111222333", CallingMode.SMART_DIAL_AND_ANNOUNCE))
        assertTrue(sm.claimSmartAnnouncementOnce("call_202"))
        assertFalse(sm.claimSmartAnnouncementOnce("call_202"))
        assertFalse(sm.onAiActivated("call_202", CallingMode.SMART_DIAL_AND_ANNOUNCE))
        assertTrue(sm.onDisconnected("call_202"))
    }
}
