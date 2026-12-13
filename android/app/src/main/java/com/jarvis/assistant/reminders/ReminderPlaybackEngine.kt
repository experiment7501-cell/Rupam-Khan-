package com.jarvis.assistant.reminders

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import com.jarvis.assistant.data.ReminderSpokenMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File

/**
 * Runtime snapshot of device call, ringer, DND, and Bluetooth audio routing state.
 */
data class DeviceAudioSnapshot(
    val isInActiveCall: Boolean = false,
    val isRingerMutedOrVibrate: Boolean = false,
    val isDndActive: Boolean = false,
    val isBluetoothOutputConnected: Boolean = false
)

interface DeviceAudioInspector {
    fun inspect(context: Context): DeviceAudioSnapshot
}

object AndroidDeviceAudioInspector : DeviceAudioInspector {
    override fun inspect(context: Context): DeviceAudioSnapshot {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val mode = am?.mode ?: AudioManager.MODE_NORMAL
        val inCall = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE

        val ringerMuted = am != null && am.ringerMode != AudioManager.RINGER_MODE_NORMAL

        val dndActive = if (nm != null) {
            val filter = runCatching { nm.currentInterruptionFilter }
                .getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } else {
            false
        }

        val btConnected = if (am != null) {
            runCatching {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
                }
            }.getOrDefault(false)
        } else {
            false
        }

        return DeviceAudioSnapshot(
            isInActiveCall = inCall,
            isRingerMutedOrVibrate = ringerMuted,
            isDndActive = dndActive,
            isBluetoothOutputConnected = btConnected
        )
    }
}

/**
 * Playback backend abstraction executed inside [ReminderPlaybackService] (or mocked in unit tests).
 */
interface ReminderAudioPlayer {
    suspend fun playWavFile(
        file: File,
        useAlarmStream: Boolean,
        liftVolumeForUrgent: Boolean
    ): Boolean

    suspend fun speakEmergencyLocalTts(
        script: String,
        languageBcp47: String,
        useAlarmStream: Boolean
    ): Boolean
}

sealed class SpeechPolicyDecision {
    data class Speak(
        val useAlarmStream: Boolean,
        val liftVolumeForUrgent: Boolean
    ) : SpeechPolicyDecision()

    data class DeferInCall(val reason: String) : SpeechPolicyDecision()
    data class Skip(val reason: String) : SpeechPolicyDecision()
}

sealed class ReminderPlaybackOutcome {
    data class PlayedTier1Cache(val file: File, val useAlarmStream: Boolean) : ReminderPlaybackOutcome()
    data class PlayedTier2Live(val file: File, val useAlarmStream: Boolean) : ReminderPlaybackOutcome()
    data class PlayedTier3EmergencyTts(val reason: String, val useAlarmStream: Boolean) : ReminderPlaybackOutcome()
    data class DeferredInCall(val reason: String) : ReminderPlaybackOutcome()
    data class Skipped(val reason: String) : ReminderPlaybackOutcome()
    data class Failed(val reason: String) : ReminderPlaybackOutcome()
}

/**
 * In-process event bus so foreground UI can display the visual reminder banner without
 * duplicating spoken playback (which is owned exclusively by [ReminderPlaybackService]).
 */
object ReminderLiveEvents {
    private val _firedReminders = MutableSharedFlow<ReminderItem>(extraBufferCapacity = 16)
    val firedReminders: SharedFlow<ReminderItem> = _firedReminders.asSharedFlow()

    fun emitFired(reminder: ReminderItem) {
        _firedReminders.tryEmit(reminder)
    }
}

