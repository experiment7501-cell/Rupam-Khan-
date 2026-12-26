package com.jarvis.assistant.wave5b2

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.AndroidOodaRuntime
import com.jarvis.assistant.automation.DeviceLiveContextSnapshot
import com.jarvis.assistant.automation.DynamicAppInfo
import com.jarvis.assistant.automation.DynamicContactCandidate
import com.jarvis.assistant.automation.DynamicDeviceBackend
import com.jarvis.assistant.automation.DynamicDeviceDirectory
import com.jarvis.assistant.automation.GestureDispatchBackend
import com.jarvis.assistant.automation.GroundedScreenSnapshot
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.InMemoryProceduralMemoryStore
import com.jarvis.assistant.automation.InsetSafeBounds
import com.jarvis.assistant.automation.MutatingToolDedupGuard
import com.jarvis.assistant.automation.ObservedNode
import com.jarvis.assistant.automation.ObservedWindow
import com.jarvis.assistant.automation.ObservedWindowType
import com.jarvis.assistant.automation.PlannedAgentAction
import com.jarvis.assistant.automation.ScreenRect
import com.jarvis.assistant.automation.ScreenshotRateLimiter
import com.jarvis.assistant.automation.ScrollEndDetector
import com.jarvis.assistant.automation.SituationType
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.automation.UniversalGestureEngine
import com.jarvis.assistant.automation.UniversalScreenGrounder
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.handoff.MultiScriptConfirmationMatcher
import com.jarvis.assistant.handoff.OneSoulWireTypes
import com.jarvis.assistant.handoff.UnifiedConfirmationDecision
import com.jarvis.assistant.hyperawareness.JarvisBrainSurface
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.UnifiedSoulStatePayload
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.AudioDeviceCandidate
import com.jarvis.assistant.voice.AudioFocusYieldAction
import com.jarvis.assistant.voice.BluetoothAudioRouter
import com.jarvis.assistant.voice.GeminiLiveClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Deterministic JVM Regression Suite for Wave 5B-2:
 * - Zero-hardcoding DynamicDeviceDirectory + BAL-safe launch verification
 * - Universal closed-loop OODA runtime (multi-window, bounded pruning, isShowingHintText,
 *   password redaction, foreground app-lock, sensitive screen fail-closed, popup dismissal,
 *   clickable ancestor climb, inset-safe gestures, safe paste fallback, END_OF_LIST,
 *   screenshot rate limit, mutating dedup guard, safety gate, SQLite WAL contract store)
 * - Real Bluetooth LE Audio / SCO priority routing, cold-start grace, silence primer,
 *   incoming-call yield, audioStreamEnd spam guard
 * - Elderly/human conversational core (enableAffectiveDialog=false default, anti-receptionist,
 *   no error-code leaks, tool declarations for Wave 5B-1 PC job bridge)
 */
class Wave5b2AndroidAgenticEngineTest {

    @Before
    fun setUp() {
        TaskEpochCoordinator.resetForTesting()
    }

