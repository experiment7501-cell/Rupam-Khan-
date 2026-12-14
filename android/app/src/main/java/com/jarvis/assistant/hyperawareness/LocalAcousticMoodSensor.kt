package com.jarvis.assistant.hyperawareness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import kotlin.math.sqrt

/**
 * JARVIS V3 Ultra — Passive Zero-Contention Local Acoustic Mood Sensor (0 API Tokens).
 *
 * Strictly PASSIVE observer: NEVER instantiates or opens `AudioRecord` or `MediaRecorder`.
 * Consumes existing RMS/noise-floor callbacks and utterance pace/pause metrics from the
 * active Live Voice / STT pipeline.
 *
 * Built-in Production Safeguards:
 * - Safeguard #1 (Haptic-to-Mic Self-Trigger Guard): ignores RMS/amplitude frames for
 *   300ms after `AffectiveHapticsEngine` fires a vibration pulse so motor resonance never
 *   falsely triggers `HYPED` or `STRESSED`.
 * - Noise-floor calibration & variance gating: constant fan/AC background hum (flat energy
 *   variance) never triggers false `HYPED` or `STRESSED`.
 * - Temporal hysteresis: requires consecutive matching windows before shifting state.
 */
object LocalAcousticMoodSensor {

    const val HAPTIC_SUPPRESSION_WINDOW_MS = 300L
    const val HYSTERESIS_REQUIRED_WINDOWS = 2
    private const val FRAME_RING_CAPACITY = 12
    private const val MOOD_STALE_TIMEOUT_MS = 90_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val snrRing = ArrayDeque<Float>(FRAME_RING_CAPACITY)
    private var adaptiveNoiseFloor: Float = 0.03f
    private var hapticSuppressUntilMs: Long = 0L

    private var candidateMood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL
    private var candidateStreak: Int = 0
    private var lastWordsPerSecond: Float = 0f
    private var lastPauseRatio: Float = 0f
    private var lastUpdatedWallClockMs: Long = 0L

    private val _snapshotFlow = MutableStateFlow(AcousticMoodSnapshot())
    val snapshotFlow: StateFlow<AcousticMoodSnapshot> = _snapshotFlow.asStateFlow()

    val currentSnapshot: AcousticMoodSnapshot
        get() {
            val snap = _snapshotFlow.value
            if (snap.mood != AcousticMoodFlag.NEUTRAL && snap.updatedAtMs > 0L) {
                val isStale = if (clockOverrideForTesting != null) {
                    (nowMs() - snap.updatedAtMs) > MOOD_STALE_TIMEOUT_MS
                } else {
                    lastUpdatedWallClockMs > 0L &&
                        (System.currentTimeMillis() - lastUpdatedWallClockMs) > MOOD_STALE_TIMEOUT_MS
                }
                if (isStale) {
                    return snap.copy(mood = AcousticMoodFlag.NEUTRAL, confidence = 0f)
                }
            }
            return snap
        }

    /**
     * Safeguard #1: Invoked by `AffectiveHapticsEngine` right before firing any vibration pulse.
     * Suppresses RMS/amplitude ingestion for 300ms so device motor resonance cannot self-trigger
     * `HYPED` or `STRESSED`.
     */
    fun notifyHapticPulse(nowMillis: Long = nowMs()) {
        suppressForWindowMs(HAPTIC_SUPPRESSION_WINDOW_MS, nowMillis)
    }

    /**
     * Suppresses passive RMS ingestion for [durationMs] (clamped >= 300ms) from [nowMillis].
     * Used by V4.5 tactile breathing pacer to hold suppression during pulses plus a 300ms tail.
     */
    fun suppressForWindowMs(durationMs: Long, nowMillis: Long = nowMs()) {
        val safeDuration = durationMs.coerceAtLeast(HAPTIC_SUPPRESSION_WINDOW_MS)
        synchronized(lock) {
            hapticSuppressUntilMs = maxOf(hapticSuppressUntilMs, nowMillis + safeDuration)
            val cur = _snapshotFlow.value
            _snapshotFlow.value = cur.copy(hapticSuppressed = true)
        }
    }

