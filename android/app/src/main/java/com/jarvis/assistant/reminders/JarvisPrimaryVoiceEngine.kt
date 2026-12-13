package com.jarvis.assistant.reminders

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.hyperawareness.AudioSessionCoordinator
import com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Unified JARVIS Original Neural Voice spoken-script engine shared across:
 * - Commitment Reminders (`CommitmentReminderPlaybackService`)
 * - 5-Second Test Voice Reminder
 * - Any scheduled reminder fallback playback needing original voice continuity
 *
 * Strictly enforces:
 * 1. Primary path: JARVIS Original Voice neural WAV synthesis (`9_000ms` timeout + 1 transient retry)
 *    played via `MediaPlayer` with transient AudioFocus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) and
 *    coordinated `AudioSessionCoordinator` + `VoiceHardwareResilienceManager` echo tail.
 * 2. Strict last-resort fallback: Native Android `TextToSpeech` is invoked ONLY if neural synthesis
 *    (plus retry) fails or WAV playback fails, always recording an explicit diagnostic reason.
 */
object JarvisPrimaryVoiceEngine {

    private const val TAG = "JarvisPrimaryVoice"
    const val SYNTHESIS_TIMEOUT_MS = 9_000
    const val RETRY_DELAY_MS = 250L
    const val MIN_VALID_WAV_BYTES = 1024L
    const val MAX_WAV_PLAYBACK_TIMEOUT_MS = 22_000L
    const val MAX_TTS_INIT_TIMEOUT_MS = 4_000L
    const val MAX_TTS_SPEAK_TIMEOUT_MS = 14_000L

    enum class VoicePlaybackPath {
        ORIGINAL_JARVIS_WAV,
        LAST_RESORT_LOCAL_TTS,
        SKIPPED_OR_CANCELLED,
        FAILED
    }

    data class VoicePlaybackResult(
        val spoken: Boolean,
        val path: VoicePlaybackPath,
        val diagnosticReason: String = ""
    )

    class PlaybackHandle {
        internal val cancelled = AtomicBoolean(false)

        @Volatile
        internal var activePlayer: MediaPlayer? = null

        @Volatile
        internal var activeTts: TextToSpeech? = null

        fun cancel() {
            cancelled.set(true)
            runCatching {
                activePlayer?.let { mp ->
                    if (mp.isPlaying) mp.stop()
                    mp.release()
                }
            }
            activePlayer = null
            runCatching {
                activeTts?.stop()
                activeTts?.shutdown()
            }
            activeTts = null
        }

        fun isCancelled(): Boolean = cancelled.get()
    }

    @Volatile
    internal var wavPlaybackOverrideForTesting: (suspend (ByteArray, AudioAttributes) -> Boolean)? = null

    @Volatile
    internal var ttsFallbackOverrideForTesting: (suspend (String, Locale, AudioAttributes) -> Boolean)? = null

    fun clearTestingOverrides() {
        wavPlaybackOverrideForTesting = null
        ttsFallbackOverrideForTesting = null
    }

