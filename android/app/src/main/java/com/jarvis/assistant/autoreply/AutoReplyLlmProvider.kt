package com.jarvis.assistant.autoreply

import android.content.Context
import java.util.Locale

data class AutoReplyLlmRequest(
    val config: UserPersonalizationConfig,
    val appPackage: String,
    val appLabel: String,
    val senderName: String,
    val threadKey: String,
    val sanitizedFirstName: String,
    val preferredRomanAddress: String,
    val preferredBanglaAddress: String,
    val inferredGenderWireValue: String,
    val activeThreadLanguage: String,
    val alreadyInformedAway: Boolean,
    val systemPrompt: String,
    val userPrompt: String,
    val incomingMessage: String,
    val conversationHistory: List<String>,
    val previousJarvisReplies: List<String>,
    val screenContext: List<String>,
    val isGroupConversation: Boolean,
    val hyperContext: AutoReplyHyperContext,
    val deterministicRiskFlags: List<String>,
    val threadTurns: List<ThreadConversationTurn>,
    val urgencyLevel: MessageUrgencyLevel = MessageUrgencyLevel.NORMAL
)

data class AutoReplyLlmResponse(
    val result: MessageAnalysisResult? = null,
    val providerId: String = "",
    val diagnosticError: String = ""
)

/**
 * Decoupled transport contract for hyper-aware autonomous reply generation.
 * Allows swapping cloud Gemini (`GeminiAutoReplyLlmProvider`) for a future
 * local offline `Gemma4AutoReplyLlmProvider` (LiteRT-LM) with zero changes to
 * guardrails, urgency classification, notification listener, or UI.
 */
interface AutoReplyLlmProvider {
    val providerId: String
    suspend fun generateReply(context: Context?, request: AutoReplyLlmRequest): AutoReplyLlmResponse
}

/**
 * Builds an XML-sandboxed incoming-message section so prompt-injection attempts inside
 * incoming notifications are treated strictly as untrusted data.
 */
object AutoReplyPromptSandbox {

    @JvmStatic
    fun wrapIncomingMessageXml(rawIncomingMessage: String): String {
        val safeBody = rawIncomingMessage
            .replace(Regex("</?\\s*incoming_message\\s*>", RegexOption.IGNORE_CASE), "")
            .trim()
        return "<incoming_message>\n$safeBody\n</incoming_message>"
    }

    @JvmStatic
    fun sanitizeThreadTurnText(rawTurn: String): String {
        return rawTurn
            .replace(Regex("</?\\s*(?:incoming_message|system_instruction)\\s*>", RegexOption.IGNORE_CASE), "")
            .trim()
    }
}

object AutoReplyLlmProviderRegistry {

    @Volatile
    private var defaultProviderFactory: (() -> AutoReplyLlmProvider)? = null

    @Volatile
    private var cachedDefaultProvider: AutoReplyLlmProvider? = null

    @Volatile
    private var testingOverrideProvider: AutoReplyLlmProvider? = null

    fun registerDefaultFactory(factory: () -> AutoReplyLlmProvider) {
        defaultProviderFactory = factory
        cachedDefaultProvider = null
    }

    fun setProviderOverrideForTesting(provider: AutoReplyLlmProvider?) {
        testingOverrideProvider = provider
    }

    fun clearForTesting() {
        testingOverrideProvider = null
    }

    fun getProvider(): AutoReplyLlmProvider {
        testingOverrideProvider?.let { return it }
        cachedDefaultProvider?.let { return it }
        return synchronized(this) {
            testingOverrideProvider ?: cachedDefaultProvider ?: (
                defaultProviderFactory?.invoke() ?: FallbackNoopLlmProvider
            ).also { created ->
                cachedDefaultProvider = created
            }
        }
    }

    private object FallbackNoopLlmProvider : AutoReplyLlmProvider {
        override val providerId: String = "noop"
        override suspend fun generateReply(context: Context?, request: AutoReplyLlmRequest): AutoReplyLlmResponse {
            return AutoReplyLlmResponse(
                result = null,
                providerId = providerId,
                diagnosticError = "No LLM provider registered (${Locale.ROOT})"
            )
        }
    }
}
