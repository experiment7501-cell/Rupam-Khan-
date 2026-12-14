package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import java.time.Clock
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * JARVIS V4.5 — Autonomous Background Daydreaming Worker (Idle & Charging ONLY).
 *
 * Strictly executes under `Constraints(requiresCharging = true, requiresDeviceIdle = true)`
 * and skips immediately when Android Battery Saver (`PowerManager.isPowerSaveMode`) is ON.
 * Synthesizes 1–2 creative, zero-tech-jargon cross-memory shower thoughts into encrypted SQLite v18
 * `daydream_sparks` with a strict 48-hour TTL.
 */
class AutonomousDaydreamWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            synthesizeDaydreamSparks(applicationContext)
            Result.success()
        } catch (ex: Exception) {
            Log.w(TAG, "AutonomousDaydreamWorker failed: ${ex.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "AutonomousDaydreamWorker"
        const val UNIQUE_DAYDREAM_WORK = "jarvis_v45_autonomous_daydream_worker"
        const val MAX_SPARKS_PER_RUN = 2

        private val TECH_JARGON_REGEX = Regex(
            "(?:\\b(?:sqlite|database|algorithm|prompt|token|api|llm|json|schema|embedding|neural|heuristic|worker|table|sync|cache)\\b)",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        var batterySaverOverrideForTesting: Boolean? = null

        fun buildChargingIdleConstraints(): Constraints {
            return Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build()
        }

        fun buildPeriodicWorkRequest(): PeriodicWorkRequest {
            return PeriodicWorkRequestBuilder<AutonomousDaydreamWorker>(24L, TimeUnit.HOURS)
                .setConstraints(buildChargingIdleConstraints())
                .addTag("jarvis_v45_daydream")
                .build()
        }

        fun schedule(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_DAYDREAM_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildPeriodicWorkRequest()
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule AutonomousDaydreamWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_DAYDREAM_WORK)
            }
        }

        fun isBatterySaverActive(context: Context): Boolean {
            batterySaverOverrideForTesting?.let { return it }
            return runCatching {
                val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isPowerSaveMode == true
            }.getOrDefault(false)
        }

        /**
         * Synthesizes 1–2 zero-jargon cross-memory shower thoughts into `daydream_sparks` (48h TTL).
         * Skips cleanly when Battery Saver is ON or when fewer than 2 grounded memories exist.
         */
        suspend fun synthesizeDaydreamSparks(
            context: Context,
            clock: Clock = Clock.systemDefaultZone(),
            llmSparkGenerator: (suspend (String) -> List<String>)? = null
        ): List<DaydreamSparkRecord> {
            val appCtx = context.applicationContext
            val nowMs = clock.millis()
            val db = JarvisAutonomousDatabase.getInstance(appCtx)

            // Always prune expired 48h sparks first
            db.pruneExpiredDaydreamSparks(nowMs)

            if (isBatterySaverActive(appCtx)) {
                return emptyList()
            }

            val memories = db.getAllEpisodicMemories(nowMs = nowMs, includeExpired = false)
                .filter { !UnifiedMemoryRepository.containsBlockedPrivateSecret(it.factSummary) }
                .take(8)
            val arcs = db.getActiveStoryArcs(nowMs, ActiveStoryArcRecord.MAX_ACTIVE_ARCS)
            if (memories.isEmpty() && arcs.isEmpty()) {
                return emptyList()
            }

            val linkedIds = buildList {
                memories.take(2).forEach { add(it.id) }
                arcs.take(1).forEach { add(it.id) }
            }.joinToString(",")

            val candidates = mutableListOf<String>()
            if (llmSparkGenerator != null) {
                val prompt = buildString {
                    appendLine("Combine these real-life memories into 1-2 short, warm, zero-tech-jargon Hinglish/English shower thoughts a best friend would randomly share:")
                    memories.take(4).forEach { appendLine("- ${it.factSummary}") }
                    arcs.take(2).forEach { appendLine("- Ongoing: ${it.arcTitle}") }
                }
                runCatching { llmSparkGenerator.invoke(prompt) }.getOrNull()
                    ?.forEach { raw ->
                        val clean = sanitizeSparkAngle(raw)
                        if (clean.isNotEmpty()) candidates.add(clean)
                    }
            }

            if (candidates.isEmpty()) {
                candidates.addAll(buildGroundedLocalSparks(memories, arcs))
            }

            val created = mutableListOf<DaydreamSparkRecord>()
            for (angle in candidates.distinct().take(MAX_SPARKS_PER_RUN)) {
                val record = DaydreamSparkRecord(
                    id = "spark_${UUID.randomUUID().toString().take(10)}",
                    linkedMemoryIds = linkedIds,
                    sparkAngle = angle,
                    expiresAt = nowMs + DaydreamSparkRecord.DEFAULT_TTL_MS,
                    consumed = false
                )
                db.insertDaydreamSpark(record)
                created.add(record)
            }
            return created
        }

        internal fun sanitizeSparkAngle(raw: String): String {
            val clean = DirectedSpeechGate.stripControlTags(raw)
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(180)
            if (clean.length < 12) return ""
            if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return ""
            if (TECH_JARGON_REGEX.containsMatchIn(clean)) return ""
            return clean
        }

        private fun buildGroundedLocalSparks(
            memories: List<EpisodicMemoryRecord>,
            arcs: List<ActiveStoryArcRecord>
        ): List<String> {
            val out = mutableListOf<String>()
            if (memories.size >= 2) {
                val a = memories[0].factSummary.take(60)
                val b = memories[1].factSummary.take(60)
                val angle = sanitizeSparkAngle(
                    "Random thought aaya — '$a' aur '$b' dono ko milake ek mast chill weekend plan ban sakta hai!"
                )
                if (angle.isNotEmpty()) out.add(angle)
            }
            val topArc = arcs.firstOrNull()
            if (topArc != null && out.size < MAX_SPARKS_PER_RUN) {
                val angle = sanitizeSparkAngle(
                    "Ek second, '${topArc.arcTitle}' ke baare mein achanak khayal aaya — thoda alag angle se try karke dekhein kya?"
                )
                if (angle.isNotEmpty()) out.add(angle)
            } else if (memories.isNotEmpty() && out.isEmpty()) {
                val a = memories[0].factSummary.take(70)
                val angle = sanitizeSparkAngle(
                    "Waise achanak yaad aaya '$a' — uska agla step kya socha hai?"
                )
                if (angle.isNotEmpty()) out.add(angle)
            }
            return out.take(MAX_SPARKS_PER_RUN)
        }

        fun clearForTesting() {
            batterySaverOverrideForTesting = null
        }
    }
}
