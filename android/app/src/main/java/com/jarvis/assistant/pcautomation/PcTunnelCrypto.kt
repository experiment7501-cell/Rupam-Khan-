package com.jarvis.assistant.pcautomation

import android.util.Base64 as AndroidBase64
import java.util.Base64 as JavaBase64
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509TrustManager

/**
 * Verified incoming PC-to-Gateway or LAN signed UDP knock packet.
 */
data class VerifiedUdpKnock(
    val deviceId: String,
    val senderIp: String,
    val wssPort: Int,
    val timestampSec: Long,
    val nonce: String
)

/**
 * JARVIS V5.6 — Direct Local LAN E2EE Cryptography, IP-Agnostic SPKI Certificate Pinning,
 * Mutual HMAC-SHA256 Anti-Replay (`<= 30s`), and Signed UDP Discovery Packet Engine.
 *
 * Strictly enforces:
 * - Zero Tailscale (`100.64.0.0/10`, `*.ts.net`), zero cloud relays, zero public internet hosts.
 * - Constant-time exact SHA-256 SPKI pin verification on every TLS handshake.
 * - Strict `<= 30s` timestamp window + single-use nonce anti-replay ledger for WSS & UDP packets.
 */
object PcTunnelCrypto {

    const val MAX_ANTI_REPLAY_SKEW_SECONDS: Long = 30L
    private const val MAX_REPLAY_NONCES: Int = 512

    private val secureRandom = SecureRandom()
    private val replayLock = Any()
    private val seenNonces = LinkedHashMap<String, Long>(256, 0.75f, false)

