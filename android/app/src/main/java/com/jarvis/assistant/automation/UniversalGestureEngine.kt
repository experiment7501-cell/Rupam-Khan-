package com.jarvis.assistant.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.Keep
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import kotlin.coroutines.resume

@Keep
data class GestureExecutionResult(
    val ok: Boolean,
    val method: String,
    val message: String,
    val changed: Boolean = false,
    val foundElement: GroundedUiElement? = null
)

/**
 * Injectable gesture dispatcher abstraction enabling deterministic zero-OS Robolectric testing.
 */
interface GestureDispatchBackend {
    suspend fun dispatchPath(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean

    suspend fun dispatchPinch(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        durationMs: Long
    ): Boolean

    fun performGlobal(globalAction: Int): Boolean
    fun clearAndSetText(targetText: String, newText: String): Boolean
    fun captureSnapshot(): GroundedScreenSnapshot
    fun launchIntent(intent: Intent): Boolean
    fun semanticClickElement(target: GroundedUiElement, screenWidth: Int, screenHeight: Int): Boolean = false
    fun wasLastGestureCancelledByHuman(): Boolean = false
    fun isElementOccludedByVisibleIme(target: GroundedUiElement, screenHeight: Int): Boolean = target.imeObscured
    fun submitImeEnter(): Boolean = false
}

class RealAccessibilityGestureBackend(
    private val context: Context? = null,
    private val serviceProvider: () -> JarvisAccessibilityService? = { JarvisAccessibilityService.getInstance() }
) : GestureDispatchBackend {

    private val gestureMutex = kotlinx.coroutines.sync.Mutex()

    @Volatile
    private var lastGestureCancelledByHuman: Boolean = false

    override fun wasLastGestureCancelledByHuman(): Boolean = lastGestureCancelledByHuman

    private fun resolveLiveInsetSafeBounds(svc: AccessibilityService): InsetSafeBounds? {
        val wm = svc.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                val b = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout()
                )
                val gestureInsets = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemGestures())
                val imeInsets = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.ime())
                InsetSafeBounds(
                    screenWidth = b.width().coerceAtLeast(1),
                    screenHeight = b.height().coerceAtLeast(1),
                    leftInsetPx = insets.left,
                    topInsetPx = insets.top,
                    rightInsetPx = insets.right,
                    bottomInsetPx = insets.bottom,
                    imeBottomInsetPx = imeInsets.bottom,
                    systemGestureLeftPx = gestureInsets.left,
                    systemGestureRightPx = gestureInsets.right
                )
            }.getOrNull()
        } else {
            val dm = svc.resources?.displayMetrics ?: return null
            InsetSafeBounds(
                screenWidth = dm.widthPixels.coerceAtLeast(1),
                screenHeight = dm.heightPixels.coerceAtLeast(1)
            )
        }
    }

    override suspend fun dispatchPath(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean {
        val svc = serviceProvider() ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val safe = resolveLiveInsetSafeBounds(svc)
        val clamped = if (safe != null) {
            safe.clampSwipeAvoidBackGesture(startX, startY, endX, endY)
        } else {
            floatArrayOf(startX, startY, endX, endY)
        }
        val path = Path().apply {
            moveTo(clamped[0], clamped[1])
            if (clamped[0] != clamped[2] || clamped[1] != clamped[3]) {
                lineTo(clamped[2], clamped[3])
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return awaitGesture(svc, gesture)
    }

    override suspend fun dispatchPinch(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        durationMs: Long
    ): Boolean {
        val svc = serviceProvider() ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val near = 90f
        val far = 310f
        val (dStart, dEnd) = if (zoomIn) near to far else far to near
        val p1 = Path().apply {
            moveTo(centerX - dStart, centerY)
            lineTo(centerX - dEnd, centerY)
        }
        val p2 = Path().apply {
            moveTo(centerX + dStart, centerY)
            lineTo(centerX + dEnd, centerY)
        }
        val dur = durationMs.coerceIn(120L, 900L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, dur))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, dur))
            .build()
        return awaitGesture(svc, gesture)
    }

    private suspend fun awaitGesture(svc: AccessibilityService, gesture: GestureDescription): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        lastGestureCancelledByHuman = false
        gestureMutex.lock()
        return try {
            val outcome = withTimeoutOrNull(GESTURE_CALLBACK_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val dispatched = try {
                        svc.dispatchGesture(
                            gesture,
                            object : AccessibilityService.GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    lastGestureCancelledByHuman = false
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    // User physically touched the screen -> honor human takeover
                                    lastGestureCancelledByHuman = true
                                    if (cont.isActive) cont.resume(false)
                                }
                            },
                            null
                        )
                    } catch (_: Exception) {
                        false
                    }
                    if (!dispatched && cont.isActive) {
                        cont.resume(false)
                    }
                }
            }
            outcome == true
        } finally {
            gestureMutex.unlock()
        }
    }

    override fun performGlobal(globalAction: Int): Boolean {
        val svc = serviceProvider() ?: return false
        return try {
            svc.performGlobalAction(globalAction)
        } catch (_: Exception) {
            false
        }
    }

    override fun isElementOccludedByVisibleIme(target: GroundedUiElement, screenHeight: Int): Boolean {
        val svc = serviceProvider() ?: return target.imeObscured
        val wins = runCatching { svc.windows }.getOrNull().orEmpty()
        val imeRect = wins.firstOrNull {
            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }?.let { w ->
            val r = android.graphics.Rect()
            runCatching { w.getBoundsInScreen(r) }
            ScreenRect(r.left, r.top, r.right, r.bottom)
        } ?: return false
        if (!AndroidOodaRuntime.isGenuineImeWindowVisible(imeRect, screenHeight)) return false
        return ScreenRect(target.left, target.top, target.right, target.bottom).intersects(imeRect)
    }

    override fun semanticClickElement(
        target: GroundedUiElement,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        val svc = serviceProvider() ?: return false
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return false
        val match = findNodeMatchingBoundsOrLabel(root, target) ?: return false
        // Guard against stale pre-animation nodes
        val refreshed = runCatching { match.refresh() }.getOrDefault(false)
        if (!refreshed || !runCatching { match.isVisibleToUser }.getOrDefault(false)) return false
        val r = android.graphics.Rect()
        runCatching { match.getBoundsInScreen(r) }
        if (r.isEmpty) return false

        // Climb up to 4 ancestors while rejecting giant backdrop containers (>85% of screen area)
        var cur: AccessibilityNodeInfo? = match
        var depth = 0
        while (cur != null && depth <= AndroidOodaRuntime.MAX_ANCESTOR_CLIMB_DEPTH) {
            val cb = android.graphics.Rect()
            runCatching { cur.getBoundsInScreen(cb) }
            val sr = ScreenRect(cb.left, cb.top, cb.right, cb.bottom)
            val isBackdrop = AndroidOodaRuntime.isGiantBackdropContainer(sr, screenWidth, screenHeight)
            val visible = runCatching { cur.isVisibleToUser }.getOrDefault(false)
            val enabled = runCatching { cur.isEnabled }.getOrDefault(false)
            val clickable = runCatching { cur.isClickable }.getOrDefault(false)
            if (visible && enabled && clickable && !isBackdrop) {
                if (runCatching { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                    return true
                }
            }
            cur = runCatching { cur.parent }.getOrNull()
            depth++
        }
        return false
    }

    private fun findNodeMatchingBoundsOrLabel(
        node: AccessibilityNodeInfo?,
        target: GroundedUiElement,
        depth: Int = 0
    ): AccessibilityNodeInfo? {
        if (node == null || depth > AndroidOodaRuntime.MAX_DEPTH) return null
        val r = android.graphics.Rect()
        runCatching { node.getBoundsInScreen(r) }
        val sameCenter = kotlin.math.abs(r.centerX() - target.centerX) <= 24 &&
            kotlin.math.abs(r.centerY() - target.centerY) <= 24 &&
            !r.isEmpty
        if (sameCenter && runCatching { node.isVisibleToUser }.getOrDefault(false)) {
            val lbl = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
            if (target.label.isBlank() || lbl.equals(target.label, ignoreCase = true) ||
                lbl.contains(target.label.take(12), ignoreCase = true)
            ) {
                return node
            }
        }
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = findNodeMatchingBoundsOrLabel(child, target, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    override fun clearAndSetText(targetText: String, newText: String): Boolean {
        val svc = serviceProvider() ?: return false
        val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val editable = findEditableNode(root, targetText) ?: return false
        val isPassword = runCatching { editable.isPassword }.getOrDefault(false)
        val readEffective: () -> String = {
            runCatching { editable.refresh() }
            val showingHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { editable.isShowingHintText }.getOrDefault(false)
            } else {
                false
            }
            if (showingHint) "" else editable.text?.toString().orEmpty()
        }
        val res = AndroidOodaRuntime.performVerifiedTextInput(
            expectedText = newText,
            isSensitiveOrPassword = isPassword,
            attemptSetText = { txt ->
                try {
                    // Silent typing first (ACTION_FOCUS + ACTION_SET_TEXT without forcing keyboard clutter)
                    editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val setArgs = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, txt)
                    }
                    editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
                } catch (_: Exception) {
                    false
                }
            },
            readBackEffectiveText = readEffective,
            attemptSensitiveClipboardPaste = { txt ->
                val ctx = context ?: svc
                AndroidOodaRuntime.pasteSensitiveClipAndClear(ctx, txt) {
                    runCatching {
                        editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        // Replace-before-paste: select all existing non-hint text so we never produce "HomeShyamsundar"
                        val existing = readEffective()
                        if (existing.isNotEmpty()) {
                            val selArgs = Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
                            }
                            editable.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                        }
                        editable.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }.getOrDefault(false)
                }
            }
        )
        return res.ok && res.verified
    }

    override fun submitImeEnter(): Boolean = performImeEnter()

    fun performImeEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val svc = serviceProvider() ?: return false
        val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val focused = findEditableNode(root, "") ?: return false
        val supportsImeEnter = runCatching {
            focused.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id }
        }.getOrDefault(false)
        if (!supportsImeEnter) return false
        return runCatching {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }.getOrDefault(false)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) {
            val showingHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { node.isShowingHintText }.getOrDefault(false)
            } else {
                false
            }
            val effText = if (showingHint) "" else node.text?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { node.hintText?.toString().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            if (query.isBlank() ||
                node.isFocused ||
                effText.contains(query, ignoreCase = true) ||
                hint.contains(query, ignoreCase = true) ||
                node.contentDescription?.toString()?.contains(query, ignoreCase = true) == true
            ) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findEditableNode(try { node.getChild(i) } catch (_: Exception) { null }, query)
            if (found != null) return found
        }
        return if (query.isBlank() && node.isEditable) node else null
    }

    override fun captureSnapshot(): GroundedScreenSnapshot {
        return UniversalScreenGrounder.captureCurrentScreen(serviceProvider())
    }

    override fun launchIntent(intent: Intent): Boolean {
        val ctx = context ?: serviceProvider() ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opts = DynamicDeviceDirectory.createBalSafeActivityOptions(
                isForegroundVisible = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && opts != null) {
                runCatching { ctx.startActivity(intent, opts.toBundle()) }
                    .onFailure { ctx.startActivity(intent) }
            } else {
                ctx.startActivity(intent)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val GESTURE_CALLBACK_TIMEOUT_MS = 1_500L
    }
}

