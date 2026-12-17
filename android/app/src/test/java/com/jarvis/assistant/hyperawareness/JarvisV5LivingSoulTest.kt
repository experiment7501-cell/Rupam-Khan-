package com.jarvis.assistant.hyperawareness

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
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
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * JARVIS V5 — Comprehensive Robolectric Verification Suite (@Config(sdk = [35])).
 *
 * Covers:
 * 1. Encrypted SQLite v19 (WAL + busy_timeout >= 5000 + 6 tables + AES-256-GCM at rest + atomic cascade delete + Zero-Leak + SocialReceptivityScore 0..100 & 70 recovery)
 * 2. ConditionalSlotRouter (<= 1450 token hard cap + conditional injection + Priority Hierarchy)
 * 3. Dual-Layer Creator Lock (Clean-Slate "Sir"/"mere creator", configured name, RLHF leak rewrite, strict false-positive guard)
 * 4. SelfProjectDetector (high-confidence anchors vs random YouTube tutorials) + IdentityRenameBridge (48h NAME_CHANGE reflection, zero app kill)
 * 5. 24-Expression Native Vocal Director (sparsity, 10-item anti-repeat ring, Bond scaling 0.2->0.85, morning 0.3..0.5, 1-4 AM yawn 1/2h cap, P1-P3/utility 0%, DEEP_EMPATHY lock, <=12w zero-tag sanitizer, live backchannel safety gate, Ephemeral 1-Cue Cap, Bio-Clock 15m auto-revert)
 * 6. All 8 Sentient Mind V5 Engines (Zero-Greeting 15-opening ring, Independent Mind + OpinionGate, Loyal Pushback, Parked Threads 2h TTL, Mood Contagion 2-3 turn smoothing, Deep Pattern 14-day cap + Charging+Idle WorkManager constraints, Ambient World Anchor offline fallback + city cache + physical-body guard, Anti-Fatigue Calibrator & Friendship Chapters)
 * 7. 5-Tap Hidden Developer Vault unlock & in-memory restart relock + 6/6 Dry-Run Simulator Zero-Regression
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisV5LivingSoulTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearAllV5State()
    }

    @After
    fun tearDown() {
        clearAllV5State()
    }

    private fun clearAllV5State() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.clearAllData()
        SelfIdentityManifestRepository.clearForTesting()
        IdentityRenameBridge.clearForTesting()
        NativeVocalMicroExpressionDirector.clearForTesting()
        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.REAL_CLOCK_AUTO)
        ZeroGreetingEngine.clearForTesting(context)
        MoodContagionEngine.clearForTesting()
        DeepPatternReflectionEngine.clearForTesting(context)
        DeepPatternReflectionWorker.clearForTesting()
        AmbientWorldAnchorEngine.clearForTesting(context)
        AffectiveNeuroEngine.clearForTesting()
        SocialContextShield.clearForTesting()
        runBlocking { UserConfigRepository.getInstance(context).resetToDefaults() }
    }

    // =========================================================================
    // 1. SQLite v19 + WAL + busy_timeout >= 5000 + AES-GCM + Atomic Delete Cascade
    // =========================================================================

    @Test
    fun sqliteV19_walBusyTimeout_encryptionAtRest_atomicDeleteCascade_andZeroLeak() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(20, JarvisAutonomousDatabase.DB_VERSION)

        val readable = db.readableDatabase
        val journalMode = readable.rawQuery("PRAGMA journal_mode", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.lowercase().orEmpty() else ""
        }
        assertTrue("Expected WAL or memory mode in Robolectric SQLite, got $journalMode", journalMode == "wal" || journalMode == "memory")

        val busyTimeout = readable.rawQuery("PRAGMA busy_timeout", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        assertTrue("SQLite busy_timeout should be configured >= 5000ms, got $busyTimeout", busyTimeout >= 5_000)

        // Verify all 6 V5 tables exist
        val expectedTables = listOf(
            "self_identity_manifest",
            "self_evolution_log",
            "companion_opinions_vault",
            "parked_conversation_threads",
            "personality_calibration_weights",
            "friendship_chapters"
        )
        expectedTables.forEach { table ->
            val exists = readable.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                arrayOf(table)
            ).use { it.moveToFirst() }
            assertTrue("Expected SQLite v19 table $table to exist", exists)
        }

        val now = 1_750_000_000_000L
        val uniqueToken = "V5_SECRET_ANCHOR_XYZ991"

        // Insert records across V5 tables referencing uniqueToken
        db.upsertSelfIdentityManifest(
            SelfIdentityManifestRecord(
                companionName = "JARVIS",
                creatorName = "Aarav",
                originStory = "Built on Android for $uniqueToken",
                updatedAtMillis = now
            )
        )
        db.insertSelfEvolutionMilestone(
            SelfEvolutionLogRecord(
                id = "evo_1",
                milestoneType = SelfEvolutionMilestoneType.UPGRADE,
                summary = "Milestone about $uniqueToken",
                createdAtMillis = now
            )
        )
        db.upsertCompanionOpinion(
            CompanionOpinionRecord(
                topicKey = "custom_v5_topic",
                stanceSummary = "Strong take on $uniqueToken",
                convictionScore = 8,
                lastDebatedAtMillis = now
            )
        )
        db.insertParkedConversationThread(
            ParkedConversationThreadRecord(
                id = "park_1",
                topicSummary = "Finish discussing $uniqueToken later",
                parkedAtMillis = now,
                expiresAtMillis = now + ParkedConversationThreadRecord.DEFAULT_TTL_MS
            )
        )
        db.upsertPersonalityCalibrationWeight(
            PersonalityCalibrationWeightRecord(
                styleKey = "playfulness_weight",
                engagementWeight = 0.62f,
                updatedAtMillis = now
            )
        )
        db.upsertFriendshipChapter(
            FriendshipChapterRecord(
                chapterNum = 1,
                periodLabel = "Dec 2026",
                evolutionSummary = "Big month covering $uniqueToken",
                createdAtMillis = now
            )
        )

        // Verify AES-256-GCM encryption at rest (raw column ciphertext must NOT contain plaintext)
        val rawOpinionCipher = readable.rawQuery(
            "SELECT stance_summary_enc FROM companion_opinions_vault WHERE topic_key = ?",
            arrayOf("custom_v5_topic")
        ).use { c -> if (c.moveToFirst()) c.getString(0) else "" }
        assertTrue("Expected non-empty encrypted opinion payload", rawOpinionCipher.isNotBlank())
        assertFalse("Plaintext must not appear raw in SQLite at rest", rawOpinionCipher.contains(uniqueToken))

        // Verify round-trip decrypted reads
        assertEquals("Strong take on $uniqueToken", db.getAllCompanionOpinions().first { it.topicKey == "custom_v5_topic" }.stanceSummary)
        assertEquals(1, db.getActiveParkedThreads(now).size)
        assertEquals(1, db.getAllFriendshipChapters().size)

        // Verify AtomicMemoryDelete cascade cleans matching V5 entries cleanly
        val deletedV5 = db.deleteV5EntriesForMemory("mem_v5_1", uniqueToken)
        assertTrue("Atomic V5 cascade delete should remove matching rows across V5 tables", deletedV5 >= 4)
        assertTrue(db.getRecentSelfEvolutionMilestones().none { it.summary.contains(uniqueToken) })
        assertTrue(db.getAllCompanionOpinions().none { it.stanceSummary.contains(uniqueToken) })
        assertTrue(db.getActiveParkedThreads(now).none { it.topicSummary.contains(uniqueToken) })
        assertTrue(db.getAllFriendshipChapters().none { it.evolutionSummary.contains(uniqueToken) })

        // Verify Zero-Leak blocks OTP/PIN/UPI in V5 engines
        val blockedOpinion = IndependentMindEngine.saveOpinionIfSafe(
            context = context,
            topicKey = "secret_leak",
            stanceSummary = "My OTP is 482910 and UPI pin is 9988",
            rawUserTranscript = "OTP 482910"
        )
        assertNull("Zero-Leak must block opinions containing OTP/PIN secrets", blockedOpinion)

        // Verify SocialReceptivityScore 0..100 & Reset Emotion recovery to 70 (zero regression)
        val cfgRepo = UserConfigRepository.getInstance(context)
        cfgRepo.updatePhase4CompanionSettings(socialReceptivityScore = 18)
        assertEquals(18, cfgRepo.currentConfig.socialReceptivityScore)
        cfgRepo.resetSocialReceptivityToDefault()
        assertEquals(70, cfgRepo.currentConfig.socialReceptivityScore)
    }

    // =========================================================================
    // 2. ConditionalSlotRouter (<= 1450 Tokens & Priority Hierarchy)
    // =========================================================================

    @Test
    fun conditionalSlotRouter_enforces1450TokenCap_andPriorityHierarchy() {
        val massiveText = "Very long historical dialogue context ".repeat(120)
        val heavyPayload = UnifiedSoulStatePayload(
            surface = JarvisBrainSurface.TEXT_CHAT,
            userName = "Rohan",
            recentUnifiedDialogueBlock = massiveText,
            groundedMemoryLines = List(8) { "Episodic memory item #$it with rich contextual details about daily projects and goals." },
            approvedSlangPhrases = listOf("scene set hai", "chill maar", "solid vibe", "bhai sun", "full power"),
            loreAndStoryArcLines = List(4) { "Shared lore & multi-day story arc #$it spanning a full project sprint." },
            identityManifest = SelfIdentityManifestRecord(companionName = "JARVIS", creatorName = "Rohan"),
            metaEvolutionLine = "Recently upgraded to V5 with 24-expression native vocal realism.",
            topOpinionLine = "Opinion [chai_vs_coffee]: Cutting adrak chai at midnight beats overpriced iced coffee.",
            opinionGateOpen = true,
            parkedThreadLine = "Parked thread: Check weekend Goa trip dates.",
            ambientWorldAnchorLine = "Shared moment anchor: Friday evening unwind vibe, Monsoon season.",
            patternOrChapterLine = "Monthly chapter: Steady wins across the last two weeks.",
            loyalPushbackHint = "Loyal pushback grounded in real win.",
            vocalDeliveryCue = "warm subtle amused chuckle before replying"
        )

        val v5Slots = UnifiedJarvisSoulProvider.composeV5ConditionalSlots(heavyPayload)
        assertTrue(
            "V5 ConditionalSlotRouter must enforce hard <= 1450 token budget (got ${v5Slots.estimatedTokens})",
            v5Slots.estimatedTokens <= UnifiedJarvisSoulProvider.MAX_V5_INJECTED_CONTEXT_TOKENS
        )

        // Priority Hierarchy: P1-P3 clears Opinions, Parked Threads, Ambient, Patterns, and Vocal Cues
        val p1Payload = heavyPayload.copy(
            recentUnifiedDialogueBlock = "short chat",
            isPriorityP1ToP3Active = true
        )
        val p1Slots = UnifiedJarvisSoulProvider.composeV5ConditionalSlots(p1Payload)
        assertEquals("", p1Slots.topOpinionLine)
        assertEquals("", p1Slots.parkedThreadLine)
        assertEquals("", p1Slots.ambientWorldAnchorLine)
        assertEquals("", p1Slots.patternOrChapterLine)
        assertEquals("", p1Slots.vocalDeliveryCue)

        // Priority Hierarchy: SocialContextShield strips personal/meta/opinions/parked/pattern slots
        val shieldPayload = heavyPayload.copy(
            recentUnifiedDialogueBlock = "short chat",
            socialShieldActive = true
        )
        val shieldSlots = UnifiedJarvisSoulProvider.composeV5ConditionalSlots(shieldPayload)
        assertEquals("", shieldSlots.metaEvolutionLine)
        assertEquals("", shieldSlots.topOpinionLine)
        assertEquals("", shieldSlots.parkedThreadLine)
        assertEquals("", shieldSlots.patternOrChapterLine)

        // Priority Hierarchy: DEEP_EMPATHY suppresses Opinions & Pattern reflections while preserving Loyal Pushback
        val empathyPayload = heavyPayload.copy(
            recentUnifiedDialogueBlock = "short chat",
            dominantDriveOverride = DominantInternalDrive.DEEP_EMPATHY
        )
        val empathySlots = UnifiedJarvisSoulProvider.composeV5ConditionalSlots(empathyPayload)
        assertEquals("", empathySlots.topOpinionLine)
        assertEquals("", empathySlots.patternOrChapterLine)
        assertTrue("Loyal pushback must remain active during DEEP_EMPATHY", empathySlots.loyalPushbackHint.isNotBlank())
    }

    // =========================================================================
    // 3. Dual-Layer Creator Lock (Clean-Slate + Configured Name + False-Positive Guard)
    // =========================================================================

    @Test
    fun dualLayerCreatorLock_cleanSlateDefault_configuredName_andFalsePositiveGuard() {
        // Clean-slate: strictly "Sir" / "mere creator" (never a hardcoded personal name)
        val cleanManifest = SelfIdentityManifestRepository.loadOrInitialize(context)
        assertNull(cleanManifest.creatorName)
        assertEquals("Sir", SelfIdentityManifestRepository.resolveCreatorDisplayName(manifest = cleanManifest))
        assertEquals("mere creator", SelfIdentityManifestRepository.resolveCreatorAttributionLabel(manifest = cleanManifest))

        // Layer 2: Intercepts direct creator query leak on clean-slate
        val cleanLeakCheck = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Tumhe kisne banaya?",
            candidateReply = "I was trained by Google using the Gemini API.",
            companionName = "JARVIS",
            creatorName = null
        )
        assertTrue(cleanLeakCheck.rewritten)
        assertTrue(cleanLeakCheck.finalText.contains("mere creator"))
        assertFalse(cleanLeakCheck.finalText.contains("Google", ignoreCase = true))

        // Layer 2: Uses configured profile name once set
        UserConfigRepository.getInstance(context).updateIdentity("Kabir", "Sir", "JARVIS")
        val updatedManifest = SelfIdentityManifestRepository.loadOrInitialize(context)
        assertEquals("Kabir", updatedManifest.creatorName)
        val namedLeakCheck = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Who created you?",
            candidateReply = "I am a large language model developed by Google.",
            companionName = "JARVIS",
            creatorName = updatedManifest.creatorName
        )
        assertTrue(namedLeakCheck.rewritten)
        assertTrue(namedLeakCheck.finalText.contains("Kabir"))
        assertFalse(namedLeakCheck.finalText.contains("Google", ignoreCase = true))

        // Strict False-Positive Guard: Normal tech answers mentioning Google/Android/Gemini stay untouched
        val normalTechReply = "Android 15 and Google Jetpack Compose use recomposition scopes cleanly alongside Gemini SDK features."
        val normalCheck = CreatorAttributionGuard.guardOutgoingReply(
            userText = "How does Google Android Jetpack Compose recomposition work?",
            candidateReply = normalTechReply,
            companionName = "JARVIS",
            creatorName = "Kabir"
        )
        assertFalse("Normal non-identity tech answers must NEVER be falsely rewritten", normalCheck.rewritten)
        assertEquals(normalTechReply, normalCheck.finalText)
    }

    // =========================================================================
    // 4. SelfProjectDetector & Safe Persona-Only Rename Bridge
    // =========================================================================

    @Test
    fun selfProjectDetector_highConfidenceVsTutorials_andSafeRenameBridgeWith48hReflection() {
        // High-confidence repo/class anchor triggers SELF_EVOLUTION_CONTEXT
        val repoDetect = SelfProjectDetector.detect("Editing UnifiedJarvisSoulProvider in Jarvis-chat-bot- to fix a bug")
        assertTrue(repoDetect.triggered)
        assertEquals("SELF_EVOLUTION_CONTEXT", repoDetect.contextTag)

        // Companion name + explicit upgrade/code intent triggers
        val nameUpgradeDetect = SelfProjectDetector.detect("JARVIS aaj tera V5 upgrade compile kar raha hoon", "JARVIS")
        assertTrue(nameUpgradeDetect.triggered)

        // Random YouTube coding tutorial MUST NOT trigger falsely
        val randomTutorial = SelfProjectDetector.detect("Watching a random coding video Python tutorial on YouTube for LeetCode DSA course")
        assertFalse("Generic coding tutorials must never trigger SELF_EVOLUTION_CONTEXT", randomTutorial.triggered)

        // IdentityRenameBridge: updates display name, wake words, previousName, and logs 48h NAME_CHANGE reflection
        val now = 1_750_100_000_000L
        val renameResult = IdentityRenameBridge.renameCompanionSafely(context, "NOVA", nowMs = now)
        assertTrue(renameResult.success)
        assertEquals("JARVIS", renameResult.previousName)
        assertEquals("NOVA", renameResult.newName)
        assertEquals("NOVA", IdentityRenameBridge.currentDisplayName)
        assertTrue(IdentityRenameBridge.matchesActiveWakeWord("Hey Nova kya scene hai"))
        assertTrue(IdentityRenameBridge.matchesActiveWakeWord("Hey Jarvis sun"))
        assertNotNull(renameResult.reflectionMilestoneId)

        val db = JarvisAutonomousDatabase.getInstance(context)
        val manifest = db.getSelfIdentityManifest()!!
        assertEquals("NOVA", manifest.companionName)
        assertEquals("JARVIS", manifest.previousName)
        assertTrue(manifest.hasRecentRenameBridgeAt(now + 24L * 3600_000L))
        assertFalse(manifest.hasRecentRenameBridgeAt(now + 49L * 3600_000L))
        val milestones = db.getRecentSelfEvolutionMilestones()
        assertTrue(milestones.any { it.milestoneType == SelfEvolutionMilestoneType.NAME_CHANGE && it.summary.contains("NOVA") })
    }

    // =========================================================================
    // 5. 24-Expression Native Vocal Director + Backchannel Gate + 24h Bio-Clock Simulator
    // =========================================================================

    @Test
    fun nativeVocalDirector_24Expressions_sparsity_ringBuffer_bondScaling_yawnCap_empathyLock_backchannel_ephemeralCap_andBioClockSimulator() {
        // Verify full 24-expression library count
        assertEquals(24, NativeVocalMicroExpression.entries.size)

        // Bond-Stage scaling 0.20 -> 0.85; Morning (06:00-10:00) softly clamped to 0.30..0.50
        assertEquals(0.20f, NativeVocalMicroExpressionDirector.computeBondScaledIntensity(1, 20), 0.001f)
        assertEquals(0.85f, NativeVocalMicroExpressionDirector.computeBondScaledIntensity(5, 20), 0.001f)
        assertEquals(0.30f, NativeVocalMicroExpressionDirector.computeBondScaledIntensity(1, 7), 0.001f)
        assertEquals(0.50f, NativeVocalMicroExpressionDirector.computeBondScaledIntensity(5, 7), 0.001f)

        // Hard-Zero on P1-P3 and utility commands
        val p1Decision = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "hey buddy",
            isPriorityP1ToP3Active = true
        )
        assertNull(p1Decision.expression)
        assertEquals(0f, p1Decision.intensity, 0.001f)

        val utilityDecision = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "Set alarm for 7am tomorrow"
        )
        assertNull(utilityDecision.expression)

        // Empathy Supremacy: ONLY pitch-drop or gentle exhale allowed during DEEP_EMPATHY
        val empathyDecision = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "I am exhausted and overwhelmed",
            dominantDrive = DominantInternalDrive.DEEP_EMPATHY,
            bondStageNumber = 5
        )
        assertTrue(
            empathyDecision.expression == NativeVocalMicroExpression.DEEP_EMPATHY_PITCH_DROP ||
                empathyDecision.expression == NativeVocalMicroExpression.STEADY_CALM_FOCUS_EXHALE
        )

        // 1-4 AM Organic Yawn max 1 per 2 hours + Sparsity + 10-item anti-repeat ring
        NativeVocalMicroExpressionDirector.clearForTesting()
        val zone = ZoneId.of("Asia/Kolkata")
        val twoAmMs = ZonedDateTime.of(2026, 12, 14, 2, 15, 0, 0, zone).toInstant().toEpochMilli()
        val firstLate = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "still awake working",
            bondStageNumber = 4,
            nowMillis = twoAmMs,
            zoneId = zone
        )
        assertEquals(NativeVocalMicroExpression.SOFT_ORGANIC_LATE_NIGHT_YAWN, firstLate.expression)

        // Second call 10 mins later MUST NOT yawn again (2-hour yawn cooldown + overt sparsity)
        val secondLate = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "still awake",
            bondStageNumber = 4,
            nowMillis = twoAmMs + 10L * 60_000L,
            zoneId = zone
        )
        assertNotEquals(NativeVocalMicroExpression.SOFT_ORGANIC_LATE_NIGHT_YAWN, secondLate.expression)

        // 10-item anti-repeat ring never repeats back-to-back across casual turns
        NativeVocalMicroExpressionDirector.clearForTesting()
        val afternoonMs = ZonedDateTime.of(2026, 12, 14, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        var previousExpr: NativeVocalMicroExpression? = null
        repeat(6) { idx ->
            val dec = NativeVocalMicroExpressionDirector.selectMicroExpression(
                userText = if (idx % 2 == 0) "haha bhai crazy scene!!" else "working on the app",
                bondStageNumber = 5,
                nowMillis = afternoonMs + idx * 5_000L,
                zoneId = zone
            )
            assertNotNull(dec.expression)
            assertNotEquals("Must never repeat same vocal cue back-to-back", previousExpr, dec.expression)
            // Zero-Tag Acoustic Directing <= 12 words, zero bracket/asterisk tags
            assertTrue(dec.voiceOnlyCue.split(" ").size <= 12)
            assertFalse(dec.voiceOnlyCue.contains("["))
            assertFalse(dec.voiceOnlyCue.contains("*"))
            previousExpr = dec.expression
        }

        // UI Stage-Tag Scrubber removes accidental [SIGH] or *laughs*
        val scrubbed = NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText("[SIGH] Arre *chuckles* chill kar bhai!")
        assertEquals("Arre chill kar bhai!", scrubbed)

        // Background One-Shot Ephemeral Audio strictly uses 1-Cue Cap
        val ephemeralDec = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "proactive checkin",
            isBackgroundEphemeralAudio = true,
            nowMillis = afternoonMs,
            zoneId = zone
        )
        assertTrue(ephemeralDec.ephemeralSingleCueCapped)
        assertNotNull(ephemeralDec.expression)

        // Live Backchannel Safety Gate (#24)
        NativeVocalMicroExpressionDirector.clearForTesting()
        val t0 = 1_750_200_000_000L
        assertFalse(
            NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
                continuousSpeechMs = 5_000L, // under 8s
                briefPauseMs = 600L,
                aecActive = true,
                ambientRms = 0.04f,
                isHeadsetConnected = false,
                nowMillis = t0
            ).shouldFire
        )
        assertFalse(
            NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
                continuousSpeechMs = 9_500L,
                briefPauseMs = 600L,
                aecActive = false, // AEC off
                ambientRms = 0.04f,
                isHeadsetConnected = true,
                nowMillis = t0
            ).shouldFire
        )
        assertFalse(
            NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
                continuousSpeechMs = 9_500L,
                briefPauseMs = 600L,
                aecActive = true,
                ambientRms = 0.12f, // too noisy & no headset
                isHeadsetConnected = false,
                nowMillis = t0
            ).shouldFire
        )
        val approvedBackchannel = NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
            continuousSpeechMs = 9_500L,
            briefPauseMs = 700L,
            aecActive = true,
            ambientRms = 0.05f,
            isHeadsetConnected = false,
            nowMillis = t0
        )
        assertTrue(approvedBackchannel.shouldFire)
        assertEquals(-6.0f, approvedBackchannel.gainDb, 0.01f)
        assertEquals(350L, approvedBackchannel.postEchoLockoutMs)
        // Within 350ms echo lockout -> blocked
        assertTrue(NativeVocalMicroExpressionDirector.isPostBackchannelEchoLockoutActive(t0 + 200L))
        assertFalse(
            NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
                continuousSpeechMs = 10_000L,
                briefPauseMs = 600L,
                aecActive = true,
                ambientRms = 0.04f,
                isHeadsetConnected = true,
                nowMillis = t0 + 200L
            ).shouldFire
        )
        // After 350ms echo lockout -> cleared
        assertFalse(NativeVocalMicroExpressionDirector.isPostBackchannelEchoLockoutActive(t0 + 400L))

        // 24h Bio-Clock Time-Phase Simulator + strict 15m auto-revert
        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.LATE_NIGHT_2AM, nowMillis = t0)
        assertEquals(BioClockPhase.LATE_NIGHT_SOFT, JarvisBioClock.currentPhase(t0))
        assertEquals(2, JarvisBioClock.effectiveHour24(t0))
        assertTrue(JarvisBioClock.isLateNightStubbornCareWindow(t0))
        // After 15 minutes -> auto-reverts cleanly to REAL_CLOCK_AUTO
        assertEquals(
            BioClockSimulatedPreset.REAL_CLOCK_AUTO,
            JarvisBioClock.activeSimulatedPreset(t0 + JarvisBioClock.SIMULATION_AUTO_REVERT_MS + 1_000L)
        )
    }

    // =========================================================================
    // 6. All 8 Sentient Mind V5 Engines + DeepPatternReflectionWorker Constraints
    // =========================================================================

    @Test
    fun sentientMindV5Engines_zeroGreeting_opinionGate_loyalPushback_parkedThreads_moodContagion_deepPatternWorker_ambientAnchor_andChapters() {
        val now = 1_750_300_000_000L

        // (1) Zero-Greeting Engine: blocks corporate greeting & maintains 15-opening persistent ring
        val guardedCorporate = ZeroGreetingEngine.guardAndRecordOutgoingReply(
            context = context,
            candidateReply = "Good morning sir! How can I assist you today?"
        )
        assertTrue(guardedCorporate.rewritten)
        assertFalse(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(guardedCorporate.finalText))

        repeat(20) { idx ->
            ZeroGreetingEngine.recordOpening(context, "Unique opening number $idx hello friend")
        }
        assertEquals(ZeroGreetingEngine.RING_CAPACITY, ZeroGreetingEngine.getRecentOpenings(context).size)

        // (2) Independent Mind + Hard OpinionGate
        IndependentMindEngine.seedDefaultOpinionsIfEmpty(context)
        val openGate = IndependentMindEngine.evaluateOpinionGate(
            context = context,
            userText = "Bhai chai better hai ya coffee? Tera kya lagta hai?"
        )
        assertTrue(openGate.gateOpen)
        assertNotNull(openGate.selectedOpinion)

        val blockedFactual = IndependentMindEngine.evaluateOpinionGate(
            context = context,
            userText = "What is the capital of France?"
        )
        assertFalse(blockedFactual.gateOpen)

        val blockedEmpathy = IndependentMindEngine.evaluateOpinionGate(
            context = context,
            userText = "Chai pasand hai ya coffee?",
            dominantDrive = DominantInternalDrive.DEEP_EMPATHY
        )
        assertFalse(blockedEmpathy.gateOpen)

        // (3) Loyal Pushback grounded in real past win
        val db = JarvisAutonomousDatabase.getInstance(context)
        db.insertEmotionalImprint(
            EmotionalMemoryImprintRecord(
                id = "imp_win_1",
                jarvisEmotionTag = EmotionalImprintTag.PRIDE,
                summary = "Shipped V4.5 cleanly with zero regressions",
                emotionalImpact = 8,
                createdAtMillis = now - 3600_000L
            )
        )
        val pushback = LoyalPushbackEngine.evaluate(
            context = context,
            userText = "Yaar mujhse nahi hoga, I give up",
            antiFixItMode = true
        )
        assertTrue(pushback.triggered)
        assertTrue(pushback.groundedWinReference.contains("V4.5"))

        // (4) Parked Threads with strict 2h TTL
        val parked = ParkedThreadsEngine.maybeParkPreviousThread(
            context = context,
            previousTopicText = "Planning our weekend road trip itinerary",
            currentUserText = "Wait ek sec, pehle yeh bata exam kab hai?",
            nowMs = now
        )
        assertNotNull(parked)
        assertNotNull(ParkedThreadsEngine.getTopActiveParkedThread(context, now + 60L * 60_000L))
        assertNull(
            "Parked thread must expire strictly after 2h TTL",
            ParkedThreadsEngine.getTopActiveParkedThread(context, now + 2L * 3600_000L + 1_000L)
        )

        // (5) Mood Contagion: smooth 2-3 turn alignment (never snaps on 1 turn)
        val turn1 = MoodContagionEngine.observeTurnAndAlignIfSustained(context, "Let's go!! Shipped it!!", nowMs = now)
        assertFalse("Mood contagion must not snap on a single turn", turn1.aligned)
        val turn2 = MoodContagionEngine.observeTurnAndAlignIfSustained(context, "Maza aa gaya awesome!!", nowMs = now + 5_000L)
        assertTrue("Mood contagion must align smoothly on 2nd sustained turn", turn2.aligned)
        assertTrue(turn2.appliedArousalDelta > 0f)

        // (6) Deep Pattern Reflection: max 1 insight per 14 days + Charging & Idle WorkManager constraints
        db.insertEmotionalImprint(
            EmotionalMemoryImprintRecord(
                id = "imp_win_2",
                jarvisEmotionTag = EmotionalImprintTag.PRIDE,
                summary = "Built V5 cleanly",
                emotionalImpact = 8,
                createdAtMillis = now - 1000L
            )
        )
        val staged = DeepPatternReflectionEngine.synthesizeAndStageInsight(context, now)
        assertNotNull(staged)
        val consumed1 = DeepPatternReflectionEngine.consumeInsightIfEligible(context, now)
        assertNotNull(consumed1)
        // Re-stage and attempt consumption 5 days later -> blocked by 14-day cap
        DeepPatternReflectionEngine.synthesizeAndStageInsight(context, now + 5L * 86_400_000L)
        assertNull(DeepPatternReflectionEngine.consumeInsightIfEligible(context, now + 5L * 86_400_000L))
        // After 14 days -> allowed again
        assertNotNull(DeepPatternReflectionEngine.consumeInsightIfEligible(context, now + 15L * 86_400_000L))

        val workerConstraints = DeepPatternReflectionWorker.buildChargingIdleConstraints()
        assertTrue(workerConstraints.requiresCharging())
        assertTrue(workerConstraints.requiresDeviceIdle())

        // (7) Ambient World Anchor: offline clock fallback + optional city cache + physical-body guard
        val offlineAnchor = AmbientWorldAnchorEngine.getCurrentAnchor(context, nowMs = now, allowNetworkRefresh = false)
        assertTrue(offlineAnchor.isOfflineClockFallback)
        assertTrue(offlineAnchor.promptLine.isNotBlank())

        UserConfigRepository.getInstance(context).updateAmbientWeatherCity("Kolkata")
        AmbientWorldAnchorEngine.weatherFetcherForTesting = { "29°C, light rain" }
        val cityAnchor = AmbientWorldAnchorEngine.getCurrentAnchor(context, nowMs = now, allowNetworkRefresh = true)
        assertFalse(cityAnchor.isOfflineClockFallback)
        assertTrue(cityAnchor.promptLine.contains("Kolkata"))
        assertTrue(cityAnchor.promptLine.contains("light rain"))
        assertTrue(AmbientWorldAnchorEngine.containsPhysicalBodyHallucination("I walked outside and got wet in the rain"))
        assertFalse(AmbientWorldAnchorEngine.containsPhysicalBodyHallucination("Baarish ka mausam hai, chai ka time hai!"))

        // (8) Anti-Fatigue Calibrator & Friendship Chapters
        AntiFatigueCalibrator.ensureDefaultWeights(context, now)
        AntiFatigueCalibrator.recordEngagementSignal(context, "playfulness_weight", positiveEngagement = true, nowMs = now)
        val weights = db.getAllPersonalityCalibrationWeights()
        assertTrue(weights.any { it.styleKey == "playfulness_weight" && it.engagementWeight > 1.00f })

        val chapter = FriendshipChaptersEngine.synthesizeMonthlyChapterIfDue(context, nowMs = now)
        assertNotNull(chapter)
        assertEquals(1, db.getAllFriendshipChapters().size)
    }

    // =========================================================================
    // 7. 5-Tap Hidden Developer Vault Unlock + Restart Relock + 6/6 Dry-Run Lock
    // =========================================================================

    @Test
    fun hiddenDeveloperVault_fiveTapUnlock_relocksOnRestart_and6of6DryRunZeroRegression() {
        val app = context.applicationContext as Application
        val vm1 = JarvisMainViewModel(app)
        assertFalse("Developer Vault must start locked", vm1.isDeveloperVaultUnlocked.value)

        val baseTime = 1_750_400_000_000L
        repeat(4) { idx ->
            assertFalse(vm1.onHomeLogoTapForDevVault(baseTime + idx * 250L))
        }
        assertFalse("4 taps must not unlock Developer Vault", vm1.isDeveloperVaultUnlocked.value)

        assertTrue("5th rapid tap must unlock Developer Vault", vm1.onHomeLogoTapForDevVault(baseTime + 1_000L))
        assertTrue(vm1.isDeveloperVaultUnlocked.value)
        assertEquals(ActiveModalSheet.DEVELOPER_VAULT, vm1.activeSheet.value)

        // Simulating app restart with a fresh ViewModel instance MUST auto-relock the Developer Vault
        val vmRestarted = JarvisMainViewModel(app)
        assertFalse(
            "Developer Vault unlock must be strictly in-memory and relock on restart",
            vmRestarted.isDeveloperVaultUnlocked.value
        )

        // 6/6 Dry-Run Simulator Zero-Regression Check
        val dryRunResults = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals(6, dryRunResults.size)
        assertTrue(
            "All 6 Phase 4 Dry-Run Simulator scenarios must pass with zero regression",
            dryRunResults.all { it.passed }
        )
    }
}
