package com.jarvis.assistant.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Restores all active OS reminder alarms after device reboot, user unlock, app update,
 * manual clock change, or timezone travel — and triggers missed-reminder recovery,
 * orphan audio cache cleanup, WorkManager voice prefetch, and daily SQLite maintenance.
 *
 * Wave D: Debounces minor NTP clock drift adjustments (< 5s) on `ACTION_TIME_CHANGED`
 * so silent network time syncs do not repeatedly churn AlarmManager.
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

        val nowMs = System.currentTimeMillis()
        if (action == Intent.ACTION_TIME_CHANGED && shouldDebounceNtpDrift(nowMs)) {
            Log.d(TAG, "Debounced minor NTP drift (< ${NTP_DRIFT_DEBOUNCE_MS}ms)")
            return
        }

        val pendingResult = goAsync()
        val recalcTz = action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED

        scope.launch {
            try {
                lastRecoveryAtMs.set(nowMs)
                val count = ReminderAlarmScheduler.rescheduleAllActiveReminders(
                    context = appCtx,
                    nowMs = nowMs,
                    recalculateTimeZone = recalcTz
                )
                if (action == Intent.ACTION_BOOT_COMPLETED ||
                    action == Intent.ACTION_USER_UNLOCKED ||
                    action == Intent.ACTION_MY_PACKAGE_REPLACED
                ) {
                    runCatching {
                        com.jarvis.assistant.data.JarvisSqliteMaintenanceWorker.scheduleDaily(appCtx)
                    }
                }
                Log.i(TAG, "Recovered $count active reminders on $action (recalcTz=$recalcTz)")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Reminder recovery failed on $action: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ReminderBootTimeRx"
        const val NTP_DRIFT_DEBOUNCE_MS: Long = 5_000L
        private val lastRecoveryAtMs = AtomicLong(0L)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun shouldDebounceNtpDrift(
            nowMs: Long,
            previousRecoveryMs: Long = lastRecoveryAtMs.get()
        ): Boolean {
            if (previousRecoveryMs <= 0L) return false
            return kotlin.math.abs(nowMs - previousRecoveryMs) < NTP_DRIFT_DEBOUNCE_MS
        }

        internal fun resetDebounceForTesting() {
            lastRecoveryAtMs.set(0L)
        }
    }
}

