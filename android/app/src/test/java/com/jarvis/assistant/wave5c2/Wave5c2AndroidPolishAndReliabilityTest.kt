package com.jarvis.assistant.wave5c2

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.R
import com.jarvis.assistant.automation.AndroidVisionSomEngine
import com.jarvis.assistant.automation.DynamicDeviceDirectory
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisWhiteLabelFormatter
import com.jarvis.assistant.handoff.OneSoulHandoffRuntime
import com.jarvis.assistant.handoff.OneSoulWireTypes
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.CreatorAttributionGuard
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisBrainSurface
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.UnifiedSoulStatePayload
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.components.JovinMicroPill
import com.jarvis.assistant.ui.components.formatCompactAudioBadge
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.EyesFreeCue
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.voice.AssistantAudioFocusController
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.BluetoothAudioRouter
import com.jarvis.assistant.voice.DiscoveredGeminiModel
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.HumanSpokenErrorFormatter
import com.jarvis.assistant.voice.JovinVoiceInteractionSession
import com.jarvis.assistant.voice.OfflineEyesFreeTts
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic Offline Verification Suite for Wave 5C-2:
 * Covers all 9 modules plus the 4 mandatory real-world & premium UI micro-guards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class Wave5c2AndroidPolishAndReliabilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        GeminiModelResolver.clearCacheForTesting()
    }

    @After
    fun tearDown() {
        GeminiModelResolver.clearCacheForTesting()
    }

    // -------------------------------------------------------------------------
    // MODULE 1: Audio Routing, Earpiece Block, Focus Ordering & Eyes-Free Cues
    // -------------------------------------------------------------------------

    @Test
    fun module1_audioPriorityEarpieceBlockFocusOrderingAndOfflineTts() {
        // Earpiece permanently blocked in favor of Option B speaker when no headset attached
        assertTrue(BluetoothAudioRouter.isEarpieceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertFalse(BluetoothAudioRouter.isEarpieceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(
            BluetoothAudioRouter.shouldReapplySpeakerOnEarpieceRevert(
                newDeviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                hasHeadsetConnected = false,
                hardwareCallAecEnabled = true,
                retryCount = 0
            )
        )
        assertFalse(
            BluetoothAudioRouter.shouldReapplySpeakerOnEarpieceRevert(
                newDeviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                hasHeadsetConnected = true,
                hardwareCallAecEnabled = true,
                retryCount = 0
            )
        )
        assertFalse(
            BluetoothAudioRouter.shouldReapplySpeakerOnEarpieceRevert(
                newDeviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                hasHeadsetConnected = false,
                hardwareCallAecEnabled = true,
                retryCount = BluetoothAudioRouter.MAX_EARPIECE_REVERT_RETRIES
            )
        )
        assertEquals(300L, BluetoothAudioRouter.SPEAKER_CONFIRM_TIMEOUT_MS)

        // Android 15+ AudioFocus ordering gate
        assertFalse(
            AssistantAudioFocusController.isFocusRequestEligibleOnAndroid15Plus(
                fgsRunning = false,
                appInForeground = false
            )
        )
        assertTrue(
            AssistantAudioFocusController.isFocusRequestEligibleOnAndroid15Plus(
                fgsRunning = true,
                appInForeground = false
            )
        )
        assertTrue(
            AssistantAudioFocusController.isFocusRequestEligibleOnAndroid15Plus(
                fgsRunning = false,
                appInForeground = true
            )
        )

        // Eyes-free haptic cues & Offline TTS silent-mode guard
        assertEquals(HapticStyle.LIGHT, JarvisHaptics.styleForEyesFreeCue(EyesFreeCue.LISTENING_READY))
        assertEquals(HapticStyle.SUCCESS, JarvisHaptics.styleForEyesFreeCue(EyesFreeCue.ACTION_CONFIRMED))
        assertEquals(HapticStyle.ERROR, JarvisHaptics.styleForEyesFreeCue(EyesFreeCue.ERROR_OR_SAFETY_PAUSE))
        assertTrue(OfflineEyesFreeTts.isAllowedInRingerMode(AudioManager.RINGER_MODE_NORMAL))
        assertFalse(OfflineEyesFreeTts.isAllowedInRingerMode(AudioManager.RINGER_MODE_VIBRATE))
        assertFalse(OfflineEyesFreeTts.isAllowedInRingerMode(AudioManager.RINGER_MODE_SILENT))
    }

    // -------------------------------------------------------------------------
    // MODULE 2: Model-Gated Affective=ON, Patient VAD, Progress Heartbeat
    // -------------------------------------------------------------------------

    @Test
    fun module2_affectiveGatingVadDefaultsAndProgressHeartbeat() {
        assertTrue(GeminiLiveClient.isAffectiveDialogSupportedModel("gemini-2.5-flash-native-audio-preview-12-2025"))
        assertTrue(GeminiLiveClient.isAffectiveDialogSupportedModel("models/gemini-2.5-flash-native-audio-latest"))
        assertFalse(GeminiLiveClient.isAffectiveDialogSupportedModel("gemini-live-1"))
        assertFalse(GeminiLiveClient.isAffectiveDialogSupportedModel("gemini-4-live"))
        assertFalse(GeminiLiveClient.isAffectiveDialogSupportedModel("gemini-3.8-live"))
        assertFalse(GeminiLiveClient.isAffectiveDialogSupportedModel("gemini-3.1-flash-live-preview"))

        // Affective sent ONLY on supported 2.5 native-audio models
        val payload25 = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "hello",
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            enableAffectiveDialog = true
        )
        assertTrue(
            payload25.getJSONObject("setup")
                .getJSONObject("generationConfig")
                .optBoolean("enableAffectiveDialog", false)
        )
        listOf("gemini-live-1", "gemini-4-live", "gemini-3.8-live", "gemini-3.1-flash-live-preview").forEach { m ->
            val payload = GeminiLiveClient.buildSetupPayload(
                systemInstruction = "hello",
                modelId = m,
                enableAffectiveDialog = true
            )
            assertFalse(
                "enableAffectiveDialog must be omitted on $m",
                payload.getJSONObject("setup").getJSONObject("generationConfig").has("enableAffectiveDialog")
            )
            assertFalse(
                "proactiveAudio must never be sent false on $m",
                payload.getJSONObject("setup").has("proactiveAudio")
            )
        }

        // Patient elderly-safe VAD defaults
        assertEquals(300, GeminiLiveClient.DEFAULT_PREFIX_PADDING_MS)
        assertEquals(1_100, GeminiLiveClient.DEFAULT_SILENCE_DURATION_MS)
        assertEquals(2_500L, GeminiLiveClient.TOOL_PROGRESS_HEARTBEAT_MS)
        assertTrue(GeminiLiveClient.isAffectiveDialogUserEnabled(context))

        // Spoken progress phrases are concise & plain human language
        val mapsPhrase = GeminiLiveClient.resolveToolProgressPhrase("navigate_maps", AssistantLanguage.HINGLISH)
        assertTrue(mapsPhrase.isNotBlank() && !mapsPhrase.contains("HTTP"))
        val screenPhrase = GeminiLiveClient.resolveToolProgressPhrase("describe_screen", AssistantLanguage.ENGLISH)
        assertTrue(screenPhrase.isNotBlank())

        // Live task epoch flag
        assertFalse(TaskEpochCoordinator.hasActiveGoal())
    }

    // -------------------------------------------------------------------------
    // MODULE 3: Dynamic Model Resolver, 24h 404 Quarantine, Grounding Guard
    // -------------------------------------------------------------------------

    @Test
    fun module3_deadModelExclusionQuarantineGroundingGuardAndPlainErrors() {
        listOf(
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-4-argon",
            "gemini-4-helium"
        ).forEach { dead ->
            assertTrue("Expected dead/invalid excluded: $dead", GeminiModelResolver.isDeadChatRestModelExact(dead))
        }

        val ranked = GeminiModelResolver.rankChatModels(
            listOf(
                DiscoveredGeminiModel("models/gemini-3.1-flash-lite", "3.1 Lite", setOf("generateContent"), setOf("v1beta")),
                DiscoveredGeminiModel("models/gemini-3.5-flash-lite", "3.5 Lite", setOf("generateContent"), setOf("v1beta")),
                DiscoveredGeminiModel("models/gemini-helium", "Helium", setOf("generateContent"), setOf("v1beta")),
                DiscoveredGeminiModel("models/gemini-4-helium", "Invalid Helium", setOf("generateContent"), setOf("v1beta")),
                DiscoveredGeminiModel("models/gemini-2.5-flash-lite", "Dead Lite", setOf("generateContent"), setOf("v1beta"))
            )
        )
        assertEquals("gemini-helium", ranked.first())
        assertTrue(ranked.indexOf("gemini-3.5-flash-lite") < ranked.indexOf("gemini-3.1-flash-lite"))
        assertFalse(ranked.contains("gemini-4-helium"))
        assertFalse(ranked.contains("gemini-2.5-flash-lite"))

        // 24-hour 404 quarantine persisted per key fingerprint
        val now = 1_800_000_000_000L
        GeminiModelResolver.quarantine404Model("gemini-3.8-flash", "fp_test", nowMs = now)
        assertTrue(GeminiModelResolver.isQuarantined404("gemini-3.8-flash", "fp_test", nowMs = now + 60_000L))
        assertFalse(
            GeminiModelResolver.isQuarantined404(
                "gemini-3.8-flash",
                "fp_test",
                nowMs = now + GeminiModelResolver.QUARANTINE_404_TTL_MS + 1_000L
            )
        )

        // Free-Tier Google Search Grounding rejection cache
        val key = "AIzaSyWave5c2TestKey1234"
        assertFalse(GeminiModelResolver.isGroundingUnavailable(key, "gemini-helium"))
        GeminiModelResolver.markGroundingUnavailable(key, "gemini-helium")
        assertTrue(GeminiModelResolver.isGroundingUnavailable(key, "gemini-helium"))

        // Zero-jargon plain-language error translator
        listOf("HTTP 429", "HTTP 404 NOT_FOUND", "BAL_BLOCK", "LOCK_SCREEN").forEach { raw ->
            val msg = HumanSpokenErrorFormatter.toPlainSpokenMessage(raw, "hinglish")
            assertTrue(msg.isNotBlank())
            assertFalse("Must never recite HTTP code: $msg", msg.contains("429") || msg.contains("404"))
            assertFalse("Must never recite BAL_BLOCK: $msg", msg.contains("BAL_BLOCK"))
        }
    }

    // -------------------------------------------------------------------------
    // MODULE 4: VisionSoM Throttle, Redacted Black Frame & describe_screen Tool
    // -------------------------------------------------------------------------

    @Test
    fun module4_visionSomSecurityGuardsLaunchTimeoutAndDescribeScreenTool() {
        assertEquals(1_100L, AndroidVisionSomEngine.MIN_THROTTLE_MS)
        assertEquals(3_000L, DynamicDeviceDirectory.DEFAULT_LAUNCH_VERIFY_TIMEOUT_MS)

        val blackBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
        }
        assertTrue(AndroidVisionSomEngine.isBitmapLikelyRedactedOrBlack(blackBmp))
        blackBmp.recycle()

        val normalBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            setPixel(10, 10, Color.BLUE)
            setPixel(30, 30, Color.RED)
        }
        assertFalse(AndroidVisionSomEngine.isBitmapLikelyRedactedOrBlack(normalBmp))
        normalBmp.recycle()

        val otpHint = listOf(
            GroundedUiElement(1, "Enter UPI PIN / OTP", "", "EditText", "", 100, 100, 0, 0, 200, 200, true, false, false)
        )
        assertTrue(AndroidVisionSomEngine.hasSensitiveOrPasswordHints(otpHint))

        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = false,
            webSearchEnabled = false
        )
        val toolNames = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertTrue("describe_screen must be registered in tool declarations", "describe_screen" in toolNames)
    }

    // -------------------------------------------------------------------------
    // MODULE 5: Android 17 Safe Power-Button Assistant Launcher
    // -------------------------------------------------------------------------

    @Test
    fun module5_voiceInteractionLauncherUsesStartAssistantActivity() {
        var assistantLaunched = false
        var hideScheduled = false
        val ok = JovinVoiceInteractionSession.launchAssistantUiSafely(
            intent = Intent(Intent.ACTION_ASSIST),
            startAssistant = { assistantLaunched = true },
            scheduleDelayedHide = { delayMs -> hideScheduled = delayMs == JovinVoiceInteractionSession.HANDOFF_HIDE_DELAY_MS }
        )
        assertTrue(ok)
        assertTrue(assistantLaunched)
        assertTrue(hideScheduled)
    }

    // -------------------------------------------------------------------------
    // MODULE 6, 7 & 8: Micro-Pill, Dev Vault Cleanup, 2-Way PC Sync & Rebrand
    // -------------------------------------------------------------------------

    @Test
    fun modules6To8_microPillDevVaultRebrandCreatorSeparationAndTwoWayPcSync() {
        // Human-visible app name is Jovin
        assertEquals("Jovin", context.getString(R.string.app_name))

        // Creator = Rupam Khan, User = dynamic (default Sir)
        val soulPrompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(userName = "", surface = JarvisBrainSurface.LIVE_VOICE)
        )
        assertTrue(soulPrompt.contains("Jovin"))
        assertTrue(soulPrompt.contains("creator: Rupam Khan"))
        assertTrue(soulPrompt.contains("Sir"))

        val creatorCheck = CreatorAttributionGuard.guardOutgoingReply(
            userText = "Who created you?",
            candidateReply = "I am an AI model built by Google.",
            companionName = "Jovin",
            creatorName = "Rupam Khan"
        )
        assertTrue(creatorCheck.rewritten)
        assertTrue(creatorCheck.finalText.contains("Jovin"))
        assertTrue(creatorCheck.finalText.contains("Rupam Khan"))

        // Compact audio badge formatting
        assertEquals("Speaker", formatCompactAudioBadge("BUILTIN_SPEAKER"))
        assertEquals("Speaker AEC", formatCompactAudioBadge("CALL_AEC_SPEAKER"))
        assertEquals("BLE", formatCompactAudioBadge("BLE_HEADSET"))
        assertEquals("SCO", formatCompactAudioBadge("BLUETOOTH_SCO"))
        assertEquals("Wired", formatCompactAudioBadge("WIRED_HEADSET"))

        // 2-way PC sync payload emits user profile & cancel callback fires cleanly
        val handoff = OneSoulHandoffRuntime.getInstance(context)
        handoff.userProfileProvider = { "Anita" to "Ma'am" }
        var cancelReason = ""
        handoff.onRemoteKillOrCancelCallback = { cancelReason = it }
        val payload = handoff.buildCanonicalOneSoulPayload()
        assertEquals("Anita", payload.optString("user_name"))
        assertEquals("Ma'am", payload.optString("user_honorific"))
        handoff.handleInboundEnvelope(
            JSONObject()
                .put("type", OneSoulWireTypes.KILL_SWITCH_TRIGGERED)
                .put("reason", "double_esc_pc")
        )
        assertTrue(cancelReason.isNotBlank())

        // Developer Vault retains YouTube Auto-Ad-Skip, adds Affective toggle, removes dead V7.5 / Bond / Neuro clutter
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
                    live5sTestCountdownSec = 0,
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_yt_auto_ad_skip_row"))
        composeRule.onNodeWithTag("dev_vault_yt_auto_ad_skip_row").assertIsDisplayed()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_affective_dialog_row"))
        composeRule.onNodeWithTag("dev_vault_affective_dialog_row").assertIsDisplayed()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_pc_powershell_command"))
        composeRule.onNodeWithTag("dev_vault_pc_scan_qr_button").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("V7.5 Sky-Mode 7-Subsystem Health Check", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeRule.onAllNodesWithText("4-Axis Neuro", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeRule.onAllNodesWithText("Bond=", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        // White-label check: zero Tailscale
        assertTrue(
            composeRule.onAllNodesWithText("Tailscale", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertFalse(JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("gemini")?.contains("JARVIS") == true)
    }

    // -------------------------------------------------------------------------
    // ITEM 7: Universal Agent Precision, IME, Steering, 4-Way Recovery & Safeguards
    // -------------------------------------------------------------------------

    @Test
    fun item7_manifestQueries_setAlarmPermission_balOptions_andThemeSystemDefault() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("com.android.alarm.permission.SET_ALARM"))
        assertTrue(manifest.contains("android.intent.action.DIAL"))
        assertTrue(manifest.contains("android:scheme=\"tel\""))
        assertTrue(manifest.contains("android:scheme=\"smsto\""))
        assertTrue(manifest.contains("android:scheme=\"mailto\""))
        assertTrue(manifest.contains("android.intent.action.INSERT"))
        assertTrue(manifest.contains("vnd.android.cursor.dir/event"))
        assertTrue(manifest.contains("android.media.action.MEDIA_PLAY_FROM_SEARCH"))
        assertTrue(manifest.contains("android.intent.action.SET_ALARM"))
        assertTrue(manifest.contains("android.intent.action.SET_TIMER"))

        // Auto System Light/Dark Theme default
        assertEquals(
            com.jarvis.assistant.data.JarvisThemeMode.SYSTEM,
            com.jarvis.assistant.data.JarvisSettings().themeMode
        )

        // Strict app-match confidence gate prevents random fuzzy collisions
        assertTrue(DynamicDeviceDirectory.MIN_APP_MATCH_SCORE >= 660)
        assertTrue(DynamicDeviceDirectory.AMBIGUITY_SCORE_MARGIN >= 90)

        // 2027 Live failover successors registered & omit enableAffectiveDialog
        val liveFallback = GeminiModelResolver.fallbackLiveCandidatesForInit().map { it.modelId }
        assertTrue(liveFallback.any { it.contains("gemini-live-1") })
        assertTrue(liveFallback.any { it.contains("gemini-4-live") })
        assertTrue(liveFallback.any { it.contains("gemini-3.8-live") })

        // Live native Google Search grounding enabled in Live setup payload
        val liveSetup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "test",
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            webSearchEnabled = true
        )
        assertTrue(liveSetup.getJSONObject("setup").toString().contains("googleSearch"))

        // BAL options safe on both background (false) and visible foreground (true)
        val bgOpts = DynamicDeviceDirectory.createBalSafeActivityOptions(isForegroundVisible = false)
        val fgOpts = DynamicDeviceDirectory.createBalSafeActivityOptions(isForegroundVisible = true)
        assertTrue(bgOpts != null && fgOpts != null)
    }

    @Test
    fun item7_precisionScreen_giantBackdrop_imeThreshold_timestamps_andScrollContainer() {
        val w = 1080
        val h = 2400
        // Giant backdrop (>85% screen area) rejected during clickable ancestor walk
        val backdrop = com.jarvis.assistant.automation.ObservedNode(
            nodeId = 1, windowId = 1, packageName = "app.test", className = "FrameLayout",
            semanticRole = "FrameLayout", rawText = "", isShowingHintText = false, contentDesc = "",
            hintText = "", viewId = "backdrop", bounds = com.jarvis.assistant.automation.ScreenRect(0, 0, w, h),
            clickable = true, editable = false, scrollable = false, checked = false, selected = false,
            enabled = true, focused = false, isPassword = false, parentNodeId = -1
        )
        val innerText = backdrop.copy(
            nodeId = 2, className = "TextView", rawText = "Pay", clickable = false,
            bounds = com.jarvis.assistant.automation.ScreenRect(100, 100, 300, 200), parentNodeId = 1
        )
        assertTrue(com.jarvis.assistant.automation.AndroidOodaRuntime.isGiantBackdropContainer(backdrop.bounds, w, h))
        assertEquals(
            null,
            com.jarvis.assistant.automation.AndroidOodaRuntime.findClickableAncestor(innerText, listOf(backdrop, innerText), w, h)
        )

        // Genuine IME window visibility threshold rejects thin 48px nav bars
        assertFalse(
            com.jarvis.assistant.automation.AndroidOodaRuntime.isGenuineImeWindowVisible(
                com.jarvis.assistant.automation.ScreenRect(0, 2352, w, 2400), h
            )
        )
        assertTrue(
            com.jarvis.assistant.automation.AndroidOodaRuntime.isGenuineImeWindowVisible(
                com.jarvis.assistant.automation.ScreenRect(0, 1500, w, 2400), h
            )
        )

        // Volatile timestamps stripped so video timers don't fake UI change
        assertEquals(
            com.jarvis.assistant.automation.AndroidOodaRuntime.stripVolatileTimestamps("Video 0:01 playing"),
            com.jarvis.assistant.automation.AndroidOodaRuntime.stripVolatileTimestamps("Video 0:02 playing")
        )

        // Scrollable container selection prefers ACTION_SCROLL_FORWARD-capable largest container
        val fakeScroll = backdrop.copy(
            nodeId = 10, className = "RecyclerView", scrollable = true, supportsScrollForward = false,
            bounds = com.jarvis.assistant.automation.ScreenRect(0, 200, 1080, 2200)
        )
        val realScroll = backdrop.copy(
            nodeId = 11, className = "RecyclerView", scrollable = true, supportsScrollForward = true,
            bounds = com.jarvis.assistant.automation.ScreenRect(0, 400, 1080, 2000)
        )
        val chosen = com.jarvis.assistant.automation.AndroidOodaRuntime.selectBestScrollableContainer(
            nodes = listOf(fakeScroll, realScroll), direction = "down", requireActionSupport = true
        )
        assertEquals(11, chosen?.nodeId)
    }

    @Test
    fun item7_liveSteering_confirmationPrecedence_callLockHalt_slotFill_andPreCommit() = kotlinx.coroutines.runBlocking {
        com.jarvis.assistant.automation.AgentSteeringMailbox.clear()

        // Confirmation precedence: "haan kar do" approves, "nahi, bike karo" denies & course-corrects
        assertEquals(
            com.jarvis.assistant.automation.SteeringUtteranceResult.ApprovePending,
            com.jarvis.assistant.automation.AgentSteeringMailbox.classifyAndRoute("haan kar do", confirmationPending = true)
        )
        val pivot = com.jarvis.assistant.automation.AgentSteeringMailbox.classifyAndRoute(
            "nahi, bike karo", confirmationPending = true, enqueueIfSteering = false
        )
        assertTrue(pivot is com.jarvis.assistant.automation.SteeringUtteranceResult.DenyAndCourseCorrect)
        assertEquals("bike karo", (pivot as com.jarvis.assistant.automation.SteeringUtteranceResult.DenyAndCourseCorrect).correction)

        // Hard stop / Switch goal outside confirmation
        val stopRes = com.jarvis.assistant.automation.AgentSteeringMailbox.classifyAndRoute(
            "ruko", confirmationPending = false, enqueueIfSteering = false
        )
        assertTrue(stopRes is com.jarvis.assistant.automation.SteeringUtteranceResult.Enqueued)
        assertTrue((stopRes as com.jarvis.assistant.automation.SteeringUtteranceResult.Enqueued).directive is com.jarvis.assistant.automation.SteeringDirective.HardStop)

        // Slot-filling asks 1 crisp question on underspecified ride request
        val slotQ = com.jarvis.assistant.automation.AndroidOodaRuntime.evaluateSlotFillingRequirement("Uber ride book karo")
        assertTrue(slotQ != null && slotQ.contains("Bike", ignoreCase = true))

        // Pre-commit voice confirmation extracts actual on-screen fare
        val preCommit = com.jarvis.assistant.automation.AndroidOodaRuntime.buildPreCommitVoiceConfirmation(
            actionLabel = "Book Auto",
            screenElements = listOf(
                GroundedUiElement(1, "Auto ₹145", "", "TextView", "", 100, 100, 0, 0, 200, 200, true, false, false)
            )
        )
        assertTrue(preCommit.contains("₹145"))
        assertTrue(preCommit.contains("Book Auto"))

        // Real-life Call / Lock-screen halt stops runGoal immediately
        val dummyBackend = object : com.jarvis.assistant.automation.GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = true
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = true
            override fun performGlobal(globalAction: Int) = true
            override fun clearAndSetText(targetText: String, newText: String) = true
            override fun captureSnapshot() = com.jarvis.assistant.automation.GroundedScreenSnapshot(
                packageName = "com.example.app", widthPx = 1080, heightPx = 2400, elements = emptyList(),
                fingerprint = com.jarvis.assistant.automation.UniversalScreenGrounder.computeFingerprint("com.example.app", emptyList())
            )
            override fun launchIntent(intent: Intent) = true
        }
        val lockedAgent = com.jarvis.assistant.automation.AndroidAutonomousAgent(
            backend = dummyBackend,
            isCallOrLockActive = { true }
        )
        val halted = lockedAgent.runGoal("Scroll down", expectedPackage = "com.example.app")
        assertEquals("PAUSED_CALL_OR_LOCK", halted.status)
        assertFalse(halted.ok)

        // VisionSoM physical pixel bounds field preserved
        val somTarget = com.jarvis.assistant.automation.VisionSomTapTarget(
            ok = true, pxX = 512, pxY = 1234, hasExactPixelBounds = true
        )
        assertEquals(512, somTarget.pxX)
        assertEquals(1234, somTarget.pxY)
        assertTrue(somTarget.hasExactPixelBounds)

        // Drift detection & step budget
        assertTrue(com.jarvis.assistant.automation.AndroidOodaRuntime.detectOffTaskDrift("com.target.app", "com.android.vending"))
        assertFalse(com.jarvis.assistant.automation.AndroidOodaRuntime.detectOffTaskDrift("com.target.app", "com.target.app"))
        assertEquals(12, com.jarvis.assistant.automation.AndroidAutonomousAgent.MAX_GOAL_STEPS)
        assertEquals(60_000L, com.jarvis.assistant.automation.AndroidAutonomousAgent.ACTIVE_TIMEOUT_MS)

        // Tier-1 OS intents carry FLAG_ACTIVITY_NEW_TASK
        val capturedIntents = mutableListOf<Intent>()
        val intentBackend = object : com.jarvis.assistant.automation.GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = true
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = true
            override fun performGlobal(globalAction: Int) = true
            override fun clearAndSetText(targetText: String, newText: String) = true
            override fun captureSnapshot() = dummyBackend.captureSnapshot()
            override fun launchIntent(intent: Intent): Boolean {
                capturedIntents.add(intent)
                return true
            }
        }
        val ge = com.jarvis.assistant.automation.UniversalGestureEngine(backend = intentBackend, settleDelayMs = 0L)
        assertTrue(ge.tryTier0DirectIntent("set timer for 5 minutes")?.ok == true)
        assertTrue(ge.tryTier0DirectIntent("dial 9876543210")?.ok == true)
        assertTrue(capturedIntents.all { (it.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0 })
        com.jarvis.assistant.automation.AgentSteeringMailbox.clear()
    }
}
