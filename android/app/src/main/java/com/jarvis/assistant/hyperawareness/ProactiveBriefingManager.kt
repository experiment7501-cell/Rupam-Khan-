package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.AutoReplyBriefingCoordinator
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.CommitmentReminderStatus
import com.jarvis.assistant.autoreply.CommitmentTimingType
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.time.Clock
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class BriefingBulletCategory(val label: String) {
    AUTO_REPLIED("Auto-Replied"),
    PENDING_DRAFTS("Drafts"),
    FOLLOW_UPS("Follow-Ups"),
    MEMORY_SPARK("Memory")
}

data class BriefingDigestBullet(
    val category: BriefingBulletCategory,
    val headline: String,
    val detail: String
)

data class ProactiveBriefingDigest(
    val id: String,
    val triggerLabel: String,
    val bullets: List<BriefingDigestBullet>,
    val spokenScript: String,
    val unbriefedActivityIds: List<String>,
    val autoSentCount: Int,
    val draftPendingCount: Int,
    val activeFollowUpCount: Int,
    val overdueFollowUpCount: Int,
    val createdAtMs: Long,
    val isSimulated: Boolean = false
)

/**
 * Proactive Catch-Up Briefing Engine (Part E + Confirmed Decision 3).
 *
 * Synthesizes a crisp 3–4 bullet verbal summary + interactive Clay Briefing Digest Card when
 * returning from `Busy / Driving / Gaming / Sleeping -> Available` or on verbal request
 * (`"Jarvis update de"`, `"kya miss hua"`, `"what did I miss?"`).
 *
 * Merges seamlessly with `JarvisGlobalArbitrator` (marks 20-min de-dup window so Companion Brain
 * never double-pings the user right after a briefing) and never interrupts `SILENT_HOLD`,
 * `AMBIENT_HUMAN_CONVERSATION_GUARD`, or active calls.
 */
object ProactiveBriefingManager {

    private val BRIEFING_QUERY_REGEX = Regex(
        "(?:\\b(?:update\\s+de|kya\\s+miss\\s+hua|kya\\s+hua\\s+tha|what\\s+did\\s+i\\s+miss|catch\\s+me\\s+up|briefing\\s+de|ki\\s+miss\\s+holo|update\\s+dao|miss\\s+ki\\s+korlam)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val AWAY_STATES = setOf(
        AvailabilityStatus.BUSY,
        AvailabilityStatus.DRIVING,
        AvailabilityStatus.GAMING,
        AvailabilityStatus.SLEEPING
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val _activeBriefingDigest = MutableStateFlow<ProactiveBriefingDigest?>(null)
    val activeBriefingDigest: StateFlow<ProactiveBriefingDigest?> = _activeBriefingDigest.asStateFlow()

    @Volatile
    private var lastObservedStatus: AvailabilityStatus? = null

    fun isBriefingQueryIntent(transcript: String): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        return BRIEFING_QUERY_REGEX.containsMatchIn(clean)
    }

    /**
     * Observes user availability transitions and builds a crisp Proactive Briefing when returning
     * from `Busy / Driving / Gaming / Sleeping -> Available`.
     */
    fun onAvailabilityTransition(
        context: Context,
        previousStatus: AvailabilityStatus?,
        newStatus: AvailabilityStatus,
        nowMs: Long = nowMs()
    ): ProactiveBriefingDigest? {
        val prior = previousStatus ?: lastObservedStatus
        lastObservedStatus = newStatus
        if (prior == null || prior !in AWAY_STATES || newStatus != AvailabilityStatus.AVAILABLE) {
            return null
        }

        val triggerLabel = when (prior) {
            AvailabilityStatus.GAMING -> "Back from Gaming"
            AvailabilityStatus.DRIVING -> "Back from Driving"
            AvailabilityStatus.SLEEPING -> "Morning Catch-Up"
            AvailabilityStatus.BUSY -> "Back from Busy"
            else -> "Catch-Up Briefing"
        }

        return buildAndPublishBriefing(
            context = context,
            triggerLabel = triggerLabel,
            nowMs = nowMs,
            allowEvenIfArbitratorBusy = false
        )
    }

