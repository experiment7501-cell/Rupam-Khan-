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
    val orchestratedWhisperTokens: Int = 0
)

/**
 * Single authoritative runtime diagnostics & structured error ring for JARVIS V5.
 * Replaces silent swallowed exceptions across WebSocket, Native Audio, SQLite, and Soul engines
 * and streams live pipeline telemetry directly into the 5-Tap Hidden Developer Vault.
 */
object JarvisPipelineDiagnostics {

    const val MAX_ERROR_RING = 25

    private val lock = Any()
    private val errorRing = ArrayDeque<PipelineDiagnosticError>(MAX_ERROR_RING + 1)

    private val _recentErrors = MutableStateFlow<List<PipelineDiagnosticError>>(emptyList())
    val recentErrors: StateFlow<List<PipelineDiagnosticError>> = _recentErrors.asStateFlow()

    private val _lastTurnSnapshot = MutableStateFlow(LastTurnPipelineSnapshot())
    val lastTurnSnapshot: StateFlow<LastTurnPipelineSnapshot> = _lastTurnSnapshot.asStateFlow()

    fun recordError(
        component: String,
        message: String,
        throwable: Throwable? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanComponent = component.trim().ifBlank { "Pipeline" }.take(48)
        val cleanMsg = message.replace(Regex("\\s+"), " ").trim().take(220)
        val exType = throwable?.javaClass?.simpleName.orEmpty()
        val detail = if (throwable?.message.isNullOrBlank()) {
            cleanMsg
        } else {
            "$cleanMsg (${throwable?.message?.take(120)})"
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

    fun recordLiveMidCallWhisper(whisperText: String, sent: Boolean, nowMs: Long = System.currentTimeMillis()) {
        updateLastTurn { cur ->
            cur.copy(
                timestampMs = nowMs,
                liveMidCallWhisperSent = sent,
                liveMidCallWhisperPreview = whisperText.take(140)
            )
        }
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
            _recentErrors.value = emptyList()
            _lastTurnSnapshot.value = LastTurnPipelineSnapshot()
        }
    }
}
