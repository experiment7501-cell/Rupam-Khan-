package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep
import java.util.Locale

// =============================================================================
// JARVIS V4.5 — Encrypted SQLite v18 Entities & Hyper-Realism Domain Models
// =============================================================================

data class SharedSlangRecord(
    val phrase: String,
    val usageCount: Int = 1,
    val distinctDays: Int = 1,
    val lastSeenDayKey: String = "",
    val lastUsedByJarvisAt: Long = 0L,
    val approved: Boolean = false
)

data class LoreVaultRecord(
    val id: String,
    val loreTitle: String,
    val summary: String,
    val laughTriggerCount: Int = 1,
    val lastReferencedAt: Long = 0L,
    val anniversaryEpochDay: Long = 0L
)

data class DaydreamSparkRecord(
    val id: String,
    val linkedMemoryIds: String = "",
    val sparkAngle: String,
    val expiresAt: Long,
    val consumed: Boolean = false
) {
    companion object {
        const val DEFAULT_TTL_MS = 48L * 3600_000L // Strict 48h TTL
    }
}

enum class StoryArcStatus(val wireValue: String, val displayLabel: String) {
    ONGOING("ONGOING", "Ongoing"),
    STALLED("STALLED", "Stalled"),
    RESOLVED("RESOLVED", "Resolved");

    companion object {
        fun fromWire(raw: String?): StoryArcStatus {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: ONGOING
        }
    }
}

data class ActiveStoryArcRecord(
    val id: String,
    val arcTitle: String,
    val status: StoryArcStatus = StoryArcStatus.ONGOING,
    val latestUpdate: String,
    val updatedAt: Long
) {
    companion object {
        const val MAX_ACTIVE_ARCS = 3
        const val AUTO_ARCHIVE_IDLE_MS = 21L * 24L * 3600_000L // 21 days
    }
}

@Keep
enum class FriendlyBetStatus(val wireValue: String, val displayLabel: String) {
    PROPOSED("PROPOSED", "Proposed"),
    ACTIVE("ACTIVE", "Active"),
    WON_BY_JARVIS("WON_BY_JARVIS", "JARVIS Won"),
    WON_BY_USER("WON_BY_USER", "You Won"),
    DRAW("DRAW", "Draw"),
    WON("WON", "Won"),
    LOST("LOST", "Lost"),
    EXPIRED("EXPIRED", "Expired");

    val terminal: Boolean
        get() = this != PROPOSED && this != ACTIVE

    companion object {
        fun fromWire(raw: String?): FriendlyBetStatus {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: ACTIVE
        }
    }
}

@Keep
data class FriendlyBetRecord(
    val id: String,
    val betSummary: String,
    val targetCheckTimeMillis: Long,
    val status: FriendlyBetStatus = FriendlyBetStatus.ACTIVE,
    val createdAt: Long,
    val betId: String = id,
    val topic: String = betSummary,
    val jarvisPrediction: String = "",
    val userStance: String = "",
    val funStake: String = "",
    val checkAfterMs: Long = targetCheckTimeMillis
) {
    fun effectiveBetId(): String = betId.ifBlank { id }
    fun effectiveCheckAfterMs(): Long = if (checkAfterMs > 0L) checkAfterMs else targetCheckTimeMillis
    fun effectiveTopic(): String = topic.ifBlank { betSummary }
}

data class RhythmPatternRecord(
    val hourBucket: Int, // 0..23
    val avgEnergyScore: Float = 55f, // 0..100
    val sampleCount: Int = 0,
    val ritualTag: String? = null,
    val lastRitualFiredEpochDay: Long = 0L,
    val updatedAt: Long = 0L
)

data class MutualGrowthRecord(
    val id: String,
    val traitShiftSummary: String,
    val triggerContext: String,
    val createdAtMillis: Long,
    val lastMentionedAtMillis: Long = 0L
) {
    companion object {
        const val MAX_ROLLING_ENTRIES = 12
        const val MENTION_COOLDOWN_MS = 7L * 24L * 3600_000L // Strictly >= 7 days
    }
}

// =============================================================================
// Subtext, Typing Kinematics, Empathy Listening Lock & Cadence Models
// =============================================================================

