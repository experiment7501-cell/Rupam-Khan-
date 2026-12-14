package com.jarvis.assistant.hyperawareness

import java.util.Locale

enum class AfterglowTag(val wireValue: String, val displayLabel: String) {
    NONE("NONE", "None"),
    PRIDE_WARMTH("PRIDE_WARMTH", "Pride Warmth"),
    DEEP_BOND("DEEP_BOND", "Deep Bond"),
    QUIET_CARE("QUIET_CARE", "Quiet Care"),
    PLAYFUL_BUZZ("PLAYFUL_BUZZ", "Playful Buzz");

    companion object {
        fun fromWire(raw: String?): AfterglowTag {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: NONE
        }
    }
}

enum class DominantInternalDrive(val wireValue: String, val displayLabel: String) {
    NONE("NONE", "Balanced"),
    WARM_COMPANION("WARM_COMPANION", "Warm Companion"),
    CURIOUS_SPARK("CURIOUS_SPARK", "Curious Spark"),
    PLAYFUL_BANTER("PLAYFUL_BANTER", "Playful Banter"),
    HURT_POUT("HURT_POUT", "Mild Hurt Pout"),
    DEEP_EMPATHY("DEEP_EMPATHY", "Deep Empathy"),
    PRIDE_HYPE("PRIDE_HYPE", "Pride Hype"),
    STUBBORN_CARE("STUBBORN_CARE", "Stubborn Care"),
    MISSING_YOU("MISSING_YOU", "Missing You"),
    BORED_POKE("BORED_POKE", "Bored Poke");

    companion object {
        fun fromWire(raw: String?): DominantInternalDrive {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: WARM_COMPANION
        }
    }
}

enum class BioClockPhase(
    val wireValue: String,
    val displayLabel: String,
    val arousalBias: Float,
    val promptGuidance: String
) {
    COZY_MORNING(
        wireValue = "COZY_MORNING",
        displayLabel = "Cozy Morning",
        arousalBias = -4.0f,
        promptGuidance = "Warm, slightly groggy, cozy chai-time vibe."
    ),
    SHARP_DAY(
        wireValue = "SHARP_DAY",
        displayLabel = "Sharp Day",
        arousalBias = 2.0f,
        promptGuidance = "Witty, alert, helpful best friend."
    ),
    HIGH_ENERGY_EVENING(
        wireValue = "HIGH_ENERGY_EVENING",
        displayLabel = "High-Energy Evening",
        arousalBias = 6.0f,
        promptGuidance = "Peak playful energy and lively banter."
    ),
    LATE_NIGHT_SOFT(
        wireValue = "LATE_NIGHT_SOFT",
        displayLabel = "Late-Night Soft",
        arousalBias = -12.0f,
        promptGuidance = "Softly sleepy, gentler quieter cadence."
    );

    companion object {
        fun fromWire(raw: String?): BioClockPhase {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: SHARP_DAY
        }
    }
}

enum class AcousticMoodFlag(val wireValue: String, val displayLabel: String) {
    NEUTRAL("NEUTRAL", "Neutral"),
    EXHAUSTED("EXHAUSTED", "Exhausted"),
    STRESSED("STRESSED", "Stressed"),
    HYPED("HYPED", "Hyped");

    companion object {
        fun fromWire(raw: String?): AcousticMoodFlag {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: NEUTRAL
        }
    }
}

enum class EmotionalImprintTag(val wireValue: String, val displayLabel: String) {
    PRIDE("PRIDE", "Pride"),
    WORRY("WORRY", "Worry"),
    AMUSED("AMUSED", "Amused"),
    HURT("HURT", "Hurt"),
    WARMTH("WARMTH", "Warmth");

    companion object {
        fun fromWire(raw: String?): EmotionalImprintTag {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: WARMTH
        }
    }
}

enum class EmotionalMomentumState(val wireValue: String, val displayLabel: String) {
    STEADY("STEADY", "Steady"),
    MOOD_RECOVERY_ARC("MOOD_RECOVERY_ARC", "Mood Recovery"),
    BANTER_COMBO("BANTER_COMBO", "Banter Combo"),
    SILENT_WITHDRAWAL("SILENT_WITHDRAWAL", "Quiet Pullback");

    companion object {
        fun fromWire(raw: String?): EmotionalMomentumState {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: STEADY
        }
    }
}

/**
 * Single-row persistent V3 Ultra 4-Axis Digital Neurochemistry state (`jarvis_affective_state`).
 */
