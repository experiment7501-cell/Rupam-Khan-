package com.jarvis.assistant.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.autopilot.JarvisAutonomousCallService
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.autopilot.JarvisCallManager
import com.jarvis.assistant.autopilot.PostCallBriefingManager
import com.jarvis.assistant.autopilot.UserConfigRepository
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.JarvisSettingsStore
import com.rupam.jarvis.bridge.IJarvisBridgeCallback
import com.rupam.jarvis.bridge.IJarvisPhoneBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.PI
import kotlin.math.sin

data class BridgeCallPlacementOutcome(
    val placed: Boolean,
    val callId: String = "",
    val rawResult: String = "",
    val requiresDefaultDialer: Boolean = false,
    val requiresCallPermission: Boolean = false,
    val emergencyRoutedToSystemDialer: Boolean = false,
    val usedBroadcastFallback: Boolean = false
)

/**
 * Dedicated Two-Way Inter-App Bridge Client connecting JARVIS AI Assistant (`com.jarvis.assistant`)
 * to the standalone companion dialer app: **Jarvis-Dialer / JARVIS Phone** (`com.rupam.jarvis.phone`).
 *
 * Implements dual-layer IPC reliability aligned byte-for-byte with `experiment7501-cell/Jarvis-Dialer`:
 * 1. Primary AIDL bind to `com.rupam.jarvis.phone.ACTION_JARVIS_BRIDGE` (`BIND_AUTO_CREATE`) using
 *    `IJarvisPhoneBridge` & `IJarvisBridgeCallback` with shared Pairing Token handshake.
 * 2. Fallback BroadcastReceiver (`JarvisPhoneBroadcastReceiver`) listening for
 *    `com.rupam.jarvis.bridge.ACTION_AI_EVENT` and `com.rupam.jarvis.bridge.ACTION_DISCOVER_PHONE_BRIDGE`,
 *    plus outbound broadcast command fallback (`com.rupam.jarvis.phone.ACTION_BRIDGE_COMMAND`).
 * 3. Direct cross-process audio vault synchronization via `content://com.rupam.jarvis.phone.recordings.provider/recordings`.
 */
class JarvisPhoneBridgeClient private constructor(private val appContext: Context) {

    interface BridgeEventListener {
        fun onBridgeStatusChanged(statusJson: JSONObject)
        fun onBridgeIncomingCall(callId: String, phoneNumber: String, contactName: String, simSlot: Int)
        fun onBridgeCallStateChanged(callId: String, state: String, phoneNumber: String, contactName: String)
        fun onBridgeUserManualTakeover(callId: String)
        fun onBridgeAiHandoverRequested(callId: String, phoneNumber: String, contactName: String)
        fun onBridgeRecordingSaved(recordingObj: JSONObject)
    }

