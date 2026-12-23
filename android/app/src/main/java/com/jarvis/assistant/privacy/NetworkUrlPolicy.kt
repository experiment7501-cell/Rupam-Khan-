package com.jarvis.assistant.privacy

import okhttp3.Interceptor
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Pure-Kotlin LAN-safe outbound URL/cleartext policy validator.
 *
 * Rules:
 * - `https://` and `wss://` are allowed for all valid hosts.
 * - Cleartext `http://` and `ws://` are allowed ONLY for loopback (`localhost`, `127.0.0.0/8`,
 *   `::1` / `[::1]`) and RFC1918 private LAN IPv4 addresses (`10.0.0.0/8`, `172.16.0.0/12`,
 *   `192.168.0.0/16`).
 * - Cleartext to all public internet hosts (e.g., `example.com`, `172.32.0.1`, `8.8.8.8`)
 *   and unknown schemes are rejected.
 *
 * Zero Android dependencies so JVM unit tests verify every rule deterministically.
 */
object NetworkUrlPolicy {

    private val ALLOWED_ENCRYPTED_SCHEMES = setOf("https", "wss")
    private val ALLOWED_LAN_CLEARTEXT_SCHEMES = setOf("http", "ws")

    @JvmStatic
    fun normalizeHost(rawHost: String?): String {
        val trimmed = rawHost?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val unbracketed = if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        return unbracketed.trimEnd('.').lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun isLoopbackOrPrivateLanHost(rawHost: String?): Boolean {
        val host = normalizeHost(rawHost)
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true

        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
            val v = part.toIntOrNull() ?: return false
            if (v !in 0..255) return false
            octets[i] = v
        }
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 127 -> true // IPv4 loopback 127.0.0.0/8
            a == 10 -> true // RFC1918 10.0.0.0/8
            a == 172 && b in 16..31 -> true // RFC1918 172.16.0.0/12
            a == 192 && b == 168 -> true // RFC1918 192.168.0.0/16
            else -> false
        }
    }

    @JvmStatic
    fun isAllowed(scheme: String?, rawHost: String?): Boolean {
        val normScheme = scheme?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val normHost = normalizeHost(rawHost)
        if (normHost.isEmpty()) return false
        return when (normScheme) {
            in ALLOWED_ENCRYPTED_SCHEMES -> true
            in ALLOWED_LAN_CLEARTEXT_SCHEMES -> isLoopbackOrPrivateLanHost(normHost)
            else -> false
        }
    }

    @JvmStatic
    fun isAllowedUrl(rawUrl: String?): Boolean {
        val clean = rawUrl?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val uri = try {
            URI(clean)
        } catch (_: Throwable) {
            return false
        }
        val host = uri.host ?: extractAuthorityHost(uri.rawAuthority)
        return isAllowed(uri.scheme, host)
    }

    @JvmStatic
    fun requireAllowedUrl(rawUrl: String): String {
        if (!isAllowedUrl(rawUrl)) {
            throw IOException("Blocked disallowed URL scheme or cleartext non-LAN host.")
        }
        return rawUrl
    }

    @JvmStatic
    fun okHttpInterceptor(): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val url = req.url
        if (!isAllowed(url.scheme, url.host)) {
            throw IOException("Cleartext ${url.scheme} blocked for non-LAN host: ${normalizeHost(url.host)}")
        }
        chain.proceed(req)
    }

    private fun extractAuthorityHost(authority: String?): String {
        val raw = authority?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val withoutUserInfo = raw.substringAfterLast('@')
        return if (withoutUserInfo.startsWith("[")) {
            val endBracket = withoutUserInfo.indexOf(']')
            if (endBracket > 1) withoutUserInfo.substring(1, endBracket) else ""
        } else {
            withoutUserInfo.substringBefore(':')
        }
    }
}
