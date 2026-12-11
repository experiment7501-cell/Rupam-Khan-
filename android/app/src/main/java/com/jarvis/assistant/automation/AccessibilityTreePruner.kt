package com.jarvis.assistant.automation

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

data class RawUiNode(
    val index: Int,
    val text: String,
    val desc: String,
    val resourceId: String,
    val role: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean,
    val focused: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isPassword: Boolean = false,
    val visibleToUser: Boolean = true
) {
    val cx: Int get() = (left + right) / 2
    val cy: Int get() = (top + bottom) / 2
}

data class PrunedUiNode(
    val index: Int,
    val text: String,
    val desc: String,
    val resIdSuffix: String,
    val flags: String,
    val cx: Int,
    val cy: Int,
    val role: String = "",
    val redacted: Boolean = false
) {
    fun toIndexedMapLine(): String {
        val shortRole = role.substringAfterLast('.').ifBlank { "View" }
        val rawLabel = when {
            redacted -> AccessibilityTreePruner.REDACTED_TOKEN
            text.isNotEmpty() && desc.isNotEmpty() -> "$text ($desc)"
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            resIdSuffix.isNotEmpty() -> resIdSuffix
            else -> ""
        }
        val traits = buildList {
            if (flags.contains('C')) add("clickable")
            if (flags.contains('E')) add("editable")
            if (flags.contains('S')) add("scrollable")
            if (flags.contains('F')) add("focused")
            if (flags.contains('K')) add("checked")
        }.joinToString(",")
        return buildString {
            append("[").append(index).append("] ").append(shortRole)
            if (rawLabel.isNotEmpty()) {
                append("/\"").append(rawLabel).append("\"")
            }
            if (traits.isNotEmpty()) {
                append("/").append(traits)
            }
        }
    }
}

data class PrunedScreenTree(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val rawNodeCount: Int,
    val nodes: List<PrunedUiNode>
) {
    fun toIndexedElementMap(): String {
        if (nodes.isEmpty()) return ""
        return nodes.joinToString("\n") { it.toIndexedMapLine() }
    }

    fun computeSignature(): String {
        val sb = StringBuilder(256)
        sb.append(packageName).append('|').append(nodes.size).append('|')
        for (n in nodes.take(32)) {
            sb.append(n.index).append(':')
                .append(n.role.substringAfterLast('.')).append(':')
                .append(n.text).append(':')
                .append(n.desc).append(':')
                .append(n.flags).append(':')
                .append(n.cx / 8).append(',').append(n.cy / 8).append(';')
        }
        return sb.toString().hashCode().toUInt().toString(16)
    }

    fun toCompactJson(): JSONObject {
        val arr = JSONArray()
        nodes.forEach { n ->
            arr.put(
                JSONObject().apply {
                    put("i", n.index)
                    if (n.role.isNotEmpty()) put("role", n.role.substringAfterLast('.'))
                    if (n.text.isNotEmpty()) put("text", n.text)
                    if (n.desc.isNotEmpty()) put("desc", n.desc)
                    if (n.resIdSuffix.isNotEmpty()) put("resId", n.resIdSuffix)
                    if (n.flags.isNotEmpty()) put("flags", n.flags)
                    if (n.redacted) put("redacted", true)
                    put("cx", n.cx)
                    put("cy", n.cy)
                }
            )
        }
        val indexedMap = toIndexedElementMap()
        return JSONObject().apply {
            put("ok", true)
            put("packageName", packageName)
            put("screenWidth", screenWidth)
            put("screenHeight", screenHeight)
            put("rawNodeCount", rawNodeCount)
            put("elementCount", nodes.size)
            put("signature", computeSignature())
            if (indexedMap.isNotEmpty()) put("indexedMap", indexedMap)
            put("elements", arr)
            put(
                "message",
                "Inspected $packageName (${nodes.size} pruned semantic nodes from $rawNodeCount raw nodes)."
            )
        }
    }
}

data class ScreenActionVerification(
    val actionSucceeded: Boolean,
    val verifiedUiChanged: Boolean,
    val beforeSignature: String,
    val afterSignature: String,
    val beforePackage: String,
    val afterPackage: String,
    val message: String
)

/**
 * Pure-Kotlin, JVM-testable Semantic Accessibility UI Tree Pruner, On-Device Privacy Shield,
 * Compact Indexed Element Mapper, and Post-Action Verification Helper.
 *
 * 1. Drops invisible, zero-area, off-screen, and empty non-interactive decorative wrappers.
 * 2. Auto-redacts sensitive inputs (`isPassword == true`, OTP/PIN fields, and known banking/UPI
 *    sensitive views) as `[REDACTED]` before screen context ever reaches Gemini.
 * 3. Deduplicates redundant overlapping wrappers at the same coordinates and formats a compact
 *    indexed map (`[id] role/label/clickable`) plus a deterministic window/node signature.
 * 4. Verifies click/scroll/type actions after a short delay (~300ms) by comparing pre/post signatures.
 */
