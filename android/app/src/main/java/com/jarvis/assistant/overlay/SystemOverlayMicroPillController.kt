package com.jarvis.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlin.math.abs
import kotlin.math.max

/**
 * True Dynamic Island Camera-Cutout System-Wide Micro-Pill Controller managed strictly
 * by [AccessibilityService].
 *
 * Guarantees:
 * - Uses `accessibilityService.getSystemService(WindowManager::class.java)` + `TYPE_ACCESSIBILITY_OVERLAY`
 *   (ZERO `SYSTEM_ALERT_WINDOW` permission required; NEVER uses `applicationContext`!).
 * - On API 30+: sets `fitInsetsTypes = 0` and `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`
 *   (`SHORT_EDGES` on API 28–29) so the capsule wraps accurately around the front punch-hole camera.
 * - NEVER uses `FLAG_LAYOUT_NO_LIMITS` (preserves accurate touch hit-testing on Android 14–17).
 * - Symmetrical equal-width Left/Right wings flanking a dead-center camera cutout spacer so zero text,
 *   icon, or click target ever collides with the physical lens.
 * - Automatically collapses to a sleek top-center jet-black pill (no dead-zone spacer) in landscape
 *   or on corner/no-cutout displays, re-measuring live on `onConfigurationChanged`.
 * - Pure lightweight native Android Views (no Compose UI views), explicitly canceling pulsing
 *   animators on hide/detach, and TalkBack-safe with zero per-tick `announceForAccessibility` spam.
 */
object SystemOverlayMicroPillController {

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

