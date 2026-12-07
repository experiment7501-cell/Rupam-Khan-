package com.jarvis.assistant.autopilot

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.VideoProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

data class InCallUiSnapshot(
    val hasCall: Boolean = false,
    val callState: Int = Call.STATE_DISCONNECTED,
    val isOutgoing: Boolean = false,
    val phoneNumber: String = "",
    val callerDisplayName: String = "",
    val connectedAtMs: Long = 0L,
    val audioRoute: Int = CallAudioState.ROUTE_EARPIECE,
    val isMuted: Boolean = false
)

/**
 * Native Android InCallService for JARVIS Hybrid Autonomous Calling (Inbound & Outbound).
 *
 * When JARVIS holds ROLE_DIALER, Android binds this service for every cellular call:
 * - Instant, 100% OS-deterministic Call.STATE_RINGING, STATE_DIALING, STATE_ACTIVE, STATE_DISCONNECTED
 * - Zero-fail OS-level call.answer() / call.reject() / call.disconnect()
 * - OS HAL-level setAudioRoute(CallAudioState.ROUTE_SPEAKER) so speakerphone always stays ON
 * - Lockscreen-ready JarvisInCallActivity presentation
 */
class JarvisInCallService : InCallService() {

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            super.onStateChanged(call, state)
            refreshUiSnapshot()
            notifyCallManager(call, state)
            if (state == Call.STATE_DISCONNECTED) {
                activeCalls.remove(call)
                refreshUiSnapshot()
            }
        }

        override fun onDetailsChanged(call: Call, details: Call.Details?) {
            super.onDetailsChanged(call, details)
            refreshUiSnapshot()
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceRef = WeakReference(this)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        latestAudioState = audioState
        refreshUiSnapshot()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        serviceRef = WeakReference(this)
        if (!activeCalls.contains(call)) {
            activeCalls.add(call)
        }
        call.registerCallback(callCallback)
        val initialState = getSafeCallState(call)
        refreshUiSnapshot()
        notifyCallManager(call, initialState)

        // Present native lockscreen-ready In-Call screen when acting as the Default Phone UI
        JarvisInCallActivity.launchForActiveCall(applicationContext)
    }

    override fun onCallRemoved(call: Call) {
        try {
            call.unregisterCallback(callCallback)
        } catch (_: Exception) {
        }
        val wasTracked = activeCalls.remove(call)
        refreshUiSnapshot()
        if (wasTracked) {
            notifyCallManager(call, Call.STATE_DISCONNECTED)
        }
        super.onCallRemoved(call)
    }

    override fun onDestroy() {
        for (call in activeCalls) {
            try {
                call.unregisterCallback(callCallback)
            } catch (_: Exception) {
            }
        }
        activeCalls.clear()
        if (serviceRef?.get() === this) {
            serviceRef = null
        }
        refreshUiSnapshot()
        super.onDestroy()
    }

    private fun notifyCallManager(call: Call, state: Int) {
        try {
            val number = call.details?.handle?.schemeSpecificPart ?: ""
            val disconnectCode = call.details?.disconnectCause?.code ?: DisconnectCause.UNKNOWN
            val isOutgoing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                call.details?.callDirection == Call.Details.DIRECTION_OUTGOING
            } else {
                state == Call.STATE_DIALING || state == Call.STATE_CONNECTING
            }
            JarvisCallManager.getInstance(applicationContext)
                .onInCallServiceStateChanged(state, number, disconnectCode, isOutgoing)
        } catch (_: Exception) {
        }
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())
        private val activeCalls = CopyOnWriteArrayList<Call>()

        @Volatile
        private var serviceRef: WeakReference<JarvisInCallService>? = null

        @Volatile
        private var latestAudioState: CallAudioState? = null

        private val _uiStateFlow = MutableStateFlow(InCallUiSnapshot())
        val uiStateFlow: StateFlow<InCallUiSnapshot> = _uiStateFlow.asStateFlow()

        private fun getSafeCallState(call: Call): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                call.details?.state ?: Call.STATE_NEW
            } else {
                @Suppress("DEPRECATION")
                call.state
            }
        }

        private fun pickPrimaryCall(): Call? {
            return activeCalls.firstOrNull { getSafeCallState(it) == Call.STATE_ACTIVE }
                ?: activeCalls.firstOrNull { getSafeCallState(it) == Call.STATE_RINGING }
                ?: activeCalls.firstOrNull {
                    val st = getSafeCallState(it)
                    st == Call.STATE_DIALING || st == Call.STATE_CONNECTING
                }
                ?: activeCalls.firstOrNull()
        }

        private fun refreshUiSnapshot() {
            val primary = pickPrimaryCall()
            val audio = latestAudioState ?: serviceRef?.get()?.callAudioState
            if (primary == null) {
                _uiStateFlow.value = InCallUiSnapshot(
                    hasCall = false,
                    callState = Call.STATE_DISCONNECTED,
                    audioRoute = audio?.route ?: CallAudioState.ROUTE_EARPIECE,
                    isMuted = audio?.isMuted ?: false
                )
                return
            }
            val state = getSafeCallState(primary)
            val details = primary.details
            val isOutgoing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                details?.callDirection == Call.Details.DIRECTION_OUTGOING
            } else {
                state == Call.STATE_DIALING || state == Call.STATE_CONNECTING
            }
            val prev = _uiStateFlow.value
            val connectedAt = if (state == Call.STATE_ACTIVE) {
                if (prev.connectedAtMs > 0L && prev.callState == Call.STATE_ACTIVE) prev.connectedAtMs
                else System.currentTimeMillis()
            } else if (prev.connectedAtMs > 0L && prev.hasCall) {
                prev.connectedAtMs
            } else {
                System.currentTimeMillis()
            }
            _uiStateFlow.value = InCallUiSnapshot(
                hasCall = state != Call.STATE_DISCONNECTED,
                callState = state,
                isOutgoing = isOutgoing,
                phoneNumber = details?.handle?.schemeSpecificPart ?: "",
                callerDisplayName = details?.callerDisplayName ?: "",
                connectedAtMs = connectedAt,
                audioRoute = audio?.route ?: CallAudioState.ROUTE_EARPIECE,
                isMuted = audio?.isMuted ?: false
            )
        }

        @JvmStatic
        fun isBound(): Boolean = serviceRef?.get() != null

        @JvmStatic
        fun hasActiveOrRingingCall(): Boolean {
            return activeCalls.any { call ->
                val st = getSafeCallState(call)
                st == Call.STATE_RINGING ||
                    st == Call.STATE_DIALING ||
                    st == Call.STATE_ACTIVE ||
                    st == Call.STATE_CONNECTING
            }
        }

        @JvmStatic
        fun isCallCurrentlyStateActive(): Boolean {
            return activeCalls.any { getSafeCallState(it) == Call.STATE_ACTIVE }
        }

        @JvmStatic
        fun acceptActiveRingingCall(): Boolean {
            val ringing = activeCalls.firstOrNull { getSafeCallState(it) == Call.STATE_RINGING } ?: return false
            return try {
                ringing.answer(VideoProfile.STATE_AUDIO_ONLY)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun rejectActiveRingingCall(): Boolean {
            val ringing = activeCalls.firstOrNull { getSafeCallState(it) == Call.STATE_RINGING } ?: return false
            return try {
                ringing.reject(false, null)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun disconnectActiveCall(): Boolean {
            val active = activeCalls.firstOrNull {
                val st = getSafeCallState(it)
                st == Call.STATE_ACTIVE ||
                    st == Call.STATE_DIALING ||
                    st == Call.STATE_CONNECTING ||
                    st == Call.STATE_RINGING ||
                    st == Call.STATE_HOLDING
            } ?: return false
            return try {
                active.disconnect()
                true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Authoritative OS Telecom audio route switch.
         * When speakerphone = true, routes call audio to loudspeaker unless Bluetooth/Wired headset is active
         * (unless forceEvenWithHeadset = true).
         */
        @JvmStatic
        @JvmOverloads
        fun setSpeakerphoneRoute(enabled: Boolean, forceEvenWithHeadset: Boolean = false): Boolean {
            val svc = serviceRef?.get() ?: return false
            return try {
                val audioState = svc.callAudioState ?: latestAudioState
                if (enabled && !forceEvenWithHeadset && audioState != null) {
                    val curRoute = audioState.route
                    if (curRoute == CallAudioState.ROUTE_BLUETOOTH || curRoute == CallAudioState.ROUTE_WIRED_HEADSET) {
                        return true
                    }
                }
                val targetRoute = if (enabled) {
                    CallAudioState.ROUTE_SPEAKER
                } else {
                    CallAudioState.ROUTE_WIRED_OR_EARPIECE
                }
                @Suppress("DEPRECATION")
                svc.setAudioRoute(targetRoute)
                refreshUiSnapshot()
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun setMicrophoneMuted(muted: Boolean): Boolean {
            val svc = serviceRef?.get() ?: return false
            return try {
                svc.setMuted(muted)
                refreshUiSnapshot()
                true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun playShortDtmfTone(digit: Char) {
            val call = pickPrimaryCall() ?: return
            try {
                call.playDtmfTone(digit)
                mainHandler.postDelayed({
                    try {
                        call.stopDtmfTone()
                    } catch (_: Exception) {
                    }
                }, 180L)
            } catch (_: Exception) {
            }
        }
    }
}