    /**
     * Builds and publishes a crisp 3–4 bullet verbal + Clay card digest combining:
     * 1) Auto-Replied Messages (Phase 3),
     * 2) Pending Approval Drafts,
     * 3) Upcoming Timed / Stale Overdue / Untimed Pending Follow-Ups (Phase 3 Decision 5),
     * 4) Top Grounded Memory Spark (Unified Memory Bank respecting 12h cooldown).
     */
    fun buildAndPublishBriefing(
        context: Context,
        triggerLabel: String = "Catch-Up Briefing",
        nowMs: Long = nowMs(),
        allowEvenIfArbitratorBusy: Boolean = false
    ): ProactiveBriefingDigest? {
        val appCtx = context.applicationContext
        val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
        if (!cfg.proactiveTalkBriefingEnabled && !allowEvenIfArbitratorBusy) {
            return null
        }

        if (!allowEvenIfArbitratorBusy) {
            val arb = JarvisGlobalArbitrator.requestExecutionSync(
                tier = ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING,
                ownerTag = "proactive_briefing",
                detail = triggerLabel
            )
            if (!arb.granted) {
                return null
            }
        }

        return try {
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            val unbriefed = AutoReplyBriefingCoordinator.refreshUnbriefedSummary(appCtx)
            val followUps = db.getPendingFollowUps(includeResolved = false, limit = 15)
            val memoryRepo = UnifiedMemoryRepository.getInstance(appCtx)
            val topMemory = memoryRepo.getEligibleGroundedMemoriesForProactive(nowMs = nowMs, limit = 1).firstOrNull()

            val digest = synthesizeDigest(
                userTitle = cfg.formattedUserTitle,
                triggerLabel = triggerLabel,
                autoSentCount = unbriefed.autoSentCount,
                draftPendingCount = unbriefed.draftPendingCount,
                sendersByApp = unbriefed.sendersByApp,
                unbriefedIds = unbriefed.items.map { it.id },
                followUps = followUps,
                memorySpark = topMemory,
                nowMs = nowMs
            ) ?: return null

            _activeBriefingDigest.value = digest
            // Suppress Companion P6 for 20 mins so user is NEVER double-pinged
            JarvisGlobalArbitrator.markProactiveBriefingDelivered(nowMs)
            digest
        } finally {
            if (!allowEvenIfArbitratorBusy) {
                JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING, "proactive_briefing")
            }
        }
    }

    /**
     * Pure deterministic digest synthesizer (also usable in isolated Dry-Run Simulator & unit tests).
     */
    fun synthesizeDigest(
        userTitle: String,
        triggerLabel: String,
        autoSentCount: Int,
        draftPendingCount: Int,
        sendersByApp: Map<String, List<String>>,
        unbriefedIds: List<String>,
        followUps: List<com.jarvis.assistant.autoreply.PendingFollowUp>,
        memorySpark: UnifiedMemoryEntry?,
        nowMs: Long,
        isSimulated: Boolean = false
    ): ProactiveBriefingDigest? {
        val cleanTitle = userTitle.trim().ifEmpty { "Dost" }
        val bullets = mutableListOf<BriefingDigestBullet>()

        val overdueCount = followUps.count { it.reminderStatus == CommitmentReminderStatus.OVERDUE }
        val timedUpcomingCount = followUps.count {
            it.timingType == CommitmentTimingType.TIMED && it.reminderStatus != CommitmentReminderStatus.OVERDUE
        }
        val untimedCount = followUps.count { it.timingType == CommitmentTimingType.UNTIMED }

        if (autoSentCount > 0) {
            val senderList = sendersByApp.values.flatten().distinct().take(3)
            val senderText = if (senderList.isEmpty()) {
                "across your messaging apps"
            } else {
                "including ${senderList.joinToString(", ")}"
            }
            bullets.add(
                BriefingDigestBullet(
                    category = BriefingBulletCategory.AUTO_REPLIED,
                    headline = "$autoSentCount auto-replied message${if (autoSentCount == 1) "" else "s"}",
                    detail = "Handled quietly while away ($senderText)."
                )
            )
        }

        if (draftPendingCount > 0) {
            bullets.add(
                BriefingDigestBullet(
                    category = BriefingBulletCategory.PENDING_DRAFTS,
                    headline = "$draftPendingCount reply draft${if (draftPendingCount == 1) "" else "s"} awaiting approval",
                    detail = "Open Msgs tab to review, edit, or send."
                )
            )
        }

        if (followUps.isNotEmpty()) {
            val parts = mutableListOf<String>()
            if (overdueCount > 0) parts.add("$overdueCount overdue")
            if (timedUpcomingCount > 0) parts.add("$timedUpcomingCount timed")
            if (untimedCount > 0) parts.add("$untimedCount soft follow-up${if (untimedCount == 1) "" else "s"}")
            val topItem = followUps.first()
            val timeHint = topItem.triggerAtMillis?.let { ts ->
                " · ${SimpleDateFormat("h:mm a", Locale.US).format(Date(ts))}"
            }.orEmpty()
            bullets.add(
                BriefingDigestBullet(
                    category = BriefingBulletCategory.FOLLOW_UPS,
                    headline = "${followUps.size} pending follow-up${if (followUps.size == 1) "" else "s"} (${parts.joinToString(", ")})",
                    detail = "${topItem.senderName}: ${topItem.summary.take(72)}$timeHint"
                )
            )
        }

        if (memorySpark != null && bullets.size < 4) {
            bullets.add(
                BriefingDigestBullet(
                    category = BriefingBulletCategory.MEMORY_SPARK,
                    headline = "Memory spark · ${memorySpark.sourceBadge}",
                    detail = memorySpark.fact.take(86)
                )
            )
        }

        if (bullets.isEmpty()) return null

        val cappedBullets = bullets.take(4)
        val spokenParts = cappedBullets.mapIndexed { idx, b ->
            when (idx) {
                0 -> b.headline
                else -> b.headline
            }
        }
        val spokenScript = buildString {
            append("Welcome back, $cleanTitle. Quick catch-up: ")
            append(spokenParts.joinToString("; "))
            append(". Tap Open Msgs if you want the full details.")
        }

        return ProactiveBriefingDigest(
            id = "brief_${UUID.randomUUID().toString().take(8)}",
            triggerLabel = triggerLabel,
            bullets = cappedBullets,
            spokenScript = spokenScript,
            unbriefedActivityIds = unbriefedIds,
            autoSentCount = autoSentCount,
            draftPendingCount = draftPendingCount,
            activeFollowUpCount = followUps.size,
            overdueFollowUpCount = overdueCount,
            createdAtMs = nowMs,
            isSimulated = isSimulated
        )
    }

    fun markBriefed(context: Context) {
        val current = _activeBriefingDigest.value
        if (current != null && !current.isSimulated && current.unbriefedActivityIds.isNotEmpty()) {
            AutoReplyBriefingCoordinator.markBatchBriefedByVoiceOrChat(context, current.unbriefedActivityIds)
        }
        _activeBriefingDigest.value = null
    }

    fun dismissDigest() {
        _activeBriefingDigest.value = null
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        lastObservedStatus = null
        _activeBriefingDigest.value = null
    }
}
