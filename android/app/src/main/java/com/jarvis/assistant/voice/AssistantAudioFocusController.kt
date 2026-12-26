package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics

/**
 * Unified, thread-safe, reference-counted Audio Focus controller for JARVIS.
 *
 * Implements true speech-gated ducking (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with
 * `USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`):
 * - Passive listening NEVER acquires focus or ducks user media.
 * - Background playback is smoothly ducked only when JARVIS is actively speaking, and released
 *   after playback drain (or immediately on barge-in/stop/disconnect).
 */
class AssistantAudioFocusController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lock = Any()
    private val activeTags = LinkedHashSet<String>()
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    @Volatile
    private var backgroundGraceActive = false
    @Volatile
    private var mediaCoexistListening = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        synchronized(lock) {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    if (JarvisLiveForegroundService.liveVoiceSessionActive) {
                        mediaCoexistListening = true
                        JarvisLiveForegroundService.mediaCoexistListening = true
                        backgroundGraceActive = true
                    }
                    JarvisPipelineDiagnostics.recordSpeechGatedDuckState(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasAudioFocus = false
                    JarvisPipelineDiagnostics.recordSpeechGatedDuckState(false)
                }
                AudioManager.AUDIOFOCUS_GAIN,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                    mediaCoexistListening = false
                    JarvisLiveForegroundService.mediaCoexistListening = false
                    hasAudioFocus = activeTags.isNotEmpty()
                    JarvisPipelineDiagnostics.recordSpeechGatedDuckState(hasAudioFocus)
                }
            }
        }
    }

    /**
     * Acquires smooth ducking audio focus under [tag]. Safe to call idempotently or with
     * overlapping speaking tags (e.g. "live_speaking", "offline_tts").
     */
    fun acquire(tag: String) {
        if (tag.isBlank()) return
        synchronized(lock) {
            val added = activeTags.add(tag)
            if (activeTags.size == 1 || (!hasAudioFocus && added)) {
                requestDuckFocusLocked()
            }
        }
    }

    /**
     * Releases [tag]. System audio focus is only abandoned once the last active tag is released.
     */
    fun release(tag: String) {
        if (tag.isBlank()) return
        synchronized(lock) {
            activeTags.remove(tag)
            if (activeTags.isEmpty()) {
                abandonDuckFocusLocked()
            }
        }
    }

    fun releaseAllWithPrefix(prefix: String) {
        synchronized(lock) {
            val iter = activeTags.iterator()
            var removed = false
            while (iter.hasNext()) {
                if (iter.next().startsWith(prefix)) {
                    iter.remove()
                    removed = true
                }
            }
            if (removed && activeTags.isEmpty()) {
                abandonDuckFocusLocked()
            }
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            activeTags.clear()
            mediaCoexistListening = false
            JarvisLiveForegroundService.mediaCoexistListening = false
            abandonDuckFocusLocked()
        }
    }

    fun enterMediaCoexistModeForLive() {
        synchronized(lock) {
            mediaCoexistListening = true
            JarvisLiveForegroundService.mediaCoexistListening = true
            backgroundGraceActive = true
        }
    }

    fun exitMediaCoexistMode() {
        synchronized(lock) {
            mediaCoexistListening = false
            JarvisLiveForegroundService.mediaCoexistListening = false
        }
    }

    fun isMediaCoexistListening(): Boolean = mediaCoexistListening

    fun isDuckingActive(): Boolean = synchronized(lock) { activeTags.isNotEmpty() && hasAudioFocus }

    fun isBackgroundGraceActive(): Boolean = backgroundGraceActive

    fun isPlaybackPermitted(): Boolean = synchronized(lock) {
        activeTags.isNotEmpty() && (hasAudioFocus || backgroundGraceActive)
    }

    fun isExternalMediaPlaying(): Boolean {
        val am = audioManager ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val configs: List<AudioPlaybackConfiguration> = am.activePlaybackConfigurations
                val hasExternalConfig = configs.any { cfg ->
                    val attrs = cfg.audioAttributes ?: return@any false
                    val usage = attrs.usage
                    val content = attrs.contentType
                    usage == AudioAttributes.USAGE_MEDIA ||
                        usage == AudioAttributes.USAGE_GAME ||
                        usage == AudioAttributes.USAGE_UNKNOWN ||
                        content == AudioAttributes.CONTENT_TYPE_MUSIC ||
                        content == AudioAttributes.CONTENT_TYPE_MOVIE
                }
                if (hasExternalConfig) return true
            }
            am.isMusicActive
        } catch (_: Exception) {
            false
        }
    }

    private fun requestDuckFocusLocked() {
        val am = audioManager ?: return
        try {
            val isLiveActive = JarvisLiveForegroundService.liveVoiceSessionActive
            val isCommMode = isLiveActive && NativeAudioEngine.isHardwareCallAecModeEnabled(appContext)
            val useMediaSpeechAttrs = mediaCoexistListening && !isCommMode
            val desiredUsage = when {
                isCommMode -> AudioAttributes.USAGE_VOICE_COMMUNICATION
                useMediaSpeechAttrs -> AudioAttributes.USAGE_MEDIA
                else -> AudioAttributes.USAGE_ASSISTANT
            }
            val fgOrFgsReady = isFocusRequestEligibleOnAndroid15Plus(
                fgsRunning = JarvisLiveForegroundService.running || isLiveActive,
                appInForeground = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
            )
            if (!fgOrFgsReady) {
                JarvisPipelineDiagnostics.recordError(
                    "AssistantAudioFocus",
                    "Deferred AudioFocus request: neither foreground Activity nor Live FGS active"
                )
            }
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(desiredUsage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
            hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                JarvisPipelineDiagnostics.recordError(
                    "AssistantAudioFocus",
                    "AUDIOFOCUS_REQUEST_FAILED (usage=$desiredUsage)"
                )
            }
            if (!hasAudioFocus && (JarvisLiveForegroundService.running || JarvisLiveForegroundService.liveVoiceSessionActive)) {
                backgroundGraceActive = true
                JarvisPipelineDiagnostics.recordAudioFocusBackgroundGraceFallback()
            } else {
                backgroundGraceActive = false
            }
        } catch (e: Exception) {
            hasAudioFocus = false
            JarvisPipelineDiagnostics.recordError(
                "AssistantAudioFocus",
                "AudioFocus request exception",
                e
            )
            if (JarvisLiveForegroundService.running || JarvisLiveForegroundService.liveVoiceSessionActive) {
                backgroundGraceActive = true
                JarvisPipelineDiagnostics.recordAudioFocusBackgroundGraceFallback()
            }
        }
        JarvisPipelineDiagnostics.recordSpeechGatedDuckState(hasAudioFocus)
    }

    private fun abandonDuckFocusLocked() {
        hasAudioFocus = false
        backgroundGraceActive = false
        val am = audioManager ?: run {
            JarvisPipelineDiagnostics.recordSpeechGatedDuckState(false)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Exception) {
        } finally {
            focusRequest = null
            JarvisPipelineDiagnostics.recordSpeechGatedDuckState(false)
        }
    }

    companion object {
        @Volatile
        private var instance: AssistantAudioFocusController? = null

        @JvmStatic
        fun isFocusRequestEligibleOnAndroid15Plus(
            fgsRunning: Boolean,
            appInForeground: Boolean
        ): Boolean = fgsRunning || appInForeground

        @JvmStatic
        fun getInstance(context: Context): AssistantAudioFocusController {
            return instance ?: synchronized(this) {
                instance ?: AssistantAudioFocusController(context).also { instance = it }
            }
        }
    }
}
