import React, {
  useState,
  useEffect,
  useRef,
  useCallback,
  useMemo,
  lazy,
  Suspense,
  Component,
  type ReactNode,
} from 'react';
import { AnimatePresence, MotionConfig, motion } from 'motion/react';
import {
  Settings,
  History,
  RefreshCw,
  AlertTriangle,
  Brain,
  Users,
  Sun,
  Moon,
  Loader2,
  UserCheck,
  X,
} from 'lucide-react';
import type {
  ActiveTimerItem,
  AppSettings,
  AssistantLanguage,
  AutomationLogEntry,
  ChatContentPart,
  ChatContentTurn,
  ChatMediaAttachment,
  ChatSessionMode,
  ChatSessionRecord,
  GroundingSource,
  MemoryCategory,
  MemoryItem,
  Message,
  PendingSessionDelete,
  ToolCallItem,
  VoiceEngineType,
} from './types';
import {
  haptics,
  installGlobalButtonHaptics,
  isHapticsEnabled,
  setHapticsEnabled,
} from './lib/haptics';
import { getCustomApiKey } from './lib/apiConfig';
import { uploadVideoToGeminiFiles } from './lib/directGemini';
import {
  createAttachmentFromCameraBase64,
  MAX_ATTACHMENTS_PER_MESSAGE,
  prepareMediaFiles,
  revokeAttachmentPreview,
} from './lib/mediaAttachments';
import {
  executeAutomationAction,
  executeBridgeCommand,
  formatActionDisplayLabel,
  getActionVerificationMode,
  getAutomationTier,
  getLastRetryableAction,
  isSensitiveBridgeAction,
  isVoiceOrChatRetryCommand,
  loadNativePersistentBackup,
  normalizeActionVerificationMode,
  saveNativePersistentBackup,
  setActionVerificationMode,
  testLocalBridgeHealth,
  fetchBridgeHardwareStats,
  getBridgeUrl,
  getBridgeToken,
  evaluateVoiceOverrideCommand,
  parseOutboundCallCommand,
  startOutboundAutonomousAiCall,
  syncNativeCloudRuntimeConfig,
  tryResolvePendingCallDisambiguation,
  subscribeJarvisPhoneUserTakeover,
  subscribeJarvisPhoneAiHandover,
  subscribeNativeCallEnded,
  type BridgeHealthResult,
  type BridgeHardwareStats,
  type JarvisPhoneUserTakeoverEvent,
} from './lib/automationBridge';
import { LiveAutonomousCallHud } from './components/LiveAutonomousCallHud';
import { isNativeApp } from './lib/apiConfig';
import {
  addManualMemory,
  appendConversationLedgerEntry,
  buildConversationTimelinePromptBlock,
  buildMemoryPromptBlock,
  clearMemoryBank,
  deleteMemoryById,
  evaluateLiveLearningTurn,
  evaluateThrottledLearningTurn,
  extractInstantNameCandidate,
  extractInstantRememberCandidate,
  extractUserNameFromMemories,
  loadConversationLedger,
  loadMemories,
  mergeLearnedMemories,
  subscribeMemoryBankChanges,
  updateMemoryById,
  type ConversationLedgerEntry,
  type ConversationMode,
} from './lib/memoryBank';
import {
  STORAGE_NAVIGATION_GUIDES_KEY,
  buildNavigationGuidesPromptBlock,
  clearAllNavigationGuides,
  deleteNavigationGuideById,
  loadNavigationGuides,
  subscribeNavigationGuides,
  updateNavigationGuideById,
  upsertNavigationGuide,
} from './lib/navigationGuides';
import { buildBackupBundleAsync } from './components/DataBackupRestoreCard';
import type { NavigationGuide } from './types';
import {
  appendTurnToSession,
  clearAllChatHistory,
  createSession,
  createSessionUuid,
  deleteAllUnpinnedSessions,
  deleteSessionCascade,
  getSavedActiveSessionId,
  initChatHistoryVault,
  listSessions,
  loadSessionMessages,
  renameSession,
  revokeAllHydratedUrls,
  revokeHydratedUrlsForSession,
  saveActiveSessionId,
  searchSessions,
  syncSessionMessages,
  togglePinSession,
  type ChatSessionSearchHit,
} from './lib/chatHistoryVault';
import { refineSessionTitleWithGemini } from './lib/sessionTitleGenerator';
import {
  BulkClearHistoryModal,
  HistoryDrawer,
  UndoDeleteSnackbar,
  type BulkClearMode,
} from './components/HistoryDrawer';
import {
  checkPiperModelCached,
  downloadPiperVoiceModel,
  warmupOfflinePiperEngine,
} from './lib/piperTts';
import { getMicNoiseFilterLevel } from './lib/liveAudioEngine';
import { setNativeMicNoiseFilterLevel } from './lib/automationBridge';
import { playWakeAcknowledgementTone } from './lib/soundEffects';
import {
  ChatApiError,
  createStreamingSpeechSession,
  extractLearnedMemories,
  streamChat,
  speakReply,
  stopSpokenReply,
  type StreamingSpeechSession,
} from './services/jarvisApi';
import { useOnlineStatus } from './hooks/useOnlineStatus';
import {
  useSpeechDictation,
  type SpeechDictationMeta,
} from './hooks/useSpeechDictation';
import {
  INTRO_SKIP_RELOAD_SESSION_KEY,
  useNativeAndroid,
} from './hooks/useNativeAndroid';
import { useTheme } from './hooks/useTheme';
import { useViewport } from './hooks/useViewport';
import {
  formatAcousticVerifyTag,
  isAffirmativeConfirmationUtterance,
  isSensitiveVoiceToolCall,
} from './lib/speechConfidence';
import { JarvisMark } from './components/JarvisMark';
import { JarvisLaunchIntro } from './components/JarvisLaunchIntro';
import { VoiceHub, type LaunchIntroPhase, type SuggestionItem } from './components/VoiceHub';
import { ChatWorkspace, type AttachmentNotice } from './components/ChatWorkspace';
import { ActiveTimersBar } from './components/ActiveTimersBar';
import { MobileBottomSheet, type OriginRect } from './components/MobileBottomSheet';
import { PWAInstallButton } from './components/PWAInstallButton';
import { OfflineIndicator } from './components/OfflineIndicator';
import { GlassCottonDock, type DockTabId } from './components/GlassCottonDock';
import { DesktopSidebar, type DesktopStageId } from './components/DesktopSidebar';
import {
  IconCpuChip,
  IconGpuCore,
  IconRamModule,
  IconPanelDrawer,
  IconHistoryClock,
  IconReminderBell,
} from './components/DesktopIcons';
import {
  ReminderAlertOverlay,
  ReminderNotificationBell,
} from './components/ReminderAlertOverlay';
import {
  formatReminderCountdown,
  formatReminderLocalTime,
  loadReminders,
  subscribeReminders,
  type ReminderItem,
  type ReminderListFilter,
} from './lib/reminderStore';
import { configureReminderAlertHooks } from './lib/reminderAlertManager';
import {
  registerOpenRemindersHandler,
  startReminderScheduler,
  stopReminderScheduler,
} from './lib/reminderScheduler';
import type { LiveVoiceBackgroundSnapshot } from './components/LiveVoiceMode';
import {
  ASSISTANT_LANGUAGE_META,
  detectLanguageSwitchCommand,
  getLockedAssistantLanguage,
  normalizeAssistantLanguage,
  setLockedAssistantLanguage,
  subscribeAssistantLanguage,
} from './lib/assistantPersonality';
import { App as CapApp } from '@capacitor/app';
import {
  flushPendingIssuesToExternalNotes,
  getPendingNotesIssueCount,
  recordDiagnosticEvent,
  setDiagnosticViewContext,
} from './lib/diagnosticCollector';

// Lazy-loaded heavy overlays & settings cards so startup stays fast and low-memory
const LazyLiveVoiceMode = lazy(() =>
  import('./components/LiveVoiceMode').then((m) => ({ default: m.LiveVoiceMode }))
);
const LazyLiveVisionMode = lazy(() =>
  import('./components/LiveVisionMode').then((m) => ({ default: m.LiveVisionMode }))
);
const LazySettingsSheetContent = lazy(() => import('./components/SettingsSheetContent'));
const LazyGoogleContactsSheet = lazy(() =>
  import('./components/GoogleContactsSheet').then((m) => ({ default: m.GoogleContactsSheet }))
);
const LazyAutonomousCommunicationSheet = lazy(() =>
  import('./components/AutonomousCommunicationSheet').then((m) => ({
    default: m.AutonomousCommunicationSheet,
  }))
);
const LazyRemindersPage = lazy(() =>
  import('./components/RemindersPage').then((m) => ({ default: m.RemindersPage }))
);
const LazyDesktopTelemetryPanel = lazy(() =>
  import('./components/DesktopTelemetryPanel').then((m) => ({
    default: m.DesktopTelemetryPanel,
  }))
);

const STORAGE_MESSAGES_KEY = 'jarvis_messages_v2';
const STORAGE_SETTINGS_KEY = 'jarvis_settings_v5';
const LEGACY_SETTINGS_KEY_V4 = 'jarvis_settings_v4';
const LEGACY_SETTINGS_KEY_V3 = 'jarvis_settings_v3';

const ALL_TIME_MIGRATION_KEY = 'jarvis_alltime_listening_migrated_v1';
const VOICE_ENGINE_GEMINI_MIGRATION_KEY = 'jarvis_voice_engine_gemini_default_v1';

const DEFAULT_SETTINGS: AppSettings = {
  language: getLockedAssistantLanguage(),
  webSearch: false,
  memory: true,
  hardwareTools: true,
  spokenReplies: true,
  voiceEngine: 'gemini',
  haptics: true,
  introSound: true,
  wakeWord: true,
  keepAwake: true,
  actionVerificationMode: getActionVerificationMode(),
};

const QUICK_SUGGESTIONS: SuggestionItem[] = [
  { label: 'Today’s top tech headlines', prompt: 'Summarize today’s top 3 technology news stories concisely.' },
  { label: 'Check my current location', prompt: 'Where am I right now? Use my device location.' },
  { label: 'Set a 5 minute focus timer', prompt: 'Set a 5 minute timer labeled Focus Session.' },
];

type ActivePane = 'hub' | 'chat';
type ActiveOverlay =
  | 'none'
  | 'voice'
  | 'camera'
  | 'settings'
  | 'history'
  | 'contacts'
  | 'autonomous';

