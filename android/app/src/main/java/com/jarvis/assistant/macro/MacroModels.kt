package com.jarvis.assistant.macro

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Typed sequential actions supported by JARVIS's Phase 2 Macro Agent Orchestrator.
 */
enum class MacroActionType(val wireValue: String, val displayVerb: String) {
    OPEN_APP("OPEN_APP", "Opening"),
    FIND_AND_TAP("FIND_AND_TAP", "Tapping"),
    INPUT_TEXT("INPUT_TEXT", "Typing"),
    SCROLL("SCROLL", "Scrolling"),
    READ_SCREEN("READ_SCREEN", "Reading screen"),
    DRAFT_MESSAGE("DRAFT_MESSAGE", "Drafting message"),
    SEND_MESSAGE("SEND_MESSAGE", "Sending message"),
    WAIT_FOR_UI("WAIT_FOR_UI", "Waiting for UI");

    companion object {
        fun fromWire(raw: String?): MacroActionType {
            val clean = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: when (clean) {
                "LAUNCH_APP", "LAUNCH", "OPEN" -> OPEN_APP
                "TAP", "CLICK", "CLICK_TEXT", "FIND_TAP" -> FIND_AND_TAP
                "TYPE", "TYPE_TEXT", "ENTER_TEXT", "WRITE" -> INPUT_TEXT
                "SWIPE" -> SCROLL
                "INSPECT", "INSPECT_SCREEN", "READ" -> READ_SCREEN
                "DRAFT", "COMPOSE_MESSAGE", "COMPOSE" -> DRAFT_MESSAGE
                "SEND", "MESSAGE", "SEND_MSG" -> SEND_MESSAGE
                "WAIT", "WAIT_UI", "PAUSE_FOR_UI" -> WAIT_FOR_UI
                else -> FIND_AND_TAP
            }
        }
    }
}

/**
 * Deterministic high-impact risk categories enforced by `MacroSafetyGate`.
 * Strictly isolated to user-initiated Macro Agent steps — NEVER applied to background Auto-Reply.
 */
enum class MacroRiskCategory(val wireValue: String, val badgeLabel: String) {
    NONE("NONE", "Safe"),
    SEND_MESSAGE("SEND_MESSAGE", "Send Message"),
    DELETE("DELETE", "Destructive Delete"),
    PAYMENT_UPI("PAYMENT_UPI", "Payment / UPI"),
    CALL_UNKNOWN("CALL_UNKNOWN", "Unknown Call")
}

enum class MacroStepStatus(val wireValue: String) {
    PENDING("PENDING"),
    RUNNING("RUNNING"),
    AWAITING_CONFIRMATION("AWAITING_CONFIRMATION"),
    COMPLETED("COMPLETED"),
    SKIPPED("SKIPPED"),
    FAILED("FAILED"),
    CANCELLED("CANCELLED")
}

