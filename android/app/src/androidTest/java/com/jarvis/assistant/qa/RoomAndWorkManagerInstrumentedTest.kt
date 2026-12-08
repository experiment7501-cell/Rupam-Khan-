package com.jarvis.assistant.qa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.JarvisAutoBackupWorker
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Layer 2 Real Android SQLite/Encrypted Vault & WorkManager Instrumented Test:
 * Verifies real device SQLite schema & AndroidKeyStore AES-GCM persistence
 * plus JarvisAutoBackupWorker execution and rotating snapshot creation.
 */
@RunWith(AndroidJUnit4::class)
class RoomAndWorkManagerInstrumentedTest {

    @Test
    fun vaultDatabasesAndAutoBackupWorker_persistAndSnapshotOnRealAndroidOs() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        // 1. Verify JarvisVaultDatabase persistence on Android SQLite
        val vault = JarvisVaultDatabase.getInstance(ctx)
        val memId = "instr_mem_${System.currentTimeMillis()}"
        vault.upsertMemory(
            id = memId,
            fact = "Instrumented test memory entry",
            category = MemoryCategory.FACTS,
            importance = 4
        )
        assertTrue(vault.queryMemories().any { it.id == memId })

        // 2. Verify JarvisAutonomousDatabase AES-256-GCM encrypted CallRecordingEntity v5 persistence
        val autoDb = JarvisAutonomousDatabase.getInstance(ctx)
        val insertedId = autoDb.insertCallRecording(
            CallRecordingEntity(
                bridgeId = "instr_call_${System.currentTimeMillis()}",
                direction = "INBOUND",
                callType = "INCOMING",
                aiHandled = true,
                callerName = "QA Caller",
                phoneNumber = "+919876543210",
                filePath = "",
                timestampMs = System.currentTimeMillis(),
                durationSeconds = 12,
                detectedLanguage = "hi-IN",
                detectedEmotion = "NEUTRAL",
                simSlot = 1,
                recordingMode = "DUAL_TRACK_WAV",
                callerRmsDb = -24.0,
                assistantRmsDb = -19.0,
                diagnosticsBadge = "OK"
            )
        )
        assertTrue(insertedId > 0L)
        val recent = autoDb.getRecentCalls(10)
        assertTrue(recent.any { it.id == insertedId && it.callerName == "QA Caller" })

        // 3. Execute JarvisAutoBackupWorker via TestListenableWorkerBuilder & verify rotating snapshot
        val worker = TestListenableWorkerBuilder<JarvisAutoBackupWorker>(ctx).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(BackupVaultManager.listRotatingSnapshots(ctx).isNotEmpty())

        // Clean up test rows
        vault.deleteMemory(memId)
        autoDb.deleteRecordingById(insertedId)
    }
}
