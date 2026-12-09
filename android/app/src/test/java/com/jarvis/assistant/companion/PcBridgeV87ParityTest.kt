package com.jarvis.assistant.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for 100% v87 Desktop PC Automation Bridge parity:
 * - Smart URL normalizer (`localhost` / `local host` -> `127.0.0.1:8765`, LAN auto-port, scheme rejection)
 * - Exact 1-Command PowerShell generator (`PC + Android` vs `Localhost Only`)
 * - Offline-ready standalone `.ps1` generator with UTF-8 Base64 embedded `jarvis_os_bridge.py`
 */
class PcBridgeV87ParityTest {

    @Test
    fun `normalizeBridgeUrl normalizes localhost, local host, and private LAN IPs with default port 8765`() {
        val blank = PcBridgeInstallerGenerator.normalizeBridgeUrl("")
        assertTrue(blank.ok)
        assertEquals("http://127.0.0.1:8765", blank.url)
        assertTrue(blank.isLoopback)

        val spaced = PcBridgeInstallerGenerator.normalizeBridgeUrl("local host")
        assertTrue(spaced.ok)
        assertEquals("http://127.0.0.1:8765", spaced.url)
        assertTrue(spaced.isLoopback)

        val lanNoPort = PcBridgeInstallerGenerator.normalizeBridgeUrl("192.168.1.42")
        assertTrue(lanNoPort.ok)
        assertEquals("http://192.168.1.42:8765", lanNoPort.url)
        assertTrue(lanNoPort.isPrivateLan)

        val customPort = PcBridgeInstallerGenerator.normalizeBridgeUrl("http://10.0.0.12:9100/")
        assertTrue(customPort.ok)
        assertEquals("http://10.0.0.12:9100", customPort.url)
    }

    @Test
    fun `normalizeBridgeUrl rejects non-http schemes`() {
        val ftp = PcBridgeInstallerGenerator.normalizeBridgeUrl("ftp://192.168.1.10:8765")
        assertFalse(ftp.ok)
        assertTrue(ftp.error.isNotBlank())

        val js = PcBridgeInstallerGenerator.normalizeBridgeUrl("javascript:alert(1)")
        assertFalse(js.ok)
    }

    @Test
    fun `buildOneLinePowerShellCommand generates exact v87 PC+Android and Localhost Only commands`() {
        val lanCmd = PcBridgeInstallerGenerator.buildOneLinePowerShellCommand(
            origin = "https://jarvis-chat-bot-seven.vercel.app/",
            localOnly = false
        )
        assertEquals(
            "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; " +
                "& ([scriptblock]::Create((irm 'https://jarvis-chat-bot-seven.vercel.app/install-jarvis-pc.ps1'))) " +
                "-SourceBaseUrl 'https://jarvis-chat-bot-seven.vercel.app'",
            lanCmd
        )
        assertFalse(lanCmd.contains("-LocalOnly"))

        val localCmd = PcBridgeInstallerGenerator.buildOneLinePowerShellCommand(
            origin = "https://jarvis-chat-bot-seven.vercel.app",
            localOnly = true
        )
        assertTrue(localCmd.endsWith(" -LocalOnly"))
    }

    @Test
    fun `buildStandalonePowerShellInstaller embeds source origin, localOnly switch, and Base64 bridge script`() {
        val sampleTemplate = """
            param(
                [string]${'$'}SourceBaseUrl = 'https://old.example.com',
                [switch]${'$'}LocalOnly
            )
            if (${'$'}false -and -not ${'$'}PSBoundParameters.ContainsKey('LocalOnly')) { ${'$'}LocalOnly = ${'$'}true }
            ${'$'}EmbeddedBridgeBase64 = ''
        """.trimIndent()

        val rendered = PcBridgeInstallerGenerator.buildStandalonePowerShellInstaller(
            templateScript = sampleTemplate,
            sourceBaseUrl = "https://jarvis-chat-bot-seven.vercel.app",
            localOnlyDefault = true,
            embeddedBridgePython = "print('JARVIS Bridge Ready')\n"
        )

        assertTrue(rendered.contains("[string]\$SourceBaseUrl = 'https://jarvis-chat-bot-seven.vercel.app'"))
        assertTrue(rendered.contains("if (\$true -and -not \$PSBoundParameters.ContainsKey('LocalOnly'))"))
        assertFalse(rendered.contains("\$EmbeddedBridgeBase64 = ''"))
        assertTrue(rendered.contains("\$EmbeddedBridgeBase64 = '"))
    }
}
