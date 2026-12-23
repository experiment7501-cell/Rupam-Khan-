package com.jarvis.assistant.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Abstraction enabling deterministic Robolectric testing without live network calls.
 */
fun interface YouTubeSearchHtmlFetcher {
    suspend fun fetchSearchHtml(searchUrl: String): String?
}

/**
 * Real-network `HttpURLConnection` fetcher (Guard #4):
 * - Runs strictly on `Dispatchers.IO`
 * - Bounded connect timeout `<= 3.5s` and read timeout `<= 4.5s`
 * - Browser User-Agent, `Accept-Language: en-IN,en;q=0.9`, and consent cookie `CONSENT=YES+cb; SOCS=CAI`
 */
object HttpUrlConnectionYouTubeFetcher : YouTubeSearchHtmlFetcher {
    const val CONNECT_TIMEOUT_MS = 3500
    const val READ_TIMEOUT_MS = 4500
    const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    const val ACCEPT_LANGUAGE = "en-IN,en;q=0.9"
    const val CONSENT_COOKIE = "CONSENT=YES+cb; SOCS=CAI"

    override suspend fun fetchSearchHtml(searchUrl: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            if (!com.jarvis.assistant.privacy.NetworkUrlPolicy.isAllowedUrl(searchUrl)) return@withContext null
            val url = URL(searchUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", BROWSER_USER_AGENT)
                setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
                setRequestProperty("Cookie", CONSENT_COOKIE)
            }
            if (conn.responseCode !in 200..299) return@withContext null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder(65536)
                val buf = CharArray(8192)
                val maxChars = 2 * 1024 * 1024
                while (sb.length < maxChars) {
                    val read = reader.read(buf)
                    if (read <= 0) break
                    sb.append(buf, 0, read)
                }
                sb.toString()
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * Symmetrical Android YouTube Smart Resolver mirroring `pc_daemon/sky/youtube_smart_engine.py`:
 * - English/Hinglish/Benglish filler cleaning
 * - 5-mode intent classification
 * - Strict 11-char videoId validation (`^[A-Za-z0-9_-]{11}$`)
 * - Brace-balanced `ytInitialData` JSON parser with playlist/RD-mix hijack rejection
 * - Full `"PC pe ..."` cross-device command classifier (Guard #3)
 */
object YouTubeSmartResolver {

    const val PKG_YOUTUBE = "com.google.android.youtube"
    const val PKG_CHROME = "com.android.chrome"
    const val PKG_BRAVE = "com.brave.browser"

    val SUPPORTED_PACKAGES: Set<String> = setOf(PKG_YOUTUBE, PKG_CHROME, PKG_BRAVE)

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_WATCH_V_REGEX =
        Regex("(?:[?&]v=|youtu\\.be/|youtube\\.com/(?:shorts|embed|live)/)([A-Za-z0-9_-]{11})")
    private val URL_LIST_REGEX = Regex("[?&]list=([A-Za-z0-9_-]{10,})")
    private val URL_TIME_REGEX = Regex("[?&](?:t|start)=([0-9hms]+)", RegexOption.IGNORE_CASE)
    private val INCOGNITO_REGEX = Regex(
        "\\b(?:incognito|inprivate|private\\s+browsing|private\\s+tab|private\\s+window|tor\\s+window)\\b",
        RegexOption.IGNORE_CASE
    )
    private val COUNTDOWN_REGEX = Regex(
        "(?:skip\\s+(?:ad\\s+)?in\\s+\\d+|ad\\s+will\\s+end\\s+in\\s+\\d+|video\\s+will\\s+play\\s+after|" +
            "playing\\s+in\\s+\\d+|\\b\\d+\\s*(?:s|sec|seconds?)\\s*(?:left|remaining|to\\s+skip)|" +
            "বিজ্ঞাপন\\s*\\d+|विज्ञापन\\s*\\d+)",
        RegexOption.IGNORE_CASE
    )

    private val AD_SKIP_ACCEPT_LABELS = listOf(
        "skip ad",
        "skip ads",
        "skip",
        "विज्ञापन छोड़ें",
        "विज्ञापन स्किप करें",
        "छोड़ें",
        "स्किप",
        "বিজ্ঞাপন এড়িয়ে যান",
        "বিজ্ঞাপন স্কিপ করুন",
        "এড়িয়ে যান"
    )

    val SKIP_AD_VIEW_IDS: Set<String> = setOf(
        "skip_ad_button",
        "skip_ad_button_container",
        "skip_ad_button_text",
        "modern_skip_ad_text"
    )

    fun isSkipAdViewId(viewId: String?): Boolean {
        val raw = viewId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw.isEmpty()) return false
        val suffix = raw.substringAfter(":id/", raw)
        return suffix in SKIP_AD_VIEW_IDS
    }

    // Guard #2: Strict false-positive rejection list
    private val AD_SKIP_REJECT_LABELS = listOf(
        "skip trial",
        "skip free trial",
        "skip survey",
        "skip intro",
        "skip recap",
        "skip to content",
        "skip navigation",
        "visit advertiser",
        "shop now",
        "install",
        "learn more",
        "buy now",
        "sign up",
        "download",
        "try free"
    )

    private val FILLER_PATTERNS = listOf(
        Regex("\\b(?:on|in|pe|par|per|mein|me|te)\\s+(?:pc|laptop|computer|desktop|chrome|brave|edge|youtube|yt)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:pc|laptop|computer|desktop|chrome|brave|edge|youtube|yt)\\s+(?:pe|par|per|mein|me|te)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:jarvis|please|plz|bhai|yaar|dost|zara|ek\\s+baar|thoda)\\b", RegexOption.IGNORE_CASE),
        Regex(
            "\\b(?:youtube\\s+pe|youtube\\s+par|youtube\\s+per|youtube\\s+me|yt\\s+pe|yt\\s+per|search\\s+and\\s+play|play\\s+on\\s+youtube|" +
                "search\\s+youtube|open\\s+youtube|play|chalao|chala\\s+do|bajao|baja\\s+do|lagao|laga\\s+do|" +
                "sunao|suna\\s+do|dikhao|dikha\\s+do|kholo|khol\\s+do|shuru\\s+karo|kar\\s+do|daalo)\\b",
            RegexOption.IGNORE_CASE
        )
    )

    fun isValidVideoId(videoId: String?): Boolean {
        val clean = videoId?.trim().orEmpty()
        return VIDEO_ID_REGEX.matches(clean)
    }

    fun extractVideoIdFromUrl(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (isValidVideoId(text)) return text
        val match = URL_WATCH_V_REGEX.find(text)?.groupValues?.getOrNull(1)
        return match?.takeIf { isValidVideoId(it) }
    }

    fun parseTimestampSeconds(raw: String?): Int? {
        val text = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (text.isEmpty()) return null
        text.toIntOrNull()?.let { return it.coerceAtLeast(0) }
        val token = URL_TIME_REGEX.find(text)?.groupValues?.getOrNull(1) ?: text
        token.toIntOrNull()?.let { return it.coerceAtLeast(0) }
        var matched = false
        var total = 0
        Regex("(\\d+)h").find(token)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            matched = true
            total += it * 3600
        }
        Regex("(\\d+)m").find(token)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            matched = true
            total += it * 60
        }
        Regex("(\\d+)s").find(token)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            matched = true
            total += it
        }
        return if (matched) total.coerceAtLeast(0) else null
    }

    fun cleanQuery(rawQuery: String): String {
        val text = rawQuery.trim()
        if (text.isEmpty()) return ""
        if (extractVideoIdFromUrl(text) != null && (text.startsWith("http://") || text.startsWith("https://") || text.contains("youtu"))) {
            return text
        }
        var cleaned = text
        for (pat in FILLER_PATTERNS) {
            cleaned = pat.replace(cleaned, " ")
        }
        cleaned = cleaned.replace(Regex("[?!।]+"), " ")
        cleaned = cleaned.replace(Regex("\\s+"), " ").trim(' ', ',', '.', '-')
        return cleaned.ifBlank { text }
    }

    fun classifyIntent(rawQuery: String): YouTubeIntentMode {
        val q = rawQuery.trim().lowercase(Locale.ROOT)
        if (q.contains("playlist") || q.contains("album") || q.contains("jukebox") || q.contains("nonstop") || q.contains("list=") ||
            (q.contains("mix") && !q.contains("remix"))
        ) {
            return YouTubeIntentMode.EXPLICIT_PLAYLIST
        }
        if (q.contains("shorts") || q.contains("short video") || q.contains("#shorts") || q.contains("/shorts/")) {
            return YouTubeIntentMode.EXPLICIT_SHORTS
        }
        if (q.contains("live stream") || q.contains("livestream") || q.contains(" live ") || q.contains("live now") || q.contains("/live/")) {
            return YouTubeIntentMode.EXPLICIT_LIVE
        }
        if (q.contains("latest video") || q.contains("newest video") || q.contains("new video of") ||
            q.contains("last upload") || q.contains("recent upload") || q.contains("ka latest") ||
            q.contains("er latest") || q.contains("ka naya video")
        ) {
            return YouTubeIntentMode.CREATOR_LATEST
        }
        return YouTubeIntentMode.EXACT_VIDEO
    }

    fun isIncognitoContext(title: String = "", url: String = "", incognitoFlag: Boolean = false): Boolean {
        if (incognitoFlag) return true
        val combined = "$title $url".trim()
        return combined.isNotEmpty() && INCOGNITO_REGEX.containsMatchIn(combined)
    }

    fun isCountdownLabel(label: String?): Boolean {
        val txt = label?.trim().orEmpty()
        return txt.isNotEmpty() && COUNTDOWN_REGEX.containsMatchIn(txt)
    }

    fun isValidAdSkipLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ").orEmpty()
        if (norm.isEmpty()) return false
        if (COUNTDOWN_REGEX.containsMatchIn(norm)) return false
        if (AD_SKIP_REJECT_LABELS.any { norm.contains(it) }) return false
        if (norm in AD_SKIP_ACCEPT_LABELS) return true
        return norm.startsWith("skip ad") ||
            norm.startsWith("स्किप") ||
            norm.startsWith("বিজ্ঞাপন এড়") ||
            norm.startsWith("विज्ञापन छोड़")
    }

    /**
     * Strict auto-skip label check requiring explicit ad wording (rejects bare "Skip" / "छोड़ें"
     * / "स्किप" / "এড়িয়ে যান" so dialogs, onboarding flows, and non-ad UI buttons are never tapped).
     */
    fun isExplicitAdSkipLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ").orEmpty()
        if (norm.isEmpty()) return false
        if (COUNTDOWN_REGEX.containsMatchIn(norm)) return false
        if (AD_SKIP_REJECT_LABELS.any { norm.contains(it) }) return false
        return norm == "skip ad" ||
            norm == "skip ads" ||
            norm.startsWith("skip ad ") ||
            norm.startsWith("skip ads ") ||
            norm.startsWith("विज्ञापन छोड़") ||
            norm.startsWith("विज्ञापन स्किप") ||
            norm.startsWith("বিজ্ঞাপন এড়") ||
            norm.startsWith("বিজ্ঞাপন স্কিপ")
    }

    fun buildCanonicalWatchUrl(
        videoId: String,
        intentMode: YouTubeIntentMode = YouTubeIntentMode.EXACT_VIDEO,
        playlistId: String = "",
        startTimestampSec: Int = 0
    ): String {
        val cleanId = videoId.trim()
        require(isValidVideoId(cleanId)) { "Invalid YouTube videoId: $cleanId" }
        val safeTs = startTimestampSec.coerceAtLeast(0)
        if (intentMode == YouTubeIntentMode.EXPLICIT_SHORTS) {
            return if (safeTs > 0) "https://www.youtube.com/shorts/$cleanId?t=${safeTs}s"
            else "https://www.youtube.com/shorts/$cleanId"
        }
        val params = mutableListOf("v=${URLEncoder.encode(cleanId, "UTF-8")}")
        if (intentMode == YouTubeIntentMode.EXPLICIT_PLAYLIST && playlistId.isNotBlank()) {
            params.add("list=${URLEncoder.encode(playlistId, "UTF-8")}")
        }
        if (safeTs > 0) {
            params.add("t=${safeTs}s")
        }
        return "https://www.youtube.com/watch?${params.joinToString("&")}"
    }

    /**
     * Brace-balanced extraction of `ytInitialData` JSON object from YouTube HTML.
     */
    fun extractYtInitialDataJson(html: String?): JSONObject? {
        if (html.isNullOrEmpty()) return null
        val markers = listOf("var ytInitialData =", "window[\"ytInitialData\"] =", "ytInitialData =")
        var startIdx = -1
        for (marker in markers) {
            val pos = html.indexOf(marker)
            if (pos != -1) {
                val brace = html.indexOf('{', pos + marker.length)
                if (brace != -1) {
                    startIdx = brace
                    break
                }
            }
        }
        if (startIdx == -1) return null
        var depth = 0
        var inString = false
        var escape = false
        var endIdx = -1
        for (i in startIdx until html.length) {
            val ch = html[i]
            if (inString) {
                if (escape) escape = false
                else if (ch == '\\') escape = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        endIdx = i + 1
                        break
                    }
                }
            }
        }
        if (endIdx == -1) return null
        return runCatching { JSONObject(html.substring(startIdx, endIdx)) }.getOrNull()
    }

    private fun readRunsText(node: Any?): String {
        return when (node) {
            is String -> node.trim()
            is JSONObject -> {
                val simple = node.optString("simpleText", "").trim()
                if (simple.isNotEmpty()) return simple
                val runs = node.optJSONArray("runs") ?: return ""
                buildString {
                    for (i in 0 until runs.length()) {
                        runs.optJSONObject(i)?.optString("text", "")?.let { append(it) }
                    }
                }.trim()
            }
            else -> ""
        }
    }

    /**
     * Parses structured candidates and counts rejected playlist/RD-mix hijacks.
     */
    fun parseYtInitialDataCandidates(root: JSONObject): Pair<List<YouTubeCandidate>, Int> {
        val candidates = mutableListOf<YouTubeCandidate>()
        val seenIds = HashSet<String>()
        var rejectedPlaylists = 0

        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("videoRenderer")?.let { vr ->
                        val vid = vr.optString("videoId", "").trim()
                        if (isValidVideoId(vid) && seenIds.add(vid)) {
                            val title = readRunsText(vr.opt("title"))
                            val channel = readRunsText(vr.opt("ownerText"))
                                .ifBlank { readRunsText(vr.opt("longBylineText")) }
                            val lenText = readRunsText(vr.opt("lengthText"))
                            val badgesStr = vr.optJSONArray("badges")?.toString()?.lowercase(Locale.ROOT).orEmpty()
                            val isLive = badgesStr.contains("live") || (lenText.isEmpty() && title.lowercase(Locale.ROOT).contains("live"))
                            val nav = vr.optJSONObject("navigationEndpoint")
                            val watchEp = nav?.optJSONObject("watchEndpoint")
                            var plId = watchEp?.optString("playlistId", "").orEmpty().trim()
                            val isShort = nav?.has("reelWatchEndpoint") == true
                            if (plId.startsWith("RD")) {
                                rejectedPlaylists++
                                plId = ""
                            }
                            candidates.add(
                                YouTubeCandidate(
                                    videoId = vid,
                                    title = title,
                                    channel = channel,
                                    durationText = lenText,
                                    isLive = isLive,
                                    isShort = isShort,
                                    isPlaylist = false,
                                    playlistId = plId
                                )
                            )
                        }
                    }
                    val plObj = node.optJSONObject("playlistRenderer") ?: node.optJSONObject("radioRenderer")
                    if (plObj != null) {
                        val plId = plObj.optString("playlistId", "").trim()
                        val vid = plObj.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("watchEndpoint")
                            ?.optString("videoId", "").orEmpty().trim()
                        if (plId.isNotEmpty() && isValidVideoId(vid)) {
                            candidates.add(
                                YouTubeCandidate(
                                    videoId = vid,
                                    title = readRunsText(plObj.opt("title")),
                                    channel = readRunsText(plObj.opt("shortBylineText")),
                                    isPlaylist = true,
                                    playlistId = plId
                                )
                            )
                        } else {
                            rejectedPlaylists++
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        walk(node.opt(keys.next()))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i))
                    }
                }
            }
        }

        walk(root)
        return candidates to rejectedPlaylists
    }

    suspend fun resolve(
        rawQuery: String,
        startTimestampSec: Int? = null,
        explicitIntent: YouTubeIntentMode? = null,
        fetcher: YouTubeSearchHtmlFetcher = HttpUrlConnectionYouTubeFetcher
    ): ResolvedYouTubeTarget {
        val intent = explicitIntent ?: classifyIntent(rawQuery)
        val cleaned = cleanQuery(rawQuery)
        if (cleaned.isEmpty()) {
            return ResolvedYouTubeTarget(ok = false, intentMode = intent, error = "EMPTY_QUERY")
        }
        val tsSec = (startTimestampSec ?: parseTimestampSeconds(
            if (rawQuery.contains("t=") || rawQuery.contains("start=")) rawQuery else null
        ) ?: 0).coerceAtLeast(0)

        // Direct video URL bypasses network fetch
        val directVid = extractVideoIdFromUrl(cleaned)
        if (directVid != null && (cleaned.startsWith("http://") || cleaned.startsWith("https://") || cleaned.contains("youtu"))) {
            val plId = if (intent == YouTubeIntentMode.EXPLICIT_PLAYLIST) {
                URL_LIST_REGEX.find(cleaned)?.groupValues?.getOrNull(1).orEmpty()
            } else ""
            val url = buildCanonicalWatchUrl(directVid, intent, plId, tsSec)
            return ResolvedYouTubeTarget(
                ok = true,
                videoId = directVid,
                watchUrl = url,
                intentMode = intent,
                playlistId = plId,
                startTimestampSec = tsSec,
                resolverSource = "direct_url"
            )
        }

        val searchUrl = "https://www.youtube.com/results?search_query=${URLEncoder.encode(cleaned, "UTF-8")}"
        val html = fetcher.fetchSearchHtml(searchUrl)
            ?: return ResolvedYouTubeTarget(ok = false, intentMode = intent, error = "FETCH_FAILED")
        val initialData = extractYtInitialDataJson(html)
            ?: return ResolvedYouTubeTarget(ok = false, intentMode = intent, error = "INITIAL_DATA_MISSING")
        val (candidates, skippedRaw) = parseYtInitialDataCandidates(initialData)
        var rejected = skippedRaw

        var chosen: YouTubeCandidate? = null
        val hasShorts = candidates.any { it.isShort }
        val hasLive = candidates.any { it.isLive }
        for (cand in candidates) {
            if (!isValidVideoId(cand.videoId)) continue
            if (cand.isPlaylist && intent != YouTubeIntentMode.EXPLICIT_PLAYLIST) {
                rejected++
                continue
            }
            if (intent == YouTubeIntentMode.EXPLICIT_PLAYLIST && !cand.isPlaylist && cand.playlistId.isEmpty()) {
                continue
            }
            if (intent == YouTubeIntentMode.EXPLICIT_SHORTS && hasShorts && !cand.isShort) continue
            if (intent == YouTubeIntentMode.EXPLICIT_LIVE && hasLive && !cand.isLive) continue
            chosen = cand
            break
        }

        if (chosen == null) {
            return ResolvedYouTubeTarget(
                ok = false,
                intentMode = intent,
                playlistHijacksRejected = rejected,
                error = if (rejected > 0) "PLAYLIST_HIJACK_REJECTED" else "NO_VALID_VIDEO_ID"
            )
        }

        val finalPlId = if (intent == YouTubeIntentMode.EXPLICIT_PLAYLIST) chosen.playlistId else ""
        return ResolvedYouTubeTarget(
            ok = true,
            videoId = chosen.videoId,
            watchUrl = buildCanonicalWatchUrl(chosen.videoId, intent, finalPlId, tsSec),
            title = chosen.title,
            intentMode = intent,
            playlistId = finalPlId,
            startTimestampSec = tsSec,
            playlistHijacksRejected = rejected,
            resolverSource = "yt_initial_data"
        )
    }

    /**
     * Guard #3: Detects ALL `"PC pe ..."` YouTube commands across playback, ad skip,
     * next/prev video, 10s/custom seek, pause/resume, mute, fullscreen, and state check.
     */
    fun parsePcYouTubeCommand(utterance: String): ParsedPcYouTubeCommand? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        val targetsPc = Regex("\\b(?:pc|laptop|computer|desktop)\\s+(?:pe|par|mein|me|te)\\b|\\b(?:on|in)\\s+(?:my\\s+)?(?:pc|laptop|computer)\\b")
            .containsMatchIn(lower)
        if (!targetsPc) return null

        val browser = when {
            lower.contains("brave") -> "brave"
            lower.contains("edge") -> "edge"
            lower.contains("chrome") -> "chrome"
            else -> ""
        }

        // Ad skip
        if (lower.contains("ad skip") || lower.contains("skip ad") || lower.contains("add skip") || lower.contains("skip add")) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "skip_ad", browser = browser)
        }
        // Next / Previous video
        if (Regex("\\b(?:next|agla)\\s*(?:video|song|gaana|track)?\\b").containsMatchIn(lower) &&
            !lower.contains("play ") && !lower.contains("chalao")
        ) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "next_video", browser = browser)
        }
        if (Regex("\\b(?:prev|previous|pichla|pichhla)\\s*(?:video|song|gaana|track)?\\b").containsMatchIn(lower)) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "prev_video", browser = browser)
        }
        // Seek forward / backward (e.g. "PC pe 10s aage", "PC pe 30 seconds piche")
        val seekMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:s|sec|seconds?)?\\s*(aage|forward|skip\\s+ahead|piche|pichhe|peeche|back|backward|rewind)")
            .find(lower)
        if (seekMatch != null) {
            val secs = seekMatch.groupValues[1].toDoubleOrNull() ?: 10.0
            val dir = seekMatch.groupValues[2]
            val isBack = dir.contains("pich") || dir.contains("peech") || dir.contains("back") || dir.contains("rewind")
            return ParsedPcYouTubeCommand(
                rpcMethod = "sky_youtube_control",
                controlAction = if (isBack) "seek_backward" else "seek_forward",
                seconds = secs,
                browser = browser
            )
        }
        // Pause / Resume / Mute / Fullscreen
        if (Regex("\\b(?:pause|rok|roko)\\b").containsMatchIn(lower)) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "pause", browser = browser)
        }
        if (Regex("\\b(?:resume|unpause|phir\\s+se\\s+chalao)\\b").containsMatchIn(lower)) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "play", browser = browser)
        }
        if (Regex("\\b(?:mute|unmute)\\b").containsMatchIn(lower)) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "toggle_mute", browser = browser)
        }
        if (lower.contains("fullscreen") || lower.contains("full screen")) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_control", controlAction = "fullscreen", browser = browser)
        }
        // State check
        if (lower.contains("kya chal raha") || lower.contains("what is playing") || lower.contains("youtube state")) {
            return ParsedPcYouTubeCommand(rpcMethod = "sky_youtube_state", browser = browser)
        }
        // Play on PC ("PC pe chalao", "PC pe youtube pe Arijit chalao")
        if (lower.contains("chalao") || lower.contains("chala do") || lower.contains("play") ||
            lower.contains("bajao") || lower.contains("lagao") || lower.contains("youtube")
        ) {
            val cleaned = cleanQuery(raw)
            if (cleaned.isNotEmpty()) {
                return ParsedPcYouTubeCommand(
                    rpcMethod = "sky_youtube_play",
                    query = cleaned,
                    browser = browser
                )
            }
        }
        return null
    }
}
