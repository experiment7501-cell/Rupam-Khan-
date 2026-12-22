package com.jarvis.assistant.hyperawareness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque

/**
 * Structured non-silent runtime error entry surfaced inside the 5-Tap Hidden Developer Vault.
 */
data class PipelineDiagnosticError(
    val timestampMs: Long,
    val component: String,
    val message: String,
    val exceptionType: String = ""
)

/**
 * Real-time snapshot of the most recent executed turn across Live Voice, Text Chat,
 * Background Ephemeral Audio, or Visual Co-Presence — proving end-to-end soul & audio wiring.
 */
data class LastTurnPipelineSnapshot(
    val timestampMs: Long = 0L,
    val surface: String = "IDLE",
    val bondScore: Int = CompanionBondStateRecord.DEFAULT_BOND_SCORE,
    val bondStageNumber: Int = 1,
    val valence: Float = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
    val arousal: Float = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
    val attachment: Float = JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT,
    val hurtScore: Float = JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE,
    val socialReceptivity: Int = 70,
    val dominantDrive: String = DominantInternalDrive.WARM_COMPANION.wireValue,
    val bioClockPhase: String = BioClockPhase.SHARP_DAY.wireValue,
    val vocalExpressionWire: String = "NONE",
    val vocalCueSummary: String = "",
    val continuousProsodyActive: Boolean = false,
    val subtextFlag: String = "NONE",
    val antiFixItActive: Boolean = false,
    val wingmanShieldActive: Boolean = false,
    val visualCoPresenceActive: Boolean = false,
    val liveMidCallWhisperSent: Boolean = false,
    val liveMidCallWhisperPreview: String = "",
    val liveAffectiveDialogActive: Boolean = false,
    val liveApiVersion: String = "v1alpha",
    val liveModelId: String = "",
    val chatModelId: String = "",
    val chatHttpStatus: Int = 0,
    val resolvedFromListModels: Boolean = false,
    val voiceName: String = "Puck",
    val audioOutputRoute: String = "IDLE",
    val hardwareAecAttached: Boolean = false,
    val postSpeechEchoLockoutMs: Long = 120L,
    val underrunCount: Int = 0,
    val bargeInCount: Int = 0,
    val lastBargeInLatencyMs: Long = 0L,
    val soulPromptTokens: Int = 0,
    val sadnessEmpathyLockActive: Boolean = false,
    val witGain: Float = 0.0f,
    val stillnessGear: String = "NATURAL_FLOW",
    val orchestratedWhisperTokens: Int = 0,
    val vadPauseDetectedCount: Long = 0L,
    val audioStreamEndSentCount: Long = 0L,
    val turnEpochFlushCount: Long = 0L,
    val stalePcmDroppedCount: Long = 0L,
    val selfBargeInBlockedCount: Long = 0L,
    val speechGatedDuckActive: Boolean = false,
    val whisperDeliveredCount: Long = 0L,
    val whisperRejectedCount: Long = 0L,
    val liveLanguageSwitchCount: Long = 0L,
    val liveNeuroTurnUpdates: Long = 0L,
    val layer7OnlineExtractionCalls: Long = 0L,
    val liveMemoryLearnedCount: Long = 0L,
    val liveVaultSyncCount: Long = 0L,
    val wave6SchedulerLastTickMs: Long = 0L,
    val wave6ShieldBlockCount: Long = 0L,
    val ytAndroidPlays: Long = 0L,
    val ytAndroidA11yFallbacks: Long = 0L,
    val ytAndroidAdSkips: Long = 0L,
    val ytAndroidAutoAdSkips: Long = 0L,
    val ytAndroidVideoSkipsNextPrev: Long = 0L,
    val ytAndroidCountdownGuards: Long = 0L,
    val ytAndroidMediaSessionSeeks: Long = 0L,
    val ytAndroidGestureSeeks: Long = 0L,
    val ytAndroidWebControlSeeks: Long = 0L,
    val ytAndroidStateExtractions: Long = 0L,
    val liveControlTokensStripped: Long = 0L,
    val livePoisonedSessionRecoveries: Long = 0L,
    val liveForeignNoiseFiltered: Long = 0L,
    val audioFocusBackgroundGraceFallbacks: Long = 0L,
    val audioTrackAutoRebuilds: Long = 0L,
    val liveSilentTurnRecoveries: Long = 0L,
    val androidGestureScrolls: Long = 0L,
    val androidUniversalGestures: Long = 0L,
    val androidVisionSomFallbacks: Long = 0L,
    val androidPostActionVerifications: Long = 0L,
    val androidZeroLieRetries: Long = 0L,
    val androidScrollAndFindRuns: Long = 0L,
    val androidAutonomousGoalsRun: Long = 0L,
    val androidTierCConfirmBlocks: Long = 0L,
    // Wave 5 — Live 2-Way One-Soul, Ritual Arbitrator, Handoff, Task Watcher & Proactive Auto-Mic
    val oneSoulInboundPcMerges: Long = 0L,
    val oneSoulConnectAutoPushes: Long = 0L,
    val oneSoulEchoLoopsPrevented: Long = 0L,
    val oneSoulOutboxFlushes: Long = 0L,
    val ritualArbitratorPcRoutes: Long = 0L,
    val ritualArbitratorPhoneFallbacks: Long = 0L,
    val ritualPcFrictionSkips: Long = 0L,
    val pcPatternProposalsQueued: Long = 0L,
    val handoffTeleportsReceived: Long = 0L,
    val handoffTeleportsSent: Long = 0L,
    val handoffFilesSha256Verified: Long = 0L,
    val taskWatcherAnnouncements: Long = 0L,
    val taskWatcherShieldBlocks: Long = 0L,
    val proactiveAutoMicOpens: Long = 0L,
    val proactiveAutoMicSpeechExtensions: Long = 0L,
    val approvalCrossDeviceCancels: Long = 0L,
    // Wave 6 (Stage 6A-6C) — Sub-30ms Barge-In, Context Compression, Key Sync, Spotlight & Voice Arbitrator
    val lastBargeInLocalFlushMs: Long = 0L,
    val lastBargeInServerInterruptMs: Long = 0L,
    val lastTurnTtftMs: Long = 0L,
    val maxTurnTtftMs: Long = 0L,
    val contextCompressionActive: Boolean = false,
    val playbackQueueDepthMs: Float = 0f,
    val whispersSuppressedDedup: Long = 0L,
    val voiceEndpointOwner: String = "PHONE",
    val voiceEndpointRevision: Long = 0L,
    val voiceEndpointDisconnectFailovers: Long = 0L,
    val apiKeySyncStatus: String = "PHONE_ONLY",
    val apiKeySyncFingerprint: String = "",
    val apiKeyMaskedTail: String = "",
    val cooldownsClearedAtMs: Long = 0L,
    val ocrTimeoutSkippedCount: Long = 0L,
    val pcVoiceReady: Boolean = false,
    val visualSpotlightsShown: Long = 0L,
    val activeCallProtectedCount: Long = 0L
)

