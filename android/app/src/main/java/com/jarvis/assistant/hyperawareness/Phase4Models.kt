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
