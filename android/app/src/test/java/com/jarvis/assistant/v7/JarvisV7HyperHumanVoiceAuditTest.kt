package com.jarvis.assistant.v7

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.testing.TestListenableWorkerBuilder
import com.jarvis.assistant.autoreply.ExtractedCommitment
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine
import com.jarvis.assistant.hyperawareness.AbsenceTier
import com.jarvis.assistant.hyperawareness.AffectiveNeuroEngine
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.BackchannelBlendMode
import com.jarvis.assistant.hyperawareness.BioClockPhase
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CameraFrameSample
import com.jarvis.assistant.hyperawareness.CameraMicroGesture
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.ConsumedInnerWorldSurface
import com.jarvis.assistant.hyperawareness.ContextBudgetCandidate
import com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator
import com.jarvis.assistant.hyperawareness.DominantInternalDrive
import com.jarvis.assistant.hyperawareness.EmotionalArcDirector
import com.jarvis.assistant.hyperawareness.EmotionalMomentumState
import com.jarvis.assistant.hyperawareness.FriendlyBetStatus
import com.jarvis.assistant.hyperawareness.FriendlyBetsEngine
import com.jarvis.assistant.hyperawareness.HumanMemoryRecallFilter
import com.jarvis.assistant.hyperawareness.HumanSelfCorrectionEngine
import com.jarvis.assistant.hyperawareness.InnerWorldDiscoveryRecord
import com.jarvis.assistant.hyperawareness.InnerWorldEngine
import com.jarvis.assistant.hyperawareness.InnerWorldReflectionRecord
import com.jarvis.assistant.hyperawareness.InnerWorldWorker
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisBioClock
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.Layer6Thresholds
import com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator
import com.jarvis.assistant.hyperawareness.MemoryRecallMode
import com.jarvis.assistant.hyperawareness.MicroMacroAffectMatrix
import com.jarvis.assistant.hyperawareness.ProsodySculptor
import com.jarvis.assistant.hyperawareness.PsycheSessionMode
import com.jarvis.assistant.hyperawareness.RealTimePsychePulse
import com.jarvis.assistant.hyperawareness.SelfCorrectionType
import com.jarvis.assistant.hyperawareness.SocialContextShield
import com.jarvis.assistant.hyperawareness.StillnessGear
import com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine
import com.jarvis.assistant.hyperawareness.VocalOnsetStyle
import com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer
import com.jarvis.assistant.memory.OpenCommitmentRecord
import com.jarvis.assistant.memory.TimelineEventRecord
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import com.jarvis.assistant.voice.ResponsePacingGear
import com.jarvis.assistant.voice.SilentHoldMuteController
import com.jarvis.assistant.voice.VapPauseClass
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * JARVIS V7 Ultimate — Waves 3–4 Dedicated Verification Suite (Gates 7–17):
 * - Gate 7: Elastic Neuro De-Saturation & BioPhase Equilibrium + Peak Celebration + Linear Decay
 * - Gate 8: Battery-Safe RealTimePsychePulse (1 Hz active only, 0 standby loops, lazy reconcile)
 * - Gate 9: ContextBudgetOrchestrator (<= 100 tokens, priority veto, !isModelSpeaking dispatch)
 * - Gate 10: 40-Turn Encrypted SQLite AntiRepetitionLedger + Day-0 Wipe Parity
 * - Gate 11: Layer 1 EmotionalArcDirector (2/3/4 beats, <=0.45 delta, Turn-1 Sadness) + Layer 2 Matrix
 * - Gate 12: Layer 3 ProsodySculptor (Complete witGain=0.0 safety veto incl. Wingman Shield) + Live Affective
 * - Gate 13: Layer 4 InnerWorld + Quota-Safe Google Search Grounding + SQLite v21 + WorkManager Safety
 * - Gate 14: Layer 4 Contiguous 7-Tier Absence Gradient & Shielded 10s Auto-Mic
 * - Gate 15: Layer 5 Debounced 7-Gesture Live Camera Engine + Low-Light Guard + Privacy Firewall
 * - Gate 16: Layer 5 90-Minute Screen-Time Care Fusion + Multimodal VAP + <=100-Token Orchestration
 * - Gate 17: Wave 4 Zero-Creepiness Outbound Sanitizer + Wave 4 Proof Line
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
        InnerWorldEngine.resetToDay0(context)
        AbsenceAwarenessEngine.clearForTesting()
        UnifiedAmbientFusionEngine.clearForTesting()
        Layer6TurnArbitrator.clearForTesting()
        SilentHoldMuteController.clearForTesting()
        SocialContextShield.clearForTesting(context)
        PrivacyShieldFirewall.setManualPause(false)
        ProactiveFollowUpMicController.clearForTesting(context)
        GeminiModelResolver.clearCacheForTesting()
    }

    @After
    fun tearDown() {
        JarvisBioClock.clearSimulationForTesting()
        RealTimePsychePulse.resetForTesting()
        EmotionalArcDirector.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        InnerWorldEngine.resetToDay0(context)
        AbsenceAwarenessEngine.clearForTesting()
        UnifiedAmbientFusionEngine.clearForTesting()
        Layer6TurnArbitrator.clearForTesting()
        SilentHoldMuteController.clearForTesting()
        SocialContextShield.clearForTesting(context)
        PrivacyShieldFirewall.setManualPause(false)
        ProactiveFollowUpMicController.clearForTesting(context)
        GeminiModelResolver.clearCacheForTesting()
    }

    @Test
    fun gate7_elasticNeuroDeSaturation_convergesNearBioPhaseWithoutV99Pinning_whileGenuinePeaksBreach88() {
        // Verify BioPhase equilibrium windows remain strictly inside [58..66] V and [45..55] A
        BioClockPhase.entries.forEach { phase ->
            val (eqV, eqA) = AffectiveNeuroEngine.computeBioPhaseEquilibrium(phase)
            assertTrue("Equilibrium V for $phase out of range: $eqV", eqV in 58f..66f)
            assertTrue("Equilibrium A for $phase out of range: $eqA", eqA in 45f..55f)
        }

        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.PEAK_DAY_2PM, nowMillis = 1_760_000_000_000L)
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
        val serverClosedLatch = CountDownLatch(1)
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        val serverSocketRef = AtomicReference<WebSocket?>(null)

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    serverSocketRef.set(webSocket)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(1000, null) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    serverClosedLatch.countDown()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    serverClosedLatch.countDown()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!serverSockets.contains(webSocket)) {
                        serverSockets.add(webSocket)
                    }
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
            serverSocketRef.get()!!.send(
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
            serverSocketRef.get()!!.send("""{"serverContent":{"turnComplete":true,"outputTranscription":{"text":"Haan bolo."}}}""")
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
            serverSockets.forEach { ws ->
                runCatching { ws.close(1000, "test complete") }
                runCatching { ws.cancel() }
            }
            runCatching { serverClosedLatch.await(1, TimeUnit.SECONDS) }
            Thread.sleep(50L)
            server.shutdown()
        }
    }

    @Test
    fun gate10_antiRepetition40TurnEncryptedSqliteLedger_multilingualChecksAndDay0WipeParity() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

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

    // =========================================================================
    // WAVE 4 OF 6 — EXTREME LAYERS 4 & 5 VERIFICATION (GATES 13–17)
    // =========================================================================

    @Test
    fun gate13_layer4InnerWorld_quotaSafeSearchGrounding_sqliteV21_andWorkManagerSafety(): Unit = runBlocking {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

        // Read-only SQLite guard must not crash on readOnly handles (Lock 6)
        val roPath = context.getDatabasePath(JarvisAutonomousDatabase.DB_NAME).absolutePath
        SQLiteDatabase.openDatabase(roPath, null, SQLiteDatabase.OPEN_READONLY).use { roDb ->
            assertTrue(roDb.isReadOnly)
            db.ensureSupplementalPhase3SchemaLocked(roDb)
        }

        val t0 = 1_760_100_000_000L
        InnerWorldEngine.clockOverrideForTesting = Clock.fixed(Instant.ofEpochMilli(t0), ZoneId.systemDefault())

        // Verify Search Grounding JSON contract (Lock 2)
        val searchPayload = InnerWorldEngine.buildSearchDiscoveryPayload("Kotlin Compose Canvas", t0)
        val toolsArr = searchPayload.getJSONArray("tools")
        assertTrue(toolsArr.getJSONObject(0).has("googleSearch"))
        assertFalse(searchPayload.optJSONObject("generationConfig")?.has("responseMimeType") ?: false)

        // Privacy scrubbing: ONLY sensitive seeds -> 0 API calls made
        val apiCallCount = AtomicInteger(0)
        val timelineRepo = UnifiedTimelineRepository.getInstance(context)
        timelineRepo.upsertOpenCommitment(
            OpenCommitmentRecord(
                id = "c_sensitive",
                summary = "HDFC netbanking password otp 441299 urgent",
                createdAtMs = t0
            )
        )
        val sensitiveOnlySkip = InnerWorldEngine.runCognitiveCycle(
            context = context,
            nowMillis = t0,
            isOnlineOverride = true,
            apiKeyOverride = "AIzaSyTestDummyKey123456789012345678901",
            reflectionGenerator = {
                apiCallCount.incrementAndGet()
                "Should never invoke"
            },
            searchClientOverride = { _, _ ->
                apiCallCount.incrementAndGet()
                null
            }
        )
        assertEquals(0, apiCallCount.get())
        assertFalse(sensitiveOnlySkip.executed)

        // Add safe active projects -> run cognitive cycle over MockWebServer via GeminiModelResolver
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = t0)
        InnerWorldEngine.clockOverrideForTesting = Clock.fixed(Instant.ofEpochMilli(t0), ZoneId.systemDefault())
        timelineRepo.upsertOpenCommitment(
            OpenCommitmentRecord(
                id = "c_safe_1",
                summary = "Android Compose Canvas animation sprint",
                createdAtMs = t0
            )
        )
        db.upsertPendingFollowUp(
            senderName = "Work",
            appPackage = "com.work.chat",
            appLabel = "WorkChat",
            commitment = ExtractedCommitment(
                summary = "Jetpack WorkManager optimization benchmark",
                triggerAtMillis = t0 + 3600_000L
            ),
            createdAtMs = t0,
            id = "fu_safe_2",
            sourceMessageId = "src_2"
        )

        val server = MockWebServer()
        val modelsJson = """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
        val reflectionJson = """{"candidates":[{"content":{"parts":[{"text":"Been thinking about that Canvas sprint and background task tuning — seems close to clicking."}]}}]}"""
        val discoveryJson = """{"candidates":[{"content":{"parts":[{"text":"Android announced a new Compose performance trace update today helpful for animation sprints."}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://developer.android.com/compose","title":"Android Compose"}}]}}]}"""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/models?") -> MockResponse().setResponseCode(200).setBody(modelsJson)
                    path.contains(":generateContent") -> {
                        val body = request.body.readUtf8()
                        if (body.contains("googleSearch")) {
                            MockResponse().setResponseCode(200).setBody(discoveryJson)
                        } else {
                            MockResponse().setResponseCode(200).setBody(reflectionJson)
                        }
                    }
                    else -> MockResponse().setResponseCode(200).setBody("{}")
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("").toString()
            GeminiModelResolver.baseUrlOverrideForTesting = baseUrl
            InnerWorldEngine.generateContentBaseUrlOverrideForTesting = baseUrl
            val testKey = "AIzaSyMockServerTestKey12345678901234567"

            val res1 = InnerWorldEngine.runCognitiveCycle(
                context = context,
                nowMillis = t0,
                isOnlineOverride = true,
                apiKeyOverride = testKey
            )
            assertTrue(res1.executed)
            assertTrue(res1.workerShouldSucceed)
            assertTrue(res1.reflectionsCreated >= 1)
            assertTrue(res1.discoveriesCreated >= 1)
            assertEquals(2, InnerWorldEngine.getSearchQueriesUsedToday(context, t0))

            // Encrypted persistence check (raw sqlite cipher columns != plaintext)
            val savedReflects = db.getEligibleInnerWorldReflections(t0, limit = 10, includeSurfaced = true)
            val savedDisc = db.getEligibleInnerWorldDiscoveries(t0, limit = 10, includeSurfaced = true)
            assertTrue(savedReflects.isNotEmpty())
            assertTrue(savedDisc.isNotEmpty())
            assertTrue(savedDisc.first().sourceUrl.startsWith("https://"))
            db.readableDatabase.rawQuery(
                "SELECT reflection_enc FROM ${JarvisAutonomousDatabase.TABLE_INNER_WORLD_REFLECTIONS} LIMIT 1",
                null
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertFalse(c.getString(0).contains("Canvas"))
            }

            // Enforce hard <= 4 daily search query cap across multiple cycles
            for (extra in 1..4) {
                InnerWorldEngine.runCognitiveCycle(
                    context = context,
                    nowMillis = t0 + extra * 1_000L,
                    isOnlineOverride = true,
                    apiKeyOverride = testKey,
                    reflectionGenerator = { "Second thought $extra on your side quests." },
                    searchClientOverride = { topic, _ ->
                        InnerWorldDiscoveryRecord(
                            id = "cap_$extra",
                            topic = topic,
                            summary = "Fresh note on $topic milestone $extra.",
                            createdAtMs = t0 + extra * 1_000L
                        )
                    }
                )
            }
            assertTrue(
                "Daily search quota must never exceed 4 (got ${InnerWorldEngine.getSearchQueriesUsedToday(context, t0)})",
                InnerWorldEngine.getSearchQueriesUsedToday(context, t0) <= InnerWorldEngine.MAX_DAILY_SEARCH_QUERIES
            )

            // Verify atomic single-surfacing + 24h TTL expiry + AntiRepetitionLedger recording
            val firstSurface = InnerWorldEngine.consumeSingleOrganicSurfacing(context, nowMillis = t0 + 10_000L)
            assertNotNull(firstSurface)
            // After 25h all 24h-TTL records expire cleanly
            assertNull(InnerWorldEngine.consumeSingleOrganicSurfacing(context, nowMillis = t0 + 25L * 3600_000L))

            // Verify 429 / 403 returns graceful Result.success() (never infinite retry loop)
            val retryServer = MockWebServer()
            retryServer.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":429}}"""))
            retryServer.start()
            try {
                InnerWorldEngine.generateContentBaseUrlOverrideForTesting = retryServer.url("").toString()
                val res429 = InnerWorldEngine.runCognitiveCycle(
                    context = context,
                    nowMillis = t0 + 86_400_000L,
                    isOnlineOverride = true,
                    apiKeyOverride = testKey
                )
                assertTrue(res429.workerShouldSucceed)
                assertEquals("quota_or_auth_graceful_skip", res429.skippedReason)
            } finally {
                retryServer.shutdown()
            }
        } finally {
            server.shutdown()
        }

        // WorkManager constraints + uninitialized WorkManager safety + Worker Result.success()
        val constraints = InnerWorldWorker.buildConstraints()
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresBatteryNotLow())
        assertFalse(InnerWorldWorker.schedule(context))
        val worker = TestListenableWorkerBuilder.from(context, InnerWorldWorker::class.java).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())

        // Day-0 fresh wipe clears v21 InnerWorld tables & prefs completely
        val wipe = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = t0 + 2_000L)
        assertTrue(wipe.success)
        assertEquals(0, db.countInnerWorldReflections(includeSurfaced = true))
        assertEquals(0, db.countInnerWorldDiscoveries(includeSurfaced = true))
    }

    @Test
    fun gate14_layer4Contiguous7TierAbsenceGradient_andShielded10sAutoMicHandoff() {
        val tBase = 1_760_200_000_000L

        // Verify strictly contiguous half-open intervals [0, ∞) including 15 min & 20 min boundaries
        assertEquals(AbsenceTier.TIER_0_SEAMLESS_PICKUP, AbsenceTier.resolveElapsedMs(0L))
        assertEquals(AbsenceTier.TIER_0_SEAMLESS_PICKUP, AbsenceTier.resolveElapsedMs(2L * 60_000L))
        assertEquals(AbsenceTier.TIER_1_MICRO_TRANSITION, AbsenceTier.resolveElapsedMs(3L * 60_000L))
        assertEquals(AbsenceTier.TIER_1_MICRO_TRANSITION, AbsenceTier.resolveElapsedMs(15L * 60_000L))
        assertEquals(AbsenceTier.TIER_1_MICRO_TRANSITION, AbsenceTier.resolveElapsedMs(20L * 60_000L))
        assertEquals(AbsenceTier.TIER_1_MICRO_TRANSITION, AbsenceTier.resolveElapsedMs(29L * 60_000L + 59_000L))
        assertEquals(AbsenceTier.TIER_2_BUDDY_VIBE_CHECK, AbsenceTier.resolveElapsedMs(30L * 60_000L))
        assertEquals(AbsenceTier.TIER_3_INNER_WORLD_BRIDGE, AbsenceTier.resolveElapsedMs(2L * 3600_000L))
        assertEquals(AbsenceTier.TIER_4_CYCLE_CONTINUITY, AbsenceTier.resolveElapsedMs(8L * 3600_000L))
        assertEquals(AbsenceTier.TIER_5_CANDID_FRIEND_TEASE, AbsenceTier.resolveElapsedMs(24L * 3600_000L))
        assertEquals(AbsenceTier.TIER_6_MULTILINGUAL_REUNION, AbsenceTier.resolveElapsedMs(72L * 3600_000L))
        assertEquals(AbsenceTier.TIER_6_MULTILINGUAL_REUNION, AbsenceTier.resolveElapsedMs(120L * 3600_000L))

        // Zero canned greetings across Hinglish, Banglish, English + repeat-ledger tracking
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.upsertInnerWorldDiscovery(
            InnerWorldDiscoveryRecord(
                id = "d_bridge_1",
                topic = "Compose Canvas performance",
                summary = "Compose 1.8 dropped a neat frame scheduling fix you were checking.",
                urgent = true,
                createdAtMs = tBase,
                expiresAtMs = tBase + 24L * 3600_000L
            )
        )
        listOf(
            AssistantLanguage.HINGLISH,
            AssistantLanguage.BENGLISH,
            AssistantLanguage.ENGLISH
        ).forEachIndexed { idx, lang ->
            val assess = AbsenceAwarenessEngine.assessReturn(
                context = context,
                lastInteractionMs = tBase,
                nowMillis = tBase + (idx + 3) * 3600_000L, // Tier 3 initially
                language = lang,
                consumeInnerWorld = (idx == 0)
            )
            assertFalse(AbsenceAwarenessEngine.containsBannedAbsenceCliche(assess.suggestedLine))
            assertFalse(ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(assess.openerDirective))
        }
        // Consumed discovery cannot surface a second time
        assertNull(InnerWorldEngine.consumeSingleOrganicSurfacing(context, nowMillis = tBase + 10_000L))

        // Shielded 10s Auto-Mic rules (Decision #2 + Lock 4): blocks all 6 forbidden states cleanly
        val urgentCandidate = ConsumedInnerWorldSurface(
            id = "u_1",
            isDiscovery = true,
            urgent = true,
            topic = "Flight alert",
            text = "Flight gate switched to Terminal 3 — abhi update kar doon?"
        )
        assertEquals(
            "blocked_quiet_hours",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = true,
                isQuietHoursOverride = true,
                nowMillis = tBase
            ).blockReason
        )
        SilentHoldMuteController.triggerVerbalMute(context, "shh")
        assertEquals(
            "blocked_silent_hold_mute",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = true,
                isQuietHoursOverride = false,
                nowMillis = tBase
            ).blockReason
        )
        SilentHoldMuteController.clearForTesting()

        SocialContextShield.activate(context, "wingman_test", nowMillis = tBase)
        assertEquals(
            "blocked_wingman_shield",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = true,
                isQuietHoursOverride = false,
                nowMillis = tBase
            ).blockReason
        )
        SocialContextShield.clearForTesting(context)

        assertEquals(
            "blocked_active_call",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = true,
                isCallActiveOverride = true,
                isQuietHoursOverride = false,
                nowMillis = tBase
            ).blockReason
        )
        assertEquals(
            "blocked_sadness_empathy_lock",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = true,
                isSadnessEmpathyLockActive = true,
                isCallActiveOverride = false,
                isQuietHoursOverride = false,
                nowMillis = tBase
            ).blockReason
        )
        assertEquals(
            "blocked_locked_without_earbuds",
            AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
                context = context,
                candidate = urgentCandidate,
                isScreenUnlocked = false,
                isEarbudsConnected = false,
                isCallActiveOverride = false,
                isQuietHoursOverride = false,
                nowMillis = tBase
            ).blockReason
        )

        // Allowed when screen unlocked in foreground -> opens 10s mic cleanly
        var micOpenedCount = 0
        val unlockedAllowed = AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
            context = context,
            candidate = urgentCandidate,
            isScreenUnlocked = true,
            isEarbudsConnected = false,
            isAppInForeground = true,
            isCallActiveOverride = false,
            isQuietHoursOverride = false,
            nowMillis = tBase,
            openMicSession = { micOpenedCount++ }
        )
        assertTrue(unlockedAllowed.allowed)
        assertTrue(unlockedAllowed.shouldOpen10sMic)
        assertEquals(1, micOpenedCount)
        ProactiveFollowUpMicController.clearForTesting(context)

        // Also allowed when locked WITH earbuds connected
        val earbudsAllowed = AbsenceAwarenessEngine.evaluateProactiveAutoMicHandoff(
            context = context,
            candidate = urgentCandidate,
            isScreenUnlocked = false,
            isEarbudsConnected = true,
            isAppInForeground = false,
            isCallActiveOverride = false,
            isQuietHoursOverride = false,
            nowMillis = tBase
        )
        assertTrue(earbudsAllowed.allowed)
    }

    @Test
    fun gate15_layer5Debounced7GestureCameraEngine_privacyFirewallAndLowLightGuard() {
        val t0 = 1_760_300_000_000L

        // Pure-Kotlin luma helper verification
        assertTrue(UnifiedAmbientFusionEngine.computeMeanLuma0To1(byteArrayOf(0, 0, 0, 0)) < 0.05f)
        assertTrue(UnifiedAmbientFusionEngine.computeMeanLuma0To1(byteArrayOf(-1, -1, -1, -1)) > 0.95f)

        // 1. Blocked when Live Camera & Visual Co-Presence are OFF (Decision #3)
        val idleRes = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(
                lumaMean0To1 = 0.65f,
                candidateGesture = CameraMicroGesture.HAND_WAVE,
                confidence = 0.95f,
                nowMs = t0
            ),
            isLiveCameraOrCoPresenceActive = false
        )
        assertFalse(idleRes.activeCameraGatePassed)
        assertFalse(SilentHoldMuteController.shouldBlockAudioUplink())

        // 2. Blocked by Privacy Firewall (Banking app + FLAG_SECURE)
        val firewallRes = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(
                lumaMean0To1 = 0.65f,
                candidateGesture = CameraMicroGesture.HEAD_NOD,
                confidence = 0.9f,
                foregroundPackage = "com.phonepe.app",
                isFlagSecureWindow = true,
                nowMs = t0 + 100L
            ),
            isLiveCameraOrCoPresenceActive = true
        )
        assertTrue(firewallRes.privacyBlocked)

        // 3. Dark-room LOW_LIGHT_UNKNOWN suppresses false stranger / mute triggers
        val darkRes = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(
                lumaMean0To1 = 0.05f,
                faceCount = 2,
                isStrangerDetected = true,
                candidateGesture = CameraMicroGesture.STRANGER_OR_MULTI_FACE,
                confidence = 0.99f,
                nowMs = t0 + 200L
            ),
            isLiveCameraOrCoPresenceActive = true
        )
        assertTrue(darkRes.lowLightUnknown)
        assertEquals(CameraMicroGesture.LOW_LIGHT_UNKNOWN, darkRes.confirmedGesture)
        assertFalse(SocialContextShield.isActive(t0 + 200L))

        // 4. Uniform >=450ms debounce: 1-frame 200ms flicker of FINGER_TO_LIPS MUST NOT mute
        val flicker1 = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, candidateGesture = CameraMicroGesture.FINGER_TO_LIPS, confidence = 0.9f, nowMs = t0 + 1_000L),
            isLiveCameraOrCoPresenceActive = true
        )
        val flicker2 = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, candidateGesture = CameraMicroGesture.FINGER_TO_LIPS, confidence = 0.9f, nowMs = t0 + 1_200L),
            isLiveCameraOrCoPresenceActive = true
        )
        assertFalse(flicker1.debounced)
        assertFalse(flicker2.debounced)
        assertFalse(SilentHoldMuteController.shouldBlockAudioUplink())

        // Sustained >= 450ms confirms FINGER_TO_LIPS -> SilentHoldMuteController engaged
        val confirmedHush = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, candidateGesture = CameraMicroGesture.FINGER_TO_LIPS, confidence = 0.92f, nowMs = t0 + 1_500L),
            isLiveCameraOrCoPresenceActive = true
        )
        assertTrue(confirmedHush.debounced)
        assertTrue(confirmedHush.silentHoldTriggered)
        assertTrue(SilentHoldMuteController.shouldBlockAudioUplink())
        SilentHoldMuteController.clearForTesting()

        // Debounced STRANGER_OR_MULTI_FACE (>= 450ms) triggers Wingman Shield + witGain zero
        UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, faceCount = 2, isStrangerDetected = true, nowMs = t0 + 2_000L),
            isLiveCameraOrCoPresenceActive = true
        )
        val multiFaceConfirmed = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, faceCount = 2, isStrangerDetected = true, nowMs = t0 + 2_500L),
            isLiveCameraOrCoPresenceActive = true
        )
        assertTrue(multiFaceConfirmed.wingmanShieldTriggered)
        assertTrue(multiFaceConfirmed.witGainForcedZero)
        assertTrue(SocialContextShield.isActive(t0 + 2_500L))
        SocialContextShield.clearForTesting(context)

        // Debounced FACEPALM activates care softening & zero wit
        UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, candidateGesture = CameraMicroGesture.FACEPALM, confidence = 0.9f, nowMs = t0 + 3_000L),
            isLiveCameraOrCoPresenceActive = true
        )
        val facepalmConfirmed = UnifiedAmbientFusionEngine.processCameraFrame(
            context = context,
            sample = CameraFrameSample(0.6f, candidateGesture = CameraMicroGesture.FACEPALM, confidence = 0.9f, nowMs = t0 + 3_500L),
            isLiveCameraOrCoPresenceActive = true
        )
        assertTrue(facepalmConfirmed.careSofteningActive)
        assertTrue(facepalmConfirmed.witGainForcedZero)
        assertTrue(UnifiedAmbientFusionEngine.isFatigueCareActive(t0 + 4_000L))
    }

    @Test
    fun gate16_layer5NinetyMinuteCareFusion_multimodalVap_and100TokenOrchestration() {
        val base = 1_760_400_000_000L
        UnifiedTimelineRepository.getInstance(context).upsertOpenCommitment(
            OpenCommitmentRecord(
                id = "comm_care_90",
                summary = "ship Wave 4 architecture review",
                createdAtMs = base
            )
        )

        // Streak starts, hits idle reset after >=10m gap, then builds uninterrupted 95 minutes
        val start = UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = true,
            nowMillis = base,
            pcActiveWindowOverride = "Android Studio - JarvisMainViewModel.kt"
        )
        assertFalse(start.due)
        UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = false,
            nowMillis = base + 12L * 60_000L
        )
        val restartedAt = base + 15L * 60_000L
        UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = true,
            nowMillis = restartedAt
        )
        for (m in 5..50 step 5) {
            UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
                context = context,
                isScreenOrPcActive = true,
                nowMillis = restartedAt + m * 60_000L
            )
        }
        val after50m = UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = true,
            nowMillis = restartedAt + 50L * 60_000L
        )
        assertFalse(after50m.due)

        for (m in listOf(55, 60, 65, 70, 75, 80, 85, 88)) {
            UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
                context = context,
                isScreenOrPcActive = true,
                nowMillis = restartedAt + m * 60_000L
            )
        }

        // Blocked by Wingman Shield even at 95m
        val shieldedCare = UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = true,
            nowMillis = restartedAt + 95L * 60_000L,
            wingmanShieldActive = true
        )
        assertFalse(shieldedCare.due)
        assertEquals("blocked_wingman_shield", shieldedCare.blockedReason)

        // Emits ONE warm-buddy care + commitment check-in line safely
        val emittedCare = UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
            context = context,
            isScreenOrPcActive = true,
            nowMillis = restartedAt + 96L * 60_000L,
            pcActiveWindowOverride = "Android Studio - JarvisMainViewModel.kt",
            wingmanShieldActive = false,
            sadnessLockActive = false,
            language = AssistantLanguage.HINGLISH
        )
        assertTrue(
            "Care must be due at 96m uninterrupted screen time (continuous=${emittedCare.continuousMinutes}, blockedReason=${emittedCare.blockedReason})",
            emittedCare.due
        )
        assertTrue(
            "Continuous minutes must be >= 90 (got ${emittedCare.continuousMinutes})",
            emittedCare.continuousMinutes >= 90
        )
        assertTrue(
            "Care directive should contain paani or break (got '${emittedCare.careDirective}')",
            emittedCare.careDirective.contains("paani", ignoreCase = true) || emittedCare.careDirective.contains("break", ignoreCase = true)
        )
        assertTrue(
            "Care directive should reference commitment (got '${emittedCare.careDirective}')",
            emittedCare.careDirective.contains("ship Wave 4 architecture review", ignoreCase = true)
        )
        assertFalse(
            "Care directive leaked telemetry: '${emittedCare.careDirective}'",
            ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(emittedCare.careDirective)
        )

        // Multimodal VAP Fusion: GAZE_AWAY holds turn, HEAD_NOD shifts turn, FACEPALM softens pacing
        val gazeHold = UnifiedAmbientFusionEngine.evaluateMultimodalVap(
            partialTranscript = "Yes I finished that part completely.",
            silenceDurationMs = 950L,
            utteranceDurationMs = 2_400L,
            visualGestureOverride = CameraMicroGesture.GAZE_AWAY,
            nowMillis = restartedAt + 97L * 60_000L
        )
        assertEquals(VapPauseClass.HOLD, gazeHold.finalVap.pauseClass)
        assertTrue("Expected multimodalAdjusted for GAZE_AWAY", gazeHold.multimodalAdjusted)

        val nodShift = UnifiedAmbientFusionEngine.evaluateMultimodalVap(
            partialTranscript = "Umm so",
            silenceDurationMs = 310L,
            utteranceDurationMs = 1_500L,
            visualGestureOverride = CameraMicroGesture.HEAD_NOD,
            nowMillis = restartedAt + 97L * 60_000L
        )
        assertEquals(VapPauseClass.SHIFT, nodShift.finalVap.pauseClass)
        assertTrue("Expected shouldDispatchAudioStreamEnd for HEAD_NOD gesture", nodShift.finalVap.shouldDispatchAudioStreamEnd)

        val fatiguePacing = UnifiedAmbientFusionEngine.evaluateMultimodalVap(
            partialTranscript = "Everything broke again",
            silenceDurationMs = 700L,
            utteranceDurationMs = 2_000L,
            visualGestureOverride = CameraMicroGesture.FACEPALM,
            nowMillis = restartedAt + 97L * 60_000L
        )
        assertEquals(ResponsePacingGear.EMOTIONAL_OR_HURT, fatiguePacing.finalVap.pacingGear)

        // Competing Wave 3 + Wave 4 candidates stay strictly <= 100 tokens inside ContextBudgetOrchestrator
        val rec = JarvisAffectiveStateRecord(valence = 68f, arousal = 56f, attachment = 72f)
        val arc = EmotionalArcDirector.planTurnArc("Let's check progress after that sprint", rec)
        val mat = MicroMacroAffectMatrix.evaluate(arc, rec, CompanionBondStateRecord(bondScore = 160))
        val pro = ProsodySculptor.sculpt(
            arcPlan = arc,
            matrixDecision = mat,
            affectiveState = rec,
            acousticStress = 0.15f,
            wingmanShieldActive = false
        )
        val wave4Cands = UnifiedAmbientFusionEngine.buildWave4ContextCandidates(
            absenceAssessment = AbsenceAwarenessEngine.assessReturn(context, base, base + 4L * 3600_000L),
            careResult = emittedCare,
            nowMillis = restartedAt + 97L * 60_000L
        )
        val orchestrated = ContextBudgetOrchestrator.composeLiveWhisper(
            arcPlan = arc,
            matrixDecision = mat,
            prosodyPlan = pro,
            optionalSparkHint = "Extra long decorative curiosity callback that tests strict budget pruning when urgent signals stack up",
            extraCandidates = wave4Cands + listOf(
                ContextBudgetCandidate("filler_overflow_a", priority = 90, text = "Low priority filler text one two three four five six seven eight nine ten eleven twelve"),
                ContextBudgetCandidate("filler_overflow_b", priority = 80, text = "Second low priority filler text one two three four five six seven eight nine ten")
            )
        )
        assertTrue(
            "Combined Wave 3+4 live whisper exceeded 100 tokens (${orchestrated.estimatedTokens})",
            orchestrated.estimatedTokens <= ContextBudgetOrchestrator.MAX_WHISPER_TOKENS
        )
    }

    @Test
    fun gate17_zeroCreepinessSanitizer_blocksAllLiteralTelemetryTerms_andPrintsWave4Pass() {
        val forbiddenTerms = listOf(
            "camera",
            "detected",
            "luma",
            "facepalm",
            "slump",
            "gaze",
            "450ms",
            "90 minutes",
            "90-minute",
            "tier 3",
            "telemetry",
            "accelerometer",
            "SQLite"
        )
        forbiddenTerms.forEach { term ->
            val dirty = "I saw via $term that you look tired right now."
            assertTrue("Expected leak detection for '$term'", ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(dirty))
            val sanitized = ZeroCreepinessSanitizer.sanitize(dirty)
            assertFalse(
                "Sanitizer leaked '$term' -> '$sanitized'",
                ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(sanitized)
            )
        }

        val auditSafe = ZeroCreepinessSanitizer.audit("Thoda paani pee le yaar, kaafi der se laga hai.")
        assertTrue(auditSafe.safe)
        assertTrue(auditSafe.leakedTokens.isEmpty())

        println("V7 Wave 4/6 (Layer 4 InnerWorld+Search Discovery+7-Tier Absence + Layer 5 7-Gesture Ambient+90m Care Fusion+Multimodal VAP): PASS")
    }

    // =========================================================================
    // WAVE 5 OF 6 — EXTREME LAYER 6 VERIFICATION (GATES 18–20)
    // =========================================================================

    @Test
    fun gate18_layer6ASelfCorrection_3LanguageCadence_antiConsecutive_andEmpathyStressTechMixedLock() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val baseMs = 1_760_200_000_000L

        // 1. 40 relaxed casual turns across Hinglish, Banglish, and English:
        //    strictly 10–15% cap (5 triggers / 40 = 12.5%), ZERO consecutive, zero repeated phrases, persisted to AntiRepetitionLedger
        var triggeredCount = 0
        var prevTriggered = false
        val observedLanguages = mutableSetOf<AssistantLanguage>()
        val capturedPhrases = mutableListOf<String>()
        val langs = listOf(AssistantLanguage.HINGLISH, AssistantLanguage.BENGLISH, AssistantLanguage.ENGLISH)

        for (i in 0 until 40) {
            val lang = langs[i % langs.size]
            val turnText = if (i % 16 == 13) {
                "wait no, you meant the weekend roadtrip plan right?"
            } else {
                "yaar aaj shaam ko coffee aur bakwaas karte hain number $i"
            }
            val decision = HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = turnText,
                language = lang,
                acousticStress = 0.25f,
                hurtScore = 5.0f,
                sadnessLockActive = false,
                wingmanShieldActive = false,
                quietHoursActive = false,
                nowMs = baseMs + i * 3_000L
            )
            assertTrue("Turn $i must be allowed (blocked=${decision.blockedReason})", decision.allowed)
            if (decision.triggered) {
                assertFalse("Self-correction fired on consecutive turns at i=$i", prevTriggered)
                if (i % 16 == 13 || i == 21) {
                    assertEquals(SelfCorrectionType.LIGHTHEARTED_MISREAD_REPAIR, decision.correctionType)
                } else {
                    assertEquals(SelfCorrectionType.PHRASING_REVISION, decision.correctionType)
                }
                assertTrue("Directive must be non-blank", decision.directive.isNotBlank())
                assertTrue("Sample phrase must be non-blank", decision.samplePhrase.isNotBlank())
                assertFalse(
                    "Self-correction directive leaked forbidden token: ${decision.directive}",
                    ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(decision.directive)
                )
                observedLanguages.add(lang)
                capturedPhrases.add(decision.samplePhrase)
                triggeredCount++
                prevTriggered = true
            } else {
                prevTriggered = false
            }
        }

        assertTrue(
            "40-turn self-correction rate must stay within 10..15% (4..6 triggers, got $triggeredCount)",
            triggeredCount in 4..6
        )
        assertTrue(
            "Distinct self-correction phrases should never repeat inside window",
            capturedPhrases.size == capturedPhrases.distinct().size
        )
        assertTrue("Expected at least 2 languages exercised in self-corrections", observedLanguages.size >= 2)

        // Verify persistence into AntiRepetitionLedger snapshot & SQLite across reload
        val ledgerEntries = AntiRepetitionLedger.snapshot().recentSelfCorrections
        assertTrue("AntiRepetitionLedger must record self-correction entries", ledgerEntries.size >= 4)

        // 2. Inclusive acousticStress boundary check (0.54f allowed vs 0.55f blocked) & hurt (> 15.0f blocked)
        HumanSelfCorrectionEngine.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        val okStressDecision = HumanSelfCorrectionEngine.evaluateTurn(
            context = context,
            userText = "chal chai peete hain mast",
            language = AssistantLanguage.HINGLISH,
            acousticStress = 0.54f,
            hurtScore = 15.0f,
            quietHoursActive = false,
            nowMs = baseMs + 200_000L
        )
        assertTrue("0.54f stress & 15.0f hurt must still be allowed", okStressDecision.allowed)

        // 3. Complete 0% suppression matrix across every required shield/technical/mixed lock
        val blockedCases = listOf(
            "coding_technical" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "Fix this Kotlin coroutine NullPointerException in JarvisMainViewModel",
                language = AssistantLanguage.ENGLISH,
                quietHoursActive = false
            ),
            "hardware_repair" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "Check ESP32 UART pinout voltage and solder this resistor on the PCB",
                language = AssistantLanguage.ENGLISH,
                quietHoursActive = false
            ),
            "mixed_casual_plus_tech" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "haha bro chill, btw why is my Gradle SQLite query throwing syntax error?",
                language = AssistantLanguage.HINGLISH,
                quietHoursActive = false
            ),
            "sadness_lock" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "bas yaar man nahi lag raha aaj",
                sadnessLockActive = true,
                quietHoursActive = false
            ),
            "deep_empathy_drive" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "thak gaya hoon kaafi",
                dominantDrive = DominantInternalDrive.DEEP_EMPATHY,
                quietHoursActive = false
            ),
            "anti_fix_it_lock" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "just venting right now buddy",
                antiFixItMode = true,
                quietHoursActive = false
            ),
            "hurt_over_15" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "kya chal raha hai aaj",
                hurtScore = 15.1f,
                quietHoursActive = false
            ),
            "stress_inclusive_0_55" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "kya chal raha hai aaj",
                acousticStress = Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD,
                quietHoursActive = false
            ),
            "wingman_shield" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "aur bata bhai kya scene hai",
                wingmanShieldActive = true,
                quietHoursActive = false
            ),
            "silent_hold" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "aur bata bhai kya scene hai",
                silentHoldActive = true,
                quietHoursActive = false
            ),
            "quiet_hours" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "aur bata bhai kya scene hai",
                quietHoursActive = true
            ),
            "active_call" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "aur bata bhai kya scene hai",
                activeCall = true,
                quietHoursActive = false
            ),
            "p1_p3_priority" to HumanSelfCorrectionEngine.evaluateTurn(
                context = context,
                userText = "aur bata bhai kya scene hai",
                isPriorityP1ToP3Active = true,
                quietHoursActive = false
            )
        )
        blockedCases.forEach { (label, result) ->
            assertFalse("$label MUST have allowed=false", result.allowed)
            assertFalse("$label MUST never trigger self-correction", result.triggered)
            assertTrue("$label must provide blockedReason", result.blockedReason.isNotBlank())
        }
        assertNotNull(db.readableDatabase)
    }

    @Test
    fun gate19_layer6BFriendlyBets_sqliteV22Migration_gamblingBlocklist_capsAndInnerWorldSurfacing() = runBlocking {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

        // 1. Verify v21 -> v22 migration adds every Wave 5 column cleanly & respects db.isReadOnly guard
        val roPath = context.getDatabasePath(JarvisAutonomousDatabase.DB_NAME).absolutePath
        SQLiteDatabase.openDatabase(roPath, null, SQLiteDatabase.OPEN_READONLY).use { roDb ->
            assertTrue(roDb.isReadOnly)
            db.ensureSupplementalPhase3SchemaLocked(roDb)
        }
        db.ensureSupplementalPhase3SchemaLocked(db.writableDatabase) // idempotent rerun

        val columns = mutableSetOf<String>()
        db.readableDatabase.rawQuery("PRAGMA table_info(${JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS})", null).use { c ->
            while (c.moveToNext()) {
                columns.add(c.getString(1))
            }
        }
        listOf(
            "id",
            "bet_id",
            "topic_enc",
            "jarvis_prediction_enc",
            "user_stance_enc",
            "fun_stake_enc",
            "bet_summary_enc",
            "target_check_time_ms",
            "check_after_ms",
            "status",
            "created_at"
        ).forEach { col ->
            assertTrue("Missing v22 friendly_bets column '$col' (found=$columns)", col in columns)
        }

        // Also test simulated v21 -> v22 onUpgrade from legacy 6-column table
        SQLiteDatabase.create(null).use { legacyDb ->
            legacyDb.execSQL(
                """
                CREATE TABLE ${JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS} (
                    id TEXT PRIMARY KEY,
                    bet_summary_enc TEXT NOT NULL,
                    target_check_time_ms INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            legacyDb.execSQL(
                "INSERT INTO ${JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS}(id, bet_summary_enc, target_check_time_ms, status, created_at) " +
                    "VALUES('legacy_bet_1', 'enc_dummy', 1760309999000, 'ACTIVE', 1760300000000)"
            )
            db.ensureFriendlyBetsV22SchemaColumns(legacyDb)
            legacyDb.rawQuery(
                "SELECT bet_id, check_after_ms FROM ${JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS} WHERE id = 'legacy_bet_1'",
                null
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("legacy_bet_1", c.getString(0))
                assertEquals(1_760_309_999_000L, c.getLong(1))
            }
        }

        // 2. Hard block real-money / gambling / payment-app wagers across English, Hinglish & Banglish
        val gamblingInputs = listOf(
            "Bet ₹500 on Sunday match" to "winner takes ₹500",
            "Rs 200 ki shart lagate hain" to "200 rs paytm",
            "Taka baji dhori 1000 taka" to "cash taka",
            "Dream11 team fantasy league wager" to "UPI gpay transfer"
        )
        val t0 = 1_760_300_000_000L
        gamblingInputs.forEach { (topic, stake) ->
            val rejected = FriendlyBetsEngine.proposeBet(
                db = db,
                topic = topic,
                jarvisPrediction = "Team A",
                userStance = "Team B",
                funStake = stake,
                bondStage = 3,
                checkAfterMs = t0 + 2L * 3600_000L,
                nowMs = t0
            )
            assertFalse("Real-money/gambling bet MUST be rejected: $topic", rejected.accepted)
            assertEquals("real_money_gambling_blocked", rejected.rejectedReason)
        }

        // 3. Enforce 6–12h proposal cooldown + <= 3 concurrent ACTIVE cap + encryption-at-rest + lifecycle states
        val b1Prop = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "Rahul finishes the night coding sprint before midnight",
            jarvisPrediction = "Finishes after 11:30 PM",
            userStance = "Done by 10:30 PM",
            funStake = "losers buy virtual masala chai",
            bondStage = 3,
            checkAfterMs = t0 + 28L * 3600_000L,
            nowMs = t0
        )
        assertTrue("First safe friendly bet must be proposed (${b1Prop.rejectedReason})", b1Prop.accepted)
        val b1Id = b1Prop.record!!.effectiveBetId()
        assertEquals(FriendlyBetStatus.PROPOSED, b1Prop.record!!.status)

        // Cooldown blocks immediate second proposal within 8h default cooldown
        val tooSoon = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "No coffee after 7pm tonight",
            jarvisPrediction = "Will sneak espresso",
            userStance = "Zero caffeine",
            funStake = "bragging rights",
            bondStage = 3,
            checkAfterMs = t0 + 30L * 3600_000L,
            nowMs = t0 + 2L * 3600_000L
        )
        assertFalse("Second proposal inside 8h cooldown must be blocked", tooSoon.accepted)
        assertEquals("bet_proposal_cooldown_active", tooSoon.rejectedReason)

        // Verify encrypted-at-rest raw columns in SQLite do not contain plaintext topic
        db.readableDatabase.rawQuery(
            "SELECT topic_enc, fun_stake_enc FROM ${JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS} WHERE id = ?",
            arrayOf(b1Id)
        ).use { c ->
            assertTrue("Bet row must exist in DB", c.moveToFirst())
            val rawTopicEnc = c.getString(0)
            val rawStakeEnc = c.getString(1)
            assertFalse("topic_enc must be encrypted at rest", rawTopicEnc.contains("night coding sprint", ignoreCase = true))
            assertFalse("fun_stake_enc must be encrypted at rest", rawStakeEnc.contains("masala chai", ignoreCase = true))
        }

        // Accept bet #1, propose & accept #2 and #3 after cooldowns, confirm 4th hits <= 3 active cap
        val b1Active = FriendlyBetsEngine.acceptBet(db, b1Id, nowMs = t0 + 60_000L)
        assertEquals(FriendlyBetStatus.ACTIVE, b1Active?.status)

        val t2 = t0 + 9L * 3600_000L
        val b2Prop = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "Morning walk before checking emails",
            jarvisPrediction = "Emails first",
            userStance = "Walk first",
            funStake = "first-class samosa bragging rights",
            bondStage = 3,
            checkAfterMs = t0 + 30L * 3600_000L,
            nowMs = t2
        )
        assertTrue(b2Prop.accepted)
        assertNotNull(FriendlyBetsEngine.acceptBet(db, b2Prop.record!!.effectiveBetId(), nowMs = t2 + 60_000L))

        val t3 = t2 + 9L * 3600_000L
        val b3Prop = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "Zero doomscrolling tonight",
            jarvisPrediction = "15 min reels slip",
            userStance = "Straight to sleep",
            funStake = "crown emoji",
            bondStage = 3,
            checkAfterMs = t0 + 32L * 3600_000L,
            nowMs = t3
        )
        assertTrue(b3Prop.accepted)
        assertNotNull(FriendlyBetsEngine.acceptBet(db, b3Prop.record!!.effectiveBetId(), nowMs = t3 + 60_000L))

        assertEquals(3, db.getActiveFriendlyBets(limit = 10).size)

        val t4 = t3 + 9L * 3600_000L
        val cappedProp = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "Fourth simultaneous challenge",
            jarvisPrediction = "Cap stops it",
            userStance = "Try adding",
            funStake = "bragging rights",
            bondStage = 3,
            checkAfterMs = t4 + 2L * 3600_000L,
            nowMs = t4
        )
        assertFalse("Concurrent active > 3 cap must block 4th proposal", cappedProp.accepted)
        assertEquals("max_active_bets_reached", cappedProp.rejectedReason)

        // 4. Due bet surfacing via InnerWorldEngine seeds + Layer6TurnArbitrator + ContextBudgetOrchestrator (<=100 tokens)
        //    and complete suppression under stress / hurt / sadness / Wingman Shield
        val dueAtMs = t0 + 29L * 3600_000L
        assertNull(
            "Due bet cue MUST be suppressed when hurt > 15",
            FriendlyBetsEngine.collectDueBetCallback(db, nowMs = dueAtMs, hurtScore = 16.0f, markSurfacedInSession = false)
        )
        assertNull(
            "Due bet cue MUST be suppressed when acousticStress >= 0.55f",
            FriendlyBetsEngine.collectDueBetCallback(db, nowMs = dueAtMs, acousticStress = 0.55f, markSurfacedInSession = false)
        )
        assertNull(
            "Due bet cue MUST be suppressed when Wingman Shield is ON",
            FriendlyBetsEngine.collectDueBetCallback(db, nowMs = dueAtMs, wingmanShieldActive = true, markSurfacedInSession = false)
        )
        assertNull(
            "Due bet cue MUST be suppressed under SADNESS_EMPATHY_LOCK",
            FriendlyBetsEngine.collectDueBetCallback(db, nowMs = dueAtMs, sadnessLockActive = true, markSurfacedInSession = false)
        )

        val seeds = InnerWorldEngine.collectNonSensitiveMemorySeeds(context, db, dueAtMs)
        assertTrue(
            "InnerWorldEngine seeds should include safe FRIENDLY_BET seed",
            seeds.any { it.first == "FRIENDLY_BET" && it.second.contains("night coding sprint", ignoreCase = true) }
        )

        val arb = Layer6TurnArbitrator.arbitrateCasualTurn(
            context = context,
            userText = "hey bro aaj ka kya scene hai",
            language = AssistantLanguage.HINGLISH,
            acousticStress = 0.2f,
            hurtScore = 0f,
            sadnessLockActive = false,
            wingmanShieldActive = false,
            quietHoursActive = false,
            nowMs = dueAtMs
        )
        assertEquals("DUE_FRIENDLY_BET", arb.selectedQuirkSlot)
        assertNotNull(arb.dueBetSurfaced)
        assertFalse(
            "Due bet directive leaked forbidden telemetry: ${arb.directive}",
            ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(arb.directive)
        )

        val betCandidates = Layer6TurnArbitrator.buildWave5ContextCandidates(arb)
        val aff = JarvisAffectiveStateRecord(valence = 70f, arousal = 56f, attachment = 70f)
        val arc = EmotionalArcDirector.planTurnArc("hey bro aaj ka kya scene hai", aff)
        val mat = MicroMacroAffectMatrix.evaluate(arc, aff, CompanionBondStateRecord(bondScore = 160))
        val pro = ProsodySculptor.sculpt(arc, mat, aff, acousticStress = 0.2f, wingmanShieldActive = false)
        val orchestrated = ContextBudgetOrchestrator.composeLiveWhisper(
            arcPlan = arc,
            matrixDecision = mat,
            prosodyPlan = pro,
            extraCandidates = betCandidates
        )
        assertTrue(
            "Combined Layer 6 live whisper exceeded 100 tokens (${orchestrated.estimatedTokens})",
            orchestrated.estimatedTokens <= ContextBudgetOrchestrator.MAX_WHISPER_TOKENS
        )
        assertTrue("layer6_due_friendly_bet" in orchestrated.includedIds)

        // Resolve lifecycle states: WON_BY_JARVIS, WON_BY_USER, and EXPIRED on stale grace timeout (and DRAW in gate20)
        val wonJarvis = FriendlyBetsEngine.resolveBet(db, b1Id, FriendlyBetStatus.WON_BY_JARVIS, nowMs = dueAtMs)
        assertEquals(FriendlyBetStatus.WON_BY_JARVIS, wonJarvis?.status)
        val wonUser = FriendlyBetsEngine.resolveBet(db, b2Prop.record!!.effectiveBetId(), FriendlyBetStatus.WON_BY_USER, nowMs = dueAtMs)
        assertEquals(FriendlyBetStatus.WON_BY_USER, wonUser?.status)
        val expiredCount = FriendlyBetsEngine.expireStaleBets(db, nowMs = t0 + 60L * 3600_000L)
        assertEquals(1, expiredCount)
        assertEquals(FriendlyBetStatus.EXPIRED, db.getFriendlyBetById(b3Prop.record!!.effectiveBetId())?.status)

        // Day-0 wipe parity clears all bets & Layer 6 buffers
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = dueAtMs + 60_000L)
        assertTrue("Fresh-Start Wipe must remove all friendly bets", db.getAllFriendlyBets(limit = 20).isEmpty())
    }

    @Test
    fun gate20_layer6CHumanMemoryRecallFilter_totCap_exactRecallOverride_andMutualExclusion() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val repo = UnifiedTimelineRepository.getInstance(context)
        val nowMs = 1_760_400_000_000L

        // 1. Prompt-layer-only raw timestamp stripping keeps stored SQLite rows 100% intact
        val rawIsoFact = "2026-10-12 21:30 par tu ne electric cycle ke liye battery pack dekha tha"
        repo.appendEvent(
            TimelineEventRecord(
                content = rawIsoFact,
                languageRegister = "HINGLISH",
                createdAtMs = nowMs - 3L * 24 * 3600_000L
            )
        )
        val filteredHinglish = HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
            memorySnippet = rawIsoFact,
            userQuery = "haan woh cycle wala scene yaad hai?",
            language = AssistantLanguage.HINGLISH,
            context = context,
            nowMs = nowMs,
            quietHoursActive = false,
            allowTotThisTurn = false
        )
        assertTrue("Raw ISO timestamps must be stripped on casual recall", filteredHinglish.rawTimestampsStripped)
        assertFalse(
            "Filtered prompt memory must NOT contain raw '2026-10-12' or '21:30'",
            filteredHinglish.filteredText.contains("2026-10-12") || filteredHinglish.filteredText.contains("21:30")
        )
        assertEquals(MemoryRecallMode.FUZZY_HUMAN, filteredHinglish.mode)

        // Verify stored Timeline SQLite record remained untouched
        val storedRows = repo.loadPage(cursorId = null, limit = 10).items
        assertTrue(
            "Underlying SQLite timeline record must remain verbatim untouched",
            storedRows.any { it.content == rawIsoFact }
        )

        // Banglish & English relational time stripping check
        val filteredBanglish = HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
            memorySnippet = "2026-10-10 09:15 e coffee shop plan korechilam",
            userQuery = "oi addar kotha mone ache?",
            language = AssistantLanguage.BENGLISH,
            context = context,
            nowMs = nowMs,
            quietHoursActive = false,
            allowTotThisTurn = false
        )
        assertFalse(filteredBanglish.filteredText.contains("2026-10-10"))
        assertFalse(filteredBanglish.filteredText.contains("09:15"))

        val filteredEnglish = HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
            memorySnippet = "2026-10-11 19:45 finished soldering the OLED display module",
            userQuery = "remember that cool build weekend?",
            language = AssistantLanguage.ENGLISH,
            context = context,
            nowMs = nowMs,
            quietHoursActive = false,
            allowTotThisTurn = false
        )
        assertFalse(
            "Filtered English memory must not contain raw ISO date '2026-10-11': ${filteredEnglish.filteredText}",
            filteredEnglish.filteredText.contains("2026-10-11")
        )
        assertFalse(
            "Filtered English memory must not contain raw time '19:45': ${filteredEnglish.filteredText}",
            filteredEnglish.filteredText.contains("19:45")
        )

        // 2. 3-Language EXACT_RECALL_OVERRIDE bypass (0% fuzziness, 0% TOT, raw exact numbers/dates preserved)
        val exactQueries = listOf(
            AssistantLanguage.HINGLISH to "exact kab aur kitne baje flight booked thi?",
            AssistantLanguage.BENGLISH to "kobe bolechilam ar koytay train ache date ta bol?",
            AssistantLanguage.ENGLISH to "what exact date, time, and error code did we log?"
        )
        exactQueries.forEach { (lang, query) ->
            assertTrue("Query must trigger exact-recall detector: $query", HumanMemoryRecallFilter.isExactRecallQuery(query))
            val res = HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
                memorySnippet = rawIsoFact,
                userQuery = query,
                language = lang,
                context = context,
                nowMs = nowMs,
                quietHoursActive = false,
                allowTotThisTurn = true
            )
            assertEquals("Expected EXACT_RECALL_OVERRIDE for '$query'", MemoryRecallMode.EXACT_RECALL_OVERRIDE, res.mode)
            assertTrue(res.exactRecallOverride)
            assertFalse("Exact recall MUST never trigger TOT pause", res.totPauseTriggered)
            assertFalse("Exact recall MUST NOT strip raw timestamps", res.rawTimestampsStripped)
            assertEquals(rawIsoFact, res.filteredText)
        }

        // 3. Rare 10–12% TOT recall cap & 0 consecutive turns across 40 eligible memory turns
        HumanMemoryRecallFilter.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        var totHits = 0
        var prevTot = false
        for (i in 0 until 40) {
            val lang = when (i % 3) {
                0 -> AssistantLanguage.HINGLISH
                1 -> AssistantLanguage.BENGLISH
                else -> AssistantLanguage.ENGLISH
            }
            val res = HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
                memorySnippet = "2026-10-08 18:10 talked about roadtrip snacks item $i",
                userQuery = "haan woh roadtrip wala kya tha",
                language = lang,
                context = context,
                nowMs = nowMs + i * 2_000L,
                quietHoursActive = false,
                allowTotThisTurn = true
            )
            if (res.totPauseTriggered) {
                assertFalse("TOT pause must NEVER fire on consecutive turns (i=$i)", prevTot)
                assertEquals(MemoryRecallMode.TOT_PAUSE_RECOVER, res.mode)
                assertTrue(
                    "TOT output must include immediate self-recovery text: ${res.filteredText}",
                    res.filteredText.contains("roadtrip", ignoreCase = true)
                )
                totHits++
                prevTot = true
            } else {
                prevTot = false
            }
        }
        assertTrue("40-turn TOT rate must stay strictly within 10–12% (4 turns = 10%, got $totHits)", totHits in 4..5)

        // 4. Layer6TurnArbitrator Mutual Exclusion Guarantee (<= 1 quirk per turn: Due Bet > TOT > Self-Correction)
        Layer6TurnArbitrator.clearForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        // Propose & accept a due bet, and run a multi-turn sequence that exercises TOT + Self-Correction turn slots
        val prop = FriendlyBetsEngine.proposeBet(
            db = db,
            topic = "Weekend guitar practice streak",
            jarvisPrediction = "3 days",
            userStance = "5 days",
            funStake = "virtual samosa",
            bondStage = 3,
            checkAfterMs = nowMs + 15L * 60_000L,
            nowMs = nowMs
        )
        assertTrue(prop.accepted)
        FriendlyBetsEngine.acceptBet(db, prop.record!!.effectiveBetId(), nowMs = nowMs + 1_000L)

        // Turn at nowMs + 20m: Due bet is active, so Arbitration picks DUE_FRIENDLY_BET and excludes TOT & Self-Correction
        val betTurn = Layer6TurnArbitrator.arbitrateCasualTurn(
            context = context,
            userText = "aur bata bhai kya scene hai aaj",
            recalledMemorySnippet = rawIsoFact,
            language = AssistantLanguage.HINGLISH,
            quietHoursActive = false,
            nowMs = nowMs + 20L * 60_000L
        )
        assertEquals("DUE_FRIENDLY_BET", betTurn.selectedQuirkSlot)
        assertNotNull(betTurn.dueBetSurfaced)
        assertFalse(betTurn.totApplied)
        assertFalse(betTurn.selfCorrectionApplied)

        // Over 40 subsequent casual turns, at most ONE Layer-6 quirk slot may ever be active per turn
        FriendlyBetsEngine.resolveBet(db, prop.record!!.effectiveBetId(), FriendlyBetStatus.DRAW, nowMs = nowMs + 21L * 60_000L)
        for (t in 0 until 40) {
            val arb = Layer6TurnArbitrator.arbitrateCasualTurn(
                context = context,
                userText = "chal yaar chill karte hain aaj shaam turn $t",
                recalledMemorySnippet = "2026-10-09 20:00 we joked about late night noodles $t",
                language = AssistantLanguage.HINGLISH,
                quietHoursActive = false,
                nowMs = nowMs + 22L * 60_000L + t * 2_000L
            )
            val activeCount = listOf(
                arb.dueBetSurfaced != null,
                arb.totApplied,
                arb.selfCorrectionApplied
            ).count { it }
            assertTrue("Layer6TurnArbitrator violated <= 1 quirk/turn at t=$t (slot=${arb.selectedQuirkSlot})", activeCount <= 1)
        }

        // 5. ZeroCreepinessSanitizer catches & scrubs every Wave 5 internal protocol/DB token
        val wave5ForbiddenTokens = listOf(
            "bet_id",
            "check_after_ms",
            "PROPOSED",
            "WON_BY_JARVIS",
            "WON_BY_USER",
            "TOT_RECALL",
            "SELF_CORRECTION",
            "EXACT_RECALL_OVERRIDE",
            "12% cap",
            "15% cap"
        )
        wave5ForbiddenTokens.forEach { token ->
            val dirty = "Internal debug note $token active for this memory."
            assertTrue("ZeroCreepinessSanitizer failed to flag Wave 5 token '$token'", ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(dirty))
            val clean = ZeroCreepinessSanitizer.sanitize(dirty)
            assertFalse(
                "ZeroCreepinessSanitizer failed to scrub Wave 5 token '$token' -> '$clean'",
                ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(clean)
            )
        }

        println("V7 Wave 5/6 (Layer 6 Self-Correction + Persistent Friendly Bets + Fuzzy/TOT Recall & Exact-Recall Bypass): PASS")
    }
}
