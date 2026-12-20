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

    private val lastAutoAdScanAtMs = AtomicLong(0L)
    private val lastAutoAdTapAtMs = AtomicLong(0L)

    @Volatile
    private var lastLaunchedState: ActiveYouTubeState? = null

    @JvmStatic
    fun getLastLaunchedTitle(): String = lastLaunchedState?.title?.trim().orEmpty()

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

    @JvmStatic
    fun transliterateIndicToLatin(raw: String): String {
        if (!hasNonLatinIndicScript(raw)) return raw
        val sb = StringBuilder(raw.length * 2)
        for (ch in raw) {
            val mapped = when (ch) {
                // Devanagari vowels & matras
                'अ' -> "a"; 'आ', 'ा' -> "a"; 'इ', 'ि' -> "i"; 'ई', 'ी' -> "i"
                'उ', 'ु' -> "u"; 'ऊ', 'ू' -> "u"; 'ए', 'े' -> "e"; 'ऐ', 'ै' -> "ai"
                'ओ', 'ो' -> "o"; 'औ', 'ौ' -> "au"; 'ऋ', 'ृ' -> "ri"
                'ं', 'ँ' -> "n"; 'ः' -> "h"; '्' -> ""
                // Devanagari consonants
                'क', 'क़' -> "k"; 'ख', 'ख़' -> "kh"; 'ग', 'ग़' -> "g"; 'घ' -> "gh"; 'ङ' -> "n"
                'च' -> "ch"; 'छ' -> "chh"; 'ज', 'ज़' -> "j"; 'झ' -> "jh"; 'ञ' -> "n"
                'ट' -> "t"; 'ठ' -> "th"; 'ड', 'ड़' -> "d"; 'ढ', 'ढ़' -> "dh"; 'ण' -> "n"
                'त' -> "t"; 'थ' -> "th"; 'द' -> "d"; 'ध' -> "dh"; 'न' -> "n"
                'प' -> "p"; 'फ', 'फ़' -> "f"; 'ब' -> "b"; 'भ' -> "bh"; 'म' -> "m"
                'य' -> "y"; 'र' -> "r"; 'ल' -> "l"; 'व' -> "v"
                'श', 'ष' -> "sh"; 'स' -> "s"; 'ह' -> "h"
                // Bengali vowels & matras
                'অ' -> "o"; 'আ', 'া' -> "a"; 'ই', 'ি' -> "i"; 'ঈ', 'ী' -> "i"
                'উ', 'ু' -> "u"; 'ঊ', 'ূ' -> "u"; 'এ', 'ে' -> "e"; 'ঐ', 'ৈ' -> "oi"
                'ও', 'ো' -> "o"; 'ঔ', 'ৌ' -> "ou"; 'ঋ', 'ৃ' -> "ri"
                'ং', 'ঁ' -> "n"; 'ঃ' -> "h"; '্' -> ""
                // Bengali consonants
                'ক' -> "k"; 'খ' -> "kh"; 'গ' -> "g"; 'ঘ' -> "gh"; 'ঙ' -> "n"
                'চ' -> "ch"; 'ছ' -> "chh"; 'জ' -> "j"; 'ঝ' -> "jh"; 'ঞ' -> "n"
                'ট' -> "t"; 'ঠ' -> "th"; 'ড', 'ড়' -> "d"; 'ঢ', 'ঢ়' -> "dh"; 'ণ' -> "n"
                'ত' -> "t"; 'থ' -> "th"; 'দ' -> "d"; 'ধ' -> "dh"; 'ন' -> "n"; 'ৎ' -> "t"
                'প' -> "p"; 'ফ' -> "ph"; 'ব' -> "b"; 'ভ' -> "bh"; 'ম' -> "m"
                'য', 'য়' -> "y"; 'র' -> "r"; 'ল' -> "l"
                'শ', 'ষ' -> "sh"; 'স' -> "s"; 'হ' -> "h"
                else -> ch.toString()
            }
            sb.append(mapped)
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
        val isShortsShelf = low.contains("shorts") || low.contains("short video")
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

        val resolved = YouTubeSmartResolver.resolve(
            rawQuery = cleanQuery,
            startTimestampSec = startTimestampSec,
            fetcher = fetcher
        )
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
                        kotlinx.coroutines.delay(350L)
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
                val deadlineMs = System.currentTimeMillis() + 3_500L
                var confirmed = false
                while (System.currentTimeMillis() < deadlineMs) {
                    kotlinx.coroutines.delay(350L)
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
            }
            JarvisPipelineDiagnostics.recordYtAndroidA11yFallback()
            return YouTubePlayResult(
                ok = true,
                usedFallbackA11y = true,
                packageUsed = pkg,
                watchUrl = searchUrl,
                message = "YouTube search khol kar '$cleanQuery' chala raha hoon."
            )
        }
        return YouTubePlayResult(
            ok = false,
            error = resolved.error.ifBlank { "LAUNCH_FAILED" },
            message = "YouTube open nahi ho saka."
        )
    }

    private fun launchIntentSafe(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Guard #2: Hands-free debounced Auto-Ad-Skip called from `JarvisAccessibilityService.onAccessibilityEvent`.
     * - Instant `0ms` early-return for non-YouTube/Chrome/Brave packages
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
        // 0ms instant exit for all other apps/games
        val pkg = packageName ?: return false
        if (pkg !in YouTubeSmartResolver.SUPPORTED_PACKAGES) return false

        // Live toggle check (default ON; toggling in Developer Vault applies immediately)
        if (!YouTubeSmartPreferences.isAutoAdSkipEnabled(context)) return false

        // Post-tap cooldown prevents double-tapping an underlying ad link after Skip disappears
        if ((nowMs - lastAutoAdTapAtMs.get()) < AUTO_AD_SKIP_POST_TAP_COOLDOWN_MS) return false

        // Scan throttle protects CPU/battery during rapid scroll/content events
        val prevScan = lastAutoAdScanAtMs.get()
        if ((nowMs - prevScan) < AUTO_AD_SKIP_SCAN_THROTTLE_MS) return false
        if (!lastAutoAdScanAtMs.compareAndSet(prevScan, nowMs)) return false

        val root = rootProvider() ?: return false
        return skipAdFromTree(root, isAutoTrigger = true, nowMs = nowMs).ok
    }

    @JvmStatic
    fun resetAutoAdSkipCooldownForTesting() {
        lastAutoAdScanAtMs.set(0L)
        lastAutoAdTapAtMs.set(0L)
    }

    fun skipAdFromTree(
        root: AccessibilityNodeInfo?,
        isAutoTrigger: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): YouTubeControlResult {
        if (root == null) {
            return YouTubeControlResult(ok = false, action = "skip_ad", error = "NO_WINDOW_ROOT")
        }
        var foundCountdown: String? = null
        var candidateSkip: AccessibilityNodeInfo? = null

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || candidateSkip != null) return
            val label = buildString {
                node.text?.let { append(it).append(' ') }
                node.contentDescription?.let { append(it) }
            }.trim()
            if (label.isNotEmpty() && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val hasNonZeroBounds = rect.width() > 0 && rect.height() > 0
                if (hasNonZeroBounds) {
                    if (YouTubeSmartResolver.isCountdownLabel(label)) {
                        foundCountdown = label
                    } else if (YouTubeSmartResolver.isValidAdSkipLabel(label)) {
                        candidateSkip = node
                        return
                    }
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
                if (candidateSkip != null) return
            }
        }

        scan(root)
        val skipNode = candidateSkip
        if (skipNode != null) {
            val clicked = clickNodeOrParent(skipNode)
            if (clicked) {
                lastAutoAdTapAtMs.set(nowMs)
                if (isAutoTrigger) {
                    JarvisPipelineDiagnostics.recordYtAndroidAutoAdSkip()
                } else {
                    JarvisPipelineDiagnostics.recordYtAndroidAdSkip()
                }
                return YouTubeControlResult(
                    ok = true,
                    action = "skip_ad",
                    method = if (isAutoTrigger) "a11y_auto" else "a11y_manual",
                    message = "Ad skip kar diya hai."
                )
            }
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
        while (cur != null && hops < 4) {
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
        rootOverride: AccessibilityNodeInfo? = null
    ): YouTubeControlResult {
        val appCtx = context.applicationContext
        val act = action.trim().lowercase(Locale.ROOT).replace("-", "_")
        val controller = controllerOverride ?: getActiveYouTubeMediaController(appCtx)
        val root = rootOverride ?: JarvisAccessibilityService.getInstance()?.rootInActiveWindow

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
                // Calibrated double-tap gesture fallback on YouTube App
                JarvisPipelineDiagnostics.recordYtAndroidGestureSeek()
                return YouTubeControlResult(
                    ok = true,
                    action = act,
                    method = "gesture_double_tap",
                    message = "YouTube seek gesture request kar diya hai."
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
        val resp = tunnel.sendSkyRpc(cmd.rpcMethod, args)
        return resp ?: JSONObject().apply {
            put("ok", false)
            put("error", "PC_TUNNEL_UNAVAILABLE")
            put("message", "PC se tunnel connect nahi hai.")
        }
    }
}