object AccessibilityTreePruner {

    const val REDACTED_TOKEN = "[REDACTED]"
    const val DEFAULT_VERIFY_DELAY_MS = 300L

    private val NON_SEMANTIC_ROLES = setOf(
        "view", "viewgroup", "linearlayout", "framelayout", "relativelayout",
        "constraintlayout", "coordinatorlayout", "scrollview", "recyclerview"
    )

    private val SENSITIVE_FIELD_KEYWORDS = listOf(
        "password", "passwd", "passcode", "pin", "mpin", "upi_pin", "upipin",
        "otp", "one_time", "verification_code", "verify_code", "auth_code",
        "cvv", "cvc", "security_code", "card_number", "account_number",
        "secret", "passphrase", "tpin", "atm_pin"
    )

    private val KNOWN_BANKING_UPI_PACKAGES = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.dreamplug.androidapp",
        "com.freecharge.android",
        "com.mobikwik_new",
        "com.whatsapp.payments",
        "in.amazon.mShop.android.shopping"
    )

    private val BANKING_PACKAGE_HINTS = listOf(
        "bank", "upi", "paisa", "phonepe", "paytm", "bhim", "cred", "wallet", "npci"
    )

    private val OTP_VALUE_REGEX = Regex("\\b\\d{4,8}\\b")
    private val CARD_OR_ACCOUNT_REGEX = Regex("\\b\\d{10,19}\\b")

    fun extractResIdSuffix(resourceId: String?): String {
        val clean = resourceId?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        val idx = clean.indexOf(":id/")
        return if (idx >= 0) clean.substring(idx + 4) else clean.substringAfterLast('/')
    }

    fun isBankingOrUpiPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isEmpty()) return false
        if (KNOWN_BANKING_UPI_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) return true
        return BANKING_PACKAGE_HINTS.any { hint -> pkg.contains(hint) }
    }

    /**
     * Privacy Shield classifier: returns true when the node represents a password field,
     * OTP/PIN/CVV input, or sensitive value inside a known banking/UPI app.
     */
    fun shouldRedactNode(packageName: String, node: RawUiNode): Boolean {
        if (node.isPassword) return true

        val resLower = node.resourceId.lowercase(Locale.ROOT)
        val descLower = node.desc.lowercase(Locale.ROOT)
        val textLower = node.text.lowercase(Locale.ROOT)
        val combinedMeta = "$resLower $descLower"

        if (SENSITIVE_FIELD_KEYWORDS.any { kw -> combinedMeta.contains(kw) }) {
            return true
        }

        // OTP / PIN text heuristic on editable or focused inputs or explicit OTP messages
        if ((node.editable || node.focused) &&
            (textLower.contains("otp") || textLower.contains("pin") || textLower.contains("password"))
        ) {
            return true
        }
        if ((textLower.contains("otp") || textLower.contains("verification code") || textLower.contains("one-time")) &&
            OTP_VALUE_REGEX.containsMatchIn(node.text)
        ) {
            return true
        }

        // Known banking/UPI sensitive views: mask editable fields, keypad PIN dots, card/account numbers, or balances
        if (isBankingOrUpiPackage(packageName)) {
            if (node.editable) return true
            if (CARD_OR_ACCOUNT_REGEX.containsMatchIn(node.text.replace(" ", "").replace("-", ""))) return true
            if (combinedMeta.contains("balance") || combinedMeta.contains("amount") || combinedMeta.contains("upi") ||
                combinedMeta.contains("key") || combinedMeta.contains("digit") || combinedMeta.contains("mask") ||
                combinedMeta.contains("card") || combinedMeta.contains("account")
            ) {
                if (node.text.any { it.isDigit() } || node.text.contains("•") || node.text.contains("*")) {
                    return true
                }
            }
        }

        return false
    }

    fun prune(
        packageName: String,
        screenWidth: Int,
        screenHeight: Int,
        rawNodes: List<RawUiNode>,
        maxNodes: Int = 45
    ): PrunedScreenTree {
        val validW = screenWidth.coerceAtLeast(1)
        val validH = screenHeight.coerceAtLeast(1)
        val cleanPkg = packageName.trim()
        val kept = mutableListOf<PrunedUiNode>()

        for (node in rawNodes) {
            if (!node.visibleToUser) continue

            val w = node.right - node.left
            val h = node.bottom - node.top
            if (w <= 0 || h <= 0) continue

            // Drop nodes completely outside the visible viewport
            if (node.right <= 0 || node.bottom <= 0 || node.left >= validW || node.top >= validH) {
                continue
            }

            val redacted = shouldRedactNode(cleanPkg, node)
            val cleanText = if (redacted) REDACTED_TOKEN else normalizeLabel(node.text, 120)
            val cleanDesc = if (redacted) {
                ""
            } else {
                normalizeLabel(node.desc, 120)
                    .let { if (it.equals(cleanText, ignoreCase = true)) "" else it }
            }
            val resSuffix = extractResIdSuffix(node.resourceId)
            val isInteractive = node.clickable || node.editable || node.scrollable || node.checked || node.focused
            val shortRole = node.role.trim().substringAfterLast('.')

            // Drop empty non-interactive decorative layout wrappers
            if (cleanText.isEmpty() && cleanDesc.isEmpty()) {
                val roleLower = shortRole.lowercase(Locale.ROOT)
                if (!isInteractive) continue
                if (resSuffix.isEmpty() && roleLower in NON_SEMANTIC_ROLES && !node.editable) {
                    continue
                }
            }

            val flags = buildString {
                if (node.clickable) append('C')
                if (node.editable) append('E')
                if (node.scrollable) append('S')
                if (node.focused) append('F')
                if (node.checked) append('K')
            }

            // Deduplicate identical semantic label within 12px of an already kept node
            val duplicate = kept.any { prev ->
                abs(prev.cx - node.cx) <= 12 &&
                    abs(prev.cy - node.cy) <= 12 &&
                    prev.text == cleanText &&
                    prev.desc == cleanDesc &&
                    prev.resIdSuffix == resSuffix
            }
            if (duplicate) continue

            kept.add(
                PrunedUiNode(
                    index = node.index,
                    text = cleanText,
                    desc = cleanDesc,
                    resIdSuffix = resSuffix,
                    flags = flags,
                    cx = node.cx.coerceIn(0, validW),
                    cy = node.cy.coerceIn(0, validH),
                    role = shortRole,
                    redacted = redacted
                )
            )
        }

        // Prioritize interactive nodes (editable/clickable) first if we exceed maxNodes,
        // while preserving top-to-bottom reading order inside the final subset.
        val limited = if (kept.size <= maxNodes) {
            kept
        } else {
            val interactive = kept.filter { it.flags.contains('E') || it.flags.contains('C') }
            val remainingSlots = (maxNodes - interactive.size).coerceAtLeast(0)
            val labels = kept.filterNot { it.flags.contains('E') || it.flags.contains('C') }.take(remainingSlots)
            (interactive.take(maxNodes) + labels).sortedWith(compareBy<PrunedUiNode> { it.cy }.thenBy { it.cx })
        }

        return PrunedScreenTree(
            packageName = cleanPkg,
            screenWidth = validW,
            screenHeight = validH,
            rawNodeCount = rawNodes.size,
            nodes = limited
        )
    }

    /**
     * Lightweight post-action verifier for click/scroll/type operations.
     * Captures the window/node signature before and ~300ms after the action so JARVIS
     * reports verified UI change instead of blindly assuming success.
     */
    fun verifyActionOutcome(
        actionLabel: String,
        actionSucceeded: Boolean,
        actionMessage: String,
        beforeTree: PrunedScreenTree?,
        afterTreeProvider: () -> PrunedScreenTree?,
        delayMs: Long = DEFAULT_VERIFY_DELAY_MS,
        sleepFn: (Long) -> Unit = { ms ->
            if (ms > 0L) {
                runCatching { Thread.sleep(ms) }
            }
        }
    ): ScreenActionVerification {
        val beforeSig = beforeTree?.computeSignature().orEmpty()
        val beforePkg = beforeTree?.packageName.orEmpty()
        if (!actionSucceeded) {
            return ScreenActionVerification(
                actionSucceeded = false,
                verifiedUiChanged = false,
                beforeSignature = beforeSig,
                afterSignature = beforeSig,
                beforePackage = beforePkg,
                afterPackage = beforePkg,
                message = actionMessage.ifBlank { "Action '$actionLabel' failed to execute." }
            )
        }

        if (delayMs > 0L) {
            sleepFn(delayMs)
        }
        val afterTree = runCatching { afterTreeProvider() }.getOrNull()
        val afterSig = afterTree?.computeSignature().orEmpty()
        val afterPkg = afterTree?.packageName.orEmpty()
        val changed = beforeTree == null || afterTree == null ||
            beforeSig != afterSig || beforePkg != afterPkg

        val summary = when {
            beforeTree == null || afterTree == null ->
                actionMessage.ifBlank { "Executed $actionLabel." }
            changed ->
                "${actionMessage.ifBlank { "Executed $actionLabel." }} [Verified: screen updated]"
            else ->
                "${actionMessage.ifBlank { "Executed $actionLabel." }} [Unverified: UI signature unchanged after ${delayMs}ms — element may be disabled, covered, or already in target state]"
        }
        return ScreenActionVerification(
            actionSucceeded = true,
            verifiedUiChanged = changed,
            beforeSignature = beforeSig,
            afterSignature = afterSig,
            beforePackage = beforePkg,
            afterPackage = afterPkg,
            message = summary
        )
    }

    private fun normalizeLabel(raw: String?, maxLen: Int): String {
        val collapsed = raw?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return if (collapsed.length <= maxLen) collapsed else collapsed.take(maxLen - 1) + "…"
    }
}
