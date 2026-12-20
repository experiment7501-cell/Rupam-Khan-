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
        val gen = dismissGeneration.incrementAndGet()
        activeSpotlight = payload
        JarvisPipelineDiagnostics.recordWave6VisualSpotlightShown()

        mainHandler.post {
            if (gen != dismissGeneration.get()) return@post
            dismissOnMainThread()
            val service = serviceProvider() ?: return@post
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val view = SpotlightCanvasView(service, payload)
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
                        dismissOnMainThread()
                    }
                }
                pendingDismissRunnable = runnable
                mainHandler.postDelayed(runnable, payload.ttlMs.coerceIn(500L, 15_000L))
            } catch (e: WindowManager.BadTokenException) {
                JarvisPipelineDiagnostics.recordError("VisualSpotlightOverlay", "BadTokenException adding overlay", e)
                attachedView = null
                attachedWm = null
            } catch (e: Throwable) {
                JarvisPipelineDiagnostics.recordError("VisualSpotlightOverlay", "Failed adding spotlight overlay", e)
                attachedView = null
                attachedWm = null
            }
        }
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
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            color = Color.parseColor("#38BDF8")
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 18f
            color = Color.parseColor("#4438BDF8")
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#E60F172A")
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            isFakeBoldText = true
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#38BDF8")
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
            canvas.drawRoundRect(target, 20f, 20f, glowPaint)
            canvas.drawRoundRect(target, 20f, 20f, ringPaint)

            val cx = target.centerX()
            val tipY = (target.top - 10f).coerceAtLeast(36f)
            val arrow = Path().apply {
                moveTo(cx, tipY)
                lineTo(cx - 18f, tipY - 26f)
                lineTo(cx + 18f, tipY - 26f)
                close()
            }
            canvas.drawPath(arrow, arrowPaint)

            val label = payload.label.trim().take(48)
            if (label.isNotEmpty()) {
                val tw = textPaint.measureText(label)
                val pillLeft = (cx - tw / 2f - 24f).coerceAtLeast(16f)
                val pillTop = (tipY - 86f).coerceAtLeast(16f)
                val pillRect = RectF(pillLeft, pillTop, pillLeft + tw + 48f, pillTop + 56f)
                canvas.drawRoundRect(pillRect, 28f, 28f, pillPaint)
                canvas.drawText(label, pillLeft + 24f, pillTop + 39f, textPaint)
            }
        }
    }
}
