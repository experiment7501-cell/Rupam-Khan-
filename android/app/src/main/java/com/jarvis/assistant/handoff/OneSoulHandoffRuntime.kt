package com.jarvis.assistant.handoff

import android.content.Context
import com.jarvis.assistant.automation.PendingTierCConfirmation
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LanguageSoulEngine
import com.jarvis.assistant.hyperawareness.Layer7ShieldContext
import com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
import com.jarvis.assistant.memory.OfflineContinuityEntry
import com.jarvis.assistant.memory.TimelineEventRecord
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-scoped Wave 5 Android <-> PC Nervous System Runtime anchored by `JarvisVoiceService`.
 *
 * Responsibilities:
 * - Idempotent attachment to [ZeroTouchPcTunnel] (`supportsPush: true` live stream)
 * - Persisted monotonic `android_revision` + `last_applied_pc_revision` + bounded crash-safe outbox (`<= 50`)
 * - Coalesced `1.5s` live delta sync (`one_soul_sync`) with Wave 4.5 transcript & memory hygiene
 * - Inbound `one_soul_sync` merge hydrating `LanguageSoulEngine`, `LivingVaultsSoulBridge`,
 *   and `UnifiedTimelineRepository`
 * - Single-arbitrator ritual routing (`PC` when snapshot `<= 75s` & `idle_seconds < 90`, else `Phone`)
 * - Forwarding PC `ritual_friction_skip` & `pc_pattern_signal` into `AdaptiveHabitAndTasteEngine`
 * - Unified Confirmation Arbiter (resolves ONLY the latest non-expired pending approval across
 *   Wave 4.5 local Android OR Wave 5 PC — never both!)
 * - Bidirectional YouTube exact-timestamp teleport (explicit `pause` on ACK) + safe streaming file receiver
 * - Priority proactive speech + `10.0s` auto-mic routing via [ProactiveSpeechMicArbiter]
 */
class OneSoulHandoffRuntime private constructor(private val appContext: Context) {

    companion object {
        const val PREFS_NAME = "jarvis_one_soul_handoff_v5"
        private const val KEY_ANDROID_REV = "android_revision"
        private const val KEY_LAST_PC_REV = "last_applied_pc_revision"
        private const val KEY_OUTBOX_JSON = "atomic_outbox_json"
        const val MAX_OUTBOX_ITEMS = 50
        const val DELTA_COALESCE_MS = 1_500L
        const val DEFAULT_APPROVAL_TTL_MS = 45_000L
        const val PATTERN_PROPOSAL_TTL_MS = 60_000L

        @Volatile
        private var instance: OneSoulHandoffRuntime? = null

        fun getInstance(context: Context): OneSoulHandoffRuntime {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: OneSoulHandoffRuntime(context.applicationContext).also { instance = it }
            }
        }

        private const val KEY_PENDING_API_KEY_REVOKE = "pending_api_key_revoke"

