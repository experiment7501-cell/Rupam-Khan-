package com.jarvis.assistant.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.automation.NativeToolExecutor
import com.jarvis.assistant.autopilot.CallBriefingPlaybackState
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.autopilot.IncomingChatNotification
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase
import com.jarvis.assistant.autopilot.JarvisCallManager
import com.jarvis.assistant.autopilot.JarvisNotificationListenerService
import com.jarvis.assistant.autopilot.PostCallBriefingManager
import com.jarvis.assistant.autopilot.UserConfigRepository
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.calling.bridge.CallSessionCoordinator
import com.jarvis.assistant.calling.bridge.NativeCallHudState
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.data.ActiveTimerItem
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupSnapshotInfo
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.HardwareDiagnosticsState
import com.jarvis.assistant.data.JarvisAutoBackupWorker
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ToolLogEntry
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.diagnostics.HardwareDiagnosticsRunner
import com.jarvis.assistant.speech.OfflineCommandRouter
import com.jarvis.assistant.speech.OfflineSpeechCallbacks
import com.jarvis.assistant.speech.OfflineSpeechFallbackManager
import com.jarvis.assistant.vision.CameraVisionController
import com.jarvis.assistant.vision.HardwareTorchController
import com.jarvis.assistant.vision.ScreenVisionController
import com.jarvis.assistant.vision.ScreenVisionState
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiChatClient
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.OfflineTtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class ActiveModalSheet {
    NONE,
    SETTINGS,
    CONTACTS,
    HISTORY,
    MEMORY_AND_GUIDES,
    REMINDERS,
    AUTONOMOUS_COMM
}

/**
 * Central Pure-Native MVVM ViewModel coordinating Settings, Local Vault, Direct Gemini Live
 * WebSocket Voice/Vision, Streaming Chat SSE, CameraX Vision, Native Hardware Tools,
 * PC Companion MCP Bridge, and Autonomous Phone/Messaging Bridges.
 */
class JarvisMainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    val settingsStore = JarvisSettingsStore.getInstance(appContext)
    val vault = JarvisVaultDatabase.getInstance(appContext)
    val autoPilotConfigRepo = UserConfigRepository.getInstance(appContext)
    val autonomousDb = JarvisAutonomousDatabase.getInstance(appContext)
    val phoneBridgeClient = JarvisPhoneBridgeClient.getInstance(appContext)
    val callManager = JarvisCallManager.getInstance(appContext)
    val callCoordinator = CallSessionCoordinator.getInstance(appContext)
    val briefingManager = PostCallBriefingManager.getInstance(appContext)

    val deviceController = NativeDeviceController(appContext)
    val torchController = HardwareTorchController.getInstance(appContext)
    val cameraVisionController = CameraVisionController(appContext)
    val screenVisionController = ScreenVisionController(appContext)
    val pcCompanionClient = PcCompanionClient()
    val audioEngine = NativeAudioEngine(appContext)
    val offlineTts = OfflineTtsManager(appContext)

    private val chatClient = GeminiChatClient()
    private val toolExecutor = NativeToolExecutor(
        appContext = appContext,
        settingsStore = settingsStore,
        vault = vault,
        deviceController = deviceController,
        torchController = torchController,
        pcCompanionClient = pcCompanionClient
    )

    private val voiceSessionRequested = AtomicBoolean(false)
    private val voiceSessionWithCamera = AtomicBoolean(false)
    private val pendingPcScreenshotForChat = AtomicReference<String?>(null)

    private val _combinedAudioLevel = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _combinedAudioLevel.asStateFlow()

    val settings: StateFlow<JarvisSettings> = settingsStore.settings
    val chatMessages: StateFlow<List<ChatMessageItem>> = vault.chatMessages
    val memories: StateFlow<List<MemoryItem>> = vault.memories
    val navigationGuides: StateFlow<List<NavigationGuideItem>> = vault.navigationGuides
    val contacts: StateFlow<List<ContactRecord>> = vault.contacts
    val contactAliases: StateFlow<List<ContactAliasRecord>> = vault.contactAliases
    val reminders: StateFlow<List<ReminderItem>> = vault.reminders
    val autoPilotConfig: StateFlow<UserPersonalizationConfig> = autoPilotConfigRepo.configFlow
    val companionStatus: StateFlow<CompanionStatus> = pcCompanionClient.status
    val screenVisionState: StateFlow<ScreenVisionState> = screenVisionController.state
    val isTorchOn: StateFlow<Boolean> = torchController.isTorchOn
    val callHudState: StateFlow<NativeCallHudState> = callCoordinator.hudState
    val callPlaybackState: StateFlow<CallBriefingPlaybackState> = briefingManager.stateFlow

    private val _rotatingSnapshots = MutableStateFlow<List<BackupSnapshotInfo>>(emptyList())
    val rotatingSnapshots: StateFlow<List<BackupSnapshotInfo>> = _rotatingSnapshots.asStateFlow()

    private val _selectedTab = MutableStateFlow(MainTab.HOME)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _activeSheet = MutableStateFlow(ActiveModalSheet.NONE)
    val activeSheet: StateFlow<ActiveModalSheet> = _activeSheet.asStateFlow()

    private val _liveState = MutableStateFlow(LiveSessionUiState())
    val liveState: StateFlow<LiveSessionUiState> = _liveState.asStateFlow()

    private val _isChatStreaming = MutableStateFlow(false)
    val isChatStreaming: StateFlow<Boolean> = _isChatStreaming.asStateFlow()

    private val _streamingAssistantDraft = MutableStateFlow("")
    val streamingAssistantDraft: StateFlow<String> = _streamingAssistantDraft.asStateFlow()

    private val _pendingImageBase64 = MutableStateFlow<String?>(null)
    val pendingImageBase64: StateFlow<String?> = _pendingImageBase64.asStateFlow()

    private val _permissionsHealth = MutableStateFlow(deviceController.inspectPermissionsHealth())
    val permissionsHealth: StateFlow<DevicePermissionsHealth> = _permissionsHealth.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private val _cameraLensFacingFront = MutableStateFlow(false)
    val cameraLensFacingFront: StateFlow<Boolean> = _cameraLensFacingFront.asStateFlow()

    private val _cameraSwitchNotice = MutableStateFlow<String?>(null)
    val cameraSwitchNotice: StateFlow<String?> = _cameraSwitchNotice.asStateFlow()

    private val _apiKeyValidationStatus = MutableStateFlow("")
    val apiKeyValidationStatus: StateFlow<String> = _apiKeyValidationStatus.asStateFlow()

    private val _isValidatingApiKey = MutableStateFlow(false)
    val isValidatingApiKey: StateFlow<Boolean> = _isValidatingApiKey.asStateFlow()

    private val _activeTimers = MutableStateFlow<List<ActiveTimerItem>>(emptyList())
    val activeTimers: StateFlow<List<ActiveTimerItem>> = _activeTimers.asStateFlow()

    private val _recentRecordings = MutableStateFlow<List<CallRecordingEntity>>(emptyList())
    val recentRecordings: StateFlow<List<CallRecordingEntity>> = _recentRecordings.asStateFlow()

    private val _recentIncomingChats = MutableStateFlow<List<IncomingChatNotification>>(emptyList())
    val recentIncomingChats: StateFlow<List<IncomingChatNotification>> = _recentIncomingChats.asStateFlow()

    private val _bridgeStatusText = MutableStateFlow("Checking JARVIS Phone bridge...")
    val bridgeStatusText: StateFlow<String> = _bridgeStatusText.asStateFlow()

    private val _diagnosticsState = MutableStateFlow(HardwareDiagnosticsState())
    val diagnosticsState: StateFlow<HardwareDiagnosticsState> = _diagnosticsState.asStateFlow()

    private val diagnosticsRunner = HardwareDiagnosticsRunner(
        appContext = appContext,
        torchController = torchController,
        phoneBridgeClient = phoneBridgeClient,
        vault = vault,
        autonomousDb = autonomousDb,
        pcCompanionClient = pcCompanionClient,
        isVoiceOrCallMicBusy = {
            audioEngine.isRunning() || callHudState.value.isBannerVisible
        }
    )

    private val assistantTurnBuffer = StringBuilder()

    val offlineSpeechFallback: OfflineSpeechFallbackManager = OfflineSpeechFallbackManager(
        appContext = appContext,
        offlineTts = offlineTts,
        callbacks = object : OfflineSpeechCallbacks {
            override fun onConnectivityChanged(isOnline: Boolean) {
                handleConnectivityTransition(isOnline)
            }

            override fun onPartialTranscript(text: String) {
                _liveState.update { it.copy(liveUserTranscript = text) }
            }

            override fun onFinalUtterance(text: String) {
                handleOfflineUtterance(text)
            }

            override fun onAudioRms(normalizedLevel: Float) {
                if (_liveState.value.isOfflineFallback) {
                    _combinedAudioLevel.value = normalizedLevel
                }
            }

            override fun onOfflineStatus(status: String) {
                _liveState.update { it.copy(liveAssistantTranscript = status) }
            }
        }
    )

    val isNetworkOnline: StateFlow<Boolean> = offlineSpeechFallback.isOnline

    private val liveClient = GeminiLiveClient(
        object : GeminiLiveCallbacks {
            override fun onStateChanged(state: LiveConnectionState, detail: String) {
                _liveState.update { cur ->
                    val reconnectAttemptParsed = if (state == LiveConnectionState.RECONNECTING) {
                        Regex("""\((\d+)/\d+\)""").find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: cur.reconnectAttempt
                    } else 0
                    cur.copy(
                        connectionState = state,
                        errorMessage = if (state.isTerminalError) detail else "",
                        activeToolStatus = if (state == LiveConnectionState.THINKING) detail else "",
                        reconnectAttempt = reconnectAttemptParsed,
                        sessionStartedAtMs = if (state == LiveConnectionState.LISTENING && cur.sessionStartedAtMs == 0L) {
                            System.currentTimeMillis()
                        } else if (state == LiveConnectionState.IDLE || state.isTerminalError) {
                            0L
                        } else {
                            cur.sessionStartedAtMs
                        }
                    )
                }
                if (state.isTerminalError && detail.isNotBlank()) {
                    voiceSessionRequested.set(false)
                    audioEngine.stop()
                    JarvisLiveForegroundService.stop(appContext)
                    showToast(detail)
                }
            }

            override fun onAudioOutput(pcm24kBytes: ByteArray) {
                audioEngine.enqueuePlaybackPcm(pcm24kBytes)
            }

            override fun onBargeInInterrupted() {
                audioEngine.interruptPlayback()
            }

            override fun onUserTranscript(text: String) {
                _liveState.update { it.copy(liveUserTranscript = text) }
            }

            override fun onAssistantTranscript(text: String, turnComplete: Boolean) {
                if (text.isNotBlank()) {
                    if (assistantTurnBuffer.isNotEmpty() && !assistantTurnBuffer.endsWith(" ")) {
                        assistantTurnBuffer.append(' ')
                    }
                    assistantTurnBuffer.append(text)
                    _liveState.update { it.copy(liveAssistantTranscript = assistantTurnBuffer.toString().trim()) }
                }
                if (turnComplete) {
                    val completedText = assistantTurnBuffer.toString().trim()
                    if (completedText.isNotEmpty()) {
                        val userLine = _liveState.value.liveUserTranscript.trim()
                        viewModelScope.launch(Dispatchers.IO) {
                            if (userLine.isNotEmpty()) {
                                vault.upsertChatMessage(
                                    ChatMessageItem(
                                        id = "live_u_${UUID.randomUUID().toString().take(8)}",
                                        role = "user",
                                        text = userLine
                                    )
                                )
                            }
                            vault.upsertChatMessage(
                                ChatMessageItem(
                                    id = "live_a_${UUID.randomUUID().toString().take(8)}",
                                    role = "assistant",
                                    text = completedText
                                )
                            )
                        }
                    }
                    assistantTurnBuffer.clear()
                }
            }

            override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject {
                _liveState.update { it.copy(activeToolStatus = "Running $toolName...") }
                val res = toolExecutor.execute(toolName, args)
                _liveState.update { it.copy(activeToolStatus = "") }
                return res
            }
        }
    )

    init {
        viewModelScope.launch {
            audioEngine.audioLevelFlow.collect { level ->
                if (!_liveState.value.isOfflineFallback) {
                    _combinedAudioLevel.value = level
                }
            }
        }

        JarvisLiveForegroundService.onControlAction = { action ->
            when (action) {
                JarvisLiveForegroundService.ACTION_STOP -> stopLiveSession()
                JarvisLiveForegroundService.ACTION_TOGGLE_MUTE -> toggleLiveMute()
            }
        }

        JarvisLiveForegroundService.onCallAction = { action ->
            when (action) {
                JarvisLiveForegroundService.ACTION_CALL_TAKEOVER -> takeOverActiveAiCall()
                JarvisLiveForegroundService.ACTION_CALL_END -> endActiveAiCall()
            }
        }

        callCoordinator.setOnCallEndedPersistenceHook {
            refreshAutonomousCommData()
        }

        screenVisionController.attachListeners(
            onScreenFrameBase64 = { base64Jpeg ->
                if (_liveState.value.isActive && !_liveState.value.isOfflineFallback) {
                    liveClient.sendVisionJpegFrame(base64Jpeg)
                }
            },
            onStateChanged = { active, _ ->
                _liveState.update { it.copy(screenVisionActive = active) }
                refreshPermissionsHealth()
            }
        )

        // Forward PC Companion returned screenshots directly into Gemini Live & Chat Vision
        pcCompanionClient.onPcScreenshotCaptured = { base64Jpeg, sourceTool ->
            if (_liveState.value.isActive && !_liveState.value.isOfflineFallback) {
                liveClient.sendVisionJpegFrame(base64Jpeg)
                showToast("PC screenshot ($sourceTool) forwarded to Gemini Live.")
            } else {
                pendingPcScreenshotForChat.set(base64Jpeg)
            }
        }

        // Start resilient 15s HTTP/1.1 Keep-Alive auto-connect heartbeat for Local PC Companion
        pcCompanionClient.startAutoConnectHeartbeat(
            urlProvider = { settingsStore.current.pcBridgeUrl },
            tokenProvider = { settingsStore.current.pcBridgeToken },
            enabledProvider = { settingsStore.current.pcBridgeAutoConnect }
        )

        // Schedule daily rotating WorkManager Auto-Backup Vault (keep latest 5)
        JarvisAutoBackupWorker.scheduleDailyAutoBackup(appContext)

        viewModelScope.launch(Dispatchers.IO) {
            val migrated = BackupVaultManager.runFirstLaunchMigrationIfNeeded(appContext, settingsStore, vault)
            if (migrated > 0) {
                showToast("Migrated $migrated items from previous JARVIS backup.")
            }
            refreshRotatingSnapshots()
            phoneBridgeClient.ensureBound(forceReconnect = false)
            refreshAutonomousCommData()
        }
    }

    private fun handleConnectivityTransition(isOnline: Boolean) {
        if (!voiceSessionRequested.get()) return
        if (!isOnline) {
            if (!_liveState.value.isOfflineFallback) {
                enterOfflineFallbackMode(announceSwitch = true)
            }
        } else if (_liveState.value.isOfflineFallback) {
            // Internet restored while in Offline Fallback -> cleanly stop STT & auto-resume Gemini Live
            offlineSpeechFallback.stopOfflineLoop()
            _liveState.update {
                it.copy(
                    isOfflineFallback = false,
                    offlineLocaleTag = "",
                    connectionState = LiveConnectionState.RECONNECTING
                )
            }
            showToast("Internet restored — resuming Gemini Live...")
            startLiveSession(withCamera = voiceSessionWithCamera.get())
        }
    }

    private fun enterOfflineFallbackMode(announceSwitch: Boolean) {
        val lang = settings.value.language
        liveClient.disconnect()
        audioEngine.stop()
        _liveState.update {
            it.copy(
                connectionState = LiveConnectionState.OFFLINE_FALLBACK,
                isOfflineFallback = true,
                offlineLocaleTag = lang.bcp47,
                activeToolStatus = "",
                errorMessage = "",
                sessionStartedAtMs = if (it.sessionStartedAtMs == 0L) System.currentTimeMillis() else it.sessionStartedAtMs
            )
        }
        JarvisLiveForegroundService.start(
            context = appContext,
            statusText = "Offline voice mode (${lang.nativeLabel})",
            withCamera = false
        )
        offlineSpeechFallback.startOfflineLoop(lang, announceSwitch = announceSwitch)
    }

    private fun handleOfflineUtterance(utterance: String) {
        val lang = settings.value.language
        _liveState.update { it.copy(liveUserTranscript = utterance) }
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertChatMessage(
                ChatMessageItem(
                    id = "off_u_${UUID.randomUUID().toString().take(8)}",
                    role = "user",
                    text = utterance
                )
            )
            val intent = OfflineCommandRouter.parse(utterance, lang)
            val reply = if (intent != null) {
                _liveState.update { it.copy(activeToolStatus = "Offline: ${intent.toolName}...") }
                val res = toolExecutor.execute(intent.toolName, intent.args)
                _liveState.update { it.copy(activeToolStatus = "") }
                res.optString("message", res.optString("error", "Done."))
            } else {
                OfflineCommandRouter.buildLocalizedOfflineFallbackReply(utterance, lang)
            }
            vault.upsertChatMessage(
                ChatMessageItem(
                    id = "off_a_${UUID.randomUUID().toString().take(8)}",
                    role = "assistant",
                    text = reply
                )
            )
            if (voiceSessionRequested.get() && _liveState.value.isOfflineFallback) {
                offlineSpeechFallback.speakAndContinueListening(reply, lang)
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
        if (tab == MainTab.CALL && !_liveState.value.isActive) {
            if (settings.value.hasGeminiApiKey) {
                startLiveSession(withCamera = false)
            } else {
                showToast("Add your Gemini API Key in Settings, or tap Call to start offline.")
            }
        }
    }

    fun openSheet(sheet: ActiveModalSheet) {
        _activeSheet.value = sheet
        if (sheet == ActiveModalSheet.SETTINGS) {
            refreshPermissionsHealth()
            refreshRotatingSnapshots()
        } else if (sheet == ActiveModalSheet.AUTONOMOUS_COMM) {
            refreshAutonomousCommData()
        }
    }

    fun dismissSheet() {
        _activeSheet.value = ActiveModalSheet.NONE
    }

    fun showToast(message: String) {
        _statusToast.value = message
    }

    fun clearToast() {
        _statusToast.value = null
    }

    fun refreshPermissionsHealth() {
        _permissionsHealth.value = deviceController.inspectPermissionsHealth()
    }

    // ── Live Voice, Offline Fallback & Screen/Camera Vision ─────────────────

    fun startLiveSession(withCamera: Boolean = false) {
        voiceSessionRequested.set(true)
        voiceSessionWithCamera.set(withCamera)

        // If device is currently offline, launch multilingual offline STT+TTS fallback automatically
        if (!offlineSpeechFallback.checkCurrentlyOnline()) {
            enterOfflineFallbackMode(announceSwitch = true)
            return
        }

        val currentSettings = settings.value
        if (!currentSettings.hasGeminiApiKey) {
            voiceSessionRequested.set(false)
            _liveState.update {
                it.copy(
                    connectionState = LiveConnectionState.AUTH_ERROR,
                    errorMessage = "Gemini API key required. Tap to configure in Settings."
                )
            }
            openSheet(ActiveModalSheet.SETTINGS)
            showToast("Gemini API key required. Tap to configure in Settings.")
            return
        }

        offlineSpeechFallback.stopOfflineLoop()
        offlineTts.stop()
        assistantTurnBuffer.clear()
        _liveState.update {
            it.copy(
                connectionState = LiveConnectionState.CONNECTING,
                cameraVisionActive = withCamera,
                isOfflineFallback = false,
                offlineLocaleTag = "",
                liveUserTranscript = "",
                liveAssistantTranscript = "",
                errorMessage = "",
                reconnectAttempt = 0
            )
        }

        val audioStarted = audioEngine.start { pcmChunk ->
            liveClient.sendPcmAudioChunk(pcmChunk)
        }
        if (!audioStarted) {
            voiceSessionRequested.set(false)
            _liveState.update {
                it.copy(
                    connectionState = LiveConnectionState.ERROR,
                    errorMessage = "Microphone permission is required for Live Voice."
                )
            }
            showToast("Grant Microphone permission to use Live Voice.")
            return
        }

        JarvisLiveForegroundService.start(
            context = appContext,
            statusText = if (withCamera) "Live Camera Vision active" else "Listening live...",
            withCamera = withCamera
        )

        val autoCfg = autoPilotConfig.value
        val pc = companionStatus.value
        val systemPrompt = AssistantPersonality.buildSystemInstruction(
            language = currentSettings.language,
            userName = autoCfg.userName,
            userHonorific = autoCfg.userHonorific,
            assistantName = autoCfg.assistantName,
            memories = if (currentSettings.memoryEnabled) memories.value else emptyList(),
            guides = navigationGuides.value,
            isLiveVoice = true,
            isCameraVision = withCamera,
            pcCompanionConnected = pc.connected,
            pcTools = pc.tools
        )
        val declarations = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = currentSettings.hardwareToolsEnabled,
            memoryEnabled = currentSettings.memoryEnabled,
            pcTools = if (pc.connected) pc.tools else emptyList()
        )
        liveClient.connect(
            apiKey = currentSettings.geminiApiKey,
            systemInstruction = systemPrompt,
            functionDeclarations = declarations,
            webSearchEnabled = currentSettings.webSearchEnabled
        )
    }

    fun stopLiveSession() {
        voiceSessionRequested.set(false)
        voiceSessionWithCamera.set(false)
        offlineSpeechFallback.stopOfflineLoop()
        liveClient.disconnect()
        audioEngine.stop()
        JarvisLiveForegroundService.stop(appContext)
        assistantTurnBuffer.clear()
        _combinedAudioLevel.value = 0f
        _liveState.update {
            it.copy(
                connectionState = LiveConnectionState.IDLE,
                isMuted = false,
                cameraVisionActive = false,
                isOfflineFallback = false,
                offlineLocaleTag = "",
                activeToolStatus = "",
                reconnectAttempt = 0,
                sessionStartedAtMs = 0L
            )
        }
    }

    fun toggleLiveMute() {
        val next = !_liveState.value.isMuted
        audioEngine.setMuted(next)
        _liveState.update { it.copy(isMuted = next) }
    }

    fun toggleLiveCaptions() {
        _liveState.update { it.copy(captionsVisible = !it.captionsVisible) }
    }

    fun flipCameraLens() {
        val nextFront = !_cameraLensFacingFront.value
        if (nextFront && _isTorchOnSafe()) {
            torchController.setTorch(false)
        }
        _cameraLensFacingFront.value = nextFront
        val label = if (nextFront) "Front camera" else "Rear camera"
        _cameraSwitchNotice.value = label
        viewModelScope.launch {
            kotlinx.coroutines.delay(1200L)
            if (_cameraSwitchNotice.value == label) {
                _cameraSwitchNotice.value = null
            }
        }
    }

    private fun _isTorchOnSafe(): Boolean = isTorchOn.value

    fun onCameraFrameCaptured(base64Jpeg: String) {
        if (_liveState.value.isConnected && !_liveState.value.isOfflineFallback) {
            liveClient.sendVisionJpegFrame(base64Jpeg)
        }
    }

    fun captureSnapshotToChat() {
        cameraVisionController.captureSnapshotBase64 { b64 ->
            if (!b64.isNullOrBlank()) {
                if (_liveState.value.isConnected && !_liveState.value.isOfflineFallback) {
                    liveClient.sendVisionJpegFrame(b64)
                    liveClient.sendUserTextTurn("Please inspect the photo I just captured and tell me what you see.")
                    showToast("Photo sent to active Gemini Live session.")
                } else {
                    _pendingImageBase64.value = b64
                    _selectedTab.value = MainTab.CHAT
                    showToast("Photo attached to Chat.")
                }
            } else {
                showToast("Unable to capture photo.")
            }
        }
    }

    fun clearPendingAttachment() {
        _pendingImageBase64.value = null
    }

    fun startScreenVision(resultCode: Int, resultData: Intent) {
        screenVisionController.startWithProjectionResult(resultCode, resultData)
    }

    fun stopScreenVision() {
        screenVisionController.stop()
        _liveState.update { it.copy(screenVisionActive = false) }
    }

    // ── Streaming Chat ──────────────────────────────────────────────────────

    fun sendChatMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _isChatStreaming.value) return
        val currentSettings = settings.value
        val attached = _pendingImageBase64.value
        _pendingImageBase64.value = null

        val userMsg = ChatMessageItem(
            id = "u_${UUID.randomUUID().toString().take(8)}",
            role = "user",
            text = prompt,
            attachmentBase64 = attached
        )

        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertChatMessage(userMsg)
            _isChatStreaming.value = true
            _streamingAssistantDraft.value = ""

            val autoCfg = autoPilotConfig.value
            val pc = companionStatus.value
            val systemPrompt = AssistantPersonality.buildSystemInstruction(
                language = currentSettings.language,
                userName = autoCfg.userName,
                userHonorific = autoCfg.userHonorific,
                assistantName = autoCfg.assistantName,
                memories = if (currentSettings.memoryEnabled) memories.value else emptyList(),
                guides = navigationGuides.value,
                isLiveVoice = false,
                pcCompanionConnected = pc.connected,
                pcTools = pc.tools,
                recallQuery = prompt
            )
            val declarations = AssistantPersonality.buildFunctionDeclarations(
                hardwareToolsEnabled = currentSettings.hardwareToolsEnabled,
                memoryEnabled = currentSettings.memoryEnabled,
                pcTools = if (pc.connected) pc.tools else emptyList()
            )
            val toolLogs = mutableListOf<ToolLogEntry>()
            pendingPcScreenshotForChat.set(null)

            val result = chatClient.streamChat(
                apiKey = currentSettings.geminiApiKey,
                systemInstruction = systemPrompt,
                history = vault.chatMessages.value.dropLast(1),
                userPrompt = prompt,
                attachmentBase64Jpeg = attached,
                functionDeclarations = declarations,
                webSearchEnabled = currentSettings.webSearchEnabled,
                onTokenDelta = { fullSoFar ->
                    _streamingAssistantDraft.value = fullSoFar
                },
                onToolExecuted = { entry ->
                    toolLogs.add(entry)
                },
                executeTool = { name, args ->
                    toolExecutor.execute(name, args)
                },
                consumeToolScreenshotBase64 = {
                    pendingPcScreenshotForChat.getAndSet(null)
                }
            )

            val replyText = when {
                result.error != null && result.finalText.isBlank() -> result.error
                result.finalText.isBlank() -> "Done."
                else -> result.finalText
            }
            vault.upsertChatMessage(
                ChatMessageItem(
                    id = "a_${UUID.randomUUID().toString().take(8)}",
                    role = "assistant",
                    text = replyText,
                    toolLogs = toolLogs
                )
            )
            _streamingAssistantDraft.value = ""
            _isChatStreaming.value = false

            if (result.error == null && currentSettings.spokenRepliesEnabled && !_liveState.value.isActive) {
                speakReply(replyText)
            }
        }
    }

    fun speakReply(text: String) {
        val currentSettings = settings.value
        if (currentSettings.voiceEngine != VoiceEnginePreference.GEMINI_AI || !currentSettings.hasGeminiApiKey) {
            offlineTts.speak(text, currentSettings.language)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val spoke = try {
                CallerIntelligencePipeline.getInstance(appContext)
                    .speakAndAwaitCompletion(text.take(550), currentSettings.language.bcp47)
            } catch (_: Exception) {
                false
            }
            if (!spoke) {
                offlineTts.speak(text, currentSettings.language)
            }
        }
    }

    fun previewVoiceEngine(engine: VoiceEnginePreference = settings.value.voiceEngine) {
        val lang = settings.value.language
        val honorific = autoPilotConfig.value.userName.ifBlank { autoPilotConfig.value.userHonorific.ifBlank { "Sir" } }
        val sample = when (lang) {
            AssistantLanguage.ENGLISH -> "Good day, $honorific. I am JARVIS, at your service."
            AssistantLanguage.BENGLISH -> "Nomoshkar $honorific. Ami JARVIS, aapnar shebay prostut."
            AssistantLanguage.HINGLISH -> "Namaste $honorific. Main JARVIS hoon, aapki seva mein haazir."
        }
        if (engine != VoiceEnginePreference.GEMINI_AI || !settings.value.hasGeminiApiKey) {
            offlineTts.speak(sample, lang)
            showToast("Playing ${engine.label} preview.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val spoke = try {
                CallerIntelligencePipeline.getInstance(appContext)
                    .speakAndAwaitCompletion(sample, lang.bcp47)
            } catch (_: Exception) {
                false
            }
            if (!spoke) {
                offlineTts.speak(sample, lang)
            }
            withContext(Dispatchers.Main) {
                showToast("Playing ${engine.label} preview.")
            }
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            vault.clearChatHistory()
            showToast("Chat history cleared.")
        }
    }

    fun editUserMessage(messageId: String, updatedText: String) {
        val clean = updatedText.trim()
        if (clean.isEmpty() || _isChatStreaming.value) return
        sendChatMessage(clean)
    }

    fun retryAiMessage(messageId: String) {
        if (_isChatStreaming.value) return
        val lastUserMsg = vault.chatMessages.value.lastOrNull { it.role == "user" }?.text ?: return
        sendChatMessage(lastUserMsg)
    }

    fun scheduleActiveTimer(durationSeconds: Int, label: String) {
        val safeSec = durationSeconds.coerceAtLeast(1)
        val newTimer = ActiveTimerItem(
            id = "tmr_${UUID.randomUUID().toString().take(8)}",
            label = label.ifBlank { "Focus Timer" },
            durationSec = safeSec,
            endsAtMs = System.currentTimeMillis() + safeSec * 1000L,
            completed = false
        )
        _activeTimers.update { list -> list + newTimer }
        showToast("Timer started: ${newTimer.label}")
    }

    fun markTimersCompleted(ids: List<String>) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        _activeTimers.update { list ->
            list.map { if (it.id in idSet) it.copy(completed = true) else it }
        }
        showToast("Timer finished!")
    }

    fun dismissActiveTimer(id: String) {
        _activeTimers.update { list -> list.filterNot { it.id == id } }
    }

    // ── Settings, Memory, Guides, Contacts, Reminders & Backup ──────────────

    fun setLanguage(language: AssistantLanguage) {
        settingsStore.update { it.copy(language = language) }
        showToast("Language switched to ${language.displayLabel}")
    }

    fun setThemeMode(mode: JarvisThemeMode) {
        settingsStore.update { it.copy(themeMode = mode) }
    }

    fun toggleLightDarkTheme() {
        val current = settings.value.themeMode
        val next = if (current == JarvisThemeMode.DARK) JarvisThemeMode.LIGHT else JarvisThemeMode.DARK
        settingsStore.update { it.copy(themeMode = next) }
    }

    fun setVoiceEngine(engine: VoiceEnginePreference) {
        settingsStore.update { it.copy(voiceEngine = engine) }
    }

    fun setCallingMode(mode: CallingMode) {
        settingsStore.update { it.copy(callingMode = mode) }
        autoPilotConfigRepo.setCallingMode(mode)
        refreshAutonomousCommData()
        showToast("Calling Mode: ${mode.displayLabel}")
    }

    fun takeOverActiveAiCall() {
        callManager.takeOverActiveCall()
        showToast("Human takeover active — your call.")
    }

    fun endActiveAiCall() {
        callManager.endActiveCall()
    }

    fun saveGeminiApiKey(key: String) {
        val clean = key.trim()
        settingsStore.update { it.copy(geminiApiKey = clean) }
        if (clean.isEmpty()) {
            _apiKeyValidationStatus.value = ""
            showToast("Gemini API key cleared.")
            return
        }
        _isValidatingApiKey.value = true
        _apiKeyValidationStatus.value = "Validating key..."
        showToast("Gemini API key saved locally.")
        viewModelScope.launch {
            val (ok, msg) = GeminiLiveClient.validateApiKey(clean)
            _isValidatingApiKey.value = false
            _apiKeyValidationStatus.value = msg
            if (!ok && !msg.startsWith("Network unreachable")) {
                showToast(msg)
            }
        }
    }

    fun updatePcBridgeConfig(url: String, token: String) {
        settingsStore.update { it.copy(pcBridgeUrl = url.trim(), pcBridgeToken = token.trim()) }
        checkPcCompanion()
    }

    fun setPcBridgeAutoConnect(enabled: Boolean) {
        settingsStore.update { it.copy(pcBridgeAutoConnect = enabled) }
        if (enabled) {
            checkPcCompanion()
        }
    }

    fun checkPcCompanion() {
        val s = settings.value
        viewModelScope.launch {
            val st = pcCompanionClient.checkHealthAndDiscoverTools(s.pcBridgeUrl, s.pcBridgeToken, fetchToolsIfAlreadyConnected = true)
            showToast(
                if (st.connected) "PC Companion online (${st.toolCount} MCP tools, ${st.latencyMs}ms)."
                else st.lastError.ifBlank { "PC Companion offline." }
            )
        }
    }

    private fun scheduleDebouncedAutoBackup() {
        JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault) {
            refreshRotatingSnapshots()
        }
    }

    fun refreshRotatingSnapshots() {
        viewModelScope.launch(Dispatchers.IO) {
            _rotatingSnapshots.value = BackupVaultManager.listRotatingSnapshots(appContext)
        }
    }

    fun restoreRotatingSnapshot(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = try {
                BackupVaultManager.restoreRotatingSnapshot(appContext, fileName, settingsStore, vault)
            } catch (_: Exception) {
                -1
            }
            showToast(if (count >= 0) "Restored $count items from snapshot." else "Unable to restore snapshot.")
        }
    }

    fun addMemory(fact: String, category: MemoryCategory, importance: Int = 3) {
        if (fact.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertMemory(fact = fact, category = category, importance = importance)
            scheduleDebouncedAutoBackup()
        }
    }

    fun updateMemory(id: String, fact: String, category: MemoryCategory, importance: Int) {
        if (fact.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertMemory(fact = fact, category = category, id = id, importance = importance)
            scheduleDebouncedAutoBackup()
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteMemory(id)
            scheduleDebouncedAutoBackup()
        }
    }

    fun addNavigationGuide(appName: String, trigger: String, steps: String) {
        if (appName.isBlank() || steps.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertNavigationGuide(appName, trigger, steps)
            scheduleDebouncedAutoBackup()
        }
    }

    fun deleteNavigationGuide(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteNavigationGuide(id)
            scheduleDebouncedAutoBackup()
        }
    }

    fun syncPhonebookContacts() {
        viewModelScope.launch(Dispatchers.IO) {
            val pulled = deviceController.readDevicePhonebookContacts()
            if (pulled.isEmpty()) {
                showToast("Grant Contacts permission or verify contacts exist on device.")
                return@launch
            }
            vault.replaceSyncedDeviceContacts(pulled)
            settingsStore.update { it.copy(contactsSyncedAtMs = System.currentTimeMillis()) }
            scheduleDebouncedAutoBackup()
            showToast("Synced ${pulled.size} contacts into private vault.")
        }
    }

    fun unsyncPhonebookContacts() {
        viewModelScope.launch(Dispatchers.IO) {
            vault.clearDeviceSyncedContacts()
            settingsStore.update { it.copy(contactsSyncedAtMs = 0L) }
            scheduleDebouncedAutoBackup()
            showToast("Removed device-synced contacts from vault.")
        }
    }

    fun saveContactNickname(contact: ContactRecord, nickname: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanNick = nickname.trim()
            vault.upsertContact(contact.copy(nickname = cleanNick, updatedAtMs = System.currentTimeMillis()))
            if (cleanNick.isNotBlank()) {
                vault.upsertAlias(alias = cleanNick, targetName = contact.name, phone = contact.phone)
            }
            scheduleDebouncedAutoBackup()
            showToast(if (cleanNick.isNotBlank()) "Saved nickname \"$cleanNick\" for ${contact.name}." else "Cleared nickname for ${contact.name}.")
        }
    }

    fun addSpokenAlias(alias: String, targetName: String, phone: String) {
        if (alias.isBlank() || targetName.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertAlias(alias, targetName, phone)
            scheduleDebouncedAutoBackup()
        }
    }

    fun deleteSpokenAlias(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteAlias(id)
            scheduleDebouncedAutoBackup()
        }
    }

    fun addReminder(title: String, notes: String = "", dueAtMs: Long? = null) {
        if (title.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertReminder(
                ReminderItem(
                    id = "rem_${UUID.randomUUID().toString().take(8)}",
                    title = title.trim(),
                    dueAtMs = dueAtMs,
                    notes = notes.trim()
                )
            )
            scheduleDebouncedAutoBackup()
        }
    }

    fun toggleReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.toggleReminderCompleted(id)
            scheduleDebouncedAutoBackup()
        }
    }

    fun deleteReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteReminder(id)
            scheduleDebouncedAutoBackup()
        }
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = BackupVaultManager.exportToDocumentUri(appContext, uri, settingsStore.current, vault)
            showToast(if (ok) "JARVIS Vault Backup exported successfully." else "Backup export failed.")
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = try {
                BackupVaultManager.importFromDocumentUri(appContext, uri, settingsStore, vault)
            } catch (_: Exception) {
                -1
            }
            refreshRotatingSnapshots()
            showToast(if (count >= 0) "Restored $count items from JARVIS backup." else "Invalid backup JSON file.")
        }
    }

    fun buildBackupJsonForClipboard(): String {
        return BackupVaultManager.buildBackupJson(
            settings = settingsStore.current,
            memories = vault.memories.value,
            guides = vault.navigationGuides.value,
            chats = vault.chatMessages.value,
            contacts = vault.contacts.value,
            aliases = vault.contactAliases.value,
            reminders = vault.reminders.value
        )
    }

    fun importBackupFromClipboard(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = try {
                BackupVaultManager.importFromRawJson(rawJson, settingsStore, vault)
            } catch (_: Exception) {
                -1
            }
            refreshRotatingSnapshots()
            showToast(if (count >= 0) "Imported $count items from clipboard JSON." else "Clipboard does not contain valid JARVIS JSON.")
        }
    }

    // ── Autonomous Communication & Call Recordings Vault ────────────────────

    fun refreshAutonomousCommData() {
        viewModelScope.launch(Dispatchers.IO) {
            phoneBridgeClient.ensureBound(forceReconnect = false)
            val statusJson = phoneBridgeClient.getBridgeStatusJson()
            _bridgeStatusText.value = statusJson.optString("statusMessage", "JARVIS Phone Bridge")
            _recentRecordings.value = autonomousDb.getRecentCalls(40)
            _recentIncomingChats.value = JarvisNotificationListenerService.getRecentNotifications()
        }
    }

    fun playOrPauseRecording(recordingId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val cur = briefingManager.stateFlow.value
            if (cur.activeRecordingId == recordingId && cur.isPlaying) {
                briefingManager.handlePlaybackAction(actionRaw = "pause")
            } else if (cur.activeRecordingId == recordingId && cur.isPaused) {
                briefingManager.handlePlaybackAction(actionRaw = "resume")
            } else {
                briefingManager.handlePlaybackAction(actionRaw = "play", targetRecordingId = recordingId)
            }
        }
    }

    fun seekRecordingTo(positionSec: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            briefingManager.handlePlaybackAction(actionRaw = "seek", seekSec = positionSec)
        }
    }

    fun setRecordingSpeed(speed: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            briefingManager.handlePlaybackAction(actionRaw = "speed", speed = speed)
        }
    }

    fun toggleRecordingOutputRoute() {
        viewModelScope.launch(Dispatchers.IO) {
            briefingManager.handlePlaybackAction(actionRaw = "route")
        }
    }

    fun shareRecording(rec: CallRecordingEntity) {
        try {
            val shareUri: Uri? = when {
                rec.filePath.isNotBlank() && java.io.File(rec.filePath).exists() -> {
                    FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        java.io.File(rec.filePath)
                    )
                }
                rec.contentUri.isNotBlank() -> Uri.parse(rec.contentUri)
                else -> null
            }
            if (shareUri == null) {
                showToast("Recording file is unavailable to share.")
                return
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    "JARVIS Call Recording · ${rec.callerName.ifBlank { rec.phoneNumber }}"
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Share Call Recording").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(chooser)
        } catch (_: Exception) {
            showToast("Unable to share recording.")
        }
    }

    fun stopRecordingPlayback() {
        viewModelScope.launch(Dispatchers.IO) {
            briefingManager.handlePlaybackAction(actionRaw = "stop")
        }
    }

    fun deleteRecording(recordingId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            briefingManager.handlePlaybackAction(actionRaw = "delete", targetRecordingId = recordingId)
            _recentRecordings.value = autonomousDb.getRecentCalls(40)
        }
    }

    fun testGeminiCallVoice() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = CallerIntelligencePipeline.runLiveCallVoiceSelfTest(appContext)
            withContext(Dispatchers.Main) {
                showToast(result.optString("message", "Voice check complete."))
            }
        }
    }

    fun runHardwareSelfCheck() {
        if (_diagnosticsState.value.isRunning) return
        viewModelScope.launch(Dispatchers.IO) {
            val finalState = diagnosticsRunner.runFullSelfCheck(settingsStore.current) { progress ->
                _diagnosticsState.value = progress
            }
            val passCount = finalState.probes.count { it.status == com.jarvis.assistant.data.DiagnosticStatus.PASS }
            val failCount = finalState.probes.count { it.status == com.jarvis.assistant.data.DiagnosticStatus.FAIL }
            showToast(
                if (failCount == 0) {
                    "Self-Diagnostic complete: $passCount/${finalState.probes.size} passed."
                } else {
                    "Self-Diagnostic finished: $failCount probe(s) failed."
                }
            )
        }
    }

    fun buildDiagnosticsReportJson(): String {
        val cur = _diagnosticsState.value
        return cur.lastReportJson.ifBlank {
            HardwareDiagnosticsRunner.buildReportJson(
                cur.probes,
                cur.lastRunAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        }
    }

    override fun onCleared() {
        pcCompanionClient.stopAutoConnectHeartbeat()
        screenVisionController.detach()
        offlineSpeechFallback.release()
        stopLiveSession()
        cameraVisionController.unbind()
        offlineTts.shutdown()
        super.onCleared()
    }
}
