package com.jarvis.assistant.wave_c

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.AutoReplyGuardrailEngine
import com.jarvis.assistant.autoreply.AutoReplyHyperContextEngine
import com.jarvis.assistant.autoreply.AutoReplyLlmProviderRegistry
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.MediaShareKind
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.FriendshipChapterRecord
import com.jarvis.assistant.hyperawareness.FriendshipChaptersEngine
import com.jarvis.assistant.hyperawareness.UnifiedConversationMemory
import com.jarvis.assistant.hyperawareness.UnifiedDialogueRole
import com.jarvis.assistant.hyperawareness.UnifiedDialogueSurface
import com.jarvis.assistant.hyperawareness.UnifiedDialogueTurn
import com.jarvis.assistant.privacy.FrameOcrEngine
import com.jarvis.assistant.privacy.PrivacyShieldAction
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import com.jarvis.assistant.privacy.ScreenTextRegion
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JarvisWaveCStabilizationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AutoReplyGuardrailEngine.clearForTesting()
        JarvisNotificationListenerService.clearThreadWatermarksForTesting()
        PrivacyShieldFirewall.resetForTesting()
        UnifiedConversationMemory.clearForTesting(context)
        JarvisAutonomousDatabase.getInstance(context).clearAllV5Tables(preserveIdentityManifest = true)
    }

    @After
    fun tearDown() {
        PrivacyShieldFirewall.resetForTesting()
        AutoReplyGuardrailEngine.clearForTesting()
        JarvisNotificationListenerService.clearThreadWatermarksForTesting()
        UnifiedConversationMemory.clearForTesting(context)
    }

    @Test
    fun privacyShield_masksOtp_dropsGovIdAndKey_allowsCasualSixDigit_andHonorsCooldown() {
        var nowMs = 10_000L
        var closedCount = 0
        var ocrThrow = false
        var regions = emptyList<ScreenTextRegion>()

        PrivacyShieldFirewall.clockMsProvider = { nowMs }
        PrivacyShieldFirewall.ocrEngine = object : FrameOcrEngine {
            override fun extractRegions(bitmap: Bitmap, rotationDegrees: Int): List<ScreenTextRegion> {
                if (ocrThrow) throw RuntimeException("simulated mlkit failure")
                return regions
            }

            override fun close() {
                closedCount++
            }
        }

        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)

        // 1. Casual 6-digit price/clock must NOT be blocked
        regions = listOf(ScreenTextRegion("Total bill 123456 items", Rect(4, 4, 100, 30)))
        val benign = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = emptyList(),
            packageName = "com.example.shop",
            nowMs = nowMs
        )
        assertEquals(PrivacyShieldAction.ALLOW, benign.action)

        // 2. Contextual OTP must be masked in frame
        regions = listOf(ScreenTextRegion("Your verification OTP is 482913", Rect(4, 4, 120, 40)))
        val otpResult = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = emptyList(),
            packageName = "com.google.android.apps.messaging",
            nowMs = nowMs
        )
        assertEquals(PrivacyShieldAction.MASK_OTP_IN_FRAME, otpResult.action)

        // 3. API key must hard-drop and latch 4s blackout cooldown
        regions = listOf(ScreenTextRegion("AIzaSyD-EXAMPLEKEY1234567890ABCDE", Rect(4, 4, 120, 40)))
        val dropResult = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = emptyList(),
            packageName = "com.example.notes",
            nowMs = nowMs
        )
        assertEquals(PrivacyShieldAction.HARD_DROP_FRAME, dropResult.action)
        assertTrue(PrivacyShieldFirewall.isBlackoutCooldownActive(nowMs + 1_000L))

        // Wait past cooldown, then verify OCR failure behavior
        nowMs += PrivacyShieldFirewall.BLACKOUT_COOLDOWN_MS + 500L
        ocrThrow = true
        val benignErr = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = emptyList(),
            packageName = "com.example.nature",
            highRiskContextActive = false,
            nowMs = nowMs
        )
        assertEquals(PrivacyShieldAction.ALLOW, benignErr.action)

        val riskyErr = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = emptyList(),
            packageName = "com.example.browser",
            highRiskContextActive = true,
            nowMs = nowMs
        )
        assertEquals(PrivacyShieldAction.HARD_DROP_FRAME, riskyErr.action)
        assertEquals("layer3_ocr_error_fail_closed_high_risk", riskyErr.reason)

        PrivacyShieldFirewall.releaseOcrEngine()
        assertEquals(1, closedCount)
    }

    @Test
    fun networkSecurity_manifestAndCallerPipeline_enforceHttpsOnly() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        if (manifestFile.exists()) {
            val content = manifestFile.readText()
            assertFalse(content.contains("android:usesCleartextTraffic=\"true\""))
        }
        val pipelineFile = File("src/main/java/com/jarvis/assistant/autoreply/CallerIntelligencePipeline.kt")
        if (pipelineFile.exists()) {
            val src = pipelineFile.readText()
            assertFalse(src.contains("startsWith(\"http://\")"))
        }
    }

    @Test
    fun multiAppMessaging_isolation_stories_emoji_zeroLeak_andLlmProviderFix() = runBlocking {
        // SMS app mapping
        assertEquals("Messages", JarvisNotificationListenerService.mapAppLabel("com.android.mms"))
        assertEquals("Moto Messages", JarvisNotificationListenerService.mapAppLabel("com.motorola.messaging"))

        // Group summary header blocked
        val summaryNotif = Notification().apply {
            flags = Notification.FLAG_GROUP_SUMMARY
        }
        assertTrue(
            JarvisNotificationListenerService.isBlockedSystemOrProgressNotification(
                summaryNotif,
                title = "WhatsApp",
                text = "5 messages from 3 chats",
                hasDirectReply = true
            )
        )

        // IG stories URL guarded
        assertEquals(
            MediaShareKind.INSTAGRAM_REEL_OR_POST,
            AutoReplyGuardrailEngine.classifyMediaOrReelShare(
                "https://www.instagram.com/stories/user/123456/",
                appPackage = "com.instagram.android"
            )
        )

        // WhatsApp vs WhatsApp Business + Group vs 1:1 isolated
        val cfg = UserPersonalizationConfig(maxTurnsPerSenderWindow = 2, turnCapWindowMinutes = 15)
        AutoReplyGuardrailEngine.recordAutoReplySent("com.whatsapp", "Rahul", 1000L, isGroupConversation = false)
        AutoReplyGuardrailEngine.recordAutoReplySent("com.whatsapp", "Rahul", 1100L, isGroupConversation = false)
        assertFalse(AutoReplyGuardrailEngine.canAutoReplyNow("com.whatsapp", "Rahul", cfg, 1200L, isGroupConversation = false).allowed)
        assertTrue(AutoReplyGuardrailEngine.canAutoReplyNow("com.whatsapp", "Rahul", cfg, 1200L, isGroupConversation = true).allowed)
        assertTrue(AutoReplyGuardrailEngine.canAutoReplyNow("com.whatsapp.w4b", "Rahul", cfg, 1200L, isGroupConversation = false).allowed)

        // Stale epoch watermark drops re-posted older history
        JarvisNotificationListenerService.recordThreadWatermark("com.whatsapp|Rahul", 5000L, context)
        assertTrue(JarvisNotificationListenerService.isStaleThreadWatermark("com.whatsapp|Rahul", 4999L))
        assertFalse(JarvisNotificationListenerService.isStaleThreadWatermark("com.whatsapp|Rahul", 5001L))

        // Pure ZWJ + skin-tone emoji recognized
        assertTrue(AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply("\uD83D\uDC68\u200D\uD83D\uDCBB\uD83D\uDC4D\uD83C\uDFFD"))

        // AutoReplyLlmProvider no longer emits literal Locale.ROOT
        AutoReplyLlmProviderRegistry.clearForTesting()
        val diag = AutoReplyLlmProviderRegistry.getProvider().generateReply(
            context,
            com.jarvis.assistant.autoreply.AutoReplyLlmRequest(
                config = cfg,
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Test",
                threadKey = "com.whatsapp|Test",
                sanitizedFirstName = "Test",
                preferredRomanAddress = "Test ji",
                preferredBanglaAddress = "Test ji",
                inferredGenderWireValue = "unknown",
                activeThreadLanguage = "hinglish",
                alreadyInformedAway = false,
                systemPrompt = "",
                userPrompt = "",
                incomingMessage = "hi",
                conversationHistory = emptyList(),
                previousJarvisReplies = emptyList(),
                screenContext = emptyList(),
                isGroupConversation = false,
                hyperContext = com.jarvis.assistant.autoreply.AutoReplyHyperContext(),
                deterministicRiskFlags = emptyList(),
                threadTurns = emptyList()
            )
        ).diagnosticError
        assertFalse(diag.contains("en_US") || diag.contains("Locale"))

        // Centralized Zero-Leak outbound sanitizer strips all internal cues
        val dirty = "[INTERNAL_CONTEXT: secret] <thought>plan</thought> <anti_repetition>skip</anti_repetition> Onset=warm Stillness=0.4 AUDIBLE_SMILE_IN_VOICE Haan bhai, abhi aata hoon."
        val clean = AutoReplyGuardrailEngine.sanitizeOutboundMessageText(dirty)
        assertEquals("Haan bhai, abhi aata hoon.", clean)
    }

    @Test
    fun durableTimeline_extractiveFallback_truthfulCounts_andNonTruncatableHumanRealismSlot() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val nowMs = 1_765_000_000_000L

        // Enqueue 14 evicted turns across Live Voice and Text Chat
        for (i in 1..14) {
            db.enqueueDurableEvictedTurn(
                UnifiedDialogueTurn(
                    turnId = "ev_$i",
                    surface = if (i % 2 == 0) UnifiedDialogueSurface.LIVE_VOICE else UnifiedDialogueSurface.TEXT_CHAT,
                    role = if (i % 2 == 0) UnifiedDialogueRole.JARVIS else UnifiedDialogueRole.USER,
                    text = "Building solar drone battery controller step $i",
                    timestampMs = nowMs - (15 - i) * 60_000L
                )
            )
        }
        assertEquals(14, db.getPendingEvictedTurnsCount())

        // Rollup with simulated LLM 503 failure -> extractive milestone fallback commits durably
        val chapter = FriendshipChaptersEngine.rollupEvictedTurnsIfDue(
            context = context,
            forceOnSessionClose = false,
            nowMs = nowMs,
            summarizer = { throw IllegalStateException("HTTP 503") }
        )
        assertNotNull(chapter)
        assertEquals(0, db.getPendingEvictedTurnsCount())
        assertTrue(db.getFriendshipChaptersCount() >= 1)

        // Add 105 chapters to verify truthful COUNT(*) (not capped at 24) and prompt budget safety
        for (c in 2..105) {
            db.upsertFriendshipChapter(
                FriendshipChapterRecord(
                    chapterNum = c,
                    periodLabel = "Dec 2026",
                    evolutionSummary = "Chapter $c discussing Kotlin architecture and solar drone telemetry tuning.",
                    createdAtMillis = nowMs - c * 86_400_000L
                )
            )
        }
        assertEquals(105, db.getFriendshipChaptersCount())

        val retrieved = FriendshipChaptersEngine.retrieveRelevantChaptersForPrompt(
            context = context,
            query = "solar drone battery controller",
            nowMs = nowMs,
            maxResults = 4,
            maxTokens = 280,
            language = AssistantLanguage.HINGLISH
        )
        assertTrue(retrieved.isNotEmpty())
        val retrievedTokens = retrieved.sumOf { AssistantPersonality.estimateTokens(it) }
        assertTrue("Retrieved chapters exceeded 280 tokens: $retrievedTokens", retrievedTokens <= 280)

        // Enforce 1450-token prompt budget with 100+ chapters -> Human-Realism Core & Emotion/Arc NEVER dropped
        val hugeChapters = (1..120).joinToString("\n") {
            "- [pichhle mahine] Chapter $it long historical recap about daily coding and weekend projects."
        }
        val emotionBlock = "ACTIVE_EMOTION: valence=0.72 mood=warm_playful arc=playful_tease"
        val budgeted = AssistantPersonality.enforceSystemPromptTokenBudget(
            languageLockBlock = "LOCK: HINGLISH",
            emotionalArcAndSoulBlock = emotionBlock,
            modeAndToolsBlock = "TOOLS: open_app, send_message",
            memoryAndChaptersBlock = "USER LONG-TERM MEMORY BANK:\n$hugeChapters",
            optionalExtrasBlock = "EXTRAS: " + "verbose ".repeat(600),
            finalLanguageReminder = "FINAL: HINGLISH",
            maxTotalTokens = AssistantPersonality.MAX_SYSTEM_PROMPT_TOKENS
        )
        assertTrue(AssistantPersonality.estimateTokens(budgeted) <= AssistantPersonality.MAX_SYSTEM_PROMPT_TOKENS)
        assertTrue(budgeted.contains("ACTIVE_EMOTION: valence=0.72"))
        assertTrue(budgeted.contains("[HUMAN_REALISM_CORE — NEVER DROP]"))
        assertTrue(budgeted.contains("Organic Recall:"))
    }
}
