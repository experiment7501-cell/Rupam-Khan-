package com.jarvis.assistant.autoreply

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.macro.MacroExecutionLock
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommitmentProactiveVoiceReminderTest {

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
        CommitmentExtractor.clearForTesting()
        CommitmentReminderScheduler.clearForTesting()
        UrgencyClassifier.clearForTesting()
        AutoReplyGuardrailEngine.clearForTesting()
        DeviceSensorContextSampler.clearForTesting()
        MacroExecutionLock.resetForTesting()
        JarvisNotificationListenerService.clearAllCaches()
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        db.simulatedHistoryReadFailure = null
        db.keepSimulatedFailureAfterRepair = false
        db.clearAllData()
        JarvisVaultDatabase.getInstance(appCtx).clearAllVaultData()
        runBlocking {
            JarvisSettingsStore.getInstance(appCtx).resetToDefaults()
            UserConfigRepository.getInstance(appCtx).resetToDefaults()
        }
    }

    private fun fixedClockAt(hour24: Int, minute: Int = 0): Pair<Clock, ZonedDateTime> {
        val zone = ZoneId.systemDefault()
        val zdt = ZonedDateTime.of(LocalDate.of(2026, 6, 15), LocalTime.of(hour24, minute), zone)
        return Clock.fixed(zdt.toInstant(), zone) to zdt
    }

    @Test
    fun encryptedDatabaseMigration_v13ToV14_preservesLegacyRowsAndAddsSchedulingSchema() {
        val dbHelper = JarvisAutonomousDatabase.getInstance(context)
        val rawDb = SQLiteDatabase.create(null)
        try {
            // Build legacy v13 schema for pending_follow_ups (without v14 columns)
            rawDb.execSQL(
                """
                CREATE TABLE pending_follow_ups (
                    id TEXT PRIMARY KEY,
                    sender_name_enc TEXT NOT NULL,
                    sender_key TEXT NOT NULL,
                    app_package TEXT NOT NULL,
                    app_label TEXT NOT NULL,
                    summary_enc TEXT NOT NULL,
                    due_hint_enc TEXT NOT NULL DEFAULT '',
                    urgency TEXT NOT NULL DEFAULT 'normal',
                    created_at_ms INTEGER NOT NULL,
                    resolved INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            rawDb.insert(
                "pending_follow_ups",
                null,
                ContentValues().apply {
                    put("id", "legacy_open_1")
                    put("sender_name_enc", "Rahul")
                    put("sender_key", "rahul")
                    put("app_package", "com.whatsapp")
                    put("app_label", "WhatsApp")
                    put("summary_enc", "Call Rahul back")
                    put("due_hint_enc", "5pm")
                    put("urgency", "normal")
                    put("created_at_ms", 1_700_000_000_000L)
                    put("resolved", 0)
                }
            )
            rawDb.insert(
                "pending_follow_ups",
                null,
                ContentValues().apply {
                    put("id", "legacy_done_2")
                    put("sender_name_enc", "Mom")
                    put("sender_key", "mom")
                    put("app_package", "com.whatsapp")
                    put("app_label", "WhatsApp")
                    put("summary_enc", "Pick up groceries")
                    put("due_hint_enc", "")
                    put("urgency", "normal")
                    put("created_at_ms", 1_700_000_005_000L)
                    put("resolved", 1)
                }
            )

            // Execute non-destructive upgrade v13 -> v14
            dbHelper.onUpgrade(rawDb, 13, JarvisAutonomousDatabase.DB_VERSION)

            // Verify all v14 columns exist
            val columns = mutableSetOf<String>()
            rawDb.rawQuery("PRAGMA table_info(pending_follow_ups)", null).use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) columns.add(c.getString(idx))
            }
            assertTrue(columns.containsAll(
                listOf(
                    "source_message_id",
                    "source_origin",
                    "timing_type",
                    "trigger_at_millis",
                    "reminder_status",
                    "snooze_count",
                    "intent_fingerprint"
                )
            ))

            // Verify legacy rows preserved and resolved row backfilled to RESOLVED
            rawDb.rawQuery(
                "SELECT id, resolved, timing_type, reminder_status FROM pending_follow_ups ORDER BY id ASC",
                null
            ).use { c ->
                assertEquals(2, c.count)
                assertTrue(c.moveToFirst())
                assertEquals("legacy_done_2", c.getString(0))
                assertEquals(1, c.getInt(1))
                assertEquals("UNTIMED", c.getString(2))
                assertEquals("RESOLVED", c.getString(3))

                assertTrue(c.moveToNext())
                assertEquals("legacy_open_1", c.getString(0))
                assertEquals(0, c.getInt(1))
                assertEquals("UNTIMED", c.getString(2))
                assertEquals("PENDING", c.getString(3))
            }

            // Verify scheduling index created
            val indexes = mutableSetOf<String>()
            rawDb.rawQuery("PRAGMA index_list(pending_follow_ups)", null).use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) indexes.add(c.getString(idx))
            }
            assertTrue(indexes.contains(JarvisAutonomousDatabase.IDX_FOLLOW_UPS_SCHEDULE))
        } finally {
            rawDb.close()
        }
    }

    @Test
    fun multilingualTimeParser_resolvesEnHinglishHindiBengaliAndNeverSchedulesUntimed() {
        // Fixed local clock at 3:00 PM (15:00) on 2026-06-15
        val (clock, baseZdt) = fixedClockAt(15, 0)
        val zone = baseZdt.zone

        // 1. "in 15 mins" -> 3:15 PM today
        val in15 = CommitmentExtractor.parseScheduledTime("Call me in 15 mins", clock)
        assertNotNull(in15)
        assertEquals(baseZdt.plusMinutes(15).toInstant().toEpochMilli(), in15!!.triggerAtMillis)

        // 2. "5 baje" at 3:00 PM -> smart AM/PM inference resolves to 5:00 PM today (never past!)
        val fiveBaje = CommitmentExtractor.parseScheduledTime("Bhai 5 baje call karna", clock)
        assertNotNull(fiveBaje)
        val expected5Pm = ZonedDateTime.of(baseZdt.toLocalDate(), LocalTime.of(17, 0), zone).toInstant().toEpochMilli()
        assertEquals(expected5Pm, fiveBaje!!.triggerAtMillis)

        // 3. "kal subah 9 baje" -> 9:00 AM tomorrow
        val kalSubah9 = CommitmentExtractor.parseScheduledTime("Kal subah 9 baje report bhej dena", clock)
        assertNotNull(kalSubah9)
        val expectedTomorrow9Am = ZonedDateTime.of(baseZdt.toLocalDate().plusDays(1), LocalTime.of(9, 0), zone)
            .toInstant().toEpochMilli()
        assertEquals(expectedTomorrow9Am, kalSubah9!!.triggerAtMillis)

        // 4. Bengali/Benglish "sondhe 7 tay" -> 7:00 PM today
        val sondhe7 = CommitmentExtractor.parseScheduledTime("Sondhe 7 tay phone koro", clock)
        assertNotNull(sondhe7)
        val expected7Pm = ZonedDateTime.of(baseZdt.toLocalDate(), LocalTime.of(19, 0), zone).toInstant().toEpochMilli()
        assertEquals(expected7Pm, sondhe7!!.triggerAtMillis)

        // 5. Benglish relative "10 min pore" -> 3:10 PM today
        val tenMinPore = CommitmentExtractor.parseScheduledTime("10 min pore call korchi", clock)
        assertNotNull(tenMinPore)
        assertEquals(baseZdt.plusMinutes(10).toInstant().toEpochMilli(), tenMinPore!!.triggerAtMillis)

        // 6. Vague phrases MUST remain UNTIMED with triggerAtMillis == null and ZERO OS alarm!
        val vagueSamples = listOf(
            "Call me later",
            "Baad mein baat karte hain",
            "Pore kotha bolbo, call back later"
        )
        val db = JarvisAutonomousDatabase.getInstance(context)
        for (sample in vagueSamples) {
            val extracted = CommitmentExtractor.extract(
                senderName = "Ananya",
                incomingMessage = sample,
                urgencyLevel = MessageUrgencyLevel.NORMAL,
                clock = clock
            )
            assertNotNull("Commitment should still be extracted for '$sample'", extracted)
            assertEquals(CommitmentTimingType.UNTIMED, extracted!!.timingType)
            assertNull("Vague '$sample' must NEVER invent a fake trigger timestamp", extracted.triggerAtMillis)

            val saved = db.upsertPendingFollowUp("Ananya", "com.whatsapp", "WhatsApp", extracted)
            val outcome = CommitmentReminderScheduler.scheduleFollowUp(context, saved, nowMs = baseZdt.toInstant().toEpochMilli())
            assertEquals(CommitmentScheduleOutcome.SKIPPED_UNTIMED, outcome)
        }
    }

    @Test
    fun dualSourceExtraction_deduplicatesIncomingAndJarvisReply_andHandlesRescheduleAndCancel() {
        val (clock, baseZdt) = fixedClockAt(14, 0)
        val nowMs = baseZdt.toInstant().toEpochMilli()
        val db = JarvisAutonomousDatabase.getInstance(context)

        // Step 1: Incoming vague request ("Call me later") -> UNTIMED
        val incomingOnly = CommitmentExtractor.extractFromConversationTurn(
            senderName = "Rahul",
            incomingMessage = "Call me back later when free",
            jarvisReplyText = "",
            urgencyLevel = MessageUrgencyLevel.NORMAL,
            clock = clock
        )!!
        val res1 = db.applyExtractedCommitment(
            senderName = "Rahul",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = incomingOnly,
            createdAtMs = nowMs,
            sourceMessageId = "msg_turn_1"
        )
        assertNotNull(res1.followUp)
        assertEquals(CommitmentTimingType.UNTIMED, res1.followUp!!.timingType)

        // Step 2: JARVIS replies with concrete time ("I'll have Rupam call you in 20 mins") -> merges into SAME row & upgrades to TIMED!
        val turnMerged = CommitmentExtractor.extractFromConversationTurn(
            senderName = "Rahul",
            incomingMessage = "Call me back later when free",
            jarvisReplyText = "Rahul, Rupam Sir is busy right now — he'll call you back in 20 mins.",
            urgencyLevel = MessageUrgencyLevel.NORMAL,
            clock = clock
        )!!
        val res2 = db.applyExtractedCommitment(
            senderName = "Rahul",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = turnMerged,
            createdAtMs = nowMs + 4_000L,
            sourceMessageId = "msg_turn_1"
        )
        assertTrue(res2.mergedIntoExisting)
        assertEquals(res1.followUp!!.id, res2.followUp!!.id)
        assertEquals(CommitmentTimingType.TIMED, res2.followUp!!.timingType)
        assertEquals("both", res2.followUp!!.sourceOrigin)
        assertEquals("msg_turn_1", res2.followUp!!.sourceMessageId)
        assertEquals(1, db.getPendingFollowUps().size)

        // Step 3: Live reschedule ("Actually make it 7pm instead") -> mutates existing row, no duplicates
        val reschedule = CommitmentExtractor.extract(
            senderName = "Rahul",
            incomingMessage = "Actually reschedule, make it 7pm instead",
            urgencyLevel = MessageUrgencyLevel.NORMAL,
            clock = clock
        )!!
        assertEquals(CommitmentMutationAction.RESCHEDULE, reschedule.mutationAction)
        val res3 = db.applyExtractedCommitment(
            senderName = "Rahul",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = reschedule,
            createdAtMs = nowMs + 60_000L,
            sourceMessageId = "msg_turn_2"
        )
        assertTrue(res3.mergedIntoExisting)
        assertEquals(res1.followUp!!.id, res3.followUp!!.id)
        assertEquals(1, db.getPendingFollowUps().size)
        val expected7Pm = ZonedDateTime.of(baseZdt.toLocalDate(), LocalTime.of(19, 0), baseZdt.zone).toInstant().toEpochMilli()
        assertEquals(expected7Pm, res3.followUp!!.triggerAtMillis)

        // Step 4: Live cancel ("Never mind, cancel the call") -> marks CANCELLED & returns cancelled ID
        val cancel = CommitmentExtractor.extract(
            senderName = "Rahul",
            incomingMessage = "Never mind, cancel the call",
            urgencyLevel = MessageUrgencyLevel.NORMAL,
            clock = clock
        )!!
        assertEquals(CommitmentMutationAction.CANCEL, cancel.mutationAction)
        val res4 = db.applyExtractedCommitment(
            senderName = "Rahul",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = cancel,
            createdAtMs = nowMs + 120_000L
        )
        assertEquals(listOf(res1.followUp!!.id), res4.cancelledIds)
        assertTrue(db.getPendingFollowUps().isEmpty())
    }

    @Test
    fun prioritySpeechArbiter_enforcesHierarchyAudioSilenceLockscreenPrivacyAndTtsSanitization() {
        val followUp = PendingFollowUp(
            id = "fu_arbiter_1",
            senderName = "❖PRavat❖ 🔥",
            senderKey = "pravat",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            summary = "Send project deck https://example.com/deck 🔥",
            dueHint = "5:00 PM",
            createdAtMs = 1_700_000_000_000L,
            timingType = CommitmentTimingType.TIMED,
            triggerAtMillis = 1_700_003_600_000L
        )

        // Priority 1: Emergency alert preempts
        val dEmergency = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(isEmergencyAlertActive = true),
            userTitle = "Rupam Sir"
        )
        assertTrue(dEmergency is SpeechArbiterDecision.Defer)
        assertEquals("emergency_alert_active", (dEmergency as SpeechArbiterDecision.Defer).reason)

        // Priority 2a: Active phone/VoIP call defers
        val dCall = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(isPhoneOrVoipCallActive = true),
            userTitle = "Rupam Sir"
        )
        assertTrue(dCall is SpeechArbiterDecision.Defer)
        assertEquals("active_phone_or_voip_call", (dCall as SpeechArbiterDecision.Defer).reason)

        // Priority 2b: Active JARVIS Voice Session defers
        val dVoice = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(isJarvisVoiceSessionActive = true),
            userTitle = "Rupam Sir"
        )
        assertTrue(dVoice is SpeechArbiterDecision.Defer)

        // Priority 2c: Phase 2 MacroExecutionLock defers
        val dMacro = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(isMacroExecutionLockActive = true),
            userTitle = "Rupam Sir"
        )
        assertTrue(dMacro is SpeechArbiterDecision.Defer)

        // Quiet Hours / DND / Silent -> SilentNotificationOnly without override/headset
        val dQuiet = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(isQuietHoursActive = true, isSystemDndActive = true),
            userTitle = "Rupam Sir"
        )
        assertTrue(dQuiet is SpeechArbiterDecision.SilentNotificationOnly)

        // Voice Override Mode or Private Headset permits audio even during Silent/Quiet Hours
        val dOverride = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(
                isQuietHoursActive = true,
                isDeviceSilentOrVibrate = true,
                isVoiceOverrideModeActive = true
            ),
            userTitle = "Rupam Sir"
        )
        assertTrue(dOverride is SpeechArbiterDecision.SpeakFull)

        // Lockscreen Privacy Guard: never leak sender name or summary when locked without private headset
        val dPrivacy = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(
                hideReplyTextOnLockscreen = true,
                isDeviceLocked = true,
                isPrivateHeadsetConnected = false
            ),
            userTitle = "Rupam Sir"
        )
        assertTrue(dPrivacy is SpeechArbiterDecision.SpeakPrivacySafe)
        val privacyText = (dPrivacy as SpeechArbiterDecision.SpeakPrivacySafe).spokenText
        assertFalse(privacyText.contains("PRavat", ignoreCase = true))
        assertFalse(privacyText.contains("project deck", ignoreCase = true))

        // Normal SpeakFull uses SenderNameSanitizer & strips fancy symbols / URLs
        val dFull = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = ArbiterEnvironmentSnapshot(),
            userTitle = "Rupam Sir"
        )
        assertTrue(dFull is SpeechArbiterDecision.SpeakFull)
        val fullText = (dFull as SpeechArbiterDecision.SpeakFull).spokenText
        assertTrue(fullText.contains("PRavat", ignoreCase = true))
        assertFalse(fullText.contains("❖"))
        assertFalse(fullText.contains("https://"))
    }

    @Test
    fun antiSpamCatchUp_handlesSingleConsolidatedAndStaleOverdueSilently() {
        val nowMs = 1_700_010_000_000L
        val recent1 = PendingFollowUp(
            id = "c1", senderName = "Rahul", senderKey = "rahul",
            appPackage = "com.whatsapp", appLabel = "WhatsApp",
            summary = "Call Rahul", createdAtMs = nowMs - 20L * 60_000L,
            timingType = CommitmentTimingType.TIMED, triggerAtMillis = nowMs - 10L * 60_000L
        )
        val recent2 = PendingFollowUp(
            id = "c2", senderName = "❖PRavat❖", senderKey = "pravat",
            appPackage = "com.whatsapp", appLabel = "WhatsApp",
            summary = "Send slides", createdAtMs = nowMs - 25L * 60_000L,
            timingType = CommitmentTimingType.TIMED, triggerAtMillis = nowMs - 5L * 60_000L
        )
        val stale3HoursAgo = PendingFollowUp(
            id = "c3", senderName = "OldBoss", senderKey = "oldboss",
            appPackage = "com.whatsapp", appLabel = "WhatsApp",
            summary = "Send morning report", createdAtMs = nowMs - 4L * 3600_000L,
            timingType = CommitmentTimingType.TIMED, triggerAtMillis = nowMs - 3L * 3600_000L
        )

        // 1 recent + 1 stale -> SpeakSingle for recent, silently mark stale OVERDUE
        val singleEval = CommitmentSpeechArbiter.evaluateCatchUp(
            items = listOf(recent1, stale3HoursAgo),
            nowMs = nowMs,
            userTitle = "Rupam Sir"
        )
        assertEquals(listOf("c3"), singleEval.staleToMarkOverdue.map { it.id })
        assertTrue(singleEval.action is CatchUpAction.SpeakSingle)
        assertEquals("c1", (singleEval.action as CatchUpAction.SpeakSingle).item.id)

        // 2+ recent + 1 stale -> Single consolidated summary speech (zero spam!)
        val multiEval = CommitmentSpeechArbiter.evaluateCatchUp(
            items = listOf(recent1, recent2, stale3HoursAgo),
            nowMs = nowMs,
            userTitle = "Rupam Sir"
        )
        assertEquals(listOf("c3"), multiEval.staleToMarkOverdue.map { it.id })
        assertTrue(multiEval.action is CatchUpAction.SpeakConsolidatedSummary)
        val summary = (multiEval.action as CatchUpAction.SpeakConsolidatedSummary).spokenSummary
        assertTrue(summary.contains("2 pending follow-ups"))
        assertTrue(summary.contains("Rahul"))
        assertTrue(summary.contains("PRavat"))
        assertFalse(summary.contains("❖"))
    }

    @Test
    fun exactAlarmRevokedFallback_andPhase4RepositorySelectorsWorkCleanly() {
        CommitmentReminderScheduler.skipWorkManagerForTesting = true
        CommitmentReminderScheduler.skipPlaybackLaunchForTesting = true

        val db = JarvisAutonomousDatabase.getInstance(context)
        val nowMs = 1_700_050_000_000L

        val upcoming = db.upsertPendingFollowUp(
            senderName = "Rahul",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = ExtractedCommitment(
                summary = "Call Rahul about deployment",
                dueHint = "5:00 PM",
                timingType = CommitmentTimingType.TIMED,
                triggerAtMillis = nowMs + 30L * 60_000L,
                intentFingerprint = "rahul:call:1"
            ),
            createdAtMs = nowMs,
            id = "fu_upcoming"
        )
        val overdue = db.upsertPendingFollowUp(
            senderName = "Ananya",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = ExtractedCommitment(
                summary = "Reply to Ananya",
                dueHint = "2:00 PM",
                timingType = CommitmentTimingType.TIMED,
                triggerAtMillis = nowMs - 3L * 3600_000L,
                intentFingerprint = "ananya:reply:1"
            ),
            createdAtMs = nowMs - 4L * 3600_000L,
            id = "fu_overdue"
        )
        val untimed = db.upsertPendingFollowUp(
            senderName = "Mom",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = ExtractedCommitment(
                summary = "Call Mom later",
                dueHint = "",
                timingType = CommitmentTimingType.UNTIMED,
                triggerAtMillis = null,
                intentFingerprint = "mom:call:untimed"
            ),
            createdAtMs = nowMs,
            id = "fu_untimed"
        )

        // Exact alarm denied / SecurityException -> zero crash, graceful inexact fallback
        CommitmentReminderScheduler.exactAlarmAllowedOverrideForTesting = true
        CommitmentReminderScheduler.forceSecurityExceptionForTesting = true
        val secFallback = CommitmentReminderScheduler.scheduleFollowUp(context, upcoming, nowMs = nowMs)
        assertEquals(CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER, secFallback)

        CommitmentReminderScheduler.forceSecurityExceptionForTesting = false
        CommitmentReminderScheduler.exactAlarmAllowedOverrideForTesting = false
        val deniedFallback = CommitmentReminderScheduler.scheduleFollowUp(context, upcoming, nowMs = nowMs)
        assertEquals(CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER, deniedFallback)

        // Phase 4 Repository Selectors
        assertEquals(listOf(upcoming.id), db.getUpcomingTimedCommitments(nowMs).map { it.id })
        assertEquals(listOf(overdue.id), db.getOverdueCommitments(nowMs).map { it.id })
        assertEquals(listOf(untimed.id), db.getUntimedCommitments().map { it.id })

        // Snooze +10m increments snoozeCount and sets SNOOZED
        val snoozed = db.snoozeCommitment(upcoming.id, CommitmentReminderScheduler.SNOOZE_10M_MS, nowMs)
        assertNotNull(snoozed)
        assertEquals(1, snoozed!!.snoozeCount)
        assertEquals(CommitmentReminderStatus.SNOOZED, snoozed.reminderStatus)
        assertEquals(nowMs + CommitmentReminderScheduler.SNOOZE_10M_MS, snoozed.triggerAtMillis)

        // Quick-picker upgrade of UNTIMED -> TIMED
        val upgraded = db.updateCommitmentSchedule(untimed.id, nowMs + 15L * 60_000L, "In 15m")
        assertNotNull(upgraded)
        assertEquals(CommitmentTimingType.TIMED, upgraded!!.timingType)
        assertTrue(db.getUntimedCommitments().isEmpty())

        // Resolve clears commitment cleanly
        assertEquals(1, db.resolveCommitment(upcoming.id))
        assertEquals(CommitmentReminderStatus.RESOLVED, db.getPendingFollowUpById(upcoming.id)?.reminderStatus)
        assertTrue(db.getPendingFollowUpById(upcoming.id)?.resolved == true)

        // Reconciliation silently transitions stale >2h overdue commitment
        val report = CommitmentReminderScheduler.rescheduleAllActiveCommitments(context, nowMs = nowMs)
        assertEquals(1, report.markedOverdueSilentlyCount)
        assertEquals(CommitmentReminderStatus.OVERDUE, db.getPendingFollowUpById(overdue.id)?.reminderStatus)
    }
}
