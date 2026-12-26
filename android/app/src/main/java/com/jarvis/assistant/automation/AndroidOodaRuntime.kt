package com.jarvis.assistant.automation

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.Keep
import com.jarvis.assistant.handoff.MultiScriptConfirmationMatcher
import com.jarvis.assistant.handoff.UnifiedConfirmationDecision
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

@Keep
enum class ObservedWindowType {
    APPLICATION,
    INPUT_METHOD,
    SYSTEM,
    ACCESSIBILITY_OVERLAY,
    OTHER
}

@Keep
data class ScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun intersects(other: ScreenRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun contains(x: Int, y: Int): Boolean =
        x in left..right && y in top..bottom
}

@Keep
data class InsetSafeBounds(
    val screenWidth: Int,
    val screenHeight: Int,
    val leftInsetPx: Int = 0,
    val topInsetPx: Int = 0,
    val rightInsetPx: Int = 0,
    val bottomInsetPx: Int = 0,
    val imeBottomInsetPx: Int = 0,
    val systemGestureLeftPx: Int = 0,
    val systemGestureRightPx: Int = 0
) {
    val safeLeft: Float get() = maxOf(leftInsetPx, systemGestureLeftPx, (screenWidth * 0.04f).toInt()).toFloat()
    val safeRight: Float get() = (screenWidth - maxOf(rightInsetPx, systemGestureRightPx, (screenWidth * 0.04f).toInt())).toFloat().coerceAtLeast(safeLeft + 1f)
    val safeTop: Float get() = maxOf(topInsetPx, (screenHeight * 0.03f).toInt()).toFloat()
    val safeBottom: Float get() = (screenHeight - maxOf(bottomInsetPx, imeBottomInsetPx, (screenHeight * 0.04f).toInt())).toFloat().coerceAtLeast(safeTop + 1f)

    fun clampPoint(rawX: Float, rawY: Float): Pair<Float, Float> =
        rawX.coerceIn(safeLeft, safeRight) to rawY.coerceIn(safeTop, safeBottom)

    fun clampSwipeAvoidBackGesture(
        rawStartX: Float,
        rawStartY: Float,
        rawEndX: Float,
        rawEndY: Float
    ): FloatArray {
        val sx = rawStartX.coerceIn(safeLeft, safeRight)
        val sy = rawStartY.coerceIn(safeTop, safeBottom)
        val ex = rawEndX.coerceIn(safeLeft, safeRight)
        val ey = rawEndY.coerceIn(safeTop, safeBottom)
        return floatArrayOf(sx, sy, ex, ey)
    }
}

@Keep
data class ObservedNode(
    val nodeId: Int,
    val windowId: Int,
    val packageName: String,
    val className: String,
    val semanticRole: String,
    val rawText: String,
    val isShowingHintText: Boolean,
    val contentDesc: String,
    val hintText: String,
    val viewId: String,
    val bounds: ScreenRect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val enabled: Boolean,
    val focused: Boolean,
    val isPassword: Boolean,
    val isAccessibilityDataSensitive: Boolean = false,
    val imeObscured: Boolean = false,
    val parentNodeId: Int = -1,
    val supportsScrollForward: Boolean = false,
    val supportsScrollBackward: Boolean = false
) {
    /** Always computes true content text: empty when Android shows placeholder hint text! */
    val effectiveText: String
        get() = when {
            isPassword -> REDACTED_PASSWORD
            isShowingHintText -> ""
            else -> rawText
        }

    val valuePreview: String
        get() = if (isPassword) REDACTED_PASSWORD else effectiveText.take(80)

    val displayLabel: String
        get() = when {
            isPassword -> REDACTED_PASSWORD
            effectiveText.isNotBlank() -> effectiveText
            contentDesc.isNotBlank() -> contentDesc
            hintText.isNotBlank() -> hintText
            else -> ""
        }

    companion object {
        const val REDACTED_PASSWORD = "[REDACTED_PASSWORD]"
    }
}

@Keep
data class ObservedWindow(
    val windowId: Int,
    val type: ObservedWindowType,
    val packageName: String,
    val bounds: ScreenRect,
    val isActive: Boolean,
    val isFocused: Boolean,
    val isDataSensitiveStripped: Boolean = false,
    val nodes: List<ObservedNode> = emptyList()
)

@Keep
data class MultiWindowObservation(
    val windows: List<ObservedWindow>,
    val screenWidth: Int,
    val screenHeight: Int,
    val rawNodeCount: Int,
    val prunedNodeCount: Int,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val screenshotBlankOrSecure: Boolean = false,
    val isScreenInteractive: Boolean = true,
    val isDeviceLocked: Boolean = false,
    val isNetworkOffline: Boolean = false
) {
    val activeAppWindow: ObservedWindow?
        get() = windows.firstOrNull { it.type == ObservedWindowType.APPLICATION && (it.isActive || it.isFocused) }
            ?: windows.firstOrNull { it.type == ObservedWindowType.APPLICATION }

    val activePackageName: String
        get() = activeAppWindow?.packageName.orEmpty()

    /** Strictly requires a genuinely visible IME window (> max(100px, 10% screenHeight)). */
    val imeWindow: ObservedWindow?
        get() = windows.firstOrNull {
            it.type == ObservedWindowType.INPUT_METHOD &&
                AndroidOodaRuntime.isGenuineImeWindowVisible(it.bounds, screenHeight)
        }

    val imeBounds: ScreenRect?
        get() = imeWindow?.bounds

    val systemWindows: List<ObservedWindow>
        get() = windows.filter { it.type == ObservedWindowType.SYSTEM }

    val allNodes: List<ObservedNode>
        get() = windows.flatMap { it.nodes }

    fun findNodeById(nodeId: Int): ObservedNode? = allNodes.firstOrNull { it.nodeId == nodeId }

    fun computeFingerprint(): String {
        val sb = StringBuilder(256)
        sb.append(activePackageName).append('|')
        sb.append(windows.size).append('|')
        for (w in windows) {
            sb.append(w.type.name).append(':').append(w.packageName).append(';')
        }
        val nodes = allNodes
        sb.append(nodes.size).append('|')
        for (n in nodes.take(36)) {
            val stableText = AndroidOodaRuntime.stripVolatileTimestamps(n.effectiveText.take(24))
            val stableDesc = AndroidOodaRuntime.stripVolatileTimestamps(n.contentDesc.take(18))
            sb.append(n.nodeId).append(':')
                .append(n.semanticRole).append(':')
                .append(stableText).append(':')
                .append(stableDesc).append(':')
                .append(if (n.checked) 'K' else '-')
                .append(if (n.focused) 'F' else '-')
                .append(if (n.enabled) 'E' else 'D')
                .append('@').append(n.bounds.centerX / 12).append(',').append(n.bounds.centerY / 12)
                .append(';')
        }
        return AndroidOodaRuntime.sha256Hex16(sb.toString())
    }
}

