package com.jarvis.assistant.autopilot

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.assistant.JarvisAccessibilityService
import org.json.JSONArray
import org.json.JSONObject

data class ChatTurnMessage(
    val senderLabel: String,
    val text: String,
    val isOutgoing: Boolean,
    val topY: Int
)

data class ScrolledChatContext(
    val packageName: String,
    val contactHeader: String,
    val messages: List<ChatTurnMessage>,
    val scrollPassesExecuted: Int,
    val abortedForIncomingCall: Boolean
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("packageName", packageName)
            put("contactHeader", contactHeader)
            put("scrollPassesExecuted", scrollPassesExecuted)
            put("abortedForIncomingCall", abortedForIncomingCall)
            val arr = JSONArray()
            messages.forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("sender", m.senderLabel)
                        put("text", m.text)
                        put("isOutgoing", m.isOutgoing)
                    }
                )
            }
            put("messages", arr)
        }
    }
}

/**
 * Safely traverses the active chat window's AccessibilityNodeInfo hierarchy and executes
 * loop-protected ACTION_SCROLL_BACKWARD / ACTION_SCROLL_FORWARD gestures to read full
 * multi-turn conversation history before generating a style-matched reply.
 *
 * Edge-Case Safeguards:
 * - Immediate preemption if an incoming phone call starts ringing while scrolling a chat.
 * - Content-hash loop detection so scrolling stops immediately when reaching top/bottom of thread.
 */
object ChatScrollReader {

    private const val MAX_BACKWARD_SCROLL_PASSES = 3

    @JvmStatic
    fun readDeepChatHistory(
        service: JarvisAccessibilityService,
        maxBackwardPasses: Int = MAX_BACKWARD_SCROLL_PASSES
    ): ScrolledChatContext {
        val safePasses = maxBackwardPasses.coerceIn(0, 5)
        val collectedTurns = LinkedHashSet<String>()
        val orderedMessages = mutableListOf<ChatTurnMessage>()
        var detectedPkg = ""
        var headerTitle = ""
        var passesExecuted = 0
        var abortedForCall = false
        var lastSnapshotHash = 0

        val dm = service.resources?.displayMetrics
        val screenWidth = (dm?.widthPixels ?: 1080).coerceAtLeast(480)
        val screenHeight = (dm?.heightPixels ?: 2400).coerceAtLeast(800)

        // Step 1: Scroll backward up to safePasses times to gather earlier context
        for (pass in 0..safePasses) {
            if (JarvisCallManager.isCallActiveOrRingingStatic()) {
                abortedForCall = true
                break
            }

            val root = service.rootInActiveWindow ?: break
            var scrollable: AccessibilityNodeInfo? = null
            try {
                if (detectedPkg.isEmpty()) {
                    detectedPkg = root.packageName?.toString() ?: ""
                }
                if (headerTitle.isEmpty()) {
                    headerTitle = extractChatHeaderTitle(root, screenHeight)
                }

                val visibleBatch = mutableListOf<ChatTurnMessage>()
                collectVisibleMessageNodes(root, screenWidth, screenHeight, visibleBatch, 0)
                visibleBatch.sortBy { it.topY }

                val batchSignature = visibleBatch.joinToString("|") { "${it.isOutgoing}:${it.text}" }.hashCode()
                for (msg in visibleBatch) {
                    val key = "${msg.isOutgoing}:${msg.text}"
                    if (collectedTurns.add(key)) {
                        orderedMessages.add(msg)
                    }
                }

                if (pass == safePasses || batchSignature == lastSnapshotHash) {
                    break
                }
                lastSnapshotHash = batchSignature

                scrollable = findChatScrollableList(root, screenHeight)
                if (scrollable != null) {
                    val scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    if (!scrolled) break
                    passesExecuted++
                    Thread.sleep(340L)
                } else {
                    break
                }
            } finally {
                if (scrollable != null && scrollable !== root) {
                    try {
                        scrollable.recycle()
                    } catch (_: Exception) {
                    }
                }
                try {
                    root.recycle()
                } catch (_: Exception) {
                }
            }
        }

        // Step 2: Restore scroll position back to the bottom (latest messages) before typing reply
        for (forward in 0 until passesExecuted) {
            if (JarvisCallManager.isCallActiveOrRingingStatic()) {
                abortedForCall = true
                break
            }
            val root = service.rootInActiveWindow ?: break
            var scrollable: AccessibilityNodeInfo? = null
            try {
                scrollable = findChatScrollableList(root, screenHeight)
                if (scrollable != null) {
                    scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    Thread.sleep(240L)
                } else {
                    break
                }
            } finally {
                if (scrollable != null && scrollable !== root) {
                    try {
                        scrollable.recycle()
                    } catch (_: Exception) {
                    }
                }
                try {
                    root.recycle()
                } catch (_: Exception) {
                }
            }
        }

        return ScrolledChatContext(
            packageName = detectedPkg,
            contactHeader = headerTitle,
            messages = orderedMessages.takeLast(18),
            scrollPassesExecuted = passesExecuted,
            abortedForIncomingCall = abortedForCall
        )
    }

