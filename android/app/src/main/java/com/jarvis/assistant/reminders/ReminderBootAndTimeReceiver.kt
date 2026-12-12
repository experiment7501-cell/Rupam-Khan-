package com.jarvis.assistant.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores all active OS reminder alarms after device reboot, user unlock, app update,
 * manual clock change, or timezone travel — and triggers missed-reminder recovery,
 * orphan audio cache cleanup, and WorkManager voice prefetch.
 */
class ReminderBootAndTimeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isSupported = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_USER_UNLOCKED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        if (!isSupported) return

        val appCtx = context.applicationContext
        val userManager = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        if (userManager != null && !userManager.isUserUnlocked) {
            // Credential-Encrypted SQLite vault & filesDir are unavailable until first unlock;
            // ACTION_USER_UNLOCKED / ACTION_BOOT_COMPLETED will trigger recovery immediately after unlock.
            Log.d(TAG, "Deferring reminder recovery until user unlocks device ($action)")
            return
        }

        val pendingResult = goAsync()
        val recalcTz = action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED

        scope.launch {
            try {
                val count = ReminderAlarmScheduler.rescheduleAllActiveReminders(
                    context = appCtx,
                    nowMs = System.currentTimeMillis(),
                    recalculateTimeZone = recalcTz
                )
                Log.i(TAG, "Recovered $count active reminders on $action (recalcTz=$recalcTz)")
            } catch (e: Exception) {
                Log.w(TAG, "Reminder recovery failed on $action: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ReminderBootTimeRx"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
