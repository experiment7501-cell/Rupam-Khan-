package com.jarvis.assistant.autopilot

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.calling.bridge.CallSessionCoordinator
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.JarvisSettingsStore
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
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class AutonomousCallLifecycleStage(val wireName: String) {
    IDLE("IDLE"),
    DISAMBIGUATING("DISAMBIGUATING"),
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
    val callId: String = "",
    val direction: String = "INBOUND", // "INBOUND" | "OUTBOUND"
    val stage: AutonomousCallLifecycleStage = AutonomousCallLifecycleStage.IDLE,
    val aiActivityState: String = "IDLE", // "IDLE" | "RESOLVING_REGION" | "DIALING" | "WAITING_FOR_ANSWER" | "SPEAKING" | "LISTENING" | "BARGE_IN_DETECTED" | "USER_CONTROL"
    val callerName: String = "",
    val phoneNumber: String = "",
    val conversationGoal: String = "",
    val explicitLanguageOverride: String = "",
    val disambiguationQuery: String = "",
    val disambiguationCandidates: List<OutboundContactCandidate> = emptyList(),
    val telecomCircle: String = "India",
    val preSetLanguage: String = "hi-IN",
    val preSetLanguageLabel: String = "Hinglish",
    val detectedLanguage: String = "hi-IN",
    val detectedLanguageLabel: String = "Hinglish",
    val languageSwitchedMidCall: Boolean = false,
    val resolutionSource: String = "TELECOM_CIRCLE_GEO",
    val countdownRemainingSec: Int = 0,
    val detectedEmotion: CallerEmotionCategory = CallerEmotionCategory.CASUAL_FRIENDLY,
    val simSlot: Int = 1,
    val isSilentRecordingActive: Boolean = false,
    val isTakenOverByUser: Boolean = false,
    val speakerphoneActive: Boolean = false,
    val voiceDiagnosticMessage: String = "",
    val bargeInCount: Int = 0,
    val callStartedAtMs: Long = 0L,
    val lastSpokenAssistantLine: String = "",
    val lastCallerUtterance: String = "",
    val lastRecordingPath: String = "",
    val transcriptTurns: List<CallTranscriptTurn> = emptyList()
) {
    fun toJsonObject(): JSONObject {
        val canonicalStage = if (stage == AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER) {
            "USER_TAKEN_OVER"
        } else {
            stage.wireName
        }
        return JSONObject().apply {
            put("callId", callId)
            put("direction", direction)
            put("stage", canonicalStage)
            put("aiActivityState", aiActivityState)
            put("aiVoiceState", aiActivityState)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("conversationGoal", conversationGoal)
            if (explicitLanguageOverride.isNotEmpty()) {
                put("explicitLanguageOverride", explicitLanguageOverride)
            }
            if (disambiguationQuery.isNotEmpty()) {
                put("disambiguationQuery", disambiguationQuery)
            }
            if (disambiguationCandidates.isNotEmpty()) {
                val candArr = JSONArray()
                disambiguationCandidates.forEach { candArr.put(it.toJsonObject()) }
                put("disambiguationCandidates", candArr)
            }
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
            put("speakerphoneActive", speakerphoneActive)
            put("voiceDiagnosticMessage", voiceDiagnosticMessage)
            put("bargeInCount", bargeInCount)
            put("callStartedAtMs", callStartedAtMs)
            put("lastSpokenAssistantLine", lastSpokenAssistantLine)
            put("lastCallerUtterance", lastCallerUtterance)
            put("lastRecordingPath", lastRecordingPath)
            val arr = JSONArray()
            transcriptTurns.forEach { arr.put(it.toJsonObject()) }
            put("transcriptTurns", arr)
            put("transcript", arr)
        }
    }
}

/**
 * Two-Way JARVIS Phone Bridge Autonomous Call Manager (Incoming & Outgoing).
 *
 * Connected strictly to the standalone companion dialer app `JARVIS Phone` (`com.rupam.jarvis.phone`)
 * via AIDL (`IJarvisPhoneBridge` & `IJarvisPhoneCallback`) + BroadcastReceiver fallback.
 *
 * Key Guarantees:
 * 1. Zero internal ROLE_DIALER / InCallService / Accessibility call-click hacks.
 * 2. Smart AI Call Failsafe (`isAiReadyForCall`): Only auto-answers when Autonomous Call Mode is ON,
 *    network is online, Gemini API key/auth is valid, no HTTP 429 cooldown is active, and the caller
 *    passes the configured filter (`all`, `unknown_only`, `contacts_only`, `vip_exclude`).
 * 3. Instant `<150ms` manual takeover (`onBridgeUserManualTakeover`) and live mid-call AI handover
 *    (`onBridgeAiHandoverRequested`) with `AudioManager.MODE_IN_COMMUNICATION` and speakerphone routing.
 * 4. Zero AI text call summaries—saves full audio recordings directly into the Call Recordings Audio Vault.
 */
