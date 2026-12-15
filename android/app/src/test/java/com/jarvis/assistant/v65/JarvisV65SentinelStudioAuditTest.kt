package com.jarvis.assistant.v65

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import androidx.biometric.BiometricManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.JarvisSettings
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
import com.jarvis.assistant.sentinel.DisarmAuthStatus
import com.jarvis.assistant.sentinel.IntruderFrameCandidate
import com.jarvis.assistant.sentinel.IntruderSelfieCaptureEngine
import com.jarvis.assistant.sentinel.SensorFusionSample
import com.jarvis.assistant.sentinel.SentinelAndStudioIntentRouter
import com.jarvis.assistant.sentinel.SentinelDisarmAuthenticator
import com.jarvis.assistant.sentinel.SentinelGuardMode
import com.jarvis.assistant.sentinel.SentinelGuardService
import com.jarvis.assistant.sentinel.SentinelLifecycleState
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.sentinel.SentinelSensorFusionEngine
import com.jarvis.assistant.sentinel.TrustedEmergencyContact
import com.jarvis.assistant.sentinel.V65IntentAction
import com.jarvis.assistant.sos.SafetyCheckInWorker
import com.jarvis.assistant.sos.SosAlertMode
import com.jarvis.assistant.sos.SosCancelResultStatus
import com.jarvis.assistant.sos.SosTriggerSource
import com.jarvis.assistant.sos.StealthSosEngine
import com.jarvis.assistant.studio.ExecutiveStudioController
import com.jarvis.assistant.studio.StudioArtifactPreviewCard
import com.jarvis.assistant.studio.StudioSlidePreview
import com.jarvis.assistant.ui.components.StudioPreviewCard
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.sheets.SecuritySentinelSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.vault.PcVaultController
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelResolverStatus
import com.jarvis.assistant.voice.ResolvedModelsSnapshot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
 * JARVIS V6.5 "Sentinel & Studio Pack" + Deep Dynamic Zero-Ghost Audit Suite.
 *
 * Strictly covers ALL Pillar 0..5 gates under Robolectric `@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")`.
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
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        SentinelSecurityStore.clearAllForTesting(context)
        SentinelGuardService.resetForTesting()
        StealthSosEngine.resetForTesting(context)
        PcVaultController.clearForTesting(context)
        ExecutiveStudioController.resetForTesting()
        GeminiModelResolver.clearAllOverridesAndCache(context)
        GeminiModelResolver.clearCacheForTesting()
        JarvisPipelineDiagnostics.clearAll()
    }

    @After
    fun tearDown() {
        StealthSosEngine.resetForTesting(context)
        SentinelGuardService.resetForTesting()
        SentinelSecurityStore.clearAllForTesting(context)
        PcVaultController.clearForTesting(context)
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

        // 4. Developer Vault renders dynamic BuildConfig.VERSION_NAME ("6.5.0"), 120 caps, and Unconfigured 0 Live · 0 Chat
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
        assertEquals("6.5.0", BuildConfig.VERSION_NAME)
        assertEquals("6.5.0", PcCapabilityRegistry.TARGET_DAEMON_VERSION)
        assertEquals(120, PcCapabilityRegistry.allCapabilities.size)
    }

    // -------------------------------------------------------------------------
    // Pillar 1: Anti-Theft Sensor Fusion, Class-3 Strong Biometric + PIN Fallback,
    // 3-Frame Sharpest Intruder Selfie + AES-256-GCM .nomedia Vault
    // -------------------------------------------------------------------------
    @Test
    fun pillar1_sentinelSensorFusion_strongBiometricPlusPinFallback_andIntruderSelfieEncryption() {
        val fusion = SentinelSensorFusionEngine()
        val pocketModes = setOf(SentinelGuardMode.POCKET_GUARD)

        // 1. Pocket Guard requires all 3 sensors (proximity NEAR->FAR + light delta >= 15 lux + accel >= 3.2 m/s^2) within 1.2s
        val nearBaseline = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 1_000L, proximityNear = true, lightLux = 2f, linearAccelMagnitude = 0.1f),
            pocketModes
        )
        assertFalse(nearBaseline.triggered)

        // Missing accel spike (only 2/3 sensors) must NOT trigger
        val partialPull = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 1_400L, proximityNear = false, lightLux = 180f, linearAccelMagnitude = 0.5f),
            pocketModes
        )
        assertFalse("Missing any single sensor must reject Pocket Guard trigger", partialPull.triggered)

        // Completing 3-sensor consensus within 1200ms fires Pocket Guard
        val fullConsensusPull = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 1_900L, proximityNear = false, lightLux = 210f, linearAccelMagnitude = 4.2f),
            pocketModes
        )
        assertTrue(fullConsensusPull.triggered)
        assertEquals(SentinelGuardMode.POCKET_GUARD, fullConsensusPull.mode)

        // 2. Table Guard requires >= 2000ms stationary baseline, rejects brief <150ms bump, triggers on sustained lift >300ms
        val tableModes = setOf(SentinelGuardMode.TABLE_MOTION_GUARD)
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 5_000L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 0.1f, tiltDegrees = 2f),
                tableModes
            ).triggered
        )
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 7_100L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 0.2f, tiltDegrees = 2f),
                tableModes
            ).triggered
        )
        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 7_200L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 2.6f, tiltDegrees = 25f),
                tableModes
            ).triggered
        )
        val bumpGone = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 7_300L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 0.1f, tiltDegrees = 2f),
            tableModes
        )
        assertFalse("Brief <150ms table bump must NOT false alarm", bumpGone.triggered)

        assertFalse(
            fusion.evaluateSample(
                SensorFusionSample(timestampMs = 10_000L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 2.9f, tiltDegrees = 28f),
                tableModes
            ).triggered
        )
        val sustainedLift = fusion.evaluateSample(
            SensorFusionSample(timestampMs = 10_400L, proximityNear = false, lightLux = 250f, linearAccelMagnitude = 3.2f, tiltDegrees = 32f),
            tableModes
        )
        assertTrue(sustainedLift.triggered)
        assertEquals(SentinelGuardMode.TABLE_MOTION_GUARD, sustainedLift.mode)

        // 3. Biometric Strong vs Weak + Master PIN fallback
        assertTrue(SentinelSecurityStore.setMasterPin(context, "948271"))
        SentinelGuardService.armSentinel(context, setOf(SentinelGuardMode.CHARGER_GUARD))
        // Pre-trigger disarm is 1-tap instant
        val preTriggerDisarm = SentinelGuardService.attemptDisarm(context)
        assertTrue(preTriggerDisarm.allowed)
        assertEquals(DisarmAuthStatus.DISARMED_PRE_TRIGGER, preTriggerDisarm.status)

        // Trigger alarm
        SentinelGuardService.armSentinel(context)
        SentinelGuardService.triggerAlarmNow(context, SentinelGuardMode.CHARGER_GUARD, batteryPercent = 64)
        assertTrue(SentinelGuardService.snapshot.value.alarmActive)

        // Weak 2D face biometric MUST be rejected
        val weakAttempt = SentinelGuardService.attemptDisarm(
            context = context,
            biometricClassUsed = BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        assertFalse(weakAttempt.allowed)
        assertEquals(DisarmAuthStatus.REJECTED_WEAK_BIOMETRIC, weakAttempt.status)
        assertTrue(SentinelGuardService.snapshot.value.alarmActive)

        // Master PIN fallback MUST succeed (Zero Owner Lockout)
        val pinDisarm = SentinelGuardService.attemptDisarm(context = context, masterPinInput = "948271")
        assertTrue(pinDisarm.allowed)
        assertEquals(DisarmAuthStatus.DISARMED_MASTER_PIN, pinDisarm.status)
        assertFalse(SentinelGuardService.snapshot.value.alarmActive)

        // Strong biometric also succeeds cleanly
        SentinelGuardService.armSentinel(context)
        SentinelGuardService.triggerAlarmNow(context, SentinelGuardMode.POCKET_GUARD)
        val strongAttempt = SentinelGuardService.attemptDisarm(
            context = context,
            biometricClassUsed = BiometricManager.Authenticators.BIOMETRIC_STRONG
        )
        assertTrue(strongAttempt.allowed)
        assertEquals(DisarmAuthStatus.DISARMED_BIOMETRIC_STRONG, strongAttempt.status)

        // Mute-proof alarm watchdog clamps STREAM_ALARM back to max
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxAlarm = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        SentinelGuardService.enforceMuteProofAlarmVolume(audioManager)
        assertEquals(maxAlarm, audioManager.getStreamVolume(AudioManager.STREAM_ALARM))

        // 4. 3-Frame Sharpest Intruder Selfie + AES-256-GCM .nomedia encryption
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
            triggerMode = SentinelGuardMode.CHARGER_GUARD,
            latitude = 22.5726,
            longitude = 88.3639,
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
    // Pillar 2: Stealth SOS Voice Codeword + True 5-Min Ping + Duress Fake-Cancel
    //           + Dead-Man Check-In + <= 5% Last-Gasp SMS
    // -------------------------------------------------------------------------
    @Test
    fun pillar2_stealthSos_trueFiveMinPings_duressFakeCancel_deadManCheckIn_andLastGasp() {
        assertTrue(SentinelSecurityStore.setMasterPin(context, "112233"))
        assertTrue(SentinelSecurityStore.setDuressPin(context, "998877"))
        assertTrue(SentinelSecurityStore.setStealthVoiceCodeword(context, "lal chhata aaj"))
        assertTrue(
            SentinelSecurityStore.saveTrustedContacts(
                context,
                listOf(TrustedEmergencyContact("c1", "Maa", "+919830011223"))
            )
        )

        val sentSmsLog = CopyOnWriteArrayList<Pair<String, String>>()
        StealthSosEngine.smsDispatcherOverrideForTesting = { phone, body ->
            sentSmsLog.add(phone to body)
            true
        }

        // 1. Tile & Dead-Man default Silent Stealth
        assertEquals(SosAlertMode.SILENT_STEALTH, StealthSosEngine.resolveDefaultAlertMode(context, SosTriggerSource.QUICK_SETTINGS_TILE))
        assertEquals(SosAlertMode.SILENT_STEALTH, StealthSosEngine.resolveDefaultAlertMode(context, SosTriggerSource.DEAD_MAN_CHECK_IN))

        // 2. Voice Duress Codeword triggers silently & records 5-min OneTimeWorkRequest (never Periodic 15-min clamp)
        val matched = StealthSosEngine.checkStealthVoiceCodewordAndTrigger(
            context = context,
            utterance = "Bhai lagta hai lal chhata aaj lena padega",
            latitude = 22.5726,
            longitude = 88.3639,
            batteryPercent = 72
        )
        assertTrue(matched)
        assertTrue(StealthSosEngine.state.value.active)
        assertEquals(SosAlertMode.SILENT_STEALTH, StealthSosEngine.state.value.alertMode)
        assertEquals(300_000L, StealthSosEngine.state.value.pingIntervalMs)
        assertEquals(1, sentSmsLog.size)
        assertTrue(sentSmsLog.first().second.contains("https://maps.google.com/?q=22.572600,88.363900"))

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(SafetyCheckInWorker.UNIQUE_FIVE_MIN_PING_WORK)
            .get()
        assertFalse(workInfos.isEmpty())
        assertTrue(workInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })

        // 3. Covert Duress PIN shows "SOS Cancelled — All Safe" while keeping SOS ACTIVE covertly!
        val duressOutcome = StealthSosEngine.attemptCancelSos(context, pinInput = "998877")
        assertTrue(duressOutcome.uiShowsCancelled)
        assertFalse(duressOutcome.trulyStopped)
        assertEquals(SosCancelResultStatus.COVERT_DURESS_FAKE_CANCEL, duressOutcome.status)
        assertEquals("SOS Cancelled — All Safe", duressOutcome.uiDisplayMessage)
        assertTrue("Covert SOS must remain active under Duress PIN", StealthSosEngine.state.value.active)
        assertTrue(StealthSosEngine.state.value.covertDuressMode)

        // Periodic 5-min ping + <=5% Last-Gasp SMS still dispatch covertly
        val ping2 = StealthSosEngine.dispatchPeriodicFiveMinutePing(context, 22.5730, 88.3645, batteryPercent = 65)
        assertNotNull(ping2)
        assertEquals(2, ping2!!.sequenceNumber)
        val lastGasp = StealthSosEngine.onLowBatteryLastGasp(context, batteryPercent = 4, 22.5735, 88.3650)
        assertNotNull(lastGasp)
        assertTrue(lastGasp!!.isLastGasp)
        assertTrue(sentSmsLog.last().second.contains("LAST-GASP"))

        // 4. Genuine Master PIN truly stops SOS & cancels 5-min ping ticker
        val realCancel = StealthSosEngine.attemptCancelSos(context, pinInput = "112233")
        assertTrue(realCancel.trulyStopped)
        assertFalse(StealthSosEngine.state.value.active)
        assertEquals(SosCancelResultStatus.CANCELLED_GENUINE_MASTER_PIN, realCancel.status)

        // 5. Dead-Man Check-In missed timer fires SOS
        val checkIn = StealthSosEngine.startSafetyCheckIn(context, durationMinutes = 30)
        assertTrue(StealthSosEngine.onDeadManCheckInMissed(context, checkIn.checkInId, 22.5, 88.3, batteryPercent = 55))
        assertTrue(StealthSosEngine.state.value.active)
        assertEquals(SosTriggerSource.DEAD_MAN_CHECK_IN, StealthSosEngine.state.value.triggerSource)
    }

    // -------------------------------------------------------------------------
    // Pillar 3, 4 & 5: Intent Router, Asset Parity, Vault 2FA State, StudioPreviewCard & SecuritySentinelSheet
    // -------------------------------------------------------------------------
    @Test
    fun pillar3to5_intentRouter_registry120_bundledAssetsParity_andV65UiComponents() {
        // 1. 3-language intent routing (Hinglish, Banglish, English)
        assertEquals(V65IntentAction.ARM_SENTINEL, SentinelAndStudioIntentRouter.parse("pocket guard chalu koro").action)
        val ci = SentinelAndStudioIntentRouter.parse("25 min mein check in karna")
        assertEquals(V65IntentAction.START_SAFETY_CHECK_IN, ci.action)
        assertEquals(25, ci.checkInMinutes)
        assertEquals(V65IntentAction.CONFIRM_IM_SAFE, SentinelAndStudioIntentRouter.parse("ami safe achi").action)
        assertEquals(V65IntentAction.LOCK_PC_VAULT, SentinelAndStudioIntentRouter.parse("vault bondho koro").action)
        assertEquals(V65IntentAction.STUDIO_CREATE_PPT, SentinelAndStudioIntentRouter.parse("Q4 strategy ppt baniye dao").action)
        val edit = SentinelAndStudioIntentRouter.parse("slide 3 ko bar chart bana do and midnight navy theme")
        assertEquals(V65IntentAction.STUDIO_EDIT_PPT, edit.action)
        assertEquals(3, edit.requestedSlideIndex)
        assertEquals("bar", edit.requestedChartType)
        assertEquals("midnight_navy", edit.requestedTheme)

        // 2. Weak biometric rejected on Phone Share B release; store/ack BIP-39 one-time memory clear
        PcVaultController.storePhoneShareB(context, "dummyShareBBase64Value==")
        assertTrue(PcVaultController.hasPhoneShareB(context))
        runBlocking {
            val (allowed, msg) = PcVaultController.unlockPcVaultWithPhone2Fa(
                context = context,
                pin = "123456",
                biometricClassUsed = BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            assertFalse(allowed)
            assertTrue(msg.contains("Strong biometric", ignoreCase = true))
        }

        // 3. Asset count & canonical Rupam-Khan- installer check
        val assets = PcDaemonBundleExporter.listBundledDaemonAssets(context)
        assertEquals(33, assets.size)
        val ps1 = PcDaemonBundleExporter.readBundledAssetText(context, "install_jarvis_pc.ps1")
        assertTrue(ps1.contains("https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"))
        assertFalse(ps1.contains("Jarvis-chat-bot-"))
        assertFalse(ps1.contains("vercel.app"))

        // 4. StudioPreviewCard inline PNG render + SecuritySentinelSheet render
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
    fun securitySentinelSheet_rendersAllFourSecuritySectionsCleanly() {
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
        composeRule.onNodeWithTag("sentinel_arm_button").assertIsDisplayed()

        composeRule.onNodeWithTag("security_sentinel_sheet")
            .performScrollToNode(hasTestTag("sos_manual_trigger_button"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sos_manual_trigger_button").assertIsDisplayed()

        composeRule.onNodeWithTag("security_sentinel_sheet")
            .performScrollToNode(hasTestTag("pc_vault_panic_lock_button"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_vault_panic_lock_button").assertIsDisplayed()
    }
}
