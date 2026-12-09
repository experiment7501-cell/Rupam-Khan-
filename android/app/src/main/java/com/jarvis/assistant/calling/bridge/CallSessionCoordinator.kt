package com.jarvis.assistant.calling.bridge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.CallTranscriptTurn
import com.jarvis.assistant.autopilot.CallerEmotionCategory
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.autopilot.JarvisAutonomousCallService
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.autopilot.PostCallBriefingManager
import com.jarvis.assistant.autopilot.PreCallGeoLanguageResolver
import com.jarvis.assistant.autopilot.UserConfigRepository
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.calling.audio.MicGateState
import com.jarvis.assistant.calling.audio.NativeCallAudioEngine
import com.jarvis.assistant.calling.guards.EndCallPolicyGuard
import com.jarvis.assistant.calling.guards.SilenceWatchdogAction
import com.jarvis.assistant.calling.recorder.DualTrackCallRecorder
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class CallCoordinatorStage {
    IDLE,
    RINGING,
    AI_ACTIVE,
    HUMAN_TAKEOVER,
    DISCONNECTED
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
    val reconnectWarningActive: Boolean = false,
    val diagnosticMessage: String = "",
    val languageCode: String = "hi-IN",
    val transcriptTurns: List<CallTranscriptTurn> = emptyList()
) {
    val isBannerVisible: Boolean
        get() = stage == CallCoordinatorStage.RINGING ||
            stage == CallCoordinatorStage.AI_ACTIVE ||
            stage == CallCoordinatorStage.HUMAN_TAKEOVER
}

