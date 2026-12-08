package com.jarvis.assistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.components.GlassCottonDock
import com.jarvis.assistant.ui.components.LiveCallBanner
import com.jarvis.assistant.ui.screens.CameraVisionScreen
import com.jarvis.assistant.ui.screens.ChatScreen
import com.jarvis.assistant.ui.screens.HomeHubScreen
import com.jarvis.assistant.ui.screens.LiveVoiceScreen
import com.jarvis.assistant.ui.sheets.AutonomousCommSheet
import com.jarvis.assistant.ui.sheets.ContactsSheet
import com.jarvis.assistant.ui.sheets.MemoryAndGuidesSheet
import com.jarvis.assistant.ui.sheets.RemindersSheet
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.cottonCanvasBackground

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisApp(
    viewModel: JarvisMainViewModel,
    onRequestRuntimePermissions: () -> Unit,
    onRequestScreenShare: () -> Unit,
    onLaunchBackupExport: () -> Unit,
    onLaunchBackupImport: () -> Unit,
    onMoveToBackground: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val activeSheet by viewModel.activeSheet.collectAsStateWithLifecycle()
    val liveState by viewModel.liveState.collectAsStateWithLifecycle()
    val audioLevelState = viewModel.audioLevelFlow.collectAsStateWithLifecycle()
    val isTorchOn by viewModel.isTorchOn.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val isChatStreaming by viewModel.isChatStreaming.collectAsStateWithLifecycle()
    val streamingDraft by viewModel.streamingAssistantDraft.collectAsStateWithLifecycle()
    val pendingImage by viewModel.pendingImageBase64.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val guides by viewModel.navigationGuides.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val aliases by viewModel.contactAliases.collectAsStateWithLifecycle()
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val companionStatus by viewModel.companionStatus.collectAsStateWithLifecycle()
    val screenVisionState by viewModel.screenVisionState.collectAsStateWithLifecycle()
    val rotatingSnapshots by viewModel.rotatingSnapshots.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionsHealth.collectAsStateWithLifecycle()
    val autoPilotConfig by viewModel.autoPilotConfig.collectAsStateWithLifecycle()
    val recordings by viewModel.recentRecordings.collectAsStateWithLifecycle()
    val incomingChats by viewModel.recentIncomingChats.collectAsStateWithLifecycle()
    val bridgeStatusText by viewModel.bridgeStatusText.collectAsStateWithLifecycle()
    val callHudState by viewModel.callHudState.collectAsStateWithLifecycle()
    val callPlaybackState by viewModel.callPlaybackState.collectAsStateWithLifecycle()
    val diagnosticsState by viewModel.diagnosticsState.collectAsStateWithLifecycle()
    val statusToast by viewModel.statusToast.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(statusToast) {
        val msg = statusToast
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    LaunchedEffect(selectedTab) {
        snackbarHostState.currentSnackbarData?.dismiss()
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

        Box(
            modifier = Modifier
                .fillMaxSize()
                .cottonCanvasBackground(palette)
        ) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "jarvisMainTabTransition"
            ) { tab ->
                when (tab) {
                    MainTab.HOME -> HomeHubScreen(
                        settings = settings,
                        liveState = liveState,
                        audioLevelState = audioLevelState,
                        isTorchOn = isTorchOn,
                        companionStatus = companionStatus,
                        screenVisionState = screenVisionState,
                        pendingRemindersCount = reminders.count { !it.completed },
                        memoriesCount = memories.size,
                        contactsCount = contacts.size,
                        onOrbTap = {
                            if (liveState.isActive) {
                                viewModel.selectTab(MainTab.CALL)
                            } else {
                                viewModel.selectTab(MainTab.CALL)
                            }
                        },
                        onSelectTab = viewModel::selectTab,
                        onOpenSheet = viewModel::openSheet,
                        onToggleTorch = {
                            val (_, msg) = viewModel.torchController.toggle()
                            viewModel.showToast(msg)
                        },
                        onQuickPrompt = { prompt ->
                            viewModel.selectTab(MainTab.CHAT)
                            viewModel.sendChatMessage(prompt)
                        }
                    )

                    MainTab.CHAT -> ChatScreen(
                        messages = chatMessages,
                        isStreaming = isChatStreaming,
                        streamingDraft = streamingDraft,
                        hasPendingImage = pendingImage != null,
                        onSendMessage = viewModel::sendChatMessage,
                        onSpeakMessage = viewModel::speakReply,
                        onClearHistory = viewModel::clearChatHistory,
                        onClearPendingImage = viewModel::clearPendingAttachment,
                        onOpenCameraTab = { viewModel.selectTab(MainTab.CAMERA) },
                        onOpenCallTab = { viewModel.selectTab(MainTab.CALL) },
                        onOpenSettings = { viewModel.openSheet(ActiveModalSheet.SETTINGS) },
                        onCopiedFeedback = { viewModel.showToast("Copied to clipboard.") }
                    )

                    MainTab.CALL -> LiveVoiceScreen(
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
                        onSwitchToCamera = { viewModel.selectTab(MainTab.CAMERA) }
                    )

                    MainTab.CAMERA -> CameraVisionScreen(
                        hasCameraPermission = permissions.camera,
                        liveState = liveState,
                        isTorchOn = isTorchOn,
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
                        onCaptureSnapshotToChat = viewModel::captureSnapshotToChat
                    )
                }
            }

            // Live AI Call Top HUD Banner (1-tap Human Takeover + End Call)
            LiveCallBanner(
                hudState = callHudState,
                onTakeOver = viewModel::takeOverActiveAiCall,
                onEndCall = viewModel::endActiveAiCall,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            // Floating 4-Tab Sculpted Cotton Dock
            GlassCottonDock(
                selectedTab = selectedTab,
                isLiveCallActive = liveState.isActive,
                onTabSelected = viewModel::selectTab,
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            // Snackbar feedback anchored below top headers so it never blocks bottom call/chat/camera controls
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp, start = 16.dp, end = 16.dp)
            )

            // Modal Bottom Sheets
            if (activeSheet != ActiveModalSheet.NONE) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = viewModel::dismissSheet,
                    sheetState = sheetState,
                    containerColor = palette.canvas
                ) {
                    when (activeSheet) {
                        ActiveModalSheet.SETTINGS -> SettingsSheet(
                            settings = settings,
                            companionStatus = companionStatus,
                            permissions = permissions,
                            rotatingSnapshots = rotatingSnapshots,
                            diagnosticsState = diagnosticsState,
                            onDismiss = viewModel::dismissSheet,
                            onOpenSubSheet = viewModel::openSheet,
                            onUpdateSettings = { transform -> viewModel.settingsStore.update(transform) },
                            onSetCallingMode = viewModel::setCallingMode,
                            onSaveApiKey = viewModel::saveGeminiApiKey,
                            onTestVoice = viewModel::testGeminiCallVoice,
                            onRunDiagnostics = viewModel::runHardwareSelfCheck,
                            onCopyDiagnosticsReport = {
                                viewModel.showToast("Diagnostic JSON copied to clipboard.")
                                viewModel.buildDiagnosticsReportJson()
                            },
                            onExportBackupFile = onLaunchBackupExport,
                            onImportBackupFile = onLaunchBackupImport,
                            onCopyBackupJson = {
                                viewModel.showToast("Backup JSON copied to clipboard.")
                                viewModel.buildBackupJsonForClipboard()
                            },
                            onImportBackupJson = viewModel::importBackupFromClipboard,
                            onRestoreSnapshot = viewModel::restoreRotatingSnapshot,
                            onSavePcBridge = viewModel::updatePcBridgeConfig,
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
                            onAddAlias = viewModel::addSpokenAlias,
                            onDeleteAlias = viewModel::deleteSpokenAlias,
                            onEditContactNickname = viewModel::saveContactNickname,
                            onCallContact = { phone ->
                                val (_, msg) = viewModel.deviceController.placePhoneCall(phone)
                                viewModel.showToast(msg)
                            }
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

                        ActiveModalSheet.REMINDERS -> RemindersSheet(
                            reminders = reminders,
                            onDismiss = viewModel::dismissSheet,
                            onAddReminder = { title, notes -> viewModel.addReminder(title, notes) },
                            onToggleReminder = viewModel::toggleReminder,
                            onDeleteReminder = viewModel::deleteReminder
                        )

                        ActiveModalSheet.AUTONOMOUS_COMM -> AutonomousCommSheet(
                            config = autoPilotConfig,
                            callingMode = settings.callingMode,
                            bridgeStatusText = bridgeStatusText,
                            recordings = recordings,
                            playbackState = callPlaybackState,
                            incomingChats = incomingChats,
                            onDismiss = viewModel::dismissSheet,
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
                                viewModel.showToast("Call identity updated.")
                            },
                            onSetCallingMode = viewModel::setCallingMode,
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
                            onPlayRecording = viewModel::playOrPauseRecording,
                            onSeekRecording = viewModel::seekRecordingTo,
                            onSetRecordingSpeed = viewModel::setRecordingSpeed,
                            onToggleRecordingRoute = viewModel::toggleRecordingOutputRoute,
                            onShareRecording = viewModel::shareRecording,
                            onStopPlayback = viewModel::stopRecordingPlayback,
                            onDeleteRecording = viewModel::deleteRecording
                        )

                        ActiveModalSheet.NONE -> Unit
                    }
                }
            }
        }
    }
}
