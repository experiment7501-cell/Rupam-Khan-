package com.jarvis.assistant.v65

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockPhase
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.ReactiveTimeMoodEngine
import com.jarvis.assistant.hyperawareness.UnifiedSoulSnapshotRepository
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.pcautomation.PcCapabilityRegistry
import com.jarvis.assistant.pcautomation.PcDaemonBundleExporter
import com.jarvis.assistant.sentinel.IntruderFrameCandidate
import com.jarvis.assistant.sentinel.IntruderSelfieCaptureEngine
import com.jarvis.assistant.sentinel.SensorFusionSample
import com.jarvis.assistant.sentinel.SentinelAndStudioIntentRouter
import com.jarvis.assistant.sentinel.SentinelGuardMode
import com.jarvis.assistant.sentinel.SentinelGuardService
import com.jarvis.assistant.sentinel.SentinelLifecycleState
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.sentinel.SentinelSensorFusionEngine
import com.jarvis.assistant.sentinel.SmartGuardDeviceAdminReceiver
import com.jarvis.assistant.sentinel.V65IntentAction
import com.jarvis.assistant.studio.ExecutiveStudioController
import com.jarvis.assistant.studio.StudioArtifactPreviewCard
import com.jarvis.assistant.studio.StudioSlidePreview
import com.jarvis.assistant.ui.components.StudioPreviewCard
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.sheets.SecuritySentinelSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelResolverStatus
import com.jarvis.assistant.voice.ResolvedModelsSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * JARVIS V7 Wave 1 — Smart Phone Guards + Executive Studio + Deep Dynamic Zero-Ghost Audit Suite.
 *
 * Strictly covers Pillar 0..5 gates under Robolectric `@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV65SentinelStudioAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        SentinelSecurityStore.clearAllForTesting(context)
        SentinelGuardService.resetForTesting()
        IntruderSelfieCaptureEngine.resetForTesting(context)
        ExecutiveStudioController.resetForTesting()
        GeminiModelResolver.clearAllOverridesAndCache(context)
        GeminiModelResolver.clearCacheForTesting()
        JarvisPipelineDiagnostics.clearAll()
    }

    @After
    fun tearDown() {
        SentinelGuardService.resetForTesting()
        SentinelSecurityStore.clearAllForTesting(context)
        IntruderSelfieCaptureEngine.resetForTesting(context)
        ExecutiveStudioController.resetForTesting()
        GeminiModelResolver.clearAllOverridesAndCache(context)
        GeminiModelResolver.clearCacheForTesting()
    }

    // -------------------------------------------------------------------------
    // Pillar 0: Zero-Ghost ModelResolver + Dynamic Soul/Bio-Clock/Metadata + Day-0 Clean Vaults
    // -------------------------------------------------------------------------
    @Test
    fun pillar0_zeroGhostModelResolver_andDay0SingleSourceSync_verified(): Unit = runBlocking {
        // 1. Unconfigured API key -> ZERO ghost model strings, 0 Live · 0 Chat
        GeminiModelResolver.resolveLiveCandidates(context, apiKey = "")
        GeminiModelResolver.resolveChatModels(context, apiKey = "")
        val snap = GeminiModelResolver.resolvedModelsFlow.value
        assertEquals(ModelResolverStatus.UNCONFIGURED, snap.status)
        assertNull(snap.resolvedLiveModel)
        assertNull(snap.resolvedChatModel)
        assertEquals("", snap.activeLiveModel)
        assertEquals("", snap.activeChatModel)
        assertEquals(0, snap.liveCandidates.size)
        assertEquals(0, snap.chatCandidates.size)

        // 2. Day-0 Wipe starts all 6 neural vaults cleanly at 0 (no auto-seeded opinions)
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(0, db.getAllCompanionOpinions(limit = 10).size)
        val soulSnap = UnifiedSoulSnapshotRepository.getInstance(context).refreshNow()
        assertEquals(0, soulSnap.opinionsCount)
        assertEquals(0, soulSnap.bondScore)
        assertEquals(15, soulSnap.roastTolerance)

        // 3. Reactive BioClock Phase updates PipelineDiagnostics & Dev Vault dynamically
        ReactiveTimeMoodEngine.setSimulatedPreset(BioClockSimulatedPreset.LATE_NIGHT_2AM)
        assertEquals(BioClockPhase.LATE_NIGHT_SOFT, ReactiveTimeMoodEngine.currentPhase.value)
        assertEquals(
            BioClockPhase.LATE_NIGHT_SOFT.wireValue,
            JarvisPipelineDiagnostics.lastTurnSnapshot.value.bioClockPhase
        )

        // 4. Developer Vault renders dynamic BuildConfig.VERSION_NAME ("6.5.0"), 113 caps, and Unconfigured 0 Live · 0 Chat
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
                    simulatedBioClockPreset = BioClockSimulatedPreset.LATE_NIGHT_2AM,
                    phase4SimResults = emptyList(),
                    live5sTestCountdownSec = 0,
                    resolvedModelsState = ResolvedModelsSnapshot(status = ModelResolverStatus.UNCONFIGURED),
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_model_resolver_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("0 Live · 0 Chat", substring = true).assertIsDisplayed()
        assertEquals("7.5.0", BuildConfig.VERSION_NAME)
        assertEquals("7.5.0", PcCapabilityRegistry.TARGET_DAEMON_VERSION)
        assertEquals(113, PcCapabilityRegistry.allCapabilities.size)
    }

    // -------------------------------------------------------------------------
    // Pillar 1: Voice-First Smart Phone Guards (Charger Target %, Table Lift Speak-Once,
    //           Free 1-Tap Disarm, 3-Frame Sharpest Intruder Selfie + AES-256-GCM .nomedia)
    // -------------------------------------------------------------------------
    @Test
    fun pillar1_smartPhoneGuards_chargerTarget_tableLiftSpeakOnce_andIntruderSelfieEncryption() {
        val spokenAlerts = CopyOnWriteArrayList<String>()
        SentinelGuardService.voiceAlertDispatcherOverrideForTesting = { _, text, _ ->
            spokenAlerts.add(text)
            true
        }

        // 1. Charger Guard defaults to 85%, accepts 80/85/90/95%, notifies ONCE per charge cycle
        assertEquals(85, SentinelSecurityStore.getChargerTargetPercent(context))
        assertEquals(90, SentinelGuardService.updateChargerTargetPercent(context, 90))

        SentinelGuardService.armSentinel(context, setOf(SentinelGuardMode.CHARGER_GUARD))
        assertFalse(SentinelGuardService.evaluateBatteryUpdate(context, isCharging = true, batteryPercent = 84))
        assertTrue(SentinelGuardService.evaluateBatteryUpdate(context, isCharging = true, batteryPercent = 90))
        assertEquals(1, spokenAlerts.size)
        assertTrue(spokenAlerts.first().contains("90"))
        // Does NOT repeat in same charge cycle
        assertFalse(SentinelGuardService.evaluateBatteryUpdate(context, isCharging = true, batteryPercent = 91))
        // Unplugging resets cycle notification flag safely
        assertFalse(SentinelGuardService.evaluateBatteryUpdate(context, isCharging = false, batteryPercent = 91))
        assertFalse(SentinelGuardService.snapshot.value.chargerTargetNotifiedThisCycle)

        // 2. Table Lift Guard: requires >= 2000ms stationary baseline, rejects <150ms bump,
        // triggers on sustained lift >300ms, speaks ONCE calmly, and auto-disarms until re-armed
        val fusion = SentinelSensorFusionEngine()
        val tableModes = setOf(SentinelGuardMode.TABLE_MOTION_GUARD)
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 5_000L, linearAccelMagnitude = 0.1f, tiltDegrees = 2f),
                tableModes
            ).triggered
        )
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 7_100L, linearAccelMagnitude = 0.2f, tiltDegrees = 2f),
                tableModes
            ).triggered
        )
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 7_200L, linearAccelMagnitude = 2.6f, tiltDegrees = 25f),
                tableModes
            ).triggered
        )
        val bumpGone = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 7_300L, linearAccelMagnitude = 0.1f, tiltDegrees = 2f),
            tableModes
        )
        assertFalse("Brief <150ms table bump must NOT false alarm", bumpGone.triggered)

        // End-to-end service check for Table Lift speak-once + auto-disarm
        spokenAlerts.clear()
        SentinelGuardService.armSentinel(context, tableModes)
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                SensorFusionSample(timestampMs = 10_000L, linearAccelMagnitude = 0.1f, tiltDegrees = 2f)
            )
        )
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                SensorFusionSample(timestampMs = 12_100L, linearAccelMagnitude = 0.1f, tiltDegrees = 2f)
            )
        )
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                SensorFusionSample(timestampMs = 12_200L, linearAccelMagnitude = 2.9f, tiltDegrees = 28f)
            )
        )
        val liftTriggered = SentinelGuardService.onTableLiftSample(
            context,
            SensorFusionSample(timestampMs = 12_600L, linearAccelMagnitude = 3.2f, tiltDegrees = 32f)
        )
        assertTrue(liftTriggered)
        assertEquals(1, spokenAlerts.size)
        assertTrue(SentinelGuardService.snapshot.value.tableGuardAutoDisarmed)
        assertEquals(
            "When only Table Lift Guard was armed, speaking once auto-disarms until re-armed",
            SentinelLifecycleState.DISARMED,
            SentinelGuardService.snapshot.value.lifecycleState
        )

        // 1-tap free disarm (zero PIN/biometric gate)
        SentinelGuardService.armSentinel(context, setOf(SentinelGuardMode.CHARGER_GUARD))
        val freeDisarm = SentinelGuardService.attemptDisarm(context)
        assertTrue(freeDisarm.allowed)
        assertEquals(SentinelLifecycleState.DISARMED, SentinelGuardService.snapshot.value.lifecycleState)

        // 3. 3-Frame Sharpest Intruder Selfie + AES-256-GCM .nomedia encryption
        val blurryBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val sharpBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                sharpBmp.setPixel(x, y, if ((x + y) % 2 == 0) Color.WHITE else Color.BLACK)
            }
        }
        val blurryBytes = ByteArrayOutputStream().apply { blurryBmp.compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray()
        val sharpBytes = ByteArrayOutputStream().apply { sharpBmp.compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray()
        blurryBmp.recycle()
        sharpBmp.recycle()

        val blurryLuma = ByteArray(64 * 64) { 120.toByte() }
        val sharpLuma = ByteArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            if ((x + y) % 2 == 0) 240.toByte() else 15.toByte()
        }
        val blurryFrame = IntruderFrameCandidate(
            jpegBytes = blurryBytes,
            lumaPixels = blurryLuma,
            width = 64,
            height = 64,
            faceDetected = false
        )
        val sharpFrame = IntruderFrameCandidate(
            jpegBytes = sharpBytes,
            lumaPixels = sharpLuma,
            width = 64,
            height = 64,
            faceDetected = false
        )

        val saved = IntruderSelfieCaptureEngine.captureAndEncryptEvidence(
            context = context,
            candidates = listOf(blurryFrame, sharpFrame, blurryFrame),
            triggerMode = SentinelGuardMode.INTRUDER_SELFIE,
            batteryPercent = 41
        )
        assertNotNull(saved)
        assertTrue(saved!!.sharpnessVariance > 100.0)
        val encFile = File(saved.encryptedFilePath)
        assertTrue(encFile.exists())
        assertTrue(File(encFile.parentFile, ".nomedia").exists())
        val decrypted = IntruderSelfieCaptureEngine.decryptEvidenceBytes(context, saved)
        assertNotNull(decrypted)
        assertTrue(decrypted!!.size > 100)
        assertTrue("Laplacian sharpness picker must retain the sharpest frame", decrypted.contentEquals(sharpBytes))
    }

    // -------------------------------------------------------------------------
    // Pillar 2: DeviceAdminReceiver >= 2 Wrong Unlocks + Reset on Unlock + Safe Capture Guards
    // -------------------------------------------------------------------------
    @Test
    fun pillar2_deviceAdminIntruderTrigger_twoFailuresTriggerAndUnlockResetsToZero() {
        val sharpBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val jpeg = ByteArrayOutputStream().apply { sharpBmp.compress(Bitmap.CompressFormat.JPEG, 85, this) }.toByteArray()
        sharpBmp.recycle()
        IntruderSelfieCaptureEngine.backgroundCameraCaptureOverrideForTesting = {
            listOf(
                IntruderFrameCandidate(
                    jpegBytes = jpeg,
                    lumaPixels = ByteArray(16 * 16) { idx -> if (idx % 2 == 0) 200.toByte() else 20.toByte() },
                    width = 16,
                    height = 16
                )
            )
        }

        val receiver = SmartGuardDeviceAdminReceiver()
        val failIntent = Intent("android.app.action.ACTION_PASSWORD_FAILED")
        val successIntent = Intent("android.app.action.ACTION_PASSWORD_SUCCEEDED")

        // 1st failed attempt: counter increments to 1, zero capture yet
        receiver.onPasswordFailed(context, failIntent)
        assertEquals(1, SentinelSecurityStore.getFailedUnlockAttempts(context))
        Thread.sleep(150L)
        assertEquals(0, SentinelSecurityStore.getIntruderEvidenceRecords(context).size)

        // Successful unlock resets counter strictly to 0
        receiver.onPasswordSucceeded(context, successIntent)
        assertEquals(0, SentinelSecurityStore.getFailedUnlockAttempts(context))
        assertEquals(0, SentinelGuardService.snapshot.value.failedUnlockAttempts)

        // Two consecutive failures -> silent local encrypted capture
        receiver.onPasswordFailed(context, failIntent)
        receiver.onPasswordFailed(context, failIntent)
        assertEquals(2, SentinelSecurityStore.getFailedUnlockAttempts(context))

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            SentinelSecurityStore.getIntruderEvidenceRecords(context).isEmpty()
        ) {
            Thread.sleep(30L)
        }
        assertEquals(1, SentinelSecurityStore.getIntruderEvidenceRecords(context).size)

        // Safe error guard: missing permission / camera exception returns null cleanly without throwing
        IntruderSelfieCaptureEngine.backgroundCameraCaptureOverrideForTesting = null
        val safeMissingCam = IntruderSelfieCaptureEngine.captureFrontCameraBurstsAndEncryptSafely(context)
        assertNull(safeMissingCam)

        // Subsequent valid unlock still resets counter cleanly to 0
        receiver.onPasswordSucceeded(context, successIntent)
        assertEquals(0, SentinelSecurityStore.getFailedUnlockAttempts(context))
    }

    @Test
    fun pillar2b_intruderSelfie_cooldownAndSingleFlight_suppressesDuplicatesWithin15s_andWarmupSavesSingleBest() {
        val sharpBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val jpeg = ByteArrayOutputStream().apply { sharpBmp.compress(Bitmap.CompressFormat.JPEG, 85, this) }.toByteArray()
        sharpBmp.recycle()

        val darkWarmupLuma = ByteArray(16 * 16) { 5.toByte() }
        val blurryLuma = ByteArray(16 * 16) { 100.toByte() }
        val sharpLuma = ByteArray(16 * 16) { idx -> if (idx % 2 == 0) 200.toByte() else 20.toByte() }

        val darkWarmupFrame = IntruderFrameCandidate(
            jpegBytes = jpeg,
            lumaPixels = darkWarmupLuma,
            width = 16,
            height = 16
        )
        val blurryFrame = IntruderFrameCandidate(
            jpegBytes = jpeg,
            lumaPixels = blurryLuma,
            width = 16,
            height = 16
        )
        val sharpFrame = IntruderFrameCandidate(
            jpegBytes = jpeg,
            lumaPixels = sharpLuma,
            width = 16,
            height = 16
        )

        // 1. Verify burst warm-up picks strictly ONLY the single best frame (penalizing pitch-black warm-up frames)
        val best = IntruderSelfieCaptureEngine.selectBestFrame(listOf(darkWarmupFrame, blurryFrame, sharpFrame))
        assertNotNull(best)
        assertEquals(sharpFrame, best!!.first)

        // 2. Setup mock capture returning warm-up candidates
        IntruderSelfieCaptureEngine.resetForTesting(context)
        IntruderSelfieCaptureEngine.backgroundCameraCaptureOverrideForTesting = {
            listOf(darkWarmupFrame, blurryFrame, sharpFrame)
        }

        val receiver = SmartGuardDeviceAdminReceiver()
        val failIntent = Intent("android.app.action.ACTION_PASSWORD_FAILED")

        // Trigger wrong attempts: 1st (count=1), 2nd (count=2 -> triggers capture), 3rd (count=3 -> suppressed by cooldown), 4th (count=4 -> suppressed)
        receiver.onPasswordFailed(context, failIntent)
        receiver.onPasswordFailed(context, failIntent)
        receiver.onPasswordFailed(context, failIntent)
        receiver.onPasswordFailed(context, failIntent)

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            SentinelSecurityStore.getIntruderEvidenceRecords(context).isEmpty()
        ) {
            Thread.sleep(30L)
        }

        // Must have saved EXACTLY 1 evidence record and EXACTLY 1 .jenc file
        val records = SentinelSecurityStore.getIntruderEvidenceRecords(context)
        assertEquals(1, records.size)
        val vaultDir = IntruderSelfieCaptureEngine.ensurePrivateVaultDirectory(context)
        val jencFiles = vaultDir.listFiles { _, name -> name.endsWith(".jenc") }.orEmpty()
        assertEquals(1, jencFiles.size)
    }

    @Test
    fun pillar2c_intruderSelfie_adaptiveLowLightEnhancer_liftsLumaUnder30ToOver85_leavesBrightUnchanged() {
        // Dark test bitmap (luma < 30)
        val darkBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        darkBmp.eraseColor(Color.rgb(20, 20, 20))
        val initialDarkLuma = IntruderSelfieCaptureEngine.computeBitmapMeanLuma(darkBmp)
        assertTrue("Initial dark luma must be < 30 (got $initialDarkLuma)", initialDarkLuma < 30.0)

        val enhancedBmp = IntruderSelfieCaptureEngine.enhanceLowLightBitmap(darkBmp, recycleSource = false)
        val enhancedLuma = IntruderSelfieCaptureEngine.computeBitmapMeanLuma(enhancedBmp)
        assertTrue("Enhanced luma must be lifted > 85.0 (got $enhancedLuma)", enhancedLuma > 85.0)
        darkBmp.recycle()
        enhancedBmp.recycle()

        // Normal bright test bitmap (luma >= 75)
        val brightBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        brightBmp.eraseColor(Color.rgb(150, 150, 150))
        val initialBrightLuma = IntruderSelfieCaptureEngine.computeBitmapMeanLuma(brightBmp)
        assertTrue("Initial bright luma must be >= 75 (got $initialBrightLuma)", initialBrightLuma >= 75.0)

        val untouchedBmp = IntruderSelfieCaptureEngine.enhanceLowLightBitmap(brightBmp, recycleSource = false)
        val untouchedLuma = IntruderSelfieCaptureEngine.computeBitmapMeanLuma(untouchedBmp)
        assertEquals("Bright bitmap must remain unchanged", initialBrightLuma, untouchedLuma, 0.001)
        brightBmp.recycle()
        if (untouchedBmp !== brightBmp) untouchedBmp.recycle()
    }

    @Test
    fun pillar2d_intruderSelfie_rotationHelper_corrects270DegreesToUprightPortrait() {
        // Landscape bitmap (width > height)
        val landscapeBmp = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        assertEquals(64, landscapeBmp.width)
        assertEquals(48, landscapeBmp.height)
        assertTrue(landscapeBmp.width > landscapeBmp.height)

        // Rotate by 270 degrees (typical front camera sensor orientation)
        val uprightBmp = IntruderSelfieCaptureEngine.rotateBitmapUpright(landscapeBmp, 270, recycleSource = false)
        assertEquals(48, uprightBmp.width)
        assertEquals(64, uprightBmp.height)
        assertTrue("Rotated bitmap must be upright portrait (width <= height)", uprightBmp.width <= uprightBmp.height)

        landscapeBmp.recycle()
        uprightBmp.recycle()
    }

    // -------------------------------------------------------------------------
    // Pillar 3, 4 & 5: Intent Router (Smart Guards + Studio #115..#119),
    //                 29-File Asset Parity (No Vault), StudioPreviewCard & Smart Guards UI
    // -------------------------------------------------------------------------
    @Test
    fun pillar3to5_intentRouter_registry113_bundledAssetsParity_andStudioPreviewCard() {
        // 1. 3-language intent routing (Hinglish, Banglish, English)
        assertEquals(V65IntentAction.ARM_SENTINEL, SentinelAndStudioIntentRouter.parse("table guard chalu koro").action)
        assertEquals(V65IntentAction.DISARM_SENTINEL, SentinelAndStudioIntentRouter.parse("charger guard band karo").action)
        assertEquals(V65IntentAction.STUDIO_CREATE_PPT, SentinelAndStudioIntentRouter.parse("Q4 strategy ppt baniye dao").action)
        val edit = SentinelAndStudioIntentRouter.parse("slide 3 ko bar chart bana do and midnight navy theme")
        assertEquals(V65IntentAction.STUDIO_EDIT_PPT, edit.action)
        assertEquals(3, edit.requestedSlideIndex)
        assertEquals("bar", edit.requestedChartType)
        assertEquals("midnight_navy", edit.requestedTheme)

        // 2. Purged SOS / Pocket / Vault terms must NOT trigger old sentinel actions
        assertEquals(V65IntentAction.NONE, SentinelAndStudioIntentRouter.parse("vault bondho koro").action)
        assertEquals(V65IntentAction.NONE, SentinelAndStudioIntentRouter.parse("ami safe achi").action)

        // 3. Asset parity (live pc_daemon/ 1:1 mirror, >= 29 baseline, zero vault/) & canonical Rupam-Khan- installer check
        val assets = PcDaemonBundleExporter.listBundledDaemonAssets(context).sorted()
        val liveRuntimeFiles = listLivePcDaemonRuntimeFiles()
        assertTrue("Expected >= 29 bundled daemon files, found ${assets.size}", assets.size >= 29)
        assertEquals(
            "Bundled Android assets/pc_daemon/ must maintain 1:1 parity with live pc_daemon/ runtime files",
            liveRuntimeFiles,
            assets
        )
        listOf(
            "audio_shield.py",
            "context_sensor.py",
            "display_mapper.py",
            "handlers/__init__.py",
            "handlers/app_lifecycle.py",
            "handlers/base.py",
            "handlers/browser_research.py",
            "handlers/code_ide_git.py",
            "handlers/communication_mail.py",
            "handlers/filesystem_archive.py",
            "handlers/hybrid_uia_vision.py",
            "handlers/media_audio_display.py",
            "handlers/productivity_office.py",
            "handlers/system_health_power.py",
            "handlers/vault_studio_sentinel.py",
            "handlers/window_desktop.py",
            "health_guardian.py",
            "install_jarvis_pc.ps1",
            "jarvis_pc_daemon.py",
            "kill_switch.py",
            "ptt_overlay.py",
            "requirements.txt",
            "smart_clipboard.py",
            "studio/__init__.py",
            "studio/doc_converter.py",
            "studio/excel_engine.py",
            "studio/pptx_engine.py",
            "studio/preview_renderer.py",
            "uninstall_jarvis_pc.ps1"
        ).forEach { coreFile ->
            assertTrue("Missing legacy core daemon file: $coreFile", assets.contains(coreFile))
        }
        assertFalse(assets.any { it.startsWith("vault/") })
        val ps1 = PcDaemonBundleExporter.readBundledAssetText(context, "install_jarvis_pc.ps1")
        assertTrue(ps1.contains("https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"))
        assertFalse(ps1.contains("Jarvis-chat-bot-"))
        assertFalse(ps1.contains("vercel.app"))
        assertFalse(ps1.contains("crypto_vault.py"))

        // 4. StudioPreviewCard inline PNG render
        val pngBmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val pngB64 = ByteArrayOutputStream().apply { pngBmp.compress(Bitmap.CompressFormat.PNG, 100, this) }
            .toByteArray()
            .let { Base64.getEncoder().encodeToString(it) }
        pngBmp.recycle()

        val card = StudioArtifactPreviewCard(
            artifactId = "deck_test_1",
            kind = "PPTX",
            title = "AI Roadmap 2026",
            version = 2,
            themeKey = "terracotta_clay",
            themeDisplayName = "Terracotta Clay",
            pcFilePath = "C:/Users/demo/Desktop/AI_Roadmap.pptx",
            slideCount = 1,
            slides = listOf(StudioSlidePreview(1, "Cover", pngB64))
        )

        composeRule.setContent {
            JarvisClayTheme {
                StudioPreviewCard(
                    card = card,
                    onSwitchTheme = {},
                    onExportPdf = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_preview_card").assertIsDisplayed()
        composeRule.onNodeWithText("AI Roadmap 2026").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_export_pdf_button").assertIsDisplayed()
    }

    @Test
    fun smartPhoneGuardsSheet_rendersAllWave1ControlsAndTargetChipsCleanly() {
        composeRule.setContent {
            JarvisClayTheme {
                SecuritySentinelSheet(
                    onDismiss = {},
                    onBackToSettings = {},
                    onShowToast = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("security_sentinel_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Smart Phone Guards").assertIsDisplayed()
        composeRule.onNodeWithText("SMART PHONE GUARDS").assertIsDisplayed()
        composeRule.onNodeWithText("Voice-first charger target", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("sentinel_arm_button").assertIsDisplayed()

        composeRule.onNodeWithTag("security_sentinel_sheet")
            .performScrollToNode(hasTestTag("sentinel_mode_toggle_intruder_selfie"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Charger Guard").assertIsDisplayed()
        composeRule.onNodeWithTag("sentinel_mode_toggle_charger_guard").assertIsDisplayed()
        composeRule.onNodeWithText("Table Lift Guard").assertIsDisplayed()
        composeRule.onNodeWithTag("sentinel_mode_toggle_table_motion_guard").assertIsDisplayed()
        composeRule.onNodeWithText("Local Intruder Selfie").assertIsDisplayed()
        composeRule.onNodeWithTag("sentinel_mode_toggle_intruder_selfie").assertIsDisplayed()

        composeRule.onNodeWithTag("security_sentinel_sheet")
            .performScrollToNode(hasTestTag("charger_target_85"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("charger_target_80").assertIsDisplayed()
        composeRule.onNodeWithTag("charger_target_85").assertIsDisplayed()
        composeRule.onNodeWithTag("charger_target_90").assertIsDisplayed()
        composeRule.onNodeWithTag("charger_target_95").assertIsDisplayed()

        composeRule.onNodeWithTag("security_sentinel_sheet")
            .performScrollToNode(hasTestTag("intruder_enable_device_admin_button"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("intruder_enable_device_admin_button").assertIsDisplayed()
    }

    private fun listLivePcDaemonRuntimeFiles(): List<String> {
        var cursor: File? = File(".").canonicalFile
        var pcDaemonDir: File? = null
        while (cursor != null) {
            val candidate = File(cursor, "pc_daemon")
            if (candidate.isDirectory && File(candidate, "jarvis_pc_daemon.py").isFile) {
                pcDaemonDir = candidate
                break
            }
            cursor = cursor.parentFile
        }
        val root = requireNotNull(pcDaemonDir) {
            "Could not locate live pc_daemon/ directory from ${File(".").canonicalPath}"
        }
        val excludedDirs = setOf("tests", "__pycache__", ".pytest_cache", ".venv")
        val out = mutableListOf<String>()
        fun walk(dir: File, relPrefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                val name = child.name
                if (child.isDirectory) {
                    if (name in excludedDirs) continue
                    val nextRel = if (relPrefix.isBlank()) name else "$relPrefix/$name"
                    walk(child, nextRel)
                } else if (child.isFile) {
                    if (name.endsWith(".pyc") || name.endsWith(".log")) continue
                    val rel = if (relPrefix.isBlank()) name else "$relPrefix/$name"
                    out.add(rel)
                }
            }
        }
        walk(root, "")
        return out.sorted()
    }
}