/**
 * Pure JVM Deterministic Call Lifecycle State Machine & Idempotency Guard.
 *
 * Enforces strict transitions:
 * `IDLE -> RINGING(callId, callerInfo) -> AI_ACTIVE(callId) -> HUMAN_TAKEOVER(callId) -> DISCONNECTED(callId)`
 * and atomic once-per-`callId` greeting, recording, and caller-announcement guarantees.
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
            if (activeCallId == cleanId && stage == CallCoordinatorStage.RINGING) {
                return false // Idempotent duplicate ring event for same callId
            }
            activeCallId = cleanId
            this.callerName = callerName
            this.phoneNumber = phoneNumber
            this.callingMode = mode
            stage = CallCoordinatorStage.RINGING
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

    fun onHumanTakeover(callId: String? = null): Boolean {
        synchronized(lock) {
            if (stage != CallCoordinatorStage.AI_ACTIVE && stage != CallCoordinatorStage.RINGING) {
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
 * Unified Phase 3 Coordinator synchronizing `Jarvis-Dialer`, `NativeCallAudioEngine`,
 * `GeminiLiveClient`, `DualTrackCallRecorder`, `EndCallPolicyGuard`, and the Clay Call HUD.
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
    private var reconnectStartedAtMs: Long = 0L

    @Volatile
    private var onCallEndedPersistenceHook: (() -> Unit)? = null

    private val _hudState = MutableStateFlow(NativeCallHudState())
    val hudState: StateFlow<NativeCallHudState> = _hudState.asStateFlow()

    init {
        scope.launch {
            callAudioEngine.audioLevelFlow.collect { lvl ->
                if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE) {
                    _hudState.update { it.copy(audioLevel = lvl, gateState = callAudioEngine.gateState.value) }
                }
            }
        }
    }

    fun setOnCallEndedPersistenceHook(hook: (() -> Unit)?) {
        onCallEndedPersistenceHook = hook
    }

    fun currentStage(): CallCoordinatorStage = stateMachine.stage

    /**
     * Enforces strict `STATE_RINGING` non-interference:
     * - In `FULL_AI_ASSISTANT` mode: ZERO microphone access, ZERO AudioFocus, ZERO TTS/greeting,
     *   ZERO WakeLock while ringing so cellular ringtones play cleanly.
     * - In `SMART_DIAL_AND_ANNOUNCE` mode: ducks ringtone once per `callId` via
     *   `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, announces caller name once, and abandons focus.
     */
    fun onIncomingRinging(
        callId: String,
        phoneNumber: String,
        callerName: String,
        simSlot: Int = 1,
        languageCode: String = "hi-IN",
        telecomCircle: String = "India"
    ) {
        val mode = resolveEffectiveCallingMode()
        val isNewRing = stateMachine.onRinging(callId, callerName, phoneNumber, mode)
        if (!isNewRing) return

        sessionDirection = "INBOUND"
        sessionGoal = ""
        sessionLangCode = languageCode
        sessionTelecomCircle = telecomCircle
        sessionSimSlot = simSlot.coerceIn(1, 2)
        transcriptTurns.clear()
        assistantDraftBuffer.clear()
        reconnectStartedAtMs = 0L

        val displayCaller = callerName.trim().ifEmpty { phoneNumber.ifEmpty { "Incoming Caller" } }
        _hudState.value = NativeCallHudState(
            callId = callId,
            stage = CallCoordinatorStage.RINGING,
            callingMode = mode,
            direction = "INBOUND",
            callerName = displayCaller,
            phoneNumber = phoneNumber,
            activityLabel = if (mode == CallingMode.SMART_DIAL_AND_ANNOUNCE) {
                "Smart Dial & Announce · Ringing"
            } else {
                "Incoming Ringing"
            },
            startedAtMs = System.currentTimeMillis(),
            languageCode = languageCode
        )

        if (mode == CallingMode.SMART_DIAL_AND_ANNOUNCE && stateMachine.claimSmartAnnouncementOnce(callId)) {
            announceCallerOnceWithDucking(displayCaller)
        }
    }

    /**
     * Activates Pure Native Gemini Live + Half-Duplex Audio + Dual-Track WAV Recorder
     * upon `STATE_ACTIVE` (or AI handover) exclusively in `FULL_AI_ASSISTANT` mode.
     */
    fun onAiCallActive(
        callId: String,
        phoneNumber: String,
        callerName: String,
        direction: String = "INBOUND",
        conversationGoal: String = "",
        languageCode: String = "hi-IN",
        telecomCircle: String = "India",
        simSlot: Int = 1
    ): Boolean {
        val cleanCallId = callId.trim().ifEmpty { "call_${System.currentTimeMillis()}" }
        val mode = resolveEffectiveCallingMode()
        if (mode != CallingMode.FULL_AI_ASSISTANT) {
            return false
        }
        if (!stateMachine.onAiActivated(cleanCallId, mode)) {
            return stateMachine.stage == CallCoordinatorStage.AI_ACTIVE
        }

        val apiKey = settingsStore.current.geminiApiKey.trim().ifEmpty {
            CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
        }
        if (apiKey.length < 20) {
            _hudState.update {
                it.copy(
                    callId = cleanCallId,
                    stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                    diagnosticMessage = "Gemini API Key missing — continue on handset."
                )
            }
            stateMachine.onHumanTakeover(cleanCallId)
            return false
        }

        sessionDirection = direction
        sessionGoal = conversationGoal
        sessionLangCode = languageCode
        sessionTelecomCircle = telecomCircle
        sessionSimSlot = simSlot.coerceIn(1, 2)
        reconnectStartedAtMs = 0L
        endCallGuard.reset()

        // Scoped Partial WakeLock ONLY while AI call is active
        acquireScopedWakeLock()
        JarvisAutonomousCallService.ensureRunning(appContext)

        // Defer Jarvis-Dialer's recorder so there is zero mic hardware contention
        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        bridgeClient.setSpeakerphone(true)
        bridgeClient.setMuted(false)

        // Start DualTrackCallRecorder at most once per callId
        var recordingActive = recorder.isRecording()
        if (stateMachine.claimRecordingOnce(cleanCallId)) {
            val wavFile = resolveCallWavFile(phoneNumber)
            recordingActive = recorder.start(wavFile)
        }

        val audioStarted = callAudioEngine.start(
            useSpeakerphone = true,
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
            conversationGoal = conversationGoal,
            languageCode = languageCode
        )

        startSilenceAndTimerWatchdog(cleanCallId, displayCaller)
        return true
    }

    /**
     * `<100ms` atomic Human Takeover triggered from Top HUD Banner, Ongoing Notification,
     * or `Jarvis-Dialer` AIDL callback.
     */
    fun triggerHumanTakeover(callId: String = ""): Boolean {
        val activeId = callId.trim().ifEmpty { stateMachine.activeCallId }
        if (!stateMachine.onHumanTakeover(activeId)) {
            return false
        }

        watchdogJob?.cancel()
        watchdogJob = null

        // Immediate <100ms audio/AI teardown
        callAudioEngine.takeoverStopImmediate()
        runCatching { liveCallClient?.disconnect() }
        liveCallClient = null
        reconnectStartedAtMs = 0L

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        runCatching { bridgeClient.setSpeakerphone(false) }

        if (recorder.isRecording()) {
            val partialResult = recorder.stopAndFinalize()
            persistCallRecordingToVault(activeId, partialResult, outcome = "HUMAN_TAKEOVER")
        }

        releaseScopedWakeLock()
        JarvisLiveForegroundService.stopCallHud(appContext)

        _hudState.update { cur ->
            cur.copy(
                stage = CallCoordinatorStage.HUMAN_TAKEOVER,
                activityLabel = "Human Takeover · Your Call",
                audioLevel = 0f,
                reconnectWarningActive = false,
                diagnosticMessage = ""
            )
        }
        return true
    }

    fun endCallFromUserAction(callId: String = "") {
        val targetId = callId.trim().ifEmpty { stateMachine.activeCallId }
        runCatching { JarvisPhoneBridgeClient.getInstance(appContext).disconnectCall(targetId) }
        onCallDisconnected(targetId, outcome = "USER_ENDED")
    }

    fun onCallDisconnected(callId: String = "", outcome: String = "COMPLETED") {
        val targetId = callId.trim().ifEmpty { stateMachine.activeCallId }
        if (!stateMachine.onDisconnected(targetId)) {
            if (stateMachine.stage == CallCoordinatorStage.IDLE) return
        }

        watchdogJob?.cancel()
        watchdogJob = null
        callAudioEngine.takeoverStopImmediate()
        runCatching { liveCallClient?.disconnect() }
        liveCallClient = null
        reconnectStartedAtMs = 0L

        if (recorder.isRecording()) {
            val result = recorder.stopAndFinalize()
            persistCallRecordingToVault(targetId, result, outcome = outcome)
        }

        runCatching { JarvisPhoneBridgeClient.getInstance(appContext).setSpeakerphone(false) }
        releaseScopedWakeLock()
        JarvisLiveForegroundService.stopCallHud(appContext)

        _hudState.update { cur ->
            cur.copy(
                stage = CallCoordinatorStage.DISCONNECTED,
                activityLabel = "Call Ended",
                audioLevel = 0f,
                reconnectWarningActive = false
            )
        }
        stateMachine.resetToIdle()
        scope.launch {
            delay(1_200L)
            if (stateMachine.stage == CallCoordinatorStage.IDLE) {
                _hudState.value = NativeCallHudState(callingMode = resolveEffectiveCallingMode())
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
                            // Speak opening greeting STRICTLY ONCE per callId exclusively via Gemini Live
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
                            delay(1_100L) // allow final closing audio frames to drain politely
                            if (stateMachine.stage == CallCoordinatorStage.AI_ACTIVE &&
                                stateMachine.activeCallId == callId
                            ) {
                                JarvisPhoneBridgeClient.getInstance(appContext).disconnectCall(callId)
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

    private fun startSilenceAndTimerWatchdog(callId: String, callerLabel: String) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && stateMachine.stage == CallCoordinatorStage.AI_ACTIVE && stateMachine.activeCallId == callId) {
                delay(1_000L)
                val now = System.currentTimeMillis()
                val elapsed = ((now - _hudState.value.startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
                val recStart = reconnectStartedAtMs
                val reconnectOver10s = recStart > 0L && (now - recStart) >= RECONNECT_BANNER_THRESHOLD_MS

                _hudState.update { cur ->
                    cur.copy(
                        elapsedSeconds = elapsed,
                        reconnectWarningActive = reconnectOver10s
                    )
                }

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
                            JarvisPhoneBridgeClient.getInstance(appContext).disconnectCall(callId)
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

    private fun resolveEffectiveCallingMode(): CallingMode {
        val sMode = settingsStore.current.callingMode
        val rMode = configRepo.currentConfig.callingMode
        return if (sMode != rMode) sMode else rMode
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

    private fun acquireScopedWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisOS::NativeAiCallWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(20 * 60 * 1000L)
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

        @Volatile
        private var INSTANCE: CallSessionCoordinator? = null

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
