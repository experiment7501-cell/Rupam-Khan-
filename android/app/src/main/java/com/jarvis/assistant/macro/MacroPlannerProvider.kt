package com.jarvis.assistant.macro

import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Provider-agnostic planning request passed into `MacroPlannerProvider`.
 * Contains zero Gemini/SDK/transport-specific fields so any backend (Gemini cloud REST,
 * local offline Gemma 4 via LiteRT-LM, or deterministic test fake) can fulfill it cleanly.
 */
data class MacroPlanningRequest(
    val command: String,
    val systemPrompt: String,
    val userPrompt: String,
    val jsonSchema: JSONObject,
    val maxSteps: Int = MacroPromptContract.MAX_MACRO_STEPS,
    val webFacts: String = ""
)

/**
 * Provider-agnostic raw structured JSON response returned by `MacroPlannerProvider`.
 */
data class MacroPlanningResponse(
    val rawJson: String = "",
    val providerId: String = "",
    val modelId: String = "",
    val succeeded: Boolean = false,
    val errorMessage: String = ""
)

/**
 * Provider-agnostic on-demand Screen Vision fallback request (only invoked when Accessibility
 * nodes are unlabelled/custom-rendered and foreground app is NOT banking/UPI/auth).
 */
data class MacroVisionRequest(
    val screenshotBase64: String,
    val prompt: String,
    val targetApp: String,
    val targetQuery: String,
    val expectedPostCondition: String,
    val mode: String
)

/**
 * Provider-agnostic Screen Vision fallback result.
 */
data class MacroVisionResponse(
    val found: Boolean = false,
    val xNormalized: Float = -1f,
    val yNormalized: Float = -1f,
    val verifiedPostCondition: Boolean = false,
    val summary: String = "",
    val providerId: String = ""
)

/**
 * Decoupled LLM & Vision planning provider contract for the Macro Agent.
 *
 * Current default: `GeminiMacroPlannerProvider` (`gemini-3.8-flash` / `gemini-4-hydrogen` -> `gemini-3.5-flash-lite`).
 * Future drop-in: local offline `Gemma4MacroPlannerProvider` (LiteRT-LM) with zero changes to
 * `MacroTaskPlanner`, `MacroAgentOrchestrator`, `MacroSafetyGate`, `MacroStepExecutor`, or UI.
 */
interface MacroPlannerProvider {
    val providerId: String

    suspend fun generatePlanJson(request: MacroPlanningRequest): MacroPlanningResponse

    suspend fun analyzeScreenVision(request: MacroVisionRequest): MacroVisionResponse =
        MacroVisionResponse(found = false, providerId = providerId)
}

/**
 * Runtime provider registry decoupling `MacroAgentOrchestrator`, `MacroTaskPlanner`, and
 * `AndroidMacroStepBackend` from any concrete LLM provider implementation.
 */
object MacroPlannerProviderRegistry {
    @Volatile
    private var customFactory: ((android.content.Context) -> MacroPlannerProvider)? = null

    fun registerFactory(factory: ((android.content.Context) -> MacroPlannerProvider)?) {
        customFactory = factory
    }

    fun resolve(context: android.content.Context): MacroPlannerProvider {
        val appCtx = context.applicationContext
        return customFactory?.invoke(appCtx) ?: DefaultMacroPlannerBinding.create(appCtx)
    }

    fun resetForTesting() {
        customFactory = null
    }
}

/**
 * Pure, transport-independent prompt templates, structured JSON schema definitions,
 * action/step parsing, and offline deterministic fallback decomposition.
 */
object MacroPromptContract {

    const val MAX_MACRO_STEPS = 10

