package com.jarvis.assistant.vision

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisScreenShareService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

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
 * `MediaProjection` + `VirtualDisplay` + `ImageReader` + 720p JPEG + pixel-delta hash gating).
 *
 * Exposes an `@Immutable` StateFlow for 120Hz Compose UI badges and dispatches throttled
 * delta-filtered JPEG frames directly into Gemini Live without blocking the main thread.
 */
class ScreenVisionController(private val appContext: Context) {

    private val _state = MutableStateFlow(
        ScreenVisionState(active = JarvisScreenShareService.isRunning())
    )
    val state: StateFlow<ScreenVisionState> = _state.asStateFlow()

    private val frameCounter = AtomicLong(0L)

    @Volatile
    private var onFrameCallback: ((String) -> Unit)? = null

    @Volatile
    private var onStateChangedCallback: ((Boolean, String) -> Unit)? = null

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
                val count = frameCounter.incrementAndGet()
                _state.update {
                    it.copy(
                        active = true,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        framesStreamed = count,
                        lastFrameAtMs = timestampMs
                    )
                }
                onFrameCallback?.invoke(base64Jpeg)
            }

            override fun onScreenShareStateChanged(active: Boolean, reason: String) {
                if (!active) {
                    frameCounter.set(0L)
                }
                _state.update {
                    it.copy(
                        active = active,
                        framesStreamed = if (active) it.framesStreamed else 0L,
                        statusReason = reason
                    )
                }
                onStateChangedCallback?.invoke(active, reason)
            }
        })
    }

    fun startWithProjectionResult(
        resultCode: Int,
        resultData: Intent,
        intervalMs: Long = DEFAULT_INTERVAL_MS
    ) {
        frameCounter.set(0L)
        val clampedInterval = intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        val svcIntent = Intent(appContext, JarvisScreenShareService::class.java).apply {
            action = JarvisScreenShareService.ACTION_START
            putExtra(JarvisScreenShareService.EXTRA_RESULT_CODE, resultCode)
            putExtra(JarvisScreenShareService.EXTRA_RESULT_DATA, resultData)
            putExtra(JarvisScreenShareService.EXTRA_INTERVAL_MS, clampedInterval)
        }
        ContextCompat.startForegroundService(appContext, svcIntent)
    }

    fun stop() {
        val intent = Intent(appContext, JarvisScreenShareService::class.java).apply {
            action = JarvisScreenShareService.ACTION_STOP
        }
        runCatching { appContext.startService(intent) }
        frameCounter.set(0L)
        _state.update {
            it.copy(active = false, framesStreamed = 0L, statusReason = "Stopped by user")
        }
    }

    fun getLatestCachedFrameBase64(maxAgeMs: Long = 5_000L): String? {
        return JarvisScreenShareService.getLatestFrameBase64(maxAgeMs)
    }

    fun detach() {
        onFrameCallback = null
        onStateChangedCallback = null
        JarvisScreenShareService.setFrameListener(null)
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 1000L
        const val MIN_INTERVAL_MS = 500L
        const val MAX_INTERVAL_MS = 5000L
    }
}
