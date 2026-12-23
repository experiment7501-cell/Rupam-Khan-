package com.jarvis.assistant.autoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/**
 * Boot, Watchdog & Actionable Draft Notification Receiver registered in AndroidManifest.xml.
 * - Ensures JARVIS Message Auto-Reply Engine resumes after device reboot or app update.
 * - Handles one-tap "Approve & Send" and "Dismiss" actions directly from queued draft notifications.
 */
class JarvisWatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        val isBootOrReplace = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        if (!isBootOrReplace) {
            return
        }
        val userUnlocked = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            runCatching {
                val um = appCtx.getSystemService(Context.USER_SERVICE) as? android.os.UserManager
                um?.isUserUnlocked != false
            }.getOrDefault(true)
        } else {
            true
        }
        if (!userUnlocked) {
            return
        }
        ServiceHealthMonitor.schedulePeriodicWatchdog(
            context = appCtx,
            allowImmediateFgsStart = false
        )
    }

    companion object {
        const val ACTION_APPROVE_AUTOREPLY_DRAFT = "com.jarvis.assistant.autoreply.ACTION_APPROVE_DRAFT"
        const val ACTION_DISMISS_AUTOREPLY_DRAFT = "com.jarvis.assistant.autoreply.ACTION_DISMISS_DRAFT"
        const val ACTION_MARK_AUTOREPLY_BRIEFING_SEEN = "com.jarvis.assistant.autoreply.ACTION_MARK_BRIEFING_SEEN"
        const val EXTRA_DRAFT_KEY = "extra_draft_key"
        const val EXTRA_NOTIFICATION_KEY = EXTRA_DRAFT_KEY
        const val EXTRA_CUSTOM_REPLY = "extra_custom_reply"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }
}

/**
 * Non-exported (`android:exported="false"`) internal receiver for actionable Auto-Reply
 * notification buttons so third-party apps can never spoof draft approvals or dismissals.
 */
class JarvisInternalActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val safeIntent = intent ?: return
        val action = safeIntent.action ?: return

        when (action) {
            JarvisWatchdogReceiver.ACTION_APPROVE_AUTOREPLY_DRAFT -> {
                val draftKey = safeIntent.getStringExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_KEY)
                    ?.takeIf { it.isNotBlank() }
                    ?: safeIntent.getStringExtra(JarvisWatchdogReceiver.EXTRA_DRAFT_KEY).orEmpty()
                val customReply = safeIntent.getStringExtra(JarvisWatchdogReceiver.EXTRA_CUSTOM_REPLY)
                val notifId = safeIntent.getIntExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_ID, 0)
                if (draftKey.isNotBlank()) {
                    JarvisNotificationListenerService.approveAndSendDraft(draftKey, customReply, appCtx)
                }
                if (notifId != 0) {
                    runCatching { NotificationManagerCompat.from(appCtx).cancel(notifId) }
                }
            }
            JarvisWatchdogReceiver.ACTION_DISMISS_AUTOREPLY_DRAFT -> {
                val draftKey = safeIntent.getStringExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_KEY)
                    ?.takeIf { it.isNotBlank() }
                    ?: safeIntent.getStringExtra(JarvisWatchdogReceiver.EXTRA_DRAFT_KEY).orEmpty()
                val notifId = safeIntent.getIntExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_ID, 0)
                if (draftKey.isNotBlank()) {
                    JarvisNotificationListenerService.dismissDraft(draftKey, appCtx)
                }
                if (notifId != 0) {
                    runCatching { NotificationManagerCompat.from(appCtx).cancel(notifId) }
                }
            }
            JarvisWatchdogReceiver.ACTION_MARK_AUTOREPLY_BRIEFING_SEEN -> {
                AutoReplyBriefingCoordinator.markSeenFromNotificationOrUi(appCtx)
            }
        }
    }
}
