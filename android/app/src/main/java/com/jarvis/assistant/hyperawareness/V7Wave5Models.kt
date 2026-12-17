package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep

/**
 * JARVIS V7 Wave 5 (Layer 6: Cognitive Human Imperfection Engine) — Domain Models & Unified Thresholds.
 *
 * All DTOs and enums carry `@Keep` for full R8 release minification parity, and strictly avoid
 * Kotlin `is*` property vs method JVM getter clashes.
 */
object Layer6Thresholds {
    const val LAYER6_ACOUSTIC_STRESS_THRESHOLD = 0.55f
    const val LAYER6_HURT_THRESHOLD = 15.0f
    const val MAX_WAVE5_ACTIVE_BETS = 3
    const val DEFAULT_BET_PROPOSAL_COOLDOWN_MS = 8L * 3600_000L
    const val MIN_BET_PROPOSAL_COOLDOWN_MS = 6L * 3600_000L
    const val MAX_BET_PROPOSAL_COOLDOWN_MS = 12L * 3600_000L
}

@Keep
enum class SelfCorrectionType(val wireValue: String) {
    PHRASING_REVISION("PHRASING_REVISION"),
    LIGHTHEARTED_MISREAD_REPAIR("LIGHTHEARTED_MISREAD_REPAIR")
}

@Keep
data class SelfCorrectionDecision(
    val allowed: Boolean,
    val triggered: Boolean,
    val correctionType: SelfCorrectionType? = null,
    val samplePhrase: String = "",
    val directive: String = "",
    val blockedReason: String = "",
    val observedRatePercent: Float = 0f
)

@Keep
data class BetEligibilityDecision(
    val eligible: Boolean,
    val blockedReason: String = "",
    val activeCount: Int = 0,
    val maxActiveCap: Int = Layer6Thresholds.MAX_WAVE5_ACTIVE_BETS,
    val cooldownRemainingMs: Long = 0L
)

@Keep
data class BetProposalResult(
    val accepted: Boolean,
    val rejectedReason: String = "",
    val record: FriendlyBetRecord? = null
)

@Keep
data class DueBetSurfaceCue(
    val bet: FriendlyBetRecord,
    val callbackHint: String
)

@Keep
enum class MemoryRecallMode(val wireValue: String) {
    FUZZY_HUMAN("FUZZY_HUMAN"),
    TOT_PAUSE_RECOVER("TOT_PAUSE_RECOVER"),
    EXACT_RECALL_OVERRIDE("EXACT_RECALL_OVERRIDE")
}

@Keep
data class MemoryRecallFilterResult(
    val originalText: String,
    val filteredText: String,
    val mode: MemoryRecallMode,
    val exactRecallOverride: Boolean,
    val totPauseTriggered: Boolean,
    val rawTimestampsStripped: Boolean,
    val bypassReason: String = ""
)

@Keep
data class Layer6TurnArbitrationResult(
    val selectedQuirkSlot: String = "NONE",
    val directive: String = "",
    val dueBetSurfaced: DueBetSurfaceCue? = null,
    val totApplied: Boolean = false,
    val selfCorrectionApplied: Boolean = false,
    val exactRecallOverride: Boolean = false,
    val suppressedReason: String = ""
)
