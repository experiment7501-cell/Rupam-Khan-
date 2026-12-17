package com.jarvis.assistant.v7

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.hyperawareness.AffectiveNeuroEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.BackchannelBlendMode
import com.jarvis.assistant.hyperawareness.BioClockPhase
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.ContextBudgetCandidate
import com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator
import com.jarvis.assistant.hyperawareness.EmotionalArcDirector
import com.jarvis.assistant.hyperawareness.EmotionalMomentumState
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisBioClock
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.MicroMacroAffectMatrix
import com.jarvis.assistant.hyperawareness.ProsodySculptor
import com.jarvis.assistant.hyperawareness.PsycheSessionMode
import com.jarvis.assistant.hyperawareness.RealTimePsychePulse
import com.jarvis.assistant.hyperawareness.StillnessGear
import com.jarvis.assistant.hyperawareness.VocalOnsetStyle
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * JARVIS V7 Ultimate — Wave 3 of 6 Dedicated Verification Suite (Gates 7–12):
 * - Gate 7: Elastic Neuro De-Saturation & BioPhase Equilibrium + Peak Celebration + Linear Decay
 * - Gate 8: Battery-Safe RealTimePsychePulse (1 Hz active only, 0 standby loops, lazy reconcile)
 * - Gate 9: ContextBudgetOrchestrator (<= 100 tokens, priority veto, !isModelSpeaking dispatch)
 * - Gate 10: 40-Turn Encrypted SQLite v20 AntiRepetitionLedger + Day-0 Wipe Parity
 * - Gate 11: Layer 1 EmotionalArcDirector (2/3/4 beats, <=0.45 delta, Turn-1 Sadness) + Layer 2 Matrix
 * - Gate 12: Layer 3 ProsodySculptor (Complete witGain=0.0 safety veto incl. Wingman Shield) + Live Affective
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV7HyperHumanVoiceAuditTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = 1_760_000_000_000L)
        JarvisBioClock.clearSimulationForTesting()
        AffectiveNeuroEngine.clearForTesting()
        RealTimePsychePulse.resetForTesting()
        EmotionalArcDirector.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
    }

    @After
    fun tearDown() {
        JarvisBioClock.clearSimulationForTesting()
        RealTimePsychePulse.resetForTesting()
        EmotionalArcDirector.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
    }

    @Test
    fun gate7_elasticNeuroDeSaturation_convergesNearBioPhaseWithoutV99Pinning_whileGenuinePeaksBreach88() {
        // Verify BioPhase equilibrium windows remain strictly inside [58..66] V and [45..55] A
        BioClockPhase.entries.forEach { phase ->
            val (eqV, eqA) = AffectiveNeuroEngine.computeBioPhaseEquilibrium(phase)
            assertTrue("Equilibrium V for $phase out of range: $eqV", eqV in 58f..66f)
            assertTrue("Equilibrium A for $phase out of range: $eqA", eqA in 45f..55f)
        }

        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.AFTERNOON_2PM, nowMillis = 1_760_000_000_000L)
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.upsertAffectiveState(
            JarvisAffectiveStateRecord(
                valence = 95f,
                arousal = 84f,
                attachment = 48f,
                hurtScore = 0f,
                lastInteractionAtMillis = 1_760_000_000_000L,
                lastDecayAtMillis = 1_760_000_000_000L
            )
        )

        // 28 neutral/casual turns should breathe naturally back toward SHARP_DAY equilibrium (60V / 51A),
        // NEVER creep up to V=99 / A=81.
        var t = 1_760_000_000_000L
        lateinit var settled: JarvisAffectiveStateRecord
        repeat(28) { idx ->
            t += 20_000L
            settled = AffectiveNeuroEngine.onUserTurnObservedSync(
                context = context,
                userText = "aur bata normal din chal raha hai update ${idx + 1}",
                nowMillis = t
            )
        }
        assertTrue("Neutral turns failed to settle V near center (was ${settled.valence})", settled.valence in 56f..67f)
        assertTrue("Neutral turns failed to settle A near center (was ${settled.arousal})", settled.arousal in 46f..56f)
        assertTrue("Must NEVER pin at V=99 on casual chatter", settled.valence < 72f)

        // Genuine big emotional peaks can still exceed 88 naturally
        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.EVENING_8PM, nowMillis = t)
        val peaks = listOf(
            "Bhai I cracked it and got the job!!",
            "Dream come true yaar won first prize!!",
            "Biggest win of the year promoted!! Best day ever!!"
        )
        lateinit var peakState: JarvisAffectiveStateRecord
        peaks.forEach { msg ->
            t += 15_000L
            peakState = AffectiveNeuroEngine.onUserTurnObservedSync(context, msg, nowMillis = t)
        }
        assertTrue("Genuine celebration peak should exceed 88 (was ${peakState.valence})", peakState.valence >= 88f)

        // Legacy linear hourly decay function remains intact
        val baseDecay = JarvisAffectiveStateRecord(
            valence = 85f,
            arousal = 70f,
            hurtScore = 30f,
            lastInteractionAtMillis = 1_000_000L,
            lastDecayAtMillis = 1_000_000L,
            lastHurtIncrementAtMillis = 1_000_000L
        )
        val after2Hours = AffectiveNeuroEngine.applyHomeostasisDecayPure(baseDecay, nowMillis = 1_000_000L + 2L * 3_600_000L)
        assertEquals(79f, after2Hours.valence, 0.05f)
        assertEquals(60f, after2Hours.arousal, 0.05f)
        assertEquals(6f, after2Hours.hurtScore, 0.05f)
    }

    @Test
    fun gate8_batterySafeRealTimePsychePulse_runsActiveOnly_zeroStandbyLoops_andLazyDeltaReconciles() {
        val fluidPrompt = RealTimePsychePulse.buildFluidSessionSetupBaseline(
            bioPhase = BioClockPhase.HIGH_ENERGY_EVENING,
            bondStageNumber = 3
        )
        assertTrue(fluidPrompt.contains("emotionally fluid", ignoreCase = true))
        assertFalse(fluidPrompt.contains("locked into one", ignoreCase = true))

        var fakeClockMs = 1_760_010_000_000L
        val runningState = RealTimePsychePulse.startActiveSession(
            mode = PsycheSessionMode.LIVE_VOICE,
            initialAffective = JarvisAffectiveStateRecord(valence = 64f, arousal = 52f),
            clockMs = { fakeClockMs },
            random = Random(2026L),
            launchTicker = true
        )
        assertTrue(runningState.isPulseLoopRunning)
        assertEquals(PsycheSessionMode.LIVE_VOICE, runningState.mode)

        val stoppedAfterLive = RealTimePsychePulse.stopToStandby(fakeClockMs + 500L)
        assertFalse("Stop must kill active pulse loop immediately", stoppedAfterLive.isPulseLoopRunning)
        assertEquals(PsycheSessionMode.STANDBY, stoppedAfterLive.mode)

        // Deterministic stepping without background timer threads
        RealTimePsychePulse.startActiveSession(
            mode = PsycheSessionMode.TEXT_CHAT,
            initialAffective = JarvisAffectiveStateRecord(valence = 64f, arousal = 52f),
            clockMs = { fakeClockMs },
            random = Random(42L),
            launchTicker = false
        )
        repeat(10) {
            fakeClockMs += 1_000L
            val stepped = RealTimePsychePulse.stepActivePulse(fakeClockMs)
            assertTrue(stepped.warmthOffsetNorm in -0.18f..0.18f)
            assertTrue(stepped.energyOffsetNorm in -0.18f..0.18f)
        }
        val activeState = RealTimePsychePulse.currentState
        assertEquals(10L, activeState.activeTickCount)

        // Switch to STANDBY -> lazy reconciliation only (zero activeTickCount growth)
        RealTimePsychePulse.stopToStandby(fakeClockMs)
        assertFalse(RealTimePsychePulse.currentState.isPulseLoopRunning)

        val beforeStandbyTicks = RealTimePsychePulse.currentState.activeTickCount
        val reconciled = RealTimePsychePulse.reconcileLazyElapsed(fakeClockMs + 15L * 60_000L)
        assertFalse(reconciled.isPulseLoopRunning)
        assertEquals(beforeStandbyTicks, reconciled.activeTickCount)
        assertTrue(reconciled.lazyReconcileCount >= 1L)
    }

    @Test
    fun gate9_contextBudgetOrchestrator_enforces100TokenCap_suppressesOptionalUnderVeto_andRespectsIsModelSpeaking() {
        val happyArc = EmotionalArcDirector.planTurnArc(
            userText = "Yaar weekend pe cricket khelne chale kya mast maza aayega",
            affectiveState = JarvisAffectiveStateRecord(valence = 72f, arousal = 64f, attachment = 65f)
        )
        val happyMatrix = MicroMacroAffectMatrix.evaluate(
            arcPlan = happyArc,
            affectiveState = JarvisAffectiveStateRecord(valence = 72f, arousal = 64f, attachment = 65f),
            bondState = CompanionBondStateRecord(bondScore = 150, roastTolerance = 55)
        )
        val happyProsody = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = JarvisAffectiveStateRecord(valence = 72f, arousal = 64f),
            acousticStress = 0.1f,
            wingmanShieldActive = false,
            bondStageNumber = 3
        )
        val bulkyExtras = listOf(
            ContextBudgetCandidate(
                id = "overflow_1",
                priority = 50,
                text = "Extra long filler memory recall ".repeat(14),
                suppressIfVetoed = true
            )
        )
        val normalResult = ContextBudgetOrchestrator.composeLiveWhisper(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            prosodyPlan = happyProsody,
            optionalSparkHint = "Tease lightly about last Sunday run chase.",
            extraCandidates = bulkyExtras
        )
        assertTrue("Whisper tokens must be <= 100 (was ${normalResult.estimatedTokens})", normalResult.estimatedTokens <= 100)
        assertTrue(normalResult.includedIds.contains("optional_spark"))
        assertTrue(normalResult.suppressedIds.contains("overflow_1"))

        // Wingman Shield safety suppression drops optional spark completely
        val wingmanProsody = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = JarvisAffectiveStateRecord(valence = 72f, arousal = 64f),
            acousticStress = 0.1f,
            wingmanShieldActive = true,
            bondStageNumber = 3
        )
        val wingmanResult = ContextBudgetOrchestrator.composeLiveWhisper(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            prosodyPlan = wingmanProsody,
            wingmanShieldActive = true,
            optionalSparkHint = "Private inside joke callback"
        )
        assertTrue(wingmanResult.estimatedTokens <= 100)
        assertTrue(wingmanResult.includedIds.contains("wingman_shield"))
        assertFalse(wingmanResult.includedIds.contains("optional_spark"))
        assertFalse(wingmanResult.whisperText.contains("Private inside joke"))

        // Live !isModelSpeaking dispatch check using MockWebServer
        val server = MockWebServer()
        val clientPayloads = CopyOnWriteArrayList<JSONObject>()
        val setupLatch = CountDownLatch(1)
        val turnCompleteLatch = CountDownLatch(1)
        val whisperReceivedLatch = CountDownLatch(1)
        var serverSocket: WebSocket? = null

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSocket = webSocket
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.has("setup")) {
                        webSocket.send("""{"setupComplete":{}}""")
                        setupLatch.countDown()
                    } else if (obj.has("clientContent")) {
                        clientPayloads.add(obj)
                        whisperReceivedLatch.countDown()
                    }
                }
            })
        )
        server.start()
        val wsUrl = server.url("/ws").toString().replaceFirst("http://", "ws://")
        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) {
                    if (turnComplete) turnCompleteLatch.countDown()
                }
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            infiniteReconnectForCall = false,
            wsUrlOverride = wsUrl,
            appContext = context
        )
        try {
            client.connect("AIzaSyWave3DispatchGateTestKey123", "Fluid friend", JSONArray(), webSearchEnabled = false)
            assertTrue(setupLatch.await(5, TimeUnit.SECONDS))
            val waitReady = System.currentTimeMillis() + 3_000L
            while (!client.isSetupComplete && System.currentTimeMillis() < waitReady) {
                Thread.sleep(15L)
            }

            // Simulate Gemini speaking via audio inlineData frame -> isModelSpeaking == true
            val b64Audio = Base64.encodeToString(ByteArray(320) { 0x11 }, Base64.NO_WRAP)
            serverSocket!!.send(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$b64Audio"}}]}}}"""
            )
            val waitSpeak = System.currentTimeMillis() + 3_000L
            while (!client.isModelSpeaking && System.currentTimeMillis() < waitSpeak) {
                Thread.sleep(15L)
            }
            assertTrue("Expected isModelSpeaking == true during audio output", client.isModelSpeaking)

            // Non-queued dispatch must be blocked while model is speaking
            assertFalse(
                ContextBudgetOrchestrator.dispatchLiveWhisperIfIdle(
                    liveClient = client,
                    orchestrated = normalResult,
                    forceImmediateOnTurnCompleteQueue = false
                )
            )
            assertEquals(0, clientPayloads.size)

            // Once turnComplete arrives, isModelSpeaking becomes false and boundary whisper dispatches cleanly
            serverSocket!!.send("""{"serverContent":{"turnComplete":true,"outputTranscription":{"text":"Haan bolo."}}}""")
            assertTrue(turnCompleteLatch.await(5, TimeUnit.SECONDS))
            val waitSilent = System.currentTimeMillis() + 2_000L
            while (client.isModelSpeaking && System.currentTimeMillis() < waitSilent) {
                Thread.sleep(15L)
            }
            assertFalse(client.isModelSpeaking)
            assertTrue(ContextBudgetOrchestrator.dispatchLiveWhisperIfIdle(client, normalResult))
            assertTrue(whisperReceivedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(clientPayloads.any { it.has("clientContent") })
        } finally {
            client.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun gate10_antiRepetition40TurnEncryptedSqliteLedger_multilingualChecksAndDay0WipeParity() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(20, JarvisAutonomousDatabase.DB_VERSION)

        var ts = 1_760_020_000_000L
        for (i in 1..42) {
            ts += 1_000L
            AntiRepetitionLedger.recordOpener(
                text = "Yaar opener number $i ready hai aaj",
                context = context,
                language = AssistantLanguage.HINGLISH,
                nowMs = ts
            )
            AntiRepetitionLedger.recordFiller(
                filler = "filler_slot_$i",
                context = context,
                language = AssistantLanguage.ENGLISH,
                nowMs = ts
            )
        }

        val snap = AntiRepetitionLedger.snapshot()
        assertEquals(40, snap.recentOpeners.size)
        assertEquals(40, snap.recentFillers.size)
        assertEquals(40, db.countAntiRepetitionEntries("OPENER"))
        assertEquals(40, db.countAntiRepetitionEntries("FILLER"))

        // Entries 1 & 2 evicted; entry 42 retained across encrypted reload
        assertFalse(AntiRepetitionLedger.isOpenerRepeated("Yaar opener number 1 ready hai aaj"))
        assertTrue(AntiRepetitionLedger.isOpenerRepeated("Yaar opener number 42 ready hai aaj"))
        assertTrue(AntiRepetitionLedger.isFillerRepeated("filler_slot_42"))

        AntiRepetitionLedger.loadFromStorage(context)
        assertEquals(40, AntiRepetitionLedger.snapshot().recentOpeners.size)
        assertTrue(AntiRepetitionLedger.isOpenerRepeated("Yaar opener number 42 ready hai aaj"))

        // Hinglish, Banglish, English banned clichés & toxic silver-lining detector
        assertTrue(AntiRepetitionLedger.containsBannedChatbotPhrase("How can I assist you today?"))
        assertTrue(AntiRepetitionLedger.containsBannedChatbotPhrase("Every cloud has a silver lining."))
        assertTrue(AntiRepetitionLedger.containsBannedChatbotPhrase("Chinta mat karo sab theek ho jayega."))
        assertTrue(AntiRepetitionLedger.containsBannedChatbotPhrase("Chinta koro na sob thik hoye jabe."))
        assertFalse(AntiRepetitionLedger.containsBannedChatbotPhrase("Bata yaar, kya scene hua aaj?"))

        // Day-0 Wipe clears SQLite v20 ledger + Prefs + RAM atomically
        val wipeReport = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = ts + 5_000L)
        assertTrue(wipeReport.success)
        assertEquals(0, db.countAntiRepetitionEntries())
        assertTrue(AntiRepetitionLedger.snapshot().recentOpeners.isEmpty())
        assertTrue(AntiRepetitionLedger.snapshot().recentFillers.isEmpty())
    }

    @Test
    fun gate11_extremeLayer1EmotionalArcAndTurn1SadnessLock_plusLayer2MicroMacroStillnessAndHurtInertia() {
        // 1. Beat granularity (2, 3, 4 beats) + [-1.0, +1.0] bounds + <= 0.45 delta clamp
        val baseRecord = JarvisAffectiveStateRecord(valence = 62f, arousal = 50f, attachment = 60f)
        val shortArc = EmotionalArcDirector.planTurnArc("Hey kya scene hai", baseRecord)
        val mediumArc = EmotionalArcDirector.planTurnArc("Yaar aaj kaam bohot smooth tha aur mood ekdum sahi lag raha hai", baseRecord)
        val longArc = EmotionalArcDirector.planTurnArc(
            "Bhai aaj subah se coding kar raha hoon phir coffee pee ke walk pe gaya aur ab lag raha hai poora feature end to end ready ho gaya",
            baseRecord
        )
        assertEquals(2, shortArc.beatCount)
        assertEquals(3, mediumArc.beatCount)
        assertEquals(4, longArc.beatCount)
        listOf(shortArc, mediumArc, longArc).forEach { plan ->
            assertTrue(plan.maxIntraTurnStepDelta <= EmotionalArcDirector.MAX_DELTA_PER_BEAT + 0.001f)
            plan.beats.forEach { b ->
                assertTrue(b.valence in -1.0f..1.0f)
                assertTrue(b.arousal in -1.0f..1.0f)
                assertTrue(b.dominance in -1.0f..1.0f)
            }
        }

        // 2. Turn-1 Sadness Empathy Lock across English, Hinglish, Banglish
        val sadnessInputs = listOf(
            "I feel so sad and lonely today",
            "Yaar mann bohot bhaari lag raha hai, rona aa raha hai",
            "Aj mon kharap, khub eka lagche"
        )
        sadnessInputs.forEach { input ->
            val sadArc = EmotionalArcDirector.planTurnArc(input, baseRecord)
            assertTrue("Expected SADNESS_EMPATHY_LOCK for '$input'", sadArc.sadnessEmpathyLock)
            assertFalse("Toxic silver lining must be blocked", sadArc.allowSilverLining)
            assertEquals(0.0f, sadArc.witGainCeiling, 0.0001f)
            assertTrue(sadArc.enableAffectiveDialog)
            val lead = sadArc.beats.first()
            assertTrue("Turn-1 V=${lead.valence}", lead.valence in -0.85f..-0.55f)
            assertTrue("Turn-1 A=${lead.arousal}", lead.arousal in -0.70f..-0.45f)
            assertTrue("Turn-1 D=${lead.dominance}", lead.dominance in -0.30f..0.0f)

            val sadMatrix = MicroMacroAffectMatrix.evaluate(
                arcPlan = sadArc,
                affectiveState = baseRecord,
                bondState = CompanionBondStateRecord(bondScore = 180, roastTolerance = 60)
            )
            assertEquals(StillnessGear.THOUGHTFUL_DEEP, sadMatrix.stillnessGear)
            assertTrue(sadMatrix.pauseTargetMs in 800..1_350)
            assertEquals(VocalOnsetStyle.TENDER_STOP_FIRST, sadMatrix.vocalOnset)
            assertEquals(0, sadMatrix.macroProfile.roastTolerance)
        }

        // 3. Rapid Snap vs Natural Flow gears
        val storyMatrix = MicroMacroAffectMatrix.evaluate(
            arcPlan = mediumArc,
            affectiveState = baseRecord,
            bondState = CompanionBondStateRecord(bondScore = 120, roastTolerance = 40),
            isStoryListeningTurn = true
        )
        assertEquals(StillnessGear.RAPID_SNAP, storyMatrix.stillnessGear)
        assertTrue(storyMatrix.pauseTargetMs in 180..320)

        val naturalMatrix = MicroMacroAffectMatrix.evaluate(
            arcPlan = shortArc,
            affectiveState = baseRecord,
            bondState = CompanionBondStateRecord(bondScore = 80, roastTolerance = 25),
            isStoryListeningTurn = false
        )
        assertEquals(StillnessGear.NATURAL_FLOW, naturalMatrix.stillnessGear)
        assertTrue(naturalMatrix.pauseTargetMs in 480..900)

        // 4. Rare expressive throttling (earned peak fires once, then cools down)
        EmotionalArcDirector.clearForTesting()
        val firstPeak = EmotionalArcDirector.planTurnArc("Bhai finally cracked the dream job!!", baseRecord)
        val secondPeakTooSoon = EmotionalArcDirector.planTurnArc("No way won first prize too!!", baseRecord)
        assertTrue(firstPeak.rareExpressiveUsed.isNotBlank())
        assertEquals("", secondPeakTooSoon.rareExpressiveUsed)

        // 5. Dignified Hurt inertia over neutral turns + warm repair acceleration
        var t = 1_760_030_000_000L
        val hurtState = AffectiveNeuroEngine.onUserTurnObservedSync(context, "chup bakwaas mat kar", nowMillis = t)
        assertTrue(hurtState.hurtScore >= 25f)
        val neutralCheck = AffectiveNeuroEngine.onUserTurnObservedSync(context, "acha sun ek kaam tha", nowMillis = t + 10_000L)
        assertTrue("Hurt should linger gently across early neutral turns (${neutralCheck.hurtScore})", neutralCheck.hurtScore > 15f)
        val repaired = AffectiveNeuroEngine.onUserTurnObservedSync(context, "arey yaar sorry my bad didn't mean it", nowMillis = t + 20_000L)
        assertEquals(0f, repaired.hurtScore, 0.01f)
        assertEquals(EmotionalMomentumState.MOOD_RECOVERY_ARC, repaired.momentumState)
    }

    @Test
    fun gate12_extremeLayer3ProsodySculptor_completeWitGainZeroSafetyOverride_andSingleAffectiveDowngrade() {
        val calmState = JarvisAffectiveStateRecord(valence = 70f, arousal = 62f, attachment = 72f, hurtScore = 0f)
        val happyArc = EmotionalArcDirector.planTurnArc("Bro let's joke around after finishing the sprint", calmState)
        val calmBond = CompanionBondStateRecord(bondScore = 220, roastTolerance = 75)
        val happyMatrix = MicroMacroAffectMatrix.evaluate(happyArc, calmState, calmBond)

        // Safe banter/story turn unlocks mixed snaps + hmm & positive witGain
        val safeStoryPlan = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = calmState,
            acousticStress = 0.12f,
            wingmanShieldActive = false,
            isStorySharingTurn = true,
            bondStageNumber = 3
        )
        assertTrue(safeStoryPlan.witGain > 0.0f)
        assertEquals(BackchannelBlendMode.MIX_SNAP_AND_HMM, safeStoryPlan.backchannelMode)

        // Complete witGain = 0.0f veto across ALL 4 required safety conditions
        val sadArc = EmotionalArcDirector.planTurnArc("I feel so sad today", calmState)
        val sadPlan = ProsodySculptor.sculpt(
            arcPlan = sadArc,
            matrixDecision = MicroMacroAffectMatrix.evaluate(sadArc, calmState, calmBond),
            affectiveState = calmState,
            acousticStress = 0.2f,
            wingmanShieldActive = false
        )
        assertEquals(0.0f, sadPlan.witGain, 0.0f)
        assertFalse(sadPlan.allowHypotheticalCuriosityHook)

        val stressPlan = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = calmState,
            acousticStress = 0.65f,
            wingmanShieldActive = false
        )
        assertEquals(0.0f, stressPlan.witGain, 0.0f)
        assertFalse(stressPlan.allowHypotheticalCuriosityHook)

        val hurtState = calmState.copy(hurtScore = 26f)
        val hurtPlan = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = hurtState,
            acousticStress = 0.1f,
            wingmanShieldActive = false
        )
        assertEquals(0.0f, hurtPlan.witGain, 0.0f)
        assertFalse(hurtPlan.allowHypotheticalCuriosityHook)

        val wingmanPlan = ProsodySculptor.sculpt(
            arcPlan = happyArc,
            matrixDecision = happyMatrix,
            affectiveState = calmState,
            acousticStress = 0.05f,
            wingmanShieldActive = true
        )
        assertEquals(0.0f, wingmanPlan.witGain, 0.0f)
        assertFalse(wingmanPlan.allowHypotheticalCuriosityHook)
        assertEquals("wingman_privacy_shield", wingmanPlan.safetyVetoReason)

        // Verify GeminiLive setup includes enableAffectiveDialog=true and downgrades once cleanly on 1007/1008
        val setup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Fluid psyche test",
            enableAffectiveDialog = true,
            enableProactiveAudio = true
        ).getJSONObject("setup")
        assertTrue(setup.getJSONObject("generationConfig").getBoolean("enableAffectiveDialog"))
        assertTrue(setup.getJSONObject("proactivity").getBoolean("proactiveAudio"))

        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            infiniteReconnectForCall = false,
            appContext = context
        )
        try {
            assertTrue(client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown name enableAffectiveDialog"))
            assertFalse("Second identical 1007/1008 affective rejection must NOT loop", client.tryStripUnsupportedOptionalFieldOnReject(1008, "Unknown name enableAffectiveDialog"))
        } finally {
            client.shutdown()
        }

        println("V7 Wave 3/6 (Elastic Neuro + Battery-Safe RealTimePsychePulse + 100-Token Budgeter + 40-Turn Ledger + Layers 1-3 + Turn-1 Sadness): PASS")
    }
}
