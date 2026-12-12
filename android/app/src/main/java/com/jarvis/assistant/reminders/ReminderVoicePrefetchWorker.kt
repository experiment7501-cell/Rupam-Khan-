package com.jarvis.assistant.reminders

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderSpokenMode
import java.util.concurrent.TimeUnit

/**
 * Network-constrained WorkManager worker that automatically backfills JARVIS Original Voice
 * WAV clips as soon as connectivity returns for reminders created or edited while offline.
 */
class ReminderVoicePrefetchWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val vault = JarvisVaultDatabase.getInstance(applicationContext)
        val singleId = inputData.getString(KEY_REMINDER_ID)?.trim().orEmpty()

        val targets = if (singleId.isNotEmpty()) {
            listOfNotNull(vault.getReminderById(singleId))
        } else {
            vault.queryReminders()
        }.filter { rem ->
            !rem.completed &&
                !rem.isPaused &&
                rem.spokenMode != ReminderSpokenMode.NOTIFICATION_ONLY &&
                rem.title.isNotBlank()
        }

        if (targets.isEmpty()) return Result.success()

        var anyFailed = false
        for (reminder in targets) {
            val existing = ReminderVoiceCacheManager.getValidCachedFile(applicationContext, reminder)
            if (existing != null) continue
            val synthesized = ReminderVoiceCacheManager.synthesizeAndCacheSync(
                context = applicationContext,
                reminder = reminder,
                timeoutMs = ReminderVoiceCacheManager.DEFAULT_PREFETCH_TIMEOUT_MS
            )
            if (synthesized == null) {
                anyFailed = true
            }
        }

        return if (anyFailed && runAttemptCount < 3) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        private const val TAG = "ReminderVoicePrefetch"
        const val KEY_REMINDER_ID = "reminder_id"
        private const val BULK_WORK_NAME = "jarvis_reminder_voice_prefetch_all"

        fun enqueueSingle(context: Context, reminderId: String) {
            if (reminderId.isBlank()) return
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<ReminderVoicePrefetchWorker>()
                    .setConstraints(constraints)
                    .setInputData(Data.Builder().putString(KEY_REMINDER_ID, reminderId).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    "jarvis_reminder_voice_${reminderId.take(36)}",
                    ExistingWorkPolicy.REPLACE,
                    req
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to enqueue single reminder voice prefetch: ${err.message}")
            }
        }

        fun enqueueAllMissing(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<ReminderVoicePrefetchWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    BULK_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    req
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to enqueue bulk reminder voice prefetch: ${err.message}")
            }
        }
    }
}
