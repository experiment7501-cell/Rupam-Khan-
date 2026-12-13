package com.jarvis.assistant.hyperawareness

import android.app.usage.UsageStatsManager
import android.content.Context
import java.time.Clock
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Locale

enum class RealLifeHabitSignal(
    val wireValue: String,
    val isImmediateEventTrigger: Boolean,
    val preferredTrigger: CompanionContextTrigger
) {
    GAMING_OR_REELS_MARATHON_EXIT(
        wireValue = "gaming_or_reels_marathon_exit",
        isImmediateEventTrigger = true,
        preferredTrigger = CompanionContextTrigger.EXITED_GAMING_OR_MEDIA
    ),
    LATE_NIGHT_UNLOCK(
        wireValue = "late_night_unlock",
        isImmediateEventTrigger = true,
        preferredTrigger = CompanionContextTrigger.LATE_NIGHT_WINDDOWN
    ),
    LOW_BATTERY_CHARGER_DRAMA(
        wireValue = "low_battery_charger_drama",
        isImmediateEventTrigger = true,
        preferredTrigger = CompanionContextTrigger.LOW_BATTERY_CARE
    ),
    LONG_SCREEN_STRETCH(
        wireValue = "long_screen_stretch",
        isImmediateEventTrigger = false,
        preferredTrigger = CompanionContextTrigger.EXTENDED_SILENCE
    ),
    MORNING_START(
        wireValue = "morning_start",
        isImmediateEventTrigger = false,
        preferredTrigger = CompanionContextTrigger.MORNING_WAKEUP
    ),
    QUIET_CHILL_MOMENT(
        wireValue = "quiet_chill_moment",
        isImmediateEventTrigger = false,
        preferredTrigger = CompanionContextTrigger.EXTENDED_SILENCE
    )
}

data class RealLifeHabitObservation(
    val signal: RealLifeHabitSignal,
    val humanContextPhrase: String,
    val usedUsageStatsPermission: Boolean,
    val fellBackToHeuristics: Boolean,
    val isImmediateEventTrigger: Boolean = signal.isImmediateEventTrigger
)

/**
 * Battery-Safe, Zero-Polling Real-Life Habit Observer & Zero-Tech-Jargon Translator.
 *
 * Guarantees:
 * - ZERO continuous polling: queried strictly on-demand (unlock, app exit, or WorkManager tick).
 * - Defensive `try/catch` around `UsageStatsManager`; seamlessly falls back to screen-on duration
 *   and time-of-day heuristics if Usage Access is not granted or throws `SecurityException`.
 * - Pre-LLM Human Phrase Translator: converts raw observations into everyday human language so
 *   raw package names, exact minute telemetry, or battery % integers NEVER enter the prompt.
 * - Post-LLM Tech-Jargon Regex Guard: rejects/scrubs any robotic telemetry leakage before TTS/UI.
 */
object RealLifeHabitObserver {

    const val MARATHON_THRESHOLD_MINUTES = 40L
    private const val USAGE_LOOKBACK_MS = 2L * 3600_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    @Volatile
    private var lastScreenOnSessionStartMs: Long = 0L

    private fun activeClock(): Clock = clockOverrideForTesting ?: Clock.systemDefaultZone()

    private val GAMING_OR_REELS_PACKAGES = setOf(
        "com.instagram.android",
        "com.instagram.lite",
        "com.google.android.youtube",
        "com.zhiliaoapp.musically",
        "com.pubg.imobile",
        "com.tencent.ig",
        "com.dts.freefireth",
        "com.dts.freefiremax",
        "com.activision.callofduty.shooter",
        "com.supercell.clashofclans",
        "com.supercell.clashroyale",
        "com.miHoYo.GenshinImpact",
        "com.kiloo.subwaysurf",
        "com.netflix.mediaclient"
    )

    private val TECH_JARGON_REGEX = Regex(
        "(?:\\b(?:com\\.[a-z0-9_]+\\.[a-z0-9_.]+|org\\.[a-z0-9_]+\\.[a-z0-9_.]+|UsageStats(?:Manager)?|WorkManager|SQLite|NotificationListener(?:Service)?|AccessibilityService|RemoteInput|AudioTrack|PlaybackParams|Bluetooth\\s+SCO|A2DP|BroadcastReceiver|SharedPreferences|DataStore|API\\s+key|HTTP\\s*\\d{3}|SDK|JSON|stack\\s*trace|null\\s*pointer|exception|foreground\\s+package|package\\s+name|telemetry|system\\s+prompt|token\\s+limit|model\\s+id|gemini[-\\s]?[0-9]|interface\\s+aur\\s+ui|ui\\s+ke\\s+badlav)\\b|\\b\\d{1,3}%\\s*(?:battery|charge|cpu|ram)\\b|\\bbattery\\s*(?:is|at|level|:)?\\s*\\d{1,3}%|\\b\\d+\\s*(?:mins?|minutes?)\\s*(?:of\\s+usage|screen\\s+time|foreground|idle\\s+stretch)\\b)",
        RegexOption.IGNORE_CASE
    )

