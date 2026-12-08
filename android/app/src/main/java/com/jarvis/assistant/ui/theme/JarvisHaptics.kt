package com.jarvis.assistant.ui.theme

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

enum class HapticStyle {
    LIGHT,
    MEDIUM,
    SUCCESS,
    ERROR,
    LONG_PRESS,
    /** Stage 1 boot wake-up subtle low-intensity tick (EFFECT_TICK on API 29+). */
    BOOT_TICK,
    /** Stage 2 core lock-in crisp confirmation pulse (EFFECT_CLICK on API 29+). */
    BOOT_CONFIRM
}

/**
 * Intensity-scaled native Android tactile feedback matching the web Haptics slider (10%..100%)
 * plus hardware-crisp predefined VibrationEffect primitives for the cold-launch choreography.
 */
object JarvisHaptics {
    @Volatile
    var enabled: Boolean = true

    @Volatile
    var intensityPercent: Int = 55

    fun updateConfig(isEnabled: Boolean, intensityFraction: Float) {
        enabled = isEnabled
        intensityPercent = (intensityFraction.coerceIn(0.1f, 1.0f) * 100f).toInt().coerceIn(10, 100)
    }

    fun labelForIntensity(percent: Int): String = when {
        percent <= 25 -> "Gentle"
        percent <= 70 -> "Balanced"
        else -> "Strong"
    }

    fun perform(context: Context, style: HapticStyle) {
        if (!enabled) return
        trigger(context, style, intensityPercent)
    }

    fun preview(context: Context, customIntensity: Int) {
        trigger(context, HapticStyle.MEDIUM, customIntensity.coerceIn(10, 100))
    }

    @Suppress("DEPRECATION")
    private fun trigger(context: Context, style: HapticStyle, intensity: Int) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vibrator.hasVibrator()) return

            // Predefined flagship crisp cues for the cold-launch choreography on API 29+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                when (style) {
                    HapticStyle.BOOT_TICK -> {
                        vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                        return
                    }
                    HapticStyle.BOOT_CONFIRM -> {
                        vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                        return
                    }
                    else -> Unit
                }
            }

            val scaledAmp = ((intensity.coerceIn(10, 100) / 100f) * 255f).toInt().coerceIn(20, 255)
            val durationMs = when (style) {
                HapticStyle.LIGHT, HapticStyle.BOOT_TICK -> 12L
                HapticStyle.MEDIUM, HapticStyle.BOOT_CONFIRM -> 22L
                HapticStyle.SUCCESS -> 28L
                HapticStyle.ERROR -> 45L
                HapticStyle.LONG_PRESS -> 36L
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = when (style) {
                    HapticStyle.SUCCESS -> VibrationEffect.createWaveform(
                        longArrayOf(0L, 18L, 38L, 26L),
                        intArrayOf(0, (scaledAmp * 0.75f).toInt().coerceIn(20, 255), 0, scaledAmp),
                        -1
                    )
                    HapticStyle.ERROR -> VibrationEffect.createWaveform(
                        longArrayOf(0L, 28L, 35L, 28L),
                        intArrayOf(0, scaledAmp, 0, scaledAmp),
                        -1
                    )
                    HapticStyle.BOOT_TICK -> VibrationEffect.createOneShot(
                        12L,
                        (scaledAmp * 0.65f).toInt().coerceIn(20, 255)
                    )
                    else -> VibrationEffect.createOneShot(durationMs, scaledAmp)
                }
                vibrator.vibrate(effect)
            } else {
                vibrator.vibrate(durationMs)
            }
        } catch (_: Exception) {
        }
    }
}
