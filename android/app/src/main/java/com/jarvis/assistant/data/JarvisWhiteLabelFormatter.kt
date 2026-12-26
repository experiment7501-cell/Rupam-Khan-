package com.jarvis.assistant.data

import java.util.Locale

/**
 * JARVIS V6 White-Label UI Branding & User-Facing Diagnostic Sanitizer.
 *
 * Guarantees that end-user surfaces (Auto-Reply history cards, source badges, fallback/reason
 * lines, Chat error banners, Live Voice status banners, notifications, and toasts) NEVER leak
 * upstream provider names ("Gemini", "Gemini AI", "Direct Gemini", "Cloud HTTP") or raw model
 * slugs (`gemini-*`, `models/gemini-*`) — even when rendering legacy SQLite rows.
 *
 * The ONLY two allowed surfaces for upstream terminology remain:
 * 1. Settings -> "Gemini API Key" input card (so users know which key to paste).
 * 2. Hidden 5-Tap Developer Vault (raw model resolver & pipeline diagnostics).
 */
object JarvisWhiteLabelFormatter {

    private val MODEL_RESOURCE_REGEX = Regex("""(?i)\bmodels/gemini-[a-z0-9._:-]+\b""")
    private val MODEL_SLUG_REGEX = Regex("""(?i)\bgemini-[a-z0-9._:-]+\b""")
    private val DIRECT_GEMINI_REGEX = Regex("""(?i)\bdirect\s+gemini\b\s*:?""")
    private val GEMINI_LIVE_REGEX = Regex("""(?i)\bgemini\s+live\b""")
    private val GEMINI_AI_REGEX = Regex("""(?i)\bgemini\s+ai\b""")
    private val GEMINI_NATIVE_VOICE_REGEX = Regex("""(?i)\bgemini\s+native\s+voice\b""")
    private val GEMINI_VOICE_REGEX = Regex("""(?i)\bgemini\s+voice\b""")
    private val GEMINI_WEB_SEARCH_REGEX = Regex("""(?i)\bgemini\s+web\s+search\b""")
    private val GEMINI_API_KEY_REGEX = Regex("""(?i)\bgemini\s+api\s+key\b""")
    private val GEMINI_STREAM_ERROR_REGEX = Regex("""(?i)\bgemini\s+(?:stream\s+)?error\b""")
    private val BARE_GEMINI_REGEX = Regex("""(?i)\bgemini\b""")
    private val PIPE_CLOUD_HTTP_REGEX = Regex("""(?i)\s*\|\s*cloud\s+http\s+\d+\b[^|]*""")
    private val CLOUD_HTTP_REGEX = Regex("""(?i)\bcloud\s+http\s+\d+\b""")
    private val RAW_HTTP_STATUS_REGEX = Regex("""(?i)\bhttp\s+\d{3}\b""")

    /**
     * Maps both current and legacy SQLite `reply_source` values to clean JARVIS-branded badges.
     */
    fun formatAutoReplySourceBadge(rawSource: String?): String? {
        val normalized = rawSource?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return null
        return when {
            normalized == "gemini" ||
                normalized == "gemini_ai" ||
                normalized == "gemini ai" ||
                normalized == "gemini_direct" ||
                normalized == "direct_gemini" ||
                normalized == "direct gemini" ||
                normalized == "jarvis" ||
                normalized == "jarvis_ai" ||
                normalized == "jarvis ai" ||
                normalized == "jovin" ||
                normalized == "jovin_ai" ||
                normalized == "jovin ai" ||
                normalized.contains("gemini") -> "Jovin AI"

            normalized == "cloud" ||
                normalized == "cloud_ai" ||
                normalized == "cloud ai" ||
                normalized == "jarvis_cloud" ||
                normalized == "jovin_cloud" -> "Jovin Cloud"

            normalized == "local_fallback" ||
                normalized == "local" ||
                normalized == "jarvis_local" ||
                normalized == "jovin_local" -> "Jovin Local"

            normalized == "deterministic_boundary" -> "Boundary Guard"
            normalized == "deterministic_emergency_ack" -> "Emergency Ack"
            else -> sanitizeUserFacingText(rawSource)
        }
    }