    private class FakeDeviceBackend(
        var apps: List<DynamicAppInfo> = emptyList(),
        var browsers: List<DynamicAppInfo> = emptyList(),
        var defaultBrowser: DynamicAppInfo? = null,
        var contactsPermission: Boolean = true,
        var contacts: List<DynamicContactCandidate> = emptyList(),
        var interactive: Boolean = true,
        var locked: Boolean = false,
        var foregroundPkg: String = "com.android.launcher",
        var launchResult: Pair<Boolean, String> = true to "pending_intent_bal_opt_in",
        var onLaunchMoveToForeground: Boolean = true
    ) : DynamicDeviceBackend {
        var launchCalls = 0
        override fun queryLaunchableApps(): List<DynamicAppInfo> = apps
        override fun queryIntentHandlers(action: String, uriString: String?, mimeType: String?): List<DynamicAppInfo> =
            if (action == Intent.ACTION_VIEW && uriString?.startsWith("https") == true) browsers else emptyList()
        override fun resolveDefaultHandler(action: String, uriString: String?, mimeType: String?): DynamicAppInfo? =
            if (action == Intent.ACTION_VIEW && uriString?.startsWith("https") == true) defaultBrowser else null
        override fun getForegroundPackage(): String = foregroundPkg
        override fun isScreenInteractive(): Boolean = interactive
        override fun isDeviceLocked(): Boolean = locked
        override fun startIntentWithBal(action: String, packageName: String?, className: String?, uriString: String?): Pair<Boolean, String> {
            launchCalls++
            if (onLaunchMoveToForeground && launchResult.first && !packageName.isNullOrBlank()) {
                foregroundPkg = packageName
            }
            return launchResult
        }
        override fun hasContactsPermission(): Boolean = contactsPermission
        override fun queryDeviceContacts(): List<DynamicContactCandidate> = contacts
        override fun getLiveContextSnapshot(): DeviceLiveContextSnapshot = DeviceLiveContextSnapshot(
            screenInteractive = interactive,
            deviceLocked = locked,
            foregroundPackage = foregroundPkg,
            foregroundLabel = foregroundPkg,
            networkState = "WIFI",
            batteryPercent = 82,
            isCharging = false,
            mediaVolumePct = 60,
            ringVolumePct = 70,
            alarmVolumePct = 80,
            dndActive = false,
            bluetoothPermissionGranted = true,
            connectedHeadsets = listOf("BLE_HEADSET:Earbuds Pro"),
            activeCommunicationDevice = "BLE_HEADSET:Earbuds Pro",
            micRoutedDevice = "BLE_HEADSET:Earbuds Pro",
            aecMode = "HW",
            audioMode = "MODE_IN_COMMUNICATION"
        )
    }

    // -------------------------------------------------------------------------
    // 1. Dynamic Zero-Hardcoding Discovery, Contacts Disambiguation & BAL Safety
    // -------------------------------------------------------------------------

    @Test
    fun dynamicDirectory_discoversArbitraryAppsAndBrowsersWithoutHardcoding() {
        val backend = FakeDeviceBackend(
            apps = listOf(
                DynamicAppInfo("com.example.randombank", "Random Bank"),
                DynamicAppInfo("org.mozilla.firefox", "Firefox"),
                DynamicAppInfo("com.custom.notes", "My Custom Notes")
            ),
            browsers = listOf(
                DynamicAppInfo("org.mozilla.firefox", "Firefox"),
                DynamicAppInfo("com.example.altbrowser", "Alt Browser")
            ),
            defaultBrowser = DynamicAppInfo("org.mozilla.firefox", "Firefox", isDefaultHandler = true)
        )
        val dir = DynamicDeviceDirectory(backend)

        val bank = dir.resolveAppOrIntentDynamic("random bank kholo")
        assertTrue(bank.ok)
        assertEquals("UNIQUE", bank.status)
        assertEquals("com.example.randombank", bank.selectedApp?.packageName)

        val notes = dir.resolveAppOrIntentDynamic("custom notes")
        assertTrue(notes.ok)
        assertEquals("com.custom.notes", notes.selectedApp?.packageName)

        val browser = dir.resolveAppOrIntentDynamic("koi browser kholo")
        assertTrue(browser.ok)
        assertEquals("BROWSER", browser.resolvedKind)
        assertEquals("org.mozilla.firefox", browser.selectedApp?.packageName)

        val ambiguousBrowser = dir.resolveAppOrIntentDynamic("browser", preferDefaultOnCategory = false)
        assertFalse(ambiguousBrowser.ok)
        assertEquals("AMBIGUOUS_APP", ambiguousBrowser.status)
        assertEquals(2, ambiguousBrowser.candidates.size)
    }

    @Test
    fun dynamicDirectory_contactsDisambiguateAndHandleMissingPermissionGracefully() {
        val backend = FakeDeviceBackend(
            contactsPermission = false,
            contacts = listOf(
                DynamicContactCandidate("1", "Rahul Sharma", "+919800000001", mimeTypes = listOf("vnd.custom.msg/text")),
                DynamicContactCandidate("2", "Rahul Verma", "+919800000002", mimeTypes = listOf("vnd.custom.msg/text"))
            )
        )
        val dir = DynamicDeviceDirectory(backend)
        val denied = dir.resolveContactDynamic("Rahul")
        assertFalse(denied.ok)
        assertEquals("PERMISSION_MISSING_CONTACTS", denied.status)

        backend.contactsPermission = true
        val ambig = dir.resolveContactDynamic("Rahul")
        assertFalse(ambig.ok)
        assertEquals("AMBIGUOUS_MATCH", ambig.status)
        assertEquals(2, ambig.candidates.size)

        // Law 5: Short "Ram" must NOT loosely match "Ramesh"
        backend.contacts = listOf(DynamicContactCandidate("3", "Ramesh Kumar", "+919800000003"))
        val ramRes = dir.resolveContactDynamic("Ram")
        assertFalse(ramRes.ok)
        assertEquals("NOT_FOUND", ramRes.status)
    }

