package com.jarvis.assistant.ui

import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.hyperawareness.UnifiedMemoryFilter
import com.jarvis.assistant.hyperawareness.UnifiedMemoryTier
import com.jarvis.assistant.ui.components.ChatCameraCaptureModal
import com.jarvis.assistant.ui.components.EaseOutExpo
import com.jarvis.assistant.ui.components.GlassCottonDock
import com.jarvis.assistant.ui.components.JarvisTopHeaderBar
import com.jarvis.assistant.ui.components.MacroConfirmationBottomSheet
import com.jarvis.assistant.ui.components.MacroProgressHudPill
import com.jarvis.assistant.ui.components.ReminderAlertOverlay
import com.jarvis.assistant.ui.components.isReducedMotionEnabled
import com.jarvis.assistant.ui.components.rememberBootIntroPhase
import com.jarvis.assistant.ui.screens.CameraVisionScreen
import com.jarvis.assistant.ui.screens.ChatScreen
import com.jarvis.assistant.ui.screens.HomeHubScreen
import com.jarvis.assistant.ui.screens.LiveVoiceScreen
import com.jarvis.assistant.autoreply.CommitmentReminderScheduler
import com.jarvis.assistant.ui.sheets.AutonomousCommSheet
import com.jarvis.assistant.ui.sheets.ContactsSheet
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.sheets.HistoryDrawerContent
import com.jarvis.assistant.ui.sheets.MemoryAndGuidesSheet
import com.jarvis.assistant.ui.sheets.RemindersSheet
import com.jarvis.assistant.ui.sheets.SecuritySentinelSheet
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.sheets.UndoDeleteSessionBanner
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeOverlay
import com.jarvis.assistant.ui.onboarding.WelcomeGateState
import com.jarvis.assistant.studio.ExecutiveStudioController
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.cottonCanvasBackground
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisApp(
    viewModel: JarvisMainViewModel,
    onRequestRuntimePermissions: () -> Unit,
    onRequestScreenShare: () -> Unit,
    onLaunchBackupExport: () -> Unit,
    onLaunchBackupImport: () -> Unit,
    onLaunchContactsImport: () -> Unit = {},
    onMoveToBackground: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val activeSheet by viewModel.activeSheet.collectAsStateWithLifecycle()
    val liveState by viewModel.liveState.collectAsStateWithLifecycle()
    val audioLevelState = viewModel.audioLevelFlow.collectAsStateWithLifecycle()
    val isTorchOn by viewModel.isTorchOn.collectAsStateWithLifecycle()
    val cameraLensFacingFront by viewModel.cameraLensFacingFront.collectAsStateWithLifecycle()
    val cameraSwitchNotice by viewModel.cameraSwitchNotice.collectAsStateWithLifecycle()
    val apiKeyValidationStatus by viewModel.apiKeyValidationStatus.collectAsStateWithLifecycle()
    val isValidatingApiKey by viewModel.isValidatingApiKey.collectAsStateWithLifecycle()
    val reminderPermissionHealth by viewModel.reminderPermissionHealth.collectAsStateWithLifecycle()
    val isNetworkOnline by viewModel.isNetworkOnline.collectAsStateWithLifecycle()
    val chatSessions by viewModel.chatSessions.collectAsStateWithLifecycle()
    val filteredHistorySessions by viewModel.filteredHistorySessions.collectAsStateWithLifecycle()
    val historySearchQuery by viewModel.historySearchQuery.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val activeSessionMessages by viewModel.activeSessionMessages.collectAsStateWithLifecycle()
    val activeSessionSegments by viewModel.activeSessionSegments.collectAsStateWithLifecycle()
    val latestReplySession by viewModel.latestReplySession.collectAsStateWithLifecycle()
    val pendingUndoDelete by viewModel.pendingUndoDelete.collectAsStateWithLifecycle()
    val isChatStreaming by viewModel.isChatStreaming.collectAsStateWithLifecycle()
    val streamingDraft by viewModel.streamingAssistantDraft.collectAsStateWithLifecycle()
    val chatErrorState by viewModel.chatErrorState.collectAsStateWithLifecycle()
    val resolvedModelsState by viewModel.resolvedModelsState.collectAsStateWithLifecycle()
    val modelRuntimeState by viewModel.modelRuntimeState.collectAsStateWithLifecycle()
    val pendingImage by viewModel.pendingImageBase64.collectAsStateWithLifecycle()
    val pendingAttachment by viewModel.pendingAttachment.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val guides by viewModel.navigationGuides.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val aliases by viewModel.contactAliases.collectAsStateWithLifecycle()
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val ringingReminders by viewModel.ringingReminders.collectAsStateWithLifecycle()
    val companionStatus by viewModel.companionStatus.collectAsStateWithLifecycle()
    val screenVisionState by viewModel.screenVisionState.collectAsStateWithLifecycle()
    val screenVisionGateState by viewModel.screenVisionGateState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionsHealth.collectAsStateWithLifecycle()
    val autoReplyConfig by viewModel.autoReplyConfig.collectAsStateWithLifecycle()
    val incomingChats by viewModel.recentIncomingChats.collectAsStateWithLifecycle()
    val autoReplyHistoryState by viewModel.autoReplyHistoryState.collectAsStateWithLifecycle()
    val unbriefedAutoReplySummary by viewModel.unbriefedAutoReplySummary.collectAsStateWithLifecycle()
    val autonomousCommInitialTab by viewModel.autonomousCommInitialTab.collectAsStateWithLifecycle()
    val showAccessibilityDisclosure by viewModel.showAccessibilityDisclosure.collectAsStateWithLifecycle()
    val eyeFreeVoiceModeEnabled by viewModel.eyeFreeVoiceModeEnabled.collectAsStateWithLifecycle()
    val learnedAppHintsCount by viewModel.learnedAppHintsCount.collectAsStateWithLifecycle()
    val oemCompatibilityReport by viewModel.oemCompatibilityReport.collectAsStateWithLifecycle()
    val zeroTouchTunnelSnapshot by viewModel.zeroTouchTunnelSnapshot.collectAsStateWithLifecycle()
    val lastExportedPcBundle by viewModel.lastExportedPcBundle.collectAsStateWithLifecycle()
    val statusToast by viewModel.statusToast.collectAsStateWithLifecycle()
    val macroState by viewModel.macroState.collectAsStateWithLifecycle()
    val macroConfirmationFocusNonce by viewModel.macroConfirmationFocusNonce.collectAsStateWithLifecycle()
    val unifiedMemories by viewModel.unifiedMemories.collectAsStateWithLifecycle()
    val memoryBankInitialFilter by viewModel.memoryBankInitialFilter.collectAsStateWithLifecycle()
    val liveVoiceAwareness by viewModel.liveVoiceAwareness.collectAsStateWithLifecycle()
    val arbitratorState by viewModel.arbitratorState.collectAsStateWithLifecycle()
    val acousticHardwareStatus by viewModel.acousticHardwareStatus.collectAsStateWithLifecycle()
    val bondState by viewModel.bondState.collectAsStateWithLifecycle()
    val affectiveState by viewModel.affectiveState.collectAsStateWithLifecycle()
    val acousticMoodSnapshot by viewModel.acousticMoodSnapshot.collectAsStateWithLifecycle()
    val unresolvedImprintCount by viewModel.unresolvedImprintCount.collectAsStateWithLifecycle()
    val activeBriefingDigest by viewModel.activeBriefingDigest.collectAsStateWithLifecycle()
    val live5sTestCountdownSec by viewModel.live5sTestCountdownSec.collectAsStateWithLifecycle()
    val companionDisplayName by viewModel.companionDisplayName.collectAsStateWithLifecycle()
    val simulatedBioClockPreset by viewModel.simulatedBioClockPreset.collectAsStateWithLifecycle()
    val v5DiagnosticsSummary by viewModel.v5DiagnosticsSummary.collectAsStateWithLifecycle()
    val lastTurnDiagnostics by viewModel.lastTurnDiagnostics.collectAsStateWithLifecycle()
    val pipelineDiagnosticErrors by viewModel.pipelineDiagnosticErrors.collectAsStateWithLifecycle()
    val pcAutomationLabSnapshot by viewModel.pcAutomationLabSnapshot.collectAsStateWithLifecycle()
    val thinkDeeperMode by viewModel.thinkDeeperMode.collectAsStateWithLifecycle()
    val silentHoldState by viewModel.silentHoldState.collectAsStateWithLifecycle()
    val proactiveFollowUpState by viewModel.proactiveFollowUpState.collectAsStateWithLifecycle()
    val latestStudioCard by ExecutiveStudioController.latestCard.collectAsStateWithLifecycle()
    val welcomeGateState by viewModel.welcomeGateState.collectAsStateWithLifecycle()
    val settingsFocusTarget by viewModel.settingsFocusTarget.collectAsStateWithLifecycle()
    val manualQuickGuideOpen by viewModel.manualQuickGuideOpen.collectAsStateWithLifecycle()

    // Single synchronized cold-launch 4-beat boot choreography + studio sound + haptics
    val bootIntroPhase = rememberBootIntroPhase()

    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    var showChatCameraOverlay by rememberSaveable { mutableStateOf(false) }
    var chatGalleryPickerNonce by remember { mutableIntStateOf(0) }
    var suppressMacroConfirmSheetForStepId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(macroConfirmationFocusNonce, macroState.pendingConfirmation?.stepId) {
        if (macroConfirmationFocusNonce > 0) {
            suppressMacroConfirmSheetForStepId = null
        }
    }
    val pagerState = rememberPagerState(
        initialPage = if (selectedTab == MainTab.CHAT) 1 else 0,
        pageCount = { 2 }
    )

    LaunchedEffect(selectedTab) {
        if (selectedTab != MainTab.CHAT && showChatCameraOverlay) {
            showChatCameraOverlay = false
        }
    }

    val visibleSessionsCount = remember(chatSessions, pendingUndoDelete) {
        chatSessions.count { it.id != pendingUndoDelete?.session?.id }
    }
    val pinnedSessionsCount = remember(chatSessions, pendingUndoDelete) {
        chatSessions.count { it.id != pendingUndoDelete?.session?.id && it.isPinned }
    }
    val unpinnedSessionsCount = (visibleSessionsCount - pinnedSessionsCount).coerceAtLeast(0)

    // Route ActiveModalSheet.HISTORY directly to the smooth Left Slide-Out History Drawer
    // Launch drawerState.open() on drawerScope so viewModel.dismissSheet() never cancels the open animation
    LaunchedEffect(activeSheet) {
        if (activeSheet == ActiveModalSheet.HISTORY) {
            drawerScope.launch { drawerState.open() }
            viewModel.dismissSheet()
        } else if (activeSheet == ActiveModalSheet.AUTONOMOUS_COMM) {
            viewModel.refreshV3AffectiveDiagnostics()
        } else if (activeSheet == ActiveModalSheet.DEVELOPER_VAULT) {
            viewModel.refreshV3AffectiveDiagnostics()
            viewModel.refreshV5Diagnostics()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshV3AffectiveDiagnostics()
    }

    // Sync selectedTab -> pagerState when dock tabs are clicked
    LaunchedEffect(selectedTab) {
        snackbarHostState.currentSnackbarData?.dismiss()
        when (selectedTab) {
            MainTab.HOME -> if (pagerState.currentPage != 0) pagerState.scrollToPage(0)
            MainTab.CHAT -> if (pagerState.currentPage != 1) pagerState.scrollToPage(1)
            else -> Unit
        }
    }

    // Sync user swipe on HorizontalPager -> selectedTab
    LaunchedEffect(pagerState.settledPage, pagerState.isScrollInProgress) {
        if (!pagerState.isScrollInProgress && (selectedTab == MainTab.HOME || selectedTab == MainTab.CHAT)) {
            val targetTab = if (pagerState.settledPage == 1) MainTab.CHAT else MainTab.HOME
            if (selectedTab != targetTab) {
                viewModel.selectTab(targetTab)
            }
        }
    }

    LaunchedEffect(statusToast) {
        val msg = statusToast
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    // Predictive Back handling: Drawer -> Sheet -> Home -> Background Live Voice
    BackHandler(
        enabled = drawerState.isOpen ||
            activeSheet != ActiveModalSheet.NONE ||
            selectedTab != MainTab.HOME ||
            liveState.isActive ||
            liveState.screenVisionActive
    ) {
        when {
            drawerState.isOpen -> drawerScope.launch { drawerState.close() }
            activeSheet != ActiveModalSheet.NONE -> viewModel.dismissSheet()
            selectedTab != MainTab.HOME -> viewModel.selectTab(MainTab.HOME)
            liveState.isActive || liveState.screenVisionActive -> onMoveToBackground()
        }
    }

    JarvisClayTheme(themeMode = settings.themeMode.wireValue) {
        val palette = JarvisTheme.clay
        val view = LocalView.current
        val appContext = LocalContext.current

        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                val insetsController = WindowCompat.getInsetsController(window, view)
                val useDarkStatusIcons = !palette.isDark &&
                    selectedTab != MainTab.CAMERA &&
                    !showChatCameraOverlay
                insetsController.isAppearanceLightStatusBars = useDarkStatusIcons
                insetsController.isAppearanceLightNavigationBars = useDarkStatusIcons
            }
        }

        val isPagerWorkspace = selectedTab == MainTab.HOME || selectedTab == MainTab.CHAT
        val showWelcomeOverlay = manualQuickGuideOpen || welcomeGateState == WelcomeGateState.SHOW
        val reducedMotion = remember(appContext) { isReducedMotionEnabled(appContext) }
        val supportsRuntimeBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !reducedMotion
        val targetBlurDp = if (showWelcomeOverlay && supportsRuntimeBlur) 14.dp else 0.dp
        val blurDp by animateDpAsState(
            targetValue = targetBlurDp,
            animationSpec = if (reducedMotion) snap() else tween(durationMillis = 260),
            label = "welcomeBackdropBlur"
        )
        val backdropBlurModifier = if (supportsRuntimeBlur && blurDp > 0.dp) {
            Modifier.blur(radius = blurDp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
        } else {
            Modifier
        }

        Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .then(backdropBlurModifier)
        ) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = isPagerWorkspace &&
                (pagerState.currentPage == 0 || drawerState.isOpen) &&
                activeSheet == ActiveModalSheet.NONE &&
                !showChatCameraOverlay &&
                !showWelcomeOverlay,
            scrimColor = if (palette.isDark) Color(0xA6080605) else Color(0x5A342618),
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.testTag("history_drawer_sheet"),
                    drawerContainerColor = palette.canvas,
                    drawerContentColor = palette.ink,
                    drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                    windowInsets = WindowInsets(0, 0, 0, 0)
                ) {
                    HistoryDrawerContent(
                        sessions = filteredHistorySessions,
                        allSessionsCount = visibleSessionsCount,
                        unpinnedCount = unpinnedSessionsCount,
                        pinnedCount = pinnedSessionsCount,
                        activeSessionId = activeSessionId,
                        searchQuery = historySearchQuery,
                        onSearchQueryChange = viewModel::setHistorySearchQuery,
                        onNewChat = { viewModel.startNewChat(navigateToChat = true) },
                        onOpenSession = { sid -> viewModel.openSession(sid, navigateToChat = true) },
                        onTogglePin = viewModel::togglePinSession,
                        onRenameSession = viewModel::renameSession,
                        onDeleteSession = viewModel::requestDeleteSessionWithUndo,
                        onDeleteAllUnpinned = viewModel::deleteAllUnpinnedSessions,
                        onClearAllHistory = viewModel::clearAllChatHistory,
                        onCloseDrawer = { drawerScope.launch { drawerState.close() } }
                    )
                }
            }
        ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .cottonCanvasBackground(palette)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {

                AnimatedContent(
                    targetState = isPagerWorkspace to selectedTab,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    contentKey = { (isWorkspace, tab) -> if (isWorkspace) "WORKSPACE_PAGER" else tab.name },
                    label = "jarvisMainTabTransition",
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { (isWorkspace, tab) ->
                    if (isWorkspace) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            JarvisTopHeaderBar(
                                selectedTab = selectedTab,
                                pendingRemindersCount = reminders.count { !it.completed },
                                onNavigateHome = { viewModel.selectTab(MainTab.HOME) },
                                onToggleTheme = viewModel::toggleLightDarkTheme,
                                onOpenSheet = viewModel::openSheet,
                                bootIntroPhase = bootIntroPhase,
                                onOpenHistoryDrawer = {
                                    viewModel.dismissSheet()
                                    drawerScope.launch { drawerState.open() }
                                },
                                companionName = companionDisplayName,
                                currentPage = pagerState.currentPage,
                                onBrandHeaderTap = {
                                    if (selectedTab == MainTab.HOME && pagerState.currentPage == 0) {
                                        viewModel.onHomeLogoTapForDevVault()
                                    } else {
                                        viewModel.selectTab(MainTab.HOME)
                                    }
                                }
                            )

                            val handoffRuntime = remember(appContext) {
                                com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                            }
                            val handoffState by handoffRuntime.state.collectAsStateWithLifecycle()
                            val pendingApproval = handoffState.pendingPcApproval
                            val microPillVisible = liveState.isActive ||
                                pendingApproval != null ||
                                handoffState.lastPcJobEvent?.status in setOf("RUNNING", "PAUSED_FOR_APPROVAL")
                            val microPillStatus = when {
                                pendingApproval != null -> pendingApproval.summary
                                handoffState.lastPcJobEvent?.status == "PAUSED_FOR_APPROVAL" ->
                                    handoffState.lastPcJobEvent?.summary.orEmpty()
                                liveState.activeToolStatus.isNotBlank() -> liveState.activeToolStatus
                                liveState.isMuted -> "Mic muted"
                                liveState.isActive -> "Listening"
                                else -> ""
                            }
                            com.jarvis.assistant.ui.components.JovinMicroPill(
                                visible = microPillVisible,
                                audioRouteBadge = lastTurnDiagnostics.audioOutputRoute,
                                statusLabel = microPillStatus,
                                awaitingApproval = pendingApproval != null,
                                onApprove = {
                                    handoffRuntime.resolveLatestPendingApproval("yes")
                                },
                                onStop = {
                                    if (pendingApproval != null) {
                                        handoffRuntime.resolveLatestPendingApproval("no")
                                    }
                                    val jobId = handoffState.lastPcJobEvent?.jobId.orEmpty()
                                    if (jobId.isNotBlank()) {
                                        handoffRuntime.requestPcJobRpc(
                                            "cancel_job",
                                            org.json.JSONObject().put("job_id", jobId)
                                        )
                                    }
                                    com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot("micro_pill_stop")
                                    if (liveState.isActive) {
                                        viewModel.stopLiveSession()
                                    }
                                }
                            )

                            HorizontalPager(
                                state = pagerState,
                                beyondViewportPageCount = 0,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            ) { page ->
                                if (page == 0) {
                                    val nowMs = System.currentTimeMillis()
                                    val missedCount = reminders.count {
                                        val due = it.dueAtMs ?: 0L
                                        !it.completed && due in 1L until nowMs
                                    }
                                    HomeHubScreen(
                                        settings = settings,
                                        userName = autoReplyConfig.formattedUserTitle,
                                    permissions = permissions,
                                    liveState = liveState,
                                    audioLevelState = audioLevelState,
                                    companionStatus = companionStatus,
                                    screenVisionState = screenVisionState,
                                    pendingRemindersCount = reminders.count { !it.completed },
                                    missedRemindersCount = missedCount,
                                    nextReminderLabel = reminders
                                        .filter { !it.completed }
                                        .sortedBy { rem ->
                                            val due = rem.dueAtMs ?: 0L
                                            if (due > 0L) due else Long.MAX_VALUE
                                        }
                                        .firstOrNull()
                                        ?.title,
                                    memoriesCount = unifiedMemories.size.coerceAtLeast(memories.size),
                                    contactsCount = contacts.size,
                                    onOrbTap = {
                                        if (!permissions.recordAudio) {
                                            onRequestRuntimePermissions()
                                        } else if (liveState.isActive && liveState.isMuted) {
                                            viewModel.toggleLiveMute()
                                        } else if (liveState.isActive) {
                                            viewModel.stopLiveSession()
                                        } else {
                                            viewModel.startLiveSession(withCamera = false)
                                        }
                                    },
                                    onToggleAllTimeVoice = {
                                        viewModel.setAllTimeBgVoice(
                                            enabled = !settings.allTimeBgVoice,
                                            onMissingMicPermission = onRequestRuntimePermissions
                                        )
                                    },
                                    onSelectTab = viewModel::selectTab,
                                    onOpenSheet = viewModel::openSheet,
                                    onQuickPrompt = { prompt ->
                                        viewModel.startNewChat(navigateToChat = true)
                                        viewModel.sendChatMessage(prompt)
                                    },
                                    bootIntroPhase = bootIntroPhase,
                                    latestReplySession = latestReplySession,
                                    onOpenSession = { sid -> viewModel.openSession(sid, navigateToChat = true) },
                                    unbriefedAutoReplySummary = unbriefedAutoReplySummary,
                                    onOpenAutoReplyMsgs = viewModel::openAutonomousCommMsgs,
                                    onToggleLiveMute = viewModel::toggleLiveMute,
                                    activeBriefingDigest = activeBriefingDigest,
                                    onSpeakBriefingAgain = viewModel::speakBriefingDigestAgain,
                                    onMarkBriefingBriefed = viewModel::markBriefingDigestBriefed,
                                    affectiveState = affectiveState,
                                    bondStage = bondState.effectiveStageAt(
                                        nowMs = nowMs,
                                        socialReceptivityScore = autoReplyConfig.socialReceptivityScore
                                    ),
                                    onRequestAccessibilityWithDisclosure = viewModel::requestOpenAccessibilitySettings
                                )
                            } else {
                                val resolvedChatHeaderTitle = remember(activeSession) {
                                    val s = activeSession
                                    if (s != null && s.isDailyLiveHub && !s.isTitleCustom && s.dayKey.isNotBlank()) {
                                        com.jarvis.assistant.data.SessionTitleGenerator.formatDailyHubDisplayTitle(s.dayKey)
                                    } else {
                                        s?.title
                                    }
                                }
                                ChatScreen(
                                    messages = activeSessionMessages,
                                    isStreaming = isChatStreaming,
                                    streamingDraft = streamingDraft,
                                    hasPendingImage = pendingImage != null || pendingAttachment != null,
                                    pendingAttachment = pendingAttachment,
                                    isOnline = isNetworkOnline,
                                    hasGeminiApiKey = settings.hasGeminiApiKey,
                                    onSendMessage = viewModel::sendChatMessage,
                                    onStopGenerating = viewModel::stopChatGeneration,
                                    onAttachImageBase64 = viewModel::attachImageBase64,
                                    onAttachPendingAttachment = viewModel::attachPendingAttachment,
                                    onEditUserMessage = viewModel::editUserMessage,
                                    onRetryAiMessage = viewModel::retryAiMessage,
                                    onSpeakMessage = viewModel::speakReply,
                                    onClearHistory = viewModel::clearVisibleChat,
                                    onClearPendingImage = viewModel::clearPendingAttachment,
                                    onOpenCameraTab = { viewModel.selectTab(MainTab.CAMERA) },
                                    onOpenCallTab = { viewModel.selectTab(MainTab.CALL) },
                                    onOpenSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                                    onCopiedFeedback = { viewModel.showToast("Copied to clipboard.") },
                                    activeSessionTitle = resolvedChatHeaderTitle,
                                    onOpenHistoryDrawer = { drawerScope.launch { drawerState.open() } },
                                    onStartNewChat = { viewModel.startNewChat(navigateToChat = true) },
                                    onOpenInChatCamera = { showChatCameraOverlay = true },
                                    externalGalleryPickerTrigger = chatGalleryPickerNonce,
                                    onExternalGalleryPickerConsumed = { chatGalleryPickerNonce = 0 },
                                    sessionSegments = activeSessionSegments,
                                    chatErrorState = chatErrorState,
                                    onRetryChatError = viewModel::retryLastChatError,
                                    onDismissChatError = viewModel::dismissChatError,
                                    thinkDeeperMode = thinkDeeperMode,
                                    onTapThinkDeeper = viewModel::onTapThinkDeeper,
                                    onLongPressThinkDeeper = viewModel::onLongPressThinkDeeper,
                                    studioPreviewCard = latestStudioCard,
                                    onSwitchStudioTheme = { nextTheme ->
                                        val deckId = latestStudioCard?.artifactId ?: return@ChatScreen
                                        drawerScope.launch {
                                            val (_, msg) = ExecutiveStudioController.editPresentation(
                                                context = appContext,
                                                deckId = deckId,
                                                edits = org.json.JSONObject().put("theme", nextTheme)
                                            )
                                            viewModel.showToast(msg)
                                        }
                                    },
                                    onExportStudioPdf = {
                                        val path = latestStudioCard?.pcFilePath.orEmpty()
                                        if (path.isNotBlank()) {
                                            drawerScope.launch {
                                                val (_, msg) = ExecutiveStudioController.exportArtifactToPdf(appContext, path)
                                                viewModel.showToast(msg)
                                            }
                                        }
                                    },
                                    onDismissStudioPreview = ExecutiveStudioController::clearPreview
                                )
                            }
                        }
                    }
                } else if (tab == MainTab.CALL) {
                    LiveVoiceScreen(
                        liveState = liveState,
                        screenVisionState = screenVisionState,
                        language = settings.language,
                        audioLevelState = audioLevelState,
                        onStartLive = {
                            if (!permissions.recordAudio) {
                                onRequestRuntimePermissions()
                            } else {
                                viewModel.startLiveSession(withCamera = false)
                            }
                        },
                        onStopLive = viewModel::stopLiveSession,
                        onToggleMute = viewModel::toggleLiveMute,
                        onToggleCaptions = viewModel::toggleLiveCaptions,
                        onToggleScreenVision = {
                            if (liveState.screenVisionActive) {
                                viewModel.stopScreenVision()
                            } else {
                                onRequestScreenShare()
                            }
                        },
                        onSwitchToCamera = { viewModel.selectTab(MainTab.CAMERA) },
                        onMinimize = { viewModel.selectTab(MainTab.HOME) },
                        onExitToHome = {
                            viewModel.stopLiveSession()
                            viewModel.selectTab(MainTab.HOME)
                        },
                        onOpenSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                        screenVisionGateState = screenVisionGateState,
                        onToggleIncognito = viewModel::toggleIncognitoLive,
                        voiceAwareness = liveVoiceAwareness,
                        onResumeFromHold = viewModel::resumeLiveFromHoldOrAmbient,
                        affectiveState = affectiveState,
                        bondStage = bondState.effectiveStageAt(
                            nowMs = System.currentTimeMillis(),
                            socialReceptivityScore = autoReplyConfig.socialReceptivityScore
                        ),
                        silentHoldState = silentHoldState,
                        proactiveFollowUpState = proactiveFollowUpState
                    )
                } else {
                    CameraVisionScreen(
                        hasCameraPermission = permissions.camera,
                        liveState = liveState,
                        isTorchOn = isTorchOn,
                        useFrontCamera = cameraLensFacingFront,
                        cameraSwitchNotice = cameraSwitchNotice,
                        cameraController = viewModel.cameraVisionController,
                        onRequestCameraPermission = onRequestRuntimePermissions,
                        onFrameForGemini = viewModel::onCameraFrameCaptured,
                        onToggleLiveVision = {
                            if (liveState.isActive) {
                                viewModel.stopLiveSession()
                            } else if (!permissions.recordAudio || !permissions.camera) {
                                onRequestRuntimePermissions()
                            } else {
                                viewModel.startLiveSession(withCamera = true)
                            }
                        },
                        onToggleTorch = {
                            val (_, msg) = viewModel.torchController.toggle()
                            viewModel.showToast(msg)
                        },
                        onFlipCamera = viewModel::flipCameraLens,
                        onToggleMute = viewModel::toggleLiveMute,
                        onCloseCamera = {
                            if (isTorchOn) {
                                viewModel.torchController.setTorch(false)
                            }
                            if (liveState.isActive) {
                                viewModel.stopLiveSession()
                            }
                            viewModel.selectTab(MainTab.HOME)
                        },
                        onExitToHome = {
                            if (isTorchOn) {
                                viewModel.torchController.setTorch(false)
                            }
                            viewModel.stopLiveSession()
                            viewModel.selectTab(MainTab.HOME)
                        },
                        onCaptureSnapshotToChat = viewModel::captureSnapshotToChat,
                        onToggleIncognito = viewModel::toggleIncognitoLive
                    )
                }
            }
            }

            // Non-blocking Floating Reminder Alert + Missed Notice Overlay
            if (activeSheet != ActiveModalSheet.REMINDERS) {
                val nowAlertMs = System.currentTimeMillis()
                val missedList = reminders.filter {
                    val due = it.dueAtMs ?: 0L
                    !it.completed && due in 1L until nowAlertMs
                }
                ReminderAlertOverlay(
                    ringingReminders = ringingReminders,
                    missedCount = missedList.size,
                    firstMissedTitle = missedList.firstOrNull()?.title,
                    onCompleteReminder = viewModel::toggleReminder,
                    onSnoozeReminder = viewModel::snoozeReminder,
                    onDismissRinging = viewModel::dismissRingingReminder,
                    onClearMissed = viewModel::clearMissedReminders,
                    onOpenReminders = { viewModel.openSheet(ActiveModalSheet.REMINDERS) },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            // Phase 2 Sequential Macro Agent Live Progress HUD Pill (non-blocking, zero system overlay)
            MacroProgressHudPill(
                macroState = macroState,
                onTogglePause = viewModel::toggleMacroPause,
                onCancelAll = { viewModel.cancelActiveMacro("Cancelled from HUD") },
                onOpenConfirmation = { suppressMacroConfirmSheetForStepId = null },
                onDismissTerminal = viewModel::dismissMacroBanner,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            // Floating 4-Tab Sculpted Cotton Dock (hidden in fullscreen CameraVisionScreen, In-Chat Camera overlay & during Stage 1/2 intro)
            AnimatedVisibility(
                visible = selectedTab != MainTab.CAMERA &&
                    !showChatCameraOverlay &&
                    bootIntroPhase.isSecondaryUiVisible,
                enter = fadeIn(tween(320, easing = EaseOutExpo)) +
                    slideInVertically(tween(320, easing = EaseOutExpo)) { it / 2 },
                exit = fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                GlassCottonDock(
                    selectedTab = selectedTab,
                    isLiveCallActive = liveState.isActive,
                    onTabSelected = viewModel::selectTab
                )
            }

            // Dedicated Full-Screen Reminders Page Overlay matching RemindersPage.tsx on Mobile
            AnimatedVisibility(
                visible = activeSheet == ActiveModalSheet.REMINDERS,
                enter = fadeIn(tween(220, easing = EaseOutExpo)) +
                    slideInVertically(tween(260, easing = EaseOutExpo)) { it / 8 },
                exit = fadeOut(tween(180)) +
                    slideOutVertically(tween(220)) { it / 8 },
                modifier = Modifier.fillMaxSize()
            ) {
                RemindersSheet(
                    reminders = reminders,
                    batteryOptimizationIgnored = permissions.batteryOptimizationIgnored,
                    permissionHealth = reminderPermissionHealth,
                    onRequestExactAlarms = viewModel::openExactAlarmSettings,
                    onRequestNotifications = viewModel::openReminderNotificationSettings,
                    onRequestBatteryUnrestricted = viewModel::openBatteryOptimizationSettings,
                    onRequestDndPolicy = viewModel::openDndPolicySettings,
                    onDismiss = viewModel::dismissSheet,
                    onAddReminder = { title, notes, dueAtMs -> viewModel.addReminder(title, notes, dueAtMs) },
                    onUpdateReminder = viewModel::updateReminder,
                    onSaveReminder = viewModel::saveReminder,
                    onToggleReminder = viewModel::toggleReminder,
                    onTogglePauseReminder = viewModel::togglePauseReminder,
                    onSnoozeReminder = viewModel::snoozeReminder,
                    onClearMissed = viewModel::clearMissedReminders,
                    onDeleteReminder = viewModel::deleteReminder,
                    onRestoreReminder = viewModel::restoreDeletedReminder
                )
            }

            // True Full-Screen Edge-to-Edge In-Chat Camera Capture Overlay (shares MainActivity WindowInsets cleanly)
            if (showChatCameraOverlay) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ChatCameraCaptureModal(
                        isOpen = true,
                        hasCustomApiKey = settings.hasGeminiApiKey,
                        onClose = { showChatCameraOverlay = false },
                        onAttachMedia = { attachment ->
                            JarvisHaptics.perform(appContext, HapticStyle.SUCCESS)
                            viewModel.attachPendingAttachment(attachment)
                        },
                        onPickFromGallery = {
                            showChatCameraOverlay = false
                            chatGalleryPickerNonce++
                        },
                        renderAsFullscreenOverlay = true
                    )
                }
            }

            // 4-second Undo Snackbar for deleted chat sessions anchored cleanly above bottom dock
            UndoDeleteSessionBanner(
                pendingDelete = pendingUndoDelete,
                onUndo = viewModel::undoPendingDelete,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (selectedTab == MainTab.CAMERA) 24.dp else 108.dp)
            )

            // Sculpted 3D Clay Status Banner matching the Home Hub theme (replaces generic dark Material 3 Snackbar)
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp)
            ) { snackbarData ->
                val msgText = snackbarData.visuals.message
                val isErrorOrWarning = msgText.contains("fail", ignoreCase = true) ||
                    msgText.contains("unable", ignoreCase = true) ||
                    msgText.contains("invalid", ignoreCase = true) ||
                    msgText.contains("error", ignoreCase = true) ||
                    msgText.contains("could not", ignoreCase = true) ||
                    msgText.contains("canceled", ignoreCase = true) ||
                    msgText.contains("OFF", ignoreCase = false)
                val accentColor = if (isErrorOrWarning) palette.terracottaAccentText else palette.tealAccentText

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .claySurface(palette, cornerRadius = 20.dp, elevationDp = 5.dp)
                        .border(
                            width = 1.dp,
                            color = accentColor.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 11.dp)
                        .testTag("jarvis_clay_status_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isErrorOrWarning) Icons.Filled.Info else Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = msgText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 18.sp
                        ),
                        color = palette.ink,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Sculpted Modal Bottom Sheets (all sheets except History Drawer & dedicated full-screen Reminders)
            if (activeSheet != ActiveModalSheet.NONE &&
                activeSheet != ActiveModalSheet.REMINDERS &&
                activeSheet != ActiveModalSheet.HISTORY
            ) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = viewModel::dismissSheet,
                    sheetState = sheetState,
                    containerColor = if (palette.isDark) Color(0xFC211C18) else Color(0xFFFAF7F1),
                    contentColor = palette.ink,
                    scrimColor = if (palette.isDark) Color(0x99080605) else Color(0x66261C12),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                ) {
                    when (activeSheet) {
                        ActiveModalSheet.SETTINGS -> SettingsSheet(
                            settings = settings,
                            companionStatus = companionStatus,
                            permissions = permissions,
                            apiKeyValidationStatus = apiKeyValidationStatus,
                            isValidatingApiKey = isValidatingApiKey,
                            memories = memories,
                            guides = guides,
                            chatsCount = visibleSessionsCount,
                            contactsCount = contacts.size,
                            screenShareActive = screenVisionState.active || permissions.screenShareRunning,
                            zeroTouchTunnelSnapshot = zeroTouchTunnelSnapshot,
                            lastExportedPcBundle = lastExportedPcBundle,
                            onDismiss = viewModel::dismissSheet,
                            onOpenSubSheet = viewModel::openSheet,
                            onUpdateSettings = { transform -> viewModel.settingsStore.update(transform) },
                            onToggleAllTimeBgVoice = { enabled ->
                                viewModel.setAllTimeBgVoice(
                                    enabled = enabled,
                                    onMissingMicPermission = onRequestRuntimePermissions
                                )
                            },
                            eyeFreeVoiceModeEnabled = eyeFreeVoiceModeEnabled,
                            onToggleEyeFreeVoiceMode = viewModel::setEyeFreeVoiceModeEnabled,
                            learnedAppHintsCount = learnedAppHintsCount,
                            onClearLearnedAppHints = viewModel::clearLearnedAppHints,
                            onSaveApiKey = viewModel::saveGeminiApiKey,
                            onTestVoice = { viewModel.previewVoiceEngine() },
                            onPreviewVoiceEngine = viewModel::previewVoiceEngine,
                            onSelectVoiceEngine = viewModel::setVoiceEngine,
                            onAddMemory = viewModel::addMemory,
                            onUpdateMemory = viewModel::updateMemory,
                            onDeleteMemory = viewModel::deleteMemory,
                            onClearAllMemories = viewModel::clearAllMemories,
                            onAddGuide = viewModel::addNavigationGuide,
                            onUpdateGuide = viewModel::updateNavigationGuide,
                            onDeleteGuide = viewModel::deleteNavigationGuide,
                            onToggleScreenShare = { start ->
                                if (start) onRequestScreenShare() else viewModel.stopScreenVision()
                            },
                            onRequestFullScreenShare = onRequestScreenShare,
                            onExportBackupFile = onLaunchBackupExport,
                            onImportBackupFile = onLaunchBackupImport,
                            onCopyBackupJson = {
                                viewModel.showToast("Backup JSON copied to clipboard.")
                                viewModel.buildBackupJsonForClipboard()
                            },
                            onImportBackupJson = viewModel::importBackupFromClipboard,
                            onResetAllData = viewModel::resetAllAppData,
                            unpinnedSessionsCount = unpinnedSessionsCount,
                            pinnedSessionsCount = pinnedSessionsCount,
                            onDeleteAllUnpinnedChats = viewModel::deleteAllUnpinnedSessions,
                            onClearAllChatHistory = viewModel::clearAllChatHistory,
                            onPairPcFromQrOrPaste = viewModel::pairPcFromQrOrPaste,
                            onPairPcManual = { wssOrUri, tok, pin, cb ->
                                viewModel.pairPcManual(wssOrUri, tok, pin, onResult = cb)
                            },
                            onUnpairPcTunnel = viewModel::unpairPcTunnel,
                            onExportOfflinePcBundle = viewModel::exportOfflinePcDaemonBundle,
                            onShareExportedPcBundle = viewModel::shareExportedPcDaemonBundle,
                            onRequestRuntimePermissions = onRequestRuntimePermissions,
                            onOpenSystemSettings = { screen ->
                                if (screen == "accessibility") {
                                    viewModel.requestOpenAccessibilitySettings()
                                } else {
                                    viewModel.deviceController.openAndroidSettingsScreen(screen)
                                }
                            },
                            onRefreshPermissions = viewModel::refreshPermissionsHealth,
                            onCopyDiagnostics = {
                                viewModel.showToast("Redacted diagnostics copied.")
                                viewModel.buildRedactedDiagnosticsReport()
                            },
                            focusTarget = settingsFocusTarget,
                            onFocusTargetConsumed = viewModel::consumeSettingsFocusTarget,
                            onOpenQuickGuide = viewModel::openQuickGuideFromAbout
                        )

                        ActiveModalSheet.CONTACTS -> ContactsSheet(
                            contacts = contacts,
                            aliases = aliases,
                            contactsSyncedAtMs = settings.contactsSyncedAtMs,
                            onDismiss = viewModel::dismissSheet,
                            onSyncPhonebook = {
                                if (!permissions.contacts) {
                                    onRequestRuntimePermissions()
                                } else {
                                    viewModel.syncPhonebookContacts()
                                }
                            },
                            onUnsyncPhonebook = viewModel::unsyncPhonebookContacts,
                            onImportContactsFile = onLaunchContactsImport,
                            onAddAlias = viewModel::addSpokenAlias,
                            onDeleteAlias = viewModel::deleteSpokenAlias,
                            onEditContactNickname = viewModel::saveContactNickname,
                            onSaveLocalContact = viewModel::saveLocalContact,
                            onDeleteLocalContact = viewModel::deleteLocalContact,
                            onCallContact = { phone ->
                                val (_, msg) = viewModel.deviceController.placePhoneCall(phone)
                                viewModel.showToast(msg)
                            },
                            onWhatsAppContact = viewModel::openWhatsAppForContact
                        )

                        ActiveModalSheet.MEMORY_AND_GUIDES -> MemoryAndGuidesSheet(
                            memories = memories,
                            guides = guides,
                            onDismiss = viewModel::dismissSheet,
                            onAddMemory = viewModel::addMemory,
                            onUpdateMemory = viewModel::updateMemory,
                            onDeleteMemory = viewModel::deleteMemory,
                            onAddGuide = viewModel::addNavigationGuide,
                            onDeleteGuide = viewModel::deleteNavigationGuide,
                            unifiedMemories = unifiedMemories,
                            initialTierFilter = memoryBankInitialFilter,
                            onDeleteUnifiedMemory = viewModel::deleteUnifiedMemoryAtomically,
                            onPinEpisodicToCore = viewModel::pinEpisodicMemoryToCore,
                            onClearAllEpisodic = viewModel::clearAllEpisodicMemories
                        )

                        ActiveModalSheet.AUTONOMOUS_COMM -> AutonomousCommSheet(
                            config = autoReplyConfig,
                            incomingChats = incomingChats,
                            oemReport = oemCompatibilityReport,
                            onDismiss = viewModel::dismissSheet,
                            onBackToSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                            onUpdateIdentity = { name, hon, aiName ->
                                viewModel.autoReplyConfigRepo.updateIdentity(name, hon, aiName)
                                viewModel.showToast("Identity updated.")
                            },
                            onToggleVoiceOverride = viewModel::toggleVoiceOverride,
                            onToggleAutoReply = { enabled ->
                                viewModel.autoReplyConfigRepo.updateAutoReplyControls(autoReplyEnabled = enabled)
                            },
                            onSetMessagingMode = { mode ->
                                viewModel.autoReplyConfigRepo.updateAutoReplyControls(messagingMode = mode)
                            },
                            onUpdateWhitelistedPackages = { pkgs ->
                                viewModel.autoReplyConfigRepo.updateAutoReplyControls(whitelistedPackages = pkgs)
                            },
                            onUpdateAutoReplySettings = viewModel::updateAutoReplySettings,
                            onApproveDraft = viewModel::approvePendingChatDraft,
                            onDismissDraft = viewModel::dismissPendingChatDraft,
                            onDismissAllDrafts = viewModel::dismissAllPendingChatDrafts,
                            onClearAutoReplyHistory = viewModel::clearAutoReplyHistory,
                            onRefreshOemReport = viewModel::refreshOemCompatibilityReport,
                            onOpenOemPermissionScreen = viewModel::openOemPermissionScreen,
                            onSpeakGreetingPreview = viewModel::speakReply,
                            initialSubTabIndex = autonomousCommInitialTab,
                            onMsgsTabViewed = {
                                viewModel.markAutoReplyBriefingSeen()
                                viewModel.loadAutoReplyHistory(reset = true)
                            },
                            onUpdateBriefingPrefs = { talk, notif, mask ->
                                viewModel.updateAutoReplyBriefingPreferences(
                                    proactiveTalkBriefingEnabled = talk,
                                    postReplyNotificationEnabled = notif,
                                    hideReplyTextOnLockscreen = mask
                                )
                            },
                            historyState = autoReplyHistoryState,
                            onSelectHistoryFilter = viewModel::selectAutoReplyHistoryFilter,
                            onLoadMoreHistory = viewModel::loadMoreAutoReplyHistory,
                            onRebuildHistoryIndex = viewModel::rebuildAutoReplyHistoryIndex,
                            episodicMemoryCount = unifiedMemories.count { it.tier == UnifiedMemoryTier.EPISODIC },
                            arbitratorState = arbitratorState,
                            voiceAwareness = liveVoiceAwareness,
                            acousticHardwareStatus = acousticHardwareStatus,
                            live5sTestCountdownSec = live5sTestCountdownSec,
                            onUpdatePhase4Settings = { mode, publicGuard, idleMins, hyper, pause, echo ->
                                viewModel.updatePhase4CompanionSettings(
                                    companionMode = mode,
                                    publicSpeakerGuardEnabled = publicGuard,
                                    companionIdleWindowMinutes = idleMins,
                                    liveVoiceHyperAwarenessEnabled = hyper,
                                    thinkingPauseExtensionEnabled = pause,
                                    antiSelfEchoShieldEnabled = echo
                                )
                            },
                            onOpenUnifiedEpisodicMemoryBank = {
                                viewModel.openUnifiedMemoryBank(UnifiedMemoryFilter.EPISODIC)
                            },
                            onTriggerLive5sCompanionTest = viewModel::triggerLive5sCompanionTest,
                            bondState = bondState,
                            onResetCompanionBond = viewModel::resetCompanionBondToStage1,
                            affectiveState = affectiveState,
                            acousticMood = acousticMoodSnapshot,
                            unresolvedImprintCount = unresolvedImprintCount,
                            onResetEmotionState = viewModel::resetEmotionState,
                            onRenameCompanion = viewModel::renameCompanionSafely,
                            onUpdateAmbientWeatherCity = viewModel::updateAmbientWeatherCity
                        )

                        ActiveModalSheet.DEVELOPER_VAULT -> DeveloperVaultSheet(
                            config = autoReplyConfig,
                            bondState = bondState,
                            affectiveState = affectiveState,
                            acousticMood = acousticMoodSnapshot,
                            unresolvedImprintCount = unresolvedImprintCount,
                            arbitratorState = arbitratorState,
                            voiceAwareness = liveVoiceAwareness,
                            acousticHardwareStatus = acousticHardwareStatus,
                            v5Summary = v5DiagnosticsSummary,
                            simulatedBioClockPreset = simulatedBioClockPreset,
                            live5sTestCountdownSec = live5sTestCountdownSec,
                            lastTurnDiagnostics = lastTurnDiagnostics,
                            diagnosticErrors = pipelineDiagnosticErrors,
                            episodicMemoryCount = unifiedMemories.count { it.tier == UnifiedMemoryTier.EPISODIC },
                            onDismiss = viewModel::dismissSheet,
                            onUpdatePhase4Settings = { mode, publicGuard, idleMins, hyper, pause, echo ->
                                viewModel.updatePhase4CompanionSettings(
                                    companionMode = mode,
                                    publicSpeakerGuardEnabled = publicGuard,
                                    companionIdleWindowMinutes = idleMins,
                                    liveVoiceHyperAwarenessEnabled = hyper,
                                    thinkingPauseExtensionEnabled = pause,
                                    antiSelfEchoShieldEnabled = echo
                                )
                            },
                            onSelectBioClockPreset = viewModel::setSimulatedBioClockPreset,
                            onResetEmotionState = viewModel::resetEmotionState,
                            onResetCompanionBond = viewModel::resetCompanionBondToStage1,
                            onTriggerTest5sReminder = {
                                drawerScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    CommitmentReminderScheduler.schedule5SecondTestReminder(appContext.applicationContext)
                                }
                                viewModel.showToast("5-second voice reminder scheduled.")
                            },
                            onTriggerLive5sCompanionTest = viewModel::triggerLive5sCompanionTest,
                            onOpenUnifiedEpisodicMemoryBank = {
                                viewModel.openUnifiedMemoryBank(UnifiedMemoryFilter.EPISODIC)
                            },
                            onExecuteFreshStartWipe = viewModel::executeCompleteFreshStartWipe,
                            resolvedModelsState = resolvedModelsState,
                            modelRuntimeState = modelRuntimeState,
                            onSaveModelOverrides = viewModel::saveDeveloperModelOverrides,
                            onRefreshResolvedModels = viewModel::refreshResolvedModelsNow,
                            pcAutomationLabSnapshot = pcAutomationLabSnapshot,
                            onTogglePcKillSwitch = viewModel::togglePcAutomationKillSwitch,
                            onClearPcAutomationAudits = viewModel::clearPcAutomationAudits,
                            zeroTouchTunnelSnapshot = zeroTouchTunnelSnapshot,
                            pcDaemonInstallerBaseUrl = settings.pcDaemonInstallerBaseUrl,
                            onForceSyncPcTunnel = viewModel::forceSyncPcTunnel,
                            onUpdatePcKillSwitchKey = viewModel::updatePcKillSwitchTriggerKey,
                            onSavePcDaemonInstallerBaseUrl = viewModel::savePcDaemonInstallerBaseUrl,
                            onResetPcPairing = viewModel::regeneratePcPairing,
                            onOpenUnrestrictedBatterySettings = viewModel::openUnrestrictedBatterySettingsForPcTunnel,
                            onPairPcFromQr = viewModel::pairPcFromQrOrPaste
                        )

                        ActiveModalSheet.SECURITY_SENTINEL -> SecuritySentinelSheet(
                            onDismiss = viewModel::dismissSheet,
                            onBackToSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                            onShowToast = viewModel::showToast
                        )

                        ActiveModalSheet.HISTORY,
                        ActiveModalSheet.REMINDERS,
                        ActiveModalSheet.NONE -> Unit
                    }
                }
            }

            // Phase 2 High-Impact Macro Confirmation Bottom Sheet (strictly isolated from Auto-Reply)
            val pendingMacroConfirm = macroState.pendingConfirmation
            if (pendingMacroConfirm != null &&
                suppressMacroConfirmSheetForStepId != pendingMacroConfirm.stepId
            ) {
                MacroConfirmationBottomSheet(
                    request = pendingMacroConfirm,
                    onConfirm = { editedPayload ->
                        suppressMacroConfirmSheetForStepId = null
                        viewModel.confirmMacroStep(editedPayload)
                    },
                    onSkipStep = {
                        suppressMacroConfirmSheetForStepId = null
                        viewModel.skipMacroStep()
                    },
                    onCancelAll = {
                        suppressMacroConfirmSheetForStepId = null
                        viewModel.cancelActiveMacro("Cancelled at confirmation sheet")
                    },
                    onDismissToBackground = {
                        // Minimizing sheet keeps step safely waiting (60s auto-pause) and tappable from HUD pill
                        suppressMacroConfirmSheetForStepId = pendingMacroConfirm.stepId
                    }
                )
            }
        }
        }
        }

        AnimatedVisibility(
            visible = showWelcomeOverlay,
            enter = if (reducedMotion) EnterTransition.None else fadeIn(animationSpec = tween(220)),
            exit = if (reducedMotion) ExitTransition.None else fadeOut(animationSpec = tween(220))
        ) {
            FirstInstallWelcomeOverlay(
                isManualQuickGuide = manualQuickGuideOpen && welcomeGateState != WelcomeGateState.SHOW,
                useDeepFallbackScrim = !supportsRuntimeBlur,
                onExploreApp = viewModel::completeWelcomeExploreApp,
                onAddKey = viewModel::completeWelcomeAddKey,
                onCloseManual = viewModel::closeQuickGuide
            )
        }

        AnimatedVisibility(
            visible = showAccessibilityDisclosure,
            enter = if (reducedMotion) EnterTransition.None else fadeIn(animationSpec = tween(180)),
            exit = if (reducedMotion) ExitTransition.None else fadeOut(animationSpec = tween(180))
        ) {
            com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureScreen(
                onAgreeAndOpenSettings = viewModel::onAccessibilityDisclosureAgreed,
                onDeclineNotNow = viewModel::onAccessibilityDisclosureDeclined
            )
        }
        }
    }
}
