package com.jarvis.assistant.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Daily periodic WorkManager backup worker + 2.5s debounced edit auto-backup scheduler.
 * Keeps the latest 5 rotating `JARVIS_AI_ASSISTANT` v2 JSON vault snapshots automatically.
 */
class JarvisAutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val settingsStore = JarvisSettingsStore.getInstance(applicationContext)
            val vault = JarvisVaultDatabase.getInstance(applicationContext)
            vault.reloadAll()
            val ok = BackupVaultManager.writeAutoBackupSnapshot(
                context = applicationContext,
                settings = settingsStore.current,
                vault = vault
            )
            if (ok) {
                settingsStore.updateAndPersist {
                    it.copy(lastAutoBackupAtMs = System.currentTimeMillis())
                }
                Result.success()
            } else {
                Result.retry()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_DAILY_WORK_NAME = "jarvis_daily_auto_backup_vault_v2"
        private const val DEBOUNCE_MS = 2_500L

        private val debounceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var debounceJob: Job? = null

        fun scheduleDailyAutoBackup(context: Context) {
            val request = PeriodicWorkRequestBuilder<JarvisAutoBackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()

            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_DAILY_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }

        /**
         * Coalesces rapid memory/nickname/contact/reminder edits into a single rotating JSON snapshot
         * after 2.5 seconds of quiet time, avoiding excessive disk churn while guaranteeing safety.
         */
        fun triggerDebouncedEditBackup(
            context: Context,
            settingsStore: JarvisSettingsStore,
            vault: JarvisVaultDatabase,
            onCompleted: ((Boolean) -> Unit)? = null
        ) {
            val appCtx = context.applicationContext
            debounceJob?.cancel()
            debounceJob = debounceScope.launch {
                delay(DEBOUNCE_MS)
                val ok = BackupVaultManager.writeAutoBackupSnapshot(appCtx, settingsStore.current, vault)
                if (ok) {
                    settingsStore.updateAndPersist {
                        it.copy(lastAutoBackupAtMs = System.currentTimeMillis())
                    }
                }
                onCompleted?.invoke(ok)
            }
        }

        fun cancelPendingBackup() {
            debounceJob?.cancel()
            debounceJob = null
        }
    }
}
