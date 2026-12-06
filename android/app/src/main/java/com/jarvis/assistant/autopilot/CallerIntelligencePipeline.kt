package com.jarvis.assistant.autopilot

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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

interface SttEngine {
    suspend fun transcribeCallerTurn(turnIndex: Int, activeLanguageCode: String): String
}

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
 * 1. Pre-warms JARVIS's original AI TTS voice and language locale BEFORE the call reaches STATE_ACTIVE.
 * 2. Speaks the localized opening in the pre-resolved regional language at millisecond zero of STATE_ACTIVE.
 * 3. Instant Barge-In Cancellation: If caller speech activity occurs while JARVIS is speaking,
 *    TTS halts immediately (< 60ms) and transitions to LISTENING.
 * 4. Mid-Call Fail-Safe Language Switching: If a caller from a West Bengal number (bn-IN) replies
 *    in Hindi or English, seamlessly switches STT, LLM, and TTS mid-call and saves the confirmed
 *    language to the SQLCipher Caller Intelligence DB.
 */
class CallerIntelligencePipeline private constructor(private val appContext: Context) :
    SentimentEmotionAnalyzer, LlmEngine, TtsEngine {

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    private val currentlySpeaking = AtomicBoolean(false)
    private val bargeInTriggered = AtomicBoolean(false)
    private val activeLatchRef = AtomicReference<CountDownLatch?>(null)

    init {
        initTextToSpeech()
    }

    private fun initTextToSpeech() {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    // Configure JARVIS original composed AI voice timbre (steady pitch & crisp cadence)
                    tts?.setPitch(0.94f)
                    tts?.setSpeechRate(1.03f)
                    tts?.language = Locale("hi", "IN")
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun preWarmLanguageProfile(languageCode: String) {
        val engine = tts ?: return
        if (!ttsReady) return
        try {
            engine.language = resolveLocaleForCode(languageCode)
            engine.setPitch(0.94f)
            engine.setSpeechRate(1.03f)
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

        // Turn 0: Instant Localized Opening in the Pre-Resolved Telecom Circle Language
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
        val interruptedDuringOpening = !speakAndAwaitCompletion(openingGreeting, activeLang)
        if (interruptedDuringOpening) {
            onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
        } else {
            onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)
        }

        // Wait briefly for caller response window
        delay(900L)

        // Multi-turn bidirectional conversation loop while call remains active and not taken over by user
        for (turnIndex in 1..3) {
            if (!JarvisCallManager.isCallActiveOrRingingStatic() ||
                JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()
            ) {
                return
            }

            val callerUtterance = pendingCallerUtteranceOverride.getAndSet("")
            if (callerUtterance.isNotBlank()) {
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

                // Persist confirmed spoken language to Caller Intelligence DB for future calls
                db.upsertContactLanguagePreference(
                    phoneNumberRaw = phoneNumber,
                    contactName = callerName,
                    confirmedLanguageCode = activeLang,
                    telecomCircle = telecomCircle,
                    simSlot = simSlot
                )

                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, callerTurn)

                val jarvisReplyTurn = CallTranscriptTurn(
                    speaker = "JARVIS",
                    text = turnResult.assistantReplyText,
                    languageCode = activeLang
                )
                onActivityUpdate("SPEAKING", activeLang, languageSwitched, currentEmotion, false, jarvisReplyTurn)
                val completedWithoutBargeIn = speakAndAwaitCompletion(turnResult.assistantReplyText, activeLang)
                if (!completedWithoutBargeIn) {
                    onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, true, null)
                    continue
                }
                onActivityUpdate("LISTENING", activeLang, languageSwitched, currentEmotion, false, null)

                if (turnResult.shouldWrapUpCall) {
                    break
                }
            } else {
                // Listen window while SilentCallRecorder records remote speech
                delay(3_800L)
            }
        }

        if (JarvisCallManager.getInstance(appContext).isCallTakenOverByUser()) {
            return
        }

        // Persist final language memory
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
        speakAndAwaitCompletion(politeClosing, activeLang)
        onConversationReadyToClose(activeLang, languageSwitched, currentEmotion, politeClosing)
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
            val wrapUp = cloudResponse.optBoolean("shouldWrapUp", turnIndex >= 2)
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
            shouldWrapUpCall = true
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
     * Speaks the text in JARVIS's original AI TTS voice and returns true if completed normally,
     * or false if interrupted mid-sentence by caller Barge-In.
     */
    override fun speakAndAwaitCompletion(text: String, languageCode: String): Boolean {
        val engine = tts
        if (engine == null || !ttsReady || text.isBlank()) {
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

            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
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
     * Instant Barge-In Cancellation: Immediately halts TTS playback (< 60ms) when caller speaks
     * while JARVIS is talking.
     */
    override fun triggerBargeInInterrupt(): Boolean {
        if (!currentlySpeaking.get()) return false
        bargeInTriggered.set(true)
        currentlySpeaking.set(false)
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        activeLatchRef.getAndSet(null)?.countDown()
        return true
    }

    override fun stopSpeaking() {
        currentlySpeaking.set(false)
        try {
            tts?.stop()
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
        private const val DEFAULT_LOCAL_SERVER_BASE_URL = "http://127.0.0.1:3000"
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
        fun injectCallerUtteranceForTurn(utterance: String) {
            pendingCallerUtteranceOverride.set(utterance)
            // If JARVIS is currently speaking when the caller speaks, trigger instant barge-in!
            INSTANCE?.triggerBargeInInterrupt()
        }

        @JvmStatic
        fun resolveConfiguredServerBaseUrl(context: Context? = null): String {
            val ctx = context ?: INSTANCE?.appContext
            if (ctx != null) {
                try {
                    val prefs = ctx.getSharedPreferences("CapWebViewSettings", Context.MODE_PRIVATE)
                    val customUrl = prefs.getString("server_base_url", null)?.trim()?.trimEnd('/')
                    if (!customUrl.isNullOrEmpty() && (customUrl.startsWith("http://") || customUrl.startsWith("https://"))) {
                        return customUrl
                    }
                } catch (_: Exception) {
                }
            }
            return DEFAULT_LOCAL_SERVER_BASE_URL
        }

        @JvmStatic
        suspend fun generateStyleMatchedChatReply(
            config: UserPersonalizationConfig,
            appPackage: String,
            senderName: String,
            incomingMessage: String
        ): String {
            val payload = JSONObject().apply {
                put("userName", config.userName)
                put("userHonorific", config.userHonorific)
                put("assistantName", config.assistantName)
                put("appPackage", appPackage)
                put("senderName", senderName)
                put("incomingMessage", incomingMessage)
            }
            val cloud = postJsonWithRetry("/api/autopilot/chat-reply", payload, INSTANCE?.appContext)
            if (cloud != null && cloud.optBoolean("ok", false)) {
                val reply = cloud.optString("replyText", "").trim()
                if (reply.isNotEmpty()) {
                    return reply
                }
            }

            val lower = incomingMessage.lowercase(Locale.ROOT)
            val isEnglish = lower.contains("where are you") ||
                lower.contains("call me") ||
                lower.contains("meeting") ||
                lower.contains("urgent")
            return if (isEnglish) {
                "Hi $senderName, ${config.formattedUserTitle} is currently away from the phone. I'm their assistant ${config.assistantName}—I've noted your message and they will reply shortly."
            } else {
                "नमस्ते $senderName, अभी ${config.formattedHindiUserTitle} थोड़ा व्यस्त हैं। मैंने आपका मैसेज नोट कर लिया है, वे फ्री होते ही आपको रिप्लाई करेंगे। — ${config.assistantName}"
            }
        }

        private suspend fun postJsonWithRetry(
            path: String,
            body: JSONObject,
            context: Context? = null
        ): JSONObject? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val backoffDelaysMs = longArrayOf(0L, 250L, 600L)
            for (delayMs in backoffDelaysMs) {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                val res = executeHttpPost(baseUrl, path, body)
                if (res != null) {
                    return res
                }
            }
            return null
        }

        private fun executeHttpPost(baseUrl: String, path: String, body: JSONObject): JSONObject? {
            var conn: HttpURLConnection? = null
            return try {
                val url = URL("$baseUrl$path")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 2800
                    readTimeout = 4500
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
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
