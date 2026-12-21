package com.jarvis.assistant.reliability

import com.jarvis.assistant.automation.GroundedToolResult
import com.jarvis.assistant.automation.LocalFastPathAction
import com.jarvis.assistant.automation.LocalImperativeFastPathRouter
import com.jarvis.assistant.automation.ToolExecutionStatus
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisWhiteLabelFormatter
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import com.jarvis.assistant.privacy.PrivacyShieldAction
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import com.jarvis.assistant.sky.SkyDiagnosticsSnapshot
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ModelHealthStatus
import com.jarvis.assistant.voice.ModelLane
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.youtube.YouTubeSmartController
import com.jarvis.assistant.youtube.YouTubeSmartResolver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * JARVIS V7.5 Comprehensive Reliability, Zero-Quota-Suicide, Grounded Automation,
 * OCR Deadlock, Audio Cushion & Creator Identity Rescue verification suite.
 */
class JarvisReliabilityAndAutomationRescueTest {

    @Before
    fun setUp() {
        GeminiModelResolver.clearCacheForTesting()
        LocalImperativeFastPathRouter.resetDedupForTesting()
        PrivacyShieldFirewall.resetForTesting()
        AntiRepetitionLedger.resetToDay0(null)
        YouTubeSmartController.clearLastLaunchedState()
        YouTubeSmartController.resetAutoAdSkipCooldownForTesting()
        JarvisPipelineDiagnostics.clearAll()
    }

    @After
    fun tearDown() {
        GeminiModelResolver.clearCacheForTesting()
        LocalImperativeFastPathRouter.resetDedupForTesting()
        PrivacyShieldFirewall.resetForTesting()
        AntiRepetitionLedger.resetToDay0(null)
        YouTubeSmartController.clearLastLaunchedState()
    }

    // -------------------------------------------------------------------------
    // PART 1: Zero-Quota-Suicide, Exact-ID Pruning, 3-Model Cap & Key Hot-Swap
    // -------------------------------------------------------------------------

    @Test
    fun modelResolver_exactIdPruningProtectsLiveNativeAudioAndCapsToThreeFlashModels() {
        // Exact dead Chat REST IDs are pruned
        assertTrue(GeminiModelResolver.isDeadChatRestModelExact("gemini-4-argon"))
        assertTrue(GeminiModelResolver.isDeadChatRestModelExact("gemini-2.5-flash"))
        assertTrue(GeminiModelResolver.isDeadChatRestModelExact("gemini-2.5-pro"))
        assertTrue(GeminiModelResolver.isDeadChatRestModelExact("gemini-2.5-flash-lite"))
        // Live native-audio models MUST NEVER match exact dead chat pruning
        assertFalse(GeminiModelResolver.isDeadChatRestModelExact("gemini-2.5-flash-native-audio-preview-12-2025"))
        assertFalse(GeminiModelResolver.isDeadChatRestModelExact("models/gemini-2.5-flash-native-audio-preview-12-2025"))
        assertEquals(
            "models/gemini-2.5-flash-native-audio-preview-12-2025",
            AssistantPersonality.LIVE_MODEL_ID
        )

        val rawDiscovered = listOf(
            "gemini-4-argon",
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-2.5-flash-lite",
            "gemini-3.0-pro",
            "gemini-2.0-flash-preview",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
            "gemini-1.5-flash",
            "gemini-1.5-flash-8b"
        )
        val turnCandidates = GeminiModelResolver.selectTurnChatCandidates(
            rawCandidates = rawDiscovered,
            manualOverride = "",
            nowMs = 1_000_000L
        )
        assertEquals(GeminiModelResolver.MAX_CHAT_MODELS_PER_TURN, turnCandidates.size)
        assertEquals(3, turnCandidates.size)
        assertFalse(turnCandidates.contains("gemini-4-argon"))
        assertFalse(turnCandidates.contains("gemini-2.5-flash"))
        assertFalse(turnCandidates.contains("gemini-2.5-pro"))
        assertFalse(turnCandidates.contains("gemini-3.0-pro"))
        assertFalse(turnCandidates.contains("gemini-2.0-flash-preview"))
        assertTrue(turnCandidates.all { it.contains("flash") && !it.contains("pro") })
    }

