package com.jarvis.assistant.sos

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * JARVIS V6.5 Pillar 2 — Dead-Man Safety Check-In & Self-Chaining 5-Minute SOS Location Ping Worker.
 *
 * Strictly avoids Android's 15-minute `PeriodicWorkRequest` floor (Lock #2):
 * - Uses `OneTimeWorkRequestBuilder` with an exact `5-minute` initial delay that self-chains
 *   only while `StealthSosEngine.state.value.active == true` (including covert Duress mode).
 * - Immediately cancels on genuine Master PIN / BIOMETRIC_STRONG cancel.
 */
class SafetyCheckInWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val mode = inputData.getString(KEY_WORK_MODE).orEmpty()
        return when (mode) {
            MODE_DEAD_MAN_CHECK_IN -> {
                val checkInId = inputData.getString(KEY_CHECK_IN_ID).orEmpty()
                StealthSosEngine.onDeadManCheckInMissed(
                    context = applicationContext,
                    checkInId = checkInId
                )
                Result.success()
            }
            MODE_FIVE_MINUTE_SOS_PING -> {
                if (!StealthSosEngine.state.value.active) {
                    return Result.success()
                }
                StealthSosEngine.dispatchPeriodicFiveMinutePing(context = applicationContext)
                if (StealthSosEngine.state.value.active) {
                    scheduleNextFiveMinuteSosPing(applicationContext)
                }
                Result.success()
            }
            else -> Result.success()
        }
    }

    companion object {
        const val UNIQUE_CHECK_IN_WORK = "jarvis_v65_dead_man_check_in"
        const val UNIQUE_FIVE_MIN_PING_WORK = "jarvis_v65_sos_five_min_ping"
        const val KEY_WORK_MODE = "work_mode"
        const val KEY_CHECK_IN_ID = "check_in_id"
        const val MODE_DEAD_MAN_CHECK_IN = "DEAD_MAN_CHECK_IN"
        const val MODE_FIVE_MINUTE_SOS_PING = "FIVE_MINUTE_SOS_PING"

        fun scheduleDeadManCheckIn(context: Context, checkIn: SafetyCheckInState) {
            val delayMs = (checkIn.deadlineUtcMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
            val req = OneTimeWorkRequestBuilder<SafetyCheckInWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_WORK_MODE, MODE_DEAD_MAN_CHECK_IN)
                        .putString(KEY_CHECK_IN_ID, checkIn.checkInId)
                        .build()
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_CHECK_IN_WORK, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancelDeadManCheckIn(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_CHECK_IN_WORK)
        }

        fun scheduleNextFiveMinuteSosPing(context: Context) {
            val req = OneTimeWorkRequestBuilder<SafetyCheckInWorker>()
                .setInitialDelay(StealthSosEngine.LIVE_LOCATION_PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_WORK_MODE, MODE_FIVE_MINUTE_SOS_PING)
                        .build()
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_FIVE_MIN_PING_WORK, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancelFiveMinuteSosPings(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_FIVE_MIN_PING_WORK)
        }
    }
}