class JarvisCallManager private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val silentRecorder = SilentCallRecorder(appContext)
    private val intelligencePipeline = CallerIntelligencePipeline.getInstance(appContext)
    private val database = JarvisAutonomousDatabase.getInstance(appContext)
    private val sessionCoordinator by lazy { CallSessionCoordinator.getInstance(appContext) }

    private var ringCountdownJob: Job? = null
    private var outboundRingTimeoutJob: Job? = null
    private var conversationSessionJob: Job? = null

    private val autoAnsweredOrDialedByJarvis = AtomicBoolean(false)
    private val takenOverByUserFlag = AtomicBoolean(false)
    private val conversationLoopStartedFlag = AtomicBoolean(false)
    private val sessionFinalizedFlag = AtomicBoolean(false)
    private val transcriptList = CopyOnWriteArrayList<CallTranscriptTurn>()

    @Volatile
    private var activeBridgeCallId: String = ""

    @Volatile
    private var callWakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var outboundDialStartedAtMs: Long = 0L

    @Volatile
    private var lastOutboundLaunchKey: String = ""

    @Volatile
    private var activeCallStartedAtMs: Long = 0L

    @Volatile
    private var autoAnswerInitiatedAtMs: Long = 0L

    @Volatile
    private var savedRecordingBeforeTakeover: SilentRecordingSessionResult? = null

    @Volatile
    private var runtimeStateListener: ((AutonomousCallRuntimeState, Boolean) -> Unit)? = null

    private val _runtimeState = MutableStateFlow(AutonomousCallRuntimeState())
    val runtimeState: StateFlow<AutonomousCallRuntimeState> = _runtimeState.asStateFlow()

    fun setRuntimeStateListener(listener: ((AutonomousCallRuntimeState, Boolean) -> Unit)?) {
        runtimeStateListener = listener
    }

    private fun emitRuntimeState(next: AutonomousCallRuntimeState, callEnded: Boolean = false) {
        _runtimeState.value = next
        try {
            runtimeStateListener?.invoke(next, callEnded)
        } catch (_: Exception) {
        }
    }

    private fun acquireCallWakeLock() {
        try {
            if (callWakeLock == null) {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    callWakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "JarvisOS::AutonomousCallWakeLock"
                    ).apply {
                        setReferenceCounted(false)
                    }
                }
            }
            if (callWakeLock?.isHeld == false) {
                callWakeLock?.acquire(20 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseCallWakeLock() {
        try {
            if (callWakeLock?.isHeld == true) {
                callWakeLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    fun isCallTakenOverByUser(): Boolean = takenOverByUserFlag.get()

    fun onPreCallRegionResolved(
        phoneNumber: String,
        direction: String,
        resolution: PreCallRegionResolution
    ) {
        intelligencePipeline.preWarmLanguageProfile(resolution.languageCode)
        emitRuntimeState(
            _runtimeState.value.copy(
                direction = direction,
                phoneNumber = resolution.normalizedNumber.ifEmpty { phoneNumber },
                telecomCircle = resolution.telecomCircle,
                preSetLanguage = resolution.languageCode,
                preSetLanguageLabel = resolution.languageLabel,
                detectedLanguage = resolution.languageCode,
                detectedLanguageLabel = resolution.languageLabel,
                resolutionSource = resolution.resolutionSource
            )
        )
    }

    /**
     * Evaluates whether an incoming caller matches the user's configured Autonomous Call Filter Rule:
     * - "all": Auto-answer all incoming calls
     * - "unknown_only": Auto-answer only numbers not saved in Android Contacts
     * - "contacts_only": Auto-answer only saved Android Contacts
     * - "vip_exclude": Auto-answer all calls EXCEPT numbers/names in the VIP Exclude list
     */
    fun shouldAutoAnswerIncomingCall(
        phoneNumber: String,
        contactName: String,
        cfg: UserPersonalizationConfig = configRepo.currentConfig
    ): Boolean {
        val knownContact = isKnownSavedContact(phoneNumber, contactName)
        return evaluateAutoAnswerFilterRule(
            filterModeRaw = cfg.callFilterMode,
            phoneNumber = phoneNumber,
            contactName = contactName,
            isKnownSavedContact = knownContact,
            vipExcludedList = cfg.vipExcludedNumbers
        )
    }

    private fun isKnownSavedContact(phoneNumber: String, contactName: String): Boolean {
        val cleanName = contactName.trim()
        val cleanNum = phoneNumber.trim()
        if (cleanName.isNotEmpty() &&
            !cleanName.equals("Unknown Caller", ignoreCase = true) &&
            !cleanName.equals("Incoming Caller", ignoreCase = true) &&
            !cleanName.equals(cleanNum, ignoreCase = true) &&
            cleanName.replace(Regex("[^0-9+]"), "") != cleanNum.replace(Regex("[^0-9+]"), "")
        ) {
            return true
        }
        val lookedUp = resolveContactDisplayName(cleanNum)
        return lookedUp.isNotEmpty() &&
            !lookedUp.equals("Unknown Caller", ignoreCase = true) &&
            !lookedUp.equals(cleanNum, ignoreCase = true)
    }

    private fun isVipExcludedCaller(
        phoneNumber: String,
        contactName: String,
        vipList: Collection<String>
    ): Boolean {
        return isCallerInVipExcludeList(phoneNumber, contactName, vipList)
    }

    /**
     * AIDL Callback #1: Invoked by `JarvisPhoneBridgeClient` when `JARVIS Phone` reports an incoming call.
     */
    fun onBridgeIncomingCall(
        callId: String,
        phoneNumber: String,
        contactName: String,
        simSlot: Int
    ) {
        val cleanCallId = callId.trim().ifEmpty { "call_${System.currentTimeMillis()}" }
        activeBridgeCallId = cleanCallId
        isCallRingingOrActiveFlag.set(true)

        val cleanNumber = phoneNumber.trim().ifEmpty { "Unknown Number" }
        val resolvedName = contactName.trim().ifEmpty {
            resolveContactDisplayName(cleanNumber)
        }
        val normalizedSimSlot = when (simSlot) {
            0 -> 1
            1 -> 2
            in 1..2 -> simSlot
            else -> resolveActiveSimSlot()
        }

        val cfg = configRepo.currentConfig
        intelligencePipeline.resetAbortState()
        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        conversationSessionJob?.cancel()
        autoAnsweredOrDialedByJarvis.set(false)
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        autoAnswerInitiatedAtMs = 0L
        savedRecordingBeforeTakeover = null
        transcriptList.clear()
        activeCallStartedAtMs = System.currentTimeMillis()

        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = cleanNumber,
            explicitLanguageOverride = null
        )
        intelligencePipeline.preWarmLanguageProfile(geo.languageCode)

        val effectiveMode = if (cfg.callingMode != CallingMode.FULL_AI_ASSISTANT ||
            JarvisSettingsStore.getInstance(appContext).current.callingMode != CallingMode.FULL_AI_ASSISTANT
        ) {
            CallingMode.SMART_DIAL_AND_ANNOUNCE
        } else {
            CallingMode.FULL_AI_ASSISTANT
        }

        val normalizedNumber = geo.normalizedNumber.ifEmpty { cleanNumber }
        sessionCoordinator.onIncomingRinging(
            callId = cleanCallId,
            phoneNumber = normalizedNumber,
            callerName = resolvedName,
            simSlot = normalizedSimSlot,
            languageCode = geo.languageCode,
            telecomCircle = geo.telecomCircle
        )

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        val readiness = bridgeClient.getAiReadinessBreakdownJson()
        val aiReady = readiness.optBoolean("isAiReady", false)
        val filterAllowed = shouldAutoAnswerIncomingCall(cleanNumber, resolvedName, cfg)
        val shouldAutoAnswer = (effectiveMode == CallingMode.FULL_AI_ASSISTANT) && aiReady && filterAllowed
        val delaySeconds = cfg.pickupDelaySeconds.coerceIn(3, 15)

        val statusDiagnostic = when {
            effectiveMode == CallingMode.SMART_DIAL_AND_ANNOUNCE ->
                "Smart Dial & Announce active — caller announced aloud; answer directly on phone."
            !cfg.effectiveCallAssistantActive -> ""
            !aiReady -> "AI Auto-Answer paused (${readiness.optString("reason", "not ready")}) — ringing normally."
            !filterAllowed -> "Caller filtered by '${cfg.callFilterMode}' rule — ringing normally."
            else -> ""
        }

        emitRuntimeState(
            AutonomousCallRuntimeState(
                callId = cleanCallId,
                direction = "INBOUND",
                stage = if (shouldAutoAnswer) {
                    AutonomousCallLifecycleStage.RINGING_COUNTDOWN
                } else {
                    AutonomousCallLifecycleStage.INCOMING_RINGING
                },
                aiActivityState = if (shouldAutoAnswer) "RESOLVING_REGION" else "WAITING_FOR_ANSWER",
                callerName = resolvedName,
                phoneNumber = normalizedNumber,
                telecomCircle = geo.telecomCircle,
                preSetLanguage = geo.languageCode,
                preSetLanguageLabel = geo.languageLabel,
                detectedLanguage = geo.languageCode,
                detectedLanguageLabel = geo.languageLabel,
                resolutionSource = geo.resolutionSource,
                countdownRemainingSec = if (shouldAutoAnswer) delaySeconds else 0,
                simSlot = normalizedSimSlot,
                voiceDiagnosticMessage = statusDiagnostic,
                callStartedAtMs = activeCallStartedAtMs
            )
        )

        // STATE_RINGING non-interference: zero WakeLock/mic/focus while ringing.
        if (!shouldAutoAnswer) {
            return
        }

        ringCountdownJob = scope.launch {
            for (remaining in delaySeconds downTo 1) {
                if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                    return@launch
                }
                emitRuntimeState(
                    _runtimeState.value.copy(
                        stage = AutonomousCallLifecycleStage.RINGING_COUNTDOWN,
                        countdownRemainingSec = remaining
                    )
                )
                delay(1_000L)
            }
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            val latest = _runtimeState.value
            executeBridgeAnswerAndStartAiSession(
                callId = activeBridgeCallId.ifEmpty { cleanCallId },
                callerName = latest.callerName.ifEmpty { resolvedName },
                phoneNumber = latest.phoneNumber.ifEmpty { normalizedNumber },
                simSlot = latest.simSlot
            )
        }
    }

    /**
     * AIDL Callback #2: Invoked by `JarvisPhoneBridgeClient` or `JarvisPhoneBroadcastReceiver`
     * when `Jarvis-Dialer` (`com.rupam.jarvis.phone`) reports call state transitions.
     */
    @JvmOverloads
    fun onBridgeCallStateChanged(
        callId: String,
        state: String,
        phoneNumber: String,
        contactName: String,
        isAiHandled: Boolean = false
    ) {
        if (callId.isNotBlank()) {
            activeBridgeCallId = callId.trim()
        }
        val upperState = state.trim().uppercase(Locale.ROOT)
        val cleanPhone = phoneNumber.trim()
        val cleanContact = contactName.trim()

        if (upperState == "ACTIVE_AI_HANDOVER" || upperState == "AI_HANDOVER") {
            onBridgeAiHandoverRequested(activeBridgeCallId, cleanPhone, cleanContact)
            return
        }

        if (upperState == "ACTIVE_HUMAN_TAKEOVER" || upperState == "USER_TAKEOVER" || upperState == "MANUAL_TAKEOVER") {
            onBridgeUserManualTakeover(activeBridgeCallId)
            return
        }

        when {
            upperState.contains("RINGING") || upperState.contains("INCOMING") -> {
                isCallRingingOrActiveFlag.set(true)
                val cur = _runtimeState.value
                if (cur.direction == "OUTBOUND" && !conversationLoopStartedFlag.get()) {
                    emitRuntimeState(
                        cur.copy(
                            callId = activeBridgeCallId,
                            stage = AutonomousCallLifecycleStage.RINGING,
                            aiActivityState = "WAITING_FOR_ANSWER"
                        )
                    )
                } else if (cur.stage == AutonomousCallLifecycleStage.IDLE ||
                    cur.stage == AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED
                ) {
                    onBridgeIncomingCall(activeBridgeCallId, cleanPhone, cleanContact, 1)
                }
            }

            upperState.contains("DIALING") || upperState.contains("CONNECTING") -> {
                isCallRingingOrActiveFlag.set(true)
                val cur = _runtimeState.value
                if (cur.stage != AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE) {
                    val resolvedName = cleanContact.ifEmpty {
                        if (cur.callerName.isNotEmpty()) cur.callerName else resolveContactDisplayName(cleanPhone)
                    }
                    emitRuntimeState(
                        cur.copy(
                            callId = activeBridgeCallId,
                            direction = "OUTBOUND",
                            stage = AutonomousCallLifecycleStage.DIALING,
                            aiActivityState = "WAITING_FOR_ANSWER",
                            callerName = resolvedName,
                            phoneNumber = cur.phoneNumber.ifEmpty { cleanPhone }
                        )
                    )
                }
            }

            upperState.contains("ACTIVE") || upperState.contains("CONNECTED") || upperState.contains("OFFHOOK") -> {
                isCallRingingOrActiveFlag.set(true)
                val cur = _runtimeState.value
                if (cur.direction == "OUTBOUND" && autoAnsweredOrDialedByJarvis.get() && !takenOverByUserFlag.get()) {
                    onTrueOutboundCallConnected("jarvis_phone_bridge_active")
                } else if (isAiHandled && !takenOverByUserFlag.get()) {
                    // Jarvis-Dialer's 5s+800ms failsafe auto-answered the incoming call after isAiReadyForCall() -> true
                    onInboundAiCallConnectedViaDialer(
                        callId = activeBridgeCallId,
                        phoneNumber = cleanPhone.ifEmpty { cur.phoneNumber },
                        contactName = cleanContact.ifEmpty { cur.callerName }
                    )
                } else if (!autoAnsweredOrDialedByJarvis.get() &&
                    cur.stage != AutonomousCallLifecycleStage.AUTO_ANSWERING &&
                    cur.stage != AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING &&
                    cur.stage != AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE &&
                    (autoAnswerInitiatedAtMs == 0L || System.currentTimeMillis() - autoAnswerInitiatedAtMs > 4_000L)
                ) {
                    takenOverByUserFlag.set(true)
                    ringCountdownJob?.cancel()
                    ringCountdownJob = null
                    emitRuntimeState(
                        cur.copy(
                            callId = activeBridgeCallId,
                            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
                            aiActivityState = "USER_CONTROL",
                            isTakenOverByUser = true,
                            countdownRemainingSec = 0
                        )
                    )
                }
            }

            upperState.contains("DISCONNECTED") ||
                upperState.contains("ENDED") ||
                upperState.contains("IDLE") ||
                upperState.contains("BUSY") ||
                upperState.contains("REJECTED") ||
                upperState.contains("MISSED") -> {
                isCallRingingOrActiveFlag.set(false)
                val outcome = when {
                    upperState.contains("BUSY") -> "BUSY"
                    upperState.contains("REJECTED") -> "REJECTED"
                    upperState.contains("MISSED") -> "NO_ANSWER_35S"
                    else -> "COMPLETED"
                }
                if (activeBridgeCallId.isNotEmpty()) {
                    try {
                        JarvisPhoneBridgeClient.getInstance(appContext).stopRecording(activeBridgeCallId)
                    } catch (_: Exception) {
                    }
                }
                handleCallEndedOrMissed(outcome)
            }
        }
    }

    /**
     * Triggered when `Jarvis-Dialer`'s built-in 5s failsafe auto-answers an incoming call
     * (`onCallStateChanged(callId, "ACTIVE", phoneNumber, isAiHandled = true)`).
     * Immediately starts speakerphone routing, recording, and the regional opening conversation loop.
     */
    private fun onInboundAiCallConnectedViaDialer(
        callId: String,
        phoneNumber: String,
        contactName: String
    ) {
        if (takenOverByUserFlag.get()) return
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        autoAnswerInitiatedAtMs = System.currentTimeMillis()
        autoAnsweredOrDialedByJarvis.set(true)

        if (!conversationLoopStartedFlag.compareAndSet(false, true)) {
            return
        }

        scope.launch {
            val cur = _runtimeState.value
            val cleanPhone = phoneNumber.trim().ifEmpty { cur.phoneNumber.ifEmpty { "Unknown Number" } }
            val resolvedName = contactName.trim().ifEmpty {
                cur.callerName.ifEmpty { resolveContactDisplayName(cleanPhone) }
            }
            val effectiveCallId = callId.ifEmpty { cur.callId.ifEmpty { "call_${System.currentTimeMillis()}" } }
            val started = sessionCoordinator.onAiCallActive(
                callId = effectiveCallId,
                phoneNumber = cleanPhone,
                callerName = resolvedName,
                direction = "INBOUND",
                conversationGoal = cur.conversationGoal,
                languageCode = cur.preSetLanguage,
                telecomCircle = cur.telecomCircle,
                simSlot = cur.simSlot
            )

            emitRuntimeState(
                cur.copy(
                    callId = effectiveCallId,
                    stage = if (started) {
                        AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE
                    } else {
                        AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER
                    },
                    aiActivityState = if (started) "SPEAKING" else "USER_CONTROL",
                    callerName = resolvedName,
                    phoneNumber = cleanPhone,
                    countdownRemainingSec = 0,
                    isSilentRecordingActive = started,
                    speakerphoneActive = started,
                    isTakenOverByUser = !started,
                    voiceDiagnosticMessage = ""
                )
            )
        }
    }

    /**
     * AIDL Callback #3: Invoked by `JarvisPhoneBridgeClient` when user taps "Manual Takeover"
     * in `JARVIS Phone` or in JARVIS AI Assistant.
     * MUST immediately mute/stop Gemini Live voice output and release audio focus within <100ms!
     */
    fun onBridgeUserManualTakeover(callId: String) {
        if (callId.isNotBlank()) {
            activeBridgeCallId = callId.trim()
        }
        takeOverActiveCall()
    }

    /**
     * AIDL Callback #4: Invoked by `JarvisPhoneBridgeClient` when user taps "Handover to JARVIS"
     * during an active call inside `JARVIS Phone`.
     * Immediately starts Pure Native Gemini Live voice session on speakerphone with MODE_IN_COMMUNICATION.
     */
    fun onBridgeAiHandoverRequested(
        callId: String,
        phoneNumber: String,
        contactName: String
    ) {
        val cleanCallId = callId.trim().ifEmpty { activeBridgeCallId.ifEmpty { "handover_${System.currentTimeMillis()}" } }
        activeBridgeCallId = cleanCallId
        isCallRingingOrActiveFlag.set(true)
        takenOverByUserFlag.set(false)
        autoAnsweredOrDialedByJarvis.set(true)
        ringCountdownJob?.cancel()
        ringCountdownJob = null

        val cur = _runtimeState.value
        val cleanPhone = phoneNumber.trim().ifEmpty { cur.phoneNumber.ifEmpty { "Unknown Number" } }
        val resolvedName = contactName.trim().ifEmpty {
            cur.callerName.ifEmpty { resolveContactDisplayName(cleanPhone) }
        }
        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = cleanPhone,
            explicitLanguageOverride = null
        )

        scope.launch {
            val started = sessionCoordinator.onAiCallActive(
                callId = cleanCallId,
                phoneNumber = geo.normalizedNumber.ifEmpty { cleanPhone },
                callerName = resolvedName,
                direction = cur.direction.ifEmpty { "INBOUND" },
                conversationGoal = cur.conversationGoal,
                languageCode = geo.languageCode,
                telecomCircle = geo.telecomCircle,
                simSlot = cur.simSlot
            )
            conversationLoopStartedFlag.set(started)

            emitRuntimeState(
                cur.copy(
                    callId = cleanCallId,
                    stage = if (started) {
                        AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE
                    } else {
                        AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER
                    },
                    aiActivityState = if (started) "SPEAKING" else "USER_CONTROL",
                    callerName = resolvedName,
                    phoneNumber = geo.normalizedNumber.ifEmpty { cleanPhone },
                    telecomCircle = geo.telecomCircle,
                    preSetLanguage = geo.languageCode,
                    preSetLanguageLabel = geo.languageLabel,
                    detectedLanguage = geo.languageCode,
                    detectedLanguageLabel = geo.languageLabel,
                    isTakenOverByUser = !started,
                    isSilentRecordingActive = started,
                    speakerphoneActive = started,
                    countdownRemainingSec = 0,
                    voiceDiagnosticMessage = ""
                )
            )
        }
    }

    private fun configureInCommunicationSpeakerphone(enableSpeaker: Boolean) {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (enableSpeaker) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speakerDev = audioManager.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speakerDev != null) {
                        audioManager.setCommunicationDevice(speakerDev)
                    }
                }
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        audioManager.clearCommunicationDevice()
                    } catch (_: Exception) {
                    }
                }
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_IN_CALL
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Launches an Autonomous Outgoing AI Call via the JARVIS Phone Bridge (`placeCall`),
     * with fallback to `Intent.ACTION_CALL` only if `com.rupam.jarvis.phone` is not installed.
     */
    @SuppressLint("MissingPermission")
    fun startOutboundAiCall(
        rawCommand: String? = "",
        explicitTarget: String? = null,
        explicitPhoneNumber: String? = null,
        explicitGoal: String? = null,
        explicitLanguageOverride: String? = null
    ): AutonomousCallRuntimeState {
        JarvisAutonomousCallService.ensureRunning(appContext)

        val cleanExplicitPhone = explicitPhoneNumber?.trim() ?: ""
        val parsed = OutboundCallCommandParser.parseAndResolveOutboundCommand(
            context = appContext,
            rawCommand = rawCommand ?: "",
            explicitTarget = explicitTarget,
            explicitGoal = explicitGoal,
            explicitLang = explicitLanguageOverride,
            explicitPhone = cleanExplicitPhone
        )

        if (cleanExplicitPhone.isEmpty() && parsed.matchedCandidates.size >= 2) {
            val exactMatches = parsed.matchedCandidates.filter {
                it.displayName.equals(parsed.targetContactQuery.trim(), ignoreCase = true)
            }
            if (exactMatches.size != 1) {
                val candidatesToShow = (if (exactMatches.size >= 2) exactMatches else parsed.matchedCandidates).take(4)
                val disambigState = AutonomousCallRuntimeState(
                    direction = "OUTBOUND",
                    stage = AutonomousCallLifecycleStage.DISAMBIGUATING,
                    aiActivityState = "AWAITING_CONTACT_CHOICE",
                    callerName = parsed.targetContactQuery,
                    phoneNumber = "",
                    conversationGoal = parsed.conversationGoal,
                    explicitLanguageOverride = parsed.explicitLanguageOverride,
                    disambiguationQuery = parsed.targetContactQuery,
                    disambiguationCandidates = candidatesToShow,
                    callStartedAtMs = System.currentTimeMillis()
                )
                emitRuntimeState(disambigState)
                return disambigState
            }
        }

        val targetNumber = cleanExplicitPhone.ifEmpty { parsed.resolvedPhoneNumber }
        if (targetNumber.isEmpty()) {
            return _runtimeState.value
        }

        val targetCanonicalKey = targetNumber.replace(Regex("[^0-9]"), "").let {
            if (it.length > 10) it.takeLast(10) else it
        }
        val activeCur = _runtimeState.value
        val activeCanonicalKey = activeCur.phoneNumber.replace(Regex("[^0-9]"), "").let {
            if (it.length > 10) it.takeLast(10) else it
        }
        val nowCheckMs = System.currentTimeMillis()
        if (isCallRingingOrActiveFlag.get() &&
            activeCur.direction == "OUTBOUND" &&
            activeCur.stage != AutonomousCallLifecycleStage.IDLE &&
            activeCur.stage != AutonomousCallLifecycleStage.DISAMBIGUATING &&
            activeCur.stage != AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED &&
            targetCanonicalKey.length >= 6 &&
            (targetCanonicalKey == lastOutboundLaunchKey || targetCanonicalKey == activeCanonicalKey) &&
            nowCheckMs - outboundDialStartedAtMs < 8_000L
        ) {
            return activeCur
        }

        val cleanExplicitTarget = explicitTarget?.trim()?.takeIf {
            it.isNotEmpty() && it.replace(Regex("[^0-9]"), "").length < 7
        } ?: ""
        val contactName = parsed.resolvedContactName.trim().ifEmpty {
            cleanExplicitTarget.ifEmpty {
                resolveContactDisplayName(targetNumber).ifEmpty { targetNumber }
            }
        }
        val goal = parsed.conversationGoal

        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = targetNumber,
            explicitLanguageOverride = parsed.explicitLanguageOverride
        )
        intelligencePipeline.preWarmLanguageProfile(geo.languageCode)

        val simSlot = if (geo.preferredSimSlot in 1..2) {
            geo.preferredSimSlot
        } else {
            resolveActiveSimSlot()
        }

        acquireCallWakeLock()
        intelligencePipeline.resetAbortState()
        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        conversationSessionJob?.cancel()
        transcriptList.clear()
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        autoAnswerInitiatedAtMs = 0L
        savedRecordingBeforeTakeover = null
        autoAnsweredOrDialedByJarvis.set(true)
        isCallRingingOrActiveFlag.set(true)
        outboundDialStartedAtMs = System.currentTimeMillis()
        lastOutboundLaunchKey = targetCanonicalKey
        activeCallStartedAtMs = outboundDialStartedAtMs
        activeBridgeCallId = "out_${outboundDialStartedAtMs}"

        emitRuntimeState(
            AutonomousCallRuntimeState(
                callId = activeBridgeCallId,
                direction = "OUTBOUND",
                stage = AutonomousCallLifecycleStage.DIALING,
                aiActivityState = "WAITING_FOR_ANSWER",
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
                callStartedAtMs = outboundDialStartedAtMs
            )
        )

        val placed = placeCallViaBridgeOrFallback(geo.normalizedNumber.ifEmpty { targetNumber }, simSlot)
        if (!placed) {
            isCallRingingOrActiveFlag.set(false)
            autoAnsweredOrDialedByJarvis.set(false)
            releaseCallWakeLock()
            val idle = AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE)
            emitRuntimeState(idle, callEnded = true)
            return idle
        }

        // 40-second outgoing ring timeout guard
        outboundRingTimeoutJob = scope.launch {
            for (remaining in OUTBOUND_RING_TIMEOUT_SECONDS downTo 1) {
                if (conversationLoopStartedFlag.get() || !isCallRingingOrActiveFlag.get()) {
                    return@launch
                }
                emitRuntimeState(
                    _runtimeState.value.copy(
                        countdownRemainingSec = remaining
                    )
                )
                delay(1_000L)
            }
            if (!conversationLoopStartedFlag.get() && isCallRingingOrActiveFlag.get()) {
                disconnectCallProgrammatically()
                handleCallEndedOrMissed("NO_ANSWER_35S")
            }
        }

        return _runtimeState.value
    }

    private fun onTrueOutboundCallConnected(signalSource: String) {
        if (!autoAnsweredOrDialedByJarvis.get() || takenOverByUserFlag.get()) return
        if (!conversationLoopStartedFlag.compareAndSet(false, true)) return

        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null

        scope.launch {
            delay(200L)
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            val cur = _runtimeState.value
            val started = sessionCoordinator.onAiCallActive(
                callId = activeBridgeCallId.ifEmpty { cur.callId.ifEmpty { "out_${System.currentTimeMillis()}" } },
                phoneNumber = cur.phoneNumber,
                callerName = cur.callerName,
                direction = "OUTBOUND",
                conversationGoal = cur.conversationGoal,
                languageCode = cur.preSetLanguage,
                telecomCircle = cur.telecomCircle,
                simSlot = cur.simSlot
            )
            emitRuntimeState(
                _runtimeState.value.copy(
                    stage = if (started) {
                        AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE
                    } else {
                        AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER
                    },
                    aiActivityState = if (started) "SPEAKING" else "USER_CONTROL",
                    isSilentRecordingActive = started,
                    speakerphoneActive = started,
                    isTakenOverByUser = !started,
                    voiceDiagnosticMessage = ""
                )
            )
        }
    }

    fun letJarvisHandleActiveIncomingCall(): AutonomousCallRuntimeState {
        takenOverByUserFlag.set(false)
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        val cur = _runtimeState.value
        val caller = cur.callerName.ifEmpty { "Incoming Caller" }
        val number = cur.phoneNumber.ifEmpty { "Unknown Number" }
        val callId = activeBridgeCallId.ifEmpty { cur.callId.ifEmpty { "call_${System.currentTimeMillis()}" } }

        isCallRingingOrActiveFlag.set(true)
        scope.launch {
            executeBridgeAnswerAndStartAiSession(
                callId = callId,
                callerName = caller,
                phoneNumber = number,
                simSlot = cur.simSlot
            )
        }
        return _runtimeState.value
    }

    /**
     * Immediately aborts Gemini Live speech/session within <100ms and releases audio focus
     * so the user takes over the active call seamlessly.
     */
    fun takeOverActiveCall(): AutonomousCallRuntimeState {
        takenOverByUserFlag.set(true)
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null

        sessionCoordinator.triggerHumanTakeover(activeBridgeCallId)
        intelligencePipeline.abortAllActiveCallWork()
        silentRecorder.setJarvisSpeakingState(false)

        if (silentRecorder.isCurrentlyRecording()) {
            try {
                val res = silentRecorder.stopAndFinalizeRecording()
                if (res.success && res.filePath.isNotEmpty()) {
                    savedRecordingBeforeTakeover = res
                }
            } catch (_: Exception) {
            }
        }

        try {
            JarvisPhoneBridgeClient.getInstance(appContext).setSpeakerphone(false)
        } catch (_: Exception) {
        }
        configureInCommunicationSpeakerphone(false)
        JarvisVoiceService.setPhoneCallActive(appContext, false)
        releaseCallWakeLock()

        val next = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
            aiActivityState = "USER_CONTROL",
            isTakenOverByUser = true,
            countdownRemainingSec = 0,
            speakerphoneActive = false,
            voiceDiagnosticMessage = "",
            isSilentRecordingActive = false,
            lastRecordingPath = savedRecordingBeforeTakeover?.filePath ?: _runtimeState.value.lastRecordingPath
        )
        emitRuntimeState(next)
        return next
    }

    fun endActiveCall(): AutonomousCallRuntimeState {
        if (_runtimeState.value.stage == AutonomousCallLifecycleStage.DISAMBIGUATING) {
            val idle = AutonomousCallRuntimeState()
            emitRuntimeState(idle, callEnded = true)
            return idle
        }
        isCallRingingOrActiveFlag.set(false)
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.abortAllActiveCallWork()

        sessionCoordinator.onCallDisconnected(activeBridgeCallId, outcome = "COMPLETED")
        disconnectCallProgrammatically()

        val preStoppedRecording = if (silentRecorder.isCurrentlyRecording()) {
            try {
                silentRecorder.stopAndFinalizeRecording()
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        silentRecorder.restoreAcousticRoutingAfterCall()
        JarvisVoiceService.setPhoneCallActive(appContext, false)
        releaseCallWakeLock()

        val cur = _runtimeState.value
        val terminalSnapshot = cur.copy(
            stage = AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED,
            aiActivityState = "IDLE",
            isSilentRecordingActive = false,
            isTakenOverByUser = false,
            speakerphoneActive = false,
            lastRecordingPath = preStoppedRecording?.filePath?.ifEmpty { cur.lastRecordingPath } ?: cur.lastRecordingPath,
            transcriptTurns = ArrayList(transcriptList)
        )
        emitRuntimeState(terminalSnapshot, callEnded = true)

        scope.launch {
            finalizeAutonomousCallSession(
                callOutcome = "COMPLETED",
                preFinalizedRecording = preStoppedRecording
            )
        }
        return terminalSnapshot
    }

    private suspend fun executeBridgeAnswerAndStartAiSession(
        callId: String,
        callerName: String,
        phoneNumber: String,
        simSlot: Int
    ) {
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            return
        }

        acquireCallWakeLock()
        JarvisAutonomousCallService.ensureRunning(appContext)
        JarvisVoiceService.setPhoneCallActive(appContext, true)
        delay(120L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            return
        }

        autoAnswerInitiatedAtMs = System.currentTimeMillis()
        autoAnsweredOrDialedByJarvis.set(true)
        emitRuntimeState(
            _runtimeState.value.copy(
                callId = callId,
                stage = AutonomousCallLifecycleStage.AUTO_ANSWERING,
                countdownRemainingSec = 0,
                voiceDiagnosticMessage = ""
            )
        )

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        configureInCommunicationSpeakerphone(true)
        val answered = bridgeClient.answerCall(callId, enableSpeaker = true)
        if (!answered) {
            autoAnswerInitiatedAtMs = 0L
            autoAnsweredOrDialedByJarvis.set(false)
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            emitRuntimeState(
                _runtimeState.value.copy(
                    stage = AutonomousCallLifecycleStage.INCOMING_RINGING,
                    aiActivityState = "WAITING_FOR_ANSWER",
                    countdownRemainingSec = 0,
                    voiceDiagnosticMessage = "JARVIS Phone bridge disconnected during auto-answer. Reconnect in JARVIS Phone Bridge Card."
                )
            )
            return
        }

        delay(220L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            handleCallEndedOrMissed("COMPLETED")
            return
        }

        val cur = _runtimeState.value
        val started = sessionCoordinator.onAiCallActive(
            callId = callId,
            phoneNumber = phoneNumber,
            callerName = callerName,
            direction = cur.direction.ifEmpty { "INBOUND" },
            conversationGoal = cur.conversationGoal,
            languageCode = cur.preSetLanguage,
            telecomCircle = cur.telecomCircle,
            simSlot = simSlot
        )
        conversationLoopStartedFlag.set(started)

        emitRuntimeState(
            _runtimeState.value.copy(
                stage = if (started) {
                    AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE
                } else {
                    AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER
                },
                aiActivityState = if (started) "SPEAKING" else "USER_CONTROL",
                isSilentRecordingActive = started,
                speakerphoneActive = started,
                isTakenOverByUser = !started,
                countdownRemainingSec = 0,
                voiceDiagnosticMessage = ""
            )
        )
    }

    private fun startActiveBidirectionalConversationLoop() {
        val cfg = configRepo.currentConfig
        val cur = _runtimeState.value

        emitRuntimeState(
            cur.copy(
                stage = AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE,
                aiActivityState = "SPEAKING",
                countdownRemainingSec = 0,
                speakerphoneActive = true
            )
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
                silentRecorder = silentRecorder,
                onVoiceDiagnostic = { diagnosticMsg ->
                    val currentSnap = _runtimeState.value
                    if (currentSnap.voiceDiagnosticMessage != diagnosticMsg) {
                        emitRuntimeState(
                            currentSnap.copy(voiceDiagnosticMessage = diagnosticMsg)
                        )
                    }
                },
                onActivityUpdate = { aiActivity, activeLang, switched, emotion, bargeInInc, newTurn ->
                    if (newTurn != null) {
                        transcriptList.add(newTurn)
                    }
                    val currentSnap = _runtimeState.value
                    emitRuntimeState(
                        currentSnap.copy(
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
                    )
                },
                onConversationReadyToClose = { finalLang, switched, finalEmotion, closingLine ->
                    emitRuntimeState(
                        _runtimeState.value.copy(
                            stage = AutonomousCallLifecycleStage.POLITE_WRAP_UP,
                            aiActivityState = "SPEAKING",
                            detectedLanguage = finalLang,
                            detectedLanguageLabel = PreCallGeoLanguageResolver.languageLabelForCode(finalLang),
                            languageSwitchedMidCall = _runtimeState.value.languageSwitchedMidCall || switched,
                            detectedEmotion = finalEmotion,
                            lastSpokenAssistantLine = closingLine,
                            transcriptTurns = ArrayList(transcriptList)
                        )
                    )
                    disconnectCallProgrammatically()
                    finalizeAutonomousCallSession(callOutcome = "COMPLETED")
                }
            )
        }
    }

    private fun handleCallEndedOrMissed(callOutcome: String = "COMPLETED") {
        isCallRingingOrActiveFlag.set(false)
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.abortAllActiveCallWork()
        sessionCoordinator.onCallDisconnected(activeBridgeCallId, outcome = callOutcome)

        val wasHandledOrRecorded = autoAnsweredOrDialedByJarvis.getAndSet(false) ||
            silentRecorder.isCurrentlyRecording() ||
            conversationLoopStartedFlag.getAndSet(false)

        if (wasHandledOrRecorded) {
            scope.launch {
                finalizeAutonomousCallSession(callOutcome = callOutcome)
            }
        } else {
            silentRecorder.restoreAcousticRoutingAfterCall()
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            releaseCallWakeLock()
            takenOverByUserFlag.set(false)
            try {
                JarvisPhoneBridgeClient.getInstance(appContext).getRecordingsJson()
            } catch (_: Exception) {
            }
            if (!sessionFinalizedFlag.get()) {
                emitRuntimeState(
                    AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE),
                    callEnded = true
                )
            }
        }
    }

    private suspend fun finalizeAutonomousCallSession(
        callOutcome: String,
        preFinalizedRecording: SilentRecordingSessionResult? = null
    ) {
        if (sessionFinalizedFlag.getAndSet(true)) {
            return
        }

        try {
            val current = _runtimeState.value
            if (activeBridgeCallId.isNotEmpty()) {
                try {
                    JarvisPhoneBridgeClient.getInstance(appContext).stopRecording(activeBridgeCallId)
                } catch (_: Exception) {
                }
            }
            val rawRecResult = preFinalizedRecording ?: silentRecorder.stopAndFinalizeRecording()
            val recResult = if (rawRecResult.filePath.isNotEmpty()) {
                rawRecResult
            } else {
                savedRecordingBeforeTakeover ?: rawRecResult
            }
            savedRecordingBeforeTakeover = null
            silentRecorder.restoreAcousticRoutingAfterCall()
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            releaseCallWakeLock()

            autoAnswerInitiatedAtMs = 0L
            autoAnsweredOrDialedByJarvis.set(false)
            conversationLoopStartedFlag.set(false)
            takenOverByUserFlag.set(false)

            val turnsSnapshot = ArrayList(transcriptList)
            val transcriptArr = JSONArray()
            turnsSnapshot.forEach { transcriptArr.put(it.toJsonObject()) }

            val safeCaller = current.callerName.ifEmpty { current.phoneNumber }
            val callType = if (current.direction.equals("OUTBOUND", ignoreCase = true)) "OUTGOING" else "INCOMING"

            if (recResult.filePath.isNotEmpty() || turnsSnapshot.isNotEmpty()) {
                val entity = CallRecordingEntity(
                    id = 0L,
                    bridgeId = activeBridgeCallId,
                    direction = current.direction,
                    callType = callType,
                    aiHandled = true,
                    callerName = safeCaller,
                    phoneNumber = current.phoneNumber,
                    filePath = recResult.filePath,
                    contentUri = "",
                    timestampMs = System.currentTimeMillis(),
                    durationSeconds = recResult.durationSeconds.coerceAtLeast(1),
                    telecomCircle = current.telecomCircle,
                    preResolvedLanguage = current.preSetLanguage,
                    detectedLanguage = current.detectedLanguage,
                    detectedEmotion = current.detectedEmotion.name,
                    simSlot = current.simSlot,
                    recordingMode = recResult.recordingMode,
                    conversationGoal = current.conversationGoal,
                    transcriptJson = transcriptArr.toString(),
                    callOutcome = callOutcome,
                    isBriefed = false
                )
                database.insertCallRecording(entity)
            }

            // Pull any primary audio recording saved by JARVIS Phone so it merges into the Call Recordings Audio Vault
            try {
                JarvisPhoneBridgeClient.getInstance(appContext).getRecordingsJson()
            } catch (_: Exception) {
            }
            PostCallBriefingManager.getInstance(appContext).refreshUnbriefedQueue()

            emitRuntimeState(
                current.copy(
                    stage = AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED,
                    aiActivityState = "IDLE",
                    isSilentRecordingActive = false,
                    isTakenOverByUser = false,
                    speakerphoneActive = false,
                    lastRecordingPath = recResult.filePath,
                    transcriptTurns = turnsSnapshot
                ),
                callEnded = true
            )
        } catch (_: Exception) {
            silentRecorder.restoreAcousticRoutingAfterCall()
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            releaseCallWakeLock()
            emitRuntimeState(
                AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE),
                callEnded = true
            )
        }
    }

    /**
     * Routes outgoing call placement through `Jarvis-Dialer` AIDL Bridge (`placeCall(phoneNumber, simSlot)`),
     * using 1-based SIM slots (`1` or `2`).
     * Per Confirmed User Decision 3:
     * - If `Jarvis-Dialer` returns `ERROR_NOT_DEFAULT_DIALER` or `ERROR_NO_CALL_PERMISSION`,
     *   opens `Jarvis-Dialer` so the user can grant Default Phone App (`ROLE_DIALER`) role and
     *   immediately falls back to direct `TelecomManager.placeCall` / `Intent.ACTION_CALL`.
     */
    @SuppressLint("MissingPermission")
    fun placeCallViaBridgeOrFallback(phoneNumber: String, simSlot: Int = 1): Boolean {
        val cleanPhone = phoneNumber.trim()
        if (cleanPhone.isEmpty()) return false

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        val bridgeSimSlot = if (simSlot in 1..2) simSlot else 1

        if (bridgeClient.isCompanionAppInstalled()) {
            val outcome = bridgeClient.placeCallWithResult(cleanPhone, bridgeSimSlot)
            if (outcome.placed) {
                if (outcome.callId.isNotEmpty()) {
                    activeBridgeCallId = outcome.callId
                }
                return true
            }
            if (outcome.requiresDefaultDialer || outcome.requiresCallPermission) {
                val diagMsg = if (outcome.requiresDefaultDialer) {
                    "Jarvis-Dialer is not set as Default Phone App (ROLE_DIALER). Opening Jarvis-Dialer to grant role and placing direct call..."
                } else {
                    "Jarvis-Dialer needs Call Permission. Opening Jarvis-Dialer and placing direct call..."
                }
                emitRuntimeState(
                    _runtimeState.value.copy(
                        voiceDiagnosticMessage = diagMsg
                    )
                )
                bridgeClient.openJarvisPhoneApp()
            }
        }

        // Fallback to direct TelecomManager.placeCall / ACTION_CALL if Jarvis-Dialer is uninstalled or lacks ROLE_DIALER
        val uri = Uri.fromParts("tel", cleanPhone, null)
        return try {
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null) {
                val extras = Bundle()
                try {
                    val accounts = telecom.callCapablePhoneAccounts
                    if (!accounts.isNullOrEmpty() && bridgeSimSlot in 1..2) {
                        val targetIndex = (bridgeSimSlot - 1).coerceIn(0, accounts.size - 1)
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

    private fun disconnectCallProgrammatically(): Boolean {
        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
        val callId = activeBridgeCallId.ifEmpty { _runtimeState.value.callId }
        val stage = _runtimeState.value.stage
        if (stage == AutonomousCallLifecycleStage.INCOMING_RINGING ||
            stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN
        ) {
            if (bridgeClient.rejectCall(callId)) return true
        }
        return bridgeClient.disconnectCall(callId)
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val defaultVoiceSubId = SubscriptionManager.getDefaultVoiceSubscriptionId()
                if (defaultVoiceSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    val slotIndex = SubscriptionManager.getSlotIndex(defaultVoiceSubId)
                    if (slotIndex >= 0) slotIndex + 1 else 1
                } else {
                    1
                }
            } else {
                1
            }
        } catch (_: Exception) {
            1
        }
    }

    companion object {
        private const val OUTBOUND_RING_TIMEOUT_SECONDS = 40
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
            return isCallRingingOrActiveFlag.get() || CallSessionCoordinator.isAnyCallActiveStatic()
        }

        /**
         * Pure JVM helper evaluating whether an incoming call passes the configured Autonomous Call Filter Rule:
         * - `all`: Auto-answer all calls
         * - `unknown_only`: Auto-answer only numbers not saved in Contacts
         * - `contacts_only`: Auto-answer only saved Contacts
         * - `vip_exclude`: Auto-answer all calls EXCEPT numbers/names in the VIP Exclude list
         */
        @JvmStatic
        fun evaluateAutoAnswerFilterRule(
            filterModeRaw: String,
            phoneNumber: String,
            contactName: String,
            isKnownSavedContact: Boolean,
            vipExcludedList: Collection<String>
        ): Boolean {
            val mode = filterModeRaw.trim().lowercase(Locale.ROOT)
            return when (mode) {
                "unknown_only" -> !isKnownSavedContact
                "contacts_only" -> isKnownSavedContact
                "vip_exclude" -> !isCallerInVipExcludeList(phoneNumber, contactName, vipExcludedList)
                else -> true
            }
        }

        /**
         * Pure JVM helper checking if a caller's trailing digits (last 10 digits, min 6 digits)
         * or case-insensitive display name matches any entry in the VIP Exclude list.
         */
        @JvmStatic
        fun isCallerInVipExcludeList(
            phoneNumber: String,
            contactName: String,
            vipList: Collection<String>
        ): Boolean {
            if (vipList.isEmpty()) return false
            val callerDigits = phoneNumber.replace(Regex("[^0-9]"), "").let {
                if (it.length > 10) it.takeLast(10) else it
            }
            val lowerName = contactName.trim().lowercase(Locale.ROOT)
            for (entry in vipList) {
                val cleanEntry = entry.trim()
                if (cleanEntry.isEmpty()) continue
                val entryDigits = cleanEntry.replace(Regex("[^0-9]"), "").let {
                    if (it.length > 10) it.takeLast(10) else it
                }
                if (callerDigits.length >= 6 && entryDigits.length >= 6 && callerDigits == entryDigits) {
                    return true
                }
                if (lowerName.isNotEmpty() && cleanEntry.lowercase(Locale.ROOT) == lowerName) {
                    return true
                }
            }
            return false
        }
    }
}
