package com.jarvis.assistant.wave2a

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.vision.CameraVisionController
import com.jarvis.assistant.vision.HardwareTorchController
import com.jarvis.assistant.vision.ScreenVisionController
import com.jarvis.assistant.vision.VisionFrameArbitrator
import com.jarvis.assistant.voice.AdaptiveBargeInAction
import com.jarvis.assistant.voice.AdaptiveBargeInDetector
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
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
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisWave2AVoiceVisionSafetyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VisionFrameArbitrator.resetForTesting()
    }

    @After
    fun tearDown() {
        VisionFrameArbitrator.resetForTesting()
        Mockito.validateMockitoUsage()
    }

    private fun newLiveClient(clockMs: () -> Long = { 100_000L }): GeminiLiveClient {
        return GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            infiniteReconnectForCall = false,
            appContext = context,
            clockMs = clockMs
        )
    }

    @Test
    fun geminiLive_stripUnsupportedOptionalField_enforcesSchemaAuthPostSetupCapAndReset() {
        val client = newLiveClient()
        try {
            // 1. Pre-setup 1007 and unsupported-field 1008 strip ONLY the targeted optional field
            assertTrue(client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown name proactiveAudio"))
            assertEquals(1, client.optionalFieldStripAttemptsForTest())
            assertFalse("Duplicate strip of same field must NOT loop",
                client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown name proactiveAudio"))
            assertTrue(client.tryStripUnsupportedOptionalFieldOnReject(1008, "sessionResumption not supported"))
            assertEquals(2, client.optionalFieldStripAttemptsForTest())

            // 2. Auth / leaked-key / quota / transient errors must NEVER trigger optional field stripping
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1008, "API key was reported as leaked"))
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1008, "API_KEY_INVALID thinkingConfig"))
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1008, "RESOURCE_EXHAUSTED quota exceeded"))
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(429, "prefixPaddingMs rate limit"))
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1006, "Abnormal closure prefixPaddingMs"))
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1011, "Deadline expired silenceDurationMs"))

            // 3. Respect bounded retry cap (MAX_OPTIONAL_FIELD_STRIP_RETRIES = 4)
            assertTrue(client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown field contextWindowCompression"))
            assertTrue(client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown field thinkingConfig"))
            assertEquals(GeminiLiveClient.MAX_OPTIONAL_FIELD_STRIP_RETRIES, client.optionalFieldStripAttemptsForTest())
            assertFalse("Must refuse stripping once retry cap is reached",
                client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown field prefixPaddingMs"))

            // 4. Post-setupComplete rejections must NEVER strip setup fields, and setupComplete resets counter
            client.markSetupCompleteForTest(true)
            assertEquals(0, client.optionalFieldStripAttemptsForTest())
            assertFalse(client.tryStripUnsupportedOptionalFieldOnReject(1007, "Unknown field silenceDurationMs"))
        } finally {
            client.shutdown()
        }
    }

    @Test
    fun geminiLive_speechTimestampAndGapAwareOpener_respectMinGapAndSingleShot() {
        var fakeNow = 100_000L
        val client = newLiveClient(clockMs = { fakeNow })
        try {
            // Speech timestamp updated and reset cleanly on disconnect / key reset
            client.markUserSpeechDetected(100_500L)
            assertEquals(100_500L, client.getLastSpeechDetectedAtMsForTest())
            client.disconnect()
            assertEquals(0L, client.getLastSpeechDetectedAtMsForTest())

            client.notifyLocalBargeInInterrupt()
            assertEquals(100_000L, client.getLastSpeechDetectedAtMsForTest())
            client.resetForNewApiKey()
            assertEquals(0L, client.getLastSpeechDetectedAtMsForTest())

            // Brief 3s micro-reconnect must NOT trigger opener
            client.setLastSessionEndedAtMsForTest(100_000L)
            assertNull(client.consumeGapAwareOpenerIfEligible(nowMs = 103_000L, isResumedSession = false))

            // Handle-based session resumption must NOT trigger opener
            assertNull(client.consumeGapAwareOpenerIfEligible(nowMs = 130_000L, isResumedSession = true))

            // Gap >= 10s triggers single-shot opener matching register
            val opener = client.consumeGapAwareOpenerIfEligible(
                nowMs = 145_000L,
                isResumedSession = false,
                isWingmanActive = false,
                register = AssistantLanguage.BENGLISH
            )
            assertEquals("Hyan bolun?", opener)

            // Second call is suppressed by single-shot guard
            assertNull(client.consumeGapAwareOpenerIfEligible(nowMs = 160_000L, isResumedSession = false))
        } finally {
            client.shutdown()
        }
    }

    @Test
    fun adaptiveBargeIn_ignoresShortBackchannelsAndEscalatesOnSustainedSpeech() {
        val detector = AdaptiveBargeInDetector()

        // 1. Acoustic brief burst (40ms) during AI speech -> drops back to silence -> IGNORE_SHORT_BACKCHANNEL
        val b1 = detector.onCaptureFrame(
            rms = 0.22f, spectralFlatness = 0.20f, frameDurationMs = 20L,
            aiSpeaking = true, isHeadsetConnected = false, inPostSpeechEchoLockout = false, nowMs = 1_000L
        )
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, b1.action)
        val b2 = detector.onCaptureFrame(
            rms = 0.22f, spectralFlatness = 0.20f, frameDurationMs = 20L,
            aiSpeaking = true, isHeadsetConnected = false, inPostSpeechEchoLockout = false, nowMs = 1_020L
        )
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, b2.action)
        val drop = detector.onCaptureFrame(
            rms = 0.01f, spectralFlatness = 0.80f, frameDurationMs = 20L,
            aiSpeaking = true, isHeadsetConnected = false, inPostSpeechEchoLockout = false, nowMs = 1_040L
        )
        assertEquals(AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL, drop.action)
        assertEquals(40L, drop.sustainedSpeechMs)

        // 2. Transcript backchannel ("haan") during AI speech ignored under 240ms, then escalates to TRIGGER_BARGE_IN
        var sawIgnore = false
        var sawTrigger = false
        for (i in 0 until 15) {
            val eval = detector.onCaptureFrame(
                rms = 0.25f,
                spectralFlatness = 0.18f,
                frameDurationMs = 20L,
                aiSpeaking = true,
                isHeadsetConnected = true,
                inPostSpeechEchoLockout = false,
                nowMs = 2_000L + i * 20L,
                partialTranscript = if (i < 11) "haan" else "haan wait stop"
            )
            if (eval.action == AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL) sawIgnore = true
            if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                sawTrigger = true
                assertTrue(eval.sustainedSpeechMs >= AdaptiveBargeInDetector.SHORT_BACKCHANNEL_MAX_MS)
            }
        }
        assertTrue("Expected short backchannel to be ignored initially", sawIgnore)
        assertTrue("Expected continuous speech to escalate cleanly to barge-in", sawTrigger)
    }

    @Test
    fun cameraVisionController_setFrameIntervalMs_clampsSafelyAndReceivesOrchestratorUpdates() {
        val controller = CameraVisionController(context)
        try {
            assertEquals(CameraVisionController.DEFAULT_FRAME_INTERVAL_MS, controller.getFrameIntervalMs())

            controller.setFrameIntervalMs(0L)
            assertEquals(CameraVisionController.MIN_FRAME_INTERVAL_MS, controller.getFrameIntervalMs())

            controller.setFrameIntervalMs(-500L)
            assertEquals(CameraVisionController.MIN_FRAME_INTERVAL_MS, controller.getFrameIntervalMs())

            controller.setFrameIntervalMs(99_999L)
            assertEquals(CameraVisionController.MAX_FRAME_INTERVAL_MS, controller.getFrameIntervalMs())

            controller.setFrameIntervalMs(1_750L)
            assertEquals(1_750L, controller.getFrameIntervalMs())

            // Verify orchestrator listener updates interval safely with clamping
            VisionFrameArbitrator.setCameraIntervalListener { controller.setFrameIntervalMs(it) }
            VisionFrameArbitrator.setUserBaseline(com.jarvis.assistant.vision.VisionBaseline.LIVE_SCREEN_SHARE)
            VisionFrameArbitrator.updatePassiveScreenDiff(diffRatio = 0.0f, screenInteractive = true)
            assertTrue(controller.getFrameIntervalMs() in CameraVisionController.MIN_FRAME_INTERVAL_MS..CameraVisionController.MAX_FRAME_INTERVAL_MS)
        } finally {
            controller.unbind()
        }
    }

    @Test
    fun hardwareTorchController_guardsMissingFlashCameraInUseAndInvalidCameraId() {
        // 1. No flash hardware -> hasFlashHardware() == false, setTorch returns truthful failure
        val noFlashCm = Mockito.mock(CameraManager::class.java)
        val noFlashChars = Mockito.mock(CameraCharacteristics::class.java)
        Mockito.`when`(noFlashCm.cameraIdList).thenReturn(arrayOf("0"))
        Mockito.`when`(noFlashCm.getCameraCharacteristics("0")).thenReturn(noFlashChars)
        Mockito.`when`(noFlashChars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)).thenReturn(false)

        val noFlashCtx = Mockito.mock(Context::class.java)
        Mockito.`when`(noFlashCtx.applicationContext).thenReturn(noFlashCtx)
        Mockito.`when`(noFlashCtx.getSystemService(Context.CAMERA_SERVICE)).thenReturn(noFlashCm)

        val noFlashTorch = newIsolatedTorchController(noFlashCtx)
        assertFalse(noFlashTorch.hasFlashHardware())
        val (noFlashOk, noFlashMsg) = noFlashTorch.setTorch(true)
        assertFalse(noFlashOk)
        assertFalse(noFlashTorch.isTorchOn.value)
        assertTrue(noFlashMsg.contains("No rear flashlight", ignoreCase = true))

        // 2. CAMERA_IN_USE -> clean truthful failure, no crash
        // Each scenario creates fresh mocks and finishes all stubbing BEFORE constructing
        // HardwareTorchController, because its init launches a Dispatchers.IO coroutine that
        // invokes CameraManager concurrently (re-stubbing a live mock races with Mockito's
        // answersForStubbing queue and leaves UnfinishedStubbingException on the test thread).
        val busyTorch = newBackFlashTorchController(
            CameraAccessException(CameraAccessException.CAMERA_IN_USE, "internal-stack-secret")
        )
        assertTrue(busyTorch.hasFlashHardware())
        val (busyOk, busyMsg) = busyTorch.setTorch(true)
        assertFalse(busyOk)
        assertFalse(busyTorch.isTorchOn.value)
        assertFalse("Must not leak raw exception message", busyMsg.contains("internal-stack-secret"))
        assertTrue(busyMsg.contains("in use", ignoreCase = true))

        // 3. IllegalArgumentException -> clean truthful failure, no crash
        val badIdTorch = newBackFlashTorchController(IllegalArgumentException("bad cameraId secret"))
        val (badIdOk, badIdMsg) = badIdTorch.setTorch(true)
        assertFalse(badIdOk)
        assertFalse(badIdMsg.contains("bad cameraId secret"))
        assertTrue(badIdMsg.contains("does not support", ignoreCase = true))

        // 4. SecurityException -> clean truthful failure, no crash
        val secTorch = newBackFlashTorchController(SecurityException("perm secret"))
        val (secOk, secMsg) = secTorch.setTorch(true)
        assertFalse(secOk)
        assertFalse(secMsg.contains("perm secret"))
        assertTrue(secMsg.contains("permission", ignoreCase = true))
    }

    private fun newBackFlashTorchController(setTorchError: Throwable): HardwareTorchController {
        val cm = Mockito.mock(CameraManager::class.java)
        val chars = Mockito.mock(CameraCharacteristics::class.java)
        Mockito.`when`(cm.cameraIdList).thenReturn(arrayOf("0"))
        Mockito.`when`(cm.getCameraCharacteristics("0")).thenReturn(chars)
        Mockito.`when`(chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)).thenReturn(true)
        Mockito.`when`(chars.get(CameraCharacteristics.LENS_FACING)).thenReturn(CameraCharacteristics.LENS_FACING_BACK)
        Mockito.doThrow(setTorchError).`when`(cm).setTorchMode("0", true)

        val mockCtx = Mockito.mock(Context::class.java)
        Mockito.`when`(mockCtx.applicationContext).thenReturn(mockCtx)
        Mockito.`when`(mockCtx.getSystemService(Context.CAMERA_SERVICE)).thenReturn(cm)

        return newIsolatedTorchController(mockCtx)
    }

    private fun newIsolatedTorchController(mockCtx: Context): HardwareTorchController {
        val ctor = HardwareTorchController::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(mockCtx)
    }

    @Test
    fun screenVisionController_cachedFrameRespectsTtlAndClearsOnStopDetachAndRelease() {
        var fakeNow = 50_000L
        val controller = ScreenVisionController(appContext = context, clockMs = { fakeNow })

        // Fresh frame returned inside TTL window
        controller.cacheFrameForFallback("BASE64_FRESH_FRAME", capturedAtMs = 50_000L)
        fakeNow = 52_500L
        assertEquals("BASE64_FRESH_FRAME", controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))

        // Non-positive TTL rejected
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = 0L))
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = -100L))

        // Stale frame past TTL rejected & evicted
        fakeNow = 56_000L
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))

        // stop() clears cache immediately
        controller.cacheFrameForFallback("BASE64_SENSITIVE_1", capturedAtMs = 56_000L)
        assertNotNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))
        controller.stop()
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))

        // detach() clears cache immediately
        controller.cacheFrameForFallback("BASE64_SENSITIVE_2", capturedAtMs = 56_000L)
        assertNotNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))
        controller.detach()
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))

        // release() is idempotent and clears cache
        controller.cacheFrameForFallback("BASE64_SENSITIVE_3", capturedAtMs = 56_000L)
        controller.release()
        controller.release()
        assertNull(controller.getLatestCachedFrameBase64(maxAgeMs = 5_000L))
    }
}
