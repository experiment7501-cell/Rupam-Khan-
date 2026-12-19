package com.jarvis.assistant.pcautomation

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.security.auth.x500.X500Principal

/**
 * JARVIS V5.6 — Comprehensive 10-Scenario Zero-Touch Local E2EE PC Tunnel Test Suite.
 *
 * Runs cleanly under Robolectric `@Config(sdk = [35])`:
 * 1. Legacy Purge & Direct Local LAN Host Guard (Zero Tailscale / Vercel / Unencrypted WS)
 * 2. QR `jarvis-pair://v1` & Manual (`WSS URL + Token + Cert Pin`) Pairing + Encrypted SQLite v19
 * 3. Strict SPKI Certificate Pinning, MITM Rejection, Mutual HMAC-SHA256 & `<= 30s` Anti-Replay
 * 4. 4-Layer Discovery, Signed Hotspot Gateway UDP Knock & Dynamic IP Migration
 * 5. PC Power-Cycle Battery-Safe Exponential Backoff (`2s -> 5s -> 15s -> 30s -> passive UDP`)
 * 6. Android 15–17 Crash-Safe Background Guardian (FGS Denial Fallback, Boot/Hotspot Receiver, Battery Intent)
 * 7. 5× Reconnect Idempotent UUID Delta Auto-Sync (Zero Duplicate SQLite Rows)
 * 8. PC Kill-Switch `KILL_SWITCH_TRIGGERED` Push -> `DeviceElectionLock` + `OtavSelfHealingFsm` Hard No-Retry Lock
 * 9. 1-Command PowerShell Generator & Complete 17-File Offline Multi-File ZIP Bundle Exporter
 * 10. Atomic Unpair & Complete Fresh-Start Wipe (Preserves Day-0 `roast_tolerance = 15`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisZeroTouchPcTunnelTest {

    private lateinit var context: Context

    private val sampleToken = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val samplePin = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    private val alternatePin = "sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PcTunnelCrypto.clearReplayCacheForTesting()
        PcAutoSyncCoordinator.clearQueueForTesting()
        PcTunnelBackgroundGuardian.resetForTesting()
        DeviceElectionLock.clearForTesting()
        ZeroTouchPcTunnel.getInstance(context).testConnectHook = null
        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
    }

    @After
    fun tearDown() {
        ZeroTouchPcTunnel.getInstance(context).testConnectHook = null
        ZeroTouchPcTunnel.getInstance(context).unpairAndWipe(wipeSkillsAndAudits = true)
        PcTunnelBackgroundGuardian.resetForTesting()
        PcTunnelCrypto.clearReplayCacheForTesting()
        PcAutoSyncCoordinator.clearQueueForTesting()
        DeviceElectionLock.clearForTesting()
    }

    // -------------------------------------------------------------------------
    // Scenario 1: Legacy Purge & Strict Direct Local LAN Host Guard
    // -------------------------------------------------------------------------
    @Test
    fun scenario01_legacyPurgeAndDirectLocalLanGuard_rejectsTailscalePublicIpsAndUnencryptedWs() {
        // Direct RFC1918 LAN & Phone Hotspot subnets + localhost allowed
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("127.0.0.1"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("192.168.1.42"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("192.168.43.15"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("10.0.0.19"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("172.20.10.2"))

        // Tailscale CGNAT (100.64.0.0/10), *.ts.net, public IPs, and external domains rejected
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("100.64.0.5"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("100.101.202.3"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("desktop.tailnet.ts.net"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("8.8.8.8"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("1.1.1.1"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("jarvis-chat-bot-seven.vercel.app"))

        // Unencrypted ws:// and http:// schemes strictly rejected
        assertFalse(PcPairingPayloadParser.parseManual("ws://192.168.1.42:8766", sampleToken, samplePin).ok)
        assertFalse(PcPairingPayloadParser.parseManual("http://192.168.1.42:8766", sampleToken, samplePin).ok)
        assertFalse(PcPairingPayloadParser.parseManual("https://192.168.1.42:8766", sampleToken, samplePin).ok)

        // All 113 PC capabilities present with zero Tailscale references (PC Vault & Sentinel Alert purged)
        assertEquals(113, PcCapabilityRegistry.EXPECTED_TOTAL_CAPABILITIES)
        assertEquals(113, PcCapabilityRegistry.allCapabilities.size)
        assertTrue(
            "No PC capability may reference legacy Tailscale",
            PcCapabilityRegistry.allCapabilities.none {
                it.title.contains("tailscale", ignoreCase = true) ||
                    it.keywords.any { kw -> kw.contains("tailscale", ignoreCase = true) }
            }
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 2: QR & Manual Pairing + Encrypted SQLite v19 Persistence
    // -------------------------------------------------------------------------
    @Test
    fun scenario02_qrAndManualPairing_persistsEncryptedCredentialsInSqliteV19() {
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

        // 1-line jarvis-pair://v1 QR / paste bundle
        val qrUri = "jarvis-pair://v1?url=wss%3A%2F%2F192.168.1.55%3A8766&token=$sampleToken" +
            "&certPin=sha256%2FAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D" +
            "&deviceId=pc_alpha_01&name=StudioRig&discoveryPort=47821&killKey=Pause"
        val qrParsed = PcPairingPayloadParser.parseManualOrBundle(qrUri, nowMs = 1_760_980_000_000L)
        assertTrue(qrParsed.ok)
        val creds = qrParsed.credentials!!
        assertEquals("pc_alpha_01", creds.deviceId)
        assertEquals("StudioRig", creds.deviceName)
        assertEquals("192.168.1.55", creds.lastKnownIp)
        assertEquals(8766, creds.wssPort)
        assertEquals(PcKillSwitchTriggerKey.PAUSE, creds.killSwitchKey)

        // Manual pairing REQUIRES certPin (never silently bypassed)
        val missingPin = PcPairingPayloadParser.parseManual("wss://192.168.1.55:8766", sampleToken, "")
        assertFalse(missingPin.ok)
        val shortToken = PcPairingPayloadParser.parseManual("wss://192.168.1.55:8766", "short_secret", samplePin)
        assertFalse(shortToken.ok)

        // Persist encrypted in SQLite v19 & verify exact roundtrip
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        tunnel.pairWithCredentials(creds, autoConnect = false)
        val reloaded = JarvisAutonomousDatabase.getInstance(context).getPcTunnelCredentials()
        assertNotNull(reloaded)
        assertEquals("pc_alpha_01", reloaded!!.deviceId)
        assertEquals(sampleToken, reloaded.token)
        assertEquals(samplePin, reloaded.certPin)
        assertEquals(PcKillSwitchTriggerKey.PAUSE, reloaded.killSwitchKey)
        assertTrue(tunnel.snapshot.value.isPaired)
    }

    // -------------------------------------------------------------------------
    // Scenario 3: SPKI Cert Pinning, MITM Rejection, Mutual HMAC & <=30s Anti-Replay
    // -------------------------------------------------------------------------
    @Test
    fun scenario03_spkiPinningMitmRejectionMutualHmacAndAntiReplay_strictlyEnforced() {
        // Normalize URL-safe and standard Base64 SPKI pins
        val normalized = PcTunnelCrypto.normalizeCertPin(samplePin)
        assertEquals(samplePin, normalized)
        assertNull(PcTunnelCrypto.normalizeCertPin("sha256/not_32_bytes"))

        // Verify TrustManager rejects empty/unmatched certificates (MITM protection)
        val trustManager = PcTunnelCrypto.createPinnedTrustManager(samplePin)
        var mitmRejected = false
        try {
            trustManager.checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        } catch (_: Exception) {
            mitmRejected = true
        }
        assertTrue("Empty server chain must be rejected", mitmRejected)

        // Verify distinct SPKI pins never collide
        val fakeCertA = createStubCertWithPublicKey(generateEcPublicKey())
        val fakeCertB = createStubCertWithPublicKey(generateEcPublicKey())
        val pinA = PcTunnelCrypto.computeSpkiSha256Pin(fakeCertA)
        assertTrue(PcTunnelCrypto.verifyCertificatePin(fakeCertA, pinA))
        assertFalse("MITM cert with different key MUST fail SPKI pin check", PcTunnelCrypto.verifyCertificatePin(fakeCertB, pinA))
        assertFalse(PcTunnelCrypto.verifyCertificatePin(fakeCertA, alternatePin))

        // Mutual HMAC-SHA256 challenge-response + strict <= 30s skew + single-use nonce anti-replay
        val nowSec = 1_760_981_000L
        val cNonce = PcTunnelCrypto.generateNonceHex(16)
        val sNonce = PcTunnelCrypto.generateNonceHex(16)
        val serverMac = PcTunnelCrypto.computeHandshakeMac(sampleToken, "server", "pc_1", cNonce, sNonce, nowSec)
        assertTrue(PcTunnelCrypto.verifyHandshakeMac(sampleToken, "server", "pc_1", cNonce, sNonce, nowSec, serverMac, nowSec + 5L))
        // Replaying the exact same serverMac must fail immediately
        assertFalse(PcTunnelCrypto.verifyHandshakeMac(sampleToken, "server", "pc_1", cNonce, sNonce, nowSec, serverMac, nowSec + 6L))
        // Stale > 30s timestamp must fail
        val freshNonce = PcTunnelCrypto.generateNonceHex(16)
        val staleMac = PcTunnelCrypto.computeHandshakeMac(sampleToken, "server", "pc_1", cNonce, freshNonce, nowSec - 35L)
        assertFalse(PcTunnelCrypto.verifyHandshakeMac(sampleToken, "server", "pc_1", cNonce, freshNonce, nowSec - 35L, staleMac, nowSec))
    }

    // -------------------------------------------------------------------------
    // Scenario 4: 4-Layer Discovery, Hotspot Gateway Knock & Dynamic IP Migration
    // -------------------------------------------------------------------------
    @Test
    fun scenario04_fourLayerDiscoveryHotspotGatewayKnockAndIpMigration_updatesCredentials() {
        val creds = PcTunnelCredentials(
            deviceId = "pc_hotspot_01",
            deviceName = "LaptopPC",
            lastKnownIp = "192.168.1.40",
            wssPort = 8766,
            token = sampleToken,
            certPin = samplePin
        )
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        val connectedIps = mutableListOf<String>()
        tunnel.testConnectHook = { c, _ ->
            connectedIps.add(c.lastKnownIp)
            true
        }
        tunnel.pairWithCredentials(creds, autoConnect = false)

        // Signed UDP Knock packet from PC on Android Mobile Hotspot subnet (192.168.43.77)
        val nowSec = 1_760_982_000L
        val knockBytes = PcTunnelCrypto.buildSignedUdpKnockPacket(
            deviceId = creds.deviceId,
            wssPort = 8766,
            token = creds.token,
            epochSeconds = nowSec,
            nonce = "hotspot_knock_01"
        )
        val verified = PcTunnelCrypto.verifySignedUdpKnockPacket(
            rawBytes = knockBytes,
            senderIp = "192.168.43.77",
            expectedDeviceId = creds.deviceId,
            token = creds.token,
            nowEpochSeconds = nowSec + 2L
        )
        assertNotNull(verified)
        assertEquals("192.168.43.77", verified!!.senderIp)

        // Reject knock packets coming from public / Tailscale IPs
        val knockPublic = PcTunnelCrypto.buildSignedUdpKnockPacket(creds.deviceId, 8766, creds.token, nowSec, "pub_knock_02")
        assertNull(PcTunnelCrypto.verifySignedUdpKnockPacket(knockPublic, "100.88.10.2", creds.deviceId, creds.token, nowSec))

        // Signed active discovery ping packet has zero plaintext token
        val pingJson = String(PcTunnelCrypto.buildSignedDiscoveryPingPacket(creds.deviceId, 47821, creds.token, nowSec), Charsets.UTF_8)
        assertFalse(pingJson.contains(creds.token))
        assertTrue(pingJson.contains("jarvis_phone_ping_v56"))

        // Simulate Hotspot IP migration via discovery callback -> persists new IP automatically
        tunnel.onDiscoveryEndpointResolved(
            DiscoveredPcEndpoint(
                ip = "192.168.43.77",
                wssPort = 8766,
                layer = PcDiscoveryLayer.HOTSPOT_GATEWAY_KNOCK
            )
        )
        assertEquals("192.168.43.77", tunnel.currentCredentials()!!.lastKnownIp)
        assertEquals("192.168.43.77", JarvisAutonomousDatabase.getInstance(context).getPcTunnelCredentials()!!.lastKnownIp)
        assertEquals(PcDiscoveryLayer.HOTSPOT_GATEWAY_KNOCK, tunnel.snapshot.value.activeDiscoveryLayer)
    }

    // -------------------------------------------------------------------------
    // Scenario 5: PC Power-Cycle Battery-Safe Exponential Backoff & Reconnect
    // -------------------------------------------------------------------------
    @Test
    fun scenario05_pcPowerCycleExponentialBackoffAndAutoRecovery_verified() {
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        assertEquals(2_000L, tunnel.nextBackoffDelayMs(0))
        assertEquals(5_000L, tunnel.nextBackoffDelayMs(1))
        assertEquals(15_000L, tunnel.nextBackoffDelayMs(2))
        assertEquals(30_000L, tunnel.nextBackoffDelayMs(3))
        assertNull("After 30s backoff, tunnel must park in passive UDP knock mode", tunnel.nextBackoffDelayMs(4))

        val creds = PcTunnelCredentials("pc_power_01", "WorkPC", "192.168.1.90", 8766, 47821, sampleToken, samplePin)
        tunnel.pairWithCredentials(creds, autoConnect = false)
        tunnel.handleSocketDisconnected("pc_powered_off")
        assertEquals(PcTunnelConnectionState.BACKOFF, tunnel.snapshot.value.state)
        assertEquals("Standby · Waiting for PC", tunnel.snapshot.value.consumerStatusPill)
    }

    // -------------------------------------------------------------------------
    // Scenario 6: Android 15–17 Crash-Safe Background Guardian & FGS Fallback
    // -------------------------------------------------------------------------
    @Test
    fun scenario06_android15To17BackgroundGuardianFgsFallbackAndBootReceiver_crashSafe() {
        val fallbackInvoked = AtomicBoolean(false)
        val ok = PcTunnelBackgroundGuardian.tryRunForegroundSafeOperation(
            context = context,
            block = { throw SecurityException("Simulated Android 15 FGS denial") },
            onFallbackToWorkManager = { fallbackInvoked.set(true) }
        )
        assertFalse(ok)
        assertTrue("FGS denial MUST fall back gracefully without crashing", fallbackInvoked.get())

        val batteryIntent = PcTunnelBackgroundGuardian.buildUnrestrictedBatteryIntent(context)
        assertNotNull(batteryIntent.action)

        // Boot / Hotspot broadcast handler executes cleanly even when paired
        val creds = PcTunnelCredentials("pc_guard_01", "GuardPC", "192.168.1.60", 8766, 47821, sampleToken, samplePin)
        ZeroTouchPcTunnel.getInstance(context).pairWithCredentials(creds, autoConnect = false)
        PcTunnelBackgroundGuardian.handleGuardianBroadcast(context, Intent.ACTION_BOOT_COMPLETED, skipWorkManager = true)
        assertTrue(ZeroTouchPcTunnel.getInstance(context).snapshot.value.bootReceiverArmed)
    }

    // -------------------------------------------------------------------------
    // Scenario 7: 5× Reconnect Idempotent UUID Delta Auto-Sync (0 Duplicate Rows)
    // -------------------------------------------------------------------------
    @Test
    fun scenario07_idempotentUuidDeltaAutoSync_5xReconnectProducesZeroDuplicates(): Unit = runBlocking {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val nowMs = 1_760_985_000_000L
        PcAutoSyncCoordinator.enqueueOfflineHandoff("note", "Finish V5.6 audit", eventId = "handoff_uuid_1")

        val transport = object : PcTunnelTransport {
            override suspend fun executeStep(step: PcPlannedStep, channelOverride: PcExecutionChannel) =
                PcStepExecutionResult(step.capability.id, step.capability.codeName, true, channelOverride, "OK")

            override suspend fun sendDeltaSync(deltaJson: String): String =
                """{
                    "ok": true,
                    "incomingSkills": [{
                        "eventId": "pc_evt_skill_1",
                        "skillId": "skill_vscode_build",
                        "triggerPhrase": "open vscode and build",
                        "normalizedKey": "open_vscode_and_build",
                        "stepsJson": "[]",
                        "capabilityIdsCsv": "#049"
                    }],
                    "telemetry": {"cpuPercent": 19.5, "ramPercent": 51.0, "batteryPercent": 88, "charging": true, "osLabel": "Windows 11"}
                }"""
        }

        val first = PcAutoSyncCoordinator.syncNow(context, transport, eventIdOverride = "sync_batch_uuid_1", nowMs = nowMs)
        assertTrue(first.ok)
        assertEquals(2, first.newlyAppliedEvents) // outbound delta + incoming skill
        assertEquals(0, first.skippedDuplicateEvents)
        assertEquals(1, first.flushedQueueCount)
        assertEquals(0, PcAutoSyncCoordinator.pendingQueueCount())

        // Repeat 4 more times (total 5× reconnects) with identical UUIDs -> ZERO duplicate rows
        repeat(4) { idx ->
            val rep = PcAutoSyncCoordinator.syncNow(context, transport, eventIdOverride = "sync_batch_uuid_1", nowMs = nowMs + (idx + 1) * 1_000L)
            assertTrue(rep.ok)
            assertEquals(0, rep.newlyAppliedEvents)
            assertEquals(2, rep.skippedDuplicateEvents)
        }
        assertEquals(1, db.getAllPcLearnedSkills().count { it.skillId == "skill_vscode_build" })
    }

    // -------------------------------------------------------------------------
    // Scenario 8: Remote PC Kill-Switch -> DeviceElectionLock + OTAV Hard No-Retry Lock
    // -------------------------------------------------------------------------
    @Test
    fun scenario08_remoteKillSwitchEvent_engagesDeviceLockAndBlocksOtavRetries(): Unit = runBlocking {
        val creds = PcTunnelCredentials("pc_kill_01", "KillTestPC", "192.168.1.77", 8766, 47821, sampleToken, samplePin)
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        tunnel.pairWithCredentials(creds, autoConnect = false)

        // Signed inbound KILL_SWITCH_TRIGGERED push from Windows daemon
        val nowSec = System.currentTimeMillis() / 1000L
        val eventId = "ks_evt_01"
        val reason = "KEYBOARD_DOUBLE_TAP"
        val detail = "Esc x2 within 210ms"
        val payload = "$reason|$detail"
        val mac = PcTunnelCrypto.signEnvelopePayload(creds.token, eventId, nowSec, payload)
        val msg = JSONObject().apply {
            put("type", "KILL_SWITCH_TRIGGERED")
            put("eventId", eventId)
            put("ts", nowSec)
            put("reason", reason)
            put("detail", detail)
            put("payload", payload)
            put("hmac", mac)
        }
        tunnel.handleInboundWssMessage(null, creds, PcDiscoveryLayer.LAST_KNOWN_IP, msg.toString())

        assertTrue("DeviceElectionLock MUST be engaged on verified PC kill-switch", DeviceElectionLock.isKillSwitchEngaged())
        assertEquals(reason, tunnel.snapshot.value.lastKillSwitchEvent?.reason)

        // Verify OTAV Self-Healing FSM performs ZERO retries on KILL_SWITCH_TRIGGERED
        DeviceElectionLock.releaseKillSwitch()
        val attempts = AtomicInteger(0)
        val step = HumanPcGoalPlanner.buildPlan("pc cpu status").steps.first()
        val killTransport = object : PcTunnelTransport {
            override suspend fun executeStep(step: PcPlannedStep, channelOverride: PcExecutionChannel): PcStepExecutionResult {
                attempts.incrementAndGet()
                return PcStepExecutionResult(
                    capabilityId = step.capability.id,
                    codeName = step.capability.codeName,
                    success = false,
                    channelUsed = channelOverride,
                    outputSummary = "",
                    error = "KILL_SWITCH_TRIGGERED: MOUSE_CORNER_SLAM"
                )
            }
        }
        val otav = OtavSelfHealingFsm.executeStepWithRecovery(step = step, transport = killTransport, maxRetries = 2)
        assertEquals(OtavPhase.ABORTED, otav.finalPhase)
        assertEquals("OTAV must NEVER retry after KILL_SWITCH_TRIGGERED", 1, attempts.get())
        assertTrue(DeviceElectionLock.isKillSwitchEngaged())
    }

    // -------------------------------------------------------------------------
    // Scenario 9: 1-Command PowerShell & Complete 17-File Offline Bundle Exporter
    // -------------------------------------------------------------------------
    @Test
    fun scenario09_oneCommandPowerShellAndComplete17FileOfflineBundleExporter_verified() {
        val cmd = PcDaemonBundleExporter.buildOneLinePowerShellCommand()
        assertTrue(cmd.contains(JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL))
        assertTrue(cmd.contains("install_jarvis_pc.ps1"))
        assertFalse(cmd.contains("vercel", ignoreCase = true))

        val assets = PcDaemonBundleExporter.listBundledDaemonAssets(context).sorted()
        val liveRuntimeFiles = listLivePcDaemonRuntimeFiles()
        assertTrue("Expected >= 29 bundled daemon files, found ${assets.size}", assets.size >= 29)
        assertEquals(
            "Bundled Android assets/pc_daemon/ must maintain 1:1 parity with live pc_daemon/ runtime files",
            liveRuntimeFiles,
            assets
        )
        listOf(
            "audio_shield.py",
            "context_sensor.py",
            "display_mapper.py",
            "handlers/__init__.py",
            "handlers/app_lifecycle.py",
            "handlers/base.py",
            "handlers/browser_research.py",
            "handlers/code_ide_git.py",
            "handlers/communication_mail.py",
            "handlers/filesystem_archive.py",
            "handlers/hybrid_uia_vision.py",
            "handlers/media_audio_display.py",
            "handlers/productivity_office.py",
            "handlers/system_health_power.py",
            "handlers/vault_studio_sentinel.py",
            "handlers/window_desktop.py",
            "health_guardian.py",
            "install_jarvis_pc.ps1",
            "jarvis_pc_daemon.py",
            "kill_switch.py",
            "ptt_overlay.py",
            "requirements.txt",
            "smart_clipboard.py",
            "studio/__init__.py",
            "studio/doc_converter.py",
            "studio/excel_engine.py",
            "studio/pptx_engine.py",
            "studio/preview_renderer.py",
            "uninstall_jarvis_pc.ps1"
        ).forEach { coreFile ->
            assertTrue("Missing legacy core daemon file: $coreFile", assets.contains(coreFile))
        }
        assertFalse(assets.any { it.startsWith("vault/") })

        val bundle = PcDaemonBundleExporter.exportCompleteOfflineBundleZip(context)
        assertNotNull(bundle)
        assertTrue(bundle!!.file.exists())
        assertTrue(bundle.file.length() > 10_000L)
        assertTrue(bundle.includedFiles.size >= 29)
        assertEquals(
            "Offline bundle ZIP must include every synced runtime file 1:1",
            liveRuntimeFiles,
            bundle.includedFiles.sorted()
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 10: Atomic Unpair & Complete Fresh-Start Wipe (Day-0 Parity)
    // -------------------------------------------------------------------------
    @Test
    fun scenario10_unpairAndFreshStartWipe_clearsTunnelAndPreservesDay0Defaults() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val creds = PcTunnelCredentials("pc_wipe_01", "WipePC", "192.168.1.99", 8766, 47821, sampleToken, samplePin)
        val tunnel = ZeroTouchPcTunnel.getInstance(context)
        tunnel.pairWithCredentials(creds, autoConnect = false)
        db.recordIdempotentPcSyncEvent("evt_wipe_1", "outbound_delta", "hash1", 1_760_990_000_000L)
        assertNotNull(db.getPcTunnelCredentials())

        val report = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context, nowMs = 1_760_990_005_000L)
        assertTrue(report.success)
        assertNull("Fresh-Start Wipe MUST erase pc_tunnel_credentials", db.getPcTunnelCredentials())
        assertFalse(tunnel.snapshot.value.isPaired)
        assertEquals(0, db.getAllPcLearnedSkills().size)
        assertEquals(0, db.getRecentPcActionAudits().size)
        assertEquals(CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE, db.getCompanionBondState().roastTolerance)
        assertNotEquals(0, CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE)
    }

    private fun generateEcPublicKey(): java.security.PublicKey {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair().public
    }

    private fun createStubCertWithPublicKey(pubKey: java.security.PublicKey): X509Certificate {
        return object : X509Certificate() {
            override fun getPublicKey(): java.security.PublicKey = pubKey
            override fun getEncoded(): ByteArray = pubKey.encoded
            override fun verify(key: java.security.PublicKey?) = Unit
            override fun verify(key: java.security.PublicKey?, sigProvider: String?) = Unit
            override fun toString(): String = "StubCert"
            override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
            override fun getExtensionValue(oid: String?): ByteArray? = null
            override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
            override fun hasUnsupportedCriticalExtension(): Boolean = false
            override fun checkValidity() = Unit
            override fun checkValidity(date: java.util.Date?) = Unit
            override fun getVersion(): Int = 3
            override fun getSerialNumber(): java.math.BigInteger = java.math.BigInteger.ONE
            override fun getIssuerDN(): java.security.Principal = X500Principal("CN=JARVIS")
            override fun getSubjectDN(): java.security.Principal = X500Principal("CN=JARVIS")
            override fun getNotBefore(): java.util.Date = java.util.Date(0)
            override fun getNotAfter(): java.util.Date = java.util.Date(Long.MAX_VALUE)
            override fun getTBSCertificate(): ByteArray = ByteArray(0)
            override fun getSignature(): ByteArray = ByteArray(0)
            override fun getSigAlgName(): String = "SHA256withECDSA"
            override fun getSigAlgOID(): String = "1.2.840.10045.4.3.2"
            override fun getSigAlgParams(): ByteArray? = null
            override fun getIssuerUniqueID(): BooleanArray? = null
            override fun getSubjectUniqueID(): BooleanArray? = null
            override fun getKeyUsage(): BooleanArray? = null
            override fun getBasicConstraints(): Int = -1
        }
    }

    private fun listLivePcDaemonRuntimeFiles(): List<String> {
        var cursor: File? = File(".").canonicalFile
        var pcDaemonDir: File? = null
        while (cursor != null) {
            val candidate = File(cursor, "pc_daemon")
            if (candidate.isDirectory && File(candidate, "jarvis_pc_daemon.py").isFile) {
                pcDaemonDir = candidate
                break
            }
            cursor = cursor.parentFile
        }
        val root = requireNotNull(pcDaemonDir) {
            "Could not locate live pc_daemon/ directory from ${File(".").canonicalPath}"
        }
        val excludedDirs = setOf("tests", "__pycache__", ".pytest_cache", ".venv")
        val out = mutableListOf<String>()
        fun walk(dir: File, relPrefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                val name = child.name
                if (child.isDirectory) {
                    if (name in excludedDirs) continue
                    val nextRel = if (relPrefix.isBlank()) name else "$relPrefix/$name"
                    walk(child, nextRel)
                } else if (child.isFile) {
                    if (name.endsWith(".pyc") || name.endsWith(".log")) continue
                    val rel = if (relPrefix.isBlank()) name else "$relPrefix/$name"
                    out.add(rel)
                }
            }
        }
        walk(root, "")
        return out.sorted()
    }
}
