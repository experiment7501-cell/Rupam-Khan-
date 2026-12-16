package com.jarvis.assistant.voice

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Floating 10-second proactive listening pulse indicator (`SYSTEM_ALERT_WINDOW`) styled cleanly
 * in Warm Cotton (`#FAF6F0`) & Terracotta (`#D96B43`) with 1-tap **Continue** and **Stop** actions
 * (`>= 48.dp` accessible touch targets).
 */
object ProactivePulseOverlayManager {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val _isOverlayVisible = MutableStateFlow(false)
    val isOverlayVisible: StateFlow<Boolean> = _isOverlayVisible.asStateFlow()

    @Volatile
    private var rootView: View? = null

    @Volatile
    private var countdownLabel: TextView? = null

    @Volatile
    private var pulseRingView: View? = null

    @Volatile
    private var pulseAnimator: ValueAnimator? = null

    @Volatile
    private var attachedWindowManager: WindowManager? = null

    @Volatile
    var overlayPermissionOverrideForTesting: Boolean? = null

    fun canShowOverlay(context: Context): Boolean {
        overlayPermissionOverrideForTesting?.let { return it }
        return runCatching { Settings.canDrawOverlays(context.applicationContext) }.getOrDefault(false)
    }

    fun show(
        context: Context,
        remainingSeconds: Int = 10,
        permissionOverride: Boolean? = null,
        onContinue: () -> Unit,
        onStop: () -> Unit
    ): Boolean {
        val appCtx = context.applicationContext
        val allowed = permissionOverride ?: canShowOverlay(appCtx)
        if (!allowed) {
            return false
        }
        if (_isOverlayVisible.value) {
            updateCountdown(remainingSeconds)
            return true
        }
        val wm = runCatching {
            appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }.getOrNull() ?: return false

        val created = runCatching {
            val density = appCtx.resources.displayMetrics.density.coerceAtLeast(1f)
            fun dp(value: Int): Int = (value * density).roundToInt()

            val container = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(28).toFloat()
                    setColor(Color.parseColor("#FAF6F0")) // Warm Cotton
                    setStroke(dp(2), Color.parseColor("#D96B43")) // Terracotta accent
                }
                elevation = dp(8).toFloat()
            }

            val pulseDot = View(appCtx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#D96B43"))
                }
            }
            val dotParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(10)
            }
            container.addView(pulseDot, dotParams)

            val label = TextView(appCtx).apply {
                text = "JARVIS · ${remainingSeconds.coerceIn(0, 10)}s"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#2A221E"))
                contentDescription = "JARVIS proactive listening window ${remainingSeconds.coerceIn(0, 10)} seconds remaining"
            }
            val labelParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            container.addView(label, labelParams)

            val continueBtn = Button(appCtx).apply {
                text = "Continue"
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.WHITE)
                minWidth = dp(48)
                minHeight = dp(48)
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                contentDescription = "Continue live conversation"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor("#D96B43"))
                }
                setOnClickListener {
                    dismiss()
                    onContinue()
                }
            }
            val contParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(48)
            ).apply {
                marginEnd = dp(6)
            }
            container.addView(continueBtn, contParams)

            val stopBtn = Button(appCtx).apply {
                text = "Stop"
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#2A221E"))
                minWidth = dp(48)
                minHeight = dp(48)
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                contentDescription = "Stop proactive listening"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor("#EFE6DA"))
                }
                setOnClickListener {
                    dismiss()
                    onStop()
                }
            }
            val stopParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(48)
            )
            container.addView(stopBtn, stopParams)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val layoutParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(44)
            }

            mainHandler.post {
                runCatching {
                    wm.addView(container, layoutParams)
                    attachedWindowManager = wm
                    rootView = container
                    countdownLabel = label
                    pulseRingView = pulseDot
                    pulseAnimator?.cancel()
                    pulseAnimator = ValueAnimator.ofFloat(0.65f, 1.15f).apply {
                        duration = 850L
                        repeatMode = ValueAnimator.REVERSE
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = AccelerateDecelerateInterpolator()
                        addUpdateListener { anim ->
                            val scale = anim.animatedValue as Float
                            pulseDot.scaleX = scale
                            pulseDot.scaleY = scale
                        }
                        start()
                    }
                }
            }
            _isOverlayVisible.value = true
            true
        }.getOrDefault(false)

        return created
    }

    fun updateCountdown(remainingSeconds: Int) {
        val safeSec = remainingSeconds.coerceIn(0, 10)
        mainHandler.post {
            countdownLabel?.text = "JARVIS · ${safeSec}s"
            countdownLabel?.contentDescription = "JARVIS proactive listening window $safeSec seconds remaining"
        }
    }

    fun dismiss() {
        _isOverlayVisible.value = false
        mainHandler.post {
            pulseAnimator?.cancel()
            pulseAnimator = null
            val view = rootView
            val wm = attachedWindowManager
            rootView = null
            countdownLabel = null
            pulseRingView = null
            attachedWindowManager = null
            if (view != null && wm != null) {
                runCatching { wm.removeViewImmediate(view) }
            }
        }
    }

    fun clearForTesting() {
        overlayPermissionOverrideForTesting = null
        dismiss()
    }
}
