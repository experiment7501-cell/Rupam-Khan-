package com.jarvis.assistant.context

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.vision.ScreenVisionGate
import com.jarvis.assistant.voice.AssistantPersonality
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric verification suite for Phase 1: Unified Context Engine & Presence Awareness.
 * Covers:
 * - 4-state `UserPresenceState` transitions
 * - Active-Chat Auto-Reply Guard (including `PASSIVE_VIEWING` while unlocked + Unicode/fancy-font matching)
 * - Strict Privacy Filter (blanking banking/UPI/auth apps + `ScreenVisionGate` pause + field redaction)
 * - Compact `[UNIFIED_LIVE_CONTEXT]` prompt budget (<= 500 char summary, top 3-5 memories/guides)
 * - Graceful Accessibility unbound fallback & strict singleton cleanup
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisContextEngineTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ScreenVisionGate.forceReset()
        JarvisContextEngine.resetForTesting()
    }

    @After
    fun tearDown() {
        ScreenVisionGate.forceReset()
        JarvisContextEngine.resetForTesting()
    }

    @Test
    fun presenceClassifier_transitionsAcrossAllFourStatesDeterministically() {
        val now = 1_700_000_000_000L
        val openWhatsAppChat = ActiveChatPresence(
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            chatTitleRaw = "Pravat",
            chatTitleNormalized = "pravat",
            isChatAppForeground = true,
            isOpenThreadDetected = true,
            hasFocusedEditableInput = true,
            lastTypedAtMs = now - 2_000L,
            lastInteractionAtMs = now - 2_000L
        )

        // 1. ACTIVELY_TYPING_IN_CHAT
        assertEquals(
            UserPresenceState.ACTIVELY_TYPING_IN_CHAT,
            JarvisContextEngine.computeUserPresenceState(
                isScreenOn = true,
                isDeviceLocked = false,
                activeChatPresence = openWhatsAppChat,
                lastInteractionAtMs = now - 2_000L,
                lastTypedAtMs = now - 2_000L,
                nowMs = now
            )
        )

        // 2. ACTIVELY_USING_PHONE (non-chat app or non-typing recent interaction)
        val youtubePresence = ActiveChatPresence(isChatAppForeground = false)
        assertEquals(
            UserPresenceState.ACTIVELY_USING_PHONE,
            JarvisContextEngine.computeUserPresenceState(
                isScreenOn = true,
                isDeviceLocked = false,
                activeChatPresence = youtubePresence,
                lastInteractionAtMs = now - 5_000L,
                lastTypedAtMs = 0L,
                nowMs = now
            )
        )

        // 3. PASSIVE_VIEWING (screen on & unlocked, no recent interaction/typing)
        val passiveChat = openWhatsAppChat.copy(
            hasFocusedEditableInput = false,
            lastTypedAtMs = now - 60_000L
        )
        assertEquals(
            UserPresenceState.PASSIVE_VIEWING,
            JarvisContextEngine.computeUserPresenceState(
                isScreenOn = true,
                isDeviceLocked = false,
                activeChatPresence = passiveChat,
                lastInteractionAtMs = now - 60_000L,
                lastTypedAtMs = now - 60_000L,
                nowMs = now
            )
        )

        // 4. IDLE_OR_LOCKED (screen off or device locked)
        assertEquals(
            UserPresenceState.IDLE_OR_LOCKED,
            JarvisContextEngine.computeUserPresenceState(
                isScreenOn = true,
                isDeviceLocked = true,
                activeChatPresence = openWhatsAppChat,
                lastInteractionAtMs = now - 1_000L,
                lastTypedAtMs = now - 1_000L,
                nowMs = now
            )
        )
        assertEquals(
            UserPresenceState.IDLE_OR_LOCKED,
            JarvisContextEngine.computeUserPresenceState(
                isScreenOn = false,
                isDeviceLocked = false,
                activeChatPresence = openWhatsAppChat,
                lastInteractionAtMs = now - 1_000L,
                lastTypedAtMs = now - 1_000L,
                nowMs = now
            )
        )
    }

    @Test
    fun activeChatGuard_skipsMatchingChatAcrossTypingUsingAndPassiveViewing_andHandlesFancyUnicode() {
        val now = 1_700_000_100_000L
        val engine = JarvisContextEngine.getInstance(context)
        engine.setAccessibilityConnected(true)

        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                snippets = listOf(
                    ScreenTextItem("Pravat Das"),
                    ScreenTextItem("Hey bro are you free tonight?")
                ),
                chatHeaderTitle = "Pravat Das",
                hasFocusedEditableInput = true,
                isOpenChatThread = true,
                capturedAtMs = now
            )
        )
        engine.applyTestingState(
            deviceState = JarvisDeviceState(isScreenOn = true, isDeviceLocked = false, batteryPercent = 82),
            contacts = listOf(
                ContactRecord(id = "c1", name = "Pravat Das", phone = "+919876543210", nickname = "Prav")
            ),
            lastInteractionMs = now - 1_000L,
            lastTypedMs = now - 1_000L,
            nowMs = now
        )

        // Actively typing in matching Instagram chat -> SKIP (including fancy Unicode sender)
        assertEquals(UserPresenceState.ACTIVELY_TYPING_IN_CHAT, engine.contextSnapshot.value.userPresenceState)
        assertTrue(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.instagram.android",
                incomingSenderName = "❖PRavat❖",
                nowMs = now,
                refreshHardwareTelemetry = false
            )
        )
        assertTrue(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.instagram.android",
                incomingSenderName = "𝐏𝐑𝐚𝐯𝐚𝐭",
                nowMs = now,
                refreshHardwareTelemetry = false
            )
        )

        // Transition to PASSIVE_VIEWING while unlocked & same chat still foreground -> MUST STILL SKIP!
        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                snippets = listOf(ScreenTextItem("Pravat Das"), ScreenTextItem("See you soon")),
                chatHeaderTitle = "Pravat Das",
                hasFocusedEditableInput = false,
                isOpenChatThread = true,
                capturedAtMs = now + 45_000L
            )
        )
        engine.applyTestingState(
            deviceState = JarvisDeviceState(isScreenOn = true, isDeviceLocked = false, batteryPercent = 81),
            lastInteractionMs = now,
            lastTypedMs = now,
            nowMs = now + 45_000L
        )
        assertEquals(UserPresenceState.PASSIVE_VIEWING, engine.contextSnapshot.value.userPresenceState)
        assertTrue(
            "Active-Chat Guard must continue skipping during PASSIVE_VIEWING while unlocked",
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.instagram.android",
                incomingSenderName = "❖PRavat❖",
                nowMs = now + 45_000L,
                refreshHardwareTelemetry = false
            )
        )

        // Different sender in the same app -> MUST NOT SKIP
        assertFalse(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.instagram.android",
                incomingSenderName = "Rahul Verma",
                nowMs = now + 45_000L,
                refreshHardwareTelemetry = false
            )
        )

        // Different messaging app -> MUST NOT SKIP
        assertFalse(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.whatsapp",
                incomingSenderName = "Pravat Das",
                nowMs = now + 45_000L,
                refreshHardwareTelemetry = false
            )
        )

        // Device locked -> IDLE_OR_LOCKED -> MUST NOT SKIP
        engine.applyTestingState(
            deviceState = JarvisDeviceState(isScreenOn = true, isDeviceLocked = true, batteryPercent = 80),
            nowMs = now + 50_000L
        )
        assertEquals(UserPresenceState.IDLE_OR_LOCKED, engine.contextSnapshot.value.userPresenceState)
        assertFalse(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.instagram.android",
                incomingSenderName = "Pravat Das",
                nowMs = now + 50_000L,
                refreshHardwareTelemetry = false
            )
        )
    }

    @Test
    fun privacyFilter_blanksBankingUpiAuthApps_andMasksSensitiveFieldsElsewhere() {
        val sensitivePackages = listOf(
            "com.phonepe.app",
            "com.google.android.apps.nbu.paisa.user",
            "net.one97.paytm",
            "com.csam.icici.bank.imobile",
            "com.x8bit.bitwarden",
            "com.google.android.apps.authenticator2"
        )
        for (pkg in sensitivePackages) {
            assertTrue("Expected sensitive package: $pkg", ContextPrivacyFilter.isSensitivePackageOrApp(pkg))
            val summary = ContextPrivacyFilter.buildCompactScreenSummary(
                packageName = pkg,
                appLabel = "",
                rawSnippets = listOf(ScreenTextItem("UPI Balance Rs 45,000"), ScreenTextItem("Enter UPI PIN")),
                isScreenVisionPaused = false
            )
            assertEquals("Summary must be strictly blank for $pkg", "", summary)
        }

        // Regular app: masks password node, OTP, PIN, CVV, card number, and API key
        val mixedSummary = ContextPrivacyFilter.buildCompactScreenSummary(
            packageName = "com.android.chrome",
            appLabel = "Chrome",
            rawSnippets = listOf(
                ScreenTextItem("Checkout Page"),
                ScreenTextItem("hunter2secret", isPasswordNode = true, resourceId = "password_field"),
                ScreenTextItem("Your OTP is 849201 valid for 5 mins"),
                ScreenTextItem("Card 4532 1488 0343 6467 CVV 742"),
                ScreenTextItem("Key AIzaSyDummySecretKey12345678901234567")
            ),
            isScreenVisionPaused = false
        )
        assertTrue(mixedSummary.contains("Checkout Page"))
        assertTrue(mixedSummary.contains(ContextPrivacyFilter.REDACTED_TOKEN))
        assertFalse(mixedSummary.contains("hunter2secret"))
        assertFalse(mixedSummary.contains("849201"))
        assertFalse(mixedSummary.contains("4532 1488"))
        assertFalse(mixedSummary.contains("742"))
        assertFalse(mixedSummary.contains("AIzaSyDummySecretKey"))

        // Instant blanking when Accessibility switches into a banking app before debounce fires
        val engine = JarvisContextEngine.getInstance(context)
        engine.setAccessibilityConnected(true)
        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.android.chrome",
                appLabel = "Chrome",
                snippets = listOf(ScreenTextItem("Tech News Headline"))
            )
        )
        assertTrue(engine.contextSnapshot.value.screenSummary.contains("Tech News"))

        engine.handleAccessibilityEvent(
            eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            packageName = "com.phonepe.app",
            isEditableSource = false,
            hasTextChange = false,
            captureProvider = null
        )
        assertTrue(engine.contextSnapshot.value.isSensitiveAppForeground)
        assertEquals("", engine.contextSnapshot.value.screenSummary)

        // ScreenVisionGate paused -> blank summary
        val token = ScreenVisionGate.acquirePause("Macro running")
        try {
            val pausedSummary = ContextPrivacyFilter.buildCompactScreenSummary(
                packageName = "com.android.chrome",
                appLabel = "Chrome",
                rawSnippets = listOf(ScreenTextItem("Visible text")),
                isScreenVisionPaused = ScreenVisionGate.isPaused()
            )
            assertEquals("", pausedSummary)
        } finally {
            ScreenVisionGate.releasePause(token, cooldownMs = 0L)
        }
    }

    @Test
    fun compactPromptBlock_enforces500CharSummaryCapAndTop3To5MemoryGuideBudget() {
        val engine = JarvisContextEngine.getInstance(context)
        engine.setAccessibilityConnected(true)

        val longSnippets = (1..25).map { idx ->
            ScreenTextItem("YouTube video item number $idx with a detailed description about Kotlin coroutines and Compose optimization")
        }
        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.google.android.youtube",
                appLabel = "YouTube",
                snippets = longSnippets
            )
        )

        val tenMemories = (1..10).map { i ->
            MemoryItem(
                id = "m$i",
                category = MemoryCategory.PREFERENCES,
                fact = if (i <= 4) "User watches YouTube Kotlin architecture talks #$i" else "General user fact #$i",
                importance = 4
            )
        }
        val eightGuides = (1..8).map { i ->
            NavigationGuideItem(
                id = "g$i",
                appName = if (i <= 5) "YouTube" else "Spotify",
                trigger = "action $i",
                steps = "Step A -> Step B for guide $i"
            )
        }

        engine.applyTestingState(
            deviceState = JarvisDeviceState(
                batteryPercent = 76,
                isCharging = true,
                isScreenOn = true,
                isDeviceLocked = false,
                isDndActive = false,
                ringerModeLabel = "Normal",
                inVoiceOrMediaCall = false,
                networkType = "Wi-Fi"
            ),
            availabilityContext = JarvisAvailabilityContext(
                status = AvailabilityStatus.BUSY,
                statusLabel = AvailabilityStatus.BUSY.displayLabel,
                customNote = "In a coding sprint",
                isQuietHoursActive = false,
                autoReplyEnabled = true,
                effectiveAutoReplyActive = true
            ),
            memories = tenMemories,
            guides = eightGuides
        )

        val snap = engine.contextSnapshot.value
        assertTrue(
            "screenSummary must be strictly capped at <= 500 chars (was ${snap.screenSummary.length})",
            snap.screenSummary.length <= ContextPrivacyFilter.MAX_SCREEN_SUMMARY_CHARS
        )
        assertTrue(snap.relevantMemories.size <= JarvisContextEngine.MAX_SNAPSHOT_MEMORIES)
        assertTrue(snap.relevantGuides.size <= JarvisContextEngine.MAX_SNAPSHOT_GUIDES)

        val block = engine.buildCompactPromptBlock(
            queryHint = "YouTube Kotlin",
            includeMemories = true,
            maxMemories = 4,
            maxGuides = 3,
            refreshHardwareTelemetry = false
        )
        assertTrue(block.startsWith("[UNIFIED_LIVE_CONTEXT]"))
        assertTrue(block.contains("YouTube (com.google.android.youtube)"))
        assertTrue(block.contains("Battery 76% (charging)"))
        assertTrue(block.contains("Availability Persona: Busy"))

        val memLines = block.lines().filter { it.trimStart().startsWith("* [") }
        val guideLines = block.lines().filter { it.trimStart().startsWith("* YouTube") }
        assertTrue("Expected <= 4 memories in prompt, got ${memLines.size}", memLines.size in 1..4)
        assertTrue("Expected <= 3 guides in prompt, got ${guideLines.size}", guideLines.size in 1..3)

        // Verify AssistantPersonality cleanly embeds unifiedContextBlock without breaking existing behavior
        val fullInstruction = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.ENGLISH,
            userName = "Pravat",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true,
            unifiedContextBlock = block
        )
        assertTrue(fullInstruction.contains("[UNIFIED_LIVE_CONTEXT]"))
        assertTrue(fullInstruction.contains("YouTube (com.google.android.youtube)"))
    }

    @Test
    fun accessibilityUnbound_clearsStaleScreenStateGracefullyAndDisablesActiveChatSkip() {
        val engine = JarvisContextEngine.getInstance(context)
        engine.setAccessibilityConnected(true)
        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                snippets = listOf(ScreenTextItem("Rahul"), ScreenTextItem("On my way")),
                chatHeaderTitle = "Rahul",
                hasFocusedEditableInput = true,
                isOpenChatThread = true
            )
        )
        assertEquals("com.whatsapp", engine.contextSnapshot.value.activeAppPackage)

        // Disconnect Accessibility Service -> graceful fallback
        engine.setAccessibilityConnected(false)
        val snap = engine.contextSnapshot.value
        assertFalse(snap.accessibilityConnected)
        assertEquals("", snap.activeAppPackage)
        assertEquals("", snap.screenSummary)
        assertFalse(snap.activeChatPresence.isOpenThreadDetected)
        assertFalse(
            engine.shouldSkipAutoReplyForActiveChat(
                incomingPackage = "com.whatsapp",
                incomingSenderName = "Rahul",
                refreshHardwareTelemetry = false
            )
        )

        val promptBlock = engine.buildCompactPromptBlock(refreshHardwareTelemetry = false)
        assertTrue(promptBlock.contains("Unavailable (Accessibility unbound)"))
    }
}
