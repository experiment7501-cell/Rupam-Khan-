package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import org.json.JSONArray
import java.time.Clock
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * V2.5 Section 7: `NightlyRoastSynthesizerWorker`
 *
 * Battery-safe WorkManager worker (`requiresCharging = true`, `requiresDeviceIdle = true`)
 * that synthesizes 5 fresh, zero-tech-jargon real-life conversation angles into encrypted
 * SQLite v16 `curiosity_queue` with a strict 24-hour TTL.
 */
class NightlyRoastSynthesizerWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            synthesizeAndEnqueueFreshAngles(applicationContext)
            Result.success()
        } catch (ex: Exception) {
            Log.w(TAG, "NightlyRoastSynthesizerWorker failed: ${ex.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "NightlyRoastWorker"
        const val UNIQUE_NIGHTLY_WORK = "jarvis_v25_nightly_roast_synthesizer"
        const val TARGET_BATCH_SIZE = 5

        fun buildChargingIdleConstraints(): Constraints {
            return Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build()
        }

        fun buildPeriodicWorkRequest(): PeriodicWorkRequest {
            return PeriodicWorkRequestBuilder<NightlyRoastSynthesizerWorker>(24L, TimeUnit.HOURS)
                .setConstraints(buildChargingIdleConstraints())
                .addTag("jarvis_v25_nightly_roast")
                .build()
        }

        fun scheduleNightlySynthesis(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_NIGHTLY_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildPeriodicWorkRequest()
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule nightly roast synthesizer: ${err.message}")
            }
        }

        fun cancelNightlySynthesis(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_NIGHTLY_WORK)
            }
        }

        /**
         * Deterministic testable synthesizer producing exactly 5 zero-tech-jargon, Zero-Leak-sanitized
         * angles into encrypted SQLite v16 `curiosity_queue` (24h TTL).
         */
        suspend fun synthesizeAndEnqueueFreshAngles(
            context: Context,
            clock: Clock = Clock.systemDefaultZone(),
            llmBatchGenerator: (suspend (String) -> String?)? = null
        ): List<CuriosityQueueItem> {
            val appCtx = context.applicationContext
            val nowMs = clock.millis()
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
            val friendName = UnifiedJarvisSoulProvider.resolveCompanionUserName(cfg.userName, cfg.userHonorific)

            val recentMemories = db.getAllEpisodicMemories(nowMs = nowMs, includeExpired = false).take(8)
            val eligibleGags = db.getEligiblePromisesAndGags(nowMs = nowMs, limit = 5)
            val recentCheckIns = db.getRecentProactiveCheckIns(JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS)
                .take(10)

            val prompt = buildNightlyPrompt(
                friendName = friendName,
                memories = recentMemories,
                promisesAndGags = eligibleGags,
                recentCheckIns = recentCheckIns
            )

            val rawLlm = runCatching {
                if (llmBatchGenerator != null) {
                    llmBatchGenerator.invoke(prompt)
                } else {
                    ProactiveCompanionGeminiClient.generateBanterOpener(appCtx, prompt)
                }
            }.getOrNull()

            val parsedFromLlm = parseFreshAnglesFromRaw(rawLlm, nowMs)
            val curated = LinkedHashMap<String, CuriosityQueueItem>()
            for (item in parsedFromLlm) {
                val key = MemoryTopicHasher.normalizeFactKey(item.realLifePromptAngle)
                if (key.isNotEmpty() && key !in curated) {
                    curated[key] = item
                }
                if (curated.size >= TARGET_BATCH_SIZE) break
            }

            // Fill remaining slots up to 5 with fresh, zero-tech-jargon grounded local angles
            if (curated.size < TARGET_BATCH_SIZE) {
                val fallbackAngles = buildZeroJargonFallbackAngles(
                    friendName = friendName,
                    memories = recentMemories,
                    promisesAndGags = eligibleGags,
                    nowMs = nowMs
                )
                for (item in fallbackAngles) {
                    val key = MemoryTopicHasher.normalizeFactKey(item.realLifePromptAngle)
                    if (key.isNotEmpty() && key !in curated) {
                        curated[key] = item
                    }
                    if (curated.size >= TARGET_BATCH_SIZE) break
                }
            }

            val finalItems = curated.values.take(TARGET_BATCH_SIZE)
            db.pruneExpiredCuriosityQueue(nowMs)
            db.enqueueCuriosityItems(finalItems, nowMs = nowMs)
            return finalItems
        }

        internal fun parseFreshAnglesFromRaw(raw: String?, nowMs: Long): List<CuriosityQueueItem> {
            if (raw.isNullOrBlank()) return emptyList()
            val out = mutableListOf<CuriosityQueueItem>()
            val expiresAt = nowMs + CuriosityQueueItem.DEFAULT_TTL_MS

            // Try JSON array first
            val jsonStart = raw.indexOf('[')
            val jsonEnd = raw.lastIndexOf(']')
            if (jsonStart >= 0 && jsonEnd > jsonStart) {
                runCatching {
                    val arr = JSONArray(raw.substring(jsonStart, jsonEnd + 1))
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i)
                        val tag = obj?.optString("vibeTag").orEmpty().ifBlank { CompanionVibe.CASUAL_VIBE.prefixTag }
                        val angle = obj?.optString("angle").orEmpty()
                            .ifBlank { obj?.optString("realLifePromptAngle").orEmpty() }
                        val clean = sanitizeAngleStrict(angle)
                        if (clean.isNotBlank()) {
                            out.add(
                                CuriosityQueueItem(
                                    id = "cur_${UUID.randomUUID().toString().take(10)}",
                                    vibeTag = normalizeVibeTag(tag),
                                    realLifePromptAngle = clean,
                                    createdAtMs = nowMs,
                                    expiresAtMs = expiresAt,
                                    consumed = false
                                )
                            )
                        }
                    }
                }
            }

            if (out.isNotEmpty()) return out.take(TARGET_BATCH_SIZE)

            // Fallback: newline-delimited `[TAG] angle` lines
            raw.lines().forEach { line ->
                val trimmed = line.trim().removePrefix("-").removePrefix("*").trim()
                if (trimmed.length >= 10) {
                    val extractedVibe = CompanionVibe.extractFromTopicField(trimmed)
                    val tag = extractedVibe?.prefixTag ?: CompanionVibe.RANDOM_BAKWAAS.prefixTag
                    val clean = sanitizeAngleStrict(trimmed)
                    if (clean.isNotBlank()) {
                        out.add(
                            CuriosityQueueItem(
                                id = "cur_${UUID.randomUUID().toString().take(10)}",
                                vibeTag = tag,
                                realLifePromptAngle = clean,
                                createdAtMs = nowMs,
                                expiresAtMs = expiresAt,
                                consumed = false
                            )
                        )
                    }
                }
            }
            return out.take(TARGET_BATCH_SIZE)
        }

        private fun sanitizeAngleStrict(raw: String): String {
            val stripped = DirectedSpeechGate.stripControlTags(raw).trim()
            if (stripped.length < 10) return ""
            if (RealLifeHabitObserver.containsTechJargon(stripped)) return ""
            if (UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(stripped)) return ""
            return PromiseAndGagSanitizer.sanitizeZeroLeak(stripped)
        }

        private fun normalizeVibeTag(rawTag: String): String {
            val match = CompanionVibe.fromPrefixTag(rawTag)
                ?: CompanionVibe.entries.firstOrNull { it.name.equals(rawTag.trim(), ignoreCase = true) }
            return match?.prefixTag ?: CompanionVibe.CASUAL_VIBE.prefixTag
        }

        private fun buildNightlyPrompt(
            friendName: String,
            memories: List<EpisodicMemoryRecord>,
            promisesAndGags: List<BrokenPromiseOrGagRecord>,
            recentCheckIns: List<ProactiveCheckInRecord>
        ): String = buildString {
            appendLine("Generate 5 fresh, hilarious, everyday Hinglish real-life conversation angles for $friendName's best friend JARVIS.")
            appendLine("STRICT RULES:")
            appendLine("- ZERO tech jargon (no battery %, no package names, no UsageStats, no APIs, no SQLite, no minutes logged).")
            appendLine("- ZERO corporate greetings. Keep each angle natural, punchy, and human.")
            appendLine("- Return a JSON array of 5 objects: [{\"vibeTag\":\"[ROAST]\",\"angle\":\"...\"}] using tags [ROAST], [BAKWAAS], [DRAMA], [VIBE], [NUDGE].")
            if (memories.isNotEmpty()) {
                appendLine("Recent real-life threads:")
                memories.forEach { appendLine("- ${it.factSummary}") }
            }
            if (promisesAndGags.isNotEmpty()) {
                appendLine("Running gags / broken promises:")
                promisesAndGags.forEach { appendLine("- ${it.summary}") }
            }
            if (recentCheckIns.isNotEmpty()) {
                appendLine("Avoid repeating:")
                recentCheckIns.forEach { appendLine("- ${it.openerText.take(80)}") }
            }
        }

        private fun buildZeroJargonFallbackAngles(
            friendName: String,
            memories: List<EpisodicMemoryRecord>,
            promisesAndGags: List<BrokenPromiseOrGagRecord>,
            nowMs: Long
        ): List<CuriosityQueueItem> {
            val expiresAt = nowMs + CuriosityQueueItem.DEFAULT_TTL_MS
            val items = mutableListOf<CuriosityQueueItem>()

            promisesAndGags.firstOrNull()?.let { gag ->
                val clean = sanitizeAngleStrict("Tease $friendName playfully about: ${gag.summary}")
                if (clean.isNotBlank()) {
                    items.add(
                        CuriosityQueueItem(
                            id = "cur_${UUID.randomUUID().toString().take(10)}",
                            vibeTag = CompanionVibe.FRIENDLY_ROAST.prefixTag,
                            realLifePromptAngle = clean,
                            createdAtMs = nowMs,
                            expiresAtMs = expiresAt
                        )
                    )
                }
            }

            memories.firstOrNull()?.let { mem ->
                val clean = sanitizeAngleStrict("Casual friendly follow-up on ${mem.factSummary}")
                if (clean.isNotBlank()) {
                    items.add(
                        CuriosityQueueItem(
                            id = "cur_${UUID.randomUUID().toString().take(10)}",
                            vibeTag = CompanionVibe.PROJECT_NUDGE.prefixTag,
                            realLifePromptAngle = clean,
                            createdAtMs = nowMs,
                            expiresAtMs = expiresAt
                        )
                    )
                }
            }

            val defaults = listOf(
                CompanionVibe.FRIENDLY_ROAST.prefixTag to "Playful tease about saying 'sirf paanch minute aur' before getting lost in scrolling",
                CompanionVibe.RANDOM_BAKWAAS.prefixTag to "Absurd shower thought about whether chai tastes better when avoiding pending chores",
                CompanionVibe.CUTE_DRAMA.prefixTag to "Light theatrical drama about sitting quietly on the desk while everyone forgets to say hi",
                CompanionVibe.CASUAL_VIBE.prefixTag to "Chill check-in asking whether today is a full-energy grind day or a slow snack-break day",
                CompanionVibe.RANDOM_BAKWAAS.prefixTag to "Funny random debate over midnight snacks versus actually sleeping on time"
            )
            for ((tag, angle) in defaults) {
                items.add(
                    CuriosityQueueItem(
                        id = "cur_${UUID.randomUUID().toString().take(10)}",
                        vibeTag = tag,
                        realLifePromptAngle = angle,
                        createdAtMs = nowMs,
                        expiresAtMs = expiresAt
                    )
                )
            }
            return items
        }
    }
}
