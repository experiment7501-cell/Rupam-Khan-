package com.jarvis.assistant.automation

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.Keep
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.context.ContextPrivacyFilter
import java.security.MessageDigest

@Keep
data class GroundedUiElement(
    val id: Int,
    val text: String,
    val contentDescription: String,
    val className: String,
    val viewId: String,
    val centerX: Int,
    val centerY: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isHorizontalScrollContainer: Boolean = false,
    val isPassword: Boolean = false,
    val supportsScrollForward: Boolean = false,
    val supportsScrollBackward: Boolean = false,
    val imeObscured: Boolean = false,
    val parentNodeId: Int = -1
) {
    val label: String
        get() = text.ifBlank { contentDescription }.trim()

    fun toCompactPromptLine(): String {
        val flags = buildString {
            if (isClickable) append('C')
            if (isEditable) append('E')
            if (isScrollable) append(if (isHorizontalScrollContainer) "SH" else "SV")
        }
        val safeLabel = label.replace("\n", " ").take(48)
        return "#$id [$flags] \"$safeLabel\" @($centerX,$centerY)"
    }
}

@Keep
data class ScreenFingerprint(
    val packageName: String,
    val activityHint: String,
    val elementCount: Int,
    val signatureHash: String,
    val capturedAtMs: Long
)

@Keep
data class GroundedScreenSnapshot(
    val packageName: String,
    val widthPx: Int,
    val heightPx: Int,
    val elements: List<GroundedUiElement>,
    val fingerprint: ScreenFingerprint,
    val privacyBlocked: Boolean = false,
    val blockReason: String = ""
) {
    fun toPromptTree(): String {
        if (privacyBlocked) return "[PRIVACY_FIREWALL_BLOCKED: $blockReason]"
        val sb = StringBuilder()
        sb.append("App=").append(packageName)
            .append(" Size=").append(widthPx).append('x').append(heightPx)
            .append(" Elements=").append(elements.size)
        for (el in elements) {
            sb.append('\n').append(el.toCompactPromptLine())
        }
        return sb.toString()
    }

    fun findById(id: Int): GroundedUiElement? = elements.firstOrNull { it.id == id }

    fun findByQuery(query: String): GroundedUiElement? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return elements.firstOrNull { it.label.lowercase() == q }
            ?: elements.firstOrNull { it.label.lowercase().contains(q) }
            ?: elements.firstOrNull { it.viewId.lowercase().contains(q) }
    }

    /**
     * Generic Row-Level Grounding (zero app/person hardcoding):
     * Pairs a user-mentioned target entity with an action button inside the SAME
     * list-item container/row (shared parent chain OR tight vertical band overlap),
     * rejecting unrelated top tabs/headers.
     */
    fun findActionButtonInSameRow(
        entityQuery: String,
        actionKeywords: List<String>
    ): GroundedUiElement? {
        val entityLow = entityQuery.trim().lowercase()
        val keywords = actionKeywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (entityLow.isEmpty() || keywords.isEmpty()) return null

        val entityNode = elements.firstOrNull { el ->
            !el.isPassword && el.label.lowercase().contains(entityLow)
        } ?: return null

        val byId = elements.associateBy { it.id }
        val entityAncestors = mutableSetOf<Int>()
        var cur: Int = entityNode.parentNodeId
        var depth = 0
        while (cur > 0 && depth < 3) {
            entityAncestors.add(cur)
            cur = byId[cur]?.parentNodeId ?: -1
            depth++
        }

        val rowTolerancePx = maxOf(entityNode.bottom - entityNode.top, (heightPx * 0.04f).toInt()).coerceAtLeast(36)
        val candidates = elements.filter { el ->
            if (!el.isClickable || el.isPassword || el.id == entityNode.id) return@filter false
            val lbl = el.label.lowercase()
            if (lbl.isEmpty()) return@filter false
            val matchesAction = keywords.any { kw -> lbl == kw || Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lbl) }
            if (!matchesAction) return@filter false

            // Reject giant screen containers or top header tabs well above the entity row
            val area = (el.right - el.left).coerceAtLeast(0).toLong() * (el.bottom - el.top).coerceAtLeast(0).toLong()
            val screenArea = widthPx.coerceAtLeast(1).toLong() * heightPx.coerceAtLeast(1).toLong()
            if (area > screenArea * 0.40) return@filter false

            val sharesContainer = if (entityAncestors.isNotEmpty() && el.parentNodeId > 0) {
                var p = el.parentNodeId
                var d = 0
                var shared = false
                while (p > 0 && d < 3) {
                    if (p in entityAncestors) {
                        shared = true
                        break
                    }
                    p = byId[p]?.parentNodeId ?: -1
                    d++
                }
                shared
            } else {
                false
            }
            val sameVerticalBand = kotlin.math.abs(el.centerY - entityNode.centerY) <= rowTolerancePx
            sharesContainer || sameVerticalBand
        }

        return candidates.minByOrNull { kotlin.math.abs(it.centerY - entityNode.centerY) }
    }
}

