package com.jarvis.assistant.pcautomation

import android.util.Base64
import com.jarvis.assistant.companion.PcBridgeInstallerGenerator
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Transport abstraction enabling deterministic Robolectric testing without live sockets.
 */
fun interface PcBridgeTransport {
    suspend fun executeStep(
        baseUrl: String,
        secret: String,
        step: PcPlannedStep,
        channelOverride: PcExecutionChannel
    ): PcStepExecutionResult
}

/**
 * JARVIS V5.5 — Hardened Local PC Bridge & MCP-2026 Client.
 *
 * Security Guarantees:
 * 1. **Private-LAN / Loopback / Tailscale Transport Lock**: Cleartext `http://` is strictly
 *    permitted ONLY for loopback (`127.0.0.1` / `localhost`), RFC1918 LAN (`10.x`, `172.16-31.x`,
 *    `192.168.x`), `.local`/`.lan`, or Tailscale (`100.64.0.0/10` / `*.ts.net`). Any public-internet
 *    `http://` URL is rejected before opening a socket.
 * 2. **AES-256-GCM Application-Layer E2EE**: When paired with a 256-bit shared secret, MCP-2026
 *    payloads are encrypted with a key derived via `SHA-256("jarvis-v55-e2ee:" + secret)` and a
 *    fresh 96-bit random IV per request (`{"e2ee":"aes-256-gcm-v1","iv":"...","ct":"..."}`).
 * 3. **HMAC-SHA256 Mutual Auth & Replay Protection**: Every signed request carries
 *    `X-Jarvis-Timestamp` (epoch seconds), `X-Jarvis-Nonce` (unique per call), and
 *    `X-Jarvis-Signature = HMAC_SHA256(secret, "$ts.$nonce.$wireBody")`, verified in constant time.
 */
