package com.jarvis.assistant.autoreply

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.macro.MacroExecutionLock
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import java.util.Locale

data class ArbiterEnvironmentSnapshot(
    val isEmergencyAlertActive: Boolean = false,
    val isPhoneOrVoipCallActive: Boolean = false,
    val isJarvisVoiceSessionActive: Boolean = false,
    val isMacroExecutionLockActive: Boolean = false,
    val isQuietHoursActive: Boolean = false,
    val isSleepingStatus: Boolean = false,
    val isDeviceSilentOrVibrate: Boolean = false,
    val isSystemDndActive: Boolean = false,
    val isVoiceOverrideModeActive: Boolean = false,
    val isPrivateHeadsetConnected: Boolean = false,
    val isDeviceLocked: Boolean = false,
    val hideReplyTextOnLockscreen: Boolean = false
)

sealed class SpeechArbiterDecision {
    /** Defer playback (e.g., active Emergency, Phone/VoIP call, active JARVIS voice, or Phase 2 MacroLock). */
    data class Defer(
        val retryAfterMs: Long,
        val reason: String,
        val redactNotification: Boolean
    ) : SpeechArbiterDecision()

    /** Do not speak aloud (Quiet Hours / Sleeping / Silent / Vibrate / DND without override or headset). */
    data class SilentNotificationOnly(
        val reason: String,
        val redactNotification: Boolean
    ) : SpeechArbiterDecision()

    /** Speak privacy-safe prompt (Hide Reply Text on Lockscreen active while screen locked and no private headset). */
    data class SpeakPrivacySafe(
        val spokenText: String,
        val redactNotification: Boolean = true
    ) : SpeechArbiterDecision()

    /** Speak full sanitized reminder text using Assistant audio attributes + AudioFocus ducking. */
    data class SpeakFull(
        val spokenText: String,
        val redactNotification: Boolean
    ) : SpeechArbiterDecision()
}

sealed class CatchUpAction {
    data object None : CatchUpAction()
    data class SpeakSingle(val item: PendingFollowUp) : CatchUpAction()
    data class SpeakConsolidatedSummary(
        val items: List<PendingFollowUp>,
        val spokenSummary: String
    ) : CatchUpAction()
}

data class CatchUpEvaluation(
    val staleToMarkOverdue: List<PendingFollowUp> = emptyList(),
    val action: CatchUpAction = CatchUpAction.None
)

/**
 * Priority Speech Arbiter & Privacy/Audio Guard for Proactive Commitment Voice Reminders.
 *
 * Strict Priority Order:
 * 1. Emergency Alert (`UrgencyClassifier.isEmergencyAlertActiveNow()`)
 * 2. Active Phone/VoIP Call (`AudioManager.mode`) / Active JARVIS Voice Session / Phase 2 `MacroExecutionLock`
 * 3. Proactive Commitment Voice Reminders
 */
object CommitmentSpeechArbiter {

    private val URL_REGEX = Regex("https?://\\S+|www\\.\\S+", RegexOption.IGNORE_CASE)
    private val EXTRA_SYMBOLS_REGEX = Regex("[\\p{So}\\p{Cs}❖★☆✦✧•●◆◇■□▪▫▶►◄◀※]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun captureEnvironment(
        context: Context,
        config: UserPersonalizationConfig,
        nowMs: Long = System.currentTimeMillis()
    ): ArbiterEnvironmentSnapshot {
        val appCtx = context.applicationContext
        val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val notifManager = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val keyguardManager = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val powerManager = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager

        val audioMode = runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }
            .getOrDefault(AudioManager.MODE_NORMAL)
        val inCall = audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION ||
            audioMode == AudioManager.MODE_RINGTONE

        val ringerMode = runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
        val silentOrVibrate = ringerMode == AudioManager.RINGER_MODE_SILENT ||
            ringerMode == AudioManager.RINGER_MODE_VIBRATE

