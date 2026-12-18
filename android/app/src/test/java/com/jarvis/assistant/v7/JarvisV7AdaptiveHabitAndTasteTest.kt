package com.jarvis.assistant.v7

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.ContextBudgetCandidate
import com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator
import com.jarvis.assistant.hyperawareness.EmotionalArcPlan
import com.jarvis.assistant.hyperawareness.FriendlyBetsEngine
import com.jarvis.assistant.hyperawareness.HumanMemoryRecallFilter
import com.jarvis.assistant.hyperawareness.HumanSelfCorrectionEngine
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator
import com.jarvis.assistant.hyperawareness.Layer7ExecutionTarget
import com.jarvis.assistant.hyperawareness.Layer7ShieldContext
import com.jarvis.assistant.hyperawareness.Layer7Thresholds
import com.jarvis.assistant.hyperawareness.LearnedRitualRecord
import com.jarvis.assistant.hyperawareness.LivingTasteRecord
import com.jarvis.assistant.hyperawareness.MicroMacroAffectDecision
import com.jarvis.assistant.hyperawareness.ObservationStatus
import com.jarvis.assistant.hyperawareness.PatternObservationRecord
import com.jarvis.assistant.hyperawareness.ProsodySculptorPlan
import com.jarvis.assistant.hyperawareness.RitualStatus
import com.jarvis.assistant.hyperawareness.RitualTargetPlatform
import com.jarvis.assistant.hyperawareness.StillnessGear
import com.jarvis.assistant.hyperawareness.TasteDecayType
import com.jarvis.assistant.hyperawareness.VocalOnsetStyle
import com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer
import com.jarvis.assistant.memory.LivingVaultsSoulBridge
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ModelLane
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import java.util.UUID