/**
 * Deterministic 3-tier JARVIS Original Voice spoken reminder engine + sequential FIFO queue:
 *
 * - **Tier 1 (Primary):** Play validated pre-synthesized local JARVIS Original Voice WAV (`> 1024B`).
 * - **Tier 2 (Live Fallback):** If cache missing/corrupt, live-synthesize JARVIS Original Voice
 *   with a bounded `9s` timeout + 1 retry, persist atomically, and play.
 * - **Tier 3 (Emergency Last-Resort Local TTS):** ONLY if both Tier 1 and Tier 2 fail, speak
 *   using Android `TextToSpeech` and record a diagnostic `lastAudioFallbackReason`.
 */
object ReminderPlaybackEngine {

    const val INTER_CLIP_PAUSE_MS = 450L
    const val DEFERRED_IN_CALL_REASON = "Spoken deferred (in call)"

    fun evaluateSpeechPolicy(
        reminder: ReminderItem,
        audio: DeviceAudioSnapshot
    ): SpeechPolicyDecision {
        if (reminder.spokenMode == ReminderSpokenMode.NOTIFICATION_ONLY) {
            return SpeechPolicyDecision.Skip("Notification Only mode")
        }
        // Strict telephony safety: NEVER interrupt an active call or ringing call
        if (audio.isInActiveCall) {
            return SpeechPolicyDecision.DeferInCall(DEFERRED_IN_CALL_REASON)
        }

        val urgentOverride = reminder.priority == ReminderPriority.URGENT && reminder.urgentDndOverride

        return when (reminder.spokenMode) {
            ReminderSpokenMode.NOTIFICATION_ONLY -> SpeechPolicyDecision.Skip("Notification Only mode")

            ReminderSpokenMode.SMART_QUIET -> {
                if (urgentOverride) {
                    SpeechPolicyDecision.Speak(
                        useAlarmStream = true,
                        liftVolumeForUrgent = true
                    )
                } else if (audio.isDndActive) {
                    SpeechPolicyDecision.Skip("Smart Quiet: DND active")
                } else if (audio.isRingerMutedOrVibrate) {
                    SpeechPolicyDecision.Skip("Smart Quiet: Silent or vibrate")
                } else {
                    SpeechPolicyDecision.Speak(
                        useAlarmStream = false,
                        liftVolumeForUrgent = false
                    )
                }
            }

            ReminderSpokenMode.ALWAYS_SPEAK -> {
                SpeechPolicyDecision.Speak(
                    useAlarmStream = urgentOverride,
                    liftVolumeForUrgent = urgentOverride
                )
            }
        }
    }

