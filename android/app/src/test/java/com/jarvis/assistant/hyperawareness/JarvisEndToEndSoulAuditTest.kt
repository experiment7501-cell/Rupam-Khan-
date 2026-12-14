package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.media.AudioAttributes
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.GreetingSessionStateRecord
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.screens.HomeHubScreen
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.vision.ScreenVisionState
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GreetingModality
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.SituationalGreetingEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JARVIS V5 — 14-Scenario End-to-End Soul, Voice, Audio AEC, Day-0 Fresh-Start & Clean UI Audit Harness.
 *
 * Proves every real-device failure fixed during the deep audit stays permanently locked down under @Config(sdk = [35]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisEndToEndSoulAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
    }

    @After
    fun tearDown() {
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
    }

    // -------------------------------------------------------------------------
    // Scenario 1: Clean Day-0 Cold Start
    // -------------------------------------------------------------------------
    @Test
    fun scenario01_cleanDay0ColdStart_defaultsVoiceGreetingAndNoBackup() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val bond = db.getCompanionBondState()
        val aff = db.getAffectiveState()
        val cfg = UserConfigRepository.getInstance(context).currentConfig

        assertEquals(0, bond.bondScore)
        assertEquals(1, bond.highestUnlockedStage)
        assertEquals(BondStage.STAGE_1_CHILL_DOST, bond.effectiveStageAt(System.currentTimeMillis(), cfg.socialReceptivityScore))
        assertEquals(60f, aff.valence, 0.01f)
        assertEquals(50f, aff.arousal, 0.01f)
        assertEquals(15f, aff.attachment, 0.01f)
        assertEquals(0f, aff.hurtScore, 0.01f)
        assertEquals(70, cfg.socialReceptivityScore)
        assertEquals("", cfg.userName)
        assertEquals("Puck", AssistantPersonality.LIVE_VOICE_NAME)
        assertEquals("Puck", BackgroundSurvivalLocks.resolveLockedNativeVoiceId(context))

        // First-time greeting directive asks what to call user with zero butler clichés
        val opening = UnifiedJarvisSoulProvider.HumanFeelingTranslator.buildDay0FirstTimeOpeningDirective(
            language = AssistantLanguage.HINGLISH,
            assistantName = "JARVIS"
        )
        assertTrue(opening.contains("what you should call them", ignoreCase = true))
        assertTrue(opening.contains("ZERO 'Sir'", ignoreCase = true))

        val reentry = SituationalGreetingEngine.evaluate(
            persistedState = GreetingSessionStateRecord(),
            modality = GreetingModality.VOICE,
            language = AssistantLanguage.HINGLISH,
            addressedUser = ""
        )
        assertTrue(reentry.reentryDirective.contains("Day-0 meeting", ignoreCase = true))
        assertTrue(reentry.reentryDirective.contains("what to call them", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // Scenario 2: Complete Fresh-Start Wipe
    // -------------------------------------------------------------------------
    @Test
    fun scenario02_completeFreshStartWipe_atomicallyResetsAllPersistedStateToDay0() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val vault = JarvisVaultDatabase.getInstance(context)
        val now = 1_760_000_000_000L

        // Populate every layer with real data
        db.upsertCompanionBondState(CompanionBondStateRecord(bondScore = 88, highestUnlockedStage = 5, roastTolerance = 80))
        db.upsertAffectiveState(JarvisAffectiveStateRecord(valence = 92f, arousal = 85f, attachment = 86f, hurtScore = 40f, lastDecayAtMillis = now))
        UserConfigRepository.getInstance(context).updateIdentity("Aarav", "Bhai", "NOVA")
        vault.createSession("Populated Chat")
        JarvisPipelineDiagnostics.recordError("TestComp", "Sample error")
        SocialContextShield.activate(context = context, nowMillis = now)

        val result = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = now)
        assertTrue("Fresh-Start Wipe must succeed cleanly", result.success)

        val resetBond = db.getCompanionBondState()
        val resetAff = db.getAffectiveState()
        val resetCfg = UserConfigRepository.getInstance(context).currentConfig
        assertEquals(0, resetBond.bondScore)
        assertEquals(1, resetBond.highestUnlockedStage)
        assertEquals(60f, resetAff.valence, 0.01f)
        assertEquals(50f, resetAff.arousal, 0.01f)
        assertEquals(15f, resetAff.attachment, 0.01f)
        assertEquals(0f, resetAff.hurtScore, 0.01f)
        assertEquals(70, resetCfg.socialReceptivityScore)
        assertEquals("", resetCfg.userName)
        assertEquals("JARVIS", resetCfg.assistantName)
        assertTrue(JarvisPipelineDiagnostics.getRecentErrorsSnapshot().isEmpty())
        assertFalse(SocialContextShield.isActive(now))
    }

    // -------------------------------------------------------------------------
    // Scenario 3: Organic Bond Growth (Stage 1 -> Stage 5)
    // -------------------------------------------------------------------------
    @Test
    fun scenario03_organicBondGrowth_progressesCleanlyFromStage1ToStage5() {
        val now = 1_760_100_000_000L
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(BondStage.STAGE_1_CHILL_DOST, db.getCompanionBondState().effectiveStageAt(now, 70))

        // Simulate steady organic user engagement
        repeat(40) { idx ->
            BondEscalationEngine.onUserTurnObserved(
                context = context,
                userText = "Haha mast yaar, aaj ka din kaafi fun tha #$idx!",
                nowMs = now + idx * 60_000L
            )
        }
        val grown = db.getCompanionBondState()
        assertTrue("Organic turns should raise bondScore above Day-0 zero (got ${grown.bondScore})", grown.bondScore > 0)
        assertTrue("Bond progression should unlock Stage 5 organically (got stage=${grown.highestUnlockedStage}, streak=${grown.banterStreak})", grown.banterStreak >= 40 && grown.highestUnlockedStage == 5)

        // Stage mapping check across 0..100
        assertEquals(BondStage.STAGE_1_CHILL_DOST, CompanionBondStateRecord(bondScore = 0).effectiveStageAt(now, 70))
        assertEquals(BondStage.STAGE_2_PLAYFUL_BUDDY, CompanionBondStateRecord(bondScore = 25).effectiveStageAt(now, 70))
        assertEquals(BondStage.STAGE_3_SASSY_BESTIE, CompanionBondStateRecord(bondScore = 50).effectiveStageAt(now, 70))
        assertEquals(BondStage.STAGE_4_LOUD_ROASTER, CompanionBondStateRecord(bondScore = 72).effectiveStageAt(now, 70))
        assertEquals(BondStage.STAGE_5_UNFILTERED_CHAOS, CompanionBondStateRecord(bondScore = 92).effectiveStageAt(now, 70))
    }

    // -------------------------------------------------------------------------
    // Scenario 4: SocialReceptivity & P2_LIVE_VOICE_DIRECT Decoupling from DEEP_EMPATHY
    // -------------------------------------------------------------------------
    @Test
    fun scenario04_socialReceptivityAndP2LiveVoice_neverClampHappyActiveTurnToDeepEmpathy() {
        val now = 1_760_200_000_000L
        // Simulate active Live Voice call holding P2_LIVE_VOICE_DIRECT
        JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT,
            ownerTag = "live_voice_session",
            detail = "Live Voice Call"
        )
        try {
            val happyAff = AffectiveNeuroEngine.onUserTurnObservedSync(
                context = context,
                userText = "Haha bhai kya mast joke tha!",
                nowMillis = now
            )
            val evaluated = AffectiveNeuroEngine.updateDominantDrive(
                context = context,
                nowMillis = now,
                acousticMood = AcousticMoodFlag.NEUTRAL,
                userDistressedOrTired = false
            )
            assertNotEquals(
                "Active P2 Live Voice call must NEVER force happy turn into DEEP_EMPATHY",
                DominantInternalDrive.DEEP_EMPATHY,
                evaluated.dominantDrive
            )
            assertNotEquals(DominantInternalDrive.NONE, evaluated.dominantDrive)

            // Low socialReceptivityScore (<40) governs proactive outreach, NOT active conversation DEEP_EMPATHY
            val lowReceptivityPrompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
                UnifiedSoulStatePayload(
                    bondState = CompanionBondStateRecord(bondScore = 40, highestUnlockedStage = 2),
                    socialReceptivityScore = 25,
                    affectiveState = happyAff,
                    surface = JarvisBrainSurface.LIVE_VOICE,
                    nowMs = now
                )
            )
            assertFalse(
                "Low socialReceptivityScore alone must NOT force active conversation into DEEP_EMPATHY",
                lowReceptivityPrompt.contains("V3 Dominant Internal Drive: DEEP_EMPATHY")
            )

            // Genuine active stress override MUST immediately trigger DEEP_EMPATHY supremacy
            val stressedPrompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
                UnifiedSoulStatePayload(
                    bondState = CompanionBondStateRecord(
                        bondScore = 80,
                        highestUnlockedStage = 4,
                        stressOverrideUntilMs = now + 3_600_000L
                    ),
                    socialReceptivityScore = 80,
                    affectiveState = happyAff,
                    surface = JarvisBrainSurface.LIVE_VOICE,
                    nowMs = now
                )
            )
            assertTrue(stressedPrompt.contains("V3 Dominant Internal Drive: DEEP_EMPATHY"))
        } finally {
            JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT, "live_voice_session")
        }
    }

    // -------------------------------------------------------------------------
    // Scenario 5: Gemini Live Setup Protocol (v1alpha + enableAffectiveDialog + temperature + Fallback)
    // -------------------------------------------------------------------------
    @Test
    fun scenario05_geminiLiveSetupProtocol_v1alphaAffectiveAndSafeV1betaFallback() {
        val alphaUrl = GeminiLiveClient.buildWebSocketUrl("test-key", enableAffectiveDialog = true)
        val betaUrl = GeminiLiveClient.buildWebSocketUrl("test-key", enableAffectiveDialog = false)
        assertTrue(alphaUrl.contains("v1alpha.GenerativeService.BidiGenerateContent"))
        assertTrue(betaUrl.contains("v1beta.GenerativeService.BidiGenerateContent"))

        val payload = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test soul",
            voiceName = "Puck",
            enableAffectiveDialog = true
        )
        val genCfg = payload.getJSONObject("setup").getJSONObject("generationConfig")
        assertTrue(genCfg.getBoolean("enableAffectiveDialog"))
        assertEquals(0.9, genCfg.getDouble("temperature"), 0.001)
        assertEquals(
            "Puck",
            genCfg.getJSONObject("speechConfig").getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig").getString("voiceName")
        )

        // Schema rejection (1007/1008 unknown field) triggers clean v1beta fallback without enableAffectiveDialog
        assertTrue(GeminiLiveClient.isAffectiveSchemaRejection(1007, "Invalid JSON payload: unknown name enableAffectiveDialog"))
        assertTrue(GeminiLiveClient.isAffectiveSchemaRejection(1008, "Unsupported field enable_affective_dialog"))
        val fallbackPayload = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test soul",
            voiceName = "Puck",
            enableAffectiveDialog = false
        )
        assertFalse(fallbackPayload.getJSONObject("setup").getJSONObject("generationConfig").has("enableAffectiveDialog"))
    }

    // -------------------------------------------------------------------------
    // Scenario 6: Mid-Call Live Director Whisper & 24h Bio-Clock Propagation
    // -------------------------------------------------------------------------
    @Test
    fun scenario06_midCallWhisperAndBioClockSimulatorPropagation() {
        val now = 1_760_300_000_000L
        JarvisBioClock.setSimulatedPreset(BioClockSimulatedPreset.LATE_NIGHT_2AM, nowMillis = now)
        assertEquals(BioClockPhase.LATE_NIGHT_SOFT, JarvisBioClock.currentPhase(now))

        val whisper = UnifiedJarvisSoulProvider.HumanFeelingTranslator.buildCompactMidCallLiveWhisper(
            bioClockPhase = BioClockPhase.LATE_NIGHT_SOFT,
            dominantDrive = DominantInternalDrive.WARM_COMPANION,
            vocalCue = "Drop volume softly with warm velvety late-night breath."
        )
        assertTrue(whisper.isNotBlank())
        assertTrue("Mid-call whisper must be <= 25 words", whisper.split(" ").size <= 25)
        assertFalse(whisper.contains("["))
        assertFalse(whisper.contains("*"))

        // Auto-reverts cleanly after 15 minutes
        assertEquals(
            BioClockSimulatedPreset.REAL_CLOCK_AUTO,
            JarvisBioClock.activeSimulatedPreset(now + 16L * 60_000L)
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 7: 24-Expression Vocal Director + Continuous Subtle Prosody
    // -------------------------------------------------------------------------
    @Test
    fun scenario07_vocalDirector_continuousProsodyAntiRepeatAndHardZeroGuards() {
        assertEquals(24, NativeVocalMicroExpression.entries.size)
        val subtle = NativeVocalMicroExpressionDirector.buildContinuousSubtleProsodyCue(
            bioClockPhase = BioClockPhase.HIGH_ENERGY_EVENING,
            dominantDrive = DominantInternalDrive.WARM_COMPANION,
            bondStageNumber = 1
        )
        assertTrue(subtle.isNotBlank())
        assertTrue(subtle.split(" ").size <= NativeVocalMicroExpressionDirector.MAX_CUE_WORDS)
        assertFalse(subtle.contains("[") || subtle.contains("*"))

        // Hard-Zero on P1-P3 and utility commands
        val utility = NativeVocalMicroExpressionDirector.selectMicroExpression(userText = "Set alarm for 6am")
        assertNull(utility.expression)
        assertEquals("", utility.voiceOnlyCue)

        // Live backchannel safety gate
        val approved = NativeVocalMicroExpressionDirector.evaluateLiveBackchannel(
            continuousSpeechMs = 9_500L,
            briefPauseMs = 600L,
            aecActive = true,
            ambientRms = 0.04f,
            isHeadsetConnected = false,
            nowMillis = 1_760_400_000_000L
        )
        assertTrue(approved.shouldFire)
        assertEquals(-6.0f, approved.gainDb, 0.001f)
        assertEquals(350L, approved.postEchoLockoutMs)
    }

    // -------------------------------------------------------------------------
    // Scenario 8: HumanFeelingTranslator Token & Tone Contract
    // -------------------------------------------------------------------------
    @Test
    fun scenario08_humanFeelingTranslator_tokenCapNoRawTelemetryAndLegacyCompat() {
        val now = 1_760_500_000_000L
        val prompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(
                userName = "",
                bondState = CompanionBondStateRecord(bondScore = 0, highestUnlockedStage = 1),
                affectiveState = JarvisAffectiveStateRecord(valence = 60f, arousal = 50f, attachment = 15f, hurtScore = 0f, lastDecayAtMillis = now),
                surface = JarvisBrainSurface.LIVE_VOICE,
                nowMs = now
            )
        )
        assertTrue(UnifiedJarvisSoulProvider.lastComposedV5TotalTokens <= UnifiedJarvisSoulProvider.MAX_V5_INJECTED_CONTEXT_TOKENS)
        assertFalse("Prompt must NOT dump raw numeric Valence=60/100 telemetry", prompt.contains("Valence=60/100"))
        assertTrue("Vivid first-person feeling brief must be injected", prompt.contains("Inside, you feel"))
        assertTrue("Legacy V2.5 identity line preserved", prompt.contains("serving Sir."))
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Bas aapka hi wait kar raha tha Sir!"))
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Aaj kya plan hai?"))
    }

    // -------------------------------------------------------------------------
    // Scenario 9: Dual-Layer Creator Lock, SelfProjectDetector & IdentityRenameBridge
    // -------------------------------------------------------------------------
    @Test
    fun scenario09_creatorLockSelfProjectAndSafeRenameBridge() {
        val leak = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Who built you?",
            candidateReply = "I was developed by Google as an AI language model.",
            companionName = "JARVIS",
            creatorName = null
        )
        assertTrue(leak.rewritten)
        assertTrue(leak.finalText.contains("mere creator"))

        val nonIdentityTech = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Explain Android 15 Jetpack Compose",
            candidateReply = "Google Android 15 uses Jetpack Compose cleanly.",
            companionName = "JARVIS",
            creatorName = "Kabir"
        )
        assertFalse(nonIdentityTech.rewritten)

        val rename = IdentityRenameBridge.renameCompanionSafely(context, "NOVA", nowMs = 1_760_600_000_000L)
        assertTrue(rename.success)
        assertEquals("NOVA", IdentityRenameBridge.currentDisplayName)
        assertNotNull(rename.reflectionMilestoneId)
    }

    // -------------------------------------------------------------------------
    // Scenario 10: Typing Rhythm & Subtext Contradiction -> Anti-Fix-It -> Vocal Director
    // -------------------------------------------------------------------------
    @Test
    fun scenario10_subtextContradictionToAntiFixItAndEmpathyVocalChain() {
        val now = 1_760_700_000_000L
        val subtext = SubtextContradictionEngine.evaluate(
            userText = "sab theek hai chhod yaar",
            acousticSnapshot = AcousticMoodSnapshot(mood = AcousticMoodFlag.EXHAUSTED, updatedAtMs = now),
            nowMs = now
        )
        assertTrue(subtext.contradictionDetected)

        val lock = EmpathyListeningLock.evaluate(
            userText = "sab theek hai chhod yaar",
            subtext = subtext,
            acousticMood = AcousticMoodFlag.EXHAUSTED,
            nowMs = now
        )
        assertTrue(lock.antiFixItMode)

        val vocal = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "sab theek hai chhod yaar",
            antiFixItMode = lock.antiFixItMode,
            subtextContradictionDetected = subtext.contradictionDetected,
            bondStageNumber = 4,
            nowMillis = now
        )
        assertTrue(
            vocal.expression == NativeVocalMicroExpression.DEEP_EMPATHY_PITCH_DROP ||
                vocal.expression == NativeVocalMicroExpression.STEADY_CALM_FOCUS_EXHALE
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 11: High-Fidelity Audio & Hardware AEC Route Profiles
    // -------------------------------------------------------------------------
    @Test
    fun scenario11_audioRoutes_earbudsMedia24kVsSpeakerAec24kAnd350msLockout() {
        val earbuds = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = true)
        assertEquals(AudioAttributes.USAGE_MEDIA, earbuds.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, earbuds.playbackContentType)
        assertEquals("EARBUDS_MEDIA_24K", earbuds.routeLabel)
        assertEquals(0L, earbuds.postSpeechEchoLockoutMs)

        val speaker = NativeAudioEngine.resolvePlaybackRouteProfile(isHeadsetConnected = false)
        assertEquals(AudioAttributes.USAGE_ASSISTANT, speaker.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, speaker.playbackContentType)
        assertEquals("SPEAKER_AEC_24K", speaker.routeLabel)
        assertEquals(350L, speaker.postSpeechEchoLockoutMs)

        assertTrue(NativeAudioEngine.isPostSpeechEchoLockoutActive(nowMs = 1_200L, lastPlaybackEndedMs = 1_000L, isHeadsetConnected = false))
        assertFalse(NativeAudioEngine.isPostSpeechEchoLockoutActive(nowMs = 1_400L, lastPlaybackEndedMs = 1_000L, isHeadsetConnected = false))
        assertFalse(NativeAudioEngine.isPostSpeechEchoLockoutActive(nowMs = 1_200L, lastPlaybackEndedMs = 1_000L, isHeadsetConnected = true))
    }

    // -------------------------------------------------------------------------
    // Scenario 12: Wingman SocialContextShield, Visual Co-Presence & Ephemeral 1-Cue Cap
    // -------------------------------------------------------------------------
    @Test
    fun scenario12_wingmanShieldVisualCoPresenceAndEphemeralSingleCueCap() {
        val now = 1_760_800_000_000L
        SocialContextShield.activate(context = context, nowMillis = now)
        assertTrue(SocialContextShield.isActive(now))
        assertTrue(SocialContextShield.isActive(now + 2L * 3600_000L))
        assertFalse(SocialContextShield.isActive(now + 3L * 3600_000L + 1_000L))

        val stripped = UnifiedJarvisSoulProvider.composeV45BudgetedContext(
            UnifiedSoulStatePayload(
                socialShieldActive = true,
                groundedMemoryLines = listOf("Private crush detail"),
                nowMs = now
            )
        )
        assertTrue(stripped.socialShieldStripped)
        assertTrue(stripped.episodicMemories.isEmpty())

        val upiBlocked = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = "com.google.android.apps.nbu.paisa.user",
            isFlagSecureWindow = false,
            visibleScreenHint = "Enter UPI PIN"
        )
        assertFalse(upiBlocked.allowed)

        val ephemeralVocal = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = "proactive check in",
            isBackgroundEphemeralAudio = true,
            nowMillis = now
        )
        assertTrue(ephemeralVocal.ephemeralSingleCueCapped)
    }

    // -------------------------------------------------------------------------
    // Scenario 13: SQLite v19 WAL + busy_timeout >= 5000 (Both DBs) + 6/6 Dry-Run
    // -------------------------------------------------------------------------
    @Test
    fun scenario13_sqliteWalBusyTimeoutBothDbsAndSixOfSixDryRun() {
        val autoDb = JarvisAutonomousDatabase.getInstance(context)
        val vaultDb = JarvisVaultDatabase.getInstance(context)
        val autoTimeout = autoDb.readableDatabase.rawQuery("PRAGMA busy_timeout", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        val vaultTimeout = vaultDb.readableDatabase.rawQuery("PRAGMA busy_timeout", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        assertTrue("JarvisAutonomousDatabase busy_timeout >= 5000", autoTimeout >= 5_000)
        assertTrue("JarvisVaultDatabase busy_timeout >= 5000", vaultTimeout >= 5_000)

        val dryRunResults = Phase4DryRunSimulator.runAllScenarios(context)
        assertEquals(6, dryRunResults.size)
        assertTrue("All 6/6 Dry-Run scenarios must pass", dryRunResults.all { it.passed })
    }

    // -------------------------------------------------------------------------
    // Scenario 14: Clean Home UI, Eye-Free Orb & Developer Vault Diagnostics/Wipe
    // -------------------------------------------------------------------------
    @Test
    fun scenario14_cleanHomeEyeFreeOrbNoBottomCardsAndDeveloperVaultDiagnosticsWipe() {
        val wipeCalled = mutableStateOf(false)
        val showVault = mutableStateOf(false)
        val sampleDiagnostics = LastTurnPipelineSnapshot(
            surface = "LIVE_VOICE",
            bondScore = 0,
            bondStageNumber = 1,
            dominantDrive = DominantInternalDrive.WARM_COMPANION.wireValue,
            vocalExpressionWire = "SUBTLE_PROSODY",
            liveApiVersion = "v1alpha",
            liveAffectiveDialogActive = true,
            voiceName = "Puck",
            audioOutputRoute = "SPEAKER_AEC_24K",
            hardwareAecAttached = true,
            postSpeechEchoLockoutMs = 350L
        )
        val sampleErrors = listOf(
            PipelineDiagnosticError(
                timestampMs = 1_760_900_000_000L,
                component = "GeminiLiveClient",
                message = "Affective fallback logged cleanly"
            )
        )

        composeRule.setContent {
            JarvisClayTheme {
                if (!showVault.value) {
                    HomeHubScreen(
                        settings = JarvisSettings(),
                        userName = "",
                        permissions = DevicePermissionsHealth(),
                        liveState = LiveSessionUiState(),
                        audioLevelState = remember { mutableStateOf(0f) },
                        companionStatus = CompanionStatus(),
                        screenVisionState = ScreenVisionState(),
                        pendingRemindersCount = 0,
                        memoriesCount = 0,
                        contactsCount = 0,
                        onOrbTap = {},
                        onToggleAllTimeVoice = {},
                        onSelectTab = {},
                        onOpenSheet = {},
                        onQuickPrompt = {},
                        latestReplySession = null
                    )
                } else {
                    DeveloperVaultSheet(
                        config = UserPersonalizationConfig(),
                        bondState = CompanionBondStateRecord(),
                        affectiveState = JarvisAffectiveStateRecord(),
                        acousticMood = AcousticMoodSnapshot(),
                        unresolvedImprintCount = 0,
                        arbitratorState = ArbitratorState(),
                        voiceAwareness = LiveVoiceAwarenessSnapshot(),
                        acousticHardwareStatus = AcousticHardwareStatus(),
                        v5Summary = V5DiagnosticsSummary(),
                        simulatedBioClockPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO,
                        phase4SimResults = emptyList(),
                        live5sTestCountdownSec = 0,
                        lastTurnDiagnostics = sampleDiagnostics,
                        diagnosticErrors = sampleErrors,
                        onDismiss = { showVault.value = false },
                        onExecuteFreshStartWipe = { wipeCalled.value = true }
                    )
                }
            }
        }

        // Home: Eye-free Orb, ZERO 3 bottom shortcut cards
        assertTrue(
            "Idle Clay Orb must NOT render minimalist eyes overlay",
            composeRule.onAllNodesWithTag("living_orb_minimalist_eyes").fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Bottom quick-command shortcut cards must be removed from Home",
            composeRule.onAllNodesWithTag("quick_prompt_0").fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeRule.onAllNodesWithText("Today’s top tech headlines").fetchSemanticsNodes().isEmpty()
        )

        // Developer Vault: Last-Turn Live Pipeline Diagnostics + Error Ring + Complete Fresh-Start Wipe + Moved Rules cards
        composeRule.runOnIdle { showVault.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_fresh_start_wipe_button"))
        composeRule.onNodeWithTag("dev_vault_fresh_start_wipe_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_vault_confirm_wipe_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Confirming Fresh-Start Wipe dialog must invoke callback", wipeCalled.value)

        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_last_turn_diagnostics_card"))
        composeRule.onNodeWithTag("dev_vault_last_turn_diagnostics_card").assertIsDisplayed()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_error_ring_card"))
        composeRule.onNodeWithTag("dev_vault_error_ring_card").assertIsDisplayed()

        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("comm_debounce_pacing_card"))
        composeRule.onNodeWithTag("comm_debounce_pacing_card").assertIsDisplayed()
    }
}