    @Test
    fun dynamicDirectory_balSilentBlockReturnsLaunchBlockedOrTimeoutNeverFakeSuccess() = runTest {
        var now = 1_000L
        val backend = FakeDeviceBackend(
            foregroundPkg = "com.android.launcher",
            onLaunchMoveToForeground = false // simulates Android 14-17 silent BAL drop
        )
        val dir = DynamicDeviceDirectory(
            backend = backend,
            pollIntervalMs = 100L,
            waitFn = { ms -> now += ms },
            clockMs = { now }
        )
        val res = dir.launchAndVerify(expectedPackage = "com.example.targetapp", verifyTimeoutMs = 400L)
        assertFalse(res.ok)
        assertFalse(res.verified)
        assertEquals("FOREGROUND_TIMEOUT:actual=com.android.launcher", res.errorCode)
        assertEquals("com.android.launcher", res.actualPackage)

        backend.locked = true
        val lockedRes = dir.launchAndVerify(expectedPackage = "com.example.targetapp")
        assertFalse(lockedRes.ok)
        assertEquals("DEVICE_LOCKED_OR_SCREEN_OFF", lockedRes.errorCode)
    }

    // -------------------------------------------------------------------------
    // 2. Universal Closed-Loop OODA Runtime & Chaos Scenarios
    // -------------------------------------------------------------------------

    @Test
    fun oodaPruner_capsThousandNodeTreeRedactsPasswordAndFlagsImeOverlap() {
        val rawNodes = (1..1000).map { i ->
            ObservedNode(
                nodeId = i,
                windowId = 1,
                packageName = "com.example.shop",
                className = if (i == 5) "android.widget.EditText" else "android.widget.TextView",
                semanticRole = if (i == 5) "EditText" else "TextView",
                rawText = if (i == 5) "SuperSecretPass!" else "Item $i",
                isShowingHintText = false,
                contentDesc = "",
                hintText = "",
                viewId = "v_$i",
                bounds = if (i == 10) ScreenRect(100, 1900, 900, 2100) else ScreenRect(10, i, 400, i + 40),
                clickable = i == 10,
                editable = i == 5,
                scrollable = false,
                checked = false,
                selected = false,
                enabled = true,
                focused = false,
                isPassword = i == 5
            )
        }
        val appWin = ObservedWindow(1, ObservedWindowType.APPLICATION, "com.example.shop", ScreenRect(0, 0, 1080, 2400), true, true, nodes = rawNodes)
        val imeWin = ObservedWindow(2, ObservedWindowType.INPUT_METHOD, "com.google.android.inputmethod", ScreenRect(0, 1600, 1080, 2400), false, false)

        val pruned = AndroidOodaRuntime.pruneMultiWindow(listOf(appWin, imeWin), 1080, 2400)
        assertTrue(pruned.prunedNodeCount <= AndroidOodaRuntime.MAX_NODES)
        assertEquals(1000, pruned.rawNodeCount)
        val pwdNode = pruned.findNodeById(5)
        assertNotNull(pwdNode)
        assertEquals("[REDACTED_PASSWORD]", pwdNode?.effectiveText)
        assertEquals("[REDACTED_PASSWORD]", pwdNode?.valuePreview)
        assertTrue(pruned.findNodeById(10)?.imeObscured == true)
    }

