package com.jarvis.assistant.autoreply

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class CommitmentTimingType(val wireValue: String) {
    TIMED("TIMED"),
    UNTIMED("UNTIMED");

    companion object {
        fun fromWire(raw: String?): CommitmentTimingType {
            return entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: UNTIMED
        }
    }
}

enum class CommitmentReminderStatus(val wireValue: String) {
    PENDING("PENDING"),
    SNOOZED("SNOOZED"),
    SPOKEN("SPOKEN"),
    DEFERRED("DEFERRED"),
    OVERDUE("OVERDUE"),
    RESOLVED("RESOLVED"),
    CANCELLED("CANCELLED");

    val isActiveForMutation: Boolean
        get() = this == PENDING || this == SNOOZED || this == DEFERRED

    val isVisibleInFollowUps: Boolean
        get() = this != RESOLVED && this != CANCELLED

    companion object {
        fun fromWire(raw: String?): CommitmentReminderStatus {
            return entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: PENDING
        }
    }
}

enum class CommitmentMutationAction {
    CREATE_OR_MERGE,
    RESCHEDULE,
    CANCEL
}

data class ExtractedCommitment(
    val summary: String,
    val dueHint: String = "",
    val urgency: String = "normal",
    val timingType: CommitmentTimingType = CommitmentTimingType.UNTIMED,
    val triggerAtMillis: Long? = null,
    val intentFingerprint: String = "",
    val sourceOrigin: String = "incoming",
    val mutationAction: CommitmentMutationAction = CommitmentMutationAction.CREATE_OR_MERGE,
    val categoryKey: String = "general"
)

data class ResolvedCommitmentTime(
    val triggerAtMillis: Long,
    val displayHint: String
)

/**
 * Multilingual 2-Tier Commitment Extractor & Time Resolver (English, Hinglish, Hindi, Bengali/Benglish).
 *
 * Guarantees:
 * - Scans BOTH incoming messages and JARVIS outgoing auto-replies (Decision 4).
 * - Uses an injectable [Clock] for deterministic unit testing and [ZoneId.systemDefault] wall-clock math.
 * - Enforces a strict No-Fake-Alarm rule: vague promises ("later", "soon", "baad mein", "pore kotha bolbo")
 *   ALWAYS stay [CommitmentTimingType.UNTIMED] (`triggerAtMillis = null`).
 * - Applies smart AM/PM inference and a minimum `+30s` future buffer so alarms are never scheduled in the past.
 * - Detects live reschedule ("make it 6 pm instead", "7 tay kore de") and cancel ("cancel today", "lagbe na")
 *   mutations and computes a normalized per-sender [intentFingerprint] for zero-duplicate merging.
 */
object CommitmentExtractor {

    const val MIN_FUTURE_BUFFER_MS = 30_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    fun clearForTesting() {
        clockOverrideForTesting = null
    }

    private fun resolveClock(clock: Clock?): Clock = clock ?: clockOverrideForTesting ?: Clock.systemDefaultZone()

