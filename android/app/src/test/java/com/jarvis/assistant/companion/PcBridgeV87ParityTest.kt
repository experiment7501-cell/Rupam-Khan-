package com.jarvis.assistant.companion

import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.pcautomation.PcDaemonBundleExporter
import com.jarvis.assistant.pcautomation.PcPairingPayloadParser
import com.jarvis.assistant.pcautomation.PcTunnelCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for JARVIS V5.6 Zero-Touch Local E2EE PC Tunnel pairing & installer parity:
 * - Strict Direct Local LAN IP validation (RFC1918 + loopback ONLY; rejects Tailscale & public IPs)
 * - 1-Command PowerShell Auto-Setup generator (GitHub raw default, editable in Dev Vault, zero Vercel)
 * - Strict `jarvis-pair://v1?...` and manual `WSS URL + Token + Cert Pin` parser
 */
class PcBridgeV87ParityTest {

    private val validToken = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"
    private val validPin = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    @Test
    fun `isDirectLocalLanHost allows RFC1918 and loopback and rejects Tailscale and public IPs`() {
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("127.0.0.1"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("192.168.1.42"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("10.0.0.12"))
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("172.20.10.4"))

        // Tailscale CGNAT / domains and public hosts MUST be rejected in V5.6
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("100.88.12.5"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("my-pc.tailnet.ts.net"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("8.8.8.8"))
        assertFalse(PcTunnelCrypto.isDirectLocalLanHost("evil.example.com"))
    }

    @Test
    fun `pairing parser requires encrypted wss scheme, local LAN IP, 256-bit token, and SPKI certPin`() {
        val okManual = PcPairingPayloadParser.parseManual(
            rawWssUrl = "wss://192.168.1.42:8766",
            rawToken = validToken,
            rawCertPin = validPin,
            rawDeviceName = "Workstation"
        )
        assertTrue(okManual.ok)
        assertNotNull(okManual.credentials)
        assertEquals("192.168.1.42", okManual.credentials!!.lastKnownIp)
        assertEquals(8766, okManual.credentials!!.wssPort)

        val rejectedWs = PcPairingPayloadParser.parseManual(
            rawWssUrl = "ws://192.168.1.42:8766",
            rawToken = validToken,
            rawCertPin = validPin
        )
        assertFalse(rejectedWs.ok)

        val rejectedHttp = PcPairingPayloadParser.parseManual(
            rawWssUrl = "http://192.168.1.42:8766",
            rawToken = validToken,
            rawCertPin = validPin
        )
        assertFalse(rejectedHttp.ok)

        val rejectedNoPin = PcPairingPayloadParser.parseManual(
            rawWssUrl = "wss://192.168.1.42:8766",
            rawToken = validToken,
            rawCertPin = ""
        )
        assertFalse(rejectedNoPin.ok)
    }

    @Test
    fun `buildOneLinePowerShellCommand generates exact V56 GitHub raw installer command`() {
        val defaultCmd = PcDaemonBundleExporter.buildOneLinePowerShellCommand()
        assertEquals(
            "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; " +
                "& ([scriptblock]::Create((irm '${JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL}/install_jarvis_pc.ps1'))) " +
                "-SourceBaseUrl '${JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL}'",
            defaultCmd
        )
        assertFalse(defaultCmd.contains("vercel", ignoreCase = true))

        val customCmd = PcDaemonBundleExporter.buildOneLinePowerShellCommand(
            "https://raw.githubusercontent.com/myuser/myrepo/main/pc_daemon/"
        )
        assertTrue(customCmd.contains("https://raw.githubusercontent.com/myuser/myrepo/main/pc_daemon/install_jarvis_pc.ps1"))

        // Non-HTTPS URLs fall back safely to the default HTTPS GitHub raw base
        val insecureFallback = PcDaemonBundleExporter.normalizeInstallerBaseUrl("http://insecure.example.com/pc")
        assertEquals(JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL, insecureFallback)
    }
}