    fun buildSystemPrompt(maxSteps: Int = MAX_MACRO_STEPS): String = """
        You are JARVIS's Sequential Android Macro Planner.
        Decompose the user's compound Android command into a minimal, reliable, strictly sequential list of atomic steps (1 to $maxSteps steps).
        
        ALLOWED actionType VALUES ONLY:
        - OPEN_APP: Open an installed Android app (targetApp = app name, e.g. "WhatsApp", "YouTube", "Google Keep").
        - FIND_AND_TAP: Find a UI button/result/element by visible label/description and tap it (targetQuery = visible text/button).
        - INPUT_TEXT: Type text into a search bar, note editor, or input field (targetQuery = field/context hint, payload = text to type). For saving notes in Keep/Notes, set targetApp="Notes" and payload="note text".
        - SCROLL: Scroll the current screen (targetQuery = "down" | "up" | "left" | "right").
        - READ_SCREEN: Inspect and summarize visible screen text safely.
        - DRAFT_MESSAGE: Open chat for a recipient and fill the message draft WITHOUT sending (targetApp = "WhatsApp"/"Telegram"/"Instagram"/"SMS", targetQuery = recipient name, payload = message text, requiresUserConfirmation = false).
        - SEND_MESSAGE: Send a message to a recipient (targetApp = messaging app, targetQuery = recipient name, payload = exact message text, requiresUserConfirmation = true).
        - WAIT_FOR_UI: Wait until an expected UI label/screen finishes loading (expectedPostCondition = label/app to wait for).
        
        RULES:
        1. If the user says "draft" or "likh do bina bheje", use DRAFT_MESSAGE (requiresUserConfirmation = false).
        2. If the user says "send" or "bhej do" or "message karo", use SEND_MESSAGE (requiresUserConfirmation = true).
        3. Always set requiresUserConfirmation = true for SEND_MESSAGE, DELETE/uninstall/erase actions, UPI/payments/transfers, or calling an unknown number.
        4. Keep steps concise and grounded. For YouTube playback like "YouTube khol kar Lo-Fi chalao", use OPEN_APP ("YouTube") followed by INPUT_TEXT with targetApp="YouTube", targetQuery="search", payload="Lo-Fi".
        5. Every step MUST include a clear, short expectedPostCondition (e.g., "WhatsApp chat with Rahul open", "YouTube playing Lo-Fi", "Note saved").
    """.trimIndent()

    fun buildUserPrompt(
        command: String,
        unifiedContextBlock: String,
        contactHints: String,
        webFacts: String = ""
    ): String = buildString {
        append("USER COMMAND:\n").append(command.trim()).append("\n\n")
        if (webFacts.isNotBlank()) {
            append("VERIFIED LIVE WEB FACTS:\n").append(webFacts.trim()).append("\n\n")
        }
        if (unifiedContextBlock.isNotBlank()) {
            append(unifiedContextBlock.trim()).append("\n\n")
        }
        if (contactHints.isNotBlank()) {
            append("MATCHED CONTACTS:\n").append(contactHints.trim()).append("\n\n")
        }
        append("Return strictly valid JSON matching the schema.")
    }

    fun buildVisionPrompt(step: MacroStep, mode: String): String {
        return if (mode == "locate") {
            """
            Analyze this Android screenshot to locate the UI element for:
            Target App: ${step.targetApp}
            Target Element: ${step.targetQuery}
            Return strict JSON: {"found": boolean, "x": number (0..1000 normalized), "y": number (0..1000 normalized), "summary": "short label"}
            """.trimIndent()
        } else {
            """
            Verify whether this Android screenshot satisfies the expected post-condition:
            Expected: ${step.expectedPostCondition}
            Target App: ${step.targetApp}
            Return strict JSON: {"verified": boolean, "summary": "short observation"}
            """.trimIndent()
        }
    }

