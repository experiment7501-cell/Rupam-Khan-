package com.jarvis.assistant.voice

import androidx.annotation.Keep
import com.jarvis.assistant.data.LiveConnectionState
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@Keep
enum class LiveVoiceArbiterState {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    TOOL_RUNNING,
    AWAITING_CONFIRMATION,
    RECONNECTING
}

/**
 * Single-Voice Authority (Wave 6A-1):
 * Authoritative app-wide gate guaranteeing ZERO robotic offline Android `TextToSpeech` leaks
 * and ZERO TalkBack live-region collisions while Gemini Live (`Puck`) is active or inside its
 * 15-second auto-reconnect grace window.
 */
object VoiceOutputArbiter {

    const val RECONNECT_GRACE_WINDOW_MS: Long = 15_000L

    private val currentState = AtomicReference(LiveVoiceArbiterState.IDLE)
    private val reconnectGraceUntilMs = AtomicLong(0L)
    private val toolRunningFlag = AtomicBoolean(false)
    private val awaitingConfirmationFlag = AtomicBoolean(false)
    private val pendingLivePrompts = ConcurrentLinkedQueue<String>()

    @Volatile
    private var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var onStopLocalTtsHook: (() -> Unit)? = null

    @JvmStatic
    fun setClockForTesting(clock: () -> Long) {
        clockMs = clock
    }

    @JvmStatic
    fun setStopLocalTtsHook(hook: (() -> Unit)?) {
        onStopLocalTtsHook = hook
    }

    @JvmStatic
    fun currentState(): LiveVoiceArbiterState = currentState.get()

    @JvmStatic
    fun setToolRunning(running: Boolean) {
        toolRunningFlag.set(running)
        if (running) {
            stopLocalTtsImmediately()
        }
    }

    @JvmStatic
    fun setAwaitingConfirmation(awaiting: Boolean) {
        awaitingConfirmationFlag.set(awaiting)
        if (awaiting) {
            stopLocalTtsImmediately()
        }
    }

    @JvmStatic
    fun onLiveConnectionState(state: LiveConnectionState, userRequestedSession: Boolean = true) {
        val now = clockMs()
        when (state) {
            LiveConnectionState.CONNECTING -> {
                currentState.set(LiveVoiceArbiterState.CONNECTING)
                reconnectGraceUntilMs.set(now + RECONNECT_GRACE_WINDOW_MS)
                stopLocalTtsImmediately()
            }
            LiveConnectionState.CONNECTED,
            LiveConnectionState.LISTENING -> {
                currentState.set(LiveVoiceArbiterState.LISTENING)
                reconnectGraceUntilMs.set(0L)
                stopLocalTtsImmediately()
            }
            LiveConnectionState.THINKING -> {
                currentState.set(LiveVoiceArbiterState.THINKING)
                reconnectGraceUntilMs.set(0L)
                stopLocalTtsImmediately()
            }
            LiveConnectionState.SPEAKING -> {
                currentState.set(LiveVoiceArbiterState.SPEAKING)
                reconnectGraceUntilMs.set(0L)
                stopLocalTtsImmediately()
            }
            LiveConnectionState.RECONNECTING -> {
                currentState.set(LiveVoiceArbiterState.RECONNECTING)
                reconnectGraceUntilMs.set(now + RECONNECT_GRACE_WINDOW_MS)
                stopLocalTtsImmediately()
            }
            LiveConnectionState.NETWORK_ERROR -> {
                if (userRequestedSession) {
                    currentState.set(LiveVoiceArbiterState.RECONNECTING)
                    reconnectGraceUntilMs.set(now + RECONNECT_GRACE_WINDOW_MS)
                    stopLocalTtsImmediately()
                } else {
                    currentState.set(LiveVoiceArbiterState.IDLE)
                    reconnectGraceUntilMs.set(0L)
                }
            }
            LiveConnectionState.IDLE,
            LiveConnectionState.AUTH_ERROR,
            LiveConnectionState.QUOTA_ERROR,
            LiveConnectionState.ERROR -> {
                if (userRequestedSession && state == LiveConnectionState.ERROR) {
                    currentState.set(LiveVoiceArbiterState.RECONNECTING)
                    reconnectGraceUntilMs.set(now + RECONNECT_GRACE_WINDOW_MS)
                    stopLocalTtsImmediately()
                } else {
                    currentState.set(LiveVoiceArbiterState.IDLE)
                    reconnectGraceUntilMs.set(0L)
                }
            }
        }
    }

