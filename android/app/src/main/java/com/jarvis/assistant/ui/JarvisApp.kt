package com.jarvis.assistant.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.components.ActiveTimersBar
import com.jarvis.assistant.ui.components.EaseOutExpo
import com.jarvis.assistant.ui.components.GlassCottonDock
import com.jarvis.assistant.ui.components.JarvisTopHeaderBar
import com.jarvis.assistant.ui.components.LiveCallBanner
import com.jarvis.assistant.ui.components.ReminderAlertOverlay
import com.jarvis.assistant.ui.components.rememberBootIntroPhase
import com.jarvis.assistant.ui.screens.CameraVisionScreen
import com.jarvis.assistant.ui.screens.ChatScreen
import com.jarvis.assistant.ui.screens.HomeHubScreen
import com.jarvis.assistant.ui.screens.LiveVoiceScreen
import com.jarvis.assistant.ui.sheets.AutonomousCommSheet
import com.jarvis.assistant.ui.sheets.ContactsSheet
import com.jarvis.assistant.ui.sheets.MemoryAndGuidesSheet
import com.jarvis.assistant.ui.sheets.RemindersSheet
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import com.jarvis.assistant.ui.theme.cottonCanvasBackground
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    val activeTimers by viewModel.activeTimers.collectAsStateWithLifecycle()
    val isNetworkOnline by viewModel.isNetworkOnline.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val historyMessages by viewModel.historyMessages.collectAsStateWithLifecycle()
    val isChatStreaming by viewModel.isChatStreaming.collectAsStateWithLifecycle()
    val streamingDraft by viewModel.streamingAssistantDraft.collectAsStateWithLifecycle()
    val pendingImage by viewModel.pendingImageBase64.collectAsStateWithLifecycle()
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
    val autoPilotConfig by viewModel.autoPilotConfig.collectAsStateWithLifecycle()
    val recordings by viewModel.recentRecordings.collectAsStateWithLifecycle()
    val incomingChats by viewModel.recentIncomingChats.collectAsStateWithLifecycle()
    val bridgeStatusText by viewModel.bridgeStatusText.collectAsStateWithLifecycle()
    val callHudState by viewModel.callHudState.collectAsStateWithLifecycle()
    val callPlaybackState by viewModel.callPlaybackState.collectAsStateWithLifecycle()
    val oemCompatibilityReport by viewModel.oemCompatibilityReport.collectAsStateWithLifecycle()
    val callAudioSelfTestResult by viewModel.callAudioSelfTestResult.collectAsStateWithLifecycle()
    val isRunningCallAudioSelfTest by viewModel.isRunningCallAudioSelfTest.collectAsStateWithLifecycle()
    val lastExportedBridgeFile by viewModel.lastExportedBridgeFile.collectAsStateWithLifecycle()
    val statusToast by viewModel.statusToast.collectAsStateWithLifecycle()

    // Single synchronized cold-launch 4-beat boot choreography + studio sound + haptics
    val bootIntroPhase = rememberBootIntroPhase()

    val snackbarHostState = remember { SnackbarHostState() }
    val pagerState = rememberPagerState(
        initialPage = if (selectedTab == MainTab.CHAT) 1 else 0,
        pageCount = { 2 }
    )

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

    // Predictive Back handling keeping active voice/screen vision alive in background
    BackHandler(
        enabled = activeSheet != ActiveModalSheet.NONE ||
            selectedTab != MainTab.HOME ||
            liveState.isActive ||
            liveState.screenVisionActive
    ) {
        when {
            activeSheet != ActiveModalSheet.NONE -> viewModel.dismissSheet()
            selectedTab != MainTab.HOME -> viewModel.selectTab(MainTab.HOME)
            liveState.isActive || liveState.screenVisionActive -> onMoveToBackground()
        }
    }

    JarvisClayTheme(themeMode = settings.themeMode.wireValue) {
        val palette = JarvisTheme.clay
        val view = LocalView.current

        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                val insetsController = WindowCompat.getInsetsController(window, view)
                val useDarkStatusIcons = !palette.isDark && selectedTab != MainTab.CAMERA
                insetsController.isAppearanceLightStatusBars = useDarkStatusIcons
                insetsController.isAppearanceLightNavigationBars = useDarkStatusIcons
            }
        }

        val isPagerWorkspace = selectedTab == MainTab.HOME || selectedTab == MainTab.CHAT

        Box(
            modifier = Modifier
                .fillMaxSize()
                .cottonCanvasBackground(palette)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Non-overlapping Top-Flow Live AI Call Banner (pushes top bar & "Good to see you, Sir" downward cleanly)
                LiveCallBanner(
                    hudState = callHudState,
                    onTakeOver = viewModel::takeOverActiveAiCall,
                    onHandBackToAi = viewModel::handBackToAiMidCall,
                    onCancelAutoAnswer = viewModel::cancelIncomingAutoAnswer,
                    onEndCall = viewModel::endActiveAiCall,
                    applyStatusBarsPadding = true
                )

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
                                bootIntroPhase = bootIntroPhase
                            )

                            ActiveTimersBar(
                                timers = activeTimers,
                                onMarkCompleted = viewModel::markTimersCompleted,
                                onDismiss = viewModel::dismissActiveTimer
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
                                        userName = autoPilotConfig.userName.trim().ifBlank { "Sir" },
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
                                    memoriesCount = memories.size,
                                    contactsCount = contacts.size,
                                    onOrbTap = {
                                        if (!permissions.recordAudio) {
                                            onRequestRuntimePermissions()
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
                                        viewModel.selectTab(MainTab.CHAT)
                                        viewModel.sendChatMessage(prompt)
                                    },
                                    onQuickTimer = viewModel::scheduleActiveTimer,
                                    bootIntroPhase = bootIntroPhase
                                )
                            } else {
                                ChatScreen(
                                    messages = chatMessages,
                                    isStreaming = isChatStreaming,
                                    streamingDraft = streamingDraft,
                                    hasPendingImage = pendingImage != null,
                                    isOnline = isNetworkOnline,
                                    hasGeminiApiKey = settings.hasGeminiApiKey,
                                    onSendMessage = viewModel::sendChatMessage,
                                    onStopGenerating = viewModel::stopChatGeneration,
                                    onAttachImageBase64 = viewModel::attachImageBase64,
                                    onEditUserMessage = viewModel::editUserMessage,
                                    onRetryAiMessage = viewModel::retryAiMessage,
                                    onSpeakMessage = viewModel::speakReply,
                                    onClearHistory = viewModel::clearVisibleChat,
                                    onClearPendingImage = viewModel::clearPendingAttachment,
                                    onOpenCameraTab = { viewModel.selectTab(MainTab.CAMERA) },
                                    onOpenCallTab = { viewModel.selectTab(MainTab.CALL) },
                                    onOpenSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                                    onCopiedFeedback = { viewModel.showToast("Copied to clipboard.") }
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
                        onOpenSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                        screenVisionGateState = screenVisionGateState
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
                            if (liveState.isActive) {
                                viewModel.stopLiveSession()
                            }
                            viewModel.selectTab(MainTab.HOME)
                        },
                        onCaptureSnapshotToChat = viewModel::captureSnapshotToChat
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

            // Floating 4-Tab Sculpted Cotton Dock (hidden in fullscreen CameraVisionScreen & during Stage 1/2 intro)
            AnimatedVisibility(
                visible = selectedTab != MainTab.CAMERA && bootIntroPhase.isSecondaryUiVisible,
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
                    onRequestBatteryUnrestricted = {
                        viewModel.deviceController.openAndroidSettingsScreen("battery")
                    },
                    onDismiss = viewModel::dismissSheet,
                    onAddReminder = { title, notes, dueAtMs -> viewModel.addReminder(title, notes, dueAtMs) },
                    onUpdateReminder = viewModel::updateReminder,
                    onToggleReminder = viewModel::toggleReminder,
                    onSnoozeReminder = viewModel::snoozeReminder,
                    onClearMissed = viewModel::clearMissedReminders,
                    onDeleteReminder = viewModel::deleteReminder
                )
            }

            // Snackbar feedback anchored below top headers so it never blocks bottom call/chat/camera controls
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp, start = 16.dp, end = 16.dp)
            )

            // Sculpted Modal Bottom Sheets (all sheets except dedicated full-screen Reminders)
            if (activeSheet != ActiveModalSheet.NONE && activeSheet != ActiveModalSheet.REMINDERS) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = viewModel::dismissSheet,
                    sheetState = sheetState,
                    containerColor = palette.cardTop.copy(alpha = 0.96f),
                    contentColor = palette.ink,
                    scrimColor = if (palette.isDark) Color(0x99080605) else Color(0x52342618),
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
                            chatsCount = historyMessages.size,
                            contactsCount = contacts.size,
                            screenShareActive = screenVisionState.active || permissions.screenShareRunning,
                            lastExportedBridgeFile = lastExportedBridgeFile,
                            onDismiss = viewModel::dismissSheet,
                            onOpenSubSheet = viewModel::openSheet,
                            onUpdateSettings = { transform -> viewModel.settingsStore.update(transform) },
                            onToggleAllTimeBgVoice = { enabled ->
                                viewModel.setAllTimeBgVoice(
                                    enabled = enabled,
                                    onMissingMicPermission = onRequestRuntimePermissions
                                )
                            },
                            onSaveApiKey = viewModel::saveGeminiApiKey,
                            onTestVoice = viewModel::testGeminiCallVoice,
                            onPreviewVoiceEngine = viewModel::previewVoiceEngine,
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
                            onSavePcBridge = viewModel::updatePcBridgeConfig,
                            onSavePcBridgeValidated = viewModel::savePcBridgeConfig,
                            onTestPcBridgeValidated = viewModel::testPcBridgeConfig,
                            onSavePcBridgeOrigin = viewModel::savePcBridgeInstallerOrigin,
                            onExportPcBridgePs1 = viewModel::exportPcBridgePowerShellInstaller,
                            onExportPcBridgePy = viewModel::exportPcBridgePythonScript,
                            onShareExportedBridgeFile = viewModel::shareExportedBridgeFile,
                            onTogglePcAutoConnect = viewModel::setPcBridgeAutoConnect,
                            onTestPcBridge = viewModel::checkPcCompanion,
                            onRequestRuntimePermissions = onRequestRuntimePermissions,
                            onOpenSystemSettings = viewModel.deviceController::openAndroidSettingsScreen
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
                            onDeleteGuide = viewModel::deleteNavigationGuide
                        )

                        ActiveModalSheet.AUTONOMOUS_COMM -> AutonomousCommSheet(
                            config = autoPilotConfig,
                            callingMode = settings.callingMode,
                            bridgeStatusText = bridgeStatusText,
                            recordings = recordings,
                            playbackState = callPlaybackState,
                            incomingChats = incomingChats,
                            contacts = contacts,
                            oemReport = oemCompatibilityReport,
                            callAudioSelfTestResult = callAudioSelfTestResult,
                            isRunningCallAudioSelfTest = isRunningCallAudioSelfTest,
                            onDismiss = viewModel::dismissSheet,
                            onBackToSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                            onReconnectBridge = {
                                viewModel.phoneBridgeClient.reconnectBridge()
                                viewModel.refreshAutonomousCommData()
                                viewModel.showToast("Reconnecting JARVIS Phone bridge...")
                            },
                            onOpenDialerApp = {
                                if (!viewModel.phoneBridgeClient.openJarvisPhoneApp()) {
                                    viewModel.showToast("JARVIS Phone companion app is not installed.")
                                }
                            },
                            onUpdateIdentity = { name, hon, aiName ->
                                viewModel.autoPilotConfigRepo.updateIdentity(name, hon, aiName)
                                viewModel.showToast("Identity updated.")
                            },
                            onSetCallingMode = viewModel::setCallingMode,
                            onToggleVoiceOverride = viewModel::toggleVoiceOverride,
                            onToggleAutoPilot = { enabled ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(autoPilotEnabled = enabled)
                            },
                            onToggleCallAssistant = { enabled ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(callAssistantEnabled = enabled)
                            },
                            onSetMessagingMode = { mode ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(messagingMode = mode)
                            },
                            onSetCallFilterMode = { filter ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(callFilterMode = filter)
                            },
                            onSetPickupDelay = { delaySec ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(pickupDelaySeconds = delaySec)
                            },
                            onUpdateVipNumbers = { vips ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(vipExcludedNumbers = vips)
                            },
                            onUpdateWhitelistedPackages = { pkgs ->
                                viewModel.autoPilotConfigRepo.updateAutoPilotControls(whitelistedPackages = pkgs)
                            },
                            onUpdateCallAudioSettings = viewModel::updateCallAudioSettings,
                            onRunCallAudioSelfTest = viewModel::runCallAudioSelfTest,
                            onUpdateAutoReplySettings = viewModel::updateAutoReplySettings,
                            onApproveDraft = viewModel::approvePendingChatDraft,
                            onDismissDraft = viewModel::dismissPendingChatDraft,
                            onClearAutoReplyHistory = viewModel::clearAutoReplyHistory,
                            onRefreshOemReport = viewModel::refreshOemCompatibilityReport,
                            onOpenOemPermissionScreen = viewModel::openOemPermissionScreen,
                            onUpdateBridgeConfig = { token, pkg ->
                                viewModel.autoPilotConfigRepo.updateCallBridgeSettings(
                                    callFilterMode = null,
                                    vipExcludedNumbers = null,
                                    companionPackage = pkg,
                                    pairingToken = token
                                )
                                viewModel.showToast("Bridge pairing configuration saved.")
                            },
                            onVerifyVoiceAndSpeaker = viewModel::testGeminiCallVoice,
                            onSpeakGreetingPreview = viewModel::speakReply,
                            onPlayRecording = viewModel::playOrPauseRecording,
                            onSeekRecording = viewModel::seekRecordingTo,
                            onSetRecordingSpeed = viewModel::setRecordingSpeed,
                            onToggleRecordingRoute = viewModel::toggleRecordingOutputRoute,
                            onShareRecording = viewModel::shareRecording,
                            onStopPlayback = viewModel::stopRecordingPlayback,
                            onDeleteRecording = viewModel::deleteRecording
                        )

                        ActiveModalSheet.HISTORY -> ConversationHistorySheet(
                            messages = historyMessages,
                            onDismiss = viewModel::dismissSheet,
                            onOpenChat = {
                                viewModel.dismissSheet()
                                viewModel.selectTab(MainTab.CHAT)
                            },
                            onClearHistory = {
                                viewModel.clearChatHistory()
                                viewModel.dismissSheet()
                            }
                        )

                        ActiveModalSheet.REMINDERS,
                        ActiveModalSheet.NONE -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationHistorySheet(
    messages: List<ChatMessageItem>,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
    onClearHistory: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val timeFormatter = remember { SimpleDateFormat("hh:mm a", Locale.US) }
    val entryLabel = if (messages.size == 1) "entry" else "entries"

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ClaySheetHeader(
                title = "Conversation History",
                subtitle = "${messages.size} saved $entryLabel on this device",
                onDismiss = onDismiss,
                closeContentDescription = "Close History"
            )
        }

        if (messages.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 22.dp)
                        .padding(horizontal = 20.dp, vertical = 28.dp),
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
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = "No saved conversations yet",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Your messages are cached locally so you can review them even offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            items(messages.reversed().take(100), key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySoftSurface(palette, cornerRadius = 18.dp)
                        .clayTactileClickable(cornerRadius = 18.dp) {
                            onOpenChat()
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (isUser) "You" else "JARVIS",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = palette.ink
                            )
                            if (msg.isArchivedFromChat) {
                                Text(
                                    text = "Cleared",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.terracottaAccentText
                                )
                            }
                        }
                        Text(
                            text = timeFormatter.format(Date(msg.timestampMs)),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            color = palette.inkMuted
                        )
                    }
                    Text(
                        text = msg.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    tone = ClayTone.DANGER,
                    cornerRadius = 16.dp,
                    onClick = onClearHistory
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Clear All History",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
