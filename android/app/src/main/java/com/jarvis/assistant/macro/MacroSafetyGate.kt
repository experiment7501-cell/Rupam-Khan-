package com.jarvis.assistant.macro

import com.jarvis.assistant.context.ContextPrivacyFilter
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.UnicodeFancyFontNormalizer
import java.util.Locale

data class SafetyGateResult(
    val requiresConfirmation: Boolean,
    val riskCategory: MacroRiskCategory,
    val reason: String
)

/**
 * Deterministic High-Impact Action Safety Gate for user-initiated Macro Agent plans.
 *
 * Strict isolation rule:
 * - Evaluates ONLY `MacroStep` items inside `MacroAgentOrchestrator`.
 * - NEVER gates, overrides, or adds confirmation prompts to background `Autonomous Messaging`
 *   (`Full Auto-Reply` or `Voice Override Mode`).
 *
 * Enforced high-impact categories:
 * 1. `SEND_MESSAGE` — sending any message or tapping explicit Send inside a messaging app.
 * 2. `DELETE` — deleting, erasing, uninstalling, clearing, or formatting content/apps.
 * 3. `PAYMENT_UPI` — UPI transfers, payments, checkout confirmations, or mutating actions inside banking/UPI apps.
 * 4. `CALL_UNKNOWN` — placing a phone/video call to a number or person not present in saved Contacts.
 */
object MacroSafetyGate {

    private val DESTRUCTIVE_KEYWORDS = listOf(
        "delete",
        "remove permanently",
        "uninstall",
        "erase",
        "wipe",
        "factory reset",
        "format",
        "clear all",
        "clear chat",
        "delete chat",
        "delete for everyone",
        "delete message",
        "delete photo",
        "move to trash",
        "empty trash",
        "permanently delete"
    )

    private val PAYMENT_UPI_KEYWORDS = listOf(
        "upi",
        "pay now",
        "proceed to pay",
        "send money",
        "transfer money",
        "bank transfer",
        "gpay",
        "google pay",
        "phonepe",
        "paytm",
        "bhim",
        "checkout",
        "place order",
        "confirm payment",
        "make payment",
        "scan and pay",
        "pay ₹",
        "pay rs"
    )

    private val PAYMENT_MUTATION_VERBS = listOf(
        "pay",
        "send",
        "transfer",
        "confirm",
        "proceed",
        "submit",
        "authorize",
        "buy",
        "order"
    )

    private val CALL_INTENT_KEYWORDS = listOf(
        "call ",
        "dial ",
        "place call",
        "phone call",
        "video call",
        "voice call",
        "ring "
    )

    private val MESSAGING_APP_HINTS = listOf(
        "whatsapp",
        "telegram",
        "instagram",
        "messenger",
        "facebook",
        "messages",
        "sms",
        "signal",
        "discord",
        "slack",
        "snapchat",
        "gmail",
        "mail"
    )

    private val EXPLICIT_SEND_TAP_TARGETS = setOf(
        "send",
        "send message",
        "send now",
        "send sms",
        "send email",
        "post",
        "reply"
    )

    private val PHONE_NUMBER_REGEX = Regex("""\+?\d[\d\s\-()]{6,15}\d""")

    private val VOICE_KILL_SWITCH_PHRASES = listOf(
        "stop",
        "stop macro",
        "stop it",
        "stop now",
        "stop automation",
        "cancel macro",
        "cancel all",
        "abort macro",
        "abort",
        "ruk jao",
        "ruko",
        "band karo",
        "macro band karo",
        "macro cancel karo",
        "thamo",
        "bondho koro"
    )

