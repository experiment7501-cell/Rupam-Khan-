package com.jarvis.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.AwayAutoReplyDelta
import com.jarvis.assistant.data.AwayAutoReplyDetail
import com.jarvis.assistant.data.DailyLiveMemoryManager
import com.jarvis.assistant.data.EntryTrigger
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.LiveHubMode
import com.jarvis.assistant.data.ReturnContextPayload
import com.jarvis.assistant.data.TimeOfDayBucket
import java.util.Calendar
import java.util.Locale

/**
 * Local-only (< 200ms) Situational Awareness & Smart "Welcome Back Sir" Protocol builder.
 * Collects clamped away duration, time-of-day bucket, previous vs active mode, unexpected
 * crash recovery state, Auto-Reply away delta (`auto_sent` + `queued_draft`), battery level,
 * connectivity, and active language continuity without touching the network.
 */
object ReturnContextBuilder {

    private const val FIVE_MINUTES_MS = 5L * 60L * 1000L
    private const val TWO_HOURS_MS = 2L * 60L * 60L * 1000L

    fun build(
        appContext: Context,
        vault: JarvisVaultDatabase,
        autonomousDb: JarvisAutonomousDatabase? = null,
        activeMode: LiveHubMode,
        fallbackLanguage: AssistantLanguage,
        addressedUser: String = "Rupam sir",
        nowMs: Long = System.currentTimeMillis(),
        dayKey: String = JarvisVaultDatabase.formatDayKey(nowMs),
        isReconnectRecovery: Boolean = false,
        isOnline: Boolean = true,
        batteryProvider: (() -> Pair<Int?, Boolean?>)? = null,
        autoReplyHistoryOverride: List<IncomingChatNotification>? = null
    ): ReturnContextPayload {
        val todayHub = vault.getDailyLiveHub(dayKey)
        val todaySegments = vault.getSegmentsForDay(dayKey)
        val lastEndedSegment = vault.getLastEndedSegment(dayKey = null)
        val latestAnyHub = todayHub ?: vault.getLatestDailyLiveHub(excludeDayKey = dayKey)

        val entryTrigger = when {
            isReconnectRecovery -> EntryTrigger.NETWORK_AUTO_RECOVERY
            todayHub == null || todaySegments.isEmpty() -> EntryTrigger.FIRST_OF_DAY
            else -> EntryTrigger.USER_REENTRY
        }

        val previousActiveTs = when {
            lastEndedSegment != null -> lastEndedSegment.endedAtMs ?: lastEndedSegment.lastHeartbeatAtMs
            todayHub != null -> todayHub.lastActiveAtMs
            latestAnyHub != null -> latestAnyHub.lastActiveAtMs
            else -> 0L
        }
        val awayDurationMs = if (previousActiveTs > 0L) {
            (nowMs - previousActiveTs).coerceAtLeast(0L)
        } else {
            0L
        }

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val timeOfDay = TimeOfDayBucket.fromHourOfDay(cal.get(Calendar.HOUR_OF_DAY))

        val previousMode = lastEndedSegment?.mode ?: latestAnyHub?.activeModesUsed?.lastOrNull()
        val prevClosingReason = lastEndedSegment?.closingReason.orEmpty()
        val wasUnexpectedExit = prevClosingReason.equals("UNEXPECTED_EXIT", ignoreCase = true)

        // Language continuity: mirror today's last_spoken_language, or fallback on a fresh day
        val resolvedLanguage = todayHub?.lastSpokenLanguage
            ?.takeIf { it.isNotBlank() }
            ?.let { AssistantLanguage.fromWire(it) }
            ?: fallbackLanguage

        // Missed Auto-Reply delta beyond barge-in-safe watermark (both auto_sent + queued_draft)
        val watermarkTs = todayHub?.lastBriefedAutoReplyTs ?: 0L
        val rawHistory = autoReplyHistoryOverride
            ?: runCatching { autonomousDb?.getRecentAutoReplyHistory(limit = 60) }.getOrNull()
            ?: emptyList()
        val missedItems = rawHistory
            .filter { item ->
                item.timestampMs > watermarkTs &&
                    item.status in setOf("auto_sent", "approved_sent", "queued_draft")
            }
            .sortedByDescending { it.timestampMs }

        val autoSentCount = missedItems.count { it.status == "auto_sent" || it.status == "approved_sent" }
        val pendingDraftCount = missedItems.count { it.status == "queued_draft" }
        val latestAutoReplyTs = missedItems.maxOfOrNull { it.timestampMs } ?: 0L
        val highlights = missedItems.take(4).map { item ->
            AwayAutoReplyDetail(
                senderName = DailyLiveMemoryManager.sanitizeForPrompt(item.senderName.ifBlank { "Someone" }, 48),
                appLabel = DailyLiveMemoryManager.sanitizeForPrompt(item.appLabel.ifBlank { "Messages" }, 28),
                status = item.status,
                messageText = DailyLiveMemoryManager.sanitizeForPrompt(item.messageText, 90),
                replyText = DailyLiveMemoryManager.sanitizeForPrompt(item.generatedReply, 90),
                timestampMs = item.timestampMs
            )
        }
        val autoReplyDelta = AwayAutoReplyDelta(
            autoSentCount = autoSentCount,
            pendingDraftCount = pendingDraftCount,
            latestItemTs = latestAutoReplyTs,
            highlights = highlights
        )

        val (batteryPercent, isCharging) = batteryProvider?.invoke() ?: readBatterySnapshot(appContext)
        val isLowBatteryWarning = batteryPercent != null && batteryPercent in 1..15 && isCharging == false

        val dayState = vault.getDailyMemoryState(dayKey)
        val openLoops = dayState?.openLoops.orEmpty()
        val visualNotes = dayState?.visualNotes.orEmpty()
        val lastClosingContext = dayState?.lastClosingContext.orEmpty()

        val shouldGreet = entryTrigger != EntryTrigger.NETWORK_AUTO_RECOVERY
        val cleanAddressedUser = DailyLiveMemoryManager.sanitizeForPrompt(addressedUser, 48)
            .ifBlank { "Rupam sir" }

        val instruction = if (!shouldGreet) {
            "[NETWORK_AUTO_RECOVERY | silent_resume=true] Reconnected seamlessly mid-session for $cleanAddressedUser (he/him). Do NOT re-greet or say welcome back; continue naturally from the active thread."
        } else {
            buildSessionResumedInstruction(
                addressedUser = cleanAddressedUser,
                entryTrigger = entryTrigger,
                awayDurationMs = awayDurationMs,
                timeOfDay = timeOfDay,
                previousMode = previousMode,
                activeMode = activeMode,
                wasUnexpectedExit = wasUnexpectedExit,
                batteryPercent = batteryPercent,
                isLowBatteryWarning = isLowBatteryWarning,
                isOnline = isOnline,
                resolvedLanguage = resolvedLanguage,
                autoReplyDelta = autoReplyDelta,
                openLoops = openLoops,
                visualNotes = visualNotes,
                lastClosingContext = lastClosingContext
            )
        }

        return ReturnContextPayload(
            dayKey = dayKey,
            entryTrigger = entryTrigger,
            awayDurationMs = awayDurationMs,
            timeOfDay = timeOfDay,
            previousMode = previousMode,
            activeMode = activeMode,
            previousClosingReason = prevClosingReason,
            wasUnexpectedExit = wasUnexpectedExit,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            isLowBatteryWarning = isLowBatteryWarning,
            isOnline = isOnline,
            resolvedLanguage = resolvedLanguage,
            autoReplyDelta = autoReplyDelta,
            openLoops = openLoops,
            visualNotes = visualNotes,
            lastClosingContext = lastClosingContext,
            shouldTriggerGreeting = shouldGreet,
            sessionResumedInstruction = instruction
        )
    }