    /**
     * Permits ONLY direct RFC1918 local LAN / Mobile Hotspot IPv4 addresses or localhost.
     * Explicitly rejects public internet hosts, CGNAT/VPN ranges (`100.64.0.0/10`), and domain relays.
     */
    fun isDirectLocalLanHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase()
        if (host.isBlank()) return false
        if (host == "localhost" || host == "127.0.0.1") return true

        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 127 -> true // loopback
            a == 10 -> true // RFC1918 10.0.0.0/8
            a == 172 && b in 16..31 -> true // RFC1918 172.16.0.0/12
            a == 192 && b == 168 -> true // RFC1918 192.168.0.0/16
            else -> false // Explicitly rejects public IPs & CGNAT (100.64.0.0/10)
        }
    }

    private fun decodeBase64Safe(input: String): ByteArray? {
        return runCatching {
            JavaBase64.getDecoder().decode(input)
        }.recoverCatching {
            AndroidBase64.decode(input, AndroidBase64.DEFAULT)
        }.getOrNull()
    }

    private fun encodeBase64NoWrapSafe(bytes: ByteArray): String {
        return runCatching {
            JavaBase64.getEncoder().encodeToString(bytes)
        }.recoverCatching {
            AndroidBase64.encodeToString(bytes, AndroidBase64.NO_WRAP)
        }.getOrDefault("")
    }

    fun normalizeCertPin(rawPin: String): String? {
        val trimmed = rawPin.trim()
        if (trimmed.isBlank()) return null
        val body = if (trimmed.startsWith("sha256/", ignoreCase = true)) {
            trimmed.substring(7).trim()
        } else {
            trimmed
        }
        val std = body.replace('-', '+').replace('_', '/').replace(' ', '+')
        val padded = std + "=".repeat((4 - std.length % 4) % 4)
        val decoded = decodeBase64Safe(padded) ?: return null
        if (decoded.size != 32) return null
        val canonicalB64 = encodeBase64NoWrapSafe(decoded)
        if (canonicalB64.isBlank()) return null
        return "sha256/$canonicalB64"
    }

    fun computeSpkiSha256Pin(cert: X509Certificate): String {
        val spkiBytes = cert.publicKey.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(spkiBytes)
        return "sha256/${encodeBase64NoWrapSafe(digest)}"
    }

    fun verifyCertificatePin(cert: X509Certificate, expectedCertPin: String): Boolean {
        val expectedNorm = normalizeCertPin(expectedCertPin) ?: return false
        val actualNorm = computeSpkiSha256Pin(cert)
        return MessageDigest.isEqual(
            expectedNorm.toByteArray(Charsets.UTF_8),
            actualNorm.toByteArray(Charsets.UTF_8)
        )
    }

    /**
     * Creates an IP-agnostic Certificate-Pinned `X509TrustManager` that accepts a peer certificate
     * IF AND ONLY IF its exact SHA-256 SPKI fingerprint matches `expectedCertPin`.
     */
    fun createPinnedTrustManager(expectedCertPin: String): X509TrustManager {
        val normalizedPin = normalizeCertPin(expectedCertPin)
            ?: throw IllegalArgumentException("Invalid SHA-256 certPin")
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client auth not supported on Android client TrustManager")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Empty server certificate chain")
                }
                val leaf = chain[0]
                if (!verifyCertificatePin(leaf, normalizedPin)) {
                    throw CertificateException("SPKI certificate pin mismatch (possible MITM rejected)")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    /**
     * Creates an IP-agnostic `HostnameVerifier` that allows RFC1918/loopback IP changes
     * across Home Wi-Fi and Mobile Hotspot while strictly re-verifying the peer SPKI pin.
     */
    fun createPinnedHostnameVerifier(expectedCertPin: String): HostnameVerifier {
        val normalizedPin = normalizeCertPin(expectedCertPin)
            ?: throw IllegalArgumentException("Invalid SHA-256 certPin")
        return HostnameVerifier { hostname, session ->
            if (!isDirectLocalLanHost(hostname)) return@HostnameVerifier false
            val peerCerts = runCatching { session.peerCertificates }.getOrNull()
                ?: return@HostnameVerifier false
            val leaf = peerCerts.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            verifyCertificatePin(leaf, normalizedPin)
        }
    }

    fun buildPinnedOkHttpClient(
        expectedCertPin: String,
        connectTimeoutMs: Long = 3_500L,
        readTimeoutMs: Long = 0L,
        pingIntervalSec: Long = 15L
    ): OkHttpClient {
        val trustManager = createPinnedTrustManager(expectedCertPin)
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), secureRandom)
        }
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(createPinnedHostnameVerifier(expectedCertPin))
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(10_000L, TimeUnit.MILLISECONDS)
            .pingInterval(pingIntervalSec, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun generateNonceHex(byteLen: Int = 16): String {
        val buf = ByteArray(byteLen.coerceIn(8, 32))
        secureRandom.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    fun hmacSha256Hex(secret: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEqualsHex(a: String, b: String): Boolean {
        val left = a.trim().lowercase().toByteArray(Charsets.UTF_8)
        val right = b.trim().lowercase().toByteArray(Charsets.UTF_8)
        return left.isNotEmpty() && MessageDigest.isEqual(left, right)
    }

    /**
     * Computes mutual WSS handshake MAC over `jarvis-wss-v56|role|deviceId|clientNonce|serverNonce|epochSec`.
     */
    fun computeHandshakeMac(
        token: String,
        role: String,
        deviceId: String,
        clientNonce: String,
        serverNonce: String,
        epochSeconds: Long
    ): String {
        val canonical = "jarvis-wss-v56|$role|$deviceId|$clientNonce|$serverNonce|$epochSeconds"
        return hmacSha256Hex(token, canonical)
    }

    /**
     * Verifies mutual WSS handshake MAC with strict `<= 30s` timestamp window and single-use nonce tracking.
     */
    fun verifyHandshakeMac(
        token: String,
        role: String,
        deviceId: String,
        clientNonce: String,
        serverNonce: String,
        epochSeconds: Long,
        providedMacHex: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
        maxSkewSeconds: Long = MAX_ANTI_REPLAY_SKEW_SECONDS,
        trackReplay: Boolean = true
    ): Boolean {
        if (token.isBlank() || clientNonce.length < 16 || serverNonce.length < 16) return false
        if (kotlin.math.abs(nowEpochSeconds - epochSeconds) > maxSkewSeconds) return false
        val expected = computeHandshakeMac(token, role, deviceId, clientNonce, serverNonce, epochSeconds)
        if (!constantTimeEqualsHex(expected, providedMacHex)) return false
        if (!trackReplay) return true
        return consumeReplayNonce("ws|$role|$clientNonce|$serverNonce|$epochSeconds", nowEpochSeconds)
    }

    /**
     * Builds a signed UDP Knock packet (contains ZERO plaintext secrets).
     */
    fun buildSignedUdpKnockPacket(
        deviceId: String,
        wssPort: Int,
        token: String,
        epochSeconds: Long = System.currentTimeMillis() / 1000L,
        nonce: String = generateNonceHex(12)
    ): ByteArray {
        val canonical = "jarvis-knock-v56|$deviceId|$wssPort|$epochSeconds|$nonce"
        val sig = hmacSha256Hex(token, canonical)
        val json = JSONObject().apply {
            put("type", "jarvis_pc_knock_v56")
            put("deviceId", deviceId)
            put("wssPort", wssPort)
            put("ts", epochSeconds)
            put("nonce", nonce)
            put("hmac", sig)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Verifies a signed UDP Knock packet from a LAN/Hotspot sender IP with strict HMAC + `<= 30s` anti-replay.
     */
    fun verifySignedUdpKnockPacket(
        rawBytes: ByteArray,
        senderIp: String,
        expectedDeviceId: String,
        token: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
        maxSkewSeconds: Long = MAX_ANTI_REPLAY_SKEW_SECONDS
    ): VerifiedUdpKnock? {
        if (!isDirectLocalLanHost(senderIp)) return null
        if (rawBytes.isEmpty() || rawBytes.size > 2048) return null
        val obj = runCatching { JSONObject(String(rawBytes, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (obj.optString("type") != "jarvis_pc_knock_v56") return null
        val deviceId = obj.optString("deviceId", "").trim()
        if (deviceId != expectedDeviceId) return null
        val wssPort = obj.optInt("wssPort", -1)
        if (wssPort !in 1024..65535) return null
        val ts = obj.optLong("ts", 0L)
        if (kotlin.math.abs(nowEpochSeconds - ts) > maxSkewSeconds) return null
        val nonce = obj.optString("nonce", "").trim()
        if (nonce.length < 8) return null
        val providedHmac = obj.optString("hmac", "").trim()
        val canonical = "jarvis-knock-v56|$deviceId|$wssPort|$ts|$nonce"
        val expectedHmac = hmacSha256Hex(token, canonical)
        if (!constantTimeEqualsHex(expectedHmac, providedHmac)) return null
        if (!consumeReplayNonce("udp|$deviceId|$nonce|$ts", nowEpochSeconds)) return null
        return VerifiedUdpKnock(
            deviceId = deviceId,
            senderIp = senderIp.trim(),
            wssPort = wssPort,
            timestampSec = ts,
            nonce = nonce
        )
    }

    /**
     * Builds a signed Layer-4 UDP active discovery ping sent by Android on active Wi-Fi/Hotspot subnets.
     */
    fun buildSignedDiscoveryPingPacket(
        deviceId: String,
        replyPort: Int,
        token: String,
        epochSeconds: Long = System.currentTimeMillis() / 1000L,
        nonce: String = generateNonceHex(12)
    ): ByteArray {
        val canonical = "jarvis-ping-v56|$deviceId|$replyPort|$epochSeconds|$nonce"
        val sig = hmacSha256Hex(token, canonical)
        val json = JSONObject().apply {
            put("type", "jarvis_phone_ping_v56")
            put("deviceId", deviceId)
            put("replyPort", replyPort)
            put("ts", epochSeconds)
            put("nonce", nonce)
            put("hmac", sig)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Signs an outgoing WSS envelope (command or kill-switch event) with HMAC-SHA256.
     */
    fun signEnvelopePayload(token: String, requestId: String, epochSeconds: Long, payloadJson: String): String {
        val canonical = "jarvis-env-v56|$requestId|$epochSeconds|$payloadJson"
        return hmacSha256Hex(token, canonical)
    }

    fun verifyEnvelopePayload(
        token: String,
        requestId: String,
        epochSeconds: Long,
        payloadJson: String,
        providedMacHex: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        if (kotlin.math.abs(nowEpochSeconds - epochSeconds) > MAX_ANTI_REPLAY_SKEW_SECONDS) return false
        val expected = signEnvelopePayload(token, requestId, epochSeconds, payloadJson)
        return constantTimeEqualsHex(expected, providedMacHex)
    }

    private fun consumeReplayNonce(compositeKey: String, nowEpochSeconds: Long): Boolean {
        synchronized(replayLock) {
            val cutoff = nowEpochSeconds - (MAX_ANTI_REPLAY_SKEW_SECONDS * 2L)
            val iter = seenNonces.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.value < cutoff) iter.remove()
            }
            if (seenNonces.containsKey(compositeKey)) return false
            if (seenNonces.size >= MAX_REPLAY_NONCES) {
                seenNonces.entries.firstOrNull()?.let { seenNonces.remove(it.key) }
            }
            seenNonces[compositeKey] = nowEpochSeconds
            return true
        }
    }

    fun clearReplayCacheForTesting() {
        synchronized(replayLock) {
            seenNonces.clear()
        }
    }

    fun assertPinnedPeer(cert: X509Certificate, expectedCertPin: String) {
        if (!verifyCertificatePin(cert, expectedCertPin)) {
            throw SSLPeerUnverifiedException("Peer certificate SPKI pin did not match paired PC fingerprint")
        }
    }
}
