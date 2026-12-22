package com.jarvis.assistant.pcautomation

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * JARVIS V5.6 — Single Unified Zero-Touch Local E2EE PC Tunnel (`ZeroTouchPcTunnel`).
 *
 * Replaces all legacy Tailscale / HTTP / unencrypted WS clients with one rock-solid local engine:
 * - IP-agnostic SHA-256 SPKI certificate-pinned TLS 1.3 WSS (`wss://<rfc1918_ip>:<port>`)
 * - Mutual HMAC-SHA256 challenge-response (`clientNonce` + `serverNonce` + `<= 30s` anti-replay)
 * - 4-Layer Parallel Discovery (`Last-IP` -> `Hotspot Gateway Knock` -> `mDNS` -> `Subnet Probe`)
 * - Battery-safe exponential backoff (`2s -> 5s -> 15s -> 30s -> passive UDP knock listener`)
 * - Instant PC Kill-Switch event sync (`KILL_SWITCH_TRIGGERED`) locking `OtavSelfHealingFsm` against retries
 * - Automatic idempotent delta sync on every reconnect via `PcAutoSyncCoordinator`
 */
class ZeroTouchPcTunnel private constructor(
    private val appContext: Context
) : PcTunnelTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backoffScheduleMs = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L)

    private val _snapshot = MutableStateFlow(ZeroTouchTunnelSnapshot())
    val snapshot: StateFlow<ZeroTouchTunnelSnapshot> = _snapshot.asStateFlow()

    private val pendingRpc = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val connectingFlag = AtomicBoolean(false)
    private val backoffAttempt = AtomicInteger(0)

    @Volatile
    private var credentials: PcTunnelCredentials? = null
    @Volatile
    private var activeWebSocket: WebSocket? = null
    @Volatile
    private var activeClient: OkHttpClient? = null
    @Volatile
    private var handshakeAuthenticated: Boolean = false
    @Volatile
    private var reconnectJob: Job? = null
    @Volatile
    private var periodicSyncJob: Job? = null
    @Volatile
    private var pendingClientNonce: String = ""
    @Volatile
    private var lastHandshakeStartMs: Long = 0L

    /** Optional hook invoked immediately on reconnect to trigger idempotent delta sync. */
    @Volatile
    var onConnectedAutoSync: (suspend () -> Unit)? = null

    /** Wave 5 canonical inbound envelope + lifecycle hooks wired by `OneSoulHandoffRuntime`. */
    @Volatile
    private var onWave5CanonicalEnvelope: ((JSONObject) -> Unit)? = null

    @Volatile
    private var onWave5Connected: (() -> Unit)? = null

    @Volatile
    private var onWave5Disconnected: ((String) -> Unit)? = null

    /** Optional auth-locked reverse PC -> Phone executor wired by `JarvisMainViewModel`. */
    @Volatile
    var onReversePhoneCapabilityExec: (suspend (capability: String, args: JSONObject) -> JSONObject)? = null

    fun setWave5InboundHooks(
        onCanonicalEnvelope: (JSONObject) -> Unit,
        onTunnelConnected: () -> Unit,
        onTunnelDisconnected: (String) -> Unit
    ) {
        onWave5CanonicalEnvelope = onCanonicalEnvelope
        onWave5Connected = onTunnelConnected
        onWave5Disconnected = onTunnelDisconnected
    }

    /** Optional test hook to intercept outbound WSS connect attempts without real sockets. */
    @Volatile
    internal var testConnectHook: ((PcTunnelCredentials, PcDiscoveryLayer) -> Boolean)? = null

    val discoveryEngine: PcAutoDiscoveryEngine = PcAutoDiscoveryEngine(appContext) { discovered ->
        onDiscoveryEndpointResolved(discovered)
    }

    init {
        reloadCredentialsFromDb()
    }

    fun reloadCredentialsFromDb(): PcTunnelCredentials? {
        val loaded = runCatching {
            JarvisAutonomousDatabase.getInstance(appContext).getPcTunnelCredentials()
        }.getOrNull()
        credentials = loaded
        if (loaded == null) {
            _snapshot.value = _snapshot.value.copy(
                isPaired = false,
                deviceId = "",
                deviceName = "",
                state = PcTunnelConnectionState.UNPAIRED,
                activeDiscoveryLayer = PcDiscoveryLayer.NONE,
                resolvedIp = "",
                rttLatencyMs = -1L,
                certPinPreview = "",
                statusDetail = "Pair once over local Wi-Fi or Phone Hotspot."
            )
        } else {
            val skillsCount = runCatching {
                JarvisAutonomousDatabase.getInstance(appContext).getAllPcLearnedSkills().size
            }.getOrDefault(0)
            _snapshot.value = _snapshot.value.copy(
                isPaired = true,
                deviceId = loaded.deviceId,
                deviceName = loaded.deviceName,
                state = if (handshakeAuthenticated) PcTunnelConnectionState.CONNECTED else PcTunnelConnectionState.OFFLINE,
                resolvedIp = loaded.lastKnownIp,
                wssPort = loaded.wssPort,
                certPinPreview = loaded.shortCertPinPreview,
                killSwitchTriggerKey = loaded.killSwitchKey,
                syncedSkillsCount = skillsCount,
                statusDetail = if (handshakeAuthenticated) {
                    "Encrypted local tunnel active (${loaded.lastKnownIp})"
                } else {
                    "Standby — waiting for PC on local Wi-Fi or Hotspot"
                }
            )
        }
        return loaded
    }

    fun currentCredentials(): PcTunnelCredentials? = credentials ?: reloadCredentialsFromDb()

    /**
     * Pairs a PC from either a `jarvis-pair://v1?...` QR/paste payload OR manual `WSS URL + Token + CertPin`.
     * Stores credentials encrypted in SQLite v19 (`pc_tunnel_credentials`) and starts zero-touch connect.
     */
    fun pairWithCredentials(creds: PcTunnelCredentials, autoConnect: Boolean = true): PcTunnelCredentials {
        JarvisAutonomousDatabase.getInstance(appContext).savePcTunnelCredentials(creds)
        credentials = creds
        backoffAttempt.set(0)
        _snapshot.value = _snapshot.value.copy(
            isPaired = true,
            deviceId = creds.deviceId,
            deviceName = creds.deviceName,
            state = PcTunnelConnectionState.DISCOVERING,
            activeDiscoveryLayer = PcDiscoveryLayer.LAST_KNOWN_IP,
            resolvedIp = creds.lastKnownIp,
            wssPort = creds.wssPort,
            certPinPreview = creds.shortCertPinPreview,
            killSwitchTriggerKey = creds.killSwitchKey,
            statusDetail = "Paired securely — connecting over pinned TLS 1.3 WSS..."
        )
        if (autoConnect) {
            triggerZeroTouchReconnect(reason = "initial_pair")
        }
        return creds
    }

    /**
     * Atomically unpairs the PC, closes any active WSS tunnel, stops discovery/backoff,
     * and erases encrypted credentials, learned skills, audits, and sync ledger.
     */
    fun unpairAndWipe(wipeSkillsAndAudits: Boolean = true, nowMs: Long = System.currentTimeMillis()) {
        reconnectJob?.cancel()
        reconnectJob = null
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        discoveryEngine.stopAll()
        closeActiveSocket("user_unpaired")
        credentials = null
        handshakeAuthenticated = false
        backoffAttempt.set(0)

        val db = JarvisAutonomousDatabase.getInstance(appContext)
        if (wipeSkillsAndAudits) {
            db.clearAllPcAutomationTables()
        } else {
            db.clearPcTunnelCredentials()
        }
        DeviceElectionLock.clearForTesting()
        ThreeTierPcSafetyGuard.clearForTesting()
        runCatching {
            LearnedPcSkillRepository.getInstance(appContext).refreshLabSnapshot(nowMs)
        }

        _snapshot.value = ZeroTouchTunnelSnapshot(
            isPaired = false,
            state = PcTunnelConnectionState.UNPAIRED,
            networkCallbackRegistered = _snapshot.value.networkCallbackRegistered,
            bootReceiverArmed = _snapshot.value.bootReceiverArmed,
            batteryUnrestricted = _snapshot.value.batteryUnrestricted,
            statusDetail = "Unpaired — encrypted PC credentials erased."
        )
    }

    /**
     * Kicks off 4-Layer Zero-Touch Discovery + Pinned WSS Reconnect:
     * Layer 1 fast last-known IP probe (`< 150ms`), followed in parallel by Layer 2 passive UDP knock,
     * Layer 3 mDNS, and Layer 4 active subnet/hotspot broadcast ping.
     */
    fun triggerZeroTouchReconnect(reason: String = "auto") {
        val creds = currentCredentials() ?: return
        if (handshakeAuthenticated && activeWebSocket != null) return

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            _snapshot.value = _snapshot.value.copy(
                state = PcTunnelConnectionState.DISCOVERING,
                activeDiscoveryLayer = PcDiscoveryLayer.LAST_KNOWN_IP,
                statusDetail = "Probing ${creds.lastKnownIp}:${creds.wssPort} ($reason)..."
            )
            // Always arm Layer 2 passive UDP knock listener immediately
            discoveryEngine.startPassiveUdpKnockListener(creds)

            // Layer 1: Fast Last-Known IP attempt first
            attemptConnectToIp(creds, creds.lastKnownIp, creds.wssPort, PcDiscoveryLayer.LAST_KNOWN_IP)

            // If not connected quickly, trigger Layer 3 (mDNS) + Layer 4 (Hotspot/LAN broadcast ping)
            delay(250L)
            if (!handshakeAuthenticated && isActive) {
                _snapshot.value = _snapshot.value.copy(
                    state = PcTunnelConnectionState.DISCOVERING,
                    activeDiscoveryLayer = PcDiscoveryLayer.SUBNET_ACTIVE_PROBE,
                    statusDetail = "Broadcasting signed local discovery ping (Wi-Fi & Hotspot)..."
                )
                discoveryEngine.triggerActiveDiscoveryBurst(creds)
            }
        }
    }

    /**
     * Called automatically when Layer 2 (Hotspot Gateway Knock), Layer 3 (mDNS), or Layer 4 resolves
     * a verified local IP for our paired PC. Persists the updated `lastKnownIp` and opens pinned WSS.
     */
    fun onDiscoveryEndpointResolved(endpoint: DiscoveredPcEndpoint) {
        val creds = currentCredentials() ?: return
        if (!PcTunnelCrypto.isDirectLocalLanHost(endpoint.ip)) return
        val ipChanged = creds.lastKnownIp != endpoint.ip || creds.wssPort != endpoint.wssPort
        val updatedCreds = if (ipChanged) {
            creds.copy(lastKnownIp = endpoint.ip, wssPort = endpoint.wssPort).also {
                credentials = it
                runCatching {
                    JarvisAutonomousDatabase.getInstance(appContext).savePcTunnelCredentials(it)
                }
            }
        } else {
            creds
        }

        backoffAttempt.set(0)
        _snapshot.value = _snapshot.value.copy(
            activeDiscoveryLayer = endpoint.layer,
            resolvedIp = updatedCreds.lastKnownIp,
            wssPort = updatedCreds.wssPort,
            statusDetail = "PC found via ${endpoint.layer.label} (${updatedCreds.lastKnownIp})"
        )

        if (!handshakeAuthenticated || ipChanged) {
            if (ipChanged) closeActiveSocket("ip_changed_to_${endpoint.ip}")
            scope.launch {
                attemptConnectToIp(updatedCreds, updatedCreds.lastKnownIp, updatedCreds.wssPort, endpoint.layer)
            }
        }
    }

    private fun attemptConnectToIp(
        creds: PcTunnelCredentials,
        targetIp: String,
        targetPort: Int,
        layer: PcDiscoveryLayer
    ) {
        if (!PcTunnelCrypto.isDirectLocalLanHost(targetIp)) return
        if (!connectingFlag.compareAndSet(false, true)) return

        val hook = testConnectHook
        if (hook != null) {
            connectingFlag.set(false)
            val ok = hook(creds.copy(lastKnownIp = targetIp, wssPort = targetPort), layer)
            if (ok) {
                markConnectedForState(creds.copy(lastKnownIp = targetIp, wssPort = targetPort), layer, 12L)
            } else {
                scheduleBatterySafeBackoff("test_connect_failed")
            }
            return
        }

        try {
            closeActiveSocket("reconnecting")
            _snapshot.value = _snapshot.value.copy(
                state = PcTunnelConnectionState.CONNECTING,
                activeDiscoveryLayer = layer,
                resolvedIp = targetIp,
                wssPort = targetPort
            )
            val client = PcTunnelCrypto.buildPinnedOkHttpClient(
                expectedCertPin = creds.certPin,
                connectTimeoutMs = 2_500L,
                readTimeoutMs = 0L,
                pingIntervalSec = 15L
            )
            activeClient = client
            val request = Request.Builder()
                .url("wss://$targetIp:$targetPort/ws")
                .header("X-Jarvis-Device-Id", creds.deviceId)
                .build()

            lastHandshakeStartMs = System.currentTimeMillis()
            pendingClientNonce = PcTunnelCrypto.generateNonceHex(16)

            activeWebSocket = client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val hello = JSONObject().apply {
                            put("type", "auth_hello")
                            put("deviceId", creds.deviceId)
                            put("clientNonce", pendingClientNonce)
                            put("ts", System.currentTimeMillis() / 1000L)
                            put("supportsPush", true)
                            put("supportsOneSoulPush", true)
                            put("supportsWave6Push", true)
                            put("skySchemaVersion", com.jarvis.assistant.sky.SkyWave6Contract.SKY_SCHEMA_VERSION)
                        }
                        webSocket.send(hello.toString())
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleInboundWssMessage(webSocket, creds, layer, text)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        handleSocketDisconnected("closed_$code")
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val httpCode = response?.code ?: 0
                        JarvisPipelineDiagnostics.recordNonFatal(
                            "ZeroTouchPcTunnel",
                            "WSS tunnel failure (${t.javaClass.simpleName}, http=$httpCode)",
                            t
                        )
                        if (isTerminalAuthOrPinFailure(t, httpCode)) {
                            handleTerminalAuthOrPinFailure("http_${httpCode}_${t.javaClass.simpleName}")
                            return
                        }
                        handleSocketDisconnected(t.message ?: "connection_failed")
                    }
                }
            )
        } catch (e: Exception) {
            connectingFlag.set(false)
            JarvisPipelineDiagnostics.recordError("ZeroTouchPcTunnel", "Failed to start WSS connect", e)
            scheduleBatterySafeBackoff(e.message ?: "init_failed")
        }
    }

    internal fun handleInboundWssMessage(
        webSocket: WebSocket?,
        creds: PcTunnelCredentials,
        layer: PcDiscoveryLayer,
        rawText: String
    ) {
        val msg = runCatching { JSONObject(rawText) }.getOrNull() ?: return
        when (msg.optString("type")) {
            "auth_challenge" -> {
                val serverNonce = msg.optString("serverNonce", "").trim()
                val ts = msg.optLong("ts", 0L)
                val serverMac = msg.optString("serverMac", "").trim()
                val validServer = PcTunnelCrypto.verifyHandshakeMac(
                    token = creds.token,
                    role = "server",
                    deviceId = creds.deviceId,
                    clientNonce = pendingClientNonce,
                    serverNonce = serverNonce,
                    epochSeconds = ts,
                    providedMacHex = serverMac
                )
                if (!validServer) {
                    webSocket?.close(4003, "Invalid or replayed server HMAC")
                    handleTerminalAuthOrPinFailure("server_hmac_rejected")
                    return
                }
                val clientTs = System.currentTimeMillis() / 1000L
                val clientMac = PcTunnelCrypto.computeHandshakeMac(
                    token = creds.token,
                    role = "client",
                    deviceId = creds.deviceId,
                    clientNonce = pendingClientNonce,
                    serverNonce = serverNonce,
                    epochSeconds = clientTs
                )
                val reply = JSONObject().apply {
                    put("type", "auth_response")
                    put("deviceId", creds.deviceId)
                    put("clientNonce", pendingClientNonce)
                    put("serverNonce", serverNonce)
                    put("ts", clientTs)
                    put("clientMac", clientMac)
                    put("supportsPush", true)
                    put("supportsOneSoulPush", true)
                    put("supportsWave6Push", true)
                    put("skySchemaVersion", com.jarvis.assistant.sky.SkyWave6Contract.SKY_SCHEMA_VERSION)
                }
                webSocket?.send(reply.toString())
            }

            "auth_ok" -> {
                val rtt = (System.currentTimeMillis() - lastHandshakeStartMs).coerceAtLeast(1L)
                val pcName = msg.optString("deviceName", "").trim().ifBlank { creds.deviceName }
                val updated = if (pcName != creds.deviceName) {
                    creds.copy(deviceName = pcName).also {
                        credentials = it
                        runCatching { JarvisAutonomousDatabase.getInstance(appContext).savePcTunnelCredentials(it) }
                    }
                } else creds
                markConnectedForState(updated, layer, rtt)
                msg.optJSONObject("daemonHello")?.let { daemonHello ->
                    onWave5CanonicalEnvelope?.invoke(daemonHello)
                }
            }

            "KILL_SWITCH_TRIGGERED" -> {
                val eventId = msg.optString("eventId", "")
                val ts = msg.optLong("ts", 0L)
                val reason = msg.optString("reason", "KEYBOARD_DOUBLE_TAP")
                val detail = msg.optString("detail", "")
                val mac = msg.optString("hmac", "")
                val payload = msg.optString("payload", "$reason|$detail")
                val valid = if (mac.isNotBlank()) {
                    PcTunnelCrypto.verifyEnvelopePayload(creds.token, eventId, ts, payload, mac)
                } else {
                    false
                }
                if (valid) {
                    handleVerifiedRemoteKillSwitchEvent(reason = reason, detail = detail, nowMs = System.currentTimeMillis())
                }
            }

            "rpc_response", "sync_response" -> {
                val reqId = msg.optString("requestId", "")
                if (reqId.isNotBlank()) {
                    pendingRpc.remove(reqId)?.complete(msg)
                }
            }

            "telemetry_update" -> {
                val t = msg.optJSONObject("telemetry") ?: return
                updateHealthTelemetry(
                    PcHealthTelemetry(
                        cpuPercent = t.optDouble("cpuPercent", 0.0).toFloat(),
                        ramPercent = t.optDouble("ramPercent", 0.0).toFloat(),
                        batteryPercent = t.optInt("batteryPercent", -1),
                        charging = t.optBoolean("charging", false),
                        activeWindowTitle = t.optString("activeWindowTitle", ""),
                        osLabel = t.optString("osLabel", "Windows"),
                        idleSeconds = t.optDouble("idleSeconds", 0.0).toFloat(),
                        audioBusy = t.optBoolean("audioBusy", false) || t.optBoolean("pc_audio_busy", false),
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }

            "one_soul_sync",
            "request_one_soul_snapshot",
            "pc_activity_snapshot",
            "ritual_friction_skip",
            "pc_pattern_signal",
            "sky_task_watcher_event",
            "sky_handoff_teleport",
            "sky_handoff_file_chunk",
            "sky_handoff_ack",
            "sky_approval_request",
            "sky_approval_resolved",
            "sky_chain_progress",
            "kill_switch_triggered",
            "api_key_sync_ack",
            "voice_endpoint_claim",
            "voice_endpoint_release",
            "voice_endpoint_handoff",
            "sky_visual_spotlight",
            "sky_pc_live_voice_control" -> {
                onWave5CanonicalEnvelope?.invoke(msg)
            }

            "daemon_hello" -> {
                ReversePhoneCapabilityBridge.recordDaemonHelloTimestampMs(
                    daemonTsMs = msg.optLong("timestamp_ms", 0L)
                )
                onWave5CanonicalEnvelope?.invoke(msg)
            }

            "phone_capability_exec" -> {
                val creds = credentials
                val token = creds?.token.orEmpty()
                val auth = ReversePhoneCapabilityBridge.verifyAndAuthorize(
                    context = appContext,
                    sharedToken = token,
                    envelope = msg
                )
                if (!auth.ok) {
                    val rej = JSONObject()
                        .put("type", "phone_capability_result")
                        .put("requestId", auth.requestId)
                        .put("ok", false)
                        .put("capability", auth.capability)
                        .put("error", auth.error)
                        .put("message", auth.message)
                    sendPushEnvelope(rej)
                } else {
                    scope.launch {
                        val exec = onReversePhoneCapabilityExec
                        val out = if (exec != null) {
                            runCatching { exec(auth.capability, auth.args) }
                                .getOrElse { exc ->
                                    JSONObject()
                                        .put("ok", false)
                                        .put("error", "NEEDS_USER_TAP")
                                        .put("message", exc.message ?: "Phone action blocked by OS.")
                                }
                        } else {
                            JSONObject()
                                .put("ok", false)
                                .put("error", "EXECUTOR_UNBOUND")
                                .put("message", "Phone capability executor is not active yet.")
                        }
                        out.put("type", "phone_capability_result")
                        out.put("requestId", auth.requestId)
                        out.put("capability", auth.capability)
                        if (auth.forcedDraftOnly) {
                            out.put("draftOnly", true)
                            out.put("needsUserTap", true)
                        }
                        sendPushEnvelope(out)
                    }
                }
            }
        }
    }

    /**
     * Handles an authenticated `KILL_SWITCH_TRIGGERED` push from the Windows PC daemon.
     * Immediately engages `DeviceElectionLock`, fails all pending RPCs, records the event in
     * `ZeroTouchTunnelSnapshot`, and permanently blocks `OtavSelfHealingFsm` from retrying.
     */
    fun handleVerifiedRemoteKillSwitchEvent(
        reason: String,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        DeviceElectionLock.engageKillSwitch()
        val failJson = JSONObject().apply {
            put("ok", false)
            put("killedByUser", true)
            put("killReason", reason)
            put("error", "KILL_SWITCH_TRIGGERED ($reason): $detail".trim())
        }
        pendingRpc.keys().toList().forEach { key ->
            pendingRpc.remove(key)?.complete(failJson)
        }
        val event = PcKillSwitchEvent(reason = reason, timestampMs = nowMs, detail = detail)
        _snapshot.value = _snapshot.value.copy(
            lastKillSwitchEvent = event,
            statusDetail = "PC Kill-Switch triggered ($reason) — automation halted."
        )
        runCatching {
            LearnedPcSkillRepository.getInstance(appContext).recordAudit(
                PcActionAuditRecord(
                    auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                    goalSummary = "PC Kill-Switch ($reason)",
                    capabilityId = "#108",
                    domain = PcCapabilityDomain.HYBRID_UIA_VISION_SKILL.wireValue,
                    riskTier = PcRiskTier.TIER_A_AUTO.wireValue,
                    executionChannel = PcExecutionChannel.NATIVE_API.wireValue,
                    outcomeStatus = "KILLED",
                    safetyReason = "KILL_SWITCH_TRIGGERED:$reason ${detail.take(120)}".trim(),
                    durationMs = 1L,
                    killedByUser = true,
                    createdAtMs = nowMs
                ),
                nowMs = nowMs
            )
        }
    }

    private fun markConnectedForState(creds: PcTunnelCredentials, layer: PcDiscoveryLayer, rttMs: Long) {
        connectingFlag.set(false)
        handshakeAuthenticated = true
        backoffAttempt.set(0)
        discoveryEngine.stopActiveDiscoveryBurst()
        _snapshot.value = _snapshot.value.copy(
            isPaired = true,
            deviceId = creds.deviceId,
            deviceName = creds.deviceName,
            state = PcTunnelConnectionState.CONNECTED,
            activeDiscoveryLayer = layer,
            resolvedIp = creds.lastKnownIp,
            wssPort = creds.wssPort,
            rttLatencyMs = rttMs,
            certPinPreview = creds.shortCertPinPreview,
            killSwitchTriggerKey = creds.killSwitchKey,
            statusDetail = "Connected · E2EE Local (${creds.lastKnownIp}, ${rttMs}ms)"
        )

        // Trigger silent idempotent auto-sync immediately + every 5 minutes while connected
        runCatching { onWave5Connected?.invoke() }
        periodicSyncJob?.cancel()
        periodicSyncJob = scope.launch {
            runCatching { onConnectedAutoSync?.invoke() }
            while (isActive && handshakeAuthenticated) {
                delay(PERIODIC_CONNECTED_SYNC_MS)
                if (handshakeAuthenticated) {
                    runCatching { onConnectedAutoSync?.invoke() }
                }
            }
        }
    }

    internal fun isTerminalAuthOrPinFailure(t: Throwable?, httpCode: Int = 0): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is javax.net.ssl.SSLPeerUnverifiedException || cur is java.security.cert.CertificateException) {
                return true
            }
            val msg = cur.message.orEmpty().lowercase()
            if (msg.contains("certificate pinning") || msg.contains("pin mismatch") || msg.contains("401") || msg.contains("403")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    internal fun handleTerminalAuthOrPinFailure(reason: String) {
        connectingFlag.set(false)
        handshakeAuthenticated = false
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeWebSocket = null
        discoveryEngine.stopActiveDiscoveryBurst()
        runCatching { onWave5Disconnected?.invoke(reason) }

        val errJson = JSONObject().apply {
            put("ok", false)
            put("authFailed", true)
            put("error", "Authentication / certificate pin mismatch ($reason) — Re-Pair PC in Settings")
        }
        pendingRpc.keys().toList().forEach { key ->
            pendingRpc.remove(key)?.complete(errJson)
        }
        _snapshot.value = _snapshot.value.copy(
            state = PcTunnelConnectionState.OFFLINE,
            statusDetail = "Authentication / certificate pin mismatch — Re-Pair PC in Settings"
        )
    }

    internal fun handleSocketDisconnected(reason: String) {
        connectingFlag.set(false)
        handshakeAuthenticated = false
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        activeWebSocket = null
        runCatching { onWave5Disconnected?.invoke(reason) }

        val errJson = JSONObject().apply {
            put("ok", false)
            put("error", "PC tunnel disconnected ($reason)")
        }
        pendingRpc.keys().toList().forEach { key ->
            pendingRpc.remove(key)?.complete(errJson)
        }

        if (credentials == null) {
            _snapshot.value = _snapshot.value.copy(
                isPaired = false,
                state = PcTunnelConnectionState.UNPAIRED
            )
            return
        }
        if (reason == "server_hmac_rejected" || reason == "closed_4003" || reason == "closed_4001") {
            handleTerminalAuthOrPinFailure(reason)
            return
        }
        scheduleBatterySafeBackoff(reason)
    }

    /**
     * Battery-safe exponential backoff when PC is powered OFF:
     * `2s -> 5s -> 15s -> 30s -> passive UDP knock listener` (near 0% idle battery drain).
     */
    fun nextBackoffDelayMs(attemptIndex: Int): Long? {
        return if (attemptIndex in backoffScheduleMs.indices) backoffScheduleMs[attemptIndex] else null
    }

    private fun scheduleBatterySafeBackoff(reason: String) {
        val creds = credentials ?: return
        val attempt = backoffAttempt.getAndIncrement()
        val baseDelayMs = nextBackoffDelayMs(attempt)
        discoveryEngine.startPassiveUdpKnockListener(creds)

        if (baseDelayMs == null) {
            // Exhausted active retries: park silently in passive UDP knock listener mode (near 0% drain)
            discoveryEngine.stopActiveDiscoveryBurst()
            _snapshot.value = _snapshot.value.copy(
                state = PcTunnelConnectionState.OFFLINE,
                activeDiscoveryLayer = PcDiscoveryLayer.HOTSPOT_GATEWAY_KNOCK,
                statusDetail = "Standby — listening passively for PC boot knock ($reason)"
            )
            return
        }
        // Wave D: add ±15% jitter to avoid synchronized reconnect storms across Wi-Fi <-> Hotspot flips
        val jitterBound = (baseDelayMs * 0.15).toLong().coerceAtLeast(1L)
        val jitterOffset = kotlin.random.Random.nextLong(-jitterBound, jitterBound + 1L)
        val delayMs = (baseDelayMs + jitterOffset).coerceAtLeast(500L)

        _snapshot.value = _snapshot.value.copy(
            state = PcTunnelConnectionState.BACKOFF,
            statusDetail = "PC offline — retrying in ${delayMs / 1000L}s (passive knock armed)"
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (isActive && !handshakeAuthenticated && credentials != null) {
                attemptConnectToIp(creds, creds.lastKnownIp, creds.wssPort, PcDiscoveryLayer.LAST_KNOWN_IP)
            }
        }
    }

    private fun closeActiveSocket(reason: String) {
        runCatching { activeWebSocket?.close(1000, reason.take(60)) }
        activeWebSocket = null
        handshakeAuthenticated = false
        connectingFlag.set(false)
        runCatching { activeClient?.dispatcher?.executorService?.shutdown() }
        activeClient = null
    }

    fun isConnectedNow(): Boolean = activeWebSocket != null && handshakeAuthenticated

    private suspend fun sendSignedRpc(
        type: String,
        payloadObj: JSONObject,
        timeoutMs: Long = 8_000L
    ): JSONObject? {
        val creds = currentCredentials() ?: return null
        val ws = activeWebSocket
        if (ws == null || !handshakeAuthenticated) {
            triggerZeroTouchReconnect("rpc_requested")
            return null
        }
        val reqId = "rpc_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val ts = System.currentTimeMillis() / 1000L
        val payloadStr = payloadObj.toString()
        val mac = PcTunnelCrypto.signEnvelopePayload(creds.token, reqId, ts, payloadStr)
        val envelope = JSONObject().apply {
            put("type", type)
            put("requestId", reqId)
            put("deviceId", creds.deviceId)
            put("ts", ts)
            put("payload", payloadStr)
            put("hmac", mac)
        }
        if (pendingRpc.size >= MAX_PENDING_RPC) {
            JarvisPipelineDiagnostics.recordNonFatal(
                "ZeroTouchPcTunnel",
                "RPC backpressure: pendingRpc reached cap ($MAX_PENDING_RPC)"
            )
            return null
        }
        val deferred = CompletableDeferred<JSONObject>()
        pendingRpc[reqId] = deferred
        val sent = runCatching { ws.send(envelope.toString()) }.getOrDefault(false)
        if (!sent) {
            pendingRpc.remove(reqId)
            return null
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: run {
                pendingRpc.remove(reqId)
                null
            }
    }

    override suspend fun executeStep(
        step: PcPlannedStep,
        channelOverride: PcExecutionChannel
    ): PcStepExecutionResult {
        val startedMs = System.currentTimeMillis()
        if (DeviceElectionLock.isKillSwitchEngaged()) {
            return PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = false,
                channelUsed = channelOverride,
                outputSummary = "",
                error = "KILL_SWITCH_TRIGGERED: Aborted before transmit",
                durationMs = 1L
            )
        }
        if (!isConnectedNow()) {
            triggerZeroTouchReconnect("execute_step_offline")
            return PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = false,
                channelUsed = channelOverride,
                outputSummary = "",
                error = "PC_OFFLINE: PC is offline or disconnected — waiting for auto-reconnect.",
                durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            )
        }
        val payload = JSONObject().apply {
            put("method", "tools/call")
            put("capabilityId", step.capability.id)
            put("codeName", step.capability.codeName)
            put("channel", channelOverride.wireValue)
            put("arguments", step.toArgumentsJson())
        }
        val effectiveTimeoutMs = step.capability.timeoutMs.coerceAtMost(8_000L)
        val response = sendSignedRpc("rpc_request", payload, effectiveTimeoutMs)
        val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
        if (response == null) {
            val stillConnected = isConnectedNow()
            return PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = false,
                channelUsed = channelOverride,
                outputSummary = "",
                error = if (stillConnected) {
                    "TIMEOUT: PC did not respond within ${effectiveTimeoutMs}ms."
                } else {
                    "PC_OFFLINE: PC disconnected during command execution."
                },
                durationMs = elapsed
            )
        }
        val ok = response.optBoolean("ok", false)
        val killed = response.optBoolean("killedByUser", false)
        if (killed) {
            DeviceElectionLock.engageKillSwitch()
        }
        return PcStepExecutionResult(
            capabilityId = step.capability.id,
            codeName = step.capability.codeName,
            success = ok,
            channelUsed = channelOverride,
            outputSummary = response.optString("message", "").ifBlank { if (ok) "Completed" else "" },
            error = if (ok) "" else response.optString("error", "PC command failed"),
            durationMs = elapsed,
            verifiedByObservation = ok
        )
    }

    override suspend fun executeSpeculativeBatch(
        steps: List<PcPlannedStep>
    ): List<PcStepExecutionResult>? {
        if (steps.isEmpty()) return emptyList()
        val startedMs = System.currentTimeMillis()
        val stepsArr = JSONArray()
        for (step in steps) {
            stepsArr.put(
                JSONObject().apply {
                    put("capabilityId", step.capability.id)
                    put("codeName", step.capability.codeName)
                    put("channel", step.capability.executionChannel.wireValue)
                    put("arguments", step.toArgumentsJson())
                }
            )
        }
        val payload = JSONObject().apply {
            put("method", "tools/batch")
            put("steps", stepsArr)
        }
        val response = sendSignedRpc(
            type = "rpc_request",
            payloadObj = payload,
            timeoutMs = steps.sumOf { it.capability.timeoutMs }.coerceIn(8_000L, 45_000L)
        ) ?: return null
        if (response.optBoolean("killedByUser", false)) {
            DeviceElectionLock.engageKillSwitch()
            return null
        }
        val resultsArr = response.optJSONArray("results") ?: return null
        val totalMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
        return buildList<PcStepExecutionResult> {
            for (i in 0 until steps.size) {
                val step: PcPlannedStep = steps[i]
                val item: JSONObject? = resultsArr.optJSONObject(i)
                val ok: Boolean = item?.optBoolean("ok", false) ?: false
                val msg: String = item?.optString("message", "").orEmpty()
                val err: String = item?.optString("error", "").orEmpty()
                add(
                    PcStepExecutionResult(
                        capabilityId = step.capability.id,
                        codeName = step.capability.codeName,
                        success = ok,
                        channelUsed = step.capability.executionChannel,
                        outputSummary = if (msg.isNotBlank()) msg else if (ok) "Batch step completed" else "",
                        error = if (ok) "" else if (err.isNotBlank()) err else "Batch step failed",
                        durationMs = (totalMs / steps.size.coerceAtLeast(1)).coerceAtLeast(1L),
                        verifiedByObservation = ok
                    )
                )
            }
        }
    }

    override suspend fun sendEmergencyKill(reason: String): Boolean {
        val payload = JSONObject().apply {
            put("method", "kill_switch/trigger")
            put("reason", reason)
        }
        val resp = sendSignedRpc("rpc_request", payload, timeoutMs = 4_000L)
        _snapshot.value = _snapshot.value.copy(
            lastKillSwitchEvent = PcKillSwitchEvent(
                reason = reason,
                timestampMs = System.currentTimeMillis(),
                detail = if (resp?.optBoolean("ok", false) == true) "Confirmed by PC daemon" else "Local abort engaged"
            )
        )
        return resp?.optBoolean("ok", false) == true
    }

    override suspend fun sendKillSwitchConfig(triggerKey: PcKillSwitchTriggerKey): Boolean {
        val creds = currentCredentials()
        if (creds != null) {
            val updated = creds.copy(killSwitchKey = triggerKey)
            credentials = updated
            runCatching { JarvisAutonomousDatabase.getInstance(appContext).savePcTunnelCredentials(updated) }
        }
        _snapshot.value = _snapshot.value.copy(killSwitchTriggerKey = triggerKey)
        val payload = JSONObject().apply {
            put("method", "kill_switch/config")
            put("triggerKey", triggerKey.wireValue)
        }
        val resp = sendSignedRpc("rpc_request", payload, timeoutMs = 4_000L)
        return resp?.optBoolean("ok", false) == true
    }

    override suspend fun sendDeltaSync(deltaJson: String): String? {
        val payload = runCatching { JSONObject(deltaJson) }.getOrNull() ?: return null
        val resp = sendSignedRpc("sync_request", payload, timeoutMs = 6_000L) ?: return null
        return resp.toString()
    }

    /**
     * JARVIS V6 — Pushes unified One-Soul state (3-language mode/register, mood, bond stage,
     * Opinions/Parked vault snapshot) over the signed E2EE WSS tunnel to the Windows PC daemon.
     */
    suspend fun sendOneSoulSync(payloadJson: String): Boolean {
        val payload = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return false
        val resp = sendSignedRpc("one_soul_sync", payload, timeoutMs = 5_000L)
        return resp?.optBoolean("ok", false) == true
    }

    /**
     * JARVIS V7 — Direct signed E2EE WSS invocation for Executive Studio (#115..#119) and core capabilities.
     */
    suspend fun invokeCapabilityAction(
        action: String,
        args: JSONObject = JSONObject(),
        timeoutMs: Long = 20_000L
    ): JSONObject? {
        val cap = PcCapabilityRegistry.findByCodeName(action)
        val payload = JSONObject().apply {
            put("method", "tools/call")
            put("capabilityId", cap?.id ?: 0)
            put("codeName", action)
            put("channel", PcExecutionChannel.NATIVE_API.wireValue)
            put("arguments", args)
        }
        return sendSignedRpc("rpc_request", payload, timeoutMs = timeoutMs)
    }

    /**
     * JARVIS V7.5 Sky-Mode — Direct signed E2EE WSS RPC for `sky_*` methods
     * (`sky_youtube_play`, `sky_youtube_control`, `sky_youtube_state`).
     */
    suspend fun sendSkyRpc(
        method: String,
        args: JSONObject = JSONObject(),
        timeoutMs: Long = 8_000L
    ): JSONObject? {
        val payload = JSONObject().apply {
            put("method", method)
            val keys = args.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, args.opt(k))
            }
        }
        return sendSignedRpc("rpc_request", payload, timeoutMs = timeoutMs)
    }

    /**
     * Fire-and-forget signed Wave 5 push envelope (`one_soul_sync`, `sky_handoff_teleport`,
     * `sky_handoff_ack`, `sky_execute_ritual`, `sky_task_watcher_*`, `sky_approval_response`).
     */
    fun sendPushEnvelope(payloadObj: JSONObject): Boolean {
        val creds = currentCredentials() ?: return false
        val ws = activeWebSocket ?: return false
        if (!handshakeAuthenticated) return false
        val envType = payloadObj.optString("type", "rpc_request").ifBlank { "rpc_request" }
        val wireType = when (envType) {
            "one_soul_sync",
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_API_KEY_SYNC,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_API_KEY_REVOKE,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_CLAIM,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_RELEASE,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_HANDOFF -> envType
            else -> "rpc_request"
        }
        val reqId = "w5_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val ts = System.currentTimeMillis() / 1000L
        val payloadStr = payloadObj.toString()
        val mac = PcTunnelCrypto.signEnvelopePayload(creds.token, reqId, ts, payloadStr)
        val envelope = JSONObject().apply {
            put("type", wireType)
            put("requestId", reqId)
            put("deviceId", creds.deviceId)
            put("ts", ts)
            put("payload", payloadStr)
            put("hmac", mac)
        }
        return runCatching { ws.send(envelope.toString()) }.getOrDefault(false)
    }

    fun enqueueOrSendPriorityAction(
        action: String,
        args: JSONObject = JSONObject()
    ): Boolean {
        if (currentCredentials() == null) return false
        scope.launch {
            runCatching {
                invokeCapabilityAction(action = action, args = args, timeoutMs = 10_000L)
            }
        }
        return true
    }

    fun updateGuardianStatus(
        networkCallbackRegistered: Boolean? = null,
        bootReceiverArmed: Boolean? = null,
        lastWorkerHeartbeatMs: Long? = null,
        batteryUnrestricted: Boolean? = null
    ) {
        val cur = _snapshot.value
        _snapshot.value = cur.copy(
            networkCallbackRegistered = networkCallbackRegistered ?: cur.networkCallbackRegistered,
            bootReceiverArmed = bootReceiverArmed ?: cur.bootReceiverArmed,
            lastWorkerHeartbeatMs = lastWorkerHeartbeatMs ?: cur.lastWorkerHeartbeatMs,
            batteryUnrestricted = batteryUnrestricted ?: cur.batteryUnrestricted
        )
    }

    fun updateSyncTelemetry(
        lastSyncMs: Long,
        syncedSkillsCount: Int,
        pendingQueueCount: Int
    ) {
        _snapshot.value = _snapshot.value.copy(
            lastSyncMs = lastSyncMs,
            syncedSkillsCount = syncedSkillsCount,
            pendingQueueCount = pendingQueueCount
        )
    }

    fun updateHealthTelemetry(telemetry: PcHealthTelemetry) {
        _snapshot.value = _snapshot.value.copy(pcHealth = telemetry)
    }

    companion object {
        private const val PERIODIC_CONNECTED_SYNC_MS: Long = 5L * 60_000L
        private const val MAX_PENDING_RPC: Int = 64

        @Volatile
        private var INSTANCE: ZeroTouchPcTunnel? = null

        fun getInstance(context: Context): ZeroTouchPcTunnel {
            val appCtx = context.applicationContext
            val existing = INSTANCE
            if (existing != null && existing.appContext === appCtx) return existing
            return synchronized(this) {
                val cur = INSTANCE
                if (cur != null && cur.appContext === appCtx) {
                    cur
                } else {
                    ZeroTouchPcTunnel(appCtx).also { INSTANCE = it }
                }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE?.closeActiveSocket("test_reset")
                INSTANCE?.discoveryEngine?.stopAll()
                INSTANCE = null
            }
        }
    }
}