    /**
     * Converts raw or legacy Auto-Reply fallback strings (e.g.,
     * `"Direct Gemini: gemini-2.5-flash: HTTP 404 ... | Cloud HTTP 404"`) into clean,
     * end-user-safe Jovin status copy while raw diagnostics remain in Dev Vault logs.
     */
    fun sanitizeAutoReplyFallbackReason(rawReason: String?): String {
        val trimmed = rawReason?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.contains("offline") ||
                lower.contains("no internet") ||
                lower.contains("unable to resolve") ||
                lower.contains("failed to connect") ||
                lower.contains("network") ->
                "Jovin local reply (offline)"

            lower.contains("no gemini api key") ||
                lower.contains("api key") ||
                lower.contains("http 401") ||
                lower.contains("http 403") ||
                lower.contains("unauthorized") ||
                lower.contains("rejected") ->
                "Jovin local reply (check API key in Settings)"

            lower.contains("http 429") ||
                lower.contains("rate limit") ||
                lower.contains("quota") ||
                lower.contains("resource_exhausted") ->
                "Jovin Engine busy — local reply used"

            lower.contains("timeout") || lower.contains("timed out") ->
                "Jovin Engine timed out — local reply used"

            lower.contains("zero-leak") ->
                "Jovin privacy guard — local reply used"

            lower.contains("direct gemini") ||
                lower.contains("cloud http") ||
                lower.contains("models/gemini") ||
                MODEL_SLUG_REGEX.containsMatchIn(trimmed) ||
                lower.contains("http 404") ||
                lower.contains("http 400") ||
                lower.contains("http 5") ||
                lower.contains("llm provider unavailable") ||
                lower.contains("cloud proxy") ->
                "Jovin Engine temporarily unreachable — local reply used"

            else -> sanitizeUserFacingText(trimmed)
        }
    }

    /**
     * Sanitizes Auto-Reply history `auditReason` / `triageReason` / `skipReason` lines
     * (including legacy rows persisted before white-label branding).
     */
    fun sanitizeAutoReplyAuditReason(rawReason: String?): String {
        val trimmed = rawReason?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("held as draft due to money_upi")) {
            return if (lower.contains("fallback:") || lower.contains("local")) {
                "Held as draft due to MONEY_UPI (Jovin local reply)"
            } else {
                "Held as draft due to MONEY_UPI"
            }
        }
        if (lower.startsWith("local fallback:")) {
            val detail = trimmed.substringAfter(":").trim()
            return sanitizeAutoReplyFallbackReason(detail)
        }
        if (lower.contains("direct gemini") ||
            lower.contains("cloud http") ||
            lower.contains("models/gemini") ||
            MODEL_SLUG_REGEX.containsMatchIn(trimmed) ||
            RAW_HTTP_STATUS_REGEX.containsMatchIn(trimmed)
        ) {
            return sanitizeAutoReplyFallbackReason(trimmed)
        }
        if (lower.contains("decided no reply needed")) {
            return "Jovin AI decided no reply needed"
        }
        return sanitizeUserFacingText(trimmed)
    }

    /**
     * Sanitizes user-facing Chat, Live Voice, or Web Search error banners so no upstream
     * provider name or raw `gemini-*` model slug ever appears outside the hidden Dev Vault.
     */
    fun sanitizeUserFacingError(rawError: String?, httpStatus: Int = 0): String {
        val trimmed = rawError?.trim().orEmpty()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            httpStatus in listOf(401, 403) ||
                lower.contains("api key") ||
                lower.contains("api_key_invalid") ||
                lower.contains("unauthenticated") ->
                "API key was rejected. Check your key in Settings."

            lower.contains("daily free-tier quota") ||
                lower.contains("daily quota") ||
                lower.contains("per day") ||
                lower.contains("requestsperday") ||
                lower.contains("rpd") ->
                "Daily limit reached right now. Please try again later or update your key in Settings."

            httpStatus == 429 ||
                lower.contains("rate limit") ||
                lower.contains("quota") ||
                lower.contains("resource_exhausted") ->
                "Jovin Engine is briefly busy. Tap Retry in a few seconds."

            httpStatus == 404 ||
                lower.contains("model unavailable") ||
                lower.contains("not found") ||
                lower.contains("not supported") ||
                lower.contains("deprecated") ->
                "Jovin is refreshing its connection. Tap Retry in a moment."

            lower.contains("timeout") || lower.contains("timed out") ->
                "Request timed out before Jovin finished replying. Tap Retry to try again."

            lower.contains("unable to resolve host") ||
                lower.contains("failed to connect") ||
                lower.contains("no internet") ||
                lower.contains("network") ||
                lower.contains("offline") ->
                "Network connection interrupted. Check your connection and tap Retry."

            lower.contains("empty response") ->
                "Jovin received an empty response. Tap Retry to try again."

            trimmed.isNotEmpty() -> {
                val cleaned = sanitizeUserFacingText(trimmed)
                if (cleaned.isNotBlank() && !RAW_HTTP_STATUS_REGEX.containsMatchIn(cleaned)) {
                    cleaned
                } else {
                    "Couldn't reach Jovin right now. Tap Retry to try again."
                }
            }

            else -> "Couldn't reach Jovin right now. Tap Retry to try again."
        }
    }

    /**
     * General-purpose white-label scrubber guaranteeing zero upstream provider names or raw
     * `gemini-*` model IDs leak into any end-user UI string.
     */
    fun sanitizeUserFacingText(raw: String?): String {
        val input = raw?.trim().orEmpty()
        if (input.isEmpty()) return ""
        var out = input
        out = MODEL_RESOURCE_REGEX.replace(out, "Jovin Engine")
        out = MODEL_SLUG_REGEX.replace(out, "Jovin Engine")
        out = PIPE_CLOUD_HTTP_REGEX.replace(out, "")
        out = DIRECT_GEMINI_REGEX.replace(out, "Jovin Engine")
        out = GEMINI_LIVE_REGEX.replace(out, "Jovin Live")
        out = GEMINI_AI_REGEX.replace(out, "Jovin AI")
        out = GEMINI_NATIVE_VOICE_REGEX.replace(out, "Jovin Voice")
        out = GEMINI_VOICE_REGEX.replace(out, "Jovin Voice")
        out = GEMINI_WEB_SEARCH_REGEX.replace(out, "Jovin Web Search")
        out = GEMINI_API_KEY_REGEX.replace(out, "API key")
        out = GEMINI_STREAM_ERROR_REGEX.replace(out, "Jovin Engine error")
        out = BARE_GEMINI_REGEX.replace(out, "Jovin")
        out = CLOUD_HTTP_REGEX.replace(out, "Jovin Engine unreachable")
        return out.replace(Regex("""\s{2,}"""), " ").trim()
    }
}