    fun isHapticSuppressed(nowMillis: Long = nowMs()): Boolean {
        synchronized(lock) {
            return nowMillis < hapticSuppressUntilMs
        }
    }

    /**
     * Passive RMS frame callback from existing mic/voice amplitude pipelines.
     * Accepts normalized RMS (`0f..1f`, or raw PCM RMS which is normalized cleanly).
     */
    fun onRmsFrame(
        rawRms: Float,
        noiseFloorHint: Float? = null,
        nowMillis: Long = nowMs()
    ): AcousticMoodSnapshot {
        val normRms = normalizeRms(rawRms)
        synchronized(lock) {
            if (nowMillis < hapticSuppressUntilMs) {
                val cur = _snapshotFlow.value.copy(hapticSuppressed = true)
                _snapshotFlow.value = cur
                return cur
            }

            if (noiseFloorHint != null && noiseFloorHint >= 0f) {
                val normFloor = normalizeRms(noiseFloorHint)
                adaptiveNoiseFloor = (adaptiveNoiseFloor * 0.7f + normFloor * 0.3f).coerceIn(0.01f, 0.85f)
            } else if (normRms < adaptiveNoiseFloor * 1.15f) {
                // Slowly track ambient noise floor downward/steady
                adaptiveNoiseFloor = (adaptiveNoiseFloor * 0.92f + normRms * 0.08f).coerceIn(0.01f, 0.85f)
            }

            val snrExcess = (normRms - adaptiveNoiseFloor).coerceAtLeast(0f)
            if (snrRing.size >= FRAME_RING_CAPACITY) {
                snrRing.removeFirst()
            }
            snrRing.addLast(snrExcess)

            val meanSnr = snrRing.average().toFloat()
            val variance = computeVariance(snrRing, meanSnr)
            val stdDev = sqrt(variance.coerceAtLeast(0f))

            val proposed = classifyAcousticMood(
                meanSnrExcess = meanSnr,
                snrStdDev = stdDev,
                wordsPerSecond = lastWordsPerSecond,
                pauseRatio = lastPauseRatio
            )

            return applyHysteresisLocked(
                proposedMood = proposed.first,
                proposedConfidence = proposed.second,
                snrExcess = meanSnr,
                energyVariance = stdDev,
                nowMillis = nowMillis
            )
        }
    }

    /**
     * Passive utterance timing callback (word count, total duration, pause duration) from
     * existing STT / Live Voice transcripts. Never touches audio hardware.
     */
    fun onUtteranceMetrics(
        wordCount: Int,
        durationMs: Long,
        pauseDurationMs: Long = 0L,
        nowMillis: Long = nowMs()
    ): AcousticMoodSnapshot {
        synchronized(lock) {
            if (durationMs <= 0L || wordCount <= 0) {
                return _snapshotFlow.value
            }
            val durationSec = (durationMs.toFloat() / 1000f).coerceAtLeast(0.25f)
            lastWordsPerSecond = (wordCount.toFloat() / durationSec).coerceIn(0.1f, 8.0f)
            lastPauseRatio = (pauseDurationMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 0.95f)

            val meanSnr = if (snrRing.isEmpty()) 0.12f else snrRing.average().toFloat()
            val stdDev = if (snrRing.isEmpty()) 0.04f else sqrt(computeVariance(snrRing, meanSnr).coerceAtLeast(0f))

            val proposed = classifyAcousticMood(
                meanSnrExcess = meanSnr,
                snrStdDev = stdDev,
                wordsPerSecond = lastWordsPerSecond,
                pauseRatio = lastPauseRatio
            )

            return applyHysteresisLocked(
                proposedMood = proposed.first,
                proposedConfidence = proposed.second,
                snrExcess = meanSnr,
                energyVariance = stdDev,
                nowMillis = nowMillis
            )
        }
    }

