package com.jarvis.assistant.hyperawareness

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.util.UUID

enum class UnifiedDialogueSurface(val wireValue: String) {
    PROACTIVE("PROACTIVE"),
    LIVE_VOICE("LIVE_VOICE"),
    TEXT_CHAT("TEXT_CHAT"),
    REMINDER("REMINDER"),
    MACRO("MACRO")
}

enum class UnifiedDialogueRole(val wireValue: String) {
    USER("USER"),
    JARVIS("JARVIS")
}

data class UnifiedDialogueTurn(
    val turnId: String,
    val surface: UnifiedDialogueSurface,
    val role: UnifiedDialogueRole,
    val text: String,
    val timestampMs: Long,
    val vibeTag: String? = null
)

/**
 * Single Shared Cross-Surface Dialogue Memory (`UnifiedConversationMemory`).
 *
 * Eliminates split-brain across `PROACTIVE | LIVE_VOICE | TEXT_CHAT | REMINDER | MACRO`:
 * - Mutex-protected rolling ring of 10-12 turns (`MAX_TURNS = 12`).
 * - Strictly deduplicated by `turnId` (prevents double-recording during Proactive -> Live handoff).
 * - Mandatory Write-Before-Handoff barrier before opening the 10s gentle listen window.
 * - Formats `<recent_unified_dialogue>` (~600 chars / last 8-10 turns) and `<immediate_prior_turn>`
 *   for zero-greeting silent handoff.
 */
object UnifiedConversationMemory {

    const val MAX_TURNS = 12
    const val DEFAULT_PROMPT_TURNS = 10
    const val DEFAULT_PROMPT_CHAR_BUDGET = 600
    const val NATURAL_RESUME_WINDOW_MS = 30L * 60_000L // 30 minutes

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val writeMutex = Mutex()
    private val syncLock = Any()
    private val turns = ArrayDeque<UnifiedDialogueTurn>(MAX_TURNS)
    private val seenTurnIds = LinkedHashSet<String>()

    private val _recentTurnsFlow = MutableStateFlow<List<UnifiedDialogueTurn>>(emptyList())
    val recentTurnsFlow: StateFlow<List<UnifiedDialogueTurn>> = _recentTurnsFlow.asStateFlow()

    /**
     * Suspending Mutex-protected turn recorder (guaranteed sequential ordering for async surfaces
     * and mandatory Write-Before-Handoff prior to opening the 10s Live Voice listen window).
     */
    suspend fun recordTurn(
        surface: UnifiedDialogueSurface,
        role: UnifiedDialogueRole,
        rawText: String,
        turnId: String = "turn_${UUID.randomUUID().toString().take(12)}",
        timestampMs: Long = nowMs(),
        vibeTag: String? = null,
        contextForBondEvolution: Context? = null
    ): UnifiedDialogueTurn? {
        val inserted = writeMutex.withLock {
            recordTurnInternalLocked(
                surface = surface,
                role = role,
                rawText = rawText,
                turnId = turnId,
                timestampMs = timestampMs,
                vibeTag = vibeTag
            )
        }
        if (inserted != null && role == UnifiedDialogueRole.USER && contextForBondEvolution != null) {
            runCatching {
                BondEscalationEngine.onUserTurnObserved(
                    context = contextForBondEvolution,
                    userText = inserted.text,
                    nowMs = inserted.timestampMs
                )
            }
            runCatching {
                AffectiveNeuroEngine.onUserTurnObservedSync(
                    context = contextForBondEvolution,
                    userText = inserted.text,
                    nowMillis = inserted.timestampMs
                )
            }
            runCatching {
                EmotionalImprintExtractor.extractAndPersistIfHighImpact(
                    context = contextForBondEvolution,
                    rawUserText = inserted.text,
                    nowMillis = inserted.timestampMs
                )
            }
        }
        return inserted
    }