@Keep
enum class SituationType {
    READY,
    DEVICE_LOCKED,
    WRONG_FOREGROUND_APP,
    SENSITIVE_OR_SECURE_SCREEN,
    SYSTEM_PERMISSION_OR_CHOOSER,
    IN_APP_POPUP_OR_AD,
    LOADING_OR_BUSY,
    NETWORK_OFFLINE
}

@Keep
data class SituationAssessment(
    val type: SituationType,
    val status: String,
    val errorCode: String,
    val expectedPackage: String = "",
    val actualPackage: String = "",
    val dismissCandidateNodeId: Int = -1,
    val dismissCandidateLabel: String = "",
    val humanGuidance: String = ""
)

@Keep
data class SafetyGateDecision(
    val allowed: Boolean,
    val status: String, // ALLOWED | NEEDS_USER_CONFIRMATION | BLOCKED
    val errorCode: String = "",
    val humanQuestion: String = ""
)

@Keep
data class VerifiedTextInputResult(
    val ok: Boolean,
    val verified: Boolean,
    val methodUsed: String, // ACTION_SET_TEXT | ACTION_PASTE_FALLBACK | BLOCKED_PASSWORD | SET_TEXT_UNVERIFIED
    val errorCode: String = "",
    val readBackText: String = "",
    val message: String = ""
)

@Keep
data class PostActionVerificationResult(
    val ok: Boolean,
    val verified: Boolean,
    val status: String, // VERIFIED_SUCCESS | FAILED
    val errorCode: String = "",
    val beforeFingerprint: String,
    val afterFingerprint: String,
    val message: String
)

/**
 * Pure-Kotlin Universal Closed-Loop Android OODA Runtime helpers (`Observe -> Orient -> Decide -> Act -> Verify -> Recover`).
 *
 * Guarantees:
 * - Zero hardcoding of apps, browsers, view IDs, or screen coordinates.
 * - Bounded zero-ANR observation (`MAX_NODES = 350`, `MAX_DEPTH = 28`, `OBS_TIMEOUT_MS = 1500ms`).
 * - `isShowingHintText` normalization so empty EditTexts showing placeholders report `effectiveText = ""`.
 * - Strict password redaction (`"[REDACTED_PASSWORD]"`).
 * - Multi-signal sensitive/secure screen fail-closed detection (`isAccessibilityDataSensitive`, blank capture, PIN/OTP/Biometric).
 * - Real-world situation classification (locked, wrong foreground app, system permission dialog, popup/ad, IME overlap, loading, offline).
 * - Rate-limited `takeScreenshot()` (`>= 1050ms` minimum interval).
 * - Duplicate mutating tool-call idempotency guard (`~4s` window).
 * - End-of-list scroll fingerprint guard (stops on 2 unchanged fingerprints).
 * - Android 15 `compileSdk=35` safe (zero `MutableList.removeFirst()`/`removeLast()`).
 */
object AndroidOodaRuntime {

    const val MAX_NODES = 350
    const val MAX_DEPTH = 28
    const val OBS_TIMEOUT_MS = 1_500L
    const val MIN_SCREENSHOT_INTERVAL_MS = 1_050L
    const val MAX_ANCESTOR_CLIMB_DEPTH = 4
    const val GIANT_BACKDROP_AREA_RATIO = 0.85f
    const val DEFAULT_DEDUP_WINDOW_MS = 4_000L
    const val END_OF_LIST_UNCHANGED_LIMIT = 2
    const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"
    private val VOLATILE_TIMESTAMP_REGEX = Regex("\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b")

    /** Filters ticking clocks / video timers (`0:01 -> 0:02`) so UI-settle & end-of-list stay stable. */
    fun stripVolatileTimestamps(text: String): String =
        VOLATILE_TIMESTAMP_REGEX.replace(text, "[T]").trim()

    /** Returns true ONLY when the IME window bounds are genuinely visible on screen. */
    fun isGenuineImeWindowVisible(bounds: ScreenRect?, screenHeight: Int): Boolean {
        if (bounds == null || bounds.width <= 0 || bounds.height <= 0) return false
        val minVisibleHeight = maxOf(100, (screenHeight.coerceAtLeast(1) * 0.10f).toInt())
        return bounds.height > minVisibleHeight
    }

    /** Rejects giant transparent/backdrop containers covering >85% of the screen area. */
    fun isGiantBackdropContainer(bounds: ScreenRect, screenWidth: Int, screenHeight: Int): Boolean {
        val totalArea = screenWidth.coerceAtLeast(1).toLong() * screenHeight.coerceAtLeast(1).toLong()
        val nodeArea = bounds.width.coerceAtLeast(0).toLong() * bounds.height.coerceAtLeast(0).toLong()
        return nodeArea > (totalArea * GIANT_BACKDROP_AREA_RATIO)
    }

