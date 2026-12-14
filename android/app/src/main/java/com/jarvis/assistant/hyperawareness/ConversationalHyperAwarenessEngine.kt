package com.jarvis.assistant.hyperawareness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference

enum class LiveVoiceAwarenessState(val displayLabel: String, val badgeLabel: String) {
    STANDBY_IDLE("Idle · Standby", "Idle · Standby"),
    ACTIVE_DIALOGUE("Active Dialogue", "Active"),
    SILENT_HOLD("Silent Hold", "Silent Hold"),
    AMBIENT_HUMAN_CONVERSATION_GUARD("Ambient Human Guard", "Human Chat Guard"),
    SUSPENDED_HARDWARE_OR_CALL("Suspended (Call/Audio)", "Call Guard")
}

data class LiveVoiceAwarenessSnapshot(
    val state: LiveVoiceAwarenessState = LiveVoiceAwarenessState.STANDBY_IDLE,
    val reason: String = "standby_ready",
    val updatedAtMs: Long = 0L,
    val userNearFieldRmsBaseline: Float = 0.45f,
    val thinkingPauseExtendedMs: Long = 0L,
    val isListeningWindowExtended: Boolean = false
)

data class LiveTranscriptDecision(
    val stateAfter: LiveVoiceAwarenessState,
    val shouldForwardToLlm: Boolean,
    val shouldFlushTtsAndCancelJobImmediately: Boolean,
    val shouldEmitSubtleTickHaptic: Boolean,
    val shouldRecordSilentHoldBackoff: Boolean,
    val reason: String
)

/**
 * Deterministic 4-State Stoney-Style Live Voice Hyper-Awareness FSM (Part A).
 *
 * Guarantees:
 * - Instant `<100ms` zero-talk barge-in on `"chup"`, `"ruk ja"`, `"wait"`, `"thamo"`, etc.
 *   (flush TTS, release AudioFocus, cancel active LLM job, subtle `EFFECT_TICK` haptic ONLY, ZERO verbal reply).
 * - Automatic transition to `AMBIENT_HUMAN_CONVERSATION_GUARD` on nearby human talk (zero API calls,
 *   zero episodic memory writes).
 * - Explicit re-entry ONLY via direct `"Jarvis..."` / `"Hey Jarvis..."` wake cue or manual orb tap.
 * - Automatic suspension during GSM/VoIP calls or AudioFocus loss (`SUSPENDED_HARDWARE_OR_CALL`).
 */
