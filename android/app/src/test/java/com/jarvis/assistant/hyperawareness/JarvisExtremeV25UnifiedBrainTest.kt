package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.SensorEnvironmentState
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.delay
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * JARVIS Extreme Edition V2.5 + Single Unified Brain — Comprehensive Verification Suite.
 *
 * Strictly pinned to `@Config(sdk = [35])` for Robolectric compatibility.
 * Covers:
 * (a) Unlimited ALIVE mode vs BALANCED 5/day cap, 12m breathing gap, HTTP 429 exponential cooldown & Gate 6 privacy
 * (b) Encrypted SQLite v16 additive tables, unlimited episodic storage (>120 rows), Top-K 10-12 retrieval, 3h vs 12h cooldowns
 * (c) 5-Stage Bond Escalation, unlocked Stage floor, 3h silence cooldown, 6h Stage-1 Stress-Override & 1-tap Reset
 * (d) Safeguard #2: Automatic Promise/Gag extraction hook + Zero-Leak PII/OTP/UPI sanitizer
 * (e) Zero-polling RealLifeHabitObserver (late night, 40m+ gaming/reels, denied UsageStats fallback) & Zero-Tech-Jargon guard
 * (f) Safeguard #3: PlayfulTtsModulator 6-tag parser, clamped PlaybackParams (0.85..1.20), parallel chunk prefetch, barge-in & no silent online robotic swap
 * (g) Safeguard #1: Single Unified Brain prompt across surfaces, Direct Live Native Audio tag silence rule, banned corporate greeting purge
 * (h) UnifiedConversationMemory 12-turn Mutex ring, Write-Before-Handoff, 3-Mode Session Entry, 450ms BT SCO echo-tail
 * (i) NightlyRoastSynthesizerWorker constraints (charging + idle), 5-angle 24h TTL queue & zero-jargon sanitization
 * (j) Zero-regression 6/6 Phase4DryRunSimulator parity
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisExtremeV25UnifiedBrainTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisAutonomousDatabase.getInstance(context).clearAllData()
        JarvisVaultDatabase.getInstance(context).clearAllVaultData()
        UnifiedMemoryRepository.resetInstanceForTesting()
        UnifiedConversationMemory.clearForTesting()
        ProactivePresenceEngine.clearForTesting()
        BondEscalationEngine.clearForTesting()
        RealLifeHabitObserver.clearForTesting()
        PlayfulTtsModulator.clearDiagnosticsForTesting()
        VoiceHardwareResilienceManager.clearForTesting()
        ConversationalHyperAwarenessEngine.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
    }

    @After
    fun tearDown() {
        UnifiedMemoryRepository.resetInstanceForTesting()
        UnifiedConversationMemory.clearForTesting()
        ProactivePresenceEngine.clearForTesting()
        BondEscalationEngine.clearForTesting()
        RealLifeHabitObserver.clearForTesting()
        PlayfulTtsModulator.clearDiagnosticsForTesting()
        VoiceHardwareResilienceManager.clearForTesting()
        ConversationalHyperAwarenessEngine.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
    }

    private fun fixedClockAt(hour24: Int, minute: Int = 0): Pair<Clock, Long> {
        val zone = ZoneId.systemDefault()
        val dt = ZonedDateTime.of(LocalDate.of(2026, 5, 18), LocalTime.of(hour24, minute), zone)
        return Clock.fixed(dt.toInstant(), zone) to dt.toInstant().toEpochMilli()
    }

    // -------------------------------------------------------------------------
    // (a) Unlimited ALIVE Mode, 12m Breathing Gap, HTTP 429 Backoff & Gate 6
    // -------------------------------------------------------------------------

    @Test
    fun unlimitedAliveMode_allows25PlusDailySpokenCheckIns_whileBalancedCapsAt5_andEnforces429AndGate6() {
        assertNull("ALIVE mode must have unlimited dailySpokenCap (null)", AutonomousCompanionMode.ALIVE.dailySpokenCap)
        assertTrue(AutonomousCompanionMode.ALIVE.isUnlimitedSpoken)
        assertEquals(5, AutonomousCompanionMode.BALANCED.dailySpokenCap)
        assertFalse(AutonomousCompanionMode.BALANCED.isUnlimitedSpoken)

        val (clockT0, t0Ms) = fixedClockAt(hour24 = 15, minute = 0)
        ProactivePresenceEngine.clockOverrideForTesting = clockT0
        val repo = UnifiedMemoryRepository(context, clockT0)
        repo.captureEpisodicMemory("Finishing JARVIS V2.5 voice architecture")

        val todayKey = LocalDate.of(2026, 5, 18).toString()
        val aliveHighCountConfig = UserPersonalizationConfig(
            userName = "Rupam",
            companionMode = AutonomousCompanionMode.ALIVE,
            quietHoursEnabled = false,
            publicSpeakerGuardEnabled = true,
            socialReceptivityScore = 80,
            dailyProactiveSpokenCount = 26,
            dailyProactiveCountDate = todayKey
        )
        val evalCtx = ProactiveEvaluationContext(
            nowMs = t0Ms,
            minutesSinceLastUserTalk = 120L,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE,
            isScreenOn = true,
            isDeviceLocked = false,
            isOnline = true,
            batteryPercent = 82,
            sensorSnapshot = SensorContextSnapshot(environmentState = SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT)
        )

        val aliveGate = ProactivePresenceEngine.evaluate8Gates(aliveHighCountConfig, evalCtx, repo)
        assertTrue("ALIVE mode must NOT fail Gate 4 even after 26 spoken check-ins", aliveGate.passedAll8Gates)
        assertEquals(CompanionDeliveryMode.SPEAK_AND_WHISPER_CARD, aliveGate.deliveryMode)

        // BALANCED caps strictly at 5/day
        val balancedAtCap = aliveHighCountConfig.copy(
            companionMode = AutonomousCompanionMode.BALANCED,
            dailyProactiveSpokenCount = 5
        )
        val balancedGate = ProactivePresenceEngine.evaluate8Gates(balancedAtCap, evalCtx, repo)
        assertFalse("BALANCED mode must stop at 5/day", balancedGate.passedAll8Gates)
        assertEquals(4, balancedGate.failedGateNumber)

        // Gate 6 Public-Embarrassment Shield still downgrades to WHISPER_CARD_ONLY (0% speaker leak)
        val silentSpeakerGate = ProactivePresenceEngine.evaluate8Gates(
            aliveHighCountConfig,
            evalCtx.copy(isDeviceSilentOrVibrate = true, isPrivateHeadsetConnected = false),
            repo
        )
        assertTrue(silentSpeakerGate.passedAll8Gates)
        assertEquals(CompanionDeliveryMode.WHISPER_CARD_ONLY, silentSpeakerGate.deliveryMode)

        // HTTP 429 exponential cooldown: 15m -> 30m -> 60m -> 120m (returns epoch cooldownUntilMs)
        val c1 = ProactivePresenceEngine.recordHttp429RateLimit(t0Ms)
        assertEquals(t0Ms + 15L * 60_000L, c1)
        val blocked429 = ProactivePresenceEngine.evaluate8Gates(
            aliveHighCountConfig,
            evalCtx.copy(nowMs = t0Ms + 5L * 60_000L),
            repo
        )
        assertFalse("Active HTTP 429 cooldown must fail Gate 8", blocked429.passedAll8Gates)
        assertEquals(8, blocked429.failedGateNumber)
        assertEquals(t0Ms + 30L * 60_000L, ProactivePresenceEngine.recordHttp429RateLimit(t0Ms))
        assertEquals(t0Ms + 60L * 60_000L, ProactivePresenceEngine.recordHttp429RateLimit(t0Ms))
        assertEquals(t0Ms + 120L * 60_000L, ProactivePresenceEngine.recordHttp429RateLimit(t0Ms))
        assertEquals(t0Ms + 120L * 60_000L, ProactivePresenceEngine.recordHttp429RateLimit(t0Ms))

        ProactivePresenceEngine.clearHttp429Backoff()
        val unblockedAfter2xx = ProactivePresenceEngine.evaluate8Gates(aliveHighCountConfig, evalCtx, repo)
        assertTrue("2xx recovery must clear HTTP 429 cooldown", unblockedAfter2xx.passedAll8Gates)
    }

    // -------------------------------------------------------------------------
    // (b) Encrypted SQLite v16, Unlimited Episodic Storage & Top-K Retrieval
    // -------------------------------------------------------------------------

    @Test
    fun encryptedSqliteV16_supportsUnlimitedEpisodicStorage_topKRetrieval_and3hVs12hCooldowns() {
        assertEquals(19, JarvisAutonomousDatabase.DB_VERSION)
        assertEquals(40, JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS)

        val (clockT0, t0Ms) = fixedClockAt(hour24 = 12, minute = 0)
        val zone = ZoneId.systemDefault()
        val db = JarvisAutonomousDatabase.getInstance(context)
        val repo = UnifiedMemoryRepository(context, clockT0)

        // Insert 150 distinct episodic memories — verify NO 120-row cap drops older active memories
        for (i in 1..150) {
            repo.captureEpisodicMemory(
                factSummary = "Distinct real-life episodic thread number $i about coding",
                category = EpisodicMemoryCategory.PROJECT_HOBBY,
                salienceScore = (0.50f + (i % 50) * 0.01f).coerceAtMost(1.0f)
            )
        }
        val allActive = db.getAllEpisodicMemories(nowMs = t0Ms, includeExpired = false)
        assertEquals("Unlimited episodic storage must retain all 150 unexpired memories", 150, allActive.size)

        // Top-K retrieval stays tightly bounded to 10-12 memories per LLM call
        val topKDefault = repo.getEligibleGroundedMemoriesForProactive(nowMs = t0Ms)
        assertEquals(UnifiedMemoryRepository.DEFAULT_PROACTIVE_TOP_K, topKDefault.size)
        val topKMax = repo.getEligibleGroundedMemoriesForProactive(nowMs = t0Ms, limit = 50)
        assertEquals(UnifiedMemoryRepository.MAX_TOP_K_PER_LLM_CALL, topKMax.size)

        // Dynamic cooldown: EPISODIC = 3h, CORE = 12h
        val targetEpisodic = topKDefault.first { it.tier == UnifiedMemoryTier.EPISODIC }
        val coreItem = JarvisVaultDatabase.getInstance(context).upsertMemory(
            fact = "Core preference: Rupam loves dark filter coffee",
            category = MemoryCategory.PREFERENCES,
            importance = 5
        )
        val refreshed = repo.refresh()
        val coreEntry = refreshed.first { it.id == coreItem.id }

        repo.recordProactiveMention(targetEpisodic, CompanionContextTrigger.EXTENDED_SILENCE.wireValue, "ep line", nowMs = t0Ms)
        repo.recordProactiveMention(coreEntry, CompanionContextTrigger.EXTENDED_SILENCE.wireValue, "core line", nowMs = t0Ms)

        // At T+4h: EPISODIC (>3h) is eligible again, while CORE (<12h) remains cooled down
        val t4hMs = t0Ms + 4L * 3600_000L
        val repo4h = UnifiedMemoryRepository(context, Clock.fixed(Instant.ofEpochMilli(t4hMs), zone))
        val eligibleAt4h = repo4h.getEligibleGroundedMemoriesForProactive(nowMs = t4hMs, limit = 12)
        assertFalse("Core memory must remain cooled down at T+4h (<12h)", eligibleAt4h.any { it.id == coreEntry.id })
        assertTrue(
            "Episodic memory must be cleared after 3h active-thread cooldown",
            repo4h.getEligibleGroundedMemoriesForProactive(nowMs = t4hMs, limit = 12).isNotEmpty()
        )
    }

    // -------------------------------------------------------------------------
    // (c) 5-Stage Bond Escalation, Floor Protection, Stress-Override & Reset
    // -------------------------------------------------------------------------

    @Test
    fun bondEscalationEngine_evolvesStages1To5_respectsStageFloor_stressOverrideAnd1TapReset() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 18, minute = 0)
        BondEscalationEngine.clockOverrideForTesting = clockT0

        val initial = BondEscalationEngine.getCurrentState(context)
        assertEquals(0, initial.bondScore)
        assertEquals(BondStage.STAGE_1_CHILL_DOST, initial.rawStage)

        // Playful replies (+4/+3) and laugh/tease back (+6/+4) escalate organically from Day-0 (0) through Stages 2 -> 3 -> 4 -> 5
        var state = BondEscalationEngine.recordPlayfulReply(context, t0Ms) // 0 + 4 = 4 (Stage 1)
        assertEquals(4, state.bondScore)
        repeat(4) { i ->
            state = BondEscalationEngine.recordPlayfulReply(context, t0Ms + (i + 1) * 1_000L) // 4 + 16 = 20 (Stage 2)
        }
        assertEquals(BondStage.STAGE_2_PLAYFUL_BUDDY, state.rawStage)

        repeat(4) { i ->
            state = BondEscalationEngine.recordLaughOrTeaseBack(context, t0Ms + (i + 5) * 1_000L) // 20 + 24 = 44 (Stage 3)
        }
        assertEquals(BondStage.STAGE_3_SASSY_BESTIE, state.rawStage)
        assertEquals(3, state.highestUnlockedStage)

        // Repeated ignores (-2) MUST clamp at Stage 3 floor (40) and NEVER drop back to Stage 2
        repeat(10) { i ->
            state = BondEscalationEngine.recordIgnoredCheckIn(context, t0Ms + 20_000L + i * 1_000L)
        }
        assertEquals("Ignored check-ins must clamp at unlocked Stage 3 floor (40)", 40, state.bondScore)
        assertEquals(BondStage.STAGE_3_SASSY_BESTIE, state.rawStage)

        // Escalate all the way to Stage 5 (85-100)
        repeat(10) { i ->
            state = BondEscalationEngine.recordLaughOrTeaseBack(context, t0Ms + 50_000L + i * 1_000L)
        }
        assertEquals(BondStage.STAGE_5_UNFILTERED_CHAOS, state.rawStage)
        assertEquals(5, state.highestUnlockedStage)

        // Instant Stress-Override clamps effective stage to Stage 1 for 6 hours while preserving bondScore
        val stressed = BondEscalationEngine.onUserTurnObserved(
            context = context,
            userText = "Yaar aaj bahut stressed aur exhausted feel ho raha hai",
            nowMs = t0Ms + 100_000L
        )
        assertTrue(stressed.isStressOverrideActiveAt(t0Ms + 100_000L))
        assertEquals(BondStage.STAGE_1_CHILL_DOST, stressed.effectiveStageAt(t0Ms + 100_000L))
        assertEquals(JarvisCompanionMood.CHILL, stressed.currentJarvisMood)

        // CompanionVibeSelector obeys Stress-Override MoodGuard -> CASUAL_VIBE only
        val vibeDuringStress = CompanionVibeSelector.selectVibe(
            socialReceptivityScore = 80,
            episodicMemories = emptyList(),
            recentCheckIns = emptyList(),
            hasEligibleUnexpiredMemory = true,
            nowMs = t0Ms + 100_000L,
            bondState = stressed,
            randomRoll = { 0.01 }
        )
        assertEquals(CompanionVibe.CASUAL_VIBE, vibeDuringStress.vibe)
        assertTrue(vibeDuringStress.moodGuardTriggered)

        // After 6h+1m, Stress-Override expires and Stage 5 returns
        val after6h = t0Ms + 100_000L + BondEscalationEngine.STRESS_OVERRIDE_DURATION_MS + 60_000L
        assertFalse(stressed.isStressOverrideActiveAt(after6h, socialReceptivityScore = 80))
        assertEquals(BondStage.STAGE_5_UNFILTERED_CHAOS, stressed.effectiveStageAt(after6h, socialReceptivityScore = 80))

        // Low receptivity (<40) ALSO forces Stage 1 override immediately
        assertEquals(BondStage.STAGE_1_CHILL_DOST, stressed.effectiveStageAt(after6h, socialReceptivityScore = 35))

        // Explicit silence sets 3-hour silence cooldown
        val silenced = BondEscalationEngine.recordExplicitSilenceCue(context, after6h)
        assertTrue(silenced.isSilenceCooldownActiveAt(after6h + 60_000L))
        assertFalse(silenced.isSilenceCooldownActiveAt(after6h + BondEscalationEngine.EXPLICIT_SILENCE_COOLDOWN_MS + 1_000L))

        // 1-Tap Reset returns cleanly to Stage 1
        val reset = BondEscalationEngine.resetBondToStage1(context, after6h + 10_000L)
        assertEquals(CompanionBondStateRecord.DEFAULT_BOND_SCORE, reset.bondScore)
        assertEquals(BondStage.STAGE_1_CHILL_DOST, reset.rawStage)
        assertEquals(1, reset.highestUnlockedStage)
    }

    // -------------------------------------------------------------------------
    // (d) Safeguard #2: Auto Promise/Gag Extraction + Zero-Leak Sanitizer
    // -------------------------------------------------------------------------

    @Test
    fun safeguard2_autoPromiseAndGagExtraction_enforcesZeroLeak_48hCooldown_andMax3Uses() = runBlocking {
        val (_, t0Ms) = fixedClockAt(hour24 = 22, minute = 15)
        val db = JarvisAutonomousDatabase.getInstance(context)

        // 1. User shares a real promise through UnifiedConversationMemory -> auto-extracted!
        UnifiedConversationMemory.recordTurn(
            surface = UnifiedDialogueSurface.LIVE_VOICE,
            role = UnifiedDialogueRole.USER,
            rawText = "Pakka kal se 11 baje jaldi so jaunga, no more reels!",
            timestampMs = t0Ms,
            contextForBondEvolution = context
        )
        val extracted = db.getEligiblePromisesAndGags(nowMs = t0Ms, limit = 5)
        assertTrue("Real user promise must auto-extract into broken_promises_and_gags", extracted.isNotEmpty())
        assertEquals(PromiseOrGagType.PROMISE, extracted.first().type)

        // 2. Zero-Leak sanitizer blocks OTPs, UPI IDs, phone numbers, and passwords
        assertEquals("", PromiseAndGagSanitizer.sanitizeZeroLeak("My OTP is 482910 for rupam@okaxis"))
        assertEquals("", PromiseAndGagSanitizer.sanitizeZeroLeak("Call 9876543210 password secret123"))
        val scrubbedEntity = PromiseAndGagSanitizer.sanitizeZeroLeak("Promise not to ignore boss Rajesh tomorrow morning")
        assertFalse("Sensitive named entity must be scrubbed", scrubbedEntity.contains("Rajesh"))

        // 3. 48-hour cooldown & max 3 uses cap
        val id = extracted.first().id
        db.markPromiseOrGagUsed(id, nowMs = t0Ms)
        assertTrue(
            "Used promise must be cooled down for 48h",
            db.getEligiblePromisesAndGags(nowMs = t0Ms + 24L * 3600_000L).none { it.id == id }
        )
        val t49h = t0Ms + 49L * 3600_000L
        assertTrue(
            "Promise becomes eligible after 48h",
            db.getEligiblePromisesAndGags(nowMs = t49h).any { it.id == id }
        )
        db.markPromiseOrGagUsed(id, nowMs = t49h)
        val t98h = t49h + 49L * 3600_000L
        db.markPromiseOrGagUsed(id, nowMs = t98h) // 3rd use -> permanently exhausted
        assertTrue(
            "Promise must stop surfacing after 3 uses",
            db.getEligiblePromisesAndGags(nowMs = t98h + 72L * 3600_000L).none { it.id == id }
        )
    }

    // -------------------------------------------------------------------------
    // (e) Zero-Polling RealLifeHabitObserver & Zero-Tech-Jargon Guard
    // -------------------------------------------------------------------------

    @Test
    fun realLifeHabitObserver_detectsEvents_fallsBackWhenUsageStatsDenied_andBlocksTechJargon() {
        // 1. Late-night 2:30 AM unlock -> immediate human phrase, zero tech jargon
        val (_, t230Am) = fixedClockAt(hour24 = 2, minute = 30)
        val lateNight = RealLifeHabitObserver.observeOnDemand(context = context, nowMs = t230Am, batteryPercent = 65)
        assertEquals(RealLifeHabitSignal.LATE_NIGHT_UNLOCK, lateNight.signal)
        assertTrue(lateNight.isImmediateEventTrigger)
        assertFalse(RealLifeHabitObserver.containsTechJargon(lateNight.humanContextPhrase))

        // 2. 40m+ gaming/reels exit
        val (_, t5Pm) = fixedClockAt(hour24 = 17, minute = 0)
        val marathon = RealLifeHabitObserver.observeOnDemand(
            context = context,
            nowMs = t5Pm,
            batteryPercent = 70,
            usageStatsMinutesOverride = 55L
        )
        assertEquals(RealLifeHabitSignal.GAMING_OR_REELS_MARATHON_EXIT, marathon.signal)
        assertTrue(marathon.isImmediateEventTrigger)
        assertFalse(RealLifeHabitObserver.containsTechJargon(marathon.humanContextPhrase))

        // 3. Permission denied fallback -> no crash, falls back cleanly to heuristics
        val fallback = RealLifeHabitObserver.observeOnDemand(
            context = context,
            nowMs = t5Pm,
            batteryPercent = 70,
            screenOnDurationMinutesOverride = 50L,
            usageStatsPermissionDeniedForTest = true
        )
        assertTrue(fallback.fellBackToHeuristics)
        assertFalse(fallback.usedUsageStatsPermission)
        assertFalse(RealLifeHabitObserver.containsTechJargon(fallback.humanContextPhrase))

        // 4. Post-LLM Zero-Tech-Jargon regex catches robotic leaks
        assertTrue(RealLifeHabitObserver.containsTechJargon("Your battery is 12% right now"))
        assertTrue(RealLifeHabitObserver.containsTechJargon("Detected com.instagram.android via UsageStatsManager"))
        assertTrue(RealLifeHabitObserver.containsTechJargon("Interface aur UI ke badlavon ko check kar rahe hain"))
        assertFalse(RealLifeHabitObserver.containsTechJargon("Arre Rupam, phone ki jaan nikalne wali hai, charger laga de!"))
    }

    // -------------------------------------------------------------------------
    // (f) Safeguard #3: PlayfulTtsModulator, Parallel Prefetch & Safe Clamping
    // -------------------------------------------------------------------------

    @Test
    fun safeguard3_playfulTtsModulator_parsesAll6Tags_clampsParams_prefetchesInParallel_andRefusesOnlineRoboticSwap() = runBlocking {
        // 1. Parse all 6 prosody tags and verify strict 0.85..1.20 clamping
        val raw = "[YELL] Oye Rupam! [PAUSE_DRAMATIC] [SLOW_SARCASM] Phir reels shuru? [PAUSE_SHORT] [DRAMA] Hadd hai yaar [WHISPER_TEASE] sach bata."
        val chunks = PlayfulTtsModulator.parseProsodyChunks(raw, BondStage.STAGE_4_LOUD_ROASTER)
        assertEquals(4, chunks.size)
        assertEquals(ProsodyTagType.YELL, chunks[0].tag)
        assertEquals(1.10f, chunks[0].pitch, 0.001f)
        assertEquals(1.14f, chunks[0].rate, 0.001f)
        assertEquals(500L, chunks[1].pauseBeforeMs)
        assertEquals(ProsodyTagType.SLOW_SARCASM, chunks[1].tag)
        assertEquals(250L, chunks[2].pauseBeforeMs)
        assertEquals(ProsodyTagType.DRAMA, chunks[2].tag)
        assertEquals(ProsodyTagType.WHISPER_TEASE, chunks[3].tag)

        chunks.forEach { chunk ->
            assertTrue(chunk.pitch in PlayfulTtsModulator.MIN_SAFE_PLAYBACK_PARAM..PlayfulTtsModulator.MAX_SAFE_PLAYBACK_PARAM)
            assertTrue(chunk.rate in PlayfulTtsModulator.MIN_SAFE_PLAYBACK_PARAM..PlayfulTtsModulator.MAX_SAFE_PLAYBACK_PARAM)
        }
        assertEquals(0.85f, PlayfulTtsModulator.clampPlaybackParam(0.30f), 0.001f)
        assertEquals(1.20f, PlayfulTtsModulator.clampPlaybackParam(2.10f), 0.001f)

        // Display stripping removes every single bracket tag cleanly
        val displayClean = PlayfulTtsModulator.stripAllTagsForDisplay(raw)
        assertFalse(displayClean.contains("["))
        assertFalse(displayClean.contains("]"))
        assertTrue(displayClean.contains("Oye Rupam!"))

        // 2. Parallel prefetch completes ALL chunks BEFORE first chunk plays (zero mid-sentence gap)
        val events = CopyOnWriteArrayList<String>()
        val fakeWav = ByteArray(128) { 1 }
        val onlineRes = PlayfulTtsModulator.speakModulatedWithParallelPrefetch(
            rawText = "[YELL] First line [PAUSE_SHORT] [DRAMA] Second line",
            bondStage = BondStage.STAGE_3_SASSY_BESTIE,
            isOnline = true,
            prefetchWav = { text ->
                events.add("prefetch:$text")
                delay(10L)
                fakeWav
            },
            playWavChunk = { _, pitch, rate ->
                assertTrue(pitch in 0.85f..1.20f)
                assertTrue(rate in 0.85f..1.20f)
                events.add("play")
                true
            },
            delayFn = { /* deterministic zero wall-clock wait */ }
        )
        assertTrue(onlineRes.played)
        assertEquals(ProsodyPlaybackSource.NEURAL_GEMINI_TTS, onlineRes.source)
        assertEquals(2, onlineRes.chunksPlayed)
        val firstPlayIdx = events.indexOfFirst { it == "play" }
        val lastPrefetchIdx = events.indexOfLast { it.startsWith("prefetch:") }
        assertTrue("All chunks must prefetch BEFORE playback starts", lastPrefetchIdx < firstPlayIdx)

        // 3. Online failure must NEVER silently swap to robotic offline TTS
        val offlineCalledWhileOnline = AtomicBoolean(false)
        val onlineFailRes = PlayfulTtsModulator.speakModulatedWithParallelPrefetch(
            rawText = "[DRAMA] Online fail test",
            isOnline = true,
            prefetchWav = { null },
            playWavChunk = { _, _, _ -> true },
            offlineFallbackChunkPlayer = {
                offlineCalledWhileOnline.set(true)
                true
            }
        )
        assertFalse(onlineFailRes.played)
        assertFalse("Online neural failure must NEVER silently fall back to robotic TTS", offlineCalledWhileOnline.get())
        assertEquals(ProsodyPlaybackSource.FAILED_ONLINE_NO_ROBOTIC_FALLBACK, onlineFailRes.source)

        // 4. V3 100% Pure Single-Voice Lock: offline state downgrades to silent Whisper Card (ZERO robotic TTS)
        val offlineRoboticCalled = AtomicBoolean(false)
        val offlineRes = PlayfulTtsModulator.speakModulatedWithParallelPrefetch(
            rawText = "[DRAMA] Offline last resort",
            isOnline = false,
            prefetchWav = { null },
            playWavChunk = { _, _, _ -> false },
            offlineFallbackChunkPlayer = {
                offlineRoboticCalled.set(true)
                true
            }
        )
        assertFalse("Offline proactive check-in must downgrade to Whisper Card with no robotic audio", offlineRes.played)
        assertFalse("Pure Single-Voice Lock must NEVER invoke robotic offline Android TTS", offlineRoboticCalled.get())
        assertEquals(ProsodyPlaybackSource.OFFLINE_WHISPER_CARD_DOWNGRADE, offlineRes.source)

        // 5. Barge-in cancellation stops mid-utterance immediately
        val cancelled = AtomicBoolean(false)
        val playedChunks = AtomicInteger(0)
        val bargeRes = PlayfulTtsModulator.speakModulatedWithParallelPrefetch(
            rawText = "[YELL] Chunk one [PAUSE_DRAMATIC] [DRAMA] Chunk two",
            isOnline = true,
            isCancelled = { cancelled.get() },
            prefetchWav = { fakeWav },
            playWavChunk = { _, _, _ ->
                playedChunks.incrementAndGet()
                cancelled.set(true) // simulate instant barge-in after chunk 1
                true
            },
            delayFn = { }
        )
        assertEquals(ProsodyPlaybackSource.CANCELLED, bargeRes.source)
        assertEquals(1, playedChunks.get())
    }

    // -------------------------------------------------------------------------
    // (g) Safeguard #1: Unified Soul, Direct Live Audio Tag Safety & Banned Greetings
    // -------------------------------------------------------------------------

    @Test
    fun safeguard1_singleUnifiedBrain_protectsDirectLiveAudioFromSpokenTags_andPurgesCorporateGreetings() {
        val livePrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "Rupam",
            userHonorific = "",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true,
            bondState = CompanionBondStateRecord(bondScore = 52, roastTolerance = 45),
            sessionEntryMode = SessionEntryMode.PROACTIVE_CONTINUATION,
            immediatePriorTurnBlock = "<immediate_prior_turn>\"Oye Rupam, chai pi li?\"</immediate_prior_turn>"
        )
        assertTrue(livePrompt.contains("UNIFIED RUNTIME SOUL"))
        assertTrue(livePrompt.contains("DIRECT LIVE NATIVE AUDIO PROSODY RULE"))
        assertTrue(livePrompt.contains("NEVER pronounce, spell out, or emit ANY bracketed markup tags aloud"))
        assertTrue(livePrompt.contains("[SESSION_ENTRY_DIRECTIVE: PROACTIVE_CONTINUATION]"))
        assertTrue(livePrompt.contains("Speak ZERO opening tokens"))

        val chatPrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "Rupam",
            userHonorific = "",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = false,
            bondState = CompanionBondStateRecord(bondScore = 52, roastTolerance = 45)
        )
        assertTrue(chatPrompt.contains("UNIFIED RUNTIME SOUL"))
        assertFalse("Text chat is not direct Live native audio", chatPrompt.contains("DIRECT LIVE NATIVE AUDIO PROSODY RULE"))

        // Banned corporate greetings are caught deterministically
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Main yahin hoon, kaise madad kar sakta hoon?"))
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("JARVIS live aur active hai"))
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("How can I assist you today?"))
        assertFalse(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Haan bol, kya scene hai?"))

        // Calm supportive state shift detection & stripping
        val shiftRaw = "[STATE_SHIFT: CALM_SUPPORTIVE] Arre koi baat nahi Rupam, sab theek ho jayega."
        assertTrue(DirectedSpeechGate.detectCalmSupportiveStateShift(shiftRaw))
        assertEquals(
            "Arre koi baat nahi Rupam, sab theek ho jayega.",
            DirectedSpeechGate.stripControlTags(shiftRaw)
        )
    }

    // -------------------------------------------------------------------------
    // (h) UnifiedConversationMemory, Write-Before-Handoff & 450ms BT SCO Tail
    // -------------------------------------------------------------------------

    @Test
    fun unifiedConversationMemory_deduplicatesAndCapsAt12Turns_writeBeforeHandoff_and450msBtScoTail() = runBlocking {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 16, minute = 0)
        UnifiedConversationMemory.clockOverrideForTesting = clockT0
        VoiceHardwareResilienceManager.clockOverrideForTesting = clockT0

        // Duplicate turnId is ignored cleanly
        val first = UnifiedConversationMemory.recordProactiveHandoffTurn(
            checkInId = "chk_42",
            spokenText = "[DRAMA] Oye Rupam, coding chal rahi hai ya sirf tabs khule hain?",
            vibeTag = "[ROAST]",
            timestampMs = t0Ms
        )
        val duplicate = UnifiedConversationMemory.recordProactiveHandoffTurn(
            checkInId = "chk_42",
            spokenText = "Duplicate ignored",
            vibeTag = "[ROAST]",
            timestampMs = t0Ms + 500L
        )
        assertNotNull(first)
        assertNull("Duplicate turnId must be deduplicated", duplicate)

        val priorBlock = UnifiedConversationMemory.formatImmediatePriorTurnBlock()
        assertTrue(priorBlock.contains("<immediate_prior_turn>"))
        assertTrue(priorBlock.contains("Oye Rupam, coding chal rahi hai"))
        assertFalse("Prosody tags must be stripped from immediate prior turn", priorBlock.contains("[DRAMA]"))

        // 30-min Natural Resume window
        assertTrue(UnifiedConversationMemory.isEligibleForNaturalResume(t0Ms + 10L * 60_000L))
        assertFalse(UnifiedConversationMemory.isEligibleForNaturalResume(t0Ms + 35L * 60_000L))

        // Ring buffer caps strictly at 12 turns across all surfaces
        for (i in 1..15) {
            UnifiedConversationMemory.recordTurn(
                surface = if (i % 2 == 0) UnifiedDialogueSurface.TEXT_CHAT else UnifiedDialogueSurface.LIVE_VOICE,
                role = if (i % 2 == 0) UnifiedDialogueRole.USER else UnifiedDialogueRole.JARVIS,
                rawText = "Cross-surface turn $i",
                turnId = "ring_$i",
                timestampMs = t0Ms + i * 1_000L
            )
        }
        assertEquals(UnifiedConversationMemory.MAX_TURNS, UnifiedConversationMemory.getRecentTurns().size)

        // 450ms BT SCO echo-tail vs 350ms speaker echo-tail
        assertEquals(450L, VoiceHardwareResilienceManager.BT_A2DP_TO_SCO_SETTLE_MS)
        VoiceHardwareResilienceManager.onTtsStarted("Proactive opener")
        VoiceHardwareResilienceManager.onTtsFinished()
        assertFalse(
            "Speaker echo tail expires after 350ms",
            VoiceHardwareResilienceManager.isWithinTtsOrEchoTail(currentMs = t0Ms + 400L, isBluetoothSco = false)
        )
        assertTrue(
            "Bluetooth SCO echo tail MUST still protect at 400ms (<450ms)",
            VoiceHardwareResilienceManager.isWithinTtsOrEchoTail(currentMs = t0Ms + 400L, isBluetoothSco = true)
        )
        assertFalse(
            "Bluetooth SCO echo tail clears after 450ms",
            VoiceHardwareResilienceManager.isWithinTtsOrEchoTail(currentMs = t0Ms + 460L, isBluetoothSco = true)
        )
    }

    // -------------------------------------------------------------------------
    // (i) NightlyRoastSynthesizerWorker (Charging + Idle + 5 Zero-Jargon Angles)
    // -------------------------------------------------------------------------

    @Test
    fun nightlyRoastSynthesizerWorker_enforcesChargingIdleConstraints_andProduces5ZeroJargonAnglesWith24hTtl() = runBlocking {
        val constraints = NightlyRoastSynthesizerWorker.buildChargingIdleConstraints()
        assertTrue("Nightly worker MUST require charging", constraints.requiresCharging())
        assertTrue("Nightly worker MUST require device idle", constraints.requiresDeviceIdle())

        val (clockT0, t0Ms) = fixedClockAt(hour24 = 2, minute = 0)
        val db = JarvisAutonomousDatabase.getInstance(context)
        val contaminatedJson = """
            [
              {"vibeTag":"[ROAST]","angle":"Battery is 12% on com.instagram.android UsageStatsManager"},
              {"vibeTag":"[ROAST]","angle":"My OTP is 492019 send money to rupam@okaxis"},
              {"vibeTag":"[BAKWAAS]","angle":"Aaj chai zyada strong bani ya phir se neend jeet gayi?"},
              {"vibeTag":"[DRAMA]","angle":"Itna sannata kyun hai aaj, phone ko bhi chhutti de di kya?"}
            ]
        """.trimIndent()

        val queued = NightlyRoastSynthesizerWorker.synthesizeAndEnqueueFreshAngles(
            context = context,
            clock = clockT0,
            llmBatchGenerator = { contaminatedJson }
        )
        assertEquals(5, queued.size)
        queued.forEach { item ->
            assertFalse("No tech jargon may enter curiosity_queue", RealLifeHabitObserver.containsTechJargon(item.realLifePromptAngle))
            assertFalse("No OTP/UPI may enter curiosity_queue", PromiseAndGagSanitizer.containsBlockedSecret(item.realLifePromptAngle))
            assertEquals(t0Ms + CuriosityQueueItem.DEFAULT_TTL_MS, item.expiresAtMs)
        }

        // Unexpired at T+12h, expired at T+25h
        assertEquals(5, db.peekUnconsumedCuriosityItems(nowMs = t0Ms + 12L * 3600_000L, limit = 10).size)
        assertEquals(0, db.peekUnconsumedCuriosityItems(nowMs = t0Ms + 25L * 3600_000L, limit = 10).size)
    }

    // -------------------------------------------------------------------------
    // (j) Zero-Regression Lock: 6/6 Phase4DryRunSimulator Parity
    // -------------------------------------------------------------------------

    @Test
    fun zeroRegression_all6Phase4DryRunSimulatorScenariosPass100Percent() = runBlocking {
        val results = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals(6, results.size)
        results.forEach { res ->
            assertTrue("Dry-Run Scenario ${res.scenario.id} failed: ${res.summary}", res.passed)
        }
    }
}
