package com.jarvis.assistant.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderItem
import java.time.ZoneId
import java.util.zip.CRC32

@Immutable
data class ReminderPermissionHealth(
    val exactAlarmGranted: Boolean = true,
    val notificationsGranted: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    val dndPolicyGranted: Boolean = false
) {
    val needsAttention: Boolean
        get() = !exactAlarmGranted || !notificationsGranted || !batteryUnrestricted
}

/**
 * OS-level exact alarm scheduler and permission health inspector for JARVIS Reminders.
 *
 * Uses `AlarmManager.setAlarmClock()` whenever exact alarms are permitted so Android Doze
 * wakes the device reliably on time, with an explicit `SecurityException` fallback to
 * `setAndAllowWhileIdle()`.
 */
object ReminderAlarmScheduler {

    private const val TAG = "ReminderAlarmScheduler"

    const val ACTION_FIRE_REMINDER = "com.jarvis.assistant.reminders.ACTION_FIRE_REMINDER"
    const val ACTION_FIRE_LEAD_ALERT = "com.jarvis.assistant.reminders.ACTION_FIRE_LEAD_ALERT"
    const val ACTION_MARK_DONE = "com.jarvis.assistant.reminders.ACTION_MARK_DONE"
    const val ACTION_SNOOZE_10M = "com.jarvis.assistant.reminders.ACTION_SNOOZE_10M"
    const val ACTION_TAP_TO_HEAR = "com.jarvis.assistant.reminders.ACTION_TAP_TO_HEAR"

    const val EXTRA_REMINDER_ID = "extra_reminder_id"
    const val EXTRA_TRIGGER_EPOCH_MS = "extra_trigger_epoch_ms"
    const val EXTRA_IS_LEAD_ALERT = "extra_is_lead_alert"

