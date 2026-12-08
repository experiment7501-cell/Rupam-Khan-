package com.jarvis.assistant.diagnostics

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.DiagnosticStatus
import com.jarvis.assistant.data.HardwareDiagnosticProbe
import com.jarvis.assistant.data.HardwareDiagnosticsState
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.vision.HardwareTorchController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Built-in 1-Tap On-Device "Hardware Self-Check" orchestrator (~1.5s bounded sweep).
 * Runs live checks across Microphone RMS, Hardware Flashlight/Torch, Accessibility Service,
 * Jarvis-Dialer AIDL Ping/Pong, Room/Vault DB & Auto-Backup storage write, and PC Companion Ping,
 * producing an immutable report & sanitized copyable JSON snapshot (zero secrets/API keys).
 */
class HardwareDiagnosticsRunner(
    private val appContext: Context,
    private val torchController: HardwareTorchController,
    private val phoneBridgeClient: JarvisPhoneBridgeClient,
    private val vault: JarvisVaultDatabase,
    private val autonomousDb: JarvisAutonomousDatabase,
    private val pcCompanionClient: PcCompanionClient,
    private val isVoiceOrCallMicBusy: () -> Boolean
) {
    suspend fun runFullSelfCheck(
        settings: JarvisSettings,
        onProgress: (HardwareDiagnosticsState) -> Unit
    ): HardwareDiagnosticsState = withContext(Dispatchers.IO) {
        val initialRunning = HardwareDiagnosticsState(
            isRunning = true,
            lastRunAtMs = System.currentTimeMillis(),
            probes = HardwareDiagnosticsState.defaultProbes().map {
                it.copy(status = DiagnosticStatus.RUNNING, detail = "Running probe...")
            }
        )
        onProgress(initialRunning)

        coroutineScope {
            val micDeferred = async { runMicrophoneProbe() }
            val torchDeferred = async { runTorchProbe() }
            val accessDeferred = async { runAccessibilityProbe() }
            val bridgeDeferred = async { runDialerBridgeProbe() }
            val storageDeferred = async { runVaultStorageProbe() }
            val pcDeferred = async { runPcCompanionProbe(settings) }

            val probes = listOf(
                micDeferred.await(),
                torchDeferred.await(),
                accessDeferred.await(),
                bridgeDeferred.await(),
                storageDeferred.await(),
                pcDeferred.await()
            )
            val completedAt = System.currentTimeMillis()
            val reportJson = buildReportJson(probes, completedAt)
            val finalState = HardwareDiagnosticsState(
                isRunning = false,
                lastRunAtMs = completedAt,
                probes = probes,
                lastReportJson = reportJson
            )
            onProgress(finalState)
            finalState
        }
    }

    @SuppressLint("MissingPermission")
    private fun runMicrophoneProbe(): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return HardwareDiagnosticProbe(
                id = "mic_capture",
                title = "Microphone RMS Signal",
                status = DiagnosticStatus.WARN,
                detail = "RECORD_AUDIO permission not granted",
                metricLabel = "Denied",
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            )
        }

        // Respect Single Voice Source Lock: never disrupt an active Live Voice or AI Phone Call
        if (isVoiceOrCallMicBusy()) {
            return HardwareDiagnosticProbe(
                id = "mic_capture",
                title = "Microphone RMS Signal",
                status = DiagnosticStatus.PASS,
                detail = "Live voice/call audio engine holds mic exclusively",
                metricLabel = "Active Lock OK",
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            )
        }

        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        var recorder: AudioRecord? = null
        return try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                return HardwareDiagnosticProbe(
                    id = "mic_capture",
                    title = "Microphone RMS Signal",
                    status = DiagnosticStatus.FAIL,
                    detail = "AudioRecord failed to initialize on device",
                    metricLabel = "Init Failed",
                    latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                )
            }

            recorder.startRecording()
            val buf = ShortArray(640)
            val deadline = System.currentTimeMillis() + MIC_SAMPLE_WINDOW_MS
            var totalSamples = 0L
            var peakRms = 0.0

            while (System.currentTimeMillis() < deadline) {
                val read = recorder.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                if (read > 0) {
                    totalSamples += read
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = buf[i].toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read.toDouble())
                    if (rms > peakRms) peakRms = rms
                } else if (read == 0) {
                    Thread.sleep(20L)
                } else {
                    break
                }
            }

            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            if (totalSamples == 0L) {
                HardwareDiagnosticProbe(
                    id = "mic_capture",
                    title = "Microphone RMS Signal",
                    status = DiagnosticStatus.WARN,
                    detail = "Initialized, 0 PCM frames returned (hardware muted or emulator mic)",
                    metricLabel = "0 frames",
                    latencyMs = elapsed
                )
            } else {
                val dbfs = 20.0 * log10((peakRms / 32768.0).coerceAtLeast(1e-5))
                val label = String.format(Locale.US, "%.1f dBFS", dbfs)
                HardwareDiagnosticProbe(
                    id = "mic_capture",
                    title = "Microphone RMS Signal",
                    status = DiagnosticStatus.PASS,
                    detail = "Captured $totalSamples PCM samples at 16kHz",
                    metricLabel = label,
                    latencyMs = elapsed
                )
            }
        } catch (e: Exception) {
            HardwareDiagnosticProbe(
                id = "mic_capture",
                title = "Microphone RMS Signal",
                status = DiagnosticStatus.FAIL,
                detail = e.message ?: "Microphone capture probe error",
                metricLabel = "Error",
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            )
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
        }
    }

    private fun runTorchProbe(): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        val hasFlash = runCatching { torchController.hasFlashHardware() }.getOrDefault(false)
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return if (hasFlash) {
            HardwareDiagnosticProbe(
                id = "hardware_torch",
                title = "Hardware Flashlight / Torch",
                status = DiagnosticStatus.PASS,
                detail = if (torchController.isTorchOn.value) "Flashlight hardware ready (currently ON)" else "Camera2 rear flash available",
                metricLabel = "Ready",
                latencyMs = elapsed
            )
        } else {
            HardwareDiagnosticProbe(
                id = "hardware_torch",
                title = "Hardware Flashlight / Torch",
                status = DiagnosticStatus.WARN,
                detail = "No camera flash hardware reported on this device",
                metricLabel = "No Flash",
                latencyMs = elapsed
            )
        }
    }

    private fun runAccessibilityProbe(): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        val connected = runCatching { JarvisAccessibilityService.isConnected(appContext) }.getOrDefault(false)
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return if (connected) {
            HardwareDiagnosticProbe(
                id = "accessibility_service",
                title = "Accessibility Automation",
                status = DiagnosticStatus.PASS,
                detail = "JARVIS Screen Control service is active",
                metricLabel = "Active",
                latencyMs = elapsed
            )
        } else {
            HardwareDiagnosticProbe(
                id = "accessibility_service",
                title = "Accessibility Automation",
                status = DiagnosticStatus.WARN,
                detail = "Not enabled in Android Accessibility Settings",
                metricLabel = "Off",
                latencyMs = elapsed
            )
        }
    }

    private fun runDialerBridgeProbe(): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        val (ok, msg) = runCatching { phoneBridgeClient.pingBridgeLive() }
            .getOrElse { false to (it.message ?: "Bridge error") }
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return HardwareDiagnosticProbe(
            id = "dialer_aidl_bridge",
            title = "Jarvis-Dialer AIDL Bridge",
            status = if (ok) DiagnosticStatus.PASS else DiagnosticStatus.WARN,
            detail = msg,
            metricLabel = if (ok) "Pong ${elapsed}ms" else "Standby",
            latencyMs = elapsed
        )
    }

    private fun runVaultStorageProbe(): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        return try {
            val memCount = vault.queryMemories().size
            val callCount = autonomousDb.getRecentCalls(10).size
            val canary = File(appContext.filesDir, "jarvis_diag_canary.tmp")
            val token = "diag_${System.currentTimeMillis()}"
            canary.writeText(token, Charsets.UTF_8)
            val verified = canary.readText(Charsets.UTF_8) == token
            canary.delete()
            val snapCount = BackupVaultManager.listRotatingSnapshots(appContext).size
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            if (!verified) {
                HardwareDiagnosticProbe(
                    id = "room_vault_storage",
                    title = "Vault DB & Auto-Backup",
                    status = DiagnosticStatus.FAIL,
                    detail = "App storage write verification failed",
                    metricLabel = "IO Error",
                    latencyMs = elapsed
                )
            } else {
                HardwareDiagnosticProbe(
                    id = "room_vault_storage",
                    title = "Vault DB & Auto-Backup",
                    status = DiagnosticStatus.PASS,
                    detail = "$memCount memories · $callCount call logs · $snapCount/5 snapshots",
                    metricLabel = "Verified",
                    latencyMs = elapsed
                )
            }
        } catch (e: Exception) {
            HardwareDiagnosticProbe(
                id = "room_vault_storage",
                title = "Vault DB & Auto-Backup",
                status = DiagnosticStatus.FAIL,
                detail = e.message ?: "Storage probe failed",
                metricLabel = "Failed",
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            )
        }
    }

    private suspend fun runPcCompanionProbe(settings: JarvisSettings): HardwareDiagnosticProbe {
        val started = System.currentTimeMillis()
        val url = settings.pcBridgeUrl.trim()
        if (url.isBlank()) {
            return HardwareDiagnosticProbe(
                id = "pc_companion",
                title = "PC Companion Bridge",
                status = DiagnosticStatus.WARN,
                detail = "No PC bridge URL configured",
                metricLabel = "Skipped",
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            )
        }
        val status = withTimeoutOrNull(1_400L) {
            pcCompanionClient.checkHealthAndDiscoverTools(
                baseUrl = url,
                token = settings.pcBridgeToken,
                fetchToolsIfAlreadyConnected = true
            )
        }
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return if (status != null && status.connected) {
            HardwareDiagnosticProbe(
                id = "pc_companion",
                title = "PC Companion Bridge",
                status = DiagnosticStatus.PASS,
                detail = "${status.hostname.ifBlank { "PC" }} · ${status.toolCount} MCP tools",
                metricLabel = "${status.latencyMs}ms",
                latencyMs = elapsed
            )
        } else {
            val isOptionalDefault = url == "http://127.0.0.1:8765" && settings.pcBridgeToken.isBlank()
            HardwareDiagnosticProbe(
                id = "pc_companion",
                title = "PC Companion Bridge",
                status = DiagnosticStatus.WARN,
                detail = if (isOptionalDefault) {
                    "Desktop bridge offline (optional)"
                } else {
                    status?.lastError?.ifBlank { "Timed out pinging PC bridge" } ?: "Timed out pinging PC bridge"
                },
                metricLabel = "Offline",
                latencyMs = elapsed
            )
        }
    }

    companion object {
        private const val MIC_SAMPLE_WINDOW_MS = 1_200L

        fun buildReportJson(probes: List<HardwareDiagnosticProbe>, timestampMs: Long): String {
            val passed = probes.count { it.status == DiagnosticStatus.PASS }
            val warnings = probes.count { it.status == DiagnosticStatus.WARN }
            val failed = probes.count { it.status == DiagnosticStatus.FAIL }

            val probesArr = JSONArray()
            probes.forEach { p ->
                probesArr.put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("title", p.title)
                        put("status", p.status.name)
                        put("detail", p.detail)
                        put("metric", p.metricLabel)
                        put("latencyMs", p.latencyMs)
                    }
                )
            }

            return JSONObject().apply {
                put("app", "com.jarvis.assistant")
                put("timestampMs", timestampMs)
                put(
                    "summary",
                    JSONObject()
                        .put("passed", passed)
                        .put("warnings", warnings)
                        .put("failed", failed)
                        .put("total", probes.size)
                )
                put("probes", probesArr)
            }.toString(2)
        }
    }
}