        internal fun createForTesting(
            context: Context,
            clockMs: () -> Long = { System.currentTimeMillis() },
            fileReceiverOverride: StreamingFileReceiver? = null,
            arbiterOverride: ProactiveSpeechMicArbiter? = null
        ): OneSoulHandoffRuntime {
            return OneSoulHandoffRuntime(context.applicationContext).apply {
                this.clockMs = clockMs
                fileReceiverOverride?.let { this.fileReceiver = it }
                arbiterOverride?.let { this.proactiveArbiter = it }
            }
        }
    }

    private var clockMs: () -> Long = { System.currentTimeMillis() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val lock = Any()
    private val androidRevision = AtomicLong(0L)
    private val lastAppliedPcRevision = AtomicLong(0L)
    private val attachedTunnelRef = AtomicBoolean(false)

    @Volatile
    private var tunnel: ZeroTouchPcTunnel? = null

    @Volatile
    private var deltaJob: Job? = null

    @Volatile
    private var commandRouterCb: ((String) -> Unit)? = null

    @Volatile
    private var pauseLocalYouTubeCb: (() -> Unit)? = null

    @Volatile
    private var playLocalYouTubeCb: ((videoId: String, timestampSec: Int, title: String) -> Boolean)? = null

    @Volatile
    private var extractLocalYouTubeStateCb: (() -> Pair<String, Int>?)? = null

    @Volatile
    private var localApprovalResolverCb: ((approved: Boolean) -> Boolean)? = null

    @Volatile
    private var localPendingConfirmationProvider: (() -> PendingTierCConfirmation?)? = null

    /** Fired when PC double-Esc / top-left kill switch or CANCELLED job event arrives. */
    @Volatile
    var onRemoteKillOrCancelCallback: ((reason: String) -> Unit)? = null

    /** Dynamic User Profile provider synced live to Wave 5C-1 PC daemon (default "Sir"). */
    @Volatile
    var userProfileProvider: (() -> Pair<String, String>)? = null

    private val seenTurnIds = ConcurrentHashMap.newKeySet<String>()
    private val ackedHandoffIds = ConcurrentHashMap.newKeySet<String>()
    private val seenPcJobEventKeys = ConcurrentHashMap.newKeySet<String>()
    private val seenWatcherEventKeys = ConcurrentHashMap.newKeySet<String>()
    private val outboxQueue = ArrayDeque<String>()

    private val _state = MutableStateFlow(HandoffRuntimeState())
    val state: StateFlow<HandoffRuntimeState> = _state.asStateFlow()

    var fileReceiver: StreamingFileReceiver = StreamingFileReceiver(
        context = appContext,
        ackEmitter = { handoffId, transferId, status, reason ->
            sendHandoffAck(handoffId, transferId, status, reason)
        }
    )
        private set

    var proactiveArbiter: ProactiveSpeechMicArbiter = ProactiveSpeechMicArbiter(
        context = appContext,
        shieldProvider = { Layer7ShieldContext() }
    )
        private set

    init {
        loadPersistedState()
    }

    private fun loadPersistedState() {
        runCatching {
            val aRev = prefs.getLong(KEY_ANDROID_REV, 0L).coerceAtLeast(0L)
            val pRev = prefs.getLong(KEY_LAST_PC_REV, 0L).coerceAtLeast(0L)
            androidRevision.set(aRev)
            lastAppliedPcRevision.set(pRev)
            val rawOutbox = prefs.getString(KEY_OUTBOX_JSON, "[]") ?: "[]"
            val arr = JSONArray(rawOutbox)
            synchronized(lock) {
                outboxQueue.clear()
                for (i in 0 until minOf(arr.length(), MAX_OUTBOX_ITEMS)) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) outboxQueue.addLast(s)
                }
            }
            publishState {
                it.copy(
                    androidRevision = aRev,
                    lastAppliedPcRevision = pRev,
                    pendingOutboxDepth = outboxDepth()
                )
            }
        }
    }

    private fun persistStateLocked() {
        runCatching {
            val arr = JSONArray()
            outboxQueue.forEach { arr.put(it) }
            prefs.edit()
                .putLong(KEY_ANDROID_REV, androidRevision.get())
                .putLong(KEY_LAST_PC_REV, lastAppliedPcRevision.get())
                .putString(KEY_OUTBOX_JSON, arr.toString())
                .commit()
        }
    }

    fun outboxDepth(): Int = synchronized(lock) { outboxQueue.size }

    fun setLocalBridges(
        onFallbackCommandUtterance: ((String) -> Unit)? = null,
        onPauseLocalYouTube: (() -> Unit)? = null,
        onPlayLocalYouTube: ((videoId: String, timestampSec: Int, title: String) -> Boolean)? = null,
        onExtractLocalYouTubeState: (() -> Pair<String, Int>?)? = null,
        onResolveLocalPendingApproval: ((approved: Boolean) -> Boolean)? = null,
        onGetLocalPendingConfirmation: (() -> PendingTierCConfirmation?)? = null
    ) {
        onFallbackCommandUtterance?.let { commandRouterCb = it }
        onPauseLocalYouTube?.let { pauseLocalYouTubeCb = it }
        onPlayLocalYouTube?.let { playLocalYouTubeCb = it }
        onExtractLocalYouTubeState?.let { extractLocalYouTubeStateCb = it }
        onResolveLocalPendingApproval?.let { localApprovalResolverCb = it }
        onGetLocalPendingConfirmation?.let { localPendingConfirmationProvider = it }
        proactiveArbiter.setHandlers(
            onCapturedUtterance = { utterance -> handleCapturedProactiveUtterance(utterance) }
        )
    }

    /**
     * Idempotently binds this runtime to the process-scoped [ZeroTouchPcTunnel].
     * Safe to invoke from both `JarvisVoiceService.onCreate()` and `JarvisMainViewModel.init`.
     */
    fun attachToTunnel(pcTunnel: ZeroTouchPcTunnel) {
        this.tunnel = pcTunnel
        pcTunnel.setWave5InboundHooks(
            onCanonicalEnvelope = { json -> handleInboundEnvelope(json) },
            onTunnelConnected = { onTunnelConnected() },
            onTunnelDisconnected = { reason -> onTunnelDisconnected(reason) }
        )
        attachedTunnelRef.set(true)
        proactiveArbiter.setHandlers(
            onCapturedUtterance = { utterance -> handleCapturedProactiveUtterance(utterance) }
        )
        if (pcTunnel.snapshot.value.isConnected) {
            onTunnelConnected()
        }
    }

    fun onTunnelConnected() {
        publishState { it.copy(tunnelConnected = true) }
        JarvisPipelineDiagnostics.updateLastTurn {
            it.copy(oneSoulConnectAutoPushes = it.oneSoulConnectAutoPushes + 1L)
        }
        flushOutboxToPc()
        pushOneSoulSync(syncMode = "full")
        if (prefs.getBoolean(KEY_PENDING_API_KEY_REVOKE, false)) {
            if (requestApiKeyRevoke("offline_fresh_start_pending")) {
                prefs.edit().putBoolean(KEY_PENDING_API_KEY_REVOKE, false).apply()
            }
        }
    }

    fun onTunnelDisconnected(reason: String = "disconnected") {
        fileReceiver.cancelAllOnDisconnect()
        // Wave 6: 0ms Voice Arbitrator failover back to PHONE on PC disconnect
        voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
        pcVoiceReady = false
        JarvisPipelineDiagnostics.recordWave6DisconnectFailover()
        publishState {
            it.copy(
                tunnelConnected = false,
                pcActivity = PcActivitySnapshotState(),
                activeChainProgress = null,
                pendingPcApproval = null
            )
        }
        JarvisPipelineDiagnostics.recordError("OneSoulHandoffRuntime", "PC tunnel disconnected: $reason", null)
    }

    // -------------------------------------------------------------------------
    // Wave 6: Zero-Manual-Key E2EE Sync, Revision-Locked Voice Arbitrator & Spotlight
    // -------------------------------------------------------------------------

    @Volatile
    var voiceOwner: String = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
        private set

    @Volatile
    var voiceEndpointRevision: Long = 0L
        private set

    @Volatile
    var pcVoiceReady: Boolean = false
        private set

    @Volatile
    var phoneCallActive: Boolean = false
        private set

    @Volatile
    var autoTransferActiveCallToPcOnUnlock: Boolean = false
        private set

    fun setPhoneCallActive(active: Boolean) {
        phoneCallActive = active
    }

    fun setAutoTransferActiveCallToPcOnUnlock(enabled: Boolean) {
        autoTransferActiveCallToPcOnUnlock = enabled
    }

    /**
     * Evaluates voice ownership when the PC unlocks.
     * - Active phone call + default `autoTransferActiveCallToPcOnUnlock = false` -> keeps `PHONE` (Gate 42 protection).
     * - Active phone call + `autoTransferActiveCallToPcOnUnlock = true && pcVoiceReady == true` -> transfers cleanly to `PC`.
     */
    fun evaluateVoiceOwnerOnPcUnlock(pcUnlocked: Boolean = true): String {
        if (!pcUnlocked || !pcVoiceReady) {
            voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
            JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)
            return voiceOwner
        }
        if (phoneCallActive && !autoTransferActiveCallToPcOnUnlock) {
            JarvisPipelineDiagnostics.recordWave6ActiveCallProtected()
            voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
            JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)
            return voiceOwner
        }
        voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC
        voiceEndpointRevision += 1L
        JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)
        pushVoiceEndpointHandoff(voiceOwner, if (phoneCallActive) "opt_in_unlock_transfer" else "pc_unlock")
        return voiceOwner
    }

    fun applyRemoteVoiceEndpointState(state: com.jarvis.assistant.sky.SkyVoiceEndpointState): Boolean {
        if (state.revision < voiceEndpointRevision) {
            return false
        }
        // Protect active phone call unless user explicitly opted in and PC voice is ready
        val effectivePcReady = state.pcVoiceReady || pcVoiceReady
        pcVoiceReady = effectivePcReady
        if (state.owner == com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC &&
            phoneCallActive &&
            !(autoTransferActiveCallToPcOnUnlock && effectivePcReady)
        ) {
            JarvisPipelineDiagnostics.recordWave6ActiveCallProtected()
            voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
            voiceEndpointRevision = maxOf(voiceEndpointRevision, state.revision)
            JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)
            return false
        }
        voiceOwner = if (state.owner == com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC) {
            com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC
        } else {
            com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PHONE
        }
        voiceEndpointRevision = state.revision
        JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)
        return true
    }

    fun requestApiKeySync(apiKey: String): Boolean {
        val clean = apiKey.trim()
        if (clean.length < 16) return false
        val fp = com.jarvis.assistant.sky.SkyWave6Contract.computeKeyFingerprintSha256(clean)
        val payload = JSONObject().apply {
            put("type", com.jarvis.assistant.sky.SkyWave6Contract.TYPE_API_KEY_SYNC)
            put("api_key", clean)
            put("key_fingerprint_sha256", fp)
            put("timestamp_ms", clockMs())
        }
        return tunnel?.sendPushEnvelope(payload) == true
    }

    fun requestApiKeyRevoke(reason: String = "android_fresh_start"): Boolean {
        val payload = JSONObject().apply {
            put("type", com.jarvis.assistant.sky.SkyWave6Contract.TYPE_API_KEY_REVOKE)
            put("reason", reason)
            put("timestamp_ms", clockMs())
        }
        val sent = tunnel?.sendPushEnvelope(payload) == true
        if (!sent) {
            prefs.edit().putBoolean(KEY_PENDING_API_KEY_REVOKE, true).apply()
        }
        return sent
    }

    fun pushVoiceEndpointHandoff(targetOwner: String, reason: String): Boolean {
        val payload = com.jarvis.assistant.sky.SkyVoiceEndpointState(
            owner = targetOwner.uppercase(),
            revision = voiceEndpointRevision,
            reason = reason,
            pcVoiceReady = pcVoiceReady,
            timestampMs = clockMs()
        ).toJson(com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_HANDOFF)
        return tunnel?.sendPushEnvelope(payload) == true
    }

    private fun handleDaemonHello(envelope: JSONObject): Boolean {
        val hello = com.jarvis.assistant.sky.SkyDaemonHelloPayload.fromJson(envelope)
        pcVoiceReady = hello.pcVoiceReady
        if (hello.voiceEndpointRevision >= voiceEndpointRevision) {
            voiceEndpointRevision = hello.voiceEndpointRevision
            if (hello.voiceEndpointOwner == com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC &&
                !(phoneCallActive && !(autoTransferActiveCallToPcOnUnlock && pcVoiceReady))
            ) {
                voiceOwner = com.jarvis.assistant.sky.SkyWave6Contract.VOICE_OWNER_PC
            }
        }
        JarvisPipelineDiagnostics.recordWave6VoiceOwner(voiceOwner, voiceEndpointRevision, pcVoiceReady)

        // Sync pending revoke first if phone was wiped while PC was offline
        if (prefs.getBoolean(KEY_PENDING_API_KEY_REVOKE, false)) {
            if (requestApiKeyRevoke("offline_fresh_start_pending")) {
                prefs.edit().putBoolean(KEY_PENDING_API_KEY_REVOKE, false).apply()
            }
            return true
        }

        // Auto-push Gemini API key over E2EE tunnel when PC is empty or fingerprint mismatches
        val localKey = runCatching {
            com.jarvis.assistant.data.JarvisSettingsStore.getInstance(appContext).settings.value.geminiApiKey
        }.getOrDefault("").trim()
        if (localKey.length >= 16) {
            val localFp = com.jarvis.assistant.sky.SkyWave6Contract.computeKeyFingerprintSha256(localKey)
            if (!hello.apiKeyConfigured || hello.apiKeyFingerprintSha256 != localFp) {
                requestApiKeySync(localKey)
            } else {
                JarvisPipelineDiagnostics.recordWave6KeySyncStatus("SYNCED", localFp, pcVoiceReady)
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // Live 2-Way Delta Sync (`one_soul_sync` + persisted revisions + outbox)
    // -------------------------------------------------------------------------

    fun scheduleLiveDeltaPush(immediate: Boolean = false) {
        if (immediate) {
            pushOneSoulSync(syncMode = "delta")
            return
        }
        synchronized(lock) {
            if (deltaJob?.isActive == true) return
            deltaJob = scope.launch {
                delay(DELTA_COALESCE_MS)
                pushOneSoulSync(syncMode = "delta")
            }
        }
    }

    fun buildCanonicalOneSoulPayload(syncMode: String = "delta"): JSONObject {
        val nextRev = androidRevision.incrementAndGet()
        synchronized(lock) { persistStateLocked() }
        val langPayload = runCatching { LanguageSoulEngine.buildOneSoulSyncPayload() }.getOrDefault(emptyMap())
        val vaultsJson = runCatching { LivingVaultsSoulBridge.exportOneSoulSyncJson(appContext) }.getOrNull() ?: JSONObject()

        val (rawUserName, rawUserHon) = userProfileProvider?.invoke() ?: ("" to "Sir")
        val cleanUserName = rawUserName.trim()
        val cleanUserHon = rawUserHon.trim().ifBlank { "Sir" }

        return JSONObject().apply {
            put("type", OneSoulWireTypes.ONE_SOUL_SYNC)
            put("origin_device", "android")
            put("sync_mode", if (syncMode == "full") "full" else "delta")
            put("android_revision", nextRev)
            put("pc_revision", lastAppliedPcRevision.get())
            put("updated_at_ms", clockMs())
            put("active_language", langPayload["language_mode"] ?: "")
            put("active_register", langPayload["active_register"] ?: "")
            put("user_name", cleanUserName)
            put("user_honorific", cleanUserHon)
            put("living_vaults", vaultsJson)
        }
    }

    fun pushOneSoulSync(syncMode: String = "delta"): Boolean {
        val payload = buildCanonicalOneSoulPayload(syncMode)
        publishState { it.copy(androidRevision = androidRevision.get()) }
        val activeTunnel = tunnel
        return if (activeTunnel != null && activeTunnel.sendPushEnvelope(payload)) {
            true
        } else {
            enqueueOutbox(payload)
            false
        }
    }

    fun enqueueOutbox(envelope: JSONObject) {
        val text = envelope.toString()
        synchronized(lock) {
            while (outboxQueue.size >= MAX_OUTBOX_ITEMS) {
                outboxQueue.removeFirst()
            }
            outboxQueue.addLast(text)
            persistStateLocked()
        }
        runCatching {
            UnifiedTimelineRepository.getInstance(appContext).enqueueOfflineContinuity(
                OfflineContinuityEntry(
                    idempotencyKey = "w5_${UUID.randomUUID().toString().take(12)}",
                    payloadJson = text,
                    createdAtMs = clockMs()
                )
            )
        }
        publishState { it.copy(pendingOutboxDepth = outboxDepth()) }
    }

    fun flushOutboxToPc(): Int {
        val activeTunnel = tunnel ?: return 0
        var flushed = 0
        while (true) {
            val raw = synchronized(lock) { outboxQueue.firstOrNull() } ?: break
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (json == null) {
                synchronized(lock) {
                    outboxQueue.removeFirstOrNull()
                    persistStateLocked()
                }
                continue
            }
            if (!activeTunnel.sendPushEnvelope(json)) break
            synchronized(lock) {
                outboxQueue.removeFirstOrNull()
                persistStateLocked()
            }
            flushed++
        }
        if (flushed > 0) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(oneSoulOutboxFlushes = it.oneSoulOutboxFlushes + flushed.toLong())
            }
        }
        publishState { it.copy(pendingOutboxDepth = outboxDepth()) }
        return flushed
    }

    // -------------------------------------------------------------------------
    // Canonical Inbound Envelope Dispatcher (all 12+ Wave 5 envelopes)
    // -------------------------------------------------------------------------

    fun handleInboundEnvelope(envelope: JSONObject): Boolean {
        val type = envelope.optString("type", "").trim()
        if (type.isEmpty()) return false
        return when (type) {
            OneSoulWireTypes.REQUEST_ONE_SOUL_SNAPSHOT -> {
                pushOneSoulSync(syncMode = "full")
                true
            }
            OneSoulWireTypes.ONE_SOUL_SYNC -> {
                mergeInboundOneSoulSync(envelope)
            }
            OneSoulWireTypes.PC_ACTIVITY_SNAPSHOT -> {
                val snap = PcActivitySnapshotState.fromJson(envelope, receivedAtMs = clockMs())
                publishState { it.copy(pcActivity = snap, tunnelConnected = true) }
                true
            }
            OneSoulWireTypes.RITUAL_FRICTION_SKIP -> {
                JarvisPipelineDiagnostics.updateLastTurn {
                    it.copy(ritualPcFrictionSkips = it.ritualPcFrictionSkips + 1L)
                }
                true
            }
            OneSoulWireTypes.PC_PATTERN_SIGNAL -> {
                true
            }
            OneSoulWireTypes.SKY_TASK_WATCHER_EVENT -> {
                val summary = envelope.optString("summary", "PC task complete.").trim()
                val now = clockMs()
                publishState { it.copy(lastTaskWatcherSummary = summary) }
                proactiveArbiter.submit(
                    ProactiveAnnouncement(
                        id = "tw_${envelope.optString("watcher_id", UUID.randomUUID().toString())}",
                        priority = ProactiveEventPriority.TASK_WATCHER,
                        spokenText = summary,
                        createdAtMs = now,
                        expiresAtMs = now + 60_000L,
                        openFollowUpMic = true,
                        metadataKind = "task_watcher"
                    )
                )
                true
            }
            OneSoulWireTypes.SKY_HANDOFF_TELEPORT -> {
                handleIncomingTeleportFromPc(envelope)
            }
            OneSoulWireTypes.SKY_HANDOFF_FILE_CHUNK -> {
                val finished = fileReceiver.acceptChunk(
                    handoffId = envelope.optString("handoff_id", ""),
                    transferId = envelope.optString("transfer_id", ""),
                    chunkIndex = envelope.optInt("chunk_index", -1),
                    totalChunks = envelope.optInt("total_chunks", 0),
                    dataB64 = envelope.optString("data_b64", "")
                )
                if (finished != null) {
                    publishState {
                        it.copy(
                            lastReceivedFile = finished,
                            lastTeleportSummary = "File received: ${finished.filename}"
                        )
                    }
                    val now = clockMs()
                    proactiveArbiter.submit(
                        ProactiveAnnouncement(
                            id = "file_${finished.transferId}",
                            priority = ProactiveEventPriority.TASK_WATCHER,
                            spokenText = "Aapki file ${finished.filename} Downloads mein aa gayi hai.",
                            createdAtMs = now,
                            expiresAtMs = now + 60_000L,
                            openFollowUpMic = false,
                            metadataKind = "handoff_file"
                        )
                    )
                }
                true
            }
            OneSoulWireTypes.SKY_HANDOFF_ACK -> {
                handleInboundHandoffAck(envelope)
            }
            OneSoulWireTypes.SKY_APPROVAL_REQUEST -> {
                val aid = envelope.optString("approval_id", envelope.optString("approvalId", "")).trim()
                if (aid.isEmpty()) return false
                val summary = envelope.optString("summary", envelope.optString("prompt", "Confirm PC action")).trim()
                val ttlSec = envelope.optDouble("expires_in_sec", 45.0).coerceIn(5.0, 120.0)
                val now = clockMs()
                val pending = PendingPcApproval(
                    approvalId = aid,
                    chainId = envelope.optString("chain_id", ""),
                    summary = summary,
                    tier = envelope.optString("tier", "TIER_C"),
                    expiresAtMs = now + (ttlSec * 1000.0).toLong(),
                    createdAtMs = now
                )
                publishState { it.copy(pendingPcApproval = pending) }
                proactiveArbiter.submit(
                    ProactiveAnnouncement(
                        id = "appr_$aid",
                        priority = ProactiveEventPriority.TIER_C_APPROVAL,
                        spokenText = "PC par ek action wait kar raha hai: $summary. Kya aap approve karna chahte hain?",
                        createdAtMs = now,
                        expiresAtMs = pending.expiresAtMs,
                        openFollowUpMic = true,
                        metadataKind = "pc_approval",
                        approvalId = aid
                    )
                )
                true
            }
            OneSoulWireTypes.SKY_APPROVAL_RESOLVED -> {
                val aid = envelope.optString("approval_id", "").trim()
                val cur = _state.value.pendingPcApproval
                if (cur != null && (aid.isEmpty() || cur.approvalId == aid)) {
                    publishState { it.copy(pendingPcApproval = null) }
                    JarvisPipelineDiagnostics.updateLastTurn {
                        it.copy(approvalCrossDeviceCancels = it.approvalCrossDeviceCancels + 1L)
                    }
                }
                true
            }
            OneSoulWireTypes.SKY_CHAIN_PROGRESS -> {
                val cp = ChainProgressState(
                    chainId = envelope.optString("chain_id", ""),
                    stepIndex = envelope.optInt("step_index", 0),
                    totalSteps = envelope.optInt("total_steps", 0),
                    action = envelope.optString("action", ""),
                    status = envelope.optString("status", ""),
                    summary = envelope.optString("summary", ""),
                    updatedAtMs = envelope.optLong("timestamp_ms", clockMs())
                )
                publishState { it.copy(activeChainProgress = cp) }
                true
            }
            OneSoulWireTypes.KILL_SWITCH_TRIGGERED, "KILL_SWITCH_TRIGGERED" -> {
                fileReceiver.cancelAllOnDisconnect()
                publishState {
                    it.copy(
                        pendingPcApproval = null,
                        activeChainProgress = null
                    )
                }
                runCatching { onRemoteKillOrCancelCallback?.invoke("pc_kill_switch") }
                true
            }
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_DAEMON_HELLO -> {
                handleDaemonHello(envelope)
            }
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_API_KEY_SYNC_ACK -> {
                val ack = com.jarvis.assistant.sky.SkyApiKeySyncAckPayload.fromJson(envelope)
                pcVoiceReady = ack.pcVoiceReady
                val statusLabel = if (ack.status.equals("ok", ignoreCase = true) && ack.apiKeyConfigured) {
                    "SYNCED"
                } else if (!ack.apiKeyConfigured) {
                    "REVOKED"
                } else {
                    "WARN"
                }
                JarvisPipelineDiagnostics.recordWave6KeySyncStatus(
                    status = statusLabel,
                    fingerprint = ack.apiKeyFingerprintSha256,
                    pcVoiceReady = ack.pcVoiceReady
                )
                true
            }
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_CLAIM,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_RELEASE,
            com.jarvis.assistant.sky.SkyWave6Contract.TYPE_VOICE_ENDPOINT_HANDOFF -> {
                applyRemoteVoiceEndpointState(
                    com.jarvis.assistant.sky.SkyVoiceEndpointState.fromJson(envelope)
                )
            }
            OneSoulWireTypes.CONDITIONAL_WATCHER_EVENT -> {
                handleConditionalWatcherEvent(envelope)
            }
            OneSoulWireTypes.PC_JOB_EVENT,
            OneSoulWireTypes.PC_JOB_PROGRESS -> {
                handlePcJobEvent(envelope)
            }
            "sky_visual_spotlight" -> {
                // Visual spotlight HUD is Windows PC-only; Android automation runs 100% overlay-free.
                false
            }
            else -> false
        }
    }

    internal fun handleConditionalWatcherEvent(envelope: JSONObject): Boolean {
        val watcherId = envelope.optString("watcher_id", envelope.optString("id", "")).trim()
        val eventKind = envelope.optString("kind", envelope.optString("event_type", "alert")).trim()
        val summary = envelope.optString("summary", envelope.optString("message", "PC watcher alert.")).trim()
        val ts = envelope.optLong("timestamp_ms", 0L)
        val dedupKey = "${watcherId}|${eventKind}|${ts}|${summary.take(40)}"
        if (!seenWatcherEventKeys.add(dedupKey)) return true
        val now = clockMs()
        publishState { cur ->
            val updated = (listOf(summary) + cur.recentWatcherAlerts).distinct().take(10)
            cur.copy(recentWatcherAlerts = updated, lastTaskWatcherSummary = summary)
        }
        proactiveArbiter.submit(
            ProactiveAnnouncement(
                id = "cw_${watcherId.ifBlank { UUID.randomUUID().toString() }}",
                priority = ProactiveEventPriority.TASK_WATCHER,
                spokenText = summary,
                createdAtMs = now,
                expiresAtMs = now + 60_000L,
                openFollowUpMic = false,
                metadataKind = "conditional_watcher"
            )
        )
        return true
    }

    internal fun handlePcJobEvent(envelope: JSONObject): Boolean {
        val jobObj = envelope.optJSONObject("job") ?: envelope
        val jobId = jobObj.optString("job_id", jobObj.optString("jobId", envelope.optString("job_id", ""))).trim()
        val status = jobObj.optString("status", envelope.optString("status", "")).trim().uppercase()
        if (jobId.isEmpty() || status.isEmpty()) return false
        val stepIndex = jobObj.optInt("step_index", jobObj.optInt("stepIndex", envelope.optInt("step_index", 0)))
        val approvalId = jobObj.optString("approval_id", jobObj.optString("approvalId", envelope.optString("approval_id", ""))).trim()
        val summary = jobObj.optString("pending_question", "").trim()
            .ifBlank { jobObj.optString("summary", "").trim() }
            .ifBlank { jobObj.optString("message", "").trim() }
            .ifBlank { envelope.optString("summary", envelope.optString("message", "PC job $status")).trim() }
        val updatedTs = jobObj.optLong("updated_at_ms", envelope.optLong("timestamp_ms", 0L))
        val eventId = envelope.optString("event_id", "${jobId}:${status}:${stepIndex}:${approvalId}:${updatedTs}").trim()
        if (!seenPcJobEventKeys.add(eventId)) return true
        val now = clockMs()
        val rec = PcJobEventState(
            jobId = jobId,
            status = status,
            summary = summary,
            approvalId = approvalId,
            stepIndex = stepIndex,
            eventId = eventId,
            updatedAtMs = if (updatedTs > 0L) updatedTs else now
        )
        publishState { cur ->
            val nextApproval = if (status == "PAUSED_FOR_APPROVAL" && approvalId.isNotBlank()) {
                PendingPcApproval(
                    approvalId = approvalId,
                    chainId = jobId,
                    summary = summary,
                    tier = "TIER_C",
                    expiresAtMs = now + DEFAULT_APPROVAL_TTL_MS,
                    createdAtMs = now
                )
            } else if (status in setOf("COMPLETED", "FAILED", "CANCELLED") &&
                cur.pendingPcApproval?.chainId == jobId
            ) {
                null
            } else {
                cur.pendingPcApproval
            }
            cur.copy(lastPcJobEvent = rec, pendingPcApproval = nextApproval)
        }
        val spoken = when (status) {
            "PAUSED_FOR_APPROVAL" -> "PC ka kaam aapki permission ke liye ruka hai: $summary. Approve kar doon?"
            "PAUSED_DESKTOP_LOCKED" -> "PC lock hai, isliye kaam ruka hua hai. Unlock karte hi resume kar doonga."
            "COMPLETED" -> "PC ka kaam poora ho gaya: $summary."
            "FAILED" -> "PC par ye kaam poora nahi ho paya: $summary."
            "CANCELLED" -> {
                runCatching { onRemoteKillOrCancelCallback?.invoke("pc_job_cancelled") }
                "PC ka kaam cancel kar diya."
            }
            else -> ""
        }
        if (spoken.isNotBlank()) {
            proactiveArbiter.submit(
                ProactiveAnnouncement(
                    id = "job_${eventId}",
                    priority = if (status == "PAUSED_FOR_APPROVAL") {
                        ProactiveEventPriority.TIER_C_APPROVAL
                    } else {
                        ProactiveEventPriority.TASK_WATCHER
                    },
                    spokenText = spoken,
                    createdAtMs = now,
                    expiresAtMs = now + 60_000L,
                    openFollowUpMic = status == "PAUSED_FOR_APPROVAL",
                    metadataKind = "pc_job_$status",
                    approvalId = approvalId
                )
            )
        }
        return true
    }

    fun requestPcJobRpc(method: String, payload: JSONObject = JSONObject()): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject().apply {
            put("type", "rpc_request")
            put("requestId", "job_${UUID.randomUUID().toString().replace("-", "").take(12)}")
            put("method", method)
            val keys = payload.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, payload.opt(k))
            }
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    fun requestPcJobStatus(jobId: String): Boolean =
        requestPcJobRpc("job_status", JSONObject().put("jobId", jobId))

    fun requestPcJobList(status: String = "", limit: Int = 20): Boolean =
        requestPcJobRpc(
            "job_list",
            JSONObject().apply {
                if (status.isNotBlank()) put("status", status)
                put("limit", limit.coerceIn(1, 50))
            }
        )

    fun requestPcJobApprove(jobId: String, approvalId: String, decision: String = "APPROVED"): Boolean =
        requestPcJobRpc(
            "job_approve",
            JSONObject()
                .put("jobId", jobId)
                .put("approvalId", approvalId)
                .put("decision", decision.uppercase())
        )

    fun requestPcJobResume(jobId: String): Boolean =
        requestPcJobRpc("job_resume", JSONObject().put("jobId", jobId))

    fun requestPcJobCancel(jobId: String, reason: String = "USER_CANCEL"): Boolean =
        requestPcJobRpc(
            "job_cancel",
            JSONObject()
                .put("jobId", jobId)
                .put("reason", reason)
        )

    internal fun mergeInboundOneSoulSync(envelope: JSONObject): Boolean {
        val origin = envelope.optString("origin_device", "").lowercase()
        if (origin == "android") {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(oneSoulEchoLoopsPrevented = it.oneSoulEchoLoopsPrevented + 1L)
            }
            return true
        }
        val pcRev = envelope.optLong("pc_revision", -1L)
        if (pcRev in 0L..lastAppliedPcRevision.get()) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(oneSoulEchoLoopsPrevented = it.oneSoulEchoLoopsPrevented + 1L)
            }
            return true
        }
        if (pcRev > 0L) {
            lastAppliedPcRevision.set(pcRev)
            synchronized(lock) { persistStateLocked() }
        }

        // Hydrate language register & living vaults safely
        val lang = envelope.optString("active_language", "").ifBlank { null }
        val reg = envelope.optString("active_register", "").ifBlank { null }
        if (lang != null || reg != null) {
            runCatching { LanguageSoulEngine.applyRemoteOneSoulSync(lang, reg) }
        }
        envelope.optJSONObject("living_vaults")?.let { vaults ->
            runCatching { LivingVaultsSoulBridge.importOneSoulSyncJson(appContext, vaults) }
        }
        // Synthetic mood contagion & neurochemistry nudges purged for ultra-light runtime.

        // Merge recent turns using Wave 4.5 LiveTranscriptSanitizer & turn_id dedup
        val turnsArr = envelope.optJSONArray("recent_turns")
        if (turnsArr != null && turnsArr.length() > 0) {
            val records = mutableListOf<TimelineEventRecord>()
            val now = clockMs()
            for (i in 0 until turnsArr.length()) {
                val obj = turnsArr.optJSONObject(i) ?: continue
                val tid = obj.optString("turn_id", "").trim()
                if (tid.isNotEmpty() && !seenTurnIds.add(tid)) continue
                val rawText = obj.optString("text", "")
                val clean = LiveTranscriptSanitizer.sanitize(rawText, isUserInput = obj.optString("role") == "user")
                if (clean.cleanText.isBlank() || LiveTranscriptSanitizer.isForeignNoiseOnly(clean.cleanText)) continue
                if (!LiveTranscriptSanitizer.isMemoryWorthyText(clean.cleanText)) continue
                records.add(
                    TimelineEventRecord(
                        eventUuid = tid.ifBlank { UUID.randomUUID().toString() },
                        surface = "PC",
                        role = obj.optString("role", "assistant"),
                        content = clean.cleanText,
                        createdAtMs = now // Local clock-skew-safe timestamp
                    )
                )
            }
            if (records.isNotEmpty()) {
                runCatching { UnifiedTimelineRepository.getInstance(appContext).appendBatch(records) }
            }
        }

        JarvisPipelineDiagnostics.updateLastTurn {
            it.copy(oneSoulInboundPcMerges = it.oneSoulInboundPcMerges + 1L)
        }
        publishState { it.copy(lastAppliedPcRevision = lastAppliedPcRevision.get()) }
        return true
    }

    // -------------------------------------------------------------------------
    // Single-Arbitrator Ritual Routing (`PC` if fresh <= 75s & idle < 90s)
    // -------------------------------------------------------------------------

    fun routeRitual(
        ritualId: String,
        mediaQuery: String,
        browser: String = "",
        steps: List<JSONObject> = emptyList(),
        runOnPhoneFallback: () -> Boolean = { false }
    ): String {
        val arbId = "arb_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val pcSnap = _state.value.pcActivity
        val activeTunnel = tunnel
        if (activeTunnel != null && _state.value.tunnelConnected && pcSnap.isEligibleForPcRitual(clockMs())) {
            val env = JSONObject().apply {
                put("type", OneSoulWireTypes.SKY_EXECUTE_RITUAL)
                put("method", OneSoulWireTypes.SKY_EXECUTE_RITUAL)
                put("ritual_id", ritualId)
                put("arbitration_id", arbId)
                put("preferred_target", "PC")
                put("media_query", mediaQuery)
                if (browser.isNotBlank()) put("browser", browser)
                if (steps.isNotEmpty()) put("steps", JSONArray(steps))
            }
            if (activeTunnel.sendPushEnvelope(env)) {
                JarvisPipelineDiagnostics.updateLastTurn {
                    it.copy(ritualArbitratorPcRoutes = it.ritualArbitratorPcRoutes + 1L)
                }
                return "PC"
            }
        }
        JarvisPipelineDiagnostics.updateLastTurn {
            it.copy(ritualArbitratorPhoneFallbacks = it.ritualArbitratorPhoneFallbacks + 1L)
        }
        runOnPhoneFallback()
        return "PHONE"
    }

    // -------------------------------------------------------------------------
    // Unified Confirmation Arbiter (Latest Active Pending Approval ONLY)
    // -------------------------------------------------------------------------

    fun resolveLatestPendingApproval(utterance: String): Boolean {
        val decision = MultiScriptConfirmationMatcher.classify(utterance)
        if (decision == UnifiedConfirmationDecision.NONE) return false
        val approved = decision == UnifiedConfirmationDecision.APPROVE
        val now = clockMs()

        val pcPending = _state.value.pendingPcApproval?.takeUnless { it.isExpired(now) }
        val localPending = localPendingConfirmationProvider?.invoke()?.takeUnless { now >= it.expiresAtMs }

        // Check active pattern proposal only when no Tier-C approval is waiting
        if (pcPending == null && localPending == null) {
            val patId = _state.value.activePatternProposalId
            if (patId.isNotEmpty() && now < _state.value.activePatternProposalExpiresMs) {
                publishState {
                    it.copy(activePatternProposalId = "", activePatternProposalExpiresMs = 0L)
                }
                return true
            }
            return false
        }

        // Resolve ONLY the single most recent non-expired pending approval!
        val pickPc = when {
            pcPending != null && localPending == null -> true
            pcPending == null && localPending != null -> false
            else -> pcPending!!.createdAtMs >= (localPending!!.expiresAtMs - DEFAULT_APPROVAL_TTL_MS)
        }

        return if (pickPc && pcPending != null) {
            sendPcApprovalDecision(pcPending.approvalId, approved)
            publishState { it.copy(pendingPcApproval = null) }
            true
        } else {
            localApprovalResolverCb?.invoke(approved) ?: false
        }
    }

    fun sendPcApprovalDecision(approvalId: String, approved: Boolean): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject().apply {
            put("type", "rpc_request")
            put("method", "sky_approval_response")
            put("approvalId", approvalId)
            put("approval_id", approvalId)
            put("decision", if (approved) "APPROVED" else "CANCELLED")
            put("source", "phone")
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    private fun handleCapturedProactiveUtterance(utterance: String) {
        // 1. First give Unified Confirmation Arbiter a chance to resolve latest pending approval/proposal
        if (resolveLatestPendingApproval(utterance)) return
        // 2. Otherwise pass straight into the real command/voice router
        commandRouterCb?.invoke(utterance)
    }

    // -------------------------------------------------------------------------
    // Bidirectional YouTube / URL / Text Teleport (`Phone <-> PC`)
    // -------------------------------------------------------------------------

    private fun handleIncomingTeleportFromPc(envelope: JSONObject): Boolean {
        val handoffId = envelope.optString("handoff_id", "").trim()
        val kind = envelope.optString("kind", "auto").lowercase()

        if (kind == "file") {
            val header = HandoffFileHeader(
                handoffId = handoffId,
                transferId = envelope.optString("transfer_id", ""),
                filename = envelope.optString("filename", "file.bin"),
                mimeType = envelope.optString("mime_type", "application/octet-stream"),
                totalBytes = envelope.optLong("total_bytes", 0L),
                totalChunks = envelope.optInt("total_chunks", 0),
                expectedSha256 = envelope.optString("expected_sha256", ""),
                createdAtMs = envelope.optLong("timestamp_ms", clockMs())
            )
            val (ok, _) = fileReceiver.beginTransfer(header)
            return ok
        }

        if (kind == "youtube") {
            val videoId = envelope.optString("video_id", "").trim()
            val tsSec = envelope.optInt("timestamp_sec", 0).coerceAtLeast(0)
            val title = envelope.optString("title", "YouTube video").trim()
            if (videoId.isEmpty()) {
                sendHandoffAck(handoffId, "", "error", "MISSING_VIDEO_ID")
                return false
            }
            val played = playLocalYouTubeCb?.invoke(videoId, tsSec, title) ?: true
            if (played) {
                JarvisPipelineDiagnostics.updateLastTurn {
                    it.copy(handoffTeleportsReceived = it.handoffTeleportsReceived + 1L)
                }
                publishState { it.copy(lastTeleportSummary = "Playing $title @ ${tsSec}s") }
                sendHandoffAck(handoffId, "", "ok", "")
            } else {
                sendHandoffAck(handoffId, "", "error", "PLAY_FAILED")
            }
            return played
        }

        val url = envelope.optString("url", "").trim()
        val text = envelope.optString("text", "").trim()
        if (url.isNotEmpty() || text.isNotEmpty()) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(handoffTeleportsReceived = it.handoffTeleportsReceived + 1L)
            }
            publishState {
                it.copy(lastTeleportSummary = if (url.isNotEmpty()) "Opened link from PC" else "Received text from PC")
            }
            sendHandoffAck(handoffId, "", "ok", "")
            return true
        }
        sendHandoffAck(handoffId, "", "error", "EMPTY_TELEPORT")
        return false
    }

    private fun handleInboundHandoffAck(envelope: JSONObject): Boolean {
        val handoffId = envelope.optString("handoff_id", "").trim()
        val status = envelope.optString("status", "").lowercase()
        if (handoffId.isEmpty()) return false
        if (!ackedHandoffIds.add(handoffId)) {
            return true // Deduplicated
        }
        if (status == "ok") {
            // Explicit PAUSE (never toggle!) on phone YouTube once PC confirmed receipt
            pauseLocalYouTubeCb?.invoke()
        }
        return true
    }

    fun requestPullFromPc(kind: String = "auto"): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject().apply {
            put("type", OneSoulWireTypes.SKY_HANDOFF_PULL_REQUEST)
            put("method", OneSoulWireTypes.SKY_HANDOFF_PULL_REQUEST)
            put("handoff_id", "ho_${UUID.randomUUID().toString().replace("-", "").take(12)}")
            put("kind", kind)
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    fun sendTeleportToPc(
        kind: String = "youtube",
        videoId: String = "",
        timestampSec: Int = 0,
        url: String = "",
        text: String = ""
    ): Boolean {
        val activeTunnel = tunnel ?: return false
        var finalVid = videoId
        var finalTs = timestampSec
        if (kind == "youtube" && finalVid.isBlank()) {
            val extracted = extractLocalYouTubeStateCb?.invoke()
            if (extracted != null) {
                finalVid = extracted.first
                finalTs = extracted.second
            }
        }
        val env = JSONObject().apply {
            put("type", OneSoulWireTypes.SKY_HANDOFF_TELEPORT)
            put("method", OneSoulWireTypes.SKY_HANDOFF_TELEPORT)
            put("handoff_id", "ho_${UUID.randomUUID().toString().replace("-", "").take(12)}")
            put("direction", "phone_to_pc")
            put("kind", kind)
            put("video_id", finalVid)
            put("timestamp_sec", finalTs.coerceAtLeast(0))
            put("url", url)
            put("text", text)
            put("timestamp_ms", clockMs())
        }
        val sent = activeTunnel.sendPushEnvelope(env)
        if (sent) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(handoffTeleportsSent = it.handoffTeleportsSent + 1L)
            }
        }
        return sent
    }

    fun sendHandoffAck(handoffId: String, transferId: String, status: String, reason: String) {
        val activeTunnel = tunnel ?: return
        val env = JSONObject().apply {
            put("type", OneSoulWireTypes.SKY_HANDOFF_ACK)
            put("method", OneSoulWireTypes.SKY_HANDOFF_ACK)
            put("handoff_id", handoffId)
            put("transfer_id", transferId)
            put("status", status)
            put("reason", reason)
        }
        activeTunnel.sendPushEnvelope(env)
    }

    fun armPcTaskWatcher(mode: String, target: String, label: String): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject().apply {
            put("type", "rpc_request")
            put("method", "sky_task_watcher_arm")
            put("mode", mode)
            put("target", target)
            put("label", label)
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    fun disarmPcTaskWatcher(watcherId: String = "*"): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject().apply {
            put("type", "rpc_request")
            put("method", "sky_task_watcher_disarm")
            put("watcher_id", watcherId)
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    fun runPcChain(chainJson: JSONObject): Boolean {
        val activeTunnel = tunnel ?: return false
        val env = JSONObject(chainJson.toString()).apply {
            put("type", "rpc_request")
            put("method", "sky_execute_chain")
        }
        return activeTunnel.sendPushEnvelope(env)
    }

    private fun publishState(transform: (HandoffRuntimeState) -> HandoffRuntimeState) {
        synchronized(lock) {
            val next = transform(_state.value)
            _state.value = next
            OneSoulHandoffTelemetry.publish(next)
        }
    }
}
