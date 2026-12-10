package com.jarvis.assistant.autoreply

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class MessageAnalysisResult(
    val replyText: String,
    val detectedLanguage: String, // "hinglish" | "benglish" | "english"
    val intent: String,
    val urgency: String, // "low" | "normal" | "urgent"
    val relationship: String, // "friend" | "family" | "work" | "unknown"
    val shouldSkip: Boolean = false,
    val skipReason: String = "",
    val decision: String = "AUTO_SEND", // "IGNORE" | "DRAFT_ONLY" | "AUTO_SEND"
    val confidence: Float = 0.85f,
    val riskFlags: List<String> = emptyList(),
    val triageReason: String = ""
)

/**
 * Multilingual Message Auto-Reply Brain & In-App Gemini AI Voice Playback Pipeline.
 *
 * - Analyzes incoming messaging notifications and generates Roman-script (Hinglish, Benglish, English)
 *   style-matched replies for Message Auto-Reply.
 * - Speaks in-app JARVIS replies via Gemini TTS (AudioTrack over `USAGE_ASSISTANT`) with offline
 *   Android `TextToSpeech` fallback strictly when disconnected from the internet.
 */
class CallerIntelligencePipeline private constructor(private val appContext: Context) {

    @Volatile
    private var fallbackTts: TextToSpeech? = null
    @Volatile
    private var fallbackTtsReady: Boolean = false
    private val currentlySpeaking = AtomicBoolean(false)
    private val playbackCancelled = AtomicBoolean(false)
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

    fun preWarmLanguageProfile(languageCode: String) {
        val engine = fallbackTts ?: return
        if (!fallbackTtsReady) return
        try {
            engine.language = resolveLocaleForCode(languageCode)
            engine.setPitch(0.95f)
            engine.setSpeechRate(1.02f)
        } catch (_: Exception) {
        }
    }

    /**
     * Speaks text in JARVIS's Gemini AI voice (direct Gemini TTS REST or backend `/api/tts` -> AudioTrack).
     * Android `TextToSpeech` is used strictly when the device is offline.
     */
    fun speakAndAwaitCompletion(
        text: String,
        languageCode: String,
        @Suppress("UNUSED_PARAMETER") forInAppAssistant: Boolean = true
    ): Boolean {
        val cleanText = normalizeTextForSpeech(text, maxChars = 650)
        if (cleanText.isEmpty()) return false

        playbackCancelled.set(false)
        currentlySpeaking.set(true)

        try {
            var geminiWav = fetchGeminiTtsWavSync(
                cleanText,
                languageCode,
                appContext
            )
            if ((geminiWav == null || geminiWav.size <= 44) &&
                !playbackCancelled.get() &&
                isNetworkAvailable(appContext) &&
                !isInHttp429Cooldown()
            ) {
                try {
                    Thread.sleep(240L)
                } catch (_: InterruptedException) {
                    currentlySpeaking.set(false)
                    return false
                }
                if (!playbackCancelled.get()) {
                    geminiWav = fetchGeminiTtsWavSync(
                        cleanText,
                        languageCode,
                        appContext
                    )
                }
            }

            if (playbackCancelled.get()) {
                currentlySpeaking.set(false)
                return false
            }

            if (geminiWav != null && geminiWav.size > 44) {
                lastVoiceDiagnosticMessage = ""
                if (playWavBytesInApp(wavBytes = geminiWav)) {
                    return true
                }
                if (playbackCancelled.get()) {
                    return false
                }
            }

            if (isNetworkAvailable(appContext)) {
                val diag = lastVoiceDiagnosticMessage.ifBlank {
                    buildVoiceFailureDiagnostic(appContext)
                }
                lastVoiceDiagnosticMessage = diag
                Log.w(TAG, "Gemini TTS failed while online ($diag); falling back cleanly.")
                currentlySpeaking.set(false)
                return false
            }
        } catch (err: Exception) {
            Log.w(TAG, "Gemini TTS error: ${err.message}")
            if (isNetworkAvailable(appContext)) {
                lastVoiceDiagnosticMessage = "Gemini voice error: ${err.message ?: "network error"}"
                currentlySpeaking.set(false)
                return false
            }
        }

        return speakWithOfflineFallbackTts(cleanText, languageCode)
    }

    private fun playWavBytesInApp(wavBytes: ByteArray): Boolean {
        if (playbackCancelled.get()) {
            currentlySpeaking.set(false)
            return false
        }

        var track: AudioTrack? = null
        val assistantFocus = com.jarvis.assistant.voice.AssistantAudioFocusController.getInstance(appContext)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        return try {
            assistantFocus.acquire("gemini_tts_inapp")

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
                return false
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
                return false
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
            var totalBytesWritten = 0

            while (offset < end && !playbackCancelled.get() && currentlySpeaking.get()) {
                val toWrite = minOf(chunkBytes, end - offset)
                val written = track.write(wavBytes, offset, toWrite)
                if (written <= 0) break
                totalBytesWritten += written
                offset += written
            }

            if (!playbackCancelled.get() && currentlySpeaking.get() && totalBytesWritten > 0) {
                val tailWaitMs = ((minBuf.toDouble() / (sampleRate * 2.0)) * 1000.0).toLong().coerceIn(120L, 450L)
                try {
                    Thread.sleep(tailWaitMs)
                } catch (_: InterruptedException) {
                }
            }

            !playbackCancelled.get() && totalBytesWritten > 0
        } catch (_: Exception) {
            false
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
            assistantFocus.release("gemini_tts_inapp")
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
            return false
        }
        return try {
            playbackCancelled.set(false)
            currentlySpeaking.set(true)
            engine.language = resolveLocaleForCode(languageCode)
            val utteranceId = "jarvis_inapp_${UUID.randomUUID()}"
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
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            val dynamicTimeoutSec = (9L + (text.length / 22L)).coerceIn(10L, 22L)
            latch.await(dynamicTimeoutSec, TimeUnit.SECONDS)
            currentlySpeaking.set(false)
            activeLatchRef.set(null)
            !playbackCancelled.get()
        } catch (_: Exception) {
            currentlySpeaking.set(false)
            activeLatchRef.set(null)
            true
        }
    }