    /**
     * Bounded, zero-ANR pruner for raw multi-window observations:
     * - Drops invisible/zero-area containers.
     * - Redacts password nodes to `"[REDACTED_PASSWORD]"`.
     * - Flags `imeObscured = true` ONLY when a node overlaps a genuinely visible `TYPE_INPUT_METHOD` window.
     * - Stops cleanly at `maxNodes` (default 350) so 2,000-node apps never cause ANRs.
     */
    fun pruneMultiWindow(
        windows: List<ObservedWindow>,
        screenWidth: Int,
        screenHeight: Int,
        maxNodes: Int = MAX_NODES,
        isScreenInteractive: Boolean = true,
        isDeviceLocked: Boolean = false,
        isNetworkOffline: Boolean = false,
        screenshotBlankOrSecure: Boolean = false,
        capturedAtMs: Long = System.currentTimeMillis()
    ): MultiWindowObservation {
        val imeRect = windows.firstOrNull {
            it.type == ObservedWindowType.INPUT_METHOD &&
                isGenuineImeWindowVisible(it.bounds, screenHeight)
        }?.bounds
        var rawTotal = 0
        var keptTotal = 0
        val prunedWindows = mutableListOf<ObservedWindow>()

        for (win in windows) {
            rawTotal += win.nodes.size
            val keptNodes = mutableListOf<ObservedNode>()
            for (n in win.nodes) {
                if (keptTotal >= maxNodes) break
                if (n.bounds.width <= 0 || n.bounds.height <= 0) continue
                val hasMeaning = n.effectiveText.isNotBlank() ||
                    n.contentDesc.isNotBlank() ||
                    n.hintText.isNotBlank() ||
                    n.clickable || n.editable || n.scrollable || n.checked || n.focused || n.isPassword
                if (!hasMeaning) continue

                val obscured = win.type == ObservedWindowType.APPLICATION &&
                    imeRect != null &&
                    n.bounds.intersects(imeRect)
                val safeNode = if (n.isPassword) {
                    n.copy(
                        rawText = ObservedNode.REDACTED_PASSWORD,
                        isShowingHintText = false,
                        imeObscured = obscured
                    )
                } else {
                    n.copy(imeObscured = obscured)
                }
                keptNodes.add(safeNode)
                keptTotal++
            }
            prunedWindows.add(win.copy(nodes = keptNodes))
        }

        return MultiWindowObservation(
            windows = prunedWindows,
            screenWidth = screenWidth.coerceAtLeast(1),
            screenHeight = screenHeight.coerceAtLeast(1),
            rawNodeCount = rawTotal,
            prunedNodeCount = keptTotal,
            capturedAtMs = capturedAtMs,
            screenshotBlankOrSecure = screenshotBlankOrSecure,
            isScreenInteractive = isScreenInteractive,
            isDeviceLocked = isDeviceLocked,
            isNetworkOffline = isNetworkOffline
        )
    }

    /**
     * Climbs parent pointers (bounded depth `<= 4`) to find the nearest clickable, enabled ancestor
     * while rejecting giant backdrop containers covering `>85%` of total screen area.
     */
    fun findClickableAncestor(
        node: ObservedNode,
        allNodes: List<ObservedNode>,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400
    ): ObservedNode? {
        if (node.clickable && node.enabled && !isGiantBackdropContainer(node.bounds, screenWidth, screenHeight)) {
            return node
        }
        val byId = allNodes.associateBy { it.nodeId }
        var cur: ObservedNode? = byId[node.parentNodeId]
        var depth = 0
        while (cur != null && depth < MAX_ANCESTOR_CLIMB_DEPTH) {
            if (cur.clickable && cur.enabled && !isGiantBackdropContainer(cur.bounds, screenWidth, screenHeight)) {
                return cur
            }
            cur = byId[cur.parentNodeId]
            depth++
        }
        return null
    }

    /**
     * Scores scrollable containers by visible area + intended scroll direction AND checks
     * `supportsScrollForward`/`supportsScrollBackward` action availability.
     */
    fun selectBestScrollableContainer(
        nodes: List<ObservedNode>,
        direction: String,
        requireActionSupport: Boolean = true
    ): ObservedNode? {
        val dir = direction.trim().lowercase(Locale.ROOT)
        val wantsForward = dir == "down" || dir == "right"
        val wantsHorizontal = dir == "left" || dir == "right"
        return nodes
            .filter { it.scrollable && it.enabled && it.bounds.width > 40 && it.bounds.height > 40 }
            .filter { n ->
                if (!requireActionSupport) return@filter true
                val hasAction = if (wantsForward) n.supportsScrollForward else n.supportsScrollBackward
                hasAction
            }
            .maxByOrNull { n ->
                val area = n.bounds.width.toLong() * n.bounds.height.toLong()
                val looksHorizontal = n.className.contains("HorizontalScrollView", ignoreCase = true) ||
                    n.className.contains("ViewPager", ignoreCase = true) ||
                    n.bounds.width > n.bounds.height * 2
                val orientationBonus = if (looksHorizontal == wantsHorizontal) 1_000_000L else 0L
                area + orientationBonus
            }
    }

    /** Returns true when a high-level user request needs 1 crisp clarifying question before acting. */
    fun evaluateSlotFillingRequirement(goal: String): String? {
        val g = goal.trim().lowercase(Locale.ROOT)
        val isRide = Regex("\\b(cab|ride|uber|ola|rapido|auto\\s*book|book\\s+a\\s+ride|gaadi\\s+book)\\b").containsMatchIn(g)
        val hasVehicle = Regex("\\b(bike|auto|cab|car|mini|sedan|suv|xl|premier|erickshaw|scooty)\\b").containsMatchIn(g)
        if (isRide && !hasVehicle && Regex("\\b(book|bulao|karo|order)\\b").containsMatchIn(g)) {
            return "Bike, Auto ya Cab — kaunsa book karna hai?"
        }
        val isSendMsg = Regex("\\b(send\\s+(?:a\\s+)?message|message\\s+bhej|msg\\s+kar)\\b").containsMatchIn(g)
        val hasBody = g.contains(":") || Regex("\\b(bol\\s+do|likho|saying|ki)\\b").containsMatchIn(g)
        if (isSendMsg && !hasBody) {
            return "Message mein kya likhna hai?"
        }
        return null
    }