    /** Pure JVM-testable geometry computed for either portrait center-cutout Dynamic Island or fallback pill. */
    data class IslandGeometry(
        val useCutoutWrapMode: Boolean,
        val gravity: Int,
        val xOffsetPx: Int,
        val yOffsetPx: Int,
        val capsuleHeightPx: Int,
        val centerSpacerWidthPx: Int,
        val wingMinWidthPx: Int
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var attachedService: AccessibilityService? = null

    @Volatile
    private var attachedWindowManager: WindowManager? = null

    @Volatile
    private var rootContainerView: LinearLayout? = null

    @Volatile
    private var capsuleRowView: LinearLayout? = null

    @Volatile
    private var leftWingView: LinearLayout? = null

    @Volatile
    private var rightWingView: LinearLayout? = null

    @Volatile
    private var centerSpacerView: Space? = null

    @Volatile
    private var statusDotView: View? = null

    @Volatile
    private var pulseDotView: View? = null

    @Volatile
    private var statusTextView: TextView? = null

    @Volatile
    private var stopButtonView: ImageButton? = null

    @Volatile
    private var drawerView: LinearLayout? = null

    @Volatile
    private var drawerPromptView: TextView? = null

    @Volatile
    private var allowButtonView: TextView? = null

    @Volatile
    private var cancelButtonView: TextView? = null

    @Volatile
    private var stopSessionButtonView: TextView? = null

    @Volatile
    private var dotPulseAnimator: ObjectAnimator? = null

    @Volatile
    private var currentState: PillState = PillState()

    @Volatile
    private var lastAnnouncedConfirmation: String? = null

    @Volatile
    private var lastGeometry: IslandGeometry? = null

    @Volatile
    var onStopRequested: (() -> Unit)? = null

    @Volatile
    var onConfirmDecision: ((approved: Boolean) -> Unit)? = null

    @JvmStatic
    fun currentState(): PillState = currentState

    @JvmStatic
    fun isOverlayAttached(): Boolean = rootContainerView != null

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
            cancelPulseAnimatorLocked()
            removeViewImmediateLocked()
            attachedWindowManager = null
            attachedService = null
            lastGeometry = null
        }
    }

    @JvmStatic
    fun onConfigurationChanged() {
        runOnMain {
            if (rootContainerView != null) {
                // Rebuild cleanly so portrait <-> landscape symmetry & cutout spacer match immediately.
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
        runOnMain { renderLocked(forceRemeasure = false) }
    }

    @JvmStatic
    fun updateState(
        isLiveActive: Boolean = currentState.isLiveActive,
        isAgentActive: Boolean = currentState.isAgentActive,
        statusLabel: String = currentState.statusLabel,
        pendingConfirmationPrompt: String? = currentState.pendingConfirmationPrompt
    ) {
        val cleanPrompt = pendingConfirmationPrompt?.trim()?.takeIf { it.isNotEmpty() }?.take(88)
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
        lastAnnouncedConfirmation = null
        runOnMain {
            cancelPulseAnimatorLocked()
            removeViewImmediateLocked()
        }
    }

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
     * Pure JVM-testable Dynamic Island geometry calculator:
     * - Detects genuine portrait top-center punch-hole camera cutouts.
     * - Computes symmetrical wing widths & camera dead-zone spacer (`cutoutWidth + 12dp`).
     * - Falls back cleanly to a compact top-center pill in landscape or corner/no-cutout screens.
     */
    @JvmStatic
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
        dp84Px: Int
    ): IslandGeometry {
        val safeScreenW = max(1, screenWidthPx)
        val hasCutout = cutoutLeftPx != null && cutoutTopPx != null && cutoutRightPx != null && cutoutBottomPx != null
        if (isPortrait && hasCutout) {
            val cLeft = cutoutLeftPx!!
            val cTop = cutoutTopPx!!
            val cRight = cutoutRightPx!!
            val cBottom = cutoutBottomPx!!
            val cWidth = max(0, cRight - cLeft)
            val cHeight = max(0, cBottom - cTop)
            val cCenterX = (cLeft + cRight) / 2
            val isTopCenterPunchHole = cWidth > 0 &&
                cHeight > 0 &&
                cTop < max(statusBarTopInsetPx, dp34Px) &&
                abs(cCenterX - (safeScreenW / 2)) <= (safeScreenW * 0.12f)
            if (isTopCenterPunchHole) {
                val capsuleH = max(cHeight + dp8Px, dp34Px)
                return IslandGeometry(
                    useCutoutWrapMode = true,
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                    xOffsetPx = cCenterX - (safeScreenW / 2),
                    yOffsetPx = max(0, cTop - dp4Px),
                    capsuleHeightPx = capsuleH,
                    centerSpacerWidthPx = cWidth + dp12Px,
                    wingMinWidthPx = dp84Px
                )
            }
        }
        return IslandGeometry(
            useCutoutWrapMode = false,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            xOffsetPx = 0,
            yOffsetPx = max(0, statusBarTopInsetPx) + dp8Px,
            capsuleHeightPx = dp34Px,
            centerSpacerWidthPx = 0,
            wingMinWidthPx = 0
        )
    }

    /** Pure JVM-testable policy descriptor for display-cutout & fit-insets handling by API level. */
    data class CutoutWindowPolicy(
        val applyFitInsetsZero: Boolean,
        val cutoutModeLabel: String
    )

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
     * `WindowManager.LayoutParams` factory obeying Android 8–17 rules:
     * - `WRAP_CONTENT` × `WRAP_CONTENT`
     * - `TYPE_ACCESSIBILITY_OVERLAY`
     * - `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN` (NO `FLAG_LAYOUT_NO_LIMITS`!)
     * - Literal `Build.VERSION.SDK_INT` guards for `fitInsetsTypes = 0` +
     *   `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` (API 30+) and `SHORT_EDGES` (API 28–29).
     */
    @JvmStatic
    fun buildLayoutParams(geometry: IslandGeometry): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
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

    /** Convenience overload for legacy/unit callers computing standard non-cutout pill params. */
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

    /** Compact single-word label inside the left wing of the Dynamic Island capsule. */
    @JvmStatic
    fun toCompactIslandLabel(state: PillState): String {
        if (!state.pendingConfirmationPrompt.isNullOrBlank()) return "Confirm?"
        val raw = state.statusLabel.lowercase()
        return when {
            raw.contains("open") -> "Opening"
            raw.contains("confirm") -> "Confirm?"
            raw.contains("mute") -> "Muted"
            raw.contains("speak") -> "Speaking"
            state.isAgentActive -> "Working"
            else -> "Listening"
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
            lastAnnouncedConfirmation = null
            cancelPulseAnimatorLocked()
            removeViewImmediateLocked()
            return
        }
        val service = attachedService ?: return
        val wm = attachedWindowManager ?: return
        val geometry = resolveLiveGeometry(service, wm)
        val geometryChanged = lastGeometry != geometry
        if (forceRemeasure && geometryChanged && rootContainerView != null) {
            removeViewImmediateLocked()
        }
        val existing = rootContainerView
        if (existing == null) {
            val created = buildNativeIslandView(service, geometry)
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
                false
            }
            if (!added) return
            rootContainerView = created
            lastGeometry = geometry
            applyStylingAndContent(service, state, geometry)
        } else {
            applyStylingAndContent(service, state, geometry)
            if (geometryChanged) {
                val params = buildLayoutParams(geometry)
                runCatching { wm.updateViewLayout(existing, params) }
                lastGeometry = geometry
            }
        }
    }

    private fun buildNativeIslandView(ctx: Context, geometry: IslandGeometry): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Jovin active overlay"
            elevation = dp(ctx, 8).toFloat()
        }

        val capsule = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = geometry.capsuleHeightPx
            val sidePad = if (geometry.useCutoutWrapMode) dp(ctx, 10) else dp(ctx, 12)
            setPadding(sidePad, dp(ctx, 3), sidePad, dp(ctx, 3))
            isClickable = true
            isFocusable = false
            setOnClickListener {
                // Tap toggles expanded drawer cleanly below the camera/status-bar edge.
                val cur = currentState
                val nextExpanded = if (!cur.pendingConfirmationPrompt.isNullOrBlank()) true else !cur.isExpanded
                currentState = cur.copy(isExpanded = nextExpanded)
                runOnMain { renderLocked(forceRemeasure = false) }
            }
        }

        val leftWing = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (geometry.useCutoutWrapMode) {
                Gravity.END or Gravity.CENTER_VERTICAL
            } else {
                Gravity.CENTER_VERTICAL
            }
            if (geometry.useCutoutWrapMode) {
                minimumWidth = geometry.wingMinWidthPx
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            } else {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
        }

        val dot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 7), dp(ctx, 7)).apply {
                marginEnd = dp(ctx, 6)
            }
        }

        val label = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = if (geometry.useCutoutWrapMode) dp(ctx, 82) else dp(ctx, 160)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        leftWing.addView(dot)
        leftWing.addView(label)

        val spacer = Space(ctx).apply {
            visibility = if (geometry.useCutoutWrapMode && geometry.centerSpacerWidthPx > 0) {
                View.VISIBLE
            } else {
                View.GONE
            }
            layoutParams = LinearLayout.LayoutParams(
                geometry.centerSpacerWidthPx,
                max(1, geometry.capsuleHeightPx - dp(ctx, 6))
            )
        }

        val rightWing = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (geometry.useCutoutWrapMode) {
                Gravity.START or Gravity.CENTER_VERTICAL
            } else {
                Gravity.CENTER_VERTICAL
            }
            if (geometry.useCutoutWrapMode) {
                minimumWidth = geometry.wingMinWidthPx
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            } else {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(ctx, 8)
                }
            }
        }

        val pulseDot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 6), dp(ctx, 6)).apply {
                marginStart = if (geometry.useCutoutWrapMode) dp(ctx, 4) else 0
                marginEnd = dp(ctx, 6)
            }
        }

        val stopBtn = ImageButton(ctx).apply {
            val iconBox = if (geometry.useCutoutWrapMode) max(dp(ctx, 28), geometry.capsuleHeightPx - dp(ctx, 8)) else dp(ctx, 32)
            layoutParams = LinearLayout.LayoutParams(iconBox, iconBox)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Stop Jovin"
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setPadding(dp(ctx, 6), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6))
            setOnClickListener {
                triggerStop()
            }
        }

        rightWing.addView(pulseDot)
        rightWing.addView(stopBtn)

        capsule.addView(leftWing)
        capsule.addView(spacer)
        capsule.addView(rightWing)

        // Expandable Drawer positioned cleanly below camera/status-bar edge (0 notification-shade conflict).
        val drawer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(ctx, 6)
            }
        }

        val drawerPrompt = TextView(ctx).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(ctx, 250)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(ctx, 8)
            }
        }

        val actionsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val allowBtn = TextView(ctx).apply {
            text = "Allow"
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            minWidth = dp(ctx, 84)
            setPadding(dp(ctx, 18), dp(ctx, 8), dp(ctx, 18), dp(ctx, 8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            contentDescription = "Allow action"
            setOnClickListener {
                onConfirmDecision?.invoke(true)
                updateState(pendingConfirmationPrompt = null)
            }
        }

        val cancelBtn = TextView(ctx).apply {
            text = "Cancel"
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            minWidth = dp(ctx, 84)
            setPadding(dp(ctx, 18), dp(ctx, 8), dp(ctx, 18), dp(ctx, 8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            contentDescription = "Cancel action"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 8)
            }
            setOnClickListener {
                onConfirmDecision?.invoke(false)
                updateState(pendingConfirmationPrompt = null)
            }
        }

        val stopSessionBtn = TextView(ctx).apply {
            text = "Stop Session"
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            minWidth = dp(ctx, 140)
            setPadding(dp(ctx, 20), dp(ctx, 8), dp(ctx, 20), dp(ctx, 8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            contentDescription = "Stop Jovin session"
            setOnClickListener {
                triggerStop()
            }
        }

        actionsRow.addView(allowBtn)
        actionsRow.addView(cancelBtn)
        actionsRow.addView(stopSessionBtn)

        drawer.addView(drawerPrompt)
        drawer.addView(actionsRow)

        root.addView(capsule)
        root.addView(drawer)

        capsuleRowView = capsule
        leftWingView = leftWing
        rightWingView = rightWing
        centerSpacerView = spacer
        statusDotView = dot
        pulseDotView = pulseDot
        statusTextView = label
        stopButtonView = stopBtn
        drawerView = drawer
        drawerPromptView = drawerPrompt
        allowButtonView = allowBtn
        cancelButtonView = cancelBtn
        stopSessionButtonView = stopSessionBtn
        return root
    }

    private fun triggerStop() {
        TaskEpochCoordinator.abortAndPivot("system_overlay_stop")
        onStopRequested?.invoke()
        hide("overlay_stop_button")
    }

    private fun applyStylingAndContent(ctx: Context, state: PillState, geometry: IslandGeometry) {
        val root = rootContainerView ?: return
        val capsule = capsuleRowView ?: return
        val dot = statusDotView ?: return
        val pulseDot = pulseDotView ?: return
        val label = statusTextView ?: return
        val stopBtn = stopButtonView ?: return
        val drawer = drawerView ?: return
        val drawerPrompt = drawerPromptView ?: return
        val allowBtn = allowButtonView ?: return
        val cancelBtn = cancelButtonView ?: return
        val stopSessionBtn = stopSessionButtonView ?: return

        val hasConfirm = !state.pendingConfirmationPrompt.isNullOrBlank()
        val isListeningOrConfirm = hasConfirm || (state.isLiveActive && !state.statusLabel.contains("mute", ignoreCase = true))
        val borderColor = if (isListeningOrConfirm) COLOR_TERRACOTTA else COLOR_EMERALD_TEAL
        val accentColor = if (hasConfirm) COLOR_TERRACOTTA else COLOR_EMERALD_TEAL

        capsule.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = (geometry.capsuleHeightPx / 2f).coerceAtLeast(dp(ctx, 17).toFloat())
            setColor(COLOR_JET_BLACK)
            setStroke(dp(ctx, 1), borderColor)
        }
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }
        pulseDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(borderColor)
        }
        label.setTextColor(COLOR_CREAM_TEXT)
        val compactLabel = toCompactIslandLabel(state)
        label.text = compactLabel
        stopBtn.setColorFilter(COLOR_CREAM_TEXT)
        root.contentDescription = if (hasConfirm) state.pendingConfirmationPrompt.orEmpty() else compactLabel

        // Manage subtle pulsing animator cleanly (never leaks after hide/detach).
        ensurePulseAnimatorLocked(pulseDot, shouldPulse = state.isLiveActive || state.isAgentActive || hasConfirm)

        if (state.isExpanded || hasConfirm) {
            drawer.visibility = View.VISIBLE
            drawer.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 22).toFloat()
                setColor(COLOR_JET_BLACK)
                setStroke(dp(ctx, 1), borderColor)
            }
            drawerPrompt.setTextColor(COLOR_CREAM_TEXT)
            drawerPrompt.text = when {
                hasConfirm -> state.pendingConfirmationPrompt.orEmpty()
                state.statusLabel.isNotBlank() -> state.statusLabel
                state.isAgentActive -> "Jovin is working on screen"
                else -> "Jovin live voice active"
            }
            if (hasConfirm) {
                allowBtn.visibility = View.VISIBLE
                cancelBtn.visibility = View.VISIBLE
                stopSessionBtn.visibility = View.GONE
                allowBtn.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, 24).toFloat()
                    setColor(COLOR_EMERALD_TEAL)
                }
                allowBtn.setTextColor(Color.WHITE)
                cancelBtn.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, 24).toFloat()
                    setColor(COLOR_TERRACOTTA)
                }
                cancelBtn.setTextColor(Color.WHITE)
                if (lastAnnouncedConfirmation != state.pendingConfirmationPrompt) {
                    lastAnnouncedConfirmation = state.pendingConfirmationPrompt
                    root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
            } else {
                allowBtn.visibility = View.GONE
                cancelBtn.visibility = View.GONE
                stopSessionBtn.visibility = View.VISIBLE
                stopSessionBtn.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, 24).toFloat()
                    setColor(COLOR_TERRACOTTA)
                }
                stopSessionBtn.setTextColor(Color.WHITE)
                root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }
        } else {
            drawer.visibility = View.GONE
            root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            lastAnnouncedConfirmation = null
        }
    }

    private fun ensurePulseAnimatorLocked(target: View, shouldPulse: Boolean) {
        if (!shouldPulse) {
            cancelPulseAnimatorLocked()
            return
        }
        val existing = dotPulseAnimator
        if (existing != null && existing.target === target && existing.isRunning) {
            return
        }
        cancelPulseAnimatorLocked()
        dotPulseAnimator = ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0.25f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun cancelPulseAnimatorLocked() {
        dotPulseAnimator?.let { anim ->
            runCatching { anim.cancel() }
        }
        dotPulseAnimator = null
    }

    private fun removeViewImmediateLocked() {
        cancelPulseAnimatorLocked()
        val view = rootContainerView
        val wm = attachedWindowManager
        rootContainerView = null
        capsuleRowView = null
        leftWingView = null
        rightWingView = null
        centerSpacerView = null
        statusDotView = null
        pulseDotView = null
        statusTextView = null
        stopButtonView = null
        drawerView = null
        drawerPromptView = null
        allowButtonView = null
        cancelButtonView = null
        stopSessionButtonView = null
        lastGeometry = null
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                screenW = metrics.bounds.width().coerceAtLeast(1)
                val insets = metrics.windowInsets
                val topBar = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
                if (topBar > 0) statusBarTop = topBar
                val rects = insets.displayCutout?.boundingRects.orEmpty()
                cutoutRect = rects
                    .filter { it.top < max(statusBarTop, dp(ctx, 40)) && it.width() > 0 && it.height() > 0 }
                    .minByOrNull { abs(it.centerX() - (screenW / 2)) }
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
            dp84Px = dp(ctx, 84)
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
    fun hasRunningAnimatorForTesting(): Boolean = dotPulseAnimator?.isRunning == true

    @VisibleForTesting
    fun resetForTesting() {
        cancelPulseAnimatorLocked()
        currentState = PillState()
        lastAnnouncedConfirmation = null
        lastGeometry = null
        onStopRequested = null
        onConfirmDecision = null
        rootContainerView = null
        attachedWindowManager = null
        attachedService = null
    }

    private val COLOR_JET_BLACK = Color.parseColor("#0A0D0E")
    private val COLOR_CREAM_TEXT = Color.parseColor("#FAF8F4")
    private val COLOR_EMERALD_TEAL = Color.parseColor("#146C61")
    private val COLOR_TERRACOTTA = Color.parseColor("#D96B43")
}