function stripMarkdownPreview(raw: string): string {
  return raw
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/^\s{0,3}(?:>+|#{1,6}|[-*+]|\d+\.)\s+/gm, '')
    .replace(/(\*\*|__|\*|_|~~)/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function createId(): string {
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;
}

function loadSavedMessages(): Message[] {
  try {
    const raw = localStorage.getItem(STORAGE_MESSAGES_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function persistMessages(messages: Message[]): void {
  try {
    const recent = messages.slice(-100).map((msg, idx, arr) => {
      const keepRecentImage = idx >= arr.length - 6;
      let nextMsg: Message = msg;

      if (msg.imagePreview && !keepRecentImage) {
        const { imagePreview: _omitted, ...rest } = nextMsg;
        nextMsg = rest;
      }

      if (nextMsg.attachments && nextMsg.attachments.length > 0) {
        const sanitizedAttachments: ChatMediaAttachment[] = nextMsg.attachments.map((att) => {
          // Strip non-serializable File handles, heavy video base64, and ephemeral blob: URLs
          if (att.kind === 'video') {
            return {
              id: att.id,
              kind: att.kind,
              mimeType: att.mimeType,
              name: att.name,
              sizeBytes: att.sizeBytes,
              previewUrl: '',
              ...(att.fileUri ? { fileUri: att.fileUri } : {}),
              uploadMode: att.uploadMode,
            };
          }
          if (!keepRecentImage) {
            return {
              id: att.id,
              kind: att.kind,
              mimeType: att.mimeType,
              name: att.name,
              sizeBytes: att.sizeBytes,
              previewUrl: '',
              uploadMode: att.uploadMode,
            };
          }
          return {
            id: att.id,
            kind: att.kind,
            mimeType: att.mimeType,
            name: att.name,
            sizeBytes: att.sizeBytes,
            previewUrl: att.previewUrl.startsWith('blob:') ? '' : att.previewUrl,
            ...(att.dataBase64 ? { dataBase64: att.dataBase64 } : {}),
            uploadMode: att.uploadMode,
          };
        });
        nextMsg = { ...nextMsg, attachments: sanitizedAttachments };
      }

      return nextMsg;
    });
    localStorage.setItem(STORAGE_MESSAGES_KEY, JSON.stringify(recent));
  } catch {
    // Ignore storage quota errors gracefully
  }
}

function loadSavedSettings(): AppSettings {
  try {
    const v5Raw = localStorage.getItem(STORAGE_SETTINGS_KEY);
    const legacyRaw =
      localStorage.getItem(LEGACY_SETTINGS_KEY_V4) ||
      localStorage.getItem(LEGACY_SETTINGS_KEY_V3);
    const raw = v5Raw || legacyRaw;
    const parsed = raw ? JSON.parse(raw) : {};
    let validEngine: VoiceEngineType =
      parsed.voiceEngine === 'piper' ||
      parsed.voiceEngine === 'browser' ||
      parsed.voiceEngine === 'gemini'
        ? parsed.voiceEngine
        : 'gemini';
    try {
      if (localStorage.getItem(VOICE_ENGINE_GEMINI_MIGRATION_KEY) !== '1') {
        validEngine = 'gemini';
        localStorage.setItem(VOICE_ENGINE_GEMINI_MIGRATION_KEY, '1');
      }
    } catch {
      // ignore storage errors
    }
    const validLanguage: AssistantLanguage =
      normalizeAssistantLanguage(parsed.language) ?? getLockedAssistantLanguage();
    setLockedAssistantLanguage(validLanguage);
    let resolvedWakeWord = parsed.wakeWord !== undefined ? Boolean(parsed.wakeWord) : true;
    try {
      if (localStorage.getItem(ALL_TIME_MIGRATION_KEY) !== '1') {
        resolvedWakeWord = true;
        localStorage.setItem(ALL_TIME_MIGRATION_KEY, '1');
      }
    } catch {
      // ignore storage errors
    }
    const validVerificationMode = setActionVerificationMode(
      normalizeActionVerificationMode(parsed.actionVerificationMode ?? getActionVerificationMode())
    );
    return {
      ...DEFAULT_SETTINGS,
      ...parsed,
      language: validLanguage,
      // Ensure users migrating from v3/v4 get automatic spoken replies enabled by default
      spokenReplies: v5Raw ? Boolean(parsed.spokenReplies ?? true) : true,
      introSound: parsed.introSound !== undefined ? Boolean(parsed.introSound) : true,
      wakeWord: resolvedWakeWord,
      keepAwake: parsed.keepAwake !== undefined ? Boolean(parsed.keepAwake) : true,
      voiceEngine: validEngine,
      haptics: isHapticsEnabled(),
      actionVerificationMode: validVerificationMode,
    };
  } catch {
    return {
      ...DEFAULT_SETTINGS,
      language: getLockedAssistantLanguage(),
      haptics: isHapticsEnabled(),
      actionVerificationMode: getActionVerificationMode(),
    };
  }
}

function shouldShowIntroOnColdLaunch(): boolean {
  try {
    if (sessionStorage.getItem(INTRO_SKIP_RELOAD_SESSION_KEY) === '1') {
      sessionStorage.removeItem(INTRO_SKIP_RELOAD_SESSION_KEY);
      return false;
    }
  } catch {
    // ignore storage errors
  }
  return true;
}


interface ErrorBoundaryState {
  hasError: boolean;
}

class AppErrorBoundary extends Component<{ children: ReactNode }, ErrorBoundaryState> {
  state: ErrorBoundaryState = { hasError: false };

  static getDerivedStateFromError(): ErrorBoundaryState {
    return { hasError: true };
  }

  componentDidCatch(error: Error, info: React.ErrorInfo): void {
    recordDiagnosticEvent({
      category: 'runtime_error',
      source: 'ReactErrorBoundary',
      message: error?.message || 'Unhandled React render crash',
      stack: [error?.stack, info?.componentStack].filter(Boolean).join('\n'),
    });
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="min-h-[100dvh] cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col items-center justify-center p-6 text-center">
          <div className="w-14 h-14 rounded-2xl clay-card flex items-center justify-center mb-4 text-[#C94B30] dark:text-[#F07A5B]">
            <AlertTriangle size={22} />
          </div>
          <h1 className="font-display text-xl font-semibold">Something went wrong</h1>
          <p className="text-sm text-[#6B6259] dark:text-[#A89C8E] mt-1.5 max-w-sm">
            JARVIS hit an unexpected state. Reload to restore your workspace cleanly.
          </p>
          <button
            type="button"
            onClick={() => window.location.reload()}
            className="mt-6 min-h-[46px] px-5 rounded-2xl clay-btn-primary font-semibold text-sm flex items-center gap-2"
          >
            <RefreshCw size={15} />
            <span>Reload JARVIS</span>
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}


function JarvisShell() {
  const isOnline = useOnlineStatus();
  const { isDark, toggleTheme } = useTheme();
  const viewport = useViewport();

  const [messages, setMessages] = useState<Message[]>(loadSavedMessages);
  const [settings, setSettings] = useState<AppSettings>(loadSavedSettings);
  const [memories, setMemories] = useState<MemoryItem[]>(loadMemories);
  const [conversationLedger, setConversationLedger] =
    useState<ConversationLedgerEntry[]>(loadConversationLedger);
  const [navigationGuides, setNavigationGuides] = useState<NavigationGuide[]>(loadNavigationGuides);
  const [memoryToast, setMemoryToast] = useState<string | null>(null);
  const [activeTimers, setActiveTimers] = useState<ActiveTimerItem[]>([]);
  const [reminders, setReminders] = useState<ReminderItem[]>(() => loadReminders());
  const [remindersOpen, setRemindersOpen] = useState(false);
  const [remindersFilter, setRemindersFilter] = useState<ReminderListFilter>('upcoming');
  const [remindersHighlightId, setRemindersHighlightId] = useState<string | null>(null);
  const [reminderNowMs, setReminderNowMs] = useState<number>(() => Date.now());
  const [activePane, setActivePane] = useState<ActivePane>('hub');
  const [overlay, setOverlay] = useState<ActiveOverlay>('none');
  const [sessions, setSessions] = useState<ChatSessionRecord[]>([]);
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null);
  const [pendingDelete, setPendingDelete] = useState<PendingSessionDelete | null>(null);
  const [bulkClearModalMode, setBulkClearModalMode] = useState<BulkClearMode | null>(null);
  const [historySearchQuery, setHistorySearchQuery] = useState('');
  const [historySearchHits, setHistorySearchHits] = useState<ChatSessionSearchHit[] | null>(null);
  const [isSearchingHistory, setIsSearchingHistory] = useState(false);
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  const [telemetryOpen, setTelemetryOpen] = useState(false);
  const [bridgeHealth, setBridgeHealth] = useState<BridgeHealthResult | null>(null);
  const [hardwareStats, setHardwareStats] = useState<BridgeHardwareStats | null>(null);
  const [isCheckingBridge, setIsCheckingBridge] = useState(false);
  const [contactsInitialQuery, setContactsInitialQuery] = useState('');
  const [voiceAutoStartedFromUrl, setVoiceAutoStartedFromUrl] = useState(false);
  const [backgroundVoiceState, setBackgroundVoiceState] =
    useState<LiveVoiceBackgroundSnapshot | null>(null);
  const [bgVoiceMuteSignal, setBgVoiceMuteSignal] = useState(0);
  const [bgVoiceInterruptSignal, setBgVoiceInterruptSignal] = useState(0);
  const [bgVoiceUnlockSignal, setBgVoiceUnlockSignal] = useState(0);
  const [isHandingOffToDictation, setIsHandingOffToDictation] = useState(false);
  const [screenWakeLockActive, setScreenWakeLockActive] = useState(false);
  const [settingsOriginRect, setSettingsOriginRect] = useState<OriginRect | null>(null);
  const [settingsRippleKey, setSettingsRippleKey] = useState(0);
  const [liveTranscript, setLiveTranscript] = useState('');
  const [attachments, setAttachments] = useState<ChatMediaAttachment[]>([]);
  const [attachmentNotice, setAttachmentNotice] = useState<AttachmentNotice | null>(null);
  const [isPreparingMedia, setIsPreparingMedia] = useState(false);
  const [isProcessing, setIsProcessing] = useState(false);
  const [isSpeakingTts, setIsSpeakingTts] = useState(false);
  const [speakingMessageId, setSpeakingMessageId] = useState<string | null>(null);
  const [voicePreviewBusy, setVoicePreviewBusy] = useState(false);
  const [voicePreviewError, setVoicePreviewError] = useState<string | null>(null);
  const [activeToolLabel, setActiveToolLabel] = useState<string | null>(null);
  const [manualTakeoverBanner, setManualTakeoverBanner] =
    useState<JarvisPhoneUserTakeoverEvent | null>(null);
  const [introPhase, setIntroPhase] = useState<LaunchIntroPhase>(() =>
    shouldShowIntroOnColdLaunch() ? 'boot' : 'done'
  );

  const messagesRef = useRef(messages);
  const sessionsRef = useRef(sessions);
  const activeSessionIdRef = useRef<string | null>(activeSessionId);
  const vaultReadyRef = useRef(false);
  const pendingDeleteRef = useRef<PendingSessionDelete | null>(pendingDelete);
  const pendingDeleteTimerRef = useRef<number | null>(null);
  const titleRefinedSessionIdsRef = useRef<Set<string>>(new Set());
  const liveCallSessionIdRef = useRef<string | null>(null);
  const liveVisionSessionIdRef = useRef<string | null>(null);
  const bgVoiceSessionRef = useRef<{ id: string; lastTurnAt: number } | null>(null);
  const attachmentsRef = useRef(attachments);
  const settingsRef = useRef(settings);
  const memoriesRef = useRef(memories);
  const navigationGuidesRef = useRef(navigationGuides);
  const nativeGuidesBackupTimerRef = useRef<number | null>(null);
  const settingsBtnRef = useRef<HTMLButtonElement | null>(null);
  const commandInputRef = useRef<HTMLTextAreaElement | null>(null);
  const memoryToastTimerRef = useRef<number | null>(null);
  const dictationHandoffTimerRef = useRef<number | null>(null);
  const persistTimerRef = useRef<number | null>(null);
  const abortControllerRef = useRef<AbortController | null>(null);
  const touchStartRef = useRef<{ x: number; y: number } | null>(null);

  sessionsRef.current = sessions;
  activeSessionIdRef.current = activeSessionId;
  pendingDeleteRef.current = pendingDelete;

  useEffect(() => installGlobalButtonHaptics(), []);

  // Keep read-only diagnostic collector aware of active view/overlay for accurate bug context
  useEffect(() => {
    setDiagnosticViewContext({
      viewportMode: viewport.isCommandCenterShell ? 'desktop' : 'mobile',
      activePane,
      overlay,
    });
  }, [viewport.isCommandCenterShell, activePane, overlay]);

  // Keep Navigation Guides synced across Live Voice / Chat / Settings and mirrored to native Android backup
  useEffect(() => {
    navigationGuidesRef.current = navigationGuides;
  }, [navigationGuides]);

  useEffect(() => {
    const scheduleNativeBackupSync = () => {
      if (!isNativeApp()) return;
      if (nativeGuidesBackupTimerRef.current !== null) {
        window.clearTimeout(nativeGuidesBackupTimerRef.current);
      }
      nativeGuidesBackupTimerRef.current = window.setTimeout(() => {
        nativeGuidesBackupTimerRef.current = null;
        void buildBackupBundleAsync()
          .then((bundle) => saveNativePersistentBackup(JSON.stringify(bundle)))
          .catch(() => {});
      }, 900);
    };

    const unsubscribe = subscribeNavigationGuides((nextGuides) => {
      const prevCount = navigationGuidesRef.current.length;
      navigationGuidesRef.current = nextGuides;
      setNavigationGuides(nextGuides);
      scheduleNativeBackupSync();
      if (nextGuides.length > prevCount) {
        setMemoryToast('Navigation guide saved');
        if (memoryToastTimerRef.current !== null) {
          window.clearTimeout(memoryToastTimerRef.current);
        }
        memoryToastTimerRef.current = window.setTimeout(() => {
          setMemoryToast(null);
          memoryToastTimerRef.current = null;
        }, 2800);
      }
    });

    // Cold-start auto-hydration: if WebView localStorage was cleared, silently recover saved guides from Android Documents backup
    if (isNativeApp() && navigationGuidesRef.current.length === 0) {
      void loadNativePersistentBackup()
        .then((res) => {
          if (!res.success || !res.json) return;
          const parsed = JSON.parse(res.json) as { storage?: Record<string, unknown> };
          const rawGuides = parsed?.storage?.[STORAGE_NAVIGATION_GUIDES_KEY];
          if (typeof rawGuides === 'string' && rawGuides.trim().startsWith('[')) {
            window.localStorage.setItem(STORAGE_NAVIGATION_GUIDES_KEY, rawGuides);
            const restored = loadNavigationGuides();
            if (restored.length > 0) {
              navigationGuidesRef.current = restored;
              setNavigationGuides(restored);
            }
          }
        })
        .catch(() => {});
    }

    return () => {
      unsubscribe();
      if (nativeGuidesBackupTimerRef.current !== null) {
        window.clearTimeout(nativeGuidesBackupTimerRef.current);
        nativeGuidesBackupTimerRef.current = null;
      }
    };
  }, []);

  const refreshSessionsList = useCallback(async () => {
    const all = await listSessions();
    const pendingId = pendingDeleteRef.current?.session.id;
    const filtered = pendingId ? all.filter((s) => s.id !== pendingId) : all;
    setSessions(filtered);
    return filtered;
  }, []);

  const flushPendingDeleteNow = useCallback(() => {
    if (pendingDeleteTimerRef.current !== null) {
      window.clearTimeout(pendingDeleteTimerRef.current);
      pendingDeleteTimerRef.current = null;
    }
    const pending = pendingDeleteRef.current;
    if (!pending) return;
    pendingDeleteRef.current = null;
    setPendingDelete(null);
    void deleteSessionCascade(pending.session.id)
      .then(() => refreshSessionsList())
      .catch(() => {});
  }, [refreshSessionsList]);

  // Boot 100% local IndexedDB multi-session vault & run non-destructive legacy migration
  useEffect(() => {
    let cancelled = false;
    void initChatHistoryVault()
      .then(async () => {
        const list = await listSessions();
        if (cancelled) return;
        vaultReadyRef.current = true;
        setSessions(list);

        if (list.length === 0) {
          setActiveSessionId(null);
          activeSessionIdRef.current = null;
          setMessages([]);
          return;
        }

        const savedId = getSavedActiveSessionId();
        const target = (savedId && list.find((s) => s.id === savedId)) || list[0];
        setActiveSessionId(target.id);
        activeSessionIdRef.current = target.id;
        saveActiveSessionId(target.id);

        const hydrated = await loadSessionMessages(target.id);
        if (!cancelled) {
          setMessages(hydrated);
        }
      })
      .catch(() => {
        vaultReadyRef.current = true;
      });
    return () => {
      cancelled = true;
    };
  }, []);

  // 150ms debounced full-text search across session titles & message bodies
  useEffect(() => {
    const q = historySearchQuery.trim();
    if (!q) {
      setHistorySearchHits(null);
      setIsSearchingHistory(false);
      return;
    }
    let cancelled = false;
    setIsSearchingHistory(true);
    const timerId = window.setTimeout(() => {
      const excluded = pendingDeleteRef.current
        ? new Set([pendingDeleteRef.current.session.id])
        : undefined;
      void searchSessions(q, excluded)
        .then((hits) => {
          if (!cancelled) {
            setHistorySearchHits(hits);
            setIsSearchingHistory(false);
          }
        })
        .catch(() => {
          if (!cancelled) {
            setHistorySearchHits([]);
            setIsSearchingHistory(false);
          }
        });
    }, 150);

    return () => {
      cancelled = true;
      window.clearTimeout(timerId);
    };
  }, [historySearchQuery, sessions, pendingDelete]);

  // Debounced + idle-scheduled persistence to IndexedDB & rolling localStorage cache
  useEffect(() => {
    messagesRef.current = messages;
    if (persistTimerRef.current !== null) {
      window.clearTimeout(persistTimerRef.current);
    }
    const targetSessionId = activeSessionIdRef.current;
    persistTimerRef.current = window.setTimeout(() => {
      persistTimerRef.current = null;
      const runSave = () => {
        persistMessages(messagesRef.current);
        if (vaultReadyRef.current && targetSessionId && targetSessionId === activeSessionIdRef.current) {
          void syncSessionMessages(targetSessionId, messagesRef.current)
            .then((updated) => {
              if (!updated) return;
              setSessions((prev) => {
                const exists = prev.some((s) => s.id === updated.id);
                const next = exists
                  ? prev.map((s) => (s.id === updated.id ? updated : s))
                  : [updated, ...prev];
                return [...next].sort((a, b) => {
                  if (a.isPinned !== b.isPinned) return a.isPinned ? -1 : 1;
                  if (a.isPinned && b.isPinned) {
                    return (b.pinnedAt ?? b.updatedAt) - (a.pinnedAt ?? a.updatedAt);
                  }
                  return b.updatedAt - a.updatedAt;
                });
              });
            })
            .catch(() => {});
        }
      };
      if ('requestIdleCallback' in window) {
        (window as unknown as { requestIdleCallback: (cb: () => void, opts?: { timeout: number }) => void })
          .requestIdleCallback(runSave, { timeout: 1500 });
      } else {
        runSave();
      }
    }, 550);
    return () => {
      if (persistTimerRef.current !== null) {
        window.clearTimeout(persistTimerRef.current);
        persistTimerRef.current = null;
      }
    };
  }, [messages, activeSessionId]);

  // Flush pending messages, pending soft-deletes, and silent diagnostic notes on lifecycle transitions
  useEffect(() => {
    let lastSilentNotesFlushAttemptMs = 0;
    const maybeFlushPendingNotesSilently = () => {
      if (!isNativeApp()) return;
      if (overlayRef.current === 'voice' || overlayRef.current === 'camera') return;
      if (getPendingNotesIssueCount() <= 0) return;
      const now = Date.now();
      if (now - lastSilentNotesFlushAttemptMs < 60_000) return;
      lastSilentNotesFlushAttemptMs = now;
      void flushPendingIssuesToExternalNotes(true).catch(() => {});
    };

    const flushNow = () => {
      persistMessages(messagesRef.current);
      if (vaultReadyRef.current && activeSessionIdRef.current) {
        void syncSessionMessages(activeSessionIdRef.current, messagesRef.current).catch(() => {});
      }
      flushPendingDeleteNow();
      maybeFlushPendingNotesSilently();
    };
    const onVisChange = () => {
      if (document.visibilityState === 'hidden') flushNow();
    };
    window.addEventListener('beforeunload', flushNow);
    window.addEventListener('pagehide', flushNow);
    document.addEventListener('visibilitychange', onVisChange);

    let appStateHandle: { remove: () => Promise<void> } | null = null;
    if (isNativeApp()) {
      void CapApp.addListener('appStateChange', (state) => {
        if (!state.isActive) {
          flushNow();
        }
      })
        .then((handle) => {
          appStateHandle = handle;
        })
        .catch(() => {});
    }

    return () => {
      window.removeEventListener('beforeunload', flushNow);
      window.removeEventListener('pagehide', flushNow);
      document.removeEventListener('visibilitychange', onVisChange);
      void appStateHandle?.remove().catch(() => {});
    };
  }, [flushPendingDeleteNow]);

  useEffect(() => {
    attachmentsRef.current = attachments;
  }, [attachments]);

  useEffect(() => {
    settingsRef.current = settings;
    try {
      localStorage.setItem(STORAGE_SETTINGS_KEY, JSON.stringify(settings));
    } catch {
      // Ignore storage quota errors
    }
  }, [settings]);

  // Maintain Screen Wake Lock whenever Keep Screen Awake is enabled during background or live voice/camera
  useEffect(() => {
    const shouldHoldWakeLock =
      settings.keepAwake && (settings.wakeWord || overlay === 'voice' || overlay === 'camera');
    const navWithWakeLock = navigator as Navigator & {
      wakeLock?: {
        request: (type: 'screen') => Promise<{
          released?: boolean;
          release: () => Promise<void>;
          addEventListener?: (type: string, listener: () => void) => void;
        }>;
      };
    };

    if (!shouldHoldWakeLock || !navWithWakeLock.wakeLock) {
      setScreenWakeLockActive(false);
      return;
    }

    let cancelled = false;
    let sentinel: {
      released?: boolean;
      release: () => Promise<void>;
      addEventListener?: (type: string, listener: () => void) => void;
    } | null = null;

    const acquire = async () => {
      try {
        const lock = await navWithWakeLock.wakeLock!.request('screen');
        if (cancelled) {
          await lock.release().catch(() => {});
          return;
        }
        sentinel = lock;
        setScreenWakeLockActive(true);
        lock.addEventListener?.('release', () => {
          if (!cancelled) setScreenWakeLockActive(false);
        });
      } catch {
        if (!cancelled) setScreenWakeLockActive(false);
      }
    };

    const onVis = () => {
      if (document.visibilityState === 'visible' && !cancelled && (!sentinel || sentinel.released)) {
        void acquire();
      }
    };

    void acquire();
    document.addEventListener('visibilitychange', onVis);

    return () => {
      cancelled = true;
      document.removeEventListener('visibilitychange', onVis);
      if (sentinel && !sentinel.released) {
        void sentinel.release().catch(() => {});
      }
      setScreenWakeLockActive(false);
    };
  }, [settings.keepAwake, settings.wakeWord, overlay]);

  useEffect(() => {
    memoriesRef.current = memories;
  }, [memories]);

  // Sync saved Mic Noise Filter & cloud runtime config (API key, backend URL, Puck voice) to native Android on boot,
  // and warm up Offline Piper + standby phonemizer when selected.
  useEffect(() => {
    void setNativeMicNoiseFilterLevel(getMicNoiseFilterLevel());
    void syncNativeCloudRuntimeConfig('Puck');

    let cancelled = false;
    const timer = window.setTimeout(() => {
      if (cancelled) return;
      const runCheck = () => {
        if (cancelled) return;
        void checkPiperModelCached().then((isCached) => {
          if (cancelled) return;
          if (!isCached && settingsRef.current.voiceEngine === 'piper') {
            void downloadPiperVoiceModel();
          } else if (isCached && settingsRef.current.voiceEngine === 'piper') {
            void warmupOfflinePiperEngine();
          }
        });
      };
      if ('requestIdleCallback' in window) {
        (window as unknown as { requestIdleCallback: (cb: () => void, opts?: { timeout: number }) => void })
          .requestIdleCallback(runCheck, { timeout: 1500 });
      } else {
        runCheck();
      }
    }, 650);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, []);

  useNativeAndroid({
    overlay,
    activePane,
    isDark,
    onCloseOverlay: () => {
      setOverlay((prev) => {
        if (prev === 'voice') {
          liveCallSessionIdRef.current = null;
          if (!settingsRef.current.wakeWord) {
            setSettings((s) => (s.wakeWord ? s : { ...s, wakeWord: true }));
          }
        }
        if (prev === 'camera') {
          liveVisionSessionIdRef.current = null;
        }
        return 'none';
      });
      setVoiceAutoStartedFromUrl(false);
    },
    onGoToHub: () => setActivePane('hub'),
  });

  useEffect(() => {
    return () => {
      abortControllerRef.current?.abort();
      stopSpokenReply();
      if (memoryToastTimerRef.current !== null) {
        window.clearTimeout(memoryToastTimerRef.current);
      }
      if (dictationHandoffTimerRef.current !== null) {
        window.clearTimeout(dictationHandoffTimerRef.current);
      }
      if (pendingDeleteTimerRef.current !== null) {
        window.clearTimeout(pendingDeleteTimerRef.current);
      }
    };
  }, []);

  const showMemoryToast = useCallback((label: string) => {
    setMemoryToast(label);
    if (memoryToastTimerRef.current !== null) {
      window.clearTimeout(memoryToastTimerRef.current);
    }
    memoryToastTimerRef.current = window.setTimeout(() => {
      setMemoryToast(null);
      memoryToastTimerRef.current = null;
    }, 2800);
  }, []);

  // Keep React settings.language synchronized whenever a voice/chat command or Gemini tool locks the language
  useEffect(() => {
    return subscribeAssistantLanguage((nextLang) => {
      setSettings((prev) => (prev.language === nextLang ? prev : { ...prev, language: nextLang }));
      showMemoryToast(`Language locked to ${ASSISTANT_LANGUAGE_META[nextLang].label}`);
    });
  }, [showMemoryToast]);

  const handleScheduleTimer = useCallback((durationSeconds: number, label: string) => {
    const now = Date.now();
    const safeSec = Math.max(5, Math.round(durationSeconds));
    setActiveTimers((prev) => [
      {
        id: createId(),
        label: label || 'JARVIS Timer',
        endsAt: now + safeSec * 1000,
        durationSeconds: safeSec,
        completed: false,
      },
      ...prev.slice(0, 3),
    ]);
  }, []);

  const handleMarkTimersCompleted = useCallback((ids: string[]) => {
    const idSet = new Set(ids);
    setActiveTimers((prev) =>
      prev.map((t) => (idSet.has(t.id) ? { ...t, completed: true } : t))
    );
  }, []);

  const handleDismissTimer = useCallback((id: string) => {
    setActiveTimers((prev) => prev.filter((item) => item.id !== id));
  }, []);

  const handleOpenContacts = useCallback(
    (query?: string) => {
      if (viewport.isCommandCenterShell) return;
      setContactsInitialQuery(query || '');
      setOverlay('contacts');
    },
    [viewport.isCommandCenterShell]
  );

  const handleAddMemory = useCallback(
    (category: MemoryCategory, content: string, importance: number) => {
      setMemories((prev) => addManualMemory(prev, category, content, importance));
      showMemoryToast('Memory saved');
    },
    [showMemoryToast]
  );

  const handleUpdateMemory = useCallback(
    (
      id: string,
      updates: { category: MemoryCategory; content: string; importance: number }
    ) => {
      setMemories((prev) => updateMemoryById(prev, id, updates));
      showMemoryToast('Memory updated');
    },
    [showMemoryToast]
  );

  const handleDeleteMemory = useCallback((id: string) => {
    setMemories((prev) => deleteMemoryById(prev, id));
  }, []);

  const handleClearMemories = useCallback(() => {
    setMemories(clearMemoryBank());
  }, []);

  const conversationLedgerRef = useRef(conversationLedger);
  useEffect(() => {
    conversationLedgerRef.current = conversationLedger;
  }, [conversationLedger]);

  // Keep React memories synchronized when tools (save_memory) update memoryBank directly
  useEffect(() => {
    return subscribeMemoryBankChanges(() => {
      setMemories(loadMemories());
    });
  }, []);

  const scheduleAiSessionTitleRefinement = useCallback(
    (sessionId: string, userText: string, aiText: string) => {
      if (!sessionId || titleRefinedSessionIdsRef.current.has(sessionId)) return;
      const current = sessionsRef.current.find((s) => s.id === sessionId);
      if (current?.isTitleCustom) return;
      titleRefinedSessionIdsRef.current.add(sessionId);

      void refineSessionTitleWithGemini(userText, aiText)
        .then(async (refined) => {
          if (!refined) return;
          const updated = await renameSession(sessionId, refined, false);
          if (updated) {
            await refreshSessionsList();
          }
        })
        .catch(() => {
          // Best-effort non-blocking title polish; fallback title stays intact
        });
    },
    [refreshSessionsList]
  );

  /**
   * Unified cross-mode turn logger + self-learning pipeline for Live Voice,
   * Background Voice, Live Vision, and Chat. Persists timestamped exchanges and
   * automatically extracts durable facts, names, habits, and preferences.
   */
  const handleRecordLiveTurn = useCallback(
    (turn: {
      mode: ConversationMode;
      userText: string;
      aiText: string;
      timestamp: number;
    }) => {
      const cleanUser = turn.userText.trim();
      const cleanAi = turn.aiText.trim();
      if (!cleanUser && !cleanAi) return;

      const { entries: updatedLedger } = appendConversationLedgerEntry(
        conversationLedgerRef.current,
        {
          mode: turn.mode,
          userText: cleanUser,
          aiText: cleanAi,
          timestamp: turn.timestamp,
        }
      );
      conversationLedgerRef.current = updatedLedger;
      setConversationLedger(updatedLedger);

      // Persist Voice, Live Voice Call, and Live Camera turns into dedicated local IndexedDB sessions
      if (turn.mode !== 'chat') {
        const sessionMode: ChatSessionMode =
          turn.mode === 'live_vision'
            ? 'live_vision'
            : turn.mode === 'live_voice'
              ? 'live_call'
              : 'voice';
        const VOICE_CONTINUITY_WINDOW_MS = 15 * 60_000;
        let targetSessionId: string;
        if (turn.mode === 'live_vision') {
          if (!liveVisionSessionIdRef.current) {
            liveVisionSessionIdRef.current = createSessionUuid();
          }
          targetSessionId = liveVisionSessionIdRef.current;
        } else if (turn.mode === 'live_voice') {
          if (!liveCallSessionIdRef.current) {
            liveCallSessionIdRef.current = createSessionUuid();
          }
          targetSessionId = liveCallSessionIdRef.current;
        } else if (
          bgVoiceSessionRef.current &&
          turn.timestamp - bgVoiceSessionRef.current.lastTurnAt <= VOICE_CONTINUITY_WINDOW_MS
        ) {
          targetSessionId = bgVoiceSessionRef.current.id;
          bgVoiceSessionRef.current = {
            id: targetSessionId,
            lastTurnAt: turn.timestamp,
          };
        } else {
          targetSessionId = createSessionUuid();
          bgVoiceSessionRef.current = {
            id: targetSessionId,
            lastTurnAt: turn.timestamp,
          };
        }

        void appendTurnToSession({
          sessionId: targetSessionId,
          mode: sessionMode,
          userText: cleanUser,
          aiText: cleanAi,
          timestamp: turn.timestamp,
        })
          .then(async (result) => {
            if (!result) return;
            if (activeSessionIdRef.current === result.session.id) {
              const additions = [result.userMsg, result.aiMsg].filter(
                (m): m is Message => Boolean(m)
              );
              if (additions.length > 0) {
                setMessages((prev) => [...prev, ...additions]);
              }
            }

            await refreshSessionsList();
            if (result.isNewSession) {
              scheduleAiSessionTitleRefinement(result.session.id, cleanUser, cleanAi);
            }
          })
          .catch(() => {});
      }

      if (!settingsRef.current.memory || !cleanUser) return;

      // 1. Instant local extraction (zero latency, works offline/rate-limited)
      const instantCandidates = [
        extractInstantNameCandidate(cleanUser),
        extractInstantRememberCandidate(cleanUser),
      ].filter((c): c is NonNullable<typeof c> => Boolean(c));

      if (instantCandidates.length > 0) {
        const { memories: updated, changedCount } = mergeLearnedMemories(
          memoriesRef.current,
          instantCandidates
        );
        if (changedCount > 0) {
          memoriesRef.current = updated;
          setMemories(updated);
          if (turn.mode === 'chat') {
            showMemoryToast('Memory saved');
          }
        }
      }

      // 2. Responsive background AI self-learning for Live Voice, Background Voice & Live Vision
      if (turn.mode !== 'chat' && evaluateLiveLearningTurn(cleanUser)) {
        const snapshotMemories = memoriesRef.current.slice(0, 20).map((m) => m.content);
        void extractLearnedMemories({
          userText: cleanUser,
          aiText: cleanAi,
          existingMemories: snapshotMemories,
        })
          .then((candidates) => {
            if (!candidates.length) return;
            const { memories: updated, changedCount } = mergeLearnedMemories(
              memoriesRef.current,
              candidates
            );
            if (changedCount > 0) {
              memoriesRef.current = updated;
              setMemories(updated);
            }
          })
          .catch(() => {
            // Never disrupt active voice/vision sessions if background learning fails
          });
      }
    },
    [showMemoryToast, refreshSessionsList, scheduleAiSessionTitleRefinement]
  );

  const handleAddNavigationGuide = useCallback(
    (input: { appName: string; taskTitle: string; steps: string[]; notes?: string }) => {
      try {
        const res = upsertNavigationGuide(input);
        setNavigationGuides(res.allGuides);
        showMemoryToast(res.updatedExisting ? 'Navigation guide updated' : 'Navigation guide saved');
      } catch {
        // ignore invalid input
      }
    },
    [showMemoryToast]
  );

  const handleUpdateNavigationGuide = useCallback(
    (
      id: string,
      updates: { appName: string; taskTitle: string; steps: string[]; notes?: string }
    ) => {
      setNavigationGuides(updateNavigationGuideById(id, updates));
      showMemoryToast('Navigation guide updated');
    },
    [showMemoryToast]
  );

  const handleDeleteNavigationGuide = useCallback((id: string) => {
    setNavigationGuides(deleteNavigationGuideById(id));
  }, []);

  const handleClearNavigationGuides = useCallback(() => {
    setNavigationGuides(clearAllNavigationGuides());
  }, []);

  const updateSetting = useCallback(<K extends keyof AppSettings>(key: K, value: AppSettings[K]) => {
    if (key === 'language') {
      const saved = setLockedAssistantLanguage(value as AssistantLanguage);
      setSettings((prev) => ({ ...prev, language: saved }));
      return;
    }
    if (key === 'actionVerificationMode') {
      const savedMode = setActionVerificationMode(normalizeActionVerificationMode(value));
      setSettings((prev) => ({ ...prev, actionVerificationMode: savedMode }));
      return;
    }
    if (key === 'haptics') {
      setHapticsEnabled(Boolean(value));
    }
    if (key === 'spokenReplies' && !value) {
      stopSpokenReply();
      setIsSpeakingTts(false);
      setSpeakingMessageId(null);
    }
    if (key === 'wakeWord' && !value) {
      setBackgroundVoiceState(null);
    }
    setSettings((prev) => ({
      ...prev,
      [key]: value,
      ...(key === 'wakeWord' && value === true ? { keepAwake: true } : {}),
    }));
  }, []);

  const appendSystemNote = useCallback((text: string, isError = false) => {
    setMessages((prev) => [
      ...prev,
      { id: createId(), role: 'system', text, timestamp: Date.now(), isError },
    ]);
  }, []);

  const handleStopGeneration = useCallback(() => {
    abortControllerRef.current?.abort();
    abortControllerRef.current = null;
    stopSpokenReply();
    setIsSpeakingTts(false);
    setSpeakingMessageId(null);
    setIsProcessing(false);
    setActiveToolLabel(null);
  }, []);

  // Starts a clean in-memory chat without writing any ghost session row until the first turn is sent
  const handleNewChat = useCallback(() => {
    handleStopGeneration();
    const prevId = activeSessionIdRef.current;
    if (prevId) {
      if (messagesRef.current.length > 0) {
        void syncSessionMessages(prevId, messagesRef.current).catch(() => {});
      }
      revokeHydratedUrlsForSession(prevId);
    }
    for (const msg of messagesRef.current) {
      msg.attachments?.forEach(revokeAttachmentPreview);
    }
    attachmentsRef.current.forEach(revokeAttachmentPreview);

    activeSessionIdRef.current = null;
    setActiveSessionId(null);
    saveActiveSessionId(null);
    setMessages([]);
    setAttachments([]);
    setAttachmentNotice(null);
    setLiveTranscript('');
    setOverlay('none');
    setRemindersOpen(false);
    setActivePane('chat');
  }, [handleStopGeneration]);

  const handleSelectSession = useCallback(
    async (sessionId: string) => {
      if (!sessionId) return;
      if (sessionId === activeSessionIdRef.current) {
        setOverlay('none');
        setRemindersOpen(false);
        setActivePane('chat');
        return;
      }

      handleStopGeneration();
      const prevId = activeSessionIdRef.current;
      if (prevId) {
        if (messagesRef.current.length > 0) {
          void syncSessionMessages(prevId, messagesRef.current).catch(() => {});
        }
        revokeHydratedUrlsForSession(prevId);
      }
      attachmentsRef.current.forEach(revokeAttachmentPreview);
      setAttachments([]);
      setAttachmentNotice(null);
      setLiveTranscript('');

      activeSessionIdRef.current = sessionId;
      setActiveSessionId(sessionId);
      saveActiveSessionId(sessionId);
      setOverlay('none');
      setRemindersOpen(false);
      setActivePane('chat');

      try {
        const hydrated = await loadSessionMessages(sessionId);
        if (activeSessionIdRef.current === sessionId) {
          setMessages(hydrated);
          persistMessages(hydrated);
        }
      } catch {
        if (activeSessionIdRef.current === sessionId) {
          setMessages([]);
        }
      }
    },
    [handleStopGeneration]
  );

  const handleTogglePinSession = useCallback(
    async (sessionId: string) => {
      const updated = await togglePinSession(sessionId);
      if (!updated) return;
      await refreshSessionsList();
      showMemoryToast(updated.isPinned ? 'Chat pinned' : 'Chat unpinned');
    },
    [refreshSessionsList, showMemoryToast]
  );

  const handleRenameSession = useCallback(
    async (sessionId: string, newTitle: string) => {
      const updated = await renameSession(sessionId, newTitle, true);
      if (!updated) return;
      await refreshSessionsList();
      showMemoryToast('Chat renamed');
    },
    [refreshSessionsList, showMemoryToast]
  );

  const handleDeleteSession = useCallback(
    (sessionId: string) => {
      // Commit any prior pending deletion first so rapid back-to-back deletes never lose state
      flushPendingDeleteNow();

      const target = sessionsRef.current.find((s) => s.id === sessionId);
      if (!target) return;

      if (liveCallSessionIdRef.current === sessionId) liveCallSessionIdRef.current = null;
      if (liveVisionSessionIdRef.current === sessionId) liveVisionSessionIdRef.current = null;
      if (bgVoiceSessionRef.current?.id === sessionId) bgVoiceSessionRef.current = null;

      const remaining = sessionsRef.current.filter((s) => s.id !== sessionId);
      setSessions(remaining);

      const wasActive = activeSessionIdRef.current === sessionId;
      if (wasActive) {
        handleStopGeneration();
        revokeHydratedUrlsForSession(sessionId);
        attachmentsRef.current.forEach(revokeAttachmentPreview);
        setAttachments([]);
        setAttachmentNotice(null);
        setLiveTranscript('');

        const nextSession = remaining[0] ?? null;
        if (nextSession) {
          activeSessionIdRef.current = nextSession.id;
          setActiveSessionId(nextSession.id);
          saveActiveSessionId(nextSession.id);
          void loadSessionMessages(nextSession.id)
            .then((hydrated) => {
              if (activeSessionIdRef.current === nextSession.id) {
                setMessages(hydrated);
                persistMessages(hydrated);
              }
            })
            .catch(() => {});
        } else {
          activeSessionIdRef.current = null;
          setActiveSessionId(null);
          saveActiveSessionId(null);
          setMessages([]);
          try {
            localStorage.removeItem(STORAGE_MESSAGES_KEY);
          } catch {
            // ignore
          }
        }
      }

      const pending: PendingSessionDelete = {
        session: target,
        wasActive,
        expiresAt: Date.now() + 4000,
      };
      pendingDeleteRef.current = pending;
      setPendingDelete(pending);
      pendingDeleteTimerRef.current = window.setTimeout(() => {
        flushPendingDeleteNow();
      }, 4000);
    },
    [flushPendingDeleteNow, handleStopGeneration]
  );

  const handleUndoDeleteSession = useCallback(() => {
    if (pendingDeleteTimerRef.current !== null) {
      window.clearTimeout(pendingDeleteTimerRef.current);
      pendingDeleteTimerRef.current = null;
    }
    const pending = pendingDeleteRef.current;
    if (!pending) return;
    pendingDeleteRef.current = null;
    setPendingDelete(null);

    void refreshSessionsList().then(async () => {
      if (pending.wasActive) {
        const prevId = activeSessionIdRef.current;
        if (prevId && prevId !== pending.session.id) {
          revokeHydratedUrlsForSession(prevId);
        }
        activeSessionIdRef.current = pending.session.id;
        setActiveSessionId(pending.session.id);
        saveActiveSessionId(pending.session.id);
        const hydrated = await loadSessionMessages(pending.session.id);
        if (activeSessionIdRef.current === pending.session.id) {
          setMessages(hydrated);
          persistMessages(hydrated);
        }
      }
      showMemoryToast(`Restored "${pending.session.title}"`);
    });
  }, [refreshSessionsList, showMemoryToast]);

  const handleConfirmBulkClearHistory = useCallback(
    async (mode: BulkClearMode) => {
      flushPendingDeleteNow();
      setBulkClearModalMode(null);

      // Strictly deletes chat sessions/messages/media ONLY — Long-Term Memory Bank is never touched
      if (mode === 'all') {
        handleStopGeneration();
        revokeAllHydratedUrls();
        attachmentsRef.current.forEach(revokeAttachmentPreview);
        setAttachments([]);
        setAttachmentNotice(null);
        setLiveTranscript('');
        liveCallSessionIdRef.current = null;
        liveVisionSessionIdRef.current = null;
        bgVoiceSessionRef.current = null;

        const removed = await clearAllChatHistory();
        activeSessionIdRef.current = null;
        setActiveSessionId(null);
        saveActiveSessionId(null);
        setMessages([]);
        setSessions([]);
        try {
          localStorage.removeItem(STORAGE_MESSAGES_KEY);
        } catch {
          // ignore
        }
        showMemoryToast(
          removed > 0
            ? `Cleared ${removed} ${removed === 1 ? 'chat' : 'chats'} · Memories safe`
            : 'Chat history cleared · Memories safe'
        );
        return;
      }

      const removed = await deleteAllUnpinnedSessions();
      const remaining = await refreshSessionsList();
      const activeStillExists =
        activeSessionIdRef.current !== null &&
        remaining.some((s) => s.id === activeSessionIdRef.current);

      if (!activeStillExists) {
        handleStopGeneration();
        if (activeSessionIdRef.current) {
          revokeHydratedUrlsForSession(activeSessionIdRef.current);
        }
        const fallback = remaining[0] ?? null;
        if (fallback) {
          activeSessionIdRef.current = fallback.id;
          setActiveSessionId(fallback.id);
          saveActiveSessionId(fallback.id);
          const hydrated = await loadSessionMessages(fallback.id);
          if (activeSessionIdRef.current === fallback.id) {
            setMessages(hydrated);
            persistMessages(hydrated);
          }
        } else {
          activeSessionIdRef.current = null;
          setActiveSessionId(null);
          saveActiveSessionId(null);
          setMessages([]);
          try {
            localStorage.removeItem(STORAGE_MESSAGES_KEY);
          } catch {
            // ignore
          }
        }
      }

      showMemoryToast(
        removed > 0
          ? `Deleted ${removed} unpinned ${removed === 1 ? 'chat' : 'chats'} · Memories safe`
          : 'No unpinned chats to delete'
      );
    },
    [flushPendingDeleteNow, handleStopGeneration, refreshSessionsList, showMemoryToast]
  );

  const handleClearChat = useCallback(() => {
    const currentId = activeSessionIdRef.current;
    if (currentId) {
      handleDeleteSession(currentId);
      return;
    }
    handleStopGeneration();
    for (const msg of messagesRef.current) {
      msg.attachments?.forEach(revokeAttachmentPreview);
    }
    attachmentsRef.current.forEach(revokeAttachmentPreview);
    setMessages([]);
    setAttachments([]);
    setAttachmentNotice(null);
    setLiveTranscript('');
    try {
      localStorage.removeItem(STORAGE_MESSAGES_KEY);
    } catch {
      // ignore
    }
  }, [handleDeleteSession, handleStopGeneration]);

  const handleSelectMediaFiles = useCallback(async (files: FileList | File[]) => {
    setIsPreparingMedia(true);
    setAttachmentNotice(null);
    try {
      const hasCustomKey = Boolean(getCustomApiKey());
      const result = await prepareMediaFiles(files, hasCustomKey, attachmentsRef.current.length);
      if (result.attachments.length > 0) {
        haptics.light();
        setAttachments((prev) =>
          [...prev, ...result.attachments].slice(0, MAX_ATTACHMENTS_PER_MESSAGE)
        );
      }
      if (result.notices.length > 0) {
        haptics.error();
        setAttachmentNotice({
          message: result.notices.join(' '),
          showSettingsCta: result.needsKeyForLargeVideo,
        });
      }
    } finally {
      setIsPreparingMedia(false);
    }
  }, []);

  const handleRemoveAttachment = useCallback((attachmentId: string) => {
    setAttachments((prev) => {
      const target = prev.find((a) => a.id === attachmentId);
      if (target) revokeAttachmentPreview(target);
      return prev.filter((a) => a.id !== attachmentId);
    });
  }, []);

  const closeOverlay = useCallback(() => {
    setOverlay((prev) => {
      if (prev === 'voice') {
        liveCallSessionIdRef.current = null;
        if (!settingsRef.current.wakeWord) {
          setSettings((s) => (s.wakeWord ? s : { ...s, wakeWord: true }));
        }
      }
      if (prev === 'camera') {
        liveVisionSessionIdRef.current = null;
      }
      return 'none';
    });
    setVoiceAutoStartedFromUrl(false);
    if (getCustomApiKey()) {
      setAttachmentNotice((prev) => (prev?.showSettingsCta ? null : prev));
    }
  }, []);

  const handleEndLiveVoice = useCallback(() => {
    liveCallSessionIdRef.current = null;
    setOverlay('none');
    setVoiceAutoStartedFromUrl(false);
    setBackgroundVoiceState(null);
    if (settingsRef.current.wakeWord) {
      setSettings((prev) => ({ ...prev, wakeWord: false }));
    }
  }, []);

  const openOverlay = useCallback(
    (next: ActiveOverlay) => {
      setOverlay((prev) => {
        if (prev === next) return prev;
        if (next === 'voice' || next === 'camera') {
          handleStopGeneration();
        }
        if (next !== 'voice') {
          setVoiceAutoStartedFromUrl(false);
        }
        if (next === 'settings' && settingsBtnRef.current) {
          const rect = settingsBtnRef.current.getBoundingClientRect();
          setSettingsOriginRect({
            x: rect.x,
            y: rect.y,
            width: rect.width,
            height: rect.height,
          });
          setSettingsRippleKey((k) => k + 1);
        }
        return next;
      });
    },
    [handleStopGeneration]
  );

  const speakAndTrack = useCallback(
    async (
      text: string,
      engineOverride?: VoiceEngineType,
      options?: {
        awaitModelDownload?: boolean;
        messageId?: string | null;
        styleMode?: 'chat' | 'call';
        onError?: (message: string) => void;
      }
    ) => {
      setIsSpeakingTts(true);
      setSpeakingMessageId(options?.messageId ?? null);
      try {
        await speakReply(text, engineOverride ?? settingsRef.current.voiceEngine, {
          awaitModelDownload: options?.awaitModelDownload,
          styleMode: options?.styleMode,
          onError: (msg) => {
            options?.onError?.(msg);
            showMemoryToast(msg);
          },
        });
      } finally {
        setIsSpeakingTts(false);
        setSpeakingMessageId((prev) =>
          options?.messageId === undefined || prev === options?.messageId ? null : prev
        );
      }
    },
    [showMemoryToast]
  );

  const handleToggleSpeakMessage = useCallback(
    (msg: Message) => {
      if (isSpeakingTts && speakingMessageId === msg.id) {
        stopSpokenReply();
        setIsSpeakingTts(false);
        setSpeakingMessageId(null);
        return;
      }
      if (!msg.text.trim()) return;
      void speakAndTrack(msg.text, undefined, { messageId: msg.id });
    },
    [isSpeakingTts, speakingMessageId, speakAndTrack]
  );

  const recallRelevantMemory = useCallback(
    (queryText: string, sourceMessages?: Message[]): string => {
      const sections: string[] = [];

      // 1. Always inject compact top persistent Memory Bank records
      const bankBlock = buildMemoryPromptBlock(memoriesRef.current, queryText, 8);
      if (bankBlock) {
        sections.push(bankBlock);
      }

      // 1b. Always inject matching & recent Learned Navigation Guides so JARVIS remembers app paths across restarts
      const navGuidesBlock = buildNavigationGuidesPromptBlock(
        navigationGuidesRef.current,
        queryText,
        8
      );
      if (navGuidesBlock) {
        sections.push(navGuidesBlock);
      }

      // 1b-2. Always inject recent cross-mode timestamped conversation ledger (Chat, Live Voice, Background Voice, Live Vision)
      const timelineBlock = buildConversationTimelinePromptBlock(
        conversationLedgerRef.current,
        10,
        1400
      );
      if (timelineBlock) {
        sections.push(timelineBlock);
      }

      // 1c. Voice/Chat Retry Context: if a previous action failed and the user says "retry" / "try again" / "dobara try karo",
      // surface the exact last failed tool & arguments so JARVIS re-runs it immediately without guessing.
      const lastRetryable = getLastRetryableAction();
      if (lastRetryable && (!queryText.trim() || isVoiceOrChatRetryCommand(queryText))) {
        sections.push(
          `RECENT FAILED ACTION AVAILABLE FOR RETRY:\n- Tool: ${lastRetryable.actionName}\n- Parameters: ${JSON.stringify(lastRetryable.args)}\n- Previous Failure: ${lastRetryable.failureReason}\n- Directive: When the user says "retry", "try again", "dobara try karo", "phir se karo", or "abar chesta koro", immediately invoke \`${lastRetryable.actionName}\` with those exact parameters.`
        );
      }

      // 2. Also recall older conversation snippets if Conversation Memory is enabled
      if (settingsRef.current.memory && queryText.trim()) {
        const pool = sourceMessages ?? messagesRef.current;
        const valid = pool.filter((m) => m.role !== 'system' && !m.isError && m.text.trim());
        if (valid.length > 8) {
        const olderCandidates = valid.slice(0, -8);
        const tokenize = (s: string) =>
          new Set(
            s
              .toLowerCase()
              .replace(/[^a-z0-9\u0900-\u097f\s]/g, ' ')
              .split(/\s+/)
              .filter((w) => w.length > 2)
          );

        const queryTokens = tokenize(queryText);
        if (queryTokens.size > 0) {
          const ranked = olderCandidates
            .map((msg) => {
              const msgTokens = tokenize(msg.text);
              let overlap = 0;
              for (const t of queryTokens) {
                if (msgTokens.has(t)) overlap += 1;
              }
              const score = overlap / Math.sqrt(queryTokens.size * Math.max(1, msgTokens.size));
              return { msg, score };
            })
            .filter((item) => item.score >= 0.25)
            .sort((a, b) => b.score - a.score)
            .slice(0, 3);

          if (ranked.length > 0) {
            sections.push(
              'Relevant earlier conversation:\n' +
                ranked
                  .map(
                    (item) =>
                      `${item.msg.role === 'user' ? 'User' : 'JARVIS'}: ${item.msg.text.slice(0, 240)}`
                  )
                  .join('\n')
            );
          }
        }
      }
    }

      return sections.join('\n\n');
    },
    []
  );

  const updateMessageAutomationLog = useCallback(
    (messageId: string, entry: AutomationLogEntry) => {
      setMessages((prev) =>
        prev.map((m) => {
          if (m.id !== messageId) return m;
          const existing = m.automationLogs || [];
          const idx = existing.findIndex((item) => item.id === entry.id);
          const nextLogs =
            idx === -1
              ? [...existing, entry]
              : existing.map((item, i) => (i === idx ? entry : item));
          return { ...m, automationLogs: nextLogs };
        })
      );
    },
    []
  );

  const handleConfirmAutomation = useCallback(
    async (messageId: string, logEntry: AutomationLogEntry) => {
      const runningEntry: AutomationLogEntry = {
        ...logEntry,
        status: 'running',
        summary:
          logEntry.tier === 'pc_bridge'
            ? `Running ${logEntry.action} on local PC...`
            : `Running ${logEntry.action} on Android...`,
      };
      updateMessageAutomationLog(messageId, runningEntry);

      const res =
        logEntry.tier === 'pc_bridge'
          ? await executeBridgeCommand(logEntry.action, logEntry.params || {})
          : await executeAutomationAction(logEntry.action, logEntry.params || {}, {
              onScheduleTimer: handleScheduleTimer,
              onOpenContacts: handleOpenContacts,
              webSearchEnabled: settingsRef.current.webSearch,
            });
      updateMessageAutomationLog(messageId, {
        ...logEntry,
        status: res.ok ? 'success' : 'error',
        summary: res.summary,
        timestamp: Date.now(),
        ...(res.launchAction ? { launchAction: res.launchAction } : {}),
      });
      if (res.ok) haptics.success();
      else haptics.error();
    },
    [updateMessageAutomationLog, handleScheduleTimer, handleOpenContacts]
  );

  const handleCancelAutomation = useCallback(
    (messageId: string, logId: string) => {
      setMessages((prev) =>
        prev.map((m) => {
          if (m.id !== messageId || !m.automationLogs) return m;
          return {
            ...m,
            automationLogs: m.automationLogs.map((log) =>
              log.id === logId
                ? { ...log, status: 'cancelled', summary: 'Cancelled by user.' }
                : log
            ),
          };
        })
      );
    },
    []
  );

  const executeAssistantTurn = useCallback(
    async (params: {
      baseMessages: Message[];
      targetUserMessage: Message;
      forceSpeakReply?: boolean;
      skipLearningCount?: boolean;
      modelPromptOverride?: string;
      requireHighNoiseVerify?: boolean;
    }) => {
      const {
        baseMessages,
        targetUserMessage,
        forceSpeakReply,
        skipLearningCount,
        modelPromptOverride,
        requireHighNoiseVerify,
      } = params;

      if (!navigator.onLine) {
        haptics.error();
        setActivePane('chat');
        appendSystemNote('You are offline. Reconnect to send new messages.', true);
        return;
      }

      stopSpokenReply();
      setIsSpeakingTts(false);
      abortControllerRef.current?.abort();
      const controller = new AbortController();
      abortControllerRef.current = controller;

      const aiMessageId = createId();

      // Keep context light: last 7 prior messages + current user turn = max 8 messages
      const historyBeforeTurn = baseMessages
        .slice(0, -1)
        .filter((m) => m.role !== 'system' && !m.isError && m.text.trim())
        .slice(-7);

      setMessages([
        ...baseMessages,
        { id: aiMessageId, role: 'ai', text: '', timestamp: Date.now() },
      ]);
      setActivePane('chat');
      setIsProcessing(true);
      setActiveToolLabel(null);

      let accumulatedText = '';
      let groundingUrls: GroundingSource[] = [];
      let activeSpeechSession: StreamingSpeechSession | null = null;
      let deltaRafId: number | null = null;

      try {
        const currentUserParts: ChatContentPart[] = [
          { text: modelPromptOverride?.trim() || targetUserMessage.text },
        ];
        let usedFilesApi = false;

        const targetAttachments = targetUserMessage.attachments || [];
        if (targetAttachments.length > 0) {
          const updatedAttachments: ChatMediaAttachment[] = [];
          let attachmentsMutated = false;

          for (const att of targetAttachments) {
            if (att.fileUri) {
              usedFilesApi = true;
              currentUserParts.push({
                fileData: { fileUri: att.fileUri, mimeType: att.mimeType },
              });
              updatedAttachments.push(att);
              continue;
            }

            if (att.kind === 'video' && att.uploadMode === 'files_api' && att.rawFile) {
              const customKey = getCustomApiKey();
              if (!customKey) {
                throw new ChatApiError(
                  'Save your Gemini API key in Settings to upload videos larger than 4 MB via Gemini Files API.',
                  413
                );
              }
              const uploaded = await uploadVideoToGeminiFiles(
                customKey,
                att.rawFile,
                (label) => setActiveToolLabel(label),
                controller.signal
              );
              usedFilesApi = true;
              attachmentsMutated = true;
              const enriched: ChatMediaAttachment = {
                ...att,
                fileUri: uploaded.fileUri,
                mimeType: uploaded.mimeType,
              };
              updatedAttachments.push(enriched);
              currentUserParts.push({
                fileData: { fileUri: uploaded.fileUri, mimeType: uploaded.mimeType },
              });
              continue;
            }

            if (att.dataBase64) {
              currentUserParts.push({
                inlineData: { mimeType: att.mimeType, data: att.dataBase64 },
              });
              updatedAttachments.push(att);
              continue;
            }

            updatedAttachments.push(att);
          }

          if (attachmentsMutated) {
            setMessages((prev) =>
              prev.map((m) =>
                m.id === targetUserMessage.id ? { ...m, attachments: updatedAttachments } : m
              )
            );
          }
          setActiveToolLabel(null);
        } else if (targetUserMessage.imagePreview) {
          currentUserParts.push({
            inlineData: { mimeType: 'image/jpeg', data: targetUserMessage.imagePreview },
          });
        }

        const turns: ChatContentTurn[] = historyBeforeTurn.map((m) => ({
          role: m.role === 'user' ? 'user' : 'model',
          parts: [{ text: m.text }],
        }));
        turns.push({ role: 'user', parts: currentUserParts });

        const memoryContext = recallRelevantMemory(
          targetUserMessage.text,
          baseMessages.slice(0, -1)
        );

        let pendingTurns = turns;
        let roundTrips = 0;
        const shouldAutoSpeak = Boolean(forceSpeakReply || settingsRef.current.spokenReplies);
        if (shouldAutoSpeak && settingsRef.current.voiceEngine === 'piper') {
          // Pre-warm ONNX session & standby phonemizer in parallel while Gemini generates first token
          void warmupOfflinePiperEngine();
        }

        const flushAccumulatedText = () => {
          if (deltaRafId !== null) {
            cancelAnimationFrame(deltaRafId);
            deltaRafId = null;
          }
          const snapshot = accumulatedText;
          setMessages((prev) =>
            prev.map((m) => (m.id === aiMessageId ? { ...m, text: snapshot } : m))
          );
        };

        // Instant one-time language lock detection before sending the turn to Gemini
        const langCmd = detectLanguageSwitchCommand(targetUserMessage.text);
        if (langCmd?.kind === 'switch') {
          setLockedAssistantLanguage(langCmd.language);
        }

        // High-priority Voice Command Override check (forces Full Autonomous Auto-Reply even if toggles are OFF)
        void evaluateVoiceOverrideCommand({ utterance: targetUserMessage.text });

        // Instant Outbound AI Call Intent & Pending Contact Disambiguation check
        const resolvedDisambig = await tryResolvePendingCallDisambiguation(targetUserMessage.text);
        if (!resolvedDisambig) {
          const outboundIntent = parseOutboundCallCommand(targetUserMessage.text);
          if (outboundIntent.isOutboundAiCall) {
            void startOutboundAutonomousAiCall({ command: targetUserMessage.text });
          }
        }

        while (roundTrips < 3) {
          let pendingToolCalls: ToolCallItem[] = [];
          let modelToolContent: ChatContentTurn | null = null;

          await streamChat({
            contents: pendingTurns,
            enableSearch: settingsRef.current.webSearch,
            enableHardwareTools: settingsRef.current.hardwareTools,
            memoryContext,
            language: getLockedAssistantLanguage(),
            forceDirect: usedFilesApi,
            signal: controller.signal,
            onDelta: (chunk) => {
              accumulatedText += chunk;

              // Coalesce React DOM state updates to 1x per animation frame (60/120fps)
              if (deltaRafId === null) {
                deltaRafId = requestAnimationFrame(() => {
                  deltaRafId = null;
                  const snapshot = accumulatedText;
                  setMessages((prev) =>
                    prev.map((m) => (m.id === aiMessageId ? { ...m, text: snapshot } : m))
                  );
                });
              }

              // Live Streaming Speech Queue: start synthesizing and speaking completed sentences
              // immediately while the rest of a long reply is still streaming!
              if (shouldAutoSpeak && pendingToolCalls.length === 0) {
                if (!activeSpeechSession) {
                  activeSpeechSession = createStreamingSpeechSession(
                    settingsRef.current.voiceEngine,
                    {
                      onStartSpeaking: () => {
                        setIsSpeakingTts(true);
                        setSpeakingMessageId(aiMessageId);
                      },
                      onStopSpeaking: () => {
                        setIsSpeakingTts(false);
                        setSpeakingMessageId((prev) => (prev === aiMessageId ? null : prev));
                      },
                      onError: (msg) => showMemoryToast(msg),
                    }
                  );
                }
                activeSpeechSession.pushStreamingText(accumulatedText);
              }
            },
            onGrounding: (urls) => {
              groundingUrls = urls;
              setMessages((prev) =>
                prev.map((m) => (m.id === aiMessageId ? { ...m, groundingUrls: urls } : m))
              );
            },
            onToolCall: (calls, modelContent) => {
              pendingToolCalls = calls;
              modelToolContent = modelContent;
            },
          });

          flushAccumulatedText();

          if (pendingToolCalls.length === 0 || controller.signal.aborted) {
            break;
          }

          // If a tool call was emitted, reset any partial pre-tool speech session before the next round-trip
          if (activeSpeechSession) {
            activeSpeechSession.cancel();
            activeSpeechSession = null;
          }

          roundTrips += 1;

          const responseParts: ChatContentPart[] = [];
          for (const call of pendingToolCalls) {
            const callName = call.name || 'unknown_tool';
            const callArgs = call.args || {};
            const logId = createId();
            const tier = getAutomationTier(callName);

            // Pause sensitive spoken commands behind a natural butler confirmation if ASR confidence was low
            if (
              requireHighNoiseVerify &&
              roundTrips === 1 &&
              isSensitiveVoiceToolCall(callName, callArgs)
            ) {
              responseParts.push({
                functionResponse: {
                  ...(call.id ? { id: call.id } : {}),
                  name: callName,
                  response: {
                    status: 'high_noise_confirmation_required',
                    message:
                      'Low speech confidence / noisy audio detected. Do NOT execute yet. Ask the user 1 brief confirmation question in your active locked language before proceeding.',
                  },
                },
              });
              continue;
            }

            // Pause sensitive PC, mobile, or Google Contacts mutation commands behind inline user confirmation
            if (isSensitiveBridgeAction(callName, callArgs)) {
              const phoneTarget = String(
                callArgs.phone_number || callArgs.phoneNumber || callArgs.phone || ''
              ).trim();
              const smsPreview = String(callArgs.message || callArgs.text || '').trim();
              const contactLabel = [
                String(callArgs.given_name || callArgs.givenName || callArgs.name || '').trim(),
                String(callArgs.family_name || callArgs.familyName || '').trim(),
              ]
                .filter(Boolean)
                .join(' ');
              const appCloseTarget = String(
                callArgs.app_name || callArgs.appName || callArgs.app || callArgs.target || 'selected app'
              ).trim();
              const detail =
                callName === 'close_android_app'
                  ? `Confirm closing recent app: ${appCloseTarget}`
                  : callName === 'clear_recent_apps'
                    ? 'Confirm clearing all recent apps (keeping JARVIS running)'
                    : callName === 'close_pc_app'
                      ? `Confirm closing PC app: ${appCloseTarget}`
                      : callName === 'send_sms'
                  ? `Confirm sending SMS to ${phoneTarget || 'recipient'}${
                      smsPreview ? `: "${smsPreview.slice(0, 80)}"` : ''
                    }`
                  : callName === 'create_contact'
                    ? `Confirm saving new Google Contact: ${contactLabel || 'Unnamed'}${
                        phoneTarget ? ` (${phoneTarget})` : ''
                      }`
                    : callName === 'delete_contact'
                      ? `Confirm permanently deleting Google Contact: ${
                          contactLabel ||
                          String(callArgs.resource_name || callArgs.resourceName || 'contact')
                        }`
                      : callName === 'run_android_os_action' || callName === 'android_system_control'
                        ? `Confirm sensitive Android OS action: ${String(
                            callArgs.action || callArgs.command || 'lock_screen'
                          )}`
                        : callName === 'run_custom_script'
                          ? `Confirm running PC command: ${String(callArgs.command || '')}`
                          : `Confirm sensitive action: ${String(callArgs.command || callName)}`;

              updateMessageAutomationLog(aiMessageId, {
                id: logId,
                action: callName,
                tier,
                status: 'pending_confirm',
                summary: detail,
                params: callArgs,
                timestamp: Date.now(),
              });

              responseParts.push({
                functionResponse: {
                  ...(call.id ? { id: call.id } : {}),
                  name: callName,
                  response: {
                    status: 'awaiting_user_confirmation',
                    message:
                      'A confirmation card has been displayed in chat. Ask the user to tap Confirm & Run to execute this sensitive action.',
                  },
                },
              });
              continue;
            }

            setActiveToolLabel(formatActionDisplayLabel(callName));

            const result = await executeAutomationAction(callName, callArgs, {
              onScheduleTimer: handleScheduleTimer,
              onOpenContacts: handleOpenContacts,
              webSearchEnabled: settingsRef.current.webSearch,
              onGroundingSources: (sources) => {
                if (!sources.length) return;
                const seen = new Set(groundingUrls.map((u) => u.uri));
                const nextSources = [...groundingUrls];
                for (const s of sources) {
                  if (s.uri && !seen.has(s.uri)) {
                    seen.add(s.uri);
                    nextSources.push(s);
                  }
                }
                groundingUrls = nextSources;
                setMessages((prev) =>
                  prev.map((m) =>
                    m.id === aiMessageId ? { ...m, groundingUrls: nextSources } : m
                  )
                );
              },
              userUtterance: targetUserMessage.text,
            });

            // Keep verification and auto-fixes 100% internal: only surface an interactive card
            // when a fallback action explicitly requires a manual user tap.
            if (result.launchAction?.requiresTap) {
              updateMessageAutomationLog(aiMessageId, {
                id: logId,
                action: callName,
                tier,
                status: result.ok ? 'success' : 'error',
                summary: result.summary,
                params: callArgs,
                timestamp: Date.now(),
                launchAction: result.launchAction,
                ...(result.verification ? { verification: result.verification } : {}),
              });
            }

            responseParts.push({
              functionResponse: {
                ...(call.id ? { id: call.id } : {}),
                name: callName,
                response: result.response,
              },
            });
            if (result.inlineImageBase64) {
              responseParts.push({
                inlineData: { mimeType: 'image/jpeg', data: result.inlineImageBase64 },
              });
            }
          }

          setActiveToolLabel('Analyzing results...');

          const assistantTurn: ChatContentTurn = modelToolContent || {
            role: 'model',
            parts: pendingToolCalls.map((call) => ({
              functionCall: {
                ...(call.id ? { id: call.id } : {}),
                name: call.name,
                args: call.args || {},
              },
            })),
          };

          pendingTurns = [
            ...pendingTurns,
            assistantTurn,
            { role: 'user', parts: responseParts },
          ];
        }

        if (!accumulatedText.trim() && !controller.signal.aborted) {
          accumulatedText = 'Done.';
          setMessages((prev) =>
            prev.map((m) => (m.id === aiMessageId ? { ...m, text: accumulatedText } : m))
          );
        }

        if (!controller.signal.aborted) {
          // 1. Persist completed Chat turn into unified cross-mode timestamped ledger & instant memory capture
          handleRecordLiveTurn({
            mode: 'chat',
            userText: targetUserMessage.text,
            aiText: accumulatedText,
            timestamp: Date.now(),
          });

          // 1b. Non-blocking Gemini Flash-Lite auto-title polish on first reply of an uncustomized session
          const activeId = targetUserMessage.sessionId ?? activeSessionIdRef.current;
          if (activeId) {
            const activeRecord = sessionsRef.current.find((s) => s.id === activeId);
            if (!activeRecord?.isTitleCustom && baseMessages.length <= 2) {
              scheduleAiSessionTitleRefinement(activeId, targetUserMessage.text, accumulatedText);
            }
          }

          // 2. Throttled autonomous self-learning loop: personal fact/correction cue AND max 1x per 5 turns
          if (
            !skipLearningCount &&
            settingsRef.current.memory &&
            evaluateThrottledLearningTurn(targetUserMessage.text)
          ) {
            const snapshotMemories = memoriesRef.current.slice(0, 20).map((m) => m.content);
            void extractLearnedMemories({
              userText: targetUserMessage.text,
              aiText: accumulatedText,
              existingMemories: snapshotMemories,
            }).then((candidates) => {
              if (!candidates.length) return;
              const { memories: updated, changedCount } = mergeLearnedMemories(
                memoriesRef.current,
                candidates
              );
              if (changedCount > 0) {
                setMemories(updated);
                showMemoryToast('Memory updated');
              }
            });
          }

          if (shouldAutoSpeak && accumulatedText.trim()) {
            if (activeSpeechSession) {
              void activeSpeechSession.finalizeAndAwait(accumulatedText);
            } else {
              void speakAndTrack(accumulatedText, undefined, { messageId: aiMessageId });
            }
          }
        } else if (activeSpeechSession) {
          activeSpeechSession.cancel();
        }
      } catch (err) {
        if (activeSpeechSession) {
          activeSpeechSession.cancel();
          activeSpeechSession = null;
        }
        if ((err as Error)?.name === 'AbortError') {
          if (!accumulatedText.trim()) {
            setMessages((prev) => prev.filter((m) => m.id !== aiMessageId));
          }
        } else {
          haptics.error();
          const apiErr = err instanceof ChatApiError ? err : null;
          const errMessage = (err as Error)?.message || 'Unable to reach JARVIS right now.';
          if (!apiErr) {
            recordDiagnosticEvent({
              category: 'runtime_error',
              source: 'executeAssistantTurn',
              message: errMessage,
              stack: err instanceof Error ? err.stack : undefined,
            });
          }
          const isRateLimited =
            !accumulatedText &&
            (apiErr?.status === 429 ||
              errMessage.includes('429') ||
              errMessage.toLowerCase().includes('rate limit'));
          const retryAfterSeconds = isRateLimited ? apiErr?.retryAfterSeconds ?? 15 : undefined;

          setMessages((prev) =>
            prev.map((m) =>
              m.id === aiMessageId
                ? {
                    ...m,
                    text: accumulatedText || errMessage,
                    isError: !accumulatedText,
                    isRateLimited,
                    retryAfterSeconds,
                    retryReadyAt: retryAfterSeconds
                      ? Date.now() + retryAfterSeconds * 1000
                      : undefined,
                    groundingUrls: groundingUrls.length ? groundingUrls : undefined,
                  }
                : m
            )
          );
        }
      } finally {
        if (deltaRafId !== null) {
          cancelAnimationFrame(deltaRafId);
          deltaRafId = null;
        }
        if (abortControllerRef.current === controller) {
          abortControllerRef.current = null;
          setIsProcessing(false);
          setActiveToolLabel(null);
        }
      }
    },
    [
      appendSystemNote,
      recallRelevantMemory,
      updateMessageAutomationLog,
      handleScheduleTimer,
      handleOpenContacts,
      handleRecordLiveTurn,
      scheduleAiSessionTitleRefinement,
      showMemoryToast,
      speakAndTrack,
    ]
  );

  const sendMessage = useCallback(
    async (
      text?: string,
      overrideImageBase64?: string | null,
      options?: {
        forceSpeakReply?: boolean;
        modelPromptOverride?: string;
        requireHighNoiseVerify?: boolean;
        sessionMode?: ChatSessionMode;
      }
    ) => {
      const promptText = (text ?? '').trim();
      const pendingAttachments =
        overrideImageBase64 !== undefined
          ? overrideImageBase64
            ? [createAttachmentFromCameraBase64(overrideImageBase64)]
            : []
          : attachmentsRef.current;

      if (!promptText && pendingAttachments.length === 0) return;

      const hasVideo = pendingAttachments.some((a) => a.kind === 'video');
      const hasImage = pendingAttachments.some((a) => a.kind === 'image');
      const displayUserText =
        promptText ||
        (hasVideo && hasImage
          ? 'Analyze these photos and video.'
          : hasVideo
            ? 'Analyze this video.'
            : 'Analyze this photo.');

      const now = Date.now();
      const desiredMode: ChatSessionMode = options?.sessionMode ?? 'chat';
      let targetSessionId = activeSessionIdRef.current;
      let historyBase = messagesRef.current;

      // Lazy session creation: never create ghost rows until the first real turn is sent
      if (desiredMode === 'voice') {
        const VOICE_CONTINUITY_MS = 15 * 60_000;
        const activeRec = targetSessionId
          ? sessionsRef.current.find((s) => s.id === targetSessionId)
          : null;
        const canReuseActiveVoice =
          Boolean(activeRec) &&
          activeRec!.mode === 'voice' &&
          now - activeRec!.updatedAt <= VOICE_CONTINUITY_MS;

        if (!canReuseActiveVoice) {
          const recentVoice = sessionsRef.current.find(
            (s) => s.mode === 'voice' && now - s.updatedAt <= VOICE_CONTINUITY_MS
          );
          if (recentVoice) {
            if (targetSessionId && targetSessionId !== recentVoice.id) {
              revokeHydratedUrlsForSession(targetSessionId);
            }
            targetSessionId = recentVoice.id;
            activeSessionIdRef.current = recentVoice.id;
            setActiveSessionId(recentVoice.id);
            saveActiveSessionId(recentVoice.id);
            historyBase = await loadSessionMessages(recentVoice.id).catch(() => []);
          } else {
            if (targetSessionId) {
              revokeHydratedUrlsForSession(targetSessionId);
            }
            const created = await createSession({
              firstPrompt: displayUserText,
              mode: 'voice',
              createdAt: now,
            });
            targetSessionId = created.id;
            activeSessionIdRef.current = created.id;
            setActiveSessionId(created.id);
            saveActiveSessionId(created.id);
            historyBase = [];
            void refreshSessionsList();
          }
        }
      } else if (!targetSessionId) {
        const created = await createSession({
          firstPrompt: displayUserText,
          mode: 'chat',
          createdAt: now,
        });
        targetSessionId = created.id;
        activeSessionIdRef.current = created.id;
        setActiveSessionId(created.id);
        saveActiveSessionId(created.id);
        void refreshSessionsList();
      }

      const userMessage: Message = {
        id: createId(),
        sessionId: targetSessionId ?? undefined,
        role: 'user',
        text: displayUserText,
        timestamp: now,
        attachments: pendingAttachments.length > 0 ? pendingAttachments : undefined,
      };

      const baseMessages = [...historyBase, userMessage];
      if (targetSessionId) {
        void syncSessionMessages(targetSessionId, baseMessages)
          .then(() => refreshSessionsList())
          .catch(() => {});
      }

      setLiveTranscript('');
      setAttachments([]);
      setAttachmentNotice(null);
      haptics.success();

      await executeAssistantTurn({
        baseMessages,
        targetUserMessage: userMessage,
        forceSpeakReply: options?.forceSpeakReply,
        modelPromptOverride: options?.modelPromptOverride,
        requireHighNoiseVerify: options?.requireHighNoiseVerify,
      });
    },
    [executeAssistantTurn, refreshSessionsList]
  );

  const handleSendFromChat = useCallback(
    (draftText: string) => {
      void sendMessage(draftText);
    },
    [sendMessage]
  );

  const handleStopSpeaking = useCallback(() => {
    stopSpokenReply();
    setIsSpeakingTts(false);
    setSpeakingMessageId(null);
  }, []);

  const handleOpenLiveVoice = useCallback(() => {
    openOverlay('voice');
  }, [openOverlay]);
  const handleOpenLiveVision = useCallback(() => {
    openOverlay('camera');
  }, [openOverlay]);
  const handleOpenSettings = useCallback(() => openOverlay('settings'), [openOverlay]);
  const handleOpenChatPane = useCallback(() => {
    closeOverlay();
    setActivePane('chat');
  }, [closeOverlay]);
  const handleDismissAttachmentNotice = useCallback(() => setAttachmentNotice(null), []);
  const handleSelectSuggestion = useCallback(
    (prompt: string) => {
      if (viewport.isCommandCenterShell) {
        setActivePane('chat');
      }
      void sendMessage(prompt);
    },
    [sendMessage, viewport.isCommandCenterShell]
  );
  const handleSendFromCommandCenter = useCallback(
    (draftText: string) => {
      setActivePane('chat');
      void sendMessage(draftText);
    },
    [sendMessage]
  );
  const handleOpenReminders = useCallback(
    (filter: ReminderListFilter = 'upcoming', highlightId?: string | null) => {
      closeOverlay();
      setRemindersFilter(filter);
      setRemindersHighlightId(highlightId ?? null);
      setRemindersOpen(true);
    },
    [closeOverlay]
  );
  const handleOpenRemindersUpcoming = useCallback(
    () => handleOpenReminders('upcoming'),
    [handleOpenReminders]
  );

  const handleSelectDockTab = useCallback(
    (tab: DockTabId) => {
      setRemindersOpen(false);
      if (tab === 'hub' || tab === 'chat') {
        closeOverlay();
        setActivePane(tab);
      } else {
        openOverlay(tab);
      }
    },
    [closeOverlay, openOverlay]
  );
  const handleSelectDesktopStage = useCallback(
    (stage: DesktopStageId) => {
      if (stage === 'reminders') {
        handleOpenReminders('upcoming');
      } else if (stage === 'hub' || stage === 'chat') {
        setRemindersOpen(false);
        closeOverlay();
        setActivePane(stage);
      } else if (stage === 'voice' || stage === 'camera') {
        setRemindersOpen(false);
        openOverlay(stage);
      }
    },
    [closeOverlay, openOverlay, handleOpenReminders]
  );
  const handleSwitchVoiceToCamera = useCallback(() => {
    liveCallSessionIdRef.current = null;
    setVoiceAutoStartedFromUrl(false);
    setOverlay('camera');
  }, []);
  const handleCaptureToChat = useCallback(
    (base64: string) => {
      closeOverlay();
      setAttachments((prev) =>
        [...prev, createAttachmentFromCameraBase64(base64)].slice(0, MAX_ATTACHMENTS_PER_MESSAGE)
      );
      setActivePane('chat');
    },
    [closeOverlay]
  );
  const handlePostDiagnosticToChat = useCallback(
    (reportMarkdown: string, userQuery?: string) => {
      if (!reportMarkdown.trim()) return;
      const now = Date.now();
      const appendDiagnostic = (sessionId?: string) => {
        setMessages((prev) => {
          const additions: Message[] = [];
          if (userQuery?.trim()) {
            additions.push({
              id: createId(),
              sessionId,
              role: 'user',
              text: userQuery.trim(),
              timestamp: now,
            });
          }
          additions.push({
            id: createId(),
            sessionId,
            role: 'ai',
            text: reportMarkdown.trim(),
            timestamp: now + 1,
          });
          return [...prev, ...additions];
        });
      };

      if (activeSessionIdRef.current) {
        appendDiagnostic(activeSessionIdRef.current);
      } else {
        void createSession({
          firstPrompt: userQuery?.trim() || 'Diagnostic Report',
          mode: 'chat',
          createdAt: now,
        })
          .then((created) => {
            activeSessionIdRef.current = created.id;
            setActiveSessionId(created.id);
            saveActiveSessionId(created.id);
            appendDiagnostic(created.id);
            void refreshSessionsList();
          })
          .catch(() => appendDiagnostic(undefined));
      }
      showMemoryToast('Full diagnostic report saved to Chat');
    },
    [showMemoryToast, refreshSessionsList]
  );
  const handleOpenContactsBlank = useCallback(() => handleOpenContacts(), [handleOpenContacts]);
  const handleOpenAutonomousCommunication = useCallback(
    () => openOverlay('autonomous'),
    [openOverlay]
  );
  const handleOpenHistory = useCallback(() => openOverlay('history'), [openOverlay]);
  const handleCycleLanguage = useCallback(
    (nextLang?: AssistantLanguage) => {
      const order: AssistantLanguage[] = ['hinglish', 'english', 'benglish'];
      const current = normalizeAssistantLanguage(settingsRef.current.language);
      const next = nextLang ?? order[(order.indexOf(current) + 1) % order.length];
      updateSetting('language', next);
      showMemoryToast(`Persona switched to ${ASSISTANT_LANGUAGE_META[next].shortLabel}`);
    },
    [updateSetting, showMemoryToast]
  );

  const refreshBridgeHealth = useCallback(async () => {
    setIsCheckingBridge(true);
    try {
      const url = getBridgeUrl();
      const token = getBridgeToken();
      const res = await testLocalBridgeHealth(url, token);
      setBridgeHealth(res);
      if (res.online) {
        const stats = await fetchBridgeHardwareStats();
        if (stats) setHardwareStats(stats);
      } else {
        setHardwareStats(null);
      }
    } catch {
      setBridgeHealth(null);
      setHardwareStats(null);
    } finally {
      setIsCheckingBridge(false);
    }
  }, []);

  useEffect(() => {
    if (!viewport.isCommandCenterShell) return;
    void refreshBridgeHealth();
  }, [viewport.isCommandCenterShell, refreshBridgeHealth]);

  // Poll live CPU, GPU, and RAM telemetry while Desktop Command Center is active and PC Bridge is connected
  useEffect(() => {
    if (!viewport.isCommandCenterShell || !bridgeHealth?.online) return;
    let cancelled = false;
    const pollStats = async () => {
      const stats = await fetchBridgeHardwareStats();
      if (!cancelled && stats) {
        setHardwareStats(stats);
      }
    };
    const intervalId = window.setInterval(() => {
      void pollStats();
    }, 4500);
    return () => {
      cancelled = true;
      window.clearInterval(intervalId);
    };
  }, [viewport.isCommandCenterShell, bridgeHealth?.online]);

  const handleEditUserMessage = useCallback(
    async (userMessageId: string, newText: string) => {
      const currentList = messagesRef.current;
      const idx = currentList.findIndex((m) => m.id === userMessageId && m.role === 'user');
      if (idx === -1) return;

      // Release any ephemeral blob: preview URLs belonging to trimmed messages below
      for (const dropped of currentList.slice(idx + 1)) {
        dropped.attachments?.forEach(revokeAttachmentPreview);
      }

      const existing = currentList[idx];
      const updatedUserMsg: Message = {
        ...existing,
        text: newText.trim() || existing.text,
        timestamp: Date.now(),
      };
      const trimmedBase = [...currentList.slice(0, idx), updatedUserMsg];

      await executeAssistantTurn({
        baseMessages: trimmedBase,
        targetUserMessage: updatedUserMsg,
      });
    },
    [executeAssistantTurn]
  );

  const handleRetryAiMessage = useCallback(
    async (aiMessageId: string) => {
      const currentList = messagesRef.current;
      const aiIdx = currentList.findIndex((m) => m.id === aiMessageId && m.role === 'ai');
      if (aiIdx === -1) return;

      let userIdx = -1;
      for (let i = aiIdx - 1; i >= 0; i -= 1) {
        if (currentList[i].role === 'user') {
          userIdx = i;
          break;
        }
      }
      if (userIdx === -1) return;

      // Release any ephemeral blob: preview URLs belonging to trimmed messages below
      for (const dropped of currentList.slice(userIdx + 1)) {
        dropped.attachments?.forEach(revokeAttachmentPreview);
      }

      const targetUserMessage = currentList[userIdx];
      const trimmedBase = currentList.slice(0, userIdx + 1);

      await executeAssistantTurn({
        baseMessages: trimmedBase,
        targetUserMessage,
        skipLearningCount: true,
      });
    },
    [executeAssistantTurn]
  );

  const dispatchSpokenCommand = useCallback(
    (transcript: string, fromWakeWord = false, meta?: SpeechDictationMeta) => {
      const normalized = transcript.trim().toLowerCase();
      setLiveTranscript('');

      const lowConfidenceTurn =
        Boolean(meta?.isLowConfidence) && !isAffirmativeConfirmationUtterance(transcript);

      if (!lowConfidenceTurn) {
        if (/\b(open camera|live camera|camera kholo|live vision|vision mode)\b/.test(normalized)) {
          haptics.medium();
          openOverlay('camera');
          return;
        }
        if (/\b(voice call|live call|live voice|voice call karo)\b/.test(normalized)) {
          haptics.medium();
          openOverlay('voice');
          return;
        }
        if (/\b(new chat|nayi chat|start new chat)\b/.test(normalized)) {
          haptics.light();
          handleNewChat();
          return;
        }
        if (/\b(clear chat|chat clear|sab mita do)\b/.test(normalized)) {
          haptics.light();
          handleClearChat();
          return;
        }
        if (/\b(awaaz band|voice band|mute replies|stop speaking)\b/.test(normalized)) {
          updateSetting('spokenReplies', false);
          appendSystemNote('Spoken replies muted.');
          return;
        }
        if (/\b(awaaz chalu|voice on|unmute replies|speak replies)\b/.test(normalized)) {
          updateSetting('spokenReplies', true);
          appendSystemNote('Spoken replies enabled.');
          return;
        }
      }

      void sendMessage(transcript, undefined, {
        forceSpeakReply: true || fromWakeWord,
        sessionMode: activePane === 'hub' ? 'voice' : 'chat',
        ...(lowConfidenceTurn
          ? {
              modelPromptOverride: formatAcousticVerifyTag(transcript, meta),
              requireHighNoiseVerify: true,
            }
          : {}),
      });
    },
    [
      openOverlay,
      handleNewChat,
      handleClearChat,
      updateSetting,
      appendSystemNote,
      sendMessage,
      activePane,
    ]
  );

  const handleVoiceFinal = useCallback(
    (transcript: string, meta?: SpeechDictationMeta) =>
      dispatchSpokenCommand(transcript, false, meta),
    [dispatchSpokenCommand]
  );

  const dictation = useSpeechDictation({
    onInterim: (interim) => setLiveTranscript(interim),
    onFinal: handleVoiceFinal,
    onError: (msg) => {
      haptics.error();
      setLiveTranscript('');
      appendSystemNote(msg, true);
    },
  });

  const dictationRef = useRef(dictation);
  dictationRef.current = dictation;

  // Detect URL Launch Triggers (?listen=true / #listen, ?live=true / #live, ?shortcut=voice|camera, #app_not_installed=...)
  // on initial load, hash/history changes, and whenever the app regains focus from Android Intent fallback
  useEffect(() => {
    const processUrlLaunchTriggers = () => {
      const params = new URLSearchParams(window.location.search);
      const rawHash = window.location.hash || '';
      const hash = rawHash.toLowerCase();

      // Safe self-fallback when an Android BROWSABLE intent finds the target app is not installed
      if (hash.startsWith('#app_not_installed=')) {
        const rawAppName = rawHash.slice('#app_not_installed='.length);
        const appName = decodeURIComponent(rawAppName || 'App').trim() || 'App';
        window.history.replaceState({}, '', window.location.pathname);
        haptics.error();
        showMemoryToast(`${appName} is not installed on your phone.`);
        return;
      }

      const shortcut = params.get('shortcut');
      const wantsLive =
        params.get('live') === 'true' ||
        params.get('live') === '1' ||
        hash === '#live' ||
        shortcut === 'voice';
      const wantsCamera = shortcut === 'camera';
      const wantsListen =
        params.get('listen') === 'true' ||
        params.get('listen') === '1' ||
        hash === '#listen';

      if (wantsLive) {
        window.history.replaceState({}, '', window.location.pathname);
        handleStopGeneration();
        setVoiceAutoStartedFromUrl(true);
        setOverlay('voice');
        return;
      }

      if (wantsCamera) {
        window.history.replaceState({}, '', window.location.pathname);
        handleStopGeneration();
        setVoiceAutoStartedFromUrl(false);
        setOverlay('camera');
        return;
      }

      if (wantsListen) {
        window.history.replaceState({}, '', window.location.pathname);
        stopSpokenReply();
        setIsSpeakingTts(false);
        setSpeakingMessageId(null);
        setOverlay('none');
        setVoiceAutoStartedFromUrl(false);
        setSettings((prev) => ({
          ...prev,
          wakeWord: true,
          keepAwake: true,
        }));
        playWakeAcknowledgementTone();
      }
    };

    processUrlLaunchTriggers();

    const onVisibility = () => {
      if (document.visibilityState === 'visible') {
        processUrlLaunchTriggers();
      }
    };

    window.addEventListener('hashchange', processUrlLaunchTriggers);
    window.addEventListener('popstate', processUrlLaunchTriggers);
    window.addEventListener('focus', processUrlLaunchTriggers);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.removeEventListener('hashchange', processUrlLaunchTriggers);
      window.removeEventListener('popstate', processUrlLaunchTriggers);
      window.removeEventListener('focus', processUrlLaunchTriggers);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [handleStopGeneration, showMemoryToast]);

  const handleToggleDictation = useCallback(() => {
    stopSpokenReply();
    setIsSpeakingTts(false);
    if (dictationHandoffTimerRef.current !== null) {
      window.clearTimeout(dictationHandoffTimerRef.current);
      dictationHandoffTimerRef.current = null;
    }
    if (!dictation.isSupported) {
      haptics.medium();
      openOverlay('voice');
      return;
    }
    if (dictation.isListening) {
      setIsHandingOffToDictation(false);
      dictation.stop();
      setLiveTranscript('');
    } else if (settingsRef.current.wakeWord && overlay !== 'voice') {
      // Pause Background Live Voice first so Android releases hardware mic before Chat dictation starts
      setIsHandingOffToDictation(true);
      dictationHandoffTimerRef.current = window.setTimeout(() => {
        dictationHandoffTimerRef.current = null;
        dictation.start();
        setIsHandingOffToDictation(false);
      }, 110);
    } else {
      dictation.start();
    }
  }, [dictation, openOverlay, overlay]);

  const handleTouchStart = (e: React.TouchEvent) => {
    if (e.touches.length !== 1) {
      touchStartRef.current = null;
      return;
    }
    touchStartRef.current = { x: e.touches[0].clientX, y: e.touches[0].clientY };
  };

  const handleTouchMove = (e: React.TouchEvent) => {
    if (e.touches.length > 1) {
      touchStartRef.current = null;
    }
  };

  const handleTouchEnd = (e: React.TouchEvent) => {
    if (!touchStartRef.current || e.changedTouches.length !== 1 || e.touches.length > 0) {
      touchStartRef.current = null;
      return;
    }
    const dx = e.changedTouches[0].clientX - touchStartRef.current.x;
    const dy = e.changedTouches[0].clientY - touchStartRef.current.y;
    touchStartRef.current = null;

    if (Math.abs(dx) > 64 && Math.abs(dx) > Math.abs(dy) * 1.4) {
      if (dx < 0 && activePane === 'hub') {
        haptics.light();
        setActivePane('chat');
      } else if (dx > 0 && activePane === 'chat') {
        haptics.light();
        setActivePane('hub');
      }
    }
  };

  const liveMemoryContext = useMemo(() => {
    const parts: string[] = [];
    const memBlock = buildMemoryPromptBlock(memories, '', 12);
    if (memBlock) parts.push(memBlock);
    const timelineBlock = buildConversationTimelinePromptBlock(conversationLedger, 12, 1700);
    if (timelineBlock) parts.push(timelineBlock);
    const navBlock = buildNavigationGuidesPromptBlock(navigationGuides, '', 12);
    if (navBlock) parts.push(navBlock);
    return parts.join('\n\n');
  }, [memories, conversationLedger, navigationGuides]);
  const savedUserName = useMemo(() => extractUserNameFromMemories(memories), [memories]);

  const activeSession = useMemo(
    () => (activeSessionId ? sessions.find((s) => s.id === activeSessionId) ?? null : null),
    [sessions, activeSessionId]
  );
  const unpinnedSessionsCount = useMemo(
    () => sessions.filter((s) => !s.isPinned).length,
    [sessions]
  );
  const totalChatMessagesCount = useMemo(
    () => sessions.reduce((sum, s) => sum + (s.messageCount || 0), 0),
    [sessions]
  );

  const latestAiMessage = useMemo(() => {
    const raw = [...messages]
      .reverse()
      .find((m) => m.role === 'ai' && !m.isError && m.text.trim())?.text;
    if (raw) return stripMarkdownPreview(raw);
    const fallbackPreview = sessions[0]?.lastMessagePreview?.trim();
    return fallbackPreview || undefined;
  }, [messages, sessions]);

  const handleToggleWakeWord = useCallback(
    () => updateSetting('wakeWord', !settingsRef.current.wakeWord),
    [updateSetting]
  );

  const handleToggleBackgroundMute = useCallback(() => {
    setBgVoiceMuteSignal((n) => n + 1);
  }, []);

  const handleInterruptBackgroundVoice = useCallback(() => {
    setBgVoiceInterruptSignal((n) => n + 1);
  }, []);

  const handleUnlockBackgroundAudio = useCallback(() => {
    setBgVoiceUnlockSignal((n) => n + 1);
  }, []);

  const handleBackgroundVoiceSnapshot = useCallback((snapshot: LiveVoiceBackgroundSnapshot) => {
    setBackgroundVoiceState((prev) => {
      if (
        prev &&
        prev.status === snapshot.status &&
        prev.transportMode === snapshot.transportMode &&
        prev.isMuted === snapshot.isMuted &&
        prev.isListening === snapshot.isListening &&
        prev.isSpeaking === snapshot.isSpeaking &&
        prev.userCaption === snapshot.userCaption &&
        prev.aiCaption === snapshot.aiCaption &&
        prev.toolStatusBanner === snapshot.toolStatusBanner &&
        prev.needsAudioUnlock === snapshot.needsAudioUnlock &&
        prev.errorMsg === snapshot.errorMsg
      ) {
        return prev;
      }
      return snapshot;
    });
  }, []);

  // Auto-pause background Live Voice during Launch Intro, Live Camera, Chat mic dictation, keyboard input, Chat TTS, or Manual Call Takeover
  const isBackgroundVoicePaused =
    Boolean(manualTakeoverBanner) ||
    (overlay !== 'voice' &&
      (introPhase !== 'done' ||
        overlay === 'camera' ||
        dictation.isListening ||
        isHandingOffToDictation ||
        viewport.shouldYieldMicForInput ||
        isProcessing ||
        isSpeakingTts));

  const handlePreviewVoice = useCallback(
    (engine: VoiceEngineType) => {
      const name = savedUserName || 'Sir';
      const lockedLang = getLockedAssistantLanguage();
      const sample =
        lockedLang === 'english'
          ? `Good day, ${name}. I am JARVIS, at your service.`
          : lockedLang === 'benglish'
            ? `Nomoshkar ${name}. Ami JARVIS, aapnar shebay prostut.`
            : `Namaste ${name}. Main JARVIS hoon, aapki seva mein haazir.`;
      setVoicePreviewError(null);
      setVoicePreviewBusy(true);
      void speakAndTrack(sample, engine, {
        awaitModelDownload: true,
        onError: (msg) => setVoicePreviewError(msg),
      }).finally(() => {
        setVoicePreviewBusy(false);
      });
    },
    [savedUserName, speakAndTrack]
  );

  const overlayRef = useRef(overlay);
  const dictationListeningRef = useRef(dictation.isListening);
  overlayRef.current = overlay;
  dictationListeningRef.current = dictation.isListening;

  // Durable Multi-Layer Reminder Engine Lifecycle + Active-Call Coexistence Hooks
  useEffect(() => {
    const unsub = subscribeReminders(setReminders);
    const clock = setInterval(() => setReminderNowMs(Date.now()), 10_000);
    startReminderScheduler();
    return () => {
      unsub();
      clearInterval(clock);
      stopReminderScheduler();
    };
  }, []);

  useEffect(() => {
    registerOpenRemindersHandler((highlightId) => {
      handleOpenReminders('upcoming', highlightId ?? null);
    });
  }, [handleOpenReminders]);

  useEffect(() => {
    configureReminderAlertHooks({
      isMediaSessionActive: () =>
        overlayRef.current === 'voice' ||
        overlayRef.current === 'camera' ||
        dictationListeningRef.current,
      speakReminder: (text) => {
        void speakAndTrack(text);
      },
      getAssistantLanguage: () => getLockedAssistantLanguage(),
    });
  }, [speakAndTrack]);

  // Real-Time JARVIS Phone Bridge Manual Takeover & AI Handover Subscriptions (<150ms Live Voice abort)
  useEffect(() => {
    const unsubTakeover = subscribeJarvisPhoneUserTakeover((event) => {
      haptics.medium();
      stopSpokenReply();
      setIsSpeakingTts(false);
      setSpeakingMessageId(null);
      setBgVoiceInterruptSignal((s) => s + 1);
      setOverlay((prev) => (prev === 'voice' ? 'none' : prev));
      setVoiceAutoStartedFromUrl(false);
      setManualTakeoverBanner(event);
    });

    const unsubHandover = subscribeJarvisPhoneAiHandover((event) => {
      setManualTakeoverBanner(null);
      const label = event.contactName || event.phoneNumber || 'Caller';
      showMemoryToast(`JARVIS took over call with ${label}`);
    });

    const unsubCallEnded = subscribeNativeCallEnded(() => {
      setManualTakeoverBanner(null);
    });

    return () => {
      unsubTakeover();
      unsubHandover();
      unsubCallEnded();
    };
  }, [showMemoryToast]);

  const upcomingReminders = useMemo(
    () =>
      reminders.filter(
        (r) => r.status === 'scheduled' || r.status === 'snoozed' || r.status === 'ringing'
      ),
    [reminders]
  );
  const missedRemindersCount = useMemo(
    () => reminders.filter((r) => r.status === 'missed').length,
    [reminders]
  );
  const imminentReminder = useMemo(() => {
    for (const r of upcomingReminders) {
      if (r.status === 'ringing') return r;
      const diff = Date.parse(r.triggerAtUtc) - reminderNowMs;
      if (diff >= 0 && diff <= 15 * 60_000) return r;
    }
    return null;
  }, [upcomingReminders, reminderNowMs]);
  const nextReminderLabel = useMemo(() => {
    const first = upcomingReminders[0];
    if (!first) return null;
    return `${first.title} · ${formatReminderLocalTime(first.triggerAtUtc, first.timezone)}`;
  }, [upcomingReminders]);

  const activeDesktopStage: DesktopStageId =
    overlay === 'voice'
      ? 'voice'
      : overlay === 'camera'
        ? 'camera'
        : remindersOpen
          ? 'reminders'
          : activePane;

  // Desktop Keyboard Shortcuts (Ctrl/Cmd + K, /, Ctrl/Cmd + B, Ctrl/Cmd + ., Escape)
  useEffect(() => {
    if (!viewport.isCommandCenterShell) return;

    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const isEditable =
        Boolean(target) &&
        (target?.tagName === 'INPUT' ||
          target?.tagName === 'TEXTAREA' ||
          target?.tagName === 'SELECT' ||
          target?.isContentEditable);

      const mod = e.metaKey || e.ctrlKey;

      if (mod && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        if (activeDesktopStage === 'hub' && commandInputRef.current) {
          commandInputRef.current.focus();
        } else {
          if (overlay === 'voice' || overlay === 'camera') {
            closeOverlay();
          }
          setActivePane('chat');
          window.setTimeout(() => {
            const chatTextarea = document.querySelector<HTMLTextAreaElement>('textarea');
            chatTextarea?.focus();
          }, 40);
        }
        return;
      }

      if (mod && e.key.toLowerCase() === 'b') {
        e.preventDefault();
        setSidebarCollapsed((v) => !v);
        return;
      }

      if (mod && e.key === '.') {
        e.preventDefault();
        setTelemetryOpen((v) => !v);
        return;
      }

      if (
        !mod &&
        !e.altKey &&
        !e.shiftKey &&
        e.key === '/' &&
        !isEditable &&
        overlay !== 'settings' &&
        overlay !== 'contacts' &&
        overlay !== 'autonomous' &&
        overlay !== 'history'
      ) {
        e.preventDefault();
        if (activeDesktopStage === 'hub' && commandInputRef.current) {
          commandInputRef.current.focus();
        } else {
          const chatTextarea = document.querySelector<HTMLTextAreaElement>('textarea');
          chatTextarea?.focus();
        }
        return;
      }

      if (e.key === 'Escape') {
        if (
          overlay === 'settings' ||
          overlay === 'contacts' ||
          overlay === 'autonomous' ||
          overlay === 'history'
        ) {
          e.preventDefault();
          closeOverlay();
        } else if (dictationRef.current.isListening) {
          e.preventDefault();
          handleToggleDictation();
        } else if (isSpeakingTts) {
          e.preventDefault();
          handleStopSpeaking();
        }
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [
    viewport.isCommandCenterShell,
    activeDesktopStage,
    overlay,
    closeOverlay,
    handleToggleDictation,
    isSpeakingTts,
    handleStopSpeaking,
  ]);

  const desktopStageTitle =
    activeDesktopStage === 'hub'
      ? 'Command Center'
      : activeDesktopStage === 'chat'
        ? 'Conversation'
        : activeDesktopStage === 'reminders'
          ? 'Reminders'
          : activeDesktopStage === 'voice'
            ? 'Voice Call'
            : 'Live Camera';

  const effectiveSidebarCollapsed = viewport.isTablet ? !sidebarCollapsed : sidebarCollapsed;

  return (
    <div className="h-full w-full cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col overflow-hidden select-none sm:select-auto">
      {/* Mobile Compact Top Bar (52px) — shown only below 768px so mobile APK remains 100% identical */}
      {!viewport.isCommandCenterShell && (
        <header className="shrink-0 pt-safe bg-[#F6F2EA] dark:bg-[#191512] border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] z-30">
          <div className="h-[52px] max-w-7xl mx-auto px-3 sm:px-6 flex items-center justify-between gap-2">
            <button
              type="button"
              onClick={() => {
                haptics.light();
                closeOverlay();
                setActivePane('hub');
              }}
              className="flex items-center gap-2.5 min-h-[44px] pr-2 text-left"
            >
              <div className="w-8 h-8 rounded-xl clay-btn-primary flex items-center justify-center shrink-0">
                <JarvisMark size={16} />
              </div>
              <span className="font-display text-sm font-bold tracking-[0.12em] text-[#1F1B18] dark:text-[#F4EEE6]">
                JARVIS
              </span>
            </button>

            <div className="flex items-center gap-1.5">
              <PWAInstallButton variant="compact" />
              <ReminderNotificationBell
                variant="mobile"
                onOpenReminders={handleOpenReminders}
              />
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  toggleTheme();
                }}
                aria-label={isDark ? 'Switch to light mode' : 'Switch to dark mode'}
                aria-pressed={isDark}
                title={isDark ? 'Switch to light mode' : 'Switch to dark mode'}
                className="min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#F0B46B] dark:hover:text-[#FFD49E]"
              >
                <motion.span
                  key={isDark ? 'sun' : 'moon'}
                  initial={{ rotate: -24, scale: 0.8, opacity: 0 }}
                  animate={{ rotate: 0, scale: 1, opacity: 1 }}
                  transition={{ duration: 0.2, ease: [0.22, 1, 0.36, 1] }}
                  className="flex items-center justify-center transform-gpu"
                >
                  {isDark ? <Sun size={17} /> : <Moon size={17} />}
                </motion.span>
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  handleOpenContacts();
                }}
                aria-label="Google Contacts"
                className="min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]"
              >
                <Users size={17} />
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  openOverlay('history');
                }}
                aria-label="Conversation history"
                className="min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]"
              >
                <History size={17} />
              </button>
              <button
                ref={settingsBtnRef}
                type="button"
                onClick={() => {
                  haptics.light();
                  if (overlay === 'settings') {
                    closeOverlay();
                  } else {
                    openOverlay('settings');
                  }
                }}
                aria-label="Settings"
                aria-expanded={overlay === 'settings'}
                className="relative min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] overflow-visible"
              >
                {settingsRippleKey > 0 && (
                  <span key={settingsRippleKey} className="water-ripple-ring" aria-hidden="true" />
                )}
                <motion.span
                  animate={{
                    rotate: overlay === 'settings' ? 68 : 0,
                    scale: overlay === 'settings' ? 1.05 : 1,
                  }}
                  transition={{ duration: 0.28, ease: [0.22, 1, 0.36, 1] }}
                  className="flex items-center justify-center transform-gpu"
                >
                  <Settings size={17} />
                </motion.span>
              </button>
            </div>
          </div>
        </header>
      )}

      <OfflineIndicator />

      {/* Subtle Floating Memory / App Status Toast */}
      <AnimatePresence>
        {memoryToast && (
          <motion.div
            initial={{ opacity: 0, y: -12, scale: 0.94 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, y: -10, scale: 0.94 }}
            transition={{ duration: 0.2, ease: [0.22, 1, 0.36, 1] }}
            className="fixed top-16 left-1/2 -translate-x-1/2 z-[80] pointer-events-none"
          >
            <div className="rounded-2xl clay-card px-3.5 py-2 flex items-center gap-2 text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9]">
              <Brain size={14} className="text-[#C94B30] dark:text-[#F07A5B]" />
              <span>{memoryToast}</span>
            </div>
          </motion.div>
        )}
      </AnimatePresence>

      {/* Isolated Countdown Timer Bar on Mobile */}
      {!viewport.isCommandCenterShell && (
        <ActiveTimersBar
          timers={activeTimers}
          onMarkCompleted={handleMarkTimersCompleted}
          onDismiss={handleDismissTimer}
        />
      )}

      {/* Dual-Target Main Layout Shell */}
      <div className="flex-1 min-h-0 w-full flex overflow-hidden relative">
        {/* ZONE A: Left Collapsible Navigation Sidebar (Desktop & Tablet >= 768px) */}
        {viewport.isCommandCenterShell && (
          <DesktopSidebar
            activeStage={activeDesktopStage}
            collapsed={effectiveSidebarCollapsed}
            onToggleCollapse={() => setSidebarCollapsed((v) => !v)}
            onSelectStage={handleSelectDesktopStage}
            wakeWordEnabled={settings.wakeWord}
            backgroundVoice={backgroundVoiceState}
            onToggleWakeWord={handleToggleWakeWord}
            onToggleBackgroundMute={handleToggleBackgroundMute}
            language={settings.language}
            onCycleLanguage={handleCycleLanguage}
            isDark={isDark}
            onToggleTheme={toggleTheme}
            onOpenHistory={handleOpenHistory}
            onOpenSettings={handleOpenSettings}
            messageCount={messages.filter((m) => m.role !== 'system').length}
            reminderCount={upcomingReminders.length}
            missedReminderCount={missedRemindersCount}
          />
        )}

        {/* ZONE B: Center Fluid Workspace (Desktop 5-stage workspace OR Mobile swipeable 2-pane) */}
        <div className="flex-1 min-w-0 min-h-0 flex flex-col overflow-hidden relative">
          {/* Desktop Contextual Top Header Bar + Persistent Live System Telemetry Strip */}
          {viewport.isCommandCenterShell && (
            <header className="h-[48px] shrink-0 px-4 lg:px-5 border-b border-[#1F1B18]/[0.07] dark:border-white/[0.08] bg-[#F4EFE6]/85 dark:bg-[#14110F]/85 backdrop-blur-md flex items-center justify-between gap-3 z-20">
              <div className="flex items-center gap-2.5 min-w-0">
                <span className="font-display text-[13px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                  {desktopStageTitle}
                </span>
                {activeDesktopStage === 'chat' && (
                  <button
                    type="button"
                    onClick={() => {
                      haptics.light();
                      handleOpenHistory();
                    }}
                    title="Open conversation history drawer"
                    className={`h-7 px-2.5 rounded-lg text-[11px] font-medium inline-flex items-center gap-1.5 border transition-colors ${
                      overlay === 'history'
                        ? 'bg-[#C94B30]/12 dark:bg-[#E85D2A]/16 border-[#C94B30]/30 dark:border-[#E85D2A]/35 text-[#C94B30] dark:text-[#FF7E52]'
                        : 'border-[#1F1B18]/10 dark:border-white/10 text-[#6B6259] dark:text-[#A89C8E] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
                    }`}
                  >
                    <IconHistoryClock size={13} />
                    <span>History{sessions.length > 0 ? ` (${sessions.length})` : ''}</span>
                  </button>
                )}
              </div>

              {/* Persistent Live System Telemetry Strip (CPU, GPU, RAM, Bridge Status) visible across ALL Desktop Tabs */}
              <div className="flex items-center gap-2 shrink-0">
                <div
                  aria-label="Live Hardware Telemetry"
                  className="hidden sm:flex items-center divide-x divide-[#1F1B18]/[0.08] dark:divide-white/[0.08] rounded-lg border border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#1F1B18]/[0.025] dark:bg-white/[0.025] h-7 text-[11px] font-mono tabular-nums"
                >
                  {/* CPU Load */}
                  <div
                    title={
                      hardwareStats?.cpuPercent != null
                        ? `PC CPU Load: ${hardwareStats.cpuPercent}%`
                        : 'Connect Local PC Bridge for live CPU telemetry'
                    }
                    className="px-2.5 flex items-center gap-1.5 text-[#5A5148] dark:text-[#C9BEB0]"
                  >
                    <IconCpuChip size={13} className="text-[#7A7066] dark:text-[#8E8275]" />
                    <span className="text-[10px] text-[#7A7066] dark:text-[#8E8275]">CPU</span>
                    <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                      {bridgeHealth?.online && hardwareStats?.cpuPercent != null
                        ? `${Math.round(hardwareStats.cpuPercent)}%`
                        : '—'}
                    </span>
                    <span className="hidden xl:inline-flex w-6 h-1 rounded-full bg-[#1F1B18]/10 dark:bg-white/10 overflow-hidden">
                      <span
                        className="h-full rounded-full bg-[#C94B30] dark:bg-[#E85D2A] transition-all duration-300"
                        style={{
                          width: `${
                            bridgeHealth?.online && hardwareStats?.cpuPercent != null
                              ? Math.min(100, Math.max(4, Math.round(hardwareStats.cpuPercent)))
                              : 0
                          }%`,
                        }}
                      />
                    </span>
                  </div>

                  {/* GPU Load */}
                  <div
                    title={
                      hardwareStats?.gpuPercent != null
                        ? `PC GPU Load: ${hardwareStats.gpuPercent}%`
                        : 'GPU Load (requires NVIDIA SMI / Local PC Bridge)'
                    }
                    className="px-2.5 flex items-center gap-1.5 text-[#5A5148] dark:text-[#C9BEB0]"
                  >
                    <IconGpuCore size={13} className="text-[#7A7066] dark:text-[#8E8275]" />
                    <span className="text-[10px] text-[#7A7066] dark:text-[#8E8275]">GPU</span>
                    <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                      {bridgeHealth?.online && hardwareStats?.gpuPercent != null
                        ? `${Math.round(hardwareStats.gpuPercent)}%`
                        : '—'}
                    </span>
                    <span className="hidden xl:inline-flex w-6 h-1 rounded-full bg-[#1F1B18]/10 dark:bg-white/10 overflow-hidden">
                      <span
                        className="h-full rounded-full bg-[#2C6769] dark:bg-[#63BEB9] transition-all duration-300"
                        style={{
                          width: `${
                            bridgeHealth?.online && hardwareStats?.gpuPercent != null
                              ? Math.min(100, Math.max(4, Math.round(hardwareStats.gpuPercent)))
                              : 0
                          }%`,
                        }}
                      />
                    </span>
                  </div>

                  {/* RAM Usage */}
                  <div
                    title={
                      hardwareStats?.ramUsedGb != null && hardwareStats?.ramTotalGb != null
                        ? `PC RAM: ${hardwareStats.ramUsedGb.toFixed(1)} GB / ${hardwareStats.ramTotalGb.toFixed(1)} GB (${Math.round(hardwareStats.ramPercent ?? 0)}%)`
                        : 'Connect Local PC Bridge for live RAM telemetry'
                    }
                    className="px-2.5 flex items-center gap-1.5 text-[#5A5148] dark:text-[#C9BEB0]"
                  >
                    <IconRamModule size={13} className="text-[#7A7066] dark:text-[#8E8275]" />
                    <span className="text-[10px] text-[#7A7066] dark:text-[#8E8275]">RAM</span>
                    <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                      {bridgeHealth?.online &&
                      hardwareStats?.ramUsedGb != null &&
                      hardwareStats?.ramTotalGb != null
                        ? `${hardwareStats.ramUsedGb.toFixed(1)}/${Math.round(hardwareStats.ramTotalGb)}GB`
                        : bridgeHealth?.online && hardwareStats?.ramPercent != null
                          ? `${Math.round(hardwareStats.ramPercent)}%`
                          : '—'}
                    </span>
                    <span className="hidden xl:inline-flex w-6 h-1 rounded-full bg-[#1F1B18]/10 dark:bg-white/10 overflow-hidden">
                      <span
                        className="h-full rounded-full bg-[#10B981] transition-all duration-300"
                        style={{
                          width: `${
                            bridgeHealth?.online && hardwareStats?.ramPercent != null
                              ? Math.min(100, Math.max(4, Math.round(hardwareStats.ramPercent)))
                              : 0
                          }%`,
                        }}
                      />
                    </span>
                  </div>

                  {/* Live PC Bridge Status Segment */}
                  <button
                    type="button"
                    onClick={() => {
                      haptics.light();
                      handleOpenSettings();
                    }}
                    title={
                      bridgeHealth?.online
                        ? `PC Bridge Online${bridgeHealth.latencyMs ? ` (${bridgeHealth.latencyMs}ms)` : ''} — configured in Settings`
                        : 'PC Bridge Standby — open Settings to configure'
                    }
                    className="px-2.5 h-full flex items-center gap-1.5 hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] transition-colors"
                  >
                    <span
                      className={`w-1.5 h-1.5 rounded-full shrink-0 ${
                        bridgeHealth?.online ? 'bg-[#10B981]' : 'bg-[#8A8075]'
                      }`}
                    />
                    <span className="font-sans text-[11px] font-medium text-[#1F1B18] dark:text-[#F4EEE6]">
                      {bridgeHealth?.online ? 'Bridge Online' : 'Bridge Standby'}
                    </span>
                    {bridgeHealth?.online && typeof bridgeHealth.latencyMs === 'number' && (
                      <span className="text-[10px] text-[#7A7066] dark:text-[#8E8275] hidden lg:inline">
                        {bridgeHealth.latencyMs}ms
                      </span>
                    )}
                  </button>

                  {/* Imminent Reminder Segment (<15m only — keeps Telemetry Strip clean) */}
                  {imminentReminder && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        handleOpenReminders('upcoming', imminentReminder.id);
                      }}
                      title={`Upcoming reminder: ${imminentReminder.title}`}
                      className="px-2.5 h-full flex items-center gap-1.5 text-[#C94B30] dark:text-[#FF7E52] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] transition-colors"
                    >
                      <IconReminderBell size={12} />
                      <span className="font-mono text-[10px] font-semibold tabular-nums">
                        {imminentReminder.status === 'ringing'
                          ? 'Now'
                          : formatReminderCountdown(imminentReminder.triggerAtUtc, reminderNowMs)}
                      </span>
                    </button>
                  )}
                </div>

                <ReminderNotificationBell
                  variant="desktop"
                  onOpenReminders={handleOpenReminders}
                />

                <PWAInstallButton variant="compact" />

                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    setTelemetryOpen((v) => !v);
                  }}
                  title="Toggle System Drawer (Ctrl+.)"
                  aria-expanded={telemetryOpen}
                  className={`h-7 px-2.5 rounded-lg border text-[11px] font-medium inline-flex items-center gap-1.5 transition-colors ${
                    telemetryOpen
                      ? 'bg-[#1F1B18]/[0.07] dark:bg-white/[0.08] border-[#1F1B18]/20 dark:border-white/20 text-[#1F1B18] dark:text-[#F4EEE6]'
                      : 'bg-[#1F1B18]/[0.025] dark:bg-white/[0.025] border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#6B6259] dark:text-[#A89C8E] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
                  }`}
                >
                  <IconPanelDrawer size={13} />
                  <span className="hidden md:inline">Drawer</span>
                  <kbd className="hidden lg:inline-flex items-center px-1 py-0.2 rounded text-[9px] font-mono bg-[#1F1B18]/[0.06] dark:bg-white/[0.08]">
                    Ctrl .
                  </kbd>
                </button>
              </div>
            </header>
          )}

          {viewport.isCommandCenterShell && activeTimers.length > 0 && (
            <ActiveTimersBar
              timers={activeTimers}
              onMarkCompleted={handleMarkTimersCompleted}
              onDismiss={handleDismissTimer}
            />
          )}

          {/* Main Active Center Stage */}
          <main
            className="flex-1 min-h-0 w-full relative overflow-hidden flex flex-col"
            onTouchStart={!viewport.isCommandCenterShell ? handleTouchStart : undefined}
            onTouchMove={!viewport.isCommandCenterShell ? handleTouchMove : undefined}
            onTouchEnd={!viewport.isCommandCenterShell ? handleTouchEnd : undefined}
            onTouchCancel={
              !viewport.isCommandCenterShell
                ? () => {
                    touchStartRef.current = null;
                  }
                : undefined
            }
          >
            {/* Stage 1: Command Center (VoiceHub) */}
            <section
              aria-label="Voice Hub"
              className={`h-full w-full ${
                viewport.isCommandCenterShell
                  ? activeDesktopStage === 'hub'
                    ? 'block'
                    : 'hidden'
                  : activePane === 'hub'
                    ? 'block'
                    : 'hidden'
              }`}
            >
              <VoiceHub
                userName={savedUserName}
                introPhase={introPhase}
                isListening={dictation.isListening}
                isProcessing={isProcessing}
                isSpeakingTts={isSpeakingTts}
                liveTranscript={liveTranscript}
                latestAiMessage={latestAiMessage}
                hasConversation={messages.length > 0 || sessions.length > 0}
                isOnline={isOnline}
                suggestions={QUICK_SUGGESTIONS}
                wakeWordEnabled={settings.wakeWord}
                backgroundVoice={backgroundVoiceState}
                isDesktopCommandCenter={viewport.isCommandCenterShell}
                attachments={attachments}
                isPreparingMedia={isPreparingMedia}
                commandInputRef={commandInputRef}
                onSendCommand={handleSendFromCommandCenter}
                onStopGeneration={handleStopGeneration}
                onSelectMediaFiles={handleSelectMediaFiles}
                onRemoveAttachment={handleRemoveAttachment}
                onToggleWakeWord={handleToggleWakeWord}
                onToggleBackgroundMute={handleToggleBackgroundMute}
                onInterruptBackgroundVoice={handleInterruptBackgroundVoice}
                onUnlockBackgroundAudio={handleUnlockBackgroundAudio}
                onToggleListening={handleToggleDictation}
                onStopSpeaking={handleStopSpeaking}
                onOpenLiveVoice={handleOpenLiveVoice}
                onOpenLiveVision={handleOpenLiveVision}
                onOpenReminders={handleOpenRemindersUpcoming}
                upcomingRemindersCount={upcomingReminders.length}
                missedRemindersCount={missedRemindersCount}
                nextReminderLabel={nextReminderLabel}
                onOpenChat={handleOpenChatPane}
                onOpenSettings={handleOpenSettings}
                onSelectSuggestion={handleSelectSuggestion}
              />
            </section>

            {/* Stage 1.5: Dedicated Reminders Workspace (Desktop) */}
            {viewport.isCommandCenterShell && activeDesktopStage === 'reminders' && (
              <section
                aria-label="Reminders Workspace"
                className="h-full w-full min-h-0 block"
              >
                <Suspense fallback={null}>
                  <LazyRemindersPage
                    mode="desktop"
                    initialFilter={remindersFilter}
                    highlightId={remindersHighlightId}
                  />
                </Suspense>
              </section>
            )}

            {/* Stage 2: Conversation Workspace */}
            <section
              aria-label="Chat Workspace"
              className={`h-full w-full min-h-0 ${
                viewport.isCommandCenterShell
                  ? activeDesktopStage === 'chat'
                    ? 'flex'
                    : 'hidden'
                  : activePane === 'chat'
                    ? 'block'
                    : 'hidden'
              }`}
            >
              <div className="flex-1 min-w-0 h-full">
                <ChatWorkspace
                  messages={messages}
                  attachments={attachments}
                  attachmentNotice={attachmentNotice}
                  isPreparingMedia={isPreparingMedia}
                  isListening={dictation.isListening}
                  liveTranscript={liveTranscript}
                  isProcessing={isProcessing}
                  isSpeakingTts={isSpeakingTts}
                  speakingMessageId={speakingMessageId}
                  activeToolLabel={activeToolLabel}
                  isOnline={isOnline}
                  activeSessionTitle={activeSession?.title ?? null}
                  activeSessionPinned={Boolean(activeSession?.isPinned)}
                  onOpenHistory={handleOpenHistory}
                  onNewChat={handleNewChat}
                  onSend={handleSendFromChat}
                  onStopGeneration={handleStopGeneration}
                  onToggleListening={handleToggleDictation}
                  onToggleSpeakMessage={handleToggleSpeakMessage}
                  onClearChat={handleClearChat}
                  onSelectMediaFiles={handleSelectMediaFiles}
                  onRemoveAttachment={handleRemoveAttachment}
                  onDismissAttachmentNotice={handleDismissAttachmentNotice}
                  onOpenSettings={handleOpenSettings}
                  onOpenContacts={viewport.isCommandCenterShell ? undefined : handleOpenContacts}
                  onEditUserMessage={handleEditUserMessage}
                  onRetryAiMessage={handleRetryAiMessage}
                  onConfirmAutomation={handleConfirmAutomation}
                  onCancelAutomation={handleCancelAutomation}
                  isMobileLayout={!viewport.isCommandCenterShell}
                  isMobileKeyboardOpen={!viewport.isCommandCenterShell && viewport.isKeyboardOpen}
                />
              </div>
            </section>

            {/* Unified Live Voice (Persistent Background + Inline Desktop Stage OR Mobile Fullscreen) & Live Camera */}
            <Suspense fallback={null}>
              {(settings.wakeWord || overlay === 'voice') && (
                <LazyLiveVoiceMode
                  key="unified-live-voice-session"
                  presentationMode={
                    overlay === 'voice'
                      ? viewport.isCommandCenterShell
                        ? 'inline'
                        : 'fullscreen'
                      : 'background'
                  }
                  paused={isBackgroundVoicePaused}
                  backgroundKeepAlive={settings.wakeWord}
                  memoryContext={liveMemoryContext}
                  webSearchEnabled={settings.webSearch}
                  voiceEngine={settings.voiceEngine}
                  autoStartedFromUrl={voiceAutoStartedFromUrl}
                  muteToggleSignal={bgVoiceMuteSignal}
                  interruptSignal={bgVoiceInterruptSignal}
                  unlockAudioSignal={bgVoiceUnlockSignal}
                  onStatusSnapshot={handleBackgroundVoiceSnapshot}
                  onRecordLiveTurn={handleRecordLiveTurn}
                  onScheduleTimer={handleScheduleTimer}
                  onOpenSettings={handleOpenSettings}
                  onOpenContacts={viewport.isCommandCenterShell ? undefined : handleOpenContacts}
                  onPostDiagnosticToChat={handlePostDiagnosticToChat}
                  onClose={closeOverlay}
                  onEndCall={handleEndLiveVoice}
                  onSwitchToCamera={handleSwitchVoiceToCamera}
                />
              )}

              <AnimatePresence>
                {overlay === 'camera' && (
                  <LazyLiveVisionMode
                    key="live-camera-overlay"
                    presentationMode={viewport.isCommandCenterShell ? 'inline' : 'fullscreen'}
                    memoryContext={liveMemoryContext}
                    webSearchEnabled={settings.webSearch}
                    onRecordLiveTurn={handleRecordLiveTurn}
                    onClose={closeOverlay}
                    onCaptureToChat={handleCaptureToChat}
                  />
                )}
              </AnimatePresence>
            </Suspense>
          </main>
        </div>

        {/* ZONE C: Right Collapsible System Drawer (Collapsed by default, toggleable via Ctrl+.) */}
        {viewport.isCommandCenterShell && (
          <Suspense fallback={null}>
            <LazyDesktopTelemetryPanel
              isOpen={telemetryOpen}
              isDrawerMode={!viewport.isWideDesktop}
              onClosePanel={() => setTelemetryOpen(false)}
              bridgeHealth={bridgeHealth}
              bridgeUrl={getBridgeUrl()}
              isCheckingBridge={isCheckingBridge}
              onRefreshBridge={() => void refreshBridgeHealth()}
              onOpenPcAutomationStage={handleOpenSettings}
              onOpenReminders={() => handleOpenReminders('upcoming')}
              wakeWordEnabled={settings.wakeWord}
              backgroundVoice={backgroundVoiceState}
              onToggleWakeWord={handleToggleWakeWord}
              onToggleBackgroundMute={handleToggleBackgroundMute}
              onUnlockBackgroundAudio={handleUnlockBackgroundAudio}
              activeTimers={activeTimers}
              onDismissTimer={handleDismissTimer}
            />
          </Suspense>
        )}
      </div>

      {/* Permanently Mounted Fixed Mobile Dock (z-40) — Never Unmounted by Modals or Voice State */}
      {!viewport.isCommandCenterShell && (
        <GlassCottonDock
          activeTab={
            overlay === 'voice'
              ? 'voice'
              : overlay === 'camera'
                ? 'camera'
                : activePane
          }
          onSelectTab={handleSelectDockTab}
          isHiddenForIntro={introPhase !== 'ready' && introPhase !== 'done'}
          isTuckedForKeyboard={
            activePane === 'chat' &&
            overlay === 'none' &&
            !remindersOpen &&
            viewport.isKeyboardOpen
          }
        />
      )}

      {/* Fast GPU-Composited Settings Sheet with Lazy-Loaded Cards */}
      <MobileBottomSheet
        isOpen={overlay === 'settings'}
        onClose={closeOverlay}
        title="Settings"
        subtitle="Assistant capabilities, memory, and device automation"
        variant="water"
        originRect={settingsOriginRect}
      >
        <Suspense
          fallback={
            <div className="py-12 flex items-center justify-center gap-2 text-xs text-[#6B6259] dark:text-[#A89C8E]">
              <Loader2 size={15} className="animate-spin text-[#C94B30] dark:text-[#F07A5B]" />
              <span>Loading settings...</span>
            </div>
          }
        >
          <LazySettingsSheetContent
            settings={settings}
            wakeWordSupported={true}
            wakeWordPermissionDenied={Boolean(
              backgroundVoiceState?.status === 'error' &&
                backgroundVoiceState.errorMsg?.toLowerCase().includes('denied')
            )}
            wakeLockActive={screenWakeLockActive}
            savedUserName={savedUserName}
            memories={memories}
            navigationGuides={navigationGuides}
            onUpdateSetting={updateSetting}
            onPreviewVoice={handlePreviewVoice}
            onAddMemory={handleAddMemory}
            onUpdateMemory={handleUpdateMemory}
            onDeleteMemory={handleDeleteMemory}
            onClearMemories={handleClearMemories}
            onAddNavigationGuide={handleAddNavigationGuide}
            onUpdateNavigationGuide={handleUpdateNavigationGuide}
            onDeleteNavigationGuide={handleDeleteNavigationGuide}
            onClearNavigationGuides={handleClearNavigationGuides}
            onOpenContacts={viewport.isCommandCenterShell ? undefined : handleOpenContactsBlank}
            onOpenAutonomousCommunication={handleOpenAutonomousCommunication}
            isPreviewingVoice={voicePreviewBusy}
            voicePreviewError={voicePreviewError}
            chatSessionsCount={sessions.length}
            unpinnedSessionsCount={unpinnedSessionsCount}
            chatMessagesCount={totalChatMessagesCount}
            onRequestBulkClearHistory={setBulkClearModalMode}
          />
        </Suspense>
      </MobileBottomSheet>

      {/* Lazy-Loaded Google Contacts Sheet (Mobile only) */}
      {!viewport.isCommandCenterShell && overlay === 'contacts' && (
        <Suspense fallback={null}>
          <LazyGoogleContactsSheet
            isOpen={overlay === 'contacts'}
            onClose={closeOverlay}
            initialQuery={contactsInitialQuery}
          />
        </Suspense>
      )}

      {/* Lazy-Loaded Autonomous Communication Sheet (Opened from Settings) */}
      {overlay === 'autonomous' && (
        <Suspense fallback={null}>
          <LazyAutonomousCommunicationSheet
            isOpen={overlay === 'autonomous'}
            onClose={closeOverlay}
            onBackToSettings={handleOpenSettings}
            onSpeakText={(txt) =>
              void speakReply(txt, settingsRef.current.voiceEngine, {
                styleMode: 'call',
                onError: (msg) => showMemoryToast(msg),
              })
            }
          />
        </Suspense>
      )}

      {/* Unified Gemini-Style Slide-Out Multi-Session History Drawer (Desktop & Mobile) */}
      <HistoryDrawer
        isOpen={overlay === 'history'}
        onClose={closeOverlay}
        sessions={sessions}
        activeSessionId={activeSessionId}
        searchQuery={historySearchQuery}
        onSearchQueryChange={setHistorySearchQuery}
        searchHits={historySearchHits}
        isSearching={isSearchingHistory}
        onNewChat={handleNewChat}
        onSelectSession={(id) => void handleSelectSession(id)}
        onTogglePin={(id) => void handleTogglePinSession(id)}
        onRenameSession={(id, title) => void handleRenameSession(id, title)}
        onDeleteSession={handleDeleteSession}
        onRequestBulkClear={setBulkClearModalMode}
      />

      {/* 4-Second Undo Snackbar for Single-Session Soft Delete */}
      <UndoDeleteSnackbar
        pendingDelete={pendingDelete}
        onUndo={handleUndoDeleteSession}
        onDismiss={flushPendingDeleteNow}
        liftForMobileDock={!viewport.isCommandCenterShell && overlay === 'none' && !remindersOpen}
      />

      {/* Memory-Safe Bulk Clear Confirmation Modal (Unpinned or All Chats) */}
      <BulkClearHistoryModal
        mode={bulkClearModalMode}
        totalSessions={sessions.length}
        unpinnedSessions={unpinnedSessionsCount}
        onCancel={() => setBulkClearModalMode(null)}
        onConfirm={(mode) => void handleConfirmBulkClearHistory(mode)}
      />

      {/* Dedicated Full-Screen Reminders Page on Mobile */}
      {!viewport.isCommandCenterShell && remindersOpen && (
        <Suspense fallback={null}>
          <LazyRemindersPage
            mode="mobile"
            initialFilter={remindersFilter}
            highlightId={remindersHighlightId}
            onBack={() => setRemindersOpen(false)}
          />
        </Suspense>
      )}

      {/* Unified Live Autonomous Call HUD (Inbound & Outbound AI Calling + Pre-Call Geo-Language) */}
      <LiveAutonomousCallHud
        onSpeakText={(txt) =>
          void speakReply(txt, settingsRef.current.voiceEngine, {
            styleMode: 'call',
            onError: (msg) => showMemoryToast(msg),
          })
        }
      />

      {/* Sculpted Warm Cotton & 3D Clay Manual Takeover Confirmation Banner */}
      <AnimatePresence>
        {manualTakeoverBanner && (
          <motion.div
            key={`takeover-banner-${manualTakeoverBanner.callId}`}
            initial={{ opacity: 0, y: -14, scale: 0.97 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, y: -12, scale: 0.97 }}
            transition={{ duration: 0.22 }}
            className="fixed top-4 left-4 right-4 md:left-1/2 md:right-auto md:-translate-x-1/2 md:w-[440px] z-[88] rounded-3xl clay-card px-4 py-3 flex items-center justify-between gap-3"
            style={{ marginTop: 'env(safe-area-inset-top, 0px)' }}
          >
            <div className="flex items-center gap-3 min-w-0">
              <div className="w-10 h-10 rounded-2xl clay-btn-primary flex items-center justify-center shrink-0">
                <UserCheck size={17} />
              </div>
              <div className="min-w-0">
                <span className="text-[11px] font-semibold uppercase tracking-wider text-[#C94B30] dark:text-[#F07A5B]">
                  Manual Call Takeover Active
                </span>
                <p className="text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                  You took over the call
                  {manualTakeoverBanner.callerName
                    ? ` with ${manualTakeoverBanner.callerName}`
                    : ''}{' '}
                  — JARVIS Live Voice paused.
                </p>
              </div>
            </div>
            <button
              type="button"
              onClick={() => setManualTakeoverBanner(null)}
              aria-label="Dismiss manual takeover banner"
              className="w-11 h-11 rounded-2xl clay-btn-soft flex items-center justify-center text-[#5E544B] dark:text-[#C9BEB0] shrink-0"
            >
              <X size={16} />
            </button>
          </motion.div>
        )}
      </AnimatePresence>

      {/* Global Audio-Safe Active Reminder Alert Toast & Consolidated Missed Summary */}
      <ReminderAlertOverlay onOpenReminders={handleOpenReminders} />

      {/* In-Place Launch Choreography Director & Acoustic Signature (Zero Overlay Cut) */}
      {introPhase !== 'done' && (
        <JarvisLaunchIntro
          soundEnabled={true}
          onPhaseChange={setIntroPhase}
        />
      )}
    </div>
  );
}

export default function App() {
  return (
    <MotionConfig reducedMotion="user">
      <AppErrorBoundary>
        <JarvisShell />
      </AppErrorBoundary>
    </MotionConfig>
  );
}
