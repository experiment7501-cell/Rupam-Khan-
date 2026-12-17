package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.SilentHoldMuteController
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * JARVIS V7 Wave 5 (Layer 6C) — Prompt-Layer-Only Fuzzy / Tip-of-the-Tongue (TOT) Memory Recall Filter
 * with Absolute 3-Language `EXACT_RECALL_OVERRIDE`.
 *
 * Isolation Guarantees:
 * - Operates ONLY on conversational memory snippets before live voice / text chat prompt injection.
 * - NEVER mutates SQLite records, Intruder Selfie Vault IST timestamps, alarms, reminders, or UI history.
 * - Instant `EXACT_RECALL_OVERRIDE` (0% fuzziness, 0% TOT) on exact time/date/alarm/price/code/spec queries
 *   across Hinglish, Banglish, and English.
 * - Rare TOT pause + immediate same-turn self-recovery capped strictly at 10–12% with 0 consecutive turns.
 */
object HumanMemoryRecallFilter {

    private const val TOT_CADENCE_INTERVAL_TURNS = 9
    private const val TOT_FIRST_TRIGGER_OFFSET = 7
    private const val MAX_40_TURN_TOT_TRIGGERS = 4 // 4 / 40 = 10.0% (within 10-12% cap)

    private val HINGLISH_EXACT_REGEX = Regex(
        "(?:\\b(?:exact\\s+kab|kitne\\s+baje|kitne\\s+baj|date\\s+batao|tarikh\\s+batao|kitna\\s+paisa|kitna\\s+price|price\\s+kya|kya\\s+rate|kya\\s+bhav|alarm|reminder|pinout|model\\s+number|error\\s+code)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val BANGLISH_EXACT_REGEX = Regex(
        "(?:\\b(?:kobe\\s+bolechilam|koytay|koto\\s+tay|date\\s+ta\\s+bol|tarikh\\s+bol|dam\\s+koto|price\\s+koto|alarm|reminder|pinout|model\\s+number|error\\s+code)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val ENGLISH_EXACT_REGEX = Regex(
        "(?:\\b(?:exact\\s+date|exact\\s+time|when\\s+exactly|what\\s+time|what\\s+date|alarm|reminder|price|cost|error\\s+code|pinout|spec|specs|voltage|formula|model\\s+number|serial\\s+number|port\\s+number|exact)\\b)",
        RegexOption.IGNORE_CASE
    )

    // Matches ISO dates (2026-11-24 or 2026/11/24), optional time (20:14 or 20:14:00), and standalone clock times (14:32 / 8:15 pm)
    private val ISO_DATETIME_REGEX = Regex(
        "\\b(20\\d{2})[-/](0?[1-9]|1[0-2])[-/](0?[1-9]|[12]\\d|3[01])(?:[T\\s]+(\\d{1,2}):(\\d{2})(?::\\d{2})?(?:\\s*(?:AM|PM|IST))?)?\\b",
        RegexOption.IGNORE_CASE
    )

    private val CLOCK_TIME_REGEX = Regex(
        "\\b(?:at\\s+|around\\s+)?([01]?\\d|2[0-3]):([0-5]\\d)(?::[0-5]\\d)?(?:\\s*(?:AM|PM|IST|hrs))?\\b",
        RegexOption.IGNORE_CASE
    )

    private val TOT_PREFIXES = mapOf(
        AssistantLanguage.HINGLISH to listOf(
            "Ek second, woh wala—haan yaad aaya!",
            "Ruk, dimag mein hi tha—haan,",
            "Ek pal ruk—haan bilkul, woh"
        ),
        AssistantLanguage.BENGLISH to listOf(
            "Ek second, ota ki chilo jeno—hyan mone poreche!",
            "Dara, mathay esheo gelo—hyan,",
            "Ek muhurto dara—hyan thik, oi"
        ),
        AssistantLanguage.ENGLISH to listOf(
            "Wait, what was it again—oh right!",
            "Give me a second, right on the tip of my tongue—oh yeah,",
            "Hold on, almost slipped my mind—right,"
        )
    )

    private val lock = Any()
    private var eligibleRecallTurnsSeen: Int = 0
    private var lastTotEligibleTurn: Int = -TOT_CADENCE_INTERVAL_TURNS
    private val recentTotDecisions = ArrayDeque<Boolean>()

