package com.jarvis.assistant.ui.theme

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.pow
import kotlin.math.roundToInt

enum class HapticStyle {
    /** Immediate subtle mechanical switch bottoming-out tick on pointer-down. */
    PRESS_DOWN,
    /** Continuous 5%-step detent notch when scrubbing a slider. */
    SLIDER_DETENT,
    LIGHT,
    MEDIUM,
    SUCCESS,
    ERROR,
    LONG_PRESS,
    /** Stage 1 boot wake-up subtle tick (scaled by user intensity slider). */
    BOOT_TICK,
    /** Stage 2 core lock-in crisp confirmation pulse (scaled by user intensity slider). */
    BOOT_CONFIRM
}

/**
 * Ultra-light eyes-free tactile state cues for blind, elderly, and hands-free users:
 * - LISTENING_READY: soft single pulse
 * - ACTION_CONFIRMED: gentle double pulse
 * - ERROR_OR_SAFETY_PAUSE: distinct low double buzz
 */
enum class EyesFreeCue {
    LISTENING_READY,
    ACTION_CONFIRMED,
    ERROR_OR_SAFETY_PAUSE
}

/**
 * 3-Tier Hardware-Adaptive Tactile Feedback Engine driven strictly by the Settings slider (10%..100%):
 * - Tier 1 (API 30+): Actuator Composition Primitives (`PRIMITIVE_LOW_TICK` / `TICK` / `CLICK`)
 *   using continuous `[0.12f .. 1.0f]` primitive intensity scale (never fixed unscaled OS presets).
 * - Tier 2 (API 26+ with amplitude control): Perceptual amplitude curve `[28 .. 255]` combined with
 *   subtle pulse-width scaling `[7ms .. 38ms]` so Gentle vs Soft vs Medium vs Strong feel clearly distinct.
 * - Tier 3 (Fixed-amplitude ERM motors & legacy): Pulse-width scaling `[7ms .. 48ms]` because ERM motors
 *   ignore amplitude — ensuring every slider notch changes physical vibration strength on ALL phones.
 */
object JarvisHaptics {
    const val DEFAULT_INTENSITY_PERCENT = 70
    const val UNIFIED_TAP_MS = 32L
    const val RAPID_TAP_THROTTLE_MS = 42L
    const val PRESS_TICK_THROTTLE_MS = 16L

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var intensityPercent: Int = DEFAULT_INTENSITY_PERCENT

    @Volatile
    private var lastPressTimestampMs: Long = 0L

    @Volatile
    private var lastDetentTimestampMs: Long = 0L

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

    /** Perceptual curve normalizing slider 10%..100% -> 0.0f..1.0f for hardware scaling. */
    private fun normalizedSlider(percent: Int): Float {
        return ((percent.coerceIn(10, 100) - 10) / 90f).coerceIn(0f, 1f)
    }

    /** Amplitude curve mapping 10%..100% into Android VibrationEffect amplitude [28..255]. */
    fun amplitudeForIntensity(percent: Int): Int {
        val norm = normalizedSlider(percent)
        return (28f + norm.pow(1.18f) * 227f).roundToInt().coerceIn(28, 255)
    }

    /** Scales continuous pulse width in ms cleanly from 10%..100% for both amplitude & ERM devices. */
    fun durationForStyle(style: HapticStyle, percent: Int, hasAmplitudeControl: Boolean): Long {
        val norm = normalizedSlider(percent)
        val unifiedTapMs = if (hasAmplitudeControl) (16f + norm * 20f).toLong() else (14f + norm * 26f).toLong()
        return when (style) {
            HapticStyle.BOOT_TICK -> if (hasAmplitudeControl) (10f + norm * 10f).toLong() else (9f + norm * 13f).toLong()
            HapticStyle.PRESS_DOWN,
            HapticStyle.SLIDER_DETENT,
            HapticStyle.LIGHT,
            HapticStyle.MEDIUM,
            HapticStyle.BOOT_CONFIRM -> unifiedTapMs
            HapticStyle.SUCCESS -> if (hasAmplitudeControl) (14f + norm * 16f).toLong() else (12f + norm * 20f).toLong()
            HapticStyle.ERROR -> if (hasAmplitudeControl) (18f + norm * 20f).toLong() else (16f + norm * 24f).toLong()
            HapticStyle.LONG_PRESS -> if (hasAmplitudeControl) (22f + norm * 24f).toLong() else (20f + norm * 32f).toLong()
        }
    }

