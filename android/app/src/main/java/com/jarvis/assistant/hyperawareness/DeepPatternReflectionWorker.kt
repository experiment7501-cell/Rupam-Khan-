package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * JARVIS V5 — Deep Cross-Week Pattern Reflection, Anti-Fatigue Calibration &
 * Monthly Friendship Chapters Worker (Charging & Idle ONLY).
 */
class DeepPatternReflectionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            runReflectionCycle(applicationContext)
            Result.success()
        } catch (ex: Exception) {
            Log.w(TAG, "DeepPatternReflectionWorker failed: ${ex.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "DeepPatternReflection"
        const val UNIQUE_REFLECTION_WORK = "jarvis_v5_deep_pattern_reflection_worker"

        @Volatile
        var batterySaverOverrideForTesting: Boolean? = null

        fun buildChargingIdleConstraints(): Constraints {
            return Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build()
        }

        fun buildPeriodicWorkRequest(): PeriodicWorkRequest {
            return PeriodicWorkRequestBuilder<DeepPatternReflectionWorker>(14L, TimeUnit.DAYS)
                .setConstraints(buildChargingIdleConstraints())
                .addTag("jarvis_v5_pattern_reflection")
                .build()
        }

        fun schedule(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_REFLECTION_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildPeriodicWorkRequest()
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule DeepPatternReflectionWorker: ${err.message}")
            }
        }

        fun isBatterySaverActive(context: Context): Boolean {
            batterySaverOverrideForTesting?.let { return it }
            return runCatching {
                val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isPowerSaveMode == true
            }.getOrDefault(false)
        }

        fun runReflectionCycle(
            context: Context,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val appCtx = context.applicationContext
            if (isBatterySaverActive(appCtx)) return false
            DeepPatternReflectionEngine.synthesizeAndStageInsight(appCtx, nowMs)
            AntiFatigueCalibrator.runWeeklyCalibrationDrift(appCtx, nowMs)
            FriendshipChaptersEngine.synthesizeMonthlyChapterIfDue(appCtx, nowMs)
            return true
        }

        fun clearForTesting() {
            batterySaverOverrideForTesting = null
        }
    }
}