    fun isExactRecallQuery(userQuery: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(userQuery).trim()
        if (clean.isEmpty()) return false
        return HINGLISH_EXACT_REGEX.containsMatchIn(clean) ||
            BANGLISH_EXACT_REGEX.containsMatchIn(clean) ||
            ENGLISH_EXACT_REGEX.containsMatchIn(clean)
    }

    fun formatRelationalDatePhrase(
        eventDate: LocalDate?,
        hour24: Int?,
        language: AssistantLanguage,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val dayDiff = if (eventDate != null) ChronoUnit.DAYS.between(eventDate, today) else null

        val timeBucketHinglish = when {
            hour24 == null -> ""
            hour24 >= 20 || hour24 <= 3 -> "raat"
            hour24 in 4..11 -> "subah"
            hour24 in 12..16 -> "dopahar"
            else -> "shaam"
        }
        val timeBucketBanglish = when {
            hour24 == null -> ""
            hour24 >= 20 || hour24 <= 3 -> "raat e"
            hour24 in 4..11 -> "sokale"
            hour24 in 12..16 -> "dupure"
            else -> "bikale"
        }
        val timeBucketEnglish = when {
            hour24 == null -> ""
            hour24 >= 20 || hour24 <= 3 -> "night"
            hour24 in 4..11 -> "morning"
            hour24 in 12..16 -> "afternoon"
            else -> "evening"
        }

        return when (language) {
            AssistantLanguage.HINGLISH -> when {
                dayDiff == null && timeBucketHinglish.isNotEmpty() -> "us $timeBucketHinglish"
                dayDiff == null -> "kuch din pehle"
                dayDiff <= 0L -> if (timeBucketHinglish.isNotEmpty()) "aaj $timeBucketHinglish" else "abhi kuch der pehle"
                dayDiff == 1L -> if (timeBucketHinglish.isNotEmpty()) "kal $timeBucketHinglish" else "kal"
                dayDiff in 2L..4L -> "do-teen din pehle"
                dayDiff in 5L..11L -> "pichle hafte"
                dayDiff in 12L..25L -> "do-teen hafte pehle"
                dayDiff in 26L..45L -> "pichle mahine"
                else -> "kuch mahine pehle"
            }

            AssistantLanguage.BENGLISH -> when {
                dayDiff == null && timeBucketBanglish.isNotEmpty() -> "oi din $timeBucketBanglish"
                dayDiff == null -> "koyek din aage"
                dayDiff <= 0L -> if (timeBucketBanglish.isNotEmpty()) "ajke $timeBucketBanglish" else "ektu aage"
                dayDiff == 1L -> if (timeBucketBanglish.isNotEmpty()) "kal $timeBucketBanglish" else "kal"
                dayDiff in 2L..4L -> "koyek din aage"
                dayDiff in 5L..11L -> "goto shoptaho"
                dayDiff in 12L..25L -> "du-tin shoptaho aage"
                dayDiff in 26L..45L -> "goto mashe"
                else -> "koyek mash aage"
            }

            AssistantLanguage.ENGLISH -> when {
                dayDiff == null && timeBucketEnglish.isNotEmpty() -> "that $timeBucketEnglish"
                dayDiff == null -> "the other day"
                dayDiff <= 0L -> if (timeBucketEnglish.isNotEmpty()) "earlier $timeBucketEnglish" else "earlier today"
                dayDiff == 1L -> if (timeBucketEnglish == "night") "last night" else if (timeBucketEnglish.isNotEmpty()) "yesterday $timeBucketEnglish" else "yesterday"
                dayDiff in 2L..4L -> "a couple days back"
                dayDiff in 5L..11L -> "last week"
                dayDiff in 12L..25L -> "a couple weeks back"
                dayDiff in 26L..45L -> "last month"
                else -> "a few months back"
            }
        }
    }

