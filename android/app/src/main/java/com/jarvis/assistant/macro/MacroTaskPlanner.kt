package com.jarvis.assistant.macro

import android.content.Context
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.voice.LiveWebSearchEngine
import com.jarvis.assistant.voice.SearchDepth
import com.jarvis.assistant.voice.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.Locale

/**
 * Provider-agnostic Sequential Macro Task Planner.
 *
 * Depends ONLY on `MacroPlannerProvider`, `MacroPromptContract`, `JarvisContextEngine`,
 * and `JarvisVaultDatabase` — zero direct dependency on Gemini SDKs or transport details.
 *
 * When a macro command asks for fresh real-time facts (weather, live scores, prices, news),
 * runs a lightweight Step 1 plain-text web search (`tools: [{ googleSearch: {} }]`, NO JSON mime type),
 * then passes those facts into Step 2 (`MacroPlannerProvider.generatePlanJson` with strict JSON schema).
 */
class MacroTaskPlanner(
    private val appContext: Context,
    private val plannerProvider: MacroPlannerProvider = MacroPlannerProviderRegistry.resolve(appContext),
    private val webFactResolver: (suspend (String) -> String)? = null
) {

    suspend fun planCommand(
        command: String,
        prestructuredSteps: JSONArray? = null,
        providedSummary: String = ""
    ): MacroPlan = withContext(Dispatchers.IO) {
        val cleanCommand = command.trim()
        val vault = JarvisVaultDatabase.getInstance(appContext)
        val contacts = vault.contacts.value
        val aliases = vault.contactAliases.value

        if (prestructuredSteps != null && prestructuredSteps.length() > 0) {
            val fromToolArgs = MacroPromptContract.buildPlanFromStepsArray(
                originalCommand = cleanCommand,
                summary = providedSummary,
                stepsArray = prestructuredSteps,
                contacts = contacts,
                aliases = aliases
            )
            if (fromToolArgs != null) {
                return@withContext fromToolArgs
            }
        }

        val contextBlock = runCatching {
            JarvisContextEngine.getInstance(appContext)
                .buildCompactPromptBlock(
                    queryHint = cleanCommand,
                    maxMemories = 4,
                    maxGuides = 3
                )
        }.getOrDefault("")

        // Two-step web grounding: fetch fresh facts via plain-text googleSearch first,
        // never mixing googleSearch into the JSON schema planner request.
        val webFacts = if (needsFreshWebInfo(cleanCommand)) {
            runCatching {
                webFactResolver?.invoke(cleanCommand) ?: fetchLiveWebFactsForMacro(cleanCommand)
            }.onFailure { err ->
                runCatching {
                    android.util.Log.w("MacroTaskPlanner", "Macro Step 1 web search failed: ${err.message}")
                }
            }.getOrDefault("")
        } else {
            ""
        }

        val contactHints = buildRelevantContactHints(cleanCommand, contacts, aliases)
        val request = MacroPlanningRequest(
            command = cleanCommand,
            systemPrompt = MacroPromptContract.buildSystemPrompt(MacroPromptContract.MAX_MACRO_STEPS),
            userPrompt = MacroPromptContract.buildUserPrompt(
                command = cleanCommand,
                unifiedContextBlock = contextBlock,
                contactHints = contactHints,
                webFacts = webFacts
            ),
            jsonSchema = MacroPromptContract.buildStructuredSchemaJson(),
            maxSteps = MacroPromptContract.MAX_MACRO_STEPS,
            webFacts = webFacts
        )

        val response = runCatching { plannerProvider.generatePlanJson(request) }.getOrNull()
        if (response != null && response.succeeded && response.rawJson.isNotBlank()) {
            val parsed = MacroPromptContract.parsePlanFromJson(
                rawJson = response.rawJson,
                originalCommand = cleanCommand,
                contacts = contacts,
                aliases = aliases
            )
            if (parsed != null) {
                return@withContext parsed
            }
        }

        MacroPromptContract.buildDeterministicFallbackPlan(
            originalCommand = cleanCommand,
            contacts = contacts,
            aliases = aliases
        )
    }

    private suspend fun fetchLiveWebFactsForMacro(command: String): String {
        val webSearchEnabled = runCatching {
            JarvisSettingsStore.getInstance(appContext).webSearchEnabled.value
        }.getOrDefault(false)
        if (!webSearchEnabled) return ""
        val apiKey = JarvisSettings.sanitizeGeminiApiKey(
            CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
        )
        if (!JarvisSettings.isValidGeminiApiKeyFormat(apiKey)) return ""

        val engine = LiveWebSearchEngine(appContext = appContext)
        val result = engine.search(
            query = command,
            apiKey = apiKey,
            isEnabled = true,
            depth = SearchDepth.QUICK
        )
        return when (result) {
            is SearchResult.Success -> buildString {
                append(result.summary.trim())
                if (result.sources.isNotEmpty()) {
                    append("\nSources: ")
                    append(result.sources.take(3).joinToString(", ") { it.title })
                }
            }
            is SearchResult.BadRequestOrModel -> {
                runCatching {
                    android.util.Log.e(
                        "MacroTaskPlanner",
                        "Macro Step 1 web search HTTP ${result.httpCode}: ${result.message}"
                    )
                }
                ""
            }
            is SearchResult.QuotaExceeded -> {
                runCatching { android.util.Log.w("MacroTaskPlanner", result.message) }
                ""
            }
            is SearchResult.InvalidApiKey -> {
                runCatching { android.util.Log.w("MacroTaskPlanner", result.message) }
                ""
            }
            is SearchResult.UnexpectedError -> {
                runCatching { android.util.Log.e("MacroTaskPlanner", result.message) }
                ""
            }
            else -> ""
        }
    }

    private fun buildRelevantContactHints(
        command: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): String {
        if (contacts.isEmpty()) return ""
        val words = command.split(Regex("[^\\p{L}\\p{N}]+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
            .take(12)
        val matched = LinkedHashMap<String, ContactRecord>()
        for (word in words) {
            val hits = ContactResolver.resolve(word, contacts, aliases)
            hits.firstOrNull()?.contact?.let { c ->
                matched[c.id] = c
            }
            if (matched.size >= 5) break
        }
        if (matched.isEmpty()) return ""
        return matched.values.joinToString("\n") { c ->
            "- ${c.name}${if (c.nickname.isNotBlank()) " (${c.nickname})" else ""}: ${c.phone}"
        }
    }

    companion object {
        const val MAX_MACRO_STEPS = MacroPromptContract.MAX_MACRO_STEPS

        private val FRESH_WEB_CUE_REGEX = Regex(
            pattern = "\\b(weather|forecast|temperature|rain|score|match|ipl|cricket|football|news|headline|latest|today|live|price|rate|stock|nifty|sensex|crypto|bitcoin|btc|gold|petrol|diesel|train|flight|status|release|update|schedule|timing|aaj|kal\\s+ka\\s+mausam|taaza|khabar)\\b",
            option = RegexOption.IGNORE_CASE
        )

        @JvmStatic
        fun needsFreshWebInfo(command: String): Boolean {
            val trimmed = command.trim()
            if (trimmed.length < 4) return false
            return FRESH_WEB_CUE_REGEX.containsMatchIn(trimmed)
        }

        @JvmStatic
        fun parsePlanFromJson(
            rawJson: String,
            originalCommand: String,
            contacts: List<ContactRecord> = emptyList(),
            aliases: List<ContactAliasRecord> = emptyList()
        ): MacroPlan? = MacroPromptContract.parsePlanFromJson(
            rawJson = rawJson,
            originalCommand = originalCommand,
            contacts = contacts,
            aliases = aliases
        )

        @JvmStatic
        fun buildPlanFromStepsArray(
            originalCommand: String,
            summary: String,
            stepsArray: JSONArray,
            contacts: List<ContactRecord> = emptyList(),
            aliases: List<ContactAliasRecord> = emptyList()
        ): MacroPlan? = MacroPromptContract.buildPlanFromStepsArray(
            originalCommand = originalCommand,
            summary = summary,
            stepsArray = stepsArray,
            contacts = contacts,
            aliases = aliases
        )

        @JvmStatic
        fun buildDeterministicFallbackPlan(
            originalCommand: String,
            contacts: List<ContactRecord> = emptyList(),
            aliases: List<ContactAliasRecord> = emptyList()
        ): MacroPlan = MacroPromptContract.buildDeterministicFallbackPlan(
            originalCommand = originalCommand,
            contacts = contacts,
            aliases = aliases
        )
    }
}
