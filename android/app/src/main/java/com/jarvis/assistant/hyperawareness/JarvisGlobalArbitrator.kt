package com.jarvis.assistant.hyperawareness

import com.jarvis.assistant.autoreply.UrgencyClassifier
import com.jarvis.assistant.macro.MacroExecutionLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock

enum class ArbitratorPriorityTier(val level: Int, val label: String) {
    P1_EMERGENCY_OR_CALL(1, "P1 · Emergency / Call"),
    P2_LIVE_VOICE_DIRECT(2, "P2 · Live Voice Direct"),
    P3_TIMED_VOICE_REMINDER(3, "P3 · Timed Reminder"),
    P4_MACRO_AGENT(4, "P4 · Macro Agent"),
    P5_AUTOREPLY_AND_BRIEFING(5, "P5 · Auto-Reply / Briefing"),
    P6_AUTONOMOUS_COMPANION(6, "P6 · Companion Brain"),
    IDLE(99, "Idle · Ready")
}

data class ArbitratorLease(
    val tier: ArbitratorPriorityTier,
    val ownerTag: String,
    val acquiredAtMs: Long,
    val detail: String = ""
)

data class ArbitratorState(
    val activeTier: ArbitratorPriorityTier = ArbitratorPriorityTier.IDLE,
    val activeOwner: String = "none",
    val activeDetail: String = "Ready",
    val isEmergencyActive: Boolean = false,
    val isCallActive: Boolean = false,
    val isLiveVoiceActive: Boolean = false,
    val isMacroActive: Boolean = false,
    val lastBriefingDeliveredAtMs: Long = 0L,
    val lastTransitionReason: String = "initialized",
    val updatedAtMs: Long = 0L
)

data class ArbitratorRequestResult(
    val granted: Boolean,
    val preemptedOwner: String? = null,
    val blockedByTier: ArbitratorPriorityTier? = null,
    val reason: String
)

/**
 * Deterministic 6-Tier Global Cross-Module Arbitrator Engine (Part D).
 *
 * Strict Priority Order:
 * - P1 (Absolute): Emergency Escalation & Active Phone/VoIP Call Suspension
 * - P2: Live Voice Direct User Command / <100ms Barge-In (cleanly aborts running Macro on stop/cancel)
 * - P3: Phase 3 Decision 5 Scheduled Timed Voice Reminders
 * - P4: Phase 2 Macro Agent (`MacroExecutionLock`)
 * - P5: Phase 3 Background Auto-Reply (`RemoteInput` runs silently in parallel; spoken alerts suppressed during Live/Hold/Ambient)
 *       + Phase 4 Proactive Briefing
 * - P6 (Lowest — Always Yielding): Phase 4 Autonomous Companion Check-In
 */