    /**
     * Synchronous turn recorder for non-suspending callers (shares `syncLock` atomically with `recordTurn`).
     */
    fun recordTurnSync(
        surface: UnifiedDialogueSurface,
        role: UnifiedDialogueRole,
        rawText: String,
        turnId: String = "turn_${UUID.randomUUID().toString().take(12)}",
        timestampMs: Long = nowMs(),
        vibeTag: String? = null,
        contextForBondEvolution: Context? = null
    ): UnifiedDialogueTurn? {
        val inserted = recordTurnInternalLocked(
            surface = surface,
            role = role,
            rawText = rawText,
            turnId = turnId,
            timestampMs = timestampMs,
            vibeTag = vibeTag
        )
        if (inserted != null && role == UnifiedDialogueRole.USER && contextForBondEvolution != null) {
            runCatching {
                BondEscalationEngine.onUserTurnObserved(
                    context = contextForBondEvolution,
                    userText = inserted.text,
                    nowMs = inserted.timestampMs
                )
            }
            runCatching {
                AffectiveNeuroEngine.onUserTurnObservedSync(
                    context = contextForBondEvolution,
                    userText = inserted.text,
                    nowMillis = inserted.timestampMs
                )
            }
            runCatching {
                EmotionalImprintExtractor.extractAndPersistIfHighImpact(
                    context = contextForBondEvolution,
                    rawUserText = inserted.text,
                    nowMillis = inserted.timestampMs
                )
            }
        }
        return inserted
    }

    /**
     * Mandatory Write-Before-Handoff helper called immediately after proactive speech commits
     * and BEFORE opening the 10s Live Voice listen window.
     */
    suspend fun recordProactiveHandoffTurn(
        checkInId: String,
        spokenText: String,
        vibeTag: String? = null,
        timestampMs: Long = nowMs()
    ): UnifiedDialogueTurn? {
        val stableId = if (checkInId.isNotBlank()) "proactive_$checkInId" else "proactive_${UUID.randomUUID().toString().take(10)}"
        return recordTurn(
            surface = UnifiedDialogueSurface.PROACTIVE,
            role = UnifiedDialogueRole.JARVIS,
            rawText = spokenText,
            turnId = stableId,
            timestampMs = timestampMs,
            vibeTag = vibeTag
        )
    }

    fun getRecentTurns(limit: Int = MAX_TURNS): List<UnifiedDialogueTurn> {
        synchronized(syncLock) {
            val safeLimit = limit.coerceIn(1, MAX_TURNS)
            if (turns.size <= safeLimit) return turns.toList()
            return turns.toList().takeLast(safeLimit)
        }
    }

    fun getLatestTurn(): UnifiedDialogueTurn? {
        synchronized(syncLock) {
            return turns.lastOrNull()
        }
    }

    fun getLatestProactiveTurn(): UnifiedDialogueTurn? {
        synchronized(syncLock) {
            return turns.lastOrNull {
                it.surface == UnifiedDialogueSurface.PROACTIVE && it.role == UnifiedDialogueRole.JARVIS
            }
        }
    }

    fun isEligibleForNaturalResume(nowMs: Long = this.nowMs()): Boolean {
        val latest = getLatestTurn() ?: return false
        val ageMs = nowMs - latest.timestampMs
        return ageMs in 0L..NATURAL_RESUME_WINDOW_MS
    }

    /**
     * Formats the rolling shared conversation memory into `<recent_unified_dialogue>` within
     * ~600 chars / last 8-10 turns so every surface shares exact context without token bloat.
     */
    fun formatRecentUnifiedDialogueBlock(
        maxTurns: Int = DEFAULT_PROMPT_TURNS,
        maxChars: Int = DEFAULT_PROMPT_CHAR_BUDGET
    ): String {
        val snapshot = getRecentTurns(maxTurns.coerceIn(1, MAX_TURNS))
        if (snapshot.isEmpty()) return ""

        val selectedLines = ArrayDeque<String>()
        var charCount = 0
        for (i in snapshot.lastIndex downTo 0) {
            val turn = snapshot[i]
            val speaker = if (turn.role == UnifiedDialogueRole.USER) "User" else "JARVIS"
            val snippet = DirectedSpeechGate.stripControlTags(turn.text).take(110)
            val line = "- [${turn.surface.wireValue}] $speaker: $snippet"
            val addedChars = line.length + 1
            if (selectedLines.isNotEmpty() && charCount + addedChars > maxChars) {
                break
            }
            selectedLines.addFirst(line)
            charCount += addedChars
        }
        if (selectedLines.isEmpty()) return ""

        return buildString {
            appendLine("<recent_unified_dialogue>")
            selectedLines.forEach { appendLine(it) }
            append("</recent_unified_dialogue>")
        }
    }

