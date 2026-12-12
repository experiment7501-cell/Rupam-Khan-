package com.jarvis.assistant.reminders

import com.jarvis.assistant.data.ReminderEndConditionType
import com.jarvis.assistant.data.ReminderIntervalUnit
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderRepeatMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min

/**
 * Pure, deterministic wall-clock scheduling, recurrence calculation, timezone adjustment,
 * and overdue recovery engine for JARVIS Reminders.
 *
 * Weekday bitmask uses ISO-8601 DayOfWeek indices (`day.value - 1`):
 * - Monday    = 1 shl 0 (1)
 * - Tuesday   = 1 shl 1 (2)
 * - Wednesday = 1 shl 2 (4)
 * - Thursday  = 1 shl 3 (8)
 * - Friday    = 1 shl 4 (16)
 * - Saturday  = 1 shl 5 (32)
 * - Sunday    = 1 shl 6 (64)
 */
object ReminderRecurrenceEngine {

    const val WEEKDAYS_MASK: Int = (1 shl 0) or (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4)
    const val WEEKENDS_MASK: Int = (1 shl 5) or (1 shl 6)
    const val ALL_DAYS_MASK: Int = WEEKDAYS_MASK or WEEKENDS_MASK

    const val DEFAULT_MISSED_GRACE_MS: Long = 15L * 60_000L

    private val ISO_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME_24_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val TIME_12_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val PREVIEW_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

    /**
     * Ordered display days for the `S M T W T F S` custom-weekday chip bar.
     */
    val UI_DISPLAY_DAYS: List<DayOfWeek> = listOf(
        DayOfWeek.SUNDAY,
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY,
        DayOfWeek.SATURDAY
    )

    data class NextOccurrenceResult(
        val triggerEpochMs: Long,
        val localDateIso: String,
        val localTime24: String,
        val zoneId: String
    )

    sealed class OverdueRecoveryDecision {
        data class StillFuture(val triggerEpochMs: Long) : OverdueRecoveryDecision()
        data class FireImmediately(val triggerEpochMs: Long) : OverdueRecoveryDecision()
        data object MarkMissedOneTime : OverdueRecoveryDecision()
        data class AdvanceMissedRepeating(
            val nextOccurrence: NextOccurrenceResult,
            val missedEpochMs: Long
        ) : OverdueRecoveryDecision()
        data object CompleteExpiredSeries : OverdueRecoveryDecision()
    }

    fun dayOfWeekToBit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun isDaySelected(mask: Int, day: DayOfWeek): Boolean = (mask and dayOfWeekToBit(day)) != 0

    fun toggleDayInMask(mask: Int, day: DayOfWeek): Int = mask xor dayOfWeekToBit(day)

    fun dayOfWeeksToMask(days: Collection<DayOfWeek>): Int {
        var mask = 0
        for (d in days) {
            mask = mask or dayOfWeekToBit(d)
        }
        return mask
    }

    fun maskToDayOfWeeks(mask: Int): List<DayOfWeek> {
        return DayOfWeek.entries.filter { isDaySelected(mask, it) }
    }

    fun shortSingleLetter(day: DayOfWeek): String = when (day) {
        DayOfWeek.SUNDAY -> "S"
        DayOfWeek.MONDAY -> "M"
        DayOfWeek.TUESDAY -> "T"
        DayOfWeek.WEDNESDAY -> "W"
        DayOfWeek.THURSDAY -> "T"
        DayOfWeek.FRIDAY -> "F"
        DayOfWeek.SATURDAY -> "S"
    }

    fun shortThreeLetter(day: DayOfWeek): String = when (day) {
        DayOfWeek.SUNDAY -> "Sun"
        DayOfWeek.MONDAY -> "Mon"
        DayOfWeek.TUESDAY -> "Tue"
        DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"
        DayOfWeek.FRIDAY -> "Fri"
        DayOfWeek.SATURDAY -> "Sat"
    }

    fun parseLocalDateOrNull(iso: String?): LocalDate? {
        val clean = iso?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return runCatching { LocalDate.parse(clean, ISO_DATE_FMT) }.getOrNull()
    }

    fun parseLocalTimeOrNull(hhmm: String?): LocalTime? {
        val clean = hhmm?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return runCatching { LocalTime.parse(clean, TIME_24_FMT) }
            .recoverCatching { LocalTime.parse(clean) }
            .getOrNull()
    }

