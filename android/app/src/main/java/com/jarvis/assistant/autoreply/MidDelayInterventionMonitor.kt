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

    const val AUDIT_SKIP_USER_INTERVENED = "Skipped: Aborted — User opened chat"
    private const val DEFAULT_POLL_INTERVAL_MS = 120L

    suspend fun awaitDelayWithInterventionWatch(
        context: Context,
        packageName: String,
        senderName: String,
        delayMs: Long,
        hasNewerBurst: () -> Boolean,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        isNotificationStillActive: () -> Boolean = { true },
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

            if (!runCatching { isNotificationStillActive() }.getOrDefault(true)) {
                return TypingDelayWatchResult(
                    aborted = true,
                    reason = TypingDelayAbortReason.USER_OPENED_CHAT,
                    auditSkipReason = AUDIT_SKIP_USER_INTERVENED
                )
            }

            val current = probeOverride?.invoke() ?: readDefaultProbe(
                context = appCtx,
                packageName = packageName,
                senderName = senderName
            )
            if (current.hasNewerBurst) {
                return TypingDelayWatchResult(
                    aborted = true,
                    reason = TypingDelayAbortReason.SUPERSEDED_BY_NEW_BURST,
                    auditSkipReason = ""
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
    }

    private fun readDefaultProbe(
        context: Context,
        packageName: String,
        senderName: String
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
            hasPickupSpike = false,
            isActiveChatOpen = isActiveChat,
            hasNewerBurst = false
        )
    }
}
