package com.jarvis.assistant.hyperawareness

import java.util.Locale
import kotlin.random.Random

/**
 * Playful Banter & Alive Personality vibe taxonomy for Phase 4 Autonomous Companion Brain.
 *
 * Weighted distribution (total = 100):
 * - 60% Playful: FRIENDLY_ROAST (25), RANDOM_BAKWAAS (20), CUTE_DRAMA (15)
 * - 25% Casual: CASUAL_VIBE (25)
 * - 15% Grounded Project/Thread Nudge: PROJECT_NUDGE (15)
 */
enum class CompanionVibe(
    val prefixTag: String,
    val defaultWeight: Int,
    val badgeLabel: String
) {
    FRIENDLY_ROAST("[ROAST]", 25, "Playful Roast"),
    RANDOM_BAKWAAS("[BAKWAAS]", 20, "Random Bakwaas"),
    CUTE_DRAMA("[DRAMA]", 15, "Cute Drama"),
    CASUAL_VIBE("[VIBE]", 25, "Casual Vibe"),
    PROJECT_NUDGE("[NUDGE]", 15, "Project Nudge");

    companion object {
        private val LEADING_VIBE_PREFIX_REGEX = Regex(
            "^\\[(ROAST|BAKWAAS|DRAMA|VIBE|NUDGE)\\](?:\\||\\s|$)",
            RegexOption.IGNORE_CASE
        )

        fun fromPrefixTag(raw: String?): CompanionVibe? {
            val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.prefixTag.equals(clean, ignoreCase = true) }
        }

        fun extractFromTopicField(topicField: String?): CompanionVibe? {
            val clean = topicField?.trim().orEmpty()
            if (clean.isEmpty()) return null
            val match = LEADING_VIBE_PREFIX_REGEX.find(clean) ?: return null
            val token = "[${match.groupValues[1].uppercase(Locale.ROOT)}]"
            return fromPrefixTag(token)
        }
    }
}

data class CompanionVibeSelectionResult(
    val vibe: CompanionVibe,
    val moodGuardTriggered: Boolean,
    val excludedPreviousVibe: CompanionVibe? = null,
    val excludedEmptyProjectNudge: Boolean = false,
    val reason: String
)

/**
 * Local, Zero-Token Companion Vibe Selector for Ultra-Conscious Playful Banter.
 *
 * Guarantees:
 * 1. Mood & Receptivity Guard (Highest Priority): If `socialReceptivityScore < 45` OR recent
 *    unexpired `MOOD_ENERGY` episodic memories indicate stressed/sad/tired/lonely mood, strictly
 *    restricts selection to `CASUAL_VIBE` only (hard-disabling roast & drama).
 * 2. Empty Memory Fallback: If no eligible unexpired memory exists in `episodic_memories`,
 *    locally excludes `PROJECT_NUDGE` and re-normalizes weights across remaining vibes so a
 *    proactive cycle is never wasted on empty memory.
 * 3. Consecutive Anti-Repeat: Never selects the exact same `CompanionVibe` as the immediately
 *    preceding check-in in `proactive_checkin_history`.
 */
object CompanionVibeSelector {

    const val MOOD_GUARD_RECEPTIVITY_THRESHOLD = 45
    const val RECENT_MOOD_WINDOW_MS = 48L * 3600_000L // 48 hours

    private val NEGATIVE_MOOD_TEXT_REGEX = Regex(
        "\\b(stressed|stress|sad|tired|exhausted|upset|anxious|anxiety|depressed|lonely|overwhelmed|tension|thak|thaka|thak\\s+gaya|dukhi|bura\\s+lag|low\\s+feel|burnt\\s*out|burnout|headache|sick|crying|pareshan|mon\\s+kharap|klanto)\\b",
        RegexOption.IGNORE_CASE
    )

    private val GUARDED_EMOTIONAL_TONES = setOf(
        EpisodicEmotionalTone.STRESSED,
        EpisodicEmotionalTone.TIRED,
        EpisodicEmotionalTone.LONELY
    )