/**
 * Single authoritative runtime diagnostics & structured error ring for JARVIS V5–V7.
 * Replaces silent swallowed exceptions across WebSocket, Native Audio, SQLite, and Soul engines
 * and streams live pipeline telemetry directly into the 5-Tap Hidden Developer Vault.
 */
object JarvisPipelineDiagnostics {

    const val MAX_ERROR_RING = 50
    private const val NON_FATAL_DEDUP_WINDOW_MS = 10_000L

    private val lock = Any()
    private val errorRing = ArrayDeque<PipelineDiagnosticError>(MAX_ERROR_RING + 1)
    private val recentNonFatalByKey = LinkedHashMap<String, Long>()

    private val SECRET_REDACTION_PATTERNS = listOf(
        Regex("""AIza[0-9A-Za-z_\-]{12,}""") to "AIza***REDACTED***",
        Regex("""(?i)(bearer\s+)[A-Za-z0-9\-._~+/]+=*""") to "$1***REDACTED***",
        Regex("""(?i)((?:api[_-]?key|token|secret|password|auth[_-]?token|pairing[_-]?token)\s*[:=]\s*["']?)[^\s"',;}]+""") to "$1***REDACTED***"
    )

    private val _recentErrors = MutableStateFlow<List<PipelineDiagnosticError>>(emptyList())
    val recentErrors: StateFlow<List<PipelineDiagnosticError>> = _recentErrors.asStateFlow()

