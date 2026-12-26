package com.jarvis.assistant.handoff

import androidx.annotation.Keep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Canonical Wave 5 Android <-> PC wire envelope type constants shared 1:1 with `pc_daemon/sky/`.
 */
object OneSoulWireTypes {
    const val ONE_SOUL_SYNC = "one_soul_sync"
    const val REQUEST_ONE_SOUL_SNAPSHOT = "request_one_soul_snapshot"
    const val PC_ACTIVITY_SNAPSHOT = "pc_activity_snapshot"
    const val SKY_EXECUTE_RITUAL = "sky_execute_ritual"
    const val RITUAL_FRICTION_SKIP = "ritual_friction_skip"
    const val PC_PATTERN_SIGNAL = "pc_pattern_signal"
    const val SKY_TASK_WATCHER_EVENT = "sky_task_watcher_event"
    const val SKY_HANDOFF_PULL_REQUEST = "sky_handoff_pull_request"
    const val SKY_HANDOFF_TELEPORT = "sky_handoff_teleport"
    const val SKY_HANDOFF_FILE_CHUNK = "sky_handoff_file_chunk"
    const val SKY_HANDOFF_ACK = "sky_handoff_ack"
    const val SKY_APPROVAL_REQUEST = "sky_approval_request"
    const val SKY_APPROVAL_RESOLVED = "sky_approval_resolved"
    const val SKY_CHAIN_PROGRESS = "sky_chain_progress"
    const val KILL_SWITCH_TRIGGERED = "kill_switch_triggered"
    const val CONDITIONAL_WATCHER_EVENT = "conditional_watcher_event"
    const val PC_JOB_EVENT = "pc_job_event"
    const val PC_JOB_PROGRESS = "pc_job_progress"

    val ALL_CANONICAL_INBOUND: Set<String> = setOf(
        ONE_SOUL_SYNC,
        REQUEST_ONE_SOUL_SNAPSHOT,
        PC_ACTIVITY_SNAPSHOT,
        RITUAL_FRICTION_SKIP,
        PC_PATTERN_SIGNAL,
        SKY_TASK_WATCHER_EVENT,
        SKY_HANDOFF_TELEPORT,
        SKY_HANDOFF_FILE_CHUNK,
        SKY_HANDOFF_ACK,
        SKY_APPROVAL_REQUEST,
        SKY_APPROVAL_RESOLVED,
        SKY_CHAIN_PROGRESS,
        KILL_SWITCH_TRIGGERED,
        "KILL_SWITCH_TRIGGERED",
        CONDITIONAL_WATCHER_EVENT,
        PC_JOB_EVENT,
        PC_JOB_PROGRESS
    )
}

/**
 * Priority ordering for proactive speech + 10s auto-mic arbitration.
 */
enum class ProactiveEventPriority(val rank: Int) {
    PATTERN_PROPOSAL(1),
    TASK_WATCHER(2),
    TIER_C_APPROVAL(3),
    ACTIVE_LIVE_VOICE(4)
}

