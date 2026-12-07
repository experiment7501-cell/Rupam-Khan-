package com.jarvis.assistant.autopilot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class CallerEmotionCategory(val toneDirective: String) {
    URGENT_PANICKED(
        "Calm, reassuring, and fast-paced. Acknowledge urgency immediately and promise instant notification to the user."
    ),
    ANGRY_FRUSTRATED(
        "De-escalating, deeply empathetic, polite, and patient. Never argue; assure high-priority escalation."
    ),
    CASUAL_FRIENDLY(
        "Warm, conversational, and natural. Sound like a helpful personal assistant speaking to a close friend or family member."
    ),
    FORMAL_BUSINESS(
        "Professional, crisp, and structured. Record clear message details, company/purpose, and callback preference."
    ),
    SPAM_TELEMARKETING(
        "Brief, polite, and protective of user privacy. Do not share personal schedule details; politely wrap up the call."
    );

    companion object {
        fun fromWire(raw: String?): CallerEmotionCategory {
            val upper = raw?.trim()?.uppercase(Locale.ROOT) ?: ""
            return entries.firstOrNull { it.name == upper } ?: CASUAL_FRIENDLY
        }
    }
}

data class CallTranscriptTurn(
    val speaker: String, // "JARVIS" | "CALLER"
    val text: String,
    val languageCode: String,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("speaker", speaker)
            put("text", text)
            put("languageCode", languageCode)
            put("timestampMs", timestampMs)
        }
    }
}

data class CallerTurnAnalysisResult(
    val detectedLanguageCode: String,
    val detectedEmotion: CallerEmotionCategory,
    val assistantReplyText: String,
    val shouldWrapUpCall: Boolean
)

data class PostCallStructuredBrief(
    val summaryText: String,
    val actionItems: List<String>
)

interface SentimentEmotionAnalyzer {
    fun classifyCallerEmotionAndLanguage(
        utterance: String,
        currentLanguageCode: String
    ): Pair<String, CallerEmotionCategory>
}

interface LlmEngine {
    suspend fun generateCallTurnResponse(
        config: UserPersonalizationConfig,
        direction: String,
        callerName: String,
        phoneNumber: String,
        conversationGoal: String,
        callerUtterance: String,
        detectedLanguage: String,
        detectedEmotion: CallerEmotionCategory,
        turnIndex: Int
    ): CallerTurnAnalysisResult
}

interface TtsEngine {
    fun preWarmLanguageProfile(languageCode: String)
    fun speakAndAwaitCompletion(text: String, languageCode: String): Boolean
    fun triggerBargeInInterrupt(): Boolean
    fun stopSpeaking()
}

/**
 * Bidirectional Multilingual, Emotion-Adaptive & Barge-In Caller Intelligence Pipeline.
 *
 * Key Guarantees:
 * 1. Speaks in JARVIS's real Gemini AI voice (/api/tts -> gemini-3.8-flash-lite-tts WAV AudioTrack)
 *    using the synced cloud backend origin, selected voice profile, and optional Gemini API key.
 *    Android built-in TextToSpeech is strictly an offline emergency fallback.
 * 2. Instant Barge-In Cancellation (< 60ms): Immediately halts AudioTrack playback when caller speaks.
 * 3. Live Real Caller Speech Capture: Uses SilentCallRecorder's unified single-owner PCM VAD stream
 *    and transcribes caller utterances via /api/autopilot/transcribe (gemini-3.5-transcribe) with
 *    zero Android microphone contention.
 */
