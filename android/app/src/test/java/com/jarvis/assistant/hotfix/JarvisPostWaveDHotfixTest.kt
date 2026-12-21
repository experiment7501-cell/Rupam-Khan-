package com.jarvis.assistant.hotfix

import android.content.Intent
import android.media.AudioManager
import com.jarvis.assistant.voice.AdaptiveBargeInAction
import com.jarvis.assistant.voice.AdaptiveBargeInDetector
import com.jarvis.assistant.voice.CallAndFocusPreemptionMonitor
import com.jarvis.assistant.voice.CallAndFocusPreemptionMonitor.PreemptionAction
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.LiveBubbleRole
import com.jarvis.assistant.voice.LiveTranscriptBubbleOrderer
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.PcmRingBuffer
import com.jarvis.assistant.youtube.YouTubeSmartController
import com.jarvis.assistant.youtube.YouTubeSmartController.YouTubeCardMatchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Post-Wave-D Hotfix Verification Suite (@Config(sdk = [35])):
 * 1. Universal media/YouTube coexistence hearing & self-owned MODE_IN_COMMUNICATION guard.
 * 2. Binder-safe active-music vs paused-video onset threshold logic.
 * 3. Bulletproof YouTube track switching (CLEAR_TOP, mini-player/ad/previous-title guards,
 *    Devanagari/Bengali non-Latin fallback, Watch-Page/ad-playing switch verification).
 * 4. Audio clarity & barge-in guards (60ms pre-roll, >=160ms buffer, odd-byte carry reset,
 *    loudspeaker 65ms vs headset 20ms barge-in, raw telemetry whisper stripping).
 * 5. Transcript chronological bubble ordering (late inputTranscription anchoring & dedup).
 * 6. Foreign European diacritic noise filtering while preserving café & Indic scripts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JarvisPostWaveDHotfixTest {

    // ------------------------------------------------------------------
    // 1. Media / YouTube Co-Existence & Self-Owned Call-AEC Guard
    // ------------------------------------------------------------------

    @Test
    fun preemptionClassifier_entersMediaCoexistDuringLive_andHardPausesRealCalls() {
        assertEquals(
            PreemptionAction.ENTER_MEDIA_COEXIST,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            PreemptionAction.ENTER_MEDIA_COEXIST,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            PreemptionAction.HARD_PAUSE_CALL,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = false,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            PreemptionAction.HARD_PAUSE_CALL,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_IN_CALL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertEquals(
            PreemptionAction.HARD_PAUSE_CALL,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_RINGTONE,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertEquals(
            PreemptionAction.REGAIN_FOCUS,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_GAIN,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertEquals(
            PreemptionAction.DUCK_ONLY,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                audioMode = AudioManager.MODE_NORMAL,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
    }

    @Test
    fun externalCallAudioMode_ignoresJarvisOwnedCommunicationMode_blocksExternalVoip() {
        assertFalse(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_IN_COMMUNICATION,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertTrue(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_IN_COMMUNICATION,
                jarvisOwnsCommunicationMode = false
            )
        )
        assertTrue(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_IN_CALL,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertTrue(
            CallAndFocusPreemptionMonitor.isExternalCallAudioMode(
                mode = AudioManager.MODE_RINGTONE,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertEquals(
            PreemptionAction.ENTER_MEDIA_COEXIST,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = true
            )
        )
        assertEquals(
            PreemptionAction.HARD_PAUSE_CALL,
            CallAndFocusPreemptionMonitor.classifyAudioFocusChange(
                focusChange = AudioManager.AUDIOFOCUS_LOSS,
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                liveVoiceSessionActive = true,
                jarvisOwnsCommunicationMode = false
            )
        )
    }

    @Test
    fun mediaCoexistSpeechThreshold_raisesOnlyDuringActiveLoudspeakerMusicWhenJarvisSilent() {
        val base = NativeAudioEngine.computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms = 0.03f,
            mediaCoexistActive = true,
            isMusicActive = false,
            isHeadsetConnected = false,
            aiSpeaking = false,
            inPostSpeechEchoLockout = false
        )
        val musicActive = NativeAudioEngine.computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms = 0.03f,
            mediaCoexistActive = true,
            isMusicActive = true,
            isHeadsetConnected = false,
            aiSpeaking = false,
            inPostSpeechEchoLockout = false
        )
        val headset = NativeAudioEngine.computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms = 0.03f,
            mediaCoexistActive = true,
            isMusicActive = true,
            isHeadsetConnected = true,
            aiSpeaking = false,
            inPostSpeechEchoLockout = false
        )
        val jarvisSpeaking = NativeAudioEngine.computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms = 0.03f,
            mediaCoexistActive = true,
            isMusicActive = true,
            isHeadsetConnected = false,
            aiSpeaking = true,
            inPostSpeechEchoLockout = false
        )
        val tailLockout = NativeAudioEngine.computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms = 0.03f,
            mediaCoexistActive = true,
            isMusicActive = true,
            isHeadsetConnected = false,
            aiSpeaking = false,
            inPostSpeechEchoLockout = true
        )

        assertTrue(musicActive >= NativeAudioEngine.MEDIA_COEXIST_MUSIC_ONSET_FLOOR_RMS)
        assertTrue(musicActive > base)
        assertEquals(base, headset, 0.0001f)
        assertEquals(base, jarvisSpeaking, 0.0001f)
        assertEquals(base, tailLockout, 0.0001f)
        assertEquals(200L, NativeAudioEngine.MUSIC_ACTIVE_SAMPLE_INTERVAL_MS)
    }

    // ------------------------------------------------------------------
    // 2. YouTube Track Switching, Non-Latin Fallback & Ad-Safe Verification
    // ------------------------------------------------------------------

    @Test
    fun youTubeFreshIntents_includeNewTaskAndClearTopFlags() {
        val searchIntent = YouTubeSmartController.buildFreshYouTubeSearchIntent("kesariya song")
        assertEquals(Intent.ACTION_VIEW, searchIntent.action)
        assertTrue((searchIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((searchIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertTrue(searchIntent.dataString.orEmpty().contains("results?search_query="))

        val watchIntent = YouTubeSmartController.buildFreshYouTubeWatchIntent(
            watchUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            packageName = "com.google.android.youtube"
        )
        assertEquals(Intent.ACTION_VIEW, watchIntent.action)
        assertTrue((watchIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((watchIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertEquals("com.google.android.youtube", watchIntent.`package`)
    }

    @Test
    fun youTubeCardCandidate_rejectsMiniPlayerAdsShortsAndPreviousTitle() {
        val screenH = 2400

        // Bottom mini-player region (>= 85% height)
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Kesariya Full Song Brahmastra Arijit Singh",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = (screenH * 0.87f).toInt(),
                screenHeight = screenH,
                query = "kesariya",
                previousTitle = "Tum Hi Ho",
                allowReplay = false
            )
        )
        // Mini-player viewId even higher up
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Kesariya Full Song Brahmastra Arijit Singh",
                viewId = "com.google.android.youtube:id/floaty_bar_controls_view",
                boundsTop = 600,
                screenHeight = screenH,
                query = "kesariya",
                previousTitle = "Tum Hi Ho",
                allowReplay = false
            )
        )
        // Ads / Sponsored cards
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Sponsored · Kesariya Official Audio Visit advertiser",
                viewId = "com.google.android.youtube:id/ad_card",
                boundsTop = 450,
                screenHeight = screenH,
                query = "kesariya",
                previousTitle = "Tum Hi Ho",
                allowReplay = false
            )
        )
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Ad · Kesariya Ringtone Download",
                viewId = "com.google.android.youtube:id/ad_card",
                boundsTop = 450,
                screenHeight = screenH,
                query = "kesariya",
                previousTitle = "Tum Hi Ho",
                allowReplay = false
            )
        )
        // Shorts shelf
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Kesariya Shorts Viral Clip 1M views",
                viewId = "com.google.android.youtube:id/reel_shelf",
                boundsTop = 450,
                screenHeight = screenH,
                query = "kesariya",
                previousTitle = "Tum Hi Ho",
                allowReplay = false
            )
        )
        // Channel / Subscribe header cards must be rejected (even for non-Latin artist queries)
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Yo Yo Honey Singh Official Artist Channel 28M subscribers Subscribe",
                viewId = "com.google.android.youtube:id/channel_item",
                boundsTop = 360,
                screenHeight = screenH,
                query = "हनी सिंह",
                previousTitle = "Old Track",
                allowReplay = false
            )
        )
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Arijit Singh 12.4M subscribers Subscribe",
                viewId = "com.google.android.youtube:id/subscribe_button",
                boundsTop = 380,
                screenHeight = screenH,
                query = "अरिजीत सिंह",
                previousTitle = "Old Track",
                allowReplay = false
            )
        )
        // Devanagari & Bengali nukta combinations (both NFD decomposed and NFC precomposed) transliterate cleanly
        assertEquals("film", YouTubeSmartController.transliterateIndicToLatin("फ़िल्म"))
        assertEquals("film", YouTubeSmartController.transliterateIndicToLatin("\u095E\u093F\u0932\u094D\u092E"))
        assertEquals("kismt", YouTubeSmartController.transliterateIndicToLatin("क़िस्मत"))
        assertEquals("hy", YouTubeSmartController.transliterateIndicToLatin("হয়"))
        assertEquals("hy", YouTubeSmartController.transliterateIndicToLatin("\u09B9\u09DF"))

        // Devanagari query transliterating to matching Latin token gets direct token match
        assertEquals(
            YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Arijit Singh Best Romantic Hits Official Video",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 460,
                screenHeight = screenH,
                query = "अरिजीत सिंह",
                previousTitle = "Kesariya Official Video",
                allowReplay = false
            )
        )
        // Previous title rejected unless explicit replay requested
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Tum Hi Ho Full Video Aashiqui 2 Arijit Singh",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 500,
                screenHeight = screenH,
                query = "tum hi ho",
                previousTitle = "Tum Hi Ho Full Video Aashiqui 2",
                allowReplay = false
            )
        )
        assertEquals(
            YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Tum Hi Ho Full Video Aashiqui 2 Arijit Singh",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 500,
                screenHeight = screenH,
                query = "play tum hi ho again",
                previousTitle = "Tum Hi Ho Full Video Aashiqui 2",
                allowReplay = YouTubeSmartController.isExplicitReplayQuery("play tum hi ho again")
            )
        )
    }

    @Test
    fun youTubeCardCandidate_supportsLatinTokenMatchAndIndicScriptFallback() {
        val screenH = 2400

        // Unrelated Latin query must be rejected
        assertEquals(
            YouTubeCardMatchKind.REJECTED,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Morning Yoga Routine for Beginners 20 Min",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 450,
                screenHeight = screenH,
                query = "honey singh blue eyes",
                previousTitle = "Old Track",
                allowReplay = false
            )
        )
        // Devanagari query against Latin result title falls back cleanly to verified organic card
        assertTrue(YouTubeSmartController.hasNonLatinIndicScript("हनी सिंह"))
        assertEquals(
            YouTubeCardMatchKind.ELIGIBLE_NON_LATIN_FALLBACK,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Honey Singh Blue Eyes Official Full Video T-Series",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 450,
                screenHeight = screenH,
                query = "हनी सिंह",
                previousTitle = "Kesariya Official Video",
                allowReplay = false
            )
        )
        // Bengali query also falls back cleanly to verified organic card
        assertTrue(YouTubeSmartController.hasNonLatinIndicScript("অরিজিৎ সিং"))
        assertEquals(
            YouTubeCardMatchKind.ELIGIBLE_NON_LATIN_FALLBACK,
            YouTubeSmartController.evaluateYouTubeCardCandidate(
                combinedText = "Arijit Singh Best Romantic Hits Jukebox",
                viewId = "com.google.android.youtube:id/video_card",
                boundsTop = 450,
                screenHeight = screenH,
                query = "অরিজিৎ সিং",
                previousTitle = "Kesariya Official Video",
                allowReplay = false
            )
        )
        // Switch outcome: Watch-Page / Ad-playing succeeds; stuck on same title with no transition fails
        assertTrue(
            YouTubeSmartController.verifyYouTubeSwitchOutcome(
                previousTitle = "Old Song",
                observedTitle = "",
                transitionedToWatchPage = true,
                adPlayingOnWatchPage = false
            )
        )
        assertTrue(
            YouTubeSmartController.verifyYouTubeSwitchOutcome(
                previousTitle = "Old Song",
                observedTitle = "",
                transitionedToWatchPage = false,
                adPlayingOnWatchPage = true
            )
        )
        assertFalse(
            YouTubeSmartController.verifyYouTubeSwitchOutcome(
                previousTitle = "Old Song Title Official",
                observedTitle = "Old Song Title Official",
                transitionedToWatchPage = false,
                adPlayingOnWatchPage = false
            )
        )
        assertFalse(
            YouTubeSmartController.verifyYouTubeSwitchOutcome(
                previousTitle = "Old Song Title Official",
                observedTitle = "",
                transitionedToWatchPage = false,
                adPlayingOnWatchPage = false
            )
        )
    }

    // ------------------------------------------------------------------
    // 3. Audio Clarity, Odd-Byte Reset, Barge-In & Telemetry Scrubbing
    // ------------------------------------------------------------------

    @Test
    fun audioBuffersAndCarryByteReset_preventPhaseShiftAndUnderruns() {
        assertEquals(2_880, NativeAudioEngine.PRE_ROLL_TARGET_BYTES)
        assertTrue(NativeAudioEngine.HARDWARE_BUFFER_MIN_BYTES >= 24_000 * 2 * 160 / 1000)

        val ring = PcmRingBuffer(8192)
        // Write 3 bytes (odd chunk -> 1 byte held in carryByte)
        val first = byteArrayOf(0x11, 0x22, 0x7F)
        assertEquals(2, ring.write(first))
        val out1 = ByteArray(2)
        assertEquals(2, ring.readBlocking(out1, waitTimeoutMs = 20L))
        assertEquals(0x11.toByte(), out1[0])
        assertEquals(0x22.toByte(), out1[1])

        // Reset carry byte between utterances so stray 0x7F never shifts the next utterance
        ring.clearCarryByte()

        val next = byteArrayOf(0x33, 0x44)
        assertEquals(2, ring.write(next))
        val out2 = ByteArray(2)
        assertEquals(2, ring.readBlocking(out2, waitTimeoutMs = 20L))
        assertEquals(0x33.toByte(), out2[0])
        assertEquals(0x44.toByte(), out2[1])
    }

    @Test
    fun bargeInThreshold_separatesHeadsetAndLoudspeaker() {
        val headsetMs = AdaptiveBargeInDetector.minSustainedSpeechMsForRoute(isHeadsetConnected = true)
        val speakerMs = AdaptiveBargeInDetector.minSustainedSpeechMsForRoute(isHeadsetConnected = false)
        assertTrue("Expected headset barge-in < 30ms, got $headsetMs", headsetMs < 30L)
        assertTrue("Expected loudspeaker barge-in in 55..75ms, got $speakerMs", speakerMs in 55L..75L)

        val detector = AdaptiveBargeInDetector()
        // 40ms transient on loudspeaker must NOT trigger self-cutoff
        val eval20 = detector.onCaptureFrame(
            rms = 0.45f,
            spectralFlatness = 0.25f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = false,
            inPostSpeechEchoLockout = false,
            nowMs = 1000L
        )
        val eval40 = detector.onCaptureFrame(
            rms = 0.45f,
            spectralFlatness = 0.25f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = false,
            inPostSpeechEchoLockout = false,
            nowMs = 1020L
        )
        val eval60 = detector.onCaptureFrame(
            rms = 0.45f,
            spectralFlatness = 0.25f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = false,
            inPostSpeechEchoLockout = false,
            nowMs = 1040L
        )
        val eval80 = detector.onCaptureFrame(
            rms = 0.45f,
            spectralFlatness = 0.25f,
            frameDurationMs = 20L,
            aiSpeaking = true,
            isHeadsetConnected = false,
            inPostSpeechEchoLockout = false,
            nowMs = 1060L
        )
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, eval20.action)
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, eval40.action)
        assertEquals(AdaptiveBargeInAction.CONTINUE_MONITORING, eval60.action)
        assertEquals(AdaptiveBargeInAction.TRIGGER_BARGE_IN, eval80.action)
    }

    @Test
    fun sanitizeInternalContextWhisper_stripsRawNumericTelemetry() {
        val raw = "Warm reassuring tone. Valence=0.45, Arousal=0.62, Hurt=12/75, Attachment=90%; keep it natural."
        val cleaned = GeminiLiveClient.sanitizeInternalContextWhisper(raw)
        assertFalse(cleaned.contains("Valence", ignoreCase = true))
        assertFalse(cleaned.contains("Arousal", ignoreCase = true))
        assertFalse(cleaned.contains("Hurt", ignoreCase = true))
        assertFalse(cleaned.contains("Attachment", ignoreCase = true))
        assertTrue(cleaned.contains("Warm reassuring tone"))
        assertTrue(cleaned.contains("keep it natural"))
    }

    // ------------------------------------------------------------------
    // 4. Transcript Bubble Ordering & Foreign Noise Filter
    // ------------------------------------------------------------------

    @Test
    fun bubbleOrderer_flushesUserBeforeToolAndAnchorsLateInputChronologically() {
        val orderer = LiveTranscriptBubbleOrderer()

        // Case A: normal arrival before tool call
        orderer.onUserTranscript("Play Kesariya on YouTube", nowMs = 1000L)
        val batchA = orderer.commitToolAck("Running play_youtube...", nowMs = 1200L)
        assertEquals(2, batchA.size)
        assertEquals(LiveBubbleRole.USER, batchA[0].role)
        assertEquals(LiveBubbleRole.TOOL, batchA[1].role)
        assertTrue(batchA[0].timestampMs < batchA[1].timestampMs)

        // Complete turn 1
        orderer.commitAssistantTranscript("Playing Kesariya now.", turnComplete = true, nowMs = 1500L)

        // Case B: late inputTranscription arrives AFTER tool/assistant already committed for turn 2
        orderer.commitToolAck("Running toggle_flashlight...", nowMs = 2000L)
        orderer.commitAssistantTranscript("Torch on kar diya.", turnComplete = false, nowMs = 2200L)
        val lateUser = orderer.onUserTranscript("Torch on karo", nowMs = 2500L)
        assertNotNull(lateUser)
        assertEquals(LiveBubbleRole.USER, lateUser!!.role)
        assertEquals(1999L, lateUser.timestampMs)

        // Duplicate late retry must be ignored (idempotent)
        val dup = orderer.onUserTranscript("torch   on karo", nowMs = 2600L)
        assertEquals(null, dup)

        val turn2 = orderer.snapshot().filter { it.turnId == 2L }
        assertEquals(3, turn2.size)
        assertEquals(LiveBubbleRole.USER, turn2[0].role)
        assertEquals(LiveBubbleRole.TOOL, turn2[1].role)
        assertEquals(LiveBubbleRole.ASSISTANT, turn2[2].role)
        assertTrue(turn2[0].timestampMs < turn2[1].timestampMs)
    }

    @Test
    fun foreignNoiseFilter_dropsNordicAndTurkishEchoes_keepsCafeAndIndic() {
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("När sama"))
        assertTrue(LiveTranscriptSanitizer.isForeignNoiseOnly("sektörü ya"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Let's meet at the café at 5"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("Arre bhai kya scene hai"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("आज मौसम बहुत अच्छा है"))
        assertFalse(LiveTranscriptSanitizer.isForeignNoiseOnly("আজকের দিনটা খুব সুন্দর"))
    }
}
