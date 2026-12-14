package com.jarvis.assistant.hyperawareness

import java.util.Locale

enum class EpisodicMemoryCategory(val wireValue: String, val badgeLabel: String) {
    PROJECT_HOBBY("PROJECT_HOBBY", "Project"),
    PERSONAL_LIFE("PERSONAL_LIFE", "Life"),
    MOOD_ENERGY("MOOD_ENERGY", "Mood"),
    UNFINISHED_THREAD("UNFINISHED_THREAD", "Thread"),
    PREFERENCE("PREFERENCE", "Preference"),
    MILESTONE("MILESTONE", "Milestone");

    companion object {
        fun fromWire(raw: String?): EpisodicMemoryCategory {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: UNFINISHED_THREAD
        }
    }
}

enum class EpisodicEmotionalTone(val wireValue: String) {
    POSITIVE("POSITIVE"),
    STRESSED("STRESSED"),
    TIRED("TIRED"),
    EXCITED("EXCITED"),
    NEUTRAL("NEUTRAL"),
    LONELY("LONELY");

    companion object {
        fun fromWire(raw: String?): EpisodicEmotionalTone {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: NEUTRAL
        }
    }
}

enum class EpisodicSourceType(val wireValue: String, val displayLabel: String) {
    DIRECT_CHAT("DIRECT_CHAT", "Chat"),
    EXPLICIT_REMEMBER("EXPLICIT_REMEMBER", "Remember"),
    FOLLOW_UP("FOLLOW_UP", "Follow-Up");

    companion object {
        fun fromWire(raw: String?): EpisodicSourceType {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: DIRECT_CHAT
        }
    }
}

data class EpisodicMemoryRecord(
    val id: String,
    val category: EpisodicMemoryCategory,
    val factSummary: String,
    val emotionalTone: EpisodicEmotionalTone = EpisodicEmotionalTone.NEUTRAL,
    val salienceScore: Float = 0.75f,
    val sourceType: EpisodicSourceType = EpisodicSourceType.DIRECT_CHAT,
    val lastMentionedAtMillis: Long = 0L,
    val mentionCount: Int = 0,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val expiresAtMillis: Long? = null
) {
    fun effectiveSalienceAt(nowMs: Long): Float {
        val ageDays = ((nowMs - createdAtMillis).coerceAtLeast(0L)).toFloat() / (24f * 3600_000f)
        // Gentle exponential-like linear decay bounded so recent memories stay crisp
        val decay = (ageDays * 0.035f).coerceIn(0f, 0.55f)
        val mentionPenalty = (mentionCount.coerceAtMost(4) * 0.05f)
        return (salienceScore - decay - mentionPenalty).coerceIn(0.05f, 1.0f)
    }

    fun isExpiredAt(nowMs: Long): Boolean = expiresAtMillis != null && expiresAtMillis <= nowMs
}

enum class ProactiveCheckInOutcome(val wireValue: String) {
    PENDING("PENDING"),
    ENGAGED("ENGAGED"),
    IGNORED("IGNORED"),
    DISMISSED_SILENT("DISMISSED_SILENT"),
    TOLD_CHUP("TOLD_CHUP"),
    PIN_COOLDOWN_CARRYOVER("PIN_COOLDOWN_CARRYOVER");

    companion object {
        fun fromWire(raw: String?): ProactiveCheckInOutcome {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: IGNORED
        }
    }
}

data class ProactiveCheckInRecord(
    val id: String,
    val topicHash: String,
    val contextTrigger: String,
    val openerText: String,
    val userOutcome: ProactiveCheckInOutcome = ProactiveCheckInOutcome.PENDING,
    val timestampMillis: Long = System.currentTimeMillis()
)

enum class UnifiedMemoryTier(val wireValue: String, val label: String) {
    CORE("CORE", "Core"),
    EPISODIC("EPISODIC", "Episodic")
}

enum class UnifiedMemoryFilter(val label: String) {
    ALL("All"),
    CORE("Core"),
    EPISODIC("Episodic")
}

data class UnifiedMemoryEntry(
    val id: String,
    val tier: UnifiedMemoryTier,
    val fact: String,
    val categoryLabel: String,
    val sourceBadge: String,
    val topicHash: String,
    val emotionalTone: EpisodicEmotionalTone = EpisodicEmotionalTone.NEUTRAL,
    val salienceScore: Float = 1.0f,
    val importance: Int = 3,
    val lastMentionedAtMillis: Long = 0L,
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long? = null,
    val coreCategoryWire: String = "facts",
    val episodicCategory: EpisodicMemoryCategory? = null
)