    /**
     * Formats the immediately preceding proactive spoken line into `<immediate_prior_turn>`
     * for passive injection during `PROACTIVE_CONTINUATION` silent handoff.
     */
    fun formatImmediatePriorTurnBlock(overrideTurn: UnifiedDialogueTurn? = null): String {
        val turn = overrideTurn ?: getLatestProactiveTurn() ?: getLatestTurn() ?: return ""
        val cleanText = DirectedSpeechGate.stripControlTags(turn.text).trim().take(220)
        if (cleanText.isEmpty()) return ""
        val vibeMeta = turn.vibeTag?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return buildString {
            appendLine("<immediate_prior_turn>")
            appendLine("You JUST spoke this line moments ago via ${turn.surface.wireValue}$vibeMeta:")
            appendLine("\"$cleanText\"")
            appendLine("DO NOT repeat this line. DO NOT greet the user again. Stay 100% silent until the user responds, then continue naturally from this exact thread.")
            append("</immediate_prior_turn>")
        }
    }

    private fun recordTurnInternalLocked(
        surface: UnifiedDialogueSurface,
        role: UnifiedDialogueRole,
        rawText: String,
        turnId: String,
        timestampMs: Long,
        vibeTag: String?
    ): UnifiedDialogueTurn? {
        val cleanText = DirectedSpeechGate.stripControlTags(rawText).trim().take(320)
        if (cleanText.isEmpty()) return null
        val cleanId = turnId.trim().ifEmpty { "turn_${UUID.randomUUID().toString().take(12)}" }

        synchronized(syncLock) {
            if (cleanId in seenTurnIds) {
                return null
            }
            val item = UnifiedDialogueTurn(
                turnId = cleanId,
                surface = surface,
                role = role,
                text = cleanText,
                timestampMs = timestampMs,
                vibeTag = vibeTag?.trim()?.takeIf { it.isNotEmpty() }
            )
            if (turns.size >= MAX_TURNS) {
                val evicted = turns.removeFirst()
                seenTurnIds.remove(evicted.turnId)
            }
            turns.addLast(item)
            seenTurnIds.add(cleanId)
            _recentTurnsFlow.value = turns.toList()
            return item
        }
    }

    /**
     * Purges any recorded cross-surface turns matching a deleted memory fact so erased facts
     * cannot linger inside `<recent_unified_dialogue>` or `<immediate_prior_turn>`.
     */
    fun purgeTurnsMatchingFact(fact: String): Int {
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        if (normFact.length < 6) return 0
        val snippet = normFact.take(28)
        synchronized(syncLock) {
            val iterator = turns.iterator()
            var removed = 0
            while (iterator.hasNext()) {
                val item = iterator.next()
                val normTurn = MemoryTopicHasher.normalizeFactKey(item.text)
                if (normTurn == normFact || normTurn.contains(snippet) || normFact.contains(normTurn.take(28).ifEmpty { "\u0000" })) {
                    iterator.remove()
                    seenTurnIds.remove(item.turnId)
                    removed++
                }
            }
            if (removed > 0) {
                _recentTurnsFlow.value = turns.toList()
            }
            return removed
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(syncLock) {
            turns.clear()
            seenTurnIds.clear()
            _recentTurnsFlow.value = emptyList()
        }
    }
}