    /** Builds a voice-first pre-commit confirmation prompt reading actual on-screen option + fare/recipient. */
    fun buildPreCommitVoiceConfirmation(
        actionLabel: String,
        screenElements: List<GroundedUiElement>
    ): String {
        val texts = screenElements
            .filter { !it.isPassword && it.label.isNotBlank() }
            .map { it.label.replace('\n', ' ').trim() }
        val fareMatch = texts.firstNotNullOfOrNull { t ->
            Regex("(?:₹|rs\\.?|inr)\\s*\\d[\\d,]*(?:\\.\\d{1,2})?", RegexOption.IGNORE_CASE).find(t)?.value
        }
        val recipientMatch = texts.firstOrNull { t ->
            Regex("\\b(to|recipient|for)\\s+[:\\-]?\\s*[A-Za-z]", RegexOption.IGNORE_CASE).containsMatchIn(t)
        }?.take(36)
        val detailParts = buildList {
            if (actionLabel.isNotBlank()) add(actionLabel.take(36))
            if (!fareMatch.isNullOrBlank()) add("Fare: $fareMatch")
            if (!recipientMatch.isNullOrBlank()) add(recipientMatch)
        }
        val summary = if (detailParts.isNotEmpty()) detailParts.joinToString(", ") else "ye action"
        return "Confirm kar dijiye: '$summary'. Haan kar doon ya ruko?"
    }

    /** Detects unexpected off-task redirects (e.g. ad opening Play Store / unrelated app). */
    fun detectOffTaskDrift(expectedPackage: String, actualPackage: String): Boolean {
        val exp = expectedPackage.trim()
        val act = actualPackage.trim()
        if (exp.isEmpty() || act.isEmpty()) return false
        return !exp.equals(act, ignoreCase = true)
    }

    /**
     * Dynamic real-world situation classifier executed before EVERY agent step.
     */
    fun orientSituation(
        obs: MultiWindowObservation,
        expectedPackage: String = ""
    ): SituationAssessment {
        // 1. Locked / screen off (fail-closed immediately)
        if (!obs.isScreenInteractive || obs.isDeviceLocked) {
            return SituationAssessment(
                type = SituationType.DEVICE_LOCKED,
                status = "PAUSED_DEVICE_LOCKED",
                errorCode = "DEVICE_LOCKED_OR_SCREEN_OFF",
                expectedPackage = expectedPackage,
                actualPackage = obs.activePackageName,
                humanGuidance = "Sir, abhi phone lock hai. Unlock kar dijiye toh main aage kar doon."
            )
        }

        // 2. Multi-signal sensitive / secure screen (NO fake window.isSecure!)
        val activeApp = obs.activeAppWindow
        val allNodes = obs.allNodes
        val hasDataSensitive = activeApp?.isDataSensitiveStripped == true ||
            allNodes.any { it.isAccessibilityDataSensitive }
        val hasSensitiveSignal = hasDataSensitive ||
            obs.screenshotBlankOrSecure ||
            allNodes.any { it.isPassword } ||
            allNodes.any { n ->
                SENSITIVE_SCREEN_REGEX.containsMatchIn("${n.effectiveText} ${n.contentDesc} ${n.hintText}")
            } ||
            obs.systemWindows.any { w ->
                BIOMETRIC_PROMPT_REGEX.containsMatchIn(w.packageName) ||
                    w.nodes.any { BIOMETRIC_PROMPT_REGEX.containsMatchIn("${it.effectiveText} ${it.contentDesc}") }
            }
        if (hasSensitiveSignal) {
            return SituationAssessment(
                type = SituationType.SENSITIVE_OR_SECURE_SCREEN,
                status = "NEEDS_USER_ACTION",
                errorCode = "SENSITIVE_OR_SECURE_SCREEN",
                expectedPackage = expectedPackage,
                actualPackage = obs.activePackageName,
                humanGuidance = "Ye suraksha wali screen hai (PIN, password ya OTP). Aap khud enter kar dijiye, uske baad main madad karunga."
            )
        }

        // 3. System permission dialog / chooser (pause for 1-line confirmation; NEVER blind-grant!)
        val permSysWindow = obs.systemWindows.firstOrNull { w ->
            w.nodes.any { PERMISSION_DIALOG_REGEX.containsMatchIn("${it.effectiveText} ${it.contentDesc}") } ||
                w.packageName.contains("permission", ignoreCase = true) ||
                w.packageName.contains("packageinstaller", ignoreCase = true)
        }
        if (permSysWindow != null) {
            return SituationAssessment(
                type = SituationType.SYSTEM_PERMISSION_OR_CHOOSER,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "SYSTEM_PERMISSION_DIALOG",
                expectedPackage = expectedPackage,
                actualPackage = permSysWindow.packageName,
                humanGuidance = "Screen par ek system permission dialog aaya hai. Kya main allow karoon ya mana karoon?"
            )
        }

        // 4. Strict Dynamic Foreground App-Lock (ZERO cross-app hallucination!)
        val cleanExpected = expectedPackage.trim()
        if (cleanExpected.isNotEmpty() &&
            obs.activePackageName.isNotEmpty() &&
            !obs.activePackageName.equals(cleanExpected, ignoreCase = true)
        ) {
            return SituationAssessment(
                type = SituationType.WRONG_FOREGROUND_APP,
                status = "FAILED",
                errorCode = "WRONG_FOREGROUND_APP",
                expectedPackage = cleanExpected,
                actualPackage = obs.activePackageName,
                humanGuidance = "Abhi sahi app saamne nahi hai — main pehle sahi app kholne ki koshish karta hoon."
            )
        }

        // 5. Offline network check
        if (obs.isNetworkOffline) {
            return SituationAssessment(
                type = SituationType.NETWORK_OFFLINE,
                status = "FAILED",
                errorCode = "NETWORK_OFFLINE",
                expectedPackage = cleanExpected,
                actualPackage = obs.activePackageName,
                humanGuidance = "Abhi internet band lag raha hai. Net ya Wi-Fi chalu kar lijiye."
            )
        }

        // 6. Unexpected in-app blocking popup / promotional ad / cookie banner / update prompt
        val popupNodes = activeApp?.nodes.orEmpty()
        val combinedText = popupNodes.take(20).joinToString(" ") { "${it.effectiveText} ${it.contentDesc}" }
        val isPopupContext = POPUP_CONTEXT_REGEX.containsMatchIn(combinedText)
        if (isPopupContext) {
            val dismissBtn = popupNodes.firstOrNull { n ->
                n.clickable && n.enabled && !n.isPassword &&
                    DISMISS_BUTTON_REGEX.matches(n.displayLabel.trim()) &&
                    !DANGEROUS_ACTION_REGEX.containsMatchIn(n.displayLabel)
            }
            if (dismissBtn != null) {
                return SituationAssessment(
                    type = SituationType.IN_APP_POPUP_OR_AD,
                    status = "POPUP_DETECTED",
                    errorCode = "IN_APP_POPUP_OR_AD",
                    expectedPackage = cleanExpected,
                    actualPackage = obs.activePackageName,
                    dismissCandidateNodeId = dismissBtn.nodeId,
                    dismissCandidateLabel = dismissBtn.displayLabel,
                    humanGuidance = "Screen par ek popup/ad aaya hai — '${dismissBtn.displayLabel}' se hata raha hoon."
                )
            }
        }

        // 7. Loading / busy transitional screen
        val hasSpinnerOnly = activeApp != null &&
            activeApp.nodes.any { it.className.contains("ProgressBar", ignoreCase = true) } &&
            activeApp.nodes.count { it.clickable && it.enabled } <= 1
        if (hasSpinnerOnly) {
            return SituationAssessment(
                type = SituationType.LOADING_OR_BUSY,
                status = "LOADING",
                errorCode = "LOADING_OR_BUSY",
                expectedPackage = cleanExpected,
                actualPackage = obs.activePackageName,
                humanGuidance = "Screen load ho rahi hai, ek second rukiye."
            )
        }

        return SituationAssessment(
            type = SituationType.READY,
            status = "READY",
            errorCode = "",
            expectedPackage = cleanExpected,
            actualPackage = obs.activePackageName
        )
    }

