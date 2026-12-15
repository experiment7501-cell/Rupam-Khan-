package com.jarvis.assistant.pcautomation

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovered local endpoint resolved by any of the 4 parallel Zero-Touch discovery layers.
 */
data class DiscoveredPcEndpoint(
    val ip: String,
    val wssPort: Int,
    val layer: PcDiscoveryLayer,
    val discoveredAtMs: Long = System.currentTimeMillis()
)

/**
 * JARVIS V5.6 — 4-Layer Parallel Zero-Touch Auto-Discovery Engine.
 *
 * Solves both Home Wi-Fi Router DHCP changes AND Android Mobile Hotspot mDNS blocking/IP randomization:
 * - Layer 1: Fast Last-Known IP probe (`< 150ms`)
 * - Layer 2: PC-to-Gateway Signed UDP Knock listener bound on `0.0.0.0:47821` (works on Phone Hotspot
 *            because the Android phone IS the Windows PC's default gateway!)
 * - Layer 3: mDNS (`_jarvis-pc._tcp.`) via Android `NsdManager` with safe `WifiManager.MulticastLock`
 * - Layer 4: Scoped Local-Subnet / Hotspot Active Probe across ALL active private `NetworkInterface`s
 *            (`ap0`, `swlan*`, `wlan*`, `softap*`, `rndis*`, etc. — NOT gated solely on `TRANSPORT_WIFI`)
 */
