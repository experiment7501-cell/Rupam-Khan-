package com.jarvis.assistant.voice

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Lightweight AOSP-compliant [RecognitionService] target referenced by
 * `res/xml/voice_interaction_service.xml` (`android:recognitionService`).
 *
 * Official Android 14-17 `VoiceInteractionServiceInfo` requires a valid, exported,
 * resolvable `RecognitionService` component alongside `sessionService` — without it,
 * Android silently refuses to bind [JovinVoiceInteractionService] even when selected
 * in Settings -> Default apps -> Digital assistant app.
 *
 * Actual live speech recognition runs through Jovin's native Gemini Live audio engine;
 * this service reports clean honest unavailability if invoked directly by legacy clients.
 */
class JovinRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching {
            listener?.error(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    override fun onCancel(listener: Callback?) {
        // No background recognizer session to cancel.
    }

    override fun onStopListening(listener: Callback?) {
        // No background recognizer session to stop.
    }
}
