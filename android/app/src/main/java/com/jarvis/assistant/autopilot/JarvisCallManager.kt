package com.jarvis.assistant.autopilot

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.JarvisVoiceService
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
    val speakerphoneActive: Boolean = false,
    val voiceDiagnosticMessage: String = "",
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
            put("speakerphoneActive", speakerphoneActive)
            put("voiceDiagnosticMessage", voiceDiagnosticMessage)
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
    private var activeCallWatchdogJob: Job? = null
    private var conversationSessionJob: Job? = null

    private val autoAnsweredOrDialedByJarvis = AtomicBoolean(false)
    private val takenOverByUserFlag = AtomicBoolean(false)
    private val conversationLoopStartedFlag = AtomicBoolean(false)
    private val sessionFinalizedFlag = AtomicBoolean(false)
    private val transcriptList = CopyOnWriteArrayList<CallTranscriptTurn>()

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

    private fun wakeScreenBrieflyForCallPickup() {
        try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val screenWake = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "JarvisOS::CallPickupScreenWake"
            )
            screenWake.setReferenceCounted(false)
            screenWake.acquire(4_500L)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceOffHook(): Boolean {
        if (JarvisInCallService.isCallCurrentlyStateActive()) {
            return true
        }
        try {
            val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            @Suppress("DEPRECATION")
            if (tm != null && tm.callState == TelephonyManager.CALL_STATE_OFFHOOK) {
                return true
            }
        } catch (_: Exception) {
        }
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null && (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION)) {
                return true
            }
        } catch (_: Exception) {
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceOffHookOrRinging(): Boolean {
        if (JarvisInCallService.hasActiveOrRingingCall()) return true
        if (isDeviceOffHook()) return true
        try {
            val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            @Suppress("DEPRECATION")
            if (tm != null && tm.callState != TelephonyManager.CALL_STATE_IDLE) {
                return true
            }
        } catch (_: Exception) {
        }
        try {
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null && telecom.isInCall) {
                return true
            }
        } catch (_: Exception) {
        }
        try {
            val accState = JarvisAccessibilityService.getInstance()?.inspectNativeDialerCallState()?.state
            if (accState == "DIALING" || accState == "RINGING" || accState == "CONNECTED_TIMER") {
                return true
            }
        } catch (_: Exception) {
        }
        return false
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
        isDialingOrRinging: Boolean,
        hasAnswerAction: Boolean = false
    ) {
        val cur = _runtimeState.value
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        val isGenericTitle = cleanTitle.isEmpty() ||
            cleanTitle.equals("Incoming call", ignoreCase = true) ||
            cleanTitle.equals("Incoming voice call", ignoreCase = true) ||
            cleanTitle.equals("Missed call", ignoreCase = true) ||
            cleanTitle.equals("Phone", ignoreCase = true)
        val candidateIdentity = when {
            !isGenericTitle -> cleanTitle
            cleanText.isNotEmpty() &&
                !cleanText.contains("incoming", ignoreCase = true) &&
                !cleanText.contains("ringing", ignoreCase = true) &&
                !cleanText.contains("missed call", ignoreCase = true) -> cleanText
            else -> ""
        }

        // 0) If OS posted an incoming call notification while idle (e.g. OEM delayed TelephonyCallback), initiate incoming handling
        val isMissedNotification = cleanTitle.contains("missed call", ignoreCase = true) ||
            cleanText.contains("missed call", ignoreCase = true)
        if (!isMissedNotification &&
            !isConnectedChronometer &&
            hasAnswerAction &&
            (cur.stage == AutonomousCallLifecycleStage.IDLE ||
                cur.stage == AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED)
        ) {
            isCallRingingOrActiveFlag.set(true)
            val digits = candidateIdentity.replace(Regex("[^0-9+]"), "")
            handleIncomingRinging(if (digits.length >= 7) digits else null)
            if (candidateIdentity.isNotEmpty() && digits.length < 7) {
                val updated = _runtimeState.value
                if (updated.callerName == "Unknown Caller" || updated.callerName.isEmpty()) {
                    emitRuntimeState(updated.copy(callerName = candidateIdentity))
                }
            }
            return
        }

        // 1) Enrich incoming caller identity if TelephonyCallback didn't provide a phone number or name
        if (cur.direction == "INBOUND" &&
            (cur.stage == AutonomousCallLifecycleStage.INCOMING_RINGING ||
                cur.stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN)
        ) {
            val currentNameIsGenericOrRaw = cur.callerName.isEmpty() ||
                cur.callerName == "Unknown Caller" ||
                cur.callerName == "Incoming Caller" ||
                cur.callerName.replace(Regex("[^0-9]"), "").length >= 7
            if (candidateIdentity.isNotEmpty() &&
                (currentNameIsGenericOrRaw || cur.phoneNumber == "Unknown Number")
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
                emitRuntimeState(
                    cur.copy(
                        callerName = resolvedName.ifEmpty { candidateIdentity },
                        phoneNumber = geo?.normalizedNumber?.ifEmpty { number } ?: number,
                        telecomCircle = geo?.telecomCircle ?: cur.telecomCircle,
                        preSetLanguage = geo?.languageCode ?: cur.preSetLanguage,
                        preSetLanguageLabel = geo?.languageLabel ?: cur.preSetLanguageLabel,
                        detectedLanguage = geo?.languageCode ?: cur.detectedLanguage,
                        detectedLanguageLabel = geo?.languageLabel ?: cur.detectedLanguageLabel,
                        resolutionSource = geo?.resolutionSource ?: cur.resolutionSource
                    )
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
                // Ignore spurious instant notifications < 900ms after launching dial intent
                if (elapsedSinceDial >= 900L) {
                    onTrueOutboundCallConnected("notification_chronometer")
                }
            } else if (isDialingOrRinging && cur.stage == AutonomousCallLifecycleStage.DIALING) {
                emitRuntimeState(
                    cur.copy(
                        stage = AutonomousCallLifecycleStage.RINGING,
                        aiActivityState = "WAITING_FOR_ANSWER"
                    )
                )
            }
        }
    }

    fun onNativeCallNotificationRemoved(packageName: String) {
        if (!isCallRingingOrActiveFlag.get()) return
        scope.launch {
            // Brief 500ms grace window so dialer transitions (Incoming -> InCallUI) don't false-trigger disconnect
            delay(500L)
            if (!isCallRingingOrActiveFlag.get()) return@launch
            if (!isDeviceOffHookOrRinging()) {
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
        outboundConnectWatcherJob?.cancel()
        activeCallWatchdogJob?.cancel()
        conversationSessionJob?.cancel()
        JarvisNotificationListenerService.resetCallConnectedSignal()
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

        emitRuntimeState(
            AutonomousCallRuntimeState(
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

        // Place call via the device's real native Phone app (never replacing default dialer)
        val placed = placeNativeOutboundCall(geo.normalizedNumber.ifEmpty { targetNumber }, simSlot)
        if (!placed) {
            isCallRingingOrActiveFlag.set(false)
            autoAnsweredOrDialedByJarvis.set(false)
            releaseCallWakeLock()
            val idle = AutonomousCallRuntimeState(stage = AutonomousCallLifecycleStage.IDLE)
            emitRuntimeState(idle, callEnded = true)
            return idle
        }

        // Launch Dual-Signal True Call-Connect Watcher + Active Disconnect Watchdog
        startOutboundTrueConnectWatcher()
        startActiveCallWatchdogJob()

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
                outboundConnectWatcherJob?.cancel()
                disconnectCallProgrammatically()
                handleCallEndedOrMissed("NO_ANSWER_35S")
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
            // Brief settle pause for dialer / InCallService to attach
            delay(900L)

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

                // Signal 0: Hybrid Telecom InCallService deterministic OS Call.STATE_ACTIVE
                if (JarvisInCallService.isCallCurrentlyStateActive()) {
                    onTrueOutboundCallConnected("telecom_incall_active_poll")
                    return@launch
                }

                // Signal B: Notification Listener ongoing call chronometer
                if (elapsedSinceDial >= 900L &&
                    JarvisNotificationListenerService.hasRecentCallConnectedSignal(outboundDialStartedAtMs + 800L)
                ) {
                    onTrueOutboundCallConnected("notification_chronometer_poll")
                    return@launch
                }

                // Signal A: Accessibility Service native Phone/InCallUI state & live ticking timer
                if (elapsedSinceDial >= 1_400L) {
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
                                        emitRuntimeState(
                                            _runtimeState.value.copy(
                                                stage = AutonomousCallLifecycleStage.RINGING,
                                                aiActivityState = "WAITING_FOR_ANSWER"
                                            )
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
                                        } else if ((timerStr != "00:00" && timerStr != "0:00" && now - firstObservedTimerAtMs >= 750L) ||
                                            (consecutiveDialingSeen && now - firstObservedTimerAtMs >= 900L)
                                        ) {
                                            onTrueOutboundCallConnected("accessibility_timer_steady:$timerStr")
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
                }

                delay(300L)
            }
        }
    }

    private fun startActiveCallWatchdogJob() {
        activeCallWatchdogJob?.cancel()
        activeCallWatchdogJob = scope.launch {
            delay(2_200L)
            var idleConfirmations = 0
            while (isCallRingingOrActiveFlag.get()) {
                val now = System.currentTimeMillis()
                val elapsed = now - activeCallStartedAtMs
                val offHookOrRinging = isDeviceOffHookOrRinging()

                if (!offHookOrRinging && elapsed >= 2_500L) {
                    idleConfirmations++
                    if (idleConfirmations >= 2) {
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
                        return@launch
                    }
                } else {
                    idleConfirmations = 0
                }

                if (elapsed >= 2_800L) {
                    val accState = JarvisAccessibilityService.getInstance()?.inspectNativeDialerCallState()?.state
                    if (accState == "ENDED") {
                        isCallRingingOrActiveFlag.set(false)
                        handleCallEndedOrMissed("COMPLETED")
                        return@launch
                    }
                }

                delay(900L)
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
            // Brief settle pause so remote caller hears the very first syllable of JARVIS cleanly
            delay(380L)
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            // Yield JarvisVoiceService persistent mic BEFORE starting call AudioRecord
            JarvisVoiceService.setPhoneCallActive(appContext, true)
            delay(180L)
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            val cur = _runtimeState.value
            val recStarted = silentRecorder.startPreAnswerRecording(cur.phoneNumber)
            JarvisInCallService.setSpeakerphoneRoute(true)
            silentRecorder.reassertCallSpeakerRouting()
            emitRuntimeState(
                _runtimeState.value.copy(
                    isSilentRecordingActive = recStarted,
                    speakerphoneActive = true,
                    voiceDiagnosticMessage = ""
                )
            )
            // Re-assert speaker routing once more after AudioRecord stabilizes
            delay(220L)
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return@launch
            }
            JarvisInCallService.setSpeakerphoneRoute(true)
            silentRecorder.reassertCallSpeakerRouting()
            startActiveBidirectionalConversationLoop()
        }
    }

    fun letJarvisHandleActiveIncomingCall(): AutonomousCallRuntimeState {
        takenOverByUserFlag.set(false)
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        val cur = _runtimeState.value
        val caller = cur.callerName.ifEmpty { "Incoming Caller" }
        val number = cur.phoneNumber.ifEmpty { "Unknown Number" }

        isCallRingingOrActiveFlag.set(true)
        acquireCallWakeLock()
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
        ringCountdownJob?.cancel()
        ringCountdownJob = null
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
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

        JarvisInCallService.setSpeakerphoneRoute(false, forceEvenWithHeadset = true)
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
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null
        activeCallWatchdogJob?.cancel()
        activeCallWatchdogJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.abortAllActiveCallWork()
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

    fun onInCallServiceStateChanged(
        telecomCallState: Int,
        handleNumber: String,
        disconnectCauseCode: Int,
        isOutgoing: Boolean = false
    ) {
        val cleanHandle = handleNumber.trim()
        when (telecomCallState) {
            Call.STATE_DIALING, Call.STATE_CONNECTING -> {
                isCallRingingOrActiveFlag.set(true)
                val cur = _runtimeState.value
                if (cur.stage != AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE) {
                    val resolvedName = if (cur.callerName.isNotEmpty() && cur.callerName != "Unknown Caller") {
                        cur.callerName
                    } else if (cleanHandle.isNotEmpty()) {
                        resolveContactDisplayName(cleanHandle)
                    } else {
                        cur.callerName
                    }
                    emitRuntimeState(
                        cur.copy(
                            direction = if (isOutgoing) "OUTBOUND" else cur.direction,
                            stage = AutonomousCallLifecycleStage.DIALING,
                            aiActivityState = "WAITING_FOR_ANSWER",
                            callerName = resolvedName,
                            phoneNumber = cur.phoneNumber.ifEmpty { cleanHandle }
                        )
                    )
                }
            }
            Call.STATE_RINGING -> {
                isCallRingingOrActiveFlag.set(true)
                if (!isOutgoing) {
                    handleIncomingRinging(cleanHandle.ifEmpty { null })
                } else if (_runtimeState.value.direction == "OUTBOUND" && !conversationLoopStartedFlag.get()) {
                    emitRuntimeState(
                        _runtimeState.value.copy(
                            stage = AutonomousCallLifecycleStage.RINGING,
                            aiActivityState = "WAITING_FOR_ANSWER"
                        )
                    )
                }
            }
            Call.STATE_ACTIVE -> {
                isCallRingingOrActiveFlag.set(true)
                val cur = _runtimeState.value
                if (cur.direction == "OUTBOUND") {
                    onTrueOutboundCallConnected("telecom_state_active")
                } else if (!autoAnsweredOrDialedByJarvis.get() &&
                    cur.stage != AutonomousCallLifecycleStage.AUTO_ANSWERING &&
                    cur.stage != AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING &&
                    cur.stage != AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE &&
                    (autoAnswerInitiatedAtMs == 0L || System.currentTimeMillis() - autoAnswerInitiatedAtMs > 4_000L)
                ) {
                    // User answered manually from JarvisInCallActivity or system dialer
                    takenOverByUserFlag.set(true)
                    ringCountdownJob?.cancel()
                    ringCountdownJob = null
                    emitRuntimeState(
                        cur.copy(
                            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
                            aiActivityState = "USER_CONTROL",
                            isTakenOverByUser = true,
                            countdownRemainingSec = 0
                        )
                    )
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
                    // CRITICAL FIX: On Android, CALL_STATE_OFFHOOK fires the INSTANT dialing begins!
                    // DO NOT start talking here! Stay silent in RINGING / WAITING_FOR_ANSWER while
                    // startOutboundTrueConnectWatcher() verifies real call pickup.
                    if (!conversationLoopStartedFlag.get()) {
                        emitRuntimeState(
                            _runtimeState.value.copy(
                                stage = AutonomousCallLifecycleStage.RINGING,
                                aiActivityState = "WAITING_FOR_ANSWER"
                            )
                        )
                    }
                } else if (!autoAnsweredOrDialedByJarvis.get() &&
                    _runtimeState.value.stage != AutonomousCallLifecycleStage.AUTO_ANSWERING &&
                    _runtimeState.value.stage != AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING &&
                    _runtimeState.value.stage != AutonomousCallLifecycleStage.AI_CONVERSATION_ACTIVE &&
                    (autoAnswerInitiatedAtMs == 0L || System.currentTimeMillis() - autoAnswerInitiatedAtMs > 4_000L)
                ) {
                    // User manually answered incoming call before countdown expired
                    takenOverByUserFlag.set(true)
                    ringCountdownJob?.cancel()
                    ringCountdownJob = null
                    emitRuntimeState(
                        _runtimeState.value.copy(
                            stage = AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER,
                            aiActivityState = "USER_CONTROL",
                            isTakenOverByUser = true,
                            countdownRemainingSec = 0
                        )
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
                emitRuntimeState(
                    currentSnap.copy(
                        callerName = resolvedName,
                        phoneNumber = geo.normalizedNumber.ifEmpty { incomingTrimmed },
                        telecomCircle = geo.telecomCircle,
                        preSetLanguage = geo.languageCode,
                        preSetLanguageLabel = geo.languageLabel,
                        detectedLanguage = geo.languageCode,
                        detectedLanguageLabel = geo.languageLabel,
                        resolutionSource = geo.resolutionSource
                    )
                )
            }
            return
        }

        val cfg = configRepo.currentConfig
        intelligencePipeline.resetAbortState()
        ringCountdownJob?.cancel()
        outboundConnectWatcherJob?.cancel()
        activeCallWatchdogJob?.cancel()
        autoAnsweredOrDialedByJarvis.set(false)
        takenOverByUserFlag.set(false)
        conversationLoopStartedFlag.set(false)
        sessionFinalizedFlag.set(false)
        autoAnswerInitiatedAtMs = 0L
        savedRecordingBeforeTakeover = null
        transcriptList.clear()
        activeCallStartedAtMs = System.currentTimeMillis()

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
        emitRuntimeState(
            AutonomousCallRuntimeState(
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
                callStartedAtMs = activeCallStartedAtMs
            )
        )

        if (!cfg.effectiveCallAssistantActive) {
            return
        }

        acquireCallWakeLock()
        JarvisAutonomousCallService.ensureRunning(appContext)
        startActiveCallWatchdogJob()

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
            executePreAnswerSilentRecordAndPickup(
                latest.callerName.ifEmpty { resolvedName },
                latest.phoneNumber.ifEmpty { geo.normalizedNumber.ifEmpty { cleanNumber } },
                latest.simSlot
            )
        }
    }

    private fun hasConfirmedAnsweredSignal(): Boolean {
        if (isDeviceOffHook()) return true
        if (JarvisNotificationListenerService.hasRecentCallConnectedSignal(activeCallStartedAtMs)) return true
        return try {
            JarvisAccessibilityService.getInstance()?.inspectNativeDialerCallState()?.state == "CONNECTED_TIMER"
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun waitForOffHookConfirmation(maxWaitMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
                return false
            }
            if (hasConfirmedAnsweredSignal()) {
                return true
            }
            delay(100L)
        }
        return hasConfirmedAnsweredSignal()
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

        acquireCallWakeLock()
        wakeScreenBrieflyForCallPickup()
        JarvisAutonomousCallService.ensureRunning(appContext)
        JarvisVoiceService.setPhoneCallActive(appContext, true)
        delay(180L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            return
        }

        autoAnswerInitiatedAtMs = System.currentTimeMillis()
        autoAnsweredOrDialedByJarvis.set(true)
        emitRuntimeState(
            _runtimeState.value.copy(
                stage = AutonomousCallLifecycleStage.AUTO_ANSWERING,
                countdownRemainingSec = 0,
                voiceDiagnosticMessage = ""
            )
        )

        // 5-Tier Hybrid Auto-Answer (up to 2 passes so lockscreen wake animation never defeats pickup):
        // Tier 0: OS Telecom InCallService (100% deterministic when Default Phone App role is granted)
        var pickedUp = false
        if (JarvisInCallService.acceptActiveRingingCall()) {
            pickedUp = waitForOffHookConfirmation(1_000L)
        }
        // Tier 1: TelecomManager.acceptRingingCall()
        if (!pickedUp && isCallRingingOrActiveFlag.get() && !takenOverByUserFlag.get()) {
            if (acceptIncomingCallProgrammatically()) {
                pickedUp = waitForOffHookConfirmation(1_150L)
            }
        }
        // Tier 2..4 with 2 rapid passes (Pass 2 catches Motorola/Google Dialer lockscreen after wake settles)
        var pass = 1
        while (!pickedUp && pass <= 2 && isCallRingingOrActiveFlag.get() && !takenOverByUserFlag.get()) {
            if (pass == 2) {
                delay(280L)
            }
            // Tier 2: NotificationListener CallStyle / Notification Answer PendingIntent
            if (!pickedUp && isCallRingingOrActiveFlag.get() && !takenOverByUserFlag.get()) {
                if (JarvisNotificationListenerService.triggerIncomingCallAnswerAction()) {
                    pickedUp = waitForOffHookConfirmation(1_050L)
                }
            }
            // Tier 3: Accessibility Service tap across Dialer & SystemUI Answer buttons
            if (!pickedUp && isCallRingingOrActiveFlag.get() && !takenOverByUserFlag.get()) {
                if (JarvisAccessibilityService.getInstance()?.tapNativeIncomingAnswerButton() == true) {
                    pickedUp = waitForOffHookConfirmation(1_150L)
                }
            }
            // Tier 4: Accessibility lockscreen upward swipe gesture on incoming puck (Motorola / Google Dialer)
            if (!pickedUp && isCallRingingOrActiveFlag.get() && !takenOverByUserFlag.get()) {
                if (JarvisAccessibilityService.getInstance()?.swipeUpToAnswerIncomingCall() == true) {
                    pickedUp = waitForOffHookConfirmation(1_150L)
                }
            }
            pass++
        }

        // Confirm call actually connected before starting speech so JARVIS never talks into a ringing phone
        if (!pickedUp) {
            pickedUp = waitForOffHookConfirmation(850L)
        }
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            handleCallEndedOrMissed("COMPLETED")
            return
        }
        if (!pickedUp && !isDeviceOffHookOrRinging()) {
            handleCallEndedOrMissed("COMPLETED")
            return
        }
        if (!pickedUp && !hasConfirmedAnsweredSignal()) {
            autoAnswerInitiatedAtMs = 0L
            autoAnsweredOrDialedByJarvis.set(false)
            JarvisVoiceService.setPhoneCallActive(appContext, false)
            emitRuntimeState(
                _runtimeState.value.copy(
                    stage = AutonomousCallLifecycleStage.INCOMING_RINGING,
                    aiActivityState = "WAITING_FOR_ANSWER",
                    countdownRemainingSec = 0,
                    voiceDiagnosticMessage = "Dialer blocked lockscreen auto-answer. Enable Default Phone App role in Permissions for guaranteed pickup."
                )
            )
            return
        }
        delay(260L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            handleCallEndedOrMissed("COMPLETED")
            return
        }

        emitRuntimeState(
            _runtimeState.value.copy(
                stage = AutonomousCallLifecycleStage.PRE_ANSWER_SILENT_RECORDING
            )
        )
        val recorderStarted = silentRecorder.startPreAnswerRecording(phoneNumber)
        JarvisInCallService.setSpeakerphoneRoute(true)
        silentRecorder.reassertCallSpeakerRouting()
        emitRuntimeState(
            _runtimeState.value.copy(
                isSilentRecordingActive = recorderStarted,
                speakerphoneActive = true,
                voiceDiagnosticMessage = ""
            )
        )
        delay(280L)
        if (!isCallRingingOrActiveFlag.get() || takenOverByUserFlag.get()) {
            handleCallEndedOrMissed("COMPLETED")
            return
        }
        JarvisInCallService.setSpeakerphoneRoute(true)
        silentRecorder.reassertCallSpeakerRouting()
        startActiveCallWatchdogJob()

        if (!conversationLoopStartedFlag.getAndSet(true)) {
            startActiveBidirectionalConversationLoop()
        }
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
        outboundConnectWatcherJob?.cancel()
        outboundConnectWatcherJob = null
        activeCallWatchdogJob?.cancel()
        activeCallWatchdogJob = null
        conversationSessionJob?.cancel()
        conversationSessionJob = null
        intelligencePipeline.abortAllActiveCallWork()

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
            val cfg = configRepo.currentConfig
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
            val callerNotes = turnsSnapshot.filter { it.speaker == "CALLER" }.joinToString(" | ") { it.text }
            val immediateSummary = when (callOutcome) {
                "NO_ANSWER_35S" -> "Outgoing AI call to $safeCaller (${current.telecomCircle}) rang with no answer."
                "BUSY" -> "Line was busy for $safeCaller (${current.telecomCircle})."
                "REJECTED" -> "Call was declined by $safeCaller."
                else -> if (current.direction.equals("OUTBOUND", ignoreCase = true)) {
                    "Completed outgoing AI call to $safeCaller (${current.telecomCircle}) regarding: ${current.conversationGoal.ifEmpty { "user request" }}."
                } else {
                    "Handled incoming call from $safeCaller (${current.telecomCircle}).${if (callerNotes.isNotEmpty()) " Caller message: $callerNotes" else ""}"
                }
            }
            val immediateActions = if (callerNotes.isNotEmpty()) {
                listOf("Review recorded audio with $safeCaller (${current.phoneNumber})", "Caller note: $callerNotes")
            } else {
                listOf("Play recorded call audio from $safeCaller (${current.phoneNumber})")
            }

            val entity = CallRecordingEntity(
                id = 0L,
                direction = current.direction,
                callerName = safeCaller,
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
                summaryText = immediateSummary,
                actionItemsJson = JSONArray(immediateActions).toString(),
                transcriptJson = transcriptArr.toString(),
                callOutcome = callOutcome,
                isBriefed = false
            )
            val insertedId = database.insertCallRecording(entity)
            PostCallBriefingManager.getInstance(appContext).refreshUnbriefedQueue()

            emitRuntimeState(
                current.copy(
                    stage = AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED,
                    aiActivityState = "IDLE",
                    isSilentRecordingActive = false,
                    isTakenOverByUser = false,
                    speakerphoneActive = false,
                    lastRecordingPath = recResult.filePath,
                    summaryText = immediateSummary,
                    actionItems = immediateActions,
                    transcriptTurns = turnsSnapshot
                ),
                callEnded = true
            )

            // Enrich summary & action items via Cloud AI asynchronously without blocking call disconnect/UI teardown
            if (callOutcome == "COMPLETED" && turnsSnapshot.isNotEmpty() && insertedId > 0L) {
                scope.launch {
                    try {
                        val enriched = intelligencePipeline.generatePostCallStructuredBriefing(
                            config = cfg,
                            direction = current.direction,
                            callerName = safeCaller,
                            phoneNumber = current.phoneNumber,
                            telecomCircle = current.telecomCircle,
                            languageUsed = current.detectedLanguage,
                            conversationGoal = current.conversationGoal,
                            transcriptTurns = turnsSnapshot,
                            callOutcome = callOutcome
                        )
                        if (enriched.summaryText.isNotBlank()) {
                            database.updateCallBriefing(
                                id = insertedId,
                                summaryText = enriched.summaryText,
                                actionItemsJson = JSONArray(enriched.actionItems).toString()
                            )
                            PostCallBriefingManager.getInstance(appContext).refreshUnbriefedQueue()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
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
        // Tier 0: OS Telecom InCallService deterministic disconnect
        if (JarvisInCallService.disconnectActiveCall()) {
            return true
        }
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
        val endedByNotif = try {
            JarvisNotificationListenerService.triggerIncomingOrOngoingCallEndAction()
        } catch (_: Exception) {
            false
        }
        if (endedByNotif) return true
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
