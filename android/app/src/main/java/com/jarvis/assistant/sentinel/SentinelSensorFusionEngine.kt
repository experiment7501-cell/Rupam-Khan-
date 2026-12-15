package com.jarvis.assistant.sentinel

import kotlin.math.abs

/**
 * JARVIS V6.5 Pillar 1 — Multi-Sensor Anti-Theft Fusion Engine.
 *
 * Eliminates false positives with strict deterministic physical-world gating:
 * 1. Charger Guard: `ACTION_POWER_DISCONNECTED` -> 2-3s configurable grace (default 3000ms).
 * 2. Pocket Guard: 3-sensor consensus within 1.2s (`1200ms`):
 *    - Proximity transitions `NEAR -> FAR`
 *    - Ambient light delta `>= 15 lux`
 *    - Accelerometer linear magnitude spike `>= 3.2 m/s^2`
 *    -> 3-5s configurable grace (default 4000ms). Missing ANY single sensor rejects trigger.
 * 3. Table / Motion Guard: requires `>= 2000ms` stationary baseline (`linearAccel < 0.6 m/s^2`),
 *    then sustained lift/tilt `> 300ms` (`linearAccel >= 2.1 m/s^2` or tilt delta `>= 22 deg`).
 *    Brief `< 150ms` table bumps / notification vibrations are cleanly rejected.
 */
class SentinelSensorFusionEngine(
    private val chargerGraceMs: Long = DEFAULT_CHARGER_GRACE_MS,
    private val pocketGraceMs: Long = DEFAULT_POCKET_GRACE_MS,
    private val tableGraceMs: Long = DEFAULT_TABLE_GRACE_MS
) {
    private var wasCharging: Boolean = false

    // Pocket Guard rolling consensus timestamps
    private var lastNearTimestampMs: Long = -1L
    private var lastNearLux: Float = 0f
    private var pocketNearToFarAtMs: Long = -1L
    private var pocketLightDeltaAtMs: Long = -1L
    private var pocketAccelSpikeAtMs: Long = -1L

    // Table / Motion Guard stationary baseline & sustained lift tracker
    private var stationarySinceMs: Long = -1L
    private var baselineEstablished: Boolean = false
    private var baselineTiltDeg: Float = 0f
    private var liftStartedAtMs: Long = -1L

    fun reset() {
        wasCharging = false
        lastNearTimestampMs = -1L
        lastNearLux = 0f
        pocketNearToFarAtMs = -1L
        pocketLightDeltaAtMs = -1L
        pocketAccelSpikeAtMs = -1L
        stationarySinceMs = -1L
        baselineEstablished = false
        baselineTiltDeg = 0f
        liftStartedAtMs = -1L
    }

    fun evaluateSample(
        sample: SensorFusionSample,
        enabledModes: Set<SentinelGuardMode>
    ): SensorFusionVerdict {
        // 1. Charger Guard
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

        // 2. Pocket Guard (3-sensor consensus within 1200ms)
        if (SentinelGuardMode.POCKET_GUARD in enabledModes) {
            if (sample.proximityNear) {
                lastNearTimestampMs = sample.timestampMs
                lastNearLux = sample.lightLux
                pocketNearToFarAtMs = -1L
                pocketLightDeltaAtMs = -1L
                pocketAccelSpikeAtMs = -1L
            } else {
                if (lastNearTimestampMs >= 0L && pocketNearToFarAtMs < 0L) {
                    pocketNearToFarAtMs = sample.timestampMs
                }
                if (lastNearTimestampMs >= 0L && (sample.lightLux - lastNearLux) >= POCKET_LIGHT_DELTA_LUX) {
                    pocketLightDeltaAtMs = sample.timestampMs
                }
                if (sample.linearAccelMagnitude >= POCKET_ACCEL_SPIKE_MS2) {
                    pocketAccelSpikeAtMs = sample.timestampMs
                }

                if (pocketNearToFarAtMs >= 0L &&
                    pocketLightDeltaAtMs >= 0L &&
                    pocketAccelSpikeAtMs >= 0L
                ) {
                    val minTs = minOf(pocketNearToFarAtMs, pocketLightDeltaAtMs, pocketAccelSpikeAtMs)
                    val maxTs = maxOf(pocketNearToFarAtMs, pocketLightDeltaAtMs, pocketAccelSpikeAtMs)
                    if (maxTs - minTs <= POCKET_CONSENSUS_WINDOW_MS) {
                        resetPocketConsensus()
                        return SensorFusionVerdict(
                            triggered = true,
                            mode = SentinelGuardMode.POCKET_GUARD,
                            graceWindowMs = pocketGraceMs.coerceIn(3_000L, 5_000L),
                            reason = "Pocket pull detected (3-sensor proximity + lux + accel consensus within ${maxTs - minTs}ms)"
                        )
                    }
                }
            }
        }

        // 3. Table / Motion Guard (>= 2s stationary baseline + sustained lift/tilt > 300ms)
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
                            baselineEstablished = false
                            stationarySinceMs = -1L
                            liftStartedAtMs = -1L
                            return SensorFusionVerdict(
                                triggered = true,
                                mode = SentinelGuardMode.TABLE_MOTION_GUARD,
                                graceWindowMs = tableGraceMs.coerceIn(2_000L, 4_000L),
                                reason = "Sustained table lift/tilt detected (${liftDurationMs}ms > ${TABLE_SUSTAINED_LIFT_MS}ms)"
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

    private fun resetPocketConsensus() {
        lastNearTimestampMs = -1L
        pocketNearToFarAtMs = -1L
        pocketLightDeltaAtMs = -1L
        pocketAccelSpikeAtMs = -1L
    }

    companion object {
        const val DEFAULT_CHARGER_GRACE_MS = 3_000L
        const val DEFAULT_POCKET_GRACE_MS = 4_000L
        const val DEFAULT_TABLE_GRACE_MS = 3_000L

        const val POCKET_CONSENSUS_WINDOW_MS = 1_200L
        const val POCKET_LIGHT_DELTA_LUX = 15f
        const val POCKET_ACCEL_SPIKE_MS2 = 3.2f

        const val TABLE_STATIONARY_BASELINE_MS = 2_000L
        const val TABLE_STATIONARY_ACCEL_THRESHOLD = 0.6f
        const val TABLE_LIFT_ACCEL_THRESHOLD = 2.1f
        const val TABLE_TILT_DELTA_DEGREES = 22f
        const val TABLE_SUSTAINED_LIFT_MS = 300L
        const val TABLE_BUMP_REJECTION_MAX_MS = 150L
    }
}