    fun buildStructuredSchemaJson(): JSONObject {
        val stepProps = JSONObject()
            .put("stepId", JSONObject().put("type", "STRING"))
            .put("targetApp", JSONObject().put("type", "STRING"))
            .put(
                "actionType",
                JSONObject()
                    .put("type", "STRING")
                    .put("enum", JSONArray(MacroActionType.entries.map { it.wireValue }))
            )
            .put("targetQuery", JSONObject().put("type", "STRING"))
            .put("payload", JSONObject().put("type", "STRING"))
            .put("requiresUserConfirmation", JSONObject().put("type", "BOOLEAN"))
            .put("expectedPostCondition", JSONObject().put("type", "STRING"))

        val stepSchema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", stepProps)
            .put(
                "required",
                JSONArray(
                    listOf(
                        "stepId",
                        "targetApp",
                        "actionType",
                        "targetQuery",
                        "payload",
                        "requiresUserConfirmation",
                        "expectedPostCondition"
                    )
                )
            )

        return JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("summary", JSONObject().put("type", "STRING"))
                    .put(
                        "steps",
                        JSONObject()
                            .put("type", "ARRAY")
                            .put("items", stepSchema)
                    )
            )
            .put("required", JSONArray(listOf("summary", "steps")))
    }

    fun parseVisionResponseJson(rawJson: String, providerId: String): MacroVisionResponse {
        val cleaned = stripJsonCodeFence(rawJson)
        if (cleaned.isBlank()) return MacroVisionResponse(found = false, providerId = providerId)
        return runCatching {
            val obj = JSONObject(cleaned)
            MacroVisionResponse(
                found = obj.optBoolean("found", false),
                xNormalized = obj.optDouble("x", -1.0).toFloat(),
                yNormalized = obj.optDouble("y", -1.0).toFloat(),
                verifiedPostCondition = obj.optBoolean("verified", false),
                summary = obj.optString("summary", "").trim(),
                providerId = providerId
            )
        }.getOrDefault(MacroVisionResponse(found = false, providerId = providerId))
    }

    /**
     * Pure parser turning provider JSON (even if wrapped in markdown fences) into a sanitized,
     * deterministically safety-classified `MacroPlan`.
     */
    @JvmStatic
    fun parsePlanFromJson(
        rawJson: String,
        originalCommand: String,
        contacts: List<ContactRecord> = emptyList(),
        aliases: List<ContactAliasRecord> = emptyList()
    ): MacroPlan? {
        val cleaned = stripJsonCodeFence(rawJson)
        if (cleaned.isBlank()) return null
        val root = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        val stepsArray = root.optJSONArray("steps") ?: return null
        val summary = root.optString("summary", "").trim()
        return buildPlanFromStepsArray(
            originalCommand = originalCommand,
            summary = summary,
            stepsArray = stepsArray,
            contacts = contacts,
            aliases = aliases
        )
    }

    @JvmStatic
    fun buildPlanFromStepsArray(
        originalCommand: String,
        summary: String,
        stepsArray: JSONArray,
        contacts: List<ContactRecord> = emptyList(),
        aliases: List<ContactAliasRecord> = emptyList()
    ): MacroPlan? {
        if (stepsArray.length() == 0) return null
        val parsedSteps = mutableListOf<MacroStep>()
        val count = stepsArray.length().coerceAtMost(MAX_MACRO_STEPS)

        for (i in 0 until count) {
            val item = stepsArray.optJSONObject(i) ?: continue
            val actionType = MacroActionType.fromWire(
                item.optString("actionType", item.optString("action_type", item.optString("action", "")))
            )
            val targetApp = item.optString("targetApp", item.optString("target_app", item.optString("app", ""))).trim()
            val targetQuery = item.optString("targetQuery", item.optString("target_query", item.optString("target", ""))).trim()
            val payload = item.optString("payload", item.optString("text", item.optString("message", ""))).trim()
            val expectedPostCondition = item.optString(
                "expectedPostCondition",
                item.optString("expected_post_condition", "")
            ).trim()
            val rawConfirm = item.optBoolean(
                "requiresUserConfirmation",
                item.optBoolean("requires_user_confirmation", false)
            )
            val stepId = item.optString("stepId", item.optString("step_id", "")).trim()
                .ifBlank { "step_${i + 1}" }

            var resolvedRecipient = ""
            var resolvedPhone = ""
            if (actionType == MacroActionType.DRAFT_MESSAGE ||
                actionType == MacroActionType.SEND_MESSAGE ||
                targetQuery.isNotBlank()
            ) {
                val lookup = if (targetQuery.isNotBlank()) {
                    ContactResolver.resolve(targetQuery, contacts, aliases).firstOrNull()?.contact
                } else {
                    null
                }
                if (lookup != null) {
                    resolvedRecipient = lookup.name
                    resolvedPhone = lookup.phone
                }
            }

            val provisional = MacroStep(
                stepId = stepId,
                targetApp = targetApp,
                actionType = actionType,
                targetQuery = targetQuery,
                payload = payload,
                requiresUserConfirmation = rawConfirm,
                expectedPostCondition = expectedPostCondition.ifBlank {
                    defaultPostCondition(actionType, targetApp, targetQuery)
                },
                resolvedRecipient = resolvedRecipient,
                resolvedPhone = resolvedPhone
            )

            // Always apply deterministic MacroSafetyGate on top of provider flags
            val gate = MacroSafetyGate.evaluate(provisional, contacts)
            parsedSteps.add(
                provisional.copy(
                    requiresUserConfirmation = gate.requiresConfirmation,
                    riskCategory = gate.riskCategory
                )
            )
        }

        if (parsedSteps.isEmpty()) return null
        return MacroPlan(
            originalCommand = originalCommand.trim(),
            summary = summary.ifBlank {
                "Executing ${parsedSteps.size} step${if (parsedSteps.size == 1) "" else "s"} sequentially"
            },
            steps = parsedSteps
        )
    }

    /**
     * Deterministic local fallback planner when offline or if a provider returns malformed JSON.
     */
    @JvmStatic
    fun buildDeterministicFallbackPlan(
        originalCommand: String,
        contacts: List<ContactRecord> = emptyList(),
        aliases: List<ContactAliasRecord> = emptyList()
    ): MacroPlan {
        val clean = originalCommand.trim()
        val clauses = clean
            .split(Regex("(?i)\\b(?:and\\s+then|phir|uske\\s+baad|tarpor|then)\\b|;|\\n"))
            .flatMap { segment ->
                segment.split(Regex("(?i),\\s*(?:aur|and|ar)\\s+"))
            }
            .map { it.trim().trim(',', '.') }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(clean) }

        val steps = mutableListOf<MacroStep>()
        var idx = 1
        for (clause in clauses) {
            if (steps.size >= MAX_MACRO_STEPS) break
            val lower = clause.lowercase(Locale.ROOT)
            when {
                lower.contains("youtube") -> {
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.OPEN_APP,
                            targetApp = "YouTube",
                            targetQuery = "YouTube",
                            payload = extractMediaQuery(clause),
                            expectedPostCondition = "YouTube open",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                    val query = extractMediaQuery(clause)
                    if (query.isNotBlank()) {
                        steps.add(
                            buildSafeStep(
                                idx++,
                                MacroActionType.INPUT_TEXT,
                                targetApp = "YouTube",
                                targetQuery = "search",
                                payload = query,
                                expectedPostCondition = "YouTube playing $query",
                                contacts = contacts,
                                aliases = aliases
                            )
                        )
                    }
                }

                lower.contains("whatsapp") || lower.contains("telegram") || lower.contains("message") || lower.contains("sms") -> {
                    val platform = when {
                        lower.contains("telegram") -> "Telegram"
                        lower.contains("instagram") -> "Instagram"
                        lower.contains("sms") -> "SMS"
                        else -> "WhatsApp"
                    }
                    val isDraftOnly = lower.contains("draft") && !lower.contains("send") && !lower.contains("bhej")
                    val action = if (isDraftOnly) MacroActionType.DRAFT_MESSAGE else MacroActionType.SEND_MESSAGE
                    val recipient = extractRecipientCandidate(clause, contacts, aliases)
                    val msgPayload = extractMessageBody(clause, recipient)
                    steps.add(
                        buildSafeStep(
                            idx++,
                            action,
                            targetApp = platform,
                            targetQuery = recipient.ifBlank { "contact" },
                            payload = msgPayload.ifBlank { clause },
                            expectedPostCondition = if (isDraftOnly) "$platform draft ready" else "$platform message sent",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }

                lower.contains("note") || lower.contains("keep") || lower.contains("task") -> {
                    val noteBody = clause
                        .replace(Regex("(?i).*\\b(?:notes?|keep)\\b\\s*(?:me|mein|in|pe|par)?\\s*"), "")
                        .replace(Regex("(?i)\\b(?:likh\\s*do|save\\s*karo|add\\s*karo|save|write|likho)\\b"), "")
                        .trim()
                        .ifBlank { clause }
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.INPUT_TEXT,
                            targetApp = "Notes",
                            targetQuery = "Save note",
                            payload = noteBody,
                            expectedPostCondition = "Note saved",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }

                lower.contains("scroll") || lower.contains("swipe") -> {
                    val dir = when {
                        lower.contains("up") -> "up"
                        lower.contains("left") -> "left"
                        lower.contains("right") -> "right"
                        else -> "down"
                    }
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.SCROLL,
                            targetApp = "",
                            targetQuery = dir,
                            payload = "",
                            expectedPostCondition = "Screen scrolled $dir",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }

                lower.contains("read screen") || lower.contains("screen padho") -> {
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.READ_SCREEN,
                            targetApp = "",
                            targetQuery = "screen",
                            payload = "",
                            expectedPostCondition = "Screen summary captured",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }

                lower.contains("open ") || lower.contains("khol") || lower.contains("launch ") -> {
                    val app = clause
                        .replace(Regex("(?i)\\b(?:open|launch|kholo|khol\\s*kar|khol\\s*do|khol|karo|app)\\b"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .ifBlank { clause }
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.OPEN_APP,
                            targetApp = app,
                            targetQuery = app,
                            payload = "",
                            expectedPostCondition = "$app open",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }

                else -> {
                    steps.add(
                        buildSafeStep(
                            idx++,
                            MacroActionType.FIND_AND_TAP,
                            targetApp = "",
                            targetQuery = clause.take(80),
                            payload = "",
                            expectedPostCondition = "Action completed",
                            contacts = contacts,
                            aliases = aliases
                        )
                    )
                }
            }
        }

        return MacroPlan(
            originalCommand = clean,
            summary = "Sequential macro (${steps.size} step${if (steps.size == 1) "" else "s"})",
            steps = steps
        )
    }

    private fun buildSafeStep(
        index: Int,
        actionType: MacroActionType,
        targetApp: String,
        targetQuery: String,
        payload: String,
        expectedPostCondition: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): MacroStep {
        val lookup = if (targetQuery.isNotBlank()) {
            ContactResolver.resolve(targetQuery, contacts, aliases).firstOrNull()?.contact
        } else {
            null
        }
        val base = MacroStep(
            stepId = "step_$index",
            targetApp = targetApp,
            actionType = actionType,
            targetQuery = targetQuery,
            payload = payload,
            requiresUserConfirmation = actionType == MacroActionType.SEND_MESSAGE,
            expectedPostCondition = expectedPostCondition,
            resolvedRecipient = lookup?.name.orEmpty(),
            resolvedPhone = lookup?.phone.orEmpty()
        )
        val gate = MacroSafetyGate.evaluate(base, contacts)
        return base.copy(
            requiresUserConfirmation = gate.requiresConfirmation,
            riskCategory = gate.riskCategory
        )
    }

    private fun extractMediaQuery(clause: String): String {
        return clause
            .replace(Regex("(?i)\\b(?:youtube|yt|open|khol\\s*kar|kholo|khol|pe|par|on|play|chalao|chala\\s*do|search|lagao)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractRecipientCandidate(
        clause: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): String {
        val tokens = clause.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
        for (tok in tokens) {
            val hit = ContactResolver.resolve(tok, contacts, aliases).firstOrNull()
            if (hit != null && hit.score >= 70) {
                return hit.contact.name
            }
        }
        val hindiPattern = Regex("(?i)\\b([A-Za-z][A-Za-z0-9_]{1,20})\\s+ko\\b")
        hindiPattern.find(clause)?.groupValues?.getOrNull(1)?.let { return it }
        val englishPattern = Regex("(?i)\\b(?:to|message)\\s+([A-Za-z][A-Za-z0-9_]{1,20})\\b")
        englishPattern.find(clause)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    private fun extractMessageBody(clause: String, recipient: String): String {
        val quoted = Regex("""["“”']([^"“”']{2,200})["“”']""").find(clause)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        val afterSaying = Regex("(?i)\\b(?:saying|that|ki|likho|bol\\s*do)\\s+(.+)$").find(clause)?.groupValues?.getOrNull(1)
        if (!afterSaying.isNullOrBlank()) return afterSaying.trim()
        val cleaned = clause
            .replace(Regex("(?i)\\b(?:whatsapp|telegram|instagram|sms|par|pe|on|ko|to|message|msg|draft|send|karo|bhej\\s*do|bhejo)\\b"), " ")
            .let { if (recipient.isNotBlank()) it.replace(recipient, " ", ignoreCase = true) else it }
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { "Hey!" }
    }

    private fun defaultPostCondition(
        actionType: MacroActionType,
        targetApp: String,
        targetQuery: String
    ): String = when (actionType) {
        MacroActionType.OPEN_APP -> "${targetApp.ifBlank { targetQuery.ifBlank { "App" } }} open"
        MacroActionType.FIND_AND_TAP -> "${targetQuery.ifBlank { "Target" }} activated"
        MacroActionType.INPUT_TEXT -> "Text entered"
        MacroActionType.SCROLL -> "Screen scrolled"
        MacroActionType.READ_SCREEN -> "Screen read"
        MacroActionType.DRAFT_MESSAGE -> "Message drafted"
        MacroActionType.SEND_MESSAGE -> "Message sent"
        MacroActionType.WAIT_FOR_UI -> "UI ready"
    }

    internal fun stripJsonCodeFence(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) {
                s = s.removeSuffix("```").trim()
            }
        }
        val startIdx = s.indexOf('{')
        val endIdx = s.lastIndexOf('}')
        return if (startIdx >= 0 && endIdx > startIdx) {
            s.substring(startIdx, endIdx + 1)
        } else {
            s
        }
    }
}
