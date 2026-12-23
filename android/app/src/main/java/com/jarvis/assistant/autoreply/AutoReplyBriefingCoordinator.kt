package com.jarvis.assistant.autoreply

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.AssistantLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BriefingInjectionPayload(
    val itemIds: List<String>,
    val summary: UnbriefedActivitySummary,
    val systemContextBlock: String,
    val liveConnectKickoffPrompt: String
)

/**
 * Coordinates transparent Auto-Reply activity tracking, silent grouped post-reply Android
 * notifications, proactive conversational briefing injection (Live Voice, Live Vision & Text Chat),
 * and on-demand activity report tool execution.
 */
object AutoReplyBriefingCoordinator {

    const val ACTIVITY_SUMMARY_CHANNEL_ID = "jarvis_autoreply_activity_summary"
    const val ACTIVITY_SUMMARY_NOTIFICATION_ID = 42_900
    const val EXTRA_OPEN_AUTOREPLY_MSGS = "extra_open_autoreply_msgs"

    private const val MARK_SEEN_REQUEST_CODE = 42_901
    private const val OPEN_MSGS_REQUEST_CODE = 42_902

    private val _unbriefedSummaryFlow = MutableStateFlow(UnbriefedActivitySummary())
    val unbriefedSummaryFlow: StateFlow<UnbriefedActivitySummary> = _unbriefedSummaryFlow.asStateFlow()

    @JvmStatic
    fun refreshUnbriefedSummary(context: Context): UnbriefedActivitySummary {
        val appCtx = context.applicationContext
        val summary = runCatching {
            JarvisAutonomousDatabase.getInstance(appCtx).getUnbriefedActivity(limit = 15)
        }.getOrDefault(UnbriefedActivitySummary())
        _unbriefedSummaryFlow.value = summary
        return summary
    }

    /**
     * Records a confirmed autonomous reply (RemoteInput / Accessibility send succeeded)
     * and posts/updates the single silent grouped post-reply summary notification.
     * NEVER call this for failed sends.
     */
    @JvmStatic
    fun recordConfirmedAutoSent(
        context: Context,
        id: String,
        appPackage: String,
        appLabel: String,
        senderName: String,
        threadKey: String,
        incomingSnippet: String,
        sentReplyText: String,
        timestampMs: Long = System.currentTimeMillis()
    ): AutoReplyActivityRecord {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val record = db.recordAutoReplyOutcome(
            id = id,
            appPackage = appPackage,
            appLabel = appLabel,
            senderName = senderName,
            threadKey = threadKey,
            incomingSnippet = incomingSnippet,
            sentReplyText = sentReplyText,
            actionType = AutoReplyActivityActionType.AUTO_SENT,
            timestampMs = timestampMs
        )
        val summary = refreshUnbriefedSummary(appCtx)
        syncGroupedPostReplyNotification(appCtx, summary)
        return record
    }

    /**
     * Records a persisted DRAFT_ONLY outcome waiting for user approval.
     */
    @JvmStatic
    fun recordPersistedDraftPending(
        context: Context,
        id: String,
        appPackage: String,
        appLabel: String,
        senderName: String,
        threadKey: String,
        incomingSnippet: String,
        proposedReplyText: String,
        timestampMs: Long = System.currentTimeMillis()
    ): AutoReplyActivityRecord {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val record = db.recordAutoReplyOutcome(
            id = id,
            appPackage = appPackage,
            appLabel = appLabel,
            senderName = senderName,
            threadKey = threadKey,
            incomingSnippet = incomingSnippet,
            sentReplyText = proposedReplyText,
            actionType = AutoReplyActivityActionType.DRAFT_PENDING,
            timestampMs = timestampMs
        )
        refreshUnbriefedSummary(appCtx)
        return record
    }

    /**
     * Synchronizes briefing state when a queued draft is manually approved/sent or dismissed.
     */
    @JvmStatic
    fun onDraftApprovedOrDismissed(
        context: Context,
        idOrThreadKey: String,
        approvedReply: String? = null
    ) {
        val appCtx = context.applicationContext
        runCatching {
            JarvisAutonomousDatabase.getInstance(appCtx)
                .resolvePendingDraftOutcome(idOrThreadKey = idOrThreadKey, approvedReply = approvedReply)
        }
        val summary = refreshUnbriefedSummary(appCtx)
        syncGroupedPostReplyNotification(appCtx, summary)
    }

    /**
     * Called when the user taps "Mark Seen" on the summary notification OR opens the
     * Autonomous Communication -> Msgs log in the app.
     * Marks all unbriefed items BOTH seen in UI and briefed for voice so JARVIS skips repeating them.
     */
    @JvmStatic
    fun markSeenFromNotificationOrUi(context: Context): Int {
        val appCtx = context.applicationContext
        val updated = runCatching {
            JarvisAutonomousDatabase.getInstance(appCtx).markAllSeenAndBriefed()
        }.getOrDefault(0)
        cancelSummaryNotification(appCtx)
        refreshUnbriefedSummary(appCtx)
        return updated
    }