    private val _lastTurnSnapshot = MutableStateFlow(LastTurnPipelineSnapshot())
    val lastTurnSnapshot: StateFlow<LastTurnPipelineSnapshot> = _lastTurnSnapshot.asStateFlow()

    fun redactSecrets(raw: String): String {
        var out = raw
        for ((regex, replacement) in SECRET_REDACTION_PATTERNS) {
            out = regex.replace(out, replacement)
        }
        return out
    }

    /**
     * Rate-limited, secret-redacted non-fatal diagnostic recorder for Wave D zero-silent-catch paths.
     */
    fun recordNonFatal(
        component: String,
        message: String,
        throwable: Throwable? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanComponent = component.trim().ifBlank { "Pipeline" }.take(48)
        val cleanMsg = redactSecrets(message.replace(Regex("\\s+"), " ").trim()).take(160)
        val exType = throwable?.javaClass?.simpleName.orEmpty()
        val dedupKey = "$cleanComponent|$exType|$cleanMsg"
        synchronized(lock) {
            val prevTs = recentNonFatalByKey[dedupKey]
            if (prevTs != null && (nowMs - prevTs) in 0L until NON_FATAL_DEDUP_WINDOW_MS) {
                return
            }
            recentNonFatalByKey[dedupKey] = nowMs
            while (recentNonFatalByKey.size > 128) {
                val oldestKey = recentNonFatalByKey.keys.firstOrNull() ?: break
                recentNonFatalByKey.remove(oldestKey)
            }
        }
        recordError(cleanComponent, cleanMsg, throwable, nowMs)
    }

    fun recordError(
        component: String,
        message: String,
        throwable: Throwable? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanComponent = component.trim().ifBlank { "Pipeline" }.take(48)
        val cleanMsg = redactSecrets(message.replace(Regex("\\s+"), " ").trim()).take(220)
        val exType = throwable?.javaClass?.simpleName.orEmpty()
        val rawThrowMsg = throwable?.message?.let { redactSecrets(it).take(120) }.orEmpty()
        val detail = if (rawThrowMsg.isBlank()) {
            cleanMsg
        } else {
            "$cleanMsg ($rawThrowMsg)"
        }
        val entry = PipelineDiagnosticError(
            timestampMs = nowMs,
            component = cleanComponent,
            message = detail.take(260),
            exceptionType = exType
        )
        synchronized(lock) {
            if (errorRing.size >= MAX_ERROR_RING) {
                errorRing.removeFirst()
            }
            errorRing.addLast(entry)
            _recentErrors.value = errorRing.toList().reversed()
        }
        runCatching {
            android.util.Log.w("JarvisDiag/$cleanComponent", detail)
        }
    }

    fun updateLastTurn(transform: (LastTurnPipelineSnapshot) -> LastTurnPipelineSnapshot) {
        synchronized(lock) {
            _lastTurnSnapshot.value = transform(_lastTurnSnapshot.value)
        }
    }

    fun recordLiveSetupStatus(
        apiVersion: String,
        modelId: String,
        voiceName: String,
        affectiveDialogActive: Boolean,
        fromListModels: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        updateLastTurn { cur ->
            cur.copy(
                timestampMs = nowMs,
                liveApiVersion = apiVersion,
                liveModelId = modelId,
                resolvedFromListModels = fromListModels || cur.resolvedFromListModels,
                voiceName = voiceName,
                liveAffectiveDialogActive = affectiveDialogActive
            )
        }
    }