    fun stableRequestCode(reminderId: String, isLeadAlert: Boolean = false, actionSuffix: String = ""): Int {
        val crc = CRC32()
        val key = "jarvis_rem:${reminderId}:${if (isLeadAlert) "lead" else "main"}:$actionSuffix"
        crc.update(key.toByteArray(Charsets.UTF_8))
        return (crc.value and 0x7FFFFFFFL).toInt().coerceAtLeast(1001)
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun inspectPermissionHealth(context: Context): ReminderPermissionHealth {
        val appCtx = context.applicationContext
        val exactOk = canScheduleExactAlarms(appCtx)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOk = runCatching { pm?.isIgnoringBatteryOptimizations(appCtx.packageName) ?: true }
            .getOrDefault(true)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndOk = runCatching { nm?.isNotificationPolicyAccessGranted ?: false }.getOrDefault(false)

        return ReminderPermissionHealth(
            exactAlarmGranted = exactOk,
            notificationsGranted = notifOk,
            batteryUnrestricted = batteryOk,
            dndPolicyGranted = dndOk
        )
    }

    fun buildExactAlarmSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            buildAppDetailsIntent(context)
        }
    }

    fun buildNotificationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildBatteryOptimizationIntent(context: Context): Intent {
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildDndPolicySettingsIntent(): Intent {
        return Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun buildAppDetailsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Schedules (or cancels if completed/paused/no due time) the OS alarm for [reminder]
     * and its optional visual Lead Alert (5m or 15m before main time).
     */
    fun scheduleReminder(
        context: Context,
        reminder: ReminderItem,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val appCtx = context.applicationContext
        cancelReminder(appCtx, reminder.id)

        if (reminder.completed || reminder.isPaused) return false
        val dueAtMs = reminder.dueAtMs ?: return false
        if (dueAtMs <= 0L) return false

        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false

        // Schedule main reminder trigger
        val mainTriggerMs = maxOf(dueAtMs, nowMs + 1_000L)
        val mainFirePi = buildFirePendingIntent(
            context = appCtx,
            reminderId = reminder.id,
            triggerEpochMs = dueAtMs,
            isLeadAlert = false
        ) ?: return false
        scheduleExactOrFallback(alarmManager, appCtx, mainTriggerMs, mainFirePi, reminder.id)

        // Schedule optional gentle visual Lead Alert strictly before main time
        val leadEpochMs = ReminderRecurrenceEngine.computeLeadAlertEpochMs(reminder)
        if (leadEpochMs != null && leadEpochMs > nowMs + 5_000L && leadEpochMs < dueAtMs) {
            val leadPi = buildFirePendingIntent(
                context = appCtx,
                reminderId = reminder.id,
                triggerEpochMs = leadEpochMs,
                isLeadAlert = true
            )
            if (leadPi != null) {
                scheduleExactOrFallback(alarmManager, appCtx, leadEpochMs, leadPi, "${reminder.id}_lead")
            }
        }

        return true
    }

    fun cancelReminder(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return

        listOf(false, true).forEach { isLead ->
            val pi = buildFirePendingIntent(
                context = appCtx,
                reminderId = reminderId,
                triggerEpochMs = 0L,
                isLeadAlert = isLead,
                noCreate = true
            )
            if (pi != null) {
                runCatching { alarmManager.cancel(pi) }
                runCatching { pi.cancel() }
            }
        }
    }

    /**
     * Reconciles all active reminders after device reboot, package update, time change,
     * timezone change, or app startup:
     * - Recomputes wall-clock epochs when timezone changed.
     * - Marks > 15m overdue one-time reminders as Missed.
     * - Marks > 15m overdue repeating reminders as Missed AND immediately advances to next future trigger.
     * - Fires overdue reminders within the 15-minute grace window.
     * - Reschedules all future alarms and prunes orphaned voice cache files.
     */
    fun rescheduleAllActiveReminders(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        recalculateTimeZone: Boolean = false
    ): Int {
        val appCtx = context.applicationContext
        val vault = JarvisVaultDatabase.getInstance(appCtx)
        val systemZone = ZoneId.systemDefault()
        val all = vault.queryReminders()
        val missedTitles = mutableListOf<String>()
        var scheduledCount = 0

        for (raw in all) {
            if (raw.completed || raw.isPaused) {
                cancelReminder(appCtx, raw.id)
                continue
            }
            val item = if (recalculateTimeZone && raw.localDate.isNotBlank() && raw.localTime.isNotBlank()) {
                val adjusted = ReminderRecurrenceEngine.recalculateForTimeZoneChange(raw, systemZone)
                if (adjusted.dueAtMs != raw.dueAtMs || adjusted.zoneId != raw.zoneId) {
                    vault.upsertReminder(adjusted)
                } else {
                    raw
                }
            } else {
                raw
            }

            if (item.dueAtMs == null) continue

            when (val decision = ReminderRecurrenceEngine.classifyOverdueOnRecovery(item, nowMs, systemZone)) {
                is ReminderRecurrenceEngine.OverdueRecoveryDecision.StillFuture -> {
                    if (scheduleReminder(appCtx, item, nowMs)) scheduledCount++
                }
                is ReminderRecurrenceEngine.OverdueRecoveryDecision.FireImmediately -> {
                    // Schedule 2 seconds from now so the receiver triggers cleanly
                    val nearFuture = item.copy(dueAtMs = nowMs + 2_000L)
                    if (scheduleReminder(appCtx, nearFuture, nowMs)) scheduledCount++
                }
                is ReminderRecurrenceEngine.OverdueRecoveryDecision.MarkMissedOneTime -> {
                    if (!item.isMissed) {
                        vault.upsertReminder(item.copy(isMissed = true))
                        missedTitles.add(item.title)
                    }
                    cancelReminder(appCtx, item.id)
                }
                is ReminderRecurrenceEngine.OverdueRecoveryDecision.AdvanceMissedRepeating -> {
                    val advanced = vault.upsertReminder(
                        item.copy(
                            dueAtMs = decision.nextOccurrence.triggerEpochMs,
                            localDate = decision.nextOccurrence.localDateIso,
                            localTime = decision.nextOccurrence.localTime24,
                            zoneId = decision.nextOccurrence.zoneId,
                            isMissed = true
                        )
                    )
                    missedTitles.add(item.title)
                    if (scheduleReminder(appCtx, advanced, nowMs)) scheduledCount++
                }
                is ReminderRecurrenceEngine.OverdueRecoveryDecision.CompleteExpiredSeries -> {
                    vault.upsertReminder(item.copy(completed = true, isMissed = false))
                    cancelReminder(appCtx, item.id)
                }
            }
        }

        if (missedTitles.isNotEmpty()) {
            runCatching {
                ReminderNotificationHelper.postMissedSummaryNotification(appCtx, missedTitles)
            }
        }

        val activeIds = all.filter { !it.completed }.map { it.id }.toSet()
        ReminderVoiceCacheManager.pruneOrphanedCacheFiles(appCtx, activeIds)
        ReminderVoicePrefetchWorker.enqueueAllMissing(appCtx)

        return scheduledCount
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleExactOrFallback(
        alarmManager: AlarmManager,
        context: Context,
        triggerAtMs: Long,
        operation: PendingIntent,
        tagId: String
    ) {
        val showIntent = buildOpenRemindersPendingIntent(context, tagId)
        if (canScheduleExactAlarms(context)) {
            try {
                alarmManager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAtMs, showIntent),
                    operation
                )
                return
            } catch (se: SecurityException) {
                Log.w(TAG, "Exact alarm SecurityException for $tagId; using inexact fallback: ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(se.message)}")
            }
        }
        try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
        } catch (e: Exception) {
            Log.w(TAG, "setAndAllowWhileIdle failed for $tagId: ${e.message}")
        }
    }

    private fun buildFirePendingIntent(
        context: Context,
        reminderId: String,
        triggerEpochMs: Long,
        isLeadAlert: Boolean,
        noCreate: Boolean = false
    ): PendingIntent? {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = if (isLeadAlert) ACTION_FIRE_LEAD_ALERT else ACTION_FIRE_REMINDER
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_TRIGGER_EPOCH_MS, triggerEpochMs)
            putExtra(EXTRA_IS_LEAD_ALERT, isLeadAlert)
        }
        val flags = (if (noCreate) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT) or
            PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(
            context,
            stableRequestCode(reminderId, isLeadAlert),
            intent,
            flags
        )
    }

    private fun buildOpenRemindersPendingIntent(context: Context, reminderId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("jarvis_open_sheet", "reminders")
            putExtra(EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getActivity(
            context,
            stableRequestCode(reminderId, actionSuffix = "open"),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
