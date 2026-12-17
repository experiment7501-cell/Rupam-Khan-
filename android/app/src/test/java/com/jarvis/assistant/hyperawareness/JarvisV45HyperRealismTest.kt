package com.jarvis.assistant.hyperawareness

import android.app.Application
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.ui.components.LivingOrbMoodPreset
import com.jarvis.assistant.ui.components.resolveLivingOrbMoodPreset
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisV45HyperRealismTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisAutonomousDatabase.getInstance(context).clearAllData()
        UnifiedMemoryRepository.resetInstanceForTesting()
        ProactivePresenceEngine.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        LocalAcousticMoodSensor.clearForTesting()
        AffectiveHapticsEngine.clearForTesting()
        UnifiedConversationMemory.clearForTesting(context)
        BondEscalationEngine.clearForTesting()
        ConversationalHyperAwarenessEngine.enterStandbyIdle("v45_test_setup")
        JarvisGlobalArbitrator.clearForTesting()
        TypingRhythmSensor.clearForTesting()
        SubtextContradictionEngine.clearForTesting()
        EmpathyListeningLock.clearForTesting()
        HumanCadenceEngine.clearForTesting()
        LateNightCallPacer.clearForTesting()
        SocialContextShield.clearForTesting(context)
        VisualCoPresenceEngine.clearForTesting()
        QuietCoWorkingMode.clearForTesting(context)
        AmbientVibeOrchestrator.clearForTesting()
        SlangAndLoreEngine.clearForTesting()
        AutonomousDaydreamWorker.clearForTesting()
        BackgroundSurvivalLocks.clearForTesting(context)
    }

    @After
    fun tearDown() {
        UnifiedMemoryRepository.resetInstanceForTesting()
        ProactivePresenceEngine.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        LocalAcousticMoodSensor.clearForTesting()
        AffectiveHapticsEngine.clearForTesting()
        UnifiedConversationMemory.clearForTesting(context)
        BondEscalationEngine.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
        TypingRhythmSensor.clearForTesting()
        SubtextContradictionEngine.clearForTesting()
        EmpathyListeningLock.clearForTesting()
        HumanCadenceEngine.clearForTesting()
        LateNightCallPacer.clearForTesting()
        SocialContextShield.clearForTesting(context)
        VisualCoPresenceEngine.clearForTesting()
        QuietCoWorkingMode.clearForTesting(context)
        AmbientVibeOrchestrator.clearForTesting()
        SlangAndLoreEngine.clearForTesting()
        AutonomousDaydreamWorker.clearForTesting()
        BackgroundSurvivalLocks.clearForTesting(context)
    }

    private fun fixedClockAt(hour24: Int, minute: Int = 0, dayOffset: Long = 0L): Pair<Clock, Long> {
        val zone = ZoneId.of("Asia/Kolkata")
        val dt = LocalDate.of(2026, 6, 15).plusDays(dayOffset).atTime(hour24, minute).atZone(zone)
        val instant = dt.toInstant()
        return Clock.fixed(instant, zone) to instant.toEpochMilli()
    }

    // =========================================================================
    // (a) SQLite v18 Additive Migration, WAL, Busy Timeout, Encryption & Cascade
    // =========================================================================
    @Test
    fun sqliteV18_walBusyTimeout_encryptionAtRest_andAtomicDeleteCascade() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals("SQLite schema version must be additive v21", 21, JarvisAutonomousDatabase.DB_VERSION)

        val journalMode = db.querySqliteJournalMode()
        assertTrue(
            "SQLite WAL mode should be enabled (got: $journalMode)",
            journalMode.equals("wal", ignoreCase = true) || journalMode.equals("memory", ignoreCase = true)
        )
        assertTrue("SQLite busy_timeout should be configured >= 5000ms", db.querySqliteBusyTimeoutMs() >= 5000)

        val nowMs = System.currentTimeMillis()
        val memId = "mem_v45_startup_01"
        val repo = UnifiedMemoryRepository.getInstance(context)
        db.upsertEpisodicMemory(
            EpisodicMemoryRecord(
                id = memId,
                category = EpisodicMemoryCategory.PROJECT_HOBBY,
                factSummary = "Building an indie Android startup app",
                emotionalTone = EpisodicEmotionalTone.EXCITED,
                salienceScore = 0.9f,
                sourceType = EpisodicSourceType.DIRECT_CHAT,
                lastMentionedAtMillis = nowMs,
                createdAtMillis = nowMs,
                expiresAtMillis = nowMs + 7L * 24L * 3600_000L
            )
        )
        db.upsertLoreItem(
            LoreVaultRecord(
                id = "lore_startup_1",
                loreTitle = "Indie Android startup coffee chaos",
                summary = "Laughing at 2am debugging the indie Android startup build",
                laughTriggerCount = 3,
                lastReferencedAt = nowMs,
                anniversaryEpochDay = LocalDate.of(2026, 6, 15).toEpochDay()
            )
        )
        db.insertDaydreamSpark(
            DaydreamSparkRecord(
                id = "spark_startup_1",
                linkedMemoryIds = memId,
                sparkAngle = "What if we ship the indie Android startup prototype this Sunday?",
                expiresAt = nowMs + DaydreamSparkRecord.DEFAULT_TTL_MS,
                consumed = false
            )
        )
        db.upsertStoryArc(
            ActiveStoryArcRecord(
                id = "arc_startup_1",
                arcTitle = "Indie Android startup launch",
                status = StoryArcStatus.ONGOING,
                latestUpdate = "Polishing the indie Android startup screens",
                updatedAt = nowMs
            )
        )
        db.upsertFriendlyBet(
            FriendlyBetRecord(
                id = "bet_startup_1",
                betSummary = "Ship indie Android startup MVP by Friday",
                targetCheckTimeMillis = nowMs + 6L * 3600_000L,
                status = FriendlyBetStatus.ACTIVE,
                createdAt = nowMs
            )
        )
        db.insertMutualGrowthEntry(
            MutualGrowthRecord(
                id = "growth_startup_1",
                traitShiftSummary = "Learned to stay crisp during indie Android startup sprints",
                triggerContext = "indie Android startup sprint feedback",
                createdAtMillis = nowMs,
                lastMentionedAtMillis = 0L
            )
        )

        // Verify AES-256-GCM encryption at rest (raw SQLite column must NOT store plaintext)
        val rawCursor = db.readableDatabase.rawQuery("SELECT spark_angle_enc FROM daydream_sparks WHERE id = ?", arrayOf("spark_startup_1"))
        rawCursor.use {
            assertTrue(it.moveToFirst())
            val storedCipher = it.getString(0)
            assertFalse("Daydream spark must be encrypted at rest", storedCipher.contains("indie Android startup"))
        }

        // Verify Atomic Delete cascades across ALL V4.5 tables linked to that memory/fact
        repo.refresh()
        val entry = repo.unifiedMemories.value.firstOrNull { it.id == memId }
        assertNotNull("Episodic memory should be loaded in repository", entry)
        assertTrue(repo.deleteMemoryAtomically(entry!!))

        assertTrue("Lore matching deleted memory must cascade-delete", db.getAllLoreItems().isEmpty())
        assertTrue("Daydream sparks linked to deleted memory must cascade-delete", db.getUnconsumedDaydreamSparks(nowMs).isEmpty())
        assertTrue("Story arcs matching deleted memory must cascade-delete", db.getActiveStoryArcs(nowMs).isEmpty())
        assertNull("Friendly bet matching deleted memory must cascade-delete", db.getActiveFriendlyBet())
        assertTrue("Mutual growth matching deleted memory must cascade-delete", db.getAllMutualGrowthEntries().isEmpty())

        // Zero-Leak ambient rejection: OTPs/secrets never persist into slang or story arcs
        assertTrue(
            "OTP/secret utterance must never be learned as slang",
            SlangAndLoreEngine.observeUserUtteranceForSlang(db, "scene set hai my otp is 987654", nowMs).isEmpty()
        )
        assertNull(
            "Secret utterance must never create a story arc",
            StoryArcAndRhythmEngine.observeTurnForStoryArc(db, "working on my bank password reset 123456", nowMs)
        )
    }

    // =========================================================================
    // (b) Deterministic V4.5 Token-Budget Composer (<= 1350 tok) & Anti-Repeat
    // =========================================================================
    @Test
    fun tokenBudgetComposer_staysUnder1350_enforcesCaps_cleanSlateSir_andAntiRepeat() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val (_, nowMs) = fixedClockAt(18, 30)

        val hugeMemoryList = (1..20).map { idx ->
            "Long detailed episodic memory entry #$idx about studying distributed systems, robotics prototypes, and weekend trekking plans with friends"
        }
        val payload = UnifiedSoulStatePayload(
            surface = JarvisBrainSurface.TEXT_CHAT,
            userName = "",
            userHonorific = "Sir",
            language = AssistantLanguage.HINGLISH,
            bondState = CompanionBondStateRecord(
                bondScore = 70,
                highestUnlockedStage = 4
            ),
            groundedMemoryLines = hugeMemoryList,
            approvedSlangPhrases = listOf("scene set hai", "ekdum solid", "full vibe", "extra slang 4", "extra slang 5"),
            loreAndStoryArcLines = listOf("Lore 1", "Arc 2", "Extra Arc 3"),
            daydreamSparkHint = "Random thought about merging your robotics weekend build with chill lo-fi coding sessions",
            activeFriendlyBetLine = "Finish chapter 4 by 10pm tonight",
            mutualGrowthReflectionLine = "Learned to keep replies super crisp when you are in deep focus",
            microRitualCueLine = "Usual chai break ritual window",
            recentUnifiedDialogueBlock = "User: hey\nJarvis: haan bol\n".repeat(12)
        )

        val budgeted = UnifiedJarvisSoulProvider.composeV45BudgetedContext(payload)
        assertTrue(
            "Composed V4.5 context must strictly stay <= 1350 tokens (got ${budgeted.estimatedTokens})",
            budgeted.estimatedTokens <= UnifiedJarvisSoulProvider.MAX_V45_INJECTED_CONTEXT_TOKENS
        )
        assertTrue("Episodic memory cap <= 8", budgeted.episodicMemories.size <= UnifiedJarvisSoulProvider.MAX_V45_EPISODIC_ITEMS)
        assertTrue("Approved slang cap <= 3", budgeted.approvedSlang.size <= UnifiedJarvisSoulProvider.MAX_V45_SLANG_ITEMS)
        assertTrue("Lore + Story Arcs cap <= 2", budgeted.loreAndArcs.size <= UnifiedJarvisSoulProvider.MAX_V45_LORE_AND_ARC_ITEMS)

        val prompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(payload)
        assertFalse("Prompt must NEVER hardcode 'Rupam'", prompt.contains("Rupam", ignoreCase = true))
        assertTrue("Clean-slate Sir identity preserved", prompt.contains("Sir"))
        assertTrue("V2.5/V3 contract preserved: V3 affective engine block present", prompt.contains("V3 Affective Neurochemistry:"))

        // 7-day Mutual Growth anti-repeat gate
        MutualGrowthEngine.observeTurnForMutualGrowth(
            db = db,
            userText = "bhai seedha short mein bol, lecture mat de",
            bondStage = 3,
            nowMs = nowMs
        )
        val firstReflection = MutualGrowthEngine.getEligibleReflectionForPrompt(db, bondStage = 3, nowMs = nowMs, markMentioned = true)
        assertNotNull("First mutual growth reflection should be eligible", firstReflection)
        assertNull(
            "Second mutual growth reflection within 7 days must be blocked",
            MutualGrowthEngine.getEligibleReflectionForPrompt(db, bondStage = 3, nowMs = nowMs + 3L * 24L * 3600_000L)
        )
        assertNotNull(
            "Mutual growth reflection after 7+ days should unlock again",
            MutualGrowthEngine.getEligibleReflectionForPrompt(db, bondStage = 3, nowMs = nowMs + 8L * 24L * 3600_000L)
        )

        // 48-hour Micro-Ritual anti-repeat gate
        val zone = ZoneId.of("Asia/Kolkata")
        repeat(3) {
            StoryArcAndRhythmEngine.recordEnergySample(db, "evening chai time", 55f, nowMs, zone)
        }
        val firstRitual = StoryArcAndRhythmEngine.getEligibleMicroRitualCue(db, nowMs, zone, markAsFired = true)
        assertTrue("First micro-ritual should fire after >=3 samples", firstRitual.contains("chai"))
        assertEquals(
            "Micro-ritual must NOT repeat within 48 hours",
            "",
            StoryArcAndRhythmEngine.getEligibleMicroRitualCue(db, nowMs + 24L * 3600_000L, zone)
        )
        assertTrue(
            "Micro-ritual should be allowed again after 48 hours",
            StoryArcAndRhythmEngine.getEligibleMicroRitualCue(db, nowMs + 48L * 3600_000L, zone).isNotBlank()
        )
    }

    // =========================================================================
    // (c) TypingRhythmSensor, SubtextContradictionEngine & EmpathyListeningLock
    // =========================================================================
    @Test
    fun typingRhythmGuards_subtextContradiction_andEmpathyAntiFixItLock() {
        var t = 1_700_000_000_000L

        // Clipboard paste / bulk dictation (abs(delta) >= 8) must NOT trigger HEAVY_SELF_CENSOR
        TypingRhythmSensor.onDraftChanged("", "This is a long pasted paragraph from notes app", nowMillis = t)
        t += 7_000L
        val pasteSnap = TypingRhythmSensor.onDraftSubmitted(t)
        assertNotEquals(TypingRhythmCue.HEAVY_SELF_CENSOR, pasteSnap.cue)

        // Secret / OTP input must be suppressed cleanly
        TypingRhythmSensor.onDraftChanged("", "my otp is 482910", nowMillis = t)
        assertFalse("Secret draft must not report draftInProgress", TypingRhythmSensor.isDraftInProgress())

        // Genuine heavy self-censorship: type slowly, erase >= 18 chars over >= 6s
        t += 1_000L
        var buf = ""
        repeat(36) { idx ->
            val next = buf + ('a' + (idx % 26))
            TypingRhythmSensor.onDraftChanged(buf, next, nowMillis = t)
            buf = next
            t += 120L
        }
        repeat(24) {
            val next = buf.dropLast(1)
            TypingRhythmSensor.onDraftChanged(buf, next, nowMillis = t)
            buf = next
            t += 150L
        }
        val selfCensorSnap = TypingRhythmSensor.onDraftSubmitted(t)
        assertEquals(TypingRhythmCue.HEAVY_SELF_CENSOR, selfCensorSnap.cue)

        // Subtext contradiction: user says "I'm fine" after heavy self-censor or exhausted acoustics
        val subtext = SubtextContradictionEngine.evaluate(
            userText = "sab theek hai yaar, kuch nahi",
            acousticSnapshot = AcousticMoodSnapshot(mood = AcousticMoodFlag.EXHAUSTED, confidence = 0.85f),
            typingSnapshot = selfCensorSnap,
            nowMs = t
        )
        assertTrue("Dismissive surface + exhausted/self-censor must trigger subtext contradiction", subtext.contradictionDetected)

        // EmpathyListeningLock: locks into anti-fix-it mode until user explicitly asks for help
        val locked = EmpathyListeningLock.evaluate(
            userText = "sab theek hai yaar, kuch nahi",
            subtext = subtext,
            typingCue = selfCensorSnap.cue,
            nowMs = t
        )
        assertTrue("Anti-fix-it Empathy Lock must engage", locked.antiFixItMode)

        val unlocked = EmpathyListeningLock.evaluate(
            userText = "bhai ab tu hi bata kya karoon, koi solution bata",
            subtext = subtext,
            typingCue = TypingRhythmCue.CALM_FLOW,
            nowMs = t + 5_000L
        )
        assertFalse("Explicit help request must unlock Anti-fix-it Empathy Lock", unlocked.antiFixItMode)
        assertTrue(unlocked.explicitHelpRequested)
    }

    // =========================================================================
    // (d) Late-Night Call Pacer (23:00–03:00) & SocialContextShield (Wingman)
    // =========================================================================
    @Test
    fun lateNightCallPacer_andWingmanShield_repoStrip_and3hRestartSurvival() {
        val (lateClock, lateMs) = fixedClockAt(23, 45)
        LateNightCallPacer.clockOverrideForTesting = lateClock
        ConversationalHyperAwarenessEngine.resetToActiveDialogue("v45_late_night_call")

        assertEquals(
            "Late-night active voice timeout must extend to 25s",
            25_000L,
            LateNightCallPacer.resolveListenTimeoutMs(isLiveVoiceActive = true, nowMillis = lateMs)
        )
        assertEquals(
            "P1-P3 active must yield back to default 10s timeout",
            10_000L,
            LateNightCallPacer.resolveListenTimeoutMs(isLiveVoiceActive = true, isP1ToP3Active = true, nowMillis = lateMs)
        )
        // Fall-asleep guard: > 25s silence enters STANDBY_IDLE cleanly
        assertTrue(
            LateNightCallPacer.onSilenceElapsedMs(
                silenceDurationMs = 26_000L,
                isLiveVoiceActive = true,
                nowMillis = lateMs
            )
        )
        assertEquals(LiveVoiceAwarenessState.STANDBY_IDLE, ConversationalHyperAwarenessEngine.currentState)

        // Wingman Privacy Shield: voice activation, repository-level prompt hard-strip, and cold-restart survival
        val (_, t0) = fixedClockAt(20, 0)
        assertTrue(SocialContextShield.handleVoiceCue("doston ke saath hoon bhai", context, t0))
        assertTrue(SocialContextShield.isActive(t0))

        val stripped = UnifiedJarvisSoulProvider.composeV45BudgetedContext(
            UnifiedSoulStatePayload(
                surface = JarvisBrainSurface.LIVE_VOICE,
                groundedMemoryLines = listOf("Private breakup heartbreak memory"),
                approvedSlangPhrases = listOf("scene set hai"),
                loreAndStoryArcLines = listOf("Embarrassing roast inside joke"),
                daydreamSparkHint = "Private daydream thought",
                activeFriendlyBetLine = "Secret challenge",
                socialShieldActive = true
            )
        )
        assertTrue(stripped.socialShieldStripped)
        assertTrue("Wingman shield must strip ALL episodic memories", stripped.episodicMemories.isEmpty())
        assertTrue("Wingman shield must strip ALL lore/arcs", stripped.loreAndArcs.isEmpty())
        assertTrue("Wingman shield must strip ALL slang", stripped.approvedSlang.isEmpty())
        assertEquals("", stripped.daydreamSpark)
        assertEquals("", stripped.activeFriendlyBet)

        // Simulate cold process restart within 3h TTL -> shield MUST stay active
        SocialContextShield.deactivate(context = null, reason = "simulate_in_memory_wipe")
        assertFalse(SocialContextShield.isActive(t0 + 30L * 60_000L))
        val rehydratedWithinTtl = SocialContextShield.hydrateFromDisk(context, nowMillis = t0 + 60L * 60_000L)
        assertTrue("Wingman shield must survive cold restart within 3h TTL", rehydratedWithinTtl.active)

        // Simulate restart AFTER 3h TTL -> shield MUST auto-expire
        val rehydratedExpired = SocialContextShield.hydrateFromDisk(context, nowMillis = t0 + 3L * 3600_000L + 5_000L)
        assertFalse("Wingman shield must expire after 3h TTL", rehydratedExpired.active)
    }

    // =========================================================================
    // (e) HumanCadenceEngine (CadenceGate 0% in emergencies/utility/empathy) & FuzzyTime
    // =========================================================================
    @Test
    fun humanCadenceGate_andFuzzyTimeFormatter_zeroRawTimestamps() {
        // Strictly disabled (0%) in P1-P3, utility commands, and deep empathy
        assertFalse(HumanCadenceEngine.evaluateCadenceGate(isP1ToP3Active = true).enabled)
        assertFalse(HumanCadenceEngine.evaluateCadenceGate(userText = "set an alarm for 6am").enabled)
        assertFalse(HumanCadenceEngine.evaluateCadenceGate(dominantDrive = DominantInternalDrive.DEEP_EMPATHY).enabled)
        assertFalse(HumanCadenceEngine.evaluateCadenceGate(antiFixItMode = true).enabled)

        // Casual dialogue caps self-corrections to at most once every 5 turns
        val firstCasual = HumanCadenceEngine.evaluateCadenceGate(userText = "aaj ka mausam mast hai")
        assertTrue(firstCasual.enabled)
        assertTrue(firstCasual.allowSelfCorrectionThisTurn)
        repeat(4) {
            val next = HumanCadenceEngine.evaluateCadenceGate(userText = "aur bata kya chal raha")
            assertFalse("Self-correction must stay throttled for 4 subsequent turns", next.allowSelfCorrectionThisTurn)
        }
        val fifth = HumanCadenceEngine.evaluateCadenceGate(userText = "kal movie dekhne chalein")
        assertTrue("5th casual turn may allow subtle self-correction again", fifth.allowSelfCorrectionThisTurn)

        // FuzzyTimeFormatter: natural conversational phrases with zero ISO dates or raw clock times
        val zone = ZoneId.of("Asia/Kolkata")
        val (_, nowMs) = fixedClockAt(21, 0)
        val samples = listOf(
            FuzzyTimeFormatter.formatCasualFuzzyTime(nowMs - 10L * 60_000L, nowMs, zone),
            FuzzyTimeFormatter.formatCasualFuzzyTime(nowMs - 24L * 3600_000L, nowMs, zone),
            FuzzyTimeFormatter.formatCasualFuzzyTime(nowMs - 3L * 24L * 3600_000L, nowMs, zone),
            FuzzyTimeFormatter.formatCasualFuzzyTime(nowMs - 8L * 24L * 3600_000L, nowMs, zone)
        )
        samples.forEach { phrase ->
            assertTrue("Fuzzy phrase must not be blank", phrase.isNotBlank())
            assertFalse("Fuzzy phrase must NEVER leak raw date/clock timestamp: $phrase", FuzzyTimeFormatter.containsRawTimestampLeak(phrase))
        }
    }

    // =========================================================================
    // (f) VisualCoPresenceEngine (Voice-Only, Privacy Firewall, 60s TTL, 1500ms Throttle)
    // =========================================================================
    @Test
    fun visualCoPresence_voiceOnly_privacyFirewall_60sTtl_and1500msThrottle() {
        var t = 1_700_000_000_000L
        assertFalse("Visual Co-Presence must be OFF by default", VisualCoPresenceEngine.currentState.active)

        // Permanent Privacy Firewall blocks GPay, PhonePe, Paytm, Bitwarden, and FLAG_SECURE windows
        val blockedPackages = listOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.x8bit.bitwarden"
        )
        blockedPackages.forEach { pkg ->
            val res = VisualCoPresenceEngine.handleVoiceCue(
                transcript = "dekh toh bhai screen dekh",
                foregroundPackage = pkg,
                nowMillis = t
            )
            assertTrue("Privacy firewall must block $pkg", res.privacyBlocked)
            assertEquals(VisualCoPresenceEngine.PRIVACY_REFUSAL_LINE, res.replyOverride)
            assertFalse("Visual session must remain OFF when blocked", VisualCoPresenceEngine.currentState.active)
        }

        val secureFlagRes = VisualCoPresenceEngine.handleVoiceCue(
            transcript = "screen dekh",
            foregroundPackage = "com.example.notes",
            isFlagSecureWindow = true,
            nowMillis = t
        )
        assertTrue("FLAG_SECURE window must be blocked", secureFlagRes.privacyBlocked)

        // Allowed non-private screen starts cleanly & enforces >= 1500ms throttle
        val started = VisualCoPresenceEngine.handleVoiceCue(
            transcript = "dekh toh bhai meri screen dekh",
            foregroundPackage = "com.instagram.android",
            nowMillis = t
        )
        assertTrue(started.handled)
        assertEquals(VisualCoPresenceMode.SCREEN_A11Y, started.mode)
        assertTrue(VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = t).first)
        assertFalse("Screenshots within < 1500ms must be throttled", VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = t + 800L).first)
        assertTrue("Screenshots after >= 1500ms must succeed", VisualCoPresenceEngine.canCaptureAccessibilityScreenshot("com.instagram.android", nowMillis = t + 1_600L).first)

        // Explicit RAM-only release executes in finally
        val released = AtomicBoolean(false)
        VisualCoPresenceEngine.withTransientFrameCleanup(onReleaseFrame = { released.set(true) }) { "frame_processed" }
        assertTrue("Frame release callback must always execute", released.get())

        // Hard 60-second inactivity auto-kill TTL
        assertTrue(
            "Visual Co-Presence must auto-kill after 60s inactivity",
            VisualCoPresenceEngine.checkAndEnforceHardTtl(t + 62_000L)
        )
        assertFalse(VisualCoPresenceEngine.currentState.active)
    }

    // =========================================================================
    // (g) Slang, Friendly Bets, Quiet Co-Working & AutonomousDaydreamWorker
    // =========================================================================
    @Test
    fun slangPromotion_friendlyBetsCaps_quietCoWorking_andDaydreamWorkerConstraints() = runBlocking {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val (day1Clock, day1Ms) = fixedClockAt(18, 0, dayOffset = 0)
        val (_, day2Ms) = fixedClockAt(19, 0, dayOffset = 1)

        // Slang requires >= 3 uses across >= 2 distinct days
        SlangAndLoreEngine.observeUserUtteranceForSlang(db, "aaj scene set hai", day1Ms)
        SlangAndLoreEngine.observeUserUtteranceForSlang(db, "ekdum scene set hai", day1Ms + 60_000L)
        assertTrue("2 uses on same day must NOT approve slang yet", db.getApprovedSharedSlang().isEmpty())
        SlangAndLoreEngine.observeUserUtteranceForSlang(db, "bhai full scene set hai", day2Ms)
        assertEquals(listOf("scene set hai"), db.getApprovedSharedSlang().map { it.phrase })

        // Anti-cringe cap: max 1 slang echo every 3 turns
        assertTrue(SlangAndLoreEngine.canUseSlangThisTurn())
        SlangAndLoreEngine.recordTurnForAntiCringe(jarvisUsedSlang = true, db = db, usedPhrase = "scene set hai", nowMs = day2Ms)
        assertFalse(SlangAndLoreEngine.canUseSlangThisTurn())
        repeat(3) { SlangAndLoreEngine.recordTurnForAntiCringe(jarvisUsedSlang = false) }
        assertTrue(SlangAndLoreEngine.canUseSlangThisTurn())

        // Friendly Bets: Stage 2–5 only, max 1 active, max 1 per 24h, blocked in empathy/Wingman
        assertNull(FriendlyBetsEngine.tryCreateBet(db, "Finish slides tonight", bondStage = 1, targetCheckTimeMillis = day2Ms + 3600_000L, nowMs = day2Ms))
        assertNull(FriendlyBetsEngine.tryCreateBet(db, "Finish slides tonight", bondStage = 3, targetCheckTimeMillis = day2Ms + 3600_000L, antiFixItMode = true, nowMs = day2Ms))
        val bet1 = FriendlyBetsEngine.tryCreateBet(db, "Finish slides tonight", bondStage = 3, targetCheckTimeMillis = day2Ms + 3600_000L, nowMs = day2Ms)
        assertNotNull(bet1)
        assertNull("Second simultaneous bet must be blocked", FriendlyBetsEngine.tryCreateBet(db, "Run 5km tomorrow", bondStage = 3, targetCheckTimeMillis = day2Ms + 7200_000L, nowMs = day2Ms + 10_000L))
        db.updateFriendlyBetStatus(bet1!!.id, FriendlyBetStatus.WON)
        assertNull("Second bet within 24h must be blocked", FriendlyBetsEngine.tryCreateBet(db, "Run 5km tomorrow", bondStage = 3, targetCheckTimeMillis = day2Ms + 7200_000L, nowMs = day2Ms + 2L * 3600_000L))

        // Quiet Co-Working: voice enter, 0-token single 60m nudge, restart rehydration
        assertTrue(QuietCoWorkingMode.handleVoiceCue("bhai bas paas reh, kaam kar raha hoon", context, day2Ms))
        assertTrue(QuietCoWorkingMode.isActive)
        assertNull("No hydration nudge before 60m", QuietCoWorkingMode.pollGentleHydrationNudge(context, day2Ms + 30L * 60_000L))
        val nudge = QuietCoWorkingMode.pollGentleHydrationNudge(context, day2Ms + 61L * 60_000L)
        assertNotNull("Single gentle 60m nudge should fire", nudge)
        assertNull("Hydration nudge must fire at most ONCE per session", QuietCoWorkingMode.pollGentleHydrationNudge(context, day2Ms + 125L * 60_000L))
        QuietCoWorkingMode.exit(context = null)
        assertTrue("Quiet Co-Working must survive cold restart", QuietCoWorkingMode.hydrateFromDisk(context).active)

        // AutonomousDaydreamWorker: charging+idle constraints, Battery Saver skip, 48h TTL
        val constraints = AutonomousDaydreamWorker.buildChargingIdleConstraints()
        assertTrue(constraints.requiresCharging())
        assertTrue(constraints.requiresDeviceIdle())

        db.upsertEpisodicMemory(
            EpisodicMemoryRecord(
                id = "mem_daydream_a",
                category = EpisodicMemoryCategory.PREFERENCE,
                factSummary = "Loves rainy rooftop coffee evenings",
                emotionalTone = EpisodicEmotionalTone.POSITIVE,
                salienceScore = 0.85f,
                sourceType = EpisodicSourceType.DIRECT_CHAT,
                lastMentionedAtMillis = day1Ms,
                createdAtMillis = day1Ms,
                expiresAtMillis = day1Ms + 10L * 24L * 3600_000L
            )
        )
        db.upsertEpisodicMemory(
            EpisodicMemoryRecord(
                id = "mem_daydream_b",
                category = EpisodicMemoryCategory.PROJECT_HOBBY,
                factSummary = "Learning acoustic guitar chords on weekends",
                emotionalTone = EpisodicEmotionalTone.EXCITED,
                salienceScore = 0.85f,
                sourceType = EpisodicSourceType.DIRECT_CHAT,
                lastMentionedAtMillis = day1Ms,
                createdAtMillis = day1Ms,
                expiresAtMillis = day1Ms + 10L * 24L * 3600_000L
            )
        )

        AutonomousDaydreamWorker.batterySaverOverrideForTesting = true
        assertTrue(
            "Daydream worker must skip when Battery Saver is ON",
            AutonomousDaydreamWorker.synthesizeDaydreamSparks(context, day1Clock).isEmpty()
        )
        AutonomousDaydreamWorker.batterySaverOverrideForTesting = false
        val sparks = AutonomousDaydreamWorker.synthesizeDaydreamSparks(context, day1Clock)
        assertTrue("Daydream worker should synthesize 1-2 sparks when charging & idle", sparks.size in 1..2)
        assertTrue(
            "Expired sparks (>48h) must be pruned",
            db.getUnconsumedDaydreamSparks(day1Ms + DaydreamSparkRecord.DEFAULT_TTL_MS + 60_000L).isEmpty()
        )
    }

    // =========================================================================
    // (h) SAFEGUARD #1 — 3-Tier Background Survival & Ephemeral Native Voice
    // =========================================================================
    @Test
    fun safeguard1_ephemeralVoice_micFgsGuard_audioFocus_unlockDebounce_429AndMemorySurvival() = runBlocking {
        // 1. Background Mic FGS Crash Guard (API 35-37 Safe)
        assertFalse(BackgroundSurvivalLocks.canStartMicrophoneForegroundService(isAppInForeground = false, isDeviceLocked = false))
        assertFalse(BackgroundSurvivalLocks.canStartMicrophoneForegroundService(isAppInForeground = true, isDeviceLocked = true))
        assertFalse(BackgroundSurvivalLocks.shouldAutoOpenBackgroundMic(isAppInForeground = false, isDeviceLocked = false))
        assertTrue(BackgroundSurvivalLocks.canStartMicrophoneForegroundService(isAppInForeground = true, isDeviceLocked = false))

        // 2. Game / VoIP / Active-Media Audio-Focus Guard -> downgrades to Whisper Card
        val inGameVoip = BackgroundSurvivalLocks.speakEphemeralProactiveNativeVoice(
            context = context,
            rawProsodyText = "Paani pee le bhai",
            audioModeOverride = AudioManager.MODE_IN_COMMUNICATION,
            isMusicActiveOverride = false
        )
        assertFalse(inGameVoip.spoken)
        assertEquals(EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_AUDIO_BUSY, inGameVoip.outcome)

        val inMusic = BackgroundSurvivalLocks.speakEphemeralProactiveNativeVoice(
            context = context,
            rawProsodyText = "Paani pee le bhai",
            audioModeOverride = AudioManager.MODE_NORMAL,
            isMusicActiveOverride = true
        )
        assertFalse(inMusic.spoken)
        assertEquals(EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_AUDIO_BUSY, inMusic.outcome)

        // 3. Ephemeral One-Shot Native Voice: locked Gemini voice ID + audio focus ALWAYS abandoned in finally
        val focusEvents = mutableListOf<String>()
        BackgroundSurvivalLocks.audioFocusObserverForTesting = { focusEvents.add(it) }

        val spokenOk = BackgroundSurvivalLocks.speakEphemeralProactiveNativeVoice(
            context = context,
            rawProsodyText = "Arre bhai thoda break le le",
            audioModeOverride = AudioManager.MODE_NORMAL,
            isMusicActiveOverride = false,
            ephemeralSpeaker = { _, voiceId, _ ->
                assertEquals(AssistantPersonality.LIVE_VOICE_NAME, voiceId)
                ProsodyPlaybackResult(played = true, source = ProsodyPlaybackSource.NEURAL_GEMINI_TTS)
            }
        )
        assertTrue(spokenOk.spoken)
        assertEquals(EphemeralVoiceOutcome.SPOKEN_NATIVE_GEMINI, spokenOk.outcome)
        assertTrue("Audio focus must be requested and abandoned", focusEvents.contains("REQUEST_TRANSIENT_MAY_DUCK") && focusEvents.contains("ABANDON_AUDIO_FOCUS"))

        // 4. Timeout falls back cleanly to Whisper Card (ZERO robotic Android TTS) & still abandons audio focus
        focusEvents.clear()
        val timedOut = BackgroundSurvivalLocks.speakEphemeralProactiveNativeVoice(
            context = context,
            rawProsodyText = "Hello",
            timeoutMs = 500L,
            audioModeOverride = AudioManager.MODE_NORMAL,
            isMusicActiveOverride = false,
            ephemeralSpeaker = { _, _, _ ->
                delay(1_200L)
                ProsodyPlaybackResult(played = true, source = ProsodyPlaybackSource.NEURAL_GEMINI_TTS)
            }
        )
        assertFalse(timedOut.spoken)
        assertEquals(EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_TIMEOUT, timedOut.outcome)
        assertTrue("Audio focus must ALWAYS be abandoned in finally even on timeout", focusEvents.contains("ABANDON_AUDIO_FOCUS"))

        // 5. Unlock Debounce (>= 8000ms dwell)
        val tUnlock = 1_700_000_000_000L
        BackgroundSurvivalLocks.recordUserPresentUnlock(context, tUnlock)
        assertFalse("Must defer proactive speech within < 8s of unlock", BackgroundSurvivalLocks.hasSatisfiedUnlockDwell(tUnlock + 3_000L))
        assertTrue("May speak after >= 8s dwell post-unlock", BackgroundSurvivalLocks.hasSatisfiedUnlockDwell(tUnlock + 8_500L))

        // 6. Persistent HTTP 429 Shield & UnifiedConversationMemory cold-restart rehydration
        val cooldownUntil = ProactivePresenceEngine.recordHttp429RateLimit(atMs = tUnlock, context = context)
        assertTrue(cooldownUntil > tUnlock)
        UnifiedConversationMemory.recordTurn(
            surface = UnifiedDialogueSurface.TEXT_CHAT,
            role = UnifiedDialogueRole.USER,
            rawText = "Surviving cold process death cleanly",
            timestampMs = tUnlock,
            contextForBondEvolution = context
        )
        // Wipe RAM only (simulating Android process kill) then rehydrate
        ProactivePresenceEngine.clearForTesting()
        UnifiedConversationMemory.clearForTesting(context = null)
        assertTrue(UnifiedConversationMemory.getRecentTurns().isEmpty())

        BackgroundSurvivalLocks.rehydrateAllAfterProcessRestart(context, nowMillis = tUnlock + 60_000L)
        assertEquals("HTTP 429 cooldown must survive process restart", cooldownUntil, ProactivePresenceEngine.getHttp429CooldownUntilMs())
        assertTrue(
            "UnifiedConversationMemory must survive process restart",
            UnifiedConversationMemory.getRecentTurns().any { it.text.contains("Surviving cold process death") }
        )
    }

    // =========================================================================
    // (i) SAFEGUARD #2 — Polished Automatic YouTube Vibe Handoff + Breathing Pacer
    // =========================================================================
    @Test
    fun safeguard2_automaticYoutubeVibeHandoffGuardrails_andCalmOrbPreset() {
        val launchCount = AtomicInteger(0)
        AmbientVibeOrchestrator.youtubeLauncherOverrideForTesting = { _, _ ->
            launchCount.incrementAndGet()
            true
        }
        val t0 = 1_700_000_000_000L

        // Arm calm sanctuary due to genuine stress/exhaustion
        AmbientVibeOrchestrator.activateCalmSanctuaryForStress(isStressOrExhaustion = true)
        assertEquals(
            "Calm sanctuary must shift Living Orb to Deep-Teal/Warm-Amber preset",
            LivingOrbMoodPreset.AMBIENT_CALM_TEAL_AMBER,
            resolveLivingOrbMoodPreset(
                affectiveState = JarvisAffectiveStateRecord(),
                bioClockPhase = BioClockPhase.SHARP_DAY,
                ambientCalmAuraActive = true
            )
        )

        // Guardrail 1: Blocked if user is actively typing a draft
        TypingRhythmSensor.onDraftChanged("", "still typing...", nowMillis = t0)
        val blockedDraft = AmbientVibeOrchestrator.onReassuringReplyCompleted(
            context = context,
            isP1ToP3OrCallActive = false,
            isMediaAlreadyPlaying = false,
            nowMillis = t0
        )
        assertFalse(blockedDraft.launched)
        assertEquals("typing_draft_in_progress", blockedDraft.reason)
        TypingRhythmSensor.onDraftSubmitted(t0 + 1_000L)

        // Guardrail 2: Blocked if Wingman SocialContextShield is active
        SocialContextShield.activate(context, "doston_ke_saath", nowMillis = t0)
        val blockedWingman = AmbientVibeOrchestrator.onReassuringReplyCompleted(
            context = context,
            isP1ToP3OrCallActive = false,
            isMediaAlreadyPlaying = false,
            nowMillis = t0 + 2_000L
        )
        assertFalse(blockedWingman.launched)
        assertEquals("social_context_shield_active", blockedWingman.reason)
        SocialContextShield.deactivate(context)

        // Re-arm and verify clean automatic handoff right AFTER reassuring reply finishes
        AmbientVibeOrchestrator.activateCalmSanctuaryForStress(isStressOrExhaustion = true)
        val launched = AmbientVibeOrchestrator.onReassuringReplyCompleted(
            context = context,
            isP1ToP3OrCallActive = false,
            isMediaAlreadyPlaying = false,
            nowMillis = t0 + 5_000L
        )
        assertTrue("Automatic chill YouTube handoff must fire when all guardrails clear", launched.launched)
        assertEquals(1, launchCount.get())

        // Guardrail 3: Strict >= 2-hour cooldown per stress episode
        AmbientVibeOrchestrator.activateCalmSanctuaryForStress(isStressOrExhaustion = true)
        val blockedCooldown = AmbientVibeOrchestrator.onReassuringReplyCompleted(
            context = context,
            isP1ToP3OrCallActive = false,
            isMediaAlreadyPlaying = false,
            nowMillis = t0 + 30L * 60_000L
        )
        assertFalse(blockedCooldown.launched)
        assertEquals("episode_2h_cooldown_active", blockedCooldown.reason)

        // After >= 2h cooldown expires, next stress episode may launch again
        AmbientVibeOrchestrator.activateCalmSanctuaryForStress(isStressOrExhaustion = true)
        val launchedAfter2h = AmbientVibeOrchestrator.onReassuringReplyCompleted(
            context = context,
            isP1ToP3OrCallActive = false,
            isMediaAlreadyPlaying = false,
            nowMillis = t0 + 2L * 3600_000L + 10_000L
        )
        assertTrue(launchedAfter2h.launched)
        assertEquals(2, launchCount.get())

        // Acoustic suppression window during tactile breathing pacer
        LocalAcousticMoodSensor.suppressForWindowMs(4_300L, nowMillis = t0)
        assertTrue(LocalAcousticMoodSensor.isHapticSuppressed(t0 + 4_000L))
        assertFalse(LocalAcousticMoodSensor.isHapticSuppressed(t0 + 4_400L))
    }

    // =========================================================================
    // (j) Zero-Regression Lock: 6/6 Phase4DryRunSimulator Scenarios Pass
    // =========================================================================
    @Test
    fun zeroRegression_phase4DryRunSimulator_all6ScenariosPass() {
        val results = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals("All 6 Phase 4 Dry-Run scenarios must run", 6, results.size)
        val failed = results.filterNot { it.passed }
        assertTrue(
            "All 6 Phase 4 Dry-Run scenarios must pass without regression; failed: ${failed.map { it.scenario.id }}",
            failed.isEmpty()
        )
    }
}