class PcAutoDiscoveryEngine(
    private val appContext: Context,
    private val onEndpointDiscovered: (DiscoveredPcEndpoint) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val udpListening = AtomicBoolean(false)
    private val mdnsRunning = AtomicBoolean(false)

    @Volatile
    private var udpSocket: DatagramSocket? = null
    @Volatile
    private var udpListenerJob: Job? = null
    @Volatile
    private var activeCreds: PcTunnelCredentials? = null
    @Volatile
    private var nsdManager: NsdManager? = null
    @Volatile
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var multicastLock: WifiManager.MulticastLock? = null

    fun startPassiveUdpKnockListener(creds: PcTunnelCredentials) {
        activeCreds = creds
        if (!udpListening.compareAndSet(false, true)) return
        udpListenerJob = scope.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1500
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), creds.discoveryPort))
                }
                udpSocket = socket
                val buffer = ByteArray(2048)
                while (isActive && udpListening.get()) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress?.trim().orEmpty()
                        val payload = packet.data.copyOf(packet.length)
                        val currentCreds = activeCreds ?: continue
                        handleIncomingUdpKnockBytes(
                            rawBytes = payload,
                            senderIp = senderIp,
                            creds = currentCreds
                        )
                    } catch (_: SocketTimeoutException) {
                        // Normal wake loop to check cancellation
                    } catch (e: Exception) {
                        if (udpListening.get()) {
                            JarvisPipelineDiagnostics.recordError(
                                "PcAutoDiscoveryEngine",
                                "UDP knock receive error",
                                e
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError(
                    "PcAutoDiscoveryEngine",
                    "Failed to bind UDP ${creds.discoveryPort} on 0.0.0.0",
                    e
                )
            } finally {
                runCatching { socket?.close() }
                if (udpSocket === socket) udpSocket = null
                udpListening.set(false)
            }
        }
    }

    /**
     * Deterministic entrypoint for verifying an incoming signed UDP knock packet (also used in tests).
     * Rejects unsigned, forged, public-IP, or stale (`> 30s`) packets.
     */
    fun handleIncomingUdpKnockBytes(
        rawBytes: ByteArray,
        senderIp: String,
        creds: PcTunnelCredentials,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): VerifiedUdpKnock? {
        val verified = PcTunnelCrypto.verifySignedUdpKnockPacket(
            rawBytes = rawBytes,
            senderIp = senderIp,
            expectedDeviceId = creds.deviceId,
            token = creds.token,
            nowEpochSeconds = nowEpochSeconds
        ) ?: return null
        onEndpointDiscovered(
            DiscoveredPcEndpoint(
                ip = verified.senderIp,
                wssPort = verified.wssPort,
                layer = PcDiscoveryLayer.HOTSPOT_GATEWAY_KNOCK,
                discoveredAtMs = nowEpochSeconds * 1000L
            )
        )
        return verified
    }

    /**
     * Runs Layer 3 (mDNS via NsdManager + MulticastLock) and Layer 4 (Active signed UDP broadcast
     * probe across all active Wi-Fi AND Hotspot interfaces) for an active discovery window.
     */
    fun triggerActiveDiscoveryBurst(creds: PcTunnelCredentials) {
        activeCreds = creds
        startPassiveUdpKnockListener(creds)
        scope.launch {
            acquireMulticastLockSafely()
            try {
                sendLayer4ActiveSubnetPings(creds)
                startLayer3MdnsDiscovery(creds)
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("PcAutoDiscoveryEngine", "Active discovery burst failed", e)
            }
        }
    }

    /**
     * Layer 4: Enumerates ALL active local network interfaces (`ap0`, `swlan*`, `wlan*`, `softap*`,
     * `rndis*`, etc.) without gating solely on `TRANSPORT_WIFI`, and sends a signed UDP ping to
     * each RFC1918 interface's broadcast address + `255.255.255.255`.
     */
    fun sendLayer4ActiveSubnetPings(creds: PcTunnelCredentials): Int {
        val packetBytes = PcTunnelCrypto.buildSignedDiscoveryPingPacket(
            deviceId = creds.deviceId,
            replyPort = creds.discoveryPort,
            token = creds.token
        )
        val targets = enumerateLocalBroadcastTargets()
        var sentCount = 0
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 600
                for (target in targets) {
                    runCatching {
                        val packet = DatagramPacket(
                            packetBytes,
                            packetBytes.size,
                            target,
                            creds.discoveryPort
                        )
                        sock.send(packet)
                        sentCount++
                    }
                }
            }
        }
        return sentCount
    }

    /**
     * Enumerates active RFC1918 broadcast addresses across Wi-Fi AND Android Mobile Hotspot
     * interfaces (`ap0`, `swlan`, `wlan`, `softap`, `tether`, `rndis`, etc.).
     */
    fun enumerateLocalBroadcastTargets(): List<InetAddress> {
        val targets = linkedSetOf<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!runCatching { nif.isUp }.getOrDefault(false)) continue
                if (runCatching { nif.isLoopback }.getOrDefault(true)) continue
                val name = nif.name.orEmpty().lowercase()
                val looksLocalOrHotspot = name.startsWith("wlan") ||
                    name.startsWith("ap") ||
                    name.startsWith("swlan") ||
                    name.startsWith("softap") ||
                    name.startsWith("tether") ||
                    name.startsWith("rndis") ||
                    name.startsWith("eth") ||
                    name.startsWith("en")
                for (ia in nif.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    val ip = addr.hostAddress ?: continue
                    if (!PcTunnelCrypto.isDirectLocalLanHost(ip)) continue
                    if (looksLocalOrHotspot || PcTunnelCrypto.isDirectLocalLanHost(ip)) {
                        ia.broadcast?.let { targets.add(it) }
                        // Also add derived /24 subnet broadcast for Hotspot interfaces that omit broadcast
                        val parts = ip.split('.')
                        if (parts.size == 4) {
                            runCatching {
                                targets.add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255"))
                            }
                        }
                    }
                }
            }
        }
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        return targets.toList()
    }

    private fun startLayer3MdnsDiscovery(creds: PcTunnelCredentials) {
        if (!mdnsRunning.compareAndSet(false, true)) return
        val mgr = runCatching {
            appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull()
        if (mgr == null) {
            mdnsRunning.set(false)
            return
        }
        nsdManager = mgr
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                val info = serviceInfo ?: return
                if (!info.serviceType.orEmpty().contains(MDNS_SERVICE_TYPE_PREFIX)) return
                runCatching {
                    @Suppress("DEPRECATION")
                    mgr.resolveService(
                        info,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) = Unit
                            override fun onServiceResolved(resolved: NsdServiceInfo?) {
                                val r = resolved ?: return
                                val hostIp = r.host?.hostAddress?.trim().orEmpty()
                                val port = r.port.takeIf { it in 1024..65535 } ?: creds.wssPort
                                if (PcTunnelCrypto.isDirectLocalLanHost(hostIp)) {
                                    onEndpointDiscovered(
                                        DiscoveredPcEndpoint(
                                            ip = hostIp,
                                            wssPort = port,
                                            layer = PcDiscoveryLayer.MDNS
                                        )
                                    )
                                }
                            }
                        }
                    )
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) {
                mdnsRunning.set(false)
                releaseMulticastLockSafely()
            }

            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                mdnsRunning.set(false)
                releaseMulticastLockSafely()
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                mdnsRunning.set(false)
                releaseMulticastLockSafely()
            }
        }
        nsdDiscoveryListener = listener
        runCatching {
            mgr.discoverServices(MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            mdnsRunning.set(false)
            releaseMulticastLockSafely()
        }
    }

    fun stopActiveDiscoveryBurst() {
        val mgr = nsdManager
        val listener = nsdDiscoveryListener
        if (mgr != null && listener != null && mdnsRunning.getAndSet(false)) {
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
        nsdDiscoveryListener = null
        releaseMulticastLockSafely()
    }

    fun stopAll() {
        stopActiveDiscoveryBurst()
        udpListening.set(false)
        runCatching { udpSocket?.close() }
        udpSocket = null
        udpListenerJob?.cancel()
        udpListenerJob = null
        activeCreds = null
    }

    private fun acquireMulticastLockSafely() {
        runCatching {
            val wifiMgr = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return
            val existing = multicastLock
            val lock = existing ?: wifiMgr.createMulticastLock("jarvis_v56_pc_discovery_lock").apply {
                setReferenceCounted(false)
                multicastLock = this
            }
            if (!lock.isHeld) {
                lock.acquire()
            }
        }
    }

    private fun releaseMulticastLockSafely() {
        runCatching {
            val lock = multicastLock
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        }
    }

    companion object {
        const val MDNS_SERVICE_TYPE: String = "_jarvis-pc._tcp."
        private const val MDNS_SERVICE_TYPE_PREFIX: String = "_jarvis-pc"
    }
}
