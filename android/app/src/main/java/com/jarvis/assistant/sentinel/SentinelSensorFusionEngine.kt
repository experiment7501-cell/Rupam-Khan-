package com.jarvis.assistant.sentinel

import kotlin.math.abs

/**
 * JARVIS V7 — Smart Phone Guards Sensor & Battery Fusion Engine.
 *
 * Deterministic physical-world gating (Pocket Guard purged):
 * 1. Charger Guard:
 *    - Target `%` alert (`80`, `85`, `90`, `95` — default `85%`) fires once per charge cycle.
 *    - Disconnect (`!isCharging` after `wasCharging`) triggers with 2–3s configurable grace (default 3000ms).
 * 2. Table Lift Guard:
 *    - Requires `>= 2000ms` stationary baseline (`linearAccel < 0.6 m/s^2`),
 *    - Rejects brief `< 150ms` table bumps / notification vibrations cleanly,
 *    - Triggers on sustained lift/tilt `> 300ms` (`linearAccel >= 2.1 m/s^2` or tilt delta `>= 22 deg`),
 *      after which SentinelGuardService speaks once and auto-disarms Table Guard until re-armed.
 */
class SentinelSensorFusionEngine(
    private val chargerGraceMs: Long = DEFAULT_CHARGER_GRACE_MS,
    private val tableGraceMs: Long = DEFAULT_TABLE_GRACE_MS
) {
    private var wasCharging: Boolean = false

    // Table Lift Guard stationary baseline & sustained lift tracker
    private var stationarySinceMs: Long = -1L
    private var baselineEstablished: Boolean = false
    private var baselineTiltDeg: Float = 0f
    private var liftStartedAtMs: Long = -1L

    fun reset() {
        wasCharging = false
        resetTableBaseline()
    }

    fun resetTableBaseline() {
        stationarySinceMs = -1L
        baselineEstablished = false
        baselineTiltDeg = 0f
        liftStartedAtMs = -1L
    }

    fun evaluateChargerTargetReached(
        isCharging: Boolean,
        batteryPercent: Int,
        targetPercent: Int,
        alreadyNotifiedThisCycle: Boolean
    ): Boolean {
        if (!isCharging || alreadyNotifiedThisCycle || batteryPercent !in 0..100) return false
        return batteryPercent >= targetPercent.coerceIn(80, 95)
    }

    fun evaluateSample(
        sample: SensorFusionSample,
        enabledModes: Set<SentinelGuardMode>
    ): SensorFusionVerdict {
        // 1. Charger Guard disconnect detection
        if (SentinelGuardMode.CHARGER_GUARD in enabledModes) {
            if (wasCharging && !sample.isCharging) {
                wasCharging = false
                return SensorFusionVerdict(
                    triggered = true,
                    mode = SentinelGuardMode.CHARGER_GUARD,
                    graceWindowMs = chargerGraceMs.coerceIn(2_000L, 3_000L),
                    reason = "Charger disconnected while Charger Guard armed"
                )
            }
        }
        wasCharging = sample.isCharging

        // 2. Table Lift Guard (>= 2s stationary baseline + sustained lift/tilt > 300ms)
        if (SentinelGuardMode.TABLE_MOTION_GUARD in enabledModes) {
            val isStationary = sample.linearAccelMagnitude < TABLE_STATIONARY_ACCEL_THRESHOLD &&
                (!baselineEstablished || abs(sample.tiltDegrees - baselineTiltDeg) < TABLE_TILT_DELTA_DEGREES)

            if (isStationary) {
                if (stationarySinceMs < 0L) {
                    stationarySinceMs = sample.timestampMs
                    baselineTiltDeg = sample.tiltDegrees
                }
                if (sample.timestampMs - stationarySinceMs >= TABLE_STATIONARY_BASELINE_MS) {
                    baselineEstablished = true
                }
                // Brief vibration/bump ended before 300ms -> reject cleanly
                liftStartedAtMs = -1L
            } else if (baselineEstablished) {
                val exceedsLift = sample.linearAccelMagnitude >= TABLE_LIFT_ACCEL_THRESHOLD ||
                    abs(sample.tiltDegrees - baselineTiltDeg) >= TABLE_TILT_DELTA_DEGREES
                if (exceedsLift) {
                    if (liftStartedAtMs < 0L) {
                        liftStartedAtMs = sample.timestampMs
                    } else {
                        val liftDurationMs = sample.timestampMs - liftStartedAtMs
                        if (liftDurationMs > TABLE_SUSTAINED_LIFT_MS) {
                            resetTableBaseline()
                            return SensorFusionVerdict(
                                triggered = true,
                                mode = SentinelGuardMode.TABLE_MOTION_GUARD,
                                graceWindowMs = tableGraceMs.coerceIn(0L, 4_000L),
                                reason = "Sustained table lift detected (${liftDurationMs}ms > ${TABLE_SUSTAINED_LIFT_MS}ms)"
                            )
                        }
                    }
                } else {
                    liftStartedAtMs = -1L
                }
            }
        }

        return SensorFusionVerdict(triggered = false, mode = null)
    }

    companion object {
        const val DEFAULT_CHARGER_GRACE_MS = 3_000L
        const val DEFAULT_TABLE_GRACE_MS = 0L

        const val TABLE_STATIONARY_BASELINE_MS = 2_000L
        const val TABLE_STATIONARY_ACCEL_THRESHOLD = 0.6f
        const val TABLE_LIFT_ACCEL_THRESHOLD = 2.1f
        const val TABLE_TILT_DELTA_DEGREES = 22f
        const val TABLE_SUSTAINED_LIFT_MS = 300L
        const val TABLE_BUMP_REJECTION_MAX_MS = 150L
    }
}