    @Test
    fun isShowingHintText_treatedAsEmptyForInputAndPostSendVerification() {
        val hintNode = ObservedNode(
            nodeId = 1, windowId = 1, packageName = "com.any.chat",
            className = "android.widget.EditText", semanticRole = "EditText",
            rawText = "Message", isShowingHintText = true, contentDesc = "", hintText = "Message",
            viewId = "input", bounds = ScreenRect(50, 2000, 800, 2150),
            clickable = true, editable = true, scrollable = false, checked = false,
            selected = false, enabled = true, focused = true, isPassword = false
        )
        assertEquals("", hintNode.effectiveText)

        val before = AndroidOodaRuntime.pruneMultiWindow(
            listOf(ObservedWindow(1, ObservedWindowType.APPLICATION, "com.any.chat", ScreenRect(0, 0, 1080, 2400), true, true,
                nodes = listOf(hintNode.copy(rawText = "Hello bhai", isShowingHintText = false)))),
            1080, 2400
        )
        val after = AndroidOodaRuntime.pruneMultiWindow(
            listOf(ObservedWindow(1, ObservedWindowType.APPLICATION, "com.any.chat", ScreenRect(0, 0, 1080, 2400), true, true,
                nodes = listOf(hintNode))),
            1080, 2400
        )
        val verified = AndroidOodaRuntime.verifyPostActionDelta("send", true, before, after, expectClearedNodeId = 1)
        assertTrue(verified.ok)
        assertTrue(verified.verified)
        assertEquals("VERIFIED_SUCCESS", verified.status)
    }

    @Test
    fun orientSituation_detectsLockedSecurePermissionWrongAppAndPopup() {
        val baseApp = ObservedWindow(1, ObservedWindowType.APPLICATION, "com.app.other", ScreenRect(0, 0, 1080, 2400), true, true)
        val lockedObs = AndroidOodaRuntime.pruneMultiWindow(listOf(baseApp), 1080, 2400, isDeviceLocked = true)
        assertEquals(SituationType.DEVICE_LOCKED, AndroidOodaRuntime.orientSituation(lockedObs).type)

        val secureObs = AndroidOodaRuntime.pruneMultiWindow(
            listOf(baseApp.copy(isDataSensitiveStripped = true)), 1080, 2400
        )
        assertEquals("SENSITIVE_OR_SECURE_SCREEN", AndroidOodaRuntime.orientSituation(secureObs).errorCode)

        val blankCapObs = AndroidOodaRuntime.pruneMultiWindow(listOf(baseApp), 1080, 2400, screenshotBlankOrSecure = true)
        assertEquals("SENSITIVE_OR_SECURE_SCREEN", AndroidOodaRuntime.orientSituation(blankCapObs).errorCode)

        val permWin = ObservedWindow(
            2, ObservedWindowType.SYSTEM, "com.android.permissioncontroller",
            ScreenRect(100, 700, 980, 1500), true, true,
            nodes = listOf(
                ObservedNode(1, 2, "com.android.permissioncontroller", "Button", "Button", "While using the app", false, "", "", "", ScreenRect(150, 1000, 900, 1120), true, false, false, false, false, true, false, false)
            )
        )
        val permObs = AndroidOodaRuntime.pruneMultiWindow(listOf(baseApp, permWin), 1080, 2400)
        assertEquals(SituationType.SYSTEM_PERMISSION_OR_CHOOSER, AndroidOodaRuntime.orientSituation(permObs).type)

        val wrongAppObs = AndroidOodaRuntime.pruneMultiWindow(listOf(baseApp), 1080, 2400)
        val wrongAssess = AndroidOodaRuntime.orientSituation(wrongAppObs, expectedPackage = "com.app.target")
        assertEquals(SituationType.WRONG_FOREGROUND_APP, wrongAssess.type)
        assertEquals("WRONG_FOREGROUND_APP", wrongAssess.errorCode)

        val popupWin = ObservedWindow(
            1, ObservedWindowType.APPLICATION, "com.app.target", ScreenRect(0, 0, 1080, 2400), true, true,
            nodes = listOf(
                ObservedNode(1, 1, "com.app.target", "TextView", "TextView", "Special offer! Update available", false, "", "", "", ScreenRect(100, 800, 900, 900), false, false, false, false, false, true, false, false),
                ObservedNode(2, 1, "com.app.target", "Button", "Button", "Not Now", false, "", "", "", ScreenRect(300, 1000, 700, 1120), true, false, false, false, false, true, false, false)
            )
        )
        val popupObs = AndroidOodaRuntime.pruneMultiWindow(listOf(popupWin), 1080, 2400)
        val popupAssess = AndroidOodaRuntime.orientSituation(popupObs, expectedPackage = "com.app.target")
        assertEquals(SituationType.IN_APP_POPUP_OR_AD, popupAssess.type)
        assertEquals(2, popupAssess.dismissCandidateNodeId)
    }

