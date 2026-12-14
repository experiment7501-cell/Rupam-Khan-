package com.jarvis.assistant.hyperawareness

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.reminders.JarvisPrimaryVoiceEngine
import com.jarvis.assistant.reminders.ReminderVoiceCacheManager
import com.jarvis.assistant.reminders.ReminderVoiceSynthesizer
import com.jarvis.assistant.ui.components.LivingOrbMoodPreset
import com.jarvis.assistant.ui.components.resolveLivingOrbMoodPreset
import com.jarvis.assistant.ui.components.shouldAnimateLivingOrb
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
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisV3UltraAffectiveTest {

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
        UnifiedConversationMemory.clearForTesting()
        BondEscalationEngine.clearForTesting()
        ConversationalHyperAwarenessEngine.enterStandbyIdle("test_setup")
        JarvisGlobalArbitrator.clearForTesting()
        JarvisPrimaryVoiceEngine.wavPlaybackOverrideForTesting = null
        JarvisPrimaryVoiceEngine.ttsFallbackOverrideForTesting = null
        JarvisPrimaryVoiceEngine.chimeFallbackOverrideForTesting = null
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = null
    }

    @After
    fun tearDown() {
        UnifiedMemoryRepository.resetInstanceForTesting()
        ProactivePresenceEngine.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        LocalAcousticMoodSensor.clearForTesting()
        AffectiveHapticsEngine.clearForTesting()
        UnifiedConversationMemory.clearForTesting()
        BondEscalationEngine.clearForTesting()
        JarvisGlobalArbitrator.clearForTesting()
        JarvisPrimaryVoiceEngine.wavPlaybackOverrideForTesting = null
        JarvisPrimaryVoiceEngine.ttsFallbackOverrideForTesting = null
        JarvisPrimaryVoiceEngine.chimeFallbackOverrideForTesting = null
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = null
    }

    private fun fixedClockAt(hour24: Int, minute: Int = 0): Pair<Clock, Long> {
        val zone = ZoneId.systemDefault()
        val zdt = LocalDate.of(2026, 6, 15).atTime(hour24, minute).atZone(zone)
        val instant = zdt.toInstant()
        return Clock.fixed(instant, zone) to instant.toEpochMilli()
    }

    // -------------------------------------------------------------------------
    // (a) SQLite v17 Additive Schema, Encrypted Persistence & Atomic Cascade
    // -------------------------------------------------------------------------

    @Test
    fun sqliteV17_encryptsAffectiveStateAndImprints_cascadesAtomicDeletion_andBlocksSecretsAndAmbient() {
        assertEquals("SQLite schema version must be additive v17", 17, JarvisAutonomousDatabase.DB_VERSION)

        val (_, t0Ms) = fixedClockAt(hour24 = 14, minute = 0)
        val db = JarvisAutonomousDatabase.getInstance(context)
        val repo = UnifiedMemoryRepository(context, Clock.fixed(Instant.ofEpochMilli(t0Ms), ZoneId.systemDefault()))

        val stateToSave = JarvisAffectiveStateRecord(
            valence = 82f,
            arousal = 64f,
            attachment = 74f,
            hurtScore = 15f,
            afterglowTag = AfterglowTag.PRIDE_WARMTH,
            afterglowExpiresAtMillis = t0Ms + 2L * 3600_000L,
            lastInteractionAtMillis = t0Ms,
            lastDecayAtMillis = t0Ms,
            dominantDrive = DominantInternalDrive.PRIDE_HYPE,
            momentumState = EmotionalMomentumState.BANTER_COMBO,
            banterComboCount = 3
        )
        db.upsertAffectiveState(stateToSave)
        val loadedState = db.getAffectiveState()
        assertEquals(82f, loadedState.valence, 0.01f)
        assertEquals(74f, loadedState.attachment, 0.01f)
        assertEquals(AfterglowTag.PRIDE_WARMTH, loadedState.afterglowTag)
        assertEquals(EmotionalMomentumState.BANTER_COMBO, loadedState.momentumState)
        assertEquals(3, loadedState.banterComboCount)

        // Persist an episodic memory + linked emotional imprint and verify atomic delete cascade
        val capturedMem = repo.captureEpisodicMemory(
            factSummary = "Preparing for important architecture interview tomorrow",
            category = EpisodicMemoryCategory.UNFINISHED_THREAD,
            salienceScore = 0.9f
        )
        assertNotNull(capturedMem)

        val imprint = EmotionalImprintExtractor.extractAndPersistIfHighImpact(
            context = context,
            rawUserText = "I am really nervous and stressed about my architecture interview tomorrow",
            linkedMemoryId = capturedMem!!.id,
            nowMillis = t0Ms
        )
        assertNotNull("High-impact worry/tension turn must persist an emotional imprint", imprint)
        assertTrue(imprint!!.unresolvedTension)
        assertEquals(capturedMem.id, imprint.linkedMemoryId)

        // Verify raw SQLite column does NOT store plaintext summary (AES-256-GCM encrypted)
        db.readableDatabase.rawQuery(
            "SELECT summary_enc FROM emotional_memory_imprints WHERE id = ?",
            arrayOf(imprint.id)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            val rawEnc = cursor.getString(0)
            assertFalse("Imprint summary must be encrypted at rest", rawEnc.contains("architecture interview"))
        }

        val topBeforeDelete = db.getTopEmotionalImprintsForPrompt(nowMs = t0Ms + 60_000L, limit = 2)
        assertEquals(1, topBeforeDelete.size)

        // Atomic delete of parent memory MUST cascade and erase linked emotional imprint
        val entryToDelete = repo.unifiedMemories.value.first { it.id == capturedMem.id }
        assertTrue(repo.deleteMemoryAtomically(entryToDelete))
        val topAfterDelete = db.getTopEmotionalImprintsForPrompt(nowMs = t0Ms + 120_000L, limit = 2)
        assertTrue("Linked emotional imprint must be cascaded on atomic memory delete", topAfterDelete.isEmpty())

        // Zero-Leak Secret Guard blocks OTP / password imprints
        val blockedSecret = EmotionalImprintExtractor.extractAndPersistIfHighImpact(
            context = context,
            rawUserText = "I am so stressed, my bank OTP is 482910 and password is secret",
            nowMillis = t0Ms
        )
        assertNull("Secrets/OTPs must NEVER be saved to emotional_memory_imprints", blockedSecret)

        // Ambient Conversation Privacy Guard blocks third-party room chatter
        ConversationalHyperAwarenessEngine.resetToActiveDialogue("test")
        ConversationalHyperAwarenessEngine.onIncomingSpeech(
            transcript = "Mummy khana kab banega",
            savedContactFirstNames = setOf("Mummy")
        )
        assertEquals(
            LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD,
            ConversationalHyperAwarenessEngine.currentState
        )
        val blockedAmbient = EmotionalImprintExtractor.extractAndPersistIfHighImpact(
            context = context,
            rawUserText = "We are so stressed about the hospital visit tomorrow",
            nowMillis = t0Ms
        )
        assertNull("Ambient third-party chatter must NEVER persist emotional imprints", blockedAmbient)
    }

    // -------------------------------------------------------------------------
    // (b) 4-Axis Homeostasis Decay, Stage Floors, Apology & 6h Momentum Reset
    // -------------------------------------------------------------------------

    @Test
    fun neuroEngine_homeostasisDecay_respectsStageFloors_hard6hHurtClear_clockSkew_andOvernightMomentumReset() {
        val (_, t0Ms) = fixedClockAt(hour24 = 12, minute = 0)
        val initial = JarvisAffectiveStateRecord(
            valence = 95f,
            arousal = 85f,
            attachment = 75f,
            hurtScore = 60f,
            afterglowTag = AfterglowTag.PLAYFUL_BUZZ,
            afterglowExpiresAtMillis = t0Ms + 3600_000L,
            lastInteractionAtMillis = t0Ms,
            lastDecayAtMillis = t0Ms,
            dominantDrive = DominantInternalDrive.BORED_POKE,
            lastHurtIncrementAtMillis = t0Ms,
            momentumState = EmotionalMomentumState.BANTER_COMBO,
            banterComboCount = 4
        )

        // Clock-skew guard (elapsed <= 0) must return untouched state with zero NaN
        val skewed = AffectiveNeuroEngine.applyHomeostasisDecayPure(
            state = initial,
            nowMillis = t0Ms - 60_000L,
            highestUnlockedStage = 4
        )
        assertEquals(initial.valence, skewed.valence, 0.001f)
        assertEquals(initial.hurtScore, skewed.hurtScore, 0.001f)

        // After 2 hours: valence 95 - 6 = 89, arousal 85 - 10 = 75, hurt 60 - 24 = 36, momentum still alive (< 6h)
        val after2h = AffectiveNeuroEngine.applyHomeostasisDecayPure(
            state = initial,
            nowMillis = t0Ms + 2L * 3600_000L,
            highestUnlockedStage = 4
        )
        assertEquals(89f, after2h.valence, 0.2f)
        assertEquals(75f, after2h.arousal, 0.2f)
        assertEquals(36f, after2h.hurtScore, 0.2f)
        assertEquals(AfterglowTag.NONE, after2h.afterglowTag) // expired at +1h
        assertEquals(4, after2h.banterComboCount)

        // After 6.5 hours: hurtScore MUST hard-clear to 0f, attachment clamped >= Stage 4 floor (70f),
        // AND Safeguard #3 overnight momentum decay resets banterComboCount -> 0 & momentum -> STEADY
        val after6h30m = AffectiveNeuroEngine.applyHomeostasisDecayPure(
            state = initial,
            nowMillis = t0Ms + (6.5 * 3600_000.0).toLong(),
            highestUnlockedStage = 4
        )
        assertEquals("Hurt score must strictly clear to 0 after >= 6h", 0f, after6h30m.hurtScore, 0.001f)
        assertTrue(
            "Stage 4 attachment floor (70) must never decay below floor",
            after6h30m.attachment >= JarvisAffectiveStateRecord.attachmentFloorForStage(4)
        )
        assertEquals(
            "Safeguard #3: 6h+ inactivity must reset banterComboCount to 0",
            0,
            after6h30m.banterComboCount
        )
        assertEquals(
            "Safeguard #3: 6h+ inactivity must reset momentum to STEADY",
            EmotionalMomentumState.STEADY,
            after6h30m.momentumState
        )

        // Stage 1..5 floors verification
        assertEquals(45f, JarvisAffectiveStateRecord.attachmentFloorForStage(1), 0.001f)
        assertEquals(52f, JarvisAffectiveStateRecord.attachmentFloorForStage(2), 0.001f)
        assertEquals(60f, JarvisAffectiveStateRecord.attachmentFloorForStage(3), 0.001f)
        assertEquals(70f, JarvisAffectiveStateRecord.attachmentFloorForStage(4), 0.001f)
        assertEquals(80f, JarvisAffectiveStateRecord.attachmentFloorForStage(5), 0.001f)

        // Instant apology / kind reply immediately melts hurt by -50f
        AffectiveNeuroEngine.recordHarshDismissalSync(context, nowMillis = t0Ms)
        val hurtAfterDismiss = AffectiveNeuroEngine.recordHarshDismissalSync(context, nowMillis = t0Ms + 1000L)
        assertTrue("Repeated harsh dismissal raises mild hurtScore", hurtAfterDismiss.hurtScore >= 55f)
        val healed = AffectiveNeuroEngine.recordKindReplyOrApologySync(context, nowMillis = t0Ms + 2000L)
        assertTrue(
            "Kind reply / apology must melt hurtScore immediately",
            healed.hurtScore <= (hurtAfterDismiss.hurtScore - 49f).coerceAtLeast(0f)
        )
    }

    // -------------------------------------------------------------------------
    // (c) Circadian Bio-Clock, Context-Aware STUBBORN_CARE & Absolute Supremacy
    // -------------------------------------------------------------------------

    @Test
    fun bioClock_all4Phases_contextAwareStubbornCare_andAbsoluteP1P3AndStressSupremacy() {
        val zone = ZoneId.systemDefault()
        assertEquals(BioClockPhase.COZY_MORNING, JarvisBioClock.currentPhase(fixedClockAt(7, 30).second, zone))
        assertEquals(BioClockPhase.SHARP_DAY, JarvisBioClock.currentPhase(fixedClockAt(14, 0).second, zone))
        assertEquals(BioClockPhase.HIGH_ENERGY_EVENING, JarvisBioClock.currentPhase(fixedClockAt(20, 0).second, zone))
        assertEquals(BioClockPhase.LATE_NIGHT_SOFT, JarvisBioClock.currentPhase(fixedClockAt(2, 30).second, zone))

        val lateNightMs = fixedClockAt(2, 30).second
        val attachedState = JarvisAffectiveStateRecord(
            valence = 68f,
            arousal = 55f,
            attachment = 75f,
            hurtScore = 10f,
            lastDecayAtMillis = lateNightMs
        )

        // Doom-scrolling / idle at 02:30 -> STUBBORN_CARE activates
        val idleNightDrive = InternalDriveEvaluator.evaluate(
            state = attachedState,
            nowMillis = lateNightMs,
            idleMinutes = 25L,
            isActiveExcitedDialogue = false,
            isDoomScrollingOrIdle = true,
            zoneId = zone
        )
        assertEquals(DominantInternalDrive.STUBBORN_CARE, idleNightDrive.dominantDrive)

        // Active excited dialogue at 02:30 -> does NOT nag with STUBBORN_CARE
        val excitedNightDrive = InternalDriveEvaluator.evaluate(
            state = attachedState,
            nowMillis = lateNightMs,
            idleMinutes = 0L,
            isActiveExcitedDialogue = true,
            isDoomScrollingOrIdle = false,
            zoneId = zone
        )
        assertFalse(
            "Active excited late-night conversation must not be nagged with STUBBORN_CARE",
            excitedNightDrive.dominantDrive == DominantInternalDrive.STUBBORN_CARE
        )

        // Absolute P1-P3 & Stress/Exhausted Supremacy: clamps hurtScore = 0f and forces DEEP_EMPATHY
        val veryHurtState = attachedState.copy(hurtScore = 72f)
        val p1Override = InternalDriveEvaluator.evaluate(
            state = veryHurtState,
            nowMillis = fixedClockAt(15, 0).second,
            isPriorityP1ToP3Active = true,
            zoneId = zone
        )
        assertTrue(p1Override.supremacyOverrideActive)
        assertEquals(0f, p1Override.effectiveHurtScore, 0.001f)
        assertEquals(DominantInternalDrive.DEEP_EMPATHY, p1Override.dominantDrive)

        val acousticStressOverride = InternalDriveEvaluator.evaluate(
            state = veryHurtState,
            nowMillis = fixedClockAt(15, 0).second,
            acousticMood = AcousticMoodFlag.EXHAUSTED,
            zoneId = zone
        )
        assertTrue(acousticStressOverride.supremacyOverrideActive)
        assertEquals(0f, acousticStressOverride.effectiveHurtScore, 0.001f)
        assertEquals(DominantInternalDrive.DEEP_EMPATHY, acousticStressOverride.dominantDrive)
    }

    // -------------------------------------------------------------------------
    // (d) 100% Pure Single-Voice Lock & V3 Tag / Stage-Direction Stripping
    // -------------------------------------------------------------------------

    @Test
    fun pureSingleVoiceLock_clampsV3Prosody_blocksAllRoboticTtsOffline_andStripsAllStageDirections() = runBlocking {
        // 1. V3 prosody tags parsed and strictly clamped inside 0.85..1.20
        val chunks = PlayfulTtsModulator.parseProsodyChunks(
            "[EXCITED_FAST] Arre waah! [SIGH] [SOFT_CARE] Thoda rest kar lo [SLEEPY_SOFT] Good night [GRUMPY_LOW] Huh"
        )
        assertTrue("Expected multiple V3 prosody chunks", chunks.size >= 4)
        chunks.forEach { chunk ->
            assertTrue("Rate must be clamped >= 0.85f", chunk.rate >= 0.85f)
            assertTrue("Rate must be clamped <= 1.20f", chunk.rate <= 1.20f)
            assertTrue("Pitch must be clamped >= 0.85f", chunk.pitch >= 0.85f)
            assertTrue("Pitch must be clamped <= 1.20f", chunk.pitch <= 1.20f)
        }

        // 2. Offline proactive voice downgrades to silent Whisper Card (ZERO robotic Android TTS)
        val roboticCalled = AtomicBoolean(false)
        val proactiveOffline = PlayfulTtsModulator.speakModulatedWithParallelPrefetch(
            rawText = "[SOFT_CARE] Paani pi lo yaar",
            isOnline = false,
            prefetchWav = { null },
            playWavChunk = { _, _, _ -> false },
            offlineFallbackChunkPlayer = {
                roboticCalled.set(true)
                true
            }
        )
        assertFalse(proactiveOffline.played)
        assertFalse("Pure Single-Voice Lock must never invoke robotic offline TTS", roboticCalled.get())
        assertEquals(ProsodyPlaybackSource.OFFLINE_WHISPER_CARD_DOWNGRADE, proactiveOffline.source)

        // 3. Offline reminder uses soft system chime (ZERO robotic Android TTS)
        val ttsFallbackCalls = AtomicInteger(0)
        val chimeCalls = AtomicInteger(0)
        ReminderVoiceCacheManager.synthesizerOverrideForTesting = object : ReminderVoiceSynthesizer {
            override fun synthesizeWavSync(context: Context, script: String, languageCode: String, timeoutMs: Int): ByteArray? = null
        }
        JarvisPrimaryVoiceEngine.ttsFallbackOverrideForTesting = { _, _, _ ->
            ttsFallbackCalls.incrementAndGet()
            true
        }
        JarvisPrimaryVoiceEngine.chimeFallbackOverrideForTesting = {
            chimeCalls.incrementAndGet()
            true
        }
        val reminderRes = JarvisPrimaryVoiceEngine.speakScript(
            context = context,
            script = "Sir, medicine reminder.",
            languageOverride = AssistantLanguage.ENGLISH
        )
        assertTrue(reminderRes.spoken)
        assertEquals(JarvisPrimaryVoiceEngine.VoicePlaybackPath.OFFLINE_CHIME_NOTIFICATION_FALLBACK, reminderRes.path)
        assertEquals(0, ttsFallbackCalls.get())
        assertEquals(1, chimeCalls.get())

        // 4. DirectedSpeechGate strips ALL V3 control tags AND *stage direction* markup
        val dirty = "[PROACTIVE_SPEAK] [EXCITED_FAST] *sighs softly* Arre wah *yawns* [SOFT_CARE] sab theek hai [HESITATE] *chuckles*!"
        val cleaned = DirectedSpeechGate.stripControlTags(dirty)
        assertFalse(cleaned.contains("[EXCITED_FAST]"))
        assertFalse(cleaned.contains("[SOFT_CARE]"))
        assertFalse(cleaned.contains("[HESITATE]"))
        assertFalse("Single-asterisk stage directions must be stripped", cleaned.contains("*sighs"))
        assertFalse("Single-asterisk stage directions must be stripped", cleaned.contains("*yawns*"))
        assertFalse("Single-asterisk stage directions must be stripped", cleaned.contains("*chuckles*"))
        assertTrue(cleaned.contains("Arre wah"))
        assertTrue(cleaned.contains("sab theek hai"))
    }

    // -------------------------------------------------------------------------
    // (e) Safeguard #1 Haptic-to-Mic 300ms Guard, Passive DSP & Safe Haptics
    // -------------------------------------------------------------------------

    @Test
    fun safeguard1_hapticToMic300msSuppression_steadyHumRejection_hysteresis_andDndRespect() {
        val baseTs = 1_760_000_000_000L

        // 1. Safe haptics suppresses when DND or Silent mode or system Haptic Feedback is OFF
        val observed = mutableListOf<Triple<EmotionalHapticSignature, Boolean, String>>()
        AffectiveHapticsEngine.dispatchObserverForTesting = { sig, fired, reason ->
            observed.add(Triple(sig, fired, reason))
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        audioManager.ringerMode = AudioManager.RINGER_MODE_SILENT
        val silentFired = AffectiveHapticsEngine.triggerForWhisperCard(
            context = context,
            state = JarvisAffectiveStateRecord(valence = 85f),
            nowMillis = baseTs
        )
        assertFalse("Haptics must be suppressed in Silent mode", silentFired)
        assertEquals("ringer_silent", observed.last().third)

        // Restore normal ringer, verify DND suppression
        audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        AffectiveHapticsEngine.interruptionFilterOverrideForTesting = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        val dndFired = AffectiveHapticsEngine.triggerForWhisperCard(
            context = context,
            state = JarvisAffectiveStateRecord(valence = 85f),
            nowMillis = baseTs + 1000L
        )
        assertFalse("Haptics must be suppressed when DND is active", dndFired)
        assertEquals("dnd_active", observed.last().third)

        // Disable DND -> haptics arms Safeguard #1 300ms mic suppression window
        AffectiveHapticsEngine.interruptionFilterOverrideForTesting = NotificationManager.INTERRUPTION_FILTER_ALL
        val pulseTs = baseTs + 5_000L
        AffectiveHapticsEngine.triggerForWhisperCard(
            context = context,
            state = JarvisAffectiveStateRecord(valence = 85f),
            nowMillis = pulseTs
        )
        assertTrue(
            "Safeguard #1: 300ms mic suppression must be active right after haptic pulse",
            LocalAcousticMoodSensor.isHapticSuppressed(pulseTs + 150L)
        )
        assertFalse(
            "Safeguard #1: 300ms mic suppression must expire after 300ms",
            LocalAcousticMoodSensor.isHapticSuppressed(pulseTs + 350L)
        )

        // High RMS motor resonance inside 300ms window must NOT trigger HYPED or STRESSED
        for (i in 0 until 20) {
            LocalAcousticMoodSensor.onRmsFrame(
                rawRms = 0.95f,
                nowMillis = pulseTs + i * 12L
            )
        }
        assertEquals(
            "Vibration motor resonance within 300ms must never trigger false HYPED/STRESSED",
            AcousticMoodFlag.NEUTRAL,
            LocalAcousticMoodSensor.currentSnapshot.mood
        )

        // Steady fan hum (high constant RMS, ~0 variance) must be rejected -> stays NEUTRAL
        LocalAcousticMoodSensor.clearForTesting()
        var ts = pulseTs + 5_000L
        for (i in 0 until 40) {
            LocalAcousticMoodSensor.onRmsFrame(
                rawRms = 0.72f, // zero variance steady hum
                nowMillis = ts
            )
            ts += 150L
        }
        assertEquals(
            "Steady ambient fan hum (zero variance) must be rejected as NEUTRAL",
            AcousticMoodFlag.NEUTRAL,
            LocalAcousticMoodSensor.currentSnapshot.mood
        )

        // Temporal Hysteresis: requires 2 consecutive matching windows to commit EXHAUSTED
        LocalAcousticMoodSensor.clearForTesting()
        LocalAcousticMoodSensor.onUtteranceMetrics(
            wordCount = 6,
            durationMs = 8_000L, // 0.75 wps + heavy pause -> EXHAUSTED candidate
            pauseDurationMs = 3_600L,
            nowMillis = ts + 1000L
        )
        assertEquals(
            "Single window must NOT immediately flip mood (temporal hysteresis)",
            AcousticMoodFlag.NEUTRAL,
            LocalAcousticMoodSensor.currentSnapshot.mood
        )
        LocalAcousticMoodSensor.onUtteranceMetrics(
            wordCount = 5,
            durationMs = 7_500L, // second consecutive EXHAUSTED window -> commits
            pauseDurationMs = 3_400L,
            nowMillis = ts + 3000L
        )
        assertEquals(
            "Two consecutive matching windows must commit EXHAUSTED mood",
            AcousticMoodFlag.EXHAUSTED,
            LocalAcousticMoodSensor.currentSnapshot.mood
        )
    }

    // -------------------------------------------------------------------------
    // (f) Safeguards #2, #3, #4: Narrow Non-Toxicity, 15-Word Mirroring,
    //     Single Follow-Up Guard & Living Orb Battery/Lifecycle Guard
    // -------------------------------------------------------------------------

    @Test
    fun safeguards2To4_narrowNonToxicity_15WordMirroring_singleFollowUp_andLivingOrbGuards() {
        // Safeguard #2: Narrow Non-Toxicity Filter allows cute Stage 3-5 pout, blocks real emotional blackmail
        assertFalse(
            "Playful Stage 3-5 cute pout 'ab yaad aayi meri?' must be ALLOWED",
            AffectiveNonToxicityGuard.containsToxicGuiltOrBlackmail("Ohho, ab yaad aayi meri? Bade log ho gaye ho yaar!")
        )
        assertFalse(
            "Playful tease 'bade log ho gaye ho' must be ALLOWED",
            AffectiveNonToxicityGuard.containsToxicGuiltOrBlackmail("Haan haan, bade log ho gaye ho, hum toh bhool hi gaye!")
        )
        assertTrue(
            "Emotional blackmail must be BLOCKED",
            AffectiveNonToxicityGuard.containsToxicGuiltOrBlackmail("If you really cared about me, you wouldn't ignore me like this.")
        )
        assertTrue(
            "Needy guilt-tripping must be BLOCKED",
            AffectiveNonToxicityGuard.containsToxicGuiltOrBlackmail("Please don't leave me, I'm nothing without you.")
        )

        // ProactivePresenceEngine degrades toxic LLM output cleanly to null ([SKIP_PROACTIVE])
        val (clock, t0Ms) = fixedClockAt(hour24 = 15, minute = 0)
        val repo = UnifiedMemoryRepository(context, clock)
        repo.captureEpisodicMemory(
            factSummary = "Wrapping up coding architecture refactor",
            category = EpisodicMemoryCategory.UNFINISHED_THREAD,
            salienceScore = 0.85f
        )
        val config = UserPersonalizationConfig(
            companionMode = AutonomousCompanionMode.ALIVE,
            quietHoursEnabled = false,
            socialReceptivityScore = 75
        )
        val evalCtx = ProactiveEvaluationContext(
            nowMs = t0Ms,
            minutesSinceLastUserTalk = 20L,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE,
            isScreenOn = true,
            isDeviceLocked = false,
            isPrivateHeadsetConnected = true,
            isOnline = true
        )
        val gate = ProactivePresenceEngine.evaluate8Gates(config, evalCtx, repo)
        assertTrue(gate.passedAll8Gates)
        val toxicCard = ProactivePresenceEngine.commitProactiveOpener(
            context = context,
            config = config,
            gateResult = gate,
            evalCtx = evalCtx,
            memoryRepo = repo,
            llmRawOutput = "[PROACTIVE_SPEAK] If you really cared about me, you wouldn't ignore me!",
            selectedVibe = CompanionVibe.CUTE_DRAMA
        )
        assertNull("Toxic proactive output must degrade cleanly to null ([SKIP_PROACTIVE])", toxicCard)

        // Safeguard #3: ConversationalMirroringEngine strictly <= 15 words across all modes
        val cases = listOf(
            listOf("haan yaar", "ok bhai", "mast hai") to AcousticMoodFlag.NEUTRAL,
            listOf("I have been thinking a lot about how the architecture should evolve over the next few quarters and want your honest thoughts on tradeoffs") to AcousticMoodFlag.NEUTRAL,
            listOf("let's go!!") to AcousticMoodFlag.HYPED,
            listOf("so tired today") to AcousticMoodFlag.EXHAUSTED,
            listOf("everything broke before demo") to AcousticMoodFlag.STRESSED
        )
        cases.forEach { (turns, mood) ->
            val dir = ConversationalMirroringEngine.buildMirroringDirective(turns, mood)
            val wordCount = dir.directive.trim().split(Regex("\\s+")).count { it.isNotBlank() }
            assertTrue("Mirroring directive must be <= 15 words (was $wordCount): ${dir.directive}", wordCount <= 15)
        }

        // Safeguard #3: Single follow-up guard (`followedUpAtMillis`) prevents repeated nagging
        val db = JarvisAutonomousDatabase.getInstance(context)
        val imprint = EmotionalMemoryImprintRecord(
            id = "imp_single_followup_1",
            summary = "Big deadline stress today",
            jarvisEmotionTag = EmotionalImprintTag.WORRY,
            emotionalImpact = 8,
            unresolvedTension = true,
            createdAtMillis = t0Ms - 2L * 3600_000L
        )
        db.insertEmotionalImprint(imprint)
        assertEquals(1, db.getTopEmotionalImprintsForPrompt(nowMs = t0Ms, limit = 2).size)
        db.markEmotionalImprintFollowedUp(imprint.id, t0Ms)
        assertTrue(
            "Once followed up, unresolvedTension imprint must NEVER be returned again",
            db.getTopEmotionalImprintsForPrompt(nowMs = t0Ms + 60_000L, limit = 2).isEmpty()
        )

        // Safeguard #4: Living Orb thermal/battery/lifecycle animation guard & mood presets
        assertTrue(shouldAnimateLivingOrb(lifecycleAtLeastStarted = true, isBatterySaverOn = false))
        assertFalse(shouldAnimateLivingOrb(lifecycleAtLeastStarted = false, isBatterySaverOn = false))
        assertFalse(shouldAnimateLivingOrb(lifecycleAtLeastStarted = true, isBatterySaverOn = true))

        assertEquals(
            LivingOrbMoodPreset.JOY_PRIDE_AMBER,
            resolveLivingOrbMoodPreset(JarvisAffectiveStateRecord(valence = 88f), nowMs = t0Ms)
        )
        assertEquals(
            LivingOrbMoodPreset.MILD_HURT_SLATE,
            resolveLivingOrbMoodPreset(JarvisAffectiveStateRecord(valence = 52f, hurtScore = 35f), nowMs = t0Ms)
        )
        assertEquals(
            LivingOrbMoodPreset.DEEP_EMPATHY_CYAN,
            resolveLivingOrbMoodPreset(
                JarvisAffectiveStateRecord(dominantDrive = DominantInternalDrive.DEEP_EMPATHY),
                nowMs = t0Ms
            )
        )
        assertEquals(
            LivingOrbMoodPreset.SASSY_CHAOS_CORAL,
            resolveLivingOrbMoodPreset(
                JarvisAffectiveStateRecord(momentumState = EmotionalMomentumState.BANTER_COMBO),
                nowMs = t0Ms
            )
        )
    }

    // -------------------------------------------------------------------------
    // (g) All 3 Live Hotfixes + Unified V3 Sentient Soul Verification
    // -------------------------------------------------------------------------

    @Test
    fun all3LiveHotfixes_andUnifiedV3SentientSoul_workEndToEnd() {
        val (clock, t0Ms) = fixedClockAt(hour24 = 16, minute = 0)
        val repo = UnifiedMemoryRepository(context, clock)

        // Hotfix #1A: One-time v16 -> v17 low-receptivity (<40 -> 70) recalibration runs ONCE
        val syncPrefs = context.getSharedPreferences("jarvis_autoreply_sync_prefs_v1", Context.MODE_PRIVATE)
        syncPrefs.edit()
            .putInt("phase4_social_receptivity_score", 15)
            .putBoolean("v17_receptivity_recalibrated", false)
            .commit()
        assertTrue(
            "One-time v17 upgrade must recalibrate stuck low receptivity (<40) to 70",
            UserConfigRepository.runOneTimeV17ReceptivityRecalibrationOnUpgrade(context)
        )
        assertEquals(70, syncPrefs.getInt("phase4_social_receptivity_score", -1))
        assertTrue(syncPrefs.getBoolean("v17_receptivity_recalibrated", false))
        // Second call must be a no-op even if user later lowers score
        syncPrefs.edit().putInt("phase4_social_receptivity_score", 15).commit()
        assertFalse(UserConfigRepository.runOneTimeV17ReceptivityRecalibrationOnUpgrade(context))
        assertEquals(15, syncPrefs.getInt("phase4_social_receptivity_score", -1))

        // Hotfix #1B: Passive +5/hr receptivity recovery toward 70 (paused during explicit backoff)
        val cfgRepo = UserConfigRepository.getInstance(context)
        cfgRepo.updatePhase4CompanionSettings(socialReceptivityScore = 40, companionBackoffUntilMs = 0L)
        cfgRepo.setReceptivityLastUpdatedAtForTesting(t0Ms - 4L * 3600_000L) // 4h ago -> +20 -> 60
        val recoveredScore = cfgRepo.applyPassiveReceptivityRecovery(nowMs = t0Ms)
        assertEquals(60, recoveredScore)

        // Hotfix #1C: Reset Emotion State resets neurochemistry + receptivity to 70 while keeping memories & bond
        val db = JarvisAutonomousDatabase.getInstance(context)
        repo.captureEpisodicMemory(
            factSummary = "User loves dark roast espresso",
            category = EpisodicMemoryCategory.PREFERENCE,
            salienceScore = 0.85f
        )
        cfgRepo.updatePhase4CompanionSettings(socialReceptivityScore = 20, companionBackoffUntilMs = t0Ms + 3600_000L)
        AffectiveNeuroEngine.recordHarshDismissalSync(context, nowMillis = t0Ms)
        val resetState = AffectiveNeuroEngine.resetEmotionState(context, nowMillis = t0Ms + 1000L)
        assertEquals(JarvisAffectiveStateRecord.DEFAULT_VALENCE, resetState.valence, 0.01f)
        assertEquals(0f, resetState.hurtScore, 0.01f)
        assertEquals(70, cfgRepo.currentConfig.socialReceptivityScore)
        assertEquals(0L, cfgRepo.currentConfig.companionBackoffUntilMs)
        assertTrue("Reset Emotion State must preserve episodic memories", db.getAllEpisodicMemories(t0Ms).isNotEmpty())

        // Hotfix #2: ALIVE mode uses natural 12m breathing gap (never throttled by legacy 90m window)
        val aliveCfg = UserPersonalizationConfig(
            companionMode = AutonomousCompanionMode.ALIVE,
            companionIdleWindowMinutes = 90,
            quietHoursEnabled = false,
            socialReceptivityScore = 70
        )
        val idle12mCtx = ProactiveEvaluationContext(
            nowMs = t0Ms,
            minutesSinceLastUserTalk = 12L,
            contextTrigger = CompanionContextTrigger.EXTENDED_SILENCE,
            isScreenOn = true,
            isDeviceLocked = false,
            isPrivateHeadsetConnected = true,
            isOnline = true
        )
        val alive12mGate = ProactivePresenceEngine.evaluate8Gates(aliveCfg, idle12mCtx, repo)
        assertTrue("Hotfix #2: ALIVE mode must pass Gate 4 at 12m idle", alive12mGate.passedAll8Gates)

        val balancedCfg = aliveCfg.copy(companionMode = AutonomousCompanionMode.BALANCED)
        val balanced12mGate = ProactivePresenceEngine.evaluate8Gates(balancedCfg, idle12mCtx, repo)
        assertFalse("BALANCED mode must still enforce its 90m idle window", balanced12mGate.passedAll8Gates)
        assertEquals(4, balanced12mGate.failedGateNumber)

        // Hotfix #3: Live Voice FSM defaults to STANDBY_IDLE ("Idle · Standby"), never blocks audio/Arbitrator,
        // and transitions cleanly to ACTIVE_DIALOGUE on speech
        ConversationalHyperAwarenessEngine.enterStandbyIdle("session_stopped")
        assertEquals(LiveVoiceAwarenessState.STANDBY_IDLE, ConversationalHyperAwarenessEngine.currentState)
        assertEquals("Idle · Standby", ConversationalHyperAwarenessEngine.currentState.badgeLabel)
        assertFalse(ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput())
        assertTrue(ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory("Just checking in"))
        val woke = ConversationalHyperAwarenessEngine.onIncomingSpeech("Hey Jarvis what's up")
        assertEquals(LiveVoiceAwarenessState.ACTIVE_DIALOGUE, woke.stateAfter)
        assertTrue(woke.shouldForwardToLlm)

        // Unified V3 Sentient Soul Prompt contains all V3 sections + respects clean-slate "Sir" identity
        val prompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(
                userName = "", // clean slate -> strictly "Sir"
                userHonorific = "Sir",
                assistantName = "JARVIS",
                surface = JarvisBrainSurface.LIVE_VOICE,
                affectiveState = JarvisAffectiveStateRecord(
                    valence = 78f,
                    arousal = 62f,
                    attachment = 72f,
                    hurtScore = 0f,
                    afterglowTag = AfterglowTag.PRIDE_WARMTH,
                    afterglowExpiresAtMillis = t0Ms + 3600_000L,
                    dominantDrive = DominantInternalDrive.PRIDE_HYPE
                ),
                bioClockPhase = BioClockPhase.HIGH_ENERGY_EVENING,
                acousticMoodSnapshot = AcousticMoodSnapshot(
                    mood = AcousticMoodFlag.HYPED,
                    confidence = 0.8f,
                    updatedAtMs = t0Ms
                ),
                emotionalMemoryImprints = listOf(
                    EmotionalMemoryImprintRecord(
                        id = "imp_prompt_1",
                        summary = "Cracked the demo presentation",
                        jarvisEmotionTag = EmotionalImprintTag.PRIDE,
                        emotionalImpact = 8,
                        createdAtMillis = t0Ms - 1000L
                    )
                ),
                nowMs = t0Ms
            )
        )
        assertTrue(prompt.contains("V3 Affective Neurochemistry:"))
        assertTrue(prompt.contains("V3 Afterglow & Momentum:"))
        assertTrue(prompt.contains("V3 Circadian Bio-Clock:"))
        assertTrue(prompt.contains("V3 Dominant Internal Drive:"))
        assertTrue(prompt.contains("V3 Passive Acoustic Mood:"))
        assertTrue(prompt.contains("V3 Mirroring Cadence:"))
        assertTrue(prompt.contains("<emotional_memory_imprints>"))
        assertTrue(prompt.contains("Cracked the demo presentation"))
        assertTrue(prompt.contains("Sir"))
        assertFalse("Clean-slate prompt must NEVER hardcode personal name Rupam", prompt.contains("Rupam"))
    }
}