    fun recordChatModelStatus(
        modelId: String,
        httpStatus: Int,
        fromListModels: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        updateLastTurn { cur ->
            cur.copy(
                timestampMs = nowMs,
                chatModelId = modelId,
                chatHttpStatus = httpStatus,
                resolvedFromListModels = fromListModels || cur.resolvedFromListModels
            )
        }
    }

    fun recordAudioRouteStatus(
        outputRoute: String,
        hardwareAecAttached: Boolean,
        postSpeechEchoLockoutMs: Long = 120L,
        underrunCount: Int? = null
    ) {
        updateLastTurn { cur ->
            cur.copy(
                audioOutputRoute = outputRoute,
                hardwareAecAttached = hardwareAecAttached,
                postSpeechEchoLockoutMs = postSpeechEchoLockoutMs,
                underrunCount = underrunCount ?: cur.underrunCount
            )
        }
    }

    fun recordAudioUnderrunCount(underrunCount: Int) {
        val safeCount = underrunCount.coerceAtLeast(0)
        updateLastTurn { cur ->
            if (cur.underrunCount == safeCount) cur else cur.copy(underrunCount = safeCount)
        }
    }

    fun recordBargeInEvent(latencyMs: Long) {
        updateLastTurn { cur ->
            cur.copy(
                bargeInCount = cur.bargeInCount + 1,
                lastBargeInLatencyMs = latencyMs.coerceAtLeast(0L)
            )
        }
    }

    fun recordTurnEpochFlush(latencyMs: Long = 0L) {
        updateLastTurn { cur ->
            cur.copy(
                turnEpochFlushCount = cur.turnEpochFlushCount + 1,
                lastBargeInLatencyMs = if (latencyMs > 0L) latencyMs else cur.lastBargeInLatencyMs
            )
        }
    }

    fun recordStalePcmDropped() {
        updateLastTurn { cur ->
            cur.copy(stalePcmDroppedCount = cur.stalePcmDroppedCount + 1)
        }
    }

    fun recordSelfBargeInBlocked() {
        updateLastTurn { cur ->
            cur.copy(selfBargeInBlockedCount = cur.selfBargeInBlockedCount + 1)
        }
    }

    fun recordVadPauseDetected() {
        updateLastTurn { cur ->
            cur.copy(vadPauseDetectedCount = cur.vadPauseDetectedCount + 1)
        }
    }

    fun recordAudioStreamEndSent() {
        updateLastTurn { cur ->
            cur.copy(audioStreamEndSentCount = cur.audioStreamEndSentCount + 1)
        }
    }

    fun recordSpeechGatedDuckState(active: Boolean) {
        updateLastTurn { cur ->
            if (cur.speechGatedDuckActive == active) cur else cur.copy(speechGatedDuckActive = active)
        }
    }

    fun recordLiveMidCallWhisper(whisperText: String, sent: Boolean, nowMs: Long = System.currentTimeMillis()) {
        updateLastTurn { cur ->
            cur.copy(
                timestampMs = nowMs,
                liveMidCallWhisperSent = sent,
                liveMidCallWhisperPreview = whisperText
            )
        }
    }

    fun recordWhisperDeliveryOutcome(accepted: Boolean, detail: String = "") {
        updateLastTurn { cur ->
            if (accepted) {
                cur.copy(whisperDeliveredCount = cur.whisperDeliveredCount + 1)
            } else {
                cur.copy(
                    whisperRejectedCount = cur.whisperRejectedCount + 1,
                    liveMidCallWhisperSent = false
                )
            }
        }
        if (!accepted && detail.isNotBlank()) {
            recordError("GeminiLiveWhisper", detail)
        }
    }