/**
 * Wave 4.5 Universal Android Screen Grounder.
 * Captures up to 45 visible, privacy-filtered interactive UI elements (`#1..#45`) across
 * active Accessibility windows, computes a stable [ScreenFingerprint] for zero-lie
 * post-action verification, and detects horizontal vs vertical scroll containers.
 */
object UniversalScreenGrounder {

    const val MAX_ELEMENTS = 120

    private val SENSITIVE_PACKAGES = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "com.sbi.lotusintouch",
        "com.icicibank.mobile",
        "com.hdfcbank.payzapp",
        "com.axis.mobile",
        "com.bitwarden.mobile",
        "keepass2android.keepass2android",
        "com.onepassword.android"
    )

    fun isPrivacyBlockedPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        if (pkg in SENSITIVE_PACKAGES) return true
        return ContextPrivacyFilter.isSensitivePackageOrApp(pkg, "")
    }

    fun computeFingerprint(
        packageName: String,
        elements: List<GroundedUiElement>,
        activityHint: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): ScreenFingerprint {
        val raw = buildString {
            append(packageName.trim().lowercase()).append('|')
            append(activityHint.trim().lowercase()).append('|')
            append(elements.size)
            for (el in elements.take(30)) {
                val stableLabel = AndroidOodaRuntime.stripVolatileTimestamps(el.label.take(24))
                append('|').append(stableLabel).append('@')
                    .append(el.centerX / 16).append(',').append(el.centerY / 16)
            }
        }
        val hash = try {
            MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(16)
        } catch (_: Exception) {
            raw.hashCode().toString(16)
        }
        return ScreenFingerprint(
            packageName = packageName,
            activityHint = activityHint,
            elementCount = elements.size,
            signatureHash = hash,
            capturedAtMs = nowMs
        )
    }

    fun captureCurrentScreen(
        service: JarvisAccessibilityService? = JarvisAccessibilityService.getInstance(),
        widthPx: Int = 1080,
        heightPx: Int = 2400,
        nowMs: Long = System.currentTimeMillis()
    ): GroundedScreenSnapshot {
        if (service == null) {
            val emptyFp = computeFingerprint("", emptyList(), "service_unavailable", nowMs)
            return GroundedScreenSnapshot(
                packageName = "",
                widthPx = widthPx,
                heightPx = heightPx,
                elements = emptyList(),
                fingerprint = emptyFp,
                privacyBlocked = false,
                blockReason = "ACCESSIBILITY_OFFLINE"
            )
        }
        val metrics = service.resources?.displayMetrics
        val w = metrics?.widthPixels?.takeIf { it > 0 } ?: widthPx
        val h = metrics?.heightPixels?.takeIf { it > 0 } ?: heightPx
        val mwObs = captureMultiWindowObservation(service, w, h, nowMs)
        val activePkg = mwObs.activePackageName
        if (isPrivacyBlockedPackage(activePkg) || mwObs.activeAppWindow?.isDataSensitiveStripped == true) {
            val blockedFp = computeFingerprint(activePkg, emptyList(), "privacy_blocked", nowMs)
            return GroundedScreenSnapshot(
                packageName = activePkg,
                widthPx = w,
                heightPx = h,
                elements = emptyList(),
                fingerprint = blockedFp,
                privacyBlocked = true,
                blockReason = if (mwObs.activeAppWindow?.isDataSensitiveStripped == true) {
                    "SENSITIVE_OR_SECURE_SCREEN"
                } else {
                    "SENSITIVE_APP_FIREWALL"
                }
            )
        }
        val collected = mwObs.activeAppWindow?.nodes.orEmpty().take(MAX_ELEMENTS).mapIndexed { idx, n ->
            GroundedUiElement(
                id = idx + 1,
                text = if (n.isPassword) ObservedNode.REDACTED_PASSWORD else n.effectiveText.take(80),
                contentDescription = if (n.isPassword) "" else n.contentDesc.take(80),
                className = n.className.substringAfterLast('.'),
                viewId = n.viewId.substringAfterLast('/'),
                centerX = n.bounds.centerX,
                centerY = n.bounds.centerY,
                left = n.bounds.left,
                top = n.bounds.top,
                right = n.bounds.right,
                bottom = n.bounds.bottom,
                isClickable = n.clickable,
                isEditable = n.editable,
                isScrollable = n.scrollable,
                isHorizontalScrollContainer = n.scrollable && (
                    n.className.contains("HorizontalScrollView", ignoreCase = true) ||
                        n.className.contains("ViewPager", ignoreCase = true) ||
                        (n.bounds.width > n.bounds.height * 2 && n.bounds.height < h * 0.45)
                    ),
                isPassword = n.isPassword,
                supportsScrollForward = n.supportsScrollForward,
                supportsScrollBackward = n.supportsScrollBackward,
                imeObscured = n.imeObscured,
                parentNodeId = n.parentNodeId
            )
        }
        val fp = computeFingerprint(activePkg, collected, nowMs = nowMs)
        return GroundedScreenSnapshot(
            packageName = activePkg,
            widthPx = w,
            heightPx = h,
            elements = collected,
            fingerprint = fp
        )
    }

    /**
     * Captures ALL interactive windows (`APPLICATION`, `INPUT_METHOD`, `SYSTEM`) with bounded
     * zero-ANR traversal (`MAX_NODES = 350`, `MAX_DEPTH = 28`, `OBS_TIMEOUT_MS = 1500ms`),
     * `isShowingHintText` normalization, `"[REDACTED_PASSWORD]"` masking, API 34+
     * `isAccessibilityDataSensitive` detection, and safe pre-API 34 node recycling.
     */
    fun captureMultiWindowObservation(
        service: JarvisAccessibilityService?,
        widthPx: Int = 1080,
        heightPx: Int = 2400,
        nowMs: Long = System.currentTimeMillis()
    ): MultiWindowObservation {
        if (service == null) {
            return MultiWindowObservation(
                windows = emptyList(),
                screenWidth = widthPx,
                screenHeight = heightPx,
                rawNodeCount = 0,
                prunedNodeCount = 0,
                capturedAtMs = nowMs
            )
        }
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + AndroidOodaRuntime.OBS_TIMEOUT_MS
        val rawWindows = mutableListOf<ObservedWindow>()
        var nextNodeId = 1
        var visitedCount = 0
        val rawBounds = Rect()

        val sysWindows = runCatching { service.windows }.getOrNull().orEmpty()
        val windowList = if (sysWindows.isNotEmpty()) {
            sysWindows.sortedByDescending { if (it.isActive || it.isFocused) 1 else 0 }
        } else {
            emptyList()
        }

        fun safeRecycle(node: AccessibilityNodeInfo?) {
            if (node != null && android.os.Build.VERSION.SDK_INT < 34) {
                @Suppress("DEPRECATION")
                runCatching { node.recycle() }
            }
        }

        fun isDataSensitiveCompat(node: AccessibilityNodeInfo): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 34) return false
            return runCatching {
                val m = AccessibilityNodeInfo::class.java.getMethod("isAccessibilityDataSensitive")
                m.invoke(node) as? Boolean ?: false
            }.getOrDefault(false)
        }

        fun collectNodes(
            node: AccessibilityNodeInfo?,
            windowId: Int,
            depth: Int,
            parentNodeId: Int,
            out: MutableList<ObservedNode>,
            ownsNode: Boolean
        ) {
            if (node == null || depth > AndroidOodaRuntime.MAX_DEPTH || visitedCount >= AndroidOodaRuntime.MAX_NODES) {
                if (ownsNode) safeRecycle(node)
                return
            }
            if (android.os.SystemClock.elapsedRealtime() > deadlineMs) {
                if (ownsNode) safeRecycle(node)
                return
            }
            try {
                if (!node.isVisibleToUser) return
                visitedCount++
                node.getBoundsInScreen(rawBounds)
                val rect = ScreenRect(rawBounds.left, rawBounds.top, rawBounds.right, rawBounds.bottom)
                val isPwd = node.isPassword
                val isHint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    runCatching { node.isShowingHintText }.getOrDefault(false)
                } else {
                    false
                }
                val hintStr = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    runCatching { node.hintText?.toString().orEmpty() }.getOrDefault("")
                } else {
                    ""
                }
                val rawText = if (isPwd) ObservedNode.REDACTED_PASSWORD else node.text?.toString().orEmpty().trim()
                val desc = if (isPwd) "" else node.contentDescription?.toString().orEmpty().trim()
                val cls = node.className?.toString().orEmpty()
                val viewId = node.viewIdResourceName.orEmpty()
                val pkg = node.packageName?.toString().orEmpty()
                val dataSensitive = isDataSensitiveCompat(node)
                val thisId = nextNodeId++

                val actions = runCatching { node.actionList }.getOrNull().orEmpty()
                val canScrollFwd = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
                val canScrollBwd = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }
                out.add(
                    ObservedNode(
                        nodeId = thisId,
                        windowId = windowId,
                        packageName = pkg,
                        className = cls,
                        semanticRole = cls.substringAfterLast('.'),
                        rawText = rawText.take(120),
                        isShowingHintText = isHint,
                        contentDesc = desc.take(120),
                        hintText = hintStr.take(80),
                        viewId = viewId,
                        bounds = rect,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checked = node.isChecked,
                        selected = node.isSelected,
                        enabled = node.isEnabled,
                        focused = node.isFocused,
                        isPassword = isPwd,
                        isAccessibilityDataSensitive = dataSensitive,
                        parentNodeId = parentNodeId,
                        supportsScrollForward = canScrollFwd,
                        supportsScrollBackward = canScrollBwd
                    )
                )

                val childCount = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until childCount) {
                    if (visitedCount >= AndroidOodaRuntime.MAX_NODES ||
                        android.os.SystemClock.elapsedRealtime() > deadlineMs
                    ) break
                    val child = runCatching { node.getChild(i) }.getOrNull()
                    if (child != null) {
                        collectNodes(child, windowId, depth + 1, thisId, out, ownsNode = true)
                    }
                }
            } catch (_: IllegalStateException) {
                // Mid-walk view mutation on busy feeds/browsers; abort subtree cleanly without ANR
            } finally {
                if (ownsNode) safeRecycle(node)
            }
        }

        if (windowList.isNotEmpty()) {
            for (win in windowList) {
                val wType = when (win.type) {
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> ObservedWindowType.APPLICATION
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ObservedWindowType.INPUT_METHOD
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> ObservedWindowType.SYSTEM
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> ObservedWindowType.ACCESSIBILITY_OVERLAY
                    else -> ObservedWindowType.OTHER
                }
                if (wType == ObservedWindowType.ACCESSIBILITY_OVERLAY) continue
                val wRect = Rect()
                runCatching { win.getBoundsInScreen(wRect) }
                val root = runCatching { win.root }.getOrNull()
                val winPkg = root?.packageName?.toString().orEmpty()
                val nodes = mutableListOf<ObservedNode>()
                val privacyStripped = wType == ObservedWindowType.APPLICATION && isPrivacyBlockedPackage(winPkg)
                if (root != null && !privacyStripped) {
                    collectNodes(root, win.id, 0, -1, nodes, ownsNode = true)
                } else {
                    safeRecycle(root)
                }
                rawWindows.add(
                    ObservedWindow(
                        windowId = win.id,
                        type = wType,
                        packageName = winPkg,
                        bounds = ScreenRect(wRect.left, wRect.top, wRect.right, wRect.bottom),
                        isActive = win.isActive,
                        isFocused = win.isFocused,
                        isDataSensitiveStripped = privacyStripped || nodes.any { it.isAccessibilityDataSensitive },
                        nodes = nodes
                    )
                )
            }
        } else {
            val root = runCatching { service.rootInActiveWindow }.getOrNull()
            if (root != null) {
                val winPkg = root.packageName?.toString().orEmpty()
                val isSelfOverlayInBg = winPkg == service.packageName &&
                    !com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
                if (isSelfOverlayInBg) {
                    safeRecycle(root)
                } else {
                    val nodes = mutableListOf<ObservedNode>()
                    val privacyStripped = isPrivacyBlockedPackage(winPkg)
                    if (!privacyStripped) {
                        collectNodes(root, 0, 0, -1, nodes, ownsNode = true)
                    } else {
                        safeRecycle(root)
                    }
                    rawWindows.add(
                        ObservedWindow(
                            windowId = 0,
                            type = ObservedWindowType.APPLICATION,
                            packageName = winPkg,
                            bounds = ScreenRect(0, 0, widthPx, heightPx),
                            isActive = true,
                            isFocused = true,
                            isDataSensitiveStripped = privacyStripped || nodes.any { it.isAccessibilityDataSensitive },
                            nodes = nodes
                        )
                    )
                }
            }
        }

        val pm = service.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        val km = service.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val cm = service.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val isInteractive = runCatching { pm?.isInteractive != false }.getOrDefault(true)
        val isLocked = runCatching { km?.isDeviceLocked == true }.getOrDefault(false)
        val isOffline = runCatching { cm?.activeNetwork == null }.getOrDefault(false)

        return AndroidOodaRuntime.pruneMultiWindow(
            windows = rawWindows,
            screenWidth = widthPx,
            screenHeight = heightPx,
            maxNodes = AndroidOodaRuntime.MAX_NODES,
            isScreenInteractive = isInteractive,
            isDeviceLocked = isLocked,
            isNetworkOffline = isOffline,
            capturedAtMs = nowMs
        )
    }

    fun hasScreenChanged(before: ScreenFingerprint, after: ScreenFingerprint): Boolean {
        return before.signatureHash != after.signatureHash ||
            before.packageName != after.packageName ||
            before.elementCount != after.elementCount
    }

    /**
     * Soft-priority Tier-1 grounding boost using verified [ProceduralHint] entries.
     * STRICT DRIFT GUARD: checks that `liveForegroundPackage` matches `hint.packageName`
     * before boosting any element. Returns `matchedHintId` alongside reordered elements so
     * callers can call `recordHintMiss()` if the hinted node is absent on live screen!
     */
    @JvmStatic
    fun boostElementsWithProceduralHint(
        elements: List<GroundedUiElement>,
        liveForegroundPackage: String,
        hints: List<com.jarvis.assistant.memory.ProceduralHint>
    ): Pair<List<GroundedUiElement>, String?> {
        if (elements.isEmpty() || hints.isEmpty() || liveForegroundPackage.isBlank()) {
            return elements to null
        }
        val fg = liveForegroundPackage.trim()
        val compatible = hints.firstOrNull { h ->
            h.packageName.equals(fg, ignoreCase = true) && h.targetSemanticHint.isNotBlank()
        } ?: return elements to null

        val needle = compatible.targetSemanticHint.trim().lowercase()
        val boostedIdx = elements.indexOfFirst { el ->
            !el.isPassword && (
                el.viewId.equals(needle, ignoreCase = true) ||
                    el.viewId.lowercase().endsWith(needle) ||
                    el.label.equals(needle, ignoreCase = true) ||
                    el.label.lowercase().contains(needle)
                )
        }
        if (boostedIdx < 0) {
            return elements to compatible.id
        }
        val target = elements[boostedIdx]
        val reordered = buildList(elements.size) {
            add(target)
            for (i in elements.indices) {
                if (i != boostedIdx) add(elements[i])
            }
        }
        return reordered to null
    }
}
