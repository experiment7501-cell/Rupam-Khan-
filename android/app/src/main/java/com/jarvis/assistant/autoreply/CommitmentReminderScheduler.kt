package com.jarvis.assistant.autoreply

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class CommitmentScheduleOutcome {
    EXACT_SCHEDULED,
    INEXACT_FALLBACK_WITH_WORKER,
    SKIPPED_UNTIMED,
    SKIPPED_DISABLED,
    SKIPPED_INACTIVE,
    FAILED
}

data class CommitmentRescheduleReport(
    val rescheduledUpcomingCount: Int = 0,
    val markedOverdueSilentlyCount: Int = 0,
    val triggeredCatchUpCount: Int = 0
)

/**
 * Resilient API 35-37 AlarmManager + WorkManager scheduler for extracted messaging commitments.
 * Strictly isolated from the user-created Reminders module (`com.jarvis.assistant.reminders.*`).
 *
 * Guarantees:
 * - Zero fake alarms for `UNTIMED` commitments.
 * - Deterministic `requestCode` per `followUpId` with dedicated namespace salt.
 * - `SecurityException`-proof fallback to `setAndAllowWhileIdle()` + `CommitmentReminderWorker`.
 * - Anti-spam catch-up: `>2h` overdue items silently become `OVERDUE` for Phase 4; `<=30m` due items
 *   route through single-item or consolidated summary catch-up.
 */
object CommitmentReminderScheduler {

    private const val TAG = "CommitReminderSched"

    const val ACTION_FIRE_COMMITMENT = "com.jarvis.assistant.autoreply.ACTION_FIRE_COMMITMENT"
    const val ACTION_MARK_RESOLVED = "com.jarvis.assistant.autoreply.ACTION_MARK_COMMITMENT_RESOLVED"
    const val ACTION_SNOOZE_10M = "com.jarvis.assistant.autoreply.ACTION_SNOOZE_COMMITMENT_10M"
    const val ACTION_SNOOZE_30M = "com.jarvis.assistant.autoreply.ACTION_SNOOZE_COMMITMENT_30M"

    const val EXTRA_FOLLOW_UP_ID = "extra_commitment_follow_up_id"
    const val EXTRA_IS_TEST_REMINDER = "extra_commitment_is_test"
    const val EXTRA_CATCH_UP_IDS = "extra_commitment_catch_up_ids"

    const val SNOOZE_10M_MS = 10L * 60_000L
    const val SNOOZE_30M_MS = 30L * 60_000L
    const val DEFERRED_RETRY_MS = 5L * 60_000L
    const val RECENT_CATCH_UP_WINDOW_MS = 30L * 60_000L
    const val STALE_OVERDUE_THRESHOLD_MS = 2L * 3600_000L
    private const val MIN_ALARM_DELAY_MS = 2_000L

    /** Deterministic test hooks (always reset in @After). */
    @Volatile
    internal var exactAlarmAllowedOverrideForTesting: Boolean? = null

    @Volatile
    internal var forceSecurityExceptionForTesting: Boolean = false

    @Volatile
    internal var skipWorkManagerForTesting: Boolean = false

    @Volatile
    internal var skipPlaybackLaunchForTesting: Boolean = false

    fun clearForTesting() {
        exactAlarmAllowedOverrideForTesting = null
        forceSecurityExceptionForTesting = false
        skipWorkManagerForTesting = false
        skipPlaybackLaunchForTesting = false
    }