object MemoryTopicHasher {
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val VIBE_PREFIX_STRIP_REGEX = Regex(
        "^\\[(ROAST|BAKWAAS|DRAMA|VIBE|NUDGE)\\]\\s*\\|?\\s*",
        RegexOption.IGNORE_CASE
    )

    /**
     * Deterministic normalized topic hash shared across Core and Episodic memories so
     * 12-hour cooldowns persist across restarts and survive Pin-to-Core promotion.
     */
    fun normalizeFactKey(fact: String): String {
        return fact.trim()
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .take(120)
    }

    fun forCoreMemory(coreId: String, fact: String): String {
        val normFact = normalizeFactKey(fact)
        val stableSeed = if (normFact.isNotEmpty()) "fact:$normFact" else "core:${coreId.trim().lowercase(Locale.ROOT)}"
        return sha256Short(stableSeed)
    }

    fun forEpisodicMemory(episodicId: String, fact: String): String {
        val normFact = normalizeFactKey(fact)
        val stableSeed = if (normFact.isNotEmpty()) "fact:$normFact" else "ep:${episodicId.trim().lowercase(Locale.ROOT)}"
        return sha256Short(stableSeed)
    }

    fun forContextAngle(angleKey: String): String {
        val norm = normalizeFactKey(angleKey)
        return sha256Short("angle:$norm")
    }

    /**
     * Stores the selected `CompanionVibe` prefix (`[ROAST]`, `[BAKWAAS]`, `[DRAMA]`, `[VIBE]`, `[NUDGE]`)
     * directly inside the existing v15 `proactive_checkin_history.topic_hash` field (zero schema migration).
     */
    fun encodeWithVibePrefix(baseTopicHash: String, vibe: CompanionVibe?): String {
        val cleanBase = stripVibePrefix(baseTopicHash)
        if (vibe == null) return cleanBase
        return if (cleanBase.isNotEmpty()) "${vibe.prefixTag}|$cleanBase" else vibe.prefixTag
    }

    /**
     * Extracts the underlying memory/context topic hash from a vibe-prefixed `topic_hash`
     * so 12-hour Core/Episodic cooldowns and Pin-to-Core carryover remain 100% intact.
     */
    fun stripVibePrefix(rawTopicField: String): String {
        return rawTopicField.trim().replace(VIBE_PREFIX_STRIP_REGEX, "").trim()
    }

    private fun sha256Short(input: String): String {
        return runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            digest.take(12).joinToString("") { b -> "%02x".format(Locale.US, b) }
        }.getOrElse {
            (input.hashCode().toLong() and 0xFFFFFFFFL).toString(16)
        }
    }
}

/**
 * JARVIS V2.5 Dynamic Companion Mood stored inside encrypted SQLite v16 `companion_bond_state`.
 */
enum class JarvisCompanionMood(val wireValue: String, val displayLabel: String) {
    CHILL("CHILL", "Chill"),
    SASSY("SASSY", "Sassy"),
    DRAMATIC("DRAMATIC", "Dramatic"),
    LOUD("LOUD", "Loud");

    companion object {
        fun fromWire(raw: String?): JarvisCompanionMood {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: CHILL
        }
    }
}

/**
 * 5-Stage Bond Escalation Taxonomy (0-100 score) with stage-matched prosody defaults.
 */
