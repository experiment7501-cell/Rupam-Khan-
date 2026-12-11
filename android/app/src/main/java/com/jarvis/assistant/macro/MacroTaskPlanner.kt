package com.jarvis.assistant.macro

import android.content.Context
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisVaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Provider-agnostic Sequential Macro Task Planner.
 *
 * Depends ONLY on `MacroPlannerProvider`, `MacroPromptContract`, `JarvisContextEngine`,
 * and `JarvisVaultDatabase` — zero direct dependency on Gemini SDKs or transport details.
 */
class MacroTaskPlanner(
    private val appContext: Context,
    private val plannerProvider: MacroPlannerProvider = MacroPlannerProviderRegistry.resolve(appContext)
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

        val contactHints = buildRelevantContactHints(cleanCommand, contacts, aliases)
        val request = MacroPlanningRequest(
            command = cleanCommand,
            systemPrompt = MacroPromptContract.buildSystemPrompt(MacroPromptContract.MAX_MACRO_STEPS),
            userPrompt = MacroPromptContract.buildUserPrompt(
                command = cleanCommand,
                unifiedContextBlock = contextBlock,
                contactHints = contactHints
            ),
            jsonSchema = MacroPromptContract.buildStructuredSchemaJson(),
            maxSteps = MacroPromptContract.MAX_MACRO_STEPS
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
