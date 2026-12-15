package com.jarvis.assistant.companion

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.jarvis.assistant.data.JarvisSettings
import java.io.File
import java.net.URI
import java.util.Locale

data class BridgeUrlNormalizationResult(
    val ok: Boolean,
    val url: String,
    val error: String = "",
    val isLoopback: Boolean = false,
    val isPrivateLan: Boolean = false
)

data class ExportedBridgeFile(
    val fileName: String,
    val savedLocationLabel: String,
    val shareUri: Uri,
    val mimeType: String
)

/**
 * Pure-Kotlin v87 PC Automation Bridge Installer Generator, Smart URL Normalizer, and
 * Zero-Permission Save + 1-Tap Share-to-PC Exporter.
 *
 * Ports `/src/lib/pcInstallerScript.ts` and `/src/lib/automationBridge.ts` 1:1.
 */
object PcBridgeInstallerGenerator {

    const val DEFAULT_BRIDGE_URL: String = "http://127.0.0.1:8765"
    const val DEFAULT_BRIDGE_PORT: Int = 8765
    const val DEFAULT_INSTALLER_ORIGIN: String = JarvisSettings.DEFAULT_PC_BRIDGE_INSTALLER_ORIGIN
    const val ASSET_BRIDGE_PYTHON: String = "jarvis_os_bridge.py"
    const val ASSET_PC_DAEMON_PYTHON: String = "jarvis_pc_daemon.py"
    const val ASSET_INSTALLER_TEMPLATE: String = "install-jarvis-pc.ps1"

    private val PRIVATE_IPV4_REGEX = Regex(
        "^(192\\.168\\.\\d{1,3}\\.\\d{1,3}|10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|172\\.(1[6-9]|2\\d|3[0-1])\\.\\d{1,3}\\.\\d{1,3}|169\\.254\\.\\d{1,3}\\.\\d{1,3}|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.\\d{1,3}\\.\\d{1,3})$"
    )
    private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val INVALID_COLON_SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val HOST_PORT_SHORTHAND_REGEX = Regex("^[a-zA-Z0-9.-]+:\\d{1,5}(/.*)?$")