    /**
     * Centralized safety & disambiguation gate across ANY app:
     * pauses cleanly (`NEEDS_USER_CONFIRMATION`) before irreversible or ambiguous actions.
     */
    fun evaluateSafetyGate(
        actionLabel: String,
        targetContext: String = "",
        isSystemPermissionAllow: Boolean = false,
        ambiguousCandidateCount: Int = 0
    ): SafetyGateDecision {
        if (ambiguousCandidateCount >= 2) {
            return SafetyGateDecision(
                allowed = false,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "AMBIGUOUS_TARGET",
                humanQuestion = "Yahan $ambiguousCandidateCount options mile hain. Kaunsa choose karoon?"
            )
        }
        val combined = "$actionLabel $targetContext".trim()
        if (isSystemPermissionAllow || PERMISSION_ALLOW_REGEX.containsMatchIn(actionLabel)) {
            return SafetyGateDecision(
                allowed = false,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "SYSTEM_PERMISSION_CONFIRM",
                humanQuestion = "Kya main '$actionLabel' permission allow karoon?"
            )
        }
        if (PAYMENT_REGEX.containsMatchIn(combined)) {
            return SafetyGateDecision(
                allowed = false,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "FINANCIAL_ACTION_CONFIRM",
                humanQuestion = "Ye payment ya order se juda action hai ('$actionLabel'). Kya main aage badhoon?"
            )
        }
        if (DELETE_OR_DESTRUCTIVE_REGEX.containsMatchIn(combined)) {
            return SafetyGateDecision(
                allowed = false,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "DESTRUCTIVE_ACTION_CONFIRM",
                humanQuestion = "Ye permanently delete ya reset kar sakta hai ('$actionLabel'). Pakka kar doon?"
            )
        }
        if (EXTERNAL_SEND_REGEX.containsMatchIn(combined)) {
            return SafetyGateDecision(
                allowed = false,
                status = "NEEDS_USER_CONFIRMATION",
                errorCode = "EXTERNAL_SEND_CONFIRM",
                humanQuestion = "Kya main ye message ya post bhej doon ('$actionLabel')?"
            )
        }
        return SafetyGateDecision(allowed = true, status = "ALLOWED")
    }

    /**
     * Checks multilingual confirmation respecting Law 6: negation ALWAYS overrides confirmation.
     */
    fun classifyVoiceApprovalNegationWins(utterance: String): UnifiedConfirmationDecision =
        MultiScriptConfirmationMatcher.classify(utterance)

    /**
     * Verifies atomic text input using `isShowingHintText`-aware read-back verification,
     * falling back strictly once to sensitive-flagged `ACTION_PASTE` ONLY for non-sensitive text.
     */
    fun performVerifiedTextInput(
        expectedText: String,
        isSensitiveOrPassword: Boolean,
        attemptSetText: (String) -> Boolean,
        readBackEffectiveText: () -> String,
        attemptSensitiveClipboardPaste: (String) -> Boolean
    ): VerifiedTextInputResult {
        if (isSensitiveOrPassword) {
            return VerifiedTextInputResult(
                ok = false,
                verified = false,
                methodUsed = "BLOCKED_PASSWORD",
                errorCode = "PASSWORD_FIELD_BLOCKED",
                message = "Password ya PIN field mein auto-type suraksha ke liye band hai."
            )
        }
        val setOk = attemptSetText(expectedText)
        val afterSet = readBackEffectiveText()
        if (setOk && textMatchesInput(expectedText, afterSet)) {
            return VerifiedTextInputResult(
                ok = true,
                verified = true,
                methodUsed = "ACTION_SET_TEXT",
                readBackText = afterSet,
                message = "Text verified."
            )
        }
        // Last-resort safe clipboard paste fallback (NEVER used for passwords/PINs/OTPs)
        val pasted = attemptSensitiveClipboardPaste(expectedText)
        val afterPaste = readBackEffectiveText()
        return if (pasted && textMatchesInput(expectedText, afterPaste)) {
            VerifiedTextInputResult(
                ok = true,
                verified = true,
                methodUsed = "ACTION_PASTE_FALLBACK",
                readBackText = afterPaste,
                message = "Text verified via paste fallback."
            )
        } else {
            VerifiedTextInputResult(
                ok = false,
                verified = false,
                methodUsed = "SET_TEXT_UNVERIFIED",
                errorCode = "TEXT_INPUT_NOT_VERIFIED",
                readBackText = afterPaste,
                message = "Text likhne ke baad confirm nahi ho paya."
            )
        }
    }