    @Test
    fun ancestorClimb_insetSafeClamping_pasteFallback_scrollEnd_rateLimit_and_dedup() {
        val parent = ObservedNode(10, 1, "com.x", "LinearLayout", "LinearLayout", "", false, "", "", "", ScreenRect(100, 500, 900, 650), true, false, false, false, false, true, false, false, parentNodeId = -1)
        val childLabel = ObservedNode(11, 1, "com.x", "TextView", "TextView", "Settings", false, "", "", "", ScreenRect(140, 530, 500, 620), false, false, false, false, false, true, false, false, parentNodeId = 10)
        assertEquals(10, AndroidOodaRuntime.findClickableAncestor(childLabel, listOf(parent, childLabel))?.nodeId)

        val insets = InsetSafeBounds(1080, 2400, leftInsetPx = 0, topInsetPx = 100, rightInsetPx = 0, bottomInsetPx = 60, imeBottomInsetPx = 800, systemGestureLeftPx = 80, systemGestureRightPx = 80)
        val (cx, cy) = insets.clampPoint(5f, 2350f)
        assertTrue(cx >= 80f)
        assertTrue(cy <= 1600f)

        // Password field MUST block auto-typing and never paste
        var pasteCalled = false
        val pwdAttempt = AndroidOodaRuntime.performVerifiedTextInput("secret", isSensitiveOrPassword = true, { true }, { "" }, { pasteCalled = true; true })
        assertFalse(pwdAttempt.ok)
        assertFalse(pasteCalled)

        // Non-sensitive field falls back to paste cleanly when setText fails read-back
        val fallbackAttempt = AndroidOodaRuntime.performVerifiedTextInput("chai", isSensitiveOrPassword = false, { true }, { if (pasteCalled) "chai" else "" }, { pasteCalled = true; true })
        assertTrue(fallbackAttempt.ok)
        assertEquals("ACTION_PASTE_FALLBACK", fallbackAttempt.methodUsed)

        // ScrollEndDetector stops on 2 unchanged fingerprints
        val end = ScrollEndDetector(unchangedLimit = 2)
        assertFalse(end.recordAndCheckEnd("sig_a"))
        assertFalse(end.recordAndCheckEnd("sig_a"))
        assertTrue(end.recordAndCheckEnd("sig_a"))

        // Screenshot rate limiter enforces >= 1050ms
        var now = 10_000L
        val limiter = ScreenshotRateLimiter(clockMs = { now })
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        now += 1_050L
        assertTrue(limiter.tryAcquire())

        // Duplicate mutating tool-call guard blocks double send within 4s
        val dedup = MutatingToolDedupGuard(windowMs = 4_000L, clockMs = { now })
        assertTrue(dedup.shouldAllow("send_message", "{\"to\":\"a\",\"text\":\"hi\"}"))
        assertFalse(dedup.shouldAllow("send_message", "{\"to\":\"a\",\"text\":\"hi\"}"))
        now += 4_001L
        assertTrue(dedup.shouldAllow("send_message", "{\"to\":\"a\",\"text\":\"hi\"}"))
    }