/**
 * Wave 4.5 Universal Android Gesture Engine.
 * Gesture-first (`dispatchGesture` + coroutine suspend-await callback) with:
 * - Safe-zone clamping (`y: 6..94%`, `x: 7..93%`) avoiding system status/nav bars
 * - Instagram Reels / YouTube Shorts flick profiles
 * - YouTube below-player safe scroll (`y` starts below player pane)
 * - Tap, double-tap, long-press, swipe, 2-finger pinch-zoom
 * - Pre-filled clear (`clear_first = true`)
 * - Bounded `boundedScrollAndFind`
 * - Tier-0 direct intents (`geo:`, `google.navigation:`, Flipkart, Amazon, Meesho, Myntra, WhatsApp)
 */
class UniversalGestureEngine(
    private val backend: GestureDispatchBackend = RealAccessibilityGestureBackend(),
    private val settleDelayMs: Long = DEFAULT_SETTLE_DELAY_MS
) {

    fun clampSafeX(rawX: Float, widthPx: Int): Float {
        val minX = widthPx * SAFE_X_MIN_RATIO
        val maxX = widthPx * SAFE_X_MAX_RATIO
        return rawX.coerceIn(minX, maxX)
    }

    fun clampSafeY(rawY: Float, heightPx: Int): Float {
        val minY = heightPx * SAFE_Y_MIN_RATIO
        val maxY = heightPx * SAFE_Y_MAX_RATIO
        return rawY.coerceIn(minY, maxY)
    }

    suspend fun smartScroll(direction: String = "down", distanceRatio: Float = 0.48f): GestureExecutionResult {
        val before = backend.captureSnapshot()
        if (before.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe scroll block hai.")
        }
        val dir = direction.trim().lowercase()
        val w = before.widthPx.coerceAtLeast(360)
        val h = before.heightPx.coerceAtLeast(640)
        val isYouTube = before.packageName.equals("com.google.android.youtube", ignoreCase = true)

        val observedScrollables = before.elements
            .filter { it.isScrollable }
            .map { el ->
                ObservedNode(
                    nodeId = el.id,
                    windowId = 1,
                    packageName = before.packageName,
                    className = el.className,
                    semanticRole = "list",
                    rawText = el.text,
                    isShowingHintText = false,
                    contentDesc = el.contentDescription,
                    hintText = "",
                    viewId = el.viewId,
                    bounds = ScreenRect(el.left, el.top, el.right, el.bottom),
                    clickable = el.isClickable,
                    editable = el.isEditable,
                    scrollable = true,
                    checked = false,
                    selected = false,
                    enabled = true,
                    focused = false,
                    isPassword = el.isPassword,
                    supportsScrollForward = el.supportsScrollForward,
                    supportsScrollBackward = el.supportsScrollBackward
                )
            }
        val bestScrollable = AndroidOodaRuntime.selectBestScrollableContainer(
            nodes = observedScrollables,
            direction = dir,
            requireActionSupport = observedScrollables.any { it.supportsScrollForward || it.supportsScrollBackward }
        )
        val swipeCenterX = if (bestScrollable != null) {
            bestScrollable.bounds.centerX.toFloat().coerceIn(w * 0.25f, w * 0.75f)
        } else {
            w * 0.5f
        }
        val (sx, sy, ex, ey) = when (dir) {
            "up" -> {
                val baseStart = if (isYouTube) h * 0.46f else h * 0.28f
                val delta = (h * distanceRatio).coerceIn(h * 0.22f, h * 0.56f)
                Quad(swipeCenterX, baseStart, swipeCenterX, baseStart + delta)
            }
            "left" -> Quad(w * 0.80f, h * 0.50f, w * 0.20f, h * 0.50f)
            "right" -> Quad(w * 0.20f, h * 0.50f, w * 0.80f, h * 0.50f)
            else -> {
                // "down" => finger drags bottom -> top
                val baseStart = if (isYouTube) h * 0.84f else h * 0.74f
                val minEnd = if (isYouTube) h * 0.42f else h * 0.24f
                Quad(swipeCenterX, baseStart, swipeCenterX, maxOf(minEnd, baseStart - h * distanceRatio))
            }
        }
        val ok = backend.dispatchPath(
            clampSafeX(sx, w), clampSafeY(sy, h),
            clampSafeX(ex, w), clampSafeY(ey, h),
            durationMs = 310L
        )
        if (!ok) {
            val humanCancelled = backend.wasLastGestureCancelledByHuman()
            return GestureExecutionResult(
                ok = false,
                method = if (humanCancelled) "HUMAN_TOUCH_PAUSED" else "gesture_scroll",
                message = if (humanCancelled) "Aapne screen touch ki, isliye ruk gaya." else "Scroll nahi ho paya."
            )
        }
        JarvisPipelineDiagnostics.recordAndroidGestureScroll()
        if (settleDelayMs > 0L) delay(settleDelayMs)
        val after = backend.captureSnapshot()
        val changed = UniversalScreenGrounder.hasScreenChanged(before.fingerprint, after.fingerprint)
        return GestureExecutionResult(
            ok = true,
            method = if (isYouTube) "youtube_below_player_scroll" else "gesture_scroll_$dir",
            message = if (changed) "Scroll kar diya." else "Screen ka end aa gaya lagta hai.",
            changed = changed
        )
    }

    suspend fun flickReelOrShort(next: Boolean = true): GestureExecutionResult {
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe swipe block hai.")
        }
        val w = snap.widthPx.coerceAtLeast(360)
        val h = snap.heightPx.coerceAtLeast(640)
        val startY = if (next) h * 0.82f else h * 0.22f
        val endY = if (next) h * 0.16f else h * 0.82f
        val ok = backend.dispatchPath(
            clampSafeX(w * 0.50f, w), clampSafeY(startY, h),
            clampSafeX(w * 0.50f, w), clampSafeY(endY, h),
            durationMs = 190L
        )
        if (ok) {
            JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
            if (settleDelayMs > 0L) delay(settleDelayMs)
        }
        return GestureExecutionResult(
            ok = ok,
            method = if (next) "reel_flick_next" else "reel_flick_prev",
            message = if (ok) (if (next) "Agla reel." else "Pichla reel.") else "Swipe nahi ho paya.",
            changed = ok
        )
    }

    suspend fun tapNormalized(xPct: Float, yPct: Float): GestureExecutionResult {
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe tap block hai.")
        }
        val x = clampSafeX((xPct / 100f) * snap.widthPx, snap.widthPx)
        val y = clampSafeY((yPct / 100f) * snap.heightPx, snap.heightPx)
        val ok = backend.dispatchPath(x, y, x, y, durationMs = 65L)
        if (ok) {
            JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
            if (settleDelayMs > 0L) delay(settleDelayMs)
        }
        return GestureExecutionResult(ok, "gesture_tap", if (ok) "Tap kar diya." else "Tap nahi ho paya.", changed = ok)
    }

    suspend fun doubleTapNormalized(xPct: Float = 50f, yPct: Float = 50f): GestureExecutionResult {
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe tap block hai.")
        }
        val x = clampSafeX((xPct / 100f) * snap.widthPx, snap.widthPx)
        val y = clampSafeY((yPct / 100f) * snap.heightPx, snap.heightPx)
        val ok1 = backend.dispatchPath(x, y, x, y, durationMs = 55L)
        if (settleDelayMs > 0L) delay(75L)
        val ok2 = backend.dispatchPath(x, y, x, y, durationMs = 55L)
        val ok = ok1 && ok2
        if (ok) JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
        return GestureExecutionResult(ok, "gesture_double_tap", if (ok) "Double tap ho gaya." else "Double tap failed.", changed = ok)
    }

    suspend fun longPressNormalized(xPct: Float = 50f, yPct: Float = 50f): GestureExecutionResult {
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe long press block hai.")
        }
        val x = clampSafeX((xPct / 100f) * snap.widthPx, snap.widthPx)
        val y = clampSafeY((yPct / 100f) * snap.heightPx, snap.heightPx)
        val ok = backend.dispatchPath(x, y, x, y, durationMs = 680L)
        if (ok) JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
        return GestureExecutionResult(ok, "gesture_long_press", if (ok) "Long press ho gaya." else "Long press failed.", changed = ok)
    }

    suspend fun pinchZoom(zoomIn: Boolean = true): GestureExecutionResult {
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe zoom block hai.")
        }
        val ok = backend.dispatchPinch(
            centerX = snap.widthPx * 0.5f,
            centerY = snap.heightPx * 0.5f,
            zoomIn = zoomIn,
            durationMs = 280L
        )
        if (ok) JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
        return GestureExecutionResult(
            ok = ok,
            method = if (zoomIn) "pinch_zoom_in" else "pinch_zoom_out",
            message = if (ok) (if (zoomIn) "Zoom in kar diya." else "Zoom out kar diya.") else "Zoom failed.",
            changed = ok
        )
    }

    fun smartTypeText(newText: String, targetFieldHint: String = ""): GestureExecutionResult {
        val ok = backend.clearAndSetText(targetFieldHint, newText)
        return GestureExecutionResult(
            ok = ok,
            method = "clear_and_type",
            message = if (ok) "Likha diya." else "Input field nahi mila.",
            changed = ok
        )
    }

    suspend fun boundedScrollAndFind(
        query: String,
        direction: String = "down",
        tapOnFound: Boolean = false,
        maxScrolls: Int = 5
    ): GestureExecutionResult {
        JarvisPipelineDiagnostics.recordAndroidScrollAndFindRun()
        val limit = maxScrolls.coerceIn(1, 8)
        val endDetector = ScrollEndDetector()
        for (attempt in 0..limit) {
            val snap = backend.captureSnapshot()
            if (snap.privacyBlocked) {
                return GestureExecutionResult(false, "privacy_block", "Privacy screen pe search block hai.")
            }
            val found = snap.findByQuery(query)
            if (found != null) {
                if (tapOnFound) {
                    val tx = clampSafeX(found.centerX.toFloat(), snap.widthPx)
                    val ty = clampSafeY(found.centerY.toFloat(), snap.heightPx)
                    backend.dispatchPath(tx, ty, tx, ty, durationMs = 65L)
                    if (settleDelayMs > 0L) delay(settleDelayMs)
                }
                return GestureExecutionResult(
                    ok = true,
                    method = "scroll_and_find",
                    message = "Mil gaya: ${found.label.ifBlank { query }}.",
                    changed = tapOnFound,
                    foundElement = found
                )
            }
            if (endDetector.recordAndCheckEnd(snap.fingerprint.signatureHash)) {
                return GestureExecutionResult(
                    ok = false,
                    method = "END_OF_LIST",
                    message = "List ke end tak pahunch gaye — '$query' nahi mila."
                )
            }
            if (attempt < limit) {
                val sc = smartScroll(direction)
                if (!sc.ok) break
            }
        }
        return GestureExecutionResult(
            ok = false,
            method = "scroll_and_find",
            message = "$query screen pe nahi mila."
        )
    }

    fun performBack(): GestureExecutionResult {
        val ok = backend.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK)
        return GestureExecutionResult(ok, "global_back", if (ok) "Back kar diya." else "Back failed.", changed = ok)
    }

    fun performHome(): GestureExecutionResult {
        val ok = backend.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME)
        return GestureExecutionResult(ok, "global_home", if (ok) "Home screen." else "Home failed.", changed = ok)
    }

    /**
     * Semantic-first zero-miss tap ladder:
     * 1. If truly occluded by a visible IME window -> one-shot `GLOBAL_ACTION_BACK`, settle, re-ground!
     * 2. Prefer semantic `ACTION_CLICK` (refreshed, enabled, <=4 ancestors, giant-backdrop rejected).
     * 3. Fall back to inset-clamped `dispatchGesture` ONLY if semantic click returns false.
     * 4. Honor human touch takeover (`onCancelled`).
     */
    suspend fun smartTapElement(target: GroundedUiElement, screen: GroundedScreenSnapshot): GestureExecutionResult {
        if (screen.privacyBlocked || target.isPassword) {
            return GestureExecutionResult(false, "privacy_block", "Privacy screen pe tap block hai.")
        }
        var activeSnap = screen
        var activeTarget = target
        if (backend.isElementOccludedByVisibleIme(target, screen.heightPx)) {
            backend.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK)
            if (settleDelayMs > 0L) delay(settleDelayMs.coerceAtLeast(250L))
            activeSnap = backend.captureSnapshot()
            if (activeSnap.privacyBlocked) {
                return GestureExecutionResult(false, "privacy_block", "Privacy screen pe tap block hai.")
            }
            activeTarget = activeSnap.findByQuery(target.label) ?: return GestureExecutionResult(
                ok = false,
                method = "ime_dismissed_target_gone",
                message = "Keyboard hatane ke baad target element nahi mila."
            )
        }
        if (backend.semanticClickElement(activeTarget, activeSnap.widthPx, activeSnap.heightPx)) {
            JarvisPipelineDiagnostics.recordAndroidUniversalGesture()
            if (settleDelayMs > 0L) delay(settleDelayMs)
            return GestureExecutionResult(true, "semantic_action_click", "Tap kar diya.", changed = true, foundElement = activeTarget)
        }
        val xPct = (activeTarget.centerX.toFloat() / activeSnap.widthPx.coerceAtLeast(1)) * 100f
        val yPct = (activeTarget.centerY.toFloat() / activeSnap.heightPx.coerceAtLeast(1)) * 100f
        val res = tapNormalized(xPct, yPct)
        return if (!res.ok && backend.wasLastGestureCancelledByHuman()) {
            GestureExecutionResult(false, "HUMAN_TOUCH_PAUSED", "Aapne screen touch ki, isliye ruk gaya.")
        } else {
            res
        }
    }

    /**
     * Tier-0 / Tier-1 Direct OS Intent Accelerator (zero hardcoded packages for standard OS intents).
     * Always applies `Intent.FLAG_ACTIVITY_NEW_TASK` so non-Activity contexts never crash.
     */
    fun tryTier0DirectIntent(goal: String): GestureExecutionResult? {
        val g = goal.trim()
        val low = g.lowercase()
        val encoded: (String) -> String = { s ->
            try { URLEncoder.encode(s.trim(), "UTF-8") } catch (_: Exception) { s.trim() }
        }
        // Maps / Navigation (dynamic geo: + google.navigation: without hardcoding package first)
        val mapNavMatch = Regex("(?:navigate|route|directions?|rasta|maps?\\s+me(?:in)?)\\s+(?:to\\s+)?(.+)", RegexOption.IGNORE_CASE).find(g)
        if (mapNavMatch != null && (low.contains("map") || low.contains("navigate") || low.contains("direction") || low.contains("route") || low.contains("rasta"))) {
            val dest = mapNavMatch.groupValues[1].trim()
            val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${encoded(dest)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${encoded(dest)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (backend.launchIntent(navIntent) || backend.launchIntent(geoIntent)) {
                return GestureExecutionResult(true, "tier0_maps_nav", "Maps mein $dest ka route khol diya.", changed = true)
            }
        }
        // Dial phone number via standard ACTION_DIAL (zero hardcoded dialer package)
        val dialMatch = Regex("(?:dial|call)\\s+(\\+?[\\d\\s\\-]{7,15})", RegexOption.IGNORE_CASE).find(g)
        if (dialMatch != null) {
            val digits = dialMatch.groupValues[1].replace(Regex("[^\\d+]"), "")
            if (digits.length >= 7) {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (backend.launchIntent(dialIntent)) {
                    return GestureExecutionResult(true, "tier1_dial_intent", "Dialer mein $digits khol diya.", changed = true)
                }
            }
        }
        // Alarm / Timer via standard AlarmClock intents
        val timerMinMatch = Regex("(?:set\\s+(?:a\\s+)?timer|timer\\s+(?:set\\s+karo|lagao))\\s*(?:for\\s+|of\\s+)?(\\d+)\\s*(?:min|mins|minutes?)", RegexOption.IGNORE_CASE).find(low)
        if (timerMinMatch != null) {
            val mins = timerMinMatch.groupValues[1].toIntOrNull()
            if (mins != null && mins in 1..1440) {
                val timerIntent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_LENGTH, mins * 60)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (backend.launchIntent(timerIntent)) {
                    return GestureExecutionResult(true, "tier1_timer_intent", "$mins minute ka timer set kar diya.", changed = true)
                }
            }
        }
        val alarmMatch = Regex("(?:set\\s+(?:an?\\s+)?alarm|alarm\\s+(?:lagao|set\\s+karo))\\s*(?:for\\s+|at\\s+)?(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(low)
        if (alarmMatch != null) {
            var hour = alarmMatch.groupValues[1].toIntOrNull() ?: -1
            val minute = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            val ampm = alarmMatch.groupValues[3].lowercase()
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                val alarmIntent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                    putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (backend.launchIntent(alarmIntent)) {
                    return GestureExecutionResult(true, "tier1_alarm_intent", "Alarm set kar diya.", changed = true)
                }
            }
        }
        // Calendar event creation via standard ACTION_INSERT
        if (Regex("\\b(calendar|event|meeting\\s+add)\\b").containsMatchIn(low) &&
            Regex("\\b(add|create|schedule|lagao|banao)\\b").containsMatchIn(low)
        ) {
            val calIntent = Intent(Intent.ACTION_INSERT).apply {
                type = "vnd.android.cursor.dir/event"
                putExtra(android.provider.CalendarContract.Events.TITLE, g.take(64))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (backend.launchIntent(calIntent)) {
                return GestureExecutionResult(true, "tier1_calendar_intent", "Calendar event screen khol di.", changed = true)
            }
        }
        // SMS / Email via standard ACTION_SENDTO (zero hardcoded packages)
        val mailMatch = Regex("(?:email|mail)\\s+(?:to\\s+)?([a-z0-9._%+\\-]+@[a-z0-9.\\-]+\\.[a-z]{2,})", RegexOption.IGNORE_CASE).find(g)
        if (mailMatch != null) {
            val mailIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${mailMatch.groupValues[1]}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (backend.launchIntent(mailIntent)) {
                return GestureExecutionResult(true, "tier1_email_intent", "Email compose khol diya.", changed = true)
            }
        }
        // Media play from search via standard MediaStore intent
        val mediaMatch = Regex("(?:play\\s+music|gaana\\s+baja|play\\s+song)\\s+(.+)", RegexOption.IGNORE_CASE).find(g)
        if (mediaMatch != null) {
            val song = mediaMatch.groupValues[1].trim()
            if (song.isNotEmpty()) {
                val mediaIntent = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    putExtra(android.app.SearchManager.QUERY, song)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (backend.launchIntent(mediaIntent)) {
                    return GestureExecutionResult(true, "tier1_media_intent", "'$song' chala raha hoon.", changed = true)
                }
            }
        }
        val shopQuery = extractShoppingQuery(low)
        if (shopQuery != null) {
            val url = when {
                low.contains("flipkart") -> "https://www.flipkart.com/search?q=${encoded(shopQuery)}"
                low.contains("amazon") -> "https://www.amazon.in/s?k=${encoded(shopQuery)}"
                low.contains("meesho") -> "https://www.meesho.com/search?q=${encoded(shopQuery)}"
                low.contains("myntra") -> "https://www.myntra.com/${encoded(shopQuery)}"
                else -> return null
            }
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (backend.launchIntent(webIntent)) {
                return GestureExecutionResult(true, "tier0_shopping_intent", "$shopQuery search khol diya.", changed = true)
            }
        }
        return null
    }

    private fun extractShoppingQuery(low: String): String? {
        val m = Regex("(?:flipkart|amazon|meesho|myntra)\\s+(?:pe|par|me(?:in)?|on)?\\s*(?:search\\s+|find\\s+|dhundo\\s+)?(.+)", RegexOption.IGNORE_CASE).find(low)
        return m?.groupValues?.getOrNull(1)?.replace(Regex("\\b(?:search|karo|dikhao|open)\\b"), "")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private data class Quad(val sx: Float, val sy: Float, val ex: Float, val ey: Float)

    companion object {
        const val SAFE_X_MIN_RATIO = 0.07f
        const val SAFE_X_MAX_RATIO = 0.93f
        const val SAFE_Y_MIN_RATIO = 0.06f
        const val SAFE_Y_MAX_RATIO = 0.94f
        const val DEFAULT_SETTLE_DELAY_MS = 250L
    }
}