    @Test
    fun modelResolver_parseQuotaErrorDistinguishesLimitZeroDailyRpdAndTransientRetryDelay() {
        val limitZero = GeminiModelResolver.parseQuotaError(
            httpCode = 429,
            rawBody = """{"error":{"message":"Quota exceeded: limit: 0 for free tier"}}"""
        )
        assertTrue(limitZero.isTierUnavailable)
        assertFalse(limitZero.isDailyQuotaExhausted)

        val dailyRpd = GeminiModelResolver.parseQuotaError(
            httpCode = 429,
            rawBody = """{"error":{"message":"GenerateRequestsPerDayPerProjectPerModel-FreeTier exceeded"}}"""
        )
        assertFalse(dailyRpd.isTierUnavailable)
        assertTrue(dailyRpd.isDailyQuotaExhausted)

        val transientWithDelay = GeminiModelResolver.parseQuotaError(
            httpCode = 429,
            retryAfterHeader = "22",
            rawBody = """{"error":{"message":"Rate limit exceeded"}}"""
        )
        assertFalse(transientWithDelay.isTierUnavailable)
        assertFalse(transientWithDelay.isDailyQuotaExhausted)
        assertEquals(22_000L, transientWithDelay.retryDelayMs)

        val transientHuge = GeminiModelResolver.parseQuotaError(
            httpCode = 429,
            rawBody = """{"retryDelay":"900s"}"""
        )
        assertEquals(ModelHealthAndQuotaTracker.MAX_TRANSIENT_429_COOLDOWN_MS, transientHuge.retryDelayMs)
        assertEquals(60_000L, transientHuge.retryDelayMs)
        assertEquals(30_000L, ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS)

        // TIER_UNAVAILABLE skips dead slot so subsequent turn selects healthy Flash models
        val now = 2_000_000L
        GeminiModelResolver.recordModelTierUnavailable(ModelLane.CHAT, "gemini-2.0-flash", "limit: 0", now)
        val afterSkip = GeminiModelResolver.selectTurnChatCandidates(
            rawCandidates = listOf("gemini-2.0-flash", "gemini-2.0-flash-lite", "gemini-1.5-flash"),
            nowMs = now + 1000L
        )
        assertFalse(afterSkip.contains("gemini-2.0-flash"))
        assertEquals(listOf("gemini-2.0-flash-lite", "gemini-1.5-flash"), afterSkip)
        assertEquals(
            ModelHealthStatus.TIER_UNAVAILABLE,
            ModelHealthAndQuotaTracker.getHealth(ModelLane.CHAT, "gemini-2.0-flash", now + 1000L).status
        )

        // When ListModels / candidates expose ONLY Flash models from DEAD_CHAT_REST_EXACT_IDS
        // (and/or a bad manual override), preserve discovered healthy Flash models (never fake argon).
        val soleFlash = GeminiModelResolver.selectTurnChatCandidates(
            rawCandidates = listOf("gemini-2.5-flash", "gemini-4-argon"),
            manualOverride = "bad-manual-override",
            nowMs = now + 1500L
        )
        assertEquals(listOf("bad-manual-override", "gemini-2.5-flash"), soleFlash)
        assertFalse(soleFlash.contains("gemini-4-argon"))

        // Manual retry clears ONLY transient COOLDOWN_429 for CHAT, preserving TIER_UNAVAILABLE & 404
        GeminiModelResolver.recordModelFailure(ModelLane.CHAT, "gemini-2.5-flash", 429, "Rate limit", nowMs = now + 2000L)
        GeminiModelResolver.recordModelFailure(ModelLane.CHAT, "bad-manual-override", 404, "Not found", nowMs = now + 2000L)
        GeminiModelResolver.markChatTransientCooldown(30_000L, nowMs = now + 2000L)
        GeminiModelResolver.clearTransientChatCooldownsForManualRetry(nowMs = now + 2500L)
        assertEquals(
            ModelHealthStatus.HEALTHY,
            ModelHealthAndQuotaTracker.getHealth(ModelLane.CHAT, "gemini-2.5-flash", now + 2500L).status
        )
        assertEquals(
            ModelHealthStatus.TIER_UNAVAILABLE,
            ModelHealthAndQuotaTracker.getHealth(ModelLane.CHAT, "gemini-2.0-flash", now + 2500L).status
        )
        assertEquals(
            ModelHealthStatus.UNAVAILABLE_404,
            ModelHealthAndQuotaTracker.getHealth(ModelLane.CHAT, "bad-manual-override", now + 2500L).status
        )
        assertFalse(GeminiModelResolver.isChatQuotaBlockedNow(now + 2500L))
    }