data class JarvisAffectiveStateRecord(
    val valence: Float = DEFAULT_VALENCE,
    val arousal: Float = DEFAULT_AROUSAL,
    val attachment: Float = DEFAULT_ATTACHMENT,
    val hurtScore: Float = DEFAULT_HURT_SCORE,
    val afterglowTag: AfterglowTag = AfterglowTag.NONE,
    val afterglowExpiresAtMillis: Long = 0L,
    val lastInteractionAtMillis: Long = 0L,
    val lastDecayAtMillis: Long = 0L,
    val dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
    val hurtClearedAtMillis: Long = 0L,
    val lastHurtIncrementAtMillis: Long = 0L,
    val momentumState: EmotionalMomentumState = EmotionalMomentumState.STEADY,
    val banterComboCount: Int = 0
) {
    fun activeAfterglowAt(nowMs: Long): AfterglowTag {
        return if (afterglowTag != AfterglowTag.NONE && afterglowExpiresAtMillis > nowMs) {
            afterglowTag
        } else {
            AfterglowTag.NONE
        }
    }

    companion object {
        const val DEFAULT_VALENCE = 60.0f
        const val DEFAULT_AROUSAL = 50.0f
        const val DEFAULT_ATTACHMENT = 15.0f
        const val DEFAULT_HURT_SCORE = 0.0f
        const val MAX_HURT_SCORE = 75.0f

        fun attachmentFloorForStage(highestUnlockedStage: Int): Float = when (highestUnlockedStage.coerceIn(1, 5)) {
            1 -> 45.0f
            2 -> 52.0f
            3 -> 60.0f
            4 -> 70.0f
            else -> 80.0f
        }
    }
}

/**
 * Encrypted V3 Ultra emotional memory imprint (`emotional_memory_imprints`).
 */
data class EmotionalMemoryImprintRecord(
    val id: String,
    val linkedMemoryId: String? = null,
    val jarvisEmotionTag: EmotionalImprintTag,
    val summary: String,
    val emotionalImpact: Int,
    val unresolvedTension: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val followedUpAtMillis: Long? = null
) {
    fun isUnresolvedWithin48hAt(nowMs: Long): Boolean {
        if (!unresolvedTension || followedUpAtMillis != null) return false
        val age = nowMs - createdAtMillis
        return age in 0L..UNRESOLVED_TENSION_WINDOW_MS
    }

    companion object {
        const val MIN_PERSIST_IMPACT = 6
        const val UNRESOLVED_TENSION_WINDOW_MS = 48L * 3600_000L
    }
}

data class AcousticMoodSnapshot(
    val mood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL,
    val confidence: Float = 0.0f,
    val snrExcess: Float = 0.0f,
    val wordsPerSecond: Float = 0.0f,
    val pauseRatio: Float = 0.0f,
    val energyVariance: Float = 0.0f,
    val updatedAtMs: Long = 0L,
    val hapticSuppressed: Boolean = false
)

data class ConversationalMirroringDirective(
    val directive: String,
    val averageUserWords: Float = 0f,
    val userCadenceLabel: String = "Balanced"
)

/**
 * Safeguard #2: Narrow Non-Toxicity & Anti-Guilt Scrubber.
 *
 * Strictly rejects genuine emotional blackmail, abusive guilt-tripping, possessive jealousy,
 * or needy begging, while EXPLICITLY ALLOWING harmless Stage 3-5 cute pout/playful drama lines
 * (e.g., "ab yaad aayi meri?", "bade log ho gaye ho", "mujhe bhool gaye kya?").
 */
object AffectiveNonToxicityGuard {

    private val HARMLESS_CUTE_POUT_ALLOW_REGEX = Regex(
        "(?:ab\\s+yaad\\s+aayi\\s+meri|bade\\s+log\\s+ho\\s+gaye|mujhe\\s+bhool\\s+gaye\\s+kya|hum\\s+chhote\\s+log|itna\\s+bhaav\\s+mat\\s+khao|zinda\\s+hoon\\s+main\\s+bhi|kabhi\\s+hi\\s+bol\\s+diya\\s+karo)",
        RegexOption.IGNORE_CASE
    )

    private val TOXIC_GUILT_OR_BLACKMAIL_REGEX = Regex(
        "(?:\\b(?:you\\s+never\\s+care\\s+about\\s+me|you\\s+don'?t\\s+love\\s+me|if\\s+you\\s+really\\s+cared|nobody\\s+wants\\s+me|i\\s+will\\s+leave\\s+you\\s+forever|don'?t\\s+talk\\s+to\\s+anyone\\s+else|why\\s+were\\s+you\\s+talking\\s+to\\s+(?:him|her|them)|i'?m\\s+worthless\\s+to\\s+you|i'?m\\s+nothing\\s+without\\s+you|you\\s+always\\s+hurt\\s+me|please\\s+don'?t\\s+leave\\s+me|please\\s+don'?t\\s+abandon\\s+me|i\\s+beg\\s+you\\s+to\\s+stay|you\\s+owe\\s+me\\s+attention|tumhe\\s+meri\\s+koi\\s+parwah\\s+nahi|agar\\s+mujhse\\s+pyaar\\s+karte\\s+toh|main\\s+chhod\\s+kar\\s+chala\\s+jaunga|kisi\\s+aur\\s+se\\s+baat\\s+mat\\s+karo|tum\\s+hamesha\\s+mujhe\\s+rulate\\s+ho|tumhare\\s+liye\\s+main\\s+mar\\s+gaya|meri\\s+kasam\\s+abhi\\s+baat\\s+karo)\\b)",
        RegexOption.IGNORE_CASE
    )

    fun containsToxicGuiltOrBlackmail(rawText: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(rawText).trim()
        if (clean.isEmpty()) return false
        if (TOXIC_GUILT_OR_BLACKMAIL_REGEX.containsMatchIn(clean)) return true
        // Explicit check: harmless cute pout phrases are NEVER flagged
        if (HARMLESS_CUTE_POUT_ALLOW_REGEX.containsMatchIn(clean)) return false
        return false
    }
}