    fun perform(context: Context, style: HapticStyle) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        when (style) {
            HapticStyle.PRESS_DOWN -> {
                if (now - lastPressTimestampMs < PRESS_TICK_THROTTLE_MS) return
                lastPressTimestampMs = now
            }
            HapticStyle.SLIDER_DETENT -> {
                if (now - lastDetentTimestampMs < PRESS_TICK_THROTTLE_MS) return
                lastDetentTimestampMs = now
            }
            HapticStyle.LIGHT, HapticStyle.MEDIUM -> {
                if (now - lastTapTimestampMs < RAPID_TAP_THROTTLE_MS) return
                lastTapTimestampMs = now
            }
            else -> Unit
        }
        trigger(context, style, intensityPercent)
    }

    /** Pure JVM-testable mapping from eyes-free cue state to tactile feedback style. */
    fun styleForEyesFreeCue(cue: EyesFreeCue): HapticStyle = when (cue) {
        EyesFreeCue.LISTENING_READY -> HapticStyle.LIGHT
        EyesFreeCue.ACTION_CONFIRMED -> HapticStyle.SUCCESS
        EyesFreeCue.ERROR_OR_SAFETY_PAUSE -> HapticStyle.ERROR
    }

    /**
     * Dispatches subtle eyes-free state cues respecting device silent mode (`RINGER_MODE_SILENT`).
     * Works in both normal and vibrate ringer modes.
     */
    fun playEyesFreeCue(context: Context, cue: EyesFreeCue): Boolean {
        if (!enabled) return false
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        val ringerMode = runCatching { am?.ringerMode ?: android.media.AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(android.media.AudioManager.RINGER_MODE_NORMAL)
        if (ringerMode == android.media.AudioManager.RINGER_MODE_SILENT) {
            return false
        }
        perform(context, styleForEyesFreeCue(cue))
        return true
    }

    fun preview(context: Context, customIntensity: Int) {
        val now = System.currentTimeMillis()
        if (now - lastDetentTimestampMs < 24L) return
        lastDetentTimestampMs = now
        trigger(context, HapticStyle.MEDIUM, customIntensity.coerceIn(10, 100))
    }

    fun performSliderDetent(context: Context, customIntensity: Int = intensityPercent) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - lastDetentTimestampMs < 20L) return
        lastDetentTimestampMs = now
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

            val norm = normalizedSlider(intensity)
            val basePrimitiveScale = (0.14f + norm.pow(1.08f) * 0.86f).coerceIn(0.12f, 1.0f)

            // Tier 1 (API 30+): Actuator Composition Primitives scaled continuously by slider intensity
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val composed = tryBuildScaledComposition(vibrator, style, basePrimitiveScale)
                if (composed != null) {
                    vibrator.vibrate(composed)
                    return
                }
            }

            // Tier 2 (API 26+ amplitude control) & Tier 3 (ERM duration-scaled fallback)
            val hasAmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.hasAmplitudeControl()
            } else {
                false
            }
            val scaledAmp = if (hasAmp) amplitudeForIntensity(intensity) else -1
            val durationMs = durationForStyle(style, intensity, hasAmp)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ampForEffect = { multiplier: Float ->
                    if (hasAmp) (scaledAmp * multiplier).roundToInt().coerceIn(24, 255)
                    else VibrationEffect.DEFAULT_AMPLITUDE
                }
                val effect = when (style) {
                    HapticStyle.SUCCESS -> {
                        val d1 = (durationMs * 0.9f).toLong().coerceAtLeast(10L)
                        val d2 = (durationMs * 1.1f).toLong().coerceAtLeast(12L)
                        if (hasAmp) {
                            VibrationEffect.createWaveform(
                                longArrayOf(0L, d1, 38L, d2),
                                intArrayOf(0, ampForEffect(0.75f), 0, ampForEffect(1.0f)),
                                -1
                            )
                        } else {
                            VibrationEffect.createWaveform(longArrayOf(0L, d1, 38L, d2), -1)
                        }
                    }
                    HapticStyle.ERROR -> {
                        val d = durationMs.coerceAtLeast(14L)
                        if (hasAmp) {
                            VibrationEffect.createWaveform(
                                longArrayOf(0L, d, 46L, d),
                                intArrayOf(0, ampForEffect(1.0f), 0, ampForEffect(1.0f)),
                                -1
                            )
                        } else {
                            VibrationEffect.createWaveform(longArrayOf(0L, d, 46L, d), -1)
                        }
                    }
                    HapticStyle.BOOT_TICK -> VibrationEffect.createOneShot(durationMs, ampForEffect(0.60f))
                    HapticStyle.PRESS_DOWN,
                    HapticStyle.SLIDER_DETENT,
                    HapticStyle.LIGHT,
                    HapticStyle.MEDIUM,
                    HapticStyle.BOOT_CONFIRM,
                    HapticStyle.LONG_PRESS -> VibrationEffect.createOneShot(durationMs, ampForEffect(1.0f))
                }
                vibrator.vibrate(effect)
            } else {
                vibrator.vibrate(durationMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun tryBuildScaledComposition(
        vibrator: Vibrator,
        style: HapticStyle,
        baseScale: Float
    ): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val tickSupported = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
            val clickSupported = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
            val lowTickSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            } else {
                false
            }
            if (!tickSupported && !clickSupported && !lowTickSupported) return null

            val comp = VibrationEffect.startComposition()
            val pickTick = when {
                tickSupported -> VibrationEffect.Composition.PRIMITIVE_TICK
                lowTickSupported -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                else -> VibrationEffect.Composition.PRIMITIVE_CLICK
            }
            val pickLow = when {
                lowTickSupported -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                tickSupported -> VibrationEffect.Composition.PRIMITIVE_TICK
                else -> VibrationEffect.Composition.PRIMITIVE_CLICK
            }
            val pickClick = when {
                clickSupported -> VibrationEffect.Composition.PRIMITIVE_CLICK
                else -> pickTick
            }

            when (style) {
                HapticStyle.BOOT_TICK -> comp.addPrimitive(pickLow, (baseScale * 0.52f).coerceIn(0.10f, 1.0f))
                HapticStyle.PRESS_DOWN,
                HapticStyle.SLIDER_DETENT,
                HapticStyle.LIGHT,
                HapticStyle.MEDIUM,
                HapticStyle.BOOT_CONFIRM -> comp.addPrimitive(pickClick, baseScale.coerceIn(0.14f, 1.0f))
                HapticStyle.LONG_PRESS -> {
                    comp.addPrimitive(pickClick, baseScale.coerceIn(0.16f, 1.0f))
                    comp.addPrimitive(pickTick, (baseScale * 0.72f).coerceIn(0.12f, 1.0f), 26)
                }
                HapticStyle.SUCCESS -> {
                    comp.addPrimitive(pickTick, (baseScale * 0.78f).coerceIn(0.12f, 1.0f))
                    comp.addPrimitive(pickClick, baseScale.coerceIn(0.15f, 1.0f), 42)
                }
                HapticStyle.ERROR -> {
                    comp.addPrimitive(pickClick, baseScale.coerceIn(0.16f, 1.0f))
                    comp.addPrimitive(pickClick, baseScale.coerceIn(0.16f, 1.0f), 48)
                }
            }
            comp.compose()
        } catch (_: Exception) {
            null
        }
    }
}
