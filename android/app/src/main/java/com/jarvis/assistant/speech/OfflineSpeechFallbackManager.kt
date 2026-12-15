package com.jarvis.assistant.speech

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.AssistantAudioFocusController
import com.jarvis.assistant.voice.OfflineTtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class OfflineToolIntent(
    val toolName: String,
    val args: JSONObject,
    val spokenPrefix: String = ""
)

/**
 * Pure-Kotlin, JVM-testable Offline Multilingual Command Router (Hindi/Hinglish, Bengali/Benglish, English).
 * Allows JARVIS to keep executing local Android hardware commands, calling contacts, and saving
 * reminders/memories even when internet connectivity drops mid-session.
 */
object OfflineCommandRouter {

    fun parse(utterance: String, language: AssistantLanguage): OfflineToolIntent? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        if (com.jarvis.assistant.hyperawareness.DirectedSpeechGate.isHoldOrSilenceCue(raw)) {
            return null
        }
        val lower = raw.lowercase(Locale.ROOT)

        // 1. Flashlight / Torch
        if (lower.containsAny("flashlight", "torch", "टॉर्च", "फ्लैशलाइट", "টর্চ", "ফ্ল্যাশলাইট")) {
            val turnOff = lower.containsAny("off", "band", "बंद", "বন্ধ", "close", "stop")
            return OfflineToolIntent(
                toolName = "toggle_flashlight",
                args = JSONObject().put("enabled", !turnOff)
            )
        }

        // 2. Volume control
        if (lower.containsAny("volume", "आवाज़", "आवाज", "ভলিউম", "সাউন্ড")) {
            val explicitPct = Regex("(\\d{1,3})").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val pct = when {
                explicitPct != null -> explicitPct.coerceIn(0, 100)
                lower.containsAny("mute", "silent", "zero", "जीरो", "শূন্য") -> 0
                lower.containsAny("full", "max", "ज़्यादा", "বেশি", "up", "increase", "बढ़ाओ", "বাড়াও") -> 85
                lower.containsAny("low", "down", "decrease", "कम", "কমাও") -> 25
                else -> 60
            }
            return OfflineToolIntent(
                toolName = "set_volume",
                args = JSONObject().put("stream", "media").put("level_percent", pct)
            )
        }

        // 3. Brightness control
        if (lower.containsAny("brightness", "रोशनी", "ब्राइटनेस", "ব্রাইটনেস", "আলো")) {
            val explicitPct = Regex("(\\d{1,3})").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val pct = when {
                explicitPct != null -> explicitPct.coerceIn(5, 100)
                lower.containsAny("full", "max", "high", "बढ़ाओ", "বাড়াও") -> 90
                lower.containsAny("low", "dim", "कम", "কমাও") -> 20
                else -> 60
            }
            return OfflineToolIntent(
                toolName = "set_brightness",
                args = JSONObject().put("level_percent", pct)
            )
        }

        // 4. Do Not Disturb
        if (lower.containsAny("do not disturb", "dnd", "डीएनडी")) {
            val disable = lower.containsAny("off", "disable", "band", "बंद", "বন্ধ")
            return OfflineToolIntent(
                toolName = "set_dnd",
                args = JSONObject().put("enabled", !disable)
            )
        }

        // 5. JARVIS Self-Status / Diagnostics / Why Not Working & Battery Status
        if (lower.containsAny(
                "jarvis status", "your status", "self status", "permission status",
                "what is missing", "why not working", "not working", "apne bare", "apne baare",
                "settings status", "fix tip", "tumhara status", "tomar status"
            )
        ) {
            return OfflineToolIntent(
                toolName = "get_jarvis_self_status",
                args = JSONObject()
            )
        }
        if (lower.containsAny("battery", "status", "बैटरी", "ব্যাটারি")) {
            return OfflineToolIntent(
                toolName = "get_device_status",
                args = JSONObject()
            )
        }

