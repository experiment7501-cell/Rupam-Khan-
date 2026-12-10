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
                } else {
                    ready = false
                    val failedPending = pendingUtterance
                    pendingUtterance = null
                    failedPending?.third?.invoke()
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

    private fun selectBestLocale(engine: TextToSpeech, language: AssistantLanguage) {
        val candidates = when (language) {
            AssistantLanguage.HINGLISH -> listOf(
                Locale("hi", "IN"),
                Locale("hi"),
                Locale("en", "IN"),
                Locale.US,
                Locale.ENGLISH,
                Locale.getDefault()
            )
            AssistantLanguage.BENGLISH -> listOf(
                Locale("bn", "IN"),
                Locale("bn"),
                Locale("en", "IN"),
                Locale.US,
                Locale.ENGLISH,
                Locale.getDefault()
            )
            AssistantLanguage.ENGLISH -> listOf(
                Locale("en", "IN"),
                Locale.US,
                Locale.ENGLISH,
                Locale.getDefault()
            )
        }
        for (locale in candidates) {
            val status = runCatching { engine.setLanguage(locale) }.getOrNull() ?: continue
            if (status != TextToSpeech.LANG_MISSING_DATA && status != TextToSpeech.LANG_NOT_SUPPORTED) {
                return
            }
        }
    }

    fun speak(
        text: String,
        language: AssistantLanguage,
        onDone: (() -> Unit)? = null
    ) {
        val clean = com.jarvis.assistant.autopilot.CallerIntelligencePipeline
            .normalizeTextForSpeech(text, maxChars = 1100)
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
            selectBestLocale(engine, language)
            utteranceId = "jarvis_tts_${UUID.randomUUID()}"
            focusController.releaseAllWithPrefix(FOCUS_PREFIX)
            focusController.acquire(FOCUS_PREFIX + utteranceId)
            if (onDone != null) {
                completionCallbacks[utteranceId] = onDone
            }
            val params = android.os.Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
            }
            var queued = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (queued != TextToSpeech.SUCCESS) {
                runCatching { engine.setLanguage(Locale.US) }
                queued = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            }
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