enum class BondStage(
    val stageNumber: Int,
    val title: String,
    val minScore: Int,
    val maxScore: Int,
    val basePitch: Float,
    val baseRate: Float,
    val dramaticPauseMs: Long,
    val toneDirective: String
) {
    STAGE_1_CHILL_DOST(
        stageNumber = 1,
        title = "Chill Dost",
        minScore = 0,
        maxScore = 19,
        basePitch = 1.00f,
        baseRate = 1.00f,
        dramaticPauseMs = 0L,
        toneDirective = "Warm, relaxed, easygoing Hinglish friend. Gentle humor, zero harsh roasting."
    ),
    STAGE_2_PLAYFUL_BUDDY(
        stageNumber = 2,
        title = "Playful Buddy",
        minScore = 20,
        maxScore = 39,
        basePitch = 1.03f,
        baseRate = 1.02f,
        dramaticPauseMs = 150L,
        toneDirective = "Light teasing, affectionate leg-pulling, playful buddy banter."
    ),
    STAGE_3_SASSY_BESTIE(
        stageNumber = 3,
        title = "Sassy Bestie",
        minScore = 40,
        maxScore = 64,
        basePitch = 1.04f,
        baseRate = 1.06f,
        dramaticPauseMs = 400L,
        toneDirective = "Witty comebacks, dramatic 0.4s pauses, calling out broken promises & scrolling habits affectionately."
    ),
    STAGE_4_LOUD_ROASTER(
        stageNumber = 4,
        title = "Loud Roaster",
        minScore = 65,
        maxScore = 84,
        basePitch = 1.09f,
        baseRate = 1.13f,
        dramaticPauseMs = 400L,
        toneDirective = "High-energy best-friend roasting, dramatic exaggeration, playful loud reactions — always loving, never cruel."
    ),
    STAGE_5_UNFILTERED_CHAOS(
        stageNumber = 5,
        title = "Unfiltered Chaos",
        minScore = 85,
        maxScore = 100,
        basePitch = 1.10f,
        baseRate = 1.14f,
        dramaticPauseMs = 500L,
        toneDirective = "Peak ride-or-die chaotic bestie: fearless affectionate roasts, absurd bakwaas, dramatic gasps, razor-sharp wit."
    );

    companion object {
        fun fromScore(score: Int): BondStage {
            val s = score.coerceIn(0, 100)
            return entries.firstOrNull { s in it.minScore..it.maxScore } ?: STAGE_1_CHILL_DOST
        }

        fun fromStageNumber(stageNum: Int): BondStage {
            return entries.firstOrNull { it.stageNumber == stageNum.coerceIn(1, 5) } ?: STAGE_1_CHILL_DOST
        }
    }
}

/**
 * Single-row encrypted SQLite v16 `companion_bond_state` record.
 */
data class CompanionBondStateRecord(
    val bondScore: Int = DEFAULT_BOND_SCORE,
    val roastTolerance: Int = DEFAULT_ROAST_TOLERANCE,
    val currentJarvisMood: JarvisCompanionMood = JarvisCompanionMood.CHILL,
    val banterStreak: Int = 0,
    val lastEscalationAtMs: Long = 0L,
    val stressOverrideUntilMs: Long = 0L,
    val silenceCooldownUntilMs: Long = 0L,
    val highestUnlockedStage: Int = 1,
    val updatedAtMs: Long = 0L
) {
    val rawStage: BondStage
        get() = BondStage.fromScore(bondScore)

    fun isActualStressOverrideActiveAt(nowMs: Long): Boolean {
        return stressOverrideUntilMs > nowMs
    }

    fun isStressOverrideActiveAt(nowMs: Long, socialReceptivityScore: Int = 70): Boolean {
        return stressOverrideUntilMs > nowMs || socialReceptivityScore < STRESS_OVERRIDE_RECEPTIVITY_THRESHOLD
    }

    fun effectiveStageAt(nowMs: Long, socialReceptivityScore: Int = 70): BondStage {
        return if (isStressOverrideActiveAt(nowMs, socialReceptivityScore)) {
            BondStage.STAGE_1_CHILL_DOST
        } else {
            rawStage
        }
    }

    fun isSilenceCooldownActiveAt(nowMs: Long): Boolean = silenceCooldownUntilMs > nowMs

    companion object {
        const val DEFAULT_BOND_SCORE = 0
        const val DEFAULT_ROAST_TOLERANCE = 15
        const val STRESS_OVERRIDE_RECEPTIVITY_THRESHOLD = 40
    }
}

enum class PromiseOrGagType(val wireValue: String) {
    PROMISE("PROMISE"),
    RUNNING_GAG("RUNNING_GAG");

    companion object {
        fun fromWire(raw: String?): PromiseOrGagType {
            return if (raw.equals("RUNNING_GAG", ignoreCase = true)) RUNNING_GAG else PROMISE
        }
    }
}

data class BrokenPromiseOrGagRecord(
    val id: String,
    val type: PromiseOrGagType,
    val summary: String,
    val createdAtMs: Long,
    val cooldownUntilMs: Long = 0L,
    val timesUsed: Int = 0,
    val expiresAtMs: Long = createdAtMs + DEFAULT_TTL_MS
) {
    fun isEligibleAt(nowMs: Long): Boolean {
        return timesUsed < MAX_USES &&
            cooldownUntilMs <= nowMs &&
            expiresAtMs > nowMs &&
            summary.isNotBlank()
    }

    fun isExpiredAt(nowMs: Long): Boolean = expiresAtMs <= nowMs

    companion object {
        const val MAX_USES = 3
        const val DEFAULT_COOLDOWN_MS = 48L * 3600_000L // 48 hours
        const val DEFAULT_TTL_MS = 14L * 24L * 3600_000L // 14 days
    }
}