    fun resolveZoneId(rawZoneId: String?): ZoneId {
        val clean = rawZoneId?.trim().orEmpty()
        if (clean.isEmpty()) return ZoneId.systemDefault()
        return runCatching { ZoneId.of(clean) }.getOrElse { ZoneId.systemDefault() }
    }

    fun formatLocalDateIso(date: LocalDate): String = date.format(ISO_DATE_FMT)

    fun formatLocalTime24(time: LocalTime): String = time.format(TIME_24_FMT)

    fun formatTimeDisplay(time: LocalTime, is24Hour: Boolean): String =
        time.format(if (is24Hour) TIME_24_FMT else TIME_12_FMT)

    fun isPastOnSelectedDate(
        localDate: LocalDate,
        localTime: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val candidateMs = ZonedDateTime.of(localDate, localTime, zoneId).toInstant().toEpochMilli()
        return candidateMs <= nowMs
    }

    /**
     * Resolves the first trigger instant for a reminder being created or edited.
     * For [ReminderRepeatMode.WEEKLY_CUSTOM] with an active weekday mask, snaps forward to the
     * nearest matching weekday on or after [localDate] whose timestamp is in the future when needed.
     */
    fun computeInitialOccurrence(
        localDate: LocalDate,
        localTime: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault(),
        repeatMode: ReminderRepeatMode = ReminderRepeatMode.ONE_TIME,
        weekdayMask: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): NextOccurrenceResult {
        var resolvedDate = localDate
        if (repeatMode == ReminderRepeatMode.WEEKLY_CUSTOM && weekdayMask != 0) {
            for (offset in 0L..7L) {
                val candidateDate = localDate.plusDays(offset)
                if (isDaySelected(weekdayMask, candidateDate.dayOfWeek)) {
                    val candidateMs = ZonedDateTime.of(candidateDate, localTime, zoneId)
                        .toInstant().toEpochMilli()
                    if (candidateMs > nowMs || offset == 7L) {
                        resolvedDate = candidateDate
                        break
                    }
                }
            }
        }
        val zdt = ZonedDateTime.of(resolvedDate, localTime, zoneId)
        return NextOccurrenceResult(
            triggerEpochMs = zdt.toInstant().toEpochMilli(),
            localDateIso = formatLocalDateIso(resolvedDate),
            localTime24 = formatLocalTime24(localTime),
            zoneId = zoneId.id
        )
    }

    /**
     * Computes a monthly date offset by [monthsToAdd] from [anchorDate], clamping the day-of-month
     * cleanly to the target month's length (e.g., Jan 31 + 1m -> Feb 28 in 2026 or Feb 29 in 2028).
     */
    fun addMonthsClamped(anchorDate: LocalDate, monthsToAdd: Long): LocalDate {
        val targetYm = YearMonth.from(anchorDate).plusMonths(monthsToAdd)
        val clampedDay = min(anchorDate.dayOfMonth, targetYm.lengthOfMonth())
        return targetYm.atDay(clampedDay)
    }