    fun stopSpeaking() {
        playbackCancelled.set(true)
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

    private fun resolveLocaleForCode(languageCode: String): Locale {
        val lower = languageCode.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("bn") -> Locale("bn", "IN")
            lower.startsWith("en") -> Locale("en", "IN")
            else -> Locale("hi", "IN")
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

        private val activeHttpConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
        @Volatile
        private var lastVoiceDiagnosticMessage: String = ""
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
                return "No internet connection for Gemini voice."
            }
            val hasCustomKey = resolveConfiguredGeminiApiKey(context).isNotEmpty()
            return when {
                hasCustomKey && lastDirectHttpStatus in listOf(400, 401, 403) ->
                    "Gemini API key rejected (HTTP $lastDirectHttpStatus). Check your API key in Settings."
                hasCustomKey && lastDirectHttpStatus == 429 ->
                    "Gemini API rate limit hit (HTTP 429). Retry shortly or check quota."
                !hasCustomKey && lastBackendHttpStatus in listOf(401, 403, 302) ->
                    "Cloud voice endpoint requires authentication (HTTP $lastBackendHttpStatus). Add your Gemini API key in Settings."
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
            context: Context
        ): ByteArray? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val voiceName = resolveConfiguredVoiceName(context)
            val apiKey = resolveConfiguredGeminiApiKey(context)
            val hasCustomKey = apiKey.isNotEmpty()

            if (hasCustomKey) {
                val directWav = fetchGeminiTtsDirectRest(text, voiceName, apiKey)
                if (directWav != null && directWav.size > 44) {
                    lastVoiceDiagnosticMessage = ""
                    return directWav
                }
            }

            val payload = JSONObject().apply {
                put("text", text)
                put("voiceName", voiceName)
                put("language", languageCode)
                put("styleMode", "assistant")
            }
            val maxBackendAttempts = if (hasCustomKey) 0 else 1
            for (attempt in 0..maxBackendAttempts) {
                val res = executeHttpPost(
                    baseUrl = baseUrl,
                    path = "/api/tts",
                    body = payload,
                    context = context,
                    connectTimeoutMs = 4_000,
                    readTimeoutMs = 11_000
                )
                val audioB64 = res?.optString("audio", "")?.trim() ?: ""
                if (audioB64.length > 64) {
                    val decoded = try {
                        Base64.decode(audioB64, Base64.DEFAULT)
                    } catch (_: Exception) {
                        null
                    }
                    if (decoded != null && decoded.size > 44) {
                        lastVoiceDiagnosticMessage = ""
                        return decoded
                    }
                }
                if (attempt < maxBackendAttempts) {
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

        @JvmStatic
        fun normalizeTextForSpeech(rawText: String, maxChars: Int = 650): String {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return ""
            var cleaned = trimmed
                .replace(Regex("```[\\s\\S]*?```"), ", code snippet, ")
                .replace(Regex("\\[([^\\]]+)\\]\\(https?://[^)]+\\)"), "$1")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("https?://\\S+"), " link ")
                .replace(Regex("(?m)^\\s*[-+*•]\\s+"), "")
                .replace(Regex("[*_#>`|~]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.isEmpty()) {
                cleaned = "Here is the response on your screen."
            }
            if (cleaned.length <= maxChars) return cleaned
            val sliced = cleaned.take(maxChars)
            val lastStop = maxOf(
                sliced.lastIndexOf(". "),
                sliced.lastIndexOf("! "),
                sliced.lastIndexOf("? "),
                sliced.lastIndexOf(", ")
            )
            if (lastStop > maxChars / 2) {
                return sliced.substring(0, lastStop + 1).trim()
            }
            val lastSpace = sliced.lastIndexOf(' ')
            return if (lastSpace > maxChars / 2) {
                sliced.substring(0, lastSpace).trim()
            } else {
                sliced.trim()
            }
        }

        private fun fetchGeminiTtsDirectRest(
            text: String,
            voiceName: String,
            apiKey: String
        ): ByteArray? {
            val models = com.jarvis.assistant.voice.AssistantPersonality.TTS_MODEL_CANDIDATES
            val cleanSpokenText = normalizeTextForSpeech(text, maxChars = 650)
            if (cleanSpokenText.isEmpty()) return null
            val safeVoice = com.jarvis.assistant.voice.AssistantPersonality.sanitizePrebuiltVoiceName(voiceName)

            for (model in models) {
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
                    readTimeoutMs = 15_000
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

        private fun executeDirectGeminiPost(
            model: String,
            body: JSONObject,
            apiKey: String,
            connectTimeoutMs: Int = 4_000,
            readTimeoutMs: Int = 10_000
        ): JSONObject? {
            if (apiKey.isBlank()) return null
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
                activeHttpConnections.add(conn)
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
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

        @JvmStatic
        fun normalizeChatLanguageTag(raw: String, incomingMessage: String): String {
            return AutoReplyHyperContextEngine.detectLanguageAndScript(incomingMessage, raw)
        }

        @JvmStatic
        fun enforceScriptMatchedChatReply(
            rawReply: String,
            lang: String,
            senderName: String,
            config: UserPersonalizationConfig
        ): String {
            val cleaned = rawReply.replace(Regex("\\s+"), " ").trim()
            val senderIdentity = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(senderName)
            val romanAddr = senderIdentity.preferredAddressRoman
            val banglaAddr = senderIdentity.preferredAddressBangla
            val romanLead = if (romanAddr.isNotBlank()) "$romanAddr, " else ""
            val banglaLead = if (banglaAddr.isNotBlank()) "$banglaAddr, " else ""

            if (lang == "bangla") {
                val hasWrongIndicScript = cleaned.any { it in '\u0900'..'\u097F' || it in '\u0A00'..'\u0DFF' }
                val hasBengaliScript = cleaned.any { it in '\u0980'..'\u09FF' }
                if (cleaned.isNotEmpty() && hasBengaliScript && !hasWrongIndicScript) {
                    return cleaned
                }
                val banglaUser = if (config.userHonorific.equals("Ma'am", ignoreCase = true) ||
                    config.userHonorific.equals("Madam", ignoreCase = true)
                ) "ম্যাম" else "স্যার"
                return "${banglaLead}আমি ${config.assistantName} বলছি — আপনার মেসেজটা দেখেছি। $banglaUser এখন ফোন থেকে একটু দূরে আছেন, ফ্রি হলেই নিজে রিপ্লাই দেবেন।"
            }

            val hasNonRomanIndic = cleaned.any { it in '\u0900'..'\u0DFF' }
            if (cleaned.isNotEmpty() && !hasNonRomanIndic) {
                return cleaned
            }
            return when (lang) {
                "benglish" ->
                    "${romanLead}Ami ${config.assistantName} bolchi — tomar message ta dekhechi. ${config.formattedUserTitle} ekhon phone theke ektu dure achen, free holei nije reply deben."
                "english" ->
                    "${romanLead}This is ${config.assistantName} — I saw your message. ${config.formattedUserTitle} is away from the phone right now and will reply personally once free."
                else ->
                    "${romanLead}Main ${config.assistantName} bol raha hoon — aapka message dekh liya hai. ${config.formattedUserTitle} abhi phone se thoda door hain, free hote hi khud reply karenge."
            }
        }

        private val VALID_RISK_FLAGS = setOf(
            "MONEY_UPI",
            "OTP_SECURITY",
            "EMERGENCY",
            "COMMITMENT_PROMISE",
            "SENSITIVE_EMOTIONAL",
            "MEDIA_AMBIGUOUS",
            "MEDIA_ONLY",
            "LOW_SIGNAL_ACK",
            "BOT_SPAM",
            "EMOJI_ONLY"
        )

        /**
         * Zero-Leak Error Guard: Verifies that a candidate reply string is a clean human chat reply
         * and NEVER contains HTTP status codes, API errors, exceptions, timeouts, stack traces, or raw JSON.
         */
        @JvmStatic
        fun isSafeOutgoingReplyText(candidate: String?): Boolean {
            val text = candidate?.trim().orEmpty()
            if (text.length < 2 || text.length > 420) return false
            if (text.startsWith("{") || text.startsWith("[") || text.contains("\"reply_text\"") || text.contains("\"replyText\"")) {
                return false
            }
            val lower = text.lowercase(Locale.ROOT)
            val forbiddenPatterns = listOf(
                "http 4", "http 5", "status code", "exception", "java.lang.", "kotlin.",
                "sockettimeout", "timed out", "timeout", "api_key_invalid", "api key",
                "quota exceeded", "resource_exhausted", "rate limit", "gemini error",
                "internal server error", "bad gateway", "service unavailable", "nullpointer",
                "error:", "failed to generate", "unable to connect"
            )
            return forbiddenPatterns.none { lower.contains(it) }
        }

        /**
         * Resilient JSON object extractor that rescues valid JSON even when wrapped in markdown
         * fences or leading/trailing text so Gemini responses never silently drop to fallback.
         */
        @JvmStatic
        fun extractFirstJsonObject(rawText: String?): JSONObject? {
            val raw = rawText?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val unfenced = raw
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            try {
                return JSONObject(unfenced)
            } catch (_: Exception) {
            }
            val startIdx = unfenced.indexOf('{')
            if (startIdx < 0) return null
            var depth = 0
            var inString = false
            var escaped = false
            for (i in startIdx until unfenced.length) {
                val c = unfenced[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (c == '\\' && inString) {
                    escaped = true
                    continue
                }
                if (c == '"') {
                    inString = !inString
                    continue
                }
                if (!inString) {
                    if (c == '{') depth++
                    else if (c == '}') {
                        depth--
                        if (depth == 0) {
                            val candidate = unfenced.substring(startIdx, i + 1)
                            return try {
                                JSONObject(candidate)
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }
            }
            return null
        }

        /**
         * Deterministic local risk scanner that acts as a hard safety net alongside Gemini's risk_flags.
         */
        @JvmStatic
        @JvmOverloads
        fun detectDeterministicRiskFlags(
            senderName: String,
            message: String,
            @Suppress("UNUSED_PARAMETER") isGroupConversation: Boolean = false
        ): List<String> {
            val flags = LinkedHashSet<String>()
            val sLower = senderName.trim().lowercase(Locale.ROOT)
            val mLower = message.trim().lowercase(Locale.ROOT)
            val combined = "$sLower $mLower"

            // 0. Pure emoji messages & emoji-only replies -> strictly IGNORE (zero reply, zero draft)
            if (AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(message)) {
                flags.add("EMOJI_ONLY")
            }

            // 1. OTP / Security / Auth codes
            val hasOtpDigits = Regex("\\b\\d{4,8}\\b").containsMatchIn(mLower)
            val hasOtpWords = Regex("\\b(otp|verification code|security code|passcode|login code|auth code|cvv|pin|2fa|do not share)\\b")
                .containsMatchIn(mLower)
            if ((hasOtpDigits && hasOtpWords) || Regex("\\b(otp|cvv|password|passcode)\\b").containsMatchIn(mLower)) {
                flags.add("OTP_SECURITY")
            }

            // 2. Automated Bot / Promo / System Spam
            if (Regex("^[a-z]{2}-[a-z0-9]+$", RegexOption.IGNORE_CASE).matches(senderName.trim()) ||
                sLower.contains("noreply") || sLower.contains("no-reply") ||
                Regex("\\b(unsubscribe|flat \\d+%|coupon code|promo code|track your order|out for delivery|bill generated)\\b").containsMatchIn(combined)
            ) {
                flags.add("BOT_SPAM")
            }

            // 3. Money / UPI / Bank / Loan / Financial requests (strictly held as DRAFT_ONLY in Full Auto-Reply)
            if (Regex("\\b(upi|gpay|google pay|phonepe|paytm|bhim|bank transfer|account number|ifsc|send money|paisa|paise|rupees|rs\\.?\\s*\\d+|₹\\s*\\d+|udhar|loan|payment|qr code|refund|invoice)\\b")
                    .containsMatchIn(mLower)
            ) {
                flags.add("MONEY_UPI")
            }

            return flags.toList()
        }

        /**
         * Applies deterministic safety gates to produce the final 3-tier decision (`IGNORE`, `DRAFT_ONLY`, `AUTO_SEND`).
         * Policy in Full Auto-Reply:
         * - IGNORE: Blocked contacts, OTP/Security, Bots/Spam, Pure Emojis/Emoji Replies, or explicit IGNORE.
         * - DRAFT_ONLY: Strictly Money/UPI/Financial requests (`MONEY_UPI`).
         * - AUTO_SEND: All safe, genuine personal and work replies (no arbitrary confidence draft holds).
         */
        @JvmStatic
        fun applyConservativeTriageGating(
            rawDecision: String,
            rawConfidence: Float,
            modelRiskFlags: List<String>,
            deterministicRiskFlags: List<String>,
            replyText: String,
            @Suppress("UNUSED_PARAMETER") config: UserPersonalizationConfig,
            contactRuleMode: ContactAutoReplyRuleMode? = null
        ): Triple<String, Float, List<String>> {
            val mergedFlags = LinkedHashSet<String>()
            modelRiskFlags.map { it.trim().uppercase(Locale.ROOT) }
                .filter { it in VALID_RISK_FLAGS }
                .forEach { mergedFlags.add(it) }
            deterministicRiskFlags.map { it.trim().uppercase(Locale.ROOT) }
                .filter { it in VALID_RISK_FLAGS }
                .forEach { mergedFlags.add(it) }

            val clampedConf = rawConfidence.coerceIn(0f, 1f)
            val upperDecision = rawDecision.trim().uppercase(Locale.ROOT)

            // 1. Per-contact BLOCK rule or hard spam/OTP/pure-emoji/low-signal-ack/media-only flags -> always IGNORE
            if (contactRuleMode == ContactAutoReplyRuleMode.BLOCK ||
                mergedFlags.contains("OTP_SECURITY") ||
                mergedFlags.contains("BOT_SPAM") ||
                mergedFlags.contains("EMOJI_ONLY") ||
                mergedFlags.contains("LOW_SIGNAL_ACK") ||
                mergedFlags.contains("MEDIA_ONLY") ||
                upperDecision == "IGNORE"
            ) {
                return Triple("IGNORE", clampedConf, mergedFlags.toList())
            }

            // 2. Zero-Leak Error Check: if reply text is unsafe or empty, never AUTO_SEND
            if (!isSafeOutgoingReplyText(replyText)) {
                return Triple("IGNORE", 0f, mergedFlags.toList())
            }

            // 3. Strictly Money/UPI/Financial requests hold as DRAFT_ONLY even in FULL_AUTONOMOUS mode
            if (mergedFlags.contains("MONEY_UPI")) {
                return Triple("DRAFT_ONLY", clampedConf, mergedFlags.toList())
            }

            // 4. All other safe, validated personal/work replies auto-send directly (strip non-blocking draft flags)
            val nonBlockingFlags = mergedFlags.filter { it != "MONEY_UPI" }
            return Triple("AUTO_SEND", clampedConf.coerceAtLeast(0.84f), nonBlockingFlags)
        }

        /**
         * Overloaded 3-tier conservative triage gate returning a fully updated [MessageAnalysisResult].
         */
        @JvmStatic
        @JvmOverloads
        fun applyConservativeTriageGating(
            rawResult: MessageAnalysisResult,
            deterministicRiskFlags: List<String>,
            contactRule: ContactAutoReplyRule? = null,
            config: UserPersonalizationConfig
        ): MessageAnalysisResult {
            val (finalDecision, finalConf, finalFlags) = applyConservativeTriageGating(
                rawDecision = if (rawResult.shouldSkip) "IGNORE" else rawResult.decision,
                rawConfidence = rawResult.confidence,
                modelRiskFlags = rawResult.riskFlags,
                deterministicRiskFlags = deterministicRiskFlags,
                replyText = rawResult.replyText,
                config = config,
                contactRuleMode = contactRule?.ruleMode
            )
            val shouldSkip = finalDecision == "IGNORE"
            val reason = rawResult.triageReason.ifEmpty {
                when {
                    shouldSkip -> rawResult.skipReason.ifEmpty { "Filtered by 3-tier safety triage" }
                    finalFlags.contains("MONEY_UPI") -> "Held as draft due to MONEY_UPI"
                    else -> "Triaged as $finalDecision (${(finalConf * 100).toInt()}% confidence)"
                }
            }
            return rawResult.copy(
                replyText = if (shouldSkip) "" else rawResult.replyText,
                shouldSkip = shouldSkip,
                skipReason = if (shouldSkip) reason else rawResult.skipReason,
                decision = finalDecision,
                confidence = finalConf,
                riskFlags = finalFlags,
                triageReason = reason
            )
        }

        private fun buildAutoReplyResponseSchema(): JSONObject {
            val props = JSONObject().apply {
                put("context_summary", JSONObject().put("type", "STRING").put("description", "Brief internal synthesis of thread arc, live user situation, and sender subtext."))
                put("sender_emotion", JSONObject().put("type", "STRING").put("description", "Detected sender emotional tone (e.g. neutral, curious_question, stressed_urgent, excited_playful, frustrated, warm_caring)."))
                put("key_question_or_request", JSONObject().put("type", "STRING").put("description", "Exact core question, plan, or request the sender needs addressed."))
                put("decision", JSONObject().put("type", "STRING").put("enum", JSONArray().put("IGNORE").put("DRAFT_ONLY").put("AUTO_SEND")))
                put("confidence", JSONObject().put("type", "NUMBER"))
                put("detected_language", JSONObject().put("type", "STRING").put("enum", JSONArray().put("bangla").put("benglish").put("hinglish").put("english")))
                put("sender_gender_confidence", JSONObject().put("type", "STRING").put("enum", JSONArray().put("male").put("female").put("unknown_or_unisex")))
                put("preferred_sender_address", JSONObject().put("type", "STRING").put("description", "Clean respectful sender address using NFKC-sanitized first name + Sir/Ma'am (or স্যার/ম্যাম in native Bangla), bare first name if unisex/ambiguous, or empty string if handle/empty."))
                put("urgency", JSONObject().put("type", "STRING").put("enum", JSONArray().put("LOW").put("MEDIUM").put("HIGH")))
                put("risk_flags", JSONObject().put("type", "ARRAY").put("items", JSONObject().put("type", "STRING")))
                put("reason", JSONObject().put("type", "STRING"))
                put("intent", JSONObject().put("type", "STRING"))
                put("relationship", JSONObject().put("type", "STRING").put("enum", JSONArray().put("friend").put("family").put("work").put("unknown")))
                put("reply_text", JSONObject().put("type", "STRING").put("description", "Fresh, specific, natural script-matched assistant reply directly answering the sender."))
            }
            return JSONObject().apply {
                put("type", "OBJECT")
                put("properties", props)
                put(
                    "required",
                    JSONArray()
                        .put("context_summary")
                        .put("sender_emotion")
                        .put("key_question_or_request")
                        .put("decision")
                        .put("confidence")
                        .put("detected_language")
                        .put("sender_gender_confidence")
                        .put("preferred_sender_address")
                        .put("urgency")
                        .put("risk_flags")
                        .put("reason")
                        .put("intent")
                        .put("relationship")
                        .put("reply_text")
                )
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
            hyperContext: AutoReplyHyperContext,
            deterministicFlags: List<String>,
            apiKey: String
        ): MessageAnalysisResult? {
            if (apiKey.isBlank()) return null
            val effectiveHistory = if (hyperContext.threadArc.timestampedHistory.isNotEmpty()) {
                hyperContext.threadArc.timestampedHistory.takeLast(20)
            } else {
                conversationHistory.takeLast(20)
            }
            val historyText = if (effectiveHistory.isEmpty()) "(No prior messages)" else effectiveHistory.joinToString("\n")
            val screenText = if (screenContext.isEmpty()) "" else "\nOpen chat screen context:\n" + screenContext.takeLast(12).joinToString("\n")
            val prevText = if (previousJarvisReplies.isEmpty()) {
                ""
            } else {
                "\nRecent ${config.assistantName} replies in this thread (STRICT ANTI-REPETITION — NEVER reuse the same opening or boilerplate):\n" +
                    previousJarvisReplies.takeLast(8).joinToString("\n")
            }

            val privacyScopedDossier = hyperContext.buildPrivacyScopedPromptDossier(config)
            val senderIdentity = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(senderName)
            val preDetectedLang = AutoReplyHyperContextEngine.detectLanguageAndScript(incomingMessage)
            val sanitizedNameDisplay = senderIdentity.cleanFirstName.ifEmpty { "(none — omit sender name cleanly)" }
            val honorificHintRoman = senderIdentity.preferredAddressRoman.ifEmpty { "(omit name)" }
            val honorificHintBangla = senderIdentity.preferredAddressBangla.ifEmpty { "(omit name)" }

            val sysPrompt = buildString {
                append("You are ${config.assistantName}, the hyper-aware, deeply intelligent autonomous messaging assistant for ${config.formattedUserTitle}.\n\n")
                append(privacyScopedDossier)
                append("\n\nCOGNITIVE REASONING & REPLY RULES (FOLLOW STRICTLY):\n")
                append("1. THINK DEEPLY BEFORE WRITING (`context_summary`, `sender_emotion`, `key_question_or_request`):\n")
                append("   - Read the FULL 20-turn thread history, live device situation, recent user directives, reminders, contact relationship tier, pronoun register, and latest coalesced message burst.\n")
                append("   - Understand subtext, emotional state, follow-up references ('woh wala', 'phir kab?', 'kal bikal'), and multi-message bursts as ONE cohesive human thought.\n")
                append("2. 3-TIER DECISION (`decision`):\n")
                append("   - `IGNORE`: Automated bots, OTPs (`OTP_SECURITY`), bank/delivery alerts, promotions (`BOT_SPAM`), pure emoji messages or emoji-only replies (`EMOJI_ONLY`), short acknowledgements like 'ok/hmm/achha/thik ache/done' (`LOW_SIGNAL_ACK`), stickers/reactions/media-only alerts (`MEDIA_ONLY`), or upload/progress notifications.\n")
                append("   - `DRAFT_ONLY`: STRICTLY for requests involving money, UPI, GPay, PhonePe, Paytm, bank transfers, loans, or payments (`MONEY_UPI`). Do NOT use `DRAFT_ONLY` for ordinary chats, plans, emotional check-ins, work updates, or questions.\n")
                append("   - `AUTO_SEND`: ALL genuine personal, family, friend, and work conversations where you can reply helpfully and accurately as ${config.assistantName}.\n")
                append("3. STRICT 4-WAY LANGUAGE & SCRIPT MIRRORING (`detected_language`):\n")
                append("   - `benglish`: If the sender writes Romanized Bengali (words like ki, korchis, bolli, ache, achhe, valo, bhalo, kore, lekha, dekechis, dekhechis, tor, amar, tui, kothay, hobe, dada, bondhu, keno, kobe, hoyeche, parbo, jabo, ekhon), you MUST reply in natural Romanized **Benglish** (e.g., 'Ami ${config.assistantName} bolchi — ...'). Shared words like 'bhai' or 'yaar' do NOT make a Benglish message Hinglish!\n")
                append("   - `bangla`: If the sender writes in **native Bengali Unicode script (বাংলা)**, you MUST reply in natural **native Bengali Unicode script (বাংলা)** (e.g., 'আমি ${config.assistantName} বলছি — ...').\n")
                append("   - `hinglish`: If the sender writes Romanized Hindi, reply in natural **Hinglish** (Roman script only, never Devanagari).\n")
                append("   - `english`: If the sender writes English, reply in natural **English**.\n")
                append("4. SENDER NAME SANITIZATION & GENDER-AWARE RESPECTFUL HONORIFICS (ZERO MISGENDERING):\n")
                append("   - Sanitized Sender First Name: $sanitizedNameDisplay | Pre-resolved Gender Confidence: ${senderIdentity.inferredGender.wireValue} | Suggested Roman Address: $honorificHintRoman | Suggested Bangla Address: $honorificHintBangla.\n")
                append("   - NEVER paste raw emojis, fancy Unicode math fonts, borders, or handle symbols from the sender's display name.\n")
                append("   - Male names (common Indian/Bengali/English male names like Kuntal, Rahul, Pritam) -> address naturally as '<FirstName> Sir' (e.g. 'Kuntal Sir') in English/Hinglish/Benglish, or '<নাম> স্যার' (e.g. 'কুন্তল স্যার') in native Bangla script.\n")
                append("   - Female names (like Brishti, Sanchari, Priya) -> address naturally as '<FirstName> Ma'am' (e.g. 'Brishti Ma'am') in English/Hinglish/Benglish, or '<নাম> ম্যাম' (e.g. 'বৃষ্টি ম্যাম') in native Bangla script.\n")
                append("   - SAFE FALLBACK (ZERO MISGENDERING): If the name is unisex (e.g. Kiran, Alex, Sam, Sunny, Rinku), ambiguous, a nickname/handle, or empty after sanitization, set `sender_gender_confidence` to `unknown_or_unisex` and DO NOT guess gender — use the clean first name alone or omit the name cleanly.\n")
                append("   - NATURAL JARVIS TONE: Use the respectful honorific naturally at most ONCE (like an intelligent AI assistant). Do NOT sound robotic or repeat the name/honorific in every sentence.\n")
                append("5. HYPER-SPECIFIC HUMAN ASSISTANT REPLIES (NEVER GENERIC BOILERPLATE):\n")
                append("   - Act as ${config.formattedUserTitle}'s sharp, warm assistant ${config.assistantName}: combine their real grounded status (from the dossier above) WITH a direct, intelligent, specific answer to what the sender actually asked or said!\n")
                append("   - RESPECT CONTINUITY RULE: If `Conversation Stage` shows you already introduced yourself earlier in this active chat, DO NOT re-introduce yourself again; continue smoothly!\n")
                append("   - Keep `reply_text` crisp, natural, and human (1–2 sentences, max 240 chars).\n")
                append("6. PRIVACY & ANTI-HALLUCINATION FIREWALL:\n")
                append("   - NEVER invent arrival times, locations, prices, or commitments not explicitly present in the Hyper-Awareness Context Dossier.\n")
                append("   - If Relationship Tier is `unknown`, share ONLY safe general availability — never reveal private reminders, specific apps, or personal memories.\n")
            }

            val userPrompt = buildString {
                append("App: $appLabel ($appPackage) | Sanitized First Name: $sanitizedNameDisplay | Pre-detected Language/Script: $preDetectedLang\n")
                append("Rolling thread history (oldest to newest, up to 20 turns):\n$historyText")
                append(screenText)
                append(prevText)
                if (deterministicFlags.isNotEmpty()) {
                    append("\nPre-detected local risk signals: ${deterministicFlags.joinToString(", ")}")
                }
                append("\n\nLatest coalesced incoming message turn:\n$incomingMessage")
            }

            val responseSchema = buildAutoReplyResponseSchema()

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
                        put("responseSchema", responseSchema)
                        put("temperature", 0.42)
                        put("maxOutputTokens", 512)
                    })
                }
                val res = executeDirectGeminiPost(
                    model = model,
                    body = body,
                    apiKey = apiKey,
                    connectTimeoutMs = 4_500,
                    readTimeoutMs = 11_000
                ) ?: continue
                val rawText = extractNonThoughtText(res)
                if (rawText.isEmpty()) continue
                val parsed = extractFirstJsonObject(rawText) ?: continue

                val rawDecision = parsed.optString(
                    "decision",
                    if (parsed.optBoolean("shouldSkip", false)) "IGNORE" else "AUTO_SEND"
                )
                val rawConfidence = parsed.optDouble("confidence", 0.90).toFloat()
                val lang = normalizeChatLanguageTag(
                    parsed.optString("detected_language", parsed.optString("detectedLanguage", "")),
                    incomingMessage
                )
                val intent = parsed.optString("intent", "conversation").trim().ifEmpty { "conversation" }
                val urgencyRaw = parsed.optString("urgency", "normal").trim().lowercase(Locale.ROOT)
                val urgency = when (urgencyRaw) {
                    "high", "urgent" -> "urgent"
                    "low" -> "low"
                    else -> "normal"
                }
                val relRaw = parsed.optString("relationship", hyperContext.contactProfile.legacyRelationship).trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else hyperContext.contactProfile.legacyRelationship

                val modelFlags = mutableListOf<String>()
                val flagsArr = parsed.optJSONArray("risk_flags")
                if (flagsArr != null) {
                    for (i in 0 until flagsArr.length()) {
                        val f = flagsArr.optString(i, "").trim().uppercase(Locale.ROOT)
                        if (f.isNotEmpty() && f != "NONE") modelFlags.add(f)
                    }
                }

                val rawReply = parsed.optString("reply_text", parsed.optString("replyText", "")).trim()
                val reason = parsed.optString("reason", parsed.optString("skipReason", "")).trim()

                val safeReply = if (rawDecision.equals("IGNORE", ignoreCase = true) || rawReply.isEmpty()) {
                    ""
                } else {
                    enforceScriptMatchedChatReply(rawReply, lang, senderName, config)
                }

                val (finalDecision, finalConf, finalFlags) = applyConservativeTriageGating(
                    rawDecision = rawDecision,
                    rawConfidence = rawConfidence,
                    modelRiskFlags = modelFlags,
                    deterministicRiskFlags = deterministicFlags,
                    replyText = safeReply,
                    config = config,
                    contactRuleMode = hyperContext.contactProfile.contactRuleMode
                )

                val shouldSkip = finalDecision == "IGNORE"
                if (!shouldSkip && safeReply.isEmpty()) continue

                return MessageAnalysisResult(
                    replyText = if (shouldSkip) "" else safeReply,
                    detectedLanguage = lang,
                    intent = intent,
                    urgency = urgency,
                    relationship = relationship,
                    shouldSkip = shouldSkip,
                    skipReason = if (shouldSkip) reason.ifEmpty { "Filtered by 3-tier triage" } else "",
                    decision = finalDecision,
                    confidence = finalConf,
                    riskFlags = finalFlags,
                    triageReason = reason.ifEmpty {
                        if (finalFlags.contains("MONEY_UPI")) "Held as draft due to MONEY_UPI"
                        else "Hyper-aware $finalDecision (${(finalConf * 100).toInt()}% confidence)"
                    }
                )
            }
            return null
        }

        @JvmStatic
        @JvmOverloads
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
            context: Context? = null,
            threadTurns: List<ThreadConversationTurn> = emptyList()
        ): MessageAnalysisResult {
            // 0. Ignore story/status likes, emoji reactions, pure emoji messages, and emoji-only replies upfront
            if (JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification(senderName, incomingMessage)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = "english",
                    intent = "reaction_or_story_like",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Story/status like or message emoji reaction ignored",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = emptyList(),
                    triageReason = "Reaction or story like ignored"
                )
            }

            if (AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(incomingMessage)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = "english",
                    intent = "pure_emoji",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Pure emoji or emoji-only reply ignored",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = listOf("EMOJI_ONLY"),
                    triageReason = "Pure emoji message ignored"
                )
            }

            if (AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(incomingMessage)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "low_signal_ack",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Short low-signal acknowledgement ignored",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = listOf("LOW_SIGNAL_ACK"),
                    triageReason = "Low-signal acknowledgement ignored"
                )
            }

            if (AutoReplyHyperContextEngine.isMediaStickerOrCallPlaceholder(incomingMessage)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = "english",
                    intent = "media_or_sticker_alert",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Sticker, reaction, or media-only alert ignored",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = listOf("MEDIA_ONLY"),
                    triageReason = "Media/sticker/reaction alert ignored"
                )
            }

            if (isGroupConversation && !AutoReplyHyperContextEngine.isGroupMessageAddressingUser(incomingMessage, config)) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "unmentioned_group_chatter",
                    urgency = "low",
                    relationship = "unknown",
                    shouldSkip = true,
                    skipReason = "Group chat message did not mention user or assistant",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = emptyList(),
                    triageReason = "Group chat mention filter skipped unmentioned message"
                )
            }

            val ctx = context ?: INSTANCE?.appContext
            val hyperContext = AutoReplyHyperContextEngine.assemble(
                context = ctx,
                senderName = senderName,
                incomingMessage = incomingMessage,
                appPackage = appPackage,
                conversationHistory = conversationHistory,
                previousJarvisReplies = previousJarvisReplies,
                threadTurns = threadTurns
            )

            if (hyperContext.contactProfile.contactRuleMode == ContactAutoReplyRuleMode.BLOCK) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "blocked_contact",
                    urgency = "low",
                    relationship = hyperContext.contactProfile.legacyRelationship,
                    shouldSkip = true,
                    skipReason = "Blocked by per-contact Auto-Reply rule",
                    decision = "IGNORE",
                    confidence = 1.0f,
                    riskFlags = emptyList(),
                    triageReason = "Blocked by per-contact Auto-Reply rule"
                )
            }

            val deterministicFlags = detectDeterministicRiskFlags(senderName, incomingMessage, isGroupConversation)
            if (deterministicFlags.contains("OTP_SECURITY") ||
                deterministicFlags.contains("BOT_SPAM") ||
                deterministicFlags.contains("EMOJI_ONLY")
            ) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "security_bot_or_emoji",
                    urgency = "low",
                    relationship = hyperContext.contactProfile.legacyRelationship,
                    shouldSkip = true,
                    skipReason = "Ignored OTP/security, bot, or pure emoji message",
                    decision = "IGNORE",
                    confidence = 0.98f,
                    riskFlags = deterministicFlags,
                    triageReason = "Deterministic safety gate (${deterministicFlags.joinToString(", ")})"
                )
            }

            // Fast-path: When a Gemini API key is configured, call Direct Gemini REST FIRST with full 6-layer Hyper-Awareness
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
                    hyperContext = hyperContext,
                    deterministicFlags = deterministicFlags,
                    apiKey = apiKey
                )
                if (direct != null) {
                    return direct
                }
            }

            // Secondary path: Cloud backend proxy
            val historyArr = JSONArray()
            val effectiveHist = hyperContext.threadArc.timestampedHistory.ifEmpty { conversationHistory }
            effectiveHist.takeLast(20).forEach { historyArr.put(it) }
            val prevRepliesArr = JSONArray()
            previousJarvisReplies.takeLast(8).forEach { prevRepliesArr.put(it) }
            val screenArr = JSONArray()
            screenContext.takeLast(12).forEach { screenArr.put(it) }

            val senderIdentity = AutoReplyHyperContextEngine.resolveRespectfulSenderIdentity(senderName)
            val payload = JSONObject().apply {
                put("userName", config.userName)
                put("userHonorific", config.userHonorific)
                put("assistantName", config.assistantName)
                put("appPackage", appPackage)
                put("appLabel", appLabel)
                put("senderName", senderIdentity.cleanFirstName.ifEmpty { senderName })
                put("sanitizedSenderFirstName", senderIdentity.cleanFirstName)
                put("preferredSenderAddress", senderIdentity.preferredAddressRoman)
                put("preferredSenderAddressBangla", senderIdentity.preferredAddressBangla)
                put("senderGenderConfidence", senderIdentity.inferredGender.wireValue)
                put("incomingMessage", incomingMessage)
                put("conversationHistory", historyArr)
                put("previousJarvisReplies", prevRepliesArr)
                put("screenContext", screenArr)
                put("isGroupConversation", isGroupConversation)
                put("availabilityStatus", config.groundedStatusSummary)
                put("hyperContextDossier", hyperContext.buildPrivacyScopedPromptDossier(config))
                if (config.customBusyMessage.isNotBlank()) {
                    put("customBusyMessage", config.customBusyMessage.trim())
                }
            }

            val cloud = postJsonWithRetry("/api/autoreply/chat-reply", payload, ctx, readTimeoutMs = 8_500)
            if (cloud != null && cloud.optBoolean("ok", false)) {
                val shouldSkipCloud = cloud.optBoolean("shouldSkip", false)
                val skipReason = cloud.optString("skipReason", "").trim()
                val lang = normalizeChatLanguageTag(cloud.optString("detectedLanguage", ""), incomingMessage)
                val intent = cloud.optString("intent", "general message").trim().ifEmpty { "general message" }
                val urgencyRaw = cloud.optString("urgency", "normal").trim().lowercase(Locale.ROOT)
                val urgency = if (urgencyRaw == "urgent" || urgencyRaw == "low") urgencyRaw else "normal"
                val relRaw = cloud.optString("relationship", hyperContext.contactProfile.legacyRelationship).trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else hyperContext.contactProfile.legacyRelationship
                if (shouldSkipCloud) {
                    return MessageAnalysisResult(
                        replyText = "",
                        detectedLanguage = lang,
                        intent = intent,
                        urgency = urgency,
                        relationship = relationship,
                        shouldSkip = true,
                        skipReason = skipReason.ifEmpty { "Filtered as automated or non-personal message" },
                        decision = "IGNORE",
                        confidence = 0.90f,
                        riskFlags = deterministicFlags,
                        triageReason = skipReason.ifEmpty { "Filtered by cloud triage" }
                    )
                }
                val rawReply = cloud.optString("replyText", "").trim()
                if (rawReply.isNotEmpty() && isSafeOutgoingReplyText(rawReply)) {
                    val safeReply = enforceScriptMatchedChatReply(rawReply, lang, senderName, config)
                    val (finalDecision, finalConf, finalFlags) = applyConservativeTriageGating(
                        rawDecision = cloud.optString("decision", "AUTO_SEND"),
                        rawConfidence = cloud.optDouble("confidence", 0.88).toFloat(),
                        modelRiskFlags = emptyList(),
                        deterministicRiskFlags = deterministicFlags,
                        replyText = safeReply,
                        config = config,
                        contactRuleMode = hyperContext.contactProfile.contactRuleMode
                    )
                    return MessageAnalysisResult(
                        replyText = if (finalDecision == "IGNORE") "" else safeReply,
                        detectedLanguage = lang,
                        intent = intent,
                        urgency = urgency,
                        relationship = relationship,
                        shouldSkip = finalDecision == "IGNORE",
                        skipReason = if (finalDecision == "IGNORE") "Filtered by safety gate" else "",
                        decision = finalDecision,
                        confidence = finalConf,
                        riskFlags = finalFlags,
                        triageReason = if (finalFlags.contains("MONEY_UPI")) {
                            "Held as draft due to MONEY_UPI"
                        } else {
                            "Cloud triage ($finalDecision)"
                        }
                    )
                }
            }

            // INSTANT HYPER-AWARE LOCAL AUTO-SEND ENGINE:
            // When cloud AI is momentarily slow or offline, NEVER leak error text and NEVER hold an
            // unnecessary generic draft in Full Auto-Reply mode (only MONEY_UPI holds for approval).
            val fallbackLang = normalizeChatLanguageTag("", incomingMessage)
            val (localReplyRaw, localIntent) = AutoReplyHyperContextEngine.buildHyperAwareLocalReply(
                config = config,
                senderName = senderName,
                incomingMessage = incomingMessage,
                detectedLanguage = fallbackLang,
                hyperContext = hyperContext,
                previousJarvisReplies = previousJarvisReplies
            )
            val safeLocalReply = enforceScriptMatchedChatReply(localReplyRaw, fallbackLang, senderName, config)
            val isFinancialHold = deterministicFlags.contains("MONEY_UPI")
            val finalLocalDecision = if (isFinancialHold) "DRAFT_ONLY" else "AUTO_SEND"
            val isUrgent = localIntent == "urgent_ping" || hyperContext.contactProfile.senderEmotion == "stressed_urgent"

            return MessageAnalysisResult(
                replyText = safeLocalReply,
                detectedLanguage = fallbackLang,
                intent = localIntent,
                urgency = if (isUrgent) "urgent" else "normal",
                relationship = hyperContext.contactProfile.legacyRelationship,
                shouldSkip = false,
                skipReason = "",
                decision = finalLocalDecision,
                confidence = if (isFinancialHold) 0.72f else 0.88f,
                riskFlags = deterministicFlags,
                triageReason = if (isFinancialHold) {
                    "Held as draft due to MONEY_UPI"
                } else {
                    "Hyper-aware local auto-reply ($localIntent)"
                }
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
            readTimeoutMs: Int = 7_500
        ): JSONObject? {
            val baseUrl = resolveConfiguredServerBaseUrl(context)
            val backoffDelaysMs = longArrayOf(0L, 280L, 650L)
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
                activeHttpConnections.add(conn)
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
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
    }
}
