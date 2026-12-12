package com.jarvis.assistant.reminders

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderEndConditionType
import com.jarvis.assistant.data.ReminderIntervalUnit
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import com.jarvis.assistant.data.ReminderRepeatMode
import com.jarvis.assistant.data.ReminderSpokenMode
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
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemindersEngineAndMigrationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = null
    }

    @After
    fun tearDown() {
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = null
        ReminderVoiceCacheManager.cacheDir(context).listFiles()?.forEach { it.delete() }
    }

    // ── 1. Non-Destructive Vault v7 -> v8 Migration ────────────────────────

    @Test
    fun databaseV7ToV8Migration_preservesRemindersAndCleansLegacyAlarmTimerPrefixes() {
        val dbFile = File(context.cacheDir, "test_v7_migration_${System.nanoTime()}.db")
        try {
            val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            db.execSQL(
                """
                CREATE TABLE reminders (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    due_at_ms INTEGER,
                    completed INTEGER NOT NULL DEFAULT 0,
                    notes TEXT NOT NULL DEFAULT '',
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            val sampleDue = ZonedDateTime.of(2026, 12, 20, 8, 30, 0, 0, ZoneId.of("UTC"))
                .toInstant().toEpochMilli()

            db.insert("reminders", null, ContentValues().apply {
                put("id", "rem_legacy_alarm")
                put("title", "Morning workout")
                put("due_at_ms", sampleDue)
                put("completed", 0)
                put("notes", "Alarm · Urgent · Daily — Stretch before jogging")
                put("created_at_ms", sampleDue - 10_000L)
            })
            db.insert("reminders", null, ContentValues().apply {
                put("id", "rem_legacy_timer")
                put("title", "Check pasta")
                put("due_at_ms", sampleDue + 60_000L)
                put("completed", 0)
                put("notes", "Timer — Turn off stove")
                put("created_at_ms", sampleDue - 5_000L)
            })
            db.insert("reminders", null, ContentValues().apply {
                put("id", "rem_legacy_plain")
                put("title", "Pay rent")
                put("due_at_ms", sampleDue + 120_000L)
                put("completed", 1)
                put("notes", "Bank transfer")
                put("created_at_ms", sampleDue - 1_000L)
            })

            val helper = JarvisVaultDatabase.getInstance(context)
            // Execute real v7 -> v8 upgrade path directly on our v7 SQLite database
            helper.onUpgrade(db, 7, 8)

            // Verify all 3 user rows survived intact with structured v8 columns migrated cleanly
            db.rawQuery(
                "SELECT id, title, notes, repeat_mode, priority, spoken_mode, local_date, local_time FROM reminders ORDER BY id ASC",
                null
            ).use { c ->
                assertEquals(3, c.count)

                assertTrue(c.moveToFirst())
                assertEquals("rem_legacy_alarm", c.getString(0))
                assertEquals("Morning workout", c.getString(1))
                assertEquals("Stretch before jogging", c.getString(2))
                assertEquals(ReminderRepeatMode.DAILY.wireValue, c.getString(3))
                assertEquals(ReminderPriority.URGENT.wireValue, c.getString(4))
                assertEquals(ReminderSpokenMode.SMART_QUIET.wireValue, c.getString(5))
                assertTrue(c.getString(6).matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
                assertTrue(c.getString(7).matches(Regex("\\d{2}:\\d{2}")))

                assertTrue(c.moveToNext())
                assertEquals("rem_legacy_plain", c.getString(0))
                assertEquals("Bank transfer", c.getString(2))

                assertTrue(c.moveToNext())
                assertEquals("rem_legacy_timer", c.getString(0))
                assertEquals("Turn off stove", c.getString(2))
                assertFalse(c.getString(2).contains("Timer", ignoreCase = true))
            }
            db.close()
        } finally {
            dbFile.delete()
        }
    }

    // ── 2. Recurrence Engine: Daily, Custom Weekdays, Monthly Clamping, Custom Intervals, End Conditions ──

    @Test
    fun recurrenceEngine_computesWeeklyCustomDaysMonthlyClampingAndIntervalsAccurately() {
        val utc = ZoneId.of("UTC")

        // Weekly custom: Mon/Wed/Fri starting Monday 2026-12-14 09:00 -> next is Wed 2026-12-16 09:00
        val monWedFriMask = ReminderRecurrenceEngine.dayOfWeeksToMask(
            listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
        )
        val mondayFiredMs = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val weeklyItem = ReminderItem(
            id = "rem_wk",
            title = "Standup",
            dueAtMs = mondayFiredMs,
            localDate = "2026-12-14",
            localTime = "09:00",
            zoneId = "UTC",
            repeatMode = ReminderRepeatMode.WEEKLY_CUSTOM,
            weekdayMask = monWedFriMask
        )
        val nextWed = ReminderRecurrenceEngine.computeNextOccurrenceAfter(weeklyItem, mondayFiredMs, utc)
        assertNotNull(nextWed)
        assertEquals("2026-12-16", nextWed!!.localDateIso)
        assertEquals("09:00", nextWed.localTime24)

        // Monthly 31st -> non-leap Feb 28 (2026) and leap Feb 29 (2028)
        assertEquals(LocalDate.of(2026, 2, 28), ReminderRecurrenceEngine.addMonthsClamped(LocalDate.of(2026, 1, 31), 1))
        assertEquals(LocalDate.of(2028, 2, 29), ReminderRecurrenceEngine.addMonthsClamped(LocalDate.of(2028, 1, 31), 1))

        val jan31Ms = ZonedDateTime.of(2026, 1, 31, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val monthlyItem = ReminderItem(
            id = "rem_mo",
            title = "Monthly bill",
            dueAtMs = jan31Ms,
            localDate = "2026-01-31",
            localTime = "10:00",
            zoneId = "UTC",
            repeatMode = ReminderRepeatMode.MONTHLY
        )
        val nextFeb = ReminderRecurrenceEngine.computeNextOccurrenceAfter(monthlyItem, jan31Ms, utc)
        assertNotNull(nextFeb)
        assertEquals("2026-02-28", nextFeb!!.localDateIso)

        // Custom Interval: Every 3 hours
        val intervalItem = ReminderItem(
            id = "rem_int",
            title = "Hydrate",
            dueAtMs = mondayFiredMs,
            localDate = "2026-12-14",
            localTime = "09:00",
            zoneId = "UTC",
            repeatMode = ReminderRepeatMode.CUSTOM_INTERVAL,
            customIntervalValue = 3,
            customIntervalUnit = ReminderIntervalUnit.HOURS
        )
        val next3h = ReminderRecurrenceEngine.computeNextOccurrenceAfter(intervalItem, mondayFiredMs, utc)
        assertNotNull(next3h)
        assertEquals("12:00", next3h!!.localTime24)

        // End condition: AFTER_OCCURRENCES stops when limit reached
        val limitedItem = weeklyItem.copy(
            endConditionType = ReminderEndConditionType.AFTER_OCCURRENCES,
            maxOccurrences = 2,
            occurrencesFired = 1
        )
        assertNull(
            ReminderRecurrenceEngine.computeNextOccurrenceAfter(
                limitedItem,
                mondayFiredMs,
                utc,
                occurrencesAfterCurrentFire = 2
            )
        )

        // End condition: UNTIL_DATE stops after endDateIso
        val untilItem = weeklyItem.copy(
            endConditionType = ReminderEndConditionType.UNTIL_DATE,
            endDateIso = "2026-12-15"
        )
        assertNull(ReminderRecurrenceEngine.computeNextOccurrenceAfter(untilItem, mondayFiredMs, utc))
    }

    @Test
    fun recurrenceEngine_handlesTimeZoneTravelAndOverdueRecoveryCorrectly() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val nyc = ZoneId.of("America/New_York")
        val origDue = ZonedDateTime.of(2026, 12, 20, 8, 0, 0, 0, kolkata).toInstant().toEpochMilli()
        val item = ReminderItem(
            id = "rem_tz",
            title = "Morning vitamins",
            dueAtMs = origDue,
            localDate = "2026-12-20",
            localTime = "08:00",
            zoneId = kolkata.id,
            repeatMode = ReminderRepeatMode.DAILY
        )

        // Wall-clock 08:00 must stay 08:00 in America/New_York
        val shifted = ReminderRecurrenceEngine.recalculateForTimeZoneChange(item, nyc)
        assertEquals(nyc.id, shifted.zoneId)
        val expectedNycEpoch = ZonedDateTime.of(2026, 12, 20, 8, 0, 0, 0, nyc).toInstant().toEpochMilli()
        assertEquals(expectedNycEpoch, shifted.dueAtMs)

        // Overdue > 15m repeating -> AdvanceMissedRepeating with strictly future next trigger
        val now2HoursLate = origDue + 2L * 60L * 60_000L
        val repeatDecision = ReminderRecurrenceEngine.classifyOverdueOnRecovery(item, now2HoursLate, kolkata)
        assertTrue(repeatDecision is ReminderRecurrenceEngine.OverdueRecoveryDecision.AdvanceMissedRepeating)
        val advanced = repeatDecision as ReminderRecurrenceEngine.OverdueRecoveryDecision.AdvanceMissedRepeating
        assertEquals("2026-12-21", advanced.nextOccurrence.localDateIso)
        assertTrue(advanced.nextOccurrence.triggerEpochMs > now2HoursLate)

        // Overdue > 15m one-time -> MarkMissedOneTime
        val oneTimeDecision = ReminderRecurrenceEngine.classifyOverdueOnRecovery(
            item.copy(repeatMode = ReminderRepeatMode.ONE_TIME),
            now2HoursLate,
            kolkata
        )
        assertTrue(oneTimeDecision is ReminderRecurrenceEngine.OverdueRecoveryDecision.MarkMissedOneTime)

        // Overdue 5m (within 15m grace) -> FireImmediately
        val graceDecision = ReminderRecurrenceEngine.classifyOverdueOnRecovery(
            item.copy(repeatMode = ReminderRepeatMode.ONE_TIME),
            origDue + 5L * 60_000L,
            kolkata
        )
        assertTrue(graceDecision is ReminderRecurrenceEngine.OverdueRecoveryDecision.FireImmediately)
    }

    // ── 3. 3-Tier Spoken Playback, FIFO Queue, Call/DND Protection & Atomic Deduplication ──

    @Test
    fun spokenEngine_enforcesTier1CacheTier2LiveTier3EmergencyTtsCallAndDndPolicies() = runBlocking {
        val fakeWav = ByteArray(2048) { idx -> if (idx < 4) "RIFF"[idx].code.toByte() else 0x2A }
        val synthCalls = AtomicInteger(0)

        val reminder = ReminderItem(
            id = "rem_voice_1",
            title = "Take evening medicine",
            notes = "After dinner",
            spokenMode = ReminderSpokenMode.SMART_QUIET
        )

        // Pre-populate valid Tier 1 cache
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? {
                synthCalls.incrementAndGet()
                return fakeWav
            }
        }
        val cached = ReminderVoiceCacheManager.synthesizeAndCacheSync(
            context,
            reminder,
            language = AssistantLanguage.HINGLISH,
            userTitle = "Rupam Sir"
        )
        assertNotNull(cached)
        assertEquals(1, synthCalls.get())

        val wavPlayedFiles = mutableListOf<File>()
        val emergencyTtsCalls = mutableListOf<String>()
        val recordedFallbackReasons = mutableMapOf<String, String>()

        val fakePlayer = object : ReminderAudioPlayer {
            override suspend fun playWavFile(file: File, useAlarmStream: Boolean, liftVolumeForUrgent: Boolean): Boolean {
                wavPlayedFiles.add(file)
                return true
            }
            override suspend fun speakEmergencyLocalTts(script: String, languageBcp47: String, useAlarmStream: Boolean): Boolean {
                emergencyTtsCalls.add(script)
                return true
            }
        }

        // Tier 1: Uses local cache immediately — ZERO extra live network calls, ZERO local TTS calls
        val tier1Outcome = ReminderPlaybackEngine.playSingleReminder(
            context = context,
            reminder = reminder,
            audioSnapshot = DeviceAudioSnapshot(),
            player = fakePlayer,
            language = AssistantLanguage.HINGLISH,
            userTitle = "Rupam Sir",
            onRecordFallbackReason = { id, r -> recordedFallbackReasons[id] = r }
        )
        assertTrue(tier1Outcome is ReminderPlaybackOutcome.PlayedTier1Cache)
        assertEquals(1, synthCalls.get()) // unchanged!
        assertEquals(1, wavPlayedFiles.size)
        assertTrue(emergencyTtsCalls.isEmpty())

        // Tier 2: Corrupt cache (100 bytes <= 1024B) gets auto-deleted and falls back to Live Original Voice
        cached!!.file.writeBytes(ByteArray(100) { 1 })
        val tier2Outcome = ReminderPlaybackEngine.playSingleReminder(
            context = context,
            reminder = reminder,
            audioSnapshot = DeviceAudioSnapshot(),
            player = fakePlayer,
            language = AssistantLanguage.HINGLISH,
            userTitle = "Rupam Sir",
            onRecordFallbackReason = { id, r -> recordedFallbackReasons[id] = r }
        )
        assertTrue(tier2Outcome is ReminderPlaybackOutcome.PlayedTier2Live)
        assertEquals(2, synthCalls.get())
        assertTrue(emergencyTtsCalls.isEmpty())

        // Tier 3: Delete cache + simulate offline (synthesizer returns null) -> Emergency Local TTS + diagnostic reason
        ReminderVoiceCacheManager.deleteCacheForReminder(context, reminder.id)
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? = null
        }
        val tier3Outcome = ReminderPlaybackEngine.playSingleReminder(
            context = context,
            reminder = reminder,
            audioSnapshot = DeviceAudioSnapshot(),
            player = fakePlayer,
            language = AssistantLanguage.HINGLISH,
            userTitle = "Rupam Sir",
            onRecordFallbackReason = { id, r -> recordedFallbackReasons[id] = r }
        )
        assertTrue(tier3Outcome is ReminderPlaybackOutcome.PlayedTier3EmergencyTts)
        assertEquals(1, emergencyTtsCalls.size)
        assertTrue(emergencyTtsCalls.first().contains("Rupam Sir"))
        assertTrue(recordedFallbackReasons[reminder.id].orEmpty().contains("emergency_local_tts"))

        // Active Phone Call Guard: Even ALWAYS_SPEAK + URGENT is strictly deferred during a call
        val callOutcome = ReminderPlaybackEngine.playSingleReminder(
            context = context,
            reminder = reminder.copy(
                spokenMode = ReminderSpokenMode.ALWAYS_SPEAK,
                priority = ReminderPriority.URGENT,
                urgentDndOverride = true
            ),
            audioSnapshot = DeviceAudioSnapshot(isInActiveCall = true),
            player = fakePlayer,
            language = AssistantLanguage.HINGLISH,
            userTitle = "Rupam Sir"
        )
        assertTrue(callOutcome is ReminderPlaybackOutcome.DeferredInCall)

        // Smart Quiet suppresses during DND / Silent, while Urgent DND override speaks on Alarm stream
        val quietSkip = ReminderPlaybackEngine.evaluateSpeechPolicy(
            reminder.copy(spokenMode = ReminderSpokenMode.SMART_QUIET),
            DeviceAudioSnapshot(isDndActive = true)
        )
        assertTrue(quietSkip is SpeechPolicyDecision.Skip)

        val urgentDndSpeak = ReminderPlaybackEngine.evaluateSpeechPolicy(
            reminder.copy(
                spokenMode = ReminderSpokenMode.SMART_QUIET,
                priority = ReminderPriority.URGENT,
                urgentDndOverride = true
            ),
            DeviceAudioSnapshot(isDndActive = true)
        )
        assertTrue(urgentDndSpeak is SpeechPolicyDecision.Speak && urgentDndSpeak.useAlarmStream)
    }

    @Test
    fun simultaneousRemindersFifoQueue_andAtomicDuplicateTriggerDeduplication() = runBlocking {
        val playedOrder = mutableListOf<String>()
        val player = object : ReminderAudioPlayer {
            override suspend fun playWavFile(file: File, useAlarmStream: Boolean, liftVolumeForUrgent: Boolean): Boolean = false
            override suspend fun speakEmergencyLocalTts(script: String, languageBcp47: String, useAlarmStream: Boolean): Boolean {
                playedOrder.add(script)
                return true
            }
        }
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? = null
        }

        val r1 = ReminderItem(id = "rem_fifo_1", title = "First Task", spokenMode = ReminderSpokenMode.ALWAYS_SPEAK)
        val r2 = ReminderItem(id = "rem_fifo_2", title = "Second Task", spokenMode = ReminderSpokenMode.ALWAYS_SPEAK)
        val outcomes = ReminderPlaybackEngine.playQueueSequentially(
            context = context,
            reminders = listOf(r1, r2),
            audioInspector = object : DeviceAudioInspector {
                override fun inspect(context: Context) = DeviceAudioSnapshot()
            },
            player = player,
            interClipPauseMs = 0L,
            language = AssistantLanguage.ENGLISH,
            userTitle = "Sir"
        )
        assertEquals(2, outcomes.size)
        assertEquals(2, playedOrder.size)
        assertTrue(playedOrder[0].contains("First Task"))
        assertTrue(playedOrder[1].contains("Second Task"))

        // Atomic duplicate trigger guard on JarvisVaultDatabase
        val vault = JarvisVaultDatabase.getInstance(context)
        val due = System.currentTimeMillis() + 60_000L
        vault.upsertReminder(ReminderItem(id = "rem_atomic_1", title = "Dedup Test", dueAtMs = due))
        assertTrue(vault.claimReminderTriggerAtomically("rem_atomic_1", due))
        assertFalse(vault.claimReminderTriggerAtomically("rem_atomic_1", due + 5_000L))
        assertTrue(vault.claimReminderTriggerAtomically("rem_atomic_1", due + 60_000L))
        vault.deleteReminder("rem_atomic_1")
    }
}
