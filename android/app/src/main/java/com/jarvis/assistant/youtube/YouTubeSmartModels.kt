package com.jarvis.assistant.youtube

import android.content.Context
import androidx.annotation.Keep
import org.json.JSONObject

/**
 * Symmetrical 5-mode YouTube intent taxonomy matching `pc_daemon/sky/youtube_smart_engine.py`.
 */
@Keep
enum class YouTubeIntentMode(val wireValue: String) {
    EXACT_VIDEO("EXACT_VIDEO"),
    CREATOR_LATEST("CREATOR_LATEST"),
    EXPLICIT_PLAYLIST("EXPLICIT_PLAYLIST"),
    EXPLICIT_SHORTS("EXPLICIT_SHORTS"),
    EXPLICIT_LIVE("EXPLICIT_LIVE")
}

/**
 * Canonical cross-platform YouTube state shared 1:1 between PC and Android.
 * When Incognito/InPrivate is active, `ok=false`, `blockedReason="INCOGNITO_BLOCKED"`,
 * and `videoId`/`title` are strictly empty.
 */
@Keep
data class ActiveYouTubeState(
    val ok: Boolean,
    val blockedReason: String = "",
    val videoId: String = "",
    val timestampSec: Int = 0,
    val browser: String = "youtube_app",
    val title: String = "",
    val isPlaying: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val sourceDevice: String = "android"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("blockedReason", blockedReason)
        put("videoId", videoId)
        put("timestampSec", timestampSec.coerceAtLeast(0))
        put("browser", browser)
        put("title", title)
        put("isPlaying", isPlaying)
        put("updatedAtMs", updatedAtMs)
        put("sourceDevice", "android")
    }

    companion object {
        const val BLOCKED_INCOGNITO = "INCOGNITO_BLOCKED"
        const val BLOCKED_NO_ACTIVE_SESSION = "NO_ACTIVE_SESSION"
        const val ERROR_AD_COUNTDOWN_ACTIVE = "AD_COUNTDOWN_ACTIVE"

        fun fromJson(obj: JSONObject): ActiveYouTubeState = ActiveYouTubeState(
            ok = obj.optBoolean("ok", false),
            blockedReason = obj.optString("blockedReason", ""),
            videoId = obj.optString("videoId", ""),
            timestampSec = obj.optInt("timestampSec", 0).coerceAtLeast(0),
            browser = obj.optString("browser", "youtube_app"),
            title = obj.optString("title", ""),
            isPlaying = obj.optBoolean("isPlaying", false),
            updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
            sourceDevice = obj.optString("sourceDevice", "android")
        )
    }
}

@Keep
data class YouTubeCandidate(
    val videoId: String,
    val title: String = "",
    val channel: String = "",
    val durationText: String = "",
    val isLive: Boolean = false,
    val isShort: Boolean = false,
    val isPlaylist: Boolean = false,
    val playlistId: String = ""
)

@Keep
data class ResolvedYouTubeTarget(
    val ok: Boolean,
    val videoId: String = "",
    val watchUrl: String = "",
    val title: String = "",
    val intentMode: YouTubeIntentMode = YouTubeIntentMode.EXACT_VIDEO,
    val playlistId: String = "",
    val startTimestampSec: Int = 0,
    val playlistHijacksRejected: Int = 0,
    val resolverSource: String = "",
    val error: String = ""
)

@Keep
data class YouTubePlayResult(
    val ok: Boolean,
    val usedFallbackA11y: Boolean = false,
    val routedToPc: Boolean = false,
    val packageUsed: String = "",
    val watchUrl: String = "",
    val videoId: String = "",
    val title: String = "",
    val message: String = "",
    val error: String = "",
    val state: ActiveYouTubeState? = null
) {
    fun toToolJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("usedFallbackA11y", usedFallbackA11y)
        put("routedToPc", routedToPc)
        put("packageUsed", packageUsed)
        put("watchUrl", watchUrl)
        put("videoId", videoId)
        put("title", title)
        put("message", message)
        if (error.isNotBlank()) put("error", error)
        if (state != null) put("state", state.toJson())
    }
}

@Keep
data class YouTubeControlResult(
    val ok: Boolean,
    val action: String = "",
    val method: String = "",
    val routedToPc: Boolean = false,
    val timestampSec: Int = 0,
    val message: String = "",
    val error: String = ""
) {
    fun toToolJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("action", action)
        put("method", method)
        put("routedToPc", routedToPc)
        put("timestampSec", timestampSec)
        put("message", message)
        if (error.isNotBlank()) put("error", error)
        if (!ok && error == "NEEDS_USER_TAP") {
            put("status", "NEEDS_USER_TAP")
        }
    }
}

@Keep
data class ParsedPcYouTubeCommand(
    val rpcMethod: String, // sky_youtube_play | sky_youtube_control | sky_youtube_state
    val query: String = "",
    val browser: String = "",
    val controlAction: String = "",
    val seconds: Double? = null,
    val startTimestampSec: Int? = null
)

/**
 * SharedPreferences single source of truth for YouTube Auto-Ad-Skip toggle.
 * Stored inside `jarvis_native_sync_prefs` so SQLite v23 stays 100% untouched AND
 * `JarvisAccessibilityService.onAccessibilityEvent` reads live updates synchronously with zero restart.
 * Confirmed by user: DEFAULT ON (`true`), toggleable from Developer Vault.
 */
object YouTubeSmartPreferences {
    const val PREFS_NAME = "jarvis_native_sync_prefs"
    const val KEY_AUTO_AD_SKIP_ENABLED = "youtube_auto_ad_skip_enabled"

    @JvmStatic
    fun isAutoAdSkipEnabled(context: Context): Boolean {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_AD_SKIP_ENABLED, true)
        } catch (_: Exception) {
            true
        }
    }

    @JvmStatic
    fun setAutoAdSkipEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_AD_SKIP_ENABLED, enabled)
                .apply()
        } catch (_: Exception) {
        }
    }
}
