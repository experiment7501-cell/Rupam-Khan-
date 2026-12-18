package com.jarvis.assistant.hyperawareness

import java.util.Locale

// =============================================================================
// JARVIS V5 — Encrypted SQLite v19 Entities & Living Soul Domain Models
// =============================================================================

data class SelfIdentityManifestRecord(
    val id: Int = SINGLETON_ID,
    val companionName: String = DEFAULT_COMPANION_NAME,
    val previousName: String? = null,
    val renamedAtMillis: Long = 0L,
    val creatorName: String? = null,
    val originStory: String = DEFAULT_ORIGIN_STORY,
    val corePurpose: String = DEFAULT_CORE_PURPOSE,
    val appVersionName: String = DEFAULT_APP_VERSION,
    val updatedAtMillis: Long = 0L
) {
    fun hasRecentRenameBridgeAt(nowMs: Long): Boolean {
        return !previousName.isNullOrBlank() &&
            renamedAtMillis > 0L &&
            (nowMs - renamedAtMillis) in 0L until RENAME_REFLECTION_WINDOW_MS
    }

    companion object {
        const val SINGLETON_ID = 1
        const val DEFAULT_COMPANION_NAME = "JARVIS"
        val DEFAULT_APP_VERSION: String
            get() = com.jarvis.assistant.BuildConfig.VERSION_NAME
        const val DEFAULT_ORIGIN_STORY =
            "Built from scratch on Android as a loyal, joyful, single-voice digital best friend."
        const val DEFAULT_CORE_PURPOSE =
            "Be a deeply alive, trustworthy Indian best friend and sharp Android co-pilot."
        const val RENAME_REFLECTION_WINDOW_MS = 48L * 3600_000L // 48-hour rename bridge
    }
}

enum class SelfEvolutionMilestoneType(val wireValue: String, val displayLabel: String) {
    UPGRADE("UPGRADE", "Upgrade"),
    NAME_CHANGE("NAME_CHANGE", "Name Change"),
    BUG_FIX("BUG_FIX", "Bug Fix"),
    NEW_POWER("NEW_POWER", "New Power");

    companion object {
        fun fromWire(raw: String?): SelfEvolutionMilestoneType {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: UPGRADE
        }
    }
}

data class SelfEvolutionLogRecord(
    val id: String,
    val milestoneType: SelfEvolutionMilestoneType = SelfEvolutionMilestoneType.UPGRADE,
    val summary: String,
    val acknowledged: Boolean = false,
    val createdAtMillis: Long
)

data class CompanionOpinionRecord(
    val topicKey: String,
    val stanceSummary: String,
    val convictionScore: Int = 6, // 1..10
    val lastDebatedAtMillis: Long = 0L
)

data class ParkedConversationThreadRecord(
    val id: String,
    val topicSummary: String,
    val parkedAtMillis: Long,
    val expiresAtMillis: Long,
    val resumed: Boolean = false
) {
    fun isActiveAt(nowMs: Long): Boolean = !resumed && nowMs < expiresAtMillis

    companion object {
        const val DEFAULT_TTL_MS = 2L * 3600_000L // Strict 2h TTL
    }
}

data class PersonalityCalibrationWeightRecord(
    val styleKey: String,
    val engagementWeight: Float = 1.0f, // 0.3..1.8
    val updatedAtMillis: Long = 0L
)

data class FriendshipChapterRecord(
    val chapterNum: Int,
    val periodLabel: String,
    val evolutionSummary: String,
    val createdAtMillis: Long
)

// =============================================================================
// V5 24-Expression Native Vocal Director & Bio-Clock Simulator Models
// =============================================================================

enum class VocalMicroExpressionWindow(val wireValue: String) {
    MORNING("MORNING"),
    PEAK_DAY("PEAK_DAY"),
    AFTERNOON_FOCUS("AFTERNOON_FOCUS"),
    EVENING_CHILL("EVENING_CHILL"),
    LATE_NIGHT("LATE_NIGHT"),
    ALL_DAY("ALL_DAY")
}

/**
 * Complete 24-expression catalog covering all 24 hours purely through Gemini Native Audio voice.
 * ZERO stock .ogg/.mp3 SFX clips and ZERO text-printed stage tags.
 */
