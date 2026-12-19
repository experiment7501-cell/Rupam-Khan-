package com.jarvis.assistant.youtube

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.AssistantPersonality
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
 * JARVIS V7.5 ("Sky-Mode") Wave 4 Android Verification — Gates 18–20.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rIN")
class JarvisV75YouTubeSmartEngineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
        YouTubeSmartController.resetAutoAdSkipCooldownForTesting()
        YouTubeSmartPreferences.setAutoAdSkipEnabled(context, true)
    }

    // ------------------------------------------------------------------
    // Gate 18: Query Clean, 5-Mode Intent, Brace-Balanced ytInitialData,
    // Strict 11-Char videoId, Direct Launch & Smart A11y Fallback
    // ------------------------------------------------------------------
    @Test
    fun gate18_resolver_intent_hijack_rejection_and_a11y_fallback() = runBlocking {
        assertEquals("Tum Hi Ho", YouTubeSmartResolver.cleanQuery("Jarvis please youtube pe Tum Hi Ho chalao"))
        assertEquals(YouTubeIntentMode.EXACT_VIDEO, YouTubeSmartResolver.classifyIntent("Arijit Singh Tum Hi Ho"))
        assertEquals(YouTubeIntentMode.CREATOR_LATEST, YouTubeSmartResolver.classifyIntent("MKBHD ka latest video"))
        assertEquals(YouTubeIntentMode.EXPLICIT_PLAYLIST, YouTubeSmartResolver.classifyIntent("90s Hindi playlist chalao"))
        assertEquals(YouTubeIntentMode.EXPLICIT_SHORTS, YouTubeSmartResolver.classifyIntent("coding shorts"))
        assertEquals(YouTubeIntentMode.EXPLICIT_LIVE, YouTubeSmartResolver.classifyIntent("ISRO launch live stream"))

        assertTrue(YouTubeSmartResolver.isValidVideoId("dQw4w9WgXcQ"))
        assertFalse(YouTubeSmartResolver.isValidVideoId("bad"))
        assertFalse(YouTubeSmartResolver.isValidVideoId("bad!id#1234"))

        val fakeHtml =
            """<html><script>var ytInitialData = {"contents":{"x":{"label":"{brace}","videoRenderer":{"videoId":"dQw4w9WgXcQ","title":{"runs":[{"text":"Coding Tutorial"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"dQw4w9WgXcQ","playlistId":"RDdQw4w9WgXcQ"}}}}}};</script></html>"""

        var capturedIntent: Intent? = null
        val playRes = YouTubeSmartController.playSmart(
            context = context,
            rawQuery = "Coding Tutorial",
            startTimestampSec = 75,
            fetcher = { fakeHtml },
            launcherOverride = { intent ->
                capturedIntent = intent
                true
            }
        )
        assertTrue(playRes.ok)
        assertFalse(playRes.usedFallbackA11y)
        assertEquals("dQw4w9WgXcQ", playRes.videoId)
        assertTrue(playRes.watchUrl.contains("watch?v=dQw4w9WgXcQ"))
        assertTrue(playRes.watchUrl.contains("t=75s"))
        assertFalse(playRes.watchUrl.contains("list="))
        assertEquals(Intent.ACTION_VIEW, capturedIntent?.action)
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.ytAndroidPlays >= 1L)

        // Fallback when fetch fails
        val fallbackRes = YouTubeSmartController.playSmart(
            context = context,
            rawQuery = "Lo-Fi beats",
            fetcher = { null },
            launcherOverride = { true }
        )
        assertTrue(fallbackRes.ok)
        assertTrue(fallbackRes.usedFallbackA11y)
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.ytAndroidA11yFallbacks >= 1L)
    }

    // ------------------------------------------------------------------
    // Gate 19: Multilingual Ad Skip, False-Positive Reject (Guard #2),
    // Debounced Auto-Ad-Skip (ON by default) & Extrapolated Seek
    // ------------------------------------------------------------------
    @Test
    fun gate19_ad_skip_guards_auto_toggle_and_extrapolated_seek() {
        val rejected = listOf(
            "Skip trial",
            "Skip free trial",
            "Skip survey",
            "Skip intro",
            "Skip to content",
            "Skip navigation",
            "Visit advertiser",
            "Shop now",
            "Install"
        )
        rejected.forEach { assertFalse("Should reject $it", YouTubeSmartResolver.isValidAdSkipLabel(it)) }

        listOf("Skip Ad", "Skip Ads", "Skip", "विज्ञापन छोड़ें", "বিজ্ঞাপন এড়িয়ে যান")
            .forEach { assertTrue("Should accept $it", YouTubeSmartResolver.isValidAdSkipLabel(it)) }

        assertTrue(YouTubeSmartResolver.isCountdownLabel("Skip Ad in 3"))
        assertFalse(YouTubeSmartResolver.isValidAdSkipLabel("Skip Ad in 3"))

        // Auto-Ad-Skip ON by default & 0ms early-return for unrelated packages
        assertTrue(YouTubeSmartPreferences.isAutoAdSkipEnabled(context))
        var rootFetched = false
        val skippedGame = YouTubeSmartController.handleAccessibilityEventForAutoAdSkip(
            context = context,
            packageName = "com.some.game",
            rootProvider = {
                rootFetched = true
                null
            },
            nowMs = 5000L
        )
        assertFalse(skippedGame)
        assertFalse(rootFetched)

        // Toggle OFF disables scan immediately
        YouTubeSmartPreferences.setAutoAdSkipEnabled(context, false)
        assertFalse(
            YouTubeSmartController.handleAccessibilityEventForAutoAdSkip(
                context = context,
                packageName = YouTubeSmartResolver.PKG_YOUTUBE,
                rootProvider = {
                    rootFetched = true
                    null
                },
                nowMs = 6000L
            )
        )
        assertFalse(rootFetched)

        // Live MediaSession position extrapolation (10s at 1.5x for 4s = 16s)
        val extrapolated = YouTubeSmartController.extrapolatePlaybackPositionMs(
            statePositionMs = 10_000L,
            lastPositionUpdateTimeElapsedMs = 1_000L,
            playbackSpeed = 1.5f,
            isPlaying = true,
            nowElapsedMs = 5_000L
        )
        assertEquals(16_000L, extrapolated)
    }

    // ------------------------------------------------------------------
    // Gate 20: Incognito Block, Canonical Schema, PC Routing Parser,
    // Batch 3 Negative Gate & Developer Vault Toggle / 10 Counters
    // ------------------------------------------------------------------
    @Test
    fun gate20_incognito_pc_routing_personality_and_developer_vault_ui() {
        val incState = YouTubeSmartController.extractActiveYouTubeState(
            context = context,
            windowTitleOverride = "Private Video - Incognito",
            incognitoOverride = true
        )
        assertFalse(incState.ok)
        assertEquals(ActiveYouTubeState.BLOCKED_INCOGNITO, incState.blockedReason)
        assertEquals("", incState.videoId)
        assertEquals("", incState.title)
        assertEquals("android", incState.sourceDevice)

        // Guard #3: Full PC cross-device command parser
        val playCmd = YouTubeSmartResolver.parsePcYouTubeCommand("PC pe Tum Hi Ho chalao")
        assertNotNull(playCmd)
        assertEquals("sky_youtube_play", playCmd?.rpcMethod)
        assertEquals("Tum Hi Ho", playCmd?.query)

        val adCmd = YouTubeSmartResolver.parsePcYouTubeCommand("PC pe ad skip karo")
        assertEquals("sky_youtube_control", adCmd?.rpcMethod)
        assertEquals("skip_ad", adCmd?.controlAction)

        val nextCmd = YouTubeSmartResolver.parsePcYouTubeCommand("PC pe next video")
        assertEquals("next_video", nextCmd?.controlAction)

        val seekCmd = YouTubeSmartResolver.parsePcYouTubeCommand("PC pe 15s aage")
        assertEquals("seek_forward", seekCmd?.controlAction)
        assertEquals(15.0, seekCmd?.seconds ?: 0.0, 0.01)

        assertNull(YouTubeSmartResolver.parsePcYouTubeCommand("phone pe Tum Hi Ho chalao"))

        // Tool declarations include upgraded search_youtube + control_youtube
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            webSearchEnabled = true
        )
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertTrue(names.contains("search_youtube"))
        assertTrue(names.contains("control_youtube"))

        // Developer Vault displays YouTube Auto-Ad-Skip toggle + all 10 Android Wave 4 counters
        val snap = JarvisPipelineDiagnostics.lastTurnSnapshot.value.copy(
            ytAndroidPlays = 2L,
            ytAndroidA11yFallbacks = 1L,
            ytAndroidAdSkips = 3L,
            ytAndroidAutoAdSkips = 4L,
            ytAndroidVideoSkipsNextPrev = 5L,
            ytAndroidCountdownGuards = 6L,
            ytAndroidMediaSessionSeeks = 7L,
            ytAndroidWebControlSeeks = 8L,
            ytAndroidGestureSeeks = 9L,
            ytAndroidStateExtractions = 10L
        )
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
        assertTrue(composeRule.onAllNodesWithText("Play=2 · A11y=1", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("State=10", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
