package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock

enum class EphemeralVoiceOutcome {
    SPOKEN_NATIVE_GEMINI,
    DOWNGRADED_WHISPER_CARD_AUDIO_BUSY,
    DOWNGRADED_WHISPER_CARD_TIMEOUT,
    DOWNGRADED_WHISPER_CARD_OFFLINE_OR_FAILED
}

data class EphemeralNativeVoiceResult(
    val spoken: Boolean,
    val outcome: EphemeralVoiceOutcome,
    val voiceIdUsed: String,
    val reason: String,
    val audioFocusAbandoned: Boolean = true
)

data class BackgroundAudioSafetyCheck(
    val allowSpeakerPlayback: Boolean,
    val reason: String
)

/**
 * JARVIS V4.5 Safeguard #1 — 3-Tier Background Survival & Ephemeral Native Voice Locks (API 35–37 Safe).
 *
 * 1. Ephemeral One-Shot Native Voice:
 *    When Live Voice is OFF, background proactive checks use lightweight text-only generation and
 *    speak approved `[PROACTIVE_SPEAK]` lines via a single-turn Ephemeral Native Audio request
 *    locked to JARVIS's exact Gemini Native Voice ID (`AssistantPersonality.LIVE_VOICE_NAME`),
 *    with strict 8,000ms timeout, instant teardown, and silent Whisper Card fallback (ZERO robotic Android TTS).
 * 2. Background Mic FGS Crash Guard:
 *    NEVER starts `FOREGROUND_SERVICE_TYPE_MICROPHONE` or auto-opens mic from background/lockscreen;
 *    delivers playback-only + 1-Tap Reply Whisper Card and catches `ForegroundServiceStartNotAllowedException`.
 * 3. Game/VoIP Audio-Focus Guard:
 *    Downgrades background proactive speaker playback to Whisper Card whenever `AudioManager.mode` is
 *    `MODE_IN_CALL`, `MODE_IN_COMMUNICATION` (BGMI/WhatsApp/Discord voice), or `isMusicActive == true`;
 *    requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and ALWAYS calls `abandonAudioFocusRequest()` in `finally`.
 * 4. Unlock Debounce (`>= 8000ms` after `ACTION_USER_PRESENT`) & Persistent HTTP 429 Shield across restarts.
 * 5. Process-Death Survival rehydration for `UnifiedConversationMemory`, `SocialContextShield`,
 *    `QuietCoWorkingMode`, and HTTP 429 backoff.
 */
object BackgroundSurvivalLocks {

    const val EPHEMERAL_VOICE_TIMEOUT_MS = 8_000L
    const val UNLOCK_DEBOUNCE_DWELL_MS = 8_000L

    private const val PREFS_NAME = "jarvis_v45_persistence_prefs"
    private const val KEY_HTTP_429_COUNT = "http_429_consecutive_count"
    private const val KEY_HTTP_429_UNTIL = "http_429_cooldown_until_ms"
    private const val KEY_LAST_UNLOCK_AT = "last_user_present_unlock_ms"

    @Volatile
    var clockOverrideForTesting: Clock? = null

    @Volatile
    var lastUserPresentUnlockAtMs: Long = 0L

    private val lifecycleCallbacksRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
    private val activeActivityTokens = java.util.Collections.synchronizedSet(HashSet<Int>())
    private val startedActivityCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val configChangeGraceUntilMs = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var currentResumedActivityRef: java.lang.ref.WeakReference<android.app.Activity>? = null

    /**
     * Returns the currently resumed non-finishing foreground Activity (excluding translucent
     * AssistTriggerActivity) for 100% BAL-proof `activity.startActivity(intent)` launches.
     */
    @JvmStatic
    fun getCurrentResumedActivity(): android.app.Activity? {
        val act = currentResumedActivityRef?.get() ?: return null
        if (act.isFinishing || act.isDestroyed) return null
        if (act.javaClass.simpleName == "AssistTriggerActivity") return null
        return act
    }

    @Volatile
    var isAppInForegroundProvider: () -> Boolean = {
        activeActivityTokens.isNotEmpty() ||
            startedActivityCount.get() > 0 ||
            System.currentTimeMillis() < configChangeGraceUntilMs.get()
    }

