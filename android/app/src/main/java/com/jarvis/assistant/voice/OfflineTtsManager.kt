package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.assistant.data.AssistantLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native Android TextToSpeech manager with Hinglish (`hi-IN`), Benglish (`bn-IN`),
 * and English (`en-IN`) locale fallback, USAGE_ASSISTANT ducking focus, and queued
 * utterance completion callbacks so offline recognition restarts cleanly without self-hearing
 * or leaked/dropped `onDone` continuations.
 */
class OfflineTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }
    private val ttsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initLock = Any()
    private val isInitializing = AtomicBoolean(false)
    private val isShutdown = AtomicBoolean(false)
    private val initSucceededEarly = AtomicBoolean(false)
    private var prewarmJob: Job? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    @Volatile
    private var pendingUtterance: Triple<String, AssistantLanguage, (() -> Unit)?>? = null

    private val completionCallbacks = ConcurrentHashMap<String, () -> Unit>()

    init {
        prewarmJob = ttsScope.launch {
            delay(PREWARM_DELAY_MS)
            if (!isShutdown.get()) {
                ensureInitialized()
            }
        }
    }

    private fun ensureInitialized() {
        if (isShutdown.get() || tts != null) return
        if (!isInitializing.compareAndSet(false, true)) return
        initSucceededEarly.set(false)
        try {
            val created = TextToSpeech(appContext) { status ->
                isInitializing.set(false)
                if (isShutdown.get()) {
                    val orphaned = synchronized(initLock) {
                        runCatching { tts?.shutdown() }
                        tts = null
                        ready = false
                        pendingUtterance.also { pendingUtterance = null }
                    }
                    runCatching { orphaned?.third?.invoke() }
                    return@TextToSpeech
                }
                if (status == TextToSpeech.SUCCESS) {
                    var queuedToSpeak: Triple<String, AssistantLanguage, (() -> Unit)?>? = null
                    synchronized(initLock) {
                        initSucceededEarly.set(true)
                        val engine = tts
                        if (engine != null && !ready) {
                            queuedToSpeak = configureReadyEngineLocked(engine)
                        }
                    }
                    if (queuedToSpeak != null) {
                        speak(queuedToSpeak!!.first, queuedToSpeak!!.second, queuedToSpeak!!.third)
                    }
                } else {
                    val failedPending = synchronized(initLock) {
                        ready = false
                        pendingUtterance.also { pendingUtterance = null }
                    }
                    runCatching { failedPending?.third?.invoke() }
                }
            }
            var queuedOnEarlyReady: Triple<String, AssistantLanguage, (() -> Unit)?>? = null
            synchronized(initLock) {
                if (isShutdown.get()) {
                    runCatching { created.shutdown() }
                    tts = null
                    ready = false
                } else {
                    tts = created
                    if (initSucceededEarly.get() && !ready) {
                        queuedOnEarlyReady = configureReadyEngineLocked(created)
                    }
                }
            }
            if (queuedOnEarlyReady != null) {
                speak(
                    queuedOnEarlyReady!!.first,
                    queuedOnEarlyReady!!.second,
                    queuedOnEarlyReady!!.third
                )
            }
        } catch (_: Exception) {
            isInitializing.set(false)
            val failedPending = synchronized(initLock) {
                pendingUtterance.also { pendingUtterance = null }
            }
            runCatching { failedPending?.third?.invoke() }
        }
    }

    private fun configureReadyEngineLocked(
        engine: TextToSpeech
    ): Triple<String, AssistantLanguage, (() -> Unit)?>? {
        if (isShutdown.get()) {
            runCatching { engine.shutdown() }
            return null
        }
        ready = true
        engine.setPitch(0.96f)
        engine.setSpeechRate(1.02f)
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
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
        return pendingUtterance.also { pendingUtterance = null }
    }

    private fun finishUtterance(utteranceId: String?) {
        if (utteranceId != null) {
            focusController.release(FOCUS_PREFIX + utteranceId)
            completionCallbacks.remove(utteranceId)?.let { cb ->
                runCatching { cb.invoke() }
            }
        } else {
            focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        }
    }

    private fun drainPendingAndCompletionCallbacks() {
        val pending = synchronized(initLock) {
            pendingUtterance.also { pendingUtterance = null }
        }
        runCatching { pending?.third?.invoke() }

        val keys = completionCallbacks.keys.toList()
        for (key in keys) {
            completionCallbacks.remove(key)?.let { cb ->
                runCatching { cb.invoke() }
            }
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
        if (isShutdown.get()) {
            onDone?.invoke()
            return
        }
        val clean = com.jarvis.assistant.autoreply.CallerIntelligencePipeline
            .normalizeTextForSpeech(text, maxChars = 1100)
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        var needsInitLaunch = false
        var displacedCallback: (() -> Unit)? = null
        val readyEngine: TextToSpeech? = synchronized(initLock) {
            val eng = tts
            if (eng == null || !ready) {
                displacedCallback = pendingUtterance?.third
                pendingUtterance = Triple(clean, language, onDone)
                needsInitLaunch = (eng == null && !isShutdown.get())
                null
            } else {
                eng
            }
        }
        if (displacedCallback != null) {
            runCatching { displacedCallback?.invoke() }
        }
        if (readyEngine == null) {
            if (needsInitLaunch) {
                ttsScope.launch { ensureInitialized() }
            }
            return
        }

        var utteranceId: String? = null
        try {
            selectBestLocale(readyEngine, language)
            utteranceId = "jarvis_tts_${UUID.randomUUID()}"
            focusController.releaseAllWithPrefix(FOCUS_PREFIX)
            focusController.acquire(FOCUS_PREFIX + utteranceId)
            // Drain any stale queued callback from prior utterance if replaced cleanly
            val priorKeys = completionCallbacks.keys.toList()
            for (k in priorKeys) {
                completionCallbacks.remove(k)?.let { cb -> runCatching { cb.invoke() } }
            }
            if (onDone != null) {
                completionCallbacks[utteranceId] = onDone
            }
            val params = android.os.Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
            }
            var queued = readyEngine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (queued != TextToSpeech.SUCCESS) {
                runCatching { readyEngine.setLanguage(Locale.US) }
                queued = readyEngine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            }
            if (queued != TextToSpeech.SUCCESS) {
                focusController.release(FOCUS_PREFIX + utteranceId)
                completionCallbacks.remove(utteranceId)?.let { cb -> runCatching { cb.invoke() } }
            }
        } catch (_: Exception) {
            val invokedFromMap = if (utteranceId != null) {
                focusController.release(FOCUS_PREFIX + utteranceId)
                completionCallbacks.remove(utteranceId)
            } else {
                null
            }
            if (invokedFromMap != null) {
                runCatching { invokedFromMap.invoke() }
            } else {
                onDone?.invoke()
            }
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        drainPendingAndCompletionCallbacks()
    }

    fun shutdown() {
        isShutdown.set(true)
        prewarmJob?.cancel()
        prewarmJob = null
        ttsScope.cancel()
        synchronized(initLock) {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            ready = false
        }
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        drainPendingAndCompletionCallbacks()
    }

    companion object {
        private const val FOCUS_PREFIX = "offline_tts_"
        private const val PREWARM_DELAY_MS = 750L
    }
}
