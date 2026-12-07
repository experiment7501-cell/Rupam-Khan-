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
import com.jarvis.assistant.JarvisAccessibilityService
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
 * Native-Dialer-Safe Bidirectional Autonomous AI Call Manager (Incoming & Outgoing).
 *
 * Key Guarantees (WITHOUT requiring Default Phone App / ROLE_DIALER):
 * 1. The user's real native Phone app (Google/Samsung/Xiaomi/OnePlus/Vivo) remains the default dialer.
 * 2. Smart Dual-Signal True Call-Connect Detection for Outgoing Calls:
 *    - NEVER starts talking on CALL_STATE_OFFHOOK (which fires immediately while still dialing/ringing).
 *    - Waits silently until EITHER:
 *      (a) JarvisAccessibilityService detects a live ticking MM:SS timer advancing on the native dialer UI
 *          with no "Dialing"/"Calling"/"Ringing" status text, OR
 *      (b) JarvisNotificationListenerService detects an active ongoing CATEGORY_CALL chronometer notification.
 * 3. Uses JARVIS's real Gemini TTS voice + unified single-owner SilentCallRecorder PCM stream for
 *    reliable silent recording, <60ms barge-in, and real live caller transcription.
 */
class JarvisCallManager private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val silentRecorder = SilentCallRecorder(appContext)
    private val intelligencePipeline = CallerIntelligencePipeline.getInstance(appContext)
    private val database = JarvisAutonomousDatabase.getInstance(appContext)

    private var ringCountdownJob: Job? = null
    private var outboundRingTimeoutJob: Job? = null
    private var outboundConnectWatcherJob: Job? = null
    private var conversationSessionJob: Job? = null

    private val autoAnsweredOrDialedByJarvis = AtomicBoolean(false)
    private val takenOverByUserFlag = AtomicBoolean(false)
    private val conversationLoopStartedFlag = AtomicBoolean(false)
    private val sessionFinalizedFlag = AtomicBoolean(false)
    private val transcriptList = CopyOnWriteArrayList<CallTranscriptTurn>()

    @Volatile
    private var outboundDialStartedAtMs: Long = 0L

    private val _runtimeState = MutableStateFlow(AutonomousCallRuntimeState())
    val runtimeState: StateFlow<AutonomousCallRuntimeState> = _runtimeState.asStateFlow()

    fun isCallTakenOverByUser(): Boolean = takenOverByUserFlag.get()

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
     * Called by JarvisNotificationListenerService whenever the native Phone app posts or updates
     * a CATEGORY_CALL notification.
     * - Enriches incoming caller name/number on Android 12+ (where TelephonyCallback omits number).
     * - Confirms true outgoing call connection when the ongoing call chronometer starts ticking.
     */
    fun onNativeCallNotificationObserved(
        packageName: String,
        title: String,
        text: String,
        isConnectedChronometer: Boolean,
        isDialingOrRinging: Boolean
    ) {
        val cur = _runtimeState.value

        // 1) Enrich incoming caller identity if TelephonyCallback didn't provide a phone number
        if (cur.direction == "INBOUND" &&
            (cur.stage == AutonomousCallLifecycleStage.INCOMING_RINGING ||
                cur.stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN)
        ) {
            val cleanTitle = title.trim()
            val cleanText = text.trim()
            val candidateIdentity = when {
                cleanTitle.isNotEmpty() &&
                    !cleanTitle.equals("Incoming call", ignoreCase = true) &&
                    !cleanTitle.equals("Phone", ignoreCase = true) -> cleanTitle
                cleanText.isNotEmpty() &&
                    !cleanText.contains("incoming", ignoreCase = true) &&
                    !cleanText.contains("ringing", ignoreCase = true) -> cleanText
                else -> ""
            }
            if (candidateIdentity.isNotEmpty() &&
                (cur.callerName.isEmpty() || cur.callerName == "Unknown Caller" || cur.phoneNumber == "Unknown Number")
            ) {
                val digits = candidateIdentity.replace(Regex("[^0-9+]"), "")
                val number = if (digits.length >= 7) digits else cur.phoneNumber
                val resolvedName = if (digits.length >= 7) resolveContactDisplayName(digits) else candidateIdentity
                val geo = if (digits.length >= 7) {
                    PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(appContext, digits, null)
                } else {
                    null
                }
                if (geo != null) {
                    intelligencePipeline.preWarmLanguageProfile(geo.languageCode)
                }
                _runtimeState.value = cur.copy(
                    callerName = resolvedName.ifEmpty { candidateIdentity },
                    phoneNumber = geo?.normalizedNumber?.ifEmpty { number } ?: number,
                    telecomCircle = geo?.telecomCircle ?: cur.telecomCircle,
                    preSetLanguage = geo?.languageCode ?: cur.preSetLanguage,
                    preSetLanguageLabel = geo?.languageLabel ?: cur.preSetLanguageLabel,
                    detectedLanguage = geo?.languageCode ?: cur.detectedLanguage,
                    detectedLanguageLabel = geo?.languageLabel ?: cur.detectedLanguageLabel,
                    resolutionSource = geo?.resolutionSource ?: cur.resolutionSource
                )
            }
        }

        // 2) Signal #2 for Outgoing True Call-Connect Detection
        if (cur.direction == "OUTBOUND" &&
            autoAnsweredOrDialedByJarvis.get() &&
            !takenOverByUserFlag.get() &&
            !conversationLoopStartedFlag.get()
        ) {
            if (isConnectedChronometer && !isDialingOrRinging) {
                val elapsedSinceDial = System.currentTimeMillis() - outboundDialStartedAtMs
                // Ignore spurious instant notifications < 1.8s after launching dial intent
                if (elapsedSinceDial >= 1_800L) {
                    onTrueOutboundCallConnected("notification_chronometer")
                }
            } else if (isDialingOrRinging && cur.stage == AutonomousCallLifecycleStage.DIALING) {
                _runtimeState.value = cur.copy(
                    stage = AutonomousCallLifecycleStage.RINGING,
                    aiActivityState = "WAITING_FOR_ANSWER"
                )
            }
        }
    }

    /**
     * Launches an Autonomous Outgoing AI Call using the device's real native Phone app.
     * Waits silently during DIALING & RINGING until true call pickup is verified.
     */
    @SuppressLint("MissingPermission")
    fun startOutboundAiCall(
        rawCommand: String? = "",
        explicitTarget: String? = null,
        explicitPhoneNumber: String? = null,
        explicitGoal: String? = null,
        explicitLanguageOverride: String? = null
    ): AutonomousCallRuntimeState {
        // Ensure foreground service is running before call & recording begin
        JarvisAutonomousCallService.ensureRunning(appContext)

        val parsed = OutboundCallCommandParser.parseAndResolveOutboundCommand(
            context = appContext,
            rawCommand = rawCommand ?: "",
            explicitTarget = explicitTarget,
            explicitGoal = explicitGoal,
            explicitLang = explicitLanguageOverride
        )

        val cleanExplicitPhone = explicitPhoneNumber?.trim() ?: ""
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
                _runtimeState.value = disambigState
                return disambigState
            }
        }

        val targetNumber = cleanExplicitPhone.ifEmpty { parsed.resolvedPhoneNumber }
        if (targetNumber.isEmpty()) {
            return _runtimeState.value
        }

        val contactName = parsed.resolvedContactName.ifEmpty { targetNumber }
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

        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        outboundConnectWatcherJob?.cancel()
        conversationSessionJob?.cancel()
        JarvisNotificationListenerService.resetCallConnectedSignal()
        transcriptList.clear()
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        autoAnsweredOrDialedByJarvis.set(true)
        isCallRingingOrActiveFlag.set(true)
        outboundDialStartedAtMs = System.currentTimeMillis()

        _runtimeState.value = AutonomousCallRuntimeState(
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

        // Place call via the device's real native Phone app (never replacing default dialer)
        val placed = placeNativeOutboundCall(geo.normalizedNumber.ifEmpty { targetNumber }, simSlot)
        if (!placed) {
            isCallRingingOrActiveFlag.set(false)
            autoAnsweredOrDialedByJarvis.set(false)
            _runtimeState.value = AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE)
            return _runtimeState.value
        }

        // Launch Dual-Signal True Call-Connect Watcher (keeps JARVIS 100% silent until remote picks up!)
        startOutboundTrueConnectWatcher()

        // 40-second outgoing ring timeout guard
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
                outboundConnectWatcherJob?.cancel()
                disconnectCallProgrammatically()
                finalizeAutonomousCallSession(callOutcome = "NO_ANSWER_35S")
            }
        }

        return _runtimeState.value
    }

    /**
     * Dual-Signal True Call-Connect Detector for Outgoing Calls (Works with Native Phone App):
     * Polls every 400ms during DIALING/RINGING for:
     *   Signal A: Live ticking MM:SS call timer advancing in native Phone/InCallUI (Accessibility)
     *   Signal B: Ongoing CATEGORY_CALL chronometer notification (NotificationListener)
     * NEVER speaks while dialing/ringing!
     */
    private fun startOutboundTrueConnectWatcher() {
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = scope.launch {
            // Wait initial 1.6s for native Phone app UI to appear and begin dialing
            delay(1_600L)

            var firstObservedTimerText = ""
            var firstObservedTimerAtMs = 0L
            var consecutiveDialingSeen = false

            while (isCallRingingOrActiveFlag.get() &&
                autoAnsweredOrDialedByJarvis.get() &&
                !takenOverByUserFlag.get() &&
                !conversationLoopStartedFlag.get()
            ) {
                val now = System.currentTimeMillis()
                val elapsedSinceDial = now - outboundDialStartedAtMs

                // Signal B: Notification Listener ongoing call chronometer
                if (elapsedSinceDial >= 2_000L &&
                    JarvisNotificationListenerService.hasRecentCallConnectedSignal(outboundDialStartedAtMs + 1_500L)
                ) {
                    onTrueOutboundCallConnected("notification_chronometer_poll")
                    return@launch
                }

                // Signal A: Accessibility Service native Phone/InCallUI state & live ticking timer
                val acc = JarvisAccessibilityService.getInstance()
                if (acc != null) {
                    val dialerState = acc.inspectNativeDialerCallState()
                    if (dialerState != null) {
                        when (dialerState.state) {
                            "DIALING", "RINGING" -> {
                                consecutiveDialingSeen = true
                                firstObservedTimerText = ""
                                firstObservedTimerAtMs = 0L
                                if (_runtimeState.value.stage != AutonomousCallLifecycleStage.RINGING) {
                                    _runtimeState.value = _runtimeState.value.copy(
                                        stage = AutonomousCallLifecycleStage.RINGING,
                                        aiActivityState = "WAITING_FOR_ANSWER"
                                    )
                                }
                            }
                            "CONNECTED_TIMER" -> {
                                val timerStr = dialerState.timerText ?: ""
                                if (timerStr.isNotEmpty()) {
                                    if (firstObservedTimerText.isEmpty()) {
                                        firstObservedTimerText = timerStr
                                        firstObservedTimerAtMs = now
                                    } else if (timerStr != firstObservedTimerText) {
                                        // Confirmed: timer actually ticked (e.g. 00:01 -> 00:02)! Call is truly connected!
                                        onTrueOutboundCallConnected("accessibility_live_timer_tick:$timerStr")
                                        return@launch
                                    } else if (consecutiveDialingSeen && now - firstObservedTimerAtMs >= 1_100L) {
                                        onTrueOutboundCallConnected("accessibility_timer_after_ring:$timerStr")
                                        return@launch
                                    }
                                }
                            }
                            "ENDED" -> {
                                handleCallEndedOrMissed("REJECTED")
                                return@launch
                            }
                        }
                    }
                }

                delay(400L)
            }
        }
    }

    private fun onTrueOutboundCallConnected(signalSource: String) {
        if (!autoAnsweredOrDialedByJarvis.get() || takenOverByUserFlag.get()) return
        if (!conversationLoopStartedFlag.compareAndSet(false, true)) return

        outboundRingTimeoutJob?.cancel()
        outboundRingTimeoutJob = null
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null

        scope.launch {
            // Brief 450ms settle pause so remote caller hears the very first syllable of JARVIS cleanly
            delay(450L)
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            val cur = _runtimeState.value
            val recStarted = silentRecorder.startPreAnswerRecording(cur.phoneNumber)
            silentRecorder.reassertCallSpeakerRouting()
            _runtimeState.value = _runtimeState.value.copy(
                isSilentRecordingActive = recStarted
            )
            // Re-assert speaker routing once more after AudioRecord stabilizes
            delay(250L)
            silentRecorder.reassertCallSpeakerRouting()
            startActiveBidirectionalConversationLoop()
        }
    }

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

    fun takeOverActiveCall(): AutonomousCallRuntimeState {
        takenOverByUserFlag.set(true)
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.stopActiveCallSpeech()
        silentRecorder.setJarvisSpeakingState(false)

        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null) {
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

        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
            aiActivityState = "USER_CONTROL",
            isTakenOverByUser = true
        )
        return _runtimeState.value
    }

    fun endActiveCall(): AutonomousCallRuntimeState {
        if (_runtimeState.value.stage == AutonomousCallLifecycleStage.DISAMBIGUATING) {
            val idle = AutonomousCallRuntimeState()
            _runtimeState.value = idle
            return idle
        }
        ringCountdownJob?.cancel()
        outboundRingTimeoutJob?.cancel()
        outboundConnectWatcherJob?.cancel()
        conversationSessionJob?.cancel()
        intelligencePipeline.stopActiveCallSpeech()
        disconnectCallProgrammatically()
        isCallRingingOrActiveFlag.set(false)
        scope.launch {
            finalizeAutonomousCallSession(callOutcome = "COMPLETED")
        }
        return _runtimeState.value
    }

    fun onInCallServiceStateChanged(telecomCallState: Int, handleNumber: String, disconnectCauseCode: Int) {
        // Retained for compatibility if ever invoked; native dialer mode uses Dual-Signal Connect Watcher.
        when (telecomCallState) {
            Call.STATE_DIALING, Call.STATE_CONNECTING -> {
                isCallRingingOrActiveFlag.set(true)
                _runtimeState.value = _runtimeState.value.copy(
                    stage = AutonomousCallLifecycleStage.DIALING,
                    aiActivityState = "WAITING_FOR_ANSWER"
                )
            }
            Call.STATE_RINGING -> {
                isCallRingingOrActiveFlag.set(true)
                if (_runtimeState.value.direction == "OUTBOUND") {
                    _runtimeState.value = _runtimeState.value.copy(
                        stage = AutonomousCallLifecycleStage.RINGING,
                        aiActivityState = "WAITING_FOR_ANSWER"
                    )
                }
            }
            Call.STATE_ACTIVE -> {
                onTrueOutboundCallConnected("telecom_state_active")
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
                    // CRITICAL FIX: On Android, CALL_STATE_OFFHOOK fires the INSTANT dialing begins!
                    // DO NOT start talking here! Stay silent in RINGING / WAITING_FOR_ANSWER while
                    // startOutboundTrueConnectWatcher() verifies real call pickup.
                    if (!conversationLoopStartedFlag.get()) {
                        _runtimeState.value = _runtimeState.value.copy(
                            stage = AutonomousCallLifecycleStage.RINGING,
                            aiActivityState = "WAITING_FOR_ANSWER"
                        )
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
                val outcome = if (_runtimeState.value.direction == "OUTBOUND" &&
                    autoAnsweredOrDialedByJarvis.get() &&
                    !conversationLoopStartedFlag.get()
                ) {
                    "NO_ANSWER_35S"
                } else {
                    "COMPLETED"
                }
                handleCallEndedOrMissed(outcome)
            }
        }
    }

    private fun handleIncomingRinging(incomingNumberRaw: String?) {
        val currentSnap = _runtimeState.value
        val activeRingJob = ringCountdownJob
        val incomingTrimmed = incomingNumberRaw?.trim() ?: ""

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
        outboundConnectWatcherJob?.cancel()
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

        JarvisAutonomousCallService.ensureRunning(appContext)

        autoAnsweredOrDialedByJarvis.set(true)
        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.AUTO_ANSWERING,
            countdownRemainingSec = 0
        )

        val answered = acceptIncomingCallProgrammatically()
        if (!answered) {
            // Accessibility fallback: tap native Phone app's Answer button
            JarvisAccessibilityService.getInstance()?.tapNativeIncomingAnswerButton()
        }

        // Wait for native Phone app to transition audio cleanly into active call state
        delay(1_100L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            return
        }

        _runtimeState.value = _runtimeState.value.copy(
            stage = AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING
        )
        val recorderStarted = silentRecorder.startPreAnswerRecording(phoneNumber)
        silentRecorder.reassertCallSpeakerRouting()
        _runtimeState.value = _runtimeState.value.copy(
            isSilentRecordingActive = recorderStarted
        )
        delay(350L)
        silentRecorder.reassertCallSpeakerRouting()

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
                silentRecorder = silentRecorder,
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
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null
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
        val endedByTelecom = try {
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
        if (endedByTelecom) return true
        return try {
            JarvisAccessibilityService.getInstance()?.tapNativeCallEndButton() ?: false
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
            return isCallRingingOrActiveFlag.get()
        }
    }
}