    fun registerLifecycleCallbacksOnce(application: android.app.Application) {
        if (!lifecycleCallbacksRegistered.compareAndSet(false, true)) return
        application.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) {
                if (activity.javaClass.simpleName != "AssistTriggerActivity") {
                    configChangeGraceUntilMs.set(0L)
                    activeActivityTokens.add(System.identityHashCode(activity))
                    com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateForegroundState(true)
                    com.jarvis.assistant.diagnostics.MainThreadWatchdog.setAppForeground(true)
                }
            }
            override fun onActivityResumed(activity: android.app.Activity) {
                if (activity.javaClass.simpleName != "AssistTriggerActivity") {
                    currentResumedActivityRef = java.lang.ref.WeakReference(activity)
                    com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateForegroundState(true)
                    com.jarvis.assistant.diagnostics.MainThreadWatchdog.setAppForeground(true)
                }
            }
            override fun onActivityPaused(activity: android.app.Activity) {
                if (currentResumedActivityRef?.get() === activity) {
                    currentResumedActivityRef = null
                }
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                activeActivityTokens.remove(System.identityHashCode(activity))
                if (currentResumedActivityRef?.get() === activity) {
                    currentResumedActivityRef = null
                }
                if (activity.isChangingConfigurations) {
                    configChangeGraceUntilMs.set(System.currentTimeMillis() + 1_500L)
                } else {
                    configChangeGraceUntilMs.set(0L)
                    if (activeActivityTokens.isEmpty()) {
                        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateForegroundState(false)
                        com.jarvis.assistant.diagnostics.MainThreadWatchdog.setAppForeground(false)
                    }
                }
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) {
                activeActivityTokens.remove(System.identityHashCode(activity))
                if (currentResumedActivityRef?.get() === activity) {
                    currentResumedActivityRef = null
                }
            }
        })
    }

    fun onActivityStarted() {
        configChangeGraceUntilMs.set(0L)
        startedActivityCount.incrementAndGet()
        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateForegroundState(true)
    }

    fun onActivityStopped(isConfigurationChange: Boolean) {
        val next = startedActivityCount.decrementAndGet()
        if (next < 0) startedActivityCount.set(0)
        if (isConfigurationChange) {
            configChangeGraceUntilMs.set(System.currentTimeMillis() + 1_500L)
        } else {
            configChangeGraceUntilMs.set(0L)
            if (activeActivityTokens.isEmpty() && startedActivityCount.get() == 0) {
                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateForegroundState(false)
            }
        }
    }

    @JvmStatic
    fun isAppCurrentlyInForeground(): Boolean = isAppInForegroundProvider()

    @Volatile
    var audioFocusObserverForTesting: ((event: String) -> Unit)? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    // -------------------------------------------------------------------------
    // 1. Background Mic FGS Crash Guard (API 35–37 Safe)
    // -------------------------------------------------------------------------

    /**
     * Android 15–17 strictly forbid starting `FOREGROUND_SERVICE_TYPE_MICROPHONE` from background
     * or lockscreen contexts. Always returns `false` unless app is actively foregrounded & unlocked.
     */
    fun canStartMicrophoneForegroundService(
        isAppInForeground: Boolean,
        isDeviceLocked: Boolean
    ): Boolean {
        return isAppInForeground && !isDeviceLocked
    }

    /**
     * Background/lockscreen proactive check-ins NEVER auto-open the microphone;
     * they deliver playback-only + 1-Tap Reply Whisper Card.
     */
    fun shouldAutoOpenBackgroundMic(
        isAppInForeground: Boolean,
        isDeviceLocked: Boolean
    ): Boolean {
        return isAppInForeground && !isDeviceLocked
    }

    fun safeStartForegroundService(context: Context, intent: Intent): Boolean {
        return try {
            ContextCompat.startForegroundService(context.applicationContext, intent)
            true
        } catch (_: IllegalStateException) {
            // Covers Android 12+ ForegroundServiceStartNotAllowedException (extends IllegalStateException)
            // without triggering NewApi Android Lint errors on minSdk < 31.
            false
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    // -------------------------------------------------------------------------
    // 2. Game / VoIP / Active-Media Audio-Focus Guard
    // -------------------------------------------------------------------------

    fun evaluateBackgroundPlaybackAudioSafety(
        context: Context,
        audioModeOverride: Int? = null,
        isMusicActiveOverride: Boolean? = null
    ): BackgroundAudioSafetyCheck {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mode = audioModeOverride ?: runCatching { am?.mode ?: AudioManager.MODE_NORMAL }
            .getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_IN_CALL) {
            return BackgroundAudioSafetyCheck(false, "audio_mode_in_call")
        }
        if (mode == AudioManager.MODE_IN_COMMUNICATION) {
            return BackgroundAudioSafetyCheck(false, "audio_mode_in_communication_voip_or_game")
        }
        val musicActive = isMusicActiveOverride ?: runCatching { am?.isMusicActive == true }.getOrDefault(false)
        if (musicActive) {
            return BackgroundAudioSafetyCheck(false, "active_media_playback_detected")
        }
        return BackgroundAudioSafetyCheck(true, "audio_route_clear")
    }

    /**
     * Executes [block] under `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and guarantees
     * `abandonAudioFocusRequest()` runs inside `finally` even if playback throws or times out.
     */
    suspend fun <T> withTransientMayDuckAudioFocus(
        context: Context,
        block: suspend () -> T
    ): Pair<T, Boolean> {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var focusRequest: AudioFocusRequest? = null
        var abandoned = false
        try {
            if (am != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener { /* transient playback */ }
                        .build()
                    focusRequest = req
                    runCatching { am.requestAudioFocus(req) }
                    audioFocusObserverForTesting?.invoke("REQUEST_TRANSIENT_MAY_DUCK")
                } else {
                    @Suppress("DEPRECATION")
                    runCatching {
                        am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    }
                    audioFocusObserverForTesting?.invoke("REQUEST_TRANSIENT_MAY_DUCK")
                }
            }
            val result = block()
            return result to true
        } finally {
            if (am != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                    runCatching { am.abandonAudioFocusRequest(focusRequest) }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { am.abandonAudioFocus(null) }
                }
                abandoned = true
                audioFocusObserverForTesting?.invoke("ABANDON_AUDIO_FOCUS")
            } else {
                abandoned = true
            }
            @Suppress("UNUSED_EXPRESSION")
            abandoned
        }
    }

    // -------------------------------------------------------------------------
    // 3. Ephemeral One-Shot Native Voice (8,000ms Timeout, Zero Robotic TTS)
    // -------------------------------------------------------------------------

    fun resolveLockedNativeVoiceId(context: Context): String {
        val configured = runCatching {
            CallerIntelligencePipeline.resolveConfiguredVoiceName(context.applicationContext)
        }.getOrNull()
        return AssistantPersonality.sanitizePrebuiltVoiceName(configured ?: AssistantPersonality.LIVE_VOICE_NAME)
    }

    /**
     * Speaks an approved `[PROACTIVE_SPEAK]` line via a single-turn Ephemeral Gemini Native Audio
     * request (exact same locked Voice ID, strict 8000ms timeout, instant teardown).
     * Never falls back to robotic Android TTS — downgrades silently to Clay UI Whisper Card instead.
     */
    suspend fun speakEphemeralProactiveNativeVoice(
        context: Context,
        rawProsodyText: String,
        languageCode: String = "hi-IN",
        bondStage: BondStage = BondStage.STAGE_2_PLAYFUL_BUDDY,
        timeoutMs: Long = EPHEMERAL_VOICE_TIMEOUT_MS,
        audioModeOverride: Int? = null,
        isMusicActiveOverride: Boolean? = null,
        ephemeralSpeaker: (suspend (text: String, voiceId: String, stage: BondStage) -> ProsodyPlaybackResult)? = null
    ): EphemeralNativeVoiceResult {
        val appCtx = context.applicationContext
        val voiceId = resolveLockedNativeVoiceId(appCtx)

        val audioSafety = evaluateBackgroundPlaybackAudioSafety(
            context = appCtx,
            audioModeOverride = audioModeOverride,
            isMusicActiveOverride = isMusicActiveOverride
        )
        if (!audioSafety.allowSpeakerPlayback) {
            return EphemeralNativeVoiceResult(
                spoken = false,
                outcome = EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_AUDIO_BUSY,
                voiceIdUsed = voiceId,
                reason = audioSafety.reason,
                audioFocusAbandoned = true
            )
        }

        // V5 Precision Lock: Apply strict 1-Cue Cap on Background One-Shot Ephemeral Audio (8000ms timeout)
        val ephemeralCueDecision = NativeVocalMicroExpressionDirector.selectMicroExpression(
            userText = rawProsodyText,
            bondStageNumber = bondStage.stageNumber,
            isBackgroundEphemeralAudio = true,
            nowMillis = nowMs()
        )
        val safeTextForEphemeral = NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText(rawProsodyText)
            .ifBlank { rawProsodyText }

        val (playbackResult, focusHandled) = withTransientMayDuckAudioFocus(appCtx) {
            withTimeoutOrNull(timeoutMs.coerceIn(500L, EPHEMERAL_VOICE_TIMEOUT_MS)) {
                if (ephemeralSpeaker != null) {
                    runCatching { ephemeralSpeaker.invoke(safeTextForEphemeral, voiceId, bondStage) }.getOrNull()
                } else {
                    runCatching {
                        PlayfulTtsModulator.speakViaPipeline(
                            context = appCtx,
                            rawText = if (ephemeralCueDecision.ephemeralSingleCueCapped) safeTextForEphemeral else rawProsodyText,
                            languageCode = languageCode,
                            bondStage = bondStage
                        )
                    }.getOrNull()
                }
            }
        }

        if (playbackResult == null) {
            return EphemeralNativeVoiceResult(
                spoken = false,
                outcome = EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_TIMEOUT,
                voiceIdUsed = voiceId,
                reason = "ephemeral_native_voice_timeout_${timeoutMs}ms_silent_whisper_fallback",
                audioFocusAbandoned = focusHandled
            )
        }

        return if (playbackResult.played && playbackResult.source == ProsodyPlaybackSource.NEURAL_GEMINI_TTS) {
            EphemeralNativeVoiceResult(
                spoken = true,
                outcome = EphemeralVoiceOutcome.SPOKEN_NATIVE_GEMINI,
                voiceIdUsed = voiceId,
                reason = "ephemeral_native_gemini_spoken",
                audioFocusAbandoned = focusHandled
            )
        } else {
            EphemeralNativeVoiceResult(
                spoken = false,
                outcome = EphemeralVoiceOutcome.DOWNGRADED_WHISPER_CARD_OFFLINE_OR_FAILED,
                voiceIdUsed = voiceId,
                reason = playbackResult.fallbackReason.ifBlank { "silent_whisper_card_lock" },
                audioFocusAbandoned = focusHandled
            )
        }
    }

    // -------------------------------------------------------------------------
    // 4. Unlock Debounce (>= 8000ms Dwell) & Persistent HTTP 429 Shield
    // -------------------------------------------------------------------------

    fun recordUserPresentUnlock(context: Context? = null, nowMillis: Long = nowMs()) {
        lastUserPresentUnlockAtMs = nowMillis
        context?.let {
            runCatching {
                it.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_LAST_UNLOCK_AT, nowMillis)
                    .apply()
            }
        }
    }

    fun hasSatisfiedUnlockDwell(nowMillis: Long = nowMs()): Boolean {
        val unlockedAt = lastUserPresentUnlockAtMs
        if (unlockedAt <= 0L) return true
        return (nowMillis - unlockedAt) >= UNLOCK_DEBOUNCE_DWELL_MS
    }

    fun persistHttp429State(context: Context, consecutiveCount: Int, cooldownUntilMs: Long) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_HTTP_429_COUNT, consecutiveCount.coerceAtLeast(0))
                .putLong(KEY_HTTP_429_UNTIL, cooldownUntilMs.coerceAtLeast(0L))
                .apply()
        }
    }

    fun readPersistedHttp429State(context: Context): Pair<Int, Long> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_HTTP_429_COUNT, 0) to prefs.getLong(KEY_HTTP_429_UNTIL, 0L)
    }

    fun clearHttp429State(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_HTTP_429_COUNT)
                .remove(KEY_HTTP_429_UNTIL)
                .commit()
        }
    }

    /**
     * Rehydrates all process-death-sensitive V4.5/V5 singletons cleanly on cold start or Worker boot.
     */
    fun rehydrateAllAfterProcessRestart(context: Context, nowMillis: Long = nowMs()) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        lastUserPresentUnlockAtMs = prefs.getLong(KEY_LAST_UNLOCK_AT, 0L)
        UnifiedConversationMemory.hydrateFromDisk(appCtx)
        SocialContextShield.hydrateFromDisk(appCtx, nowMillis)
        QuietCoWorkingMode.hydrateFromDisk(appCtx)
        CallerIntelligencePipeline.rehydrateHttp429FromDisk(appCtx, nowMillis)
        runCatching {
            IdentityRenameBridge.hydrateFromManifest(appCtx, nowMillis)
        }
    }

    fun clearForTesting(context: Context? = null) {
        clockOverrideForTesting = null
        lastUserPresentUnlockAtMs = 0L
        activeActivityTokens.clear()
        startedActivityCount.set(0)
        configChangeGraceUntilMs.set(0L)
        isAppInForegroundProvider = {
            activeActivityTokens.isNotEmpty() ||
                startedActivityCount.get() > 0 ||
                System.currentTimeMillis() < configChangeGraceUntilMs.get()
        }
        audioFocusObserverForTesting = null
        context?.let {
            runCatching {
                it.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_HTTP_429_COUNT)
                    .remove(KEY_HTTP_429_UNTIL)
                    .remove(KEY_LAST_UNLOCK_AT)
                    .apply()
            }
        }
    }
}
