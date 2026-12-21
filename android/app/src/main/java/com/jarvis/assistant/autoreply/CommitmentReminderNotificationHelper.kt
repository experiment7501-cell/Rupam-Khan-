package com.jarvis.assistant.autoreply

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity

/**
 * Dedicated notifications for Proactive Commitment Reminders (`jarvis_commitment_reminders`)
 * and the short-lived `mediaPlayback` FGS (`jarvis_commitment_fgs`).
 *
 * Includes interactive actions: `Mark Resolved`, `Snooze 10m`, `Snooze 30m`, and `Open Msgs` deep link.
 * Respects `Hide Reply Text on Lockscreen` via `VISIBILITY_PRIVATE` + redacted public version.
 */
object CommitmentReminderNotificationHelper {

    const val CHANNEL_COMMITMENT_REMINDERS = "jarvis_commitment_reminders"
    const val CHANNEL_COMMITMENT_FGS = "jarvis_commitment_fgs"
    const val FGS_NOTIFICATION_ID = 7420

    const val EXTRA_OPEN_SHEET = "jarvis_open_sheet"
    const val EXTRA_COMM_TAB = "jarvis_comm_tab"
    const val SHEET_AUTONOMOUS_COMM = "autonomous_comm"
    const val TAB_MSGS = "msgs"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return

        val mainChannel = NotificationChannel(
            CHANNEL_COMMITMENT_REMINDERS,
            "JARVIS Follow-Up & Commitment Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Proactive voice & visual reminders for extracted chat commitments."
            enableVibration(true)
            setShowBadge(true)
        }
        nm.createNotificationChannel(mainChannel)

        val fgsChannel = NotificationChannel(
            CHANNEL_COMMITMENT_FGS,
            "JARVIS Proactive Voice Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Short-lived background audio playback for spoken commitment reminders."
            setShowBadge(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(fgsChannel)
    }

    fun notificationIdFor(followUpId: String): Int {
        val hash = ("jarvis_comm_notif:${followUpId.trim()}").hashCode() and 0x00FFFFFF
        return 0x11000000 or hash
    }

    fun buildFgsNotification(context: Context, subtitle: String = "Speaking follow-up reminder..."): Notification {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        val builder = NotificationCompat.Builder(appCtx, CHANNEL_COMMITMENT_FGS)
            .setContentTitle("J.A.R.V.I.S. Follow-Up Reminder")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(buildOpenMsgsPendingIntent(appCtx, "fgs"))
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, builder).build()
    }