    @Test
    fun modelResolver_backgroundPauseAndKeyHotSwapClearAllCooldownsAndMaskTail() {
        val now = 5_000_000L
        assertFalse(GeminiModelResolver.isBackgroundLlmPaused(now))

        GeminiModelResolver.beginUserChatTurn()
        assertTrue(GeminiModelResolver.isBackgroundLlmPaused(now))
        GeminiModelResolver.endUserChatTurn()
        assertFalse(GeminiModelResolver.isBackgroundLlmPaused(now))

        GeminiModelResolver.markChatDailyQuotaExhausted(cooldownMs = 10L * 60_000L, nowMs = now)
        assertTrue(GeminiModelResolver.isChatQuotaBlockedNow(now + 1_000L))
        assertTrue(GeminiModelResolver.isBackgroundLlmPaused(now + 1_000L))
        assertTrue(GeminiModelResolver.resolveBackgroundModels(null, "AIzaSyDummyKey1234567890", nowMs = now + 1_000L).isEmpty())

        GeminiModelResolver.resetForNewApiKey(
            context = null,
            newApiKey = "AIzaSyBrandNewKey987654",
            pcPaired = false,
            nowMs = now + 2_000L
        )
        assertFalse(GeminiModelResolver.isChatQuotaBlockedNow(now + 2_500L))
        assertFalse(GeminiModelResolver.isBackgroundLlmPaused(now + 2_500L))
        assertEquals("...7654", GeminiModelResolver.getLastMaskedKeyTail())
        assertEquals(now + 2_000L, GeminiModelResolver.getLastCooldownsClearedAtMs())
        val snap = JarvisPipelineDiagnostics.lastTurnSnapshot.value
        assertEquals("...7654", snap.apiKeyMaskedTail)
        assertEquals("PHONE_ONLY", snap.apiKeySyncStatus)
        assertEquals(now + 2_000L, snap.cooldownsClearedAtMs)
    }