class PcBridgeClient(
    private val okHttp: OkHttpClient = defaultHttpClient(),
    private val legacyFallbackClient: PcCompanionClient? = null,
    private val enableE2ee: Boolean = true
) : PcBridgeTransport {

    private val rpcCounter = AtomicInteger(1)

    override suspend fun executeStep(
        baseUrl: String,
        secret: String,
        step: PcPlannedStep,
        channelOverride: PcExecutionChannel
    ): PcStepExecutionResult = withContext(Dispatchers.IO) {
        val startedMs = System.currentTimeMillis()
        val normalizedUrl = validateAndNormalizeTransportUrl(baseUrl)
            ?: return@withContext PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = false,
                channelUsed = channelOverride,
                outputSummary = "",
                error = "Blocked insecure cleartext PC URL (only loopback, private LAN, Tailscale, or HTTPS allowed).",
                durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            )

        val rpcPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcCounter.getAndIncrement())
            put("method", "tools/call")
            put(
                "params",
                JSONObject().apply {
                    put("name", step.capability.codeName)
                    put("capabilityId", step.capability.id)
                    put("channel", channelOverride.wireValue)
                    put("riskTier", step.capability.riskTier.wireValue)
                    put("arguments", step.toArgumentsJson())
                }
            )
        }

        val outcome = postSignedMcpJson(
            normalizedBaseUrl = normalizedUrl,
            path = "/mcp",
            secret = secret,
            plainJsonPayload = rpcPayload.toString(),
            timeoutMs = step.capability.timeoutMs
        )
        val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)

        if (outcome.ok) {
            val parsed = PcCompanionClient.parseMcpCallOutcome(outcome.body)
            val respObj = parsed?.responseJson
            val isOk = respObj?.optBoolean("ok", true) ?: true
            val msg = respObj?.optString("message", "")
                ?.ifBlank { respObj.optString("output", "Executed on PC") }
                .orEmpty()
                .ifBlank { "Executed ${step.capability.title}" }
            return@withContext PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = isOk,
                channelUsed = channelOverride,
                outputSummary = msg,
                error = if (isOk) "" else respObj?.optString("error", msg).orEmpty(),
                durationMs = elapsed,
                verifiedByObservation = respObj?.optBoolean("verified", isOk) ?: isOk,
                screenshotBase64 = parsed?.screenshotBase64
            )
        }

        // Clean fallback to legacy v4.4 jarvis_os_bridge.py if server returned 404/501 or lacked V5.5 E2EE
        if (legacyFallbackClient != null && (outcome.httpCode == 400 || outcome.httpCode == 404 || outcome.httpCode == 501)) {
            val legacyJson = legacyFallbackClient.executeTool(
                baseUrl = normalizedUrl,
                token = secret,
                toolName = step.capability.codeName,
                arguments = step.toArgumentsJson()
            )
            val legacyOk = legacyJson.optBoolean("ok", false)
            return@withContext PcStepExecutionResult(
                capabilityId = step.capability.id,
                codeName = step.capability.codeName,
                success = legacyOk,
                channelUsed = channelOverride,
                outputSummary = legacyJson.optString("message", ""),
                error = if (legacyOk) "" else legacyJson.optString("error", "Legacy bridge execution failed"),
                durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                verifiedByObservation = legacyOk
            )
        }

        PcStepExecutionResult(
            capabilityId = step.capability.id,
            codeName = step.capability.codeName,
            success = false,
            channelUsed = channelOverride,
            outputSummary = "",
            error = outcome.error.ifBlank { "PC daemon HTTP ${outcome.httpCode}" },
            durationMs = elapsed
        )
    }

    suspend fun executeSpeculativeBatch(
        baseUrl: String,
        secret: String,
        steps: List<PcPlannedStep>
    ): List<PcStepExecutionResult>? = withContext(Dispatchers.IO) {
        if (steps.isEmpty()) return@withContext emptyList()
        val normalizedUrl = validateAndNormalizeTransportUrl(baseUrl) ?: return@withContext null

        val batchArr = JSONArray()
        for (step in steps) {
            batchArr.put(
                JSONObject().apply {
                    put("capabilityId", step.capability.id)
                    put("name", step.capability.codeName)
                    put("channel", step.capability.executionChannel.wireValue)
                    put("arguments", step.toArgumentsJson())
                }
            )
        }

        val rpcPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcCounter.getAndIncrement())
            put("method", "tools/batch")
            put("params", JSONObject().put("steps", batchArr))
        }

        val startedMs = System.currentTimeMillis()
        val outcome = postSignedMcpJson(
            normalizedBaseUrl = normalizedUrl,
            path = "/mcp",
            secret = secret,
            plainJsonPayload = rpcPayload.toString(),
            timeoutMs = steps.sumOf { it.capability.timeoutMs }.coerceIn(8_000L, 45_000L)
        )
        if (!outcome.ok) return@withContext null

        val totalMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
        runCatching<List<PcStepExecutionResult>?> {
            val root = JSONObject(outcome.body)
            val result = root.optJSONObject("result") ?: root
            val resultsArr = result.optJSONArray("results") ?: return@runCatching null
            buildList<PcStepExecutionResult> {
                for (i in 0 until steps.size) {
                    val step: PcPlannedStep = steps[i]
                    val item: JSONObject? = resultsArr.optJSONObject(i)
                    val ok: Boolean = item?.optBoolean("ok", false) ?: false
                    val msg: String = item?.optString("message", "").orEmpty()
                    val err: String = item?.optString("error", "").orEmpty()
                    val outputSummaryText: String = if (msg.isNotBlank()) msg else if (ok) "Batch step completed" else ""
                    val errorText: String = if (ok) "" else if (err.isNotBlank()) err else "Batch step failed"
                    add(
                        PcStepExecutionResult(
                            capabilityId = step.capability.id,
                            codeName = step.capability.codeName,
                            success = ok,
                            channelUsed = step.capability.executionChannel,
                            outputSummary = outputSummaryText,
                            error = errorText,
                            durationMs = (totalMs / steps.size.coerceAtLeast(1)).coerceAtLeast(1L),
                            verifiedByObservation = ok
                        )
                    )
                }
            }
        }.getOrNull()
    }

    suspend fun checkDaemonHealth(
        baseUrl: String,
        secret: String
    ): PcDaemonHealthInfo = withContext(Dispatchers.IO) {
        val startedMs = System.currentTimeMillis()
        val normalizedUrl = validateAndNormalizeTransportUrl(baseUrl)
            ?: return@withContext PcDaemonHealthInfo(
                connected = false,
                error = "Blocked insecure cleartext PC URL (use localhost, private LAN, Tailscale, or HTTPS)."
            )

        val ts = (System.currentTimeMillis() / 1000L).toString()
        val nonce = UUID.randomUUID().toString().replace("-", "").take(16)
        val sig = if (secret.isNotBlank()) computeHmacSignature(secret.trim(), ts, nonce, "") else ""

        val req = Request.Builder()
            .url("$normalizedUrl/health")
            .header("Connection", "keep-alive")
            .apply {
                if (secret.isNotBlank()) {
                    header("X-Bridge-Token", secret.trim())
                    header("X-Jarvis-Timestamp", ts)
                    header("X-Jarvis-Nonce", nonce)
                    header("X-Jarvis-Signature", sig)
                }
            }
            .get()
            .build()

        try {
            okHttp.newCall(req).execute().use { resp ->
                val latency = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext PcDaemonHealthInfo(
                        connected = false,
                        latencyMs = latency,
                        error = "PC daemon HTTP ${resp.code}"
                    )
                }
                val obj = JSONObject(rawBody)
                val modsObj = obj.optJSONObject("optionalModules")
                val modsMap = linkedMapOf<String, Boolean>()
                if (modsObj != null) {
                    val keys = modsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        modsMap[k] = modsObj.optBoolean(k, false)
                    }
                }
                val respSig = resp.header("X-Jarvis-Signature").orEmpty()
                val respTs = resp.header("X-Jarvis-Timestamp").orEmpty()
                val respNonce = resp.header("X-Jarvis-Nonce").orEmpty()
                val hmacOk = secret.isNotBlank() && respSig.isNotBlank() &&
                    verifyHmacSignature(secret.trim(), respTs, respNonce, rawBody, respSig)

                PcDaemonHealthInfo(
                    connected = obj.optBoolean("ok", false) || obj.optString("status") == "ok",
                    daemonVersion = obj.optString("version", obj.optString("daemonVersion", "")),
                    hostname = obj.optString("hostname", ""),
                    platform = obj.optString("platform", ""),
                    e2eeEnabled = obj.optBoolean("e2eeSupported", false),
                    hmacVerified = hmacOk,
                    capabilitiesCount = obj.optInt("capabilitiesCount", 108),
                    optionalModules = modsMap,
                    latencyMs = latency
                )
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("PcBridgeClient", "checkDaemonHealth failed", e)
            PcDaemonHealthInfo(
                connected = false,
                latencyMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                error = e.message ?: "PC daemon unreachable"
            )
        }
    }

    suspend fun sendEmergencyKill(
        baseUrl: String,
        secret: String,
        reason: String = "User emergency kill-switch"
    ): Boolean = withContext(Dispatchers.IO) {
        val normalizedUrl = validateAndNormalizeTransportUrl(baseUrl) ?: return@withContext false
        val payload = JSONObject().apply {
            put("kill", true)
            put("reason", reason.take(160))
            put("timestampMs", System.currentTimeMillis())
        }.toString()
        val outcome = postSignedMcpJson(
            normalizedBaseUrl = normalizedUrl,
            path = "/kill",
            secret = secret,
            plainJsonPayload = payload,
            timeoutMs = 4_000L
        )
        outcome.ok
    }

    private data class SignedHttpOutcome(
        val ok: Boolean,
        val httpCode: Int = 0,
        val body: String = "",
        val error: String = ""
    )

    private fun postSignedMcpJson(
        normalizedBaseUrl: String,
        path: String,
        secret: String,
        plainJsonPayload: String,
        timeoutMs: Long
    ): SignedHttpOutcome {
        val cleanSecret = secret.trim()
        val useE2ee = enableE2ee && cleanSecret.isNotEmpty()
        val wireBody = if (useE2ee) encryptPayload(plainJsonPayload, cleanSecret) else plainJsonPayload
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val nonce = UUID.randomUUID().toString().replace("-", "").take(20)
        val sig = if (cleanSecret.isNotEmpty()) computeHmacSignature(cleanSecret, ts, nonce, wireBody) else ""

        val req = Request.Builder()
            .url("$normalizedBaseUrl$path")
            .header("Connection", "keep-alive")
            .apply {
                if (cleanSecret.isNotEmpty()) {
                    header("X-Bridge-Token", cleanSecret)
                    header("X-Jarvis-Timestamp", ts)
                    header("X-Jarvis-Nonce", nonce)
                    header("X-Jarvis-Signature", sig)
                    if (useE2ee) {
                        header("X-Jarvis-E2EE", E2EE_SCHEME_V1)
                    }
                }
            }
            .post(wireBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val client = okHttp.newBuilder()
            .callTimeout(timeoutMs.coerceIn(3_000L, 45_000L), TimeUnit.MILLISECONDS)
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val rawResp = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return SignedHttpOutcome(
                        ok = false,
                        httpCode = resp.code,
                        body = rawResp,
                        error = "PC daemon returned HTTP ${resp.code}"
                    )
                }
                // Verify response HMAC when daemon signs responses
                val respSig = resp.header("X-Jarvis-Signature").orEmpty()
                if (cleanSecret.isNotEmpty() && respSig.isNotBlank()) {
                    val respTs = resp.header("X-Jarvis-Timestamp").orEmpty()
                    val respNonce = resp.header("X-Jarvis-Nonce").orEmpty()
                    if (!verifyHmacSignature(cleanSecret, respTs, respNonce, rawResp, respSig)) {
                        return SignedHttpOutcome(
                            ok = false,
                            httpCode = resp.code,
                            error = "PC daemon HMAC signature verification failed (possible MITM/tampering)."
                        )
                    }
                }
                // Decrypt response if wrapped in AES-256-GCM envelope
                val finalBody = if (cleanSecret.isNotEmpty() && rawResp.contains("\"$E2EE_SCHEME_V1\"")) {
                    decryptPayload(rawResp, cleanSecret)
                        ?: return SignedHttpOutcome(
                            ok = false,
                            httpCode = resp.code,
                            error = "PC daemon E2EE payload decryption failed (check pairing secret)."
                        )
                } else {
                    rawResp
                }
                SignedHttpOutcome(ok = true, httpCode = resp.code, body = finalBody)
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("PcBridgeClient", "POST $path failed", e)
            SignedHttpOutcome(ok = false, error = e.message ?: "PC daemon unreachable")
        }
    }

    companion object {
        const val E2EE_SCHEME_V1 = "aes-256-gcm-v1"
        private const val E2EE_KDF_DOMAIN = "jarvis-v55-e2ee:"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /**
         * Validates that cleartext `http://` is ONLY ever used for loopback, RFC1918 private LAN,
         * `.local`/`.lan`, or Tailscale (`100.64.0.0/10` / `*.ts.net`). Public hosts require `https://`.
         */
        fun validateAndNormalizeTransportUrl(rawUrl: String): String? {
            val norm = PcBridgeInstallerGenerator.normalizeBridgeUrl(rawUrl)
            if (!norm.ok) return null
            if (norm.url.startsWith("https://", ignoreCase = true)) {
                return norm.url
            }
            return if (norm.isLoopback || norm.isPrivateLan) norm.url else null
        }

        fun deriveAes256KeyBytes(secret: String): ByteArray {
            val material = (E2EE_KDF_DOMAIN + secret.trim()).toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(material)
        }

        fun encryptPayload(plainJson: String, secret: String): String {
            val key = SecretKeySpec(deriveAes256KeyBytes(secret), "AES")
            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ct = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
            return JSONObject().apply {
                put("e2ee", E2EE_SCHEME_V1)
                put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                put("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
            }.toString()
        }

        fun decryptPayload(envelopeJson: String, secret: String): String? {
            return runCatching {
                val obj = JSONObject(envelopeJson)
                if (obj.optString("e2ee") != E2EE_SCHEME_V1) return null
                val iv = Base64.decode(obj.optString("iv"), Base64.NO_WRAP)
                val ct = Base64.decode(obj.optString("ct"), Base64.NO_WRAP)
                if (iv.size != 12 || ct.size < 16) return null
                val key = SecretKeySpec(deriveAes256KeyBytes(secret), "AES")
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            }.getOrNull()
        }

        fun computeHmacSignature(
            secret: String,
            timestampSec: String,
            nonce: String,
            body: String
        ): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.trim().toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val signingInput = "$timestampSec.$nonce.$body".toByteArray(Charsets.UTF_8)
            val digest = mac.doFinal(signingInput)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun verifyHmacSignature(
            secret: String,
            timestampSec: String,
            nonce: String,
            body: String,
            providedSignatureHex: String
        ): Boolean {
            if (secret.isBlank() || providedSignatureHex.isBlank()) return false
            val expected = computeHmacSignature(secret, timestampSec, nonce, body)
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                providedSignatureHex.trim().lowercase().toByteArray(Charsets.UTF_8)
            )
        }
    }
}
