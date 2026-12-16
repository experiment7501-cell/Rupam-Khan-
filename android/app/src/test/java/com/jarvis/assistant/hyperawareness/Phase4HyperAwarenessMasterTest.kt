package com.jarvis.assistant.hyperawareness

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.AutoReplyDecisionStatus
import com.jarvis.assistant.autoreply.AutoReplyGuardrailEngine
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.CommitmentExtractor
import com.jarvis.assistant.autoreply.CommitmentReminderScheduler
import com.jarvis.assistant.autoreply.CommitmentTimingType
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.ExtractedCommitment
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.SensorEnvironmentState
import com.jarvis.assistant.autoreply.UrgencyClassifier
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Phase4HyperAwarenessMasterTest {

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
        ConversationalHyperAwarenessEngine.clearForTesting()
        VoiceHardwareResilienceManager.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
        ProactivePresenceEngine.clearForTesting()
        ProactiveBriefingManager.clearForTesting()
        BondEscalationEngine.clearForTesting()
        UnifiedConversationMemory.clearForTesting()
        RealLifeHabitObserver.clearForTesting()
        PlayfulTtsModulator.clearDiagnosticsForTesting()
        UnifiedMemoryRepository.resetInstanceForTesting()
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

    private fun fixedClockAt(
        hour24: Int,
        minute: Int = 0,
        dayOffset: Long = 0L
    ): Pair<Clock, Long> {
        val zone = ZoneId.systemDefault()
        val zdt = ZonedDateTime.of(
            LocalDate.of(2026, 6, 15).plusDays(dayOffset),
            LocalTime.of(hour24, minute),
            zone
        )
        val epochMs = zdt.toInstant().toEpochMilli()
        return Clock.fixed(Instant.ofEpochMilli(epochMs), zone) to epochMs
    }

    @Test
    fun encryptedDatabaseMigration_v14ToV15_preservesLegacyRowsAndEncryptsPhase4Tables() {
        val dbHelper = JarvisAutonomousDatabase.getInstance(context)
        val rawDb = SQLiteDatabase.create(null)
        try {
            // Simulate a v14 database containing pre-existing pending_follow_ups row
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
                    resolved INTEGER NOT NULL DEFAULT 0,
                    source_message_id TEXT NOT NULL DEFAULT '',
                    source_origin TEXT NOT NULL DEFAULT 'incoming',
                    timing_type TEXT NOT NULL DEFAULT 'UNTIMED',
                    trigger_at_millis INTEGER,
                    reminder_status TEXT NOT NULL DEFAULT 'PENDING',
                    snooze_count INTEGER NOT NULL DEFAULT 0,
                    intent_fingerprint TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent()
            )
            rawDb.insert(
                "pending_follow_ups",
                null,
                ContentValues().apply {
                    put("id", "legacy_v14_row")
                    put("sender_name_enc", "enc_sender")
                    put("sender_key", "mom")
                    put("app_package", "com.whatsapp")
                    put("app_label", "WhatsApp")
                    put("summary_enc", "enc_summary")
                    put("due_hint_enc", "")
                    put("urgency", "normal")
                    put("created_at_ms", 1_750_000_000_000L)
                    put("resolved", 0)
                    put("timing_type", "UNTIMED")
                    put("reminder_status", "PENDING")
                }
            )

            // Execute additive v14 -> v15 upgrade
            dbHelper.onUpgrade(rawDb, 14, 15)

            // Legacy row must survive untouched
            rawDb.rawQuery(
                "SELECT id, sender_key FROM pending_follow_ups WHERE id = ?",
                arrayOf("legacy_v14_row")
            ).use { c ->
                assertTrue("Legacy v14 row must be preserved across v15 upgrade", c.moveToFirst())
                assertEquals("mom", c.getString(1))
            }

            // New Phase 4 tables must exist
            val createdTables = mutableSetOf<String>()
            rawDb.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                while (c.moveToNext()) createdTables.add(c.getString(0))
            }
            assertTrue("episodic_memories table must exist after v15 upgrade", "episodic_memories" in createdTables)
            assertTrue("proactive_checkin_history table must exist after v15 upgrade", "proactive_checkin_history" in createdTables)
        } finally {
            rawDb.close()
        }

        // Verify AES-256-GCM encryption at rest on actual v15 database
        val secretFact = "Preparing final Motorola audio presentation for Friday"
        val saved = dbHelper.upsertEpisodicMemory(
            EpisodicMemoryRecord(
                id = "ep_enc_check",
                category = EpisodicMemoryCategory.PROJECT_HOBBY,
                factSummary = secretFact,
                emotionalTone = EpisodicEmotionalTone.EXCITED,
                salienceScore = 0.9f,
                sourceType = EpisodicSourceType.DIRECT_CHAT,
                createdAtMillis = System.currentTimeMillis()
            )
        )
        assertEquals(secretFact, saved.factSummary)

        dbHelper.readableDatabase.rawQuery(
            "SELECT fact_summary_enc FROM episodic_memories WHERE id = ?",
            arrayOf(saved.id)
        ).use { c ->
            assertTrue(c.moveToFirst())
            val rawEncrypted = c.getString(0)
            assertFalse("Raw SQLite column must NOT store plaintext fact", rawEncrypted.contains("Motorola"))
            assertFalse("Raw SQLite column must NOT equal plaintext", rawEncrypted == secretFact)
        }
    }

    @Test
    fun coreMemory12HourCooldown_persistsAcrossAppRestartAndExpiresAfter12Hours() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 10, minute = 0)
        val zone = ZoneId.systemDefault()
        val t6hMs = t0Ms + 6L * 3600_000L
        val t12h1mMs = t0Ms + 12L * 3600_000L + 60_000L

        // Seed a permanent Core Memory in JarvisVaultDatabase
        val coreMemory = JarvisVaultDatabase.getInstance(context).upsertMemory(
            fact = "Building Phase 4 Stoney voice awareness for JARVIS",
            category = MemoryCategory.FACTS,
            importance = 5
        )
        val config = UserPersonalizationConfig(
            companionMode = AutonomousCompanionMode.ALIVE,
            publicSpeakerGuardEnabled = true,
            quietHoursEnabled = false
        )

        // T=0: First session before restart -> Core memory is eligible & proactively mentioned
        ProactivePresenceEngine.clockOverrideForTesting = clockT0
        val repoBeforeRestart = UnifiedMemoryRepository(context, clockT0)
        val evalAtT0 = ProactivePresenceEngine.evaluate8Gates(
            config = config,
            evalCtx = ProactiveEvaluationContext(
                nowMs = t0Ms,
                minutesSinceLastUserTalk = 120L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            memoryRepo = repoBeforeRestart
        )
        assertTrue("Core memory should pass all 8 gates at T=0", evalAtT0.passedAll8Gates)
        assertEquals(coreMemory.id, evalAtT0.selectedMemory?.id)

        val publishedCard = ProactivePresenceEngine.commitProactiveOpener(
            context = context,
            config = config,
            gateResult = evalAtT0,
            evalCtx = ProactiveEvaluationContext(
                nowMs = t0Ms,
                minutesSinceLastUserTalk = 120L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            memoryRepo = repoBeforeRestart,
            llmRawOutput = "[PROACTIVE_SPEAK] Stoney voice awareness pe kaam kaisa chal raha hai?"
        )
        assertNotNull("Whisper card should be published at T=0", publishedCard)

        // SIMULATE FULL APP RESTART / PROCESS KILL (clear ALL RAM singletons, keep same v15 SQLite DB)
        UnifiedMemoryRepository.resetInstanceForTesting()
        ProactivePresenceEngine.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()

        // T+6h after restart -> Core memory MUST remain excluded by persistent v15 proactive_checkin_history
        val clockT6h = Clock.fixed(Instant.ofEpochMilli(t6hMs), zone)
        ProactivePresenceEngine.clockOverrideForTesting = clockT6h
        val repoAfterRestart6h = UnifiedMemoryRepository(context, clockT6h)
        val eligibleAt6h = repoAfterRestart6h.getEligibleGroundedMemoriesForProactive(nowMs = t6hMs)
        assertTrue(
            "Core memory used at T=0 MUST stay excluded at T+6h across app restart",
            eligibleAt6h.none { it.id == coreMemory.id }
        )

        val evalAtT6h = ProactivePresenceEngine.evaluate8Gates(
            config = config,
            evalCtx = ProactiveEvaluationContext(
                nowMs = t6hMs,
                minutesSinceLastUserTalk = 120L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            memoryRepo = repoAfterRestart6h
        )
        assertFalse("Gate 7 must block repeating cooled-down Core memory at T+6h", evalAtT6h.passedAll8Gates)
        assertEquals(7, evalAtT6h.failedGateNumber)

        // T+12h+1m after restart -> Core memory MUST become eligible again
        UnifiedMemoryRepository.resetInstanceForTesting()
        ProactivePresenceEngine.clearForTesting()
        val clockT12h1m = Clock.fixed(Instant.ofEpochMilli(t12h1mMs), zone)
        ProactivePresenceEngine.clockOverrideForTesting = clockT12h1m
        val repoAfter12h = UnifiedMemoryRepository(context, clockT12h1m)
        val eligibleAt12h1m = repoAfter12h.getEligibleGroundedMemoriesForProactive(nowMs = t12h1mMs)
        assertTrue(
            "Core memory MUST become eligible again at T+12h+1m",
            eligibleAt12h1m.any { it.id == coreMemory.id }
        )

        val evalAt12h1m = ProactivePresenceEngine.evaluate8Gates(
            config = config,
            evalCtx = ProactiveEvaluationContext(
                nowMs = t12h1mMs,
                minutesSinceLastUserTalk = 120L,
                contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
            ),
            memoryRepo = repoAfter12h
        )
        assertTrue("Core memory should pass all 8 gates again after 12h cooldown expires", evalAt12h1m.passedAll8Gates)
        assertEquals(coreMemory.id, evalAt12h1m.selectedMemory?.id)
    }

    @Test
    fun pinEpisodicToCore_carriesOver12HourCooldownAndNeverResetsRepeatWindow() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 9, minute = 0)
        val zone = ZoneId.systemDefault()
        val t1hMs = t0Ms + 3600_000L
        val t6hMs = t0Ms + 6L * 3600_000L
        val t12h1mMs = t0Ms + 12L * 3600_000L + 60_000L

        val repoT0 = UnifiedMemoryRepository(context, clockT0)
        val savedEp = repoT0.captureEpisodicMemory(
            factSummary = "Preparing for Android system design mock interview",
            category = EpisodicMemoryCategory.MILESTONE,
            emotionalTone = EpisodicEmotionalTone.EXCITED,
            salienceScore = 0.88f
        )
        assertNotNull(savedEp)
        val epEntry = repoT0.refresh().first { it.id == savedEp!!.id }

        // Mention Auto-Episodic memory at T=0
        repoT0.recordProactiveMention(
            entry = epEntry,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE.wireValue,
            openerText = "How is the Android system design prep going?",
            nowMs = t0Ms
        )

        // Pin Episodic -> Core at T+1h
        val pinnedCore = repoT0.pinEpisodicToCore(savedEp!!.id, nowMs = t1hMs)
        assertNotNull("Pinning episodic memory must create permanent Core record", pinnedCore)
        assertNull(
            "Decaying episodic duplicate must be removed after Pin to Core",
            JarvisAutonomousDatabase.getInstance(context).getEpisodicMemoryById(savedEp.id)
        )

        // Simulate restart at T+6h -> Promoted Core memory MUST still honor carried-over 12h cooldown
        UnifiedMemoryRepository.resetInstanceForTesting()
        val repoT6h = UnifiedMemoryRepository(context, Clock.fixed(Instant.ofEpochMilli(t6hMs), zone))
        val eligibleAt6h = repoT6h.getEligibleGroundedMemoriesForProactive(nowMs = t6hMs)
        assertTrue(
            "Pin-to-Core MUST carry over recent last_mentioned_at_ms so it never repeats at T+6h",
            eligibleAt6h.none { it.id == pinnedCore!!.id }
        )

        // T+12h+1m -> Promoted Core memory becomes eligible again
        val repoT12h = UnifiedMemoryRepository(context, Clock.fixed(Instant.ofEpochMilli(t12h1mMs), zone))
        val eligibleAt12h = repoT12h.getEligibleGroundedMemoriesForProactive(nowMs = t12h1mMs)
        assertTrue(
            "Promoted Core memory should become eligible again at T+12h+1m",
            eligibleAt12h.any { it.id == pinnedCore!!.id && it.tier == UnifiedMemoryTier.CORE }
        )
    }

    @Test
    fun unifiedMemoryPrivacy_atomicDeletePurgesActiveWhisperCardAndBlocksAmbientOrSecrets() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 14, minute = 0)
        ProactivePresenceEngine.clockOverrideForTesting = clockT0
        val repo = UnifiedMemoryRepository(context, clockT0)

        // 1. Ambient Human Guard MUST block accidental episodic capture
        ConversationalHyperAwarenessEngine.onIncomingSpeech("Bhaiya ye kitne ka hai?")
        assertEquals(
            LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD,
            ConversationalHyperAwarenessEngine.currentState
        )
        assertNull(
            "Ambient chatter must NEVER be persisted to EpisodicMemory",
            repo.captureEpisodicMemory("Bhaiya ye 50 rupay ka aalu pack kar do")
        )

        // Explicit "Jarvis yaad rakhna..." MUST be allowed even if state was ambient
        val explicitSave = repo.captureEpisodicMemory(
            factSummary = "Remind about gym shoe order tonight",
            rawTranscriptForPrivacyCheck = "Jarvis yaad rakhna mujhe gym shoe order check karna hai"
        )
        assertNotNull("Explicit Jarvis remember command must be allowed", explicitSave)

        // 2. Phase 3 Zero-Leak OTP / PIN / Secret filter MUST block secrets
        ConversationalHyperAwarenessEngine.resetToActiveDialogue("test")
        assertNull(repo.captureEpisodicMemory("My bank OTP is 482910 for transfer"))
        assertNull(repo.captureEpisodicMemory("My UPI PIN is 112233"))
        assertNull(repo.captureEpisodicMemory("Card number 4532 1111 2222 3333"))

        // 3. 1-tap Atomic Delete removes backing DB row AND immediately clears active Whisper Card
        val config = UserPersonalizationConfig(
            companionMode = AutonomousCompanionMode.ALIVE,
            quietHoursEnabled = false
        )
        val evalCtx = ProactiveEvaluationContext(
            nowMs = t0Ms,
            minutesSinceLastUserTalk = 120L,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE
        )
        val gate = ProactivePresenceEngine.evaluate8Gates(config, evalCtx, repo)
        assertTrue(gate.passedAll8Gates)
        val card = ProactivePresenceEngine.commitProactiveOpener(
            context = context,
            config = config,
            gateResult = gate,
            evalCtx = evalCtx,
            memoryRepo = repo,
            llmRawOutput = "[PROACTIVE_SPEAK] Gym shoe order check karne ka time ho gaya kya?"
        )
        assertNotNull(card)
        assertNotNull(ProactivePresenceEngine.activeWhisperCard.value)

        val entryToDelete = repo.refresh().first { it.id == explicitSave!!.id }
        repo.deleteMemoryAtomically(entryToDelete)

        assertNull(
            "Atomic delete MUST immediately purge active proactive Whisper Card",
            ProactivePresenceEngine.activeWhisperCard.value
        )
        assertTrue(
            "Deleted memory must no longer exist in unified memory list",
            repo.refresh().none { it.id == explicitSave!!.id }
        )
    }

    @Test
    fun liveVoiceFsm_instantSilentHoldUnder100ms_ambientGuard_andStage2TagStripping() {
        ConversationalHyperAwarenessEngine.resetToActiveDialogue("test")

        // Instant <100ms Silent Hold cues across Hinglish, English, Bengali
        for (cue in listOf("Chup ho ja", "Ruk ja", "Stop talking", "Thamo")) {
            ConversationalHyperAwarenessEngine.resetToActiveDialogue("loop")
            val t0 = System.nanoTime()
            val decision = ConversationalHyperAwarenessEngine.onIncomingSpeech(cue)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

            assertEquals("Cue '$cue' must enter SILENT_HOLD", LiveVoiceAwarenessState.SILENT_HOLD, decision.stateAfter)
            assertFalse("Cue '$cue' must NOT forward to LLM", decision.shouldForwardToLlm)
            assertTrue("Cue '$cue' must flush TTS immediately", decision.shouldFlushTtsAndCancelJobImmediately)
            assertTrue("Cue '$cue' must emit subtle EFFECT_TICK haptic", decision.shouldEmitSubtleTickHaptic)
            assertTrue("Cue '$cue' must complete in <100ms (was ${elapsedMs}ms)", elapsedMs < 100.0)
        }

        // Non-wake chatter during SILENT_HOLD ignored with 0 API forward
        val ignored = ConversationalHyperAwarenessEngine.onIncomingSpeech("Aaj mausam kaisa hai")
        assertFalse(ignored.shouldForwardToLlm)
        assertEquals(LiveVoiceAwarenessState.SILENT_HOLD, ignored.stateAfter)

        // Explicit wake cue resumes ACTIVE_DIALOGUE
        val resumed = ConversationalHyperAwarenessEngine.onIncomingSpeech("Jarvis ab batao")
        assertTrue(resumed.shouldForwardToLlm)
        assertEquals(LiveVoiceAwarenessState.ACTIVE_DIALOGUE, resumed.stateAfter)

        // Nearby human conversation -> AMBIENT_HUMAN_CONVERSATION_GUARD
        val ambient = ConversationalHyperAwarenessEngine.onIncomingSpeech(
            transcript = "Mummy khana kab banega",
            savedContactFirstNames = setOf("Mummy")
        )
        assertFalse(ambient.shouldForwardToLlm)
        assertEquals(LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD, ambient.stateAfter)

        // Stage 2 Silent-Arbitration Tag Stripping -> zero raw tags leak to TTS/UI
        val speakParsed = DirectedSpeechGate.parseAndStripLlmResponse("[SPEAK] Bilkul Sir, abhi kar deta hoon.")
        assertEquals(LlmSilentControlTag.SPEAK, speakParsed.tag)
        assertEquals("Bilkul Sir, abhi kar deta hoon.", speakParsed.cleanedText)
        assertFalse(speakParsed.cleanedText.contains("[SPEAK]"))

        val silentParsed = DirectedSpeechGate.parseAndStripLlmResponse("[SILENT_HUMAN_TALK]")
        assertEquals(LlmSilentControlTag.SILENT_HUMAN_TALK, silentParsed.tag)
        assertFalse(silentParsed.shouldSpeak)
        assertTrue(silentParsed.cleanedText.isEmpty())

        val skipParsed = DirectedSpeechGate.parseAndStripLlmResponse("[SKIP_PROACTIVE]")
        assertEquals(LlmSilentControlTag.SKIP_PROACTIVE, skipParsed.tag)
        assertFalse(skipParsed.shouldSpeak)
    }

    @Test
    fun acousticAndHardwareShield_echoTail_levenshtein_noiseFloorVad_thinkingPause_andRecognizerBackoff() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 15, minute = 0)
        val zone = ZoneId.systemDefault()
        VoiceHardwareResilienceManager.clockOverrideForTesting = clockT0

        // 1. BT A2DP->SCO route settle constant upgraded to 450ms in V2.5
        assertEquals(450L, VoiceHardwareResilienceManager.BT_A2DP_TO_SCO_SETTLE_MS)

        // 2. Dual-layer Anti-Self-Echo Lockout (during TTS, 350ms tail, Levenshtein match)
        VoiceHardwareResilienceManager.onTtsStarted("Sir, your 5 PM meeting with Rahul is confirmed")
        val duringTtsSpeaker = VoiceHardwareResilienceManager.evaluateEchoShield(
            candidateTranscript = "meeting with Rahul is confirmed",
            inputRms = 0.25f,
            isHeadsetRouted = false,
            currentMs = t0Ms
        )
        assertTrue("Echo during TTS on speaker must be blocked", duringTtsSpeaker.isSelfEchoBlocked)

        // Stop cue above echo floor OR headset barge-in MUST still work
        val explicitBarge = VoiceHardwareResilienceManager.evaluateEchoShield(
            candidateTranscript = "Chup ho ja",
            inputRms = 0.72f,
            isHeadsetRouted = false,
            currentMs = t0Ms
        )
        assertFalse("Explicit high-RMS stop cue must break through TTS", explicitBarge.isSelfEchoBlocked)

        VoiceHardwareResilienceManager.onTtsFinished()
        VoiceHardwareResilienceManager.clockOverrideForTesting = Clock.fixed(Instant.ofEpochMilli(t0Ms + 200L), zone)
        val tailBlocked = VoiceHardwareResilienceManager.evaluateEchoShield(
            candidateTranscript = "random pickup",
            inputRms = 0.45f,
            isHeadsetRouted = false,
            currentMs = t0Ms + 200L
        )
        assertTrue("Input within 350ms post-TTS tail on speaker must be blocked", tailBlocked.isSelfEchoBlocked)

        VoiceHardwareResilienceManager.clockOverrideForTesting = Clock.fixed(Instant.ofEpochMilli(t0Ms + 1_200L), zone)
        val levBlocked = VoiceHardwareResilienceManager.evaluateEchoShield(
            candidateTranscript = "your 5 PM meeting with Rahul is confirmed",
            inputRms = 0.55f,
            isHeadsetRouted = false,
            currentMs = t0Ms + 1_200L
        )
        assertTrue("Levenshtein echo match shortly after TTS must be blocked", levBlocked.isSelfEchoBlocked)

        // 3. Adaptive Noise Floor & <350ms click drop
        repeat(8) { VoiceHardwareResilienceManager.recordQuietFrameRms(0.14f) }
        assertFalse(VoiceHardwareResilienceManager.evaluateLocalVad(speechRms = 0.50f, speechDurationMs = 200L).shouldProcessSpeech)
        assertFalse(VoiceHardwareResilienceManager.evaluateLocalVad(speechRms = 0.16f, speechDurationMs = 900L).shouldProcessSpeech)
        assertTrue(VoiceHardwareResilienceManager.evaluateLocalVad(speechRms = 0.48f, speechDurationMs = 900L).shouldProcessSpeech)

        // 4. Smart Thinking-Pause Endpointing (2600ms on fillers vs 1200ms standard)
        assertEquals(2_600L, VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Kal ka schedule bata aur"))
        assertEquals(2_600L, VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Matlab..."))
        assertEquals(2_600L, VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Ami bolchilam mane"))
        assertEquals(1_200L, VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Open YouTube"))

        // 5. SpeechRecognizer jittered exponential backoff + destroy/recreate
        val err1 = VoiceHardwareResilienceManager.onRecognizerError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, deterministicJitterMs = 50L)
        val err2 = VoiceHardwareResilienceManager.onRecognizerError(SpeechRecognizer.ERROR_AUDIO, deterministicJitterMs = 50L)
        assertTrue("ERROR_RECOGNIZER_BUSY must require destroy+recreate", err1.requiresDestroyAndRecreate)
        assertTrue("ERROR_AUDIO must require destroy+recreate", err2.requiresDestroyAndRecreate)
        assertTrue("Backoff delay must grow exponentially", err2.delayMs > err1.delayMs)

        VoiceHardwareResilienceManager.onRecognizerSuccess()
        assertEquals(0, VoiceHardwareResilienceManager.hardwareStatus.value.consecutiveRecognizerErrors)
    }

    @Test
    fun companionBrain8Gates_defaultAliveMode_publicSpeakerGuard_muteToday_receptivityAndSkipProactive() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 16, minute = 0)
        ProactivePresenceEngine.clockOverrideForTesting = clockT0
        val repo = UnifiedMemoryRepository(context, clockT0)
        repo.captureEpisodicMemory("Finishing portfolio redesign before weekend")

        // Confirmed Decision 1, Refinement 3 & V2.5 Unlimited ALIVE defaults
        val defaults = UserPersonalizationConfig()
        assertEquals(AutonomousCompanionMode.ALIVE, defaults.companionMode)
        assertNull(defaults.companionMode.dailySpokenCap)
        assertTrue(defaults.companionMode.isUnlimitedSpoken)
        assertEquals(5, AutonomousCompanionMode.BALANCED.dailySpokenCap)
        assertTrue(defaults.publicSpeakerGuardEnabled)

        val config = defaults.copy(quietHoursEnabled = false)

        // Public Speaker Guard downgrades Silent/Vibrate (no headset) -> WHISPER_CARD_ONLY
        val silentCtx = ProactiveEvaluationContext(
            nowMs = t0Ms,
            minutesSinceLastUserTalk = 120L,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE,
            isDeviceSilentOrVibrate = true,
            isPrivateHeadsetConnected = false
        )
        val silentGate = ProactivePresenceEngine.evaluate8Gates(config, silentCtx, repo)
        assertTrue(silentGate.passedAll8Gates)
        assertEquals(CompanionDeliveryMode.WHISPER_CARD_ONLY, silentGate.deliveryMode)

        // Locked + HideReplyText + no headset -> DEFER (Gate 6)
        val lockedCtx = silentCtx.copy(
            isDeviceSilentOrVibrate = false,
            isDeviceLocked = true,
            isPrivateHeadsetConnected = false
        )
        val lockedGate = ProactivePresenceEngine.evaluate8Gates(config.copy(hideReplyTextOnLockscreen = true), lockedCtx, repo)
        assertFalse(lockedGate.passedAll8Gates)
        assertEquals(CompanionDeliveryMode.DEFER, lockedGate.deliveryMode)
        assertEquals(6, lockedGate.failedGateNumber)

        // [SKIP_PROACTIVE] self-censorship commits zero Whisper Card
        val clearCtx = silentCtx.copy(isDeviceSilentOrVibrate = false)
        val clearGate = ProactivePresenceEngine.evaluate8Gates(config, clearCtx, repo)
        assertTrue(clearGate.passedAll8Gates)
        val skippedCard = ProactivePresenceEngine.commitProactiveOpener(
            context = context,
            config = config,
            gateResult = clearGate,
            evalCtx = clearCtx,
            memoryRepo = repo,
            llmRawOutput = "[SKIP_PROACTIVE]"
        )
        assertNull("[SKIP_PROACTIVE] must suppress card and speech", skippedCard)

        // Receptivity learning (+15 engage, -15 ignore, -30 + 3h+ chup/dismiss)
        val cfgRepo = UserConfigRepository.getInstance(context)
        cfgRepo.updatePhase4CompanionSettings(socialReceptivityScore = 60, companionBackoffUntilMs = 0L)
        ProactivePresenceEngine.onUserEngaged(context, checkInId = null)
        assertEquals(75, cfgRepo.currentConfig.socialReceptivityScore)

        ProactivePresenceEngine.onUserIgnored(context, checkInId = null)
        assertEquals(60, cfgRepo.currentConfig.socialReceptivityScore)
        assertTrue(cfgRepo.currentConfig.companionBackoffUntilMs > t0Ms)

        ProactivePresenceEngine.onUserDismissedOrToldChup(context, toldChup = true, checkInId = null)
        assertEquals(30, cfgRepo.currentConfig.socialReceptivityScore)
        assertTrue(cfgRepo.currentConfig.companionBackoffUntilMs >= t0Ms + ProactivePresenceEngine.CHUP_OR_DISMISS_BACKOFF_MS)

        // Refinement 3: 1-tap Mute Today silences until next morning after Quiet Hours end hour
        val muteUntilMs = ProactivePresenceEngine.onUserMuteToday(context)
        assertTrue("Mute Today must extend past current day into next morning", muteUntilMs > t0Ms + 6L * 3600_000L)
        val mutedGate = ProactivePresenceEngine.evaluate8Gates(cfgRepo.currentConfig.copy(quietHoursEnabled = false), clearCtx, repo)
        assertFalse(mutedGate.passedAll8Gates)
        assertEquals(1, mutedGate.failedGateNumber)
    }

    @Test
    fun globalArbitrator6Tiers_callPreemptsCompanion_silentAutoReplyParallel_andBriefing20MinDedup() {
        val (clockT0, t0Ms) = fixedClockAt(hour24 = 18, minute = 0)
        val zone = ZoneId.systemDefault()
        JarvisGlobalArbitrator.clockOverrideForTesting = clockT0
        ProactiveBriefingManager.clockOverrideForTesting = clockT0

        // Companion P6 acquires lease, then P1 Call preempts it immediately
        val p6Granted = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
            ownerTag = "companion_worker"
        )
        assertTrue(p6Granted.granted)

        val p1Preempt = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL,
            ownerTag = "gsm_call"
        )
        assertTrue(p1Preempt.granted)
        assertEquals("companion_worker", p1Preempt.preemptedOwner)

        // While P1 is held, P6 MUST be blocked
        val p6Blocked = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
            ownerTag = "companion_retry"
        )
        assertFalse(p6Blocked.granted)
        assertEquals(ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL, p6Blocked.blockedByTier)
        JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL, "gsm_call")

        // Silent background RemoteInput Auto-Reply is NEVER blocked by MacroExecutionLock
        val macroToken = MacroExecutionLock.acquire("test_macro_owner")
        assertTrue(MacroExecutionLock.isActiveNow())
        val silentReplyAllowed = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING,
            ownerTag = "remote_input_reply",
            isSilentBackgroundAutoReply = true
        )
        assertTrue("Silent RemoteInput auto-reply must run in parallel with Macro lock", silentReplyAllowed.granted)
        val companionBlockedByMacro = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
            ownerTag = "companion_while_macro"
        )
        assertFalse("Companion P6 must yield to active P4 Macro lock", companionBlockedByMacro.granted)
        assertEquals(ArbitratorPriorityTier.P4_MACRO_AGENT, companionBlockedByMacro.blockedByTier)
        MacroExecutionLock.release(macroToken)
        MacroExecutionLock.resetForTesting()

        // Seed auto-replied activity + pending follow-up and trigger Gaming -> Available Proactive Briefing
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.upsertAutoReplyHistory(
            IncomingChatNotification(
                key = "wa_rahul_1",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Rahul",
                messageText = "Kahan ho bhai?",
                timestampMs = t0Ms - 10 * 60_000L,
                hasDirectRemoteReply = true,
                autoReplied = true,
                generatedReply = "Currently gaming, will ping shortly.",
                status = "auto_sent",
                decisionStatus = AutoReplyDecisionStatus.SENT.wireValue
            )
        )
        db.recordAutoReplyOutcome(
            id = "brief_rahul_1",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Rahul",
            threadKey = "wa:rahul",
            incomingSnippet = "Kahan ho bhai?",
            sentReplyText = "Currently gaming, will ping shortly.",
            actionType = com.jarvis.assistant.autoreply.AutoReplyActivityActionType.AUTO_SENT,
            timestampMs = t0Ms - 10 * 60_000L
        )
        db.upsertPendingFollowUp(
            senderName = "Mom",
            appPackage = "com.whatsapp",
            appLabel = "WhatsApp",
            commitment = ExtractedCommitment(
                summary = "Call Mom back at 8 PM",
                dueHint = "8:00 PM",
                timingType = CommitmentTimingType.TIMED,
                triggerAtMillis = t0Ms + 2L * 3600_000L,
                intentFingerprint = "mom|call_back"
            ),
            createdAtMs = t0Ms - 5 * 60_000L,
            id = "fu_brief_1"
        )

        val digest = ProactiveBriefingManager.onAvailabilityTransition(
            context = context,
            previousStatus = AvailabilityStatus.GAMING,
            newStatus = AvailabilityStatus.AVAILABLE,
            nowMs = t0Ms
        )
        assertNotNull("Gaming -> Available transition must build Proactive Briefing digest", digest)
        assertTrue("Digest should contain crisp bullets", digest!!.bullets.size in 1..4)
        assertTrue("Spoken script must not be blank", digest.spokenScript.isNotBlank())

        // 20-min de-dup window MUST suppress P6 Companion at T+10m
        JarvisGlobalArbitrator.clockOverrideForTesting = Clock.fixed(Instant.ofEpochMilli(t0Ms + 10L * 60_000L), zone)
        val (clearAt10m, reasonAt10m) = JarvisGlobalArbitrator.isClearForCompanion(t0Ms + 10L * 60_000L)
        assertFalse("Companion must be suppressed during 20m post-briefing de-dup", clearAt10m)
        assertEquals("recent_proactive_briefing_dedup", reasonAt10m)

        // At T+21m, Companion is clear again
        val (clearAt21m, _) = JarvisGlobalArbitrator.isClearForCompanion(t0Ms + 21L * 60_000L)
        assertTrue("Companion should be clear after 20m briefing de-dup expires", clearAt21m)
    }

    @Test
    fun dryRunSimulator_all6ScenariosPassWithZeroSideEffects() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val episodicBefore = db.getAllEpisodicMemories(includeExpired = true).size
        val checkInsBefore = db.getRecentProactiveCheckIns(20).size

        // Simulate an active live voice session holding P2 on the production arbitrator singleton
        val liveLease = JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT,
            ownerTag = "live_voice_session",
            detail = "Live Voice Call"
        )
        assertTrue(liveLease.granted)

        val results = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals(6, results.size)
        for (res in results) {
            assertTrue("Scenario ${res.scenario.shortTitle} failed: ${res.summary} | ${res.traceSteps}", res.passed)
        }

        val scenario4 = results.first { it.scenario == Phase4SimulationScenario.GSM_CALL_PREEMPTION }
        val traceJoined = scenario4.traceSteps.joinToString("\n")
        assertTrue(traceJoined.contains("Companion P6 lease -> granted=true"))
        assertTrue(traceJoined.contains("granted=true, preempted=companion_checkin, voiceFSM=Call Guard"))
        assertTrue(traceJoined.contains("During call -> spokenBriefingGranted=false, silentRemoteInputAllowed=true"))
        assertTrue(traceJoined.contains("Call ended -> recovered voiceFSM=Active"))

        // Production live_voice_session lease MUST remain completely undisturbed
        assertEquals(ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT, JarvisGlobalArbitrator.state.value.activeTier)
        assertEquals("live_voice_session", JarvisGlobalArbitrator.state.value.activeOwner)
        JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT, "live_voice_session")

        // Zero side-effects guarantee on persistent storage
        assertEquals(episodicBefore, db.getAllEpisodicMemories(includeExpired = true).size)
        assertEquals(checkInsBefore, db.getRecentProactiveCheckIns(20).size)
    }
}
