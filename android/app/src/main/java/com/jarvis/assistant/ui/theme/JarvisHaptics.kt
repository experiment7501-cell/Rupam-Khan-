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
 * Intensity-scaled native Android tactile feedback matching v87 `src/lib/haptics.ts`:
 * - Default intensity: 70%
 * - 4-tier labels: Gentle (<=30), Soft (<=60), Medium (<=85), Strong (>85)
 * - Unified 32ms tap pulse with 42ms rapid-tap throttle
 * - Double-pulse Success [32ms, 42ms, 32ms] & Error [36ms, 48ms, 36ms]
 * - Hardware-crisp predefined VibrationEffect primitives for the cold-launch choreography
 */
object JarvisHaptics {
    const val DEFAULT_INTENSITY_PERCENT = 70
    const val UNIFIED_TAP_MS = 32L
    const val RAPID_TAP_THROTTLE_MS = 42L

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var intensityPercent: Int = DEFAULT_INTENSITY_PERCENT

    @Volatile
    private var lastTapTimestampMs: Long = 0L

    fun updateConfig(isEnabled: Boolean, intensityFraction: Float) {
        enabled = isEnabled
        intensityPercent = (intensityFraction.coerceIn(0.1f, 1.0f) * 100f).toInt().coerceIn(10, 100)
    }

    /** Exact v87 4-tier intensity label buckets matching `getHapticIntensityLabel()`. */
    fun labelForIntensity(percent: Int): String = when {
        percent <= 30 -> "Gentle"
        percent <= 60 -> "Soft"
        percent <= 85 -> "Medium"
        else -> "Strong"
    }

    /** Amplitude curve mapping 10%..100% into crisp Android VibrationEffect amplitude [26..255]. */
    fun amplitudeForIntensity(percent: Int): Int {
        val clamped = percent.coerceIn(10, 100)
        return ((clamped / 100f) * 255f).toInt().coerceIn(26, 255)
    }

    fun perform(context: Context, style: HapticStyle) {
        if (!enabled) return
        if (style == HapticStyle.LIGHT || style == HapticStyle.MEDIUM) {
            val now = System.currentTimeMillis()
            if (now - lastTapTimestampMs < RAPID_TAP_THROTTLE_MS) return
            lastTapTimestampMs = now
        }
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

            val scaledAmp = amplitudeForIntensity(intensity)
            val durationMs = when (style) {
                HapticStyle.LIGHT, HapticStyle.MEDIUM -> UNIFIED_TAP_MS
                HapticStyle.BOOT_TICK -> 16L
                HapticStyle.BOOT_CONFIRM -> UNIFIED_TAP_MS
                HapticStyle.SUCCESS -> UNIFIED_TAP_MS
                HapticStyle.ERROR -> 36L
                HapticStyle.LONG_PRESS -> 40L
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = when (style) {
                    HapticStyle.SUCCESS -> VibrationEffect.createWaveform(
                        longArrayOf(0L, 32L, 42L, 32L),
                        intArrayOf(0, (scaledAmp * 0.85f).toInt().coerceIn(26, 255), 0, scaledAmp),
                        -1
                    )
                    HapticStyle.ERROR -> VibrationEffect.createWaveform(
                        longArrayOf(0L, 36L, 48L, 36L),
                        intArrayOf(0, scaledAmp, 0, scaledAmp),
                        -1
                    )
                    HapticStyle.BOOT_TICK -> VibrationEffect.createOneShot(
                        16L,
                        (scaledAmp * 0.65f).toInt().coerceIn(26, 255)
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