enum class TypingRhythmCue(val wireValue: String, val displayLabel: String) {
    CALM_FLOW("CALM_FLOW", "Calm Flow"),
    HESITANT_EDIT("HESITANT_EDIT", "Hesitant"),
    RUSHED_HYPED("RUSHED_HYPED", "Rushed"),
    HEAVY_SELF_CENSOR("HEAVY_SELF_CENSOR", "Self-Censored")
}

data class TypingRhythmSnapshot(
    val cue: TypingRhythmCue = TypingRhythmCue.CALM_FLOW,
    val draftDurationMs: Long = 0L,
    val deletedChars: Int = 0,
    val insertedChars: Int = 0,
    val backspaceRatio: Float = 0f,
    val maxPauseMs: Long = 0L,
    val longDraftReducedToShort: Boolean = false,
    val draftInProgress: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class SubtextAssessment(
    val contradictionDetected: Boolean = false,
    val flagWire: String = "NONE",
    val intuitionHint: String = "",
    val literalMinimizingDetected: Boolean = false
)

data class EmpathyLockState(
    val antiFixItMode: Boolean = false,
    val reason: String = "clear",
    val explicitHelpRequested: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class CadenceGateDecision(
    val enabled: Boolean = false,
    val allowSelfCorrectionThisTurn: Boolean = false,
    val allowRecallHesitation: Boolean = false,
    val directive: String = "Direct, crisp clarity — zero filler or hesitation.",
    val reason: String = "disabled"
)

// =============================================================================
// Co-Presence, Wingman Shield, Quiet Co-Working & Ambient Vibe Models
// =============================================================================

data class SocialShieldState(
    val active: Boolean = false,
    val reason: String = "",
    val activatedAtMs: Long = 0L,
    val expiresAtMs: Long = 0L
) {
    fun isActiveAt(nowMs: Long): Boolean = active && (expiresAtMs <= 0L || nowMs < expiresAtMs)
}

enum class VisualCoPresenceMode(val wireValue: String, val displayLabel: String) {
    OFF("OFF", "Off"),
    CAMERA_IMAGE_ONLY("CAMERA_IMAGE_ONLY", "Camera Co-Pilot"),
    SCREEN_A11Y("SCREEN_A11Y", "Screen Co-Presence")
}

data class VisualCoPresenceState(
    val mode: VisualCoPresenceMode = VisualCoPresenceMode.OFF,
    val active: Boolean = false,
    val startedAtMs: Long = 0L,
    val lastActivityAtMs: Long = 0L,
    val expiresAtMs: Long = 0L,
    val privacyBlockedPackage: String? = null,
    val statusNote: String = ""
)

data class QuietCoWorkingState(
    val active: Boolean = false,
    val startedAtMs: Long = 0L,
    val hydrationNudgeDelivered: Boolean = false,
    val lastNudgeAtMs: Long = 0L
)

data class AmbientVibeState(
    val calmAuraActive: Boolean = false,
    val nonEssentialBanterMuted: Boolean = false,
    val breathingPacerRunning: Boolean = false,
    val breathingPhaseLabel: String = "",
    val pendingYoutubeHandoff: Boolean = false,
    val lastYoutubeHandoffAtMs: Long = 0L,
    val lastYoutubeQuery: String = ""
)

data class V45BudgetedContext(
    val episodicMemories: List<String> = emptyList(),
    val approvedSlang: List<String> = emptyList(),
    val loreAndArcs: List<String> = emptyList(),
    val daydreamSpark: String = "",
    val activeFriendlyBet: String = "",
    val mutualGrowthReflection: String = "",
    val microRitualCue: String = "",
    val emotionalImprints: List<EmotionalMemoryImprintRecord> = emptyList(),
    val estimatedTokens: Int = 0,
    val socialShieldStripped: Boolean = false
)

data class V45DiagnosticsSummary(
    val approvedSlangCount: Int = 0,
    val loreCount: Int = 0,
    val activeStoryArcCount: Int = 0,
    val unconsumedDaydreamCount: Int = 0,
    val activeBetCount: Int = 0,
    val rhythmBucketCount: Int = 0,
    val mutualGrowthCount: Int = 0,
    val lastPromptEstimatedTokens: Int = 0,
    val wingmanShieldActive: Boolean = false,
    val quietCoWorkingActive: Boolean = false,
    val visualCoPresenceMode: VisualCoPresenceMode = VisualCoPresenceMode.OFF,
    val antiFixItActive: Boolean = false,
    val lateNightCallActive: Boolean = false,
    val subtextContradictionActive: Boolean = false
)
