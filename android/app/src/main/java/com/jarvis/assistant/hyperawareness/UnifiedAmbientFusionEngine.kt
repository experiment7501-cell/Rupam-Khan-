package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.ResponsePacingGear
import com.jarvis.assistant.voice.SilentHoldMuteController
import com.jarvis.assistant.voice.VapPauseClass
import com.jarvis.assistant.voice.VapTurnDecision
import com.jarvis.assistant.voice.VoiceActivityProjectionEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * JARVIS V7 Wave 4 — Layer 5 Unified Ambient Fusion Engine.
 *
 * Implements:
 * - **Live-Camera-Only 7-Gesture Awareness**: Activated ONLY while Live Camera or Visual
 *   Co-Presence is active (Decision #3). Strictly enforces Privacy Firewall, `LOW_LIGHT_UNKNOWN`
 *   luminance guard, and uniform `>= 450ms` temporal debounce across ALL 7 gestures including
 *   `FINGER_TO_LIPS` and `HAND_WAVE` (Lock 3), using pure Kotlin with ZERO unverified `.so` libs.
 * - **Continuous 90-Minute Screen-Time & Physical Care Fusion**: Fuses uninterrupted phone/PC
 *   screen duration (`>= 90 min`), `ZeroTouchPcTunnel` context, meal/hydration/late-night clock,
 *   and open commitments into ONE warm buddy check-in + care remark (Decision #4).
 * - **Multimodal VAP Turn-Taking Fusion**: Blends `VoiceActivityProjectionEngine` pauses with
 *   confirmed `HEAD_NOD` / `GAZE_AWAY` / `FACEPALM` / `TIRED_SLUMP` visual cues.
 * - **Zero-Creepiness Filter**: Strips all literal sensor/telemetry terms before reaching Wave 3's
 *   `<= 100`-token `ContextBudgetOrchestrator`.
 */
object UnifiedAmbientFusionEngine {

    const val MIN_GESTURE_DEBOUNCE_MS = 450L
    const val LOW_LIGHT_LUMA_THRESHOLD = 0.12f // ~28/255 matching FaceGuard dark-room guard
    const val CARE_THRESHOLD_MINUTES = 90
    const val IDLE_RESET_GAP_MS = 10L * 60_000L
    const val CARE_COOLDOWN_MS = 90L * 60_000L
    const val VISUAL_CUE_FRESH_TTL_MS = 8_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    @Volatile
    var frameClassifier: AmbientFrameGestureClassifier = AmbientFrameGestureClassifier { sample ->
        when {
            sample.faceCount > 1 || sample.isStrangerDetected -> CameraMicroGesture.STRANGER_OR_MULTI_FACE
            sample.confidence >= 0.45f -> sample.candidateGesture
            else -> CameraMicroGesture.NONE
        }
    }

    private fun nowMs(explicit: Long? = null): Long =
        explicit ?: clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val _snapshot = MutableStateFlow(Wave4AmbientSnapshot())
    val snapshot: StateFlow<Wave4AmbientSnapshot> = _snapshot.asStateFlow()

    // Temporal debounce state (protected by lock)
    private var pendingGestureCandidate: CameraMicroGesture = CameraMicroGesture.NONE
    private var pendingGestureStartedAtMs: Long = 0L
    private var lastConfirmedGesture: CameraMicroGesture = CameraMicroGesture.NONE
    private var lastConfirmedGestureAtMs: Long = 0L
    private var fatigueCareActiveUntilMs: Long = 0L

    // Continuous active screen-time state (protected by lock)
    private var streakStartedAtMs: Long = 0L
    private var lastActiveScreenSampleMs: Long = 0L
    private var lastCareNudgeEmittedAtMs: Long = 0L
    private var careNudgeIndex: Int = 0

    /**
     * Pure-Kotlin Y-plane luminance calculator (CameraX ImageProxy Y buffer -> [0.0, 1.0])
     * requiring zero native `.so` libraries.
     */
    fun computeMeanLuma0To1(yPlaneBytes: ByteArray): Float {
        if (yPlaneBytes.isEmpty()) return 0f
        var sum = 0L
        val step = (yPlaneBytes.size / 1024).coerceAtLeast(1)
        var count = 0
        var i = 0
        while (i < yPlaneBytes.size) {
            sum += (yPlaneBytes[i].toInt() and 0xFF)
            count++
            i += step
        }
        if (count == 0) return 0f
        return (sum.toFloat() / (count * 255.0f)).coerceIn(0f, 1f)
    }

    /**
     * Processes one live camera frame cleanly behind:
     * 1) Active Live Camera / Visual Co-Presence gate (never runs when camera is off)
     * 2) 4-Layer Banking/OTP Privacy Firewall
     * 3) `LOW_LIGHT_UNKNOWN` dark-room luminance guard
     * 4) Uniform `450ms` temporal stability debounce across ALL 7 gestures
     */
    fun processCameraFrame(
        context: Context,
        sample: CameraFrameSample,
        isLiveCameraOrCoPresenceActive: Boolean = VisualCoPresenceEngine.currentState.active,
        audioEngine: NativeAudioEngine? = null,
        liveClient: GeminiLiveClient? = null
    ): GestureRecognitionResult {
        val appCtx = context.applicationContext
        if (!isLiveCameraOrCoPresenceActive) {
            synchronized(lock) {
                pendingGestureCandidate = CameraMicroGesture.NONE
                pendingGestureStartedAtMs = 0L
                _snapshot.value = _snapshot.value.copy(liveCameraActive = false)
            }
            return GestureRecognitionResult(
                activeCameraGatePassed = false,
                privacyBlocked = false,
                lowLightUnknown = false,
                confirmedGesture = CameraMicroGesture.NONE,
                pendingGesture = CameraMicroGesture.NONE,
                debounced = false,
                silentHoldTriggered = false,
                wingmanShieldTriggered = false,
                careSofteningActive = false,
                witGainForcedZero = false,
                reason = "camera_not_active_idle_blocked"
            )
        }

        // Privacy Firewall Gate (Manual pause + VisualCoPresence 4-layer package/FLAG_SECURE/OTP firewall)
        val firewall = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = sample.foregroundPackage,
            isFlagSecureWindow = sample.isFlagSecureWindow,
            visibleScreenHint = sample.visibleScreenHint
        )
        if (PrivacyShieldFirewall.isManuallyPaused.value || !firewall.allowed) {
            synchronized(lock) {
                pendingGestureCandidate = CameraMicroGesture.NONE
                pendingGestureStartedAtMs = 0L
            }
            return GestureRecognitionResult(
                activeCameraGatePassed = true,
                privacyBlocked = true,
                lowLightUnknown = false,
                confirmedGesture = CameraMicroGesture.NONE,
                pendingGesture = CameraMicroGesture.NONE,
                debounced = false,
                silentHoldTriggered = false,
                wingmanShieldTriggered = false,
                careSofteningActive = false,
                witGainForcedZero = true,
                reason = if (PrivacyShieldFirewall.isManuallyPaused.value) "privacy_shield_paused" else firewall.blockedReason
            )
        }

        // Dark-room LOW_LIGHT_UNKNOWN Luminance Guard (never false-triggers stranger or hush)
        if (sample.lumaMean0To1 < LOW_LIGHT_LUMA_THRESHOLD) {
            synchronized(lock) {
                pendingGestureCandidate = CameraMicroGesture.NONE
                pendingGestureStartedAtMs = 0L
                _snapshot.value = _snapshot.value.copy(
                    liveCameraActive = true,
                    lowLightSuppressed = true
                )
            }
            return GestureRecognitionResult(
                activeCameraGatePassed = true,
                privacyBlocked = false,
                lowLightUnknown = true,
                confirmedGesture = CameraMicroGesture.LOW_LIGHT_UNKNOWN,
                pendingGesture = CameraMicroGesture.NONE,
                debounced = false,
                silentHoldTriggered = false,
                wingmanShieldTriggered = false,
                careSofteningActive = false,
                witGainForcedZero = false,
                reason = "low_light_unknown_guard"
            )
        }

        val rawCandidate = if (sample.faceCount > 1 || sample.isStrangerDetected) {
            CameraMicroGesture.STRANGER_OR_MULTI_FACE
        } else {
            frameClassifier.classifyFrame(sample)
        }

        if (rawCandidate == CameraMicroGesture.NONE || rawCandidate == CameraMicroGesture.LOW_LIGHT_UNKNOWN) {
            synchronized(lock) {
                pendingGestureCandidate = CameraMicroGesture.NONE
                pendingGestureStartedAtMs = 0L
                _snapshot.value = _snapshot.value.copy(
                    liveCameraActive = true,
                    lowLightSuppressed = false
                )
            }
            return GestureRecognitionResult(
                activeCameraGatePassed = true,
                privacyBlocked = false,
                lowLightUnknown = false,
                confirmedGesture = CameraMicroGesture.NONE,
                pendingGesture = CameraMicroGesture.NONE,
                debounced = false,
                silentHoldTriggered = false,
                wingmanShieldTriggered = false,
                careSofteningActive = false,
                witGainForcedZero = false,
                reason = "no_gesture_present"
            )
        }

        // Uniform >= 450ms Temporal Stability Debounce (applies to ALL 7 gestures incl. FINGER_TO_LIPS & HAND_WAVE)
        val elapsedDebounceMs: Long
        synchronized(lock) {
            if (pendingGestureCandidate != rawCandidate || pendingGestureStartedAtMs <= 0L) {
                pendingGestureCandidate = rawCandidate
                pendingGestureStartedAtMs = sample.nowMs
                _snapshot.value = _snapshot.value.copy(
                    liveCameraActive = true,
                    lowLightSuppressed = false
                )
                elapsedDebounceMs = 0L
            } else {
                elapsedDebounceMs = (sample.nowMs - pendingGestureStartedAtMs).coerceAtLeast(0L)
            }
        }

        if (elapsedDebounceMs < MIN_GESTURE_DEBOUNCE_MS) {
            return GestureRecognitionResult(
                activeCameraGatePassed = true,
                privacyBlocked = false,
                lowLightUnknown = false,
                confirmedGesture = CameraMicroGesture.NONE,
                pendingGesture = rawCandidate,
                debounced = false,
                silentHoldTriggered = false,
                wingmanShieldTriggered = false,
                careSofteningActive = false,
                witGainForcedZero = false,
                reason = "debouncing_under_450ms"
            )
        }

        // Debounced confirmation >= 450ms reached
        synchronized(lock) {
            lastConfirmedGesture = rawCandidate
            lastConfirmedGestureAtMs = sample.nowMs
            pendingGestureCandidate = rawCandidate
            if (rawCandidate == CameraMicroGesture.FACEPALM || rawCandidate == CameraMicroGesture.TIRED_SLUMP) {
                fatigueCareActiveUntilMs = sample.nowMs + 45_000L
            }
            _snapshot.value = _snapshot.value.copy(
                liveCameraActive = true,
                lastConfirmedGesture = rawCandidate,
                lastConfirmedGestureAtMs = sample.nowMs,
                lowLightSuppressed = false
            )
        }

        var silentHoldTriggered = false
        var wingmanTriggered = false
        var careSoftening = false
        var witZero = false

        when (rawCandidate) {
            CameraMicroGesture.FINGER_TO_LIPS,
            CameraMicroGesture.HAND_WAVE -> {
                SilentHoldMuteController.triggerVerbalMute(
                    context = appCtx,
                    triggerPhrase = rawCandidate.wireValue,
                    audioEngine = audioEngine,
                    liveClient = liveClient
                )
                silentHoldTriggered = true
                witZero = true
            }
            CameraMicroGesture.STRANGER_OR_MULTI_FACE -> {
                SocialContextShield.activate(
                    context = appCtx,
                    reason = "camera_multi_face",
                    nowMillis = sample.nowMs
                )
                wingmanTriggered = true
                witZero = true
            }
            CameraMicroGesture.FACEPALM,
            CameraMicroGesture.TIRED_SLUMP -> {
                careSoftening = true
                witZero = true
                runCatching {
                    val pulse = RealTimePsychePulse.currentState
                    val baseA = RealTimePsychePulse.unitToNeuro(pulse.arousalNorm)
                    val baseV = RealTimePsychePulse.unitToNeuro(pulse.valenceNorm)
                    val softened = JarvisAffectiveStateRecord(
                        valence = baseV,
                        arousal = (baseA - 8f).coerceAtLeast(35f),
                        hurtScore = 0f,
                        dominantDrive = DominantInternalDrive.DEEP_EMPATHY
                    )
                    RealTimePsychePulse.onTurnAffectiveUpdate(
                        affectiveState = softened,
                        sadnessLockActive = false,
                        nowMs = sample.nowMs
                    )
                }
            }
            CameraMicroGesture.SMILE_LAUGH -> {
                runCatching {
                    val pulse = RealTimePsychePulse.currentState
                    val baseA = RealTimePsychePulse.unitToNeuro(pulse.arousalNorm)
                    val baseV = RealTimePsychePulse.unitToNeuro(pulse.valenceNorm)
                    RealTimePsychePulse.onTurnAffectiveUpdate(
                        affectiveState = JarvisAffectiveStateRecord(
                            valence = (baseV + 5f).coerceAtMost(84f),
                            arousal = baseA,
                            attachment = (JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT + 4f).coerceAtMost(90f)
                        ),
                        sadnessLockActive = false,
                        nowMs = sample.nowMs
                    )
                }
            }
            CameraMicroGesture.HEAD_NOD,
            CameraMicroGesture.HEAD_SHAKE,
            CameraMicroGesture.GAZE_AWAY -> Unit
            CameraMicroGesture.NONE,
            CameraMicroGesture.LOW_LIGHT_UNKNOWN -> Unit
        }

        return GestureRecognitionResult(
            activeCameraGatePassed = true,
            privacyBlocked = false,
            lowLightUnknown = false,
            confirmedGesture = rawCandidate,
            pendingGesture = rawCandidate,
            debounced = true,
            silentHoldTriggered = silentHoldTriggered,
            wingmanShieldTriggered = wingmanTriggered,
            careSofteningActive = careSoftening,
            witGainForcedZero = witZero,
            reason = "confirmed_${rawCandidate.wireValue.lowercase(Locale.ROOT)}"
        )
    }

    /**
     * Tracks uninterrupted screen-time streak across phone & PC telemetry, and emits
     * ONE warm-buddy physical care + open commitment/task check-in line when `>= 90 min`
     * (Confirmed Decision #4, blocked on sadness/Wingman shield, Zero-Creepiness scrubbed).
     */
    fun recordScreenActivityAndEvaluateCare(
        context: Context,
        isScreenOrPcActive: Boolean,
        nowMillis: Long = nowMs(),
        pcActiveWindowOverride: String? = null,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(nowMillis),
        sadnessLockActive: Boolean = RealTimePsychePulse.currentState.sadnessLockActive,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ContinuousScreenCareResult {
        val appCtx = context.applicationContext
        val continuousMinutes: Int
        synchronized(lock) {
            if (!isScreenOrPcActive) {
                if (lastActiveScreenSampleMs > 0L && (nowMillis - lastActiveScreenSampleMs) >= IDLE_RESET_GAP_MS) {
                    streakStartedAtMs = 0L
                }
                val mins = if (streakStartedAtMs > 0L) ((lastActiveScreenSampleMs - streakStartedAtMs) / 60_000L).toInt().coerceAtLeast(0) else 0
                _snapshot.value = _snapshot.value.copy(continuousScreenMinutes = mins)
                return ContinuousScreenCareResult(
                    due = false,
                    continuousMinutes = mins,
                    blockedReason = "screen_idle"
                )
            }
            if (streakStartedAtMs <= 0L ||
                (lastActiveScreenSampleMs > 0L && (nowMillis - lastActiveScreenSampleMs) >= IDLE_RESET_GAP_MS)
            ) {
                streakStartedAtMs = nowMillis
            }
            lastActiveScreenSampleMs = nowMillis
            continuousMinutes = ((nowMillis - streakStartedAtMs).coerceAtLeast(0L) / 60_000L).toInt()
            _snapshot.value = _snapshot.value.copy(continuousScreenMinutes = continuousMinutes)
        }

        if (continuousMinutes < CARE_THRESHOLD_MINUTES) {
            return ContinuousScreenCareResult(
                due = false,
                continuousMinutes = continuousMinutes,
                blockedReason = "under_90m_threshold"
            )
        }
        if (wingmanShieldActive) {
            return ContinuousScreenCareResult(
                due = false,
                continuousMinutes = continuousMinutes,
                blockedReason = "blocked_wingman_shield"
            )
        }
        if (sadnessLockActive) {
            return ContinuousScreenCareResult(
                due = false,
                continuousMinutes = continuousMinutes,
                blockedReason = "blocked_sadness_lock"
            )
        }
        synchronized(lock) {
            if (lastCareNudgeEmittedAtMs > 0L && (nowMillis - lastCareNudgeEmittedAtMs) < CARE_COOLDOWN_MS) {
                return ContinuousScreenCareResult(
                    due = false,
                    continuousMinutes = continuousMinutes,
                    blockedReason = "care_cooldown_active"
                )
            }
        }

        val pcTitle = (pcActiveWindowOverride ?: runCatching {
            ZeroTouchPcTunnel.getInstance(appCtx).snapshot.value.pcHealth.activeWindowTitle
        }.getOrDefault("")).trim()
        val pcCategory = inferSafePcCategoryLabel(pcTitle)
        val commitmentHint = resolveSafeTopCommitmentHint(appCtx)
        val hour = Instant.ofEpochMilli(nowMillis).atZone(zoneId).hour

        val rawLine = buildWarmBuddyCareAndTaskLine(
            language = language,
            pcCategory = pcCategory,
            commitmentHint = commitmentHint,
            hour24 = hour
        )
        val cleanLine = ZeroCreepinessSanitizer.sanitize(rawLine)
        if (cleanLine.isBlank()) {
            return ContinuousScreenCareResult(
                due = false,
                continuousMinutes = continuousMinutes,
                blockedReason = "sanitizer_dropped"
            )
        }

        synchronized(lock) {
            lastCareNudgeEmittedAtMs = nowMillis
            careNudgeIndex++
            _snapshot.value = _snapshot.value.copy(latestCareNudge = cleanLine)
        }
        AntiRepetitionLedger.recordMotif(
            motif = cleanLine.take(64),
            context = appCtx,
            language = language,
            nowMs = nowMillis
        )

        return ContinuousScreenCareResult(
            due = true,
            continuousMinutes = continuousMinutes,
            pcActiveCategory = pcCategory,
            commitmentHint = commitmentHint,
            careDirective = cleanLine
        )
    }

    /**
     * Multimodal VAP Turn-Taking Fusion combining `VoiceActivityProjectionEngine` pauses with
     * debounced live camera gestures (`HEAD_NOD`, `GAZE_AWAY`, `FACEPALM`, `TIRED_SLUMP`).
     */
    fun evaluateMultimodalVap(
        partialTranscript: String,
        silenceDurationMs: Long,
        utteranceDurationMs: Long,
        hurtScore: Float = 0f,
        acousticStressDetected: Boolean = false,
        visualGestureOverride: CameraMicroGesture? = null,
        nowMillis: Long = nowMs()
    ): MultimodalVapDecision {
        val base = VoiceActivityProjectionEngine.evaluatePause(
            partialTranscript = partialTranscript,
            silenceDurationMs = silenceDurationMs,
            utteranceDurationMs = utteranceDurationMs,
            hurtScore = hurtScore,
            acousticStressDetected = acousticStressDetected
        )
        val activeGesture = visualGestureOverride ?: synchronized(lock) {
            if (lastConfirmedGestureAtMs > 0L && (nowMillis - lastConfirmedGestureAtMs) <= VISUAL_CUE_FRESH_TTL_MS) {
                lastConfirmedGesture
            } else {
                CameraMicroGesture.NONE
            }
        }

        val finalVap: VapTurnDecision
        var adjusted = false
        var reason = "base_audio_vap"

        when (activeGesture) {
            CameraMicroGesture.GAZE_AWAY -> {
                if (base.pauseClass == VapPauseClass.SHIFT && silenceDurationMs < 1_800L) {
                    finalVap = base.copy(
                        pauseClass = VapPauseClass.HOLD,
                        targetDelayMs = 0L,
                        shouldDispatchAudioStreamEnd = false,
                        reason = "multimodal_gaze_away_hold"
                    )
                    adjusted = true
                    reason = "multimodal_gaze_away_hold"
                } else {
                    finalVap = base
                }
            }
            CameraMicroGesture.HEAD_NOD -> {
                if (base.pauseClass != VapPauseClass.SHIFT && silenceDurationMs >= 260L) {
                    val delay = base.pacingGear.minDelayMs.coerceAtLeast(180L)
                    finalVap = base.copy(
                        pauseClass = VapPauseClass.SHIFT,
                        targetDelayMs = delay,
                        shouldDispatchAudioStreamEnd = true,
                        reason = "multimodal_head_nod_confirm"
                    )
                    adjusted = true
                    reason = "multimodal_head_nod_confirm"
                } else {
                    finalVap = base
                }
            }
            CameraMicroGesture.FACEPALM,
            CameraMicroGesture.TIRED_SLUMP -> {
                finalVap = base.copy(
                    pacingGear = ResponsePacingGear.EMOTIONAL_OR_HURT,
                    targetDelayMs = if (base.pauseClass == VapPauseClass.SHIFT) 950L else base.targetDelayMs,
                    reason = "multimodal_fatigue_soft_pacing"
                )
                adjusted = true
                reason = "multimodal_fatigue_soft_pacing"
            }
            CameraMicroGesture.HEAD_SHAKE -> {
                finalVap = base.copy(
                    pauseClass = VapPauseClass.SHIFT,
                    targetDelayMs = 220L,
                    shouldDispatchAudioStreamEnd = true,
                    reason = "multimodal_head_shake_pivot"
                )
                adjusted = true
                reason = "multimodal_head_shake_pivot"
            }
            else -> {
                finalVap = base
            }
        }

        return MultimodalVapDecision(
            baseVap = base,
            finalVap = finalVap,
            appliedVisualGesture = activeGesture,
            multimodalAdjusted = adjusted,
            adjustmentReason = reason
        )
    }

    /**
     * Produces priority-ranked `ContextBudgetCandidate` entries from Wave 4 Layer 4 (Absence +
     * Inner World) and Layer 5 (Gesture care + 90-min buddy blend) safely sanitized for Wave 3's
     * `<= 100`-token `ContextBudgetOrchestrator`.
     */
    fun buildWave4ContextCandidates(
        absenceAssessment: AbsenceAssessment? = null,
        careResult: ContinuousScreenCareResult? = null,
        nowMillis: Long = nowMs()
    ): List<ContextBudgetCandidate> {
        val out = ArrayList<ContextBudgetCandidate>(4)
        val snap = synchronized(lock) {
            lastConfirmedGesture to (nowMillis - lastConfirmedGestureAtMs)
        }
        val freshGesture = if (snap.second in 0L..VISUAL_CUE_FRESH_TTL_MS) snap.first else CameraMicroGesture.NONE

        if (freshGesture == CameraMicroGesture.FACEPALM || freshGesture == CameraMicroGesture.TIRED_SLUMP) {
            val line = ZeroCreepinessSanitizer.sanitize(
                "Tone calm & caring: user looks tired/stressed right now; drop banter & wit."
            )
            if (line.isNotEmpty()) {
                out.add(
                    ContextBudgetCandidate(
                        id = "wave4_ambient_care",
                        priority = 760,
                        text = line
                    )
                )
            }
        } else if (freshGesture == CameraMicroGesture.HEAD_SHAKE) {
            val line = ZeroCreepinessSanitizer.sanitize("Pivot gently and pause current angle.")
            if (line.isNotEmpty()) {
                out.add(ContextBudgetCandidate(id = "wave4_visual_pivot", priority = 610, text = line))
            }
        } else if (freshGesture == CameraMicroGesture.SMILE_LAUGH) {
            val line = ZeroCreepinessSanitizer.sanitize("Match relaxed, amused warmth naturally.")
            if (line.isNotEmpty()) {
                out.add(ContextBudgetCandidate(id = "wave4_visual_warmth", priority = 340, text = line))
            }
        }

        if (absenceAssessment != null && absenceAssessment.openerDirective.isNotBlank()) {
            val cleanAbs = ZeroCreepinessSanitizer.sanitize(absenceAssessment.openerDirective)
            if (cleanAbs.isNotEmpty()) {
                out.add(
                    ContextBudgetCandidate(
                        id = "wave4_absence_continuity",
                        priority = 460,
                        text = cleanAbs
                    )
                )
            }
        }

        if (careResult != null && careResult.due && careResult.careDirective.isNotBlank()) {
            val cleanCare = ZeroCreepinessSanitizer.sanitize(careResult.careDirective)
            if (cleanCare.isNotEmpty()) {
                out.add(
                    ContextBudgetCandidate(
                        id = "wave4_buddy_care_checkin",
                        priority = 320,
                        text = cleanCare,
                        suppressIfVetoed = true
                    )
                )
            }
        }
        return out
    }

    fun isFatigueCareActive(nowMillis: Long = nowMs()): Boolean = synchronized(lock) {
        fatigueCareActiveUntilMs > nowMillis
    }

    internal fun inferSafePcCategoryLabel(rawWindowTitle: String): String {
        val lower = rawWindowTitle.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return ""
        val firewall = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = null,
            isFlagSecureWindow = false,
            visibleScreenHint = lower
        )
        if (!firewall.allowed) return ""
        return when {
            lower.contains("studio") || lower.contains("code") || lower.contains("intellij") || lower.contains("pycharm") -> "coding"
            lower.contains("figma") || lower.contains("blender") -> "design"
            lower.contains("docs") || lower.contains("word") || lower.contains("notion") -> "writing"
            lower.contains("chrome") || lower.contains("edge") || lower.contains("firefox") -> "research"
            else -> "work"
        }
    }

    private fun resolveSafeTopCommitmentHint(context: Context): String {
        val dbHint = runCatching {
            JarvisAutonomousDatabase.getInstance(context).getPendingFollowUps(limit = 3)
                .mapNotNull { AffectiveSignalHelpers.scrubSeedForPrivacy(it.summary).takeIf { s -> s.isNotEmpty() } }
                .firstOrNull()
        }.getOrNull()
        if (!dbHint.isNullOrBlank()) return dbHint.take(48)

        return runCatching {
            UnifiedTimelineRepository.getInstance(context).getOpenCommitments(limit = 3)
                .mapNotNull { AffectiveSignalHelpers.scrubSeedForPrivacy(it.summary).takeIf { s -> s.isNotEmpty() } }
                .firstOrNull()
        }.getOrNull().orEmpty().take(48)
    }

    private fun buildWarmBuddyCareAndTaskLine(
        language: AssistantLanguage,
        pcCategory: String,
        commitmentHint: String,
        hour24: Int
    ): String {
        val taskClause = when {
            commitmentHint.isNotBlank() -> commitmentHint
            pcCategory == "coding" -> "iss code wale kaam"
            pcCategory == "design" -> "design wale kaam"
            pcCategory == "writing" -> "likhne wale kaam"
            else -> "is kaam"
        }
        val careWindow = when (hour24) {
            in 12..15 -> "lunch aur paani"
            in 20..22 -> "dinner aur thoda break"
            in 23..23, in 0..4 -> "aankhon ko rest aur sone"
            else -> "thoda paani aur stretch"
        }
        return when (language) {
            AssistantLanguage.ENGLISH -> if (commitmentHint.isNotBlank()) {
                "You've been locked in for a solid stretch — grab a sip of water and rest your eyes a sec; also how's '$commitmentHint' shaping up?"
            } else {
                "Been locked in for a solid stretch — grab $careWindow for a sec, and how's the flow going on your current task?"
            }
            AssistantLanguage.BENGLISH -> if (commitmentHint.isNotBlank()) {
                "Apni onekkhon ek-tana lege achen — ektu jol kheye chokh-ta rest din, ar '$commitmentHint' er kaj koto-dur egolo?"
            } else {
                "Apni onekkhon ek-tana kaj korchen — ektu $careWindow nin, ar ekhonkar kaj-ta kemon cholche?"
            }
            AssistantLanguage.HINGLISH -> if (commitmentHint.isNotBlank()) {
                "Aap kaafi der se ek-taan lage hue hain — thoda paani pee lijiye aur aankhon ko break de dijiye, waise '$commitmentHint' kahaan tak pahuncha?"
            } else {
                "Aap kaafi der se lagatar $taskClause mein lage hain — thoda $careWindow ka dhyan rakh lijiye, aur progress kaisi chal rahi?"
            }
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            pendingGestureCandidate = CameraMicroGesture.NONE
            pendingGestureStartedAtMs = 0L
            lastConfirmedGesture = CameraMicroGesture.NONE
            lastConfirmedGestureAtMs = 0L
            fatigueCareActiveUntilMs = 0L
            streakStartedAtMs = 0L
            lastActiveScreenSampleMs = 0L
            lastCareNudgeEmittedAtMs = 0L
            careNudgeIndex = 0
            _snapshot.value = Wave4AmbientSnapshot()
        }
    }
}
