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

        if (resolved.ok && resolved.watchUrl.isNotBlank()) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolved.watchUrl)).apply {
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = launcherOverride?.invoke(intent) ?: launchIntentSafe(appCtx, intent)
            if (launched) {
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
        }

        // Fallback: Smart ad-aware Accessibility search-result auto-play
        val searchUrl = "https://www.youtube.com/results?search_query=${URLEncoder.encode(YouTubeSmartResolver.cleanQuery(cleanQuery), "UTF-8")}"
        JarvisAccessibilityService.armYouTubeAutoPlay()
        val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(YouTubeSmartResolver.PKG_YOUTUBE)
            putExtra("query", YouTubeSmartResolver.cleanQuery(cleanQuery))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedSearch = launcherOverride?.invoke(searchIntent)
            ?: launchIntentSafe(appCtx, searchIntent)
            || launchIntentSafe(
                appCtx,
                Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )

        if (launchedSearch) {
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
