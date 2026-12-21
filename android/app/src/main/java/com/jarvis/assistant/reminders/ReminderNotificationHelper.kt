package com.jarvis.assistant.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Reminders-only notification channels and notification builders.
 * Zero Alarm or Timer channels/actions exist in this module.
 */
object ReminderNotificationHelper {

    private const val TAG = "ReminderNotifications"

    const val CHANNEL_URGENT = "jarvis_reminders_urgent"
    const val CHANNEL_NORMAL = "jarvis_reminders_normal"
    const val CHANNEL_LEAD = "jarvis_reminders_lead"
    const val CHANNEL_PLAYBACK_FGS = "jarvis_reminders_playback_fgs"
    const val CHANNEL_MISSED = "jarvis_reminders_missed"

    const val PLAYBACK_FGS_NOTIFICATION_ID = 47_201
    private const val MISSED_SUMMARY_NOTIFICATION_ID = 47_202

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val urgentChannel = NotificationChannel(
            CHANNEL_URGENT,
            "Urgent Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "High-priority JARVIS reminders with spoken announcements"
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 260L, 140L, 260L)
            setSound(
                android.provider.Settings.System.DEFAULT_NOTIFICATION_URI,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }

        val normalChannel = NotificationChannel(
            CHANNEL_NORMAL,
            "Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Scheduled JARVIS reminders"
            enableVibration(true)
        }

        val leadChannel = NotificationChannel(
            CHANNEL_LEAD,
            "Upcoming Reminder Heads-Up",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Gentle visual heads-up alerts before a reminder is due"
            enableVibration(false)
            setSound(null, null)
        }

        val playbackChannel = NotificationChannel(
            CHANNEL_PLAYBACK_FGS,
            "JARVIS Spoken Reminder Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active while JARVIS announces a reminder in the background"
            setSound(null, null)
            enableVibration(false)
        }

        val missedChannel = NotificationChannel(
            CHANNEL_MISSED,
            "Missed Reminders",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Summary of reminders missed while powered off or unreachable"
        }

