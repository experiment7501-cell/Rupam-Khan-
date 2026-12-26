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

    @JvmOverloads
    fun speakIfAudible(
        context: Context,
        message: String,
        languageTag: String = "hinglish",
        callerTag: String = "OfflineEyesFreeTts"
    ): Boolean {
        val clean = message.trim()
        if (clean.isEmpty()) return false
        // Wave 6A-1 Single-Voice Hard Lock: NEVER speak robotic offline Android TTS while Live Voice is active or recovering.
        if (!VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "TTS_BLOCKED_DURING_LIVE",
                message = "Blocked local TTS during Live voice (caller=$callerTag)",
                meta = mapOf("caller" to callerTag)
            )
            stop()
            VoiceOutputArbiter.enqueuePendingLivePrompt(clean)
            return false
        }
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringerMode = runCatching { am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
        if (!isAllowedInRingerMode(ringerMode)) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                event = "TTS_SKIPPED_RINGER",
                message = "Skipped local TTS in ringerMode=$ringerMode (caller=$callerTag)",
                meta = mapOf("caller" to callerTag)
            )
            return false
        }
        val current = tts
        if (ready.get() && current != null) {
            return dispatchSpeak(current, clean, languageTag, callerTag)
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
                            dispatchSpeak(active, pending, pendingLanguageTag, callerTag)
                        } else if (!pending.isNullOrBlank()) {
                            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                                event = "TTS_BLOCKED_DURING_LIVE",
                                message = "Blocked pending local TTS on init (caller=$callerTag)",
                                meta = mapOf("caller" to callerTag)
                            )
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
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.ERROR,
                    event = "TTS_INIT_FAILED",
                    message = "Local TTS init failed: ${e.javaClass.simpleName}",
                    meta = mapOf("caller" to callerTag)
                )
            }
        }
        return true
    }

    private fun dispatchSpeak(
        engine: TextToSpeech,
        text: String,
        languageTag: String,
        callerTag: String
    ): Boolean {
        if (!VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "TTS_BLOCKED_DURING_LIVE",
                message = "Blocked dispatchSpeak during Live voice (caller=$callerTag)",
                meta = mapOf("caller" to callerTag)
            )
            runCatching { engine.stop() }
            return false
        }
        val spokenOk = runCatching {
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
        val liveActiveNow = VoiceOutputArbiter.isLiveVoiceSessionActiveOrRecovering()
        if (spokenOk && liveActiveNow) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.ANOMALY,
                event = "TTS_LEAK_DETECTED",
                message = "Local TextToSpeech.speak() fired while Live voice active (caller=$callerTag)",
                meta = mapOf("caller" to callerTag)
            )
        } else {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = if (spokenOk) "TTS_ALLOWED" else "TTS_SPEAK_FAILED",
                message = "Local TTS ${if (spokenOk) "allowed" else "failed"} (caller=$callerTag, lang=$languageTag)",
                meta = mapOf("caller" to callerTag)
            )
        }
        return spokenOk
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