open class JarvisArbitratorInstance(
    private val readExternalEmergency: (Long) -> Boolean,
    private val readExternalMacroLock: () -> Boolean,
    private val readExternalVoiceState: () -> LiveVoiceAwarenessState
) {

    @Volatile
    var clockOverrideForTesting: Clock? = null

    protected fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val mutex = Mutex()
    private val syncLock = Any()
    private val activeLeases = mutableMapOf<ArbitratorPriorityTier, ArbitratorLease>()

    private val _state = MutableStateFlow(ArbitratorState())
    val state: StateFlow<ArbitratorState> = _state.asStateFlow()

    @Volatile
    private var onPreemptLowerPriorityCallback: ((ArbitratorPriorityTier, String) -> Unit)? = null

    fun setPreemptionCallback(callback: ((ArbitratorPriorityTier, String) -> Unit)?) {
        onPreemptLowerPriorityCallback = callback
    }

    suspend fun requestExecution(
        tier: ArbitratorPriorityTier,
        ownerTag: String,
        detail: String = "",
        isSilentBackgroundAutoReply: Boolean = false
    ): ArbitratorRequestResult = mutex.withLock {
        requestExecutionSync(tier, ownerTag, detail, isSilentBackgroundAutoReply)
    }

    /**
     * Synchronous deterministic arbitration check usable from BroadcastReceivers, tests, and Audio callbacks.
     */
    fun requestExecutionSync(
        tier: ArbitratorPriorityTier,
        ownerTag: String,
        detail: String = "",
        isSilentBackgroundAutoReply: Boolean = false
    ): ArbitratorRequestResult {
        val ts = nowMs()
        synchronized(syncLock) {
            // Silent RemoteInput background Auto-Reply (P5) is NEVER blocked by Macro popups or lower states
            if (isSilentBackgroundAutoReply && tier == ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING) {
                return ArbitratorRequestResult(
                    granted = true,
                    reason = "silent_background_autoreply_parallel_allowed"
                )
            }

            // Refresh external truth signals (Emergency + Phase 2 MacroLock)
            val extEmergency = readExternalEmergency(ts)
            val extMacro = readExternalMacroLock()

            if (extEmergency && tier.level > ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL.level) {
                publishStateLocked(ts, "blocked_by_active_emergency_alert")
                return ArbitratorRequestResult(
                    granted = false,
                    blockedByTier = ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL,
                    reason = "preempted_by_p1_emergency"
                )
            }

            val voiceState = readExternalVoiceState()
            if (voiceState == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL &&
                tier.level > ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL.level
            ) {
                publishStateLocked(ts, "blocked_by_active_call_suspension")
                return ArbitratorRequestResult(
                    granted = false,
                    blockedByTier = ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL,
                    reason = "preempted_by_p1_call_suspension"
                )
            }

            if (extMacro && tier.level > ArbitratorPriorityTier.P4_MACRO_AGENT.level) {
                publishStateLocked(ts, "blocked_by_p4_macro_execution_lock")
                return ArbitratorRequestResult(
                    granted = false,
                    blockedByTier = ArbitratorPriorityTier.P4_MACRO_AGENT,
                    reason = "blocked_by_macro_execution_lock"
                )
            }

            // Spoken alerts/briefings/companion must never interrupt SILENT_HOLD or AMBIENT_HUMAN_CONVERSATION_GUARD
            if (tier.level >= ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING.level &&
                (voiceState == LiveVoiceAwarenessState.SILENT_HOLD ||
                    voiceState == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD)
            ) {
                return ArbitratorRequestResult(
                    granted = false,
                    blockedByTier = ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT,
                    reason = "suppressed_during_${voiceState.name.lowercase()}"
                )
            }

            // Companion (P6) also yields if a Briefing was delivered within the de-dup window
            if (tier == ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION) {
                val lastBrief = _state.value.lastBriefingDeliveredAtMs
                if (lastBrief > 0L && (ts - lastBrief) in 0L..BRIEFING_COMPANION_DEDUP_WINDOW_MS) {
                    return ArbitratorRequestResult(
                        granted = false,
                        blockedByTier = ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING,
                        reason = "suppressed_recent_proactive_briefing_dedup"
                    )
                }
            }

            // Check higher-priority active leases
            val highestExisting = activeLeases.keys.minByOrNull { it.level }
            if (highestExisting != null && highestExisting.level < tier.level) {
                publishStateLocked(ts, "denied_${tier.name}_due_to_${highestExisting.name}")
                return ArbitratorRequestResult(
                    granted = false,
                    blockedByTier = highestExisting,
                    reason = "blocked_by_${highestExisting.name.lowercase()}"
                )
            }

            // Preempt any lower-priority leases
            var preemptedOwner: String? = null
            val lowerTiers = activeLeases.keys.filter { it.level > tier.level }
            for (lowTier in lowerTiers) {
                val removed = activeLeases.remove(lowTier)
                if (removed != null) {
                    preemptedOwner = removed.ownerTag
                    runCatching { onPreemptLowerPriorityCallback?.invoke(lowTier, ownerTag) }
                }
            }

            activeLeases[tier] = ArbitratorLease(
                tier = tier,
                ownerTag = ownerTag,
                acquiredAtMs = ts,
                detail = detail
            )
            publishStateLocked(ts, "granted_${tier.name}:$ownerTag")
            return ArbitratorRequestResult(
                granted = true,
                preemptedOwner = preemptedOwner,
                reason = "granted_${tier.name.lowercase()}"
            )
        }
    }

    fun release(tier: ArbitratorPriorityTier, ownerTag: String? = null) {
        val ts = nowMs()
        synchronized(syncLock) {
            val existing = activeLeases[tier]
            if (existing != null && (ownerTag == null || existing.ownerTag == ownerTag)) {
                activeLeases.remove(tier)
                publishStateLocked(ts, "released_${tier.name}:${existing.ownerTag}")
            }
        }
    }

    fun markProactiveBriefingDelivered(deliveredAtMs: Long = nowMs()) {
        synchronized(syncLock) {
            _state.value = _state.value.copy(
                lastBriefingDeliveredAtMs = deliveredAtMs,
                lastTransitionReason = "proactive_briefing_delivered",
                updatedAtMs = deliveredAtMs
            )
        }
    }

    fun shouldSuppressSpokenPostReplyAlert(): Boolean {
        val voiceState = readExternalVoiceState()
        if (voiceState == LiveVoiceAwarenessState.SILENT_HOLD ||
            voiceState == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD ||
            voiceState == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL
        ) {
            return true
        }
        synchronized(syncLock) {
            val highest = activeLeases.keys.minByOrNull { it.level } ?: return false
            return highest.level <= ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER.level
        }
    }

    fun isClearForCompanion(nowMs: Long = nowMs()): Pair<Boolean, String> {
        synchronized(syncLock) {
            if (readExternalEmergency(nowMs)) {
                return false to "emergency_active"
            }
            if (readExternalMacroLock()) {
                return false to "macro_execution_lock_active"
            }
            val voiceState = readExternalVoiceState()
            if (voiceState == LiveVoiceAwarenessState.SILENT_HOLD ||
                voiceState == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD ||
                voiceState == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL
            ) {
                return false to "voice_fsm_${voiceState.name.lowercase()}"
            }
            val highest = activeLeases.keys.minByOrNull { it.level }
            if (highest != null && highest.level < ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION.level) {
                return false to "active_higher_tier_${highest.name.lowercase()}"
            }
            val lastBrief = _state.value.lastBriefingDeliveredAtMs
            if (lastBrief > 0L && (nowMs - lastBrief) in 0L..BRIEFING_COMPANION_DEDUP_WINDOW_MS) {
                return false to "recent_proactive_briefing_dedup"
            }
            return true to "arbitrator_clear"
        }
    }

    private fun publishStateLocked(ts: Long, reason: String) {
        val highest = activeLeases.keys.minByOrNull { it.level }
        val lease = highest?.let { activeLeases[it] }
        val extEmergency = readExternalEmergency(ts)
        val extMacro = readExternalMacroLock()
        val effectiveTier = when {
            extEmergency -> ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL
            highest != null -> highest
            extMacro -> ArbitratorPriorityTier.P4_MACRO_AGENT
            else -> ArbitratorPriorityTier.IDLE
        }
        _state.value = _state.value.copy(
            activeTier = effectiveTier,
            activeOwner = lease?.ownerTag ?: if (extEmergency) "emergency_alert" else if (extMacro) "macro_lock" else "none",
            activeDetail = lease?.detail?.ifBlank { effectiveTier.label } ?: effectiveTier.label,
            isEmergencyActive = extEmergency || activeLeases.containsKey(ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL),
            isCallActive = readExternalVoiceState() == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL,
            isLiveVoiceActive = activeLeases.containsKey(ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT),
            isMacroActive = extMacro || activeLeases.containsKey(ArbitratorPriorityTier.P4_MACRO_AGENT),
            lastTransitionReason = reason,
            updatedAtMs = ts
        )
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        onPreemptLowerPriorityCallback = null
        synchronized(syncLock) {
            activeLeases.clear()
            _state.value = ArbitratorState()
        }
    }

    companion object {
        const val BRIEFING_COMPANION_DEDUP_WINDOW_MS = 20L * 60_000L // 20 mins de-dup between Briefing & Companion
    }
}

object JarvisGlobalArbitrator : JarvisArbitratorInstance(
    readExternalEmergency = { ts -> UrgencyClassifier.isEmergencyAlertActiveNow(ts) },
    readExternalMacroLock = { MacroExecutionLock.isActiveNow() },
    readExternalVoiceState = { ConversationalHyperAwarenessEngine.currentState }
) {
    const val BRIEFING_COMPANION_DEDUP_WINDOW_MS =
        JarvisArbitratorInstance.BRIEFING_COMPANION_DEDUP_WINDOW_MS

    /**
     * Creates a clean, freshly initialized in-memory arbitrator sandbox completely isolated
     * from live `live_voice_session`, macro locks, and production state (used by Dry-Run Simulator).
     */
    fun createIsolatedSandbox(
        voiceStateProvider: () -> LiveVoiceAwarenessState = { LiveVoiceAwarenessState.ACTIVE_DIALOGUE }
    ): JarvisArbitratorInstance {
        return JarvisArbitratorInstance(
            readExternalEmergency = { false },
            readExternalMacroLock = { false },
            readExternalVoiceState = voiceStateProvider
        )
    }
}
