package com.jarvis.assistant.sky

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.handoff.OneSoulHandoffRuntime
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.pcautomation.PcDaemonBundleExporter
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.NativeAudioEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JARVIS V7.5 Ultimate ("Sky-Mode") Wave 6 Final Production Gates 38-51 (Android side).
 * Keeps Waves 1-5 tests completely untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rIN")
class JarvisV75SkyFinalParityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
        GeminiLiveClient.resetWhisperDedup()
    }

    @Test
    fun gate38_exactGeminiLiveSetupSchemaAndWhisperDedup() {
        val payload = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Speak warmly using respectful Aap.",
            functionDeclarations = JSONArray(),
            webSearchEnabled = true,
            enableContextWindowCompression = true
        )
        val setup = payload.getJSONObject("setup")
        val cwc = setup.getJSONObject("contextWindowCompression")
        assertEquals(24_000, cwc.getInt("triggerTokens"))
        val sliding = cwc.getJSONObject("slidingWindow")
        assertEquals(12_000, sliding.getInt("targetTokens"))
        assertFalse(sliding.has("triggerTokens"))

        val rt = setup.getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", rt.getString("activityHandling"))
        val vad = rt.getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_LOW", vad.getString("startOfSpeechSensitivity"))
        assertEquals("END_SENSITIVITY_HIGH", vad.getString("endOfSpeechSensitivity"))
        assertEquals(150, vad.getInt("prefixPaddingMs"))
        assertEquals(380, vad.getInt("silenceDurationMs"))
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.contextCompressionActive)

        // Delta-only whisper dedup
        assertFalse(GeminiLiveClient.shouldSuppressDuplicateWhisper("[STATE] Battery 80%"))
        assertTrue(GeminiLiveClient.shouldSuppressDuplicateWhisper("  [state]   battery 80% "))
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.whispersSuppressedDedup)

        // 300ms 16kHz pre-roll constant parity
        assertEquals(9_600, NativeAudioEngine.PREROLL_16K_300MS_BYTES)
    }

    @Test
    fun gate42_voiceArbitratorActiveCallProtectionAndOptInAutoTransfer() {
        val rt = OneSoulHandoffRuntime.createForTesting(context)
        val repo = UserConfigRepository.getInstance(context)
        assertFalse(repo.configFlow.value.autoTransferActiveCallToPcOnUnlock)

        // Simulate PC ready and active phone call with default OFF
        val hello = JSONObject()
            .put("type", SkyWave6Contract.TYPE_DAEMON_HELLO)
            .put("sky_schema_version", SkyWave6Contract.SKY_SCHEMA_VERSION)
            .put("api_key_configured", true)
            .put("api_key_fingerprint_sha256", "abcdef123456")
            .put("pc_voice_ready", true)
            .put("voice_endpoint_owner", "PHONE")
            .put("voice_endpoint_revision", 1L)
        assertTrue(rt.handleInboundEnvelope(hello))
        rt.setPhoneCallActive(true)
        rt.setAutoTransferActiveCallToPcOnUnlock(false)

        assertEquals("PHONE", rt.evaluateVoiceOwnerOnPcUnlock(pcUnlocked = true))
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.activeCallProtectedCount >= 1L)

        // Remote attempt to steal active call while toggle is OFF is rejected
        val remoteSteal = SkyVoiceEndpointState(
            owner = "PC",
            revision = 5L,
            reason = "unlock",
            pcVoiceReady = true,
            timestampMs = System.currentTimeMillis()
        )
        assertFalse(rt.applyRemoteVoiceEndpointState(remoteSteal))
        assertEquals("PHONE", rt.voiceOwner)

        // Opt-in toggle ON + pcVoiceReady == true transfers cleanly to PC
        rt.setAutoTransferActiveCallToPcOnUnlock(true)
        assertEquals("PC", rt.evaluateVoiceOwnerOnPcUnlock(pcUnlocked = true))

        // Stale revision rejected
        assertFalse(
            rt.applyRemoteVoiceEndpointState(
                SkyVoiceEndpointState(owner = "PHONE", revision = rt.voiceEndpointRevision - 1L)
            )
        )
        assertEquals("PC", rt.voiceOwner)

        // Disconnect triggers 0ms failover to PHONE
        rt.onTunnelDisconnected("network_drop")
        assertEquals("PHONE", rt.voiceOwner)
        assertTrue(JarvisPipelineDiagnostics.lastTurnSnapshot.value.voiceEndpointDisconnectFailovers >= 1L)
    }

    @Test
    fun gate43_keySyncAckAndFingerprintParity() {
        val rt = OneSoulHandoffRuntime.createForTesting(context)
        val fp = SkyWave6Contract.computeKeyFingerprintSha256("AIzaWAVE6_ANDROID_PARITY_12345")
        assertEquals(12, fp.length)

        val ackJson = JSONObject()
            .put("type", SkyWave6Contract.TYPE_API_KEY_SYNC_ACK)
            .put("status", "ok")
            .put("api_key_fingerprint_sha256", fp)
            .put("api_key_configured", true)
            .put("pc_voice_ready", true)
            .put("timestamp_ms", System.currentTimeMillis())
        assertTrue(rt.handleInboundEnvelope(ackJson))
        val snap = JarvisPipelineDiagnostics.lastTurnSnapshot.value
        assertEquals("SYNCED", snap.apiKeySyncStatus)
        assertEquals(fp, snap.apiKeySyncFingerprint)
        assertTrue(snap.pcVoiceReady)
    }

    @Test
    fun gate44_visualSpotlightDtoAndOverlaySafety() {
        val payload = SkyVisualSpotlightPayload.fromJson(
            JSONObject()
                .put("spotlight_id", "sp_44")
                .put(
                    "rect",
                    JSONObject().put("left", 40).put("top", 80).put("right", 240).put("bottom", 140)
                )
                .put("label", "Submit")
                .put("arrow_dir", "down")
                .put("ttl_ms", 6_000L)
                .put("dpi_scale", 2.0)
        )
        assertEquals("sp_44", payload.spotlightId)
        assertEquals("Submit", payload.label)
        assertEquals(6_000L, payload.ttlMs)
        assertEquals(2.0f, payload.dpiScale, 0.01f)

        val overlay = VisualSpotlightOverlay { null }
        assertTrue(overlay.showSpotlight(payload))
        assertNotNull(overlay.activeSpotlight)
        overlay.dismiss("test")
        assertEquals(null, overlay.activeSpotlight)
    }

    @Test
    fun gate45_to_51_18ToolRegistryDtosHealthCheckAndV75ZipName() = runBlocking {
        assertEquals(18, SkyWave6Contract.SKY_CAPABILITIES_18.size)
        assertTrue(SkyWave6Contract.SKY_CAPABILITIES_18.contains("sky_visual_spotlight"))
        assertTrue(SkyWave6Contract.SKY_CAPABILITIES_18.contains("sky_pc_live_voice_control"))
        assertTrue(SkyWave6Contract.SKY_CAPABILITIES_18.contains("sky_voice_endpoint_handoff"))

        assertEquals("JARVIS_PC_Daemon_V75_OfflineBundle.zip", PcDaemonBundleExporter.OFFLINE_ZIP_NAME)

        // Verify android_visual_spotlight declared with explicit required list
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = emptyList()
        )
        var foundSpotlight = false
        for (i in 0 until decls.length()) {
            val d = decls.getJSONObject(i)
            if (d.optString("name") == "android_visual_spotlight") {
                val req = d.getJSONObject("parameters").getJSONArray("required")
                assertEquals("label", req.getString(0))
                foundSpotlight = true
            }
        }
        assertTrue(foundSpotlight)

        // Verify all 15 DTO parsers handle empty/unknown JSON fields without crashing
        val empty = JSONObject().put("unknown_future_field", "ignored")
        assertNotNull(SkyChainRequest.fromJson(empty))
        assertNotNull(SkyStepTelemetry.fromJson(empty))
        assertNotNull(SkyApprovalPrompt.fromJson(empty))
        assertNotNull(SkyHandoffPayload.fromJson(empty))
        assertNotNull(SkyTaskWatchConfig.fromJson(empty))
        assertNotNull(SkyPcActivitySnapshot.fromJson(empty))
        assertNotNull(SkyRitualExecuteRequest.fromJson(empty))
        assertNotNull(SkyRitualFrictionEvent.fromJson(empty))
        assertNotNull(SkyYouTubePlayRequest.fromJson(empty))
        assertNotNull(SkyYouTubeControlRequest.fromJson(empty))
        assertNotNull(SkyVoiceEndpointState.fromJson(empty))
        assertNotNull(SkyDaemonHelloPayload.fromJson(empty))
        assertNotNull(SkyApiKeySyncAckPayload.fromJson(empty))
        assertNotNull(SkyVisualSpotlightPayload.fromJson(empty))
        assertTrue(SkyDiagnosticsSnapshot().toCompactStripText().contains("VoiceOwner="))

        // Verify off-main-thread V75HealthCheckRunner returns honest rows
        val runner = V75HealthCheckRunner {
            HealthCheckProbeSnapshot(
                micAudioReady = true,
                hardwareAecAttached = true,
                accessibilityEnabled = true,
                canPerformGestures = true,
                canTakeScreenshot = true,
                pcTunnelConnected = false,
                pcSupportsPush = false,
                keySyncFingerprint = "",
                keySyncStatus = "PHONE_ONLY",
                voiceOwner = "PHONE",
                pcVoiceReady = false,
                memoryHygieneHealthy = true,
                youtubeRouterReady = true
            )
        }
        val rows = runner.runAll()
        assertEquals(7, rows.size)
        assertEquals(HealthCheckStatus.GREEN, rows.first { it.id == "audio_aec" }.status)
        assertEquals(HealthCheckStatus.WARN, rows.first { it.id == "pc_tunnel" }.status)
    }
}