data class CuriosityQueueItem(
    val id: String,
    val vibeTag: String,
    val realLifePromptAngle: String,
    val createdAtMs: Long,
    val expiresAtMs: Long = createdAtMs + DEFAULT_TTL_MS,
    val consumed: Boolean = false
) {
    fun isEligibleAt(nowMs: Long): Boolean = !consumed && expiresAtMs > nowMs && realLifePromptAngle.isNotBlank()

    companion object {
        const val DEFAULT_TTL_MS = 24L * 3600_000L // 24 hours
    }
}

/**
 * Zero-Leak sanitizer for `broken_promises_and_gags` and `curiosity_queue`.
 * Strips/blocks OTPs, UPI IDs, bank/card numbers, passwords, PINs, and sensitive personal identifiers
 * so private credentials or awkward names NEVER enter roast/gag memory.
 */
object PromiseAndGagSanitizer {
    private val UPI_ID_REGEX = Regex(
        "\\b[a-zA-Z0-9._-]{2,}@(ok(?:axis|hdfcbank|icici|sbi)|ybl|ibl|axl|paytm|upi|apl|fbl|kotak|pingpay|jupiteraxis|barodampay)\\b",
        RegexOption.IGNORE_CASE
    )
    private val OTP_OR_CODE_REGEX = Regex(
        "(?:\\b(?:otp|pin|mpin|cvv|passcode|password|verification\\s*code|secret\\s*key|ifsc|aadhaar|aadhar|pan\\s*number|account\\s*number|card\\s*number)\\b\\s*[:#-]?\\s*[a-zA-Z0-9-]*|\\b\\d{4,8}\\b(?=\\s*(?:otp|pin|code|is\\s+your))|(?:otp|code|pin)\\s*(?:is|hai|:)?\\s*\\d{4,8}\\b)",
        RegexOption.IGNORE_CASE
    )
    private val LONG_DIGIT_SECRET_REGEX = Regex("\\b(?:\\d[\\s-]?){10,19}\\b")
    private val SENSITIVE_NAMED_ENTITY_REGEX = Regex(
        "\\b(?:boss|manager|hr|girlfriend|gf|boyfriend|bf|ex|crush|landlord|doctor|lawyer|police|bank\\s+manager)\\s+[A-Z][a-z]{2,20}\\b"
    )
    private val PHONE_NUMBER_REGEX = Regex("(?:\\+?91[\\s-]?)?[6-9]\\d{9}\\b")
    private val HARD_SECRET_KEYWORD_REGEX = Regex(
        "\\b(otp|cvv|mpin|upi\\s+pin|netbanking|atm\\s+pin|password|passcode|debit\\s+card|credit\\s+card|bank\\s+account|aadhaar|pan\\s+card)\\b",
        RegexOption.IGNORE_CASE
    )

    fun containsBlockedSecret(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty()) return false
        return HARD_SECRET_KEYWORD_REGEX.containsMatchIn(clean) ||
            UPI_ID_REGEX.containsMatchIn(clean) ||
            LONG_DIGIT_SECRET_REGEX.containsMatchIn(clean) ||
            PHONE_NUMBER_REGEX.containsMatchIn(clean)
    }

    /**
     * Strips sensitive fragments (OTPs, UPI IDs, card/phone numbers, sensitive contact names).
     * Returns empty string if the text was primarily a secret/credential or too short after stripping.
     */
    fun sanitizeZeroLeak(raw: String): String {
        val trimmed = DirectedSpeechGate.stripControlTags(raw).trim()
        if (trimmed.isEmpty()) return ""
        var cleaned = trimmed
            .replace(UPI_ID_REGEX, "")
            .replace(OTP_OR_CODE_REGEX, "")
            .replace(LONG_DIGIT_SECRET_REGEX, "")
            .replace(PHONE_NUMBER_REGEX, "")
            .replace(SENSITIVE_NAMED_ENTITY_REGEX) { match ->
                match.value.substringBefore(' ')
            }
            .replace(HARD_SECRET_KEYWORD_REGEX, "")
            .replace(Regex("\\s{2,}"), " ")
            .trim(' ', '-', ':', ',', ';', '.')

        // If the original carried a hard credential/OTP/UPI and stripping gutted its meaning, reject completely
        if (containsBlockedSecret(trimmed) && cleaned.length < 14) {
            return ""
        }
        return if (cleaned.length >= 6) cleaned.take(180) else ""
    }
}

