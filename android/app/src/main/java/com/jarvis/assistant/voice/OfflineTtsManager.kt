package com.jarvis.assistant.voice

import android.content.Context
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure Single-Voice Lock manager preserving the legacy `OfflineTtsManager` API & callback contracts
 * while guaranteeing zero robotic local Android `TextToSpeech` instantiation or audio output.
 */
class OfflineTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }
    private val stateLock = Any()
    private val isShutdown = AtomicBoolean(false)

    @Volatile
    private var pendingUtterance: Triple<String, AssistantLanguage, (() -> Unit)?>? = null

    fun isSystemTtsEngineBound(): Boolean = false

    private fun drainPendingCallback() {
        val pending = synchronized(stateLock) {
            pendingUtterance.also { pendingUtterance = null }
        }
        runCatching { pending?.third?.invoke() }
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

        val displacedCallback: (() -> Unit)? = synchronized(stateLock) {
            val prev = pendingUtterance?.third
            pendingUtterance = Triple(clean, language, onDone)
            prev
        }
        if (displacedCallback != null) {
            runCatching { displacedCallback.invoke() }
        }

        JarvisPipelineDiagnostics.recordError(
            component = "OfflineTtsManager",
            message = "Pure Single-Voice Lock: suppressed robotic Android TextToSpeech."
        )
    }

    fun stop() {
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        drainPendingCallback()
    }

    fun shutdown() {
        isShutdown.set(true)
        focusController.releaseAllWithPrefix(FOCUS_PREFIX)
        drainPendingCallback()
    }

    companion object {
        private const val FOCUS_PREFIX = "offline_tts_"
    }
}
