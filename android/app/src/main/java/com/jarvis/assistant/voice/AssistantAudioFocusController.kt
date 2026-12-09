package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build

/**
 * Unified, thread-safe, reference-counted Audio Focus controller for JARVIS.
 *
 * Ensures background music/video players (`USAGE_MEDIA` / `USAGE_GAME`) are smoothly
 * ducked (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`)
 * during BOTH JARVIS speaking AND active listening phases, without pumping/un-ducking in
 * between turns or fighting across services.
 */
class AssistantAudioFocusController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lock = Any()
    private val activeTags = LinkedHashSet<String>()
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        synchronized(lock) {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasAudioFocus = false
                }
                AudioManager.AUDIOFOCUS_GAIN,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                    hasAudioFocus = activeTags.isNotEmpty()
                }
            }
        }
    }

    /**
     * Acquires smooth ducking audio focus under [tag]. Safe to call idempotently or with
     * overlapping tags (e.g. "live_listening" + "live_speaking", or "offline_stt" + "offline_tts").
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
     * Releases [tag]. System audio focus is only abandoned once the last active tag is released,
     * eliminating awkward volume-up/volume-down pumping between listening and speaking turns.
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
            abandonDuckFocusLocked()
        }
    }

    fun isDuckingActive(): Boolean = synchronized(lock) { activeTags.isNotEmpty() && hasAudioFocus }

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
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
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
        } catch (_: Exception) {
            hasAudioFocus = false
        }
    }

    private fun abandonDuckFocusLocked() {
        hasAudioFocus = false
        val am = audioManager ?: return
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
        }
    }

    companion object {
        @Volatile
        private var instance: AssistantAudioFocusController? = null

        @JvmStatic
        fun getInstance(context: Context): AssistantAudioFocusController {
            return instance ?: synchronized(this) {
                instance ?: AssistantAudioFocusController(context).also { instance = it }
            }
        }
    }
}
