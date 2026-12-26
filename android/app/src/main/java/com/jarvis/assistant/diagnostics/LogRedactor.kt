package com.jarvis.assistant.diagnostics

/**
 * Pure deterministic privacy and secret scrubber invoked before storing, displaying,
 * copying, or exporting any flight event, crash trace, or own-process logcat line.
 */
object LogRedactor {

    private val GEMINI_API_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{20,}")
    private val BEARER_TOKEN_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-]+")
    private val SECRET_KV_REGEX = Regex(
        "(?i)\\b(key|api_key|token|authorization)\\s*[:=]\\s*(?!Bearer\\s)[^\\s,&\"']+"
    )
    private val PASSWORD_KV_REGEX = Regex(
        "(?i)\\b(password|passwd|passcode)\\s*[:=]\\s*[^\\s,&\"']+"
    )
    private val OTP_PIN_FORWARD_REGEX = Regex(
        "(?i)(\\b(?:otp|pin|mpin|cvv|password|passwd|passcode)\\b[^\\d\\r\\n]{0,20})\\b\\d{4,8}\\b"
    )
    private val OTP_PIN_REVERSE_REGEX = Regex(
        "(?i)\\b\\d{4,8}\\b([^\\d\\r\\n]{0,20}\\b(?:otp|pin|mpin|cvv|password|passwd|passcode)\\b)"
    )
    private val SENSITIVE_META_KEYS = setOf(
        "key",
        "api_key",
        "apikey",
        "token",
        "access_token",
        "authorization",
        "otp",
        "pin",
        "mpin",
        "cvv",
        "password",
        "passwd",
        "passcode",
        "secret",
        "flag_secure_value"
    )

    @JvmStatic
    fun redact(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var out = raw
        out = GEMINI_API_KEY_REGEX.replace(out, "[REDACTED_KEY]")
        out = BEARER_TOKEN_REGEX.replace(out, "Bearer [REDACTED]")
        out = SECRET_KV_REGEX.replace(out) { mr -> "${mr.groupValues[1]}=[REDACTED]" }
        out = PASSWORD_KV_REGEX.replace(out) { mr -> "${mr.groupValues[1]}=[REDACTED_SECRET]" }
        out = OTP_PIN_FORWARD_REGEX.replace(out) { mr -> "${mr.groupValues[1]}[REDACTED_SECRET]" }
        out = OTP_PIN_REVERSE_REGEX.replace(out) { mr -> "[REDACTED_SECRET]${mr.groupValues[1]}" }
        return out
    }

    @JvmStatic
    fun redactMeta(meta: Map<String, String>?): Map<String, String> {
        if (meta.isNullOrEmpty()) return emptyMap()
        val clean = LinkedHashMap<String, String>(meta.size)
        for ((k, v) in meta) {
            val cleanKey = redact(k).take(48)
            val loweredKey = cleanKey.lowercase()
            clean[cleanKey] = if (loweredKey in SENSITIVE_META_KEYS) {
                if (loweredKey == "key" || loweredKey == "api_key" || loweredKey == "apikey") {
                    "[REDACTED_KEY]"
                } else {
                    "[REDACTED_SECRET]"
                }
            } else {
                redact(v).take(240)
            }
        }
        return clean
    }
}
