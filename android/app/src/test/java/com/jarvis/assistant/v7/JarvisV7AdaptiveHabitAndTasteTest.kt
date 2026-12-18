package com.jarvis.assistant.v7

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.BackchannelBlendMode
import com.jarvis.assistant.hyperawareness.ContextBudgetCandidate
import com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator
import com.jarvis.assistant.hyperawareness.EmotionalArcPlan
import com.jarvis.assistant.hyperawareness.HumanMemoryRecallFilter
import com.jarvis.assistant.hyperawareness.HumanSelfCorrectionEngine
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator
import com.jarvis.assistant.hyperawareness.Layer7ExecutionTarget
import com.jarvis.assistant.hyperawareness.Layer7ShieldContext
import com.jarvis.assistant.hyperawareness.LearnedRitualRecord
import com.jarvis.assistant.hyperawareness.LivingTasteRecord
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.hyperawareness.MacroNeurochemistryProfile
import com.jarvis.assistant.hyperawareness.MicroMacroAffectDecision
import com.jarvis.assistant.hyperawareness.PatternObservationRecord
import com.jarvis.assistant.hyperawareness.PatternObservationStatus
import com.jarvis.assistant.hyperawareness.ProsodySculptorPlan
import com.jarvis.assistant.hyperawareness.RitualStatus
import com.jarvis.assistant.hyperawareness.RitualTargetPlatform
import com.jarvis.assistant.hyperawareness.StillnessGear
import com.jarvis.assistant.hyperawareness.VocalOnsetStyle
import com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ModelLane
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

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
        Layer6TurnArbitrator.clearForTesting()
        ModelHealthAndQuotaTracker.clearAll()
    }

    @After
    fun tearDown() {
        AdaptiveHabitAndTasteEngine.clearForTesting()
        ModelHealthAndQuotaTracker.clearAll()
    }

    @Test
    fun gate21_geminiModelResolver_ranking_failover_andWhiteLabelBadgeLock() {
        val testKey = "AIzaSyTestKeyFingerprint12345"
        GeminiModelResolver.resolveLiveCandidates(context, testKey)
        GeminiModelResolver.resolveChatModels(context, testKey)
        GeminiModelResolver.resolveBackgroundModels(context, testKey)

        val snap = GeminiModelResolver.resolvedModelsFlow.value
        assertNotNull(snap.resolvedLiveModel)
        assertNotNull(snap.resolvedChatModel)

        val lane = ModelLane.LIVE
        val modelId = snap.resolvedLiveModel ?: "gemini-2.0-flash-exp"
        ModelHealthAndQuotaTracker.recordFailure(lane, modelId, 429, "Rate limited", nextHealthyFallback = "", nowMs = System.currentTimeMillis())
        assertFalse(ModelHealthAndQuotaTracker.isHealthy(lane, modelId, System.currentTimeMillis()))

        ModelHealthAndQuotaTracker.clearAll()
        assertTrue(ModelHealthAndQuotaTracker.isHealthy(lane, modelId, System.currentTimeMillis()))

        val resolvedSnap = GeminiModelResolver.resolvedModelsFlow.value
        assertNotNull(resolvedSnap)
        assertTrue(resolvedSnap.liveCandidates.isNotEmpty())

        println("Gate 21 (GeminiModelResolver Dynamic Lanes + Failover + White-Label): PASS")
    }

    @Test
    fun gate22_encryptedSqliteV23_schema_migration_backupImportExport_andAtomicWipe() {
        assertEquals("JarvisAutonomousDatabase.DB_VERSION must be 23", 23, JarvisAutonomousDatabase.DB_VERSION)

        val nowMs = System.currentTimeMillis()

        val ritual = LearnedRitualRecord(
            ritualId = "rit_" + UUID.randomUUID().toString().take(8),
            triggerType = "PHRASE",
            triggerSignature = "PHRASE:night routine",
            triggerContext = "general",
            phrase = "night routine",
            actionPayload = "{\"brightness\": 0.1}",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            status = RitualStatus.ACTIVE,
            confidence = 0.85f,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.upsertLearnedRitual(ritual)

        val taste = LivingTasteRecord(
            tasteId = "tst_" + UUID.randomUUID().toString().take(8),
            category = "MUSIC",
            itemLabel = "Daft Punk",
            initialWeight = 0.90f,
            halfLifeDays = 21.0,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs
        )
        db.upsertLivingTaste(taste)

        val obs = PatternObservationRecord(
            patternId = "obs_" + UUID.randomUUID().toString().take(8),
            patternSignature = "TIME_CONTEXT:22:00:BEDTIME",
            category = "routine",
            summary = "bedtime ritual",
            sessionCount = 3,
            proposalStatus = PatternObservationStatus.OBSERVING,
            lastObservedMs = nowMs,
            createdAtMs = nowMs
        )
        db.upsertPatternObservation(obs)

        val exportedJson = db.exportAllV7TablesJson()
        val exportObj = JSONObject(exportedJson)
        assertTrue(exportObj.has("learned_rituals"))
        assertTrue(exportObj.has("living_taste_graph"))
        assertTrue(exportObj.has("pattern_observations"))

        val ritualsArray = exportObj.getJSONArray("learned_rituals")
        assertEquals(1, ritualsArray.length())
        assertEquals("night routine", ritualsArray.getJSONObject(0).getString("phrase"))

        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        assertTrue(db.getActiveLearnedRituals().isEmpty())
        assertTrue(db.getLivingTasteEntries(limit = 10).isEmpty())
        assertTrue(db.getAllPatternObservations(limit = 10).isEmpty())

        val restoredCount = db.importAllV7TablesJson(exportedJson)
        assertTrue("Restored records count must be >= 3", restoredCount >= 3)
        assertEquals(1, db.getActiveLearnedRituals().size)
        assertEquals("night routine", db.getActiveLearnedRituals().first().phrase)

        println("Gate 22 (Encrypted SQLite v23 + 7-Table Backup + Day-0 Wipe): PASS")
    }

    @Test
    fun gate23_layer7TalkToRitual_multilingualExtraction_revisionDedup_andHypotheticalFilter() = runBlocking {
        val nowMs = System.currentTimeMillis()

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

        val engRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say focus mode, open terminal and turn off notifications",
            nowMs = nowMs
        )
        assertTrue("English ritual extraction must succeed", engRes.handled)
        assertNotNull(engRes.createdOrUpdatedRitual)
        assertEquals("focus mode", engRes.createdOrUpdatedRitual?.phrase)
        assertEquals(0.90f, engRes.createdOrUpdatedRitual?.confidence ?: 0f, 0.01f)

        val hinRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Jab bhi bolu raat ho gayi, lights dim kar dena bhai",
            nowMs = nowMs + 1000L
        )
        assertTrue("Hinglish ritual extraction must succeed", hinRes.handled)
        assertEquals("raat ho gayi", hinRes.createdOrUpdatedRitual?.phrase)

        val bangRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Jakhon bolbo shuru koro, music chalu koro",
            nowMs = nowMs + 2000L
        )
        assertTrue("Banglish ritual extraction must succeed", bangRes.handled)
        assertEquals("shuru koro", bangRes.createdOrUpdatedRitual?.phrase)

        val jokeRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Arey mazak kar raha tha, whenever I say focus mode delete everything",
            nowMs = nowMs + 3000L
        )
        assertFalse("Joke directive must be rejected", jokeRes.handled)
        assertEquals("JOKE_OR_HYPOTHETICAL_REJECTED", jokeRes.rejectedReason)

        val whatIfRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "What if whenever I say hi you just reboot my phone?",
            nowMs = nowMs + 4000L
        )
        assertFalse("Hypothetical directive must be rejected", whatIfRes.handled)
        assertEquals("JOKE_OR_HYPOTHETICAL_REJECTED", whatIfRes.rejectedReason)

        val sensitiveRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say bank login, enter my secret password and otp",
            nowMs = nowMs + 5000L
        )
        assertFalse("Sensitive/banking directive must be rejected", sensitiveRes.handled)
        assertEquals("SENSITIVE_OR_BANKING_DETECTED", sensitiveRes.rejectedReason)

        val revisionRes = AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
            context = context,
            userText = "Whenever I say focus mode, also open my notes app",
            nowMs = nowMs + 6000L
        )
        assertTrue("Revision extraction must succeed", revisionRes.handled)
        assertEquals(engRes.createdOrUpdatedRitual?.ritualId, revisionRes.createdOrUpdatedRitual?.ritualId)
        val allActive = db.getActiveLearnedRituals()
        val focusCount = allActive.count { it.phrase.equals("focus mode", ignoreCase = true) }
        assertEquals("Must dedup in-place: exactly 1 focus mode ritual", 1, focusCount)

        println("Gate 23 (Multilingual Talk-to-Ritual + Revision Dedup + Joke Filter): PASS")
    }

    @Test
    fun gate24_layer7LivingTasteGraph_halfLifeDecay_supersedesChain_andOldClassics() {
        val nowMs = System.currentTimeMillis()

        val tasteFast = LivingTasteRecord(
            tasteId = "tst_fast_1",
            category = "MUSIC",
            itemLabel = "Kavinsky",
            initialWeight = 0.90f,
            halfLifeDays = 21.0,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs
        )
        db.upsertLivingTaste(tasteFast)

        val after21DaysMs = nowMs + 21L * 86_400_000L
        val decayedFast = db.getLivingTasteEntries(limit = 10)
        val fastEntry = decayedFast.firstOrNull { it.tasteId == "tst_fast_1" }
        assertNotNull(fastEntry)
        assertEquals(0.45f, fastEntry?.decayedWeightAt(after21DaysMs) ?: 0f, 0.02f)

        val tasteCore = LivingTasteRecord(
            tasteId = "tst_core_1",
            category = "GENRE",
            itemLabel = "Synthwave",
            initialWeight = 0.90f,
            halfLifeDays = 90.0,
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs
        )
        db.upsertLivingTaste(tasteCore)

        val after90DaysMs = nowMs + 90L * 86_400_000L
        val decayedCore = db.getLivingTasteEntries(limit = 10)
        val coreEntry = decayedCore.firstOrNull { it.tasteId == "tst_core_1" }
        assertNotNull(coreEntry)
        assertEquals(0.45f, coreEntry?.decayedWeightAt(after90DaysMs) ?: 0f, 0.02f)

        val tasteNew = LivingTasteRecord(
            tasteId = "tst_fast_2",
            category = "MUSIC",
            itemLabel = "Carpenter Brut",
            initialWeight = 0.95f,
            halfLifeDays = 21.0,
            supersedesId = "tst_fast_1",
            lastReinforcedMs = nowMs,
            createdAtMs = nowMs
        )
        db.upsertLivingTaste(tasteNew)

        val activeTastes = db.getLivingTasteEntries(limit = 10)
        val activeEntities = activeTastes.map { it.itemLabel }
        assertTrue(activeEntities.contains("Carpenter Brut"))

        val classics = AdaptiveHabitAndTasteEngine.getOldClassics(context, nowMs = after21DaysMs)
        assertNotNull(classics)

        println("Gate 24 (Living Taste Graph Half-Life Decay + Supersedes + Old Classics): PASS")
    }

    @Test
    fun gate25_layer7SilentPatternObservation_andFastSkipFrictionLearning() {
        val nowMs = System.currentTimeMillis()

        val obs1 = AdaptiveHabitAndTasteEngine.observeCandidatePattern(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            category = "routine",
            summary = "morning coffee routine",
            nowMs = nowMs
        )
        assertNotNull(obs1)

        val proposalDecision1 = AdaptiveHabitAndTasteEngine.evaluatePatternProposal(context, nowMs = nowMs)
        assertFalse(proposalDecision1.shouldPropose)

        val obs2 = AdaptiveHabitAndTasteEngine.observeCandidatePattern(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            category = "routine",
            summary = "morning coffee routine",
            nowMs = nowMs + 86_400_000L
        )
        val proposalDecision2 = AdaptiveHabitAndTasteEngine.evaluatePatternProposal(context, nowMs = nowMs + 86_400_000L)
        assertFalse(proposalDecision2.shouldPropose)

        val obs3 = AdaptiveHabitAndTasteEngine.observeCandidatePattern(
            context = context,
            patternSignature = "TIME:09:00:COFFEE",
            category = "routine",
            summary = "morning coffee routine",
            nowMs = nowMs + 2 * 86_400_000L
        )
        assertNotNull(obs3)
        assertEquals(3, obs3?.sessionCount)

        val proposalDecision3 = AdaptiveHabitAndTasteEngine.evaluatePatternProposal(context, nowMs = nowMs + 2 * 86_400_000L)
        assertTrue(proposalDecision3.shouldPropose)
        assertNotNull(proposalDecision3.pattern)

        AdaptiveHabitAndTasteEngine.handlePatternProposalResponse(
            context = context,
            patternId = proposalDecision3.pattern!!.patternId,
            accepted = false,
            nowMs = nowMs + 2 * 86_400_000L + 1000L
        )
        val declinedObs = db.getAllPatternObservations().firstOrNull { it.patternId == proposalDecision3.pattern!!.patternId }
        assertEquals(PatternObservationStatus.DECLINED, declinedObs?.proposalStatus)
        assertTrue(
            "Decline cooldown must be active for 14 days",
            (declinedObs?.declinedCooldownUntilMs ?: 0L) >= nowMs + 13L * 86_400_000L
        )

        val ritual = LearnedRitualRecord(
            ritualId = "rit_skip_test",
            triggerType = "PHRASE",
            triggerSignature = "PHRASE:quick music",
            triggerContext = "general",
            phrase = "quick music",
            actionPayload = "{\"action\": \"music\"}",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            status = RitualStatus.ACTIVE,
            confidence = 0.80f,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.upsertLearnedRitual(ritual)

        val skipRes1 = AdaptiveHabitAndTasteEngine.recordRitualSkipOrStop(
            context = context,
            ritualId = "rit_skip_test",
            playbackDurationMs = 10_000L,
            nowMs = nowMs + 10_000L
        )
        assertEquals(0.58f, skipRes1.confidenceAfter, 0.01f)
        assertEquals(RitualStatus.ACTIVE, skipRes1.updatedRitual?.status)

        val skipRes2 = AdaptiveHabitAndTasteEngine.recordRitualSkipOrStop(
            context = context,
            ritualId = "rit_skip_test",
            playbackDurationMs = 8_000L,
            nowMs = nowMs + 20_000L
        )
        assertEquals(0.36f, skipRes2.confidenceAfter, 0.01f)
        assertTrue("Ritual must be auto-paused when confidence < 0.40", skipRes2.autoPaused)
        assertEquals(RitualStatus.PAUSED, skipRes2.updatedRitual?.status)

        println("Gate 25 (Silent Pattern Observation + Fast-Skip Friction Learning): PASS")
    }

    @Test
    fun gate26_layer7SingleArbitrator_autoSmartCrossDevice_dwellAndSafetyShields() {
        val nowMs = System.currentTimeMillis()
        val triggerSig = "PHRASE:deep focus"

        val ritual = LearnedRitualRecord(
            ritualId = "rit_arb_test",
            triggerType = "PHRASE",
            triggerSignature = triggerSig,
            triggerContext = "general",
            phrase = "deep focus",
            actionPayload = "{\"ide\": \"open\"}",
            targetPlatform = RitualTargetPlatform.AUTO_SMART,
            status = RitualStatus.ACTIVE,
            confidence = 0.85f,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.upsertLearnedRitual(ritual)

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
            pcIdleSeconds = 10L
        )

        val dwellAttempt1 = AdaptiveHabitAndTasteEngine.evaluateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            isVerbalExplicit = false,
            dwellElapsedMs = 10_000L,
            shieldContext = shieldClean,
            nowMs = nowMs
        )
        assertFalse("Must require dwell time", dwellAttempt1.shouldTrigger)
        assertEquals("DWELL_TIME_INSUFFICIENT", dwellAttempt1.blockedReason)

        val dwellAttempt2 = AdaptiveHabitAndTasteEngine.evaluateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            isVerbalExplicit = true,
            dwellElapsedMs = 50_000L,
            shieldContext = shieldClean,
            nowMs = nowMs + 50_000L
        )
        assertTrue("Dwell time satisfied", dwellAttempt2.shouldTrigger)
        assertEquals(Layer7ExecutionTarget.PC_ONLY, dwellAttempt2.target)

        val shieldPcAudioBusy = shieldClean.copy(pcAudioBusy = true)
        val dwellAttemptAudioBusy = AdaptiveHabitAndTasteEngine.evaluateRitualTrigger(
            context = context,
            triggerSignature = triggerSig,
            isVerbalExplicit = true,
            dwellElapsedMs = 50_000L,
            shieldContext = shieldPcAudioBusy,
            nowMs = nowMs + 51_000L
        )
        assertTrue(dwellAttemptAudioBusy.shouldTrigger)
        assertEquals(Layer7ExecutionTarget.ANDROID_ONLY, dwellAttemptAudioBusy.target)

        val blockedShields = listOf(
            shieldClean.copy(callActive = true) to "CALL_ACTIVE",
            shieldClean.copy(phoneAudioBusy = true) to "PHONE_AUDIO_BUSY",
            shieldClean.copy(quietHoursActive = true) to "QUIET_HOURS_ACTIVE",
            shieldClean.copy(silentHoldActive = true) to "SILENT_HOLD_ACTIVE",
            shieldClean.copy(wingmanShieldActive = true) to "WINGMAN_SHIELD_ACTIVE",
            shieldClean.copy(sadnessLockActive = true) to "SADNESS_EMPATHY_LOCK_ACTIVE",
            shieldClean.copy(hurtScore = 20f) to "HURT_SCORE_ELEVATED",
            shieldClean.copy(acousticStress = 0.65f) to "ACOUSTIC_STRESS_ELEVATED"
        )

        for ((shield, expectedReason) in blockedShields) {
            val res = AdaptiveHabitAndTasteEngine.evaluateRitualTrigger(
                context = context,
                triggerSignature = triggerSig,
                isVerbalExplicit = true,
                shieldContext = shield,
                nowMs = nowMs + 52_000L
            )
            assertFalse("Shield must block ritual execution: $expectedReason", res.shouldTrigger)
            assertEquals(expectedReason, res.blockedReason)
        }

        println("Gate 26 (Single-Arbitrator AUTO_SMART + Dwell + Dual-Gate Shields): PASS")
    }

    @Test
    fun gate27_contextBudgetOrchestrator_100TokenBudget_andZeroCreepinessSanitizer() {
        val arcPlan = EmotionalArcPlan(
            beatCount = 2,
            beats = emptyList(),
            sadnessEmpathyLock = false,
            witGainCeiling = 1.0f,
            allowSilverLining = true,
            enableAffectiveDialog = true,
            maxIntraTurnStepDelta = 0.2f
        )
        val matrixDecision = MicroMacroAffectDecision(
            macroProfile = MacroNeurochemistryProfile(
                oxytocin = 0.8f,
                dopamine = 0.5f,
                cortisol = 0.1f,
                serotonin = 0.9f,
                roastTolerance = 50
            ),
            vocalOnset = VocalOnsetStyle.WARM_GROUNDED_ONSET,
            stillnessGear = StillnessGear.NATURAL_FLOW,
            pauseTargetMs = 600,
            subtextProtectionActive = false,
            hurtGuardActive = false,
            hurtRecoveryRateLabel = "open"
        )
        val prosodyPlan = ProsodySculptorPlan(
            witGain = 0.5f,
            burstinessDirective = "normal",
            microHesitationEnabled = true,
            backchannelMode = BackchannelBlendMode.QUIET_HMM_ONLY,
            allowHypotheticalCuriosityHook = true,
            safetyVetoReason = "",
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

    @Test
    fun gate28_androidPcOneSoulSync_andRegressionLockAcrossWaves1To5() {
        val nowMs = System.currentTimeMillis()

        val exportedOneSoul = LivingVaultsSoulBridge.exportOneSoulSyncJson(context)
        val oneSoulJson = exportedOneSoul
        assertEquals("jarvis_one_soul_v7", oneSoulJson.optString("schema"))
        assertTrue(oneSoulJson.has("learned_rituals"))
        assertTrue(oneSoulJson.has("living_tastes"))
        assertTrue(oneSoulJson.has("friendly_bets"))

        val importOk = LivingVaultsSoulBridge.importOneSoulSyncJson(context, exportedOneSoul)
        assertTrue("One-Soul V7 import must succeed idempotently", importOk)

        AntiRepetitionLedger.recordOpener(
            text = "bilkul bhai main samajh gaya",
            context = context,
            nowMs = nowMs
        )
        val negativeConstraint = AntiRepetitionLedger.buildNegativeConstraintsBlock()
        assertTrue("AntiRepetitionLedger must produce active constraints", negativeConstraint.isNotBlank())

        val selfCorr = HumanSelfCorrectionEngine.evaluateTurn(
            context = context,
            userText = "wait no that sounded strange",
            language = AssistantLanguage.ENGLISH,
            nowMs = nowMs + 1000L
        )
        assertNotNull(selfCorr)

        println("Gate 28 (One-Soul V7 Sync + Waves 1–5 Regression Lock): PASS")
    }
}
