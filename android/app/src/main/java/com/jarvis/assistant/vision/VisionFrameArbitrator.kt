package com.jarvis.assistant.vision

import androidx.compose.runtime.Immutable
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.JarvisScreenShareService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

enum class VisionBaseline {
    NONE,
    LIVE_SCREEN_SHARE,
    LIVE_CAMERA
}

enum class VisionAutomationMode {
    IDLE,
    CASE_A_REUSE_PROJECTION,
    CASE_B_ACCESSIBILITY_SCREENSHOT,
    CASE_C_PAUSED_CAMERA
}

@Immutable
data class VisionArbitratorState(
    val userBaseline: VisionBaseline = VisionBaseline.NONE,
    val activeMode: VisionAutomationMode = VisionAutomationMode.IDLE,
    val activeLeaseId: Long = 0L,
    val activeReason: String = "",
    val effectiveFps: Float = 0f,
    val wsScreenPushPaused: Boolean = false,
    val cameraPausedForAutomation: Boolean = false,
    val privacyBlackoutActive: Boolean = false,
    val lastDiffRatio: Float = 0f,
    val lastBlocker: String = ""
)

sealed class AutomationLeaseOutcome<out T> {
    data class Completed<T>(val value: T) : AutomationLeaseOutcome<T>()
    data class Blocked(
        val code: String,
        val message: String,
        val openAccessibilitySettingsRecommended: Boolean = false
    ) : AutomationLeaseOutcome<Nothing>()
    data object TimedOut : AutomationLeaseOutcome<Nothing>()
    data object CancelledByReplacement : AutomationLeaseOutcome<Nothing>()
}

/**
 * Single-producer Vision Arbitrator unifying Live Screen Sharing, Live Camera, and
 * closed-loop UI automation across Live Voice and Text Chat.
 *
 * Guarantees:
 * - User-owned [VisionBaseline] is immutable during automation and restored unconditionally in `finally`.
 * - Single-flight cancel-and-replace automation lease prevents two automation loops from colliding.
 * - Case A (MediaProjection ON): reuses active stream up to `2 FPS` burst, pauses raw Live WS pushing
 *   during in-flight `toolCall`, handles mid-task `onStop()` downgrade cleanly to Case B.
 * - Case B (MediaProjection OFF): verifies live Accessibility connection upfront, enforces `<= 1 FPS`
 *   (`>= 1100ms`) screenshot cadence with `0 FPS` after completion.
 * - Case C (Live Camera ON): pauses camera frame injection during UI automation and resumes in `finally`.
 * - Privacy Shield / `FLAG_SECURE` immediately enforces `0 FPS` blackout.
 */
object VisionFrameArbitrator {

    const val PASSIVE_ACTIVE_FPS = 1.0f
    const val PASSIVE_STATIC_FPS = 0.2f
    const val PASSIVE_DIFF_THRESHOLD = 0.03f
    const val PASSIVE_ACTIVE_INTERVAL_MS = 1_000L
    const val PASSIVE_STATIC_INTERVAL_MS = 5_000L

    const val CASE_A_BURST_FPS = 2.0f
    const val CASE_A_BURST_INTERVAL_MS = 500L
    const val CASE_A_DIFF_THRESHOLD = 0.025f

    const val CASE_B_MIN_SCREENSHOT_INTERVAL_MS = 1_100L
    const val CASE_B_MAX_FPS = 0.90f

    const val AUTOMATION_MAX_DURATION_MS = 45_000L
    const val MAX_BOUNDED_RETRIES = 3
    const val MAX_FRAME_DIMENSION_PX = 768
    const val JPEG_QUALITY_PCT = 60

    private val FAST_SCROLL_ACTIONS = setOf(
        "scroll", "scroll_down", "scroll_up",
        "swipe", "swipe_left", "swipe_right",
        "next_reel", "prev_reel"
    )

    private val lock = Any()
    private val leaseCounter = AtomicLong(0L)

    @Volatile
    private var activeLeaseJob: Job? = null