    @Test
    fun whiteLabelAndPhoneOnlyDefaults_passWithoutForbiddenTerms() {
        assertEquals("PHONE_ONLY", LastTurnPipelineSnapshot().apiKeySyncStatus)
        assertEquals("PHONE_ONLY", SkyDiagnosticsSnapshot().keySyncStatus)

        val rpdMsg = JarvisWhiteLabelFormatter.sanitizeUserFacingError(
            rawError = "GenerateRequestsPerDayPerProjectPerModel-FreeTier exceeded",
            httpStatus = 429
        )
        assertTrue(rpdMsg.contains("Daily free-tier API quota reached", ignoreCase = true))
        assertFalse(rpdMsg.contains("Gemini", ignoreCase = true))
        assertFalse(rpdMsg.contains("models/", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // PART 2: Zero-API Fast-Path, Mixed-Task Split, Dedup & YouTube Ad-Skip
    // -------------------------------------------------------------------------

    @Test
    fun fastPathRouter_handlesYouTubeHinglishPhoneticsQuestionGuardMixedTasksAndDedup() {
        // Phonetic + filler + duplicate-word cleanup
        val yt = LocalImperativeFastPathRouter.parse("Jarvis please YouTube pe play play Hani Singh ka gaana chalao")
        assertNotNull(yt)
        assertEquals(LocalFastPathAction.YOUTUBE_PLAY, yt!!.action)
        assertEquals("Honey Singh", yt.target)
        assertFalse(yt.hasRemainingHeavyTask)

        // Strict question guard sends queries to LLM instead of hijacking
        assertNull(LocalImperativeFastPathRouter.parse("Honey Singh ka naya gaana kaun sa hai?"))
        assertNull(LocalImperativeFastPathRouter.parse("YouTube kaise kaam karta hai"))
        assertNull(LocalImperativeFastPathRouter.parse("What is the weather today"))

        // PC commands stay routed to PC automation pipeline
        assertNull(LocalImperativeFastPathRouter.parse("PC pe YouTube pe Arijit chalao"))

        // Mixed-task split executes YouTube now and reports heavy step separately
        val mixed = LocalImperativeFastPathRouter.parse(
            "YouTube pe Arijit Singh chalao aur phir mera coding assignment debug karo"
        )
        assertNotNull(mixed)
        assertEquals(LocalFastPathAction.YOUTUBE_PLAY, mixed!!.action)
        assertEquals("Arijit Singh", mixed.target)
        assertTrue(mixed.hasRemainingHeavyTask)
        assertTrue(mixed.remainingHeavyTask.contains("coding assignment"))

        // App launch & device controls
        val openWa = LocalImperativeFastPathRouter.parse("WhatsApp kholo")
        assertEquals(LocalFastPathAction.OPEN_APP, openWa?.action)
        assertEquals("whatsapp", openWa?.target)

        val skipAd = LocalImperativeFastPathRouter.parse("add skip karo")
        assertEquals(LocalFastPathAction.YOUTUBE_CONTROL, skipAd?.action)
        assertEquals("skip_ad", skipAd?.controlAction)

        // ~3.5s anti-double-launch dedup guard
        assertTrue(LocalImperativeFastPathRouter.shouldAllowDispatch("yt_play:honey singh", nowMs = 10_000L))
        assertFalse(LocalImperativeFastPathRouter.shouldAllowDispatch("yt_play:honey singh", nowMs = 12_000L))
        assertTrue(LocalImperativeFastPathRouter.shouldAllowDispatch("yt_play:honey singh", nowMs = 14_000L))
    }

    @Test
    fun youTubeAdSkip_matchesViewIdsAndHindiSkipWhileRejectingCountdownsAndCtas() {
        assertTrue(YouTubeSmartResolver.isSkipAdViewId("com.google.android.youtube:id/skip_ad_button"))
        assertTrue(YouTubeSmartResolver.isSkipAdViewId("com.google.android.youtube:id/modern_skip_ad_text"))
        assertFalse(YouTubeSmartResolver.isSkipAdViewId("com.google.android.youtube:id/subscribe_button"))
        assertTrue(YouTubeSmartResolver.isValidAdSkipLabel("स्किप"))
        assertTrue(YouTubeSmartResolver.isValidAdSkipLabel("Skip ad"))

        val activeSkipById = YouTubeSmartController.AdSkipNodeView(
            viewId = "com.google.android.youtube:id/skip_ad_button_container",
            text = "",
            left = 800, top = 600, right = 1040, bottom = 690
        )
        assertEquals(
            YouTubeSmartController.AdSkipEvaluation.TAP_SKIP,
            YouTubeSmartController.evaluateAdSkipCandidate(activeSkipById)
        )

        val countdownNode = YouTubeSmartController.AdSkipNodeView(
            viewId = "com.google.android.youtube:id/skip_ad_button_text",
            text = "Skip in 4s",
            left = 800, top = 600, right = 1040, bottom = 690
        )
        assertEquals(
            YouTubeSmartController.AdSkipEvaluation.COUNTDOWN_ACTIVE,
            YouTubeSmartController.evaluateAdSkipCandidate(countdownNode)
        )

        val ctaNode = YouTubeSmartController.AdSkipNodeView(
            viewId = "com.google.android.youtube:id/skip_ad_button_container",
            text = "Visit advertiser",
            left = 100, top = 600, right = 400, bottom = 690
        )
        assertEquals(
            YouTubeSmartController.AdSkipEvaluation.REJECTED,
            YouTubeSmartController.evaluateAdSkipCandidate(ctaNode)
        )

        assertEquals(6_000L, YouTubeSmartController.A11Y_SEARCH_POLL_TIMEOUT_MS)
        assertEquals(1_500L, YouTubeSmartController.AUTO_AD_SKIP_GESTURE_FALLBACK_COOLDOWN_MS)
    }

    // -------------------------------------------------------------------------
    // PART 3: OCR Deadlock Protection & High-Risk Fail-Closed Firewall
    // -------------------------------------------------------------------------

    @Test
    fun privacyShieldFirewall_enforcesTimeoutConstantsWatchdogAndHighRiskFailClosed() {
        assertEquals(450L, PrivacyShieldFirewall.PRE_SEND_PRIVACY_LATCH_TIMEOUT_MS)
        assertEquals(2_000L, PrivacyShieldFirewall.OCR_STALE_INFLIGHT_WATCHDOG_MS)
        assertEquals(960, PrivacyShieldFirewall.OCR_MAX_DOWNSCALE_DIM)

        val bankBlocked = PrivacyShieldFirewall.checkPreCaptureAllowed(packageName = "com.phonepe.app")
        assertEquals(PrivacyShieldAction.BLOCK_PRE_CAPTURE, bankBlocked.action)

        val secureBlocked = PrivacyShieldFirewall.checkPreCaptureAllowed(isFlagSecureWindow = true)
        assertEquals(PrivacyShieldAction.BLOCK_PRE_CAPTURE, secureBlocked.action)

        val cleanAllowed = PrivacyShieldFirewall.checkPreCaptureAllowed(packageName = "com.google.android.youtube")
        assertEquals(PrivacyShieldAction.ALLOW, cleanAllowed.action)

        // Single-flight stale watchdog resets stuck flag cleanly
        PrivacyShieldFirewall.simulateStuckOcrInFlightForTesting(startedAtMs = 1_000L)
        assertTrue(PrivacyShieldFirewall.isOcrInFlightForTesting())
        PrivacyShieldFirewall.resetForTesting()
        assertFalse(PrivacyShieldFirewall.isOcrInFlightForTesting())
    }

    // -------------------------------------------------------------------------
    // PART 4: Grounded Tool Truth Contract & Rupam Khan Creator Identity Lock
    // -------------------------------------------------------------------------

    @Test
    fun groundedToolResult_tagsNonSuccessOutcomesWithHardFactGuard() {
        val okJson = GroundedToolResult.wrapToolJsonIfNeeded(
            "search_youtube",
            JSONObject().put("ok", true).put("message", "Played song.")
        )
        assertTrue(okJson.getBoolean("ok"))
        assertEquals(ToolExecutionStatus.VERIFIED_SUCCESS.wireValue, okJson.getString("status"))
        assertFalse(okJson.optBoolean("hardFactGuard", false))

        val needsTap = GroundedToolResult.wrapToolJsonIfNeeded(
            "search_youtube",
            JSONObject().put("ok", false).put("error", "NEEDS_USER_TAP").put("message", "Opened search.")
        )
        assertFalse(needsTap.getBoolean("ok"))
        assertEquals(ToolExecutionStatus.NEEDS_USER_TAP.wireValue, needsTap.getString("status"))
        assertTrue(needsTap.getBoolean("hardFactGuard"))
        assertTrue(needsTap.getString("message").contains(GroundedToolResult.HARD_FACT_GUARD_TAG))

        val quotaBlocked = GroundedToolResult.wrapToolJsonIfNeeded(
            "android_autonomous_goal",
            JSONObject().put("ok", false).put("status", "QUOTA_BLOCKED").put("message", "Quota reached.")
        )
        assertFalse(quotaBlocked.getBoolean("ok"))
        assertEquals("QUOTA_BLOCKED", quotaBlocked.getString("status"))
        assertTrue(quotaBlocked.getString("message").contains(GroundedToolResult.HARD_FACT_GUARD_TAG))
    }

    @Test
    fun systemInstruction_containsGroundedTruthContractAndRupamKhanIdentityLock() {
        val chatPrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.HINGLISH,
            userName = "",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = false
        )
        val livePrompt = AssistantPersonality.buildSystemInstruction(
            language = AssistantLanguage.ENGLISH,
            userName = "",
            userHonorific = "Sir",
            assistantName = "JARVIS",
            memories = emptyList(),
            guides = emptyList(),
            isLiveVoice = true
        )
        for (prompt in listOf(chatPrompt, livePrompt)) {
            assertTrue(prompt.contains("[GROUNDED_TOOL_TRUTH_CONTRACT]"))
            assertTrue(prompt.contains(GroundedToolResult.HARD_FACT_GUARD_TAG))
            assertTrue(prompt.contains("[CREATOR_IDENTITY_LOCK]"))
            assertTrue(prompt.contains("Rupam Khan"))
        }
    }

    // -------------------------------------------------------------------------
    // PART 5: Audio Buffer Cushion & Anti-Repetition Failure Whisper Hygiene
    // -------------------------------------------------------------------------

    @Test
    fun audioBufferAndAntiRepetitionHygiene_matchProductionLocks() {
        assertEquals(24_000 * 2 * 160 / 1000, NativeAudioEngine.HARDWARE_BUFFER_MIN_BYTES)
        assertEquals(180L, NativeAudioEngine.POST_SPEECH_ECHO_LOCKOUT_MS)
        assertEquals(120L, NativeAudioEngine.HARDWARE_AEC_ECHO_LOCKOUT_MS)
        assertEquals(5, AssistantPersonality.MAX_MEMORY_RECALL_ITEMS)
        assertEquals(1450, AssistantPersonality.MAX_SYSTEM_PROMPT_TOKENS)

        // Volatile failures never enter the ledger
        AntiRepetitionLedger.observeAssistantTurn("Abhi ad skip nahi ho raha hai, phir try karo.")
        AntiRepetitionLedger.observeAssistantTurn("HTTP 429 rate limit hit, try again in a moment.")
        AntiRepetitionLedger.observeAssistantTurn("[HARD_FACT_DO_NOT_HALLUCINATE] YouTube open nahi ho saka.")
        assertTrue(AntiRepetitionLedger.snapshot().recentOpeners.isEmpty())

        // Healthy conversational turn is recorded normally
        AntiRepetitionLedger.observeAssistantTurn("Chal badhiya lag raha hai aaj ka plan.")
        assertEquals(1, AntiRepetitionLedger.snapshot().recentOpeners.size)

        // Clear helper never throws and leaves healthy history intact
        AntiRepetitionLedger.clearVolatileFailureWhispers()
        assertEquals(1, AntiRepetitionLedger.snapshot().recentOpeners.size)

        // LeanToolRouter keeps tool declarations compact on normal chat while preserving all 114+ capabilities
        val fullDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            webSearchEnabled = true
        )
        val routedDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            webSearchEnabled = true,
            queryHint = "YouTube pe song play karo",
            compactRouting = true
        )
        assertTrue(routedDecls.length() in 1..fullDecls.length())
    }

