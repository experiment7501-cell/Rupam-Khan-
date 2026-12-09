package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.assistant.data.AssistantLanguage
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Android TextToSpeech manager with Hinglish (`hi-IN`), Benglish (`bn-IN`),
 * and English (`en-IN`) locale fallback, USAGE_ASSISTANT ducking focus, and queued
 * utterance completion callbacks so offline recognition restarts cleanly without self-hearing.
 */
class OfflineTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    @Volatile
    private var pendingUtterance: Triple<String, AssistantLanguage, (() -> Unit)?>? = null

    private val completionCallbacks = ConcurrentHashMap<String, () -> Unit>()

    init {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    tts?.setPitch(0.96f)
                    tts?.setSpeechRate(1.02f)
                    runCatching {
                        tts?.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                    }
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId != null) {
                                focusController.acquire(FOCUS_PREFIX + utteranceId)
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            finishUtterance(utteranceId)
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            finishUtterance(utteranceId)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            finishUtterance(utteranceId)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            finishUtterance(utteranceId)
                        }
                    })
                    val queuedPending = pendingUtterance
                    pendingUtterance = null
                    if (queuedPending != null) {
                        speak(queuedPending.first, queuedPending.second, queuedPending.third)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun finishUtterance(utteranceId: String?) {
        if (utteranceId != null) {
            focusController.release(FOCUS_PREFIX + utteranceId)
            completionCallbacks.remove(utteranceId)?.invoke()
        } else {
            focusController.releaseAllWithPrefix(FOCUS_PREFIX)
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
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        val engine = tts ?: run {
            onDone?.invoke()
            return
        }
        if (!ready) {
            pendingUtterance = Triple(clean, language, onDone)
            return
        }
        var utteranceId: String? = null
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
            utteranceId = "jarvis_tts_${UUID.randomUUID()}"
            focusController.releaseAllWithPrefix(FOCUS_PREFIX)
            focusController.acquire(FOCUS_PREFIX + utteranceId)
            if (onDone != null) {
                completionCallbacks[utteranceId] = onDone
            }
            val queued = engine.speak(clean.take(900), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS) {
                focusController.release(FOCUS_PREFIX + utteranceId)
                completionCallbacks.remove(utteranceId)?.invoke()
            }
        } catch (_: Exception) {
            if (utteranceId != null) {
                focusController.release(FOCUS_PREFIX + utteranceId)
                completionCallbacks.remove(utteranceId)
            }
            onDone?.invoke()
        }
    }

    fun stop() {
        pendingUtterance = null
        completionCallbacks.clear()
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        pendingUtterance = null
        completionCallbacks.clear()
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }

    companion object {
        private const val FOCUS_PREFIX = "offline_tts_"
    }
}
