package com.jarvis.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.speech.OfflineCommandRouter
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.ReturnContextBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import java.util.Calendar
import java.util.TimeZone

/**
 * End-to-end Robolectric verification for:
 * - Tier 1 Daily Live Hub consolidation across VOICE / CAMERA / SCREEN segments
 * - Tier 2 Dual-Mode Rolling Compactor + strict <= 2,600-char context packer
 * - Tier 3 Cross-day Long-Term Facts + atomic idempotent midnight rollover
 * - Mutex-serialized "Voice Forget That" with stale in-flight compaction invalidation
 * - Situational Awareness Engine & Smart "Welcome Back Sir" Protocol
 * - Non-destructive v5 -> v6 SQLite migration & Long-Term Memory preservation
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DailyLiveMemoryAndAwarenessTest {

    private lateinit var context: Context
    private lateinit var vault: JarvisVaultDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        vault = JarvisVaultDatabase.getInstance(context)
        vault.clearAllVaultData()
    }

    @Test
    fun singleDayLiveHub_consolidatesVoiceCameraAndScreenSegmentsIntoOneThread() {
        val baseTs = 1_765_340_000_000L
        val dayKey = JarvisVaultDatabase.formatDayKey(baseTs)

        val (hub1, segVoice) = vault.startLiveSegment(
            dayKey = dayKey,
            mode = LiveHubMode.VOICE,
            entryTrigger = EntryTrigger.FIRST_OF_DAY,
            nowMs = baseTs,
            awayDurationMs = 0L,
            defaultLanguage = AssistantLanguage.HINGLISH.wireValue
        )
        vault.appendDailyHubTurn(
            dayKey = dayKey,
            segmentId = segVoice.segmentId,
            role = "user",
            text = "Subah ka weather batao",
            timestampMs = baseTs + 1_000L,
            mode = LiveHubMode.VOICE
        )
        vault.appendDailyHubTurn(
            dayKey = dayKey,
            segmentId = segVoice.segmentId,
            role = "assistant",
            text = "Rupam sir, Kolkata mein aaj dhoop nikli hai.",
            timestampMs = baseTs + 2_000L,
            mode = LiveHubMode.VOICE
        )
        vault.endLiveSegment(segVoice.segmentId, endedAtMs = baseTs + 40_000L, closingReason = "MODE_SWITCH")

        val (_, segCamera) = vault.startLiveSegment(
            dayKey = dayKey,
            mode = LiveHubMode.CAMERA,
            entryTrigger = EntryTrigger.USER_REENTRY,
            nowMs = baseTs + 41_000L
        )
        vault.appendDailyHubTurn(
            dayKey = dayKey,
            segmentId = segCamera.segmentId,
            role = "assistant",
            text = "I see a red ESP32 dev board with a loose jumper on D4.",
            timestampMs = baseTs + 45_000L,
            mode = LiveHubMode.CAMERA,
            isVisualTurn = true
        )
        vault.endLiveSegment(segCamera.segmentId, endedAtMs = baseTs + 120_000L, closingReason = "MODE_SWITCH")

        val (_, segScreen) = vault.startLiveSegment(
            dayKey = dayKey,
            mode = LiveHubMode.SCREEN,
            entryTrigger = EntryTrigger.USER_REENTRY,
            nowMs = baseTs + 121_000L
        )
        vault.appendDailyHubTurn(
            dayKey = dayKey,
            segmentId = segScreen.segmentId,
            role = "assistant",
            text = "Your Gradle build failed on line 42 due to a missing comma.",
            timestampMs = baseTs + 125_000L,
            mode = LiveHubMode.SCREEN,
            isVisualTurn = true
        )
        vault.endLiveSegment(segScreen.segmentId, endedAtMs = baseTs + 180_000L, closingReason = "USER_ENDED")

        // Separate manual + New Chat session stays completely independent
        val manualChat = vault.createSession("Kotlin Architecture Notes", ChatSessionMode.CHAT)

        val allSessions = vault.queryAllSessions()
        assertEquals(2, allSessions.size)
        val hubSession = allSessions.first { it.id == hub1.hubSessionId }
        assertTrue(hubSession.isDailyLiveHub)
        assertEquals(dayKey, hubSession.dayKey)
        assertEquals(listOf(LiveHubMode.VOICE, LiveHubMode.CAMERA, LiveHubMode.SCREEN), hubSession.hubModesUsed)
        assertEquals(3, hubSession.hubSessionCount)

        val manualSessionRecord = allSessions.first { it.id == manualChat.id }
        assertFalse(manualSessionRecord.isDailyLiveHub)

        val hubMessages = vault.queryMessagesForSession(hub1.hubSessionId)
        assertEquals(4, hubMessages.size)
        assertEquals(segVoice.segmentId, hubMessages[0].hubSegmentId())
        assertEquals(segCamera.segmentId, hubMessages[2].hubSegmentId())
        assertEquals(segScreen.segmentId, hubMessages[3].hubSegmentId())
        assertEquals(LiveHubMode.SCREEN.wireValue, hubMessages[3].hubModeWire())

        val dayState = vault.getDailyMemoryState(dayKey)!!
        assertEquals(2, dayState.visualNotes.size)
        assertTrue(dayState.visualNotes.any { it.contains("[") && it.contains("ESP32") })
        assertTrue(dayState.visualNotes.any { it.contains("Screen") && it.contains("Gradle build") })
    }

    @Test
    fun sqlUpgradeV5ToV6_preservesLegacyChatsWhileAddingDailyHubTables() {
        val dbFile = context.getDatabasePath("test_v5_to_v6_migration.db")
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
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
                CREATE TABLE memories (
                    id TEXT PRIMARY KEY,
                    category TEXT NOT NULL,
                    fact TEXT NOT NULL,
                    confidence REAL NOT NULL DEFAULT 0.9,
                    importance INTEGER NOT NULL DEFAULT 3,
                    created_at_ms INTEGER NOT NULL,
                    updated_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.insert(
                "chat_sessions",
                null,
                ContentValues().apply {
                    put("id", "legacy_v5_session")
                    put("title", "Old Design Discussion")
                    put("mode", "chat")
                    put("last_message_preview", "Ship the release")
                    put("message_count", 1)
                    put("created_at", 1_750_000_000_000L)
                    put("updated_at", 1_750_000_005_000L)
                }
            )
            rawDb.insert(
                "chat_messages",
                null,
                ContentValues().apply {
                    put("id", "legacy_v5_msg")
                    put("session_id", "legacy_v5_session")
                    put("role", "user")
                    put("text", "Ship the release")
                    put("timestamp_ms", 1_750_000_005_000L)
                }
            )
            rawDb.insert(
                "memories",
                null,
                ContentValues().apply {
                    put("id", "mem_legacy")
                    put("category", "user_profile")
                    put("fact", "Rupam sir prefers clean clay UI")
                    put("created_at_ms", 1_750_000_000_000L)
                    put("updated_at_ms", 1_750_000_000_000L)
                }
            )
            rawDb.version = 5

            vault.onUpgrade(rawDb, 5, JarvisVaultDatabase.DB_VERSION)

            // Verify legacy rows untouched
            rawDb.rawQuery("SELECT title, message_count FROM chat_sessions WHERE id = ?", arrayOf("legacy_v5_session")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Old Design Discussion", c.getString(0))
                assertEquals(1, c.getInt(1))
            }
            rawDb.rawQuery("SELECT text FROM chat_messages WHERE id = ?", arrayOf("legacy_v5_msg")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Ship the release", c.getString(0))
            }
            rawDb.rawQuery("SELECT fact FROM memories WHERE id = ?", arrayOf("mem_legacy")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Rupam sir prefers clean clay UI", c.getString(0))
            }

            // Verify all 4 new v6 tables exist
            val newTables = listOf(
                "daily_live_hubs",
                "live_session_segments",
                "daily_memory_state",
                "long_term_memory_facts"
            )
            for (table in newTables) {
                rawDb.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                    arrayOf(table)
                ).use { c ->
                    assertTrue("Missing upgraded table: $table", c.moveToFirst())
                }
            }
        } finally {
            rawDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun deleteDailyHub_cleansHubAndSegmentsWhileProtectingLongTermFactsAndMemories() {
        val dayKey = "2026-12-10"
        val (hub, seg) = vault.startLiveSegment(dayKey, LiveHubMode.VOICE, EntryTrigger.FIRST_OF_DAY)
        vault.appendDailyHubTurn(
            dayKey = dayKey,
            segmentId = seg.segmentId,
            role = "user",
            text = "Remember I work on Jarvis Android",
            mode = LiveHubMode.VOICE
        )
        vault.upsertMemory("Home city is Kolkata", MemoryCategory.USER_PROFILE)
        vault.upsertLongTermFact("Working on Jarvis Android", LongTermFactCategory.PROJECT, sourceDayKey = dayKey)

        assertTrue(vault.deleteSessionPermanently(hub.hubSessionId))
        assertNull(vault.getDailyLiveHub(dayKey))
        assertTrue(vault.getSegmentsForDay(dayKey).isEmpty())
        assertNull(vault.getDailyMemoryState(dayKey))
        assertTrue(vault.queryMessagesForSession(hub.hubSessionId).isEmpty())

        // Long-term memory tables MUST remain untouched
        assertEquals(1, vault.memories.value.size)
        assertEquals(1, vault.queryActiveLongTermFacts().size)
        assertEquals("Working on Jarvis Android", vault.queryActiveLongTermFacts().first().content)
    }

    @Test
    fun budgetedMemoryBlock_enforces2600CharCapTrimsOldestTurnsAndStripsControlChars() {
        val dayKey = "2026-12-10"
        val (_, seg) = vault.startLiveSegment(dayKey, LiveHubMode.CAMERA)
        for (i in 1..16) {
            val tag = if (i == 1) "OLDEST_TURN_01" else if (i == 16) "NEWEST_TURN_16" else "TURN_$i"
            vault.appendDailyHubTurn(
                dayKey = dayKey,
                segmentId = seg.segmentId,
                role = if (i % 2 == 1) "user" else "assistant",
                text = "$tag\u0000\u0007 " + "detailed context discussion payload ".repeat(5),
                timestampMs = 1_765_340_000_000L + i * 1_000L,
                mode = LiveHubMode.CAMERA,
                isVisualTurn = i >= 12
            )
        }
        vault.saveDailyMemoryState(
            vault.getDailyMemoryState(dayKey)!!.copy(
                summaryBullets = (1..8).map { "Bullet $it: discussed architecture detail $it" },
                openLoops = listOf("CRITICAL_OPEN_LOOP_DEPLOY_APK", "Check Room vs SQLite WAL"),
                lastClosingContext = "Paused right after testing camera vision."
            )
        )
        vault.upsertLongTermFact("Prefers Kotlin & Jetpack Compose", LongTermFactCategory.PREFERENCE)

        val manager = DailyLiveMemoryManager(vault)
        val block = manager.buildBudgetedMemoryBlock(
            dayKey = dayKey,
            activeMode = LiveHubMode.CAMERA,
            awayDeltaSummary = "Away 12m · 1 draft pending"
        )

        assertTrue("Expected <= 2600 chars, got ${block.length}", block.length <= DailyLiveMemoryManager.MAX_LIVE_MEMORY_BLOCK_CHARS)
        assertFalse("Null byte must be stripped", block.contains('\u0000'))
        assertFalse("Bell control char must be stripped", block.contains('\u0007'))
        assertTrue("High priority open loop must be preserved", block.contains("CRITICAL_OPEN_LOOP_DEPLOY_APK"))
        assertTrue("Newest verbatim turn must be preserved", block.contains("NEWEST_TURN_16"))
        assertFalse("Oldest turn should be trimmed first under tight budget", block.contains("OLDEST_TURN_01"))
    }

    @Test
    fun compactorAndVoiceForget_mutexSerializesAndDiscardsStaleInFlightCompaction() = runBlocking {
        val dayKey = "2026-12-10"
        val (_, seg) = vault.startLiveSegment(dayKey, LiveHubMode.VOICE)
        vault.appendDailyHubTurn(dayKey, seg.segmentId, "user", "Let's discuss Kotlin build speed", timestampMs = 1_000L)
        vault.appendDailyHubTurn(dayKey, seg.segmentId, "assistant", "Sure Rupam sir, Gradle cache helps.", timestampMs = 2_000L)
        vault.appendDailyHubTurn(dayKey, seg.segmentId, "user", "My secret ATM pin is 9912", timestampMs = 3_000L)
        vault.appendDailyHubTurn(dayKey, seg.segmentId, "assistant", "Noted privately.", timestampMs = 4_000L)

        // Pre-seed a long-term fact that matches the forget query
        vault.upsertLongTermFact("Secret ATM pin is 9912", LongTermFactCategory.FACT, sourceDayKey = dayKey)

        val llmStartedLatch = CompletableDeferred<Unit>()
        val forgetCompletedLatch = CompletableDeferred<Unit>()

        // Simulate a slow in-flight LLM compaction that captured "secret ATM pin" before user said "forget that"
        val manager = DailyLiveMemoryManager(
            vault = vault,
            llmCompactorOverride = { _ ->
                llmStartedLatch.complete(Unit)
                forgetCompletedLatch.await()
                JSONObject().apply {
                    put("summary_bullets", JSONArray().put("User shared secret ATM pin is 9912"))
                    put("open_loops", JSONArray())
                    put("last_closing_context", "Mentioned secret ATM pin is 9912")
                    put(
                        "long_term_facts",
                        JSONArray().put(
                            JSONObject().apply {
                                put("category", "FACT")
                                put("content", "User secret ATM pin is 9912")
                                put("confidence", 0.95)
                            }
                        )
                    )
                }
            }
        )

        val compactionDeferred = async {
            manager.compactDayMemory(dayKey = dayKey, apiKey = "AIzaTestKey12345", isOnline = true, force = true)
        }
        // Deterministically wait for the compactor to enter the in-flight state after snapshotting
        llmStartedLatch.await()

        // User says "forget that ATM pin" while compaction is deterministically in-flight!
        val forgetOutcome = manager.forgetRecentLiveMemory(
            dayKey = dayKey,
            lastTurnCount = 2,
            query = "ATM pin"
        )
        // Resume the in-flight compactor now that forget has incremented sequence
        forgetCompletedLatch.complete(Unit)

        assertTrue(forgetOutcome.removedTurns >= 1)
        assertEquals(1, forgetOutcome.deactivatedFacts)

        val staleResult = compactionDeferred.await()
        assertFalse("Stale compaction must NOT commit", staleResult.performed)
        assertTrue("Stale compaction must be marked discardedDueToForget", staleResult.discardedDueToForget)

        // Verify neither messages, memory state, nor active facts contain "9912"
        val remainingMsgs = vault.queryMessagesForSession("hub_$dayKey")
        assertFalse(remainingMsgs.any { it.text.contains("9912") })
        assertTrue(vault.queryActiveLongTermFacts().none { it.content.contains("9912") })

        // Now run clean compaction after forget -> should succeed using remaining turns only
        val cleanManager = DailyLiveMemoryManager(vault)
        val cleanResult = cleanManager.compactDayMemory(dayKey = dayKey, force = true)
        assertTrue(cleanResult.performed)
        val memAfter = vault.getDailyMemoryState(dayKey)!!
        assertFalse(memAfter.summaryBullets.any { it.contains("9912") })
    }

    @Test
    fun midnightRollover_respectsActiveSegmentGuardAndCarriesMax3OpenLoopsIdempotently() = runBlocking {
        val yesterdayKey = "2026-12-08"
        val todayKey = "2026-12-09"
        val (_, seg) = vault.startLiveSegment(yesterdayKey, LiveHubMode.VOICE, nowMs = 1_765_238_000_000L)
        vault.appendDailyHubTurn(yesterdayKey, seg.segmentId, "user", "Wrap up testing tomorrow")
        vault.saveDailyMemoryState(
            DailyMemoryState(
                dayKey = yesterdayKey,
                summaryBullets = listOf("Project Jarvis build almost green"),
                openLoops = listOf("Loop 1", "Loop 2", "Loop 3", "Loop 4", "Loop 5"),
                lastClosingContext = "Paused near midnight.",
                updatedAtMs = 1_765_238_100_000L
            )
        )

        val manager = DailyLiveMemoryManager(vault)

        // While active call from 2026-12-08 is running past midnight into 2026-12-09, DO NOT roll it over yet
        val skippedCount = manager.performMidnightRolloverIfNeeded(
            todayDayKey = todayKey,
            activeSegmentDayKey = yesterdayKey
        )
        assertEquals(0, skippedCount)
        assertFalse(vault.getDailyLiveHub(yesterdayKey)!!.rolledOver)

        // Once call finishes (activeSegmentDayKey == null), rollover runs atomically
        val rolled = manager.performMidnightRolloverIfNeeded(
            todayDayKey = todayKey,
            activeSegmentDayKey = null
        )
        assertEquals(1, rolled)
        assertTrue(vault.getDailyLiveHub(yesterdayKey)!!.rolledOver)

        // Only up to 3 unresolved open loops carried into today's state & long_term_memory_facts
        val todayState = vault.getDailyMemoryState(todayKey)!!
        assertEquals(listOf("Loop 1", "Loop 2", "Loop 3"), todayState.openLoops)
        val openLoopFacts = vault.queryActiveLongTermFacts().filter { it.category == LongTermFactCategory.OPEN_LOOP }
        assertEquals(3, openLoopFacts.size)

        // Second rollover call is strictly idempotent
        val secondRun = manager.performMidnightRolloverIfNeeded(todayDayKey = todayKey)
        assertEquals(0, secondRun)
    }

    @Test
    fun returnContextBuilder_handlesTriggersClockSkewCrashLowBatteryLanguageAndSilentReconnect() {
        val dayCal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(2026, Calendar.DECEMBER, 10, 9, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = dayCal.timeInMillis
        val dayKey = JarvisVaultDatabase.formatDayKey(nowMs)

        // 1. First of day (no hub yet)
        val firstPayload = ReturnContextBuilder.build(
            appContext = context,
            vault = vault,
            activeMode = LiveHubMode.VOICE,
            fallbackLanguage = AssistantLanguage.ENGLISH,
            nowMs = nowMs,
            dayKey = dayKey,
            batteryProvider = { 12 to false }
        )
        assertEquals(EntryTrigger.FIRST_OF_DAY, firstPayload.entryTrigger)
        assertEquals(TimeOfDayBucket.MORNING, firstPayload.timeOfDay)
        assertTrue(firstPayload.shouldTriggerGreeting)
        assertTrue(firstPayload.isLowBatteryWarning)
        assertTrue(firstPayload.sessionResumedInstruction.contains("Rupam sir"))
        assertTrue(firstPayload.sessionResumedInstruction.contains("he/him NEVER they/them"))
        assertTrue(firstPayload.sessionResumedInstruction.contains("12%"))

        // Offline localized greeting mentions low battery and Rupam sir
        val offlineGreet = ReturnContextBuilder.buildOfflineLocalizedGreeting(firstPayload)
        assertTrue(offlineGreet.contains("Good morning, Rupam sir"))
        assertTrue(offlineGreet.contains("12%"))

        // 2. Seed an orphan crash segment with future timestamp (clock skew test) + Benglish language + Auto-Reply delta
        val (_, orphanSeg) = vault.startLiveSegment(
            dayKey = dayKey,
            mode = LiveHubMode.CAMERA,
            nowMs = nowMs + 600_000L, // Clock skew: future timestamp!
            defaultLanguage = AssistantLanguage.BENGLISH.wireValue
        )
        vault.updateHubLastSpokenLanguage(dayKey, AssistantLanguage.BENGLISH.wireValue)
        vault.updateHubBriefedAutoReplyWatermark(dayKey, nowMs - 10_000L)
        assertEquals(1, vault.healOrphanLiveSegments(nowMs))

        val autoReplySample = listOf(
            IncomingChatNotification(
                id = "ar_old",
                key = "key_ar_old",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Old Sender",
                messageText = "Already briefed",
                generatedReply = "Ok",
                status = "auto_sent",
                hasDirectRemoteReply = true,
                timestampMs = nowMs - 20_000L
            ),
            IncomingChatNotification(
                id = "ar_sent",
                key = "key_ar_sent",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Anirban",
                messageText = "Reach korle call koris",
                generatedReply = "JARVIS bolchi, sir free hole call korben",
                status = "auto_sent",
                hasDirectRemoteReply = true,
                timestampMs = nowMs - 5_000L
            ),
            IncomingChatNotification(
                id = "ar_draft",
                key = "key_ar_draft",
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                senderName = "Priya",
                messageText = "Are we meeting at 6?",
                generatedReply = "",
                status = "queued_draft",
                hasDirectRemoteReply = true,
                timestampMs = nowMs - 2_000L
            )
        )

        val reentryPayload = ReturnContextBuilder.build(
            appContext = context,
            vault = vault,
            activeMode = LiveHubMode.VOICE,
            fallbackLanguage = AssistantLanguage.ENGLISH, // Should be overridden by today's BENGLISH!
            nowMs = nowMs,
            dayKey = dayKey,
            isOnline = false,
            batteryProvider = { 12 to true }, // Charging -> NO low battery warning
            autoReplyHistoryOverride = autoReplySample
        )
        assertEquals(EntryTrigger.USER_REENTRY, reentryPayload.entryTrigger)
        assertTrue("Away duration must clamp >= 0 on clock skew", reentryPayload.awayDurationMs >= 0L)
        assertTrue(reentryPayload.wasUnexpectedExit)
        assertEquals(LiveHubMode.CAMERA, reentryPayload.previousMode)
        assertFalse("Charging device must NOT trigger low battery warning", reentryPayload.isLowBatteryWarning)
        assertEquals(AssistantLanguage.BENGLISH, reentryPayload.resolvedLanguage)
        assertEquals(1, reentryPayload.autoReplyDelta.autoSentCount)
        assertEquals(1, reentryPayload.autoReplyDelta.pendingDraftCount)
        assertEquals(nowMs - 2_000L, reentryPayload.autoReplyDelta.latestItemTs)
        assertTrue(reentryPayload.sessionResumedInstruction.contains("UNEXPECTED_EXIT"))
        assertTrue(reentryPayload.sessionResumedInstruction.contains("Anirban"))
        assertTrue(reentryPayload.sessionResumedInstruction.contains("Priya"))

        // 3. NETWORK_AUTO_RECOVERY MUST NEVER trigger duplicate greeting
        val reconnectPayload = ReturnContextBuilder.build(
            appContext = context,
            vault = vault,
            activeMode = LiveHubMode.VOICE,
            fallbackLanguage = AssistantLanguage.HINGLISH,
            nowMs = nowMs + 5_000L,
            dayKey = dayKey,
            isReconnectRecovery = true
        )
        assertEquals(EntryTrigger.NETWORK_AUTO_RECOVERY, reconnectPayload.entryTrigger)
        assertFalse(reconnectPayload.shouldTriggerGreeting)
        assertTrue(reconnectPayload.sessionResumedInstruction.contains("silent_resume=true"))
    }

    @Test
    fun historyDynamicLabelsOfflineForgetRouterAndToolSchema_areConsistent() {
        val tz = TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 10, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis

        assertEquals(
            "Today · Live Hub",
            SessionTitleGenerator.formatDailyHubDisplayTitle("2026-12-10", nowMs, tz)
        )
        assertEquals(
            "Yesterday · Live Hub",
            SessionTitleGenerator.formatDailyHubDisplayTitle("2026-12-09", nowMs, tz)
        )
        assertEquals(
            "Dec 5 · Live Hub",
            SessionTitleGenerator.formatDailyHubDisplayTitle("2026-12-05", nowMs, tz)
        )
        assertEquals("active", SessionTitleGenerator.formatHubSegmentDuration(1_000L, null))
        assertEquals("45s", SessionTitleGenerator.formatHubSegmentDuration(1_000L, 46_000L))
        assertEquals("3m", SessionTitleGenerator.formatHubSegmentDuration(1_000L, 181_000L))

        // Search finds Daily Live Hub by compacted summary_bullets
        val dayKey = "2026-12-10"
        val (hub, _) = vault.startLiveSegment(dayKey, LiveHubMode.VOICE)
        vault.saveDailyMemoryState(
            DailyMemoryState(
                dayKey = dayKey,
                summaryBullets = listOf("Reviewed quantum telemetry calibration thresholds"),
                updatedAtMs = nowMs
            )
        )
        val searchHits = vault.searchSessions("quantum telemetry")
        assertEquals(listOf(hub.hubSessionId), searchHits.map { it.id })

        // Offline command router recognizes voice forget phrases
        val forgetIntent = OfflineCommandRouter.parse("Jarvis forget that", AssistantLanguage.HINGLISH)
        assertNotNull(forgetIntent)
        assertEquals("forget_recent_live_memory", forgetIntent!!.toolName)

        // AssistantPersonality declares non-empty OBJECT parameters on forget_recent_live_memory
        val declarations = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = emptyList(),
            webSearchEnabled = false
        )
        val forgetDecl = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .firstOrNull { it.optString("name") == "forget_recent_live_memory" }
        assertNotNull("forget_recent_live_memory declaration missing", forgetDecl)
        val props = forgetDecl!!.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("last_turn_count"))
        assertTrue(props.has("query"))
    }
}