    fun recordLiveLanguageSwitch() {
        updateLastTurn { cur ->
            cur.copy(liveLanguageSwitchCount = cur.liveLanguageSwitchCount + 1)
        }
    }

    fun recordLiveNeuroTurnUpdate() {
        updateLastTurn { cur ->
            cur.copy(liveNeuroTurnUpdates = cur.liveNeuroTurnUpdates + 1)
        }
    }

    fun recordLayer7OnlineExtractionCall() {
        updateLastTurn { cur ->
            cur.copy(layer7OnlineExtractionCalls = cur.layer7OnlineExtractionCalls + 1)
        }
    }

    fun recordLiveMemoryLearned(delta: Int = 1) {
        if (delta <= 0) return
        updateLastTurn { cur ->
            cur.copy(liveMemoryLearnedCount = cur.liveMemoryLearnedCount + delta.toLong())
        }
    }

    fun recordLiveVaultSync() {
        updateLastTurn { cur ->
            cur.copy(liveVaultSyncCount = cur.liveVaultSyncCount + 1)
        }
    }

    fun recordWave6SchedulerTick(nowMs: Long = System.currentTimeMillis()) {
        updateLastTurn { cur ->
            cur.copy(wave6SchedulerLastTickMs = nowMs)
        }
    }

    fun recordWave6ShieldBlock() {
        updateLastTurn { cur ->
            cur.copy(wave6ShieldBlockCount = cur.wave6ShieldBlockCount + 1)
        }
    }

    fun recordYtAndroidPlay() {
        updateLastTurn { cur -> cur.copy(ytAndroidPlays = cur.ytAndroidPlays + 1) }
    }

    fun recordYtAndroidA11yFallback() {
        updateLastTurn { cur -> cur.copy(ytAndroidA11yFallbacks = cur.ytAndroidA11yFallbacks + 1) }
    }

    fun recordYtAndroidAdSkip() {
        updateLastTurn { cur -> cur.copy(ytAndroidAdSkips = cur.ytAndroidAdSkips + 1) }
    }

    fun recordYtAndroidAutoAdSkip() {
        updateLastTurn { cur -> cur.copy(ytAndroidAutoAdSkips = cur.ytAndroidAutoAdSkips + 1) }
    }

    fun recordYtAndroidVideoSkipNextPrev() {
        updateLastTurn { cur -> cur.copy(ytAndroidVideoSkipsNextPrev = cur.ytAndroidVideoSkipsNextPrev + 1) }
    }

    fun recordYtAndroidCountdownGuard() {
        updateLastTurn { cur -> cur.copy(ytAndroidCountdownGuards = cur.ytAndroidCountdownGuards + 1) }
    }

    fun recordYtAndroidMediaSessionSeek() {
        updateLastTurn { cur -> cur.copy(ytAndroidMediaSessionSeeks = cur.ytAndroidMediaSessionSeeks + 1) }
    }

    fun recordYtAndroidGestureSeek() {
        updateLastTurn { cur -> cur.copy(ytAndroidGestureSeeks = cur.ytAndroidGestureSeeks + 1) }
    }

    fun recordYtAndroidWebControlSeek() {
        updateLastTurn { cur -> cur.copy(ytAndroidWebControlSeeks = cur.ytAndroidWebControlSeeks + 1) }
    }

    fun recordYtAndroidStateExtraction() {
        updateLastTurn { cur -> cur.copy(ytAndroidStateExtractions = cur.ytAndroidStateExtractions + 1) }
    }

    fun recordLiveControlTokensStripped(delta: Long = 1L) {
        if (delta <= 0L) return
        updateLastTurn { cur -> cur.copy(liveControlTokensStripped = cur.liveControlTokensStripped + delta) }
    }

    fun recordLivePoisonedSessionRecovery() {
        updateLastTurn { cur -> cur.copy(livePoisonedSessionRecoveries = cur.livePoisonedSessionRecoveries + 1) }
    }