    suspend fun speakScript(
        context: Context,
        script: String,
        useAlarmStream: Boolean = false,
        liftVolumeForUrgent: Boolean = false,
        languageOverride: AssistantLanguage? = null,
        sessionOwnerTag: String = "jarvis_primary_voice_reminder",
        timeoutMs: Int = SYNTHESIS_TIMEOUT_MS,
        handle: PlaybackHandle = PlaybackHandle()
    ): VoicePlaybackResult {
        val cleanText = CallerIntelligencePipeline.normalizeTextForSpeech(script, maxChars = 650).trim()
        if (cleanText.isEmpty() || handle.isCancelled()) {
            return VoicePlaybackResult(
                spoken = false,
                path = VoicePlaybackPath.SKIPPED_OR_CANCELLED,
                diagnosticReason = if (handle.isCancelled()) "cancelled_before_start" else "empty_script"
            )
        }

        val appCtx = context.applicationContext
        val language = languageOverride ?: ReminderVoiceCacheManager.resolveLanguage(appCtx)
        val synthesizer: ReminderVoiceSynthesizer =
            ReminderVoiceCacheManager.synthesizerOverrideForTesting ?: GeminiOriginalVoiceSynthesizer

        var wavBytes: ByteArray? = null
        var synthError: String? = null

        // Attempt 1 + up to 1 transient retry when online or under test double
        for (attempt in 0..1) {
            if (handle.isCancelled()) {
                return VoicePlaybackResult(
                    spoken = false,
                    path = VoicePlaybackPath.SKIPPED_OR_CANCELLED,
                    diagnosticReason = "cancelled_during_synthesis"
                )
            }
            wavBytes = try {
                withTimeoutOrNull(timeoutMs.toLong() + 1_000L) {
                    synthesizer.synthesizeWavSync(
                        context = appCtx,
                        script = cleanText,
                        languageCode = language.wireValue,
                        timeoutMs = timeoutMs
                    )
                }
            } catch (ex: Exception) {
                synthError = ex.message ?: ex.javaClass.simpleName
                Log.w(TAG, "Original voice synthesis attempt #${attempt + 1} threw: $synthError")
                null
            }

            if (wavBytes != null && wavBytes.size.toLong() > MIN_VALID_WAV_BYTES) {
                break
            }

            val canRetry = attempt == 0 && !handle.isCancelled() && (
                ReminderVoiceCacheManager.synthesizerOverrideForTesting != null ||
                    CallerIntelligencePipeline.isNetworkAvailable(appCtx)
                )
            if (canRetry) {
                delay(RETRY_DELAY_MS)
            } else {
                break
            }
        }

        if (handle.isCancelled()) {
            return VoicePlaybackResult(
                spoken = false,
                path = VoicePlaybackPath.SKIPPED_OR_CANCELLED,
                diagnosticReason = "cancelled_after_synthesis"
            )
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val validWav = wavBytes?.takeIf { it.size.toLong() > MIN_VALID_WAV_BYTES }
        var wavDiag = ""
        if (validWav != null) {
            val wavPlayed = AudioSessionCoordinator.withAudioSession(sessionOwnerTag) {
                VoiceHardwareResilienceManager.onTtsStarted(cleanText)
                try {
                    playWavBytes(
                        appContext = appCtx,
                        wavBytes = validWav,
                        audioAttributes = audioAttrs,
                        useAlarmStream = useAlarmStream,
                        liftVolumeForUrgent = liftVolumeForUrgent,
                        handle = handle
                    )
                } finally {
                    VoiceHardwareResilienceManager.onTtsFinished()
                }
            }
            if (wavPlayed) {
                com.jarvis.assistant.hyperawareness.UnifiedConversationMemory.recordTurn(
                    surface = com.jarvis.assistant.hyperawareness.UnifiedDialogueSurface.REMINDER,
                    role = com.jarvis.assistant.hyperawareness.UnifiedDialogueRole.JARVIS,
                    rawText = cleanText
                )
                return VoicePlaybackResult(
                    spoken = true,
                    path = VoicePlaybackPath.ORIGINAL_JARVIS_WAV,
                    diagnosticReason = ""
                )
            }
            if (handle.isCancelled()) {
                return VoicePlaybackResult(
                    spoken = false,
                    path = VoicePlaybackPath.SKIPPED_OR_CANCELLED,
                    diagnosticReason = "cancelled_during_wav_playback"
                )
            }
            wavDiag = "original_wav_playback_failed"
        } else {
            val backendDiag = CallerIntelligencePipeline.lastVoiceDiagnosticMessage.trim()
            wavDiag = listOfNotNull(
                "original_voice_synthesis_unavailable",
                synthError?.takeIf { it.isNotBlank() },
                backendDiag.takeIf { it.isNotBlank() }
            ).joinToString(": ")
        }

        // Strict last-resort fallback ONLY: Native Android TextToSpeech
        Log.w(TAG, "Falling back to last-resort local TTS ($wavDiag)")
        val locale = preferredTtsLocale(language)
        val ttsSpoken = AudioSessionCoordinator.withAudioSession("${sessionOwnerTag}_fallback_tts") {
            VoiceHardwareResilienceManager.onTtsStarted(cleanText)
            try {
                speakLastResortLocalTts(
                    appContext = appCtx,
                    script = cleanText,
                    locale = locale,
                    audioAttributes = audioAttrs,
                    handle = handle
                )
            } finally {
                VoiceHardwareResilienceManager.onTtsFinished()
            }
        }

        return if (ttsSpoken) {
            VoicePlaybackResult(
                spoken = true,
                path = VoicePlaybackPath.LAST_RESORT_LOCAL_TTS,
                diagnosticReason = wavDiag
            )
        } else {
            VoicePlaybackResult(
                spoken = false,
                path = if (handle.isCancelled()) {
                    VoicePlaybackPath.SKIPPED_OR_CANCELLED
                } else {
                    VoicePlaybackPath.FAILED
                },
                diagnosticReason = "$wavDiag; local_tts_failed"
            )
        }
    }

    private suspend fun playWavBytes(
        appContext: Context,
        wavBytes: ByteArray,
        audioAttributes: AudioAttributes,
        useAlarmStream: Boolean,
        liftVolumeForUrgent: Boolean,
        handle: PlaybackHandle
    ): Boolean {
        val override = wavPlaybackOverrideForTesting
        if (override != null) {
            return runCatching { override.invoke(wavBytes, audioAttributes) }.getOrDefault(false)
        }

        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        var savedVolume: Int? = null
        var focusRequest: AudioFocusRequest? = null
        var tempFile: File? = null

        return try {
            focusRequest = requestTransientFocus(audioManager, audioAttributes, streamType)
            if (liftVolumeForUrgent && audioManager != null) {
                savedVolume = temporarilyLiftVolume(audioManager, streamType)
            }

            val dir = File(appContext.cacheDir, "jarvis_voice_tmp").apply {
                if (!exists()) mkdirs()
            }
            val wavFile = File(dir, "primary_${UUID.randomUUID()}.wav")
            tempFile = wavFile
            FileOutputStream(wavFile).use { fos ->
                fos.write(wavBytes)
                fos.flush()
            }

            if (handle.isCancelled()) return false

            withTimeoutOrNull(MAX_WAV_PLAYBACK_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val mp = MediaPlayer()
                    handle.activePlayer = mp
                    cont.invokeOnCancellation {
                        runCatching { mp.stop() }
                        runCatching { mp.release() }
                        if (handle.activePlayer === mp) handle.activePlayer = null
                    }
                    try {
                        mp.setAudioAttributes(audioAttributes)
                        mp.setDataSource(wavFile.absolutePath)
                        mp.setOnCompletionListener { player ->
                            runCatching { player.release() }
                            if (handle.activePlayer === player) handle.activePlayer = null
                            if (cont.isActive) cont.resume(true)
                        }
                        mp.setOnErrorListener { player, what, extra ->
                            Log.w(TAG, "MediaPlayer error ($what/$extra) on temporary WAV")
                            runCatching { player.release() }
                            if (handle.activePlayer === player) handle.activePlayer = null
                            if (cont.isActive) cont.resume(false)
                            true
                        }
                        mp.prepare()
                        mp.start()
                    } catch (ex: Exception) {
                        Log.w(TAG, "MediaPlayer setup failed: ${ex.message}")
                        runCatching { mp.release() }
                        if (handle.activePlayer === mp) handle.activePlayer = null
                        if (cont.isActive) cont.resume(false)
                    }
                }
            } ?: false
        } catch (ex: Exception) {
            Log.w(TAG, "playWavBytes failed: ${ex.message}")
            false
        } finally {
            runCatching {
                handle.activePlayer?.let { mp ->
                    if (mp.isPlaying) mp.stop()
                    mp.release()
                }
            }
            handle.activePlayer = null
            if (savedVolume != null && audioManager != null) {
                runCatching { audioManager.setStreamVolume(streamType, savedVolume, 0) }
            }
            abandonTransientFocus(audioManager, focusRequest)
            runCatching { tempFile?.delete() }
        }
    }

