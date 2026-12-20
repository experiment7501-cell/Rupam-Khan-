package com.jarvis.assistant.phase1

import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.pcautomation.PcPairingPayloadParser
import com.jarvis.assistant.pcautomation.PcTunnelCrypto
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.NativeAudioEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisPureNativePhase1Test {

    @Test
    fun backupVaultV2_roundTripPreservesAllRecordsAndSettings() {
        val originalSettings = JarvisSettings(
            language = AssistantLanguage.BENGLISH,
            themeMode = JarvisThemeMode.DARK,
            geminiApiKey = "AIzaSyTestPureNativeKey1234567890",
            voiceEngine = VoiceEnginePreference.GEMINI_AI,
            keepAwake = false,
            hapticsEnabled = true,
            hapticsIntensity = 0.85f
        )
        val memories = listOf(
            MemoryItem(
                id = "m1",
                category = MemoryCategory.USER_PROFILE,
                fact = "User is Alex from Kolkata",
                confidence = 0.95f,
                importance = 5,
                updatedAtMs = 1000L
            )
        )
        val guides = listOf(
            NavigationGuideItem("g1", "WhatsApp", "check status", "Open Updates tab and tap first ring", 2000L)
        )
        val chats = listOf(
            ChatMessageItem("c1", "user", "Hello JARVIS", 3000L),
            ChatMessageItem("c2", "assistant", "Namaste Alex Sir!", 3100L)
        )
        val contacts = listOf(
            ContactRecord("ct1", "Sunita Devi", "+919876543210", nickname = "Mom", source = "device_sync")
        )
        val aliases = listOf(
            ContactAliasRecord("al1", "Maa", "Sunita Devi", "+919876543210")
        )
        val reminders = listOf(
            ReminderItem("r1", "Submit quarterly report", dueAtMs = 999999L, completed = false, notes = "Before 6 PM")
        )

        val json = BackupVaultManager.buildBackupJson(
            settings = originalSettings,
            memories = memories,
            guides = guides,
            chats = chats,
            contacts = contacts,
            aliases = aliases,
            reminders = reminders
        )

        val root = JSONObject(json)
        assertEquals(BackupVaultManager.BACKUP_APP_ID, root.getString("app"))
        assertEquals(BackupVaultManager.BACKUP_VERSION, root.getInt("version"))
        assertTrue(root.getJSONObject("stats").getBoolean("secretsExcluded"))

        val parsed = BackupVaultManager.parseBackupJson(json)
        val restoredSettings = parsed.settingsPatch(JarvisSettings())

        assertEquals(AssistantLanguage.BENGLISH, restoredSettings.language)
        assertEquals(JarvisThemeMode.DARK, restoredSettings.themeMode)
        assertEquals("", restoredSettings.geminiApiKey)
        assertEquals(0.85f, restoredSettings.hapticsIntensity, 0.01f)

        val jsonWithSecrets = BackupVaultManager.buildBackupJson(
            settings = originalSettings,
            memories = memories,
            guides = guides,
            chats = chats,
            contacts = contacts,
            aliases = aliases,
            reminders = reminders,
            includeSecrets = true
        )
        assertFalse(JSONObject(jsonWithSecrets).getJSONObject("stats").getBoolean("secretsExcluded"))
        val restoredWithSecrets = BackupVaultManager.parseBackupJson(jsonWithSecrets).settingsPatch(JarvisSettings())
        assertEquals("AIzaSyTestPureNativeKey1234567890", restoredWithSecrets.geminiApiKey)
        assertEquals(1, parsed.memories.size)
        assertEquals("User is Alex from Kolkata", parsed.memories.first().fact)
        assertEquals(1, parsed.guides.size)
        assertEquals(2, parsed.chats.size)
        assertEquals(1, parsed.contacts.size)
        assertEquals(1, parsed.aliases.size)
        assertEquals(1, parsed.reminders.size)
    }

    @Test
    fun contactResolver_matchesSpokenAliasesNicknamesAndIndicPhonetics() {
        val contacts = listOf(
            ContactRecord("1", "Sunita Devi", "+919876543210", nickname = "Mom"),
            ContactRecord("2", "Shubham Chatterjee", "+919800001122"),
            ContactRecord("3", "Rahul Verma", "+919111222333")
        )
        val aliases = listOf(
            ContactAliasRecord("a1", "Maa", "Sunita Devi", "+919876543210")
        )

        val aliasMatch = ContactResolver.resolve("Maa", contacts, aliases)
        assertTrue(aliasMatch.isNotEmpty())
        assertEquals("Sunita Devi", aliasMatch.first().contact.name)
        assertEquals("spoken_alias", aliasMatch.first().reason)

        val phoneticMatch = ContactResolver.resolve("Subham", contacts, aliases)
        assertTrue(phoneticMatch.isNotEmpty())
        assertEquals("Shubham Chatterjee", phoneticMatch.first().contact.name)

        val honorificMatch = ContactResolver.resolve("Rahul bhai", contacts, aliases)
        assertTrue(honorificMatch.isNotEmpty())
        assertEquals("Rahul Verma", honorificMatch.first().contact.name)
    }

    @Test
    fun zeroTouchPcPairing_enforcesEncryptedWssLocalLanAndCertPin() {
        val token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val pin = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val uri = "jarvis-pair://v1?url=wss%3A%2F%2F192.168.1.44%3A8766&token=$token&certPin=sha256%2FAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&deviceId=pc_home_1&name=HomePC"

        val parsed = PcPairingPayloadParser.parseQrOrBundle(uri)
        assertTrue(parsed.ok)
        assertNotNull(parsed.credentials)
        assertEquals("pc_home_1", parsed.credentials!!.deviceId)
        assertEquals("192.168.1.44", parsed.credentials!!.lastKnownIp)
        assertEquals(8766, parsed.credentials!!.wssPort)
        assertEquals("HomePC", parsed.credentials!!.deviceName)

        // Reject unencrypted ws:// and non-local/Tailscale IPs
        assertFalse(PcPairingPayloadParser.parseManual("ws://192.168.1.44:8766", token, pin).ok)
        assertFalse(PcPairingPayloadParser.parseManual("wss://100.88.12.5:8766", token, pin).ok)
        assertTrue(PcTunnelCrypto.isDirectLocalLanHost("192.168.43.10"))
    }

    @Test
    fun geminiLiveClient_buildsValidSetupAndRealtimePayloads() {
        assertEquals("Hindi", AssistantLanguage.HINGLISH.displayLabel)
        assertEquals("Bengali", AssistantLanguage.BENGLISH.displayLabel)
        assertEquals("English", AssistantLanguage.ENGLISH.displayLabel)

        val prompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "Alex",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        assertTrue(prompt.contains("HINDI"))
        assertTrue(prompt.contains("Roman script"))

        val bengaliPrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.BENGLISH,
            userName = "Alex",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        assertTrue(bengaliPrompt.contains("BENGALI"))

        val englishPrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.ENGLISH,
            userName = "Alex",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        assertTrue(englishPrompt.contains("ENGLISH"))

        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true
        )
        assertTrue(decls.length() >= 10)

        val setup = GeminiLiveClient.buildSetupPayload(prompt, decls, webSearchEnabled = true)
        val setupObj = setup.getJSONObject("setup")
        assertEquals(AssistantPersonality.LIVE_MODEL_ID, setupObj.getString("model"))
        assertEquals(
            "Puck",
            setupObj.getJSONObject("generationConfig")
                .getJSONObject("speechConfig")
                .getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig")
                .getString("voiceName")
        )

        val audioMsg = GeminiLiveClient.buildRealtimeAudioPayload("AAAA")
        assertEquals(
            "audio/pcm;rate=16000",
            audioMsg.getJSONObject("realtimeInput").getJSONObject("audio").getString("mimeType")
        )
    }

    @Test
    fun nativeAudioEngine_rmsComputationStaysWithinNormalizedBounds() {
        val silence = ByteArray(1280) { 0 }
        assertEquals(0f, NativeAudioEngine.computeNormalizedRms(silence), 0.0001f)

        val loud = ByteArray(1280) { idx -> if (idx % 2 == 0) 0xFF.toByte() else 0x7F.toByte() }
        val level = NativeAudioEngine.computeNormalizedRms(loud)
        assertTrue(level in 0.5f..1.0f)
    }
}