    fun recordLiveForeignNoiseFiltered() {
        updateLastTurn { cur -> cur.copy(liveForeignNoiseFiltered = cur.liveForeignNoiseFiltered + 1) }
    }

    fun recordAudioFocusBackgroundGraceFallback() {
        updateLastTurn { cur ->
            cur.copy(audioFocusBackgroundGraceFallbacks = cur.audioFocusBackgroundGraceFallbacks + 1)
        }
    }

    fun recordAudioTrackAutoRebuild() {
        updateLastTurn { cur -> cur.copy(audioTrackAutoRebuilds = cur.audioTrackAutoRebuilds + 1) }
    }

    fun recordLiveSilentTurnRecovery() {
        updateLastTurn { cur -> cur.copy(liveSilentTurnRecoveries = cur.liveSilentTurnRecoveries + 1) }
    }

    fun recordAndroidGestureScroll() {
        updateLastTurn { cur -> cur.copy(androidGestureScrolls = cur.androidGestureScrolls + 1) }
    }

    fun recordAndroidUniversalGesture() {
        updateLastTurn { cur -> cur.copy(androidUniversalGestures = cur.androidUniversalGestures + 1) }
    }

    fun recordAndroidVisionSomFallback() {
        updateLastTurn { cur -> cur.copy(androidVisionSomFallbacks = cur.androidVisionSomFallbacks + 1) }
    }

    fun recordAndroidPostActionVerification() {
        updateLastTurn { cur -> cur.copy(androidPostActionVerifications = cur.androidPostActionVerifications + 1) }
    }

    fun recordAndroidZeroLieRetry() {
        updateLastTurn { cur -> cur.copy(androidZeroLieRetries = cur.androidZeroLieRetries + 1) }
    }

    fun recordAndroidScrollAndFindRun() {
        updateLastTurn { cur -> cur.copy(androidScrollAndFindRuns = cur.androidScrollAndFindRuns + 1) }
    }

    fun recordAndroidAutonomousGoalRun() {
        updateLastTurn { cur -> cur.copy(androidAutonomousGoalsRun = cur.androidAutonomousGoalsRun + 1) }
    }

    fun recordAndroidTierCConfirmBlock() {
        updateLastTurn { cur -> cur.copy(androidTierCConfirmBlocks = cur.androidTierCConfirmBlocks + 1) }
    }

    fun recordBargeInLocalFlushMs(latencyMs: Long) {
        val safe = latencyMs.coerceAtLeast(0L)
        updateLastTurn { cur ->
            cur.copy(
                lastBargeInLocalFlushMs = safe,
                lastBargeInLatencyMs = if (safe > 0L) safe else cur.lastBargeInLatencyMs
            )
        }
    }

    fun recordBargeInServerInterruptMs(latencyMs: Long) {
        val safe = latencyMs.coerceAtLeast(0L)
        updateLastTurn { cur -> cur.copy(lastBargeInServerInterruptMs = safe) }
    }

    fun recordTurnTtftMs(latencyMs: Long) {
        val safe = latencyMs.coerceAtLeast(0L)
        updateLastTurn { cur ->
            cur.copy(
                lastTurnTtftMs = safe,
                maxTurnTtftMs = maxOf(cur.maxTurnTtftMs, safe)
            )
        }
    }

    fun recordContextCompressionActive(active: Boolean) {
        updateLastTurn { cur ->
            if (cur.contextCompressionActive == active) cur else cur.copy(contextCompressionActive = active)
        }
    }

    fun recordPlaybackQueueDepthMs(depthMs: Float) {
        val safe = depthMs.coerceAtLeast(0f)
        updateLastTurn { cur ->
            if (cur.playbackQueueDepthMs == safe) cur else cur.copy(playbackQueueDepthMs = safe)
        }
    }