        val dndActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && notifManager != null) {
            val filter = runCatching { notifManager.currentInterruptionFilter }
                .getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } else {
            false
        }

        val headsetConnected = detectPrivateHeadsetConnected(audioManager)
        val deviceLocked = runCatching {
            keyguardManager?.isKeyguardLocked == true || powerManager?.isInteractive == false
        }.getOrDefault(false)

        val jarvisVoiceActive = JarvisLiveForegroundService.running ||
            JarvisLiveForegroundService.liveVoiceSessionActive ||
            JarvisVoiceService.isServiceRunning()

        val sleeping = config.availabilityStatus == AvailabilityStatus.SLEEPING
        val currentHour24 = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
        }.get(java.util.Calendar.HOUR_OF_DAY)
        val quietHours = config.isWithinQuietHours(currentHour24)

        return ArbiterEnvironmentSnapshot(
            isEmergencyAlertActive = UrgencyClassifier.isEmergencyAlertActiveNow(nowMs),
            isPhoneOrVoipCallActive = inCall,
            isJarvisVoiceSessionActive = jarvisVoiceActive,
            isMacroExecutionLockActive = MacroExecutionLock.isActiveNow(),
            isQuietHoursActive = quietHours,
            isSleepingStatus = sleeping,
            isDeviceSilentOrVibrate = silentOrVibrate,
            isSystemDndActive = dndActive,
            isVoiceOverrideModeActive = config.voiceOverrideActive,
            isPrivateHeadsetConnected = headsetConnected,
            isDeviceLocked = deviceLocked,
            hideReplyTextOnLockscreen = config.hideReplyTextOnLockscreen
        )
    }

    fun detectPrivateHeadsetConnected(audioManager: AudioManager?): Boolean {
        if (audioManager == null) return false
        return runCatching {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
                    else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Pure deterministic arbitration decision for a single commitment reminder.
     */
    fun evaluateSingleReminder(
        followUp: PendingFollowUp,
        env: ArbiterEnvironmentSnapshot,
        userTitle: String,
        context: Context? = null,
        isTestReminder: Boolean = false
    ): SpeechArbiterDecision {
        val cleanTitle = userTitle.trim().ifEmpty { "Sir" }
        val redactNotif = env.hideReplyTextOnLockscreen

        // Priority 1: Emergency Alert always preempts regular reminders
        if (env.isEmergencyAlertActive) {
            return SpeechArbiterDecision.Defer(
                retryAfterMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                reason = "emergency_alert_active",
                redactNotification = redactNotif
            )
        }

        // Priority 2: Active Phone/VoIP call, active JARVIS live voice session, or Phase 2 MacroExecutionLock
        if (env.isPhoneOrVoipCallActive) {
            return SpeechArbiterDecision.Defer(
                retryAfterMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                reason = "active_phone_or_voip_call",
                redactNotification = redactNotif
            )
        }
        if (env.isJarvisVoiceSessionActive && !isTestReminder) {
            return SpeechArbiterDecision.Defer(
                retryAfterMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                reason = "active_jarvis_voice_session",
                redactNotification = redactNotif
            )
        }
        if (env.isMacroExecutionLockActive) {
            return SpeechArbiterDecision.Defer(
                retryAfterMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                reason = "macro_execution_lock_active",
                redactNotification = redactNotif
            )
        }

        // Audio Silence / DND / Quiet Hours / Sleeping Guard (respecting Voice Override Mode or connected headset)
        val quietOrSilentReason = when {
            env.isSleepingStatus -> "sleeping_status"
            env.isQuietHoursActive -> "quiet_hours_active"
            env.isSystemDndActive -> "system_dnd_active"
            env.isDeviceSilentOrVibrate -> "device_silent_or_vibrate"
            else -> null
        }
        val audioOverrideAllowed = isTestReminder || env.isVoiceOverrideModeActive || env.isPrivateHeadsetConnected
        if (quietOrSilentReason != null && !audioOverrideAllowed) {
            return SpeechArbiterDecision.SilentNotificationOnly(
                reason = quietOrSilentReason,
                redactNotification = redactNotif
            )
        }

        // Lockscreen Privacy Guard (`Hide Reply Text on Lockscreen`)
        if (env.hideReplyTextOnLockscreen && env.isDeviceLocked && !env.isPrivateHeadsetConnected) {
            return SpeechArbiterDecision.SpeakPrivacySafe(
                spokenText = "$cleanTitle, you have a pending follow-up reminder ready.",
                redactNotification = true
            )
        }

        // Full Spoken Delivery with SenderNameSanitizer TTS hygiene
        val spokenText = buildSanitizedSpokenText(
            followUp = followUp,
            userTitle = cleanTitle,
            context = context
        )
        return SpeechArbiterDecision.SpeakFull(
            spokenText = spokenText,
            redactNotification = redactNotif
        )
    }

    /**
     * Anti-spam catch-up evaluator for multiple overdue/missed commitments after Doze/reboot/DND clear:
     * - `> 2 hours` past due -> silently mark `OVERDUE` (handoff to Phase 4, zero speech).
     * - `1` due within `30 minutes` -> speak normally.
     * - `2+` due within `30 minutes` -> single consolidated summary speech.
     */
    fun evaluateCatchUp(
        items: List<PendingFollowUp>,
        nowMs: Long,
        userTitle: String,
        redactForPrivacy: Boolean = false,
        context: Context? = null
    ): CatchUpEvaluation {
        val cleanTitle = userTitle.trim().ifEmpty { "Sir" }
        val stale = mutableListOf<PendingFollowUp>()
        val recentDue = mutableListOf<PendingFollowUp>()

        for (item in items) {
            val triggerAt = item.triggerAtMillis ?: continue
            if (!item.isActive || item.timingType != CommitmentTimingType.TIMED) continue
            val ageMs = nowMs - triggerAt
            when {
                ageMs > CommitmentReminderScheduler.STALE_OVERDUE_THRESHOLD_MS -> stale.add(item)
                ageMs in 0L..CommitmentReminderScheduler.RECENT_CATCH_UP_WINDOW_MS -> recentDue.add(item)
            }
        }

        val action = when (recentDue.size) {
            0 -> CatchUpAction.None
            1 -> CatchUpAction.SpeakSingle(recentDue.first())
            else -> {
                val summarySpeech = if (redactForPrivacy) {
                    "$cleanTitle, you have ${recentDue.size} pending follow-up reminders waiting in Messages."
                } else {
                    val distinctSenders = recentDue
                        .map { sanitizeSenderForTts(it.senderName, context) }
                        .filter { it.isNotBlank() && !it.equals("your contact", ignoreCase = true) }
                        .distinct()
                        .take(3)
                    val senderPhrase = when (distinctSenders.size) {
                        0 -> ""
                        1 -> " from ${distinctSenders[0]}"
                        2 -> " from ${distinctSenders[0]} and ${distinctSenders[1]}"
                        else -> " from ${distinctSenders[0]}, ${distinctSenders[1]}, and others"
                    }
                    "$cleanTitle, you have ${recentDue.size} pending follow-ups$senderPhrase. Open Messages to review or snooze them."
                }
                CatchUpAction.SpeakConsolidatedSummary(
                    items = recentDue,
                    spokenSummary = summarySpeech
                )
            }
        }
        return CatchUpEvaluation(staleToMarkOverdue = stale, action = action)
    }

    fun sanitizeSenderForTts(rawSenderName: String, context: Context? = null): String {
        val sanitized = AutoReplyHyperContextEngine.sanitizeSenderDisplayName(
            rawName = rawSenderName,
            context = context
        )
        if (sanitized.isBlank()) return "your contact"
        val symbolStripped = rawSenderName
            .replace(EXTRA_SYMBOLS_REGEX, " ")
            .replace(Regex("[^\\p{L}\\p{N}\\s'-]"), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val matchingRawToken = symbolStripped
            .split(" ")
            .firstOrNull { it.equals(sanitized, ignoreCase = true) }
        return matchingRawToken ?: sanitized
    }

    fun sanitizeSummaryForTts(rawSummary: String): String {
        val cleaned = rawSummary
            .replace(URL_REGEX, "a link")
            .replace(EXTRA_SYMBOLS_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trimEnd('.', '!', '?')
        return cleaned.take(140)
    }

    fun buildSanitizedSpokenText(
        followUp: PendingFollowUp,
        userTitle: String,
        context: Context? = null
    ): String {
        val cleanTitle = userTitle.trim().ifEmpty { "Sir" }
        val cleanSender = sanitizeSenderForTts(followUp.senderName, context)
        val cleanSummary = sanitizeSummaryForTts(followUp.summary)
        val summaryAlreadyMentionsSender = cleanSender != "your contact" &&
            cleanSummary.lowercase(Locale.ROOT).contains(cleanSender.lowercase(Locale.ROOT))

        return when {
            cleanSummary.isBlank() -> "$cleanTitle, reminder to follow up with $cleanSender."
            summaryAlreadyMentionsSender -> "$cleanTitle, reminder: $cleanSummary."
            else -> "$cleanTitle, reminder to follow up with $cleanSender: $cleanSummary."
        }
    }
}
