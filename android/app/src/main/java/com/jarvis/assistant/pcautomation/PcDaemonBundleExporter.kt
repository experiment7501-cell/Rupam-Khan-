package com.jarvis.assistant.pcautomation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportedPcDaemonBundle(
    val file: File,
    val contentUri: Uri,
    val fileName: String,
    val includedFiles: List<String>
)

/**
 * JARVIS V6 Ultimate — 1-Command Windows PowerShell Setup Generator & Complete Offline Multi-File Bundle Exporter.
 *
 * - Online 1-Command PowerShell One-Liner defaults strictly to:
 *   `https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon`
 *   (editable inside the 5-Tap Hidden Developer Vault; legacy URLs auto-migrate silently).
 * - Offline Export zips ALL modular V5.6 + V6 files from `assets/pc_daemon/` (`install_jarvis_pc.ps1`,
 *   `uninstall_jarvis_pc.ps1`, `jarvis_pc_daemon.py`, `kill_switch.py`, `ptt_overlay.py`,
 *   `display_mapper.py`, `audio_shield.py`, `context_sensor.py`, `smart_clipboard.py`,
 *   `health_guardian.py`, `requirements.txt`, and all Python modules under `handlers/`) into
 *   `cacheDir/pc_daemon_exports/` (registered in `file_paths.xml`) so Windows NEVER hits `ModuleNotFoundError`.
 */
object PcDaemonBundleExporter {

    const val ASSET_DIR: String = "pc_daemon"
    const val EXPORT_SUBDIR: String = "pc_daemon_exports"
    const val OFFLINE_ZIP_NAME: String = "JARVIS_PC_Daemon_V75_OfflineBundle.zip"

    fun normalizeInstallerBaseUrl(raw: String): String {
        return JarvisSettings.migrateLegacyPcDaemonBaseUrl(raw)
    }

    /**
     * Exact 1-line Windows PowerShell installer command copied by "Copy PC Setup Command".
     */
    fun buildOneLinePowerShellCommand(
        installerBaseUrl: String = JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL
    ): String {
        val safeBase = normalizeInstallerBaseUrl(installerBaseUrl).replace("'", "")
        return "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; " +
            "& ([scriptblock]::Create((irm '$safeBase/install_jarvis_pc.ps1'))) " +
            "-SourceBaseUrl '$safeBase'"
    }

    fun listBundledDaemonAssets(context: Context): List<String> {
        val out = mutableListOf<String>()
        val skippedDirs = setOf("__pycache__", ".pytest_cache", ".venv", "tests")
        fun walk(assetPath: String, relPrefix: String) {
            val children = runCatching { context.assets.list(assetPath) }.getOrNull().orEmpty()
            if (children.isEmpty()) {
                if (relPrefix.isNotBlank() && !relPrefix.endsWith(".pyc") && !relPrefix.endsWith(".log")) {
                    out.add(relPrefix)
                }
                return
            }
            for (child in children.sorted()) {
                if (child in skippedDirs || child.endsWith(".pyc") || child.endsWith(".log")) continue
                val nextAsset = "$assetPath/$child"
                val nextRel = if (relPrefix.isBlank()) child else "$relPrefix/$child"
                val sub = runCatching { context.assets.list(nextAsset) }.getOrNull().orEmpty()
                if (sub.isNotEmpty()) {
                    walk(nextAsset, nextRel)
                } else {
                    out.add(nextRel)
                }
            }
        }
        walk(ASSET_DIR, "")
        return out
    }

    fun readBundledAssetText(context: Context, relativePath: String): String {
        return runCatching {
            context.assets.open("$ASSET_DIR/$relativePath").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    /**
     * Exports ALL modular PC daemon files (`install_jarvis_pc.ps1`, `uninstall_jarvis_pc.ps1`,
     * `jarvis_pc_daemon.py`, `kill_switch.py`, `requirements.txt`, and `handlers/` modules) into a single
     * offline ZIP inside `cacheDir/pc_daemon_exports/` ready for FileProvider sharing.
     */
    fun exportCompleteOfflineBundleZip(context: Context): ExportedPcDaemonBundle? {
        val appCtx = context.applicationContext
        val assets = listBundledDaemonAssets(appCtx)
        if (assets.isEmpty()) return null
        return try {
            val exportDir = File(appCtx.cacheDir, EXPORT_SUBDIR).apply { mkdirs() }
            val zipFile = File(exportDir, OFFLINE_ZIP_NAME)
            val included = mutableListOf<String>()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                for (rel in assets) {
                    val bytes = appCtx.assets.open("$ASSET_DIR/$rel").use { it.readBytes() }
                    zos.putNextEntry(ZipEntry("pc_daemon/$rel"))
                    zos.write(bytes)
                    zos.closeEntry()
                    included.add(rel)
                }
            }
            val uri = FileProvider.getUriForFile(
                appCtx,
                "${appCtx.packageName}.fileprovider",
                zipFile
            )
            ExportedPcDaemonBundle(
                file = zipFile,
                contentUri = uri,
                fileName = OFFLINE_ZIP_NAME,
                includedFiles = included
            )
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("PcDaemonBundleExporter", "Offline ZIP export failed", e)
            null
        }
    }

    fun buildShareBundleIntent(bundle: ExportedPcDaemonBundle): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, bundle.contentUri)
            putExtra(Intent.EXTRA_SUBJECT, "JARVIS v${PcCapabilityRegistry.TARGET_DAEMON_VERSION} PC Daemon Offline Bundle")
            putExtra(
                Intent.EXTRA_TEXT,
                "Unzip pc_daemon/ on your Windows 10/11 PC and run: powershell -ExecutionPolicy Bypass -File .\\pc_daemon\\install_jarvis_pc.ps1 -OfflineDir .\\pc_daemon"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share JARVIS PC Daemon Bundle").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
