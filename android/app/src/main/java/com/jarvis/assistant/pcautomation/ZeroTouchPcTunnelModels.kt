package com.jarvis.assistant.pcautomation

import androidx.annotation.Keep
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * JARVIS V5.6 — Zero-Touch Local E2EE PC Tunnel Data Models, Pairing Parser & Unified Transport Interface.
 */
@Keep
enum class PcTunnelConnectionState(val label: String) {
    UNPAIRED("Not Paired"),
    DISCOVERING("Discovering PC"),
    CONNECTING("Connecting E2EE"),
    CONNECTED("Connected · E2EE Local"),
    BACKOFF("Standby · Waiting for PC"),
    OFFLINE("Standby · Waiting for PC")
}

@Keep
enum class PcDiscoveryLayer(val label: String) {
    NONE("Idle"),
    LAST_KNOWN_IP("Last-IP Probe"),
    HOTSPOT_GATEWAY_KNOCK("Hotspot Gateway Knock"),
    MDNS("mDNS (_jarvis-pc._tcp)"),
    SUBNET_ACTIVE_PROBE("Subnet Active Probe")
}

@Keep
enum class PcKillSwitchTriggerKey(val wireValue: String, val displayLabel: String) {
    ESCAPE("Escape", "Esc × 2"),
    PAUSE("Pause", "Pause × 2"),
    INSERT("Insert", "Insert × 2"),
    F12("F12", "F12 × 2");

    companion object {
        fun fromWire(raw: String?): PcKillSwitchTriggerKey {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull {
                it.wireValue.lowercase() == clean || it.name.lowercase() == clean
            } ?: ESCAPE
        }
    }
}

@Keep
data class PcKillSwitchEvent(
    val reason: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val detail: String = ""
)

@Keep
data class PcHealthTelemetry(
    val cpuPercent: Float = 0f,
    val ramPercent: Float = 0f,
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val activeWindowTitle: String = "",
    val osLabel: String = "Windows",
    val idleSeconds: Float = 0f,
    val audioBusy: Boolean = false,
    val updatedAtMs: Long = 0L
)

@Keep
data class PcTunnelCredentials(
    val deviceId: String,
    val deviceName: String = "Windows PC",
    val lastKnownIp: String,
    val wssPort: Int = DEFAULT_WSS_PORT,
    val discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
    val token: String,
    val certPin: String,
    val killSwitchKey: PcKillSwitchTriggerKey = PcKillSwitchTriggerKey.ESCAPE,
    val pairedAtMs: Long = System.currentTimeMillis()
) {
    val wssUrl: String
        get() = "wss://$lastKnownIp:$wssPort"

    val shortCertPinPreview: String
        get() {
            val clean = certPin.removePrefix("sha256/")
            return if (clean.length > 16) {
                "sha256/${clean.take(10)}…${clean.takeLast(6)}"
            } else {
                certPin
            }
        }

    companion object {
        const val DEFAULT_WSS_PORT: Int = 8766
        const val DEFAULT_DISCOVERY_PORT: Int = 47821
    }
}