    private fun extractChatHeaderTitle(root: AccessibilityNodeInfo, screenHeight: Int): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        collectTopHeaderTexts(root, (screenHeight * 0.18f).toInt(), candidates, 0)
        return candidates.sortedBy { it.first }.firstOrNull()?.second ?: ""
    }

    private fun collectTopHeaderTexts(
        node: AccessibilityNodeInfo?,
        maxTopY: Int,
        out: MutableList<Pair<Int, String>>,
        depth: Int
    ) {
        if (node == null || depth > 14 || out.size >= 6) return
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.isEmpty && r.top in 16..maxTopY) {
            val txt = node.text?.toString()?.trim() ?: ""
            if (txt.length in 2..42 &&
                !txt.equals("online", ignoreCase = true) &&
                !txt.contains("last seen", ignoreCase = true) &&
                !txt.contains("typing", ignoreCase = true)
            ) {
                out.add(r.top to txt)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectTopHeaderTexts(child, maxTopY, out, depth + 1)
            try {
                child.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun collectVisibleMessageNodes(
        node: AccessibilityNodeInfo?,
        sw: Int,
        sh: Int,
        out: MutableList<ChatTurnMessage>,
        depth: Int
    ) {
        if (node == null || depth > 22 || out.size >= 36) return
        val r = Rect()
        node.getBoundsInScreen(r)
        val inMessageBand = !r.isEmpty && r.top >= (sh * 0.15f).toInt() && r.bottom <= (sh * 0.86f).toInt()
        if (inMessageBand && !node.isEditable) {
            val txt = node.text?.toString()?.trim() ?: ""
            val resId = node.viewIdResourceName?.lowercase() ?: ""
            val looksLikeMessageText = txt.length in 2..500 &&
                !resId.contains("time") &&
                !resId.contains("date") &&
                !txt.equals("Type a message", ignoreCase = true) &&
                !txt.equals("Message", ignoreCase = true)
            if (looksLikeMessageText) {
                // Messages aligned toward the right half of the screen are user's outgoing bubbles
                val isOutgoing = r.centerX() > (sw * 0.54f).toInt() || resId.contains("outgoing")
                val sender = if (isOutgoing) "User" else "Contact"
                out.add(ChatTurnMessage(senderLabel = sender, text = txt, isOutgoing = isOutgoing, topY = r.top))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectVisibleMessageNodes(child, sw, sh, out, depth + 1)
            try {
                child.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun findChatScrollableList(node: AccessibilityNodeInfo?, sh: Int): AccessibilityNodeInfo? {
        if (node == null) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (node.isScrollable && r.height() >= (sh * 0.35f).toInt()) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findChatScrollableList(child, sh)
            if (hit != null) {
                if (hit !== child) {
                    try {
                        child.recycle()
                    } catch (_: Exception) {
                    }
                }
                return hit
            }
            try {
                child.recycle()
            } catch (_: Exception) {
            }
        }
        return null
    }
}
