package com.jarvis.assistant.wave6a1

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import com.jarvis.assistant.automation.ActiveGoalSession
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.AndroidVisionSomEngine
import com.jarvis.assistant.automation.GestureDispatchBackend
import com.jarvis.assistant.automation.GroundedScreenSnapshot
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.PlannedAgentAction
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.automation.UniversalScreenGrounder
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.handoff.MultiScriptConfirmationMatcher
import com.jarvis.assistant.handoff.UnifiedConfirmationDecision
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController.CutoutKind
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.HumanSpokenErrorFormatter
import com.jarvis.assistant.voice.LiveVoiceArbiterState
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ModelLane
import com.jarvis.assistant.voice.VoiceOutputArbiter
import kotlinx.coroutines.runBlocking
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic offline verification suite for Wave 6A-1:
 * - Module 1: Single-Voice Authority (0 offline TTS leaks), Live resilience (post-1011 replay,
 *   2x 1011 failover, <=1.5s toolCall audio gate, realtimeInput.text).
 * - Module 2: Shared 180s 429 cooldown pinning, VisionSoM 1080px downscale & 92% black-frame
 *   detection, ProgressWatcher, ActiveGoalSession, row-level grounding, zero-hardcoding check.
 * - Module 3: All-display cutout classifier, unified OLED #000000 morphing capsule, safe window
 *   flags (FLAG_WATCH_OUTSIDE_TOUCH, NO FLAG_LAYOUT_NO_LIMITS, NO FLAG_ALT_FOCUSABLE_IM),
 *   singleLine controls, literal SDK_INT guards, flagRetrieveInteractiveWindows.
 * - Module 4: Multilingual voice confirmation ("हां कर दो", "হ্যাঁ", "haan kar do"), instant drawer
 *   clear, alreadyConfirmedToken, and safe navigation vs irreversible commit classification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class Wave6a1UniversalBrainAndIslandTest {

    @Before
    fun setUp() {
        VoiceOutputArbiter.resetForTesting()
        ModelHealthAndQuotaTracker.clearAll()
        GeminiModelResolver.clearCacheForTesting()
        ActiveGoalSession.resetForTesting()
        TaskEpochCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
    }

    @After
    fun tearDown() {
        VoiceOutputArbiter.resetForTesting()
        ModelHealthAndQuotaTracker.clearAll()
        GeminiModelResolver.clearCacheForTesting()
        ActiveGoalSession.resetForTesting()
        TaskEpochCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
    }

    private fun resolveRepoFile(relativeFromAndroid: String): File {
        val candidates = listOf(
            File(relativeFromAndroid),
            File("android/$relativeFromAndroid"),
            File("../$relativeFromAndroid")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativeFromAndroid from cwd=${File(".").absolutePath}")
    }

    // -------------------------------------------------------------------------
    // MODULE 1: Single-Voice Hard Lock + Live Resilience
    // -------------------------------------------------------------------------

    @Test
    fun module1_voiceOutputArbiterBlocksOfflineTtsAndTalkBackDuringActiveOrGraceWindow() {
        var now = 1_000_000L
        val ttsStopCount = AtomicInteger(0)
        VoiceOutputArbiter.setClockForTesting { now }
        VoiceOutputArbiter.setStopLocalTtsHook { ttsStopCount.incrementAndGet() }

        // IDLE allows offline TTS & TalkBack
        assertFalse(VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering(now))
        assertTrue(VoiceOutputArbiter.shouldAllowLocalAndroidTts(now))
        assertTrue(VoiceOutputArbiter.shouldAllowTalkBackLiveAnnouncement(now))

        // Active states strictly block local TTS & TalkBack and stop stale utterances
        listOf(
            LiveVoiceArbiterState.CONNECTING,
            LiveVoiceArbiterState.LISTENING,
            LiveVoiceArbiterState.THINKING,
            LiveVoiceArbiterState.SPEAKING,
            LiveVoiceArbiterState.TOOL_RUNNING,
            LiveVoiceArbiterState.AWAITING_CONFIRMATION
        ).forEach { st ->
            VoiceOutputArbiter.onArbiterStateForTesting(st)
            assertTrue("Expected active for $st", VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering(now))
            assertFalse("Local TTS must be blocked during $st", VoiceOutputArbiter.shouldAllowLocalAndroidTts(now))
            assertFalse("TalkBack live-region must be suppressed during $st", VoiceOutputArbiter.shouldAllowTalkBackLiveAnnouncement(now))
        }
        assertTrue("tts.stop() must have fired on Live transitions", ttsStopCount.get() >= 6)

        // 15s reconnect grace window keeps Single-Voice Hard Lock armed
        VoiceOutputArbiter.onLiveConnectionState(LiveConnectionState.RECONNECTING, userRequestedSession = true)
        assertTrue(VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering(now + 10_000L))
        assertFalse(VoiceOutputArbiter.shouldAllowLocalAndroidTts(now + 10_000L))
        assertFalse(VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering(now + 15_001L))
        assertTrue(VoiceOutputArbiter.shouldAllowLocalAndroidTts(now + 15_001L))

        // Explicit hangup clears grace immediately
        VoiceOutputArbiter.onLiveConnectionState(LiveConnectionState.RECONNECTING, userRequestedSession = true)
        VoiceOutputArbiter.onLiveSessionExplicitlyStopped()
        assertFalse(VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering(now))
        assertTrue(VoiceOutputArbiter.shouldAllowLocalAndroidTts(now))

        // Verify ViewModel removed robotic TTS leak on heartbeat and never kills active goal on cancel
        val vmSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/ui/JarvisMainViewModel.kt").readText()
        assertFalse(
            "onToolCallCancelledCallback must NOT post HardStop(tool_call_cancelled)",
            vmSrc.contains("HardStop(\"tool_call_cancelled\")")
        )
        assertTrue(vmSrc.contains("VoiceOutputArbiter.shouldAllowLocalAndroidTts()"))
        assertTrue(vmSrc.contains("liveClient.sendRealtimeText("))
    }

    @Test
    fun module1_liveClientAudioGate_pendingPromptReplay_2x1011Failover_andRealtimeText() {
        var now = 5_000L
        val dummyCb = object : GeminiLiveCallbacks {
            override fun onStateChanged(state: LiveConnectionState, detail: String) {}
            override fun onAudioOutput(pcm24kBytes: ByteArray) {}
            override fun onBargeInInterrupted() {}
            override fun onUserTranscript(text: String) {}
            override fun onAssistantTranscript(text: String, turnComplete: Boolean) {}
            override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
        }
        val client = GeminiLiveClient(callbacks = dummyCb, clockMs = { now })

        // In-flight toolCall audio gate (<= 1.5s)
        assertFalse(client.isToolAudioGateActive(now))
        client.openToolAudioGate(now)
        assertTrue(client.isToolAudioGateActive(now + 500L))
        assertTrue(client.isToolAudioGateActive(now + 1_499L))
        assertFalse("Audio gate must auto-expire at 1.5s ceiling", client.isToolAudioGateActive(now + 1_500L))
        client.closeToolAudioGate()
        assertFalse(client.isToolAudioGateActive(now))

        // 2x consecutive 1011 failover threshold
        assertFalse(client.record1011AndShouldFailover())
        assertTrue(client.record1011AndShouldFailover())
        client.resetConsecutive1011Count()
        assertFalse(client.record1011AndShouldFailover())

        // Post-1011 pending prompt replay storage
        client.setPendingUnspokenLivePrompt("Confirm unfollow?")
        assertEquals("Confirm unfollow?", client.consumePendingUnspokenLivePrompt())
        assertNull(client.consumePendingUnspokenLivePrompt())

        // realtimeInput.text wire format
        val rtPayload = GeminiLiveClient.buildRealtimeTextPayload("Kaam complete ho gaya.")
        assertEquals("Kaam complete ho gaya.", rtPayload.getJSONObject("realtimeInput").getString("text"))

        // Context compression + sessionResumption enabled in setup payload
        val setup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "test",
            functionDeclarations = JSONArray(),
            webSearchEnabled = false
        ).getJSONObject("setup")
        assertTrue(setup.has("sessionResumption"))
        assertTrue(setup.has("contextWindowCompression"))
        assertFalse("Empty tools array must never be emitted", setup.has("tools"))

        client.shutdown()
    }

    // -------------------------------------------------------------------------
    // MODULE 2: Shared 180s 429 Cooldown Pinning, VisionSoM & Zero-Hardcoding
    // -------------------------------------------------------------------------

    @Test
    fun module2_shared180s429Cooldown_visionSomDownscale92PctBlack_andActiveGoalSession() {
        val t0 = 2_000_000L
        assertEquals(180_000L, ModelHealthAndQuotaTracker.SHARED_429_COOLDOWN_PIN_MS)
        ModelHealthAndQuotaTracker.recordFailure(
            lane = ModelLane.BACKGROUND,
            failedModelId = "gemini-3.5-flash-lite",
            httpOrWsCode = 429,
            detail = "rate limited",
            nowMs = t0
        )
        assertTrue(ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes("gemini-3.5-flash-lite", t0 + 179_000L))
        assertFalse(ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes("gemini-3.5-flash-lite", t0 + 181_000L))
        assertFalse(ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes("gemini-3.7-flash", t0 + 10_000L))

        // VisionSoM downscale <= 1080px & >= 92% black-frame detection
        val big = Bitmap.createBitmap(2400, 1080, Bitmap.Config.ARGB_8888)
        val scaled = AndroidVisionSomEngine.downscaleBitmapIfNeeded(big, AndroidVisionSomEngine.MAX_BITMAP_EDGE_PX)
        assertTrue(scaled.width <= 1_080 && scaled.height <= 1_080)
        if (scaled !== big) scaled.recycle()
        big.recycle()

        val secureBlack = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        assertTrue(AndroidVisionSomEngine.isBitmapLikelyRedactedOrBlack(secureBlack))
        secureBlack.recycle()

        // ActiveGoalSession continuity
        ActiveGoalSession.update(
            goalId = "g1",
            goalText = "Open settings and check battery",
            status = "RUNNING",
            currentStep = "scrolling",
            stepsExecuted = 2
        )
        val statusAnswer = ActiveGoalSession.formatStatusAnswer()
        assertTrue(statusAnswer.contains("step 2"))
        assertTrue(statusAnswer.contains("scrolling"))

        // Verify strict zero-hardcoding inside new Wave 6A-1 production code (no "Suman" anywhere in src/main)
        val mainDir = resolveRepoFile("app/src/main/java/com/jarvis/assistant/automation")
        mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val txt = f.readText()
            assertFalse("No person-specific hardcoding allowed in ${f.name}", txt.contains("Suman", ignoreCase = true))
        }
    }

    @Test
    fun module2_rowLevelGrounding_pairsEntityWithSameRowActionButton() {
        val els = listOf(
            // Unrelated top tab header far above row
            GroundedUiElement(1, "For you", "", "TextView", "", 200, 180, 100, 140, 300, 220, true, false, false, parentNodeId = 10),
            GroundedUiElement(2, "Following", "", "TextView", "", 540, 180, 440, 140, 640, 220, true, false, false, parentNodeId = 10),
            // Target list row container (#100) containing entity text + action button
            GroundedUiElement(3, "Suman sir, For you", "", "TextView", "", 300, 620, 80, 580, 520, 660, false, false, false, parentNodeId = 100),
            GroundedUiElement(4, "Following", "", "Button", "", 860, 620, 740, 580, 980, 660, true, false, false, parentNodeId = 100),
            // Another row (#200)
            GroundedUiElement(5, "Other User", "", "TextView", "", 300, 820, 80, 780, 520, 860, false, false, false, parentNodeId = 200),
            GroundedUiElement(6, "Following", "", "Button", "", 860, 820, 740, 780, 980, 860, true, false, false, parentNodeId = 200)
        )
        val snap = GroundedScreenSnapshot(
            packageName = "com.example.social",
            widthPx = 1080,
            heightPx = 2400,
            elements = els,
            fingerprint = UniversalScreenGrounder.computeFingerprint("com.example.social", els)
        )
        val matched = snap.findActionButtonInSameRow("Suman", listOf("unfollow", "following"))
        assertNotNull(matched)
        assertEquals("Must pair with button inside SAME row, never top tab or other row", 4, matched!!.id)
    }

    // -------------------------------------------------------------------------
    // MODULE 3: All-Display Cutout Classifier & Unified OLED Dynamic Island
    // -------------------------------------------------------------------------

    @Test
    fun module3_allDisplayCutoutClassifier_andSafeWindowParamsAndNoCompose() {
        // Center punch-hole
        val punch = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true, screenWidthPx = 1080, statusBarTopInsetPx = 100,
            cutoutLeftPx = 504, cutoutTopPx = 18, cutoutRightPx = 576, cutoutBottomPx = 90,
            dp4Px = 12, dp8Px = 24, dp12Px = 36, dp34Px = 102, dp84Px = 252
        )
        assertEquals(CutoutKind.CENTER_PUNCH_HOLE, punch.cutoutKind)
        assertTrue(punch.useCutoutWrapMode)
        assertFalse(punch.topFlatBezelMerge)
        assertTrue("Expanded must always be wider than compact", punch.expandedTargetWidthPx > punch.compactTargetWidthPx)

        // Waterdrop / teardrop notch (top <= 2dp)
        val drop = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true, screenWidthPx = 1080, statusBarTopInsetPx = 90,
            cutoutLeftPx = 460, cutoutTopPx = 0, cutoutRightPx = 620, cutoutBottomPx = 88,
            dp4Px = 12, dp8Px = 24, dp12Px = 36, dp34Px = 102, dp84Px = 252
        )
        assertEquals(CutoutKind.WATERDROP_OR_TEARDROP_NOTCH, drop.cutoutKind)
        assertEquals(0, drop.yOffsetPx)
        assertTrue(drop.topFlatBezelMerge)

        // Wide pill notch (> 48dp)
        val wide = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true, screenWidthPx = 1080, statusBarTopInsetPx = 110,
            cutoutLeftPx = 360, cutoutTopPx = 18, cutoutRightPx = 720, cutoutBottomPx = 90,
            dp4Px = 12, dp8Px = 24, dp12Px = 36, dp34Px = 102, dp84Px = 252
        )
        assertEquals(CutoutKind.WIDE_PILL_NOTCH, wide.cutoutKind)

        // Corner cutout
        val corner = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true, screenWidthPx = 1080, statusBarTopInsetPx = 100,
            cutoutLeftPx = 24, cutoutTopPx = 18, cutoutRightPx = 96, cutoutBottomPx = 90,
            dp4Px = 12, dp8Px = 24, dp12Px = 36, dp34Px = 102, dp84Px = 252
        )
        assertEquals(CutoutKind.CORNER_CUTOUT, corner.cutoutKind)
        assertFalse(corner.useCutoutWrapMode)
        assertEquals(0, corner.centerSpacerWidthPx)

        // No cutout
        val none = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true, screenWidthPx = 1080, statusBarTopInsetPx = 72,
            cutoutLeftPx = null, cutoutTopPx = null, cutoutRightPx = null, cutoutBottomPx = null,
            dp4Px = 12, dp8Px = 24, dp12Px = 36, dp34Px = 102, dp84Px = 252
        )
        assertEquals(CutoutKind.NO_CUTOUT, none.cutoutKind)
        assertFalse(none.useCutoutWrapMode)

        // Window flags safety check
        val params = SystemOverlayMicroPillController.buildLayoutParams(punch)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
        assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        @Suppress("DEPRECATION")
        assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)

        // Source contract checks: pure OLED #000000, singleLine buttons, LiveWaveformView, literal SDK_INT guards
        val ctrlSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/overlay/SystemOverlayMicroPillController.kt").readText()
        assertTrue(ctrlSrc.contains("#000000"))
        assertTrue(ctrlSrc.contains("isSingleLine = true"))
        assertTrue(ctrlSrc.contains("LiveWaveformView"))
        assertTrue(ctrlSrc.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)"))
        assertTrue(ctrlSrc.contains("else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)"))
        assertTrue(ctrlSrc.contains("ACTION_OUTSIDE"))
        assertFalse(ctrlSrc.contains("ComposeView"))
        assertTrue(resolveRepoFile("app/src/main/res/xml/jarvis_accessibility_config.xml").readText().contains("flagRetrieveInteractiveWindows"))
    }

    // -------------------------------------------------------------------------
    // MODULE 4: Multilingual Voice Confirmation & Safe Navigation vs Tier-C
    // -------------------------------------------------------------------------

    @Test
    fun module4_multilingualVoiceConfirm_instantClear_andFalseTierCFix() = runBlocking {
        // Real-device regression strings (kept strictly inside src/test/**!)
        val agent = AndroidAutonomousAgent()
        assertFalse(
            "Numeric counter row must be SAFE navigation",
            agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "60following, Add to story"))
        )
        assertFalse(
            "Profile/tab composite row must be SAFE navigation",
            agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Suman sir, For you"))
        )
        assertFalse(
            "Action rationale containing unfollow must NOT falsely trigger Tier-C on a Search button",
            agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Search", rationale = "search to unfollow"))
        )
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Unfollow")))
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Install")))
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Delete")))
        // One-shot alreadyConfirmedToken bypasses Tier-C re-trigger
        assertFalse(
            agent.isTierCRiskyAction(
                action = PlannedAgentAction("tap_element", targetText = "Unfollow"),
                alreadyConfirmedToken = "tok_123"
            )
        )

        // Prompt sanitizer strips noisy secondary suffixes
        assertEquals("Suman sir", AndroidAutonomousAgent.sanitizeConfirmationTargetLabel("Suman sir, For you"))
        assertEquals("Unfollow", AndroidAutonomousAgent.sanitizeConfirmationTargetLabel("Unfollow, 60following, Add to story"))

        // Multilingual approval/rejection matching (including Devanagari "हां कर दो")
        listOf("हां कर दो", "हाँ कर दो", "हां", "haan kar do", "হ্যাঁ", "করে দাও", "allow", "confirm").forEach { phrase ->
            assertEquals("Expected APPROVE for '$phrase'", UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify(phrase))
            assertTrue("Expected affirmative for '$phrase'", HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation(phrase))
        }
        listOf("नहीं", "रुको", "कैंसिल", "না", "cancel", "stop").forEach { phrase ->
            assertEquals("Expected DENY for '$phrase'", UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify(phrase))
            assertTrue("Expected negative for '$phrase'", HumanSpokenErrorFormatter.isNegativeVoiceConfirmation(phrase))
        }

        // End-to-end voice confirmation clears pending drawer & verifies post-action screen change
        var screenToggle = false
        val fakeBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = true
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = true
            override fun performGlobal(globalAction: Int) = true
            override fun clearAndSetText(targetText: String, newText: String) = true
            override fun semanticClickElement(target: GroundedUiElement, screenWidth: Int, screenHeight: Int): Boolean {
                screenToggle = true
                return true
            }
            override fun captureSnapshot(): GroundedScreenSnapshot {
                val lbl = if (screenToggle) "Follow" else "Unfollow"
                val els = listOf(GroundedUiElement(1, lbl, "", "Button", "", 500, 500, 400, 460, 600, 540, true, false, false))
                return GroundedScreenSnapshot(
                    packageName = "com.example.social",
                    widthPx = 1080,
                    heightPx = 2400,
                    elements = els,
                    fingerprint = UniversalScreenGrounder.computeFingerprint("com.example.social", els)
                )
            }
            override fun launchIntent(intent: android.content.Intent) = true
        }

        val testAgent = AndroidAutonomousAgent(
            backend = fakeBackend,
            planner = object : com.jarvis.assistant.automation.AgentActionPlanner {
                override suspend fun planNextAction(goal: String, screen: GroundedScreenSnapshot, history: List<String>, apiKey: String) =
                    PlannedAgentAction("tap_element", targetId = 1, targetText = "Unfollow")
            }
        )
        val first = testAgent.runGoal("Unfollow user", expectedPackage = "com.example.social")
        assertEquals("AWAITING_CONFIRMATION", first.status)
        assertNotNull(testAgent.currentPendingConfirmation())
        assertTrue(VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering())

        val resolved = testAgent.resolvePendingConfirmationByVoice("हां कर दो")
        assertNotNull(resolved)
        assertEquals("COMPLETED", resolved!!.status)
        assertTrue(resolved.ok)
        assertNull("Confirmation must be cleared immediately after voice approval", testAgent.currentPendingConfirmation())
        assertNull("Island confirmation prompt must be cleared immediately", SystemOverlayMicroPillController.currentState().pendingConfirmationPrompt)
    }
}