    // -------------------------------------------------------------------------
    // Source-Level Architectural Wiring Guards
    // -------------------------------------------------------------------------

    @Test
    fun sourceWiringGuards_confirmNoRePrependAndLiveVoiceChatParity() {
        val chatClient = readSource("android/app/src/main/java/com/jarvis/assistant/voice/GeminiChatClient.kt")
        assertTrue(chatClient.contains("resolveChatModelsForTurn"))
        assertTrue(chatClient.contains("beginUserChatTurn"))
        assertTrue(chatClient.contains("endUserChatTurn"))
        assertTrue(chatClient.contains("parseQuotaError"))
        assertFalse("full re-prepend bug must remain removed", chatClient.contains("modelQueue.addFirst("))

        val liveClient = readSource("android/app/src/main/java/com/jarvis/assistant/voice/GeminiLiveClient.kt")
        assertTrue(liveClient.contains("fun resetForNewApiKey()"))
        assertTrue(liveClient.contains("onSessionResumedCallback"))
        assertTrue(liveClient.contains("wrapToolJsonIfNeeded"))

        val vm = readSource("android/app/src/main/java/com/jarvis/assistant/ui/JarvisMainViewModel.kt")
        assertTrue(vm.contains("LocalImperativeFastPathRouter.parse("))
        assertTrue(vm.contains("liveClient.resetForNewApiKey()"))
        assertTrue(vm.contains("GeminiModelResolver.resetForNewApiKey("))
        assertTrue(vm.contains("JarvisScreenShareService.isRunning()"))
        assertTrue(vm.contains("AntiRepetitionLedger.clearVolatileFailureWhispers()"))
        assertTrue(vm.contains("YouTubeSmartController.clearLastLaunchedState()"))

        val yt = readSource("android/app/src/main/java/com/jarvis/assistant/youtube/YouTubeSmartController.kt")
        assertTrue(yt.contains("NEEDS_USER_TAP"))
        assertTrue(yt.contains("dispatchTapGesture"))

        val privacy = readSource("android/app/src/main/java/com/jarvis/assistant/privacy/PrivacyShieldFirewall.kt")
        assertFalse("Never recycle OCR bitmap inside finally", privacy.contains("ocrBitmap.recycle()"))
        assertTrue(privacy.contains("prepareSafeOcrBitmapCopy"))
    }