class CallerIntelligencePipeline private constructor(private val appContext: Context) :
    SentimentEmotionAnalyzer, LlmEngine, TtsEngine {

    @Volatile
    private var fallbackTts: TextToSpeech? = null
    @Volatile
    private var fallbackTtsReady: Boolean = false
    private val currentlySpeaking = AtomicBoolean(false)
    private val bargeInTriggered = AtomicBoolean(false)
    private val activeLatchRef = AtomicReference<CountDownLatch?>(null)
    private val activeAudioTrackRef = AtomicReference<AudioTrack?>(null)

    init {
        initOfflineFallbackTts()
    }

    private fun initOfflineFallbackTts() {
        try {
            fallbackTts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    fallbackTtsReady = true
                    fallbackTts?.setPitch(0.95f)
                    fallbackTts?.setSpeechRate(1.02f)
                    fallbackTts?.language = Locale("hi", "IN")
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun preWarmLanguageProfile(languageCode: String) {
        val engine = fallbackTts ?: return
        if (!fallbackTtsReady) return
        try {
            engine.language = resolveLocaleForCode(languageCode)
            engine.setPitch(0.95f)
            engine.setSpeechRate(1.02f)
        } catch (_: Exception) {
        }
    }

    suspend fun runBidirectionalConversationLoop(
        config: UserPersonalizationConfig,
        direction: String,
        callerName: String,
        phoneNumber: String,
        telecomCircle: String,
        preResolvedLanguage: String,
        conversationGoal: String,
        simSlot: Int,
        silentRecorder: SilentCallRecorder,
        onActivityUpdate: (
            aiActivityState: String,
            activeLanguage: String,
            switchedMidCall: Boolean,
            emotion: CallerEmotionCategory,
            bargeInIncrement: Boolean,
            newTurn: CallTranscriptTurn?
        ) -> Unit,
        onConversationReadyToClose: suspend (
            finalLang: String,
            switchedMidCall: Boolean,
            finalEmotion: CallerEmotionCategory,
            closingLine: String
        ) -> Unit
    ) {
        var activeLang = preResolvedLanguage.ifEmpty { "hi-IN" }
        var languageSwitched = false
        var currentEmotion = CallerEmotionCategory.CASUAL_FRIENDLY
        val db = JarvisAutonomousDatabase.getInstance(appContext)

        // Attach live Energy VAD barge-in interrupt callback on the unified recorder stream
        silentRecorder.setOnBargeInListener {
            triggerBargeInInterrupt()
        }
        silentRecorder.clearPendingCallerUtterances()
        silentRecorder.reassertCallSpeakerRouting()

        try {
            // Turn 0: Localized Opening spoken in JARVIS's real Gemini AI voice ONLY AFTER call connects
            val openingGreeting = PreCallGeoLanguageResolver.buildLocalizedInstantOpening(
                config = config,
                direction = direction,
                languageCode = activeLang,
                callerOrCalleeName = callerName,
                conversationGoal = conversationGoal
            )

            val openingTurn = CallTranscriptTurn(
                speaker = "JARVIS",
                text = openingGreeting,
                languageCode = activeLang
            )
            onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, openingTurn)
            silentRecorder.setJarvisSpeakingState(true)
            val interruptedDuringOpening = !speakAndAwaitCompletion(openingGreeting, activeLang)
            silentRecorder.setJarvisSpeakingState(false)
            if (interruptedDuringOpening) {
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
            } else {
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)
            }

            if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
            ) {
                return
            }

            var consecutiveSilentTurns = 0

            // Multi-turn bidirectional live voice conversation (up to 6 real turns)
            for (turnIndex in 1..6) {
                if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
                }

                // 1) Check manual HUD/test utterance override first, otherwise capture real live caller speech
                var callerUtterance = pendingCallerUtteranceOverride.getAndSet("").trim()
                if (callerUtterance.isEmpty()) {
                    val wavBurst = silentRecorder.awaitNextCallerUtteranceWav(timeoutMs = 7_500L)
                    if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                        JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                    ) {
                        return
                    }
                    // Also re-check override in case user injected text while awaiting
                    val overrideNow = pendingCallerUtteranceOverride.getAndSet("").trim()
                    callerUtterance = if (overrideNow.isNotEmpty()) {
                        overrideNow
                    } else if (wavBurst != null && wavBurst.size > 44) {
                        transcribeCallerAudioClip(wavBurst, activeLang)
                    } else {
                        ""
                    }
                }

                if (callerUtterance.isBlank()) {
                    consecutiveSilentTurns++
                    if (consecutiveSilentTurns >= 2) {
                        break
                    }
                    // Gentle "Hello, can you hear me?" prompt after first prolonged silence
                    val checkIn = buildGentleCheckInPrompt(activeLang)
                    val checkTurn = CallTranscriptTurn(
                        speaker = "JARVIS",
                        text = checkIn,
                        languageCode = activeLang
                    )
                    onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, checkTurn)
                    silentRecorder.setJarvisSpeakingState(true)
                    speakAndAwaitCompletion(checkIn, activeLang)
                    silentRecorder.setJarvisSpeakingState(false)
                    onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)
                    continue
                }

                consecutiveSilentTurns = 0

                val turnResult = generateCallTurnResponse(
                    config = config,
                    direction = direction,
                    callerName = callerName,
                    phoneNumber = phoneNumber,
                    conversationGoal = conversationGoal,
                    callerUtterance = callerUtterance,
                    detectedLanguage = activeLang,
                    detectedEmotion = currentEmotion,
                    turnIndex = turnIndex
                )

                val callerTurn = CallTranscriptTurn(
                    speaker = "CALLER",
                    text = callerUtterance,
                    languageCode = turnResult.detectedLanguageCode
                )

                if (!turnResult.detectedLanguageCode.equals(activeLang, ignoreCase = true)) {
                    activeLang = turnResult.detectedLanguageCode
                    languageSwitched = true
                    preWarmLanguageProfile(activeLang)
                }
                currentEmotion = turnResult.detectedEmotion

                db.upsertContactLanguagePreference(
                    phoneNumberRaw = phoneNumber,
                    contactName = callerName,
                    confirmedLanguageCode = activeLang,
                    telecomCircle = telecomCircle,
                    simSlot = simSlot
                )

                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, callerTurn)

                if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
                }

                val jarvisReplyTurn = CallTranscriptTurn(
                    speaker = "JARVIS",
                    text = turnResult.assistantReplyText,
                    languageCode = activeLang
                )
                onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, jarvisReplyTurn)
                silentRecorder.setJarvisSpeakingState(true)
                val completedWithoutBargeIn = speakAndAwaitCompletion(turnResult.assistantReplyText, activeLang)
                silentRecorder.setJarvisSpeakingState(false)

                if (!completedWithoutBargeIn) {
                    onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
                    continue
                }
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)

                if (turnResult.shouldWrapUpCall) {
                    break
                }
            }

            if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
            ) {
                return
            }

            db.upsertContactLanguagePreference(
                phoneNumberRaw = phoneNumber,
                contactName = callerName,
                confirmedLanguageCode = activeLang,
                telecomCircle = telecomCircle,
                simSlot = simSlot
            )

            val politeClosing = if (direction.equals("OUTBOUND", ignoreCase = true)) {
                buildOutboundPoliteClosing(config, activeLang)
            } else {
                config.buildPoliteCallClosing(activeLang)
            }
            val closingTurn = CallTranscriptTurn(
                speaker = "JARVIS",
                text = politeClosing,
                languageCode = activeLang
            )
            onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, closingTurn)
            silentRecorder.setJarvisSpeakingState(true)
            speakAndAwaitCompletion(politeClosing, activeLang)
            silentRecorder.setJarvisSpeakingState(false)
            onConversationReadyToClose(activeLang, languageSwitched, currentEmotion, politeClosing)
        } finally {
            silentRecorder.setJarvisSpeakingState(false)
            silentRecorder.setOnBargeInListener(null)
        }
    }

    private suspend fun transcribeCallerAudioClip(wavBytes: ByteArray, languageHint: String): String {
        return try {
            val base64Wav = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
            val payload = JSONObject().apply {
                put("audioBase64", base64Wav)
                put("mimeType", "audio/wav")
                put("languageHint", languageHint)
            }
            val response = postJsonWithRetry("/api/autopilot/transcribe", payload, appContext, readTimeoutMs = 9_500)
            if (response != null && response.optBoolean("ok", false)) {
                response.optString("transcript", "").trim()
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun buildGentleCheckInPrompt(languageCode: String): String {
        val lang = languageCode.lowercase(Locale.ROOT)
        return when {
            lang.startsWith("bn") -> "হ্যালো, আপনি কি আমাকে শুনতে পাচ্ছেন?"
            lang.startsWith("en") -> "Hello, can you hear me clearly?"
            else -> "हेलो, क्या आपको मेरी आवाज़ सुनाई दे रही है?"
        }
    }

    override fun classifyCallerEmotionAndLanguage(
        utterance: String,
        currentLanguageCode: String
    ): Pair<String, CallerEmotionCategory> {
        val text = utterance.trim()
        val lower = text.lowercase(Locale.ROOT)

        val isMarathiScriptOrWords = lower.contains("आहे") || lower.contains("तुम्ही") ||
            lower.contains("काय") || lower.contains("मला") || lower.contains("बोला") ||
            lower.contains("सांगा") || lower.contains("उद्या") || lower.contains("भेटू") ||
            lower.contains("lavkar") || lower.contains("kasa ahes") || lower.contains("kay challay")

        val isAssameseScriptOrWords = text.contains('ৰ') || text.contains('ৱ') ||
            lower.contains("মই") || lower.contains("আপুনি") || lower.contains("কওক") ||
            lower.contains("নমস্কাৰ") || lower.contains("এতিয়া")

        val detectedLang = when {
            isAssameseScriptOrWords -> "as-IN"
            text.any { it in '\u0980'..'\u09FF' } ||
                lower.contains("kemon") || lower.contains("kotha") || lower.contains("bolun") || lower.contains("dada") -> "bn-IN"
            text.any { it in '\u0B80'..'\u0BFF' } ||
                lower.contains("vanakkam") || lower.contains("romba") || lower.contains("sollunga") -> "ta-IN"
            text.any { it in '\u0C00'..'\u0C7F' } ||
                lower.contains("namaskaram") || lower.contains("cheppandi") -> "te-IN"
            text.any { it in '\u0A80'..'\u0AFF' } ||
                lower.contains("kem cho") || lower.contains("majama") -> "gu-IN"
            text.any { it in '\u0A00'..'\u0A7F' } ||
                lower.contains("sat sri akal") || lower.contains("ki haal") -> "pa-IN"
            text.any { it in '\u0C80'..'\u0CFF' } ||
                lower.contains("namaskara") || lower.contains("hegiddira") -> "kn-IN"
            text.any { it in '\u0D00'..'\u0D7F' } ||
                lower.contains("sukhamano") || lower.contains("parayu") -> "ml-IN"
            text.any { it in '\u0B00'..'\u0B7F' } -> "or-IN"
            isMarathiScriptOrWords -> "mr-IN"
            text.any { it in '\u0900'..'\u097F' } ||
                lower.contains("kahan") || lower.contains("kab") || lower.contains("baat") ||
                lower.contains("jaldi") || lower.contains("zaruri") || lower.contains("bhai") ||
                lower.contains("batao") || lower.contains("thik hai") -> "hi-IN"
            lower.contains("please tell") || lower.contains("calling from") ||
                lower.contains("urgent") || lower.contains("meeting") || lower.contains("call me back") ||
                lower.contains("okay") || lower.contains("thank you") || lower.contains("speak in english") -> "en-IN"
            else -> currentLanguageCode
        }

        val emotion = when {
            lower.contains("emergency") || lower.contains("urgent") || lower.contains("hospital") ||
                lower.contains("accident") || lower.contains("jaldi") || lower.contains("तुरंत") ||
                lower.contains("इमरजेंसी") || lower.contains("जरूरी") ->
                CallerEmotionCategory.URGENT_PANICKED

            lower.contains("angry") || lower.contains("unacceptable") || lower.contains("why aren't you") ||
                lower.contains("complaint") || lower.contains("गुस्सा") || lower.contains("कब से कॉल") ||
                lower.contains("परेशान") ->
                CallerEmotionCategory.ANGRY_FRUSTRATED

            lower.contains("loan") || lower.contains("credit card") || lower.contains("special offer") ||
                lower.contains("insurance policy") || lower.contains("promotion") || lower.contains("ऑफर") ||
                lower.contains("लोन") ->
                CallerEmotionCategory.SPAM_TELEMARKETING

            lower.contains("office") || lower.contains("meeting") || lower.contains("client") ||
                lower.contains("interview") || lower.contains("delivery") || lower.contains("package") ||
                lower.contains("ऑफिस") || lower.contains("मीटिंग") || lower.contains("डिलीवरी") ->
                CallerEmotionCategory.FORMAL_BUSINESS

            else -> CallerEmotionCategory.CASUAL_FRIENDLY
        }

        return detectedLang to emotion
    }

    override suspend fun generateCallTurnResponse(
        config: UserPersonalizationConfig,
        direction: String,
        callerName: String,
        phoneNumber: String,
        conversationGoal: String,
        callerUtterance: String,
        detectedLanguage: String,
        detectedEmotion: CallerEmotionCategory,
        turnIndex: Int
    ): CallerTurnAnalysisResult {
        val (localLang, localEmotion) = classifyCallerEmotionAndLanguage(callerUtterance, detectedLanguage)

        val cloudPayload = JSONObject().apply {
            put("direction", direction)
            put("userName", config.userName)
            put("userHonorific", config.userHonorific)
            put("assistantName", config.assistantName)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("conversationGoal", conversationGoal)
            put("callerUtterance", callerUtterance)
            put("detectedLanguage", localLang)
            put("detectedEmotion", localEmotion.name)
            put("turnIndex", turnIndex)
        }

        val cloudResponse = postJsonWithRetry("/api/autopilot/call-turn", cloudPayload, appContext)
        if (cloudResponse != null && cloudResponse.optBoolean("ok", false)) {
            val reply = cloudResponse.optString("replyText", "").trim()
            val lang = cloudResponse.optString("detectedLanguage", localLang).ifEmpty { localLang }
            val emo = CallerEmotionCategory.fromWire(
                cloudResponse.optString("detectedEmotion", localEmotion.name)
            )
            val wrapUp = cloudResponse.optBoolean("shouldWrapUp", turnIndex >= 4)
            if (reply.isNotEmpty()) {
                return CallerTurnAnalysisResult(
                    detectedLanguageCode = lang,
                    detectedEmotion = emo,
                    assistantReplyText = reply,
                    shouldWrapUpCall = wrapUp
                )
            }
        }

        val fallbackReply = buildLocalizedEmotionAdaptiveReply(config, localLang, localEmotion)
        return CallerTurnAnalysisResult(
            detectedLanguageCode = localLang,
            detectedEmotion = localEmotion,
            assistantReplyText = fallbackReply,
            shouldWrapUpCall = turnIndex >= 2
        )
    }

    suspend fun generatePostCallStructuredBriefing(
        config: UserPersonalizationConfig,
        direction: String,
        callerName: String,
        phoneNumber: String,
        telecomCircle: String,
        languageUsed: String,
        conversationGoal: String,
        transcriptTurns: List<CallTranscriptTurn>,
        callOutcome: String
    ): PostCallStructuredBrief {
        if (callOutcome != "COMPLETED") {
            val outcomeNote = when (callOutcome) {
                "NO_ANSWER_35S" -> "Outgoing AI call to $callerName ($telecomCircle) rang for 35s with no answer; auto-dismissed."
                "BUSY" -> "Line was busy for $callerName ($telecomCircle)."
                "REJECTED" -> "Call was declined/rejected by $callerName."
                else -> "Call ended ($callOutcome)."
            }
            return PostCallStructuredBrief(
                summaryText = outcomeNote,
                actionItems = listOf("Follow up with $callerName later regarding: ${conversationGoal.ifEmpty { "missed call" }}")
            )
        }

        val turnsArr = JSONArray()
        transcriptTurns.forEach { turnsArr.put(it.toJsonObject()) }
        val payload = JSONObject().apply {
            put("direction", direction)
            put("userName", config.userName)
            put("userHonorific", config.userHonorific)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("telecomCircle", telecomCircle)
            put("languageUsed", languageUsed)
            put("finalLanguage", languageUsed)
            put("conversationGoal", conversationGoal)
            put("transcriptTurns", turnsArr)
            put("transcript", turnsArr)
        }

        val cloud = postJsonWithRetry("/api/autopilot/post-call-brief", payload, appContext)
        if (cloud != null && cloud.optBoolean("ok", false)) {
            val summary = cloud.optString("summaryText", "").trim()
            val itemsJson = cloud.optJSONArray("actionItems")
            val actions = mutableListOf<String>()
            if (itemsJson != null) {
                for (i in 0 until itemsJson.length()) {
                    val item = itemsJson.optString(i, "").trim()
                    if (item.isNotEmpty()) actions.add(item)
                }
            }
            if (summary.isNotEmpty()) {
                return PostCallStructuredBrief(summaryText = summary, actionItems = actions)
            }
        }

        val callerStatements = transcriptTurns.filter { it.speaker == "CALLER" }.joinToString(" | ") { it.text }
        val fallbackSummary = if (direction.equals("OUTBOUND", ignoreCase = true)) {
            "Completed outgoing AI call to $callerName ($telecomCircle) in ${PreCallGeoLanguageResolver.languageLabelForCode(languageUsed)} regarding: ${conversationGoal.ifEmpty { "user request" }}."
        } else {
            "Handled incoming call from $callerName ($telecomCircle) in ${PreCallGeoLanguageResolver.languageLabelForCode(languageUsed)}.${if (callerStatements.isNotEmpty()) " Caller message: $callerStatements" else ""}"
        }
        val fallbackActions = if (callerStatements.isNotEmpty()) {
            listOf("Review recorded audio & return call to $callerName ($phoneNumber)", "Caller note: $callerStatements")
        } else {
            listOf("Play recorded call audio from $callerName ($phoneNumber)")
        }
        return PostCallStructuredBrief(summaryText = fallbackSummary, actionItems = fallbackActions)
    }

    /**
     * Speaks text in JARVIS's real Gemini TTS voice (/api/tts -> gemini-3.8-flash-lite-tts WAV AudioTrack)
     * with instant <60ms barge-in support. Falls back to Android TextToSpeech ONLY if completely offline.
     */
    override fun speakAndAwaitCompletion(text: String, languageCode: String): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return true

        bargeInTriggered.set(false)
        currentlySpeaking.set(true)

        try {
            val geminiWav = fetchGeminiTtsWavSync(cleanText, languageCode, appContext)
            if (geminiWav != null && geminiWav.size > 44) {
                return playWavBytesOverCallAudioTrack(geminiWav)
            }
        } catch (_: Exception) {
        }

        // Offline-only emergency fallback if cloud TTS is completely unreachable
        return speakWithOfflineFallbackTts(cleanText, languageCode)
    }

    private fun playWavBytesOverCallAudioTrack(wavBytes: ByteArray): Boolean {
        var track: AudioTrack? = null
        return try {
            // Parse WAV RIFF header cleanly (supports standard 44-byte or extended headers)
            val parsed = parseWavHeader(wavBytes)
            val sampleRate = parsed.sampleRate.coerceIn(8_000, 48_000)
            val channelConfig = if (parsed.channels >= 2) {
                AudioFormat.CHANNEL_OUT_STEREO
            } else {
                AudioFormat.CHANNEL_OUT_MONO
            }
            val dataOffset = parsed.dataOffset
            val dataLength = parsed.dataLength.coerceAtMost(wavBytes.size - dataOffset)
            if (dataLength <= 0) {
                currentlySpeaking.set(false)
                return true
            }

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val fmt = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelConfig)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                currentlySpeaking.set(false)
                return false
            }

            activeAudioTrackRef.set(track)
            track.play()

            var offset = dataOffset
            val end = dataOffset + dataLength
            val chunkBytes = 4096

            while (offset < end && !bargeInTriggered.get() && currentlySpeaking.get()) {
                val toWrite = minOf(chunkBytes, end - offset)
                val written = track.write(wavBytes, offset, toWrite)
                if (written <= 0) break
                offset += written
            }

            // Allow tail buffer to finish draining cleanly unless interrupted by barge-in
            if (!bargeInTriggered.get() && currentlySpeaking.get()) {
                val tailWaitMs = ((minBuf.toDouble() / (sampleRate * 2.0)) * 1000.0).toLong().coerceIn(120L, 450L)
                try {
                    Thread.sleep(tailWaitMs)
                } catch (_: InterruptedException) {
                }
            }

            !bargeInTriggered.get()
        } catch (_: Exception) {
            !bargeInTriggered.get()
        } finally {
            currentlySpeaking.set(false)
            activeAudioTrackRef.set(null)
            try {
                track?.pause()
                track?.flush()
                track?.stop()
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    private data class ParsedWavInfo(
        val sampleRate: Int,
        val channels: Int,
        val dataOffset: Int,
        val dataLength: Int
    )

    private fun parseWavHeader(bytes: ByteArray): ParsedWavInfo {
        if (bytes.size < 44 ||
            bytes[0] != 'R'.code.toByte() ||
            bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() ||
            bytes[3] != 'F'.code.toByte()
        ) {
            // Raw 24kHz mono L16 PCM fallback
            return ParsedWavInfo(sampleRate = 24_000, channels = 1, dataOffset = 0, dataLength = bytes.size)
        }
        var sampleRate = 24_000
        var channels = 1
        var dataOffset = 44
        var dataLength = bytes.size - 44

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = readIntLE(bytes, pos + 4)
            val chunkDataStart = pos + 8
            if (chunkId == "fmt " && chunkDataStart + 16 <= bytes.size) {
                channels = readShortLE(bytes, chunkDataStart + 2)
                sampleRate = readIntLE(bytes, chunkDataStart + 4)
            } else if (chunkId == "data") {
                dataOffset = chunkDataStart
                dataLength = if (chunkSize > 0 && chunkDataStart + chunkSize <= bytes.size) {
                    chunkSize
                } else {
                    bytes.size - chunkDataStart
                }
                break
            }
            if (chunkSize < 0) break
            pos = chunkDataStart + chunkSize + (chunkSize and 1)
        }
        return ParsedWavInfo(sampleRate, channels, dataOffset, dataLength)
    }

    private fun readIntLE(b: ByteArray, offset: Int): Int {
        return (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readShortLE(b: ByteArray, offset: Int): Int {
        return (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun speakWithOfflineFallbackTts(text: String, languageCode: String): Boolean {
        val engine = fallbackTts
        if (engine == null || !fallbackTtsReady || text.isBlank()) {
            currentlySpeaking.set(false)
            return true
        }
        return try {
            bargeInTriggered.set(false)
            currentlySpeaking.set(true)
            engine.language = resolveLocaleForCode(languageCode)
            val utteranceId = "jarvis_call_${UUID.randomUUID()}"
            val latch = CountDownLatch(1)
            activeLatchRef.set(latch)

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == utteranceId) {
                        currentlySpeaking.set(false)
                        latch.countDown()
                    }
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id == utteranceId) {
                        currentlySpeaking.set(false)
                        latch.countDown()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) {
                        currentlySpeaking.set(false)
                        latch.countDown()
                    }
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) {
                        currentlySpeaking.set(false)
                        latch.countDown()
                    }
                }
            })

            val params = android.os.Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
            }
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            val dynamicTimeoutSec = (9L + (text.length / 22L)).coerceIn(10L, 22L)
            latch.await(dynamicTimeoutSec, TimeUnit.SECONDS)
            currentlySpeaking.set(false)
            activeLatchRef.set(null)
            !bargeInTriggered.get()
        } catch (_: Exception) {
            currentlySpeaking.set(false)
            activeLatchRef.set(null)
            true
        }
    }

    /**
     * Instant Barge-In Cancellation: Immediately halts Gemini AudioTrack & fallback TTS (< 60ms).
     */
    override fun triggerBargeInInterrupt(): Boolean {
        if (!currentlySpeaking.get()) return false
        bargeInTriggered.set(true)
        currentlySpeaking.set(false)
        try {
            activeAudioTrackRef.get()?.let { track ->
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Exception) {
        }
        try {
            fallbackTts?.stop()
        } catch (_: Exception) {
        }
        activeLatchRef.getAndSet(null)?.countDown()
        return true
    }

    override fun stopSpeaking() {
        bargeInTriggered.set(true)
        currentlySpeaking.set(false)
        try {
            activeAudioTrackRef.get()?.let { track ->
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Exception) {
        }
        try {
            fallbackTts?.stop()
        } catch (_: Exception) {
        }
        activeLatchRef.getAndSet(null)?.countDown()
    }

    fun stopActiveCallSpeech() = stopSpeaking()

    private fun resolveLocaleForCode(languageCode: String): Locale {
        val lower = languageCode.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("bn") -> Locale("bn", "IN")
            lower.startsWith("mr") -> Locale("mr", "IN")
            lower.startsWith("ta") -> Locale("ta", "IN")
            lower.startsWith("te") -> Locale("te", "IN")
            lower.startsWith("gu") -> Locale("gu", "IN")
            lower.startsWith("pa") -> Locale("pa", "IN")
            lower.startsWith("kn") -> Locale("kn", "IN")
            lower.startsWith("ml") -> Locale("ml", "IN")
            lower.startsWith("or") -> Locale("or", "IN")
            lower.startsWith("as") -> Locale("as", "IN")
            lower.startsWith("en") -> Locale("en", "IN")
            else -> Locale("hi", "IN")
        }
    }

    private fun buildOutboundPoliteClosing(config: UserPersonalizationConfig, languageCode: String): String {
        val lang = languageCode.lowercase(Locale.ROOT)
        return when {
            lang.startsWith("bn") ->
                "ধন্যবাদ, আমি আপনার কথাটি ${config.formattedUserTitle}-কে জানিয়ে দিচ্ছি। ভালো থাকবেন!"
            lang.startsWith("en") ->
                "Thank you for your time. I will relay your response directly to ${config.formattedUserTitle}. Have a great day!"
            else ->
                "समय देने के लिए धन्यवाद, मैं आपकी बात ${config.formattedHindiUserTitle} को तुरंत बता दूँगा। नमस्कार!"
        }
    }

    companion object {
        private const val DEFAULT_CLOUD_SERVER_BASE_URL =
            "https://ais-pre-z3zzxe47pyl5yji66pavqz-638226836144.asia-southeast1.run.app"
        private const val PREFS_NAME = "CapWebViewSettings"
        private const val KEY_SERVER_BASE_URL = "server_base_url"
        private const val KEY_GEMINI_API_KEY = "jarvis_custom_gemini_api_key"
        private const val KEY_JARVIS_VOICE_NAME = "jarvis_tts_voice_name"

        private val pendingCallerUtteranceOverride = AtomicReference("")

        @Volatile
        private var INSTANCE: CallerIntelligencePipeline? = null

        @JvmStatic
        fun getInstance(context: Context): CallerIntelligencePipeline {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: CallerIntelligencePipeline(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }

        @JvmStatic
        fun syncRuntimeCloudConfig(
            context: Context,
            serverBaseUrl: String?,
            geminiApiKey: String?,
            voiceName: String?
        ) {
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                val cleanUrl = serverBaseUrl?.trim()?.trimEnd('/')
                if (!cleanUrl.isNullOrEmpty() &&
                    (cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) &&
                    !cleanUrl.contains("127.0.0.1") &&
                    !cleanUrl.contains("localhost")
                ) {
                    editor.putString(KEY_SERVER_BASE_URL, cleanUrl)
                }
                if (geminiApiKey != null) {
                    val trimmedKey = geminiApiKey.trim()
                    if (trimmedKey.isEmpty()) {
                        editor.remove(KEY_GEMINI_API_KEY)
                    } else {
                        editor.putString(KEY_GEMINI_API_KEY, trimmedKey)
                    }
                }
                if (!voiceName.isNullOrBlank()) {
                    editor.putString(KEY_JARVIS_VOICE_NAME, voiceName.trim())
                }
                editor.apply()
            } catch (_: Exception) {
            }
        }

        @JvmStatic
        fun injectCallerUtteranceForTurn(utterance: String) {
            pendingCallerUtteranceOverride.set(utterance)
            INSTANCE?.triggerBargeInInterrupt()
        }

        @JvmStatic
        fun resolveConfiguredServerBaseUrl(context: Context? = null): String {
            val ctx = context ?: INSTANCE?.appContext
            if (ctx != null) {
                try {
                    val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val customUrl = prefs.getString(KEY_SERVER_BASE_URL, null)?.trim()?.trimEnd('/')
                    if (!customUrl.isNullOrEmpty() &&
                        (customUrl.startsWith("https://") || customUrl.startsWith("http://")) &&
                        !customUrl.contains("127.0.0.1") &&
                        !customUrl.contains("localhost")
                    ) {
                        return customUrl
                    }
                } catch (_: Exception) {
                }
            }
            return DEFAULT_CLOUD_SERVER_BASE_URL
        }

        @JvmStatic
        fun resolveConfiguredGeminiApiKey(context: Context? = null): String {
            val ctx = context ?: INSTANCE?.appContext ?: return ""
            return try {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.getString(KEY_GEMINI_API_KEY, "")?.trim() ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JvmStatic
        fun resolveConfiguredVoiceName(context: Context? = null): String {
            val ctx = context ?: INSTANCE?.appContext ?: return "Puck"
            return try {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.getString(KEY_JARVIS_VOICE_NAME, "Puck")?.trim()?.ifEmpty { "Puck" } ?: "Puck"
            } catch (_: Exception) {
                "Puck"
            }
        }

        private fun fetchGeminiTtsWavSync(
            text: String,
            languageCode: String,
            context: Context
        ): ByteArray? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val voiceName = resolveConfiguredVoiceName(context)
            val payload = JSONObject().apply {
                put("text", text)
                put("voiceName", voiceName)
                put("language", languageCode)
            }
            // Retry once on transient network hiccup
            for (attempt in 0..1) {
                val res = executeHttpPost(
                    baseUrl = baseUrl,
                    path = "/api/tts",
                    body = payload,
                    context = context,
                    connectTimeoutMs = 4_000,
                    readTimeoutMs = 12_000
                )
                val audioB64 = res?.optString("audio", "")?.trim() ?: ""
                if (audioB64.length > 64) {
                    return try {
                        Base64.decode(audioB64, Base64.DEFAULT)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (attempt == 0) {
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                        return null
                    }
                }
            }
            return null
        }

        @JvmStatic
        suspend fun generateStyleMatchedChatReply(
            config: UserPersonalizationConfig,
            appPackage: String,
            senderName: String,
            incomingMessage: String,
            conversationHistory: List<String> = emptyList(),
            context: Context? = null
        ): String {
            val ctx = context ?: INSTANCE?.appContext
            val historyArr = JSONArray()
            conversationHistory.takeLast(8).forEach { historyArr.put(it) }

            val payload = JSONObject().apply {
                put("userName", config.userName)
                put("userHonorific", config.userHonorific)
                put("assistantName", config.assistantName)
                put("appPackage", appPackage)
                put("senderName", senderName)
                put("incomingMessage", incomingMessage)
                put("conversationHistory", historyArr)
            }
            val cloud = postJsonWithRetry("/api/autopilot/chat-reply", payload, ctx, readTimeoutMs = 8_500)
            if (cloud != null && cloud.optBoolean("ok", false)) {
                val reply = cloud.optString("replyText", "").trim()
                if (reply.isNotEmpty()) {
                    return reply
                }
            }

            val lower = incomingMessage.lowercase(Locale.ROOT)
            val isBengali = incomingMessage.any { it in '\u0980'..'\u09FF' }
            val isEnglish = lower.contains("where are you") ||
                lower.contains("call me") ||
                lower.contains("meeting") ||
                lower.contains("urgent") ||
                lower.contains("hello") ||
                lower.contains("hi ")
            return when {
                isBengali ->
                    "নমস্কার $senderName, ${config.formattedUserTitle} এখন একটু ব্যস্ত আছেন। আমি ওনার অ্যাসিস্ট্যান্ট ${config.assistantName}—আপনার মেসেজ নোট করে নিয়েছি, উনি ফ্রি হলেই রিপ্লাই করবেন।"
                isEnglish ->
                    "Hi $senderName, ${config.formattedUserTitle} is currently away from the phone. I'm their assistant ${config.assistantName}—I've noted your message and they will reply shortly."
                else ->
                    "नमस्ते $senderName, अभी ${config.formattedHindiUserTitle} थोड़ा व्यस्त हैं। मैंने आपका मैसेज नोट कर लिया है, वे फ्री होते ही आपको रिप्लाई करेंगे। — ${config.assistantName}"
            }
        }

        private suspend fun postJsonWithRetry(
            path: String,
            body: JSONObject,
            context: Context? = null,
            readTimeoutMs: Int = 7_500
        ): JSONObject? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val backoffDelaysMs = longArrayOf(0L, 300L, 700L)
            for (delayMs in backoffDelaysMs) {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                val res = executeHttpPost(
                    baseUrl = baseUrl,
                    path = path,
                    body = body,
                    context = context,
                    connectTimeoutMs = 3_800,
                    readTimeoutMs = readTimeoutMs
                )
                if (res != null) {
                    return res
                }
            }
            return null
        }

        private fun executeHttpPost(
            baseUrl: String,
            path: String,
            body: JSONObject,
            context: Context?,
            connectTimeoutMs: Int = 3_800,
            readTimeoutMs: Int = 7_500
        ): JSONObject? {
            var conn: HttpURLConnection? = null
            return try {
                val url = URL("$baseUrl$path")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    val customKey = resolveConfiguredGeminiApiKey(context)
                    if (customKey.isNotEmpty()) {
                        setRequestProperty("x-gemini-api-key", customKey)
                    }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
                if (conn.responseCode in 200..299) {
                    val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                    JSONObject(responseText)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        private fun buildLocalizedEmotionAdaptiveReply(
            config: UserPersonalizationConfig,
            languageCode: String,
            emotion: CallerEmotionCategory
        ): String {
            val isEnglish = languageCode.startsWith("en")
            val isBengali = languageCode.startsWith("bn")
            return when (emotion) {
                CallerEmotionCategory.URGENT_PANICKED -> when {
                    isBengali -> "চিন্তা করবেন না, আমি বুঝতে পারছি বিষয়টি অত্যন্ত জরুরি। আমি এখুনি ${config.formattedUserTitle}-কে জরুরি অ্যালার্ট পাঠাচ্ছি।"
                    isEnglish -> "Please don't worry, I understand this is urgent. I am flagging your message as top priority for ${config.formattedUserTitle} right now."
                    else -> "आप बिल्कुल चिंता न करें, मैं समझ सकता हूँ कि बात बहुत जरूरी है। मैं अभी तुरंत ${config.formattedHindiUserTitle} को हाई-प्रायोरिटी अलर्ट भेज रहा हूँ।"
                }
                CallerEmotionCategory.ANGRY_FRUSTRATED -> when {
                    isBengali -> "অসুবিধার জন্য আমি আন্তরিকভাবে দুঃখিত। আমি আপনার কলটি সবচেয়ে জরুরি হিসেবে নোট করে রাখছি যাতে ${config.formattedUserTitle} ফিরেই সবার আগে আপনাকে কল করেন।"
                    isEnglish -> "I sincerely apologize for the inconvenience. I have marked your call as urgent so ${config.formattedUserTitle} contacts you first thing upon returning."
                    else -> "असुविधा के लिए मैं दिल से क्षमा चाहता हूँ। मैंने आपकी बात को सबसे ऊपर नोट कर लिया है ताकि ${config.formattedHindiUserTitle} आते ही सबसे पहले आपसे बात करें।"
                }
                CallerEmotionCategory.SPAM_TELEMARKETING -> when {
                    isBengali -> "তথ্যের জন্য ধন্যবাদ, এই মুহূর্তে ${config.formattedUserTitle}-এর কোনো নতুন প্রমোশনাল অফারের প্রয়োজন নেই।"
                    isEnglish -> "Thank you for the information. ${config.formattedUserTitle} is not looking for new promotional offers right now. Have a good day."
                    else -> "जानकारी के लिए धन्यवाद, अभी ${config.formattedHindiUserTitle} को किसी नए प्रमोशनल ऑफर की आवश्यकता नहीं है।"
                }
                CallerEmotionCategory.FORMAL_BUSINESS -> when {
                    isBengali -> "ধন্যবাদ, আমি আপনার বার্তা এবং ব্যবসার সম্পূর্ণ বিবরণ ${config.formattedUserTitle}-এর জন্য স্পষ্টভাবে নোট করে নিয়েছি।"
                    isEnglish -> "Thank you, I have recorded your message and business details accurately for ${config.formattedUserTitle}."
                    else -> "धन्यवाद, मैंने आपका संदेश और पूरी जानकारी ${config.formattedHindiUserTitle} के लिए स्पष्ट रूप से रिकॉर्ड कर ली है।"
                }
                CallerEmotionCategory.CASUAL_FRIENDLY -> when {
                    isBengali -> "ঠিক আছে, আমি আপনার কথাটি রেকর্ড করে নিয়েছি। ${config.formattedUserTitle} ফিরলেই আপনাকে কল করবেন।"
                    isEnglish -> "Got it! I have recorded your message for ${config.formattedUserTitle}."
                    else -> "जी बिल्कुल, मैंने आपकी पूरी बात रिकॉर्ड कर ली है।"
                }
            }
        }
    }
}
