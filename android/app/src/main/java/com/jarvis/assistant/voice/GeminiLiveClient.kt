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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

interface GeminiLiveCallbacks {
    fun onStateChanged(state: LiveConnectionState, detail: String = "")
    fun onAudioOutput(pcm24kBytes: ByteArray)
    fun onBargeInInterrupted()
    fun onUserTranscript(text: String)
    fun onAssistantTranscript(text: String, turnComplete: Boolean)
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
    private val appContext: android.content.Context? = null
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
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val intentionallyClosed = AtomicBoolean(true)
    private val setupComplete = AtomicBoolean(false)
    private val currentlyInSpeakingState = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)
    private val modelCandidateIndex = AtomicInteger(0)
    private val socketGeneration = AtomicLong(0L)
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
    private val didForceRefreshOnReject = AtomicBoolean(false)
    // V6 Override #2: Track individual stripped optional fields on 1007/1008 without crash-looping
    private val strippedOptionalSetupFields = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val pendingTurnBoundaryWhispers = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile
    private var lastLiveSessionEndedAtMs: Long = 0L
    private val resolvedLiveCandidates = AtomicReference<List<LiveModelCandidate>>(
        AssistantPersonality.LIVE_MODEL_CANDIDATES.map { modelId ->
            LiveModelCandidate(
                modelId = modelId,
                discoveredApiVersions = setOf(LIVE_API_VERSION_AFFECTIVE, LIVE_API_VERSION_COMPAT),
                supportsNativeAudio = modelId.contains("native-audio", ignoreCase = true),
                fromListModels = false
            )
        }
    )

    val isAffectiveDialogEnabled: Boolean
        get() = affectiveDialogEnabledForSession.get() &&
            !triedCompatOnCurrentCandidate.get() &&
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

                // 1. Always drain control/toolResponse/clientContent turns first
                while (true) {
                    val priorityPayload = prioritySendChannel.tryReceive().getOrNull() ?: break
                    didSend = true
                    if (!intentionallyClosed.get()) {
                        runCatching { webSocket?.send(priorityPayload) }
                    }
                }

                // 2. Drain live PCM audio while yielding immediately if a high-priority payload arrives
                var audioBatchCount = 0
                while (audioBatchCount < 6) {
                    val preempt = prioritySendChannel.tryReceive().getOrNull()
                    if (preempt != null) {
                        didSend = true
                        if (!intentionallyClosed.get()) {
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
                    if (!intentionallyClosed.get()) {
                        runCatching { webSocket?.send(priorityPayload) }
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
        enableAffectiveDialog: Boolean = true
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
        didForceRefreshOnReject.set(false)
        strippedOptionalSetupFields.clear()
        pendingTurnBoundaryWhispers.clear()
        intentionallyClosed.set(false)
        setupComplete.set(false)
        reconnectAttempts.set(0)
        modelCandidateIndex.set(0)
        reconnectJob?.cancel()

        if (!wsUrlOverride.isNullOrBlank()) {
            resolvedLiveCandidates.set(
                AssistantPersonality.LIVE_MODEL_CANDIDATES.map { modelId ->
                    LiveModelCandidate(
                        modelId = modelId,
                        discoveredApiVersions = setOf(LIVE_API_VERSION_AFFECTIVE, LIVE_API_VERSION_COMPAT),
                        supportsNativeAudio = modelId.contains("native-audio", ignoreCase = true),
                        fromListModels = false
                    )
                }
            )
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
        intentionallyClosed.set(true)
        socketGeneration.incrementAndGet()
        setupComplete.set(false)
        currentlyInSpeakingState.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        clearOutboundQueues()
        val activeWs = webSocket
        webSocket = null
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

    fun shutdown() {
        disconnect()
        scope.cancel()
        runCatching { prioritySendChannel.close() }
        runCatching { audioSendChannel.close() }
        runCatching { writerWakeSignal.close() }
        runCatching { wsWriterExecutor.shutdownNow() }
        runCatching {
            okHttp.dispatcher.executorService.shutdown()
            if (!okHttp.dispatcher.executorService.awaitTermination(250, TimeUnit.MILLISECONDS)) {
                okHttp.dispatcher.executorService.shutdownNow()
            }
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
        if (!setupComplete.get() || intentionallyClosed.get() || text.isBlank()) return
        if (webSocket == null) return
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
        prioritySendChannel.trySend(payload.toString())
        writerWakeSignal.trySend(Unit)
    }

    /**
     * Sends a lightweight, non-interrupting `clientContent` (`turnComplete = false`) status note
     * into an active Gemini Live session (e.g. when Web Search is toggled ON/OFF mid-call)
     * without tearing down the WebSocket or sending a forbidden duplicate `setup` frame.
     */
    fun sendSystemStatusUpdate(statusNote: String): Boolean {
        if (!setupComplete.get() || intentionallyClosed.get() || statusNote.isBlank()) return false
        if (webSocket == null) return false
        val payload = buildSystemStatusUpdatePayload(statusNote)
        val queued = prioritySendChannel.trySend(payload.toString()).isSuccess
        if (queued) {
            writerWakeSignal.trySend(Unit)
        }
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveMidCallWhisper(
            whisperText = statusNote,
            sent = queued
        )
        return queued
    }

    /**
     * Strict `!isModelSpeaking` turn-boundary whisper gate:
     * Never injects context notes mid-utterance while Gemini is speaking; queues safely
     * and dispatches immediately on `turnComplete`.
     */
    fun sendTurnBoundaryWhisper(statusNote: String): Boolean {
        val clean = statusNote.trim()
        if (clean.isEmpty() || !setupComplete.get() || intentionallyClosed.get()) return false
        if (currentlyInSpeakingState.get()) {
            if (pendingTurnBoundaryWhispers.size < 4) {
                pendingTurnBoundaryWhispers.offer(clean)
            }
            return true
        }
        return sendSystemStatusUpdate(clean)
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
        }
        return queued
    }

    private fun flushPendingTurnBoundaryWhispers() {
        if (currentlyInSpeakingState.get() || !setupComplete.get() || intentionallyClosed.get()) return
        while (true) {
            val note = pendingTurnBoundaryWhispers.poll() ?: break
            sendSystemStatusUpdate(note)
        }
    }

    private fun openSocketInternal() {
        try {
            webSocket?.cancel()
        } catch (e: Exception) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "GeminiLiveClient",
                "Previous socket cancel warning",
                e
            )
        }
        setupComplete.set(false)
        val attempt = reconnectAttempts.get()
        callbacks.onStateChanged(
            if (attempt > 0) LiveConnectionState.RECONNECTING else LiveConnectionState.CONNECTING,
            if (attempt > 0) "Reconnecting ($attempt/$maxReconnectAttempts)..." else "Connecting to Gemini Live..."
        )

        val candidates = resolvedLiveCandidates.get()
        val candidate = candidates.getOrElse(modelCandidateIndex.get()) {
            LiveModelCandidate(
                modelId = AssistantPersonality.LIVE_MODEL_ID,
                discoveredApiVersions = setOf(LIVE_API_VERSION_AFFECTIVE, LIVE_API_VERSION_COMPAT),
                supportsNativeAudio = true,
                fromListModels = false
            )
        }
        val selectedModel = candidate.modelId
        val useAffective = affectiveDialogEnabledForSession.get() && !triedCompatOnCurrentCandidate.get()
        val apiVersion = if (useAffective) LIVE_API_VERSION_AFFECTIVE else candidate.preferredCompatApiVersion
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
        val gen = socketGeneration.incrementAndGet()

        webSocket = okHttp.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) {
                        ws.cancel()
                        return
                    }
                    val setupPayload = buildSetupPayload(
                        systemInstruction = activeSystemInstruction,
                        functionDeclarations = activeFunctionDeclarations,
                        webSearchEnabled = activeWebSearchEnabled,
                        modelId = selectedModel,
                        voiceName = activeVoiceName,
                        enableAffectiveDialog = useAffective && !strippedOptionalSetupFields.contains(OPT_FIELD_AFFECTIVE),
                        temperature = DEFAULT_LIVE_TEMPERATURE,
                        enableProactiveAudio = !strippedOptionalSetupFields.contains(OPT_FIELD_PROACTIVE_AUDIO),
                        enableSessionResumption = !strippedOptionalSetupFields.contains(OPT_FIELD_SESSION_RESUMPTION),
                        prefixPaddingMs = if (strippedOptionalSetupFields.contains(OPT_FIELD_PREFIX_PADDING)) null else DEFAULT_PREFIX_PADDING_MS,
                        silenceDurationMs = if (strippedOptionalSetupFields.contains(OPT_FIELD_SILENCE_DURATION)) null else DEFAULT_SILENCE_DURATION_MS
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
                    ws.close(1000, null)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (intentionallyClosed.get() || gen != socketGeneration.get()) return
                    val wasSetup = setupComplete.getAndSet(false)

                    val lowerReason = reason.lowercase()
                    if (isAuthFailureReason(code, lowerReason)) {
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.AUTH_ERROR,
                            "Invalid Gemini API key. Tap to update your key in Settings."
                        )
                        return
                    }
                    if (isQuotaFailureReason(code, lowerReason)) {
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.QUOTA_ERROR,
                            "Gemini API quota or rate limit reached. Wait a moment and retry."
                        )
                        return
                    }
                    if (!wasSetup && tryStripUnsupportedOptionalFieldOnReject(code, lowerReason)) {
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            "GeminiLiveClient",
                            "Setup rejected optional field on $selectedModel (code=$code: $reason) — stripped field and retrying seamlessly"
                        )
                        openSocketInternal()
                        return
                    }
                    if (!wasSetup && shouldRetrySameCandidateWithoutAffective(code, lowerReason, candidate, useAffective)) {
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            "GeminiLiveClient",
                            "Setup rejected on $selectedModel ($apiVersion, code=$code: $reason) — retrying ${candidate.preferredCompatApiVersion} without affective dialog"
                        )
                        openSocketInternal()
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
                    val wasSetup = setupComplete.getAndSet(false)

                    val httpCode = response?.code ?: 0
                    val respErr = try { response?.body?.string()?.lowercase().orEmpty() } catch (_: Exception) { "" }
                    val errMsg = ((t.message ?: "") + " " + respErr).lowercase()
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        "GeminiLiveClient",
                        "WebSocket failure (HTTP $httpCode)",
                        t
                    )
                    if (isAuthFailureReason(httpCode, errMsg)) {
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.AUTH_ERROR,
                            "Gemini API key rejected${if (httpCode > 0) " (HTTP $httpCode)" else ""}. Check Settings."
                        )
                        return
                    }
                    if (httpCode == 429 || isQuotaFailureReason(httpCode, errMsg)) {
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.QUOTA_ERROR,
                            "Gemini API rate limit reached (HTTP 429). Please retry shortly."
                        )
                        return
                    }
                    if (!wasSetup && shouldRetrySameCandidateWithoutAffective(httpCode, errMsg, candidate, useAffective)) {
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            "GeminiLiveClient",
                            "Handshake rejected $apiVersion on $selectedModel ($httpCode) — falling back to ${candidate.preferredCompatApiVersion}"
                        )
                        openSocketInternal()
                        return
                    }
                    if (!wasSetup && isModelRejectedReason(httpCode, errMsg)) {
                        advanceCandidateOrRefreshAndRetry(
                            failureDetail = "Gemini Live model unavailable (${if (httpCode > 0) "HTTP $httpCode" else t.message ?: "rejected"})."
                        )
                        return
                    }

                    scheduleReconnect(t.message ?: "Network error")
                }
            }
        )
    }

    private fun isAuthFailureReason(code: Int, lowerText: String): Boolean {
        return code in listOf(401, 403) ||
            lowerText.contains("api_key_invalid") ||
            lowerText.contains("api key not valid") ||
            lowerText.contains("invalid api key") ||
            lowerText.contains("permission_denied") ||
            lowerText.contains("unauthenticated") ||
            lowerText.contains("401") ||
            lowerText.contains("403")
    }

    private fun isQuotaFailureReason(code: Int, lowerText: String): Boolean {
        return code == 429 ||
            lowerText.contains("resource_exhausted") ||
            lowerText.contains("quota") ||
            lowerText.contains("rate limit") ||
            lowerText.contains("429")
    }

    private fun shouldRetrySameCandidateWithoutAffective(
        code: Int,
        lowerText: String,
        candidate: LiveModelCandidate,
        currentlyUsingAffective: Boolean
    ): Boolean {
        if (!currentlyUsingAffective) return false
        val isAffectiveSchema = isAffectiveSchemaRejectionReason(code, lowerText)
        val isV1AlphaDiscoveryFallback = candidate.fromListModels &&
            candidate.discoveredApiVersions.contains(LIVE_API_VERSION_COMPAT) &&
            (code == 1007 || code == 1008 || lowerText.contains(LIVE_API_VERSION_AFFECTIVE))
        if (!isAffectiveSchema && !isV1AlphaDiscoveryFallback) return false
        return triedCompatOnCurrentCandidate.compareAndSet(false, true)
    }

    private fun advanceCandidateOrRefreshAndRetry(failureDetail: String) {
        val currentList = resolvedLiveCandidates.get()
        val failedModel = currentList.getOrNull(modelCandidateIndex.get())?.modelId.orEmpty()
        val nextIdx = modelCandidateIndex.incrementAndGet()
        triedCompatOnCurrentCandidate.set(false)
        if (nextIdx < currentList.size) {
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
                    openSocketInternal()
                } else {
                    intentionallyClosed.set(true)
                    callbacks.onStateChanged(LiveConnectionState.ERROR, failureDetail)
                }
            }
            return
        }
        intentionallyClosed.set(true)
        callbacks.onStateChanged(LiveConnectionState.ERROR, failureDetail)
    }

    /**
     * Override #2: Graceful 1007/1008 single-field setup-payload downgrade.
     * Strips ONLY the specific unsupported optional field and triggers a single seamless reconnect
     * instead of failing or crash-looping.
     */
    internal fun tryStripUnsupportedOptionalFieldOnReject(code: Int, lowerReason: String): Boolean {
        if (code != 1007 && code != 1008 && code != 400) return false
        val fieldToStrip = detectUnsupportedOptionalField(lowerReason) ?: return false
        val newlyStripped = strippedOptionalSetupFields.add(fieldToStrip)
        if (fieldToStrip == OPT_FIELD_AFFECTIVE) {
            val switchedToCompat = triedCompatOnCurrentCandidate.compareAndSet(false, true)
            return newlyStripped || switchedToCompat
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
            val errMessage = errObj.optString("message", "JARVIS Live error")
            val lower = errMessage.lowercase()
            if (isAuthFailureReason(code, lower)) {
                intentionallyClosed.set(true)
                ws.close(1000, "Auth error")
                callbacks.onStateChanged(LiveConnectionState.AUTH_ERROR, errMessage)
                return
            }
            if (isQuotaFailureReason(code, lower)) {
                intentionallyClosed.set(true)
                ws.close(1000, "Quota error")
                callbacks.onStateChanged(LiveConnectionState.QUOTA_ERROR, errMessage)
                return
            }
            val activeList = resolvedLiveCandidates.get()
            val curCandidate = activeList.getOrNull(modelCandidateIndex.get()) ?: LiveModelCandidate(
                modelId = AssistantPersonality.LIVE_MODEL_ID,
                discoveredApiVersions = setOf(LIVE_API_VERSION_AFFECTIVE, LIVE_API_VERSION_COMPAT),
                supportsNativeAudio = true,
                fromListModels = false
            )
            val currentlyAffective = affectiveDialogEnabledForSession.get() && !triedCompatOnCurrentCandidate.get()
            if (!setupComplete.get() && tryStripUnsupportedOptionalFieldOnReject(code, lower)) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Server rejected optional setup field ($code: $errMessage) — stripped field and retrying seamlessly"
                )
                runCatching { ws.close(1000, "Optional field downgrade") }
                openSocketInternal()
                return
            }
            if (!setupComplete.get() && shouldRetrySameCandidateWithoutAffective(code, lower, curCandidate, currentlyAffective)) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "GeminiLiveClient",
                    "Server rejected setup ($code: $errMessage) — retrying ${curCandidate.preferredCompatApiVersion} without affective dialog"
                )
                runCatching { ws.close(1000, "Compat fallback") }
                openSocketInternal()
                return
            }
            if (!setupComplete.get() && isModelRejectedReason(code, lower)) {
                strippedOptionalSetupFields.clear()
                runCatching { ws.close(1000, "Trying fallback model") }
                advanceCandidateOrRefreshAndRetry("JARVIS Live connection unavailable: $errMessage")
                return
            }
            intentionallyClosed.set(true)
            ws.close(1000, "Server error")
            callbacks.onStateChanged(LiveConnectionState.ERROR, errMessage)
            return
        }

        if (msg.has("setupComplete")) {
            setupComplete.set(true)
            currentlyInSpeakingState.set(false)
            reconnectAttempts.set(0)
            callbacks.onStateChanged(LiveConnectionState.LISTENING, "Live connected")
            return
        }

        val serverContent = msg.optJSONObject("serverContent")
        if (serverContent != null) {
            if (serverContent.optBoolean("interrupted", false)) {
                currentlyInSpeakingState.set(false)
                callbacks.onBargeInInterrupted()
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
            }

            val inputTx = serverContent.optJSONObject("inputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (inputTx.isNotEmpty()) {
                callbacks.onUserTranscript(inputTx)
            }

            val outputTx = serverContent.optJSONObject("outputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (outputTx.isNotEmpty()) {
                callbacks.onAssistantTranscript(outputTx, false)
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
                                if (!currentlyInSpeakingState.getAndSet(true)) {
                                    callbacks.onStateChanged(LiveConnectionState.SPEAKING)
                                }
                                callbacks.onAudioOutput(pcm)
                            }
                        }
                    }
                    // Skip internal Gemini thinking/thought parts so reasoning never pollutes live captions.
                    // Also avoid duplicating text if outputTranscription already emitted text in this frame.
                    if (!part.optBoolean("thought", false) && outputTx.isEmpty()) {
                        val textPart = part.optString("text", "").trim()
                        if (textPart.isNotEmpty()) {
                            callbacks.onAssistantTranscript(textPart, false)
                        }
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                currentlyInSpeakingState.set(false)
                callbacks.onAssistantTranscript("", true)
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
                flushPendingTurnBoundaryWhispers()
            }
        }

        val toolCall = msg.optJSONObject("toolCall")
        val fnCalls = toolCall?.optJSONArray("functionCalls")
        if (fnCalls != null && fnCalls.length() > 0) {
            currentlyInSpeakingState.set(false)
            callbacks.onStateChanged(LiveConnectionState.THINKING, "Running device action...")
            scope.launch {
                val responses = JSONArray()
                for (i in 0 until fnCalls.length()) {
                    val callObj = fnCalls.optJSONObject(i) ?: continue
                    val callId = callObj.optString("id", "call_$i")
                    val fnName = callObj.optString("name", "")
                    val args = callObj.optJSONObject("args") ?: JSONObject()
                    val resultObj = try {
                        callbacks.onToolCall(fnName, args)
                    } catch (e: Exception) {
                        JSONObject().put("ok", false).put("error", e.message ?: "Tool failed")
                    }
                    val safeResultObj = if (resultObj.length() > 0) {
                        resultObj
                    } else {
                        JSONObject().put("ok", true)
                    }
                    responses.put(
                        JSONObject().apply {
                            put("id", callId)
                            put("name", fnName)
                            put("response", safeResultObj)
                        }
                    )
                }
                val toolResponsePayload = JSONObject().apply {
                    put(
                        "toolResponse",
                        JSONObject().put("functionResponses", responses)
                    )
                }
                if (!intentionallyClosed.get()) {
                    prioritySendChannel.send(toolResponsePayload.toString())
                    writerWakeSignal.trySend(Unit)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 4
        const val DEFAULT_LIVE_TEMPERATURE = 0.9
        const val LIVE_API_VERSION_AFFECTIVE = "v1alpha"
        const val LIVE_API_VERSION_COMPAT = "v1beta"

        fun buildWebSocketUrl(apiKey: String, enableAffectiveDialog: Boolean = true): String {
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
        const val OPT_FIELD_PREFIX_PADDING = "prefixPaddingMs"
        const val OPT_FIELD_SILENCE_DURATION = "silenceDurationMs"
        const val OPT_FIELD_AFFECTIVE = "enableAffectiveDialog"
        const val DEFAULT_PREFIX_PADDING_MS = 200
        const val DEFAULT_SILENCE_DURATION_MS = 550
        const val QUICK_RESUME_GAP_MS = 3L * 60_000L

        fun detectUnsupportedOptionalField(reasonText: String): String? {
            val lower = reasonText.lowercase()
            return when {
                lower.contains("proactiveaudio") || lower.contains("proactive_audio") || lower.contains("proactivity") ->
                    OPT_FIELD_PROACTIVE_AUDIO
                lower.contains("sessionresumption") || lower.contains("session_resumption") ->
                    OPT_FIELD_SESSION_RESUMPTION
                lower.contains("prefixpaddingms") || lower.contains("prefix_padding_ms") ->
                    OPT_FIELD_PREFIX_PADDING
                lower.contains("silencedurationms") || lower.contains("silence_duration_ms") ->
                    OPT_FIELD_SILENCE_DURATION
                lower.contains("enableaffectivedialog") || lower.contains("enable_affective_dialog") ->
                    OPT_FIELD_AFFECTIVE
                else -> null
            }
        }

        fun buildSetupPayload(
            systemInstruction: String,
            functionDeclarations: JSONArray = JSONArray(),
            webSearchEnabled: Boolean = true,
            visionEnabled: Boolean = false,
            modelId: String = AssistantPersonality.LIVE_MODEL_ID,
            voiceName: String = AssistantPersonality.LIVE_VOICE_NAME,
            enableAffectiveDialog: Boolean = true,
            temperature: Double = DEFAULT_LIVE_TEMPERATURE,
            enableProactiveAudio: Boolean = true,
            enableSessionResumption: Boolean = true,
            prefixPaddingMs: Int? = DEFAULT_PREFIX_PADDING_MS,
            silenceDurationMs: Int? = DEFAULT_SILENCE_DURATION_MS
        ): JSONObject {
            val toolsArr = JSONArray()
            if (functionDeclarations.length() > 0) {
                toolsArr.put(JSONObject().put("functionDeclarations", functionDeclarations))
            } else if (webSearchEnabled) {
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
                                if (enableAffectiveDialog) {
                                    put("enableAffectiveDialog", true)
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
                        if (enableProactiveAudio) {
                            put("proactivity", JSONObject().put("proactiveAudio", true))
                        }
                        if (enableSessionResumption) {
                            put("sessionResumption", JSONObject())
                        }
                        put("inputAudioTranscription", JSONObject())
                        put("outputAudioTranscription", JSONObject())
                        put(
                            "realtimeInputConfig",
                            JSONObject().put("automaticActivityDetection", aadObj)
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

        /**
         * Gap-aware spontaneous opener selector for `setupComplete`:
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
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Haan, shunchi."
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "Listening."
                }
            }
            val quickPickup = gapSinceLastSessionMs in 1L until QUICK_RESUME_GAP_MS
            return if (quickPickup) {
                when (register) {
                    com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> "Haan bol?"
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Haan bolo?"
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "Yeah, go ahead?"
                }
            } else {
                when (register) {
                    com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> "Haan sun, kya scene chal raha hai?"
                    com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> "Haan shono, ki khobor?"
                    com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> "Hey, what's on your mind?"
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