    @JvmStatic
    fun onArbiterStateForTesting(state: LiveVoiceArbiterState) {
        val now = clockMs()
        currentState.set(state)
        if (state == LiveVoiceArbiterState.RECONNECTING) {
            reconnectGraceUntilMs.set(now + RECONNECT_GRACE_WINDOW_MS)
        } else if (state == LiveVoiceArbiterState.IDLE) {
            reconnectGraceUntilMs.set(0L)
        }
        if (state != LiveVoiceArbiterState.IDLE) {
            stopLocalTtsImmediately()
        }
    }

    @JvmStatic
    fun enterReconnectGrace(nowMs: Long = clockMs()) {
        currentState.set(LiveVoiceArbiterState.RECONNECTING)
        reconnectGraceUntilMs.set(nowMs + RECONNECT_GRACE_WINDOW_MS)
        stopLocalTtsImmediately()
    }

    @JvmStatic
    fun onLiveSessionExplicitlyStopped() {
        currentState.set(LiveVoiceArbiterState.IDLE)
        reconnectGraceUntilMs.set(0L)
        toolRunningFlag.set(false)
        awaitingConfirmationFlag.set(false)
    }

    /**
     * Authoritative single gate: returns true whenever Live Voice (`Puck`) is
     * CONNECTING, LISTENING, THINKING, SPEAKING, TOOL_RUNNING, AWAITING_CONFIRMATION,
     * OR inside the 15s auto-reconnect grace window.
     */
    @JvmStatic
    fun isLiveVoiceSessionActiveOrRecovering(nowMs: Long = clockMs()): Boolean {
        val st = currentState.get()
        if (st == LiveVoiceArbiterState.CONNECTING ||
            st == LiveVoiceArbiterState.LISTENING ||
            st == LiveVoiceArbiterState.THINKING ||
            st == LiveVoiceArbiterState.SPEAKING ||
            st == LiveVoiceArbiterState.TOOL_RUNNING ||
            st == LiveVoiceArbiterState.AWAITING_CONFIRMATION
        ) {
            return true
        }
        if (toolRunningFlag.get() || awaitingConfirmationFlag.get()) {
            return true
        }
        val graceUntil = reconnectGraceUntilMs.get()
        return graceUntil > 0L && nowMs < graceUntil
    }

    /** Local Android `TextToSpeech` is strictly forbidden whenever Live is active or recovering. */
    @JvmStatic
    fun shouldAllowLocalAndroidTts(nowMs: Long = clockMs()): Boolean =
        !isLiveVoiceSessionActiveOrRecovering(nowMs)

    /** Suppress TalkBack assertive live-region announcements while Live (`Puck`) is active. */
    @JvmStatic
    fun shouldAllowTalkBackLiveAnnouncement(nowMs: Long = clockMs()): Boolean =
        !isLiveVoiceSessionActiveOrRecovering(nowMs)

    @JvmStatic
    fun enqueuePendingLivePrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        while (pendingLivePrompts.size >= 4) {
            pendingLivePrompts.poll()
        }
        pendingLivePrompts.offer(clean)
    }

    @JvmStatic
    fun drainPendingLivePrompts(): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            val next = pendingLivePrompts.poll() ?: break
            out.add(next)
        }
        return out
    }

    @JvmStatic
    fun stopLocalTtsImmediately() {
        runCatching { onStopLocalTtsHook?.invoke() }
        runCatching { OfflineEyesFreeTts.stop() }
    }

    @JvmStatic
    fun resetForTesting() {
        currentState.set(LiveVoiceArbiterState.IDLE)
        reconnectGraceUntilMs.set(0L)
        toolRunningFlag.set(false)
        awaitingConfirmationFlag.set(false)
        pendingLivePrompts.clear()
        onStopLocalTtsHook = null
        clockMs = { System.currentTimeMillis() }
    }
}
