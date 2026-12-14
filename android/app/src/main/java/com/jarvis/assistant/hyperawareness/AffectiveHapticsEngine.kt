package com.jarvis.assistant.hyperawareness

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

enum class EmotionalHapticSignature {
    JOY_PRIDE,
    HURT_GRUMPY,
    DEEP_EMPATHY,
    SASSY_CHAOS
}

/**
 * JARVIS V3 Ultra — Android API 35-37 Safe Emotional Haptics Engine.
 *
 * Confirmed Design Decision: Fires ONLY on proactive Whisper Cards and major mood state shifts.
 * Respects DND, Silent ringer mode, and system haptic preference (`HAPTIC_FEEDBACK_ENABLED`).
 *
 * Safeguard #1: Always notifies `LocalAcousticMoodSensor.notifyHapticPulse()` before firing
 * so vibration motor resonance never falsely triggers `HYPED` or `STRESSED`.
 */
object AffectiveHapticsEngine {

    /**
     * Optional test hook invoked whenever a haptic signature is actually dispatched (or skipped
     * with reason) for deterministic Robolectric API 35 testing.
     */
    @Volatile
    var dispatchObserverForTesting: ((signature: EmotionalHapticSignature, fired: Boolean, reason: String) -> Unit)? = null

    @Volatile
    internal var interruptionFilterOverrideForTesting: Int? = null

    fun triggerForWhisperCard(
        context: Context,
        state: JarvisAffectiveStateRecord,
        drive: DominantInternalDrive = state.dominantDrive,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val signature = resolveSignature(state, drive, nowMillis)
        return triggerSignature(context, signature, nowMillis)
    }

    fun triggerMajorMoodShift(
        context: Context,
        state: JarvisAffectiveStateRecord,
        drive: DominantInternalDrive = state.dominantDrive,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val signature = resolveSignature(state, drive, nowMillis)
        return triggerSignature(context, signature, nowMillis)
    }

    fun resolveSignature(
        state: JarvisAffectiveStateRecord,
        drive: DominantInternalDrive,
        nowMillis: Long = System.currentTimeMillis()
    ): EmotionalHapticSignature {
        val activeAfterglow = state.activeAfterglowAt(nowMillis)
        return when {
            drive == DominantInternalDrive.DEEP_EMPATHY ||
                activeAfterglow == AfterglowTag.DEEP_BOND ||
                activeAfterglow == AfterglowTag.QUIET_CARE -> EmotionalHapticSignature.DEEP_EMPATHY

            drive == DominantInternalDrive.PRIDE_HYPE ||
                activeAfterglow == AfterglowTag.PRIDE_WARMTH ||
                state.valence >= 80f -> EmotionalHapticSignature.JOY_PRIDE

            state.hurtScore >= 25f -> EmotionalHapticSignature.HURT_GRUMPY

            state.momentumState == EmotionalMomentumState.BANTER_COMBO ||
                activeAfterglow == AfterglowTag.PLAYFUL_BUZZ ||
                state.arousal >= 72f -> EmotionalHapticSignature.SASSY_CHAOS

            else -> EmotionalHapticSignature.DEEP_EMPATHY
        }
    }

    fun triggerSignature(
        context: Context,
        signature: EmotionalHapticSignature,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val appCtx = context.applicationContext
        val blockReason = checkEnvironmentBlockReason(appCtx)
        if (blockReason != null) {
            dispatchObserverForTesting?.invoke(signature, false, blockReason)
            return false
        }

        // Safeguard #1: Arm 300ms mic suppression window BEFORE motor activation
        LocalAcousticMoodSensor.notifyHapticPulse(nowMillis)

        return try {
            val vibrator = resolveVibrator(appCtx)
            if (vibrator == null || !vibrator.hasVibrator()) {
                dispatchObserverForTesting?.invoke(signature, false, "no_vibrator")
                return false
            }

            val hasAmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { vibrator.hasAmplitudeControl() }.getOrDefault(false)
            } else {
                false
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = buildVibrationEffect(signature, hasAmp)
                vibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(25L)
            }
            dispatchObserverForTesting?.invoke(signature, true, "dispatched")
            true
        } catch (_: Throwable) {
            dispatchObserverForTesting?.invoke(signature, false, "vibrator_exception_guarded")
            false
        }
    }

    internal fun checkEnvironmentBlockReason(context: Context): String? {
        // 1. Respect system Haptic Feedback toggle
        val hapticEnabled = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            )
        }.getOrDefault(1)
        if (hapticEnabled == 0) {
            return "system_haptics_disabled"
        }

        // 2. Respect Silent ringer mode
        val ringerMode = runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        }.getOrDefault(AudioManager.RINGER_MODE_NORMAL)
        if (ringerMode == AudioManager.RINGER_MODE_SILENT) {
            return "ringer_silent"
        }

        // 3. Respect Do Not Disturb (DND)
        val interruptionFilter = interruptionFilterOverrideForTesting ?: runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
        if (interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) {
            return "dnd_active"
        }

        return null
    }

    private fun resolveVibrator(context: Context): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildVibrationEffect(
        signature: EmotionalHapticSignature,
        hasAmplitudeControl: Boolean
    ): VibrationEffect {
        return when (signature) {
            EmotionalHapticSignature.JOY_PRIDE -> {
                // Double crisp upbeat pulse: 15ms, gap 80ms, 25ms
                val timings = longArrayOf(0L, 15L, 80L, 25L)
                if (hasAmplitudeControl) {
                    VibrationEffect.createWaveform(timings, intArrayOf(0, 140, 0, 200), -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
            }

            EmotionalHapticSignature.HURT_GRUMPY -> {
                // Single muted low-amplitude 30ms thump
                val amp = if (hasAmplitudeControl) 75 else VibrationEffect.DEFAULT_AMPLITUDE
                VibrationEffect.createOneShot(30L, amp)
            }

            EmotionalHapticSignature.DEEP_EMPATHY -> {
                // Soft, slow, minimal-amplitude 40ms breath pulse
                val amp = if (hasAmplitudeControl) 45 else VibrationEffect.DEFAULT_AMPLITUDE
                VibrationEffect.createOneShot(40L, amp)
            }

            EmotionalHapticSignature.SASSY_CHAOS -> {
                // Quick playful double-tap: 12ms, gap 50ms, 12ms
                val timings = longArrayOf(0L, 12L, 50L, 12L)
                if (hasAmplitudeControl) {
                    VibrationEffect.createWaveform(timings, intArrayOf(0, 155, 0, 155), -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
            }
        }
    }

    fun clearForTesting() {
        dispatchObserverForTesting = null
        interruptionFilterOverrideForTesting = null
    }
}