    /**
     * Writes sensitive-flagged clip, executes [performPaste], and IMMEDIATELY clears clipboard (API 28+).
     */
    fun pasteSensitiveClipAndClear(
        context: Context,
        text: String,
        performPaste: () -> Boolean
    ): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val previousClip = runCatching {
            if (cm.hasPrimaryClip()) cm.primaryClip else null
        }.getOrNull()
        val clip = ClipData.newPlainText("jovin_temp", text).apply {
            description.extras = PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
                }
            }
        }
        return try {
            cm.setPrimaryClip(clip)
            performPaste()
        } catch (_: Exception) {
            false
        } finally {
            runCatching {
                if (previousClip != null) {
                    cm.setPrimaryClip(previousClip)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }

    /**
     * Truthful post-action verification: NEVER emits `ok = true, verified = true` unless
     * actual UI state delta or expected cleared-after-send condition is verified.
     */
    fun verifyPostActionDelta(
        actionLabel: String,
        dispatchedOk: Boolean,
        before: MultiWindowObservation,
        after: MultiWindowObservation,
        expectClearedNodeId: Int = -1
    ): PostActionVerificationResult {
        val beforeFp = before.computeFingerprint()
        val afterFp = after.computeFingerprint()
        if (!dispatchedOk) {
            return PostActionVerificationResult(
                ok = false,
                verified = false,
                status = "FAILED",
                errorCode = "ACTION_DISPATCH_FAILED",
                beforeFingerprint = beforeFp,
                afterFingerprint = afterFp,
                message = "Action '$actionLabel' execute nahi ho paya."
            )
        }
        if (expectClearedNodeId > 0) {
            val postNode = after.findNodeById(expectClearedNodeId)
            val cleared = postNode == null || postNode.effectiveText.isBlank()
            return if (cleared) {
                PostActionVerificationResult(
                    ok = true,
                    verified = true,
                    status = "VERIFIED_SUCCESS",
                    beforeFingerprint = beforeFp,
                    afterFingerprint = afterFp,
                    message = "Message sent verified (input cleared)."
                )
            } else {
                PostActionVerificationResult(
                    ok = false,
                    verified = false,
                    status = "FAILED",
                    errorCode = "INPUT_NOT_CLEARED_AFTER_SEND",
                    beforeFingerprint = beforeFp,
                    afterFingerprint = afterFp,
                    message = "Send press kiya, lekin message box abhi khaali nahi hua."
                )
            }
        }
        val changed = beforeFp != afterFp || before.activePackageName != after.activePackageName
        return if (changed) {
            PostActionVerificationResult(
                ok = true,
                verified = true,
                status = "VERIFIED_SUCCESS",
                beforeFingerprint = beforeFp,
                afterFingerprint = afterFp,
                message = "Action '$actionLabel' verified."
            )
        } else {
            PostActionVerificationResult(
                ok = false,
                verified = false,
                status = "FAILED",
                errorCode = "NO_UI_STATE_CHANGE",
                beforeFingerprint = beforeFp,
                afterFingerprint = afterFp,
                message = "Screen par koi badlav confirm nahi hua."
            )
        }
    }

    /**
     * Generates a calm, plain-language screen description for elderly / visually impaired users.
     */
    fun describeScreenForHuman(obs: MultiWindowObservation, maxItems: Int = 5): String {
        val assessment = orientSituation(obs)
        if (assessment.type != SituationType.READY && assessment.humanGuidance.isNotBlank()) {
            return assessment.humanGuidance
        }
        val visibleLabels = obs.activeAppWindow?.nodes.orEmpty()
            .filter { !it.isPassword && it.displayLabel.isNotBlank() }
            .map { it.displayLabel.replace('\n', ' ').trim().take(40) }
            .distinct()
            .take(maxItems.coerceIn(1, 8))
        return if (visibleLabels.isEmpty()) {
            "Abhi screen khaali ya load ho rahi hai."
        } else {
            "Screen par ye dikh raha hai: ${visibleLabels.joinToString(", ")}."
        }
    }

    private fun textMatchesInput(expected: String, actualEffective: String): Boolean {
        val e = expected.trim()
        val a = actualEffective.trim()
        if (e.isEmpty()) return a.isEmpty()
        return a.equals(e, ignoreCase = false) || a.contains(e, ignoreCase = true)
    }

    fun sha256Hex16(raw: String): String = try {
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
    } catch (_: Exception) {
        abs(raw.hashCode()).toString(16)
    }

    private val SENSITIVE_SCREEN_REGEX = Regex(
        "\\b(?:enter\\s+pin|enter\\s+mpin|upi\\s+pin|enter\\s+otp|one[-\\s]?time\\s+password|cvv|card\\s+pin|atm\\s+pin|biometric|verify\\s+it'?s\\s+you|passcode)\\b",
        RegexOption.IGNORE_CASE
    )
    private val BIOMETRIC_PROMPT_REGEX = Regex(
        "biometric|fingerprint|face\\s*unlock|systemui\\.biometric",
        RegexOption.IGNORE_CASE
    )
    private val PERMISSION_DIALOG_REGEX = Regex(
        "\\b(?:while\\s+using\\s+the\\s+app|only\\s+this\\s+time|allow\\s+.+\\s+to\\s+access|don'?t\\s+allow)\\b",
        RegexOption.IGNORE_CASE
    )
    private val PERMISSION_ALLOW_REGEX = Regex(
        "^\\s*(?:allow|while\\s+using\\s+the\\s+app|only\\s+this\\s+time|grant\\s+permission)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val POPUP_CONTEXT_REGEX = Regex(
        "\\b(?:cookie|cookies|consent|rate\\s+us|enjoying\\s+the\\s+app|update\\s+available|update\\s+later|special\\s+offer|offer|sponsored|advertisement|subscribe\\s+now|turn\\s+on\\s+notifications|later|not\\s+now|skip\\s+ad|promo|discount)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DISMISS_BUTTON_REGEX = Regex(
        "^\\s*(?:close|dismiss|skip|skip\\s+ad|not\\s+now|no\\s+thanks|later|update\\s+later|maybe\\s+later|reject\\s+all|decline|accept\\s+cookies|got\\s+it|x|×)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val DANGEROUS_ACTION_REGEX = Regex(
        "\\b(?:pay|buy|order|delete|uninstall|reset|logout|allow|grant|transfer|confirm|send)\\b",
        RegexOption.IGNORE_CASE
    )
    private val PAYMENT_REGEX = Regex(
        "\\b(?:pay\\s+now|pay\\s+₹|pay\\s+rs|proceed\\s+to\\s+pay|place\\s+order|buy\\s+now|checkout|transfer\\s+money|send\\s+money|subscribe|start\\s+trial|confirm\\s+order)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DELETE_OR_DESTRUCTIVE_REGEX = Regex(
        "\\b(?:delete\\s+forever|permanently\\s+delete|delete\\s+account|uninstall|factory\\s+reset|reset\\s+network|log\\s*out|sign\\s*out|erase\\s+all)\\b",
        RegexOption.IGNORE_CASE
    )
    private val EXTERNAL_SEND_REGEX = Regex(
        "\\b(?:send\\s+message|send\\s+email|send\\s+mail|publish|post\\s+comment|post\\s+now|send\\s+now|reply\\s+all)\\b",
        RegexOption.IGNORE_CASE
    )
}

/**
 * Rate-limiter enforcing Android's `takeScreenshot()` minimum interval (`>= 1050ms`)
 * so rapid retries never hit `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT`.
 */
class ScreenshotRateLimiter(
    private val minIntervalMs: Long = AndroidOodaRuntime.MIN_SCREENSHOT_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var lastShotAtMs: Long = 0L

    fun remainingWaitMs(): Long = synchronized(lock) {
        if (lastShotAtMs <= 0L) return 0L
        val elapsed = (clockMs() - lastShotAtMs).coerceAtLeast(0L)
        return (minIntervalMs - elapsed).coerceAtLeast(0L)
    }

    fun tryAcquire(): Boolean = synchronized(lock) {
        val now = clockMs()
        if (lastShotAtMs > 0L && (now - lastShotAtMs) < minIntervalMs) {
            return false
        }
        lastShotAtMs = now
        return true
    }

    fun markCompleted() = synchronized(lock) {
        lastShotAtMs = clockMs()
    }
}

/**
 * Short-window idempotency guard preventing duplicate Live API mutating tool calls
 * from double-sending messages or double-clicking buttons.
 */
class MutatingToolDedupGuard(
    private val windowMs: Long = AndroidOodaRuntime.DEFAULT_DEDUP_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val recentCalls = ConcurrentHashMap<String, Long>()

    fun isMutatingTool(toolName: String): Boolean {
        val low = toolName.trim().lowercase(Locale.ROOT)
        return low in MUTATING_TOOLS
    }

    fun shouldAllow(toolName: String, normalizedArgsJson: String): Boolean {
        if (!isMutatingTool(toolName)) return true
        val now = clockMs()
        pruneExpired(now)
        val key = "${toolName.trim().lowercase(Locale.ROOT)}:${AndroidOodaRuntime.sha256Hex16(normalizedArgsJson)}"
        val prev = recentCalls.putIfAbsent(key, now)
        if (prev == null) return true
        if ((now - prev) >= windowMs) {
            recentCalls[key] = now
            return true
        }
        return false
    }

    fun reset() {
        recentCalls.clear()
    }

    private fun pruneExpired(now: Long) {
        val it = recentCalls.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if ((now - e.value) >= windowMs) it.remove()
        }
    }

    companion object {
        private val MUTATING_TOOLS = setOf(
            "send_message", "reply_notification", "make_phone_call", "whatsapp_video_call",
            "screen_action", "android_ui_act", "open_app", "open_android_app",
            "close_android_app", "clear_recent_apps", "delete_memory", "save_note",
            "set_volume", "set_brightness", "set_dnd", "toggle_flashlight",
            "job_approve", "pc_job_approve", "job_cancel", "pc_job_cancel",
            "control_youtube", "control_story_status", "pc_confirm_tier_b"
        )
    }
}

