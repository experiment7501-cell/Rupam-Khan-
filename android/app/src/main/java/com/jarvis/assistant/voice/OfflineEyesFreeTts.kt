package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local Android `TextToSpeech` fallback for eyes-free & elderly users.
 *
 * Guarantees zero silent black holes: when Gemini Live audio is unreachable (offline,
 * missing API key, or WebSocket failure), Jovin calmly speaks a 1-line plain-language
 * explanation using on-device TTS while strictly respecting device silent/vibrate modes.
 */
object OfflineEyesFreeTts {

    @Volatile
    private var tts: TextToSpeech? = null
    private val initializing = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    @Volatile
    private var pendingUtterance: String? = null
    @Volatile
    private var pendingLanguageTag: String = "hinglish"

    /** Pure JVM-testable guard: never speak aloud when phone ringer is SILENT or VIBRATE. */
    @JvmStatic
    fun isAllowedInRingerMode(ringerMode: Int): Boolean =
        ringerMode == AudioManager.RINGER_MODE_NORMAL

    fun speakIfAudible(
        context: Context,
        message: String,
        languageTag: String = "hinglish"
    ): Boolean {
        val clean = message.trim()
        if (clean.isEmpty()) return false
        // Wave 6A-1 Single-Voice Hard Lock: NEVER speak robotic offline Android TTS while Live Voice is active or recovering.
        if (!VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
            stop()
            VoiceOutputArbiter.enqueuePendingLivePrompt(clean)
            return false
        }
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringerMode = runCatching { am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
        if (!isAllowedInRingerMode(ringerMode)) {
            return false
        }
        val current = tts
        if (ready.get() && current != null) {
            return dispatchSpeak(current, clean, languageTag)
        }
        pendingUtterance = clean
        pendingLanguageTag = languageTag
        if (initializing.compareAndSet(false, true)) {
            runCatching {
                var instance: TextToSpeech? = null
                instance = TextToSpeech(appCtx) { status ->
                    initializing.set(false)
                    if (status == TextToSpeech.SUCCESS) {
                        ready.set(true)
                        val active = instance ?: tts
                        val pending = pendingUtterance
                        pendingUtterance = null
                        if (active != null && !pending.isNullOrBlank() && VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
                            dispatchSpeak(active, pending, pendingLanguageTag)
                        }
                    } else {
                        ready.set(false)
                        pendingUtterance = null
                    }
                }
                tts = instance
            }.onFailure { e ->
                initializing.set(false)
                ready.set(false)
                pendingUtterance = null
                JarvisPipelineDiagnostics.recordError("OfflineEyesFreeTts", "TTS init failed", e)
            }
        }
        return true
    }

    private fun dispatchSpeak(engine: TextToSpeech, text: String, languageTag: String): Boolean {
        if (!VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
            runCatching { engine.stop() }
            return false
        }
        return runCatching {
            val locale = when {
                languageTag.startsWith("eng", ignoreCase = true) -> Locale("en", "IN")
                languageTag.startsWith("beng", ignoreCase = true) -> Locale("bn", "IN")
                else -> Locale("hi", "IN")
            }
            val langRes = engine.setLanguage(locale)
            if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale("en", "IN")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            }
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jovin_offline_cue") == TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    @JvmStatic
    fun stop() {
        pendingUtterance = null
        val cur = tts
        runCatching { cur?.stop() }
    }

    fun shutdown() {
        pendingUtterance = null
        ready.set(false)
        initializing.set(false)
        val cur = tts
        tts = null
        runCatching { cur?.stop() }
        runCatching { cur?.shutdown() }
    }
}