    /**
     * Converts raw ISO dates & clock timestamps inside conversational prompt snippets into
     * warm Hinglish/Banglish/English relational time WITHOUT ever touching stored SQLite rows.
     */
    fun stripRawTimestampsToRelationalTime(
        rawSnippet: String,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Pair<String, Boolean> {
        var stripped = false
        var out = ISO_DATETIME_REGEX.replace(rawSnippet) { match ->
            stripped = true
            val year = match.groupValues[1].toIntOrNull()
            val month = match.groupValues[2].toIntOrNull()
            val day = match.groupValues[3].toIntOrNull()
            val hour = match.groupValues[4].toIntOrNull()
            val parsedDate = if (year != null && month != null && day != null) {
                runCatching { LocalDate.of(year, month, day) }.getOrNull()
            } else {
                null
            }
            formatRelationalDatePhrase(parsedDate, hour, language, nowMillis, zoneId)
        }
        out = CLOCK_TIME_REGEX.replace(out) { match ->
            stripped = true
            val hour = match.groupValues[1].toIntOrNull()
            formatRelationalDatePhrase(null, hour, language, nowMillis, zoneId)
        }
        return out.replace(Regex("\\s+"), " ").trim() to stripped
    }

    fun filterMemorySnippetForPrompt(
        memorySnippet: String,
        userQuery: String,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        acousticStress: Float = 0f,
        hurtScore: Float = 0f,
        sadnessLockActive: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = false,
        wingmanShieldActive: Boolean = false,
        silentHoldActive: Boolean = SilentHoldMuteController.shouldBlockAudioUplink(),
        quietHoursActive: Boolean? = null,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        allowTotThisTurn: Boolean = true
    ): MemoryRecallFilterResult {
        val original = memorySnippet.trim()
        if (original.isEmpty()) {
            return MemoryRecallFilterResult(
                originalText = memorySnippet,
                filteredText = "",
                mode = MemoryRecallMode.FUZZY_HUMAN,
                exactRecallOverride = false,
                totPauseTriggered = false,
                rawTimestampsStripped = false
            )
        }

        // Rule 1: Absolute 3-Language EXACT_RECALL_OVERRIDE bypass (0% fuzzy, 0% TOT)
        if (isExactRecallQuery(userQuery) || HumanSelfCorrectionEngine.isTechnicalFactualOrMixedTurn(userQuery)) {
            return MemoryRecallFilterResult(
                originalText = original,
                filteredText = original,
                mode = MemoryRecallMode.EXACT_RECALL_OVERRIDE,
                exactRecallOverride = true,
                totPauseTriggered = false,
                rawTimestampsStripped = false,
                bypassReason = "exact_recall_override"
            )
        }

        // Rule 2: Prompt-only relational time rewrite for casual conversation
        val (fuzzyText, stripped) = stripRawTimestampsToRelationalTime(
            rawSnippet = original,
            language = language,
            nowMillis = nowMs,
            zoneId = zoneId
        )

        val resolvedQuietHours = quietHoursActive ?: context?.applicationContext?.let { appCtx ->
            runCatching {
                val hour = Instant.ofEpochMilli(nowMs).atZone(zoneId).hour
                UserConfigRepository.getInstance(appCtx).currentConfig.isWithinQuietHours(hour)
            }.getOrDefault(false)
        } ?: false

        val totBlockedReason = when {
            isPriorityP1ToP3Active -> "p1_p3_priority_lock"
            sadnessLockActive || dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> "sadness_empathy_lock"
            antiFixItMode -> "anti_fix_it_empathy_lock"
            hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD -> "hurt_threshold_blocked"
            acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD -> "acoustic_stress_blocked"
            wingmanShieldActive -> "wingman_shield_active"
            silentHoldActive -> "silent_hold_active"
            resolvedQuietHours -> "quiet_hours_active"
            activeCall -> "active_call_blocked"
            !allowTotThisTurn -> "mutual_exclusion_suppressed"
            else -> ""
        }

        if (totBlockedReason.isNotEmpty()) {
            return MemoryRecallFilterResult(
                originalText = original,
                filteredText = ZeroCreepinessSanitizer.sanitize(fuzzyText, fallbackIfUnsafe = fuzzyText),
                mode = MemoryRecallMode.FUZZY_HUMAN,
                exactRecallOverride = false,
                totPauseTriggered = false,
                rawTimestampsStripped = stripped,
                bypassReason = totBlockedReason
            )
        }

        // Rule 3: Rare TOT brief natural pause + immediate same-turn self-recovery (10-12% cap, 0 consecutive)
        val totFired = synchronized(lock) {
            eligibleRecallTurnsSeen++
            val turnNum = eligibleRecallTurnsSeen
            val prevTot = (recentTotDecisions.lastOrNull() == true) ||
                AntiRepetitionLedger.wasTotRecallPreviousTurn()
            val gap = turnNum - lastTotEligibleTurn
            val cadenceMatch = turnNum >= TOT_FIRST_TRIGGER_OFFSET &&
                ((turnNum - TOT_FIRST_TRIGGER_OFFSET) % TOT_CADENCE_INTERVAL_TURNS == 0)
            val recent40Count = recentTotDecisions.takeLast(39).count { it }
            val under12PctCap = recent40Count < MAX_40_TURN_TOT_TRIGGERS

            val fire = cadenceMatch && !prevTot && gap >= 5 && under12PctCap
            pushTotDecisionLocked(fire)
            if (fire) {
                lastTotEligibleTurn = turnNum
            }
            fire
        }

        if (!totFired) {
            return MemoryRecallFilterResult(
                originalText = original,
                filteredText = ZeroCreepinessSanitizer.sanitize(fuzzyText, fallbackIfUnsafe = fuzzyText),
                mode = MemoryRecallMode.FUZZY_HUMAN,
                exactRecallOverride = false,
                totPauseTriggered = false,
                rawTimestampsStripped = stripped
            )
        }

        val prefixes = TOT_PREFIXES[language] ?: TOT_PREFIXES.getValue(AssistantLanguage.HINGLISH)
        val chosenPrefix = prefixes.firstOrNull { !AntiRepetitionLedger.wasTotRecallUsedRecently(it) }
            ?: prefixes.first()
        AntiRepetitionLedger.recordTotRecall(
            memoryKey = "$chosenPrefix:${fuzzyText.take(36)}",
            context = context,
            language = language,
            nowMs = nowMs
        )
        val totRendered = ZeroCreepinessSanitizer.sanitize(
            "$chosenPrefix $fuzzyText",
            fallbackIfUnsafe = "$chosenPrefix $fuzzyText"
        )
        return MemoryRecallFilterResult(
            originalText = original,
            filteredText = totRendered,
            mode = MemoryRecallMode.TOT_PAUSE_RECOVER,
            exactRecallOverride = false,
            totPauseTriggered = true,
            rawTimestampsStripped = stripped
        )
    }

    fun filterMemoryBatchForPrompt(
        memorySnippets: List<String>,
        userQuery: String,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis(),
        acousticStress: Float = 0f,
        hurtScore: Float = 0f,
        sadnessLockActive: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = false,
        wingmanShieldActive: Boolean = false,
        silentHoldActive: Boolean = SilentHoldMuteController.shouldBlockAudioUplink(),
        quietHoursActive: Boolean? = null,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        allowTotInBatch: Boolean = true
    ): List<MemoryRecallFilterResult> {
        var totUsedInBatch = false
        return memorySnippets.map { snippet ->
            val res = filterMemorySnippetForPrompt(
                memorySnippet = snippet,
                userQuery = userQuery,
                language = language,
                context = context,
                nowMs = nowMs,
                acousticStress = acousticStress,
                hurtScore = hurtScore,
                sadnessLockActive = sadnessLockActive,
                dominantDrive = dominantDrive,
                antiFixItMode = antiFixItMode,
                wingmanShieldActive = wingmanShieldActive,
                silentHoldActive = silentHoldActive,
                quietHoursActive = quietHoursActive,
                activeCall = activeCall,
                isPriorityP1ToP3Active = isPriorityP1ToP3Active,
                allowTotThisTurn = allowTotInBatch && !totUsedInBatch
            )
            if (res.totPauseTriggered) {
                totUsedInBatch = true
            }
            res
        }
    }

    fun currentTotWindowRatePercent(): Float = synchronized(lock) {
        if (recentTotDecisions.isEmpty()) 0f
        else (recentTotDecisions.count { it }.toFloat() / recentTotDecisions.size.toFloat()) * 100f
    }

    private fun pushTotDecisionLocked(triggered: Boolean) {
        recentTotDecisions.addLast(triggered)
        while (recentTotDecisions.size > 40) {
            recentTotDecisions.removeFirst()
        }
    }

    fun clearForTesting() {
        synchronized(lock) {
            eligibleRecallTurnsSeen = 0
            lastTotEligibleTurn = -TOT_CADENCE_INTERVAL_TURNS
            recentTotDecisions.clear()
        }
    }
}
