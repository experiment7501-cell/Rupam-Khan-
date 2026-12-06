package com.jarvis.assistant.autopilot

import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.VideoProfile
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Native Android InCallService for JARVIS Bidirectional AI Calling (Inbound & Outbound).
 * Detects exact Telecom Call.STATE_DIALING, Call.STATE_RINGING, Call.STATE_ACTIVE, and
 * Call.STATE_DISCONNECTED transitions so JARVIS never speaks during ringing/dialing and begins
 * the regional greeting at millisecond zero of STATE_ACTIVE.
 */
class JarvisInCallService : InCallService() {

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            super.onStateChanged(call, state)
            notifyCallManager(call, state)
            if (state == Call.STATE_DISCONNECTED) {
                activeCalls.remove(call)
            }
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        activeCalls.add(call)
        call.registerCallback(callCallback)
        notifyCallManager(call, call.state)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callCallback)
        activeCalls.remove(call)
        notifyCallManager(call, Call.STATE_DISCONNECTED)
        super.onCallRemoved(call)
    }

    private fun notifyCallManager(call: Call, state: Int) {
        try {
            val number = call.details?.handle?.schemeSpecificPart ?: ""
            val disconnectCode = call.details?.disconnectCause?.code ?: DisconnectCause.UNKNOWN
            JarvisCallManager.getInstance(applicationContext)
                .onInCallServiceStateChanged(state, number, disconnectCode)
        } catch (_: Exception) {
        }
    }

    companion object {
        private val activeCalls = CopyOnWriteArrayList<Call>()

        @JvmStatic
        fun hasActiveOrRingingCall(): Boolean {
            return activeCalls.any { call ->
                val st = call.state
                st == Call.STATE_RINGING ||
                    st == Call.STATE_DIALING ||
                    st == Call.STATE_ACTIVE ||
                    st == Call.STATE_CONNECTING
            }
        }

        @JvmStatic
        fun isCallCurrentlyStateActive(): Boolean {
            return activeCalls.any { it.state == Call.STATE_ACTIVE }
        }

        @JvmStatic
        fun acceptActiveRingingCall(): Boolean {
            val ringing = activeCalls.firstOrNull { it.state == Call.STATE_RINGING } ?: return false
            return try {
                ringing.answer(VideoProfile.STATE_AUDIO_ONLY)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun disconnectActiveCall(): Boolean {
            val active = activeCalls.firstOrNull {
                it.state == Call.STATE_ACTIVE ||
                    it.state == Call.STATE_DIALING ||
                    it.state == Call.STATE_CONNECTING ||
                    it.state == Call.STATE_RINGING
            } ?: return false
            return try {
                active.disconnect()
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
