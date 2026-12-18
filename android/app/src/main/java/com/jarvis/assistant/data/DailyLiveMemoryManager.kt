package com.jarvis.assistant.data

import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Dual-Mode Rolling Context Compactor, Cross-Day Long-Term Fact Extractor,
 * Midnight Rollover Manager, Mutex-Serialized Voice-Forget Engine, and
 * Strict <= 2,600-char Live Memory Context Packer.
 */
class DailyLiveMemoryManager(
    private val vault: JarvisVaultDatabase,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
    private val llmCompactorOverride: (suspend (prompt: String) -> JSONObject?)? = null
) {
    private val compactionMutex = Mutex()
    private val memoryMutationSeq = AtomicLong(0L)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    data class CompactionOutcome(
        val performed: Boolean,
        val usedLlm: Boolean,
        val discardedDueToForget: Boolean,
        val state: DailyMemoryState?
    )

    data class ForgetOutcome(
        val removedTurns: Int,
        val deactivatedFacts: Int,
        val epochMs: Long
    )

    /**
     * Soft-deletes the latest turns or matching memory topic from the active day's
     * Daily Live Hub and deactivates matching Long-Term Facts under the SAME
     * `compactionMutex` lock as rolling compaction, invalidating any older in-flight
     * compaction result so erased turns are never resurrected.
     */
    suspend fun forgetRecentLiveMemory(
        dayKey: String,
        lastTurnCount: Int = 2,
        query: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): ForgetOutcome = compactionMutex.withLock {
        val nextSeq = memoryMutationSeq.incrementAndGet()

        val removed = vault.softDeleteRecentHubTurnsAndMarkDirty(
            dayKey = dayKey,
            lastTurnCount = lastTurnCount.coerceIn(1, 6),
            query = query
        )
        val deactivated = if (query.isNotBlank()) {
            vault.deactivateLongTermFactByQuery(query)
        } else {
            0
        }
        ForgetOutcome(
            removedTurns = removed,
            deactivatedFacts = deactivated,
            epochMs = nextSeq
        )
    }

    /**
     * Checks un-rolled-over past hubs and atomically carries forward up to 3 unresolved
     * open loops and durable facts into `todayDayKey` + `long_term_memory_facts`.
     * Never splits an active session currently open in `activeSegmentDayKey`.
     */
    suspend fun performMidnightRolloverIfNeeded(
        todayDayKey: String = JarvisVaultDatabase.formatDayKey(),
        activeSegmentDayKey: String? = null
    ): Int = compactionMutex.withLock {
        val pendingHubs = vault.getUnrolledPreviousHubs(todayDayKey)
        if (pendingHubs.isEmpty()) return@withLock 0
        memoryMutationSeq.incrementAndGet()

        var rolledCount = 0
        val nowMs = System.currentTimeMillis()
        for (prevHub in pendingHubs) {
            // Active-call guard: never roll over or fragment a session actively running across midnight
            if (!activeSegmentDayKey.isNullOrBlank() && prevHub.dayKey == activeSegmentDayKey) {
                continue
            }
            val prevState = vault.getDailyMemoryState(prevHub.dayKey)
            val unresolvedLoops = prevState?.openLoops
                .orEmpty()
                .map { sanitizeForPrompt(it, 140) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_CARRIED_OPEN_LOOPS)

            for (loop in unresolvedLoops) {
                vault.upsertLongTermFact(
                    content = loop,
                    category = LongTermFactCategory.OPEN_LOOP,
                    confidence = 0.85f,
                    sourceDayKey = prevHub.dayKey
                )
            }
            val bullets = prevState?.summaryBullets
                .orEmpty()
                .map { sanitizeForPrompt(it, 150) }
                .filter { it.isNotEmpty() }
                .takeLast(2)
            for (bullet in bullets) {
                if (looksDurableFact(bullet)) {
                    vault.upsertLongTermFact(
                        content = bullet,
                        category = LongTermFactCategory.FACT,
                        confidence = 0.82f,
                        sourceDayKey = prevHub.dayKey
                    )
                }
            }

            if (unresolvedLoops.isNotEmpty()) {
                val existingToday = vault.getDailyMemoryState(todayDayKey)
                    ?: DailyMemoryState(dayKey = todayDayKey, updatedAtMs = nowMs)
                val mergedTodayLoops = (existingToday.openLoops + unresolvedLoops)
                    .map { sanitizeForPrompt(it, 140) }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .takeLast(MAX_OPEN_LOOPS)
                vault.saveDailyMemoryState(
                    existingToday.copy(
                        openLoops = mergedTodayLoops,
                        updatedAtMs = nowMs
                    )
                )
            }

            vault.markHubRolledOver(prevHub.dayKey)
            rolledCount++
        }
        rolledCount
    }

    /**
     * Compacts finalized turns in `dayKey` into `daily_memory_state` + `long_term_memory_facts`
     * using lightweight Gemini JSON compaction when online & API-configured, with instant
     * deterministic local heuristic fallback offline or on error.
     */
    suspend fun compactDayMemory(
        dayKey: String,
        apiKey: String = "",
        isOnline: Boolean = false,
        force: Boolean = false
    ): CompactionOutcome = withContext(Dispatchers.IO) {
        data class CompactionSnapshot(
            val hubSessionId: String,
            val currentState: DailyMemoryState,
            val recentTurns: List<ChatMessageItem>,
            val snapshotSeq: Long
        )

        val snapshot: CompactionSnapshot? = compactionMutex.withLock {
            val hub = vault.getDailyLiveHub(dayKey) ?: return@withLock null
            val state = vault.getDailyMemoryState(dayKey)
                ?: DailyMemoryState(dayKey = dayKey, updatedAtMs = System.currentTimeMillis())
            if (!force && state.turnsSinceCompaction < COMPACT_EVERY_ASSISTANT_TURNS && !state.isDirty) {
                return@withLock null
            }
            val msgs = vault.queryMessagesForSession(hub.hubSessionId, limit = 120)
            val hasWork = msgs.isNotEmpty() || state.isDirty || state.summaryBullets.isNotEmpty()
            if (!hasWork) return@withLock null
            CompactionSnapshot(
                hubSessionId = hub.hubSessionId,
                currentState = state,
                recentTurns = msgs.takeLast(14),
                snapshotSeq = memoryMutationSeq.get()
            )
        }

        if (snapshot == null) {
            return@withContext CompactionOutcome(
                performed = false,
                usedLlm = false,
                discardedDueToForget = false,
                state = vault.getDailyMemoryState(dayKey)
            )
        }

        var usedLlm = false
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val canCallLlm = llmCompactorOverride != null ||
            (isOnline && JarvisSettings.isValidGeminiApiKeyFormat(cleanKey))

        val llmJson = if (canCallLlm && snapshot.recentTurns.isNotEmpty()) {
            val prompt = buildCompactionPrompt(snapshot.currentState, snapshot.recentTurns)
            runCatching {
                llmCompactorOverride?.invoke(prompt) ?: callGeminiFlashCompactor(cleanKey, prompt)
            }.getOrNull()
        } else {
            null
        }

        val computed = if (llmJson != null) {
            usedLlm = true
            parseLlmCompactionResult(snapshot.currentState, snapshot.recentTurns, llmJson)
        } else {
            buildHeuristicCompaction(snapshot.currentState, snapshot.recentTurns)
        }

        compactionMutex.withLock {
            if (memoryMutationSeq.get() != snapshot.snapshotSeq) {
                return@withLock CompactionOutcome(
                    performed = false,
                    usedLlm = usedLlm,
                    discardedDueToForget = true,
                    state = vault.getDailyMemoryState(dayKey)
                )
            }
            val savedState = vault.saveDailyMemoryState(
                computed.state.copy(
                    turnsSinceCompaction = 0,
                    compactedTurnCount = maxOf(
                        snapshot.currentState.compactedTurnCount,
                        snapshot.recentTurns.size
                    ),
                    updatedAtMs = System.currentTimeMillis(),
                    isDirty = false
                )
            )
            computed.extractedFacts.take(4).forEach { (category, content, confidence) ->
                val cleanFact = sanitizeForPrompt(content, 160)
                if (cleanFact.isNotEmpty()) {
                    vault.upsertLongTermFact(
                        content = cleanFact,
                        category = category,
                        confidence = confidence,
                        sourceDayKey = dayKey
                    )
                }
            }
            CompactionOutcome(
                performed = true,
                usedLlm = usedLlm,
                discardedDueToForget = false,
                state = savedState
            )
        }
    }

    /**
     * Packs Tier 1–3 memory & recent verbatim turns strictly within `<= 2,600` chars
     * (~650 tokens) for Gemini Live `systemInstruction`, stripping all control characters
     * and null bytes and preserving highest-priority context first.
     */
    fun buildBudgetedMemoryBlock(
        dayKey: String,
        activeMode: LiveHubMode,
        awayDeltaSummary: String = "",
        maxChars: Int = MAX_LIVE_MEMORY_BLOCK_CHARS
    ): String {
        val safeMax = maxChars.coerceIn(400, MAX_LIVE_MEMORY_BLOCK_CHARS)
        val hub = vault.getDailyLiveHub(dayKey)
        val memState = vault.getDailyMemoryState(dayKey)
        val recentTurns = hub?.let {
            vault.queryMessagesForSession(it.hubSessionId, limit = 40)
                .filter { msg -> msg.text.isNotBlank() }
                .takeLast(10)
        }.orEmpty()
        val facts = vault.queryActiveLongTermFacts(limit = 8)

        val openLoops = memState?.openLoops.orEmpty()
            .map { sanitizeForPrompt(it, 130) }
            .filter { it.isNotEmpty() }
            .take(MAX_OPEN_LOOPS)
        val visualNotes = memState?.visualNotes.orEmpty()
            .map { sanitizeForPrompt(it, 130) }
            .filter { it.isNotEmpty() }
            .take(MAX_VISUAL_NOTES)
        val summaryBullets = memState?.summaryBullets.orEmpty()
            .map { sanitizeForPrompt(it, 140) }
            .filter { it.isNotEmpty() }
            .take(MAX_SUMMARY_BULLETS)
        val closingContext = sanitizeForPrompt(memState?.lastClosingContext.orEmpty(), 160)
        val cleanAwayDelta = sanitizeForPrompt(awayDeltaSummary, 220)

        // Priority 1: Return Awareness Header + Away Delta + Active Open Loops
        val sb = StringBuilder()
        sb.append("[LIVE_MEMORY_CONTEXT | day=").append(sanitizeForPrompt(dayKey, 16))
            .append(" | mode=").append(activeMode.wireValue).append("]\n")
        if (cleanAwayDelta.isNotEmpty()) {
            sb.append("Away Update: ").append(cleanAwayDelta).append('\n')
        }
        if (closingContext.isNotEmpty()) {
            sb.append("Last Thread Note: ").append(closingContext).append('\n')
        }
        if (openLoops.isNotEmpty()) {
            sb.append("Open Loops:\n")
            for (loop in openLoops) {
                val line = "- $loop\n"
                if (sb.length + line.length <= safeMax) sb.append(line)
            }
        }

        // Priority 2: Visual Notes (Camera / Screen segments)
        if (visualNotes.isNotEmpty() && sb.length + 20 <= safeMax) {
            val header = "Visual Notes:\n"
            if (sb.length + header.length <= safeMax) {
                sb.append(header)
                for (note in visualNotes) {
                    val line = "- $note\n"
                    if (sb.length + line.length <= safeMax) sb.append(line)
                }
            }
        }

        // Reserve space for Tier 4? Actually Priority 3 is Recent 8-10 Verbatim Turns (trim oldest first)
        // Priority 4 is Daily Summary Bullets + Top Long-Term Facts.
        // We compute Priority 3 first, keeping at least newest turns, and only leave room for Priority 4 if space permits.
        val formattedTurns = recentTurns.map { msg ->
            val speaker = if (msg.role == "user") "User" else "JARVIS"
            val snippet = sanitizeForPrompt(msg.text, 220)
            "- $speaker: $snippet\n"
        }.filter { it.length > 6 }

        // First measure Tier 4 compact summary + facts to see if both fit, otherwise keep newest verbatim turns first
        val tier4Section = StringBuilder().apply {
            if (summaryBullets.isNotEmpty()) {
                append("Today Summary:\n")
                summaryBullets.takeLast(6).forEach { append("- ").append(it).append('\n') }
            }
            if (facts.isNotEmpty()) {
                append("Durable Facts:\n")
                facts.take(5).forEach {
                    append("- [").append(it.category.wireValue).append("] ")
                        .append(sanitizeForPrompt(it.content, 120)).append('\n')
                }
            }
        }.toString()

        val turnHeader = "Recent Turns:\n"
        val remainingAfterP1P2 = safeMax - sb.length
        if (remainingAfterP1P2 > turnHeader.length + 32 && formattedTurns.isNotEmpty()) {
            // Reserve up to 45% of remaining budget (capped at 750 chars) for Tier 4 summary/facts ONLY if there's generous room;
            // newest verbatim turns always win Priority 3 over summary bullets.
            val reserveForTier4 = if (remainingAfterP1P2 > 900 && tier4Section.isNotEmpty()) {
                minOf(tier4Section.length, 650)
            } else {
                0
            }
            val turnBudget = (remainingAfterP1P2 - reserveForTier4 - turnHeader.length).coerceAtLeast(180)
            val chosenTurns = mutableListOf<String>()
            var usedByTurns = 0
            // Iterate from NEWEST to OLDEST so oldest turns are trimmed first!
            for (i in formattedTurns.indices.reversed()) {
                val line = formattedTurns[i]
                if (usedByTurns + line.length <= turnBudget) {
                    chosenTurns.add(0, line)
                    usedByTurns += line.length
                } else {
                    break
                }
            }
            if (chosenTurns.isNotEmpty() && sb.length + turnHeader.length + usedByTurns <= safeMax) {
                sb.append(turnHeader)
                chosenTurns.forEach { sb.append(it) }
            }
        }

        // Priority 4: Daily Summary Bullets & Long-Term Facts inside whatever budget remains
        if (summaryBullets.isNotEmpty() && sb.length + 24 < safeMax) {
            val h = "Today Summary:\n"
            if (sb.length + h.length < safeMax) {
                sb.append(h)
                for (b in summaryBullets.reversed()) {
                    val line = "- $b\n"
                    if (sb.length + line.length <= safeMax) sb.append(line)
                }
            }
        }
        if (facts.isNotEmpty() && sb.length + 24 < safeMax) {
            val h = "Durable Facts:\n"
            if (sb.length + h.length < safeMax) {
                sb.append(h)
                for (f in facts) {
                    val line = "- [${f.category.wireValue}] ${sanitizeForPrompt(f.content, 120)}\n"
                    if (sb.length + line.length <= safeMax) sb.append(line)
                }
            }
        }

        val finalRaw = sanitizeForPromptKeepNewlines(sb.toString())
        return if (finalRaw.length <= safeMax) finalRaw else finalRaw.take(safeMax)
    }

    private data class ParsedCompaction(
        val state: DailyMemoryState,
        val extractedFacts: List<Triple<LongTermFactCategory, String, Float>>
    )

    private fun buildCompactionPrompt(
        current: DailyMemoryState,
        recentTurns: List<ChatMessageItem>
    ): String {
        val currentJson = JSONObject().apply {
            put("summary_bullets", JSONArray(current.summaryBullets))
            put("open_loops", JSONArray(current.openLoops))
            put("visual_notes", JSONArray(current.visualNotes))
            put("last_closing_context", current.lastClosingContext)
        }
        val turnsText = recentTurns.joinToString("\n") { m ->
            val who = if (m.role == "user") "User" else "JARVIS"
            "$who: ${sanitizeForPrompt(m.text, 240)}"
        }
        return """
            Compress today's live assistant memory state for the user.
            Return STRICT JSON matching:
            {
              "summary_bullets": ["max 8 concise facts about today's discussion"],
              "open_loops": ["max 5 pending tasks/questions/follow-ups"],
              "last_closing_context": "1 concise sentence on where the conversation paused",
              "long_term_facts": [{"category":"PROJECT|PREFERENCE|PERSON|OPEN_LOOP|FACT","content":"concise durable fact","confidence":0.85}]
            }
            Existing state:
            $currentJson

            Recent turns:
            $turnsText
        """.trimIndent()
    }

    private fun callGeminiFlashCompactor(apiKey: String, prompt: String): JSONObject? {
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 512)
                    put("responseMimeType", "application/json")
                }
            )
        }
        val resolved = com.jarvis.assistant.voice.GeminiModelResolver
            .resolveBackgroundModels(null, apiKey)
        val queue = ArrayDeque(resolved)
        val attempted = mutableSetOf<String>()
        var refreshedAfter404 = false

        while (queue.isNotEmpty()) {
            val modelId = queue.removeFirst()
            val cleanModel = modelId.removePrefix("models/")
            if (!attempted.add(cleanModel)) continue
            val url = "${baseUrl.trimEnd('/')}/v1beta/models/$cleanModel:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val response = try {
                httpClient.newCall(req).execute()
            } catch (e: Exception) {
                runCatching {
                    android.util.Log.w("DailyLiveMemory", "Compaction request error on $cleanModel: ${e.message}")
                }
                continue
            }
            var hit404 = false
            response.use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    com.jarvis.assistant.voice.GeminiModelResolver.recordModelFailure(
                        lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                        modelId = cleanModel,
                        httpOrWsCode = resp.code,
                        detail = "Compaction HTTP ${resp.code}"
                    )
                    if (resp.code == 404) hit404 = true
                    runCatching {
                        android.util.Log.e(
                            "DailyLiveMemory",
                            "Compaction request failed on $cleanModel: HTTP ${resp.code}, body=${body.take(500)}"
                        )
                    }
                    return@use
                }
                com.jarvis.assistant.voice.GeminiModelResolver.recordModelSuccess(
                    lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                    modelId = cleanModel
                )
                val text = runCatching {
                    JSONObject(body)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        .orEmpty()
                }.getOrDefault("")
                val parsed = parseJsonObjectFromText(text)
                if (parsed != null) return parsed
            }
            if (hit404 && !refreshedAfter404 && baseUrl == "https://generativelanguage.googleapis.com") {
                refreshedAfter404 = true
                com.jarvis.assistant.voice.GeminiModelResolver
                    .refreshBackgroundModelsAfter404(null, apiKey, cleanModel)
                    .forEach { cand -> if (cand !in attempted) queue.addLast(cand) }
            }
        }
        return null
    }

    private fun parseLlmCompactionResult(
        current: DailyMemoryState,
        recentTurns: List<ChatMessageItem>,
        json: JSONObject
    ): ParsedCompaction {
        val bullets = jsonArrayToCleanList(json.optJSONArray("summary_bullets"), MAX_SUMMARY_BULLETS, 150)
            .ifEmpty { buildHeuristicCompaction(current, recentTurns).state.summaryBullets }
        val loops = jsonArrayToCleanList(json.optJSONArray("open_loops"), MAX_OPEN_LOOPS, 130)
        val closing = sanitizeForPrompt(
            json.optString("last_closing_context", ""),
            180
        ).ifEmpty {
            recentTurns.lastOrNull()?.text?.let { sanitizeForPrompt(it, 180) } ?: current.lastClosingContext
        }
        val factsArr = json.optJSONArray("long_term_facts")
        val extracted = buildList {
            if (factsArr != null) {
                for (i in 0 until factsArr.length()) {
                    val obj = factsArr.optJSONObject(i) ?: continue
                    val content = sanitizeForPrompt(obj.optString("content", ""), 160)
                    if (content.isNotEmpty()) {
                        val cat = LongTermFactCategory.fromWire(obj.optString("category", "FACT"))
                        val conf = obj.optDouble("confidence", 0.85).toFloat().coerceIn(0.1f, 1.0f)
                        add(Triple(cat, content, conf))
                    }
                }
            }
        }
        return ParsedCompaction(
            state = current.copy(
                summaryBullets = bullets,
                openLoops = loops,
                lastClosingContext = closing
            ),
            extractedFacts = extracted
        )
    }

    private fun buildHeuristicCompaction(
        current: DailyMemoryState,
        recentTurns: List<ChatMessageItem>
    ): ParsedCompaction {
        val bullets = current.summaryBullets.toMutableList()
        val loops = current.openLoops.toMutableList()
        val extracted = mutableListOf<Triple<LongTermFactCategory, String, Float>>()

        for (turn in recentTurns) {
            val clean = sanitizeForPrompt(turn.text, 140)
            if (clean.length < 4) continue
            if (turn.role == "user") {
                val summaryLine = "User asked/shared: $clean".take(140)
                if (bullets.none { it.equals(summaryLine, ignoreCase = true) }) {
                    bullets.add(summaryLine)
                }
                val lower = clean.lowercase(Locale.ROOT)
                if (looksLikeOpenLoop(lower) && loops.none { it.equals(clean, ignoreCase = true) }) {
                    loops.add(clean.take(125))
                }
                if (looksDurableFact(clean)) {
                    extracted.add(Triple(classifyFactCategory(lower), clean.take(150), 0.78f))
                }
            }
        }

        val lastAssistant = recentTurns.lastOrNull { it.role == "assistant" }?.text
        val lastClosing = sanitizeForPrompt(
            lastAssistant ?: recentTurns.lastOrNull()?.text ?: current.lastClosingContext,
            180
        )
        return ParsedCompaction(
            state = current.copy(
                summaryBullets = bullets.distinctBy { it.lowercase(Locale.ROOT) }.takeLast(MAX_SUMMARY_BULLETS),
                openLoops = loops.distinctBy { it.lowercase(Locale.ROOT) }.takeLast(MAX_OPEN_LOOPS),
                lastClosingContext = lastClosing
            ),
            extractedFacts = extracted.take(4)
        )
    }

    private fun looksLikeOpenLoop(lower: String): Boolean {
        return lower.contains("todo") ||
            lower.contains("pending") ||
            lower.contains("later") ||
            lower.contains("remind") ||
            lower.contains("baad mein") ||
            lower.contains("kal ") ||
            lower.contains("pore ") ||
            lower.contains("fix ") ||
            lower.contains("build ") ||
            lower.contains("check ") ||
            lower.endsWith("?")
    }

    private fun looksDurableFact(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("project") ||
            lower.contains("prefer") ||
            lower.contains("always") ||
            lower.contains("favorite") ||
            lower.contains("my ") ||
            lower.contains("mera ") ||
            lower.contains("amar ") ||
            lower.contains("name is") ||
            lower.contains("meeting") ||
            lower.contains("deadline")
    }

    private fun classifyFactCategory(lower: String): LongTermFactCategory {
        return when {
            lower.contains("project") || lower.contains("app") || lower.contains("repo") || lower.contains("build") ->
                LongTermFactCategory.PROJECT
            lower.contains("prefer") || lower.contains("always") || lower.contains("like") || lower.contains("favorite") ->
                LongTermFactCategory.PREFERENCE
            lower.contains("bhai") || lower.contains("sir") || lower.contains("friend") || lower.contains("mom") || lower.contains("dad") ->
                LongTermFactCategory.PERSON
            looksLikeOpenLoop(lower) -> LongTermFactCategory.OPEN_LOOP
            else -> LongTermFactCategory.FACT
        }
    }

    private fun jsonArrayToCleanList(arr: JSONArray?, maxItems: Int, maxItemLen: Int): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val clean = sanitizeForPrompt(arr.optString(i, ""), maxItemLen)
            if (clean.isNotEmpty() && out.none { it.equals(clean, ignoreCase = true) }) {
                out.add(clean)
            }
            if (out.size >= maxItems) break
        }
        return out
    }

    private fun parseJsonObjectFromText(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val cleaned = trimmed
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val direct = runCatching { JSONObject(cleaned) }.getOrNull()
        if (direct != null) return direct
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
        }
        return null
    }

    companion object {
        const val MAX_LIVE_MEMORY_BLOCK_CHARS = 2_600
        const val COMPACT_EVERY_ASSISTANT_TURNS = 6
        const val MAX_SUMMARY_BULLETS = 8
        const val MAX_OPEN_LOOPS = 5
        const val MAX_VISUAL_NOTES = 5
        const val MAX_CARRIED_OPEN_LOOPS = 3

        private val CONTROL_CHARS_SINGLE_LINE = Regex("[\\u0000-\\u001F\\u007F]")
        private val CONTROL_CHARS_KEEP_NL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

        fun sanitizeForPrompt(raw: String, maxLen: Int = 240): String {
            if (raw.isEmpty()) return ""
            return raw
                .replace(CONTROL_CHARS_SINGLE_LINE, " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(maxLen)
        }

        fun sanitizeForPromptKeepNewlines(raw: String): String {
            if (raw.isEmpty()) return ""
            return raw
                .replace(CONTROL_CHARS_KEEP_NL, "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
        }
    }
}