        nm.createNotificationChannels(
            listOf(urgentChannel, normalChannel, leadChannel, playbackChannel, missedChannel)
        )
    }

    fun notificationIdForReminder(reminderId: String, isLeadAlert: Boolean = false): Int {
        val base = ReminderAlarmScheduler.stableRequestCode(reminderId, isLeadAlert, "notif")
        // Keep well outside FGS / summary IDs
        return 50_000 + (base % 100_000)
    }

    @SuppressLint("MissingPermission")
    fun postMainReminderNotification(
        context: Context,
        reminder: ReminderItem,
        subtitleOverride: String? = null,
        includeTapToHearAction: Boolean = false
    ) {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        if (!canPostNotifications(appCtx)) return

        val channelId = if (reminder.priority == ReminderPriority.URGENT) {
            CHANNEL_URGENT
        } else {
            CHANNEL_NORMAL
        }

        val dueText = reminder.dueAtMs?.let { formatTimeShort(it) }.orEmpty()
        val bodyText = buildString {
            if (!subtitleOverride.isNullOrBlank()) {
                append(subtitleOverride.trim())
            } else if (reminder.notes.isNotBlank()) {
                append(reminder.notes.trim())
            } else if (dueText.isNotBlank()) {
                append("Scheduled for $dueText")
            } else {
                append("JARVIS Reminder")
            }
            if (reminder.isRepeating) {
                append(" · ")
                append(ReminderRecurrenceEngine.formatRecurrenceSummary(reminder))
            }
        }

        val titlePrefix = if (reminder.priority == ReminderPriority.URGENT) "Urgent · " else ""
        val builder = NotificationCompat.Builder(appCtx, channelId)
            .setContentTitle("$titlePrefix${reminder.title}")
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setPriority(
                if (reminder.priority == ReminderPriority.URGENT) {
                    NotificationCompat.PRIORITY_MAX
                } else {
                    NotificationCompat.PRIORITY_HIGH
                }
            )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(buildOpenRemindersIntent(appCtx, reminder.id))
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Mark Done",
                buildActionPendingIntent(appCtx, reminder.id, ReminderAlarmScheduler.ACTION_MARK_DONE)
            )
            .addAction(
                android.R.drawable.ic_menu_recent_history,
                "Snooze 10m",
                buildActionPendingIntent(appCtx, reminder.id, ReminderAlarmScheduler.ACTION_SNOOZE_10M)
            )

        if (includeTapToHearAction) {
            builder.addAction(
                android.R.drawable.ic_btn_speak_now,
                "Tap to hear JARVIS",
                buildActionPendingIntent(appCtx, reminder.id, ReminderAlarmScheduler.ACTION_TAP_TO_HEAR)
            )
        }

        try {
            NotificationManagerCompat.from(appCtx).notify(
                notificationIdForReminder(reminder.id, isLeadAlert = false),
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, builder).build()
            )
        } catch (se: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS denied while posting reminder ${reminder.id}: ${se.message}")
        }
    }

    /**
     * Gentle visual-only pre-reminder heads-up notification (5m or 15m before main time).
     * Never invokes spoken JARVIS voice.
     */
    @SuppressLint("MissingPermission")
    fun postLeadAlertNotification(context: Context, reminder: ReminderItem) {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        if (!canPostNotifications(appCtx)) return

        val mins = reminder.leadAlertMinutes.coerceAtLeast(1)
        val dueText = reminder.dueAtMs?.let { " at ${formatTimeShort(it)}" }.orEmpty()
        val body = "Coming up in $mins min$dueText" +
            if (reminder.notes.isNotBlank()) " · ${reminder.notes.trim()}" else ""

        val leadBuilder = NotificationCompat.Builder(appCtx, CHANNEL_LEAD)
            .setContentTitle("Upcoming: ${reminder.title}")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(buildOpenRemindersIntent(appCtx, reminder.id))
        val notification = com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, leadBuilder).build()

        try {
            NotificationManagerCompat.from(appCtx)
                .notify(notificationIdForReminder(reminder.id, isLeadAlert = true), notification)
        } catch (se: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS denied while posting lead alert ${reminder.id}: ${se.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun postMissedSummaryNotification(context: Context, missedTitles: List<String>) {
        if (missedTitles.isEmpty()) return
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        if (!canPostNotifications(appCtx)) return

        val title = if (missedTitles.size == 1) {
            "Missed reminder: ${missedTitles.first()}"
        } else {
            "${missedTitles.size} missed reminders"
        }
        val body = if (missedTitles.size == 1) {
            "Tap to review, reschedule, or mark done."
        } else {
            missedTitles.take(4).joinToString(" · ")
        }

        val missedBuilder = NotificationCompat.Builder(appCtx, CHANNEL_MISSED)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(buildOpenRemindersIntent(appCtx, "missed_summary"))
        val notification = com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, missedBuilder).build()

        try {
            NotificationManagerCompat.from(appCtx).notify(MISSED_SUMMARY_NOTIFICATION_ID, notification)
        } catch (se: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS denied for missed summary: ${se.message}")
        }
    }

    fun buildPlaybackForegroundNotification(context: Context, reminderTitle: String): Notification {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        val cleanTitle = reminderTitle.trim().ifEmpty { "Scheduled reminder" }
        val playbackBuilder = NotificationCompat.Builder(appCtx, CHANNEL_PLAYBACK_FGS)
            .setContentTitle("JARVIS is announcing your reminder")
            .setContentText(cleanTitle)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(buildOpenRemindersIntent(appCtx, "playback"))
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, playbackBuilder).build()
    }

    fun cancelReminderNotification(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        runCatching {
            val nm = NotificationManagerCompat.from(context.applicationContext)
            nm.cancel(notificationIdForReminder(reminderId, isLeadAlert = false))
            nm.cancel(notificationIdForReminder(reminderId, isLeadAlert = true))
        }
    }

    private fun canPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun buildOpenRemindersIntent(context: Context, reminderId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("jarvis_open_sheet", "reminders")
            putExtra(ReminderAlarmScheduler.EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getActivity(
            context,
            ReminderAlarmScheduler.stableRequestCode(reminderId, actionSuffix = "notif_open"),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildActionPendingIntent(
        context: Context,
        reminderId: String,
        action: String
    ): PendingIntent {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            this.action = action
            putExtra(ReminderAlarmScheduler.EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getBroadcast(
            context,
            ReminderAlarmScheduler.stableRequestCode(reminderId, actionSuffix = action),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun formatTimeShort(epochMs: Long): String {
        return SimpleDateFormat("h:mm a", Locale.US).format(Date(epochMs))
    }
}