    fun evaluate(step: MacroStep, contacts: List<ContactRecord> = emptyList()): SafetyGateResult {
        val combinedText = buildString {
            append(step.targetApp).append(' ')
            append(step.targetQuery).append(' ')
            append(step.payload).append(' ')
            append(step.expectedPostCondition)
        }.lowercase(Locale.ROOT).trim()

        val targetQueryLower = step.targetQuery.trim().lowercase(Locale.ROOT)
        val targetAppLower = step.targetApp.trim().lowercase(Locale.ROOT)

        // 1. DRAFT_MESSAGE is explicitly safe (never taps Send) — auto-execute unless it targets payment/delete
        if (step.actionType == MacroActionType.DRAFT_MESSAGE) {
            if (isPaymentOrUpiStep(step, targetAppLower, targetQueryLower, combinedText)) {
                return SafetyGateResult(
                    requiresConfirmation = true,
                    riskCategory = MacroRiskCategory.PAYMENT_UPI,
                    reason = "Confirm payment or UPI action in ${step.targetApp.ifBlank { "payment app" }} before proceeding."
                )
            }
            return SafetyGateResult(
                requiresConfirmation = false,
                riskCategory = MacroRiskCategory.NONE,
                reason = "Drafting without sending is safe."
            )
        }

        // 2. Payment / UPI check (highest financial priority)
        if (isPaymentOrUpiStep(step, targetAppLower, targetQueryLower, combinedText)) {
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.PAYMENT_UPI,
                reason = "High-impact financial or UPI action detected in ${step.targetApp.ifBlank { "payment app" }}."
            )
        }