    @SuppressLint("MissingPermission")
    fun postCommitmentNotification(
        context: Context,
        followUp: PendingFollowUp,
        statusNote: String = "",
        redactLockscreen: Boolean = false,
        silent: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        if (!hasNotificationPermission(appCtx)) return false

        val cleanSender = CommitmentSpeechArbiter.sanitizeSenderForTts(followUp.senderName, appCtx)
            .takeIf { it != "your contact" } ?: followUp.senderName.trim().ifEmpty { "Contact" }
        val title = "Follow-Up · $cleanSender"
        val body = buildString {
            append(followUp.summary.trim().ifEmpty { "Pending follow-up with $cleanSender" })
            if (statusNote.isNotBlank()) {
                append("\n")
                append(statusNote)
            }
        }

        val publicFallbackBuilder = NotificationCompat.Builder(appCtx, CHANNEL_COMMITMENT_REMINDERS)
            .setContentTitle("J.A.R.V.I.S. Follow-Up Reminder")
            .setContentText("You have a pending follow-up reminder ready.")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        val publicFallback = com.jarvis.assistant.ui.JarvisNotificationBranding
            .apply(appCtx, publicFallbackBuilder)
            .build()

        val openMsgsPi = buildOpenMsgsPendingIntent(appCtx, followUp.id)
        val resolvePi = buildReceiverActionPendingIntent(
            appCtx,
            followUp.id,
            CommitmentReminderScheduler.ACTION_MARK_RESOLVED
        )
        val snooze10Pi = buildReceiverActionPendingIntent(
            appCtx,
            followUp.id,
            CommitmentReminderScheduler.ACTION_SNOOZE_10M
        )
        val snooze30Pi = buildReceiverActionPendingIntent(
            appCtx,
            followUp.id,
            CommitmentReminderScheduler.ACTION_SNOOZE_30M
        )

        val builder = NotificationCompat.Builder(appCtx, CHANNEL_COMMITMENT_REMINDERS)
            .setContentTitle(if (redactLockscreen) "J.A.R.V.I.S. Follow-Up Reminder" else title)
            .setContentText(if (redactLockscreen) "Unlock to view details or tap Open Msgs." else body)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    if (redactLockscreen) "You have a pending follow-up reminder ready. Open Messages to review." else body
                )
            )
            .setAutoCancel(true)
            .setSilent(silent)
            .setPriority(if (silent) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(if (redactLockscreen) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC)
            .setPublicVersion(publicFallback)
            .setContentIntent(openMsgsPi)
            .addAction(android.R.drawable.checkbox_on_background, "Mark Resolved", resolvePi)
            .addAction(android.R.drawable.ic_menu_recent_history, "Snooze 10m", snooze10Pi)
            .addAction(android.R.drawable.ic_menu_recent_history, "Snooze 30m", snooze30Pi)

        return runCatching {
            NotificationManagerCompat.from(appCtx).notify(
                notificationIdFor(followUp.id),
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, builder).build()
            )
            true
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun postConsolidatedCatchUpNotification(
        context: Context,
        items: List<PendingFollowUp>,
        redactLockscreen: Boolean = false,
        silent: Boolean = false
    ): Boolean {
        if (items.isEmpty()) return false
        val appCtx = context.applicationContext
        ensureChannels(appCtx)
        if (!hasNotificationPermission(appCtx)) return false

        val count = items.size
        val summaryLines = if (redactLockscreen) {
            "You have $count pending follow-up reminders waiting in Messages."
        } else {
            items.take(4).joinToString("\n") { item ->
                val who = CommitmentSpeechArbiter.sanitizeSenderForTts(item.senderName, appCtx)
                "• $who: ${item.summary.take(72)}"
            }
        }

        val notifBuilder = NotificationCompat.Builder(appCtx, CHANNEL_COMMITMENT_REMINDERS)
            .setContentTitle("$count Pending Follow-Up Reminders")
            .setContentText(summaryLines)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summaryLines))
            .setAutoCancel(true)
            .setSilent(silent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(if (redactLockscreen) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(buildOpenMsgsPendingIntent(appCtx, "catchup"))
            .addAction(
                android.R.drawable.ic_menu_view,
                "Open Msgs",
                buildOpenMsgsPendingIntent(appCtx, "catchup_btn")
            )
        val notif = com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, notifBuilder).build()

        return runCatching {
            NotificationManagerCompat.from(appCtx).notify(notificationIdFor("consolidated_catchup"), notif)
            true
        }.getOrDefault(false)
    }

    fun cancelForFollowUp(context: Context, followUpId: String) {
        val cleanId = followUpId.trim()
        if (cleanId.isEmpty()) return
        runCatching {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(notificationIdFor(cleanId))
        }
    }

    fun buildOpenMsgsPendingIntent(context: Context, keySuffix: String): PendingIntent {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SHEET, SHEET_AUTONOMOUS_COMM)
            putExtra(EXTRA_COMM_TAB, TAB_MSGS)
        }
        return PendingIntent.getActivity(
            appCtx,
            CommitmentReminderScheduler.stableRequestCode(keySuffix, "open_msgs"),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildReceiverActionPendingIntent(
        context: Context,
        followUpId: String,
        action: String
    ): PendingIntent {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, CommitmentReminderReceiver::class.java).apply {
            this.action = action
            putExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID, followUpId)
        }
        return PendingIntent.getBroadcast(
            appCtx,
            CommitmentReminderScheduler.stableRequestCode(followUpId, action),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }
}
