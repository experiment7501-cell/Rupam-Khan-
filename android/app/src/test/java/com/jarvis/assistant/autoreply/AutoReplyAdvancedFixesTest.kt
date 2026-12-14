package com.jarvis.assistant.autoreply

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoReplyAdvancedFixesTest {

    private lateinit var context: Context

    private fun fullAutoConfig(): UserPersonalizationConfig = UserPersonalizationConfig(
        userName = "Abhishek",
        userHonorific = "Sir",
        assistantName = "JARVIS",
        autoReplyEnabled = true,
        messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
        availabilityStatus = AvailabilityStatus.BUSY,
        returnTimeNote = "back in 20 mins"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisNotificationListenerService.clearAllCaches()
        JarvisAutonomousDatabase.getInstance(context).clearAutoReplyHistory()
    }

    // -------------------------------------------------------------------------
    // 1. Benglish vs Native Bangla vs Hinglish vs English Detection & Script Match
    // -------------------------------------------------------------------------

    @Test
    fun languageAndScriptDetector_distinguishesBenglishBanglaHinglishAndEnglish() {
        // Shared "bhai" MUST NOT force Hinglish when Benglish markers are present
        assertEquals(
            "benglish",
            AutoReplyHyperContextEngine.detectLanguageAndScript("bhai ki korchis")
        )
        assertEquals(
            "benglish",
            AutoReplyHyperContextEngine.detectLanguageAndScript(
                incomingMessage = "bhai ki bolli, amar lekha ta dekechis?",
                modelHint = "hinglish"
            )
        )
        assertEquals(
            "benglish",
            AutoReplyHyperContextEngine.detectLanguageAndScript("tor kothay ache? valo hoyeche dada")
        )
        assertEquals(
            "benglish",
            CallerIntelligencePipeline.normalizeChatLanguageTag(
                raw = "hinglish",
                incomingMessage = "ekhon free achhe? kobe jabo bolto bondhu"
            )
        )

        // Native Bengali Unicode script -> "bangla"
        assertEquals(
            "bangla",
            AutoReplyHyperContextEngine.detectLanguageAndScript("তুমি এখন কোথায় আছো?")
        )
        assertEquals(
            "bangla",
            CallerIntelligencePipeline.normalizeChatLanguageTag(
                raw = "benglish",
                incomingMessage = "দাদা আজকে সন্ধ্যায় দেখা হবে?"
            )
        )

        // Hinglish -> "hinglish"
        assertEquals(
            "hinglish",
            AutoReplyHyperContextEngine.detectLanguageAndScript("bhai kya kar raha hai abhi?")
        )
        assertEquals(
            "hinglish",
            AutoReplyHyperContextEngine.detectLanguageAndScript("kal shaam ko milte hain kya")
        )

        // English -> "english"
        assertEquals(
            "english",
            AutoReplyHyperContextEngine.detectLanguageAndScript("Are you free at 5 PM for a quick sync?")
        )
    }

    @Test
    fun enforceScriptMatchedChatReply_strictlyMirrorsBanglaUnicodeAndBenglishRoman() {
        val cfg = fullAutoConfig()

        // Native Bangla preserves native Bengali Unicode output (including shared Danda '।' U+0964)
        val banglaModelReply = "কুন্তল স্যার, আমি JARVIS বলছি — আপনার মেসেজটা দেখেছি। স্যার এখন ফোন থেকে একটু দূরে আছেন, ফ্রি হলেই নিজে রিপ্লাই দেবেন।"
        val enforcedBangla = CallerIntelligencePipeline.enforceScriptMatchedChatReply(
            rawReply = banglaModelReply,
            lang = "bangla",
            senderName = "★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★",
            config = cfg
        )
        assertEquals(banglaModelReply, enforcedBangla)

        // Custom contextual Bangla Unicode replies ending with Danda '।' are also preserved verbatim
        val customBanglaReply = "কুন্তল স্যার, আমি JARVIS বলছি — স্যার এখন ব্যস্ত আছেন, ফ্রি হলেই কল করবেন।"
        assertEquals(
            customBanglaReply,
            CallerIntelligencePipeline.enforceScriptMatchedChatReply(
                rawReply = customBanglaReply,
                lang = "bangla",
                senderName = "★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★",
                config = cfg
            )
        )

        // If model mistakenly outputs Romanized text for a native Bangla message, fallback converts to Bengali Unicode with Bangla honorific
        val banglaFallback = CallerIntelligencePipeline.enforceScriptMatchedChatReply(
            rawReply = "Sir is busy right now.",
            lang = "bangla",
            senderName = "Brishti",
            config = cfg
        )
        assertTrue(banglaFallback.any { it in '\u0980'..'\u09FF' })
        assertTrue(banglaFallback.contains("বৃষ্টি ম্যাম"))
        assertTrue(banglaFallback.contains("আমি JARVIS বলছি"))

        // If model outputs Bengali Unicode for a Romanized Benglish message, enforce converts to Romanized Benglish
        val benglishFallback = CallerIntelligencePipeline.enforceScriptMatchedChatReply(
            rawReply = "আমি JARVIS বলছি — স্যার এখন ব্যস্ত আছেন।",
            lang = "benglish",
            senderName = "Kuntal",
            config = cfg
        )
        assertFalse(benglishFallback.any { it in '\u0980'..'\u09FF' })
        assertTrue(benglishFallback.contains("Kuntal Sir"))
        assertTrue(benglishFallback.contains("Ami JARVIS bolchi"))
    }

    // -------------------------------------------------------------------------
    // 2. NFKC Unicode Sender Sanitizer & Gender-Aware Respectful Honorifics
    // -------------------------------------------------------------------------

    @Test
    fun senderSanitizerAndHonorifics_recoversStyledFontsAppliesHonorificsAndZeroMisgenders() {
        // Male styled Unicode font -> NFKC recovers "Kuntal" -> "Kuntal Sir" / "কুন্তল স্যার"
        val kuntal = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity("★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★")
        assertEquals("Kuntal", kuntal.cleanFirstName)
        assertEquals(InferredSenderGender.MALE, kuntal.inferredGender)
        assertEquals("Kuntal Sir", kuntal.preferredAddressRoman)
        assertEquals("কুন্তল স্যার", kuntal.preferredAddressBangla)

        // Male common names
        for (name in listOf("Rahul", "Pritam", "Aditya Das", "Dr. Arnab")) {
            val id = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(name)
            assertEquals("Expected MALE for $name", InferredSenderGender.MALE, id.inferredGender)
            assertTrue("Expected Sir for $name", id.preferredAddressRoman.endsWith(" Sir"))
            assertTrue("Expected স্যার for $name", id.preferredAddressBangla.endsWith(" স্যার"))
        }

        // Female decorative border & common names -> "<FirstName> Ma'am" / "<নাম> ম্যাম"
        val brishti = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity("꧁༒☬Brishti✨☬༒꧂")
        assertEquals("Brishti", brishti.cleanFirstName)
        assertEquals(InferredSenderGender.FEMALE, brishti.inferredGender)
        assertEquals("Brishti Ma'am", brishti.preferredAddressRoman)
        assertEquals("বৃষ্টি ম্যাম", brishti.preferredAddressBangla)

        for (name in listOf("Sanchari Roy", "Priya", "Ananya", "Shreya")) {
            val id = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(name)
            assertEquals("Expected FEMALE for $name", InferredSenderGender.FEMALE, id.inferredGender)
            assertTrue("Expected Ma'am for $name", id.preferredAddressRoman.endsWith(" Ma'am"))
            assertTrue("Expected ম্যাম for $name", id.preferredAddressBangla.endsWith(" ম্যাম"))
        }

        // Native Bengali name input preserves vowel matras and resolves honorific
        val banglaBrishti = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity("✨বৃষ্টি✨")
        assertEquals("বৃষ্টি", banglaBrishti.cleanFirstName)
        assertEquals(InferredSenderGender.FEMALE, banglaBrishti.inferredGender)
        assertEquals("বৃষ্টি ম্যাম", banglaBrishti.preferredAddressBangla)

        // Unisex / ambiguous names -> ZERO MISGENDERING (bare name ONLY, never Sir/Ma'am)
        for (unisex in listOf("Kiran Sharma", "Alex", "Sam", "Sunny", "Rinku")) {
            val id = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(unisex)
            assertEquals("Expected UNKNOWN_OR_UNISEX for $unisex", InferredSenderGender.UNKNOWN_OR_UNISEX, id.inferredGender)
            assertFalse("Must not append Sir to $unisex", id.preferredAddressRoman.contains("Sir"))
            assertFalse("Must not append Ma'am to $unisex", id.preferredAddressRoman.contains("Ma'am"))
            assertFalse("Must not append স্যার to $unisex", id.preferredAddressBangla.contains("স্যার"))
            assertFalse("Must not append ম্যাম to $unisex", id.preferredAddressBangla.contains("ম্যাম"))
            assertTrue(id.preferredAddressRoman.isNotEmpty())
        }

        // Symbols, emojis, handles, gibberish, phone numbers -> empty string & omitted cleanly in replies
        for (junk in listOf("🔥🔥⚡⚡", "dark_rider99", "___xqztpr___", "+91 98765 43210", "VM-HDFCBK")) {
            assertEquals(
                "Expected empty sanitized name for $junk",
                "",
                AutoReplyHyperContextEngine.sanitizeSenderDisplayName(junk)
            )
            val id = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(junk)
            assertEquals("", id.preferredAddressRoman)
            assertEquals("", id.preferredAddressBangla)
        }

        val (cleanFallbackReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = fullAutoConfig(),
            senderName = "🔥🔥⚡⚡",
            incomingMessage = "bhai ki korchis? ekhon free achhe?",
            detectedLanguage = "benglish",
            hyperContext = AutoReplyHyperContext()
        )
        assertFalse(cleanFallbackReply.contains("🔥"))
        assertFalse(cleanFallbackReply.contains("⚡"))
        assertFalse(cleanFallbackReply.lowercase().contains("friend"))
        assertTrue(cleanFallbackReply.contains("Ami JARVIS bolchi"))
    }

    // -------------------------------------------------------------------------
    // 3. Pending Drafts UUIDs, Persistent Dismiss, Clear All & Auto-Prune on Send
    // -------------------------------------------------------------------------

    @Test
    fun pendingDrafts_uuidDismissAndClearAllPersistAcrossCacheClearAndBlockRequeue() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val sharedSbnKey = "0|com.whatsapp|101|tag|1000"
        val fp1 = JarvisNotificationListenerService.computeMessageFingerprint(
            "com.whatsapp", "Kuntal", "Bhai 500 gpay kar de"
        )
        val fp2 = JarvisNotificationListenerService.computeMessageFingerprint(
            "com.whatsapp", "Kuntal", "Kal 8 baje train ticket book korbi?"
        )
        val now = System.currentTimeMillis()

        val draft1 = IncomingChatNotification(
            key = sharedSbnKey,
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Kuntal",
            messageText = "Bhai 500 gpay kar de",
            timestampMs = now - 2_000L,
            hasDirectRemoteReply = true,
            status = "queued_draft",
            generatedReply = "Kuntal Sir, payment ta Abhishek nije check kore korben.",
            messageFingerprint = fp1
        )
        val draft2 = IncomingChatNotification(
            key = sharedSbnKey,
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Kuntal",
            messageText = "Kal 8 baje train ticket book korbi?",
            timestampMs = now - 1_000L,
            hasDirectRemoteReply = true,
            status = "queued_draft",
            generatedReply = "Kuntal Sir, ticket er kotha note kore rekhechi.",
            messageFingerprint = fp2
        )

        // Two drafts sharing the same sbn.key MUST have distinct immutable UUIDs
        assertNotEquals(draft1.id, draft2.id)

        // Seed both into service memory + SQLite (even with NotificationListenerService unbound!)
        JarvisNotificationListenerService.seedRecentNotificationForTesting(draft1, context)
        JarvisNotificationListenerService.seedRecentNotificationForTesting(draft2, context)

        assertEquals(2, JarvisNotificationListenerService.getRecentNotifications().count { it.status == "queued_draft" })
        assertEquals(2, db.getRecentAutoReplyHistory(20).count { it.status == "queued_draft" })

        // Dismiss draft1 by UUID while listener service is unbound
        val dismissed = JarvisNotificationListenerService.dismissDraft(draft1.id, context)
        assertTrue(dismissed)
        val remainingAfterOne = JarvisNotificationListenerService.getRecentNotifications().filter { it.status == "queued_draft" }
        assertEquals(1, remainingAfterOne.size)
        assertEquals(draft2.id, remainingAfterOne.first().id)

        // Dismissed fingerprint MUST persist across full in-memory cache wipe & reload
        JarvisNotificationListenerService.clearAllCaches()
        assertTrue(JarvisNotificationListenerService.isFingerprintHandled(fp1, context))
        assertFalse(JarvisNotificationListenerService.isFingerprintHandled(fp2, context))

        val reloaded = JarvisNotificationListenerService.loadPersistedNotifications(context)
        assertEquals(1, reloaded.count { it.status == "queued_draft" })
        assertEquals(draft2.id, reloaded.first { it.status == "queued_draft" }.id)

        // Clear All removes all remaining pending drafts and records their fingerprints as DISMISSED
        val clearedCount = JarvisNotificationListenerService.dismissAllPendingDrafts(context)
        assertEquals(1, clearedCount)
        assertTrue(JarvisNotificationListenerService.getRecentNotifications().none { it.status == "queued_draft" })
        assertTrue(JarvisNotificationListenerService.isFingerprintHandled(fp2, context))

        // Verify reload still has zero pending drafts
        JarvisNotificationListenerService.clearAllCaches()
        val afterClearReload = JarvisNotificationListenerService.loadPersistedNotifications(context)
        assertTrue(afterClearReload.none { it.status == "queued_draft" })
    }

    @Test
    fun prunePendingDraftsForSentMessage_clearsMatchingPendingDraftsAndRecordsSentFingerprint() {
        val fp = JarvisNotificationListenerService.computeMessageFingerprint(
            "com.whatsapp", "Brishti", "Ajke office e ascho?"
        )
        val sbnKey = "0|com.whatsapp|202|tag|1000"
        val pending = IncomingChatNotification(
            key = sbnKey,
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Brishti",
            messageText = "Ajke office e ascho?",
            timestampMs = System.currentTimeMillis(),
            hasDirectRemoteReply = true,
            status = "queued_draft",
            generatedReply = "Brishti Ma'am, Ami JARVIS bolchi — Sir ekhon ektu busy achen.",
            messageFingerprint = fp
        )
        JarvisNotificationListenerService.seedRecentNotificationForTesting(pending, context)
        assertEquals(1, JarvisNotificationListenerService.getRecentNotifications().count { it.status == "queued_draft" })

        val pruned = JarvisNotificationListenerService.prunePendingDraftsForSentMessage(
            fingerprint = fp,
            sbnKey = sbnKey,
            context = context
        )
        assertEquals(1, pruned)
        assertTrue(JarvisNotificationListenerService.getRecentNotifications().none { it.status == "queued_draft" })
        assertTrue(JarvisNotificationListenerService.isFingerprintHandled(fp, context))
    }

    // -------------------------------------------------------------------------
    // 4. Ongoing / System Progress / Missing RemoteInput Notification Filter
    // -------------------------------------------------------------------------

    @Test
    fun notificationFilter_blocksOngoingProgressStatusServiceUploadBannersAndNoReplyActions() {
        // Normal chat notification with RemoteInput -> allowed (not blocked)
        val validChat = Notification.Builder(context, "chat")
            .setContentTitle("Kuntal")
            .setContentText("Bhai ki korchis?")
            .build()
        assertFalse(
            JarvisNotificationListenerService.isBlockedSystemOrProgressNotification(
                notification = validChat,
                title = "Kuntal",
                text = "Bhai ki korchis?",
                hasDirectReply = true
            )
        )

        // Missing RemoteInput -> blocked
        assertTrue(
            JarvisNotificationListenerService.isBlockedSystemOrProgressNotification(
                notification = validChat,
                title = "Kuntal",
                text = "Bhai ki korchis?",
                hasDirectReply = false
            )
        )

        // Ongoing flag -> blocked
        val ongoing = Notification.Builder(context, "sys").build().apply {
            flags = flags or Notification.FLAG_ONGOING_EVENT
        }
        assertTrue(JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(ongoing))

        // Foreground service flag -> blocked
        val fg = Notification.Builder(context, "sys").build().apply {
            flags = flags or Notification.FLAG_FOREGROUND_SERVICE
        }
        assertTrue(JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(fg))

        // Group summary flag -> blocked
        val summary = Notification.Builder(context, "sys").build().apply {
            flags = flags or Notification.FLAG_GROUP_SUMMARY
        }
        assertTrue(JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(summary))

        // Determinate progress bar -> blocked
        val progressMax = Notification.Builder(context, "sys")
            .setProgress(100, 68, false)
            .build()
        assertTrue(JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(progressMax))

        // Indeterminate progress bar -> blocked
        val progressIndet = Notification.Builder(context, "sys")
            .setProgress(0, 0, true)
            .build()
        assertTrue(JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(progressIndet))

        // Progress / Status / Service categories -> blocked
        for (cat in listOf(
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_SERVICE
        )) {
            val catNotif = Notification.Builder(context, "sys").setCategory(cat).build()
            assertTrue(
                "Expected category $cat to be blocked",
                JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(catNotif)
            )
        }

        // Story uploading... 68%..88% & percentage-only lines -> blocked
        assertTrue(
            JarvisNotificationListenerService.isBlockedSystemOrProgressNotification(
                notification = validChat,
                title = "Instagram",
                text = "Story uploading... 68%..88%",
                hasDirectReply = true
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isBlockedSystemOrProgressNotification(
                notification = validChat,
                title = "WhatsApp",
                text = "84%",
                hasDirectReply = true
            )
        )
    }

    // -------------------------------------------------------------------------
    // 5. Low-Signal Ack, Media/Stickers, Group Mention, Burst Coalescing & ZERO Cooldown
    // -------------------------------------------------------------------------

    @Test
    fun lowSignalAckMediaStickersGroupMentionAndBurstCoalescing_behaveAccurately() {
        // Short acknowledgements -> ignored
        for (ack in listOf("ok", "okay", "k", "kk", "hmm", "achha", "thik ache", "done", "ok 👍", "ওকে", "ঠিক আছে", "হুম")) {
            assertTrue(
                "Expected short ack to be ignored: $ack",
                AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(ack)
            )
        }
        // Substantive messages containing ack words -> NOT ignored
        assertFalse(AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement("ok bhai kal 5 baje milte hai kya?"))
        assertFalse(AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement("done?"))
        assertFalse(AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement("thik ache kintu kal kobe asbi?"))

        // Media / stickers / reactions / missed calls -> ignored
        for (media in listOf(
            "📷 Photo",
            "Sticker",
            "GIF",
            "Voice message (0:14)",
            "Sent a reel",
            "Missed voice call",
            "Reacted ❤️ to your message"
        )) {
            assertTrue(
                "Expected media placeholder to be ignored: $media",
                AutoReplyHyperContextEngine.isMediaStickerOrCallPlaceholder(media)
            )
        }
        // Photo with actual text caption -> NOT ignored
        assertFalse(AutoReplyHyperContextEngine.isMediaStickerOrCallPlaceholder("📷 Photo: Check this invoice please"))

        // Group chat mention gate
        val cfg = fullAutoConfig()
        assertFalse(AutoReplyHyperContextEngine.isGroupMessageAddressingUser("Kal ke party te ke ke jachhe?", cfg))
        assertTrue(AutoReplyHyperContextEngine.isGroupMessageAddressingUser("Hey Abhishek, kal aschis?", cfg))
        assertTrue(AutoReplyHyperContextEngine.isGroupMessageAddressingUser("@Abhishek check this doc", cfg))
        assertTrue(AutoReplyHyperContextEngine.isGroupMessageAddressingUser("JARVIS reply de toh", cfg))

        // Burst coalescing strips noise lines and keeps genuine lines cleanly
        val coalesced = JarvisNotificationListenerService.coalesceMeaningfulBurstLines(
            listOf("bhai kothay achis?", "ekta kotha chilo", "ok", "👍", "Sticker")
        )
        assertEquals(listOf("bhai kothay achis?", "ekta kotha chilo"), coalesced)
    }

    @Test
    fun smartChatReplyPipeline_skipsLowSignalAndUnmentionedGroupsAndHasZeroSenderCooldown() {
        val cfg = fullAutoConfig()
        runBlocking {
            // 1. Short ack -> IGNORE (LOW_SIGNAL_ACK)
            val ackResult = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Kuntal",
                incomingMessage = "thik ache",
                context = context
            )
            assertEquals("IGNORE", ackResult.decision)
            assertTrue(ackResult.shouldSkip)
            assertTrue(ackResult.riskFlags.contains("LOW_SIGNAL_ACK"))

            // 2. Media-only alert -> IGNORE (MEDIA_ONLY)
            val mediaResult = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Brishti",
                incomingMessage = "📷 Photo",
                context = context
            )
            assertEquals("IGNORE", mediaResult.decision)
            assertTrue(mediaResult.shouldSkip)
            assertTrue(mediaResult.riskFlags.contains("MEDIA_ONLY"))

            // 3. Unmentioned group chat -> IGNORE
            val groupResult = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "College Group: Rahul",
                incomingMessage = "Guys kal 9 baje class hai kya?",
                context = context,
                isGroupConversation = true
            )
            assertEquals("IGNORE", groupResult.decision)
            assertTrue(groupResult.shouldSkip)

            // 4. ZERO per-sender timed cooldown: two consecutive substantive messages from the same sender
            //    MUST BOTH produce replies (neither skipped by a cooldown!)
            val firstReply = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★",
                incomingMessage = "bhai ki korchis? amar lekha ta dekechis?",
                context = context
            )
            assertFalse("First substantive message must not be skipped", firstReply.shouldSkip)
            assertEquals("benglish", firstReply.detectedLanguage)
            assertTrue(firstReply.replyText.isNotBlank())
            assertFalse(firstReply.replyText.contains("★"))

            val secondReply = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★",
                incomingMessage = "dada kal bikel 5 tay dekha hobe?",
                context = context
            )
            assertFalse("Second consecutive message must NOT be blocked by any cooldown", secondReply.shouldSkip)
            assertEquals("benglish", secondReply.detectedLanguage)
            assertTrue(secondReply.replyText.isNotBlank())
        }
    }

    // -------------------------------------------------------------------------
    // 6. Live Auto-Reply Fixes: Zero Naive Topic Extractor, should_reply JSON,
    //    Expanded Ack/Closing Guard, Bot/AI Guard, Thread Language Continuity,
    //    English he/him Pronouns, Model Cascade & Fallback Diagnostics Persistence
    // -------------------------------------------------------------------------

    @Test
    fun localFallback_neverInjectsNaiveTopicFragmentsAndUsesCleanHeHimPronouns() {
        val rupamCfg = UserPersonalizationConfig(
            userName = "Rupam",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            autoReplyEnabled = true,
            messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
            availabilityStatus = AvailabilityStatus.BUSY
        )

        // Hinglish message that previously produced broken "(kuch ke baare mein)"
        val (hinglishReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = rupamCfg,
            senderName = "Rahul",
            incomingMessage = "Kuch nahi bhai phone charge pe lagaya",
            detectedLanguage = "hinglish",
            hyperContext = AutoReplyHyperContext()
        )
        assertFalse("Must never contain naive topic fragment", hinglishReply.lowercase().contains("ke baare mein"))
        assertFalse("Must never contain parenthetical topic fragment", hinglishReply.contains("("))
        assertTrue(hinglishReply.isNotBlank())

        // Benglish message must never contain naive "(kuch niye)"
        val (benglishReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = rupamCfg,
            senderName = "Kuntal",
            incomingMessage = "Kuch nahi dada phone ta charge e boshiyechi",
            detectedLanguage = "benglish",
            hyperContext = AutoReplyHyperContext()
        )
        assertFalse("Must never contain naive Benglish topic fragment", benglishReply.lowercase().contains("niye)"))
        assertFalse("Must never contain parenthetical topic fragment", benglishReply.contains("("))

        // English replies for Rupam Sir MUST use he/him/his/he's — NEVER they/them/their
        val englishMessages = listOf(
            "Where are you right now?",
            "Can you call me back when free?",
            "Are we meeting at 6pm?",
            "Can you send the project notes?",
            "Hey, just checking in on today's update"
        )
        for (msg in englishMessages) {
            val (enReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
                config = rupamCfg,
                senderName = "Alex",
                incomingMessage = msg,
                detectedLanguage = "english",
                hyperContext = AutoReplyHyperContext()
            )
            val lower = enReply.lowercase()
            assertFalse("English reply must not contain 'they' for Rupam Sir: $enReply", Regex("\\bthey('ll|'re|'ve)?\\b").containsMatchIn(lower))
            assertFalse("English reply must not contain 'them' for Rupam Sir: $enReply", Regex("\\bthem\\b").containsMatchIn(lower))
            assertFalse("English reply must not contain 'their' for Rupam Sir: $enReply", Regex("\\btheir\\b").containsMatchIn(lower))
            assertFalse("English reply must not contain naive '(about ...)' fragment: $enReply", lower.contains("(about "))
            assertTrue(
                "English reply should use he/him/his/he's for Rupam Sir: $enReply",
                Regex("\\b(he|he's|he'll|him|his)\\b").containsMatchIn(lower)
            )
        }
    }

    @Test
    fun parseStructuredAutoReplyJson_honorsShouldReplyFalseAndPreservesReasonAndSource() {
        val cfg = fullAutoConfig()
        val closingJson = JSONObject().apply {
            put("should_reply", false)
            put("reason", "Sender is just thanking JARVIS and closing the loop.")
            put("reply_text", "")
            put("decision", "IGNORE")
            put("confidence", 0.96)
            put("detected_language", "english")
            put("intent", "closing acknowledgement")
            put("urgency", "low")
            put("relationship", "friend")
        }
        val parsedIgnore = CallerIntelligencePipeline.parseStructuredAutoReplyJson(
            parsed = closingJson,
            incomingMessage = "Got it, JARVIS. Tell him I said hi!",
            senderName = "Rahul",
            threadKey = "com.whatsapp|Rahul",
            config = cfg,
            hyperContext = AutoReplyHyperContext(),
            deterministicFlags = emptyList(),
            replySource = "gemini"
        )
        assertNotNull(parsedIgnore)
        assertEquals("IGNORE", parsedIgnore!!.decision)
        assertTrue(parsedIgnore.shouldSkip)
        assertEquals("", parsedIgnore.replyText)
        assertEquals("gemini", parsedIgnore.replySource)
        assertTrue(parsedIgnore.triageReason.contains("closing the loop"))

        val replyJson = JSONObject().apply {
            put("should_reply", true)
            put("reason", "Direct question about evening plans.")
            put("reply_text", "Rahul Sir, noted — Abhishek Sir will reply as soon as he is back.")
            put("decision", "AUTO_SEND")
            put("confidence", 0.94)
            put("detected_language", "english")
            put("intent", "schedule question")
            put("urgency", "normal")
            put("relationship", "friend")
        }
        val parsedSend = CallerIntelligencePipeline.parseStructuredAutoReplyJson(
            parsed = replyJson,
            incomingMessage = "Are we still on for 7 PM?",
            senderName = "Rahul",
            threadKey = "com.whatsapp|Rahul",
            config = cfg,
            hyperContext = AutoReplyHyperContext(),
            deterministicFlags = emptyList(),
            replySource = "gemini"
        )
        assertNotNull(parsedSend)
        assertEquals("AUTO_SEND", parsedSend!!.decision)
        assertFalse(parsedSend.shouldSkip)
        assertEquals("gemini", parsedSend.replySource)
        assertEquals("", parsedSend.fallbackReason)
        assertTrue(parsedSend.replyText.contains("Rahul Sir"))
    }

    @Test
    fun expandedLowSignalAcksAndPostAwayClosingGuard_blockClosingLoopsWithoutBlockingQuestions() {
        // Regression guard for circular initialization between JarvisSettingsStore & CallerIntelligencePipeline
        val store = com.jarvis.assistant.data.JarvisSettingsStore.getInstance(context)
        assertNotNull(store.current.language)
        assertNotNull(CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(context))

        val allRequestedAcks = listOf(
            "acha", "accha", "achha", "achhaa",
            "ok", "okk", "okay", "k", "kk",
            "hm", "hmm", "hmmm",
            "thik", "theek", "thik hai", "theek hai", "thik ache",
            "done", "alright", "got it", "all good",
            "thanks", "thank you", "no rush", "np",
            "cool", "nice", "sahi hai", "haan", "ha", "ji",
            "Accha!! 👍", "Theek hai...",
            "Acha theek hai bhai", "theek hai bhai", "ok bro", "thik ache dada", "acha ji", "ok yaar", "theek hai sir"
        )
        for (ack in allRequestedAcks) {
            assertTrue(
                "Expected expanded short ack to be ignored: '$ack'",
                AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(ack)
            )
        }

        val priorAwayReplies = listOf(
            "Rahul Sir, main JARVIS bol raha hoon — Rupam Sir abhi phone se thoda door hain, free hote hi reply karenge."
        )
        val closingFollowUps = listOf(
            "Got it, JARVIS",
            "All good, thanks",
            "No rush",
            "Tell him I said hi",
            "Ok JARVIS thanks",
            "Acha theek hai bhai",
            "theek hai bhai",
            "ok bro",
            "accha thik ache dada"
        )
        for (closing in closingFollowUps) {
            assertTrue(
                "Expected post-away closing follow-up to be blocked: '$closing'",
                AutoReplyHyperContextEngine.isPostAwayClosingOrThanksForJarvis(
                    rawMessage = closing,
                    assistantName = "JARVIS",
                    previousJarvisReplies = priorAwayReplies
                )
            )
        }

        // Genuine follow-up questions MUST NOT be blocked by the closing guard
        assertFalse(
            AutoReplyHyperContextEngine.isPostAwayClosingOrThanksForJarvis(
                rawMessage = "Kab tak free honge Rupam?",
                assistantName = "JARVIS",
                previousJarvisReplies = priorAwayReplies
            )
        )
        assertFalse(
            AutoReplyHyperContextEngine.isPostAwayClosingOrThanksForJarvis(
                rawMessage = "Got it, JARVIS — can you remind him about the 8 PM train?",
                assistantName = "JARVIS",
                previousJarvisReplies = priorAwayReplies
            )
        )
    }

    @Test
    fun botAndOfficialAccountGuard_blocksAiAndOfficialSendersAndAllowsRealContacts() {
        val blockedSenders = listOf(
            "Meta AI",
            "WhatsApp",
            "Instagram",
            "Google",
            "MyJio",
            "Airtel",
            "Customer Support",
            "Axis Official",
            "Crypto Bot",
            "Snap AI",
            "HDFC Bank",
            "Swiggy Care"
        )
        for (bot in blockedSenders) {
            assertTrue(
                "Expected bot/official account to be blocked: '$bot'",
                AutoReplyHyperContextEngine.isBotOrOfficialSystemAccount(bot)
            )
        }

        val realContacts = listOf("Kuntal", "Brishti", "Rahul", "Sanchari Roy", "★彡[𝓚𝓾𝓷𝓽𝓪𝓵]彡★", "Ritu")
        for (person in realContacts) {
            assertFalse(
                "Expected real contact to be allowed: '$person'",
                AutoReplyHyperContextEngine.isBotOrOfficialSystemAccount(person)
            )
        }

        // End-to-end pipeline must skip Meta AI with BOT_SPAM flag
        runBlocking {
            val result = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
                config = fullAutoConfig(),
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Meta AI",
                incomingMessage = "Here are 3 ideas for your weekend trip!",
                context = context
            )
            assertEquals("IGNORE", result.decision)
            assertTrue(result.shouldSkip)
            assertTrue(result.riskFlags.contains("BOT_SPAM"))
        }
    }

    @Test
    fun threadLanguageContinuity_preservesActiveLanguageAcrossShortAmbiguousFollowUps() {
        val threadKey = "com.whatsapp|Rahul"
        AutoReplyHyperContextEngine.clearThreadLanguageCache()

        // Turn 1 establishes Hinglish on this thread
        val turn1Lang = AutoReplyHyperContextEngine.detectLanguageWithThreadContinuity(
            incomingMessage = "Bhai kahan hai abhi? Phone utha",
            threadKey = threadKey
        )
        assertEquals("hinglish", turn1Lang)
        assertEquals("hinglish", AutoReplyHyperContextEngine.getRememberedThreadLanguage(threadKey))

        // Turn 2 is a short ambiguous follow-up that has no strong Hinglish markers on its own
        val turn2Lang = AutoReplyHyperContextEngine.detectLanguageWithThreadContinuity(
            incomingMessage = "5 mins",
            threadKey = threadKey
        )
        assertEquals("Short follow-up must stay in Hinglish instead of flipping to English", "hinglish", turn2Lang)

        // Separate Benglish thread stays in Benglish on short follow-up
        val bnKey = "com.whatsapp|Kuntal"
        assertEquals(
            "benglish",
            AutoReplyHyperContextEngine.detectLanguageWithThreadContinuity(
                incomingMessage = "bhai ki korchis? amar lekha ta dekhechis?",
                threadKey = bnKey
            )
        )
        assertEquals(
            "benglish",
            AutoReplyHyperContextEngine.detectLanguageWithThreadContinuity(
                incomingMessage = "2 min later",
                threadKey = bnKey
            )
        )
    }

    @Test
    fun replySourceAndFallbackReason_persistAcrossDatabaseRoundTripAndModelCascadeUsesActiveFlashDefaults() {
        // Auto-reply model cascade starts with active primary Flash and falls back to Flash-Lite (zero retired 2.0-flash-live)
        assertEquals(AssistantPersonality.ModelConfig.PRIMARY_MODEL, AssistantPersonality.AUTO_REPLY_MODEL_CANDIDATES.first())
        assertTrue(AssistantPersonality.AUTO_REPLY_MODEL_CANDIDATES.contains(AssistantPersonality.ModelConfig.FAST_FALLBACK_MODEL))
        val retiredLive = "gemini-2.0-" + "flash-live-001"
        assertFalse(AssistantPersonality.AUTO_REPLY_MODEL_CANDIDATES.any { it.contains(retiredLive) })

        val db = JarvisAutonomousDatabase.getInstance(context)
        val event = IncomingChatNotification(
            key = "0|com.whatsapp|777|tag|1000",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Rahul",
            messageText = "Kuch nahi bhai phone charge pe lagaya",
            timestampMs = System.currentTimeMillis(),
            hasDirectRemoteReply = true,
            autoReplied = true,
            generatedReply = "Rahul Sir, main JARVIS bol raha hoon — Rupam Sir abhi phone se thoda door hain.",
            status = "auto_sent",
            language = "hinglish",
            replySource = "local_fallback",
            fallbackReason = "gemini-2.5-flash: HTTP 429 quota exceeded"
        )
        db.upsertAutoReplyHistory(event)

        val loaded = db.getRecentAutoReplyHistory(10).firstOrNull { it.id == event.id }
        assertNotNull(loaded)
        assertEquals("local_fallback", loaded!!.replySource)
        assertEquals("gemini-2.5-flash: HTTP 429 quota exceeded", loaded.fallbackReason)
        assertEquals("local_fallback", loaded.toJsonObject().optString("replySource"))
        assertEquals("gemini-2.5-flash: HTTP 429 quota exceeded", loaded.toJsonObject().optString("fallbackReason"))
    }

    @Test
    fun postAwayLocalFallback_doesNotRepeatAwayNoticeWhenAlreadyInformed() {
        val rupamCfg = UserPersonalizationConfig(
            userName = "Rupam",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            autoReplyEnabled = true,
            messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
            availabilityStatus = AvailabilityStatus.BUSY
        )
        val priorAway = listOf(
            "I'm JARVIS, Rupam Sir's assistant. He's away from his phone right now, and he'll get back to you soon."
        )
        val (followUpReply, _) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
            config = rupamCfg,
            senderName = "Alex",
            incomingMessage = "Just letting him know the slides are uploaded",
            detectedLanguage = "english",
            hyperContext = AutoReplyHyperContext(),
            previousJarvisReplies = priorAway
        )
        assertFalse(
            "Follow-up reply must NOT repeat 'away from his phone': $followUpReply",
            followUpReply.lowercase().contains("away from his phone")
        )
        assertTrue(followUpReply.isNotBlank())
    }
}
