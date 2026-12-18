package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep
import java.util.Locale
import kotlin.math.pow

/**
 * JARVIS V7 Wave 6 (Layer 7: Self-Evolving Adaptive Habit & Living Taste Engine) — @Keep Contracts.
 *
 * All DTOs and enums carry `@Keep` for R8 release minification parity and strictly avoid
 * Kotlin `val is*` + `fun is*()` JVM getter clashes.
 */
object Layer7Thresholds {
    const val DEFAULT_TASTE_HALF_LIFE_DAYS = 21.0
    const val CORE_FAVORITE_HALF_LIFE_DAYS = 90.0
    const val MIN_RELEVANT_TASTE_WEIGHT = 0.08f
    const val TALK_RITUAL_DEFAULT_CONFIDENCE = 0.90f
    const val SKIP_CONFIDENCE_PENALTY = 0.22f
    const val AUTO_PAUSE_CONFIDENCE_THRESHOLD = 0.40f
    const val FAST_SKIP_THRESHOLD_MS = 15_000L
    const val MIN_DWELL_MS = 45_000L
    const val TARGET_DWELL_MS = 50_000L
    const val MAX_DWELL_MS = 60_000L
    const val RITUAL_EXECUTION_COOLDOWN_MS = 15L * 60_000L
    const val PATTERN_PROPOSAL_MIN_SESSIONS = 3
    const val PATTERN_DECLINE_COOLDOWN_MS = 14L * 24L * 3600_000L
    const val PC_IDLE_ARBITRATION_MAX_SEC = 90L
}

@Keep
enum class RitualStatus(val wireValue: String) {
    ACTIVE("ACTIVE"),
    PAUSED("PAUSED"),
    ARCHIVED("ARCHIVED");

    companion object {
        fun fromWire(raw: String?): RitualStatus {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: ACTIVE
        }
    }
}

@Keep
enum class RitualTargetPlatform(val wireValue: String) {
    AUTO_SMART("AUTO_SMART"),
    ANDROID("ANDROID"),
    PC("PC");

    companion object {
        fun fromWire(raw: String?): RitualTargetPlatform {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: AUTO_SMART
        }
    }
}

@Keep
data class LearnedRitualRecord(
    val ritualId: String,
    val triggerType: String,
    val triggerSignature: String,
    val triggerContext: String,
    val phrase: String,
    val actionPayload: String,
    val targetPlatform: RitualTargetPlatform = RitualTargetPlatform.AUTO_SMART,
    val status: RitualStatus = RitualStatus.ACTIVE,
    val confidence: Float = Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE,
    val exceptionTags: String = "",
    val executionCount: Int = 0,
    val skipCount: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val lastTriggeredAtMs: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val createdAtMs: Long = updatedAtMs
)

@Keep
data class LivingTasteRecord(
    val tasteId: String,
    val category: String,
    val contextTag: String = "general",
    val itemLabel: String,
    val supersedesId: String = "",
    val coreFavorite: Boolean = false,
    val halfLifeDays: Double = if (coreFavorite) {
        Layer7Thresholds.CORE_FAVORITE_HALF_LIFE_DAYS
    } else {
        Layer7Thresholds.DEFAULT_TASTE_HALF_LIFE_DAYS
    },
    val initialWeight: Float = 1.0f,
    val lastReinforcedMs: Long = System.currentTimeMillis(),
    val createdAtMs: Long = lastReinforcedMs
) {
    fun decayedWeightAt(nowMs: Long): Float {
        val elapsedMs = (nowMs - lastReinforcedMs).coerceAtLeast(0L)
        val elapsedDays = elapsedMs.toDouble() / (24.0 * 3600_000.0)
        val safeHalfLife = halfLifeDays.coerceAtLeast(1.0)
        val factor = 0.5.pow(elapsedDays / safeHalfLife)
        return (initialWeight.coerceIn(0f, 5f) * factor).toFloat().coerceAtLeast(0f)
    }
}

@Keep
enum class PatternObservationStatus(val wireValue: String) {
    OBSERVING("OBSERVING"),
    PROPOSED("PROPOSED"),
    ACCEPTED("ACCEPTED"),
    DECLINED("DECLINED");

    companion object {
        fun fromWire(raw: String?): PatternObservationStatus {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: OBSERVING
        }
    }
}

@Keep
data class PatternObservationRecord(
    val patternId: String,
    val patternSignature: String,
    val category: String,
    val summary: String,
    val sessionCount: Int = 1,
    val proposalStatus: PatternObservationStatus = PatternObservationStatus.OBSERVING,
    val lastObservedMs: Long = System.currentTimeMillis(),
    val declinedCooldownUntilMs: Long = 0L,
    val createdAtMs: Long = lastObservedMs
)

@Keep
enum class Layer7ExecutionTarget(val wireValue: String) {
    NONE("NONE"),
    PC_ONLY("PC_ONLY"),
    ANDROID_ONLY("ANDROID_ONLY")
}

@Keep
data class Layer7ShieldContext(
    val callActive: Boolean = false,
    val phoneAudioBusy: Boolean = false,
    val inPhoneCall: Boolean = false,
    val mediaPlaying: Boolean = false,
    val pcAudioBusy: Boolean = false,
    val quietHoursActive: Boolean = false,
    val silentHoldActive: Boolean = false,
    val wingmanShieldActive: Boolean = false,
    val sadnessLockActive: Boolean = false,
    val hurtScore: Float = 0f,
    val acousticStress: Float = 0f,
    val pcConnected: Boolean = false,
    val pcUnlocked: Boolean = false,
    val pcIdleSeconds: Long = Long.MAX_VALUE
)

@Keep
data class Layer7TalkExtractionResult(
    val handled: Boolean,
    val rejectedReason: String = "",
    val createdOrUpdatedRitual: LearnedRitualRecord? = null,
    val updatedExisting: Boolean = false,
    val spokenNotice: String = ""
)

@Keep
data class Layer7ArbitrationDecision(
    val shouldTrigger: Boolean,
    val target: Layer7ExecutionTarget = Layer7ExecutionTarget.NONE,
    val ritual: LearnedRitualRecord? = null,
    val blockedReason: String = "",
    val spokenNotice: String = "",
    val executedActionPayload: String = ""
)

@Keep
data class Layer7ProposalDecision(
    val shouldPropose: Boolean,
    val pattern: PatternObservationRecord? = null,
    val spokenProposal: String = "",
    val blockedReason: String = ""
)

@Keep
data class Layer7SkipFeedbackResult(
    val updatedRitual: LearnedRitualRecord?,
    val penaltyApplied: Boolean,
    val autoPaused: Boolean,
    val confidenceAfter: Float
)