/**
 * Tracks repeated unchanged screen fingerprints during scroll loops to emit `END_OF_LIST` cleanly.
 */
class ScrollEndDetector(
    private val unchangedLimit: Int = AndroidOodaRuntime.END_OF_LIST_UNCHANGED_LIMIT
) {
    private var lastFingerprint: String = ""
    private var unchangedCount: Int = 0

    fun recordAndCheckEnd(currentFingerprint: String): Boolean {
        if (lastFingerprint.isNotEmpty() && currentFingerprint == lastFingerprint) {
            unchangedCount++
            if (unchangedCount >= unchangedLimit) return true
        } else {
            lastFingerprint = currentFingerprint
            unchangedCount = 0
        }
        return false
    }

    fun reset() {
        lastFingerprint = ""
        unchangedCount = 0
    }
}

/** Live mid-task steering directives injected from voice barge-in / user utterance / cancellation. */
sealed interface SteeringDirective {
    data class CourseCorrect(val newInstruction: String) : SteeringDirective
    data class SwitchGoal(val newGoal: String) : SteeringDirective
    data class HardStop(val reason: String = "user_stop") : SteeringDirective
}

/** Outcome of resolving a live voice utterance when a confirmation gate may be active. */
sealed interface SteeringUtteranceResult {
    data object ApprovePending : SteeringUtteranceResult
    data class DenyAndCourseCorrect(val correction: String) : SteeringUtteranceResult
    data object DenyOnly : SteeringUtteranceResult
    data class Enqueued(val directive: SteeringDirective) : SteeringUtteranceResult
    data object Ignored : SteeringUtteranceResult
}

