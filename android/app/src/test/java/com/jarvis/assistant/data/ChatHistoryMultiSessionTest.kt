package com.jarvis.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Comprehensive Robolectric test suite for JARVIS 100% Local Multi-Session Chat History:
 * Verifies lossless v4->v5 SQLite migration, ON DELETE CASCADE + media file cleanup,
 * pinning, custom rename protection, title + body search, chronological grouping,
 * strict Long-Term Memory separation during bulk deletes, and Backup/Restore v2 parity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatHistoryMultiSessionTest {

    private lateinit var context: Context
    private lateinit var vault: JarvisVaultDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        vault = JarvisVaultDatabase.getInstance(context)
        vault.clearAllVaultData()
    }

    @Test
    fun upgradeV4ToV5_migratesLegacyChatMessagesIntoPreviousConversationWithoutDataLoss() {
        val dbFile = context.getDatabasePath("test_v4_migration_check.db")
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        // Create a genuine v4 schema database with 2 legacy messages (no session_id column)
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE chat_messages (
                    id TEXT PRIMARY KEY,
                    role TEXT NOT NULL,
                    text TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL,
                    tool_logs_json TEXT NOT NULL DEFAULT '[]',
                    archived_from_chat INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            rawDb.insert(
                "chat_messages",
                null,
                ContentValues().apply {
                    put("id", "legacy_1")
                    put("role", "user")
                    put("text", "Remember my Wi-Fi password hint")
                    put("timestamp_ms", 1_700_000_000_000L)
                }
            )
            rawDb.insert(
                "chat_messages",
                null,
                ContentValues().apply {
                    put("id", "legacy_2")
                    put("role", "assistant")
                    put("text", "Saved safely in your local vault.")
                    put("timestamp_ms", 1_700_000_005_000L)
                }
            )
            rawDb.version = 4

            // Trigger exact v4 -> v5 migration method
            vault.onUpgrade(rawDb, 4, JarvisVaultDatabase.DB_VERSION)

            // Verify single "Previous Conversation" session exists with accurate metadata
            rawDb.rawQuery("SELECT id, title, message_count, last_message_preview FROM chat_sessions", null).use { c ->
                assertTrue("Expected migrated session row", c.moveToFirst())
                assertEquals(JarvisVaultDatabase.LEGACY_MIGRATED_SESSION_ID, c.getString(0))
                assertEquals(JarvisVaultDatabase.LEGACY_MIGRATED_SESSION_TITLE, c.getString(1))
                assertEquals(2, c.getInt(2))
                assertTrue(c.getString(3).contains("Saved safely"))
            }

            // Verify both legacy messages were migrated with session_id populated
            rawDb.rawQuery(
                "SELECT id, session_id, text FROM chat_messages ORDER BY timestamp_ms ASC",
                null
            ).use { c ->
                assertEquals(2, c.count)
                assertTrue(c.moveToFirst())
                assertEquals("legacy_1", c.getString(0))
                assertEquals(JarvisVaultDatabase.LEGACY_MIGRATED_SESSION_ID, c.getString(1))
                assertTrue(c.moveToNext())
                assertEquals("legacy_2", c.getString(0))
                assertEquals(JarvisVaultDatabase.LEGACY_MIGRATED_SESSION_ID, c.getString(1))
            }
        } finally {
            rawDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun sessionsAndMessages_areIsolatedPerSessionAndSupportVoiceAndVisionModes() {
        val now = System.currentTimeMillis()
        val chatSession = vault.createSession("Kotlin Coroutines", ChatSessionMode.CHAT, createdAtMs = now)
        val visionSession = vault.createSession("Circuit Board Inspection", ChatSessionMode.LIVE_VISION, createdAtMs = now + 100)

        vault.insertMessageAndTouchSession(
            sessionId = chatSession.id,
            item = ChatMessageItem(
                id = "m_chat_1",
                role = "user",
                text = "Explain StateFlow vs SharedFlow",
                timestampMs = now + 10,
                sessionId = chatSession.id
            ),
            fallbackMode = ChatSessionMode.CHAT
        )
        vault.insertMessageAndTouchSession(
            sessionId = visionSession.id,
            item = ChatMessageItem(
                id = "m_vis_1",
                role = "assistant",
                text = "I see a 10k ohm resistor near pin 4.",
                timestampMs = now + 110,
                sessionId = visionSession.id
            ),
            fallbackMode = ChatSessionMode.LIVE_VISION
        )

        val chatMsgs = vault.queryMessagesForSession(chatSession.id)
        val visionMsgs = vault.queryMessagesForSession(visionSession.id)
        assertEquals(1, chatMsgs.size)
        assertEquals("Explain StateFlow vs SharedFlow", chatMsgs.first().text)
        assertEquals(1, visionMsgs.size)
        assertEquals("I see a 10k ohm resistor near pin 4.", visionMsgs.first().text)
        assertEquals(ChatSessionMode.LIVE_VISION, vault.getSessionById(visionSession.id)?.mode)
    }

    @Test
    fun renameSession_setsCustomFlagAndBlocksAutoTitleOverwrite() {
        val session = vault.createSession("Draft Title", ChatSessionMode.CHAT, isTitleCustom = false)

        // Non-custom title CAN be refined by auto-titler
        assertTrue(vault.updateAutoTitleIfNotCustom(session.id, "Android Compose Performance"))
        assertEquals("Android Compose Performance", vault.getSessionById(session.id)?.title)
        assertFalse(vault.getSessionById(session.id)!!.isTitleCustom)

        // Blank rename is rejected
        assertFalse(vault.renameSession(session.id, "   "))

        // User rename sets isTitleCustom = true
        assertTrue(vault.renameSession(session.id, "My Custom Architecture Notes"))
        val renamed = vault.getSessionById(session.id)!!
        assertEquals("My Custom Architecture Notes", renamed.title)
        assertTrue(renamed.isTitleCustom)

        // Subsequent auto-title attempt MUST NOT overwrite user's custom title
        assertFalse(vault.updateAutoTitleIfNotCustom(session.id, "Should Never Overwrite"))
        assertEquals("My Custom Architecture Notes", vault.getSessionById(session.id)?.title)
    }

    @Test
    fun deleteSessionPermanently_cascadesMessagesAndDeletesLocalMediaWithoutTouchingMemories() {
        // Save a long-term memory first
        vault.upsertMemory("User prefers Warm Cotton light theme", MemoryCategory.PREFERENCES)
        assertEquals(1, vault.memories.value.size)

        val fakeJpegBase64 = Base64.encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0x03), Base64.NO_WRAP)
        val session = vault.createSession("Photo Receipt Check", ChatSessionMode.CHAT)
        vault.insertMessageAndTouchSession(
            sessionId = session.id,
            item = ChatMessageItem(
                id = "msg_with_photo",
                role = "user",
                text = "Read this receipt",
                attachmentBase64 = fakeJpegBase64,
                sessionId = session.id
            )
        )

        val storedMsg = vault.queryMessagesForSession(session.id).single()
        assertNotNull("Expected local media file path in mediaUri", storedMsg.mediaUri)
        val mediaFile = File(storedMsg.mediaUri!!)
        assertTrue("Expected media file to exist on disk", mediaFile.exists())

        // Delete session permanently
        assertTrue(vault.deleteSessionPermanently(session.id))
        assertNull(vault.getSessionById(session.id))
        assertTrue(vault.queryMessagesForSession(session.id).isEmpty())
        assertFalse("Orphaned media file must be deleted on session deletion", mediaFile.exists())

        // Long-Term Memory MUST remain 100% untouched
        assertEquals(1, vault.memories.value.size)
        assertEquals("User prefers Warm Cotton light theme", vault.memories.value.first().fact)
    }

    @Test
    fun searchSessions_matchesBothSessionTitleAndInteriorMessageContent() {
        val s1 = vault.createSession("Weekend Goa Itinerary", ChatSessionMode.CHAT)
        vault.insertMessageAndTouchSession(
            sessionId = s1.id,
            item = ChatMessageItem(id = "s1_m1", role = "user", text = "Suggest beaches in North Goa", sessionId = s1.id)
        )
        val s2 = vault.createSession("Quick Note", ChatSessionMode.VOICE)
        vault.insertMessageAndTouchSession(
            sessionId = s2.id,
            item = ChatMessageItem(id = "s2_m1", role = "assistant", text = "Your flight confirmation code is Indigo 6E-402", sessionId = s2.id)
        )

        val byTitle = vault.searchSessions("Goa")
        assertEquals(listOf(s1.id), byTitle.map { it.id })

        val byBody = vault.searchSessions("6E-402")
        assertEquals(listOf(s2.id), byBody.map { it.id })

        val noMatch = vault.searchSessions("quantum_banana_xyz")
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun bulkDeleteUnpinnedAndClearAll_preservePinnedAndNeverDeleteLongTermMemories() {
        vault.upsertMemory("Home city is Kolkata", MemoryCategory.USER_PROFILE)
        vault.upsertMemory("Call mom on Sundays", MemoryCategory.HABITS_ROUTINES)

        val pinned = vault.createSession("Pinned Project Spec", ChatSessionMode.CHAT)
        vault.togglePinSession(pinned.id)
        vault.insertMessageAndTouchSession(
            sessionId = pinned.id,
            item = ChatMessageItem(id = "p_m1", role = "user", text = "Keep this safe", sessionId = pinned.id)
        )

        val unpinned1 = vault.createSession("Temp Weather Check", ChatSessionMode.VOICE)
        vault.insertMessageAndTouchSession(
            sessionId = unpinned1.id,
            item = ChatMessageItem(id = "u1_m1", role = "user", text = "Will it rain?", sessionId = unpinned1.id)
        )
        val unpinned2 = vault.createSession("Random Math", ChatSessionMode.CHAT)
        vault.insertMessageAndTouchSession(
            sessionId = unpinned2.id,
            item = ChatMessageItem(id = "u2_m1", role = "user", text = "12 * 15", sessionId = unpinned2.id)
        )

        val deletedCount = vault.deleteAllUnpinnedSessions()
        assertEquals(2, deletedCount)
        assertEquals(listOf(pinned.id), vault.queryAllSessions().map { it.id })
        assertEquals(1, vault.queryMessagesForSession(pinned.id).size)
        assertEquals(2, vault.memories.value.size)

        // Now clear all chat history — pinned chat is removed, Long-Term Memories stay 100% safe
        vault.clearAllChatHistory()
        assertTrue(vault.queryAllSessions().isEmpty())
        assertTrue(vault.historyMessages.value.isEmpty())
        assertEquals(2, vault.memories.value.size)
    }

    @Test
    fun chronologicalGrouping_ordersPinnedTodayYesterdayPrev7DaysOlderCorrectly() {
        val tz = TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 9, 15, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis
        val oneDay = 24L * 60L * 60L * 1000L

        val sOlder = ChatSessionRecord(id = "older", title = "Older", updatedAtMs = nowMs - 14 * oneDay)
        val sPrev7 = ChatSessionRecord(id = "prev7", title = "Prev7", updatedAtMs = nowMs - 4 * oneDay)
        val sYesterday = ChatSessionRecord(id = "yest", title = "Yesterday", updatedAtMs = nowMs - oneDay)
        val sToday = ChatSessionRecord(id = "today", title = "Today", updatedAtMs = nowMs - 60_000L)
        val sPinned = ChatSessionRecord(
            id = "pinned",
            title = "Pinned",
            isPinned = true,
            pinnedAtMs = nowMs,
            updatedAtMs = nowMs - 20 * oneDay
        )

        val grouped = SessionTitleGenerator.groupSessionsChronologically(
            sessions = listOf(sOlder, sToday, sPinned, sYesterday, sPrev7),
            nowMs = nowMs,
            timeZone = tz
        )

        assertEquals(
            listOf(
                HistoryTimeBucket.PINNED,
                HistoryTimeBucket.TODAY,
                HistoryTimeBucket.YESTERDAY,
                HistoryTimeBucket.PREVIOUS_7_DAYS,
                HistoryTimeBucket.OLDER
            ),
            grouped.map { it.first }
        )
        assertEquals("pinned", grouped[0].second.single().id)
        assertEquals("today", grouped[1].second.single().id)
        assertEquals("yest", grouped[2].second.single().id)
        assertEquals("prev7", grouped[3].second.single().id)
        assertEquals("older", grouped[4].second.single().id)
    }

    @Test
    fun backupVaultManager_preservesMultiSessionMetadataAcrossExportAndImport() = runBlocking {
        val settingsStore = JarvisSettingsStore.getInstance(context)
        val s1 = vault.createSession("Pinned Strategy", ChatSessionMode.CHAT)
        vault.togglePinSession(s1.id)
        vault.renameSession(s1.id, "Pinned Strategy")
        vault.insertMessageAndTouchSession(
            sessionId = s1.id,
            item = ChatMessageItem(id = "bk_m1", role = "user", text = "Outline Q4 goals", sessionId = s1.id)
        )
        val s2 = vault.createSession("Camera Check", ChatSessionMode.LIVE_VISION)
        vault.insertMessageAndTouchSession(
            sessionId = s2.id,
            item = ChatMessageItem(id = "bk_m2", role = "assistant", text = "Looking good", sessionId = s2.id)
        )

        val json = BackupVaultManager.buildBackupJson(
            settings = settingsStore.current,
            memories = vault.memories.value,
            guides = vault.navigationGuides.value,
            chats = vault.historyMessages.value,
            contacts = vault.contacts.value,
            aliases = vault.contactAliases.value,
            reminders = vault.reminders.value,
            sessions = vault.chatSessions.value
        )

        vault.clearAllVaultData()
        assertTrue(vault.queryAllSessions().isEmpty())

        BackupVaultManager.importFromRawJson(json, settingsStore, vault)

        val restored = vault.queryAllSessions()
        assertEquals(2, restored.size)
        val restoredPinned = restored.first { it.id == s1.id }
        assertTrue(restoredPinned.isPinned)
        assertTrue(restoredPinned.isTitleCustom)
        assertEquals("Pinned Strategy", restoredPinned.title)
        assertEquals(1, vault.queryMessagesForSession(s1.id).size)

        val restoredVision = restored.first { it.id == s2.id }
        assertEquals(ChatSessionMode.LIVE_VISION, restoredVision.mode)
        assertEquals("Looking good", vault.queryMessagesForSession(s2.id).single().text)
    }

    @Test
    fun sessionTitleGenerator_stripsFillerWordsAndHandlesNonTextFallbacks() {
        val title = SessionTitleGenerator.buildLocalFallbackTitle("Hey Jarvis please explain how Android SQLite foreign keys work")
        assertFalse(title.startsWith("Hey", ignoreCase = true))
        assertTrue(title.contains("Explain", ignoreCase = true))
        assertTrue(title.length <= 52)

        assertEquals(
            "Photo Analysis",
            SessionTitleGenerator.buildLocalFallbackTitle("", mode = ChatSessionMode.CHAT, hasImage = true)
        )
        assertEquals(
            "Live Camera Session",
            SessionTitleGenerator.buildLocalFallbackTitle("", mode = ChatSessionMode.LIVE_VISION, hasImage = false)
        )
    }
}
