package com.jarvis.assistant.calling.bridge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.ContactsContract
import com.jarvis.assistant.autopilot.CallAudioProfile
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.CallTranscriptTurn
import com.jarvis.assistant.autopilot.CallerEmotionCategory
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.autopilot.JarvisAutonomousCallService
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.autopilot.JarvisCallManager
import com.jarvis.assistant.autopilot.JarvisNotificationListenerService
import com.jarvis.assistant.autopilot.PostCallBriefingManager
import com.jarvis.assistant.autopilot.PreCallGeoLanguageResolver
import com.jarvis.assistant.autopilot.UserConfigRepository
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.calling.audio.CallAudioSelfTestResult
import com.jarvis.assistant.calling.audio.MicGateState
import com.jarvis.assistant.calling.audio.NativeCallAudioEngine
import com.jarvis.assistant.calling.guards.EndCallPolicyGuard
import com.jarvis.assistant.calling.guards.SilenceWatchdogAction
import com.jarvis.assistant.calling.recorder.DualTrackCallRecorder
import com.jarvis.assistant.calling.telephony.NativeTelephonyMonitor
import com.jarvis.assistant.calling.telephony.OutgoingPickupSource
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import com.jarvis.assistant.voice.OfflineTtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class CallCoordinatorStage {
    IDLE,
    RINGING,
    INCOMING_COUNTDOWN,
    ANSWERING,
    OUTGOING_DIALING,
    AI_ACTIVE,
    HUMAN_TAKEOVER,
    TEARING_DOWN,
    DISCONNECTED;

    val isActiveCallState: Boolean
        get() = this == RINGING ||
            this == INCOMING_COUNTDOWN ||
            this == ANSWERING ||
            this == OUTGOING_DIALING ||
            this == AI_ACTIVE ||
            this == HUMAN_TAKEOVER
}

data class NativeCallHudState(
    val callId: String = "",
    val stage: CallCoordinatorStage = CallCoordinatorStage.IDLE,
    val callingMode: CallingMode = CallingMode.FULL_AI_ASSISTANT,
    val direction: String = "INBOUND",
    val callerName: String = "",
    val phoneNumber: String = "",
    val activityLabel: String = "Standby",
    val gateState: MicGateState = MicGateState.LISTENING,
    val audioLevel: Float = 0f,
    val startedAtMs: Long = 0L,
    val elapsedSeconds: Int = 0,
    val countdownRemainingSec: Int = 0,
    val callObjective: String = "",
    val pickupDetectorSource: String = "",
    val activeAudioProfile: CallAudioProfile = CallAudioProfile.MEDIA_AEC_BYPASS,
    val bluetoothOverridden: Boolean = false,
    val canHandBackToAi: Boolean = false,
    val reconnectWarningActive: Boolean = false,
    val diagnosticMessage: String = "",
    val languageCode: String = "hi-IN",
    val transcriptTurns: List<CallTranscriptTurn> = emptyList()
) {
    val isBannerVisible: Boolean
        get() = stage.isActiveCallState
}

/**
 * Pure JVM Deterministic Call Lifecycle State Machine & Idempotency Guard.
 *
 * Enforces strict transitions across incoming countdown, 3-tier answering, outgoing dialing,
 * Gemini Live AI active conversation, `<100ms` human takeover, explicit mid-call AI handback,
 * atomic teardown, and disconnect — with once-per-`callId` greeting, recording, and announcement locks.
 */
class CallLifecycleStateMachine {
    private val lock = Any()

    var stage: CallCoordinatorStage = CallCoordinatorStage.IDLE
        private set
    var activeCallId: String = ""
        private set
    var callingMode: CallingMode = CallingMode.FULL_AI_ASSISTANT
        private set
    var callerName: String = ""
        private set
    var phoneNumber: String = ""
        private set

    private val greetedCallIds = ConcurrentHashMap.newKeySet<String>()
    private val recordedCallIds = ConcurrentHashMap.newKeySet<String>()
    private val announcedCallIds = ConcurrentHashMap.newKeySet<String>()

    fun onRinging(
        callId: String,
        callerName: String,
        phoneNumber: String,
        mode: CallingMode
    ): Boolean {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            if (activeCallId == cleanId &&
                (stage == CallCoordinatorStage.RINGING ||
                    stage == CallCoordinatorStage.INCOMING_COUNTDOWN ||
                    stage == CallCoordinatorStage.ANSWERING)
            ) {
                return false
            }
            activeCallId = cleanId
            this.callerName = callerName
            this.phoneNumber = phoneNumber
            this.callingMode = mode
            stage = CallCoordinatorStage.RINGING
            return true
        }
    }

    fun onIncomingCountdown(
        callId: String,
        callerName: String,
        phoneNumber: String,
        mode: CallingMode
    ): Boolean {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            if (mode != CallingMode.FULL_AI_ASSISTANT) return false
            if (activeCallId == cleanId &&
                (stage == CallCoordinatorStage.INCOMING_COUNTDOWN ||
                    stage == CallCoordinatorStage.ANSWERING ||
                    stage == CallCoordinatorStage.AI_ACTIVE ||
                    stage == CallCoordinatorStage.HUMAN_TAKEOVER)
            ) {
                return false
            }
            activeCallId = cleanId
            this.callerName = callerName
            this.phoneNumber = phoneNumber
            this.callingMode = mode
            stage = CallCoordinatorStage.INCOMING_COUNTDOWN
            return true
        }
    }

    fun onAnswering(callId: String): Boolean {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            if (activeCallId.isNotEmpty() && activeCallId != cleanId) return false
            if (stage != CallCoordinatorStage.RINGING && stage != CallCoordinatorStage.INCOMING_COUNTDOWN) {
                return false
            }
            activeCallId = cleanId
            stage = CallCoordinatorStage.ANSWERING
            return true
        }
    }

    fun onOutgoingDialing(
        callId: String,
        callerName: String,
        phoneNumber: String,
        mode: CallingMode
    ): Boolean {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            if (activeCallId == cleanId && stage == CallCoordinatorStage.OUTGOING_DIALING) {
                return false
            }
            activeCallId = cleanId
            this.callerName = callerName
            this.phoneNumber = phoneNumber
            this.callingMode = mode
            stage = CallCoordinatorStage.OUTGOING_DIALING
            return true
        }
    }

    fun onAiActivated(callId: String, mode: CallingMode): Boolean {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            if (mode != CallingMode.FULL_AI_ASSISTANT) return false
            if (activeCallId == cleanId &&
                (stage == CallCoordinatorStage.AI_ACTIVE || stage == CallCoordinatorStage.HUMAN_TAKEOVER)
            ) {
                return false
            }
            activeCallId = cleanId
            callingMode = mode
            stage = CallCoordinatorStage.AI_ACTIVE
            return true
        }
    }

    /**
     * Explicit user tap on "Let JARVIS Talk" during `HUMAN_TAKEOVER` or `OUTGOING_DIALING`.
     */
    fun onExplicitAiHandback(callId: String? = null): Boolean {
        synchronized(lock) {
            val cleanId = callId?.trim().orEmpty().ifEmpty { activeCallId }
            if (cleanId.isEmpty()) return false
            if (activeCallId.isNotEmpty() && cleanId != activeCallId) return false
            if (stage != CallCoordinatorStage.HUMAN_TAKEOVER &&
                stage != CallCoordinatorStage.OUTGOING_DIALING &&
                stage != CallCoordinatorStage.RINGING &&
                stage != CallCoordinatorStage.INCOMING_COUNTDOWN
            ) {
                return false
            }
            activeCallId = cleanId
            callingMode = CallingMode.FULL_AI_ASSISTANT
            stage = CallCoordinatorStage.AI_ACTIVE
            return true
        }
    }

    fun onHumanTakeover(callId: String? = null): Boolean {
        synchronized(lock) {
            if (stage != CallCoordinatorStage.AI_ACTIVE &&
                stage != CallCoordinatorStage.RINGING &&
                stage != CallCoordinatorStage.INCOMING_COUNTDOWN &&
                stage != CallCoordinatorStage.ANSWERING &&
                stage != CallCoordinatorStage.OUTGOING_DIALING
            ) {
                return false
            }
            val cleanId = callId?.trim().orEmpty()
            if (cleanId.isNotEmpty() && activeCallId.isNotEmpty() && cleanId != activeCallId) {
                return false
            }
            stage = CallCoordinatorStage.HUMAN_TAKEOVER
            return true
        }
    }

    fun onTearingDown(callId: String? = null): Boolean {
        synchronized(lock) {
            if (stage == CallCoordinatorStage.IDLE ||
                stage == CallCoordinatorStage.TEARING_DOWN ||
                stage == CallCoordinatorStage.DISCONNECTED
            ) {
                return false
            }
            val cleanId = callId?.trim().orEmpty()
            if (cleanId.isNotEmpty() && activeCallId.isNotEmpty() && cleanId != activeCallId) {
                return false
            }
            stage = CallCoordinatorStage.TEARING_DOWN
            return true
        }
    }

    fun onDisconnected(callId: String? = null): Boolean {
        synchronized(lock) {
            if (stage == CallCoordinatorStage.IDLE || stage == CallCoordinatorStage.DISCONNECTED) {
                return false
            }
            val cleanId = callId?.trim().orEmpty()
            if (cleanId.isNotEmpty() && activeCallId.isNotEmpty() && cleanId != activeCallId) {
                return false
            }
            stage = CallCoordinatorStage.DISCONNECTED
            return true
        }
    }

    fun resetToIdle() {
        synchronized(lock) {
            stage = CallCoordinatorStage.IDLE
            activeCallId = ""
            callerName = ""
            phoneNumber = ""
        }
    }

    fun claimGreetingOnce(callId: String): Boolean {
        val clean = callId.trim()
        return clean.isNotEmpty() && greetedCallIds.add(clean)
    }

    fun claimRecordingOnce(callId: String): Boolean {
        val clean = callId.trim()
        return clean.isNotEmpty() && recordedCallIds.add(clean)
    }

    fun claimSmartAnnouncementOnce(callId: String): Boolean {
        val clean = callId.trim()
        return clean.isNotEmpty() && announcedCallIds.add(clean)
    }

    fun hasGreeted(callId: String): Boolean = greetedCallIds.contains(callId.trim())
    fun hasStartedRecording(callId: String): Boolean = recordedCallIds.contains(callId.trim())
}

