package com.jarvis.assistant.sky

import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * JARVIS V7.5 Ultimate ("Sky-Mode") Wave 6 Canonical Wire Constants,
 * 18-Tool Capability Registry, and 15 `@Keep` R8-Safe Serializable DTOs.
 */
object SkyWave6Contract {
    const val SKY_SCHEMA_VERSION = "7.5.6"
    const val VOICE_OWNER_PHONE = "PHONE"
    const val VOICE_OWNER_PC = "PC"

    const val TYPE_DAEMON_HELLO = "daemon_hello"
    const val TYPE_API_KEY_SYNC = "api_key_sync"
    const val TYPE_API_KEY_SYNC_ACK = "api_key_sync_ack"
    const val TYPE_API_KEY_REVOKE = "api_key_revoke"
    const val TYPE_VOICE_ENDPOINT_CLAIM = "voice_endpoint_claim"
    const val TYPE_VOICE_ENDPOINT_RELEASE = "voice_endpoint_release"
    const val TYPE_VOICE_ENDPOINT_HANDOFF = "voice_endpoint_handoff"

    val SKY_CAPABILITIES_18: List<String> = listOf(
        "sky_uia_inspect",
        "sky_uia_act",
        "sky_vision_som_act",
        "sky_zero_copy_transform",
        "sky_cross_app_chain",
        "sky_handoff_teleport",
        "sky_task_watcher_arm",
        "sky_undo_last_action",
        "sky_pc_activity_snapshot",
        "sky_execute_ritual",
        "sky_youtube_play_smart",
        "sky_youtube_control",
        "sky_execute_shortcut",
        "sky_mouse_keyboard_act",
        "sky_resume_yielded_chain",
        "sky_pc_live_voice_control",
        "sky_voice_endpoint_handoff",
        "sky_visual_spotlight"
    )

    val SKY_CAPABILITY_DESCRIPTORS_18: Map<String, SkyCapabilityDescriptor> = mapOf(
        "sky_uia_inspect" to SkyCapabilityDescriptor("sky_uia_inspect", "UIA", "Inspect active desktop accessibility tree"),
        "sky_uia_act" to SkyCapabilityDescriptor("sky_uia_act", "UIA", "Execute semantic UIA pattern action"),
        "sky_vision_som_act" to SkyCapabilityDescriptor("sky_vision_som_act", "VISION", "Set-of-Marks visual coordinate click fallback"),
        "sky_zero_copy_transform" to SkyCapabilityDescriptor("sky_zero_copy_transform", "TEXT", "Transform active selection without clipboard loss"),
        "sky_cross_app_chain" to SkyCapabilityDescriptor("sky_cross_app_chain", "ORCHESTRATION", "Run multi-step Plan-Act-Verify PC chain"),
        "sky_handoff_teleport" to SkyCapabilityDescriptor("sky_handoff_teleport", "HANDOFF", "Teleport URL, YouTube timestamp, or file across devices"),
        "sky_task_watcher_arm" to SkyCapabilityDescriptor("sky_task_watcher_arm", "WATCHER", "Monitor build, download, or process completion"),
        "sky_undo_last_action" to SkyCapabilityDescriptor("sky_undo_last_action", "SAFETY", "Undo latest reversible desktop action"),
        "sky_pc_activity_snapshot" to SkyCapabilityDescriptor("sky_pc_activity_snapshot", "TELEMETRY", "Capture non-blocking desktop idle and window telemetry"),
        "sky_execute_ritual" to SkyCapabilityDescriptor("sky_execute_ritual", "ORCHESTRATION", "Execute named multi-step PC productivity ritual"),
        "sky_youtube_play_smart" to SkyCapabilityDescriptor("sky_youtube_play_smart", "MEDIA", "Open or focus YouTube stream at query or timestamp"),
        "sky_youtube_control" to SkyCapabilityDescriptor("sky_youtube_control", "MEDIA", "Control YouTube play, pause, seek, volume, or fullscreen"),
        "sky_execute_shortcut" to SkyCapabilityDescriptor("sky_execute_shortcut", "INPUT", "Dispatch batched Windows or browser shortcut turbo"),
        "sky_mouse_keyboard_act" to SkyCapabilityDescriptor("sky_mouse_keyboard_act", "INPUT", "Send bounded mouse or keyboard automation event"),
        "sky_resume_yielded_chain" to SkyCapabilityDescriptor("sky_resume_yielded_chain", "ORCHESTRATION", "Resume a paused chain after human input settles"),
        "sky_pc_live_voice_control" to SkyCapabilityDescriptor("sky_pc_live_voice_control", "VOICE", "Control PC Live Voice session and vision stream"),
        "sky_voice_endpoint_handoff" to SkyCapabilityDescriptor("sky_voice_endpoint_handoff", "VOICE", "Arbitrate active voice owner between Phone and PC"),
        "sky_visual_spotlight" to SkyCapabilityDescriptor("sky_visual_spotlight", "OVERLAY", "Render click-through visual spotlight cue on desktop")
    )

