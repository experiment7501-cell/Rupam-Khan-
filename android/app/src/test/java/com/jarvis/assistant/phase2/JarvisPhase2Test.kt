package com.jarvis.assistant.phase2

import com.jarvis.assistant.automation.AccessibilityTreePruner
import com.jarvis.assistant.automation.RawUiNode
import com.jarvis.assistant.pcautomation.PcTunnelCrypto
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.speech.OfflineCommandRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisPhase2Test {

    @Test
    fun accessibilityTreePruner_dropsOffscreenAndLayoutWrappersAndPrioritizesInteractive() {
        val raw = listOf(
            RawUiNode(0, "", "", "", "android.widget.FrameLayout", false, false, false, false, false, 0, 0, 1080, 2400),
            RawUiNode(1, "Hidden", "", "", "android.widget.TextView", false, false, false, false, false, 0, 2500, 1080, 2600),
            RawUiNode(2, "ZeroSize", "", "", "android.widget.TextView", false, false, false, false, false, 10, 10, 10, 10),
            RawUiNode(3, "Send", "Send", "com.whatsapp:id/send_btn", "android.widget.ImageButton", true, false, false, false, false, 900, 1800, 1040, 1920),
            RawUiNode(4, "Send", "Send", "com.whatsapp:id/send_btn", "android.widget.ImageButton", true, false, false, false, false, 902, 1802, 1040, 1920),
            RawUiNode(5, "Type a message", "", "com.whatsapp:id/entry", "android.widget.EditText", true, true, false, true, false, 100, 1800, 880, 1920)
        )

        val pruned = AccessibilityTreePruner.prune("com.whatsapp", 1080, 2400, raw)
        assertEquals(2, pruned.nodes.size)
        val first = pruned.nodes[0]
        assertEquals("send_btn", first.resIdSuffix)
        assertEquals("", first.desc) // deduped equal text/desc
        assertTrue(first.flags.contains("C"))
        assertEquals("entry", pruned.nodes[1].resIdSuffix)
        assertTrue(pruned.nodes[1].flags.contains("E"))

        val json = pruned.toCompactJson()
        assertTrue(json.getBoolean("ok"))
        assertEquals(6, json.getInt("rawNodeCount"))
        assertEquals(2, json.getInt("elementCount"))
    }

    @Test
    fun memoryRecallEngine_prioritizesQueryOverlapAndHighImportanceProfile() {
        val memories = listOf(
            MemoryItem("1", MemoryCategory.FACTS, "Likes black coffee every morning", 0.9f, importance = 2, updatedAtMs = 1000L),
            MemoryItem("2", MemoryCategory.USER_PROFILE, "Rohan lives in Kolkata and speaks Benglish and Hinglish", 1.0f, importance = 5, updatedAtMs = 900L),
            MemoryItem("3", MemoryCategory.PREFERENCES, "Preferred IDE theme is dark mode", 0.8f, importance = 3, updatedAtMs = 1200L),
            MemoryItem("4", MemoryCategory.CORRECTIONS, "Always address user as Rohan Sir on work calls", 0.95f, importance = 4, updatedAtMs = 1500L)
        )

        val kolkataRecall = MemoryRecallEngine.recallTopK(memories, query = "Kolkata mein weather kaisa hai?", maxResults = 2)
        assertEquals(2, kolkataRecall.size)
        assertEquals("2", kolkataRecall.first().id)

        val workCallRecall = MemoryRecallEngine.recallTopK(memories, query = "work calls pe kya bolna hai", maxResults = 2)
        assertEquals("4", workCallRecall.first().id)
    }

    @Test
    fun zeroTouchPcCrypto_verifiesMutualHmacAndBlocksStaleOrReplayedFrames() {
        PcTunnelCrypto.clearReplayCacheForTesting()
        val token = "f0e1d2c3b4a5968778695a4b3c2d1e0ff0e1d2c3b4a5968778695a4b3c2d1e0f"
        val clientNonce = "11112222333344445555666677778888"
        val serverNonce = "aaaabbbbccccddddeeeeffff00001111"
        val nowSec = 1_760_950_000L

        val mac = PcTunnelCrypto.computeHandshakeMac(token, "server", "pc_1", clientNonce, serverNonce, nowSec)
        assertTrue(PcTunnelCrypto.verifyHandshakeMac(token, "server", "pc_1", clientNonce, serverNonce, nowSec, mac, nowSec))
        // Replay with identical nonce must fail
        assertFalse(PcTunnelCrypto.verifyHandshakeMac(token, "server", "pc_1", clientNonce, serverNonce, nowSec, mac, nowSec + 1L))
        // Timestamp skew > 30s must fail
        val staleMac = PcTunnelCrypto.computeHandshakeMac(token, "server", "pc_1", clientNonce, "bbbbccccddddeeeeffff000011112222", nowSec - 45L)
        assertFalse(PcTunnelCrypto.verifyHandshakeMac(token, "server", "pc_1", clientNonce, "bbbbccccddddeeeeffff000011112222", nowSec - 45L, staleMac, nowSec))

        val envSig = PcTunnelCrypto.signEnvelopePayload(token, "req_42", nowSec, """{"capability":"sys_cpu_ram"}""")
        assertTrue(PcTunnelCrypto.verifyEnvelopePayload(token, "req_42", nowSec, """{"capability":"sys_cpu_ram"}""", envSig, nowSec + 5L))
        assertFalse(PcTunnelCrypto.verifyEnvelopePayload(token, "req_42", nowSec, """{"capability":"tampered"}""", envSig, nowSec + 5L))
    }

    @Test
    fun offlineCommandRouter_parsesEnglishHinglishAndBenglishHardwareIntents() {
        val torchOn = OfflineCommandRouter.parse("Jarvis flashlight on karo", AssistantLanguage.HINGLISH)
        assertNotNull(torchOn)
        assertEquals("toggle_flashlight", torchOn!!.toolName)
        assertTrue(torchOn.args.getBoolean("enabled"))

        val torchOff = OfflineCommandRouter.parse("টর্চ বন্ধ করো", AssistantLanguage.BENGLISH)
        assertNotNull(torchOff)
        assertEquals("toggle_flashlight", torchOff!!.toolName)
        assertFalse(torchOff.args.getBoolean("enabled"))

        val callMom = OfflineCommandRouter.parse("Maa ko call karo", AssistantLanguage.HINGLISH)
        assertNotNull(callMom)
        assertEquals("make_phone_call", callMom!!.toolName)
        assertEquals("Maa", callMom.args.getString("recipient"))

        val openApp = OfflineCommandRouter.parse("WhatsApp kholo", AssistantLanguage.HINGLISH)
        assertNotNull(openApp)
        assertEquals("open_app", openApp!!.toolName)
        assertEquals("WhatsApp", openApp.args.getString("app_name"))
    }

    @Test
    fun contactResolver_resolvesFuzzyTyposAndBengaliHindiTransliterationVariants() {
        val contacts = listOf(
            ContactRecord("1", "Sumanth Banerjee", "+919830011223", nickname = "Sam"),
            ContactRecord("2", "Aniruddha Ghosh", "+919874455667")
        )
        val aliases = listOf(
            ContactAliasRecord("al1", "Didi", "Aniruddha Ghosh", "+919874455667")
        )

        val phoneticVariant = ContactResolver.resolve("Suman Banerji", contacts, aliases)
        assertTrue(phoneticVariant.isNotEmpty())
        assertEquals("1", phoneticVariant.first().contact.id)

        val typoVariant = ContactResolver.resolve("Anirudha", contacts, aliases)
        assertTrue(typoVariant.isNotEmpty())
        assertEquals("2", typoVariant.first().contact.id)
    }

    @Test
    fun appDiscoveryMatcher_resolvesNicknamesCategoriesAndTyposToClosestApp() {
        val installed = listOf(
            com.jarvis.assistant.automation.InstalledAppEntry("YouTube", "com.google.android.youtube"),
            com.jarvis.assistant.automation.InstalledAppEntry("Instagram", "com.instagram.android"),
            com.jarvis.assistant.automation.InstalledAppEntry("Google Pay", "com.google.android.apps.nbu.paisa.user"),
            com.jarvis.assistant.automation.InstalledAppEntry("WhatsApp", "com.whatsapp"),
            com.jarvis.assistant.automation.InstalledAppEntry("Chrome", "com.android.chrome")
        )

        assertEquals("com.google.android.youtube", com.jarvis.assistant.automation.AppDiscoveryMatcher.findClosestMatch("yt", installed)?.entry?.packageName)
        assertEquals("com.instagram.android", com.jarvis.assistant.automation.AppDiscoveryMatcher.findClosestMatch("insta app kholo", installed)?.entry?.packageName)
        assertEquals("com.google.android.apps.nbu.paisa.user", com.jarvis.assistant.automation.AppDiscoveryMatcher.findClosestMatch("gpay", installed)?.entry?.packageName)
        assertEquals("com.whatsapp", com.jarvis.assistant.automation.AppDiscoveryMatcher.findClosestMatch("watsap", installed)?.entry?.packageName)
        assertEquals("com.android.chrome", com.jarvis.assistant.automation.AppDiscoveryMatcher.findClosestMatch("browser", installed)?.entry?.packageName)
    }

    @Test
    fun offlineCommandRouter_parsesSelfStatusAndQuickAppIntents() {
        val selfStatus = OfflineCommandRouter.parse("Jarvis apne bare mein settings aur permission status batao", AssistantLanguage.HINGLISH)
        assertNotNull(selfStatus)
        assertEquals("get_jarvis_self_status", selfStatus!!.toolName)

        val ytOpen = OfflineCommandRouter.parse("yt kholo", AssistantLanguage.HINGLISH)
        assertNotNull(ytOpen)
        assertEquals("open_app", ytOpen!!.toolName)
        assertEquals("yt", ytOpen.args.getString("app_name"))
    }

    @Test
    fun backupVault_preservesCorePreferencesAcrossV2RoundTrip() {
        val settings = JarvisSettings(
            language = AssistantLanguage.BENGLISH,
            themeMode = JarvisThemeMode.DARK,
            autoScreenVisionEnabled = true
        )
        val json = BackupVaultManager.buildBackupJson(
            settings = settings,
            memories = emptyList(),
            guides = emptyList(),
            chats = emptyList(),
            contacts = emptyList(),
            aliases = emptyList(),
            reminders = emptyList()
        )
        val parsed = BackupVaultManager.parseBackupJson(json)
        val restored = parsed.settingsPatch(JarvisSettings())
        assertEquals(AssistantLanguage.BENGLISH, restored.language)
        assertEquals(JarvisThemeMode.DARK, restored.themeMode)
        assertTrue(restored.autoScreenVisionEnabled)
    }
}