enum class MacroExecutionPhase(val wireValue: String) {
    IDLE("IDLE"),
    PLANNING("PLANNING"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    AWAITING_CONFIRMATION("AWAITING_CONFIRMATION"),
    COMPLETED("COMPLETED"),
    CANCELLED("CANCELLED"),
    FAILED("FAILED")
}

enum class MacroConfirmationDecision {
    CONFIRM,
    SKIP,
    CANCEL_ALL
}

data class MacroConfirmationResponse(
    val decision: MacroConfirmationDecision,
    val editedPayload: String? = null
)

/**
 * Single sequential step inside a `MacroPlan`.
 */
data class MacroStep(
    val stepId: String = "step_${UUID.randomUUID().toString().take(8)}",
    val targetApp: String = "",
    val actionType: MacroActionType = MacroActionType.OPEN_APP,
    val targetQuery: String = "",
    val payload: String = "",
    val requiresUserConfirmation: Boolean = false,
    val expectedPostCondition: String = "",
    val riskCategory: MacroRiskCategory = MacroRiskCategory.NONE,
    val resolvedRecipient: String = "",
    val resolvedPhone: String = "",
    val status: MacroStepStatus = MacroStepStatus.PENDING,
    val attemptCount: Int = 0,
    val verificationSummary: String = "",
    val usedVisionFallback: Boolean = false
) {
    fun buildCompactLabel(): String {
        val appClean = targetApp.trim()
        val queryClean = targetQuery.trim()
        val recipientClean = resolvedRecipient.ifBlank { queryClean }
        return when (actionType) {
            MacroActionType.OPEN_APP -> "Opening ${appClean.ifBlank { queryClean.ifBlank { "app" } }}..."
            MacroActionType.FIND_AND_TAP -> "Tapping ${queryClean.ifBlank { "element" }}${if (appClean.isNotBlank()) " in $appClean" else ""}..."
            MacroActionType.INPUT_TEXT -> "Typing into ${queryClean.ifBlank { appClean.ifBlank { "field" } }}..."
            MacroActionType.SCROLL -> "Scrolling ${queryClean.ifBlank { "down" }}${if (appClean.isNotBlank()) " in $appClean" else ""}..."
            MacroActionType.READ_SCREEN -> "Reading ${appClean.ifBlank { "current screen" }}..."
            MacroActionType.DRAFT_MESSAGE -> "Drafting message to ${recipientClean.ifBlank { "recipient" }}${if (appClean.isNotBlank()) " on $appClean" else ""}..."
            MacroActionType.SEND_MESSAGE -> "Sending message to ${recipientClean.ifBlank { "recipient" }}${if (appClean.isNotBlank()) " on $appClean" else ""}..."
            MacroActionType.WAIT_FOR_UI -> "Waiting for ${expectedPostCondition.ifBlank { queryClean.ifBlank { appClean.ifBlank { "screen" } } }}..."
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("stepId", stepId)
        .put("targetApp", targetApp)
        .put("actionType", actionType.wireValue)
        .put("targetQuery", targetQuery)
        .put("payload", payload)
        .put("requiresUserConfirmation", requiresUserConfirmation)
        .put("expectedPostCondition", expectedPostCondition)
        .put("riskCategory", riskCategory.wireValue)
        .put("resolvedRecipient", resolvedRecipient)
        .put("status", status.wireValue)
        .put("attemptCount", attemptCount)
        .put("verificationSummary", verificationSummary)
        .put("usedVisionFallback", usedVisionFallback)
}

/**
 * Ordered sequential macro execution plan produced by `MacroTaskPlanner`.
 */
data class MacroPlan(
    val planId: String = "macro_${UUID.randomUUID().toString().take(8)}",
    val originalCommand: String,
    val summary: String,
    val steps: List<MacroStep>,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject {
        val stepsArr = JSONArray()
        steps.forEach { stepsArr.put(it.toJson()) }
        return JSONObject()
            .put("planId", planId)
            .put("originalCommand", originalCommand)
            .put("summary", summary)
            .put("stepCount", steps.size)
            .put("steps", stepsArr)
    }
}

/**
 * Active high-impact confirmation prompt surfaced in the in-app Compose Confirmation Sheet
 * and actionable Android notification.
 */
data class MacroConfirmationRequest(
    val planId: String,
    val stepId: String,
    val stepNumber: Int,
    val totalSteps: Int,
    val actionType: MacroActionType,
    val riskCategory: MacroRiskCategory,
    val targetApp: String,
    val recipientOrTarget: String,
    val draftPayload: String,
    val isPayloadEditable: Boolean,
    val reason: String,
    val expiresAtMs: Long
)

/**
 * Ephemeral live UI & orchestrator state observed by `JarvisMainViewModel`, `MacroHudOverlay`,
 * and `MacroNotificationController`.
 */
data class MacroExecutionState(
    val phase: MacroExecutionPhase = MacroExecutionPhase.IDLE,
    val activePlan: MacroPlan? = null,
    val currentStepIndex: Int = 0,
    val statusHeadline: String = "",
    val pendingConfirmation: MacroConfirmationRequest? = null,
    val lastError: String = "",
    val completedStepsCount: Int = 0,
    val skippedStepsCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val totalSteps: Int
        get() = activePlan?.steps?.size ?: 0

    val currentStepNumber: Int
        get() = if (totalSteps == 0) 0 else (currentStepIndex + 1).coerceIn(1, totalSteps)

    val isActive: Boolean
        get() = phase == MacroExecutionPhase.PLANNING ||
            phase == MacroExecutionPhase.RUNNING ||
            phase == MacroExecutionPhase.PAUSED ||
            phase == MacroExecutionPhase.AWAITING_CONFIRMATION

    val isHudVisible: Boolean
        get() = phase != MacroExecutionPhase.IDLE

    val stepCounterLabel: String
        get() = when {
            phase == MacroExecutionPhase.PLANNING -> "PLANNING"
            totalSteps > 0 -> "STEP $currentStepNumber/$totalSteps"
            else -> phase.wireValue
        }

    val progressFraction: Float
        get() {
            val total = totalSteps
            if (total <= 0) return 0f
            return when (phase) {
                MacroExecutionPhase.COMPLETED -> 1f
                else -> ((completedStepsCount + skippedStepsCount).toFloat() / total.toFloat()).coerceIn(0f, 1f)
            }
        }
}
