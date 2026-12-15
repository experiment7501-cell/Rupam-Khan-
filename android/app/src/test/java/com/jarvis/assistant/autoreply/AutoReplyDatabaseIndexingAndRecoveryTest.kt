package com.jarvis.assistant.autoreply

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.ui.sheets.AutonomousCommSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic Robolectric & Compose test suite for Phase 0 Auto-Reply Database Indexing Hotfix:
 * - Safe non-destructive SQLite migration from legacy v7/v8/v12 schemas -> v13 without missing-column index errors
 * - Verification of all 5 required indexes via PRAGMA index_list(autonomous_reply_history)
 * - Local 300-row retention cap, 100-per-page pagination, and indexed All/Sent/Drafts/Skipped filters
 * - Silent auto-repair + single retry on dropped indexes / transient SQLite errors
 * - Isolated corruption recovery leaving JarvisVaultDatabase (Memory Bank, Contacts) & JarvisSettingsStore (API Key) untouched
 * - Msgs tab Compose UI filter pills, pagination Load more button, and fallback Rebuild History Index card
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class AutoReplyDatabaseIndexingAndRecoveryTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetAllTestState()
    }

    @After
    fun tearDown() {
        resetAllTestState()
    }

    private fun resetAllTestState() {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        db.simulatedHistoryReadFailure = null
        db.keepSimulatedFailureAfterRepair = false
        db.clearAllData()
        JarvisNotificationListenerService.clearAllCaches()
        JarvisVaultDatabase.getInstance(appCtx).clearAllVaultData()
        runBlocking {
            JarvisSettingsStore.getInstance(appCtx).resetToDefaults()
            UserConfigRepository.getInstance(appCtx).resetToDefaults()
        }
        appCtx.getSharedPreferences("jarvis_native_sync_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        appCtx.getSharedPreferences("CapWebViewSettings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        appCtx.getSharedPreferences("jarvis_autoreply_sync_prefs_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        CallerIntelligencePipeline.syncRuntimeCloudConfig(
            context = appCtx,
            serverBaseUrl = null,
            geminiApiKey = "",
            voiceName = "Puck"
        )
    }

    @Test
    fun legacyV7Migration_toV13_addsMissingColumnsAndAllFiveIndexesWithoutDataLoss() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val rawDb: SQLiteDatabase = db.writableDatabase

        // Recreate exact legacy v7 table layout (missing draft_id, sbn_key, message_fingerprint,
        // sender_key, decision, decision_status, matched_status, active_persona_status, etc.)
        for (idxName in JarvisAutonomousDatabase.HISTORY_INDEX_NAMES) {
            rawDb.execSQL("DROP INDEX IF EXISTS $idxName")
        }
        rawDb.execSQL("DROP TABLE IF EXISTS ${JarvisAutonomousDatabase.TABLE_AUTO_REPLY_HISTORY}")
        rawDb.execSQL(
            """
            CREATE TABLE ${JarvisAutonomousDatabase.TABLE_AUTO_REPLY_HISTORY} (
                event_key TEXT PRIMARY KEY,
                package_name TEXT NOT NULL,
                app_label TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                message_text_enc TEXT NOT NULL,
                generated_reply_enc TEXT NOT NULL DEFAULT '',
                timestamp_ms INTEGER NOT NULL,
                has_direct_reply INTEGER NOT NULL DEFAULT 0,
                auto_replied INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'received',
                intent TEXT NOT NULL DEFAULT '',
                urgency TEXT NOT NULL DEFAULT 'normal',
                relationship TEXT NOT NULL DEFAULT 'unknown',
                language TEXT NOT NULL DEFAULT 'hinglish',
                skip_reason TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        val now = System.currentTimeMillis()
        rawDb.execSQL(
            """
            INSERT INTO ${JarvisAutonomousDatabase.TABLE_AUTO_REPLY_HISTORY}
            (event_key, package_name, app_label, sender_name_enc, message_text_enc, generated_reply_enc, timestamp_ms, has_direct_reply, auto_replied, status, skip_reason)
            VALUES
            ('leg_sent', 'com.whatsapp', 'WhatsApp', 'Arnab', 'Kaha ho bhai', 'Abhi busy hoon shaam ko call karta hoon', ${now - 3_000L}, 1, 1, 'auto_sent', ''),
            ('leg_draft', 'com.instagram.android', 'Instagram', 'Priya', 'Send 5000 UPI', 'Sir is busy right now', ${now - 2_000L}, 1, 0, 'queued_draft', 'Financial hold'),
            ('leg_skip', 'com.whatsapp', 'WhatsApp', 'SpamBot', 'Win prize now', '', ${now - 1_000L}, 0, 0, 'skipped', 'Blocked sender')
            """.trimIndent()
        )

        // Previously this threw SQLiteException: no such column: message_fingerprint
        db.onUpgrade(rawDb, 7, JarvisAutonomousDatabase.DB_VERSION)

        // All 5 indexes must exist via PRAGMA index_list
        val indexNames = db.getHistoryIndexNames()
        for (requiredIndex in JarvisAutonomousDatabase.HISTORY_INDEX_NAMES) {
            assertTrue(
                "Expected index $requiredIndex to exist after v7 -> v13 migration, found=$indexNames",
                indexNames.contains(requiredIndex)
            )
        }

        // All 3 legacy rows must survive intact with backfilled Phase 3 decision_status values
        val page = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.ALL)
        assertEquals(3, page.items.size)
        assertEquals(3, page.counts.total)
        assertEquals(1, page.counts.sent)
        assertEquals(1, page.counts.drafts)
        assertEquals(1, page.counts.skipped)

        val byId = page.items.associateBy { it.id }
        assertEquals(AutoReplyDecisionStatus.SENT.wireValue, byId["leg_sent"]?.decisionStatus)
        assertEquals("auto_sent", byId["leg_sent"]?.matchedStatus)
        assertEquals(AutoReplyDecisionStatus.HELD_DRAFT.wireValue, byId["leg_draft"]?.decisionStatus)
        assertEquals(AutoReplyDecisionStatus.SKIPPED.wireValue, byId["leg_skip"]?.decisionStatus)
    }

    @Test
    fun paginationAndRetention_capsAt300RowsAndLoads100PerPageWithDecisionFilters() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val baseTs = 1_750_000_000_000L

        // Insert 320 rows across SENT, HELD_DRAFT, and SKIPPED states
        for (i in 1..320) {
            val (status, decision, autoReplied, reason) = when (i % 3) {
                0 -> Quad("auto_sent", "AUTO_SEND", true, "")
                1 -> Quad("queued_draft", "DRAFT_ONLY", false, "Ask Before Replying mode active")
                else -> Quad("skipped", "IGNORE", false, "Quiet hours active")
            }
            db.upsertAutoReplyHistory(
                IncomingChatNotification(
                    key = "sbn_$i",
                    packageName = if (i % 2 == 0) "com.whatsapp" else "com.instagram.android",
                    appLabel = if (i % 2 == 0) "WhatsApp" else "Instagram",
                    senderName = "Contact $i",
                    messageText = "Incoming message #$i",
                    timestampMs = baseTs + i * 1_000L,
                    hasDirectRemoteReply = true,
                    autoReplied = autoReplied,
                    generatedReply = if (status != "skipped") "Reply #$i" else "",
                    status = status,
                    skipReason = reason,
                    decision = decision,
                    id = "row_$i",
                    activePersonaStatus = if (i % 2 == 0) "Driving" else "Busy"
                )
            )
        }

        // Page 1: 100 entries, capped at 300 total rows
        val page1 = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.ALL)
        assertEquals(300, page1.counts.total)
        assertEquals(300, page1.totalForFilter)
        assertEquals(100, page1.items.size)
        assertTrue(page1.hasMore)
        assertEquals("row_320", page1.items.first().id)
        assertEquals("row_221", page1.items.last().id)
        assertEquals("Driving", page1.items.first().activePersonaStatus)

        // Page 2: next 100 entries
        val page2 = db.getAutoReplyHistoryPage(limit = 100, offset = 100, filter = AutoReplyHistoryFilter.ALL)
        assertEquals(100, page2.items.size)
        assertTrue(page2.hasMore)
        assertEquals("row_220", page2.items.first().id)
        assertEquals("row_121", page2.items.last().id)

        // Page 3: final 100 entries (oldest retained row is row_21 because rows 1..20 were pruned)
        val page3 = db.getAutoReplyHistoryPage(limit = 100, offset = 200, filter = AutoReplyHistoryFilter.ALL)
        assertEquals(100, page3.items.size)
        assertFalse(page3.hasMore)
        assertEquals("row_120", page3.items.first().id)
        assertEquals("row_21", page3.items.last().id)

        // Verify indexed decision_status filtering & counts
        val sentPage = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.SENT)
        assertEquals(100, sentPage.counts.sent)
        assertEquals(100, sentPage.items.size)
        assertTrue(sentPage.items.all { it.resolvedDecisionStatus == AutoReplyDecisionStatus.SENT })

        val draftsPage = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.DRAFTS)
        assertEquals(100, draftsPage.counts.drafts)
        assertEquals(100, draftsPage.items.size)
        assertTrue(draftsPage.items.all { it.resolvedDecisionStatus == AutoReplyDecisionStatus.HELD_DRAFT })

        val skippedPage = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.SKIPPED)
        assertEquals(100, skippedPage.counts.skipped)
        assertEquals(100, skippedPage.items.size)
        assertTrue(skippedPage.items.all { it.resolvedDecisionStatus == AutoReplyDecisionStatus.SKIPPED })
    }

    @Test
    fun silentAutoRepairAndSingleRetry_recoversFromDroppedIndexesAndTransientSqlFailure() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val now = System.currentTimeMillis()
        for (i in 1..5) {
            db.upsertAutoReplyHistory(
                IncomingChatNotification(
                    key = "repair_$i",
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    senderName = "Rohan $i",
                    messageText = "Ping $i",
                    timestampMs = now + i * 1_000L,
                    hasDirectRemoteReply = true,
                    autoReplied = true,
                    generatedReply = "Busy right now",
                    status = "auto_sent",
                    id = "repair_id_$i"
                )
            )
        }

        // Simulate missing/broken indexes + transient SQLite failure on first read
        val rawDb = db.writableDatabase
        for (idxName in JarvisAutonomousDatabase.HISTORY_INDEX_NAMES) {
            rawDb.execSQL("DROP INDEX IF EXISTS $idxName")
        }
        assertTrue(db.getHistoryIndexNames().none { it in JarvisAutonomousDatabase.HISTORY_INDEX_NAMES })

        db.simulatedHistoryReadFailure = SQLiteException("simulated index read failure")
        db.keepSimulatedFailureAfterRepair = false

        val recoveredPage = JarvisNotificationListenerService.loadAutoReplyHistoryPage(
            context = context,
            limit = 100,
            offset = 0,
            filter = AutoReplyHistoryFilter.ALL
        )
        assertTrue(recoveredPage.recoveredSilently)
        assertEquals(5, recoveredPage.items.size)

        // Confirm all 5 indexes were silently recreated
        val repairedIndexes = db.getHistoryIndexNames()
        for (requiredIndex in JarvisAutonomousDatabase.HISTORY_INDEX_NAMES) {
            assertTrue("Missing repaired index $requiredIndex", repairedIndexes.contains(requiredIndex))
        }
    }

    @Test
    fun isolatedCorruptionRecovery_preservesMemoryBankContactsAndApiKey() {
        // 1. Seed Vault (Memory Bank + Contacts) and SettingsStore (Gemini API Key)
        val vault = JarvisVaultDatabase.getInstance(context)
        vault.clearAllVaultData()
        vault.upsertMemory(
            fact = "User prefers black coffee at 7 AM",
            category = MemoryCategory.PREFERENCES,
            id = "mem_isolation_guard"
        )
        vault.upsertContact(
            ContactRecord(
                id = "contact_isolation_guard",
                name = "Mom",
                phone = "+919876543210"
            )
        )
        val settingsStore = JarvisSettingsStore.getInstance(context)
        val expectedApiKey = "AIzaSyTestIsolatedRecoveryKey987654"
        runBlocking {
            settingsStore.updateAndPersist { it.copy(geminiApiKey = expectedApiKey) }
        }

        // 2. Seed Auto-Reply History and trigger corruption + explicit rebuild index
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.upsertAutoReplyHistory(
            IncomingChatNotification(
                key = "corrupt_1",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Ayan",
                messageText = "Free later?",
                timestampMs = System.currentTimeMillis(),
                hasDirectRemoteReply = true,
                autoReplied = true,
                generatedReply = "Will call you in the evening.",
                status = "auto_sent",
                id = "corrupt_row_1"
            )
        )

        db.simulatedHistoryReadFailure = SQLiteDatabaseCorruptException("simulated index corruption")
        db.keepSimulatedFailureAfterRepair = false

        val recoveredViaQuery = db.getAutoReplyHistoryPage(limit = 100, offset = 0, filter = AutoReplyHistoryFilter.ALL)
        assertTrue(recoveredViaQuery.recoveredSilently)
        assertEquals(1, recoveredViaQuery.items.size)

        val manualRebuild = JarvisNotificationListenerService.rebuildAutoReplyHistoryIndex(context)
        assertTrue(manualRebuild.success)
        assertEquals(1, db.getRecentAutoReplyHistory(50).size)

        // 3. Assert Memory Bank, Contacts, and Gemini API Key are 100% untouched
        val memoriesAfter = vault.getAllMemories()
        assertTrue(memoriesAfter.any { it.id == "mem_isolation_guard" && it.fact.contains("black coffee") })

        val contactsAfter = vault.getAllContacts()
        assertTrue(contactsAfter.any { it.id == "contact_isolation_guard" && it.name == "Mom" })

        assertEquals(expectedApiKey, settingsStore.current.geminiApiKey)
    }

    @Test
    fun msgsTabComposeUi_rendersFilterPillsPaginationAndFallbackRebuildIndexOnlyOnError() {
        val sampleSent = IncomingChatNotification(
            key = "ui_sent",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab",
            messageText = "Kal milte hain?",
            timestampMs = System.currentTimeMillis() - 10_000L,
            hasDirectRemoteReply = true,
            autoReplied = true,
            generatedReply = "Haan shaam ko milte hain",
            status = "auto_sent",
            decisionStatus = AutoReplyDecisionStatus.SENT.wireValue,
            activePersonaStatus = "Driving",
            id = "ui_row_sent"
        )
        val sampleSkipped = IncomingChatNotification(
            key = "ui_skip",
            packageName = "com.instagram.android",
            appLabel = "Instagram",
            senderName = "PromoBot",
            messageText = "Limited offer",
            timestampMs = System.currentTimeMillis() - 5_000L,
            hasDirectRemoteReply = false,
            autoReplied = false,
            status = "skipped",
            decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
            skipReason = "Blocked by per-contact rule",
            id = "ui_row_skip"
        )

        val uiStateHolder = mutableStateOf(
            AutoReplyHistoryUiState(
                items = listOf(sampleSent, sampleSkipped),
                selectedFilter = AutoReplyHistoryFilter.ALL,
                counts = AutoReplyHistoryCounts(total = 120, sent = 60, drafts = 20, skipped = 40),
                totalForFilter = 120,
                hasMore = true,
                isLoading = false,
                errorMessage = null
            )
        )
        var selectedFilterCallback: AutoReplyHistoryFilter? = null
        var loadMoreClicked = false
        var rebuildClicked = false

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                AutonomousCommSheet(
                    config = UserPersonalizationConfig(),
                    incomingChats = uiStateHolder.value.items,
                    onDismiss = {},
                    onUpdateIdentity = { _, _, _ -> },
                    onToggleAutoReply = {},
                    onSetMessagingMode = {},
                    initialSubTabIndex = 1,
                    historyState = uiStateHolder.value,
                    onSelectHistoryFilter = { selectedFilterCallback = it },
                    onLoadMoreHistory = { loadMoreClicked = true },
                    onRebuildHistoryIndex = { rebuildClicked = true }
                )
            }
        }

        composeRule.waitForIdle()
        // Scroll to filter pills row and verify all 4 pills are visible with counts
        composeRule.onNodeWithTag("autonomous_comm_lazy_list")
            .performScrollToNode(hasTestTag("comm_history_filter_row"))
        composeRule.onNodeWithTag("comm_history_filter_all").assertIsDisplayed()
        composeRule.onNodeWithTag("comm_history_filter_sent").assertIsDisplayed()
        composeRule.onNodeWithTag("comm_history_filter_drafts").assertIsDisplayed()
        composeRule.onNodeWithTag("comm_history_filter_skipped").assertIsDisplayed()

        // Error card & Rebuild button must NOT be shown when history loaded cleanly
        composeRule.onNodeWithTag("comm_history_error_card").assertDoesNotExist()
        composeRule.onNodeWithTag("comm_rebuild_history_index_button").assertDoesNotExist()

        // Tapping Sent filter pill triggers callback
        composeRule.onNodeWithTag("comm_history_filter_sent").performClick()
        composeRule.waitForIdle()
        assertEquals(AutoReplyHistoryFilter.SENT, selectedFilterCallback)

        // Scroll to Load more pagination button and verify click callback
        composeRule.onNodeWithTag("autonomous_comm_lazy_list")
            .performScrollToNode(hasTestTag("comm_load_more_history_button"))
        composeRule.onNodeWithTag("comm_load_more_history_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(loadMoreClicked)

        // Switch state to failure (after silent auto-repair + single retry failed) -> Rebuild button appears
        composeRule.runOnIdle {
            uiStateHolder.value = uiStateHolder.value.copy(
                items = emptyList(),
                hasMore = false,
                errorMessage = "Auto-reply history index could not be loaded automatically.",
                diagnosticDetail = "SQLiteException: database disk image is malformed"
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("autonomous_comm_lazy_list")
            .performScrollToNode(hasTestTag("comm_rebuild_history_index_button"))
        composeRule.onNodeWithTag("comm_history_error_card").assertIsDisplayed()
        composeRule.onNodeWithText("Rebuild History Index").assertIsDisplayed()
        composeRule.onNodeWithTag("comm_rebuild_history_index_button").performClick()
        composeRule.waitForIdle()
        assertTrue(rebuildClicked)
    }

    private data class Quad(
        val status: String,
        val decision: String,
        val autoReplied: Boolean,
        val reason: String
    )
}
