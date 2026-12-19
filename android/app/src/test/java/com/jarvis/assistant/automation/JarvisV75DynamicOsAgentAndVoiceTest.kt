package com.jarvis.assistant.automation

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.BondStage
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.EmotionalArcDirector
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * JARVIS V7.5 ("Sky-Mode") Wave 4.5 — Android Verification Gates 25–29.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rIN")
class JarvisV75DynamicOsAgentAndVoiceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
    }

    // ------------------------------------------------------------------
    // Gate 25: LiveTranscriptSanitizer, Emotion Extraction, Foreign Script
    // Filter, Memory Hygiene Gate & Respectful "Aap / Apni" Soul Contract
    // ------------------------------------------------------------------
    @Test
    fun gate25_liveTranscriptSanitizerEmotionHygieneAndRespectfulSoul() {
        val raw = "<ctrl46> [emotion_user:stressed] *(sighs)* Arre yaar, <ctrl95> aaj bohot kaam hai [SIGH]"
        val res = LiveTranscriptSanitizer.sanitize(raw, isUserInput = false)
        assertFalse(res.cleanText.contains("ctrl46", ignoreCase = true))
        assertFalse(res.cleanText.contains("ctrl95", ignoreCase = true))
        assertFalse(res.cleanText.contains("sigh", ignoreCase = true))
        assertFalse(res.cleanText.contains("emotion_user", ignoreCase = true))
        assertEquals("stressed", res.extractedUserEmotion)
        assertTrue(res.poisonedControlSignalDetected)
        assertTrue(res.tokensStrippedCount >= 4)

        // Pure foreign noise dropped; accented Latin ("café"), Hinglish, Hindi, Bengali preserved
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("مرحبا بالعالم"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("สวัสดีครับ"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("Привет мир"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Let's meet at the café at 5"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Kal shaam को milte hain"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Ami ekhon বাড়িতে achi"))

        // 4-step Memory Hygiene Gate
        assertFalse(LiveTranscriptSanitizer.isMemoryWorthyText("<ctrl46> poisoned row"))
        assertFalse(LiveTranscriptSanitizer.isMemoryWorthyText("مرحبا بالعالم"))
        assertFalse(LiveTranscriptSanitizer.isMemoryWorthyText("hmm"))
        assertFalse(LiveTranscriptSanitizer.isMemoryWorthyText("kal milenge", recentOppositeTurn = "kal milenge"))
        assertTrue(LiveTranscriptSanitizer.isMemoryWorthyText("User loves black coffee at 7 AM"))

        // Respectful wake cues & Anti-Parrot soul prompt
        val cueHinglish = UnifiedJarvisSoulProvider.selectNaturalStageWakeCue(
            BondStage.STAGE_3_SASSY_BESTIE, AssistantLanguage.HINGLISH
        )
        assertFalse(cueHinglish.contains("Haan bol", ignoreCase = true))
        assertTrue(cueHinglish.contains("bataiye", ignoreCase = true))
        val soulPrompt = UnifiedJarvisSoulProvider.buildEmbeddedUnifiedRuntimeSoul(
            friendName = "Aarav",
            isDirectLiveNativeAudio = false
        )
        assertTrue(soulPrompt.contains("ANTI-PARROT LOCK"))
        assertFalse(soulPrompt.contains("You may optionally place expressive delivery tags"))

        // Internal emotion ingestion feeds EmotionalArcDirector
        EmotionalArcDirector.ingestInternalEmotionSignal(res.extractedUserEmotion, null)
        assertEquals("stressed", EmotionalArcDirector.activeInternalEmotionHint())

        // New autonomous agent tools registered in AssistantPersonality
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            webSearchEnabled = true
        )
        val toolNames = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertTrue(toolNames.containsAll(setOf(
            "android_autonomous_goal",
            "android_ui_act",
            "android_scroll_and_find",
            "android_screen_inspect"
        )))

        // Atomic bubble coalescer avoids double spaces
        assertEquals("Hello, world!", LiveTranscriptSanitizer.coalesceTurnChunk("Hello,", "world!"))
    }

    // ------------------------------------------------------------------
    // Gate 26: UniversalGestureEngine Safe-Zone Clamping, Reels Flick,
    // YouTube Below-Player Scroll, Bounded Scroll-And-Find & Tier-0 Intents
    // ------------------------------------------------------------------
    @Test
    fun gate26_universalGestureEngineClampingReelsYoutubeAndTier0() = runBlocking {
        val paths = mutableListOf<List<Float>>()
        val intents = mutableListOf<Intent>()
        var snapIndex = 0
        val snaps = listOf(
            GroundedScreenSnapshot(
                packageName = "com.google.android.youtube",
                widthPx = 1080,
                heightPx = 2400,
                elements = listOf(
                    GroundedUiElement(1, "Subscribe", "", "Button", "sub", 500, 1200, 400, 1150, 600, 1250, true, false, false)
                ),
                fingerprint = UniversalScreenGrounder.computeFingerprint("com.google.android.youtube", emptyList(), "s1")
            ),
            GroundedScreenSnapshot(
                packageName = "com.google.android.youtube",
                widthPx = 1080,
                heightPx = 2400,
                elements = listOf(
                    GroundedUiElement(1, "Buy Shoes", "", "Button", "buy", 500, 1500, 400, 1450, 600, 1550, true, false, false)
                ),
                fingerprint = UniversalScreenGrounder.computeFingerprint("com.google.android.youtube", emptyList(), "s2")
            )
        )
        val fakeBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
                paths.add(listOf(startX, startY, endX, endY, durationMs.toFloat()))
                return true
            }
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long): Boolean = true
            override fun performGlobal(globalAction: Int): Boolean = true
            override fun clearAndSetText(targetText: String, newText: String): Boolean = true
            override fun captureSnapshot(): GroundedScreenSnapshot = snaps[(snapIndex++).coerceAtMost(snaps.lastIndex)]
            override fun launchIntent(intent: Intent): Boolean {
                intents.add(intent)
                return true
            }
        }
        val engine = UniversalGestureEngine(backend = fakeBackend, settleDelayMs = 0L)

        // Safe-zone clamp avoids status/nav bars
        assertTrue(engine.clampSafeY(0f, 2400) >= 2400f * 0.06f)
        assertTrue(engine.clampSafeY(2400f, 2400) <= 2400f * 0.94f)
        assertTrue(engine.clampSafeX(0f, 1080) >= 1080f * 0.07f)

        // YouTube below-player scroll starts well below top player pane
        val sc = engine.smartScroll("down")
        assertTrue(sc.ok)
        assertEquals("youtube_below_player_scroll", sc.method)
        assertTrue(paths.first()[1] >= 2400f * 0.80f)

        // Reels flick next
        val flick = engine.flickReelOrShort(next = true)
        assertTrue(flick.ok)
        assertEquals("reel_flick_next", flick.method)

        // Tier-0 Maps & Shopping direct intents
        val mapsRes = engine.tryTier0DirectIntent("navigate to Howrah Station")
        assertNotNull(mapsRes)
        assertEquals("tier0_maps_nav", mapsRes!!.method)
        val shopRes = engine.tryTier0DirectIntent("Flipkart pe running shoes search karo")
        assertNotNull(shopRes)
        assertEquals("tier0_shopping_intent", shopRes!!.method)
        assertTrue(intents.size >= 2)
    }

    // ------------------------------------------------------------------
    // Gate 27: Non-Blocking Android Tier-C Confirmation State Machine
    // (45s TTL) + Yes/No Resolution + Expiry Guard
    // ------------------------------------------------------------------
    @Test
    fun gate27_nonBlockingTierCConfirmationAndExpiry() = runBlocking {
        var nowMs = 10_000L
        var tapCount = 0
        val backend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
                tapCount++
                return true
            }
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long): Boolean = true
            override fun performGlobal(globalAction: Int): Boolean = true
            override fun clearAndSetText(targetText: String, newText: String): Boolean = true
            override fun captureSnapshot(): GroundedScreenSnapshot = GroundedScreenSnapshot(
                packageName = "com.flipkart.android",
                widthPx = 1080,
                heightPx = 2400,
                elements = listOf(
                    GroundedUiElement(1, "Place Order", "", "Button", "place_order", 540, 2000, 300, 1940, 780, 2060, true, false, false)
                ),
                fingerprint = UniversalScreenGrounder.computeFingerprint("com.flipkart.android", emptyList(), "checkout")
            )
            override fun launchIntent(intent: Intent): Boolean = false
        }
        val planner = object : AgentActionPlanner {
            override suspend fun planNextAction(
                goal: String,
                screen: GroundedScreenSnapshot,
                history: List<String>,
                apiKey: String
            ): PlannedAgentAction = PlannedAgentAction(
                action = "tap_element",
                targetId = 1,
                targetText = "Place Order",
                rationale = "Complete purchase"
            )
        }
        val agent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(backend = backend, settleDelayMs = 0L),
            backend = backend,
            planner = planner,
            clockMs = { nowMs }
        )

        // Must immediately return AWAITING_CONFIRMATION without tapping!
        val paused = agent.runGoal("order sneakers")
        assertTrue(paused.ok)
        assertEquals("AWAITING_CONFIRMATION", paused.status)
        assertEquals(0, tapCount)
        assertNotNull(agent.currentPendingConfirmation())
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.androidTierCConfirmBlocks >= 1L)

        // User says "Yes" -> executes single tap
        val confirmed = agent.resolvePendingConfirmation(approved = true)
        assertTrue(confirmed.ok)
        assertEquals("COMPLETED", confirmed.status)
        assertEquals(1, tapCount)
        assertNull(agent.currentPendingConfirmation())

        // Expiry guard: after > 45s, confirmation expires cleanly with zero taps
        val paused2 = agent.runGoal("order sneakers again")
        assertEquals("AWAITING_CONFIRMATION", paused2.status)
        nowMs += 46_000L
        assertNull(agent.currentPendingConfirmation())
        val expired = agent.resolvePendingConfirmation(approved = true)
        assertFalse(expired.ok)
        assertEquals(1, tapCount)
    }

    // ------------------------------------------------------------------
    // Gate 28: Privacy Firewall Block & Bounded ProceduralSkillCache (30)
    // ------------------------------------------------------------------
    @Test
    fun gate28_privacyFirewallAndSkillCacheBounded30() {
        assertTrue(UniversalScreenGrounder.isPrivacyBlockedPackage("com.google.android.apps.nbu.paisa.user"))
        assertTrue(UniversalScreenGrounder.isPrivacyBlockedPackage("com.phonepe.app"))
        assertFalse(UniversalScreenGrounder.isPrivacyBlockedPackage("com.google.android.youtube"))

        val cache = ProceduralSkillCache(maxEntries = 30)
        for (i in 1..35) {
            cache.putVerified(
                goal = "goal_$i",
                appHint = "com.example.app",
                steps = listOf(PlannedAgentAction("clear_and_type", text = "secret_password_$i"))
            )
        }
        assertEquals(30, cache.size())
        // Typed secret text MUST be scrubbed before caching
        val fetched = cache.lookup("goal_35", "com.example.app")
        assertNotNull(fetched)
        assertEquals("", fetched!!.first().text)
    }

    // ------------------------------------------------------------------
    // Gate 29: 14 Additive Wave 4.5 Diagnostics Counters & Vault UI Scroll
    // ------------------------------------------------------------------
    @Test
    fun gate29_wave45DiagnosticsCountersAndDeveloperVaultUi() {
        JarvisPipelineDiagnostics.recordLiveControlTokensStripped(3L)
        JarvisPipelineDiagnostics.recordLivePoisonedSessionRecovery()
        JarvisPipelineDiagnostics.recordLiveForeignNoiseFiltered()
        JarvisPipelineDiagnostics.recordAudioFocusBackgroundGraceFallback()
        JarvisPipelineDiagnostics.recordAudioTrackAutoRebuild()
        JarvisPipelineDiagnostics.recordLiveSilentTurnRecovery()
        JarvisPipelineDiagnostics.recordAndroidGestureScroll()
        JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
        JarvisPipelineDiagnostics.recordAndroidVisionSomFallback()
        JarvisPipelineDiagnostics.recordAndroidPostActionVerification()
        JarvisPipelineDiagnostics.recordAndroidZeroLieRetry()
        JarvisPipelineDiagnostics.recordAndroidScrollAndFindRun()
        JarvisPipelineDiagnostics.recordAndroidAutonomousGoalRun()
        JarvisPipelineDiagnostics.recordAndroidTierCConfirmBlock()

        val snap = JarvisPipelineDiagnostics.lastTurnSnapshot.value
        assertEquals(3L, snap.liveControlTokensStripped)
        assertEquals(1L, snap.livePoisonedSessionRecoveries)
        assertEquals(1L, snap.liveForeignNoiseFiltered)
        assertEquals(1L, snap.audioFocusBackgroundGraceFallbacks)
        assertEquals(1L, snap.audioTrackAutoRebuilds)
        assertEquals(1L, snap.liveSilentTurnRecoveries)
        assertEquals(1L, snap.androidGestureScrolls)
        assertEquals(1L, snap.androidUniversalGestures)
        assertEquals(1L, snap.androidVisionSomFallbacks)
        assertEquals(1L, snap.androidPostActionVerifications)
        assertEquals(1L, snap.androidZeroLieRetries)
        assertEquals(1L, snap.androidScrollAndFindRuns)
        assertEquals(1L, snap.androidAutonomousGoalsRun)
        assertEquals(1L, snap.androidTierCConfirmBlocks)

        composeRule.setContent {
            JarvisClayTheme {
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
                    lastTurnDiagnostics = snap,
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_yt_auto_ad_skip_row"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_vault_yt_auto_ad_skip_row").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_vault_yt_auto_ad_skip_row").assertIsDisplayed()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasText("Wave 4.5 Voice", substring = true))
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("CtrlStrip=3", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("TierC=1", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
