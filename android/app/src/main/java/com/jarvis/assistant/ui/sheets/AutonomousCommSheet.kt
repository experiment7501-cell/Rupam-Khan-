package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autoreply.AutoReplyDecisionStatus
import com.jarvis.assistant.autoreply.AutoReplyHistoryCounts
import com.jarvis.assistant.autoreply.AutoReplyHistoryFilter
import com.jarvis.assistant.autoreply.AutoReplyHistoryUiState
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.CommitmentReminderScheduler
import com.jarvis.assistant.autoreply.CommitmentReminderStatus
import com.jarvis.assistant.autoreply.CommitmentScheduleOutcome
import com.jarvis.assistant.autoreply.CommitmentTimingType
import com.jarvis.assistant.autoreply.ContactAutoReplyRule
import com.jarvis.assistant.autoreply.ContactAutoReplyRuleMode
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.MediaReelsHandlingMode
import com.jarvis.assistant.autoreply.MessagingAutoReplyMode
import com.jarvis.assistant.autoreply.OemCompatibilityReport
import com.jarvis.assistant.autoreply.PendingFollowUp
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.Phase4ScenarioResult
import com.jarvis.assistant.hyperawareness.Phase4SimulationScenario
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AutonomousCommSubTab(val label: String) {
    RULES("Rules"),
    MSGS("Msgs"),
    PROFILE("Profile"),
    DEVICE("Device")
}

private val HONORIFIC_PRESETS = listOf("Sir", "Ma'am", "Bhai", "Boss", "None")