    private val CALLBACK_REGEX = Regex(
        "(?:\\b(?:call|phone|ring)\\s+(?:me|you)?\\s*(?:back|later|soon|again|tomorrow|tonight|morning|evening|afternoon|shortly|once|when|sometime|in\\b|after\\b|within\\b|at\\b|by\\b|around\\b)|\\b(?:call|phone)\\s+(?:me|you)(?=\\s*$|\\s*[.,!?])|\\bring\\s+(?:me|you)\\b|\\bcall\\s+kar(?:na|o|dena|unga|ungi|bo|chi|chhi)?\\b|\\bcall\\s+kor(?:o|bo|chi)\\b|\\bphone\\s+kor(?:o|bo|chi)\\b|\\bekbar\\s+call\\b|\\bmujhe\\s+call\\b|\\bget\\s+back\\s+to\\s+you\\b|\\bbaat\\s+(?:karte(?:\\s+hain)?|karenge|karunga|karungi|hogi)\\b|\\bbaad\\s+mein\\s+baat\\b|\\bbad\\s+me\\s+baat\\b|\\bkotha\\s+(?:bolbo|hobe)\\b|\\bpore\\s+kotha\\b|\\btalk\\s+later\\b|\\bcatch\\s+up\\s+later\\b|\\breply\\s+later\\b)",
        RegexOption.IGNORE_CASE
    )
    private val SCHEDULE_REGEX = Regex(
        "\\b(meet(?:ing|up)?|milte|milna|dekha\\s+hobe|kal\\s+(?:aa|mil|call)|appointment|session|standup|zoom|gmeet|talk\\s+at|connect\\s+at)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DELIVERABLE_REGEX = Regex(
        "\\b(send\\s+(?:me\\s+|you\\s+)?(?:the\\s+)?(?:file|pdf|doc|document|report|link|notes|photo|photos|invoice|code|details)|bhej\\s+(?:dena|dunga|do)|bhejo|pathiye\\s+(?:dio|debo)|pathao|share\\s+(?:the\\s+)?(?:file|link|report|notes))\\b",
        RegexOption.IGNORE_CASE
    )
    private val REMINDER_ACTION_REGEX = Regex(
        "\\b(don'?t\\s+forget|remind(?:er)?|yaad\\s+(?:rakhna|dilana)|mone\\s+rakho|deadline|submit|follow\\s+up)\\b",
        RegexOption.IGNORE_CASE
    )

    private val CANCEL_REGEX = Regex(
        "\\b(cancel\\s+(?:today|it|that|the\\s+meeting|the\\s+call|plan|kore\\s+de|kar\\s+de)|lagbe\\s+na|dorkar\\s+nei|rehne\\s+de|chhodo|never\\s+mind|nevermind|bad\\s+de|drop\\s+it|no\\s+need\\s+to\\s+(?:call|meet|send))\\b",
        RegexOption.IGNORE_CASE
    )

    private val RESCHEDULE_REGEX = Regex(
        "\\b(make\\s+it|instead|reschedule|shift\\s+(?:it\\s+)?to|push\\s+(?:it\\s+)?to|move\\s+(?:it\\s+)?to|kore\\s+de|kar\\s+de|kor\\s+de|change\\s+to|postpone\\s+to)\\b",
        RegexOption.IGNORE_CASE
    )

