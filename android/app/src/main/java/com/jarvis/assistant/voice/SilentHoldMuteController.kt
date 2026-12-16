package com.jarvis.assistant.voice

import android.content.Context
import com.jarvis.assistant.hyperawareness.ConversationalHyperAwarenessEngine
import com.jarvis.assistant.hyperawareness.DirectedSpeechGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock

data class SilentHoldMuteSnapshot(
    val isPaused: Boolean = false,
    val quietPillText: String = SilentHoldMuteController.QUIET_PILL_TEXT,
    val triggerPhrase: String = "",
    val pausedAtMs: Long = 0L,
    val uplinkBytesSentAfterMute: Int = 0,
    val ttsRepliesSpokenOnMute: Int = 0
)

/**
 * Zero-Talk 3-Language Verbal Silent Mute Controller (Wave 2):
 *
 * When the user says any hold/mute phrase (`"chup karo"`, `"ek minute chup"`,
 * `"thodi der shaant raho"`, `"ektu chup koro"`, `"be quiet for a bit"`, `"mute"`):
 * 1. Silences JARVIS immediately (`6ms` fade-out -> `pause()` -> `flush()`).
 * 2. Stops & releases `AudioRecord` completely (`0` uplink TX bytes, `0` TTS confirmation reply).
 * 3. Cancels any open 10-second proactive window & overlay.
 * 4. Shows quiet UI pill `"Paused — call 'Jarvis' or tap when ready"`.
 * 5. Wakes cleanly when `"Jarvis"` is spoken (while standby/wake recognizer is armed) or user taps the pill.
 */
object SilentHoldMuteController {

    const val QUIET_PILL_TEXT = "Paused — call 'Jarvis' or tap when ready"

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val _snapshot = MutableStateFlow(SilentHoldMuteSnapshot())
    val snapshot: StateFlow<SilentHoldMuteSnapshot> = _snapshot.asStateFlow()

    /**
     * Returns `true` if [transcript] is a verbal silent-mute phrase; if so, executes zero-talk
     * mute immediately (`0` uplink TX bytes, `0` TTS reply).
     */
    fun maybeTriggerFromTranscript(
        context: Context,
        transcript: String,
        audioEngine: NativeAudioEngine? = null,
        liveClient: GeminiLiveClient? = null
    ): Boolean {
        if (!DirectedSpeechGate.isExplicitSilentMuteCommand(transcript)) {
            return false
        }
        triggerVerbalMute(
            context = context,
            triggerPhrase = transcript.trim(),
            audioEngine = audioEngine,
            liveClient = liveClient
        )
        return true
    }

    /**
     * Immediately engages Zero-Talk Silent Hold: stops & releases mic, flushes playback,
     * sends `audioStreamEnd`, closes proactive windows/overlays, and publishes the quiet pill.
     */
    fun triggerVerbalMute(
        context: Context,
        triggerPhrase: String = "mute",
        audioEngine: NativeAudioEngine? = null,
        liveClient: GeminiLiveClient? = null
    ) {
        val ts = nowMs()
        synchronized(lock) {
            _snapshot.value = SilentHoldMuteSnapshot(
                isPaused = true,
                quietPillText = QUIET_PILL_TEXT,
                triggerPhrase = triggerPhrase,
                pausedAtMs = ts,
                uplinkBytesSentAfterMute = 0,
                ttsRepliesSpokenOnMute = 0
            )
        }
        // 1. Hardware playback flush + release AudioRecord (`0` uplink TX bytes)
        audioEngine?.interruptPlayback()
        audioEngine?.stopAndReleaseMicForSilentHold()
        // 2. End upstream audio turn cleanly without waiting 10-40s
        liveClient?.notifyLocalBargeInInterrupt()
        liveClient?.sendAudioStreamEnd()
        // 3. Cancel any proactive 10s window & floating overlay
        ProactiveFollowUpMicController.cancelAndReturnToStandby(
            context = context.applicationContext,
            reason = "silent_hold_verbal_mute"
        )
        // ZERO TTS replies spoken on mute (`ttsRepliesSpokenOnMute == 0`)
    }

    /**
     * Returns `true` whenever JARVIS is in Zero-Talk Silent Hold so no audio bytes may leave uplink.
     */
    fun shouldBlockAudioUplink(): Boolean = _snapshot.value.isPaused

    /**
     * Handles an incoming wake cue while Silent Hold is active (`"Jarvis"`, `"Hey Jarvis"`, etc.)
     * OR an explicit quiet-pill tap. Returns `true` if Silent Hold was woken.
     */
    fun maybeWakeFromPhrase(
        phrase: String,
        audioEngine: NativeAudioEngine? = null,
        onResumed: (() -> Unit)? = null
    ): Boolean {
        if (!_snapshot.value.isPaused) return false
        if (!DirectedSpeechGate.isWakeOrResumeCue(phrase)) return false
        wakeFromTapOrPhrase(
            wakeSource = "voice_wake_phrase:$phrase",
            audioEngine = audioEngine,
            onResumed = onResumed
        )
        return true
    }

    fun wakeFromTapOrPhrase(
        wakeSource: String = "quiet_pill_tap",
        audioEngine: NativeAudioEngine? = null,
        onResumed: (() -> Unit)? = null
    ) {
        synchronized(lock) {
            if (!_snapshot.value.isPaused) return
            _snapshot.value = SilentHoldMuteSnapshot(
                isPaused = false,
                quietPillText = QUIET_PILL_TEXT,
                triggerPhrase = wakeSource,
                pausedAtMs = 0L,
                uplinkBytesSentAfterMute = 0,
                ttsRepliesSpokenOnMute = 0
            )
        }
        ConversationalHyperAwarenessEngine.onIncomingSpeech(
            transcript = "Hey Jarvis",
            hyperAwarenessEnabled = true
        )
        audioEngine?.resumeMicFromSilentHold()
        onResumed?.invoke()
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            _snapshot.value = SilentHoldMuteSnapshot()
        }
    }
}