    @Volatile
    private var lastCaseBScreenshotMs: Long = 0L

    @Volatile
    private var lastAutomationFrameB64: String? = null

    @Volatile
    private var lastAutomationFrameAtMs: Long = 0L

    @Volatile
    private var lastMediaProjectionOnStopCallback: (() -> Unit)? = null

    @Volatile
    private var forceFirstFramePending: Boolean = false

    @Volatile
    private var cameraIntervalListener: ((Long) -> Unit)? = null

    @JvmStatic
    fun setCameraIntervalListener(listener: ((Long) -> Unit)?) {
        cameraIntervalListener = listener
    }

    private val _state = MutableStateFlow(VisionArbitratorState())
    val state: StateFlow<VisionArbitratorState> = _state.asStateFlow()

    @JvmStatic
    fun isFastScrollOrReelCommand(action: String): Boolean {
        return action.trim().lowercase() in FAST_SCROLL_ACTIONS
    }

    @JvmStatic
    fun isWsScreenPushPaused(): Boolean = _state.value.wsScreenPushPaused

    @JvmStatic
    fun isCameraPausedForAutomation(): Boolean = _state.value.cameraPausedForAutomation

    @JvmStatic
    fun isPrivacyBlackoutActive(): Boolean = _state.value.privacyBlackoutActive

    @JvmStatic
    fun setUserBaseline(baseline: VisionBaseline) {
        synchronized(lock) {
            val cur = _state.value
            val nextFps = if (cur.activeLeaseId > 0L) {
                cur.effectiveFps
            } else {
                baselinePassiveFps(baseline, cur.privacyBlackoutActive)
            }
            _state.value = cur.copy(
                userBaseline = baseline,
                effectiveFps = nextFps
            )
            if (cur.activeLeaseId == 0L && baseline == VisionBaseline.LIVE_SCREEN_SHARE && !cur.privacyBlackoutActive) {
                forceFirstFramePending = true
                applyProjectionIntervalSafe(PASSIVE_ACTIVE_INTERVAL_MS)
            }
        }
    }

    @JvmStatic
    fun requestImmediateKeyframe() {
        forceFirstFramePending = true
    }

    /**
     * On-Demand Watch Mode gate:
     * Always emits 1 immediate keyframe on start/query (`forceFirstFramePending = true`),
     * then suppresses duplicate static frames (0 frames emitted when `diffRatio <= CASE_A_DIFF_THRESHOLD`).
     */
    @JvmStatic
    fun shouldEmitFrameForDiff(diffRatio: Float, threshold: Float = CASE_A_DIFF_THRESHOLD): Boolean {
        synchronized(lock) {
            if (_state.value.privacyBlackoutActive) return false
            if (forceFirstFramePending) {
                forceFirstFramePending = false
                return true
            }
            return diffRatio > threshold
        }
    }

    @JvmStatic
    fun updatePassiveScreenDiff(diffRatio: Float, screenInteractive: Boolean = true): Float {
        synchronized(lock) {
            val cur = _state.value
            if (!screenInteractive || cur.privacyBlackoutActive) {
                _state.value = cur.copy(effectiveFps = 0f, lastDiffRatio = diffRatio)
                return 0f
            }
            if (cur.activeLeaseId > 0L) {
                val targetFps = when (cur.activeMode) {
                    VisionAutomationMode.CASE_A_REUSE_PROJECTION ->
                        if (diffRatio > CASE_A_DIFF_THRESHOLD) CASE_A_BURST_FPS else PASSIVE_ACTIVE_FPS
                    VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT -> CASE_B_MAX_FPS
                    else -> 0f
                }
                _state.value = cur.copy(effectiveFps = targetFps, lastDiffRatio = diffRatio)
                if (cur.activeMode == VisionAutomationMode.CASE_A_REUSE_PROJECTION) {
                    applyProjectionIntervalSafe(if (diffRatio > CASE_A_DIFF_THRESHOLD) CASE_A_BURST_INTERVAL_MS else PASSIVE_ACTIVE_INTERVAL_MS)
                }
                return targetFps
            }
            if (cur.userBaseline != VisionBaseline.LIVE_SCREEN_SHARE) {
                _state.value = cur.copy(effectiveFps = 0f, lastDiffRatio = diffRatio)
                return 0f
            }
            val fps = if (diffRatio > PASSIVE_DIFF_THRESHOLD) PASSIVE_ACTIVE_FPS else PASSIVE_STATIC_FPS
            val intervalMs = if (diffRatio > PASSIVE_DIFF_THRESHOLD) PASSIVE_ACTIVE_INTERVAL_MS else PASSIVE_STATIC_INTERVAL_MS
            _state.value = cur.copy(effectiveFps = fps, lastDiffRatio = diffRatio)
            applyProjectionIntervalSafe(intervalMs)
            return fps
        }
    }