    @Test
    fun fastPath_expandedCommandsAndStrictCommGuard() {
        // Exact user screenshot command with duplicate YouTube + "per" + phonetic artist
        val ytUser = LocalImperativeFastPathRouter.parse("YouTube YouTube per Hani Singh ka millionaire gana laga do")
        assertNotNull(ytUser)
        assertEquals(LocalFastPathAction.YOUTUBE_PLAY, ytUser!!.action)
        assertEquals("Honey Singh millionaire", ytUser.target)

        // Strict conversational / question / past-tense guards MUST reject calls & messages
        assertNull(LocalImperativeFastPathRouter.parse("Rahul ko call karna chahiye kya"))
        assertNull(LocalImperativeFastPathRouter.parse("Papa ka call aaya tha"))
        assertNull(LocalImperativeFastPathRouter.parse("kya Rahul ko message bheju"))
        assertNull(LocalImperativeFastPathRouter.parse("Should I call Mom yesterday"))

        // Explicit imperative commands MUST execute locally
        val callMom = LocalImperativeFastPathRouter.parse("Call Mom")
        assertEquals(LocalFastPathAction.PHONE_CALL, callMom?.action)
        assertEquals("Mom", callMom?.target)

        val waMsg = LocalImperativeFastPathRouter.parse("WhatsApp pe Rahul ko hi bhejo")
        assertEquals(LocalFastPathAction.SEND_MESSAGE, waMsg?.action)
        assertEquals("whatsapp", waMsg?.platform)
        assertEquals("Rahul", waMsg?.target)
        assertEquals("hi", waMsg?.messageBody)

        val alarm = LocalImperativeFastPathRouter.parse("7:30 am alarm lagao")
        assertEquals(LocalFastPathAction.SET_ALARM, alarm?.action)
        assertEquals(7, alarm?.alarmHour)
        assertEquals(30, alarm?.alarmMinute)

        val timer = LocalImperativeFastPathRouter.parse("5 minute ka timer set karo")
        assertEquals(LocalFastPathAction.SET_TIMER, timer?.action)
        assertEquals(300, timer?.numericValue)

        val vol = LocalImperativeFastPathRouter.parse("volume 40% karo")
        assertEquals(LocalFastPathAction.DEVICE_CONTROL, vol?.action)
        assertEquals("volume_set", vol?.controlAction)
        assertEquals(40, vol?.numericValue)

        val ytMusic = LocalImperativeFastPathRouter.parse("YouTube Music kholo")
        assertEquals(LocalFastPathAction.OPEN_APP, ytMusic?.action)
        assertEquals("youtube music", ytMusic?.target)

        val closeYt = LocalImperativeFastPathRouter.parse("close YouTube")
        assertEquals(LocalFastPathAction.CLOSE_APP, closeYt?.action)
        assertEquals("youtube", closeYt?.target)
    }

