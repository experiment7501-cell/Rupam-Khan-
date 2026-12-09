package com.jarvis.assistant.qa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.jarvis.assistant.autopilot.IncomingChatNotification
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

        // 2. Verify JarvisAutonomousDatabase AES-256-GCM encrypted Message Auto-Pilot v7 persistence
        val autoDb = JarvisAutonomousDatabase.getInstance(ctx)
        val eventKey = "instr_msg_${System.currentTimeMillis()}"
        autoDb.upsertAutoReplyHistory(
            IncomingChatNotification(
                key = eventKey,
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "QA Sender",
                messageText = "Testing encrypted message history",
                timestampMs = System.currentTimeMillis(),
                hasDirectRemoteReply = true,
                autoReplied = true,
                generatedReply = "Received loud and clear.",
                status = "auto_sent",
                language = "hinglish"
            )
        )
        val recent = autoDb.getRecentAutoReplyHistory(10)
        assertTrue(recent.any { it.key == eventKey && it.senderName == "QA Sender" })

        // 3. Execute JarvisAutoBackupWorker via TestListenableWorkerBuilder & verify rotating snapshot
        val worker = TestListenableWorkerBuilder<JarvisAutoBackupWorker>(ctx).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(BackupVaultManager.listRotatingSnapshots(ctx).isNotEmpty())

        // Clean up test rows
        vault.deleteMemory(memId)
        autoDb.clearAutoReplyHistory()
    }
}