    @JvmStatic
    fun reportSecureWindowBlackout(reason: String = "FLAG_SECURE window detected") {
        synchronized(lock) {
            _state.value = _state.value.copy(
                privacyBlackoutActive = true,
                effectiveFps = 0f,
                lastBlocker = reason
            )
            lastAutomationFrameB64 = null
            lastAutomationFrameAtMs = 0L
        }
    }

    @JvmStatic
    fun clearPrivacyBlackout() {
        synchronized(lock) {
            val cur = _state.value
            if (!cur.privacyBlackoutActive) return
            val restoredFps = if (cur.activeLeaseId > 0L) {
                when (cur.activeMode) {
                    VisionAutomationMode.CASE_A_REUSE_PROJECTION -> CASE_A_BURST_FPS
                    VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT -> CASE_B_MAX_FPS
                    else -> 0f
                }
            } else {
                baselinePassiveFps(cur.userBaseline, false)
            }
            _state.value = cur.copy(
                privacyBlackoutActive = false,
                effectiveFps = restoredFps,
                lastBlocker = ""
            )
        }
    }

    @JvmStatic
    fun recordAutomationFrame(base64Jpeg: String, nowMs: Long = System.currentTimeMillis()) {
        if (base64Jpeg.isBlank() || _state.value.privacyBlackoutActive) return
        lastAutomationFrameB64 = base64Jpeg
        lastAutomationFrameAtMs = nowMs
    }

    @JvmStatic
    fun latestAutomationFrame(maxAgeMs: Long = 3_000L): String? {
        if (_state.value.privacyBlackoutActive) return null
        val b64 = lastAutomationFrameB64 ?: return null
        if (maxAgeMs > 0L && (System.currentTimeMillis() - lastAutomationFrameAtMs) > maxAgeMs) return null
        return b64
    }

    /**
     * Checks Case B OS-safe `<= 1 FPS` (`>= 1100ms`) cadence gate for `takeScreenshot()`.
     */
    @JvmStatic
    fun tryAcquireCaseBScreenshotSlot(nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(lock) {
            if (_state.value.privacyBlackoutActive) return false
            if (nowMs - lastCaseBScreenshotMs < CASE_B_MIN_SCREENSHOT_INTERVAL_MS) {
                return false
            }
            lastCaseBScreenshotMs = nowMs
            return true
        }
    }

    /**
     * Called from `JarvisScreenShareService` when `MediaProjection.Callback.onStop()` fires mid-task.
     * Seamlessly downgrades Case A -> Case B without crashing or dropping the active automation lease.
     */
    @JvmStatic
    fun onMediaProjectionStoppedMidTask() {
        val cb: (() -> Unit)?
        synchronized(lock) {
            val cur = _state.value
            val wasCaseA = cur.activeLeaseId > 0L && cur.activeMode == VisionAutomationMode.CASE_A_REUSE_PROJECTION
            _state.value = cur.copy(
                userBaseline = if (cur.userBaseline == VisionBaseline.LIVE_SCREEN_SHARE) VisionBaseline.NONE else cur.userBaseline,
                activeMode = if (wasCaseA) VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT else cur.activeMode,
                effectiveFps = if (wasCaseA && !cur.privacyBlackoutActive) CASE_B_MAX_FPS else 0f
            )
            cb = lastMediaProjectionOnStopCallback
        }
        cb?.invoke()
    }