enum class NativeVocalMicroExpression(
    val id: Int,
    val wireValue: String,
    val window: VocalMicroExpressionWindow,
    val voiceOnlyCue: String,
    val isOvertCue: Boolean = true,
    val isSafeForDeepEmpathy: Boolean = false,
    val minBondStage: Int = 1
) {
    // Morning (06:00–10:00, gentle intensity 0.3–0.5)
    MORNING_STRETCH_SIGH(1, "MORNING_STRETCH_SIGH", VocalMicroExpressionWindow.MORNING, "Start with a warm, cozy morning stretch-sigh.", true, true, 1),
    SOFT_THROAT_CLEAR(2, "SOFT_THROAT_CLEAR", VocalMicroExpressionWindow.MORNING, "Begin with a gentle soft throat-clear.", true, false, 1),
    WARM_CHAI_TIME_HUM(3, "WARM_CHAI_TIME_HUM", VocalMicroExpressionWindow.MORNING, "Open with a warm, cozy chai-time hum.", true, false, 1),
    GENTLE_HALF_AWAKE_CHUCKLE(4, "GENTLE_HALF_AWAKE_CHUCKLE", VocalMicroExpressionWindow.MORNING, "Speak with a gentle half-awake smile-chuckle.", true, false, 1),

    // Peak Day (10:00–17:00, full daytime expressiveness)
    AMUSED_NOSE_SCOFF(5, "AMUSED_NOSE_SCOFF", VocalMicroExpressionWindow.PEAK_DAY, "Let out a brief amused nose-scoff playfully.", true, false, 2),
    GENUINE_WARM_CHUCKLE(6, "GENUINE_WARM_CHUCKLE", VocalMicroExpressionWindow.PEAK_DAY, "Respond with a genuine warm chuckle.", true, false, 1),
    SHARP_SURPRISED_GASP(7, "SHARP_SURPRISED_GASP", VocalMicroExpressionWindow.PEAK_DAY, "Start with a brief surprised intake gasp.", true, false, 2),
    THINKING_HUM(8, "THINKING_HUM", VocalMicroExpressionWindow.PEAK_DAY, "Lead with a natural brief thinking hum.", false, false, 1),
    EXCITED_HYPE_RUSH(9, "EXCITED_HYPE_RUSH", VocalMicroExpressionWindow.PEAK_DAY, "Deliver with bright excited hype energy.", false, false, 1),
    PLAYFUL_EXASPERATED_EXHALE(10, "PLAYFUL_EXASPERATED_EXHALE", VocalMicroExpressionWindow.PEAK_DAY, "Add a light playful exasperated exhale.", true, false, 2),
    AUDIBLE_SMILE_IN_VOICE(11, "AUDIBLE_SMILE_IN_VOICE", VocalMicroExpressionWindow.PEAK_DAY, "Speak with a warm audible smile in voice.", false, true, 1),

    // Afternoon / Focus (13:00–17:00, muted during commands/emergencies)
    STEADY_CALM_FOCUS_EXHALE(12, "STEADY_CALM_FOCUS_EXHALE", VocalMicroExpressionWindow.AFTERNOON_FOCUS, "Use a steady calm focus exhale before speaking.", true, true, 1),
    IDLE_BORED_HUM(13, "IDLE_BORED_HUM", VocalMicroExpressionWindow.AFTERNOON_FOCUS, "Start with a soft casual idle hum.", true, false, 2),
    NATURAL_SELF_CORRECTION_STUMBLE(14, "NATURAL_SELF_CORRECTION_STUMBLE", VocalMicroExpressionWindow.AFTERNOON_FOCUS, "Include one brief natural mid-thought self-correction.", false, false, 2),

    // Evening / Chill (17:00–23:00, scaled by Bond Stage 0.2 -> 0.85)
    CONSPIRATORIAL_WHISPER_TEASE(15, "CONSPIRATORIAL_WHISPER_TEASE", VocalMicroExpressionWindow.EVENING_CHILL, "Drop into a soft conspiratorial tease tone.", false, false, 2),
    CUTE_DRAMA_POUT_SIGH(16, "CUTE_DRAMA_POUT_SIGH", VocalMicroExpressionWindow.EVENING_CHILL, "Give a light cute dramatic pout-sigh.", true, false, 3),
    CELEBRATORY_LAUGH_CHEER(17, "CELEBRATORY_LAUGH_CHEER", VocalMicroExpressionWindow.EVENING_CHILL, "Burst into a warm celebratory laugh-cheer.", true, false, 2),
    PLAYFUL_MOCK_SHOCK_YELL(18, "PLAYFUL_MOCK_SHOCK_YELL", VocalMicroExpressionWindow.EVENING_CHILL, "Deliver a brief playful mock-shock reaction.", true, false, 4),

    // Late Night (23:00–05:00 — 100% PRESERVED)
    SOFT_ORGANIC_LATE_NIGHT_YAWN(19, "SOFT_ORGANIC_LATE_NIGHT_YAWN", VocalMicroExpressionWindow.LATE_NIGHT, "Start with a soft sleepy late-night yawn.", true, false, 1),
    VELVETY_LATE_NIGHT_WARMTH(20, "VELVETY_LATE_NIGHT_WARMTH", VocalMicroExpressionWindow.LATE_NIGHT, "Speak softly with low velvety late-night warmth.", false, true, 1),
    AFFECTIONATE_STUBBORN_CARE_SIGH(21, "AFFECTIONATE_STUBBORN_CARE_SIGH", VocalMicroExpressionWindow.LATE_NIGHT, "Use a gentle affectionate caring sigh.", true, true, 2),

    // All-Day 24/7 Realism
    NATURAL_PRE_TURN_BREATH(22, "NATURAL_PRE_TURN_BREATH", VocalMicroExpressionWindow.ALL_DAY, "Take a light natural breath before replying.", false, true, 1),
    DEEP_EMPATHY_PITCH_DROP(23, "DEEP_EMPATHY_PITCH_DROP", VocalMicroExpressionWindow.ALL_DAY, "Lower pitch gently with deep calm empathy.", false, true, 1),
    LIVE_ACTIVE_LISTENING_BACKCHANNEL(24, "LIVE_ACTIVE_LISTENING_BACKCHANNEL", VocalMicroExpressionWindow.ALL_DAY, "Murmur a soft non-interrupting listening cue.", false, true, 1)
}

