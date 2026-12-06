package com.jarvis.assistant.autopilot

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class AutonomousCallLifecycleStage(val wireName: String) {
    IDLE("IDLE"),
    INCOMING_RINGING("INCOMING_RINGING"),
    PRE_RESOLVE_REGION("PRE_RESOLVE_REGION"),
    RINGING_COUNTDOWN("RINGING_COUNTDOWN"),
    DIALING("DIALING"),
    RINGING("RINGING"),
    PRE_ANSWER_SILENT_RECORDING("PRE_ANSWER_SILENT_RECORDING"),
    AUTO_ANSWERING("AUTO_ANSWERING"),
    AI_CONVERSATION_ACTIVE("AI_CONVERSATION_ACTIVE"),
    TAKEN_OVER_BY_USER("TAKEN_OVER_BY_USER"),
    POLITE_WRAP_UP("POLITE_WRAP_UP"),
    FINALIZED_UNBRIEFED("FINALIZED_UNBRIEFED")
}

data class AutonomousCallRuntimeState(
    val direction: String = "INBOUND", // "INBOUND" | "OUTBOUND"
    val stage: AutonomousCallLifecycleStage = AutonomousCallLifecycleStage.IDLE,
    val aiActivityState: String = "IDLE", // "IDLE" | "RESOLVING_REGION" | "DIALING" | "SPEAKING" | "LISTENING" | "BARGE_IN_DETECTED" | "USER_CONTROL"
    val callerName: String = "",
    val phoneNumber: String = "",
    val conversationGoal: String = "",
    val telecomCircle: String = "India",
    val preSetLanguage: String = "hi-IN",
    val preSetLanguageLabel: String = "Hindi",
    val detectedLanguage: String = "hi-IN",
    val detectedLanguageLabel: String = "Hindi",
    val languageSwitchedMidCall: Boolean = false,
    val resolutionSource: String = "TELECOM_CIRCLE_GEO",
    val countdownRemainingSec: Int = 0,
    val detectedEmotion: CallerEmotionCategory = CallerEmotionCategory.CASUAL_FRIENDLY,
    val simSlot: Int = 1,
    val isSilentRecordingActive: Boolean = false,
    val isTakenOverByUser: Boolean = false,
    val bargeInCount: Int = 0,
    val callStartedAtMs: Long = 0L,
    val lastSpokenAssistantLine: String = "",
    val lastCallerUtterance: String = "",
    val lastRecordingPath: String = "",
    val summaryText: String = "",
    val actionItems: List<String> = emptyList(),
    val transcriptTurns: List<CallTranscriptTurn> = emptyList()
) {
    fun toJsonObject(): JSONObject {
        val canonicalStage = if (stage == AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER) {
            "USER_TAKEN_OVER"
        } else {
            stage.wireName
        }
        return JSONObject().apply {
            put("direction", direction)
            put("stage", canonicalStage)
            put("aiActivityState", aiActivityState)
            put("aiVoiceState", aiActivityState)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("conversationGoal", conversationGoal)
            put("telecomCircle", telecomCircle)
            put("preSetLanguage", preSetLanguage)
            put("preResolvedLanguage", preSetLanguage)
            put("preSetLanguageLabel", preSetLanguageLabel)
            put("detectedLanguage", detectedLanguage)
            put("detectedLanguageLabel", detectedLanguageLabel)
            put("languageLabel", if (languageSwitchedMidCall) detectedLanguageLabel else preSetLanguageLabel)
            put("languageSwitchedMidCall", languageSwitchedMidCall)
            put("resolutionSource", resolutionSource)
            put("countdownRemainingSec", countdownRemainingSec)
            put("detectedEmotion", detectedEmotion.name)
            put("simSlot", simSlot)
            put("isSilentRecordingActive", isSilentRecordingActive)
            put("isTakenOverByUser", isTakenOverByUser)
            put("isUserTakenOver", isTakenOverByUser)
            put("bargeInCount", bargeInCount)
            put("callStartedAtMs", callStartedAtMs)
            put("lastSpokenAssistantLine", lastSpokenAssistantLine)
            put("lastCallerUtterance", lastCallerUtterance)
            put("lastRecordingPath", lastRecordingPath)
            put("summaryText", summaryText)
            val actionsArr = JSONArray()
            actionItems.forEach { actionsArr.put(it) }
            put("actionItems", actionsArr)
            val arr = JSONArray()
            transcriptTurns.forEach { arr.put(it.toJsonObject()) }
            put("transcriptTurns", arr)
            put("transcript", arr)
        }
    }
}