/**
 * Unified Universal Stock-Android & Companion Bridge Call Session Coordinator.
 *
 * Orchestrates:
 * 1. Incoming Call Countdown + 3-Tier Stock-Android Answer Cascade + 600ms audio settle + Gemini Live auto-talk.
 * 2. Outgoing AI Call Auto-Engagement via 3-Stage Pickup Detection (Dialer timer -> Call notification chronometer -> 8s fallback).
 * 3. Remote-Audible Speakerphone AEC-Bypass `NativeCallAudioEngine` + Single-Counted `HalfDuplexMicGate`.
 * 4. Continuous 1,500ms Anti-Zombie Watchdog + Cold-Start & `onResume` OS Call Reconciliation.
 * 5. Unified Pre-Call Resource Yield & 2.5s Post-Call Background Voice Standby Cooldown.
 */
class CallSessionCoordinator private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMachine = CallLifecycleStateMachine()
    private val recorder = DualTrackCallRecorder()
    private val callAudioEngine = NativeCallAudioEngine(appContext, recorder)
    private val endCallGuard = EndCallPolicyGuard()
    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val settingsStore = JarvisSettingsStore.getInstance(appContext)
    private val autonomousDb = JarvisAutonomousDatabase.getInstance(appContext)
    private val announceTts by lazy { OfflineTtsManager(appContext) }

    private val transcriptTurns = CopyOnWriteArrayList<CallTranscriptTurn>()
    private val assistantDraftBuffer = StringBuilder()

    @Volatile
    private var liveCallClient: GeminiLiveClient? = null

    @Volatile
    private var watchdogJob: Job? = null

    @Volatile
    private var incomingCountdownJob: Job? = null

    @Volatile
    private var outgoingPickupJob: Job? = null

    @Volatile
    private var standbyCooldownJob: Job? = null

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var sessionDirection: String = "INBOUND"

    @Volatile
    private var sessionGoal: String = ""

    @Volatile
    private var sessionLangCode: String = "hi-IN"

    @Volatile
    private var sessionTelecomCircle: String = "India"

    @Volatile
    private var sessionSimSlot: Int = 1

    @Volatile
    private var stageEnteredAtMs: Long = 0L

    @Volatile
    private var autoAnswerRequestedByJarvis: Boolean = false

    @Volatile
    private var reconnectStartedAtMs: Long = 0L

    @Volatile
    private var onCallEndedPersistenceHook: (() -> Unit)? = null

    @Volatile
    private var onPreCallResourceYieldHook: (() -> Unit)? = null

    @Volatile
    private var onPostCallStandbyResumeHook: (() -> Unit)? = null

    @Volatile
    private var onToastNoticeHook: ((String) -> Unit)? = null

    private val _hudState = MutableStateFlow(NativeCallHudState())
    val hudState: StateFlow<NativeCallHudState> = _hudState.asStateFlow()

    init {
        scope.launch {
            callAudioEngine.audioLevelFlow.collect { lvl ->
                if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE) {
                    _hudState.update {
                        it.copy(
                            audioLevel = lvl,
                            gateState = callAudioEngine.gateState.value,
                            bluetoothOverridden = callAudioEngine.bluetoothOverridden.value
                        )
                    }
                }
            }
        }
        scope.launch {
            callAudioEngine.bluetoothOverridden.collect { overridden ->
                if (overridden && stateMachine.stage == CallCoordinatorStage.AI_ACTIVE) {
                    onToastNoticeHook?.invoke("Switched to speakerphone so the caller can hear JARVIS")
                }
            }
        }
    }

    fun setOnCallEndedPersistenceHook(hook: (() -> Unit)?) {
        onCallEndedPersistenceHook = hook
    }

    fun setPreCallResourceYieldHook(hook: (() -> Unit)?) {
        onPreCallResourceYieldHook = hook
    }

    fun setPostCallStandbyResumeHook(hook: (() -> Unit)?) {
        onPostCallStandbyResumeHook = hook
    }

    fun setOnToastNoticeHook(hook: ((String) -> Unit)?) {
        onToastNoticeHook = hook
    }

    fun currentStage(): CallCoordinatorStage = stateMachine.stage

    fun runCallAudioSelfTest(): CallAudioSelfTestResult {
        val cfg = configRepo.currentConfig
        return callAudioEngine.runThreeSecondCallAudioSelfTest(
            audioProfile = cfg.callAudioProfile,
            speakerVolumePercent = cfg.callSpeakerVolumePercent,
            forceSpeakerOverBluetooth = cfg.forceSpeakerOverBluetooth
        )
    }

    // =========================================================================
    // Universal Stock-Android Telephony Callbacks (from NativeTelephonyMonitor)
    // =========================================================================

    fun onOsIncomingRinging(rawPhoneNumber: String) {
        val callNotifInfo = JarvisNotificationListenerService.getActiveCallNotificationTitle()
        val cleanPhone = rawPhoneNumber.trim()
        val resolvedName = resolveCallerDisplayName(cleanPhone, callNotifInfo)
        val callId = if (stateMachine.stage.isActiveCallState && stateMachine.activeCallId.isNotBlank()) {
            stateMachine.activeCallId
        } else {
            "os_in_${System.currentTimeMillis()}"
        }
        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(appContext, cleanPhone)
        onIncomingRinging(
            callId = callId,
            phoneNumber = cleanPhone,
            callerName = resolvedName,
            simSlot = 1,
            languageCode = geo.languageCode,
            telecomCircle = geo.telecomCircle
        )
    }

    fun onOsCallOffhook(rawPhoneNumber: String) {
        val stage = stateMachine.stage
        val callId = stateMachine.activeCallId.ifBlank { "os_call_${System.currentTimeMillis()}" }
        when (stage) {
            CallCoordinatorStage.ANSWERING -> {
                // JARVIS triggered 3-tier answer and OS just transitioned to OFFHOOK!
                autoAnswerRequestedByJarvis = false
                scope.launch {
                    delay(ANSWER_AUDIO_SETTLE_DELAY_MS)
                    if (stateMachine.stage == CallCoordinatorStage.ANSWERING && stateMachine.activeCallId == callId) {
                        val snap = _hudState.value
                        onAiCallActive(
                            callId = callId,
                            phoneNumber = snap.phoneNumber.ifBlank { rawPhoneNumber },
                            callerName = snap.callerName,
                            direction = "INBOUND",
                            conversationGoal = sessionGoal,
                            languageCode = sessionLangCode,
                            telecomCircle = sessionTelecomCircle,
                            simSlot = sessionSimSlot,
                            pickupSource = "Auto-answered"
                        )
                    }
                }
            }

            CallCoordinatorStage.RINGING, CallCoordinatorStage.INCOMING_COUNTDOWN -> {
                // User manually answered the incoming call before countdown finished!
                incomingCountdownJob?.cancel()
                incomingCountdownJob = null
                autoAnswerRequestedByJarvis = false
                if (stateMachine.onHumanTakeover(callId)) {
                    stageEnteredAtMs = System.currentTimeMillis()
                    _hudState.update {
                        it.copy(
                            stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                            activityLabel = "Handset Control · Tap Let JARVIS Talk anytime",
                            countdownRemainingSec = 0,
                            canHandBackToAi = true
                        )
                    }
                    startUnifiedCallWatchdog(callId, _hudState.value.callerName)
                }
            }

            CallCoordinatorStage.OUTGOING_DIALING -> {
                // Outgoing call is now active in the dialer — pickup detector job handles exact pickup timing
                startUnifiedCallWatchdog(callId, _hudState.value.callerName)
            }

            else -> Unit
        }
    }

    fun onOsCallIdle(reason: String = "os_idle") {
        if (stateMachine.stage == CallCoordinatorStage.IDLE) return
        val ageMs = System.currentTimeMillis() - stageEnteredAtMs
        // Brief grace period right after issuing ACTION_CALL before Telecom flips OFFHOOK
        if (stateMachine.stage == CallCoordinatorStage.OUTGOING_DIALING && ageMs < OUTGOING_DIAL_GRACE_MS) {
            return
        }
        onCallDisconnected(stateMachine.activeCallId, outcome = reason.uppercase())
    }

    /**
     * Called on Cold Start, `MainActivity.onResume()`, and `JarvisAutonomousCallService.onStartCommand()`
     * to guarantee ZERO zombie banners or leaked audio/WakeLock state after missed OS broadcasts.
     */
    fun reconcileWithOsCallState(reason: String = "resume_check") {
        val stage = stateMachine.stage
        if (stage == CallCoordinatorStage.IDLE && !_hudState.value.isBannerVisible) {
            anyCallActiveFlag.set(false)
            return
        }
        val ageMs = System.currentTimeMillis() - stageEnteredAtMs
        if (stage == CallCoordinatorStage.OUTGOING_DIALING && ageMs < OUTGOING_DIAL_GRACE_MS) {
            return
        }
        if (NativeTelephonyMonitor.isOsAuthoritativelyIdle(appContext)) {
            onCallDisconnected(stateMachine.activeCallId, outcome = "RECONCILED_IDLE_$reason")
        }
    }

    // =========================================================================
    // Incoming Call Ringing, Countdown & 3-Tier Auto-Answer
    // =========================================================================

    fun onIncomingRinging(
        callId: String,
        phoneNumber: String,
        callerName: String,
        simSlot: Int = 1,
        languageCode: String = "hi-IN",
        telecomCircle: String = "India"
    ) {
        val mode = resolveEffectiveCallingMode()
        val cfg = configRepo.currentConfig
        val displayCaller = callerName.trim().ifEmpty { phoneNumber.ifEmpty { "Incoming Caller" } }
        val isKnownContact = isSavedDeviceContact(phoneNumber)
        val filterPasses = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = cfg.callFilterMode,
            phoneNumber = phoneNumber,
            contactName = displayCaller,
            isKnownSavedContact = isKnownContact,
            vipExcludedList = cfg.vipExcludedNumbers
        )
        val shouldAutoAnswer = mode == CallingMode.FULL_AI_ASSISTANT &&
            cfg.effectiveCallAssistantActive &&
            filterPasses &&
            hasApiKeyForCall()

        val accepted = if (shouldAutoAnswer) {
            stateMachine.onIncomingCountdown(callId, displayCaller, phoneNumber, mode)
        } else {
            stateMachine.onRinging(callId, displayCaller, phoneNumber, mode)
        }
        if (!accepted) return

        standbyCooldownJob?.cancel()
        standbyCooldownJob = null
        anyCallActiveFlag.set(true)
        stageEnteredAtMs = System.currentTimeMillis()
        autoAnswerRequestedByJarvis = false
        sessionDirection = "INBOUND"
        sessionGoal = ""
        sessionLangCode = languageCode
        sessionTelecomCircle = telecomCircle
        sessionSimSlot = simSlot.coerceIn(1, 2)
        transcriptTurns.clear()
        assistantDraftBuffer.clear()
        reconnectStartedAtMs = 0L

        val delaySec = cfg.pickupDelaySeconds.coerceIn(2, 20)
        _hudState.value = NativeCallHudState(
            callId = callId,
            stage = stateMachine.stage,
            callingMode = mode,
            direction = "INBOUND",
            callerName = displayCaller,
            phoneNumber = phoneNumber,
            activityLabel = when {
                shouldAutoAnswer -> "Answering in ${delaySec}s"
                mode == CallingMode.SMART_DIAL_AND_ANNOUNCE -> "Smart Dial & Announce · Ringing"
                else -> "Incoming Ringing"
            },
            countdownRemainingSec = if (shouldAutoAnswer) delaySec else 0,
            activeAudioProfile = cfg.callAudioProfile,
            canHandBackToAi = false,
            startedAtMs = System.currentTimeMillis(),
            languageCode = languageCode
        )

        startUnifiedCallWatchdog(callId, displayCaller)

        if (shouldAutoAnswer) {
            startIncomingAutoAnswerCountdown(
                callId = callId,
                phoneNumber = phoneNumber,
                displayCaller = displayCaller,
                delaySec = delaySec
            )
        } else if (mode == CallingMode.SMART_DIAL_AND_ANNOUNCE && stateMachine.claimSmartAnnouncementOnce(callId)) {
            announceCallerOnceWithDucking(displayCaller)
        }
    }

    private fun startIncomingAutoAnswerCountdown(
        callId: String,
        phoneNumber: String,
        displayCaller: String,
        delaySec: Int
    ) {
        incomingCountdownJob?.cancel()
        acquireScopedWakeLock(3 * 60 * 1000L)
        JarvisAutonomousCallService.ensureRunning(appContext)

        incomingCountdownJob = scope.launch {
            var remaining = delaySec
            while (isActive &&
                remaining > 0 &&
                stateMachine.stage == CallCoordinatorStage.INCOMING_COUNTDOWN &&
                stateMachine.activeCallId == callId
            ) {
                _hudState.update {
                    it.copy(
                        countdownRemainingSec = remaining,
                        activityLabel = "Answering in ${remaining}s"
                    )
                }
                delay(1_000L)
                remaining -= 1
            }

            if (!isActive ||
                stateMachine.stage != CallCoordinatorStage.INCOMING_COUNTDOWN ||
                stateMachine.activeCallId != callId
            ) {
                return@launch
            }

            // Yield Screen Vision, Live Voice, and Standby mic BEFORE answering
            runCatching { onPreCallResourceYieldHook?.invoke() }

            if (!stateMachine.onAnswering(callId)) return@launch
            stageEnteredAtMs = System.currentTimeMillis()
            autoAnswerRequestedByJarvis = true
            _hudState.update {
                it.copy(
                    stage = CallCoordinatorStage.ANSWERING,
                    countdownRemainingSec = 0,
                    activityLabel = "Answering call..."
                )
            }

            val answerResult = NativeTelephonyMonitor.attemptThreeTierAnswer(appContext, callId)
            if (!answerResult.answered) {
                autoAnswerRequestedByJarvis = false
                stateMachine.onHumanTakeover(callId)
                _hudState.update {
                    it.copy(
                        stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                        activityLabel = "Auto-answer unavailable — answer on screen",
                        diagnosticMessage = answerResult.detail,
                        canHandBackToAi = true
                    )
                }
                onToastNoticeHook?.invoke(answerResult.detail)
                return@launch
            }

            // Wait 600ms for OEM audio route to settle, then engage Gemini Live AI automatically
            // even if TelephonyCallback OFFHOOK fires slightly late or silently.
            delay(ANSWER_AUDIO_SETTLE_DELAY_MS)
            if (isActive &&
                stateMachine.stage == CallCoordinatorStage.ANSWERING &&
                stateMachine.activeCallId == callId
            ) {
                autoAnswerRequestedByJarvis = false
                onAiCallActive(
                    callId = callId,
                    phoneNumber = phoneNumber,
                    callerName = displayCaller,
                    direction = "INBOUND",
                    conversationGoal = sessionGoal,
                    languageCode = sessionLangCode,
                    telecomCircle = sessionTelecomCircle,
                    simSlot = sessionSimSlot,
                    pickupSource = answerResult.detail
                )
            }
        }
    }

    /**
     * 1-tap cancel during incoming countdown so the user can answer manually without AI interference.
     */
    fun cancelIncomingAutoAnswer(): Boolean {
        val activeId = stateMachine.activeCallId
        if (stateMachine.stage != CallCoordinatorStage.INCOMING_COUNTDOWN &&
            stateMachine.stage != CallCoordinatorStage.RINGING
        ) {
            return false
        }
        incomingCountdownJob?.cancel()
        incomingCountdownJob = null
        autoAnswerRequestedByJarvis = false
        releaseScopedWakeLock()
        stateMachine.onHumanTakeover(activeId)
        stageEnteredAtMs = System.currentTimeMillis()
        _hudState.update {
            it.copy(
                stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                countdownRemainingSec = 0,
                activityLabel = "Auto-Answer Canceled · Handset Control",
                canHandBackToAi = true
            )
        }
        return true
    }

    // =========================================================================
    // Outgoing AI Call Session + 3-Stage Pickup Detection
    // =========================================================================

    fun startOutgoingAiCallSession(
        phoneNumber: String,
        targetName: String,
        callObjective: String,
        simSlot: Int = 1,
        autoEngageAi: Boolean = true
    ): String {
        val cleanCallId = "out_${System.currentTimeMillis()}"
        val cfg = configRepo.currentConfig
        val mode = if (autoEngageAi) CallingMode.FULL_AI_ASSISTANT else resolveEffectiveCallingMode()
        val displayTarget = targetName.trim().ifEmpty { phoneNumber.ifEmpty { "Recipient" } }
        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(appContext, phoneNumber)

        // Yield Screen Vision, Live Voice, and Standby mic cleanly before dialing
        runCatching { onPreCallResourceYieldHook?.invoke() }
        standbyCooldownJob?.cancel()
        standbyCooldownJob = null

        stateMachine.onOutgoingDialing(cleanCallId, displayTarget, phoneNumber, mode)
        anyCallActiveFlag.set(true)
        stageEnteredAtMs = System.currentTimeMillis()
        sessionDirection = "OUTBOUND"
        sessionGoal = callObjective.trim()
        sessionLangCode = geo.languageCode
        sessionTelecomCircle = geo.telecomCircle
        sessionSimSlot = simSlot.coerceIn(1, 2)
        transcriptTurns.clear()
        assistantDraftBuffer.clear()
        reconnectStartedAtMs = 0L

        val fallbackSec = cfg.outgoingPickupFallbackSeconds.coerceIn(4, 20)
        _hudState.value = NativeCallHudState(
            callId = cleanCallId,
            stage = CallCoordinatorStage.OUTGOING_DIALING,
            callingMode = mode,
            direction = "OUTBOUND",
            callerName = displayTarget,
            phoneNumber = phoneNumber,
            activityLabel = if (autoEngageAi) "Dialing · Auto-talk armed (${fallbackSec}s)" else "Dialing...",
            callObjective = sessionGoal,
            activeAudioProfile = cfg.callAudioProfile,
            canHandBackToAi = true,
            startedAtMs = System.currentTimeMillis(),
            languageCode = geo.languageCode
        )

        acquireScopedWakeLock(5 * 60 * 1000L)
        JarvisAutonomousCallService.ensureRunning(appContext)
        startUnifiedCallWatchdog(cleanCallId, displayTarget)

        if (autoEngageAi) {
            startOutgoingPickupDetector(
                callId = cleanCallId,
                phoneNumber = phoneNumber,
                targetName = displayTarget,
                callObjective = sessionGoal,
                fallbackTimeoutSec = fallbackSec
            )
        }
        return cleanCallId
    }

    private fun startOutgoingPickupDetector(
        callId: String,
        phoneNumber: String,
        targetName: String,
        callObjective: String,
        fallbackTimeoutSec: Int
    ) {
        outgoingPickupJob?.cancel()
        outgoingPickupJob = scope.launch {
            val startedAt = System.currentTimeMillis()
            val fallbackMs = fallbackTimeoutSec * 1_000L
            // Initial dialer launch settle window before checking timer/chronometer
            delay(1_800L)

            var detectedSource: OutgoingPickupSource? = null
            while (isActive &&
                stateMachine.stage == CallCoordinatorStage.OUTGOING_DIALING &&
                stateMachine.activeCallId == callId
            ) {
                val signal = NativeTelephonyMonitor.detectOutgoingRemotePickupSignal()
                if (signal != null) {
                    detectedSource = signal
                    break
                }
                val elapsedMs = System.currentTimeMillis() - startedAt
                if (elapsedMs >= fallbackMs) {
                    detectedSource = OutgoingPickupSource.TIMEOUT_FALLBACK
                    break
                }
                val remainingSec = (((fallbackMs - elapsedMs) + 999L) / 1_000L).toInt().coerceAtLeast(1)
                _hudState.update {
                    it.copy(
                        countdownRemainingSec = remainingSec,
                        activityLabel = "Dialing · Engaging in ${remainingSec}s"
                    )
                }
                delay(450L)
            }

            if (!isActive ||
                stateMachine.stage != CallCoordinatorStage.OUTGOING_DIALING ||
                stateMachine.activeCallId != callId
            ) {
                return@launch
            }

            // Confirm call didn't hang up while ringing before auto-engaging Gemini Live
            if (NativeTelephonyMonitor.isOsAuthoritativelyIdle(appContext) &&
                (System.currentTimeMillis() - startedAt) >= OUTGOING_DIAL_GRACE_MS
            ) {
                onCallDisconnected(callId, outcome = "OUTGOING_UNANSWERED")
                return@launch
            }

            onAiCallActive(
                callId = callId,
                phoneNumber = phoneNumber,
                callerName = targetName,
                direction = "OUTBOUND",
                conversationGoal = callObjective,
                languageCode = sessionLangCode,
                telecomCircle = sessionTelecomCircle,
                simSlot = sessionSimSlot,
                pickupSource = detectedSource?.label ?: OutgoingPickupSource.TIMEOUT_FALLBACK.label
            )
        }
    }

    // =========================================================================
    // Active Gemini Live AI Call + Instant Take Over + Mid-Call Hand-Back
    // =========================================================================

    fun onAiCallActive(
        callId: String,
        phoneNumber: String,
        callerName: String,
        direction: String = "INBOUND",
        conversationGoal: String = "",
        languageCode: String = "hi-IN",
        telecomCircle: String = "India",
        simSlot: Int = 1,
        pickupSource: String = "",
        explicitHandback: Boolean = false
    ): Boolean {
        val cleanCallId = callId.trim().ifEmpty { stateMachine.activeCallId.ifEmpty { "call_${System.currentTimeMillis()}" } }
        val mode = if (explicitHandback || direction.equals("OUTBOUND", ignoreCase = true)) {
            CallingMode.FULL_AI_ASSISTANT
        } else {
            resolveEffectiveCallingMode()
        }
        if (mode != CallingMode.FULL_AI_ASSISTANT) {
            return false
        }

        val transitioned = if (explicitHandback) {
            stateMachine.onExplicitAiHandback(cleanCallId)
        } else {
            stateMachine.onAiActivated(cleanCallId, mode)
        }
        if (!transitioned) {
            return stateMachine.stage == CallCoordinatorStage.AI_ACTIVE
        }

        incomingCountdownJob?.cancel()
        incomingCountdownJob = null
        outgoingPickupJob?.cancel()
        outgoingPickupJob = null
        standbyCooldownJob?.cancel()
        standbyCooldownJob = null

        // Yield any competing Live Voice / Screen Vision / Standby mic before starting call audio bridge
        runCatching { onPreCallResourceYieldHook?.invoke() }

        val apiKey = resolveApiKeyForCall()
        if (apiKey.length < 20) {
            _hudState.update {
                it.copy(
                    callId = cleanCallId,
                    stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                    activityLabel = "Handset Control",
                    canHandBackToAi = true,
                    diagnosticMessage = "Gemini API Key missing — continue on handset."
                )
            }
            stateMachine.onHumanTakeover(cleanCallId)
            return false
        }

        val cfg = configRepo.currentConfig
        anyCallActiveFlag.set(true)
        stageEnteredAtMs = System.currentTimeMillis()
        sessionDirection = direction
        sessionGoal = conversationGoal.ifBlank { sessionGoal }
        sessionLangCode = languageCode
        sessionTelecomCircle = telecomCircle
        sessionSimSlot = simSlot.coerceIn(1, 2)
        reconnectStartedAtMs = 0L
        endCallGuard.reset()

        acquireScopedWakeLock(20 * 60 * 1000L)
        JarvisAutonomousCallService.ensureRunning(appContext)

        // Sync optional companion bridge speaker/mute without requiring it
        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        runCatching {
            if (bridgeClient.isBoundAndRegistered()) {
                bridgeClient.setSpeakerphone(true)
                bridgeClient.setMuted(false)
            }
        }

        var recordingActive = recorder.isRecording()
        if (stateMachine.claimRecordingOnce(cleanCallId)) {
            val wavFile = resolveCallWavFile(phoneNumber)
            recordingActive = recorder.start(wavFile)
        }

        val audioStarted = callAudioEngine.start(
            useSpeakerphone = true,
            audioProfile = cfg.callAudioProfile,
            speakerVolumePercent = cfg.callSpeakerVolumePercent,
            forceSpeakerOverBluetooth = cfg.forceSpeakerOverBluetooth,
            onUplinkChunk = { pcm16k ->
                if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE) {
                    liveCallClient?.sendPcmAudioChunk(pcm16k)
                }
            },
            onCallerActivity = {
                endCallGuard.markVoiceActivityDetected()
            }
        )

        if (!audioStarted) {
            releaseScopedWakeLock()
            if (recordingActive) {
                recorder.stopAndFinalize()
            }
            stateMachine.onHumanTakeover(cleanCallId)
            _hudState.update {
                it.copy(
                    callId = cleanCallId,
                    stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                    activityLabel = "Handset Control",
                    canHandBackToAi = true,
                    diagnosticMessage = "Microphone unavailable — manual call active."
                )
            }
            return false
        }

        val displayCaller = callerName.trim().ifEmpty { phoneNumber.ifEmpty { "Caller" } }
        val nowMs = System.currentTimeMillis()
        _hudState.value = NativeCallHudState(
            callId = cleanCallId,
            stage = CallCoordinatorStage.AI_ACTIVE,
            callingMode = mode,
            direction = direction,
            callerName = displayCaller,
            phoneNumber = phoneNumber,
            activityLabel = "Connecting Gemini Live...",
            startedAtMs = nowMs,
            countdownRemainingSec = 0,
            callObjective = sessionGoal,
            pickupDetectorSource = pickupSource,
            activeAudioProfile = cfg.callAudioProfile,
            bluetoothOverridden = callAudioEngine.bluetoothOverridden.value,
            canHandBackToAi = false,
            languageCode = languageCode,
            transcriptTurns = ArrayList(transcriptTurns)
        )

        JarvisLiveForegroundService.startCallHud(
            context = appContext,
            callerLabel = displayCaller,
            statusText = "AI Assistant Active · Tap Take Over anytime"
        )

        openDedicatedGeminiLiveCallSession(
            callId = cleanCallId,
            apiKey = apiKey,
            callerName = displayCaller,
            phoneNumber = phoneNumber,
            direction = direction,
            conversationGoal = sessionGoal,
            languageCode = languageCode
        )

        startUnifiedCallWatchdog(cleanCallId, displayCaller)
        return true
    }

    /**
     * Explicit 1-tap `"Let JARVIS Talk"` handover during `OUTGOING_DIALING` or `HUMAN_TAKEOVER`.
     */
    fun handBackToAiMidCall(): Boolean {
        val snap = _hudState.value
        val activeId = stateMachine.activeCallId.ifBlank { snap.callId }
        if (activeId.isBlank()) return false
        return onAiCallActive(
            callId = activeId,
            phoneNumber = snap.phoneNumber,
            callerName = snap.callerName,
            direction = snap.direction,
            conversationGoal = snap.callObjective.ifBlank { sessionGoal },
            languageCode = snap.languageCode.ifBlank { sessionLangCode },
            telecomCircle = sessionTelecomCircle,
            simSlot = sessionSimSlot,
            pickupSource = OutgoingPickupSource.MANUAL_HANDOVER.label,
            explicitHandback = true
        )
    }

    /**
     * `<100ms` atomic Human Takeover triggered from Top HUD Banner, Ongoing Notification,
     * or `Jarvis-Dialer` AIDL callback. Keeps the Anti-Zombie Watchdog running!
     */
    fun triggerHumanTakeover(callId: String = ""): Boolean {
        val activeId = callId.trim().ifEmpty { stateMachine.activeCallId }
        if (!stateMachine.onHumanTakeover(activeId)) {
            return false
        }

        incomingCountdownJob?.cancel()
        incomingCountdownJob = null
        outgoingPickupJob?.cancel()
        outgoingPickupJob = null
        autoAnswerRequestedByJarvis = false
        stageEnteredAtMs = System.currentTimeMillis()

        // Immediate <100ms audio/AI teardown
        callAudioEngine.takeoverStopImmediate()
        runCatching { liveCallClient?.disconnect() }
        liveCallClient = null
        reconnectStartedAtMs = 0L

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        runCatching { if (bridgeClient.isBoundAndRegistered()) bridgeClient.setSpeakerphone(false) }

        if (recorder.isRecording()) {
            val partialResult = recorder.stopAndFinalize()
            persistCallRecordingToVault(activeId, partialResult, outcome = "HUMAN_TAKEOVER")
        }

        releaseScopedWakeLock()
        JarvisLiveForegroundService.stopCallHud(appContext)

        _hudState.update { cur ->
            cur.copy(
                stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                activityLabel = "Handset Control · Your Call",
                countdownRemainingSec = 0,
                audioLevel = 0f,
                canHandBackToAi = true,
                reconnectWarningActive = false,
                diagnosticMessage = ""
            )
        }
        // CRITICAL: Keep Anti-Zombie Watchdog active in HUMAN_TAKEOVER so banner vanishes as soon as call ends!
        startUnifiedCallWatchdog(activeId, _hudState.value.callerName)
        return true
    }

    fun endCallFromUserAction(callId: String = "") {
        val targetId = callId.trim().ifEmpty { stateMachine.activeCallId }
        NativeTelephonyMonitor.attemptTwoTierEndCall(appContext, targetId)
        onCallDisconnected(targetId, outcome = "USER_ENDED")
    }

    /**
     * Immediately tears down any pending or active call state and resets HUD + state machine
     * back to IDLE (e.g. when an outbound ACTION_CALL launch fails before Telecom engages).
     */
    fun forceResetToIdle(reason: String = "reset") {
        val normalizedOutcome = reason.trim()
            .ifEmpty { "RESET" }
            .uppercase(java.util.Locale.ROOT)
            .replace(Regex("[^A-Z0-9]+"), "_")
        onCallDisconnected(stateMachine.activeCallId, outcome = normalizedOutcome)
        standbyCooldownJob?.cancel()
        standbyCooldownJob = null
        stateMachine.resetToIdle()
        anyCallActiveFlag.set(false)
        _hudState.value = NativeCallHudState(callingMode = resolveEffectiveCallingMode())
    }

    fun onCallDisconnected(callId: String = "", outcome: String = "COMPLETED") {
        val targetId = callId.trim().ifEmpty { stateMachine.activeCallId }
        val transitioned = stateMachine.onDisconnected(targetId)
        if (!transitioned && stateMachine.stage == CallCoordinatorStage.IDLE && !_hudState.value.isBannerVisible) {
            anyCallActiveFlag.set(false)
            return
        }

        incomingCountdownJob?.cancel()
        incomingCountdownJob = null
        outgoingPickupJob?.cancel()
        outgoingPickupJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        autoAnswerRequestedByJarvis = false

        callAudioEngine.takeoverStopImmediate()
        runCatching { liveCallClient?.disconnect() }
        liveCallClient = null
        reconnectStartedAtMs = 0L

        if (recorder.isRecording()) {
            val result = recorder.stopAndFinalize()
            persistCallRecordingToVault(targetId, result, outcome = outcome)
        }

        runCatching {
            val bridge = JarvisPhoneBridgeClient.getInstance(appContext)
            if (bridge.isBoundAndRegistered()) bridge.setSpeakerphone(false)
        }
        releaseScopedWakeLock()
        JarvisLiveForegroundService.stopCallHud(appContext)
        anyCallActiveFlag.set(false)

        _hudState.update { cur ->
            cur.copy(
                stage = CallCoordinatorStage.DISCONNECTED,
                activityLabel = "Call Ended",
                countdownRemainingSec = 0,
                audioLevel = 0f,
                canHandBackToAi = false,
                reconnectWarningActive = false
            )
        }
        stateMachine.resetToIdle()

        // Reset HUD to clean IDLE shortly and resume All-Time Background Voice Standby after 2.5s cooldown
        standbyCooldownJob?.cancel()
        standbyCooldownJob = scope.launch {
            delay(800L)
            if (stateMachine.stage == CallCoordinatorStage.IDLE) {
                _hudState.value = NativeCallHudState(callingMode = resolveEffectiveCallingMode())
            }
            delay(1_700L) // Total 2.5s post-call audio cooldown before resuming background voice standby
            if (stateMachine.stage == CallCoordinatorStage.IDLE) {
                runCatching { onPostCallStandbyResumeHook?.invoke() }
            }
        }
    }

    private fun openDedicatedGeminiLiveCallSession(
        callId: String,
        apiKey: String,
        callerName: String,
        phoneNumber: String,
        direction: String,
        conversationGoal: String,
        languageCode: String
    ) {
        val cfg = configRepo.currentConfig
        val systemInstruction = AssistantPersonality.buildPhoneCallSystemInstruction(
            callerName = callerName,
            phoneNumber = phoneNumber,
            direction = direction,
            languageCode = languageCode,
            userName = cfg.userName,
            userHonorific = cfg.userHonorific,
            assistantName = cfg.assistantName,
            conversationGoal = conversationGoal
        )
        val declarations = AssistantPersonality.buildPhoneCallFunctionDeclarations()

        runCatching { liveCallClient?.disconnect() }
        val client = GeminiLiveClient(
            infiniteReconnectForCall = true,
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) {
                    if (stateMachine.stage != CallCoordinatorStage.AI_ACTIVE || stateMachine.activeCallId != callId) {
                        return
                    }
                    when (state) {
                        LiveConnectionState.LISTENING -> {
                            reconnectStartedAtMs = 0L
                            _hudState.update {
                                it.copy(
                                    activityLabel = "Listening to caller...",
                                    reconnectWarningActive = false,
                                    diagnosticMessage = ""
                                )
                            }
                            JarvisLiveForegroundService.updateCallHud(
                                appContext,
                                callerName,
                                "Listening · Tap Take Over anytime"
                            )
                            if (stateMachine.claimGreetingOnce(callId)) {
                                val greetingPrompt = buildSingleGreetingPrompt(
                                    cfg = configRepo.currentConfig,
                                    direction = direction,
                                    callerName = callerName,
                                    conversationGoal = conversationGoal,
                                    languageCode = languageCode
                                )
                                liveCallClient?.sendUserTextTurn(greetingPrompt)
                            }
                        }

                        LiveConnectionState.SPEAKING -> {
                            reconnectStartedAtMs = 0L
                            _hudState.update {
                                it.copy(
                                    activityLabel = "JARVIS Speaking...",
                                    reconnectWarningActive = false
                                )
                            }
                        }

                        LiveConnectionState.RECONNECTING -> {
                            if (reconnectStartedAtMs == 0L) {
                                reconnectStartedAtMs = System.currentTimeMillis()
                            }
                            _hudState.update {
                                it.copy(
                                    activityLabel = detail.ifBlank { "Reconnecting Live AI..." }
                                )
                            }
                        }

                        LiveConnectionState.ERROR -> {
                            if (reconnectStartedAtMs == 0L) {
                                reconnectStartedAtMs = System.currentTimeMillis()
                            }
                            _hudState.update {
                                it.copy(
                                    activityLabel = "AI Paused — Call Connected",
                                    diagnosticMessage = detail
                                )
                            }
                        }

                        else -> Unit
                    }
                }

                override fun onAudioOutput(pcm24kBytes: ByteArray) {
                    if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE) {
                        callAudioEngine.enqueueAssistantPcm24k(pcm24kBytes)
                    }
                }

                override fun onBargeInInterrupted() {
                    callAudioEngine.interruptPlayback()
                }

                override fun onUserTranscript(text: String) {
                    val clean = text.trim()
                    if (clean.isEmpty()) return
                    endCallGuard.recordCallerTranscript(clean)
                    transcriptTurns.add(
                        CallTranscriptTurn(
                            speaker = "CALLER",
                            text = clean,
                            languageCode = sessionLangCode
                        )
                    )
                    _hudState.update { it.copy(transcriptTurns = ArrayList(transcriptTurns)) }
                }

                override fun onAssistantTranscript(text: String, turnComplete: Boolean) {
                    if (text.isNotBlank()) {
                        if (assistantDraftBuffer.isNotEmpty() && !assistantDraftBuffer.endsWith(" ")) {
                            assistantDraftBuffer.append(' ')
                        }
                        assistantDraftBuffer.append(text.trim())
                    }
                    if (turnComplete) {
                        val fullLine = assistantDraftBuffer.toString().trim()
                        assistantDraftBuffer.clear()
                        if (fullLine.isNotEmpty()) {
                            transcriptTurns.add(
                                CallTranscriptTurn(
                                    speaker = "JARVIS",
                                    text = fullLine,
                                    languageCode = sessionLangCode
                                )
                            )
                            _hudState.update { it.copy(transcriptTurns = ArrayList(transcriptTurns)) }
                        }
                    }
                }

                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject {
                    if (!toolName.equals("end_call", ignoreCase = true)) {
                        return JSONObject().put("ok", false).put("error", "Unsupported call tool: $toolName")
                    }
                    val decision = endCallGuard.evaluateEndCallRequest(args)
                    return if (decision.allowed) {
                        scope.launch {
                            delay(1_100L)
                            if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE &&
                                stateMachine.activeCallId == callId
                            ) {
                                NativeTelephonyMonitor.attemptTwoTierEndCall(appContext, callId)
                                onCallDisconnected(callId, outcome = "COMPLETED")
                            }
                        }
                        JSONObject().put("ok", true).put("decision", decision.reason)
                    } else {
                        JSONObject()
                            .put("ok", false)
                            .put("blocked", true)
                            .put("reason", decision.reason)
                            .put("instruction", decision.blockFeedbackForModel)
                    }
                }
            }
        )
        liveCallClient = client
        client.connect(
            apiKey = apiKey,
            systemInstruction = systemInstruction,
            functionDeclarations = declarations,
            webSearchEnabled = false
        )
    }

    /**
     * Unified 1,500ms Anti-Zombie Watchdog + Call Duration Timer + Silence Watchdog.
     * Runs continuously across ALL active call stages (including `HUMAN_TAKEOVER`, `RINGING`,
     * `INCOMING_COUNTDOWN`, `ANSWERING`, `OUTGOING_DIALING`, and `AI_ACTIVE`) so a call ended
     * from lock screen or dialer NEVER leaves a stuck banner.
     */
    private fun startUnifiedCallWatchdog(callId: String, callerLabel: String) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var consecutiveIdlePolls = 0
            while (isActive && stateMachine.stage.isActiveCallState && stateMachine.activeCallId == callId) {
                delay(ANTI_ZOMBIE_POLL_MS)
                val now = System.currentTimeMillis()
                val curStage = stateMachine.stage
                val stageAgeMs = now - stageEnteredAtMs

                // 1. Anti-Zombie OS call check across every active stage
                val inInitialGrace = (curStage == CallCoordinatorStage.OUTGOING_DIALING && stageAgeMs < OUTGOING_DIAL_GRACE_MS) ||
                    (curStage == CallCoordinatorStage.RINGING && stageAgeMs < 2_500L) ||
                    (curStage == CallCoordinatorStage.INCOMING_COUNTDOWN && stageAgeMs < 2_500L)

                if (!inInitialGrace && NativeTelephonyMonitor.isOsAuthoritativelyIdle(appContext)) {
                    consecutiveIdlePolls += 1
                    if (consecutiveIdlePolls >= 2) {
                        onCallDisconnected(callId, outcome = "OS_IDLE_WATCHDOG")
                        break
                    }
                } else {
                    consecutiveIdlePolls = 0
                }

                // 2. Update elapsed duration
                val elapsed = ((now - _hudState.value.startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
                val recStart = reconnectStartedAtMs
                val reconnectOver10s = curStage == CallCoordinatorStage.AI_ACTIVE &&
                    recStart > 0L && (now - recStart) >= RECONNECT_BANNER_THRESHOLD_MS

                _hudState.update { cur ->
                    cur.copy(
                        elapsedSeconds = elapsed,
                        reconnectWarningActive = reconnectOver10s
                    )
                }

                if (curStage != CallCoordinatorStage.AI_ACTIVE) continue

                if (reconnectOver10s) {
                    JarvisLiveForegroundService.updateCallHud(
                        appContext,
                        callerLabel,
                        "AI audio reconnecting (>10s) · Cellular call active"
                    )
                }

                when (endCallGuard.evaluateSilenceAction(now)) {
                    SilenceWatchdogAction.CHECK_IN_1 -> {
                        endCallGuard.recordCheckInDelivered(now)
                        liveCallClient?.sendUserTextTurn(
                            "[SYSTEM WATCHDOG] The caller has been quiet for 25 seconds. Gently ask once if they are still there or can hear you."
                        )
                    }

                    SilenceWatchdogAction.CHECK_IN_2 -> {
                        endCallGuard.recordCheckInDelivered(now)
                        liveCallClient?.sendUserTextTurn(
                            "[SYSTEM WATCHDOG] The caller has been quiet for 50 seconds. Check in politely one last time before wrapping up."
                        )
                    }

                    SilenceWatchdogAction.AUTO_HANGUP_ALLOWED -> {
                        val decision = endCallGuard.evaluateEndCallRequest(nowMs = now)
                        if (decision.allowed) {
                            NativeTelephonyMonitor.attemptTwoTierEndCall(appContext, callId)
                            onCallDisconnected(callId, outcome = "SILENCE_TIMEOUT_75S")
                            break
                        }
                    }

                    SilenceWatchdogAction.NONE -> Unit
                }
            }
        }
    }

    private fun announceCallerOnceWithDucking(displayCaller: String) {
        scope.launch(Dispatchers.Main) {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@launch
            val req = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
            } else {
                null
            }
            if (req != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { am.requestAudioFocus(req) }
            }
            val lang = settingsStore.current.language
            val line = when (lang) {
                AssistantLanguage.HINGLISH -> "$displayCaller ka call aa raha hai."
                AssistantLanguage.BENGLISH -> "$displayCaller phone korchen."
                AssistantLanguage.ENGLISH -> "Incoming call from $displayCaller."
            }
            announceTts.speak(line, lang) {
                if (req != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { am.abandonAudioFocusRequest(req) }
                }
            }
        }
    }

    private fun persistCallRecordingToVault(
        callId: String,
        rec: com.jarvis.assistant.calling.recorder.DualTrackRecordingResult,
        outcome: String
    ) {
        val snap = _hudState.value
        val turnsSnapshot = ArrayList(transcriptTurns)
        val arr = JSONArray().apply { turnsSnapshot.forEach { put(it.toJsonObject()) } }
        val callType = if (sessionDirection.equals("OUTBOUND", ignoreCase = true)) "OUTGOING" else "INCOMING"

        if (rec.filePath.isNotEmpty() || turnsSnapshot.isNotEmpty()) {
            autonomousDb.insertCallRecording(
                CallRecordingEntity(
                    id = 0L,
                    bridgeId = callId,
                    direction = sessionDirection,
                    callType = callType,
                    aiHandled = true,
                    callerName = snap.callerName.ifEmpty { snap.phoneNumber.ifEmpty { "Unknown Caller" } },
                    phoneNumber = snap.phoneNumber,
                    filePath = rec.filePath,
                    contentUri = "",
                    timestampMs = System.currentTimeMillis(),
                    durationSeconds = rec.durationSeconds.coerceAtLeast(1),
                    telecomCircle = sessionTelecomCircle,
                    preResolvedLanguage = sessionLangCode,
                    detectedLanguage = sessionLangCode,
                    detectedEmotion = CallerEmotionCategory.CASUAL_FRIENDLY.name,
                    simSlot = sessionSimSlot,
                    recordingMode = rec.recordingMode,
                    conversationGoal = sessionGoal,
                    transcriptJson = arr.toString(),
                    callOutcome = outcome,
                    isBriefed = false,
                    callerRmsDb = rec.callerRmsDb,
                    assistantRmsDb = rec.assistantRmsDb,
                    diagnosticsBadge = rec.diagnosticsBadge
                )
            )
        }
        runCatching { JarvisPhoneBridgeClient.getInstance(appContext).getRecordingsJson() }
        runCatching { PostCallBriefingManager.getInstance(appContext).refreshUnbriefedQueue() }
        runCatching { onCallEndedPersistenceHook?.invoke() }
    }

    private fun resolveApiKeyForCall(): String {
        return settingsStore.current.geminiApiKey.trim().ifEmpty {
            CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
        }
    }

    private fun hasApiKeyForCall(): Boolean = resolveApiKeyForCall().length >= 20

    private fun resolveEffectiveCallingMode(): CallingMode {
        val sMode = settingsStore.current.callingMode
        val rMode = configRepo.currentConfig.callingMode
        return if (sMode != rMode) sMode else rMode
    }

    private fun resolveCallerDisplayName(phoneNumber: String, notifTitleFallback: String): String {
        if (phoneNumber.isNotBlank() &&
            NativeTelephonyMonitor.hasPermission(appContext, android.Manifest.permission.READ_CONTACTS)
        ) {
            val lookupName = runCatching {
                val uri = android.net.Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    android.net.Uri.encode(phoneNumber)
                )
                appContext.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
                }.orEmpty()
            }.getOrDefault("")
            if (lookupName.isNotBlank()) return lookupName
        }
        return notifTitleFallback.trim().ifBlank { phoneNumber.ifBlank { "Incoming Caller" } }
    }

    private fun isSavedDeviceContact(phoneNumber: String): Boolean {
        if (phoneNumber.isBlank()) return false
        if (!NativeTelephonyMonitor.hasPermission(appContext, android.Manifest.permission.READ_CONTACTS)) {
            return false
        }
        return runCatching {
            val uri = android.net.Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(phoneNumber)
            )
            appContext.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup._ID),
                null,
                null,
                null
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    private fun buildSingleGreetingPrompt(
        cfg: com.jarvis.assistant.autopilot.UserPersonalizationConfig,
        direction: String,
        callerName: String,
        conversationGoal: String,
        languageCode: String
    ): String {
        return if (direction.equals("OUTBOUND", ignoreCase = true) && conversationGoal.isNotBlank()) {
            "[CALL CONNECTED] Deliver a brief, warm 1-sentence opening greeting as ${cfg.assistantName} calling on behalf of ${cfg.formattedUserTitle} to $callerName regarding: $conversationGoal. Speak ONLY the greeting once."
        } else {
            val baseGreeting = cfg.buildOpeningCallGreeting(languageCode)
            "[CALL CONNECTED] Speak this exact opening greeting naturally ONCE right now (without adding extra preamble): \"$baseGreeting\""
        }
    }

    private fun resolveCallWavFile(phoneNumber: String): File {
        val cleanNum = phoneNumber.replace(Regex("[^0-9A-Za-z+]"), "_").ifEmpty { "unknown" }
        val recordingsDirType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Environment.DIRECTORY_RECORDINGS
        } else {
            Environment.DIRECTORY_MUSIC
        }
        val baseDir = runCatching {
            appContext.getExternalFilesDir(recordingsDirType)?.let { File(it, "JARVIS_Calls") }
        }.getOrNull() ?: File(appContext.filesDir, "jarvis_recordings")
        if (!baseDir.exists()) baseDir.mkdirs()
        return File(baseDir, "jarvis_call_${cleanNum}_${System.currentTimeMillis()}.wav")
    }

    private fun acquireScopedWakeLock(timeoutMs: Long = 20 * 60 * 1000L) {
        runCatching {
            if (wakeLock == null) {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisOS::NativeAiCallWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(timeoutMs)
            }
        }
    }

    private fun releaseScopedWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    companion object {
        private const val RECONNECT_BANNER_THRESHOLD_MS = 10_000L
        private const val ANTI_ZOMBIE_POLL_MS = 1_500L
        private const val ANSWER_AUDIO_SETTLE_DELAY_MS = 600L
        private const val OUTGOING_DIAL_GRACE_MS = 4_500L

        private val anyCallActiveFlag = AtomicBoolean(false)

        @Volatile
        private var INSTANCE: CallSessionCoordinator? = null

        @JvmStatic
        fun isAnyCallActiveStatic(): Boolean = anyCallActiveFlag.get()

        @JvmStatic
        fun getInstance(context: Context): CallSessionCoordinator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: CallSessionCoordinator(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