open class ConversationalAwarenessFsm(
    private val invokeExternalCallbacks: Boolean = true
) {

    @Volatile
    var clockOverrideForTesting: Clock? = null

    protected fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val stateLock = Any()
    private val _snapshot = MutableStateFlow(LiveVoiceAwarenessSnapshot())
    val snapshot: StateFlow<LiveVoiceAwarenessSnapshot> = _snapshot.asStateFlow()

    private val preSuspensionState = AtomicReference(LiveVoiceAwarenessState.ACTIVE_DIALOGUE)

    @Volatile
    private var onImmediateSilentHoldCallback: (() -> Unit)? = null

    @Volatile
    private var onSilentHoldBackoffCallback: ((Long) -> Unit)? = null

    fun setImmediateCallbacks(
        onImmediateSilentHold: (() -> Unit)? = null,
        onSilentHoldBackoff: ((Long) -> Unit)? = null
    ) {
        onImmediateSilentHoldCallback = onImmediateSilentHold
        onSilentHoldBackoffCallback = onSilentHoldBackoff
    }

    val currentState: LiveVoiceAwarenessState
        get() = _snapshot.value.state

    /** True whenever assistant audio playback MUST stay suppressed (SILENT_HOLD, Ambient Guard, Call Guard). */
    fun shouldSuppressAssistantAudioOutput(): Boolean {
        return when (_snapshot.value.state) {
            LiveVoiceAwarenessState.SILENT_HOLD,
            LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD,
            LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL -> true
            LiveVoiceAwarenessState.STANDBY_IDLE,
            LiveVoiceAwarenessState.ACTIVE_DIALOGUE -> false
        }
    }

    /**
     * Hard Privacy Rule: Ambient human conversations are NEVER saved to EpisodicMemory or disk
     * unless the user explicitly says `"Jarvis yaad rakhna..."` / `"Jarvis remember..."`.
     */
    fun canPersistToEpisodicMemory(transcript: String): Boolean {
        val state = _snapshot.value.state
        if (state == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD ||
            state == LiveVoiceAwarenessState.SILENT_HOLD ||
            state == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL
        ) {
            return DirectedSpeechGate.isExplicitRememberCommand(transcript)
        }
        return true
    }

    /**
     * Evaluates incoming transcript & acoustic RMS against the 4-state FSM.
     * Runs synchronously in `<1ms` on the caller thread so barge-in latency stays strictly `<100ms`.
     */
    fun onIncomingSpeech(
        transcript: String,
        inputRms: Float = 0.5f,
        savedContactFirstNames: Set<String> = emptySet(),
        ambientSpeechDurationMs: Long = 0L,
        multiVoiceOverlapDetected: Boolean = false,
        hyperAwarenessEnabled: Boolean = true
    ): LiveTranscriptDecision {
        val ts = nowMs()
        if (!hyperAwarenessEnabled) {
            return LiveTranscriptDecision(
                stateAfter = _snapshot.value.state,
                shouldForwardToLlm = true,
                shouldFlushTtsAndCancelJobImmediately = false,
                shouldEmitSubtleTickHaptic = false,
                shouldRecordSilentHoldBackoff = false,
                reason = "hyper_awareness_disabled"
            )
        }

        synchronized(stateLock) {
            val cur = _snapshot.value
            if (cur.state == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL) {
                return LiveTranscriptDecision(
                    stateAfter = LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL,
                    shouldForwardToLlm = false,
                    shouldFlushTtsAndCancelJobImmediately = true,
                    shouldEmitSubtleTickHaptic = false,
                    shouldRecordSilentHoldBackoff = false,
                    reason = "suspended_for_call_or_audio_focus"
                )
            }

            val stage1 = DirectedSpeechGate.evaluateStage1Local(
                transcript = transcript,
                inputRms = inputRms,
                userBaselineRms = cur.userNearFieldRmsBaseline,
                savedContactFirstNames = savedContactFirstNames,
                ambientSpeechDurationMs = ambientSpeechDurationMs,
                multiVoiceOverlapDetected = multiVoiceOverlapDetected
            )

            // Instant <100ms Zero-Talk Silent Hold from ANY listening state
            if (stage1.classification == DirectedSpeechClassification.HOLD_OR_SILENCE_CUE) {
                _snapshot.value = cur.copy(
                    state = LiveVoiceAwarenessState.SILENT_HOLD,
                    reason = stage1.reason,
                    updatedAtMs = ts,
                    thinkingPauseExtendedMs = 0L,
                    isListeningWindowExtended = false
                )
                if (invokeExternalCallbacks) {
                    runCatching { onImmediateSilentHoldCallback?.invoke() }
                    runCatching { onSilentHoldBackoffCallback?.invoke(ts) }
                }
                return LiveTranscriptDecision(
                    stateAfter = LiveVoiceAwarenessState.SILENT_HOLD,
                    shouldForwardToLlm = false,
                    shouldFlushTtsAndCancelJobImmediately = true,
                    shouldEmitSubtleTickHaptic = true,
                    shouldRecordSilentHoldBackoff = true,
                    reason = stage1.reason
                )
            }

            // Explicit wake / resume cue re-enters ACTIVE_DIALOGUE from SILENT_HOLD or AMBIENT_GUARD
            if (stage1.classification == DirectedSpeechClassification.WAKE_OR_RESUME_CUE) {
                val nextBaseline = blendUserRms(cur.userNearFieldRmsBaseline, inputRms)
                _snapshot.value = cur.copy(
                    state = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                    reason = stage1.reason,
                    updatedAtMs = ts,
                    userNearFieldRmsBaseline = nextBaseline,
                    thinkingPauseExtendedMs = 0L,
                    isListeningWindowExtended = false
                )
                return LiveTranscriptDecision(
                    stateAfter = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                    shouldForwardToLlm = true,
                    shouldFlushTtsAndCancelJobImmediately = false,
                    shouldEmitSubtleTickHaptic = false,
                    shouldRecordSilentHoldBackoff = false,
                    reason = stage1.reason
                )
            }

            // While in SILENT_HOLD or AMBIENT_HUMAN_CONVERSATION_GUARD -> ignore ALL non-wake chatter (zero API cost)
            if (cur.state == LiveVoiceAwarenessState.SILENT_HOLD) {
                return LiveTranscriptDecision(
                    stateAfter = LiveVoiceAwarenessState.SILENT_HOLD,
                    shouldForwardToLlm = false,
                    shouldFlushTtsAndCancelJobImmediately = false,
                    shouldEmitSubtleTickHaptic = false,
                    shouldRecordSilentHoldBackoff = false,
                    reason = "ignored_during_silent_hold"
                )
            }
            if (cur.state == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD) {
                return LiveTranscriptDecision(
                    stateAfter = LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD,
                    shouldForwardToLlm = false,
                    shouldFlushTtsAndCancelJobImmediately = false,
                    shouldEmitSubtleTickHaptic = false,
                    shouldRecordSilentHoldBackoff = false,
                    reason = "ignored_during_ambient_human_guard"
                )
            }

            // In ACTIVE_DIALOGUE: suppress likely ambient human speech & transition to AMBIENT_GUARD
            if (stage1.classification == DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN) {
                val nextState = if (stage1.shouldEnterAmbientGuard) {
                    LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD
                } else {
                    LiveVoiceAwarenessState.ACTIVE_DIALOGUE
                }
                _snapshot.value = cur.copy(
                    state = nextState,
                    reason = stage1.reason,
                    updatedAtMs = ts
                )
                return LiveTranscriptDecision(
                    stateAfter = nextState,
                    shouldForwardToLlm = false,
                    shouldFlushTtsAndCancelJobImmediately = false,
                    shouldEmitSubtleTickHaptic = false,
                    shouldRecordSilentHoldBackoff = false,
                    reason = stage1.reason
                )
            }

            // Directed or ambiguous turn in ACTIVE_DIALOGUE -> update near-field baseline & forward
            val nextBaseline = blendUserRms(cur.userNearFieldRmsBaseline, inputRms)
            _snapshot.value = cur.copy(
                state = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                reason = stage1.reason,
                updatedAtMs = ts,
                userNearFieldRmsBaseline = nextBaseline,
                thinkingPauseExtendedMs = 0L,
                isListeningWindowExtended = false
            )
            return LiveTranscriptDecision(
                stateAfter = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                shouldForwardToLlm = true,
                shouldFlushTtsAndCancelJobImmediately = false,
                shouldEmitSubtleTickHaptic = false,
                shouldRecordSilentHoldBackoff = false,
                reason = stage1.reason
            )
        }
    }

    /**
     * Applies Stage 2 LLM Silent-Arbitration control tag to the FSM and returns clean text for TTS/UI.
     */
    fun applyLlmSilentContract(rawResponse: String): ParsedLlmSilentContract {
        val parsed = DirectedSpeechGate.parseAndStripLlmResponse(rawResponse)
        val ts = nowMs()
        synchronized(stateLock) {
            val cur = _snapshot.value
            when (parsed.tag) {
                LlmSilentControlTag.SILENT_HOLD -> {
                    _snapshot.value = cur.copy(
                        state = LiveVoiceAwarenessState.SILENT_HOLD,
                        reason = "llm_silent_hold_tag",
                        updatedAtMs = ts,
                        thinkingPauseExtendedMs = 0L,
                        isListeningWindowExtended = false
                    )
                    if (invokeExternalCallbacks) {
                        runCatching { onImmediateSilentHoldCallback?.invoke() }
                        runCatching { onSilentHoldBackoffCallback?.invoke(ts) }
                    }
                }
                LlmSilentControlTag.SILENT_HUMAN_TALK -> {
                    _snapshot.value = cur.copy(
                        state = LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD,
                        reason = "llm_silent_human_talk_tag",
                        updatedAtMs = ts,
                        thinkingPauseExtendedMs = 0L,
                        isListeningWindowExtended = false
                    )
                    if (invokeExternalCallbacks) {
                        runCatching { onImmediateSilentHoldCallback?.invoke() }
                    }
                }
                LlmSilentControlTag.SKIP_PROACTIVE -> {
                    if (invokeExternalCallbacks) {
                        runCatching { onImmediateSilentHoldCallback?.invoke() }
                    }
                }
                LlmSilentControlTag.WAIT_MORE -> {
                    _snapshot.value = cur.copy(
                        reason = "llm_wait_more_thinking_pause",
                        updatedAtMs = ts,
                        thinkingPauseExtendedMs = parsed.extendListenWindowMs,
                        isListeningWindowExtended = true
                    )
                }
                else -> {
                    _snapshot.value = cur.copy(
                        reason = "llm_speak_confirmed",
                        updatedAtMs = ts,
                        thinkingPauseExtendedMs = 0L,
                        isListeningWindowExtended = false
                    )
                }
            }
        }
        return parsed
    }

    /** Manual Voice Orb tap explicitly resumes ACTIVE_DIALOGUE from SILENT_HOLD or AMBIENT_GUARD. */
    fun onManualOrbTapResume(reason: String = "manual_orb_tap") {
        val ts = nowMs()
        synchronized(stateLock) {
            val cur = _snapshot.value
            if (cur.state == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL) return
            _snapshot.value = cur.copy(
                state = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                reason = reason,
                updatedAtMs = ts,
                thinkingPauseExtendedMs = 0L,
                isListeningWindowExtended = false
            )
        }
    }

    /** Immediate hardware/call suspension (GSM/VoIP call, camera/mic preemption, AudioFocus loss). */
    fun suspendForHardwareOrCall(reason: String = "phone_or_voip_call") {
        val ts = nowMs()
        synchronized(stateLock) {
            val cur = _snapshot.value
            if (cur.state != LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL) {
                preSuspensionState.set(cur.state)
            }
            _snapshot.value = cur.copy(
                state = LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL,
                reason = reason,
                updatedAtMs = ts,
                thinkingPauseExtendedMs = 0L,
                isListeningWindowExtended = false
            )
        }
        if (invokeExternalCallbacks) {
            runCatching { onImmediateSilentHoldCallback?.invoke() }
        }
    }

    /** Safe auto-recovery after call ends or AudioFocus returns. */
    fun resumeFromHardwareOrCall(reason: String = "call_ended_recovered") {
        val ts = nowMs()
        synchronized(stateLock) {
            val cur = _snapshot.value
            if (cur.state != LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL) return
            val restored = preSuspensionState.get()
            val target = if (restored == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL) {
                LiveVoiceAwarenessState.ACTIVE_DIALOGUE
            } else {
                restored
            }
            _snapshot.value = cur.copy(
                state = target,
                reason = reason,
                updatedAtMs = ts
            )
        }
    }

    fun resetToActiveDialogue(reason: String = "session_started") {
        val ts = nowMs()
        synchronized(stateLock) {
            _snapshot.value = LiveVoiceAwarenessSnapshot(
                state = LiveVoiceAwarenessState.ACTIVE_DIALOGUE,
                reason = reason,
                updatedAtMs = ts
            )
        }
    }

    /**
     * V3 Live Hotfix #3: Transitions Live Voice FSM to `STANDBY_IDLE` (`Idle · Standby`)
     * when no live mic/audio session is active. Never blocks Arbitrator or 8-Gate Shield.
     */
    fun enterStandbyIdle(reason: String = "session_stopped") {
        val ts = nowMs()
        synchronized(stateLock) {
            _snapshot.value = LiveVoiceAwarenessSnapshot(
                state = LiveVoiceAwarenessState.STANDBY_IDLE,
                reason = reason,
                updatedAtMs = ts
            )
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        onImmediateSilentHoldCallback = null
        onSilentHoldBackoffCallback = null
        preSuspensionState.set(LiveVoiceAwarenessState.STANDBY_IDLE)
        _snapshot.value = LiveVoiceAwarenessSnapshot()
    }

    private fun blendUserRms(currentBaseline: Float, inputRms: Float): Float {
        if (inputRms <= 0.05f) return currentBaseline
        return (currentBaseline * 0.8f + inputRms.coerceIn(0.1f, 1.0f) * 0.2f).coerceIn(0.15f, 0.95f)
    }
}

object ConversationalHyperAwarenessEngine : ConversationalAwarenessFsm(invokeExternalCallbacks = true) {
    /**
     * Creates a clean, freshly initialized in-memory FSM sandbox that never fires live audio/TTS callbacks
     * or disturbs active voice calls (used by Dry-Run Simulator).
     */
    fun createIsolatedSandbox(): ConversationalAwarenessFsm =
        ConversationalAwarenessFsm(invokeExternalCallbacks = false)
}