    suspend fun playSingleReminder(
        context: Context,
        reminder: ReminderItem,
        audioSnapshot: DeviceAudioSnapshot,
        player: ReminderAudioPlayer,
        language: AssistantLanguage = ReminderVoiceCacheManager.resolveLanguage(context),
        userTitle: String = ReminderVoiceCacheManager.resolveUserTitle(context),
        liveTimeoutMs: Int = ReminderVoiceCacheManager.LIVE_FALLBACK_TIMEOUT_MS,
        onRecordFallbackReason: (reminderId: String, reason: String) -> Unit = { _, _ -> }
    ): ReminderPlaybackOutcome {
        val policy = evaluateSpeechPolicy(reminder, audioSnapshot)
        val speakPolicy = when (policy) {
            is SpeechPolicyDecision.Skip -> return ReminderPlaybackOutcome.Skipped(policy.reason)
            is SpeechPolicyDecision.DeferInCall -> {
                onRecordFallbackReason(reminder.id, policy.reason)
                return ReminderPlaybackOutcome.DeferredInCall(policy.reason)
            }
            is SpeechPolicyDecision.Speak -> policy
        }

        // ── Tier 1: Pre-synthesized JARVIS Original Voice WAV cache ──
        val cachedFile = ReminderVoiceCacheManager.getValidCachedFile(
            context = context,
            reminder = reminder,
            language = language,
            userTitle = userTitle
        )
        if (cachedFile != null) {
            val played = runCatching {
                player.playWavFile(
                    file = cachedFile,
                    useAlarmStream = speakPolicy.useAlarmStream,
                    liftVolumeForUrgent = speakPolicy.liftVolumeForUrgent
                )
            }.getOrDefault(false)
            if (played) {
                onRecordFallbackReason(reminder.id, "")
                return ReminderPlaybackOutcome.PlayedTier1Cache(cachedFile, speakPolicy.useAlarmStream)
            }
        }

        // ── Tier 2: Live JARVIS Original Voice synthesis (hard 3.5s timeout) ──
        val liveResult = ReminderVoiceCacheManager.synthesizeAndCacheSync(
            context = context,
            reminder = reminder,
            timeoutMs = liveTimeoutMs,
            language = language,
            userTitle = userTitle
        )
        if (liveResult != null && ReminderVoiceCacheManager.isValidCachedWav(liveResult.file)) {
            val played = runCatching {
                player.playWavFile(
                    file = liveResult.file,
                    useAlarmStream = speakPolicy.useAlarmStream,
                    liftVolumeForUrgent = speakPolicy.liftVolumeForUrgent
                )
            }.getOrDefault(false)
            if (played) {
                onRecordFallbackReason(reminder.id, "")
                return ReminderPlaybackOutcome.PlayedTier2Live(liveResult.file, speakPolicy.useAlarmStream)
            }
        }

        // ── Tier 3: Emergency Last-Resort Local TTS (strictly ONLY if Tier 1 + Tier 2 failed) ──
        val fallbackReason = if (cachedFile == null) {
            "emergency_local_tts: cache_missing_or_corrupt_and_live_tts_failed"
        } else {
            "emergency_local_tts: wav_playback_error_and_live_tts_failed"
        }
        onRecordFallbackReason(reminder.id, fallbackReason)
        val script = ReminderVoiceCacheManager.buildSpokenScript(reminder, language, userTitle)
        val ttsPlayed = runCatching {
            player.speakEmergencyLocalTts(
                script = script,
                languageBcp47 = language.bcp47,
                useAlarmStream = speakPolicy.useAlarmStream
            )
        }.getOrDefault(false)

        return if (ttsPlayed) {
            ReminderPlaybackOutcome.PlayedTier3EmergencyTts(fallbackReason, speakPolicy.useAlarmStream)
        } else {
            ReminderPlaybackOutcome.Failed("all_3_spoken_tiers_failed")
        }
    }

    /**
     * Sequentially plays a FIFO batch of reminders with a natural [interClipPauseMs] gap
     * between spoken items so simultaneous reminders never overlap.
     */
    suspend fun playQueueSequentially(
        context: Context,
        reminders: List<ReminderItem>,
        audioInspector: DeviceAudioInspector,
        player: ReminderAudioPlayer,
        interClipPauseMs: Long = INTER_CLIP_PAUSE_MS,
        language: AssistantLanguage = ReminderVoiceCacheManager.resolveLanguage(context),
        userTitle: String = ReminderVoiceCacheManager.resolveUserTitle(context),
        onRecordFallbackReason: (reminderId: String, reason: String) -> Unit = { _, _ -> }
    ): List<Pair<String, ReminderPlaybackOutcome>> {
        val results = mutableListOf<Pair<String, ReminderPlaybackOutcome>>()
        var spokePrevious = false
        for (item in reminders) {
            if (spokePrevious && interClipPauseMs > 0L) {
                delay(interClipPauseMs)
            }
            val outcome = playSingleReminder(
                context = context,
                reminder = item,
                audioSnapshot = audioInspector.inspect(context),
                player = player,
                language = language,
                userTitle = userTitle,
                onRecordFallbackReason = onRecordFallbackReason
            )
            results.add(item.id to outcome)
            spokePrevious = outcome is ReminderPlaybackOutcome.PlayedTier1Cache ||
                outcome is ReminderPlaybackOutcome.PlayedTier2Live ||
                outcome is ReminderPlaybackOutcome.PlayedTier3EmergencyTts
        }
        return results
    }
}
