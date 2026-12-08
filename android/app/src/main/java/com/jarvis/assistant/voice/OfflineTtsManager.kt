package com.jarvis.assistant.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.assistant.data.AssistantLanguage
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Android TextToSpeech manager with smart Hindi (`hi-IN`), Bengali (`bn-IN`),
 * and English (`en-IN`) locale fallback plus utterance completion callbacks so offline
 * speech recognition restarts cleanly without self-hearing TTS output.
 */
class OfflineTtsManager(context: Context) {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    private val completionCallbacks = ConcurrentHashMap<String, () -> Unit>()

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    tts?.setPitch(0.96f)
                    tts?.setSpeechRate(1.02f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId != null) {
                                completionCallbacks.remove(utteranceId)?.invoke()
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId != null) {
                                completionCallbacks.remove(utteranceId)?.invoke()
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId != null) {
                                completionCallbacks.remove(utteranceId)?.invoke()
                            }
                        }
                    })
                }
            }
        } catch (_: Exception) {
        }
    }

    fun speak(
        text: String,
        language: AssistantLanguage,
        onDone: (() -> Unit)? = null
    ) {
        val clean = text
            .replace(Regex("```[\\s\\S]*?```"), " code block ")
            .replace(Regex("[*_#`>]"), "")
            .trim()
        if (clean.isEmpty() || !ready) {
            onDone?.invoke()
            return
        }
        val engine = tts ?: run {
            onDone?.invoke()
            return
        }
        try {
            val preferredLocale = when (language) {
                AssistantLanguage.HINGLISH -> Locale("hi", "IN")
                AssistantLanguage.BENGLISH -> Locale("bn", "IN")
                AssistantLanguage.ENGLISH -> Locale("en", "IN")
            }
            val langResult = engine.setLanguage(preferredLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            val utteranceId = "jarvis_tts_${UUID.randomUUID()}"
            if (onDone != null) {
                completionCallbacks[utteranceId] = onDone
            }
            val queued = engine.speak(clean.take(900), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS && onDone != null) {
                completionCallbacks.remove(utteranceId)?.invoke()
            }
        } catch (_: Exception) {
            onDone?.invoke()
        }
    }

    fun stop() {
        completionCallbacks.clear()
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        completionCallbacks.clear()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }
}
