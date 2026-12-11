package com.jarvis.assistant.voice

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.AwayAutoReplyDelta
import com.jarvis.assistant.data.GreetingSessionStateRecord
import com.jarvis.assistant.data.JarvisVaultDatabase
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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Deterministic verification for Phase 3 + Enhancement 3:
 * - Non-destructive SQLite v6 -> v7 migration preserving chats, contacts, memories, and daily hubs
 * - Explicit SQL DEFAULTs on all NOT NULL columns in `greeting_session_state`
 * - All 6 ReentryMode tiers via injectable `GreetingClock` (local timezone, never UTC)
 * - Ambient device signals (Bluetooth audio, DND, low battery) injected cleanly into `[REENTRY_DIRECTIVE]`
 * - Strict `< 2,600`-character combined memory + return context budget
 * - `GreetingSegmentGuard`: single-fire guard, Direct-Intent Bypass, barge-in-safe 5-item ring buffer
 * - Decoupled Home UI banner copy (zero hardcoded "Good to see you", zero DB churn on tab switch)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SituationalGreetingEngineTest {

    private lateinit var context: Context
    private lateinit var vault: JarvisVaultDatabase

    private class FakeGreetingClock(
        private var currentMs: Long,
        private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    ) : GreetingClock {
        override fun nowMs(): Long = currentMs
        override fun zoneId(): ZoneId = zone
        fun setMillis(ms: Long) {
            currentMs = ms
        }
    }

    private fun epochForIst(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long {
        return LocalDateTime.of(year, month, day, hour, minute)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        vault = JarvisVaultDatabase.getInstance(context)
        vault.clearAllVaultData()
    }

    @Test
    fun sqliteMigrationV6ToV7_preservesExistingDataAndCreatesGreetingStateWithDefaults() {
        val dbFile = File.createTempFile("jarvis_v6_migration_", ".db")
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            // Build a realistic v6 database without `greeting_session_state`
            rawDb.execSQL(
                """
                CREATE TABLE chat_sessions (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    is_title_custom INTEGER NOT NULL DEFAULT 0,
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    pinned_at INTEGER,
                    mode TEXT NOT NULL DEFAULT 'chat',
                    last_message_preview TEXT NOT NULL DEFAULT '',
                    message_count INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE chat_messages (
                    id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    role TEXT NOT NULL,
                    text TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL,
                    media_uri TEXT,
                    metadata_json TEXT,
                    tool_logs_json TEXT NOT NULL DEFAULT '[]',
                    archived_from_chat INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE contacts_vault (
                    id TEXT PRIMARY KEY,
                    display_name TEXT NOT NULL,
                    given_name TEXT NOT NULL DEFAULT '',
                    family_name TEXT NOT NULL DEFAULT '',
                    phone TEXT NOT NULL,
                    normalized_phone TEXT NOT NULL,
                    email TEXT NOT NULL DEFAULT '',
                    organization TEXT NOT NULL DEFAULT '',
                    job_title TEXT NOT NULL DEFAULT '',
                    photo_uri TEXT NOT NULL DEFAULT '',
                    updated_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE memories (
                    id TEXT PRIMARY KEY,
                    category TEXT NOT NULL,
                    fact TEXT NOT NULL,
                    importance INTEGER NOT NULL DEFAULT 3,
                    created_at_ms INTEGER NOT NULL DEFAULT 0,
                    updated_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )

            rawDb.insert(
                "chat_sessions",
                null,
                ContentValues().apply {
                    put("id", "sess_v6_keep")
                    put("title", "Architecture Review")
                    put("message_count", 1)
                    put("created_at", 1_765_000_000_000L)
                    put("updated_at", 1_765_000_010_000L)
                }
            )
            rawDb.insert(
                "chat_messages",
                null,
                ContentValues().apply {
                    put("id", "msg_v6_keep")
                    put("session_id", "sess_v6_keep")
                    put("role", "user")
                    put("text", "Keep my v6 chats intact")
                    put("timestamp_ms", 1_765_000_010_000L)
                }
            )
            rawDb.insert(
                "contacts_vault",
                null,
                ContentValues().apply {
                    put("id", "contact_v6_keep")
                    put("display_name", "Anirban")
                    put("phone", "+919800000001")
                    put("normalized_phone", "919800000001")
                    put("updated_at_ms", 1_765_000_000_000L)
                }
            )
            rawDb.insert(
                "memories",
                null,
                ContentValues().apply {
                    put("id", "mem_v6_keep")
                    put("category", "preference")
                    put("fact", "Rupam sir prefers Hinglish")
                    put("created_at_ms", 1_765_000_000_000L)
                    put("updated_at_ms", 1_765_000_000_000L)
                }
            )
            rawDb.version = 6

            // Upgrade v6 -> v7
            vault.onUpgrade(rawDb, 6, JarvisVaultDatabase.DB_VERSION)

            // Verify all pre-existing data survived intact
            rawDb.rawQuery("SELECT title FROM chat_sessions WHERE id = ?", arrayOf("sess_v6_keep")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Architecture Review", c.getString(0))
            }
            rawDb.rawQuery("SELECT text FROM chat_messages WHERE id = ?", arrayOf("msg_v6_keep")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Keep my v6 chats intact", c.getString(0))
            }
            rawDb.rawQuery("SELECT display_name FROM contacts_vault WHERE id = ?", arrayOf("contact_v6_keep")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Anirban", c.getString(0))
            }
            rawDb.rawQuery("SELECT fact FROM memories WHERE id = ?", arrayOf("mem_v6_keep")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Rupam sir prefers Hinglish", c.getString(0))
            }

            // Verify greeting_session_state exists and accepts minimal insert using SQL DEFAULTs
            rawDb.execSQL("INSERT INTO greeting_session_state (id) VALUES (1)")
            rawDb.rawQuery(
                "SELECT last_session_end_ts, last_session_modality, recent_openings_json FROM greeting_session_state WHERE id = 1",
                null
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0L, c.getLong(0))
                assertEquals("HOME", c.getString(1))
                assertEquals("[]", c.getString(2))
            }
        } finally {
            rawDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun evaluate_selectsAllSixTiersAndRespectsLocalTimeBands() {
        val morningMs = epochForIst(2026, 12, 11, 9, 15)
        val clock = FakeGreetingClock(morningMs)

        // Local time bands
        assertEquals(LocalTimeBand.EARLY_MORNING, LocalTimeBand.fromHourOfDay(5))
        assertEquals(LocalTimeBand.MORNING, LocalTimeBand.fromHourOfDay(9))
        assertEquals(LocalTimeBand.AFTERNOON, LocalTimeBand.fromHourOfDay(14))
        assertEquals(LocalTimeBand.EVENING, LocalTimeBand.fromHourOfDay(18))
        assertEquals(LocalTimeBand.LATE_NIGHT, LocalTimeBand.fromHourOfDay(23))
        assertEquals(LocalTimeBand.LATE_NIGHT, LocalTimeBand.fromHourOfDay(2))

        // 1. INCOGNITO_START
        val incognito = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(lastSessionEndTs = morningMs - 60_000L, greetedDayKey = "2026-12-11"),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam sir",
            isIncognito = true,
            clock = clock
        )
        assertEquals(ReentryMode.INCOGNITO_START, incognito.mode)
        assertTrue(incognito.shouldSpeakOpening)

        // 2. SILENT_NETWORK_RECOVERY (< 8s)
        val silent = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(lastSessionEndTs = morningMs - 3_000L, greetedDayKey = "2026-12-11"),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam sir",
            clock = clock
        )
        assertEquals(ReentryMode.SILENT_NETWORK_RECOVERY, silent.mode)
        assertFalse(silent.shouldSpeakOpening)
        assertTrue(silent.reentryDirective.contains("silent_resume=true"))

        // 3. INSTANT_TOGGLE_RESUME (15s same day, no urgent auto-reply)
        val instant = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(lastSessionEndTs = morningMs - 15_000L, greetedDayKey = "2026-12-11"),
            modality = GreetingModality.CAMERA,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam sir",
            clock = clock
        )
        assertEquals(ReentryMode.INSTANT_TOGGLE_RESUME, instant.mode)
        assertTrue(instant.shouldSpeakOpening)

        // 4. SHORT_BREAK_CONTINUATION (10m same day)
        val shortBreak = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(
                lastSessionEndTs = morningMs - 10 * 60_000L,
                greetedDayKey = "2026-12-11",
                lastTopicHint = "ESP32 pinout debugging"
            ),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam sir",
            clock = clock
        )
        assertEquals(ReentryMode.SHORT_BREAK_CONTINUATION, shortBreak.mode)
        assertTrue(shortBreak.reentryDirective.contains("ESP32 pinout debugging"))

        // 5. SITUATIONAL_BRIEFING_RETURN (2h same day OR urgent auto-reply delta)
        val briefing = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(lastSessionEndTs = morningMs - 2 * 3_600_000L, greetedDayKey = "2026-12-11"),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.BENGLISH,
            addressedUser = "Rupam sir",
            autoReplyDelta = AwayAutoReplyDelta(autoSentCount = 2, pendingDraftCount = 1),
            clock = clock
        )
        assertEquals(ReentryMode.SITUATIONAL_BRIEFING_RETURN, briefing.mode)
        assertTrue(briefing.reentryDirective.contains("2 auto-sent, 1 pending draft(s)"))

        // 6. FRESH_DAY_OPENING (new local day)
        val freshDay = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(lastSessionEndTs = morningMs - 3_600_000L, greetedDayKey = "2026-12-10"),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.ENGLISH,
            addressedUser = "Rupam sir",
            clock = clock
        )
        assertEquals(ReentryMode.FRESH_DAY_OPENING, freshDay.mode)
        assertEquals(LocalTimeBand.MORNING, freshDay.localTimeBand)
        assertEquals("2026-12-11", freshDay.localDayKey)
    }

    @Test
    fun ambientSignalsAndCombinedBudget_injectSignalsAndNeverExceed2600Chars() {
        val lateNightMs = epochForIst(2026, 12, 11, 23, 30)
        val clock = FakeGreetingClock(lateNightMs)

        val decision = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(
                lastSessionEndTs = lateNightMs - 2 * 3_600_000L,
                greetedDayKey = "2026-12-11",
                recentOpenings = listOf("Opening one", "Opening two")
            ),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.HINGLISH,
            addressedUser = "Rupam sir",
            ambientSignals = AmbientDeviceSignals(
                bluetoothAudioConnected = true,
                doNotDisturbActive = true,
                batteryPercent = 11,
                isCharging = false
            ),
            clock = clock
        )

        assertTrue(decision.reentryDirective.contains("DND=ON"))
        assertTrue(decision.reentryDirective.contains("BT_AUDIO=CONNECTED"))
        assertTrue(decision.reentryDirective.contains("BATTERY_LOW=11%"))
        assertTrue(decision.reentryDirective.contains("ultra-brief"))
        assertTrue(decision.reentryDirective.contains("DO_NOT_REPEAT"))

        val hugeMemory = "M".repeat(2_400)
        val hugeDirective = decision.reentryDirective + " " + "D".repeat(900)
        val (fitMem, fitDir) = SituationalGreetingEngine.fitWithinCombinedBudget(hugeMemory, hugeDirective)
        assertTrue(
            "Combined context must stay strictly < 2,600 chars, got ${fitMem.length + fitDir.length}",
            fitMem.length + fitDir.length < 2_600
        )
    }

    @Test
    fun segmentGuardAndRingBuffer_enforceSingleFireDirectBypassAndBargeInSafety() {
        val guard = GreetingSegmentGuard()
        guard.beginSegment("seg_1")

        // Single-fire per segment
        assertTrue(guard.tryAcquireOpeningDispatch("seg_1"))
        assertFalse("Second dispatch in same segment must be rejected", guard.tryAcquireOpeningDispatch("seg_1"))

        // Barge-in interrupts opening -> MUST NOT enter recent_openings ring buffer
        guard.markBargeInInterrupt()
        assertNull(guard.consumeCompletedOpeningForRingBuffer("Half spoken greeting..."))

        // Direct-Intent Bypass on a new segment suppresses pending opening completely
        guard.beginSegment("seg_2")
        guard.markDirectIntentBypass()
        assertFalse(guard.tryAcquireOpeningDispatch("seg_2"))
        assertNull(guard.consumeCompletedOpeningForRingBuffer("Should never persist"))

        // Clean completion persists into SQLite 5-item ring buffer
        guard.beginSegment("seg_3")
        assertTrue(guard.tryAcquireOpeningDispatch("seg_3"))
        val cleanText = guard.consumeCompletedOpeningForRingBuffer("Subah ready Rupam sir, aaj ka plan set karein?")
        assertNotNull(cleanText)

        for (i in 1..6) {
            vault.recordCompletedSpokenOpening(
                openingText = "Natural opening #$i",
                modeWire = ReentryMode.FRESH_DAY_OPENING.wireValue,
                dayKey = "2026-12-11",
                nowMs = 1_765_400_000_000L + i * 1_000L
            )
        }
        val persisted = vault.getGreetingSessionState()
        assertEquals(5, persisted.recentOpenings.size)
        assertEquals("Natural opening #2", persisted.recentOpenings.first())
        assertEquals("Natural opening #6", persisted.recentOpenings.last())
    }

    @Test
    fun homeBannerCopy_isDecoupledLanguageLockedAndNeverMutatesGreetingState() {
        val initial = vault.getGreetingSessionState()
        val morningClock = FakeGreetingClock(epochForIst(2026, 12, 11, 8, 30))

        val hinglish = SituationalGreetingEngine.buildHomeBanner(
            language = AssistantLanguage.HINGLISH,
            displayUserName = "Rupam",
            clock = morningClock
        )
        val benglish = SituationalGreetingEngine.buildHomeBanner(
            language = AssistantLanguage.BENGLISH,
            displayUserName = "Rupam",
            clock = morningClock
        )
        val english = SituationalGreetingEngine.buildHomeBanner(
            language = AssistantLanguage.ENGLISH,
            displayUserName = "Rupam",
            pendingAutoRepliesCount = 2,
            clock = morningClock
        )

        assertFalse(hinglish.headline.contains("Good to see you", ignoreCase = true))
        assertFalse(benglish.headline.contains("Good to see you", ignoreCase = true))
        assertFalse(english.headline.contains("Good to see you", ignoreCase = true))
        assertTrue(hinglish.headline.contains("Subah"))
        assertTrue(benglish.headline.contains("Shokal"))
        assertTrue(english.subtitle.contains("2 auto-reply"))

        // Pure computation: DB greeting state untouched (no tab-switch churn)
        assertEquals(initial, vault.getGreetingSessionState())
    }
}