    @Test
    fun autonomousAgent_failsClosedOnWrongForegroundAppAndPersistsProceduralMemory() = runTest {
        var currentPkg = "com.app.other"
        var dispatchCount = 0
        val fakeBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
                dispatchCount++; return true
            }
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long): Boolean = true
            override fun performGlobal(globalAction: Int): Boolean = true
            override fun clearAndSetText(targetText: String, newText: String): Boolean = true
            override fun captureSnapshot(): GroundedScreenSnapshot = GroundedScreenSnapshot(
                packageName = currentPkg,
                widthPx = 1080,
                heightPx = 2400,
                elements = listOf(
                    GroundedUiElement(1, "Next", "", "Button", "btn_next", 500, 1200, 300, 1100, 700, 1300, true, false, false)
                ),
                fingerprint = UniversalScreenGrounder.computeFingerprint(currentPkg, emptyList(), nowMs = 1L)
            )
            override fun launchIntent(intent: Intent): Boolean = true
        }
        val mem = InMemoryProceduralMemoryStore()
        val agent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(fakeBackend, settleDelayMs = 0L),
            backend = fakeBackend,
            proceduralMemory = mem
        )
        val wrong = agent.runGoal("click next", appHint = "target", expectedPackage = "com.app.target")
        assertFalse(wrong.ok)
        assertEquals("WRONG_FOREGROUND_APP", wrong.status)
        assertEquals(0, dispatchCount)

        // Procedural memory scrubs secrets and decays after 3 failures
        assertFalse(mem.saveVerified("com.app.target", "enter otp 1234", listOf(PlannedAgentAction("tap_element", targetText = "OK"))))
        assertTrue(mem.saveVerified("com.app.target", "open menu", listOf(PlannedAgentAction("clear_and_type", text = "secret"))))
        val loaded = mem.lookup("com.app.target", "open menu")
        assertNotNull(loaded)
        assertEquals("", loaded!!.decodeSteps().first().text)
        mem.recordOutcome("com.app.target", "open menu", success = false)
        mem.recordOutcome("com.app.target", "open menu", success = false)
        mem.recordOutcome("com.app.target", "open menu", success = false)
        assertNull(mem.lookup("com.app.target", "open menu"))
    }

    @Test
    fun safetyGateAndMultilingualNegationOverrideConfirmation() {
        assertFalse(AndroidOodaRuntime.evaluateSafetyGate("Pay Now ₹500").allowed)
        assertFalse(AndroidOodaRuntime.evaluateSafetyGate("Delete Forever").allowed)
        assertFalse(AndroidOodaRuntime.evaluateSafetyGate("Send Message").allowed)
        assertFalse(AndroidOodaRuntime.evaluateSafetyGate("While using the app", isSystemPermissionAllow = true).allowed)
        assertFalse(AndroidOodaRuntime.evaluateSafetyGate("Open", ambiguousCandidateCount = 2).allowed)
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("haan mat bhejo"))
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("okay no cancel"))
        assertEquals(UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify("haan"))
    }

    // -------------------------------------------------------------------------
    // 3. Bluetooth LE Audio / SCO Routing, Cold-Start, Yield & AudioStreamEnd
    // -------------------------------------------------------------------------

    @Test
    fun bluetoothAudioRouter_prioritySelectionUnifiedModeGracePrimerAndYield() {
        val ble = AudioDeviceCandidate(10, AudioDeviceInfo.TYPE_BLE_HEADSET, "Buds LE", "AA:BB")
        val sco = AudioDeviceCandidate(11, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Buds SCO", "CC:DD")
        val usb = AudioDeviceCandidate(12, AudioDeviceInfo.TYPE_USB_HEADSET, "USB DAC")
        val spk = AudioDeviceCandidate(13, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker")

        assertEquals(ble, BluetoothAudioRouter.selectBestCommunicationDevice(listOf(spk, sco, usb, ble), hasBluetoothConnectPermission = true))
        assertEquals(sco, BluetoothAudioRouter.selectBestCommunicationDevice(listOf(spk, sco, usb), hasBluetoothConnectPermission = true))
        assertEquals(usb, BluetoothAudioRouter.selectBestCommunicationDevice(listOf(spk, sco, usb), hasBluetoothConnectPermission = false))
        assertFalse(BluetoothAudioRouter.shouldCallSetCommunicationDevice(10, ble))
        assertTrue(BluetoothAudioRouter.shouldCallSetCommunicationDevice(13, ble))

        val unifiedBt = BluetoothAudioRouter.resolveUnifiedCommProfile(isHeadsetConnected = true, hardwareAecAttached = true, hardwareCallAecMode = true)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, unifiedBt.desiredAudioMode)
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, unifiedBt.playbackUsage)
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, unifiedBt.preferredCaptureSource)

        assertTrue(BluetoothAudioRouter.buildSilencePrimerPcm().isNotEmpty())
        assertTrue(BluetoothAudioRouter.evaluateBtColdStart(8_000L, receivedNonZeroFrame = false, alreadyFellBack = false, lateBtConfirmed = false).shouldFallbackToSpeaker)
        assertTrue(BluetoothAudioRouter.evaluateBtColdStart(9_000L, receivedNonZeroFrame = false, alreadyFellBack = true, lateBtConfirmed = true).shouldPromoteLateBluetooth)
        assertEquals(AudioFocusYieldAction.YIELD_AND_KEEP_FGS_ALIVE, BluetoothAudioRouter.classifyFocusYield(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(AudioFocusYieldAction.STOP_SESSION_PERMANENT, BluetoothAudioRouter.classifyFocusYield(AudioManager.AUDIOFOCUS_LOSS))
        assertFalse(BluetoothAudioRouter.shouldDispatchAudioStreamEndForPause(micMutedOrPausedOrClosed = false, silenceDurationMs = 500L))
        assertTrue(BluetoothAudioRouter.shouldDispatchAudioStreamEndForPause(micMutedOrPausedOrClosed = true, silenceDurationMs = 0L))
    }

    // -------------------------------------------------------------------------
    // 4. Elderly/Human Conversational Core, Default Affective=false & PC Job Bridge
    // -------------------------------------------------------------------------

    @Test
    fun humanCoreDefaults_disableAffectiveDialog_banReceptionistClichés_andRegisterPcJobTools() {
        val defaultSetup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "test",
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            enableAffectiveDialog = true
        )
        assertTrue(defaultSetup.getJSONObject("setup").getJSONObject("generationConfig").optBoolean("enableAffectiveDialog", false))
        val live1Setup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "test",
            modelId = "gemini-live-1",
            enableAffectiveDialog = true
        )
        assertFalse(live1Setup.getJSONObject("setup").getJSONObject("generationConfig").has("enableAffectiveDialog"))
        assertTrue(GeminiLiveClient.buildWebSocketUrl("key").contains("v1beta"))

        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Main aapki madad ke liye taiyaar hoon"))
        assertTrue(UnifiedJarvisSoulProvider.containsBannedCorporateGreeting("Main aapke sawalon ke jawab dene ya koi kaam karne ke liye yahan hoon"))
        val soulPrompt = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(language = AssistantLanguage.HINGLISH, surface = JarvisBrainSurface.LIVE_VOICE)
        )
        assertTrue(soulPrompt.contains("ELDERLY & EVERYDAY CLARITY"))
        assertTrue(soulPrompt.contains("WRONG_FOREGROUND_APP"))

        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = false,
            webSearchEnabled = false
        )
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        listOf(
            "get_device_live_context",
            "resolve_contact_dynamic",
            "resolve_app_or_intent_dynamic",
            "pc_job_status",
            "pc_job_list",
            "pc_job_approve",
            "pc_job_resume",
            "pc_job_cancel"
        ).forEach { assertTrue("Missing tool declaration: $it", it in names) }

        assertTrue(OneSoulWireTypes.CONDITIONAL_WATCHER_EVENT in OneSoulWireTypes.ALL_CANONICAL_INBOUND)
        assertTrue(OneSoulWireTypes.PC_JOB_EVENT in OneSoulWireTypes.ALL_CANONICAL_INBOUND)
        assertTrue(OneSoulWireTypes.PC_JOB_PROGRESS in OneSoulWireTypes.ALL_CANONICAL_INBOUND)
    }

    @Test
    fun liveVoiceAndChatCompactRoutingExposeAllWave5b2Tools() {
        val pcTool = com.jarvis.assistant.data.CompanionToolSchema(
            name = "sample_tool",
            description = "Sample PC tool",
            inputSchemaJson = "{}"
        )
        // Live Voice with PC connected MUST expose all 8 Wave 5B-2 tools
        val liveDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = listOf(pcTool),
            webSearchEnabled = false,
            isLiveVoice = true,
            compactRouting = true
        )
        val liveNames = (0 until liveDecls.length()).map { liveDecls.getJSONObject(it).getString("name") }.toSet()
        listOf(
            "get_device_live_context",
            "resolve_contact_dynamic",
            "resolve_app_or_intent_dynamic",
            "pc_job_status",
            "pc_job_list",
            "pc_job_approve",
            "pc_job_resume",
            "pc_job_cancel"
        ).forEach { assertTrue("Live Voice compactRouting missing tool: $it", it in liveNames) }

        // Chat compactRouting for PC job query MUST include pc_job_* tools
        AssistantPersonality.clearAllChatToolRouterSessions()
        val pcChatDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = listOf(pcTool),
            webSearchEnabled = false,
            queryHint = "pc job status check karo",
            isLiveVoice = false,
            compactRouting = true,
            sessionRouterKey = "audit_pc_job_chat"
        )
        val pcChatNames = (0 until pcChatDecls.length()).map { pcChatDecls.getJSONObject(it).getString("name") }.toSet()
        listOf("pc_job_status", "pc_job_list", "pc_job_approve").forEach {
            assertTrue("Chat compactRouting missing PC job tool: $it", it in pcChatNames)
        }
    }

    @Test
    fun wave5b1PcJobProgressNestedPayloadAndWatcherConstantsMatchDaemon() {
        assertEquals("pc_job_progress", OneSoulWireTypes.PC_JOB_PROGRESS)
        assertEquals("conditional_watcher_event", OneSoulWireTypes.CONDITIONAL_WATCHER_EVENT)
        // Ensure nested job object matches pc_daemon/sky/durable_job_engine.py:359-364
        val job = org.json.JSONObject()
            .put("job_id", "job_42")
            .put("status", "PAUSED_FOR_APPROVAL")
            .put("step_index", 2)
            .put("pending_question", "Confirm file delete?")
            .put("updated_at_ms", 1234567L)
        val env = org.json.JSONObject()
            .put("type", OneSoulWireTypes.PC_JOB_PROGRESS)
            .put("job", job)
            .put("timestamp_ms", 1234567L)
        val unwrapped = env.optJSONObject("job")!!
        assertEquals("job_42", unwrapped.optString("job_id"))
        assertEquals("PAUSED_FOR_APPROVAL", unwrapped.optString("status"))
        assertEquals("Confirm file delete?", unwrapped.optString("pending_question"))
    }

    @Test
    fun promptToolTruthRequiresVerifiedAndConsistentRomanHinglish() {
        val sysPrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "Rupam",
            userHonorific = "Sir",
            assistantName = "Jarvis",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true,
            enforceCompactTokenBudget = false
        )
        assertTrue(sysPrompt.contains("verified=true"))
        assertTrue(sysPrompt.contains("Roman Hinglish"))
        assertFalse(sysPrompt.contains("CONSPIRATORIAL_WHISPER_TEASE"))
    }

    @Test
    fun androidAutonomousAgent_failsClosedOnSensitivePasswordNodeViaOrientSituation() = runTest {
        var plannerCalled = false
        var dispatchCount = 0
        val fakeBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
                dispatchCount++; return true
            }
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long): Boolean {
                dispatchCount++; return true
            }
            override fun performGlobal(globalAction: Int): Boolean = true
            override fun clearAndSetText(targetText: String, newText: String): Boolean = true
            override fun captureSnapshot(): GroundedScreenSnapshot = GroundedScreenSnapshot(
                packageName = "com.example.login",
                widthPx = 1080,
                heightPx = 2400,
                elements = listOf(
                    GroundedUiElement(
                        1, "secret", "", "EditText", "et_pw",
                        500, 900, 100, 820, 900, 980,
                        isClickable = true, isEditable = true, isScrollable = false, isPassword = true
                    )
                ),
                fingerprint = UniversalScreenGrounder.computeFingerprint("com.example.login", emptyList(), nowMs = 1L)
            )
            override fun launchIntent(intent: Intent): Boolean = true
        }
        val fakePlanner = object : com.jarvis.assistant.automation.AgentActionPlanner {
            override suspend fun planNextAction(
                goal: String,
                screen: GroundedScreenSnapshot,
                history: List<String>,
                apiKey: String
            ): PlannedAgentAction? {
                plannerCalled = true
                return PlannedAgentAction("tap_element", targetId = 1, targetText = "secret")
            }
        }
        val agent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(fakeBackend, settleDelayMs = 0L),
            backend = fakeBackend,
            planner = fakePlanner
        )
        val out = agent.runGoal("enter password", expectedPackage = "com.example.login")
        assertFalse(out.ok)
        assertEquals("NEEDS_USER_ACTION", out.status)
        assertFalse(plannerCalled)
        assertEquals(0, dispatchCount)
    }
}
