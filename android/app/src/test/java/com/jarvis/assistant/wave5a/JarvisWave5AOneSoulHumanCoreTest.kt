package com.jarvis.assistant.wave5a

import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolutionOutcome
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.pcautomation.PcCapabilityRegistry
import com.jarvis.assistant.pcautomation.ThreeTierPcSafetyGuard
import com.jarvis.assistant.voice.AdaptiveBargeInAction
import com.jarvis.assistant.voice.AdaptiveBargeInDetector
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.HumanSpokenErrorFormatter
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import com.jarvis.assistant.voice.MonotonicFrameDrainTracker
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM Wave 5A regression tests locking Safety Laws 5 & 6, Anti-Spam follow-up protection,
 * LiveTranscriptSanitizer Unicode/phantom guards, cache-friendly append-only Dynamic Tool Router,
 * Wake-Word fresh-deferred handoff, ACTION_STOP sessionToken, AdaptiveBargeInDetector,
 * epoch-guarded AudioTrack flush/drain, Model-Safe Gemini Live setup, and Unified Human Persona.
 */
class JarvisWave5AOneSoulHumanCoreTest {

    @Test
    fun `Law 6 word-boundary negation overrides confirmation without substring false positives`() {
        // Substrings inside normal words MUST NOT falsely reject
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("haan note bhej do"))
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("yes notify him"))
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("haan format kar do"))
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("haan broadband bill check karo"))
        assertFalse(HumanSpokenErrorFormatter.isNegativeVoiceConfirmation("haan note bhej do"))
        assertFalse(HumanSpokenErrorFormatter.isNegativeVoiceConfirmation("haan format kar do"))

        // Mixed negated phrases across EN / HI / Hinglish / BN MUST always reject
        val negatedSamples = listOf(
            "haan mat bhejo",
            "okay no cancel",
            "yes don't send",
            "theek hai ruko",
            "ha pathio na",
            "ok मत भेजो",
            "yes नहीं",
            "ha না",
            "ha করো না",
            "ha পাঠিও না",
            "haan band karo",
            "ok rehne do"
        )
        for (sample in negatedSamples) {
            assertTrue("Expected NEGATIVE for '$sample'", HumanSpokenErrorFormatter.isNegativeVoiceConfirmation(sample))
            assertFalse("Expected NOT affirmative for '$sample'", HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation(sample))
        }

        // ThreeTierPcSafetyGuard honors negation-first check
        val spec = PcCapabilityRegistry.allCapabilities.first {
            it.riskTier == com.jarvis.assistant.pcautomation.PcRiskTier.TIER_B_VOICE_CONFIRM
        }
        ThreeTierPcSafetyGuard.clearForTesting()
        ThreeTierPcSafetyGuard.evaluate(spec, mapOf("target" to "file.txt"))
        assertNull(ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken("haan mat bhejo"))
        assertNull(ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken("yes don't send"))
        assertNotNull(ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken("haan format kar do"))
        ThreeTierPcSafetyGuard.clearForTesting()
    }

    @Test
    fun `Law 5 ContactResolver rejects loose short substring matches and disambiguates ties`() {
        val contacts = listOf(
            ContactRecord(id = "c1", name = "Ramesh Verma", phone = "+919800000001"),
            ContactRecord(id = "c2", name = "Ram Kumar", phone = "+919800000002"),
            ContactRecord(id = "c3", name = "Ram Das", phone = "+919800000003")
        )
        val ramHits = ContactResolver.resolve("ram", contacts, emptyList())
        assertFalse("Loose substring must never match Ramesh", ramHits.any { it.contact.name == "Ramesh Verma" })
        assertTrue(ContactResolver.resolveWithDisambiguation("ram", contacts, emptyList()) is ContactResolutionOutcome.Ambiguous)

        val unique = ContactResolver.resolveWithDisambiguation("Ram Kumar", contacts, emptyList())
        assertTrue(unique is ContactResolutionOutcome.Unique)
        assertEquals("Ram Kumar", (unique as ContactResolutionOutcome.Unique).match.contact.name)
    }

    @Test
    fun `Auto-Reply script match never forces away-intro spam on follow-up or danda punctuation`() {
        val cfg = UserPersonalizationConfig(userName = "Rupam", userHonorific = "Sir", assistantName = "JARVIS")
        val reply = CallerIntelligencePipeline.enforceScriptMatchedChatReply(
            rawReply = "Bujhechi, note kore rakhlam।",
            lang = "benglish",
            senderName = "Bristi",
            config = cfg,
            skipIntro = true,
            alreadyInformedAway = true
        )
        assertFalse("Follow-up must not repeat away intro", JarvisNotificationListenerService.looksLikeFullAwayIntroReply(reply))
        assertTrue(reply.contains("note kore rakhlam", ignoreCase = true))

        val convA = JarvisNotificationListenerService.buildCanonicalConversationKey("com.whatsapp", "Bristi (3 messages)")
        val convB = JarvisNotificationListenerService.buildCanonicalConversationKey("com.whatsapp", "bristi")
        assertEquals(convA, convB)
    }

    @Test
    fun `Dynamic Tool Router retains Auto-Reply SQLite tools in Live Voice and catches multilingual queries`() {
        val liveTools = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            isLiveVoice = true,
            compactRouting = true
        )
        val liveNames = (0 until liveTools.length()).map { liveTools.getJSONObject(it).getString("name") }.toSet()
        assertTrue(liveNames.contains("get_autoreply_activity_report"))
        assertTrue(liveNames.contains("mark_autoreply_briefed"))
        assertTrue(liveNames.contains("get_jarvis_self_status"))

        val chatTools = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            queryHint = "kisko reply kiya aur kisne bheja?",
            isLiveVoice = false,
            compactRouting = true
        )
        val chatNames = (0 until chatTools.length()).map { chatTools.getJSONObject(it).getString("name") }.toSet()
        assertTrue(chatNames.contains("get_autoreply_activity_report"))
    }

    @Test
    fun `Cache-friendly Dynamic Tool Router is byte-identical on same domain and append-only on domain shift`() {
        val sessionKey = "wave5a_router_test"
        AssistantPersonality.resetChatToolRouterSession(sessionKey)
        try {
            // Turn 1: PC files
            val turn1 = AssistantPersonality.buildFunctionDeclarations(
                hardwareToolsEnabled = true,
                memoryEnabled = true,
                queryHint = "Check my PC downloads folder files",
                isLiveVoice = false,
                compactRouting = true,
                sessionRouterKey = sessionKey
            )
            val turn1Names = (0 until turn1.length()).map { turn1.getJSONObject(it).getString("name") }
            assertTrue(turn1.length() in 6..14)
            assertEquals("perform_web_search", turn1Names.first())
            assertTrue(turn1Names.contains("pc_automation_goal"))

            // Turn 2: Same domain follow-up -> byte-identical array
            val turn2 = AssistantPersonality.buildFunctionDeclarations(
                hardwareToolsEnabled = true,
                memoryEnabled = true,
                queryHint = "also list files in PC desktop folder",
                isLiveVoice = false,
                compactRouting = true,
                sessionRouterKey = sessionKey
            )
            assertEquals(turn1.toString(), turn2.toString())

            // Turn 3: Shift to WhatsApp send -> strictly append-only (turn1 is exact prefix)
            val turn3 = AssistantPersonality.buildFunctionDeclarations(
                hardwareToolsEnabled = true,
                memoryEnabled = true,
                queryHint = "isko WhatsApp pe bhej do",
                isLiveVoice = false,
                compactRouting = true,
                sessionRouterKey = sessionKey
            )
            val turn3Names = (0 until turn3.length()).map { turn3.getJSONObject(it).getString("name") }
            assertEquals(turn1Names, turn3Names.take(turn1Names.size))
            assertTrue(turn3Names.contains("send_message"))

            // Reset on new chat starts fresh on alarm/device domain
            AssistantPersonality.resetChatToolRouterSession(sessionKey)
            val newChatAlarm = AssistantPersonality.buildFunctionDeclarations(
                hardwareToolsEnabled = true,
                memoryEnabled = true,
                queryHint = "set alarm for 7 am and turn on wifi",
                isLiveVoice = false,
                compactRouting = true,
                sessionRouterKey = sessionKey
            )
            val alarmNames = (0 until newChatAlarm.length()).map { newChatAlarm.getJSONObject(it).getString("name") }
            assertTrue(alarmNames.contains("set_alarm_or_timer"))
            assertFalse(alarmNames.contains("send_message"))
        } finally {
            AssistantPersonality.resetChatToolRouterSession(sessionKey)
        }
    }

    @Test
    fun `LiveTranscriptSanitizer rejects stray scripts, Vietnamese ext, phantom captions while keeping real speech`() {
        // Rejected foreign scripts & Vietnamese Latin Extended Additional (U+1E00..U+1EFF)
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("Привет мир"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("시청해 주셔서 감사합니다"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("مرحبا بالعالم"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("cảm ơn bạn đã xem"))
        assertEquals("", LiveTranscriptSanitizer.sanitizeStreamingChunk("[Music]", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitizeStreamingChunk("(applause)", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitizeStreamingChunk("♪ ♫", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitizeStreamingChunk("Thank you for watching", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitize("Thank you for watching.", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitize("uh", isUserInput = true).cleanText)
        assertEquals("", LiveTranscriptSanitizer.sanitize("music", isUserInput = true).cleanText)

        // Preserved real speech, standalone "Thank you", conjuncts with ZWJ/ZWNJ, emojis, NBSP, ₹, °C
        assertEquals("Thank you", LiveTranscriptSanitizer.sanitize("Thank you", isUserInput = true).cleanText)
        assertEquals("র\u200D্যাব", LiveTranscriptSanitizer.sanitize("র\u200D্যাব", isUserInput = true).cleanText)
        assertEquals("कम्\u200Cप्यूटर", LiveTranscriptSanitizer.sanitize("कम्\u200Cप्यूटर", isUserInput = true).cleanText)
        assertEquals("Nice! 😀", LiveTranscriptSanitizer.sanitize("Nice! 😀", isUserInput = true).cleanText)
        assertEquals("don\u2019t stop", LiveTranscriptSanitizer.sanitize("don\u2019t\u00A0stop", isUserInput = true).cleanText)
        assertEquals("₹500 32°C", LiveTranscriptSanitizer.sanitize("₹500 32°C", isUserInput = true).cleanText)

        // Streaming chunk MUST NOT drop valid short lead word "Ja"
        assertEquals("Ja", LiveTranscriptSanitizer.sanitizeStreamingChunk("Ja", isUserInput = true).cleanText)
        assertEquals(" raha hoon", LiveTranscriptSanitizer.sanitizeStreamingChunk(" raha hoon", isUserInput = true).cleanText)
        assertEquals("Kothay achis?", LiveTranscriptSanitizer.sanitize("Kothay achis?", isUserInput = true).cleanText)
        assertEquals("Phone utha", LiveTranscriptSanitizer.sanitize("Phone utha", isUserInput = true).cleanText)
        assertEquals("Volume kam karo", LiveTranscriptSanitizer.sanitize("Volume kam karo", isUserInput = true).cleanText)
        assertEquals("Haan", LiveTranscriptSanitizer.sanitize("Haan", isUserInput = true).cleanText)
        assertEquals("Na lagbe na", LiveTranscriptSanitizer.sanitize("Na lagbe na", isUserInput = true).cleanText)
    }

    @Test
    fun `Wake-word fresh deferred barrier, ACTION_STOP sessionToken, Barge-In 180ms, and Epoch-guarded drain`() = runBlocking {
        // 1. Fresh per-handoff CompletableDeferred works across 2 consecutive handoffs
        ProactiveFollowUpMicController.clearForTesting()
        val releaseCalls = AtomicInteger(0)
        ProactiveFollowUpMicController.setWakeWordArbiterHooks(
            onReleaseWakeWord = null,
            onRearmWakeWord = null,
            onReleaseWakeWordAsync = { onReleased ->
                releaseCalls.incrementAndGet()
                Thread {
                    Thread.sleep(25L)
                    onReleased()
                }.start()
            }
        )
        assertTrue(ProactiveFollowUpMicController.releaseWakeWordAndAwait(timeoutMs = 500L, settleDelayMs = 10L))
        assertTrue(ProactiveFollowUpMicController.releaseWakeWordAndAwait(timeoutMs = 500L, settleDelayMs = 10L))
        assertEquals(2, releaseCalls.get())
        ProactiveFollowUpMicController.clearForTesting()

        // 2. ACTION_STOP monotonic sessionToken ignores stale internal stops, honors explicit stops
        JarvisVoiceService.resetSessionTokensForTesting()
        val t1 = JarvisVoiceService.beginStandbySession()
        val t2 = JarvisVoiceService.beginStandbySession()
        assertTrue(JarvisVoiceService.shouldIgnoreStopIntent(t1, false))
        assertFalse(JarvisVoiceService.shouldIgnoreStopIntent(t2, false))
        assertFalse(JarvisVoiceService.shouldIgnoreStopIntent(t1, true))
        assertFalse(JarvisVoiceService.shouldIgnoreStopIntent(-1L, false))
        JarvisVoiceService.resetSessionTokensForTesting()

        JarvisLiveForegroundService.resetSessionTokensForTesting()
        val lt1 = JarvisLiveForegroundService.beginSessionToken()
        val lt2 = JarvisLiveForegroundService.beginSessionToken()
        assertTrue(JarvisLiveForegroundService.shouldIgnoreStopIntent(lt1, false))
        assertFalse(JarvisLiveForegroundService.shouldIgnoreStopIntent(lt2, false))
        assertFalse(JarvisLiveForegroundService.shouldIgnoreStopIntent(lt1, true))
        JarvisLiveForegroundService.resetSessionTokensForTesting()

        // 3. AdaptiveBargeInDetector raised to 180ms–220ms
        assertTrue(AdaptiveBargeInDetector.BARGE_IN_MIN_SUSTAINED_SPEECH_MS in 180L..220L)
        val detector = AdaptiveBargeInDetector()
        val transient = detector.onCaptureFrame(
            rms = 0.25f,
            spectralFlatness = 0.15f,
            frameDurationMs = 40L,
            aiSpeaking = true,
            isHeadsetConnected = true,
            inPostSpeechEchoLockout = false,
            nowMs = 100L
        )
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, transient.action)

        // 4. Epoch-guarded AudioTrack flush drops stale chunk, resets frames to 0, resumes play(), and uses +250ms drain ceiling
        val guard = NativeAudioEngine.Companion.PlaybackEpochGuard()
        val staleEpoch = guard.currentEpoch()
        val nextEpoch = guard.advanceOnInterrupt()
        assertFalse(guard.isCurrent(staleEpoch))
        assertTrue(guard.isCurrent(nextEpoch))
        assertTrue(guard.shouldResumePlay(playState = 2, playingStateConstant = 3)) // PAUSED -> play()
        assertFalse(guard.shouldResumePlay(playState = 3, playingStateConstant = 3)) // PLAYING

        val tracker = MonotonicFrameDrainTracker(sampleRateHz = 24_000, bytesPerFrame = 2, channelCount = 1)
        tracker.resetForNewUtterance(0, nowMs = 1_000L)
        tracker.onFramesWritten(9_600, nowMs = 1_000L) // 4800 frames = 200ms @ 24kHz mono PCM16
        assertEquals(4_800L, tracker.currentWrittenFrames())
        assertFalse(tracker.isDrainComplete(ringBufferedBytes = 0, turnComplete = true, rawHeadPosition = 0, nowMs = 1_440L))
        assertTrue(tracker.isDrainComplete(ringBufferedBytes = 0, turnComplete = true, rawHeadPosition = 0, nowMs = 1_450L)) // 200ms + 250ms ceiling
        tracker.resetForNewUtterance(0, nowMs = 2_000L)
        assertEquals(0L, tracker.currentWrittenFrames())
        assertEquals(500L, NativeAudioEngine.BT_SETTLE_AFTER_CONFIRM_MS)
    }

    @Test
    fun `Notification automated filter blocks shortcodes and OTPs without blocking human chats mentioning money or shopping`() {
        assertTrue(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("AD-HDFCBK", "Rs 500 debited from your a/c XX1234"))
        assertTrue(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("VM-IRCTC", "Your booking confirmed for train 12301"))
        assertTrue(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("Alerts", "Your OTP is 482910. Do not share."))
        assertTrue(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("no-reply@shop.in", "Your order is out for delivery"))

        // Normal 1-on-1 human WhatsApp message mentioning money or Flipkart link MUST pass
        assertFalse(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("Rahul", "Bhai ₹500 bhej de na"))
        assertFalse(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("Bristi", "Ei Flipkart link ta dekhe bol kemon"))
        assertFalse(JarvisNotificationListenerService.isAutomatedOrTransactionalNotification("Mom", "Order track korlam, kal asbe"))
    }

    @Test
    fun `GeminiLive setup payload is model-safe with conservative VAD, spotlight schema, and respectful openers`() {
        val live1Setup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Be concise.",
            modelId = "gemini-live-1",
            enableAffectiveDialog = true
        ).getJSONObject("setup")
        assertFalse(live1Setup.getJSONObject("generationConfig").has("enableAffectiveDialog"))
        assertFalse(live1Setup.getJSONObject("generationConfig").has("thinkingConfig"))
        val vad = live1Setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_LOW", vad.getString("startOfSpeechSensitivity"))
        assertEquals("END_SENSITIVITY_LOW", vad.getString("endOfSpeechSensitivity"))
        assertEquals(300, vad.getInt("prefixPaddingMs"))
        assertEquals(1100, vad.getInt("silenceDurationMs"))

        val g25Setup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Be concise.",
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            enableAffectiveDialog = true,
            enableMinimalThinking = true
        ).getJSONObject("setup")
        assertTrue(g25Setup.getJSONObject("generationConfig").getBoolean("enableAffectiveDialog"))
        assertFalse(g25Setup.getJSONObject("generationConfig").has("thinkingConfig"))

        val fullDecls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            compactRouting = false
        )
        val spotlight = (0 until fullDecls.length())
            .map { fullDecls.getJSONObject(it) }
            .firstOrNull { it.getString("name") == "android_visual_spotlight" }
        assertNotNull(spotlight)
        val props = spotlight!!.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("label") && props.has("target_device") && props.has("left") && props.has("top") && props.has("right") && props.has("bottom"))

        val opener = GeminiLiveClient.buildGapAwareSessionOpener(
            gapSinceLastSessionMs = 5_000L,
            isWingmanActive = false,
            register = AssistantLanguage.HINGLISH
        )
        assertFalse(opener.contains("bol", ignoreCase = true))
        assertEquals(8_000L, NativeAudioEngine.BT_ROUTING_TIMEOUT_MS)
    }
}
