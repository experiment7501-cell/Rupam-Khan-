package com.jarvis.assistant.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Local-first session title generator, chronological history bucketer, and optional
 * non-blocking Gemini Flash Lite title refiner.
 *
 * Guarantees:
 * - Instant offline title available on the first message (zero network latency).
 * - Optional online refinement logs diagnostic warnings on failure without ever
 *   throwing or blocking chat streaming.
 * - Deterministic chronological grouping: Pinned -> Today -> Yesterday -> Previous 7 Days -> Older.
 */
object SessionTitleGenerator {

    private const val MAX_TITLE_CHARS = 52
    private const val MAX_PREVIEW_CHARS = 140
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val titleHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
            .build()
    }

    private val leadingFillerRegex = Regex(
        pattern = "^(?:hey|hi|hello|yo|ok|okay|please|pls|jarvis|bro|bhai|dada|can you|could you|would you|tell me|help me)\\b[\\s,.:;!?-]*",
        option = RegexOption.IGNORE_CASE
    )
    private val markdownNoiseRegex = Regex("[`*_#>~\\[\\]]+")
    private val urlRegex = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val whitespaceRegex = Regex("\\s+")

    /**
     * Generates an instant, readable local fallback title from the first meaningful
     * 5-6 words of the initial user prompt.
     */
    fun buildLocalFallbackTitle(
        rawText: String,
        mode: ChatSessionMode = ChatSessionMode.CHAT,
        hasImage: Boolean = false
    ): String {
        val cleaned = sanitizeRawText(rawText)
        if (cleaned.isBlank()) {
            return when {
                hasImage -> "Photo Analysis"
                mode == ChatSessionMode.LIVE_VISION -> "Live Camera Session"
                mode == ChatSessionMode.LIVE_CALL -> "Live Voice Session"
                mode == ChatSessionMode.VOICE -> "Voice Conversation"
                else -> "New Conversation"
            }
        }

        var trimmed = cleaned
        repeat(2) {
            val stripped = leadingFillerRegex.replace(trimmed, "").trim()
            if (stripped.length >= 4) {
                trimmed = stripped
            }
        }

        val words = trimmed
            .split(whitespaceRegex)
            .map { it.trim(',', '.', '!', '?', ';', ':', '"', '\'', '(', ')') }
            .filter { it.isNotBlank() }

        if (words.isEmpty()) {
            return if (hasImage) "Photo Analysis" else "New Conversation"
        }

        val maxWords = if (words.size >= 6 && words.take(6).joinToString(" ").length <= 42) 6 else 5
        val joined = words.take(maxWords).joinToString(" ")
        return normalizeTitleCandidate(joined).ifBlank {
            if (hasImage) "Photo Analysis" else "New Conversation"
        }
    }

    /**
     * Produces a crisp single-line snippet for history drawer cards and Home Hub preview.
     */
    fun sanitizePreviewSnippet(rawText: String): String {
        val cleaned = sanitizeRawText(rawText)
        if (cleaned.length <= MAX_PREVIEW_CHARS) return cleaned
        return cleaned.take(MAX_PREVIEW_CHARS - 1).trimEnd() + "…"
    }

    /**
     * Optionally refines an auto-generated title into a crisp 3-5 word summary via
     * Gemini 4 Hydrogen (with automatic fallback). Returns null on offline, invalid key, or any failure.
     */
    suspend fun refineTitleWithGemini(
        apiKey: String,
        userMessage: String,
        assistantReply: String,
        httpClient: OkHttpClient = titleHttpClient
    ): String? = withContext(Dispatchers.IO) {
        // Local-only background policy: keep fast deterministic local titles and burn zero API quota.
        return@withContext null
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) return@withContext null

        val userSnippet = sanitizeRawText(userMessage).take(260)
        val assistantSnippet = sanitizeRawText(assistantReply).take(260)
        if (userSnippet.isBlank() && assistantSnippet.isBlank()) return@withContext null

        val prompt = buildString {
            appendLine("Summarize this conversation into a crisp 3 to 5 word title.")
            appendLine("Rules: Plain text only. No quotes, no markdown, no emojis, no trailing period. Match the user's language (English, Hinglish, or Benglish).")
            if (userSnippet.isNotBlank()) appendLine("User: $userSnippet")
            if (assistantSnippet.isNotBlank()) appendLine("Assistant: $assistantSnippet")
            append("Title:")
        }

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
                    put("maxOutputTokens", 24)
                }
            )
        }

        val queue = ArrayDeque(
            com.jarvis.assistant.voice.GeminiModelResolver
                .resolveBackgroundModels(null, cleanKey)
        )
        val attempted = mutableSetOf<String>()
        var refreshedAfter404 = false

        while (queue.isNotEmpty()) {
            val modelId = queue.removeFirst()
            if (!attempted.add(modelId)) continue
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            var hit404 = false
            val refined = try {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        com.jarvis.assistant.voice.GeminiModelResolver.recordModelFailure(
                            lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                            modelId = modelId,
                            httpOrWsCode = resp.code,
                            detail = "Title refine HTTP ${resp.code}"
                        )
                        if (resp.code == 404) hit404 = true
                        runCatching {
                            android.util.Log.w(
                                "SessionTitleGenerator",
                                "Title refine failed on $modelId: HTTP ${resp.code}, body=${body.take(400)}"
                            )
                        }
                        return@use null
                    }
                    com.jarvis.assistant.voice.GeminiModelResolver.recordModelSuccess(
                        lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                        modelId = modelId
                    )
                    if (body.isBlank()) return@use null
                    val root = JSONObject(body)
                    val candidates = root.optJSONArray("candidates") ?: return@use null
                    val first = candidates.optJSONObject(0) ?: return@use null
                    val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return@use null
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) {
                        val text = parts.optJSONObject(i)?.optString("text").orEmpty()
                        if (text.isNotBlank()) sb.append(text)
                    }
                    val candidate = normalizeTitleCandidate(sb.toString())
                    candidate.takeIf { it.length >= 3 }
                }
            } catch (e: Exception) {
                runCatching {
                    android.util.Log.w("SessionTitleGenerator", "Title refine exception on $modelId: ${e.message}")
                }
                null
            }
            if (hit404 && !refreshedAfter404) {
                refreshedAfter404 = true
                com.jarvis.assistant.voice.GeminiModelResolver
                    .refreshBackgroundModelsAfter404(null, cleanKey, modelId)
                    .forEach { cand -> if (cand !in attempted) queue.addLast(cand) }
            }
            if (!refined.isNullOrBlank()) return@withContext refined
        }
        null
    }

    /**
     * Groups sessions into exact Gemini-style chronological sections:
     * Pinned -> Today -> Yesterday -> Previous 7 Days -> Older.
     * Empty buckets are omitted.
     */
    fun groupSessionsChronologically(
        sessions: List<ChatSessionRecord>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<Pair<HistoryTimeBucket, List<ChatSessionRecord>>> {
        if (sessions.isEmpty()) return emptyList()

        val pinned = sessions
            .filter { it.isPinned }
            .sortedWith(
                compareByDescending<ChatSessionRecord> { it.pinnedAtMs ?: it.updatedAtMs }
                    .thenByDescending { it.updatedAtMs }
            )

        val unpinned = sessions
            .filterNot { it.isPinned }
            .sortedByDescending { it.updatedAtMs }

        val startOfToday = startOfDayMillis(nowMs, daysBack = 0, timeZone = timeZone)
        val startOfYesterday = startOfDayMillis(nowMs, daysBack = 1, timeZone = timeZone)
        val startOfPrev7Days = startOfDayMillis(nowMs, daysBack = 7, timeZone = timeZone)

        val today = mutableListOf<ChatSessionRecord>()
        val yesterday = mutableListOf<ChatSessionRecord>()
        val prev7 = mutableListOf<ChatSessionRecord>()
        val older = mutableListOf<ChatSessionRecord>()

        unpinned.forEach { session ->
            val ts = session.updatedAtMs
            when {
                ts >= startOfToday -> today.add(session)
                ts >= startOfYesterday -> yesterday.add(session)
                ts >= startOfPrev7Days -> prev7.add(session)
                else -> older.add(session)
            }
        }

        return buildList {
            if (pinned.isNotEmpty()) add(HistoryTimeBucket.PINNED to pinned)
            if (today.isNotEmpty()) add(HistoryTimeBucket.TODAY to today)
            if (yesterday.isNotEmpty()) add(HistoryTimeBucket.YESTERDAY to yesterday)
            if (prev7.isNotEmpty()) add(HistoryTimeBucket.PREVIOUS_7_DAYS to prev7)
            if (older.isNotEmpty()) add(HistoryTimeBucket.OLDER to older)
        }
    }

    /**
     * Compact relative timestamp for history cards and Home Hub latest reply card.
     */
    fun formatRelativeTimestamp(
        epochMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        if (epochMs <= 0L) return ""
        val diffMs = (nowMs - epochMs).coerceAtLeast(0L)
        val mins = diffMs / 60_000L
        val hours = diffMs / 3_600_000L

        val startOfToday = startOfDayMillis(nowMs, 0, timeZone)
        val startOfYesterday = startOfDayMillis(nowMs, 1, timeZone)
        val startOfPrev7 = startOfDayMillis(nowMs, 7, timeZone)

        return when {
            mins < 1L -> "Just now"
            mins < 60L -> "${mins}m ago"
            epochMs >= startOfToday -> "${hours.coerceAtLeast(1L)}h ago"
            epochMs >= startOfYesterday -> "Yesterday"
            epochMs >= startOfPrev7 -> {
                SimpleDateFormat("EEE", Locale.getDefault()).apply {
                    this.timeZone = timeZone
                }.format(Date(epochMs))
            }
            else -> {
                SimpleDateFormat("MMM d", Locale.getDefault()).apply {
                    this.timeZone = timeZone
                }.format(Date(epochMs))
            }
        }
    }

    fun normalizeTitleCandidate(raw: String): String {
        val singleLine = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .let { markdownNoiseRegex.replace(it, "") }
            .trim()
            .trim('"', '\'', '“', '”', '‘', '’', '.', ':', '-', '—')
            .let { whitespaceRegex.replace(it, " ") }
            .trim()

        if (singleLine.isBlank()) return ""

        val clipped = if (singleLine.length > MAX_TITLE_CHARS) {
            val cut = singleLine.take(MAX_TITLE_CHARS)
            val lastSpace = cut.lastIndexOf(' ')
            if (lastSpace >= 16) cut.take(lastSpace).trimEnd() else cut.trimEnd()
        } else {
            singleLine
        }

        return clipped.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
        }
    }

    private fun sanitizeRawText(raw: String): String {
        return raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .let { urlRegex.replace(it, "") }
            .let { markdownNoiseRegex.replace(it, "") }
            .let { whitespaceRegex.replace(it, " ") }
            .trim()
    }

    /**
     * Dynamically formats a Daily Live Hub session card title based on `dayKey` (YYYY-MM-DD):
     * - Today -> "Today · Live Hub"
     * - Yesterday -> "Yesterday · Live Hub"
     * - Older -> "MMM d · Live Hub"
     */
    fun formatDailyHubDisplayTitle(
        dayKey: String,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val clean = dayKey.trim()
        if (clean.isEmpty()) return "Daily Live Hub"
        val dayKeyFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            this.timeZone = timeZone
            isLenient = false
        }
        val todayKey = dayKeyFormatter.format(Date(nowMs))
        if (clean == todayKey) return "Today · Live Hub"

        val yesterdayCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val yesterdayKey = dayKeyFormatter.format(yesterdayCal.time)
        if (clean == yesterdayKey) return "Yesterday · Live Hub"

        val parsed = runCatching { dayKeyFormatter.parse(clean) }.getOrNull() ?: return "$clean · Live Hub"
        val displayDate = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }.format(parsed)
        return "$displayDate · Live Hub"
    }

    /**
     * Thread-safe short clock formatter ("10:15 AM") for Daily Hub segment timeline dividers.
     */
    fun formatHubSegmentClock(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        if (epochMs <= 0L) return ""
        return SimpleDateFormat("h:mm a", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }.format(Date(epochMs))
    }

    /**
     * Formats a compact segment duration ("45s", "3m", "1h 12m") or "active" when ongoing.
     */
    fun formatHubSegmentDuration(startedAtMs: Long, endedAtMs: Long?): String {
        if (endedAtMs == null) return "active"
        val durSec = ((endedAtMs - startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
        if (durSec < 60) return "${durSec.coerceAtLeast(1)}s"
        val totalMin = durSec / 60
        if (totalMin < 60) return "${totalMin}m"
        val hrs = totalMin / 60
        val mins = totalMin % 60
        return if (mins == 0) "${hrs}h" else "${hrs}h ${mins}m"
    }

    private fun startOfDayMillis(nowMs: Long, daysBack: Int, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (daysBack != 0) add(Calendar.DAY_OF_YEAR, -daysBack)
        }
        return cal.timeInMillis
    }
}
