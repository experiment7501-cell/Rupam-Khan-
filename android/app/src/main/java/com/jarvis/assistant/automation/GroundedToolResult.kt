package com.jarvis.assistant.automation

import androidx.annotation.Keep
import org.json.JSONObject
import java.util.Locale

@Keep
enum class ToolExecutionStatus(val wireValue: String) {
    VERIFIED_SUCCESS("VERIFIED_SUCCESS"),
    FAILED("FAILED"),
    TIMEOUT("TIMEOUT"),
    PC_OFFLINE("PC_OFFLINE"),
    QUOTA_BLOCKED("QUOTA_BLOCKED"),
    NEEDS_USER_TAP("NEEDS_USER_TAP")
}

/**
 * Grounded Truth Tool Result contract preventing hallucinated "done/played/typed/skipped" claims.
 * Whenever `status != VERIFIED_SUCCESS`, `[HARD_FACT_DO_NOT_HALLUCINATE]` is injected into `message`
 * so both Chat and Live Voice report the exact verified outcome honestly.
 */
@Keep
data class GroundedToolResult(
    val ok: Boolean,
    val status: ToolExecutionStatus,
    val tool: String,
    val target: String = "",
    val observedPackage: String = "",
    val observedEvidence: String = "",
    val errorReason: String = "",
    val message: String = ""
) {
    fun toJson(): JSONObject {
        val finalMessage = decorateMessage(status, message, errorReason)
        return JSONObject().apply {
            put("ok", ok && status == ToolExecutionStatus.VERIFIED_SUCCESS)
            put("status", status.wireValue)
            put("tool", tool)
            if (target.isNotBlank()) put("target", target)
            if (observedPackage.isNotBlank()) put("observedPackage", observedPackage)
            if (observedEvidence.isNotBlank()) put("observedEvidence", observedEvidence)
            if (errorReason.isNotBlank()) put("errorReason", errorReason)
            put("message", finalMessage)
            if (status != ToolExecutionStatus.VERIFIED_SUCCESS) {
                put("hardFactGuard", true)
            }
        }
    }

    companion object {
        const val HARD_FACT_GUARD_TAG = "[HARD_FACT_DO_NOT_HALLUCINATE]"

        fun decorateMessage(
            status: ToolExecutionStatus,
            message: String,
            errorReason: String = ""
        ): String {
            val base = message.trim().ifBlank {
                when (status) {
                    ToolExecutionStatus.VERIFIED_SUCCESS -> "Action verified."
                    ToolExecutionStatus.TIMEOUT -> "Action timed out before verification."
                    ToolExecutionStatus.PC_OFFLINE -> "PC is offline or disconnected right now."
                    ToolExecutionStatus.QUOTA_BLOCKED -> "API quota or rate limit blocked this step."
                    ToolExecutionStatus.NEEDS_USER_TAP -> "Opened target screen; user tap needed to finish."
                    ToolExecutionStatus.FAILED -> errorReason.ifBlank { "Action could not be verified." }
                }
            }
            if (status == ToolExecutionStatus.VERIFIED_SUCCESS) return base
            return if (base.contains(HARD_FACT_GUARD_TAG)) base else "$HARD_FACT_GUARD_TAG $base"
        }

        fun inferStatus(raw: JSONObject): ToolExecutionStatus {
            val explicit = raw.optString("status", "").trim().uppercase(Locale.ROOT)
            when (explicit) {
                "VERIFIED_SUCCESS", "COMPLETED", "SUCCESS" -> {
                    return if (raw.optBoolean("ok", true)) ToolExecutionStatus.VERIFIED_SUCCESS else ToolExecutionStatus.FAILED
                }
                "PC_OFFLINE", "PC_TUNNEL_UNAVAILABLE", "OFFLINE" -> return ToolExecutionStatus.PC_OFFLINE
                "NEEDS_USER_TAP", "AWAITING_USER_TAP", "AWAITING_CONFIRMATION" -> return ToolExecutionStatus.NEEDS_USER_TAP
                "QUOTA_BLOCKED", "RATE_LIMITED", "DAILY_QUOTA_EXHAUSTED" -> return ToolExecutionStatus.QUOTA_BLOCKED
                "TIMEOUT", "AUTOMATION_TIMEOUT", "TIMED_OUT" -> return ToolExecutionStatus.TIMEOUT
                "FAILED", "ERROR", "BLOCKED", "ABORTED", "EXHAUSTED", "CANCELLED" -> return ToolExecutionStatus.FAILED
            }

            if (raw.optBoolean("ok", false)) {
                return ToolExecutionStatus.VERIFIED_SUCCESS
            }

            val errCombined = buildString {
                append(raw.optString("error", "")).append(' ')
                append(raw.optString("errorReason", "")).append(' ')
                append(raw.optString("message", ""))
            }.lowercase(Locale.ROOT)

            return when {
                errCombined.contains("pc_offline") ||
                    errCombined.contains("pc_tunnel_unavailable") ||
                    errCombined.contains("pc offline") ||
                    errCombined.contains("tunnel offline") ||
                    errCombined.contains("tunnel connect nahi hai") ||
                    errCombined.contains("pc disconnected") -> ToolExecutionStatus.PC_OFFLINE
                errCombined.contains("quota") ||
                    errCombined.contains("rate limit") ||
                    errCombined.contains("429") ||
                    errCombined.contains("exhausted") -> ToolExecutionStatus.QUOTA_BLOCKED
                errCombined.contains("timeout") ||
                    errCombined.contains("timed out") -> ToolExecutionStatus.TIMEOUT
                errCombined.contains("needs_user_tap") ||
                    errCombined.contains("accessibility") && errCombined.contains("off") ||
                    errCombined.contains("tap") && errCombined.contains("confirm") -> ToolExecutionStatus.NEEDS_USER_TAP
                else -> ToolExecutionStatus.FAILED
            }
        }

        /**
         * Wraps any raw tool JSON response idempotently so non-success outcomes ALWAYS carry
         * structured `status`, `tool`, `hardFactGuard=true`, and `[HARD_FACT_DO_NOT_HALLUCINATE]`.
         */
        @JvmStatic
        fun wrapToolJsonIfNeeded(toolName: String, raw: JSONObject): JSONObject {
            val out = JSONObject(raw.toString())
            val status = inferStatus(out)
            if (out.optString("tool", "").isBlank()) {
                out.put("tool", toolName.trim().ifBlank { "device_tool" })
            }
            if (out.optString("status", "").isBlank()) {
                out.put("status", status.wireValue)
            }
            val existingErr = out.optString("errorReason", "").ifBlank { out.optString("error", "") }
            if (status != ToolExecutionStatus.VERIFIED_SUCCESS) {
                out.put("ok", false)
                out.put("hardFactGuard", true)
                if (existingErr.isNotBlank() && out.optString("errorReason", "").isBlank()) {
                    out.put("errorReason", existingErr)
                }
                val decorated = decorateMessage(status, out.optString("message", ""), existingErr)
                out.put("message", decorated)
            }
            return out
        }
    }
}
