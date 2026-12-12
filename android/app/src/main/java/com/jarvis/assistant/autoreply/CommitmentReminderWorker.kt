package com.jarvis.assistant.autoreply

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * WorkManager safety-net worker enqueued whenever exact alarms are denied or revoked on Android 14-16.
 * Idempotent: if the inexact AlarmManager broadcast already fired and marked the commitment SPOKEN,
 * RESOLVED, or CANCELLED, this worker exits immediately without duplicate playback.
 */
class CommitmentReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val followUpId = inputData.getString(KEY_FOLLOW_UP_ID)?.trim().orEmpty()
        val isTest = inputData.getBoolean(KEY_IS_TEST, false)
        if (followUpId.isEmpty()) return Result.success()

        return try {
            val db = JarvisAutonomousDatabase.getInstance(applicationContext)
            val followUp = db.getPendingFollowUpById(followUpId) ?: return Result.success()
            if (!followUp.isActive) return Result.success()
            if (followUp.reminderStatus == CommitmentReminderStatus.SPOKEN ||
                followUp.reminderStatus == CommitmentReminderStatus.OVERDUE
            ) {
                return Result.success()
            }
            val nowMs = System.currentTimeMillis()
            val triggerAt = followUp.triggerAtMillis ?: return Result.success()
            // Guard against stale (>2h) reminders firing audibly via delayed WorkManager wakeups
            if (nowMs - triggerAt > CommitmentReminderScheduler.STALE_OVERDUE_THRESHOLD_MS) {
                db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.OVERDUE)
                return Result.success()
            }
            CommitmentReminderPlaybackService.startForCommitment(
                context = applicationContext,
                followUpId = followUp.id,
                isTestReminder = isTest
            )
            Result.success()
        } catch (ex: Exception) {
            Log.w(TAG, "CommitmentReminderWorker failed for $followUpId: ${ex.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "CommitReminderWorker"
        private const val KEY_FOLLOW_UP_ID = "follow_up_id"
        private const val KEY_IS_TEST = "is_test"

        private fun uniqueWorkName(followUpId: String): String =
            "jarvis_comm_reminder_${followUpId.trim()}"

        fun enqueueOneTime(
            context: Context,
            followUpId: String,
            delayMs: Long,
            isTestReminder: Boolean = false
        ) {
            val cleanId = followUpId.trim()
            if (cleanId.isEmpty()) return
            runCatching {
                val input = Data.Builder()
                    .putString(KEY_FOLLOW_UP_ID, cleanId)
                    .putBoolean(KEY_IS_TEST, isTestReminder)
                    .build()
                val req = OneTimeWorkRequestBuilder<CommitmentReminderWorker>()
                    .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .setInputData(input)
                    .addTag("jarvis_commitment_reminder")
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    uniqueWorkName(cleanId),
                    ExistingWorkPolicy.REPLACE,
                    req
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to enqueue fallback worker for $cleanId: ${err.message}")
            }
        }

        fun cancelForFollowUp(context: Context, followUpId: String) {
            val cleanId = followUpId.trim()
            if (cleanId.isEmpty()) return
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(uniqueWorkName(cleanId))
            }
        }
    }
}
