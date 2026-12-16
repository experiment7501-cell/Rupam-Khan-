package com.jarvis.assistant.v6

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LanguageMode
import com.jarvis.assistant.hyperawareness.AntiRepetitionLedger
import com.jarvis.assistant.hyperawareness.CuriosityEngine
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.LanguageSoulEngine
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.hyperawareness.ReactiveTimeMoodEngine
import com.jarvis.assistant.memory.TimelineEventRecord
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.pcautomation.PcDaemonBundleExporter
import com.jarvis.assistant.pcautomation.WakeOnLanSender
import com.jarvis.assistant.privacy.PrivacyShieldAction
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import com.jarvis.assistant.privacy.ScreenTextRegion
import com.jarvis.assistant.ui.components.VisualWorkbenchSanitizer
import com.jarvis.assistant.voice.GeminiChatClient
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.ResponsePacingGear
import com.jarvis.assistant.voice.VapPauseClass
import com.jarvis.assistant.voice.VoiceActivityProjectionEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV6SovereignAuditTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PrivacyShieldFirewall.resetForTesting()
        AntiRepetitionLedger.resetToDay0(context)
        LivingVaultsSoulBridge.resetToDay0()
        LanguageSoulEngine.configureFromSettings(LanguageMode.AUTO, AssistantLanguage.HINGLISH)
    }

    @Test
    fun gate01_canonicalRupamKhanUrlLockAndLegacyMigration() {
        val canonical = "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"
        assertEquals(canonical, JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL)
        assertEquals(
            canonical,
            JarvisSettings.migrateLegacyPcDaemonBaseUrl(
                "https://raw.githubusercontent.com/experiment7501-cell/Jarvis-chat-bot-/main/pc_daemon"
            )
        )
        assertEquals(
            canonical,
            JarvisSettings.migrateLegacyPcDaemonBaseUrl("https://jarvis-chat-bot-seven.vercel.app/pc_daemon")
        )
        val cmd = PcDaemonBundleExporter.buildOneLinePowerShellCommand()
        assertTrue(cmd.contains(canonical))
        assertFalse(cmd.contains("Jarvis-chat-bot-"))
    }

    @Test
    fun gate02_hybridThreeLanguageAutoAndStrictLockModes() {
        // 1. AUTO mode switches per turn while ignoring 2-3 borrowed English technical words
        LanguageSoulEngine.configureFromSettings(LanguageMode.AUTO, AssistantLanguage.HINGLISH)
        val hinglishTech = LanguageSoulEngine.resolveForTurn(
            userText = "Yaar ye Gradle build pipeline crash ho raha hai, kaise fix karun?",
            configuredMode = LanguageMode.AUTO,
            currentRegister = AssistantLanguage.HINGLISH
        )
        assertEquals(AssistantLanguage.HINGLISH, hinglishTech.activeRegister)

        val banglishTurn = LanguageSoulEngine.resolveForTurn(
            userText = "Dada amar Android Studio te Kotlin coroutine ta kaj korche na, ki korbo?",
            configuredMode = LanguageMode.AUTO,
            currentRegister = hinglishTech.activeRegister
        )
        assertEquals(AssistantLanguage.BENGLISH, banglishTurn.activeRegister)

        val englishTurn = LanguageSoulEngine.resolveForTurn(
            userText = "Please walk me through how TLS certificate pinning works in OkHttp.",
            configuredMode = LanguageMode.AUTO,
            currentRegister = banglishTurn.activeRegister
        )
        assertEquals(AssistantLanguage.ENGLISH, englishTurn.activeRegister)

        // 2. STRICT LOCK stays 100% locked unless user explicitly asks to switch
        LanguageSoulEngine.configureFromSettings(LanguageMode.HINGLISH_LOCK, AssistantLanguage.HINGLISH)
        val lockedAgainstEnglish = LanguageSoulEngine.resolveForTurn(
            userText = "Please explain this entire distributed architecture in English.",
            configuredMode = LanguageMode.HINGLISH_LOCK,
            currentRegister = AssistantLanguage.HINGLISH
        )
        assertEquals(AssistantLanguage.HINGLISH, lockedAgainstEnglish.activeRegister)
        assertFalse(lockedAgainstEnglish.switchedExplicitly)

        val explicitSwitch = LanguageSoulEngine.resolveForTurn(
            userText = "Banglish mein baat karo ab se",
            configuredMode = LanguageMode.HINGLISH_LOCK,
            currentRegister = AssistantLanguage.HINGLISH
        )
        assertEquals(AssistantLanguage.BENGLISH, explicitSwitch.activeRegister)
        assertTrue(explicitSwitch.switchedExplicitly)
    }

    @Test
    fun gate03_curiosityGovernorZeroDuringCommandsAndBoundedInChat() {
        val cmdDecision = CuriosityEngine.evaluateTurn(
            context = context,
            userText = "Open VS Code and run git status on my PC",
            register = AssistantLanguage.ENGLISH,
            isCommandOrPcExecution = true
        )
        assertFalse("0% curiosity during PC/command execution", cmdDecision.shouldAsk)

        val wingmanDecision = CuriosityEngine.evaluateTurn(
            context = context,
            userText = "Yaar aaj ek ajeeb din tha, finally project ship ho gaya",
            register = AssistantLanguage.HINGLISH,
            isWingmanShieldActive = true
        )
        assertFalse("0% curiosity during Wingman shield", wingmanDecision.shouldAsk)
    }

    @Test
    fun gate04_livingVaultsCandidPushbackEvolutionAndOneSoulSync() {
        val delta = LivingVaultsSoulBridge.evolveOpinion(
            context = context,
            topicKey = "late_night_deploys",
            newStance = "Shipping hotfixes at 2 AM works only with automated rollback tests.",
            reason = "User showed solid automated CI safety gates.",
            newConviction0To100 = 78
        )
        assertNotNull(delta)
        assertEquals("late_night_deploys", delta?.topicKey)

        val pushbackInjection = LivingVaultsSoulBridge.composeTurnVaultDirectives(
            context = context,
            userText = "I think I should skip tests and push straight to main right now",
            register = AssistantLanguage.HINGLISH,
            wingmanShieldActive = false
        )
        assertFalse(pushbackInjection.wingmanMasked)

        val wingmanMasked = LivingVaultsSoulBridge.composeTurnVaultDirectives(
            context = context,
            userText = "I think I should skip tests and push straight to main right now",
            register = AssistantLanguage.HINGLISH,
            wingmanShieldActive = true
        )
        assertTrue(wingmanMasked.wingmanMasked)

        val syncJson = LivingVaultsSoulBridge.exportOneSoulSyncJson(context)
        assertTrue(syncJson.has("language_mode"))
        assertTrue(syncJson.has("active_register"))
    }

    @Test
    fun gate05_vapTurnTakingAndAcousticMaskedFineSubtext() {
        val holdDecision = VoiceActivityProjectionEngine.evaluatePause(
            partialTranscript = "Yaar main soch raha tha ki actually",
            silenceDurationMs = 450L,
            utteranceDurationMs = 2_400L
        )
        assertEquals(VapPauseClass.HOLD, holdDecision.pauseClass)
        assertFalse(holdDecision.shouldDispatchAudioStreamEnd)

        val backchannel = VoiceActivityProjectionEngine.evaluatePause(
            partialTranscript = "Aur phir shaam ko jab main office se nikla toh pura traffic jam tha",
            silenceDurationMs = 340L,
            utteranceDurationMs = 8_500L
        )
        assertEquals(VapPauseClass.BACKCHANNEL, backchannel.pauseClass)

        val shiftCasual = VoiceActivityProjectionEngine.evaluatePause(
            partialTranscript = "Time kya ho raha hai?",
            silenceDurationMs = 520L,
            utteranceDurationMs = 1_400L
        )
        assertEquals(VapPauseClass.SHIFT, shiftCasual.pauseClass)
        assertEquals(ResponsePacingGear.CASUAL, shiftCasual.pacingGear)
        assertTrue(shiftCasual.shouldDispatchAudioStreamEnd)

        val subtext = VoiceActivityProjectionEngine.detectAcousticStressAndSubtext(
            transcript = "Haan theek hoon, kuch nahi",
            wordsPerSecond = 1.0f,
            pauseDensityRatio = 0.52f,
            meanRms0To1 = 0.08f
        )
        assertTrue(subtext.stressDetected)
        assertTrue(subtext.maskedFineSubtext)
        assertTrue(subtext.promptSubtextHint.contains("acoustic_subtext"))
    }

    @Test
    fun gate06_nativeAudioDspAlignmentFadeAndEchoLockout() {
        assertEquals(120L, NativeAudioEngine.HARDWARE_AEC_ECHO_LOCKOUT_MS)
        assertEquals(180L, NativeAudioEngine.POST_SPEECH_ECHO_LOCKOUT_MS)
        assertEquals(4, NativeAudioEngine.FADE_IN_MS)
        assertEquals(6, NativeAudioEngine.FADE_OUT_MS)
        assertEquals(6, NativeAudioEngine.FADE_RAMP_MS)

        // Odd-byte chunk alignment preserves exact byte order across split frames
        val (aligned1, carry1) = NativeAudioEngine.alignPcm16EvenBytes(byteArrayOf(0x10, 0x20, 0x30), null)
        assertEquals(2, aligned1.size)
        assertEquals(0x30.toByte(), carry1)
        val (aligned2, carry2) = NativeAudioEngine.alignPcm16EvenBytes(byteArrayOf(0x40, 0x50, 0x60), carry1)
        assertEquals(4, aligned2.size)
        assertNull(carry2)
        assertEquals(0x30.toByte(), aligned2[0])
        assertEquals(0x40.toByte(), aligned2[1])

        // 4ms micro fade-in ramps start from zero amplitude to avoid speaker click
        val loudPcm = ByteArray(1024) { idx -> if (idx % 2 == 0) 0x00 else 0x40 }
        val faded = NativeAudioEngine.applyMicroFadeIn(loudPcm)
        assertEquals(0, faded[0].toInt())
        assertEquals(0, faded[1].toInt())
    }

    @Test
    fun gate07_geminiLive1007DowngradeAndGapAwareOpeners() {
        assertEquals(
            GeminiLiveClient.OPT_FIELD_PROACTIVE_AUDIO,
            GeminiLiveClient.detectUnsupportedOptionalField("Unknown field: proactivity.proactiveAudio")
        )
        assertEquals(
            GeminiLiveClient.OPT_FIELD_SESSION_RESUMPTION,
            GeminiLiveClient.detectUnsupportedOptionalField("Invalid JSON payload: sessionResumption not supported")
        )

        val fullSetup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test soul",
            enableAffectiveDialog = true,
            enableProactiveAudio = true,
            enableSessionResumption = true
        ).getJSONObject("setup")
        assertTrue(fullSetup.has("proactivity"))
        assertTrue(fullSetup.has("sessionResumption"))

        val downgradedSetup = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test soul",
            enableAffectiveDialog = true,
            enableProactiveAudio = false,
            enableSessionResumption = true
        ).getJSONObject("setup")
        assertFalse("Only rejected field stripped", downgradedSetup.has("proactivity"))
        assertTrue("Other V6 fields stay intact", downgradedSetup.has("sessionResumption"))

        val quickOpener = GeminiLiveClient.buildGapAwareSessionOpener(
            gapSinceLastSessionMs = 45_000L,
            isWingmanActive = false,
            register = AssistantLanguage.BENGLISH
        )
        assertEquals("Haan bolo?", quickOpener)
    }

    @Test
    fun gate08_fourLayerPrivacyShieldOtpMaskAndCardHardDrop() {
        // Layer 1: FLAG_SECURE & manual pause
        assertEquals(
            PrivacyShieldAction.BLOCK_PRE_CAPTURE,
            PrivacyShieldFirewall.checkPreCaptureAllowed(isFlagSecureWindow = true).action
        )
        PrivacyShieldFirewall.setManualPause(true)
        assertEquals(
            PrivacyShieldAction.PAUSED_BY_USER,
            PrivacyShieldFirewall.checkPreCaptureAllowed(packageName = "com.example.notes").action
        )
        PrivacyShieldFirewall.setManualPause(false)

        // Layer 2: Banking / UPI / Password field blocked at 0 bytes
        assertEquals(
            PrivacyShieldAction.BLOCK_PRE_CAPTURE,
            PrivacyShieldFirewall.checkPreCaptureAllowed(packageName = "com.phonepe.app").action
        )
        assertEquals(
            PrivacyShieldAction.BLOCK_PRE_CAPTURE,
            PrivacyShieldFirewall.checkPreCaptureAllowed(
                packageName = "com.android.chrome",
                windowTitleOrUrl = "HDFC NetBanking - Login"
            ).action
        )

        // Layer 3A: OTP masked in-frame with solid black pixels & Layer 4 canPersist=false
        val bmp = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val otpResult = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = listOf(ScreenTextRegion("Your OTP is 482910", Rect(10, 10, 50, 30))),
            packageName = "com.google.android.apps.messaging"
        )
        assertEquals(PrivacyShieldAction.MASK_OTP_IN_FRAME, otpResult.action)
        assertFalse("Masked OTP frame must NEVER persist to storage", otpResult.canPersistToStorage)
        assertNotNull(otpResult.redactedBitmap)
        assertEquals(Color.BLACK, otpResult.redactedBitmap!!.getPixel(20, 20))
        assertEquals(Color.WHITE, otpResult.redactedBitmap!!.getPixel(2, 2))

        // Layer 3B: Luhn-valid 16-digit card hard-drops entire frame
        val cardResult = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = bmp,
            regions = listOf(ScreenTextRegion("Card 4532 0151 1283 0366", Rect(5, 5, 70, 25))),
            packageName = "com.android.chrome"
        )
        assertEquals(PrivacyShieldAction.HARD_DROP_FRAME, cardResult.action)
        assertNull(cardResult.redactedBitmap)
        assertFalse(cardResult.canPersistToStorage)
    }

    @Test
    fun gate09_wakeOnLanMagicPacketThinkDeeperAndVisualWorkbenchCsp() {
        val packet = WakeOnLanSender.buildMagicPacket("AA:BB:CC:DD:EE:FF")
        assertNotNull(packet)
        assertEquals(102, packet!!.size)
        for (i in 0 until 6) {
            assertEquals(0xFF.toByte(), packet[i])
        }
        assertEquals(0xAA.toByte(), packet[6])
        assertEquals(0xFF.toByte(), packet[101])

        assertEquals(
            4096,
            GeminiChatClient.resolveThinkingBudgetForPrompt(
                prompt = "Kaise ho?",
                hasMedia = false,
                thinkDeeperEnabled = true
            )
        )
        assertEquals(
            0,
            GeminiChatClient.resolveThinkingBudgetForPrompt(
                prompt = "Kaise ho?",
                hasMedia = false,
                thinkDeeperEnabled = false
            )
        )

        val safeSvg = "```svg\n<svg width=\"100\" height=\"100\"><circle cx=\"50\" cy=\"50\" r=\"40\"/></svg>\n```"
        val extracted = VisualWorkbenchSanitizer.extractFromAssistantText("Here is your chart:\n$safeSvg")
        assertNotNull(extracted)
        assertTrue(VisualWorkbenchSanitizer.isSafeOfflineVisualHtml(extracted!!.htmlOrSvgContent))
        assertFalse(
            VisualWorkbenchSanitizer.isSafeOfflineVisualHtml(
                "<script>fetch('https://evil.example/steal')</script>"
            )
        )
        val wrapped = VisualWorkbenchSanitizer.wrapWithStrictOfflineCsp(extracted.htmlOrSvgContent)
        assertTrue(wrapped.contains("Content-Security-Policy"))
        assertTrue(wrapped.contains("connect-src 'none'"))
    }

    @Test
    fun gate10_antiRepetitionReactiveTimeMoodAndDay0Wipe() {
        AntiRepetitionLedger.recordOpener("Arre kya scene hai bhai", context)
        assertTrue(AntiRepetitionLedger.isOpenerRepeated("Arre kya scene hai bhai"))
        assertFalse(AntiRepetitionLedger.isOpenerRepeated("Subah se coding chal rahi hai kya?"))

        val lateNight = ZonedDateTime.of(2026, 6, 15, 23, 40, 0, 0, ZoneId.of("Asia/Kolkata"))
            .toInstant().toEpochMilli()
        val presence = ReactiveTimeMoodEngine.computePresence(
            nowMs = lateNight,
            zoneId = ZoneId.of("Asia/Kolkata"),
            userName = "Rupam",
            register = AssistantLanguage.HINGLISH
        )
        assertTrue(presence.headline.contains("Late night", ignoreCase = true))

        val repo = UnifiedTimelineRepository.getInstance(context)
        repo.appendEvent(TimelineEventRecord(surface = "CHAT", role = "user", content = "Pre-wipe memory test"))
        assertTrue(repo.countActiveEvents() >= 1L)

        val wipeReport = JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)
        assertTrue(wipeReport.success)
        assertEquals(0L, repo.countActiveEvents())
        assertFalse(AntiRepetitionLedger.isOpenerRepeated("Arre kya scene hai bhai"))
    }
}