        // 6. Call a contact / nickname
        val callPrefixes = listOf("call ", "phone ", "dial ", "कॉल ", "फ़ोन ", "কল ")
        for (prefix in callPrefixes) {
            if (lower.startsWith(prefix)) {
                val target = raw.substring(prefix.length)
                    .replace(Regex("(?i)\\b(ko|ke|karo|koro|lagao|daao)\\b"), "")
                    .trim()
                if (target.isNotEmpty()) {
                    return OfflineToolIntent(
                        toolName = "make_phone_call",
                        args = JSONObject().put("recipient", target)
                    )
                }
            }
        }
        if (lower.containsAny("ko call", "ke call", "को कॉल", "কে কল")) {
            val target = raw.substringBefore("ko call").substringBefore("ke call")
                .substringBefore("को कॉल").substringBefore("কে কল").trim()
            if (target.isNotEmpty()) {
                return OfflineToolIntent(
                    toolName = "make_phone_call",
                    args = JSONObject().put("recipient", target)
                )
            }
        }

        // 7. Open an app
        val openPrefixes = listOf("open app ", "open ", "launch ", "start ", "chalao ", "kholo ", "খোলো ", "खोलो ")
        for (prefix in openPrefixes) {
            if (lower.startsWith(prefix)) {
                val app = raw.substring(prefix.length).trim()
                if (app.isNotEmpty()) {
                    return OfflineToolIntent(
                        toolName = "open_app",
                        args = JSONObject().put("app_name", app)
                    )
                }
            }
        }
        if (lower.endsWith(" kholo") || lower.endsWith(" khulo") || lower.endsWith(" chalao") ||
            lower.endsWith(" खोलो") || lower.endsWith(" খোলো")
        ) {
            val app = raw.replace(Regex("(?i)\\s+(kholo|khulo|chalao|खोलो|খোলো)$"), "").trim()
            if (app.isNotEmpty()) {
                return OfflineToolIntent(
                    toolName = "open_app",
                    args = JSONObject().put("app_name", app)
                )
            }
        }

        // 8. Reminder
        if (lower.startsWith("remind me") || lower.startsWith("reminder ") ||
            lower.containsAny("याद दिलाना", "মনে করিয়ে দিও")
        ) {
            val title = raw.replace(Regex("(?i)^(remind me to|remind me|reminder)\\s*"), "").trim()
            if (title.isNotEmpty()) {
                return OfflineToolIntent(
                    toolName = "manage_reminder",
                    args = JSONObject().put("action", "create").put("title", title)
                )
            }
        }

        // 9. Save / Forget quick memory offline
        if (lower.startsWith("remember ") || lower.startsWith("yaad rakhna ") || lower.startsWith("mone rakho ")) {
            val fact = raw.replace(Regex("(?i)^(remember that|remember|yaad rakhna|mone rakho)\\s*"), "").trim()
            if (fact.isNotEmpty()) {
                return OfflineToolIntent(
                    toolName = "save_memory",
                    args = JSONObject().put("content", fact).put("category", "facts").put("importance", 3)
                )
            }
        }
        if (lower == "forget that" || lower == "forget last" || lower.contains("forget that") || lower.contains("forget last") ||
            lower.startsWith("forget ") || lower.containsAny("bhool jao", "bhule jao", "भूल जाओ", "ভুলে যাও")
        ) {
            val query = raw.replace(Regex("(?i)^.*?(?:forget that|forget last|forget|bhool jao|bhule jao)\\s*"), "").trim()
            return OfflineToolIntent(
                toolName = "forget_recent_live_memory",
                args = JSONObject().put("query", query).put("last_turn_count", 2)
            )
        }

        // 10. Clear recent apps / close running app offline
        if (lower.containsAny("clear recent apps", "close all apps", "sab app band", "shob app bondho")) {
            return OfflineToolIntent(
                toolName = "clear_recent_apps",
                args = JSONObject()
            )
        }
        val closeMatch = Regex("(?i)^(?:close|exit|stop)\\s+(.+)$").find(raw)
        if (closeMatch != null) {
            val targetApp = closeMatch.groupValues[1].trim()
            if (targetApp.isNotEmpty() && !lower.containsAny(
                    "flashlight", "torch", "dnd", "music", "song", "songs",
                    "playback", "track", "timer", "timers", "alarm", "alarms"
                )
            ) {
                return OfflineToolIntent(
                    toolName = "close_android_app",
                    args = JSONObject().put("app_name", targetApp)
                )
            }
        }

