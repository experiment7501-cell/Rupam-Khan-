package com.jarvis.assistant.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import com.jarvis.assistant.automation.JarvisSelfAwareness
import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.automation.NativeToolExecutor
import com.jarvis.assistant.autoreply.AutoReplyBriefingCoordinator
import com.jarvis.assistant.autoreply.AutoReplyHistoryCounts
import com.jarvis.assistant.autoreply.AutoReplyHistoryFilter
import com.jarvis.assistant.autoreply.AutoReplyHistoryUiState
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.OemCompatibilityReport
import com.jarvis.assistant.autoreply.OemCompatibilityWizard
import com.jarvis.assistant.autoreply.UnbriefedActivitySummary
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.pcautomation.DeviceElectionLock
import com.jarvis.assistant.pcautomation.ExportedPcDaemonBundle
import com.jarvis.assistant.pcautomation.PcAutoSyncCoordinator
import com.jarvis.assistant.pcautomation.PcAutomationOrchestrator
import com.jarvis.assistant.pcautomation.PcCapabilityRegistry
import com.jarvis.assistant.pcautomation.PcDaemonBundleExporter
import com.jarvis.assistant.pcautomation.PcKillSwitchTriggerKey
import com.jarvis.assistant.pcautomation.PcPairingPayloadParser
import com.jarvis.assistant.pcautomation.PcTunnelBackgroundGuardian
import com.jarvis.assistant.pcautomation.ThreeTierPcSafetyGuard
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.pcautomation.ZeroTouchTunnelSnapshot
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.ChatSessionMode
import com.jarvis.assistant.data.ChatSessionRecord
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactFileImporter
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.DailyLiveMemoryManager
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.EntryTrigger
import com.jarvis.assistant.data.JarvisAutoBackupWorker
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveHubMode
import com.jarvis.assistant.data.LiveSessionSegmentRecord
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.PendingSessionDelete
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReturnContextPayload
import com.jarvis.assistant.data.SessionTitleGenerator
import com.jarvis.assistant.data.ToolLogEntry
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.ArbitratorPriorityTier
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.ConversationalHyperAwarenessEngine
import com.jarvis.assistant.hyperawareness.DirectedSpeechGate
import com.jarvis.assistant.hyperawareness.EpisodicEmotionalTone
import com.jarvis.assistant.hyperawareness.EpisodicMemoryCategory
import com.jarvis.assistant.hyperawareness.EpisodicSourceType
import com.jarvis.assistant.hyperawareness.JarvisGlobalArbitrator
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.BondStage
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.PlayfulTtsModulator
import com.jarvis.assistant.hyperawareness.ProactiveBriefingDigest
import com.jarvis.assistant.hyperawareness.ProactiveBriefingManager
import com.jarvis.assistant.hyperawareness.SessionEntryMode
import com.jarvis.assistant.hyperawareness.UnifiedConversationMemory
import com.jarvis.assistant.hyperawareness.UnifiedDialogueRole
import com.jarvis.assistant.hyperawareness.UnifiedDialogueSurface
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.UnifiedMemoryEntry
import com.jarvis.assistant.hyperawareness.UnifiedMemoryFilter
import com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository
import com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
import com.jarvis.assistant.macro.MacroAgentOrchestrator
import com.jarvis.assistant.macro.MacroConfirmationDecision
import com.jarvis.assistant.macro.MacroExecutionState
import com.jarvis.assistant.macro.MacroSafetyGate
import com.jarvis.assistant.reminders.ReminderAlarmScheduler
import com.jarvis.assistant.reminders.ReminderLiveEvents
import com.jarvis.assistant.reminders.ReminderNotificationHelper
import com.jarvis.assistant.reminders.ReminderPermissionHealth
import com.jarvis.assistant.reminders.ReminderRecurrenceEngine
import com.jarvis.assistant.reminders.ReminderVoiceCacheManager
import com.jarvis.assistant.vision.CameraVisionController
import com.jarvis.assistant.vision.HardwareTorchController
import com.jarvis.assistant.vision.ScreenVisionController
import com.jarvis.assistant.vision.ScreenVisionGate
import com.jarvis.assistant.vision.ScreenVisionGateState
import com.jarvis.assistant.vision.ScreenVisionState
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiChatClient
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GreetingDecision
import com.jarvis.assistant.voice.GreetingModality
import com.jarvis.assistant.voice.GreetingSegmentGuard
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import com.jarvis.assistant.voice.LiveWebSearchEngine
import com.jarvis.assistant.voice.NativeAudioEngine
import com.jarvis.assistant.voice.OnlineConnectivityMonitor
import com.jarvis.assistant.voice.PendingRetryKind
import com.jarvis.assistant.voice.PendingRetryQueue
import com.jarvis.assistant.voice.PendingRetryTrigger
import com.jarvis.assistant.voice.ReturnContextBuilder
import com.jarvis.assistant.voice.SearchDepth
import com.jarvis.assistant.voice.SearchResult
import com.jarvis.assistant.voice.SituationalGreetingEngine
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class ActiveModalSheet {
    NONE,
    SETTINGS,
    CONTACTS,
    HISTORY,
    MEMORY_AND_GUIDES,
    REMINDERS,
    AUTONOMOUS_COMM,
    SECURITY_SENTINEL,
    DEVELOPER_VAULT
}

@androidx.annotation.Keep
data class ChatErrorBannerState(
    val message: String,
    val failedPrompt: String,
    val httpStatus: Int = 0,
    val modelId: String = "",
    val retryable: Boolean = true
)

/**
 * JARVIS V6 — 1-tap (`ONE_TURN`) or long-press (`STICKY`) deep reasoning toggle in ChatScreen.
 */
enum class ThinkDeeperMode {
    OFF,
    ONE_TURN,
    STICKY
}

/**
 * Central Pure-Native MVVM ViewModel coordinating Settings, Local Vault, Direct Gemini Live
 * WebSocket Voice/Vision, Streaming Chat SSE, CameraX Vision, Native Hardware Tools,
 * PC Companion MCP Bridge, and Autonomous Message Auto-Reply.
 */
class JarvisMainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    val settingsStore = JarvisSettingsStore.getInstance(appContext)
    val vault = JarvisVaultDatabase.getInstance(appContext)
    val dailyMemoryManager = DailyLiveMemoryManager(vault)
    val autoReplyConfigRepo = UserConfigRepository.getInstance(appContext)
    val autonomousDb = JarvisAutonomousDatabase.getInstance(appContext)
    val unifiedMemoryRepo = UnifiedMemoryRepository.getInstance(appContext)

    val deviceController = NativeDeviceController(appContext)
    val torchController = HardwareTorchController.getInstance(appContext)
    val cameraVisionController = CameraVisionController(appContext)
    val screenVisionController = ScreenVisionController(appContext)
    val zeroTouchPcTunnel: ZeroTouchPcTunnel = ZeroTouchPcTunnel.getInstance(appContext)
    val audioEngine = NativeAudioEngine(appContext)

    private val _thinkDeeperMode = MutableStateFlow(ThinkDeeperMode.OFF)
    val thinkDeeperMode: StateFlow<ThinkDeeperMode> = _thinkDeeperMode.asStateFlow()

    fun onTapThinkDeeper() {
        _thinkDeeperMode.value = when (_thinkDeeperMode.value) {
            ThinkDeeperMode.OFF -> ThinkDeeperMode.ONE_TURN
            ThinkDeeperMode.ONE_TURN, ThinkDeeperMode.STICKY -> ThinkDeeperMode.OFF
        }
    }

    fun onLongPressThinkDeeper() {
        _thinkDeeperMode.value = when (_thinkDeeperMode.value) {
            ThinkDeeperMode.STICKY -> ThinkDeeperMode.OFF
            ThinkDeeperMode.OFF, ThinkDeeperMode.ONE_TURN -> ThinkDeeperMode.STICKY
        }
    }

    private val pendingLiveBriefingIds = AtomicReference<List<String>>(emptyList())
    private val pendingLiveKickoffPrompt = AtomicReference<String?>(null)
    private val liveBriefingKickoffSent = AtomicBoolean(false)
    private val latestChatBriefingIds = AtomicReference<List<String>>(emptyList())

    private val activeSegmentIdRef = AtomicReference<String?>(null)
    private val activeDayKeyRef = AtomicReference<String?>(null)
    private val activeHubModeRef = AtomicReference(LiveHubMode.VOICE)
    private val isReconnectCycle = AtomicBoolean(false)
    private val greetedSegmentIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val pendingReturnGreetingTurn = AtomicBoolean(false)
    private val greetingInterruptedByBargeIn = AtomicBoolean(false)
    private val pendingBriefingWatermarkTs = AtomicLong(0L)
    private val lastActiveReturnContextRef = AtomicReference<ReturnContextPayload?>(null)
    private val greetingSegmentGuard = GreetingSegmentGuard()
    private val lastGreetingDecisionRef = AtomicReference<GreetingDecision?>(null)
    private val lastActiveTopicHintRef = AtomicReference("")
    private var lastObservedWebSearchEnabled: Boolean = settingsStore.webSearchEnabled.value

    private val sharedWebSearchEngine = LiveWebSearchEngine(appContext = appContext)
    private var pendingRetryWakeJob: Job? = null
    val pendingRetryQueue: PendingRetryQueue = PendingRetryQueue(
        persistenceFile = File(appContext.filesDir, "jarvis_pending_retries.json"),
        onScheduleWake = { trigger, delayMs ->
            if (trigger == PendingRetryTrigger.COOLDOWN_END) {
                pendingRetryWakeJob?.cancel()
                pendingRetryWakeJob = viewModelScope.launch(Dispatchers.IO) {
                    delay(delayMs.coerceAtLeast(1_000L))
                    drainPendingReadOnlyRetries(PendingRetryTrigger.COOLDOWN_END)
                }
            }
        }
    )
    private val chatClient: GeminiChatClient = GeminiChatClient(
        appContext = appContext,
        sharedWebSearchEngine = sharedWebSearchEngine
    )
    private val toolExecutor: NativeToolExecutor = NativeToolExecutor(
        appContext = appContext,
        settingsStore = settingsStore,
        vault = vault,
        deviceController = deviceController,
        torchController = torchController,
        getLatestBriefingBatchIds = {
            pendingLiveBriefingIds.get().ifEmpty { latestChatBriefingIds.get() }
        },
        onBriefingMarked = {
            pendingLiveBriefingIds.set(emptyList())
            pendingLiveKickoffPrompt.set(null)
            latestChatBriefingIds.set(emptyList())
        },
        onForgetRecentLiveMemory = { query, lastTurnCount ->
            val targetDayKey = activeDayKeyRef.get()?.takeIf { it.isNotBlank() }
                ?: JarvisVaultDatabase.formatDayKey()
            val outcome = dailyMemoryManager.forgetRecentLiveMemory(
                dayKey = targetDayKey,
                lastTurnCount = lastTurnCount,
                query = query
            )
            if (_activeSessionId.value == "hub_$targetDayKey") {
                _activeSessionMessages.value = vault.queryMessagesForSession("hub_$targetDayKey")
            }
            JSONObject()
                .put("ok", true)
                .put("removed_turns", outcome.removedTurns)
                .put("deactivated_facts", outcome.deactivatedFacts)
                .put(
                    "message",
                    "Erased ${outcome.removedTurns} recent turn(s) and ${outcome.deactivatedFacts} matching fact(s) from today's memory."
                )
        },
        liveWebSearchEngine = sharedWebSearchEngine
    )

    private val voiceSessionRequested = AtomicBoolean(false)
    private val voiceSessionWithCamera = AtomicBoolean(false)
    private val interruptedByNetworkDrop = AtomicBoolean(false)
    private val pendingPcScreenshotForChat = AtomicReference<String?>(null)
    private var activeChatJob: Job? = null
    private var speakJob: Job? = null
    private var autoTitleJob: Job? = null
    private var historySearchJob: Job? = null
    private var undoDeleteJob: Job? = null
    private var segmentHeartbeatJob: Job? = null
    private var compactionJob: Job? = null
    private var liveSessionLaunchJob: Job? = null
    private var liveTurnPipelineJob: Job? = null
    private val livePostTurnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingLiveTurnTextRef = AtomicReference<String?>(null)
    private val pendingUncommittedUserLine = AtomicReference("")
    private val userTurnAwaitingFreshUtterance = AtomicBoolean(true)
    private val liveTranscriptBubbleOrderer = com.jarvis.assistant.voice.LiveTranscriptBubbleOrderer()
    private val liveHistoryPersistMutex = Mutex()
    private val liveBubbleSessionEpoch = AtomicLong(System.currentTimeMillis())
    @Volatile
    private var lastCommittedLiveUserTurn: Pair<String, Long>? = null
    private val activeChatGeneration = AtomicLong(0L)
    @Volatile
    private var activeLiveHistorySessionId: String? = null
    private var bgVoiceConsecutiveSpeechCount = 0
    private var lastBgSpeechChunkMs = 0L

    @Volatile
    private var pendingEnableAllTimeBgVoice = false

    @Volatile
    private var bgVoiceStandbyRequested = false

    @Volatile
    private var lastLiveSessionStoppedAtMs = 0L

    private val _combinedAudioLevel = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _combinedAudioLevel.asStateFlow()

    val settings: StateFlow<JarvisSettings> = settingsStore.settings
    val chatSessions: StateFlow<List<ChatSessionRecord>> = vault.chatSessions
    val chatMessages: StateFlow<List<ChatMessageItem>> = vault.chatMessages
    val historyMessages: StateFlow<List<ChatMessageItem>> = vault.historyMessages
    val memories: StateFlow<List<MemoryItem>> = vault.memories
    val navigationGuides: StateFlow<List<NavigationGuideItem>> = vault.navigationGuides
    val contacts: StateFlow<List<ContactRecord>> = vault.contacts
    val contactAliases: StateFlow<List<ContactAliasRecord>> = vault.contactAliases
    val reminders: StateFlow<List<ReminderItem>> = vault.reminders

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val _activeSessionMessages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val activeSessionMessages: StateFlow<List<ChatMessageItem>> = _activeSessionMessages.asStateFlow()

    private val _activeSessionSegments = MutableStateFlow<List<LiveSessionSegmentRecord>>(emptyList())
    val activeSessionSegments: StateFlow<List<LiveSessionSegmentRecord>> = _activeSessionSegments.asStateFlow()

    private val _historySearchQuery = MutableStateFlow("")
    val historySearchQuery: StateFlow<String> = _historySearchQuery.asStateFlow()

    private val _filteredHistorySessions = MutableStateFlow<List<ChatSessionRecord>>(emptyList())
    val filteredHistorySessions: StateFlow<List<ChatSessionRecord>> = _filteredHistorySessions.asStateFlow()

    private val _pendingUndoDelete = MutableStateFlow<PendingSessionDelete?>(null)
    val pendingUndoDelete: StateFlow<PendingSessionDelete?> = _pendingUndoDelete.asStateFlow()

    val activeSession: StateFlow<ChatSessionRecord?> = combine(
        chatSessions,
        activeSessionId,
        pendingUndoDelete
    ) { sessions, activeId, pending ->
        if (activeId == null || pending?.session?.id == activeId) null
        else sessions.firstOrNull { it.id == activeId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val latestReplySession: StateFlow<ChatSessionRecord?> = combine(
        chatSessions,
        pendingUndoDelete
    ) { sessions, pending ->
        sessions
            .filter { it.id != pending?.session?.id && (it.messageCount > 0 || it.lastMessagePreview.isNotBlank()) }
            .maxByOrNull { it.updatedAtMs }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val autoReplyConfig: StateFlow<UserPersonalizationConfig> = autoReplyConfigRepo.configFlow
    val unbriefedAutoReplySummary: StateFlow<UnbriefedActivitySummary> = AutoReplyBriefingCoordinator.unbriefedSummaryFlow
    val zeroTouchTunnelSnapshot: StateFlow<ZeroTouchTunnelSnapshot> = zeroTouchPcTunnel.snapshot
    val companionStatus: StateFlow<CompanionStatus> = zeroTouchPcTunnel.snapshot.map { snap ->
        CompanionStatus(
            connected = snap.isConnected,
            url = if (snap.resolvedIp.isNotBlank()) "wss://${snap.resolvedIp}:${snap.wssPort}" else "",
            version = if (snap.isConnected) "5.6-E2EE" else "",
            platform = if (snap.isConnected) "Windows" else "",
            hostname = snap.deviceName,
            latencyMs = snap.rttLatencyMs.coerceAtLeast(0L),
            toolCount = if (snap.isConnected) PcCapabilityRegistry.allCapabilities.size else 0,
            tools = if (snap.isConnected) {
                PcCapabilityRegistry.allCapabilities.map { spec ->
                    com.jarvis.assistant.data.CompanionToolSchema(
                        name = spec.codeName,
                        description = "${spec.id} ${spec.title} (${spec.riskTier.wireValue})"
                    )
                }
            } else {
                emptyList()
            },
            lastError = if (snap.isConnected) "" else snap.statusDetail
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CompanionStatus())
    val screenVisionState: StateFlow<ScreenVisionState> = screenVisionController.state
    val screenVisionGateState: StateFlow<ScreenVisionGateState> = ScreenVisionGate.state
    val isTorchOn: StateFlow<Boolean> = torchController.isTorchOn
    private val macroOrchestrator: MacroAgentOrchestrator = MacroAgentOrchestrator.getInstance(appContext)
    val macroState: StateFlow<MacroExecutionState> = macroOrchestrator.state
    private val _macroConfirmationFocusNonce = MutableStateFlow(0)
    val macroConfirmationFocusNonce: StateFlow<Int> = _macroConfirmationFocusNonce.asStateFlow()

    // Phase 4 Hyper-Awareness, Unified Memory, Companion Brain & Global Arbitrator Flows
    val unifiedMemories: StateFlow<List<UnifiedMemoryEntry>> = unifiedMemoryRepo.unifiedMemories
    private val _memoryBankInitialFilter = MutableStateFlow(UnifiedMemoryFilter.ALL)
    val memoryBankInitialFilter: StateFlow<UnifiedMemoryFilter> = _memoryBankInitialFilter.asStateFlow()
    val liveVoiceAwareness: StateFlow<LiveVoiceAwarenessSnapshot> = ConversationalHyperAwarenessEngine.snapshot
    val arbitratorState: StateFlow<ArbitratorState> = JarvisGlobalArbitrator.state
    val acousticHardwareStatus: StateFlow<AcousticHardwareStatus> = VoiceHardwareResilienceManager.hardwareStatus
    private val _bondState = MutableStateFlow(CompanionBondStateRecord())
    val bondState: StateFlow<CompanionBondStateRecord> = _bondState.asStateFlow()
    private val _affectiveState = MutableStateFlow(com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord())
    val affectiveState: StateFlow<com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord> = _affectiveState.asStateFlow()
    val acousticMoodSnapshot: StateFlow<com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot> =
        com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.snapshotFlow
    private val _unresolvedImprintCount = MutableStateFlow(0)
    val unresolvedImprintCount: StateFlow<Int> = _unresolvedImprintCount.asStateFlow()
    val activeBriefingDigest: StateFlow<ProactiveBriefingDigest?> = ProactiveBriefingManager.activeBriefingDigest
    private val _live5sTestCountdownSec = MutableStateFlow(0)
    val live5sTestCountdownSec: StateFlow<Int> = _live5sTestCountdownSec.asStateFlow()

    // V5 Living Soul, 5-Tap Hidden Developer Vault (in-memory only — auto-relocks on restart) & Bio-Clock Simulator
    val companionDisplayName: StateFlow<String> =
        com.jarvis.assistant.hyperawareness.IdentityRenameBridge.displayNameFlow
    private val _isDeveloperVaultUnlocked = MutableStateFlow(false)
    val isDeveloperVaultUnlocked: StateFlow<Boolean> = _isDeveloperVaultUnlocked.asStateFlow()
    private val _simulatedBioClockPreset = MutableStateFlow(
        com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset.REAL_CLOCK_AUTO
    )
    val simulatedBioClockPreset: StateFlow<com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset> =
        _simulatedBioClockPreset.asStateFlow()
    private val _v5DiagnosticsSummary = MutableStateFlow(
        com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary()
    )
    val v5DiagnosticsSummary: StateFlow<com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary> =
        _v5DiagnosticsSummary.asStateFlow()
    val lastTurnDiagnostics: StateFlow<com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot> =
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.lastTurnSnapshot
    val pipelineDiagnosticErrors: StateFlow<List<com.jarvis.assistant.hyperawareness.PipelineDiagnosticError>> =
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recentErrors
    val pcAutomationLabSnapshot: StateFlow<com.jarvis.assistant.pcautomation.PcAutomationLabSnapshot> =
        com.jarvis.assistant.pcautomation.LearnedPcSkillRepository.getInstance(appContext).labSnapshot
    val silentHoldState: StateFlow<com.jarvis.assistant.voice.SilentHoldMuteSnapshot> =
        com.jarvis.assistant.voice.SilentHoldMuteController.snapshot
    val proactiveFollowUpState: StateFlow<com.jarvis.assistant.voice.ProactiveFollowUpSnapshot> =
        com.jarvis.assistant.voice.ProactiveFollowUpMicController.snapshot
    private val homeLogoTapTimestamps = ArrayDeque<Long>(6)
    @Volatile
    private var developerVaultUnlockedAtMs: Long = 0L
    private var lastUserChatTopicForParking: String = ""
    private var lastUserLiveTopicForParking: String = ""

    private var live5sTestJob: Job? = null
    private val activeSessionEntryModeRef = AtomicReference(SessionEntryMode.USER_EXPLICIT_WAKE)
    private val proactiveContinuationPromoted = AtomicBoolean(false)

    private val _selectedTab = MutableStateFlow(MainTab.HOME)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _activeSheet = MutableStateFlow(ActiveModalSheet.NONE)
    val activeSheet: StateFlow<ActiveModalSheet> = _activeSheet.asStateFlow()

    val welcomeGateState: StateFlow<com.jarvis.assistant.ui.onboarding.WelcomeGateState> =
        com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.state

    private val _settingsFocusTarget = MutableStateFlow(com.jarvis.assistant.ui.onboarding.SettingsFocusTarget.NONE)
    val settingsFocusTarget: StateFlow<com.jarvis.assistant.ui.onboarding.SettingsFocusTarget> =
        _settingsFocusTarget.asStateFlow()

    private val _manualQuickGuideOpen = MutableStateFlow(false)
    val manualQuickGuideOpen: StateFlow<Boolean> = _manualQuickGuideOpen.asStateFlow()

    private val _reopenSettingsAfterQuickGuide = MutableStateFlow(false)
    val reopenSettingsAfterQuickGuide: StateFlow<Boolean> = _reopenSettingsAfterQuickGuide.asStateFlow()

    private val _autonomousCommInitialTab = MutableStateFlow(0)
    val autonomousCommInitialTab: StateFlow<Int> = _autonomousCommInitialTab.asStateFlow()

    private val _showAccessibilityDisclosure = MutableStateFlow(false)
    val showAccessibilityDisclosure: StateFlow<Boolean> = _showAccessibilityDisclosure.asStateFlow()

    private val _eyeFreeVoiceModeEnabled = MutableStateFlow(
        com.jarvis.assistant.voice.EyeFreeAccessibilityNarrator.isManualEyeFreeEnabled(appContext)
    )
    val eyeFreeVoiceModeEnabled: StateFlow<Boolean> = _eyeFreeVoiceModeEnabled.asStateFlow()

    private val _learnedAppHintsCount = MutableStateFlow(
        runCatching { com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(appContext).count() }.getOrDefault(0)
    )
    val learnedAppHintsCount: StateFlow<Int> = _learnedAppHintsCount.asStateFlow()

    fun requestOpenAccessibilitySettings() {
        val a11yActive = com.jarvis.assistant.JarvisAccessibilityService.isConnected(appContext) ||
            permissionsHealth.value.accessibilityEnabled
        if (com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore.shouldShowDisclosureBeforeSettings(a11yActive)) {
            com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore.recordShown()
            _showAccessibilityDisclosure.value = true
        } else {
            deviceController.openAndroidSettingsScreen("accessibility")
        }
    }

    fun onAccessibilityDisclosureAgreed() {
        _showAccessibilityDisclosure.value = false
        com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore.recordAgreed(appContext)
        runCatching {
            appContext.startActivity(
                com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore.openAccessibilitySettingsIntent()
            )
        }.onFailure {
            deviceController.openAndroidSettingsScreen("accessibility")
        }
    }

    fun onAccessibilityDisclosureDeclined() {
        _showAccessibilityDisclosure.value = false
        com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore.recordDeclined(appContext)
        showToast("Accessibility not enabled. Voice Q&A remains active.")
    }

    fun setEyeFreeVoiceModeEnabled(enabled: Boolean) {
        com.jarvis.assistant.voice.EyeFreeAccessibilityNarrator.setManualEyeFreeEnabled(appContext, enabled)
        _eyeFreeVoiceModeEnabled.value = enabled
        showToast(if (enabled) "Eye-Free Voice Mode enabled." else "Eye-Free Voice Mode disabled.")
    }

    fun refreshLearnedAppHintsCount() {
        _learnedAppHintsCount.value = runCatching {
            com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(appContext).count()
        }.getOrDefault(0)
    }

    fun clearLearnedAppHints() {
        val removed = runCatching { toolExecutor.clearLearnedAppHints() }.getOrDefault(0)
        _learnedAppHintsCount.value = 0
        showToast("Cleared $removed learned app hint${if (removed == 1) "" else "s"}.")
    }

    private val _liveState = MutableStateFlow(LiveSessionUiState())
    val liveState: StateFlow<LiveSessionUiState> = _liveState.asStateFlow()

    private val _isChatStreaming = MutableStateFlow(false)
    val isChatStreaming: StateFlow<Boolean> = _isChatStreaming.asStateFlow()

    private val _streamingAssistantDraft = MutableStateFlow("")
    val streamingAssistantDraft: StateFlow<String> = _streamingAssistantDraft.asStateFlow()

    private val _chatErrorState = MutableStateFlow<ChatErrorBannerState?>(null)
    val chatErrorState: StateFlow<ChatErrorBannerState?> = _chatErrorState.asStateFlow()

    val resolvedModelsState: StateFlow<com.jarvis.assistant.voice.ResolvedModelsSnapshot> =
        com.jarvis.assistant.voice.GeminiModelResolver.stateFlow

    val modelRuntimeState: StateFlow<com.jarvis.assistant.voice.ModelRuntimeState> =
        com.jarvis.assistant.voice.GeminiModelResolver.runtimeStateFlow

    private val _pendingImageBase64 = MutableStateFlow<String?>(null)
    val pendingImageBase64: StateFlow<String?> = _pendingImageBase64.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<com.jarvis.assistant.data.PendingChatAttachment?>(null)
    val pendingAttachment: StateFlow<com.jarvis.assistant.data.PendingChatAttachment?> = _pendingAttachment.asStateFlow()

    private val _permissionsHealth = MutableStateFlow(DevicePermissionsHealth())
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
    private var apiKeyValidationJob: Job? = null

    private val _reminderPermissionHealth = MutableStateFlow(ReminderPermissionHealth())
    val reminderPermissionHealth: StateFlow<ReminderPermissionHealth> = _reminderPermissionHealth.asStateFlow()

    private val _ringingReminders = MutableStateFlow<List<ReminderItem>>(emptyList())
    val ringingReminders: StateFlow<List<ReminderItem>> = _ringingReminders.asStateFlow()

    private val _recentIncomingChats = MutableStateFlow<List<IncomingChatNotification>>(emptyList())
    val recentIncomingChats: StateFlow<List<IncomingChatNotification>> = _recentIncomingChats.asStateFlow()

    private val _autoReplyHistoryState = MutableStateFlow(AutoReplyHistoryUiState())
    val autoReplyHistoryState: StateFlow<AutoReplyHistoryUiState> = _autoReplyHistoryState.asStateFlow()
    private var autoReplyHistoryLoadJob: Job? = null

    private val _oemCompatibilityReport = MutableStateFlow(
        OemCompatibilityWizard.defaultReportPlaceholder()
    )
    val oemCompatibilityReport: StateFlow<OemCompatibilityReport> = _oemCompatibilityReport.asStateFlow()

    private val _lastExportedPcBundle = MutableStateFlow<ExportedPcDaemonBundle?>(null)
    val lastExportedPcBundle: StateFlow<ExportedPcDaemonBundle?> = _lastExportedPcBundle.asStateFlow()

    private val assistantTurnBuffer = StringBuilder()
    @Volatile
    private var lastHoldBackoffRecordedAtMs: Long = 0L
    private val liveTurnRequestedAtNs = java.util.concurrent.atomic.AtomicLong(0L)
    private val liveTurnTtftRecorded = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun hardStopAllAudioAndJobs() {
        audioEngine.interruptPlayback()
        val pivot = com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot(reason = "hard_stop")
        if (zeroTouchTunnelSnapshot.value.isConnected) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val env = org.json.JSONObject()
                        .put("type", "rpc_request")
                        .put("method", "sky_abort_epoch")
                        .put("task_epoch", pivot.nextEpoch)
                        .put("reason", "hard_stop")
                    com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(appContext).sendPushEnvelope(env)
                }
            }
        }
        runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
        runCatching { chatClient.cancelActiveStream() }
        speakJob?.cancel()
        speakJob = null
        live5sTestJob?.cancel()
        live5sTestJob = null
        com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager.onTtsFinished()
        assistantTurnBuffer.clear()
    }

    private fun appendStreamingTranscriptChunk(chunk: String) {
        if (chunk.isEmpty()) return
        com.jarvis.assistant.voice.LiveCaptionSanitizer.appendCleanStreamDelta(
            buffer = assistantTurnBuffer,
            incomingRaw = chunk
        )
    }

    private data class InternalLiveTurn(
        val mode: String,
        val userText: String,
        val assistantText: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val internalLiveTurns = ArrayDeque<InternalLiveTurn>()
    private val internalLiveLock = Any()

    private fun flushPendingUserBubbleBeforeToolOrAssistant(mode: String) {
        val flushedUser = liveTranscriptBubbleOrderer.flushPendingUserBeforeAssistantOrTool()
        if (flushedUser != null) {
            pendingUncommittedUserLine.set("")
            recordInternalLiveTurn(
                mode = mode,
                userText = flushedUser.text,
                assistantText = "",
                explicitUserTimestampMs = flushedUser.timestampMs,
                explicitUserMessageId = "hub_u_${liveBubbleSessionEpoch.get()}_${flushedUser.turnId}"
            )
            return
        }
        val fallbackPending = pendingUncommittedUserLine.getAndSet("").trim()
        if (fallbackPending.isNotEmpty()) {
            recordInternalLiveTurn(mode = mode, userText = fallbackPending, assistantText = "")
        }
    }

    private fun recordInternalLiveTurn(
        mode: String,
        userText: String,
        assistantText: String,
        explicitUserTimestampMs: Long? = null,
        explicitUserMessageId: String? = null
    ) {
        val rawUser = userText.trim()
        val cleanAssistant = assistantText.trim()
        val nowMs = System.currentTimeMillis()
        val cleanUser = synchronized(internalLiveLock) {
            val deduplicatedUser = if (rawUser.isNotEmpty() &&
                lastCommittedLiveUserTurn?.let { (prevText, prevTs) ->
                    prevText.equals(rawUser, ignoreCase = true) && (nowMs - prevTs) in 0L..5_000L
                } == true
            ) {
                ""
            } else {
                rawUser
            }
            if (deduplicatedUser.isEmpty() && cleanAssistant.isEmpty()) return
            if (deduplicatedUser.isNotEmpty()) {
                lastCommittedLiveUserTurn = deduplicatedUser to nowMs
            }
            internalLiveTurns.addLast(InternalLiveTurn(mode = mode, userText = deduplicatedUser, assistantText = cleanAssistant, timestampMs = explicitUserTimestampMs ?: nowMs))
            while (internalLiveTurns.size > 24) {
                internalLiveTurns.removeFirst()
            }
            deduplicatedUser
        }
        persistLiveOrVoiceTurnToHistory(
            mode = mode,
            userText = cleanUser,
            assistantText = cleanAssistant,
            explicitUserTimestampMs = explicitUserTimestampMs,
            explicitUserMessageId = explicitUserMessageId
        )
        if (cleanUser.isNotBlank() && !_liveState.value.isIncognitoLive && settings.value.memoryEnabled) {
            launchTurn1MemoryExtraction(userText = cleanUser, sourceLabel = "turn1_live")
        }
    }

    private val turn1MemoryExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w("JarvisMainVM", "Turn-1 memory coroutine error guarded: ${throwable.message}")
    }

    private fun launchTurn1MemoryExtraction(userText: String, sourceLabel: String) {
        val clean = userText.trim()
        if (clean.isEmpty()) return
        val keySnap = settings.value.geminiApiKey
        viewModelScope.launch(Dispatchers.IO + turn1MemoryExceptionHandler) {
            try {
                com.jarvis.assistant.hyperawareness.Turn1UserMemoryExtractor.extractAndPersistTurn1Facts(
                    context = appContext,
                    vault = vault,
                    userText = clean,
                    apiKey = keySnap,
                    sourceLabel = sourceLabel,
                    onMemoryUpdated = { runCatching { vault.queryMemories() } }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w("JarvisMainVM", "Turn-1 memory extraction guarded ($sourceLabel): ${t.message}")
            }
        }
    }

    /**
     * Persists finalized Live Voice, Home Hub Voice, Camera Vision, and Screen Share turns
     * into Today's unified Daily Live Hub (`1 Calendar Day = 1 Master Live Thread`), unless
     * Ephemeral Incognito Live Mode (`isIncognitoLive`) is active.
     */
    private fun persistLiveOrVoiceTurnToHistory(
        mode: String,
        userText: String,
        assistantText: String,
        explicitUserTimestampMs: Long? = null,
        explicitUserMessageId: String? = null
    ) {
        if (_liveState.value.isIncognitoLive) return
        val isVisualTurn = mode == "live_vision" ||
            voiceSessionWithCamera.get() ||
            _liveState.value.cameraVisionActive ||
            _liveState.value.screenVisionActive
        val resolvedHubMode = when {
            _liveState.value.screenVisionActive -> LiveHubMode.SCREEN
            mode == "live_vision" || _liveState.value.cameraVisionActive -> LiveHubMode.CAMERA
            else -> activeHubModeRef.get()
        }
        val nowMs = System.currentTimeMillis()
        val dayKey = activeDayKeyRef.get()?.takeIf { it.isNotBlank() }
            ?: JarvisVaultDatabase.formatDayKey(nowMs)
        val segId = activeSegmentIdRef.get()
        val activeLangWire = settings.value.language.wireValue

        livePostTurnScope.launch {
            liveHistoryPersistMutex.withLock {
                runCatching {
                    val pendingId = _pendingUndoDelete.value?.session?.id
                    if (pendingId == "hub_$dayKey") return@runCatching

                    var latestMemState: com.jarvis.assistant.data.DailyMemoryState? = null
                    var targetSessionId = "hub_$dayKey"

                    if (userText.isNotEmpty()) {
                        val userMsgTs = explicitUserTimestampMs ?: nowMs
                        val (sess, stateAfterUser) = if (!explicitUserMessageId.isNullOrBlank()) {
                            vault.appendDailyHubTurn(
                                dayKey = dayKey,
                                segmentId = segId,
                                role = "user",
                                text = userText,
                                timestampMs = userMsgTs,
                                languageWire = activeLangWire,
                                mode = resolvedHubMode,
                                isVisualTurn = isVisualTurn,
                                messageId = explicitUserMessageId
                            )
                        } else {
                            vault.appendDailyHubTurn(
                                dayKey = dayKey,
                                segmentId = segId,
                                role = "user",
                                text = userText,
                                timestampMs = userMsgTs,
                                languageWire = activeLangWire,
                                mode = resolvedHubMode,
                                isVisualTurn = isVisualTurn
                            )
                        }
                        targetSessionId = sess.id
                        latestMemState = stateAfterUser
                    }
                    if (assistantText.isNotEmpty()) {
                        val (sess, stateAfterAssistant) = vault.appendDailyHubTurn(
                            dayKey = dayKey,
                            segmentId = segId,
                            role = "assistant",
                            text = assistantText,
                            timestampMs = nowMs + 1L,
                            languageWire = activeLangWire,
                            mode = resolvedHubMode,
                            isVisualTurn = isVisualTurn
                        )
                        targetSessionId = sess.id
                        latestMemState = stateAfterAssistant
                    }

                    activeLiveHistorySessionId = targetSessionId
                    if (_activeSessionId.value == targetSessionId) {
                        _activeSessionMessages.value = vault.queryMessagesForSession(targetSessionId)
                        _activeSessionSegments.value = vault.getSegmentsForDay(dayKey)
                    }

                    if ((latestMemState?.turnsSinceCompaction ?: 0) >= DailyLiveMemoryManager.COMPACT_EVERY_ASSISTANT_TURNS) {
                        triggerRollingCompactionAsync(dayKey = dayKey, force = false)
                    }
                }.onFailure { err ->
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        component = "LiveHistoryPersist",
                        message = "Failed persisting live turn to daily hub",
                        throwable = err
                    )
                }
            }
        }
    }

    private fun triggerRollingCompactionAsync(dayKey: String, force: Boolean) {
        compactionJob?.cancel()
        compactionJob = viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = settings.value
            dailyMemoryManager.compactDayMemory(
                dayKey = dayKey,
                apiKey = currentSettings.geminiApiKey,
                isOnline = onlineConnectivityMonitor.checkCurrentlyOnline(),
                force = force
            )
        }
    }

    val onlineConnectivityMonitor: OnlineConnectivityMonitor = OnlineConnectivityMonitor(appContext) { online ->
        handleConnectivityTransition(online)
    }

    val isNetworkOnline: StateFlow<Boolean> = onlineConnectivityMonitor.isOnline

    private val liveClient: GeminiLiveClient = GeminiLiveClient(
        callbacks = object : GeminiLiveCallbacks {
            override fun onStateChanged(state: LiveConnectionState, detail: String): Unit {
                _liveState.update { cur ->
                    val reconnectAttemptParsed = if (state == LiveConnectionState.RECONNECTING) {
                        Regex("""\((\d+)/\d+\)""").find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: cur.reconnectAttempt
                    } else 0
                    if (state == LiveConnectionState.RECONNECTING) {
                        isReconnectCycle.set(true)
                    }
                    if (state.isTerminalError && detail.isNotBlank()) {
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                            component = "LiveVoice",
                            message = "Live session ${state.name}: $detail"
                        )
                    }
                    val safeErrorDetail = if (state.isTerminalError) {
                        com.jarvis.assistant.data.JarvisWhiteLabelFormatter.sanitizeUserFacingError(detail)
                    } else {
                        ""
                    }
                    val resolvedConnectionState = if (
                        state == LiveConnectionState.LISTENING &&
                        detail.isEmpty() &&
                        audioEngine.isAiSpeaking()
                    ) {
                        LiveConnectionState.SPEAKING
                    } else {
                        state
                    }
                    cur.copy(
                        connectionState = resolvedConnectionState,
                        errorMessage = safeErrorDetail,
                        activeToolStatus = if (resolvedConnectionState == LiveConnectionState.THINKING) detail else "",
                        reconnectAttempt = reconnectAttemptParsed,
                        sessionStartedAtMs = if (resolvedConnectionState == LiveConnectionState.LISTENING && cur.sessionStartedAtMs == 0L) {
                            System.currentTimeMillis()
                        } else if (resolvedConnectionState == LiveConnectionState.IDLE || resolvedConnectionState.isTerminalError) {
                            0L
                        } else {
                            cur.sessionStartedAtMs
                        }
                    )
                }
                if (state == LiveConnectionState.LISTENING && detail == "Live connected") {
                    val wasNetworkRecovery = isReconnectCycle.getAndSet(false)
                    if (!wasNetworkRecovery) {
                        com.jarvis.assistant.ui.theme.JarvisHaptics.playEyesFreeCue(
                            appContext,
                            com.jarvis.assistant.ui.theme.EyesFreeCue.LISTENING_READY
                        )
                    }
                    val segKey = activeSegmentIdRef.get().orEmpty().ifBlank { "live_ephemeral" }
                    if (!wasNetworkRecovery && !greetingSegmentGuard.isDirectIntentBypassed()) {
                        val kickoff = pendingLiveKickoffPrompt.get()
                        if (!kickoff.isNullOrBlank() &&
                            greetingSegmentGuard.tryAcquireOpeningDispatch(segKey) &&
                            liveBriefingKickoffSent.compareAndSet(false, true)
                        ) {
                            liveClient.sendUserTextTurn(kickoff)
                            // One-shot consumed semantics: mark delivered briefing IDs & watermark immediately on dispatch
                            val deliveredIds = pendingLiveBriefingIds.getAndSet(emptyList())
                            val wm = pendingBriefingWatermarkTs.getAndSet(0L)
                            val curDay = activeDayKeyRef.get()
                            pendingLiveKickoffPrompt.set(null)
                            if (!_liveState.value.isIncognitoLive && (deliveredIds.isNotEmpty() || (wm > 0L && !curDay.isNullOrBlank()))) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    if (deliveredIds.isNotEmpty()) {
                                        AutoReplyBriefingCoordinator.markBatchBriefedByVoiceOrChat(appContext, deliveredIds)
                                    }
                                    if (wm > 0L && !curDay.isNullOrBlank()) {
                                        vault.updateHubBriefedAutoReplyWatermark(curDay, wm)
                                    }
                                }
                            }
                        }
                    } else {
                        // Silent auto-recovery after mid-call WebSocket reconnect or Direct-Intent Bypass: never repeat greeting
                        pendingReturnGreetingTurn.set(false)
                        pendingLiveKickoffPrompt.set(null)
                        pendingLiveBriefingIds.set(emptyList())
                        pendingBriefingWatermarkTs.set(0L)
                        liveBriefingKickoffSent.set(true)
                    }
                }
        // Update VoiceOutputArbiter immediately on every Live transition (stops any stale offline TTS!)
        com.jarvis.assistant.voice.VoiceOutputArbiter.onLiveConnectionState(
            state = state,
            userRequestedSession = voiceSessionRequested.get()
        )
        if (state.isTerminalError) {
                    val keepForAutoResume = state == LiveConnectionState.NETWORK_ERROR &&
                        voiceSessionRequested.get() &&
                        !onlineConnectivityMonitor.checkCurrentlyOnline()
                    closeActiveHubSegment(closingReason = "UNEXPECTED_EXIT")
                    if (keepForAutoResume) {
                        interruptedByNetworkDrop.set(true)
                    } else {
                        voiceSessionRequested.set(false)
                        voiceSessionWithCamera.set(false)
                        interruptedByNetworkDrop.set(false)
                    }
                    isReconnectCycle.set(false)
                    pendingReturnGreetingTurn.set(false)
                    greetingInterruptedByBargeIn.set(false)
                    pendingBriefingWatermarkTs.set(0L)
                    pendingLiveBriefingIds.set(emptyList())
                    pendingLiveKickoffPrompt.set(null)
                    liveBriefingKickoffSent.set(false)
                    lastLiveSessionStoppedAtMs = System.currentTimeMillis()
                    audioEngine.stop()
                    stopScreenVision()
                    _liveState.update {
                        it.copy(
                            cameraVisionActive = false,
                            screenVisionActive = false,
                            activeSegmentId = "",
                            activeDayKey = ""
                        )
                    }
                    JarvisLiveForegroundService.stop(appContext)
                    if (detail.isNotBlank()) {
                        showToast(detail)
                    }
                    val langTag = settingsStore.current.language.name.lowercase(java.util.Locale.ROOT)
                    val spokenErr = com.jarvis.assistant.voice.HumanSpokenErrorFormatter.toPlainSpokenMessage(
                        rawCodeOrError = detail.ifBlank { state.name },
                        language = langTag
                    )
                    com.jarvis.assistant.ui.theme.JarvisHaptics.playEyesFreeCue(
                        appContext,
                        com.jarvis.assistant.ui.theme.EyesFreeCue.ERROR_OR_SAFETY_PAUSE
                    )
                    if (com.jarvis.assistant.voice.VoiceOutputArbiter.shouldAllowLocalAndroidTts()) {
                        com.jarvis.assistant.voice.OfflineEyesFreeTts.speakIfAudible(
                            context = appContext,
                            message = spokenErr,
                            languageTag = langTag
                        )
                    } else {
                        com.jarvis.assistant.voice.VoiceOutputArbiter.enqueuePendingLivePrompt(spokenErr)
                    }
                }
            }

            override fun onNewAssistantTurnStarted(turnEpoch: Long) {
                userTurnAwaitingFreshUtterance.set(true)
                liveTurnTtftRecorded.set(false)
                flushPendingLiveTurnPipelineIfQueued()
                audioEngine.onNewAssistantTurnStarted(turnEpoch)
            }

            override fun onAudioOutput(pcm24kBytes: ByteArray): Unit {
                if (ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput()) {
                    return
                }
                val startNs = liveTurnRequestedAtNs.get()
                if (startNs > 0L && liveTurnTtftRecorded.compareAndSet(false, true)) {
                    val ttftMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordTurnTtftMs(ttftMs)
                }
                audioEngine.enqueuePlaybackPcm(pcm24kBytes)
            }

            override fun onAudioOutputWithEpoch(pcm24kBytes: ByteArray, turnEpoch: Long) {
                if (ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput()) {
                    return
                }
                val startNs = liveTurnRequestedAtNs.get()
                if (startNs > 0L && liveTurnTtftRecorded.compareAndSet(false, true)) {
                    val ttftMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordTurnTtftMs(ttftMs)
                }
                audioEngine.enqueuePlaybackPcm(pcm24kBytes, turnEpoch)
            }

            override fun onBargeInInterrupted() {
                val wasAiSpeaking = audioEngine.isAiSpeaking()
                val bargeCountBefore = com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
                    .lastTurnSnapshot.value.bargeInCount
                audioEngine.interruptPlayback()
                val genuineUserBargeIn = wasAiSpeaking || bargeCountBefore > 0
                if (genuineUserBargeIn && com.jarvis.assistant.automation.TaskEpochCoordinator.hasActiveGoal()) {
                    val pivot = com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot(reason = "barge_in")
                    if (zeroTouchTunnelSnapshot.value.isConnected) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching {
                                val env = org.json.JSONObject()
                                    .put("type", "rpc_request")
                                    .put("method", "sky_abort_epoch")
                                    .put("task_epoch", pivot.nextEpoch)
                                    .put("reason", "barge_in")
                                com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(appContext).sendPushEnvelope(env)
                            }
                        }
                    }
                }
                runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
                if (genuineUserBargeIn) {
                    greetingSegmentGuard.markBargeInInterrupt()
                    if (pendingReturnGreetingTurn.get()) {
                        greetingInterruptedByBargeIn.set(true)
                    }
                }
            }

            override fun onUserTranscript(text: String) {
                if (text.trim().startsWith("[INTERNAL_CONTEXT_DO_NOT_READ_ALOUD]", ignoreCase = true)) {
                    return
                }
                val sanitizedIn = com.jarvis.assistant.voice.LiveTranscriptSanitizer.sanitizeStreamingChunk(text, isUserInput = true)
                val edgePreservedIncoming = com.jarvis.assistant.voice.LiveCaptionSanitizer.sanitizeStreamingChunkPreservingEdges(sanitizedIn.cleanText)
                val cleanIncoming = edgePreservedIncoming.trim()
                if (cleanIncoming.isEmpty()) {
                    return
                }
                if (com.jarvis.assistant.voice.SilentHoldMuteController.snapshot.value.isPaused) {
                    val woke = com.jarvis.assistant.voice.SilentHoldMuteController.maybeWakeFromPhrase(
                        phrase = cleanIncoming,
                        audioEngine = audioEngine
                    ) {
                        resumeLiveFromHoldOrAmbient()
                    }
                    if (!woke) return
                }
                com.jarvis.assistant.automation.TaskEpochCoordinator.consumeOneShotPivotContextNote()?.let { pivotNote ->
                    liveClient.sendSystemStatusUpdate(pivotNote)
                }
                if (audioEngine.isAiSpeaking() &&
                    com.jarvis.assistant.voice.AdaptiveBargeInDetector.isIgnorableShortBackchannel(
                        transcript = cleanIncoming,
                        durationMs = 0L
                    )
                ) {
                    return
                }
                if (cleanIncoming.isNotBlank()) {
                    val isFreshTurn = userTurnAwaitingFreshUtterance.compareAndSet(true, false)
                    val mergedUserCaption = com.jarvis.assistant.voice.LiveCaptionSanitizer.mergeUserCaptionUpdate(
                        previousValidCaption = if (isFreshTurn) "" else _liveState.value.liveUserTranscript,
                        incomingRaw = sanitizedIn.cleanText,
                        preserveChunkEdges = true
                    )
                    val trimmedCandidate = mergedUserCaption.trim()
                    if (trimmedCandidate.isNotEmpty()) {
                        audioEngine.bargeInDetector.setActivePartialTranscript(trimmedCandidate)
                        pendingUncommittedUserLine.set(trimmedCandidate)
                        val lateAnchored = liveTranscriptBubbleOrderer.onUserTranscript(trimmedCandidate)
                        if (lateAnchored != null && !_liveState.value.isIncognitoLive) {
                            val modeNow = if (voiceSessionWithCamera.get() || _liveState.value.screenVisionActive) {
                                "live_vision"
                            } else {
                                "live_voice"
                            }
                            recordInternalLiveTurn(
                                mode = modeNow,
                                userText = lateAnchored.text,
                                assistantText = "",
                                explicitUserTimestampMs = lateAnchored.timestampMs,
                                explicitUserMessageId = "hub_u_${liveBubbleSessionEpoch.get()}_${lateAnchored.turnId}"
                            )
                        }
                    }
                    val cfg = autoReplyConfig.value
                    val contactFirstNames = contacts.value
                        .mapNotNull { it.name.trim().split(" ").firstOrNull()?.lowercase()?.takeIf { n -> n.length >= 2 } }
                        .toSet()
                    val decision = ConversationalHyperAwarenessEngine.onIncomingSpeech(
                        transcript = cleanIncoming,
                        inputRms = _combinedAudioLevel.value.coerceAtLeast(0.35f),
                        savedContactFirstNames = contactFirstNames,
                        hyperAwarenessEnabled = cfg.liveVoiceHyperAwarenessEnabled
                    )
                    if (decision.shouldFlushTtsAndCancelJobImmediately) {
                        com.jarvis.assistant.voice.SilentHoldMuteController.triggerVerbalMute(
                            context = appContext,
                            triggerPhrase = cleanIncoming,
                            audioEngine = audioEngine,
                            liveClient = liveClient
                        )
                        hardStopAllAudioAndJobs()
                        _liveState.update { cur ->
                            cur.copy(
                                liveUserTranscript = mergedUserCaption,
                                liveAssistantTranscript = if (DirectedSpeechGate.isSpokenHoldNoiseOnly(cur.liveAssistantTranscript)) "" else cur.liveAssistantTranscript
                            )
                        }
                    }
                    if (decision.shouldEmitSubtleTickHaptic) {
                        VoiceHardwareResilienceManager.emitSubtleTickHaptic(appContext)
                    }
                    if (decision.shouldFlushTtsAndCancelJobImmediately || !decision.shouldForwardToLlm) {
                        _liveState.update { cur ->
                            cur.copy(liveUserTranscript = mergedUserCaption)
                        }
                        return
                    }
                    // Wave 6A-2: Expire stale 45s clarification cleanly so it NEVER hijacks future turns
                    val expiredClarificationClosure = com.jarvis.assistant.automation.SmartClarificationEngine.expireIfNeeded()
                    if (expiredClarificationClosure != null) {
                        liveClient.setPendingUnspokenLivePrompt(expiredClarificationClosure)
                        liveClient.sendRealtimeText("[ASK_USER_TIMEOUT] $expiredClarificationClosure")
                    }
                    val goalActiveNow = com.jarvis.assistant.automation.TaskEpochCoordinator.hasActiveGoal()
                    val tierCPendingNow = toolExecutor.hasPendingAgentConfirmation()
                    val clarificationPendingNow = com.jarvis.assistant.automation.SmartClarificationEngine.currentPending() != null
                    val turnRoute = com.jarvis.assistant.automation.SpokenTurnArbitrator.arbitrate(
                        utterance = cleanIncoming,
                        isGoalRunning = goalActiveNow,
                        isTierCPending = tierCPendingNow,
                        isClarificationPending = clarificationPendingNow
                    )
                    when (turnRoute) {
                        com.jarvis.assistant.automation.SpokenTurnRoute.EMERGENCY_STOP -> {
                            com.jarvis.assistant.automation.SmartClarificationEngine.clearPending()
                            com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot(reason = "voice_stop_intent")
                            if (goalActiveNow) {
                                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.hide("voice_emergency_stop")
                            }
                        }
                        com.jarvis.assistant.automation.SpokenTurnRoute.TIER_C_CONFIRMATION -> {
                            viewModelScope.launch(Dispatchers.IO) {
                                val resolved = toolExecutor.resolvePendingAgentConfirmationByVoice(cleanIncoming)
                                if (resolved != null) {
                                    liveClient.setPendingUnspokenLivePrompt(resolved.message)
                                    liveClient.sendRealtimeText("[AGENT_CONFIRM_OUTCOME] ${resolved.message}")
                                }
                            }
                            _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                            return
                        }
                        com.jarvis.assistant.automation.SpokenTurnRoute.CLARIFICATION_REPLY -> {
                            val fgPkg = runCatching {
                                com.jarvis.assistant.JarvisAccessibilityService.getInstance()?.foregroundPackageName.orEmpty()
                            }.getOrDefault("")
                            when (val cRes = com.jarvis.assistant.automation.SmartClarificationEngine.resolveReply(cleanIncoming, fgPkg)) {
                                is com.jarvis.assistant.automation.ClarificationResumeResult.Resolved -> {
                                    liveClient.setPendingUnspokenLivePrompt(cRes.message)
                                    liveClient.sendRealtimeText("[ASK_USER_RESOLVED] ${cRes.message}")
                                }
                                is com.jarvis.assistant.automation.ClarificationResumeResult.TimedOut -> {
                                    liveClient.setPendingUnspokenLivePrompt(cRes.closureMessage)
                                    liveClient.sendRealtimeText("[ASK_USER_TIMEOUT] ${cRes.closureMessage}")
                                }
                                com.jarvis.assistant.automation.ClarificationResumeResult.Unresolved -> Unit
                            }
                            _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                            return
                        }
                        com.jarvis.assistant.automation.SpokenTurnRoute.LIVE_STEER -> {
                            toolExecutor.handleLiveSteeringUtterance(cleanIncoming)
                            _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                            return
                        }
                        com.jarvis.assistant.automation.SpokenTurnRoute.AMBIENT_FILLER_IGNORED -> {
                            _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                            return
                        }
                        com.jarvis.assistant.automation.SpokenTurnRoute.NORMAL_CHAT -> {
                            if (com.jarvis.assistant.automation.SmartClarificationEngine.isUndoNavigationRequest(cleanIncoming)) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    val undoRes = toolExecutor.performSafeBackUndo()
                                    liveClient.setPendingUnspokenLivePrompt(undoRes.message)
                                    liveClient.sendRealtimeText("[BACK_UNDO_OUTCOME] ${undoRes.message}")
                                }
                                _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                                return
                            }
                            if (com.jarvis.assistant.voice.EyeFreeAccessibilityNarrator.isPlainExplainScreenRequest(cleanIncoming)) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    val explanation = toolExecutor.explainCurrentScreenSimply()
                                    liveClient.setPendingUnspokenLivePrompt(explanation)
                                    liveClient.sendRealtimeText("[SCREEN_EXPLAIN_SIMPLE] $explanation")
                                }
                                _liveState.update { cur -> cur.copy(liveUserTranscript = mergedUserCaption) }
                                return
                            }
                        }
                    }
                    // Active goal continuity ("kya hua usko?", "hua ki nahi?", "status kya hai?")
                    if (com.jarvis.assistant.automation.ActiveGoalSession.current().goalText.isNotBlank() &&
                        Regex("(?:kya\\s+hua|hua\\s+ki\\s+nahi|hua\\s+kya|what\\s+happened|did\\s+it\\s+work|status\\s+kya|progress\\s+kya|ki\\s+holo)", RegexOption.IGNORE_CASE)
                            .containsMatchIn(cleanIncoming)
                    ) {
                        val statusMsg = com.jarvis.assistant.automation.ActiveGoalSession.formatStatusAnswer()
                        liveClient.setPendingUnspokenLivePrompt(statusMsg)
                        liveClient.sendRealtimeText("[ACTIVE_GOAL_STATUS] $statusMsg")
                    }
                    if (goalActiveNow) {
                        toolExecutor.handleLiveSteeringUtterance(cleanIncoming)
                    }
                    if (macroState.value.isActive && MacroSafetyGate.isVoiceKillSwitch(text)) {
                        macroOrchestrator.cancelActiveMacro("Cancelled by voice command")
                        showToast("Macro stopped.")
                    }
                    if (zeroTouchTunnelSnapshot.value.isPaired && MacroSafetyGate.isVoiceKillSwitch(text)) {
                        viewModelScope.launch(Dispatchers.IO) {
                            PcAutomationOrchestrator.engageKillSwitch(
                                context = appContext,
                                sendRemoteKill = zeroTouchTunnelSnapshot.value.isConnected,
                                reason = "LIVE_VOICE_KILL_SWITCH"
                            )
                        }
                        showToast("PC Kill-Switch engaged.")
                    } else if (ThreeTierPcSafetyGuard.currentPendingConfirmation() != null &&
                        ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken(text) != null
                    ) {
                        viewModelScope.launch(Dispatchers.IO) {
                            val confirmed = PcAutomationOrchestrator.confirmPendingTierBByVoice(
                                context = appContext,
                                utterance = text
                            )
                            if (confirmed != null) {
                                liveClient.sendSystemStatusUpdate(
                                    "[PC_TIER_B_CONFIRMED_RESULT] ${confirmed.summary}"
                                )
                            }
                        }
                    } else if (com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                            .resolveLatestPendingApproval(cleanIncoming)
                    ) {
                        // Resolved strictly ONE latest non-expired pending approval (Wave 4.5 local OR Wave 5 PC).
                        viewModelScope.launch(Dispatchers.IO) {
                            liveClient.sendSystemStatusUpdate("[UNIFIED_APPROVAL_HANDLED] Decision recorded.")
                        }
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        Regex(
                            "(?:\\b(?:ye|yeh|this|current)\\s+(?:video|link|gaana|song|tab|page)\\b.*\\b(?:pc|laptop|computer|desktop)\\b|\\b(?:pc|laptop|computer|desktop)\\s+wala\\b.*\\b(?:phone|mobile|yahan|idhar)\\b|\\bsend\\s+this\\s+to\\s+pc\\b|\\bpull\\s+from\\s+pc\\b|\\b(?:teleport|handoff)\\b)",
                            RegexOption.IGNORE_CASE
                        ).containsMatchIn(cleanIncoming)
                    ) {
                        val lowHo = cleanIncoming.lowercase()
                        val pullToPhone = Regex(
                            "(?:\\b(?:pc|laptop|computer|desktop)\\s+wala\\b|\\bpull\\s+from\\s+pc\\b|\\bphone\\s+(?:pe|par|mein|me)\\b|\\bmobile\\s+(?:pe|par|mein|me)\\b|\\byahan\\s+(?:bhejo|lao|chalao)\\b)",
                            RegexOption.IGNORE_CASE
                        ).containsMatchIn(lowHo)
                        viewModelScope.launch(Dispatchers.IO) {
                            val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                            val ok = if (pullToPhone) {
                                rt.requestPullFromPc(kind = if (lowHo.contains("file")) "file" else "auto")
                            } else {
                                rt.sendTeleportToPc(
                                    kind = if (lowHo.contains("link") || lowHo.contains("page") || lowHo.contains("tab")) "url" else "youtube"
                                )
                            }
                            liveClient.sendSystemStatusUpdate(
                                if (ok) "[HANDOFF_TELEPORT_SENT] Dispatching seamlessly." else "[HANDOFF_TELEPORT_FAILED] PC tunnel unavailable."
                            )
                        }
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        Regex(
                            "(?:\\b(?:download|render|build|export)\\s+(?:complete|khatam|finish|done|ho\\s+jaye|hote\\s+hi)\\b|\\bwatch\\s+download\\b|\\bcancel\\s+watcher\\b|\\bwatcher\\s+(?:band|stop|hatado|cancel)\\b)",
                            RegexOption.IGNORE_CASE
                        ).containsMatchIn(cleanIncoming)
                    ) {
                        val cancelWatcher = Regex("\\b(?:cancel\\s+watcher|watcher\\s+(?:band|stop|hatado|cancel))\\b", RegexOption.IGNORE_CASE)
                            .containsMatchIn(cleanIncoming)
                        viewModelScope.launch(Dispatchers.IO) {
                            val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                            val ok = if (cancelWatcher) {
                                rt.disarmPcTaskWatcher("*")
                            } else {
                                rt.armPcTaskWatcher(mode = "download_dir", target = "", label = "Downloads")
                            }
                            liveClient.sendSystemStatusUpdate(
                                if (ok) {
                                    if (cancelWatcher) "[TASK_WATCHER_DISARMED] PC watcher stopped." else "[TASK_WATCHER_ARMED] Watching PC Downloads."
                                } else {
                                    "[TASK_WATCHER_FAILED] PC tunnel unavailable."
                                }
                            )
                        }
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        Regex("\\b(?:pc|laptop|computer|desktop)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleanIncoming) &&
                        Regex("(?:\\bshow\\s+me\\b|\\bdikhao\\b|\\bhighlight\\s+karo\\b|\\bkahan\\s+hai\\b)", RegexOption.IGNORE_CASE)
                            .containsMatchIn(cleanIncoming)
                    ) {
                        val label = cleanIncoming.replace(
                            Regex("(?i)\\b(show\\s+me|dikhao|highlight\\s+karo|kahan\\s+hai|pc|laptop|pe|par|where\\s+is)\\b"),
                            ""
                        ).trim().take(36).ifBlank { "Here" }
                        liveClient.sendSystemStatusUpdate(
                            "[VISUAL_SPOTLIGHT_UNAVAILABLE] PC screen par '$label' highlight karne ke liye exact element coordinates nahi mili. Pehle screen inspect kijiye ya exact bounds dijiye."
                        )
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        com.jarvis.assistant.youtube.YouTubeSmartResolver.parsePcYouTubeCommand(text) != null
                    ) {
                        val pcYtCmd = com.jarvis.assistant.youtube.YouTubeSmartResolver.parsePcYouTubeCommand(text)!!
                        viewModelScope.launch(Dispatchers.IO) {
                            val ytRes = com.jarvis.assistant.youtube.YouTubeSmartController.routePcYouTubeCommand(
                                context = appContext,
                                cmd = pcYtCmd,
                                tunnelOverride = zeroTouchPcTunnel
                            )
                            val msg = ytRes.optString("message").ifBlank {
                                if (ytRes.optBoolean("ok", false)) "PC YouTube command done." else ytRes.optString("error", "PC YouTube error")
                            }
                            liveClient.sendSystemStatusUpdate("[PC_YOUTUBE_RESULT] $msg")
                        }
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        Regex("\\bpc\\s+(?:pe|par|me(?:in)?|on\\s+pc)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleanIncoming) &&
                        Regex("\\b(?:resume|continue|new\\s+tab|close\\s+tab|next\\s+tab|prev(?:ious)?\\s+tab|desktop|explorer|settings|task\\s+manager|snap\\s+left|snap\\s+right|maximize|minimize|scroll|click|undo|redo|zoom\\s+in|zoom\\s+out)\\b", RegexOption.IGNORE_CASE)
                            .containsMatchIn(cleanIncoming)
                    ) {
                        val lowPc = cleanIncoming.lowercase()
                        viewModelScope.launch(Dispatchers.IO) {
                            val rpcMethod: String
                            val rpcArgs = org.json.JSONObject()
                            when {
                                lowPc.contains("resume") || lowPc.contains("continue") -> {
                                    rpcMethod = "sky_resume_yielded_chain"
                                }
                                lowPc.contains("scroll down") || lowPc.contains("scroll up") || lowPc.contains("scroll") -> {
                                    rpcMethod = "sky_mouse_keyboard_act"
                                    rpcArgs.put("op", "mouse_scroll")
                                    rpcArgs.put("dy", if (lowPc.contains("up")) 240 else -240)
                                }
                                else -> {
                                    rpcMethod = "sky_execute_shortcut"
                                    rpcArgs.put("intent", cleanIncoming)
                                }
                            }
                            val res = zeroTouchPcTunnel.sendSkyRpc(rpcMethod, rpcArgs)
                            val msg = res?.optString("message")?.takeIf { it.isNotBlank() }
                                ?: if (res?.optBoolean("ok", false) == true) "PC pe kar diya." else "PC pe action nahi ho paya."
                            liveClient.sendSystemStatusUpdate("[PC_WAVE45_RESULT] $msg")
                        }
                    } else if (Regex("^(?:agla\\s+reel|next\\s+reel|next\\s+short|agla\\s+short|pichla\\s+reel|prev(?:ious)?\\s+reel|prev(?:ious)?\\s+short|scroll\\s+down|scroll\\s+up|neeche\\s+scroll|upar\\s+scroll|zoom\\s+in|zoom\\s+out|double\\s+tap|go\\s+back|back\\s+karo|go\\s+home|home\\s+screen)\\b", RegexOption.IGNORE_CASE)
                            .containsMatchIn(cleanIncoming.trim())
                    ) {
                        val lowFx = cleanIncoming.trim().lowercase()
                        viewModelScope.launch(Dispatchers.IO) {
                            val ge = com.jarvis.assistant.automation.NativeToolExecutor.sharedGestureEngine
                            val res = when {
                                lowFx.contains("next reel") || lowFx.contains("agla reel") || lowFx.contains("next short") || lowFx.contains("agla short") -> ge.flickReelOrShort(true)
                                lowFx.contains("prev") || lowFx.contains("pichla") -> ge.flickReelOrShort(false)
                                lowFx.contains("scroll up") || lowFx.contains("upar scroll") -> ge.smartScroll("up")
                                lowFx.contains("scroll down") || lowFx.contains("neeche scroll") -> ge.smartScroll("down")
                                lowFx.contains("zoom in") -> ge.pinchZoom(true)
                                lowFx.contains("zoom out") -> ge.pinchZoom(false)
                                lowFx.contains("double tap") -> ge.doubleTapNormalized()
                                lowFx.contains("home") -> ge.performHome()
                                else -> ge.performBack()
                            }
                            liveClient.sendSystemStatusUpdate("[ANDROID_REFLEX_RESULT] ${res.message}")
                        }
                    } else if (zeroTouchTunnelSnapshot.value.isConnected &&
                        PcAutomationOrchestrator.looksLikeDirectPcCommand(text)
                    ) {
                        viewModelScope.launch(Dispatchers.IO) {
                            val outcome = PcAutomationOrchestrator.executeGoal(
                                context = appContext,
                                goalText = text,
                                ownerId = "jarvis_live_voice"
                            )
                            liveClient.sendSystemStatusUpdate(
                                "[PC_AUTOMATION_DIRECT_RESULT ok=${outcome.ok}] ${outcome.summary}"
                            )
                        }
                    } else {
                        val fastMatch = com.jarvis.assistant.automation.LocalImperativeFastPathRouter.parse(cleanIncoming)
                        if (fastMatch != null &&
                            com.jarvis.assistant.automation.LocalImperativeFastPathRouter.shouldAllowDispatch(fastMatch.normalizedSignature)
                        ) {
                            viewModelScope.launch(Dispatchers.IO) {
                                val res = executeLocalFastPathMatch(fastMatch)
                                liveClient.sendSystemStatusUpdate(
                                    "[LOCAL_FAST_PATH_RESULT status=${res.optString("status")}] ${res.optString("message")}"
                                )
                            }
                        }
                    }
                    if (!liveBriefingKickoffSent.get() || greetingSegmentGuard.isOpeningInFlight()) {
                        greetingSegmentGuard.markDirectIntentBypass()
                        pendingLiveKickoffPrompt.set(null)
                    }
                    if (!_liveState.value.isIncognitoLive && decision.shouldForwardToLlm) {
                        lastActiveTopicHintRef.set(mergedUserCaption.trim().take(120))
                        if (activeSessionEntryModeRef.get() == SessionEntryMode.PROACTIVE_CONTINUATION &&
                            proactiveContinuationPromoted.compareAndSet(false, true)
                        ) {
                            // Proactive continuation promoted cleanly without synthetic presence counters.
                        }
                        if (com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.detectSadnessEmpathyTrigger(text)) {
                            com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.activateCalmSanctuaryForStress(
                                isStressOrExhaustion = true
                            )
                            liveClient.sendSystemStatusUpdate(
                                "[STATE_SHIFT: CALM_SUPPORTIVE] User sounds distressed or stressed. Switch immediately to calm, warm, zero-sarcasm supportive tone without announcing the shift."
                            )
                        }
                        com.jarvis.assistant.hyperawareness.SocialContextShield.handleVoiceCue(
                            transcript = text,
                            context = appContext
                        )
                        com.jarvis.assistant.hyperawareness.QuietCoWorkingMode.handleVoiceCue(
                            transcript = text,
                            context = appContext
                        )
                        val visionCue = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.handleVoiceCue(
                            transcript = text
                        )
                        if (visionCue.privacyBlocked && !visionCue.replyOverride.isNullOrBlank()) {
                            liveClient.sendSystemStatusUpdate(
                                "[PRIVACY_FIREWALL_BLOCKED] Refuse visual inspection gently and say naturally: ${visionCue.replyOverride}"
                            )
                        }
                        scheduleDebouncedLiveTurnPipeline(mergedUserCaption)
                    }
                    _liveState.update { cur ->
                        cur.copy(liveUserTranscript = mergedUserCaption)
                    }
                }
            }

            override fun onInternalEmotionSignal(userEmotion: String?, modelEmotion: String?) {
                // Emotion metadata tags are stripped at sanitizer; live prosody uses Affective Dialog.
            }

            override fun onAssistantTranscript(text: String, turnComplete: Boolean) {
                if (turnComplete) {
                    audioEngine.markPlaybackTurnComplete()
                    userTurnAwaitingFreshUtterance.set(true)
                    flushPendingLiveTurnPipelineIfQueued()
                }
                if (text.isNotEmpty()) {
                    appendStreamingTranscriptChunk(text)
                    val parsedSoFar = ConversationalHyperAwarenessEngine.applyLlmSilentContract(assistantTurnBuffer.toString())
                    val isSilentTag = parsedSoFar.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HOLD ||
                        parsedSoFar.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HUMAN_TALK ||
                        parsedSoFar.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SKIP_PROACTIVE ||
                        parsedSoFar.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.WAIT_MORE
                    if (isSilentTag ||
                        (ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput() &&
                            DirectedSpeechGate.isSpokenHoldNoiseOnly(parsedSoFar.cleanedText))
                    ) {
                        audioEngine.interruptPlayback()
                        runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
                        assistantTurnBuffer.clear()
                        _liveState.update { it.copy(liveAssistantTranscript = "") }
                        return
                    }
                    val cleanText = parsedSoFar.cleanedText
                    if (cleanText.isNotBlank()) {
                        val modeNow = if (voiceSessionWithCamera.get() || _liveState.value.screenVisionActive) {
                            "live_vision"
                        } else {
                            "live_voice"
                        }
                        flushPendingUserBubbleBeforeToolOrAssistant(modeNow)
                        _liveState.update { it.copy(liveAssistantTranscript = cleanText) }
                    }
                }
                if (turnComplete) {
                    val rawCompleted = assistantTurnBuffer.toString().trim()
                    val parsedFull = ConversationalHyperAwarenessEngine.applyLlmSilentContract(rawCompleted)
                    val isSilentTag = parsedFull.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HOLD ||
                        parsedFull.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SILENT_HUMAN_TALK ||
                        parsedFull.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.SKIP_PROACTIVE ||
                        parsedFull.tag == com.jarvis.assistant.hyperawareness.LlmSilentControlTag.WAIT_MORE
                    if (isSilentTag ||
                        (ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput() &&
                            DirectedSpeechGate.isSpokenHoldNoiseOnly(parsedFull.cleanedText))
                    ) {
                        assistantTurnBuffer.clear()
                        _liveState.update { it.copy(liveAssistantTranscript = "") }
                        return
                    }
                    val rawCleanCompleted = parsedFull.cleanedText
                    val userLine = pendingUncommittedUserLine.getAndSet("").trim()
                    val autoCfgNow = autoReplyConfig.value
                    val liveManifestNow = com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.currentManifest
                    val creatorGuardedLive = com.jarvis.assistant.hyperawareness.CreatorAttributionGuard.guardOutgoingReply(
                        userText = userLine,
                        candidateReply = rawCleanCompleted,
                        companionName = liveManifestNow.companionName.takeUnless { it.equals("JARVIS", ignoreCase = true) } ?: "Jovin",
                        creatorName = "Rupam Khan"
                    )
                    val isLiveOpeningTurn = pendingReturnGreetingTurn.get() || greetingSegmentGuard.isOpeningInFlight()
                    val greetingGuardedLive = if (creatorGuardedLive.finalText.isNotBlank()) {
                        if (isLiveOpeningTurn ||
                            com.jarvis.assistant.hyperawareness.ZeroGreetingEngine.isRoboticGreeting(creatorGuardedLive.finalText)
                        ) {
                            runCatching {
                                com.jarvis.assistant.hyperawareness.ZeroGreetingEngine.guardAndRecordOutgoingReply(
                                    context = appContext,
                                    candidateReply = creatorGuardedLive.finalText
                                ).finalText.ifBlank { creatorGuardedLive.finalText }
                            }.getOrDefault(creatorGuardedLive.finalText)
                        } else {
                            creatorGuardedLive.finalText
                        }
                    } else {
                        creatorGuardedLive.finalText
                    }
                    val completedText = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                        .scrubStageTagsFromUiText(greetingGuardedLive)
                        .ifBlank { greetingGuardedLive }
                    if (completedText.isNotBlank() && completedText != rawCleanCompleted) {
                        _liveState.update { it.copy(liveAssistantTranscript = completedText) }
                    }
                    if (DirectedSpeechGate.detectCalmSupportiveStateShift(rawCompleted)) {
                        com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.activateCalmSanctuaryForStress(true)
                    }
                    if (completedText.isNotEmpty()) {
                        val mode = if (voiceSessionWithCamera.get() || _liveState.value.screenVisionActive) {
                            "live_vision"
                        } else {
                            "live_voice"
                        }
                        val orderedBatch = liveTranscriptBubbleOrderer.commitAssistantTranscript(
                            text = completedText,
                            turnComplete = true
                        )
                        val orderedUser = orderedBatch.firstOrNull {
                            it.role == com.jarvis.assistant.voice.LiveBubbleRole.USER
                        }
                        recordInternalLiveTurn(
                            mode = mode,
                            userText = orderedUser?.text ?: userLine,
                            assistantText = completedText,
                            explicitUserTimestampMs = orderedUser?.timestampMs,
                            explicitUserMessageId = orderedUser?.let { "hub_u_${liveBubbleSessionEpoch.get()}_${it.turnId}" }
                        )
                        if (!_liveState.value.isIncognitoLive) {
                            val activeRegName = com.jarvis.assistant.hyperawareness.LanguageSoulEngine.activeRegister.name
                            val turnUserLine = userLine
                            val turnAssistantLine = completedText
                            livePostTurnScope.launch {
                                runCatching {
                                    UnifiedConversationMemory.recordTurn(
                                        surface = UnifiedDialogueSurface.LIVE_VOICE,
                                        role = UnifiedDialogueRole.JARVIS,
                                        rawText = turnAssistantLine
                                    )
                                }.onFailure { err ->
                                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                        component = "LiveUnifiedMemory",
                                        message = "Assistant memory turn record failed",
                                        throwable = err
                                    )
                                }
                                runCatching {
                                    com.jarvis.assistant.hyperawareness.AntiRepetitionLedger.observeAssistantTurn(
                                        assistantText = turnAssistantLine,
                                        vocalCue = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector.lastSelectedExpressionWire,
                                        language = settingsStore.current.language,
                                        context = appContext
                                    )
                                }.onFailure { err ->
                                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                        component = "LiveAntiRepetition",
                                        message = "Anti-repetition observe failed",
                                        throwable = err
                                    )
                                }
                                runCatching {
                                    com.jarvis.assistant.memory.UnifiedTimelineRepository.getInstance(appContext).appendEvent(
                                        com.jarvis.assistant.memory.TimelineEventRecord(
                                            surface = "LIVE_VOICE",
                                            role = "assistant",
                                            content = turnAssistantLine,
                                            languageRegister = activeRegName
                                        )
                                    )
                                }.onFailure { err ->
                                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                        component = "LiveTimeline",
                                        message = "Timeline assistant append failed",
                                        throwable = err
                                    )
                                }
                                if (turnUserLine.isNotEmpty()) {
                                    runCatching {
                                        com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
                                            .evaluateAndRecordStanceEvolutionIfTriggered(
                                                context = appContext,
                                                userText = turnUserLine,
                                                assistantReply = turnAssistantLine
                                            )
                                    }.onFailure { err ->
                                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                            component = "LiveLivingVaultsEvo",
                                            message = "Live opinion evolution check failed",
                                            throwable = err
                                        )
                                    }
                                }
                            }
                        }
                        // V4.5 Safeguard #2: Trigger automatic chill YouTube handoff ONLY AFTER
                        // JARVIS finishes its reassuring reply (respecting draft, Wingman, 2h cooldown, media/call).
                        com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.onReassuringReplyCompleted(
                            context = appContext,
                            isP1ToP3OrCallActive = !JarvisGlobalArbitrator.isClearForCompanion().first
                        )
                    }

                    // Push completed spoken opening into 5-item recent_openings ring buffer ONLY when
                    // the opening finished cleanly without user barge-in and NOT in Incognito mode.
                    val cleanOpeningForRing = greetingSegmentGuard.consumeCompletedOpeningForRingBuffer(completedText)
                    val greetingDecision = lastGreetingDecisionRef.get()
                    if (!cleanOpeningForRing.isNullOrBlank() && !_liveState.value.isIncognitoLive) {
                        val nowRingMs = System.currentTimeMillis()
                        val ringMode = greetingDecision?.mode?.wireValue.orEmpty()
                        val ringDay = greetingDecision?.localDayKey ?: JarvisVaultDatabase.formatDayKey(nowRingMs)
                        viewModelScope.launch(Dispatchers.IO) {
                            vault.recordCompletedSpokenOpening(
                                openingText = cleanOpeningForRing,
                                modeWire = ringMode,
                                dayKey = ringDay,
                                nowMs = nowRingMs
                            )
                        }
                    }

                    // Revision 3: Commit Auto-Reply briefing watermark ONLY when welcome/briefing
                    // turn completes WITHOUT early user barge-in interruption and NOT in Incognito.
                    val wasWelcomeTurn = pendingReturnGreetingTurn.getAndSet(false)
                    val wasInterrupted = greetingInterruptedByBargeIn.getAndSet(false)
                    val watermarkToCommit = pendingBriefingWatermarkTs.getAndSet(0L)
                    val curDayKey = activeDayKeyRef.get()
                    if (wasWelcomeTurn && !wasInterrupted && watermarkToCommit > 0L &&
                        !curDayKey.isNullOrBlank() && !_liveState.value.isIncognitoLive
                    ) {
                        viewModelScope.launch(Dispatchers.IO) {
                            vault.updateHubBriefedAutoReplyWatermark(curDayKey, watermarkToCommit)
                        }
                    }

                    // Mark exact injected unbriefed batch briefed only when uninterrupted
                    if (!wasInterrupted && (completedText.isNotEmpty() || liveBriefingKickoffSent.get())) {
                        val deliveredBriefingIds = pendingLiveBriefingIds.getAndSet(emptyList())
                        if (deliveredBriefingIds.isNotEmpty()) {
                            pendingLiveKickoffPrompt.set(null)
                            viewModelScope.launch(Dispatchers.IO) {
                                AutoReplyBriefingCoordinator.markBatchBriefedByVoiceOrChat(
                                    appContext,
                                    deliveredBriefingIds
                                )
                            }
                        }
                    }
                    assistantTurnBuffer.clear()
                }
            }

            override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject {
                val modeNow = if (voiceSessionWithCamera.get() || _liveState.value.screenVisionActive) {
                    "live_vision"
                } else {
                    "live_voice"
                }
                flushPendingUserBubbleBeforeToolOrAssistant(modeNow)
                // Anti-double-launch dedup parity between Live transcription and tool calls (~3.5s window)
                val normalizedLower = toolName.trim().lowercase()
                val dedupSig = when (normalizedLower) {
                    "search_youtube" -> {
                        val q = com.jarvis.assistant.automation.LocalImperativeFastPathRouter
                            .cleanYouTubeSearchQuery(args.optString("query", args.optString("text", "")))
                        if (q.isNotBlank()) "yt_play:${q.lowercase()}" else ""
                    }
                    "control_youtube" -> {
                        val act = args.optString("action", "skip_ad").trim().lowercase()
                        "yt_ctrl:$act"
                    }
                    "open_app", "open_android_app" -> {
                        val app = args.optString("app_name", "").trim().lowercase()
                        if (app.isNotBlank()) "open_app:$app" else ""
                    }
                    else -> ""
                }
                if (dedupSig.isNotBlank() &&
                    !com.jarvis.assistant.automation.LocalImperativeFastPathRouter.shouldAllowDispatch(dedupSig)
                ) {
                    return JSONObject()
                        .put("ok", true)
                        .put("status", "VERIFIED_SUCCESS")
                        .put("tool", toolName)
                        .put("message", "Ye action abhi execute ho chuka hai (duplicate launch skipped).")
                }
                liveTranscriptBubbleOrderer.commitToolAck("Running $toolName...")
                _liveState.update { it.copy(activeToolStatus = "Running $toolName...") }
                val toolStartElapsedMs = android.os.SystemClock.elapsedRealtime()
                val res = toolExecutor.execute(toolName, args)
                val toolLatencyMs = (android.os.SystemClock.elapsedRealtime() - toolStartElapsedMs).coerceAtLeast(0L)
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                    severity = if (toolLatencyMs > 2_000L) {
                        com.jarvis.assistant.diagnostics.FlightSeverity.WARN
                    } else {
                        com.jarvis.assistant.diagnostics.FlightSeverity.INFO
                    },
                    event = "TOOL_RESPONSE",
                    message = "tool=$toolName ok=${res.optBoolean("ok", false)} status=${res.optString("status", "")}",
                    latencyMs = toolLatencyMs,
                    meta = mapOf("tool" to toolName)
                )
                _liveState.update { it.copy(activeToolStatus = "") }
                return res
            }
        },
        appContext = appContext
    )

    init {
        sharedWebSearchEngine.retryQueue = pendingRetryQueue
        // Re-bind live vision state / active context immediately after a goAway session resumption
        liveClient.onSessionResumedCallback = {
            val screenOn = _liveState.value.screenVisionActive || com.jarvis.assistant.JarvisScreenShareService.isRunning()
            val camOn = _liveState.value.cameraVisionActive
            if (screenOn || camOn) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordVisionActive(true)
                val summary = buildString {
                    append("[SESSION_RESUMED_VISION_ACTIVE] ")
                    if (screenOn) append("Screen Share stream is still ON. ")
                    if (camOn) append("Camera Vision stream is still ON. ")
                }.trim()
                liveClient.sendSystemStatusUpdate(summary)
            }
        }
        liveClient.sessionLanguageProvider = {
            settingsStore.current.language
        }
        liveClient.isWingmanActiveProvider = {
            com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(System.currentTimeMillis())
        }
        liveClient.onGapAwareSessionOpenerCallback = { _, _ ->
            // Mid-conversation reconnects stay silent — never announce "Session resumed after Xs gap" or replay briefings.
        }
        // Phase 4 Hyper-Awareness <100ms instant Silent Hold & Hardware Shield initialization
        ConversationalHyperAwarenessEngine.setImmediateCallbacks(
            onImmediateSilentHold = {
                hardStopAllAudioAndJobs()
            },
            onSilentHoldBackoff = { ts ->
                if (ts - lastHoldBackoffRecordedAtMs >= 2_500L) {
                    lastHoldBackoffRecordedAtMs = ts
                }
            }
        )
        viewModelScope.launch(Dispatchers.IO) {
            com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.rehydrateAllAfterProcessRestart(appContext)
            VoiceHardwareResilienceManager.refreshHardwareCapabilities(appContext)
            com.jarvis.assistant.hyperawareness.LanguageSoulEngine.configureFromSettings(
                mode = settingsStore.current.languageMode,
                fallbackLanguage = settingsStore.current.language
            )
            unifiedMemoryRepo.refresh()
            refreshV5Diagnostics()
            val initialKey = settingsStore.current.geminiApiKey
            if (JarvisSettings.isValidGeminiApiKeyFormat(JarvisSettings.sanitizeGeminiApiKey(initialKey))) {
                com.jarvis.assistant.voice.GeminiModelResolver.prewarmAsync(appContext, initialKey)
            }
        }

        onlineConnectivityMonitor.startMonitoring()
        liveClient.onToolCallCancelledCallback = { cancelledIds ->
            // Wave 6A-1: BidiGenerateContentToolCallCancellation caused by user speech must NEVER kill
            // a running background ActiveGoalSession or trigger robotic offline TTS!
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.LIVE_WS,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                event = "TOOL_CALL_CANCELLED",
                message = "Server cancelled tool calls: ${cancelledIds.joinToString(",")}",
                meta = mapOf("count" to cancelledIds.size.toString())
            )
            com.jarvis.assistant.ui.theme.JarvisHaptics.playEyesFreeCue(
                appContext,
                com.jarvis.assistant.ui.theme.EyesFreeCue.LISTENING_READY
            )
        }
        liveClient.onToolProgressHeartbeatCallback = { toolName ->
            val lang = settingsStore.current.language
            val phrase = com.jarvis.assistant.voice.GeminiLiveClient.resolveToolProgressPhrase(toolName, lang)
            _liveState.update { cur ->
                if (cur.isActive) cur.copy(activeToolStatus = phrase) else cur
            }
            // Wave 6A-1 Single-Voice Hard Lock: NEVER speak robotic Android TextToSpeech during Live tool heartbeats!
            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                isAgentActive = com.jarvis.assistant.automation.ActiveGoalSession.current().status == "RUNNING",
                statusLabel = phrase
            )
        }
        runCatching {
            val runtime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
            runtime.userProfileProvider = {
                val cfg = autoReplyConfig.value
                cfg.userName to cfg.userHonorific.ifBlank { "Sir" }
            }
            runtime.onRemoteKillOrCancelCallback = { reason ->
                com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot(reason = reason)
                if (_liveState.value.isActive) {
                    audioEngine.interruptPlayback()
                }
                com.jarvis.assistant.ui.theme.JarvisHaptics.playEyesFreeCue(
                    appContext,
                    com.jarvis.assistant.ui.theme.EyesFreeCue.ERROR_OR_SAFETY_PAUSE
                )
            }
        }
        audioEngine.onLocalBargeInCallback = { latencyMs, playedFraction ->
            liveClient.notifyLocalBargeInInterrupt()
            runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
            greetingSegmentGuard.markBargeInInterrupt()
            if (pendingReturnGreetingTurn.get()) {
                greetingInterruptedByBargeIn.set(true)
            }
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordBargeInEvent(latencyMs)
            com.jarvis.assistant.voice.ProactiveFollowUpMicController.onBargeInDuringProactiveSpeaking()

            val partialRaw = assistantTurnBuffer.toString().trim()
            val cleanedSoFar = com.jarvis.assistant.voice.LiveCaptionSanitizer.sanitizeCaptionChunk(
                ConversationalHyperAwarenessEngine.applyLlmSilentContract(partialRaw).cleanedText
            )
            if (cleanedSoFar.isNotEmpty()) {
                val progress = com.jarvis.assistant.voice.AdaptiveBargeInDetector.buildInterruptedProgress(
                    fullTranscript = cleanedSoFar,
                    playedFraction = playedFraction
                )
                _liveState.update { cur ->
                    cur.copy(
                        connectionState = if (cur.connectionState == LiveConnectionState.SPEAKING) {
                            LiveConnectionState.LISTENING
                        } else {
                            cur.connectionState
                        },
                        liveAssistantTranscript = progress.spokenPrefix
                    )
                }
                if (!_liveState.value.isIncognitoLive) {
                    viewModelScope.launch(Dispatchers.IO) {
                        UnifiedConversationMemory.recordInterruptedAssistantTurn(
                            surface = UnifiedDialogueSurface.LIVE_VOICE,
                            fullGeneratedText = cleanedSoFar,
                            playedFraction = playedFraction,
                            contextForBondEvolution = appContext
                        )
                    }
                }
            } else {
                _liveState.update { cur ->
                    cur.copy(
                        connectionState = if (cur.connectionState == LiveConnectionState.SPEAKING) {
                            LiveConnectionState.LISTENING
                        } else {
                            cur.connectionState
                        }
                    )
                }
            }
            assistantTurnBuffer.clear()
        }
        audioEngine.onPlaybackDrainedCallback = { _ ->
            _liveState.update { cur ->
                if (cur.connectionState == LiveConnectionState.SPEAKING) {
                    cur.copy(connectionState = LiveConnectionState.LISTENING)
                } else {
                    cur
                }
            }
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordAudioUnderrunCount(
                audioEngine.currentUnderrunCount()
            )
        }
        audioEngine.onAdaptiveSpeechActivityCallback = { rms, flatness, _ ->
            com.jarvis.assistant.voice.ProactiveFollowUpMicController.evaluateFollowUpSpeechFrame(
                rms = rms,
                spectralFlatness = flatness,
                adaptiveNoiseFloorRms = audioEngine.bargeInDetector.currentNoiseFloorRms(),
                frameDurationMs = 20L
            )
        }
        audioEngine.onAudioStreamEndNeededCallback = { _ ->
            liveTurnRequestedAtNs.set(System.nanoTime())
            liveTurnTtftRecorded.set(false)
            liveClient.sendAudioStreamEnd()
        }
        audioEngine.currentPartialUserTranscriptProvider = {
            _liveState.value.liveUserTranscript
        }
        audioEngine.onTurnBoundaryResetCallback = {
            audioEngine.bargeInDetector.clearActivePartialTranscript()
        }
        com.jarvis.assistant.voice.ProactiveFollowUpMicController.setWakeWordArbiterHooks(
            onReleaseWakeWord = {
                stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false, forceStop = false)
            },
            onRearmWakeWord = {
                if (settingsStore.current.allTimeBgVoice &&
                    !_liveState.value.isActive &&
                    !voiceSessionRequested.get()
                ) {
                    startBackgroundVoiceStandby()
                }
            },
            onReleaseWakeWordAsync = { onReleased ->
                bgVoiceStandbyRequested = false
                JarvisVoiceService.setAudioStreamListener(null)
                JarvisVoiceService.setKeepAliveRequested(false)
                JarvisVoiceService.releaseMicForLiveHandoverAsync { onReleased() }
            }
        )
        viewModelScope.launch {
            audioEngine.audioLevelFlow.collect { level ->
                _combinedAudioLevel.value = level
            }
        }
        viewModelScope.launch {
            audioEngine.isAiSpeakingFlow.collect { speakingNow ->
                if (!speakingNow) {
                    _liveState.update { cur ->
                        if (cur.connectionState == LiveConnectionState.SPEAKING) {
                            cur.copy(connectionState = LiveConnectionState.LISTENING)
                        } else {
                            cur
                        }
                    }
                }
            }
        }

        // Keep filteredHistorySessions reactive to DB mutations & pending soft-delete hiding
        viewModelScope.launch {
            combine(vault.chatSessions, _pendingUndoDelete) { sessions, pending ->
                sessions to pending?.session?.id
            }.collect { (sessions, pendingId) ->
                val query = _historySearchQuery.value.trim()
                if (query.isEmpty()) {
                    _filteredHistorySessions.value = sessions.filterNot { it.id == pendingId }
                } else {
                    refreshFilteredHistorySessions(query = query, debounceMs = 0L)
                }
            }
        }

        JarvisLiveForegroundService.onControlAction = { action ->
            when (action) {
                JarvisLiveForegroundService.ACTION_STOP -> stopLiveSession()
                JarvisLiveForegroundService.ACTION_TOGGLE_MUTE -> toggleLiveMute()
            }
        }

        com.jarvis.assistant.voice.AssistTriggerActivity.onAssistLiveRequested = { _ ->
            viewModelScope.launch(Dispatchers.Main) {
                if (!_liveState.value.isActive) {
                    openDirectLiveListeningFromNotification("")
                }
            }
        }

        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.onStopRequested = {
            viewModelScope.launch(Dispatchers.Main) {
                com.jarvis.assistant.automation.TaskEpochCoordinator.abortAndPivot("system_overlay_stop")
                if (_liveState.value.isActive) {
                    stopLiveSession()
                }
            }
        }

        toolExecutor.onAsyncGoalEvent = { status, message, confirmPrompt ->
            val spoken = (confirmPrompt?.takeIf { it.isNotBlank() } ?: message).trim()
            if (spoken.isNotEmpty()) {
                liveClient.setPendingUnspokenLivePrompt(spoken)
                val tag = if (status == "AWAITING_CONFIRMATION") "AGENT_CONFIRM_NEEDED" else "AGENT_OUTCOME"
                val sent = liveClient.sendRealtimeText("[$tag] $spoken")
                if (!sent) {
                    com.jarvis.assistant.voice.VoiceOutputArbiter.enqueuePendingLivePrompt(spoken)
                }
            }
        }

        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.onConfirmDecision = { approved ->
            viewModelScope.launch(Dispatchers.IO) {
                val res = toolExecutor.resolvePendingAgentConfirmation(approved)
                if (res != null) {
                    liveClient.setPendingUnspokenLivePrompt(res.message)
                    val sent = liveClient.sendRealtimeText("[OVERLAY_CONFIRM_RESULT] ${res.message}")
                    if (!sent) {
                        com.jarvis.assistant.voice.VoiceOutputArbiter.enqueuePendingLivePrompt(res.message)
                    }
                }
            }
        }

        viewModelScope.launch {
            _liveState.collect { live ->
                val statusLabel = when {
                    live.activeToolStatus.isNotBlank() -> live.activeToolStatus
                    live.isMuted -> "Mic muted"
                    live.connectionState == LiveConnectionState.SPEAKING -> "Speaking"
                    live.isActive -> "Listening"
                    else -> ""
                }
                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                    isLiveActive = live.isActive,
                    statusLabel = statusLabel
                )
            }
        }

        viewModelScope.launch {
            JarvisNotificationListenerService.incomingFlow.collect {
                _recentIncomingChats.value = JarvisNotificationListenerService.getRecentNotifications()
                loadAutoReplyHistory(reset = true)
            }
        }

        viewModelScope.launch {
            JarvisNotificationListenerService.isBoundFlow.collect {
                refreshPermissionsHealth()
                refreshOemCompatibilityReport()
            }
        }

        // Reactively enforce active language lock across Live Voice, Offline STT/TTS & All-Time Background Voice
        viewModelScope.launch {
            var previousLang: AssistantLanguage = settingsStore.current.language
            settings.collect { s ->
                val newLang = s.language
                if (newLang != previousLang) {
                    previousLang = newLang
                    if (bgVoiceStandbyRequested || JarvisVoiceService.isServiceRunning()) {
                        JarvisVoiceService.rememberRequestedConfig(
                            true,
                            newLang.bcp47,
                            "All-Time Voice Standby — listening (${newLang.displayLabel})"
                        )
                    }
                    if (_liveState.value.isActive) {
                        // Reconnect Live WebSocket immediately with the new language's strict systemInstruction (offloading DB work to IO)
                        val sSnap = s
                        val withCamera = _liveState.value.cameraVisionActive
                        val isScreenVision = _liveState.value.screenVisionActive
                        val autoCfg = autoReplyConfig.value
                        val pc = companionStatus.value
                        val currentMemories = memories.value
                        val currentGuides = navigationGuides.value
                        val topicHint = lastActiveTopicHintRef.get()
                        viewModelScope.launch {
                            val reconnectBuilt = withContext(Dispatchers.IO) {
                                val selfSnapshot = JarvisSelfAwareness.buildPromptSnapshot(
                                    appContext = appContext,
                                    settingsStore = settingsStore,
                                    vault = vault,
                                    deviceController = deviceController,
                                    isLiveActive = true,
                                    cameraVisionActive = withCamera,
                                    screenVisionActive = isScreenVision
                                )
                                val unifiedLiveContext = runCatching {
                                    JarvisContextEngine.getInstance(appContext).buildCompactPromptBlock(
                                        queryHint = topicHint,
                                        includeMemories = sSnap.memoryEnabled,
                                        maxMemories = 4,
                                        maxGuides = 3
                                    )
                                }.getOrDefault("")
                                val switchNowMs = System.currentTimeMillis()
                                val currentBond = runCatching {
                                    autonomousDb.getCompanionBondState().also { _bondState.value = it }
                                }.getOrDefault(CompanionBondStateRecord())
                                val switchManifest = runCatching {
                                    com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository
                                        .loadOrInitialize(appContext, nowMs = switchNowMs)
                                }.getOrDefault(com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.currentManifest)
                                val switchAmbient = runCatching {
                                    com.jarvis.assistant.hyperawareness.AmbientWorldAnchorEngine
                                        .getCurrentAnchor(appContext, nowMs = switchNowMs, allowNetworkRefresh = false)
                                        .promptLine
                                }.getOrDefault("")
                                val switchAff = runCatching {
                                    autonomousDb.getAffectiveState().also { _affectiveState.value = it }
                                }.getOrDefault(affectiveState.value)
                                val switchStage = currentBond.effectiveStageAt(switchNowMs, autoCfg.socialReceptivityScore)
                                val switchVocalCue = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                                    .buildContinuousSubtleProsodyCue(
                                        bioClockPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(switchNowMs),
                                        dominantDrive = switchAff.dominantDrive,
                                        bondStageNumber = switchStage.stageNumber
                                    )
                                val switchV5Slots = collectLiveV5PromptSlots(
                                    topicHint = topicHint,
                                    bondState = currentBond,
                                    affState = switchAff,
                                    manifest = switchManifest,
                                    language = newLang,
                                    memoryEnabled = sSnap.memoryEnabled,
                                    allMemories = currentMemories,
                                    nowMs = switchNowMs
                                )
                                val prompt = AssistantPersonality.buildSystemInstruction(
                                    language = newLang,
                                    userName = autoCfg.userName,
                                    userHonorific = autoCfg.userHonorific,
                                    assistantName = switchManifest.companionName.ifBlank { autoCfg.assistantName },
                                    memories = if (sSnap.memoryEnabled) currentMemories else emptyList(),
                                    guides = currentGuides,
                                    isLiveVoice = true,
                                    isCameraVision = withCamera,
                                    pcCompanionConnected = pc.connected,
                                    pcTools = pc.tools,
                                    recallQuery = topicHint,
                                    selfAwarenessSnapshot = selfSnapshot,
                                    webSearchEnabled = sSnap.webSearchEnabled,
                                    unifiedContextBlock = unifiedLiveContext,
                                    bondState = currentBond,
                                    socialReceptivityScore = autoCfg.socialReceptivityScore,
                                    sessionEntryMode = SessionEntryMode.NATURAL_RESUME,
                                    recentUnifiedDialogueBlock = UnifiedConversationMemory.formatRecentUnifiedDialogueBlock(),
                                    identityManifest = switchManifest,
                                    metaEvolutionLine = switchV5Slots.metaEvolutionLine,
                                    topOpinionLine = switchV5Slots.topOpinionLine,
                                    opinionGateOpen = switchV5Slots.opinionGateOpen,
                                    parkedThreadLine = switchV5Slots.parkedThreadLine,
                                    ambientWorldAnchorLine = switchAmbient,
                                    patternOrChapterLine = switchV5Slots.patternOrChapterLine,
                                    loyalPushbackHint = switchV5Slots.loyalPushbackHint,
                                    vocalDeliveryCue = switchVocalCue,
                                    layer6DirectiveLine = switchV5Slots.layer6DirectiveLine,
                                    retrievedChapterLines = emptyList(),
                                    enforceCompactTokenBudget = true
                                )
                                val decls = AssistantPersonality.buildFunctionDeclarations(
                                    hardwareToolsEnabled = sSnap.hardwareToolsEnabled,
                                    memoryEnabled = sSnap.memoryEnabled,
                                    pcTools = if (pc.connected) pc.tools else emptyList(),
                                    webSearchEnabled = sSnap.webSearchEnabled,
                                    includeWebSearchDeclarationAlways = true,
                                    queryHint = topicHint,
                                    isLiveVoice = true,
                                    compactRouting = true
                                )
                                val voice = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks
                                    .resolveLockedNativeVoiceId(appContext)
                                Triple(prompt, decls, voice)
                            }
                            if (_liveState.value.isActive) {
                                liveClient.connect(
                                    apiKey = sSnap.geminiApiKey,
                                    systemInstruction = reconnectBuilt.first,
                                    functionDeclarations = reconnectBuilt.second,
                                    webSearchEnabled = sSnap.webSearchEnabled,
                                    voiceName = reconnectBuilt.third,
                                    enableAffectiveDialog = com.jarvis.assistant.voice.GeminiLiveClient
                                        .isAffectiveDialogUserEnabled(appContext)
                                )
                            }
                        }
                    }
                }
                if (!s.spokenRepliesEnabled) {
                    stopAnySpokenReply()
                }
            }
        }

        // Reactive mid-call Web Search toggle sync: NEVER reconnect or send duplicate setup frames.
        // Only send a lightweight non-interrupting clientContent status note while Kotlin dispatcher enforces immediately.
        viewModelScope.launch {
            settingsStore.webSearchEnabled.collect { enabledNow ->
                val prev = lastObservedWebSearchEnabled
                lastObservedWebSearchEnabled = enabledNow
                if (prev != enabledNow && _liveState.value.isActive) {
                    val statusNote = if (enabledNow) {
                        "[WEB_SEARCH_STATUS: ON] Web Search has just been turned ON in Settings. You may now call `perform_web_search` for live queries."
                    } else {
                        "[WEB_SEARCH_STATUS: OFF_IN_SETTINGS] Web Search has just been turned OFF in Settings. Do not call `perform_web_search`; answer from built-in knowledge or briefly note Web Search is off in Settings."
                    }
                    liveClient.sendSystemStatusUpdate(statusNote)
                }
            }
        }

        // Reactive Accessibility binder & Web Search diagnostic refresh for Health Manager
        viewModelScope.launch {
            AccessibilityServiceHealth.isServiceBound.collect {
                refreshPermissionsHealth()
            }
        }
        viewModelScope.launch {
            LiveWebSearchEngine.lastResultCode.collect { code ->
                _permissionsHealth.update { it.copy(lastWebSearchStatusCode = code) }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                _bondState.value = autonomousDb.getCompanionBondState()
                _affectiveState.value = autonomousDb.getAffectiveState()
                val storedKey = settingsStore.current.geminiApiKey
                if (com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(storedKey)) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordApiKeyHydrated(
                        maskedTail = com.jarvis.assistant.voice.GeminiModelResolver.maskApiKeyTail(storedKey),
                        pcPaired = zeroTouchTunnelSnapshot.value.isConnected
                    )
                }
            }
        }

        screenVisionController.attachListeners(
            onScreenFrameBase64 = { base64Jpeg ->
                if (_liveState.value.isActive &&
                    !com.jarvis.assistant.vision.VisionFrameArbitrator.isWsScreenPushPaused() &&
                    !com.jarvis.assistant.vision.VisionFrameArbitrator.isPrivacyBlackoutActive()
                ) {
                    liveClient.sendVisionJpegFrame(base64Jpeg)
                }
            },
            onStateChanged = { active, _ ->
                _liveState.update { it.copy(screenVisionActive = active) }
                val baseline = when {
                    active -> com.jarvis.assistant.vision.VisionBaseline.LIVE_SCREEN_SHARE
                    voiceSessionWithCamera.get() -> com.jarvis.assistant.vision.VisionBaseline.LIVE_CAMERA
                    else -> com.jarvis.assistant.vision.VisionBaseline.NONE
                }
                com.jarvis.assistant.vision.VisionFrameArbitrator.setUserBaseline(baseline)
                if (_liveState.value.isActive && !_liveState.value.isIncognitoLive) {
                    val nextMode = when {
                        active -> LiveHubMode.SCREEN
                        voiceSessionWithCamera.get() -> LiveHubMode.CAMERA
                        else -> LiveHubMode.VOICE
                    }
                    switchActiveHubModeIfRunning(nextMode)
                }
                refreshPermissionsHealth()
            }
        )

        // Arm V5.6 Zero-Touch Local E2EE PC Tunnel Background Guardian & Wave 5 OneSoulHandoffRuntime
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val handoffRuntime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                handoffRuntime.setAutoTransferActiveCallToPcOnUnlock(
                    autoReplyConfigRepo.configFlow.value.autoTransferActiveCallToPcOnUnlock
                )
                handoffRuntime.setLocalBridges(
                    onFallbackCommandUtterance = { utterance ->
                        viewModelScope.launch(Dispatchers.IO) {
                            liveClient.sendSystemStatusUpdate("[PROACTIVE_REPLY] $utterance")
                        }
                    },
                    onPauseLocalYouTube = {
                        com.jarvis.assistant.youtube.YouTubeSmartController.controlActivePlayback(
                            context = appContext,
                            action = "pause"
                        )
                    },
                    onPlayLocalYouTube = { videoId, timestampSec, title ->
                        val url = "https://www.youtube.com/watch?v=$videoId" + if (timestampSec > 0) "&t=${timestampSec}s" else ""
                        viewModelScope.launch(Dispatchers.IO) {
                            com.jarvis.assistant.youtube.YouTubeSmartController.playSmart(
                                context = appContext,
                                rawQuery = url,
                                startTimestampSec = timestampSec
                            )
                        }
                        title.isNotBlank() || videoId.isNotBlank()
                    },
                    onExtractLocalYouTubeState = {
                        val st = com.jarvis.assistant.youtube.YouTubeSmartController.extractActiveYouTubeState(appContext)
                        if (st.videoId.isNotBlank()) st.videoId to st.timestampSec else null
                    },
                    onResolveLocalPendingApproval = { approved ->
                        viewModelScope.launch(Dispatchers.IO) {
                            val outcome = com.jarvis.assistant.automation.NativeToolExecutor.sharedAutonomousAgent
                                .resolvePendingConfirmation(approved)
                            liveClient.sendSystemStatusUpdate("[ANDROID_TIER_C_RESULT] ${outcome.message}")
                        }
                        true
                    },
                    onGetLocalPendingConfirmation = {
                        com.jarvis.assistant.automation.NativeToolExecutor.sharedAutonomousAgent
                            .currentPendingConfirmation()
                    }
                )
                zeroTouchPcTunnel.onReversePhoneCapabilityExec = { cap, args ->
                    toolExecutor.execute(cap, args)
                }
                handoffRuntime.attachToTunnel(zeroTouchPcTunnel)
                PcTunnelBackgroundGuardian.armGuardian(appContext)
                if (zeroTouchPcTunnel.currentCredentials() != null) {
                    zeroTouchPcTunnel.triggerZeroTouchReconnect(reason = "viewmodel_startup")
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            // Schedule daily rotating WorkManager Auto-Backup Vault (keep latest 5)
            JarvisAutoBackupWorker.scheduleDailyAutoBackup(appContext)
            refreshPermissionsHealth()
            refreshOemCompatibilityReport()

            val healed = vault.healOrphanLiveSegments()
            if (healed > 0) {
                dailyMemoryManager.compactDayMemory(
                    dayKey = JarvisVaultDatabase.formatDayKey(),
                    apiKey = settingsStore.current.geminiApiKey,
                    isOnline = onlineConnectivityMonitor.checkCurrentlyOnline(),
                    force = false
                )
            }
            dailyMemoryManager.performMidnightRolloverIfNeeded(
                todayDayKey = JarvisVaultDatabase.formatDayKey(),
                activeSegmentDayKey = activeDayKeyRef.get()
            )
            val migrated = BackupVaultManager.runFirstLaunchMigrationIfNeeded(appContext, settingsStore, vault)
            if (migrated > 0) {
                showToast("Migrated $migrated items from previous Jovin backup.")
            }
            refreshAutonomousCommData()
        }

        // Reconcile OS-backed exact reminders & pre-warm JARVIS Original Voice cache on startup
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                ReminderNotificationHelper.ensureChannels(appContext)
                ReminderAlarmScheduler.rescheduleAllActiveReminders(appContext)
            }
        }

        // Observe OS-fired reminders for foreground visual banner only (spoken audio is owned by ReminderPlaybackService)
        viewModelScope.launch {
            ReminderLiveEvents.firedReminders.collect { fired ->
                _ringingReminders.update { cur ->
                    if (cur.any { it.id == fired.id }) cur else cur + fired
                }
            }
        }

        viewModelScope.launch {
            settingsStore.settings
                .map { it.allTimeBgVoice }
                .distinctUntilChanged()
                .collect { enabled ->
                    if (enabled) {
                        if (!_liveState.value.isActive && !voiceSessionRequested.get()) {
                            startBackgroundVoiceStandby()
                        }
                    } else {
                        stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false)
                    }
                }
        }
    }

    private fun drainPendingReadOnlyRetries(trigger: PendingRetryTrigger) {
        val due = pendingRetryQueue.drainDueEntries(trigger)
        if (due.isEmpty()) return
        val curSettings = settings.value
        if (!curSettings.webSearchEnabled || curSettings.geminiApiKey.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            for (entry in due) {
                if (entry.kind != PendingRetryKind.WEB_SEARCH) continue
                val res = sharedWebSearchEngine.search(
                    query = entry.query,
                    apiKey = curSettings.geminiApiKey,
                    isEnabled = true,
                    locationHint = entry.locationHint,
                    depth = SearchDepth.QUICK,
                    isRetryAttempt = true
                )
                if (res is SearchResult.Success) {
                    val replyText = "Here is what I found for \"${entry.query}\":\n${res.summary}"
                    val targetSessionId = _activeSessionId.value?.takeIf { it.isNotBlank() }
                        ?: "hub_${JarvisVaultDatabase.formatDayKey()}"
                    vault.insertMessageAndTouchSession(
                        sessionId = targetSessionId,
                        item = ChatMessageItem(
                            id = "retry_${UUID.randomUUID().toString().take(8)}",
                            role = "assistant",
                            text = replyText,
                            timestampMs = System.currentTimeMillis(),
                            sessionId = targetSessionId
                        ),
                        fallbackMode = ChatSessionMode.CHAT
                    )
                    if (_activeSessionId.value == targetSessionId) {
                        _activeSessionMessages.value = vault.queryMessagesForSession(targetSessionId)
                    }
                    showToast("Finished looking up \"${entry.query}\".")
                }
            }
        }
    }

    private fun handleConnectivityTransition(isOnline: Boolean) {
        if (isOnline) {
            drainPendingReadOnlyRetries(PendingRetryTrigger.NETWORK_ONLINE)
        }
        if (!voiceSessionRequested.get()) return
        if (!isOnline) {
            if (_liveState.value.connectionState != LiveConnectionState.NETWORK_ERROR) {
                interruptedByNetworkDrop.set(true)
                stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false)
                liveClient.disconnect()
                audioEngine.stop()
                stopScreenVision()
                _liveState.update {
                    it.copy(
                        connectionState = LiveConnectionState.NETWORK_ERROR,
                        errorMessage = "Internet connection lost — waiting to auto-resume.",
                        activeToolStatus = "",
                        cameraVisionActive = false
                    )
                }
                JarvisLiveForegroundService.start(
                    context = appContext,
                    statusText = "Waiting for internet to resume...",
                    withCamera = false
                )
                showToast("Internet lost — Jovin Live will auto-resume when back online.")
            }
        } else if (interruptedByNetworkDrop.compareAndSet(true, false) ||
            _liveState.value.connectionState == LiveConnectionState.NETWORK_ERROR
        ) {
            interruptedByNetworkDrop.set(false)
            _liveState.update {
                it.copy(
                    connectionState = LiveConnectionState.RECONNECTING,
                    errorMessage = ""
                )
            }
            showToast("Internet restored — resuming Jovin Live...")
            startLiveSession(
                withCamera = voiceSessionWithCamera.get(),
                isConnectivityResume = true
            )
        }
    }

    fun toggleMacroPause() {
        macroOrchestrator.togglePause()
    }

    fun cancelActiveMacro(reason: String = "Cancelled from HUD") {
        if (macroOrchestrator.cancelActiveMacro(reason)) {
            showToast("Macro cancelled.")
        }
    }

    fun confirmMacroStep(editedPayload: String? = null) {
        macroOrchestrator.submitConfirmation(
            decision = MacroConfirmationDecision.CONFIRM,
            editedPayload = editedPayload
        )
    }

    fun skipMacroStep() {
        macroOrchestrator.submitConfirmation(MacroConfirmationDecision.SKIP)
    }

    fun dismissMacroBanner() {
        macroOrchestrator.dismissTerminalState()
    }

    fun openMacroConfirmationFromNotification() {
        _macroConfirmationFocusNonce.update { it + 1 }
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
        if (tab == MainTab.CALL && !_liveState.value.isActive) {
            if (settings.value.hasGeminiApiKey) {
                startLiveSession(withCamera = false)
            } else {
                showToast("Add your API key in Settings to use Jovin Live.")
            }
        }
    }

    fun openSheet(sheet: ActiveModalSheet) {
        if (sheet == ActiveModalSheet.DEVELOPER_VAULT && !isDeveloperVaultSessionValid()) {
            showToast("Developer Vault locked · Tap Jovin logo 5x to unlock.")
            return
        }
        if (sheet == ActiveModalSheet.AUTONOMOUS_COMM) {
            _autonomousCommInitialTab.value = 0
        }
        if (sheet == ActiveModalSheet.MEMORY_AND_GUIDES) {
            _memoryBankInitialFilter.value = UnifiedMemoryFilter.ALL
            viewModelScope.launch(Dispatchers.IO) { unifiedMemoryRepo.refresh() }
        }
        _activeSheet.value = sheet
        if (sheet == ActiveModalSheet.SETTINGS) {
            refreshPermissionsHealth()
        } else if (sheet == ActiveModalSheet.AUTONOMOUS_COMM) {
            refreshAutonomousCommData()
        }
    }

    fun openUnifiedMemoryBank(initialFilter: UnifiedMemoryFilter = UnifiedMemoryFilter.ALL) {
        _memoryBankInitialFilter.value = initialFilter
        _activeSheet.value = ActiveModalSheet.MEMORY_AND_GUIDES
        viewModelScope.launch(Dispatchers.IO) { unifiedMemoryRepo.refresh() }
    }

    fun openAutonomousCommMsgs() {
        _autonomousCommInitialTab.value = 1
        _activeSheet.value = ActiveModalSheet.AUTONOMOUS_COMM
        refreshAutonomousCommData()
    }

    fun dismissSheet() {
        _activeSheet.value = ActiveModalSheet.NONE
    }

    fun consumeSettingsFocusTarget() {
        _settingsFocusTarget.value = com.jarvis.assistant.ui.onboarding.SettingsFocusTarget.NONE
    }

    fun openQuickGuideFromAbout() {
        _reopenSettingsAfterQuickGuide.value = true
        _activeSheet.value = ActiveModalSheet.NONE
        _manualQuickGuideOpen.value = true
    }

    fun closeQuickGuide() {
        val shouldReopenSettings = _reopenSettingsAfterQuickGuide.value
        _reopenSettingsAfterQuickGuide.value = false
        _manualQuickGuideOpen.value = false
        if (shouldReopenSettings) {
            openSheet(ActiveModalSheet.SETTINGS)
        }
    }

    fun completeWelcomeExploreApp() {
        _manualQuickGuideOpen.value = false
        _reopenSettingsAfterQuickGuide.value = false
        com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.markWelcomeSeen(appContext)
    }

    fun completeWelcomeAddKey() {
        _manualQuickGuideOpen.value = false
        _reopenSettingsAfterQuickGuide.value = false
        _settingsFocusTarget.value = com.jarvis.assistant.ui.onboarding.SettingsFocusTarget.API_KEY
        com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.markWelcomeSeen(appContext)
        openSheet(ActiveModalSheet.SETTINGS)
    }

    fun showToast(message: String) {
        _statusToast.value = message
    }

    fun clearToast() {
        _statusToast.value = null
    }

    fun refreshPermissionsHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            val health = deviceController.inspectPermissionsHealth()
                .copy(lastWebSearchStatusCode = LiveWebSearchEngine.lastResultCode.value)
            _permissionsHealth.value = health
            _reminderPermissionHealth.value = ReminderAlarmScheduler.inspectPermissionHealth(appContext)
            if (health.recordAudio && pendingEnableAllTimeBgVoice) {
                pendingEnableAllTimeBgVoice = false
                withContext(Dispatchers.Main) {
                    setAllTimeBgVoice(true)
                }
            }
        }
    }

    fun buildRedactedDiagnosticsReport(): String {
        return deviceController.buildRedactedDiagnosticsReport(
            lastWebSearchResultCode = LiveWebSearchEngine.lastResultCode.value
        )
    }

    // ── Live Voice, Offline Fallback & Screen/Camera Vision ─────────────────

    fun toggleIncognitoLive() {
        val next = !_liveState.value.isIncognitoLive
        _liveState.update {
            it.copy(
                isIncognitoLive = next,
                activeSegmentId = if (next) "" else it.activeSegmentId
            )
        }
        if (next) {
            closeActiveHubSegment(closingReason = "INCOGNITO_SWITCH")
            showToast("Incognito Live ON — private turns & screen visuals won't be saved.")
        } else {
            if (_liveState.value.isActive) {
                val resumeMode = when {
                    _liveState.value.screenVisionActive -> LiveHubMode.SCREEN
                    voiceSessionWithCamera.get() || _liveState.value.cameraVisionActive -> LiveHubMode.CAMERA
                    else -> LiveHubMode.VOICE
                }
                switchActiveHubModeIfRunning(resumeMode)
            }
            showToast("Incognito Live OFF — saving resumed to Today's Live Hub.")
        }
    }

    private fun startSegmentHeartbeatLoop(segmentId: String, dayKey: String) {
        segmentHeartbeatJob?.cancel()
        segmentHeartbeatJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && activeSegmentIdRef.get() == segmentId) {
                delay(30_000L)
                if (activeSegmentIdRef.get() == segmentId && !_liveState.value.isIncognitoLive) {
                    val nowBeat = System.currentTimeMillis()
                    vault.touchLiveSegmentHeartbeat(segmentId, dayKey, nowBeat)
                    val mod = when (activeHubModeRef.get()) {
                        LiveHubMode.CAMERA -> GreetingModality.CAMERA.wireValue
                        LiveHubMode.SCREEN -> GreetingModality.SCREEN.wireValue
                        LiveHubMode.VOICE -> GreetingModality.VOICE.wireValue
                    }
                    vault.touchGreetingSessionHeartbeat(
                        nowMs = nowBeat,
                        modality = mod,
                        topicHint = lastActiveTopicHintRef.get()
                    )
                }
            }
        }
    }

    private fun closeActiveHubSegment(closingReason: String) {
        segmentHeartbeatJob?.cancel()
        segmentHeartbeatJob = null
        val prevSegId = activeSegmentIdRef.getAndSet(null)
        val prevDayKey = activeDayKeyRef.get()
        if (!prevSegId.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                vault.endLiveSegment(
                    segmentId = prevSegId,
                    endedAtMs = System.currentTimeMillis(),
                    closingReason = closingReason
                )
                if (!prevDayKey.isNullOrBlank()) {
                    dailyMemoryManager.compactDayMemory(
                        dayKey = prevDayKey,
                        apiKey = settings.value.geminiApiKey,
                        isOnline = onlineConnectivityMonitor.checkCurrentlyOnline(),
                        force = true
                    )
                }
            }
        }
    }

    private fun switchActiveHubModeIfRunning(nextMode: LiveHubMode) {
        if (!_liveState.value.isActive || _liveState.value.isIncognitoLive) return
        if (activeHubModeRef.get() == nextMode && !activeSegmentIdRef.get().isNullOrBlank()) return
        val dayKey = activeDayKeyRef.get()?.takeIf { it.isNotBlank() } ?: JarvisVaultDatabase.formatDayKey()
        activeHubModeRef.set(nextMode)
        viewModelScope.launch(Dispatchers.IO) {
            val prevSegId = activeSegmentIdRef.get()
            if (!prevSegId.isNullOrBlank()) {
                vault.endLiveSegment(prevSegId, System.currentTimeMillis(), "MODE_SWITCH")
            }
            val (_, newSeg) = vault.startLiveSegment(
                dayKey = dayKey,
                mode = nextMode,
                entryTrigger = EntryTrigger.USER_REENTRY,
                nowMs = System.currentTimeMillis(),
                awayDurationMs = 0L,
                defaultLanguage = settings.value.language.wireValue
            )
            activeSegmentIdRef.set(newSeg.segmentId)
            greetedSegmentIds.add(newSeg.segmentId) // mid-session mode switch never triggers duplicate greeting
            _liveState.update { it.copy(activeSegmentId = newSeg.segmentId, activeDayKey = dayKey) }
            startSegmentHeartbeatLoop(newSeg.segmentId, dayKey)
        }
    }

    fun startLiveSession(
        withCamera: Boolean = false,
        isConnectivityResume: Boolean = false,
        entryMode: SessionEntryMode? = null
    ) {
        liveSessionLaunchJob?.cancel()
        val wasIncognito = _liveState.value.isIncognitoLive
        val nowMs = System.currentTimeMillis()
        val resolvedEntryMode = entryMode ?: when {
            isConnectivityResume -> SessionEntryMode.NATURAL_RESUME
            !wasIncognito && UnifiedConversationMemory.isEligibleForNaturalResume(nowMs) ->
                SessionEntryMode.NATURAL_RESUME
            else -> SessionEntryMode.USER_EXPLICIT_WAKE
        }
        activeSessionEntryModeRef.set(resolvedEntryMode)
        proactiveContinuationPromoted.set(false)
        voiceSessionRequested.set(true)
        voiceSessionWithCamera.set(withCamera)
        ConversationalHyperAwarenessEngine.resetToActiveDialogue("live_session_start")
        JarvisGlobalArbitrator.requestExecutionSync(
            tier = ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT,
            ownerTag = "live_voice_session",
            detail = if (withCamera) "Live Camera Vision" else "Live Voice Call"
        )
        VoiceHardwareResilienceManager.refreshHardwareCapabilities(appContext)
        if (resolvedEntryMode != SessionEntryMode.PROACTIVE_CONTINUATION) {
            com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine.recordUserInteractionTimestamp(appContext, nowMs)
        }

        val activeDayIfResuming = activeDayKeyRef.get()?.takeIf { isConnectivityResume && it.isNotBlank() }
        val sessionDayKey = activeDayIfResuming ?: JarvisVaultDatabase.formatDayKey(nowMs)
        val initialScreenVisionActive = _liveState.value.screenVisionActive
        val targetMode = when {
            withCamera -> LiveHubMode.CAMERA
            initialScreenVisionActive -> LiveHubMode.SCREEN
            else -> LiveHubMode.VOICE
        }
        activeHubModeRef.set(targetMode)

        val currentSettings = settings.value
        val autoCfg = autoReplyConfig.value
        val onlineNow = onlineConnectivityMonitor.checkCurrentlyOnline()

        if (!onlineNow) {
            closeActiveHubSegment(closingReason = "NETWORK_OFFLINE")
            voiceSessionRequested.set(true)
            interruptedByNetworkDrop.set(true)
            _liveState.update {
                it.copy(
                    connectionState = LiveConnectionState.NETWORK_ERROR,
                    cameraVisionActive = false,
                    screenVisionActive = false,
                    errorMessage = "Internet connection required — will auto-resume when online.",
                    activeSegmentId = "",
                    activeDayKey = ""
                )
            }
            showToast("Internet connection required for Jovin Live.")
            return
        }

        if (!currentSettings.hasGeminiApiKey) {
            voiceSessionRequested.set(false)
            interruptedByNetworkDrop.set(false)
            closeActiveHubSegment(closingReason = "AUTH_ERROR")
            lastLiveSessionStoppedAtMs = System.currentTimeMillis()
            _liveState.update {
                it.copy(
                    connectionState = LiveConnectionState.AUTH_ERROR,
                    errorMessage = "API key required. Tap to configure in Settings.",
                    activeSegmentId = "",
                    activeDayKey = ""
                )
            }
            openSheet(ActiveModalSheet.SETTINGS)
            showToast("API key required. Tap to configure in Settings.")
            return
        }

        interruptedByNetworkDrop.set(false)
        stopAnySpokenReply()
        stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false, forceStop = false)
        assistantTurnBuffer.clear()
        pendingUncommittedUserLine.set("")
        liveTranscriptBubbleOrderer.reset()
        liveBubbleSessionEpoch.set(System.currentTimeMillis())
        isReconnectCycle.set(false)
        userTurnAwaitingFreshUtterance.set(true)
        _liveState.update {
            it.copy(
                connectionState = LiveConnectionState.CONNECTING,
                cameraVisionActive = withCamera,
                liveUserTranscript = "",
                liveAssistantTranscript = "",
                errorMessage = "",
                reconnectAttempt = 0
            )
        }

        val currentMemories = memories.value
        val currentGuides = navigationGuides.value
        val pc = companionStatus.value
        val fallbackAff = affectiveState.value

        liveSessionLaunchJob = viewModelScope.launch {
            val prep = withContext(Dispatchers.IO) {
                if (!wasIncognito && !isConnectivityResume) {
                    runCatching { vault.healOrphanLiveSegments(nowMs) }
                    dailyMemoryManager.performMidnightRolloverIfNeeded(
                        todayDayKey = sessionDayKey,
                        activeSegmentDayKey = activeDayKeyRef.get()
                    )
                }

                val returnContext = ReturnContextBuilder.build(
                    appContext = appContext,
                    vault = vault,
                    autonomousDb = autonomousDb,
                    activeMode = targetMode,
                    fallbackLanguage = currentSettings.language,
                    addressedUser = autoCfg.formattedUserTitle,
                    nowMs = nowMs,
                    dayKey = sessionDayKey,
                    isReconnectRecovery = isConnectivityResume,
                    isOnline = onlineNow
                )

                var segmentIdForRun = activeSegmentIdRef.get().orEmpty()
                var hubSessionIdForRun = activeLiveHistorySessionId
                var newSegmentStarted = false
                if (!wasIncognito && !isConnectivityResume) {
                    val (hub, seg) = vault.startLiveSegment(
                        dayKey = sessionDayKey,
                        mode = targetMode,
                        entryTrigger = returnContext.entryTrigger,
                        nowMs = nowMs,
                        awayDurationMs = returnContext.awayDurationMs,
                        defaultLanguage = returnContext.resolvedLanguage.wireValue
                    )
                    segmentIdForRun = seg.segmentId
                    hubSessionIdForRun = hub.hubSessionId
                    newSegmentStarted = true
                }

                val persistedGreetingState = if (!wasIncognito) {
                    runCatching { vault.getGreetingSessionState() }.getOrDefault(com.jarvis.assistant.data.GreetingSessionStateRecord())
                } else {
                    com.jarvis.assistant.data.GreetingSessionStateRecord()
                }
                val greetingModality = when (targetMode) {
                    LiveHubMode.CAMERA -> GreetingModality.CAMERA
                    LiveHubMode.SCREEN -> GreetingModality.SCREEN
                    LiveHubMode.VOICE -> GreetingModality.VOICE
                }
                val ambientSignals = SituationalGreetingEngine.readAmbientSignals(appContext)
                val greetingDecision = SituationalGreetingEngine.evaluate(
                    persistedState = persistedGreetingState,
                    modality = greetingModality,
                    language = returnContext.resolvedLanguage,
                    addressedUser = autoCfg.formattedUserTitle,
                    isIncognito = wasIncognito,
                    isReconnectRecovery = isConnectivityResume,
                    wasUnexpectedExit = returnContext.wasUnexpectedExit,
                    autoReplyDelta = returnContext.autoReplyDelta,
                    openLoops = returnContext.openLoops,
                    ambientSignals = ambientSignals
                )

                val briefingPayload = if (greetingDecision.shouldSpeakOpening && returnContext.shouldTriggerGreeting) {
                    AutoReplyBriefingCoordinator.prepareBriefingInjection(
                        context = appContext,
                        language = returnContext.resolvedLanguage,
                        addressedUser = autoCfg.formattedUserTitle
                    )
                } else null

                val currentBond = runCatching {
                    autonomousDb.getCompanionBondState().also { _bondState.value = it }
                }.getOrDefault(CompanionBondStateRecord())
                val effectiveBondStage = currentBond.effectiveStageAt(nowMs, autoCfg.socialReceptivityScore)
                val isStressOverride = currentBond.isActualStressOverrideActiveAt(nowMs)
                val liveV5Manifest = runCatching {
                    com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.loadOrInitialize(appContext, nowMs = nowMs)
                }.getOrDefault(com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.currentManifest)
                val isDay0FirstMeeting = !wasIncognito &&
                    currentBond.bondScore == 0 &&
                    autoCfg.userName.isBlank() &&
                    currentMemories.isEmpty()

                val rawDailyMemoryBlock = if (!wasIncognito) {
                    dailyMemoryManager.buildBudgetedMemoryBlock(
                        dayKey = sessionDayKey,
                        activeMode = targetMode,
                        awayDeltaSummary = ReturnContextBuilder.formatCompactAwayDeltaSummary(returnContext)
                    )
                } else {
                    ""
                }
                val wave4AbsenceAssessment = if (!wasIncognito && !isConnectivityResume) {
                    runCatching {
                        com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine.assessReturn(
                            context = appContext,
                            nowMillis = nowMs,
                            language = returnContext.resolvedLanguage,
                            contextShifted = greetingDecision.shouldSpeakOpening,
                            wingmanShieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(nowMs),
                            consumeInnerWorld = true
                        )
                    }.getOrNull()
                } else {
                    null
                }
                if (!wasIncognito) {
                    runCatching {
                        com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
                            context = appContext,
                            isScreenOrPcActive = true,
                            nowMillis = nowMs,
                            wingmanShieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(nowMs),
                            language = returnContext.resolvedLanguage
                        )
                    }
                }
                val combinedReentryDirective = listOf(
                    greetingDecision.reentryDirective,
                    wave4AbsenceAssessment?.openerDirective.orEmpty()
                ).filter { it.isNotBlank() }
                    .joinToString(" ")
                    .let { com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer.sanitize(it) }
                val (budgetedMemoryBlock, budgetedReentryDirective) = SituationalGreetingEngine.fitWithinCombinedBudget(
                    dailyMemoryBlock = rawDailyMemoryBlock,
                    reentryDirective = combinedReentryDirective
                )

                val topicHint = lastActiveTopicHintRef.get()
                val selfSnapshot = JarvisSelfAwareness.buildPromptSnapshot(
                    appContext = appContext,
                    settingsStore = settingsStore,
                    vault = vault,
                    deviceController = deviceController,
                    isLiveActive = true,
                    cameraVisionActive = withCamera,
                    screenVisionActive = initialScreenVisionActive
                )
                val unifiedLiveContext = runCatching {
                    JarvisContextEngine.getInstance(appContext).buildCompactPromptBlock(
                        queryHint = topicHint,
                        includeMemories = currentSettings.memoryEnabled && !wasIncognito,
                        maxMemories = 4,
                        maxGuides = 3
                    )
                }.getOrDefault("")
                val recentUnifiedDialogue = if (!wasIncognito) {
                    UnifiedConversationMemory.formatRecentUnifiedDialogueBlock()
                } else {
                    ""
                }
                val isSilentProactiveHandoff = resolvedEntryMode == SessionEntryMode.PROACTIVE_CONTINUATION
                val immediatePriorTurn = if (isSilentProactiveHandoff && !wasIncognito) {
                    UnifiedConversationMemory.formatImmediatePriorTurnBlock()
                } else {
                    ""
                }
                val liveAmbientAnchor = runCatching {
                    com.jarvis.assistant.hyperawareness.AmbientWorldAnchorEngine.getCurrentAnchor(
                        context = appContext,
                        nowMs = nowMs,
                        allowNetworkRefresh = false
                    ).promptLine
                }.getOrDefault("")
                val liveAffNow = runCatching {
                    autonomousDb.getAffectiveState().also { _affectiveState.value = it }
                }.getOrDefault(fallbackAff)
                com.jarvis.assistant.hyperawareness.AntiRepetitionLedger.loadFromStorage(appContext)
                val liveBioPhaseNow = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(nowMs)
                // Wave 3 Fluid Setup: NEVER freeze static emotional micro-expressions at setup; send neutral fluid baseline
                val initialVocalDecision = com.jarvis.assistant.hyperawareness.VocalMicroExpressionDecision(
                    expression = null,
                    intensity = 0.25f,
                    voiceOnlyCue = com.jarvis.assistant.hyperawareness.RealTimePsychePulse
                        .buildFluidSessionSetupBaseline(liveBioPhaseNow, effectiveBondStage.stageNumber)
                )
                val initialVocalCue = initialVocalDecision.voiceOnlyCue
                val liveV5Slots = if (!wasIncognito) {
                    collectLiveV5PromptSlots(
                        topicHint = topicHint,
                        bondState = currentBond,
                        affState = liveAffNow,
                        manifest = liveV5Manifest,
                        language = returnContext.resolvedLanguage,
                        memoryEnabled = currentSettings.memoryEnabled,
                        allMemories = currentMemories,
                        nowMs = nowMs
                    )
                } else {
                    LiveV5PromptSlots()
                }
                val systemPrompt = AssistantPersonality.buildSystemInstruction(
                    language = returnContext.resolvedLanguage,
                    userName = autoCfg.userName,
                    userHonorific = autoCfg.userHonorific,
                    assistantName = liveV5Manifest.companionName.ifBlank { autoCfg.assistantName },
                    memories = if (currentSettings.memoryEnabled && !wasIncognito) currentMemories else emptyList(),
                    guides = currentGuides,
                    isLiveVoice = true,
                    isCameraVision = withCamera,
                    pcCompanionConnected = pc.connected,
                    pcTools = pc.tools,
                    recallQuery = topicHint,
                    selfAwarenessSnapshot = selfSnapshot,
                    autoReplyBriefingBlock = if (!wasIncognito) briefingPayload?.systemContextBlock.orEmpty() else "",
                    dailyLiveMemoryBlock = budgetedMemoryBlock,
                    returnAwarenessBlock = budgetedReentryDirective,
                    webSearchEnabled = currentSettings.webSearchEnabled,
                    unifiedContextBlock = unifiedLiveContext,
                    bondState = currentBond,
                    socialReceptivityScore = autoCfg.socialReceptivityScore,
                    sessionEntryMode = resolvedEntryMode,
                    recentUnifiedDialogueBlock = recentUnifiedDialogue,
                    immediatePriorTurnBlock = immediatePriorTurn,
                    identityManifest = liveV5Manifest,
                    metaEvolutionLine = liveV5Slots.metaEvolutionLine,
                    topOpinionLine = liveV5Slots.topOpinionLine,
                    opinionGateOpen = liveV5Slots.opinionGateOpen,
                    parkedThreadLine = liveV5Slots.parkedThreadLine,
                    ambientWorldAnchorLine = liveAmbientAnchor,
                    patternOrChapterLine = liveV5Slots.patternOrChapterLine,
                    loyalPushbackHint = liveV5Slots.loyalPushbackHint,
                    vocalDeliveryCue = initialVocalCue,
                    layer6DirectiveLine = liveV5Slots.layer6DirectiveLine,
                    retrievedChapterLines = emptyList(),
                    enforceCompactTokenBudget = true
                )
                // Always declare perform_web_search in Live setup (no mid-call reconnects needed; Kotlin gate enforces toggle)
                val declarations = AssistantPersonality.buildFunctionDeclarations(
                    hardwareToolsEnabled = currentSettings.hardwareToolsEnabled,
                    memoryEnabled = currentSettings.memoryEnabled,
                    pcTools = if (pc.connected) pc.tools else emptyList(),
                    webSearchEnabled = currentSettings.webSearchEnabled,
                    includeWebSearchDeclarationAlways = true,
                    queryHint = topicHint,
                    isLiveVoice = true,
                    compactRouting = true
                )
                val lockedVoice = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks
                    .resolveLockedNativeVoiceId(appContext)

                PreparedLiveSessionLaunch(
                    returnContext = returnContext,
                    segmentIdForRun = segmentIdForRun,
                    hubSessionIdForRun = hubSessionIdForRun,
                    newSegmentStarted = newSegmentStarted,
                    greetingDecision = greetingDecision,
                    briefingPayload = briefingPayload,
                    currentBond = currentBond,
                    effectiveBondStage = effectiveBondStage,
                    isStressOverride = isStressOverride,
                    liveV5Manifest = liveV5Manifest,
                    isDay0FirstMeeting = isDay0FirstMeeting,
                    liveAffNow = liveAffNow,
                    liveBioPhaseNow = liveBioPhaseNow,
                    initialVocalDecision = initialVocalDecision,
                    initialVocalCue = initialVocalCue,
                    systemPrompt = systemPrompt,
                    declarations = declarations,
                    lockedVoice = lockedVoice
                )
            }

            if (!voiceSessionRequested.get()) return@launch

            lastActiveReturnContextRef.set(prep.returnContext)
            if (prep.newSegmentStarted) {
                activeDayKeyRef.set(sessionDayKey)
                activeSegmentIdRef.set(prep.segmentIdForRun)
                activeLiveHistorySessionId = prep.hubSessionIdForRun
                startSegmentHeartbeatLoop(prep.segmentIdForRun, sessionDayKey)
            } else if (wasIncognito) {
                activeDayKeyRef.set(null)
                activeSegmentIdRef.set(null)
                activeLiveHistorySessionId = null
                segmentHeartbeatJob?.cancel()
            }
            _liveState.update {
                it.copy(
                    activeSegmentId = if (wasIncognito) "" else prep.segmentIdForRun,
                    activeDayKey = if (wasIncognito) "" else sessionDayKey
                )
            }

            lastGreetingDecisionRef.set(prep.greetingDecision)
            greetingSegmentGuard.beginSegment(prep.segmentIdForRun.ifBlank { "incognito_$nowMs" })
            pendingLiveBriefingIds.set(prep.briefingPayload?.itemIds.orEmpty())

            greetingInterruptedByBargeIn.set(false)
            val isSilentProactiveHandoff = resolvedEntryMode == SessionEntryMode.PROACTIVE_CONTINUATION
            val shouldDeliverGreeting = !isSilentProactiveHandoff &&
                !isConnectivityResume &&
                prep.greetingDecision.shouldSpeakOpening &&
                (prep.segmentIdForRun.isEmpty() || greetedSegmentIds.add(prep.segmentIdForRun))

            if (shouldDeliverGreeting) {
                pendingReturnGreetingTurn.set(true)
                pendingBriefingWatermarkTs.set(prep.returnContext.autoReplyDelta.latestItemTs)
                val naturalWakeCue = UnifiedJarvisSoulProvider.selectNaturalStageWakeCue(
                    stage = prep.effectiveBondStage,
                    language = prep.returnContext.resolvedLanguage,
                    stressOverrideActive = prep.isStressOverride
                )
                val greetingCue = when {
                    prep.briefingPayload != null -> prep.briefingPayload.liveConnectKickoffPrompt
                    prep.isDay0FirstMeeting -> UnifiedJarvisSoulProvider.buildDay0FirstTimeOpeningDirective(
                        language = prep.returnContext.resolvedLanguage,
                        assistantName = prep.liveV5Manifest.companionName.ifBlank { autoCfg.assistantName }
                    )
                    else -> "Respond with a natural, warm, stage-matched ultra-short opener (e.g. \"$naturalWakeCue\") for ${autoCfg.formattedUserTitle} in ${prep.returnContext.resolvedLanguage.displayLabel} following [REENTRY_DIRECTIVE] and ZERO corporate or butler clichés."
                }
                pendingLiveKickoffPrompt.set(greetingCue)
                liveBriefingKickoffSent.set(false)
            } else {
                pendingReturnGreetingTurn.set(false)
                pendingBriefingWatermarkTs.set(0L)
                pendingLiveKickoffPrompt.set(null)
                liveBriefingKickoffSent.set(true)
            }

            com.jarvis.assistant.voice.ProactiveFollowUpMicController.releaseWakeWordAndAwait()
            if (!voiceSessionRequested.get()) return@launch

            val audioStarted = audioEngine.start { pcmChunk ->
                if (com.jarvis.assistant.voice.SilentHoldMuteController.shouldBlockAudioUplink()) {
                    return@start
                }
                val isBtSco = VoiceHardwareResilienceManager.hardwareStatus.value.isBluetoothScoActive
                if (activeSessionEntryModeRef.get() == SessionEntryMode.PROACTIVE_CONTINUATION &&
                    VoiceHardwareResilienceManager.isWithinTtsOrEchoTail(isBluetoothSco = isBtSco)
                ) {
                    return@start
                }
                liveClient.sendPcmAudioChunk(pcmChunk)
            }
            if (!audioStarted) {
                voiceSessionRequested.set(false)
                closeActiveHubSegment(closingReason = "MIC_PERMISSION_ERROR")
                _liveState.update {
                    it.copy(
                        connectionState = LiveConnectionState.ERROR,
                        errorMessage = "Microphone permission is required for Live Voice.",
                        activeSegmentId = "",
                        activeDayKey = ""
                    )
                }
                showToast("Grant Microphone permission to use Live Voice.")
                return@launch
            }

            JarvisLiveForegroundService.start(
                context = appContext,
                statusText = if (withCamera) "Live Camera Vision active" else "Listening live...",
                withCamera = withCamera
            )

            if (!withCamera && currentSettings.autoScreenVisionEnabled && !_liveState.value.screenVisionActive) {
                if (screenVisionController.startAccessibilityStream()) {
                    _liveState.update { it.copy(screenVisionActive = true) }
                }
            }

            com.jarvis.assistant.hyperawareness.RealTimePsychePulse.startActiveSession(
                mode = com.jarvis.assistant.hyperawareness.PsycheSessionMode.LIVE_VOICE,
                initialAffective = prep.liveAffNow,
                scope = viewModelScope
            )
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.updateLastTurn { cur ->
                cur.copy(
                    timestampMs = nowMs,
                    surface = if (withCamera) "LIVE_CAMERA_VISION" else "LIVE_VOICE",
                    bondScore = prep.currentBond.bondScore,
                    bondStageNumber = prep.effectiveBondStage.stageNumber,
                    valence = prep.liveAffNow.valence,
                    arousal = prep.liveAffNow.arousal,
                    attachment = prep.liveAffNow.attachment,
                    hurtScore = prep.liveAffNow.hurtScore,
                    socialReceptivity = autoCfg.socialReceptivityScore,
                    dominantDrive = prep.liveAffNow.dominantDrive.wireValue,
                    bioClockPhase = prep.liveBioPhaseNow.wireValue,
                    vocalExpressionWire = prep.initialVocalDecision.expression?.wireValue ?: "SUBTLE_PROSODY",
                    vocalCueSummary = prep.initialVocalCue,
                    continuousProsodyActive = prep.initialVocalDecision.expression == null && prep.initialVocalCue.isNotBlank(),
                    subtextFlag = "NONE",
                    antiFixItActive = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.currentState.antiFixItMode,
                    wingmanShieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(nowMs),
                    visualCoPresenceActive = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.active ||
                        _liveState.value.screenVisionActive ||
                        _liveState.value.cameraVisionActive ||
                        com.jarvis.assistant.JarvisScreenShareService.isRunning(),
                    voiceName = prep.lockedVoice,
                    soulPromptTokens = UnifiedJarvisSoulProvider.lastComposedV5TotalTokens
                )
            }
            com.jarvis.assistant.voice.VoiceOutputArbiter.onLiveConnectionState(
                com.jarvis.assistant.data.LiveConnectionState.CONNECTING,
                userRequestedSession = true
            )
            liveClient.connect(
                apiKey = currentSettings.geminiApiKey,
                systemInstruction = prep.systemPrompt,
                functionDeclarations = prep.declarations,
                webSearchEnabled = currentSettings.webSearchEnabled,
                voiceName = prep.lockedVoice,
                enableAffectiveDialog = com.jarvis.assistant.voice.GeminiLiveClient
                    .isAffectiveDialogUserEnabled(appContext)
            )
        }
    }

    fun stopLiveSession() {
        com.jarvis.assistant.voice.VoiceOutputArbiter.onLiveSessionExplicitlyStopped()
        liveSessionLaunchJob?.cancel()
        liveSessionLaunchJob = null
        liveTurnPipelineJob?.cancel()
        liveTurnPipelineJob = null
        val pendingFinalUserTurn = pendingLiveTurnTextRef.getAndSet(null)
            ?.takeIf { it.isNotBlank() }
            ?: pendingUncommittedUserLine.getAndSet("").takeIf { it.isNotBlank() }
        pendingUncommittedUserLine.set("")
        if (!pendingFinalUserTurn.isNullOrBlank()) {
            livePostTurnScope.launch {
                runFinalizedLiveUserTurnPipeline(pendingFinalUserTurn)
            }
        }
        userTurnAwaitingFreshUtterance.set(true)
        val wasIncognitoStop = _liveState.value.isIncognitoLive
        val stopModality = when (activeHubModeRef.get()) {
            LiveHubMode.CAMERA -> GreetingModality.CAMERA.wireValue
            LiveHubMode.SCREEN -> GreetingModality.SCREEN.wireValue
            LiveHubMode.VOICE -> GreetingModality.VOICE.wireValue
        }
        val stopTopic = lastActiveTopicHintRef.get()
        val stoppedAtMs = System.currentTimeMillis()
        if (!wasIncognitoStop && _liveState.value.isActive) {
            viewModelScope.launch(Dispatchers.IO) {
                vault.touchGreetingSessionHeartbeat(
                    nowMs = stoppedAtMs,
                    modality = stopModality,
                    topicHint = stopTopic
                )
            }
        }
        closeActiveHubSegment(closingReason = "USER_ENDED")
        activeLiveHistorySessionId = null
        activeDayKeyRef.set(null)
        voiceSessionRequested.set(false)
        voiceSessionWithCamera.set(false)
        interruptedByNetworkDrop.set(false)
        isReconnectCycle.set(false)
        pendingReturnGreetingTurn.set(false)
        greetingInterruptedByBargeIn.set(false)
        pendingBriefingWatermarkTs.set(0L)
        pendingLiveBriefingIds.set(emptyList())
        pendingLiveKickoffPrompt.set(null)
        liveBriefingKickoffSent.set(false)
        lastLiveSessionStoppedAtMs = stoppedAtMs
        stopScreenVision()
        liveClient.disconnect()
        com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine.processCameraFrame(
            context = appContext,
            sample = com.jarvis.assistant.hyperawareness.CameraFrameSample(
                lumaMean0To1 = 0.5f,
                nowMs = stoppedAtMs
            ),
            isLiveCameraOrCoPresenceActive = false
        )
        com.jarvis.assistant.hyperawareness.RealTimePsychePulse.stopToStandby()
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordAudioUnderrunCount(
            audioEngine.currentUnderrunCount()
        )
        audioEngine.stop()
        com.jarvis.assistant.voice.SilentHoldMuteController.wakeFromTapOrPhrase("session_stopped")
        com.jarvis.assistant.voice.ProactiveFollowUpMicController.cancelAndReturnToStandby(
            context = appContext,
            reason = "live_session_stopped"
        )
        JarvisLiveForegroundService.stop(appContext)
        JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT, "live_voice_session")
        ConversationalHyperAwarenessEngine.enterStandbyIdle("session_stopped")
        assistantTurnBuffer.clear()
        _combinedAudioLevel.value = 0f
        _liveState.update {
            it.copy(
                connectionState = LiveConnectionState.IDLE,
                isMuted = false,
                cameraVisionActive = false,
                screenVisionActive = false,
                activeToolStatus = "",
                reconnectAttempt = 0,
                sessionStartedAtMs = 0L,
                isIncognitoLive = false,
                activeSegmentId = "",
                activeDayKey = ""
            )
        }
        if (settingsStore.current.allTimeBgVoice) {
            com.jarvis.assistant.voice.ProactiveFollowUpMicController.scheduleWakeWordRearmAfterPlayback()
        }
    }

    fun setAllTimeBgVoice(
        enabled: Boolean,
        onMissingMicPermission: (() -> Unit)? = null
    ) {
        if (enabled) {
            val hasMic = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                pendingEnableAllTimeBgVoice = true
                settingsStore.update { it.copy(allTimeBgVoice = false) }
                onMissingMicPermission?.invoke()
                showToast("Grant Microphone permission to enable All-Time Background Voice.")
                return
            }
            pendingEnableAllTimeBgVoice = false
            settingsStore.update { it.copy(allTimeBgVoice = true) }
            val started = if (_liveState.value.isActive) true else startBackgroundVoiceStandby()
            if (started) {
                showToast("All-Time Background Voice active.")
            } else {
                showToast("All-Time Voice saved. Reopen or tap Call if background mic was restricted.")
            }
        } else {
            pendingEnableAllTimeBgVoice = false
            settingsStore.update { it.copy(allTimeBgVoice = false) }
            stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false, forceStop = true)
            showToast("All-Time Background Voice disabled.")
        }
    }

    private fun startBackgroundVoiceStandby(): Boolean {
        val currentSettings = settingsStore.current
        if (!currentSettings.allTimeBgVoice || _liveState.value.isActive || voiceSessionRequested.get()) {
            return false
        }
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return false

        bgVoiceConsecutiveSpeechCount = 0
        lastBgSpeechChunkMs = 0L
        bgVoiceStandbyRequested = true
        JarvisVoiceService.setMicNoiseFilterLevel("balanced")
        JarvisVoiceService.beginStandbySession()
        JarvisVoiceService.rememberRequestedConfig(
            true,
            currentSettings.language.bcp47,
            "All-Time Voice Standby — listening"
        )
        JarvisVoiceService.setAudioStreamListener { _, _, _, assistantSpeakingNow, activeSpeech ->
            val now = System.currentTimeMillis()
            if ((now - lastLiveSessionStoppedAtMs) < 2_500L) {
                return@setAudioStreamListener
            }
            if (!assistantSpeakingNow && activeSpeech &&
                !_liveState.value.isActive &&
                !voiceSessionRequested.get()
            ) {
                if (now - lastBgSpeechChunkMs <= 750L) {
                    bgVoiceConsecutiveSpeechCount += 1
                } else {
                    bgVoiceConsecutiveSpeechCount = 1
                }
                lastBgSpeechChunkMs = now
                if (bgVoiceConsecutiveSpeechCount >= 2) {
                    bgVoiceConsecutiveSpeechCount = 0
                    val s = settingsStore.current
                    if (!s.hasGeminiApiKey && onlineConnectivityMonitor.checkCurrentlyOnline()) {
                        if ((now - lastLiveSessionStoppedAtMs) < 12_000L) {
                            return@setAudioStreamListener
                        }
                    }
                    viewModelScope.launch(Dispatchers.Main) {
                        if (settingsStore.current.allTimeBgVoice &&
                            !_liveState.value.isActive &&
                            !voiceSessionRequested.get()
                        ) {
                            startLiveSession(withCamera = false)
                        }
                    }
                }
            }
        }
        val started = runCatching {
            ContextCompat.startForegroundService(
                appContext,
                JarvisVoiceService.buildPendingStartIntent(appContext)
            )
        }.isSuccess
        if (!started) {
            bgVoiceStandbyRequested = false
            JarvisVoiceService.releaseMicSynchronouslyForLiveHandover()
        }
        return started
    }

    private fun stopBackgroundVoiceStandby(
        keepAlive: Boolean = false,
        awaitAudioRelease: Boolean = false,
        forceStop: Boolean = false
    ) {
        val wasActiveOrRequested = bgVoiceStandbyRequested ||
            JarvisVoiceService.isServiceRunning() ||
            JarvisVoiceService.isKeepAliveRequested()
        val tokenAtStop = JarvisVoiceService.currentStandbySessionToken()
        bgVoiceStandbyRequested = false
        JarvisVoiceService.setAudioStreamListener(null)
        if (!keepAlive) {
            JarvisVoiceService.setKeepAliveRequested(false)
        }
        if (awaitAudioRelease) {
            JarvisVoiceService.releaseMicSynchronouslyForLiveHandover()
        }
        if (wasActiveOrRequested || JarvisVoiceService.isServiceRunning()) {
            val stopIntent = Intent(appContext, JarvisVoiceService::class.java).apply {
                action = JarvisVoiceService.ACTION_STOP
                putExtra(JarvisVoiceService.EXTRA_FORCE_STOP, forceStop)
                if (tokenAtStop > 0L) {
                    putExtra(JarvisVoiceService.EXTRA_SESSION_TOKEN, tokenAtStop)
                }
            }
            runCatching { appContext.startService(stopIntent) }
        }
    }

    fun toggleLiveMute() {
        val current = _liveState.value
        val next = !current.isMuted
        if (!next && com.jarvis.assistant.voice.SilentHoldMuteController.snapshot.value.isPaused) {
            com.jarvis.assistant.voice.SilentHoldMuteController.wakeFromTapOrPhrase(
                wakeSource = "mute_toggle",
                audioEngine = audioEngine
            )
        }
        audioEngine.setMuted(next)
        _liveState.update { it.copy(isMuted = next) }
        if (current.isActive) {
            val statusLabel = when {
                next -> "Live Voice muted"
                current.cameraVisionActive -> "Live Camera Vision active"
                else -> "Listening live..."
            }
            JarvisLiveForegroundService.start(
                context = appContext,
                statusText = statusLabel,
                withCamera = current.cameraVisionActive,
                withScreenProjection = current.screenVisionActive
            )
        }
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
        if (_liveState.value.isConnected) {
            liveClient.sendVisionJpegFrame(base64Jpeg)
        }
        val isActiveCamera = _liveState.value.cameraVisionActive ||
            com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.active
        if (!isActiveCamera || base64Jpeg.isBlank()) return
        viewModelScope.launch(Dispatchers.Default) {
            val lumaMean = runCatching {
                val rawBytes = android.util.Base64.decode(base64Jpeg, android.util.Base64.DEFAULT)
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 16 }
                val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                    ?: return@runCatching 0.5f
                try {
                    val w = bmp.width.coerceAtLeast(1)
                    val h = bmp.height.coerceAtLeast(1)
                    var sum = 0.0
                    var count = 0
                    val stepX = (w / 12).coerceAtLeast(1)
                    val stepY = (h / 12).coerceAtLeast(1)
                    var y = 0
                    while (y < h) {
                        var x = 0
                        while (x < w) {
                            val px = bmp.getPixel(x, y)
                            val r = (px shr 16) and 0xFF
                            val g = (px shr 8) and 0xFF
                            val b = px and 0xFF
                            sum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                            count++
                            x += stepX
                        }
                        y += stepY
                    }
                    if (count > 0) (sum / count).toFloat().coerceIn(0f, 1f) else 0.5f
                } finally {
                    bmp.recycle()
                }
            }.getOrDefault(0.5f)

            com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine.processCameraFrame(
                context = appContext,
                sample = com.jarvis.assistant.hyperawareness.CameraFrameSample(
                    lumaMean0To1 = lumaMean,
                    nowMs = System.currentTimeMillis()
                ),
                isLiveCameraOrCoPresenceActive = _liveState.value.cameraVisionActive ||
                    com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.active,
                audioEngine = audioEngine,
                liveClient = liveClient
            )
        }
    }

    fun captureSnapshotToChat() {
        cameraVisionController.captureSnapshotBase64 { b64 ->
            if (!b64.isNullOrBlank()) {
                if (_liveState.value.isConnected) {
                    liveClient.sendVisionJpegFrame(b64)
                    liveClient.sendUserTextTurn("Please inspect the photo I just captured and tell me what you see.")
                    showToast("Photo sent to active Jovin Live session.")
                } else {
                    attachImageBase64(b64)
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
        _pendingAttachment.value = null
    }

    fun attachImageBase64(b64: String) {
        val clean = b64.trim()
        if (clean.isNotEmpty()) {
            _pendingImageBase64.value = clean
            val approxSize = ((clean.length.toLong() * 3L) / 4L).coerceAtLeast(1L)
            _pendingAttachment.value = com.jarvis.assistant.data.PendingChatAttachment(
                kind = "image",
                mimeType = "image/jpeg",
                base64Data = clean,
                fileName = "photo.jpg",
                sizeBytes = approxSize
            )
        }
    }

    fun attachPendingAttachment(attachment: com.jarvis.assistant.data.PendingChatAttachment) {
        _pendingAttachment.value = attachment
        _pendingImageBase64.value = if (!attachment.isVideo) attachment.base64Data else null
    }

    fun startScreenVision(resultCode: Int, resultData: Intent) {
        screenVisionController.startWithProjectionResult(resultCode, resultData)
    }

    fun stopScreenVision() {
        screenVisionController.stop()
        _liveState.update { it.copy(screenVisionActive = false) }
    }

    // ── Streaming Chat ──────────────────────────────────────────────────────

    fun dismissChatError() {
        _chatErrorState.value = null
    }

    fun retryLastChatError() {
        if (_isChatStreaming.value) return
        val err = _chatErrorState.value ?: return
        if (err.httpStatus == 429) {
            com.jarvis.assistant.voice.GeminiModelResolver.clearTransientChatCooldownsForManualRetry()
        }
        _chatErrorState.value = null
        sendChatMessageInternal(err.failedPrompt, reuseExistingTrailingUserMsg = true)
    }

    private fun formatUserFriendlyChatError(result: com.jarvis.assistant.voice.ChatStreamResult): String {
        return com.jarvis.assistant.data.JarvisWhiteLabelFormatter.sanitizeUserFacingError(
            rawError = result.error,
            httpStatus = result.httpStatus
        )
    }

    fun sendChatMessage(rawPrompt: String) {
        sendChatMessageInternal(rawPrompt, reuseExistingTrailingUserMsg = false)
    }

    private fun sendChatMessageInternal(
        rawPrompt: String,
        reuseExistingTrailingUserMsg: Boolean
    ) {
        val prompt = rawPrompt.trim()
        val attachedObj = _pendingAttachment.value
        val attachedB64 = attachedObj?.base64Data?.takeIf { !attachedObj.isVideo } ?: _pendingImageBase64.value
        val hasAnyMedia = attachedObj != null || !attachedB64.isNullOrBlank()
        if ((prompt.isEmpty() && !hasAnyMedia) || _isChatStreaming.value) return
        val effectivePrompt = prompt.ifBlank {
            if (attachedObj?.isVideo == true) "Analyze this attached video." else "Analyze this attached image."
        }
        if (effectivePrompt.isNotBlank()) {
            handleV65ConversationalIntentAsync(effectivePrompt)
            if (settings.value.memoryEnabled) {
                launchTurn1MemoryExtraction(userText = effectivePrompt, sourceLabel = "turn1_chat")
            }
        }
        val currentSettings = settings.value
        _pendingImageBase64.value = null
        _pendingAttachment.value = null
        _chatErrorState.value = null
        _streamingAssistantDraft.value = ""
        _isChatStreaming.value = true

        val userMsgId = "u_${UUID.randomUUID().toString().take(8)}"
        val nowMs = System.currentTimeMillis()
        val generation = activeChatGeneration.incrementAndGet()

        chatClient.cancelActiveStream()
        activeChatJob?.cancel()
        activeChatJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val existingSessionId = _activeSessionId.value?.takeIf { sid ->
                    sid != _pendingUndoDelete.value?.session?.id && vault.getSessionById(sid) != null
                }
                val isFirstTurnInSession = existingSessionId == null
                val targetSessionId = existingSessionId ?: vault.createSession(
                    title = SessionTitleGenerator.buildLocalFallbackTitle(
                        rawText = effectivePrompt,
                        mode = ChatSessionMode.CHAT,
                        hasImage = hasAnyMedia
                    ),
                    mode = ChatSessionMode.CHAT,
                    isTitleCustom = false,
                    createdAtMs = nowMs
                ).id

                if (activeChatGeneration.get() == generation) {
                    _activeSessionId.value = targetSessionId
                }

                val existingMessagesBeforeSend = if (reuseExistingTrailingUserMsg && existingSessionId != null) {
                    vault.queryMessagesForSession(targetSessionId)
                } else {
                    emptyList()
                }
                val canReuseLastUserMsg = reuseExistingTrailingUserMsg &&
                    !hasAnyMedia &&
                    existingMessagesBeforeSend.lastOrNull()?.let {
                        it.role == "user" && it.text.trim() == effectivePrompt
                    } == true

                if (!canReuseLastUserMsg) {
                    val (savedMediaUri, savedThumbUri) = if (attachedObj != null) {
                        vault.savePendingAttachmentFiles(targetSessionId, userMsgId, attachedObj)
                    } else {
                        val imgPath = attachedB64?.takeIf { it.isNotBlank() }?.let { b64 ->
                            vault.saveAttachmentMediaFile(targetSessionId, userMsgId, b64)
                        }
                        imgPath to null
                    }
                    val attachmentMetaJson = if (attachedObj != null) {
                        org.json.JSONObject().apply {
                            put("attachmentKind", attachedObj.kind)
                            put("attachmentMimeType", attachedObj.mimeType)
                            put("durationSec", attachedObj.durationSec)
                            put("sizeBytes", attachedObj.sizeBytes)
                            if (!savedThumbUri.isNullOrBlank()) put("thumbnailPath", savedThumbUri)
                        }.toString()
                    } else {
                        null
                    }
                    val userMsg = ChatMessageItem(
                        id = userMsgId,
                        role = "user",
                        text = effectivePrompt,
                        timestampMs = nowMs,
                        attachmentBase64 = attachedB64,
                        sessionId = targetSessionId,
                        mediaUri = savedMediaUri,
                        metadataJson = attachmentMetaJson
                    )
                    vault.insertMessageAndTouchSession(
                        sessionId = targetSessionId,
                        item = userMsg,
                        fallbackMode = ChatSessionMode.CHAT
                    )
                }

                val sessionMessagesBeforeReply = vault.queryMessagesForSession(targetSessionId)
                if (activeChatGeneration.get() == generation && _activeSessionId.value == targetSessionId) {
                    _activeSessionMessages.value = sessionMessagesBeforeReply
                    _isChatStreaming.value = true
                    _streamingAssistantDraft.value = ""
                }

                val autoCfg = autoReplyConfig.value
                val pc = companionStatus.value
                val chatBriefingPayload = AutoReplyBriefingCoordinator.prepareBriefingInjection(
                    context = appContext,
                    language = currentSettings.language,
                    addressedUser = autoCfg.formattedUserTitle
                )
                latestChatBriefingIds.set(chatBriefingPayload?.itemIds.orEmpty())

                // Fast-path V5.6 Direct PC Automation, PC YouTube & Tier-B Confirmation routing in Chat.
                // Runs EVEN when PC tunnel is offline so PC commands fail fast (<1s) as PC_OFFLINE
                // without wasting Chat REST quota or showing HTTP 429 Retry banners.
                if (!hasAnyMedia) {
                    val pcConnected = zeroTouchTunnelSnapshot.value.isConnected && zeroTouchPcTunnel.isConnectedNow()
                    val pcYtCmd = com.jarvis.assistant.youtube.YouTubeSmartResolver.parsePcYouTubeCommand(effectivePrompt)
                    val isDirectPcCmd = PcAutomationOrchestrator.looksLikeDirectPcCommand(effectivePrompt)
                    val directPcReply: String? = when {
                        ThreeTierPcSafetyGuard.currentPendingConfirmation() != null &&
                            ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken(effectivePrompt) != null -> {
                            if (!pcConnected) {
                                zeroTouchPcTunnel.triggerZeroTouchReconnect("chat_tier_b_offline")
                                "PC abhi offline hai — connect hote hi ye confirm action chal payega."
                            } else {
                                val out = PcAutomationOrchestrator.confirmPendingTierBByVoice(
                                    context = appContext,
                                    utterance = effectivePrompt
                                )
                                out?.summary?.ifBlank {
                                    if (out.ok) "Done — executed on your PC." else "Could not complete that PC action."
                                }
                            }
                        }
                        pcYtCmd != null -> {
                            val ytRes = com.jarvis.assistant.youtube.YouTubeSmartController.routePcYouTubeCommand(
                                context = appContext,
                                cmd = pcYtCmd,
                                tunnelOverride = zeroTouchPcTunnel
                            )
                            ytRes.optString("message").ifBlank {
                                if (ytRes.optBoolean("ok", false)) "PC par YouTube command chala diya hai."
                                else "PC abhi offline hai ya command fail ho gaya."
                            }.removePrefix(com.jarvis.assistant.automation.GroundedToolResult.HARD_FACT_GUARD_TAG).trim()
                        }
                        isDirectPcCmd && !pcConnected -> {
                            zeroTouchPcTunnel.triggerZeroTouchReconnect("chat_direct_pc_offline")
                            "PC abhi offline ya disconnected hai — auto-reconnect try kar raha hoon. PC on karke phir bolo."
                        }
                        isDirectPcCmd -> {
                            val directPcOutcome = PcAutomationOrchestrator.executeGoal(
                                context = appContext,
                                goalText = effectivePrompt,
                                ownerId = "jarvis_chat_direct"
                            )
                            directPcOutcome.summary.ifBlank {
                                if (directPcOutcome.ok) "Done — executed on your PC." else "Could not complete that PC action."
                            }
                        }
                        else -> null
                    }
                    if (directPcReply != null) {
                        val assistantMsg = ChatMessageItem(
                            id = "a_${UUID.randomUUID().toString().take(8)}",
                            role = "assistant",
                            text = directPcReply,
                            timestampMs = System.currentTimeMillis(),
                            sessionId = targetSessionId
                        )
                        vault.insertMessageAndTouchSession(
                            sessionId = targetSessionId,
                            item = assistantMsg,
                            fallbackMode = ChatSessionMode.CHAT
                        )
                        if (activeChatGeneration.get() == generation && _activeSessionId.value == targetSessionId) {
                            _activeSessionMessages.value = vault.queryMessagesForSession(targetSessionId)
                        }
                        return@launch
                    }
                }

                // Zero-API Deterministic Local Fast-Path Router (never burns Chat REST quota on YouTube/app/device commands)
                if (!hasAnyMedia) {
                    val fastMatch = com.jarvis.assistant.automation.LocalImperativeFastPathRouter.parse(effectivePrompt)
                    if (fastMatch != null) {
                        val fastReply = if (!com.jarvis.assistant.automation.LocalImperativeFastPathRouter.shouldAllowDispatch(fastMatch.normalizedSignature)) {
                            "Ye action abhi chala diya gaya tha — duplicate launch skip kiya hai."
                        } else {
                            val res = executeLocalFastPathMatch(fastMatch)
                            val baseMsg = res.optString("message").ifBlank {
                                if (res.optBoolean("ok", false)) "Done." else "Ye action abhi verify nahi ho paya."
                            }.replace(com.jarvis.assistant.automation.GroundedToolResult.HARD_FACT_GUARD_TAG, "").trim()
                            if (fastMatch.hasRemainingHeavyTask) {
                                val quotaNote = if (com.jarvis.assistant.voice.GeminiModelResolver.isChatQuotaBlockedNow()) {
                                    "API quota limit ki wajah se abhi skip hai — quota reset hone ya nayi key dalne par try kijiye."
                                } else {
                                    "Alag message mein bhejiye to main turant handle karunga."
                                }
                                "$baseMsg\n\nSecond step (\"${fastMatch.remainingHeavyTask}\"): $quotaNote"
                            } else {
                                baseMsg
                            }
                        }
                        val assistantMsg = ChatMessageItem(
                            id = "a_${UUID.randomUUID().toString().take(8)}",
                            role = "assistant",
                            text = fastReply,
                            timestampMs = System.currentTimeMillis(),
                            sessionId = targetSessionId
                        )
                        vault.insertMessageAndTouchSession(
                            sessionId = targetSessionId,
                            item = assistantMsg,
                            fallbackMode = ChatSessionMode.CHAT
                        )
                        if (activeChatGeneration.get() == generation && _activeSessionId.value == targetSessionId) {
                            _activeSessionMessages.value = vault.queryMessagesForSession(targetSessionId)
                        }
                        return@launch
                    }
                }

                val selfSnapshot = JarvisSelfAwareness.buildPromptSnapshot(
                    appContext = appContext,
                    settingsStore = settingsStore,
                    vault = vault,
                    deviceController = deviceController,
                    isLiveActive = _liveState.value.isActive,
                    cameraVisionActive = _liveState.value.cameraVisionActive,
                    screenVisionActive = _liveState.value.screenVisionActive
                )
                // Direct-Intent Bypass: submitting a Chat prompt immediately suppresses any pending opening
                greetingSegmentGuard.markDirectIntentBypass()

                val unifiedLiveContext = runCatching {
                    JarvisContextEngine.getInstance(appContext).buildCompactPromptBlock(
                        queryHint = effectivePrompt,
                        includeMemories = currentSettings.memoryEnabled,
                        maxMemories = 4,
                        maxGuides = 3
                    )
                }.getOrDefault("")
                val chatBondState = runCatching {
                    autonomousDb.getCompanionBondState().also { _bondState.value = it }
                }.getOrDefault(CompanionBondStateRecord())
                val v5NowMs = System.currentTimeMillis()
                val v5Manifest = runCatching {
                    com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.loadOrInitialize(appContext, nowMs = v5NowMs)
                }.getOrDefault(com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.currentManifest)
                val v5ProjectDetect = com.jarvis.assistant.hyperawareness.SelfProjectDetector.detect(
                    effectivePrompt,
                    v5Manifest.companionName
                )
                val v5MetaSlot = if (v5ProjectDetect.triggered || v5Manifest.hasRecentRenameBridgeAt(v5NowMs)) {
                    runCatching {
                        com.jarvis.assistant.hyperawareness.SelfProjectDetector.buildMetaEvolutionSlotLine(
                            autonomousDb,
                            v5Manifest,
                            v5ProjectDetect,
                            v5NowMs
                        )
                    }.getOrDefault("")
                } else {
                    ""
                }
                val chatAcousticSnap = com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.currentSnapshot
                val v5Acoustic = chatAcousticSnap.mood
                val chatImprints = runCatching { autonomousDb.getAllEmotionalImprints(limit = 4) }.getOrDefault(emptyList())
                val chatArcs = runCatching { autonomousDb.getActiveStoryArcs(nowMs = v5NowMs, limit = 4) }.getOrDefault(emptyList())
                val chatSubtext = com.jarvis.assistant.hyperawareness.SubtextContradictionEngine.evaluate(
                    userText = effectivePrompt,
                    acousticSnapshot = chatAcousticSnap,
                    emotionalImprints = chatImprints,
                    activeStoryArcs = chatArcs,
                    nowMs = v5NowMs
                )
                val chatUpdatedAff = runCatching {
                    autonomousDb.getAffectiveState().also { _affectiveState.value = it }
                }.getOrDefault(affectiveState.value)
                val v5EmpathyState = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.evaluate(
                    userText = effectivePrompt,
                    dominantDrive = chatUpdatedAff.dominantDrive,
                    subtext = chatSubtext,
                    acousticMood = v5Acoustic,
                    nowMs = v5NowMs
                )
                runCatching {
                    val styleKey = if (v5EmpathyState.antiFixItMode || chatSubtext.contradictionDetected) "warmth" else "conciseness"
                    com.jarvis.assistant.hyperawareness.AntiFatigueCalibrator.recordEngagementSignal(
                        context = appContext,
                        styleKey = styleKey,
                        positiveEngagement = effectivePrompt.length >= 12 && !chatBondState.isActualStressOverrideActiveAt(v5NowMs),
                        nowMs = v5NowMs
                    )
                }
                val v5OpinionEval = runCatching {
                    com.jarvis.assistant.hyperawareness.IndependentMindEngine.evaluateOpinionGate(
                        context = appContext,
                        userText = effectivePrompt,
                        dominantDrive = chatUpdatedAff.dominantDrive,
                        antiFixItMode = v5EmpathyState.antiFixItMode,
                        acousticMood = v5Acoustic
                    )
                }.getOrNull()
                val v5Pushback = runCatching {
                    com.jarvis.assistant.hyperawareness.LoyalPushbackEngine.evaluate(
                        context = appContext,
                        userText = effectivePrompt,
                        antiFixItMode = v5EmpathyState.antiFixItMode
                    )
                }.getOrNull()
                val prevTopic = lastUserChatTopicForParking
                if (prevTopic.isNotBlank()) {
                    runCatching {
                        com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.maybeParkPreviousThread(
                            context = appContext,
                            previousTopicText = prevTopic,
                            currentUserText = effectivePrompt,
                            nowMs = v5NowMs
                        )
                    }
                }
                lastUserChatTopicForParking = effectivePrompt.take(180)
                val v5ActiveParked = runCatching {
                    com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.getTopActiveParkedThread(appContext, v5NowMs)
                }.getOrNull()
                runCatching {
                    val moodOutcome = com.jarvis.assistant.hyperawareness.MoodContagionEngine.observeTurnAndAlignIfSustained(
                        context = appContext,
                        userText = effectivePrompt,
                        acousticMood = v5Acoustic,
                        nowMs = v5NowMs
                    )
                    if (moodOutcome.aligned) {
                        _affectiveState.value = autonomousDb.getAffectiveState()
                    }
                }
                val v5AmbientAnchor = runCatching {
                    com.jarvis.assistant.hyperawareness.AmbientWorldAnchorEngine.getCurrentAnchor(
                        context = appContext,
                        nowMs = v5NowMs,
                        allowNetworkRefresh = false
                    ).promptLine
                }.getOrDefault("")
                val v5PatternLine = ""
                val chatStage = chatBondState.effectiveStageAt(v5NowMs, autoCfg.socialReceptivityScore)
                val v5VocalDecision = runCatching {
                    com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector.selectMicroExpression(
                        userText = effectivePrompt,
                        affectiveState = chatUpdatedAff,
                        acousticMood = v5Acoustic,
                        dominantDrive = chatUpdatedAff.dominantDrive,
                        bondStageNumber = chatStage.stageNumber,
                        antiFixItMode = v5EmpathyState.antiFixItMode,
                        subtextContradictionDetected = chatSubtext.contradictionDetected,
                        isBackgroundEphemeralAudio = false,
                        nowMillis = v5NowMs
                    )
                }.getOrNull()
                val chatShieldNow = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(v5NowMs)
                val chatStressScore = maxOf(
                    com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.inferAcousticStress(
                        com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.currentSnapshot
                    ),
                    if (v5EmpathyState.antiFixItMode || chatSubtext.contradictionDetected) 0.72f else 0.0f
                )
                val chatPsyche = com.jarvis.assistant.hyperawareness.RealTimePsychePulse.reconcileLazyElapsed(v5NowMs)
                val chatArc = com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.planBaselineTurnArc(
                    userText = effectivePrompt,
                    affectiveState = chatUpdatedAff,
                    psycheState = chatPsyche,
                    acousticMood = v5Acoustic,
                    acousticStress = chatStressScore,
                    dominantDrive = chatUpdatedAff.dominantDrive,
                    wingmanShieldActive = chatShieldNow
                )
                val chatMatrix = com.jarvis.assistant.hyperawareness.MicroMacroAffectMatrix.evaluate(
                    arcPlan = chatArc,
                    affectiveState = chatUpdatedAff,
                    bondState = chatBondState,
                    subtextDetected = chatSubtext.contradictionDetected,
                    acousticStress = chatStressScore,
                    wingmanShieldActive = chatShieldNow
                )
                val chatProsody = com.jarvis.assistant.hyperawareness.ProsodySculptor.sculpt(
                    arcPlan = chatArc,
                    matrixDecision = chatMatrix,
                    affectiveState = chatUpdatedAff,
                    acousticStress = maxOf(chatStressScore, if (chatArc.sadnessEmpathyLock) 0.85f else 0.0f),
                    wingmanShieldActive = chatShieldNow,
                    bondStageNumber = chatStage.stageNumber
                )
                com.jarvis.assistant.hyperawareness.RealTimePsychePulse.onTurnAffectiveUpdate(
                    affectiveState = chatUpdatedAff,
                    sadnessLockActive = chatArc.sadnessEmpathyLock,
                    targetValenceNorm = chatArc.beats.firstOrNull()?.valence,
                    targetArousalNorm = chatArc.beats.firstOrNull()?.arousal,
                    targetDominanceNorm = chatArc.beats.firstOrNull()?.dominance,
                    nowMs = v5NowMs
                )
                val safeLegacyVocalCue = if (chatShieldNow) "" else v5VocalDecision?.voiceOnlyCue.orEmpty()
                val v5VocalCue = listOf(safeLegacyVocalCue, chatProsody.promptLine)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .take(180)

                val v6LangResolution = com.jarvis.assistant.hyperawareness.LanguageSoulEngine.resolveForTurn(
                    userText = effectivePrompt,
                    configuredMode = currentSettings.languageMode,
                    currentRegister = currentSettings.language
                )
                val v6ActiveRegister = v6LangResolution.activeRegister
                val chatAbsenceAssessment = runCatching {
                    com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine.assessReturn(
                        context = appContext,
                        nowMillis = v5NowMs,
                        language = v6ActiveRegister,
                        wingmanShieldActive = chatShieldNow,
                        consumeInnerWorld = true
                    )
                }.getOrNull()
                com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine.recordUserInteractionTimestamp(appContext, v5NowMs)
                val chatCareResult = runCatching {
                    com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine.recordScreenActivityAndEvaluateCare(
                        context = appContext,
                        isScreenOrPcActive = true,
                        nowMillis = v5NowMs,
                        wingmanShieldActive = chatShieldNow,
                        sadnessLockActive = chatArc.sadnessEmpathyLock,
                        language = v6ActiveRegister
                    )
                }.getOrNull()
                val chatWave4Cue = com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine
                    .buildWave4ContextCandidates(
                        absenceAssessment = chatAbsenceAssessment?.takeIf { it.shouldTriggerGreeting },
                        careResult = chatCareResult,
                        nowMillis = v5NowMs
                    )
                    .joinToString(" | ") { it.text }
                    .let { com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer.sanitize(it) }
                val chatVocalAndWave4Cue = listOf(v5VocalCue, chatWave4Cue)
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                    .take(240)
                val topChatMemHint = if (currentSettings.memoryEnabled) {
                    com.jarvis.assistant.data.MemoryRecallEngine.recallTopK(
                        allMemories = memories.value,
                        query = effectivePrompt,
                        maxResults = 1
                    ).firstOrNull()?.fact.orEmpty()
                } else {
                    ""
                }
                val chatWave5Arb = runCatching {
                    com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator.arbitrateCasualTurn(
                        context = appContext,
                        userText = effectivePrompt,
                        recalledMemorySnippet = topChatMemHint,
                        language = v6ActiveRegister,
                        acousticStress = chatStressScore,
                        hurtScore = chatUpdatedAff.hurtScore,
                        sadnessLockActive = chatArc.sadnessEmpathyLock,
                        dominantDrive = chatUpdatedAff.dominantDrive,
                        antiFixItMode = v5EmpathyState.antiFixItMode,
                        wingmanShieldActive = chatShieldNow,
                        nowMs = v5NowMs
                    )
                }.getOrNull()
                val chatWave5Cue = chatWave5Arb?.let { arb ->
                    if (arb.selectedQuirkSlot != "NONE") {
                        com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer.sanitize(arb.directive)
                    } else {
                        ""
                    }
                }.orEmpty()
                if (v6LangResolution.switchedExplicitly) {
                    val targetMode = if (currentSettings.languageMode.isStrictLock) {
                        com.jarvis.assistant.data.LanguageMode.fromLegacyLanguage(v6ActiveRegister)
                    } else {
                        currentSettings.languageMode
                    }
                    settingsStore.update {
                        it.copy(language = v6ActiveRegister, languageMode = targetMode)
                    }
                }
                val activeThinkMode = _thinkDeeperMode.value

                val systemPrompt = AssistantPersonality.buildSystemInstruction(
                    language = v6ActiveRegister,
                    userName = autoCfg.userName,
                    userHonorific = autoCfg.userHonorific,
                    assistantName = v5Manifest.companionName.ifBlank { autoCfg.assistantName },
                    memories = if (currentSettings.memoryEnabled) memories.value else emptyList(),
                    guides = navigationGuides.value,
                    isLiveVoice = false,
                    pcCompanionConnected = pc.connected,
                    pcTools = pc.tools,
                    recallQuery = effectivePrompt,
                    selfAwarenessSnapshot = selfSnapshot,
                    autoReplyBriefingBlock = chatBriefingPayload?.systemContextBlock.orEmpty(),
                    webSearchEnabled = currentSettings.webSearchEnabled,
                    unifiedContextBlock = unifiedLiveContext,
                    bondState = chatBondState,
                    sessionEntryMode = SessionEntryMode.NATURAL_RESUME,
                    recentUnifiedDialogueBlock = UnifiedConversationMemory.formatRecentUnifiedDialogueBlock(),
                    identityManifest = v5Manifest,
                    metaEvolutionLine = v5MetaSlot,
                    topOpinionLine = v5OpinionEval?.promptLine.orEmpty(),
                    opinionGateOpen = v5OpinionEval?.gateOpen == true,
                    parkedThreadLine = v5ActiveParked?.topicSummary.orEmpty(),
                    ambientWorldAnchorLine = v5AmbientAnchor,
                    patternOrChapterLine = v5PatternLine,
                    loyalPushbackHint = v5Pushback?.promptHint.orEmpty(),
                    vocalDeliveryCue = chatVocalAndWave4Cue,
                    layer6DirectiveLine = chatWave5Cue,
                    retrievedChapterLines = emptyList(),
                    enforceCompactTokenBudget = true
                )
                val declarations = AssistantPersonality.buildFunctionDeclarations(
                    hardwareToolsEnabled = currentSettings.hardwareToolsEnabled,
                    memoryEnabled = currentSettings.memoryEnabled,
                    pcTools = if (pc.connected) pc.tools else emptyList(),
                    webSearchEnabled = currentSettings.webSearchEnabled,
                    includeWebSearchDeclarationAlways = false,
                    queryHint = effectivePrompt,
                    isLiveVoice = false,
                    compactRouting = true,
                    sessionRouterKey = targetSessionId
                )
                val toolLogs = mutableListOf<ToolLogEntry>()
                pendingPcScreenshotForChat.set(null)

                // Record user dialogue & diagnostics snapshot non-fatally before streaming
                UnifiedConversationMemory.recordTurn(
                    surface = UnifiedDialogueSurface.TEXT_CHAT,
                    role = UnifiedDialogueRole.USER,
                    rawText = effectivePrompt,
                    contextForBondEvolution = appContext
                )
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.updateLastTurn { cur ->
                    cur.copy(
                        timestampMs = v5NowMs,
                        surface = "TEXT_CHAT",
                        bondScore = chatBondState.bondScore,
                        bondStageNumber = chatStage.stageNumber,
                        valence = chatUpdatedAff.valence,
                        arousal = chatUpdatedAff.arousal,
                        attachment = chatUpdatedAff.attachment,
                        hurtScore = chatUpdatedAff.hurtScore,
                        socialReceptivity = autoCfg.socialReceptivityScore,
                        dominantDrive = chatUpdatedAff.dominantDrive.wireValue,
                        bioClockPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(v5NowMs).wireValue,
                        vocalExpressionWire = v5VocalDecision?.expression?.wireValue ?: "SUBTLE_PROSODY",
                        vocalCueSummary = v5VocalCue,
                        continuousProsodyActive = v5VocalDecision?.expression == null && v5VocalCue.isNotBlank(),
                        subtextFlag = chatSubtext.flagWire,
                        antiFixItActive = v5EmpathyState.antiFixItMode,
                        wingmanShieldActive = chatShieldNow,
                        visualCoPresenceActive = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.active ||
                            _liveState.value.screenVisionActive ||
                            _liveState.value.cameraVisionActive ||
                            com.jarvis.assistant.JarvisScreenShareService.isRunning(),
                        soulPromptTokens = UnifiedJarvisSoulProvider.lastComposedV5TotalTokens,
                        sadnessEmpathyLockActive = chatArc.sadnessEmpathyLock,
                        witGain = chatProsody.witGain,
                        stillnessGear = chatMatrix.stillnessGear.wireValue
                    )
                }

                // Hydrate strictly from the active session's recent history (max 24 turns) + global Memory Bank
                val priorSessionHistory = sessionMessagesBeforeReply
                    .dropLast(1)
                    .takeLast(24)

                val oneShotPivot = com.jarvis.assistant.automation.TaskEpochCoordinator.consumeOneShotPivotContextNote()
                val chatUserPrompt = if (oneShotPivot != null) {
                    "$oneShotPivot\n$effectivePrompt"
                } else {
                    effectivePrompt
                }

                val result = chatClient.streamChat(
                    apiKey = currentSettings.geminiApiKey,
                    systemInstruction = systemPrompt,
                    history = priorSessionHistory,
                    userPrompt = chatUserPrompt,
                    attachmentBase64Jpeg = attachedB64,
                    functionDeclarations = declarations,
                    webSearchEnabled = currentSettings.webSearchEnabled,
                    onTokenDelta = { fullSoFar ->
                        if (activeChatGeneration.get() == generation && _activeSessionId.value == targetSessionId) {
                            _streamingAssistantDraft.value = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                                .scrubStreamingUiDraft(PlayfulTtsModulator.stripAllTagsForDisplay(fullSoFar))
                        }
                    },
                    onToolExecuted = { entry ->
                        toolLogs.add(entry)
                    },
                    executeTool = { name, args ->
                        toolExecutor.execute(name, args)
                    },
                    consumeToolScreenshotBase64 = {
                        pendingPcScreenshotForChat.getAndSet(null)
                    },
                    activeLanguage = v6ActiveRegister,
                    attachment = attachedObj,
                    thinkDeeperEnabled = activeThinkMode != ThinkDeeperMode.OFF
                )
                if (activeThinkMode == ThinkDeeperMode.ONE_TURN) {
                    _thinkDeeperMode.value = ThinkDeeperMode.OFF
                }

                val hasEmptyError = result.error != null && result.finalText.isBlank()
                if (hasEmptyError) {
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        component = "Chat",
                        message = "Model=${result.modelUsed.ifBlank { "none" }} HTTP=${result.httpStatus}: ${result.error}"
                    )
                    if (activeChatGeneration.get() == generation) {
                        _chatErrorState.value = ChatErrorBannerState(
                            message = formatUserFriendlyChatError(result),
                            failedPrompt = effectivePrompt,
                            httpStatus = result.httpStatus,
                            modelId = result.modelUsed,
                            retryable = true
                        )
                    }
                    return@launch
                }

                val rawReplyText = result.finalText.ifBlank { "Done." }
                if (DirectedSpeechGate.detectCalmSupportiveStateShift(rawReplyText)) {
                    com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.activateCalmSanctuaryForStress(true)
                }
                val strippedBase = PlayfulTtsModulator.stripAllTagsForDisplay(rawReplyText).ifBlank { rawReplyText }
                val creatorGuarded = com.jarvis.assistant.hyperawareness.CreatorAttributionGuard.guardOutgoingReply(
                    userText = effectivePrompt,
                    candidateReply = strippedBase,
                    companionName = v5Manifest.companionName.takeUnless { it.equals("JARVIS", ignoreCase = true) } ?: "Jovin",
                    creatorName = "Rupam Khan"
                )
                val greetingGuarded = if (result.error == null) {
                    com.jarvis.assistant.hyperawareness.ZeroGreetingEngine.guardAndRecordOutgoingReply(
                        context = appContext,
                        candidateReply = creatorGuarded.finalText
                    )
                } else {
                    com.jarvis.assistant.hyperawareness.OpeningGuardResult(false, creatorGuarded.finalText, "error_reply")
                }
                val replyText = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                    .scrubStageTagsFromUiText(greetingGuarded.finalText)
                    .ifBlank { greetingGuarded.finalText }

                val assistantMsg = ChatMessageItem(
                    id = "a_${UUID.randomUUID().toString().take(8)}",
                    role = "assistant",
                    text = replyText,
                    timestampMs = System.currentTimeMillis(),
                    toolLogs = toolLogs,
                    groundingSources = result.groundingSources,
                    webSearchQueries = result.webSearchQueries,
                    sessionId = targetSessionId
                )
                // Persist assistant reply only if the session still exists (wasn't deleted while streaming)
                if (vault.getSessionById(targetSessionId) != null && _pendingUndoDelete.value?.session?.id != targetSessionId) {
                    vault.insertMessageAndTouchSession(
                        sessionId = targetSessionId,
                        item = assistantMsg,
                        fallbackMode = ChatSessionMode.CHAT
                    )
                }

                if (activeChatGeneration.get() == generation && _activeSessionId.value == targetSessionId) {
                    _activeSessionMessages.value = vault.queryMessagesForSession(targetSessionId)
                    _streamingAssistantDraft.value = ""
                    _isChatStreaming.value = false
                    if (result.error != null) {
                        _chatErrorState.value = ChatErrorBannerState(
                            message = formatUserFriendlyChatError(result),
                            failedPrompt = effectivePrompt,
                            httpStatus = result.httpStatus,
                            modelId = result.modelUsed,
                            retryable = true
                        )
                    }
                }

                // Non-blocking async post-turn memory, diagnostics & auto-title work (never stalls UI)
                if (result.error == null && replyText.isNotBlank()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            UnifiedConversationMemory.recordTurn(
                                surface = UnifiedDialogueSurface.TEXT_CHAT,
                                role = UnifiedDialogueRole.JARVIS,
                                rawText = replyText
                            )
                            com.jarvis.assistant.hyperawareness.AntiRepetitionLedger.observeAssistantTurn(
                                assistantText = replyText,
                                vocalCue = v5VocalDecision?.expression?.wireValue.orEmpty(),
                                language = v6ActiveRegister,
                                context = appContext
                            )
                        }
                        if (v5ActiveParked != null) {
                            runCatching {
                                com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.markThreadResumed(
                                    appContext,
                                    v5ActiveParked.id
                                )
                            }
                        }
                        runCatching {
                            com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.onReassuringReplyCompleted(
                                context = appContext,
                                isP1ToP3OrCallActive = !JarvisGlobalArbitrator.isClearForCompanion().first
                            )
                        }
                        if (result.finalText.isNotBlank() && chatBriefingPayload != null && chatBriefingPayload.itemIds.isNotEmpty()) {
                            runCatching {
                                AutoReplyBriefingCoordinator.markBatchBriefedByVoiceOrChat(
                                    appContext,
                                    chatBriefingPayload.itemIds
                                )
                                latestChatBriefingIds.set(emptyList())
                            }
                        }
                        runCatching {
                            val timelineRepo = com.jarvis.assistant.memory.UnifiedTimelineRepository.getInstance(appContext)
                            timelineRepo.appendEvent(
                                com.jarvis.assistant.memory.TimelineEventRecord(
                                    surface = "CHAT",
                                    role = "user",
                                    content = effectivePrompt,
                                    languageRegister = v6ActiveRegister.name
                                )
                            )
                            timelineRepo.appendEvent(
                                com.jarvis.assistant.memory.TimelineEventRecord(
                                    surface = "CHAT",
                                    role = "assistant",
                                    content = replyText,
                                    languageRegister = v6ActiveRegister.name
                                )
                            )
                        }.onFailure { err ->
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                component = "ChatTimeline",
                                message = "Chat timeline append failed",
                                throwable = err
                            )
                        }
                        runCatching {
                            com.jarvis.assistant.hyperawareness.CuriosityEngine.evaluateTurn(
                                context = appContext,
                                userText = effectivePrompt,
                                register = v6ActiveRegister,
                                isCommandOrPcExecution = toolLogs.isNotEmpty(),
                                isQuietModeActive = false,
                                isWingmanShieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(v5NowMs),
                                nowMs = v5NowMs
                            )
                        }.onFailure { err ->
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                component = "ChatCuriosity",
                                message = "Chat curiosity evaluation failed",
                                throwable = err
                            )
                        }
                        runCatching {
                            com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
                                .evaluateAndRecordStanceEvolutionIfTriggered(
                                    context = appContext,
                                    userText = effectivePrompt,
                                    assistantReply = replyText,
                                    nowMs = System.currentTimeMillis()
                                )
                        }.onFailure { err ->
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                component = "ChatLivingVaultsEvo",
                                message = "Chat opinion evolution check failed",
                                throwable = err
                            )
                        }
                        if (zeroTouchPcTunnel.snapshot.value.isConnected) {
                            runCatching {
                                val soulPayload = com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
                                    .exportOneSoulSyncJson(appContext)
                                    .toString()
                                if (zeroTouchPcTunnel.sendOneSoulSync(soulPayload)) {
                                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveVaultSync()
                                }
                            }.onFailure { err ->
                                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                    component = "ChatVaultSync",
                                    message = "Chat One-Soul sync failed",
                                    throwable = err
                                )
                            }
                        }
                        refreshV5Diagnostics()
                    }
                }

                if (isFirstTurnInSession &&
                    result.error == null &&
                    currentSettings.hasGeminiApiKey &&
                    onlineConnectivityMonitor.checkCurrentlyOnline()
                ) {
                    launchAutoTitleRefinement(
                        sessionId = targetSessionId,
                        apiKey = currentSettings.geminiApiKey,
                        userPrompt = effectivePrompt,
                        assistantReply = replyText
                    )
                }

                val latestSettings = settings.value
                if (result.error == null &&
                    replyText.isNotBlank() &&
                    latestSettings.spokenRepliesEnabled &&
                    !_liveState.value.isActive &&
                    activeChatGeneration.get() == generation
                ) {
                    speakReply(rawReplyText)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "ChatViewModel",
                    message = "Chat turn failed cleanly without hanging",
                    throwable = t
                )
                if (activeChatGeneration.get() == generation) {
                    _chatErrorState.value = ChatErrorBannerState(
                        message = t.message?.take(180)?.ifBlank { null }
                            ?: "Couldn't complete that message. Tap Retry to try again.",
                        failedPrompt = effectivePrompt,
                        retryable = true
                    )
                }
            } finally {
                if (activeChatGeneration.get() == generation) {
                    _streamingAssistantDraft.value = ""
                    _isChatStreaming.value = false
                }
            }
        }
    }

    private fun launchAutoTitleRefinement(
        sessionId: String,
        apiKey: String,
        userPrompt: String,
        assistantReply: String
    ) {
        autoTitleJob?.cancel()
        autoTitleJob = viewModelScope.launch(Dispatchers.IO) {
            val refined = SessionTitleGenerator.refineTitleWithGemini(
                apiKey = apiKey,
                userMessage = userPrompt,
                assistantReply = assistantReply
            ) ?: return@launch
            if (_pendingUndoDelete.value?.session?.id == sessionId) return@launch
            vault.updateAutoTitleIfNotCustom(sessionId, refined)
        }
    }

    fun stopChatGeneration() {
        chatClient.cancelActiveStream()
        activeChatJob?.cancel()
        activeChatJob = null
        activeChatGeneration.incrementAndGet()
        stopAnySpokenReply()
        val draft = _streamingAssistantDraft.value.trim()
        val currentSid = _activeSessionId.value
        _streamingAssistantDraft.value = ""
        _isChatStreaming.value = false
        _chatErrorState.value = null
        if (draft.isNotEmpty() && currentSid != null) {
            viewModelScope.launch(Dispatchers.IO) {
                if (vault.getSessionById(currentSid) != null) {
                    vault.insertMessageAndTouchSession(
                        sessionId = currentSid,
                        item = ChatMessageItem(
                            id = "a_stop_${UUID.randomUUID().toString().take(8)}",
                            role = "assistant",
                            text = draft,
                            sessionId = currentSid
                        ),
                        fallbackMode = ChatSessionMode.CHAT
                    )
                    if (_activeSessionId.value == currentSid) {
                        _activeSessionMessages.value = vault.queryMessagesForSession(currentSid)
                    }
                }
            }
        }
    }

    // ── Multi-Session Chat History Actions ──────────────────────────────────

    /**
     * Resets Chat Studio to a clean New Chat state without inserting an empty ghost
     * session row into SQLite (lazy creation happens on the first message sent).
     */
    fun startNewChat(navigateToChat: Boolean = true) {
        chatClient.cancelActiveStream()
        activeChatJob?.cancel()
        activeChatJob = null
        autoTitleJob?.cancel()
        activeChatGeneration.incrementAndGet()
        stopAnySpokenReply()
        _isChatStreaming.value = false
        _streamingAssistantDraft.value = ""
        _chatErrorState.value = null
        _pendingImageBase64.value = null
        _pendingAttachment.value = null
        _activeSessionId.value?.let { prevSessionId ->
            AssistantPersonality.resetChatToolRouterSession(prevSessionId)
        }
        _activeSessionId.value = null
        _activeSessionMessages.value = emptyList()
        _activeSessionSegments.value = emptyList()
        if (navigateToChat) {
            _selectedTab.value = MainTab.CHAT
        }
    }

    /**
     * Switches Chat Studio to a saved historical session, cancelling any in-flight stream
     * from a different session and loading messages asynchronously off the main thread.
     */
    fun openSession(sessionId: String, navigateToChat: Boolean = true) {
        if (sessionId.isBlank() || _pendingUndoDelete.value?.session?.id == sessionId) return
        val switching = _activeSessionId.value != sessionId
        if (switching) {
            chatClient.cancelActiveStream()
            activeChatJob?.cancel()
            activeChatJob = null
            activeChatGeneration.incrementAndGet()
            stopAnySpokenReply()
            _isChatStreaming.value = false
            _streamingAssistantDraft.value = ""
            _chatErrorState.value = null
            _pendingImageBase64.value = null
            _pendingAttachment.value = null
        }
        _activeSessionId.value = sessionId
        if (navigateToChat) {
            _selectedTab.value = MainTab.CHAT
        }
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = vault.queryMessagesForSession(sessionId)
            val segments = if (sessionId.startsWith("hub_")) {
                vault.getSegmentsForDay(sessionId.removePrefix("hub_"))
            } else {
                emptyList()
            }
            if (_activeSessionId.value == sessionId) {
                _activeSessionMessages.value = loaded
                _activeSessionSegments.value = segments
            }
        }
    }

    fun setHistorySearchQuery(query: String) {
        _historySearchQuery.value = query
        refreshFilteredHistorySessions(query = query, debounceMs = 150L)
    }

    private fun refreshFilteredHistorySessions(query: String, debounceMs: Long) {
        historySearchJob?.cancel()
        historySearchJob = viewModelScope.launch(Dispatchers.IO) {
            if (debounceMs > 0L) delay(debounceMs)
            val pendingId = _pendingUndoDelete.value?.session?.id
            val trimmed = query.trim()
            val results = if (trimmed.isEmpty()) {
                vault.chatSessions.value
            } else {
                vault.searchSessions(trimmed)
            }
            _filteredHistorySessions.value = results.filterNot { it.id == pendingId }
        }
    }

    fun togglePinSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = vault.togglePinSession(sessionId) ?: return@launch
            showToast(if (updated.isPinned) "Chat pinned to top." else "Chat unpinned.")
        }
    }

    fun renameSession(sessionId: String, newTitle: String): Boolean {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) {
            showToast("Chat title cannot be empty.")
            return false
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (vault.renameSession(sessionId, trimmed)) {
                showToast("Chat renamed.")
            }
        }
        return true
    }

    /**
     * Soft-deletes a session with a 4-second Undo Snackbar window. If another delete
     * was already pending, it is committed permanently first.
     * NEVER deletes Long-Term Memories.
     */
    fun requestDeleteSessionWithUndo(sessionId: String) {
        val target = vault.chatSessions.value.firstOrNull { it.id == sessionId } ?: return
        flushPendingDeleteImmediately()

        if (_activeSessionId.value == sessionId) {
            startNewChat(navigateToChat = false)
        }
        if (activeLiveHistorySessionId == sessionId) {
            activeLiveHistorySessionId = null
        }

        _pendingUndoDelete.value = PendingSessionDelete(session = target)
        _filteredHistorySessions.value = _filteredHistorySessions.value.filterNot { it.id == sessionId }

        undoDeleteJob?.cancel()
        undoDeleteJob = viewModelScope.launch(Dispatchers.IO) {
            delay(UNDO_DELETE_WINDOW_MS)
            val pending = _pendingUndoDelete.value
            if (pending?.session?.id == sessionId) {
                vault.deleteSessionPermanently(sessionId)
                _pendingUndoDelete.value = null
            }
        }
    }

    fun undoPendingDelete() {
        val pending = _pendingUndoDelete.value ?: return
        undoDeleteJob?.cancel()
        undoDeleteJob = null
        _pendingUndoDelete.value = null
        refreshFilteredHistorySessions(_historySearchQuery.value, debounceMs = 0L)
        showToast("Restored \"${pending.session.title}\".")
    }

    /**
     * Immediately commits any pending soft-delete to SQLite (called on Activity.onStop,
     * ViewModel.onCleared, or before another destructive operation).
     */
    fun flushPendingDeleteImmediately() {
        val pending = _pendingUndoDelete.value ?: return
        undoDeleteJob?.cancel()
        undoDeleteJob = null
        _pendingUndoDelete.value = null
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteSessionPermanently(pending.session.id)
        }
    }

    /**
     * Bulk-deletes all unpinned chat sessions while keeping Pinned sessions and
     * Long-Term Memories 100% safe.
     */
    fun deleteAllUnpinnedSessions() {
        flushPendingDeleteImmediately()
        val activeId = _activeSessionId.value
        val activeIsPinned = activeId != null &&
            vault.chatSessions.value.any { it.id == activeId && it.isPinned }
        if (!activeIsPinned) {
            startNewChat(navigateToChat = false)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val count = vault.deleteAllUnpinnedSessions()
            val msg = if (count > 0) {
                "Deleted $count unpinned chat${if (count == 1) "" else "s"}. Your saved Jovin memories are safe."
            } else {
                "No unpinned chats to delete."
            }
            showToast(msg)
        }
    }

    /**
     * Permanently clears all chat sessions and messages (including pinned) while keeping
     * Long-Term Memories, guides, contacts, and reminders 100% untouched.
     */
    fun clearAllChatHistory() {
        flushPendingDeleteImmediately()
        startNewChat(navigateToChat = false)
        activeLiveHistorySessionId = null
        viewModelScope.launch(Dispatchers.IO) {
            vault.clearAllChatHistory()
            showToast("All chat history cleared. Your saved Jovin memories are safe.")
        }
    }

    fun stopAnySpokenReply() {
        speakJob?.cancel()
        speakJob = null
        runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
    }

    fun speakReply(text: String) {
        if (ConversationalHyperAwarenessEngine.shouldSuppressAssistantAudioOutput()) return
        val parsed = ConversationalHyperAwarenessEngine.applyLlmSilentContract(text)
        if (!parsed.shouldSpeak) return
        val displayClean = parsed.cleanedText.trim()
        if (displayClean.isEmpty()) return
        stopAnySpokenReply()
        val currentSettings = settings.value
        val spokenText = CallerIntelligencePipeline.normalizeTextForSpeech(displayClean, maxChars = 900)
        if (spokenText.isEmpty()) return

        if (currentSettings.voiceEngine != VoiceEnginePreference.GEMINI_AI || !currentSettings.hasGeminiApiKey) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "SpeakReply",
                message = "Pure Single-Voice Lock: skipped local Android TTS (Gemini API key required)"
            )
            return
        }
        val rawForProsody = if (PlayfulTtsModulator.containsProsodyTags(text)) text else spokenText.take(650)
        speakJob = viewModelScope.launch(Dispatchers.IO) {
            val stage = runCatching {
                autonomousDb.getCompanionBondState().effectiveStageAt(System.currentTimeMillis())
            }.getOrDefault(BondStage.STAGE_1_CHILL_DOST)
            val result = try {
                PlayfulTtsModulator.speakViaPipeline(
                    context = appContext,
                    rawText = rawForProsody,
                    languageCode = currentSettings.language.bcp47,
                    bondStage = stage
                )
            } catch (err: Exception) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "SpeakReply",
                    message = "Gemini Native Voice playback failed cleanly without robotic fallback",
                    throwable = err
                )
                com.jarvis.assistant.hyperawareness.ProsodyPlaybackResult(
                    played = false,
                    source = com.jarvis.assistant.hyperawareness.ProsodyPlaybackSource.FAILED_ONLINE_NO_ROBOTIC_FALLBACK
                )
            }
            if (!result.played && isActive) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "SpeakReply",
                    message = "Pure Single-Voice Lock: stayed silent instead of robotic Android TTS (${result.source.name})"
                )
            }
        }
    }

    fun previewVoiceEngine(engine: VoiceEnginePreference = settings.value.voiceEngine) {
        stopAnySpokenReply()
        val lang = settings.value.language
        val cleanName = autoReplyConfig.value.userName.trim()
        val sample = when (lang) {
            AssistantLanguage.ENGLISH -> if (cleanName.isNotEmpty()) {
                "Hey $cleanName, can you hear me okay? Ready whenever you are."
            } else {
                "Hey, can you hear me okay? Ready whenever you are."
            }
            AssistantLanguage.BENGLISH -> if (cleanName.isNotEmpty()) {
                "Hyan $cleanName, awaj thik shona jacche toh?"
            } else {
                "Hyan, awaj thik shona jacche toh?"
            }
            AssistantLanguage.HINGLISH -> if (cleanName.isNotEmpty()) {
                "Haan $cleanName, awaaz theek aa rahi hai na?"
            } else {
                "Haan, awaaz theek aa rahi hai na?"
            }
        }
        if (engine != VoiceEnginePreference.GEMINI_AI) {
            showToast("Pure Single-Voice Lock: ${engine.label} is disabled so Jovin keeps its Studio Voice.")
            return
        }
        if (!settings.value.hasGeminiApiKey) {
            showToast("Add your API key in Settings to preview Jovin Voice.")
            return
        }
        speakJob = viewModelScope.launch(Dispatchers.IO) {
            val spoke = try {
                CallerIntelligencePipeline.getInstance(appContext)
                    .speakAndAwaitCompletion(
                        text = sample,
                        languageCode = lang.bcp47,
                        forInAppAssistant = true
                    )
            } catch (err: Exception) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "VoicePreview",
                    message = "Jovin Native Voice preview failed",
                    throwable = err
                )
                false
            }
            withContext(Dispatchers.Main) {
                if (spoke) {
                    showToast("Playing ${engine.label} preview.")
                } else {
                    showToast("Jovin Voice needs an active internet connection.")
                }
            }
        }
    }

    fun clearVisibleChat() {
        startNewChat(navigateToChat = false)
        showToast("Started a fresh chat. Previous session saved in History.")
    }

    fun clearChatHistory() {
        clearAllChatHistory()
    }

    fun editUserMessage(messageId: String, updatedText: String) {
        val clean = updatedText.trim()
        if (clean.isEmpty() || _isChatStreaming.value) return
        sendChatMessage(clean)
    }

    fun retryAiMessage(messageId: String) {
        if (_isChatStreaming.value) return
        val lastUserMsg = _activeSessionMessages.value.lastOrNull { it.role == "user" }?.text
            ?: vault.chatMessages.value.lastOrNull { it.role == "user" }?.text
            ?: return
        sendChatMessage(lastUserMsg)
    }

    // ── Settings, Memory, Guides, Contacts, Reminders & Backup ──────────────

    fun setLanguage(language: AssistantLanguage) {
        val nextMode = com.jarvis.assistant.data.LanguageMode.fromLegacyLanguage(language)
        settingsStore.update { it.copy(language = language, languageMode = nextMode) }
        com.jarvis.assistant.hyperawareness.LanguageSoulEngine.configureFromSettings(nextMode, language)
        syncOneSoulToPc()
        showToast("Language switched to ${language.displayLabel}")
    }

    fun setLanguageMode(mode: com.jarvis.assistant.data.LanguageMode) {
        val effectiveLang = mode.lockedLanguage ?: settings.value.language
        settingsStore.update { it.copy(languageMode = mode, language = effectiveLang) }
        com.jarvis.assistant.hyperawareness.LanguageSoulEngine.configureFromSettings(mode, effectiveLang)
        syncOneSoulToPc()
        showToast("Language mode set to ${mode.displayLabel}")
    }

    fun syncOneSoulToPc() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!zeroTouchPcTunnel.snapshot.value.isConnected) return@launch
            runCatching {
                val payload = com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
                    .exportOneSoulSyncJson(appContext)
                    .toString()
                zeroTouchPcTunnel.sendOneSoulSync(payload)
            }
        }
    }

    fun sendWakeOnLanToPc(macOverride: String? = null) {
        val targetMac = (macOverride ?: settingsStore.current.pcWakeOnLanMac).trim()
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.jarvis.assistant.pcautomation.WakeOnLanSender.sendMagicPacket(targetMac)
            withContext(Dispatchers.Main) {
                if (result.ok) {
                    showToast("Wake-on-LAN packet sent to ${result.macNormalized}.")
                } else {
                    showToast(result.message.ifBlank { "Could not send Wake-on-LAN packet." })
                }
            }
        }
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
        settingsStore.update { it.copy(voiceEngine = VoiceEnginePreference.GEMINI_AI) }
        if (engine != VoiceEnginePreference.GEMINI_AI) {
            showToast("Pure Single-Voice Lock: Jovin uses Studio Voice only.")
        }
    }

    private suspend fun executeLocalFastPathMatch(
        match: com.jarvis.assistant.automation.LocalFastPathMatch
    ): JSONObject {
        return when (match.action) {
            com.jarvis.assistant.automation.LocalFastPathAction.YOUTUBE_PLAY -> {
                toolExecutor.execute(
                    "search_youtube",
                    JSONObject().put("query", match.target)
                )
            }
            com.jarvis.assistant.automation.LocalFastPathAction.YOUTUBE_CONTROL -> {
                val args = JSONObject().put("action", match.controlAction)
                if (match.seconds != null) args.put("seconds", match.seconds)
                toolExecutor.execute("control_youtube", args)
            }
            com.jarvis.assistant.automation.LocalFastPathAction.OPEN_APP -> {
                toolExecutor.execute("open_app", JSONObject().put("app_name", match.target))
            }
            com.jarvis.assistant.automation.LocalFastPathAction.CLOSE_APP -> {
                toolExecutor.execute("close_android_app", JSONObject().put("app_name", match.target))
            }
            com.jarvis.assistant.automation.LocalFastPathAction.CLEAR_RECENTS -> {
                toolExecutor.execute("clear_recent_apps", JSONObject())
            }
            com.jarvis.assistant.automation.LocalFastPathAction.PHONE_CALL -> {
                toolExecutor.execute("make_phone_call", JSONObject().put("recipient", match.target))
            }
            com.jarvis.assistant.automation.LocalFastPathAction.WHATSAPP_VIDEO_CALL -> {
                toolExecutor.execute("whatsapp_video_call", JSONObject().put("recipient", match.target))
            }
            com.jarvis.assistant.automation.LocalFastPathAction.SEND_MESSAGE -> {
                toolExecutor.execute(
                    "send_message",
                    JSONObject()
                        .put("platform", match.platform.ifBlank { "whatsapp" })
                        .put("recipient", match.target)
                        .put("message", match.messageBody)
                )
            }
            com.jarvis.assistant.automation.LocalFastPathAction.SET_ALARM -> {
                toolExecutor.execute(
                    "set_alarm_or_timer",
                    JSONObject()
                        .put("mode", "alarm")
                        .put("hour", match.alarmHour ?: 7)
                        .put("minute", match.alarmMinute ?: 0)
                )
            }
            com.jarvis.assistant.automation.LocalFastPathAction.SET_TIMER -> {
                toolExecutor.execute(
                    "set_alarm_or_timer",
                    JSONObject()
                        .put("mode", "timer")
                        .put("duration_seconds", match.numericValue ?: match.seconds?.toInt() ?: 60)
                )
            }
            com.jarvis.assistant.automation.LocalFastPathAction.SYSTEM_NAV -> {
                val ge = com.jarvis.assistant.automation.NativeToolExecutor.sharedGestureEngine
                when (match.controlAction) {
                    "home" -> {
                        val res = ge.performHome()
                        com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                            "screen_action",
                            JSONObject().put("ok", res.ok).put("message", res.message)
                        )
                    }
                    "back" -> {
                        val res = ge.performBack()
                        com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                            "screen_action",
                            JSONObject().put("ok", res.ok).put("message", res.message)
                        )
                    }
                    "screenshot" -> {
                        val ok = com.jarvis.assistant.JarvisAccessibilityService.getInstance()
                            ?.performGlobalNav("screenshot") ?: false
                        com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                            "screen_action",
                            JSONObject().put("ok", ok).put(
                                "message",
                                if (ok) "Screenshot le liya hai." else "Screenshot ke liye Accessibility Service enable karein."
                            )
                        )
                    }
                    else -> com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                        "screen_action",
                        JSONObject().put("ok", false).put("message", "Ye navigation action abhi supported nahi hai.")
                    )
                }
            }
            com.jarvis.assistant.automation.LocalFastPathAction.READ_NOTIFICATIONS -> {
                toolExecutor.execute("read_notifications", JSONObject().put("active_only", true))
            }
            com.jarvis.assistant.automation.LocalFastPathAction.REEL_SCROLL -> {
                val ge = com.jarvis.assistant.automation.NativeToolExecutor.sharedGestureEngine
                val res = when (match.controlAction) {
                    "next_reel" -> ge.flickReelOrShort(true)
                    "prev_reel" -> ge.flickReelOrShort(false)
                    "scroll_up" -> ge.smartScroll("up")
                    else -> ge.smartScroll("down")
                }
                com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                    "screen_action",
                    JSONObject().put("ok", res.ok).put("message", res.message)
                )
            }
            com.jarvis.assistant.automation.LocalFastPathAction.DEVICE_CONTROL -> {
                when (match.controlAction) {
                    "torch_on" -> toolExecutor.execute("toggle_flashlight", JSONObject().put("enabled", true))
                    "torch_off" -> toolExecutor.execute("toggle_flashlight", JSONObject().put("enabled", false))
                    "dnd_on" -> toolExecutor.execute("set_dnd", JSONObject().put("enabled", true))
                    "dnd_off" -> toolExecutor.execute("set_dnd", JSONObject().put("enabled", false))
                    "volume_set" -> toolExecutor.execute(
                        "set_volume",
                        JSONObject().put("stream", "media").put("level_percent", (match.numericValue ?: 60).coerceIn(0, 100))
                    )
                    "brightness_set" -> toolExecutor.execute(
                        "set_brightness",
                        JSONObject().put("level_percent", (match.numericValue ?: 65).coerceIn(5, 100))
                    )
                    "volume_up", "volume_down" -> {
                        val raise = match.controlAction == "volume_up"
                        val ok = runCatching {
                            val am = appContext.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                            am.adjustStreamVolume(
                                android.media.AudioManager.STREAM_MUSIC,
                                if (raise) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
                                android.media.AudioManager.FLAG_SHOW_UI
                            )
                            true
                        }.getOrDefault(false)
                        com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                            "set_volume",
                            JSONObject().put("ok", ok).put(
                                "message",
                                if (ok) {
                                    if (raise) "Volume badha diya hai." else "Volume kam kar diya hai."
                                } else {
                                    "Volume adjust nahi ho saka."
                                }
                            )
                        )
                    }
                    "brightness_up" -> toolExecutor.execute("set_brightness", JSONObject().put("level_percent", 80))
                    "brightness_down" -> toolExecutor.execute("set_brightness", JSONObject().put("level_percent", 30))
                    else -> com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
                        "control_device",
                        JSONObject().put("ok", false).put("message", "Ye control abhi supported nahi hai.")
                    )
                }
            }
        }
    }

    fun saveGeminiApiKey(key: String) {
        apiKeyValidationJob?.cancel()
        val clean = JarvisSettings.sanitizeGeminiApiKey(key)
        // Always cancel stale in-flight chat work and clear stale error banners while KEEPING visible chat thread open
        activeChatGeneration.incrementAndGet()
        chatClient.cancelActiveStream()
        activeChatJob?.cancel()
        activeChatJob = null
        _isChatStreaming.value = false
        _streamingAssistantDraft.value = ""
        _chatErrorState.value = null
        com.jarvis.assistant.hyperawareness.AntiRepetitionLedger.clearVolatileFailureWhispers()
        com.jarvis.assistant.youtube.YouTubeSmartController.clearLastLaunchedState()

        if (clean.isEmpty()) {
            _isValidatingApiKey.value = false
            settingsStore.update { it.copy(geminiApiKey = "") }
            com.jarvis.assistant.voice.GeminiModelResolver.onApiKeyCleared(appContext)
            liveClient.resetForNewApiKey()
            CallerIntelligencePipeline.syncRuntimeCloudConfig(appContext, null, "", "Puck")
            _apiKeyValidationStatus.value = ""
            showToast("API key cleared.")
            return
        }
        if (!JarvisSettings.isValidGeminiApiKeyFormat(clean)) {
            _isValidatingApiKey.value = false
            _apiKeyValidationStatus.value = "Invalid key format (at least 10 chars, no spaces)."
            showToast("Enter a valid API key (at least 10 chars, no spaces).")
            return
        }
        settingsStore.update { it.copy(geminiApiKey = clean) }
        val pcPaired = zeroTouchTunnelSnapshot.value.isConnected
        com.jarvis.assistant.voice.GeminiModelResolver.resetForNewApiKey(
            context = appContext,
            newApiKey = clean,
            pcPaired = pcPaired
        )
        liveClient.resetForNewApiKey()
        CallerIntelligencePipeline.syncRuntimeCloudConfig(appContext, null, clean, "Puck")
        val tail = com.jarvis.assistant.voice.GeminiModelResolver.maskApiKeyTail(clean)
        _isValidatingApiKey.value = true
        _apiKeyValidationStatus.value = "Validating key ($tail)..."
        showToast("API key updated ($tail) · cooldowns cleared.")
        apiKeyValidationJob = viewModelScope.launch {
            val (ok, msg) = GeminiLiveClient.validateApiKey(clean)
            if (settings.value.geminiApiKey != clean) return@launch
            _isValidatingApiKey.value = false
            _apiKeyValidationStatus.value = if (ok) "$msg ($tail)" else msg
            if (!ok && !msg.startsWith("Network unreachable")) {
                showToast(msg)
            }
        }
    }

    fun saveDeveloperModelOverrides(liveOverride: String, chatOverride: String) {
        com.jarvis.assistant.voice.GeminiModelResolver.setManualOverrides(
            context = appContext,
            liveModelOverride = liveOverride,
            chatModelOverride = chatOverride
        )
        val msg = if (liveOverride.isBlank() && chatOverride.isBlank()) {
            "Cleared manual model overrides · using automatic ListModels resolution."
        } else {
            "Saved Developer Vault model overrides (auto-falls back via ListModels on 404)."
        }
        showToast(msg)
    }

    fun refreshResolvedModelsNow() {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(settings.value.geminiApiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            showToast("Add a valid Gemini API key first to query ListModels.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val runtime = com.jarvis.assistant.voice.GeminiModelResolver.refreshCatalog(
                context = appContext,
                apiKey = cleanKey
            )
            withContext(Dispatchers.Main) {
                showToast(
                    "Catalog refreshed · Live=${runtime.liveLane.activeModelId.ifBlank { "none" }} · " +
                        "Chat=${runtime.chatLane.activeModelId.ifBlank { "none" }} · " +
                        "Bg=${runtime.backgroundLane.activeModelId.ifBlank { "none" }}"
                )
            }
        }
    }

    fun buildOneLinePcSetupCommand(): String =
        PcDaemonBundleExporter.buildOneLinePowerShellCommand(
            installerBaseUrl = settingsStore.current.pcDaemonInstallerBaseUrl
        )

    fun savePcDaemonInstallerBaseUrl(rawUrl: String) {
        val clean = PcDaemonBundleExporter.normalizeInstallerBaseUrl(rawUrl)
        settingsStore.update { it.copy(pcDaemonInstallerBaseUrl = clean) }
        scheduleDebouncedAutoBackup()
        showToast("PC installer base URL updated.")
    }

    fun pairPcFromQrOrPaste(
        rawPayload: String,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val parsed = PcPairingPayloadParser.parseQrOrBundle(rawPayload)
        if (!parsed.ok || parsed.credentials == null) {
            val err: String = parsed.error.ifBlank { "Invalid pairing payload." }
            showToast(err)
            onResult?.invoke(false, err)
            return
        }
        val creds = parsed.credentials
        viewModelScope.launch(Dispatchers.IO) {
            zeroTouchPcTunnel.pairWithCredentials(creds, autoConnect = true)
            PcTunnelBackgroundGuardian.armGuardian(appContext)
            withContext(Dispatchers.Main) {
                val msg = "Paired ${creds.deviceName} (${creds.lastKnownIp}) — pinned TLS 1.3 tunnel armed."
                showToast(msg)
                onResult?.invoke(true, msg)
            }
        }
    }

    fun pairPcManual(
        wssUrl: String,
        token: String,
        certPin: String,
        deviceName: String = "",
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val trimmedInput = wssUrl.trim()
        if (trimmedInput.startsWith("jarvis-pair://", ignoreCase = true)) {
            pairPcFromQrOrPaste(trimmedInput, onResult)
            return
        }
        val parsed = PcPairingPayloadParser.parseManual(
            rawWssUrl = wssUrl,
            rawToken = token,
            rawCertPin = certPin,
            rawDeviceName = deviceName.ifBlank { "Windows PC" }
        )
        if (!parsed.ok || parsed.credentials == null) {
            val err: String = parsed.error.ifBlank { "Invalid manual pairing credentials." }
            showToast(err)
            onResult?.invoke(false, err)
            return
        }
        val creds = parsed.credentials
        viewModelScope.launch(Dispatchers.IO) {
            zeroTouchPcTunnel.pairWithCredentials(creds, autoConnect = true)
            PcTunnelBackgroundGuardian.armGuardian(appContext)
            withContext(Dispatchers.Main) {
                val msg = "Paired ${creds.deviceName} (${creds.lastKnownIp}) — pinned TLS 1.3 tunnel armed."
                showToast(msg)
                onResult?.invoke(true, msg)
            }
        }
    }

    fun unpairPcTunnel() {
        viewModelScope.launch(Dispatchers.IO) {
            zeroTouchPcTunnel.unpairAndWipe(wipeSkillsAndAudits = true)
            PcTunnelBackgroundGuardian.disarmGuardian(appContext)
            withContext(Dispatchers.Main) {
                showToast("PC unpaired & encrypted tunnel credentials wiped.")
            }
        }
    }

    fun regeneratePcPairing() {
        unpairPcTunnel()
    }

    fun forceSyncPcTunnel() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!zeroTouchPcTunnel.snapshot.value.isConnected) {
                zeroTouchPcTunnel.triggerZeroTouchReconnect("dev_vault_force_sync")
            }
            val result = PcAutoSyncCoordinator.syncNow(appContext, zeroTouchPcTunnel)
            withContext(Dispatchers.Main) {
                if (result.ok) {
                    val deltaCount = result.newlyAppliedEvents + result.flushedQueueCount
                    showToast("Synced ${result.syncedSkillsCount} skills & $deltaCount delta events.")
                } else {
                    val pendingCount = PcAutoSyncCoordinator.pendingQueueCount()
                    showToast("PC offline — delta queued for auto-sync ($pendingCount pending).")
                }
            }
        }
    }

    fun updatePcKillSwitchTriggerKey(key: PcKillSwitchTriggerKey) {
        viewModelScope.launch(Dispatchers.IO) {
            val synced = zeroTouchPcTunnel.sendKillSwitchConfig(key)
            withContext(Dispatchers.Main) {
                showToast(
                    if (synced) "PC Kill-Switch updated to ${key.displayLabel} (synced)."
                    else "PC Kill-Switch set to ${key.displayLabel} (will sync on connect)."
                )
            }
        }
    }

    fun exportOfflinePcDaemonBundle() {
        viewModelScope.launch(Dispatchers.IO) {
            val exported = PcDaemonBundleExporter.exportCompleteOfflineBundleZip(appContext)
            _lastExportedPcBundle.value = exported
            withContext(Dispatchers.Main) {
                if (exported != null) {
                    showToast("Exported ${exported.fileName} (${exported.includedFiles.size} files) — ready to Share.")
                } else {
                    showToast("Failed to export offline PC daemon bundle.")
                }
            }
        }
    }

    fun shareExportedPcDaemonBundle(bundle: ExportedPcDaemonBundle) {
        runCatching {
            appContext.startActivity(PcDaemonBundleExporter.buildShareBundleIntent(bundle))
        }.onFailure {
            showToast("Unable to open Share sheet for ${bundle.fileName}.")
        }
    }

    fun openUnrestrictedBatterySettingsForPcTunnel() {
        runCatching {
            appContext.startActivity(PcTunnelBackgroundGuardian.buildUnrestrictedBatteryIntent(appContext))
        }.onFailure {
            showToast("Open Android Settings → Apps → Jovin → Battery → Unrestricted.")
        }
    }

    fun togglePcAutomationKillSwitch(engage: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (engage) {
                PcAutomationOrchestrator.engageKillSwitch(
                    context = appContext,
                    sendRemoteKill = zeroTouchTunnelSnapshot.value.isConnected,
                    reason = "DEV_VAULT_EMERGENCY_KILL"
                )
                withContext(Dispatchers.Main) {
                    showToast("PC Automation Kill-Switch ENGAGED.")
                }
            } else {
                PcAutomationOrchestrator.releaseKillSwitch(appContext)
                withContext(Dispatchers.Main) {
                    showToast("PC Automation Kill-Switch released.")
                }
            }
        }
    }

    fun clearPcAutomationAudits() {
        viewModelScope.launch(Dispatchers.IO) {
            com.jarvis.assistant.pcautomation.LearnedPcSkillRepository.getInstance(appContext).clearAll()
            withContext(Dispatchers.Main) {
                showToast("Cleared PC automation skills & audit trail.")
            }
        }
    }

    private fun scheduleDebouncedAutoBackup() {
        JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
    }

    fun addMemory(fact: String, category: MemoryCategory, importance: Int = 3) {
        if (fact.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertMemory(fact = fact, category = category, importance = importance)
            unifiedMemoryRepo.refresh()
            scheduleDebouncedAutoBackup()
        }
    }

    fun updateMemory(id: String, fact: String, category: MemoryCategory, importance: Int) {
        if (fact.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertMemory(fact = fact, category = category, id = id, importance = importance)
            unifiedMemoryRepo.refresh()
            scheduleDebouncedAutoBackup()
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val match = unifiedMemoryRepo.unifiedMemories.value.firstOrNull { it.id == id }
            if (match != null) {
                unifiedMemoryRepo.deleteMemoryAtomically(match)
            } else {
                vault.deleteMemory(id)
                unifiedMemoryRepo.refresh()
            }
            scheduleDebouncedAutoBackup()
        }
    }

    fun clearAllMemories() {
        viewModelScope.launch(Dispatchers.IO) {
            vault.clearAllMemories()
            unifiedMemoryRepo.clearAllEpisodicMemories()
            scheduleDebouncedAutoBackup()
            showToast("All memories cleared.")
        }
    }

    fun addNavigationGuide(appName: String, trigger: String, steps: String) {
        if (appName.isBlank() || steps.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertNavigationGuide(appName, trigger, steps)
            scheduleDebouncedAutoBackup()
        }
    }

    fun updateNavigationGuide(id: String, appName: String, trigger: String, steps: String) {
        if (appName.isBlank() || steps.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            vault.upsertNavigationGuide(appName, trigger, steps, id = id)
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
                cleanNick.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { nick ->
                    vault.upsertAlias(alias = nick, targetName = contact.name, phone = contact.phone)
                }
            }
            scheduleDebouncedAutoBackup()
            showToast(if (cleanNick.isNotBlank()) "Saved nickname \"$cleanNick\" for ${contact.name}." else "Cleared nickname for ${contact.name}.")
        }
    }

    fun saveLocalContact(
        existingId: String?,
        givenName: String,
        familyName: String,
        phone: String,
        email: String,
        organization: String,
        jobTitle: String,
        nickname: String,
        notes: String
    ): Boolean {
        val cleanGiven = givenName.trim()
        val cleanFamily = familyName.trim()
        val cleanPhone = phone.trim()
        val cleanName = listOf(cleanGiven, cleanFamily).filter { it.isNotEmpty() }.joinToString(" ")
        if (cleanName.isBlank() && cleanPhone.isBlank()) {
            showToast("Enter a name or phone number.")
            return false
        }
        viewModelScope.launch(Dispatchers.IO) {
            val existing = existingId?.let { id -> vault.contacts.value.firstOrNull { it.id == id } }
            val record = ContactRecord(
                id = existing?.id ?: "ct_${UUID.randomUUID().toString().take(8)}",
                name = cleanName.ifBlank { cleanPhone },
                phone = cleanPhone,
                nickname = nickname.trim(),
                notes = notes.trim(),
                photoUri = existing?.photoUri.orEmpty(),
                source = existing?.source ?: "local",
                updatedAtMs = System.currentTimeMillis(),
                givenName = cleanGiven,
                familyName = cleanFamily,
                email = email.trim(),
                organization = organization.trim(),
                jobTitle = jobTitle.trim()
            )
            val saved = vault.upsertContact(record)
            saved.nicknameList().forEach { nick ->
                vault.upsertAlias(alias = nick, targetName = saved.name, phone = saved.phone)
            }
            scheduleDebouncedAutoBackup()
            showToast(if (existing != null) "Updated ${saved.name} in Jovin vault." else "Added ${saved.name} to Jovin vault.")
        }
        return true
    }

    fun deleteLocalContact(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = vault.contacts.value.firstOrNull { it.id == id }
            vault.deleteContact(id)
            scheduleDebouncedAutoBackup()
            showToast(if (target != null) "Deleted ${target.name} from Jovin vault." else "Deleted contact.")
        }
    }

    fun importContactsFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = ContactFileImporter.importFromUri(appContext, uri)
            if (result.contacts.isEmpty()) {
                showToast(result.error.ifBlank { "No contacts found in selected file." })
                return@launch
            }
            val merged = vault.mergeImportedContacts(result.contacts)
            result.contacts.forEach { ct ->
                ct.nicknameList().forEach { nick ->
                    vault.upsertAlias(alias = nick, targetName = ct.name, phone = ct.phone)
                }
            }
            scheduleDebouncedAutoBackup()
            showToast("Imported $merged contact(s) from .${result.format} into Jovin vault.")
        }
    }

    fun openWhatsAppForContact(phone: String) {
        val digits = phone.filter { it.isDigit() }
        if (digits.length < 7) {
            showToast("No valid phone number for WhatsApp.")
            return
        }
        val normalized = if (digits.length == 10) "91$digits" else digits
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$normalized")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }.onFailure {
            showToast("Unable to open WhatsApp.")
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

    fun openExactAlarmSettings() {
        runCatching { appContext.startActivity(ReminderAlarmScheduler.buildExactAlarmSettingsIntent(appContext)) }
            .onFailure { deviceController.openAndroidSettingsScreen("app_details") }
    }

    fun openReminderNotificationSettings() {
        runCatching { appContext.startActivity(ReminderAlarmScheduler.buildNotificationSettingsIntent(appContext)) }
            .onFailure { deviceController.openAndroidSettingsScreen("app_details") }
    }

    fun openBatteryOptimizationSettings() {
        runCatching { appContext.startActivity(ReminderAlarmScheduler.buildBatteryOptimizationIntent(appContext)) }
            .onFailure { deviceController.openAndroidSettingsScreen("battery") }
    }

    fun openDndPolicySettings() {
        runCatching { appContext.startActivity(ReminderAlarmScheduler.buildDndPolicySettingsIntent()) }
            .onFailure { deviceController.openAndroidSettingsScreen("dnd") }
    }

    fun saveReminder(item: ReminderItem) {
        val cleanTitle = item.title.trim()
        if (cleanTitle.isEmpty()) return
        val zone = ReminderRecurrenceEngine.resolveZoneId(item.zoneId)
        val normalized = if (item.dueAtMs != null && (item.localDate.isBlank() || item.localTime.isBlank())) {
            val zdt = java.time.Instant.ofEpochMilli(item.dueAtMs).atZone(zone)
            item.copy(
                title = cleanTitle,
                localDate = ReminderRecurrenceEngine.formatLocalDateIso(zdt.toLocalDate()),
                localTime = ReminderRecurrenceEngine.formatLocalTime24(zdt.toLocalTime()),
                zoneId = zone.id
            )
        } else {
            item.copy(title = cleanTitle, zoneId = zone.id)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val isUpdate = vault.getReminderById(normalized.id) != null
            val saved = vault.upsertReminder(normalized)
            ReminderAlarmScheduler.scheduleReminder(appContext, saved)
            ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, saved)
            _ringingReminders.update { list -> list.filterNot { it.id == saved.id } }
            scheduleDebouncedAutoBackup()
            showToast(if (isUpdate) "Reminder updated." else "Reminder scheduled.")
        }
    }

    fun addReminder(title: String, notes: String = "", dueAtMs: Long? = null) {
        if (title.isBlank()) return
        val zone = java.time.ZoneId.systemDefault()
        val zdt = dueAtMs?.takeIf { it > 0L }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
        saveReminder(
            ReminderItem(
                id = "rem_${UUID.randomUUID().toString().take(8)}",
                title = title.trim(),
                dueAtMs = dueAtMs,
                notes = notes.trim(),
                localDate = zdt?.let { ReminderRecurrenceEngine.formatLocalDateIso(it.toLocalDate()) }.orEmpty(),
                localTime = zdt?.let { ReminderRecurrenceEngine.formatLocalTime24(it.toLocalTime()) }.orEmpty(),
                zoneId = zone.id
            )
        )
    }

    fun updateReminder(id: String, title: String, notes: String, dueAtMs: Long?) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        val existing = vault.reminders.value.firstOrNull { it.id == id } ?: return
        val zone = java.time.ZoneId.systemDefault()
        val zdt = dueAtMs?.takeIf { it > 0L }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
        saveReminder(
            existing.copy(
                title = cleanTitle,
                notes = notes.trim(),
                dueAtMs = dueAtMs,
                localDate = zdt?.let { ReminderRecurrenceEngine.formatLocalDateIso(it.toLocalDate()) } ?: existing.localDate,
                localTime = zdt?.let { ReminderRecurrenceEngine.formatLocalTime24(it.toLocalTime()) } ?: existing.localTime,
                zoneId = zone.id,
                isMissed = false,
                lastTriggeredEpochMs = 0L
            )
        )
    }

    fun toggleReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val before = vault.getReminderById(id)
            vault.toggleReminderCompleted(id)
            val after = vault.getReminderById(id)
            if (after != null) {
                if (after.completed) {
                    ReminderAlarmScheduler.cancelReminder(appContext, after.id)
                    ReminderNotificationHelper.cancelReminderNotification(appContext, after.id)
                    ReminderVoiceCacheManager.deleteCacheForReminder(appContext, after.id)
                } else {
                    ReminderAlarmScheduler.scheduleReminder(appContext, after)
                    ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, after)
                }
            } else if (before != null) {
                ReminderAlarmScheduler.cancelReminder(appContext, before.id)
            }
            _ringingReminders.update { list -> list.filterNot { it.id == id } }
            scheduleDebouncedAutoBackup()
        }
    }

    fun togglePauseReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = vault.getReminderById(id) ?: return@launch
            val nextPaused = !current.isPaused
            val updated = vault.upsertReminder(current.copy(isPaused = nextPaused))
            if (nextPaused) {
                ReminderAlarmScheduler.cancelReminder(appContext, updated.id)
                showToast("Paused '${updated.title}'.")
            } else {
                val now = System.currentTimeMillis()
                val ready = if (updated.dueAtMs != null && updated.dueAtMs <= now && updated.isRepeating) {
                    val next = ReminderRecurrenceEngine.computeNextOccurrenceAfter(updated, now)
                    if (next != null) {
                        vault.upsertReminder(
                            updated.copy(
                                dueAtMs = next.triggerEpochMs,
                                localDate = next.localDateIso,
                                localTime = next.localTime24,
                                zoneId = next.zoneId,
                                isMissed = false
                            )
                        )
                    } else updated
                } else updated
                ReminderAlarmScheduler.scheduleReminder(appContext, ready, now)
                ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, ready)
                showToast("Resumed '${ready.title}'.")
            }
            scheduleDebouncedAutoBackup()
        }
    }

    fun snoozeReminder(id: String, minutes: Int) {
        val existing = vault.reminders.value.firstOrNull { it.id == id } ?: return
        val safeMinutes = minutes.coerceAtLeast(1)
        val nextDue = System.currentTimeMillis() + safeMinutes * 60_000L
        val zone = java.time.ZoneId.systemDefault()
        val zdt = java.time.Instant.ofEpochMilli(nextDue).atZone(zone)
        viewModelScope.launch(Dispatchers.IO) {
            val updated = vault.upsertReminder(
                existing.copy(
                    dueAtMs = nextDue,
                    localDate = ReminderRecurrenceEngine.formatLocalDateIso(zdt.toLocalDate()),
                    localTime = ReminderRecurrenceEngine.formatLocalTime24(zdt.toLocalTime()),
                    zoneId = zone.id,
                    completed = false,
                    isPaused = false,
                    isMissed = false,
                    lastTriggeredEpochMs = 0L
                )
            )
            ReminderNotificationHelper.cancelReminderNotification(appContext, id)
            ReminderAlarmScheduler.scheduleReminder(appContext, updated)
            _ringingReminders.update { list -> list.filterNot { it.id == id } }
            scheduleDebouncedAutoBackup()
            showToast("Snoozed '${existing.title}' for ${safeMinutes}m.")
        }
    }

    fun dismissRingingReminder(id: String) {
        _ringingReminders.update { list -> list.filterNot { it.id == id } }
    }

    fun clearMissedReminders() {
        val now = System.currentTimeMillis()
        val missed = vault.reminders.value.filter { it.isCurrentlyMissed(now) }
        if (missed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            missed.forEach { item ->
                vault.upsertReminder(item.copy(completed = true, isMissed = false))
                ReminderAlarmScheduler.cancelReminder(appContext, item.id)
                ReminderNotificationHelper.cancelReminderNotification(appContext, item.id)
                ReminderVoiceCacheManager.deleteCacheForReminder(appContext, item.id)
            }
            val missedIdSet = missed.map { it.id }.toSet()
            _ringingReminders.update { list -> list.filterNot { it.id in missedIdSet } }
            scheduleDebouncedAutoBackup()
            showToast("Marked ${missed.size} missed reminder(s) done.")
        }
    }

    fun deleteReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.deleteReminder(id)
            ReminderAlarmScheduler.cancelReminder(appContext, id)
            ReminderNotificationHelper.cancelReminderNotification(appContext, id)
            ReminderVoiceCacheManager.deleteCacheForReminder(appContext, id)
            _ringingReminders.update { list -> list.filterNot { it.id == id } }
            scheduleDebouncedAutoBackup()
        }
    }

    fun restoreDeletedReminder(item: ReminderItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val restored = vault.upsertReminder(item)
            if (!restored.completed && !restored.isPaused) {
                ReminderAlarmScheduler.scheduleReminder(appContext, restored)
                ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, restored)
            }
            scheduleDebouncedAutoBackup()
            showToast("Restored '${restored.title}'.")
        }
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = BackupVaultManager.exportToDocumentUri(appContext, uri, settingsStore.current, vault)
            showToast(if (ok) "Jovin Vault Backup exported successfully." else "Backup export failed.")
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = try {
                BackupVaultManager.importFromDocumentUri(appContext, uri, settingsStore, vault)
            } catch (_: Exception) {
                -1
            }
            if (count >= 0) {
                runCatching { ReminderAlarmScheduler.rescheduleAllActiveReminders(appContext) }
            }
            showToast(if (count >= 0) "Restored $count items from Jovin backup." else "Invalid backup JSON file.")
        }
    }

    fun buildBackupJsonForClipboard(): String {
        return BackupVaultManager.buildBackupJson(
            settings = settingsStore.current,
            memories = vault.memories.value,
            guides = vault.navigationGuides.value,
            chats = vault.historyMessages.value,
            contacts = vault.contacts.value,
            aliases = vault.contactAliases.value,
            reminders = vault.reminders.value,
            sessions = vault.chatSessions.value,
            autonomousDb = com.jarvis.assistant.autoreply.JarvisAutonomousDatabase.getInstance(appContext)
        )
    }

    fun importBackupFromClipboard(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = try {
                BackupVaultManager.importFromRawJson(rawJson, settingsStore, vault)
            } catch (_: Exception) {
                -1
            }
            if (count >= 0) {
                runCatching { ReminderAlarmScheduler.rescheduleAllActiveReminders(appContext) }
            }
            showToast(if (count >= 0) "Imported $count items from clipboard JSON." else "Clipboard does not contain valid Jovin JSON.")
        }
    }

    private fun cancelInFlightWorkAndClearTransientUi() {
        pendingEnableAllTimeBgVoice = false
        live5sTestJob?.cancel()
        live5sTestJob = null
        _live5sTestCountdownSec.value = 0
        stopLiveSession()
        stopChatGeneration()
        stopBackgroundVoiceStandby(keepAlive = false, awaitAudioRelease = false)
        stopScreenVision()
        stopAnySpokenReply()
        com.jarvis.assistant.data.JarvisAutoBackupWorker.cancelPendingBackup()

        synchronized(internalLiveLock) {
            internalLiveTurns.clear()
        }
        assistantTurnBuffer.clear()
        vault.reminders.value.forEach { rem ->
            ReminderAlarmScheduler.cancelReminder(appContext, rem.id)
            ReminderNotificationHelper.cancelReminderNotification(appContext, rem.id)
            ReminderVoiceCacheManager.deleteCacheForReminder(appContext, rem.id)
        }
        _ringingReminders.value = emptyList()
        undoDeleteJob?.cancel()
        autoTitleJob?.cancel()
        historySearchJob?.cancel()
        activeChatGeneration.incrementAndGet()
        activeLiveHistorySessionId = null
        lastUserChatTopicForParking = ""
        lastUserLiveTopicForParking = ""
        _pendingUndoDelete.value = null
        _historySearchQuery.value = ""
        _activeSessionId.value = null
        _activeSessionMessages.value = emptyList()
        _activeSessionSegments.value = emptyList()
        _pendingImageBase64.value = null
        _pendingAttachment.value = null
        _streamingAssistantDraft.value = ""
        _liveState.value = LiveSessionUiState()
        _simulatedBioClockPreset.value = com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset.REAL_CLOCK_AUTO
    }

    fun resetAllAppData() {
        cancelInFlightWorkAndClearTransientUi()
        _apiKeyValidationStatus.value = ""
        _isValidatingApiKey.value = false
        _activeSheet.value = ActiveModalSheet.NONE
        _manualQuickGuideOpen.value = false
        _reopenSettingsAfterQuickGuide.value = false
        _settingsFocusTarget.value = com.jarvis.assistant.ui.onboarding.SettingsFocusTarget.NONE

        viewModelScope.launch(Dispatchers.IO) {
            com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
                .executeCompleteFreshStartWipe(appContext)
            settingsStore.resetToDefaults()
            autoReplyConfigRepo.resetToDefaults()
            vault.reloadAll()
            unifiedMemoryRepo.refresh()
            _recentIncomingChats.value = emptyList()
            _autoReplyHistoryState.value = AutoReplyHistoryUiState()
            com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.resetAfterFreshStart(appContext)
            refreshPermissionsHealth()
            refreshV3AffectiveDiagnostics()
            refreshV5Diagnostics()
            showToast("All local app data reset.")
        }
    }

    // ── Autonomous Message Auto-Reply & Background Permissions ──────────────

    fun refreshAutonomousCommData() {
        loadAutoReplyHistory(reset = true)
        viewModelScope.launch(Dispatchers.IO) {
            _oemCompatibilityReport.value = OemCompatibilityWizard.inspectDeviceCompatibility(appContext)
            AutoReplyBriefingCoordinator.refreshUnbriefedSummary(appContext)
        }
    }

    fun loadAutoReplyHistory(
        filter: AutoReplyHistoryFilter = _autoReplyHistoryState.value.selectedFilter,
        reset: Boolean = true
    ) {
        val current = _autoReplyHistoryState.value
        if (!reset && (current.isLoading || current.isLoadingMore || current.isRebuildingIndex || !current.hasMore)) {
            return
        }
        val offset = if (reset) 0 else current.items.size
        if (reset) {
            autoReplyHistoryLoadJob?.cancel()
        }
        _autoReplyHistoryState.update { state ->
            state.copy(
                selectedFilter = filter,
                isLoading = reset,
                isLoadingMore = !reset,
                errorMessage = if (reset) null else state.errorMessage,
                diagnosticDetail = if (reset) null else state.diagnosticDetail
            )
        }
        autoReplyHistoryLoadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val page = JarvisNotificationListenerService.loadAutoReplyHistoryPage(
                    context = appContext,
                    limit = JarvisAutonomousDatabase.DEFAULT_HISTORY_PAGE_SIZE,
                    offset = offset,
                    filter = filter
                )
                val mergedItems = if (reset) {
                    page.items
                } else {
                    val existingIds = current.items.mapTo(HashSet(current.items.size)) { it.id }
                    current.items + page.items.filter { existingIds.add(it.id) }
                }
                _autoReplyHistoryState.update { state ->
                    state.copy(
                        items = mergedItems,
                        selectedFilter = filter,
                        counts = page.counts,
                        totalForFilter = page.totalForFilter,
                        hasMore = page.hasMore,
                        isLoading = false,
                        isLoadingMore = false,
                        isRebuildingIndex = false,
                        errorMessage = null,
                        diagnosticDetail = null
                    )
                }
                val recent = JarvisNotificationListenerService.getRecentNotifications()
                if (recent.isNotEmpty() || (reset && filter == AutoReplyHistoryFilter.ALL)) {
                    _recentIncomingChats.value = recent
                }
            } catch (err: Throwable) {
                Log.e(
                    "JarvisMainVM",
                    "Auto-reply history failed even after silent index repair (filter=${filter.name}, offset=$offset): ${err.javaClass.simpleName}: ${err.message}",
                    err
                )
                val safeDiag = "${err.javaClass.simpleName}: ${err.message.orEmpty().take(120)}"
                _autoReplyHistoryState.update { state ->
                    state.copy(
                        selectedFilter = filter,
                        isLoading = false,
                        isLoadingMore = false,
                        isRebuildingIndex = false,
                        errorMessage = "Auto-reply history index could not be loaded automatically. Tap Rebuild History Index — your Memory Bank, Contacts, and API Key remain untouched.",
                        diagnosticDetail = safeDiag
                    )
                }
            }
        }
    }

    fun selectAutoReplyHistoryFilter(filter: AutoReplyHistoryFilter) {
        if (_autoReplyHistoryState.value.selectedFilter == filter &&
            _autoReplyHistoryState.value.errorMessage == null &&
            !_autoReplyHistoryState.value.isLoading
        ) {
            return
        }
        loadAutoReplyHistory(filter = filter, reset = true)
    }

    fun loadMoreAutoReplyHistory() {
        loadAutoReplyHistory(
            filter = _autoReplyHistoryState.value.selectedFilter,
            reset = false
        )
    }

    fun rebuildAutoReplyHistoryIndex() {
        if (_autoReplyHistoryState.value.isRebuildingIndex) return
        val activeFilter = _autoReplyHistoryState.value.selectedFilter
        autoReplyHistoryLoadJob?.cancel()
        _autoReplyHistoryState.update {
            it.copy(
                isRebuildingIndex = true,
                isLoading = true,
                errorMessage = null,
                diagnosticDetail = null
            )
        }
        autoReplyHistoryLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val recovery = JarvisNotificationListenerService.rebuildAutoReplyHistoryIndex(appContext)
            if (recovery.success) {
                try {
                    val page = JarvisNotificationListenerService.loadAutoReplyHistoryPage(
                        context = appContext,
                        limit = JarvisAutonomousDatabase.DEFAULT_HISTORY_PAGE_SIZE,
                        offset = 0,
                        filter = activeFilter
                    )
                    _autoReplyHistoryState.update { state ->
                        state.copy(
                            items = page.items,
                            selectedFilter = activeFilter,
                            counts = page.counts,
                            totalForFilter = page.totalForFilter,
                            hasMore = page.hasMore,
                            isLoading = false,
                            isLoadingMore = false,
                            isRebuildingIndex = false,
                            errorMessage = null,
                            diagnosticDetail = null
                        )
                    }
                    _recentIncomingChats.value = JarvisNotificationListenerService.getRecentNotifications()
                    withContext(Dispatchers.Main) {
                        showToast(recovery.message)
                    }
                } catch (err: Throwable) {
                    Log.e("JarvisMainVM", "Reload after rebuilding auto-reply history index failed", err)
                    _autoReplyHistoryState.update { state ->
                        state.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            isRebuildingIndex = false,
                            errorMessage = "Index rebuilt, but reloading history failed. Tap Rebuild History Index to retry.",
                            diagnosticDetail = "${err.javaClass.simpleName}: ${err.message.orEmpty().take(120)}"
                        )
                    }
                }
            } else {
                _autoReplyHistoryState.update { state ->
                    state.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        isRebuildingIndex = false,
                        errorMessage = recovery.message,
                        diagnosticDetail = recovery.errorDiagnostic.ifBlank { null }
                    )
                }
                withContext(Dispatchers.Main) {
                    showToast(recovery.message)
                }
            }
        }
    }

    fun refreshUnbriefedAutoReplySummary() {
        viewModelScope.launch(Dispatchers.IO) {
            AutoReplyBriefingCoordinator.refreshUnbriefedSummary(appContext)
        }
    }

    fun markAutoReplyBriefingSeen() {
        viewModelScope.launch(Dispatchers.IO) {
            AutoReplyBriefingCoordinator.markSeenFromNotificationOrUi(appContext)
        }
    }

    fun updateAutoReplyBriefingPreferences(
        proactiveTalkBriefingEnabled: Boolean? = null,
        postReplyNotificationEnabled: Boolean? = null,
        hideReplyTextOnLockscreen: Boolean? = null
    ) {
        autoReplyConfigRepo.updateAutoReplySettings(
            proactiveTalkBriefingEnabled = proactiveTalkBriefingEnabled,
            postReplyNotificationEnabled = postReplyNotificationEnabled,
            hideReplyTextOnLockscreen = hideReplyTextOnLockscreen
        )
        viewModelScope.launch(Dispatchers.IO) {
            AutoReplyBriefingCoordinator.syncGroupedPostReplyNotification(appContext)
        }
    }

    fun toggleVoiceOverride(active: Boolean, reason: String = "Manual toggle") {
        autoReplyConfigRepo.setVoiceOverride(active, if (active) reason else "")
        showToast(if (active) "Voice Override Mode ON — full auto-reply active." else "Voice Override Mode OFF.")
    }

    fun updateAutoReplySettings(
        quietHoursEnabled: Boolean? = null,
        quietHoursStartHour: Int? = null,
        quietHoursEndHour: Int? = null,
        customBusyMessage: String? = null
    ) {
        autoReplyConfigRepo.updateAutoReplySettings(
            quietHoursEnabled = quietHoursEnabled,
            quietHoursStartHour = quietHoursStartHour,
            quietHoursEndHour = quietHoursEndHour,
            customBusyMessage = customBusyMessage
        )
    }

    fun approvePendingChatDraft(draftIdOrKey: String, customReply: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sent = JarvisNotificationListenerService.approveAndSendDraft(
                draftIdOrKey = draftIdOrKey,
                customReply = customReply,
                context = appContext
            )
            _recentIncomingChats.value = JarvisNotificationListenerService.getRecentNotifications().toList()
            loadAutoReplyHistory(reset = true)
            withContext(Dispatchers.Main) {
                showToast(if (sent) "Reply sent silently." else "Reply could not be dispatched — notification may have expired.")
            }
        }
    }

    fun dismissPendingChatDraft(draftIdOrKey: String) {
        val currentList = _recentIncomingChats.value
        val target = currentList.firstOrNull {
            it.id == draftIdOrKey || (it.key == draftIdOrKey && it.status == "queued_draft")
        } ?: currentList.firstOrNull { it.key == draftIdOrKey }
        val targetFp = target?.messageFingerprint.orEmpty()

        // Emit a brand-new immutable list immediately so Jetpack Compose removes the draft instantaneously
        _recentIncomingChats.value = currentList.map { item ->
            val matches = item.id == draftIdOrKey ||
                (target != null && item.id == target.id) ||
                (item.status == "queued_draft" && (item.key == draftIdOrKey || (targetFp.isNotEmpty() && item.messageFingerprint == targetFp)))
            if (matches) {
                item.copy(status = "skipped", skipReason = "Dismissed by user")
            } else {
                item
            }
        }.toList()

        viewModelScope.launch(Dispatchers.IO) {
            JarvisNotificationListenerService.dismissDraft(draftIdOrKey, appContext)
            val persisted = JarvisNotificationListenerService.getRecentNotifications()
            if (persisted.isNotEmpty()) {
                _recentIncomingChats.value = persisted.toList()
            }
            loadAutoReplyHistory(reset = true)
        }
    }

    fun dismissAllPendingChatDrafts() {
        val currentList = _recentIncomingChats.value
        val hadPending = currentList.any { it.status == "queued_draft" }
        _recentIncomingChats.value = currentList.map { item ->
            if (item.status == "queued_draft") {
                item.copy(status = "skipped", skipReason = "Dismissed by user")
            } else {
                item
            }
        }.toList()

        viewModelScope.launch(Dispatchers.IO) {
            val clearedCount = JarvisNotificationListenerService.dismissAllPendingDrafts(appContext)
            val persisted = JarvisNotificationListenerService.getRecentNotifications()
            if (persisted.isNotEmpty()) {
                _recentIncomingChats.value = persisted.toList()
            }
            loadAutoReplyHistory(reset = true)
            if (hadPending || clearedCount > 0) {
                withContext(Dispatchers.Main) {
                    showToast("All pending drafts cleared.")
                }
            }
        }
    }

    fun clearAutoReplyHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            JarvisNotificationListenerService.clearAutoReplyHistory(appContext)
            _recentIncomingChats.value = emptyList()
            _autoReplyHistoryState.update { state ->
                state.copy(
                    items = emptyList(),
                    counts = AutoReplyHistoryCounts(),
                    totalForFilter = 0,
                    hasMore = false,
                    isLoading = false,
                    isLoadingMore = false,
                    errorMessage = null,
                    diagnosticDetail = null
                )
            }
            withContext(Dispatchers.Main) {
                showToast("Auto-reply history log cleared.")
            }
        }
    }

    fun refreshOemCompatibilityReport() {
        viewModelScope.launch(Dispatchers.IO) {
            _oemCompatibilityReport.value = OemCompatibilityWizard.inspectDeviceCompatibility(appContext)
        }
    }

    fun openOemPermissionScreen(screenKey: String) {
        val opened = OemCompatibilityWizard.openOemScreenByKey(appContext, screenKey)
        if (!opened) {
            showToast("Could not open system screen directly. Check Android Settings.")
        }
    }

    // ── Phase 4: Hyper-Awareness, Unified Memory, Companion Brain & Simulator ──

    fun resumeLiveFromHoldOrAmbient() {
        com.jarvis.assistant.voice.SilentHoldMuteController.wakeFromTapOrPhrase(
            wakeSource = "quiet_pill_or_orb_tap",
            audioEngine = audioEngine
        )
        ConversationalHyperAwarenessEngine.onManualOrbTapResume("manual_orb_tap")
        VoiceHardwareResilienceManager.emitSubtleTickHaptic(appContext)
        showToast("Jovin is listening again.")
    }

    /**
     * Notification / floating-overlay deep link handler (`Reply to JARVIS` / `Continue`):
     * Opens directly into active Live Listening Microphone cleanly under Android 15–17 rules.
     */
    fun openDirectLiveListeningFromNotification(openerContext: String = "") {
        com.jarvis.assistant.voice.ProactiveFollowUpMicController.clearReplyNotification(appContext)
        com.jarvis.assistant.voice.ProactivePulseOverlayManager.dismiss()
        if (openerContext.isNotBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                UnifiedConversationMemory.recordProactiveHandoffTurn(
                    checkInId = "notif_${System.currentTimeMillis()}",
                    spokenText = openerContext
                )
            }
        }
        selectTab(MainTab.CALL)
        if (!_liveState.value.isActive) {
            if (permissionsHealth.value.recordAudio) {
                startLiveSession(
                    withCamera = false,
                    entryMode = SessionEntryMode.PROACTIVE_CONTINUATION
                )
            } else {
                showToast("Grant Microphone permission to reply to Jovin.")
            }
        } else {
            resumeLiveFromHoldOrAmbient()
        }
    }

    fun deleteUnifiedMemoryAtomically(entry: UnifiedMemoryEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            unifiedMemoryRepo.deleteMemoryAtomically(entry)
            scheduleDebouncedAutoBackup()
            withContext(Dispatchers.Main) {
                showToast("Memory deleted permanently.")
            }
        }
    }

    fun pinEpisodicMemoryToCore(episodicId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val pinned = unifiedMemoryRepo.pinEpisodicToCore(episodicId)
            scheduleDebouncedAutoBackup()
            withContext(Dispatchers.Main) {
                if (pinned != null) {
                    showToast("Pinned to permanent Core Memory.")
                }
            }
        }
    }

    fun clearAllEpisodicMemories() {
        viewModelScope.launch(Dispatchers.IO) {
            val count = unifiedMemoryRepo.clearAllEpisodicMemories()
            withContext(Dispatchers.Main) {
                showToast(
                    if (count > 0) "Cleared $count auto-episodic memor${if (count == 1) "y" else "ies"}."
                    else "No auto-episodic memories to clear."
                )
            }
        }
    }

    fun updatePhase4CompanionSettings(
        companionMode: AutonomousCompanionMode? = null,
        publicSpeakerGuardEnabled: Boolean? = null,
        companionIdleWindowMinutes: Int? = null,
        liveVoiceHyperAwarenessEnabled: Boolean? = null,
        thinkingPauseExtensionEnabled: Boolean? = null,
        antiSelfEchoShieldEnabled: Boolean? = null
    ) {
        autoReplyConfigRepo.updatePhase4CompanionSettings(
            companionMode = companionMode,
            publicSpeakerGuardEnabled = publicSpeakerGuardEnabled,
            companionIdleWindowMinutes = companionIdleWindowMinutes,
            liveVoiceHyperAwarenessEnabled = liveVoiceHyperAwarenessEnabled,
            thinkingPauseExtensionEnabled = thinkingPauseExtensionEnabled,
            antiSelfEchoShieldEnabled = antiSelfEchoShieldEnabled
        )
        // Proactive background heartbeat worker permanently purged.
    }

    fun resetCompanionBondToStage1() {
        viewModelScope.launch(Dispatchers.IO) {
            _bondState.value = autonomousDb.resetCompanionBondState()
            withContext(Dispatchers.Main) {
                showToast("Companion Bond reset to Stage 1 (Warm Polite Friend).")
            }
        }
    }

    fun refreshV3AffectiveDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                val db = com.jarvis.assistant.autoreply.JarvisAutonomousDatabase.getInstance(appContext)
                _bondState.value = db.getCompanionBondState()
                _affectiveState.value = db.getAffectiveState()
                _unresolvedImprintCount.value = db.getTopEmotionalImprintsForPrompt(nowMs = now, limit = 10)
                    .count { it.isUnresolvedWithin48hAt(now) }
            }
        }
    }

    fun resetEmotionState() {
        viewModelScope.launch(Dispatchers.IO) {
            _affectiveState.value = autonomousDb.resetAffectiveState()
            autoReplyConfigRepo.updatePhase4CompanionSettings(
                socialReceptivityScore = 70,
                companionBackoffUntilMs = 0L
            )
            refreshV5Diagnostics()
            withContext(Dispatchers.Main) {
                showToast("Emotion state & Social Receptivity (70) reset. Bond & memories preserved.")
            }
        }
    }

    /**
     * V5 5-Tap Hidden Developer Vault trigger on the Home JARVIS logo header.
     * In-memory unlock only — automatically re-locks after 15 minutes of inactivity or on app restart.
     */
    fun onHomeLogoTapForDevVault(nowMs: Long = System.currentTimeMillis()): Boolean {
        while (homeLogoTapTimestamps.isNotEmpty() && (nowMs - homeLogoTapTimestamps.first()) > 3_500L) {
            homeLogoTapTimestamps.removeFirst()
        }
        homeLogoTapTimestamps.addLast(nowMs)
        if (homeLogoTapTimestamps.size >= 5) {
            homeLogoTapTimestamps.clear()
            developerVaultUnlockedAtMs = nowMs
            _isDeveloperVaultUnlocked.value = true
            _activeSheet.value = ActiveModalSheet.DEVELOPER_VAULT
            refreshV3AffectiveDiagnostics()
            refreshV5Diagnostics()
            showToast("Developer Vault Unlocked")
            return true
        }
        return false
    }

    /**
     * Enforces the strict 15-minute inactivity auto-lock for the hidden Developer Vault.
     * Returns true iff the vault is currently unlocked and within its 15-minute window.
     */
    fun isDeveloperVaultSessionValid(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!_isDeveloperVaultUnlocked.value) return false
        val unlockedAt = developerVaultUnlockedAtMs
        if (unlockedAt <= 0L || (nowMs - unlockedAt) >= DEV_VAULT_AUTO_LOCK_MS) {
            _isDeveloperVaultUnlocked.value = false
            developerVaultUnlockedAtMs = 0L
            if (_activeSheet.value == ActiveModalSheet.DEVELOPER_VAULT) {
                _activeSheet.value = ActiveModalSheet.NONE
            }
            return false
        }
        return true
    }

    fun renameCompanionSafely(requestedName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = com.jarvis.assistant.hyperawareness.IdentityRenameBridge.renameCompanionSafely(
                context = appContext,
                requestedNewName = requestedName
            )
            if (res.success) {
                autoReplyConfigRepo.updateIdentity(null, null, res.newName)
                refreshV5Diagnostics()
                withContext(Dispatchers.Main) {
                    showToast("Renamed companion to ${res.newName}")
                }
            } else {
                withContext(Dispatchers.Main) {
                    showToast(res.errorReason.ifBlank { "Unable to update companion name." })
                }
            }
        }
    }

    fun updateAmbientWeatherCity(city: String) {
        autoReplyConfigRepo.updateAmbientWeatherCity(city)
        viewModelScope.launch(Dispatchers.IO) {
            com.jarvis.assistant.hyperawareness.AmbientWorldAnchorEngine.getCurrentAnchor(
                context = appContext,
                allowNetworkRefresh = city.isNotBlank() && onlineConnectivityMonitor.checkCurrentlyOnline()
            )
            refreshV5Diagnostics()
        }
        showToast(if (city.isBlank()) "Ambient anchor set to offline local clock." else "Weather city saved: ${city.trim()}")
    }

    fun updateAutoTransferActiveCallToPcOnUnlock(enabled: Boolean) {
        autoReplyConfigRepo.updateAutoTransferActiveCallToPcOnUnlock(enabled)
        com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
            .setAutoTransferActiveCallToPcOnUnlock(enabled)
        showToast(
            if (enabled) "Active calls will transfer to PC on unlock when PC Voice is ready."
            else "Active phone calls stay protected on phone."
        )
    }

    fun setSimulatedBioClockPreset(preset: com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset) {
        val nowMs = System.currentTimeMillis()
        com.jarvis.assistant.hyperawareness.JarvisBioClock.setSimulatedPreset(preset, nowMs)
        val activeBioPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(nowMs)
        com.jarvis.assistant.hyperawareness.UnifiedSoulSnapshotRepository.updateLiveBioPhase(activeBioPhase)
        _simulatedBioClockPreset.value = com.jarvis.assistant.hyperawareness.JarvisBioClock.activeSimulatedPreset(nowMs)
        if (_liveState.value.isActive) {
            val bondStageNum = bondState.value.effectiveStageAt(
                nowMs,
                autoReplyConfig.value.socialReceptivityScore
            ).stageNumber
            val cue = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                .buildContinuousSubtleProsodyCue(
                    bioClockPhase = activeBioPhase,
                    dominantDrive = affectiveState.value.dominantDrive,
                    bondStageNumber = bondStageNum
                )
            // Mid-call whisper injection disabled to avoid WS-1007; Affective Dialog handles live tone natively.
        }
        refreshV5Diagnostics()
        val label = if (preset == com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset.REAL_CLOCK_AUTO) {
            "Bio-Clock returned to Real Clock (Auto)."
        } else {
            "Simulating ${preset.chipLabel} (auto-reverts in 15m)."
        }
        showToast(label)
    }

    /**
     * Atomically cancels in-flight jobs, wipes all persisted companion state, memories, chats,
     * imprints, alarms, and caches, resetting the entire app to a spotless Day-0 Stage-1 fresh start
     * (preserving the user's Gemini API key).
     */
    fun executeCompleteFreshStartWipe() {
        cancelInFlightWorkAndClearTransientUi()
        _activeSheet.value = ActiveModalSheet.NONE
        _manualQuickGuideOpen.value = false
        _reopenSettingsAfterQuickGuide.value = false
        _settingsFocusTarget.value = com.jarvis.assistant.ui.onboarding.SettingsFocusTarget.NONE
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
                .executeCompleteFreshStartWipe(appContext)
            vault.reloadAll()
            unifiedMemoryRepo.refresh()
            _recentIncomingChats.value = emptyList()
            _autoReplyHistoryState.value = AutoReplyHistoryUiState()
            com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.resetAfterFreshStart(appContext)
            withContext(Dispatchers.Main) {
                showToast(
                    if (result.success) {
                        "Complete Day-0 Fresh Start ready (Bond 0 · Stage 1 · 0 memories)."
                    } else {
                        "Fresh-start reset completed with warnings."
                    }
                )
            }
            refreshPermissionsHealth()
            refreshV3AffectiveDiagnostics()
            refreshV5Diagnostics()
        }
    }

    fun refreshV5Diagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                val appVer = com.jarvis.assistant.BuildConfig.VERSION_NAME
                val manifest = com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.loadOrInitialize(
                    appContext,
                    currentAppVersion = appVer,
                    nowMs = now
                )
                com.jarvis.assistant.hyperawareness.UnifiedSoulSnapshotRepository.refreshFromDatabase(appContext, now)
                val cfg = autoReplyConfigRepo.currentConfig
                val activePreset = com.jarvis.assistant.hyperawareness.JarvisBioClock.activeSimulatedPreset(now)
                val remSec = com.jarvis.assistant.hyperawareness.JarvisBioClock.remainingSimulationSeconds(now)
                val anchor = com.jarvis.assistant.hyperawareness.AmbientWorldAnchorEngine.getCurrentAnchor(
                    context = appContext,
                    nowMs = now,
                    allowNetworkRefresh = false
                )
                _simulatedBioClockPreset.value = activePreset
                _v5DiagnosticsSummary.value = com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary(
                    companionName = manifest.companionName,
                    previousName = manifest.previousName,
                    creatorDisplayLabel = com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.resolveCreatorDisplayName(
                        explicitUserName = cfg.userName,
                        manifest = manifest
                    ),
                    manifestVersion = manifest.appVersionName.ifBlank { appVer },
                    evolutionLogCount = autonomousDb.getRecentSelfEvolutionMilestones(limit = 40).size,
                    opinionsCount = autonomousDb.getAllCompanionOpinions(limit = 40).size,
                    activeParkedThreadsCount = autonomousDb.getActiveParkedThreadsCount(nowMs = now),
                    friendshipChaptersCount = autonomousDb.getFriendshipChaptersCount(),
                    recentOpeningsCount = com.jarvis.assistant.hyperawareness.ZeroGreetingEngine.getRecentOpenings(appContext).size,
                    lastVocalExpressionWire = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector.lastSelectedExpressionWire,
                    simulatedBioClockPreset = activePreset,
                    simulatedBioClockRemainingSec = remSec,
                    lastV5SlotTokens = com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider.lastComposedV5TotalTokens,
                    ambientAnchorLabel = if (anchor.isOfflineClockFallback) {
                        "${anchor.dayOfWeekLabel} · ${anchor.seasonLabel} (Local Clock)"
                    } else {
                        "${anchor.cityName} · ${anchor.weatherSummary}"
                    }
                )
            }
        }
    }

    fun speakBriefingDigestAgain() {
        val digest = activeBriefingDigest.value ?: return
        speakReply(digest.spokenScript)
    }

    fun markBriefingDigestBriefed() {
        viewModelScope.launch(Dispatchers.IO) {
            ProactiveBriefingManager.markBriefed(appContext)
        }
    }

    fun dismissBriefingDigest() {
        ProactiveBriefingManager.dismissDigest()
    }

    fun triggerLive5sCompanionTest() {
        // Purged proactive companion worker test.
    }

    private data class LiveV5PromptSlots(
        val metaEvolutionLine: String = "",
        val topOpinionLine: String = "",
        val opinionGateOpen: Boolean = false,
        val parkedThreadLine: String = "",
        val patternOrChapterLine: String = "",
        val loyalPushbackHint: String = "",
        val layer6DirectiveLine: String = ""
    )

    private data class PreparedLiveSessionLaunch(
        val returnContext: ReturnContextPayload,
        val segmentIdForRun: String,
        val hubSessionIdForRun: String?,
        val newSegmentStarted: Boolean,
        val greetingDecision: GreetingDecision,
        val briefingPayload: com.jarvis.assistant.autoreply.BriefingInjectionPayload?,
        val currentBond: CompanionBondStateRecord,
        val effectiveBondStage: BondStage,
        val isStressOverride: Boolean,
        val liveV5Manifest: com.jarvis.assistant.hyperawareness.SelfIdentityManifestRecord,
        val isDay0FirstMeeting: Boolean,
        val liveAffNow: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord,
        val liveBioPhaseNow: com.jarvis.assistant.hyperawareness.BioClockPhase,
        val initialVocalDecision: com.jarvis.assistant.hyperawareness.VocalMicroExpressionDecision,
        val initialVocalCue: String,
        val systemPrompt: String,
        val declarations: org.json.JSONArray,
        val lockedVoice: String
    )

    private fun collectLiveV5PromptSlots(
        topicHint: String,
        bondState: CompanionBondStateRecord,
        affState: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord,
        manifest: com.jarvis.assistant.hyperawareness.SelfIdentityManifestRecord,
        language: AssistantLanguage,
        memoryEnabled: Boolean,
        allMemories: List<MemoryItem>,
        nowMs: Long
    ): LiveV5PromptSlots {
        val acousticSnap = com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.currentSnapshot
        val shieldActive = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(nowMs)
        val projectDetect = if (topicHint.isNotBlank()) {
            com.jarvis.assistant.hyperawareness.SelfProjectDetector.detect(topicHint, manifest.companionName)
        } else {
            com.jarvis.assistant.hyperawareness.SelfProjectDetectionResult(false)
        }
        val metaLine = if (projectDetect.triggered || manifest.hasRecentRenameBridgeAt(nowMs)) {
            runCatching {
                com.jarvis.assistant.hyperawareness.SelfProjectDetector.buildMetaEvolutionSlotLine(
                    autonomousDb,
                    manifest,
                    projectDetect,
                    nowMs
                )
            }.getOrDefault("")
        } else {
            ""
        }
        val empathyLock = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.currentState.antiFixItMode
        val opinionEval = if (topicHint.isNotBlank()) {
            runCatching {
                com.jarvis.assistant.hyperawareness.IndependentMindEngine.evaluateOpinionGate(
                    context = appContext,
                    userText = topicHint,
                    dominantDrive = affState.dominantDrive,
                    antiFixItMode = empathyLock,
                    acousticMood = acousticSnap.mood
                )
            }.getOrNull()
        } else {
            null
        }
        val parkedThread = runCatching {
            com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.getTopActiveParkedThread(appContext, nowMs)
        }.getOrNull()
        val patternLine = ""
        val pushbackRes = if (topicHint.isNotBlank()) {
            runCatching {
                com.jarvis.assistant.hyperawareness.LoyalPushbackEngine.evaluate(
                    context = appContext,
                    userText = topicHint,
                    antiFixItMode = empathyLock
                )
            }.getOrNull()
        } else {
            null
        }
        val topMemHint = if (memoryEnabled && topicHint.isNotBlank()) {
            com.jarvis.assistant.data.MemoryRecallEngine.recallTopK(
                allMemories = allMemories,
                query = topicHint,
                maxResults = 1
            ).firstOrNull()?.fact.orEmpty()
        } else {
            ""
        }
        val wave5Arb = if (topicHint.isNotBlank()) {
            runCatching {
                com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator.arbitrateCasualTurn(
                    context = appContext,
                    userText = topicHint,
                    recalledMemorySnippet = topMemHint,
                    language = language,
                    acousticStress = com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.inferAcousticStress(acousticSnap),
                    hurtScore = affState.hurtScore,
                    sadnessLockActive = affState.dominantDrive == com.jarvis.assistant.hyperawareness.DominantInternalDrive.DEEP_EMPATHY,
                    dominantDrive = affState.dominantDrive,
                    antiFixItMode = empathyLock,
                    wingmanShieldActive = shieldActive,
                    nowMs = nowMs
                )
            }.getOrNull()
        } else {
            null
        }
        val layer6Line = wave5Arb?.let { arb ->
            if (arb.selectedQuirkSlot != "NONE") {
                com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer.sanitize(arb.directive)
            } else {
                ""
            }
        }.orEmpty()
        return LiveV5PromptSlots(
            metaEvolutionLine = metaLine,
            topOpinionLine = opinionEval?.promptLine.orEmpty(),
            opinionGateOpen = opinionEval?.gateOpen == true,
            parkedThreadLine = parkedThread?.topicSummary.orEmpty(),
            patternOrChapterLine = patternLine,
            loyalPushbackHint = pushbackRes?.promptHint.orEmpty(),
            layer6DirectiveLine = layer6Line
        )
    }

    private fun scheduleDebouncedLiveTurnPipeline(finalCandidate: String) {
        val trimmed = finalCandidate.trim()
        if (trimmed.isEmpty()) return
        pendingLiveTurnTextRef.set(trimmed)
        liveTurnPipelineJob?.cancel()
        liveTurnPipelineJob = livePostTurnScope.launch {
            kotlinx.coroutines.delay(LIVE_TURN_PIPELINE_DEBOUNCE_MS)
            val textToProcess = pendingLiveTurnTextRef.getAndSet(null) ?: return@launch
            runFinalizedLiveUserTurnPipeline(textToProcess)
        }
    }

    private fun flushPendingLiveTurnPipelineIfQueued() {
        val queued = pendingLiveTurnTextRef.getAndSet(null) ?: return
        liveTurnPipelineJob?.cancel()
        livePostTurnScope.launch {
            runFinalizedLiveUserTurnPipeline(queued)
        }
    }

    private suspend fun runFinalizedLiveUserTurnPipeline(rawFinalText: String) {
        val cleanText = rawFinalText.trim()
        if (cleanText.isEmpty() || _liveState.value.isIncognitoLive) return
        if (cleanText.startsWith("[INTERNAL_CONTEXT_DO_NOT_READ_ALOUD]", ignoreCase = true)) return
        if (!com.jarvis.assistant.voice.SpeechConfidenceFilter.shouldAdmitUserTranscript(
                text = cleanText,
                mediaActive = JarvisLiveForegroundService.mediaCoexistListening
            )
        ) {
            return
        }

        val liveNowMs = System.currentTimeMillis()
        val currentSettings = settings.value
        val cfg = autoReplyConfig.value

        runCatching {
            UnifiedConversationMemory.recordTurn(
                surface = UnifiedDialogueSurface.LIVE_VOICE,
                role = UnifiedDialogueRole.USER,
                rawText = cleanText,
                contextForBondEvolution = appContext
            )
        }.onFailure { err ->
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "LiveUnifiedMemory",
                message = "User memory turn record failed",
                throwable = err
            )
        }

        // 1. Live Language Resolution & Auto-Persist Switch
        val langBefore = currentSettings.language
        val liveLangResolution = com.jarvis.assistant.hyperawareness.LanguageSoulEngine.resolveForTurn(
            userText = cleanText,
            configuredMode = currentSettings.languageMode,
            currentRegister = langBefore
        )
        val liveActiveRegister = liveLangResolution.activeRegister
        if (liveActiveRegister != langBefore || liveLangResolution.switchedExplicitly) {
            val targetMode = if (currentSettings.languageMode.isStrictLock) {
                com.jarvis.assistant.data.LanguageMode.fromLegacyLanguage(liveActiveRegister)
            } else {
                currentSettings.languageMode
            }
            settingsStore.update {
                it.copy(language = liveActiveRegister, languageMode = targetMode)
            }
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveLanguageSwitch()
        }

        // 7. Live Unified Timeline User Turn Append
        runCatching {
            com.jarvis.assistant.memory.UnifiedTimelineRepository.getInstance(appContext).appendEvent(
                com.jarvis.assistant.memory.TimelineEventRecord(
                    surface = "LIVE_VOICE",
                    role = "user",
                    content = cleanText,
                    languageRegister = liveActiveRegister.name,
                    createdAtMs = liveNowMs
                )
            )
        }.onFailure { err ->
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "LiveTimeline",
                message = "Live timeline user append failed",
                throwable = err
            )
        }

        if (ProactiveBriefingManager.isBriefingQueryIntent(cleanText)) {
            runCatching {
                ProactiveBriefingManager.buildAndPublishBriefing(
                    context = appContext,
                    triggerLabel = "Requested Catch-Up",
                    allowEvenIfArbitratorBusy = true
                )
            }.onFailure { err ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "LiveBriefing",
                    message = "Live briefing build failed",
                    throwable = err
                )
            }
        }

        runCatching {
            val liveBond = autonomousDb.getCompanionBondState().also { _bondState.value = it }
            val liveAcousticSnapshot = com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.currentSnapshot
            val recentImprints = runCatching { autonomousDb.getAllEmotionalImprints(limit = 4) }.getOrDefault(emptyList())
            val activeArcs = runCatching { autonomousDb.getActiveStoryArcs(nowMs = liveNowMs, limit = 4) }.getOrDefault(emptyList())
            val liveSubtext = com.jarvis.assistant.hyperawareness.SubtextContradictionEngine.evaluate(
                userText = cleanText,
                acousticSnapshot = liveAcousticSnapshot,
                emotionalImprints = recentImprints,
                activeStoryArcs = activeArcs,
                nowMs = liveNowMs
            )
            val liveUpdatedAff = runCatching {
                autonomousDb.getAffectiveState().also { _affectiveState.value = it }
            }.getOrDefault(affectiveState.value)
            val liveEmpathy = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.evaluate(
                userText = cleanText,
                dominantDrive = liveUpdatedAff.dominantDrive,
                subtext = liveSubtext,
                acousticMood = liveAcousticSnapshot.mood,
                nowMs = liveNowMs
            )
            val liveManifest = com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository
                .loadOrInitialize(appContext, nowMs = liveNowMs)
            val liveProjectDetect = com.jarvis.assistant.hyperawareness.SelfProjectDetector.detect(
                cleanText,
                liveManifest.companionName
            )
            val liveOpinionEval = runCatching {
                com.jarvis.assistant.hyperawareness.IndependentMindEngine.evaluateOpinionGate(
                    context = appContext,
                    userText = cleanText,
                    dominantDrive = liveUpdatedAff.dominantDrive,
                    antiFixItMode = liveEmpathy.antiFixItMode,
                    acousticMood = liveAcousticSnapshot.mood
                )
            }.getOrNull()
            val livePushback = com.jarvis.assistant.hyperawareness.LoyalPushbackEngine.evaluate(
                context = appContext,
                userText = cleanText,
                antiFixItMode = liveEmpathy.antiFixItMode
            )

            // 6. Parked Threads Park + Topic Match Resume
            val prevLiveTopic = lastUserLiveTopicForParking
            if (prevLiveTopic.isNotBlank()) {
                com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.maybeParkPreviousThread(
                    context = appContext,
                    previousTopicText = prevLiveTopic,
                    currentUserText = cleanText,
                    nowMs = liveNowMs
                )
            }
            lastUserLiveTopicForParking = cleanText.take(180)
            val liveParkedThread = runCatching {
                com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.getTopActiveParkedThread(
                    appContext,
                    liveNowMs
                )
            }.getOrNull()
            if (liveParkedThread != null) {
                val parkedWords = liveParkedThread.topicSummary.lowercase(java.util.Locale.ROOT)
                    .split(Regex("\\s+"))
                    .filter { it.length >= 4 }
                if (parkedWords.any { kw -> cleanText.contains(kw, ignoreCase = true) }) {
                    runCatching {
                        com.jarvis.assistant.hyperawareness.ParkedThreadsEngine.markThreadResumed(
                            appContext,
                            liveParkedThread.id
                        )
                    }
                }
            }

            val liveMoodOutcome = com.jarvis.assistant.hyperawareness.MoodContagionEngine.observeTurnAndAlignIfSustained(
                context = appContext,
                userText = cleanText,
                acousticMood = liveAcousticSnapshot.mood,
                nowMs = liveNowMs
            )
            if (liveMoodOutcome.aligned) {
                runCatching {
                    _affectiveState.value = autonomousDb.getAffectiveState()
                }
            }
            runCatching {
                val styleKey = if (liveEmpathy.antiFixItMode || liveSubtext.contradictionDetected) "warmth" else "humor"
                val positiveSignal = !liveBond.isActualStressOverrideActiveAt(liveNowMs) && cleanText.length >= 8
                com.jarvis.assistant.hyperawareness.AntiFatigueCalibrator.recordEngagementSignal(
                    context = appContext,
                    styleKey = styleKey,
                    positiveEngagement = positiveSignal,
                    nowMs = liveNowMs
                )
            }
            val liveStage = liveBond.effectiveStageAt(liveNowMs, cfg.socialReceptivityScore)
            val liveBioPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(liveNowMs)
            val vocalDecision = com.jarvis.assistant.hyperawareness.NativeVocalMicroExpressionDirector
                .selectMicroExpression(
                    userText = cleanText,
                    affectiveState = liveUpdatedAff,
                    acousticMood = liveAcousticSnapshot.mood,
                    dominantDrive = liveUpdatedAff.dominantDrive,
                    bondStageNumber = liveStage.stageNumber,
                    antiFixItMode = liveEmpathy.antiFixItMode,
                    subtextContradictionDetected = liveSubtext.contradictionDetected,
                    isBackgroundEphemeralAudio = false,
                    nowMillis = liveNowMs
                )
            val shieldActiveNow = com.jarvis.assistant.hyperawareness.SocialContextShield.isActive(liveNowMs)
            val livePriorityActive = !JarvisGlobalArbitrator.isClearForCompanion().first &&
                JarvisGlobalArbitrator.state.value.activeTier != ArbitratorPriorityTier.P2_LIVE_VOICE_DIRECT
            val fatigueCareBoost = if (com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine.isFatigueCareActive(liveNowMs)) 0.72f else 0.0f
            val liveStressScore = maxOf(
                com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.inferAcousticStress(liveAcousticSnapshot),
                fatigueCareBoost
            )
            com.jarvis.assistant.hyperawareness.AbsenceAwarenessEngine.recordUserInteractionTimestamp(appContext, liveNowMs)
            val arcPlan = com.jarvis.assistant.hyperawareness.AffectiveSignalHelpers.planBaselineTurnArc(
                userText = cleanText,
                affectiveState = liveUpdatedAff,
                acousticMood = liveAcousticSnapshot.mood,
                acousticStress = liveStressScore,
                dominantDrive = liveUpdatedAff.dominantDrive,
                wingmanShieldActive = shieldActiveNow,
                isPriorityP1ToP3Active = livePriorityActive
            )
            val liveCareResult = com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine
                .recordScreenActivityAndEvaluateCare(
                    context = appContext,
                    isScreenOrPcActive = true,
                    nowMillis = liveNowMs,
                    wingmanShieldActive = shieldActiveNow,
                    sadnessLockActive = arcPlan.sadnessEmpathyLock,
                    language = liveActiveRegister
                )
            com.jarvis.assistant.hyperawareness.RealTimePsychePulse.onTurnAffectiveUpdate(
                affectiveState = liveUpdatedAff,
                sadnessLockActive = arcPlan.sadnessEmpathyLock,
                targetValenceNorm = arcPlan.beats.firstOrNull()?.valence,
                targetArousalNorm = arcPlan.beats.firstOrNull()?.arousal,
                targetDominanceNorm = arcPlan.beats.firstOrNull()?.dominance,
                nowMs = liveNowMs
            )
            val matrixDecision = com.jarvis.assistant.hyperawareness.MicroMacroAffectMatrix.evaluate(
                arcPlan = arcPlan,
                affectiveState = liveUpdatedAff,
                bondState = liveBond,
                subtextDetected = liveSubtext.contradictionDetected,
                acousticStress = liveStressScore,
                isStoryListeningTurn = cleanText.split(Regex("\\s+")).size >= 14,
                wingmanShieldActive = shieldActiveNow
            )
            val prosodyPlan = com.jarvis.assistant.hyperawareness.ProsodySculptor.sculpt(
                arcPlan = arcPlan,
                matrixDecision = matrixDecision,
                affectiveState = liveUpdatedAff,
                acousticStress = liveStressScore,
                wingmanShieldActive = shieldActiveNow,
                isStorySharingTurn = cleanText.split(Regex("\\s+")).size >= 14,
                isPriorityP1ToP3Active = livePriorityActive,
                bondStageNumber = liveStage.stageNumber
            )
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveNeuroTurnUpdate()

            // 3. Layer 7 Online Ritual Extraction + Fact/Preference/StoryArc Capture
            var learnedCount = 0
            val ritualRes = runCatching {
                com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine.extractSpokenRitualOnline(
                    context = appContext,
                    userText = cleanText,
                    apiKey = currentSettings.geminiApiKey,
                    nowMs = liveNowMs
                )
            }.onFailure { err ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    component = "LiveLayer7Ritual",
                    message = "Layer 7 ritual extraction failed",
                    throwable = err
                )
            }.getOrNull()
            if (ritualRes?.handled == true) {
                learnedCount++
            }
            if (isCleanLearnableLiveUtterance(cleanText)) {
                val storyArcUpdated = runCatching {
                    com.jarvis.assistant.hyperawareness.StoryArcAndRhythmEngine.observeTurnForStoryArc(
                        db = autonomousDb,
                        userText = cleanText,
                        nowMs = liveNowMs
                    )
                }.onFailure { err ->
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        component = "LiveStoryArc",
                        message = "StoryArc observation failed",
                        throwable = err
                    )
                }.getOrNull()
                if (storyArcUpdated != null) {
                    learnedCount++
                }
                if (runCatching { extractAndRecordLiveTastePreference(cleanText, liveNowMs) }
                        .onFailure { err ->
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                component = "LiveTaste",
                                message = "Taste capture failed",
                                throwable = err
                            )
                        }.getOrDefault(false)
                ) {
                    learnedCount++
                }
                if (runCatching { captureSalientEpisodicHintIfWarranted(cleanText) }
                        .onFailure { err ->
                            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                                component = "LiveEpisodicMemory",
                                message = "Episodic capture failed",
                                throwable = err
                            )
                        }.getOrDefault(false)
                ) {
                    learnedCount++
                }
            }
            if (learnedCount > 0) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveMemoryLearned(learnedCount)
            }

            // 4. Layer 6 Turn Arbitrator (Self-Correction, TOT Recall, Friendly Bets)
            val topLiveMemHint = if (currentSettings.memoryEnabled) {
                com.jarvis.assistant.data.MemoryRecallEngine.recallTopK(
                    allMemories = memories.value,
                    query = cleanText,
                    maxResults = 1
                ).firstOrNull()?.fact.orEmpty()
            } else {
                ""
            }
            val wave5Arb = com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator.arbitrateCasualTurn(
                context = appContext,
                userText = cleanText,
                recalledMemorySnippet = topLiveMemHint,
                language = liveActiveRegister,
                acousticStress = liveStressScore,
                hurtScore = liveUpdatedAff.hurtScore,
                sadnessLockActive = arcPlan.sadnessEmpathyLock,
                dominantDrive = liveUpdatedAff.dominantDrive,
                antiFixItMode = liveEmpathy.antiFixItMode,
                wingmanShieldActive = shieldActiveNow,
                isPriorityP1ToP3Active = livePriorityActive,
                nowMs = liveNowMs
            )
            val wave5Candidates = com.jarvis.assistant.hyperawareness.Layer6TurnArbitrator
                .buildWave5ContextCandidates(wave5Arb)

            // 5. Curiosity Engine Evaluation
            val liveCuriosity = runCatching {
                com.jarvis.assistant.hyperawareness.CuriosityEngine.evaluateTurn(
                    context = appContext,
                    userText = cleanText,
                    register = liveActiveRegister,
                    isCommandOrPcExecution = false,
                    isQuietModeActive = com.jarvis.assistant.hyperawareness.QuietCoWorkingMode.isActive,
                    isWingmanShieldActive = shieldActiveNow,
                    nowMs = liveNowMs
                )
            }.getOrNull()
            val curiosityHint = liveCuriosity?.let {
                com.jarvis.assistant.hyperawareness.CuriosityEngine.buildPromptHint(it)
            }.orEmpty()

            val rawLegacyFeelingHint = ""
            val legacyFeelingHint = com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer.sanitize(rawLegacyFeelingHint)
            val combinedSparkHint = listOf(legacyFeelingHint, curiosityHint)
                .filter { it.isNotBlank() }
                .joinToString(" | ")
            val wave4Candidates = com.jarvis.assistant.hyperawareness.UnifiedAmbientFusionEngine
                .buildWave4ContextCandidates(
                    careResult = liveCareResult,
                    nowMillis = liveNowMs
                )

            val orchestrated = com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator.composeLiveWhisper(
                arcPlan = arcPlan,
                matrixDecision = matrixDecision,
                prosodyPlan = prosodyPlan,
                wingmanShieldActive = shieldActiveNow,
                isPriorityP1ToP3Active = livePriorityActive,
                acousticStress = liveStressScore,
                optionalSparkHint = combinedSparkHint,
                extraCandidates = wave4Candidates + wave5Candidates + com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine.buildWave6ContextCandidates(
                    context = appContext,
                    shieldContext = com.jarvis.assistant.hyperawareness.Layer7ShieldContext(
                        callActive = runCatching {
                            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                            am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION || am?.mode == AudioManager.MODE_RINGTONE
                        }.getOrDefault(false),
                        phoneAudioBusy = runCatching {
                            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                            am?.isMusicActive == true
                        }.getOrDefault(false),
                        wingmanShieldActive = shieldActiveNow,
                        sadnessLockActive = arcPlan.sadnessEmpathyLock,
                        hurtScore = liveUpdatedAff.hurtScore,
                        acousticStress = liveStressScore
                    ),
                    nowMs = liveNowMs
                )
            )
            if (orchestrated.whisperText.isNotBlank() && _liveState.value.isActive) {
                com.jarvis.assistant.hyperawareness.ContextBudgetOrchestrator
                    .dispatchLiveWhisperIfIdle(liveClient, orchestrated)
            }

            // 7. PC One-Soul Vault Sync (Wave 5 coalesced 1.5s live delta push)
            runCatching {
                com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                    .scheduleLiveDeltaPush(immediate = false)
            }
            if (zeroTouchPcTunnel.snapshot.value.isConnected) {
                runCatching {
                    val soulPayload = com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge
                        .exportOneSoulSyncJson(appContext)
                        .toString()
                    if (zeroTouchPcTunnel.sendOneSoulSync(soulPayload)) {
                        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordLiveVaultSync()
                    }
                }
            }

            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.updateLastTurn { cur ->
                cur.copy(
                    timestampMs = liveNowMs,
                    surface = "LIVE_VOICE",
                    bondScore = liveBond.bondScore,
                    bondStageNumber = liveStage.stageNumber,
                    valence = liveUpdatedAff.valence,
                    arousal = liveUpdatedAff.arousal,
                    attachment = liveUpdatedAff.attachment,
                    hurtScore = liveUpdatedAff.hurtScore,
                    socialReceptivity = cfg.socialReceptivityScore,
                    dominantDrive = liveUpdatedAff.dominantDrive.wireValue,
                    bioClockPhase = liveBioPhase.wireValue,
                    vocalExpressionWire = vocalDecision.expression?.wireValue ?: "SUBTLE_PROSODY",
                    vocalCueSummary = vocalDecision.voiceOnlyCue,
                    continuousProsodyActive = vocalDecision.expression == null && vocalDecision.voiceOnlyCue.isNotBlank(),
                    subtextFlag = liveSubtext.flagWire,
                    antiFixItActive = liveEmpathy.antiFixItMode,
                    wingmanShieldActive = shieldActiveNow,
                    visualCoPresenceActive = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.active ||
                        _liveState.value.screenVisionActive ||
                        _liveState.value.cameraVisionActive ||
                        com.jarvis.assistant.JarvisScreenShareService.isRunning(),
                    soulPromptTokens = UnifiedJarvisSoulProvider.lastComposedV5TotalTokens,
                    sadnessEmpathyLockActive = arcPlan.sadnessEmpathyLock,
                    witGain = prosodyPlan.witGain,
                    stillnessGear = matrixDecision.stillnessGear.wireValue,
                    orchestratedWhisperTokens = orchestrated.estimatedTokens
                )
            }
            refreshV5Diagnostics()
        }.onFailure { err ->
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                component = "LiveVoiceTurnPipeline",
                message = err.message ?: "Live turn pipeline evaluation failed",
                throwable = err
            )
        }
    }

    private fun isCleanLearnableLiveUtterance(cleanText: String): Boolean {
        if (cleanText.length < 8) return false
        val words = cleanText.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size < 2) return false
        if (cleanText.count { it.isLetterOrDigit() } < 6) return false
        if (!com.jarvis.assistant.voice.LiveTranscriptSanitizer.isMemoryWorthyText(cleanText, minCleanLength = 6)) {
            return false
        }
        // Guard against random corrupted foreign-script ASR hallucinations outside Latin/Devanagari/Bengali
        val unexpectedForeignLetters = cleanText.count { ch ->
            ch.isLetter() &&
                ch !in 'A'..'Z' &&
                ch !in 'a'..'z' &&
                ch !in '\u0900'..'\u097F' &&
                ch !in '\u0980'..'\u09FF'
        }
        if (unexpectedForeignLetters > 2) return false
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(cleanText)) return false
        if (com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanText)) return false
        return true
    }

    private fun extractAndRecordLiveTastePreference(cleanText: String, nowMs: Long): Boolean {
        val lower = cleanText.lowercase(java.util.Locale.ROOT)
        if (Regex("\\b(?:majak|mazak|joking|just kidding|hypothetical|suppose|what if|kidding|prank)\\b").containsMatchIn(lower)) {
            return false
        }
        val match = Regex(
            "(?:\\b(?:my\\s+(?:fav|favorite|favourite)\\s+(?:song|music|drink|food|movie|game|show|artist)\\s+(?:is|hai)|i\\s+(?:really\\s+like|love|prefer)|mera\\s+(?:favorite|favourite|pasandida)\\s+\\w+\\s+(?:hai|is)|amar\\s+priyo\\s+\\w+\\s+(?:holo|hochhe|ache))\\s+([^.,!?]{3,60}))",
            RegexOption.IGNORE_CASE
        ).find(cleanText) ?: return false
        val label = match.groupValues.getOrNull(1)?.trim().orEmpty()
        if (label.length < 3 ||
            com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository.containsBlockedPrivateSecret(label)
        ) {
            return false
        }
        val category = when {
            lower.contains("song") || lower.contains("music") || lower.contains("gaana") -> "music"
            lower.contains("chai") || lower.contains("coffee") || lower.contains("food") || lower.contains("drink") -> "food_drink"
            lower.contains("movie") || lower.contains("film") || lower.contains("show") || lower.contains("game") -> "entertainment"
            else -> "general"
        }
        val saved = runCatching {
            com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine.recordTastePreference(
                context = appContext,
                category = category,
                itemLabel = label,
                contextTag = "live_voice",
                isCoreFavorite = lower.contains("favorite") || lower.contains("favourite") || lower.contains("priyo"),
                nowMs = nowMs
            )
        }.getOrNull()
        return saved != null
    }

    private fun captureSalientEpisodicHintIfWarranted(cleanText: String): Boolean {
        if (!isCleanLearnableLiveUtterance(cleanText)) return false
        val lower = cleanText.lowercase(java.util.Locale.ROOT)
        val category = when {
            Regex("\\b(?:project|build|exam|interview|coding|app|startup|thesis|internship)\\b").containsMatchIn(lower) ->
                EpisodicMemoryCategory.PROJECT_HOBBY
            Regex("\\b(?:tired|stressed|excited|thak gaya|khush|mon kharap|tension)\\b").containsMatchIn(lower) ->
                EpisodicMemoryCategory.MOOD_ENERGY
            Regex("\\b(?:i like|i love|favorite|favourite|pasand|priyo|prefer)\\b").containsMatchIn(lower) ->
                EpisodicMemoryCategory.PREFERENCE
            Regex("\\b(?:yaad rakhna|remember|mone rekho|my name is|mera naam|amar naam|i live in|rehta hoon|i work at|mera dost|amar bondhu|my friend|my brother|my sister|girlfriend|wife)\\b").containsMatchIn(lower) ->
                EpisodicMemoryCategory.PERSONAL_LIFE
            else -> return false
        }
        val normNew = com.jarvis.assistant.hyperawareness.MemoryTopicHasher.normalizeFactKey(cleanText.take(180))
        if (normNew.isBlank()) return false
        val alreadyStored = unifiedMemoryRepo.unifiedMemories.value.any {
            com.jarvis.assistant.hyperawareness.MemoryTopicHasher.normalizeFactKey(it.fact) == normNew
        }
        if (alreadyStored) return false

        val tone = when {
            lower.contains("stressed") || lower.contains("tension") -> EpisodicEmotionalTone.STRESSED
            lower.contains("tired") || lower.contains("thak") -> EpisodicEmotionalTone.TIRED
            lower.contains("excited") || lower.contains("khush") -> EpisodicEmotionalTone.EXCITED
            else -> EpisodicEmotionalTone.NEUTRAL
        }
        val captured = unifiedMemoryRepo.captureEpisodicMemory(
            factSummary = cleanText.take(180),
            category = category,
            emotionalTone = tone,
            salienceScore = 0.78f,
            sourceType = EpisodicSourceType.DIRECT_CHAT,
            rawTranscriptForPrivacyCheck = cleanText
        )
        return captured != null
    }

    private fun handleV65ConversationalIntentAsync(utterance: String) {
        val parsed = com.jarvis.assistant.sentinel.SentinelAndStudioIntentRouter.parse(utterance)
        if (parsed.action == com.jarvis.assistant.sentinel.V65IntentAction.NONE) return
        viewModelScope.launch(Dispatchers.IO) {
            when (parsed.action) {
                com.jarvis.assistant.sentinel.V65IntentAction.ARM_SENTINEL -> {
                    com.jarvis.assistant.sentinel.SentinelGuardService.armSentinel(appContext)
                    com.jarvis.assistant.sentinel.SentinelGuardService.startServiceAction(
                        appContext,
                        com.jarvis.assistant.sentinel.SentinelGuardService.ACTION_ARM_SENTINEL
                    )
                    showToast("Smart Phone Guards armed.")
                }
                com.jarvis.assistant.sentinel.V65IntentAction.DISARM_SENTINEL -> {
                    val res = com.jarvis.assistant.sentinel.SentinelGuardService.attemptDisarm(appContext)
                    com.jarvis.assistant.sentinel.SentinelGuardService.startServiceAction(
                        appContext,
                        com.jarvis.assistant.sentinel.SentinelGuardService.ACTION_STOP_ALL_IF_IDLE
                    )
                    showToast(res.message)
                }
                com.jarvis.assistant.sentinel.V65IntentAction.STUDIO_EDIT_PPT -> {
                    val activeDeckId = com.jarvis.assistant.studio.ExecutiveStudioController.activeDeckId()
                    if (!activeDeckId.isNullOrBlank()) {
                        val edits = org.json.JSONObject()
                        parsed.requestedTheme?.let { edits.put("theme", it) }
                        if (parsed.requestedSlideIndex != null && parsed.requestedChartType != null) {
                            edits.put(
                                "slide_updates",
                                org.json.JSONArray().put(
                                    org.json.JSONObject()
                                        .put("slide_index", parsed.requestedSlideIndex)
                                        .put("layout", "chart_slide")
                                        .put("chart_type", parsed.requestedChartType)
                                )
                            )
                        }
                        if (edits.length() > 0) {
                            val (_, msg) = com.jarvis.assistant.studio.ExecutiveStudioController.editPresentation(
                                context = appContext,
                                deckId = activeDeckId,
                                edits = edits
                            )
                            showToast(msg)
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    override fun onCleared() {
        liveSessionLaunchJob?.cancel()
        liveTurnPipelineJob?.cancel()
        live5sTestJob?.cancel()
        ConversationalHyperAwarenessEngine.setImmediateCallbacks(null, null)
        flushPendingDeleteImmediately()
        stopBackgroundVoiceStandby(keepAlive = false)
        screenVisionController.detach()
        onlineConnectivityMonitor.release()
        PcTunnelBackgroundGuardian.unregisterNetworkCallback(appContext)
        stopLiveSession()
        livePostTurnScope.cancel()
        cameraVisionController.unbind()
        super.onCleared()
    }

    companion object {
        private const val UNDO_DELETE_WINDOW_MS = 4_000L
        private const val VOICE_CONTINUITY_WINDOW_MS = 15L * 60L * 1000L
        private const val LIVE_TURN_PIPELINE_DEBOUNCE_MS = 550L
        const val DEV_VAULT_AUTO_LOCK_MS = 15L * 60L * 1000L
    }
}