@Keep
data class PcActivitySnapshotState(
    val idleSeconds: Float = 9999f,
    val pcUnlocked: Boolean = false,
    val pcAudioBusy: Boolean = false,
    val activeAudioApps: List<String> = emptyList(),
    val pcVoiceEndpointActive: Boolean = false,
    val activeWindowApp: String = "",
    val receivedAtMs: Long = 0L,
    val sourceTimestampMs: Long = 0L
) {
    /**
     * PC is eligible for autonomous ritual routing ONLY when snapshot is fresh (`<= 75s`),
     * desktop is unlocked, user is active (`idle_seconds < 90`), no competing PC audio plays,
     * and no PC voice endpoint is active.
     */
    fun isEligibleForPcRitual(
        nowMs: Long = System.currentTimeMillis(),
        maxSnapshotAgeMs: Long = 75_000L,
        maxIdleSeconds: Float = 90f
    ): Boolean {
        if (receivedAtMs <= 0L) return false
        if ((nowMs - receivedAtMs) > maxSnapshotAgeMs) return false
        if (!pcUnlocked) return false
        if (idleSeconds >= maxIdleSeconds) return false
        if (pcAudioBusy) return false
        if (pcVoiceEndpointActive) return false
        return true
    }

    companion object {
        fun fromJson(json: JSONObject, receivedAtMs: Long = System.currentTimeMillis()): PcActivitySnapshotState {
            val appsArr = json.optJSONArray("active_audio_apps")
            val apps = buildList {
                if (appsArr != null) {
                    for (i in 0 until appsArr.length()) {
                        val s = appsArr.optString(i, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }
            return PcActivitySnapshotState(
                idleSeconds = json.optDouble("idle_seconds", 9999.0).toFloat(),
                pcUnlocked = json.optBoolean("pc_unlocked", false),
                pcAudioBusy = json.optBoolean("pc_audio_busy", false) || json.optBoolean("audioBusy", false),
                activeAudioApps = apps,
                pcVoiceEndpointActive = json.optBoolean("pc_voice_endpoint_active", false),
                activeWindowApp = json.optString("active_window_app", "").trim(),
                receivedAtMs = receivedAtMs,
                sourceTimestampMs = json.optLong("timestamp_ms", receivedAtMs)
            )
        }
    }
}

@Keep
data class PendingPcApproval(
    val approvalId: String,
    val chainId: String = "",
    val summary: String,
    val tier: String = "TIER_C",
    val expiresAtMs: Long,
    val createdAtMs: Long
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
}

@Keep
data class HandoffFileHeader(
    val handoffId: String,
    val transferId: String,
    val filename: String,
    val mimeType: String,
    val totalBytes: Long,
    val totalChunks: Int,
    val expectedSha256: String,
    val createdAtMs: Long
)

@Keep
data class ReceivedHandoffFile(
    val handoffId: String,
    val transferId: String,
    val filename: String,
    val mimeType: String,
    val totalBytes: Long,
    val sha256: String,
    val appPrivatePath: String,
    val publicDownloadsUri: String? = null
)

@Keep
data class ProactiveAnnouncement(
    val id: String,
    val priority: ProactiveEventPriority,
    val spokenText: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val openFollowUpMic: Boolean = true,
    val metadataKind: String = "",
    val approvalId: String = "",
    val patternId: String = ""
)

@Keep
data class ChainProgressState(
    val chainId: String,
    val stepIndex: Int,
    val totalSteps: Int,
    val action: String,
    val status: String,
    val summary: String,
    val updatedAtMs: Long
)

@Keep
data class PcJobEventState(
    val jobId: String,
    val status: String, // PAUSED_FOR_APPROVAL | PAUSED_DESKTOP_LOCKED | COMPLETED | FAILED | CANCELLED | RUNNING
    val summary: String,
    val approvalId: String = "",
    val stepIndex: Int = 0,
    val eventId: String = "",
    val updatedAtMs: Long = 0L
)

@Keep
data class HandoffRuntimeState(
    val tunnelConnected: Boolean = false,
    val pcActivity: PcActivitySnapshotState = PcActivitySnapshotState(),
    val androidRevision: Long = 0L,
    val lastAppliedPcRevision: Long = 0L,
    val pendingOutboxDepth: Int = 0,
    val pendingPcApproval: PendingPcApproval? = null,
    val activeChainProgress: ChainProgressState? = null,
    val lastReceivedFile: ReceivedHandoffFile? = null,
    val lastTeleportSummary: String = "",
    val lastTaskWatcherSummary: String = "",
    val lastPatternProposalSummary: String = "",
    val activePatternProposalId: String = "",
    val activePatternProposalExpiresMs: Long = 0L,
    val lastPcJobEvent: PcJobEventState? = null,
    val recentWatcherAlerts: List<String> = emptyList()
)

/**
 * Multi-script confirmation classifier supporting Hinglish, Hindi (Devanagari),
 * Bengali, and English without single-language lock-in.
 */
enum class UnifiedConfirmationDecision {
    APPROVE,
    DENY,
    NONE
}

object MultiScriptConfirmationMatcher {
    private val APPROVE_PHRASES = listOf(
        // English
        "yes", "yeah", "yep", "sure", "okay", "ok", "allow", "confirm", "confirmed", "approved", "approve", "go ahead", "do it", "proceed", "send it",
        // Hinglish
        "haan", "ha", "han", "haanji", "ha ji", "haan ji", "kar do", "kardo", "bhej do", "bhejdo", "chalao", "theek hai", "thik hai", "bilkul", "han kar do", "haan kar do", "ha kar do", "yes kar do", "allow kar do",
        // Hindi (Devanagari)
        "हाँ", "हां", "हा", "जी हाँ", "हाँ कर दो", "हां कर दो", "हा कर दो", "कर दो", "भेज दो", "ठीक है", "बिल्कुल", "मंजूर", "अलाउ", "कन्फर्म",
        // Bengali
        "হ্যাঁ", "হ্যা", "করো", "পাঠাও", "ঠিক আছে", "করে দাও", "পাঠিয়ে দাও", "haan kore dao", "kore dao", "ha kore dao", "hya"
    )

    private val DENY_PHRASES = listOf(
        // English
        "no", "nope", "cancel", "stop", "abort", "reject", "deny", "don't", "do not", "never mind", "skip it", "nah",
        // Hinglish
        "nahi", "nahin", "mat karo", "mat bhejo", "ruko", "rok do", "rehne do", "band karo", "cancel kar do", "naa", "no mat karo",
        // Hindi (Devanagari)
        "नहीं", "नही", "मत करो", "मत भेजो", "रुको", "रोक दो", "रहने दो", "रद्द करो", "कैंसिल", "बंद करो",
        // Bengali
        "না", "করো না", "পাঠিও না", "থামো", "বাদ দাও", "বন্ধ করো", "na koro na", "koro na", "thamo"
    )

    fun classify(rawUtterance: String): UnifiedConfirmationDecision {
        val norm = rawUtterance.trim().lowercase()
            .replace(Regex("[.,!?;:।\"'`~()\\[\\]{}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (norm.isEmpty() || norm.length > 96) return UnifiedConfirmationDecision.NONE

        // Check DENY first so safety always beats ambiguous utterances like "no, wait ok"
        for (phrase in DENY_PHRASES) {
            if (containsWholePhrase(norm, phrase)) {
                return UnifiedConfirmationDecision.DENY
            }
        }
        for (phrase in APPROVE_PHRASES) {
            if (containsWholePhrase(norm, phrase)) {
                return UnifiedConfirmationDecision.APPROVE
            }
        }
        return UnifiedConfirmationDecision.NONE
    }

    private fun containsWholePhrase(text: String, phrase: String): Boolean {
        if (text == phrase) return true
        val padded = " $text "
        return padded.contains(" $phrase ")
    }
}

/**
 * Shared test-safe in-memory state holder for UI telemetry snapshots.
 */
object OneSoulHandoffTelemetry {
    private val _state = MutableStateFlow(HandoffRuntimeState())
    val state: StateFlow<HandoffRuntimeState> = _state.asStateFlow()

    internal fun publish(next: HandoffRuntimeState) {
        _state.value = next
    }
}
