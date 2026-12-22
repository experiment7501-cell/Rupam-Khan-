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
    val isPassword: Boolean = false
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
                append('|').append(el.label.take(24)).append('@')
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
        val root = try {
            service.rootInActiveWindow ?: run {
                service.windows
                    ?.sortedByDescending { win -> if (win.isActive || win.isFocused) 1 else 0 }
                    ?.firstNotNullOfOrNull { win -> win.root }
            }
        } catch (_: Exception) {
            null
        }
        val activePkg = root?.packageName?.toString().orEmpty()
        if (isPrivacyBlockedPackage(activePkg)) {
            val blockedFp = computeFingerprint(activePkg, emptyList(), "privacy_blocked", nowMs)
            return GroundedScreenSnapshot(
                packageName = activePkg,
                widthPx = w,
                heightPx = h,
                elements = emptyList(),
                fingerprint = blockedFp,
                privacyBlocked = true,
                blockReason = "SENSITIVE_APP_FIREWALL"
            )
        }

        val collected = mutableListOf<GroundedUiElement>()
        val seenKeys = HashSet<String>()

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 18 || collected.size >= MAX_ELEMENTS) return
            if (!node.isVisibleToUser) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 4 && rect.height() > 4 && rect.right > 0 && rect.bottom > 0
            val text = node.text?.toString().orEmpty().trim()
            val desc = node.contentDescription?.toString().orEmpty().trim()
            val cls = node.className?.toString().orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            val isPwd = node.isPassword
            val isScrollable = node.isScrollable
            val isHorizontal = isScrollable && (
                cls.contains("HorizontalScrollView", ignoreCase = true) ||
                    cls.contains("ViewPager", ignoreCase = true) ||
                    (rect.width() > rect.height() * 2 && rect.height() < h * 0.45)
                )
            val interesting = validBounds && !isPwd && (
                node.isClickable || node.isEditable || isScrollable ||
                    text.isNotEmpty() || desc.isNotEmpty()
                )
            if (interesting) {
                val safeText = if (isPwd) "" else text.take(80)
                val safeDesc = if (isPwd) "" else desc.take(80)
                val dedupeKey = "${safeText.take(24)}|${safeDesc.take(24)}|${rect.centerX() / 12}|${rect.centerY() / 12}"
                if (seenKeys.add(dedupeKey)) {
                    collected.add(
                        GroundedUiElement(
                            id = collected.size + 1,
                            text = safeText,
                            contentDescription = safeDesc,
                            className = cls.substringAfterLast('.'),
                            viewId = viewId.substringAfterLast('/'),
                            centerX = rect.centerX(),
                            centerY = rect.centerY(),
                            left = rect.left,
                            top = rect.top,
                            right = rect.right,
                            bottom = rect.bottom,
                            isClickable = node.isClickable,
                            isEditable = node.isEditable,
                            isScrollable = isScrollable,
                            isHorizontalScrollContainer = isHorizontal,
                            isPassword = isPwd
                        )
                    )
                }
            }
            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (collected.size >= MAX_ELEMENTS) break
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                visit(child, depth + 1)
            }
        }

        if (root != null) {
            visit(root, 0)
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

    fun hasScreenChanged(before: ScreenFingerprint, after: ScreenFingerprint): Boolean {
        return before.signatureHash != after.signatureHash ||
            before.packageName != after.packageName ||
            before.elementCount != after.elementCount
    }
}
