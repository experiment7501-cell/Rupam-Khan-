package com.jarvis.assistant.vision

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.JarvisScreenShareService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@Immutable
data class ScreenVisionState(
    val active: Boolean = false,
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    val framesStreamed: Long = 0L,
    val lastFrameAtMs: Long = 0L,
    val statusReason: String = ""
)

/**
 * Pure-Kotlin Screen Vision Controller wrapping `JarvisScreenShareService` (Android 6–16
 * `MediaProjection` + `VirtualDisplay` + `ImageReader` + 720p JPEG + pixel-delta hash gating)
 * and Android 11+ `JarvisAccessibilityService` fallback streaming.
 *
 * All frames are dispatched off the main/capture threads on `Dispatchers.Default` using a
 * `Channel.CONFLATED` drop-oldest buffer synchronized with `ScreenVisionGate`.
 */
class ScreenVisionController(
    private val appContext: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    data class CachedScreenFrame(
        val base64Jpeg: String,
        val capturedAtMs: Long
    )

    private data class ScreenFramePacket(
        val base64Jpeg: String,
        val screenWidth: Int,
        val screenHeight: Int,
        val timestampMs: Long,
        val generationId: Long
    )

    private val dispatchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val frameChannel = Channel<ScreenFramePacket>(Channel.CONFLATED)
    private val released = AtomicBoolean(false)
    private val latestCachedFrame = AtomicReference<CachedScreenFrame?>(null)

    private val _state = MutableStateFlow(
        ScreenVisionState(active = JarvisScreenShareService.isRunning())
    )
    val state: StateFlow<ScreenVisionState> = _state.asStateFlow()
    val gateState: StateFlow<ScreenVisionGateState> = ScreenVisionGate.state

    private val frameCounter = AtomicLong(0L)
    private val usingA11yStream = AtomicBoolean(false)

    @Volatile
    private var previousFrameBytes: ByteArray? = null

    @Volatile
    private var onFrameCallback: ((String) -> Unit)? = null

    @Volatile
    private var onStateChangedCallback: ((Boolean, String) -> Unit)? = null

    private val trimHook: () -> Unit = {
        latestCachedFrame.set(null)
        previousFrameBytes = null
        if (!ScreenVisionGate.isScreenVisionStreamActive()) {
            while (frameChannel.tryReceive().isSuccess) {
                // Drain queued idle decode frames immediately on TRIM_MEMORY_UI_HIDDEN
            }
        }
    }

    init {
        com.jarvis.assistant.diagnostics.MemoryTrimCoordinator.registerUiHiddenHook(trimHook)
        dispatchScope.launch {
            for (packet in frameChannel) {
                if (ScreenVisionGate.isPaused() || packet.generationId != ScreenVisionGate.currentGeneration()) {
                    continue
                }
                if (VisionFrameArbitrator.isPrivacyBlackoutActive()) {
                    latestCachedFrame.set(null)
                    continue
                }
                val fgPkg = runCatching { JarvisAccessibilityService.getInstance()?.foregroundPackageName }.getOrNull()
                val rawBytes = runCatching {
                    android.util.Base64.decode(packet.base64Jpeg, android.util.Base64.DEFAULT)
                }.getOrNull()
                val decodedBitmap = rawBytes?.let {
                    runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
                }
                val isHighRiskPkg = !fgPkg.isNullOrBlank() &&
                    com.jarvis.assistant.privacy.PrivacyShieldFirewall.checkPreCaptureAllowed(packageName = fgPkg).action !=
                    com.jarvis.assistant.privacy.PrivacyShieldAction.ALLOW
                val inspection = com.jarvis.assistant.privacy.PrivacyShieldFirewall.inspectAndSanitizeFrame(
                    bitmap = decodedBitmap,
                    regions = emptyList(),
                    packageName = fgPkg,
                    highRiskContextActive = isHighRiskPkg
                )
                if (inspection.action == com.jarvis.assistant.privacy.PrivacyShieldAction.HARD_DROP_FRAME ||
                    inspection.action == com.jarvis.assistant.privacy.PrivacyShieldAction.BLOCK_PRE_CAPTURE ||
                    inspection.action == com.jarvis.assistant.privacy.PrivacyShieldAction.PAUSED_BY_USER
                ) {
                    latestCachedFrame.set(null)
                    VisionFrameArbitrator.reportSecureWindowBlackout(inspection.action.name)
                    decodedBitmap?.takeIf { !it.isRecycled }?.recycle()
                    continue
                } else if (VisionFrameArbitrator.isPrivacyBlackoutActive()) {
                    VisionFrameArbitrator.clearPrivacyBlackout()
                }
                var shouldEmit = true
                if (rawBytes != null) {
                    val diff = VisionFrameArbitrator.computeSampledDiffRatio(previousFrameBytes, rawBytes)
                    previousFrameBytes = rawBytes
                    shouldEmit = VisionFrameArbitrator.shouldEmitFrameForDiff(diff)
                    VisionFrameArbitrator.updatePassiveScreenDiff(diffRatio = diff, screenInteractive = true)
                }
                val ocrTimedOutAllow = inspection.reason == "layer3_ocr_timeout_allow_non_high_risk"
                val payloadB64 = if (inspection.action == com.jarvis.assistant.privacy.PrivacyShieldAction.MASK_OTP_IN_FRAME &&
                    inspection.redactedBitmap != null
                ) {
                    val out = java.io.ByteArrayOutputStream()
                    inspection.redactedBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, out)
                    if (inspection.redactedBitmap !== decodedBitmap && !inspection.redactedBitmap.isRecycled) {
                        inspection.redactedBitmap.recycle()
                    }
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                } else {
                    packet.base64Jpeg
                }
                if (!ocrTimedOutAllow) {
                    decodedBitmap?.takeIf { !it.isRecycled }?.recycle()
                }

                cacheFrameForFallback(payloadB64, packet.timestampMs)
                VisionFrameArbitrator.recordAutomationFrame(payloadB64, packet.timestampMs)

                val count = frameCounter.incrementAndGet()
                _state.update {
                    it.copy(
                        active = true,
                        screenWidth = packet.screenWidth,
                        screenHeight = packet.screenHeight,
                        framesStreamed = count,
                        lastFrameAtMs = packet.timestampMs
                    )
                }
                if (shouldEmit &&
                    !ScreenVisionGate.isPaused() &&
                    !VisionFrameArbitrator.isWsScreenPushPaused() &&
                    !VisionFrameArbitrator.isPrivacyBlackoutActive() &&
                    packet.generationId == ScreenVisionGate.currentGeneration()
                ) {
                    onFrameCallback?.invoke(payloadB64)
                }
            }
        }
    }

    internal fun cacheFrameForFallback(base64Jpeg: String, capturedAtMs: Long = clockMs()) {
        if (base64Jpeg.isBlank() || capturedAtMs <= 0L) return
        latestCachedFrame.set(CachedScreenFrame(base64Jpeg = base64Jpeg, capturedAtMs = capturedAtMs))
    }

    internal fun clearCachedFrame() {
        latestCachedFrame.set(null)
    }

    fun attachListeners(
        onScreenFrameBase64: (String) -> Unit,
        onStateChanged: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        onFrameCallback = onScreenFrameBase64
        onStateChangedCallback = onStateChanged

        JarvisScreenShareService.setFrameListener(object : JarvisScreenShareService.FrameListener {
            override fun onScreenFrame(
                base64Jpeg: String,
                screenWidth: Int,
                screenHeight: Int,
                timestampMs: Long
            ) {
                if (ScreenVisionGate.isPaused() || base64Jpeg.isBlank()) return
                frameChannel.trySend(
                    ScreenFramePacket(
                        base64Jpeg = base64Jpeg,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        timestampMs = timestampMs,
                        generationId = ScreenVisionGate.currentGeneration()
                    )
                )
            }

            override fun onScreenShareStateChanged(active: Boolean, reason: String) {
                if (!active) {
                    latestCachedFrame.set(null)
                    frameCounter.set(0L)
                    previousFrameBytes = null
                }
                val streamStillActive = active || usingA11yStream.get()
                ScreenVisionGate.setScreenVisionStreamActive(streamStillActive)
                if (streamStillActive) {
                    VisionFrameArbitrator.setUserBaseline(VisionBaseline.LIVE_SCREEN_SHARE)
                } else if (VisionFrameArbitrator.state.value.userBaseline == VisionBaseline.LIVE_SCREEN_SHARE) {
                    VisionFrameArbitrator.setUserBaseline(VisionBaseline.NONE)
                }
                _state.update {
                    it.copy(
                        active = streamStillActive,
                        framesStreamed = if (streamStillActive) it.framesStreamed else 0L,
                        statusReason = reason
                    )
                }
                runCatching {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordVisionActive(streamStillActive)
                }
                onStateChangedCallback?.invoke(streamStillActive, reason)
            }
        })
    }

    fun startWithProjectionResult(
        resultCode: Int,
        resultData: Intent,
        intervalMs: Long = DEFAULT_INTERVAL_MS
    ) {
        frameCounter.set(0L)
        previousFrameBytes = null
        ScreenVisionGate.setScreenVisionStreamActive(true)
        VisionFrameArbitrator.requestImmediateKeyframe()
        VisionFrameArbitrator.setUserBaseline(VisionBaseline.LIVE_SCREEN_SHARE)
        val clampedInterval = intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        val svcIntent = Intent(appContext, JarvisScreenShareService::class.java).apply {
            action = JarvisScreenShareService.ACTION_START
            putExtra(JarvisScreenShareService.EXTRA_RESULT_CODE, resultCode)
            putExtra(JarvisScreenShareService.EXTRA_RESULT_DATA, resultData)
            putExtra(JarvisScreenShareService.EXTRA_INTERVAL_MS, clampedInterval)
        }
        ContextCompat.startForegroundService(appContext, svcIntent)
    }

    fun startAccessibilityStream(intervalMs: Long = 1600L): Boolean {
        val a11y = JarvisAccessibilityService.getInstance() ?: return false
        val started = a11y.startAccessibilityScreenStream(
            intervalMs.coerceIn(1200L, MAX_INTERVAL_MS),
            JarvisAccessibilityService.StreamFrameCallback { base64Jpeg, screenWidth, screenHeight, _, timestampMs ->
                if (ScreenVisionGate.isPaused() || base64Jpeg.isNullOrBlank()) return@StreamFrameCallback
                frameChannel.trySend(
                    ScreenFramePacket(
                        base64Jpeg = base64Jpeg,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        timestampMs = timestampMs,
                        generationId = ScreenVisionGate.currentGeneration()
                    )
                )
            }
        )
        if (started) {
            usingA11yStream.set(true)
            previousFrameBytes = null
            VisionFrameArbitrator.requestImmediateKeyframe()
            ScreenVisionGate.setScreenVisionStreamActive(true)
            _state.update {
                it.copy(active = true, statusReason = "Accessibility Screen Vision")
            }
            onStateChangedCallback?.invoke(true, "Accessibility Screen Vision")
        }
        return started
    }

    fun stopAccessibilityStream() {
        val wasA11y = usingA11yStream.getAndSet(false)
        runCatching { JarvisAccessibilityService.getInstance()?.stopAccessibilityScreenStream() }
        val projectionActive = JarvisScreenShareService.isRunning()
        ScreenVisionGate.setScreenVisionStreamActive(projectionActive)
        if (wasA11y && !projectionActive) {
            frameCounter.set(0L)
            _state.update {
                it.copy(active = false, framesStreamed = 0L, statusReason = "Stopped")
            }
            onStateChangedCallback?.invoke(false, "Stopped")
        }
    }

    fun stop() {
        stopAccessibilityStream()
        if (JarvisScreenShareService.isRunning()) {
            val intent = Intent(appContext, JarvisScreenShareService::class.java).apply {
                action = JarvisScreenShareService.ACTION_STOP
            }
            runCatching { appContext.startService(intent) }
        }
        ScreenVisionGate.setScreenVisionStreamActive(false)
        ScreenVisionGate.forceReset()
        VisionFrameArbitrator.clearPrivacyBlackout()
        if (VisionFrameArbitrator.state.value.userBaseline == VisionBaseline.LIVE_SCREEN_SHARE) {
            VisionFrameArbitrator.setUserBaseline(VisionBaseline.NONE)
        }
        latestCachedFrame.set(null)
        previousFrameBytes = null
        frameCounter.set(0L)
        _state.update {
            it.copy(active = false, framesStreamed = 0L, statusReason = "Stopped")
        }
        onStateChangedCallback?.invoke(false, "Stopped")
    }

    fun getLatestCachedFrameBase64(maxAgeMs: Long = DEFAULT_CACHE_TTL_MS): String? {
        if (maxAgeMs <= 0L) return null
        val snap = latestCachedFrame.get()
        if (snap != null) {
            val ageMs = clockMs() - snap.capturedAtMs
            if (ageMs in 0L..maxAgeMs && snap.base64Jpeg.isNotBlank()) {
                return snap.base64Jpeg
            }
            if (ageMs > maxAgeMs || ageMs < 0L) {
                latestCachedFrame.compareAndSet(snap, null)
            }
        }
        return JarvisScreenShareService.getLatestFrameBase64(maxAgeMs)
    }

    fun detach() {
        stopAccessibilityStream()
        latestCachedFrame.set(null)
        previousFrameBytes = null
        onFrameCallback = null
        onStateChangedCallback = null
        JarvisScreenShareService.setFrameListener(null)
    }

    /**
     * Idempotent full teardown releasing scope, channel, listeners, and any cached screenshot in RAM.
     */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        com.jarvis.assistant.diagnostics.MemoryTrimCoordinator.unregisterUiHiddenHook(trimHook)
        stop()
        detach()
        runCatching { frameChannel.close() }
        runCatching { dispatchScope.cancel() }
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 1000L
        const val MIN_INTERVAL_MS = 500L
        const val MAX_INTERVAL_MS = 5000L
        const val DEFAULT_CACHE_TTL_MS = 5_000L
    }
}
