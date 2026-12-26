package com.jarvis.assistant.voice

import android.util.Base64
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.vision.ScreenVisionGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

interface GeminiLiveCallbacks {
    fun onStateChanged(state: LiveConnectionState, detail: String = "")
    fun onAudioOutput(pcm24kBytes: ByteArray)
    fun onAudioOutputWithEpoch(pcm24kBytes: ByteArray, turnEpoch: Long) {
        onAudioOutput(pcm24kBytes)
    }
    fun onNewAssistantTurnStarted(turnEpoch: Long) {}
    fun onBargeInInterrupted()
    fun onUserTranscript(text: String)
    fun onAssistantTranscript(text: String, turnComplete: Boolean)
    fun onInternalEmotionSignal(userEmotion: String?, modelEmotion: String?) {}
    suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject
}

/**
 * Pure-Kotlin OkHttp WebSocket client for Gemini Live (`BidiGenerateContent`).
 * Implements a finite connection state machine:
 * - Immediate `AUTH_ERROR` on empty/short/401/403 API keys (zero infinite reconnect loops).
 * - Immediate `QUOTA_ERROR` on 429 / RESOURCE_EXHAUSTED responses.
 * - Dynamic `ListModels` (`bidiGenerateContent`) resolution & automatic per-model `v1alpha` -> `v1beta`
 *   fallback + candidate cascade via [GeminiModelResolver].
 * - Bounded exponential backoff (`1s -> 2s -> 4s -> 8s`, max 4 attempts) for transient network drops, transitioning to `NETWORK_ERROR`.
 */
