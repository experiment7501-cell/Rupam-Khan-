package com.jarvis.assistant.autoreply

import android.app.KeyguardManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import com.jarvis.assistant.context.JarvisContextEngine
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

enum class TypingDelayAbortReason(val wireValue: String) {
    NONE("none"),
    USER_UNLOCKED_PHONE("user_unlocked_phone"),
    USER_PICKED_UP_SCREEN_ON("user_picked_up_screen_on"),
    USER_OPENED_CHAT("user_opened_chat"),
    SUPERSEDED_BY_NEW_BURST("superseded_by_new_burst")
}

data class InterventionProbeState(
    val isScreenOn: Boolean = false,
    val isDeviceLocked: Boolean = true,
    val hasPickupSpike: Boolean = false,
    val isActiveChatOpen: Boolean = false,
    val hasNewerBurst: Boolean = false
)

data class TypingDelayWatchResult(
    val aborted: Boolean,
    val reason: TypingDelayAbortReason = TypingDelayAbortReason.NONE,
    val auditSkipReason: String = ""
)

/**
 * Monitors only the brief human-paced typing delay window (1.5s–4.0s) for user intervention:
 * - User unlocks a previously locked phone
 * - User picks up the phone with screen on (lightweight transient accelerometer delta)
 * - User opens the incoming chat thread in the foreground (`JarvisContextEngine`)
 * - Sender fires a newer burst message that supersedes this draft
 *
 * Always unregisters the transient accelerometer listener in `finally`.
 */
object MidDelayInterventionMonitor {

    const val AUDIT_SKIP_USER_INTERVENED = "Skipped: Aborted — User picked up / opened chat"
    private const val DEFAULT_POLL_INTERVAL_MS = 120L
    private const val PICKUP_DELTA_THRESHOLD = 2.4f

    suspend fun awaitDelayWithInterventionWatch(
        context: Context,
        packageName: String,
        senderName: String,
        delayMs: Long,
        hasNewerBurst: () -> Boolean,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        probeOverride: (() -> InterventionProbeState)? = null
    ): TypingDelayWatchResult {
        if (hasNewerBurst()) {
            return TypingDelayWatchResult(
                aborted = true,
                reason = TypingDelayAbortReason.SUPERSEDED_BY_NEW_BURST,
                auditSkipReason = ""
            )
        }
        if (delayMs <= 0L) {
            return TypingDelayWatchResult(aborted = false)
        }

        val appCtx = context.applicationContext
        val initialProbe = probeOverride?.invoke() ?: readDefaultProbe(appCtx, packageName, senderName)
        val wasLockedInitially = initialProbe.isDeviceLocked

        var sensorManager: SensorManager? = null
        var handlerThread: HandlerThread? = null
        var accelListener: SensorEventListener? = null
        val pickupSpikeDetected = AtomicBoolean(false)

        if (probeOverride == null) {
            runCatching {
                val sm = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                if (sm != null && accel != null) {
                    val ht = HandlerThread("JarvisMidDelayWatch").apply { start() }
                    handlerThread = ht
                    sensorManager = sm
                    var baselineMag = -1f
                    val listener = object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent?) {
                            if (event == null || event.values.size < 3) return
                            val mag = sqrt(
                                event.values[0] * event.values[0] +
                                    event.values[1] * event.values[1] +
                                    event.values[2] * event.values[2]
                            )
                            if (baselineMag < 0f) {
                                baselineMag = mag
                            } else if (abs(mag - baselineMag) >= PICKUP_DELTA_THRESHOLD) {
                                pickupSpikeDetected.set(true)
                            }
                        }

                        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    }
                    accelListener = listener
                    sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI, Handler(ht.looper))
                }
            }
        }

        try {
            val safePoll = pollIntervalMs.coerceIn(10L, 250L)
            var remainingMs = delayMs
            while (remainingMs > 0L) {
                val stepMs = minOf(safePoll, remainingMs)
                delay(stepMs)
                remainingMs -= stepMs

                if (hasNewerBurst()) {
                    return TypingDelayWatchResult(
                        aborted = true,
                        reason = TypingDelayAbortReason.SUPERSEDED_BY_NEW_BURST,
                        auditSkipReason = ""
                    )
                }

                val current = probeOverride?.invoke() ?: readDefaultProbe(
                    context = appCtx,
                    packageName = packageName,
                    senderName = senderName,
                    pickupSpikeFromSensor = pickupSpikeDetected.get()
                )
                if (current.hasNewerBurst) {
                    return TypingDelayWatchResult(
                        aborted = true,
                        reason = TypingDelayAbortReason.SUPERSEDED_BY_NEW_BURST,
                        auditSkipReason = ""
                    )
                }
                if (wasLockedInitially && !current.isDeviceLocked) {
                    return TypingDelayWatchResult(
                        aborted = true,
                        reason = TypingDelayAbortReason.USER_UNLOCKED_PHONE,
                        auditSkipReason = AUDIT_SKIP_USER_INTERVENED
                    )
                }
                if (current.isScreenOn && current.hasPickupSpike) {
                    return TypingDelayWatchResult(
                        aborted = true,
                        reason = TypingDelayAbortReason.USER_PICKED_UP_SCREEN_ON,
                        auditSkipReason = AUDIT_SKIP_USER_INTERVENED
                    )
                }
                if (current.isActiveChatOpen) {
                    return TypingDelayWatchResult(
                        aborted = true,
                        reason = TypingDelayAbortReason.USER_OPENED_CHAT,
                        auditSkipReason = AUDIT_SKIP_USER_INTERVENED
                    )
                }
            }
            return TypingDelayWatchResult(aborted = false)
        } finally {
            val sm = sensorManager
            val l = accelListener
            if (sm != null && l != null) {
                runCatching { sm.unregisterListener(l) }
            }
            runCatching { handlerThread?.quitSafely() }
        }
    }

    private fun readDefaultProbe(
        context: Context,
        packageName: String,
        senderName: String,
        pickupSpikeFromSensor: Boolean = false
    ): InterventionProbeState {
        val isScreenOn = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: false
        }.getOrDefault(false)

        val isLocked = runCatching {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked ?: !isScreenOn
        }.getOrDefault(!isScreenOn)

        val isActiveChat = runCatching {
            JarvisContextEngine.getInstanceOrNull()?.shouldSkipAutoReplyForActiveChat(
                incomingPackage = packageName,
                incomingSenderName = senderName,
                refreshHardwareTelemetry = true
            ) ?: false
        }.getOrDefault(false)

        return InterventionProbeState(
            isScreenOn = isScreenOn,
            isDeviceLocked = isLocked,
            hasPickupSpike = pickupSpikeFromSensor,
            isActiveChatOpen = isActiveChat,
            hasNewerBurst = false
        )
    }
}