@Keep
data class ZeroTouchTunnelSnapshot(
    val isPaired: Boolean = false,
    val deviceId: String = "",
    val deviceName: String = "",
    val state: PcTunnelConnectionState = PcTunnelConnectionState.UNPAIRED,
    val activeDiscoveryLayer: PcDiscoveryLayer = PcDiscoveryLayer.NONE,
    val resolvedIp: String = "",
    val wssPort: Int = PcTunnelCredentials.DEFAULT_WSS_PORT,
    val rttLatencyMs: Long = -1L,
    val certPinPreview: String = "",
    val networkCallbackRegistered: Boolean = false,
    val bootReceiverArmed: Boolean = false,
    val lastWorkerHeartbeatMs: Long = 0L,
    val batteryUnrestricted: Boolean = false,
    val lastSyncMs: Long = 0L,
    val syncedSkillsCount: Int = 0,
    val pendingQueueCount: Int = 0,
    val killSwitchTriggerKey: PcKillSwitchTriggerKey = PcKillSwitchTriggerKey.ESCAPE,
    val mouseCornerSlamEnabled: Boolean = true,
    val humanMouseTakeoverEnabled: Boolean = true,
    val lastKillSwitchEvent: PcKillSwitchEvent? = null,
    val pcHealth: PcHealthTelemetry = PcHealthTelemetry(),
    val statusDetail: String = "Pair once over local Wi-Fi or Phone Hotspot."
) {
    val isConnected: Boolean
        get() = isPaired && state == PcTunnelConnectionState.CONNECTED

    val consumerStatusPill: String
        get() = when {
            !isPaired -> "Not Paired"
            state == PcTunnelConnectionState.CONNECTED -> "Connected · E2EE Local"
            else -> "Standby · Waiting for PC"
        }
}

@Keep
data class PcPairingParseResult(
    val ok: Boolean,
    val credentials: PcTunnelCredentials? = null,
    val error: String = ""
)

/**
 * Unified V5.6 PC Tunnel Transport contract consumed by `PcAutomationOrchestrator`,
 * `OtavSelfHealingFsm`, `SpeculativeBatchExecutor`, and `PcAutoSyncCoordinator`.
 */
interface PcTunnelTransport {
    suspend fun executeStep(
        step: PcPlannedStep,
        channelOverride: PcExecutionChannel = step.capability.executionChannel
    ): PcStepExecutionResult

    suspend fun executeSpeculativeBatch(
        steps: List<PcPlannedStep>
    ): List<PcStepExecutionResult>? = null

    suspend fun sendEmergencyKill(reason: String = "REMOTE_PHONE_KILL"): Boolean = false

    suspend fun sendKillSwitchConfig(triggerKey: PcKillSwitchTriggerKey): Boolean = false

    suspend fun sendDeltaSync(deltaJson: String): String? = null
}

/**
 * Parses both 1-line `jarvis-pair://v1?...` QR/paste bundles AND explicit
 * `WSS URL + Token + Cert Pin` manual inputs while strictly enforcing:
 * - `wss://` scheme ONLY (rejects `ws://`, `http://`, `https://`)
 * - Direct Local LAN / Phone Hotspot RFC1918 or loopback IP ONLY (zero public IPs, zero Tailscale)
 * - Exact `sha256/<base64_spki>` certificate pin (strict SPKI pinning is NEVER bypassed)
 * - High-entropy pairing token (>= 32 chars)
 */
object PcPairingPayloadParser {

    fun parseQrOrBundle(raw: String, nowMs: Long = System.currentTimeMillis()): PcPairingParseResult {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("jarvis-pair://", ignoreCase = true)) {
            return PcPairingParseResult(
                ok = false,
                error = "Expected a jarvis-pair://v1?... pairing URI."
            )
        }
        val queryStart = trimmed.indexOf('?')
        if (queryStart < 0 || queryStart == trimmed.lastIndex) {
            return PcPairingParseResult(ok = false, error = "Pairing URI is missing parameters.")
        }
        val params = parseQueryParams(trimmed.substring(queryStart + 1))
        val url = params["url"].orEmpty()
        val token = params["token"].orEmpty()
        val certPin = params["certPin"] ?: params["certpin"] ?: params["pin"] ?: ""
        val deviceId = params["deviceId"] ?: params["deviceid"] ?: ""
        val deviceName = params["name"] ?: params["deviceName"] ?: "Windows PC"
        val discoveryPort = params["discoveryPort"]?.toIntOrNull()
            ?: PcTunnelCredentials.DEFAULT_DISCOVERY_PORT
        val killKey = PcKillSwitchTriggerKey.fromWire(params["killKey"])