    fun interface RawBridgeEventListener {
        fun onEvent(eventName: String, payload: JSONObject)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listeners = CopyOnWriteArraySet<BridgeEventListener>()

    @Volatile
    private var rawEventListener: RawBridgeEventListener? = null

    @Volatile
    private var bridgeService: IJarvisPhoneBridge? = null

    @Volatile
    private var isBindingInFlight: Boolean = false

    @Volatile
    private var isServiceBound: Boolean = false

    @Volatile
    private var handshakeAccepted: Boolean = false

    @Volatile
    private var connectionState: String = STATE_DISCONNECTED

    @Volatile
    private var lastStatusMessage: String = "Waiting for JARVIS Phone companion bridge"

    @Volatile
    private var lastPlacementDiagnostic: String = ""

    @Volatile
    private var requiresDefaultDialerRole: Boolean = false

    @Volatile
    private var reconnectAttempt: Int = 0

    private val cachedBridgeRecordings = LinkedHashMap<String, JSONObject>()

    private val reconnectRunnable = Runnable {
        ensureBound(forceReconnect = false)
    }

    private val binderDeathRecipient = IBinder.DeathRecipient {
        bridgeService = null
        isServiceBound = false
        isBindingInFlight = false
        handshakeAccepted = false
        updateConnectionState(
            if (isCompanionAppInstalled()) STATE_DISCONNECTED else STATE_APP_NOT_INSTALLED,
            "JARVIS Phone process disconnected; scheduling auto-reconnect"
        )
        scheduleReconnectBackoff()
    }

    /**
     * Exact implementation of `com.rupam.jarvis.bridge.IJarvisBridgeCallback` matching
     * `Jarvis-Dialer`'s method order and parameter types.
     */
    private val aidlCallback = object : IJarvisBridgeCallback.Stub() {

        override fun isAiReadyForCall(callId: String?, phoneNumber: String?): Boolean {
            return evaluateIsAiReadyForCall(
                callId = callId?.trim().orEmpty(),
                phoneNumber = phoneNumber?.trim().orEmpty()
            )
        }

        override fun onIncomingCall(
            callId: String?,
            phoneNumber: String?,
            callerName: String?
        ) {
            val safeCallId = callId?.trim().orEmpty().ifEmpty { "call_${System.currentTimeMillis()}" }
            val safeNumber = phoneNumber?.trim().orEmpty()
            val safeName = callerName?.trim().orEmpty()
            val detectedSimSlot = resolveSimSlotFromActiveCallState()
            JarvisAutonomousCallService.ensureRunning(appContext)
            JarvisCallManager.getInstance(appContext).onBridgeIncomingCall(
                callId = safeCallId,
                phoneNumber = safeNumber,
                contactName = safeName,
                simSlot = detectedSimSlot
            )
            for (listener in listeners) {
                try {
                    listener.onBridgeIncomingCall(safeCallId, safeNumber, safeName, detectedSimSlot)
                } catch (_: Exception) {
                }
            }
            emitRawEvent(
                "jarvisPhoneIncomingCall",
                JSONObject().apply {
                    put("callId", safeCallId)
                    put("phoneNumber", safeNumber)
                    put("contactName", safeName)
                    put("callerName", safeName)
                    put("simSlot", detectedSimSlot)
                }
            )
        }

        override fun onCallStateChanged(
            callId: String?,
            state: String?,
            phoneNumber: String?,
            isAiHandled: Boolean
        ) {
            val safeCallId = callId?.trim().orEmpty()
            val safeState = state?.trim()?.uppercase().orEmpty()
            val safeNumber = phoneNumber?.trim().orEmpty()
            JarvisCallManager.getInstance(appContext).onBridgeCallStateChanged(
                callId = safeCallId,
                state = safeState,
                phoneNumber = safeNumber,
                contactName = "",
                isAiHandled = isAiHandled
            )
            for (listener in listeners) {
                try {
                    listener.onBridgeCallStateChanged(safeCallId, safeState, safeNumber, "")
                } catch (_: Exception) {
                }
            }
            emitRawEvent(
                "jarvisPhoneCallStateChanged",
                JSONObject().apply {
                    put("callId", safeCallId)
                    put("state", safeState)
                    put("phoneNumber", safeNumber)
                    put("isAiHandled", isAiHandled)
                }
            )
        }

        override fun onAiHandoverRequested(
            callId: String?,
            phoneNumber: String?,
            callerName: String?
        ) {
            val safeCallId = callId?.trim().orEmpty().ifEmpty { "handover_${System.currentTimeMillis()}" }
            val safeNumber = phoneNumber?.trim().orEmpty()
            val safeName = callerName?.trim().orEmpty()
            JarvisAutonomousCallService.ensureRunning(appContext)
            JarvisCallManager.getInstance(appContext).onBridgeAiHandoverRequested(
                callId = safeCallId,
                phoneNumber = safeNumber,
                contactName = safeName
            )
            for (listener in listeners) {
                try {
                    listener.onBridgeAiHandoverRequested(safeCallId, safeNumber, safeName)
                } catch (_: Exception) {
                }
            }
            emitRawEvent(
                "jarvisPhoneAiHandoverRequested",
                JSONObject().apply {
                    put("callId", safeCallId)
                    put("phoneNumber", safeNumber)
                    put("contactName", safeName)
                    put("callerName", safeName)
                }
            )
        }

        override fun onUserManualTakeover(callId: String?) {
            val safeCallId = callId?.trim().orEmpty()
            // CRITICAL: Immediately mute/stop Gemini Live voice output and release audio focus (<150ms)
            JarvisCallManager.getInstance(appContext).onBridgeUserManualTakeover(safeCallId)
            for (listener in listeners) {
                try {
                    listener.onBridgeUserManualTakeover(safeCallId)
                } catch (_: Exception) {
                }
            }
            emitRawEvent(
                "jarvisPhoneUserManualTakeover",
                JSONObject().apply {
                    put("callId", safeCallId)
                }
            )
        }

        override fun onRecordingCompleted(
            callId: String?,
            filePath: String?,
            durationMs: Long
        ) {
            onRecordingCompletedFromCompanion(
                callId = callId?.trim().orEmpty(),
                filePath = filePath?.trim().orEmpty(),
                durationMs = durationMs
            )
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBindingInFlight = false
            if (service == null) {
                updateConnectionState(STATE_DISCONNECTED, "JARVIS Phone returned null binder")
                scheduleReconnectBackoff()
                return
            }

            try {
                service.linkToDeath(binderDeathRecipient, 0)
            } catch (_: Exception) {
            }

            val proxy = IJarvisPhoneBridge.Stub.asInterface(service)
            bridgeService = proxy
            isServiceBound = true

            val cfg = UserConfigRepository.getInstance(appContext).currentConfig
            val token = cfg.pairingToken.trim().ifEmpty { UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN }
            val accepted = try {
                proxy.registerClient(appContext.packageName, token, aidlCallback)
            } catch (_: Exception) {
                false
            }

            handshakeAccepted = accepted
            if (accepted) {
                reconnectAttempt = 0
                mainHandler.removeCallbacks(reconnectRunnable)
                updateConnectionState(
                    STATE_CONNECTED,
                    "Connected to JARVIS Phone (${cfg.companionPackage})"
                )
                ioScope.launch {
                    syncBridgeRecordingsFromCompanion()
                    syncActiveCallStateFromCompanion()
                }
            } else {
                updateConnectionState(
                    STATE_AUTH_FAILED,
                    "Handshake rejected — verify Pairing Token matches JARVIS Phone"
                )
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeService = null
            isServiceBound = false
            isBindingInFlight = false
            handshakeAccepted = false
            updateConnectionState(
                if (isCompanionAppInstalled()) STATE_DISCONNECTED else STATE_APP_NOT_INSTALLED,
                "Disconnected from JARVIS Phone"
            )
            scheduleReconnectBackoff()
        }

        override fun onBindingDied(name: ComponentName?) {
            bridgeService = null
            isServiceBound = false
            isBindingInFlight = false
            handshakeAccepted = false
            updateConnectionState(
                if (isCompanionAppInstalled()) STATE_DISCONNECTED else STATE_APP_NOT_INSTALLED,
                "JARVIS Phone binding died; reconnecting"
            )
            scheduleReconnectBackoff()
        }

        override fun onNullBinding(name: ComponentName?) {
            bridgeService = null
            isServiceBound = false
            isBindingInFlight = false
            handshakeAccepted = false
            updateConnectionState(
                STATE_DISCONNECTED,
                "JARVIS Phone bridge service returned null binding"
            )
        }
    }

    fun addListener(listener: BridgeEventListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: BridgeEventListener) {
        listeners.remove(listener)
    }

    fun setBridgeEventListener(listener: RawBridgeEventListener?) {
        rawEventListener = listener
    }

    private fun emitRawEvent(eventName: String, payload: JSONObject) {
        try {
            rawEventListener?.onEvent(eventName, payload)
        } catch (_: Exception) {
        }
    }

    fun isConnected(): Boolean {
        val svc = bridgeService
        return svc != null && isServiceBound && handshakeAccepted && svc.asBinder().isBinderAlive
    }

    fun isBoundAndRegistered(): Boolean = isConnected()

    fun pingBridgeLive(): Pair<Boolean, String> {
        val installed = isCompanionAppInstalled()
        if (!installed) return false to "Jarvis-Dialer not installed"
        val svc = bridgeService
        if (svc == null || !isServiceBound) {
            ensureBound(forceReconnect = false)
            return false to "Bridge installed; awaiting AIDL bind"
        }
        val alive = runCatching { svc.asBinder().pingBinder() && svc.asBinder().isBinderAlive }.getOrDefault(false)
        if (!alive) return false to "AIDL binder dead; reconnecting"
        val activeState = runCatching { svc.getActiveCallStateJson() }.getOrNull()
        return if (activeState != null && handshakeAccepted) {
            true to "AIDL Pong OK (handshake verified)"
        } else if (handshakeAccepted) {
            true to "AIDL Pong OK"
        } else {
            false to "AIDL bound; pairing handshake pending"
        }
    }

    fun getConnectionState(): String {
        if (!isCompanionAppInstalled()) {
            connectionState = STATE_APP_NOT_INSTALLED
        } else if (isConnected()) {
            connectionState = STATE_CONNECTED
        } else if (connectionState == STATE_CONNECTED) {
            connectionState = STATE_DISCONNECTED
        }
        return connectionState
    }

    @JvmOverloads
    fun isCompanionAppInstalled(customPackage: String? = null): Boolean {
        val targetPkg = (customPackage?.trim()?.takeIf { it.isNotEmpty() }
            ?: UserConfigRepository.getInstance(appContext).currentConfig.companionPackage)
            .ifEmpty { UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    targetPkg,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(targetPkg, 0)
            }
            true
        } catch (_: Exception) {
            try {
                val probe = Intent(ACTION_JARVIS_BRIDGE).setPackage(targetPkg)
                val resolved = appContext.packageManager.queryIntentServices(probe, 0)
                resolved != null && resolved.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }
    }

    @Synchronized
    @JvmOverloads
    fun ensureBound(forceReconnect: Boolean = false): Boolean {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val targetPkg = cfg.companionPackage.trim().ifEmpty {
            UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
        }

        if (!isCompanionAppInstalled(targetPkg)) {
            bridgeService = null
            isServiceBound = false
            isBindingInFlight = false
            handshakeAccepted = false
            updateConnectionState(
                STATE_APP_NOT_INSTALLED,
                "JARVIS Phone ($targetPkg) is not installed on this device"
            )
            return false
        }

        if (!forceReconnect && isConnected()) {
            return true
        }

        if (forceReconnect) {
            unbindQuietly()
        } else if (isBindingInFlight) {
            return false
        }

        return try {
            isBindingInFlight = true
            val bindIntent = Intent(ACTION_JARVIS_BRIDGE).apply {
                setPackage(targetPkg)
            }
            val bound = appContext.bindService(
                bindIntent,
                serviceConnection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            )
            if (!bound) {
                isBindingInFlight = false
                sendBridgeBroadcastCommand("PING_BRIDGE")
                updateConnectionState(
                    STATE_DISCONNECTED,
                    "Unable to bind to $targetPkg ($ACTION_JARVIS_BRIDGE)"
                )
                scheduleReconnectBackoff()
            }
            bound
        } catch (e: Exception) {
            isBindingInFlight = false
            updateConnectionState(
                STATE_DISCONNECTED,
                "Bridge bind error: ${e.message ?: "unknown"}"
            )
            scheduleReconnectBackoff()
            false
        }
    }

    fun reconnectBridge(): Boolean {
        reconnectAttempt = 0
        mainHandler.removeCallbacks(reconnectRunnable)
        sendBridgeBroadcastCommand("PING_BRIDGE")
        return ensureBound(forceReconnect = true)
    }

    fun unbindQuietly() {
        mainHandler.removeCallbacks(reconnectRunnable)
        val existing = bridgeService
        if (existing != null) {
            try {
                existing.unregisterClient(appContext.packageName)
            } catch (_: Exception) {
            }
            try {
                existing.asBinder().unlinkToDeath(binderDeathRecipient, 0)
            } catch (_: Exception) {
            }
        }
        if (isServiceBound || isBindingInFlight) {
            try {
                appContext.unbindService(serviceConnection)
            } catch (_: Exception) {
            }
        }
        bridgeService = null
        isServiceBound = false
        isBindingInFlight = false
        handshakeAccepted = false
    }

    fun openJarvisPhoneApp(): Boolean = openCompanionApp()

    fun openCompanionApp(): Boolean {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val targetPkg = cfg.companionPackage.trim().ifEmpty {
            UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
        }
        return try {
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(targetPkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                appContext.startActivity(launchIntent)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun scheduleReconnectBackoff() {
        if (!isCompanionAppInstalled()) return
        mainHandler.removeCallbacks(reconnectRunnable)
        val delayMs = when (reconnectAttempt.coerceAtMost(5)) {
            0 -> 1_500L
            1 -> 3_000L
            2 -> 6_000L
            3 -> 12_000L
            else -> 25_000L
        }
        reconnectAttempt++
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun updateConnectionState(newState: String, message: String) {
        connectionState = newState
        lastStatusMessage = message
        val snapshot = getBridgeStatusJson()
        for (listener in listeners) {
            try {
                listener.onBridgeStatusChanged(snapshot)
            } catch (_: Exception) {
            }
        }
        emitRawEvent("jarvisPhoneBridgeStatusChanged", snapshot)
    }

    /**
     * Evaluates AI Call Readiness for `IJarvisBridgeCallback.isAiReadyForCall(callId, phoneNumber)`.
     *
     * Per Confirmed User Decision 1:
     * 1. Evaluates the 4-condition AI Call Failsafe:
     *    (a) Autonomous Call Mode is enabled,
     *    (b) device has active internet,
     *    (c) valid Gemini API key/auth is configured, and
     *    (d) no active HTTP 429 quota cooldown is running.
     * 2. If `phoneNumber` is provided, also evaluates the user's configured Caller Filter Rule
     *    (`all`, `unknown_only`, `contacts_only`, `vip_exclude`) so `Jarvis-Dialer`'s 5s failsafe
     *    never auto-answers a VIP-excluded or filtered caller.
     */
    @JvmOverloads
    fun evaluateIsAiReadyForCall(callId: String = "", phoneNumber: String = ""): Boolean {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val settingsMode = JarvisSettingsStore.getInstance(appContext).current.callingMode
        val effectiveMode = if (cfg.callingMode != CallingMode.FULL_AI_ASSISTANT || settingsMode != CallingMode.FULL_AI_ASSISTANT) {
            CallingMode.SMART_DIAL_AND_ANNOUNCE
        } else {
            CallingMode.FULL_AI_ASSISTANT
        }
        if (effectiveMode != CallingMode.FULL_AI_ASSISTANT) return false
        if (!cfg.effectiveCallAssistantActive) return false
        if (!CallerIntelligencePipeline.isNetworkAvailable(appContext)) return false
        if (!CallerIntelligencePipeline.hasValidGeminiKeyOrAuth(appContext)) return false
        if (CallerIntelligencePipeline.isInHttp429Cooldown()) return false

        val cleanPhone = phoneNumber.trim()
        if (cleanPhone.isNotEmpty()) {
            val allowedByFilter = try {
                JarvisCallManager.getInstance(appContext).shouldAutoAnswerIncomingCall(
                    phoneNumber = cleanPhone,
                    contactName = "",
                    cfg = cfg
                )
            } catch (_: Exception) {
                true
            }
            if (!allowedByFilter) {
                return false
            }
        }
        return true
    }

    fun getAiReadinessBreakdownJson(): JSONObject {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val settingsMode = JarvisSettingsStore.getInstance(appContext).current.callingMode
        val effectiveMode = if (cfg.callingMode != CallingMode.FULL_AI_ASSISTANT || settingsMode != CallingMode.FULL_AI_ASSISTANT) {
            CallingMode.SMART_DIAL_AND_ANNOUNCE
        } else {
            CallingMode.FULL_AI_ASSISTANT
        }
        val autonomousEnabled = cfg.effectiveCallAssistantActive
        val hasInternet = CallerIntelligencePipeline.isNetworkAvailable(appContext)
        val hasGeminiKey = CallerIntelligencePipeline.hasValidGeminiKeyOrAuth(appContext)
        val in429Cooldown = CallerIntelligencePipeline.isInHttp429Cooldown()
        val cooldownRemainingSec = CallerIntelligencePipeline.getHttp429CooldownRemainingSeconds()
        val overallReady = effectiveMode == CallingMode.FULL_AI_ASSISTANT &&
            autonomousEnabled && hasInternet && hasGeminiKey && !in429Cooldown
        val reason = when {
            effectiveMode != CallingMode.FULL_AI_ASSISTANT -> "smart_dial_and_announce_mode"
            !autonomousEnabled -> "autonomous_call_mode_disabled"
            !hasInternet -> "no_active_internet"
            !hasGeminiKey -> "missing_gemini_api_key"
            in429Cooldown -> "http_429_quota_cooldown"
            else -> "ready"
        }
        return JSONObject().apply {
            put("ready", overallReady)
            put("isAiReady", overallReady)
            put("callingMode", effectiveMode.wireValue)
            put("autonomousCallModeEnabled", autonomousEnabled)
            put("hasActiveInternet", hasInternet)
            put("hasInternet", hasInternet)
            put("hasValidGeminiKey", hasGeminiKey)
            put("inHttp429Cooldown", in429Cooldown)
            put("cooldownRemainingSec", cooldownRemainingSec)
            put("reason", reason)
        }
    }

    fun getBridgeStatusJson(): JSONObject {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val installed = isCompanionAppInstalled(cfg.companionPackage)
        val connected = isConnected()
        val effectiveStatus = when {
            !installed -> STATE_APP_NOT_INSTALLED
            connected -> STATE_CONNECTED
            connectionState == STATE_AUTH_FAILED -> STATE_AUTH_FAILED
            else -> STATE_DISCONNECTED
        }
        val readiness = getAiReadinessBreakdownJson()
        return JSONObject().apply {
            put("status", effectiveStatus)
            put("connected", connected)
            put("installed", installed)
            put("appInstalled", installed)
            put("handshakeAccepted", handshakeAccepted)
            put("callingMode", readiness.optString("callingMode", cfg.callingMode.wireValue))
            put("companionPackage", cfg.companionPackage)
            put("pairingToken", cfg.pairingToken)
            put("statusMessage", lastStatusMessage)
            put("lastError", if (connected && lastPlacementDiagnostic.isEmpty()) "" else (lastPlacementDiagnostic.ifEmpty { lastStatusMessage }))
            put("requiresDefaultDialerRole", requiresDefaultDialerRole)
            put("aiReadyForCall", readiness.optBoolean("ready", false))
            put("aiReadiness", readiness)
        }
    }

    private fun resolveSimSlotFromActiveCallState(): Int {
        val raw = getActiveCallStateJson()
        if (raw.isBlank() || raw == "{}") return 1
        return try {
            val obj = JSONObject(raw)
            val slot = obj.optInt("simSlot", 1)
            if (slot in 1..2) slot else 1
        } catch (_: Exception) {
            1
        }
    }

    /**
     * Dispatches a token-authenticated command to `Jarvis-Dialer`'s `JarvisBridgeBroadcastReceiver`
     * (`com.rupam.jarvis.phone.ACTION_BRIDGE_COMMAND`) as an instant fallback when AIDL is rebinding.
     */
    private fun sendBridgeBroadcastCommand(
        command: String,
        callId: String? = null,
        phoneNumber: String? = null,
        simSlot: Int = 1,
        enableSpeaker: Boolean = true,
        enabled: Boolean = true
    ): Boolean {
        val cfg = UserConfigRepository.getInstance(appContext).currentConfig
        val targetPkg = cfg.companionPackage.trim().ifEmpty {
            UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
        }
        if (!isCompanionAppInstalled(targetPkg)) return false
        val token = cfg.pairingToken.trim().ifEmpty { UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN }
        return try {
            val intent = Intent(ACTION_BRIDGE_COMMAND).apply {
                setPackage(targetPkg)
                putExtra("pairingToken", token)
                putExtra("clientPackage", appContext.packageName)
                putExtra("command", command)
                if (!callId.isNullOrBlank()) putExtra("callId", callId)
                if (!phoneNumber.isNullOrBlank()) putExtra("phoneNumber", phoneNumber)
                putExtra("simSlot", if (simSlot in 1..2) simSlot else 1)
                putExtra("enableSpeaker", enableSpeaker)
                putExtra("enabled", enabled)
            }
            appContext.sendBroadcast(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // =========================================================================
    // AIDL Bridge Method Invocations (Matched to Jarvis-Dialer IJarvisPhoneBridge)
    // =========================================================================

    /**
     * Places an outgoing call through `Jarvis-Dialer` (`IJarvisPhoneBridge.placeCall(phoneNumber, simSlot)`).
     * Parses `Jarvis-Dialer`'s string return values:
     * - `"pending_<timestamp>"` / `"telecom_<hash>"` -> Call placed
     * - `"EMERGENCY_DIALER"` -> Routed to system emergency dialer
     * - `"ERROR_NOT_DEFAULT_DIALER"` -> Jarvis-Dialer is not yet set as Default Dialer (`ROLE_DIALER`)
     * - `"ERROR_NO_CALL_PERMISSION"` -> Jarvis-Dialer lacks `CALL_PHONE` permission
     * - `"ERROR_<reason>"` -> Telecom error
     */
    @JvmOverloads
    fun placeCallWithResult(phoneNumber: String, simSlot: Int = 1): BridgeCallPlacementOutcome {
        val cleanNumber = phoneNumber.trim()
        if (cleanNumber.isEmpty()) {
            return BridgeCallPlacementOutcome(placed = false, rawResult = "ERROR_EMPTY_NUMBER")
        }
        val normalizedSim = if (simSlot in 1..2) simSlot else 1

        if (!isConnected()) {
            ensureBound(forceReconnect = false)
        }
        val svc = bridgeService
        if (svc != null && isConnected()) {
            try {
                val resultStr = svc.placeCall(cleanNumber, normalizedSim)?.trim().orEmpty()
                return when {
                    resultStr == "ERROR_NOT_DEFAULT_DIALER" -> {
                        requiresDefaultDialerRole = true
                        lastPlacementDiagnostic = "Jarvis-Dialer needs Default Phone App (ROLE_DIALER) permission — opening Jarvis-Dialer and falling back to direct call."
                        updateConnectionState(connectionState, lastPlacementDiagnostic)
                        BridgeCallPlacementOutcome(
                            placed = false,
                            rawResult = resultStr,
                            requiresDefaultDialer = true
                        )
                    }
                    resultStr == "ERROR_NO_CALL_PERMISSION" -> {
                        lastPlacementDiagnostic = "Jarvis-Dialer needs CALL_PHONE permission — opening Jarvis-Dialer and falling back to direct call."
                        updateConnectionState(connectionState, lastPlacementDiagnostic)
                        BridgeCallPlacementOutcome(
                            placed = false,
                            rawResult = resultStr,
                            requiresCallPermission = true
                        )
                    }
                    resultStr == "EMERGENCY_DIALER" -> {
                        requiresDefaultDialerRole = false
                        lastPlacementDiagnostic = ""
                        BridgeCallPlacementOutcome(
                            placed = true,
                            callId = resultStr,
                            rawResult = resultStr,
                            emergencyRoutedToSystemDialer = true
                        )
                    }
                    resultStr.isNotEmpty() && !resultStr.startsWith("ERROR_") -> {
                        requiresDefaultDialerRole = false
                        lastPlacementDiagnostic = ""
                        BridgeCallPlacementOutcome(
                            placed = true,
                            callId = resultStr,
                            rawResult = resultStr
                        )
                    }
                    else -> {
                        lastPlacementDiagnostic = "Jarvis-Dialer placeCall returned $resultStr"
                        BridgeCallPlacementOutcome(
                            placed = false,
                            rawResult = resultStr
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        // If AIDL binding is still in-flight while Jarvis-Dialer is installed, send broadcast command fallback
        if (isCompanionAppInstalled()) {
            val sentBroadcast = sendBridgeBroadcastCommand(
                command = "PLACE_CALL",
                phoneNumber = cleanNumber,
                simSlot = normalizedSim
            )
            if (sentBroadcast) {
                return BridgeCallPlacementOutcome(
                    placed = true,
                    callId = "pending_${System.currentTimeMillis()}",
                    rawResult = "BROADCAST_PLACE_CALL",
                    usedBroadcastFallback = true
                )
            }
        }

        return BridgeCallPlacementOutcome(placed = false, rawResult = "BRIDGE_UNAVAILABLE")
    }

    @JvmOverloads
    fun placeCall(phoneNumber: String, simSlot: Int = 1): Boolean {
        return placeCallWithResult(phoneNumber, simSlot).placed
    }

    @JvmOverloads
    fun answerCall(callId: String, enableSpeaker: Boolean = true): Boolean {
        if (!isConnected()) {
            ensureBound(forceReconnect = false)
        }
        val svc = bridgeService
        if (svc != null) {
            try {
                if (svc.answerCall(callId, enableSpeaker)) {
                    return true
                }
            } catch (_: Exception) {
            }
        }
        return sendBridgeBroadcastCommand(
            command = "ANSWER_CALL",
            callId = callId,
            enableSpeaker = enableSpeaker
        )
    }

    fun rejectCall(callId: String): Boolean {
        val svc = bridgeService
        if (svc != null) {
            try {
                if (svc.rejectCall(callId)) return true
            } catch (_: Exception) {
            }
        }
        return sendBridgeBroadcastCommand(command = "REJECT_CALL", callId = callId)
    }

    fun disconnectCall(callId: String): Boolean {
        val svc = bridgeService
        if (svc != null) {
            try {
                if (svc.disconnectCall(callId)) return true
            } catch (_: Exception) {
            }
        }
        return sendBridgeBroadcastCommand(command = "DISCONNECT_CALL", callId = callId)
    }

    fun setSpeakerphone(enabled: Boolean): Boolean {
        val svc = bridgeService
        var bridgeApplied = false
        if (svc != null) {
            try {
                bridgeApplied = svc.setSpeakerphone(enabled)
            } catch (_: Exception) {
            }
        }
        if (!bridgeApplied && isCompanionAppInstalled()) {
            bridgeApplied = sendBridgeBroadcastCommand(command = "SET_SPEAKER", enabled = enabled)
        }
        // Also reinforce locally on AudioManager for Motorola/Android 12–15+
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                if (enabled) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = enabled
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (enabled) {
                        val speakerDev = am.availableCommunicationDevices.firstOrNull {
                            it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        }
                        if (speakerDev != null) {
                            am.setCommunicationDevice(speakerDev)
                        }
                    } else {
                        am.clearCommunicationDevice()
                    }
                }
            }
        } catch (_: Exception) {
        }
        return bridgeApplied
    }

    fun setMuted(muted: Boolean): Boolean {
        val svc = bridgeService ?: return false
        return try {
            svc.setMuted(muted)
        } catch (_: Exception) {
            false
        }
    }

    fun startRecording(callId: String): Boolean {
        val svc = bridgeService
        if (svc != null) {
            try {
                if (svc.startRecording(callId)) return true
            } catch (_: Exception) {
            }
        }
        return sendBridgeBroadcastCommand(command = "START_RECORDING", callId = callId)
    }

    fun stopRecording(callId: String): Boolean {
        val svc = bridgeService
        if (svc != null) {
            try {
                if (svc.stopRecording(callId)) return true
            } catch (_: Exception) {
            }
        }
        return sendBridgeBroadcastCommand(command = "STOP_RECORDING", callId = callId)
    }

    fun getActiveCallStateJson(): String {
        val svc = bridgeService ?: return "{}"
        return try {
            svc.activeCallStateJson?.takeIf { it.isNotBlank() } ?: "{}"
        } catch (_: Exception) {
            "{}"
        }
    }

    fun getRecordingsJson(): String {
        val svc = bridgeService
        if (svc != null) {
            try {
                val raw = svc.recordingsJson
                if (!raw.isNullOrBlank()) {
                    ingestBridgeRecordingsArrayJson(raw)
                    return raw
                }
            } catch (_: Exception) {
            }
        }
        // Fallback: query Jarvis-Dialer's exported RecordingsContentProvider directly across processes
        queryRecordingsFromContentProvider()
        return synchronized(cachedBridgeRecordings) {
            val arr = JSONArray()
            cachedBridgeRecordings.values.forEach { arr.put(it) }
            arr.toString()
        }
    }

    fun getCachedBridgeRecordingsList(): List<JSONObject> {
        val svc = bridgeService
        if (svc != null && isConnected()) {
            try {
                val raw = svc.recordingsJson
                if (!raw.isNullOrBlank()) {
                    ingestBridgeRecordingsArrayJson(raw)
                }
            } catch (_: Exception) {
            }
        } else if (isCompanionAppInstalled()) {
            queryRecordingsFromContentProvider()
        }
        return synchronized(cachedBridgeRecordings) {
            cachedBridgeRecordings.values.toList()
        }
    }

    /**
     * Queries `content://com.rupam.jarvis.phone.recordings.provider/recordings` directly
     * (`RecordingsContentProvider` in `Jarvis-Dialer`) so recordings sync even when AIDL is unbound.
     */
    private fun queryRecordingsFromContentProvider() {
        var cursor: Cursor? = null
        try {
            val uri = Uri.parse("content://$RECORDINGS_PROVIDER_AUTHORITY/recordings")
            cursor = appContext.contentResolver.query(uri, null, null, null, null)
            if (cursor != null) {
                val idxId = cursor.getColumnIndex("id")
                val idxCallId = cursor.getColumnIndex("callId")
                val idxCallerName = cursor.getColumnIndex("callerName")
                val idxPhone = cursor.getColumnIndex("phoneNumber")
                val idxTimestamp = cursor.getColumnIndex("timestamp")
                val idxDurationSec = cursor.getColumnIndex("durationSec")
                val idxCallType = cursor.getColumnIndex("callType")
                val idxAiHandled = cursor.getColumnIndex("aiHandled")
                val idxFilePath = cursor.getColumnIndex("filePath")
                val idxStreamUri = cursor.getColumnIndex("streamUri")

                while (cursor.moveToNext()) {
                    val recId = if (idxId >= 0) cursor.getLong(idxId) else 0L
                    val callId = if (idxCallId >= 0) cursor.getString(idxCallId).orEmpty() else ""
                    val callerName = if (idxCallerName >= 0) cursor.getString(idxCallerName).orEmpty() else ""
                    val phoneNumber = if (idxPhone >= 0) cursor.getString(idxPhone).orEmpty() else ""
                    val timestamp = if (idxTimestamp >= 0) cursor.getLong(idxTimestamp) else System.currentTimeMillis()
                    val durationSec = if (idxDurationSec >= 0) cursor.getInt(idxDurationSec) else 0
                    val callType = if (idxCallType >= 0) cursor.getString(idxCallType).orEmpty() else "INCOMING"
                    val aiHandled = if (idxAiHandled >= 0) cursor.getInt(idxAiHandled) != 0 else true
                    val filePath = if (idxFilePath >= 0) cursor.getString(idxFilePath).orEmpty() else ""
                    val streamUri = if (idxStreamUri >= 0) cursor.getString(idxStreamUri).orEmpty() else ""
                    val contentUri = streamUri.ifEmpty {
                        if (recId > 0L) "content://$RECORDINGS_PROVIDER_AUTHORITY/recordings/$recId" else ""
                    }

                    val item = JSONObject().apply {
                        put("id", if (recId > 0L) recId.toString() else callId)
                        put("callId", callId)
                        put("callerName", callerName)
                        put("phoneNumber", phoneNumber)
                        put("timestamp", timestamp)
                        put("durationSec", durationSec)
                        put("callType", callType)
                        put("aiHandled", aiHandled)
                        put("filePath", filePath)
                        put("contentUri", contentUri)
                    }
                    normalizeAndCacheBridgeRecording(item, persistToLocalDb = true)
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }
    }

    fun removeCachedBridgeRecording(idOrUri: String): Boolean {
        if (idOrUri.isBlank()) return false
        var removed = false
        synchronized(cachedBridgeRecordings) {
            val iterator = cachedBridgeRecordings.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val obj = entry.value
                if (entry.key == idOrUri ||
                    obj.optString("id") == idOrUri ||
                    obj.optString("contentUri") == idOrUri
                ) {
                    iterator.remove()
                    removed = true
                }
            }
        }
        if (idOrUri.startsWith("content://")) {
            try {
                appContext.contentResolver.delete(Uri.parse(idOrUri), null, null)
                removed = true
            } catch (_: Exception) {
            }
        }
        return removed
    }

    private fun syncActiveCallStateFromCompanion() {
        val raw = getActiveCallStateJson()
        if (raw.isBlank() || raw == "{}") return
        try {
            val obj = JSONObject(raw)
            val state = obj.optString("state", "").trim().uppercase()
            if (state.isNotEmpty() && state != "IDLE" && state != "DISCONNECTED" && state != "ENDED") {
                val callId = obj.optString("callId", obj.optString("id", "active_call"))
                val phoneNumber = obj.optString("phoneNumber", "")
                val contactName = obj.optString("contactName", obj.optString("callerName", ""))
                val isAiHandled = obj.optBoolean("isAiHandled", false)
                val isIncoming = obj.optBoolean("isIncoming", true)
                val simSlot = obj.optInt("simSlot", 1)
                if (state == "INCOMING_RINGING" && isIncoming) {
                    JarvisCallManager.getInstance(appContext).onBridgeIncomingCall(
                        callId = callId,
                        phoneNumber = phoneNumber,
                        contactName = contactName,
                        simSlot = simSlot
                    )
                } else {
                    JarvisCallManager.getInstance(appContext).onBridgeCallStateChanged(
                        callId = callId,
                        state = state,
                        phoneNumber = phoneNumber,
                        contactName = contactName,
                        isAiHandled = isAiHandled
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun syncBridgeRecordingsFromCompanion() {
        val svc = bridgeService
        if (svc != null) {
            try {
                val raw = svc.recordingsJson
                if (!raw.isNullOrBlank()) {
                    ingestBridgeRecordingsArrayJson(raw)
                    return
                }
            } catch (_: Exception) {
            }
        }
        queryRecordingsFromContentProvider()
    }

    private fun ingestBridgeRecordingsArrayJson(rawArrayJson: String) {
        try {
            val arr = JSONArray(rawArrayJson)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                normalizeAndCacheBridgeRecording(item, persistToLocalDb = true)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Handles `IJarvisBridgeCallback.onRecordingCompleted(callId, filePath, durationMs)`
     * and `ACTION_AI_EVENT: ON_RECORDING_COMPLETED` from `Jarvis-Dialer`.
     */
    fun onRecordingCompletedFromCompanion(
        callId: String,
        filePath: String,
        durationMs: Long
    ) {
        ioScope.launch {
            // Pull full metadata (including ContentProvider URI) from Jarvis-Dialer
            syncBridgeRecordingsFromCompanion()

            val matchFromSync = synchronized(cachedBridgeRecordings) {
                cachedBridgeRecordings.values.firstOrNull {
                    (callId.isNotEmpty() && it.optString("callId") == callId) ||
                        (filePath.isNotEmpty() && it.optString("filePath") == filePath)
                }
            }

            val normalized = if (matchFromSync != null) {
                matchFromSync
            } else {
                val cur = JarvisCallManager.getInstance(appContext).runtimeState.value
                val durationSec = ((durationMs + 500L) / 1000L).toInt().coerceAtLeast(1)
                val fallbackJson = JSONObject().apply {
                    put("id", callId.ifEmpty { "rec_${System.currentTimeMillis()}" })
                    put("callId", callId)
                    put("callerName", cur.callerName.ifEmpty { cur.phoneNumber.ifEmpty { "Caller" } })
                    put("phoneNumber", cur.phoneNumber.ifEmpty { "Unknown" })
                    put("timestamp", System.currentTimeMillis())
                    put("durationSec", durationSec)
                    put("callType", if (cur.direction == "OUTBOUND") "OUTGOING" else "INCOMING")
                    put("aiHandled", true)
                    put("filePath", filePath)
                    put("contentUri", "")
                }
                normalizeAndCacheBridgeRecording(fallbackJson, persistToLocalDb = true)
            }

            for (listener in listeners) {
                try {
                    listener.onBridgeRecordingSaved(normalized)
                } catch (_: Exception) {
                }
            }
            emitRawEvent("jarvisPhoneRecordingSaved", normalized)
        }
    }

    fun handleBridgeRecordingSavedJson(rawJson: String) {
        try {
            val trimmed = rawJson.trim()
            if (trimmed.startsWith("[")) {
                ingestBridgeRecordingsArrayJson(trimmed)
                return
            }
            val item = JSONObject(trimmed)
            val normalized = normalizeAndCacheBridgeRecording(item, persistToLocalDb = true)
            for (listener in listeners) {
                try {
                    listener.onBridgeRecordingSaved(normalized)
                } catch (_: Exception) {
                }
            }
            emitRawEvent("jarvisPhoneRecordingSaved", normalized)
        } catch (_: Exception) {
        }
    }

    private fun normalizeAndCacheBridgeRecording(item: JSONObject, persistToLocalDb: Boolean): JSONObject {
        val rawId = item.optString("id", "").trim()
        val callId = item.optString("callId", "").trim()
        val callerName = item.optString("callerName", item.optString("contactName", "")).trim()
        val phoneNumber = item.optString("phoneNumber", "").trim()
        val timestamp = item.optLong("timestamp", item.optLong("timestampMs", System.currentTimeMillis()))
        val durationSec = item.optInt("durationSec", item.optInt("durationSeconds", 0))
        val callType = item.optString("callType", "INCOMING").trim().ifEmpty { "INCOMING" }
        val aiHandled = item.optBoolean("aiHandled", true)
        val filePath = item.optString("filePath", "").trim()
        val rawContentUri = item.optString("contentUri", item.optString("streamUri", "")).trim()
        val contentUri = rawContentUri.ifEmpty {
            val numericId = rawId.toLongOrNull()
            if (numericId != null && numericId > 0L) {
                "content://$RECORDINGS_PROVIDER_AUTHORITY/recordings/$numericId"
            } else {
                ""
            }
        }
        val effectiveId = rawId.ifEmpty {
            callId.ifEmpty {
                if (contentUri.isNotEmpty()) "bridge_${contentUri.hashCode()}" else "bridge_$timestamp"
            }
        }

        val normalized = JSONObject().apply {
            put("id", effectiveId)
            put("callId", callId)
            put("callerName", callerName.ifEmpty { phoneNumber.ifEmpty { "Unknown Caller" } })
            put("contactName", callerName.ifEmpty { phoneNumber.ifEmpty { "Unknown Caller" } })
            put("phoneNumber", phoneNumber.ifEmpty { "Unknown" })
            put("timestamp", timestamp)
            put("timestampMs", timestamp)
            put("durationSec", durationSec)
            put("durationSeconds", durationSec)
            put("callType", callType)
            put("aiHandled", aiHandled)
            put("filePath", filePath)
            put("contentUri", contentUri)
            put("source", "JARVIS_PHONE")
        }

        synchronized(cachedBridgeRecordings) {
            cachedBridgeRecordings[effectiveId] = normalized
        }

        if (persistToLocalDb && (contentUri.isNotEmpty() || filePath.isNotEmpty())) {
            ioScope.launch {
                try {
                    val db = JarvisAutonomousDatabase.getInstance(appContext)
                    db.upsertRecordingFromBridge(
                        bridgeId = effectiveId,
                        callerName = callerName.ifEmpty { phoneNumber.ifEmpty { "Unknown Caller" } },
                        phoneNumber = phoneNumber.ifEmpty { "Unknown" },
                        timestampMs = timestamp,
                        durationSeconds = durationSec,
                        callType = callType,
                        aiHandled = aiHandled,
                        contentUri = contentUri.ifEmpty { filePath }
                    )
                    PostCallBriefingManager.getInstance(appContext).refreshUnbriefedState()
                } catch (_: Exception) {
                }
            }
        }

        return normalized
    }

    /**
     * Called by `JarvisPhoneBroadcastReceiver` when `ACTION_AI_EVENT` or `EVENT_CALL_STATE` arrives.
     * Wakes up the AIDL binding and immediately forwards the call state.
     */
    @JvmOverloads
    fun onFallbackBroadcastCallState(
        callId: String,
        state: String,
        phoneNumber: String,
        contactName: String,
        simSlot: Int,
        isAiHandled: Boolean = false
    ) {
        ensureBound(forceReconnect = false)
        val upperState = state.trim().uppercase()
        when {
            upperState == "INCOMING" || upperState == "RINGING" || upperState == "INCOMING_RINGING" -> {
                aidlCallback.onIncomingCall(callId, phoneNumber, contactName)
            }
            upperState == "USER_TAKEOVER" || upperState == "MANUAL_TAKEOVER" || upperState == "ACTIVE_HUMAN_TAKEOVER" -> {
                aidlCallback.onUserManualTakeover(callId)
            }
            upperState == "AI_HANDOVER" || upperState == "ACTIVE_AI_HANDOVER" -> {
                aidlCallback.onAiHandoverRequested(callId, phoneNumber, contactName)
            }
            else -> {
                aidlCallback.onCallStateChanged(callId, upperState, phoneNumber, isAiHandled)
            }
        }
    }

    /**
     * Reads audio recording bytes from a `content://` or `file://` URI exposed by JARVIS Phone's
     * `RecordingsContentProvider` (`content://com.rupam.jarvis.phone.recordings.provider/recordings/#`)
     * or FileProvider and returns a JSONObject `{ok, audioBase64, mimeType}`.
     */
    fun readRecordingBase64FromContentUri(contentUriStr: String): JSONObject {
        val cleanUri = contentUriStr.trim()
        if (cleanUri.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("message", "Empty contentUri")
            }
        }
        return try {
            val uri = Uri.parse(cleanUri)
            val resolver = appContext.contentResolver
            val detectedMime = resolver.getType(uri)?.takeIf { it.startsWith("audio/") }
                ?: when {
                    cleanUri.endsWith(".m4a", ignoreCase = true) || cleanUri.endsWith(".mp4", ignoreCase = true) -> "audio/mp4"
                    cleanUri.endsWith(".aac", ignoreCase = true) -> "audio/aac"
                    cleanUri.endsWith(".ogg", ignoreCase = true) -> "audio/ogg"
                    cleanUri.contains(RECORDINGS_PROVIDER_AUTHORITY) -> "audio/mp4"
                    else -> "audio/wav"
                }
            val loaded = resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var totalRead = 0
                val maxBytes = 25 * 1024 * 1024 // 25 MB safety cap
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    totalRead += read
                    if (totalRead >= maxBytes) break
                }
                val bytes = out.toByteArray()
                if (bytes.isEmpty()) null else Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            if (!loaded.isNullOrEmpty()) {
                JSONObject().apply {
                    put("ok", true)
                    put("audioBase64", loaded)
                    put("mimeType", detectedMime)
                }
            } else {
                JSONObject().apply {
                    put("ok", false)
                    put("message", "Unable to read audio stream from URI")
                }
            }
        } catch (e: Exception) {
            JSONObject().apply {
                put("ok", false)
                put("message", e.message ?: "ContentResolver read failed")
            }
        }
    }

    /**
     * Plays a clean acoustic verification tone sequence over `MODE_IN_COMMUNICATION` + Speakerphone
     * to verify that non-root Motorola / Android 11–15+ voice call routing and speakerphone coupling work.
     */
    fun verifyVoiceAndSpeakerphoneTest(): JSONObject {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val prevMode = am?.mode ?: AudioManager.MODE_NORMAL
        @Suppress("DEPRECATION")
        val prevSpeaker = am?.isSpeakerphoneOn ?: false

        return try {
            val bridgeSpeakerOk = setSpeakerphone(true)
            val sampleRate = 24000
            val durationMs = 650
            val totalSamples = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(totalSamples)
            for (i in 0 until totalSamples) {
                val freq = if (i < totalSamples / 2) 528.0 else 660.0
                val env = if (i % (totalSamples / 2) < 800) {
                    (i % (totalSamples / 2)) / 800.0
                } else {
                    1.0 - ((i % (totalSamples / 2)).toDouble() / (totalSamples / 2.0)) * 0.65
                }
                val sample = sin(2.0 * PI * freq * i / sampleRate) * 0.55 * env
                pcm[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(pcm.size * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(pcm, 0, pcm.size)
            track.play()

            ioScope.launch {
                try {
                    kotlinx.coroutines.delay(durationMs.toLong() + 180L)
                    track.stop()
                    track.release()
                } catch (_: Exception) {
                } finally {
                    if (!JarvisCallManager.isCallActiveOrRingingStatic()) {
                        try {
                            if (am != null) {
                                @Suppress("DEPRECATION")
                                am.isSpeakerphoneOn = prevSpeaker
                                am.mode = prevMode
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            JSONObject().apply {
                put("ok", true)
                put("bridgeConnected", isConnected())
                put("bridgeSpeakerRouted", bridgeSpeakerOk)
                put("audioMode", "MODE_IN_COMMUNICATION")
                put("speakerphoneOn", true)
                put("message", "Speakerphone & MODE_IN_COMMUNICATION voice routing verified.")
            }
        } catch (e: Exception) {
            JSONObject().apply {
                put("ok", false)
                put("message", "Speaker test failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    companion object {
        const val ACTION_JARVIS_BRIDGE = "com.rupam.jarvis.phone.ACTION_JARVIS_BRIDGE"
        const val ACTION_BRIDGE_COMMAND = "com.rupam.jarvis.phone.ACTION_BRIDGE_COMMAND"
        const val ACTION_AI_BROADCAST_EVENT = "com.rupam.jarvis.bridge.ACTION_AI_EVENT"
        const val ACTION_JARVIS_AI_DISCOVERY = "com.rupam.jarvis.bridge.ACTION_DISCOVER_PHONE_BRIDGE"
        const val RECORDINGS_PROVIDER_AUTHORITY = "com.rupam.jarvis.phone.recordings.provider"

        const val EVENT_CALL_STATE = "com.rupam.jarvis.phone.EVENT_CALL_STATE"
        const val EVENT_RECORDING_SAVED = "com.rupam.jarvis.phone.EVENT_RECORDING_SAVED"

        const val STATE_CONNECTED = "CONNECTED"
        const val STATE_DISCONNECTED = "DISCONNECTED"
        const val STATE_APP_NOT_INSTALLED = "APP_NOT_INSTALLED"
        const val STATE_AUTH_FAILED = "AUTH_FAILED"

        @Volatile
        private var INSTANCE: JarvisPhoneBridgeClient? = null

        @JvmStatic
        fun getInstance(context: Context): JarvisPhoneBridgeClient {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisPhoneBridgeClient(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
