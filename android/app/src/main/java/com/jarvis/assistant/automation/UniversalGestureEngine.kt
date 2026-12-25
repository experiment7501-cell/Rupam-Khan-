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
}

class RealAccessibilityGestureBackend(
    private val context: Context? = null,
    private val serviceProvider: () -> JarvisAccessibilityService? = { JarvisAccessibilityService.getInstance() }
) : GestureDispatchBackend {

    private val gestureMutex = kotlinx.coroutines.sync.Mutex()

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
        gestureMutex.lock()
        return try {
            val outcome = withTimeoutOrNull(GESTURE_CALLBACK_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val dispatched = try {
                        svc.dispatchGesture(
                            gesture,
                            object : AccessibilityService.GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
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
                    editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val clearArgs = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }
                    editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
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
                        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        editable.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }.getOrDefault(false)
                }
            }
        )
        return res.ok && res.verified
    }

    fun performImeEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val svc = serviceProvider() ?: return false
        val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val focused = findEditableNode(root, "") ?: return false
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
            val opts = DynamicDeviceDirectory.createBalSafeActivityOptions()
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

        val (sx, sy, ex, ey) = when (dir) {
            "up" -> {
                val baseStart = if (isYouTube) h * 0.46f else h * 0.28f
                val delta = (h * distanceRatio).coerceIn(h * 0.22f, h * 0.56f)
                Quad(w * 0.5f, baseStart, w * 0.5f, baseStart + delta)
            }
            "left" -> Quad(w * 0.80f, h * 0.50f, w * 0.20f, h * 0.50f)
            "right" -> Quad(w * 0.20f, h * 0.50f, w * 0.80f, h * 0.50f)
            else -> {
                // "down" => finger drags bottom -> top
                val baseStart = if (isYouTube) h * 0.84f else h * 0.74f
                val minEnd = if (isYouTube) h * 0.42f else h * 0.24f
                Quad(w * 0.5f, baseStart, w * 0.5f, maxOf(minEnd, baseStart - h * distanceRatio))
            }
        }
        val ok = backend.dispatchPath(
            clampSafeX(sx, w), clampSafeY(sy, h),
            clampSafeX(ex, w), clampSafeY(ey, h),
            durationMs = 310L
        )
        if (!ok) {
            return GestureExecutionResult(false, "gesture_scroll", "Scroll nahi ho paya.")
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
     * Tier-0 Direct Intent Accelerator for Maps navigation, Flipkart, Amazon, Meesho, Myntra.
     * Bypasses slow multi-step typing when a clean deep link intent handles the query directly.
     */
    fun tryTier0DirectIntent(goal: String): GestureExecutionResult? {
        val g = goal.trim()
        val low = g.lowercase()
        val encoded: (String) -> String = { s ->
            try { URLEncoder.encode(s.trim(), "UTF-8") } catch (_: Exception) { s.trim() }
        }
        val mapNavMatch = Regex("(?:navigate|route|directions?|rasta|maps?\\s+me(?:in)?)\\s+(?:to\\s+)?(.+)", RegexOption.IGNORE_CASE).find(g)
        if (mapNavMatch != null && (low.contains("map") || low.contains("navigate") || low.contains("direction") || low.contains("route") || low.contains("rasta"))) {
            val dest = mapNavMatch.groupValues[1].trim()
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${encoded(dest)}")).apply {
                setPackage("com.google.android.apps.maps")
            }
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${encoded(dest)}"))
            if (backend.launchIntent(intent) || backend.launchIntent(fallback)) {
                return GestureExecutionResult(true, "tier0_maps_nav", "Maps mein $dest ka route khol diya.", changed = true)
            }
        }
        val shopQuery = extractShoppingQuery(low)
        if (shopQuery != null) {
            val (pkg, url) = when {
                low.contains("flipkart") -> "com.flipkart.android" to "https://www.flipkart.com/search?q=${encoded(shopQuery)}"
                low.contains("amazon") -> "in.amazon.mShop.android.shopping" to "https://www.amazon.in/s?k=${encoded(shopQuery)}"
                low.contains("meesho") -> "com.meesho.supply" to "https://www.meesho.com/search?q=${encoded(shopQuery)}"
                low.contains("myntra") -> "com.myntra.android" to "https://www.myntra.com/${encoded(shopQuery)}"
                else -> return null
            }
            val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { setPackage(pkg) }
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (backend.launchIntent(appIntent) || backend.launchIntent(webIntent)) {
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