    fun sanitizeInstallerOrigin(rawOrigin: String): String {
        val cleaned = rawOrigin.trim().trimEnd('/')
        if (cleaned.isEmpty()) return DEFAULT_INSTALLER_ORIGIN
        val candidate = if (cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)
        ) {
            cleaned
        } else {
            "https://$cleaned"
        }
        return try {
            val uri = URI(candidate)
            val host = uri.host?.trim().orEmpty()
            if (host.isEmpty()) {
                DEFAULT_INSTALLER_ORIGIN
            } else {
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "https"
                val portPart = if (uri.port > 0) ":${uri.port}" else ""
                "$scheme://$host$portPart"
            }
        } catch (_: Exception) {
            DEFAULT_INSTALLER_ORIGIN
        }
    }

    /**
     * Exact v87 smart bridge URL normalizer:
     * - Converts `local host` / `localhost` -> `127.0.0.1`
     * - Rejects non-HTTP(S) schemes
     * - Auto-appends `:8765` for loopback & private LAN IPv4 addresses if port omitted
     */
    fun normalizeBridgeUrl(rawUrl: String): BridgeUrlNormalizationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return BridgeUrlNormalizationResult(
                ok = true,
                url = DEFAULT_BRIDGE_URL,
                isLoopback = true,
                isPrivateLan = false
            )
        }

        // Normalize common typo "local host" -> "127.0.0.1"
        var working = trimmed
            .replace(Regex("\\blocal\\s+host\\b", RegexOption.IGNORE_CASE), "127.0.0.1")
            .replace(Regex("\\blocalhost\\b", RegexOption.IGNORE_CASE), "127.0.0.1")
            .trim()

        if (SCHEME_PREFIX_REGEX.containsMatchIn(working)) {
            if (!working.startsWith("http://", ignoreCase = true) &&
                !working.startsWith("https://", ignoreCase = true)
            ) {
                return BridgeUrlNormalizationResult(
                    ok = false,
                    url = trimmed,
                    error = "Only http:// or https:// bridge URLs are supported."
                )
            }
        } else {
            if (INVALID_COLON_SCHEME_REGEX.containsMatchIn(working) && !HOST_PORT_SHORTHAND_REGEX.matches(working)) {
                return BridgeUrlNormalizationResult(
                    ok = false,
                    url = trimmed,
                    error = "Invalid URL scheme. Enter an address like http://192.168.1.42:8765."
                )
            }
            working = "http://$working"
        }

        return try {
            val uri = URI(working)
            val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
            if (scheme != "http" && scheme != "https") {
                return BridgeUrlNormalizationResult(
                    ok = false,
                    url = trimmed,
                    error = "Only http:// or https:// bridge URLs are supported."
                )
            }
            val rawHost = uri.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (rawHost.isEmpty()) {
                return BridgeUrlNormalizationResult(
                    ok = false,
                    url = trimmed,
                    error = "Could not parse host from bridge address."
                )
            }
            val host = if (rawHost == "localhost") "127.0.0.1" else rawHost
            val isLoopback = host == "127.0.0.1" || host == "::1" || host == "[::1]"
            val isPrivateLan = PRIVATE_IPV4_REGEX.matches(host) ||
                host.endsWith(".local") ||
                host.endsWith(".ts.net")

            val effectivePort = when {
                uri.port > 0 -> uri.port
                isLoopback || isPrivateLan -> DEFAULT_BRIDGE_PORT
                else -> -1
            }
            val portPart = if (effectivePort > 0) ":$effectivePort" else ""
            val pathPart = uri.rawPath.orEmpty().trimEnd('/')
            val normalized = "$scheme://$host$portPart$pathPart"

            BridgeUrlNormalizationResult(
                ok = true,
                url = normalized,
                isLoopback = isLoopback,
                isPrivateLan = isPrivateLan
            )
        } catch (_: Exception) {
            BridgeUrlNormalizationResult(
                ok = false,
                url = trimmed,
                error = "Invalid bridge address. Example: http://192.168.1.42:8765"
            )
        }
    }

    /**
     * Exact v87 1-Command Windows PowerShell setup command matching the screenshot:
     * `[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; & ([scriptblock]::Create((irm '<origin>/install-jarvis-pc.ps1'))) -SourceBaseUrl '<origin>'`
     */
    fun buildOneLinePowerShellCommand(
        origin: String = DEFAULT_INSTALLER_ORIGIN,
        localOnly: Boolean = false
    ): String {
        val safeOrigin = escapePowerShellSingleQuoted(sanitizeInstallerOrigin(origin))
        val localFlag = if (localOnly) " -LocalOnly" else ""
        return "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; " +
            "& ([scriptblock]::Create((irm '$safeOrigin/install-jarvis-pc.ps1'))) " +
            "-SourceBaseUrl '$safeOrigin'$localFlag"
    }

    /**
     * Builds the offline-ready standalone `setup-jarvis-pc.ps1` script with bundled `jarvis_os_bridge.py`
     * UTF-8 Base64 embedded directly inside `$EmbeddedBridgeBase64`, matching `src/lib/pcInstallerScript.ts`.
     */
    fun buildStandalonePowerShellInstaller(
        templateScript: String,
        sourceBaseUrl: String = DEFAULT_INSTALLER_ORIGIN,
        localOnlyDefault: Boolean = false,
        embeddedBridgePython: String = ""
    ): String {
        val safeOrigin = escapePowerShellSingleQuoted(sanitizeInstallerOrigin(sourceBaseUrl))
        val embeddedBase64 = if (embeddedBridgePython.isNotBlank()) {
            encodeBase64Utf8(embeddedBridgePython)
        } else {
            ""
        }

        var result = templateScript.replace(
            Regex("\\[string\\]\\\$SourceBaseUrl\\s*=\\s*'[^']*'"),
            Regex.escapeReplacement("[string]\$SourceBaseUrl = '$safeOrigin'")
        )

        if (localOnlyDefault) {
            result = result.replace(
                "if (\$false -and -not \$PSBoundParameters.ContainsKey('LocalOnly'))",
                "if (\$true -and -not \$PSBoundParameters.ContainsKey('LocalOnly'))"
            )
        } else {
            result = result.replace(
                "if (\$true -and -not \$PSBoundParameters.ContainsKey('LocalOnly'))",
                "if (\$false -and -not \$PSBoundParameters.ContainsKey('LocalOnly'))"
            )
        }

        result = result.replace(
            Regex("\\\$EmbeddedBridgeBase64\\s*=\\s*'[^']*'"),
            Regex.escapeReplacement("\$EmbeddedBridgeBase64 = '$embeddedBase64'")
        )
        return result
    }

    fun readBundledBridgePython(context: Context): String {
        return runCatching {
            context.assets.open(ASSET_BRIDGE_PYTHON).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    fun readBundledPcDaemonPython(context: Context): String {
        return runCatching {
            context.assets.open(ASSET_PC_DAEMON_PYTHON).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    fun exportPcDaemonForSaveAndShare(context: Context): ExportedBridgeFile? {
        val daemonPy = readBundledPcDaemonPython(context)
        if (daemonPy.isBlank()) return null
        return exportBridgeScriptForSaveAndShare(
            context = context,
            fileName = ASSET_PC_DAEMON_PYTHON,
            mimeType = "text/x-python",
            content = daemonPy
        )
    }

    fun readBundledInstallerTemplate(context: Context): String {
        return runCatching {
            context.assets.open(ASSET_INSTALLER_TEMPLATE).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    /**
     * Saves the script directly to Downloads (zero-permission MediaStore.Downloads on Android 10+,
     * app external Downloads fallback on older APIs) AND prepares a `FileProvider` share URI for
     * instant 1-tap Share to PC (Nearby Share / Quick Share / WhatsApp / Telegram / Email).
     */
    fun exportBridgeScriptForSaveAndShare(
        context: Context,
        fileName: String,
        mimeType: String,
        content: String
    ): ExportedBridgeFile? {
        if (content.isBlank()) return null
        val bytes = content.toByteArray(Charsets.UTF_8)

        val savedLocationLabel = saveCopyToDownloads(context, fileName, mimeType, bytes)

        val shareDir = File(context.cacheDir, "pc_bridge_exports").apply { mkdirs() }
        val shareFile = File(shareDir, fileName)
        runCatching {
            shareFile.writeBytes(bytes)
        }.onFailure {
            return null
        }

        val shareUri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareFile)
        }.getOrNull() ?: return null

        return ExportedBridgeFile(
            fileName = fileName,
            savedLocationLabel = savedLocationLabel,
            shareUri = shareUri,
            mimeType = mimeType
        )
    }

    fun buildShareToPcIntent(exported: ExportedBridgeFile): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = exported.mimeType
            putExtra(Intent.EXTRA_STREAM, exported.shareUri)
            putExtra(Intent.EXTRA_SUBJECT, "JARVIS PC Bridge: ${exported.fileName}")
            putExtra(
                Intent.EXTRA_TEXT,
                "JARVIS V5.5 Local PC Automation Daemon (${exported.fileName}). Run locally on your Windows/macOS/Linux PC over encrypted LAN or Tailscale to pair with your JARVIS Android app."
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share ${exported.fileName} to PC").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun saveCopyToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val savedMediaStore = runCatching {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: return@runCatching false
                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                true
            }.getOrDefault(false)
            if (savedMediaStore) {
                return "Downloads/$fileName"
            }
        }

        val fallbackDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        runCatching {
            fallbackDir.mkdirs()
            File(fallbackDir, fileName).writeBytes(bytes)
        }
        return "App Downloads/$fileName"
    }

    private fun escapePowerShellSingleQuoted(value: String): String = value.replace("'", "''")

    /**
     * Pure-Kotlin RFC-4648 Base64 encoder (UTF-8) so it runs identically on all Android API levels
     * and pure JVM unit tests without android.util.Base64 stub errors.
     */
    internal fun encodeBase64Utf8(text: String): String {
        val data = text.toByteArray(Charsets.UTF_8)
        if (data.isEmpty()) return ""
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(table[(triple ushr 18) and 0x3F])
            out.append(table[(triple ushr 12) and 0x3F])
            out.append(if (i + 1 < data.size) table[(triple ushr 6) and 0x3F] else '=')
            out.append(if (i + 2 < data.size) table[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    internal fun decodeBase64Utf8(base64: String): String {
        val clean = base64.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ""
        val inv = IntArray(128) { -1 }
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (idx in table.indices) {
            inv[table[idx].code] = idx
        }
        val out = ByteArray((clean.length * 3) / 4)
        var outPos = 0
        var i = 0
        while (i + 3 < clean.length) {
            val c0 = inv.getOrElse(clean[i].code) { -1 }
            val c1 = inv.getOrElse(clean[i + 1].code) { -1 }
            val c2 = if (clean[i + 2] == '=') 0 else inv.getOrElse(clean[i + 2].code) { -1 }
            val c3 = if (clean[i + 3] == '=') 0 else inv.getOrElse(clean[i + 3].code) { -1 }
            if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) break
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outPos++] = ((triple ushr 16) and 0xFF).toByte()
            if (clean[i + 2] != '=') out[outPos++] = ((triple ushr 8) and 0xFF).toByte()
            if (clean[i + 3] != '=') out[outPos++] = (triple and 0xFF).toByte()
            i += 4
        }
        return String(out, 0, outPos, Charsets.UTF_8)
    }
}