/**
 * Thread-safe mailbox enabling smooth mid-task steering ("tokne se raasta khud badal le")
 * with strict Pending Confirmation precedence.
 */
object AgentSteeringMailbox {
    private val queue = java.util.concurrent.ConcurrentLinkedQueue<SteeringDirective>()

    fun post(directive: SteeringDirective) {
        queue.offer(directive)
    }

    fun poll(): SteeringDirective? = queue.poll()

    fun clear() {
        queue.clear()
    }

    fun hasPending(): Boolean = queue.isNotEmpty()

    /**
     * Strict confirmation precedence:
     * - While confirmation is pending:
     *   - `"haan kar do"` / `"yes"` -> [SteeringUtteranceResult.ApprovePending]
     *   - `"nahi, bike karo"` -> [SteeringUtteranceResult.DenyAndCourseCorrect]
     *   - `"nahi"` / `"cancel"` -> [SteeringUtteranceResult.DenyOnly]
     * - Otherwise routes `"stop/ruko"` -> `HardStop`, `"switch/instead..."` -> `CourseCorrect`/`SwitchGoal`.
     */
    fun classifyAndRoute(
        utterance: String,
        confirmationPending: Boolean,
        enqueueIfSteering: Boolean = true
    ): SteeringUtteranceResult {
        val clean = utterance.trim()
        if (clean.isEmpty()) return SteeringUtteranceResult.Ignored
        val decision = MultiScriptConfirmationMatcher.classify(clean)
        if (confirmationPending) {
            return when (decision) {
                UnifiedConfirmationDecision.APPROVE -> SteeringUtteranceResult.ApprovePending
                UnifiedConfirmationDecision.DENY -> {
                    val correction = extractCorrectionAfterNegation(clean)
                    if (correction != null) {
                        if (enqueueIfSteering) post(SteeringDirective.CourseCorrect(correction))
                        SteeringUtteranceResult.DenyAndCourseCorrect(correction)
                    } else {
                        SteeringUtteranceResult.DenyOnly
                    }
                }
                UnifiedConfirmationDecision.NONE -> {
                    val correction = extractCourseCorrection(clean)
                    if (correction != null) {
                        if (enqueueIfSteering) post(SteeringDirective.CourseCorrect(correction))
                        SteeringUtteranceResult.DenyAndCourseCorrect(correction)
                    } else {
                        SteeringUtteranceResult.Ignored
                    }
                }
            }
        }

        if (SpokenTurnArbitrator.isUnambiguousEmergencyStop(clean)) {
            val d = SteeringDirective.HardStop("voice_stop")
            if (enqueueIfSteering) post(d)
            return SteeringUtteranceResult.Enqueued(d)
        }
        if (SpokenTurnArbitrator.classifySteerIntent(clean) == SteerIntent.AMBIENT_FILLER) {
            return SteeringUtteranceResult.Ignored
        }
        val switchMatch = SWITCH_GOAL_REGEX.find(clean)
        if (switchMatch != null) {
            val nextGoal = switchMatch.groupValues[1].trim()
            if (nextGoal.isNotEmpty()) {
                val d = SteeringDirective.SwitchGoal(nextGoal)
                if (enqueueIfSteering) {
                    post(d)
                    com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                        domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                        severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                        event = "STEER_APPLIED",
                        message = "SwitchGoal directive enqueued (${nextGoal.take(40)})"
                    )
                }
                return SteeringUtteranceResult.Enqueued(d)
            }
        }
        val course = extractCourseCorrection(clean)
        if (course != null) {
            val d = SteeringDirective.CourseCorrect(course)
            if (enqueueIfSteering) {
                post(d)
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                    event = "STEER_APPLIED",
                    message = "CourseCorrect directive enqueued (${course.take(40)})"
                )
            }
            return SteeringUtteranceResult.Enqueued(d)
        }
        if (SpokenTurnArbitrator.classifySteerIntent(clean) == SteerIntent.EXPLICIT_STEER) {
            val d = SteeringDirective.CourseCorrect(clean)
            if (enqueueIfSteering) {
                post(d)
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                    event = "STEER_APPLIED",
                    message = "Explicit steer directive enqueued (${clean.take(40)})"
                )
            }
            return SteeringUtteranceResult.Enqueued(d)
        }
        return SteeringUtteranceResult.Ignored
    }

    private fun extractCorrectionAfterNegation(raw: String): String? {
        val cleaned = raw.replace(
            Regex("^\\s*(?:nahi|nahin|no|nope|na|mat|ruko|stop|cancel|naa)\\s*[,:-]?\\s*", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val genericOnly = setOf("karo", "do", "mat", "rehne", "chhodo", "band", "cancel", "stop", "please", "bhai", "sir")
        return cleaned.takeIf { words.size >= 2 || (words.size == 1 && words[0].lowercase(Locale.ROOT) !in genericOnly) }
    }

    private fun extractCourseCorrection(raw: String): String? {
        val m = Regex("(?:instead|uski\\s+jagah|pehle|nahi\\s*,?\\s*|change\\s+to)\\s+(.+)", RegexOption.IGNORE_CASE).find(raw)
        return m?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length >= 3 }
    }

    private val HARD_STOP_REGEX = Regex(
        "\\b(?:stop\\s+now|ruko|ruk\\s+jao|band\\s+karo|cancel\\s+task|chhod\\s+do|bas\\s+karo|tham\\s+jao|stop)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SWITCH_GOAL_REGEX = Regex(
        "(?:switch\\s+to|leave\\s+that\\s+and|isko\\s+chhodo\\s+(?:aur\\s+)?)(.+)",
        RegexOption.IGNORE_CASE
    )
}

