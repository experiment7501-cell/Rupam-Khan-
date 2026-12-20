package com.jarvis.assistant.voice

import java.util.Locale

enum class LiveBubbleRole {
    USER,
    TOOL,
    ASSISTANT
}

data class OrderedLiveBubble(
    val turnId: Long,
    val role: LiveBubbleRole,
    val text: String,
    val timestampMs: Long
)

/**
 * Pure, thread-safe chronological bubble orderer for Gemini Live transcripts & tool calls.
 *
 * Guarantees:
 * 1. Pending non-empty user transcript is ALWAYS flushed strictly before any tool-call ack
 *    or assistant `outputTranscription` bubble.
 * 2. If Gemini Live emits a late `inputTranscription` for the active turn right after a tool-call
 *    or assistant bubble already committed, the user bubble is anchored immediately BEFORE that
 *    turn's first tool/assistant bubble.
 * 3. Idempotent per-turn deduplication ensures zero duplicate user or assistant bubbles.
 */
class LiveTranscriptBubbleOrderer {

    private val lock = Any()
    private val committedEntries = ArrayList<OrderedLiveBubble>()
    private val committedUserByTurn = HashMap<Long, String>()
    private var activeTurnId: Long = 1L
    private var pendingUserText: String = ""
    private var pendingUserTimestampMs: Long = 0L

    fun currentTurnId(): Long = synchronized(lock) { activeTurnId }

    fun reset() {
        synchronized(lock) {
            committedEntries.clear()
            committedUserByTurn.clear()
            activeTurnId = 1L
            pendingUserText = ""
            pendingUserTimestampMs = 0L
        }
    }

