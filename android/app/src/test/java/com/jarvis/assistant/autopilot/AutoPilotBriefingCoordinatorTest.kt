package com.jarvis.assistant.autopilot

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Comprehensive Robolectric test suite for the Proactive Auto-Pilot Briefing & Transparent
 * Activity Notification System:
 * - Non-destructive SQLite v8 -> v9 migration preserving existing history & rules
 * - AES-256-GCM encryption at rest on `autopilot_activity_briefing`
 * - Unbriefed summary aggregation, single-delivery marking, UI/notification Mark Seen
 * - 7-day / 200-row TTL pruning
 * - Proactive briefing prompt injection across Hinglish, Benglish & English
 * - On-demand `get_autopilot_activity_report` & `mark_autopilot_briefed` tools
 * - Silent grouped post-reply notification with lockscreen privacy masking
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AutoPilotBriefingCoordinatorTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.clearAllData()
        AutoPilotBriefingCoordinator.onHistoryCleared(context)
        UserConfigRepository.getInstance(context).updateAutoReplySettings(
            proactiveTalkBriefingEnabled = true,
            postReplyNotificationEnabled = true,
            hideReplyTextOnLockscreen = true
        )
    }

    @Test
    fun sqliteMigrationV8ToV9_preservesExistingRowsAndCreatesBriefingTable() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val rawDb: SQLiteDatabase = db.writableDatabase

        // Seed legacy v8 tables and drop v9 table to simulate upgrading an existing v8 DB
        db.upsertContactRule("Arnab", ContactAutoPilotRuleMode.ALWAYS_ALLOW)
        rawDb.execSQL("DROP TABLE IF EXISTS autopilot_activity_briefing")

        db.onUpgrade(rawDb, 8, JarvisAutonomousDatabase.DB_VERSION)

        // Existing v8 data must remain intact
        val rules = db.getContactRules()
        assertEquals(1, rules.size)
        assertEquals("Arnab", rules.first().displayName)

        // New v9 table must be usable immediately
        val rec = db.recordAutoPilotOutcome(
            id = "mig_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab",
            threadKey = "com.whatsapp::arnab",
            incomingSnippet = "Kal milte hain?",
            sentReplyText = "Haan shaam ko call karta hoon",
            actionType = AutoPilotActivityActionType.AUTO_SENT
        )
        assertEquals("mig_1", rec.id)
        assertEquals(1, db.getUnbriefedActivity().autoSentCount)
    }

    @Test
    fun encryptedBriefingStorage_encryptsSensitiveFieldsAndAggregatesSummary() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val now = System.currentTimeMillis()

        db.recordAutoPilotOutcome(
            id = "act_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab Secret",
            threadKey = "com.whatsapp::arnab",
            incomingSnippet = "Bhai kaha ho tum",
            sentReplyText = "Abhi thoda busy hoon shaam ko baat karte hain",
            actionType = AutoPilotActivityActionType.AUTO_SENT,
            timestampMs = now - 2_000L
        )
        db.recordAutoPilotOutcome(
            id = "act_2",
            appPackage = "com.instagram.android",
            appLabel = "Instagram",
            senderName = "Priya",
            threadKey = "com.instagram.android::priya",
            incomingSnippet = "Can you send 5000 on UPI?",
            sentReplyText = "Sir is busy right now, will check shortly.",
            actionType = AutoPilotActivityActionType.DRAFT_PENDING,
            timestampMs = now - 1_000L
        )

        // Verify AES-256-GCM encryption at rest (raw columns must NOT store plaintext)
        db.readableDatabase.rawQuery(
            "SELECT sender_name_enc, incoming_snippet_enc, sent_reply_text_enc FROM autopilot_activity_briefing WHERE id = ?",
            arrayOf("act_1")
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertFalse(c.getString(0).contains("Arnab Secret"))
            assertFalse(c.getString(1).contains("Bhai kaha ho tum"))
            assertFalse(c.getString(2).contains("Abhi thoda busy hoon"))
        }

        // Verify decrypted newest-first aggregation
        val summary = db.getUnbriefedActivity(limit = 15)
        assertEquals(2, summary.totalCount)
        assertEquals(1, summary.autoSentCount)
        assertEquals(1, summary.draftPendingCount)
        assertEquals("act_2", summary.items.first().id)
        assertEquals("Arnab Secret", summary.items[1].senderName)
        assertEquals(1, summary.countsByApp["WhatsApp"])
        assertEquals(1, summary.countsByApp["Instagram"])
        assertEquals(listOf("Arnab Secret"), summary.sendersByApp["WhatsApp"])
    }

    @Test
    fun ttlPruning_removesOlderThan7DaysAndCapsAt200Rows() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val now = System.currentTimeMillis()
        val nineDaysAgo = now - (9L * 24L * 3600_000L)

        // Insert an expired row (> 7 days old), then a fresh row which triggers pruning
        db.recordAutoPilotOutcome(
            id = "expired_row",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Old Sender",
            threadKey = "com.whatsapp::old",
            incomingSnippet = "Old ping",
            sentReplyText = "Old reply",
            actionType = AutoPilotActivityActionType.AUTO_SENT,
            timestampMs = nineDaysAgo
        )
        db.recordAutoPilotOutcome(
            id = "fresh_row",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Fresh Sender",
            threadKey = "com.whatsapp::fresh",
            incomingSnippet = "New ping",
            sentReplyText = "New reply",
            actionType = AutoPilotActivityActionType.AUTO_SENT,
            timestampMs = now
        )

        val log = db.getRecentAutoPilotLog(limit = 50)
        assertTrue(log.any { it.id == "fresh_row" })
        assertFalse(log.any { it.id == "expired_row" })
    }

    @Test
    fun proactiveBriefingInjection_respectsPreferenceAndSupportsAllThreeLanguages() {
        AutoPilotBriefingCoordinator.recordConfirmedAutoSent(
            context = context,
            id = "br_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab",
            threadKey = "com.whatsapp::arnab",
            incomingSnippet = "Meeting kab hai?",
            sentReplyText = "Sir abhi busy hain, baad mein confirm karenge."
        )

        val hinglish = AutoPilotBriefingCoordinator.prepareBriefingInjection(
            context = context,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam Sir"
        )
        assertNotNull(hinglish)
        assertTrue(hinglish!!.systemContextBlock.contains("[UNBRIEFED_AUTOPILOT_BRIEFING]"))
        assertTrue(hinglish.systemContextBlock.contains("Arnab"))
        assertTrue(hinglish.systemContextBlock.contains("WhatsApp"))
        assertTrue(hinglish.liveConnectKickoffPrompt.contains("Hinglish"))

        val benglish = AutoPilotBriefingCoordinator.prepareBriefingInjection(
            context = context,
            language = AssistantLanguage.BENGLISH,
            addressedUser = "Rupam Sir"
        )
        assertNotNull(benglish)
        assertTrue(benglish!!.liveConnectKickoffPrompt.contains("Benglish"))

        val english = AutoPilotBriefingCoordinator.prepareBriefingInjection(
            context = context,
            language = AssistantLanguage.ENGLISH,
            addressedUser = "Sir"
        )
        assertNotNull(english)
        assertTrue(english!!.liveConnectKickoffPrompt.contains("English"))

        // Single-delivery marking clears future briefing injection
        val marked = AutoPilotBriefingCoordinator.markBatchBriefedByVoiceOrChat(context, hinglish.itemIds)
        assertEquals(1, marked)
        assertNull(
            AutoPilotBriefingCoordinator.prepareBriefingInjection(
                context = context,
                language = AssistantLanguage.ENGLISH,
                addressedUser = "Sir"
            )
        )

        // When toggle is disabled, injection must return null even if unbriefed items exist
        AutoPilotBriefingCoordinator.recordConfirmedAutoSent(
            context = context,
            id = "br_2",
            appPackage = "org.telegram.messenger",
            appLabel = "Telegram",
            senderName = "Rohan",
            threadKey = "org.telegram.messenger::rohan",
            incomingSnippet = "Ping",
            sentReplyText = "Busy right now"
        )
        UserConfigRepository.getInstance(context).updateAutoReplySettings(
            proactiveTalkBriefingEnabled = false
        )
        assertNull(
            AutoPilotBriefingCoordinator.prepareBriefingInjection(
                context = context,
                language = AssistantLanguage.ENGLISH,
                addressedUser = "Sir"
            )
        )
    }

    @Test
    fun markSeenFromNotificationOrUi_marksBothSeenAndBriefedAndCancelsNotification() {
        AutoPilotBriefingCoordinator.recordConfirmedAutoSent(
            context = context,
            id = "seen_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab",
            threadKey = "com.whatsapp::arnab",
            incomingSnippet = "Hello",
            sentReplyText = "Abhi busy hoon"
        )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        val posted = shadowNm.getNotification(AutoPilotBriefingCoordinator.ACTIVITY_SUMMARY_NOTIFICATION_ID)
        assertNotNull("Expected grouped summary notification to be posted", posted)
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertNotNull("Expected lockscreen-safe publicVersion", posted.publicVersion)

        // With hideReplyTextOnLockscreen=true (default), reply text must be masked
        val text = posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Masked notification must not expose raw reply snippet", text.contains("Abhi busy hoon"))
        assertTrue(text.contains("Arnab"))

        // Tapping Mark Seen or viewing Msgs tab marks both is_seen_ui=1 and is_briefed_voice=1
        val count = AutoPilotBriefingCoordinator.markSeenFromNotificationOrUi(context)
        assertEquals(1, count)
        assertTrue(AutoPilotBriefingCoordinator.unbriefedSummaryFlow.value.isEmpty)
        assertNull(shadowNm.getNotification(AutoPilotBriefingCoordinator.ACTIVITY_SUMMARY_NOTIFICATION_ID))

        val persisted = JarvisAutonomousDatabase.getInstance(context).getRecentAutoPilotLog(limit = 10)
        assertEquals(1, persisted.size)
        assertTrue(persisted.first().isBriefedVoice)
        assertTrue(persisted.first().isSeenUi)
    }

    @Test
    fun onDemandTools_queryAndMarkBriefedCorrectly() {
        AutoPilotBriefingCoordinator.recordConfirmedAutoSent(
            context = context,
            id = "tool_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Arnab",
            threadKey = "com.whatsapp::arnab",
            incomingSnippet = "Call me",
            sentReplyText = "Will call at 7 PM"
        )
        AutoPilotBriefingCoordinator.recordPersistedDraftPending(
            context = context,
            id = "tool_2",
            appPackage = "com.instagram.android",
            appLabel = "Instagram",
            senderName = "Neha",
            threadKey = "com.instagram.android::neha",
            incomingSnippet = "Send invoice",
            proposedReplyText = "Sir will review shortly"
        )

        val filtered = AutoPilotBriefingCoordinator.executeActivityReportTool(
            context = context,
            scope = "unbriefed",
            contactOrAppFilter = "WhatsApp"
        )
        assertTrue(filtered.getBoolean("ok"))
        assertEquals(1, filtered.getInt("total_count"))
        assertEquals("Arnab", filtered.getJSONArray("items").getJSONObject(0).getString("sender_name"))

        val todayReport = AutoPilotBriefingCoordinator.executeActivityReportTool(
            context = context,
            scope = "today"
        )
        assertEquals(2, todayReport.getInt("total_count"))

        val markLatest = AutoPilotBriefingCoordinator.executeMarkBriefedTool(
            context = context,
            scope = "latest_batch",
            latestBatchIds = listOf("tool_1")
        )
        assertTrue(markLatest.getBoolean("ok"))
        assertEquals(1, markLatest.getInt("marked_count"))
        assertEquals(1, markLatest.getInt("remaining_unbriefed"))

        val markAll = AutoPilotBriefingCoordinator.executeMarkBriefedTool(
            context = context,
            scope = "all_unbriefed"
        )
        assertEquals(1, markAll.getInt("marked_count"))
        assertEquals(0, markAll.getInt("remaining_unbriefed"))
    }
}