class GeminiLiveClient(
    private val callbacks: GeminiLiveCallbacks,
    private val infiniteReconnectForCall: Boolean = false,
    private val wsUrlOverride: String? = null,
    private val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    private val appContext: android.content.Context? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class PendingVideoFrame(
        val payload: String,
        val generationId: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wsWriterExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JarvisLiveWsWriter").apply { isDaemon = true }
    }
    private val wsWriteDispatcher = wsWriterExecutor.asCoroutineDispatcher()
    private val prioritySendChannel = Channel<String>(capacity = 128)
    private val audioSendChannel = Channel<String>(
        capacity = 48,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val latestVideoFrame = AtomicReference<PendingVideoFrame?>(null)
    private val writerWakeSignal = Channel<Unit>(Channel.CONFLATED)

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val intentionallyClosed = AtomicBoolean(true)
    private val setupComplete = AtomicBoolean(false)
    private val currentlyInSpeakingState = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)
    private val modelCandidateIndex = AtomicInteger(0)
    private val socketGeneration = AtomicLong(0L)
    private val socketLifecycleLock = Any()
    private var reconnectJob: Job? = null

    @Volatile
    private var activeApiKey: String = ""

    @Volatile
    private var activeSystemInstruction: String = ""

    @Volatile
    private var activeFunctionDeclarations: JSONArray = JSONArray()

    @Volatile
    private var activeWebSearchEnabled: Boolean = true

    @Volatile
    private var activeVoiceName: String = AssistantPersonality.LIVE_VOICE_NAME

    private val affectiveDialogEnabledForSession = AtomicBoolean(true)
    private val triedCompatOnCurrentCandidate = AtomicBoolean(false)
    private val compatFallbackPassStarted = AtomicBoolean(false)
    private val didForceRefreshOnReject = AtomicBoolean(false)
    private val whispersDisabledForSession = AtomicBoolean(false)
    private val lastWhisperSentAtMs = AtomicLong(0L)
    private val lastSpeechDetectedAtMs = AtomicLong(0L)
    private val serverAudioTurnEpoch = AtomicLong(1L)
    private data class TrackedClientFrame(
        val index: Long,
        val payload: String
    )

    private val replayQueueLock = Any()
    private val trackedReplayQueue = ArrayDeque<TrackedClientFrame>()
    private val nextClientMessageIndex = AtomicLong(1L)

    @Volatile
    internal var latestResumptionHandle: String? = null
        private set

    @Volatile
    private var latestResumptionHandleAtMs: Long = 0L

    private val activeToolJobs = ConcurrentHashMap<String, Pair<Long, Job>>()
    private val cancelledToolCallIds = ConcurrentHashMap.newKeySet<String>()

    private val wasResumingWithHandleOnCurrentSocket = AtomicBoolean(false)

    // Wave 6A-1 Live resilience:
    // - Post-1011 silent-freeze fix: replay in-flight spoken prompt via realtimeInput.text on setupComplete
    // - 2x consecutive 1011 failover to next healthy Live model
    // - In-flight toolCall audio gate (<= 1.5s) preventing realtimeInput.audio colliding with open toolCall
    private val pendingUnspokenLivePrompt = AtomicReference<String?>(null)
    private val consecutive1011Count = AtomicInteger(0)
    private val inFlightToolCallCount = AtomicInteger(0)
    private val toolAudioGateOpenedAtMs = AtomicLong(0L)

    // Wave 4.5: Poisoned-session & silent-turn auto-heal circuit breaker (max 2 / 60s)
    private val poisonedRecoveryTimestamps = ArrayDeque<Long>()
    private val currentTurnHasAudio = AtomicBoolean(false)
    private val currentTurnPoisoned = AtomicBoolean(false)
    private var silentTurnWatchdogJob: Job? = null
    private val recoveryLock = Any()

    // V6 Override #2: Track individual stripped optional fields on 1007/1008 without crash-looping
    private val strippedOptionalSetupFields = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val optionalFieldStripAttempts = AtomicInteger(0)
    private val gapOpenerSentForCurrentConnection = AtomicBoolean(false)
    private val pendingTurnBoundaryWhispers = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile
    private var lastLiveSessionEndedAtMs: Long = 0L
    private val resolvedLiveCandidates = AtomicReference<List<LiveModelCandidate>>(
        GeminiModelResolver.fallbackLiveCandidatesForInit()
    )

    @Volatile
    var onSessionResumedCallback: (() -> Unit)? = null

    @Volatile
    var onGapAwareSessionOpenerCallback: ((opener: String, gapMs: Long) -> Unit)? = null

    @Volatile
    var sessionLanguageProvider: (() -> com.jarvis.assistant.data.AssistantLanguage)? = null

    @Volatile
    var isWingmanActiveProvider: (() -> Boolean)? = null

    /** Fired immediately when server sends `toolCallCancellation` so active Android/PC jobs abort cleanly. */
    @Volatile
    var onToolCallCancelledCallback: ((cancelledIds: List<String>) -> Unit)? = null

    /** Fired once if any tool call runs >2.5s without returning so eyes-free/elderly users never hear dead silence. */
    @Volatile
    var onToolProgressHeartbeatCallback: ((toolName: String) -> Unit)? = null

    val isAffectiveDialogEnabled: Boolean
        get() = affectiveDialogEnabledForSession.get() &&
            !triedCompatOnCurrentCandidate.get() &&
            !compatFallbackPassStarted.get() &&
            !strippedOptionalSetupFields.contains(OPT_FIELD_AFFECTIVE)

    val isModelSpeaking: Boolean
        get() = currentlyInSpeakingState.get()

    init {
        startPriorityWriterLoop()
    }

    private fun startPriorityWriterLoop() {
        scope.launch(wsWriteDispatcher) {
            while (isActive) {
                var didSend = false

                // 1. Always drain control/toolResponse/clientContent turns first (once setupComplete)
                if (setupComplete.get() && !intentionallyClosed.get()) {
                    while (true) {
                        val priorityPayload = prioritySendChannel.tryReceive().getOrNull() ?: break
                        didSend = true
                        if (setupComplete.get() && !intentionallyClosed.get()) {
                            runCatching { webSocket?.send(priorityPayload) }
                        }
                    }

                    // 2. Drain live PCM audio while yielding immediately if a high-priority payload arrives
                    //    AND pausing audio emission during the <= 1.5s in-flight toolCall -> toolResponse window
                    //    (prevents server-side WS 1011 disconnects caused by audio colliding with open toolCalls).
                    var audioBatchCount = 0
                    while (audioBatchCount < 6 && !isToolAudioGateActive()) {
                        val preempt = prioritySendChannel.tryReceive().getOrNull()
                        if (preempt != null) {
                            didSend = true
                            if (setupComplete.get() && !intentionallyClosed.get()) {
                                runCatching { webSocket?.send(preempt) }
                            }
                            continue
                        }
                        val audioPayload = audioSendChannel.tryReceive().getOrNull() ?: break
                        didSend = true
                        audioBatchCount++
                        if (setupComplete.get() && !intentionallyClosed.get()) {
                            runCatching { webSocket?.send(audioPayload) }
                        }
                    }

                    // 3. Drain any newly arrived priority messages before dispatching lowest-priority video frame
                    while (true) {
                        val priorityPayload = prioritySendChannel.tryReceive().getOrNull() ?: break
                        didSend = true
                        if (setupComplete.get() && !intentionallyClosed.get()) {
                            runCatching { webSocket?.send(priorityPayload) }
                        }
                    }
                }

                // 4. Lowest priority: emit only the freshest non-paused, current-generation video frame
                val frame = latestVideoFrame.getAndSet(null)
                if (frame != null &&
                    setupComplete.get() &&
                    !intentionallyClosed.get() &&
                    !ScreenVisionGate.isPaused() &&
                    frame.generationId == ScreenVisionGate.currentGeneration()
                ) {
                    didSend = true
                    runCatching { webSocket?.send(frame.payload) }
                }

                if (!didSend) {
                    writerWakeSignal.receive()
                }
            }
        }
    }

    private fun clearOutboundQueues() {
        latestVideoFrame.set(null)
        while (prioritySendChannel.tryReceive().isSuccess) {
        }
        while (audioSendChannel.tryReceive().isSuccess) {
        }
    }

    private fun cancelInFlightToolCalls(ids: Collection<String>? = null) {
        val targets = ids?.toList() ?: activeToolJobs.keys.toList()
        for (id in targets) {
            if (id.isBlank()) continue
            if (cancelledToolCallIds.size > 256) cancelledToolCallIds.clear()
            cancelledToolCallIds.add(id)
            activeToolJobs.remove(id)?.second?.cancel()
        }
    }

    private fun getValidResumptionHandle(): String? {
        val handle = latestResumptionHandle?.trim().orEmpty()
        if (handle.isEmpty()) return null
        val savedAt = latestResumptionHandleAtMs
        if (savedAt > 0L && (clockMs() - savedAt) >= RESUMPTION_HANDLE_MAX_AGE_MS) {
            latestResumptionHandle = null
            latestResumptionHandleAtMs = 0L
            return null
        }
        return handle
    }

    private fun clearReplayTrackingState() {
        synchronized(replayQueueLock) {
            trackedReplayQueue.clear()
        }
        nextClientMessageIndex.set(1L)
        latestResumptionHandle = null
        latestResumptionHandleAtMs = 0L
        wasResumingWithHandleOnCurrentSocket.set(false)
        cancelInFlightToolCalls(null)
        cancelledToolCallIds.clear()
    }

    private fun enqueueTrackedStructuredFrame(payloadJson: String): Boolean {
        val index = nextClientMessageIndex.getAndIncrement()
        synchronized(replayQueueLock) {
            trackedReplayQueue.addLast(TrackedClientFrame(index = index, payload = payloadJson))
            while (trackedReplayQueue.size > MAX_REPLAY_QUEUE_SIZE) {
                trackedReplayQueue.removeFirst()
            }
        }
        if (!setupComplete.get() || webSocket == null) {
            return true
        }
        val sent = prioritySendChannel.trySend(payloadJson).isSuccess
        if (sent) {
            writerWakeSignal.trySend(Unit)
        }
        return sent
    }

    private fun pruneReplayQueueUpTo(lastConsumedIndex: Long) {
        if (lastConsumedIndex < 0L) return
        synchronized(replayQueueLock) {
            while (trackedReplayQueue.isNotEmpty() && trackedReplayQueue.first().index <= lastConsumedIndex) {
                trackedReplayQueue.removeFirst()
            }
        }
    }

    private fun flushUnackedReplayQueueOnSetupComplete() {
        val framesToReplay: List<String> = synchronized(replayQueueLock) {
            trackedReplayQueue.map { it.payload }
        }
        if (framesToReplay.isEmpty()) return
        framesToReplay.forEach { payload ->
            prioritySendChannel.trySend(payload)
        }
        writerWakeSignal.trySend(Unit)
    }

    internal fun replayQueueSizeForTest(): Int = synchronized(replayQueueLock) { trackedReplayQueue.size }

    internal fun optionalFieldStripAttemptsForTest(): Int = optionalFieldStripAttempts.get()

    internal fun markSetupCompleteForTest(complete: Boolean) {
        setupComplete.set(complete)
        if (complete) {
            optionalFieldStripAttempts.set(0)
        }
    }

    internal fun setLastSessionEndedAtMsForTest(timestampMs: Long) {
        lastLiveSessionEndedAtMs = timestampMs
    }

    internal fun getLastSpeechDetectedAtMsForTest(): Long = lastSpeechDetectedAtMs.get()

    fun markUserSpeechDetected(timestampMs: Long = clockMs()) {
        if (timestampMs > 0L) {
            lastSpeechDetectedAtMs.set(timestampMs)
        }
    }

    val isSetupComplete: Boolean
        get() = setupComplete.get()

    val currentReconnectAttempt: Int
        get() = reconnectAttempts.get()

    fun connect(
        apiKey: String,
        systemInstruction: String,
        functionDeclarations: JSONArray = JSONArray(),
        webSearchEnabled: Boolean = true,
        visionEnabled: Boolean = false,
        voiceName: String = AssistantPersonality.LIVE_VOICE_NAME,
        enableAffectiveDialog: Boolean = false
    ) {
        val cleanKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            intentionallyClosed.set(true)
            setupComplete.set(false)
            reconnectJob?.cancel()
            callbacks.onStateChanged(
                LiveConnectionState.AUTH_ERROR,
                "Gemini API key required. Tap to configure in Settings."
            )
            return
        }

        activeApiKey = cleanKey
        activeSystemInstruction = systemInstruction
        activeFunctionDeclarations = functionDeclarations
        activeWebSearchEnabled = webSearchEnabled
        activeVoiceName = AssistantPersonality.sanitizePrebuiltVoiceName(voiceName)
        affectiveDialogEnabledForSession.set(enableAffectiveDialog)
        triedCompatOnCurrentCandidate.set(false)
        compatFallbackPassStarted.set(false)
        didForceRefreshOnReject.set(false)
        whispersDisabledForSession.set(false)
        lastWhisperSentAtMs.set(0L)
        lastSpeechDetectedAtMs.set(0L)
        serverAudioTurnEpoch.set(1L)
        strippedOptionalSetupFields.clear()
        optionalFieldStripAttempts.set(0)
        gapOpenerSentForCurrentConnection.set(false)
        pendingTurnBoundaryWhispers.clear()
        clearReplayTrackingState()
        intentionallyClosed.set(false)
        setupComplete.set(false)
        reconnectAttempts.set(0)
        modelCandidateIndex.set(0)
        reconnectJob?.cancel()

        if (!wsUrlOverride.isNullOrBlank()) {
            resolvedLiveCandidates.set(GeminiModelResolver.fallbackLiveCandidatesForInit())
            openSocketInternal()
        } else {
            callbacks.onStateChanged(LiveConnectionState.CONNECTING, "Resolving Gemini Live model...")
            val resolveGen = socketGeneration.incrementAndGet()
            scope.launch {
                val resolved = runCatching {
                    GeminiModelResolver.resolveLiveCandidates(appContext, cleanKey)
                }.getOrDefault(emptyList())
                if (intentionallyClosed.get() || resolveGen != socketGeneration.get()) return@launch
                if (resolved.isNotEmpty()) {
                    resolvedLiveCandidates.set(resolved)
                }
                openSocketInternal()
            }
        }
    }

    fun disconnect() {
        val activeWs: WebSocket?
        val wasActiveSession: Boolean
        synchronized(socketLifecycleLock) {
            wasActiveSession = !intentionallyClosed.get() && (setupComplete.get() || webSocket != null)
            intentionallyClosed.set(true)
            socketGeneration.incrementAndGet()
            setupComplete.set(false)
            currentlyInSpeakingState.set(false)
            if (wasActiveSession) {
                lastLiveSessionEndedAtMs = clockMs()
            }
            lastSpeechDetectedAtMs.set(0L)
            optionalFieldStripAttempts.set(0)
            gapOpenerSentForCurrentConnection.set(false)
            reconnectJob?.cancel()
            reconnectJob = null
            silentTurnWatchdogJob?.cancel()
            silentTurnWatchdogJob = null
            pendingTurnBoundaryWhispers.clear()
            clearOutboundQueues()
            clearReplayTrackingState()
            resetToolAudioGate()
            resetConsecutive1011Count()
            pendingUnspokenLivePrompt.set(null)
            activeWs = webSocket
            webSocket = null
        }
        try {
            activeWs?.close(1000, "User ended session")
        } catch (e: Exception) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "WebSocket close exception",
                e
            )
        }
        try {
            activeWs?.cancel()
        } catch (e: Exception) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "WebSocket cancel exception",
                e
            )
        }
        okHttp.dispatcher.cancelAll()
        okHttp.connectionPool.evictAll()
        callbacks.onStateChanged(LiveConnectionState.IDLE)
    }

    /**
     * Atomically clears stale Live session state after an API key swap so the next Live
     * connection starts fresh with the new key (no stale resumption handle, replay queue,
     * poisoned recovery budget, or disabled-whisper latch).
     */
    fun resetForNewApiKey() {
        val activeWs: WebSocket?
        synchronized(socketLifecycleLock) {
            intentionallyClosed.set(true)
            socketGeneration.incrementAndGet()
            setupComplete.set(false)
            currentlyInSpeakingState.set(false)
            reconnectAttempts.set(0)
            modelCandidateIndex.set(0)
            reconnectJob?.cancel()
            reconnectJob = null
            silentTurnWatchdogJob?.cancel()
            silentTurnWatchdogJob = null
            affectiveDialogEnabledForSession.set(false)
            triedCompatOnCurrentCandidate.set(false)
            compatFallbackPassStarted.set(false)
            didForceRefreshOnReject.set(false)
            whispersDisabledForSession.set(false)
            lastSpeechDetectedAtMs.set(0L)
            strippedOptionalSetupFields.clear()
            optionalFieldStripAttempts.set(0)
            gapOpenerSentForCurrentConnection.set(false)
            pendingTurnBoundaryWhispers.clear()
            currentTurnHasAudio.set(false)
            currentTurnPoisoned.set(false)
            synchronized(recoveryLock) {
                poisonedRecoveryTimestamps.clear()
            }
            clearOutboundQueues()
            clearReplayTrackingState()
            activeWs = webSocket
            webSocket = null
        }
        runCatching { activeWs?.close(1000, "API key updated") }
        runCatching { activeWs?.cancel() }
        runCatching { okHttp.dispatcher.cancelAll() }
        runCatching { okHttp.connectionPool.evictAll() }
        resolvedLiveCandidates.set(GeminiModelResolver.fallbackLiveCandidatesForInit())
        callbacks.onStateChanged(LiveConnectionState.IDLE)
    }

    fun shutdown() {
        disconnect()
        scope.cancel()
        runCatching { prioritySendChannel.close() }
        runCatching { audioSendChannel.close() }
        runCatching { writerWakeSignal.close() }
        runCatching { wsWriterExecutor.shutdownNow() }
        runCatching {
            okHttp.dispatcher.cancelAll()
            okHttp.connectionPool.evictAll()
            okHttp.dispatcher.executorService.shutdown()
            if (!okHttp.dispatcher.executorService.awaitTermination(500, TimeUnit.MILLISECONDS)) {
                okHttp.dispatcher.executorService.shutdownNow()
                okHttp.dispatcher.executorService.awaitTermination(250, TimeUnit.MILLISECONDS)
            }
            okHttp.connectionPool.evictAll()
        }
    }

    fun sendPcmAudioChunk(pcm16kMono: ByteArray) {
        if (!setupComplete.get() || intentionallyClosed.get() || pcm16kMono.isEmpty()) return
        if (webSocket == null) return
        val b64 = Base64.encodeToString(pcm16kMono, Base64.NO_WRAP)
        val payload = buildRealtimeAudioPayload(b64)
        audioSendChannel.trySend(payload.toString())
        writerWakeSignal.trySend(Unit)
    }

    fun sendVisionJpegFrame(base64Jpeg: String) {
        if (!setupComplete.get() || intentionallyClosed.get() || base64Jpeg.isBlank()) return
        if (ScreenVisionGate.isPaused()) return
        if (webSocket == null) return
        val generation = ScreenVisionGate.currentGeneration()
        val payload = buildRealtimeImagePayload(base64Jpeg)
        if (!ScreenVisionGate.isPaused() && generation == ScreenVisionGate.currentGeneration()) {
            latestVideoFrame.set(PendingVideoFrame(payload.toString(), generation))
            writerWakeSignal.trySend(Unit)
        }
    }

    fun sendUserTextTurn(text: String) {
        if (intentionallyClosed.get() || text.isBlank()) return
        val payload = JSONObject().apply {
            put(
                "clientContent",
                JSONObject().apply {
                    put(
                        "turns",
                        JSONArray().put(
                            JSONObject().apply {
                                put("role", "user")
                                put("parts", JSONArray().put(JSONObject().put("text", text)))
                            }
                        )
                    )
                    put("turnComplete", true)
                }
            )
        }
        enqueueTrackedStructuredFrame(payload.toString())
    }

    /**
     * Universal async update injection via `realtimeInput.text` (supported across Gemini 2.5 and 3.x Live models).
     * Never collides with `clientContent` turn state or triggers WS-1007 mid-stream disconnects.
     */
    fun sendRealtimeText(text: String): Boolean {
        val clean = text.trim()
        if (intentionallyClosed.get() || clean.isEmpty()) return false
        if (!setupComplete.get()) {
            // Preserve in-flight prompt for automatic replay right after setupComplete
            pendingUnspokenLivePrompt.set(clean)
            return true
        }
        val payload = buildRealtimeTextPayload(clean)
        val sent = prioritySendChannel.trySend(payload.toString()).isSuccess
        if (sent) {
            writerWakeSignal.trySend(Unit)
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                event = "REALTIME_TEXT_SENT",
                message = "Dispatched realtimeInput.text (${clean.length} chars)"
            )
        }
        return sent
    }

    /** Stores a concise prompt to replay via `realtimeInput.text` once `setupComplete` arrives after reconnect/1011. */
    fun setPendingUnspokenLivePrompt(prompt: String?) {
        pendingUnspokenLivePrompt.set(prompt?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun consumePendingUnspokenLivePrompt(): String? =
        pendingUnspokenLivePrompt.getAndSet(null)

    internal fun openToolAudioGate(nowMs: Long = clockMs()) {
        val count = inFlightToolCallCount.incrementAndGet()
        if (count == 1) {
            toolAudioGateOpenedAtMs.set(nowMs)
        }
    }

    internal fun closeToolAudioGate() {
        val remaining = inFlightToolCallCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (remaining == 0) {
            toolAudioGateOpenedAtMs.set(0L)
            writerWakeSignal.trySend(Unit)
        }
    }

    internal fun resetToolAudioGate() {
        inFlightToolCallCount.set(0)
        toolAudioGateOpenedAtMs.set(0L)
    }

    internal fun isToolAudioGateActive(nowMs: Long = clockMs()): Boolean {
        if (inFlightToolCallCount.get() <= 0) return false
        val openedAt = toolAudioGateOpenedAtMs.get()
        if (openedAt <= 0L) return false
        val elapsed = (nowMs - openedAt).coerceAtLeast(0L)
        if (elapsed >= TOOL_AUDIO_GATE_MAX_MS) {
            return false
        }
        return true
    }

    internal fun record1011AndShouldFailover(): Boolean {
        return consecutive1011Count.incrementAndGet() >= CONSECUTIVE_1011_FAILOVER_THRESHOLD
    }

    internal fun resetConsecutive1011Count() {
        consecutive1011Count.set(0)
    }

    /**
     * Sends a lightweight, non-interrupting `clientContent` (`turnComplete = false`) status note
     * into an active Gemini Live session (e.g. when Web Search is toggled ON/OFF mid-call)
     * without tearing down the WebSocket or sending a forbidden duplicate `setup` frame.
     */
    fun sendSystemStatusUpdate(statusNote: String): Boolean {
        if (intentionallyClosed.get() || whispersDisabledForSession.get() || statusNote.isBlank()) return false
        if (!setupComplete.get() && latestResumptionHandle.isNullOrBlank()) return false
        val cleanedRaw = sanitizeInternalContextWhisper(statusNote)
        if (cleanedRaw.isBlank()) return false
        val safeNote = if (cleanedRaw.startsWith("[")) {
            cleanedRaw
        } else {
            "[INTERNAL_CONTEXT_DO_NOT_READ_ALOUD] $cleanedRaw"
        }
        if (shouldSuppressDuplicateWhisper(safeNote)) {
            return false
        }
        // Turn-safe guard: NEVER inject clientContent(turnComplete=false) mid-stream while
        // the model is actively speaking/streaming audio (prevents WS-1007 disconnects).
        if (currentlyInSpeakingState.get()) {
            while (pendingTurnBoundaryWhispers.size >= 3) {
                pendingTurnBoundaryWhispers.poll()
            }
            pendingTurnBoundaryWhispers.offer(safeNote)
            return true
        }
        return dispatchSafeStatusNoteNow(safeNote)
    }

    private fun dispatchSafeStatusNoteNow(safeNote: String): Boolean {
        if (intentionallyClosed.get() || whispersDisabledForSession.get() || safeNote.isBlank()) return false
        val payload = buildSystemStatusUpdatePayload(safeNote)
        val queued = enqueueTrackedStructuredFrame(payload.toString())
        if (queued) {
            lastWhisperSentAtMs.set(System.currentTimeMillis())
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordWhisperDeliveryOutcome(accepted = true)
        }
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveMidCallWhisper(
            whisperText = safeNote,
            sent = queued
        )
        return queued
    }

    private fun flushPendingTurnSafeStatusUpdates() {
        if (currentlyInSpeakingState.get() || intentionallyClosed.get() || whispersDisabledForSession.get()) return
        if (!setupComplete.get()) return
        while (true) {
            val next = pendingTurnBoundaryWhispers.poll() ?: break
            dispatchSafeStatusNoteNow(next)
        }
    }

    /**
     * Mid-call synthetic turn-boundary whispers are permanently purged to eliminate
     * extra `clientContent` turns, latency creep, and WS-1007 disconnects.
     */
    fun sendTurnBoundaryWhisper(@Suppress("UNUSED_PARAMETER") statusNote: String): Boolean {
        return false
    }

    fun notifyLocalBargeInInterrupt() {
        lastSpeechDetectedAtMs.set(clockMs())
        currentlyInSpeakingState.set(false)
    }

    /**
     * Explicit `realtimeInput.audioStreamEnd` dispatch so Gemini Live never hangs 10-40s
     * waiting on silence after mic pause or VAP SHIFT.
     */
    fun sendAudioStreamEnd(): Boolean {
        if (!setupComplete.get() || intentionallyClosed.get() || webSocket == null) return false
        val payload = buildAudioStreamEndPayload()
        val queued = prioritySendChannel.trySend(payload.toString()).isSuccess
        if (queued) {
            writerWakeSignal.trySend(Unit)
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordAudioStreamEndSent()
        }
        return queued
    }

    // Turn-boundary whisper flush permanently purged.

    private fun triggerPreemptiveGoAwayReconnect() {
        if (intentionallyClosed.get()) return
        setupComplete.set(false)
        currentlyInSpeakingState.set(false)
        reconnectJob?.cancel()
        reconnectAttempts.set(0)
        // Drop stale transient audio/video chunks while preserving latestResumptionHandle and trackedReplayQueue
        latestVideoFrame.set(null)
        while (audioSendChannel.tryReceive().isSuccess) {
        }
        while (prioritySendChannel.tryReceive().isSuccess) {
        }
        val oldWs = webSocket
        webSocket = null
        // Advance generation inside openSocketInternal BEFORE closing oldWs so old onClosed is ignored
        openSocketInternal(isResumptionReconnect = true)
        runCatching { oldWs?.close(1000, "GoAway clean resumption") }
    }

    /**
     * Wave 4.5 Poisoned-session / Silent-turn auto-heal (user decision: resume handle first,
     * then backup model lane; max 2 recoveries per 60s rolling window).
     * Returns true if a recovery action was triggered, false if blocked by circuit breaker.
     */
    internal fun triggerPoisonedSessionRecovery(reason: String, isSilentTurn: Boolean = false): Boolean {
        if (intentionallyClosed.get()) return false
        val now = clockMs()
        val shouldTryResumeHandle: Boolean
        synchronized(recoveryLock) {
            while (poisonedRecoveryTimestamps.isNotEmpty() && now - poisonedRecoveryTimestamps.first() > POISONED_RECOVERY_WINDOW_MS) {
                poisonedRecoveryTimestamps.removeFirst()
            }
            if (poisonedRecoveryTimestamps.size >= MAX_POISONED_RECOVERIES_PER_WINDOW) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Poisoned-session recovery circuit breaker open (2/60s): $reason"
                )
                return false
            }
            poisonedRecoveryTimestamps.addLast(now)
            shouldTryResumeHandle = poisonedRecoveryTimestamps.size == 1 && !latestResumptionHandle.isNullOrBlank()
        }
        if (isSilentTurn) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveSilentTurnRecovery()
        } else {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLivePoisonedSessionRecovery()
        }
        currentTurnHasAudio.set(false)
        currentTurnPoisoned.set(false)
        silentTurnWatchdogJob?.cancel()
        if (shouldTryResumeHandle) {
            // Attempt 1: Resume handle first
            triggerPreemptiveGoAwayReconnect()
        } else {
            // Attempt 2: Clear handle and rotate to backup model lane
            latestResumptionHandle = null
            val candidates = resolvedLiveCandidates.get()
            if (candidates.size > 1) {
                val nextIdx = (modelCandidateIndex.get() + 1) % candidates.size
                modelCandidateIndex.set(nextIdx)
            }
            setupComplete.set(false)
            currentlyInSpeakingState.set(false)
            val oldWs = webSocket
            webSocket = null
            openSocketInternal(isResumptionReconnect = false)
            runCatching { oldWs?.close(1000, "Poisoned session backup model switch") }
        }
        return true
    }

    private fun armSilentTurnWatchdog() {
        silentTurnWatchdogJob?.cancel()
        silentTurnWatchdogJob = scope.launch {
            delay(SILENT_TURN_WATCHDOG_MS)
            if (!intentionallyClosed.get() && setupComplete.get() && !currentTurnHasAudio.get()) {
                triggerPoisonedSessionRecovery("SILENT_TURN_TIMEOUT_6500MS", isSilentTurn = true)
            }
        }
    }

    private fun resetPoisonedRecoveryBudgetOnValidPcm() {
        synchronized(recoveryLock) {
            if (poisonedRecoveryTimestamps.isNotEmpty()) {
                poisonedRecoveryTimestamps.clear()
            }
        }
    }

    private fun openSocketInternal(isResumptionReconnect: Boolean = false) {
        if (intentionallyClosed.get()) return
        setupComplete.set(false)
        val attempt = reconnectAttempts.get()
        val hasHandle = !latestResumptionHandle.isNullOrBlank()
        wasResumingWithHandleOnCurrentSocket.set(hasHandle)
        callbacks.onStateChanged(
            if (attempt > 0 || isResumptionReconnect) LiveConnectionState.RECONNECTING else LiveConnectionState.CONNECTING,
            when {
                isResumptionReconnect -> "Refreshing Gemini Live session..."
                attempt > 0 -> "Reconnecting ($attempt/$maxReconnectAttempts)..."
                else -> "Connecting to Gemini Live..."
            }
        )

        val candidates = resolvedLiveCandidates.get()
        val candidate = candidates.getOrElse(modelCandidateIndex.get()) {
            GeminiModelResolver.fallbackPrimaryLiveCandidate()
        }
        val selectedModel = candidate.modelId
        val modelSupportsAffective = isAffectiveDialogSupportedModel(selectedModel) &&
            !isAffectiveUnsupportedCached(selectedModel)
        val useAffective = affectiveDialogEnabledForSession.get() &&
            modelSupportsAffective &&
            !triedCompatOnCurrentCandidate.get() &&
            !compatFallbackPassStarted.get()
        // Official Gemini Live wire spec: enable_affective_dialog works on v1beta for
        // gemini-2.5-flash-native-audio* (with automatic v1alpha fallback on legacy endpoints).
        val apiVersion = when {
            useAffective -> LIVE_API_VERSION_COMPAT
            else -> candidate.preferredCompatApiVersion
        }
        val url = wsUrlOverride?.takeIf { it.isNotBlank() }
            ?: buildWebSocketUrlForVersion(apiKey = activeApiKey, apiVersion = apiVersion)
        val req = Request.Builder().url(url).build()

        GeminiModelResolver.recordActiveLiveResolution(
            modelId = selectedModel,
            apiVersion = apiVersion,
            fromListModels = candidate.fromListModels
        )
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveSetupStatus(
            apiVersion = apiVersion,
            modelId = selectedModel,
            voiceName = activeVoiceName,
            affectiveDialogActive = useAffective,
            fromListModels = candidate.fromListModels
        )

        synchronized(socketLifecycleLock) {
            if (intentionallyClosed.get()) return
            try {
                webSocket?.cancel()
            } catch (e: Exception) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Previous socket cancel warning",
                    e
                )
            }
            val gen = socketGeneration.incrementAndGet()

            webSocket = okHttp.newWebSocket(
                req,
                object : WebSocketListener() {
                    private val receivedServerClose = AtomicReference<Pair<Int, String>?>(null)

                    override fun onOpen(ws: WebSocket, response: Response) {
                        if (intentionallyClosed.get() || gen != socketGeneration.get()) {
                            ws.cancel()
                            return
                        }
                    val handleToUse = if (strippedOptionalSetupFields.contains(OPT_FIELD_SESSION_RESUMPTION)) {
                        null
                    } else {
                        getValidResumptionHandle()
                    }
                    val cleanShortModel = selectedModel.removePrefix("models/").trim().lowercase(Locale.ROOT)
                    val setupPayload = buildSetupPayload(
                        systemInstruction = activeSystemInstruction,
                        functionDeclarations = activeFunctionDeclarations,
                        webSearchEnabled = activeWebSearchEnabled,
                        includeGoogleSearch = !combinedSearchUnsupportedModels.contains(cleanShortModel),
                        modelId = selectedModel,
                        voiceName = activeVoiceName,
                        enableAffectiveDialog = useAffective && !strippedOptionalSetupFields.contains(OPT_FIELD_AFFECTIVE),
                        temperature = DEFAULT_LIVE_TEMPERATURE,
                        enableProactiveAudio = !strippedOptionalSetupFields.contains(OPT_FIELD_PROACTIVE_AUDIO),
                        enableSessionResumption = !strippedOptionalSetupFields.contains(OPT_FIELD_SESSION_RESUMPTION),
                        sessionResumptionHandle = handleToUse,
                        enableContextWindowCompression = !strippedOptionalSetupFields.contains(OPT_FIELD_CONTEXT_COMPRESSION),
                        enableMinimalThinking = false,
                        prefixPaddingMs = if (strippedOptionalSetupFields.contains(OPT_FIELD_PREFIX_PADDING)) null else DEFAULT_PREFIX_PADDING_MS,
                        silenceDurationMs = if (strippedOptionalSetupFields.contains(OPT_FIELD_SILENCE_DURATION)) null else DEFAULT_SILENCE_DURATION_MS,
                        includeEndOfSpeechSensitivity = !strippedOptionalSetupFields.contains(OPT_FIELD_END_SENSITIVITY)
                    )
                    ws.send(setupPayload.toString())
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) return
                    handleServerMessage(ws, text)
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) return
                    handleServerMessage(ws, bytes.utf8())
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) {
                        ws.cancel()
                        return
                    }
                    receivedServerClose.compareAndSet(null, code to reason)
                    ws.close(1000, null)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) return
                    cancelInFlightToolCalls(null)
                    resetToolAudioGate()
                    val wasSetup = setupComplete.getAndSet(false)
                    com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                        domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                        severity = if (code == 1011 || code == 1006) {
                            com.jarvis.assistant.diagnostics.FlightSeverity.ERROR
                        } else {
                            com.jarvis.assistant.diagnostics.FlightSeverity.INFO
                        },
                        event = "WS_CLOSED",
                        message = "WebSocket closed code=$code wasSetup=$wasSetup reason=${reason.take(120)}",
                        meta = mapOf("close_code" to code.toString(), "was_setup" to wasSetup.toString())
                    )

                    val lowerReason = reason.lowercase(Locale.ROOT)
                    if (code == 1011 && record1011AndShouldFailover()) {
                        resetConsecutive1011Count()
                        latestResumptionHandle = null
                        if (modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini Live internal error 1011 repeated on $selectedModel — failing over.",
                                reasonCode = 1011
                            )
                            return
                        }
                    }
                    if (isAuthFailureReason(code, lowerReason)) {
                        val isInvalidKey = lowerReason.contains("api_key_invalid") ||
                            lowerReason.contains("api key not valid") ||
                            lowerReason.contains("invalid api key") ||
                            lowerReason.contains("unauthenticated") ||
                            code == 401
                        if (!isInvalidKey && code == 403 && !wasSetup && modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini Live model restricted ($selectedModel: $reason).",
                                reasonCode = 403
                            )
                            return
                        }
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.AUTH_ERROR,
                            "Invalid Gemini API key. Tap to update your key in Settings."
                        )
                        return
                    }
                    if (isQuotaFailureReason(code, lowerReason)) {
                        if (!wasSetup && modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini API quota or rate limit reached on $selectedModel.",
                                reasonCode = 429
                            )
                            return
                        }
                        GeminiModelResolver.recordModelFailure(
                            lane = ModelLane.LIVE,
                            modelId = selectedModel,
                            httpOrWsCode = 429,
                            detail = reason.ifBlank { "Quota / rate limit reached" }
                        )
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.QUOTA_ERROR,
                            "Gemini API quota or rate limit reached. Wait a moment and retry."
                        )
                        return
                    }
                    if (!wasSetup && wasResumingWithHandleOnCurrentSocket.getAndSet(false) && !latestResumptionHandle.isNullOrBlank()) {
                        latestResumptionHandle = null
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            "GeminiLiveClient",
                            "Setup rejected resumption handle (code=$code: $reason) — cleared handle and retrying clean session"
                        )
                        openSocketInternal()
                        return
                    }
                    if (!wasSetup && tryHandlePreSetupAffectiveOrOptionalReject(
                            code = code,
                            lowerText = lowerReason,
                            candidate = candidate,
                            candidates = candidates,
                            currentlyAffective = useAffective,
                            selectedModel = selectedModel,
                            apiVersion = apiVersion
                        )
                    ) {
                        return
                    }
                    if (!wasSetup && isModelRejectedReason(code, lowerReason)) {
                        strippedOptionalSetupFields.clear()
                        advanceCandidateOrRefreshAndRetry(
                            failureDetail = "Gemini Live model unavailable for this API key ($selectedModel: $reason)."
                        )
                        return
                    }

                    scheduleReconnect("Connection closed ($code): $reason")
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) return
                    cancelInFlightToolCalls(null)
                    resetToolAudioGate()
                    val wasSetup = setupComplete.getAndSet(false)

                    val httpCode = response?.code ?: 0
                    val respErr = try { response?.body?.string()?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
                    val closeFallback = receivedServerClose.get()
                    val effectiveCode = if (httpCode != 0) httpCode else (closeFallback?.first ?: 0)
                    com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                        domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                        severity = com.jarvis.assistant.diagnostics.FlightSeverity.ERROR,
                        event = "WS_FAILURE",
                        message = "WebSocket failure code=$effectiveCode wasSetup=$wasSetup err=${t.javaClass.simpleName}",
                        meta = mapOf("close_code" to effectiveCode.toString(), "was_setup" to wasSetup.toString())
                    )
                    if (effectiveCode == 1011 && record1011AndShouldFailover()) {
                        resetConsecutive1011Count()
                        latestResumptionHandle = null
                        if (modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini Live internal error 1011 repeated on $selectedModel — failing over.",
                                reasonCode = 1011
                            )
                            return
                        }
                    }
                    val closeReason = closeFallback?.second.orEmpty()
                    val errMsg = buildString {
                        append(t.message.orEmpty())
                        if (respErr.isNotBlank()) {
                            append(' ')
                            append(respErr)
                        }
                        if (closeReason.isNotBlank()) {
                            append(' ')
                            append(closeReason)
                        }
                    }.lowercase(Locale.ROOT)
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        "GeminiLiveClient",
                        "WebSocket failure (HTTP $httpCode, close=$effectiveCode)",
                        t
                    )
                    if (isAuthFailureReason(effectiveCode, errMsg)) {
                        val isInvalidKey = errMsg.contains("api_key_invalid") ||
                            errMsg.contains("api key not valid") ||
                            errMsg.contains("invalid api key") ||
                            errMsg.contains("unauthenticated") ||
                            effectiveCode == 401
                        if (!isInvalidKey && effectiveCode == 403 && !wasSetup && modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini Live model restricted ($selectedModel: HTTP 403).",
                                reasonCode = 403
                            )
                            return
                        }
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.AUTH_ERROR,
                            "Gemini API key rejected${if (effectiveCode > 0) " (code $effectiveCode)" else ""}. Check Settings."
                        )
                        return
                    }
                    if (effectiveCode == 429 || isQuotaFailureReason(effectiveCode, errMsg)) {
                        if (!wasSetup && modelCandidateIndex.get() + 1 < candidates.size) {
                            strippedOptionalSetupFields.clear()
                            advanceCandidateOrRefreshAndRetry(
                                failureDetail = "Gemini Live rate limit reached on $selectedModel (HTTP 429).",
                                reasonCode = 429
                            )
                            return
                        }
                        GeminiModelResolver.recordModelFailure(
                            lane = ModelLane.LIVE,
                            modelId = selectedModel,
                            httpOrWsCode = 429,
                            detail = errMsg.ifBlank { "HTTP 429 rate limit" }
                        )
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.QUOTA_ERROR,
                            "Gemini API rate limit reached (HTTP 429). Please retry shortly."
                        )
                        return
                    }
                    if (!wasSetup && closeFallback != null && wasResumingWithHandleOnCurrentSocket.getAndSet(false) && !latestResumptionHandle.isNullOrBlank()) {
                        latestResumptionHandle = null
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            "GeminiLiveClient",
                            "Setup rejected resumption handle (code=$effectiveCode: $closeReason) — cleared handle and retrying clean session"
                        )
                        openSocketInternal()
                        return
                    }
                    if (!wasSetup && tryHandlePreSetupAffectiveOrOptionalReject(
                            code = effectiveCode,
                            lowerText = errMsg,
                            candidate = candidate,
                            candidates = candidates,
                            currentlyAffective = useAffective,
                            selectedModel = selectedModel,
                            apiVersion = apiVersion
                        )
                    ) {
                        return
                    }
                    if (!wasSetup && isModelRejectedReason(effectiveCode, errMsg)) {
                        strippedOptionalSetupFields.clear()
                        val detailSuffix = when {
                            httpCode > 0 -> "HTTP $httpCode"
                            closeFallback != null -> "$effectiveCode: $closeReason"
                            else -> t.message ?: "rejected"
                        }
                        advanceCandidateOrRefreshAndRetry(
                            failureDetail = "Gemini Live model unavailable ($detailSuffix)."
                        )
                        return
                    }

                    scheduleReconnect(t.message ?: "Network error")
                }
            }
        )
        }
    }

    private fun isAuthFailureReason(code: Int, lowerText: String): Boolean {
        return code in listOf(401, 403) ||
            lowerText.contains("api_key_invalid") ||
            lowerText.contains("api key not valid") ||
            lowerText.contains("invalid api key") ||
            lowerText.contains("leaked") ||
            lowerText.contains("reported as leaked") ||
            lowerText.contains("permission_denied") ||
            lowerText.contains("unauthenticated") ||
            AUTH_CODE_REGEX.containsMatchIn(lowerText)
    }

    private fun isQuotaFailureReason(code: Int, lowerText: String): Boolean {
        return code == 429 ||
            lowerText.contains("resource_exhausted") ||
            lowerText.contains("quota") ||
            lowerText.contains("rate limit") ||
            QUOTA_CODE_REGEX.containsMatchIn(lowerText)
    }

    private fun hasUntriedAffectiveCandidateAhead(candidates: List<LiveModelCandidate>): Boolean {
        if (!wsUrlOverride.isNullOrBlank() || compatFallbackPassStarted.get()) return false
        val nextIdx = modelCandidateIndex.get() + 1
        if (nextIdx >= candidates.size) return false
        return candidates.subList(nextIdx, candidates.size).any { cand ->
            cand.supportsNativeAudio ||
                cand.discoveredApiVersions.isEmpty() ||
                cand.discoveredApiVersions.contains(LIVE_API_VERSION_AFFECTIVE)
        }
    }

    private fun tryHandlePreSetupAffectiveOrOptionalReject(
        code: Int,
        lowerText: String,
        candidate: LiveModelCandidate,
        candidates: List<LiveModelCandidate>,
        currentlyAffective: Boolean,
        selectedModel: String,
        apiVersion: String,
        wsToClose: WebSocket? = null
    ): Boolean {
        if (code == 1007 || code == 1008 || code == 400) {
            val cleanShortModel = selectedModel.removePrefix("models/").trim().lowercase(Locale.ROOT)
            val sentCombinedTools = activeWebSearchEnabled && activeFunctionDeclarations.length() > 0 &&
                !combinedSearchUnsupportedModels.contains(cleanShortModel)
            val mentionsCombinedToolReject = lowerText.contains("google_search") ||
                lowerText.contains("googlesearch") ||
                lowerText.contains("multiple tools") ||
                lowerText.contains("grounding") ||
                (lowerText.contains("tool") && (
                    lowerText.contains("unsupported") ||
                        lowerText.contains("not supported") ||
                        lowerText.contains("invalid") ||
                        lowerText.contains("cannot")
                    ))
            if (sentCombinedTools && mentionsCombinedToolReject && combinedSearchUnsupportedModels.add(cleanShortModel)) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Combined googleSearch + functionDeclarations rejected on $cleanShortModel (code=$code) — cached unsupported, falling back to perform_web_search"
                )
                runCatching { wsToClose?.close(1000, "Combined search fallback") }
                openSocketInternal()
                return true
            }

            val fieldToStrip = detectUnsupportedOptionalField(lowerText)
            if (fieldToStrip != null && fieldToStrip != OPT_FIELD_AFFECTIVE) {
                if (tryStripUnsupportedOptionalFieldOnReject(code, lowerText)) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        "GeminiLiveClient",
                        "Setup rejected optional field '$fieldToStrip' on $selectedModel (code=$code, attempt=${optionalFieldStripAttempts.get()}/$MAX_OPTIONAL_FIELD_STRIP_RETRIES) — stripped and retrying"
                    )
                    runCatching { wsToClose?.close(1000, "Optional field downgrade") }
                    openSocketInternal()
                    return true
                }
            }
        }

        val affectiveRejected = currentlyAffective && (
            detectUnsupportedOptionalField(lowerText) == OPT_FIELD_AFFECTIVE ||
                isAffectiveSchemaRejectionReason(code, lowerText) ||
                (candidate.fromListModels &&
                    candidate.discoveredApiVersions.contains(LIVE_API_VERSION_COMPAT) &&
                    (code == 1007 || code == 1008 || lowerText.contains(LIVE_API_VERSION_AFFECTIVE)))
            )
        if (!affectiveRejected) return false

        // Batch 1 Lock: Exhaust ALL remaining v1alpha affective/native-audio candidates BEFORE downgrading to v1beta (Affective=OFF).
        // Preserve same-candidate v1beta fallback for single-candidate or wsUrlOverride test sessions (Audit10).
        if (hasUntriedAffectiveCandidateAhead(candidates)) {
            val nextIdx = modelCandidateIndex.incrementAndGet()
            if (nextIdx < candidates.size) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "v1alpha affective rejected on $selectedModel (code=$code) — trying next affective candidate ${candidates[nextIdx].modelId} before v1beta downgrade"
                )
                triedCompatOnCurrentCandidate.set(false)
                runCatching { wsToClose?.close(1000, "Trying next affective candidate") }
                openSocketInternal()
                return true
            }
        }

        if (wsUrlOverride.isNullOrBlank() &&
            candidates.size > 1 &&
            modelCandidateIndex.get() > 0 &&
            compatFallbackPassStarted.compareAndSet(false, true)
        ) {
            modelCandidateIndex.set(0)
            triedCompatOnCurrentCandidate.set(true)
            strippedOptionalSetupFields.add(OPT_FIELD_AFFECTIVE)
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "All v1alpha affective candidates exhausted ($code) — starting v1beta compat pass from candidate 0"
            )
            runCatching { wsToClose?.close(1000, "Compat pass after v1alpha pass") }
            openSocketInternal()
            return true
        }

        if (triedCompatOnCurrentCandidate.compareAndSet(false, true)) {
            strippedOptionalSetupFields.add(OPT_FIELD_AFFECTIVE)
            markAffectiveUnsupportedCached(selectedModel)
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "Setup rejected on $selectedModel ($apiVersion, code=$code) — cached & retrying ${candidate.preferredCompatApiVersion} without affective dialog"
            )
            runCatching { wsToClose?.close(1000, "Compat fallback") }
            openSocketInternal()
            return true
        }
        return false
    }

    private fun advanceCandidateOrRefreshAndRetry(
        failureDetail: String,
        reasonCode: Int = 1008
    ) {
        val currentList = resolvedLiveCandidates.get()
        val failedModel = currentList.getOrNull(modelCandidateIndex.get())?.modelId.orEmpty()
        if (failedModel.isNotBlank()) {
            GeminiModelResolver.recordModelFailure(
                lane = ModelLane.LIVE,
                modelId = failedModel,
                httpOrWsCode = reasonCode,
                detail = failureDetail
            )
        }
        val nextIdx = modelCandidateIndex.incrementAndGet()
        if (!compatFallbackPassStarted.get()) {
            triedCompatOnCurrentCandidate.set(false)
        }
        if (nextIdx < currentList.size) {
            openSocketInternal()
            return
        }
        if (wsUrlOverride.isNullOrBlank() &&
            !compatFallbackPassStarted.get() &&
            affectiveDialogEnabledForSession.get() &&
            compatFallbackPassStarted.compareAndSet(false, true)
        ) {
            modelCandidateIndex.set(0)
            triedCompatOnCurrentCandidate.set(true)
            strippedOptionalSetupFields.add(OPT_FIELD_AFFECTIVE)
            openSocketInternal()
            return
        }
        if (wsUrlOverride.isNullOrBlank() && didForceRefreshOnReject.compareAndSet(false, true)) {
            val refreshGen = socketGeneration.incrementAndGet()
            scope.launch {
                val refreshed = runCatching {
                    GeminiModelResolver.refreshLiveCandidatesAfterReject(
                        context = appContext,
                        apiKey = activeApiKey,
                        failedModel = failedModel
                    )
                }.getOrDefault(emptyList())
                if (intentionallyClosed.get() || refreshGen != socketGeneration.get()) return@launch
                val unseen = refreshed.filter { cand ->
                    currentList.none { it.modelId.equals(cand.modelId, ignoreCase = true) }
                }
                if (unseen.isNotEmpty()) {
                    resolvedLiveCandidates.set(unseen)
                    modelCandidateIndex.set(0)
                    triedCompatOnCurrentCandidate.set(false)
                    compatFallbackPassStarted.set(false)
                    strippedOptionalSetupFields.remove(OPT_FIELD_AFFECTIVE)
                    openSocketInternal()
                } else {
                    intentionallyClosed.set(true)
                    callbacks.onStateChanged(
                        if (reasonCode == 429) LiveConnectionState.QUOTA_ERROR else LiveConnectionState.ERROR,
                        failureDetail
                    )
                }
            }
            return
        }
        intentionallyClosed.set(true)
        callbacks.onStateChanged(
            if (reasonCode == 429) LiveConnectionState.QUOTA_ERROR else LiveConnectionState.ERROR,
            failureDetail
        )
    }

    /**
     * Override #2: Graceful 1007/1008 single-field setup-payload downgrade.
     * Strips ONLY the specific unsupported optional field and triggers a bounded reconnect
     * instead of failing or crash-looping. Never triggers post-setupComplete or on auth/quota/network errors.
     */
    internal fun tryStripUnsupportedOptionalFieldOnReject(code: Int, lowerReason: String): Boolean {
        if (setupComplete.get()) return false
        if (code != 1007 && code != 1008 && code != 400) return false
        val normalized = lowerReason.lowercase(Locale.ROOT)
        if (isAuthFailureReason(code, normalized) ||
            normalized.contains("api key") ||
            normalized.contains("api_key") ||
            normalized.contains("leaked") ||
            isQuotaFailureReason(code, normalized)
        ) {
            return false
        }
        val fieldToStrip = detectUnsupportedOptionalField(normalized) ?: return false
        if (optionalFieldStripAttempts.get() >= MAX_OPTIONAL_FIELD_STRIP_RETRIES) return false
        val newlyStripped = strippedOptionalSetupFields.add(fieldToStrip)
        if (fieldToStrip == OPT_FIELD_SESSION_RESUMPTION) {
            latestResumptionHandle = null
            wasResumingWithHandleOnCurrentSocket.set(false)
        }
        if (fieldToStrip == OPT_FIELD_AFFECTIVE) {
            val switchedToCompat = triedCompatOnCurrentCandidate.compareAndSet(false, true)
            if (newlyStripped || switchedToCompat) {
                optionalFieldStripAttempts.incrementAndGet()
                return true
            }
            return false
        }
        if (newlyStripped) {
            optionalFieldStripAttempts.incrementAndGet()
        }
        return newlyStripped
    }

    private fun isAffectiveSchemaRejectionReason(code: Int, lowerText: String): Boolean {
        if (lowerText.contains("enableaffectivedialog") ||
            lowerText.contains("enable_affective_dialog") ||
            lowerText.contains("affective")
        ) {
            return true
        }
        val isSchemaCode = code == 1007 || code == 1008 || code == 400
        val mentionsUnknownField = lowerText.contains("unknown name") ||
            lowerText.contains("invalid json payload") ||
            lowerText.contains("cannot find field") ||
            lowerText.contains("unrecognized") ||
            lowerText.contains("invalid argument")
        return isSchemaCode && mentionsUnknownField && !lowerText.contains("model")
    }

    private fun isModelRejectedReason(code: Int, lowerText: String): Boolean {
        val modelRejectionCode = code in listOf(1003, 1007, 1008, 1011, 400, 404)
        val modelRejectionKeyword = lowerText.contains("model") ||
            lowerText.contains("not found") ||
            lowerText.contains("not supported") ||
            lowerText.contains("bidi") ||
            lowerText.contains("invalid argument") ||
            lowerText.contains("unknown name") ||
            lowerText.contains("deprecated") ||
            lowerText.contains("unsupported") ||
            lowerText.contains("unavailable") ||
            lowerText.contains("failed_precondition")
        return (modelRejectionCode && (lowerText.isBlank() || modelRejectionKeyword)) || modelRejectionKeyword
    }

    private fun scheduleReconnect(reason: String) {
        val attempt = reconnectAttempts.incrementAndGet()
        if (!infiniteReconnectForCall && attempt > maxReconnectAttempts) {
            intentionallyClosed.set(true)
            callbacks.onStateChanged(
                LiveConnectionState.NETWORK_ERROR,
                "Unable to connect after $maxReconnectAttempts attempts ($reason)."
            )
            return
        }
        val statusMsg = if (infiniteReconnectForCall) {
            "Reconnecting Live audio (attempt $attempt)..."
        } else {
            "Reconnecting ($attempt/$maxReconnectAttempts)..."
        }
        callbacks.onStateChanged(LiveConnectionState.RECONNECTING, statusMsg)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val backoffMs = (1_000L * (1 shl (attempt - 1).coerceAtMost(3))).coerceAtMost(8_000L)
            delay(backoffMs)
            if (!intentionallyClosed.get()) {
                openSocketInternal()
            }
        }
    }

    private fun handleServerMessage(ws: WebSocket, rawJson: String) {
        val msg = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "Malformed JSON frame ignored",
                e
            )
            return
        }

        val errObj = msg.optJSONObject("error")
        if (errObj != null) {
            val code = errObj.optInt("code", 0)
            val errMessage = errObj.optString("message", "Jovin Live error")
            val lower = errMessage.lowercase()
            val activeList = resolvedLiveCandidates.get()
            val curCandidate = activeList.getOrNull(modelCandidateIndex.get())
                ?: GeminiModelResolver.fallbackPrimaryLiveCandidate()
            if (isAuthFailureReason(code, lower)) {
                val isInvalidKey = lower.contains("api_key_invalid") ||
                    lower.contains("api key not valid") ||
                    lower.contains("invalid api key") ||
                    lower.contains("unauthenticated") ||
                    code == 401
                if (!isInvalidKey && code == 403 && !setupComplete.get() && modelCandidateIndex.get() + 1 < activeList.size) {
                    strippedOptionalSetupFields.clear()
                    runCatching { ws.close(1000, "Model restricted, failing over") }
                    advanceCandidateOrRefreshAndRetry("Live model restricted: $errMessage", reasonCode = 403)
                    return
                }
                intentionallyClosed.set(true)
                ws.close(1000, "Auth error")
                callbacks.onStateChanged(LiveConnectionState.AUTH_ERROR, errMessage)
                return
            }
            if (isQuotaFailureReason(code, lower)) {
                if (!setupComplete.get() && modelCandidateIndex.get() + 1 < activeList.size) {
                    strippedOptionalSetupFields.clear()
                    runCatching { ws.close(1000, "Quota exceeded, failing over") }
                    advanceCandidateOrRefreshAndRetry("Live quota reached: $errMessage", reasonCode = 429)
                    return
                }
                GeminiModelResolver.recordModelFailure(
                    lane = ModelLane.LIVE,
                    modelId = curCandidate.modelId,
                    httpOrWsCode = 429,
                    detail = errMessage
                )
                intentionallyClosed.set(true)
                ws.close(1000, "Quota error")
                callbacks.onStateChanged(LiveConnectionState.QUOTA_ERROR, errMessage)
                return
            }
            val currentlyAffective = affectiveDialogEnabledForSession.get() &&
                !triedCompatOnCurrentCandidate.get() &&
                !compatFallbackPassStarted.get()
            if (!setupComplete.get() && wasResumingWithHandleOnCurrentSocket.getAndSet(false) && !latestResumptionHandle.isNullOrBlank()) {
                latestResumptionHandle = null
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Server rejected resumption handle ($code: $errMessage) — cleared handle and retrying clean session"
                )
                runCatching { ws.close(1000, "Expired resumption handle") }
                openSocketInternal()
                return
            }
            if (!setupComplete.get() && tryHandlePreSetupAffectiveOrOptionalReject(
                    code = code,
                    lowerText = lower,
                    candidate = curCandidate,
                    candidates = activeList,
                    currentlyAffective = currentlyAffective,
                    selectedModel = curCandidate.modelId,
                    apiVersion = if (currentlyAffective) LIVE_API_VERSION_AFFECTIVE else curCandidate.preferredCompatApiVersion,
                    wsToClose = ws
                )
            ) {
                return
            }
            if (!setupComplete.get() && isModelRejectedReason(code, lower)) {
                strippedOptionalSetupFields.clear()
                runCatching { ws.close(1000, "Trying fallback model") }
                advanceCandidateOrRefreshAndRetry("Jovin Live connection unavailable: $errMessage")
                return
            }
            val recentWhisperWindow = (System.currentTimeMillis() - lastWhisperSentAtMs.get()) in 0L..5_000L
            if (setupComplete.get() && (code == 1007 || code == 400) && (recentWhisperWindow || lower.contains("clientcontent") || lower.contains("turns"))) {
                whispersDisabledForSession.set(true)
                pendingTurnBoundaryWhispers.clear()
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordWhisperDeliveryOutcome(
                    accepted = false,
                    detail = "Mid-call whisper rejected (code=$code: $errMessage) — disabled cleanly without dropping Live call"
                )
                return
            }
            intentionallyClosed.set(true)
            ws.close(1000, "Server error")
            callbacks.onStateChanged(LiveConnectionState.ERROR, errMessage)
            return
        }

        msg.optJSONObject("sessionResumptionUpdate")?.let { resumptionUpdate ->
            val resumable = resumptionUpdate.optBoolean("resumable", false)
            val newHandle = resumptionUpdate.optString("newHandle", "").trim()
            if (resumable && newHandle.isNotEmpty()) {
                latestResumptionHandle = newHandle
                latestResumptionHandleAtMs = clockMs()
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                    event = "RESUMPTION_HANDLE",
                    message = "Updated Live session resumption handle"
                )
            }
            if (resumptionUpdate.has("lastConsumedClientMessageIndex")) {
                val consumedIdx = resumptionUpdate.optLong("lastConsumedClientMessageIndex", -1L)
                if (consumedIdx >= 0L) {
                    pruneReplayQueueUpTo(consumedIdx)
                }
            }
        }

        msg.optJSONObject("toolCallCancellation")?.let { cancelObj ->
            val idsArr = cancelObj.optJSONArray("ids")
            val cancelIds = mutableListOf<String>()
            if (idsArr != null) {
                for (i in 0 until idsArr.length()) {
                    val cid = idsArr.optString(i, "").trim()
                    if (cid.isNotEmpty()) cancelIds.add(cid)
                }
            }
            if (cancelIds.isNotEmpty()) {
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                    event = "TOOL_CALL_CANCELLED",
                    message = "WS toolCallCancellation received for ${cancelIds.size} call(s)",
                    meta = mapOf("count" to cancelIds.size.toString())
                )
                cancelInFlightToolCalls(cancelIds)
                runCatching { onToolCallCancelledCallback?.invoke(cancelIds) }
            }
            return
        }

        msg.optJSONObject("goAway")?.let { goAway ->
            val timeLeft = goAway.optString("timeLeft", "").trim()
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                event = "WS_GO_AWAY",
                message = "Server goAway (timeLeft=${timeLeft.ifBlank { "unknown" }})"
            )
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "GeminiLiveClient",
                message = "Server goAway received (timeLeft=${timeLeft.ifBlank { "unknown" }}) — preemptive clean resumption"
            )
            triggerPreemptiveGoAwayReconnect()
            return
        }

        if (msg.has("setupComplete")) {
            val activeModelId = resolvedLiveCandidates.get()
                .getOrNull(modelCandidateIndex.get())
                ?.modelId
                .orEmpty()
            if (activeModelId.isNotBlank()) {
                GeminiModelResolver.recordModelSuccess(ModelLane.LIVE, activeModelId)
            }
            val resumedSession = wasResumingWithHandleOnCurrentSocket.getAndSet(false)
            setupComplete.set(true)
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "WS_SETUP_COMPLETE",
                message = "Live setupComplete (model=$activeModelId, resumed=$resumedSession)",
                meta = mapOf("model" to activeModelId, "resumed" to resumedSession.toString())
            )
            currentlyInSpeakingState.set(false)
            reconnectAttempts.set(0)
            optionalFieldStripAttempts.set(0)
            if (resumedSession) {
                flushUnackedReplayQueueOnSetupComplete()
                runCatching { onSessionResumedCallback?.invoke() }
            } else {
                writerWakeSignal.trySend(Unit)
                val nowMs = clockMs()
                val gapMs = if (lastLiveSessionEndedAtMs > 0L) (nowMs - lastLiveSessionEndedAtMs).coerceAtLeast(0L) else 0L
                val opener = consumeGapAwareOpenerIfEligible(
                    nowMs = nowMs,
                    isResumedSession = false,
                    isWingmanActive = isWingmanActiveProvider?.invoke() ?: false,
                    register = sessionLanguageProvider?.invoke() ?: com.jarvis.assistant.data.AssistantLanguage.HINGLISH
                )
                if (opener != null) {
                    runCatching { onGapAwareSessionOpenerCallback?.invoke(opener, gapMs) }
                }
            }
            // Wave 6A-1 post-1011 silent-freeze fix: replay in-flight spoken prompt via realtimeInput.text
            consumePendingUnspokenLivePrompt()?.let { pending ->
                sendRealtimeText(pending)
            }
            VoiceOutputArbiter.drainPendingLivePrompts().forEach { queued ->
                sendRealtimeText(queued)
            }
            callbacks.onStateChanged(LiveConnectionState.LISTENING, "Live connected")
            return
        }

        val serverContent = msg.optJSONObject("serverContent")
        if (serverContent != null) {
            if (serverContent.optBoolean("interrupted", false)) {
                val nowMs = clockMs()
                val speechStartMs = lastSpeechDetectedAtMs.getAndSet(0L)
                if (speechStartMs > 0L && nowMs >= speechStartMs) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordBargeInServerInterruptMs(
                        (nowMs - speechStartMs).coerceAtMost(30_000L)
                    )
                }
                currentlyInSpeakingState.set(false)
                callbacks.onBargeInInterrupted()
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
                flushPendingTurnSafeStatusUpdates()
            }

            val inputTx = serverContent.optJSONObject("inputTranscription")?.optString("text", "").orEmpty()
            if (inputTx.isNotEmpty()) {
                val cleanIn = LiveTranscriptSanitizer.sanitizeStreamingChunk(inputTx, isUserInput = true)
                if (cleanIn.tokensStrippedCount > 0) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveControlTokensStripped(
                        cleanIn.tokensStrippedCount.toLong()
                    )
                }
                if (cleanIn.droppedAsForeignNoise) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveForeignNoiseFiltered()
                }
                if (cleanIn.extractedUserEmotion != null || cleanIn.extractedModelEmotion != null) {
                    callbacks.onInternalEmotionSignal(cleanIn.extractedUserEmotion, cleanIn.extractedModelEmotion)
                }
                if (cleanIn.cleanText.isNotEmpty()) {
                    if (currentlyInSpeakingState.get()) {
                        lastSpeechDetectedAtMs.compareAndSet(0L, clockMs())
                    }
                    armSilentTurnWatchdog()
                    callbacks.onUserTranscript(cleanIn.cleanText)
                }
            }

            val outputTx = serverContent.optJSONObject("outputTranscription")?.optString("text", "").orEmpty()
            if (outputTx.isNotEmpty()) {
                val cleanOut = LiveTranscriptSanitizer.sanitizeStreamingChunk(outputTx, isUserInput = false)
                if (cleanOut.tokensStrippedCount > 0) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveControlTokensStripped(
                        cleanOut.tokensStrippedCount.toLong()
                    )
                }
                if (cleanOut.droppedAsForeignNoise) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveForeignNoiseFiltered()
                }
                if (cleanOut.poisonedControlSignalDetected) {
                    currentTurnPoisoned.set(true)
                }
                if (cleanOut.extractedUserEmotion != null || cleanOut.extractedModelEmotion != null) {
                    callbacks.onInternalEmotionSignal(cleanOut.extractedUserEmotion, cleanOut.extractedModelEmotion)
                }
                if (cleanOut.cleanText.isNotEmpty()) {
                    callbacks.onAssistantTranscript(cleanOut.cleanText, false)
                }
            }

            val modelTurn = serverContent.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData")
                    if (inlineData != null) {
                        val mime = inlineData.optString("mimeType", "")
                        val dataB64 = inlineData.optString("data", "")
                        if (mime.startsWith("audio/") && dataB64.isNotEmpty()) {
                            val pcm = try {
                                Base64.decode(dataB64, Base64.DEFAULT)
                            } catch (e: Exception) {
                                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                    "GeminiLiveClient",
                                    "Audio base64 decode failed",
                                    e
                                )
                                null
                            }
                            if (pcm != null && pcm.isNotEmpty()) {
                                currentTurnHasAudio.set(true)
                                resetConsecutive1011Count()
                                silentTurnWatchdogJob?.cancel()
                                resetPoisonedRecoveryBudgetOnValidPcm()
                                if (!currentlyInSpeakingState.getAndSet(true)) {
                                    val nextEpoch = serverAudioTurnEpoch.incrementAndGet()
                                    callbacks.onNewAssistantTurnStarted(nextEpoch)
                                    callbacks.onStateChanged(LiveConnectionState.SPEAKING)
                                }
                                callbacks.onAudioOutputWithEpoch(pcm, serverAudioTurnEpoch.get())
                            }
                        }
                    }
                    // Skip internal Gemini thinking/thought parts so reasoning never pollutes live captions.
                    // Also avoid duplicating text if outputTranscription already emitted text in this frame.
                    if (!part.optBoolean("thought", false) && outputTx.isEmpty()) {
                        val textPart = part.optString("text", "")
                        if (textPart.isNotEmpty()) {
                            val cleanPart = LiveTranscriptSanitizer.sanitizeStreamingChunk(textPart, isUserInput = false)
                            if (cleanPart.tokensStrippedCount > 0) {
                                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveControlTokensStripped(
                                    cleanPart.tokensStrippedCount.toLong()
                                )
                            }
                            if (cleanPart.poisonedControlSignalDetected) {
                                currentTurnPoisoned.set(true)
                            }
                            if (cleanPart.extractedUserEmotion != null || cleanPart.extractedModelEmotion != null) {
                                callbacks.onInternalEmotionSignal(cleanPart.extractedUserEmotion, cleanPart.extractedModelEmotion)
                            }
                            if (cleanPart.cleanText.isNotEmpty()) {
                                callbacks.onAssistantTranscript(cleanPart.cleanText, false)
                            }
                        }
                    }
                }
            }

            val interactionStatus = serverContent.optString("interactionStatus", "").trim().uppercase(Locale.ROOT)
            val isGenerationComplete = serverContent.optBoolean("generationComplete", false)
            val isTurnComplete = serverContent.optBoolean("turnComplete", false)
            if (isTurnComplete && interactionStatus != "IN_PROGRESS") {
                silentTurnWatchdogJob?.cancel()
                val wasPoisonedNoAudio = currentTurnPoisoned.getAndSet(false) && !currentTurnHasAudio.get()
                currentTurnHasAudio.set(false)
                currentlyInSpeakingState.set(false)
                lastSpeechDetectedAtMs.set(0L)
                callbacks.onAssistantTranscript("", true)
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
                flushPendingTurnSafeStatusUpdates()
                if (wasPoisonedNoAudio) {
                    triggerPoisonedSessionRecovery("POISONED_CTRL_TOKEN_NO_AUDIO", isSilentTurn = false)
                }
            } else if (isGenerationComplete && interactionStatus != "IN_PROGRESS") {
                silentTurnWatchdogJob?.cancel()
                callbacks.onAssistantTranscript("", true)
            }
        }

        val toolCall = msg.optJSONObject("toolCall")
        val fnCalls = toolCall?.optJSONArray("functionCalls")
        if (fnCalls != null && fnCalls.length() > 0) {
            currentlyInSpeakingState.set(false)
            silentTurnWatchdogJob?.cancel()
            callbacks.onStateChanged(LiveConnectionState.THINKING, "Running device action...")
            val genSnapshot = socketGeneration.get()
            for (i in 0 until fnCalls.length()) {
                val callObj = fnCalls.optJSONObject(i) ?: continue
                val callId = callObj.optString("id", "call_$i").trim()
                val fnName = callObj.optString("name", "")
                val args = callObj.optJSONObject("args") ?: JSONObject()
                if (callId.isNotEmpty() && cancelledToolCallIds.contains(callId)) continue
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                    event = "TOOL_CALL_RECEIVED",
                    message = "tool=$fnName id=$callId",
                    meta = mapOf("tool" to fnName, "call_id" to callId.take(24))
                )
                openToolAudioGate()
                VoiceOutputArbiter.setToolRunning(true)
                val job = scope.launch {
                    var cancelledOrStale = false
                    var responseEntry: JSONObject? = null
                    val heartbeatJob = scope.launch {
                        delay(TOOL_PROGRESS_HEARTBEAT_MS)
                        if (genSnapshot == socketGeneration.get() &&
                            !intentionallyClosed.get() &&
                            !(callId.isNotEmpty() && cancelledToolCallIds.contains(callId))
                        ) {
                            runCatching { onToolProgressHeartbeatCallback?.invoke(fnName) }
                        }
                    }
                    try {
                        val resultObj = try {
                            withTimeoutOrNull(TOOL_RESPONSE_MAX_TIMEOUT_MS) {
                                callbacks.onToolCall(fnName, args)
                            } ?: JSONObject()
                                .put("ok", false)
                                .put("status", "TIMEOUT")
                                .put("message", "Abhi response slow tha, ek baar phir se bol dijiye.")
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            cancelledOrStale = true
                            val serverCancelled = callId.isNotEmpty() && cancelledToolCallIds.contains(callId)
                            if (!serverCancelled && responseEntry == null) {
                                responseEntry = JSONObject().apply {
                                    put("id", callId)
                                    put("name", fnName)
                                    put(
                                        "response",
                                        com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                                            fnName,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("status", "CANCELLED")
                                                .put("errorCode", "LOCAL_CANCELLED")
                                                .put("message", "Theek hai, ruk gaya.")
                                        )
                                    )
                                }
                            }
                            throw ce
                        } catch (e: Exception) {
                            JSONObject().put("ok", false).put("error", e.message ?: "Tool failed")
                        }
                        if (genSnapshot != socketGeneration.get() ||
                            intentionallyClosed.get() ||
                            (callId.isNotEmpty() && cancelledToolCallIds.contains(callId))
                        ) {
                            cancelledOrStale = true
                            return@launch
                        }
                        val rawResultObj = if (resultObj.length() > 0) {
                            resultObj
                        } else {
                            JSONObject()
                                .put("ok", false)
                                .put("status", "FAILED")
                                .put("message", "Tool returned empty result.")
                        }
                        val safeResultObj = com.jarvis.assistant.automation.GroundedToolResult
                            .wrapToolJsonIfNeeded(fnName, rawResultObj)
                        responseEntry = JSONObject().apply {
                            put("id", callId)
                            put("name", fnName)
                            put("response", safeResultObj)
                        }
                    } finally {
                        heartbeatJob.cancel()
                        if (callId.isNotEmpty()) {
                            activeToolJobs.computeIfPresent(callId) { _, cur ->
                                if (cur.first == genSnapshot) null else cur
                            }
                        }
                        val entry = responseEntry
                        val serverCancelled = callId.isNotEmpty() && cancelledToolCallIds.contains(callId)
                        val stillValid = entry != null &&
                            !intentionallyClosed.get() &&
                            genSnapshot == socketGeneration.get() &&
                            !serverCancelled
                        if (stillValid) {
                            val toolResponsePayload = JSONObject().apply {
                                put(
                                    "toolResponse",
                                    JSONObject().put("functionResponses", JSONArray().put(entry))
                                )
                            }
                            enqueueTrackedStructuredFrame(toolResponsePayload.toString())
                            if (!cancelledOrStale) {
                                armSilentTurnWatchdog()
                            }
                        }
                        closeToolAudioGate()
                        if (activeToolJobs.isEmpty() && inFlightToolCallCount.get() <= 0) {
                            VoiceOutputArbiter.setToolRunning(false)
                        }
                    }
                }
                if (callId.isNotEmpty()) {
                    activeToolJobs[callId] = genSnapshot to job
                }
            }
        }
    }

    internal fun consumeGapAwareOpenerIfEligible(
        nowMs: Long = clockMs(),
        isResumedSession: Boolean = false,
        isWingmanActive: Boolean = false,
        register: com.jarvis.assistant.data.AssistantLanguage = com.jarvis.assistant.data.AssistantLanguage.HINGLISH
    ): String? {
        if (isResumedSession) return null
        val endedAt = lastLiveSessionEndedAtMs
        if (endedAt <= 0L) return null
        val gapMs = (nowMs - endedAt).coerceAtLeast(0L)
        if (gapMs < MIN_GAP_FOR_SESSION_OPENER_MS) return null
        if (!gapOpenerSentForCurrentConnection.compareAndSet(false, true)) return null
        lastLiveSessionEndedAtMs = 0L
        return buildGapAwareSessionOpener(
            gapSinceLastSessionMs = gapMs,
            isWingmanActive = isWingmanActive,
            register = register
        )
    }

    companion object {
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 4
        const val MAX_OPTIONAL_FIELD_STRIP_RETRIES = 4
        const val MIN_GAP_FOR_SESSION_OPENER_MS = 10_000L
        const val DEFAULT_LIVE_TEMPERATURE = 0.9
        const val TOOL_RESPONSE_MAX_TIMEOUT_MS = 12_000L
        const val TOOL_PROGRESS_HEARTBEAT_MS = 2_500L
        const val TOOL_AUDIO_GATE_MAX_MS = 1_500L
        const val CONSECUTIVE_1011_FAILOVER_THRESHOLD = 2
        const val SILENT_TURN_WATCHDOG_MS = 6_500L
        const val POISONED_RECOVERY_WINDOW_MS = 60_000L
        const val MAX_POISONED_RECOVERIES_PER_WINDOW = 2
        const val LIVE_API_VERSION_AFFECTIVE = "v1alpha"
        const val LIVE_API_VERSION_COMPAT = "v1beta"
        private const val DEV_LIVE_PREFS = "jarvis_dev_audio_prefs"
        private const val KEY_AFFECTIVE_DIALOG_ENABLED = "affective_dialog_enabled"
        private val AUTH_CODE_REGEX = Regex("""(?<!\d)(?:401|403)(?!\d)""")
        private val QUOTA_CODE_REGEX = Regex("""(?<!\d)429(?!\d)""")
        private val affectiveUnsupportedModels = ConcurrentHashMap.newKeySet<String>()

        fun isAffectiveDialogUserEnabled(context: android.content.Context): Boolean = runCatching {
            context.applicationContext
                .getSharedPreferences(DEV_LIVE_PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_AFFECTIVE_DIALOG_ENABLED, true)
        }.getOrDefault(true)

        fun setAffectiveDialogUserEnabled(context: android.content.Context, enabled: Boolean) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(DEV_LIVE_PREFS, android.content.Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_AFFECTIVE_DIALOG_ENABLED, enabled)
                    .apply()
            }
        }

        fun markAffectiveUnsupportedCached(modelId: String) {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            if (clean.isNotEmpty()) affectiveUnsupportedModels.add(clean)
        }

        fun isAffectiveUnsupportedCached(modelId: String): Boolean {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            return affectiveUnsupportedModels.contains(clean)
        }

        fun clearAffectiveUnsupportedCacheForTesting() {
            affectiveUnsupportedModels.clear()
        }

        /** Calm 1-line spoken progress update for eyes-free / elderly users when a tool takes >2.5s. */
        fun resolveToolProgressPhrase(
            toolName: String,
            language: com.jarvis.assistant.data.AssistantLanguage
        ): String {
            val name = toolName.trim().lowercase(Locale.ROOT)
            return when (language) {
                com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> when {
                    name.contains("screen") || name.contains("describe") -> "Looking at the screen now..."
                    name.contains("search") -> "Checking that for you..."
                    name.contains("map") || name.contains("nav") -> "Opening Maps..."
                    name.contains("pc") -> "Working on your PC..."
                    else -> "Working on that now..."
                }
                com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> when {
                    name.contains("screen") || name.contains("describe") -> "Screen-ta dekhchi..."
                    name.contains("search") -> "Ektu check kore dekhchi..."
                    name.contains("map") || name.contains("nav") -> "Maps khulchi..."
                    name.contains("pc") -> "PC-te kajta korchi..."
                    else -> "Ektu wait korun, korchi..."
                }
                com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> when {
                    name.contains("screen") || name.contains("describe") -> "Screen dekh raha hoon..."
                    name.contains("search") -> "Check kar raha hoon..."
                    name.contains("map") || name.contains("nav") -> "Maps khol raha hoon..."
                    name.contains("pc") -> "PC par kaam kar raha hoon..."
                    else -> "Bas ek second, kar raha hoon..."
                }
            }
        }

        fun buildWebSocketUrl(apiKey: String, enableAffectiveDialog: Boolean = false): String {
            val apiVersion = if (enableAffectiveDialog) LIVE_API_VERSION_AFFECTIVE else LIVE_API_VERSION_COMPAT
            return buildWebSocketUrlForVersion(apiKey = apiKey, apiVersion = apiVersion)
        }

        fun buildWebSocketUrlForVersion(apiKey: String, apiVersion: String): String {
            val cleanVer = if (apiVersion.equals(LIVE_API_VERSION_AFFECTIVE, ignoreCase = true)) {
                LIVE_API_VERSION_AFFECTIVE
            } else {
                LIVE_API_VERSION_COMPAT
            }
            return "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.$cleanVer.GenerativeService.BidiGenerateContent?key=$apiKey"
        }

        fun isAffectiveSchemaRejection(closeCode: Int, reasonText: String): Boolean {
            val lower = reasonText.lowercase()
            val codeMatches = closeCode == 1007 || closeCode == 1008 || closeCode == 400
            val schemaKeyword = lower.contains("enableaffectivedialog") ||
                lower.contains("enable_affective_dialog") ||
                lower.contains("unknown name") ||
                lower.contains("cannot find field") ||
                lower.contains("invalid json payload") ||
                lower.contains("invalid argument") ||
                lower.contains("unsupported")
            return (codeMatches && schemaKeyword) ||
                lower.contains("enableaffectivedialog") ||
                lower.contains("enable_affective_dialog")
        }

        /**
         * Performs a fast HTTP validation of a user-entered Gemini API key for the
         * "Save & Test Key" action in Settings.
         */
        suspend fun validateApiKey(
            apiKey: String,
            baseUrl: String = "https://generativelanguage.googleapis.com"
        ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
            val clean = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(apiKey)
            if (!com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(clean)) {
                return@withContext false to "Enter a valid Gemini API key (at least 10 chars, no spaces)"
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
                .build()
            val url = "${baseUrl.trimEnd('/')}/v1beta/models?pageSize=1&key=$clean"
            try {
                client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                    when {
                        resp.isSuccessful -> true to "Valid & Ready"
                        resp.code in listOf(401, 403) -> false to "Invalid API key (HTTP ${resp.code})"
                        resp.code == 400 -> {
                            val bodyLower = resp.body?.string()?.lowercase().orEmpty()
                            if (bodyLower.contains("api_key_invalid") ||
                                bodyLower.contains("api key not valid") ||
                                bodyLower.contains("invalid api key")
                            ) {
                                false to "Invalid API key (HTTP 400)"
                            } else {
                                false to "API rejected request (HTTP 400)"
                            }
                        }
                        resp.code == 429 -> true to "Valid key (rate-limited HTTP 429)"
                        else -> false to "Validation error (HTTP ${resp.code})"
                    }
                }
            } catch (e: Exception) {
                false to "Network unreachable (${e.message ?: "check internet"})"
            }
        }

        const val OPT_FIELD_PROACTIVE_AUDIO = "proactiveAudio"
        const val OPT_FIELD_SESSION_RESUMPTION = "sessionResumption"
        const val OPT_FIELD_CONTEXT_COMPRESSION = "contextWindowCompression"
        const val OPT_FIELD_THINKING_CONFIG = "thinkingConfig"
        const val OPT_FIELD_PREFIX_PADDING = "prefixPaddingMs"
        const val OPT_FIELD_SILENCE_DURATION = "silenceDurationMs"
        const val OPT_FIELD_END_SENSITIVITY = "endOfSpeechSensitivity"
        const val OPT_FIELD_AFFECTIVE = "enableAffectiveDialog"
        const val MAX_REPLAY_QUEUE_SIZE = 16
        const val RESUMPTION_HANDLE_MAX_AGE_MS = 55L * 60_000L
        const val DEFAULT_PREFIX_PADDING_MS = 300
        const val DEFAULT_SILENCE_DURATION_MS = 1_100
        const val CONTEXT_COMPRESSION_TRIGGER_TOKENS = 24_000
        const val CONTEXT_COMPRESSION_TARGET_TOKENS = 12_000
        const val QUICK_RESUME_GAP_MS = 3L * 60_000L

        /**
         * Official Gemini Live API capability gate:
         * `enableAffectiveDialog: true` is supported ONLY on `gemini-2.5-flash-native-audio*`
         * (OMITTED completely on `gemini-live-1`, `gemini-4-live`, `gemini-3.8-live`, and `gemini-3.1-flash-live-preview`).
         */
        fun isAffectiveDialogSupportedModel(modelId: String): Boolean {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            return clean.startsWith("gemini-2.5-flash-native-audio")
        }

        fun isGemini25Model(modelId: String): Boolean {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            return clean.startsWith("gemini-2.5")
        }

        fun detectUnsupportedOptionalField(reasonText: String): String? {
            val lower = reasonText.lowercase()
            return when {
                lower.contains("proactiveaudio") || lower.contains("proactive_audio") || lower.contains("proactivity") ->
                    OPT_FIELD_PROACTIVE_AUDIO
                lower.contains("sessionresumption") || lower.contains("session_resumption") ->
                    OPT_FIELD_SESSION_RESUMPTION
                lower.contains("contextwindowcompression") || lower.contains("context_window_compression") ||
                    lower.contains("slidingwindow") || lower.contains("sliding_window") ->
                    OPT_FIELD_CONTEXT_COMPRESSION
                lower.contains("thinkingconfig") || lower.contains("thinking_config") ||
                    lower.contains("thinkinglevel") || lower.contains("thinking_level") ->
                    OPT_FIELD_THINKING_CONFIG
                lower.contains("prefixpaddingms") || lower.contains("prefix_padding_ms") ->
                    OPT_FIELD_PREFIX_PADDING
                lower.contains("silencedurationms") || lower.contains("silence_duration_ms") ->
                    OPT_FIELD_SILENCE_DURATION
                lower.contains("endofspeechsensitivity") || lower.contains("end_of_speech_sensitivity") ->
                    OPT_FIELD_END_SENSITIVITY
                lower.contains("enableaffectivedialog") || lower.contains("enable_affective_dialog") ->
                    OPT_FIELD_AFFECTIVE
                else -> null
            }
        }

        private val combinedSearchUnsupportedModels = ConcurrentHashMap.newKeySet<String>()

        internal fun isCombinedSearchUnsupported(modelId: String): Boolean {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            return combinedSearchUnsupportedModels.contains(clean)
        }

        fun clearCombinedSearchCacheForTesting() {
            combinedSearchUnsupportedModels.clear()
        }

        fun buildSetupPayload(
            systemInstruction: String,
            functionDeclarations: JSONArray = JSONArray(),
            webSearchEnabled: Boolean = true,
            includeGoogleSearch: Boolean = webSearchEnabled,
            visionEnabled: Boolean = false,
            modelId: String = GeminiModelResolver.fallbackPrimaryLiveCandidate().modelId,
            voiceName: String = AssistantPersonality.LIVE_VOICE_NAME,
            enableAffectiveDialog: Boolean = false,
            temperature: Double = DEFAULT_LIVE_TEMPERATURE,
            enableProactiveAudio: Boolean = true,
            enableSessionResumption: Boolean = true,
            sessionResumptionHandle: String? = null,
            enableContextWindowCompression: Boolean = true,
            enableMinimalThinking: Boolean = false,
            prefixPaddingMs: Int? = DEFAULT_PREFIX_PADDING_MS,
            silenceDurationMs: Int? = DEFAULT_SILENCE_DURATION_MS,
            includeEndOfSpeechSensitivity: Boolean = true
        ): JSONObject {
            val toolsArr = JSONArray()
            if (functionDeclarations.length() > 0) {
                toolsArr.put(JSONObject().put("functionDeclarations", functionDeclarations))
            }
            if (webSearchEnabled && includeGoogleSearch) {
                toolsArr.put(JSONObject().put("googleSearch", JSONObject()))
            }

            val safeVoice = AssistantPersonality.sanitizePrebuiltVoiceName(voiceName)
            val normalizedModelId = modelId.trim().let {
                if (it.startsWith("models/")) it else "models/$it"
            }
            val safeTemp = temperature.coerceIn(0.1, 1.4)

            val aadObj = JSONObject().apply {
                put("disabled", false)
                if (prefixPaddingMs != null) {
                    put("prefixPaddingMs", prefixPaddingMs.coerceIn(50, 500))
                }
                if (silenceDurationMs != null) {
                    put("silenceDurationMs", silenceDurationMs.coerceIn(250, 1_500))
                }
                if (includeEndOfSpeechSensitivity) {
                    put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
                    put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                }
            }

            return JSONObject().apply {
                put(
                    "setup",
                    JSONObject().apply {
                        put("model", normalizedModelId)
                        put(
                            "generationConfig",
                            JSONObject().apply {
                                put("responseModalities", JSONArray().put("AUDIO"))
                                put("temperature", safeTemp)
                                if (enableAffectiveDialog && isAffectiveDialogSupportedModel(normalizedModelId)) {
                                    put("enableAffectiveDialog", true)
                                }
                                // Model-safe thinkingConfig: omitted by default across Live models;
                                // never send thinkingLevel to gemini-2.5-* models.
                                if (enableMinimalThinking && !isGemini25Model(normalizedModelId)) {
                                    put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                                }
                                put(
                                    "speechConfig",
                                    JSONObject().put(
                                        "voiceConfig",
                                        JSONObject().put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", safeVoice)
                                        )
                                    )
                                )
                            }
                        )
                        // Post-Approval Lock #3: NEVER emit proactiveAudio = false (send only true or omit).
                        if (enableProactiveAudio) {
                            put("proactivity", JSONObject().put("proactiveAudio", true))
                        }
                        if (enableSessionResumption) {
                            val srObj = JSONObject()
                            val cleanHandle = sessionResumptionHandle?.trim().orEmpty()
                            if (cleanHandle.isNotEmpty()) {
                                srObj.put("handle", cleanHandle)
                            }
                            put("sessionResumption", srObj)
                        }
                        if (enableContextWindowCompression) {
                            put(
                                "contextWindowCompression",
                                JSONObject()
                                    .put("triggerTokens", CONTEXT_COMPRESSION_TRIGGER_TOKENS)
                                    .put(
                                        "slidingWindow",
                                        JSONObject().put("targetTokens", CONTEXT_COMPRESSION_TARGET_TOKENS)
                                    )
                            )
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordContextCompressionActive(true)
                        } else {
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordContextCompressionActive(false)
                        }
                        put("inputAudioTranscription", JSONObject())
                        put("outputAudioTranscription", JSONObject())
                        put(
                            "realtimeInputConfig",
                            JSONObject()
                                .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                                .put("automaticActivityDetection", aadObj)
                        )
                        put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", systemInstruction))
                            )
                        )
                        if (toolsArr.length() > 0) {
                            put("tools", toolsArr)
                        }
                    }
                )
            }
        }

        fun buildAudioStreamEndPayload(): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put("audioStreamEnd", true)
            )
        }

        private val lastWhisperHashLock = Any()
        @Volatile
        private var lastWhisperCanonical: String = ""

        /**
         * Delta-only mid-call whisper deduplication: skips re-sending identical state whispers
         * to prevent latency creep and redundant prompt bloat during continuous calls.
         */
        private val RAW_TELEMETRY_KV_REGEX = Regex(
            "(?i)\\b(?:valence|arousal|attachment|hurt|dominance|hurtscore|receptivity)\\s*[:=]\\s*[-+]?\\d+(?:\\.\\d+)?(?:/\\d+|%)?\\s*[,;|·]*"
        )

        /**
         * Strips raw numeric affective telemetry (e.g. `Valence=0.45`, `Hurt=12/75`, `Attachment=90%`)
         * from `[INTERNAL_CONTEXT_DO_NOT_READ_ALOUD]` whispers so Gemini Live never sounds robotic
         * or accidentally reads metrics aloud.
         */
        @JvmStatic
        fun sanitizeInternalContextWhisper(raw: String): String {
            return RAW_TELEMETRY_KV_REGEX.replace(raw.trim(), " ")
                .replace(Regex("\\s{2,}"), " ")
                .replace(Regex("\\s+([.,;|])"), "$1")
                .trim()
                .trimEnd(',', ';', '|', '·')
                .trim()
        }

        fun shouldSuppressDuplicateWhisper(whisperText: String): Boolean {
            val canonical = whisperText.trim().lowercase().replace(Regex("\\s+"), " ")
            if (canonical.isEmpty()) return true
            synchronized(lastWhisperHashLock) {
                if (canonical == lastWhisperCanonical) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordWhisperSuppressedDedup()
                    return true
                }
                lastWhisperCanonical = canonical
                return false
            }
        }

        fun resetWhisperDedup() {
            synchronized(lastWhisperHashLock) {
                lastWhisperCanonical = ""
            }
        }

        /**
         * Gap-aware spontaneous opener selector for `setupComplete`:
         * - Respectful `aap/apni` tone across Hinglish, Benglish, and English (zero `tu/tum/tomar`).
         * - `< 3 min` gap -> ultra-brief natural pickup (zero re-introduction)
         * - `>= 3 min` gap -> fresh natural opener matching active 3-language register
         * - Wingman active -> calm, dignified brief cue
         */
        fun buildGapAwareSessionOpener(
            gapSinceLastSessionMs: Long,
            isWingmanActive: Boolean,
            register: com.jarvis.assistant.data.AssistantLanguage
        ): String {
            if (isWingmanActive) {
                return when (register) {
                    com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> "Haan, sun raha hoon."
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Hyan, shunchi."
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "Listening."
                }
            }
            val quickPickup = gapSinceLastSessionMs in 1L until QUICK_RESUME_GAP_MS
            return if (quickPickup) {
                when (register) {
                    com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> "Haan bataiye?"
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Hyan bolun?"
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "Go ahead?"
                }
            } else {
                when (register) {
                    com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> "Haan bataiye, kya karna hai?"
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Hyan bolun, ki korte hobe?"
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "What do you need?"
                }
            }
        }

        fun buildRealtimeAudioPayload(base64Pcm16k: String): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", base64Pcm16k)
                )
            )
        }

        fun buildRealtimeImagePayload(base64Jpeg: String): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "video",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", base64Jpeg)
                )
            )
        }

        fun buildRealtimeTextPayload(text: String): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put("text", text.trim())
            )
        }

        fun buildSystemStatusUpdatePayload(statusNote: String): JSONObject {
            return JSONObject().put(
                "clientContent",
                JSONObject().apply {
                    put(
                        "turns",
                        JSONArray().put(
                            JSONObject().apply {
                                put("role", "user")
                                put("parts", JSONArray().put(JSONObject().put("text", statusNote.trim())))
                            }
                        )
                    )
                    put("turnComplete", false)
                }
            )
        }
    }
}