    fun markScreenUnlockedOrActive(nowMs: Long = activeClock().millis()) {
        if (lastScreenOnSessionStartMs <= 0L) {
            lastScreenOnSessionStartMs = nowMs
        }
    }

    fun markScreenOff() {
        lastScreenOnSessionStartMs = 0L
    }

    /**
     * On-demand observation (unlock / app-exit / WorkManager tick only — zero polling).
     */
    fun observeOnDemand(
        context: Context,
        nowMs: Long = activeClock().millis(),
        batteryPercent: Int = 80,
        isCharging: Boolean = false,
        screenOnDurationMinutesOverride: Long? = null,
        usageStatsMinutesOverride: Long? = null,
        usageStatsPermissionDeniedForTest: Boolean = false
    ): RealLifeHabitObservation {
        val localHour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), activeClock().zone).hour

        // 1. Late-night phone unlock (1 AM - 4 AM) — immediate event trigger
        if (localHour in 1..4) {
            return RealLifeHabitObservation(
                signal = RealLifeHabitSignal.LATE_NIGHT_UNLOCK,
                humanContextPhrase = translateToHumanPhrase(RealLifeHabitSignal.LATE_NIGHT_UNLOCK, isCharging),
                usedUsageStatsPermission = false,
                fellBackToHeuristics = false
            )
        }

        // 2. Low-battery / charger drama — immediate event trigger
        if (batteryPercent in 1..15) {
            return RealLifeHabitObservation(
                signal = RealLifeHabitSignal.LOW_BATTERY_CHARGER_DRAMA,
                humanContextPhrase = translateToHumanPhrase(RealLifeHabitSignal.LOW_BATTERY_CHARGER_DRAMA, isCharging),
                usedUsageStatsPermission = false,
                fellBackToHeuristics = false
            )
        }

        // 3. Guarded on-demand UsageStatsManager query for 40m+ gaming/reels exit
        val (usageOk, heavySessionMinutes) = queryHeavyGamingOrReelsMinutesSafe(
            context = context,
            nowMs = nowMs,
            overrideMinutes = usageStatsMinutesOverride,
            forceDenied = usageStatsPermissionDeniedForTest
        )
        if (usageOk && heavySessionMinutes >= MARATHON_THRESHOLD_MINUTES) {
            return RealLifeHabitObservation(
                signal = RealLifeHabitSignal.GAMING_OR_REELS_MARATHON_EXIT,
                humanContextPhrase = translateToHumanPhrase(RealLifeHabitSignal.GAMING_OR_REELS_MARATHON_EXIT, isCharging),
                usedUsageStatsPermission = true,
                fellBackToHeuristics = false
            )
        }

        // 4. Graceful fallback when UsageStats permission is denied or empty: screen-on duration + time-of-day
        val screenOnMins = screenOnDurationMinutesOverride ?: run {
            val start = lastScreenOnSessionStartMs
            if (start in 1L..nowMs) (nowMs - start) / 60_000L else 0L
        }
        if (screenOnMins >= MARATHON_THRESHOLD_MINUTES) {
            return RealLifeHabitObservation(
                signal = RealLifeHabitSignal.LONG_SCREEN_STRETCH,
                humanContextPhrase = translateToHumanPhrase(RealLifeHabitSignal.LONG_SCREEN_STRETCH, isCharging),
                usedUsageStatsPermission = false,
                fellBackToHeuristics = true
            )
        }

        val fallbackSignal = when (localHour) {
            in 6..10 -> RealLifeHabitSignal.MORNING_START
            else -> RealLifeHabitSignal.QUIET_CHILL_MOMENT
        }
        return RealLifeHabitObservation(
            signal = fallbackSignal,
            humanContextPhrase = translateToHumanPhrase(fallbackSignal, isCharging),
            usedUsageStatsPermission = usageOk,
            fellBackToHeuristics = !usageOk
        )
    }

    /**
     * Pre-LLM Human Phrase Translator: strictly natural everyday descriptions, zero raw stats/packages.
     */
    fun translateToHumanPhrase(
        signal: RealLifeHabitSignal,
        isCharging: Boolean = false
    ): String = when (signal) {
        RealLifeHabitSignal.GAMING_OR_REELS_MARATHON_EXIT ->
            "Just stepped away from a seriously long gaming or reels scroll session."
        RealLifeHabitSignal.LATE_NIGHT_UNLOCK ->
            "Still awake and unlocking the phone way past bedtime in the middle of the night."
        RealLifeHabitSignal.LOW_BATTERY_CHARGER_DRAMA ->
            if (isCharging) {
                "Finally rescued the phone onto the charger right before it fainted."
            } else {
                "Phone is running on fumes and practically begging for a charger."
            }
        RealLifeHabitSignal.LONG_SCREEN_STRETCH ->
            "Has been glued to the phone screen for a long uninterrupted stretch."
        RealLifeHabitSignal.MORNING_START ->
            "Fresh morning vibe — probably half-awake and thinking about chai or coffee."
        RealLifeHabitSignal.QUIET_CHILL_MOMENT ->
            "Been quiet for a bit, just hanging out with the phone nearby."
    }

    fun translateContextTriggerToHumanPhrase(
        trigger: CompanionContextTrigger,
        isCharging: Boolean = false
    ): String = when (trigger) {
        CompanionContextTrigger.EXITED_GAMING_OR_MEDIA ->
            translateToHumanPhrase(RealLifeHabitSignal.GAMING_OR_REELS_MARATHON_EXIT, isCharging)
        CompanionContextTrigger.LATE_NIGHT_WINDDOWN ->
            "Late evening or night wind-down when everyone slows down."
        CompanionContextTrigger.LOW_BATTERY_CARE ->
            translateToHumanPhrase(RealLifeHabitSignal.LOW_BATTERY_CHARGER_DRAMA, isCharging)
        CompanionContextTrigger.MORNING_WAKEUP ->
            translateToHumanPhrase(RealLifeHabitSignal.MORNING_START, isCharging)
        CompanionContextTrigger.RETURNED_FROM_BUSY_OR_DRIVING ->
            "Just got free after being busy or on the road."
        CompanionContextTrigger.STUDY_OR_CODING_STREAK ->
            "Taking a breather after focusing hard on study or work."
        CompanionContextTrigger.UNFINISHED_THREAD ->
            "Good moment to casually check in on an ongoing topic."
        CompanionContextTrigger.EXTENDED_SILENCE,
        CompanionContextTrigger.LIVE_5S_DEVICE_TEST ->
            translateToHumanPhrase(RealLifeHabitSignal.QUIET_CHILL_MOMENT, isCharging)
    }

    /**
     * Post-LLM Tech-Jargon Regex Guard: returns true if output leaks raw telemetry, package IDs,
     * battery numbers, minute logs, or internal Android/AI system terms.
     */
    fun containsTechJargon(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        return TECH_JARGON_REGEX.containsMatchIn(clean)
    }

    /**
     * Scrubs or rejects tech-jargon outputs. Returns `null` if the response is contaminated with
     * unrecoverable telemetry jargon so the caller can regenerate or fall back to a natural line.
     */
    fun sanitizeOrRejectTechJargon(rawText: String): String? {
        val clean = DirectedSpeechGate.stripControlTags(rawText).trim()
        if (clean.isEmpty()) return null
        if (containsTechJargon(clean)) return null
        return clean
    }

    private fun queryHeavyGamingOrReelsMinutesSafe(
        context: Context,
        nowMs: Long,
        overrideMinutes: Long?,
        forceDenied: Boolean
    ): Pair<Boolean, Long> {
        if (forceDenied) return false to 0L
        if (overrideMinutes != null) return true to overrideMinutes.coerceAtLeast(0L)
        return try {
            val usm = context.applicationContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return false to 0L
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                (nowMs - USAGE_LOOKBACK_MS).coerceAtLeast(0L),
                nowMs
            )
            if (stats.isNullOrEmpty()) {
                return false to 0L
            }
            var maxGamingOrReelsMs = 0L
            for (entry in stats) {
                val pkg = entry.packageName?.lowercase(Locale.ROOT).orEmpty()
                if (pkg in GAMING_OR_REELS_PACKAGES) {
                    val fgMs = entry.totalTimeInForeground.coerceAtLeast(0L)
                    if (fgMs > maxGamingOrReelsMs) {
                        maxGamingOrReelsMs = fgMs
                    }
                }
            }
            true to (maxGamingOrReelsMs / 60_000L)
        } catch (_: SecurityException) {
            false to 0L
        } catch (_: Throwable) {
            false to 0L
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        lastScreenOnSessionStartMs = 0L
    }
}