/**
 * Bidirectional Autonomous AI Call Manager (Inbound & Outbound) + Pre-Call Geo-Location Engine.
 *
 * Outbound Lifecycle:
 *   PRE_RESOLVE_REGION -> DIALING -> RINGING (35s auto-dismiss timeout) -> AI_CONVERSATION_ACTIVE -> FINALIZED_UNBRIEFED
 *
 * Inbound Lifecycle:
 *   INCOMING_RINGING -> PRE_RESOLVE_REGION -> RINGING_COUNTDOWN (or one-tap "Let JARVIS Handle") -> PRE_ANSWER_SILENT_RECORDING -> AI_CONVERSATION_ACTIVE -> FINALIZED_UNBRIEFED
 */
class JarvisCallManager private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val silentRecorder = SilentCallRecorder(appContext)
    private val intelligencePipeline = CallerIntelligencePipeline.getInstance(appContext)
    private val database = JarvisAutonomousDatabase.getInstance(appContext)

    private var ringCountdownJob: Job? = null
    private var outboundRingTimeoutJob: Job? = null
    private var conversationSessionJob: Job? = null

    private val autoAnsweredOrDialedByJarvis = AtomicBoolean(false)
    private val takenOverByUserFlag = AtomicBoolean(false)
    private val conversationLoopStartedFlag = AtomicBoolean(false)
    private val sessionFinalizedFlag = AtomicBoolean(false)
    private val transcriptList = CopyOnWriteArrayList<CallTranscriptTurn>()

    private val _runtimeState = MutableStateFlow(AutonomousCallRuntimeState())
    val runtimeState: StateFlow<AutonomousCallRuntimeState> = _runtimeState.asStateFlow()

    fun isCallTakenOverByUser(): Boolean = takenOverByUserFlag.get()

    /**
     * Called by JarvisCallScreeningService or startOutboundAiCall BEFORE the call reaches STATE_ACTIVE.
     */
    fun onPreCallRegionResolved(
        phoneNumber: String,
        direction: String,
        resolution: PreCallRegionResolution
    ) {
        intelligencePipeline.preWarmLanguageProfile(resolution.languageCode)
        _runtimeState.value = _runtimeState.value.copy(
            direction = direction,
            phoneNumber = resolution.normalizedNumber.ifEmpty { phoneNumber },
            telecomCircle = resolution.telecomCircle,
            preSetLanguage = resolution.languageCode,
            preSetLanguageLabel = resolution.languageLabel,
            detectedLanguage = resolution.languageCode,
            detectedLanguageLabel = resolution.languageLabel,
            resolutionSource = resolution.resolutionSource
        )
    }

    /**
     * Launches an Autonomous Outbound AI Call ("Call [Contact] and talk about [Goal]").
     * 1. Parses command & resolves contact phone number + optimal SIM slot (last-used or default voice SIM).
     * 2. Executes PreCallGeoLanguageResolver strictly BEFORE dialing.
     * 3. Places call via TelecomManager.placeCall / ACTION_CALL and starts a 35s ring timeout guard.
     * 4. Waits silently during DIALING / RINGING and starts speaking immediately upon STATE_ACTIVE.
     */
    @SuppressLint("MissingPermission")
    fun startOutboundAiCall(
        rawCommand: String? = "",
        explicitTarget: String? = null,
        explicitPhoneNumber: String? = null,
        explicitGoal: String? = null,
        explicitLanguageOverride: String? = null
    ): AutonomousCallRuntimeState {
        val parsed = OutboundCallCommandParser.parseAndResolveOutboundCommand(
            context = appContext,
            rawCommand = rawCommand ?: "",
            explicitTarget = explicitTarget,
            explicitGoal = explicitGoal,
            explicitLang = explicitLanguageOverride
        )

        val targetNumber = explicitPhoneNumber?.trim()?.ifEmpty { parsed.resolvedPhoneNumber }
            ?: parsed.resolvedPhoneNumber
        if (targetNumber.isEmpty()) {
            return _runtimeState.value
        }

        val contactName = parsed.resolvedContactName.ifEmpty { targetNumber }
        val goal = parsed.conversationGoal

        // Step 1: Pre-resolve geographic telecom circle & language BEFORE dialing
        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = targetNumber,
            explicitLanguageOverride = parsed.explicitLanguageOverride
        )
        intelligencePipeline.preWarmLanguageProfile(geo.languageCode)

        // Step 2: Select optimal SIM slot (contact's last-used SIM or system default voice SIM)
        val simSlot = if (geo.preferredSimSlot in 1..2) {
            geo.preferredSimSlot
        } else {
            resolveActiveSimSlot()
        }

        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        conversationSessionJob?.cancel()
        transcriptList.clear()
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        autoAnsweredOrDialedByJarvis.set(true)
        isCallRingingOrActiveFlag.set(true)

        _runtimeState.value = AutonomousCallRuntimeState(
            direction = "OUTBOUND",
            stage = AutonomousCallLifecycleStage.PRE_RESOLVE_REGION,
            aiActivityState = "RESOLVING_REGION",
            callerName = contactName,
            phoneNumber = geo.normalizedNumber.ifEmpty { targetNumber },
            conversationGoal = goal,
            telecomCircle = geo.telecomCircle,
            preSetLanguage = geo.languageCode,
            preSetLanguageLabel = geo.languageLabel,
            detectedLanguage = geo.languageCode,
            detectedLanguageLabel = geo.languageLabel,
            resolutionSource = geo.resolutionSource,
            simSlot = simSlot,
            callStartedAtMs = System.currentTimeMillis()
        )

        // Start pre-answer silent recorder before dialing so the entire outbound conversation is captured
        val recStarted = silentRecorder.startPreAnswerRecording(targetNumber)
        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.DIALING,
            aiActivityState = "DIALING",
            isSilentRecordingActive = recStarted
        )

        placeNativeOutboundCall(geo.normalizedNumber.ifEmpty { targetNumber }, simSlot)

        // 35-second outbound ring timeout watchdog (auto-dismiss & log missed call if unanswered)
        outboundRingTimeoutJob = scope.launch {
            for (remaining in OUTBOUND_RING_TIMEOUT_SECONDS downTo 1) {
                if (conversationLoopStartedFlag.get() || !isCallRingingOrActiveFlag.get()) {
                    return@launch
                }
                _runtimeState.value = _runtimeState.value.copy(
                    countdownRemainingSec = remaining
                )
                delay(1_000L)
            }
            if (!conversationLoopStartedFlag.get() && isCallRingingOrActiveFlag.get()) {
                disconnectCallProgrammatically()
                finalizeAutonomousCallSession(callOutcome = "NO_ANSWER_35S")
            }
        }

        return _runtimeState.value
    }

    /**
     * One-tap "Let JARVIS Handle" manual assist action for live incoming calls.
     * Immediately cancels any remaining ring countdown, starts pre-answer silent recording,
     * answers the call, and begins speaking in the pre-resolved regional language.
     */
    fun letJarvisHandleActiveIncomingCall(): AutonomousCallRuntimeState {
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        val cur = _runtimeState.value
        val caller = cur.callerName.ifEmpty { "Incoming Caller" }
        val number = cur.phoneNumber.ifEmpty { "Unknown Number" }

        isCallRingingOrActiveFlag.set(true)
        scope.launch {
            executePreAnswerSilentRecordAndPickup(
                callerName = caller,
                phoneNumber = number,
                simSlot = cur.simSlot
            )
        }
        return _runtimeState.value
    }

    /**
     * Instant Human Takeover ("Take Over Call" button in Live Call HUD):
     * Immediately silences JARVIS AI TTS/STT, restores standard phone earpiece/mic audio routing,
     * and hands live conversation control back to the user.
     */
    fun takeOverActiveCall(): AutonomousCallRuntimeState {
        takenOverByUserFlag.set(true)
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.stopActiveCallSpeech()

        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_IN_CALL
            }
        } catch (_: Exception) {
        }

        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
            aiActivityState = "USER_CONTROL",
            isTakenOverByUser = true
        )
        return _runtimeState.value
    }

    /**
     * Immediately disconnects the active or ringing call and releases all audio focus.
     */
    fun endActiveCall(): AutonomousCallRuntimeState {
        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        conversationSessionJob?.cancel()
        intelligencePipeline.stopActiveCallSpeech()
        disconnectCallProgrammatically()
        isCallRingingOrActiveFlag.set(false)
        scope.launch {
            finalizeAutonomousCallSession(callOutcome = "COMPLETED")
        }
        return _runtimeState.value
    }

    /**
     * Triggered by JarvisInCallService when exact Telecom Call state changes.
     */
    fun onInCallServiceStateChanged(telecomCallState: Int, handleNumber: String, disconnectCauseCode: Int) {
        when (telecomCallState) {
            Call.STATE_DIALING, Call.STATE_CONNECTING -> {
                isCallRingingOrActiveFlag.set(true)
                _runtimeState.value = _runtimeState.value.copy(
                    stage = AutonomousCallLifecycleStage.DIALING,
                    aiActivityState = "DIALING"
                )
            }
            Call.STATE_RINGING -> {
                isCallRingingOrActiveFlag.set(true)
                if (_runtimeState.value.direction == "OUTBOUND") {
                    _runtimeState.value = _runtimeState.value.copy(
                        stage = AutonomousCallLifecycleStage.RINGING,
                        aiActivityState = "DIALING"
                    )
                }
            }
            Call.STATE_ACTIVE -> {
                // STRICT SPEAKING TRIGGER: The call has connected (STATE_ACTIVE)!
                outboundRingTimeoutJob?.cancel()
                outboundRingTimeoutJob = null
                if (autoAnsweredOrDialedByJarvis.get() &&
                    !takenOverByUserFlag.get() &&
                    !conversationLoopStartedFlag.getAndSet(true)
                ) {
                    startActiveBidirectionalConversationLoop()
                }
            }
            Call.STATE_DISCONNECTED -> {
                isCallRingingOrActiveFlag.set(false)
                val outcome = when (disconnectCauseCode) {
                    DisconnectCause.BUSY -> "BUSY"
                    DisconnectCause.REJECTED -> "REJECTED"
                    DisconnectCause.MISSED -> "NO_ANSWER_35S"
                    else -> "COMPLETED"
                }
                handleCallEndedOrMissed(outcome)
            }
        }
    }

    fun onCallStateChanged(telephonyState: Int, incomingNumberRaw: String?) {
        when (telephonyState) {
            TelephonyManager.CALL_STATE_RINGING -> {
                isCallRingingOrActiveFlag.set(true)
                handleIncomingRinging(incomingNumberRaw)
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                isCallRingingOrActiveFlag.set(true)
                if (_runtimeState.value.direction == "OUTBOUND" && autoAnsweredOrDialedByJarvis.get()) {
                    // If InCallService is not default dialer, OFFHOOK after outbound dial starts active loop
                    if (!JarvisInCallService.isCallCurrentlyStateActive() &&
                        !conversationLoopStartedFlag.getAndSet(true)
                    ) {
                        scope.launch {
                            delay(1_200L)
                            startActiveBidirectionalConversationLoop()
                        }
                    }
                } else if (!autoAnsweredOrDialedByJarvis.get()) {
                    // User manually answered incoming call before countdown expired
                    ringCountdownJob?.cancel()
                    ringCountdownJob = null
                    _runtimeState.value = _runtimeState.value.copy(
                        stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
                        aiActivityState = "USER_CONTROL",
                        isTakenOverByUser = true,
                        countdownRemainingSec = 0
                    )
                }
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                isCallRingingOrActiveFlag.set(false)
                handleCallEndedOrMissed("COMPLETED")
            }
        }
    }

    private fun handleIncomingRinging(incomingNumberRaw: String?) {
        val currentSnap = _runtimeState.value
        val activeRingJob = ringCountdownJob
        val incomingTrimmed = incomingNumberRaw?.trim() ?: ""

        // Guard against duplicate CALL_STATE_RINGING broadcasts on Dual-SIM / VoLTE devices:
        // If we are already in INCOMING_RINGING or RINGING_COUNTDOWN, enrich the caller number/geo without resetting the countdown!
        if ((currentSnap.stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN ||
                currentSnap.stage == AutonomousCallLifecycleStage.INCOMING_RINGING) &&
            activeRingJob != null && activeRingJob.isActive
        ) {
            if (incomingTrimmed.isNotEmpty() &&
                (currentSnap.phoneNumber.isEmpty() || currentSnap.phoneNumber == "Unknown Number")
            ) {
                val resolvedName = resolveContactDisplayName(incomingTrimmed)
                val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
                    context = appContext,
                    phoneNumberRaw = incomingTrimmed,
                    explicitLanguageOverride = null
                )
                intelligencePipeline.preWarmLanguageProfile(geo.languageCode)
                _runtimeState.value = currentSnap.copy(
                    callerName = resolvedName,
                    phoneNumber = geo.normalizedNumber.ifEmpty { incomingTrimmed },
                    telecomCircle = geo.telecomCircle,
                    preSetLanguage = geo.languageCode,
                    preSetLanguageLabel = geo.languageLabel,
                    detectedLanguage = geo.languageCode,
                    detectedLanguageLabel = geo.languageLabel,
                    resolutionSource = geo.resolutionSource
                )
            }
            return
        }

        val cfg = configRepo.currentConfig
        ringCountdownJob?.cancel()
        autoAnsweredOrDialedByJarvis.set(false)
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        transcriptList.clear()

        val cleanNumber = incomingTrimmed.ifEmpty {
            currentSnap.phoneNumber.ifEmpty { "Unknown Number" }
        }
        val resolvedName = resolveContactDisplayName(cleanNumber)
        val simSlot = resolveActiveSimSlot()

        // Immediately run Pre-Call Geo-Location & Telecom Circle Resolver on RINGING
        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = cleanNumber,
            explicitLanguageOverride = null
        )
        intelligencePipeline.preWarmLanguageProfile(geo.languageCode)

        val delaySeconds = cfg.pickupDelaySeconds.coerceIn(5, 25)
        _runtimeState.value = AutonomousCallRuntimeState(
            direction = "INBOUND",
            stage = if (cfg.effectiveCallAssistantActive) {
                AutonomousCallLifecycleStage.RINGING_COUNTDOWN
            } else {
                AutonomousCallLifecycleStage.INCOMING_RINGING
            },
            aiActivityState = "RESOLVING_REGION",
            callerName = resolvedName,
            phoneNumber = geo.normalizedNumber.ifEmpty { cleanNumber },
            telecomCircle = geo.telecomCircle,
            preSetLanguage = geo.languageCode,
            preSetLanguageLabel = geo.languageLabel,
            detectedLanguage = geo.languageCode,
            detectedLanguageLabel = geo.languageLabel,
            resolutionSource = geo.resolutionSource,
            countdownRemainingSec = delaySeconds,
            simSlot = simSlot,
            callStartedAtMs = System.currentTimeMillis()
        )

        if (!cfg.effectiveCallAssistantActive) {
            // Manual Assist Mode: user can tap "Let JARVIS Handle" in the HUD
            return
        }

        ringCountdownJob = scope.launch {
            for (remaining in delaySeconds downTo 1) {
                _runtimeState.value = _runtimeState.value.copy(
                    stage = AutonomousCallLifecycleStage.RINGING_COUNTDOWN,
                    countdownRemainingSec = remaining
                )
                delay(1_000L)
            }
            val latest = _runtimeState.value
            executePreAnswerSilentRecordAndPickup(
                latest.callerName.ifEmpty { resolvedName },
                latest.phoneNumber.ifEmpty { geo.normalizedNumber.ifEmpty { cleanNumber } },
                latest.simSlot
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun executePreAnswerSilentRecordAndPickup(
        callerName: String,
        phoneNumber: String,
        simSlot: Int
    ) {
        if (!isCallRingingOrActiveFlag.get()) {
            return
        }

        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING,
            countdownRemainingSec = 0
        )
        val recorderStarted = silentRecorder.startPreAnswerRecording(phoneNumber)
        _runtimeState.value = _runtimeState.value.copy(
            isSilentRecordingActive = recorderStarted
        )

        delay(450L)

        autoAnsweredOrDialedByJarvis.set(true)
        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.AUTO_ANSWERING
        )
        acceptIncomingCallProgrammatically()

        if (!conversationLoopStartedFlag.getAndSet(true)) {
            startActiveBidirectionalConversationLoop()
        }
    }

    private fun startActiveBidirectionalConversationLoop() {
        val cfg = configRepo.currentConfig
        val cur = _runtimeState.value

        _runtimeState.value = cur.copy(
            stage = AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE,
            aiActivityState = "SPEAKING",
            countdownRemainingSec = 0
        )

        conversationSessionJob?.cancel()
        conversationSessionJob = scope.launch {
            intelligencePipeline.runBidirectionalConversationLoop(
                config = cfg,
                direction = cur.direction,
                callerName = cur.callerName.ifEmpty { "Caller" },
                phoneNumber = cur.phoneNumber,
                telecomCircle = cur.telecomCircle,
                preResolvedLanguage = cur.preSetLanguage,
                conversationGoal = cur.conversationGoal,
                simSlot = cur.simSlot,
                onActivityUpdate = { aiActivity, activeLang, switched, emotion, bargeInInc, newTurn ->
                    if (newTurn != null) {
                        transcriptList.add(newTurn)
                    }
                    val currentSnap = _runtimeState.value
                    _runtimeState.value = currentSnap.copy(
                        aiActivityState = if (bargeInInc) "BARGE_IN_DETECTED" else aiActivity,
                        detectedLanguage = activeLang,
                        detectedLanguageLabel = PreCallGeoLanguageResolver.languageLabelForCode(activeLang),
                        languageSwitchedMidCall = currentSnap.languageSwitchedMidCall || switched,
                        detectedEmotion = emotion,
                        bargeInCount = currentSnap.bargeInCount + (if (bargeInInc) 1 else 0),
                        lastSpokenAssistantLine = if (newTurn?.speaker == "JARVIS") newTurn.text else currentSnap.lastSpokenAssistantLine,
                        lastCallerUtterance = if (newTurn?.speaker == "CALLER") newTurn.text else currentSnap.lastCallerUtterance,
                        transcriptTurns = ArrayList(transcriptList)
                    )
                },
                onConversationReadyToClose = { finalLang, switched, finalEmotion, closingLine ->
                    _runtimeState.value = _runtimeState.value.copy(
                        stage = AutonomousCallLifecycleStage.POLITE_WRAP_UP,
                        aiActivityState = "SPEAKING",
                        detectedLanguage = finalLang,
                        detectedLanguageLabel = PreCallGeoLanguageResolver.languageLabelForCode(finalLang),
                        languageSwitchedMidCall = _runtimeState.value.languageSwitchedMidCall || switched,
                        detectedEmotion = finalEmotion,
                        lastSpokenAssistantLine = closingLine,
                        transcriptTurns = ArrayList(transcriptList)
                    )
                    disconnectCallProgrammatically()
                    finalizeAutonomousCallSession(callOutcome = "COMPLETED")
                }
            )
        }
    }

    private fun handleCallEndedOrMissed(callOutcome: String = "COMPLETED") {
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.stopActiveCallSpeech()

        if (autoAnsweredOrDialedByJarvis.getAndSet(false) || silentRecorder.isCurrentlyRecording()) {
            scope.launch {
                finalizeAutonomousCallSession(callOutcome = callOutcome)
            }
        } else if (!sessionFinalizedFlag.get()) {
            _runtimeState.value = AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE)
        }
    }

    private suspend fun finalizeAutonomousCallSession(callOutcome: String) {
        if (sessionFinalizedFlag.getAndSet(true)) {
            return
        }

        val current = _runtimeState.value
        val cfg = configRepo.currentConfig
        val recResult = silentRecorder.stopAndFinalizeRecording()

        val structuredBrief = intelligencePipeline.generatePostCallStructuredBriefing(
            config = cfg,
            direction = current.direction,
            callerName = current.callerName.ifEmpty { current.phoneNumber },
            phoneNumber = current.phoneNumber,
            telecomCircle = current.telecomCircle,
            languageUsed = current.detectedLanguage,
            conversationGoal = current.conversationGoal,
            transcriptTurns = ArrayList(transcriptList),
            callOutcome = callOutcome
        )

        val actionsJson = JSONArray(structuredBrief.actionItems).toString()
        val entity = CallRecordingEntity(
            id = 0L,
            direction = current.direction,
            callerName = current.callerName.ifEmpty { current.phoneNumber },
            phoneNumber = current.phoneNumber,
            filePath = recResult.filePath,
            timestampMs = System.currentTimeMillis(),
            durationSeconds = recResult.durationSeconds.coerceAtLeast(1),
            telecomCircle = current.telecomCircle,
            preResolvedLanguage = current.preSetLanguage,
            detectedLanguage = current.detectedLanguage,
            detectedEmotion = current.detectedEmotion.name,
            simSlot = current.simSlot,
            recordingMode = recResult.recordingMode,
            conversationGoal = current.conversationGoal,
            summaryText = structuredBrief.summaryText,
            actionItemsJson = actionsJson,
            callOutcome = callOutcome,
            isBriefed = false
        )
        database.insertCallRecording(entity)
        PostCallBriefingManager.getInstance(appContext).refreshUnbriefedQueue()

        _runtimeState.value = current.copy(
            stage = AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED,
            aiActivityState = "IDLE",
            isSilentRecordingActive = false,
            lastRecordingPath = recResult.filePath,
            summaryText = structuredBrief.summaryText,
            actionItems = structuredBrief.actionItems
        )
    }

    @SuppressLint("MissingPermission")
    private fun placeNativeOutboundCall(phoneNumber: String, simSlot: Int = 1): Boolean {
        val uri = Uri.fromParts("tel", phoneNumber, null)
        return try {
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null) {
                val extras = Bundle()
                try {
                    val accounts = telecom.callCapablePhoneAccounts
                    if (!accounts.isNullOrEmpty()) {
                        val targetIndex = (simSlot - 1).coerceIn(0, accounts.size - 1)
                        extras.putParcelable(
                            TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE,
                            accounts[targetIndex]
                        )
                    }
                } catch (_: Exception) {
                }
                telecom.placeCall(uri, extras)
                true
            } else {
                val intent = Intent(Intent.ACTION_CALL, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                true
            }
        } catch (_: Exception) {
            try {
                val intent = Intent(Intent.ACTION_CALL, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptIncomingCallProgrammatically(): Boolean {
        try {
            if (JarvisInCallService.acceptActiveRingingCall()) {
                return true
            }
        } catch (_: Exception) {
        }
        return try {
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                telecom.acceptRingingCall()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun disconnectCallProgrammatically(): Boolean {
        try {
            if (JarvisInCallService.disconnectActiveCall()) {
                return true
            }
        } catch (_: Exception) {
        }
        return try {
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                telecom.endCall()
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveContactDisplayName(phoneNumber: String): String {
        if (phoneNumber.isBlank() || phoneNumber.equals("Unknown Number", ignoreCase = true)) {
            return "Unknown Caller"
        }
        var cursor: Cursor? = null
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber)
            )
            cursor = appContext.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )
            if (cursor != null && cursor.moveToFirst()) {
                cursor.getString(0)?.trim()?.ifEmpty { phoneNumber } ?: phoneNumber
            } else {
                phoneNumber
            }
        } catch (_: Exception) {
            phoneNumber
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun resolveActiveSimSlot(): Int {
        return try {
            val defaultVoiceSubId = SubscriptionManager.getDefaultVoiceSubscriptionId()
            if (defaultVoiceSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                val slotIndex = SubscriptionManager.getSlotIndex(defaultVoiceSubId)
                if (slotIndex >= 0) slotIndex + 1 else 1
            } else {
                1
            }
        } catch (_: Exception) {
            1
        }
    }

    companion object {
        private const val OUTBOUND_RING_TIMEOUT_SECONDS = 35
        private val isCallRingingOrActiveFlag = AtomicBoolean(false)

        @Volatile
        private var INSTANCE: JarvisCallManager? = null

        @JvmStatic
        fun getInstance(context: Context): JarvisCallManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisCallManager(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }

        @JvmStatic
        fun isCallActiveOrRingingStatic(): Boolean {
            return isCallRingingOrActiveFlag.get() || JarvisInCallService.hasActiveOrRingingCall()
        }
    }
}
