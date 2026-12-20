package com.jarvis.assistant.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.media.AudioManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Wave D 30-day SQLite endurance worker.
 *
 * Execution locks:
 * - Scheduled with `ExistingPeriodicWorkPolicy.KEEP`
 * - `requiresBatteryNotLow = true`
 * - Strictly `requiresDeviceIdle = false` (so OEM aggressive Doze devices never starve maintenance)
 * - Runs under a process-wide [Mutex]
 * - Protected durable allowlist: NEVER TTL-prunes memories, chats, chapters, parked threads,
 *   opinions, story arcs, bond/affective state, lore, slang, bets, rituals, tastes, or reminders.
 * - Executes WAL checkpoint (TRUNCATE) + `PRAGMA optimize` + guarded off-call `VACUUM`
 *   only when freelist ratio >= 30% AND usable storage > dbSize * 3.
 */
class JarvisSqliteMaintenanceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            runMaintenanceOnce(applicationContext)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordNonFatal(
                component = "SqliteMaintenance",
                message = "Daily maintenance deferred",
                throwable = e
            )
            Result.retry()
        }
    }

    data class MaintenanceReport(
        val skippedBusyOrLocked: Boolean = false,
        val skippedInCall: Boolean = false,
        val ephemeralRowsPruned: Int = 0,
        val autoDbCheckpointed: Boolean = false,
        val vaultDbCheckpointed: Boolean = false,
        val autoDbVacuumed: Boolean = false,
        val vaultDbVacuumed: Boolean = false
    )

    companion object {
        const val UNIQUE_WORK_NAME = "jarvis_daily_sqlite_maintenance_v1"
        private const val VACUUM_FREELIST_RATIO_THRESHOLD = 0.30
        private const val VACUUM_STORAGE_MULTIPLIER = 3L

        private val maintenanceMutex = Mutex()

        /**
         * Schedules daily SQLite maintenance with OEM-safe constraints:
         * `ExistingPeriodicWorkPolicy.KEEP`, `requiresBatteryNotLow = true`,
         * strictly `requiresDeviceIdle = false`.
         */
        @JvmStatic
        fun scheduleDaily(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(false)
                .build()
            val request = PeriodicWorkRequestBuilder<JarvisSqliteMaintenanceWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }

        internal fun shouldRunVacuum(
            pageCount: Long,
            freelistCount: Long,
            dbFileSizeBytes: Long,
            usableSpaceBytes: Long,
            inCallOrVoice: Boolean
        ): Boolean {
            if (inCallOrVoice) return false
            if (pageCount <= 0L || freelistCount <= 0L) return false
            val ratio = freelistCount.toDouble() / pageCount.toDouble()
            if (ratio < VACUUM_FREELIST_RATIO_THRESHOLD) return false
            if (dbFileSizeBytes <= 0L) return false
            return usableSpaceBytes > dbFileSizeBytes * VACUUM_STORAGE_MULTIPLIER
        }

        private fun isDeviceInCallOrVoip(context: Context): Boolean {
            val am = runCatching {
                context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            }.getOrNull() ?: return false
            val mode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
            return mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_RINGTONE
        }

        private fun queryPragmaLong(db: SQLiteDatabase, pragmaSql: String): Long {
            return runCatching {
                db.rawQuery(pragmaSql, null).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else 0L
                }
            }.getOrDefault(0L)
        }

        private fun checkpointOptimizeAndMaybeVacuum(
            db: SQLiteDatabase,
            dbFile: File,
            inCallOrVoice: Boolean,
            componentTag: String
        ): Pair<Boolean, Boolean> {
            var checkpointed = false
            var vacuumed = false
            try {
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                db.execSQL("PRAGMA optimize")
                checkpointed = true

                val pageCount = queryPragmaLong(db, "PRAGMA page_count")
                val freelistCount = queryPragmaLong(db, "PRAGMA freelist_count")
                val dbSize = if (dbFile.exists()) dbFile.length() else 0L
                val usable = dbFile.parentFile?.usableSpace ?: 0L
                if (shouldRunVacuum(pageCount, freelistCount, dbSize, usable, inCallOrVoice)) {
                    db.execSQL("VACUUM")
                    vacuumed = true
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordNonFatal(
                    component = componentTag,
                    message = "Skipped WAL/VACUUM maintenance (busy or locked)",
                    throwable = e
                )
            }
            return checkpointed to vacuumed
        }

        suspend fun runMaintenanceOnce(
            context: Context,
            nowMs: Long = System.currentTimeMillis()
        ): MaintenanceReport {
            val appCtx = context.applicationContext
            if (!maintenanceMutex.tryLock()) {
                return MaintenanceReport(skippedBusyOrLocked = true)
            }
            try {
                val inCall = isDeviceInCallOrVoip(appCtx)
                val autoDb = JarvisAutonomousDatabase.getInstance(appCtx)
                val pruneRes = runCatching { autoDb.runEphemeralMaintenancePruning(nowMs) }
                    .onFailure {
                        JarvisPipelineDiagnostics.recordNonFatal(
                            component = "SqliteMaintenance/AutoPrune",
                            message = "Ephemeral pruning skipped",
                            throwable = it
                        )
                    }
                    .getOrNull()

                val (autoCkpt, autoVac) = checkpointOptimizeAndMaybeVacuum(
                    db = autoDb.writableDatabase,
                    dbFile = appCtx.getDatabasePath(JarvisAutonomousDatabase.DB_NAME),
                    inCallOrVoice = inCall,
                    componentTag = "SqliteMaintenance/AutoDB"
                )

                val vaultDb = JarvisVaultDatabase.getInstance(appCtx)
                val (vaultCkpt, vaultVac) = checkpointOptimizeAndMaybeVacuum(
                    db = vaultDb.writableDatabase,
                    dbFile = appCtx.getDatabasePath(JarvisVaultDatabase.DB_NAME),
                    inCallOrVoice = inCall,
                    componentTag = "SqliteMaintenance/VaultDB"
                )

                return MaintenanceReport(
                    skippedInCall = inCall,
                    ephemeralRowsPruned = pruneRes?.totalDeleted ?: 0,
                    autoDbCheckpointed = autoCkpt,
                    vaultDbCheckpointed = vaultCkpt,
                    autoDbVacuumed = autoVac,
                    vaultDbVacuumed = vaultVac
                )
            } finally {
                maintenanceMutex.unlock()
            }
        }
    }
}