    fun formatCompactAwayDeltaSummary(payload: ReturnContextPayload): String {
        val parts = mutableListOf<String>()
        if (payload.awayDurationMs > 0L) {
            parts.add("Away ${formatDurationLabel(payload.awayDurationMs)}")
        }
        if (payload.wasUnexpectedExit) {
            parts.add("Previous session ended unexpectedly")
        }
        if (payload.autoReplyDelta.totalCount > 0) {
            parts.add(
                "Auto-Reply: ${payload.autoReplyDelta.autoSentCount} sent, ${payload.autoReplyDelta.pendingDraftCount} draft(s) pending"
            )
        }
        if (payload.isLowBatteryWarning && payload.batteryPercent != null) {
            parts.add("Battery low (${payload.batteryPercent}%)")
        }
        return parts.joinToString(" · ")
    }

    fun buildOfflineLocalizedGreeting(
        payload: ReturnContextPayload,
        addressedUser: String = "Rupam sir"
    ): String {
        val sirName = DailyLiveMemoryManager.sanitizeForPrompt(addressedUser, 40).ifBlank { "Rupam sir" }
        val lang = payload.resolvedLanguage
        val awayUpdates = payload.autoReplyDelta.totalCount
        val loopHint = payload.openLoops.lastOrNull()?.let { DailyLiveMemoryManager.sanitizeForPrompt(it, 80) }

        return when (lang) {
            AssistantLanguage.HINGLISH -> buildString {
                val greet = when {
                    payload.entryTrigger == EntryTrigger.FIRST_OF_DAY -> when (payload.timeOfDay) {
                        TimeOfDayBucket.MORNING -> "Good morning $sirName!"
                        TimeOfDayBucket.AFTERNOON -> "Good afternoon $sirName!"
                        TimeOfDayBucket.EVENING -> "Good evening $sirName!"
                        TimeOfDayBucket.LATE_NIGHT -> "Hello $sirName, late night kaam chal raha hai!"
                    }
                    payload.wasUnexpectedExit -> "Sorry $sirName, pichla session achanak band ho gaya tha."
                    else -> "Welcome back $sirName!"
                }
                append(greet)
                append(" Abhi internet offline hai, par offline commands ready hain.")
                if (awayUpdates > 0) {
                    append(" Aapke away time mein ${payload.autoReplyDelta.autoSentCount} auto-reply aur ${payload.autoReplyDelta.pendingDraftCount} draft aaye hain.")
                } else if (!loopHint.isNullOrBlank()) {
                    append(" Pichla topic tha: $loopHint.")
                }
                if (payload.isLowBatteryWarning && payload.batteryPercent != null) {
                    append(" Battery ${payload.batteryPercent}% par hai, charger laga lijiye.")
                }
            }

            AssistantLanguage.BENGLISH -> buildString {
                val greet = when {
                    payload.entryTrigger == EntryTrigger.FIRST_OF_DAY -> when (payload.timeOfDay) {
                        TimeOfDayBucket.MORNING -> "Good morning $sirName!"
                        TimeOfDayBucket.AFTERNOON -> "Good afternoon $sirName!"
                        TimeOfDayBucket.EVENING -> "Good evening $sirName!"
                        TimeOfDayBucket.LATE_NIGHT -> "Hello $sirName, onek raat hoyeche!"
                    }
                    payload.wasUnexpectedExit -> "Sorry $sirName, aager session-ta hotath bondho hoye gechilo."
                    else -> "Welcome back $sirName!"
                }
                append(greet)
                append(" Ekhon internet offline, kintu offline command-gulo ready ache.")
                if (awayUpdates > 0) {
                    append(" Aapni away thakay ${payload.autoReplyDelta.autoSentCount}-ti auto-reply ar ${payload.autoReplyDelta.pendingDraftCount}-ti pending draft esche.")
                } else if (!loopHint.isNullOrBlank()) {
                    append(" Aager topic chilo: $loopHint.")
                }
                if (payload.isLowBatteryWarning && payload.batteryPercent != null) {
                    append(" Battery ${payload.batteryPercent}%-e ache, charger lagaben.")
                }
            }

            AssistantLanguage.ENGLISH -> buildString {
                val greet = when {
                    payload.entryTrigger == EntryTrigger.FIRST_OF_DAY -> when (payload.timeOfDay) {
                        TimeOfDayBucket.MORNING -> "Good morning, $sirName!"
                        TimeOfDayBucket.AFTERNOON -> "Good afternoon, $sirName!"
                        TimeOfDayBucket.EVENING -> "Good evening, $sirName!"
                        TimeOfDayBucket.LATE_NIGHT -> "Good evening, $sirName!"
                    }
                    payload.wasUnexpectedExit -> "Welcome back, $sirName—sorry the previous session dropped unexpectedly."
                    else -> "Welcome back, $sirName!"
                }
                append(greet)
                append(" Internet is currently offline, so local voice controls are ready.")
                if (awayUpdates > 0) {
                    append(" While you were away, there were ${payload.autoReplyDelta.autoSentCount} auto-replies and ${payload.autoReplyDelta.pendingDraftCount} pending drafts.")
                } else if (!loopHint.isNullOrBlank()) {
                    append(" Last open item: $loopHint.")
                }
                if (payload.isLowBatteryWarning && payload.batteryPercent != null) {
                    append(" Your battery is at ${payload.batteryPercent}%, so please plug in soon.")
                }
            }
        }
    }

