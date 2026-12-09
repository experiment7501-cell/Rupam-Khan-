package com.jarvis.assistant.calling.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.autopilot.JarvisAutonomousCallService
import com.jarvis.assistant.autopilot.JarvisNotificationListenerService
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.calling.bridge.CallSessionCoordinator
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

enum class CallAnswerTier {
    TELECOM_ACCEPT,
    NOTIFICATION_ACTION,
    ACCESSIBILITY_CLICK,
    BRIDGE_ANSWER,
    NONE
}

enum class OutgoingPickupSource(val label: String) {
    DIALER_TIMER("Dialer timer"),
    NOTIFICATION_CHRONOMETER("Call notification timer"),
    TIMEOUT_FALLBACK("Ring timeout fallback"),
    MANUAL_HANDOVER("Manual Let JARVIS Talk"),
    BRIDGE_ACTIVE("Phone bridge connected")
}

data class CallAnswerAttemptResult(
    val answered: Boolean,
    val tier: CallAnswerTier,
    val detail: String
)

/**
 * Universal Stock-Android Telephony Monitor & 3-Tier Call Control Cascade (Android 14–17 / API 34–37).
 *
 * Works across all stock OEM dialers (Google Dialer, Samsung One UI, Xiaomi/HyperOS, OnePlus/OxygenOS,
 * Nothing, Motorola) without root or privileged `ROLE_DIALER`, while coexisting cleanly with the
 * optional `JARVIS Phone` companion bridge.
 */
class NativeTelephonyMonitor private constructor(private val appContext: Context) {