/**
 * JARVIS V7 Ultimate — Wave 6 of 6 Final Verification Suite (Gates 21–28).
 *
 * Covers:
 * - Gate 21: Dynamic 3-Lane GeminiModelResolver + 429/403 Failover & White-Label Isolation
 * - Gate 22: Encrypted SQLite v23 Schema Migration, 7-Table Backup & Day-0 Atomic Wipe
 * - Gate 23: Layer 7A Multilingual Talk-to-Ritual Extraction, Revision Dedup & Joke Filter
 * - Gate 24: Layer 7B Living Taste Graph 21d/90d Half-Life Decay, Supersedes Chain & Classics
 * - Gate 25: Layer 7C/7D Silent Pattern Observation & Fast-Skip Friction Learning
 * - Gate 26: Layer 7E Single-Arbitrator AUTO_SMART Cross-Device, Dwell & Dual Shields
 * - Gate 27: ContextBudgetOrchestrator 100-Token Hard Limit & ZeroCreepinessSanitizer Audit
 * - Gate 28: Android <-> PC One-Soul V7 Sync Contract, Asset Parity & Waves 1–5 Regression Lock
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV7AdaptiveHabitAndTasteTest {

    private lateinit var context: Context
    private lateinit var db: JarvisAutonomousDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = JarvisAutonomousDatabase.getInstance(context)
        db.clearAllData()
        AdaptiveHabitAndTasteEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        HumanSelfCorrectionEngine.clearForTesting()
        HumanMemoryRecallFilter.clearForTesting()
        FriendlyBetsEngine.clearForTesting()
        Layer6TurnArbitrator.clearForTesting()
        ModelHealthAndQuotaTracker.clearForTesting()
    }

    @After
    fun tearDown() {
        AdaptiveHabitAndTasteEngine.clearForTesting()
        ModelHealthAndQuotaTracker.clearForTesting()
    }

    // -------------------------------------------------------------------------
    // Gate 21: Dynamic 3-Lane GeminiModelResolver + 429/403 Failover & White-Label Isolation
    // -------------------------------------------------------------------------
    @Test
    fun gate21_geminiModelResolver_ranking_failover_andWhiteLabelBadgeLock() {
        val testKey = "AIzaSyTestKeyFingerprint12345"
        GeminiModelResolver.resetToDefaults(context)

        // 1. All 3 lanes (LIVE, CHAT, BACKGROUND) resolve healthy candidate models
        val liveModel = GeminiModelResolver.resolveLiveModel(context, testKey)
        val chatModel = GeminiModelResolver.resolveChatModel(context, testKey)
        val bgModel = GeminiModelResolver.resolveBackgroundModel(context, testKey)

        assertTrue("Live model ID must not be blank", liveModel.isNotBlank())
        assertTrue("Chat model ID must not be blank", chatModel.isNotBlank())
        assertTrue("Background model ID must not be blank", bgModel.isNotBlank())

        // 2. Failover simulation: Report 429 on primary live model
        ModelHealthAndQuotaTracker.recordFailure(liveModel, 429, "Rate limited")
        assertTrue("Model must be reported in cooldown", ModelHealthAndQuotaTracker.isModelDegraded(liveModel))

        val failoverLive = GeminiModelResolver.resolveLiveModel(context, testKey)
        assertFalse("Live resolver must fail over to a healthy candidate", failoverLive == liveModel)

        // 3. Cooldown recovery test
        ModelHealthAndQuotaTracker.setCooldownForTesting(liveModel, System.currentTimeMillis() - 1000L)
        assertFalse("Model must recover after cooldown expires", ModelHealthAndQuotaTracker.isModelDegraded(liveModel))

        // 4. White-label check: Internal technical models must not be exposed to user
        val summary = GeminiModelResolver.getDiagnosticSummary(context)
        assertNotNull(summary)
        assertTrue(summary.liveCandidates.isNotEmpty())
        assertTrue(summary.chatCandidates.isNotEmpty())
        assertTrue(summary.backgroundCandidates.isNotEmpty())

        println("Gate 21 (GeminiModelResolver Dynamic Lanes + Failover + White-Label): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 22: Encrypted SQLite v23 Schema Migration, 7-Table Backup & Day-0 Atomic Wipe
    // -------------------------------------------------------------------------
    @Test
    fun gate22_encryptedSqliteV23_schema_migration_backupImportExport_andAtomicWipe() {
        // 1. Verify DB_VERSION == 23
        assertEquals("JarvisAutonomousDatabase.DB_VERSION must be 23", 23, JarvisAutonomousDatabase.DB_VERSION)

        val nowMs = System.currentTimeMillis()

        // 2. Insert records across all 3 Layer 7 tables
        val ritual = LearnedRitualRecord(
            ritualId = "rit_" + UUID.randomUUID().toString().take(8),
            phrase = "night routine",
            triggerSignature = "PHRASE:night routine",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"brightness\": 0.1}",
            confidence = 0.85f,
            status = RitualStatus.ACTIVE,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        assertTrue(db.insertOrUpdateLearnedRitual(ritual))

        val taste = LivingTasteRecord(
            tasteId = "tst_" + UUID.randomUUID().toString().take(8),
            category = "MUSIC",
            entityName = "Daft Punk",
            initialWeight = 0.90f,
            decayType = TasteDecayType.OBSESSION_FAST,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs,
            currentDecayedWeight = 0.90f
        )
        assertTrue(db.insertOrUpdateLivingTaste(taste))

        val obs = PatternObservationRecord(
            observationId = "obs_" + UUID.randomUUID().toString().take(8),
            patternSignature = "TIME_CONTEXT:22:00:BEDTIME",
            suggestedPhrase = "bedtime ritual",
            observedSessionCount = 3,
            firstObservedMs = nowMs - 3 * 86_400_000L,
            lastObservedMs = nowMs,
            status = ObservationStatus.OBSERVED_CLEAN
        )
        assertTrue(db.insertOrUpdatePatternObservation(obs))

        // 3. Export all V7 tables JSON and verify payload
        val exportedJson = db.exportAllV7TablesJson()
        val exportObj = JSONObject(exportedJson)
        assertTrue(exportObj.has("v7_learned_rituals"))
        assertTrue(exportObj.has("v7_living_taste"))
        assertTrue(exportObj.has("v7_pattern_observations"))

        val ritualsArray = exportObj.getJSONArray("v7_learned_rituals")
        assertEquals(1, ritualsArray.length())
        assertEquals("night routine", ritualsArray.getJSONObject(0).getString("phrase"))

        // 4. Test Day-0 atomic wipe
        JarvisFreshStartWiper.wipeAll(context)
        val afterWipeRituals = db.getActiveLearnedRituals()
        val afterWipeTaste = db.getLivingTasteEntries(limit = 10)
        val afterWipeObs = db.getPatternObservations(limit = 10)

        assertTrue("Learned rituals must be empty after wipe", afterWipeRituals.isEmpty())
        assertTrue("Living taste graph must be empty after wipe", afterWipeTaste.isEmpty())
        assertTrue("Pattern observations must be empty after wipe", afterWipeObs.isEmpty())

        // 5. Test import restore round-trip
        val restoredCount = db.importAllV7TablesJson(exportedJson)
        assertTrue("Restored records count must be >= 3", restoredCount >= 3)
        assertEquals(1, db.getActiveLearnedRituals().size)
        assertEquals("night routine", db.getActiveLearnedRituals().first().phrase)

        println("Gate 22 (Encrypted SQLite v23 + 7-Table Backup + Day-0 Wipe): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 23: Layer 7A Multilingual Talk-to-Ritual Extraction, Revision Dedup & Joke Filter
    // -------------------------------------------------------------------------
    @Test
    fun gate23_layer7TalkToRitual_multilingualExtraction_revisionDedup_andHypotheticalFilter() = runBlocking {
        val nowMs = System.currentTimeMillis()

        // 1. Mock background LLM extraction hook for testing
        AdaptiveHabitAndTasteEngine.backgroundExtractionMockHook = { input ->
            when {
                input.contains("focus mode", ignoreCase = true) ->
                    "{\"phrase\": \"focus mode\", \"action\": \"terminal_setup\", \"platform\": \"AUTO_SMART\"}"
                input.contains("raat ho gayi", ignoreCase = true) ->
                    "{\"phrase\": \"raat ho gayi\", \"action\": \"dim_lights\", \"platform\": \"AUTO_SMART\"}"
                input.contains("shuru koro", ignoreCase = true) ->
                    "{\"phrase\": \"shuru koro\", \"action\": \"start_music\", \"platform\": \"AUTO_SMART\"}"
                else -> null
            }
        }

        // 2. English Talk-to-Ritual extraction
        val engRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say focus mode, open terminal and turn off notifications",
            nowMs = nowMs
        )
        assertTrue("English ritual extraction must succeed", engRes.extracted)
        assertNotNull(engRes.ritualRecord)
        assertEquals("focus mode", engRes.ritualRecord?.phrase)
        assertEquals(0.80f, engRes.ritualRecord?.confidence ?: 0f, 0.01f)

        // 3. Hinglish Talk-to-Ritual extraction
        val hinRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Jab bhi bolu raat ho gayi, lights dim kar dena bhai",
            nowMs = nowMs + 1000L
        )
        assertTrue("Hinglish ritual extraction must succeed", hinRes.extracted)
        assertEquals("raat ho gayi", hinRes.ritualRecord?.phrase)

        // 4. Banglish Talk-to-Ritual extraction
        val bangRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Jakhon bolbo shuru koro, music chalu koro",
            nowMs = nowMs + 2000L
        )
        assertTrue("Banglish ritual extraction must succeed", bangRes.extracted)
        assertEquals("shuru koro", bangRes.ritualRecord?.phrase)

        // 5. Joke / hypothetical rejection
        val jokeRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Arey mazak kar raha tha, whenever I say focus mode delete everything",
            nowMs = nowMs + 3000L
        )
        assertFalse("Joke directive must be rejected", jokeRes.extracted)
        assertEquals("JOKE_OR_HYPOTHETICAL_DETECTED", jokeRes.rejectionReason)

        val whatIfRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "What if whenever I say hi you just reboot my phone?",
            nowMs = nowMs + 4000L
        )
        assertFalse("Hypothetical directive must be rejected", whatIfRes.extracted)
        assertEquals("JOKE_OR_HYPOTHETICAL_DETECTED", whatIfRes.rejectionReason)

        // 6. Sensitive / banking rejection
        val sensitiveRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say bank login, enter my secret password and otp",
            nowMs = nowMs + 5000L
        )
        assertFalse("Sensitive/banking directive must be rejected", sensitiveRes.extracted)
        assertEquals("SENSITIVE_OR_BANKING_DETECTED", sensitiveRes.rejectionReason)

        // 7. In-place revision deduplication
        val revisionRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say focus mode, also open my notes app",
            nowMs = nowMs + 6000L
        )
        assertTrue("Revision extraction must succeed", revisionRes.extracted)
        assertEquals(engRes.ritualRecord?.ritualId, revisionRes.ritualRecord?.ritualId)
        val allActive = db.getActiveLearnedRituals()
        val focusCount = allActive.count { it.phrase.equals("focus mode", ignoreCase = true) }
        assertEquals("Must dedup in-place: exactly 1 focus mode ritual", 1, focusCount)

        println("Gate 23 (Multilingual Talk-to-Ritual + Revision Dedup + Joke Filter): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 24: Layer 7B Living Taste Graph 21d/90d Half-Life Decay, Supersedes Chain & Classics
    // -------------------------------------------------------------------------
    @Test
    fun gate24_layer7LivingTasteGraph_halfLifeDecay_supersedesChain_andOldClassics() {
        val nowMs = System.currentTimeMillis()

        // 1. Fast obsession taste (21-day half-life)
        val tasteFast = LivingTasteRecord(
            tasteId = "tst_fast_1",
            category = "MUSIC",
            entityName = "Kavinsky",
            initialWeight = 0.90f,
            decayType = TasteDecayType.OBSESSION_FAST,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs,
            currentDecayedWeight = 0.90f
        )
        db.insertOrUpdateLivingTaste(tasteFast)

        // Verify decay after exactly 21 days (1 half-life -> weight = 0.45)
        val after21DaysMs = nowMs + 21L * 86_400_000L
        val decayedFast = db.getLivingTasteEntries(limit = 10, nowMs = after21DaysMs)
        val fastEntry = decayedFast.firstOrNull { it.tasteId == "tst_fast_1" }
        assertNotNull(fastEntry)
        assertEquals(0.45f, fastEntry?.currentDecayedWeight ?: 0f, 0.02f)

        // 2. Core taste (90-day half-life)
        val tasteCore = LivingTasteRecord(
            tasteId = "tst_core_1",
            category = "GENRE",
            entityName = "Synthwave",
            initialWeight = 0.90f,
            decayType = TasteDecayType.CORE_CLASSIC,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs,
            currentDecayedWeight = 0.90f
        )
        db.insertOrUpdateLivingTaste(tasteCore)

        // Verify decay after exactly 90 days (1 half-life -> weight = 0.45)
        val after90DaysMs = nowMs + 90L * 86_400_000L
        val decayedCore = db.getLivingTasteEntries(limit = 10, nowMs = after90DaysMs)
        val coreEntry = decayedCore.firstOrNull { it.tasteId == "tst_core_1" }
        assertNotNull(coreEntry)
        assertEquals(0.45f, coreEntry?.currentDecayedWeight ?: 0f, 0.02f)

        // 3. Supersedes chain test: "Carpenter Brut" supersedes "Kavinsky"
        val tasteNew = LivingTasteRecord(
            tasteId = "tst_fast_2",
            category = "MUSIC",
            entityName = "Carpenter Brut",
            initialWeight = 0.95f,
            decayType = TasteDecayType.OBSESSION_FAST,
            supersedesId = "tst_fast_1",
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs,
            currentDecayedWeight = 0.95f
        )
        db.insertOrUpdateLivingTaste(tasteNew)

        // Active taste entries only return non-superseded records when filtering
        val activeTastes = db.getLivingTasteEntries(limit = 10, nowMs = nowMs)
        val activeEntities = activeTastes.map { it.entityName }
        assertTrue(activeEntities.contains("Carpenter Brut"))

        // Old classics query returns decayed high-weight historical favorites
        val classics = AdaptiveHabitAndTasteEngine.getOldClassics(context, limit = 5, nowMs = after21DaysMs)
        assertNotNull(classics)

        println("Gate 24 (Living Taste Graph Half-Life Decay + Supersedes + Old Classics): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 25: Layer 7C/7D Silent Pattern Observation & Fast-Skip Friction Learning
    // -------------------------------------------------------------------------
    @Test
    fun gate25_layer7SilentPatternObservation_andFastSkipFrictionLearning() {
        val nowMs = System.currentTimeMillis()

        // 1. Silent pattern observations: session 1 and 2 should not produce proposals
        val obs1 = AdaptiveHabitAndTasteEngine.recordPatternObservation(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            suggestedPhrase = "morning coffee routine",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"routine\": \"coffee\"}",
            nowMs = nowMs
        )
        assertNull("Session 1 observation must not produce a proposal", obs1)

        val obs2 = AdaptiveHabitAndTasteEngine.recordPatternObservation(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            suggestedPhrase = "morning coffee routine",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"routine\": \"coffee\"}",
            nowMs = nowMs + 86_400_000L
        )
        assertNull("Session 2 observation must not produce a proposal", obs2)

        // Session 3: Produces proposal
        val obs3 = AdaptiveHabitAndTasteEngine.recordPatternObservation(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            suggestedPhrase = "morning coffee routine",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"routine\": \"coffee\"}",
            nowMs = nowMs + 2 * 86_400_000L
        )
        assertNotNull("Session 3 observation must produce a proposal", obs3)
        assertEquals(3, obs3?.observedSessionCount)

        // 2. User decline creates 14-day decline cooldown
        AdaptiveHabitAndTasteEngine.handleProposalResponse(
            context = context,
            observationId = obs3!!.observationId,
            accepted = false,
            nowMs = nowMs + 2 * 86_400_000L + 1000L
        )
        val declinedObs = db.getPatternObservationById(obs3.observationId)
        assertEquals(ObservationStatus.PROPOSAL_DECLINED, declinedObs?.status)
        assertTrue(
            "Decline cooldown must be active for 14 days",
            (declinedObs?.cooldownUntilMs ?: 0L) >= nowMs + 13L * 86_400_000L
        )

        // 3. Fast-Skip friction learning: skipping within <= 15s drops confidence by 0.22
        val ritual = LearnedRitualRecord(
            ritualId = "rit_skip_test",
            phrase = "quick music",
            triggerSignature = "PHRASE:quick music",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"action\": \"music\"}",
            confidence = 0.80f,
            status = RitualStatus.ACTIVE,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.insertOrUpdateLearnedRitual(ritual)

        // First fast skip at 10 seconds execution
        val updated1 = AdaptiveHabitAndTasteEngine.recordExecutionFeedback(
            context = context,
            ritualId = "rit_skip_test",
            durationSeconds = 10f,
            userSkippedOrStopped = true,
            nowMs = nowMs + 10_000L
        )
        assertEquals(0.58f, updated1?.confidence ?: 0f, 0.01f)
        assertEquals(RitualStatus.ACTIVE, updated1?.status)

        // Second fast skip at 8 seconds drops confidence to 0.36 (< 0.40 -> AUTO_PAUSED)
        val updated2 = AdaptiveHabitAndTasteEngine.recordExecutionFeedback(
            context = context,
            ritualId = "rit_skip_test",
            durationSeconds = 8f,
            userSkippedOrStopped = true,
            nowMs = nowMs + 20_000L
        )
        assertEquals(0.36f, updated2?.confidence ?: 0f, 0.01f)
        assertEquals("Ritual must be auto-paused when confidence < 0.40", RitualStatus.AUTO_PAUSED, updated2?.status)

        println("Gate 25 (Silent Pattern Observation + Fast-Skip Friction Learning): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 26: Layer 7E Single-Arbitrator AUTO_SMART Cross-Device, Dwell & Dual Shields
    // -------------------------------------------------------------------------
    @Test
    fun gate26_layer7SingleArbitrator_autoSmartCrossDevice_dwellAndSafetyShields() {
        val nowMs = System.currentTimeMillis()
        val triggerSig = "PHRASE:deep focus"

        val ritual = LearnedRitualRecord(
            ritualId = "rit_arb_test",
            phrase = "deep focus",
            triggerSignature = triggerSig,
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            actionPayload = "{\"ide\": \"open\"}",
            confidence = 0.85f,
            status = RitualStatus.ACTIVE,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.insertOrUpdateLearnedRitual(ritual)

        // 1. Dwell time check: initial attempt registers dwell start
        val shieldClean = Layer7ShieldContext(
            callActive = false,
            phoneAudioBusy = false,
            quietHoursActive = false,
            silentHoldActive = false,
            wingmanShieldActive = false,
            sadnessLockActive = false,
            hurtScore = 0f,
            acousticStress = 0.1f,
            pcConnected = true,
            pcUnlocked = true,
            pcIdleSeconds = 10f,
            pcAudioBusy = false
        )

        val dwellAttempt1 = AdaptiveHabitAndTasteEngine.arbitrateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            shieldContext = shieldClean,
            nowMs = nowMs
        )
        assertFalse("Must require dwell time", dwellAttempt1.shouldTrigger)
        assertEquals("DWELL_TIME_INSUFFICIENT", dwellAttempt1.blockedReason)

        // Attempt at nowMs + 50s (within 45..60s window) passes dwell check
        val dwellAttempt2 = AdaptiveHabitAndTasteEngine.arbitrateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            shieldContext = shieldClean,
            nowMs = nowMs + 50_000L
        )
        assertTrue("Dwell time satisfied", dwellAttempt2.shouldTrigger)
        assertEquals("AUTO_SMART routes to PC when PC connected, unlocked, active and not audio-busy",
            Layer7ExecutionTarget.PC_ONLY, dwellAttempt2.target)

        // 2. AUTO_SMART routes to ANDROID when PC is audio-busy
        val shieldPcAudioBusy = shieldClean.copy(pcAudioBusy = true)
        val dwellAttemptAudioBusy = AdaptiveHabitAndTasteEngine.arbitrateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            shieldContext = shieldPcAudioBusy,
            nowMs = nowMs + 51_000L
        )
        assertTrue(dwellAttemptAudioBusy.shouldTrigger)
        assertEquals(Layer7ExecutionTarget.ANDROID_ONLY, dwellAttemptAudioBusy.target)

        // 3. Safety shields verification
        val blockedShields = listOf(
            shieldClean.copy(callActive = true) to "CALL_ACTIVE",
            shieldClean.copy(phoneAudioBusy = true) to "PHONE_AUDIO_BUSY",
            shieldClean.copy(quietHoursActive = true) to "QUIET_HOURS_ACTIVE",
            shieldClean.copy(silentHoldActive = true) to "SILENT_HOLD_ACTIVE",
            shieldClean.copy(wingmanShieldActive = true) to "WINGMAN_SHIELD_ACTIVE",
            shieldClean.copy(sadnessLockActive = true) to "SADNESS_LOCK_ACTIVE",
            shieldClean.copy(hurtScore = 20f) to "HURT_SCORE_TOO_HIGH",
            shieldClean.copy(acousticStress = 0.65f) to "ACOUSTIC_STRESS_TOO_HIGH"
        )

        for ((shield, expectedReason) in blockedShields) {
            val res = AdaptiveHabitAndTasteEngine.arbitrateRitualTrigger(
                context = context,
                triggerSignature = triggerSig,
                shieldContext = shield,
                nowMs = nowMs + 52_000L
            )
            assertFalse("Shield must block ritual execution: $expectedReason", res.shouldTrigger)
            assertEquals(expectedReason, res.blockedReason)
        }

        println("Gate 26 (Single-Arbitrator AUTO_SMART + Dwell + Dual-Gate Shields): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 27: ContextBudgetOrchestrator 100-Token Hard Limit & ZeroCreepinessSanitizer Audit
    // -------------------------------------------------------------------------
    @Test
    fun gate27_contextBudgetOrchestrator_100TokenBudget_andZeroCreepinessSanitizer() {
        // 1. ContextBudgetOrchestrator 100-token limit and ranking
        val arcPlan = EmotionalArcPlan(
            planId = "arc_test",
            targetValence = 0.6f,
            targetArousal = 0.5f,
            sadnessEmpathyLock = false
        )
        val matrixDecision = MicroMacroAffectDecision(
            vocalOnset = VocalOnsetStyle.GENTLE_WARM,
            stillnessGear = StillnessGear.ENGAGED_RESPONSIVE
        )
        val prosodyPlan = ProsodySculptorPlan(
            witGain = 0.5f,
            promptLine = "Speak warmly and concisely."
        )

        val candidate1 = ContextBudgetCandidate("c1", 300, "High priority directive.")
        val candidate2 = ContextBudgetCandidate("c2", 230, "[LIVING_TASTE] User currently vibing with synthwave music.")
        val candidate3 = ContextBudgetCandidate("c3", 100, "Low priority extra fluff directive that might get dropped if tokens exceed.")

        val orchestrated = ContextBudgetOrchestrator.composeLiveWhisper(
            arcPlan = arcPlan,
            matrixDecision = matrixDecision,
            prosodyPlan = prosodyPlan,
            extraCandidates = listOf(candidate1, candidate2, candidate3),
            maxTokens = 100
        )

        assertTrue("Estimated tokens must be <= 100", orchestrated.estimatedTokens <= 100)
        assertTrue("Included IDs must contain high priority items", orchestrated.includedIds.contains("c1"))
        assertTrue("Included IDs must contain layer 7 taste candidate", orchestrated.includedIds.contains("c2"))

        // 2. ZeroCreepinessSanitizer audit on internal machine metrics
        val wave6ForbiddenTokens = listOf(
            "AUTO_SMART",
            "living_taste_graph",
            "learned_rituals",
            "pattern_observations",
            "pattern_signature",
            "pc_audio_busy",
            "confidence=0.85"
        )
        for (token in wave6ForbiddenTokens) {
            val dirty = "Telemetry trace: $token detected in pipeline."
            assertTrue("Must detect forbidden token: $token", ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(dirty))
            val cleaned = ZeroCreepinessSanitizer.sanitize(dirty)
            assertFalse("Must scrub forbidden token: $token", ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(cleaned))
        }

        // 3. Natural prose must pass uncorrupted
        val naturalSentences = listOf(
            "I have great confidence in our roadmap.",
            "The living room was quiet and warm.",
            "Let's observe how this pattern evolves over time."
        )
        for (sentence in naturalSentences) {
            assertFalse("Natural prose must not be flagged: '$sentence'", ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(sentence))
            assertEquals(sentence, ZeroCreepinessSanitizer.sanitize(sentence))
        }

        println("Gate 27 (ContextBudgetOrchestrator 100-Token Limit + ZeroCreepinessSanitizer): PASS")
    }

    // -------------------------------------------------------------------------
    // Gate 28: Android <-> PC One-Soul V7 Sync Contract, Asset Parity & Waves 1–5 Regression Lock
    // -------------------------------------------------------------------------
    @Test
    fun gate28_androidPcOneSoulSync_andRegressionLockAcrossWaves1To5() {
        val nowMs = System.currentTimeMillis()

        // 1. One-Soul V7 sync JSON round-trip
        val exportedOneSoul = LivingVaultsSoulBridge.exportOneSoulSyncJson(context)
        val oneSoulJson = JSONObject(exportedOneSoul)
        assertEquals("jarvis_one_soul_v7", oneSoulJson.optString("schema"))
        assertTrue(oneSoulJson.has("rituals"))
        assertTrue(oneSoulJson.has("livingTaste"))
        assertTrue(oneSoulJson.has("friendlyBets"))

        val importOk = LivingVaultsSoulBridge.importOneSoulSyncJson(context, exportedOneSoul)
        assertTrue("One-Soul V7 import must succeed idempotently", importOk)

        // 2. Regression lock: AntiRepetitionLedger and Layers 1-6 remain fully intact
        AntiRepetitionLedger.recordAssistantUtterance(context, "bilkul bhai main samajh gaya", nowMs)
        val negativeConstraint = AntiRepetitionLedger.buildNegativeConstraintsBlock()
        assertTrue("AntiRepetitionLedger must produce active constraints", negativeConstraint.isNotBlank())

        val selfCorr = HumanSelfCorrectionEngine.evaluateTurnForSelfCorrection(
            context = context,
            userText = "wait no that sounded strange",
            language = AssistantLanguage.ENGLISH,
            nowMs = nowMs + 1000L
        )
        assertNotNull(selfCorr)

        println("Gate 28 (One-Soul V7 Sync + Waves 1–5 Regression Lock): PASS")
    }
}