    fun stableRequestCode(followUpId: String, suffix: String = "alarm"): Int {
        val raw = "jarvis_comm_followup:${followUpId.trim()}:$suffix"
        val positiveHash = raw.hashCode() and 0x0FFFFFFF
        // Offset into dedicated high band (0x20000000..0x2FFFFFFF) to never collide with Reminders or Notifications
        return 0x20000000 or positiveHash
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        exactAlarmAllowedOverrideForTesting?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    fun buildExactAlarmSettingsIntent(context: Context): Intent {
        val appCtx = context.applicationContext
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${appCtx.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${appCtx.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleFollowUp(
        context: Context,
        followUp: PendingFollowUp,
        config: UserPersonalizationConfig = UserConfigRepository.getInstance(context).currentConfig,
        nowMs: Long = System.currentTimeMillis(),
        isRetry: Boolean = false,
        isTestReminder: Boolean = false,
        bypassEnabledCheck: Boolean = false
    ): CommitmentScheduleOutcome {
        if (!followUp.isActive) {
            return CommitmentScheduleOutcome.SKIPPED_INACTIVE
        }
        val triggerAt = followUp.triggerAtMillis
        if (followUp.timingType != CommitmentTimingType.TIMED || triggerAt == null || triggerAt <= 0L) {
            // Strict rule: UNTIMED commitments NEVER schedule fake alarms
            return CommitmentScheduleOutcome.SKIPPED_UNTIMED
        }
        if (!bypassEnabledCheck && !isTestReminder && !config.proactiveVoiceRemindersEnabled) {
            return CommitmentScheduleOutcome.SKIPPED_DISABLED
        }

        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return CommitmentScheduleOutcome.FAILED

        val leadMs = if (isRetry || isTestReminder || followUp.reminderStatus == CommitmentReminderStatus.SNOOZED) {
            0L
        } else {
            config.proactiveReminderLeadMinutes.coerceIn(0, 5) * 60_000L
        }
        val fireAtMs = (triggerAt - leadMs).coerceAtLeast(nowMs + MIN_ALARM_DELAY_MS)
        val pendingIntent = buildAlarmPendingIntent(
            context = appCtx,
            followUpId = followUp.id,
            isTestReminder = isTestReminder,
            createIfMissing = true
        ) ?: return CommitmentScheduleOutcome.FAILED

        val exactAllowed = canScheduleExactAlarms(appCtx)
        if (exactAllowed) {
            try {
                if (forceSecurityExceptionForTesting) {
                    throw SecurityException("Simulated revoked SCHEDULE_EXACT_ALARM permission")
                }
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAtMs, pendingIntent)
                if (!skipWorkManagerForTesting) {
                    CommitmentReminderWorker.cancelForFollowUp(appCtx, followUp.id)
                }
                return CommitmentScheduleOutcome.EXACT_SCHEDULED
            } catch (sec: SecurityException) {
                Log.w(TAG, "Exact alarm rejected by OS (${sec.message}); falling back to inexact + WorkManager")
            } catch (ex: Exception) {
                Log.w(TAG, "Exact alarm scheduling error (${ex.message}); falling back to inexact + WorkManager")
            }
        }

        return try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAtMs, pendingIntent)
            if (!skipWorkManagerForTesting) {
                CommitmentReminderWorker.enqueueOneTime(
                    context = appCtx,
                    followUpId = followUp.id,
                    delayMs = (fireAtMs - nowMs).coerceAtLeast(0L),
                    isTestReminder = isTestReminder
                )
            }
            CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER
        } catch (ex: Exception) {
            Log.e(TAG, "Failed to schedule fallback commitment alarm: ${ex.message}")
            if (!skipWorkManagerForTesting) {
                CommitmentReminderWorker.enqueueOneTime(
                    context = appCtx,
                    followUpId = followUp.id,
                    delayMs = (fireAtMs - nowMs).coerceAtLeast(0L),
                    isTestReminder = isTestReminder
                )
                CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER
            } else {
                CommitmentScheduleOutcome.FAILED
            }
        }
    }

    fun cancelFollowUp(context: Context, followUpId: String) {
        val cleanId = followUpId.trim()
        if (cleanId.isEmpty()) return
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val existingPi = buildAlarmPendingIntent(
            context = appCtx,
            followUpId = cleanId,
            isTestReminder = false,
            createIfMissing = false
        )
        if (am != null && existingPi != null) {
            runCatching { am.cancel(existingPi) }
            runCatching { existingPi.cancel() }
        }
        if (!skipWorkManagerForTesting) {
            CommitmentReminderWorker.cancelForFollowUp(appCtx, cleanId)
        }
        CommitmentReminderNotificationHelper.cancelForFollowUp(appCtx, cleanId)
    }

    fun scheduleDeferredRetry(
        context: Context,
        followUpId: String,
        delayMs: Long = DEFERRED_RETRY_MS,
        nowMs: Long = System.currentTimeMillis()
    ): CommitmentScheduleOutcome {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val existing = db.getPendingFollowUpById(followUpId) ?: return CommitmentScheduleOutcome.SKIPPED_INACTIVE
        if (!existing.isActive) return CommitmentScheduleOutcome.SKIPPED_INACTIVE
        val nextTrigger = nowMs + delayMs.coerceAtLeast(30_000L)
        db.updateCommitmentStatus(
            id = existing.id,
            status = CommitmentReminderStatus.DEFERRED,
            nextTriggerAtMillis = nextTrigger
        )
        val deferred = existing.copy(
            timingType = CommitmentTimingType.TIMED,
            triggerAtMillis = nextTrigger,
            reminderStatus = CommitmentReminderStatus.DEFERRED
        )
        return scheduleFollowUp(
            context = appCtx,
            followUp = deferred,
            nowMs = nowMs,
            isRetry = true
        )
    }

    /**
     * Persists a real 5-second test commitment and schedules it through the exact AlarmManager
     * pipeline so the user can verify background/screen-off spoken delivery immediately.
     */
    fun schedule5SecondTestReminder(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<PendingFollowUp, CommitmentScheduleOutcome> {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val triggerAt = nowMs + 5_000L
        val testId = "test_voice_${UUID.randomUUID().toString().take(8)}"
        val testCommitment = ExtractedCommitment(
            summary = "Test proactive voice reminder — call back Rahul about the project update",
            dueHint = "In 5s (Test)",
            urgency = "normal",
            timingType = CommitmentTimingType.TIMED,
            triggerAtMillis = triggerAt,
            intentFingerprint = "test_voice_probe:$testId",
            sourceOrigin = "test_probe",
            mutationAction = CommitmentMutationAction.CREATE_OR_MERGE,
            categoryKey = "call"
        )
        val persisted = db.upsertPendingFollowUp(
            senderName = "Rahul",
            appPackage = appCtx.packageName,
            appLabel = "JARVIS Test",
            commitment = testCommitment,
            createdAtMs = nowMs,
            id = testId,
            sourceMessageId = ""
        )
        val outcome = scheduleFollowUp(
            context = appCtx,
            followUp = persisted,
            nowMs = nowMs,
            isRetry = false,
            isTestReminder = true,
            bypassEnabledCheck = true
        )
        return persisted to outcome
    }

    /**
     * Reconciles all active TIMED commitments after boot, package update, time/timezone change,
     * or app resume.
     * - Stale (`>2h` past due): silently transitioned to `OVERDUE` (zero audio spam).
     * - Recent due (`<=30m` past due): dispatched through anti-spam catch-up (`1` single or `2+` summary).
     * - Upcoming (`>= nowMs`): AlarmManager schedules restored cleanly.
     * - `UNTIMED`: untouched (zero fake alarms).
     */
    fun rescheduleAllActiveCommitments(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): CommitmentRescheduleReport {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val config = UserConfigRepository.getInstance(appCtx).currentConfig

        // 1. Mark stale (>2h) commitments silently OVERDUE for Phase 4 handoff
        val stale = db.getStaleUnspokenCommitments(nowMs = nowMs, staleThresholdMs = STALE_OVERDUE_THRESHOLD_MS)
        var markedOverdueCount = 0
        for (item in stale) {
            if (db.updateCommitmentStatus(item.id, CommitmentReminderStatus.OVERDUE) > 0) {
                markedOverdueCount++
            }
            cancelFollowUp(appCtx, item.id)
        }

        // 2. Catch up recent due (<=30m) commitments if voice reminders are enabled
        val recentDue = db.getActiveDueCommitmentsWithinWindow(nowMs = nowMs, windowMs = RECENT_CATCH_UP_WINDOW_MS)
        var catchUpCount = 0
        if (recentDue.isNotEmpty() && config.proactiveVoiceRemindersEnabled) {
            catchUpCount = recentDue.size
            if (!skipPlaybackLaunchForTesting) {
                CommitmentReminderPlaybackService.startCatchUp(appCtx, recentDue.map { it.id })
            }
        }

        // 3. Re-register AlarmManager for all upcoming active TIMED commitments
        val upcoming = db.getUpcomingTimedCommitments(nowMs = nowMs, limit = 50)
        var scheduledCount = 0
        for (item in upcoming) {
            val outcome = scheduleFollowUp(
                context = appCtx,
                followUp = item,
                config = config,
                nowMs = nowMs
            )
            if (outcome == CommitmentScheduleOutcome.EXACT_SCHEDULED ||
                outcome == CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER
            ) {
                scheduledCount++
            }
        }

        return CommitmentRescheduleReport(
            rescheduledUpcomingCount = scheduledCount,
            markedOverdueSilentlyCount = markedOverdueCount,
            triggeredCatchUpCount = catchUpCount
        )
    }

    fun formatCompactTriggerTime(triggerAtMillis: Long, nowMs: Long = System.currentTimeMillis()): String {
        val diffMs = triggerAtMillis - nowMs
        if (diffMs < -60_000L) return "Overdue"
        val pattern = if (diffMs in 0L..(20L * 3600_000L)) "h:mm a" else "MMM d, h:mm a"
        return runCatching {
            SimpleDateFormat(pattern, Locale.getDefault()).format(Date(triggerAtMillis))
        }.getOrDefault("Scheduled")
    }

    internal fun buildAlarmPendingIntent(
        context: Context,
        followUpId: String,
        isTestReminder: Boolean,
        createIfMissing: Boolean
    ): PendingIntent? {
        val intent = Intent(context.applicationContext, CommitmentReminderReceiver::class.java).apply {
            action = ACTION_FIRE_COMMITMENT
            putExtra(EXTRA_FOLLOW_UP_ID, followUpId)
            putExtra(EXTRA_IS_TEST_REMINDER, isTestReminder)
        }
        val flags = if (createIfMissing) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            stableRequestCode(followUpId, "alarm"),
            intent,
            flags
        )
    }
}