    @Test
    fun youTubeOnlyAdSkipAndShortsFilter_locksEnforced() {
        // Auto-trigger ad-skip labels must be explicit ad wording (never bare "Skip")
        assertFalse(YouTubeSmartResolver.isExplicitAdSkipLabel("Skip"))
        assertFalse(YouTubeSmartResolver.isExplicitAdSkipLabel("स्किप"))
        assertFalse(YouTubeSmartResolver.isExplicitAdSkipLabel("Skip trial"))
        assertTrue(YouTubeSmartResolver.isExplicitAdSkipLabel("Skip Ad"))
        assertTrue(YouTubeSmartResolver.isExplicitAdSkipLabel("Skip Ads"))
        assertTrue(YouTubeSmartResolver.isExplicitAdSkipLabel("विज्ञापन छोड़ें"))
        assertTrue(YouTubeSmartResolver.isExplicitAdSkipLabel("বিজ্ঞাপন এড়িয়ে যান"))

        // Shorts filtering rejects Shorts shelves/lockups/reels unless query explicitly asks for Shorts
        assertEquals(
            YouTubeSmartController.YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Honey Singh Millionaire #shorts viral clip",
                viewId = "com.google.android.youtube:id/shorts_lockup",
                boundsTop = 400,
                screenHeight = 2400,
                query = "Honey Singh millionaire",
                previousTitle = "",
                allowReplay = true
            )
        )
        assertEquals(
            YouTubeSmartController.YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Honey Singh Millionaire reel clip",
                viewId = "com.google.android.youtube:id/reel_item",
                boundsTop = 400,
                screenHeight = 2400,
                query = "Honey Singh millionaire",
                previousTitle = "",
                allowReplay = true
            )
        )
        assertEquals(
            YouTubeSmartController.YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Honey Singh Millionaire funny shorts",
                viewId = "com.google.android.youtube:id/shorts_lockup",
                boundsTop = 400,
                screenHeight = 2400,
                query = "Honey Singh shorts",
                previousTitle = "",
                allowReplay = true
            )
        )

        // Source locks: strictly YouTube-only auto-ad-skip & updated UI copy
        val ytCtrl = readSource("android/app/src/main/java/com/jarvis/assistant/youtube/YouTubeSmartController.kt")
        assertTrue(ytCtrl.contains("if (packageName != YouTubeSmartResolver.PKG_YOUTUBE) return false"))
        assertTrue(ytCtrl.contains("isExplicitAdSkipLabel(view.label)"))
        assertTrue(ytCtrl.contains("verifyDisappearedAfterMs = 0L"))

        val a11ySvc = readSource("android/app/src/main/java/com/jarvis/assistant/JarvisAccessibilityService.java")
        assertTrue(a11ySvc.contains("if (\"com.google.android.youtube\".equals(evtPkg))"))

        val vaultUi = readSource("android/app/src/main/java/com/jarvis/assistant/ui/sheets/DeveloperVaultSheet.kt")
        assertFalse(vaultUi.contains("YouTube/Chrome/Brave"))
        assertTrue(vaultUi.contains("YouTube app only"))
    }

    @Test
    fun pcOfflineGroundedContract_tagsHardFactGuardAndMatchesChatRouting() {
        val offline = GroundedToolResult.wrapToolJsonIfNeeded(
            "sky_youtube",
            JSONObject().put("ok", false).put("error", "PC_TUNNEL_UNAVAILABLE").put("message", "PC se tunnel connect nahi hai.")
        )
        assertFalse(offline.getBoolean("ok"))
        assertEquals(ToolExecutionStatus.PC_OFFLINE.wireValue, offline.getString("status"))
        assertTrue(offline.getBoolean("hardFactGuard"))
        assertTrue(offline.getString("message").contains(GroundedToolResult.HARD_FACT_GUARD_TAG))

        val explicitOffline = GroundedToolResult.wrapToolJsonIfNeeded(
            "pc_automation_goal",
            JSONObject().put("ok", false).put("status", "PC_OFFLINE").put("message", "PC offline.")
        )
        assertEquals(ToolExecutionStatus.PC_OFFLINE.wireValue, explicitOffline.getString("status"))
        assertTrue(explicitOffline.getString("message").contains(GroundedToolResult.HARD_FACT_GUARD_TAG))

        val vm = readSource("android/app/src/main/java/com/jarvis/assistant/ui/JarvisMainViewModel.kt")
        assertTrue(vm.contains("chat_direct_pc_offline"))
        assertTrue(vm.contains("isConnectedNow()"))
    }

    private fun readSource(relativeFromRepoRoot: String): String {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("../$relativeFromRepoRoot"),
            File("../../$relativeFromRepoRoot"),
            File("../../../$relativeFromRepoRoot")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate source file: $relativeFromRepoRoot (cwd=${File(".").absolutePath})")
        return file.readText()
    }
}