    private val registered = AtomicBoolean(false)
    private val callbackExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JarvisTelephonyCallback").apply { isDaemon = true }
    }

    @Volatile
    private var api31Callback: Any? = null

    @Suppress("DEPRECATION")
    @Volatile
    private var legacyPhoneStateListener: PhoneStateListener? = null

    @Volatile
    private var lastReportedState: Int = TelephonyManager.CALL_STATE_IDLE

    fun isRegistered(): Boolean = registered.get()

    @SuppressLint("MissingPermission")
    fun register() {
        if (!hasPermission(appContext, Manifest.permission.READ_PHONE_STATE)) {
            Log.d(TAG, "READ_PHONE_STATE not granted yet; deferring TelephonyCallback registration.")
            return
        }
        if (registered.getAndSet(true)) return

        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (tm == null) {
            registered.set(false)
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerApi31TelephonyCallback(tm)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleOsCallStateChanged(state, incomingNumber = phoneNumber.orEmpty())
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                legacyPhoneStateListener = listener
            }
            Log.i(TAG, "NativeTelephonyMonitor registered cleanly.")
        } catch (e: Exception) {
            registered.set(false)
            Log.w(TAG, "Failed to register NativeTelephonyMonitor: ${e.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class Api31CallStateCallback : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            handleOsCallStateChanged(state, incomingNumber = "")
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    @SuppressLint("MissingPermission")
    private fun registerApi31TelephonyCallback(tm: TelephonyManager) {
        val cb = Api31CallStateCallback()
        tm.registerTelephonyCallback(callbackExecutor, cb)
        api31Callback = cb
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterApi31TelephonyCallback(tm: TelephonyManager) {
        (api31Callback as? TelephonyCallback)?.let { cb ->
            tm.unregisterTelephonyCallback(cb)
        }
        api31Callback = null
    }

    fun unregister() {
        if (!registered.getAndSet(false)) return
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                unregisterApi31TelephonyCallback(tm)
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneStateListener?.let { l ->
                    tm.listen(l, PhoneStateListener.LISTEN_NONE)
                }
                legacyPhoneStateListener = null
            }
        } catch (_: Exception) {
        }
    }

    internal fun handleOsCallStateChanged(state: Int, incomingNumber: String = "") {
        val prev = lastReportedState
        lastReportedState = state
        val coordinator = CallSessionCoordinator.getInstance(appContext)
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (prev != TelephonyManager.CALL_STATE_RINGING || !coordinator.currentStage().isActiveCallState) {
                    coordinator.onOsIncomingRinging(incomingNumber)
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                coordinator.onOsCallOffhook(incomingNumber)
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                coordinator.onOsCallIdle("telephony_callback_idle")
            }
        }
    }

    companion object {
        private const val TAG = "NativeTelephonyMonitor"
        private val DIALER_TIMER_PATTERN: Pattern = Pattern.compile("\\b(\\d{1,2}):(\\d{2})\\b")

        @Volatile
        private var INSTANCE: NativeTelephonyMonitor? = null

        @JvmStatic
        fun getInstance(context: Context): NativeTelephonyMonitor {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: NativeTelephonyMonitor(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }

        fun hasPermission(context: Context, permission: String): Boolean {
            return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

        /**
         * Authoritative check for whether Android Telephony / Telecom currently has an active or ringing call.
         * Combines `TelecomManager.isInCall()`, `TelephonyManager.callState`, and `AudioManager.mode`.
         */
        @SuppressLint("MissingPermission")
        @JvmStatic
        fun isOsCallActive(context: Context): Boolean {
            val appCtx = context.applicationContext
            val hasPhoneState = hasPermission(appCtx, Manifest.permission.READ_PHONE_STATE)
            if (hasPhoneState) {
                val telecomInCall = runCatching {
                    val telecom = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                    telecom?.isInCall == true
                }.getOrDefault(false)
                if (telecomInCall) return true

                val telephonyState = runCatching {
                    val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    @Suppress("DEPRECATION")
                    tm?.callState ?: TelephonyManager.CALL_STATE_IDLE
                }.getOrDefault(TelephonyManager.CALL_STATE_IDLE)
                if (telephonyState != TelephonyManager.CALL_STATE_IDLE) return true
            }

            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val mode = am?.mode ?: AudioManager.MODE_NORMAL
            return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
        }

        /**
         * Returns true ONLY when the OS reliably confirms NO call is ringing or active.
         * Used by the Anti-Zombie Watchdog and Cold-Start/Resume Reconciliation.
         */
        @SuppressLint("MissingPermission")
        @JvmStatic
        fun isOsAuthoritativelyIdle(context: Context): Boolean {
            val appCtx = context.applicationContext
            if (isOsCallActive(appCtx)) return false
            val hasPhoneState = hasPermission(appCtx, Manifest.permission.READ_PHONE_STATE)
            if (hasPhoneState) {
                return true
            }
            // Without READ_PHONE_STATE, fall back to AudioManager mode + NotificationListener active call check
            val hasCallNotif = JarvisNotificationListenerService.hasActiveCallNotification()
            return !hasCallNotif
        }

        /**
         * Universal 3-Tier Incoming Call Auto-Answer Cascade:
         * - Tier 1: `TelecomManager.acceptRingingCall()` (API 26+, requires `ANSWER_PHONE_CALLS`)
         * - Tier 2: Active `CATEGORY_CALL` notification Answer/Accept `PendingIntent`
         * - Tier 3: Accessibility click on visible Answer / Accept / Pick Up / Receive button
         * Also notifies `JARVIS Phone` companion bridge when bound.
         */
        @SuppressLint("MissingPermission")
        @JvmStatic
        fun attemptThreeTierAnswer(context: Context, callId: String = ""): CallAnswerAttemptResult {
            val appCtx = context.applicationContext

            val bridge = JarvisPhoneBridgeClient.getInstance(appCtx)
            if (bridge.isBoundAndRegistered() && callId.isNotBlank()) {
                val bridgeOk = runCatching { bridge.answerCall(callId) }.getOrDefault(false)
                if (bridgeOk) {
                    return CallAnswerAttemptResult(
                        answered = true,
                        tier = CallAnswerTier.BRIDGE_ANSWER,
                        detail = "Answered via JARVIS Phone Bridge"
                    )
                }
            }

            return executeAnswerCascade(
                tryTelecomAccept = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        hasPermission(appCtx, Manifest.permission.ANSWER_PHONE_CALLS)
                    ) {
                        runCatching {
                            val telecom = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                            if (telecom != null) {
                                @Suppress("DEPRECATION")
                                telecom.acceptRingingCall()
                                true
                            } else {
                                false
                            }
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                },
                tryNotificationAction = {
                    runCatching {
                        JarvisNotificationListenerService.triggerActiveCallAnswerAction()
                    }.getOrDefault(false)
                },
                tryAccessibilityClick = {
                    runCatching {
                        JarvisAccessibilityService.getInstance()?.tryClickIncomingCallAnswerButton() == true
                    }.getOrDefault(false)
                }
            )
        }

        /**
         * Pure JVM-testable 3-tier answer cascade runner.
         */
        @JvmStatic
        fun executeAnswerCascade(
            tryTelecomAccept: () -> Boolean,
            tryNotificationAction: () -> Boolean,
            tryAccessibilityClick: () -> Boolean
        ): CallAnswerAttemptResult {
            if (runCatching { tryTelecomAccept() }.getOrDefault(false)) {
                return CallAnswerAttemptResult(
                    answered = true,
                    tier = CallAnswerTier.TELECOM_ACCEPT,
                    detail = "Answered via TelecomManager.acceptRingingCall()"
                )
            }
            if (runCatching { tryNotificationAction() }.getOrDefault(false)) {
                return CallAnswerAttemptResult(
                    answered = true,
                    tier = CallAnswerTier.NOTIFICATION_ACTION,
                    detail = "Answered via Call Notification Answer action"
                )
            }
            if (runCatching { tryAccessibilityClick() }.getOrDefault(false)) {
                return CallAnswerAttemptResult(
                    answered = true,
                    tier = CallAnswerTier.ACCESSIBILITY_CLICK,
                    detail = "Answered via Accessibility Answer button"
                )
            }
            return CallAnswerAttemptResult(
                answered = false,
                tier = CallAnswerTier.NONE,
                detail = "All 3 answer tiers failed — verify ANSWER_PHONE_CALLS, Notification Access, or Accessibility."
            )
        }

        /**
         * Universal 2-Tier Call End Cascade:
         * - Tier 1: `TelecomManager.endCall()` (API 28+, requires `ANSWER_PHONE_CALLS`)
         * - Tier 2: Accessibility End Call / Hang Up button click
         * Also invokes optional `JARVIS Phone` companion disconnect.
         */
        @SuppressLint("MissingPermission")
        @JvmStatic
        fun attemptTwoTierEndCall(context: Context, callId: String = ""): Boolean {
            val appCtx = context.applicationContext
            if (callId.isNotBlank()) {
                runCatching { JarvisPhoneBridgeClient.getInstance(appCtx).disconnectCall(callId) }
            }
            return executeEndCallCascade(
                tryTelecomEnd = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        hasPermission(appCtx, Manifest.permission.ANSWER_PHONE_CALLS)
                    ) {
                        runCatching {
                            val telecom = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                            @Suppress("DEPRECATION")
                            telecom?.endCall() == true
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                },
                tryAccessibilityEnd = {
                    runCatching {
                        JarvisAccessibilityService.getInstance()?.tryClickEndCallButton() == true
                    }.getOrDefault(false)
                }
            )
        }

        /**
         * Pure JVM-testable 2-tier hangup cascade runner.
         */
        @JvmStatic
        fun executeEndCallCascade(
            tryTelecomEnd: () -> Boolean,
            tryAccessibilityEnd: () -> Boolean
        ): Boolean {
            if (runCatching { tryTelecomEnd() }.getOrDefault(false)) return true
            return runCatching { tryAccessibilityEnd() }.getOrDefault(false)
        }

        /**
         * Pure JVM-testable dialer call-duration timer matcher.
         * Returns true when a dialer UI string displays an active call duration such as `00:01`, `0:02`, `01:14`,
         * while rejecting `00:00` / `0:00` and clock times like `18:13` (minutes >= 60 or hours > 9 unless MM:SS).
         */
        @JvmStatic
        fun matchesDialerCallDurationTimer(rawText: String?): Boolean {
            if (rawText.isNullOrBlank()) return false
            val trimmed = rawText.trim()
            if (trimmed.length > 24) return false
            val matcher = DIALER_TIMER_PATTERN.matcher(trimmed)
            if (!matcher.find()) return false
            val minutes = matcher.group(1)?.toIntOrNull() ?: return false
            val seconds = matcher.group(2)?.toIntOrNull() ?: return false
            if (seconds !in 0..59) return false
            if (minutes == 0 && seconds == 0) return false
            // Exclude typical wall-clock strings containing AM/PM
            val lower = trimmed.lowercase(java.util.Locale.ROOT)
            if (lower.contains("am") || lower.contains("pm")) return false
            return minutes in 0..59
        }

        /**
         * Inspects both Accessibility dialer UI duration timer and active `CATEGORY_CALL`
         * notification chronometer to detect when an outgoing call has been picked up remotely.
         */
        @JvmStatic
        fun detectOutgoingRemotePickupSignal(): OutgoingPickupSource? {
            val dialerTimerText = runCatching {
                JarvisAccessibilityService.getInstance()?.detectActiveDialerCallTimerText()
            }.getOrNull()
            if (matchesDialerCallDurationTimer(dialerTimerText)) {
                return OutgoingPickupSource.DIALER_TIMER
            }
            val chronoRunning = runCatching {
                JarvisNotificationListenerService.isActiveCallChronometerRunning()
            }.getOrDefault(false)
            if (chronoRunning) {
                return OutgoingPickupSource.NOTIFICATION_CHRONOMETER
            }
            return null
        }
    }
}

/**
 * Static safety-net `PHONE_STATE` BroadcastReceiver ensuring incoming ringing and call disconnects
 * still wake JARVIS cleanly even after the app was swiped from Recents.
 */
class JarvisPhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        if (intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()

        val stateInt = when (stateStr) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyManager.CALL_STATE_OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> TelephonyManager.CALL_STATE_IDLE
            else -> return
        }

        if (stateInt == TelephonyManager.CALL_STATE_RINGING) {
            runCatching { JarvisAutonomousCallService.ensureRunning(ctx) }
        }
        NativeTelephonyMonitor.getInstance(ctx).handleOsCallStateChanged(stateInt, incomingNumber)
    }
}