    // Relative duration patterns across EN / Hinglish / Hindi / Benglish / Bengali
    private val RELATIVE_EN_REGEX = Regex(
        "\\b(?:in|after|within)\\s+(\\d{1,3})\\s*(mins?|minutes?|m\\b|hrs?|hours?|h\\b)",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_INDIC_POST_REGEX = Regex(
        "\\b(\\d{1,3})\\s*(mins?|minutes?|minit|m|hrs?|hours?|ghanta|ghante|ghonta)\\s*(?:pore|por|baad|bad|mein|me|er\\s+moddhe)\\b",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_HALF_HOUR_REGEX = Regex(
        "\\b(half\\s+an?\\s+hour|aadhe\\s+ghante|adhe\\s+ghante|adh\\s+ghonta)\\b",
        RegexOption.IGNORE_CASE
    )

    // Explicit clock time patterns (supports optional day/period hints)
    private val CLOCK_TIME_REGEX = Regex(
        "\\b(?:at\\s+|by\\s+|around\\s+|kal\\s+|tomorrow\\s+|aaj\\s+|today\\s+|ajke\\s+|tonight\\s+|subah\\s+|morning\\s+|sokal\\s+|shaam\\s+|sham\\s+|evening\\s+|sondhe\\s+|sondha\\s+|bikal\\s+|bikel\\s+|afternoon\\s+|night\\s+|rat\\s+|raat\\s+)*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje|bj|ta|tay|te|taye)?\\b",
        RegexOption.IGNORE_CASE
    )

    private val CLOCK_INDICATOR_REGEX = Regex(
        "(?:\\b(?:at|by|around)\\s+\\d{1,2}(?::\\d{2})?\\b|\\b\\d{1,2}:\\d{2}\\b|\\b\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|baje|bj|tay|taye|ta\\b|te\\b)|\\b(?:subah|sokal|morning|shaam|sham|evening|sondhe|sondha|bikal|bikel|afternoon|tonight|raat|rat)\\s+\\d{1,2}\\b)",
        RegexOption.IGNORE_CASE
    )

    private val TOMORROW_HINT_REGEX = Regex(
        "\\b(tomorrow|kal|agamil?kal|next\\s+day)\\b",
        RegexOption.IGNORE_CASE
    )
    private val MORNING_HINT_REGEX = Regex(
        "\\b(morning|subah|sokal|sokale|am)\\b",
        RegexOption.IGNORE_CASE
    )
    private val EVENING_OR_PM_HINT_REGEX = Regex(
        "\\b(evening|afternoon|shaam|sham|sondhe|sondha|bikal|bikel|tonight|night|raat|rat|pm)\\b",
        RegexOption.IGNORE_CASE
    )

    private val VAGUE_TIME_ONLY_REGEX = Regex(
        "\\b(later|soon|baad\\s+mein|bad\\s+me|pore|pore\\s+kotha\\s+bolbo|when\\s+free|jab\\s+free|free\\s+hoye|afterwards|sometime)\\b",
        RegexOption.IGNORE_CASE
    )

    private val NATIVE_BANGLA_CANCEL = listOf("লাগবে না", "বাদ দে", "ক্যান্সেল")
    private val NATIVE_BANGLA_MIN_AFTER = Regex("(\\d{1,3})\\s*(?:মিনিট|ঘণ্টা|ঘন্টা)\\s*(?:পর|পরে)")
    private val NATIVE_HINDI_MIN_AFTER = Regex("(\\d{1,3})\\s*(?:मिनट|घंटे|घंटा)\\s*(?:बाद|में)")

    private val DISPLAY_TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    /**
     * Normalizes Bengali/Devanagari digits (০-৯ / ०-९) to ASCII digits so regex parsing works uniformly.
     */
    internal fun normalizeIndicDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '\u09E6'..'\u09EF' -> sb.append(('0'.code + (ch.code - '\u09E6'.code)).toChar())
                in '\u0966'..'\u096F' -> sb.append(('0'.code + (ch.code - '\u0966'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Parses explicit or relative multilingual time expressions strictly into a future local epoch
     * (`>= now + 30s`). Returns `null` for vague phrases ("later", "soon", "baad mein", "pore kotha bolbo")
     * so NO fake alarm is ever scheduled.
     */
    @JvmStatic
    @JvmOverloads
    fun parseScheduledTime(
        rawText: String,
        clock: Clock? = null
    ): ResolvedCommitmentTime? {
        val normalized = normalizeIndicDigits(rawText).trim()
        if (normalized.isEmpty()) return null

        val activeClock = resolveClock(clock)
        val zone = activeClock.zone ?: ZoneId.systemDefault()
        val nowZdt = ZonedDateTime.now(activeClock).withZoneSameInstant(zone)
        val nowMs = nowZdt.toInstant().toEpochMilli()

        // 1. Relative durations (English, Hinglish, Benglish, Bengali, Hindi)
        RELATIVE_EN_REGEX.find(normalized)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@let
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            val deltaMs = if (unit.startsWith("h")) value * 60L * 60_000L else value * 60_000L
            if (deltaMs >= MIN_FUTURE_BUFFER_MS) {
                val target = nowZdt.plusSeconds(deltaMs / 1000L)
                return ResolvedCommitmentTime(
                    triggerAtMillis = target.toInstant().toEpochMilli(),
                    displayHint = formatDisplayHint(nowZdt.toLocalDate(), target)
                )
            }
        }

        RELATIVE_INDIC_POST_REGEX.find(normalized)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@let
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            val isHours = unit.startsWith("h") || unit.startsWith("g")
            val deltaMs = if (isHours) value * 60L * 60_000L else value * 60_000L
            if (deltaMs >= MIN_FUTURE_BUFFER_MS) {
                val target = nowZdt.plusSeconds(deltaMs / 1000L)
                return ResolvedCommitmentTime(
                    triggerAtMillis = target.toInstant().toEpochMilli(),
                    displayHint = formatDisplayHint(nowZdt.toLocalDate(), target)
                )
            }
        }

        NATIVE_BANGLA_MIN_AFTER.find(normalized)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@let
            val isHours = m.value.contains("ঘণ্টা") || m.value.contains("ঘন্টা")
            val deltaMs = if (isHours) value * 60L * 60_000L else value * 60_000L
            if (deltaMs >= MIN_FUTURE_BUFFER_MS) {
                val target = nowZdt.plusSeconds(deltaMs / 1000L)
                return ResolvedCommitmentTime(
                    triggerAtMillis = target.toInstant().toEpochMilli(),
                    displayHint = formatDisplayHint(nowZdt.toLocalDate(), target)
                )
            }
        }

        NATIVE_HINDI_MIN_AFTER.find(normalized)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@let
            val isHours = m.value.contains("घंट")
            val deltaMs = if (isHours) value * 60L * 60_000L else value * 60_000L
            if (deltaMs >= MIN_FUTURE_BUFFER_MS) {
                val target = nowZdt.plusSeconds(deltaMs / 1000L)
                return ResolvedCommitmentTime(
                    triggerAtMillis = target.toInstant().toEpochMilli(),
                    displayHint = formatDisplayHint(nowZdt.toLocalDate(), target)
                )
            }
        }

        if (RELATIVE_HALF_HOUR_REGEX.containsMatchIn(normalized)) {
            val target = nowZdt.plusMinutes(30)
            return ResolvedCommitmentTime(
                triggerAtMillis = target.toInstant().toEpochMilli(),
                displayHint = formatDisplayHint(nowZdt.toLocalDate(), target)
            )
        }

        // 2. Explicit clock time (must contain an unambiguous clock indicator so random numbers never trigger alarms)
        val hasBanglaClock = normalized.contains("টায়") || normalized.contains("টা") || normalized.contains("बजे")
        if (!CLOCK_INDICATOR_REGEX.containsMatchIn(normalized) && !hasBanglaClock) {
            return null
        }

        val match = CLOCK_TIME_REGEX.findAll(normalized).firstOrNull { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@firstOrNull false
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val suffix = m.groupValues[3]
            val hasColon = m.groupValues[2].isNotEmpty()
            val preceding = m.value.lowercase(Locale.ROOT)
            val hasExplicitMarker = suffix.isNotEmpty() || hasColon ||
                preceding.contains("at ") || preceding.contains("by ") || preceding.contains("around ") ||
                preceding.contains("subah") || preceding.contains("sokal") ||
                preceding.contains("shaam") || preceding.contains("sondhe") ||
                preceding.contains("bikal") || preceding.contains("morning") ||
                preceding.contains("evening") || preceding.contains("tonight") ||
                preceding.contains("raat") || preceding.contains("rat") || hasBanglaClock
            hasExplicitMarker && h in 0..23 && min in 0..59
        } ?: return null

        val rawHour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val suffixLower = match.groupValues[3].lowercase(Locale.ROOT)
        val fullLower = normalized.lowercase(Locale.ROOT)

        val isTomorrowExplicit = TOMORROW_HINT_REGEX.containsMatchIn(fullLower) ||
            normalized.contains("কাল") || normalized.contains("कल")
        val hasMorningHint = suffixLower == "am" ||
            (suffixLower != "pm" && (MORNING_HINT_REGEX.containsMatchIn(fullLower) ||
                normalized.contains("সকাল") || normalized.contains("सुबह")))
        val hasEveningOrPmHint = suffixLower == "pm" ||
            (suffixLower != "am" && (EVENING_OR_PM_HINT_REGEX.containsMatchIn(fullLower) ||
                normalized.contains("বিকাল") || normalized.contains("সন্ধ্যা") ||
                normalized.contains("রাত") || normalized.contains("शाम")))

        val baseDate: LocalDate = if (isTomorrowExplicit) nowZdt.toLocalDate().plusDays(1) else nowZdt.toLocalDate()

        val resolvedZdt: ZonedDateTime = when {
            rawHour > 12 -> {
                val candidate = ZonedDateTime.of(baseDate, LocalTime.of(rawHour, minute), zone)
                if (!isTomorrowExplicit && candidate.toInstant().toEpochMilli() < nowMs + MIN_FUTURE_BUFFER_MS) {
                    candidate.plusDays(1)
                } else {
                    candidate
                }
            }
            hasMorningHint -> {
                val h24 = if (rawHour == 12) 0 else rawHour
                val candidate = ZonedDateTime.of(baseDate, LocalTime.of(h24, minute), zone)
                if (!isTomorrowExplicit && candidate.toInstant().toEpochMilli() < nowMs + MIN_FUTURE_BUFFER_MS) {
                    candidate.plusDays(1)
                } else {
                    candidate
                }
            }
            hasEveningOrPmHint -> {
                val h24 = if (rawHour in 1..11) rawHour + 12 else rawHour
                val candidate = ZonedDateTime.of(baseDate, LocalTime.of(h24, minute), zone)
                if (!isTomorrowExplicit && candidate.toInstant().toEpochMilli() < nowMs + MIN_FUTURE_BUFFER_MS) {
                    candidate.plusDays(1)
                } else {
                    candidate
                }
            }
            else -> {
                // Smart AM/PM inference for bare 1..12 hour ("at 5", "5 baje", "9 baje")
                val amHour = if (rawHour == 12) 0 else rawHour
                val pmHour = if (rawHour == 12) 12 else rawHour + 12
                val todayAm = ZonedDateTime.of(baseDate, LocalTime.of(amHour, minute), zone)
                val todayPm = ZonedDateTime.of(baseDate, LocalTime.of(pmHour, minute), zone)
                val minValid = nowMs + MIN_FUTURE_BUFFER_MS

                when {
                    isTomorrowExplicit -> {
                        // Bare hour with "tomorrow/kal": 1..6 -> PM, 7..12 -> AM/noon
                        if (rawHour in 1..6) todayPm else todayAm
                    }
                    rawHour in 1..6 -> {
                        // Daytime bare hours 1..6 almost always refer to afternoon/evening PM
                        if (todayPm.toInstant().toEpochMilli() >= minValid) todayPm else todayPm.plusDays(1)
                    }
                    rawHour in 7..11 -> {
                        when {
                            todayAm.toInstant().toEpochMilli() >= minValid -> todayAm
                            todayPm.toInstant().toEpochMilli() >= minValid -> todayPm
                            else -> todayAm.plusDays(1)
                        }
                    }
                    else -> { // 12
                        if (todayPm.toInstant().toEpochMilli() >= minValid) todayPm else todayPm.plusDays(1)
                    }
                }
            }
        }

        val finalEpoch = resolvedZdt.toInstant().toEpochMilli()
        if (finalEpoch < nowMs + MIN_FUTURE_BUFFER_MS) return null

        return ResolvedCommitmentTime(
            triggerAtMillis = finalEpoch,
            displayHint = formatDisplayHint(nowZdt.toLocalDate(), resolvedZdt)
        )
    }

    private fun formatDisplayHint(today: LocalDate, target: ZonedDateTime): String {
        val timeText = target.toLocalTime().format(DISPLAY_TIME_FMT)
        return when (target.toLocalDate()) {
            today -> timeText
            today.plusDays(1) -> "Tomorrow $timeText"
            else -> "${target.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${target.dayOfMonth} $timeText"
        }
    }

    @JvmStatic
    fun buildIntentFingerprint(senderName: String, categoryKey: String): String {
        val normSender = JarvisAutonomousDatabase.normalizeContactRuleKey(senderName)
        val cleanCat = categoryKey.trim().lowercase(Locale.ROOT).ifEmpty { "general" }
        return "$normSender|$cleanCat"
    }

    /**
     * Extracts a commitment or mutation (RESCHEDULE / CANCEL) from a single message.
     * Preserved for backward compatibility with existing callers and tests.
     */
    @JvmStatic
    @JvmOverloads
    fun extract(
        senderName: String,
        incomingMessage: String,
        urgencyLevel: MessageUrgencyLevel = MessageUrgencyLevel.NORMAL,
        sourceOrigin: String = "incoming",
        clock: Clock? = null
    ): ExtractedCommitment? {
        val text = incomingMessage.trim()
        if (text.length < 4) return null

        val lower = normalizeIndicDigits(text).lowercase(Locale.ROOT)
        val cleanSender = senderName.trim().ifEmpty { "Contact" }
        val resolvedUrgency = urgencyToWire(urgencyLevel)

        // 1. Check cancellation mutation ("cancel today", "lagbe na", "rehne de")
        val isCancel = CANCEL_REGEX.containsMatchIn(lower) || NATIVE_BANGLA_CANCEL.any { text.contains(it) }
        if (isCancel) {
            return ExtractedCommitment(
                summary = "Cancelled follow-up ($cleanSender)",
                dueHint = "",
                urgency = resolvedUrgency,
                timingType = CommitmentTimingType.UNTIMED,
                triggerAtMillis = null,
                intentFingerprint = buildIntentFingerprint(cleanSender, "any"),
                sourceOrigin = sourceOrigin,
                mutationAction = CommitmentMutationAction.CANCEL,
                categoryKey = "any"
            )
        }

        // 2. Check reschedule mutation ("make it 6 pm instead", "7 tay kore de")
        val parsedTime = parseScheduledTime(text, clock)
        val isReschedule = RESCHEDULE_REGEX.containsMatchIn(lower) && parsedTime != null
        if (isReschedule && parsedTime != null) {
            val cat = detectCategoryKey(text, lower) ?: "any"
            val compactMsg = text.replace(Regex("\\s+"), " ").take(110)
            return ExtractedCommitment(
                summary = "Rescheduled ($cleanSender): $compactMsg",
                dueHint = parsedTime.displayHint,
                urgency = resolvedUrgency,
                timingType = CommitmentTimingType.TIMED,
                triggerAtMillis = parsedTime.triggerAtMillis,
                intentFingerprint = buildIntentFingerprint(cleanSender, cat),
                sourceOrigin = sourceOrigin,
                mutationAction = CommitmentMutationAction.RESCHEDULE,
                categoryKey = cat
            )
        }

        // 3. Standard commitment category detection
        val cat = detectCategoryKey(text, lower) ?: return null
        val kindLabel = categoryDisplayLabel(cat)
        val compactMsg = text.replace(Regex("\\s+"), " ").take(110)
        val summary = "$kindLabel ($cleanSender): $compactMsg"

        val timingType = if (parsedTime != null) CommitmentTimingType.TIMED else CommitmentTimingType.UNTIMED
        val dueHint = when {
            parsedTime != null -> parsedTime.displayHint
            VAGUE_TIME_ONLY_REGEX.containsMatchIn(lower) -> "" // Strict No-Fake-Alarm: stay UNTIMED
            else -> ""
        }

        return ExtractedCommitment(
            summary = summary,
            dueHint = dueHint,
            urgency = resolvedUrgency,
            timingType = timingType,
            triggerAtMillis = parsedTime?.triggerAtMillis,
            intentFingerprint = buildIntentFingerprint(cleanSender, cat),
            sourceOrigin = sourceOrigin,
            mutationAction = CommitmentMutationAction.CREATE_OR_MERGE,
            categoryKey = cat
        )
    }

    /**
     * Dual-source extractor scanning BOTH the incoming message burst AND JARVIS's outgoing auto-reply
     * (Confirmed Decisions 4 & 5). Merges matching commitments into a single deduplicated result,
     * preferring the resolved [CommitmentTimingType.TIMED] timestamp whenever either side specifies a concrete time.
     */
    @JvmStatic
    @JvmOverloads
    fun extractFromConversationTurn(
        senderName: String,
        incomingMessage: String,
        jarvisReplyText: String? = null,
        urgencyLevel: MessageUrgencyLevel = MessageUrgencyLevel.NORMAL,
        clock: Clock? = null
    ): ExtractedCommitment? {
        val fromIncoming = extract(
            senderName = senderName,
            incomingMessage = incomingMessage,
            urgencyLevel = urgencyLevel,
            sourceOrigin = "incoming",
            clock = clock
        )
        val fromReply = if (!jarvisReplyText.isNullOrBlank()) {
            extract(
                senderName = senderName,
                incomingMessage = jarvisReplyText,
                urgencyLevel = urgencyLevel,
                sourceOrigin = "jarvis_reply",
                clock = clock
            )
        } else {
            null
        }

        if (fromIncoming == null) return fromReply
        if (fromReply == null) return fromIncoming

        // Cancellation from incoming always takes precedence
        if (fromIncoming.mutationAction == CommitmentMutationAction.CANCEL) return fromIncoming

        // Merge both into ONE record (never double-schedule two alarms for the same conversation turn)
        val preferredTimed = when {
            fromIncoming.timingType == CommitmentTimingType.TIMED && fromReply.timingType != CommitmentTimingType.TIMED -> fromIncoming
            fromReply.timingType == CommitmentTimingType.TIMED && fromIncoming.timingType != CommitmentTimingType.TIMED -> fromReply
            fromReply.timingType == CommitmentTimingType.TIMED -> fromReply // JARVIS confirmed concrete callback time
            else -> fromIncoming
        }

        return fromIncoming.copy(
            dueHint = preferredTimed.dueHint,
            timingType = preferredTimed.timingType,
            triggerAtMillis = preferredTimed.triggerAtMillis,
            sourceOrigin = "both",
            mutationAction = if (fromIncoming.mutationAction == CommitmentMutationAction.RESCHEDULE) {
                CommitmentMutationAction.RESCHEDULE
            } else {
                CommitmentMutationAction.CREATE_OR_MERGE
            }
        )
    }

    private fun detectCategoryKey(rawText: String, lower: String): String? {
        return when {
            CALLBACK_REGEX.containsMatchIn(lower) ||
                rawText.contains("কল") ||
                rawText.contains("কথা বলব") ||
                rawText.contains("কথা হবে") ||
                rawText.contains("कॉल") ||
                rawText.contains("बात करते") ||
                rawText.contains("बात करेंगे") -> "callback"
            DELIVERABLE_REGEX.containsMatchIn(lower) ||
                rawText.contains("পাঠাও") ||
                rawText.contains("ফাইল") ||
                rawText.contains("भेज दे") -> "deliverable"
            SCHEDULE_REGEX.containsMatchIn(lower) || rawText.contains("দেখা") -> "meetup"
            REMINDER_ACTION_REGEX.containsMatchIn(lower) ||
                rawText.contains("মনে") ||
                rawText.contains("याद रख") -> "action"
            else -> null
        }
    }

    private fun categoryDisplayLabel(categoryKey: String): String = when (categoryKey) {
        "callback" -> "Callback requested"
        "deliverable" -> "Send requested item"
        "meetup" -> "Scheduled follow-up / meetup"
        "action" -> "Action reminder"
        else -> "Follow-up"
    }

    private fun urgencyToWire(level: MessageUrgencyLevel): String = when (level) {
        MessageUrgencyLevel.EMERGENCY -> "emergency"
        MessageUrgencyLevel.HIGH -> "urgent"
        MessageUrgencyLevel.LOW -> "low"
        MessageUrgencyLevel.NORMAL -> "normal"
    }
}
