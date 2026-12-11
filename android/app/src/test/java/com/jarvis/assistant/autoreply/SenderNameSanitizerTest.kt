package com.jarvis.assistant.autoreply

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.JarvisVaultDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SenderNameSanitizerTest {

    private lateinit var context: Context
    private val seededContactIds = mutableListOf<String>()
    private val seededAliasIds = mutableListOf<String>()

    private fun testConfig(): UserPersonalizationConfig = UserPersonalizationConfig(
        userName = "Rupam",
        userHonorific = "Sir",
        assistantName = "JARVIS",
        autoReplyEnabled = true,
        messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
        availabilityStatus = AvailabilityStatus.BUSY
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanupTestState()
    }

    @After
    fun tearDown() {
        cleanupTestState()
    }

    private fun cleanupTestState() {
        val vault = JarvisVaultDatabase.getInstance(context)
        seededContactIds.forEach { vault.deleteContact(it) }
        seededAliasIds.forEach { vault.deleteAlias(it) }
        seededContactIds.clear()
        seededAliasIds.clear()
        JarvisNotificationListenerService.clearAllCaches()
        JarvisAutonomousDatabase.getInstance(context).clearAutoReplyHistory()
    }

    @Test
    fun sanitizeSenderDisplayName_recoversDecoratedAndFancyUnicodeWithoutTruncation() {
        // Exact reported Instagram bug cases & NFKD mathematical alphanumeric styles
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("❖PRavat❖"))
        assertEquals("Rahul", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("★彡[Rahul]彡★"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("𝐏𝐑𝐚𝐯𝐚𝐭"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("𝓟𝓻𝓪𝓿𝓪𝓽"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("𝙿𝚁𝚊𝚟𝚊𝚝"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("𝙋𝙍𝙖𝙫𝙖𝙩"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("𝔓ℜ𝔞𝔳𝔞𝔱"))

        // Non-NFKD Instagram fancy fonts: small-caps, boxed/squared/circled, and homoglyphs
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("❖PRaᴠat❖"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("ᴘʀᴀᴠᴀᴛ"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("🅿🆁🅰🆅🅰🆃"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("🄿🅁🄰🅅🄰🅃"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("🅟🅡🅐🅥🅐🅣"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("ⓟⓡⓐⓥⓐⓣ"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("⒫⒭⒜⒱⒜⒯"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("❖PRaѵat❖"))
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("❖PRávàt❖"))

        // Weird casing normalization & multi-word first-word extraction
        assertEquals("Rohit", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("ROHIT"))
        assertEquals("Rahul", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("rAhUl   SHARMA"))
        assertEquals("Jean-Luc", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("JEAN-LUC"))
        assertEquals("O'Connor", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("o'connor"))

        // Leading single-char decorative noise skipped in favor of clean readable word (> 2 chars)
        assertEquals("Pravat", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("x ❖PRavat❖"))
        assertEquals("Rahul", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("🇮🇳 Rahul"))

        // Native Bengali script vowel matras preserved intact
        assertEquals("বৃষ্টি", AutoReplyHyperContextEngine.sanitizeSenderDisplayName("✨বৃষ্টি✨"))
    }

    @Test
    fun sanitizeSenderDisplayName_omitsEmptyEmojiNumericAndSingleCharNamesSafely() {
        for (unsafe in listOf("😎🔥", "A", "x", "123456", "+91 98765 43210", "🇮🇳", "❖❖❖", "   ")) {
            assertEquals(
                "Expected empty sanitized name for '$unsafe'",
                "",
                AutoReplyHyperContextEngine.sanitizeSenderDisplayName(unsafe)
            )
        }

        val cfg = testConfig()

        // Local English auto-reply omits unsafe names cleanly ("Hey, this is JARVIS...")
        for (unsafe in listOf("😎🔥", "A", "123456")) {
            val (reply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
                config = cfg,
                senderName = unsafe,
                incomingMessage = "Where are you right now?",
                detectedLanguage = "english",
                hyperContext = AutoReplyHyperContext()
            )
            assertTrue("Expected nameless 'Hey, this is JARVIS' opening for '$unsafe' but got: $reply", reply.startsWith("Hey, this is JARVIS"))
            assertFalse("Reply must never start with a stray comma: $reply", reply.startsWith(","))
            assertFalse("Reply must never contain double spaces: $reply", reply.contains("  "))
            assertFalse("Reply must never greet with unsafe prefix '$unsafe,': $reply", reply.startsWith("$unsafe,"))
            assertFalse("Reply must never contain standalone unsafe token '$unsafe': $reply", Regex("(^|\\s)${Regex.escape(unsafe)}(\\s|,|!|$)").containsMatchIn(reply))
        }

        val (generalReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "A",
            incomingMessage = "Can you share the update?",
            detectedLanguage = "english",
            hyperContext = AutoReplyHyperContext()
        )
        assertTrue("Expected nameless 'Hey, this is JARVIS' opening, got: $generalReply", generalReply.startsWith("Hey, this is JARVIS"))
        assertFalse("Reply must never start with a stray comma: $generalReply", generalReply.startsWith(","))
        assertFalse("Reply must never contain double spaces: $generalReply", generalReply.contains("  "))
        assertFalse("Reply must never contain standalone 'A': $generalReply", Regex("\\bA\\b").containsMatchIn(generalReply))

        // Script-matched fallback for unsafe sender also starts cleanly without broken fragment
        val enforced = CallerIntelligencePipeline.enforceScriptMatchedChatReply(
            rawReply = "",
            lang = "english",
            senderName = "A",
            config = cfg
        )
        assertTrue("Expected 'Hey, this is JARVIS' opening, got: $enforced", enforced.startsWith("Hey, this is JARVIS"))
        assertFalse("Must not greet with single-char fragment 'A,': $enforced", enforced.startsWith("A,"))
        assertFalse("Must not start with a stray comma: $enforced", enforced.startsWith(","))
        assertFalse("Must not contain double spaces: $enforced", enforced.contains("  "))

        // Valid decorated sender greets cleanly with full recovered name ("Pravat", NEVER "Pra")
        val (pravatReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "❖PRavat❖",
            incomingMessage = "Can you call me when free?",
            detectedLanguage = "english",
            hyperContext = AutoReplyHyperContext()
        )
        assertTrue("Expected full 'Pravat, this is JARVIS' greeting, got: $pravatReply", pravatReply.startsWith("Pravat, this is JARVIS"))
        assertFalse("Must never truncate 'Pravat' to 'Pra,': $pravatReply", pravatReply.startsWith("Pra,"))
    }

    @Test
    fun sanitizeSenderDisplayName_crossChecksSavedContactsAndAliasesAndUsesFirstWordOnly() {
        val contacts = listOf(
            ContactRecord(id = "c1", name = "Pravat Das", phone = "+919876543210", nickname = "p dawg"),
            ContactRecord(id = "c2", name = "Rahul Sharma", phone = "+919123456789"),
            ContactRecord(id = "c3", name = "Abhishek Roy", phone = "+919000011111"),
            ContactRecord(id = "c4", name = "Rajesh Kumar", phone = "+919222233333")
        )
        val aliases = listOf(
            ContactAliasRecord(id = "a1", alias = "insta pravat", targetName = "Pravat Das", phone = "+919876543210")
        )

        // Stylized Instagram name matches saved multi-word contact -> greets with first clean word only
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("❖PRavat❖", contacts, aliases)
        )
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("𝐏𝐑𝐚𝐯𝐚𝐭", contacts, aliases)
        )
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("🅿🆁🅰🆅🅰🆃", contacts, aliases)
        )
        // Spoken alias match resolves to saved contact's first clean word
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("★彡[insta pravat]彡★", contacts, aliases)
        )
        // Nickname match resolves to saved contact's first clean word
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("★彡[p_dawg]彡★", contacts, aliases)
        )
        // Phone number sender resolves to saved contact's first clean word
        assertEquals(
            "Rahul",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("+91 91234 56789", contacts, aliases)
        )
        // 1-char sender "A" MUST NOT falsely match "Abhishek Roy"
        assertEquals(
            "",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("A", contacts, aliases)
        )
        // Emoji-only sender MUST NOT falsely match any contact
        assertEquals(
            "",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("😎🔥", contacts, aliases)
        )
        // Short distinct first name "Raj" MUST NOT falsely prefix-match "Rajesh Kumar"
        assertEquals(
            "Raj",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayNameWithContacts("Raj", contacts, aliases)
        )
    }

    @Test
    fun vaultContactCrossCheck_resolvesStylizedSenderInAutoReplyWhileMsgsLogKeepsRawSender() {
        val vault = JarvisVaultDatabase.getInstance(context)
        val saved = vault.upsertContact(
            ContactRecord(
                id = "test_sanitizer_pravat",
                name = "Pravat Das",
                phone = "+919988776655",
                nickname = "p_bro"
            )
        )
        seededContactIds.add(saved.id)
        val alias = vault.upsertAlias(
            alias = "p_bro",
            targetName = "Pravat Das",
            phone = "+919988776655",
            id = "test_sanitizer_alias_pravat"
        )
        seededAliasIds.add(alias.id)

        val rawInstagramSender = "❖PRaᴠat❖"
        assertEquals(
            "Pravat",
            AutoReplyHyperContextEngine.sanitizeSenderDisplayName(rawInstagramSender, context = context)
        )

        val hyperCtx = AutoReplyHyperContextEngine.assemble(
            context = context,
            senderName = rawInstagramSender,
            incomingMessage = "Are you free to talk right now?",
            appPackage = "com.instagram.android"
        )
        assertEquals("Pravat Das", hyperCtx.contactProfile.matchedContactName)

        val (reply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = testConfig(),
            senderName = rawInstagramSender,
            incomingMessage = "Are you free to talk right now?",
            detectedLanguage = "english",
            hyperContext = hyperCtx
        )
        assertTrue("Auto-reply must greet using first clean word 'Pravat', got: $reply", reply.startsWith("Pravat, this is JARVIS"))
        assertFalse("Auto-reply must not use multi-word full contact name: $reply", reply.contains("Pravat Das"))

        // Msgs activity history log retains the original raw sender name unchanged
        val db = JarvisAutonomousDatabase.getInstance(context)
        val event = IncomingChatNotification(
            key = "0|com.instagram.android|900|tag|1000",
            packageName = "com.instagram.android",
            appLabel = "Instagram",
            senderName = rawInstagramSender,
            messageText = "Are you free to talk right now?",
            timestampMs = System.currentTimeMillis(),
            hasDirectRemoteReply = true,
            autoReplied = true,
            generatedReply = reply,
            status = "auto_sent"
        )
        db.upsertAutoReplyHistory(event)
        val persisted = db.getRecentAutoReplyHistory(10).first { it.id == event.id }
        assertEquals(rawInstagramSender, persisted.senderName)
    }
}