        // 3. Destructive Delete check
        if (DESTRUCTIVE_KEYWORDS.any { combinedText.contains(it) }) {
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.DELETE,
                reason = "Destructive delete or removal action requires your confirmation."
            )
        }

        // 4. Send Message check (explicit SEND_MESSAGE action or tapping Send inside a messaging app)
        if (step.actionType == MacroActionType.SEND_MESSAGE) {
            val recipientLabel = step.resolvedRecipient.ifBlank { step.targetQuery.ifBlank { "recipient" } }
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.SEND_MESSAGE,
                reason = "Review and confirm sending this message to $recipientLabel."
            )
        }
        if (step.actionType == MacroActionType.FIND_AND_TAP &&
            isMessagingApp(targetAppLower) &&
            EXPLICIT_SEND_TAP_TARGETS.any { targetQueryLower == it || targetQueryLower.startsWith("$it ") }
        ) {
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.SEND_MESSAGE,
                reason = "Confirm tapping '${step.targetQuery.trim()}' in ${step.targetApp.ifBlank { "messaging app" }}."
            )
        }

        // 5. Call Unknown Contact check
        if (isUnknownCallStep(step, targetAppLower, combinedText, contacts)) {
            val callee = step.resolvedRecipient.ifBlank { step.targetQuery.ifBlank { step.payload } }.trim()
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.CALL_UNKNOWN,
                reason = "Confirm calling '${callee.ifBlank { "unknown number" }}' (not found in saved contacts)."
            )
        }

        // 6. Safe navigation / read / scroll / wait steps auto-execute without interrupting the user
        val isInherentlySafeReadOrNav = step.actionType == MacroActionType.OPEN_APP ||
            step.actionType == MacroActionType.SCROLL ||
            step.actionType == MacroActionType.READ_SCREEN ||
            step.actionType == MacroActionType.WAIT_FOR_UI

        if (!isInherentlySafeReadOrNav && step.requiresUserConfirmation) {
            return SafetyGateResult(
                requiresConfirmation = true,
                riskCategory = MacroRiskCategory.SEND_MESSAGE,
                reason = "Confirm executing '${step.targetQuery.ifBlank { step.actionType.displayVerb }}' in ${step.targetApp.ifBlank { "current app" }}."
            )
        }

        return SafetyGateResult(
            requiresConfirmation = false,
            riskCategory = MacroRiskCategory.NONE,
            reason = "Safe step — auto-executing."
        )
    }

    /**
     * Returns `true` when spoken or typed input is an immediate Macro kill-switch command.
     */
    fun isVoiceKillSwitch(utterance: String): Boolean {
        val cleaned = utterance.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return false
        if (VOICE_KILL_SWITCH_PHRASES.any { cleaned == it }) return true
        if (cleaned.startsWith("jarvis ")) {
            val withoutWake = cleaned.removePrefix("jarvis ").trim()
            if (VOICE_KILL_SWITCH_PHRASES.any { withoutWake == it }) return true
        }
        return cleaned.contains("stop macro") ||
            cleaned.contains("cancel macro") ||
            cleaned.contains("abort macro") ||
            cleaned.contains("stop automation") ||
            cleaned.contains("cancel all steps")
    }

    private fun isPaymentOrUpiStep(
        step: MacroStep,
        targetAppLower: String,
        targetQueryLower: String,
        combinedText: String
    ): Boolean {
        val isSensitiveFinanceApp = ContextPrivacyFilter.isSensitivePackageOrApp(targetAppLower, targetAppLower)
        if (isSensitiveFinanceApp) {
            // Opening a finance app read-only is allowed; any tap/input/send action inside it requires confirmation
            if (step.actionType == MacroActionType.FIND_AND_TAP ||
                step.actionType == MacroActionType.INPUT_TEXT ||
                step.actionType == MacroActionType.SEND_MESSAGE
            ) {
                return true
            }
        }
        val hasPaymentKeyword = PAYMENT_UPI_KEYWORDS.any { combinedText.contains(it) }
        if (!hasPaymentKeyword) return false

        // Plain read-only open/scroll/read doesn't trigger unless it's an actionable payment mutation
        if (step.actionType == MacroActionType.READ_SCREEN || step.actionType == MacroActionType.SCROLL) {
            return false
        }
        return step.actionType == MacroActionType.SEND_MESSAGE ||
            step.actionType == MacroActionType.INPUT_TEXT ||
            step.actionType == MacroActionType.FIND_AND_TAP ||
            PAYMENT_MUTATION_VERBS.any { targetQueryLower.contains(it) || combinedText.contains("$it ₹") || combinedText.contains("$it rs") }
    }

    private fun isMessagingApp(targetAppLower: String): Boolean {
        if (targetAppLower.isBlank()) return false
        if (ContextPrivacyFilter.isMessagingAppPackage(targetAppLower)) return true
        return MESSAGING_APP_HINTS.any { targetAppLower.contains(it) }
    }

    private fun isUnknownCallStep(
        step: MacroStep,
        targetAppLower: String,
        combinedText: String,
        contacts: List<ContactRecord>
    ): Boolean {
        val isDialerApp = targetAppLower.contains("phone") ||
            targetAppLower.contains("dialer") ||
            targetAppLower.contains("call")
        val hasCallKeyword = CALL_INTENT_KEYWORDS.any { combinedText.contains(it) } ||
            (isDialerApp && (step.actionType == MacroActionType.FIND_AND_TAP || step.actionType == MacroActionType.INPUT_TEXT))
        if (!hasCallKeyword) return false
        if (step.actionType == MacroActionType.OPEN_APP || step.actionType == MacroActionType.READ_SCREEN) {
            return false
        }

        val candidatePhoneDigits = listOf(step.resolvedPhone, step.targetQuery, step.payload)
            .mapNotNull { PHONE_NUMBER_REGEX.find(it)?.value }
            .firstOrNull()
            ?.filter { it.isDigit() }
            .orEmpty()

        val candidateName = normalizeName(step.resolvedRecipient.ifBlank { step.targetQuery })

        if (candidatePhoneDigits.length >= 7) {
            val tail = candidatePhoneDigits.takeLast(10)
            val matchedPhone = contacts.any { c ->
                val cDigits = c.phone.filter { it.isDigit() }
                cDigits.isNotEmpty() && cDigits.takeLast(10) == tail
            }
            return !matchedPhone
        }

        if (candidateName.isNotBlank()) {
            val matchedName = contacts.any { c ->
                val cNorm = normalizeName(c.name)
                val nickMatch = c.nicknameList().any { normalizeName(it) == candidateName }
                cNorm == candidateName ||
                    cNorm.startsWith("$candidateName ") ||
                    candidateName.startsWith("$cNorm ") ||
                    nickMatch
            }
            return !matchedName
        }

        return true
    }

    private fun normalizeName(raw: String): String {
        return UnicodeFancyFontNormalizer.normalizeAndStripDecorations(raw)
            .lowercase(Locale.ROOT)
            .replace(Regex("\\b(call|dial|phone|video|voice|to|on|whatsapp)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
