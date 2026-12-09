package com.jarvis.assistant.autopilot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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

data class MessageAnalysisResult(
    val replyText: String,
    val detectedLanguage: String, // "hinglish" | "benglish" | "english"
    val intent: String,
    val urgency: String, // "low" | "normal" | "urgent"
    val relationship: String, // "friend" | "family" | "work" | "unknown"
    val shouldSkip: Boolean = false,
    val skipReason: String = ""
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
        turnIndex: Int,
        conversationHistory: List<CallTranscriptTurn> = emptyList()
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
 * 1. Speaks in JARVIS's real Gemini AI voice (direct gemini-2.5-flash-preview-tts / /api/tts WAV AudioTrack)
 *    using the synced cloud backend origin, selected voice profile, and optional Gemini API key.
 *    Android built-in TextToSpeech is strictly an offline emergency fallback.
 * 2. Instant Barge-In Cancellation (< 60ms): Immediately halts AudioTrack playback when caller speaks.
 * 3. Live Real Caller Speech Capture: Uses SilentCallRecorder's unified single-owner PCM VAD stream
 *    and transcribes caller utterances via direct Gemini multimodal audio (gemini-2.5-flash) with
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
    private val silentRecorderRef = AtomicReference<WeakReference<SilentCallRecorder>?>(null)
    @Volatile
    private var activeVoiceDiagnosticCallback: ((String) -> Unit)? = null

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

    fun resetAbortState() {
        callAborted.set(false)
        bargeInTriggered.set(false)
        lastVoiceDiagnosticMessage = ""
    }

    fun abortAllActiveCallWork() {
        callAborted.set(true)
        stopSpeaking()
        try {
            silentRecorderRef.get()?.get()?.setJarvisSpeakingState(false)
            silentRecorderRef.get()?.get()?.clearOutgoingJarvisPcm()
        } catch (_: Exception) {
        }
        val snapshot = activeHttpConnections.toList()
        activeHttpConnections.clear()
        for (conn in snapshot) {
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
        pendingCallerUtteranceOverride.set("")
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
        onVoiceDiagnostic: ((String) -> Unit)? = null,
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
        resetAbortState()
        activeVoiceDiagnosticCallback = onVoiceDiagnostic
        silentRecorderRef.set(WeakReference(silentRecorder))

        var activeLang = preResolvedLanguage.ifEmpty { "hi-IN" }
        var languageSwitched = false
        var currentEmotion = CallerEmotionCategory.CASUAL_FRIENDLY
        val db = JarvisAutonomousDatabase.getInstance(appContext)
        val conversationHistory = mutableListOf<CallTranscriptTurn>()

        // Attach live Energy VAD barge-in interrupt callback on the unified recorder stream
        silentRecorder.setOnBargeInListener {
            triggerBargeInInterrupt()
        }
        silentRecorder.clearPendingCallerUtterances()
        silentRecorder.clearOutgoingJarvisPcm()
        silentRecorder.reassertCallSpeakerRouting()

        try {
            if (callAborted.get() ||
                !JarvisCallManager.isCallActiveOrRingingStatic() ||
                JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
            ) {
                return
            }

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
            conversationHistory.add(openingTurn)
            onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, openingTurn)
            silentRecorder.setJarvisSpeakingState(true)
            val completedOpening = speakAndAwaitCompletion(openingGreeting, activeLang)
            silentRecorder.setJarvisSpeakingState(false)
            if (callAborted.get()) return

            if (!completedOpening) {
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
            } else {
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)
            }

            if (callAborted.get() ||
                !JarvisCallManager.isCallActiveOrRingingStatic() ||
                JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
            ) {
                return
            }

            var consecutiveSilentTurns = 0

            // Multi-turn bidirectional live voice conversation (up to 10 real turns)
            for (turnIndex in 1..10) {
                if (callAborted.get() ||
                    !JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
                }

                // 1) Check manual HUD/test utterance override first, otherwise capture real live caller speech
                var callerUtterance = pendingCallerUtteranceOverride.getAndSet("").trim()
                if (callerUtterance.isEmpty()) {
                    val wavBurst = silentRecorder.awaitNextCallerUtteranceWav(timeoutMs = 7_500L)
                    if (callAborted.get() ||
                        !JarvisCallManager.isCallActiveOrRingingStatic() ||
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

                if (callAborted.get() ||
                    !JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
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
                    conversationHistory.add(checkTurn)
                    onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, checkTurn)
                    silentRecorder.setJarvisSpeakingState(true)
                    speakAndAwaitCompletion(checkIn, activeLang)
                    silentRecorder.setJarvisSpeakingState(false)
                    if (callAborted.get()) return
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
                    turnIndex = turnIndex,
                    conversationHistory = conversationHistory.toList()
                )

                if (callAborted.get() ||
                    !JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
                }

                val callerTurn = CallTranscriptTurn(
                    speaker = "CALLER",
                    text = callerUtterance,
                    languageCode = turnResult.detectedLanguageCode
                )
                conversationHistory.add(callerTurn)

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

                if (callAborted.get() ||
                    !JarvisCallManager.isCallActiveOrRingingStatic() ||
                    JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
                ) {
                    return
                }

                val jarvisReplyTurn = CallTranscriptTurn(
                    speaker = "JARVIS",
                    text = turnResult.assistantReplyText,
                    languageCode = activeLang
                )
                conversationHistory.add(jarvisReplyTurn)
                onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, jarvisReplyTurn)
                silentRecorder.setJarvisSpeakingState(true)
                val completedWithoutBargeIn = speakAndAwaitCompletion(turnResult.assistantReplyText, activeLang)
                silentRecorder.setJarvisSpeakingState(false)

                if (callAborted.get()) return

                if (!completedWithoutBargeIn) {
                    onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
                    continue
                }
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)

                if (turnResult.shouldWrapUpCall) {
                    break
                }
            }

            if (callAborted.get() ||
                !JarvisCallManager.isCallActiveOrRingingStatic() ||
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
            if (!callAborted.get()) {
                onConversationReadyToClose(activeLang, languageSwitched, currentEmotion, politeClosing)
            }
        } finally {
            activeVoiceDiagnosticCallback = null
            silentRecorder.setJarvisSpeakingState(false)
            silentRecorder.setOnBargeInListener(null)
            silentRecorder.clearOutgoingJarvisPcm()
        }
    }

    private suspend fun transcribeCallerAudioClip(wavBytes: ByteArray, languageHint: String): String {
        if (callAborted.get()) return ""
        return try {
            val base64Wav = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
            val apiKey = resolveConfiguredGeminiApiKey(appContext)
            if (apiKey.isNotEmpty()) {
                val directTranscript = transcribeCallerAudioDirectGemini(base64Wav, languageHint, apiKey)
                if (directTranscript.isNotEmpty() || callAborted.get()) {
                    return directTranscript
                }
            }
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
            lang.startsWith("bn") -> "Hello, apni ki amake shunte pacchen?"
            lang.startsWith("en") -> "Hello, can you hear me clearly?"
            else -> "Hello, kya aapko meri awaaz sunai de rahi hai?"
        }
    }

    override fun classifyCallerEmotionAndLanguage(
        utterance: String,
        currentLanguageCode: String
    ): Pair<String, CallerEmotionCategory> {
        val text = utterance.trim()
        val lower = text.lowercase(Locale.ROOT)
        val normalizedCurrent = PreCallGeoLanguageResolver.normalizeLanguageInput(currentLanguageCode).ifEmpty { "hi-IN" }

        val detectedLang = when {
            text.any { it in '\u0980'..'\u09FF' } ||
                lower.contains("kemon") || lower.contains("kotha") || lower.contains("bolun") || lower.contains("dada") -> "bn-IN"
            text.any { it in '\u0900'..'\u097F' } ||
                lower.contains("kahan") || lower.contains("kab") || lower.contains("baat") ||
                lower.contains("jaldi") || lower.contains("zaruri") || lower.contains("bhai") ||
                lower.contains("batao") || lower.contains("thik hai") -> "hi-IN"
            lower.contains("please tell") || lower.contains("calling from") ||
                lower.contains("urgent") || lower.contains("meeting") || lower.contains("call me back") ||
                lower.contains("okay") || lower.contains("thank you") || lower.contains("speak in english") -> "en-IN"
            else -> normalizedCurrent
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
        turnIndex: Int,
        conversationHistory: List<CallTranscriptTurn>
    ): CallerTurnAnalysisResult {
        val (localLang, localEmotion) = classifyCallerEmotionAndLanguage(callerUtterance, detectedLanguage)
        if (callAborted.get()) {
            return CallerTurnAnalysisResult(localLang, localEmotion, "", true)
        }

        val historyArray = JSONArray()
        conversationHistory.takeLast(14).forEach { historyArray.put(it.toJsonObject()) }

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
            put("conversationHistory", historyArray)
        }

        // Prefer direct Gemini REST when a custom API key is synced (immune to standalone APK preview auth walls)
        val apiKey = resolveConfiguredGeminiApiKey(appContext)
        if (!callAborted.get() && apiKey.isNotEmpty()) {
            val directResult = generateCallTurnDirectGemini(
                config = config,
                direction = direction,
                callerName = callerName,
                conversationGoal = conversationGoal,
                callerUtterance = callerUtterance,
                localLang = localLang,
                localEmotion = localEmotion,
                turnIndex = turnIndex,
                conversationHistory = conversationHistory,
                apiKey = apiKey
            )
            if (directResult != null) {
                return directResult
            }
        }

        val cloudResponse = postJsonWithRetry("/api/autopilot/call-turn", cloudPayload, appContext)
        if (cloudResponse != null && cloudResponse.optBoolean("ok", false)) {
            val reply = cloudResponse.optString("replyText", "").trim()
            val lang = cloudResponse.optString("detectedLanguage", localLang).ifEmpty { localLang }
            val emo = CallerEmotionCategory.fromWire(
                cloudResponse.optString("detectedEmotion", localEmotion.name)
            )
            val wrapUp = cloudResponse.optBoolean("shouldWrapUp", turnIndex >= 8)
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
            shouldWrapUpCall = turnIndex >= 10
        )
    }

    /**
     * Speaks text strictly in JARVIS's real Gemini AI voice (backend /api/tts or direct Gemini TTS REST -> AudioTrack)
     * with instant <60ms barge-in support and dual-track WAV teeing.
     * NEVER silently falls back to robotic Android TextToSpeech when the device is online.
     */
    override fun speakAndAwaitCompletion(text: String, languageCode: String): Boolean {
        return speakAndAwaitCompletion(text, languageCode, forInAppAssistant = false)
    }

    fun speakAndAwaitCompletion(
        text: String,
        languageCode: String,
        forInAppAssistant: Boolean = false
    ): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || (!forInAppAssistant && callAborted.get())) return true

        bargeInTriggered.set(false)
        currentlySpeaking.set(true)

        try {
            var geminiWav = fetchGeminiTtsWavSync(
                cleanText,
                languageCode,
                appContext,
                respectCallAbort = !forInAppAssistant
            )
            if ((geminiWav == null || geminiWav.size <= 44) &&
                (forInAppAssistant || !callAborted.get()) &&
                !bargeInTriggered.get() &&
                isNetworkAvailable(appContext)
            ) {
                try {
                    Thread.sleep(280L)
                } catch (_: InterruptedException) {
                    currentlySpeaking.set(false)
                    return !bargeInTriggered.get()
                }
                if ((forInAppAssistant || !callAborted.get()) && !bargeInTriggered.get()) {
                    geminiWav = fetchGeminiTtsWavSync(
                        cleanText,
                        languageCode,
                        appContext,
                        respectCallAbort = !forInAppAssistant
                    )
                }
            }

            if ((!forInAppAssistant && callAborted.get()) || bargeInTriggered.get()) {
                currentlySpeaking.set(false)
                return !bargeInTriggered.get()
            }

            if (geminiWav != null && geminiWav.size > 44) {
                lastVoiceDiagnosticMessage = ""
                try {
                    activeVoiceDiagnosticCallback?.invoke("")
                } catch (_: Exception) {
                }
                return playWavBytesOverCallAudioTrack(
                    wavBytes = geminiWav,
                    forSelfTest = false,
                    forInAppAssistant = forInAppAssistant
                )
            }

            // Refuse robotic Android TTS fallback while online so JARVIS never switches to native robotic voice mid-call
            if (isNetworkAvailable(appContext)) {
                val diag = lastVoiceDiagnosticMessage.ifBlank {
                    buildVoiceFailureDiagnostic(appContext)
                }
                lastVoiceDiagnosticMessage = diag
                try {
                    activeVoiceDiagnosticCallback?.invoke(diag)
                } catch (_: Exception) {
                }
                Log.e(TAG, "Gemini TTS failed while online ($diag); refusing robotic Android TextToSpeech fallback.")
                currentlySpeaking.set(false)
                return !bargeInTriggered.get()
            }
        } catch (err: Exception) {
            Log.e(TAG, "Gemini TTS error: ${err.message}")
            if (isNetworkAvailable(appContext)) {
                val diag = "Gemini voice error: ${err.message ?: "network error"}"
                lastVoiceDiagnosticMessage = diag
                try {
                    activeVoiceDiagnosticCallback?.invoke(diag)
                } catch (_: Exception) {
                }
                currentlySpeaking.set(false)
                return !bargeInTriggered.get()
            }
        }

        // Offline-only emergency fallback when genuinely disconnected from the internet
        return speakWithOfflineFallbackTts(cleanText, languageCode)
    }

    private fun playWavBytesOverCallAudioTrack(
        wavBytes: ByteArray,
        forSelfTest: Boolean = false,
        forInAppAssistant: Boolean = false
    ): Boolean {
        if (!forSelfTest && !forInAppAssistant && (callAborted.get() || bargeInTriggered.get())) {
            currentlySpeaking.set(false)
            return !bargeInTriggered.get()
        }

        val isNonTelephonyPlayback = forSelfTest || forInAppAssistant
        var track: AudioTrack? = null
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val assistantFocus = if (isNonTelephonyPlayback) {
            com.jarvis.assistant.voice.AssistantAudioFocusController.getInstance(appContext)
        } else {
            null
        }
        var callFocusRequest: AudioFocusRequest? = null
        val attrs = AudioAttributes.Builder()
            .setUsage(
                when {
                    forInAppAssistant -> AudioAttributes.USAGE_ASSISTANT
                    forSelfTest -> AudioAttributes.USAGE_MEDIA
                    else -> AudioAttributes.USAGE_VOICE_COMMUNICATION
                }
            )
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        return try {
            if (isNonTelephonyPlayback) {
                assistantFocus?.acquire("gemini_tts_inapp")
            } else if (audioManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    callFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .build()
                    callFocusRequest?.let { audioManager.requestAudioFocus(it) }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.requestAudioFocus(
                        null,
                        AudioManager.STREAM_VOICE_CALL,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                    )
                }
            }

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
                return !forSelfTest
            }

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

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
                return !forSelfTest
            }

            val recorder = if (isNonTelephonyPlayback) null else silentRecorderRef.get()?.get()
            if (!isNonTelephonyPlayback) {
                com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(appContext).setSpeakerphone(true)
                recorder?.reassertCallSpeakerRouting()
            } else if (forSelfTest && audioManager != null) {
                try {
                    val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val curMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val minAudible = (maxMusic * 0.70f).toInt().coerceAtLeast(1)
                    if (curMusic < minAudible) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, minAudible, 0)
                    }
                } catch (_: Exception) {
                }
            }
            try {
                track.setVolume(AudioTrack.getMaxVolume())
            } catch (_: Exception) {
            }
            activeAudioTrackRef.set(track)
            track.play()

            var offset = dataOffset
            val end = dataOffset + dataLength
            val chunkBytes = 4096

            while (offset < end && (forSelfTest || (!bargeInTriggered.get() && (forInAppAssistant || !callAborted.get()) && currentlySpeaking.get()))) {
                val toWrite = minOf(chunkBytes, end - offset)
                val written = track.write(wavBytes, offset, toWrite)
                if (written <= 0) break
                recorder?.queueOutgoingJarvisPcm(wavBytes, offset, written, sampleRate, parsed.channels)
                offset += written
            }

            // Allow tail buffer to finish draining cleanly unless interrupted by barge-in or hang-up
            if (forSelfTest || (!bargeInTriggered.get() && (forInAppAssistant || !callAborted.get()) && currentlySpeaking.get())) {
                val tailWaitMs = ((minBuf.toDouble() / (sampleRate * 2.0)) * 1000.0).toLong().coerceIn(120L, 450L)
                try {
                    Thread.sleep(tailWaitMs)
                } catch (_: InterruptedException) {
                }
            }

            if (forSelfTest) offset > dataOffset else !bargeInTriggered.get()
        } catch (_: Exception) {
            if (forSelfTest) false else !bargeInTriggered.get()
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
            if (isNonTelephonyPlayback) {
                assistantFocus?.release("gemini_tts_inapp")
            } else if (audioManager != null) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        callFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                    } else {
                        @Suppress("DEPRECATION")
                        audioManager.abandonAudioFocus(null)
                    }
                } catch (_: Exception) {
                }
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
            silentRecorderRef.get()?.get()?.clearOutgoingJarvisPcm()
        } catch (_: Exception) {
        }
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
            silentRecorderRef.get()?.get()?.clearOutgoingJarvisPcm()
        } catch (_: Exception) {
        }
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

    fun stopActiveCallSpeech() = abortAllActiveCallWork()

    private fun resolveLocaleForCode(languageCode: String): Locale {
        val lower = languageCode.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("bn") -> Locale("bn", "IN")
            lower.startsWith("en") -> Locale("en", "IN")
            else -> Locale("hi", "IN")
        }
    }

    private fun buildOutboundPoliteClosing(config: UserPersonalizationConfig, languageCode: String): String {
        val lang = languageCode.lowercase(Locale.ROOT)
        return when {
            lang.startsWith("bn") ->
                "Dhonnobad, ami apnar kotha-ta ${config.formattedUserTitle}-ke janiye dicchi. Bhalo thakben!"
            lang.startsWith("en") ->
                "Thank you for your time. I will relay your response directly to ${config.formattedUserTitle}. Have a great day!"
            else ->
                "Samay dene ke liye dhanyavaad, main aapki baat ${config.formattedUserTitle} ko turant bata doonga. Namaste!"
        }
    }

    companion object {
        private const val TAG = "JarvisCallerPipeline"
        private const val DEFAULT_CLOUD_SERVER_BASE_URL =
            "https://ais-pre-z3zzxe47pyl5yji66pavqz-638226836144.asia-southeast1.run.app"
        private const val PREFS_NAME = "CapWebViewSettings"
        private const val KEY_SERVER_BASE_URL = "server_base_url"
        private const val KEY_GEMINI_API_KEY = "jarvis_custom_gemini_api_key"
        private const val KEY_JARVIS_VOICE_NAME = "jarvis_tts_voice_name"

        private val callAborted = AtomicBoolean(false)
        private val activeHttpConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
        private val pendingCallerUtteranceOverride = AtomicReference("")
        @Volatile
        private var lastVoiceDiagnosticMessage: String = ""
        @Volatile
        private var lastTtsSourceLabel: String = ""
        @Volatile
        private var lastBackendHttpStatus: Int = 0
        @Volatile
        private var lastDirectHttpStatus: Int = 0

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

        private fun buildVoiceFailureDiagnostic(context: Context): String {
            if (!isNetworkAvailable(context)) {
                return "No internet connection for Gemini call voice."
            }
            val hasCustomKey = resolveConfiguredGeminiApiKey(context).isNotEmpty()
            return when {
                hasCustomKey && lastDirectHttpStatus in listOf(400, 401, 403) ->
                    "Gemini API key rejected (HTTP $lastDirectHttpStatus). Check your API key in Settings."
                hasCustomKey && lastDirectHttpStatus == 429 ->
                    "Gemini API rate limit hit (HTTP 429). Retry shortly or check quota."
                !hasCustomKey && lastBackendHttpStatus in listOf(401, 403, 302) ->
                    "Cloud voice endpoint requires authentication (HTTP $lastBackendHttpStatus). Add your Gemini API key in Settings for standalone APK calls."
                !hasCustomKey && lastBackendHttpStatus == 0 ->
                    "Could not reach JARVIS voice server. Add your Gemini API key in Settings for direct Gemini voice."
                else ->
                    "Gemini voice synthesis failed (backend HTTP $lastBackendHttpStatus, direct HTTP $lastDirectHttpStatus). Check network & Gemini API key in Settings."
            }
        }

        private const val HTTP_429_COOLDOWN_MS = 60_000L
        @Volatile
        private var lastHttp429AtMs: Long = 0L

        @JvmStatic
        fun isInHttp429Cooldown(): Boolean {
            val last429 = lastHttp429AtMs
            if (last429 <= 0L) return false
            return (System.currentTimeMillis() - last429) < HTTP_429_COOLDOWN_MS
        }

        @JvmStatic
        fun getHttp429CooldownRemainingSeconds(): Int {
            val last429 = lastHttp429AtMs
            if (last429 <= 0L) return 0
            val remMs = HTTP_429_COOLDOWN_MS - (System.currentTimeMillis() - last429)
            return if (remMs > 0L) ((remMs + 999L) / 1000L).toInt() else 0
        }

        @JvmStatic
        fun hasValidGeminiKeyOrAuth(context: Context): Boolean {
            val key = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(
                resolveConfiguredGeminiApiKey(context)
            )
            if (com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(key)) return true
            val baseUrl = resolveConfiguredServerBaseUrl(context).trim()
            return baseUrl.startsWith("https://") || baseUrl.startsWith("http://")
        }

        @JvmStatic
        fun runLiveCallVoiceSelfTest(context: Context): JSONObject {
            val appCtx = context.applicationContext
            val voiceName = resolveConfiguredVoiceName(appCtx)
            val baseUrl = resolveConfiguredServerBaseUrl(appCtx)
            val hasKey = resolveConfiguredGeminiApiKey(appCtx).isNotEmpty()
            val bridgeConnected = com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(appCtx).isBoundAndRegistered()

            lastVoiceDiagnosticMessage = ""
            lastTtsSourceLabel = ""
            lastBackendHttpStatus = 0
            lastDirectHttpStatus = 0

            val sampleText = "Namaste, this is JARVIS live call voice check. Speakerphone audio is ready."
            val wav = fetchGeminiTtsWavSync(sampleText, "en-IN", appCtx, respectCallAbort = false)
            var played = false
            if (wav != null && wav.size > 44) {
                played = try {
                    getInstance(appCtx).playWavBytesOverCallAudioTrack(wav, forSelfTest = true)
                } catch (_: Exception) {
                    false
                }
            }
            val ok = wav != null && wav.size > 44 && played
            val message = if (ok) {
                "Gemini voice ($voiceName via ${lastTtsSourceLabel.ifEmpty { "cloud" }}) played clearly."
            } else {
                buildVoiceFailureDiagnostic(appCtx)
            }
            return JSONObject().apply {
                put("ok", ok)
                put("playedAudio", played)
                put("source", lastTtsSourceLabel)
                put("voiceName", voiceName)
                put("hasCustomApiKey", hasKey)
                put("serverBaseUrl", baseUrl)
                put("bridgeConnected", bridgeConnected)
                put("message", message)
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
                    val trimmedKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(geminiApiKey)
                    if (trimmedKey.isEmpty()) {
                        editor.remove(KEY_GEMINI_API_KEY)
                    } else {
                        editor.putString(KEY_GEMINI_API_KEY, trimmedKey)
                    }
                }
                if (!voiceName.isNullOrBlank()) {
                    editor.putString(KEY_JARVIS_VOICE_NAME, voiceName.trim())
                }
                editor.commit()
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
                val nativeSyncPrefs = ctx.getSharedPreferences("jarvis_native_sync_prefs", Context.MODE_PRIVATE)
                val nativeExplicit = nativeSyncPrefs.getBoolean("api_key_explicitly_set", false)
                val nativeKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(
                    nativeSyncPrefs.getString("gemini_api_key", "") ?: ""
                )
                if (nativeKey.isNotEmpty()) {
                    return nativeKey
                }
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val legacyKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(
                    prefs.getString(KEY_GEMINI_API_KEY, "") ?: ""
                )
                if (legacyKey.isNotEmpty()) {
                    return legacyKey
                }
                if (nativeExplicit) "" else ""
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

        @JvmStatic
        fun isNetworkAvailable(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return true
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } catch (_: Exception) {
                true
            }
        }

        private fun fetchGeminiTtsWavSync(
            text: String,
            languageCode: String,
            context: Context,
            respectCallAbort: Boolean = true
        ): ByteArray? {
            if (respectCallAbort && callAborted.get()) return null
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val voiceName = resolveConfiguredVoiceName(context)
            val apiKey = resolveConfiguredGeminiApiKey(context)
            val hasCustomKey = apiKey.isNotEmpty()

            // When user configured a Gemini API key, call Direct Gemini TTS REST FIRST (fastest, zero preview auth wall)
            if (hasCustomKey) {
                val directWav = fetchGeminiTtsDirectRest(text, voiceName, apiKey, respectCallAbort)
                if (directWav != null && directWav.size > 44) {
                    lastTtsSourceLabel = "direct_gemini_tts"
                    lastVoiceDiagnosticMessage = ""
                    return directWav
                }
            }

            // Backend /api/tts synthesis path
            val payload = JSONObject().apply {
                put("text", text)
                put("voiceName", voiceName)
                put("language", languageCode)
                put("styleMode", "call")
            }
            val maxBackendAttempts = if (hasCustomKey) 0 else 1
            for (attempt in 0..maxBackendAttempts) {
                if (respectCallAbort && callAborted.get()) return null
                val res = executeHttpPost(
                    baseUrl = baseUrl,
                    path = "/api/tts",
                    body = payload,
                    context = context,
                    connectTimeoutMs = 4_000,
                    readTimeoutMs = 11_000,
                    respectCallAbort = respectCallAbort
                )
                val audioB64 = res?.optString("audio", "")?.trim() ?: ""
                if (audioB64.length > 64) {
                    val decoded = try {
                        Base64.decode(audioB64, Base64.DEFAULT)
                    } catch (_: Exception) {
                        null
                    }
                    if (decoded != null && decoded.size > 44) {
                        lastTtsSourceLabel = "backend_api_tts"
                        lastVoiceDiagnosticMessage = ""
                        return decoded
                    }
                }
                if (attempt < maxBackendAttempts && (!respectCallAbort || !callAborted.get())) {
                    try {
                        Thread.sleep(220L)
                    } catch (_: InterruptedException) {
                        return null
                    }
                }
            }

            lastVoiceDiagnosticMessage = buildVoiceFailureDiagnostic(context)
            return null
        }

        private fun fetchGeminiTtsDirectRest(
            text: String,
            voiceName: String,
            apiKey: String,
            respectCallAbort: Boolean = true
        ): ByteArray? {
            val models = com.jarvis.assistant.voice.AssistantPersonality.TTS_MODEL_CANDIDATES
            val cleanSpokenText = text.trim()
            if (cleanSpokenText.isEmpty()) return null
            val safeVoice = com.jarvis.assistant.voice.AssistantPersonality.sanitizePrebuiltVoiceName(voiceName)

            for (model in models) {
                if (respectCallAbort && callAborted.get()) return null
                val body = JSONObject().apply {
                    put("contents", JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", cleanSpokenText)))
                        }
                    ))
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", safeVoice)
                                })
                            })
                        })
                    })
                }

                val res = executeDirectGeminiPost(
                    model = model,
                    body = body,
                    apiKey = apiKey,
                    readTimeoutMs = 15_000,
                    respectCallAbort = respectCallAbort
                )
                val candidates = res?.optJSONArray("candidates") ?: continue
                if (candidates.length() == 0) continue
                val parts = candidates.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts") ?: continue
                for (i in 0 until parts.length()) {
                    val inlineData = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val dataB64 = inlineData.optString("data", "").trim()
                    val mimeType = inlineData.optString("mimeType", "").lowercase(Locale.ROOT)
                    if (dataB64.length > 64) {
                        val rawBytes = try {
                            Base64.decode(dataB64, Base64.DEFAULT)
                        } catch (_: Exception) {
                            continue
                        }
                        if (rawBytes.size >= 4 &&
                            rawBytes[0] == 'R'.code.toByte() &&
                            rawBytes[1] == 'I'.code.toByte() &&
                            rawBytes[2] == 'F'.code.toByte() &&
                            rawBytes[3] == 'F'.code.toByte()
                        ) {
                            return rawBytes
                        }
                        val sampleRate = Regex("rate=(\\d+)").find(mimeType)?.groupValues?.getOrNull(1)?.toIntOrNull()
                            ?: 24_000
                        return wrapL16PcmInWavHeader(rawBytes, sampleRate.coerceIn(8_000, 48_000), 1)
                    }
                }
            }
            return null
        }

        private fun wrapL16PcmInWavHeader(pcmData: ByteArray, sampleRate: Int, channels: Int): ByteArray {
            val bitsPerSample = 16
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            val dataSize = pcmData.size
            val chunkSize = 36 + dataSize

            val out = ByteArrayOutputStream(44 + dataSize)
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.write(intToLEBytes(chunkSize))
            out.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            out.write(intToLEBytes(16))
            out.write(shortToLEBytes(1))
            out.write(shortToLEBytes(channels))
            out.write(intToLEBytes(sampleRate))
            out.write(intToLEBytes(byteRate))
            out.write(shortToLEBytes(blockAlign))
            out.write(shortToLEBytes(bitsPerSample))
            out.write("data".toByteArray(Charsets.US_ASCII))
            out.write(intToLEBytes(dataSize))
            out.write(pcmData)
            return out.toByteArray()
        }

        private fun intToLEBytes(v: Int): ByteArray {
            return byteArrayOf(
                (v and 0xFF).toByte(),
                ((v ushr 8) and 0xFF).toByte(),
                ((v ushr 16) and 0xFF).toByte(),
                ((v ushr 24) and 0xFF).toByte()
            )
        }

        private fun shortToLEBytes(v: Int): ByteArray {
            return byteArrayOf(
                (v and 0xFF).toByte(),
                ((v ushr 8) and 0xFF).toByte()
            )
        }

        private fun extractNonThoughtText(res: JSONObject?): String {
            val parts = res?.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                val t = part.optString("text", "")
                if (t.isNotEmpty()) sb.append(t)
            }
            return sb.toString().trim()
        }

        private fun transcribeCallerAudioDirectGemini(
            base64Wav: String,
            languageHint: String,
            apiKey: String
        ): String {
            if (callAborted.get()) return ""
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("inlineData", JSONObject().apply {
                                    put("mimeType", "audio/wav")
                                    put("data", base64Wav)
                                })
                            })
                            put(JSONObject().put(
                                "text",
                                "Transcribe the caller's spoken words accurately in their original language/script (hint: $languageHint). " +
                                    "Return ONLY the spoken words or an empty string if there is only background noise/silence."
                            ))
                        })
                    }
                ))
            }
            for (model in com.jarvis.assistant.voice.AssistantPersonality.TRANSCRIBE_MODEL_CANDIDATES) {
                if (callAborted.get()) return ""
                val res = executeDirectGeminiPost(model, body, apiKey, readTimeoutMs = 9_500) ?: continue
                val text = extractNonThoughtText(res)
                if (text.equals("EMPTY", ignoreCase = true) || text == "\"\"") return ""
                if (text.isNotEmpty()) return text
            }
            return ""
        }

        private fun generateCallTurnDirectGemini(
            config: UserPersonalizationConfig,
            direction: String,
            callerName: String,
            conversationGoal: String,
            callerUtterance: String,
            localLang: String,
            localEmotion: CallerEmotionCategory,
            turnIndex: Int,
            conversationHistory: List<CallTranscriptTurn>,
            apiKey: String
        ): CallerTurnAnalysisResult? {
            val historyText = if (conversationHistory.isEmpty()) {
                "(Opening of call)"
            } else {
                conversationHistory.takeLast(12).joinToString("\n") { "${it.speaker}: ${it.text}" }
            }
            val sysPrompt = buildString {
                append("You are ${config.assistantName}, the loyal, intelligent, emotionally perceptive personal AI assistant speaking on a real phone call on behalf of ${config.formattedUserTitle}. ")
                append("SUPPORTED LANGUAGES ONLY: Hinglish (hi-IN, Roman script), Benglish (bn-IN, Roman script), or English (en-IN). ")
                append("STRICT ROMAN SCRIPT ONLY: Write replyText strictly in Roman script (never Devanagari or Bengali Unicode script). ")
                append("ZERO markdown, ZERO bullet lists, ZERO robotic filler phrases. Keep each reply concise (1-3 natural spoken sentences). ")
                append("Identity guardrail: you belong to ${config.formattedUserTitle}. Never fabricate schedules or make unauthorized promises.\n")
                append("Direction: $direction | Caller: $callerName | Current Emotion: ${localEmotion.name} (${localEmotion.toneDirective}) | Turn: $turnIndex | Language: $localLang.\n")
                if (conversationGoal.isNotBlank()) {
                    append("Call Goal: $conversationGoal\n")
                }
                append("Conversation History:\n$historyText\n\n")
                append("Return STRICT JSON: {\"detectedLanguageCode\":\"hi-IN|bn-IN|en-IN\",\"detectedEmotion\":\"URGENT_PANICKED|ANGRY_FRUSTRATED|CASUAL_FRIENDLY|FORMAL_BUSINESS|SPAM_TELEMARKETING\",\"replyText\":\"...\",\"shouldWrapUp\":false}")
            }

            for (model in com.jarvis.assistant.voice.AssistantPersonality.CHAT_MODEL_CANDIDATES) {
                if (callAborted.get()) return null
                val body = JSONObject().apply {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", sysPrompt)))
                    })
                    put("contents", JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", "Caller just said: $callerUtterance")))
                        }
                    ))
                    put("generationConfig", JSONObject().apply {
                        put("responseMimeType", "application/json")
                        put("temperature", 0.55)
                    })
                }
                val res = executeDirectGeminiPost(model, body, apiKey, readTimeoutMs = 9_000) ?: continue
                val rawText = extractNonThoughtText(res)
                if (rawText.isEmpty()) continue
                val parsed = try {
                    val cleaned = rawText.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    JSONObject(cleaned)
                } catch (_: Exception) {
                    null
                } ?: continue
                val parsedLang = PreCallGeoLanguageResolver.normalizeLanguageInput(
                    parsed.optString("detectedLanguageCode", localLang)
                ).ifEmpty { localLang }
                val rawReply = parsed.optString("replyText", "").trim()
                if (rawReply.isNotEmpty()) {
                    val safeEmo = CallerEmotionCategory.fromWire(parsed.optString("detectedEmotion", localEmotion.name))
                    val safeReply = if (rawReply.any { it in '\u0900'..'\u0DFF' }) {
                        buildLocalizedEmotionAdaptiveReply(config, parsedLang, safeEmo)
                    } else {
                        rawReply
                    }
                    return CallerTurnAnalysisResult(
                        detectedLanguageCode = parsedLang,
                        detectedEmotion = safeEmo,
                        assistantReplyText = safeReply,
                        shouldWrapUpCall = parsed.optBoolean("shouldWrapUp", false)
                    )
                }
            }
            return null
        }

        private fun executeDirectGeminiPost(
            model: String,
            body: JSONObject,
            apiKey: String,
            connectTimeoutMs: Int = 4_000,
            readTimeoutMs: Int = 10_000,
            respectCallAbort: Boolean = true
        ): JSONObject? {
            if ((respectCallAbort && callAborted.get()) || apiKey.isBlank()) return null
            var conn: HttpURLConnection? = null
            return try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("User-Agent", "aistudio-build")
                }
                if (respectCallAbort) {
                    activeHttpConnections.add(conn)
                    if (callAborted.get()) return null
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
                if (respectCallAbort && callAborted.get()) return null
                val statusCode = conn.responseCode
                lastDirectHttpStatus = statusCode
                if (statusCode == 429) {
                    lastHttp429AtMs = System.currentTimeMillis()
                }
                if (statusCode in 200..299) {
                    val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                    JSONObject(responseText)
                } else {
                    val errSnippet = try {
                        conn.errorStream?.let { errStream ->
                            BufferedReader(InputStreamReader(errStream, Charsets.UTF_8)).use { it.readText() }
                        }?.replace(Regex("\\s+"), " ")?.take(300).orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    Log.w(TAG, "Direct Gemini POST ($model) failed with HTTP $statusCode: $errSnippet")
                    null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Direct Gemini POST ($model) exception: ${e.message}")
                null
            } finally {
                if (conn != null) {
                    activeHttpConnections.remove(conn)
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        private fun normalizeChatLanguageTag(raw: String, incomingMessage: String): String {
            val lower = raw.trim().lowercase(Locale.ROOT)
            if (lower.contains("beng") || lower.startsWith("bn")) return "benglish"
            if (lower.contains("eng") || lower.startsWith("en")) return "english"
            if (lower.contains("hing") || lower.startsWith("hi")) return "hinglish"

            val msgLower = incomingMessage.lowercase(Locale.ROOT)
            val hasBengaliScript = incomingMessage.any { it in '\u0980'..'\u09FF' }
            val hasDevanagariScript = incomingMessage.any { it in '\u0900'..'\u097F' }
            if (hasBengaliScript || Regex("\\b(kemon|achis|acho|korcho|korchi|kothay|bhalo|tumi|tui|amar|tomar|dada|didi|hyang|ekhon|ektu|bolchi|korbo)\\b").containsMatchIn(msgLower)) {
                return "benglish"
            }
            if (hasDevanagariScript || Regex("\\b(kya|kahan|kaise|kaisa|bhai|yaar|haan|nahi|theek|abhi|batao|bolo|kab|kar|raha|rahe|hoon|hain)\\b").containsMatchIn(msgLower)) {
                return "hinglish"
            }
            return "english"
        }

        private fun enforceRomanizedChatReply(
            rawReply: String,
            lang: String,
            senderName: String,
            config: UserPersonalizationConfig
        ): String {
            val cleaned = rawReply.replace(Regex("\\s+"), " ").trim()
            val hasNonRomanIndic = cleaned.any { it in '\u0900'..'\u0DFF' }
            if (cleaned.isNotEmpty() && !hasNonRomanIndic) {
                return cleaned
            }
            val cleanSender = senderName.trim().ifEmpty { "friend" }
            return when (lang) {
                "benglish" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} ekhon ektu busy achen. Ami onar assistant ${config.assistantName} bolchi—apnar message ta dekhe nilam, uni free holei apnake reply korben."
                "english" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} is away from the phone right now. I'm ${config.assistantName}, their assistant—I've seen your message and they'll reply shortly."
                else ->
                    "Hi $cleanSender, ${config.formattedUserTitle} abhi thoda busy hain. Main unka assistant ${config.assistantName} bol raha hoon—aapka message dekh liya hai, woh free hote hi aapko reply kar denge."
            }
        }

        private fun analyzeChatMessageDirectGemini(
            config: UserPersonalizationConfig,
            appPackage: String,
            appLabel: String,
            senderName: String,
            incomingMessage: String,
            conversationHistory: List<String>,
            previousJarvisReplies: List<String>,
            screenContext: List<String>,
            apiKey: String
        ): MessageAnalysisResult? {
            if (apiKey.isBlank()) return null
            val historyText = if (conversationHistory.isEmpty()) "(No prior messages)" else conversationHistory.takeLast(12).joinToString("\n")
            val screenText = if (screenContext.isEmpty()) "" else "\nScreen context:\n" + screenContext.takeLast(10).joinToString("\n")
            val prevText = if (previousJarvisReplies.isEmpty()) "" else "\nAvoid repeating these recent JARVIS replies:\n" + previousJarvisReplies.takeLast(5).joinToString("\n")

            val customBusyNote = config.customBusyMessage.trim()
            val sysPrompt = buildString {
                append("You are ${config.assistantName}, the deeply intelligent, emotionally perceptive autonomous messaging brain for ${config.formattedUserTitle}.\n")
                append("1. ANALYZE FIRST: Inspect the incoming message, conversation history, and any open screen context to infer intent, urgency (low|normal|urgent), relationship (friend|family|work|unknown), shouldSkip (true ONLY for group chatter, OTPs, bank/delivery bots, promos, story/status likes, or pure message emoji reactions like 'Liked a message' / 'Reacted ❤️ to ...'; NEVER skip genuine text replies to a story or status), and detectedLanguage (strictly hinglish|benglish|english).\n")
                append("2. STRICT ROMAN SCRIPT ONLY: NEVER output Devanagari, Bengali, or any non-Latin Indic script. Every replyText MUST be 100% Roman script (Hinglish, Benglish, or English).\n")
                append("3. SMART ADAPTIVE REPLY: Directly address what the sender specifically asked/said. Casual and warm for friends/family; polite and clear as ${config.assistantName} on behalf of ${config.formattedUserTitle} for work/unknown. Keep reply 1-2 concise chat sentences (max 240 chars).\n")
                if (customBusyNote.isNotEmpty()) {
                    append("4. USER BUSY CONTEXT: Incorporate this user status naturally when appropriate: \"$customBusyNote\".\n")
                }
                append("Return STRICT JSON: {\"shouldSkip\":false,\"skipReason\":\"\",\"intent\":\"...\",\"urgency\":\"low|normal|urgent\",\"relationship\":\"friend|family|work|unknown\",\"detectedLanguage\":\"hinglish|benglish|english\",\"replyText\":\"...\"}")
            }

            val userPrompt = buildString {
                append("App: $appLabel ($appPackage) | Sender: $senderName\n")
                append("Recent history:\n$historyText")
                append(screenText)
                append(prevText)
                append("\n\nLatest incoming message to analyze and reply to:\n$incomingMessage")
            }

            for (model in com.jarvis.assistant.voice.AssistantPersonality.CHAT_MODEL_CANDIDATES) {
                val body = JSONObject().apply {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", sysPrompt)))
                    })
                    put("contents", JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                        }
                    ))
                    put("generationConfig", JSONObject().apply {
                        put("responseMimeType", "application/json")
                        put("temperature", 0.5)
                    })
                }
                val res = executeDirectGeminiPost(
                    model = model,
                    body = body,
                    apiKey = apiKey,
                    readTimeoutMs = 9_500,
                    respectCallAbort = false
                ) ?: continue
                val rawText = extractNonThoughtText(res)
                if (rawText.isEmpty()) continue
                val parsed = try {
                    val cleaned = rawText.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    JSONObject(cleaned)
                } catch (_: Exception) {
                    null
                } ?: continue

                val shouldSkip = parsed.optBoolean("shouldSkip", false)
                val skipReason = parsed.optString("skipReason", "").trim()
                val lang = normalizeChatLanguageTag(parsed.optString("detectedLanguage", ""), incomingMessage)
                val intent = parsed.optString("intent", "general message").trim().ifEmpty { "general message" }
                val urgencyRaw = parsed.optString("urgency", "normal").trim().lowercase(Locale.ROOT)
                val urgency = if (urgencyRaw == "urgent" || urgencyRaw == "low") urgencyRaw else "normal"
                val relRaw = parsed.optString("relationship", "unknown").trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else "unknown"
                val rawReply = parsed.optString("replyText", "").trim()
                if (!shouldSkip && rawReply.isEmpty()) continue
                val safeReply = if (shouldSkip) "" else enforceRomanizedChatReply(rawReply, lang, senderName, config)
                return MessageAnalysisResult(
                    replyText = safeReply,
                    detectedLanguage = lang,
                    intent = intent,
                    urgency = urgency,
                    relationship = relationship,
                    shouldSkip = shouldSkip,
                    skipReason = skipReason
                )
            }
            return null
        }

        @JvmStatic
        suspend fun analyzeAndGenerateSmartChatReply(
            config: UserPersonalizationConfig,
            appPackage: String,
            appLabel: String,
            senderName: String,
            incomingMessage: String,
            conversationHistory: List<String> = emptyList(),
            previousJarvisReplies: List<String> = emptyList(),
            screenContext: List<String> = emptyList(),
            isGroupConversation: Boolean = false,
            context: Context? = null
        ): MessageAnalysisResult {
            if (JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification(senderName, incomingMessage)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = "english",
                    intent = "reaction_or_story_like",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Story/status like or message emoji reaction ignored"
                )
            }
            val ctx = context ?: INSTANCE?.appContext

            // Fast-path: When a Gemini API key is configured, call Direct Gemini REST FIRST
            // so background replies never stall for 15-20s on unreachable preview backend URLs.
            val apiKey = resolveConfiguredGeminiApiKey(ctx)
            if (apiKey.isNotBlank()) {
                val direct = analyzeChatMessageDirectGemini(
                    config = config,
                    appPackage = appPackage,
                    appLabel = appLabel,
                    senderName = senderName,
                    incomingMessage = incomingMessage,
                    conversationHistory = conversationHistory,
                    previousJarvisReplies = previousJarvisReplies,
                    screenContext = screenContext,
                    apiKey = apiKey
                )
                if (direct != null) {
                    return direct
                }
            }

            val historyArr = JSONArray()
            conversationHistory.takeLast(12).forEach { historyArr.put(it) }
            val prevRepliesArr = JSONArray()
            previousJarvisReplies.takeLast(6).forEach { prevRepliesArr.put(it) }
            val screenArr = JSONArray()
            screenContext.takeLast(12).forEach { screenArr.put(it) }

            val payload = JSONObject().apply {
                put("userName", config.userName)
                put("userHonorific", config.userHonorific)
                put("assistantName", config.assistantName)
                put("appPackage", appPackage)
                put("appLabel", appLabel)
                put("senderName", senderName)
                put("incomingMessage", incomingMessage)
                put("conversationHistory", historyArr)
                put("previousJarvisReplies", prevRepliesArr)
                put("screenContext", screenArr)
                put("isGroupConversation", isGroupConversation)
                if (config.customBusyMessage.isNotBlank()) {
                    put("customBusyMessage", config.customBusyMessage.trim())
                }
            }

            val cloud = postJsonWithRetry("/api/autopilot/chat-reply", payload, ctx, readTimeoutMs = 8_500, respectCallAbort = false)
            if (cloud != null && cloud.optBoolean("ok", false)) {
                val shouldSkip = cloud.optBoolean("shouldSkip", false)
                val skipReason = cloud.optString("skipReason", "").trim()
                val lang = normalizeChatLanguageTag(cloud.optString("detectedLanguage", ""), incomingMessage)
                val intent = cloud.optString("intent", "general message").trim().ifEmpty { "general message" }
                val urgencyRaw = cloud.optString("urgency", "normal").trim().lowercase(Locale.ROOT)
                val urgency = if (urgencyRaw == "urgent" || urgencyRaw == "low") urgencyRaw else "normal"
                val relRaw = cloud.optString("relationship", "unknown").trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else "unknown"
                if (shouldSkip) {
                    return MessageAnalysisResult(
                        replyText = "",
                        detectedLanguage = lang,
                        intent = intent,
                        urgency = urgency,
                        relationship = relationship,
                        shouldSkip = true,
                        skipReason = skipReason.ifEmpty { "Filtered as automated or non-personal message" }
                    )
                }
                val rawReply = cloud.optString("replyText", "").trim()
                if (rawReply.isNotEmpty()) {
                    return MessageAnalysisResult(
                        replyText = enforceRomanizedChatReply(rawReply, lang, senderName, config),
                        detectedLanguage = lang,
                        intent = intent,
                        urgency = urgency,
                        relationship = relationship,
                        shouldSkip = false,
                        skipReason = ""
                    )
                }
            }

            // Strictly Romanized local offline fallback (zero Devanagari / Bengali Unicode)
            val fallbackLang = normalizeChatLanguageTag("", incomingMessage)
            val lower = incomingMessage.lowercase(Locale.ROOT)
            val isUrgent = lower.contains("urgent") || lower.contains("jaldi") || lower.contains("emergency") || lower.contains("taratari")
            val isFriendly = Regex("\\b(bhai|yaar|bro|dude|dada|didi|bhalo|kemon|kahan|kya haal)\\b").containsMatchIn(lower)
            val cleanSender = senderName.trim().ifEmpty { "friend" }
            val customBusy = config.customBusyMessage.trim()
            val fallbackReply = when {
                customBusy.isNotEmpty() -> enforceRomanizedChatReply(
                    "Hi $cleanSender, this is ${config.assistantName} for ${config.formattedUserTitle}. $customBusy",
                    fallbackLang,
                    senderName,
                    config
                )
                fallbackLang == "benglish" && isFriendly ->
                    "Hey $cleanSender! ${config.userName} ekhon phone er kache nei, ami ${config.assistantName} bolchi—tor message ta dekhe nilam, free holei toke ping korbe."
                fallbackLang == "benglish" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} ekhon ektu busy achen. Ami onar assistant ${config.assistantName}—apnar message ta note kore nilam, uni free holei reply korben."
                fallbackLang == "english" && isFriendly ->
                    "Hey $cleanSender! ${config.userName} is away from the phone right now—this is ${config.assistantName}. Got your message and I'll make sure they reply as soon as they're free!"
                fallbackLang == "english" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} is currently away from the phone. I'm ${config.assistantName}, their assistant—I've noted your message and they will get back to you shortly."
                isFriendly ->
                    "Hey $cleanSender! ${config.userName} abhi thoda busy hai, main ${config.assistantName} bol raha hoon—tera message dekh liya hai, woh free hote hi tujhe reply karega!"
                else ->
                    "Hi $cleanSender, ${config.formattedUserTitle} abhi thoda busy hain. Main unka assistant ${config.assistantName} bol raha hoon—aapka message dekh liya hai, woh free hote hi aapko reply kar denge."
            }
            return MessageAnalysisResult(
                replyText = fallbackReply,
                detectedLanguage = fallbackLang,
                intent = if (isUrgent) "urgent message" else "incoming message",
                urgency = if (isUrgent) "urgent" else "normal",
                relationship = if (isFriendly) "friend" else "unknown",
                shouldSkip = false,
                skipReason = ""
            )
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
            val result = analyzeAndGenerateSmartChatReply(
                config = config,
                appPackage = appPackage,
                appLabel = appPackage,
                senderName = senderName,
                incomingMessage = incomingMessage,
                conversationHistory = conversationHistory,
                context = context
            )
            return if (result.shouldSkip) "" else result.replyText
        }

        private suspend fun postJsonWithRetry(
            path: String,
            body: JSONObject,
            context: Context? = null,
            readTimeoutMs: Int = 7_500,
            respectCallAbort: Boolean = true
        ): JSONObject? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val backoffDelaysMs = longArrayOf(0L, 280L, 650L)
            for (delayMs in backoffDelaysMs) {
                if (respectCallAbort && callAborted.get()) return null
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                if (respectCallAbort && callAborted.get()) return null
                val res = executeHttpPost(
                    baseUrl = baseUrl,
                    path = path,
                    body = body,
                    context = context,
                    connectTimeoutMs = 3_800,
                    readTimeoutMs = readTimeoutMs,
                    respectCallAbort = respectCallAbort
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
            readTimeoutMs: Int = 7_500,
            respectCallAbort: Boolean = true
        ): JSONObject? {
            if (respectCallAbort && callAborted.get()) return null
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
                if (respectCallAbort) {
                    activeHttpConnections.add(conn)
                    if (callAborted.get()) return null
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
                if (respectCallAbort && callAborted.get()) return null
                val statusCode = conn.responseCode
                lastBackendHttpStatus = statusCode
                if (statusCode == 429) {
                    lastHttp429AtMs = System.currentTimeMillis()
                }
                if (statusCode in 200..299) {
                    val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                    JSONObject(responseText)
                } else {
                    Log.w(TAG, "Backend POST ($path) failed with HTTP $statusCode")
                    null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Backend POST ($path) exception: ${e.message}")
                null
            } finally {
                if (conn != null) {
                    activeHttpConnections.remove(conn)
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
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
            val title = config.formattedUserTitle
            return when (emotion) {
                CallerEmotionCategory.URGENT_PANICKED -> when {
                    isBengali -> "Chinta korben na, ami bujhte parchi bishoyta khub joruri. Ami ekhoni $title-ke urgent alert pathacchi."
                    isEnglish -> "Please don't worry, I understand this is urgent. I am flagging your message as top priority for $title right now."
                    else -> "Aap bilkul chinta mat kijiye, main samajh sakta hoon ki baat bahut zaruri hai. Main abhi turant $title ko high-priority alert bhej raha hoon."
                }
                CallerEmotionCategory.ANGRY_FRUSTRATED -> when {
                    isBengali -> "Oshubidhar jonno ami antorikbhabe dukkhito. Ami apnar call-ta shobcheye joruri hishebe note kore rakhchi jate $title firei shobar aage apnake call koren."
                    isEnglish -> "I sincerely apologize for the inconvenience. I have marked your call as urgent so $title contacts you first thing upon returning."
                    else -> "Asuvidha ke liye main dil se maafi chahta hoon. Maine aapki baat ko sabse upar note kar liya hai taaki $title aate hi sabse pehle aapse baat karein."
                }
                CallerEmotionCategory.SPAM_TELEMARKETING -> when {
                    isBengali -> "Totther jonno dhonnobad, ei muhurte $title-er kono notun promotional offer-er proyojon nei."
                    isEnglish -> "Thank you for the information. $title is not looking for new promotional offers right now. Have a good day."
                    else -> "Jankari ke liye dhanyavaad, abhi $title ko kisi naye promotional offer ki zarurat nahi hai."
                }
                CallerEmotionCategory.FORMAL_BUSINESS -> when {
                    isBengali -> "Dhonnobad, ami apnar barta ebong byabshar puro biboron $title-er jonno shundorbhabe note kore niyechi."
                    isEnglish -> "Thank you, I have recorded your message and business details accurately for $title."
                    else -> "Dhanyavaad, maine aapka sandesh aur poori jankari $title ke liye spasht roop se record kar li hai."
                }
                CallerEmotionCategory.CASUAL_FRIENDLY -> when {
                    isBengali -> "Thik ache, ami apnar kotha-ta record kore niyechi. $title firlei apnake call korben."
                    isEnglish -> "Got it! I have recorded your message for $title."
                    else -> "Ji bilkul, maine aapki poori baat record kar li hai. $title free hote hi aapse baat kar lenge."
                }
            }
        }
    }
}