        return parseManual(
            rawWssUrl = url,
            rawToken = token,
            rawCertPin = certPin,
            rawDeviceId = deviceId,
            rawDeviceName = deviceName,
            discoveryPort = discoveryPort,
            killSwitchKey = killKey,
            nowMs = nowMs
        )
    }

    fun parseManualOrBundle(
        rawUrlOrBundle: String,
        rawToken: String = "",
        rawCertPin: String = "",
        rawDeviceName: String = "Windows PC",
        nowMs: Long = System.currentTimeMillis()
    ): PcPairingParseResult {
        val candidate = rawUrlOrBundle.trim()
        if (candidate.startsWith("jarvis-pair://", ignoreCase = true)) {
            return parseQrOrBundle(candidate, nowMs)
        }
        return parseManual(
            rawWssUrl = candidate,
            rawToken = rawToken,
            rawCertPin = rawCertPin,
            rawDeviceName = rawDeviceName,
            nowMs = nowMs
        )
    }

    fun parseManual(
        rawWssUrl: String,
        rawToken: String,
        rawCertPin: String,
        rawDeviceId: String = "",
        rawDeviceName: String = "Windows PC",
        discoveryPort: Int = PcTunnelCredentials.DEFAULT_DISCOVERY_PORT,
        killSwitchKey: PcKillSwitchTriggerKey = PcKillSwitchTriggerKey.ESCAPE,
        nowMs: Long = System.currentTimeMillis()
    ): PcPairingParseResult {
        val cleanUrl = rawWssUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank()) {
            return PcPairingParseResult(ok = false, error = "Enter your PC wss:// URL or paste a jarvis-pair://v1 string.")
        }
        val uri = runCatching { URI(cleanUrl) }.getOrNull()
            ?: return PcPairingParseResult(ok = false, error = "Invalid WSS URL format.")
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "wss") {
            return PcPairingParseResult(
                ok = false,
                error = "Only encrypted wss:// local URLs are allowed (unencrypted ws:// or http:// is blocked)."
            )
        }
        val host = uri.host?.trim()?.lowercase().orEmpty()
        if (!PcTunnelCrypto.isDirectLocalLanHost(host)) {
            return PcPairingParseResult(
                ok = false,
                error = "Host '$host' must be a direct private LAN or Mobile Hotspot IP (192.168.x.x, 10.x.x.x, 172.16-31.x.x)."
            )
        }
        val port = if (uri.port in 1024..65535) uri.port else PcTunnelCredentials.DEFAULT_WSS_PORT
        val token = rawToken.trim()
        if (token.length < 32 || token.any { it.isWhitespace() }) {
            return PcPairingParseResult(
                ok = false,
                error = "Pairing token must be a valid 256-bit secret (at least 32 non-space characters)."
            )
        }
        val certPin = PcTunnelCrypto.normalizeCertPin(rawCertPin)
            ?: return PcPairingParseResult(
                ok = false,
                error = "Valid SHA-256 certificate pin (sha256/<base64>) is required for strict E2EE pinning."
            )
        val deviceId = rawDeviceId.trim().ifBlank { "pc_${UUID.randomUUID().toString().replace("-", "").take(12)}" }
        val deviceName = rawDeviceName.trim().ifBlank { "Windows PC" }.take(48)
        val safeDiscoveryPort = discoveryPort.coerceIn(1024, 65535)

        return PcPairingParseResult(
            ok = true,
            credentials = PcTunnelCredentials(
                deviceId = deviceId,
                deviceName = deviceName,
                lastKnownIp = host,
                wssPort = port,
                discoveryPort = safeDiscoveryPort,
                token = token,
                certPin = certPin,
                killSwitchKey = killSwitchKey,
                pairedAtMs = nowMs
            )
        )
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = decodeUtf8(pair.substring(0, eq)).trim()
            val value = decodeUtf8(pair.substring(eq + 1)).trim()
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun decodeUtf8(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
}
