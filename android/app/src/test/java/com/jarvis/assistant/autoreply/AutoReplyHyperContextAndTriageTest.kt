package com.jarvis.assistant.autoreply

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.ReminderItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoReplyHyperContextAndTriageTest {

    private fun fullAutoConfig(): UserPersonalizationConfig = UserPersonalizationConfig(
        userName = "Abhishek",
        userHonorific = "Sir",
        assistantName = "JARVIS",
        autoReplyEnabled = true,
        messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
        availabilityStatus = AvailabilityStatus.BUSY,
        returnTimeNote = "back in 20 mins"
    )

    @Test
    fun pureEmojiAndEmojiOnlyReplyFilter_matchesOnlyPureEmojiTurns(): Unit {
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("😂😂"))
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("👍"))
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("❤️🔥"))
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("Replied to your message: 😂"))
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("\"hi\" 👍"))
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("😂\n🙏"))

        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("ok 👍"))
        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("kaha hai?"))
        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("haan 😂"))
        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("5 baje"))
        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(""))
        assertFalse(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("   "))
    }

    @Test
    fun extractFirstJsonObject_parsesRawMarkdownAndWrappedJson(): Unit {
        val raw = CallerIntelligencePipeline.extractFirstJsonObject(
            """{"decision":"AUTO_SEND","reply_text":"Hello there"}"""
        )
        assertNotNull(raw)
        assertEquals("AUTO_SEND", raw?.optString("decision"))

        val fenced = CallerIntelligencePipeline.extractFirstJsonObject(
            """
            ```json
            {"decision":"DRAFT_ONLY","risk_flags":["MONEY_UPI"],"reply_text":"Check with sir"}
            ```
            """.trimIndent()
        )
        assertNotNull(fenced)
        assertEquals("DRAFT_ONLY", fenced?.optString("decision"))

        val wrapped = CallerIntelligencePipeline.extractFirstJsonObject(
            """Here is the JSON analysis: {"decision":"AUTO_SEND","confidence":0.91,"reply_text":"Haan bhai note kar liya"} — hope that helps!"""
        )
        assertNotNull(wrapped)
        assertEquals("Haan bhai note kar liya", wrapped?.optString("reply_text"))

        assertNull(CallerIntelligencePipeline.extractFirstJsonObject("no json object here at all"))
    }

    @Test
    fun triageGating_autoSendsPersonalMessagesHoldsOnlyMoneyUpiAndIgnoresOtpsAndEmojis(): Unit {
        val cfg = fullAutoConfig()

        // 1. Pure emoji -> IGNORE with EMOJI_ONLY
        val emojiFlags = CallerIntelligencePipeline.detectDeterministicRiskFlags("Rahul", "😂😂")
        assertTrue(emojiFlags.contains("EMOJI_ONLY"))
        val (emojiDecision, _, _) = CallerIntelligencePipeline.applyConservativeTriageGating(
            rawDecision = "AUTO_SEND",
            rawConfidence = 0.92f,
            modelRiskFlags = emptyList(),
            deterministicRiskFlags = emojiFlags,
            replyText = "Haha nice!",
            config = cfg
        )
        assertEquals("IGNORE", emojiDecision)

        // 2. OTP -> IGNORE with OTP_SECURITY
        val otpFlags = CallerIntelligencePipeline.detectDeterministicRiskFlags("VM-HDFCBK", "Your OTP is 482910")
        assertTrue(otpFlags.contains("OTP_SECURITY"))
        val (otpDecision, _, _) = CallerIntelligencePipeline.applyConservativeTriageGating(
            rawDecision = "AUTO_SEND",
            rawConfidence = 0.90f,
            modelRiskFlags = emptyList(),
            deterministicRiskFlags = otpFlags,
            replyText = "Noted",
            config = cfg
        )
        assertEquals("IGNORE", otpDecision)

        // 3. Money / UPI -> DRAFT_ONLY with MONEY_UPI
        val moneyFlags = CallerIntelligencePipeline.detectDeterministicRiskFlags("Rahul", "Bhai 500 gpay kar de urgent")
        assertTrue(moneyFlags.contains("MONEY_UPI"))
        val (moneyDecision, _, finalMoneyFlags) = CallerIntelligencePipeline.applyConservativeTriageGating(
            rawDecision = "AUTO_SEND",
            rawConfidence = 0.95f,
            modelRiskFlags = emptyList(),
            deterministicRiskFlags = moneyFlags,
            replyText = "Abhishek abhi busy hain, free hoke payment dekh lenge.",
            config = cfg
        )
        assertEquals("DRAFT_ONLY", moneyDecision)
        assertTrue(finalMoneyFlags.contains("MONEY_UPI"))

        // 4. Normal personal/planning/medium-confidence message -> AUTO_SEND (never downgraded to DRAFT_ONLY)
        val normalFlags = CallerIntelligencePipeline.detectDeterministicRiskFlags("Rahul", "Aaj shaam ko 7 baje milte hain?")
        assertTrue(normalFlags.isEmpty())
        val (normalDecision, _, _) = CallerIntelligencePipeline.applyConservativeTriageGating(
            rawDecision = "DRAFT_ONLY",
            rawConfidence = 0.68f,
            modelRiskFlags = listOf("PERSONAL_EMOTIONAL"),
            deterministicRiskFlags = normalFlags,
            replyText = "Main JARVIS bol raha hoon — Abhishek abhi busy hain, 7 baje milne ka plan note kar liya!",
            config = cfg
        )
        assertEquals("AUTO_SEND", normalDecision)
    }

    @Test
    fun hyperContextEngine_enforcesPrivacyFirewallForUnknownSendersAndSharesContextForCloseContacts(): Unit {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = JarvisVaultDatabase.getInstance(context)
        val now = System.currentTimeMillis()
        val cfg = fullAutoConfig()

        // Seed Layer 2 & Layer 3 data in the real SQLite Vault
        vault.upsertReminder(
            ReminderItem(
                id = "rem_hyper_test_1",
                title = "Dentist appointment",
                dueAtMs = now + 2L * 3600_000L,
                completed = false,
                notes = "City Dental Clinic"
            )
        )
        vault.upsertChatMessage(
            ChatMessageItem(
                id = "msg_hyper_directive_1",
                role = "user",
                text = "Main 1 ghante gym ja raha hoon, koi message kare toh bata dena",
                timestampMs = now - 12L * 60_000L,
                sessionId = "session_hyper_test"
            )
        )
        vault.upsertMemory(
            fact = "Abhishek lives near Salt Lake Sector V and works out with Rahul",
            category = MemoryCategory.FACTS,
            id = "mem_hyper_test_1",
            importance = 5
        )
        vault.upsertContact(
            ContactRecord(
                id = "contact_hyper_rahul",
                name = "Rahul",
                phone = "+919876543210",
                nickname = "Bro",
                notes = "Close friend from college"
            )
        )

        // A. Unknown sender -> Privacy Firewall MUST block reminders, directives, and private memories
        val unknownCtx = AutoReplyHyperContextEngine.assemble(
            context = context,
            senderName = "Unknown Courier 999",
            incomingMessage = "Hello are you free?",
            appPackage = "com.whatsapp",
            nowMs = now
        )
        val unknownDossier = unknownCtx.buildPrivacyScopedPromptDossier(cfg)
        assertEquals(RelationshipTier.UNKNOWN, unknownCtx.contactProfile.relationshipTier)
        assertTrue(unknownDossier.contains("PRIVACY FIREWALL ACTIVE"))
        assertFalse(unknownDossier.contains("Dentist appointment"))
        assertFalse(unknownDossier.contains("gym ja raha hoon"))
        assertFalse(unknownDossier.contains("Salt Lake Sector V"))

        // B. Close friend on turn 2 -> receives grounded context AND skips assistant re-intro
        val recentTurns = listOf(
            ThreadConversationTurn(
                id = 1L,
                threadKey = "com.whatsapp|rahul",
                senderRole = "sender",
                senderName = "Rahul",
                messageText = "Kahan hai bro?",
                timestampMs = now - 5L * 60_000L
            ),
            ThreadConversationTurn(
                id = 2L,
                threadKey = "com.whatsapp|rahul",
                senderRole = "jarvis",
                senderName = "JARVIS",
                messageText = "Main JARVIS bol raha hoon — Abhishek abhi gym mein hain.",
                timestampMs = now - 3L * 60_000L
            )
        )
        val friendCtx = AutoReplyHyperContextEngine.assemble(
            context = context,
            senderName = "Rahul",
            incomingMessage = "Bhai aaj shaam ko 7 baje milte hain?",
            appPackage = "com.whatsapp",
            threadTurns = recentTurns,
            nowMs = now
        )
        val friendDossier = friendCtx.buildPrivacyScopedPromptDossier(cfg)
        assertEquals(RelationshipTier.CLOSE_FRIEND, friendCtx.contactProfile.relationshipTier)
        assertTrue(friendCtx.threadArc.shouldSkipAssistantIntro)
        assertEquals(ConversationStage.ACTIVE_FOLLOWUP, friendCtx.threadArc.conversationStage)
        assertTrue(friendDossier.contains("CONTINUITY RULE"))
        assertTrue(friendDossier.contains("Dentist appointment"))
        assertTrue(friendDossier.contains("gym ja raha hoon"))
        assertTrue(friendDossier.contains("Salt Lake Sector V"))
    }

    @Test
    fun hyperAwareLocalReply_isIntentSpecificSkipsIntroOnFollowUpAndAvoidsRepetition(): Unit {
        val cfg = fullAutoConfig()
        val firstTurnCtx = AutoReplyHyperContext(
            contactProfile = ContactAndStyleProfile(
                relationshipTier = RelationshipTier.CLOSE_FRIEND,
                pronounRegister = PronounRegister.INFORMAL_TU_TUI
            ),
            threadArc = ThreadArcSnapshot(
                conversationStage = ConversationStage.FRESH_OPENING,
                consecutiveJarvisTurns = 0,
                shouldSkipAssistantIntro = false
            )
        )

        val (callReply, callIntent) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "Rahul",
            incomingMessage = "Bhai urgent call kar mujhe",
            detectedLanguage = "hinglish",
            hyperContext = firstTurnCtx
        )
        assertEquals("call_request", callIntent)
        assertTrue(callReply.contains("JARVIS"))
        assertTrue(callReply.lowercase().contains("call"))

        val (planReply, planIntent) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "Rahul",
            incomingMessage = "Aaj shaam ko dinner plan rakhein?",
            detectedLanguage = "hinglish",
            hyperContext = firstTurnCtx
        )
        assertEquals("meetup_plan", planIntent)
        assertNotEquals(callReply, planReply)

        // Follow-up turn skips intro AND rotates when previous reply matches first candidate
        val followUpCtx = firstTurnCtx.copy(
            threadArc = ThreadArcSnapshot(
                conversationStage = ConversationStage.ACTIVE_FOLLOWUP,
                consecutiveJarvisTurns = 1,
                shouldSkipAssistantIntro = true
            )
        )
        val (followUp1, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "Rahul",
            incomingMessage = "Aaj shaam ko dinner plan rakhein?",
            detectedLanguage = "hinglish",
            hyperContext = followUpCtx
        )
        assertFalse(followUp1.startsWith("Main JARVIS bol raha hoon"))

        val (followUp2, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = cfg,
            senderName = "Rahul",
            incomingMessage = "Aaj shaam ko dinner plan rakhein?",
            detectedLanguage = "hinglish",
            hyperContext = followUpCtx,
            previousJarvisReplies = listOf(followUp1)
        )
        assertNotEquals(followUp1, followUp2)
    }

    @Test
    fun analyzeAndGenerateSmartChatReply_ignoresPureEmojisAndHoldsOnlyMoneyUpi(): Unit {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cfg = fullAutoConfig()

        runBlocking {
            val emojiResult = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Rahul",
                incomingMessage = "😂😂❤️",
                context = context
            )
            assertEquals("IGNORE", emojiResult.decision)
            assertTrue(emojiResult.shouldSkip)
            assertEquals("", emojiResult.replyText)
            assertTrue(emojiResult.riskFlags.contains("EMOJI_ONLY"))

            val otpResult = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.google.android.apps.messaging",
                appLabel = "Google Messages",
                senderName = "JD-SBIOTP",
                incomingMessage = "Your OTP for login is 918273. Do not share with anyone.",
                context = context
            )
            assertEquals("IGNORE", otpResult.decision)
            assertTrue(otpResult.shouldSkip)
            assertEquals("", otpResult.replyText)
        }
    }
}