        // 11. YouTube search/play offline dispatch
        val ytPrefix = Regex("(?i)^(?:play|search\\s+youtube|youtube)\\s+(.+?)(?:\\s+on\\s+youtube)?$").find(raw)
        if (ytPrefix != null && lower.contains("youtube")) {
            val q = ytPrefix.groupValues[1].trim()
            if (q.isNotEmpty()) {
                return OfflineToolIntent(
                    toolName = "search_youtube",
                    args = JSONObject().put("query", q)
                )
            }
        }

        // 12. Media playback & ringer controls offline
        if (lower.containsAny("play music", "pause music", "resume music", "stop music", "stop song", "play pause")) {
            return OfflineToolIntent(
                toolName = "control_device",
                args = JSONObject().put("action", "media_play_pause")
            )
        }
        if (lower.containsAny("next song", "next track")) {
            return OfflineToolIntent(
                toolName = "control_device",
                args = JSONObject().put("action", "media_next")
            )
        }
        if (lower.containsAny("previous song", "previous track")) {
            return OfflineToolIntent(
                toolName = "control_device",
                args = JSONObject().put("action", "media_previous")
            )
        }
        if (lower.containsAny("silent mode", "ringer silent")) {
            return OfflineToolIntent(
                toolName = "control_device",
                args = JSONObject().put("action", "ringer_silent")
            )
        }
        if (lower.containsAny("vibrate mode", "ringer vibrate")) {
            return OfflineToolIntent(
                toolName = "control_device",
                args = JSONObject().put("action", "ringer_vibrate")
            )
        }

        // 13. Global screen navigation & screenshot offline
        when {
            lower == "go back" || lower == "back" || lower.contains("piche jao") -> return OfflineToolIntent(
                toolName = "screen_action",
                args = JSONObject().put("action", "back")
            )
            lower == "go home" || lower == "home screen" -> return OfflineToolIntent(
                toolName = "screen_action",
                args = JSONObject().put("action", "home")
            )
            lower.containsAny("take screenshot", "screenshot lo") -> return OfflineToolIntent(
                toolName = "screen_action",
                args = JSONObject().put("action", "take_screenshot")
            )
            lower.containsAny("scroll down", "niche scroll") -> return OfflineToolIntent(
                toolName = "screen_action",
                args = JSONObject().put("action", "swipe").put("target", "down")
            )
            lower.containsAny("scroll up", "upar scroll") -> return OfflineToolIntent(
                toolName = "screen_action",
                args = JSONObject().put("action", "swipe").put("target", "up")
            )
        }

        return null
    }

    fun buildLocalizedOfflineFallbackReply(utterance: String, language: AssistantLanguage): String {
        val lower = utterance.lowercase(Locale.ROOT)
        if (lower.containsAny("time", "समय", "সময়", "baj", "কটা")) {
            val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
            return when (language) {
                AssistantLanguage.HINGLISH -> "Abhi samay $timeStr hai."
                AssistantLanguage.BENGLISH -> "Ekhon shomoy $timeStr."
                AssistantLanguage.ENGLISH -> "It is currently $timeStr."
            }
        }
        return when (language) {
            AssistantLanguage.HINGLISH ->
                "Internet offline hai. Main abhi torch, call, app open, volume, battery aur reminders offline chala sakta hoon. Network aate hi JARVIS Live wapas chalu ho jayega."
            AssistantLanguage.BENGLISH ->
                "Internet offline ache. Ami ekhon torch, call, app open, volume, battery ar reminder offline-e korte parbo. Network firlei JARVIS Live abar chalu hobe."
            AssistantLanguage.ENGLISH ->
                "Internet is currently offline. I can still run flashlight, calls, apps, volume, battery status, and reminders locally, and will resume JARVIS Live automatically when online."
        }
    }

    private fun String.containsAny(vararg needles: String): Boolean = needles.any { this.contains(it) }
}

interface OfflineSpeechCallbacks {
    fun onConnectivityChanged(isOnline: Boolean)
    fun onPartialTranscript(text: String)
    fun onFinalUtterance(text: String)
    fun onAudioRms(normalizedLevel: Float)
    fun onOfflineStatus(status: String)
}