    fun recordWhisperSuppressedDedup() {
        updateLastTurn { cur -> cur.copy(whispersSuppressedDedup = cur.whispersSuppressedDedup + 1L) }
    }

    fun recordWave6VoiceOwner(owner: String, revision: Long, pcVoiceReady: Boolean) {
        updateLastTurn { cur ->
            cur.copy(
                voiceEndpointOwner = owner,
                voiceEndpointRevision = revision,
                pcVoiceReady = pcVoiceReady
            )
        }
    }

    fun recordWave6DisconnectFailover() {
        updateLastTurn { cur ->
            cur.copy(
                voiceEndpointOwner = "PHONE",
                voiceEndpointDisconnectFailovers = cur.voiceEndpointDisconnectFailovers + 1L
            )
        }
    }

    fun recordWave6ActiveCallProtected() {
        updateLastTurn { cur ->
            cur.copy(activeCallProtectedCount = cur.activeCallProtectedCount + 1L)
        }
    }

    fun recordWave6KeySyncStatus(status: String, fingerprint: String, pcVoiceReady: Boolean) {
        updateLastTurn { cur ->
            cur.copy(
                apiKeySyncStatus = status,
                apiKeySyncFingerprint = fingerprint,
                pcVoiceReady = pcVoiceReady
            )
        }
    }

    fun recordApiKeyReset(maskedTail: String, clearedAtMs: Long = System.currentTimeMillis(), pcPaired: Boolean = false) {
        updateLastTurn { cur ->
            cur.copy(
                timestampMs = clearedAtMs,
                apiKeyMaskedTail = maskedTail,
                cooldownsClearedAtMs = clearedAtMs,
                chatHttpStatus = 0,
                apiKeySyncStatus = if (pcPaired) cur.apiKeySyncStatus else "PHONE_ONLY"
            )
        }
    }

    fun recordApiKeyHydrated(maskedTail: String, pcPaired: Boolean = false) {
        updateLastTurn { cur ->
            cur.copy(
                apiKeyMaskedTail = maskedTail,
                apiKeySyncStatus = if (pcPaired) cur.apiKeySyncStatus else "PHONE_ONLY"
            )
        }
    }

    fun recordOcrTimeoutSkipped() {
        updateLastTurn { cur -> cur.copy(ocrTimeoutSkippedCount = cur.ocrTimeoutSkippedCount + 1L) }
    }

    fun recordVisionActive(active: Boolean) {
        updateLastTurn { cur ->
            if (cur.visualCoPresenceActive == active) cur else cur.copy(visualCoPresenceActive = active)
        }
    }

    fun recordWave6VisualSpotlightShown() {
        updateLastTurn { cur -> cur.copy(visualSpotlightsShown = cur.visualSpotlightsShown + 1L) }
    }

    fun syncFromUnifiedSoul(snapshot: UnifiedSoulSnapshot) {
        updateLastTurn { cur ->
            cur.copy(
                bondScore = snapshot.bondScore,
                bondStageNumber = snapshot.bondStageNumber,
                valence = snapshot.valence,
                arousal = snapshot.arousal,
                attachment = snapshot.attachment,
                hurtScore = snapshot.hurtScore,
                socialReceptivity = snapshot.socialReceptivity,
                dominantDrive = snapshot.dominantDrive.wireValue,
                bioClockPhase = snapshot.bioClockPhase.wireValue
            )
        }
    }

    fun syncLiveBioPhase(phase: BioClockPhase) {
        updateLastTurn { cur ->
            cur.copy(bioClockPhase = phase.wireValue)
        }
    }

    fun getRecentErrorsSnapshot(): List<PipelineDiagnosticError> = synchronized(lock) {
        errorRing.toList().reversed()
    }

    fun clearAll() {
        synchronized(lock) {
            errorRing.clear()
            recentNonFatalByKey.clear()
            _recentErrors.value = emptyList()
            _lastTurnSnapshot.value = LastTurnPipelineSnapshot()
        }
    }
}
