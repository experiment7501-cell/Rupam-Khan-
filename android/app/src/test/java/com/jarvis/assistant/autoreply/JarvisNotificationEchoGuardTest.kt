package com.jarvis.assistant.autoreply

import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.AssistantPersonality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class JarvisNotificationEchoGuardTest {

    private val defaultConfig = UserPersonalizationConfig(
        userName = "Alex",
        userHonorific = "Sir",
        assistantName = "JARVIS",
        selfAliases = setOf("MR.ALEX", "@alex_official")
    )

    private val configWithoutAliases = UserPersonalizationConfig(
        userName = "Alex",
        userHonorific = "Sir",
        assistantName = "JARVIS",
        selfAliases = emptySet()
    )

    @Before
    fun setUp() {
        JarvisNotificationListenerService.clearEchoGuardsForTesting()
    }

    // =========================================================================
    // SAFEGUARD 1: Ignore RemoteInput Echoes (EXTRA_REMOTE_INPUT_HISTORY)
    // =========================================================================

    @Test
    fun safeguard1_dropsUpdateWhenLatestMessageMatchesRemoteInputHistory() {
        val dropped = JarvisNotificationListenerService.isRemoteInputEchoUpdate(
            remoteInputHistory = listOf("Haan bhai, 5 min mein call karta hoon."),
            latestMessage = "Haan bhai, 5 min mein call karta hoon.",
            senderName = "Rahul",
            sbnKey = "0|com.whatsapp|101|null|10234",
            convKey = "com.whatsapp|Rahul",
            packageName = "com.whatsapp",
            nowMs = 1_000_000L
        )
        assertTrue("Expected RemoteInput history echo to be dropped", dropped)
    }

    @Test
    fun safeguard1_dropsUpdateWhenAndroidRepostsRepliedMessageWithRemoteInputHistory() {
        val t0 = 1_000_000L
        val sbnKey = "0|com.instagram.android|55|null|10235"
        val convKey = "com.instagram.android|Rahul"

        JarvisNotificationListenerService.preRegisterOutgoingReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.instagram.android",
            senderName = "Rahul",
            repliedToMessage = "Kal milte hain kya?",
            replyText = "Haan bhai, shaam ko milte hain!",
            nowMs = t0
        )

        val dropped = JarvisNotificationListenerService.isRemoteInputEchoUpdate(
            remoteInputHistory = listOf("Haan bhai, shaam ko milte hain!"),
            latestMessage = "Kal milte hain kya?",
            senderName = "Rahul",
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.instagram.android",
            nowMs = t0 + 800L
        )
        assertTrue("Expected re-posted original message with RemoteInput history to be dropped", dropped)
    }

    @Test
    fun safeguard1_allowsGenuinelyNewContactReplyEvenWhenHistoryExists() {
        val t0 = 1_000_000L
        val sbnKey = "0|com.whatsapp|102|null|10234"
        val convKey = "com.whatsapp|Rahul"

        JarvisNotificationListenerService.preRegisterOutgoingReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.whatsapp",
            senderName = "Rahul",
            repliedToMessage = "Kaha ho?",
            replyText = "Bas 10 min mein pahunch raha hoon.",
            nowMs = t0
        )

        val dropped = JarvisNotificationListenerService.isRemoteInputEchoUpdate(
            remoteInputHistory = listOf("Bas 10 min mein pahunch raha hoon."),
            latestMessage = "Theek hai, main gate pe wait kar raha hoon",
            senderName = "Rahul",
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.whatsapp",
            nowMs = t0 + 10_000L
        )
        assertFalse("Expected genuinely new reply from contact to pass through", dropped)
    }

    // =========================================================================
    // SAFEGUARD 2: Strict MessagingStyle & Profile Self-Sender Check
    // =========================================================================

    @Test
    fun safeguard2_dropsNullBlankYouMeSystemAndConfiguredSelfSenders() {
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = null,
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "   ",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "You",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "Me",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "MR.ALEX",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = "MR.ALEX",
                styleUserName = null,
                cfg = configWithoutAliases
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "MR.ALEX",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "alex_official",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = defaultConfig
            )
        )
        // Automatic title-prefixed handle detection even without manual selfAliases configured
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "MR.ALEX",
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = configWithoutAliases
            )
        )
        // Person key equality check
        assertTrue(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "Any Display Name",
                senderKey = "user_key_42",
                styleUserKey = "user_key_42",
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = configWithoutAliases
            )
        )
    }

    @Test
    fun safeguard2_allowsRealContactsIncludingSharedFirstName() {
        assertFalse(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "Rahul",
                senderKey = "contact_rahul",
                styleUserKey = "user_self",
                extraSelfDisplayName = "MR.ALEX",
                styleUserName = "You",
                cfg = defaultConfig
            )
        )
        assertFalse(
            JarvisNotificationListenerService.isSelfSender(
                senderName = "Alex Sharma",
                senderKey = "contact_alex_sharma",
                styleUserKey = "user_self",
                extraSelfDisplayName = "MR.ALEX",
                styleUserName = "You",
                cfg = configWithoutAliases
            )
        )
    }

    // =========================================================================
    // SAFEGUARD 3: Recently Sent Reply Cache (2-Minute TTL Echo Filter)
    // =========================================================================

    @Test
    fun safeguard3_catchesMutatedSenderEchoWithin2MinutesAndExpiresAfter() {
        val t0 = 5_000_000L
        val sbnKey = "0|com.instagram.android|77|null|10235"
        val origConvKey = "com.instagram.android|Rahul"
        val mutatedConvKey = "com.instagram.android|MR.ALEX"
        val sentReply = "Bhai abhi thoda busy hoon, baad mein text karta hoon!"

        JarvisNotificationListenerService.preRegisterOutgoingReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = origConvKey,
            packageName = "com.instagram.android",
            senderName = "Rahul",
            repliedToMessage = "Free ho kya?",
            replyText = sentReply,
            nowMs = t0
        )

        // Instagram re-posts echo under MR.ALEX with smart punctuation & prefix
        assertTrue(
            "Expected echo with mutated sender name to be caught within 2 min",
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = mutatedConvKey,
                packageName = "com.instagram.android",
                senderName = "MR.ALEX",
                incomingText = "MR.ALEX: $sentReply",
                nowMs = t0 + 1_500L
            )
        )

        // Truncated preview ending in ellipsis
        assertTrue(
            "Expected truncated preview echo to be caught",
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = origConvKey,
                packageName = "com.instagram.android",
                senderName = "Rahul",
                incomingText = "Bhai abhi thoda busy hoon…",
                nowMs = t0 + 45_000L
            )
        )

        // Different text from contact is NOT flagged as echo
        assertFalse(
            "Expected different message not to be flagged as echo",
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = origConvKey,
                packageName = "com.instagram.android",
                senderName = "Rahul",
                incomingText = "Okay koi baat nahi",
                nowMs = t0 + 5_000L
            )
        )

        // Expires cleanly at >= 120,000 ms (2-minute TTL)
        assertFalse(
            "Expected sent reply echo cache entry to expire after 2 minutes",
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = mutatedConvKey,
                packageName = "com.instagram.android",
                senderName = "MR.ALEX",
                incomingText = sentReply,
                nowMs = t0 + 120_000L
            )
        )
    }

    @Test
    fun safeguard3_rollbackRemovesPreRegisteredEchoEntryOnSendFailure() {
        val t0 = 6_000_000L
        val sbnKey = "0|com.whatsapp|88|null|10234"
        val convKey = "com.whatsapp|Priya"
        val replyText = "On my way!"

        val token = JarvisNotificationListenerService.preRegisterOutgoingReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.whatsapp",
            senderName = "Priya",
            repliedToMessage = "Where are you?",
            replyText = replyText,
            nowMs = t0
        )

        assertTrue(
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = "com.whatsapp",
                senderName = "Priya",
                incomingText = replyText,
                nowMs = t0 + 100L
            )
        )

        JarvisNotificationListenerService.rollbackPreRegisteredReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = convKey,
            packageName = "com.whatsapp",
            token = token
        )

        assertFalse(
            JarvisNotificationListenerService.isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = "com.whatsapp",
                senderName = "Priya",
                incomingText = replyText,
                nowMs = t0 + 200L
            )
        )
    }

    // =========================================================================
    // SAFEGUARD 4: 5-Second Post-Reply Cooldown per sbn.key
    // =========================================================================

    @Test
    fun safeguard4_enforces5SecondCooldownForSameKeyAndAllowsDifferentSenderOrAfterExpiry() {
        val t0 = 9_000_000L
        val sbnKey = "0|com.whatsapp|301|null|10234"

        JarvisNotificationListenerService.preRegisterOutgoingReplyEchoGuard(
            sbnKey = sbnKey,
            convKey = "com.whatsapp|Rahul",
            packageName = "com.whatsapp",
            senderName = "Rahul",
            repliedToMessage = "Dinner hua?",
            replyText = "Haan bhai ho gaya!",
            nowMs = t0
        )

        // Duplicate update for same key & same sender within 5s -> drop
        assertTrue(
            "Expected duplicate update within 5s cooldown to be dropped",
            JarvisNotificationListenerService.shouldDropDueToPostReplyCooldown(
                sbnKey = sbnKey,
                senderName = "Rahul",
                messageText = "Kya khaya?",
                nowMs = t0 + 2_500L
            )
        )

        // Genuinely new message from a DIFFERENT non-self sender on the same key -> allow
        assertFalse(
            "Expected new message from different sender during cooldown to pass",
            JarvisNotificationListenerService.shouldDropDueToPostReplyCooldown(
                sbnKey = sbnKey,
                senderName = "Ananya",
                messageText = "Hey! Are you joining?",
                nowMs = t0 + 2_500L
            )
        )

        // After 5 seconds (>= 5,000ms), same sender's new message is allowed again
        assertFalse(
            "Expected same sender message after 5s cooldown to pass",
            JarvisNotificationListenerService.shouldDropDueToPostReplyCooldown(
                sbnKey = sbnKey,
                senderName = "Rahul",
                messageText = "Kya khaya?",
                nowMs = t0 + 5_000L
            )
        )
    }

    // =========================================================================
    // Non-Regression: Story/Status Likes & Message Emoji Reactions
    // =========================================================================

    @Test
    fun nonRegression_storyLikeAndEmojiReactionFilterStillWorks() {
        assertTrue(
            JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification(
                sender = "Rahul",
                message = "Liked your story"
            )
        )
        assertTrue(
            JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification(
                sender = "Priya",
                message = "Reacted ❤️ to \"See you soon\""
            )
        )
        assertFalse(
            JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification(
                sender = "Rahul",
                message = "Replied to your story: Awesome sunset bro!"
            )
        )
    }

    // =========================================================================
    // Preserved Identity & Message Auto-Reply Configuration Rules
    // =========================================================================

    @Test
    fun cleanSlateIdentity_addressesUserStrictlyAsSirUntilNameSet() {
        val defaultCfg = UserPersonalizationConfig()
        assertEquals("", defaultCfg.userName)
        assertEquals("Dost", defaultCfg.formattedUserTitle)
        assertEquals("Sir", defaultCfg.copy(userHonorific = "Sir").formattedUserTitle)
        assertFalse(defaultCfg.formattedUserTitle.contains("User", ignoreCase = true))

        val promptBlank = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        assertTrue(promptBlank.contains("using \"Sir\""))
        assertTrue(promptBlank.contains("CLEAN SLATE"))
        assertTrue(promptBlank.contains("set_user_name"))
        assertFalse(promptBlank.contains("using \"User\""))
        assertFalse(promptBlank.contains("serving User"))

        val namedCfg = defaultCfg.copy(userName = "Aarav", userHonorific = "Sir")
        assertEquals("Aarav Sir", namedCfg.formattedUserTitle)
    }

    @Test
    fun monitoredMessagingApps_defaultToOptInEmptySetAndQuietHoursWrap() {
        val cfg = UserPersonalizationConfig()
        assertTrue(cfg.whitelistedPackages.isEmpty())
        assertEquals(19, UserPersonalizationConfig.MONITORED_MESSAGING_APP_CATALOG.size)
        val catalogPackages = UserPersonalizationConfig.MONITORED_MESSAGING_APP_CATALOG.map { it.packageName }.toSet()
        assertTrue(catalogPackages.contains("com.android.mms"))
        assertTrue(catalogPackages.contains("com.motorola.messaging"))

        val quietCfg = cfg.copy(quietHoursEnabled = true, quietHoursStartHour = 23, quietHoursEndHour = 7)
        assertTrue(quietCfg.isWithinQuietHours(23))
        assertTrue(quietCfg.isWithinQuietHours(2))
        assertFalse(quietCfg.isWithinQuietHours(7))
        assertFalse(quietCfg.isWithinQuietHours(14))
    }
}
