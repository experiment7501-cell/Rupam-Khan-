package com.jarvis.assistant.sky

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.util.concurrent.atomic.AtomicLong

/**
 * Crash-safe, click-through `TYPE_ACCESSIBILITY_OVERLAY` visual spotlight ("Show me / Dikhao").
 *
 * Hard invariants:
 * - Uses ONLY the `AccessibilityService` context `WindowManager` (`TYPE_ACCESSIBILITY_OVERLAY`), never `SYSTEM_ALERT_WINDOW`.
 * - Strict flags: `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN` (never intercepts taps).
 * - All add/remove calls run strictly on `Looper.getMainLooper()`, wrapped against `WindowManager.BadTokenException`.
 * - Always cancels any prior spotlight & timer before displaying a new one.
 * - Auto-dismisses after `ttlMs` (default `6_000ms`), on app-switch (`TYPE_WINDOW_STATE_CHANGED`), and on `onDestroy()`.
 */
class VisualSpotlightOverlay(
    private val serviceProvider: () -> AccessibilityService?
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dismissGeneration = AtomicLong(0L)
    private var attachedView: View? = null
    private var attachedWm: WindowManager? = null
    private var pendingDismissRunnable: Runnable? = null

    @Volatile
    var activeSpotlight: SkyVisualSpotlightPayload? = null
        private set

    fun showSpotlight(payload: SkyVisualSpotlightPayload): Boolean {
        if (payload.right <= payload.left || payload.bottom <= payload.top) {
            return false
        }
        val clampedTtl = payload.ttlMs.coerceIn(500L, MAX_WATCHDOG_TTL_MS)
        val safePayload = payload.copy(ttlMs = clampedTtl)
        val gen = dismissGeneration.incrementAndGet()
        activeSpotlight = safePayload
        JarvisPipelineDiagnostics.recordWave6VisualSpotlightShown()

        mainHandler.post {
            if (gen != dismissGeneration.get()) return@post
            dismissOnMainThread()
            val service = serviceProvider() ?: return@post
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val view = SpotlightCanvasView(service, safePayload)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            try {
                wm.addView(view, lp)
                attachedView = view
                attachedWm = wm
                val runnable = Runnable {
                    if (gen == dismissGeneration.get()) {
                        activeSpotlight = null
                        dismissOnMainThread()
                    }
                }
                pendingDismissRunnable = runnable
                mainHandler.postDelayed(runnable, clampedTtl)
            } catch (e: WindowManager.BadTokenException) {
                JarvisPipelineDiagnostics.recordError("VisualSpotlightOverlay", "BadTokenException adding overlay", e)
                activeSpotlight = null
                attachedView = null
                attachedWm = null
            } catch (e: Throwable) {
                JarvisPipelineDiagnostics.recordError("VisualSpotlightOverlay", "Failed adding spotlight overlay", e)
                activeSpotlight = null
                attachedView = null
                attachedWm = null
            }
        }
        return true
    }

    fun isGuideMeActive(): Boolean = activeSpotlight?.mode == SpotlightMode.GUIDE_ME

    fun dismissIfGuideMeActive(reason: String = "user_tap"): Boolean {
        if (activeSpotlight?.mode != SpotlightMode.GUIDE_ME) return false
        dismiss(reason)
        return true
    }

    fun dismissForEpoch(abortedEpoch: Long, reason: String = "abort_epoch"): Boolean {
        val active = activeSpotlight ?: return false
        if (abortedEpoch > 0L && active.taskEpoch > abortedEpoch) return false
        dismiss(reason)
        return true
    }

    fun dismiss(reason: String = "manual") {
        dismissGeneration.incrementAndGet()
        activeSpotlight = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissOnMainThread()
        } else {
            mainHandler.post { dismissOnMainThread() }
        }
    }

    private fun dismissOnMainThread() {
        pendingDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDismissRunnable = null
        val view = attachedView
        val wm = attachedWm
        attachedView = null
        attachedWm = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
                runCatching { wm.removeView(view) }
            }
        }
    }

    private class SpotlightCanvasView(
        context: Context,
        private val payload: SkyVisualSpotlightPayload
    ) : View(context) {
        private val isGuide = payload.mode == SpotlightMode.GUIDE_ME
        private val accentHex = if (isGuide) "#14B8A6" else "#D96B43"
        private val glowHex = if (isGuide) "#4414B8A6" else "#44D96B43"

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            color = Color.parseColor(accentHex)
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 18f
            color = Color.parseColor(glowHex)
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = Color.parseColor("#88D96B43")
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#EA211A17")
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FAF2EA")
            textSize = 34f
            isFakeBoldText = true
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor(accentHex)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pad = 8f
            val target = RectF(
                payload.left.toFloat() - pad,
                payload.top.toFloat() - pad,
                payload.right.toFloat() + pad,
                payload.bottom.toFloat() + pad
            )
            val cx = target.centerX()
            val cy = target.centerY()

            if (isGuide) {
                // Mode B (Guide-Me / Secure-Screen Pointer): circle + arrow + label
                val radius = (maxOf(target.width(), target.height()) / 2f).coerceAtLeast(36f)
                canvas.drawCircle(cx, cy, radius, glowPaint)
                canvas.drawCircle(cx, cy, radius, ringPaint)
            } else {
                // Mode A (Auto-Act HUD): focus ring + click ripple + 2-3 word tag
                canvas.drawRoundRect(target, 20f, 20f, glowPaint)
                canvas.drawRoundRect(target, 20f, 20f, ringPaint)
                canvas.drawCircle(cx, cy, 24f, ripplePaint)
            }

            val topAnchor = if (isGuide) {
                cy - (maxOf(target.width(), target.height()) / 2f).coerceAtLeast(36f)
            } else {
                target.top
            }
            val tipY = (topAnchor - 10f).coerceAtLeast(36f)
            if (isGuide) {
                val arrow = Path().apply {
                    moveTo(cx, tipY)
                    lineTo(cx - 18f, tipY - 26f)
                    lineTo(cx + 18f, tipY - 26f)
                    close()
                }
                canvas.drawPath(arrow, arrowPaint)
            }

            val rawLabel = payload.label.trim()
            val displayLabel = if (isGuide) {
                rawLabel.take(40)
            } else {
                rawLabel.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(3).joinToString(" ")
            }
            if (displayLabel.isNotEmpty()) {
                val tw = textPaint.measureText(displayLabel)
                val pillLeft = (cx - tw / 2f - 22f).coerceAtLeast(16f)
                val pillTop = (tipY - (if (isGuide) 86f else 64f)).coerceAtLeast(16f)
                val pillRect = RectF(pillLeft, pillTop, pillLeft + tw + 44f, pillTop + 52f)
                canvas.drawRoundRect(pillRect, 26f, 26f, pillPaint)
                canvas.drawText(displayLabel, pillLeft + 22f, pillTop + 36f, textPaint)
            }
        }
    }

    companion object {
        const val MAX_WATCHDOG_TTL_MS = 6_000L
    }
}