    /**
     * Stages or anchors incoming user transcript for the active turn.
     * Returns the newly committed/anchored [OrderedLiveBubble] if a late user transcript had to be
     * inserted before an already-committed tool/assistant bubble for the same turn.
     */
    fun onUserTranscript(text: String, nowMs: Long = System.currentTimeMillis()): OrderedLiveBubble? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        synchronized(lock) {
            val firstNonUserIdx = committedEntries.indexOfFirst {
                it.turnId == activeTurnId && (it.role == LiveBubbleRole.TOOL || it.role == LiveBubbleRole.ASSISTANT)
            }
            if (firstNonUserIdx >= 0) {
                return anchorUserBeforeIndexLocked(
                    turnId = activeTurnId,
                    text = clean,
                    targetIndex = firstNonUserIdx,
                    fallbackTs = nowMs
                )
            }
            pendingUserText = clean
            if (pendingUserTimestampMs <= 0L) {
                pendingUserTimestampMs = nowMs
            }
            return null
        }
    }

    /**
     * Flushes any pending user transcript for the active turn strictly BEFORE a tool call or
     * assistant response commits. Safe to call repeatedly (idempotent per turn).
     */
    fun flushPendingUserBeforeAssistantOrTool(nowMs: Long = System.currentTimeMillis()): OrderedLiveBubble? {
        synchronized(lock) {
            return flushPendingUserLocked(nowMs)
        }
    }

    /**
     * Commits a tool acknowledgment bubble, always flushing pending user text first.
     */
    fun commitToolAck(text: String, nowMs: Long = System.currentTimeMillis()): List<OrderedLiveBubble> {
        val clean = text.trim()
        synchronized(lock) {
            val emitted = ArrayList<OrderedLiveBubble>(2)
            flushPendingUserLocked(nowMs)?.let { emitted.add(it) }
            if (clean.isNotEmpty()) {
                val ts = maxOf(nowMs, (committedEntries.lastOrNull()?.timestampMs ?: 0L) + 1L)
                val entry = OrderedLiveBubble(
                    turnId = activeTurnId,
                    role = LiveBubbleRole.TOOL,
                    text = clean,
                    timestampMs = ts
                )
                committedEntries.add(entry)
                emitted.add(entry)
            }
            return emitted
        }
    }

    /**
     * Commits an assistant `outputTranscription` bubble, always flushing pending user text first.
     * Advances `activeTurnId` when [turnComplete] is true.
     */
    fun commitAssistantTranscript(
        text: String,
        turnComplete: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<OrderedLiveBubble> {
        val clean = text.trim()
        synchronized(lock) {
            val emitted = ArrayList<OrderedLiveBubble>(2)
            flushPendingUserLocked(nowMs)?.let { emitted.add(it) }
            if (clean.isNotEmpty()) {
                val existingIdx = committedEntries.indexOfLast {
                    it.turnId == activeTurnId && it.role == LiveBubbleRole.ASSISTANT
                }
                if (existingIdx >= 0 && committedEntries[existingIdx].text.equals(clean, ignoreCase = true)) {
                    // Idempotent dedup: identical assistant text for same turn
                } else {
                    val ts = maxOf(nowMs, (committedEntries.lastOrNull()?.timestampMs ?: 0L) + 1L)
                    val entry = OrderedLiveBubble(
                        turnId = activeTurnId,
                        role = LiveBubbleRole.ASSISTANT,
                        text = clean,
                        timestampMs = ts
                    )
                    committedEntries.add(entry)
                    emitted.add(entry)
                }
            }
            if (turnComplete) {
                activeTurnId++
                pendingUserText = ""
                pendingUserTimestampMs = 0L
                while (committedEntries.size > 120) {
                    val removed = committedEntries.removeAt(0)
                    if (removed.role == LiveBubbleRole.USER &&
                        committedEntries.none { it.turnId == removed.turnId && it.role == LiveBubbleRole.USER }
                    ) {
                        committedUserByTurn.remove(removed.turnId)
                    }
                }
            }
            return emitted
        }
    }

    fun snapshot(): List<OrderedLiveBubble> = synchronized(lock) { committedEntries.toList() }

    /**
     * Computes a safe DB timestamp that anchors a late user transcript immediately BEFORE
     * the first tool/assistant bubble of the same turn.
     */
    fun anchorLateUserTimestamp(firstNonUserTimestampMs: Long): Long {
        return (firstNonUserTimestampMs - 1L).coerceAtLeast(1L)
    }

    private fun flushPendingUserLocked(nowMs: Long): OrderedLiveBubble? {
        val clean = pendingUserText.trim()
        if (clean.isEmpty()) return null
        val norm = normalize(clean)
        val prev = committedUserByTurn[activeTurnId]
        pendingUserText = ""
        val stagedTs = pendingUserTimestampMs
        pendingUserTimestampMs = 0L
        if (prev != null && prev == norm) {
            return null
        }
        val firstNonUserIdx = committedEntries.indexOfFirst {
            it.turnId == activeTurnId && (it.role == LiveBubbleRole.TOOL || it.role == LiveBubbleRole.ASSISTANT)
        }
        if (firstNonUserIdx >= 0) {
            return anchorUserBeforeIndexLocked(
                turnId = activeTurnId,
                text = clean,
                targetIndex = firstNonUserIdx,
                fallbackTs = if (stagedTs > 0L) stagedTs else nowMs
            )
        }
        val ts = if (stagedTs > 0L) stagedTs else nowMs
        val entry = OrderedLiveBubble(
            turnId = activeTurnId,
            role = LiveBubbleRole.USER,
            text = clean,
            timestampMs = ts
        )
        committedEntries.add(entry)
        committedUserByTurn[activeTurnId] = norm
        return entry
    }

    private fun anchorUserBeforeIndexLocked(
        turnId: Long,
        text: String,
        targetIndex: Int,
        fallbackTs: Long
    ): OrderedLiveBubble? {
        val norm = normalize(text)
        val prev = committedUserByTurn[turnId]
        if (prev != null && prev == norm) return null

        val existingUserIdx = committedEntries.indexOfFirst {
            it.turnId == turnId && it.role == LiveBubbleRole.USER
        }
        val anchorTs = anchorLateUserTimestamp(
            committedEntries.getOrNull(targetIndex)?.timestampMs ?: fallbackTs
        )
        val entry = OrderedLiveBubble(
            turnId = turnId,
            role = LiveBubbleRole.USER,
            text = text,
            timestampMs = anchorTs
        )
        if (existingUserIdx >= 0) {
            committedEntries[existingUserIdx] = entry
        } else {
            committedEntries.add(targetIndex, entry)
        }
        committedUserByTurn[turnId] = norm
        return entry
    }

    private fun normalize(text: String): String {
        return text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    }
}