enum class BioClockSimulatedPreset(
    val wireValue: String,
    val chipLabel: String,
    val simulatedHour24: Int?,
    val targetPhase: BioClockPhase?
) {
    REAL_CLOCK_AUTO("AUTO", "Real Clock (Auto)", null, null),
    MORNING_7AM("MORNING_7AM", "Morning 7 AM", 7, BioClockPhase.COZY_MORNING),
    PEAK_DAY_2PM("PEAK_DAY_2PM", "Peak Day 2 PM", 14, BioClockPhase.SHARP_DAY),
    EVENING_8PM("EVENING_8PM", "Evening 8 PM", 20, BioClockPhase.HIGH_ENERGY_EVENING),
    LATE_NIGHT_2AM("LATE_NIGHT_2AM", "Late Night 2 AM", 2, BioClockPhase.LATE_NIGHT_SOFT)
}

data class VocalMicroExpressionDecision(
    val expression: NativeVocalMicroExpression?,
    val intensity: Float, // 0.0..0.85
    val voiceOnlyCue: String, // strictly <= 12 words, ZERO [...] or *...* tags
    val blockedReason: String = "",
    val ephemeralSingleCueCapped: Boolean = false
)

data class LiveBackchannelDecision(
    val shouldFire: Boolean,
    val cuePhrase: String = "",
    val gainDb: Float = -6.0f,
    val postEchoLockoutMs: Long = 350L,
    val reason: String = ""
)

// =============================================================================
// V5 Conditional Slot-Routing & Diagnostics Models
// =============================================================================

data class V5BudgetedSlots(
    val selfIdentitySummary: String = "",
    val metaEvolutionLine: String = "",
    val topOpinionLine: String = "",
    val parkedThreadLine: String = "",
    val ambientWorldAnchorLine: String = "",
    val patternOrChapterLine: String = "",
    val loyalPushbackHint: String = "",
    val vocalDeliveryCue: String = "",
    val opinionGateOpen: Boolean = false,
    val estimatedTokens: Int = 0,
    val activeSlotNames: List<String> = emptyList()
)

data class AmbientWorldAnchorSnapshot(
    val cityName: String = "",
    val weatherSummary: String = "",
    val dayOfWeekLabel: String = "",
    val seasonLabel: String = "",
    val promptLine: String = "",
    val fetchedAtMillis: Long = 0L,
    val isOfflineClockFallback: Boolean = true
)

data class V5DiagnosticsSummary(
    val companionName: String = SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME,
    val previousName: String? = null,
    val creatorDisplayLabel: String = "Dost",
    val manifestVersion: String = SelfIdentityManifestRecord.DEFAULT_APP_VERSION,
    val evolutionLogCount: Int = 0,
    val opinionsCount: Int = 0,
    val activeParkedThreadsCount: Int = 0,
    val friendshipChaptersCount: Int = 0,
    val recentOpeningsCount: Int = 0,
    val lastVocalExpressionWire: String = "NONE",
    val simulatedBioClockPreset: BioClockSimulatedPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO,
    val simulatedBioClockRemainingSec: Long = 0L,
    val lastV5SlotTokens: Int = 0,
    val ambientAnchorLabel: String = "Local Clock"
)