    private suspend fun speakLastResortLocalTts(
        appContext: Context,
        script: String,
        locale: Locale,
        audioAttributes: AudioAttributes,
        handle: PlaybackHandle
    ): Boolean {
        val override = ttsFallbackOverrideForTesting
        if (override != null) {
            return runCatching { override.invoke(script, locale, audioAttributes) }.getOrDefault(false)
        }

        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var focusRequest: AudioFocusRequest? = null
        var ttsRef: TextToSpeech? = null
        return try {
            focusRequest = requestTransientFocus(audioManager, audioAttributes, AudioManager.STREAM_MUSIC)
            val initDeferred = CompletableDeferred<Boolean>()
            val tts = TextToSpeech(appContext) { status ->
                initDeferred.complete(status == TextToSpeech.SUCCESS)
            }
            ttsRef = tts
            handle.activeTts = tts

            val initialized = withTimeoutOrNull(MAX_TTS_INIT_TIMEOUT_MS) { initDeferred.await() } == true
            if (!initialized || handle.isCancelled()) {
                return false
            }

            runCatching { tts.setAudioAttributes(audioAttributes) }
            runCatching {
                val res = tts.setLanguage(locale)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale("en", "IN"))
                }
            }

            val utteranceId = "jarvis_primary_tts_${UUID.randomUUID()}"
            val speakDone = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) {
                    if (id == utteranceId) speakDone.complete(true)
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id == utteranceId) speakDone.complete(false)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) speakDone.complete(false)
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) speakDone.complete(false)
                }
            })

            val speakCode = tts.speak(script, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (speakCode != TextToSpeech.SUCCESS) {
                false
            } else {
                withTimeoutOrNull(MAX_TTS_SPEAK_TIMEOUT_MS) { speakDone.await() } == true
            }
        } catch (ex: Exception) {
            Log.w(TAG, "Last-resort local TTS error: ${ex.message}")
            false
        } finally {
            runCatching {
                ttsRef?.stop()
                ttsRef?.shutdown()
            }
            if (handle.activeTts === ttsRef) {
                handle.activeTts = null
            }
            abandonTransientFocus(audioManager, focusRequest)
        }
    }

    private fun preferredTtsLocale(language: AssistantLanguage): Locale {
        return when (language) {
            AssistantLanguage.HINGLISH -> Locale("hi", "IN")
            AssistantLanguage.BENGLISH -> Locale("bn", "IN")
            AssistantLanguage.ENGLISH -> Locale("en", "IN")
        }
    }

    private fun requestTransientFocus(
        audioManager: AudioManager?,
        attrs: AudioAttributes,
        legacyStreamType: Int
    ): AudioFocusRequest? {
        if (audioManager == null) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .build()
                audioManager.requestAudioFocus(req)
                req
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    legacyStreamType,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                null
            }
        }.getOrNull()
    }

    private fun abandonTransientFocus(audioManager: AudioManager?, req: AudioFocusRequest?) {
        if (audioManager == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(null) }
        }
    }

    private fun temporarilyLiftVolume(am: AudioManager, streamType: Int): Int? {
        return runCatching {
            val current = am.getStreamVolume(streamType)
            val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val targetMin = (max * 0.65f).toInt().coerceAtLeast(1)
            if (current < targetMin) {
                am.setStreamVolume(streamType, targetMin, 0)
                current
            } else {
                null
            }
        }.getOrNull()
    }
}
