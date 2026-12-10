package com.jarvis.assistant.autopilot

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
 * Multilingual Message Auto-Pilot Brain & In-App Gemini AI Voice Playback Pipeline.
 *
 * - Analyzes incoming messaging notifications and generates Roman-script (Hinglish, Benglish, English)
 *   style-matched replies for Message Auto-Pilot.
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

        private val VALID_RISK_FLAGS = setOf(
            "MONEY_UPI",
            "OTP_SECURITY",
            "EMERGENCY",
            "COMMITMENT_PROMISE",
            "SENSITIVE_EMOTIONAL",
            "MEDIA_AMBIGUOUS",
            "BOT_SPAM"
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

            // 3. Money / UPI / Bank / Loan / Financial requests
            if (Regex("\\b(upi|gpay|phonepe|paytm|bhim|bank transfer|account number|ifsc|send money|paisa|paise|rupees|rs\\.?\\s*\\d+|₹\\s*\\d+|udhar|loan|payment|qr code|refund|invoice)\\b")
                    .containsMatchIn(mLower)
            ) {
                flags.add("MONEY_UPI")
            }

            // 4. Medical / Safety / Emergency
            if (Regex("\\b(accident|hospital|ambulance|police|emergency|bleeding|chest pain|injured|critical|help me fast|bachao)\\b")
                    .containsMatchIn(mLower)
            ) {
                flags.add("EMERGENCY")
            }

            // 5. High-stakes commitments, deadlines, or contract/meeting promises
            if (Regex("\\b(confirm the deal|sign the contract|approve the budget|resign|termination|legal notice|court|deadline today|promise you will)\\b")
                    .containsMatchIn(mLower)
            ) {
                flags.add("COMMITMENT_PROMISE")
            }

            // 6. Sensitive emotional / bereavement / conflict
            if (Regex("\\b(passed away|funeral|rip|died|breakup|divorce|depressed|crying|heartbroken|condolences)\\b")
                    .containsMatchIn(mLower)
            ) {
                flags.add("SENSITIVE_EMOTIONAL")
            }

            // 7. Media-only notification placeholders without text context
            val strippedMedia = mLower
                .replace(Regex("^[\\p{So}\\p{Cn}\\s]+"), "")
                .trim()
            if (strippedMedia in setOf(
                    "photo", "image", "video", "voice message", "audio", "sticker", "gif",
                    "document", "file", "location", "contact card", "sent a photo",
                    "sent a video", "sent a voice message", "sent an attachment", "sent a reel"
                ) || Regex("^(?:📷|🎥|🎤|🎵|📄|📍)?\\s*(?:photo|video|voice message|audio|document|sticker|gif)\\s*(?:\\(\\d+.*\\))?$", RegexOption.IGNORE_CASE).matches(mLower)
            ) {
                flags.add("MEDIA_AMBIGUOUS")
            }

            return flags.toList()
        }

        private data class GroundedSenderContext(
            val matchedContactName: String = "",
            val matchedNicknames: List<String> = emptyList(),
            val relationshipHint: String = "unknown",
            val contactRuleMode: ContactAutoPilotRuleMode? = null,
            val relevantUserMemories: List<String> = emptyList()
        )

        private fun lookupGroundedSenderContext(
            context: Context?,
            senderName: String,
            incomingMessage: String
        ): GroundedSenderContext {
            val ctx = context ?: INSTANCE?.appContext ?: return GroundedSenderContext()
            return try {
                val rule = runCatching {
                    JarvisAutonomousDatabase.getInstance(ctx).getRuleForSender(senderName)
                }.getOrNull()

                val vault = com.jarvis.assistant.data.JarvisVaultDatabase.getInstance(ctx)
                val contacts = runCatching { vault.getAllContacts() }.getOrDefault(emptyList())
                val aliases = runCatching { vault.getAllContactAliases() }.getOrDefault(emptyList())
                val resolvedHit = com.jarvis.assistant.data.ContactResolver.resolve(
                    query = senderName,
                    contacts = contacts,
                    aliases = aliases
                ).firstOrNull()

                val matchedContact = resolvedHit?.contact
                val nicks = matchedContact?.nicknameList().orEmpty()
                val notesLower = "${matchedContact?.notes.orEmpty()} ${nicks.joinToString(" ")} ${senderName}".lowercase(Locale.ROOT)
                val relationshipHint = when {
                    Regex("\\b(mom|maa|ma|baba|papa|dad|dada|didi|bhai|bhaiya|boudi|dadu|dida|sister|brother|wife|husband|family)\\b").containsMatchIn(notesLower) -> "family"
                    Regex("\\b(sir|ma'am|boss|manager|client|hr|office|work|colleague|lead|director)\\b").containsMatchIn(notesLower) -> "work"
                    matchedContact != null -> "friend"
                    else -> "unknown"
                }

                val memories = runCatching { vault.getAllMemories() }.getOrDefault(emptyList())
                val recalled = com.jarvis.assistant.data.MemoryRecallEngine.recallTopK(
                    allMemories = memories,
                    query = "$senderName $incomingMessage",
                    maxResults = 4
                ).map { it.fact.trim() }.filter { it.isNotEmpty() }

                GroundedSenderContext(
                    matchedContactName = matchedContact?.name.orEmpty(),
                    matchedNicknames = nicks,
                    relationshipHint = relationshipHint,
                    contactRuleMode = rule?.ruleMode,
                    relevantUserMemories = recalled
                )
            } catch (_: Exception) {
                GroundedSenderContext()
            }
        }

        /**
         * Applies deterministic safety gates to produce the final 3-tier decision (`IGNORE`, `DRAFT_ONLY`, `AUTO_SEND`).
         */
        @JvmStatic
        fun applyConservativeTriageGating(
            rawDecision: String,
            rawConfidence: Float,
            modelRiskFlags: List<String>,
            deterministicRiskFlags: List<String>,
            replyText: String,
            config: UserPersonalizationConfig,
            contactRuleMode: ContactAutoPilotRuleMode? = null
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

            // 1. Per-contact BLOCK rule or hard spam/OTP risk flags -> always IGNORE
            if (contactRuleMode == ContactAutoPilotRuleMode.BLOCK ||
                mergedFlags.contains("OTP_SECURITY") ||
                mergedFlags.contains("BOT_SPAM") ||
                upperDecision == "IGNORE"
            ) {
                return Triple("IGNORE", clampedConf, mergedFlags.toList())
            }

            // 2. Zero-Leak Error Check: if reply text is unsafe or empty, never AUTO_SEND
            if (!isSafeOutgoingReplyText(replyText)) {
                return Triple("IGNORE", 0f, mergedFlags.toList())
            }

            // 3. Any high-stakes / ambiguous risk flag forces DRAFT_ONLY even in FULL_AUTONOMOUS mode
            if (mergedFlags.isNotEmpty()) {
                return Triple("DRAFT_ONLY", clampedConf, mergedFlags.toList())
            }

            // 4. Confidence threshold check (VIP ALWAYS_ALLOW lowers threshold slightly to 0.65 when zero risk flags exist)
            val requiredThreshold = if (contactRuleMode == ContactAutoPilotRuleMode.ALWAYS_ALLOW) {
                (config.confidenceThreshold - 0.12f).coerceAtLeast(0.62f)
            } else {
                config.confidenceThreshold
            }

            if (upperDecision == "DRAFT_ONLY" || clampedConf < requiredThreshold) {
                return Triple("DRAFT_ONLY", clampedConf, emptyList())
            }

            return Triple("AUTO_SEND", clampedConf, emptyList())
        }

        /**
         * Overloaded 3-tier conservative triage gate returning a fully updated [MessageAnalysisResult].
         */
        @JvmStatic
        @JvmOverloads
        fun applyConservativeTriageGating(
            rawResult: MessageAnalysisResult,
            deterministicRiskFlags: List<String>,
            contactRule: ContactAutoPilotRule? = null,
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
                    finalFlags.isNotEmpty() -> "Held as draft due to ${finalFlags.joinToString(", ")}"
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

        private fun analyzeChatMessageDirectGemini(
            config: UserPersonalizationConfig,
            appPackage: String,
            appLabel: String,
            senderName: String,
            incomingMessage: String,
            conversationHistory: List<String>,
            previousJarvisReplies: List<String>,
            screenContext: List<String>,
            groundedContext: GroundedSenderContext,
            deterministicFlags: List<String>,
            apiKey: String
        ): MessageAnalysisResult? {
            if (apiKey.isBlank()) return null
            val historyText = if (conversationHistory.isEmpty()) "(No prior messages)" else conversationHistory.takeLast(12).joinToString("\n")
            val screenText = if (screenContext.isEmpty()) "" else "\nOpen chat screen context:\n" + screenContext.takeLast(10).joinToString("\n")
            val prevText = if (previousJarvisReplies.isEmpty()) "" else "\nRecent JARVIS replies (NEVER repeat the same phrasing):\n" + previousJarvisReplies.takeLast(5).joinToString("\n")

            val nowFormatted = java.text.SimpleDateFormat("EEE, MMM d, h:mm a", Locale.US).format(java.util.Date())
            val contactLine = if (groundedContext.matchedContactName.isNotBlank()) {
                "Matched Vault Contact: ${groundedContext.matchedContactName} (Nicknames: ${groundedContext.matchedNicknames.joinToString(", ").ifEmpty { "none" }}, Relationship: ${groundedContext.relationshipHint})"
            } else {
                "Sender Relationship Hint: ${groundedContext.relationshipHint}"
            }
            val memoriesLine = if (groundedContext.relevantUserMemories.isNotEmpty()) {
                "\nGrounded User Memory Facts:\n" + groundedContext.relevantUserMemories.joinToString("\n") { "- $it" }
            } else {
                ""
            }

            val sysPrompt = buildString {
                append("You are ${config.assistantName}, the production-grade autonomous messaging engine for ${config.formattedUserTitle}.\n")
                append("LIVE GROUNDED CONTEXT:\n")
                append("- Current Local Time: $nowFormatted\n")
                append("- User Active Availability Status: ${config.groundedStatusSummary}\n")
                append("- $contactLine$memoriesLine\n\n")
                append("CORE TRIAGE & GENERATION RULES:\n")
                append("1. 3-TIER DECISION (`decision`):\n")
                append("   - `IGNORE`: Automated bots, OTPs, bank alerts, delivery updates, promotions, group noise, or pure emoji reactions.\n")
                append("   - `DRAFT_ONLY`: Anything involving money/UPI/payments (`MONEY_UPI`), emergencies (`EMERGENCY`), concrete commitments/deadlines/promises (`COMMITMENT_PROMISE`), sensitive emotional news (`SENSITIVE_EMOTIONAL`), or media-only messages without clear text (`MEDIA_AMBIGUOUS`), or whenever confidence < ${String.format(Locale.US, "%.2f", config.confidenceThreshold)}.\n")
                append("   - `AUTO_SEND`: Safe, clear personal/work messages (greetings, 'kaha hai', 'free ho?', 'call me', routine check-ins) where you can reply helpfully and accurately with zero risk flags.\n")
                append("2. ANTI-HALLUCINATION GUARDRAIL: NEVER invent specific locations, arrival times, prices, file completions, or meeting promises that are not explicitly stated in the User Active Availability Status or Grounded User Memory Facts.\n")
                append("3. CONTEXT-AWARE NATURAL HUMAN TONE IN SENDER'S LANGUAGE:\n")
                append("   - Match the sender's language (`hinglish`, `benglish`, or `english`) and warmth level.\n")
                append("   - STRICT ROMAN SCRIPT ONLY (Latin alphabet A-Z). NEVER output Devanagari or Bengali Unicode script.\n")
                append("   - If multiple coalesced burst messages arrived (e.g. 'Bhai' / 'sun' / 'kaha hai'), answer the combined thought in ONE natural, concise 1-2 sentence reply (max 220 chars) without sounding robotic.\n")
                append("Return STRICT JSON matching this schema:\n")
                append("{\"decision\":\"IGNORE|DRAFT_ONLY|AUTO_SEND\",\"confidence\":0.88,\"detected_language\":\"hinglish|benglish|english\",\"urgency\":\"LOW|MEDIUM|HIGH\",\"risk_flags\":[\"NONE\"],\"reason\":\"short explanation\",\"intent\":\"...\",\"relationship\":\"friend|family|work|unknown\",\"reply_text\":\"...\"}")
            }

            val userPrompt = buildString {
                append("App: $appLabel ($appPackage) | Sender: $senderName\n")
                append("Rolling thread history (oldest to newest):\n$historyText")
                append(screenText)
                append(prevText)
                if (deterministicFlags.isNotEmpty()) {
                    append("\nPre-detected local risk signals: ${deterministicFlags.joinToString(", ")}")
                }
                append("\n\nLatest coalesced incoming message turn from $senderName:\n$incomingMessage")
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
                        put("temperature", 0.35)
                    })
                }
                val res = executeDirectGeminiPost(
                    model = model,
                    body = body,
                    apiKey = apiKey,
                    readTimeoutMs = 9_500
                ) ?: continue
                val rawText = extractNonThoughtText(res)
                if (rawText.isEmpty()) continue
                val parsed = try {
                    val cleaned = rawText.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    JSONObject(cleaned)
                } catch (_: Exception) {
                    null
                } ?: continue

                val rawDecision = parsed.optString(
                    "decision",
                    if (parsed.optBoolean("shouldSkip", false)) "IGNORE" else "AUTO_SEND"
                )
                val rawConfidence = parsed.optDouble("confidence", 0.86).toFloat()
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
                val relRaw = parsed.optString("relationship", groundedContext.relationshipHint).trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else groundedContext.relationshipHint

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
                    enforceRomanizedChatReply(rawReply, lang, senderName, config)
                }

                val (finalDecision, finalConf, finalFlags) = applyConservativeTriageGating(
                    rawDecision = rawDecision,
                    rawConfidence = rawConfidence,
                    modelRiskFlags = modelFlags,
                    deterministicRiskFlags = deterministicFlags,
                    replyText = safeReply,
                    config = config,
                    contactRuleMode = groundedContext.contactRuleMode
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
                        if (finalFlags.isNotEmpty()) "Held as draft due to ${finalFlags.joinToString(", ")}"
                        else "Triaged as $finalDecision (${(finalConf * 100).toInt()}% confidence)"
                    }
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
                    skipReason = "Story/status like or message emoji reaction ignored",
                    decision = "IGNORE",
                    confidence = 0.99f,
                    riskFlags = emptyList(),
                    triageReason = "Reaction or story like ignored"
                )
            }

            val ctx = context ?: INSTANCE?.appContext
            val groundedContext = lookupGroundedSenderContext(ctx, senderName, incomingMessage)
            if (groundedContext.contactRuleMode == ContactAutoPilotRuleMode.BLOCK) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "blocked_contact",
                    urgency = "low",
                    relationship = groundedContext.relationshipHint,
                    shouldSkip = true,
                    skipReason = "Blocked by per-contact Auto-Pilot rule",
                    decision = "IGNORE",
                    confidence = 1.0f,
                    riskFlags = emptyList(),
                    triageReason = "Blocked by per-contact Auto-Pilot rule"
                )
            }

            val deterministicFlags = detectDeterministicRiskFlags(senderName, incomingMessage)
            if (deterministicFlags.contains("OTP_SECURITY") || deterministicFlags.contains("BOT_SPAM")) {
                return MessageAnalysisResult(
                    replyText = "",
                    detectedLanguage = normalizeChatLanguageTag("", incomingMessage),
                    intent = "security_or_bot",
                    urgency = "low",
                    relationship = groundedContext.relationshipHint,
                    shouldSkip = true,
                    skipReason = "Ignored OTP/security or automated bot message",
                    decision = "IGNORE",
                    confidence = 0.98f,
                    riskFlags = deterministicFlags,
                    triageReason = "Deterministic safety gate (${deterministicFlags.joinToString(", ")})"
                )
            }

            // Fast-path: When a Gemini API key is configured, call Direct Gemini REST FIRST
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
                    groundedContext = groundedContext,
                    deterministicFlags = deterministicFlags,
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
                put("availabilityStatus", config.groundedStatusSummary)
                if (config.customBusyMessage.isNotBlank()) {
                    put("customBusyMessage", config.customBusyMessage.trim())
                }
            }

            val cloud = postJsonWithRetry("/api/autopilot/chat-reply", payload, ctx, readTimeoutMs = 8_500)
            if (cloud != null && cloud.optBoolean("ok", false)) {
                val shouldSkipCloud = cloud.optBoolean("shouldSkip", false)
                val skipReason = cloud.optString("skipReason", "").trim()
                val lang = normalizeChatLanguageTag(cloud.optString("detectedLanguage", ""), incomingMessage)
                val intent = cloud.optString("intent", "general message").trim().ifEmpty { "general message" }
                val urgencyRaw = cloud.optString("urgency", "normal").trim().lowercase(Locale.ROOT)
                val urgency = if (urgencyRaw == "urgent" || urgencyRaw == "low") urgencyRaw else "normal"
                val relRaw = cloud.optString("relationship", groundedContext.relationshipHint).trim().lowercase(Locale.ROOT)
                val relationship = if (relRaw in listOf("friend", "family", "work")) relRaw else groundedContext.relationshipHint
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
                    val safeReply = enforceRomanizedChatReply(rawReply, lang, senderName, config)
                    val (finalDecision, finalConf, finalFlags) = applyConservativeTriageGating(
                        rawDecision = cloud.optString("decision", "AUTO_SEND"),
                        rawConfidence = cloud.optDouble("confidence", 0.84).toFloat(),
                        modelRiskFlags = emptyList(),
                        deterministicRiskFlags = deterministicFlags,
                        replyText = safeReply,
                        config = config,
                        contactRuleMode = groundedContext.contactRuleMode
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
                        triageReason = if (finalFlags.isNotEmpty()) {
                            "Held as draft due to ${finalFlags.joinToString(", ")}"
                        } else {
                            "Cloud triage ($finalDecision)"
                        }
                    )
                }
            }

            // ZERO-LEAK OFFLINE / FALLBACK GUARD:
            // When AI/network fails, NEVER leak any error text to RemoteInput.
            // Build a grounded Roman-script status draft and hold it as DRAFT_ONLY so unverified fallback
            // replies are never blindly auto-sent during an API outage.
            val fallbackLang = normalizeChatLanguageTag("", incomingMessage)
            val lower = incomingMessage.lowercase(Locale.ROOT)
            val isUrgent = lower.contains("urgent") || lower.contains("jaldi") || lower.contains("emergency") || lower.contains("taratari")
            val isFriendly = groundedContext.relationshipHint in listOf("friend", "family") ||
                Regex("\\b(bhai|yaar|bro|dude|dada|didi|bhalo|kemon|kahan|kya haal)\\b").containsMatchIn(lower)
            val cleanSender = senderName.trim().ifEmpty { "friend" }
            val customBusy = config.customBusyMessage.trim()
            val returnSuffix = config.returnTimeNote.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
            val fallbackReply = when {
                customBusy.isNotEmpty() -> enforceRomanizedChatReply(
                    "Hi $cleanSender, this is ${config.assistantName} for ${config.formattedUserTitle}. $customBusy$returnSuffix",
                    fallbackLang,
                    senderName,
                    config
                )
                fallbackLang == "benglish" && isFriendly ->
                    "Hey $cleanSender! ${config.formattedUserTitle} ekhon ${config.availabilityStatus.displayLabel.lowercase(Locale.ROOT)} ache$returnSuffix, ami ${config.assistantName} bolchi—tor message ta note kore রাখলাম, free holei toke ping korbe."
                        .replace("রাখলাম", "rakhlam")
                fallbackLang == "benglish" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} ekhon ektu busy achen$returnSuffix. Ami onar assistant ${config.assistantName}—apnar message ta note kore nilam, uni free holei reply korben."
                fallbackLang == "english" && isFriendly ->
                    "Hey $cleanSender! ${config.formattedUserTitle} is currently ${config.availabilityStatus.displayLabel.lowercase(Locale.ROOT)}$returnSuffix—this is ${config.assistantName}. Got your message and they'll reply as soon as they're free!"
                fallbackLang == "english" ->
                    "Hi $cleanSender, ${config.formattedUserTitle} is currently away from the phone$returnSuffix. I'm ${config.assistantName}, their assistant—I've noted your message and they will get back to you shortly."
                isFriendly ->
                    "Hey $cleanSender! ${config.formattedUserTitle} abhi ${config.availabilityStatus.displayLabel.lowercase(Locale.ROOT)} hai$returnSuffix, main ${config.assistantName} bol raha hoon—tera message dekh liya hai, free hote hi tujhe reply karega!"
                else ->
                    "Hi $cleanSender, ${config.formattedUserTitle} abhi thoda busy hain$returnSuffix. Main unka assistant ${config.assistantName} bol raha hoon—aapka message note kar liya hai, woh free hote hi aapko reply kar denge."
            }
            return MessageAnalysisResult(
                replyText = fallbackReply,
                detectedLanguage = fallbackLang,
                intent = if (isUrgent) "urgent message" else "incoming message",
                urgency = if (isUrgent) "urgent" else "normal",
                relationship = if (isFriendly) "friend" else groundedContext.relationshipHint,
                shouldSkip = false,
                skipReason = "",
                decision = "DRAFT_ONLY",
                confidence = 0.65f,
                riskFlags = deterministicFlags,
                triageReason = if (deterministicFlags.isNotEmpty()) {
                    "Held as draft due to ${deterministicFlags.joinToString(", ")}"
                } else {
                    "Offline/fallback status reply held for review"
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