    /**
     * Computes the next future occurrence strictly after [afterEpochMs] for a repeating reminder.
     * Returns `null` if the reminder is one-time or has reached its configured end condition.
     *
     * @param occurrencesAfterCurrentFire Count of occurrences that will have fired including this one.
     * @param monthlyAnchorDay Optional original day-of-month (1..31) to preserve across short months.
     */
    fun computeNextOccurrenceAfter(
        item: ReminderItem,
        afterEpochMs: Long,
        zoneId: ZoneId = resolveZoneId(item.zoneId),
        occurrencesAfterCurrentFire: Int = item.occurrencesFired + 1,
        monthlyAnchorDay: Int? = null
    ): NextOccurrenceResult? {
        if (item.repeatMode == ReminderRepeatMode.ONE_TIME) return null

        if (item.endConditionType == ReminderEndConditionType.AFTER_OCCURRENCES &&
            item.maxOccurrences > 0 &&
            occurrencesAfterCurrentFire >= item.maxOccurrences
        ) {
            return null
        }

        val endDateLimit = if (item.endConditionType == ReminderEndConditionType.UNTIL_DATE) {
            parseLocalDateOrNull(item.endDateIso)
        } else {
            null
        }

        val baseZdt = resolveBaseZonedDateTime(item, zoneId, afterEpochMs)
        val baseTime = baseZdt.toLocalTime()
        val afterZdt = Instant.ofEpochMilli(afterEpochMs).atZone(zoneId)

        val candidateZdt: ZonedDateTime = when (item.repeatMode) {
            ReminderRepeatMode.ONE_TIME -> return null

            ReminderRepeatMode.DAILY -> {
                var nextDate = if (baseZdt.toInstant().toEpochMilli() <= afterEpochMs) {
                    maxOf(baseZdt.toLocalDate(), afterZdt.toLocalDate())
                } else {
                    baseZdt.toLocalDate()
                }
                var zdt = ZonedDateTime.of(nextDate, baseTime, zoneId)
                while (zdt.toInstant().toEpochMilli() <= afterEpochMs) {
                    nextDate = nextDate.plusDays(1)
                    zdt = ZonedDateTime.of(nextDate, baseTime, zoneId)
                }
                zdt
            }

            ReminderRepeatMode.WEEKLY_CUSTOM -> {
                val effectiveMask = if (item.weekdayMask != 0) {
                    item.weekdayMask
                } else {
                    dayOfWeekToBit(baseZdt.dayOfWeek)
                }
                var startDate = maxOf(baseZdt.toLocalDate(), afterZdt.toLocalDate())
                var found: ZonedDateTime? = null
                for (offset in 0L..14L) {
                    val d = startDate.plusDays(offset)
                    if (isDaySelected(effectiveMask, d.dayOfWeek)) {
                        val z = ZonedDateTime.of(d, baseTime, zoneId)
                        if (z.toInstant().toEpochMilli() > afterEpochMs) {
                            found = z
                            break
                        }
                    }
                }
                found ?: return null
            }

            ReminderRepeatMode.MONTHLY -> {
                val anchorDate = baseZdt.toLocalDate()
                val desiredDay = (monthlyAnchorDay ?: anchorDate.dayOfMonth).coerceIn(1, 31)
                var monthsStep = 1L
                var zdt: ZonedDateTime
                while (true) {
                    val targetYm = YearMonth.from(anchorDate).plusMonths(monthsStep)
                    val clampedDay = min(desiredDay, targetYm.lengthOfMonth())
                    val nextDate = targetYm.atDay(clampedDay)
                    zdt = ZonedDateTime.of(nextDate, baseTime, zoneId)
                    if (zdt.toInstant().toEpochMilli() > afterEpochMs) break
                    monthsStep++
                    if (monthsStep > 240L) return null
                }
                zdt
            }

            ReminderRepeatMode.CUSTOM_INTERVAL -> {
                val step = item.customIntervalValue.coerceAtLeast(1).toLong()
                var zdt = baseZdt
                var guard = 0
                while (zdt.toInstant().toEpochMilli() <= afterEpochMs && guard < 10_000) {
                    zdt = when (item.customIntervalUnit) {
                        ReminderIntervalUnit.HOURS -> zdt.plusHours(step)
                        ReminderIntervalUnit.DAYS -> zdt.plusDays(step)
                        ReminderIntervalUnit.WEEKS -> zdt.plusWeeks(step)
                    }
                    guard++
                }
                if (zdt.toInstant().toEpochMilli() <= afterEpochMs) return null
                zdt
            }
        }

        if (endDateLimit != null && candidateZdt.toLocalDate().isAfter(endDateLimit)) {
            return null
        }

        return NextOccurrenceResult(
            triggerEpochMs = candidateZdt.toInstant().toEpochMilli(),
            localDateIso = formatLocalDateIso(candidateZdt.toLocalDate()),
            localTime24 = formatLocalTime24(candidateZdt.toLocalTime()),
            zoneId = zoneId.id
        )
    }

    /**
     * Recalculates a reminder's trigger epoch when the device timezone changes so that
     * wall-clock time (e.g., "08:00") continues to fire at 8:00 AM local time.
     */
    fun recalculateForTimeZoneChange(
        item: ReminderItem,
        newZoneId: ZoneId = ZoneId.systemDefault()
    ): ReminderItem {
        val date = parseLocalDateOrNull(item.localDate)
        val time = parseLocalTimeOrNull(item.localTime)
        if (date == null || time == null) {
            return item.copy(zoneId = newZoneId.id)
        }
        val recalculatedMs = ZonedDateTime.of(date, time, newZoneId).toInstant().toEpochMilli()
        return item.copy(
            dueAtMs = recalculatedMs,
            zoneId = newZoneId.id
        )
    }

