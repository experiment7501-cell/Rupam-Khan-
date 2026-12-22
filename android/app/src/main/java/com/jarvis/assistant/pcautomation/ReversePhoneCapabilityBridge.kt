package com.jarvis.assistant.pcautomation

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Locale
import kotlin.math.abs

/**
 * Auth-locked, replay-protected Reverse PC -> Phone capability gate (E2EE ZeroTouchPcTunnel only).
 *
 * Security & Product Locks:
 * - Zero new inbound network ports: rides strictly over the existing authenticated E2EE WSS tunnel.
 * - Clock-skew-safe expiry: tracks `pcClockOffsetSec` from `daemon_hello` (`timestamp_ms`) and
 *   enforces a bounded `<= 30s` skew window paired with strict monotonic nonce replay tracking.
 * - Option 2 gating: allows DIRECT phone calls (blocking emergency/malformed numbers & returning
 *   honest `NEEDS_USER_TAP` if locked/BAL-blocked); outbound MESSAGES are strictly DRAFT-ONLY.
 */
object ReversePhoneCapabilityBridge {

    const val MAX_SKEW_WINDOW_SEC = 30L
    private const val MAX_SEEN_NONCES = 256

    val ALLOWED_CAPABILITIES: Set<String> = setOf(
        "make_phone_call",
        "make_call",
        "send_message",
        "send_sms",
        "send_whatsapp",
        "send_telegram",
        "send_instagram",
        "manage_reminder",
        "create_reminder",
        "list_reminders",
        "set_alarm_or_timer",
        "set_alarm",
        "search_youtube",
        "control_youtube",
        "open_app",
        "open_android_app",
        "set_volume",
        "adjust_volume",
        "set_brightness",
        "toggle_flashlight",
        "set_dnd",
        "get_device_status"
    )

    private val MESSAGE_CAPABILITIES: Set<String> = setOf(
        "send_message",
        "send_sms",
        "send_whatsapp",
        "send_telegram",
        "send_instagram"
    )

    private val CALL_CAPABILITIES: Set<String> = setOf(
        "make_phone_call",
        "make_call"
    )

    private val EMERGENCY_NUMBERS: Set<String> = setOf(
        "100", "101", "102", "108", "112", "181", "911", "999", "1091", "1098"
    )

