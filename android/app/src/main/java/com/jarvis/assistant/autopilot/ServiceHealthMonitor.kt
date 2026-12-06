package com.jarvis.assistant.autopilot

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Self-Healing WorkManager Watchdog for Android 10–16 OEM Background Resilience.
 * Periodically verifies that JarvisAutonomousCallService and JarvisNotificationListenerService
 * remain bound and active whenever Auto-Pilot, Call Assistant, or Voice Override is enabled.
 */
class ServiceHealthWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ServiceHealthMonitor.healServicesIfNeeded(applicationContext)
        return Result.success()
    }
}

object ServiceHealthMonitor {

    private const val WATCHDOG_WORK_NAME = "jarvis_autonomous_service_watchdog"

    @JvmStatic
    @JvmOverloads
    fun schedulePeriodicWatchdog(context: Context, allowImmediateFgsStart: Boolean = true) {
        try {
            val appCtx = context.applicationContext
            val request = PeriodicWorkRequestBuilder<ServiceHealthWorker>(
                15,
                TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(appCtx).enqueueUniquePeriodicWork(
                WATCHDOG_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            if (allowImmediateFgsStart) {
                healServicesIfNeeded(appCtx)
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun healServicesIfNeeded(context: Context) {
        try {
            val appCtx = context.applicationContext
            val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
            if (cfg.effectiveAutoPilotActive || cfg.effectiveCallAssistantActive) {
                if (!JarvisAutonomousCallService.isRunning) {
                    JarvisAutonomousCallService.ensureRunning(appCtx)
                }
            }
            if (!JarvisNotificationListenerService.isConnected()) {
                try {
                    NotificationListenerService.requestRebind(
                        ComponentName(appCtx, JarvisNotificationListenerService::class.java)
                    )
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }
}
