package com.jarvis.assistant.pcautomation

import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

@Keep
data class WakeOnLanResult(
    val ok: Boolean,
    val macNormalized: String = "",
    val broadcastAddress: String = "255.255.255.255",
    val port: Int = 9,
    val packetSizeBytes: Int = 0,
    val message: String = ""
)

/**
 * JARVIS V6 — Wake-on-LAN (WoL) 102-Byte Magic Packet Sender.
 *
 * Implements Override #6:
 * - Strictly validates MAC addresses (`AA:BB:CC:DD:EE:FF` or `AA-BB-CC-DD-EE-FF`).
 * - Builds exact 102-byte Magic Packet (`6 x 0xFF` + `16 x 6-byte MAC`).
 * - Executes UDP broadcast port 9 strictly on `Dispatchers.IO` (never touches Main thread).
 */
object WakeOnLanSender {

    const val MAGIC_PACKET_BYTES = 102
    const val DEFAULT_WOL_PORT = 9
    const val DEFAULT_BROADCAST_IP = "255.255.255.255"

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

    fun normalizeMacAddress(rawMac: String?): String? {
        val trimmed = rawMac.orEmpty().trim()
        if (!MAC_REGEX.matches(trimmed)) return null
        return trimmed.replace('-', ':').uppercase()
    }

    fun isValidMacAddress(rawMac: String?): Boolean = normalizeMacAddress(rawMac) != null

    /**
     * Builds the exact 102-byte Wake-on-LAN Magic Packet:
     * 6 bytes of 0xFF followed by 16 repetitions of the 6-byte target MAC address.
     */
    fun buildMagicPacket(rawMac: String): ByteArray {
        val normalized = normalizeMacAddress(rawMac)
            ?: throw IllegalArgumentException("Invalid MAC address format: '$rawMac'")
        val macBytes = normalized.split(":").map { it.toInt(16).toByte() }.toByteArray()
        require(macBytes.size == 6) { "MAC must decode to 6 bytes" }

        val packet = ByteArray(MAGIC_PACKET_BYTES)
        for (i in 0 until 6) {
            packet[i] = 0xFF.toByte()
        }
        for (rep in 0 until 16) {
            System.arraycopy(macBytes, 0, packet, 6 + rep * 6, 6)
        }
        return packet
    }

    /**
     * Dispatches the 102-byte Magic Packet over UDP port 9 strictly on `Dispatchers.IO`.
     */
    suspend fun sendMagicPacket(
        rawMac: String,
        broadcastIp: String = DEFAULT_BROADCAST_IP,
        port: Int = DEFAULT_WOL_PORT,
        udpTransportOverride: ((ByteArray, String, Int) -> Unit)? = null
    ): WakeOnLanResult = withContext(Dispatchers.IO) {
        val normalized = normalizeMacAddress(rawMac)
            ?: return@withContext WakeOnLanResult(
                ok = false,
                message = "Invalid MAC address. Use format AA:BB:CC:DD:EE:FF."
            )
        val packetBytes = buildMagicPacket(normalized)
        val safeBroadcast = broadcastIp.trim().ifEmpty { DEFAULT_BROADCAST_IP }
        val safePort = port.coerceIn(1, 65535)
        try {
            if (udpTransportOverride != null) {
                udpTransportOverride(packetBytes, safeBroadcast, safePort)
            } else {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    val address = InetAddress.getByName(safeBroadcast)
                    val dgram = DatagramPacket(packetBytes, packetBytes.size, address, safePort)
                    socket.send(dgram)
                }
            }
            WakeOnLanResult(
                ok = true,
                macNormalized = normalized,
                broadcastAddress = safeBroadcast,
                port = safePort,
                packetSizeBytes = packetBytes.size,
                message = "Wake-on-LAN magic packet sent to $normalized ($safeBroadcast:$safePort)."
            )
        } catch (e: Exception) {
            WakeOnLanResult(
                ok = false,
                macNormalized = normalized,
                broadcastAddress = safeBroadcast,
                port = safePort,
                packetSizeBytes = packetBytes.size,
                message = "Wake-on-LAN send failed: ${e.message ?: "network error"}"
            )
        }
    }
}
