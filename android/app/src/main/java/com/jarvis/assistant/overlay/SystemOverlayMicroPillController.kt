package com.jarvis.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.voice.VoiceOutputArbiter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Unified Apple/Pixel-grade All-Notch Dynamic Island Overlay Controller managed strictly
 * by [AccessibilityService].
 *
 * Guarantees:
 * - ONE single morphing pure OLED `#000000` capsule with ultra-subtle `0.75dp` `#26FFFFFF`
 *   hairline stroke (zero detached second card, zero thick colored rings).
 * - Uses `accessibilityService.getSystemService(WindowManager::class.java)` + `TYPE_ACCESSIBILITY_OVERLAY`
 *   (zero `SYSTEM_ALERT_WINDOW` permission required).
 * - Literal `Build.VERSION.SDK_INT` guards: `fitInsetsTypes = 0` + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`
 *   on API 30+, `SHORT_EDGES` on API 28–29.
 * - Window flags: `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_WATCH_OUTSIDE_TOUCH`
 *   (strictly NO `FLAG_LAYOUT_NO_LIMITS` and NO `FLAG_ALT_FOCUSABLE_IM`).
 * - All-display cutout classifier: Center Punch-Hole, Waterdrop/Teardrop, Wide Pill,
 *   Corner Cutout, No-Cutout, and Landscape.
 * - Smooth spring-like inner morphs (bloom appear 260ms, expand wider 220ms, retract dismiss 180ms)
 *   with ZERO per-frame `updateViewLayout()` jank.
 * - Pure lightweight native Android Views including [LiveWaveformView] (5 thin rounded bars) with
 *   all animators cleanly cancelled on hide, detach, or `ACTION_SCREEN_OFF`.
 * - Suppresses TalkBack assertive announcements whenever Live Voice (`Puck`) is active.
 */
object SystemOverlayMicroPillController {

    enum class CutoutKind {
        CENTER_PUNCH_HOLE,
        WATERDROP_OR_TEARDROP_NOTCH,
        WIDE_PILL_NOTCH,
        CORNER_CUTOUT,
        NO_CUTOUT,
        LANDSCAPE
    }

    data class PillState(
        val isLiveActive: Boolean = false,
        val isAgentActive: Boolean = false,
        val isAppInForeground: Boolean = true,
        val isScreenInteractive: Boolean = true,
        val isPhoneCallActive: Boolean = false,
        val isExpanded: Boolean = false,
        val statusLabel: String = "",
        val pendingConfirmationPrompt: String? = null
    ) {
        val shouldBeVisible: Boolean
            get() = !isAppInForeground &&
                !isPhoneCallActive &&
                (isScreenInteractive || !pendingConfirmationPrompt.isNullOrBlank()) &&
                (isLiveActive || isAgentActive || !pendingConfirmationPrompt.isNullOrBlank())
    }

    /** Pure JVM-testable geometry computed across all Android display cutout types. */
    data class IslandGeometry(
        val useCutoutWrapMode: Boolean,
        val gravity: Int,
        val xOffsetPx: Int,
        val yOffsetPx: Int,
        val capsuleHeightPx: Int,
        val centerSpacerWidthPx: Int,
        val wingMinWidthPx: Int,
        val cutoutKind: CutoutKind = if (useCutoutWrapMode) CutoutKind.CENTER_PUNCH_HOLE else CutoutKind.NO_CUTOUT,
        val topFlatBezelMerge: Boolean = false,
        val compactTargetWidthPx: Int = 0,
        val expandedTargetWidthPx: Int = 0
    )

    /** Pure JVM-testable policy descriptor for display-cutout & fit-insets handling by API level. */
    data class CutoutWindowPolicy(
        val applyFitInsetsZero: Boolean,
        val cutoutModeLabel: String
    )

    /** Lightweight native 5-bar animated waveform drawn with pure Canvas (throttled <=20fps, zero battery/buffer flood). */
    class LiveWaveformView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_EMERALD_ORB
            style = Paint.Style.FILL
        }
        private val barRect = RectF()
        private var phase: Float = 0f
        private var waveAnimator: ValueAnimator? = null
        private var activeColor: Int = COLOR_EMERALD_ORB
        private var lastInvalidateAtMs: Long = 0L
        private var pausedForMorph: Boolean = false

        fun setAccentColor(color: Int) {
            if (activeColor == color) return
            activeColor = color
            barPaint.color = color
            if (visibility == View.VISIBLE && !pausedForMorph) invalidate()
        }

        fun setPausedForMorph(paused: Boolean) {
            pausedForMorph = paused
            if (paused) {
                waveAnimator?.let { runCatching { it.cancel() } }
                waveAnimator = null
            }
        }

        fun startAnimating() {
            if (pausedForMorph || visibility != View.VISIBLE) return
            if (waveAnimator?.isRunning == true) return
            stopAnimating()
            lastInvalidateAtMs = 0L
            waveAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
                duration = 1_150L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                addUpdateListener { va ->
                    if (pausedForMorph || visibility != View.VISIBLE) {
                        cancel()
                        return@addUpdateListener
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastInvalidateAtMs < WAVEFORM_MIN_FRAME_INTERVAL_MS) {
                        return@addUpdateListener
                    }
                    lastInvalidateAtMs = now
                    phase = va.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimating() {
            waveAnimator?.let { anim ->
                runCatching { anim.cancel() }
            }
            waveAnimator = null
            phase = 0f
            lastInvalidateAtMs = 0L
            if (visibility == View.VISIBLE) invalidate()
        }

        fun isAnimating(): Boolean = waveAnimator?.isRunning == true

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility != View.VISIBLE) {
                waveAnimator?.let { runCatching { it.cancel() } }
                waveAnimator = null
            }
        }

        override fun onDetachedFromWindow() {
            stopAnimating()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val barCount = 5
            val density = resources.displayMetrics.density
            val barWidth = (2.5f * density).coerceAtMost(w / (barCount * 2f))
            val gap = (w - barCount * barWidth) / (barCount + 1).coerceAtLeast(1)
            val minH = (h * 0.24f).coerceAtLeast(barWidth)
            val maxH = h * 0.88f
            for (i in 0 until barCount) {
                val wave = ((sin(phase + i * 0.95f) + 1f) * 0.5f)
                val barH = minH + (maxH - minH) * wave
                val left = gap + i * (barWidth + gap)
                val top = (h - barH) * 0.5f
                barRect.set(left, top, left + barWidth, top + barH)
                val r = barWidth * 0.5f
                canvas.drawRoundRect(barRect, r, r, barPaint)
            }
        }
    }

    const val WAVEFORM_MIN_FRAME_INTERVAL_MS = 50L

    private const val AUTO_COLLAPSE_MS = 5_000L
    private const val APPEAR_DURATION_MS = 260L
    private const val MORPH_DURATION_MS = 220L
    private const val DISMISS_DURATION_MS = 180L
    private val ISLAND_EASING = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoCollapseRunnable = Runnable {
        val cur = currentState
        if (cur.isExpanded && cur.pendingConfirmationPrompt.isNullOrBlank()) {
            currentState = cur.copy(isExpanded = false)
            runOnMain { renderLocked(forceRemeasure = false) }
        }
    }

    @Volatile
    private var attachedService: AccessibilityService? = null

    @Volatile
    private var attachedWindowManager: WindowManager? = null

    @Volatile
    private var rootIslandView: LinearLayout? = null

    @Volatile
    private var headerRowView: LinearLayout? = null

    @Volatile
    private var leftWingView: LinearLayout? = null

    @Volatile
    private var rightWingView: LinearLayout? = null

    @Volatile
    private var centerSpacerView: Space? = null

    @Volatile
    private var statusOrbView: View? = null

    @Volatile
    private var statusTextView: TextView? = null

    @Volatile
    private var waveformView: LiveWaveformView? = null

    @Volatile
    private var expandedContentView: LinearLayout? = null

    @Volatile
    private var expandedPromptView: TextView? = null

    @Volatile
    private var allowButtonView: TextView? = null

    @Volatile
    private var cancelButtonView: TextView? = null

    @Volatile
    private var stopButtonView: TextView? = null

    @Volatile
    private var openJovinButtonView: TextView? = null

    @Volatile
    private var orbPulseAnimator: ObjectAnimator? = null

    @Volatile
    private var morphWidthAnimator: ValueAnimator? = null

    @Volatile
    private var islandBgDrawable: GradientDrawable? = null

    @Volatile
    private var currentState: PillState = PillState()

    @Volatile
    private var lastGeometry: IslandGeometry? = null

    @Volatile
    private var lastExpandedRendered: Boolean = false

    @Volatile
    private var isDismissing: Boolean = false

    @Volatile
    var onStopRequested: (() -> Unit)? = null

    @Volatile
    var onConfirmDecision: ((approved: Boolean) -> Unit)? = null

    @JvmStatic
    fun currentState(): PillState = currentState

    @JvmStatic
    fun isOverlayAttached(): Boolean = rootIslandView != null

    @JvmStatic
    fun attachService(service: AccessibilityService) {
        runOnMain {
            attachedService = service
            attachedWindowManager = runCatching {
                service.getSystemService(WindowManager::class.java)
            }.getOrNull()
            renderLocked(forceRemeasure = true)
        }
    }

    @JvmStatic
    fun detachService(service: AccessibilityService? = null) {
        runOnMain {
            if (service != null && attachedService != null && attachedService !== service) {
                return@runOnMain
            }
            cancelAllAnimatorsLocked()
            removeViewImmediateLocked()
            attachedWindowManager = null
            attachedService = null
            lastGeometry = null
        }
    }

    @JvmStatic
    fun onScreenOff() {
        runOnMain {
            mainHandler.removeCallbacks(autoCollapseRunnable)
            cancelAllAnimatorsLocked()
            waveformView?.stopAnimating()
            if (currentState.pendingConfirmationPrompt.isNullOrBlank()) {
                currentState = currentState.copy(isScreenInteractive = false, isExpanded = false)
                removeViewImmediateLocked()
            }
        }
    }

    @JvmStatic
    fun onConfigurationChanged() {
        runOnMain {
            if (rootIslandView != null) {
                cancelAllAnimatorsLocked()
                removeViewImmediateLocked()
                renderLocked(forceRemeasure = true)
            }
        }
    }

    @JvmStatic
    fun updateForegroundState(isAppInForeground: Boolean) {
        val next = currentState.copy(
            isAppInForeground = isAppInForeground,
            isExpanded = if (isAppInForeground) false else currentState.isExpanded
        )
        currentState = next
        runOnMain { renderLocked(forceRemeasure = false) }
    }

    @JvmStatic
    fun updateEnvironmentState(
        isScreenInteractive: Boolean = currentState.isScreenInteractive,
        isPhoneCallActive: Boolean = currentState.isPhoneCallActive
    ) {
        val next = currentState.copy(
            isScreenInteractive = isScreenInteractive,
            isPhoneCallActive = isPhoneCallActive
        )
        currentState = next
        runOnMain {
            if (!isScreenInteractive) {
                cancelAllAnimatorsLocked()
                waveformView?.stopAnimating()
            }
            renderLocked(forceRemeasure = false)
        }
    }

    @JvmStatic
    fun updateState(
        isLiveActive: Boolean = currentState.isLiveActive,
        isAgentActive: Boolean = currentState.isAgentActive,
        statusLabel: String = currentState.statusLabel,
        pendingConfirmationPrompt: String? = currentState.pendingConfirmationPrompt
    ) {
        val cleanPrompt = pendingConfirmationPrompt?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sanitizeOverlayPrompt(it)
        }
        val shouldStayExpanded = cleanPrompt != null || (currentState.isExpanded && (isLiveActive || isAgentActive))
        val next = currentState.copy(
            isLiveActive = isLiveActive,
            isAgentActive = isAgentActive,
            statusLabel = statusLabel.trim().take(64),
            pendingConfirmationPrompt = cleanPrompt,
            isExpanded = shouldStayExpanded
        )
        currentState = next
        runOnMain { renderLocked(forceRemeasure = false) }
    }

    @JvmStatic
    fun hide(@Suppress("UNUSED_PARAMETER") reason: String = "manual") {
        currentState = currentState.copy(
            isLiveActive = false,
            isAgentActive = false,
            isExpanded = false,
            statusLabel = "",
            pendingConfirmationPrompt = null
        )
        mainHandler.removeCallbacks(autoCollapseRunnable)
        runOnMain {
            animateDismissAndRemoveLocked()
        }
    }

    /** Sanitizes confirmation prompts shown on Dynamic Island (strips noisy tab/badge suffixes generically). */
    @JvmStatic
    fun sanitizeOverlayPrompt(raw: String): String =
        AndroidAutonomousAgent.sanitizeConfirmationTargetLabel(raw).take(88)

    /** Pure JVM-testable helper determining whether the Dynamic Island should be shown. */
    @JvmStatic
    fun shouldShowOverlay(
        isLiveActive: Boolean,
        isAgentActive: Boolean,
        isAppInForeground: Boolean,
        pendingConfirmationPrompt: String? = null,
        isScreenInteractive: Boolean = true,
        isPhoneCallActive: Boolean = false
    ): Boolean = PillState(
        isLiveActive = isLiveActive,
        isAgentActive = isAgentActive,
        isAppInForeground = isAppInForeground,
        isScreenInteractive = isScreenInteractive,
        isPhoneCallActive = isPhoneCallActive,
        pendingConfirmationPrompt = pendingConfirmationPrompt
    ).shouldBeVisible

    /**
     * All-Display Cutout Classifier (pure JVM-testable, SDK 34-37 safe):
     * - If `cutoutPathBoundsTopPx > 2dp`, definitively classifies as `CENTER_PUNCH_HOLE`.
     * - OEM-safe geometric fallback (when Motorola/OEM reports `boundingRectTop.top == 0` for a
     *   floating punch-hole): compact & near-circular top-center cutout (`width <= 46dp`,
     *   `height <= 46dp`, aspect ratio `0.65f..1.45f`) classifies as `CENTER_PUNCH_HOLE`!
     * - `WATERDROP_OR_TEARDROP_NOTCH`: strictly wider bezel-attached notches (`width > 46dp`
     *   and flush top path `<= 2dp`).
     * - `WIDE_PILL_NOTCH`: portrait, top-center, `width > 48dp` and floating (`top > 2dp`).
     * - `CORNER_CUTOUT` / `NO_CUTOUT` / `LANDSCAPE`: sleek centered pill, zero empty spacer.
     */
    @JvmStatic
    @JvmOverloads
    fun classifyCutout(
        isPortrait: Boolean,
        screenWidthPx: Int,
        cutoutLeftPx: Int?,
        cutoutTopPx: Int?,
        cutoutRightPx: Int?,
        cutoutBottomPx: Int?,
        density: Float = 3f,
        cutoutPathTopPx: Float? = null
    ): CutoutKind {
        if (!isPortrait) return CutoutKind.LANDSCAPE
        if (cutoutLeftPx == null || cutoutTopPx == null || cutoutRightPx == null || cutoutBottomPx == null) {
            return CutoutKind.NO_CUTOUT
        }
        val safeW = max(1, screenWidthPx)
        val cWidth = max(0, cutoutRightPx - cutoutLeftPx)
        val cHeight = max(0, cutoutBottomPx - cutoutTopPx)
        if (cWidth <= 0 || cHeight <= 0) return CutoutKind.NO_CUTOUT
        val cCenterX = (cutoutLeftPx + cutoutRightPx) / 2
        val isCentered = abs(cCenterX - (safeW / 2)) <= (safeW * 0.12f)
        if (!isCentered) return CutoutKind.CORNER_CUTOUT

        val dp2 = 2f * density
        val dp24 = (24f * density).toInt()
        val dp46 = (46f * density).toInt()
        val dp48 = (48f * density).toInt()
        val aspect = cWidth.toFloat() / cHeight.toFloat()
        val isCompactNearCircular = cWidth <= dp46 && cHeight <= dp46 && aspect in 0.65f..1.45f

        if (cutoutPathTopPx != null && cutoutPathTopPx > dp2 && cWidth <= dp48) {
            return CutoutKind.CENTER_PUNCH_HOLE
        }
        val effectiveTop = cutoutPathTopPx ?: cutoutTopPx.toFloat()
        return when {
            isCompactNearCircular ->
                CutoutKind.CENTER_PUNCH_HOLE
            effectiveTop <= dp2 && cWidth > dp46 && cHeight >= dp24 && cWidth <= (safeW * 0.35f) ->
                CutoutKind.WATERDROP_OR_TEARDROP_NOTCH
            cWidth > dp48 ->
                CutoutKind.WIDE_PILL_NOTCH
            else ->
                CutoutKind.CENTER_PUNCH_HOLE
        }
    }

    /** Computes compact & expanded widths inside the SAME unified capsule (expands wider, never shrinks). */
    @JvmStatic
    fun computeExpandedWidthPx(screenWidthPx: Int, density: Float = 3f): Int {
        val marginPx = (28f * density).toInt()
        val capPx = (316f * density).toInt()
        return min(max(1, screenWidthPx - marginPx), capPx)
    }

    @JvmStatic
    @JvmOverloads
    fun computeIslandGeometry(
        isPortrait: Boolean,
        screenWidthPx: Int,
        statusBarTopInsetPx: Int,
        cutoutLeftPx: Int?,
        cutoutTopPx: Int?,
        cutoutRightPx: Int?,
        cutoutBottomPx: Int?,
        dp4Px: Int,
        dp8Px: Int,
        dp12Px: Int,
        dp34Px: Int,
        dp84Px: Int,
        cutoutPathTopPx: Float? = null,
        cutoutPathCenterYPx: Float? = null
    ): IslandGeometry {
        val safeScreenW = max(1, screenWidthPx)
        val density = max(1f, dp4Px / 4f)
        val kind = classifyCutout(
            isPortrait = isPortrait,
            screenWidthPx = safeScreenW,
            cutoutLeftPx = cutoutLeftPx,
            cutoutTopPx = cutoutTopPx,
            cutoutRightPx = cutoutRightPx,
            cutoutBottomPx = cutoutBottomPx,
            density = density,
            cutoutPathTopPx = cutoutPathTopPx
        )
        val expandedW = computeExpandedWidthPx(safeScreenW, density)
        // Widen compact pill (~216dp on >= 360dp displays) so 1-word status labels ("Listening") never clip to "List..."
        val compactDefaultW = min((216f * density).toInt(), expandedW)
        val dp2 = 2f * density
        val dp3 = (3f * density).toInt()
        val dp6 = (6f * density).toInt()
        val dp10 = (10f * density).toInt()
        val dp32 = (32f * density).toInt()
        val dp36 = (36f * density).toInt()
        val dp40 = (40f * density).toInt()
        val dp52 = (52f * density).toInt()

        if (kind == CutoutKind.CENTER_PUNCH_HOLE || kind == CutoutKind.WATERDROP_OR_TEARDROP_NOTCH || kind == CutoutKind.WIDE_PILL_NOTCH) {
            val cLeft = cutoutLeftPx!!
            val cTop = cutoutTopPx!!
            val cRight = cutoutRightPx!!
            val cBottom = cutoutBottomPx!!
            val cWidth = max(0, cRight - cLeft)
            val cHeight = max(0, cBottom - cTop)
            val cCenterX = (cLeft + cRight) / 2
            val isTopCenter = cTop < max(statusBarTopInsetPx, dp34Px)

            if (isTopCenter) {
                when (kind) {
                    CutoutKind.CENTER_PUNCH_HOLE -> {
                        val capsuleH = (cHeight + dp6).coerceIn(dp32, dp36)
                        val spacerW = cWidth + dp10
                        val compactW = max(compactDefaultW, spacerW + dp84Px * 2).coerceAtMost(expandedW)
                        val yAnchor = when {
                            cutoutPathTopPx != null && cutoutPathTopPx > dp2 && cutoutPathCenterYPx != null ->
                                kotlin.math.round(cutoutPathCenterYPx - capsuleH / 2f).toInt().coerceAtLeast(dp4Px)
                            cTop <= dp2.toInt() ->
                                max(dp4Px, cBottom - capsuleH)
                            else ->
                                max(dp4Px, cTop - dp3)
                        }
                        return IslandGeometry(
                            useCutoutWrapMode = true,
                            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                            xOffsetPx = cCenterX - (safeScreenW / 2),
                            yOffsetPx = yAnchor,
                            capsuleHeightPx = capsuleH,
                            centerSpacerWidthPx = spacerW,
                            wingMinWidthPx = dp84Px,
                            cutoutKind = kind,
                            topFlatBezelMerge = false,
                            compactTargetWidthPx = compactW,
                            expandedTargetWidthPx = expandedW
                        )
                    }
                    CutoutKind.WATERDROP_OR_TEARDROP_NOTCH -> {
                        val capsuleH = (cHeight + dp6).coerceIn(dp34Px, dp40)
                        val spacerW = cWidth + dp12Px
                        val compactW = max(compactDefaultW, spacerW + dp84Px * 2).coerceAtMost(expandedW)
                        return IslandGeometry(
                            useCutoutWrapMode = true,
                            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                            xOffsetPx = cCenterX - (safeScreenW / 2),
                            yOffsetPx = 0,
                            capsuleHeightPx = capsuleH,
                            centerSpacerWidthPx = spacerW,
                            wingMinWidthPx = dp84Px,
                            cutoutKind = kind,
                            topFlatBezelMerge = true,
                            compactTargetWidthPx = compactW,
                            expandedTargetWidthPx = expandedW
                        )
                    }
                    CutoutKind.WIDE_PILL_NOTCH -> {
                        val spacerW = cWidth + dp12Px
                        val remainingWing = (expandedW - spacerW) / 2
                        if (remainingWing < dp52) {
                            return IslandGeometry(
                                useCutoutWrapMode = false,
                                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                                xOffsetPx = 0,
                                yOffsetPx = max(0, cBottom + dp4Px),
                                capsuleHeightPx = dp34Px,
                                centerSpacerWidthPx = 0,
                                wingMinWidthPx = 0,
                                cutoutKind = kind,
                                topFlatBezelMerge = false,
                                compactTargetWidthPx = compactDefaultW,
                                expandedTargetWidthPx = expandedW
                            )
                        }
                        val capsuleH = (cHeight + dp6).coerceIn(dp34Px, dp40)
                        val compactW = max(compactDefaultW, spacerW + remainingWing * 2).coerceAtMost(expandedW)
                        return IslandGeometry(
                            useCutoutWrapMode = true,
                            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                            xOffsetPx = cCenterX - (safeScreenW / 2),
                            yOffsetPx = max(0, cTop - dp3),
                            capsuleHeightPx = capsuleH,
                            centerSpacerWidthPx = spacerW,
                            wingMinWidthPx = remainingWing.coerceAtLeast(dp52),
                            cutoutKind = kind,
                            topFlatBezelMerge = false,
                            compactTargetWidthPx = compactW,
                            expandedTargetWidthPx = expandedW
                        )
                    }
                    else -> Unit
                }
            }
        }

        val yOff = if (isPortrait) max(0, statusBarTopInsetPx) + dp4Px else dp6
        return IslandGeometry(
            useCutoutWrapMode = false,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            xOffsetPx = 0,
            yOffsetPx = yOff,
            capsuleHeightPx = dp34Px,
            centerSpacerWidthPx = 0,
            wingMinWidthPx = 0,
            cutoutKind = kind,
            topFlatBezelMerge = false,
            compactTargetWidthPx = compactDefaultW,
            expandedTargetWidthPx = expandedW
        )
    }

    @JvmStatic
    fun resolveCutoutWindowPolicy(sdkInt: Int = Build.VERSION.SDK_INT): CutoutWindowPolicy = when {
        sdkInt >= Build.VERSION_CODES.R -> CutoutWindowPolicy(
            applyFitInsetsZero = true,
            cutoutModeLabel = "ALWAYS"
        )
        sdkInt >= Build.VERSION_CODES.P -> CutoutWindowPolicy(
            applyFitInsetsZero = false,
            cutoutModeLabel = "SHORT_EDGES"
        )
        else -> CutoutWindowPolicy(
            applyFitInsetsZero = false,
            cutoutModeLabel = "DEFAULT"
        )
    }

    /**
     * `WindowManager.LayoutParams` obeying Android 8–17 rules:
     * - `WRAP_CONTENT` × `WRAP_CONTENT`
     * - `TYPE_ACCESSIBILITY_OVERLAY`
     * - `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_WATCH_OUTSIDE_TOUCH`
     * - Strictly NO `FLAG_LAYOUT_NO_LIMITS` and NO `FLAG_ALT_FOCUSABLE_IM`.
     * - Literal `Build.VERSION.SDK_INT` guards for Gate 2 Lint `[NewApi]`.
     */
    @JvmStatic
    fun buildLayoutParams(geometry: IslandGeometry): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = geometry.gravity
            x = geometry.xOffsetPx
            y = geometry.yOffsetPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    @JvmStatic
    fun buildLayoutParams(statusBarTopInsetPx: Int, dp8Px: Int): WindowManager.LayoutParams {
        val fallback = IslandGeometry(
            useCutoutWrapMode = false,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            xOffsetPx = 0,
            yOffsetPx = max(0, statusBarTopInsetPx) + max(0, dp8Px),
            capsuleHeightPx = dp8Px * 4,
            centerSpacerWidthPx = 0,
            wingMinWidthPx = 0
        )
        return buildLayoutParams(fallback)
    }

    /** Crisp 1-word compact label inside the left wing of the Dynamic Island capsule. */
    @JvmStatic
    fun toCompactIslandLabel(state: PillState): String {
        if (!state.pendingConfirmationPrompt.isNullOrBlank()) return "Confirm"
        val raw = state.statusLabel.lowercase()
        return when {
            raw.contains("open") -> "Opening"
            raw.contains("confirm") -> "Confirm"
            raw.contains("mute") -> "Muted"
            raw.contains("speak") -> "Speaking"
            state.isAgentActive -> "Working"
            else -> "Listening"
        }
    }

    /**
     * Expanded capsule body text that NEVER duplicates the compact wing label (e.g., never
     * shows "Listening" in both the top header wing and the expanded body).
     */
    @JvmStatic
    fun resolveExpandedBodyText(state: PillState, compactLabel: String = toCompactIslandLabel(state)): String {
        if (!state.pendingConfirmationPrompt.isNullOrBlank()) {
            return state.pendingConfirmationPrompt.orEmpty()
        }
        val cleanStatus = state.statusLabel.trim()
        val normCompact = compactLabel.trim().lowercase()
        val normStatus = cleanStatus.lowercase()
        val isDuplicate = normStatus.isEmpty() ||
            normStatus == normCompact ||
            normStatus == "$normCompact..." ||
            normStatus == "$normCompact live..." ||
            normStatus == "$normCompact live"
        return if (isDuplicate) {
            ""
        } else {
            cleanStatus
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching(block).onFailure {
                JarvisPipelineDiagnostics.recordError("SystemOverlayMicroPill", "Main overlay op failed", it)
            }
        } else {
            mainHandler.post {
                runCatching(block).onFailure {
                    JarvisPipelineDiagnostics.recordError("SystemOverlayMicroPill", "Posted overlay op failed", it)
                }
            }
        }
    }

    private fun renderLocked(forceRemeasure: Boolean) {
        val state = currentState
        if (!state.shouldBeVisible) {
            mainHandler.removeCallbacks(autoCollapseRunnable)
            animateDismissAndRemoveLocked()
            return
        }
        isDismissing = false
        val service = attachedService ?: return
        val wm = attachedWindowManager ?: return
        val geometry = resolveLiveGeometry(service, wm)
        val geometryChanged = lastGeometry != geometry
        if (forceRemeasure && geometryChanged && rootIslandView != null) {
            cancelAllAnimatorsLocked()
            removeViewImmediateLocked()
        }
        val existing = rootIslandView
        if (existing == null) {
            val created = buildUnifiedIslandView(service, geometry)
            val params = buildLayoutParams(geometry)
            val added = runCatching {
                wm.addView(created, params)
                true
            }.getOrElse { err ->
                JarvisPipelineDiagnostics.recordError(
                    "SystemOverlayMicroPill",
                    "addView(TYPE_ACCESSIBILITY_OVERLAY) failed",
                    err
                )
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.ERROR,
                    event = "OVERLAY_ADD_FAILED",
                    message = "WindowManager addView failed: ${err.javaClass.simpleName}",
                    meta = mapOf("cutout" to geometry.cutoutKind.name)
                )
                false
            }
            if (!added) return
            rootIslandView = created
            lastGeometry = geometry
            lastExpandedRendered = false
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "ISLAND_CREATED",
                message = "Dynamic Island created (cutout=${geometry.cutoutKind.name}, wrap=${geometry.useCutoutWrapMode})",
                meta = mapOf("cutout" to geometry.cutoutKind.name)
            )
            applyStylingAndContent(service, state, geometry, animateMorph = false)
            playBloomAppearAnimation(created)
        } else {
            applyStylingAndContent(service, state, geometry, animateMorph = true)
            if (geometryChanged) {
                val params = buildLayoutParams(geometry)
                runCatching { wm.updateViewLayout(existing, params) }.onFailure { err ->
                    com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                        domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                        severity = com.jarvis.assistant.diagnostics.FlightSeverity.ERROR,
                        event = "OVERLAY_UPDATE_FAILED",
                        message = "WindowManager updateViewLayout failed: ${err.javaClass.simpleName}"
                    )
                }
                lastGeometry = geometry
            }
        }
    }

    private fun buildUnifiedIslandView(ctx: Context, geometry: IslandGeometry): LinearLayout {
        val compactW = geometry.compactTargetWidthPx.takeIf { it > 0 } ?: dp(ctx, 216)
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(COLOR_PURE_OLED_BLACK)
            setStroke(max(1, (0.75f * ctx.resources.displayMetrics.density).toInt()), COLOR_HAIRLINE_STROKE)
            applyCornerRadii(this, geometry, radiusPx = (geometry.capsuleHeightPx / 2f).coerceAtLeast(dp(ctx, 18).toFloat()))
        }
        islandBgDrawable = bg

        // ONE single unified morphing #000000 capsule container
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = bg
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Jovin active overlay"
            elevation = dp(ctx, 10).toFloat()
            clipChildren = true
            clipToPadding = true
            layoutParams = LinearLayout.LayoutParams(compactW, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    val cur = currentState
                    if (cur.isExpanded && cur.pendingConfirmationPrompt.isNullOrBlank()) {
                        currentState = cur.copy(isExpanded = false)
                        runOnMain { renderLocked(forceRemeasure = false) }
                    }
                }
                false
            }
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = geometry.capsuleHeightPx
            val sidePad = if (geometry.useCutoutWrapMode) dp(ctx, 10) else dp(ctx, 12)
            setPadding(sidePad, dp(ctx, 2), sidePad, dp(ctx, 2))
            isClickable = true
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                geometry.capsuleHeightPx
            )
            setOnClickListener {
                val cur = currentState
                val nextExpanded = if (!cur.pendingConfirmationPrompt.isNullOrBlank()) true else !cur.isExpanded
                currentState = cur.copy(isExpanded = nextExpanded)
                runOnMain { renderLocked(forceRemeasure = false) }
            }
        }

        val leftWing = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val orb = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 7), dp(ctx, 7)).apply {
                marginEnd = dp(ctx, 6)
            }
        }

        val label = TextView(ctx).apply {
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        leftWing.addView(orb)
        leftWing.addView(label)

        val spacer = Space(ctx).apply {
            visibility = if (geometry.useCutoutWrapMode && geometry.centerSpacerWidthPx > 0) {
                View.VISIBLE
            } else {
                View.GONE
            }
            layoutParams = LinearLayout.LayoutParams(
                geometry.centerSpacerWidthPx,
                max(1, geometry.capsuleHeightPx - dp(ctx, 4))
            )
        }

        val rightWing = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val waveform = LiveWaveformView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 26), dp(ctx, 16))
        }
        rightWing.addView(waveform)

        headerRow.addView(leftWing)
        headerRow.addView(spacer)
        headerRow.addView(rightWing)

        // Expanded content sits INSIDE the exact same #000000 capsule below the camera cutout!
        val expandedContent = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val promptView = TextView(ctx).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_CREAM_TEXT)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(ctx, 10)
            }
        }

        val buttonsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val stopBtn = createActionPillButton(
            ctx = ctx,
            label = "Stop",
            bgColor = COLOR_STOP_CORAL,
            heightDp = 42,
            minWidthDp = 116
        ).apply {
            contentDescription = "Stop Jovin"
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 42), 1f).apply {
                marginEnd = dp(ctx, 8)
            }
            setOnClickListener { triggerStop() }
        }

        val openJovinBtn = createActionPillButton(
            ctx = ctx,
            label = "Open Jovin",
            bgColor = COLOR_OPEN_SURFACE,
            heightDp = 42,
            minWidthDp = 116
        ).apply {
            contentDescription = "Open Jovin app"
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 42), 1f)
            setOnClickListener { openJovinApp(ctx) }
        }

        val allowBtn = createActionPillButton(
            ctx = ctx,
            label = "Allow",
            bgColor = COLOR_ALLOW_TEAL,
            heightDp = 44,
            minWidthDp = 116
        ).apply {
            contentDescription = "Allow action"
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f).apply {
                marginEnd = dp(ctx, 8)
            }
            setOnClickListener {
                onConfirmDecision?.invoke(true)
                updateState(pendingConfirmationPrompt = null)
            }
        }

        val cancelBtn = createActionPillButton(
            ctx = ctx,
            label = "Cancel",
            bgColor = COLOR_STOP_CORAL,
            heightDp = 44,
            minWidthDp = 116
        ).apply {
            contentDescription = "Cancel action"
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f)
            setOnClickListener {
                onConfirmDecision?.invoke(false)
                updateState(pendingConfirmationPrompt = null)
            }
        }

        buttonsRow.addView(stopBtn)
        buttonsRow.addView(openJovinBtn)
        buttonsRow.addView(allowBtn)
        buttonsRow.addView(cancelBtn)

        expandedContent.addView(promptView)
        expandedContent.addView(buttonsRow)

        root.addView(headerRow)
        root.addView(expandedContent)

        headerRowView = headerRow
        leftWingView = leftWing
        rightWingView = rightWing
        centerSpacerView = spacer
        statusOrbView = orb
        statusTextView = label
        waveformView = waveform
        expandedContentView = expandedContent
        expandedPromptView = promptView
        stopButtonView = stopBtn
        openJovinButtonView = openJovinBtn
        allowButtonView = allowBtn
        cancelButtonView = cancelBtn
        return root
    }

    private fun createActionPillButton(
        ctx: Context,
        label: String,
        bgColor: Int,
        heightDp: Int,
        minWidthDp: Int
    ): TextView {
        return TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(ctx, heightDp)
            minWidth = dp(ctx, minWidthDp)
            setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, heightDp / 2).toFloat()
                setColor(bgColor)
            }
        }
    }

    private fun openJovinApp(ctx: Context) {
        runCatching {
            val launch = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            ctx.startActivity(launch)
        }
    }

    private fun triggerStop() {
        TaskEpochCoordinator.abortAndPivot("system_overlay_stop")
        onStopRequested?.invoke()
        hide("overlay_stop_button")
    }

    private fun applyStylingAndContent(
        ctx: Context,
        state: PillState,
        geometry: IslandGeometry,
        animateMorph: Boolean
    ) {
        val root = rootIslandView ?: return
        val orb = statusOrbView ?: return
        val label = statusTextView ?: return
        val waveform = waveformView ?: return
        val expandedContent = expandedContentView ?: return
        val promptView = expandedPromptView ?: return
        val stopBtn = stopButtonView ?: return
        val openJovinBtn = openJovinButtonView ?: return
        val allowBtn = allowButtonView ?: return
        val cancelBtn = cancelButtonView ?: return

        val hasConfirm = !state.pendingConfirmationPrompt.isNullOrBlank()
        val isWorkingMode = state.isAgentActive && !hasConfirm
        val orbColor = if (isWorkingMode) COLOR_EMERALD_ORB else COLOR_CORAL_ORB

        orb.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(orbColor)
        }
        waveform.setAccentColor(orbColor)
        label.setTextColor(COLOR_CREAM_TEXT)
        val compactLabel = toCompactIslandLabel(state)
        label.text = compactLabel
        root.contentDescription = if (hasConfirm) state.pendingConfirmationPrompt.orEmpty() else compactLabel

        // Never collide with active Gemini Live (Puck) speech via TalkBack live regions!
        root.accessibilityLiveRegion = if (hasConfirm && VoiceOutputArbiter.shouldAllowTalkBackLiveAnnouncement()) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }

        val shouldAnimate = state.isScreenInteractive && (state.isLiveActive || state.isAgentActive || hasConfirm)
        ensureOrbPulseAnimatorLocked(orb, shouldAnimate)
        if (shouldAnimate) waveform.startAnimating() else waveform.stopAnimating()

        val shouldExpand = state.isExpanded || hasConfirm
        mainHandler.removeCallbacks(autoCollapseRunnable)
        if (shouldExpand && !hasConfirm) {
            mainHandler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MS)
        }

        if (shouldExpand) {
            expandedContent.visibility = View.VISIBLE
            val bodyText = resolveExpandedBodyText(state, compactLabel)
            promptView.maxLines = if (hasConfirm) 2 else 1
            if (bodyText.isBlank()) {
                promptView.visibility = View.GONE
            } else {
                promptView.visibility = View.VISIBLE
                promptView.text = bodyText
            }
            if (hasConfirm) {
                allowBtn.visibility = View.VISIBLE
                cancelBtn.visibility = View.VISIBLE
                stopBtn.visibility = View.GONE
                openJovinBtn.visibility = View.GONE
            } else {
                allowBtn.visibility = View.GONE
                cancelBtn.visibility = View.GONE
                stopBtn.visibility = View.VISIBLE
                openJovinBtn.visibility = View.VISIBLE
            }
        } else {
            expandedContent.visibility = View.GONE
        }

        val compactW = geometry.compactTargetWidthPx.takeIf { it > 0 } ?: dp(ctx, 216)
        val expandedW = geometry.expandedTargetWidthPx.takeIf { it > 0 } ?: dp(ctx, 316)
        val targetW = if (shouldExpand) expandedW else compactW
        val targetRadius = if (shouldExpand) dp(ctx, 26).toFloat() else (geometry.capsuleHeightPx / 2f).coerceAtLeast(dp(ctx, 18).toFloat())

        if (animateMorph && lastExpandedRendered != shouldExpand) {
            morphCapsuleWidthAndRadiusLocked(root, geometry, targetW, targetRadius, waveform, shouldAnimate)
        } else {
            val lp = root.layoutParams
            if (lp != null && lp.width != targetW) {
                lp.width = targetW
                root.layoutParams = lp
            }
            islandBgDrawable?.let { applyCornerRadii(it, geometry, targetRadius) }
        }
        if (lastExpandedRendered != shouldExpand) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                event = if (shouldExpand) "ISLAND_EXPANDED" else "ISLAND_COLLAPSED",
                message = "Dynamic Island ${if (shouldExpand) "expanded" else "collapsed"} (confirm=$hasConfirm, cutout=${geometry.cutoutKind.name})",
                meta = mapOf("cutout" to geometry.cutoutKind.name, "has_confirm" to hasConfirm.toString())
            )
            if (shouldExpand) {
                expandedContent.post {
                    val buttons = if (hasConfirm) {
                        listOf("Allow" to allowBtn, "Cancel" to cancelBtn)
                    } else {
                        listOf("Stop" to stopBtn, "Open Jovin" to openJovinBtn)
                    }
                    for ((btnName, btnView) in buttons) {
                        if (btnView.visibility == View.VISIBLE) {
                            if (btnView.width == 0 || btnView.height == 0) {
                                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                                    domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.ANOMALY,
                                    event = "ISLAND_ZERO_SIZE",
                                    message = "Expanded button '$btnName' laid out with 0px size (${btnView.width}x${btnView.height})",
                                    meta = mapOf("button" to btnName)
                                )
                            } else if (btnView.lineCount > 1) {
                                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                                    domain = com.jarvis.assistant.diagnostics.FlightDomain.DYNAMIC_ISLAND,
                                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.ANOMALY,
                                    event = "ISLAND_TEXT_CLIP",
                                    message = "Expanded button '$btnName' wrapped to ${btnView.lineCount} lines",
                                    meta = mapOf("button" to btnName, "lines" to btnView.lineCount.toString())
                                )
                            }
                        }
                    }
                }
            }
        }
        lastExpandedRendered = shouldExpand
    }

    private fun applyCornerRadii(bg: GradientDrawable, geometry: IslandGeometry, radiusPx: Float) {
        if (geometry.topFlatBezelMerge) {
            bg.cornerRadii = floatArrayOf(
                0f, 0f,
                0f, 0f,
                radiusPx, radiusPx,
                radiusPx, radiusPx
            )
        } else {
            bg.cornerRadius = radiusPx
        }
    }

    private fun playBloomAppearAnimation(target: View) {
        target.scaleX = 0.28f
        target.scaleY = 0.72f
        target.alpha = 0f
        target.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(APPEAR_DURATION_MS)
            .setInterpolator(ISLAND_EASING)
            .start()
    }

    /**
     * Zero-jank GPU-composited expand/collapse morph:
     * Applies target layout size and corner radius EXACTLY ONCE per state transition,
     * pauses [waveform] during the morph, and animates purely with `scaleX`, `scaleY`,
     * `alpha`, and `translationY` — ZERO per-frame `requestLayout()`, `GradientDrawable`
     * allocation, or `updateViewLayout()` calls so BLASTBufferQueue NEVER saturates!
     */
    private fun morphCapsuleWidthAndRadiusLocked(
        root: LinearLayout,
        geometry: IslandGeometry,
        targetWidthPx: Int,
        targetRadiusPx: Float,
        waveform: LiveWaveformView,
        resumeWaveformAfterMorph: Boolean
    ) {
        morphWidthAnimator?.let { runCatching { it.cancel() } }
        morphWidthAnimator = null
        val prevW = root.width.takeIf { it > 0 } ?: root.layoutParams?.width ?: targetWidthPx
        val lp = root.layoutParams
        if (lp != null && lp.width != targetWidthPx) {
            lp.width = targetWidthPx
            root.layoutParams = lp
        }
        islandBgDrawable?.let { applyCornerRadii(it, geometry, targetRadiusPx) }

        val scaleStartX = (prevW.toFloat() / targetWidthPx.coerceAtLeast(1).toFloat()).coerceIn(0.65f, 1.35f)
        val scaleStartY = if (targetWidthPx > prevW) 0.86f else 1.08f
        root.pivotX = targetWidthPx / 2f
        root.pivotY = 0f
        root.scaleX = scaleStartX
        root.scaleY = scaleStartY
        root.alpha = 0.88f
        root.translationY = if (targetWidthPx > prevW) -dp(root.context, 2).toFloat() else dp(root.context, 2).toFloat()

        waveform.setPausedForMorph(true)
        root.animate().cancel()
        root.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .translationY(0f)
            .setDuration(MORPH_DURATION_MS)
            .setInterpolator(ISLAND_EASING)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    waveform.setPausedForMorph(false)
                    if (resumeWaveformAfterMorph && currentState.isScreenInteractive) {
                        waveform.startAnimating()
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    waveform.setPausedForMorph(false)
                }
            })
            .start()
    }

    private fun animateDismissAndRemoveLocked() {
        val view = rootIslandView ?: run {
            cancelAllAnimatorsLocked()
            return
        }
        if (isDismissing) return
        isDismissing = true
        cancelAllAnimatorsLocked()
        waveformView?.stopAnimating()
        view.animate()
            .scaleX(0.32f)
            .scaleY(0.72f)
            .alpha(0f)
            .setDuration(DISMISS_DURATION_MS)
            .setInterpolator(ISLAND_EASING)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    isDismissing = false
                    removeViewImmediateLocked()
                }

                override fun onAnimationCancel(animation: Animator) {
                    isDismissing = false
                }
            })
            .start()
    }

    private fun ensureOrbPulseAnimatorLocked(target: View, shouldPulse: Boolean) {
        if (!shouldPulse) {
            orbPulseAnimator?.let { runCatching { it.cancel() } }
            orbPulseAnimator = null
            return
        }
        val existing = orbPulseAnimator
        if (existing != null && existing.target === target && existing.isRunning) {
            return
        }
        orbPulseAnimator?.let { runCatching { it.cancel() } }
        orbPulseAnimator = ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0.35f).apply {
            duration = 950L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun cancelAllAnimatorsLocked() {
        orbPulseAnimator?.let { anim ->
            runCatching { anim.cancel() }
        }
        orbPulseAnimator = null
        morphWidthAnimator?.let { anim ->
            runCatching { anim.cancel() }
        }
        morphWidthAnimator = null
        waveformView?.stopAnimating()
        rootIslandView?.let { runCatching { it.animate().cancel() } }
    }

    private fun removeViewImmediateLocked() {
        cancelAllAnimatorsLocked()
        val view = rootIslandView
        val wm = attachedWindowManager
        rootIslandView = null
        headerRowView = null
        leftWingView = null
        rightWingView = null
        centerSpacerView = null
        statusOrbView = null
        statusTextView = null
        waveformView = null
        expandedContentView = null
        expandedPromptView = null
        allowButtonView = null
        cancelButtonView = null
        stopButtonView = null
        openJovinButtonView = null
        islandBgDrawable = null
        lastGeometry = null
        lastExpandedRendered = false
        isDismissing = false
        if (view != null && wm != null) {
            val attached = runCatching { view.isAttachedToWindow }.getOrDefault(true)
            if (attached) {
                runCatching { wm.removeViewImmediate(view) }
            }
        }
    }

    private fun resolveLiveGeometry(ctx: Context, wm: WindowManager): IslandGeometry {
        val isPortrait = ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        var screenW = ctx.resources.displayMetrics.widthPixels
        var statusBarTop = resolveFallbackStatusBarHeight(ctx)
        var cutoutRect: Rect? = null
        var pathTopPx: Float? = null
        var pathCenterYPx: Float? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                screenW = metrics.bounds.width().coerceAtLeast(1)
                val insets = metrics.windowInsets
                val topBar = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
                if (topBar > 0) statusBarTop = topBar
                val displayCutout = insets.displayCutout
                val rects = displayCutout?.boundingRects.orEmpty()
                cutoutRect = rects
                    .filter { it.top < max(statusBarTop, dp(ctx, 40)) && it.width() > 0 && it.height() > 0 }
                    .minByOrNull { abs(it.centerX() - (screenW / 2)) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val path = displayCutout?.cutoutPath
                    if (path != null) {
                        val rectF = RectF()
                        @Suppress("DEPRECATION")
                        path.computeBounds(rectF, true)
                        if (!rectF.isEmpty && rectF.top < max(statusBarTop, dp(ctx, 40))) {
                            pathTopPx = rectF.top
                            pathCenterYPx = rectF.centerY()
                        }
                    }
                }
            }
        }

        return computeIslandGeometry(
            isPortrait = isPortrait,
            screenWidthPx = screenW,
            statusBarTopInsetPx = statusBarTop,
            cutoutLeftPx = cutoutRect?.left,
            cutoutTopPx = cutoutRect?.top,
            cutoutRightPx = cutoutRect?.right,
            cutoutBottomPx = cutoutRect?.bottom,
            dp4Px = dp(ctx, 4),
            dp8Px = dp(ctx, 8),
            dp12Px = dp(ctx, 12),
            dp34Px = dp(ctx, 34),
            dp84Px = dp(ctx, 84),
            cutoutPathTopPx = pathTopPx,
            cutoutPathCenterYPx = pathCenterYPx
        )
    }

    private fun resolveFallbackStatusBarHeight(ctx: Context): Int {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else dp(ctx, 24)
    }

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics
        ).toInt()

    @VisibleForTesting
    fun hasRunningAnimatorForTesting(): Boolean =
        orbPulseAnimator?.isRunning == true ||
            morphWidthAnimator?.isRunning == true ||
            waveformView?.isAnimating() == true

    @VisibleForTesting
    fun resetForTesting() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        cancelAllAnimatorsLocked()
        currentState = PillState()
        lastGeometry = null
        lastExpandedRendered = false
        isDismissing = false
        onStopRequested = null
        onConfirmDecision = null
        rootIslandView = null
        attachedWindowManager = null
        attachedService = null
    }

    private val COLOR_PURE_OLED_BLACK = Color.parseColor("#000000")
    private val COLOR_HAIRLINE_STROKE = Color.parseColor("#26FFFFFF")
    private val COLOR_CREAM_TEXT = Color.parseColor("#FAF8F4")
    private val COLOR_EMERALD_ORB = Color.parseColor("#14B8A6")
    private val COLOR_CORAL_ORB = Color.parseColor("#E86A42")
    private val COLOR_ALLOW_TEAL = Color.parseColor("#146C61")
    private val COLOR_STOP_CORAL = Color.parseColor("#D95F3B")
    private val COLOR_OPEN_SURFACE = Color.parseColor("#1F292B")
}
