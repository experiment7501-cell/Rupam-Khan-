package com.jarvis.assistant.autoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Re-registers active encrypted commitment alarms after device reboot, app update, or clock/timezone changes.
 *
 * Direct-Boot Safety (Android 14-16):
 * Strictly checks `UserManager.isUserUnlocked` before touching credential-encrypted SQLite or DataStore.
 * If the device is still locked during `LOCKED_BOOT_COMPLETED`, defers cleanly until `ACTION_USER_UNLOCKED`.
 */
class CommitmentReminderRescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appCtx = context.applicationContext
        if (!isUserUnlockedSafely(appCtx)) {
            Log.d(TAG, "Device still in Direct-Boot locked state for $action; deferring until USER_UNLOCKED.")
            return
        }

        val pendingResult = goAsync()
        rescheduleScope.launch {
            try {
                val report = CommitmentReminderScheduler.rescheduleAllActiveCommitments(appCtx)
                Log.i(
                    TAG,
                    "Reconciled commitments on $action: upcoming=${report.rescheduledUpcomingCount}, " +
                        "overdueSilently=${report.markedOverdueSilentlyCount}, catchUp=${report.triggeredCatchUpCount}"
                )
            } catch (ex: Exception) {
                Log.w(TAG, "Failed to reconcile commitments on $action: ${ex.message}")
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    companion object {
        private const val TAG = "CommitReschedReceiver"
        private val rescheduleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        )

        fun isUserUnlockedSafely(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
            val um = context.getSystemService(Context.USER_SERVICE) as? UserManager ?: return true
            return runCatching { um.isUserUnlocked }.getOrDefault(true)
        }
    }
}