    @JvmStatic
    fun setOnMediaProjectionStoppedListener(listener: (() -> Unit)?) {
        lastMediaProjectionOnStopCallback = listener
    }

    /**
     * Single-flight cancel-and-replace automation lease.
     * Always restores the immutable [VisionBaseline] in `finally` regardless of outcome.
     */
    suspend fun <T> withAutomationLease(
        reason: String,
        requiresAccessibilityWhenNoProjection: Boolean = true,
        isProjectionActiveOverride: Boolean? = null,
        isAccessibilityConnectedOverride: Boolean? = null,
        timeoutMs: Long = AUTOMATION_MAX_DURATION_MS,
        block: suspend (leaseMode: VisionAutomationMode) -> T
    ): AutomationLeaseOutcome<T> {
        val projectionActive = isProjectionActiveOverride ?: JarvisScreenShareService.isRunning()
        val a11yConnected = isAccessibilityConnectedOverride ?: (JarvisAccessibilityService.getInstance() != null)

        if (!projectionActive && requiresAccessibilityWhenNoProjection && !a11yConnected) {
            synchronized(lock) {
                _state.value = _state.value.copy(
                    lastBlocker = "ACCESSIBILITY_REQUIRED"
                )
            }
            return AutomationLeaseOutcome.Blocked(
                code = "ACCESSIBILITY_REQUIRED",
                message = "Accessibility service band hai. Automation ke liye Settings mein JARVIS Accessibility enable karein.",
                openAccessibilitySettingsRecommended = true
            )
        }

        // Cancel any prior in-flight automation lease so two loops never collide
        val priorJob: Job?
        val myJob = currentCoroutineContext()[Job]
        val leaseId: Long
        val mode: VisionAutomationMode
        val gateToken = ScreenVisionGate.acquirePause(reason)

        synchronized(lock) {
            priorJob = activeLeaseJob
            activeLeaseJob = myJob
            leaseId = leaseCounter.incrementAndGet()
            val cur = _state.value
            mode = when {
                projectionActive -> VisionAutomationMode.CASE_A_REUSE_PROJECTION
                cur.userBaseline == VisionBaseline.LIVE_CAMERA -> VisionAutomationMode.CASE_C_PAUSED_CAMERA
                else -> VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT
            }
            val burstFps = if (cur.privacyBlackoutActive) {
                0f
            } else {
                when (mode) {
                    VisionAutomationMode.CASE_A_REUSE_PROJECTION -> CASE_A_BURST_FPS
                    VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT -> CASE_B_MAX_FPS
                    VisionAutomationMode.CASE_C_PAUSED_CAMERA -> if (a11yConnected) CASE_B_MAX_FPS else 0f
                    VisionAutomationMode.IDLE -> 0f
                }
            }
            _state.value = cur.copy(
                activeLeaseId = leaseId,
                activeMode = mode,
                activeReason = reason,
                effectiveFps = burstFps,
                wsScreenPushPaused = true,
                cameraPausedForAutomation = cur.userBaseline == VisionBaseline.LIVE_CAMERA,
                lastBlocker = ""
            )
            if (mode == VisionAutomationMode.CASE_A_REUSE_PROJECTION) {
                applyProjectionIntervalSafe(CASE_A_BURST_INTERVAL_MS)
            }
        }

        if (priorJob != null && priorJob !== myJob && priorJob.isActive) {
            priorJob.cancel(CancellationException("Replaced by newer automation command: $reason"))
        }

        return try {
            val result = withTimeoutOrNull(timeoutMs.coerceIn(1_000L, AUTOMATION_MAX_DURATION_MS)) {
                block(mode)
            }
            if (result == null) {
                AutomationLeaseOutcome.TimedOut
            } else {
                AutomationLeaseOutcome.Completed(result)
            }
        } catch (ce: CancellationException) {
            // If replaced by another lease, return clean outcome only if caller didn't cancel externally
            val replaced = synchronized(lock) { _state.value.activeLeaseId != leaseId }
            if (replaced) AutomationLeaseOutcome.CancelledByReplacement else throw ce
        } finally {
            ScreenVisionGate.releasePause(gateToken)
            synchronized(lock) {
                val cur = _state.value
                if (cur.activeLeaseId == leaseId) {
                    if (activeLeaseJob === myJob) activeLeaseJob = null
                    val restoredFps = baselinePassiveFps(cur.userBaseline, cur.privacyBlackoutActive)
                    _state.value = cur.copy(
                        activeLeaseId = 0L,
                        activeMode = VisionAutomationMode.IDLE,
                        activeReason = "",
                        effectiveFps = restoredFps,
                        wsScreenPushPaused = false,
                        cameraPausedForAutomation = false
                    )
                    if (cur.userBaseline == VisionBaseline.LIVE_SCREEN_SHARE && !cur.privacyBlackoutActive) {
                        applyProjectionIntervalSafe(PASSIVE_ACTIVE_INTERVAL_MS)
                    }
                }
            }
        }
    }

