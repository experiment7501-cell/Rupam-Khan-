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
    private val evictedPendingBuffer = ArrayDeque<UnifiedDialogueTurn>(64)

    @Volatile
    private var lastEvictedTurn: UnifiedDialogueTurn? = null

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
        if (inserted != null && contextForBondEvolution != null) {
            flushEvictedTurnsAndRollupIfDue(contextForBondEvolution, inserted.timestampMs)
            persistToDisk(contextForBondEvolution)
        }
        if (inserted != null && role == UnifiedDialogueRole.USER && contextForBondEvolution != null) {
            runV3AndV45PostTurnHooks(contextForBondEvolution, inserted.text, inserted.timestampMs)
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
        if (inserted != null && contextForBondEvolution != null) {
            flushEvictedTurnsAndRollupIfDue(contextForBondEvolution, inserted.timestampMs)
            persistToDisk(contextForBondEvolution)
        }
        if (inserted != null && role == UnifiedDialogueRole.USER && contextForBondEvolution != null) {
            runV3AndV45PostTurnHooks(contextForBondEvolution, inserted.text, inserted.timestampMs)
        }
        return inserted
    }

    private fun runV3AndV45PostTurnHooks(context: Context, userText: String, timestampMs: Long) {
        val appCtx = context.applicationContext
        runCatching {
            BondEscalationEngine.onUserTurnObserved(
                context = appCtx,
                userText = userText,
                nowMs = timestampMs
            )
        }
        runCatching {
            AffectiveNeuroEngine.onUserTurnObservedSync(
                context = appCtx,
                userText = userText,
                nowMillis = timestampMs
            )
        }
        runCatching {
            EmotionalImprintExtractor.extractAndPersistIfHighImpact(
                context = appCtx,
                rawUserText = userText,
                nowMillis = timestampMs
            )
        }
        // V4.5 Hyper-Realism post-turn zero-token intelligence hooks
        runCatching {
            val db = com.jarvis.assistant.autoreply.JarvisAutonomousDatabase.getInstance(appCtx)
            val bondStage = BondEscalationEngine.getCurrentState(appCtx).highestUnlockedStage
            val affective = AffectiveNeuroEngine.currentState
            val imprints = db.getTopEmotionalImprintsForPrompt(timestampMs, limit = 2)
            val arcs = db.getActiveStoryArcs(timestampMs, ActiveStoryArcRecord.MAX_ACTIVE_ARCS)

            val subtext = SubtextContradictionEngine.evaluate(
                userText = userText,
                acousticSnapshot = LocalAcousticMoodSensor.currentSnapshot,
                typingSnapshot = TypingRhythmSensor.getLastSubmittedSnapshot(),
                emotionalImprints = imprints,
                activeStoryArcs = arcs,
                nowMs = timestampMs
            )
            val empathy = EmpathyListeningLock.evaluate(
                userText = userText,
                dominantDrive = affective.dominantDrive,
                subtext = subtext,
                typingCue = TypingRhythmSensor.getLastSubmittedSnapshot().cue,
                acousticMood = LocalAcousticMoodSensor.currentSnapshot.mood,
                nowMs = timestampMs
            )
            SlangAndLoreEngine.observeUserUtteranceForSlang(db, userText, timestampMs)
            SlangAndLoreEngine.observeMomentForLoreVault(
                db = db,
                userText = userText,
                valenceSpikeDetected = affective.valence >= 80f,
                nowMs = timestampMs
            )
            StoryArcAndRhythmEngine.observeTurnForStoryArc(db, userText, timestampMs)
            StoryArcAndRhythmEngine.recordEnergySample(db, userText, affective.arousal, timestampMs)
            FriendlyBetsEngine.observeTurnForBetLifecycle(
                db = db,
                userText = userText,
                bondStage = bondStage,
                dominantDrive = affective.dominantDrive,
                antiFixItMode = empathy.antiFixItMode,
                socialShieldActive = SocialContextShield.isActive(timestampMs),
                nowMs = timestampMs
            )
            MutualGrowthEngine.observeTurnForMutualGrowth(db, userText, bondStage, timestampMs)

            // Arm/clear calm sanctuary aura when genuine stress/exhaustion is active
            val distressed = empathy.antiFixItMode ||
                affective.dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
                LocalAcousticMoodSensor.currentSnapshot.mood == AcousticMoodFlag.EXHAUSTED ||
                LocalAcousticMoodSensor.currentSnapshot.mood == AcousticMoodFlag.STRESSED
            AmbientVibeOrchestrator.activateCalmSanctuaryForStress(distressed)
        }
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

    /**
     * Records JARVIS's word-boundary truncated spoken prefix with `[interrupted]` marker when
     * adaptive barge-in stops playback mid-reply, keeping conversation memory accurate.
     */
    suspend fun recordInterruptedAssistantTurn(
        surface: UnifiedDialogueSurface,
        fullGeneratedText: String,
        playedFraction: Float,
        turnId: String = "interrupted_${UUID.randomUUID().toString().take(10)}",
        timestampMs: Long = nowMs(),
        contextForBondEvolution: Context? = null
    ): UnifiedDialogueTurn? {
        val progress = com.jarvis.assistant.voice.AdaptiveBargeInDetector.buildInterruptedProgress(
            fullTranscript = fullGeneratedText,
            playedFraction = playedFraction
        )
        val cleanPrefix = progress.spokenPrefix.trim()
        if (cleanPrefix.isEmpty()) return null
        val tagged = if (progress.wasTruncatedMidReply) {
            "$cleanPrefix [interrupted]"
        } else {
            cleanPrefix
        }
        return recordTurn(
            surface = surface,
            role = UnifiedDialogueRole.JARVIS,
            rawText = tagged,
            turnId = turnId,
            timestampMs = timestampMs,
            vibeTag = if (progress.wasTruncatedMidReply) "interrupted" else null,
            contextForBondEvolution = contextForBondEvolution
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
                lastEvictedTurn = evicted
                if (evicted.surface == UnifiedDialogueSurface.LIVE_VOICE ||
                    evicted.surface == UnifiedDialogueSurface.TEXT_CHAT
                ) {
                    if (evictedPendingBuffer.size >= 64) evictedPendingBuffer.removeFirst()
                    evictedPendingBuffer.addLast(evicted)
                }
            }
            turns.addLast(item)
            seenTurnIds.add(cleanId)
            _recentTurnsFlow.value = turns.toList()
            return item
        }
    }

    /**
     * Flushes any evicted Live Voice / Text Chat turns into the durable SQLite v23 queue
     * and triggers a batched Friendship Chapter rollup when due (every 12 turns or session close).
     */
    @JvmOverloads
    fun flushEvictedTurnsAndRollupIfDue(
        context: Context,
        nowMs: Long = this.nowMs(),
        forceOnSessionClose: Boolean = false
    ) {
        val batch = synchronized(syncLock) {
            if (evictedPendingBuffer.isEmpty()) emptyList()
            else {
                val out = evictedPendingBuffer.toList()
                evictedPendingBuffer.clear()
                out
            }
        }
        if (batch.isEmpty() && !forceOnSessionClose) return
        runCatching {
            val db = com.jarvis.assistant.autoreply.JarvisAutonomousDatabase.getInstance(context.applicationContext)
            batch.forEach { db.enqueueDurableEvictedTurn(it) }
            FriendshipChaptersEngine.rollupEvictedTurnsIfDue(
                context = context.applicationContext,
                forceOnSessionClose = forceOnSessionClose,
                nowMs = nowMs
            )
        }.onFailure {
            // Re-queue into memory buffer if SQLite wasn't ready so evicted turns are never lost
            if (batch.isNotEmpty()) {
                synchronized(syncLock) {
                    batch.asReversed().forEach {
                        if (evictedPendingBuffer.size < 64) evictedPendingBuffer.addFirst(it)
                    }
                }
            }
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

    private const val PREFS_NAME = "jarvis_v45_persistence_prefs"
    private const val KEY_UNIFIED_TURNS_JSON = "unified_dialogue_turns_json_v1"

    fun persistToDisk(context: Context) {
        val snapshot = getRecentTurns(MAX_TURNS)
        runCatching {
            val arr = org.json.JSONArray()
            for (t in snapshot) {
                arr.put(
                    org.json.JSONObject().apply {
                        put("turnId", t.turnId)
                        put("surface", t.surface.wireValue)
                        put("role", t.role.wireValue)
                        put("text", t.text)
                        put("timestampMs", t.timestampMs)
                        if (t.vibeTag != null) put("vibeTag", t.vibeTag)
                    }
                )
            }
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_UNIFIED_TURNS_JSON, arr.toString())
                .apply()
        }
    }

    /**
     * Rehydrates the rolling cross-surface dialogue memory after Android process death.
     */
    fun hydrateFromDisk(context: Context): List<UnifiedDialogueTurn> {
        val raw = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_UNIFIED_TURNS_JSON, null)
        }.getOrNull() ?: return getRecentTurns(MAX_TURNS)

        val restored = mutableListOf<UnifiedDialogueTurn>()
        runCatching {
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val turnId = obj.optString("turnId").trim()
                val text = obj.optString("text").trim()
                if (turnId.isEmpty() || text.isEmpty()) continue
                val surface = UnifiedDialogueSurface.entries.firstOrNull {
                    it.wireValue == obj.optString("surface")
                } ?: UnifiedDialogueSurface.TEXT_CHAT
                val role = UnifiedDialogueRole.entries.firstOrNull {
                    it.wireValue == obj.optString("role")
                } ?: UnifiedDialogueRole.USER
                val ts = obj.optLong("timestampMs", 0L)
                val vibe = obj.optString("vibeTag", "").takeIf { it.isNotBlank() }
                restored.add(
                    UnifiedDialogueTurn(
                        turnId = turnId,
                        surface = surface,
                        role = role,
                        text = text,
                        timestampMs = ts,
                        vibeTag = vibe
                    )
                )
            }
        }
        if (restored.isEmpty()) {
            flushEvictedTurnsAndRollupIfDue(context)
            return getRecentTurns(MAX_TURNS)
        }

        synchronized(syncLock) {
            turns.clear()
            seenTurnIds.clear()
            restored.takeLast(MAX_TURNS).forEach { item ->
                if (seenTurnIds.add(item.turnId)) {
                    turns.addLast(item)
                }
            }
            _recentTurnsFlow.value = turns.toList()
        }
        // Drain any persisted evicted turns surviving across restart/process kill
        flushEvictedTurnsAndRollupIfDue(context)
        return getRecentTurns(MAX_TURNS)
    }

    fun clearForTesting(context: Context? = null) {
        clockOverrideForTesting = null
        synchronized(syncLock) {
            turns.clear()
            seenTurnIds.clear()
            evictedPendingBuffer.clear()
            lastEvictedTurn = null
            _recentTurnsFlow.value = emptyList()
        }
        context?.let {
            runCatching {
                it.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_UNIFIED_TURNS_JSON)
                    .apply()
            }
        }
    }
}