/**
 * Resilient Android Connectivity & Multilingual Offline Speech Fallback Manager.
 *
 * Monitors validated internet connectivity via `ConnectivityManager.NetworkCallback`.
 * When internet drops during an active voice session, runs Android's native `SpeechRecognizer`
 * (`hi-IN` / `bn-IN` / `en-IN`, preferring offline recognition) paired with `OfflineTtsManager`,
 * and cleanly releases the microphone the moment validated connectivity returns so Gemini Live
 * can resume automatically.
 */
class OfflineSpeechFallbackManager(
    private val appContext: Context,
    private val offlineTts: OfflineTtsManager,
    private val callbacks: OfflineSpeechCallbacks
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }
    private val connectivityManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isFallbackActive = MutableStateFlow(false)
    val isFallbackActive: StateFlow<Boolean> = _isFallbackActive.asStateFlow()

    private val listeningLoopEnabled = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val networkCallbackRegistered = AtomicBoolean(false)
    private val simulatedOverride = AtomicBoolean(false)
    private val recognizerGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var pendingStartRunnable: Runnable? = null
    private var speechRecognizer: SpeechRecognizer? = null

    @Volatile
    private var activeLanguage: AssistantLanguage = AssistantLanguage.HINGLISH

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            updateOnlineState()
        }

        override fun onLost(network: Network) {
            updateOnlineState()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            updateOnlineState()
        }
    }

    init {
        ioScope.launch {
            if (isReleased.get()) return@launch
            if (!simulatedOverride.get()) {
                val initialOnline = checkCurrentlyOnline()
                if (!isReleased.get() && !simulatedOverride.get()) {
                    _isOnline.value = initialOnline
                }
            }
            runCatching {
                if (!isReleased.get() && networkCallbackRegistered.compareAndSet(false, true)) {
                    val request = NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    connectivityManager?.registerNetworkCallback(request, networkCallback)
                }
            }
        }
    }

    fun checkCurrentlyOnline(): Boolean {
        val cm = connectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun updateOnlineState() {
        if (isReleased.get() || simulatedOverride.get()) return
        val nowOnline = checkCurrentlyOnline()
        val prev = _isOnline.value
        if (nowOnline != prev) {
            _isOnline.value = nowOnline
            callbacks.onConnectivityChanged(nowOnline)
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun simulateConnectivityChangeForTest(isOnline: Boolean) {
        simulatedOverride.set(true)
        _isOnline.value = isOnline
        callbacks.onConnectivityChanged(isOnline)
    }

    fun startOfflineLoop(language: AssistantLanguage, announceSwitch: Boolean = true) {
        activeLanguage = language
        listeningLoopEnabled.set(true)
        _isFallbackActive.value = true
        focusController.acquire(FOCUS_TAG_OFFLINE_STT)

        if (announceSwitch) {
            val intro = when (language) {
                AssistantLanguage.HINGLISH -> "Internet chala gaya hai, offline mode on hai. Boliye."
                AssistantLanguage.BENGLISH -> "Internet chole geche, offline mode chalu holo. Bolun."
                AssistantLanguage.ENGLISH -> "Internet dropped. Switched to offline voice mode."
            }
            callbacks.onOfflineStatus(intro)
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "OfflineSpeechFallbackManager",
                message = "Offline switch caption shown (Pure Single-Voice Lock: robotic Android TTS suppressed)."
            )
            if (listeningLoopEnabled.get()) {
                scheduleRecognitionStart(delayMs = 250L)
            }
        } else {
            scheduleRecognitionStart(delayMs = 200L)
        }
    }

    fun speakAndContinueListening(replyText: String, language: AssistantLanguage) {
        activeLanguage = language
        callbacks.onOfflineStatus(replyText)
        stopRecognizerOnly()
        // V5 Pure Single-Voice Lock: never speak via robotic local Android TextToSpeech;
        // render visual offline status caption cleanly and resume recognition loop.
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
            component = "OfflineSpeechFallbackManager",
            message = "Offline reply rendered visually (Pure Single-Voice Lock: robotic Android TTS suppressed)."
        )
        com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.onTtsFinished()
        if (listeningLoopEnabled.get()) {
            scheduleRecognitionStart(delayMs = 250L)
        }
    }

    fun stopOfflineLoop() {
        listeningLoopEnabled.set(false)
        _isFallbackActive.value = false
        offlineTts.stop()
        com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.onTtsFinished()
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStartRunnable = null
        stopRecognizerOnly()
        focusController.release(FOCUS_TAG_OFFLINE_STT)
    }

    fun release() {
        isReleased.set(true)
        ioScope.cancel()
        stopOfflineLoop()
        if (networkCallbackRegistered.compareAndSet(true, false)) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        }
    }

    private fun scheduleRecognitionStart(delayMs: Long) {
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        val scheduledGen = recognizerGeneration.get()
        val runnable = Runnable {
            pendingStartRunnable = null
            if (!listeningLoopEnabled.get()) return@Runnable
            if (recognizerGeneration.get() != scheduledGen) return@Runnable
            startRecognizerOnMainThread()
        }
        pendingStartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun startRecognizerOnMainThread() {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            callbacks.onOfflineStatus("Offline speech recognizer unavailable on this device.")
            return
        }
        // Always tear down any prior recognizer SYNCHRONOUSLY before creating the new instance
        // so a posted runnable never destroys the newly allocated SpeechRecognizer.
        destroyRecognizerSynchronously()
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
            speechRecognizer = recognizer
            var latestRms = 0f
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    callbacks.onOfflineStatus("Offline listening (${activeLanguage.bcp47})...")
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    latestRms = normalized
                    if (normalized < 0.25f) {
                        com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.recordQuietFrameRms(normalized)
                    }
                    com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.onRmsFrame(rawRms = normalized)
                    callbacks.onAudioRms(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    callbacks.onAudioRms(0f)
                }

                override fun onError(error: Int) {
                    callbacks.onAudioRms(0f)
                    if (!listeningLoopEnabled.get()) return
                    val directive = com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
                        .onRecognizerError(error)
                    if (directive.requiresDestroyAndRecreate) {
                        stopRecognizerOnly()
                    }
                    if (directive.shouldRestart) {
                        scheduleRecognitionStart(directive.delayMs)
                    }
                }

                override fun onResults(results: Bundle?) {
                    callbacks.onAudioRms(0f)
                    com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.onRecognizerSuccess()
                    val heard = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (heard.isNotEmpty()) {
                        val isExplicitHoldCue = com.jarvis.assistant.hyperawareness.DirectedSpeechGate.isHoldOrSilenceCue(heard)
                        if (!isExplicitHoldCue) {
                            val hw = com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
                                .refreshHardwareCapabilities(appContext)
                            val echoVerdict = com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
                                .evaluateEchoShield(
                                    candidateTranscript = heard,
                                    inputRms = latestRms,
                                    isHeadsetRouted = hw.isHeadsetOrBluetoothRouted,
                                    shieldEnabled = true
                                )
                            if (echoVerdict.isSelfEchoBlocked) {
                                if (listeningLoopEnabled.get()) {
                                    scheduleRecognitionStart(350L)
                                }
                                return
                            }
                        }
                        callbacks.onFinalUtterance(heard)
                    } else if (listeningLoopEnabled.get()) {
                        scheduleRecognitionStart(450L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        callbacks.onPartialTranscript(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLanguage.bcp47)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, activeLanguage.bcp47)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.BASE_ENDPOINT_SILENCE_MS
                )
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.BASE_ENDPOINT_SILENCE_MS
                )
            }
            recognizer.startListening(intent)
        } catch (_: Exception) {
            if (listeningLoopEnabled.get()) {
                val directive = com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
                    .onRecognizerError(SpeechRecognizer.ERROR_AUDIO)
                scheduleRecognitionStart(directive.delayMs)
            }
        }
    }

    private fun destroyRecognizerSynchronously() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun stopRecognizerOnly() {
        val stopGen = recognizerGeneration.incrementAndGet()
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStartRunnable = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyRecognizerSynchronously()
        } else {
            mainHandler.post {
                if (recognizerGeneration.get() == stopGen) {
                    destroyRecognizerSynchronously()
                }
            }
        }
    }

    companion object {
        private const val FOCUS_TAG_OFFLINE_STT = "offline_stt"
    }
}
