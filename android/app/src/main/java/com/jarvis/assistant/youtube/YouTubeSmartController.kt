package com.jarvis.assistant.youtube

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.voice.AssistantAudioFocusController
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Wave 4 Android YouTube Smart Controller:
 * - Direct `ACTION_VIEW` + `FLAG_ACTIVITY_NEW_TASK` + `setPackage(...)` with optional `startTimestampSec`
 * - Smart A11y fallback (`armYouTubeAutoPlay`) when offline/unresolved
 * - Hands-free debounced Auto-Ad-Skip (Guard #2: 0ms early return, >=350ms scan throttle, >=1200ms post-tap cooldown)
 * - Next/Prev Video Skip via MediaController + HUD-wake A11y fallback
 * - Extrapolated live MediaSession position seek + mobile-web controls + calibrated double-tap fallback
 * - Canonical `ActiveYouTubeState` (`sourceDevice="android"`, Incognito blocked)
 * - Cross-device PC routing over `ZeroTouchPcTunnel` (Guard #3)
 */
object YouTubeSmartController {

    const val AUTO_AD_SKIP_SCAN_THROTTLE_MS = 350L
    const val AUTO_AD_SKIP_POST_TAP_COOLDOWN_MS = 1200L
    const val AUTO_AD_SKIP_GESTURE_FALLBACK_COOLDOWN_MS = 1500L
    const val A11Y_SEARCH_POLL_TIMEOUT_MS = 6_000L
    const val FAST_A11Y_SEARCH_POLL_TIMEOUT_MS = 4_500L
    const val FAST_A11Y_SEARCH_POLL_INTERVAL_MS = 200L

    private val lastAutoAdScanAtMs = AtomicLong(0L)
    private val lastAutoAdTapAtMs = AtomicLong(0L)
    private val lastAutoAdGestureTapAtMs = AtomicLong(0L)

    @Volatile
    private var lastLaunchedState: ActiveYouTubeState? = null

    @JvmStatic
    fun getLastLaunchedTitle(): String = lastLaunchedState?.title?.trim().orEmpty()

    @JvmStatic
    fun clearLastLaunchedState() {
        lastLaunchedState = null
    }

    /**
     * Pure JVM-testable representation of an Accessibility node for Ad-Skip candidate auditing.
     */
    data class AdSkipNodeView(
        val viewId: String? = null,
        val text: String? = null,
        val contentDescription: String? = null,
        val visible: Boolean = true,
        val left: Int = 0,
        val top: Int = 0,
        val right: Int = 0,
        val bottom: Int = 0
    ) {
        val label: String
            get() = listOfNotNull(text, contentDescription).joinToString(" ").trim()
        val hasBounds: Boolean
            get() = right > left && bottom > top
    }

    enum class AdSkipEvaluation {
        TAP_SKIP,
        COUNTDOWN_ACTIVE,
        REJECTED
    }

    @JvmStatic
    fun evaluateAdSkipCandidate(node: AdSkipNodeView): AdSkipEvaluation {
        if (!node.visible || !node.hasBounds) return AdSkipEvaluation.REJECTED
        val label = node.label
        val idMatched = YouTubeSmartResolver.isSkipAdViewId(node.viewId)
        if (label.isNotEmpty() && YouTubeSmartResolver.isCountdownLabel(label)) {
            return AdSkipEvaluation.COUNTDOWN_ACTIVE
        }
        if (label.isNotEmpty() && YouTubeSmartResolver.isValidAdSkipLabel(label)) {
            return AdSkipEvaluation.TAP_SKIP
        }
        if (idMatched) {
            // Even when a skip container uses an icon with blank text, reject known advertiser CTAs
            val low = label.lowercase(Locale.ROOT)
            val isRejectedCta = low.contains("visit advertiser") ||
                low.contains("shop now") ||
                low.contains("install") ||
                low.contains("learn more") ||
                low.contains("buy now") ||
                low.contains("sign up") ||
                low.contains("download")
            if (!isRejectedCta) return AdSkipEvaluation.TAP_SKIP
        }
        return AdSkipEvaluation.REJECTED
    }

    @JvmStatic
    fun hasActiveSkipAdNode(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        var found = false
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || found) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val view = AdSkipNodeView(
                viewId = node.viewIdResourceName,
                text = node.text?.toString(),
                contentDescription = node.contentDescription?.toString(),
                visible = node.isVisibleToUser,
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom
            )
            if (evaluateAdSkipCandidate(view) == AdSkipEvaluation.TAP_SKIP) {
                found = true
                return
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (found) return
            }
        }
        scan(root)
        return found
    }

    /**
     * Pure helper for deterministic Robolectric testing of live `MediaSession` position extrapolation.
     */
    fun extrapolatePlaybackPositionMs(
        statePositionMs: Long,
        lastPositionUpdateTimeElapsedMs: Long,
        playbackSpeed: Float,
        isPlaying: Boolean,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Long {
        val base = statePositionMs.coerceAtLeast(0L)
        if (!isPlaying || playbackSpeed <= 0f || lastPositionUpdateTimeElapsedMs <= 0L) {
            return base
        }
        val elapsedDelta = (nowElapsedMs - lastPositionUpdateTimeElapsedMs).coerceAtLeast(0L)
        return (base + (elapsedDelta * playbackSpeed).toLong()).coerceAtLeast(0L)
    }

    /**
     * Resolves package target across YouTube App, Chrome Mobile, and Brave Mobile.
     */
    fun resolveTargetPackage(context: Context, preferredBrowser: String? = null): String {
        val pref = preferredBrowser?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val order = when {
            pref.contains("brave") -> listOf(YouTubeSmartResolver.PKG_BRAVE, YouTubeSmartResolver.PKG_YOUTUBE, YouTubeSmartResolver.PKG_CHROME)
            pref.contains("chrome") -> listOf(YouTubeSmartResolver.PKG_CHROME, YouTubeSmartResolver.PKG_YOUTUBE, YouTubeSmartResolver.PKG_BRAVE)
            else -> listOf(YouTubeSmartResolver.PKG_YOUTUBE, YouTubeSmartResolver.PKG_CHROME, YouTubeSmartResolver.PKG_BRAVE)
        }
        val pm = context.packageManager
        for (pkg in order) {
            val installed = runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
            if (installed) return pkg
        }
        return YouTubeSmartResolver.PKG_YOUTUBE
    }

    enum class YouTubeCardMatchKind {
        REJECTED,
        ELIGIBLE_TOKEN_MATCH,
        ELIGIBLE_NON_LATIN_FALLBACK
    }

    private val REPLAY_QUERY_REGEX = Regex(
        "\\b(?:replay|repeat|again|phir\\s+se|dobara|dubara|wahi|same\\s+(?:song|video|gaana|track))\\b",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_NOISE_TOKENS = setOf(
        "song", "video", "music", "official", "audio", "lyrics", "lyric", "full", "hd", "4k",
        "play", "chalao", "chala", "lagao", "bajao", "sunao", "open", "search", "youtube", "yt",
        "pe", "par", "mein", "me", "on", "in", "ka", "ki", "ke", "ko", "the", "a", "an", "and"
    )

    @JvmStatic
    fun isExplicitReplayQuery(rawQuery: String): Boolean {
        return REPLAY_QUERY_REGEX.containsMatchIn(rawQuery.trim())
    }

    @JvmStatic
    fun hasNonLatinIndicScript(text: String): Boolean {
        return text.any { ch ->
            ch in '\u0900'..'\u097F' || // Devanagari (Hindi/Marathi)
                ch in '\u0980'..'\u09FF' // Bengali
        }
    }

    @JvmStatic
    fun normalizeYouTubeTokens(raw: String): Set<String> {
        val cleaned = raw.trim()
            .lowercase(java.util.Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return emptySet()
        return cleaned.split(' ')
            .filter { it.length >= 2 && it !in YOUTUBE_NOISE_TOKENS }
            .toSet()
    }

    @JvmStatic
    fun isSameYouTubeTitle(candidateTitle: String, previousTitle: String): Boolean {
        val cNorm = normalizeYouTubeTokens(candidateTitle)
        val pNorm = normalizeYouTubeTokens(previousTitle)
        if (cNorm.isEmpty() || pNorm.isEmpty()) {
            val cRaw = candidateTitle.trim().lowercase(java.util.Locale.ROOT)
            val pRaw = previousTitle.trim().lowercase(java.util.Locale.ROOT)
            return cRaw.isNotEmpty() && pRaw.isNotEmpty() && (cRaw == pRaw || (cRaw.length >= 8 && pRaw.contains(cRaw)) || (pRaw.length >= 8 && cRaw.contains(pRaw)))
        }
        if (cNorm == pNorm) return true
        val overlap = cNorm.count { it in pNorm }
        val minSize = minOf(cNorm.size, pNorm.size)
        return minSize >= 2 && (overlap.toFloat() / minSize.toFloat()) >= 0.8f
    }

    @JvmStatic
    fun isMiniPlayerRegionOrId(
        viewId: String?,
        combinedText: String,
        boundsTop: Int,
        screenHeight: Int
    ): Boolean {
        if (screenHeight > 0 && boundsTop >= (screenHeight * 0.85f).toInt()) {
            return true
        }
        val idLow = viewId?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (idLow.contains("floaty_bar") ||
            idLow.contains("mini_player") ||
            idLow.contains("miniplayer") ||
            idLow.contains("player_fragment_container")
        ) {
            return true
        }
        val txtLow = combinedText.lowercase(java.util.Locale.ROOT)
        return txtLow.contains("miniplayer") || txtLow.contains("mini player")
    }

    private val INDIC_TRANSLIT_MAP: Map<String, String> = mapOf(
        // Decomposed base + nukta (2 UTF-16 code units -> must use String keys)
        "क़" to "k", "ख़" to "kh", "ग़" to "g", "ज़" to "j", "ड़" to "d", "ढ़" to "dh", "फ़" to "f",
        "ড়" to "d", "ঢ়" to "dh", "য়" to "y",
        // Precomposed Unicode nukta code points (NFC)
        "\u0958" to "k", "\u0959" to "kh", "\u095A" to "g", "\u095B" to "j",
        "\u095C" to "d", "\u095D" to "dh", "\u095E" to "f", "\u095F" to "y",
        "\u09DC" to "d", "\u09DD" to "dh", "\u09DF" to "y",
        // Combining nukta code points if attached to another consonant
        "\u093C" to "", "\u09BC" to "",
        // Devanagari vowels & matras
        "अ" to "a", "आ" to "a", "ा" to "a", "इ" to "i", "ि" to "i", "ई" to "i", "ी" to "i",
        "उ" to "u", "ु" to "u", "ऊ" to "u", "ू" to "u", "ए" to "e", "े" to "e", "ऐ" to "ai", "ै" to "ai",
        "ओ" to "o", "ो" to "o", "औ" to "au", "ौ" to "au", "ऋ" to "ri", "ृ" to "ri",
        "ं" to "n", "ँ" to "n", "ः" to "h", "्" to "",
        // Devanagari consonants
        "क" to "k", "ख" to "kh", "ग" to "g", "घ" to "gh", "ङ" to "n",
        "च" to "ch", "छ" to "chh", "ज" to "j", "झ" to "jh", "ञ" to "n",
        "ट" to "t", "ठ" to "th", "ड" to "d", "ढ" to "dh", "ण" to "n",
        "त" to "t", "थ" to "th", "द" to "d", "ध" to "dh", "न" to "n",
        "प" to "p", "फ" to "f", "ब" to "b", "भ" to "bh", "म" to "m",
        "य" to "y", "र" to "r", "ल" to "l", "व" to "v",
        "श" to "sh", "ष" to "sh", "स" to "s", "ह" to "h",
        // Bengali vowels & matras
        "অ" to "o", "আ" to "a", "া" to "a", "ই" to "i", "ি" to "i", "ঈ" to "i", "ী" to "i",
        "উ" to "u", "ু" to "u", "ঊ" to "u", "ূ" to "u", "এ" to "e", "ে" to "e", "ঐ" to "oi", "ৈ" to "oi",
        "ও" to "o", "ো" to "o", "ঔ" to "ou", "ৌ" to "ou", "ঋ" to "ri", "ৃ" to "ri",
        "ং" to "n", "ঁ" to "n", "ঃ" to "h", "্" to "",
        // Bengali consonants
        "ক" to "k", "খ" to "kh", "গ" to "g", "ঘ" to "gh", "ঙ" to "n",
        "চ" to "ch", "ছ" to "chh", "জ" to "j", "ঝ" to "jh", "ঞ" to "n",
        "ট" to "t", "ঠ" to "th", "ড" to "d", "ঢ" to "dh", "ণ" to "n",
        "ত" to "t", "থ" to "th", "দ" to "d", "ধ" to "dh", "ন" to "n", "ৎ" to "t",
        "প" to "p", "ফ" to "ph", "ব" to "b", "ভ" to "bh", "ম" to "m",
        "য" to "y", "র" to "r", "ল" to "l",
        "শ" to "sh", "ষ" to "sh", "স" to "s", "হ" to "h"
    )

    @JvmStatic
    fun transliterateIndicToLatin(raw: String): String {
        if (!hasNonLatinIndicScript(raw)) return raw
        val sb = StringBuilder(raw.length * 2)
        var i = 0
        while (i < raw.length) {
            if (i + 1 < raw.length) {
                val twoChar = raw.substring(i, i + 2)
                val mappedTwo = INDIC_TRANSLIT_MAP[twoChar]
                if (mappedTwo != null) {
                    sb.append(mappedTwo)
                    i += 2
                    continue
                }
            }
            val oneChar = raw.substring(i, i + 1)
            val mappedOne = INDIC_TRANSLIT_MAP[oneChar]
            if (mappedOne != null) {
                sb.append(mappedOne)
            } else {
                sb.append(raw[i])
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Evaluates a YouTube search-result Accessibility node candidate.
     * - Excludes bottom mini-player region (`>= 85%` screen height or mini-player view IDs)
     * - Excludes ads/sponsored cards, Channel/Subscribe headers, Shorts shelves, and UI chrome
     * - Excludes `previousTitle` unless user explicitly requested replay
     * - Matches normalized & Indic-transliterated tokens against Latin titles, and gracefully allows
     *   non-Latin Devanagari/Bengali queries to fall back to the first verified organic video card
     */
    @JvmStatic
    fun evaluateYouTubeCardCandidate(
        combinedText: String,
        viewId: String?,
        boundsTop: Int,
        screenHeight: Int,
        query: String,
        previousTitle: String,
        allowReplay: Boolean
    ): YouTubeCardMatchKind {
        val trimmed = combinedText.trim()
        if (trimmed.length <= 12) return YouTubeCardMatchKind.REJECTED
        if (isMiniPlayerRegionOrId(viewId, trimmed, boundsTop, screenHeight)) {
            return YouTubeCardMatchKind.REJECTED
        }
        val low = trimmed.lowercase(java.util.Locale.ROOT)
        val viewIdLow = viewId?.lowercase(java.util.Locale.ROOT).orEmpty()
        val isAd = low.contains("sponsored") ||
            low.startsWith("ad ") ||
            low.contains("ad ·") ||
            low.contains("· ad") ||
            low.contains("promoted") ||
            low.contains("advertisement") ||
            low.contains("visit advertiser") ||
            low.contains("install now") ||
            low.contains("shop now")
        val isChannelCard = viewIdLow.contains("channel_item") ||
            viewIdLow.contains("channel_card") ||
            viewIdLow.contains("subscribe_button") ||
            low.contains("subscribers") ||
            low.contains("subscriber") ||
            low.contains("official artist channel") ||
            low.contains("visit channel") ||
            low.contains("view channel") ||
            low.contains("subscribed") ||
            (low.contains("subscribe") && !low.contains("minute") && !low.contains("second") && !low.contains("ago"))
        val queryWantsShorts = Regex("\\bshorts?\\b", RegexOption.IGNORE_CASE).containsMatchIn(query)
        val isShortsShelf = !queryWantsShorts && (
            low.contains("shorts") ||
                low.contains("short video") ||
                low.contains("#shorts") ||
                viewIdLow.contains("shorts_shelf") ||
                viewIdLow.contains("shorts_lockup") ||
                viewIdLow.contains("reel_item")
            )
        val isUiChrome = low == "search" ||
            low.contains("voice search") ||
            low.contains("filter") ||
            low == "more actions"
        if (isAd || isChannelCard || isShortsShelf || isUiChrome) {
            return YouTubeCardMatchKind.REJECTED
        }
        if (!allowReplay && previousTitle.isNotBlank() && isSameYouTubeTitle(trimmed, previousTitle)) {
            return YouTubeCardMatchKind.REJECTED
        }
        val queryTokens = normalizeYouTubeTokens(query)
        val transliteratedQueryTokens = if (hasNonLatinIndicScript(query)) {
            normalizeYouTubeTokens(transliterateIndicToLatin(query))
        } else {
            emptySet()
        }
        if (queryTokens.isEmpty() && transliteratedQueryTokens.isEmpty()) {
            return YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH
        }
        val cardTokens = normalizeYouTubeTokens(trimmed)
        val allQueryTokens = queryTokens + transliteratedQueryTokens
        val hasOverlap = allQueryTokens.any { qt ->
            cardTokens.any { ct -> ct == qt || (qt.length >= 4 && ct.contains(qt)) || (ct.length >= 4 && qt.contains(ct)) }
        }
        if (hasOverlap) {
            return YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH
        }
        return if (hasNonLatinIndicScript(query)) {
            YouTubeCardMatchKind.ELIGIBLE_NON_LATIN_FALLBACK
        } else {
            YouTubeCardMatchKind.REJECTED
        }
    }

    /**
     * Confirms a YouTube track switch succeeded.
     * Treats Search-Results -> Watch-Page transition as valid even when a skippable ad plays first
     * before the song title settles.
     */
    @JvmStatic
    fun verifyYouTubeSwitchOutcome(
        previousTitle: String,
        observedTitle: String,
        transitionedToWatchPage: Boolean,
        adPlayingOnWatchPage: Boolean = false
    ): Boolean {
        if (transitionedToWatchPage || adPlayingOnWatchPage) return true
        val obs = observedTitle.trim()
        if (obs.isEmpty()) return false
        if (previousTitle.isBlank()) return true
        return !isSameYouTubeTitle(obs, previousTitle)
    }

    @JvmStatic
    fun buildFreshYouTubeSearchIntent(
        cleanQuery: String,
        packageName: String? = YouTubeSmartResolver.PKG_YOUTUBE
    ): Intent {
        val searchUrl = "https://www.youtube.com/results?search_query=${URLEncoder.encode(cleanQuery.trim(), "UTF-8")}"
        return Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl)).apply {
            if (!packageName.isNullOrBlank()) {
                setPackage(packageName)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    @JvmStatic
    fun buildFreshYouTubeWatchIntent(watchUrl: String, packageName: String): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse(watchUrl)).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    suspend fun playSmart(
        context: Context,
        rawQuery: String,
        preferredBrowser: String? = null,
        startTimestampSec: Int? = null,
        fetcher: YouTubeSearchHtmlFetcher = HttpUrlConnectionYouTubeFetcher,
        launcherOverride: ((Intent) -> Boolean)? = null
    ): YouTubePlayResult {
        val appCtx = context.applicationContext
        val cleanQuery = rawQuery.trim()
        if (cleanQuery.isEmpty()) {
            return YouTubePlayResult(ok = false, error = "EMPTY_QUERY", message = "Kripya video ya gaane ka naam batayein.")
        }

        // Notify audio focus controller safely without grabbing permanent focus
        runCatching {
            val focus = AssistantAudioFocusController.getInstance(appCtx)
            focus.isExternalMediaPlaying()
        }

        val previousTitle = lastLaunchedState?.title?.trim().orEmpty()
        val allowReplay = isExplicitReplayQuery(cleanQuery)
        val normalizedQuery = YouTubeSmartResolver.cleanQuery(cleanQuery).ifBlank { cleanQuery }

        // Fast-launch path: on real device calls (default HTTP fetcher, no test override), skip the
        // blocking 8s pre-launch HTML scrape and open YouTube search immediately with fast A11y tap.
        val skipPreLaunchScrape = fetcher === HttpUrlConnectionYouTubeFetcher && launcherOverride == null
        val resolved = if (skipPreLaunchScrape) {
            ResolvedYouTubeTarget(ok = false, error = "FAST_LAUNCH_NO_SCRAPE")
        } else {
            YouTubeSmartResolver.resolve(
                rawQuery = cleanQuery,
                startTimestampSec = startTimestampSec,
                fetcher = fetcher
            )
        }
        val pkg = resolveTargetPackage(appCtx, preferredBrowser)
        val browserLabel = when (pkg) {
            YouTubeSmartResolver.PKG_CHROME -> "chrome"
            YouTubeSmartResolver.PKG_BRAVE -> "brave"
            else -> "youtube_app"
        }

        val resolvedMatchesPrevious = !allowReplay &&
            previousTitle.isNotBlank() &&
            resolved.title.isNotBlank() &&
            isSameYouTubeTitle(resolved.title, previousTitle)

        if (resolved.ok && resolved.watchUrl.isNotBlank() && !resolvedMatchesPrevious) {
            val intent = buildFreshYouTubeWatchIntent(resolved.watchUrl, pkg)
            val launched = launcherOverride?.invoke(intent) ?: launchIntentSafe(appCtx, intent)
            if (launched) {
                val shouldVerifyLive = launcherOverride == null &&
                    pkg == YouTubeSmartResolver.PKG_YOUTUBE &&
                    JarvisAccessibilityService.isConnected(appCtx)
                val switchVerified = if (shouldVerifyLive) {
                    var verified = false
                    val deadlineMs = System.currentTimeMillis() + 2_200L
                    while (System.currentTimeMillis() < deadlineMs) {
                        kotlinx.coroutines.delay(200L)
                        val stNow = extractActiveYouTubeState(appCtx)
                        val isWatch = stNow.ok && stNow.isPlaying
                        if (verifyYouTubeSwitchOutcome(
                                previousTitle = previousTitle,
                                observedTitle = stNow.title,
                                transitionedToWatchPage = isWatch && (stNow.title.isBlank() || !isSameYouTubeTitle(stNow.title, previousTitle))
                            )
                        ) {
                            verified = true
                            break
                        }
                    }
                    verified
                } else {
                    true
                }

                if (switchVerified) {
                    val st = ActiveYouTubeState(
                        ok = true,
                        blockedReason = "",
                        videoId = resolved.videoId,
                        timestampSec = resolved.startTimestampSec,
                        browser = browserLabel,
                        title = resolved.title,
                        isPlaying = true,
                        updatedAtMs = System.currentTimeMillis(),
                        sourceDevice = "android"
                    )
                    lastLaunchedState = st
                    JarvisPipelineDiagnostics.recordYtAndroidPlay()
                    return YouTubePlayResult(
                        ok = true,
                        usedFallbackA11y = false,
                        packageUsed = pkg,
                        watchUrl = resolved.watchUrl,
                        videoId = resolved.videoId,
                        title = resolved.title,
                        message = "YouTube pe '${resolved.title.ifBlank { resolved.videoId }}' chala diya hai.",
                        state = st
                    )
                }
                // Direct watch intent didn't switch away from previous video — fall through to fresh search URI!
            }
        }

        // Fallback: Fresh YouTube search results URI with CLEAR_TOP + ad/mini-player/previousTitle-aware A11y picker
        val searchUrl = "https://www.youtube.com/results?search_query=${URLEncoder.encode(normalizedQuery, "UTF-8")}"
        val searchIntent = buildFreshYouTubeSearchIntent(
            cleanQuery = normalizedQuery,
            packageName = if (pkg == YouTubeSmartResolver.PKG_YOUTUBE) YouTubeSmartResolver.PKG_YOUTUBE else pkg
        )
        JarvisAccessibilityService.armYouTubeAutoPlay(normalizedQuery, previousTitle, allowReplay)
        val launchedSearch = launcherOverride?.invoke(searchIntent)
            ?: launchIntentSafe(appCtx, searchIntent)
            || launchIntentSafe(
                appCtx,
                buildFreshYouTubeSearchIntent(cleanQuery = normalizedQuery, packageName = null)
            )

        if (launchedSearch) {
            if (launcherOverride == null && JarvisAccessibilityService.isConnected(appCtx)) {
                val deadlineMs = System.currentTimeMillis() + FAST_A11Y_SEARCH_POLL_TIMEOUT_MS
                var confirmed = false
                while (System.currentTimeMillis() < deadlineMs) {
                    kotlinx.coroutines.delay(FAST_A11Y_SEARCH_POLL_INTERVAL_MS)
                    if (JarvisAccessibilityService.isYouTubeAutoPlayConfirmed()) {
                        confirmed = true
                        break
                    }
                    if (JarvisAccessibilityService.isYouTubeAutoPlayFinished()) {
                        break
                    }
                }
                if (confirmed) {
                    JarvisPipelineDiagnostics.recordYtAndroidA11yFallback()
                    val pickedTitle = JarvisAccessibilityService.getLastYouTubePickedTitle().ifBlank { normalizedQuery }
                    val st = ActiveYouTubeState(
                        ok = true,
                        blockedReason = "",
                        videoId = "",
                        timestampSec = 0,
                        browser = browserLabel,
                        title = pickedTitle,
                        isPlaying = true,
                        updatedAtMs = System.currentTimeMillis(),
                        sourceDevice = "android"
                    )
                    lastLaunchedState = st
                    return YouTubePlayResult(
                        ok = true,
                        usedFallbackA11y = true,
                        packageUsed = pkg,
                        watchUrl = searchUrl,
                        title = pickedTitle,
                        message = "YouTube pe '$pickedTitle' chala diya hai.",
                        state = st
                    )
                }
                return YouTubePlayResult(
                    ok = false,
                    usedFallbackA11y = true,
                    packageUsed = pkg,
                    watchUrl = searchUrl,
                    error = "SWITCH_NOT_VERIFIED",
                    message = "YouTube search khola hai par '$cleanQuery' play confirm nahi ho paya — ek baar phir bol do."
                )
            } else if (launcherOverride != null) {
                JarvisPipelineDiagnostics.recordYtAndroidA11yFallback()
                val st = ActiveYouTubeState(
                    ok = true,
                    blockedReason = "",
                    videoId = "",
                    timestampSec = 0,
                    browser = browserLabel,
                    title = normalizedQuery,
                    isPlaying = true,
                    updatedAtMs = System.currentTimeMillis(),
                    sourceDevice = "android"
                )
                lastLaunchedState = st
                return YouTubePlayResult(
                    ok = true,
                    usedFallbackA11y = true,
                    packageUsed = pkg,
                    watchUrl = searchUrl,
                    title = normalizedQuery,
                    message = "YouTube pe '$normalizedQuery' chala diya hai.",
                    state = st
                )
            }
            // AccessibilityService is OFF/disconnected on real device:
            // NEVER falsely report VERIFIED_SUCCESS / increment Play counter without verified playback!
            return YouTubePlayResult(
                ok = false,
                usedFallbackA11y = false,
                packageUsed = pkg,
                watchUrl = searchUrl,
                error = "NEEDS_USER_TAP",
                message = "YouTube search khol diya hai '$cleanQuery' ke liye — Accessibility OFF hai, isliye video tap karke play kar dijiye."
            )
        }
        return YouTubePlayResult(
            ok = false,
            error = resolved.error.ifBlank { "LAUNCH_FAILED" },
            message = "YouTube open nahi ho saka."
        )
    }

    private fun launchIntentSafe(context: Context, intent: Intent): Boolean {
        val safeIntent = Intent(intent).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        // Android 14-16 BAL-safe context preference: connected AccessibilityService -> caller Context
        val a11yCtx = JarvisAccessibilityService.getInstance()
        if (a11yCtx != null) {
            val startedViaA11y = runCatching {
                a11yCtx.startActivity(safeIntent)
                true
            }.getOrDefault(false)
            if (startedViaA11y) return true
        }
        return try {
            context.startActivity(safeIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Guard #2: Hands-free debounced Auto-Ad-Skip called from `JarvisAccessibilityService.onAccessibilityEvent`.
     * - Instant `0ms` early-return for non-YouTube packages
     * - Live read of SharedPreferences toggle (ON by default, controlled by Developer Vault)
     * - `>= 350ms` scan throttle + `>= 1200ms` post-tap cooldown
     * - Strict countdown guard + false-positive rejection
     */
    @JvmStatic
    fun handleAccessibilityEventForAutoAdSkip(
        context: Context,
        packageName: String?,
        rootProvider: () -> AccessibilityNodeInfo?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        // Strict YouTube-only lock: 0ms instant exit for Chrome, Brave, games, and every other app
        if (packageName != YouTubeSmartResolver.PKG_YOUTUBE) return false

        // Live toggle check (default ON; toggling in Developer Vault applies immediately)
        if (!YouTubeSmartPreferences.isAutoAdSkipEnabled(context)) return false

        // Post-tap cooldown prevents double-tapping an underlying ad link after Skip disappears
        if ((nowMs - lastAutoAdTapAtMs.get()) < AUTO_AD_SKIP_POST_TAP_COOLDOWN_MS) return false

        // Scan throttle protects CPU/battery during rapid scroll/content events
        val prevScan = lastAutoAdScanAtMs.get()
        if ((nowMs - prevScan) < AUTO_AD_SKIP_SCAN_THROTTLE_MS) return false
        if (!lastAutoAdScanAtMs.compareAndSet(prevScan, nowMs)) return false

        val root = rootProvider() ?: return false
        // Double-check active window package matches YouTube before scanning or clicking anything
        val rootPkg = root.packageName?.toString()
        if (rootPkg != YouTubeSmartResolver.PKG_YOUTUBE) return false

        // Zero main-thread sleep inside onAccessibilityEvent callback
        return skipAdFromTree(
            root = root,
            isAutoTrigger = true,
            nowMs = nowMs,
            verifyDisappearedAfterMs = 0L
        ).ok
    }

    @JvmStatic
    fun resetAutoAdSkipCooldownForTesting() {
        lastAutoAdScanAtMs.set(0L)
        lastAutoAdTapAtMs.set(0L)
        lastAutoAdGestureTapAtMs.set(0L)
    }

    private fun isYouTubeWatchPlayerPresent(root: AccessibilityNodeInfo): Boolean {
        var found = false
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || found) return
            val idLow = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            if (node.isVisibleToUser && (
                    idLow.endsWith(":id/watch_player") ||
                        idLow.endsWith(":id/player_view") ||
                        idLow.endsWith(":id/next_gen_watch_layout") ||
                        idLow.endsWith(":id/ad_overlay") ||
                        idLow.endsWith(":id/ad_player_overlay")
                    )
            ) {
                found = true
                return
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (found) return
            }
        }
        scan(root)
        return found
    }

    fun skipAdFromTree(
        root: AccessibilityNodeInfo?,
        isAutoTrigger: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        verifyDisappearedAfterMs: Long = 250L
    ): YouTubeControlResult {
        if (root == null) {
            return YouTubeControlResult(ok = false, action = "skip_ad", error = "NO_WINDOW_ROOT")
        }
        val rootPkg = root.packageName?.toString()
        if (isAutoTrigger && rootPkg != YouTubeSmartResolver.PKG_YOUTUBE) {
            return YouTubeControlResult(ok = false, action = "skip_ad", error = "NOT_YOUTUBE_WINDOW")
        }
        val watchPlayerPresent = if (isAutoTrigger) isYouTubeWatchPlayerPresent(root) else true

        var foundCountdown: String? = null
        var candidateSkip: AccessibilityNodeInfo? = null
        val candidateBounds = Rect()

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || candidateSkip != null) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val view = AdSkipNodeView(
                viewId = node.viewIdResourceName,
                text = node.text?.toString(),
                contentDescription = node.contentDescription?.toString(),
                visible = node.isVisibleToUser,
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom
            )
            val eval = evaluateAdSkipCandidate(view)
            when (eval) {
                AdSkipEvaluation.COUNTDOWN_ACTIVE -> {
                    foundCountdown = view.label
                }
                AdSkipEvaluation.TAP_SKIP -> {
                    if (isAutoTrigger) {
                        val idMatched = YouTubeSmartResolver.isSkipAdViewId(view.viewId)
                        val explicitAdLabel = YouTubeSmartResolver.isExplicitAdSkipLabel(view.label)
                        // On auto-trigger: require verified YouTube ad-skip view ID OR explicit ad-skip
                        // label inside a visible YouTube video watch player (never bare "Skip" buttons!).
                        val safeAutoSkip = idMatched || (watchPlayerPresent && explicitAdLabel)
                        if (!safeAutoSkip) {
                            // Keep walking children in case a real ad-skip button sits deeper
                        } else {
                            candidateSkip = node
                            candidateBounds.set(rect)
                            return
                        }
                    } else {
                        candidateSkip = node
                        candidateBounds.set(rect)
                        return
                    }
                }
                AdSkipEvaluation.REJECTED -> Unit
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (candidateSkip != null) return
            }
        }

        scan(root)
        val skipNode = candidateSkip
        if (skipNode != null) {
            var methodUsed = if (isAutoTrigger) "a11y_auto" else "a11y_manual"
            var dispatched = clickNodeOrParent(skipNode)
            if (dispatched && verifyDisappearedAfterMs > 0L) {
                runCatching { Thread.sleep(verifyDisappearedAfterMs.coerceAtMost(400L)) }
                val afterRoot = JarvisAccessibilityService.getInstance()?.rootInActiveWindow
                val stillPresent = if (afterRoot != null) hasActiveSkipAdNode(afterRoot) else false
                if (stillPresent) {
                    dispatched = false
                }
            }

            if (!dispatched && candidateBounds.width() > 0 && candidateBounds.height() > 0) {
                val prevGesture = lastAutoAdGestureTapAtMs.get()
                if ((nowMs - prevGesture) >= AUTO_AD_SKIP_GESTURE_FALLBACK_COOLDOWN_MS &&
                    lastAutoAdGestureTapAtMs.compareAndSet(prevGesture, nowMs)
                ) {
                    val cx = candidateBounds.exactCenterX()
                    val cy = candidateBounds.exactCenterY()
                    val gestureOk = JarvisAccessibilityService.getInstance()?.dispatchTapGesture(cx, cy, 55L) == true
                    if (gestureOk) {
                        if (verifyDisappearedAfterMs > 0L) {
                            runCatching { Thread.sleep(verifyDisappearedAfterMs.coerceAtMost(400L)) }
                            val afterGestureRoot = JarvisAccessibilityService.getInstance()?.rootInActiveWindow
                            dispatched = afterGestureRoot == null || !hasActiveSkipAdNode(afterGestureRoot)
                        } else {
                            dispatched = true
                        }
                        if (dispatched) {
                            methodUsed = if (isAutoTrigger) "a11y_auto_gesture" else "a11y_manual_gesture"
                        }
                    }
                }
            }

            if (dispatched) {
                lastAutoAdTapAtMs.set(nowMs)
                if (isAutoTrigger) {
                    JarvisPipelineDiagnostics.recordYtAndroidAutoAdSkip()
                } else {
                    JarvisPipelineDiagnostics.recordYtAndroidAdSkip()
                }
                return YouTubeControlResult(
                    ok = true,
                    action = "skip_ad",
                    method = methodUsed,
                    message = "Ad skip kar diya hai."
                )
            }
            return YouTubeControlResult(
                ok = false,
                action = "skip_ad",
                method = "skip_not_verified",
                error = "SKIP_TAP_NOT_VERIFIED",
                message = "Skip button mila par ad skip verify nahi ho paya."
            )
        }

        if (foundCountdown != null) {
            JarvisPipelineDiagnostics.recordYtAndroidCountdownGuard()
            return YouTubeControlResult(
                ok = false,
                action = "skip_ad",
                method = "countdown_guard",
                error = ActiveYouTubeState.ERROR_AD_COUNTDOWN_ACTIVE,
                message = "Abhi ad countdown chal raha hai, button aate hi skip karunga."
            )
        }

        return YouTubeControlResult(ok = false, action = "skip_ad", error = "NO_SKIP_BUTTON_FOUND")
    }

    private fun clickNodeOrParent(start: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = start
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable && cur.isEnabled) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            cur = cur.parent
            hops++
        }
        return false
    }

    fun getActiveYouTubeMediaController(context: Context): MediaController? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return null
        return runCatching {
            val msm = context.applicationContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return null
            val component = ComponentName(context.applicationContext, JarvisNotificationListenerService::class.java)
            val sessions = msm.getActiveSessions(component)
            sessions.firstOrNull { it.packageName in YouTubeSmartResolver.SUPPORTED_PACKAGES }
        }.getOrNull()
    }

    fun controlActivePlayback(
        context: Context,
        action: String,
        seconds: Double? = null,
        timestampSec: Int? = null,
        controllerOverride: MediaController? = null,
        rootOverride: AccessibilityNodeInfo? = null,
        a11yOverride: JarvisAccessibilityService? = null
    ): YouTubeControlResult {
        val appCtx = context.applicationContext
        val act = action.trim().lowercase(Locale.ROOT).replace("-", "_")
        val controller = controllerOverride ?: getActiveYouTubeMediaController(appCtx)
        val a11y = a11yOverride ?: JarvisAccessibilityService.getInstance()
        val root = rootOverride ?: a11y?.rootInActiveWindow

        when (act) {
            "skip_ad", "ad_skip" -> return skipAdFromTree(root, isAutoTrigger = false)

            "next", "next_video", "skip_video", "video_next" -> {
                if (controller != null) {
                    runCatching {
                        controller.transportControls.skipToNext()
                        JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                        return YouTubeControlResult(ok = true, action = "next_video", method = "media_session", message = "Agli video chala di hai.")
                    }
                }
                if (tryClickA11yLabel(root, listOf("next video", "next", "अगला वीडियो", "পরবর্তী ভিডিও"))) {
                    JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                    return YouTubeControlResult(ok = true, action = "next_video", method = "a11y_hud", message = "Agli video chala di hai.")
                }
                dispatchMediaKey(appCtx, KeyEvent.KEYCODE_MEDIA_NEXT)
                JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                return YouTubeControlResult(ok = true, action = "next_video", method = "media_key", message = "Agli video chala di hai.")
            }

            "prev", "previous", "prev_video", "previous_video", "video_prev" -> {
                if (controller != null) {
                    runCatching {
                        controller.transportControls.skipToPrevious()
                        JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                        return YouTubeControlResult(ok = true, action = "prev_video", method = "media_session", message = "Pichli video chala di hai.")
                    }
                }
                if (tryClickA11yLabel(root, listOf("previous video", "previous", "पिछला वीडियो", "পূর্ববর্তী ভিডিও"))) {
                    JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                    return YouTubeControlResult(ok = true, action = "prev_video", method = "a11y_hud", message = "Pichli video chala di hai.")
                }
                dispatchMediaKey(appCtx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                JarvisPipelineDiagnostics.recordYtAndroidVideoSkipNextPrev()
                return YouTubeControlResult(ok = true, action = "prev_video", method = "media_key", message = "Pichli video chala di hai.")
            }

            "fullscreen", "full_screen", "enter_fullscreen", "exit_fullscreen", "toggle_fullscreen" -> {
                if (tryClickFullscreenControl(root)) {
                    return YouTubeControlResult(
                        ok = true,
                        action = "fullscreen",
                        method = "a11y_hud",
                        message = "YouTube fullscreen toggle kar diya hai."
                    )
                }
                val isA11yMissing = root == null
                return YouTubeControlResult(
                    ok = false,
                    action = "fullscreen",
                    method = if (isA11yMissing) "a11y_unavailable" else "a11y_button_missing",
                    error = "NEEDS_USER_TAP",
                    message = if (isA11yMissing) {
                        "Accessibility active nahi hai — player par Fullscreen button tap karein."
                    } else {
                        "Fullscreen control screen par nahi mila — video player par tap karke Fullscreen dabaiye."
                    }
                )
            }

            "seek", "seek_forward", "forward", "seek_backward", "backward", "rewind", "seek_to" -> {
                val deltaSec = when {
                    act == "seek_to" && timestampSec != null -> null
                    seconds != null -> if (act.contains("back") || act == "rewind") -kotlin.math.abs(seconds) else kotlin.math.abs(seconds)
                    act.contains("back") || act == "rewind" -> -10.0
                    else -> 10.0
                }
                if (controller != null) {
                    val ps = controller.playbackState
                    val playing = ps?.state == PlaybackState.STATE_PLAYING
                    val currentMs = if (ps != null) {
                        extrapolatePlaybackPositionMs(
                            statePositionMs = ps.position,
                            lastPositionUpdateTimeElapsedMs = ps.lastPositionUpdateTime,
                            playbackSpeed = ps.playbackSpeed,
                            isPlaying = playing
                        )
                    } else 0L
                    val targetMs = if (deltaSec == null) {
                        (timestampSec ?: 0).coerceAtLeast(0) * 1000L
                    } else {
                        (currentMs + (deltaSec * 1000.0).toLong()).coerceAtLeast(0L)
                    }
                    runCatching {
                        controller.transportControls.seekTo(targetMs)
                        JarvisPipelineDiagnostics.recordYtAndroidMediaSessionSeek()
                        return YouTubeControlResult(
                            ok = true,
                            action = act,
                            method = "media_session_extrapolated",
                            timestampSec = (targetMs / 1000L).toInt(),
                            message = "Video ko ${(targetMs / 1000L).toInt()}s par seek kar diya hai."
                        )
                    }
                }
                // Mobile-web controls fallback
                val webLabels = if ((deltaSec ?: 10.0) >= 0) {
                    listOf("fast forward", "forward 10", "seek forward", "10 seconds forward")
                } else {
                    listOf("rewind", "back 10", "seek backward", "10 seconds back")
                }
                if (tryClickA11yLabel(root, webLabels)) {
                    JarvisPipelineDiagnostics.recordYtAndroidWebControlSeek()
                    return YouTubeControlResult(ok = true, action = act, method = "web_control_a11y", message = "Video seek kar diya hai.")
                }
                // Real calibrated double-tap Accessibility gesture fallback on YouTube player
                if (a11y == null) {
                    return YouTubeControlResult(
                        ok = false,
                        action = act,
                        method = "a11y_unavailable",
                        error = "NEEDS_USER_TAP",
                        message = "MediaSession aur Accessibility dono unavailable hain — video par double-tap karke seek karein."
                    )
                }
                val screenSize = runCatching { a11y.getRealScreenSize() }.getOrNull()
                val width = (screenSize?.getOrNull(0) ?: 1080).coerceAtLeast(360)
                val height = (screenSize?.getOrNull(1) ?: 2400).coerceAtLeast(640)
                val isForward = (deltaSec ?: 10.0) >= 0.0
                val tapX = if (isForward) width * 0.78f else width * 0.22f
                val tapY = if (width > height) height * 0.45f else height * 0.22f
                val firstTap = runCatching { a11y.dispatchTapGesture(tapX, tapY, 45L) }.getOrDefault(false)
                if (firstTap) {
                    SystemClock.sleep(75L)
                }
                val secondTap = firstTap && runCatching { a11y.dispatchTapGesture(tapX, tapY, 45L) }.getOrDefault(false)
                if (secondTap) {
                    JarvisPipelineDiagnostics.recordYtAndroidGestureSeek()
                    return YouTubeControlResult(
                        ok = true,
                        action = act,
                        method = "gesture_double_tap",
                        message = "YouTube player par double-tap seek kar diya hai."
                    )
                }
                return YouTubeControlResult(
                    ok = false,
                    action = act,
                    method = "gesture_double_tap_failed",
                    error = "FAILED",
                    message = "YouTube player par double-tap seek gesture dispatch nahi ho paya."
                )
            }

            "play" -> {
                controller?.transportControls?.play() ?: dispatchMediaKey(appCtx, KeyEvent.KEYCODE_MEDIA_PLAY)
                return YouTubeControlResult(ok = true, action = "play", method = if (controller != null) "media_session" else "media_key")
            }

            "pause" -> {
                controller?.transportControls?.pause() ?: dispatchMediaKey(appCtx, KeyEvent.KEYCODE_MEDIA_PAUSE)
                return YouTubeControlResult(ok = true, action = "pause", method = if (controller != null) "media_session" else "media_key")
            }

            "play_pause", "toggle_play" -> {
                if (controller != null) {
                    if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) controller.transportControls.pause()
                    else controller.transportControls.play()
                } else {
                    dispatchMediaKey(appCtx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
                return YouTubeControlResult(ok = true, action = "play_pause", method = if (controller != null) "media_session" else "media_key")
            }

            "mute", "unmute", "toggle_mute" -> {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
                return YouTubeControlResult(ok = true, action = act, method = "audio_manager")
            }

            else -> return YouTubeControlResult(ok = false, action = act, error = "UNKNOWN_YOUTUBE_CONTROL:$act")
        }
    }

    private fun tryClickFullscreenControl(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val labels = listOf(
            "enter fullscreen",
            "exit fullscreen",
            "full screen",
            "fullscreen",
            "फुलस्क्रीन",
            "पूरी स्क्रीन",
            "ফুলস্ক্রিন"
        )
        var hit: AccessibilityNodeInfo? = null
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || hit != null) return
            val viewId = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim().lowercase(Locale.ROOT)
            val isFullscreenId = viewId.endsWith("fullscreen_button") ||
                viewId.contains(":id/fullscreen") ||
                viewId.contains("player_fullscreen")
            val isFullscreenLabel = combined.isNotEmpty() && labels.any { combined.contains(it) }
            if (node.isVisibleToUser && (isFullscreenId || isFullscreenLabel)) {
                hit = node
                return
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (hit != null) return
            }
        }
        scan(root)
        return hit?.let { clickNodeOrParent(it) } ?: false
    }

    private fun tryClickA11yLabel(root: AccessibilityNodeInfo?, labels: List<String>): Boolean {
        if (root == null) return false
        var hit: AccessibilityNodeInfo? = null
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || hit != null) return
            val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim().lowercase(Locale.ROOT)
            if (combined.isNotEmpty() && node.isVisibleToUser && labels.any { combined.contains(it) }) {
                hit = node
                return
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (hit != null) return
            }
        }
        scan(root)
        return hit?.let { clickNodeOrParent(it) } ?: false
    }

    private fun dispatchMediaKey(context: Context, keyCode: Int) {
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    fun extractActiveYouTubeState(
        context: Context,
        controllerOverride: MediaController? = null,
        windowTitleOverride: String? = null,
        urlOverride: String? = null,
        incognitoOverride: Boolean = false
    ): ActiveYouTubeState {
        JarvisPipelineDiagnostics.recordYtAndroidStateExtraction()
        val nowMs = System.currentTimeMillis()
        val controller = controllerOverride ?: getActiveYouTubeMediaController(context)
        val pkg = controller?.packageName ?: lastLaunchedState?.browser ?: YouTubeSmartResolver.PKG_YOUTUBE
        val browserLabel = when (pkg) {
            YouTubeSmartResolver.PKG_CHROME, "chrome" -> "chrome"
            YouTubeSmartResolver.PKG_BRAVE, "brave" -> "brave"
            "edge" -> "edge"
            else -> "youtube_app"
        }
        val title = windowTitleOverride ?: controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val url = urlOverride.orEmpty()

        // Privacy lock: Incognito / Private browsing NEVER leaks videoId or title
        if (YouTubeSmartResolver.isIncognitoContext(title = title, url = url, incognitoFlag = incognitoOverride)) {
            return ActiveYouTubeState(
                ok = false,
                blockedReason = ActiveYouTubeState.BLOCKED_INCOGNITO,
                videoId = "",
                timestampSec = 0,
                browser = browserLabel,
                title = "",
                isPlaying = false,
                updatedAtMs = nowMs,
                sourceDevice = "android"
            )
        }

        if (controller != null) {
            val ps = controller.playbackState
            val isPlaying = ps?.state == PlaybackState.STATE_PLAYING
            val posMs = if (ps != null) {
                extrapolatePlaybackPositionMs(
                    statePositionMs = ps.position,
                    lastPositionUpdateTimeElapsedMs = ps.lastPositionUpdateTime,
                    playbackSpeed = ps.playbackSpeed,
                    isPlaying = isPlaying
                )
            } else 0L
            val metaVid = YouTubeSmartResolver.extractVideoIdFromUrl(url)
                ?: YouTubeSmartResolver.extractVideoIdFromUrl(controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID))
                ?: lastLaunchedState?.videoId.orEmpty()
            return ActiveYouTubeState(
                ok = metaVid.isNotEmpty() || title.isNotEmpty(),
                blockedReason = if (metaVid.isNotEmpty() || title.isNotEmpty()) "" else ActiveYouTubeState.BLOCKED_NO_ACTIVE_SESSION,
                videoId = metaVid,
                timestampSec = (posMs / 1000L).toInt(),
                browser = browserLabel,
                title = title.take(180),
                isPlaying = isPlaying,
                updatedAtMs = nowMs,
                sourceDevice = "android"
            )
        }

        val last = lastLaunchedState
        if (last != null && last.ok) {
            return last.copy(updatedAtMs = nowMs, sourceDevice = "android", blockedReason = "")
        }
        return ActiveYouTubeState(
            ok = false,
            blockedReason = ActiveYouTubeState.BLOCKED_NO_ACTIVE_SESSION,
            videoId = "",
            timestampSec = 0,
            browser = browserLabel,
            title = "",
            isPlaying = false,
            updatedAtMs = nowMs,
            sourceDevice = "android"
        )
    }

    /**
     * Guard #3: Dispatches `"PC pe ..."` YouTube RPCs cleanly over `ZeroTouchPcTunnel`.
     */
    suspend fun routePcYouTubeCommand(
        context: Context,
        cmd: ParsedPcYouTubeCommand,
        tunnelOverride: ZeroTouchPcTunnel? = null
    ): JSONObject {
        val tunnel = tunnelOverride ?: ZeroTouchPcTunnel.getInstance(context.applicationContext)
        val args = JSONObject().apply {
            when (cmd.rpcMethod) {
                "sky_youtube_play" -> {
                    put("query", cmd.query)
                    if (cmd.browser.isNotBlank()) put("browser", cmd.browser)
                    if (cmd.startTimestampSec != null) put("startTimestampSec", cmd.startTimestampSec)
                }
                "sky_youtube_control" -> {
                    put("action", cmd.controlAction)
                    if (cmd.seconds != null) put("seconds", cmd.seconds)
                    if (cmd.startTimestampSec != null) put("timestampSec", cmd.startTimestampSec)
                }
            }
        }
        if (!tunnel.isConnectedNow()) {
            tunnel.triggerZeroTouchReconnect("pc_youtube_offline")
            return com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                "sky_youtube",
                JSONObject().apply {
                    put("ok", false)
                    put("status", "PC_OFFLINE")
                    put("error", "PC_TUNNEL_UNAVAILABLE")
                    put("message", "PC abhi offline ya disconnected hai — pehle PC daemon connect karein.")
                }
            )
        }
        val resp = tunnel.sendSkyRpc(cmd.rpcMethod, args, timeoutMs = 8_000L)
        return if (resp != null) {
            com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded("sky_youtube", resp)
        } else {
            val statusStr = if (tunnel.isConnectedNow()) "TIMEOUT" else "PC_OFFLINE"
            com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                "sky_youtube",
                JSONObject().apply {
                    put("ok", false)
                    put("status", statusStr)
                    put("error", if (statusStr == "TIMEOUT") "TIMEOUT" else "PC_TUNNEL_UNAVAILABLE")
                    put(
                        "message",
                        if (statusStr == "TIMEOUT") {
                            "PC ne time par response nahi diya."
                        } else {
                            "PC se tunnel connect nahi hai."
                        }
                    )
                }
            )
        }
    }
}