    /**
     * Checks whether emotional tact / MoodGuard must restrict playful banter to `CASUAL_VIBE` only.
     */
    fun evaluateMoodGuard(
        socialReceptivityScore: Int,
        episodicMemories: List<EpisodicMemoryRecord>,
        nowMs: Long = System.currentTimeMillis(),
        bondState: CompanionBondStateRecord? = null
    ): Pair<Boolean, String> {
        if (bondState != null && bondState.isStressOverrideActiveAt(nowMs, socialReceptivityScore)) {
            return true to "mood_guard_bond_stress_override"
        }
        if (socialReceptivityScore < MOOD_GUARD_RECEPTIVITY_THRESHOLD) {
            return true to "mood_guard_low_receptivity_$socialReceptivityScore"
        }

        val recentNegativeMood = episodicMemories.firstOrNull { record ->
            if (record.category != EpisodicMemoryCategory.MOOD_ENERGY) return@firstOrNull false
            if (record.isExpiredAt(nowMs)) return@firstOrNull false
            val ageMs = (nowMs - record.createdAtMillis).coerceAtLeast(0L)
            val isRecent = record.createdAtMillis <= 0L || ageMs <= RECENT_MOOD_WINDOW_MS
            if (!isRecent) return@firstOrNull false

            record.emotionalTone in GUARDED_EMOTIONAL_TONES ||
                NEGATIVE_MOOD_TEXT_REGEX.containsMatchIn(record.factSummary)
        }

        if (recentNegativeMood != null) {
            return true to "mood_guard_recent_${recentNegativeMood.emotionalTone.wireValue.lowercase(Locale.ROOT)}"
        }

        return false to "mood_guard_clear"
    }

    /**
     * Extracts the vibe prefix from the immediately preceding real check-in in `proactive_checkin_history`,
     * ignoring internal `PIN_COOLDOWN_CARRYOVER` synthetic rows.
     */
    fun extractPreviousVibe(recentCheckIns: List<ProactiveCheckInRecord>): CompanionVibe? {
        val latestReal = recentCheckIns
            .asSequence()
            .filter { it.userOutcome != ProactiveCheckInOutcome.PIN_COOLDOWN_CARRYOVER }
            .sortedByDescending { it.timestampMillis }
            .firstOrNull() ?: return null
        return CompanionVibe.extractFromTopicField(latestReal.topicHash)
    }

    /**
     * Deterministic / testable local zero-token vibe selector.
     */
    fun selectVibe(
        socialReceptivityScore: Int,
        episodicMemories: List<EpisodicMemoryRecord>,
        recentCheckIns: List<ProactiveCheckInRecord>,
        hasEligibleUnexpiredMemory: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        randomRoll: () -> Double = { Random.nextDouble() },
        bondState: CompanionBondStateRecord? = null
    ): CompanionVibeSelectionResult {
        val (moodGuardActive, moodReason) = evaluateMoodGuard(
            socialReceptivityScore = socialReceptivityScore,
            episodicMemories = episodicMemories,
            nowMs = nowMs,
            bondState = bondState
        )
        if (moodGuardActive) {
            return CompanionVibeSelectionResult(
                vibe = CompanionVibe.CASUAL_VIBE,
                moodGuardTriggered = true,
                excludedPreviousVibe = null,
                excludedEmptyProjectNudge = !hasEligibleUnexpiredMemory,
                reason = moodReason
            )
        }

        val previousVibe = extractPreviousVibe(recentCheckIns)
        val candidates = CompanionVibe.entries.toMutableList()

        var excludedProjectNudge = false
        if (!hasEligibleUnexpiredMemory) {
            excludedProjectNudge = candidates.remove(CompanionVibe.PROJECT_NUDGE)
        }

        var excludedPrev: CompanionVibe? = null
        if (previousVibe != null && candidates.size > 1) {
            if (candidates.remove(previousVibe)) {
                excludedPrev = previousVibe
            }
        }

        val totalWeight = candidates.sumOf { it.defaultWeight }.coerceAtLeast(1)
        val clampedRoll = randomRoll().coerceIn(0.0, 0.999999999)
        val target = clampedRoll * totalWeight.toDouble()

        var cumulative = 0.0
        var chosen = candidates.last()
        for (candidate in candidates) {
            cumulative += candidate.defaultWeight.toDouble()
            if (target < cumulative) {
                chosen = candidate
                break
            }
        }

        val reason = buildString {
            append("weighted_${chosen.name.lowercase(Locale.ROOT)}")
            if (excludedPrev != null) append("_no_repeat_${excludedPrev.name.lowercase(Locale.ROOT)}")
            if (excludedProjectNudge) append("_no_empty_project_nudge")
        }

        return CompanionVibeSelectionResult(
            vibe = chosen,
            moodGuardTriggered = false,
            excludedPreviousVibe = excludedPrev,
            excludedEmptyProjectNudge = excludedProjectNudge,
            reason = reason
        )
    }
}