    private fun buildSessionResumedInstruction(
        addressedUser: String,
        entryTrigger: EntryTrigger,
        awayDurationMs: Long,
        timeOfDay: TimeOfDayBucket,
        previousMode: LiveHubMode?,
        activeMode: LiveHubMode,
        wasUnexpectedExit: Boolean,
        batteryPercent: Int?,
        isLowBatteryWarning: Boolean,
        isOnline: Boolean,
        resolvedLanguage: AssistantLanguage,
        autoReplyDelta: AwayAutoReplyDelta,
        openLoops: List<String>,
        visualNotes: List<String>,
        lastClosingContext: String
    ): String {
        val gapPolicy = when {
            entryTrigger == EntryTrigger.FIRST_OF_DAY ->
                "FIRST_OF_DAY (${timeOfDay.label}): Deliver a warm, crisp first-of-day greeting to $addressedUser matching ${timeOfDay.label}, briefly acknowledge any carried-over open loops if present."
            awayDurationMs < FIVE_MINUTES_MS ->
                "SHORT_GAP (< 5 min, ${formatDurationLabel(awayDurationMs)}): Keep it super brief and seamless—pick right back up without lengthy recap."
            awayDurationMs <= TWO_HOURS_MS ->
                "MEDIUM_GAP (5m..2h, ${formatDurationLabel(awayDurationMs)}): Warmly welcome $addressedUser back, give a 1-sentence recap of where you paused, plus away updates."
            else ->
                "LONG_GAP (> 2h, ${formatDurationLabel(awayDurationMs)}): Warm ${timeOfDay.label.lowercase(Locale.ROOT)} welcome back to $addressedUser with a concise highlight of pending open loops and missed messages."
        }

        val visualHint = if (activeMode != LiveHubMode.VOICE || (previousMode != null && previousMode != LiveHubMode.VOICE)) {
            "Mode Context: Transitioning ${previousMode?.wireValue ?: "NONE"} -> ${activeMode.wireValue}." +
                if (visualNotes.isNotEmpty()) " Recent visual note: ${visualNotes.last()}." else ""
        } else {
            "Mode Context: VOICE."
        }

        val crashHint = if (wasUnexpectedExit) {
            "Recovery Note: Previous session ended unexpectedly (UNEXPECTED_EXIT); briefly apologize for the drop and pick up naturally."
        } else ""

        val batteryHint = if (isLowBatteryWarning && batteryPercent != null) {
            "Battery Note: Device battery is low at $batteryPercent% (not charging); briefly remind $addressedUser to plug in."
        } else ""

        val autoReplyHint = if (autoReplyDelta.totalCount > 0) {
            val detailSummary = autoReplyDelta.highlights.joinToString("; ") { h ->
                val kind = if (h.status == "queued_draft") "pending draft" else "auto-replied"
                "${h.senderName} (${h.appLabel}, $kind: \"${h.messageText.take(45)}\")"
            }
            "Away Auto-Reply Updates: ${autoReplyDelta.autoSentCount} auto-sent, ${autoReplyDelta.pendingDraftCount} pending draft(s). Highlights: $detailSummary. Summarize concisely in 1 sentence and offer to read or send pending drafts."
        } else {
            "Away Auto-Reply Updates: None."
        }

        val openLoopHint = if (openLoops.isNotEmpty()) {
            "Open Loops: ${openLoops.take(3).joinToString("; ")}"
        } else if (lastClosingContext.isNotBlank()) {
            "Last Closing Note: $lastClosingContext"
        } else ""

        return buildString {
            append("[SESSION_RESUMED | persona=$addressedUser | pronouns=he/him NEVER they/them | language=${resolvedLanguage.displayLabel} (${resolvedLanguage.wireValue}) | online=$isOnline]\n")
            append("- Address user strictly as \"$addressedUser\" (always he/him, NEVER they/them).\n")
            append("- Deliver ONE natural welcome greeting (1-3 crisp spoken sentences max), in ${resolvedLanguage.displayLabel}.\n")
            append("- $gapPolicy\n")
            append("- $visualHint\n")
            if (crashHint.isNotEmpty()) append("- $crashHint\n")
            if (autoReplyHint.isNotEmpty()) append("- $autoReplyHint\n")
            if (openLoopHint.isNotEmpty()) append("- $openLoopHint\n")
            if (batteryHint.isNotEmpty()) append("- $batteryHint\n")
            append("- Stop speaking immediately if $addressedUser interrupts (barge-in).")
        }.trim()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun readBatterySnapshot(context: Context): Pair<Int?, Boolean?> {
        return runCatching {
            val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            } else {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            }
            val charging = if (status != -1) {
                status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            } else null
            pct to charging
        }.getOrDefault(null to null)
    }

    fun formatDurationLabel(durationMs: Long): String {
        val safeSec = (durationMs.coerceAtLeast(0L) / 1000L)
        return when {
            safeSec < 60L -> "${safeSec}s"
            safeSec < 3600L -> "${safeSec / 60L}m"
            else -> {
                val hrs = safeSec / 3600L
                val mins = (safeSec % 3600L) / 60L
                if (mins > 0L) "${hrs}h ${mins}m" else "${hrs}h"
            }
        }
    }
}