    private fun classifyAcousticMood(
        meanSnrExcess: Float,
        snrStdDev: Float,
        wordsPerSecond: Float,
        pauseRatio: Float
    ): Pair<AcousticMoodFlag, Float> {
        // Constant fan/AC hum produces near-zero variance across frames -> ignore as ambient noise
        val isSteadyAmbientHum = snrRing.size >= 4 && snrStdDev < 0.015f && wordsPerSecond <= 0f
        if (isSteadyAmbientHum) {
            return AcousticMoodFlag.NEUTRAL to 0.1f
        }

        // EXHAUSTED: very slow speech or long pauses with low vocal energy
        if ((wordsPerSecond in 0.1f..1.45f && pauseRatio >= 0.35f) ||
            (wordsPerSecond in 0.1f..1.35f && meanSnrExcess < 0.14f)
        ) {
            return AcousticMoodFlag.EXHAUSTED to 0.78f
        }

        // STRESSED: rapid tense speech (>= 3.6 wps) OR strained high pause jitter + elevated SNR
        if ((wordsPerSecond >= 3.6f && pauseRatio >= 0.18f) ||
            (wordsPerSecond >= 3.8f && meanSnrExcess >= 0.18f && snrStdDev >= 0.03f)
        ) {
            return AcousticMoodFlag.STRESSED to 0.80f
        }

        // HYPED: lively dynamic voice (high SNR excess + lively variance + upbeat cadence)
        if ((meanSnrExcess >= 0.28f && snrStdDev >= 0.045f && (wordsPerSecond == 0f || wordsPerSecond in 2.2f..3.75f)) ||
            (wordsPerSecond in 2.6f..3.55f && meanSnrExcess >= 0.22f && pauseRatio < 0.18f)
        ) {
            return AcousticMoodFlag.HYPED to 0.82f
        }

        return AcousticMoodFlag.NEUTRAL to 0.25f
    }

    private fun applyHysteresisLocked(
        proposedMood: AcousticMoodFlag,
        proposedConfidence: Float,
        snrExcess: Float,
        energyVariance: Float,
        nowMillis: Long
    ): AcousticMoodSnapshot {
        val current = _snapshotFlow.value
        val resolvedMood = if (proposedMood == current.mood) {
            candidateMood = proposedMood
            candidateStreak = HYSTERESIS_REQUIRED_WINDOWS
            proposedMood
        } else {
            if (proposedMood == candidateMood) {
                candidateStreak++
            } else {
                candidateMood = proposedMood
                candidateStreak = 1
            }
            if (candidateStreak >= HYSTERESIS_REQUIRED_WINDOWS) {
                proposedMood
            } else {
                current.mood
            }
        }

        val updated = AcousticMoodSnapshot(
            mood = resolvedMood,
            confidence = if (resolvedMood == proposedMood) proposedConfidence else current.confidence,
            snrExcess = snrExcess,
            wordsPerSecond = lastWordsPerSecond,
            pauseRatio = lastPauseRatio,
            energyVariance = energyVariance,
            updatedAtMs = nowMillis,
            hapticSuppressed = false
        )
        lastUpdatedWallClockMs = System.currentTimeMillis()
        _snapshotFlow.value = updated
        return updated
    }

    private fun normalizeRms(raw: Float): Float {
        if (!raw.isFinite() || raw <= 0f) return 0f
        return when {
            raw <= 1.0f -> raw
            raw <= 100.0f -> (raw / 100f).coerceIn(0f, 1f)
            else -> (raw / 32767f).coerceIn(0f, 1f)
        }
    }

    private fun computeVariance(values: Collection<Float>, mean: Float): Float {
        if (values.size < 2) return 0f
        var sumSq = 0f
        for (v in values) {
            val d = v - mean
            sumSq += d * d
        }
        return sumSq / values.size
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            snrRing.clear()
            adaptiveNoiseFloor = 0.03f
            hapticSuppressUntilMs = 0L
            candidateMood = AcousticMoodFlag.NEUTRAL
            candidateStreak = 0
            lastWordsPerSecond = 0f
            lastPauseRatio = 0f
            lastUpdatedWallClockMs = 0L
            _snapshotFlow.value = AcousticMoodSnapshot()
        }
    }
}