    /**
     * Orientation-safe coordinate scaling from downscaled frame coords (e.g. 768px portrait/landscape)
     * back to exact live display pixels.
     */
    @JvmStatic
    fun mapFrameCoordToDisplay(
        frameX: Float,
        frameY: Float,
        frameWidth: Int,
        frameHeight: Int,
        displayWidth: Int,
        displayHeight: Int
    ): Pair<Int, Int> {
        val fw = frameWidth.coerceAtLeast(1).toFloat()
        val fh = frameHeight.coerceAtLeast(1).toFloat()
        val dw = displayWidth.coerceAtLeast(1).toFloat()
        val dh = displayHeight.coerceAtLeast(1).toFloat()
        val mappedX = ((frameX / fw) * dw).toInt().coerceIn(0, (dw - 1f).toInt())
        val mappedY = ((frameY / fh) * dh).toInt().coerceIn(0, (dh - 1f).toInt())
        return mappedX to mappedY
    }

    /**
     * Lightweight deterministic perceptual diff over sampled frame bytes (`0f..1f`).
     */
    @JvmStatic
    fun computeSampledDiffRatio(prevBytes: ByteArray?, currentBytes: ByteArray): Float {
        if (prevBytes == null || prevBytes.isEmpty() || currentBytes.isEmpty()) return 1f
        val len = minOf(prevBytes.size, currentBytes.size)
        val samples = 128
        val step = (len / samples).coerceAtLeast(1)
        var changed = 0
        var total = 0
        var idx = 0
        while (idx < len) {
            val a = prevBytes[idx].toInt() and 0xFF
            val b = currentBytes[idx].toInt() and 0xFF
            if (abs(a - b) > 10) changed++
            total++
            idx += step
        }
        return if (total == 0) 0f else (changed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    @JvmStatic
    fun resetForTesting() {
        synchronized(lock) {
            activeLeaseJob = null
            lastCaseBScreenshotMs = 0L
            lastAutomationFrameB64 = null
            lastAutomationFrameAtMs = 0L
            lastMediaProjectionOnStopCallback = null
            forceFirstFramePending = false
            cameraIntervalListener = null
            _state.value = VisionArbitratorState()
        }
        ScreenVisionGate.forceReset()
    }

    private fun baselinePassiveFps(baseline: VisionBaseline, blackout: Boolean): Float {
        if (blackout) return 0f
        return when (baseline) {
            VisionBaseline.LIVE_SCREEN_SHARE -> PASSIVE_ACTIVE_FPS
            VisionBaseline.LIVE_CAMERA -> PASSIVE_ACTIVE_FPS
            VisionBaseline.NONE -> 0f
        }
    }

    private fun applyProjectionIntervalSafe(intervalMs: Long) {
        runCatching {
            JarvisScreenShareService.setCaptureIntervalMs(intervalMs)
        }
        runCatching {
            cameraIntervalListener?.invoke(intervalMs)
        }
    }
}
