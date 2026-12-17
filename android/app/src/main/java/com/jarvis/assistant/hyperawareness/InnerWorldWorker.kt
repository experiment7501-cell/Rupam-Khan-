package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * JARVIS V7 Wave 4 — Battery-Safe Off-Screen InnerWorld `WorkManager` Worker.
 *
 * Strictly enforces:
 * - Constraints: `NetworkType.CONNECTED` + `setRequiresBatteryNotLow(true)`.
 * - Adaptive 4–6 hour cadence with ZERO background mic/camera access.
 * - Guards all scheduling/cancellation with `WorkManager.isInitialized()` so unit tests
 *   and early startup paths never throw `WorkManager is not initialized properly`.
 * - Returns `Result.success()` on quota/429/403/offline/missing-key graceful skips
 *   (NEVER `Result.retry()` infinite battery-draining loops).
 */
class InnerWorldWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            InnerWorldEngine.runCognitiveCycle(applicationContext)
            // Always return Result.success() cleanly even on 429/403/offline skips (Lock 2)
            Result.success()
        } catch (ex: Exception) {
            runCatching { Log.w(TAG, "InnerWorldWorker graceful skip: ${ex.message}") }
            Result.success()
        }
    }

    companion object {
        private const val TAG = "InnerWorldWorker"
        const val UNIQUE_INNER_WORLD_WORK = "jarvis_v7_inner_world_cognitive_worker"

        fun buildConstraints(): Constraints {
            return Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        fun buildPeriodicRequest(nowMs: Long = System.currentTimeMillis()): PeriodicWorkRequest {
            val hours = InnerWorldEngine.computeAdaptiveCadenceHours(nowMs)
                .coerceIn(InnerWorldEngine.MIN_ADAPTIVE_HOURS, InnerWorldEngine.MAX_ADAPTIVE_HOURS)
            return PeriodicWorkRequestBuilder<InnerWorldWorker>(hours, TimeUnit.HOURS)
                .setConstraints(buildConstraints())
                .addTag("jarvis_v7_inner_world")
                .build()
        }

        fun schedule(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
            if (!WorkManager.isInitialized()) {
                return false
            }
            return runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_INNER_WORLD_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildPeriodicRequest(nowMs)
                )
                true
            }.getOrDefault(false)
        }

        fun cancel(context: Context): Boolean {
            if (!WorkManager.isInitialized()) {
                return false
            }
            return runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_INNER_WORLD_WORK)
                true
            }.getOrDefault(false)
        }
    }
}