    /**
     * Marks the exact batch of items delivered in a Live Voice / Live Vision / Chat turn
     * as briefed (`is_briefed_voice = 1`) so JARVIS never repeats the same briefing twice.
     */
    @JvmStatic
    fun markBatchBriefedByVoiceOrChat(context: Context, ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        val appCtx = context.applicationContext
        val updated = runCatching {
            JarvisAutonomousDatabase.getInstance(appCtx).markItemsBriefed(ids, markSeenUi = false)
        }.getOrDefault(0)
        val summary = refreshUnbriefedSummary(appCtx)
        syncGroupedPostReplyNotification(appCtx, summary)
        return updated
    }

    @JvmStatic
    fun onHistoryCleared(context: Context) {
        val appCtx = context.applicationContext
        cancelSummaryNotification(appCtx)
        _unbriefedSummaryFlow.value = UnbriefedActivitySummary()
    }

    @JvmStatic
    fun cancelSummaryNotification(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(ACTIVITY_SUMMARY_NOTIFICATION_ID)
        }
    }

    @JvmStatic
    fun syncGroupedPostReplyNotification(
        context: Context,
        preloadedSummary: UnbriefedActivitySummary? = null
    ) {
        val appCtx = context.applicationContext
        val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
        if (!cfg.postReplyNotificationEnabled) {
            cancelSummaryNotification(appCtx)
            return
        }
        val summary = preloadedSummary ?: refreshUnbriefedSummary(appCtx)
        val autoSentItems = summary.items.filter { it.actionType == AutoReplyActivityActionType.AUTO_SENT }
        if (autoSentItems.isEmpty()) {
            cancelSummaryNotification(appCtx)
            return
        }

        runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureSummaryChannel(nm)

            val openIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_AUTOREPLY_MSGS, true)
            }
            val openPi = PendingIntent.getActivity(
                appCtx,
                OPEN_MSGS_REQUEST_CODE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val markSeenIntent = Intent(appCtx, JarvisInternalActionReceiver::class.java).apply {
                action = JarvisWatchdogReceiver.ACTION_MARK_AUTOREPLY_BRIEFING_SEEN
            }
            val markSeenPi = PendingIntent.getBroadcast(
                appCtx,
                MARK_SEEN_REQUEST_CODE,
                markSeenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val hideText = cfg.hideReplyTextOnLockscreen
            val totalAutoSent = summary.autoSentCount.coerceAtLeast(autoSentItems.size)
            val title: String
            val contentText: String
            val publicText: String

            val builder = NotificationCompat.Builder(appCtx, ACTIVITY_SUMMARY_CHANNEL_ID)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_menu_view, "Mark Seen", markSeenPi)

            if (totalAutoSent == 1) {
                val item = autoSentItems.first()
                title = "JARVIS replied on ${item.appLabel}"
                val maskedLine = "Replied to ${item.senderName} on ${item.appLabel} · Tap to view"
                val clearSnippet = item.sentReplyText.trim().take(120)
                contentText = if (hideText || clearSnippet.isEmpty()) {
                    maskedLine
                } else {
                    "To ${item.senderName}: \"$clearSnippet\""
                }
                publicText = maskedLine
                builder
                    .setContentTitle(title)
                    .setContentText(contentText)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            } else {
                title = "JARVIS handled $totalAutoSent messages"
                val distinctApps = autoSentItems.map { it.appLabel }.distinct().take(3).joinToString(", ")
                publicText = "Handled $totalAutoSent replies on $distinctApps · Tap to view"
                contentText = if (hideText) {
                    publicText
                } else {
                    val newest = autoSentItems.first()
                    "${newest.appLabel} · ${newest.senderName}: ${newest.sentReplyText.trim().take(72)}"
                }
                val inbox = NotificationCompat.InboxStyle().setBigContentTitle(title)
                autoSentItems.take(5).forEach { item ->
                    val line = if (hideText) {
                        "${item.appLabel} · ${item.senderName}: Reply sent"
                    } else {
                        "${item.appLabel} · ${item.senderName}: ${item.sentReplyText.trim().take(68)}"
                    }
                    inbox.addLine(line)
                }
                if (totalAutoSent > 5) {
                    inbox.setSummaryText("+${totalAutoSent - 5} more")
                } else if (summary.draftPendingCount > 0) {
                    inbox.setSummaryText("${summary.draftPendingCount} draft(s) waiting for approval")
                }
                builder
                    .setContentTitle(title)
                    .setContentText(contentText)
                    .setStyle(inbox)
            }

            // Lockscreen-safe public version hides actual reply text on locked devices
            val publicBuilder = NotificationCompat.Builder(appCtx, ACTIVITY_SUMMARY_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(publicText)
                .setSilent(true)
            val publicNotif: Notification = com.jarvis.assistant.ui.JarvisNotificationBranding
                .apply(appCtx, publicBuilder)
                .build()

            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNotif)

            nm.notify(
                ACTIVITY_SUMMARY_NOTIFICATION_ID,
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, builder).build()
            )
        }
    }

    private fun ensureSummaryChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ACTIVITY_SUMMARY_CHANNEL_ID,
                "Auto-Reply Reply Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Silent grouped summary of messages JARVIS auto-replied to while you were away"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * Prepares the compact factual `[UNBRIEFED_AUTOREPLY_BRIEFING]` system instruction block
     * and immediate Live connect kickoff prompt when Proactive Talk Briefing is enabled and
     * unbriefed outcomes exist. Returns `null` if disabled or nothing is unbriefed.
     */
    @JvmStatic
    fun prepareBriefingInjection(
        context: Context,
        language: AssistantLanguage,
        addressedUser: String
    ): BriefingInjectionPayload? {
        val appCtx = context.applicationContext
        val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
        if (!cfg.proactiveTalkBriefingEnabled) return null

        val summary = refreshUnbriefedSummary(appCtx)
        if (summary.isEmpty || summary.items.isEmpty()) return null

        val safeUser = addressedUser.trim().ifEmpty { "Dost" }
        val timeFmt = SimpleDateFormat("h:mm a", Locale.US)

        val sb = StringBuilder()
        sb.appendLine("[UNBRIEFED_AUTOREPLY_BRIEFING]")
        sb.appendLine("Unbriefed Auto-Reply outcomes while $safeUser was away:")
        sb.appendLine("- Auto-replied count: ${summary.autoSentCount}")
        sb.appendLine("- Pending approval drafts count: ${summary.draftPendingCount}")
        if (summary.sendersByApp.isNotEmpty()) {
            val grouped = summary.sendersByApp.entries.joinToString("; ") { (app, senders) ->
                "$app (${senders.joinToString(", ")})"
            }
            sb.appendLine("- Apps & senders: $grouped")
        }
        sb.appendLine("- Exact verified activity records (newest first):")
        summary.items.take(10).forEachIndexed { idx, rec ->
            val timeStr = timeFmt.format(Date(rec.timestampMs))
            val tag = if (rec.actionType == AutoReplyActivityActionType.AUTO_SENT) "AUTO_SENT" else "DRAFT_PENDING"
            val incoming = rec.incomingSnippet.replace("\n", " ").trim().take(100)
            val reply = rec.sentReplyText.replace("\n", " ").trim().take(120)
            sb.appendLine("  ${idx + 1}. [$tag | $timeStr | ${rec.appLabel} | ${rec.senderName}] Incoming: \"$incoming\" | Reply: \"$reply\"")
        }
        sb.appendLine("PROACTIVE BRIEFING ETIQUETTE RULES (MANDATORY):")
        sb.appendLine("1. CASUAL GREETING / SESSION START: Deliver a crisp 1-2 sentence executive summary FIRST mentioning the exact counts, apps, and key senders (do NOT read every reply verbatim unless asked), then ask if $safeUser wants the full details.")
        sb.appendLine("2. DIRECT COMMAND OR URGENT REQUEST: Complete $safeUser's requested task FIRST, then append a concise 1-sentence postscript about these handled messages.")
        sb.appendLine("3. ZERO HALLUCINATION: Mention ONLY the exact apps, senders, counts, and replies listed above. NEVER invent or extrapolate messages.")
        sb.appendLine("4. SINGLE DELIVERY: Deliver this summary ONCE in this opening turn. If $safeUser asks for deeper details or specific contacts/apps, call `get_autoreply_activity_report`.")
        sb.appendLine("5. STRICT LANGUAGE LOCK: Speak/write the briefing strictly in ${language.displayLabel} following the active language lock rules.")
        sb.append("[/UNBRIEFED_AUTOREPLY_BRIEFING]")

        val kickoffPrompt = when (language) {
            AssistantLanguage.HINGLISH ->
                "Session connected. Briefly greet $safeUser in natural Hinglish (Roman script only) and immediately give a crisp 1-2 sentence executive summary of the [UNBRIEFED_AUTOREPLY_BRIEFING] messages handled while away, then ask if $safeUser wants the full details."
            AssistantLanguage.BENGLISH ->
                "Session connected. Briefly greet $safeUser in natural Benglish (Roman script only) and immediately give a crisp 1-2 sentence executive summary of the [UNBRIEFED_AUTOREPLY_BRIEFING] messages handled while away, then ask if $safeUser wants the full details."
            AssistantLanguage.ENGLISH ->
                "Session connected. Briefly greet $safeUser in natural English and immediately give a crisp 1-2 sentence executive summary of the [UNBRIEFED_AUTOREPLY_BRIEFING] messages handled while away, then ask if $safeUser wants the full details."
        }

        return BriefingInjectionPayload(
            itemIds = summary.items.map { it.id },
            summary = summary,
            systemContextBlock = sb.toString(),
            liveConnectKickoffPrompt = kickoffPrompt
        )
    }

    /**
     * Executes the `get_autoreply_activity_report` Gemini tool on demand for deep recall.
     */
    @JvmStatic
    fun executeActivityReportTool(
        context: Context,
        scope: String,
        contactOrAppFilter: String = ""
    ): JSONObject {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val cleanScope = scope.trim().lowercase(Locale.ROOT).ifEmpty { "recent" }
        val cleanFilter = contactOrAppFilter.trim()

        val records: List<AutoReplyActivityRecord> = when (cleanScope) {
            "unbriefed" -> {
                val unbriefed = db.getUnbriefedActivity(limit = 20).items
                if (cleanFilter.isEmpty()) {
                    unbriefed
                } else {
                    val q = cleanFilter.lowercase(Locale.ROOT)
                    unbriefed.filter {
                        it.senderName.lowercase(Locale.ROOT).contains(q) ||
                            it.appLabel.lowercase(Locale.ROOT).contains(q) ||
                            it.appPackage.lowercase(Locale.ROOT).contains(q) ||
                            it.incomingSnippet.lowercase(Locale.ROOT).contains(q) ||
                            it.sentReplyText.lowercase(Locale.ROOT).contains(q)
                    }
                }
            }
            "today" -> db.getRecentAutoReplyLog(
                limit = 50,
                contactOrAppFilter = cleanFilter.ifEmpty { null },
                todayOnly = true
            )
            else -> db.getRecentAutoReplyLog(
                limit = 50,
                contactOrAppFilter = cleanFilter.ifEmpty { null },
                todayOnly = false
            )
        }

        val timeFmt = SimpleDateFormat("MMM d, h:mm a", Locale.US)
        val itemsArr = JSONArray()
        var autoSent = 0
        var draftPending = 0
        for (rec in records) {
            if (rec.actionType == AutoReplyActivityActionType.AUTO_SENT) autoSent++ else draftPending++
            itemsArr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("app_label", rec.appLabel)
                    put("app_package", rec.appPackage)
                    put("sender_name", rec.senderName)
                    put("action_type", rec.actionType.wireValue)
                    put("incoming_snippet", rec.incomingSnippet)
                    put("sent_reply_text", rec.sentReplyText)
                    put("time_label", timeFmt.format(Date(rec.timestampMs)))
                    put("timestamp_ms", rec.timestampMs)
                    put("is_briefed_voice", rec.isBriefedVoice)
                    put("is_seen_ui", rec.isSeenUi)
                }
            )
        }

        val message = if (records.isEmpty()) {
            if (cleanFilter.isNotEmpty()) {
                "No Auto-Reply activity found for \"$cleanFilter\" in scope \"$cleanScope\"."
            } else {
                "No Auto-Reply activity found in scope \"$cleanScope\"."
            }
        } else {
            "Found ${records.size} Auto-Reply item(s) ($autoSent auto-sent, $draftPending pending draft(s)) for scope \"$cleanScope\"."
        }

        return JSONObject().apply {
            put("ok", true)
            put("scope", cleanScope)
            put("filter", cleanFilter)
            put("total_count", records.size)
            put("auto_sent_count", autoSent)
            put("draft_pending_count", draftPending)
            put("items", itemsArr)
            put("message", message)
        }
    }

    /**
     * Executes the `mark_autoreply_briefed` Gemini tool to acknowledge briefed activity.
     */
    @JvmStatic
    fun executeMarkBriefedTool(
        context: Context,
        scope: String,
        latestBatchIds: List<String> = emptyList()
    ): JSONObject {
        val appCtx = context.applicationContext
        val cleanScope = scope.trim().lowercase(Locale.ROOT).ifEmpty { "all_unbriefed" }
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val updatedCount = if (cleanScope == "latest_batch" && latestBatchIds.isNotEmpty()) {
            db.markItemsBriefed(latestBatchIds, markSeenUi = false)
        } else {
            db.markAllBriefed(markSeenUi = false)
        }
        val summary = refreshUnbriefedSummary(appCtx)
        syncGroupedPostReplyNotification(appCtx, summary)
        return JSONObject().apply {
            put("ok", true)
            put("scope", cleanScope)
            put("marked_count", updatedCount)
            put("remaining_unbriefed", summary.totalCount)
            put("message", "Marked $updatedCount Auto-Reply activity item(s) as briefed.")
        }
    }
}