private val GREETING_PREVIEW_LANGUAGES = listOf(
    "hi-IN" to "Hindi",
    "bn-IN" to "Bengali",
    "en-IN" to "English"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutonomousCommSheet(
    config: UserPersonalizationConfig,
    incomingChats: List<IncomingChatNotification>,
    oemReport: OemCompatibilityReport? = null,
    onDismiss: () -> Unit,
    onBackToSettings: () -> Unit = onDismiss,
    onUpdateIdentity: (String, String, String) -> Unit,
    onToggleVoiceOverride: (Boolean) -> Unit = {},
    onToggleAutoReply: (Boolean) -> Unit,
    onSetMessagingMode: (MessagingAutoReplyMode) -> Unit,
    onUpdateWhitelistedPackages: (Set<String>) -> Unit = {},
    onUpdateAutoReplySettings: (
        quietHoursEnabled: Boolean?,
        quietHoursStartHour: Int?,
        quietHoursEndHour: Int?,
        customBusyMessage: String?
    ) -> Unit = { _, _, _, _ -> },
    onApproveDraft: (String, String) -> Unit = { _, _ -> },
    onDismissDraft: (String) -> Unit = {},
    onDismissAllDrafts: () -> Unit = {},
    onClearAutoReplyHistory: () -> Unit = {},
    onRefreshOemReport: () -> Unit = {},
    onOpenOemPermissionScreen: (String) -> Unit = {},
    onSpeakGreetingPreview: (String) -> Unit = {},
    initialSubTabIndex: Int = 0,
    onMsgsTabViewed: () -> Unit = {},
    onUpdateBriefingPrefs: (
        proactiveTalkBriefing: Boolean?,
        postReplyNotification: Boolean?,
        hideReplyTextOnLockscreen: Boolean?
    ) -> Unit = { _, _, _ -> },
    historyState: AutoReplyHistoryUiState? = null,
    onSelectHistoryFilter: (AutoReplyHistoryFilter) -> Unit = {},
    onLoadMoreHistory: () -> Unit = {},
    onRebuildHistoryIndex: () -> Unit = {},
    episodicMemoryCount: Int = 0,
    arbitratorState: ArbitratorState = ArbitratorState(),
    voiceAwareness: LiveVoiceAwarenessSnapshot = LiveVoiceAwarenessSnapshot(),
    acousticHardwareStatus: AcousticHardwareStatus = AcousticHardwareStatus(),
    phase4SimResults: List<Phase4ScenarioResult> = emptyList(),
    live5sTestCountdownSec: Int = 0,
    onUpdatePhase4Settings: (
        companionMode: AutonomousCompanionMode?,
        publicSpeakerGuard: Boolean?,
        idleWindowMins: Int?,
        liveHyperAwareness: Boolean?,
        thinkingPause: Boolean?,
        antiSelfEcho: Boolean?
    ) -> Unit = { _, _, _, _, _, _ -> },
    onOpenUnifiedEpisodicMemoryBank: () -> Unit = {},
    onRunPhase4DryRunScenario: (Phase4SimulationScenario) -> Unit = {},
    onRunAllPhase4DryRunScenarios: () -> Unit = {},
    onTriggerLive5sCompanionTest: () -> Unit = {},
    bondState: CompanionBondStateRecord = CompanionBondStateRecord(),
    onResetCompanionBond: () -> Unit = {},
    affectiveState: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord = com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord(),
    acousticMood: com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot = com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot(),
    unresolvedImprintCount: Int = 0,
    onResetEmotionState: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var activeSubTab by remember(initialSubTabIndex) {
        mutableStateOf(
            AutonomousCommSubTab.entries.getOrElse(initialSubTabIndex) { AutonomousCommSubTab.RULES }
        )
    }
    val pendingFollowUps = remember { mutableStateListOf<PendingFollowUp>() }
    var quickTimePickerTarget by remember { mutableStateOf<PendingFollowUp?>(null) }
    var exactAlarmGranted by remember {
        mutableStateOf(CommitmentReminderScheduler.canScheduleExactAlarms(context.applicationContext))
    }
    var testVoiceStatusBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeSubTab) {
        exactAlarmGranted = CommitmentReminderScheduler.canScheduleExactAlarms(context.applicationContext)
        if (activeSubTab == AutonomousCommSubTab.MSGS) {
            onMsgsTabViewed()
            val loadedFollowUps = withContext(Dispatchers.IO) {
                runCatching {
                    JarvisAutonomousDatabase.getInstance(context.applicationContext).getPendingFollowUps()
                }.getOrDefault(emptyList())
            }
            pendingFollowUps.clear()
            pendingFollowUps.addAll(loadedFollowUps)
        }
    }
    var userNameDraft by remember(config.userName) { mutableStateOf(config.userName) }
    var honorificDraft by remember(config.userHonorific) {
        mutableStateOf(config.userHonorific.ifBlank { "Sir" })
    }
    var assistantDraft by remember(config.assistantName) { mutableStateOf(config.assistantName) }
    var greetingPreviewLang by remember { mutableStateOf("hi-IN") }
    var customBusyDraft by remember(config.customBusyMessage) { mutableStateOf(config.customBusyMessage) }
    var returnTimeDraft by remember(config.returnTimeNote) { mutableStateOf(config.returnTimeNote) }

    val contactRules = remember { mutableStateListOf<ContactAutoReplyRule>() }
    var ruleContactNameDraft by remember { mutableStateOf("") }
    var ruleModeDraft by remember { mutableStateOf(ContactAutoReplyRuleMode.ALWAYS_ALLOW) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                JarvisAutonomousDatabase.getInstance(context.applicationContext).getContactRules()
            }.getOrDefault(emptyList())
        }
        contactRules.clear()
        contactRules.addAll(loaded)
    }

    val draftReplyEdits = remember { mutableStateMapOf<String, String>() }
    val timeFormatter = remember { SimpleDateFormat("MMM d, hh:mm a", Locale.US) }

    val pendingDrafts = remember(incomingChats) {
        incomingChats.filter { it.status == "queued_draft" }
    }
    var localHistoryFilter by remember { mutableStateOf(AutoReplyHistoryFilter.ALL) }
    val activeHistoryFilter = historyState?.selectedFilter ?: localHistoryFilter

    val fallbackCounts = remember(incomingChats) {
        var sent = 0
        var drafts = 0
        var skipped = 0
        for (item in incomingChats) {
            when (item.resolvedDecisionStatus) {
                AutoReplyDecisionStatus.SENT -> sent++
                AutoReplyDecisionStatus.HELD_DRAFT -> drafts++
                AutoReplyDecisionStatus.SKIPPED -> skipped++
            }
        }
        AutoReplyHistoryCounts(
            total = incomingChats.size,
            sent = sent,
            drafts = drafts,
            skipped = skipped
        )
    }
    val useFallbackSnapshot = historyState == null ||
        (historyState.items.isEmpty() &&
            !historyState.isLoading &&
            historyState.errorMessage == null &&
            historyState.counts.total == 0 &&
            incomingChats.isNotEmpty())
    val effectiveCounts = if (useFallbackSnapshot || historyState == null) fallbackCounts else historyState.counts
    val displayedHistory = remember(historyState, incomingChats, activeHistoryFilter, useFallbackSnapshot) {
        if (!useFallbackSnapshot && historyState != null) {
            historyState.items
        } else {
            val targetDecision = activeHistoryFilter.decisionStatus
            if (targetDecision == null) {
                incomingChats
            } else {
                incomingChats.filter { it.resolvedDecisionStatus == targetDecision }
            }
        }
    }
    val totalForCurrentFilter = if (!useFallbackSnapshot && historyState != null) {
        historyState.totalForFilter
    } else {
        displayedHistory.size
    }
    val hasMoreHistory = if (!useFallbackSnapshot && historyState != null) {
        historyState.hasMore
    } else {
        false
    }
    val isHistoryLoading = historyState?.isLoading == true
    val isHistoryLoadingMore = historyState?.isLoadingMore == true
    val isRebuildingHistory = historyState?.isRebuildingIndex == true
    val historyErrorMessage = historyState?.errorMessage
    val historyDiagnosticDetail = historyState?.diagnosticDetail

    val listState = rememberLazyListState()
    LaunchedEffect(activeSubTab) {
        listState.scrollToItem(0)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Unified Sculpted Header with Back to Settings pill
            ClaySheetHeader(
                title = "Autonomous Communication",
                subtitle = "Background Message Auto-Reply, Quiet Hours & Identity",
                onDismiss = onDismiss,
                trailingAction = {
                    ClayButtonContainer(
                        modifier = Modifier.height(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onBackToSettings
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings",
                                tint = palette.ink,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                    }
                }
            )

            // 4-Tab Recessed Segmented Bar (Rules, Msgs, Profile, Device)
            ClaySegmentedBar(
                items = AutonomousCommSubTab.entries,
                selected = activeSubTab,
                onSelect = { activeSubTab = it },
                modifier = Modifier.testTag("autonomous_comm_tab_bar"),
                cornerRadius = 16.dp,
                activeLabelColor = palette.tealAccentText,
                labelProvider = { tab ->
                    if (tab == AutonomousCommSubTab.MSGS && pendingDrafts.isNotEmpty()) {
                        "Msgs (${pendingDrafts.size})"
                    } else {
                        tab.label
                    }
                }
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .testTag("autonomous_comm_lazy_list"),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

        // =====================================================================
        // RULES TAB: MESSAGING & OVERRIDE RULES + 17-App Switch List + Quiet Hours
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.RULES) {
            // 1. Exact Screenshot Card: MESSAGING & OVERRIDE RULES
            item(key = "comm_messaging_override_rules") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaySectionLabel(text = "MESSAGING & OVERRIDE RULES")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(14.dp)
                            .testTag("comm_messaging_rules_card"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Voice Override Mode",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "Instantly forces Full Auto-Reply across whitelisted apps",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.voiceOverrideActive,
                                onCheckedChange = onToggleVoiceOverride,
                                modifier = Modifier.testTag("comm_voice_override_switch")
                            )
                        }

                        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Autonomous Messaging",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "Auto-reply in background even when JARVIS is closed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.autoReplyEnabled,
                                onCheckedChange = onToggleAutoReply,
                                modifier = Modifier.testTag("comm_autoreply_messaging_switch")
                            )
                        }

                        ClaySegmentedBar(
                            items = listOf(
                                MessagingAutoReplyMode.ASK_BEFORE_REPLYING,
                                MessagingAutoReplyMode.FULL_AUTONOMOUS
                            ),
                            selected = config.messagingMode,
                            onSelect = onSetMessagingMode,
                            activeLabelColor = if (config.messagingMode == MessagingAutoReplyMode.FULL_AUTONOMOUS) {
                                palette.terracottaAccentText
                            } else {
                                palette.tealAccentText
                            },
                            labelProvider = { mode ->
                                when (mode) {
                                    MessagingAutoReplyMode.ASK_BEFORE_REPLYING -> "Ask Before Replying"
                                    MessagingAutoReplyMode.FULL_AUTONOMOUS -> "Full Auto-Reply"
                                }
                            }
                        )

                        Text(
                            text = if (config.messagingMode == MessagingAutoReplyMode.FULL_AUTONOMOUS) {
                                "Auto-sends hyper-aware replies · Holds only Money/UPI drafts · Ignores emojis & OTPs"
                            } else {
                                "Holds every generated reply as an approval draft before sending"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            modifier = Modifier.testTag("comm_messaging_mode_hint")
                        )
                    }
                }
            }

            // 1b. Liquid-Glass Briefing & Activity Alerts Card
            item(key = "comm_briefing_activity_alerts_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaySectionLabel(text = "BRIEFING & ACTIVITY ALERTS")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(14.dp)
                            .testTag("comm_briefing_alerts_card"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Proactive Talk Briefing",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "JARVIS automatically briefs you about sent auto-replies when you start talking",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.proactiveTalkBriefingEnabled,
                                onCheckedChange = { enabled ->
                                    onUpdateBriefingPrefs(enabled, null, null)
                                },
                                modifier = Modifier.testTag("switch_proactive_talk_briefing")
                            )
                        }

                        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Post-Reply Notification Alert",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "Show a silent grouped notification summary after auto-replies are sent",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.postReplyNotificationEnabled,
                                onCheckedChange = { enabled ->
                                    onUpdateBriefingPrefs(null, enabled, null)
                                },
                                modifier = Modifier.testTag("switch_post_reply_notification")
                            )
                        }

                        AnimatedVisibility(visible = config.postReplyNotificationEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = "Hide Reply Text on Lockscreen",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = palette.ink
                                    )
                                    Text(
                                        text = "Mask reply snippets on locked screens",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.inkMuted
                                    )
                                }
                                ClaySwitch(
                                    checked = config.hideReplyTextOnLockscreen,
                                    onCheckedChange = { enabled ->
                                        onUpdateBriefingPrefs(null, null, enabled)
                                    },
                                    modifier = Modifier.testTag("switch_hide_reply_lockscreen")
                                )
                            }
                        }
                    }
                }
            }

            // 2. Exact Screenshot Card: MONITORED MESSAGING APPS (X active) with 17 Vertical ClaySwitch Rows
            item(key = "comm_monitored_apps_card") {
                val catalog = UserPersonalizationConfig.MONITORED_MESSAGING_APP_CATALOG
                val activeCount = catalog.count { config.whitelistedPackages.contains(it.packageName) }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ClaySectionLabel(
                        text = "MONITORED MESSAGING APPS",
                        trailing = {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (activeCount > 0) palette.tealMid.copy(alpha = 0.16f) else palette.insetTop
                                    )
                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "$activeCount active",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (activeCount > 0) palette.tealAccentText else palette.inkMuted
                                )
                            }
                        }
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                            .padding(vertical = 4.dp)
                            .testTag("comm_monitored_apps_list")
                    ) {
                        catalog.forEachIndexed { idx, appSpec ->
                            val enabled = config.whitelistedPackages.contains(appSpec.packageName)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = appSpec.displayName,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = palette.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                ClaySwitch(
                                    checked = enabled,
                                    onCheckedChange = { checked ->
                                        val next = if (checked) {
                                            config.whitelistedPackages + appSpec.packageName
                                        } else {
                                            config.whitelistedPackages - appSpec.packageName
                                        }
                                        onUpdateWhitelistedPackages(next)
                                    },
                                    modifier = Modifier.testTag("comm_app_switch_${appSpec.packageName}")
                                )
                            }
                            if (idx < catalog.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.75.dp,
                                    color = palette.divider,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Availability Status Presets, Quiet Hours & Custom Busy Persona Card
            item(key = "comm_quiet_hours_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Availability Status & Busy Persona",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    Text(
                        text = "Grounds JARVIS replies with your current status and expected return time",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AvailabilityStatus.entries.forEach { preset ->
                            val isSelected = config.availabilityStatus == preset
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(32.dp)
                                    .testTag("comm_status_preset_${preset.name.lowercase(Locale.ROOT)}"),
                                tone = if (isSelected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    coroutineScope.launch {
                                        UserConfigRepository.getInstance(context.applicationContext)
                                            .updateAutoReplySettings(availabilityStatus = preset)
                                    }
                                }
                            ) {
                                Text(
                                    text = preset.displayLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isSelected) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = returnTimeDraft,
                            onValueChange = { returnTimeDraft = it },
                            placeholder = "Return time (e.g. 6:30 PM, in 30 mins)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(42.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val cleanReturn = returnTimeDraft.trim()
                                val cleanBusy = customBusyDraft.trim()
                                onUpdateAutoReplySettings(null, null, null, cleanBusy)
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(
                                            customBusyMessage = cleanBusy,
                                            returnTimeNote = cleanReturn
                                        )
                                }
                            }
                        ) {
                            Text(
                                text = "Update",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = customBusyDraft,
                            onValueChange = { customBusyDraft = it },
                            placeholder = "Custom busy note (e.g. In a client meeting, call only if urgent)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(42.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val cleanBusy = customBusyDraft.trim()
                                onUpdateAutoReplySettings(null, null, null, cleanBusy)
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(
                                            customBusyMessage = cleanBusy,
                                            returnTimeNote = returnTimeDraft.trim()
                                        )
                                }
                            }
                        ) {
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = palette.divider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Quiet Hours Schedule",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "Pause auto-replies during sleep hours (VIP Always-Allow contacts still work)",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.quietHoursEnabled,
                            onCheckedChange = { enabled ->
                                onUpdateAutoReplySettings(enabled, null, null, null)
                            }
                        )
                    }

                    AnimatedVisibility(visible = config.quietHoursEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 14.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HourStepperChip(
                                label = "Start",
                                hour24 = config.quietHoursStartHour,
                                onChange = { h -> onUpdateAutoReplySettings(null, h, null, null) }
                            )
                            Text(
                                text = "to",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkMuted
                            )
                            HourStepperChip(
                                label = "End",
                                hour24 = config.quietHoursEndHour,
                                onChange = { h -> onUpdateAutoReplySettings(null, null, h, null) }
                            )
                        }
                    }
                }
            }

            // 4. Burst Debounce & Natural Human Typing Pacing Card
            item(key = "comm_debounce_pacing_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Burst Coalescing & Natural Delay",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "Merges rapid multi-message bursts (\"Bhai\", \"sun\", \"kaha hai\") into one smart reply",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.tealMid.copy(alpha = 0.14f))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "${config.burstDebounceSeconds}s window",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.tealAccentText
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(2, 4, 5, 8, 12).forEach { seconds ->
                            val selected = config.burstDebounceSeconds == seconds
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp),
                                tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    coroutineScope.launch {
                                        UserConfigRepository.getInstance(context.applicationContext)
                                            .updateAutoReplySettings(burstDebounceSeconds = seconds)
                                    }
                                }
                            ) {
                                Text(
                                    text = "${seconds}s",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (selected) Color.White else palette.ink
                                )
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = palette.divider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Human-Paced Typing Delay (1.5–4s)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "Scales reply pacing by message length so replies never feel robotic",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.naturalDelayEnabled,
                            onCheckedChange = { enabled ->
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(naturalDelayEnabled = enabled)
                                }
                            }
                        )
                    }
                }
            }

            // 4b. Hyper-Awareness Sensor Fusion, Reels/Media & Anti-Chatbot Guardrails Card
            item(key = "comm_hyper_awareness_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp)
                        .testTag("comm_hyper_awareness_card"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Sensor-Fused Hyper-Awareness",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "On-demand ~360ms motion, pocket & call telemetry only when messages arrive (zero polling)",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.sensorFusedAwarenessEnabled,
                            modifier = Modifier.testTag("comm_sensor_fused_awareness_switch"),
                            onCheckedChange = { enabled ->
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(sensorFusedAwarenessEnabled = enabled)
                                }
                            }
                        )
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = palette.divider)

                    Text(
                        text = "Instagram Reels & Media Shares",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    Text(
                        text = "Prevent robotic replies to shared Reels, photos, or audio notes",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                    ClaySegmentedBar(
                        items = MediaReelsHandlingMode.entries,
                        selected = config.mediaReelsHandlingMode,
                        modifier = Modifier.testTag("comm_media_reels_handling_bar"),
                        onSelect = { mode ->
                            coroutineScope.launch {
                                UserConfigRepository.getInstance(context.applicationContext)
                                    .updateAutoReplySettings(mediaReelsHandlingMode = mode)
                            }
                        },
                        activeLabelColor = palette.tealAccentText,
                        labelProvider = { it.displayLabel }
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 12.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Anti-Chatbot Cap: ${config.maxTurnsPerSenderWindow} replies / ${config.turnCapWindowMinutes}m",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.ink
                            )
                            Text(
                                text = "Uniform for VIP & standard · 1-Time Boundary & Zero-Leak ON",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = palette.inkMuted
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("comm_turn_cap_minus"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 8.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    val next = (config.maxTurnsPerSenderWindow - 1).coerceIn(1, 8)
                                    coroutineScope.launch {
                                        UserConfigRepository.getInstance(context.applicationContext)
                                            .updateAutoReplySettings(maxTurnsPerSenderWindow = next)
                                    }
                                }
                            ) {
                                Text("-", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                            }
                            Text(
                                text = "${config.maxTurnsPerSenderWindow}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = palette.tealAccentText
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("comm_turn_cap_plus"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 8.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    val next = (config.maxTurnsPerSenderWindow + 1).coerceIn(1, 8)
                                    coroutineScope.launch {
                                        UserConfigRepository.getInstance(context.applicationContext)
                                            .updateAutoReplySettings(maxTurnsPerSenderWindow = next)
                                    }
                                }
                            ) {
                                Text("+", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                            }
                        }
                    }
                }
            }

            // 4c. Proactive Voice Reminders & Commitment Scheduler Card (Android 14-16)
            item(key = "comm_proactive_voice_reminders_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp)
                        .testTag("comm_proactive_voice_reminders_card"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Proactive Voice Reminders",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "Automatically speak timed chat commitments aloud — respects active calls, DND, Quiet Hours & lockscreen privacy",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.proactiveVoiceRemindersEnabled,
                            modifier = Modifier.testTag("comm_proactive_voice_reminders_switch"),
                            onCheckedChange = { enabled ->
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(proactiveVoiceRemindersEnabled = enabled)
                                }
                            }
                        )
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = palette.divider)

                    Text(
                        text = "Spoken Lead Time",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    ClaySegmentedBar(
                        items = listOf(0, 5),
                        selected = if (config.proactiveReminderLeadMinutes >= 5) 5 else 0,
                        modifier = Modifier.testTag("comm_proactive_lead_time_bar"),
                        onSelect = { leadMins ->
                            coroutineScope.launch {
                                UserConfigRepository.getInstance(context.applicationContext)
                                    .updateAutoReplySettings(proactiveReminderLeadMinutes = leadMins)
                            }
                        },
                        activeLabelColor = palette.tealAccentText,
                        labelProvider = { if (it == 0) "Exact Time" else "5m Before" }
                    )

                    if (!exactAlarmGranted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 14.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("comm_exact_alarm_prompt_card"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Exact Alarms Recommended",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.terracottaAccentText
                                )
                                Text(
                                    text = "Grant Alarms & Reminders permission so spoken follow-ups fire on time during Doze.",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = palette.inkMuted
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("comm_grant_exact_alarm_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            CommitmentReminderScheduler.buildExactAlarmSettingsIntent(context)
                                        )
                                    }
                                }
                            ) {
                                Text(
                                    text = "Allow",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("comm_test_voice_reminder_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            coroutineScope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    CommitmentReminderScheduler.schedule5SecondTestReminder(
                                        context.applicationContext
                                    ).second
                                }
                                exactAlarmGranted = CommitmentReminderScheduler.canScheduleExactAlarms(
                                    context.applicationContext
                                )
                                testVoiceStatusBanner = when (outcome) {
                                    CommitmentScheduleOutcome.EXACT_SCHEDULED ->
                                        "5-second voice test scheduled (Exact Alarm) — listen or lock screen now."
                                    CommitmentScheduleOutcome.INEXACT_FALLBACK_WITH_WORKER ->
                                        "5-second voice test scheduled (Fallback mode) — allow Exact Alarms for instant timing."
                                    else ->
                                        "Could not schedule test voice reminder on this device."
                                }
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.NotificationsActive,
                                contentDescription = "Test 5-second voice reminder",
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "5-Second Test Voice Reminder",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.tealAccentText
                            )
                        }
                    }

                    if (!testVoiceStatusBanner.isNullOrBlank()) {
                        Text(
                            text = testVoiceStatusBanner.orEmpty(),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = palette.tealAccentText
                        )
                    }
                }
            }

            // 5. Per-Contact Auto-Reply Allow / Block Rules Card
            item(key = "comm_per_contact_rules_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Per-Contact Auto-Reply Rules (${contactRules.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    Text(
                        text = "Mark VIP contacts to Always Allow or Block specific senders from auto-replies",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )

                    ClaySegmentedBar(
                        items = listOf(
                            ContactAutoReplyRuleMode.ALWAYS_ALLOW,
                            ContactAutoReplyRuleMode.BLOCK
                        ),
                        selected = ruleModeDraft,
                        onSelect = { ruleModeDraft = it },
                        activeLabelColor = if (ruleModeDraft == ContactAutoReplyRuleMode.BLOCK) {
                            palette.terracottaAccentText
                        } else {
                            palette.tealAccentText
                        },
                        labelProvider = { m ->
                            when (m) {
                                ContactAutoReplyRuleMode.ALWAYS_ALLOW -> "VIP Always Reply"
                                ContactAutoReplyRuleMode.BLOCK -> "Block Auto-Reply"
                            }
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = ruleContactNameDraft,
                            onValueChange = { ruleContactNameDraft = it },
                            placeholder = "Sender name or handle (e.g. Abhi Dada, Mom)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(42.dp),
                            tone = if (ruleModeDraft == ContactAutoReplyRuleMode.BLOCK) ClayTone.PRIMARY else ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val targetName = ruleContactNameDraft.trim()
                                if (targetName.isNotEmpty()) {
                                    ruleContactNameDraft = ""
                                    coroutineScope.launch {
                                        val updated = withContext(Dispatchers.IO) {
                                            val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
                                            db.upsertContactRule(targetName, ruleModeDraft)
                                            db.getContactRules()
                                        }
                                        contactRules.clear()
                                        contactRules.addAll(updated)
                                    }
                                }
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text("Add", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                    }

                    if (contactRules.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            contactRules.forEach { rule ->
                                val isBlocked = rule.ruleMode == ContactAutoReplyRuleMode.BLOCK
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 14.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = rule.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.ink
                                        )
                                        Text(
                                            text = if (isBlocked) "Blocked from Auto-Reply" else "VIP · Always Allow Auto-Reply",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isBlocked) palette.terracottaAccentText else palette.tealAccentText
                                        )
                                    }
                                    ClayButtonContainer(
                                        modifier = Modifier.size(30.dp),
                                        tone = ClayTone.SOFT,
                                        cornerRadius = 10.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = {
                                            coroutineScope.launch {
                                                val updated = withContext(Dispatchers.IO) {
                                                    val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
                                                    db.deleteContactRule(rule.contactKey)
                                                    db.getContactRules()
                                                }
                                                contactRules.clear()
                                                contactRules.addAll(updated)
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Remove rule",
                                            tint = palette.inkMuted,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "comm_rules_phase4_hyperawareness") {
                Phase4RulesHyperAwarenessCard(
                    config = config,
                    onToggleHyperAwareness = { enabled ->
                        onUpdatePhase4Settings(null, null, null, enabled, null, null)
                    },
                    onToggleThinkingPause = { enabled ->
                        onUpdatePhase4Settings(null, null, null, null, enabled, null)
                    },
                    onToggleAntiSelfEcho = { enabled ->
                        onUpdatePhase4Settings(null, null, null, null, null, enabled)
                    }
                )
            }

            item(key = "comm_rules_phase4_companion_brain") {
                Phase4RulesCompanionBrainCard(
                    config = config,
                    episodicMemoryCount = episodicMemoryCount,
                    onSelectCompanionMode = { mode ->
                        onUpdatePhase4Settings(mode, null, null, null, null, null)
                    },
                    onTogglePublicSpeakerGuard = { enabled ->
                        onUpdatePhase4Settings(null, enabled, null, null, null, null)
                    },
                    onSelectIdleWindowMinutes = { mins ->
                        onUpdatePhase4Settings(null, null, mins, null, null, null)
                    },
                    onOpenUnifiedEpisodicMemoryBank = onOpenUnifiedEpisodicMemoryBank
                )
            }
        }

        // =====================================================================
        // MSGS TAB: Editable Pending Drafts + Persistent Auto-Reply History Log
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.MSGS) {
            if (pendingDrafts.isNotEmpty()) {
                item(key = "comm_pending_drafts_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClaySectionLabel(
                            text = "Pending Approval Drafts (${pendingDrafts.size})",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(32.dp)
                                .testTag("comm_clear_all_drafts_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                draftReplyEdits.clear()
                                onDismissAllDrafts()
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = "Clear all pending drafts",
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Clear All",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.terracottaAccentText
                                )
                            }
                        }
                    }
                }
                items(pendingDrafts, key = { "draft_${it.id}" }) { draft ->
                    val currentEdit = draftReplyEdits[draft.id] ?: draft.generatedReply
                    val confPct = (draft.confidence.coerceIn(0f, 1f) * 100).toInt()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${draft.appLabel} · ${draft.senderName}",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                color = palette.ink,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.insetTop)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "$confPct% conf",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = palette.inkSecondary
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.terracottaMid.copy(alpha = 0.16f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Awaiting Approval",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.terracottaAccentText
                                    )
                                }
                            }
                        }
                        if (draft.riskFlags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                draft.riskFlags.forEach { flag ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.terracottaMid.copy(alpha = 0.14f))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = flag,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = palette.terracottaAccentText
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = draft.messageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        if (draft.triageReason.isNotBlank()) {
                            Text(
                                text = "Triage: ${draft.triageReason}",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                color = palette.inkMuted
                            )
                        }
                        ClayTextField(
                            value = currentEdit,
                            onValueChange = { draftReplyEdits[draft.id] = it },
                            placeholder = "Edit JARVIS reply before sending...",
                            singleLine = false,
                            maxLines = 3
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .testTag("comm_draft_dismiss_${draft.id}"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    draftReplyEdits.remove(draft.id)
                                    onDismissDraft(draft.id)
                                }
                            ) {
                                Text("Dismiss", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(40.dp)
                                    .testTag("comm_draft_approve_${draft.id}"),
                                tone = ClayTone.TEAL,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    val finalReply = currentEdit.trim()
                                    if (finalReply.isNotEmpty()) {
                                        draftReplyEdits.remove(draft.id)
                                        onApproveDraft(draft.id, finalReply)
                                    }
                                }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    Text("Approve & Send", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }

            if (pendingFollowUps.isNotEmpty()) {
                item(key = "comm_pending_followups_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
                            .padding(14.dp)
                            .testTag("comm_pending_followups_card"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Extracted Follow-Ups (${pendingFollowUps.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        pendingFollowUps.forEach { followUp ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = followUp.summary,
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = palette.ink
                                    )
                                    val scheduleTag = if (followUp.timingType == CommitmentTimingType.TIMED &&
                                        followUp.triggerAtMillis != null
                                    ) {
                                        "⏰ ${CommitmentReminderScheduler.formatCompactTriggerTime(followUp.triggerAtMillis)}"
                                    } else {
                                        "Untimed · Tap Set Time"
                                    }
                                    val followMeta = listOfNotNull(
                                        followUp.appLabel.takeIf { it.isNotBlank() },
                                        scheduleTag,
                                        followUp.dueHint.takeIf { it.isNotBlank() && !scheduleTag.contains(it) },
                                        followUp.urgency.takeIf { it == "urgent" || it == "emergency" }
                                            ?.uppercase(Locale.ROOT)
                                    ).joinToString(" · ")
                                    if (followMeta.isNotEmpty()) {
                                        Text(
                                            text = followMeta,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = if (followUp.urgency == "emergency" ||
                                                followUp.reminderStatus == CommitmentReminderStatus.OVERDUE
                                            ) {
                                                palette.terracottaAccentText
                                            } else {
                                                palette.inkMuted
                                            }
                                        )
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (followUp.timingType == CommitmentTimingType.UNTIMED) {
                                        ClayButtonContainer(
                                            modifier = Modifier
                                                .height(34.dp)
                                                .testTag("comm_set_time_followup_${followUp.id}"),
                                            tone = ClayTone.SOFT,
                                            cornerRadius = 10.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = { quickTimePickerTarget = followUp }
                                        ) {
                                            Text(
                                                text = "Set Time",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = palette.tealAccentText,
                                                modifier = Modifier.padding(horizontal = 8.dp)
                                            )
                                        }
                                    }
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .height(34.dp)
                                            .testTag("comm_resolve_followup_${followUp.id}"),
                                        tone = ClayTone.TEAL,
                                        cornerRadius = 10.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = {
                                            coroutineScope.launch {
                                                withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        JarvisAutonomousDatabase.getInstance(context.applicationContext)
                                                            .resolveCommitment(followUp.id)
                                                        CommitmentReminderScheduler.cancelFollowUp(
                                                            context.applicationContext,
                                                            followUp.id
                                                        )
                                                    }
                                                }
                                                pendingFollowUps.removeAll { it.id == followUp.id }
                                            }
                                        }
                                    ) {
                                        Text(
                                            text = "Resolve",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "comm_history_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClaySectionLabel(
                        text = "Auto-Reply History (${effectiveCounts.total})",
                        modifier = Modifier.weight(1f)
                    )
                    if (effectiveCounts.total > 0 || displayedHistory.isNotEmpty()) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(32.dp)
                                .testTag("comm_clear_reply_history_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = onClearAutoReplyHistory
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.DeleteSweep, null, tint = palette.terracottaAccentText, modifier = Modifier.size(14.dp))
                                Text("Clear Log", style = MaterialTheme.typography.labelSmall, color = palette.terracottaAccentText)
                            }
                        }
                    }
                }
            }

            item(key = "comm_history_filter_row") {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("comm_history_filter_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AutoReplyHistoryFilter.entries.forEach { filter ->
                        val selected = activeHistoryFilter == filter
                        val count = effectiveCounts.countFor(filter)
                        ClayButtonContainer(
                            modifier = Modifier.testTag("comm_history_filter_${filter.name.lowercase(Locale.ROOT)}"),
                            tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = {
                                localHistoryFilter = filter
                                onSelectHistoryFilter(filter)
                            }
                        ) {
                            Text(
                                text = "${filter.label} ($count)",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selected) Color.White else palette.ink,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (historyErrorMessage != null) {
                item(key = "comm_history_error_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("comm_history_error_card")
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = "History index error",
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Auto-Reply Index Needs Repair",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                        Text(
                            text = historyErrorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        if (!historyDiagnosticDetail.isNullOrBlank()) {
                            Text(
                                text = historyDiagnosticDetail,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = palette.inkMuted
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("comm_rebuild_history_index_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            enabled = !isRebuildingHistory,
                            onClick = onRebuildHistoryIndex
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (isRebuildingHistory) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Rebuild history index",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = if (isRebuildingHistory) "Rebuilding History Index..." else "Rebuild History Index",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            if (isHistoryLoading && displayedHistory.isEmpty() && historyErrorMessage == null) {
                item(key = "comm_history_loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("comm_history_loading")
                            .clayInset(palette, cornerRadius = 20.dp)
                            .padding(horizontal = 16.dp, vertical = 22.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = palette.tealAccentText,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.size(12.dp))
                        Text(
                            text = "Loading auto-reply activity history...",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                    }
                }
            } else if (displayedHistory.isEmpty() && historyErrorMessage == null) {
                val emptyTitle = when (activeHistoryFilter) {
                    AutoReplyHistoryFilter.ALL -> "No autonomous messages yet"
                    AutoReplyHistoryFilter.SENT -> "No sent auto-replies yet"
                    AutoReplyHistoryFilter.DRAFTS -> "No held drafts logged"
                    AutoReplyHistoryFilter.SKIPPED -> "No skipped messages logged"
                }
                val emptySubtitle = when (activeHistoryFilter) {
                    AutoReplyHistoryFilter.ALL -> "Enable one or more apps under Rules -> Monitored Messaging Apps. Background auto-replies persist here even across restarts."
                    AutoReplyHistoryFilter.SENT -> "Replies sent automatically or approved by you will appear here."
                    AutoReplyHistoryFilter.DRAFTS -> "Messages held for your approval or financial review will appear here."
                    AutoReplyHistoryFilter.SKIPPED -> "Blocked contacts, quiet-hours skips, and ignored messages will appear here."
                }
                item(key = "comm_empty_msgs") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 22.dp)
                            .padding(horizontal = 20.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .claySurface(palette, cornerRadius = 15.dp, elevationDp = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = emptySubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else if (displayedHistory.isNotEmpty()) {
                items(displayedHistory, key = { "hist_${it.id}" }) { chat ->
                    val statusLabel: String
                    val statusTextColor: Color
                    val statusBgColor: Color
                    when (chat.status) {
                        "auto_sent" -> {
                            statusLabel = "Auto-Sent"
                            statusTextColor = palette.tealAccentText
                            statusBgColor = palette.tealMid.copy(alpha = 0.16f)
                        }
                        "approved_sent" -> {
                            statusLabel = "Sent"
                            statusTextColor = palette.tealAccentText
                            statusBgColor = palette.tealMid.copy(alpha = 0.16f)
                        }
                        "queued_draft" -> {
                            statusLabel = "Held Draft"
                            statusTextColor = palette.terracottaAccentText
                            statusBgColor = palette.terracottaMid.copy(alpha = 0.16f)
                        }
                        "skipped" -> {
                            statusLabel = "Skipped"
                            statusTextColor = palette.inkMuted
                            statusBgColor = palette.insetTop
                        }
                        "failed" -> {
                            statusLabel = "Failed"
                            statusTextColor = palette.terracottaAccentText
                            statusBgColor = palette.terracottaMid.copy(alpha = 0.14f)
                        }
                        else -> {
                            statusLabel = chat.resolvedDecisionStatus.displayLabel
                            statusTextColor = palette.inkSecondary
                            statusBgColor = palette.insetTop
                        }
                    }
                    val sourceBadge: Triple<String, Color, Color>? = when (chat.replySource.lowercase(Locale.ROOT)) {
                        "gemini" -> Triple(
                            "Gemini AI",
                            palette.tealAccentText,
                            palette.tealMid.copy(alpha = 0.14f)
                        )
                        "cloud" -> Triple(
                            "Cloud AI",
                            palette.tealAccentText,
                            palette.tealMid.copy(alpha = 0.12f)
                        )
                        "local_fallback" -> Triple(
                            "Local Fallback",
                            palette.terracottaAccentText,
                            palette.terracottaMid.copy(alpha = 0.18f)
                        )
                        "deterministic_boundary" -> Triple(
                            "Boundary Guard",
                            palette.terracottaAccentText,
                            palette.terracottaMid.copy(alpha = 0.16f)
                        )
                        "deterministic_emergency_ack" -> Triple(
                            "Emergency Ack",
                            palette.terracottaAccentText,
                            palette.terracottaMid.copy(alpha = 0.22f)
                        )
                        else -> null
                    }
                    val linkedFollowUp = pendingFollowUps.firstOrNull { fu ->
                        fu.isActive && fu.sourceMessageId.isNotBlank() && fu.sourceMessageId == chat.id
                    } ?: pendingFollowUps.firstOrNull { fu ->
                        fu.isActive && fu.sourceMessageId.isBlank() &&
                            fu.senderKey == JarvisAutonomousDatabase.normalizeContactRuleKey(chat.senderName) &&
                            kotlin.math.abs(fu.createdAtMs - chat.timestampMs) <= 5L * 60_000L
                    }
                    val confPct = (chat.confidence.coerceIn(0f, 1f) * 100).toInt()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 18.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.insetTop)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = chat.appLabel.ifBlank { "Messaging" },
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = palette.inkSecondary,
                                        maxLines = 1
                                    )
                                }
                                Text(
                                    text = chat.senderName,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (sourceBadge != null) {
                                    Box(
                                        modifier = Modifier
                                            .testTag("comm_hist_source_${chat.id}")
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(sourceBadge.third)
                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = sourceBadge.first,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 10.sp
                                            ),
                                            color = sourceBadge.second,
                                            maxLines = 1
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(statusBgColor)
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = statusLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 10.5.sp
                                        ),
                                        color = statusTextColor,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Text(
                            text = chat.messageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        if (chat.generatedReply.isNotBlank()) {
                            Text(
                                text = "JARVIS: ${chat.generatedReply}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = palette.tealAccentText
                            )
                        }
                        if (chat.fallbackReason.isNotBlank()) {
                            Text(
                                text = "Fallback: ${chat.fallbackReason}",
                                modifier = Modifier.testTag("comm_hist_fallback_reason_${chat.id}"),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = palette.terracottaAccentText
                            )
                        }
                        val effectiveReason = chat.auditReason.takeIf { reason ->
                            reason.isNotBlank() && reason != chat.fallbackReason.trim()
                        }
                        val meta = listOfNotNull(
                            timeFormatter.format(Date(chat.timestampMs)),
                            chat.activePersonaStatus.takeIf { it.isNotBlank() }?.let { "Mode: $it" },
                            chat.situationalTag.takeIf { it.isNotBlank() }?.let { "Sensor: $it" },
                            if (confPct > 0) "$confPct% conf" else null,
                            chat.riskFlags.takeIf { it.isNotEmpty() }?.let { "Flags: ${it.joinToString(", ")}" },
                            effectiveReason?.let { "Reason: $it" }
                        ).joinToString(" · ")
                        if (linkedFollowUp != null) {
                            val isTimed = linkedFollowUp.timingType == CommitmentTimingType.TIMED &&
                                linkedFollowUp.triggerAtMillis != null
                            val isOverdue = linkedFollowUp.reminderStatus == CommitmentReminderStatus.OVERDUE ||
                                (isTimed && (linkedFollowUp.triggerAtMillis ?: Long.MAX_VALUE) < System.currentTimeMillis())
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 12.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("comm_hist_followup_pill_${chat.id}"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isTimed) Icons.Filled.Alarm else Icons.Filled.Schedule,
                                        contentDescription = "Linked follow-up commitment",
                                        tint = if (isOverdue) palette.terracottaAccentText else palette.tealAccentText,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = if (isTimed) {
                                            val timeText = CommitmentReminderScheduler.formatCompactTriggerTime(
                                                linkedFollowUp.triggerAtMillis ?: System.currentTimeMillis()
                                            )
                                            "Follow-Up · ⏰ $timeText"
                                        } else {
                                            "Follow-Up · Untimed"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 10.5.sp
                                        ),
                                        color = if (isOverdue) palette.terracottaAccentText else palette.tealAccentText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (!isTimed) {
                                        ClayButtonContainer(
                                            modifier = Modifier
                                                .height(28.dp)
                                                .testTag("comm_hist_set_time_${chat.id}"),
                                            tone = ClayTone.SOFT,
                                            cornerRadius = 8.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = { quickTimePickerTarget = linkedFollowUp }
                                        ) {
                                            Text(
                                                text = "Set Time",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 10.sp
                                                ),
                                                color = palette.tealAccentText,
                                                modifier = Modifier.padding(horizontal = 8.dp)
                                            )
                                        }
                                    }
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .height(28.dp)
                                            .testTag("comm_hist_resolve_followup_${chat.id}"),
                                        tone = ClayTone.TEAL,
                                        cornerRadius = 8.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = {
                                            coroutineScope.launch {
                                                withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        JarvisAutonomousDatabase.getInstance(context.applicationContext)
                                                            .resolveCommitment(linkedFollowUp.id)
                                                        CommitmentReminderScheduler.cancelFollowUp(
                                                            context.applicationContext,
                                                            linkedFollowUp.id
                                                        )
                                                    }
                                                }
                                                pendingFollowUps.removeAll { it.id == linkedFollowUp.id }
                                            }
                                        }
                                    ) {
                                        Text(
                                            text = "Done",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 10.sp
                                            ),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = palette.inkMuted
                        )
                    }
                }

                if (hasMoreHistory) {
                    item(key = "comm_history_load_more") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Showing ${displayedHistory.size} of $totalForCurrentFilter entries",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("comm_load_more_history_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enabled = !isHistoryLoadingMore,
                                onClick = onLoadMoreHistory
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (isHistoryLoadingMore) {
                                        CircularProgressIndicator(
                                            color = palette.tealAccentText,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = if (isHistoryLoadingMore) "Loading more..." else "Load more",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = palette.tealAccentText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // PROFILE TAB: Clean-Slate Identity ("Sir" until user enters their name)
        // + 8-Language Greeting Preview
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.PROFILE) {
            item(key = "comm_profile_card") {
                val cleanName = userNameDraft.trim()
                val cleanHonorific = if (honorificDraft.equals("None", ignoreCase = true)) "" else honorificDraft.trim()
                val cleanAssistant = assistantDraft.trim().ifBlank { "JARVIS" }
                val addressedOwner = when {
                    cleanName.isEmpty() -> cleanHonorific.ifEmpty { "Sir" }
                    cleanHonorific.isEmpty() -> cleanName
                    else -> "$cleanName $cleanHonorific"
                }
                val previewSentence = buildLocalizedGreetingPreview(
                    localeCode = greetingPreviewLang,
                    assistantName = cleanAssistant,
                    addressedOwner = addressedOwner
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "Assistant & User Identity")
                    Text(
                        text = "Leave Your Name blank to be addressed strictly as \"Sir\" until you introduce yourself.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = userNameDraft,
                            onValueChange = { userNameDraft = it },
                            placeholder = "Your Name (optional)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = assistantDraft,
                            onValueChange = { assistantDraft = it },
                            placeholder = "Assistant Name",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // 5 Sculpted Honorific Presets
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HONORIFIC_PRESETS.forEach { preset ->
                            val active = honorificDraft.equals(preset, ignoreCase = true) ||
                                (preset == "None" && honorificDraft.isBlank())
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = { honorificDraft = if (preset == "None") "" else preset }
                            ) {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (active) Color.White else palette.ink
                                )
                            }
                        }
                    }

                    // 3-Language Greeting Preview Selector (Hinglish, Benglish, English)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Greeting Preview Language (3 Languages)",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkMuted
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            GREETING_PREVIEW_LANGUAGES.forEach { (code, label) ->
                                val active = greetingPreviewLang == code
                                ClayButtonContainer(
                                    modifier = Modifier.height(32.dp),
                                    tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { greetingPreviewLang = code }
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = if (active) Color.White else palette.ink,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Recessed Live Call Greeting Preview with Speak trigger
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "MESSAGE AUTO-REPLY PREVIEW",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    letterSpacing = 0.9.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.inkMuted
                            )
                            ClayButtonContainer(
                                modifier = Modifier.height(28.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 9.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onSpeakGreetingPreview(previewSentence) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Filled.VolumeUp, null, tint = palette.tealAccentText, modifier = Modifier.size(13.dp))
                                    Text("Play", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                                }
                            }
                        }
                        Text(
                            text = "\"$previewSentence\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.ink
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            onUpdateIdentity(
                                userNameDraft.trim(),
                                if (honorificDraft.equals("None", ignoreCase = true)) "" else honorificDraft.trim(),
                                assistantDraft.trim().ifBlank { "JARVIS" }
                            )
                        }
                    ) {
                        Text(
                            text = "Save Greeting Identity",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }
        }

        // =====================================================================
        // DEVICE TAB: OEM Compatibility Checklist
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.DEVICE) {
            oemReport?.let { report ->
                item(key = "comm_oem_diagnostics_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(14.dp)
                            .testTag("comm_oem_diagnostics_card"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Device & Required Permissions",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "${report.manufacturer} ${report.model} · API ${report.sdkInt} (${report.oemFamily})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.height(34.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = onRefreshOemReport
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Refresh Diagnostics",
                                    tint = palette.tealAccentText,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp)
                                        .size(16.dp)
                                )
                            }
                        }

                        Text(
                            text = report.guidanceSummary,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 12.dp)
                                .padding(10.dp)
                        )

                        val nlsBound = report.isNotificationListenerBound
                        val nlsDetached = report.notificationListenerPermissionGranted && !nlsBound
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 12.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .testTag("comm_nls_bound_status"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = when {
                                        nlsBound -> "Notification Binder: Bound & Live"
                                        nlsDetached -> "Notification Binder: Detached (APK update)"
                                        else -> "Notification Binder: Disabled"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = when {
                                        nlsBound -> palette.tealAccentText
                                        nlsDetached -> Color(0xFFD97706)
                                        else -> palette.terracottaAccentText
                                    }
                                )
                                Text(
                                    text = when {
                                        nlsBound -> "isNotificationListenerBound = true"
                                        nlsDetached -> "isNotificationListenerBound = false · Tap Rebind or toggle Notification Access"
                                        else -> "isNotificationListenerBound = false · Enable Notification Access below"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp
                                    ),
                                    color = palette.inkMuted
                                )
                            }
                            if (nlsDetached) {
                                ClayButtonContainer(
                                    modifier = Modifier
                                        .height(34.dp)
                                        .testTag("comm_nls_rebind_button"),
                                    tone = ClayTone.PRIMARY,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = {
                                        val ok = JarvisNotificationListenerService.requestRebindIfPermitted(context)
                                        onRefreshOemReport()
                                        if (!ok) {
                                            onOpenOemPermissionScreen("notification_listener")
                                        }
                                    }
                                ) {
                                    Text(
                                        text = "Rebind",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                            }
                        }

                        report.checks.forEachIndexed { idx, check ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (check.granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = if (check.granted) palette.tealAccentText else palette.terracottaAccentText,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Column {
                                        Text(
                                            text = check.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = palette.ink
                                        )
                                        Text(
                                            text = check.description,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                            color = palette.inkMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (check.granted) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.tealMid.copy(alpha = 0.14f))
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "Ready",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.tealAccentText
                                        )
                                    }
                                } else {
                                    ClayButtonContainer(
                                        modifier = Modifier.height(34.dp),
                                        tone = ClayTone.PRIMARY,
                                        cornerRadius = 11.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { onOpenOemPermissionScreen(check.key) }
                                    ) {
                                        Text(
                                            text = "Fix",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 12.dp)
                                        )
                                    }
                                }
                            }
                            if (idx < report.checks.lastIndex) {
                                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                            }
                        }
                    }
                }
            }

            item(key = "comm_sensor_fusion_device_card") {
                val sensorCaps = remember {
                    DeviceSensorContextSampler.inspectHardwareCapabilities(context.applicationContext)
                }
                val sensorRows = listOf(
                    "Accelerometer (pickup & flat-desk motion)" to sensorCaps.hasAccelerometer,
                    "Proximity Sensor (pocket / face-down)" to sensorCaps.hasProximity,
                    "Ambient Light (dark resting state)" to sensorCaps.hasLight,
                    "Linear Acceleration (movement variance)" to sensorCaps.hasLinearAcceleration,
                    "Step Detector (walking burst hint)" to sensorCaps.hasStepDetector,
                    "OS Telemetry (call, Bluetooth audio, lock)" to true
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp)
                        .testTag("comm_sensor_fusion_device_card"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Sensor-Fused Context Hardware",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    Text(
                        text = "${sensorCaps.activeSensorCount}/5 hardware sensors detected · Sampled strictly in ~360ms bursts on incoming messages",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                    sensorRows.forEachIndexed { idx, (label, ready) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.ink,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (ready) palette.tealMid.copy(alpha = 0.14f) else palette.insetTop
                                    )
                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (ready) "Ready" else "Unavailable",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (ready) palette.tealAccentText else palette.inkMuted
                                )
                            }
                        }
                        if (idx < sensorRows.lastIndex) {
                            HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                        }
                    }
                }
            }

            item(key = "comm_proactive_alarm_device_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp)
                        .testTag("comm_proactive_alarm_device_card"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Proactive Commitment Voice Engine",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Exact Alarm Schedule (Android 14–16)",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = palette.ink
                            )
                            Text(
                                text = if (exactAlarmGranted) {
                                    "On-time RTC_WAKEUP delivery active even in Doze"
                                } else {
                                    "Using WorkManager fallback — allow Exact Alarms for instant timing"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                color = palette.inkMuted
                            )
                        }
                        if (exactAlarmGranted) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.tealMid.copy(alpha = 0.14f))
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "Ready",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.tealAccentText
                                )
                            }
                        } else {
                            ClayButtonContainer(
                                modifier = Modifier.height(34.dp),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            CommitmentReminderScheduler.buildExactAlarmSettingsIntent(context)
                                        )
                                    }
                                }
                            ) {
                                Text(
                                    text = "Allow",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("comm_device_test_voice_reminder_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            coroutineScope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    CommitmentReminderScheduler.schedule5SecondTestReminder(
                                        context.applicationContext
                                    ).second
                                }
                                exactAlarmGranted = CommitmentReminderScheduler.canScheduleExactAlarms(
                                    context.applicationContext
                                )
                                testVoiceStatusBanner = if (outcome == CommitmentScheduleOutcome.EXACT_SCHEDULED) {
                                    "5-second voice test armed (Exact Alarm)."
                                } else {
                                    "5-second voice test armed (Fallback mode)."
                                }
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VolumeUp,
                                contentDescription = "Run 5-second test voice reminder",
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Run 5-Second Test Voice Reminder",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.tealAccentText
                            )
                        }
                    }

                    if (!testVoiceStatusBanner.isNullOrBlank()) {
                        Text(
                            text = testVoiceStatusBanner.orEmpty(),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = palette.tealAccentText
                        )
                    }
                }
            }

            item(key = "comm_device_v25_bond_status") {
                Phase4DeviceBondStatusCard(
                    bondState = bondState,
                    socialReceptivityScore = config.socialReceptivityScore,
                    onResetBond = onResetCompanionBond
                )
            }

            item(key = "comm_device_v3_neurochemistry") {
                Phase4DeviceV3NeurochemistryCard(
                    affectiveState = affectiveState,
                    acousticMood = acousticMood,
                    bioClockPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(),
                    unresolvedImprintCount = unresolvedImprintCount,
                    onResetEmotionState = onResetEmotionState
                )
            }

            item(key = "comm_device_v45_sentient_summary") {
                var v45Summary by remember {
                    mutableStateOf(com.jarvis.assistant.hyperawareness.V45DiagnosticsSummary())
                }
                LaunchedEffect(
                    affectiveState,
                    unresolvedImprintCount,
                    bondState
                ) {
                    v45Summary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val db = JarvisAutonomousDatabase.getInstance(context)
                        val nowMs = System.currentTimeMillis()
                        com.jarvis.assistant.hyperawareness.V45DiagnosticsSummary(
                            approvedSlangCount = runCatching { db.getApprovedSharedSlang(limit = 20).size }.getOrDefault(0),
                            loreCount = runCatching { db.getAllLoreItems().size }.getOrDefault(0),
                            activeStoryArcCount = runCatching { db.getActiveStoryArcs(nowMs).size }.getOrDefault(0),
                            unconsumedDaydreamCount = runCatching { db.getUnconsumedDaydreamSparks(nowMs, limit = 20).size }.getOrDefault(0),
                            activeBetCount = runCatching { if (db.getActiveFriendlyBet() != null) 1 else 0 }.getOrDefault(0),
                            rhythmBucketCount = runCatching { db.getAllRhythmPatterns().size }.getOrDefault(0),
                            mutualGrowthCount = runCatching { db.getAllMutualGrowthEntries().size }.getOrDefault(0),
                            lastPromptEstimatedTokens = com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider.lastComposedContextTokens,
                            wingmanShieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(nowMs),
                            quietCoWorkingActive = com.jarvis.assistant.hyperawareness.QuietCoWorkingMode.isActive,
                            visualCoPresenceMode = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.mode,
                            antiFixItActive = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.currentState.antiFixItMode,
                            lateNightCallActive = com.jarvis.assistant.hyperawareness.LateNightCallPacer.isLateNightWindow(nowMs),
                            subtextContradictionActive = com.jarvis.assistant.hyperawareness.SubtextContradictionEngine.lastAssessment.contradictionDetected
                        )
                    }
                }
                Phase4DeviceV45SentientSummaryCard(summary = v45Summary)
            }

            item(key = "comm_device_phase4_arbitrator") {
                Phase4DeviceArbitratorTelemetryCard(
                    arbitratorState = arbitratorState,
                    voiceAwareness = voiceAwareness,
                    hardwareStatus = acousticHardwareStatus
                )
            }

            item(key = "comm_device_phase4_simulator") {
                Phase4DeviceDryRunSimulatorCard(
                    simResults = phase4SimResults,
                    live5sCountdownSec = live5sTestCountdownSec,
                    onRunAllScenarios = onRunAllPhase4DryRunScenarios,
                    onRunScenario = onRunPhase4DryRunScenario,
                    onTriggerLive5sCompanionTest = onTriggerLive5sCompanionTest
                )
            }

        }

        item { Spacer(Modifier.height(24.dp)) }
        }
    }

    val targetForTimePicker = quickTimePickerTarget
    if (targetForTimePicker != null) {
        val nowMs = System.currentTimeMillis()
        val tonightCal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 20)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowMs + 10L * 60_000L) {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
                set(java.util.Calendar.HOUR_OF_DAY, 9)
            }
        }
        val eveningLabel = if (tonightCal.get(java.util.Calendar.HOUR_OF_DAY) == 20) {
            "Tonight 8:00 PM"
        } else {
            "Tomorrow 9:00 AM"
        }
        val presets = listOf(
            Triple("In 15 mins", nowMs + 15L * 60_000L, "In 15m"),
            Triple("In 30 mins", nowMs + 30L * 60_000L, "In 30m"),
            Triple("In 1 hour", nowMs + 60L * 60_000L, "In 1h"),
            Triple(eveningLabel, tonightCal.timeInMillis, eveningLabel)
        )
        AlertDialog(
            onDismissRequest = { quickTimePickerTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.inkSecondary,
            title = {
                Text(
                    text = "Set Reminder Time",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = targetForTimePicker.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    presets.forEach { (label, triggerMs, hint) ->
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("comm_quick_time_preset_${hint.lowercase(Locale.ROOT).replace(' ', '_')}"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = {
                                val targetId = targetForTimePicker.id
                                quickTimePickerTarget = null
                                coroutineScope.launch {
                                    val updated = withContext(Dispatchers.IO) {
                                        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
                                        val saved = db.updateCommitmentSchedule(targetId, triggerMs, hint)
                                        if (saved != null) {
                                            CommitmentReminderScheduler.scheduleFollowUp(
                                                context = context.applicationContext,
                                                followUp = saved,
                                                config = config
                                            )
                                        }
                                        saved
                                    }
                                    if (updated != null) {
                                        val idx = pendingFollowUps.indexOfFirst { it.id == updated.id }
                                        if (idx >= 0) {
                                            pendingFollowUps[idx] = updated
                                        }
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = "⏰ $label",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.tealAccentText,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { quickTimePickerTarget = null }) {
                    Text("Cancel", color = palette.inkMuted)
                }
            }
        )
    }
}

@Composable
private fun HourStepperChip(
    label: String,
    hour24: Int,
    onChange: (Int) -> Unit
) {
    val palette = JarvisTheme.clay
    val display = String.format(Locale.US, "%02d:00", hour24.coerceIn(0, 23))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
        ClayButtonContainer(
            modifier = Modifier.size(28.dp),
            tone = ClayTone.SOFT,
            cornerRadius = 8.dp,
            enforceMinTouchTarget = false,
            onClick = { onChange((hour24 + 23) % 24) }
        ) {
            Text("-", style = MaterialTheme.typography.labelMedium, color = palette.ink)
        }
        Text(
            text = display,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = palette.ink
        )
        ClayButtonContainer(
            modifier = Modifier.size(28.dp),
            tone = ClayTone.SOFT,
            cornerRadius = 8.dp,
            enforceMinTouchTarget = false,
            onClick = { onChange((hour24 + 1) % 24) }
        ) {
            Text("+", style = MaterialTheme.typography.labelMedium, color = palette.ink)
        }
    }
}

private fun buildLocalizedGreetingPreview(
    localeCode: String,
    assistantName: String,
    addressedOwner: String
): String = when (localeCode) {
    "hi-IN" -> "Namaste, main $assistantName bol raha hoon, $addressedOwner ka personal assistant. Woh abhi busy hain—koi message dena hai toh bata dijiye, main unhe pahuncha dunga."
    "bn-IN" -> "Nomoshkar, ami $assistantName bolchi, $addressedOwner-er personal assistant. Uni ekhon busy achen—bolun ami apnake ki bhabe shahajjo korte pari?"
    else -> "Hello! This is $assistantName, $addressedOwner's personal assistant. They are unavailable right now—how may I help pass along a message?"
}