    /**
     * Classifies an active reminder during reboot / package-replace / time-change recovery.
     * - Future -> keep/schedule as-is.
     * - Overdue within [graceWindowMs] (default 15m) -> fire immediately.
     * - Overdue > 15m & one-time -> mark Missed.
     * - Overdue > 15m & repeating -> mark missed AND advance to the next future occurrence (> nowMs)
     *   so the recurrence schedule never dies.
     */
    fun classifyOverdueOnRecovery(
        item: ReminderItem,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = resolveZoneId(item.zoneId),
        graceWindowMs: Long = DEFAULT_MISSED_GRACE_MS
    ): OverdueRecoveryDecision {
        val due = item.dueAtMs ?: return OverdueRecoveryDecision.MarkMissedOneTime
        if (due > nowMs) {
            return OverdueRecoveryDecision.StillFuture(due)
        }
        val lateness = nowMs - due
        if (lateness <= graceWindowMs) {
            return OverdueRecoveryDecision.FireImmediately(due)
        }
        if (!item.isRepeating) {
            return OverdueRecoveryDecision.MarkMissedOneTime
        }
        val next = computeNextOccurrenceAfter(
            item = item,
            afterEpochMs = nowMs,
            zoneId = zoneId,
            occurrencesAfterCurrentFire = item.occurrencesFired + 1
        )
        return if (next != null) {
            OverdueRecoveryDecision.AdvanceMissedRepeating(
                nextOccurrence = next,
                missedEpochMs = due
            )
        } else {
            OverdueRecoveryDecision.CompleteExpiredSeries
        }
    }

    fun computeLeadAlertEpochMs(item: ReminderItem): Long? {
        val due = item.dueAtMs ?: return null
        if (item.leadAlertMinutes <= 0) return null
        return due - item.leadAlertMinutes * 60_000L
    }

    fun formatNextTriggerPreview(
        localDate: LocalDate,
        localTime: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault(),
        repeatMode: ReminderRepeatMode = ReminderRepeatMode.ONE_TIME,
        weekdayMask: Int = 0,
        is24Hour: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val occ = computeInitialOccurrence(
            localDate = localDate,
            localTime = localTime,
            zoneId = zoneId,
            repeatMode = repeatMode,
            weekdayMask = weekdayMask,
            nowMs = nowMs
        )
        val zdt = Instant.ofEpochMilli(occ.triggerEpochMs).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val datePart = when (zdt.toLocalDate()) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> zdt.toLocalDate().format(PREVIEW_DATE_FMT)
        }
        val timePart = formatTimeDisplay(zdt.toLocalTime(), is24Hour)
        return "Next: $datePart at $timePart"
    }

    fun formatRecurrenceSummary(item: ReminderItem): String {
        return when (item.repeatMode) {
            ReminderRepeatMode.ONE_TIME -> "One-time"
            ReminderRepeatMode.DAILY -> "Daily"
            ReminderRepeatMode.WEEKLY_CUSTOM -> {
                when (item.weekdayMask) {
                    WEEKDAYS_MASK -> "Weekdays (Mon–Fri)"
                    WEEKENDS_MASK -> "Weekends (Sat–Sun)"
                    ALL_DAYS_MASK -> "Every day"
                    0 -> "Weekly"
                    else -> {
                        val days = maskToDayOfWeeks(item.weekdayMask)
                        "Every " + days.joinToString(", ") { shortThreeLetter(it) }
                    }
                }
            }
            ReminderRepeatMode.MONTHLY -> {
                val d = parseLocalDateOrNull(item.localDate)?.dayOfMonth
                if (d != null) "Monthly (Day $d)" else "Monthly"
            }
            ReminderRepeatMode.CUSTOM_INTERVAL -> {
                val n = item.customIntervalValue.coerceAtLeast(1)
                val unit = when (item.customIntervalUnit) {
                    ReminderIntervalUnit.HOURS -> if (n == 1) "hour" else "hours"
                    ReminderIntervalUnit.DAYS -> if (n == 1) "day" else "days"
                    ReminderIntervalUnit.WEEKS -> if (n == 1) "week" else "weeks"
                }
                "Every $n $unit"
            }
        }
    }

    private fun resolveBaseZonedDateTime(
        item: ReminderItem,
        zoneId: ZoneId,
        fallbackEpochMs: Long
    ): ZonedDateTime {
        val parsedDate = parseLocalDateOrNull(item.localDate)
        val parsedTime = parseLocalTimeOrNull(item.localTime)
        if (parsedDate != null && parsedTime != null) {
            return ZonedDateTime.of(parsedDate, parsedTime, zoneId)
        }
        val epoch = item.dueAtMs ?: fallbackEpochMs
        return Instant.ofEpochMilli(epoch).atZone(zoneId)
    }
}
