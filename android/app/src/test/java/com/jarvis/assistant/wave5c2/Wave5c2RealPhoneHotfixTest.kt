package com.jarvis.assistant.wave5c2

import android.content.Intent
import android.os.Build
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.DynamicAppInfo
import com.jarvis.assistant.automation.DynamicContactCandidate
import com.jarvis.assistant.automation.DynamicDeviceBackend
import com.jarvis.assistant.automation.DynamicDeviceDirectory
import com.jarvis.assistant.automation.PlannedAgentAction
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController
import com.jarvis.assistant.voice.AssistTriggerActivity
import com.jarvis.assistant.voice.JovinVoiceInteractionService
import com.jarvis.assistant.voice.JovinVoiceInteractionSession
import com.jarvis.assistant.voice.NativeAudioEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Deterministic offline regression guards for Wave 5C-2 Real-Phone Hotfix (Motorola Android 17):
 * Bugs 1-6 + Dynamic Island cutout overlay + `com.rupamkhan.jovin` public identity cleanup.
 */
class Wave5c2RealPhoneHotfixTest {

    @Before
    fun setUp() {
        TaskEpochCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
        NativeAudioEngine.resetEarpieceAlertCoalescerForTesting()
    }

    @After
    fun tearDown() {
        TaskEpochCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
        NativeAudioEngine.resetEarpieceAlertCoalescerForTesting()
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

    private fun resolveRootFile(relativeFromRepoRoot: String): File {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("../$relativeFromRepoRoot"),
            File("../../$relativeFromRepoRoot")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativeFromRepoRoot from cwd=${File(".").absolutePath}")
    }

    // -------------------------------------------------------------------------
    // BUG 1: Power-Button Digital Assistant Stack, AssistTriggerActivity & Detection
    // -------------------------------------------------------------------------

    @Test
    fun bug1_manifestAndVoiceInteractionXml_declareCompleteAospStack() {
        val manifest = resolveRepoFile("app/src/main/AndroidManifest.xml").readText()
        val visXml = resolveRepoFile("app/src/main/res/xml/voice_interaction_service.xml").readText()
        val assistSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/voice/AssistTriggerActivity.kt").readText()

        assertTrue(manifest.contains("android:name=\".JarvisApplication\""))
        assertTrue(manifest.contains("android:name=\".voice.AssistTriggerActivity\""))
        assertTrue(manifest.contains("android:taskAffinity=\"\""))
        assertTrue(manifest.contains("android:excludeFromRecents=\"true\""))
        assertTrue(manifest.contains("android:noHistory=\"true\""))
        assertTrue(manifest.contains("android:showWhenLocked=\"true\""))
        assertTrue(manifest.contains("android:turnScreenOn=\"true\""))
        assertTrue(manifest.contains("android.intent.action.ASSIST"))
        assertTrue("AssistTriggerActivity must extend plain Activity (not AppCompatActivity)", assistSrc.contains("class AssistTriggerActivity : Activity()"))

        assertTrue(manifest.contains("android:name=\".voice.JovinVoiceInteractionService\""))
        assertTrue(
            "sessionService must be exported=true for AOSP VoiceInteractionServiceInfo binding",
            manifest.contains(
                "android:name=\".voice.JovinVoiceInteractionSessionService\"\n" +
                    "            android:permission=\"android.permission.BIND_VOICE_INTERACTION\"\n" +
                    "            android:exported=\"true\""
            )
        )
        assertTrue(manifest.contains("android:name=\".voice.JovinRecognitionService\""))
        assertTrue(manifest.contains("android.speech.RecognitionService"))

        assertTrue(manifest.contains("android.intent.action.MAIN"))
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"))

        // Fully-qualified class names WITHOUT leading dots (critical when applicationId != namespace)
        assertTrue(visXml.contains("android:recognitionService=\"com.jarvis.assistant.voice.JovinRecognitionService\""))
        assertTrue(visXml.contains("android:sessionService=\"com.jarvis.assistant.voice.JovinVoiceInteractionSessionService\""))
        assertTrue(visXml.contains("android:supportsAssist=\"true\""))
        assertTrue(visXml.contains("android:supportsLaunchVoiceAssistFromKeyguard=\"true\""))
    }

    @Test
    fun bug1_isDefaultAssistantThreeCheckLogic_andDelayedHide() {
        assertTrue(
            JovinVoiceInteractionService.evaluateDefaultAssistantStatus(
                packageName = "com.rupamkhan.jovin",
                isActiveVoiceService = true,
                isAssistantRoleHeld = false,
                secureAssistantSetting = "",
                secureVoiceInteractionSetting = ""
            )
        )
        assertTrue(
            JovinVoiceInteractionService.evaluateDefaultAssistantStatus(
                packageName = "com.rupamkhan.jovin",
                isActiveVoiceService = false,
                isAssistantRoleHeld = true,
                secureAssistantSetting = "",
                secureVoiceInteractionSetting = ""
            )
        )
        assertTrue(
            JovinVoiceInteractionService.evaluateDefaultAssistantStatus(
                packageName = "com.rupamkhan.jovin",
                isActiveVoiceService = false,
                isAssistantRoleHeld = false,
                secureAssistantSetting = "ComponentInfo{com.rupamkhan.jovin/com.jarvis.assistant.voice.JovinVoiceInteractionService}",
                secureVoiceInteractionSetting = ""
            )
        )
        assertFalse(
            JovinVoiceInteractionService.evaluateDefaultAssistantStatus(
                packageName = "com.rupamkhan.jovin",
                isActiveVoiceService = false,
                isAssistantRoleHeld = false,
                secureAssistantSetting = "com.google.android.googlequicksearchbox/.Assistant",
                secureVoiceInteractionSetting = ""
            )
        )

        var scheduledHideDelay = -1L
        val ok = JovinVoiceInteractionSession.launchAssistantUiSafely(
            intent = Intent(Intent.ACTION_ASSIST),
            startAssistant = { },
            scheduleDelayedHide = { delayMs -> scheduledHideDelay = delayMs }
        )
        assertTrue(ok)
        assertEquals(JovinVoiceInteractionSession.HANDOFF_HIDE_DELAY_MS, scheduledHideDelay)

        assertEquals(
            AssistTriggerActivity.LOCKED_APP_CONTROL_SPOKEN_PROMPT,
            AssistTriggerActivity.resolveLockedActionMessage(isKeyguardLocked = true, isAppControlAction = true)
        )
        assertNull(
            AssistTriggerActivity.resolveLockedActionMessage(isKeyguardLocked = true, isAppControlAction = false)
        )
    }

    // -------------------------------------------------------------------------
    // BUG 2: Exact App Matching, Honest Error Codes, Safe Navigation vs Tier-C Commit
    // -------------------------------------------------------------------------

    @Test
    fun bug2_exactLabelMatchWinsOverLite_andHonestTimeoutErrorCode() = runBlocking {
        val fakeBackend = object : DynamicDeviceBackend {
            override fun queryLaunchableApps() = listOf(
                DynamicAppInfo("com.instagram.lite", "Instagram Lite"),
                DynamicAppInfo("com.instagram.android", "Instagram"),
                DynamicAppInfo("com.google.android.youtube", "YouTube")
            )
            override fun queryIntentHandlers(action: String, uriString: String?, mimeType: String?) = emptyList<DynamicAppInfo>()
            override fun resolveDefaultHandler(action: String, uriString: String?, mimeType: String?) = null
            override fun getForegroundPackage() = "com.rupamkhan.jovin"
            override fun isScreenInteractive() = true
            override fun isDeviceLocked() = false
            override fun startIntentWithBal(action: String, packageName: String?, className: String?, uriString: String?) =
                true to "resumed_activity"
            override fun hasContactsPermission() = false
            override fun queryDeviceContacts() = emptyList<DynamicContactCandidate>()
            override fun getLiveContextSnapshot() = error("unused")
        }
        val dir = DynamicDeviceDirectory(
            backend = fakeBackend,
            pollIntervalMs = 50L,
            waitFn = { }
        )

        val resolved = dir.resolveAppOrIntentDynamic("Instagram")
        assertTrue(resolved.ok)
        assertEquals("com.instagram.android", resolved.selectedApp?.packageName)

        var tick = 0L
        val timeoutDir = DynamicDeviceDirectory(
            backend = fakeBackend,
            pollIntervalMs = 50L,
            waitFn = { tick += 1000L },
            clockMs = { tick }
        )
        val launchRes = timeoutDir.launchAndVerify("com.instagram.android", verifyTimeoutMs = 500L)
        assertFalse(launchRes.verified)
        assertEquals("FOREGROUND_TIMEOUT:actual=com.rupamkhan.jovin", launchRes.errorCode)
    }

    @Test
    fun bug2_safeNavigationAllowed_andIrreversibleUnfollowRequiresConfirm() {
        val agent = AndroidAutonomousAgent()
        assertFalse(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Search")))
        assertFalse(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Suman Sarkar")))
        assertFalse(agent.isTierCRiskyAction(PlannedAgentAction("scroll", direction = "down")))
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Unfollow")))
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Book Ride")))
        assertTrue(agent.isTierCRiskyAction(PlannedAgentAction("tap_element", targetText = "Pay Now")))
    }

    @Test
    fun bug2_nativeToolExecutorAutoLaunchesTargetApp_beforeRunGoal() {
        val src = resolveRepoFile("app/src/main/java/com/jarvis/assistant/automation/NativeToolExecutor.kt").readText()
        assertTrue(src.contains("deviceController.dynamicDirectory.launchAndVerify("))
        assertTrue(src.contains("fun handleLiveSteeringUtterance("))
        val vmSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/ui/JarvisMainViewModel.kt").readText()
        assertTrue(vmSrc.contains("toolExecutor.handleLiveSteeringUtterance(cleanIncoming)"))
    }

    // -------------------------------------------------------------------------
    // BUG 3 + UPGRADE A: Dynamic Island Cutout Overlay Geometry, Symmetry & Lifecycle
    // -------------------------------------------------------------------------

    @Test
    fun bug3_dynamicIslandCutoutGeometry_landscapeFallback_andLayoutParams() {
        // Portrait top-center punch-hole (Motorola Edge 60 Fusion style)
        val portraitGeo = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true,
            screenWidthPx = 1080,
            statusBarTopInsetPx = 100,
            cutoutLeftPx = 504,
            cutoutTopPx = 18,
            cutoutRightPx = 576,
            cutoutBottomPx = 90,
            dp4Px = 12,
            dp8Px = 24,
            dp12Px = 36,
            dp34Px = 102,
            dp84Px = 252
        )
        assertTrue(portraitGeo.useCutoutWrapMode)
        assertEquals(0, portraitGeo.xOffsetPx)
        assertEquals(12, portraitGeo.yOffsetPx)
        assertEquals(96, portraitGeo.capsuleHeightPx)
        assertEquals(72 + 30, portraitGeo.centerSpacerWidthPx)
        assertEquals(252, portraitGeo.wingMinWidthPx)
        assertEquals(SystemOverlayMicroPillController.CutoutKind.CENTER_PUNCH_HOLE, portraitGeo.cutoutKind)

        // Landscape automatically drops cutout spacer and sits cleanly at 6dp top offset
        val landscapeGeo = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = false,
            screenWidthPx = 2400,
            statusBarTopInsetPx = 72,
            cutoutLeftPx = 18,
            cutoutTopPx = 504,
            cutoutRightPx = 90,
            cutoutBottomPx = 576,
            dp4Px = 12,
            dp8Px = 24,
            dp12Px = 36,
            dp34Px = 102,
            dp84Px = 252
        )
        assertFalse(landscapeGeo.useCutoutWrapMode)
        assertEquals(0, landscapeGeo.centerSpacerWidthPx)
        assertEquals(18, landscapeGeo.yOffsetPx)
        assertEquals(SystemOverlayMicroPillController.CutoutKind.LANDSCAPE, landscapeGeo.cutoutKind)

        val api34Policy = SystemOverlayMicroPillController.resolveCutoutWindowPolicy(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertTrue(api34Policy.applyFitInsetsZero)
        assertEquals("ALWAYS", api34Policy.cutoutModeLabel)
        val api29Policy = SystemOverlayMicroPillController.resolveCutoutWindowPolicy(Build.VERSION_CODES.Q)
        assertFalse(api29Policy.applyFitInsetsZero)
        assertEquals("SHORT_EDGES", api29Policy.cutoutModeLabel)
        val api26Policy = SystemOverlayMicroPillController.resolveCutoutWindowPolicy(Build.VERSION_CODES.O)
        assertFalse(api26Policy.applyFitInsetsZero)
        assertEquals("DEFAULT", api26Policy.cutoutModeLabel)

        val ctrlSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/overlay/SystemOverlayMicroPillController.kt").readText()
        assertTrue(ctrlSrc.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)"))
        assertTrue(ctrlSrc.contains("else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)"))
        assertTrue(ctrlSrc.contains("fitInsetsTypes = 0"))
        assertTrue(ctrlSrc.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS"))
        assertTrue(ctrlSrc.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES"))
        assertTrue(ctrlSrc.contains("WindowManager.LayoutParams.WRAP_CONTENT"))
        assertTrue(ctrlSrc.contains("WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY"))
        assertTrue(ctrlSrc.contains("FLAG_NOT_FOCUSABLE"))
        assertTrue(ctrlSrc.contains("FLAG_NOT_TOUCH_MODAL"))
        assertTrue(ctrlSrc.contains("FLAG_LAYOUT_IN_SCREEN"))
        assertFalse("Must never set FLAG_LAYOUT_NO_LIMITS", ctrlSrc.contains("= FLAG_LAYOUT_NO_LIMITS") || ctrlSrc.contains("or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS"))

        // Visibility rules: active + App=BG + screen on + no phone call
        assertTrue(SystemOverlayMicroPillController.shouldShowOverlay(isLiveActive = true, isAgentActive = false, isAppInForeground = false))
        assertFalse(SystemOverlayMicroPillController.shouldShowOverlay(isLiveActive = true, isAgentActive = true, isAppInForeground = true))
        assertFalse(SystemOverlayMicroPillController.shouldShowOverlay(isLiveActive = true, isAgentActive = false, isAppInForeground = false, isPhoneCallActive = true))
        assertFalse(SystemOverlayMicroPillController.shouldShowOverlay(isLiveActive = true, isAgentActive = false, isAppInForeground = false, isScreenInteractive = false))
        assertFalse(SystemOverlayMicroPillController.hasRunningAnimatorForTesting())

        assertFalse("Must use pure native Views, zero ComposeView", ctrlSrc.contains("ComposeView"))
        assertTrue("Must cancel pulsing animator cleanly", ctrlSrc.contains("anim.cancel()"))
        assertTrue("Must guard removeViewImmediate with isAttachedToWindow", ctrlSrc.contains("isAttachedToWindow"))
        val a11ySrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/JarvisAccessibilityService.java").readText()
        assertTrue(a11ySrc.contains("SystemOverlayMicroPillController.onConfigurationChanged()"))
    }

    // -------------------------------------------------------------------------
    // BUG 4: Zero Phantom audioStreamEnd & Zero Empty Stopped: barge_in Whisper
    // -------------------------------------------------------------------------

    @Test
    fun bug4_emptyPhantomBargeInNeverQueuesPivotNote_andNoClientSilencedStreamEnd() {
        val epoch = TaskEpochCoordinator.beginNewEpoch()
        assertTrue(epoch > 0L)
        TaskEpochCoordinator.abortAndPivot(reason = "barge_in")
        assertNull(
            "Empty barge_in with zero verified steps must never emit [LIVE_PIVOT_CONTEXT] Stopped: barge_in",
            TaskEpochCoordinator.consumeOneShotPivotContextNote()
        )

        val audioSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/voice/NativeAudioEngine.kt").readText()
        assertFalse(audioSrc.contains("onAudioStreamEndNeededCallback?.invoke(\"client_silenced\")"))
    }

    // -------------------------------------------------------------------------
    // BUG 5 + UPGRADE B: com.rupamkhan.jovin Identity, Workflows, README & Banner Sync
    // -------------------------------------------------------------------------

    @Test
    fun bug5_and_upgradeB_publicJovinIdentityAndCiSync() {
        assertEquals("Jovin", UserConfigRepository.migrateLegacyAssistantName("JARVIS"))
        assertEquals("Jovin", UserConfigRepository.migrateLegacyAssistantName("Jarvis"))
        assertEquals("Jovin", UserConfigRepository.migrateLegacyAssistantName("  jarvis  "))
        assertEquals("Jovin", UserConfigRepository.migrateLegacyAssistantName(""))
        assertEquals("Aria", UserConfigRepository.migrateLegacyAssistantName("Aria"))
        assertNull(UserConfigRepository.migrateLegacyAssistantName(null))

        val gradleSrc = resolveRepoFile("app/build.gradle").readText()
        assertTrue(gradleSrc.contains("namespace \"com.jarvis.assistant\""))
        assertTrue(gradleSrc.contains("applicationId \"com.rupamkhan.jovin\""))

        val stringsXml = resolveRepoFile("app/src/main/res/values/strings.xml").readText()
        assertTrue(stringsXml.contains("<string name=\"package_name\">com.rupamkhan.jovin</string>"))
        assertFalse(stringsXml.contains("com.jarvis.assistant"))
        assertFalse(stringsXml.contains("JARVIS"))

        val contactsSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/ui/sheets/ContactsSheet.kt").readText()
        assertTrue(contactsSrc.contains("Jovin's local vault"))
        assertFalse(contactsSrc.contains("JARVIS's local vault"))

        val pulseSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/voice/ProactivePulseOverlayManager.kt").readText()
        assertFalse(pulseSrc.contains("JARVIS ·"))

        val workflowSrc = resolveRootFile(".github/workflows/android-apk.yml").readText()
        assertTrue(workflowSrc.contains("com.rupamkhan.jovin/com.jarvis.assistant.MainActivity"))
        assertTrue(workflowSrc.contains("monkey -p com.rupamkhan.jovin"))
        assertTrue(workflowSrc.contains("Jovin-AI-Assistant-latest.apk"))
        assertFalse(workflowSrc.contains("JARVIS-AI-Assistant-latest.apk"))

        val readmeSrc = resolveRootFile("README.md").readText()
        assertTrue(readmeSrc.contains("com.rupamkhan.jovin"))
        assertTrue(readmeSrc.contains("Jovin-AI-Assistant-latest.apk"))
        assertFalse(readmeSrc.contains("com.jarvis.assistant"))
        assertFalse(readmeSrc.contains("JARVIS-AI-Assistant-latest.apk"))

        val bannerSrc = resolveRootFile("docs/assets/jarvis-hero-banner.svg").readText()
        assertTrue(bannerSrc.contains("com.rupamkhan.jovin"))
        assertFalse(bannerSrc.contains("com.jarvis.assistant"))
    }

    // -------------------------------------------------------------------------
    // BUG 6: 30s Earpiece Revert Alert Coalescing
    // -------------------------------------------------------------------------

    @Test
    fun bug6_earpieceAlertCoalescerSuppressesBurstWithin30s() {
        val first = NativeAudioEngine.formatCoalescedEarpieceAlert(nowMs = 1_000L, attempt = 1)
        assertNotNull(first)
        assertTrue(first!!.contains("#1"))

        val second = NativeAudioEngine.formatCoalescedEarpieceAlert(nowMs = 5_000L, attempt = 1)
        val third = NativeAudioEngine.formatCoalescedEarpieceAlert(nowMs = 20_000L, attempt = 1)
        assertNull(second)
        assertNull(third)

        val afterWindow = NativeAudioEngine.formatCoalescedEarpieceAlert(nowMs = 32_000L, attempt = 1)
        assertNotNull(afterWindow)
        assertTrue(afterWindow!!.contains("+2 suppressed in last 30s"))
    }
}