    fun parseCapabilitiesSky(json: JSONObject): List<String> {
        val arr = json.optJSONArray("capabilities_sky")
            ?: json.optJSONArray("capabilitiesSky")
            ?: json.optJSONArray("skyCapabilities")
            ?: json.optJSONArray("sky_capabilities")
            ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    fun computeKeyFingerprintSha256(apiKey: String): String {
        val clean = apiKey.trim()
        if (clean.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until minOf(6, digest.size)) {
            sb.append(String.format("%02x", digest[i]))
        }
        return sb.toString()
    }
}

@Keep
data class SkyCapabilityDescriptor(
    val name: String = "",
    val category: String = "",
    val summary: String = "",
    val supportsPcDirect: Boolean = true
)

@Keep
data class SkyChainRequest(
    val chainId: String = "",
    val goal: String = "",
    val steps: List<String> = emptyList(),
    val allowSpeculativeBatching: Boolean = true,
    val requireTierCConfirm: Boolean = true
) {
    companion object {
        fun fromJson(json: JSONObject): SkyChainRequest {
            val stepsArr = json.optJSONArray("steps") ?: JSONArray()
            val list = buildList {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optString(i, "").trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
            return SkyChainRequest(
                chainId = json.optString("chain_id", json.optString("chainId", "")),
                goal = json.optString("goal", ""),
                steps = list,
                allowSpeculativeBatching = json.optBoolean("allow_speculative_batching", true),
                requireTierCConfirm = json.optBoolean("require_tier_c_confirm", true)
            )
        }
    }
}

@Keep
data class SkyStepTelemetry(
    val stepIndex: Int = 0,
    val action: String = "",
    val status: String = "ok",
    val latencyMs: Long = 0L,
    val retryCount: Int = 0,
    val detail: String = ""
) {
    companion object {
        fun fromJson(json: JSONObject): SkyStepTelemetry = SkyStepTelemetry(
            stepIndex = json.optInt("step_index", json.optInt("stepIndex", 0)),
            action = json.optString("action", ""),
            status = json.optString("status", "ok"),
            latencyMs = json.optLong("latency_ms", json.optLong("latencyMs", 0L)),
            retryCount = json.optInt("retry_count", json.optInt("retryCount", 0)),
            detail = json.optString("detail", "")
        )
    }
}

@Keep
data class SkyApprovalPrompt(
    val approvalId: String = "",
    val actionSummary: String = "",
    val tier: String = "C",
    val expiresAtMs: Long = 0L,
    val originDevice: String = "PC"
) {
    companion object {
        fun fromJson(json: JSONObject): SkyApprovalPrompt = SkyApprovalPrompt(
            approvalId = json.optString("approval_id", json.optString("approvalId", "")),
            actionSummary = json.optString("action_summary", json.optString("prompt", "")),
            tier = json.optString("tier", "C"),
            expiresAtMs = json.optLong("expires_at_ms", json.optLong("expiresAtMs", 0L)),
            originDevice = json.optString("origin_device", "PC")
        )
    }
}

@Keep
data class SkyHandoffPayload(
    val handoffId: String = "",
    val kind: String = "",
    val targetDevice: String = "",
    val url: String = "",
    val videoId: String = "",
    val timestampSec: Int = 0,
    val title: String = "",
    val fileSha256: String = ""
) {
    companion object {
        fun fromJson(json: JSONObject): SkyHandoffPayload = SkyHandoffPayload(
            handoffId = json.optString("handoff_id", json.optString("handoffId", "")),
            kind = json.optString("kind", ""),
            targetDevice = json.optString("target_device", json.optString("targetDevice", "")),
            url = json.optString("url", ""),
            videoId = json.optString("video_id", json.optString("videoId", "")),
            timestampSec = json.optInt("timestamp_sec", json.optInt("timestampSec", 0)),
            title = json.optString("title", ""),
            fileSha256 = json.optString("expected_sha256", json.optString("fileSha256", ""))
        )
    }
}

@Keep
data class SkyTaskWatchConfig(
    val watchId: String = "",
    val mode: String = "process_exit",
    val targetLabel: String = "",
    val pollIntervalSec: Double = 3.0,
    val timeoutSec: Int = 1800
) {
    companion object {
        fun fromJson(json: JSONObject): SkyTaskWatchConfig = SkyTaskWatchConfig(
            watchId = json.optString("watch_id", json.optString("watchId", "")),
            mode = json.optString("mode", "process_exit"),
            targetLabel = json.optString("target_label", json.optString("target", "")),
            pollIntervalSec = json.optDouble("poll_interval_sec", 3.0),
            timeoutSec = json.optInt("timeout_sec", 1800)
        )
    }
}

@Keep
data class SkyPcActivitySnapshot(
    val pcUnlocked: Boolean = false,
    val idleSeconds: Double = 0.0,
    val activeWindowTitle: String = "",
    val userAudioPlaying: Boolean = false,
    val capturedAtMs: Long = 0L
) {
    companion object {
        fun fromJson(json: JSONObject): SkyPcActivitySnapshot = SkyPcActivitySnapshot(
            pcUnlocked = json.optBoolean("pc_unlocked", json.optBoolean("pcUnlocked", false)),
            idleSeconds = json.optDouble("idle_seconds", json.optDouble("idleSeconds", 0.0)),
            activeWindowTitle = json.optString("active_window_title", ""),
            userAudioPlaying = json.optBoolean("user_audio_playing", false),
            capturedAtMs = json.optLong("captured_at_ms", json.optLong("capturedAtMs", 0L))
        )
    }
}

@Keep
data class SkyRitualExecuteRequest(
    val ritualId: String = "",
    val title: String = "",
    val steps: List<String> = emptyList(),
    val targetDevice: String = "PC"
) {
    companion object {
        fun fromJson(json: JSONObject): SkyRitualExecuteRequest {
            val arr = json.optJSONArray("steps") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
            return SkyRitualExecuteRequest(
                ritualId = json.optString("ritual_id", json.optString("ritualId", "")),
                title = json.optString("title", ""),
                steps = list,
                targetDevice = json.optString("target_device", "PC")
            )
        }
    }
}

@Keep
data class SkyRitualFrictionEvent(
    val ritualId: String = "",
    val reason: String = "",
    val dismissedWithinMs: Long = 0L,
    val device: String = "PC"
) {
    companion object {
        fun fromJson(json: JSONObject): SkyRitualFrictionEvent = SkyRitualFrictionEvent(
            ritualId = json.optString("ritual_id", ""),
            reason = json.optString("reason", ""),
            dismissedWithinMs = json.optLong("dismissed_within_ms", 0L),
            device = json.optString("device", "PC")
        )
    }
}

@Keep
data class SkyYouTubePlayRequest(
    val query: String = "",
    val browser: String = "",
    val startTimestampSec: Int = 0
) {
    companion object {
        fun fromJson(json: JSONObject): SkyYouTubePlayRequest = SkyYouTubePlayRequest(
            query = json.optString("query", ""),
            browser = json.optString("browser", ""),
            startTimestampSec = json.optInt("start_timestamp_sec", json.optInt("startTimestampSec", 0))
        )
    }
}

@Keep
data class SkyYouTubeControlRequest(
    val action: String = "pause",
    val seekSeconds: Int = 0
) {
    companion object {
        fun fromJson(json: JSONObject): SkyYouTubeControlRequest = SkyYouTubeControlRequest(
            action = json.optString("action", "pause"),
            seekSeconds = json.optInt("seek_seconds", json.optInt("seekSeconds", 0))
        )
    }
}

@Keep
data class SkyVoiceEndpointState(
    val owner: String = SkyWave6Contract.VOICE_OWNER_PHONE,
    val revision: Long = 0L,
    val reason: String = "",
    val pcVoiceReady: Boolean = false,
    val timestampMs: Long = 0L
) {
    fun toJson(type: String = SkyWave6Contract.TYPE_VOICE_ENDPOINT_HANDOFF): JSONObject = JSONObject()
        .put("type", type)
        .put("owner", owner)
        .put("revision", revision)
        .put("reason", reason)
        .put("pc_voice_ready", pcVoiceReady)
        .put("timestamp_ms", timestampMs)

    companion object {
        fun fromJson(json: JSONObject): SkyVoiceEndpointState = SkyVoiceEndpointState(
            owner = json.optString("owner", SkyWave6Contract.VOICE_OWNER_PHONE).uppercase(),
            revision = json.optLong("revision", 0L),
            reason = json.optString("reason", ""),
            pcVoiceReady = json.optBoolean("pc_voice_ready", json.optBoolean("pcVoiceReady", false)),
            timestampMs = json.optLong("timestamp_ms", json.optLong("timestampMs", 0L))
        )
    }
}

@Keep
data class SkyDaemonHelloPayload(
    val skySchemaVersion: String = SkyWave6Contract.SKY_SCHEMA_VERSION,
    val apiKeyConfigured: Boolean = false,
    val apiKeyFingerprintSha256: String = "",
    val pcVoiceReady: Boolean = false,
    val voiceEndpointOwner: String = SkyWave6Contract.VOICE_OWNER_PHONE,
    val voiceEndpointRevision: Long = 0L,
    val capabilitiesSky: List<String> = emptyList()
) {
    companion object {
        fun fromJson(json: JSONObject): SkyDaemonHelloPayload {
            val caps = SkyWave6Contract.parseCapabilitiesSky(json)
            return SkyDaemonHelloPayload(
                skySchemaVersion = json.optString(
                    "sky_schema_version",
                    json.optString("skySchemaVersion", SkyWave6Contract.SKY_SCHEMA_VERSION)
                ),
                apiKeyConfigured = json.optBoolean("api_key_configured", json.optBoolean("apiKeyConfigured", false)),
                apiKeyFingerprintSha256 = json.optString(
                    "api_key_fingerprint_sha256",
                    json.optString("apiKeyFingerprintSha256", "")
                ),
                pcVoiceReady = json.optBoolean("pc_voice_ready", json.optBoolean("pcVoiceReady", false)),
                voiceEndpointOwner = json.optString(
                    "voice_endpoint_owner",
                    json.optString("voiceEndpointOwner", SkyWave6Contract.VOICE_OWNER_PHONE)
                ).uppercase(),
                voiceEndpointRevision = json.optLong("voice_endpoint_revision", 0L),
                capabilitiesSky = caps
            )
        }
    }
}

@Keep
data class SkyApiKeySyncAckPayload(
    val status: String = "error",
    val apiKeyFingerprintSha256: String = "",
    val apiKeyConfigured: Boolean = false,
    val pcVoiceReady: Boolean = false,
    val reason: String = "",
    val timestampMs: Long = 0L
) {
    companion object {
        fun fromJson(json: JSONObject): SkyApiKeySyncAckPayload = SkyApiKeySyncAckPayload(
            status = json.optString("status", if (json.optBoolean("ok", false)) "ok" else "error"),
            apiKeyFingerprintSha256 = json.optString("api_key_fingerprint_sha256", ""),
            apiKeyConfigured = json.optBoolean("api_key_configured", false),
            pcVoiceReady = json.optBoolean("pc_voice_ready", false),
            reason = json.optString("reason", ""),
            timestampMs = json.optLong("timestamp_ms", 0L)
        )
    }
}

@Keep
enum class SpotlightMode(val wireValue: String) {
    AUTO_ACT("auto_act"),
    GUIDE_ME("guide_me");

    companion object {
        fun fromWire(raw: String?): SpotlightMode {
            val clean = raw.orEmpty().trim().lowercase()
            return if (clean in setOf("guide", "guide_me", "secure", "pointer")) GUIDE_ME else AUTO_ACT
        }
    }
}

@Keep
data class SkyVisualSpotlightPayload(
    val spotlightId: String = "",
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val label: String = "",
    val arrowDir: String = "down",
    val ttlMs: Long = 6_000L,
    val dpiScale: Float = 1.0f,
    val mode: SpotlightMode = SpotlightMode.AUTO_ACT,
    val taskEpoch: Long = 0L,
    val coordsArePhysical: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("spotlight_id", spotlightId)
        .put(
            "rect",
            JSONObject()
                .put("left", left)
                .put("top", top)
                .put("right", right)
                .put("bottom", bottom)
        )
        .put("label", label)
        .put("arrow_dir", arrowDir)
        .put("ttl_ms", ttlMs.coerceIn(500L, 6_000L))
        .put("dpi_scale", dpiScale.toDouble())
        .put("mode", mode.wireValue)
        .put("task_epoch", taskEpoch)
        .put("coords_are_physical", coordsArePhysical)

    companion object {
        fun fromJson(json: JSONObject): SkyVisualSpotlightPayload {
            val r = json.optJSONObject("rect") ?: json
            return SkyVisualSpotlightPayload(
                spotlightId = json.optString("spotlight_id", json.optString("spotlightId", "")),
                left = r.optInt("left", 0),
                top = r.optInt("top", 0),
                right = r.optInt("right", 0),
                bottom = r.optInt("bottom", 0),
                label = json.optString("label", json.optString("target_query", "")),
                arrowDir = json.optString("arrow_dir", json.optString("arrowDir", "down")),
                ttlMs = json.optLong("ttl_ms", json.optLong("ttlMs", 6_000L)).coerceIn(500L, 6_000L),
                dpiScale = json.optDouble("dpi_scale", 1.0).toFloat().coerceIn(0.5f, 4.0f),
                mode = SpotlightMode.fromWire(json.optString("mode", "auto_act")),
                taskEpoch = json.optLong("task_epoch", json.optLong("taskEpoch", 0L)),
                coordsArePhysical = json.optBoolean("coords_are_physical", json.optBoolean("coordsArePhysical", true))
            )
        }
    }
}

@Keep
data class SkyDiagnosticsSnapshot(
    val uiaReady: Boolean = true,
    val dpiMode: String = "V2",
    val voiceOwner: String = SkyWave6Contract.VOICE_OWNER_PHONE,
    val keySyncStatus: String = "PHONE_ONLY",
    val lastFlushMs: Long = 0L,
    val lastTtftMs: Long = 0L,
    val contextCompressionActive: Boolean = false,
    val pcVoiceReady: Boolean = false
) {
    fun toCompactStripText(): String {
        val uia = if (uiaReady) "READY" else "WAIT"
        val comp = if (contextCompressionActive) "ON" else "OFF"
        return "UIA=$uia | DPI=$dpiMode | VoiceOwner=$voiceOwner | KeySync=$keySyncStatus | Flush=${lastFlushMs}ms | TTFT=${lastTtftMs}ms | Comp=$comp"
    }
}