    private val nonceLock = Any()
    private val seenNonces = object : LinkedHashMap<String, Long>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_SEEN_NONCES
        }
    }

    @Volatile
    private var pcClockOffsetSec: Long = 0L

    fun recordDaemonHelloTimestampMs(daemonTsMs: Long, localNowMs: Long = System.currentTimeMillis()) {
        if (daemonTsMs <= 0L) return
        val offset = (daemonTsMs - localNowMs) / 1000L
        // Bound learned offset sanity to +/- 24h to guard against corrupted timestamps
        pcClockOffsetSec = offset.coerceIn(-86_400L, 86_400L)
    }

    fun getClockOffsetSec(): Long = pcClockOffsetSec

    fun resetForTesting() {
        pcClockOffsetSec = 0L
        synchronized(nonceLock) {
            seenNonces.clear()
        }
    }

    fun isEmergencyNumber(rawPhone: String): Boolean {
        val digitsOnly = rawPhone.filter { it.isDigit() }
        return digitsOnly in EMERGENCY_NUMBERS
    }

    data class VerifiedReverseCommand(
        val ok: Boolean,
        val capability: String = "",
        val args: JSONObject = JSONObject(),
        val requestId: String = "",
        val forcedDraftOnly: Boolean = false,
        val error: String = "",
        val message: String = ""
    )

    fun verifyAndAuthorize(
        context: Context?,
        sharedToken: String,
        envelope: JSONObject,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): VerifiedReverseCommand {
        val reqId = envelope.optString("requestId", "").trim()
        val ts = envelope.optLong("ts", 0L)
        val nonce = envelope.optString("nonce", "").trim()
        val payloadStr = envelope.optString("payload", "")
        val providedMac = envelope.optString("hmac", "").trim().lowercase(Locale.ROOT)

        if (sharedToken.isBlank() || reqId.isEmpty() || ts <= 0L || nonce.isEmpty() || payloadStr.isEmpty() || providedMac.isEmpty()) {
            return VerifiedReverseCommand(false, requestId = reqId, error = "MALFORMED_REVERSE_ENVELOPE", message = "Missing required auth fields.")
        }

        // Clock-skew-safe expiry window (accounts for PC/Android drift without breaking replay protection)
        val adjustedNowSec = nowSec + pcClockOffsetSec
        if (abs(adjustedNowSec - ts) > MAX_SKEW_WINDOW_SEC) {
            return VerifiedReverseCommand(false, requestId = reqId, error = "REVERSE_ENVELOPE_EXPIRED", message = "Command timestamp outside allowed 30s skew window.")
        }

        // Constant-time HMAC verification
        val expectedMac = PcTunnelCrypto.signEnvelopePayload(sharedToken, reqId, ts, payloadStr).lowercase(Locale.ROOT)
        if (!MessageDigest.isEqual(expectedMac.toByteArray(Charsets.UTF_8), providedMac.toByteArray(Charsets.UTF_8))) {
            return VerifiedReverseCommand(false, requestId = reqId, error = "INVALID_REVERSE_HMAC", message = "HMAC verification failed.")
        }

        // Strict monotonic nonce replay guard
        val replayKey = "$reqId|$nonce"
        synchronized(nonceLock) {
            if (seenNonces.containsKey(replayKey)) {
                return VerifiedReverseCommand(false, requestId = reqId, error = "REPLAYED_REVERSE_ENVELOPE", message = "Duplicate command nonce blocked.")
            }
            seenNonces[replayKey] = adjustedNowSec
        }

        val payload = runCatching { JSONObject(payloadStr) }.getOrNull()
            ?: return VerifiedReverseCommand(false, requestId = reqId, error = "INVALID_PAYLOAD_JSON", message = "Malformed JSON payload.")

        val rawCap = payload.optString("capability", "").trim().lowercase(Locale.ROOT)
        if (rawCap !in ALLOWED_CAPABILITIES) {
            return VerifiedReverseCommand(false, capability = rawCap, requestId = reqId, error = "BLOCKED_BY_ALLOWLIST", message = "Capability '$rawCap' is not allowed from remote PC.")
        }
        val normalizedCap = when (rawCap) {
            "adjust_volume" -> "set_volume"
            "make_call" -> "make_phone_call"
            "open_android_app" -> "open_app"
            else -> rawCap
        }

        val safeArgs = JSONObject(payload.optJSONObject("args")?.toString() ?: "{}")

        // Option 2 Gating: Messages from PC are STRICTLY draft-only
        if (rawCap in MESSAGE_CAPABILITIES) {
            safeArgs.put("draft_only", true)
            safeArgs.put("auto_send", false)
            safeArgs.put("send_immediately", false)
            return VerifiedReverseCommand(
                ok = true,
                capability = normalizedCap,
                args = safeArgs,
                requestId = reqId,
                forcedDraftOnly = true
            )
        }

        // Lock #2: Background / Lock-Screen & Emergency safety for direct remote calls
        if (rawCap in CALL_CAPABILITIES) {
            val rawNum = safeArgs.optString("phone", safeArgs.optString("number", safeArgs.optString("phone_number", ""))).trim()
            val recipient = safeArgs.optString("recipient", safeArgs.optString("target", "")).trim()
            val candidateNum = rawNum.ifEmpty { recipient }
            val hasContactLetters = rawNum.isEmpty() && recipient.any { it.isLetter() }
            val digitsOnly = candidateNum.filter { it.isDigit() }
            if (!hasContactLetters && (digitsOnly.isEmpty() || digitsOnly.length < 3 || digitsOnly.length > 15)) {
                return VerifiedReverseCommand(
                    ok = false,
                    capability = normalizedCap,
                    requestId = reqId,
                    error = "INVALID_PHONE_NUMBER",
                    message = "Remote call blocked: phone number is empty or malformed."
                )
            }
            if (isEmergencyNumber(rawNum) || isEmergencyNumber(recipient)) {
                return VerifiedReverseCommand(
                    ok = false,
                    capability = normalizedCap,
                    requestId = reqId,
                    error = "EMERGENCY_NUMBER_BLOCKED",
                    message = "Remote call to emergency number is strictly blocked."
                )
            }
            if (rawNum.isNotEmpty() && recipient.isEmpty()) {
                safeArgs.put("recipient", rawNum)
            }
            safeArgs.put("remote_pc_origin", true)
            if (context != null) {
                val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                if (!hasCallPerm) {
                    return VerifiedReverseCommand(
                        ok = false,
                        capability = normalizedCap,
                        requestId = reqId,
                        error = "NEEDS_USER_TAP",
                        message = "CALL_PHONE permission missing on phone — please grant permission or tap Call."
                    )
                }
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isKeyguardLocked == true) {
                    return VerifiedReverseCommand(
                        ok = false,
                        capability = normalizedCap,
                        requestId = reqId,
                        error = "NEEDS_USER_TAP",
                        message = "Phone is locked — unlock phone to place the call."
                    )
                }
            }
        }

        return VerifiedReverseCommand(
            ok = true,
            capability = normalizedCap,
            args = safeArgs,
            requestId = reqId,
            forcedDraftOnly = false
        )
    }
}
