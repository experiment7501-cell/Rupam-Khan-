package com.jarvis.assistant.pcautomation

import java.util.Locale
import java.util.UUID

/**
 * JARVIS V5.5 — Human-Like PC Goal Planner.
 *
 * Translates natural-language Hinglish/English PC requests into an ordered `PcGoalPlan`:
 * 1. Explicit capability ID/codeName direct binding (from Gemini tool calls)
 * 2. Encrypted `LearnedPcSkillRepository` macro recall (instant 1-shot workflow replay)
 * 3. Compound multi-clause decomposition across the 108-capability registry
 * 4. Automatic Speculative Batching eligibility tagging for consecutive safe Tier-A steps
 */
object HumanPcGoalPlanner {

    private val COMPOUND_CLAUSE_SPLIT_REGEX = Regex(
        "\\s+(?:and\\s+then|then|and|aur\\s+phir|phir|aur)\\s+|\\s*[;,]\\s*",
        RegexOption.IGNORE_CASE
    )
    private val URL_EXTRACT_REGEX = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
    private val QUOTED_ARG_REGEX = Regex("[\"']([^\"']{1,160})[\"']")
    private val PERCENT_EXTRACT_REGEX = Regex("\\b(\\d{1,3})\\s*%")

    fun buildPlan(
        goalText: String,
        explicitCapabilityIdOrCode: String? = null,
        explicitArguments: Map<String, String> = emptyMap(),
        skillRepository: LearnedPcSkillRepository? = null
    ): PcGoalPlan {
        val cleanGoal = goalText.trim()
        val planId = "plan_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        // 1. Direct explicit capability lookup (tool call from Gemini Live / Chat)
        if (!explicitCapabilityIdOrCode.isNullOrBlank()) {
            val spec = PcCapabilityRegistry.findById(explicitCapabilityIdOrCode)
                ?: PcCapabilityRegistry.findByCodeName(explicitCapabilityIdOrCode)
            if (spec != null) {
                val mergedArgs = extractHeuristicArgs(cleanGoal, spec) + explicitArguments
                val step = PcPlannedStep(
                    stepIndex = 0,
                    capability = spec,
                    arguments = mergedArgs,
                    rationale = "Explicitly requested capability ${spec.id} (${spec.codeName})"
                )
                return PcGoalPlan(
                    planId = planId,
                    goalText = cleanGoal.ifBlank { spec.title },
                    steps = listOf(step),
                    speculativeBatchEligible = false
                )
            }
        }

        // 2. Check learned PC skills first for recurring user macros
        val matchedSkill = skillRepository?.findMatchingSkill(cleanGoal)
        if (matchedSkill != null) {
            val replayedSteps = skillRepository.decodeStepsFromSkill(matchedSkill)
            if (replayedSteps.isNotEmpty()) {
                return PcGoalPlan(
                    planId = planId,
                    goalText = cleanGoal,
                    steps = replayedSteps,
                    matchedLearnedSkillId = matchedSkill.skillId,
                    speculativeBatchEligible = isBatchEligible(replayedSteps)
                )
            }
        }

        // 3. Decompose compound Hinglish/English goals into ordered steps
        val clauses = cleanGoal.split(COMPOUND_CLAUSE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.length >= 2 }

        val plannedSteps = mutableListOf<PcPlannedStep>()
        val usedCodeNames = mutableSetOf<String>()

        if (clauses.size >= 2) {
            for (clause in clauses) {
                val match = PcCapabilityRegistry.matchCapabilitiesForGoal(clause, maxResults = 1).firstOrNull()
                if (match != null && usedCodeNames.add(match.codeName)) {
                    plannedSteps.add(
                        PcPlannedStep(
                            stepIndex = plannedSteps.size,
                            capability = match,
                            arguments = extractHeuristicArgs(clause, match) + explicitArguments,
                            rationale = "Clause match for '$clause'"
                        )
                    )
                }
            }
        }

        // 4. Fallback to single-goal registry resolution
        if (plannedSteps.isEmpty()) {
            val top = PcCapabilityRegistry.matchCapabilitiesForGoal(cleanGoal, maxResults = 1).firstOrNull()
            if (top != null) {
                plannedSteps.add(
                    PcPlannedStep(
                        stepIndex = 0,
                        capability = top,
                        arguments = extractHeuristicArgs(cleanGoal, top) + explicitArguments,
                        rationale = "Top capability match for '$cleanGoal'"
                    )
                )
            }
        }

        return PcGoalPlan(
            planId = planId,
            goalText = cleanGoal,
            steps = plannedSteps,
            speculativeBatchEligible = isBatchEligible(plannedSteps)
        )
    }

    fun isBatchEligible(steps: List<PcPlannedStep>): Boolean {
        if (steps.size < 2) return false
        return steps.all {
            it.capability.riskTier == PcRiskTier.TIER_A_AUTO &&
                it.capability.supportsSpeculativeBatch
        }
    }

    private fun extractHeuristicArgs(clause: String, spec: PcCapabilitySpec): Map<String, String> {
        val args = linkedMapOf<String, String>()
        args["goal"] = clause.take(240)
        URL_EXTRACT_REGEX.find(clause)?.value?.let { args["url"] = it }
        QUOTED_ARG_REGEX.find(clause)?.groupValues?.getOrNull(1)?.let { args["target"] = it }
        PERCENT_EXTRACT_REGEX.find(clause)?.groupValues?.getOrNull(1)?.let { args["level"] = it }

        val lower = clause.lowercase(Locale.ROOT)
        if (spec.codeName.contains("volume") && !args.containsKey("level")) {
            Regex("\\b(\\d{1,3})\\b").find(lower)?.groupValues?.getOrNull(1)?.let { args["level"] = it }
        }
        return args
    }
}
