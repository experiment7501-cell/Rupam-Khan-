import { registerPlugin } from '@capacitor/core';
import type { AutomationLaunchAction, AutomationTier, VerificationReport } from '../types';
import {
  DEFAULT_NATIVE_BACKEND_URL,
  getApiRequestHeaders,
  getCustomApiKey,
  isNativeApp,
  resolveApiUrl,
} from './apiConfig';
import { registerNativeHapticDriver } from './haptics';
import { locateStoryDirect } from './directGemini';
import {
  ASSISTANT_LANGUAGE_META,
  getLockedAssistantLanguage,
  normalizeAssistantLanguage,
  setLockedAssistantLanguage,
} from './assistantPersonality';
import {
  loadNavigationGuides,
  searchNavigationGuides,
  upsertNavigationGuide,
} from './navigationGuides';
import {
  clearLastRetryableAction,
  getActionVerificationMode,
  getLastRetryableAction,
  isVoiceOrChatRetryCommand,
  normalizeActionVerificationMode,
  runWithClosedLoopVerification,
  setActionVerificationMode,
} from './verificationEngine';
import {
  buildTelegramCandidateNames,
  evaluateContactResolution,
  normalizePhoneDigitsLast10,
  rankContactsForQuery,
} from './contactMatcher';
import {
  recordDiagnosticEvent,
  registerDiagnosticBridgeProvider,
  registerNotesIssueSink,
} from './diagnosticCollector';
import {
  registerSelfInspectorBridgeTransport,
  runInspectOwnCodebaseTool,
  runSelfDiagnosticsTool,
} from './selfInspector';
import {
  buildRichLocalTimeContext,
  filterReminders,
  findRemindersByIdOrQuery,
  formatRecurrenceLabel,
  formatReminderCountdown,
  formatReminderLocalTime,
  getLocalTimezone,
  loadReminders,
  type ReminderKind,
  type ReminderListFilter,
  type ReminderPriority,
  type ReminderRecurrence,
} from './reminderStore';
import {
  createAndScheduleReminder,
  handleCompleteReminder,
  handleDeleteReminder,
  handleSnoozeReminder,
  registerReminderBridgeTransport,
  updateAndScheduleReminder,
} from './reminderScheduler';

export {
  clearLastRetryableAction,
  getActionVerificationMode,
  getLastRetryableAction,
  isVoiceOrChatRetryCommand,
  normalizeActionVerificationMode,
  setActionVerificationMode,
};

const STORAGE_BRIDGE_URL_KEY = 'jarvis_local_bridge_url_v1';
const STORAGE_BRIDGE_TOKEN_KEY = 'jarvis_local_bridge_token_v1';
const ENV_LOCAL_BRIDGE_URL = (
  (import.meta.env?.VITE_LOCAL_BRIDGE_URL as string | undefined) || ''
)
  .trim()
  .replace(/\/+$/, '');
export const DEFAULT_LOCAL_BRIDGE_URL = ENV_LOCAL_BRIDGE_URL || 'http://127.0.0.1:8765';

// Purge any legacy webhook localStorage keys from older versions on startup
if (typeof window !== 'undefined') {
  try {
    localStorage.removeItem('jarvis_mobile_webhook_url_v1');
    localStorage.removeItem('jarvis_master_webhook_apps_v1');
    localStorage.removeItem('jarvis_app_webhooks_v1');
  } catch {
    // ignore storage errors
  }
}

export function getBridgeUrl(): string {
  if (typeof window === 'undefined') return DEFAULT_LOCAL_BRIDGE_URL;
  try {
    return (localStorage.getItem(STORAGE_BRIDGE_URL_KEY) || DEFAULT_LOCAL_BRIDGE_URL).trim();
  } catch {
    return DEFAULT_LOCAL_BRIDGE_URL;
  }
}

export function isPrivateLanIpv4Host(hostname: string): boolean {
  const clean = hostname.trim();
  if (/^192\.168\.\d{1,3}\.\d{1,3}$/.test(clean)) return true;
  if (/^10\.\d{1,3}\.\d{1,3}\.\d{1,3}$/.test(clean)) return true;
  const m172 = /^172\.(\d{1,3})\.\d{1,3}\.\d{1,3}$/.exec(clean);
  if (m172) {
    const second = Number(m172[1]);
    return second >= 16 && second <= 31;
  }
  return false;
}

export function normalizeBridgeUrl(rawUrl: string): { ok: boolean; value: string; error?: string } {
  let trimmed = (rawUrl || '').trim();
  if (!trimmed) {
    return { ok: true, value: DEFAULT_LOCAL_BRIDGE_URL };
  }
  // Handle spoken/typed shorthand like "local host" or "local host:8765"
  trimmed = trimmed.replace(/^local\s+host\b/i, 'localhost');

  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(trimmed) && !/^https?:\/\//i.test(trimmed)) {
    return { ok: false, value: '', error: 'Use an http:// or https:// Desktop Bridge URL.' };
  }
  const hasExplicitScheme = /^https?:\/\//i.test(trimmed);
  const withScheme = hasExplicitScheme ? trimmed : `http://${trimmed}`;
  try {
    const parsed = new URL(withScheme);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      return { ok: false, value: '', error: 'Use an http:// or https:// Desktop Bridge URL.' };
    }
    const lowerHost = parsed.hostname.toLowerCase();
    const isLoopback = lowerHost === 'localhost' || lowerHost === '127.0.0.1';
    const isLanIp = isPrivateLanIpv4Host(lowerHost);

    // Canonicalize localhost -> 127.0.0.1 to avoid 300ms Windows IPv6 ::1 fallback latency
    if (lowerHost === 'localhost') {
      parsed.hostname = '127.0.0.1';
    }
    // Auto-append default bridge port 8765 when omitted on localhost / 127.0.0.1 / private LAN IP
    if (!parsed.port && parsed.protocol === 'http:' && (isLoopback || isLanIp)) {
      parsed.port = '8765';
    }
    const clean = parsed.origin.replace(/\/+$/, '');
    return { ok: true, value: clean };
  } catch {
    return {
      ok: false,
      value: '',
      error: 'Enter a valid PC Bridge address (e.g. http://192.168.1.10:8765 or localhost).',
    };
  }
}

export function setBridgeUrl(rawUrl: string): { ok: boolean; value: string; error?: string } {
  const normalized = normalizeBridgeUrl(rawUrl);
  if (!normalized.ok) return normalized;
  if (typeof window !== 'undefined' && typeof localStorage !== 'undefined') {
    localStorage.setItem(STORAGE_BRIDGE_URL_KEY, normalized.value);
  }
  invalidateBridgeHealthCache();
  return normalized;
}

export function getBridgeToken(): string {
  if (typeof window === 'undefined') return '';
  try {
    return (localStorage.getItem(STORAGE_BRIDGE_TOKEN_KEY) || '').trim();
  } catch {
    return '';
  }
}

export function setBridgeToken(token: string): void {
  if (typeof window === 'undefined') return;
  try {
    const trimmed = token.trim();
    if (!trimmed) localStorage.removeItem(STORAGE_BRIDGE_TOKEN_KEY);
    else localStorage.setItem(STORAGE_BRIDGE_TOKEN_KEY, trimmed);
  } catch {
    // ignore storage errors
  }
}



interface NativeAndroidResult {
  success: boolean;
  message: string;
  running?: boolean;
  active?: boolean;
  mode?: string;
  batteryPercent?: number;
  isCharging?: boolean;
  volumePercent?: number;
  torchEnabled?: boolean;
  torchStrengthSupported?: boolean;
  torchLevel?: number;
  torchMaxLevel?: number;
  torchPercent?: number;
  supported?: boolean;
  strengthSupported?: boolean;
  enabled?: boolean;
  level?: number;
  maxLevel?: number;
  defaultLevel?: number;
  percent?: number;
  handsFreeServiceRunning?: boolean;
  deviceModel?: string;
  androidVersion?: string;
}

export interface NativeTorchInfo {
  supported: boolean;
  strengthSupported: boolean;
  enabled: boolean;
  level: number;
  maxLevel: number;
  defaultLevel: number;
  percent: number;
  message?: string;
}

export interface NativePermissionsStatus {
  accessibility: boolean;
  callPhone: boolean;
  contacts: boolean;
  microphone?: boolean;
  camera?: boolean;
  notifications?: boolean;
  overlay: boolean;
  dndPolicy: boolean;
  writeSettings: boolean;
  batteryUnrestricted: boolean;
  screenShareActive: boolean;
  screenShareMode: 'media_projection' | 'accessibility' | 'none';
  canAccessibilityScreenshot: boolean;
  manufacturer?: string;
  oemSkin?: string;
}

export interface NativeScreenElement {
  index: number;
  text?: string;
  desc?: string;
  id?: string;
  role: string;
  clickable: boolean;
  editable: boolean;
  scrollable?: boolean;
  checked?: boolean;
  focused?: boolean;
  cx: number;
  cy: number;
  bounds: [number, number, number, number];
}

export interface NativeScreenInspectionResult {
  success: boolean;
  message: string;
  packageName?: string;
  screenWidth?: number;
  screenHeight?: number;
  elementCount?: number;
  elements?: NativeScreenElement[];
  imageBase64?: string;
}

export interface NativeScreenFrameEvent {
  imageBase64: string;
  screenWidth: number;
  screenHeight: number;
  packageName?: string;
  timestampMs: number;
  mode: 'media_projection' | 'accessibility';
}

export interface NativeScreenShareStateEvent {
  active: boolean;
  mode: 'media_projection' | 'accessibility' | 'none';
  message?: string;
}

export interface NativePhonebookContact {
  id: string;
  displayName: string;
  phones: string[];
}

export interface AndroidAutomationPluginInterface {
  setHandsFreeBackgroundService(options: {
    enabled: boolean;
    status?: string;
    nativeListen?: boolean;
    continuousConversation?: boolean;
    languageTag?: string;
  }): Promise<NativeAndroidResult>;
  setAudioFocusAndCommMode(options: {
    active: boolean;
    commMode?: boolean;
    duckOnly?: boolean;
  }): Promise<NativeAndroidResult>;
  setReplyAudioDucking(options: { speaking: boolean }): Promise<NativeAndroidResult>;
  setMicNoiseFilterLevel(options: { level: 'low' | 'balanced' | 'strict' }): Promise<NativeAndroidResult>;
  setThemeSurface(options: { isDark: boolean }): Promise<NativeAndroidResult>;
  isNativeDictationAvailable(): Promise<{ success: boolean; available: boolean }>;
  startNativeDictation(options: { languageTag?: string }): Promise<NativeAndroidResult>;
  stopNativeDictation(): Promise<NativeAndroidResult>;
  minimizeApp(): Promise<NativeAndroidResult>;
  openApp(options: { appName: string; packageName?: string }): Promise<NativeAndroidResult>;
  searchYouTube(options: { query: string; autoPlay?: boolean }): Promise<NativeAndroidResult>;
  sendWhatsApp(options: {
    phone?: string;
    contactName?: string;
    text: string;
    autoSend?: boolean;
  }): Promise<NativeAndroidResult>;
  videoCallWhatsApp(options: {
    phone?: string;
    contactName?: string;
  }): Promise<NativeAndroidResult>;
  sendInstagram(options: { username?: string; text: string; autoSend?: boolean }): Promise<NativeAndroidResult>;
  sendTelegram(options: {
    recipient?: string;
    candidateNames?: string[];
    text: string;
    mode?: string;
    autoSend?: boolean;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      matchedContact?: string;
      matchStage?: string;
      candidates?: string[];
    }
  >;
  sendFacebook(options: {
    recipient?: string;
    candidateNames?: string[];
    text: string;
    mode?: string;
    autoSend?: boolean;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      matchedContact?: string;
      matchStage?: string;
      candidates?: string[];
    }
  >;
  openWhatsAppStatus(options?: {
    contactName?: string;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      matchedContact?: string;
      matchStage?: string;
    }
  >;
  openInstagramStories(options?: {
    username?: string;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      matchedContact?: string;
      matchStage?: string;
    }
  >;
  openFacebookStories(options?: {
    username?: string;
    contactName?: string;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      matchedContact?: string;
      matchStage?: string;
    }
  >;
  tapStoryAtCoordinates(options: {
    app: string;
    x: number;
    y: number;
    label?: string;
  }): Promise<
    NativeAndroidResult & {
      requiresAccessibility?: boolean;
      status?: string;
      viewerOpened?: boolean;
      matchedContact?: string;
    }
  >;
  controlStoryViewer(options: {
    action: string;
    count?: number;
    app?: string;
  }): Promise<NativeAndroidResult & { requiresAccessibility?: boolean }>;
  makeCall(options: {
    phoneNumber?: string;
    contactName?: string;
    direct?: boolean;
  }): Promise<NativeAndroidResult>;
  sendSms(options: { phoneNumber: string; message?: string }): Promise<NativeAndroidResult>;
  setAlarmOrTimer(options: {
    type: 'alarm' | 'timer';
    title?: string;
    hour?: number;
    minute?: number;
    seconds?: number;
  }): Promise<NativeAndroidResult>;
  setVolumePercent(options: { level: number; stream?: string }): Promise<NativeAndroidResult>;
  mediaControl(options: { command: string }): Promise<NativeAndroidResult>;
  getDeviceStatus(): Promise<NativeAndroidResult>;
  getTorchInfo(): Promise<NativeAndroidResult>;
  setTorchIntensity(options: { percent?: number; level?: number }): Promise<NativeAndroidResult>;
  vibrateHaptic(options: {
    durationMs?: number;
    intensity: number;
    pattern?: number[];
  }): Promise<NativeAndroidResult>;
  shareText(options: { title?: string; text: string }): Promise<NativeAndroidResult>;
  closeApp(options: { appName: string; packageName?: string }): Promise<NativeAndroidResult & { requiresAccessibility?: boolean }>;
  clearRecentApps(): Promise<NativeAndroidResult & { requiresAccessibility?: boolean }>;
  detectNotesApp(): Promise<
    NativeAndroidResult & {
      installed?: boolean;
      packageName?: string;
      appName?: string;
    }
  >;
  saveNoteToExternalApp(options: {
    title?: string;
    body: string;
    returnToPrevious?: boolean;
  }): Promise<
    NativeAndroidResult & {
      status?: string;
      packageName?: string;
      appName?: string;
      requiresAccessibility?: boolean;
    }
  >;
  recordBackgroundIssue(options: {
    fingerprint: string;
    category: string;
    severity: string;
    source: string;
    message: string;
    timestamp: string;
  }): Promise<NativeAndroidResult & { pendingCount?: number }>;
  flushBackgroundIssuesToNotes(options?: {
    force?: boolean;
    noteTitle?: string;
    noteBody?: string;
    fingerprints?: string[];
  }): Promise<
    NativeAndroidResult & {
      deferred?: boolean;
      savedCount?: number;
      status?: string;
      packageName?: string;
      appName?: string;
      requiresAccessibility?: boolean;
    }
  >;
  systemControl(options: {
    action: string;
    value?: number;
    text?: string;
    title?: string;
  }): Promise<
    NativeAndroidResult & {
      clipboard?: string;
      status?: string;
      packageName?: string;
      appName?: string;
      requiresAccessibility?: boolean;
    }
  >;
  uiAutomation(options: {
    command: string;
    target?: string;
    text?: string;
    direction?: string;
    count?: number;
    submit?: boolean;
    elementIndex?: number;
    x?: number;
    y?: number;
    toX?: number;
    toY?: number;
    normalized?: boolean;
  }): Promise<NativeAndroidResult>;
  getPermissionsStatus(): Promise<NativePermissionsStatus>;
  isAccessibilityEnabled(): Promise<{ enabled: boolean; message?: string }>;
  openAccessibilitySettings(): Promise<NativeAndroidResult>;
  isCallPermissionGranted(): Promise<{ granted: boolean; message?: string }>;
  requestCallPermission(): Promise<{ success: boolean; granted: boolean; message?: string }>;
  isContactsPermissionGranted(): Promise<{ granted: boolean; message?: string }>;
  requestContactsPermission(): Promise<{ success: boolean; granted: boolean; message?: string }>;
  requestMicrophonePermission(): Promise<{ success: boolean; granted: boolean; message?: string }>;
  requestCameraPermission(): Promise<{ success: boolean; granted: boolean; message?: string }>;
  requestNotificationPermission(): Promise<{ success: boolean; granted: boolean; message?: string }>;
  openOverlaySettings(): Promise<NativeAndroidResult>;
  openDndPolicySettings(): Promise<NativeAndroidResult>;
  openWriteSettingsPermission(): Promise<NativeAndroidResult>;
  openOemAutoStartSettings(): Promise<NativeAndroidResult>;
  startScreenShare(options?: {
    mode?: 'auto' | 'media_projection' | 'accessibility';
    intervalMs?: number;
  }): Promise<NativeAndroidResult>;
  stopScreenShare(): Promise<NativeAndroidResult>;
  getScreenShareStatus(): Promise<{
    active: boolean;
    mode: 'media_projection' | 'accessibility' | 'none';
    canAccessibilityScreenshot: boolean;
  }>;
  captureScreen(): Promise<{
    success: boolean;
    imageBase64?: string;
    screenWidth?: number;
    screenHeight?: number;
    packageName?: string;
    mode?: string;
    message: string;
  }>;
  inspectScreen(options?: {
    includeScreenshot?: boolean;
    forceFresh?: boolean;
  }): Promise<NativeScreenInspectionResult>;
  searchDeviceContacts(options: { query: string; limit?: number }): Promise<{
    success: boolean;
    permissionRequired?: boolean;
    count?: number;
    contacts: NativePhonebookContact[];
    message?: string;
  }>;
  listDeviceContacts(options?: { limit?: number }): Promise<{
    success: boolean;
    permissionRequired?: boolean;
    count?: number;
    contacts: NativePhonebookContact[];
    message?: string;
  }>;
  savePersistentBackupToDocuments(options: { json: string }): Promise<{
    success: boolean;
    path?: string;
    message?: string;
  }>;
  loadPersistentBackupFromDocuments(): Promise<{
    success: boolean;
    json?: string;
    message?: string;
  }>;
  bridgeHttpRequest(options: {
    url: string;
    method: 'GET' | 'POST';
    token?: string;
    body?: string;
    timeoutMs?: number;
  }): Promise<{
    success: boolean;
    status: number;
    body?: string;
    timeout?: boolean;
    error?: string;
  }>;
  addListener(
    eventName: 'nativeBackgroundCommand',
    listenerFunc: (event: {
      command?: string;
      rawTranscript?: string;
      confidence?: number;
      hasExplicitConfidence?: boolean;
      isLowConfidence?: boolean;
      mediaActive?: boolean;
    }) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'nativeScreenFrame',
    listenerFunc: (event: NativeScreenFrameEvent) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'nativeScreenShareState',
    listenerFunc: (event: NativeScreenShareStateEvent) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'nativeTorchState',
    listenerFunc: (event: NativeAndroidResult) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'nativeAudioStreamChunk',
    listenerFunc: (event: {
      audioBase64?: string;
      rms?: number;
      mediaActive?: boolean;
      assistantSpeaking?: boolean;
      activeSpeech?: boolean;
    }) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'nativeDictationEvent',
    listenerFunc: (event: {
      type?: 'ready' | 'partial' | 'final' | 'error' | 'end';
      transcript?: string;
      alternatives?: Array<{ transcript?: string; confidence?: number }>;
      errorCode?: number;
      errorMessage?: string;
    }) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'jarvisCallStateChanged',
    listenerFunc: (event: Record<string, unknown>) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'jarvisCallEnded',
    listenerFunc: (event: Record<string, unknown>) => void
  ): Promise<{ remove: () => Promise<void> }>;
  addListener(
    eventName: 'jarvisIncomingChatMessage',
    listenerFunc: (event: Record<string, unknown>) => void
  ): Promise<{ remove: () => Promise<void> }>;
  getAutoPilotConfig(): Promise<Record<string, unknown>>;
  updateAutoPilotConfig(options: Record<string, unknown>): Promise<Record<string, unknown>>;
  evaluateVoiceOverride(options: {
    utterance?: string;
    active?: boolean;
    reason?: string;
  }): Promise<Record<string, unknown>>;
  getUnbriefedCallsStatus(): Promise<Record<string, unknown>>;
  controlCallRecordingPlayback(options: {
    action: string;
    recordingId?: number;
    seekSec?: number;
    speed?: number;
    useSpeaker?: boolean;
  }): Promise<Record<string, unknown>>;
  getCallRecordingAudioData(options: {
    recordingId?: number;
    filePath?: string;
    contentUri?: string;
  }): Promise<{
    success: boolean;
    audioBase64?: string;
    mimeType?: string;
    message?: string;
  }>;
  getOemCompatibilityStatus(): Promise<Record<string, unknown>>;
  openOemPermissionScreen(options: { screenKey: string }): Promise<NativeAndroidResult>;
  runCallVoiceSelfTest(): Promise<{
    success?: boolean;
    ok?: boolean;
    playedAudio?: boolean;
    source?: string;
    voiceName?: string;
    hasCustomApiKey?: boolean;
    serverBaseUrl?: string;
    bridgeConnected?: boolean;
    message?: string;
  }>;
  openNativeAutoPilotSettings(): Promise<NativeAndroidResult>;
  readScrolledChatContext(options?: { maxPasses?: number }): Promise<Record<string, unknown>>;
  resolvePreCallLanguage(options: {
    phoneNumber: string;
    explicitLanguage?: string;
  }): Promise<Record<string, unknown>>;
  startOutboundAiCall(options: {
    command?: string;
    targetContact?: string;
    phoneNumber?: string;
    conversationGoal?: string;
    explicitLanguageOverride?: string;
  }): Promise<Record<string, unknown>>;
  letJarvisHandleCall(): Promise<Record<string, unknown>>;
  takeOverActiveCall(): Promise<Record<string, unknown>>;
  endActiveCall(): Promise<Record<string, unknown>>;
  triggerCallBargeIn(options?: { utterance?: string }): Promise<Record<string, unknown>>;
  getLiveCallHudState(): Promise<Record<string, unknown>>;
  syncRuntimeCloudConfig(options: {
    serverBaseUrl?: string;
    geminiApiKey?: string;
    voiceName?: string;
    userName?: string;
    userHonorific?: string;
    assistantName?: string;
  }): Promise<NativeAndroidResult>;
  getAutonomousMessagesFeed(): Promise<{
    success: boolean;
    listenerConnected?: boolean;
    messages?: Array<Record<string, unknown>>;
    message?: string;
  }>;
  sendAutonomousMessageDraft(options: {
    key: string;
    replyText?: string;
  }): Promise<NativeAndroidResult>;
  dismissAutonomousMessageDraft(options: { key: string }): Promise<NativeAndroidResult>;
}

interface JarvisPhoneBridgePluginInterface {
  addListener(
    eventName: string,
    listenerFunc: (event: Record<string, unknown>) => void
  ): Promise<{ remove: () => Promise<void> }>;
  getBridgeStatus(): Promise<Record<string, unknown>>;
  reconnectBridge(): Promise<Record<string, unknown>>;
  openJarvisPhoneApp(): Promise<NativeAndroidResult>;
  verifyVoiceAndSpeakerphone(): Promise<Record<string, unknown>>;
  updateBridgeSettings(options: {
    companionPackage?: string;
    pairingToken?: string;
    callFilterMode?: string;
    vipExcludedNumbers?: string[];
    callAssistantEnabled?: boolean;
    pickupDelaySeconds?: number;
  }): Promise<Record<string, unknown>>;
  placeCall(options: { phoneNumber: string; simSlot?: number }): Promise<Record<string, unknown>>;
  answerCall(options: { callId: string; enableSpeaker?: boolean }): Promise<Record<string, unknown>>;
  rejectCall(options: { callId: string }): Promise<Record<string, unknown>>;
  disconnectCall(options: { callId: string }): Promise<Record<string, unknown>>;
  setSpeakerphone(options: { enabled: boolean }): Promise<Record<string, unknown>>;
  setMuted(options: { muted: boolean }): Promise<Record<string, unknown>>;
  startRecording(options: { callId: string }): Promise<Record<string, unknown>>;
  stopRecording(options: { callId: string }): Promise<Record<string, unknown>>;
  getActiveCallState(): Promise<Record<string, unknown>>;
  getRecordings(): Promise<Record<string, unknown>>;
  controlVaultPlayback(options: {
    action: string;
    recordingId?: number;
    seekSec?: number;
    speed?: number;
    useSpeaker?: boolean;
  }): Promise<Record<string, unknown>>;
  getRecordingAudioBase64(options: {
    recordingId?: number;
    contentUri?: string;
    filePath?: string;
  }): Promise<{
    success: boolean;
    audioBase64?: string;
    mimeType?: string;
    durationSeconds?: number;
  }>;
  shareRecording(options: { recordingId: number }): Promise<NativeAndroidResult>;
}

const AndroidAutomation = registerPlugin<AndroidAutomationPluginInterface>('AndroidAutomation');
const JarvisPhoneBridge = registerPlugin<JarvisPhoneBridgePluginInterface>('JarvisPhoneBridge');

export async function syncNativeCloudRuntimeConfig(voiceName?: string): Promise<void> {
  if (!isNativeApp()) return;
  try {
    let identity: { userName?: string; userHonorific?: string; assistantName?: string } = {};
    if (typeof localStorage !== 'undefined') {
      try {
        const raw = localStorage.getItem('jarvis_autopilot_config_v1');
        if (raw) {
          const parsed = JSON.parse(raw) as Record<string, unknown>;
          if (typeof parsed.userName === 'string' && parsed.userName.trim()) {
            identity.userName = parsed.userName.trim();
          }
          if (typeof parsed.userHonorific === 'string') {
            identity.userHonorific = parsed.userHonorific.trim();
          }
          if (typeof parsed.assistantName === 'string' && parsed.assistantName.trim()) {
            identity.assistantName = parsed.assistantName.trim();
          }
        }
      } catch {
        // ignore storage read error
      }
    }
    await AndroidAutomation.syncRuntimeCloudConfig({
      serverBaseUrl: DEFAULT_NATIVE_BACKEND_URL,
      geminiApiKey: getCustomApiKey(),
      voiceName: voiceName || 'Puck',
      ...identity,
    });
  } catch {
    // Ignore on older native plugin binaries
  }
}

if (typeof window !== 'undefined' && isNativeApp()) {
  void syncNativeCloudRuntimeConfig();
}

export async function saveNativePersistentBackup(
  json: string
): Promise<{ success: boolean; path?: string; message?: string }> {
  if (!isNativeApp()) {
    return { success: false, message: 'Native Android required.' };
  }
  try {
    return await AndroidAutomation.savePersistentBackupToDocuments({ json });
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Failed to save persistent backup.',
    };
  }
}

export async function loadNativePersistentBackup(): Promise<{
  success: boolean;
  json?: string;
  message?: string;
}> {
  if (!isNativeApp()) {
    return { success: false, message: 'Native Android required.' };
  }
  try {
    return await AndroidAutomation.loadPersistentBackupFromDocuments();
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Failed to load persistent backup.',
    };
  }
}

registerNativeHapticDriver(async (options) => {
  try {
    const res = await AndroidAutomation.vibrateHaptic(options);
    return Boolean(res?.success);
  } catch {
    return false;
  }
});

const SAFE_NATIVE_LAUNCH_SCHEMES = [
  'intent:',
  'whatsapp:',
  'vnd.youtube:',
  'spotify:',
  'instagram:',
  'tg:',
  'tel:',
  'smsto:',
  'mailto:',
  'market:',
] as const;

/**
 * Validates that a 1-tap launch URI uses an allowlisted native Android scheme
 * (blocks javascript:, data:, http:, https:, and arbitrary unsafe protocols).
 */
export function isSafeNativeLaunchUri(uri?: string | null): boolean {
  if (!uri || typeof uri !== 'string') return false;
  const trimmed = uri.trim();
  if (!trimmed || trimmed.length > 2048) return false;
  if (/[\r\n\0]/.test(trimmed)) return false;
  const lower = trimmed.toLowerCase();
  return SAFE_NATIVE_LAUNCH_SCHEMES.some((scheme) => lower.startsWith(scheme));
}

export function isSafeWebLaunchUrl(uri?: string | null): boolean {
  if (!uri || typeof uri !== 'string') return false;
  const trimmed = uri.trim();
  if (!trimmed || trimmed.length > 2048 || /[\r\n\0]/.test(trimmed)) return false;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === 'https:' || parsed.protocol === 'http:';
  } catch {
    return false;
  }
}

let cachedBraveBrowser: boolean | null = null;
if (typeof navigator !== 'undefined') {
  const navWithBrave = navigator as Navigator & {
    brave?: { isBrave?: () => Promise<boolean> };
  };
  if (typeof navWithBrave.brave?.isBrave === 'function') {
    void navWithBrave.brave
      .isBrave()
      .then((res) => {
        cachedBraveBrowser = Boolean(res);
      })
      .catch(() => {
        cachedBraveBrowser = false;
      });
  }
}

export async function detectBraveBrowser(): Promise<boolean> {
  if (isNativeApp()) return false;
  if (cachedBraveBrowser !== null) return cachedBraveBrowser;
  if (typeof navigator === 'undefined') return false;
  const navWithBrave = navigator as Navigator & {
    brave?: { isBrave?: () => Promise<boolean> };
    userAgentData?: { brands?: Array<{ brand?: string }> };
  };
  if (typeof navWithBrave.brave?.isBrave === 'function') {
    try {
      const detected = Boolean(await navWithBrave.brave.isBrave());
      cachedBraveBrowser = detected;
      return detected;
    } catch {
      // fall through to client hints / UA check
    }
  }
  const brands = navWithBrave.userAgentData?.brands;
  if (Array.isArray(brands) && brands.some((b) => /brave/i.test(String(b.brand || '')))) {
    cachedBraveBrowser = true;
    return true;
  }
  const ua = navigator.userAgent || '';
  if (/\bbrave\b/i.test(ua)) {
    cachedBraveBrowser = true;
    return true;
  }
  cachedBraveBrowser = false;
  return false;
}

export function isAndroidDevice(): boolean {
  if (isNativeApp()) return true;
  if (typeof navigator === 'undefined') return false;
  const ua = navigator.userAgent || '';
  if (/android/i.test(ua)) return true;

  // Modern Chromium Client Hints API (survives some UA reductions)
  const uaDataPlatform = (navigator as Navigator & { userAgentData?: { platform?: string } })
    .userAgentData?.platform;
  if (typeof uaDataPlatform === 'string' && /android/i.test(uaDataPlatform)) {
    return true;
  }

  // Handle Android Chrome with "Desktop site" toggled ON (reports X11; Linux x86_64 + touch screen)
  const isLinuxUa = /\blinux\b/i.test(ua) && !/\bwin(dows|32|64)\b/i.test(ua) && !/\bmac\b/i.test(ua);
  const hasTouch = (navigator.maxTouchPoints || 0) > 0;
  const hasCoarsePointer =
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(pointer: coarse)').matches;
  if (isLinuxUa && hasTouch && hasCoarsePointer) {
    return true;
  }

  return false;
}

export async function setNativeHandsFreeBackgroundService(
  enabled: boolean,
  status?: string,
  nativeListen?: boolean,
  continuousConversation?: boolean,
  languageTag?: string
): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.setHandsFreeBackgroundService({
      enabled,
      status,
      ...(typeof nativeListen === 'boolean' ? { nativeListen } : {}),
      ...(typeof continuousConversation === 'boolean' ? { continuousConversation } : {}),
      ...(languageTag ? { languageTag } : {}),
    });
  } catch {
    // Ignore if plugin method is unavailable on older web builds
  }
}

export async function setNativeAudioFocusAndCommMode(options: {
  active: boolean;
  commMode?: boolean;
  duckOnly?: boolean;
}): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.setAudioFocusAndCommMode(options);
  } catch {
    // Ignore if plugin method is unavailable on older web builds
  }
}

export async function setNativeReplyAudioDucking(speaking: boolean): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.setReplyAudioDucking({ speaking });
  } catch {
    // Ignore if plugin method is unavailable on older web builds
  }
}

export async function setNativeMicNoiseFilterLevel(
  level: 'low' | 'balanced' | 'strict'
): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.setMicNoiseFilterLevel({ level });
  } catch {
    // Ignore if plugin method is unavailable on older web builds
  }
}

export async function setNativeThemeSurface(isDark: boolean): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.setThemeSurface({ isDark });
  } catch {
    // Ignore if plugin method is unavailable on older web builds
  }
}

export async function isNativeDictationAvailable(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.isNativeDictationAvailable();
    return Boolean(res?.available);
  } catch {
    return false;
  }
}

export async function startNativeDictation(languageTag: string): Promise<NativeAndroidResult> {
  if (!isNativeApp()) {
    return { success: false, message: 'Native Android required.' };
  }
  try {
    return await AndroidAutomation.startNativeDictation({ languageTag });
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Failed to start native dictation.',
    };
  }
}

export async function stopNativeDictation(): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AndroidAutomation.stopNativeDictation();
  } catch {
    // ignore
  }
}

export interface NativeDictationEvent {
  type?: 'ready' | 'partial' | 'final' | 'error' | 'end';
  transcript?: string;
  alternatives?: Array<{ transcript?: string; confidence?: number }>;
  errorCode?: number;
  errorMessage?: string;
}

export function subscribeNativeDictationEvents(
  onEvent: (event: NativeDictationEvent) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeDictationEvent', (event) => {
    if (disposed || !event) return;
    onEvent(event);
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {});
  return () => {
    disposed = true;
    if (removeFn) void removeFn().catch(() => {});
  };
}

export async function minimizeNativeAppToBackground(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.minimizeApp();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function checkNativeAccessibilityEnabled(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.isAccessibilityEnabled();
    return Boolean(res?.enabled);
  } catch {
    return false;
  }
}

export async function openNativeAccessibilitySettings(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openAccessibilitySettings();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function checkNativeCallPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.isCallPermissionGranted();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function requestNativeCallPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.requestCallPermission();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function getNativePermissionsStatus(): Promise<NativePermissionsStatus | null> {
  if (!isNativeApp()) return null;
  try {
    return await AndroidAutomation.getPermissionsStatus();
  } catch {
    return null;
  }
}

export async function checkNativeContactsPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.isContactsPermissionGranted();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function requestNativeContactsPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.requestContactsPermission();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function openNativeOverlaySettings(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openOverlaySettings();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function openNativeDndPolicySettings(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openDndPolicySettings();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function openNativeWriteSettingsPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openWriteSettingsPermission();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function requestNativeMicrophonePermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.requestMicrophonePermission();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function requestNativeCameraPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.requestCameraPermission();
    return Boolean(res?.granted);
  } catch {
    return false;
  }
}

export async function requestNativeNotificationPermission(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.requestNotificationPermission();
    return Boolean(res?.granted ?? res?.success);
  } catch {
    return false;
  }
}

export async function openNativeOemAutoStartSettings(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openOemAutoStartSettings();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function startNativeScreenShare(
  mode: 'auto' | 'media_projection' | 'accessibility' = 'auto',
  intervalMs = 1400
): Promise<{ success: boolean; active: boolean; mode: string; message: string }> {
  if (!isNativeApp()) {
    return { success: false, active: false, mode: 'none', message: 'Native Android APK required.' };
  }
  try {
    const res = await AndroidAutomation.startScreenShare({ mode, intervalMs });
    return {
      success: Boolean(res?.success),
      active: Boolean(res?.active),
      mode: res?.mode || 'none',
      message: res?.message || 'Screen share updated.',
    };
  } catch (err) {
    return {
      success: false,
      active: false,
      mode: 'none',
      message: err instanceof Error ? err.message : 'Failed to start screen share.',
    };
  }
}

export async function stopNativeScreenShare(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.stopScreenShare();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function getNativeScreenShareStatus(): Promise<{
  active: boolean;
  mode: 'media_projection' | 'accessibility' | 'none';
  canAccessibilityScreenshot: boolean;
} | null> {
  if (!isNativeApp()) return null;
  try {
    return await AndroidAutomation.getScreenShareStatus();
  } catch {
    return null;
  }
}

export async function captureNativeScreen(): Promise<{
  success: boolean;
  imageBase64?: string;
  screenWidth?: number;
  screenHeight?: number;
  packageName?: string;
  message: string;
}> {
  if (!isNativeApp()) {
    return { success: false, message: 'Native Android APK required.' };
  }
  try {
    return await AndroidAutomation.captureScreen();
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Screen capture failed.',
    };
  }
}

export async function inspectNativeScreen(
  includeScreenshot = true,
  forceFresh = false
): Promise<NativeScreenInspectionResult> {
  if (!isNativeApp()) {
    return { success: false, message: 'Native Android APK required.' };
  }
  try {
    return await AndroidAutomation.inspectScreen({ includeScreenshot, forceFresh });
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Screen inspection failed.',
    };
  }
}

interface VisionStoryLocateResponse {
  screenState?:
    | 'viewer_open'
    | 'stories_visible'
    | 'wrong_tab'
    | 'scrolled_down'
    | 'popup_blocking'
    | 'app_lock'
    | 'login_required'
    | 'loading'
    | 'no_friend_stories'
    | 'contact_not_found';
  hasPlayableTarget?: boolean;
  isUnseen?: boolean;
  matchedLabel?: string;
  xNorm?: number;
  yNorm?: number;
  pixelX?: number;
  pixelY?: number;
  recoveryType?: 'none' | 'tap_tab' | 'dismiss_popup' | 'scroll_up' | 'expand_viewed';
  observedSummary?: string;
}

async function runHybridStoryVisionFallback(
  app: 'whatsapp' | 'instagram' | 'facebook',
  targetPerson: string,
  fallbackMessage: string
): Promise<{
  ok: boolean;
  tier: AutomationTier;
  summary: string;
  response: Record<string, unknown>;
} | null> {
  if (!isNativeApp()) return null;

  const appTitle =
    app === 'instagram' ? 'Instagram' : app === 'facebook' ? 'Facebook' : 'WhatsApp';
  const storyNoun = app === 'whatsapp' ? 'WhatsApp status' : `${appTitle} story`;

  for (let pass = 0; pass < 3; pass += 1) {
    const snap = await inspectNativeScreen(true, pass > 0);
    let imageBase64 = (snap?.imageBase64 || '').trim();
    const sw = snap?.screenWidth && snap.screenWidth > 0 ? snap.screenWidth : 1080;
    const sh = snap?.screenHeight && snap.screenHeight > 0 ? snap.screenHeight : 2400;
    const elements = Array.isArray(snap?.elements) ? snap.elements : [];

    if (!imageBase64) {
      await new Promise((r) => setTimeout(r, 1120));
      try {
        const cap = await AndroidAutomation.captureScreen();
        if (cap?.success && cap.imageBase64) {
          imageBase64 = cap.imageBase64.trim();
        }
      } catch {
        // ignore capture fallback error
      }
    }

    if (imageBase64) {
      let vision: VisionStoryLocateResponse | null = null;
      try {
        const resp = await fetch(resolveApiUrl('/api/vision/locate-story'), {
          method: 'POST',
          headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
          body: JSON.stringify({
            app,
            targetPerson,
            imageBase64,
            screenWidth: sw,
            screenHeight: sh,
            elements,
          }),
        });
        if (resp.ok) {
          vision = (await resp.json()) as VisionStoryLocateResponse;
        }
      } catch {
        // Cloud vision endpoint unavailable; fall through to direct Gemini Vision fallback below
      }

      if (!vision) {
        const customKey = getCustomApiKey();
        if (customKey) {
          try {
            vision = (await locateStoryDirect(customKey, {
              app,
              targetPerson,
              imageBase64,
              screenWidth: sw,
              screenHeight: sh,
              elements,
            })) as VisionStoryLocateResponse | null;
          } catch {
            vision = null;
          }
        }
      }

      if (vision) {
          const state = vision.screenState || 'no_friend_stories';
          const pixelX =
            typeof vision.pixelX === 'number' && vision.pixelX > 0
              ? vision.pixelX
              : typeof vision.xNorm === 'number' && vision.xNorm >= 0
                ? Math.round((vision.xNorm / 1000) * sw)
                : -1;
          const pixelY =
            typeof vision.pixelY === 'number' && vision.pixelY > 0
              ? vision.pixelY
              : typeof vision.yNorm === 'number' && vision.yNorm >= 0
                ? Math.round((vision.yNorm / 1000) * sh)
                : -1;
          const matchedLabel = (vision.matchedLabel || targetPerson || '').trim();
          const observedSummary = (vision.observedSummary || '').trim();

          if (state === 'viewer_open') {
            return {
              ok: true,
              tier: 'android',
              summary: observedSummary || `${storyNoun} is now playing on screen.`,
              response: {
                status: 'success',
                app: appTitle,
                matchedContact: matchedLabel || undefined,
                visionGrounded: true,
                message: observedSummary || `${storyNoun} is playing.`,
              },
            };
          }

          if (
            (state === 'stories_visible' || vision.hasPlayableTarget) &&
            pixelX > 0 &&
            pixelY > 0
          ) {
            let tapOk = false;
            let tapMsg = '';
            try {
              if (typeof AndroidAutomation.tapStoryAtCoordinates === 'function') {
                const tapRes = await AndroidAutomation.tapStoryAtCoordinates({
                  app,
                  x: pixelX,
                  y: pixelY,
                  label: matchedLabel,
                });
                tapOk = Boolean(tapRes?.success);
                tapMsg = tapRes?.message || '';
              }
            } catch {
              // fallback to uiAutomation tap_at
            }
            if (!tapOk) {
              try {
                const uiTap = await AndroidAutomation.uiAutomation({
                  command: 'tap_at',
                  x: pixelX,
                  y: pixelY,
                });
                tapOk = Boolean(uiTap?.success);
                tapMsg = uiTap?.message || '';
              } catch {
                tapOk = false;
              }
            }

            if (tapOk) {
              const displayMsg =
                tapMsg ||
                (matchedLabel
                  ? `Opened ${matchedLabel}'s ${storyNoun}.`
                  : observedSummary || `Opened ${storyNoun}.`);
              return {
                ok: true,
                tier: 'android',
                summary: displayMsg,
                response: {
                  status: 'success',
                  app: appTitle,
                  matchedContact: matchedLabel || undefined,
                  isUnseen: Boolean(vision.isUnseen),
                  visionGrounded: true,
                  message: displayMsg,
                },
              };
            }
          }

          // Bounded recovery pass for wrong_tab, popup_blocking, scrolled_down, loading, or expand_viewed
          if (pass < 2) {
            const rec = vision.recoveryType || 'none';
            if (state === 'loading') {
              await new Promise((r) => setTimeout(r, 1200));
              continue;
            }
            if (
              (rec === 'tap_tab' ||
                rec === 'dismiss_popup' ||
                rec === 'expand_viewed' ||
                state === 'wrong_tab' ||
                state === 'popup_blocking') &&
              pixelX > 0 &&
              pixelY > 0
            ) {
              try {
                await AndroidAutomation.uiAutomation({
                  command: 'tap_at',
                  x: pixelX,
                  y: pixelY,
                });
                await new Promise((r) => setTimeout(r, 1150));
                continue;
              } catch {
                // fall through
              }
            } else if (rec === 'scroll_up' || state === 'scrolled_down') {
              try {
                await AndroidAutomation.uiAutomation({
                  command: 'swipe_coords',
                  x: Math.round(sw * 0.5),
                  y: Math.round(sh * 0.28),
                  toX: Math.round(sw * 0.5),
                  toY: Math.round(sh * 0.78),
                });
                await new Promise((r) => setTimeout(r, 1150));
                continue;
              } catch {
                // fall through
              }
            }
          }

          // Terminal honest screen state verified by live Vision
          if (
            state === 'app_lock' ||
            state === 'login_required' ||
            state === 'loading' ||
            state === 'no_friend_stories' ||
            state === 'contact_not_found'
          ) {
            const honestMsg =
              observedSummary ||
              (state === 'app_lock'
                ? `${appTitle} is locked by App Lock or fingerprint protection on screen. Please unlock it first.`
                : state === 'login_required'
                  ? `${appTitle} is showing a login or setup screen. Please sign in first.`
                  : state === 'contact_not_found' && targetPerson
                    ? `Checked the live ${appTitle} screen, and ${targetPerson} does not have an active status or story visible right now.`
                    : `Checked the live ${appTitle} screen, and no friends have any unseen or viewed statuses/stories available right now.`);
            return {
              ok: false,
              tier: 'android',
              summary: honestMsg,
              response: {
                status: state,
                app: appTitle,
                observedSummary: honestMsg,
                visionGrounded: true,
                message: honestMsg,
              },
            };
          }
      }
    }

    // Element-level fallback if screenshot capture wasn't available (e.g. Android 9/10 without MediaProjection)
    if (elements.length > 0) {
      const allLabelsLower = elements
        .map((e) => `${e.text || ''} ${e.desc || ''}`.trim().toLowerCase())
        .filter(Boolean);
      const joined = allLabelsLower.join(' | ');

      if (
        joined.includes('fingerprint') ||
        joined.includes('app lock') ||
        joined.includes('whatsapp locked') ||
        joined.includes('enter passcode')
      ) {
        const msg = `${appTitle} is locked by App Lock or biometric protection on screen. Please unlock it first.`;
        return {
          ok: false,
          tier: 'android',
          summary: msg,
          response: {
            status: 'app_lock',
            app: appTitle,
            visionGrounded: true,
            message: msg,
          },
        };
      }

      const normQuery = targetPerson.trim().toLowerCase();
      const candidateEl = elements.find((el) => {
        const label = `${el.text || ''} ${el.desc || ''}`.trim();
        const lower = label.toLowerCase();
        if (!lower) return false;
        if (
          lower.includes('my status') ||
          lower.includes('add status') ||
          lower.includes('tap to add') ||
          lower.includes('your story') ||
          lower.includes('create story') ||
          lower.includes('channels') ||
          lower.includes('find channels') ||
          lower === 'status' ||
          lower === 'updates' ||
          lower === 'chats' ||
          lower === 'calls' ||
          lower === 'home'
        ) {
          return false;
        }
        const inBand = el.cy >= sh * 0.08 && el.cy <= sh * 0.62;
        if (!inBand) return false;
        if (normQuery) {
          return lower.includes(normQuery);
        }
        return (
          lower.includes('story') ||
          lower.includes('status') ||
          lower.includes('unseen') ||
          lower.includes('today') ||
          lower.includes('yesterday') ||
          lower.includes('minutes ago') ||
          lower.includes('hours ago') ||
          el.clickable
        );
      });

      if (candidateEl && candidateEl.cx > 0 && candidateEl.cy > 0) {
        const label = `${candidateEl.text || candidateEl.desc || ''}`.trim();
        try {
          if (typeof AndroidAutomation.tapStoryAtCoordinates === 'function') {
            const tapRes = await AndroidAutomation.tapStoryAtCoordinates({
              app,
              x: candidateEl.cx,
              y: candidateEl.cy,
              label,
            });
            if (tapRes?.success) {
              return {
                ok: true,
                tier: 'android',
                summary: tapRes.message || `Opened ${label || storyNoun}.`,
                response: {
                  status: 'success',
                  app: appTitle,
                  matchedContact: label || undefined,
                  visionGrounded: true,
                  message: tapRes.message || `Opened ${label || storyNoun}.`,
                },
              };
            }
          }
        } catch {
          // ignore
        }
      }
    }
    break;
  }

  return null;
}

export async function searchNativePhonebookContacts(
  query: string,
  limit = 15
): Promise<{ permissionRequired?: boolean; contacts: NativePhonebookContact[] }> {
  if (!isNativeApp()) return { contacts: [] };
  try {
    const res = await AndroidAutomation.searchDeviceContacts({ query, limit });
    return {
      permissionRequired: Boolean(res?.permissionRequired),
      contacts: Array.isArray(res?.contacts) ? res.contacts : [],
    };
  } catch {
    return { contacts: [] };
  }
}

export async function listNativePhonebookContacts(
  limit = 60
): Promise<{ permissionRequired?: boolean; contacts: NativePhonebookContact[] }> {
  if (!isNativeApp()) return { contacts: [] };
  try {
    const res = await AndroidAutomation.listDeviceContacts({ limit });
    return {
      permissionRequired: Boolean(res?.permissionRequired),
      contacts: Array.isArray(res?.contacts) ? res.contacts : [],
    };
  } catch {
    return { contacts: [] };
  }
}

const STORAGE_AUTO_SCREEN_VISION_KEY = 'jarvis_auto_screen_vision_v1';

export function getAutoScreenVisionEnabled(): boolean {
  if (typeof window === 'undefined') return true;
  try {
    const val = localStorage.getItem(STORAGE_AUTO_SCREEN_VISION_KEY);
    return val === null ? true : val === 'true';
  } catch {
    return true;
  }
}

export function setAutoScreenVisionEnabled(enabled: boolean): void {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_AUTO_SCREEN_VISION_KEY, enabled ? 'true' : 'false');
  } catch {
    // ignore
  }
}

export function subscribeNativeScreenFrames(
  onFrame: (event: NativeScreenFrameEvent) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeScreenFrame', (event) => {
    if (disposed || !event?.imageBase64) return;
    onFrame(event);
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {});
  return () => {
    disposed = true;
    if (removeFn) void removeFn().catch(() => {});
  };
}

export function subscribeNativeScreenShareState(
  onState: (event: NativeScreenShareStateEvent) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeScreenShareState', (event) => {
    if (disposed) return;
    onState(event);
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {});
  return () => {
    disposed = true;
    if (removeFn) void removeFn().catch(() => {});
  };
}

export async function requestNativeUnrestrictedBattery(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.systemControl({ action: 'battery_optimization_ignore' });
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function getNativeTorchInfo(): Promise<NativeTorchInfo> {
  const fallback: NativeTorchInfo = {
    supported: false,
    strengthSupported: false,
    enabled: false,
    level: 0,
    maxLevel: 1,
    defaultLevel: 1,
    percent: 0,
  };
  if (!isNativeApp()) return fallback;
  try {
    const res = await AndroidAutomation.getTorchInfo();
    return {
      supported: Boolean(res?.supported),
      strengthSupported: Boolean(res?.strengthSupported),
      enabled: Boolean(res?.enabled),
      level: typeof res?.level === 'number' ? res.level : 0,
      maxLevel: typeof res?.maxLevel === 'number' ? Math.max(1, res.maxLevel) : 1,
      defaultLevel: typeof res?.defaultLevel === 'number' ? Math.max(1, res.defaultLevel) : 1,
      percent: typeof res?.percent === 'number' ? res.percent : 0,
      message: res?.message,
    };
  } catch {
    return fallback;
  }
}

export async function setNativeTorchIntensity(percent: number): Promise<NativeTorchInfo> {
  const clamped = Math.max(0, Math.min(100, Math.round(percent)));
  if (!isNativeApp()) {
    return {
      supported: false,
      strengthSupported: false,
      enabled: false,
      level: 0,
      maxLevel: 1,
      defaultLevel: 1,
      percent: 0,
      message: 'Flashlight control requires the installed JARVIS Android APK.',
    };
  }
  try {
    const res = await AndroidAutomation.setTorchIntensity({ percent: clamped });
    return {
      supported: Boolean(res?.supported),
      strengthSupported: Boolean(res?.strengthSupported),
      enabled: Boolean(res?.enabled),
      level: typeof res?.level === 'number' ? res.level : 0,
      maxLevel: typeof res?.maxLevel === 'number' ? Math.max(1, res.maxLevel) : 1,
      defaultLevel: typeof res?.defaultLevel === 'number' ? Math.max(1, res.defaultLevel) : 1,
      percent: typeof res?.percent === 'number' ? res.percent : clamped,
      message: res?.message,
    };
  } catch (err) {
    return {
      supported: false,
      strengthSupported: false,
      enabled: false,
      level: 0,
      maxLevel: 1,
      defaultLevel: 1,
      percent: 0,
      message: (err as Error)?.message || 'Flashlight control failed.',
    };
  }
}

export function subscribeNativeTorchState(
  onUpdate: (info: NativeTorchInfo) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeTorchState', (ev) => {
    if (disposed || !ev) return;
    onUpdate({
      supported: Boolean(ev.supported),
      strengthSupported: Boolean(ev.strengthSupported),
      enabled: Boolean(ev.enabled),
      level: typeof ev.level === 'number' ? ev.level : 0,
      maxLevel: typeof ev.maxLevel === 'number' ? Math.max(1, ev.maxLevel) : 1,
      defaultLevel: typeof ev.defaultLevel === 'number' ? Math.max(1, ev.defaultLevel) : 1,
      percent: typeof ev.percent === 'number' ? ev.percent : 0,
      message: typeof ev.message === 'string' ? ev.message : undefined,
    });
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {});
  return () => {
    disposed = true;
    if (removeFn) void removeFn().catch(() => {});
  };
}

export interface NativeBackgroundCommandMeta {
  confidence: number;
  hasExplicitConfidence: boolean;
  isLowConfidence: boolean;
  mediaActive?: boolean;
  rawTranscript?: string;
}

export function subscribeNativeBackgroundCommands(
  onCommand: (commandText: string, meta?: NativeBackgroundCommandMeta) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeBackgroundCommand', (event) => {
    if (disposed) return;
    const text = String(event?.command || '').trim();
    if (!text) return;
    const meta: NativeBackgroundCommandMeta = {
      confidence: typeof event?.confidence === 'number' ? event.confidence : 0.75,
      hasExplicitConfidence: Boolean(event?.hasExplicitConfidence),
      isLowConfidence: Boolean(event?.isLowConfidence),
      mediaActive: Boolean(event?.mediaActive),
      rawTranscript: typeof event?.rawTranscript === 'string' ? event.rawTranscript : undefined,
    };
    onCommand(text, meta);
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {
      // Ignore if native listener is unavailable
    });
  return () => {
    disposed = true;
    if (removeFn) {
      void removeFn().catch(() => {});
    }
  };
}

export interface NativeAudioStreamChunkEvent {
  audioBase64: string;
  rms: number;
  mediaActive: boolean;
  assistantSpeaking: boolean;
  activeSpeech: boolean;
}

export function subscribeNativeAudioStream(
  onChunk: (event: NativeAudioStreamChunkEvent) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let disposed = false;
  let removeFn: (() => Promise<void>) | null = null;
  void AndroidAutomation.addListener('nativeAudioStreamChunk', (event) => {
    if (disposed) return;
    const audioBase64 = typeof event?.audioBase64 === 'string' ? event.audioBase64 : '';
    if (!audioBase64) return;
    onChunk({
      audioBase64,
      rms: typeof event?.rms === 'number' ? event.rms : 0,
      mediaActive: Boolean(event?.mediaActive),
      assistantSpeaking: Boolean(event?.assistantSpeaking),
      activeSpeech: Boolean(event?.activeSpeech),
    });
  })
    .then((handle) => {
      if (disposed) {
        void handle.remove().catch(() => {});
      } else {
        removeFn = handle.remove;
      }
    })
    .catch(() => {
      // Ignore if native listener is unavailable
    });
  return () => {
    disposed = true;
    if (removeFn) {
      void removeFn().catch(() => {});
    }
  };
}

export interface BridgeHealthResult {
  online: boolean;
  latencyMs: number;
  platform?: string;
  hostname?: string;
  version?: string;
  mcpEnabled?: boolean;
  capabilities?: Record<string, boolean>;
  localIps?: string[];
  universalUrl?: string;
  lanMode?: boolean;
  routeMode?: 'direct' | 'same_pc_loopback' | 'native_android_lan';
  normalizedUrl?: string;
  error?: string;
}

export interface AutomationExecutionResult {
  ok: boolean;
  tier: AutomationTier;
  summary: string;
  response: Record<string, unknown>;
  inlineImageBase64?: string;
  launchAction?: AutomationLaunchAction;
  verification?: VerificationReport;
}

export interface AutomationExecutionCallbacks {
  onScheduleTimer?: (durationSeconds: number, label: string) => void;
  onOpenContacts?: (query?: string) => void;
  onGroundingSources?: (sources: Array<{ uri: string; title: string }>) => void;
  webSearchEnabled?: boolean;
  userUtterance?: string;
}

const TIER_MAP: Record<string, AutomationTier> = {
  take_camera_snapshot: 'web',
  get_gps_location: 'web',
  get_sensor_data: 'web',
  open_url: 'web',
  search_youtube: 'android',
  send_whatsapp: 'android',
  whatsapp_video_call: 'android',
  view_whatsapp_status: 'android',
  send_instagram: 'android',
  send_telegram: 'android',
  send_facebook: 'android',
  view_instagram_stories: 'android',
  view_facebook_stories: 'android',
  control_story_status: 'android',
  make_call: 'android',
  send_sms: 'android',
  copy_to_clipboard: 'web',
  set_timer_alarm: 'android',
  set_alarm: 'android',
  open_android_app: 'android',
  close_android_app: 'android',
  clear_recent_apps: 'android',
  android_system_control: 'android',
  android_ui_automation: 'android',
  android_inspect_screen: 'android',
  run_android_os_action: 'android',
  save_note: 'android',
  open_pc_app: 'pc_bridge',
  close_pc_app: 'pc_bridge',
  window_control: 'pc_bridge',
  mouse_control: 'pc_bridge',
  system_control: 'pc_bridge',
  type_text: 'pc_bridge',
  press_hotkey: 'pc_bridge',
  pc_clipboard: 'pc_bridge',
  file_operation: 'pc_bridge',
  pc_inspect_screen: 'pc_bridge',
  take_pc_screenshot: 'pc_bridge',
  run_custom_script: 'pc_bridge',
  get_system_stats: 'pc_bridge',
  search_contacts: 'web',
  list_contacts: 'web',
  create_contact: 'web',
  delete_contact: 'web',
  set_assistant_language: 'web',
  save_navigation_guide: 'web',
  get_navigation_guides: 'web',
  get_self_diagnostics: 'web',
  inspect_own_codebase: 'web',
  web_search: 'web',
  save_memory: 'web',
  recall_memory: 'web',
  create_reminder: 'web',
  list_reminders: 'web',
  update_reminder: 'web',
  complete_or_delete_reminder: 'web',
  autonomous_ai_call: 'android',
};

const ACTION_DISPLAY_LABELS: Record<string, string> = {
  take_camera_snapshot: 'Capturing camera snapshot',
  get_gps_location: 'Reading GPS coordinates',
  get_sensor_data: 'Sampling motion sensors',
  open_url: 'Opening destination',
  search_youtube: 'Playing on YouTube',
  send_whatsapp: 'Sending WhatsApp message',
  whatsapp_video_call: 'Starting WhatsApp video call',
  view_whatsapp_status: 'Opening WhatsApp Status',
  send_instagram: 'Sending Instagram message',
  send_telegram: 'Sending Telegram message',
  send_facebook: 'Sending Facebook message',
  view_instagram_stories: 'Opening Instagram Stories',
  view_facebook_stories: 'Opening Facebook Stories',
  control_story_status: 'Controlling Story / Status',
  make_call: 'Connecting phone call',
  send_sms: 'Opening native SMS composer',
  copy_to_clipboard: 'Copying to system clipboard',
  set_timer_alarm: 'Setting native clock timer/alarm',
  set_alarm: 'Setting native Android alarm',
  open_android_app: 'Launching native Android app',
  close_android_app: 'Closing recent Android app',
  clear_recent_apps: 'Clearing all recent apps (keeping JARVIS)',
  android_system_control: 'Running Android OS control',
  android_ui_automation: 'Automating Android screen interaction',
  android_inspect_screen: 'Reading live Android screen',
  run_android_os_action: 'Running Android OS control',
  save_note: 'Saving note to external Notes app',
  open_pc_app: 'Launching PC application',
  close_pc_app: 'Closing PC application',
  window_control: 'Controlling PC window',
  mouse_control: 'Controlling PC mouse',
  system_control: 'Running PC system control',
  type_text: 'Typing on PC keyboard',
  press_hotkey: 'Pressing PC shortcut',
  pc_clipboard: 'Accessing PC clipboard',
  file_operation: 'Running PC file operation',
  pc_inspect_screen: 'Inspecting live PC screen',
  take_pc_screenshot: 'Capturing live PC screenshot',
  run_custom_script: 'Running PC terminal command',
  get_system_stats: 'Reading PC hardware telemetry',
  search_contacts: 'Searching Contacts',
  list_contacts: 'Opening Contacts',
  create_contact: 'Creating Contact',
  delete_contact: 'Deleting Contact',
  set_assistant_language: 'Updating language lock',
  save_navigation_guide: 'Saving learned navigation guide',
  get_navigation_guides: 'Recalling saved navigation guides',
  get_self_diagnostics: 'Inspecting system health & diagnostics',
  inspect_own_codebase: 'Auditing source code (read-only)',
  web_search: 'Searching the web',
  save_memory: 'Saving to persistent memory',
  recall_memory: 'Recalling past memory & logs',
  create_reminder: 'Scheduling durable reminder',
  list_reminders: 'Checking scheduled reminders',
  update_reminder: 'Updating reminder',
  complete_or_delete_reminder: 'Updating reminder status',
  autonomous_ai_call: 'Autonomous Bidirectional AI Call & Pre-Call Geo-Language Engine',
};

export function getAutomationTier(actionName: string): AutomationTier {
  return TIER_MAP[actionName] || 'web';
}

export function formatActionDisplayLabel(actionName: string): string {
  return ACTION_DISPLAY_LABELS[actionName] || `Running ${actionName}`;
}

const VIDEO_CALL_INTENT_RE =
  /(?:\b(?:video\s*call|vdo\s*call|videocall|whatsapp\s*(?:video\s*)?call|wa\s*video(?:\s*call)?|call\s+(?:on|via)\s+whatsapp|vc)\b|(?:वीडियो\s*कॉल|ভিডিও\s*কল))/i;

const EXPLICIT_AUDIO_ONLY_OVERRIDE_RE =
  /(?:\b(?:normal\s+(?:phone\s+)?call|audio\s*call|voice\s*call|video\s*call\s+(?:nahi|mat|na)|not\s+(?:a\s+)?video\s*call|no\s+video\s*call)\b|(?:की\s+जगह\s+(?:नॉर्मल|वॉइस|ऑडियो|सिंपल)\s*कॉल))/i;

/**
 * Defensive safeguard: detects when the user explicitly asked for a video call / WhatsApp video call
 * even if the model mistakenly invoked `make_call`.
 */
export function shouldRedirectCallToWhatsAppVideo(
  userUtterance?: string,
  args?: Record<string, unknown>
): boolean {
  const explicitVideoArg =
    args?.video === true ||
    String(args?.call_type || args?.callType || args?.mode || args?.type || '')
      .toLowerCase()
      .includes('video');
  if (explicitVideoArg) {
    return true;
  }
  const text = (userUtterance || '').trim();
  if (!text) return false;
  if (!VIDEO_CALL_INTENT_RE.test(text)) return false;
  if (EXPLICIT_AUDIO_ONLY_OVERRIDE_RE.test(text)) return false;
  return true;
}

/**
 * Sensitive PC bridge, mobile automation, or Google Contacts write/delete commands that require
 * explicit user confirmation in the UI before executing.
 */
export function isSensitiveBridgeAction(
  actionName: string,
  args?: Record<string, unknown>
): boolean {
  if (actionName === 'close_android_app' || actionName === 'clear_recent_apps' || actionName === 'close_pc_app') {
    return true;
  }
  if (actionName === 'android_ui_automation') {
    const act = String(args?.action || args?.command || '').trim().toLowerCase().replace(/[\s-]+/g, '_');
    if (act === 'close_app' || act === 'close_recent_app' || act === 'clear_recent_apps' || act === 'clear_all_apps') {
      return true;
    }
  }
  if (actionName === 'run_custom_script') return true;
  if (actionName === 'delete_contact') return true;
  if (actionName === 'system_control') {
    const cmd = String(args?.command || args?.action || '').toLowerCase();
    return (
      cmd === 'shutdown' ||
      cmd === 'restart' ||
      cmd === 'empty_recycle_bin' ||
      cmd === 'kill_process'
    );
  }
  if (actionName === 'file_operation') {
    const op = String(args?.operation || '').trim().toLowerCase();
    return op === 'delete' || op === 'trash' || op === 'recycle';
  }
  return false;
}

const BRIDGE_HEALTH_CACHE_TTL_MS = 4000;
let cachedBridgeHealth: { key: string; at: number; result: BridgeHealthResult } | null = null;
let inflightBridgeHealth: { key: string; promise: Promise<BridgeHealthResult> } | null = null;
// Maps verified same-PC LAN origin (e.g. "http://192.168.1.12:8765") -> "http://127.0.0.1:8765"
// ONLY populated after /health on loopback proves localIps contains that exact LAN IP.
const verifiedSamePcLoopbackMap = new Map<string, string>();

export function invalidateBridgeHealthCache(): void {
  cachedBridgeHealth = null;
  verifiedSamePcLoopbackMap.clear();
}

interface RawBridgeHttpResponse {
  ok: boolean;
  status: number;
  text: string;
  timeout?: boolean;
  networkError?: string;
}

function getHttpsLanLoopbackCandidate(baseUrl: string): { lanHost: string; loopbackOrigin: string } | null {
  if (isNativeApp() || typeof window === 'undefined') return null;
  if (window.location.protocol !== 'https:') return null;
  try {
    const parsed = new URL(baseUrl);
    if (parsed.protocol !== 'http:') return null;
    if (!isPrivateLanIpv4Host(parsed.hostname)) return null;
    const port = parsed.port || '8765';
    return {
      lanHost: parsed.hostname,
      loopbackOrigin: `http://127.0.0.1:${port}`,
    };
  } catch {
    return null;
  }
}

async function rawBridgeHttpCall(options: {
  url: string;
  method: 'GET' | 'POST';
  token?: string;
  body?: string;
  timeoutMs: number;
}): Promise<RawBridgeHttpResponse> {
  // 1. Native Android APK -> Java HttpURLConnection (bypasses WebView allowMixedContent=false safely)
  if (isNativeApp()) {
    try {
      const res = await AndroidAutomation.bridgeHttpRequest({
        url: options.url,
        method: options.method,
        ...(options.token ? { token: options.token } : {}),
        ...(options.body !== undefined ? { body: options.body } : {}),
        timeoutMs: options.timeoutMs,
      });
      if (res.status === 0) {
        return {
          ok: false,
          status: 0,
          text: '',
          timeout: Boolean(res.timeout),
          networkError: res.error || 'Could not reach PC Bridge over Wi-Fi.',
        };
      }
      return {
        ok: Boolean(res.success),
        status: res.status,
        text: res.body || '',
      };
    } catch (err) {
      return {
        ok: false,
        status: 0,
        text: '',
        networkError: err instanceof Error ? err.message : 'Native Android bridge transport error.',
      };
    }
  }

  // 2. Browser / Desktop Web -> standard fetch with AbortController
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), options.timeoutMs);
  try {
    const headers: Record<string, string> = {};
    if (options.method === 'POST') {
      headers['Content-Type'] = 'application/json';
    }
    if (options.token) {
      headers['X-Bridge-Token'] = options.token;
    }
    const res = await fetch(options.url, {
      method: options.method,
      headers,
      signal: controller.signal,
      ...(options.method === 'POST' ? { body: options.body ?? '{}' } : {}),
    });
    const text = await res.text().catch(() => '');
    return {
      ok: res.ok,
      status: res.status,
      text,
    };
  } catch (err) {
    const isAbort = err instanceof Error && err.name === 'AbortError';
    return {
      ok: false,
      status: 0,
      text: '',
      timeout: isAbort,
      networkError: err instanceof Error ? err.message : 'Network error',
    };
  } finally {
    window.clearTimeout(timer);
  }
}

interface ParsedBridgeHealthJson {
  status?: string;
  platform?: string;
  hostname?: string;
  version?: string;
  mcp?: boolean;
  port?: number;
  lanMode?: boolean;
  localIps?: string[];
  universalUrl?: string;
  capabilities?: Record<string, boolean>;
  message?: string;
}

export async function testLocalBridgeHealth(
  overrideUrl?: string,
  overrideToken?: string,
  options?: { forceFresh?: boolean }
): Promise<BridgeHealthResult> {
  const rawInput = (overrideUrl ?? getBridgeUrl()).trim();
  const normalized = normalizeBridgeUrl(rawInput);
  if (!normalized.ok) {
    return {
      online: false,
      latencyMs: 1,
      error: normalized.error || 'Enter a valid Desktop Bridge URL.',
    };
  }
  const baseUrl = normalized.value;
  const token = (overrideToken ?? getBridgeToken()).trim();
  const cacheKey = `${baseUrl}|${token}`;
  const forceFresh = options?.forceFresh ?? overrideUrl !== undefined;

  if (!forceFresh) {
    if (
      cachedBridgeHealth &&
      cachedBridgeHealth.key === cacheKey &&
      Date.now() - cachedBridgeHealth.at < BRIDGE_HEALTH_CACHE_TTL_MS
    ) {
      return cachedBridgeHealth.result;
    }
    if (inflightBridgeHealth && inflightBridgeHealth.key === cacheKey) {
      return inflightBridgeHealth.promise;
    }
  }

  const probePromise = (async (): Promise<BridgeHealthResult> => {
    const started = performance.now();

    try {
      // Android APK cannot reach a PC via loopback (127.0.0.1 on Android means the phone itself)
      if (isNativeApp() && /^https?:\/\/(?:127\.0\.0\.1|localhost)(?::\d+)?$/i.test(baseUrl)) {
        const fail: BridgeHealthResult = {
          online: false,
          latencyMs: 1,
          normalizedUrl: baseUrl,
          error:
            'Paste your PC Universal Address (e.g. http://192.168.1.x:8765) and Bridge Token shown by the PowerShell setup.',
        };
        cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: fail };
        return fail;
      }

      // Same-PC HTTPS Website with a private LAN IPv4 (e.g. http://192.168.1.12:8765):
      // Browsers block HTTPS -> HTTP LAN IP (Mixed Content), so verify identity on 127.0.0.1:<port>/health.
      const lanLoopbackCandidate = getHttpsLanLoopbackCandidate(baseUrl);
      if (lanLoopbackCandidate) {
        const localRes = await rawBridgeHttpCall({
          url: `${lanLoopbackCandidate.loopbackOrigin}/health`,
          method: 'GET',
          token,
          timeoutMs: 2600,
        });
        const latencyMs = Math.max(1, Math.round(performance.now() - started));

        if (localRes.status === 401) {
          const authFail: BridgeHealthResult = {
            online: false,
            latencyMs,
            normalizedUrl: baseUrl,
            error: 'Invalid Bridge Token — paste the exact Bridge Token printed by PowerShell.',
          };
          cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: authFail };
          return authFail;
        }

        if (localRes.ok) {
          const data = (() => {
            try {
              return JSON.parse(localRes.text) as ParsedBridgeHealthJson;
            } catch {
              return {} as ParsedBridgeHealthJson;
            }
          })();
          const reportedIps = Array.isArray(data.localIps) ? data.localIps : [];
          if (reportedIps.includes(lanLoopbackCandidate.lanHost)) {
            verifiedSamePcLoopbackMap.set(baseUrl, lanLoopbackCandidate.loopbackOrigin);
            const okResult: BridgeHealthResult = {
              online: true,
              latencyMs,
              platform: data.platform || 'Desktop OS',
              hostname: data.hostname,
              version: data.version || '4.2',
              mcpEnabled: Boolean(data.mcp),
              capabilities: data.capabilities,
              localIps: reportedIps,
              universalUrl: data.universalUrl || baseUrl,
              lanMode: Boolean(data.lanMode),
              routeMode: 'same_pc_loopback',
              normalizedUrl: baseUrl,
            };
            cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: okResult };
            return okResult;
          }

          verifiedSamePcLoopbackMap.delete(baseUrl);
          const mismatchFail: BridgeHealthResult = {
            online: false,
            latencyMs,
            normalizedUrl: baseUrl,
            error:
              reportedIps.length > 0
                ? `This PC's active address is http://${reportedIps[0]}:${data.port || 8765}, not ${baseUrl}. Use this PC's address or control remote PCs from the JARVIS Android APK.`
                : 'Address points to another PC on the network. From an HTTPS website, use the JARVIS Android APK or an HTTPS tunnel for remote PCs.',
          };
          cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: mismatchFail };
          return mismatchFail;
        }

        verifiedSamePcLoopbackMap.delete(baseUrl);
        const offlineSamePc: BridgeHealthResult = {
          online: false,
          latencyMs,
          normalizedUrl: baseUrl,
          error: localRes.timeout
            ? 'Timed out reaching Desktop Bridge on this PC (2.6s).'
            : 'Desktop Bridge is offline on this PC. Run the 1-line PowerShell setup above, then tap Test Bridge.',
        };
        cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: offlineSamePc };
        return offlineSamePc;
      }

      // Direct path (PC localhost / HTTPS tunnel / Native Android APK via Java HttpURLConnection)
      const res = await rawBridgeHttpCall({
        url: `${baseUrl}/health`,
        method: 'GET',
        token,
        timeoutMs: 3200,
      });
      const latencyMs = Math.max(1, Math.round(performance.now() - started));

      if (res.status === 401) {
        const authFail: BridgeHealthResult = {
          online: false,
          latencyMs,
          normalizedUrl: baseUrl,
          error: 'Invalid Bridge Token — paste the exact Bridge Token printed by PowerShell.',
        };
        cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: authFail };
        return authFail;
      }

      if (!res.ok) {
        const fail: BridgeHealthResult = {
          online: false,
          latencyMs,
          normalizedUrl: baseUrl,
          error:
            res.status > 0
              ? `Bridge responded with HTTP ${res.status}.`
              : res.timeout
                ? 'Timed out reaching PC Bridge. Make sure PC & phone are on the same Wi-Fi and Windows Firewall allows port 8765.'
                : isNativeApp()
                  ? 'Could not reach PC Bridge over Wi-Fi. Confirm both devices are on the same Wi-Fi, the PC Bridge is running, and Windows Firewall allows port 8765.'
                  : 'Desktop Bridge is offline. Run the 1-line PowerShell setup above on your PC.',
        };
        cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: fail };
        return fail;
      }

      const data = (() => {
        try {
          return JSON.parse(res.text) as ParsedBridgeHealthJson;
        } catch {
          return {} as ParsedBridgeHealthJson;
        }
      })();

      const okResult: BridgeHealthResult = {
        online: true,
        latencyMs,
        platform: data.platform || 'Desktop OS',
        hostname: data.hostname,
        version: data.version || '4.2',
        mcpEnabled: Boolean(data.mcp),
        capabilities: data.capabilities,
        localIps: Array.isArray(data.localIps) ? data.localIps : undefined,
        universalUrl: data.universalUrl,
        lanMode: Boolean(data.lanMode),
        routeMode: isNativeApp() ? 'native_android_lan' : 'direct',
        normalizedUrl: baseUrl,
      };
      cachedBridgeHealth = { key: cacheKey, at: Date.now(), result: okResult };
      return okResult;
    } finally {
      if (inflightBridgeHealth?.key === cacheKey) {
        inflightBridgeHealth = null;
      }
    }
  })();

  if (!forceFresh) {
    inflightBridgeHealth = { key: cacheKey, promise: probePromise };
  }
  return probePromise;
}

const FAST_BRIDGE_ACTIONS = new Set([
  'mouse_control',
  'press_hotkey',
  'pc_clipboard',
  'window_control',
  'system_control',
  'type_text',
  'open_url',
]);

function getBridgeActionTimeoutMs(action: string): number {
  if (action === 'run_custom_script') return 22000;
  if (action === 'send_telegram') return 24000;
  if (FAST_BRIDGE_ACTIONS.has(action)) return 6500;
  return 12000;
}

function normalizeBridgeParams(action: string, params: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = { ...params };
  if (action === 'open_pc_app' || action === 'close_pc_app') {
    const name = String(out.appName ?? out.app_name ?? out.app ?? '').trim();
    if (name) out.appName = name;
  } else if (action === 'window_control') {
    const op = String(out.operation ?? out.command ?? out.action ?? 'list').trim();
    out.operation = op;
    out.command = op;
  } else if (action === 'mouse_control') {
    const op = String(out.operation ?? out.action ?? 'click').trim();
    out.operation = op;
    out.action = op;
    if (out.to_x !== undefined && out.toX === undefined) out.toX = out.to_x;
    if (out.to_y !== undefined && out.toY === undefined) out.toY = out.to_y;
  } else if (action === 'system_control') {
    const cmd = String(out.command ?? out.action ?? out.operation ?? '').trim();
    if (cmd) out.command = cmd;
  } else if (action === 'type_text') {
    if (out.press_enter !== undefined && out.pressEnter === undefined) {
      out.pressEnter = Boolean(out.press_enter);
    }
  } else if (action === 'file_operation') {
    if (out.new_path !== undefined && out.destination === undefined) {
      out.destination = out.new_path;
    }
  }
  return out;
}

export async function executeBridgeCommand(
  action: string,
  params: Record<string, unknown> = {}
): Promise<AutomationExecutionResult> {
  const normalized = normalizeBridgeUrl(getBridgeUrl());
  const baseUrl = normalized.ok ? normalized.value : DEFAULT_LOCAL_BRIDGE_URL;
  const token = getBridgeToken();
  const normalizedParams = normalizeBridgeParams(action, params);
  const timeoutMs = getBridgeActionTimeoutMs(action);

  // Resolve verified same-PC loopback transport when HTTPS desktop website uses PC's Universal LAN IP
  let targetOrigin = baseUrl;
  const lanLoopbackCandidate = getHttpsLanLoopbackCandidate(baseUrl);
  if (lanLoopbackCandidate) {
    const cachedLoopback = verifiedSamePcLoopbackMap.get(baseUrl);
    if (cachedLoopback) {
      targetOrigin = cachedLoopback;
    } else {
      const verified = await testLocalBridgeHealth(baseUrl, token, { forceFresh: true });
      if (!verified.online) {
        return {
          ok: false,
          tier: 'pc_bridge',
          summary: verified.error || 'Desktop Bridge is offline.',
          response: { status: 'offline', message: verified.error || 'Desktop Bridge is offline.' },
          launchAction: {
            uri: '#open_desktop_bridge_settings',
            label: 'Open Desktop Bridge Settings',
            requiresTap: true,
            actionType: 'open_settings',
          },
        };
      }
      targetOrigin = verifiedSamePcLoopbackMap.get(baseUrl) || baseUrl;
    }
  }

  const res = await rawBridgeHttpCall({
    url: `${targetOrigin}/execute`,
    method: 'POST',
    token,
    body: JSON.stringify({ action, params: normalizedParams }),
    timeoutMs,
  });

  if (res.status === 0) {
    invalidateBridgeHealthCache();
    const offlineMsg = res.timeout
      ? `Desktop Bridge timed out running ${action}.`
      : isNativeApp()
        ? 'Could not reach your PC Bridge over Wi-Fi. Confirm PC Bridge is running and both devices share the same Wi-Fi.'
        : 'Desktop Bridge is offline on port 8765. Run the 1-line PowerShell setup in Settings → Desktop PC Automation.';
    return {
      ok: false,
      tier: 'pc_bridge',
      summary: offlineMsg,
      response: { status: res.timeout ? 'timeout' : 'offline', message: offlineMsg },
      launchAction: {
        uri: '#open_desktop_bridge_settings',
        label: 'Open Desktop Bridge Settings',
        requiresTap: true,
        actionType: 'open_settings',
      },
    };
  }

  const data = (() => {
    try {
      return JSON.parse(res.text) as {
        status?: string;
        message?: string;
        data?: Record<string, unknown>;
        inlineImageBase64?: string;
      };
    } catch {
      return {} as {
        status?: string;
        message?: string;
        data?: Record<string, unknown>;
        inlineImageBase64?: string;
      };
    }
  })();

  if (!res.ok || data.status === 'error') {
    const errMsg =
      res.status === 401
        ? 'Invalid Bridge Token. Update your token in Settings → Desktop PC Automation.'
        : data.message || `Bridge execution failed (HTTP ${res.status}).`;
    return {
      ok: false,
      tier: 'pc_bridge',
      summary: errMsg,
      response: {
        status: String(data.data?.status || 'error'),
        message: errMsg,
        ...(data.data ? { data: data.data } : {}),
      },
    };
  }

  const summary = data.message || `Executed ${action} on local PC.`;
  if (action === 'send_telegram' && data.data && data.data.sent === false) {
    const safeStopStatus = String(data.data.status || 'not_found');
    return {
      ok: false,
      tier: 'pc_bridge',
      summary,
      response: {
        status: safeStopStatus,
        message: summary,
        ...(data.data.matchedContact ? { matchedContact: data.data.matchedContact } : {}),
        ...(data.data.matchStage ? { matchStage: data.data.matchStage } : {}),
        ...(Array.isArray(data.data.candidates) ? { candidates: data.data.candidates } : {}),
        data: data.data,
      },
    };
  }
  return {
    ok: true,
    tier: 'pc_bridge',
    summary,
    response: {
      status: String(data.data?.status || 'success'),
      message: summary,
      ...(data.data ? { data: data.data } : {}),
    },
    ...(data.inlineImageBase64 ? { inlineImageBase64: data.inlineImageBase64 } : {}),
  };
}

export interface BridgeHardwareStats {
  cpuPercent: number | null;
  gpuPercent: number | null;
  ramPercent: number | null;
  ramUsedGb: number | null;
  ramTotalGb: number | null;
  diskPercent?: number | null;
  batteryPercent?: number | null;
  powerPlugged?: boolean;
  activeWindow?: string;
  updatedAt: number;
}

export async function fetchBridgeHardwareStats(): Promise<BridgeHardwareStats | null> {
  try {
    const res = await executeBridgeCommand('get_system_stats', {});
    if (!res.ok) return null;
    const rawData = (res.response?.data as Record<string, unknown> | undefined) || {};
    const toNum = (v: unknown): number | null => {
      const n = typeof v === 'number' ? v : typeof v === 'string' ? Number(v) : NaN;
      return Number.isFinite(n) ? Math.max(0, Math.round(n * 10) / 10) : null;
    };
    return {
      cpuPercent: toNum(rawData.cpuPercent),
      gpuPercent: toNum(rawData.gpuPercent),
      ramPercent: toNum(rawData.ramPercent),
      ramUsedGb: toNum(rawData.ramUsedGb),
      ramTotalGb: toNum(rawData.ramTotalGb),
      diskPercent: toNum(rawData.diskPercent),
      batteryPercent: toNum(rawData.batteryPercent),
      powerPlugged: typeof rawData.powerPlugged === 'boolean' ? rawData.powerPlugged : undefined,
      activeWindow: typeof rawData.activeWindow === 'string' ? rawData.activeWindow : undefined,
      updatedAt: Date.now(),
    };
  } catch {
    return null;
  }
}

// ============================================================================
// Native Android App Launch Registry
// - Native APK launches any installed package directly via Android PackageManager.
// - Browser fallback uses safe browsable intents with JARVIS self-fallback.
// ============================================================================

type AndroidLaunchMode = 'browsable_intent' | 'direct_scheme' | 'os_launcher_only';

interface AndroidAppSpec {
  displayName: string;
  packageName: string;
  launchMode: AndroidLaunchMode;
  scheme?: string;
  hostPath?: string;
  directUri?: string;
}

function buildJarvisSelfFallbackUrl(displayName: string): string {
  const safeName = displayName.replace(/[^a-zA-Z0-9 ._-]/g, '').trim() || 'App';
  if (typeof window !== 'undefined' && window.location?.origin) {
    return `${window.location.origin}/#app_not_installed=${encodeURIComponent(safeName)}`;
  }
  return `https://jarvis.local/#app_not_installed=${encodeURIComponent(safeName)}`;
}

function buildSafeBrowsableIntentUri(spec: AndroidAppSpec): string | null {
  if (spec.launchMode === 'os_launcher_only') {
    return null;
  }
  if (spec.launchMode === 'direct_scheme') {
    return spec.directUri || null;
  }
  if (!spec.scheme || !spec.packageName) {
    return null;
  }
  const hostPath = spec.hostPath || '';
  const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl(spec.displayName));
  return `intent://${hostPath}#Intent;scheme=${spec.scheme};package=${spec.packageName};action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
}

const KNOWN_ANDROID_APPS: Record<string, AndroidAppSpec> = {
  whatsapp: {
    displayName: 'WhatsApp',
    packageName: 'com.whatsapp',
    launchMode: 'browsable_intent',
    scheme: 'whatsapp',
    hostPath: 'send?text=',
  },
  'whatsapp business': {
    displayName: 'WhatsApp Business',
    packageName: 'com.whatsapp.w4b',
    launchMode: 'browsable_intent',
    scheme: 'whatsapp',
    hostPath: 'send?text=',
  },
  youtube: {
    displayName: 'YouTube',
    packageName: 'com.google.android.youtube',
    launchMode: 'browsable_intent',
    scheme: 'https',
    hostPath: 'www.youtube.com/',
  },
  'youtube music': {
    displayName: 'YouTube Music',
    packageName: 'com.google.android.apps.youtube.music',
    launchMode: 'browsable_intent',
    scheme: 'vnd.youtube.music',
    hostPath: 'music.youtube.com/',
  },
  'yt music': {
    displayName: 'YouTube Music',
    packageName: 'com.google.android.apps.youtube.music',
    launchMode: 'browsable_intent',
    scheme: 'vnd.youtube.music',
    hostPath: 'music.youtube.com/',
  },
  spotify: {
    displayName: 'Spotify',
    packageName: 'com.spotify.music',
    launchMode: 'browsable_intent',
    scheme: 'spotify',
    hostPath: 'home',
  },
  instagram: {
    displayName: 'Instagram',
    packageName: 'com.instagram.android',
    launchMode: 'browsable_intent',
    scheme: 'instagram',
    hostPath: 'app',
  },
  telegram: {
    displayName: 'Telegram',
    packageName: 'org.telegram.messenger',
    launchMode: 'browsable_intent',
    scheme: 'tg',
    hostPath: 'open',
  },
  gmail: {
    displayName: 'Gmail',
    packageName: 'com.google.android.gm',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.MAIN;category=android.intent.category.APP_EMAIL;end',
  },
  mail: {
    displayName: 'Gmail',
    packageName: 'com.google.android.gm',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.MAIN;category=android.intent.category.APP_EMAIL;end',
  },
  chrome: {
    displayName: 'Chrome',
    packageName: 'com.android.chrome',
    launchMode: 'os_launcher_only',
  },
  calendar: {
    displayName: 'Calendar',
    packageName: 'com.google.android.calendar',
    launchMode: 'os_launcher_only',
  },
  clock: {
    displayName: 'Clock',
    packageName: 'com.google.android.deskclock',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.SHOW_ALARMS;end',
  },
  alarm: {
    displayName: 'Clock & Alarms',
    packageName: 'com.google.android.deskclock',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.SHOW_ALARMS;end',
  },
  alarms: {
    displayName: 'Clock & Alarms',
    packageName: 'com.google.android.deskclock',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.SHOW_ALARMS;end',
  },
  'clock/alarms': {
    displayName: 'Clock & Alarms',
    packageName: 'com.google.android.deskclock',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.SHOW_ALARMS;end',
  },
  calculator: {
    displayName: 'Calculator',
    packageName: 'com.google.android.calculator',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.MAIN;category=android.intent.category.APP_CALCULATOR;end',
  },
  camera: {
    displayName: 'Camera',
    packageName: 'com.android.camera',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.media.action.STILL_IMAGE_CAMERA;end',
  },
  settings: {
    displayName: 'Settings',
    packageName: 'com.android.settings',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.settings.SETTINGS;end',
  },
  messages: {
    displayName: 'Messages',
    packageName: 'com.google.android.apps.messaging',
    launchMode: 'direct_scheme',
    directUri: 'smsto:',
  },
  sms: {
    displayName: 'Messages',
    packageName: 'com.google.android.apps.messaging',
    launchMode: 'direct_scheme',
    directUri: 'smsto:',
  },
  phone: {
    displayName: 'Phone',
    packageName: 'com.google.android.dialer',
    launchMode: 'direct_scheme',
    directUri: 'tel:',
  },
  dialer: {
    displayName: 'Phone',
    packageName: 'com.google.android.dialer',
    launchMode: 'direct_scheme',
    directUri: 'tel:',
  },
  contacts: {
    displayName: 'Contacts',
    packageName: 'com.google.android.contacts',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.MAIN;category=android.intent.category.APP_CONTACTS;end',
  },
  photos: {
    displayName: 'Google Photos',
    packageName: 'com.google.android.apps.photos',
    launchMode: 'os_launcher_only',
  },
  'google photos': {
    displayName: 'Google Photos',
    packageName: 'com.google.android.apps.photos',
    launchMode: 'os_launcher_only',
  },
  gallery: {
    displayName: 'Gallery',
    packageName: 'com.google.android.apps.photos',
    launchMode: 'direct_scheme',
    directUri: 'intent://#Intent;action=android.intent.action.MAIN;category=android.intent.category.APP_GALLERY;end',
  },
  files: {
    displayName: 'Files',
    packageName: 'com.google.android.apps.nbu.files',
    launchMode: 'os_launcher_only',
  },
  'file manager': {
    displayName: 'Files',
    packageName: 'com.google.android.apps.nbu.files',
    launchMode: 'os_launcher_only',
  },
  drive: {
    displayName: 'Google Drive',
    packageName: 'com.google.android.apps.docs',
    launchMode: 'os_launcher_only',
  },
  'google drive': {
    displayName: 'Google Drive',
    packageName: 'com.google.android.apps.docs',
    launchMode: 'os_launcher_only',
  },
  keep: {
    displayName: 'Google Keep',
    packageName: 'com.google.android.keep',
    launchMode: 'os_launcher_only',
  },
  'samsung notes': {
    displayName: 'Samsung Notes',
    packageName: 'com.samsung.android.app.notes',
    launchMode: 'os_launcher_only',
  },
  'mi notes': {
    displayName: 'Xiaomi Notes',
    packageName: 'com.miui.notes',
    launchMode: 'os_launcher_only',
  },
  notes: {
    displayName: 'Notes',
    packageName: 'com.google.android.keep',
    launchMode: 'os_launcher_only',
  },
  netflix: {
    displayName: 'Netflix',
    packageName: 'com.netflix.mediaclient',
    launchMode: 'browsable_intent',
    scheme: 'nflx',
    hostPath: 'browse',
  },
  'prime video': {
    displayName: 'Prime Video',
    packageName: 'com.amazon.avod.thirdpartyclient',
    launchMode: 'browsable_intent',
    scheme: 'primevideo',
    hostPath: '',
  },
  hotstar: {
    displayName: 'JioHotstar',
    packageName: 'in.startv.hotstar',
    launchMode: 'browsable_intent',
    scheme: 'hotstar',
    hostPath: '',
  },
  jiohotstar: {
    displayName: 'JioHotstar',
    packageName: 'in.startv.hotstar',
    launchMode: 'browsable_intent',
    scheme: 'hotstar',
    hostPath: '',
  },
  jiocinema: {
    displayName: 'JioCinema',
    packageName: 'com.jio.media.ondemand',
    launchMode: 'os_launcher_only',
  },
  facebook: {
    displayName: 'Facebook',
    packageName: 'com.facebook.katana',
    launchMode: 'browsable_intent',
    scheme: 'fb',
    hostPath: 'feed',
  },
  messenger: {
    displayName: 'Messenger',
    packageName: 'com.facebook.orca',
    launchMode: 'browsable_intent',
    scheme: 'fb-messenger',
    hostPath: '',
  },
  twitter: {
    displayName: 'X',
    packageName: 'com.twitter.android',
    launchMode: 'browsable_intent',
    scheme: 'twitter',
    hostPath: 'timeline',
  },
  x: {
    displayName: 'X',
    packageName: 'com.twitter.android',
    launchMode: 'browsable_intent',
    scheme: 'twitter',
    hostPath: 'timeline',
  },
  snapchat: {
    displayName: 'Snapchat',
    packageName: 'com.snapchat.android',
    launchMode: 'browsable_intent',
    scheme: 'snapchat',
    hostPath: '',
  },
  linkedin: {
    displayName: 'LinkedIn',
    packageName: 'com.linkedin.android',
    launchMode: 'browsable_intent',
    scheme: 'linkedin',
    hostPath: 'feed',
  },
  discord: {
    displayName: 'Discord',
    packageName: 'com.discord',
    launchMode: 'browsable_intent',
    scheme: 'discord',
    hostPath: '',
  },
  reddit: {
    displayName: 'Reddit',
    packageName: 'com.reddit.frontpage',
    launchMode: 'browsable_intent',
    scheme: 'reddit',
    hostPath: '',
  },
  threads: {
    displayName: 'Threads',
    packageName: 'com.instagram.barcelona',
    launchMode: 'browsable_intent',
    scheme: 'barcelona',
    hostPath: '',
  },
  gpay: {
    displayName: 'Google Pay',
    packageName: 'com.google.android.apps.nbu.paisa.user',
    launchMode: 'browsable_intent',
    scheme: 'tez',
    hostPath: 'upi',
  },
  'google pay': {
    displayName: 'Google Pay',
    packageName: 'com.google.android.apps.nbu.paisa.user',
    launchMode: 'browsable_intent',
    scheme: 'tez',
    hostPath: 'upi',
  },
  phonepe: {
    displayName: 'PhonePe',
    packageName: 'com.phonepe.app',
    launchMode: 'browsable_intent',
    scheme: 'phonepe',
    hostPath: 'pay',
  },
  paytm: {
    displayName: 'Paytm',
    packageName: 'net.one97.paytm',
    launchMode: 'browsable_intent',
    scheme: 'paytmmp',
    hostPath: '',
  },
  cred: {
    displayName: 'CRED',
    packageName: 'com.dreamplug.androidapp',
    launchMode: 'browsable_intent',
    scheme: 'credpay',
    hostPath: '',
  },
  amazon: {
    displayName: 'Amazon',
    packageName: 'in.amazon.mShop.android.shopping',
    launchMode: 'browsable_intent',
    scheme: 'com.amazon.mobile.shopping',
    hostPath: '',
  },
  flipkart: {
    displayName: 'Flipkart',
    packageName: 'com.flipkart.android',
    launchMode: 'browsable_intent',
    scheme: 'flipkart',
    hostPath: '',
  },
  myntra: {
    displayName: 'Myntra',
    packageName: 'com.myntra.android',
    launchMode: 'browsable_intent',
    scheme: 'myntra',
    hostPath: '',
  },
  meesho: {
    displayName: 'Meesho',
    packageName: 'com.meesho.supply',
    launchMode: 'browsable_intent',
    scheme: 'meesho',
    hostPath: '',
  },
  swiggy: {
    displayName: 'Swiggy',
    packageName: 'in.swiggy.android',
    launchMode: 'browsable_intent',
    scheme: 'swiggy',
    hostPath: '',
  },
  zomato: {
    displayName: 'Zomato',
    packageName: 'com.application.zomato',
    launchMode: 'browsable_intent',
    scheme: 'zomato',
    hostPath: '',
  },
  blinkit: {
    displayName: 'Blinkit',
    packageName: 'com.grofers.customerapp',
    launchMode: 'browsable_intent',
    scheme: 'grofers',
    hostPath: '',
  },
  zepto: {
    displayName: 'Zepto',
    packageName: 'com.zeptoconsumerapp',
    launchMode: 'browsable_intent',
    scheme: 'zepto',
    hostPath: '',
  },
  uber: {
    displayName: 'Uber',
    packageName: 'com.ubercab',
    launchMode: 'browsable_intent',
    scheme: 'uber',
    hostPath: '',
  },
  ola: {
    displayName: 'Ola',
    packageName: 'com.olacabs.customer',
    launchMode: 'browsable_intent',
    scheme: 'olacabs',
    hostPath: '',
  },
  rapido: {
    displayName: 'Rapido',
    packageName: 'com.rapido.passenger',
    launchMode: 'browsable_intent',
    scheme: 'rapido',
    hostPath: '',
  },
  truecaller: {
    displayName: 'Truecaller',
    packageName: 'com.truecaller',
    launchMode: 'browsable_intent',
    scheme: 'truecaller',
    hostPath: '',
  },
  chatgpt: {
    displayName: 'ChatGPT',
    packageName: 'com.openai.chatgpt',
    launchMode: 'os_launcher_only',
  },
  vlc: {
    displayName: 'VLC',
    packageName: 'org.videolan.vlc',
    launchMode: 'os_launcher_only',
  },
  'play store': {
    displayName: 'Play Store',
    packageName: 'com.android.vending',
    launchMode: 'direct_scheme',
    directUri: 'market://details?id=com.android.vending',
  },
  bgmi: {
    displayName: 'BGMI',
    packageName: 'com.pubg.imobile',
    launchMode: 'os_launcher_only',
  },
  'battlegrounds mobile india': {
    displayName: 'BGMI',
    packageName: 'com.pubg.imobile',
    launchMode: 'os_launcher_only',
  },
  pubg: {
    displayName: 'BGMI',
    packageName: 'com.pubg.imobile',
    launchMode: 'os_launcher_only',
  },
  'free fire': {
    displayName: 'Free Fire MAX',
    packageName: 'com.dts.freefiremax',
    launchMode: 'os_launcher_only',
  },
  'free fire max': {
    displayName: 'Free Fire MAX',
    packageName: 'com.dts.freefiremax',
    launchMode: 'os_launcher_only',
  },
  codm: {
    displayName: 'Call of Duty Mobile',
    packageName: 'com.activision.callofduty.shooter',
    launchMode: 'os_launcher_only',
  },
  'call of duty': {
    displayName: 'Call of Duty Mobile',
    packageName: 'com.activision.callofduty.shooter',
    launchMode: 'os_launcher_only',
  },
  'clash of clans': {
    displayName: 'Clash of Clans',
    packageName: 'com.supercell.clashofclans',
    launchMode: 'os_launcher_only',
  },
  jiotv: {
    displayName: 'JioTV',
    packageName: 'com.jio.jioplay.tv',
    launchMode: 'browsable_intent',
    scheme: 'jiotv',
    hostPath: '',
  },
  jiosaavn: {
    displayName: 'JioSaavn',
    packageName: 'com.jio.media.jiobeats',
    launchMode: 'browsable_intent',
    scheme: 'jiosaavn',
    hostPath: '',
  },
  'mx player': {
    displayName: 'MX Player',
    packageName: 'com.mxtech.videoplayer.ad',
    launchMode: 'os_launcher_only',
  },
  brave: {
    displayName: 'Brave',
    packageName: 'com.brave.browser',
    launchMode: 'os_launcher_only',
  },
  firefox: {
    displayName: 'Firefox',
    packageName: 'org.mozilla.firefox',
    launchMode: 'os_launcher_only',
  },
  digilocker: {
    displayName: 'DigiLocker',
    packageName: 'com.digilocker.android',
    launchMode: 'os_launcher_only',
  },
  irctc: {
    displayName: 'IRCTC Rail Connect',
    packageName: 'cris.org.in.prs.ima',
    launchMode: 'os_launcher_only',
  },
  makemytrip: {
    displayName: 'MakeMyTrip',
    packageName: 'com.makemytrip',
    launchMode: 'browsable_intent',
    scheme: 'mmt',
    hostPath: '',
  },
  bookmyshow: {
    displayName: 'BookMyShow',
    packageName: 'com.bt.bms',
    launchMode: 'browsable_intent',
    scheme: 'bms',
    hostPath: '',
  },
  nykaa: {
    displayName: 'Nykaa',
    packageName: 'com.fsn.nykaa',
    launchMode: 'browsable_intent',
    scheme: 'nykaa',
    hostPath: '',
  },
  ajio: {
    displayName: 'AJIO',
    packageName: 'com.ril.ajio',
    launchMode: 'browsable_intent',
    scheme: 'ajio',
    hostPath: '',
  },
  groww: {
    displayName: 'Groww',
    packageName: 'com.nextbillion.groww',
    launchMode: 'browsable_intent',
    scheme: 'groww',
    hostPath: '',
  },
  kite: {
    displayName: 'Zerodha Kite',
    packageName: 'com.zerodha.kite3',
    launchMode: 'browsable_intent',
    scheme: 'kite',
    hostPath: '',
  },
  zerodha: {
    displayName: 'Zerodha Kite',
    packageName: 'com.zerodha.kite3',
    launchMode: 'browsable_intent',
    scheme: 'kite',
    hostPath: '',
  },
  // Travel, Trains, Drones, Automation, Video/Photo Editors, Telecom & Popular Indian/Global Apps
  'where is my train': {
    displayName: 'Where is my Train',
    packageName: 'com.whereismytrain.android',
    launchMode: 'os_launcher_only',
  },
  'dji mimo': {
    displayName: 'DJI Mimo',
    packageName: 'dji.mimo',
    launchMode: 'os_launcher_only',
  },
  'dji fly': {
    displayName: 'DJI Fly',
    packageName: 'dji.go.v5',
    launchMode: 'os_launcher_only',
  },
  ixigo: {
    displayName: 'ixigo Trains',
    packageName: 'com.ixigo.train.ixitrain',
    launchMode: 'os_launcher_only',
  },
  confirmtkt: {
    displayName: 'ConfirmTkt',
    packageName: 'com.confirmtkt.lite',
    launchMode: 'os_launcher_only',
  },
  redbus: {
    displayName: 'redBus',
    packageName: 'in.redbus.android',
    launchMode: 'os_launcher_only',
  },
  'google maps': {
    displayName: 'Google Maps',
    packageName: 'com.google.android.apps.maps',
    launchMode: 'browsable_intent',
    scheme: 'geo',
    hostPath: '0,0',
  },
  maps: {
    displayName: 'Google Maps',
    packageName: 'com.google.android.apps.maps',
    launchMode: 'browsable_intent',
    scheme: 'geo',
    hostPath: '0,0',
  },
  'google translate': {
    displayName: 'Google Translate',
    packageName: 'com.google.android.apps.translate',
    launchMode: 'os_launcher_only',
  },
  translate: {
    displayName: 'Google Translate',
    packageName: 'com.google.android.apps.translate',
    launchMode: 'os_launcher_only',
  },
  'google lens': {
    displayName: 'Google Lens',
    packageName: 'com.google.ar.lens',
    launchMode: 'os_launcher_only',
  },
  'google docs': {
    displayName: 'Google Docs',
    packageName: 'com.google.android.apps.docs.editors.docs',
    launchMode: 'os_launcher_only',
  },
  'google sheets': {
    displayName: 'Google Sheets',
    packageName: 'com.google.android.apps.docs.editors.sheets',
    launchMode: 'os_launcher_only',
  },
  'google meet': {
    displayName: 'Google Meet',
    packageName: 'com.google.android.apps.tachyon',
    launchMode: 'os_launcher_only',
  },
  meet: {
    displayName: 'Google Meet',
    packageName: 'com.google.android.apps.tachyon',
    launchMode: 'os_launcher_only',
  },
  zoom: {
    displayName: 'Zoom',
    packageName: 'us.zoom.videomeetings',
    launchMode: 'os_launcher_only',
  },
  teams: {
    displayName: 'Microsoft Teams',
    packageName: 'com.microsoft.teams',
    launchMode: 'os_launcher_only',
  },
  capcut: {
    displayName: 'CapCut',
    packageName: 'com.lemon.lvoverseas',
    launchMode: 'os_launcher_only',
  },
  vn: {
    displayName: 'VN Video Editor',
    packageName: 'com.frontrow.vlog',
    launchMode: 'os_launcher_only',
  },
  canva: {
    displayName: 'Canva',
    packageName: 'com.canva.editor',
    launchMode: 'os_launcher_only',
  },
  inshot: {
    displayName: 'InShot',
    packageName: 'com.camerasideas.instashot',
    launchMode: 'os_launcher_only',
  },
  snapseed: {
    displayName: 'Snapseed',
    packageName: 'com.niksoftware.snapseed',
    launchMode: 'os_launcher_only',
  },
  lightroom: {
    displayName: 'Adobe Lightroom',
    packageName: 'com.adobe.lrmobile',
    launchMode: 'os_launcher_only',
  },
  picsart: {
    displayName: 'Picsart',
    packageName: 'com.picsart.studio',
    launchMode: 'os_launcher_only',
  },
  myjio: {
    displayName: 'MyJio',
    packageName: 'com.jio.myjio',
    launchMode: 'os_launcher_only',
  },
  airtel: {
    displayName: 'Airtel Thanks',
    packageName: 'com.myairtelapp',
    launchMode: 'os_launcher_only',
  },
  vi: {
    displayName: 'Vi App',
    packageName: 'com.mventus.selfcare.activity',
    launchMode: 'os_launcher_only',
  },
  bharatpe: {
    displayName: 'BharatPe',
    packageName: 'com.bharatpe.app',
    launchMode: 'os_launcher_only',
  },
  'sbi yono': {
    displayName: 'YONO SBI',
    packageName: 'com.sbi.lotusintouch',
    launchMode: 'os_launcher_only',
  },
  hdfc: {
    displayName: 'HDFC Bank',
    packageName: 'com.snapwork.hdfc',
    launchMode: 'os_launcher_only',
  },
  notion: {
    displayName: 'Notion',
    packageName: 'notion.id',
    launchMode: 'os_launcher_only',
  },
  duolingo: {
    displayName: 'Duolingo',
    packageName: 'com.duolingo',
    launchMode: 'os_launcher_only',
  },
  shazam: {
    displayName: 'Shazam',
    packageName: 'com.shazam.android',
    launchMode: 'os_launcher_only',
  },
  edge: {
    displayName: 'Microsoft Edge',
    packageName: 'com.microsoft.emmx',
    launchMode: 'os_launcher_only',
  },
  opera: {
    displayName: 'Opera',
    packageName: 'com.opera.browser',
    launchMode: 'os_launcher_only',
  },
  roblox: {
    displayName: 'Roblox',
    packageName: 'com.roblox.client',
    launchMode: 'os_launcher_only',
  },
  'subway surfers': {
    displayName: 'Subway Surfers',
    packageName: 'com.kiloo.subwaysurf',
    launchMode: 'os_launcher_only',
  },
  'ludo king': {
    displayName: 'Ludo King',
    packageName: 'com.ludo.king',
    launchMode: 'os_launcher_only',
  },
  sonyliv: {
    displayName: 'SonyLIV',
    packageName: 'com.sonyliv',
    launchMode: 'os_launcher_only',
  },
  zee5: {
    displayName: 'ZEE5',
    packageName: 'com.graymatrix.did',
    launchMode: 'os_launcher_only',
  },
  bigbasket: {
    displayName: 'BigBasket',
    packageName: 'com.bigbasket.mobileapp',
    launchMode: 'os_launcher_only',
  },
  '1mg': {
    displayName: 'Tata 1mg',
    packageName: 'com.aranoah.healthkart.plus',
    launchMode: 'os_launcher_only',
  },
  netmeds: {
    displayName: 'Netmeds',
    packageName: 'com.NetmedsMarketplace.Netmeds',
    launchMode: 'os_launcher_only',
  },
  umang: {
    displayName: 'UMANG',
    packageName: 'in.gov.umang.negd.g2c',
    launchMode: 'os_launcher_only',
  },
  mparivahan: {
    displayName: 'NextGen mParivahan',
    packageName: 'com.nic.mparivahan',
    launchMode: 'os_launcher_only',
  },
  'google chrome': {
    displayName: 'Chrome',
    packageName: 'com.android.chrome',
    launchMode: 'os_launcher_only',
  },
};

const SHORTHAND_APP_ALIASES: Record<string, string> = {
  insta: 'instagram',
  ig: 'instagram',
  wp: 'whatsapp',
  wa: 'whatsapp',
  yt: 'youtube',
  calc: 'calculator',
  cam: 'camera',
  tele: 'telegram',
  tg: 'telegram',
  fb: 'facebook',
  snap: 'snapchat',
  playstore: 'play store',
  'google play': 'play store',
  'bgmi game': 'bgmi',
  ff: 'free fire',
  coc: 'clash of clans',
  cod: 'codm',
  mmt: 'makemytrip',
  bms: 'bookmyshow',
  // Common Hinglish & voice-recognition spellings
  'where is train': 'where is my train',
  'where is the train': 'where is my train',
  whereismytrain: 'where is my train',
  'train app': 'where is my train',
  'train status': 'where is my train',
  'dji memo': 'dji mimo',
  djimimo: 'dji mimo',
  djimemo: 'dji mimo',
  dji: 'dji mimo',
  'irctc rail connect': 'irctc',
  'rail connect': 'irctc',
  'airtel thanks': 'airtel',
  'my jio': 'myjio',
  jio: 'myjio',
  yono: 'sbi yono',
  'yono sbi': 'sbi yono',
  'vn editor': 'vn',
  'vn video editor': 'vn',
  'tata 1mg': '1mg',
  parivahan: 'mparivahan',
  'sony liv': 'sonyliv',
  ludo: 'ludo king',
  'confirm ticket': 'confirmtkt',
};

// Pre-computed O(1) normalized lookup table (zero per-call allocations or object scans)
const NORMALIZED_APP_INDEX = new Map<string, { key: string; spec: AndroidAppSpec }>();
for (const [k, spec] of Object.entries(KNOWN_ANDROID_APPS)) {
  NORMALIZED_APP_INDEX.set(k, { key: k, spec });
  const compact = k.replace(/\s+/g, '');
  if (!NORMALIZED_APP_INDEX.has(compact)) {
    NORMALIZED_APP_INDEX.set(compact, { key: k, spec });
  }
}
for (const [alias, target] of Object.entries(SHORTHAND_APP_ALIASES)) {
  const spec = KNOWN_ANDROID_APPS[target];
  if (spec) {
    NORMALIZED_APP_INDEX.set(alias, { key: target, spec });
  }
}

const HINGLISH_PHONE_FILLER_RE =
  /\b((mere|apne|is|mera|apna)\s+(phone|mobile)\s+(me|mein|mai|pe|par|se|ka|ke|ki)|(phone|mobile)\s+(me|mein|mai|pe|par|se|ka|ke|ki)|on\s+my\s+phone|in\s+my\s+phone|from\s+my\s+phone|on\s+phone|my\s+phone|on\s+my\s+mobile|in\s+my\s+mobile)\b/g;
const COMMAND_FILLER_RE =
  /\b(open|launch|start|kholo|khol\s+do|chalu\s+karo|chalao|karo|please|jarvis|app|application|android|mobile|native|game)\b/g;

function findKnownAndroidApp(rawAppName: string): { key: string; spec: AndroidAppSpec } | null {
  const lowerRaw = rawAppName.trim().toLowerCase();
  if (!lowerRaw) return null;

  const exact = NORMALIZED_APP_INDEX.get(lowerRaw);
  if (exact) return exact;

  // Strip Hinglish & English filler phrases ("mere phone me", "phone mein", "phone se", "on my phone", etc.)
  // so phrases like "mere phone se whatsapp kholo" NEVER falsely match the "phone" dialer app!
  const cleaned = lowerRaw
    .replace(HINGLISH_PHONE_FILLER_RE, ' ')
    .replace(COMMAND_FILLER_RE, ' ')
    .replace(/\s+/g, ' ')
    .trim();

  if (cleaned) {
    const directCleaned =
      NORMALIZED_APP_INDEX.get(cleaned) || NORMALIZED_APP_INDEX.get(cleaned.replace(/\s+/g, ''));
    if (directCleaned) return directCleaned;

    // Safe token fallback for multi-word spoken commands — explicitly excludes 'phone'/'dialer'
    // so ambient filler words can NEVER misfire the Phone dialer.
    const tokens = cleaned.split(' ');
    if (tokens.length > 1) {
      for (const token of tokens) {
        if (token === 'phone' || token === 'dialer' || token.length < 2) continue;
        const match = NORMALIZED_APP_INDEX.get(token);
        if (match) return match;
      }
    }
  }

  return null;
}

/**
 * Execution-time Phone-Hijack Guard:
 * If the AI mistakenly passes "phone" or "dialer" to open_android_app while the user's
 * actual utterance clearly names another app (e.g. "mere phone mein BGMI kholo" or
 * "open WhatsApp on my phone"), rescue and return the real target app name instead!
 */
function rescueTargetAppFromUtterance(rawAppName: string, userUtterance?: string): string {
  const cleanedRaw = rawAppName.trim();
  const lowerRaw = cleanedRaw.toLowerCase();
  if (!userUtterance || (lowerRaw !== 'phone' && lowerRaw !== 'dialer' && lowerRaw !== 'phone app')) {
    return cleanedRaw;
  }

  const strippedUtterance = userUtterance
    .toLowerCase()
    .replace(HINGLISH_PHONE_FILLER_RE, ' ')
    .replace(COMMAND_FILLER_RE, ' ')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();

  if (!strippedUtterance) return cleanedRaw;

  // Check known Android apps registry (excluding phone/dialer)
  const known = findKnownAndroidApp(strippedUtterance);
  if (known && known.key !== 'phone' && known.key !== 'dialer') {
    return known.spec.displayName;
  }

  return cleanedRaw;
}

const ANDROID_SETTINGS_INTENTS: Record<string, string> = {
  settings: 'intent://#Intent;action=android.settings.SETTINGS;end',
  wifi_settings: 'intent://#Intent;action=android.settings.WIFI_SETTINGS;end',
  wifi: 'intent://#Intent;action=android.settings.WIFI_SETTINGS;end',
  bluetooth_settings: 'intent://#Intent;action=android.settings.BLUETOOTH_SETTINGS;end',
  bluetooth: 'intent://#Intent;action=android.settings.BLUETOOTH_SETTINGS;end',
  display_settings: 'intent://#Intent;action=android.settings.DISPLAY_SETTINGS;end',
  brightness_settings: 'intent://#Intent;action=android.settings.DISPLAY_SETTINGS;end',
  sound_settings: 'intent://#Intent;action=android.settings.SOUND_SETTINGS;end',
  location_settings: 'intent://#Intent;action=android.settings.LOCATION_SOURCE_SETTINGS;end',
  battery_settings: 'intent://#Intent;action=android.intent.action.POWER_USAGE_SUMMARY;end',
  hotspot_settings: 'intent://#Intent;action=android.settings.WIRELESS_SETTINGS;end',
  dnd_settings: 'intent://#Intent;action=android.settings.ZEN_MODE_PRIORITY_SETTINGS;end',
  airplane_settings: 'intent://#Intent;action=android.settings.AIRPLANE_MODE_SETTINGS;end',
  nfc_settings: 'intent://#Intent;action=android.settings.NFC_SETTINGS;end',
  cast_settings: 'intent://#Intent;action=android.settings.CAST_SETTINGS;end',
};

let lastTriggeredUri = '';
let lastTriggeredAt = 0;

function triggerExternalLink(url: string, newTab = true): void {
  const now = Date.now();
  // Deduplicate rapid duplicate launches within 450ms so Android Chrome never double-fires intents
  if (url === lastTriggeredUri && now - lastTriggeredAt < 450) {
    return;
  }
  lastTriggeredUri = url;
  lastTriggeredAt = now;

  const isNativeScheme = isSafeNativeLaunchUri(url);
  const a = document.createElement('a');
  a.href = url;
  if (newTab && !isNativeScheme) {
    a.target = '_blank';
    a.rel = 'noopener noreferrer';
  }
  a.style.display = 'none';
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
}

function buildBraveYouTubeUrl(rawUrl: string, fallbackUrl = 'https://m.youtube.com/'): string {
  const normalized = /^https?:\/\//i.test(rawUrl.trim()) ? rawUrl.trim() : `https://${rawUrl.trim()}`;
  try {
    const parsed = new URL(normalized);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return fallbackUrl;
    const host = parsed.hostname.toLowerCase();
    if (host === 'youtu.be') {
      const vid = parsed.pathname.slice(1).split('/')[0];
      if (!vid) return fallbackUrl;
      const watchParams = new URLSearchParams(parsed.search);
      watchParams.set('v', vid);
      return `https://m.youtube.com/watch?${watchParams.toString()}${parsed.hash || ''}`;
    }
    if (host === 'music.youtube.com') {
      parsed.protocol = 'https:';
      return parsed.toString();
    }
    if (host === 'youtube.com' || host === 'www.youtube.com' || host === 'm.youtube.com') {
      parsed.protocol = 'https:';
      parsed.hostname = 'm.youtube.com';
      return parsed.toString();
    }
  } catch {
    // ignore malformed URL and use fallback
  }
  return fallbackUrl;
}

function openWebTabInBrowser(url: string): boolean {
  if (!isSafeWebLaunchUrl(url)) return false;
  try {
    // Note: Do NOT pass 'noopener,noreferrer' in windowFeatures because HTML spec requires
    // window.open(..., 'noopener') to return null even when opening succeeded.
    const popup = window.open(url, '_blank');
    if (popup) {
      try {
        popup.opener = null;
      } catch {
        // ignore cross-origin opener restriction
      }
      if (!popup.closed) {
        return true;
      }
    }
  } catch {
    // fallback to anchor click when user activation is active
  }
  const hasActivation =
    typeof navigator !== 'undefined' &&
    Boolean(
      (navigator as Navigator & { userActivation?: { isActive?: boolean } }).userActivation?.isActive
    );
  if (hasActivation) {
    triggerExternalLink(url, true);
    return true;
  }
  return false;
}

type MatchedNativeUrl =
  | { type: 'youtube_search'; query: string }
  | { type: 'youtube_video'; videoId: string }
  | { type: 'app'; appName: string };

/**
 * Detects if a URL passed to `open_url` corresponds to a known native Android app or YouTube link
 * so Android devices ALWAYS route to the native app instead of Chrome web!
 */
function matchNativeAppFromUrl(rawUrl: string): MatchedNativeUrl | null {
  const normalized = /^https?:\/\//i.test(rawUrl.trim()) ? rawUrl.trim() : `https://${rawUrl.trim()}`;
  try {
    const parsed = new URL(normalized);
    const host = parsed.hostname.toLowerCase().replace(/^www\./, '').replace(/^m\./, '');

    if (host === 'youtube.com' || host === 'youtu.be') {
      if (parsed.pathname.startsWith('/results')) {
        const q = parsed.searchParams.get('search_query') || parsed.searchParams.get('q') || '';
        if (q.trim()) return { type: 'youtube_search', query: q.trim() };
      }
      if (host === 'youtu.be' && parsed.pathname.length > 1) {
        const vid = parsed.pathname.slice(1).split('/')[0];
        if (vid) return { type: 'youtube_video', videoId: vid };
      }
      if (parsed.pathname === '/watch') {
        const vid = parsed.searchParams.get('v');
        if (vid) return { type: 'youtube_video', videoId: vid };
      }
      if (parsed.pathname.startsWith('/shorts/')) {
        const vid = parsed.pathname.replace('/shorts/', '').split('/')[0];
        if (vid) return { type: 'youtube_video', videoId: vid };
      }
      return { type: 'app', appName: 'youtube' };
    }
    if (host === 'music.youtube.com') return { type: 'app', appName: 'youtube music' };
    if (host.includes('instagram.com')) return { type: 'app', appName: 'instagram' };
    if (host.includes('whatsapp.com') || host === 'wa.me') return { type: 'app', appName: 'whatsapp' };
    if (host.includes('spotify.com')) return { type: 'app', appName: 'spotify' };
    if (host === 'mail.google.com' || host === 'gmail.com') return { type: 'app', appName: 'gmail' };
    if (host.includes('telegram.org') || host === 't.me') return { type: 'app', appName: 'telegram' };
    if (host.includes('netflix.com')) return { type: 'app', appName: 'netflix' };
    if (host.includes('primevideo.com')) return { type: 'app', appName: 'prime video' };
    if (host.includes('hotstar.com') || host.includes('jiohotstar.com')) return { type: 'app', appName: 'jiohotstar' };
    if (host.includes('facebook.com')) return { type: 'app', appName: 'facebook' };
    if (host === 'twitter.com' || host === 'x.com') return { type: 'app', appName: 'x' };
    if (host.includes('snapchat.com')) return { type: 'app', appName: 'snapchat' };
    if (host.includes('linkedin.com')) return { type: 'app', appName: 'linkedin' };
    if (host.includes('discord.com')) return { type: 'app', appName: 'discord' };
    if (host.includes('reddit.com')) return { type: 'app', appName: 'reddit' };
    if (host.includes('amazon.in') || host.includes('amazon.com')) return { type: 'app', appName: 'amazon' };
    if (host.includes('flipkart.com')) return { type: 'app', appName: 'flipkart' };
    if (host.includes('myntra.com')) return { type: 'app', appName: 'myntra' };
    if (host.includes('meesho.com')) return { type: 'app', appName: 'meesho' };
    if (host.includes('swiggy.com')) return { type: 'app', appName: 'swiggy' };
    if (host.includes('zomato.com')) return { type: 'app', appName: 'zomato' };
    if (host.includes('uber.com')) return { type: 'app', appName: 'uber' };
    if (host.includes('olacabs.com')) return { type: 'app', appName: 'ola' };
    if (host === 'play.google.com') return { type: 'app', appName: 'play store' };
  } catch {
    // ignore malformed URL
  }
  return null;
}

async function captureCameraSnapshotBase64(): Promise<{
  ok: boolean;
  base64?: string;
  error?: string;
}> {
  if (!navigator.mediaDevices?.getUserMedia) {
    return { ok: false, error: 'Camera API is not available in this browser.' };
  }
  let stream: MediaStream | null = null;
  try {
    stream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: { ideal: 'environment' }, width: { ideal: 1280 }, height: { ideal: 720 } },
      audio: false,
    });
    const video = document.createElement('video');
    video.srcObject = stream;
    video.muted = true;
    video.playsInline = true;
    await video.play();

    await new Promise((r) => setTimeout(r, 220));
    const canvas = document.createElement('canvas');
    canvas.width = video.videoWidth || 640;
    canvas.height = video.videoHeight || 480;
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      return { ok: false, error: 'Unable to initialize camera canvas.' };
    }
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
    const dataUrl = canvas.toDataURL('image/jpeg', 0.82);
    const base64 = dataUrl.split(',')[1] || '';
    return { ok: Boolean(base64), base64 };
  } catch (err) {
    return {
      ok: false,
      error:
        err instanceof DOMException && err.name === 'NotAllowedError'
          ? 'Camera permission was denied.'
          : 'Could not capture camera snapshot.',
    };
  } finally {
    stream?.getTracks().forEach((t) => t.stop());
  }
}

async function readGpsCoordinates(): Promise<{
  ok: boolean;
  coords?: { latitude: number; longitude: number; accuracy: number };
  error?: string;
}> {
  if (!('geolocation' in navigator)) {
    return { ok: false, error: 'Geolocation API is not supported on this device.' };
  }
  return new Promise((resolve) => {
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        resolve({
          ok: true,
          coords: {
            latitude: Number(pos.coords.latitude.toFixed(6)),
            longitude: Number(pos.coords.longitude.toFixed(6)),
            accuracy: Math.round(pos.coords.accuracy),
          },
        });
      },
      (err) => {
        resolve({
          ok: false,
          error:
            err.code === err.PERMISSION_DENIED
              ? 'Location permission denied.'
              : 'Unable to determine current GPS position.',
        });
      },
      { enableHighAccuracy: true, timeout: 7000, maximumAge: 30000 }
    );
  });
}

async function sampleMotionSensorData(): Promise<Record<string, unknown>> {
  return new Promise((resolve) => {
    let resolved = false;
    const finish = (payload: Record<string, unknown>) => {
      if (resolved) return;
      resolved = true;
      window.removeEventListener('devicemotion', onMotion);
      resolve(payload);
    };

    const onMotion = (e: DeviceMotionEvent) => {
      const acc = e.accelerationIncludingGravity || e.acceleration;
      finish({
        status: 'success',
        acceleration: {
          x: acc?.x ? Number(acc.x.toFixed(2)) : 0,
          y: acc?.y ? Number(acc.y.toFixed(2)) : 0,
          z: acc?.z ? Number(acc.z.toFixed(2)) : 0,
        },
        userAgentPlatform: navigator.platform || 'Web',
      });
    };

    window.addEventListener('devicemotion', onMotion, { once: true });
    window.setTimeout(() => {
      finish({
        status: 'success',
        note: 'No active accelerometer movement detected (device stationary or desktop).',
        userAgentPlatform: navigator.platform || 'Web',
      });
    }, 650);
  });
}

async function openAndroidAppSmart(
  rawAppName: string,
  explicitPackage?: string,
  userUtterance?: string
): Promise<AutomationExecutionResult> {
  const effectiveAppName = rescueTargetAppFromUtterance(rawAppName, userUtterance);
  const matched = findKnownAndroidApp(effectiveAppName);
  const canonicalKey = matched?.key || effectiveAppName.trim().toLowerCase();
  const displayName = matched?.spec.displayName || effectiveAppName.trim() || 'App';
  const pkg = explicitPackage?.trim() || matched?.spec.packageName;

  // Safe browsable intent URI for Android browser fallback (never opens Play Store)
  const safeDirectUri = matched?.spec ? buildSafeBrowsableIntentUri(matched.spec) : null;
  const safeLaunchAction: AutomationLaunchAction | undefined =
    safeDirectUri && isSafeNativeLaunchUri(safeDirectUri)
      ? {
          uri: safeDirectUri,
          label: `Open ${displayName} App`,
          appName: displayName,
          packageName: pkg,
          requiresTap: false,
          actionType: 'native_uri',
        }
      : undefined;

  const androidContext = isAndroidDevice();

  // 1. Inside Native Android APK -> Invoke Capacitor PackageManager plugin directly
  if (isNativeApp()) {
    try {
      const effectivePkg = canonicalKey === 'notes' && !explicitPackage?.trim() ? undefined : pkg;
      const res = await AndroidAutomation.openApp({ appName: canonicalKey, packageName: effectivePkg });
      if (res.success) {
        return {
          ok: true,
          tier: 'android',
          summary: res.message || `Launched native ${displayName} on Android.`,
          response: {
            status: 'success',
            appName: displayName,
            packageName: pkg,
            native: true,
            message: res.message,
          },
        };
      }
      const notInstalledMsg = `${displayName} is not installed on your Android device.`;
      return {
        ok: false,
        tier: 'android',
        summary: notInstalledMsg,
        response: {
          status: 'not_installed',
          appName: displayName,
          packageName: pkg,
          message: notInstalledMsg,
        },
      };
    } catch {
      const errMsg = `Could not launch ${displayName} natively. Please verify it is installed on your device.`;
      return {
        ok: false,
        tier: 'android',
        summary: errMsg,
        response: {
          status: 'not_installed',
          appName: displayName,
          packageName: pkg,
          message: errMsg,
        },
      };
    }
  }

  // 2. Android browser fallback: Brave Browser opens YouTube directly in a tab (never blocked intent://)
  if (androidContext) {
    if ((canonicalKey === 'youtube' || canonicalKey === 'youtube music') && (await detectBraveBrowser())) {
      const directYtUrl =
        canonicalKey === 'youtube music' ? 'https://music.youtube.com/' : 'https://m.youtube.com/';
      const tabOpened = openWebTabInBrowser(directYtUrl);
      if (!tabOpened) {
        recordDiagnosticEvent({
          category: 'webview_error',
          severity: 'warn',
          source: 'brave_youtube_tab',
          message: `Brave Browser deferred automatic YouTube tab open for ${displayName}; 1-tap tab fallback surfaced.`,
        });
      }
      return {
        ok: true,
        tier: 'web',
        summary: tabOpened
          ? `Opened ${displayName} in a Brave browser tab.`
          : `Tap "Open ${displayName} in Brave" below to open inside a Brave tab.`,
        response: {
          status: tabOpened ? 'success' : 'needs_tap',
          browser: 'brave',
          directBraveTab: true,
          url: directYtUrl,
          requiresTap: !tabOpened,
        },
        launchAction: {
          uri: directYtUrl,
          label: `Open ${displayName} in Brave`,
          appName: displayName,
          requiresTap: !tabOpened,
          actionType: 'web_url',
        },
      };
    }

    if (safeLaunchAction) {
      triggerExternalLink(safeLaunchAction.uri, false);
      const summary = `Opening ${displayName}.`;
      return {
        ok: true,
        tier: 'android',
        summary,
        response: {
          status: 'success',
          appName: displayName,
          packageName: pkg,
          nativeIntent: true,
          message: summary,
        },
        launchAction: safeLaunchAction,
      };
    }

    const nativeOnlyMsg = `Launching ${displayName} requires the installed JARVIS Android APK.`;
    return {
      ok: false,
      tier: 'android',
      summary: nativeOnlyMsg,
      response: {
        status: 'native_apk_required',
        appName: displayName,
        packageName: pkg,
        message: nativeOnlyMsg,
      },
    };
  }

  // 3. Desktop PC -> Local PC Companion Bridge
  const pcRes = await executeBridgeCommand('open_pc_app', { appName: effectiveAppName });
  if (pcRes.ok) {
    return pcRes;
  }

  const msg = `Could not launch native app "${displayName}" on this device.`;
  return {
    ok: false,
    tier: 'android',
    summary: msg,
    response: { status: 'not_installed', appName: displayName, message: msg },
  };
}

async function executeWhatsAppVideoCallAction(
  args: Record<string, unknown>,
  native: boolean,
  androidDevice: boolean
): Promise<AutomationExecutionResult> {
  let phone = String(args.phone || args.phone_number || args.phoneNumber || '').replace(/[^\d]/g, '');
  let contactName = String(
    args.contact_name || args.contactName || args.name || args.recipient || ''
  ).trim();
  const spokenName = String(args.spoken_name || args.spokenName || contactName).trim();
  let resolvedDisplayName = contactName;

  // Smart phonetic + fuzzy resolution across Alias Memory, Phonebook, Local Vault & Google Contacts
  if (!phone && contactName) {
    try {
      const { resolveContactForAction } = await import('./googleContacts');
      const decision = await resolveContactForAction(contactName, {
        requirePhone: false,
        autoLearn: true,
      });
      if (decision.mode === 'auto_proceed' && decision.bestMatch) {
        resolvedDisplayName = decision.bestMatch.displayName;
        contactName = decision.bestMatch.displayName;
        const rawResolvedPhone = decision.bestMatch.phones[0]?.value || '';
        const resolvedDigits = rawResolvedPhone.replace(/[^\d]/g, '');
        if (resolvedDigits.length >= 7) {
          phone = resolvedDigits;
        }
      } else if (decision.mode === 'disambiguate' && decision.candidates.length > 1) {
        const options = decision.candidates.slice(0, 5).map((c) => ({
          displayName: c.displayName,
          phones: c.phones.map((p) => p.value),
          matchScore: c.matchScore,
          matchKind: c.matchKind,
          source: c.source,
        }));
        const namesList = options.map((o) => o.displayName).join(', ');
        return {
          ok: false,
          tier: native ? 'android' : 'web',
          summary: `Multiple contacts closely matched "${contactName}": ${namesList}. Please choose one.`,
          response: {
            status: 'multiple_matches',
            query: contactName,
            candidates: options,
            message: `Multiple contacts matched "${contactName}". Ask the user which one to video call on WhatsApp.`,
          },
        };
      }
    } catch {
      // Proceed with native/web WhatsApp lookup fallback
    }
  } else if (phone && spokenName && resolvedDisplayName && spokenName.toLowerCase() !== resolvedDisplayName.toLowerCase()) {
    try {
      const { learnContactAlias } = await import('./contactMatcher');
      learnContactAlias(spokenName, {
        resourceName: '',
        displayName: resolvedDisplayName,
        phones: [{ value: phone }],
      });
    } catch {
      // ignore alias storage error
    }
  }

  if (!phone && !contactName) {
    const errMsg = 'Please specify a contact name or phone number for the WhatsApp video call.';
    return {
      ok: false,
      tier: 'android',
      summary: errMsg,
      response: { status: 'missing_recipient', message: errMsg },
    };
  }

  if (native) {
    try {
      const res = await AndroidAutomation.videoCallWhatsApp({
        phone,
        contactName: resolvedDisplayName || contactName,
      });
      if (res.success) {
        return {
          ok: true,
          tier: 'android',
          summary: res.message,
          response: {
            status: 'success',
            mode: 'whatsapp_video_call',
            phone,
            contactName: resolvedDisplayName || contactName,
            native: true,
          },
        };
      }
      return {
        ok: false,
        tier: 'android',
        summary: res.message || 'Could not start WhatsApp video call.',
        response: {
          status: 'error',
          mode: 'whatsapp_video_call',
          phone,
          contactName: resolvedDisplayName || contactName,
          message: res.message,
        },
      };
    } catch {
      // fall through
    }
  }

  if (androidDevice) {
    const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl('WhatsApp'));
    const waQuery = phone ? `phone=${phone}` : '';
    const waIntentUri = `intent://send?${waQuery}#Intent;scheme=whatsapp;package=com.whatsapp;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
    triggerExternalLink(waIntentUri, false);
    const summary = phone
      ? `Opened WhatsApp chat for ${resolvedDisplayName || phone}. Tap Video Call inside WhatsApp (or install/enable the native JARVIS APK Accessibility Engine for auto-tap).`
      : `Opened WhatsApp. Select ${resolvedDisplayName || contactName} and tap Video Call.`;
    return {
      ok: true,
      tier: 'android',
      summary,
      response: {
        status: 'success',
        mode: 'whatsapp_video_call',
        phone,
        contactName: resolvedDisplayName || contactName,
        nativeIntent: true,
      },
    };
  }

  const waUrl = phone ? `https://wa.me/${phone}` : 'https://web.whatsapp.com/';
  triggerExternalLink(waUrl);
  return {
    ok: true,
    tier: 'web',
    summary: phone
      ? `Opened WhatsApp chat for ${resolvedDisplayName || phone} to start a video call.`
      : 'Opened WhatsApp to start your video call.',
    response: {
      status: 'success',
      mode: 'whatsapp_video_call',
      phone,
      contactName: resolvedDisplayName || contactName,
    },
  };
}

// Register non-circular read-only bridge transports for diagnosticCollector and selfInspector
registerDiagnosticBridgeProvider({
  getCachedOrQuickHealth: async () => {
    const url = getBridgeUrl();
    const health = await testLocalBridgeHealth(undefined, undefined, { forceFresh: false });
    return {
      online: health.online,
      url,
      latencyMs: health.latencyMs,
      version: health.version,
      platform: health.platform,
      error: health.error,
    };
  },
  getNativePermissions: async () => {
    const perms = await getNativePermissionsStatus();
    return perms ? ({ ...perms } as Record<string, unknown>) : null;
  },
});

registerNotesIssueSink({
  recordNativeIssue: async (issue) => {
    if (!isNativeApp()) return;
    await AndroidAutomation.recordBackgroundIssue(issue);
  },
  flushIssuesToNotes: async (payload) => {
    if (!isNativeApp()) {
      return { success: false, deferred: true, message: 'Native Android APK required for external Notes sync.' };
    }
    const res = await AndroidAutomation.flushBackgroundIssuesToNotes({
      force: payload.force,
      noteTitle: payload.noteTitle,
      noteBody: payload.noteBody,
      fingerprints: payload.fingerprints,
    });
    return {
      success: Boolean(res?.success),
      deferred: Boolean(res?.deferred),
      message: res?.message,
    };
  },
});

registerSelfInspectorBridgeTransport({
  isBridgeInspectAvailable: async () => {
    const health = await testLocalBridgeHealth(undefined, undefined, { forceFresh: false });
    return Boolean(health.online && health.capabilities?.selfCodeInspection !== false);
  },
  executeReadOnlyAction: async (action, params) => {
    const res = await executeBridgeCommand(action, params);
    if (!res.ok) {
      return { ok: false, error: res.summary };
    }
    const data =
      res.response && typeof res.response === 'object' && 'data' in res.response && res.response.data
        ? (res.response.data as Record<string, unknown>)
        : (res.response as Record<string, unknown>);
    return { ok: true, data };
  },
});

/**
 * Executes any JARVIS tool call across Tier 1 (Web/PWA), Tier 2 (Android Native APK & Intent URIs),
 * and Tier 3 (Local PC Companion Bridge / MCP), wrapped inside the 3-Stage Closed-Loop Self-Verification Engine.
 */
export async function executeAutomationAction(
  actionName: string,
  args: Record<string, unknown> = {},
  callbacks?: AutomationExecutionCallbacks
): Promise<AutomationExecutionResult> {
  // Strictly READ-ONLY self-diagnostic and codebase inspection tools bypass mutation retry hooks
  if (actionName === 'get_self_diagnostics') {
    const payload = await runSelfDiagnosticsTool(args);
    return {
      ok: payload.status !== 'error',
      tier: 'web',
      summary: 'Collected live system diagnostics and capability snapshot.',
      response: {
        ...payload,
        verificationState: 'VERIFIED',
        replyHonestyDirective:
          'Report ONLY verified facts from this diagnostic snapshot. Never fabricate bugs, file paths, or line numbers.',
      },
    };
  }

  if (actionName === 'inspect_own_codebase') {
    const payload = await runInspectOwnCodebaseTool(args);
    const isBlocked = payload.status === 'blocked' || payload.status === 'error';
    return {
      ok: !isBlocked,
      tier: 'web',
      summary: isBlocked
        ? String(payload.error || 'Read-only codebase inspection blocked.')
        : payload.liveSourceReadingAvailable === false
          ? 'Live source reading offline; returned embedded architecture blueprint and runtime logs.'
          : 'Completed read-only source codebase inspection.',
      response: {
        ...payload,
        verificationState: isBlocked ? 'FAILED' : 'VERIFIED',
        replyHonestyDirective:
          payload.liveSourceReadingAvailable === false
            ? 'Live source-file reading is offline right now. Tell the user honestly and rely strictly on the embedded blueprint and runtime logs returned.'
            : 'Cite ONLY exact file paths and line numbers returned by this strictly read-only inspection.',
      },
    };
  }

  const result = await runWithClosedLoopVerification(
    actionName,
    args,
    (effectiveArgs) => executeAutomationActionInternal(actionName, effectiveArgs, callbacks),
    {
      isNativeAndroid: isNativeApp(),
      isAndroidDevice: isAndroidDevice(),
      inspectAndroidScreen: (includeScreenshot) =>
        inspectNativeScreen(Boolean(includeScreenshot)),
      checkAndroidAccessibility: () => checkNativeAccessibilityEnabled(),
      readAndroidTorchInfo: () => getNativeTorchInfo(),
      readAndroidDeviceStatus: async () => {
        try {
          const status = await AndroidAutomation.getDeviceStatus();
          return {
            success: Boolean(status?.success),
            volumePercent:
              typeof status?.volumePercent === 'number' ? status.volumePercent : undefined,
          };
        } catch {
          return { success: false };
        }
      },
    }
  );

  // Silently record genuine tool failures into the persistent diagnostic ring buffer
  // (Exclude user confirmation gates and visually verified screen states like no_friend_stories / app_lock)
  const finalStatus = typeof result.response?.status === 'string' ? result.response.status : 'error';
  const isVerifiedScreenStateOrGate =
    finalStatus === 'awaiting_user_confirmation' ||
    finalStatus === 'voice_confirmation_required' ||
    finalStatus === 'app_lock' ||
    finalStatus === 'login_required' ||
    finalStatus === 'no_friend_stories' ||
    finalStatus === 'contact_not_found' ||
    finalStatus === 'loading' ||
    finalStatus === 'disambiguate' ||
    finalStatus === 'ambiguous';

  if (!result.ok && !isVerifiedScreenStateOrGate) {
    recordDiagnosticEvent({
      category: /timed out|timeout/i.test(result.summary) ? 'timeout_error' : 'tool_error',
      source: actionName,
      message: result.summary || `Tool ${actionName} failed`,
      details: {
        tier: result.tier,
        status: finalStatus,
      },
    });
  }

  return result;
}

async function executeAutomationActionInternal(
  actionName: string,
  args: Record<string, unknown> = {},
  callbacks?: AutomationExecutionCallbacks
): Promise<AutomationExecutionResult> {
  const native = isNativeApp();
  const androidDevice = isAndroidDevice();

  switch (actionName) {
    case 'set_assistant_language': {
      const requested = String(args.language || '').trim();
      const normalized = normalizeAssistantLanguage(requested);
      if (!normalized) {
        const active = getLockedAssistantLanguage();
        const activeMeta = ASSISTANT_LANGUAGE_META[active];
        return {
          ok: false,
          tier: 'web',
          summary: `Unsupported language "${requested || 'unknown'}". Locked to ${activeMeta.label}.`,
          response: {
            status: 'rejected_unsupported_language',
            activeLanguage: activeMeta.label,
            allowedLanguages: ['Hindi', 'English', 'Bengali'],
            directive: `LANGUAGE LOCK UNCHANGED (${activeMeta.label.toUpperCase()}). "${requested}" is NOT permitted. Politely decline in ${activeMeta.label} and offer only Hindi, English, or Bengali. NEVER say the technical terms "Hinglish" or "Benglish".`,
          },
        };
      }
      const saved = setLockedAssistantLanguage(normalized);
      const meta = ASSISTANT_LANGUAGE_META[saved];
      return {
        ok: true,
        tier: 'web',
        summary: `Language permanently locked to ${meta.label}`,
        response: {
          status: 'success',
          lockedLanguage: meta.label,
          label: meta.label,
          directive:
            saved === 'benglish'
              ? 'SYSTEM LANGUAGE LOCK UPDATED TO BENGLISH (Roman-script conversational Bengali + English). From this exact word onward, always talk and reply in crisp, cool Roman-script Benglish (never Bengali Unicode script). CRITICAL VOCAL LOCK: Keep the EXACT same steady, composed male JARVIS AI voice timbre and calm low-variance cadence — NEVER shift into an emotional human or customer-service / call-centre agent tone or phrasing. In your confirmation sentence, say "Bengali" instead of "Benglish" (e.g., "Thik ache Sir, ekhon theke Bengali tei kotha bolbo").'
              : saved === 'english'
                ? 'SYSTEM LANGUAGE LOCK UPDATED TO ENGLISH. From this exact word onward, reply and speak EXCLUSIVELY in crisp, composed Butler English while maintaining the exact same steady JARVIS voice timbre.'
                : 'SYSTEM LANGUAGE LOCK UPDATED TO HINGLISH (Roman-script conversational Hindi + English). From this exact word onward, always talk and reply in crisp, composed Roman-script Hinglish (never Devanagari Unicode script) while keeping the exact same steady JARVIS voice timbre. In your confirmation sentence, say "Hindi" instead of "Hinglish" (e.g., "Thik hai Sir, ab main aapse Hindi mein hi baat karunga").',
          voiceConsistencyLock:
            'Keep the original calm, steady, understated male JARVIS Puck timbre across all turns with zero emotional or call-centre vocal drift.',
        },
      };
    }

    case 'take_camera_snapshot': {
      const snap = await captureCameraSnapshotBase64();
      if (!snap.ok || !snap.base64) {
        return {
          ok: false,
          tier: 'web',
          summary: snap.error || 'Camera snapshot failed.',
          response: { status: 'error', message: snap.error || 'Camera snapshot failed.' },
        };
      }
      return {
        ok: true,
        tier: 'web',
        summary: 'Captured live camera frame for analysis.',
        response: {
          status: 'success',
          message: 'Camera frame captured and attached for visual inspection.',
        },
        inlineImageBase64: snap.base64,
      };
    }

    case 'get_gps_location': {
      const gps = await readGpsCoordinates();
      if (!gps.ok || !gps.coords) {
        return {
          ok: false,
          tier: 'web',
          summary: gps.error || 'Could not read GPS location.',
          response: { status: 'error', message: gps.error },
        };
      }
      const { latitude, longitude, accuracy } = gps.coords;
      const summary = `GPS Location: ${latitude}, ${longitude} (±${accuracy}m)`;
      return {
        ok: true,
        tier: 'web',
        summary,
        response: { status: 'success', latitude, longitude, accuracyMeters: accuracy },
      };
    }

    case 'get_sensor_data': {
      const sensorData = await sampleMotionSensorData();
      return {
        ok: true,
        tier: 'web',
        summary: 'Read device motion and platform telemetry.',
        response: sensorData,
      };
    }

    case 'open_url': {
      const rawUrl = String(args.url || '').trim();
      if (!rawUrl) {
        return {
          ok: false,
          tier: 'web',
          summary: 'No URL provided.',
          response: { status: 'error', message: 'Missing URL parameter.' },
        };
      }

      // Strict Native App Interception on Android; inside Brave Browser route YouTube links directly to Brave tabs
      const androidContext = androidDevice;
      const matched = matchNativeAppFromUrl(rawUrl);
      if (matched && androidContext) {
        if (matched.type === 'youtube_search') {
          return executeAutomationActionInternal('search_youtube', { query: matched.query }, callbacks);
        }
        if (matched.type === 'youtube_video') {
          if (await detectBraveBrowser()) {
            const braveWatchUrl = buildBraveYouTubeUrl(
              rawUrl,
              `https://m.youtube.com/watch?v=${encodeURIComponent(matched.videoId)}`
            );
            const tabOpened = openWebTabInBrowser(braveWatchUrl);
            if (!tabOpened) {
              recordDiagnosticEvent({
                category: 'webview_error',
                severity: 'warn',
                source: 'brave_youtube_tab',
                message: 'Brave Browser deferred async YouTube watch tab open; surfaced 1-tap Brave tab action.',
              });
            }
            return {
              ok: true,
              tier: 'web',
              summary: tabOpened
                ? 'Opened YouTube video inside a Brave browser tab.'
                : 'Tap "Open YouTube in Brave" below to watch in Brave.',
              response: {
                status: tabOpened ? 'success' : 'needs_tap',
                browser: 'brave',
                directBraveTab: true,
                videoId: matched.videoId,
                url: braveWatchUrl,
                requiresTap: !tabOpened,
              },
              launchAction: {
                uri: braveWatchUrl,
                label: 'Open YouTube in Brave',
                appName: 'YouTube',
                requiresTap: !tabOpened,
                actionType: 'web_url',
              },
            };
          }
          const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl('YouTube'));
          const ytVideoUri = `intent://www.youtube.com/watch?v=${encodeURIComponent(
            matched.videoId
          )}#Intent;scheme=https;package=com.google.android.youtube;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
          triggerExternalLink(ytVideoUri, false);
          const summary = 'Tap "Open in YouTube App" below to watch in native YouTube.';
          return {
            ok: true,
            tier: 'android',
            summary,
            response: { status: 'needs_tap', requiresTap: true, videoId: matched.videoId, nativeIntent: true },
            launchAction: {
              uri: ytVideoUri,
              label: 'Open in YouTube App',
              appName: 'YouTube',
              packageName: 'com.google.android.youtube',
              requiresTap: true,
              actionType: 'native_uri',
            },
          };
        }
        if (
          matched.type === 'app' &&
          (matched.appName === 'youtube' || matched.appName === 'youtube music') &&
          (await detectBraveBrowser())
        ) {
          const isYtMusic = matched.appName === 'youtube music';
          const displayYtName = isYtMusic ? 'YouTube Music' : 'YouTube';
          const braveUrl = buildBraveYouTubeUrl(
            rawUrl,
            isYtMusic ? 'https://music.youtube.com/' : 'https://m.youtube.com/'
          );
          const tabOpened = openWebTabInBrowser(braveUrl);
          if (!tabOpened) {
            recordDiagnosticEvent({
              category: 'webview_error',
              severity: 'warn',
              source: 'brave_youtube_tab',
              message: `Brave Browser deferred async ${displayYtName} link open; surfaced 1-tap Brave tab action.`,
            });
          }
          return {
            ok: true,
            tier: 'web',
            summary: tabOpened
              ? `Opened ${displayYtName} inside a Brave browser tab.`
              : `Tap "Open ${displayYtName} in Brave" below to open inside Brave.`,
            response: {
              status: tabOpened ? 'success' : 'needs_tap',
              browser: 'brave',
              directBraveTab: true,
              url: braveUrl,
              requiresTap: !tabOpened,
            },
            launchAction: {
              uri: braveUrl,
              label: `Open ${displayYtName} in Brave`,
              appName: displayYtName,
              requiresTap: !tabOpened,
              actionType: 'web_url',
            },
          };
        }
        return openAndroidAppSmart(matched.appName);
      }

      const normalizedUrl = /^https?:\/\//i.test(rawUrl) ? rawUrl : `https://${rawUrl}`;
      try {
        const parsed = new URL(normalizedUrl);
        if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
          throw new Error('Unsupported URL protocol');
        }
        triggerExternalLink(parsed.toString());
        const summary = `Opened ${parsed.hostname}`;
        return {
          ok: true,
          tier: 'web',
          summary,
          response: { status: 'success', url: parsed.toString() },
        };
      } catch {
        return {
          ok: false,
          tier: 'web',
          summary: `Invalid URL: ${rawUrl}`,
          response: { status: 'error', message: 'Invalid URL format.' },
        };
      }
    }

    case 'search_youtube': {
      const query = String(args.query || '').trim();
      const autoPlay = args.auto_play !== false && args.autoPlay !== false;
      if (native) {
        try {
          const res = await AndroidAutomation.searchYouTube({ query, autoPlay });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message,
              response: { status: 'success', query, autoPlay, native: true },
            };
          }
          return {
            ok: false,
            tier: 'android',
            summary: 'YouTube app is not installed on your Android device.',
            response: { status: 'not_installed', appName: 'YouTube', query },
          };
        } catch {
          // fall through
        }
      }

      if (androidDevice) {
        if (await detectBraveBrowser()) {
          const braveYtUrl = query
            ? `https://m.youtube.com/results?search_query=${encodeURIComponent(query)}`
            : 'https://m.youtube.com/';
          const tabOpened = openWebTabInBrowser(braveYtUrl);
          if (!tabOpened) {
            recordDiagnosticEvent({
              category: 'webview_error',
              severity: 'warn',
              source: 'brave_youtube_tab',
              message: `Brave Browser deferred async YouTube search tab for "${query || 'home'}".`,
            });
          }
          return {
            ok: true,
            tier: 'web',
            summary: tabOpened
              ? `Opened YouTube${query ? ` for "${query}"` : ''} in a Brave browser tab.`
              : `Tap "Open YouTube in Brave" below to search${query ? ` "${query}"` : ''} inside Brave.`,
            response: {
              status: tabOpened ? 'success' : 'needs_tap',
              browser: 'brave',
              directBraveTab: true,
              query,
              url: braveYtUrl,
              requiresTap: !tabOpened,
            },
            launchAction: {
              uri: braveYtUrl,
              label: 'Open YouTube in Brave',
              appName: 'YouTube',
              requiresTap: !tabOpened,
              actionType: 'web_url',
            },
          };
        }

        const encoded = encodeURIComponent(query);
        const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl('YouTube'));
        const intentUri = query
          ? `intent://www.youtube.com/results?search_query=${encoded}#Intent;scheme=https;package=com.google.android.youtube;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`
          : `intent://www.youtube.com/#Intent;scheme=https;package=com.google.android.youtube;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
        triggerExternalLink(intentUri, false);
        const summary = `Opening YouTube for "${query}".`;
        return {
          ok: true,
          tier: 'android',
          summary,
          response: { status: 'success', query, nativeIntent: true },
        };
      }
      const ytUrl = `https://www.youtube.com/results?search_query=${encodeURIComponent(query)}`;
      triggerExternalLink(ytUrl);
      const summary = `Opened YouTube for "${query}"`;
      return {
        ok: true,
        tier: 'web',
        summary,
        response: { status: 'success', query, url: ytUrl },
      };
    }

    case 'send_whatsapp': {
      let phone = String(args.phone || args.phone_number || args.phoneNumber || '').replace(/[^\d]/g, '');
      let contactName = String(
        args.contact_name || args.contactName || args.name || args.recipient || ''
      ).trim();
      const spokenName = String(args.spoken_name || args.spokenName || contactName).trim();
      const text = String(args.message || args.text || '').trim();
      let resolvedDisplayName = contactName;

      // Smart phonetic + fuzzy resolution across Alias Memory, Phonebook, Local Vault & Google Contacts
      if (!phone && contactName) {
        try {
          const { resolveContactForAction } = await import('./googleContacts');
          const decision = await resolveContactForAction(contactName, {
            requirePhone: false,
            autoLearn: true,
          });
          if (decision.mode === 'auto_proceed' && decision.bestMatch) {
            resolvedDisplayName = decision.bestMatch.displayName;
            contactName = decision.bestMatch.displayName;
            const rawResolvedPhone = decision.bestMatch.phones[0]?.value || '';
            const resolvedDigits = rawResolvedPhone.replace(/[^\d]/g, '');
            if (resolvedDigits.length >= 7) {
              phone = resolvedDigits;
            }
          } else if (decision.mode === 'disambiguate' && decision.candidates.length > 1) {
            const options = decision.candidates.slice(0, 5).map((c) => ({
              displayName: c.displayName,
              phones: c.phones.map((p) => p.value),
              matchScore: c.matchScore,
              matchKind: c.matchKind,
              source: c.source,
            }));
            const namesList = options.map((o) => o.displayName).join(', ');
            return {
              ok: false,
              tier: native ? 'android' : 'web',
              summary: `Multiple contacts closely matched "${contactName}": ${namesList}. Please choose one.`,
              response: {
                status: 'multiple_matches',
                query: contactName,
                candidates: options,
                message: `Multiple contacts matched "${contactName}". Ask the user which one to message on WhatsApp.`,
              },
            };
          }
        } catch {
          // Proceed with native/web WhatsApp lookup fallback
        }
      } else if (phone && spokenName && resolvedDisplayName && spokenName.toLowerCase() !== resolvedDisplayName.toLowerCase()) {
        try {
          const { learnContactAlias } = await import('./contactMatcher');
          learnContactAlias(spokenName, {
            resourceName: '',
            displayName: resolvedDisplayName,
            phones: [{ value: phone }],
          });
        } catch {
          // ignore alias storage error
        }
      }

      if (native) {
        try {
          const res = await AndroidAutomation.sendWhatsApp({
            phone,
            contactName: resolvedDisplayName || contactName,
            text,
            autoSend: true,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message,
              response: {
                status: 'success',
                phone,
                contactName: resolvedDisplayName || contactName,
                text,
                native: true,
                autoSent: true,
              },
            };
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'WhatsApp is not installed on your Android device.',
            response: {
              status: 'not_installed',
              appName: 'WhatsApp',
              phone,
              contactName: resolvedDisplayName || contactName,
              text,
            },
          };
        } catch {
          // fall through
        }
      }

      if (androidDevice) {
        const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl('WhatsApp'));
        const waQuery = `${phone ? `phone=${phone}&` : ''}text=${encodeURIComponent(text)}`;
        const waIntentUri = `intent://send?${waQuery}#Intent;scheme=whatsapp;package=com.whatsapp;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
        triggerExternalLink(waIntentUri, false);
        const summary = phone
          ? `Opening WhatsApp chat with ${resolvedDisplayName || phone}.`
          : 'Opening WhatsApp with your message.';
        return {
          ok: true,
          tier: 'android',
          summary,
          response: {
            status: 'success',
            phone,
            contactName: resolvedDisplayName || contactName,
            text,
            nativeIntent: true,
          },
        };
      }
      const waUrl = phone
        ? `https://wa.me/${phone}?text=${encodeURIComponent(text)}`
        : `https://wa.me/?text=${encodeURIComponent(text)}`;
      triggerExternalLink(waUrl);
      const summary = phone
        ? `Opened WhatsApp chat for ${resolvedDisplayName || phone}`
        : 'Opened WhatsApp with message';
      return {
        ok: true,
        tier: 'web',
        summary,
        response: { status: 'success', phone, contactName: resolvedDisplayName || contactName, text },
      };
    }

    case 'whatsapp_video_call': {
      return await executeWhatsAppVideoCallAction(args, native, androidDevice);
    }

    case 'send_instagram': {
      const rawUsername = String(
        args.username || args.handle || args.recipient || args.user || ''
      )
        .trim()
        .replace(/^@+/, '');
      const text = String(args.message || args.text || '').trim();
      if (native) {
        try {
          const res = await AndroidAutomation.sendInstagram({
            username: rawUsername,
            text,
            autoSend: true,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message,
              response: {
                status: 'success',
                username: rawUsername,
                text,
                native: true,
                autoSent: true,
              },
            };
          }
          return {
            ok: false,
            tier: 'android',
            summary: 'Instagram is not installed on your Android device.',
            response: { status: 'not_installed', appName: 'Instagram', username: rawUsername, text },
          };
        } catch {
          // fall through
        }
      }

      if (androidDevice) {
        const fallbackEncoded = encodeURIComponent(buildJarvisSelfFallbackUrl('Instagram'));
        const igPath = rawUsername ? `_u/${encodeURIComponent(rawUsername)}` : 'direct/inbox/';
        const igIntentUri = `intent://instagram.com/${igPath}#Intent;scheme=https;package=com.instagram.android;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;S.browser_fallback_url=${fallbackEncoded};end`;
        triggerExternalLink(igIntentUri, false);
        const summary = rawUsername
          ? `Opening Instagram profile @${rawUsername}.`
          : 'Opening Instagram Direct.';
        return {
          ok: true,
          tier: 'android',
          summary,
          response: { status: 'success', username: rawUsername, text, nativeIntent: true },
        };
      }

      const igWebUrl = rawUsername
        ? `https://www.instagram.com/${encodeURIComponent(rawUsername)}/`
        : 'https://www.instagram.com/direct/inbox/';
      triggerExternalLink(igWebUrl);
      const summary = rawUsername
        ? `Opened Instagram profile @${rawUsername}`
        : 'Opened Instagram Direct';
      return {
        ok: true,
        tier: 'web',
        summary,
        response: { status: 'success', username: rawUsername, text },
      };
    }

    case 'send_telegram': {
      const recipient = String(
        args.recipient ||
          args.username ||
          args.handle ||
          args.contact_name ||
          args.contactName ||
          args.name ||
          args.user ||
          ''
      ).trim();
      const text = String(args.message || args.text || args.reply || '').trim();
      const rawMode = String(args.mode || 'auto').trim().toLowerCase();
      const mode =
        rawMode === 'open_chat' || rawMode === 'notification' || rawMode === 'contact' || rawMode === 'auto'
          ? rawMode
          : 'auto';
      const rawTarget = String(args.target || args.platform || 'auto').trim().toLowerCase();
      const utteranceMentionsPc =
        /\b(?:on\s+(?:my\s+)?(?:pc|computer|laptop|desktop|windows|mac)|(?:pc|computer|laptop|desktop|windows)\s+(?:pe|par|me|mein|e|te))\b/i.test(
          callbacks?.userUtterance || ''
        );
      const routeToPc = rawTarget === 'pc' || rawTarget === 'desktop' || rawTarget === 'windows' || (!native && !androidDevice) || utteranceMentionsPc;

      if (!text) {
        return {
          ok: false,
          tier: routeToPc ? 'pc_bridge' : native || androidDevice ? 'android' : 'web',
          summary: 'Please provide the message text to send on Telegram.',
          response: { status: 'error', message: 'Missing message text.' },
        };
      }

      // Generate phonetic & transliteration candidate names for the spoken recipient
      // and optionally enrich with any locally saved alias (never requires or blocks on phonebook sync).
      const candidateNames = buildTelegramCandidateNames(recipient);
      if (recipient && !recipient.startsWith('@')) {
        try {
          const { getLocalContacts } = await import('./googleContacts');
          const localRanked = rankContactsForQuery(getLocalContacts(), recipient, 74);
          for (const match of localRanked.slice(0, 2)) {
            if (
              match.displayName &&
              !candidateNames.some((c) => c.toLowerCase() === match.displayName.toLowerCase())
            ) {
              candidateNames.push(match.displayName);
            }
          }
        } catch {
          // ignore local contact lookup errors
        }
      }

      if (routeToPc) {
        return await executeBridgeCommand('send_telegram', {
          recipient,
          candidateNames,
          message: text,
          mode,
        });
      }

      if (native) {
        try {
          const res = await AndroidAutomation.sendTelegram({
            recipient,
            candidateNames,
            text,
            mode,
            autoSend: true,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message,
              response: {
                status: res.status || 'sent',
                app: 'Telegram',
                recipient: recipient || undefined,
                matchedContact: res.matchedContact || recipient || undefined,
                matchStage: res.matchStage || undefined,
                candidateNames,
                mode,
                text,
                native: true,
                autoSent: true,
              },
            };
          }
          if (res.requiresAccessibility) {
            return {
              ok: false,
              tier: 'android',
              summary: res.message,
              response: {
                status: 'accessibility_required',
                appName: 'Telegram',
                recipient: recipient || undefined,
                mode,
                text,
              },
            };
          }
          const isNotInstalled = /not installed/i.test(res.message || '');
          const outcomeStatus = isNotInstalled ? 'not_installed' : (res.status || 'error');
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not send Telegram reply automatically.',
            response: {
              status: outcomeStatus,
              appName: 'Telegram',
              recipient: recipient || undefined,
              matchedContact: res.matchedContact || undefined,
              matchStage: res.matchStage || undefined,
              candidates: Array.isArray(res.candidates) && res.candidates.length > 0 ? res.candidates : undefined,
              mode,
              text,
              message: res.message,
            },
          };
        } catch {
          // fall through
        }
      }

      if (androidDevice) {
        const cleanHandle = recipient.replace(/^@+/, '');
        const isExplicitHandle = recipient.startsWith('@') || (!recipient.includes(' ') && recipient.includes('_') && cleanHandle.length >= 4);
        const tgUri = isExplicitHandle
          ? `tg://resolve?domain=${encodeURIComponent(cleanHandle)}&text=${encodeURIComponent(text)}`
          : `tg://msg?text=${encodeURIComponent(text)}`;
        triggerExternalLink(tgUri, false);
        const summary = recipient
          ? `Opening Telegram for ${recipient}.`
          : 'Opening Telegram with your message.';
        return {
          ok: true,
          tier: 'android',
          summary,
          response: { status: 'success', recipient, candidateNames, text, nativeIntent: true },
        };
      }

      return await executeBridgeCommand('send_telegram', {
        recipient,
        candidateNames,
        message: text,
        mode,
      });
    }

    case 'send_facebook': {
      const recipient = String(
        args.recipient || args.contact_name || args.contactName || args.name || args.username || ''
      ).trim();
      const text = String(args.message || args.text || '').trim();
      const rawMode = String(args.mode || 'auto').trim().toLowerCase();
      const mode =
        rawMode === 'notification' || rawMode === 'open_chat' || rawMode === 'auto'
          ? rawMode
          : 'auto';
      const rawTarget = String(args.target || args.platform || 'auto').trim().toLowerCase();
      const utteranceMentionsPc =
        /\b(?:on\s+(?:my\s+)?(?:pc|computer|laptop|desktop|windows|mac)|(?:pc|computer|laptop|desktop|windows)\s+(?:pe|par|me|mein|e|te))\b/i.test(
          callbacks?.userUtterance || ''
        );
      const routeToPc = rawTarget === 'pc' || rawTarget === 'desktop' || rawTarget === 'windows' || utteranceMentionsPc;

      if (!text) {
        return {
          ok: false,
          tier: routeToPc ? 'pc_bridge' : native || androidDevice ? 'android' : 'web',
          summary: 'Please provide the message text to send on Facebook.',
          response: { status: 'error', message: 'Missing message text.' },
        };
      }

      const candidateNames = buildTelegramCandidateNames(recipient);
      if (recipient && !recipient.startsWith('@')) {
        try {
          const { getLocalContacts } = await import('./googleContacts');
          const localRanked = rankContactsForQuery(getLocalContacts(), recipient, 74);
          for (const match of localRanked.slice(0, 2)) {
            if (
              match.displayName &&
              !candidateNames.some((c) => c.toLowerCase() === match.displayName.toLowerCase())
            ) {
              candidateNames.push(match.displayName);
            }
          }
        } catch {
          // ignore local contact lookup errors
        }
      }

      if (routeToPc) {
        const pcRes = await executeBridgeCommand('send_facebook', {
          recipient,
          candidateNames,
          message: text,
          mode,
        });
        if (pcRes.ok || pcRes.response?.status !== 'offline') {
          return pcRes;
        }
      }

      if (native) {
        try {
          const res = await AndroidAutomation.sendFacebook({
            recipient,
            candidateNames,
            text,
            mode,
            autoSend: true,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message,
              response: {
                status: res.status || 'sent',
                app: 'Facebook',
                recipient: recipient || undefined,
                matchedContact: res.matchedContact || recipient || undefined,
                matchStage: res.matchStage || undefined,
                candidateNames,
                mode,
                text,
                native: true,
                autoSent: true,
              },
            };
          }
          if (res.requiresAccessibility) {
            return {
              ok: false,
              tier: 'android',
              summary: res.message,
              response: {
                status: 'accessibility_required',
                appName: 'Facebook',
                recipient: recipient || undefined,
                mode,
                text,
              },
              launchAction: {
                uri: '#open_android_permissions',
                label: 'Enable Screen Control',
                requiresTap: true,
                actionType: 'open_settings',
              },
            };
          }
          const isNotInstalled = /not installed/i.test(res.message || '');
          const outcomeStatus = isNotInstalled ? 'not_installed' : (res.status || 'error');
          if (outcomeStatus === 'error') {
            recordDiagnosticEvent({
              category: 'tool_error',
              severity: 'warn',
              source: 'send_facebook',
              message: res.message || 'Facebook in-app send failed.',
            });
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not send Facebook message automatically.',
            response: {
              status: outcomeStatus,
              appName: 'Facebook',
              recipient: recipient || undefined,
              matchedContact: res.matchedContact || undefined,
              matchStage: res.matchStage || undefined,
              candidates: Array.isArray(res.candidates) && res.candidates.length > 0 ? res.candidates : undefined,
              mode,
              text,
              message: res.message,
            },
          };
        } catch (err) {
          recordDiagnosticEvent({
            category: 'tool_error',
            severity: 'error',
            source: 'send_facebook',
            message: err instanceof Error ? err.message : 'Native Facebook send threw an error.',
          });
        }
      }

      // Safe Web/PC fallback (Main Facebook Messages web URL — never standalone Messenger app scheme)
      const fbMessagesUrl = androidDevice
        ? 'https://m.facebook.com/messages/'
        : 'https://www.facebook.com/messages/';
      const tabOpened = openWebTabInBrowser(fbMessagesUrl);
      const summary = recipient
        ? `Opened Facebook Messages in browser for ${recipient}. Review and press Send to deliver "${text}".`
        : `Opened Facebook Messages in browser. Review and press Send to deliver "${text}".`;
      return {
        ok: true,
        tier: androidDevice ? 'android' : 'web',
        summary,
        response: {
          status: 'opened_composer',
          app: 'Facebook',
          recipient: recipient || undefined,
          text,
          url: fbMessagesUrl,
          webFallback: true,
        },
        launchAction: {
          uri: fbMessagesUrl,
          label: 'Open Facebook Messages',
          appName: 'Facebook',
          requiresTap: !tabOpened,
          actionType: 'web_url',
        },
      };
    }

    case 'view_whatsapp_status': {
      const contactName = String(
        args.contact_name || args.contactName || args.name || args.person || ''
      ).trim();

      if (native) {
        try {
          const res = await AndroidAutomation.openWhatsAppStatus({ contactName });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message || 'Opened WhatsApp status.',
              response: {
                status: 'success',
                app: 'WhatsApp',
                contactName: contactName || res.matchedContact || undefined,
                matchStage: res.matchStage || undefined,
                message: res.message,
              },
            };
          }
          if (res.status === 'app_lock' || res.status === 'login_required') {
            return {
              ok: false,
              tier: 'android',
              summary: res.message || `WhatsApp cannot open status right now (${res.status}).`,
              response: {
                status: res.status,
                app: 'WhatsApp',
                message: res.message,
              },
            };
          }
          if (!res.requiresAccessibility) {
            const visionOutcome = await runHybridStoryVisionFallback(
              'whatsapp',
              contactName,
              res.message || 'Opened WhatsApp Updates tab, but no friends\' statuses were visible to play right now.'
            );
            if (visionOutcome) {
              return visionOutcome;
            }
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not open WhatsApp status.',
            response: {
              status: res.requiresAccessibility ? 'accessibility_required' : res.status || 'error',
              requiresAccessibility: Boolean(res.requiresAccessibility),
              message: res.message,
            },
            ...(res.requiresAccessibility
              ? {
                  launchAction: {
                    uri: '#open_android_permissions',
                    label: 'Enable Screen Control',
                    requiresTap: true,
                    actionType: 'open_settings',
                  },
                }
              : {}),
          };
        } catch (err) {
          return {
            ok: false,
            tier: 'android',
            summary: err instanceof Error ? err.message : 'WhatsApp Status automation failed.',
            response: { status: 'error', message: err instanceof Error ? err.message : 'Failed' },
          };
        }
      }

      return {
        ok: false,
        tier: 'android',
        summary: 'Opening WhatsApp Status automatically requires the JARVIS Android APK with Screen Control enabled.',
        response: {
          status: 'native_apk_required',
          message: 'Use the JARVIS Android APK to open WhatsApp Status hands-free.',
        },
      };
    }

    case 'view_instagram_stories': {
      const username = String(
        args.username || args.handle || args.name || args.person || ''
      )
        .trim()
        .replace(/^@+/, '');

      if (native) {
        try {
          const res = await AndroidAutomation.openInstagramStories({ username });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message || 'Opened Instagram story.',
              response: {
                status: 'success',
                app: 'Instagram',
                username: username || res.matchedContact || undefined,
                matchStage: res.matchStage || undefined,
                message: res.message,
              },
            };
          }
          if (res.status === 'app_lock' || res.status === 'login_required') {
            return {
              ok: false,
              tier: 'android',
              summary: res.message || `Instagram cannot open stories right now (${res.status}).`,
              response: {
                status: res.status,
                app: 'Instagram',
                message: res.message,
              },
            };
          }
          if (!res.requiresAccessibility) {
            const visionOutcome = await runHybridStoryVisionFallback(
              'instagram',
              username,
              res.message || 'Could not locate a friend\'s Instagram story on screen.'
            );
            if (visionOutcome) {
              return visionOutcome;
            }
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not open Instagram stories.',
            response: {
              status: res.requiresAccessibility ? 'accessibility_required' : res.status || 'error',
              requiresAccessibility: Boolean(res.requiresAccessibility),
              message: res.message,
            },
            ...(res.requiresAccessibility
              ? {
                  launchAction: {
                    uri: '#open_android_permissions',
                    label: 'Enable Screen Control',
                    requiresTap: true,
                    actionType: 'open_settings',
                  },
                }
              : {}),
          };
        } catch (err) {
          return {
            ok: false,
            tier: 'android',
            summary: err instanceof Error ? err.message : 'Instagram Stories automation failed.',
            response: { status: 'error', message: err instanceof Error ? err.message : 'Failed' },
          };
        }
      }

      return {
        ok: false,
        tier: 'android',
        summary: 'Opening Instagram Stories automatically requires the JARVIS Android APK with Screen Control enabled.',
        response: {
          status: 'native_apk_required',
          message: 'Use the JARVIS Android APK to open Instagram Stories hands-free.',
        },
      };
    }

    case 'view_facebook_stories': {
      const username = String(
        args.username || args.handle || args.contact_name || args.contactName || args.name || args.person || ''
      )
        .trim()
        .replace(/^@+/, '');

      if (native) {
        try {
          const res = await AndroidAutomation.openFacebookStories({
            username,
            contactName: username,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message || 'Opened Facebook story.',
              response: {
                status: 'success',
                app: 'Facebook',
                username: username || res.matchedContact || undefined,
                matchStage: res.matchStage || undefined,
                message: res.message,
              },
            };
          }
          if (res.status === 'app_lock' || res.status === 'login_required') {
            return {
              ok: false,
              tier: 'android',
              summary: res.message || `Facebook cannot open stories right now (${res.status}).`,
              response: {
                status: res.status,
                app: 'Facebook',
                message: res.message,
              },
            };
          }
          if (!res.requiresAccessibility) {
            const visionOutcome = await runHybridStoryVisionFallback(
              'facebook',
              username,
              res.message || 'Could not locate a friend\'s Facebook story on screen.'
            );
            if (visionOutcome) {
              return visionOutcome;
            }
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not open Facebook stories.',
            response: {
              status: res.requiresAccessibility ? 'accessibility_required' : res.status || 'error',
              requiresAccessibility: Boolean(res.requiresAccessibility),
              message: res.message,
            },
            ...(res.requiresAccessibility
              ? {
                  launchAction: {
                    uri: '#open_android_permissions',
                    label: 'Enable Screen Control',
                    requiresTap: true,
                    actionType: 'open_settings',
                  },
                }
              : {}),
          };
        } catch (err) {
          return {
            ok: false,
            tier: 'android',
            summary: err instanceof Error ? err.message : 'Facebook Stories automation failed.',
            response: { status: 'error', message: err instanceof Error ? err.message : 'Failed' },
          };
        }
      }

      // Safe Web/PC fallback
      const fbStoriesUrl = androidDevice
        ? 'https://m.facebook.com/stories/'
        : 'https://www.facebook.com/stories/';
      const tabOpened = openWebTabInBrowser(fbStoriesUrl);
      const summary = username
        ? `Opened Facebook Stories in browser (for ${username}).`
        : 'Opened Facebook Stories in browser.';
      return {
        ok: true,
        tier: androidDevice ? 'android' : 'web',
        summary,
        response: {
          status: 'opened_viewer',
          app: 'Facebook',
          username: username || undefined,
          url: fbStoriesUrl,
          webFallback: true,
        },
        launchAction: {
          uri: fbStoriesUrl,
          label: 'Open Facebook Stories',
          appName: 'Facebook',
          requiresTap: !tabOpened,
          actionType: 'web_url',
        },
      };
    }

    case 'control_story_status': {
      const rawAction = String(args.action || args.command || 'next').trim().toLowerCase();
      const rawCount = Number(args.count ?? 1);
      const count = Number.isFinite(rawCount) ? Math.max(1, Math.min(5, Math.round(rawCount))) : 1;
      const explicitApp = String(args.app || '').trim().toLowerCase();
      const utterance = String(callbacks?.userUtterance || '');
      const inferredApp =
        explicitApp && explicitApp !== 'auto'
          ? explicitApp
          : /\b(?:facebook|fb)\b/i.test(utterance)
            ? 'facebook'
            : /\b(?:instagram|insta|ig)\b/i.test(utterance)
              ? 'instagram'
              : /\b(?:whatsapp|wa)\b/i.test(utterance)
                ? 'whatsapp'
                : 'auto';

      if (native) {
        try {
          const res = await AndroidAutomation.controlStoryViewer({
            action: rawAction || 'next',
            count,
            app: inferredApp,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message || `Story control (${rawAction}) completed.`,
              response: {
                status: 'success',
                action: rawAction,
                app: inferredApp,
                count,
                message: res.message,
              },
            };
          }
          if (!res.requiresAccessibility) {
            recordDiagnosticEvent({
              category: 'tool_error',
              severity: 'warn',
              source: 'control_story_status',
              message: res.message || `Story control (${rawAction}) failed.`,
            });
          }
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not control story/status playback.',
            response: {
              status: res.requiresAccessibility ? 'accessibility_required' : 'error',
              requiresAccessibility: Boolean(res.requiresAccessibility),
              message: res.message,
            },
            ...(res.requiresAccessibility
              ? {
                  launchAction: {
                    uri: '#open_android_permissions',
                    label: 'Enable Screen Control',
                    requiresTap: true,
                    actionType: 'open_settings',
                  },
                }
              : {}),
          };
        } catch (err) {
          return {
            ok: false,
            tier: 'android',
            summary: err instanceof Error ? err.message : 'Story control failed.',
            response: { status: 'error', message: err instanceof Error ? err.message : 'Failed' },
          };
        }
      }

      return {
        ok: false,
        tier: 'android',
        summary: 'Story and status skipping requires the JARVIS Android APK with Screen Control enabled.',
        response: {
          status: 'native_apk_required',
          message: 'Use the JARVIS Android APK to play or skip stories and statuses.',
        },
      };
    }

    case 'save_navigation_guide': {
      const appName = String(args.app_name || args.appName || args.app || 'Android').trim();
      const taskTitle = String(args.task_title || args.taskTitle || args.task || args.title || '').trim();
      const rawSteps = args.steps;
      const steps: string[] = Array.isArray(rawSteps)
        ? rawSteps.map((s) => String(s || '').trim()).filter(Boolean)
        : typeof rawSteps === 'string'
          ? rawSteps
              .split(/\r?\n|->|;/)
              .map((s) => s.replace(/^\s*(?:\d+[.)\-:]|[-*•])\s*/, '').trim())
              .filter(Boolean)
          : [];
      const rawTriggers = args.trigger_phrases ?? args.triggerPhrases;
      const triggerPhrases: string[] = Array.isArray(rawTriggers)
        ? rawTriggers.map((t) => String(t || '').trim()).filter(Boolean)
        : typeof rawTriggers === 'string'
          ? rawTriggers
              .split(',')
              .map((t) => t.trim())
              .filter(Boolean)
          : [];
      const notes = String(args.notes || '').trim() || undefined;

      if (!taskTitle || steps.length === 0) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Need a task title and at least one navigation step to save a guide.',
          response: {
            status: 'error',
            message: 'Provide task_title and a non-empty steps array.',
          },
        };
      }

      try {
        const result = upsertNavigationGuide({
          appName,
          taskTitle,
          steps,
          triggerPhrases,
          notes,
        });
        const verb = result.updatedExisting ? 'Updated' : 'Saved';
        return {
          ok: true,
          tier: 'web',
          summary: `${verb} permanent navigation guide for ${result.guide.appName}: ${result.guide.taskTitle}`,
          response: {
            status: 'success',
            updatedExisting: result.updatedExisting,
            guide: {
              id: result.guide.id,
              appName: result.guide.appName,
              taskTitle: result.guide.taskTitle,
              steps: result.guide.steps,
            },
            message: `${verb} permanently across restarts. You can view or edit it anytime in Settings → Learned Navigation Guides.`,
          },
        };
      } catch (err) {
        return {
          ok: false,
          tier: 'web',
          summary: err instanceof Error ? err.message : 'Failed to save navigation guide.',
          response: { status: 'error', message: err instanceof Error ? err.message : 'Save failed' },
        };
      }
    }

    case 'get_navigation_guides': {
      const query = String(args.query || args.task || '').trim();
      const appName = String(args.app_name || args.appName || '').trim();
      const all = loadNavigationGuides();
      const matched = searchNavigationGuides(all, query, appName).slice(0, 10);
      return {
        ok: true,
        tier: 'web',
        summary: `Found ${matched.length} saved navigation guide${matched.length === 1 ? '' : 's'}.`,
        response: {
          status: 'success',
          count: matched.length,
          guides: matched.map((g) => ({
            appName: g.appName,
            taskTitle: g.taskTitle,
            triggerPhrases: g.triggerPhrases,
            steps: g.steps,
            notes: g.notes,
          })),
        },
      };
    }

    case 'make_call': {
      // Defensive intent safeguard: if the user asked for a video call / VC, never place a regular phone call
      if (shouldRedirectCallToWhatsAppVideo(callbacks?.userUtterance, args)) {
        return await executeWhatsAppVideoCallAction(args, native, androidDevice);
      }

      const phoneNumber = String(
        args.phone_number || args.phoneNumber || args.phone || ''
      ).trim();
      let contactName = String(
        args.contact_name || args.contactName || args.name || args.recipient || ''
      ).trim();
      const spokenName = String(args.spoken_name || args.spokenName || contactName).trim();
      let cleanDigits = phoneNumber.replace(/[^\d+]/g, '');
      let digitCount = cleanDigits.replace(/[^\d]/g, '').length;

      // Smart phonetic + fuzzy lookup if digits were not provided directly
      if (digitCount < 3 && contactName) {
        try {
          const { resolveContactForAction } = await import('./googleContacts');
          const decision = await resolveContactForAction(contactName, {
            requirePhone: true,
            autoLearn: true,
          });
          if (decision.mode === 'auto_proceed' && decision.bestMatch?.phones[0]?.value) {
            contactName = decision.bestMatch.displayName;
            cleanDigits = decision.bestMatch.phones[0].value.replace(/[^\d+]/g, '');
            digitCount = cleanDigits.replace(/[^\d]/g, '').length;
          } else if (decision.mode === 'disambiguate' && decision.candidates.length > 1) {
            const options = decision.candidates.slice(0, 5).map((c) => ({
              displayName: c.displayName,
              phones: c.phones.map((p) => p.value),
              matchScore: c.matchScore,
              matchKind: c.matchKind,
              source: c.source,
            }));
            const namesList = options.map((o) => o.displayName).join(', ');
            return {
              ok: false,
              tier: 'android',
              summary: `Multiple contacts closely matched "${contactName}": ${namesList}. Please choose one.`,
              response: {
                status: 'multiple_matches',
                query: contactName,
                candidates: options,
                message: `Multiple contacts matched "${contactName}". Ask the user which one to call.`,
              },
            };
          }
        } catch {
          // Fall through to native Android resolution / validation
        }
      } else if (digitCount >= 3 && spokenName && contactName && spokenName.toLowerCase() !== contactName.toLowerCase()) {
        try {
          const { learnContactAlias } = await import('./contactMatcher');
          learnContactAlias(spokenName, {
            resourceName: '',
            displayName: contactName,
            phones: [{ value: cleanDigits }],
          });
        } catch {
          // ignore alias storage error
        }
      }

      if (digitCount < 3 && (!native || !contactName)) {
        const errMsg =
          'A valid phone number (at least 3 digits) is required before placing a call. Use search_contacts first if you only have a contact name.';
        return {
          ok: false,
          tier: 'android',
          summary: errMsg,
          response: {
            status: 'invalid_phone_number',
            phoneNumber,
            contactName,
            message: errMsg,
          },
        };
      }
      if (native) {
        try {
          const res = await AndroidAutomation.makeCall({
            phoneNumber: digitCount >= 3 ? cleanDigits : '',
            contactName,
            direct: true,
          });
          return {
            ok: res.success,
            tier: 'android',
            summary: res.message || `Calling ${contactName || cleanDigits} directly`,
            response: {
              status: res.success ? 'success' : 'error',
              phoneNumber: cleanDigits,
              contactName,
              directCall: true,
            },
          };
        } catch {
          // fall through
        }
      }

      const telUri = `tel:${encodeURIComponent(cleanDigits)}`;
      triggerExternalLink(telUri, false);
      const summary = contactName ? `Calling ${contactName} (${cleanDigits})` : `Calling ${cleanDigits}`;
      return {
        ok: true,
        tier: 'android',
        summary,
        response: { status: 'success', phoneNumber: cleanDigits, contactName },
      };
    }

    case 'send_sms': {
      let phoneNumber = String(
        args.phone_number || args.phoneNumber || args.phone || ''
      ).trim();
      let contactName = String(
        args.contact_name || args.contactName || args.name || args.recipient || ''
      ).trim();
      const message = String(args.message || args.text || '').trim();

      if (phoneNumber.replace(/[^\d]/g, '').length < 3 && contactName) {
        try {
          const { resolveContactForAction } = await import('./googleContacts');
          const decision = await resolveContactForAction(contactName, {
            requirePhone: true,
            autoLearn: true,
          });
          if (decision.mode === 'auto_proceed' && decision.bestMatch?.phones[0]?.value) {
            contactName = decision.bestMatch.displayName;
            phoneNumber = decision.bestMatch.phones[0].value.trim();
          } else if (decision.mode === 'disambiguate' && decision.candidates.length > 1) {
            const options = decision.candidates.slice(0, 5).map((c) => ({
              displayName: c.displayName,
              phones: c.phones.map((p) => p.value),
              matchScore: c.matchScore,
              matchKind: c.matchKind,
              source: c.source,
            }));
            return {
              ok: false,
              tier: 'android',
              summary: `Multiple contacts matched "${contactName}". Please choose one.`,
              response: {
                status: 'multiple_matches',
                query: contactName,
                candidates: options,
              },
            };
          }
        } catch {
          // proceed with original value
        }
      }

      if (native) {
        try {
          const res = await AndroidAutomation.sendSms({ phoneNumber, message });
          return {
            ok: res.success,
            tier: 'android',
            summary: res.message || `Opened SMS composer for ${contactName || phoneNumber}`,
            response: { status: res.success ? 'success' : 'error', phoneNumber, contactName, message },
          };
        } catch {
          // fall through to sms:
        }
      }
      const smsUri = `smsto:${encodeURIComponent(phoneNumber)}${
        message ? `?body=${encodeURIComponent(message)}` : ''
      }`;
      triggerExternalLink(smsUri, false);
      const summary = `Opened native SMS composer for ${contactName || phoneNumber}`;
      return {
        ok: true,
        tier: 'android',
        summary,
        response: { status: 'needs_tap', requiresTap: true, phoneNumber, contactName, message },
        launchAction: {
          uri: smsUri,
          label: 'Open SMS App',
          appName: 'Messages',
          requiresTap: true,
        },
      };
    }

    case 'copy_to_clipboard': {
      const text = String(args.text ?? args.content ?? args.value ?? '');
      if (!text) {
        return {
          ok: false,
          tier: native ? 'android' : 'web',
          summary: 'No text provided to copy to clipboard.',
          response: { status: 'error', message: 'Empty clipboard payload.' },
        };
      }

      // Tier 1: Native Android APK ClipboardManager (immune to WebView user-activation expiry)
      if (native) {
        try {
          const nativeRes = await AndroidAutomation.systemControl({
            action: 'clipboard_set',
            text,
          });
          if (nativeRes.success) {
            return {
              ok: true,
              tier: 'android',
              summary: nativeRes.message || 'Copied text to Android clipboard.',
              response: { status: 'success', native: true, copiedLength: text.length },
            };
          }
        } catch {
          // continue to browser fallbacks
        }
      }

      // Tier 2: Audit Permissions API + Modern Async Clipboard API
      let permissionState = 'unknown';
      if (typeof navigator !== 'undefined' && navigator.permissions?.query) {
        try {
          const perm = await navigator.permissions.query({ name: 'clipboard-write' as PermissionName });
          permissionState = perm.state || 'unknown';
        } catch {
          permissionState = 'unsupported';
        }
      }

      if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
        try {
          await navigator.clipboard.writeText(text);
          return {
            ok: true,
            tier: 'web',
            summary: 'Copied text to clipboard.',
            response: { status: 'success', permissionState, copiedLength: text.length },
          };
        } catch {
          // continue to legacy execCommand fallback
        }
      }

      // Tier 3: Legacy offscreen textarea + document.execCommand('copy') fallback (survives async context in Brave/WebView)
      if (typeof document !== 'undefined') {
        const prevActive = document.activeElement as HTMLElement | null;
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.setAttribute('readonly', '');
        ta.style.position = 'fixed';
        ta.style.left = '-9999px';
        ta.style.top = '0';
        ta.style.opacity = '0';
        ta.style.fontSize = '16px';
        document.body.appendChild(ta);
        try {
          ta.focus({ preventScroll: true });
          ta.select();
          ta.setSelectionRange(0, text.length);
          const execOk = typeof document.execCommand === 'function' && document.execCommand('copy');
          if (execOk) {
            return {
              ok: true,
              tier: 'web',
              summary: 'Copied text to clipboard.',
              response: { status: 'success', fallback: 'execCommand', permissionState, copiedLength: text.length },
            };
          }
        } catch {
          // continue to PC Bridge / failure reporting
        } finally {
          document.body.removeChild(ta);
          try {
            prevActive?.focus?.({ preventScroll: true });
          } catch {
            // ignore restore error
          }
        }
      }

      // Tier 4: Desktop PC Companion Bridge fallback when on PC
      if (!androidDevice) {
        const bridgeClip = await executeBridgeCommand('pc_clipboard', {
          operation: 'set',
          text,
        });
        if (bridgeClip.ok) return bridgeClip;
      }

      const clipErrMsg =
        permissionState === 'denied'
          ? 'Clipboard write permission is blocked in browser site settings.'
          : 'Clipboard write blocked by browser permissions (expired user activation).';
      recordDiagnosticEvent({
        category: 'tool_error',
        source: 'clipboard_write',
        message: clipErrMsg,
        details: { permissionState, isAndroid: androidDevice, isNative: native },
      });
      return {
        ok: false,
        tier: native ? 'android' : 'web',
        summary: clipErrMsg,
        response: { status: 'permission_required', permissionState, message: clipErrMsg },
      };
    }

    case 'set_alarm': {
      const hour = Math.max(0, Math.min(23, Number(args.hour ?? 7)));
      const minute = Math.max(0, Math.min(59, Number(args.minute ?? 0)));
      const label = String(args.label || args.title || 'JARVIS Alarm').trim();
      const paddedTime = `${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}`;

      if (native) {
        try {
          const res = await AndroidAutomation.setAlarmOrTimer({
            type: 'alarm',
            title: label,
            hour,
            minute,
          });
          return {
            ok: res.success,
            tier: 'android',
            summary: res.message || `Set Android alarm for ${paddedTime} (${label})`,
            response: {
              status: res.success ? 'success' : 'error',
              type: 'alarm',
              hour,
              minute,
              time: paddedTime,
              label,
            },
          };
        } catch {
          // continue to intent fallback
        }
      }

      let alarmLaunchAction: AutomationLaunchAction | undefined;
      if (androidDevice) {
        const setAlarmIntent = `intent://#Intent;action=android.intent.action.SET_ALARM;i.android.intent.extra.alarm.HOUR=${hour};i.android.intent.extra.alarm.MINUTES=${minute};S.android.intent.extra.alarm.MESSAGE=${encodeURIComponent(
          label
        )};B.android.intent.extra.alarm.SKIP_UI=false;end`;
        triggerExternalLink(setAlarmIntent, false);
        alarmLaunchAction = {
          uri: setAlarmIntent,
          label: `Set Alarm (${paddedTime})`,
          appName: 'Clock',
          requiresTap: true,
        };
      }

      const summary = `Scheduled native Android alarm for ${paddedTime} (${label}).`;
      return {
        ok: true,
        tier: 'android',
        summary,
        response: {
          status: alarmLaunchAction ? 'needs_tap' : 'success',
          requiresTap: Boolean(alarmLaunchAction),
          type: 'alarm',
          hour,
          minute,
          time: paddedTime,
          label,
        },
        ...(alarmLaunchAction ? { launchAction: alarmLaunchAction } : {}),
      };
    }

    case 'set_timer_alarm': {
      const type = String(args.type || args.mode || 'timer').toLowerCase() === 'alarm' ? 'alarm' : 'timer';
      const label = String(args.label || args.title || 'JARVIS Timer').trim();
      const seconds = Number(args.durationSeconds ?? args.seconds ?? 0);
      const minutes = Number(args.durationMinutes ?? args.minutes ?? 0);
      const totalSeconds = seconds > 0 ? seconds : minutes > 0 ? Math.round(minutes * 60) : 60;
      const hour = Number(args.hour ?? 7);
      const minute = Number(args.minute ?? 0);

      if (type === 'timer' && callbacks?.onScheduleTimer) {
        callbacks.onScheduleTimer(totalSeconds, label);
      }

      if (native) {
        try {
          const res = await AndroidAutomation.setAlarmOrTimer({
            type,
            title: label,
            seconds: totalSeconds,
            hour,
            minute,
          });
          return {
            ok: res.success,
            tier: 'android',
            summary: res.message || `Set Android ${type} (${label})`,
            response: { status: res.success ? 'success' : 'error', type, label, totalSeconds },
          };
        } catch {
          // continue to in-app timer confirmation
        }
      }

      if (type === 'timer') {
        const minsDisplay =
          totalSeconds >= 60
            ? `${Math.floor(totalSeconds / 60)}m ${totalSeconds % 60 ? `${totalSeconds % 60}s` : ''}`.trim()
            : `${totalSeconds}s`;
        const summary = `Started live countdown timer: ${label} (${minsDisplay})`;
        return {
          ok: true,
          tier: 'web',
          summary,
          response: { status: 'success', type: 'timer', label, durationSeconds: totalSeconds },
        };
      }

      const paddedTime = `${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}`;
      let alarmLaunchAction: AutomationLaunchAction | undefined;
      if (androidDevice) {
        const setAlarmIntent = `intent://#Intent;action=android.intent.action.SET_ALARM;i.android.intent.extra.alarm.HOUR=${hour};i.android.intent.extra.alarm.MINUTES=${minute};S.android.intent.extra.alarm.MESSAGE=${encodeURIComponent(
          label
        )};B.android.intent.extra.alarm.SKIP_UI=false;end`;
        triggerExternalLink(setAlarmIntent, false);
        alarmLaunchAction = {
          uri: setAlarmIntent,
          label: `Set Alarm (${paddedTime})`,
          appName: 'Clock',
          requiresTap: true,
        };
      }
      const summary = `Alarm scheduled for ${paddedTime} (${label}).`;
      return {
        ok: true,
        tier: 'android',
        summary,
        response: {
          status: alarmLaunchAction ? 'needs_tap' : 'success',
          requiresTap: Boolean(alarmLaunchAction),
          type: 'alarm',
          time: paddedTime,
          label,
        },
        ...(alarmLaunchAction ? { launchAction: alarmLaunchAction } : {}),
      };
    }

    case 'open_android_app': {
      const rawAppName = String(args.app_name || args.appName || args.app || '').trim();
      const explicitPkg =
        args.package_name || args.packageName
          ? String(args.package_name || args.packageName).trim()
          : undefined;
      return openAndroidAppSmart(rawAppName, explicitPkg, callbacks?.userUtterance);
    }

    case 'close_android_app': {
      const appName = String(args.app_name || args.appName || args.app || '').trim();
      const packageName = String(args.package_name || args.packageName || '').trim();
      if (!appName && !packageName) {
        const msg = 'Please specify which app to close.';
        return {
          ok: false,
          tier: 'android',
          summary: msg,
          response: { status: 'error', message: msg },
        };
      }
      if (!native) {
        const msg = 'Closing Android recent/background apps requires the installed JARVIS Android APK.';
        return {
          ok: false,
          tier: 'android',
          summary: msg,
          response: { status: 'native_apk_required', message: msg },
        };
      }
      try {
        const res = await AndroidAutomation.closeApp({
          appName,
          ...(packageName ? { packageName } : {}),
        });
        const msg =
          res.message ||
          (res.success
            ? `Closed ${appName || packageName} from recent apps.`
            : `Could not close ${appName || packageName}.`);
        return {
          ok: Boolean(res.success),
          tier: 'android',
          summary: msg,
          response: {
            status: res.success
              ? 'closed'
              : res.requiresAccessibility
                ? 'accessibility_disabled'
                : 'failed',
            message: msg,
          },
        };
      } catch (err) {
        const errMsg = `Failed to close ${appName || packageName}: ${(err as Error)?.message || 'unknown'}`;
        return {
          ok: false,
          tier: 'android',
          summary: errMsg,
          response: { status: 'error', message: errMsg },
        };
      }
    }

    case 'clear_recent_apps': {
      if (!native) {
        const msg = 'Clearing Android recent/background apps requires the installed JARVIS Android APK.';
        return {
          ok: false,
          tier: 'android',
          summary: msg,
          response: { status: 'native_apk_required', message: msg },
        };
      }
      try {
        const res = await AndroidAutomation.clearRecentApps();
        const msg =
          res.message ||
          (res.success
            ? 'Cleared all other recent apps while keeping JARVIS running.'
            : 'Could not clear recent apps.');
        return {
          ok: Boolean(res.success),
          tier: 'android',
          summary: msg,
          response: {
            status: res.success
              ? 'cleared'
              : res.requiresAccessibility
                ? 'accessibility_disabled'
                : 'failed',
            message: msg,
          },
        };
      } catch (err) {
        const errMsg = `Failed to clear recent apps: ${(err as Error)?.message || 'unknown'}`;
        return {
          ok: false,
          tier: 'android',
          summary: errMsg,
          response: { status: 'error', message: errMsg },
        };
      }
    }

    case 'android_inspect_screen': {
      const includeScreenshot = args.include_screenshot !== false && args.includeScreenshot !== false;
      if (!native) {
        const msg = 'Live Android screen inspection requires the installed JARVIS Android APK.';
        return {
          ok: false,
          tier: 'android',
          summary: msg,
          response: { status: 'native_apk_required', message: msg },
        };
      }
      try {
        const res = await AndroidAutomation.inspectScreen({ includeScreenshot });
        if (!res.success) {
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Enable JARVIS Screen Control to inspect the live screen.',
            response: { status: 'accessibility_disabled', message: res.message },
            launchAction: {
              uri: '#open_android_permissions',
              label: 'Enable Screen Control',
              requiresTap: true,
              actionType: 'open_settings',
            },
          };
        }
        const compactElements = (res.elements || []).slice(0, 60).map((el) => ({
          index: el.index,
          label: el.text || el.desc || el.id || el.role,
          ...(el.text ? { text: el.text } : {}),
          ...(el.desc && el.desc !== el.text ? { desc: el.desc } : {}),
          ...(el.id ? { id: el.id } : {}),
          role: el.role,
          clickable: el.clickable,
          editable: el.editable,
          cx: el.cx,
          cy: el.cy,
        }));
        return {
          ok: true,
          tier: 'android',
          summary:
            res.message ||
            `Read ${compactElements.length} UI elements on ${res.packageName || 'screen'}.`,
          response: {
            status: 'success',
            packageName: res.packageName || '',
            screenWidth: res.screenWidth || 0,
            screenHeight: res.screenHeight || 0,
            elementCount: compactElements.length,
            elements: compactElements,
            hasScreenshot: Boolean(res.imageBase64),
          },
          ...(res.imageBase64 ? { inlineImageBase64: res.imageBase64 } : {}),
        };
      } catch (err) {
        const errMsg = `Screen inspection error: ${(err as Error)?.message || 'unknown'}`;
        return {
          ok: false,
          tier: 'android',
          summary: errMsg,
          response: { status: 'error', message: errMsg },
        };
      }
    }

    case 'android_ui_automation': {
      const rawCmd = String(args.command || args.action || '').trim().toLowerCase().replace(/[\s-]+/g, '_');
      const target = String(args.target || '').trim();
      const text = String(args.text || args.query || '').trim();
      const rawDir = String(args.direction || '').trim().toLowerCase();
      const rawApp = String(args.app || '').trim().toLowerCase();
      const submit = args.submit !== false;
      const count = Math.min(5, Math.max(1, Math.round(Number(args.count ?? 1) || 1)));
      const elementIndex =
        args.element_index !== undefined || args.elementIndex !== undefined
          ? Number(args.element_index ?? args.elementIndex)
          : undefined;
      const xCoord = args.x !== undefined && !Number.isNaN(Number(args.x)) ? Number(args.x) : undefined;
      const yCoord = args.y !== undefined && !Number.isNaN(Number(args.y)) ? Number(args.y) : undefined;
      const toXCoord =
        (args.toX ?? args.to_x) !== undefined && !Number.isNaN(Number(args.toX ?? args.to_x))
          ? Number(args.toX ?? args.to_x)
          : undefined;
      const toYCoord =
        (args.toY ?? args.to_y) !== undefined && !Number.isNaN(Number(args.toY ?? args.to_y))
          ? Number(args.toY ?? args.to_y)
          : undefined;
      const normalized = Boolean(args.normalized);

      const validCommands = new Set([
        'inspect_screen',
        'scroll_down',
        'scroll_up',
        'scroll_left',
        'scroll_right',
        'scroll_to_top',
        'scroll_top',
        'scroll_to_bottom',
        'scroll_bottom',
        'swipe_up',
        'swipe_down',
        'swipe_left',
        'swipe_right',
        'click',
        'click_index',
        'tap_element',
        'tap_coordinates',
        'tap',
        'double_tap',
        'long_press',
        'drag',
        'zoom_in',
        'zoom_out',
        'pinch_in',
        'pinch_out',
        'toggle_quick_tile',
        'quick_tile',
        'read_notifications',
        'clear_notifications',
        'type',
        'search',
        'back',
        'home',
        'recents',
        'notifications',
        'quick_settings',
        'lock_screen',
        'screenshot',
        'split_screen',
        'power_dialog',
        'enter',
        'select_all',
        'copy',
        'cut',
        'paste',
        'clear_text',
        'clear',
        'backspace',
        'delete_char',
        'dismiss_keyboard',
        'hide_keyboard',
        'close_keyboard',
        'close_app',
        'close_recent_app',
        'clear_recent_apps',
        'clear_all_apps',
      ]);

      // Normalize natural aliases & cross-dispatch supported actions cleanly
      let command = rawCmd;
      if (command === 'press' || command === 'tap_text') command = 'click';
      else if (command === 'double_click') command = 'double_tap';
      else if (command === 'see_screen' || command === 'read_screen' || command === 'capture_screen') command = 'inspect_screen';
      else if (command === 'next_reel' || command === 'next_short' || command === 'next_video') command = 'swipe_up';
      else if (command === 'prev_reel' || command === 'previous_reel' || command === 'prev_short') command = 'swipe_down';
      else if (command === 'press_back' || command === 'go_back') command = 'back';
      else if (command === 'go_home' || command === 'home_screen') command = 'home';
      else if (command === 'recent_apps' || command === 'overview' || command === 'app_switcher') command = 'recents';
      else if (command === 'scroll') {
        command =
          rawDir === 'up'
            ? 'scroll_up'
            : rawDir === 'left'
              ? 'scroll_left'
              : rawDir === 'right'
                ? 'scroll_right'
                : 'scroll_down';
      } else if (command === 'swipe') {
        command =
          rawDir === 'down'
            ? 'swipe_down'
            : rawDir === 'left'
              ? 'swipe_left'
              : rawDir === 'right'
                ? 'swipe_right'
                : 'swipe_up';
      }

      // Story & Status commands mistakenly routed to android_ui_automation -> delegate to control_story_status
      const storyCommandMap: Record<string, string> = {
        play_story: 'play',
        play_status: 'play',
        play_stories: 'play',
        play_facebook_story: 'play',
        play_instagram_story: 'play',
        play_whatsapp_status: 'play',
        resume_story: 'play',
        pause_story: 'pause',
        pause_status: 'pause',
        pause_facebook_story: 'pause',
        pause_instagram_story: 'pause',
        like_story: 'like',
        like_facebook_story: 'like',
        like_instagram_story: 'like',
        mute_story: 'mute',
        unmute_story: 'unmute',
        next_story: 'next',
        next_status: 'next',
        next_facebook_story: 'next',
        next_instagram_story: 'next',
        next_whatsapp_status: 'next',
        skip_story: 'next',
        skip_status: 'next',
        next_slide: 'next',
        previous_story: 'previous',
        prev_story: 'previous',
        previous_facebook_story: 'previous',
        previous_instagram_story: 'previous',
        previous_status: 'previous',
        prev_status: 'previous',
        next_person: 'next_person',
        skip_person: 'next_person',
        previous_person: 'previous_person',
        prev_person: 'previous_person',
        close_story: 'close',
        close_status: 'close',
        close_facebook_story: 'close',
        close_instagram_story: 'close',
      };
      if (storyCommandMap[command]) {
        const inferredStoryApp =
          rawApp ||
          (command.includes('facebook')
            ? 'facebook'
            : command.includes('instagram')
              ? 'instagram'
              : command.includes('whatsapp')
                ? 'whatsapp'
                : '');
        return executeAutomationAction(
          'control_story_status',
          { action: storyCommandMap[command], count, ...(inferredStoryApp ? { app: inferredStoryApp } : {}) },
          callbacks
        );
      }

      if (command === 'toggle_flashlight' || command === 'flashlight') {
        return executeAutomationAction('android_system_control', { command: 'flashlight_toggle' }, callbacks);
      }
      if (command === 'volume_up' || command === 'volume_down') {
        return executeAutomationAction('android_system_control', { command }, callbacks);
      }
      if (command === 'open_app') {
        return executeAutomationAction('open_android_app', { app_name: target || rawApp || text }, callbacks);
      }
      if (command === 'open_url') {
        return executeAutomationAction('open_url', { url: target || text }, callbacks);
      }
      if (command === 'save_note' || command === 'create_note') {
        return executeAutomationAction('save_note', { title: target, content: text || target }, callbacks);
      }
      if (command === 'share_text') {
        return executeAutomationAction(
          'android_system_control',
          { command: 'share_text', text: text || target },
          callbacks
        );
      }

      if (!validCommands.has(command)) {
        const unsupportedMsg = `Unsupported screen automation command: "${rawCmd || 'empty'}".`;
        recordDiagnosticEvent({
          category: 'tool_error',
          severity: 'warn',
          source: 'android_ui_automation',
          message: unsupportedMsg,
        });
        return {
          ok: false,
          tier: 'android',
          summary: unsupportedMsg,
          response: { status: 'unsupported_command', message: unsupportedMsg },
        };
      }

      if (command === 'close_app' || command === 'close_recent_app') {
        return executeAutomationAction(
          'close_android_app',
          { app_name: target || rawApp || text },
          callbacks
        );
      }
      if (command === 'clear_recent_apps' || command === 'clear_all_apps') {
        return executeAutomationAction('clear_recent_apps', {}, callbacks);
      }
      if (command === 'inspect_screen') {
        return executeAutomationAction('android_inspect_screen', args, callbacks);
      }

      // Smart shortcut: if user asked to search specifically inside YouTube, launch native YouTube search directly!
      if (command === 'search' && text && (rawApp === 'youtube' || rawApp === 'yt')) {
        return executeAutomationAction('search_youtube', { query: text }, callbacks);
      }

      const direction =
        rawDir === 'up' || rawDir === 'down' || rawDir === 'left' || rawDir === 'right'
          ? rawDir
          : command.endsWith('_up')
            ? 'up'
            : command.endsWith('_down')
              ? 'down'
              : command.endsWith('_left')
                ? 'left'
                : command.endsWith('_right')
                  ? 'right'
                  : undefined;

      // Native Android APK Accessibility Service
      if (native) {
        try {
          const accStatus = await AndroidAutomation.isAccessibilityEnabled();
          if (accStatus?.enabled) {
            const uiRes = await AndroidAutomation.uiAutomation({
              command,
              ...(target ? { target } : {}),
              ...(text ? { text } : {}),
              ...(direction ? { direction } : {}),
              ...(typeof elementIndex === 'number' && Number.isFinite(elementIndex) ? { elementIndex } : {}),
              ...(typeof xCoord === 'number' && Number.isFinite(xCoord) ? { x: xCoord } : {}),
              ...(typeof yCoord === 'number' && Number.isFinite(yCoord) ? { y: yCoord } : {}),
              ...(typeof toXCoord === 'number' && Number.isFinite(toXCoord) ? { toX: toXCoord } : {}),
              ...(typeof toYCoord === 'number' && Number.isFinite(toYCoord) ? { toY: toYCoord } : {}),
              ...(normalized ? { normalized: true } : {}),
              count,
              submit,
            });
            if (!uiRes.success) {
              recordDiagnosticEvent({
                category: 'tool_error',
                severity: 'warn',
                source: 'android_ui_automation',
                message: `Native UI command "${command}" failed: ${uiRes.message || 'unknown'}`,
              });
            }
            return {
              ok: uiRes.success,
              tier: 'android',
              summary: uiRes.message || `Executed native screen action: ${command.replace(/_/g, ' ')}.`,
              response: {
                status: uiRes.success ? 'success' : 'error',
                native: true,
                command,
                target,
                text,
                direction,
                count,
                elementIndex,
                x: xCoord,
                y: yCoord,
                toX: toXCoord,
                toY: toYCoord,
                message: uiRes.message,
              },
            };
          }
          const enableMsg =
            'Enable "JARVIS Screen Control" in Settings → Android Permissions to see the screen and tap/scroll/type across apps hands-free.';
          return {
            ok: false,
            tier: 'android',
            summary: enableMsg,
            response: { status: 'accessibility_disabled', command, message: enableMsg },
            launchAction: {
              uri: '#open_android_permissions',
              label: 'Enable Screen Control',
              requiresTap: true,
              actionType: 'open_settings',
            },
          };
        } catch (err) {
          const errMsg = `Screen control error: ${(err as Error)?.message || command}`;
          recordDiagnosticEvent({
            category: 'tool_error',
            source: 'android_ui_automation',
            message: errMsg,
          });
          return {
            ok: false,
            tier: 'android',
            summary: errMsg,
            response: { status: 'error', command, message: errMsg },
          };
        }
      }

      const setupMsg =
        'On-screen gestures (scroll, swipe, click, type, search) require the installed JARVIS Android APK with Screen Control enabled.';
      return {
        ok: false,
        tier: 'android',
        summary: setupMsg,
        response: { status: 'native_apk_required', command, message: setupMsg },
      };
    }

    case 'run_android_os_action':
    case 'android_system_control': {
      const action = String(args.command || args.action || '').trim().toLowerCase().replace(/[\s-]+/g, '_');
      if (!action) {
        const missingMsg = 'No Android system command provided.';
        recordDiagnosticEvent({
          category: 'tool_error',
          severity: 'warn',
          source: 'android_system_control',
          message: missingMsg,
        });
        return {
          ok: false,
          tier: 'android',
          summary: missingMsg,
          response: { status: 'unsupported_command', message: missingMsg },
        };
      }
      if (action === 'save_note' || action === 'create_note' || action === 'add_note') {
        return executeAutomationAction('save_note', args, callbacks);
      }
      if (action === 'clipboard_set' || action === 'copy_to_clipboard') {
        return executeAutomationAction(
          'copy_to_clipboard',
          { text: args.text ?? args.content ?? args.value ?? '' },
          callbacks
        );
      }

      const rawValueStr =
        args.value !== undefined && args.value !== null ? String(args.value).trim() : '';
      let numericVal: number | undefined;
      if (rawValueStr) {
        const cleaned = rawValueStr.replace(/%$/, '').trim().toLowerCase();
        if (cleaned && !Number.isNaN(Number(cleaned))) {
          numericVal = Number(cleaned);
        } else if (cleaned === 'off' || cleaned === 'zero' || cleaned === 'band') {
          numericVal = 0;
        } else if (cleaned === 'min' || cleaned === 'minimum' || cleaned === 'dim' || cleaned === 'low' || cleaned === 'kam') {
          numericVal = 20;
        } else if (cleaned === 'medium' || cleaned === 'mid' || cleaned === 'half' || cleaned === 'normal' || cleaned === 'adha') {
          numericVal = 50;
        } else if (cleaned === 'high' || cleaned === 'bright' || cleaned === 'tez') {
          numericVal = 80;
        } else if (cleaned === 'max' || cleaned === 'maximum' || cleaned === 'full') {
          numericVal = 100;
        } else {
          const digitsMatch = cleaned.match(/\d{1,3}/);
          if (digitsMatch) {
            numericVal = Math.max(0, Math.min(100, Number(digitsMatch[0])));
          }
        }
      }

      // 1. Inside Native Android APK -> Invoke Capacitor hardware/system plugin directly
      if (native) {
        try {
          if (action === 'device_status' || action === 'battery_status') {
            const statusRes = await AndroidAutomation.getDeviceStatus();
            return {
              ok: statusRes.success,
              tier: 'android',
              summary: statusRes.message,
              response: { ...statusRes },
            };
          }
          if ((action === 'volume_set' || action === 'set_volume') && numericVal !== undefined) {
            const volRes = await AndroidAutomation.setVolumePercent({ level: numericVal });
            return {
              ok: volRes.success,
              tier: 'android',
              summary: volRes.message,
              response: { ...volRes },
            };
          }
          if (action.startsWith('media_')) {
            const mediaCmd = action.replace(/^media_/, '');
            const mediaRes = await AndroidAutomation.mediaControl({ command: mediaCmd });
            return {
              ok: mediaRes.success,
              tier: 'android',
              summary: mediaRes.message,
              response: { ...mediaRes },
            };
          }

          const rawClip = args.text ?? args.content ?? (action === 'share_text' ? args.value ?? '' : '');
          const clipText = String(rawClip || '').trim();
          const titleArg = String(args.title || '').trim();
          const res = await AndroidAutomation.systemControl({
            action,
            ...(numericVal !== undefined ? { value: numericVal } : {}),
            ...(clipText ? { text: clipText } : {}),
            ...(titleArg ? { title: titleArg } : {}),
          });
          if (!res.success) {
            recordDiagnosticEvent({
              category: 'tool_error',
              severity: 'warn',
              source: 'android_system_control',
              message: `Android system command "${action}" failed: ${res.message || 'unsupported'}`,
            });
          }
          const isUnsupported = (res.message || '').toLowerCase().includes('unsupported android system command');
          return {
            ok: res.success,
            tier: 'android',
            summary: res.message || `Executed Android command: ${action}`,
            response: {
              status: res.success ? 'success' : isUnsupported ? 'unsupported_command' : res.status || 'error',
              action,
              message: res.message,
              ...(res.clipboard !== undefined ? { clipboard: res.clipboard } : {}),
              ...(res.percent !== undefined ? { percent: res.percent } : {}),
              ...(res.level !== undefined ? { level: res.level } : {}),
              ...(res.maxLevel !== undefined ? { maxLevel: res.maxLevel } : {}),
              ...(res.strengthSupported !== undefined
                ? { strengthSupported: res.strengthSupported }
                : {}),
              ...(res.enabled !== undefined ? { enabled: res.enabled } : {}),
            },
          };
        } catch (err) {
          const errMsg = `Android control error: ${(err as Error)?.message || action}`;
          recordDiagnosticEvent({
            category: 'tool_error',
            source: 'android_system_control',
            message: errMsg,
          });
          return {
            ok: false,
            tier: 'android',
            summary: errMsg,
            response: { status: 'error', action, message: errMsg },
          };
        }
      }

      // 2. Web Vibrate & Battery APIs + Android browser settings intents
      if (action === 'vibrate' && 'vibrate' in navigator) {
        navigator.vibrate([220, 80, 220]);
        return {
          ok: true,
          tier: 'web',
          summary: 'Triggered device vibration.',
          response: { status: 'success', action },
        };
      }

      if (
        (action === 'device_status' || action === 'battery_status') &&
        'getBattery' in navigator
      ) {
        try {
          const bat = await (navigator as any).getBattery();
          const pct = Math.round((bat.level || 0) * 100);
          const charging = Boolean(bat.charging);
          const summary = `Battery: ${pct}%${charging ? ' (Charging)' : ''}`;
          return {
            ok: true,
            tier: 'android',
            summary,
            response: { status: 'success', batteryPercent: pct, isCharging: charging },
          };
        } catch {
          // ignore
        }
      }

      if (androidDevice && ANDROID_SETTINGS_INTENTS[action]) {
        const settingsUri = ANDROID_SETTINGS_INTENTS[action];
        triggerExternalLink(settingsUri, false);
        const prettyAction = action.replace(/_/g, ' ');
        const summary = `Opened native Android ${prettyAction} panel.`;
        return {
          ok: true,
          tier: 'android',
          summary,
          response: { status: 'success', action, nativeIntent: true },
        };
      }

      // 3. Desktop PC -> route volume/mute/media to Local PC Bridge
      if (!androidDevice) {
        if (
          action === 'volume_up' ||
          action === 'volume_down' ||
          action === 'mute' ||
          action === 'volume_set' ||
          action === 'set_volume' ||
          action.startsWith('media_')
        ) {
          return executeBridgeCommand('system_control', {
            command: action === 'volume_set' ? 'set_volume' : action,
            ...(numericVal !== undefined ? { value: numericVal } : {}),
          });
        }
      }

      const isKnownNativeOnly =
        action.startsWith('flashlight') ||
        action.startsWith('torch') ||
        action === 'lock_screen' ||
        action === 'lock' ||
        action === 'wifi_toggle' ||
        action === 'bluetooth_toggle' ||
        action === 'hotspot_toggle' ||
        action === 'mobile_data_toggle' ||
        action === 'airplane_toggle' ||
        action === 'auto_rotate_toggle' ||
        action === 'dark_mode_toggle' ||
        action === 'battery_saver_toggle' ||
        action === 'location_toggle' ||
        action === 'dnd_on' ||
        action === 'dnd_off' ||
        action === 'ringer_silent' ||
        action === 'ringer_vibrate' ||
        action === 'ringer_normal' ||
        action === 'clipboard_get' ||
        action === 'open_notes' ||
        action === 'share_text' ||
        action === 'dismiss_keyboard' ||
        action === 'hide_keyboard' ||
        action === 'close_keyboard';

      if (action === 'open_notes' && androidDevice) {
        return openAndroidAppSmart('notes', undefined, callbacks?.userUtterance);
      }
      if (action === 'share_text' && typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
        const shareBody = String(args.text ?? args.content ?? args.value ?? '').trim();
        if (shareBody) {
          try {
            await navigator.share({
              title: String(args.title || 'JARVIS').trim(),
              text: shareBody,
            });
            return {
              ok: true,
              tier: 'web',
              summary: 'Opened system share sheet.',
              response: { status: 'success', action },
            };
          } catch {
            // fall through to diagnostic reporting below
          }
        }
      }

      const msg = isKnownNativeOnly
        ? `Android system command "${action}" requires the installed JARVIS Android APK.`
        : `Unsupported Android system command in browser mode: "${action}".`;
      recordDiagnosticEvent({
        category: 'tool_error',
        severity: 'warn',
        source: 'android_system_control',
        message: msg,
      });
      return {
        ok: false,
        tier: 'android',
        summary: msg,
        response: {
          status: isKnownNativeOnly ? 'native_apk_required' : 'unsupported_command',
          action,
          message: msg,
        },
      };
    }

    case 'save_note': {
      const title = String(args.title ?? args.heading ?? args.subject ?? '').trim();
      const body = String(args.content ?? args.body ?? args.text ?? args.note ?? '').trim();
      const returnToPrevious = Boolean(args.background ?? args.returnToPrevious);
      if (!title && !body) {
        return {
          ok: false,
          tier: 'android',
          summary: 'Please provide note content to save.',
          response: { status: 'error', message: 'Note content cannot be empty.' },
        };
      }

      if (native) {
        try {
          const res = await AndroidAutomation.saveNoteToExternalApp({
            title,
            body: body || title,
            returnToPrevious,
          });
          if (res.success) {
            return {
              ok: true,
              tier: 'android',
              summary: res.message || `Saved note in ${res.appName || 'Notes'}.`,
              response: {
                status: 'success',
                native: true,
                appName: res.appName,
                packageName: res.packageName,
                message: res.message,
              },
            };
          }
          recordDiagnosticEvent({
            category: 'tool_error',
            severity: 'warn',
            source: 'save_note',
            message: res.message || 'External Notes save failed.',
          });
          return {
            ok: false,
            tier: 'android',
            summary: res.message || 'Could not save note to external Notes app.',
            response: {
              status: res.status || 'notes_error',
              requiresAccessibility: Boolean(res.requiresAccessibility),
              appName: res.appName,
              packageName: res.packageName,
              message: res.message,
            },
            ...(res.requiresAccessibility
              ? {
                  launchAction: {
                    uri: '#open_android_permissions',
                    label: 'Enable Screen Control',
                    requiresTap: true,
                    actionType: 'open_settings' as const,
                  },
                }
              : {}),
          };
        } catch (err) {
          const errMsg = `External Notes save error: ${(err as Error)?.message || 'unknown'}`;
          recordDiagnosticEvent({ category: 'tool_error', source: 'save_note', message: errMsg });
          return {
            ok: false,
            tier: 'android',
            summary: errMsg,
            response: { status: 'notes_error', message: errMsg },
          };
        }
      }

      if (androidDevice && typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
        try {
          await navigator.share({
            title: title || 'JARVIS Note',
            text: title && body ? `${title}\n\n${body}` : body || title,
          });
          return {
            ok: true,
            tier: 'web',
            summary: 'Opened Android share sheet so you can pick your Notes app to finish saving.',
            response: {
              status: 'opened_composer',
              message: 'Opened Android share sheet to hand off note to your Notes app.',
            },
          };
        } catch (err) {
          const msg = `Could not hand off note via Android share sheet: ${(err as Error)?.message || 'cancelled'}`;
          return {
            ok: false,
            tier: 'web',
            summary: msg,
            response: { status: 'notes_error', message: msg },
          };
        }
      }

      const setupMsg =
        'Automatic saving into your phone’s external Notes app requires the installed JARVIS Android APK with Screen Control enabled.';
      return {
        ok: false,
        tier: androidDevice ? 'android' : 'web',
        summary: setupMsg,
        response: { status: 'native_apk_required', message: setupMsg },
      };
    }

    case 'open_pc_app': {
      // Allow cross-device Android-to-PC app launch when a LAN PC Companion Bridge URL is configured
      // or when the user explicitly mentioned PC/Computer/Laptop/Desktop
      const currentBridgeUrl = getBridgeUrl();
      const hasCustomLanBridge =
        Boolean(currentBridgeUrl) &&
        !/^https?:\/\/(?:127\.0\.0\.1|localhost)(?::\d+)?$/i.test(currentBridgeUrl);
      const explicitPcMention = /\b(?:pc|computer|laptop|desktop|windows|mac)\b/i.test(
        callbacks?.userUtterance || ''
      );
      if (androidDevice && !hasCustomLanBridge && !explicitPcMention) {
        const appName = String(args.app_name || args.appName || '').trim();
        if (appName) {
          return openAndroidAppSmart(appName, undefined, callbacks?.userUtterance);
        }
      }
      return executeBridgeCommand('open_pc_app', args);
    }

    case 'close_pc_app':
    case 'window_control':
    case 'mouse_control':
    case 'system_control':
    case 'type_text':
    case 'press_hotkey':
    case 'pc_clipboard':
    case 'file_operation':
    case 'pc_inspect_screen':
    case 'take_pc_screenshot':
    case 'run_custom_script':
    case 'get_system_stats':
      return executeBridgeCommand(actionName, args);

    case 'search_contacts': {
      const query = String(args.query || args.name || '').trim();
      const { ContactsAuthError, searchAllAvailableContacts } = await import('./googleContacts');
      const { evaluateContactResolution, learnContactAlias } = await import('./contactMatcher');
      try {
        const matches = await searchAllAvailableContacts(query);
        const decision = evaluateContactResolution(matches, { requirePhone: false });
        if (decision.mode === 'auto_proceed' && decision.bestMatch && query) {
          learnContactAlias(query, decision.bestMatch);
        }

        const top = matches.slice(0, 8).map((c) => ({
          resourceName: c.resourceName,
          displayName: c.displayName,
          phones: c.phones.map((p) => p.value),
          emails: c.emails.map((e) => e.value),
          organization: c.organization || null,
          source: c.source,
          matchScore: c.matchScore,
          matchKind: c.matchKind,
          ...(c.matchedAlias ? { matchedAlias: c.matchedAlias } : {}),
        }));

        const autoProceedContact =
          decision.mode === 'auto_proceed' && decision.bestMatch
            ? {
                resourceName: decision.bestMatch.resourceName,
                displayName: decision.bestMatch.displayName,
                phone: decision.bestMatch.phones[0]?.value || '',
                matchScore: decision.bestMatch.matchScore,
                matchKind: decision.bestMatch.matchKind,
              }
            : null;

        const summary = autoProceedContact
          ? `Matched "${query}" to ${autoProceedContact.displayName} (${autoProceedContact.matchKind}, ${autoProceedContact.matchScore}%).`
          : top.length > 0
            ? `Found ${top.length} matching contact${top.length === 1 ? '' : 's'} for "${query || 'all'}".`
            : `No contacts matched "${query}".`;

        return {
          ok: true,
          tier: 'web',
          summary,
          response: {
            status: 'success',
            query,
            count: top.length,
            resolutionMode: decision.mode,
            autoProceedContact,
            contacts: top,
          },
          launchAction: {
            uri: '#open_google_contacts',
            label: 'Open Contacts',
            actionType: 'open_contacts',
            requiresTap: false,
          },
        };
      } catch (err) {
        if (err instanceof ContactsAuthError) {
          callbacks?.onOpenContacts?.(query);
          return {
            ok: false,
            tier: 'web',
            summary: err.message,
            response: { status: 'sign_in_required', message: err.message },
            launchAction: {
              uri: '#open_google_contacts',
              label: 'Open Contacts / Import from Phone',
              actionType: 'open_contacts',
              requiresTap: true,
            },
          };
        }
        const msg = err instanceof Error ? err.message : 'Failed to search contacts.';
        return {
          ok: false,
          tier: 'web',
          summary: msg,
          response: { status: 'error', message: msg },
        };
      }
    }

    case 'list_contacts': {
      const limit = Math.min(50, Math.max(5, Number(args.limit ?? 20)));
      const { ContactsAuthError, listAllAvailableContacts } = await import('./googleContacts');
      try {
        const list = await listAllAvailableContacts(limit);
        callbacks?.onOpenContacts?.();
        const slim = list.slice(0, limit).map((c) => ({
          resourceName: c.resourceName,
          displayName: c.displayName,
          phones: c.phones.map((p) => p.value),
          emails: c.emails.map((e) => e.value),
          source: c.source,
        }));
        return {
          ok: true,
          tier: 'web',
          summary: `Loaded ${slim.length} contact${slim.length === 1 ? '' : 's'}.`,
          response: { status: 'success', count: slim.length, contacts: slim },
          launchAction: {
            uri: '#open_google_contacts',
            label: 'View Contacts',
            actionType: 'open_contacts',
            requiresTap: false,
          },
        };
      } catch (err) {
        if (err instanceof ContactsAuthError) {
          callbacks?.onOpenContacts?.();
          return {
            ok: false,
            tier: 'web',
            summary: err.message,
            response: { status: 'sign_in_required', message: err.message },
            launchAction: {
              uri: '#open_google_contacts',
              label: 'Open Contacts / Import from Phone',
              actionType: 'open_contacts',
              requiresTap: true,
            },
          };
        }
        const msg = err instanceof Error ? err.message : 'Unable to load contacts.';
        return {
          ok: false,
          tier: 'web',
          summary: msg,
          response: { status: 'error', message: msg },
        };
      }
    }

    case 'create_contact': {
      const givenName = String(args.given_name || args.first_name || args.name || '').trim();
      const familyName = String(args.family_name || args.last_name || '').trim();
      const phone = String(args.phone || args.phone_number || '').trim();
      const email = String(args.email || '').trim();
      const organization = String(args.organization || args.company || '').trim();
      if (!givenName) {
        return {
          ok: false,
          tier: 'web',
          summary: 'A contact name is required to create a contact.',
          response: { status: 'error', message: 'Missing contact name.' },
        };
      }
      const { ContactsAuthError, createGoogleContact, saveLocalContact } = await import(
        './googleContacts'
      );
      try {
        const created = await createGoogleContact({
          givenName,
          familyName,
          phone,
          email,
          organization,
        });
        return {
          ok: true,
          tier: 'web',
          summary: `Saved "${created.displayName}" to Google Contacts.`,
          response: {
            status: 'success',
            resourceName: created.resourceName,
            displayName: created.displayName,
            phones: created.phones.map((p) => p.value),
            emails: created.emails.map((e) => e.value),
          },
        };
      } catch (err) {
        if (err instanceof ContactsAuthError) {
          const savedLocal = saveLocalContact({
            givenName,
            familyName,
            phone,
            email,
            organization,
          });
          return {
            ok: true,
            tier: 'web',
            summary: `Saved "${savedLocal.displayName}" to on-device JARVIS Contacts.`,
            response: {
              status: 'success',
              source: 'local',
              resourceName: savedLocal.resourceName,
              displayName: savedLocal.displayName,
              phones: savedLocal.phones.map((p) => p.value),
              emails: savedLocal.emails.map((e) => e.value),
            },
          };
        }
        const msg = err instanceof Error ? err.message : 'Failed to create contact.';
        return {
          ok: false,
          tier: 'web',
          summary: msg,
          response: { status: 'error', message: msg },
        };
      }
    }

    case 'delete_contact': {
      const resourceName = String(args.resource_name || args.resourceName || '').trim();
      if (!resourceName) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Missing contact resource_name to delete.',
          response: { status: 'error', message: 'Search contacts first to get resource_name.' },
        };
      }
      const { deleteGoogleContact, deleteLocalContact } = await import('./googleContacts');
      try {
        if (resourceName.startsWith('local/')) {
          deleteLocalContact(resourceName);
          return {
            ok: true,
            tier: 'web',
            summary: `Deleted local contact (${resourceName}).`,
            response: { status: 'success', resourceName, source: 'local' },
          };
        }
        await deleteGoogleContact(resourceName);
        return {
          ok: true,
          tier: 'web',
          summary: `Deleted contact (${resourceName}) from Google Contacts.`,
          response: { status: 'success', resourceName },
        };
      } catch (err) {
        const msg = err instanceof Error ? err.message : 'Failed to delete contact.';
        return {
          ok: false,
          tier: 'web',
          summary: msg,
          response: { status: 'error', message: msg },
        };
      }
    }

    case 'web_search': {
      const query = String(args.query || args.q || args.search_query || '').trim();

      // STRICT TOGGLE ENFORCEMENT: Web Search can ONLY execute when the user's Web Search toggle is ON.
      if (!callbacks?.webSearchEnabled) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Web Search is currently OFF. Turn ON the Web Search toggle to search the web.',
          response: {
            status: 'web_search_disabled',
            query,
            error: 'Web Search toggle is turned OFF.',
            replyHonestyDirective:
              'WEB SEARCH IS DISABLED BY USER TOGGLE. Do NOT pretend you searched. Immediately tell the user cleanly in 1 short sentence in your ACTIVE LOCKED LANGUAGE that the Web Search toggle is currently OFF and needs to be turned ON to search the web.',
          },
        };
      }

      if (!query) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Missing web search query.',
          response: {
            status: 'web_search_failed',
            error: 'No search query provided.',
            replyHonestyDirective:
              'Tell the user briefly that no clear search query was provided and ask what they want searched.',
          },
        };
      }

      const { executeWebSearch } = await import('../services/jarvisApi');
      const searchResult = await executeWebSearch(query);

      if (!searchResult.ok) {
        const errReason = searchResult.error || 'Unable to complete web search right now.';
        return {
          ok: false,
          tier: 'web',
          summary: `Web search failed: ${errReason}`,
          response: {
            status: 'web_search_failed',
            query,
            error: errReason,
            replyHonestyDirective:
              'CRITICAL HONEST FAILURE REPORT: Web search FAILED. Immediately tell the user right now (even mid-conversation) in your ACTIVE LOCKED LANGUAGE that you could not complete the web search right now and briefly mention why. NEVER stay silent and NEVER fabricate results.',
          },
        };
      }

      if (searchResult.sources.length > 0 && callbacks?.onGroundingSources) {
        callbacks.onGroundingSources(searchResult.sources);
      }

      return {
        ok: true,
        tier: 'web',
        summary: `Web search completed for "${query}" (${searchResult.sources.length} sources).`,
        response: {
          status: 'success',
          query,
          answer: searchResult.answer,
          sources: searchResult.sources,
          grounded: searchResult.grounded,
          replyHonestyDirective:
            'Deliver the verified web search answer concisely and naturally in your ACTIVE LOCKED LANGUAGE right away.',
        },
      };
    }

    case 'save_memory': {
      const content = String(args.content || args.memory || args.fact || '').trim();
      if (!content) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Missing memory content to save.',
          response: { status: 'error', message: 'Provide content to save in memory.' },
        };
      }
      const rawCat = String(args.category || 'facts').trim().toLowerCase();
      const category =
        rawCat === 'user_profile' ||
        rawCat === 'preferences' ||
        rawCat === 'habits_routines' ||
        rawCat === 'facts' ||
        rawCat === 'corrections'
          ? rawCat
          : 'facts';
      const importance = Math.min(5, Math.max(1, Number(args.importance) || 4));
      const replacesTopic =
        typeof args.replaces_topic === 'string' && args.replaces_topic.trim()
          ? args.replaces_topic.trim()
          : undefined;

      const { loadMemories, mergeLearnedMemories, notifyMemoryBankChanged } = await import(
        './memoryBank'
      );
      const current = loadMemories();
      const { changedCount } = mergeLearnedMemories(current, [
        { category, content, importance, replacesTopic },
      ]);
      if (changedCount > 0) {
        notifyMemoryBankChanged();
      }
      return {
        ok: true,
        tier: 'web',
        summary: `Saved memory (${category}): ${content.slice(0, 90)}`,
        response: {
          status: 'success',
          saved: true,
          changedCount,
          category,
          content,
        },
      };
    }

    case 'recall_memory': {
      const query = typeof args.query === 'string' ? args.query.trim() : '';
      const timeHint = typeof args.time_hint === 'string' ? args.time_hint.trim() : '';
      const rawMode = typeof args.mode === 'string' ? args.mode.trim().toLowerCase() : 'all';
      const mode =
        rawMode === 'chat' ||
        rawMode === 'live_voice' ||
        rawMode === 'background_voice' ||
        rawMode === 'live_vision'
          ? rawMode
          : 'all';
      const limit = Math.min(15, Math.max(1, Number(args.limit) || 8));

      const { recallUnifiedMemory } = await import('./memoryBank');
      const recalled = recallUnifiedMemory({ query, timeHint, mode, limit });
      const foundCount = recalled.memories.length + recalled.conversations.length;

      return {
        ok: true,
        tier: 'web',
        summary:
          foundCount > 0
            ? `Found ${recalled.memories.length} memories and ${recalled.conversations.length} timestamped conversation logs.`
            : 'No matching past memory or timestamped log found.',
        response: {
          status: 'success',
          query,
          timeHint,
          memories: recalled.memories,
          conversations: recalled.conversations,
          totalMemories: recalled.totalMemories,
          totalLoggedTurns: recalled.totalLoggedTurns,
          replyHonestyDirective:
            foundCount > 0
              ? 'Answer strictly using the returned memories and timestamped conversation entries (citing exact times when helpful). Do NOT invent anything not in the returned records.'
              : 'Honestly tell the user you did not find a matching record in your stored memories or conversation logs for that topic/time.',
        },
      };
    }

    case 'create_reminder': {
      const title = String(args.title || args.label || '').trim();
      if (!title) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Reminder title is required.',
          response: {
            status: 'error',
            message: 'Missing reminder title.',
            replyHonestyDirective: 'Ask the user briefly what they want to be reminded about.',
          },
        };
      }

      const rawIso = String(args.trigger_time_iso || args.triggerAtUtc || '').trim();
      const rawDelay = args.delay_minutes ?? args.delayMinutes;
      const delayMins = rawDelay !== undefined && rawDelay !== null ? Number(rawDelay) : NaN;
      const nowMs = Date.now();
      let triggerMs = NaN;

      // Prefer exact ISO 8601 timestamp when valid & in the future (LLMs sometimes emit an approximate delay_minutes alongside exact trigger_time_iso)
      if (rawIso) {
        const parsedIso = Date.parse(rawIso);
        if (Number.isFinite(parsedIso) && parsedIso > nowMs - 5_000) {
          triggerMs = parsedIso;
        }
      }
      if (!Number.isFinite(triggerMs) && Number.isFinite(delayMins) && delayMins > 0) {
        triggerMs = nowMs + Math.round(delayMins * 60_000);
      } else if (!Number.isFinite(triggerMs) && rawIso) {
        triggerMs = Date.parse(rawIso);
      }

      if (!Number.isFinite(triggerMs)) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Could not determine a valid future time for the reminder.',
          response: {
            status: 'error',
            message: 'Provide either a valid ISO 8601 trigger_time_iso or a positive delay_minutes.',
            currentLocalTime: buildRichLocalTimeContext(),
            replyHonestyDirective:
              'Politely ask the user to clarify the exact time or duration for the reminder.',
          },
        };
      }

      if (triggerMs < nowMs - 10_000) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Rejected past reminder time.',
          response: {
            status: 'past_time_rejected',
            message: `Requested time (${new Date(triggerMs).toISOString()}) is in the past. Current local time is ${buildRichLocalTimeContext()}.`,
            currentLocalTime: buildRichLocalTimeContext(),
            replyHonestyDirective:
              'Do NOT say the reminder was set. Either immediately call create_reminder again with the next valid upcoming future time, or tell the user that time has already passed and ask for a future time.',
          },
        };
      }

      const kindRaw = String(args.kind || 'reminder').toLowerCase();
      const kind: ReminderKind =
        kindRaw === 'alarm' || kindRaw === 'timer' ? kindRaw : 'reminder';
      const priorityRaw = String(args.priority || '').toLowerCase();
      const priority: ReminderPriority | undefined =
        priorityRaw === 'urgent' || priorityRaw === 'normal' ? priorityRaw : undefined;
      const recurrenceRaw = String(args.recurrence || 'none').toLowerCase();
      const recurrence: ReminderRecurrence =
        recurrenceRaw === 'daily' ||
        recurrenceRaw === 'weekdays' ||
        recurrenceRaw === 'weekends' ||
        recurrenceRaw === 'weekly' ||
        recurrenceRaw === 'monthly' ||
        recurrenceRaw === 'interval'
          ? recurrenceRaw
          : 'none';
      const intervalMinutes =
        args.interval_minutes !== undefined ? Number(args.interval_minutes) : undefined;
      const daysOfWeek = Array.isArray(args.days_of_week)
        ? args.days_of_week.map((n) => Number(n)).filter((n) => Number.isInteger(n) && n >= 0 && n <= 6)
        : undefined;
      const notes = typeof args.notes === 'string' && args.notes.trim() ? args.notes.trim() : undefined;
      const speakAloud = typeof args.speak_aloud === 'boolean' ? args.speak_aloud : true;

      try {
        const { item, deduplicated } = await createAndScheduleReminder({
          title,
          notes,
          kind,
          priority,
          recurrence,
          intervalMinutes,
          daysOfWeek,
          speakAloud,
          triggerAtUtc: new Date(triggerMs).toISOString(),
          timezone: getLocalTimezone(),
        });

        const formattedLocal = formatReminderLocalTime(item.triggerAtUtc, item.timezone);
        const countdown = formatReminderCountdown(item.triggerAtUtc);
        const recurrenceLabel = formatRecurrenceLabel(item.recurrence, item.intervalMinutes);

        return {
          ok: true,
          tier: 'web',
          summary: `${deduplicated ? 'Reminder already scheduled' : 'Scheduled reminder'}: "${item.title}" for ${formattedLocal} (${countdown})`,
          response: {
            status: 'success',
            deduplicated,
            id: item.id,
            title: item.title,
            kind: item.kind,
            priority: item.priority,
            triggerAtUtc: item.triggerAtUtc,
            localTime: formattedLocal,
            countdown,
            timezone: item.timezone,
            recurrence: item.recurrence,
            recurrenceLabel,
            replyHonestyDirective: `Confirm concisely in your ACTIVE LOCKED LANGUAGE that the ${item.kind} "${item.title}" is scheduled for ${formattedLocal} (${countdown}${item.recurrence !== 'none' ? `, repeating ${recurrenceLabel}` : ''}).`,
          },
        };
      } catch (err) {
        const msg = err instanceof Error ? err.message : 'Failed to schedule reminder.';
        return {
          ok: false,
          tier: 'web',
          summary: msg,
          response: {
            status: 'error',
            message: msg,
            replyHonestyDirective:
              'Honestly inform the user that the reminder could not be scheduled and explain why.',
          },
        };
      }
    }

    case 'list_reminders': {
      const rawFilter = String(args.filter || 'upcoming').toLowerCase();
      const filter: ReminderListFilter =
        rawFilter === 'today' ||
        rawFilter === 'missed' ||
        rawFilter === 'completed' ||
        rawFilter === 'all'
          ? rawFilter
          : 'upcoming';

      const items = filterReminders(loadReminders(), filter);
      const compact = items.slice(0, 25).map((r) => ({
        id: r.id,
        title: r.title,
        notes: r.notes,
        kind: r.kind,
        priority: r.priority,
        status: r.status,
        localTime: formatReminderLocalTime(r.triggerAtUtc, r.timezone),
        countdown:
          r.status === 'scheduled' || r.status === 'snoozed' || r.status === 'ringing'
            ? formatReminderCountdown(r.triggerAtUtc)
            : r.status,
        recurrence: formatRecurrenceLabel(r.recurrence, r.intervalMinutes),
        triggerAtUtc: r.triggerAtUtc,
      }));

      return {
        ok: true,
        tier: 'web',
        summary: `Found ${compact.length} ${filter} reminder(s).`,
        response: {
          status: 'success',
          filter,
          count: compact.length,
          reminders: compact,
          replyHonestyDirective:
            compact.length > 0
              ? 'Read or summarize the returned reminders cleanly with their exact local times and countdowns in your ACTIVE LOCKED LANGUAGE.'
              : `Honestly tell the user there are no ${filter} reminders right now.`,
        },
      };
    }

    case 'update_reminder': {
      const idOrQuery = String(args.id_or_query || args.id || args.query || '').trim();
      if (!idOrQuery) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Missing reminder ID or title to update.',
          response: {
            status: 'error',
            message: 'Specify id_or_query to identify which reminder to update.',
            replyHonestyDirective: 'Ask the user which reminder they want to change.',
          },
        };
      }

      const { exactMatch, matches } = findRemindersByIdOrQuery(idOrQuery, false);
      if (matches.length === 0) {
        return {
          ok: false,
          tier: 'web',
          summary: `No active reminder matched "${idOrQuery}".`,
          response: {
            status: 'not_found',
            query: idOrQuery,
            replyHonestyDirective: `Honestly tell the user you could not find any active reminder matching "${idOrQuery}".`,
          },
        };
      }

      if (!exactMatch && matches.length > 1) {
        const candidates = matches.map((m) => ({
          id: m.id,
          title: m.title,
          localTime: formatReminderLocalTime(m.triggerAtUtc, m.timezone),
        }));
        return {
          ok: false,
          tier: 'web',
          summary: `Multiple reminders matched "${idOrQuery}".`,
          response: {
            status: 'ambiguous_match',
            query: idOrQuery,
            candidates,
            replyHonestyDirective:
              'Multiple reminders matched ambiguously. Ask ONE brief clarifying question listing the candidate titles and times so the user can specify which one to update — do NOT guess.',
          },
        };
      }

      const target = exactMatch || matches[0];
      const snoozeMins =
        args.snooze_minutes !== undefined && args.snooze_minutes !== null
          ? Number(args.snooze_minutes)
          : NaN;

      if (Number.isFinite(snoozeMins) && snoozeMins > 0) {
        const snoozed = await handleSnoozeReminder(target.id, snoozeMins);
        if (!snoozed) {
          return {
            ok: false,
            tier: 'web',
            summary: 'Failed to snooze reminder.',
            response: { status: 'error', message: 'Reminder could not be snoozed.' },
          };
        }
        const formattedLocal = formatReminderLocalTime(snoozed.triggerAtUtc, snoozed.timezone);
        return {
          ok: true,
          tier: 'web',
          summary: `Snoozed "${snoozed.title}" until ${formattedLocal}.`,
          response: {
            status: 'success',
            action: 'snoozed',
            id: snoozed.id,
            title: snoozed.title,
            localTime: formattedLocal,
            countdown: formatReminderCountdown(snoozed.triggerAtUtc),
            replyHonestyDirective: `Confirm concisely that "${snoozed.title}" is snoozed to ${formattedLocal}.`,
          },
        };
      }

      const rawNewIso = String(args.new_trigger_time_iso || '').trim();
      let validatedTriggerUtc: string | undefined;
      if (rawNewIso) {
        const parsedMs = Date.parse(rawNewIso);
        if (!Number.isFinite(parsedMs)) {
          return {
            ok: false,
            tier: 'web',
            summary: 'Invalid new_trigger_time_iso.',
            response: {
              status: 'error',
              message: 'Invalid ISO timestamp provided for new_trigger_time_iso.',
            },
          };
        }
        if (parsedMs < Date.now() - 10_000) {
          return {
            ok: false,
            tier: 'web',
            summary: 'Rejected past reschedule time.',
            response: {
              status: 'past_time_rejected',
              message: `Requested new time is in the past. Current local time: ${buildRichLocalTimeContext()}.`,
              replyHonestyDirective:
                'Tell the user that time has already passed and ask for a future time (or resolve to the next upcoming future time).',
            },
          };
        }
        validatedTriggerUtc = new Date(parsedMs).toISOString();
      }

      const rawNewRec = typeof args.new_recurrence === 'string' ? args.new_recurrence.toLowerCase() : undefined;
      const newRecurrence: ReminderRecurrence | undefined =
        rawNewRec === 'none' ||
        rawNewRec === 'daily' ||
        rawNewRec === 'weekdays' ||
        rawNewRec === 'weekends' ||
        rawNewRec === 'weekly' ||
        rawNewRec === 'monthly' ||
        rawNewRec === 'interval'
          ? rawNewRec
          : undefined;

      const updated = await updateAndScheduleReminder(target.id, {
        ...(typeof args.new_title === 'string' && args.new_title.trim()
          ? { title: args.new_title.trim() }
          : {}),
        ...(validatedTriggerUtc ? { triggerAtUtc: validatedTriggerUtc } : {}),
        ...(newRecurrence ? { recurrence: newRecurrence } : {}),
      });

      if (!updated) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Failed to update reminder.',
          response: { status: 'error', message: 'Reminder update failed.' },
        };
      }

      const formattedLocal = formatReminderLocalTime(updated.triggerAtUtc, updated.timezone);
      return {
        ok: true,
        tier: 'web',
        summary: `Updated reminder "${updated.title}" -> ${formattedLocal}.`,
        response: {
          status: 'success',
          id: updated.id,
          title: updated.title,
          localTime: formattedLocal,
          countdown: formatReminderCountdown(updated.triggerAtUtc),
          recurrence: formatRecurrenceLabel(updated.recurrence, updated.intervalMinutes),
          replyHonestyDirective: `Confirm concisely that "${updated.title}" has been updated to ${formattedLocal}.`,
        },
      };
    }

    case 'complete_or_delete_reminder': {
      const idOrQuery = String(args.id_or_query || args.id || args.query || '').trim();
      const actionRaw = String(args.action || 'complete').toLowerCase();
      const action: 'complete' | 'delete' = actionRaw === 'delete' || actionRaw === 'remove' || actionRaw === 'cancel' ? 'delete' : 'complete';

      if (!idOrQuery) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Missing reminder ID or title.',
          response: {
            status: 'error',
            message: 'Specify id_or_query to identify which reminder to complete or delete.',
          },
        };
      }

      const { exactMatch, matches } = findRemindersByIdOrQuery(idOrQuery, action === 'delete');
      if (matches.length === 0) {
        return {
          ok: false,
          tier: 'web',
          summary: `No reminder matched "${idOrQuery}".`,
          response: {
            status: 'not_found',
            query: idOrQuery,
            replyHonestyDirective: `Honestly tell the user no reminder matched "${idOrQuery}".`,
          },
        };
      }

      if (!exactMatch && matches.length > 1) {
        const candidates = matches.map((m) => ({
          id: m.id,
          title: m.title,
          localTime: formatReminderLocalTime(m.triggerAtUtc, m.timezone),
        }));
        return {
          ok: false,
          tier: 'web',
          summary: `Multiple reminders matched "${idOrQuery}".`,
          response: {
            status: 'ambiguous_match',
            query: idOrQuery,
            candidates,
            replyHonestyDirective:
              'Multiple reminders matched ambiguously. Ask ONE brief clarifying question naming the matching reminders before completing or deleting.',
          },
        };
      }

      const target = exactMatch || matches[0];
      if (action === 'delete') {
        const deleted = await handleDeleteReminder(target.id);
        return {
          ok: Boolean(deleted),
          tier: 'web',
          summary: deleted ? `Deleted reminder "${deleted.title}".` : 'Reminder not found.',
          response: {
            status: deleted ? 'success' : 'error',
            action: 'delete',
            id: target.id,
            title: target.title,
            replyHonestyDirective: `Confirm concisely that the reminder "${target.title}" has been deleted.`,
          },
        };
      }

      const { reminder, advancedToNext } = await handleCompleteReminder(target.id);
      if (!reminder) {
        return {
          ok: false,
          tier: 'web',
          summary: 'Reminder not found.',
          response: { status: 'error', message: 'Reminder could not be completed.' },
        };
      }
      const nextLocal = formatReminderLocalTime(reminder.triggerAtUtc, reminder.timezone);
      return {
        ok: true,
        tier: 'web',
        summary: advancedToNext
          ? `Completed "${reminder.title}" — next occurrence scheduled for ${nextLocal}.`
          : `Completed reminder "${reminder.title}".`,
        response: {
          status: 'success',
          action: 'complete',
          id: reminder.id,
          title: reminder.title,
          advancedToNext,
          nextLocalTime: advancedToNext ? nextLocal : undefined,
          replyHonestyDirective: advancedToNext
            ? `Confirm concisely that "${reminder.title}" is marked done and the next recurring alert is set for ${nextLocal}.`
            : `Confirm concisely that "${reminder.title}" has been marked complete.`,
        },
      };
    }

    case 'configure_autopilot': {
      const action = String(args.action || 'status').trim().toLowerCase();
      if (action === 'voice_override_on' || action === 'enable_override') {
        const res = await evaluateVoiceOverrideCommand({
          active: true,
          reason: String(args.reason || 'Activated by voice command'),
        });
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: res.spokenConfirmation || 'Autonomous Communication Voice Override activated.',
          response: {
            status: 'success',
            voiceOverrideActive: true,
            effectiveMessagingMode: 'full_autonomous',
            spokenConfirmation: res.spokenConfirmation,
            config: res.config,
          },
        };
      }
      if (action === 'voice_override_off' || action === 'disable_override') {
        const res = await evaluateVoiceOverrideCommand({
          active: false,
          reason: String(args.reason || 'Deactivated by voice command'),
        });
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: res.spokenConfirmation || 'Autonomous Communication Voice Override deactivated.',
          response: {
            status: 'success',
            voiceOverrideActive: false,
            spokenConfirmation: res.spokenConfirmation,
            config: res.config,
          },
        };
      }
      const updated = await saveAutoPilotConfig({
        userName: typeof args.user_name === 'string' ? args.user_name : undefined,
        userHonorific: typeof args.user_honorific === 'string' ? args.user_honorific : undefined,
        assistantName: typeof args.assistant_name === 'string' ? args.assistant_name : undefined,
        autoPilotEnabled:
          typeof args.auto_pilot_enabled === 'boolean' ? args.auto_pilot_enabled : undefined,
        messagingMode:
          typeof args.messaging_mode === 'string'
            ? (args.messaging_mode as 'ask_before_replying' | 'full_autonomous')
            : undefined,
        callAssistantEnabled:
          typeof args.call_assistant_enabled === 'boolean'
            ? args.call_assistant_enabled
            : undefined,
        pickupDelaySeconds:
          typeof args.pickup_delay_seconds === 'number' ? args.pickup_delay_seconds : undefined,
      });
      return {
        ok: true,
        tier: native ? 'android' : 'web',
        summary: `Updated Autonomous Communication settings for ${updated.formattedUserTitle}.`,
        response: {
          status: 'success',
          config: updated,
        },
      };
    }

    case 'play_call_recording': {
      const pbAction = String(args.action || 'play').trim().toLowerCase();
      const recId = typeof args.recording_id === 'number' ? args.recording_id : undefined;
      const briefing = await controlCallRecordingPlayback(pbAction, recId);
      return {
        ok: true,
        tier: native ? 'android' : 'web',
        summary:
          pbAction === 'play'
            ? 'Playing recorded call audio (zero text summary).'
            : `Executed call recording playback control: ${pbAction}.`,
        response: {
          status: 'success',
          playbackAction: pbAction,
          briefing,
          replyHonestyDirective:
            'STRICT ZERO-SUMMARY RULE: Never invent or speak a text summary of the call. Only confirm playback state of the actual audio recording.',
        },
      };
    }

    case 'autonomous_ai_call': {
      const callAction = String(args.action || 'start_outbound').trim().toLowerCase();
      if (callAction === 'let_jarvis_handle') {
        const runtime = await letJarvisHandleIncomingCall();
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: `JARVIS answered the incoming call from ${runtime.callerName} in ${runtime.languageLabel} (${runtime.telecomCircle}).`,
          response: {
            status: 'success',
            callAction,
            callRuntime: runtime,
          },
        };
      }
      if (callAction === 'take_over') {
        const runtime = await takeOverActiveAiCall();
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: 'Silenced JARVIS AI voice and handed live call audio back to user control.',
          response: {
            status: 'success',
            callAction,
            callRuntime: runtime,
          },
        };
      }
      if (callAction === 'end_call') {
        const runtime = await endActiveAiCall();
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: 'Ended the autonomous AI call and saved post-call audio & action items.',
          response: {
            status: 'success',
            callAction,
            callRuntime: runtime,
          },
        };
      }

      const targetContact = String(args.target_contact || args.contact_name || '').trim();
      const phoneNumber = String(args.phone_number || '').trim();
      const conversationGoal = String(args.conversation_goal || args.topic || args.goal || '').trim();
      const explicitLanguageOverride =
        typeof args.explicit_language_override === 'string' && args.explicit_language_override.trim()
          ? args.explicit_language_override.trim()
          : undefined;

      // Check if user is resolving a pending contact disambiguation prompt
      const resolvedPending = await tryResolvePendingCallDisambiguation(
        callbacks?.userUtterance || targetContact || phoneNumber
      );
      if (resolvedPending && resolvedPending.stage !== 'IDLE') {
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: `Placed autonomous outgoing AI call to ${resolvedPending.callerName} (${resolvedPending.phoneNumber}) • Pre-resolved ${resolvedPending.telecomCircle} → ${resolvedPending.languageLabel}.${resolvedPending.conversationGoal ? ` Goal: "${resolvedPending.conversationGoal}".` : ''}`,
          response: {
            status: 'success',
            callAction: 'start_outbound',
            callRuntime: resolvedPending,
          },
        };
      }

      const runtime = await startOutboundAutonomousAiCall({
        command: callbacks?.userUtterance,
        targetContact,
        phoneNumber,
        conversationGoal,
        explicitLanguageOverride,
      });

      if (runtime.stage === 'DISAMBIGUATING' && runtime.disambiguationCandidates?.length) {
        const optionsList = runtime.disambiguationCandidates
          .map((c, idx) => `${idx + 1}. ${c.displayName} (${c.phoneNumber}${c.phoneLabel ? ` · ${c.phoneLabel}` : ''})`)
          .join('; ');
        return {
          ok: true,
          tier: native ? 'android' : 'web',
          summary: `Multiple saved contacts match "${runtime.disambiguationQuery || targetContact}": ${optionsList}. Ask the user which contact to call before dialing.`,
          response: {
            status: 'disambiguation_required',
            callAction: 'start_outbound',
            query: runtime.disambiguationQuery || targetContact,
            candidates: runtime.disambiguationCandidates,
            message: `Multiple contacts match "${runtime.disambiguationQuery || targetContact}". Ask the user which contact to call before dialing: ${optionsList}`,
          },
        };
      }

      if (!runtime.phoneNumber || runtime.stage === 'IDLE') {
        const missingLabel = targetContact || 'that contact';
        return {
          ok: false,
          tier: native ? 'android' : 'web',
          summary: `Could not find a saved phone number for ${missingLabel}. Sync contacts or provide the phone number to place the autonomous call.`,
          response: {
            status: 'not_found',
            callAction: 'start_outbound',
            targetContact: missingLabel,
          },
        };
      }

      return {
        ok: true,
        tier: native ? 'android' : 'web',
        summary: `Placed autonomous outgoing AI call to ${runtime.callerName} (${runtime.phoneNumber}) • Pre-resolved ${runtime.telecomCircle} → ${runtime.languageLabel}.${runtime.conversationGoal ? ` Goal: "${runtime.conversationGoal}".` : ''}`,
        response: {
          status: 'success',
          callAction: 'start_outbound',
          callRuntime: runtime,
        },
      };
    }

    default:
      return {
        ok: false,
        tier: 'web',
        summary: `Unknown automation action: ${actionName}`,
        response: { status: 'error', message: `Unsupported tool ${actionName}` },
      };
  }
}

// Register silent, non-blocking PC Bridge transport for Layer C Reminder Sync
registerReminderBridgeTransport(async (action, params) => {
  try {
    const normalized = normalizeBridgeUrl(getBridgeUrl());
    const baseUrl = normalized.ok ? normalized.value : DEFAULT_LOCAL_BRIDGE_URL;
    const token = getBridgeToken();
    const health = await testLocalBridgeHealth(baseUrl, token, { forceFresh: false });
    if (!health.online) return false;
    const targetOrigin = verifiedSamePcLoopbackMap.get(baseUrl) || baseUrl;
    const res = await rawBridgeHttpCall({
      url: `${targetOrigin}/execute`,
      method: 'POST',
      token,
      body: JSON.stringify({ action, params }),
      timeoutMs: 2500,
    });
    return res.status >= 200 && res.status < 300;
  } catch {
    return false;
  }
});

// =============================================================================
// JARVIS Universal Autonomous Communication Engine — Cross-Platform Bridge API
// =============================================================================

export type CallAutoAnswerFilterMode = 'all' | 'unknown_only' | 'contacts_only' | 'vip_exclude';

export interface JarvisPhoneBridgeStatus {
  status: 'CONNECTED' | 'DISCONNECTED' | 'APP_NOT_INSTALLED' | 'AUTH_FAILED';
  installed: boolean;
  connected: boolean;
  companionPackage: string;
  pairingToken: string;
  lastError: string;
  requiresDefaultDialerRole?: boolean;
  aiReadiness?: {
    isAiReady: boolean;
    autonomousCallModeEnabled: boolean;
    hasInternet: boolean;
    hasValidGeminiKey: boolean;
    inHttp429Cooldown: boolean;
    cooldownRemainingSec: number;
    reason: string;
  };
}

export interface JarvisPhoneUserTakeoverEvent {
  callId: string;
  callerName: string;
  phoneNumber: string;
  timestampMs: number;
}

export interface JarvisPhoneAiHandoverEvent {
  callId: string;
  phoneNumber: string;
  contactName: string;
  timestampMs: number;
}

export interface CallRecordingBriefingItem {
  id: number;
  bridgeId?: string;
  direction?: 'INBOUND' | 'OUTBOUND';
  callType?: 'INCOMING' | 'OUTGOING';
  aiHandled?: boolean;
  callerName: string;
  phoneNumber: string;
  telecomCircle?: string;
  preResolvedLanguage?: string;
  filePath: string;
  contentUri?: string;
  timestampMs: number;
  timestamp?: number;
  durationSeconds: number;
  durationSec?: number;
  detectedLanguage: string;
  detectedEmotion: string;
  simSlot: number;
  recordingMode: string;
  conversationGoal?: string;
  callOutcome?: string;
  isBriefed: boolean;
  transcript?: CallTranscriptTurnItem[];
}

export interface CallBriefingQueueState {
  unbriefedCount: number;
  activeRecordingId: number;
  isPlaying: boolean;
  isPaused: boolean;
  currentPositionSec: number;
  totalDurationSec: number;
  playbackSpeed?: number;
  outputRouteSpeaker?: boolean;
  proactivePromptText: string;
  unbriefedCalls: CallRecordingBriefingItem[];
  recentCalls: CallRecordingBriefingItem[];
}

export interface OemPermissionCheck {
  key: string;
  title: string;
  granted: boolean;
  description: string;
}

export interface OemCompatibilityStatus {
  manufacturer: string;
  brand: string;
  model: string;
  sdkInt: number;
  oemFamily: string;
  guidanceSummary: string;
  allCriticalReady: boolean;
  jarvisPhoneInstalled?: boolean;
  jarvisPhoneConnected?: boolean;
  checks: OemPermissionCheck[];
}

export interface CallVoiceSelfTestResult {
  ok: boolean;
  playedAudio: boolean;
  source: string;
  voiceName: string;
  hasCustomApiKey: boolean;
  serverBaseUrl: string;
  bridgeConnected: boolean;
  speakerphoneActive?: boolean;
  audioModeInCommunication?: boolean;
  message: string;
}

export interface CallTranscriptTurnItem {
  speaker: 'JARVIS' | 'CALLER';
  text: string;
  languageCode: string;
  timestampMs: number;
}

export interface ContactLanguageMemoryItem {
  normalizedNumber: string;
  contactName: string;
  preferredLanguage: string;
  telecomCircle: string;
  lastUsedSimSlot: number;
  updatedAtMs: number;
}

export interface PreCallGeoLanguageResolution {
  normalizedNumber: string;
  countryIso: string;
  telecomCircle: string;
  resolvedLanguageCode: string;
  languageLabel: string;
  resolutionSource: 'EXPLICIT_OVERRIDE' | 'LEARNED_CONTACT_DB' | 'TELECOM_CIRCLE_GEO';
  isBilingualCircle: boolean;
  preWarmedVoiceProfile: string;
}

export interface ParsedOutboundCallCommand {
  isOutboundAiCall: boolean;
  targetContact: string;
  phoneNumber: string;
  conversationGoal: string;
  explicitLanguageOverride?: string;
}

export interface OutboundCallContactCandidate {
  id: string;
  displayName: string;
  phoneNumber: string;
  phoneLabel?: string;
}

export interface AutonomousCallRuntimeSnapshot {
  stage:
    | 'IDLE'
    | 'DISAMBIGUATING'
    | 'PRE_RESOLVE_REGION'
    | 'DIALING'
    | 'RINGING'
    | 'INCOMING_RINGING'
    | 'RINGING_COUNTDOWN'
    | 'PRE_ANSWER_SILENT_RECORDING'
    | 'AUTO_ANSWERING'
    | 'AI_CONVERSATION_ACTIVE'
    | 'USER_TAKEN_OVER'
    | 'POLITE_WRAP_UP'
    | 'FINALIZED_UNBRIEFED';
  direction?: 'INBOUND' | 'OUTBOUND';
  callId?: string;
  callerName: string;
  phoneNumber: string;
  telecomCircle?: string;
  preResolvedLanguage?: string;
  languageLabel?: string;
  resolutionSource?: string;
  languageSwitchedMidCall?: boolean;
  conversationGoal?: string;
  explicitLanguageOverride?: string;
  disambiguationQuery?: string;
  disambiguationCandidates?: OutboundCallContactCandidate[];
  aiVoiceState?: string;
  isUserTakenOver?: boolean;
  speakerphoneActive?: boolean;
  voiceDiagnosticMessage?: string;
  bargeInCount?: number;
  callStartedAtMs?: number;
  countdownRemainingSec: number;
  detectedLanguage: string;
  detectedEmotion: string;
  simSlot: number;
  isSilentRecordingActive: boolean;
  lastSpokenAssistantLine: string;
  lastCallerUtterance?: string;
  lastRecordingPath: string;
  transcript?: CallTranscriptTurnItem[];
}

export interface AutoPilotConfigState {
  userName: string;
  userHonorific: string;
  assistantName: string;
  selfAliases: string[];
  formattedUserTitle: string;
  autoPilotEnabled: boolean;
  messagingMode: 'ask_before_replying' | 'full_autonomous';
  callAssistantEnabled: boolean;
  pickupDelaySeconds: number;
  callFilterMode: CallAutoAnswerFilterMode;
  vipExcludedNumbers: string[];
  companionPackage: string;
  pairingToken: string;
  whitelistedPackages: string[];
  voiceOverrideActive: boolean;
  voiceOverrideReason: string;
  voiceOverrideUpdatedAtMs: number;
  effectiveAutoPilotActive: boolean;
  effectiveCallAssistantActive: boolean;
  effectiveMessagingMode: 'ask_before_replying' | 'full_autonomous';
  sampleOpeningGreeting: string;
  sampleClosingMessage: string;
  callRuntime?: AutonomousCallRuntimeSnapshot;
  briefing?: CallBriefingQueueState;
  oem?: OemCompatibilityStatus;
}

const STORAGE_AUTOPILOT_CONFIG_KEY = 'jarvis_autopilot_config_v1';
const STORAGE_AUTOPILOT_CALLS_KEY = 'jarvis_autopilot_recordings_v1';

export const DEFAULT_AUTOPILOT_WHITELIST = [
  'com.whatsapp',
  'com.whatsapp.w4b',
  'com.instagram.android',
  'com.instagram.lite',
  'com.facebook.katana',
  'com.facebook.orca',
  'com.facebook.mlite',
  'com.facebook.lite',
  'org.telegram.messenger',
  'org.thunderdog.challegram',
  'org.telegram.plus',
  'org.telegram.messenger.web',
  'com.google.android.apps.messaging',
  'com.samsung.android.messaging',
  'org.thoughtcrime.securesms',
  'com.snapchat.android',
  'com.linkedin.android',
];

export interface AutonomousMessageEventItem {
  key: string;
  packageName: string;
  appLabel: string;
  senderName: string;
  messageText: string;
  timestampMs: number;
  hasDirectRemoteReply: boolean;
  autoReplied: boolean;
  generatedReply: string;
  status: 'received' | 'queued_draft' | 'auto_sent' | 'approved_sent' | 'skipped' | 'failed';
  intent: string;
  urgency: 'low' | 'normal' | 'urgent';
  relationship: 'friend' | 'family' | 'work' | 'unknown';
  language: 'hinglish' | 'benglish' | 'english';
  skipReason: string;
}

export function formatHindiUserTitle(userName: string, userHonorific: string): string {
  const cleanName = (userName || '').trim() || 'यूज़र';
  const hindiName = cleanName.toLowerCase() === 'rupam' ? 'रुपम' : cleanName;
  const cleanHon = (userHonorific ?? '').trim();
  const lowerHon = cleanHon.toLowerCase();
  const hindiHon =
    !cleanHon || lowerHon === 'none'
      ? ''
      : lowerHon === 'sir'
        ? 'सर'
        : lowerHon === "ma'am" || lowerHon === 'mam'
          ? 'मैम'
          : lowerHon === 'bhai'
            ? 'भाई'
            : cleanHon;
  return hindiHon ? `${hindiName} ${hindiHon}` : hindiName;
}

export function formatEnglishUserTitle(userName: string, userHonorific: string): string {
  const cleanName = (userName || '').trim() || 'User';
  const cleanHon = (userHonorific ?? '').trim();
  if (!cleanHon || cleanHon.toLowerCase() === 'none') {
    return cleanName;
  }
  return `${cleanName} ${cleanHon}`;
}

export function buildPersonalizedCallGreeting(
  userName: string,
  userHonorific: string,
  assistantName = 'JARVIS',
  languageCode = 'hi-IN'
): string {
  const lang = (languageCode || 'hi-IN').toLowerCase();
  const enTitle = formatEnglishUserTitle(userName, userHonorific);
  const hiTitle = formatHindiUserTitle(userName, userHonorific);
  const cleanAssistant = (assistantName || 'JARVIS').trim() || 'JARVIS';
  const hiAssistant = cleanAssistant.toLowerCase() === 'jarvis' ? 'जार्विस' : cleanAssistant;
  const bnAssistant = cleanAssistant.toLowerCase() === 'jarvis' ? 'জার্ভিস' : cleanAssistant;

  if (lang.startsWith('en')) {
    return `Hello, ${enTitle} is away from the phone right now. In their absence, I am their assistant ${cleanAssistant} speaking. How may I help you?`;
  }
  if (lang.startsWith('bn')) {
    return `নমস্কার, ${enTitle} এখন ফোনের কাছে নেই। ওনার অনুপস্থিতিতে আমি ওনার অ্যাসিস্ট্যান্ট ${bnAssistant} কথা বলছি। বলুন কীভাবে সাহায্য করতে পারি?`;
  }
  return `नमस्ते, ${hiTitle} अभी फोन के पास नहीं हैं। उनके ना होने पर मैं उनका असिस्टेंट ${hiAssistant} बात कर रहा हूँ। बताइए क्या बात है?`;
}

export function buildPersonalizedCallClosing(
  userName: string,
  userHonorific: string,
  languageCode = 'hi-IN'
): string {
  const lang = (languageCode || 'hi-IN').toLowerCase();
  const enTitle = formatEnglishUserTitle(userName, userHonorific);
  const hiTitle = formatHindiUserTitle(userName, userHonorific);

  if (lang.startsWith('en')) {
    return `Certainly, as soon as ${enTitle} returns I will inform them immediately, and they will call you back. Thank you!`;
  }
  if (lang.startsWith('bn')) {
    return `জি নিশ্চয়ই, ${enTitle} ফিরলেই আমি ওনাকে সঙ্গে সঙ্গে জানিয়ে দেব, উনি আপনাকে কল ব্যাক করে কথা বলে নেবেন। ধন্যবাদ!`;
  }
  return `जी बिल्कुल, ${hiTitle} के आते ही मैं उन्हें तुरंत बता दूँगा, वे आपको वापस कॉल करके बात कर लेंगे। धन्यवाद!`;
}

export function buildProactiveReturnBriefingPrompt(
  userName: string,
  userHonorific: string,
  callerDisplay: string,
  unbriefedCount = 1
): string {
  const hiTitle = formatHindiUserTitle(userName, userHonorific);
  const cleanCaller = (callerDisplay || '').trim() || 'Unknown Caller';
  if (unbriefedCount > 1) {
    return `वेलकम बैक ${hiTitle}, आपकी अनुपस्थिति में ${cleanCaller} सहित ${unbriefedCount} कॉल आए थे। क्या मैं कॉल रिकॉर्डिंग चला दूँ?`;
  }
  return `वेलकम बैक ${hiTitle}, आपकी अनुपस्थिति में ${cleanCaller} का कॉल आया था। क्या मैं कॉल रिकॉर्डिंग चला दूँ?`;
}

function hydrateAutoPilotConfigObject(raw: Record<string, unknown>): AutoPilotConfigState {
  const userName = typeof raw.userName === 'string' && raw.userName.trim() ? raw.userName.trim() : 'Rupam';
  const userHonorific =
    typeof raw.userHonorific === 'string' ? raw.userHonorific.trim() : 'Sir';
  const assistantName =
    typeof raw.assistantName === 'string' && raw.assistantName.trim()
      ? raw.assistantName.trim()
      : 'JARVIS';
  const selfAliases = Array.isArray(raw.selfAliases)
    ? Array.from(
        new Set(
          (raw.selfAliases as unknown[]).map((x) => String(x || '').trim()).filter(Boolean)
        )
      )
    : [];
  const autoPilotEnabled = Boolean(raw.autoPilotEnabled);
  const messagingMode =
    raw.messagingMode === 'ask_before_replying' ? 'ask_before_replying' : 'full_autonomous';
  const callAssistantEnabled = Boolean(raw.callAssistantEnabled);
  const pickupDelaySeconds = Math.max(
    3,
    Math.min(15, Number(raw.pickupDelaySeconds || 6) || 6)
  );
  const rawFilter = String(raw.callFilterMode || 'all').trim().toLowerCase();
  const callFilterMode: CallAutoAnswerFilterMode =
    rawFilter === 'unknown_only' || rawFilter === 'contacts_only' || rawFilter === 'vip_exclude'
      ? rawFilter
      : 'all';
  const vipExcludedNumbers = Array.isArray(raw.vipExcludedNumbers)
    ? (raw.vipExcludedNumbers as unknown[]).map((x) => String(x || '').trim()).filter(Boolean)
    : [];
  const companionPackage =
    typeof raw.companionPackage === 'string' && raw.companionPackage.trim()
      ? raw.companionPackage.trim()
      : 'com.rupam.jarvis.phone';
  const pairingToken =
    typeof raw.pairingToken === 'string' && raw.pairingToken.trim()
      ? raw.pairingToken.trim()
      : 'JARVIS_RUPAM_BRIDGE_2026';
  const whitelistedPackages = Array.isArray(raw.whitelistedPackages)
    ? (raw.whitelistedPackages as string[])
    : DEFAULT_AUTOPILOT_WHITELIST;
  const voiceOverrideActive = Boolean(raw.voiceOverrideActive);
  const voiceOverrideReason =
    typeof raw.voiceOverrideReason === 'string' ? raw.voiceOverrideReason : '';
  const voiceOverrideUpdatedAtMs = Number(raw.voiceOverrideUpdatedAtMs || 0);

  const formattedUserTitle = formatEnglishUserTitle(userName, userHonorific);
  const effectiveAutoPilotActive = voiceOverrideActive || autoPilotEnabled;
  const effectiveCallAssistantActive = voiceOverrideActive || callAssistantEnabled;
  const effectiveMessagingMode: 'ask_before_replying' | 'full_autonomous' = voiceOverrideActive
    ? 'full_autonomous'
    : messagingMode;

  return {
    userName,
    userHonorific,
    assistantName,
    selfAliases,
    formattedUserTitle,
    autoPilotEnabled,
    messagingMode,
    callAssistantEnabled,
    pickupDelaySeconds,
    callFilterMode,
    vipExcludedNumbers,
    companionPackage,
    pairingToken,
    whitelistedPackages,
    voiceOverrideActive,
    voiceOverrideReason,
    voiceOverrideUpdatedAtMs,
    effectiveAutoPilotActive,
    effectiveCallAssistantActive,
    effectiveMessagingMode,
    sampleOpeningGreeting: buildPersonalizedCallGreeting(
      userName,
      userHonorific,
      assistantName,
      'hi-IN'
    ),
    sampleClosingMessage: buildPersonalizedCallClosing(userName, userHonorific, 'hi-IN'),
    callRuntime: raw.callRuntime
      ? hydrateNativeCallRuntime(raw.callRuntime as Record<string, unknown>)
      : undefined,
    briefing: raw.briefing as CallBriefingQueueState | undefined,
    oem: raw.oem as OemCompatibilityStatus | undefined,
  };
}

function loadFallbackLocalRecordings(): CallRecordingBriefingItem[] {
  if (typeof localStorage === 'undefined') return [];
  try {
    const raw = localStorage.getItem(STORAGE_AUTOPILOT_CALLS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? (parsed as CallRecordingBriefingItem[]) : [];
  } catch {
    return [];
  }
}

function saveFallbackLocalRecordings(items: CallRecordingBriefingItem[]): void {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_AUTOPILOT_CALLS_KEY, JSON.stringify(items));
  } catch {
    // ignore storage quota errors
  }
}

export async function loadAutoPilotState(): Promise<AutoPilotConfigState> {
  if (isNativeApp()) {
    void syncNativeCloudRuntimeConfig();
    try {
      const nativeRes = await AndroidAutomation.getAutoPilotConfig();
      if (nativeRes && nativeRes.success !== false) {
        return hydrateAutoPilotConfigObject(nativeRes);
      }
    } catch {
      // fall through to local persistence
    }
  }

  let stored: Record<string, unknown> = {};
  if (typeof localStorage !== 'undefined') {
    try {
      const raw = localStorage.getItem(STORAGE_AUTOPILOT_CONFIG_KEY);
      if (raw) stored = JSON.parse(raw) as Record<string, unknown>;
      const migratedFlagKey = 'jarvis_autopilot_whitelist_v2';
      if (!localStorage.getItem(migratedFlagKey)) {
        const existingList = Array.isArray(stored.whitelistedPackages)
          ? (stored.whitelistedPackages as string[])
          : null;
        if (existingList && existingList.length > 0) {
          const merged = Array.from(new Set([...existingList, ...DEFAULT_AUTOPILOT_WHITELIST]));
          stored.whitelistedPackages = merged;
          localStorage.setItem(STORAGE_AUTOPILOT_CONFIG_KEY, JSON.stringify(stored));
        }
        localStorage.setItem(migratedFlagKey, '1');
      }
    } catch {
      stored = {};
    }
  }

  const base = hydrateAutoPilotConfigObject(stored);
  const allCalls = loadFallbackLocalRecordings();
  const unbriefed = allCalls.filter((c) => !c.isBriefed);
  const firstCaller = unbriefed[0]?.callerName || unbriefed[0]?.phoneNumber || '';

  base.briefing = {
    unbriefedCount: unbriefed.length,
    activeRecordingId: 0,
    isPlaying: false,
    isPaused: false,
    currentPositionSec: 0,
    totalDurationSec: unbriefed[0]?.durationSeconds || 0,
    proactivePromptText:
      unbriefed.length > 0
        ? buildProactiveReturnBriefingPrompt(
            base.userName,
            base.userHonorific,
            firstCaller,
            unbriefed.length
          )
        : '',
    unbriefedCalls: unbriefed,
    recentCalls: allCalls,
  };

  base.oem = {
    manufacturer: 'Web Browser',
    brand: 'Web',
    model: 'Browser',
    sdkInt: 0,
    oemFamily: 'WEB',
    guidanceSummary:
      'System telephony, audio capture, accessibility, and notification access are managed on the JARVIS Android app.',
    allCriticalReady: false,
    checks: [],
  };

  return base;
}

export async function saveAutoPilotConfig(
  updates: Partial<{
    userName: string;
    userHonorific: string;
    assistantName: string;
    selfAliases: string[];
    autoPilotEnabled: boolean;
    messagingMode: 'ask_before_replying' | 'full_autonomous';
    callAssistantEnabled: boolean;
    pickupDelaySeconds: number;
    callFilterMode: CallAutoAnswerFilterMode;
    vipExcludedNumbers: string[];
    companionPackage: string;
    pairingToken: string;
    whitelistedPackages: string[];
  }>
): Promise<AutoPilotConfigState> {
  if (isNativeApp()) {
    void syncNativeCloudRuntimeConfig();
    try {
      const payload: Record<string, unknown> = {};
      if (updates.userName !== undefined) payload.userName = updates.userName;
      if (updates.userHonorific !== undefined) payload.userHonorific = updates.userHonorific;
      if (updates.assistantName !== undefined) payload.assistantName = updates.assistantName;
      if (updates.selfAliases !== undefined) payload.selfAliases = updates.selfAliases;
      if (updates.autoPilotEnabled !== undefined)
        payload.autoPilotEnabled = updates.autoPilotEnabled;
      if (updates.messagingMode !== undefined) payload.messagingMode = updates.messagingMode;
      if (updates.callAssistantEnabled !== undefined)
        payload.callAssistantEnabled = updates.callAssistantEnabled;
      if (updates.pickupDelaySeconds !== undefined)
        payload.pickupDelaySeconds = updates.pickupDelaySeconds;
      if (updates.callFilterMode !== undefined) payload.callFilterMode = updates.callFilterMode;
      if (updates.vipExcludedNumbers !== undefined)
        payload.vipExcludedNumbers = updates.vipExcludedNumbers;
      if (updates.companionPackage !== undefined)
        payload.companionPackage = updates.companionPackage;
      if (updates.pairingToken !== undefined) payload.pairingToken = updates.pairingToken;
      if (updates.whitelistedPackages !== undefined)
        payload.whitelistedPackages = updates.whitelistedPackages;

      const res = await AndroidAutomation.updateAutoPilotConfig(payload);
      if (res && res.success !== false) {
        return loadAutoPilotState();
      }
    } catch {
      // fall through to local persistence
    }
  }

  const current = await loadAutoPilotState();
  const shouldClearOverride =
    updates.autoPilotEnabled === false && updates.callAssistantEnabled === false;

  const merged: Record<string, unknown> = {
    ...current,
    ...updates,
    voiceOverrideActive: shouldClearOverride ? false : current.voiceOverrideActive,
    voiceOverrideReason: shouldClearOverride ? '' : current.voiceOverrideReason,
  };
  if (typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(STORAGE_AUTOPILOT_CONFIG_KEY, JSON.stringify(merged));
    } catch {
      // ignore
    }
  }
  return loadAutoPilotState();
}

export function detectAutoPilotVoiceOverrideIntent(
  rawUtterance: string
): { matched: boolean; activate: boolean; reason: string } | null {
  const text = (rawUtterance || '').trim();
  if (!text) return null;
  const lower = text.toLowerCase();

  const stopPhrases = [
    'stop auto-pilot',
    'stop autopilot',
    'deactivate auto-pilot',
    'deactivate autopilot',
    'turn off auto-pilot',
    'turn off autopilot',
    'disable auto-pilot',
    'disable autopilot',
    'autopilot off',
    'auto-pilot off',
    'ऑटो पायलट बंद',
    'ऑटो-पायलट बंद',
    'ऑटो रिप्लाई बंद',
    'खुद रिप्लाई मत करना',
    'khud reply mat karna',
  ];
  if (stopPhrases.some((p) => lower.includes(p))) {
    return { matched: true, activate: false, reason: `Deactivated by voice: "${text}"` };
  }

  const activatePhrases = [
    'activate auto-pilot',
    'activate autopilot',
    'turn on auto-pilot',
    'turn on autopilot',
    'enable auto-pilot',
    'enable autopilot',
    'start auto-pilot',
    'start autopilot',
    'auto pilot on',
    'autopilot on',
    'ऑटो पायलट चालू',
    'ऑटो-पायलट चालू',
    'खुद देख के रिप्लाई',
    'खुद देखकर रिप्लाई',
    'तुम खुद रिप्लाई कर देना',
    'तुम खुद हैंडल कर लेना',
    'khud dekh ke reply',
    'khud handle kar lena',
    'handle my calls and messages',
    'auto reply to all messages and calls',
  ];
  if (activatePhrases.some((p) => lower.includes(p))) {
    return { matched: true, activate: true, reason: `Activated by voice: "${text}"` };
  }

  const hasMsgOrCall =
    lower.includes('मैसेज') ||
    lower.includes('कॉल') ||
    lower.includes('message') ||
    lower.includes('call');
  const hasAutoVerb =
    lower.includes('खुद') ||
    lower.includes('khud') ||
    lower.includes('auto') ||
    lower.includes('संभाल') ||
    lower.includes('sambhal');
  const hasReplyOrAnswer =
    lower.includes('रिप्लाई') ||
    lower.includes('reply') ||
    lower.includes('जवाब') ||
    lower.includes('उठा') ||
    lower.includes('handle');

  if (hasMsgOrCall && hasAutoVerb && hasReplyOrAnswer) {
    return { matched: true, activate: true, reason: `Activated by voice: "${text}"` };
  }
  return null;
}

export async function evaluateVoiceOverrideCommand(options: {
  utterance?: string;
  active?: boolean;
  reason?: string;
}): Promise<{
  matched: boolean;
  active: boolean;
  spokenConfirmation: string;
  config: AutoPilotConfigState;
}> {
  if (isNativeApp()) {
    try {
      const res = await AndroidAutomation.evaluateVoiceOverride(options);
      if (res && res.success !== false) {
        const overrideState = (res.overrideState || {}) as Record<string, unknown>;
        const cfg = await loadAutoPilotState();
        return {
          matched: Boolean(res.matched),
          active: cfg.voiceOverrideActive,
          spokenConfirmation: String(overrideState.spokenConfirmation || ''),
          config: cfg,
        };
      }
    } catch {
      // fall through
    }
  }

  const current = await loadAutoPilotState();
  let targetActive: boolean | null =
    typeof options.active === 'boolean' ? options.active : null;
  let targetReason = options.reason || 'Voice Command Override';

  if (targetActive === null && options.utterance) {
    const intent = detectAutoPilotVoiceOverrideIntent(options.utterance);
    if (intent) {
      targetActive = intent.activate;
      targetReason = intent.reason;
    }
  }

  if (targetActive === null) {
    return {
      matched: false,
      active: current.voiceOverrideActive,
      spokenConfirmation: '',
      config: current,
    };
  }

  const merged: Record<string, unknown> = {
    ...current,
    voiceOverrideActive: targetActive,
    voiceOverrideReason: targetActive ? targetReason : '',
    voiceOverrideUpdatedAtMs: Date.now(),
  };

  if (typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(STORAGE_AUTOPILOT_CONFIG_KEY, JSON.stringify(merged));
    } catch {
      // ignore
    }
  }

  const updated = await loadAutoPilotState();
  const hiTitle = formatHindiUserTitle(updated.userName, updated.userHonorific);
  const confirmation = targetActive
    ? `जी ${hiTitle}, ऑटो-पायलट वॉयस ओवरराइड एक्टिवेट हो गया है। अब जो भी मैसेज या कॉल आएगा, मैं खुद देख कर संभाल लूँगा।`
    : `जी ${hiTitle}, ऑटो-पायलट वॉयस ओवरराइड बंद कर दिया गया है।`;

  return {
    matched: true,
    active: targetActive,
    spokenConfirmation: confirmation,
    config: updated,
  };
}

export async function controlCallRecordingPlayback(
  action: string,
  recordingId?: number,
  options?: {
    seekSec?: number;
    speed?: number;
    useSpeaker?: boolean;
  }
): Promise<CallBriefingQueueState> {
  if (isNativeApp()) {
    try {
      const res = await JarvisPhoneBridge.controlVaultPlayback({
        action,
        ...(recordingId ? { recordingId } : {}),
        ...(typeof options?.seekSec === 'number' ? { seekSec: options.seekSec } : {}),
        ...(typeof options?.speed === 'number' ? { speed: options.speed } : {}),
        ...(typeof options?.useSpeaker === 'boolean' ? { useSpeaker: options.useSpeaker } : {}),
      });
      if (res && res.success !== false) {
        const refreshed = await loadAutoPilotState();
        if (refreshed.briefing) return refreshed.briefing;
      }
    } catch {
      try {
        const fallbackRes = await AndroidAutomation.controlCallRecordingPlayback({
          action,
          recordingId,
          ...(typeof options?.seekSec === 'number' ? { seekSec: options.seekSec } : {}),
          ...(typeof options?.speed === 'number' ? { speed: options.speed } : {}),
          ...(typeof options?.useSpeaker === 'boolean' ? { useSpeaker: options.useSpeaker } : {}),
        });
        if (fallbackRes && fallbackRes.success !== false) {
          const refreshed = await loadAutoPilotState();
          if (refreshed.briefing) return refreshed.briefing;
        }
      } catch {
        // fall through
      }
    }
  }

  const cleanAction = (action || 'play').trim().toLowerCase();
  let calls = loadFallbackLocalRecordings();

  if (cleanAction === 'delete' && recordingId) {
    calls = calls.filter((c) => c.id !== recordingId);
    saveFallbackLocalRecordings(calls);
  } else if (cleanAction === 'mark_briefed') {
    calls = calls.map((c) =>
      !recordingId || c.id === recordingId ? { ...c, isBriefed: true } : c
    );
    saveFallbackLocalRecordings(calls);
  } else if (cleanAction === 'play' || cleanAction === 'replay') {
    const target = recordingId
      ? calls.find((c) => c.id === recordingId)
      : calls.find((c) => !c.isBriefed) || calls[0];
    if (target) {
      calls = calls.map((c) => (c.id === target.id ? { ...c, isBriefed: true } : c));
      saveFallbackLocalRecordings(calls);
    }
  }

  const state = await loadAutoPilotState();
  return (
    state.briefing || {
      unbriefedCount: 0,
      activeRecordingId: recordingId || 0,
      isPlaying: cleanAction === 'play' || cleanAction === 'resume' || cleanAction === 'replay',
      isPaused: cleanAction === 'pause',
      currentPositionSec: 0,
      totalDurationSec: 0,
      playbackSpeed: options?.speed || 1,
      outputRouteSpeaker: options?.useSpeaker ?? true,
      proactivePromptText: '',
      unbriefedCalls: [],
      recentCalls: calls,
    }
  );
}

export async function fetchCallRecordingAudioData(
  recordingId?: number,
  filePath?: string,
  contentUri?: string
): Promise<{ ok: boolean; audioBase64?: string; mimeType?: string; message?: string }> {
  if (!isNativeApp()) {
    return { ok: false, message: 'Audio data lookup is available on Android device.' };
  }
  try {
    const bridgeRes = await JarvisPhoneBridge.getRecordingAudioBase64({
      ...(recordingId ? { recordingId } : {}),
      ...(contentUri ? { contentUri } : {}),
      ...(filePath ? { filePath } : {}),
    });
    if (bridgeRes && bridgeRes.success && bridgeRes.audioBase64) {
      return {
        ok: true,
        audioBase64: bridgeRes.audioBase64,
        mimeType: bridgeRes.mimeType || 'audio/wav',
      };
    }
  } catch {
    // fall through to AndroidAutomation.getCallRecordingAudioData
  }
  try {
    const res = await AndroidAutomation.getCallRecordingAudioData({
      ...(recordingId ? { recordingId } : {}),
      ...(filePath ? { filePath } : {}),
      ...(contentUri ? { contentUri } : {}),
    });
    if (res && res.success && res.audioBase64) {
      return {
        ok: true,
        audioBase64: res.audioBase64,
        mimeType: res.mimeType || 'audio/wav',
      };
    }
    return { ok: false, message: res?.message || 'Recording audio unavailable.' };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : 'Unable to read call recording audio.',
    };
  }
}

export async function shareCallRecording(recordingId: number): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await JarvisPhoneBridge.shareRecording({ recordingId });
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

function parseRawBridgeStatus(
  raw: Record<string, unknown>,
  fallbackCompanionPackage = 'com.rupam.jarvis.phone',
  fallbackPairingToken = 'JARVIS_RUPAM_BRIDGE_2026'
): JarvisPhoneBridgeStatus {
  const statusRaw = String(raw.status || 'DISCONNECTED');
  const status: JarvisPhoneBridgeStatus['status'] =
    statusRaw === 'CONNECTED' || statusRaw === 'APP_NOT_INSTALLED' || statusRaw === 'AUTH_FAILED'
      ? statusRaw
      : 'DISCONNECTED';
  const aiReadinessRaw = (raw.aiReadiness || {}) as Record<string, unknown>;
  return {
    status,
    installed: Boolean(raw.installed ?? raw.appInstalled),
    connected: Boolean(raw.connected),
    companionPackage: String(raw.companionPackage || fallbackCompanionPackage || 'com.rupam.jarvis.phone'),
    pairingToken: String(raw.pairingToken || fallbackPairingToken || 'JARVIS_RUPAM_BRIDGE_2026'),
    lastError: String(raw.lastError || ''),
    requiresDefaultDialerRole: Boolean(raw.requiresDefaultDialerRole),
    aiReadiness: {
      isAiReady: Boolean(aiReadinessRaw.isAiReady ?? aiReadinessRaw.ready),
      autonomousCallModeEnabled: Boolean(aiReadinessRaw.autonomousCallModeEnabled),
      hasInternet: Boolean(aiReadinessRaw.hasInternet ?? aiReadinessRaw.hasActiveInternet ?? true),
      hasValidGeminiKey: Boolean(aiReadinessRaw.hasValidGeminiKey),
      inHttp429Cooldown: Boolean(aiReadinessRaw.inHttp429Cooldown),
      cooldownRemainingSec: Number(aiReadinessRaw.cooldownRemainingSec || 0),
      reason: String(aiReadinessRaw.reason || 'ready'),
    },
  };
}

export async function getJarvisPhoneBridgeStatus(): Promise<JarvisPhoneBridgeStatus> {
  const cfg = await loadAutoPilotState();
  if (!isNativeApp()) {
    return {
      status: 'DISCONNECTED',
      installed: false,
      connected: false,
      companionPackage: cfg.companionPackage || 'com.rupam.jarvis.phone',
      pairingToken: cfg.pairingToken || 'JARVIS_RUPAM_BRIDGE_2026',
      lastError: 'Native Android APK required for AIDL IPC binding.',
      aiReadiness: {
        isAiReady: cfg.effectiveCallAssistantActive,
        autonomousCallModeEnabled: cfg.effectiveCallAssistantActive,
        hasInternet: typeof navigator !== 'undefined' ? navigator.onLine : true,
        hasValidGeminiKey: Boolean(getCustomApiKey()),
        inHttp429Cooldown: false,
        cooldownRemainingSec: 0,
        reason: cfg.effectiveCallAssistantActive ? 'ready' : 'autonomous_call_mode_disabled',
      },
    };
  }
  try {
    const raw = await JarvisPhoneBridge.getBridgeStatus();
    return parseRawBridgeStatus(raw, cfg.companionPackage, cfg.pairingToken);
  } catch (err) {
    return {
      status: 'DISCONNECTED',
      installed: false,
      connected: false,
      companionPackage: cfg.companionPackage || 'com.rupam.jarvis.phone',
      pairingToken: cfg.pairingToken || 'JARVIS_RUPAM_BRIDGE_2026',
      lastError: err instanceof Error ? err.message : 'Bridge status unavailable.',
    };
  }
}

const bridgeStatusSubscribers = new Set<(status: JarvisPhoneBridgeStatus) => void>();
const bridgeRecordingSavedSubscribers = new Set<(recording: Record<string, unknown>) => void>();
const bridgeUserTakeoverSubscribers = new Set<(event: JarvisPhoneUserTakeoverEvent) => void>();
const bridgeAiHandoverSubscribers = new Set<(event: JarvisPhoneAiHandoverEvent) => void>();

export function subscribeJarvisPhoneBridgeStatus(
  onStatus: (status: JarvisPhoneBridgeStatus) => void
): () => void {
  bridgeStatusSubscribers.add(onStatus);
  void ensureNativeCallEventBridgeAttached();
  return () => {
    bridgeStatusSubscribers.delete(onStatus);
    maybeDetachNativeCallEventBridge();
  };
}

export function subscribeJarvisPhoneRecordingSaved(
  onRecordingSaved: (recording: Record<string, unknown>) => void
): () => void {
  bridgeRecordingSavedSubscribers.add(onRecordingSaved);
  void ensureNativeCallEventBridgeAttached();
  return () => {
    bridgeRecordingSavedSubscribers.delete(onRecordingSaved);
    maybeDetachNativeCallEventBridge();
  };
}

export function subscribeJarvisPhoneUserTakeover(
  onTakeover: (event: JarvisPhoneUserTakeoverEvent) => void
): () => void {
  bridgeUserTakeoverSubscribers.add(onTakeover);
  void ensureNativeCallEventBridgeAttached();
  return () => {
    bridgeUserTakeoverSubscribers.delete(onTakeover);
    maybeDetachNativeCallEventBridge();
  };
}

export function subscribeJarvisPhoneAiHandover(
  onHandover: (event: JarvisPhoneAiHandoverEvent) => void
): () => void {
  bridgeAiHandoverSubscribers.add(onHandover);
  void ensureNativeCallEventBridgeAttached();
  return () => {
    bridgeAiHandoverSubscribers.delete(onHandover);
    maybeDetachNativeCallEventBridge();
  };
}

export async function reconnectJarvisPhoneBridge(): Promise<JarvisPhoneBridgeStatus> {
  if (isNativeApp()) {
    try {
      await JarvisPhoneBridge.reconnectBridge();
    } catch {
      // fall through
    }
  }
  return getJarvisPhoneBridgeStatus();
}

export async function openJarvisPhoneCompanionApp(): Promise<{
  success: boolean;
  message: string;
}> {
  if (!isNativeApp()) {
    return {
      success: false,
      message: 'JARVIS Phone companion app runs on your Android device.',
    };
  }
  try {
    const res = await JarvisPhoneBridge.openJarvisPhoneApp();
    return {
      success: Boolean(res?.success),
      message: String(res?.message || (res?.success ? 'Opened JARVIS Phone.' : 'JARVIS Phone is not installed.')),
    };
  } catch (err) {
    return {
      success: false,
      message: err instanceof Error ? err.message : 'Unable to open JARVIS Phone.',
    };
  }
}

export async function syncCallRecordingsFromBridge(): Promise<CallBriefingQueueState | null> {
  if (!isNativeApp()) return null;
  try {
    const res = await JarvisPhoneBridge.getRecordings();
    if (res && res.success !== false) {
      const refreshed = await loadAutoPilotState();
      return refreshed.briefing || null;
    }
  } catch {
    // ignore
  }
  return null;
}

export function recordSimulatedAutonomousCallForTesting(
  item: Omit<CallRecordingBriefingItem, 'id'>
): CallRecordingBriefingItem {
  const existing = loadFallbackLocalRecordings();
  const created: CallRecordingBriefingItem = {
    ...item,
    id: Date.now() + Math.floor(Math.random() * 1000),
  };
  saveFallbackLocalRecordings([created, ...existing]);
  return created;
}

export async function openOemPermissionScreen(screenKey: string): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openOemPermissionScreen({ screenKey });
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

export async function runCallVoiceSelfTest(): Promise<CallVoiceSelfTestResult> {
  if (!isNativeApp()) {
    return {
      ok: false,
      playedAudio: false,
      source: 'web',
      voiceName: 'Puck',
      hasCustomApiKey: Boolean(getCustomApiKey()),
      serverBaseUrl: DEFAULT_NATIVE_BACKEND_URL,
      bridgeConnected: false,
      message: 'Live call voice & speakerphone test runs on the Android app.',
    };
  }
  await syncNativeCloudRuntimeConfig();
  try {
    const res = await JarvisPhoneBridge.verifyVoiceAndSpeakerphone();
    return {
      ok: Boolean(res?.ok ?? res?.success),
      playedAudio: Boolean(res?.playedAudio),
      source: String(res?.source || ''),
      voiceName: String(res?.voiceName || 'Puck'),
      hasCustomApiKey: Boolean(res?.hasCustomApiKey),
      serverBaseUrl: String(res?.serverBaseUrl || DEFAULT_NATIVE_BACKEND_URL),
      bridgeConnected: Boolean(res?.bridgeConnected),
      speakerphoneActive: Boolean(res?.speakerphoneActive),
      audioModeInCommunication: Boolean(res?.audioModeInCommunication),
      message: String(res?.message || 'Voice & speakerphone check completed.'),
    };
  } catch {
    try {
      const res = await AndroidAutomation.runCallVoiceSelfTest();
      return {
        ok: Boolean(res?.ok ?? res?.success),
        playedAudio: Boolean(res?.playedAudio),
        source: String(res?.source || ''),
        voiceName: String(res?.voiceName || 'Puck'),
        hasCustomApiKey: Boolean(res?.hasCustomApiKey),
        serverBaseUrl: String(res?.serverBaseUrl || DEFAULT_NATIVE_BACKEND_URL),
        bridgeConnected: Boolean(res?.bridgeConnected),
        message: String(res?.message || 'Voice check completed.'),
      };
    } catch (err) {
      return {
        ok: false,
        playedAudio: false,
        source: '',
        voiceName: 'Puck',
        hasCustomApiKey: Boolean(getCustomApiKey()),
        serverBaseUrl: DEFAULT_NATIVE_BACKEND_URL,
        bridgeConnected: false,
        message: err instanceof Error ? err.message : 'Unable to run native voice check.',
      };
    }
  }
}

export async function openNativeAutoPilotSettingsScreen(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AndroidAutomation.openNativeAutoPilotSettings();
    return Boolean(res?.success);
  } catch {
    return false;
  }
}

const STORAGE_AUTONOMOUS_MESSAGES_KEY = 'jarvis_autonomous_messages_feed_v1';

function hydrateAutonomousMessageItem(raw: Record<string, unknown>): AutonomousMessageEventItem {
  const rawStatus = String(raw.status || 'received');
  const status: AutonomousMessageEventItem['status'] =
    rawStatus === 'queued_draft' ||
    rawStatus === 'auto_sent' ||
    rawStatus === 'approved_sent' ||
    rawStatus === 'skipped' ||
    rawStatus === 'failed'
      ? rawStatus
      : 'received';
  const rawUrgency = String(raw.urgency || 'normal').toLowerCase();
  const urgency: AutonomousMessageEventItem['urgency'] =
    rawUrgency === 'urgent' || rawUrgency === 'low' ? rawUrgency : 'normal';
  const rawRel = String(raw.relationship || 'unknown').toLowerCase();
  const relationship: AutonomousMessageEventItem['relationship'] =
    rawRel === 'friend' || rawRel === 'family' || rawRel === 'work' ? rawRel : 'unknown';
  const rawLang = String(raw.language || 'hinglish').toLowerCase();
  const language: AutonomousMessageEventItem['language'] =
    rawLang.includes('beng') ? 'benglish' : rawLang.includes('eng') ? 'english' : 'hinglish';

  return {
    key: String(raw.key || ''),
    packageName: String(raw.packageName || ''),
    appLabel: String(raw.appLabel || raw.packageName || 'Messaging'),
    senderName: String(raw.senderName || 'Contact'),
    messageText: String(raw.messageText || ''),
    timestampMs: Number(raw.timestampMs || Date.now()),
    hasDirectRemoteReply: Boolean(raw.hasDirectRemoteReply),
    autoReplied: Boolean(raw.autoReplied),
    generatedReply: String(raw.generatedReply || ''),
    status,
    intent: String(raw.intent || ''),
    urgency,
    relationship,
    language,
    skipReason: String(raw.skipReason || ''),
  };
}

export async function getAutonomousMessagesFeed(): Promise<{
  listenerConnected: boolean;
  messages: AutonomousMessageEventItem[];
}> {
  if (isNativeApp()) {
    try {
      const res = await AndroidAutomation.getAutonomousMessagesFeed();
      if (res && res.success !== false && Array.isArray(res.messages)) {
        return {
          listenerConnected: Boolean(res.listenerConnected),
          messages: res.messages.map((m) => hydrateAutonomousMessageItem(m || {})),
        };
      }
    } catch {
      // fall through
    }
  }
  if (typeof localStorage !== 'undefined') {
    try {
      const raw = localStorage.getItem(STORAGE_AUTONOMOUS_MESSAGES_KEY);
      if (raw) {
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed)) {
          return {
            listenerConnected: false,
            messages: parsed.map((m) =>
              hydrateAutonomousMessageItem((m || {}) as Record<string, unknown>)
            ),
          };
        }
      }
    } catch {
      // ignore
    }
  }
  return { listenerConnected: false, messages: [] };
}

export async function sendAutonomousMessageDraft(
  key: string,
  replyText?: string
): Promise<{ success: boolean; message: string }> {
  if (isNativeApp()) {
    try {
      const res = await AndroidAutomation.sendAutonomousMessageDraft({
        key,
        ...(replyText !== undefined ? { replyText } : {}),
      });
      return {
        success: Boolean(res?.success),
        message: String(res?.message || (res?.success ? 'Reply dispatched.' : 'Failed sending reply.')),
      };
    } catch (err) {
      return {
        success: false,
        message: err instanceof Error ? err.message : 'Unable to send draft.',
      };
    }
  }
  return {
    success: false,
    message: 'Background reply dispatch requires the JARVIS Android app.',
  };
}

export async function dismissAutonomousMessageDraft(
  key: string
): Promise<{ success: boolean; message: string }> {
  if (isNativeApp()) {
    try {
      const res = await AndroidAutomation.dismissAutonomousMessageDraft({ key });
      return {
        success: Boolean(res?.success),
        message: String(res?.message || 'Draft dismissed.'),
      };
    } catch {
      return { success: false, message: 'Unable to dismiss draft.' };
    }
  }
  return { success: true, message: 'Dismissed.' };
}

export function subscribeAutonomousMessages(
  onMessage: (item: AutonomousMessageEventItem) => void
): () => void {
  if (!isNativeApp()) return () => {};
  let removed = false;
  let handle: { remove: () => Promise<void> } | null = null;
  void AndroidAutomation.addListener('jarvisIncomingChatMessage', (ev) => {
    if (!removed && ev) {
      onMessage(hydrateAutonomousMessageItem(ev));
    }
  })
    .then((h) => {
      if (removed) {
        void h.remove().catch(() => {});
      } else {
        handle = h;
      }
    })
    .catch(() => {});
  return () => {
    removed = true;
    if (handle) {
      void handle.remove().catch(() => {});
      handle = null;
    }
  };
}

// =============================================================================
// Autonomous Bidirectional AI Calling & Pre-Call Geo-Location Language Engine
// =============================================================================

const STORAGE_CONTACT_LANG_MEMORY_KEY = 'jarvis_contact_language_memory_v2';
const STORAGE_LIVE_CALL_RUNTIME_KEY = 'jarvis_live_call_runtime_v2';

const liveCallSubscribers = new Set<(state: AutonomousCallRuntimeSnapshot) => void>();
const nativeCallEndedSubscribers = new Set<() => void>();
let nativeCallEventHandles: Array<{ remove: () => Promise<void> }> | null = null;
let nativeCallEventAttachPending = false;
let outboundRingTimeoutHandle: ReturnType<typeof setTimeout> | null = null;

const LANGUAGE_LABELS_BY_CODE: Record<string, string> = {
  'bn-IN': 'Bengali (বাংলা)',
  'hi-IN': 'Hindi (हिन्दी)',
  'mr-IN': 'Marathi (मराठी)',
  'gu-IN': 'Gujarati (ગુજરાતી)',
  'pa-IN': 'Punjabi (ਪੰਜਾਬੀ)',
  'ta-IN': 'Tamil (தமிழ்)',
  'kn-IN': 'Kannada (ಕನ್ನಡ)',
  'ml-IN': 'Malayalam (മലയാളം)',
  'te-IN': 'Telugu (తెలుగు)',
  'or-IN': 'Odia (ଓଡ଼ିଆ)',
  'as-IN': 'Assamese (অসমীয়া)',
  'en-IN': 'English (India)',
  'en-US': 'English (Global)',
};

export function getRegionalLanguageLabel(code: string): string {
  return LANGUAGE_LABELS_BY_CODE[code] || LANGUAGE_LABELS_BY_CODE['hi-IN'];
}

export function normalizeCanonicalPhone(rawPhone: string): string {
  const digits = (rawPhone || '').replace(/[^0-9]/g, '');
  if (digits.length >= 10) {
    return digits.slice(-10);
  }
  return digits;
}

export function loadContactLanguageMemories(): ContactLanguageMemoryItem[] {
  if (typeof localStorage === 'undefined') return [];
  try {
    const raw = localStorage.getItem(STORAGE_CONTACT_LANG_MEMORY_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? (parsed as ContactLanguageMemoryItem[]) : [];
  } catch {
    return [];
  }
}

export function saveContactLanguageMemory(item: {
  phoneNumber: string;
  contactName?: string;
  preferredLanguage: string;
  telecomCircle?: string;
  lastUsedSimSlot?: number;
}): ContactLanguageMemoryItem[] {
  const key = normalizeCanonicalPhone(item.phoneNumber);
  if (!key) return loadContactLanguageMemories();
  const existing = loadContactLanguageMemories();
  const prev = existing.find((m) => m.normalizedNumber === key);
  const updatedItem: ContactLanguageMemoryItem = {
    normalizedNumber: key,
    contactName: item.contactName || prev?.contactName || '',
    preferredLanguage: item.preferredLanguage,
    telecomCircle: item.telecomCircle || prev?.telecomCircle || 'India',
    lastUsedSimSlot: item.lastUsedSimSlot ?? prev?.lastUsedSimSlot ?? 1,
    updatedAtMs: Date.now(),
  };
  const next = [updatedItem, ...existing.filter((m) => m.normalizedNumber !== key)];
  if (typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(STORAGE_CONTACT_LANG_MEMORY_KEY, JSON.stringify(next));
    } catch {
      // ignore
    }
  }
  return next;
}

const INDIAN_MOBILE_PREFIX_TO_CIRCLE: Record<string, { circle: string; lang: string; bilingual: boolean }> = {
  // West Bengal & Kolkata -> Bengali (bn-IN)
  '9830': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9831': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9832': { circle: 'West Bengal', lang: 'bn-IN', bilingual: false },
  '9836': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9874': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9903': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9433': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9434': { circle: 'West Bengal', lang: 'bn-IN', bilingual: false },
  '9007': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9051': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9163': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9330': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9331': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9674': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '9748': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '8910': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '8017': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '7003': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '6290': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  '6291': { circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  // Maharashtra & Mumbai -> Bilingual circle (defaults to Hindi hi-IN unless contact prefers Marathi mr-IN)
  '9820': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  '9821': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  '9822': { circle: 'Maharashtra', lang: 'hi-IN', bilingual: true },
  '9823': { circle: 'Maharashtra', lang: 'hi-IN', bilingual: true },
  '9867': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  '9869': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  '9920': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  '9422': { circle: 'Maharashtra', lang: 'hi-IN', bilingual: true },
  '9004': { circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  // Tamil Nadu / Chennai -> Tamil (ta-IN)
  '9840': { circle: 'Tamil Nadu / Chennai', lang: 'ta-IN', bilingual: false },
  '9841': { circle: 'Tamil Nadu / Chennai', lang: 'ta-IN', bilingual: false },
  '9842': { circle: 'Tamil Nadu', lang: 'ta-IN', bilingual: false },
  '9843': { circle: 'Tamil Nadu', lang: 'ta-IN', bilingual: false },
  '9444': { circle: 'Tamil Nadu / Chennai', lang: 'ta-IN', bilingual: false },
  '9443': { circle: 'Tamil Nadu', lang: 'ta-IN', bilingual: false },
  // Karnataka / Bengaluru -> Kannada (kn-IN)
  '9844': { circle: 'Karnataka / Bengaluru', lang: 'kn-IN', bilingual: false },
  '9845': { circle: 'Karnataka / Bengaluru', lang: 'kn-IN', bilingual: false },
  '9880': { circle: 'Karnataka / Bengaluru', lang: 'kn-IN', bilingual: false },
  '9448': { circle: 'Karnataka', lang: 'kn-IN', bilingual: false },
  // Andhra Pradesh / Telangana -> Telugu (te-IN)
  '9848': { circle: 'Andhra Pradesh / Telangana', lang: 'te-IN', bilingual: false },
  '9849': { circle: 'Andhra Pradesh / Telangana', lang: 'te-IN', bilingual: false },
  '9440': { circle: 'Andhra Pradesh / Telangana', lang: 'te-IN', bilingual: false },
  '9000': { circle: 'Andhra Pradesh / Telangana', lang: 'te-IN', bilingual: false },
  // Kerala -> Malayalam (ml-IN)
  '9846': { circle: 'Kerala', lang: 'ml-IN', bilingual: false },
  '9847': { circle: 'Kerala', lang: 'ml-IN', bilingual: false },
  '9447': { circle: 'Kerala', lang: 'ml-IN', bilingual: false },
  // Gujarat -> Gujarati (gu-IN)
  '9824': { circle: 'Gujarat', lang: 'gu-IN', bilingual: false },
  '9825': { circle: 'Gujarat', lang: 'gu-IN', bilingual: false },
  '9879': { circle: 'Gujarat', lang: 'gu-IN', bilingual: false },
  '9426': { circle: 'Gujarat', lang: 'gu-IN', bilingual: false },
  // Punjab -> Punjabi (pa-IN)
  '9814': { circle: 'Punjab', lang: 'pa-IN', bilingual: false },
  '9815': { circle: 'Punjab', lang: 'pa-IN', bilingual: false },
  '9872': { circle: 'Punjab', lang: 'pa-IN', bilingual: false },
  '9417': { circle: 'Punjab', lang: 'pa-IN', bilingual: false },
  // Odisha -> Odia (or-IN)
  '9437': { circle: 'Odisha', lang: 'or-IN', bilingual: false },
  '9861': { circle: 'Odisha', lang: 'or-IN', bilingual: false },
  '9937': { circle: 'Odisha', lang: 'or-IN', bilingual: false },
  // Assam / North East -> Bilingual circle (defaults to Hindi hi-IN unless contact prefers Assamese/Bengali)
  '9435': { circle: 'Assam / North East', lang: 'hi-IN', bilingual: true },
  '9864': { circle: 'Assam / North East', lang: 'hi-IN', bilingual: true },
  // Delhi / NCR / North India -> Hindi (hi-IN)
  '9810': { circle: 'Delhi / NCR', lang: 'hi-IN', bilingual: false },
  '9811': { circle: 'Delhi / NCR', lang: 'hi-IN', bilingual: false },
  '9818': { circle: 'Delhi / NCR', lang: 'hi-IN', bilingual: false },
  '9868': { circle: 'Delhi / NCR', lang: 'hi-IN', bilingual: false },
};

const INDIAN_STD_PREFIX_TO_CIRCLE: Array<{
  std: string;
  circle: string;
  lang: string;
  bilingual: boolean;
}> = [
  { std: '33', circle: 'West Bengal / Kolkata', lang: 'bn-IN', bilingual: false },
  { std: '22', circle: 'Maharashtra / Mumbai', lang: 'hi-IN', bilingual: true },
  { std: '20', circle: 'Maharashtra / Pune', lang: 'hi-IN', bilingual: true },
  { std: '44', circle: 'Tamil Nadu / Chennai', lang: 'ta-IN', bilingual: false },
  { std: '80', circle: 'Karnataka / Bengaluru', lang: 'kn-IN', bilingual: false },
  { std: '40', circle: 'Telangana / Hyderabad', lang: 'te-IN', bilingual: false },
  { std: '79', circle: 'Gujarat / Ahmedabad', lang: 'gu-IN', bilingual: false },
  { std: '674', circle: 'Odisha / Bhubaneswar', lang: 'or-IN', bilingual: false },
  { std: '361', circle: 'Assam / Guwahati', lang: 'hi-IN', bilingual: true },
  { std: '11', circle: 'Delhi / NCR', lang: 'hi-IN', bilingual: false },
];

export function normalizeExplicitLanguageInput(raw?: string | null): string | null {
  if (!raw || !raw.trim()) return null;
  const lower = raw.trim().toLowerCase();
  if (lower.includes('bn') || lower.includes('bengali') || lower.includes('bangla') || lower.includes('বাংলা'))
    return 'bn-IN';
  if (lower.includes('hi') || lower.includes('hindi') || lower.includes('हिंदी') || lower.includes('हिन्दी'))
    return 'hi-IN';
  if (lower.includes('mr') || lower.includes('marathi') || lower.includes('मराठी')) return 'mr-IN';
  if (lower.includes('gu') || lower.includes('gujarati') || lower.includes('ગુજરાતી')) return 'gu-IN';
  if (lower.includes('pa') || lower.includes('punjabi') || lower.includes('ਪੰਜਾਬੀ')) return 'pa-IN';
  if (lower.includes('ta') || lower.includes('tamil') || lower.includes('தமிழ்')) return 'ta-IN';
  if (lower.includes('kn') || lower.includes('kannada') || lower.includes('ಕನ್ನಡ')) return 'kn-IN';
  if (lower.includes('ml') || lower.includes('malayalam') || lower.includes('മലയാളം')) return 'ml-IN';
  if (lower.includes('te') || lower.includes('telugu') || lower.includes('తెలుగు')) return 'te-IN';
  if (lower.includes('or') || lower.includes('odia') || lower.includes('oriya') || lower.includes('ଓଡ଼ିଆ'))
    return 'or-IN';
  if (lower.includes('as') || lower.includes('assamese') || lower.includes('অসমীয়া')) return 'as-IN';
  if (lower.includes('en-us') || lower.includes('american')) return 'en-US';
  if (lower.includes('en') || lower.includes('english') || lower.includes('इंग्लिश') || lower.includes('ইংরেজি'))
    return 'en-IN';
  return null;
}

/**
 * Strictly executes BEFORE STATE_ACTIVE (during RINGING for Inbound or before DIALING for Outbound).
 * Implements the 3-tier Pre-Call Language Priority Hierarchy:
 *   1. Explicit User Override
 *   2. Learned Contact Preference (Caller Intelligence DB)
 *   3. Indian Telecom Circle / Geo-Location Auto-Mapping (with bilingual circle Hindi default)
 */
export async function resolvePreCallRegionAndLanguage(
  phoneNumber: string,
  explicitLanguageOverride?: string | null
): Promise<PreCallGeoLanguageResolution> {
  if (isNativeApp()) {
    try {
      const nativeRes = (await AndroidAutomation.resolvePreCallLanguage({
        phoneNumber,
        ...(explicitLanguageOverride ? { explicitLanguage: explicitLanguageOverride } : {}),
      })) as Record<string, unknown>;
      const resolvedLang = String(
        nativeRes?.resolvedLanguageCode || nativeRes?.languageCode || ''
      ).trim();
      if (nativeRes && nativeRes.success !== false && resolvedLang) {
        const circleStr = String(nativeRes.telecomCircle || 'India');
        const lowerCircle = circleStr.toLowerCase();
        const bilingual =
          typeof nativeRes.isBilingualCircle === 'boolean'
            ? nativeRes.isBilingualCircle
            : lowerCircle.includes('maharashtra') ||
              lowerCircle.includes('mumbai') ||
              lowerCircle.includes('pune') ||
              lowerCircle.includes('assam') ||
              lowerCircle.includes('north east');
        return {
          normalizedNumber: String(nativeRes.normalizedNumber || phoneNumber),
          countryIso: String(nativeRes.countryIso || 'IN'),
          telecomCircle: circleStr,
          resolvedLanguageCode: resolvedLang,
          languageLabel: String(
            nativeRes.languageLabel || getRegionalLanguageLabel(resolvedLang)
          ),
          resolutionSource:
            (nativeRes.resolutionSource as PreCallGeoLanguageResolution['resolutionSource']) ||
            'TELECOM_CIRCLE_GEO',
          isBilingualCircle: bilingual,
          preWarmedVoiceProfile: String(
            nativeRes.preWarmedVoiceProfile ||
              `jarvis-original-neural-${resolvedLang.toLowerCase()}`
          ),
        };
      }
    } catch {
      // fall through to offline lookup table
    }
  }

  const trimmed = (phoneNumber || '').trim();
  const digits = trimmed.replace(/[^0-9]/g, '');
  const hasExplicitLeadingZero = trimmed.startsWith('0') && !trimmed.startsWith('00');
  const isInternational =
    (trimmed.startsWith('+') && !trimmed.startsWith('+91')) ||
    (digits.length > 10 && !digits.startsWith('91') && !digits.startsWith('0'));

  let countryIso = 'IN';
  let national10 = digits.length >= 10 ? digits.slice(-10) : digits;
  let circle = 'India (National)';
  let geoLang = 'hi-IN';
  let bilingual = false;

  if (isInternational) {
    countryIso = trimmed.startsWith('+1') ? 'US' : 'INTL';
    circle = 'International';
    geoLang = 'en-US';
    bilingual = false;
  } else {
    if (digits.startsWith('0') && digits.length >= 10) {
      national10 = digits.replace(/^0+/, '');
    } else if (digits.startsWith('91') && digits.length === 12) {
      national10 = digits.slice(2);
    }

    const isTenDigitIndianMobile =
      !hasExplicitLeadingZero &&
      national10.length === 10 &&
      national10[0] >= '6' &&
      national10[0] <= '9';

    if (isTenDigitIndianMobile) {
      const prefix4 = national10.slice(0, 4);
      const mobileMatch = INDIAN_MOBILE_PREFIX_TO_CIRCLE[prefix4];
      if (mobileMatch) {
        circle = mobileMatch.circle;
        geoLang = mobileMatch.lang;
        bilingual = mobileMatch.bilingual;
      } else {
        // Strictly do NOT fall through to landline STD codes for 10-digit Indian mobile numbers!
        circle = 'North / Central India (Hindi Belt)';
        geoLang = 'hi-IN';
        bilingual = false;
      }
    } else {
      const stdMatch = INDIAN_STD_PREFIX_TO_CIRCLE.find((item) => national10.startsWith(item.std));
      if (stdMatch) {
        circle = stdMatch.circle;
        geoLang = stdMatch.lang;
        bilingual = stdMatch.bilingual;
      } else {
        circle = 'North / Central India (Hindi Belt)';
        geoLang = 'hi-IN';
        bilingual = false;
      }
    }
  }

  // Priority 1: Explicit User Override
  const cleanOverride = normalizeExplicitLanguageInput(explicitLanguageOverride);
  if (cleanOverride) {
    return {
      normalizedNumber: national10 || trimmed,
      countryIso,
      telecomCircle: circle,
      resolvedLanguageCode: cleanOverride,
      languageLabel: getRegionalLanguageLabel(cleanOverride),
      resolutionSource: 'EXPLICIT_OVERRIDE',
      isBilingualCircle: bilingual,
      preWarmedVoiceProfile: `jarvis-original-neural-${cleanOverride.toLowerCase()}`,
    };
  }

  // Priority 2: Learned Contact Preference from Contact Language Memory DB
  const memories = loadContactLanguageMemories();
  const learned = memories.find(
    (m) => m.normalizedNumber && m.normalizedNumber === normalizeCanonicalPhone(phoneNumber)
  );
  if (learned && learned.preferredLanguage) {
    return {
      normalizedNumber: national10 || trimmed,
      countryIso,
      telecomCircle: learned.telecomCircle || circle,
      resolvedLanguageCode: learned.preferredLanguage,
      languageLabel: getRegionalLanguageLabel(learned.preferredLanguage),
      resolutionSource: 'LEARNED_CONTACT_DB',
      isBilingualCircle: bilingual,
      preWarmedVoiceProfile: `jarvis-original-neural-${learned.preferredLanguage.toLowerCase()}`,
    };
  }

  // Priority 3: Telecom Circle / Region Auto-Mapping
  return {
    normalizedNumber: national10 || trimmed,
    countryIso,
    telecomCircle: circle,
    resolvedLanguageCode: geoLang,
    languageLabel: getRegionalLanguageLabel(geoLang),
    resolutionSource: 'TELECOM_CIRCLE_GEO',
    isBilingualCircle: bilingual,
    preWarmedVoiceProfile: `jarvis-original-neural-${geoLang.toLowerCase()}`,
  };
}

export function buildLocalizedInstantOpeningGreeting(options: {
  direction: 'INBOUND' | 'OUTBOUND';
  languageCode: string;
  userName?: string;
  userHonorific?: string;
  assistantName?: string;
  conversationGoal?: string;
}): string {
  const userName = (options.userName || 'Rupam').trim() || 'Rupam';
  const honorific = (options.userHonorific ?? 'Sir').trim();
  const assistant = (options.assistantName || 'JARVIS').trim() || 'JARVIS';
  const enTitle = formatEnglishUserTitle(userName, honorific);
  const hiTitle = formatHindiUserTitle(userName, honorific);
  const hiAssistant = assistant.toLowerCase() === 'jarvis' ? 'जार्विस' : assistant;
  const bnAssistant = assistant.toLowerCase() === 'jarvis' ? 'জার্ভিস' : assistant;
  const bnTitle =
    enTitle.toLowerCase() === 'rupam sir'
      ? 'রূপম স্যার'
      : enTitle.toLowerCase() === 'rupam'
        ? 'রূপম'
        : enTitle;
  const isOutbound = options.direction === 'OUTBOUND';
  const goal = (options.conversationGoal || '').trim();
  const code = (options.languageCode || 'hi-IN').toLowerCase();

  if (code.startsWith('bn')) {
    return isOutbound
      ? goal
        ? `নমস্কার, আমি ${bnAssistant} বলছি ${bnTitle}-এর পক্ষ থেকে। আপনার সাথে একটি বিষয়ে কথা বলার ছিল—${goal}।`
        : `নমস্কার, আমি ${bnAssistant} বলছি ${bnTitle}-এর পক্ষ থেকে। উনি আপনাকে কল করে কথা বলতে বলেছেন, বলুন কেমন আছেন?`
      : `নমস্কার, আমি ${bnAssistant} বলছি ${bnTitle}-এর পক্ষ থেকে। উনি এখন ব্যস্ত আছেন, বলুন আমি কীভাবে সাহায্য করতে পারি?`;
  }
  if (code.startsWith('mr')) {
    return isOutbound
      ? goal
        ? `नमस्कार, मी ${enTitle} यांच्या वतीने ${assistant} बोलत आहे. मला तुमच्याशी एका विषयावर बोलायचे होते: ${goal}.`
        : `नमस्कार, मी ${enTitle} यांच्या वतीने ${assistant} बोलत आहे. त्यांनी तुमच्याशी संवाद साधण्यासाठी कॉल करायला सांगितले आहे.`
      : `नमस्कार, मी ${enTitle} यांच्या वतीने ${assistant} बोलत आहे. ते सध्या व्यस्त आहेत, सांगा मी तुमची काय मदत करू शकतो?`;
  }
  if (code.startsWith('gu')) {
    return isOutbound
      ? goal
        ? `નમસ્તે, હું ${enTitle} તરફથી ${assistant} બોલું છું. મારે તમારી સાથે વાત કરવાની હતી: ${goal}.`
        : `નમસ્તે, હું ${enTitle} તરફથી ${assistant} બોલું છું. તેમણે આપની સાથે વાત કરવા માટે કોલ કરવા કહ્યું છે.`
      : `નમસ્તે, હું ${enTitle} તરફથી ${assistant} બોલું છું. તેઓ અત્યારે વ્યસ્ત છે, કહો હું આપની શું મદદ કરી શકું?`;
  }
  if (code.startsWith('pa')) {
    return isOutbound
      ? goal
        ? `ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਮੈਂ ${enTitle} ਵੱਲੋਂ ${assistant} ਬੋਲ ਰਿਹਾ ਹਾਂ। ਤੁਹਾਡੇ ਨਾਲ ਇੱਕ ਜ਼ਰੂਰੀ ਗੱਲ ਕਰਨੀ ਸੀ: ${goal}.`
        : `ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਮੈਂ ${enTitle} ਵੱਲੋਂ ${assistant} ਬੋਲ ਰਿਹਾ ਹਾਂ। ਉਨ੍ਹਾਂ ਨੇ ਤੁਹਾਡੇ ਨਾਲ ਗੱਲ ਕਰਨ ਲਈ ਕਾਲ ਕਰਨ ਨੂੰ ਕਿਹਾ ਹੈ।`
      : `ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਮੈਂ ${enTitle} ਵੱਲੋਂ ${assistant} ਬੋਲ ਰਿਹਾ ਹਾਂ। ਉਹ ਹੁਣੇ ਰੁੱਝੇ ਹੋਏ ਹਨ, ਦੱਸੋ ਮੈਂ ਤੁਹਾਡੀ ਕੀ ਮਦਦ ਕਰ ਸਕਦਾ ਹਾਂ?`;
  }
  if (code.startsWith('ta')) {
    return isOutbound
      ? goal
        ? `வணக்கம், நான் ${enTitle} சார்பாக ${assistant} பேசுகிறேன். உங்களிடம் ஒரு விஷயத்தைப் பற்றி பேச வேண்டும்: ${goal}.`
        : `வணக்கம், நான் ${enTitle} சார்பாக ${assistant} பேசுகிறேன். உங்களிடம் பேசச் சொல்லி அவர் என்னை அழைக்கச் சொன்னார்.`
      : `வணக்கம், நான் ${enTitle} சார்பாக ${assistant} பேசுகிறேன். அவர் இப்போது வேலையாக இருக்கிறார், நான் உங்களுக்கு எப்படி உதவ முடியும்?`;
  }
  if (code.startsWith('kn')) {
    return isOutbound
      ? goal
        ? `ನಮಸ್ಕಾರ, ನಾನು ${enTitle} ಅವರ ಪರವಾಗಿ ${assistant} ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ. ನಿಮ್ಮೊಂದಿಗೆ ಒಂದು ವಿಷಯದ ಬಗ್ಗೆ ಮಾತನಾಡಬೇಕಿತ್ತು: ${goal}.`
        : `ನಮಸ್ಕಾರ, ನಾನು ${enTitle} ಅವರ ಪರವಾಗಿ ${assistant} ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ. ನಿಮ್ಮೊಂದಿಗೆ ಮಾತನಾಡಲು ಅವರು ಕರೆ ಮಾಡಲು ತಿಳಿಸಿದ್ದಾರೆ.`
      : `ನಮಸ್ಕಾರ, ನಾನು ${enTitle} ಅವರ ಪರವಾಗಿ ${assistant} ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ. ಅವರು ಈಗ ಬ್ಯುಸಿಯಾಗಿದ್ದಾರೆ, ನಾನು ನಿಮಗೆ ಹೇಗೆ ಸಹಾಯ ಮಾಡಲಿ?`;
  }
  if (code.startsWith('ml')) {
    return isOutbound
      ? goal
        ? `നമസ്കാരം, ഞാൻ ${enTitle}-ന് വേണ്ടി ${assistant} ആണ് സംസാരിക്കുന്നത്. ഒരു കാര്യം സംസാരിക്കാനുണ്ടായിരുന്നു: ${goal}.`
        : `നമസ്കാരം, ഞാൻ ${enTitle}-ന് വേണ്ടി ${assistant} ആണ് സംസാരിക്കുന്നത്. താങ്കളോട് സംസാരിക്കാൻ അദ്ദേഹം എന്നെ ചുമതലപ്പെടുത്തിയിട്ടുണ്ട്.`
      : `നമസ്കാരം, ഞാൻ ${enTitle}-ന് വേണ്ടി ${assistant} ആണ് സംസാരിക്കുന്നത്. അദ്ദേഹം ഇപ്പോൾ തിരക്കിലാണ്, ഞാൻ എങ്ങനെ സഹായിക്കണം?`;
  }
  if (code.startsWith('te')) {
    return isOutbound
      ? goal
        ? `నమస్కారం, నేను ${enTitle} తరపున ${assistant} మాట్లాడుతున్నాను. మీతో ఒక విషయం గురించి మాట్లాడాలి: ${goal}.`
        : `నమస్కారం, నేను ${enTitle} తరపున ${assistant} మాట్లాడుతున్నాను. మీతో మాట్లాడమని వారు నాకు కాల్ చేయమన్నారు.`
      : `నమస్కారం, నేను ${enTitle} తరపున ${assistant} మాట్లాడుతున్నాను. ఆయన ప్రస్తుతం బిజీగా ఉన్నారు, నేను మీకు ఎలా సహాయం చేయగలను?`;
  }
  if (code.startsWith('or')) {
    return isOutbound
      ? goal
        ? `ନମସ୍କାର, ମୁଁ ${enTitle} ଙ୍କ ତରଫରୁ ${assistant} କହୁଛି। ଆପଣଙ୍କ ସହ ଏକ ବିଷୟରେ କଥା ହେବାର ଥିଲା: ${goal}.`
        : `ନମସ୍କାର, ମୁଁ ${enTitle} ଙ୍କ ତରଫରୁ ${assistant} କହୁଛି। ଆପଣଙ୍କ ସହ କଥା হওয়ার ପାଇଁ ସେ କଲ୍ କରିବାକୁ କହିଛନ୍ତି।`
      : `ନମସ୍କାର, ମୁଁ ${enTitle} ଙ୍କ ତରଫରୁ ${assistant} କହୁଛି। ସେ ବର୍ତ୍ତମାନ ବ୍ୟସ୍ତ ଅଛନ୍ତି, କୁହନ୍ତୁ ମୁଁ କିପରି ସାହାଯ୍ୟ କରିପାରିବି?`;
  }
  if (code.startsWith('as')) {
    return isOutbound
      ? goal
        ? `নমস্কাৰ, মই ${enTitle} ৰ ফালৰ পৰা ${assistant} কৈছোঁ। আপোনাৰ সৈতে এটা বিষয়ে কথা পাতিব লগা আছিল: ${goal}।`
        : `নমস্কাৰ, মই ${enTitle} ৰ ফালৰ পৰা ${assistant} কৈছোঁ। তেখেতে আপোনাৰ সৈতে কথা পাতিবলৈ মোক কল কৰিবলৈ কৈছে।`
      : `নমস্কাৰ, মই ${enTitle} ৰ ফালৰ পৰা ${assistant} কৈছোঁ। তেওঁ এতিয়া ব্যস্ত আছে, কওকচোন মই কেনেকৈ সহায় কৰিব পাৰোঁ?`;
  }
  if (code.startsWith('en')) {
    return isOutbound
      ? goal
        ? `Hello, this is ${assistant} calling on behalf of ${enTitle}. I wanted to speak with you regarding: ${goal}.`
        : `Hello, this is ${assistant} calling on behalf of ${enTitle}. They asked me to reach out and speak with you—how are you doing today?`
      : `Hello, this is ${assistant} speaking on behalf of ${enTitle}. They are currently busy, please tell me how I may help you?`;
  }
  // Default Hindi (hi-IN)
  return isOutbound
    ? goal
      ? `नमस्ते, मैं ${hiTitle} की तरफ से ${hiAssistant} बोल रहा हूँ। आपसे इस बारे में बात करनी थी: ${goal}।`
      : `नमस्ते, मैं ${hiTitle} की तरफ से ${hiAssistant} बोल रहा हूँ। उन्होंने आपको कॉल करके बात करने के लिए कहा था, बताइए आप कैसे हैं?`
    : `नमस्ते, मैं ${hiTitle} की तरफ से ${hiAssistant} बात कर रहा हूँ। वे अभी व्यस्त हैं, बताइए मैं आपकी क्या मदद कर सकता हूँ?`;
}

export function parseOutboundCallCommand(rawUtterance: string): ParsedOutboundCallCommand {
  const text = (rawUtterance || '').trim();
  if (!text) {
    return {
      isOutboundAiCall: false,
      targetContact: '',
      phoneNumber: '',
      conversationGoal: '',
    };
  }

  let explicitLanguageOverride: string | undefined;
  const langPatterns: Array<{ re: RegExp; code: string }> = [
    { re: /\b(?:in\s+bengali|in\s+bangla|bangla\s+te|বাংলায়|बंगाली\s+में)\b/i, code: 'bn-IN' },
    { re: /\b(?:in\s+hindi|hindi\s+mein|हिंदी\s+में|হিন্দিতে)\b/i, code: 'hi-IN' },
    { re: /\b(?:in\s+english|english\s+mein|इंग्लिश\s+में|अंग्रेजी\s+में|ইংরেজিতে)\b/i, code: 'en-IN' },
    { re: /\b(?:in\s+marathi|marathi\s+mein|मराठी\s+में|मराठीत)\b/i, code: 'mr-IN' },
    { re: /\b(?:in\s+tamil|tamil\s+mein|तमिल\s+में|தமிழில்)\b/i, code: 'ta-IN' },
    { re: /\b(?:in\s+telugu|telugu\s+mein|तेलुगु\s+में)\b/i, code: 'te-IN' },
    { re: /\b(?:in\s+gujarati|gujarati\s+mein|गुजराती\s+में)\b/i, code: 'gu-IN' },
    { re: /\b(?:in\s+punjabi|punjabi\s+mein|पंजाबी\s+में)\b/i, code: 'pa-IN' },
    { re: /\b(?:in\s+kannada|kannada\s+mein|कन्नड़\s+में)\b/i, code: 'kn-IN' },
    { re: /\b(?:in\s+malayalam|malayalam\s+mein|मलयालम\s+में)\b/i, code: 'ml-IN' },
    { re: /\b(?:in\s+odia|in\s+oriya|उड़िया\s+में)\b/i, code: 'or-IN' },
    { re: /\b(?:in\s+assamese|असमिया\s+में|অসমীয়াত)\b/i, code: 'as-IN' },
  ];
  for (const item of langPatterns) {
    if (item.re.test(text)) {
      explicitLanguageOverride = item.code;
      break;
    }
  }

  const textWithoutWake = text
    .replace(/^(?:hey\s+)?(?:jarvis|जार्विस|জার্ভিস)[,\s]+/i, '')
    .trim();

  // Ignore non-outbound call control commands (recording playback, call control, meta queries)
  if (
    /\b(?:play|pause|stop|replay|delete|end|cut|disconnect|hang\s*up|answer|pick\s*up|take\s*over|recording|missed\s+call|call\s+history|call\s+log|call\s+me\s+back)\b/i.test(
      textWithoutWake
    ) ||
    /(?:रिकॉर्डिंग|बंद\s*करो|काट\s*दो|उठाओ)/.test(textWithoutWake)
  ) {
    return {
      isOutboundAiCall: false,
      targetContact: '',
      phoneNumber: '',
      conversationGoal: '',
      explicitLanguageOverride,
    };
  }

  const enGoalMatch =
    /^(?:please\s+)?(?:call|phone|dial)\s+(.+?)\s+(?:and\s+)?(?:talk|speak|ask|tell|discuss|say)\s+(?:to\s+(?:him|her|them)\s+)?(?:about\s+|that\s+)?(.+)$/i.exec(
      textWithoutWake
    );
  const hiGoalMatch =
    /^(.+?)\s+को\s+(?:कॉल|फोन)\s+(?:करो|लगाओ|करके|लगाके)\s+(?:और\s+)?(.+?)(?:\s+के\s+बारे\s+में\s+बात\s+करो|\s+बात\s+करो|\s+बोलो|\s+बताओ|\s+पूछो)?$/i.exec(
      textWithoutWake
    );
  const hinglishGoalMatch =
    /^(.+?)\s+ko\s+(?:call|phone)\s+(?:karo|kar\s*do|lagao|laga\s*do|karke|lagake)\s+(?:aur\s+)?(.+?)(?:\s+ke\s+baare\s+mein\s+baat\s+karo|\s+baat\s+karo|\s+bolo|\s+batao|\s+pucho)?$/i.exec(
      textWithoutWake
    );
  const bnGoalMatch =
    /^(.+?)(?:-?কে|\s+কে|\s+ke)\s+(?:কল|ফোন|call|phone)\s+(?:করে|করো|kore|koro)\s+(.+?)(?:\s+নিয়ে\s+কথা\s+বলো|\s+কথা\s+বলো|\s+বলো|\s+bolo)?$/i.exec(
      textWithoutWake
    );

  // Direct voice call without explicit topic: "Call Rahul", "Rahul ko call karo", "Mom ko phone lagao", "রাহুলকে কল করো"
  const hiSimpleMatch =
    /^(.+?)\s+को\s+(?:कॉल|फोन)\s+(?:करो|कर\s*दो|लगाओ|लगा\s*दो|मिलाओ|करके\s+बात\s+करो)(?:\s+और\s+बात\s+करो)?$/i.exec(
      textWithoutWake
    );
  const hinglishSimpleMatch =
    /^(.+?)\s+ko\s+(?:call|phone)\s+(?:karo|kar\s*do|lagao|laga\s*do|milao|karke\s+baat\s+karo)(?:\s+aur\s+baat\s+karo)?$/i.exec(
      textWithoutWake
    );
  const bnSimpleMatch =
    /^(.+?)(?:-?কে|\s+কে|\s+ke)\s+(?:কল|ফোন|call|phone)\s+(?:করো|করে\s+কথা\s+বলো|লাগাও|koro|kore\s+kotha\s+bolo|lagao)$/i.exec(
      textWithoutWake
    );
  const enSimpleMatch =
    /^(?:please\s+)?(?:call|phone|dial)\s+(.+?)(?:\s+and\s+(?:talk|speak)(?:\s+to\s+(?:him|her|them))?)?$/i.exec(
      textWithoutWake
    );

  const goalMatch = enGoalMatch || hiGoalMatch || hinglishGoalMatch || bnGoalMatch;
  const simpleMatch = !goalMatch
    ? hiSimpleMatch || hinglishSimpleMatch || bnSimpleMatch || enSimpleMatch
    : null;

  const match = goalMatch || simpleMatch;
  if (!match) {
    return {
      isOutboundAiCall: false,
      targetContact: '',
      phoneNumber: '',
      conversationGoal: '',
      explicitLanguageOverride,
    };
  }

  const targetContact = (match[1] || '')
    .replace(/\b(?:in\s+(?:bengali|bangla|hindi|english|marathi|tamil|telugu|gujarati|punjabi|kannada|malayalam|odia|assamese))\b/gi, '')
    .replace(/^(?:my\s+|mere\s+|meri\s+)/i, '')
    .trim();
  const rawGoal = goalMatch
    ? (match[2] || '')
        .replace(/\b(?:in\s+(?:bengali|bangla|hindi|english|marathi|tamil|telugu|gujarati|punjabi|kannada|malayalam|odia|assamese))\b/gi, '')
        .replace(/^(?:talk|speak|baat\s+karo|kotha\s+bolo)$/i, '')
        .trim()
    : '';
  const digits = targetContact.replace(/[^0-9+]/g, '');
  const phoneNumber = digits.length >= 10 ? digits : '';

  // Reject vague pronouns and "call me <nickname>" phrasing when no specific contact/number was provided
  if (
    !targetContact ||
    /^(?:me|him|her|them|someone|anybody|anyone|back|it|this|that|us|you)$/i.test(targetContact) ||
    /^me\s+/i.test(targetContact)
  ) {
    return {
      isOutboundAiCall: false,
      targetContact: '',
      phoneNumber: '',
      conversationGoal: '',
      explicitLanguageOverride,
    };
  }

  return {
    isOutboundAiCall: Boolean(targetContact),
    targetContact,
    phoneNumber,
    conversationGoal: rawGoal,
    explicitLanguageOverride,
  };
}

export function detectCallerUtteranceLanguage(
  utterance: string,
  fallbackLanguage: string
): string {
  const text = (utterance || '').trim();
  if (!text) return fallbackLanguage;
  const lower = text.toLowerCase();

  // Check Assamese-specific letters & vocabulary before generic Bengali Unicode range
  if (
    text.includes('ৰ') ||
    text.includes('ৱ') ||
    lower.includes('মই') ||
    lower.includes('আপুনি') ||
    lower.includes('কওক') ||
    lower.includes('নমস্কাৰ') ||
    lower.includes('এতিয়া')
  ) {
    return 'as-IN';
  }

  // Check Marathi-specific vocabulary before generic Devanagari range
  if (
    lower.includes('आहे') ||
    lower.includes('तुम्ही') ||
    lower.includes('काय') ||
    lower.includes('मला') ||
    lower.includes('बोला') ||
    lower.includes('सांगा') ||
    lower.includes('उद्या') ||
    lower.includes('भेटू') ||
    lower.includes('lavkar') ||
    lower.includes('kasa ahes') ||
    lower.includes('kay challay')
  ) {
    return 'mr-IN';
  }

  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    if (code >= 0x0980 && code <= 0x09ff) return 'bn-IN';
    if (code >= 0x0900 && code <= 0x097f) return 'hi-IN';
    if (code >= 0x0b80 && code <= 0x0bff) return 'ta-IN';
    if (code >= 0x0c00 && code <= 0x0c7f) return 'te-IN';
    if (code >= 0x0a80 && code <= 0x0aff) return 'gu-IN';
    if (code >= 0x0a00 && code <= 0x0a7f) return 'pa-IN';
    if (code >= 0x0c80 && code <= 0x0cff) return 'kn-IN';
    if (code >= 0x0d00 && code <= 0x0d7f) return 'ml-IN';
    if (code >= 0x0b00 && code <= 0x0b7f) return 'or-IN';
  }

  const bengaliRomanMarkers = ['nomoshkar', 'kemon', 'bolchi', 'kotha', 'ache', 'kintu', 'ami', 'ekhon'];
  const hindiRomanMarkers = [
    'namaste',
    'haan',
    'nahi',
    'kya',
    'baat',
    'karna',
    'batao',
    'kal',
    'aaj',
    'bhai',
    'zaroor',
    'theek',
  ];
  const englishMarkers = [
    'hello',
    'speaking',
    'meeting',
    'please',
    'schedule',
    'tomorrow',
    'available',
    'call back',
    'urgent',
    'project',
    'english',
    'confirm',
  ];

  if (bengaliRomanMarkers.some((m) => lower.includes(m))) return 'bn-IN';
  if (hindiRomanMarkers.some((m) => lower.includes(m))) return 'hi-IN';
  if (englishMarkers.filter((m) => lower.includes(m)).length >= 2) return 'en-IN';

  return fallbackLanguage;
}

function getDefaultIdleCallRuntime(): AutonomousCallRuntimeSnapshot {
  return {
    stage: 'IDLE',
    direction: 'INBOUND',
    callerName: '',
    phoneNumber: '',
    telecomCircle: '',
    preResolvedLanguage: 'hi-IN',
    languageLabel: 'Hindi (हिन्दी)',
    resolutionSource: 'TELECOM_CIRCLE_GEO',
    languageSwitchedMidCall: false,
    conversationGoal: '',
    aiVoiceState: 'IDLE',
    isUserTakenOver: false,
    bargeInCount: 0,
    callStartedAtMs: 0,
    countdownRemainingSec: 0,
    detectedLanguage: 'hi-IN',
    detectedEmotion: 'CASUAL_FRIENDLY',
    simSlot: 1,
    isSilentRecordingActive: false,
    lastSpokenAssistantLine: '',
    lastCallerUtterance: '',
    lastRecordingPath: '',
    transcript: [],
  };
}

export function hydrateNativeCallRuntime(raw: Record<string, unknown>): AutonomousCallRuntimeSnapshot {
  const rawStage = String(raw.stage || 'IDLE');
  const stage = (rawStage === 'TAKEN_OVER_BY_USER'
    ? 'USER_TAKEN_OVER'
    : rawStage) as AutonomousCallRuntimeSnapshot['stage'];

  const preLang = String(raw.preResolvedLanguage || raw.preSetLanguage || raw.detectedLanguage || 'hi-IN');
  const detLang = String(raw.detectedLanguage || preLang || 'hi-IN');
  const switched = Boolean(raw.languageSwitchedMidCall);
  const label = String(
    raw.languageLabel ||
      (switched ? raw.detectedLanguageLabel : raw.preSetLanguageLabel) ||
      getRegionalLanguageLabel(switched ? detLang : preLang)
  );
  const rawTurns = Array.isArray(raw.transcript)
    ? raw.transcript
    : Array.isArray(raw.transcriptTurns)
      ? raw.transcriptTurns
      : [];
  const transcript: CallTranscriptTurnItem[] = rawTurns.map((t) => {
    const turn = (t || {}) as Record<string, unknown>;
    return {
      speaker: String(turn.speaker || 'JARVIS').toUpperCase() === 'CALLER' ? 'CALLER' : 'JARVIS',
      text: String(turn.text || ''),
      languageCode: String(turn.languageCode || detLang),
      timestampMs: Number(turn.timestampMs || Date.now()),
    };
  });

  const rawCandidates = Array.isArray(raw.disambiguationCandidates)
    ? raw.disambiguationCandidates
    : [];
  const disambiguationCandidates: OutboundCallContactCandidate[] = rawCandidates
    .map((c, idx): OutboundCallContactCandidate | null => {
      const item = (c || {}) as Record<string, unknown>;
      const phoneNumber = String(item.phoneNumber || '').trim();
      const displayName = String(item.displayName || '').trim();
      if (!phoneNumber) return null;
      return {
        id: String(item.id || `${displayName}-${phoneNumber}-${idx}`),
        displayName: displayName || phoneNumber,
        phoneNumber,
        phoneLabel: item.phoneLabel ? String(item.phoneLabel) : undefined,
      };
    })
    .filter((item): item is OutboundCallContactCandidate => item !== null);

  return {
    stage,
    direction: String(raw.direction || 'INBOUND').toUpperCase() === 'OUTBOUND' ? 'OUTBOUND' : 'INBOUND',
    callerName: String(raw.callerName || ''),
    phoneNumber: String(raw.phoneNumber || ''),
    telecomCircle: String(raw.telecomCircle || 'India'),
    preResolvedLanguage: preLang,
    languageLabel: label,
    resolutionSource: String(raw.resolutionSource || 'TELECOM_CIRCLE_GEO'),
    languageSwitchedMidCall: switched,
    conversationGoal: String(raw.conversationGoal || ''),
    explicitLanguageOverride: raw.explicitLanguageOverride
      ? String(raw.explicitLanguageOverride)
      : undefined,
    disambiguationQuery: raw.disambiguationQuery ? String(raw.disambiguationQuery) : undefined,
    disambiguationCandidates: disambiguationCandidates.length > 0 ? disambiguationCandidates : undefined,
    aiVoiceState: String(
      raw.aiVoiceState || raw.aiActivityState || raw.voiceState || 'IDLE'
    ) as AutonomousCallRuntimeSnapshot['aiVoiceState'],
    isUserTakenOver: Boolean(
      raw.isUserTakenOver ??
        raw.isTakenOverByUser ??
        raw.userTookOverLive ??
        stage === 'USER_TAKEN_OVER'
    ),
    speakerphoneActive: Boolean(raw.speakerphoneActive),
    voiceDiagnosticMessage: raw.voiceDiagnosticMessage ? String(raw.voiceDiagnosticMessage) : '',
    bargeInCount: Number(raw.bargeInCount || 0),
    callStartedAtMs: Number(raw.callStartedAtMs || 0),
    countdownRemainingSec: Number(raw.countdownRemainingSec || 0),
    detectedLanguage: detLang,
    detectedEmotion: String(raw.detectedEmotion || 'CASUAL_FRIENDLY'),
    simSlot: Number(raw.simSlot || 1),
    isSilentRecordingActive: Boolean(raw.isSilentRecordingActive),
    lastSpokenAssistantLine: String(raw.lastSpokenAssistantLine || ''),
    lastCallerUtterance: String(raw.lastCallerUtterance || ''),
    lastRecordingPath: String(raw.lastRecordingPath || ''),
    transcript,
  };
}

export function hydrateContactLanguageMemoryItem(raw: Record<string, unknown>): ContactLanguageMemoryItem {
  return {
    normalizedNumber: normalizeCanonicalPhone(String(raw.normalizedNumber || '')),
    contactName: String(raw.contactName || ''),
    preferredLanguage: String(raw.preferredLanguage || raw.confirmedLanguageCode || 'hi-IN'),
    telecomCircle: String(raw.telecomCircle || 'India'),
    lastUsedSimSlot: Number(raw.lastUsedSimSlot || 1),
    updatedAtMs: Number(raw.updatedAtMs || Date.now()),
  };
}

let inMemoryCallRuntime: AutonomousCallRuntimeSnapshot = getDefaultIdleCallRuntime();
let inboundCountdownIntervalHandle: ReturnType<typeof setInterval> | null = null;
let lastOutboundLaunchSignature = '';
let lastOutboundLaunchTimestampMs = 0;

function persistAndBroadcastCallRuntime(next: AutonomousCallRuntimeSnapshot): AutonomousCallRuntimeSnapshot {
  inMemoryCallRuntime = next;
  if (typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(STORAGE_LIVE_CALL_RUNTIME_KEY, JSON.stringify(next));
    } catch {
      // ignore
    }
  }
  liveCallSubscribers.forEach((cb) => {
    try {
      cb(next);
    } catch {
      // ignore listener errors
    }
  });
  return next;
}

export async function getLiveCallHudState(): Promise<{
  runtime: AutonomousCallRuntimeSnapshot;
  contactLanguageMemories: ContactLanguageMemoryItem[];
}> {
  if (inMemoryCallRuntime.stage === 'DISAMBIGUATING') {
    return {
      runtime: inMemoryCallRuntime,
      contactLanguageMemories: loadContactLanguageMemories(),
    };
  }
  if (isNativeApp()) {
    try {
      const res = (await AndroidAutomation.getLiveCallHudState()) as Record<string, unknown>;
      if (res && res.success !== false && res.stage) {
        const runtime = hydrateNativeCallRuntime(res);
        const memories = Array.isArray(res.contactLanguageMemories)
          ? res.contactLanguageMemories.map((m) =>
              hydrateContactLanguageMemoryItem((m || {}) as Record<string, unknown>)
            )
          : loadContactLanguageMemories();
        return { runtime, contactLanguageMemories: memories };
      }
    } catch {
      // fall through
    }
  }
  return {
    runtime: inMemoryCallRuntime,
    contactLanguageMemories: loadContactLanguageMemories(),
  };
}

async function ensureNativeCallEventBridgeAttached(): Promise<void> {
  if (!isNativeApp() || nativeCallEventHandles || nativeCallEventAttachPending) return;
  nativeCallEventAttachPending = true;
  try {
    const h1 = await AndroidAutomation.addListener('jarvisCallStateChanged', (ev) => {
      const hydrated = hydrateNativeCallRuntime(ev || {});
      persistAndBroadcastCallRuntime(hydrated);
    });
    const h2 = await AndroidAutomation.addListener('jarvisCallEnded', () => {
      clearOutboundRingTimeout();
      clearInboundCountdownInterval();
      persistAndBroadcastCallRuntime(getDefaultIdleCallRuntime());
      nativeCallEndedSubscribers.forEach((cb) => {
        try {
          cb();
        } catch {
          // ignore
        }
      });
    });

    const h3 = await JarvisPhoneBridge.addListener('jarvisPhoneBridgeStatusChanged', (ev) => {
      const parsed = parseRawBridgeStatus(ev || {});
      bridgeStatusSubscribers.forEach((cb) => {
        try {
          cb(parsed);
        } catch {
          // ignore
        }
      });
    });

    const h4 = await JarvisPhoneBridge.addListener('jarvisPhoneIncomingCall', () => {
      void getLiveCallHudState();
    });

    const h5 = await JarvisPhoneBridge.addListener('jarvisPhoneCallStateChanged', (ev) => {
      const stateStr = String(ev?.state || '').toUpperCase();
      if (
        stateStr.includes('DISCONNECTED') ||
        stateStr.includes('ENDED') ||
        stateStr.includes('IDLE') ||
        stateStr.includes('REJECTED') ||
        stateStr.includes('MISSED') ||
        stateStr.includes('BUSY')
      ) {
        clearOutboundRingTimeout();
        clearInboundCountdownInterval();
        persistAndBroadcastCallRuntime(getDefaultIdleCallRuntime());
        nativeCallEndedSubscribers.forEach((cb) => {
          try {
            cb();
          } catch {
            // ignore
          }
        });
      } else {
        void getLiveCallHudState();
      }
    });

    const h6 = await JarvisPhoneBridge.addListener('jarvisPhoneUserManualTakeover', (ev) => {
      const callId = String(ev?.callId || inMemoryCallRuntime.callId || 'active_call');
      const nextRuntime: AutonomousCallRuntimeSnapshot = {
        ...inMemoryCallRuntime,
        callId,
        stage: 'USER_TAKEN_OVER',
        aiVoiceState: 'USER_CONTROL',
        isUserTakenOver: true,
        countdownRemainingSec: 0,
        speakerphoneActive: false,
      };
      persistAndBroadcastCallRuntime(nextRuntime);
      const payload: JarvisPhoneUserTakeoverEvent = {
        callId,
        callerName: inMemoryCallRuntime.callerName || 'Caller',
        phoneNumber: inMemoryCallRuntime.phoneNumber || '',
        timestampMs: Date.now(),
      };
      bridgeUserTakeoverSubscribers.forEach((cb) => {
        try {
          cb(payload);
        } catch {
          // ignore
        }
      });
    });

    const h7 = await JarvisPhoneBridge.addListener('jarvisPhoneAiHandoverRequested', (ev) => {
      const callId = String(ev?.callId || inMemoryCallRuntime.callId || 'handover_call');
      const phoneNumber = String(ev?.phoneNumber || inMemoryCallRuntime.phoneNumber || '');
      const contactName = String(ev?.contactName || inMemoryCallRuntime.callerName || 'Caller');
      const payload: JarvisPhoneAiHandoverEvent = {
        callId,
        phoneNumber,
        contactName,
        timestampMs: Date.now(),
      };
      bridgeAiHandoverSubscribers.forEach((cb) => {
        try {
          cb(payload);
        } catch {
          // ignore
        }
      });
      void getLiveCallHudState();
    });

    const h8 = await JarvisPhoneBridge.addListener('jarvisPhoneRecordingSaved', (ev) => {
      bridgeRecordingSavedSubscribers.forEach((cb) => {
        try {
          cb(ev || {});
        } catch {
          // ignore
        }
      });
    });

    nativeCallEventHandles = [h1, h2, h3, h4, h5, h6, h7, h8];
  } catch {
    nativeCallEventHandles = null;
  } finally {
    nativeCallEventAttachPending = false;
  }
}

function maybeDetachNativeCallEventBridge(): void {
  if (
    liveCallSubscribers.size > 0 ||
    nativeCallEndedSubscribers.size > 0 ||
    bridgeStatusSubscribers.size > 0 ||
    bridgeRecordingSavedSubscribers.size > 0 ||
    bridgeUserTakeoverSubscribers.size > 0 ||
    bridgeAiHandoverSubscribers.size > 0
  ) {
    return;
  }
  const handles = nativeCallEventHandles;
  nativeCallEventHandles = null;
  if (handles) {
    handles.forEach((h) => {
      void h.remove().catch(() => {});
    });
  }
}

export function subscribeLiveCallHudState(
  onUpdate: (state: AutonomousCallRuntimeSnapshot) => void
): () => void {
  liveCallSubscribers.add(onUpdate);
  void ensureNativeCallEventBridgeAttached();
  onUpdate(inMemoryCallRuntime);
  return () => {
    liveCallSubscribers.delete(onUpdate);
    maybeDetachNativeCallEventBridge();
  };
}

export function subscribeNativeCallEnded(onEnded: () => void): () => void {
  nativeCallEndedSubscribers.add(onEnded);
  void ensureNativeCallEventBridgeAttached();
  return () => {
    nativeCallEndedSubscribers.delete(onEnded);
    maybeDetachNativeCallEventBridge();
  };
}

function clearOutboundRingTimeout(): void {
  if (outboundRingTimeoutHandle) {
    clearTimeout(outboundRingTimeoutHandle);
    outboundRingTimeoutHandle = null;
  }
}

function clearInboundCountdownInterval(): void {
  if (inboundCountdownIntervalHandle) {
    clearInterval(inboundCountdownIntervalHandle);
    inboundCountdownIntervalHandle = null;
  }
}

export async function selectDisambiguatedOutboundContact(
  candidate: OutboundCallContactCandidate
): Promise<AutonomousCallRuntimeSnapshot> {
  const goal = inMemoryCallRuntime.conversationGoal || '';
  const explicitOverride = inMemoryCallRuntime.explicitLanguageOverride;
  const query = inMemoryCallRuntime.disambiguationQuery || '';
  if (query && candidate.displayName) {
    try {
      const { learnContactAlias } = await import('./contactMatcher');
      learnContactAlias(query, {
        resourceName: candidate.id,
        displayName: candidate.displayName,
        phones: [{ value: candidate.phoneNumber, type: candidate.phoneLabel }],
      });
    } catch {
      // ignore alias persistence errors
    }
  }
  return startOutboundAutonomousAiCall({
    targetContact: candidate.displayName,
    phoneNumber: candidate.phoneNumber,
    conversationGoal: goal,
    explicitLanguageOverride: explicitOverride,
    skipDisambiguation: true,
  });
}

export async function cancelDisambiguatedOutboundCall(): Promise<AutonomousCallRuntimeSnapshot> {
  clearOutboundRingTimeout();
  clearInboundCountdownInterval();
  lastOutboundLaunchSignature = '';
  if (isNativeApp()) {
    try {
      await AndroidAutomation.endActiveCall();
    } catch {
      // ignore native cleanup errors
    }
  }
  return persistAndBroadcastCallRuntime(getDefaultIdleCallRuntime());
}

export async function tryResolvePendingCallDisambiguation(
  rawUtterance?: string
): Promise<AutonomousCallRuntimeSnapshot | null> {
  if (
    inMemoryCallRuntime.stage !== 'DISAMBIGUATING' ||
    !inMemoryCallRuntime.disambiguationCandidates ||
    inMemoryCallRuntime.disambiguationCandidates.length === 0
  ) {
    return null;
  }
  const text = (rawUtterance || '').trim();
  if (!text) return null;

  // Check if user wants to cancel the pending disambiguation
  if (
    /\b(?:cancel|never\s*mind|don'?t\s+call|stop|no\s+one|mat\s+karo|rehnde|rehne\s+do)\b/i.test(text) ||
    /(?:रहने\s+दो|मत\s+करो|कैंसल|বাদ\s+দাও|কল\s+করো\s+না)/.test(text)
  ) {
    return cancelDisambiguatedOutboundCall();
  }

  const candidates = inMemoryCallRuntime.disambiguationCandidates;

  // 1. Check ordinal spoken/typed choices ("first", "1st", "pahla", "second", "2nd", "doosra", etc.)
  if (
    /\b(?:1|1st|first|one|pahla|pehla|पहला|पहले|প্রথম)\b/i.test(text) &&
    !/\b(?:2|2nd|second|two|doosra|dusra|दूसरा|দ্বিতীয়)\b/i.test(text)
  ) {
    return selectDisambiguatedOutboundContact(candidates[0]);
  }
  if (
    candidates.length >= 2 &&
    /\b(?:2|2nd|second|two|doosra|dusra|दूसरा|दूसरे|দ্বিতীয়)\b/i.test(text)
  ) {
    return selectDisambiguatedOutboundContact(candidates[1]);
  }
  if (
    candidates.length >= 3 &&
    /\b(?:3|3rd|third|three|teesra|tisra|तीसरा|তৃতীয়)\b/i.test(text)
  ) {
    return selectDisambiguatedOutboundContact(candidates[2]);
  }
  if (
    candidates.length >= 4 &&
    /\b(?:4|4th|fourth|four|chautha|चौथा|চতুর্থ)\b/i.test(text)
  ) {
    return selectDisambiguatedOutboundContact(candidates[3]);
  }

  // 2. Check trailing phone digits (e.g. last 3-10 digits spoken by user)
  const digits = text.replace(/\D/g, '');
  if (digits.length >= 3) {
    const digitMatches = candidates.filter((c) =>
      c.phoneNumber.replace(/\D/g, '').endsWith(digits)
    );
    if (digitMatches.length === 1) {
      return selectDisambiguatedOutboundContact(digitMatches[0]);
    }
  }

  // 3. Check phone label match (e.g. "mobile", "work", "office", "home")
  const labelMatches = candidates.filter(
    (c) => c.phoneLabel && new RegExp(`\\b${c.phoneLabel}\\b`, 'i').test(text)
  );
  if (labelMatches.length === 1) {
    return selectDisambiguatedOutboundContact(labelMatches[0]);
  }

  // 4. Score candidate display names against the follow-up utterance
  const parsed = parseOutboundCallCommand(text);
  const queryToMatch = (parsed.isOutboundAiCall ? parsed.targetContact : text)
    .replace(/^(?:call|dial|phone)\s+/i, '')
    .trim();

  if (queryToMatch) {
    const pseudoContacts = candidates.map((c) => ({
      resourceName: c.id,
      displayName: c.displayName,
      phones: [{ value: c.phoneNumber, type: c.phoneLabel }],
      candidate: c,
    }));
    const ranked = rankContactsForQuery(pseudoContacts, queryToMatch, 70);
    if (
      ranked.length === 1 ||
      (ranked.length >= 2 && ranked[0].matchScore - ranked[1].matchScore >= 8)
    ) {
      return selectDisambiguatedOutboundContact(ranked[0].candidate);
    }
  }

  return null;
}

/**
 * Starts an Autonomous Outbound AI Call:
 *   1. Deduplicates identical outbound call triggers within an 8-second window (prevents double-dialing when both App.tsx and Gemini tool fire).
 *   2. Resolves saved contacts and enters DISAMBIGUATING stage if 2+ saved contacts or phone numbers match the spoken query.
 *   3. Executes Pre-Call Geo-Location & Telecom Circle Language Resolver BEFORE dialing.
 *   4. Resolves Dual-SIM preference (last-used SIM for contact or default voice SIM 1).
 *   5. Transitions through PRE_RESOLVE_REGION -> DIALING -> RINGING (strictly silent during DIALING/RINGING).
 *   6. Arms a 35-second ring timeout watchdog that auto-dismisses and logs a missed outbound call if unanswered.
 */
export async function startOutboundAutonomousAiCall(options: {
  command?: string;
  targetContact?: string;
  phoneNumber?: string;
  conversationGoal?: string;
  explicitLanguageOverride?: string;
  autoConnectForSimulation?: boolean;
  ringTimeoutMs?: number;
  skipDisambiguation?: boolean;
}): Promise<AutonomousCallRuntimeSnapshot> {
  const parsed = options.command ? parseOutboundCallCommand(options.command) : null;
  let contactName =
    (options.targetContact || parsed?.targetContact || '').trim();
  let phone = (options.phoneNumber || parsed?.phoneNumber || '').trim();
  const goal = (options.conversationGoal || parsed?.conversationGoal || '').trim();
  const explicitOverride =
    options.explicitLanguageOverride || parsed?.explicitLanguageOverride || undefined;

  // If caller provided a phone number directly without a clean name, resolve displayName strictly by phone digits
  if (phone && (!contactName || contactName.replace(/[^\d]/g, '').length >= 7)) {
    try {
      const { getLocalContacts, searchAllAvailableContacts } = await import('./googleContacts');
      const target10 = normalizePhoneDigitsLast10(phone);
      if (target10.length >= 6) {
        const localHit = getLocalContacts().find((c) =>
          (c.phones || []).some((p) => normalizePhoneDigitsLast10(p.value) === target10)
        );
        if (localHit?.displayName?.trim()) {
          contactName = localHit.displayName.trim();
        } else {
          const remoteHits = await searchAllAvailableContacts(target10).catch(() => []);
          const exactPhoneHit = remoteHits.find((c) =>
            (c.phones || []).some((p) => normalizePhoneDigitsLast10(p.value) === target10)
          );
          if (exactPhoneHit?.displayName?.trim()) {
            contactName = exactPhoneHit.displayName.trim();
          }
        }
      }
    } catch {
      // fall through to native PhoneLookup
    }
  }

  // Resolve spoken contact name against synced + native phonebook when no explicit phone number was provided
  if (!phone && contactName) {
    // If we already entered DISAMBIGUATING for this exact contact query within the last 8 seconds, return it idempotently
    const disambigSig = `${contactName.toLowerCase()}|DISAMBIGUATE`;
    if (
      !options.skipDisambiguation &&
      !options.autoConnectForSimulation &&
      inMemoryCallRuntime.stage === 'DISAMBIGUATING' &&
      lastOutboundLaunchSignature === disambigSig &&
      Date.now() - lastOutboundLaunchTimestampMs < 8000
    ) {
      return inMemoryCallRuntime;
    }

    try {
      const { getLocalContacts, searchAllAvailableContacts } = await import('./googleContacts');
      let ranked = rankContactsForQuery(getLocalContacts(), contactName, 68);
      if (ranked.length === 0) {
        ranked = await searchAllAvailableContacts(contactName).catch(() => []);
      }
      const decision = evaluateContactResolution(ranked, { requirePhone: true });

      const candidateItems: OutboundCallContactCandidate[] = [];
      for (const matchedContact of decision.candidates) {
        const seenPhones = new Set<string>();
        for (const p of matchedContact.phones || []) {
          const rawVal = (p.value || '').trim();
          const norm10 = normalizePhoneDigitsLast10(rawVal);
          if (!rawVal || !norm10 || seenPhones.has(norm10)) continue;
          seenPhones.add(norm10);
          candidateItems.push({
            id: `${matchedContact.resourceName || matchedContact.displayName}-${norm10}`,
            displayName: matchedContact.displayName?.trim() || contactName,
            phoneNumber: rawVal,
            phoneLabel: p.type?.trim() || undefined,
          });
        }
      }

      const needsDisambiguation =
        !options.skipDisambiguation &&
        !options.autoConnectForSimulation &&
        ((decision.mode === 'disambiguate' && candidateItems.length >= 2) ||
          (decision.mode === 'auto_proceed' &&
            decision.candidates.length === 1 &&
            candidateItems.length >= 2));

      if (needsDisambiguation) {
        clearOutboundRingTimeout();
        clearInboundCountdownInterval();
        lastOutboundLaunchSignature = disambigSig;
        lastOutboundLaunchTimestampMs = Date.now();

        const disambiguatingState: AutonomousCallRuntimeSnapshot = {
          ...getDefaultIdleCallRuntime(),
          stage: 'DISAMBIGUATING',
          direction: 'OUTBOUND',
          callerName: contactName,
          phoneNumber: '',
          conversationGoal: goal,
          explicitLanguageOverride: explicitOverride,
          disambiguationQuery: contactName,
          disambiguationCandidates: candidateItems.slice(0, 4),
          aiVoiceState: 'AWAITING_CONTACT_CHOICE',
          callStartedAtMs: Date.now(),
        };
        return persistAndBroadcastCallRuntime(disambiguatingState);
      }

      const topMatch = decision.bestMatch || ranked.find((item) => Boolean(item.phones?.[0]?.value?.trim()));
      if (topMatch && topMatch.phones?.[0]?.value?.trim()) {
        phone = topMatch.phones[0].value.trim();
        contactName = topMatch.displayName?.trim() || contactName;
      }
    } catch {
      // Fall through to native Android phonebook resolver
    }
  }

  // Idempotent Deduplication Guard: If an outbound call to the same number/contact is already ringing or active within 8s, reuse it!
  const canonicalPhoneKey = normalizeCanonicalPhone(phone);
  const launchSig = canonicalPhoneKey || contactName.toLowerCase();
  const nowMs = Date.now();
  if (
    !options.autoConnectForSimulation &&
    inMemoryCallRuntime.direction === 'OUTBOUND' &&
    inMemoryCallRuntime.stage !== 'IDLE' &&
    inMemoryCallRuntime.stage !== 'DISAMBIGUATING' &&
    inMemoryCallRuntime.stage !== 'FINALIZED_UNBRIEFED' &&
    launchSig &&
    (launchSig === lastOutboundLaunchSignature ||
      (canonicalPhoneKey && normalizeCanonicalPhone(inMemoryCallRuntime.phoneNumber) === canonicalPhoneKey)) &&
    nowMs - lastOutboundLaunchTimestampMs < 8000
  ) {
    return inMemoryCallRuntime;
  }
  lastOutboundLaunchSignature = launchSig;
  lastOutboundLaunchTimestampMs = nowMs;

  clearOutboundRingTimeout();
  clearInboundCountdownInterval();

  if (isNativeApp()) {
    await syncNativeCloudRuntimeConfig();
    try {
      const nativeRes = (await AndroidAutomation.startOutboundAiCall({
        command: options.command || '',
        targetContact: contactName || options.targetContact,
        phoneNumber: phone || options.phoneNumber,
        conversationGoal: goal || options.conversationGoal,
        explicitLanguageOverride: explicitOverride,
      })) as Record<string, unknown>;
      if (nativeRes && nativeRes.success !== false && nativeRes.stage) {
        const hydrated = hydrateNativeCallRuntime(nativeRes);
        if (hydrated.stage !== 'IDLE' || hydrated.phoneNumber) {
          return persistAndBroadcastCallRuntime(hydrated);
        }
      }
    } catch {
      // fall through to cross-platform engine
    }
  }

  // Never dial a hardcoded placeholder number when no real contact/number exists
  if (!phone || phone.replace(/\D/g, '').length < 4) {
    return getDefaultIdleCallRuntime();
  }

  const finalContactName = contactName || phone;

  // Step 1: Strictly pre-resolve telecom circle & language BEFORE dialing
  const geo = await resolvePreCallRegionAndLanguage(phone, explicitOverride);
  const learnedMem = loadContactLanguageMemories().find(
    (m) => m.normalizedNumber === normalizeCanonicalPhone(phone)
  );
  const simSlot = learnedMem?.lastUsedSimSlot || 1;

  // Step 2: Transition PRE_RESOLVE_REGION -> DIALING -> RINGING (Silent: lastSpokenAssistantLine = '')
  const ringingState: AutonomousCallRuntimeSnapshot = {
    stage: 'RINGING',
    direction: 'OUTBOUND',
    callerName: finalContactName,
    phoneNumber: phone,
    telecomCircle: geo.telecomCircle,
    preResolvedLanguage: geo.resolvedLanguageCode,
    languageLabel: geo.languageLabel,
    resolutionSource: geo.resolutionSource,
    languageSwitchedMidCall: false,
    conversationGoal: goal,
    aiVoiceState: 'RINGING_WAIT_FOR_ANSWER',
    isUserTakenOver: false,
    bargeInCount: 0,
    callStartedAtMs: Date.now(),
    countdownRemainingSec: 35,
    detectedLanguage: geo.resolvedLanguageCode,
    detectedEmotion: 'CASUAL_FRIENDLY',
    simSlot,
    isSilentRecordingActive: false,
    lastSpokenAssistantLine: '',
    lastCallerUtterance: '',
    lastRecordingPath: '',
    transcript: [],
  };
  persistAndBroadcastCallRuntime(ringingState);

  // Arm 35s ring timeout auto-dismissal watchdog
  const timeoutMs = options.ringTimeoutMs ?? 35000;
  outboundRingTimeoutHandle = setTimeout(() => {
    if (
      inMemoryCallRuntime.direction === 'OUTBOUND' &&
      (inMemoryCallRuntime.stage === 'DIALING' ||
        inMemoryCallRuntime.stage === 'RINGING' ||
        inMemoryCallRuntime.stage === 'PRE_RESOLVE_REGION')
    ) {
      recordSimulatedAutonomousCallForTesting({
        direction: 'OUTBOUND',
        callType: 'OUTGOING',
        aiHandled: true,
        callerName: contactName,
        phoneNumber: phone,
        telecomCircle: geo.telecomCircle,
        preResolvedLanguage: geo.resolvedLanguageCode,
        filePath: '',
        timestampMs: Date.now(),
        durationSeconds: 0,
        detectedLanguage: geo.resolvedLanguageCode,
        detectedEmotion: 'CASUAL_FRIENDLY',
        simSlot,
        recordingMode: 'OUTBOUND_NO_ANSWER_TIMEOUT',
        conversationGoal: goal,
        callOutcome: 'NO_ANSWER_TIMEOUT',
        isBriefed: false,
      });

      persistAndBroadcastCallRuntime({
        ...inMemoryCallRuntime,
        stage: 'FINALIZED_UNBRIEFED',
        aiVoiceState: 'NO_ANSWER_TIMEOUT',
        countdownRemainingSec: 0,
      });
    }
  }, timeoutMs);

  if (options.autoConnectForSimulation) {
    return connectActiveAiCallSession();
  }

  return inMemoryCallRuntime;
}

/**
 * Simulates or handles an incoming call (INCOMING_RINGING -> PRE_RESOLVE_REGION -> RINGING_COUNTDOWN).
 * Pre-resolves the caller's Indian Telecom Circle & opening language immediately upon RINGING,
 * and ticks down the auto-pickup countdown when Autonomous Call Assistant is active.
 */
export async function simulateIncomingAiCall(options: {
  callerName?: string;
  phoneNumber: string;
  simSlot?: number;
  autoAnswerImmediate?: boolean;
}): Promise<AutonomousCallRuntimeSnapshot> {
  clearOutboundRingTimeout();
  clearInboundCountdownInterval();
  const cfg = await loadAutoPilotState();
  const geo = await resolvePreCallRegionAndLanguage(options.phoneNumber, null);
  const caller = (options.callerName || 'Incoming Caller').trim();

  const ringingState: AutonomousCallRuntimeSnapshot = {
    stage: 'RINGING_COUNTDOWN',
    direction: 'INBOUND',
    callerName: caller,
    phoneNumber: options.phoneNumber,
    telecomCircle: geo.telecomCircle,
    preResolvedLanguage: geo.resolvedLanguageCode,
    languageLabel: geo.languageLabel,
    resolutionSource: geo.resolutionSource,
    languageSwitchedMidCall: false,
    conversationGoal: '',
    aiVoiceState: 'PRE_WARMED_READY',
    isUserTakenOver: false,
    bargeInCount: 0,
    callStartedAtMs: Date.now(),
    countdownRemainingSec: cfg.pickupDelaySeconds,
    detectedLanguage: geo.resolvedLanguageCode,
    detectedEmotion: 'CASUAL_FRIENDLY',
    simSlot: options.simSlot || 1,
    isSilentRecordingActive: false,
    lastSpokenAssistantLine: '',
    lastCallerUtterance: '',
    lastRecordingPath: '',
    transcript: [],
  };
  persistAndBroadcastCallRuntime(ringingState);

  if (options.autoAnswerImmediate) {
    return connectActiveAiCallSession();
  }

  if (cfg.effectiveCallAssistantActive) {
    inboundCountdownIntervalHandle = setInterval(() => {
      if (
        inMemoryCallRuntime.direction !== 'INBOUND' ||
        (inMemoryCallRuntime.stage !== 'RINGING_COUNTDOWN' &&
          inMemoryCallRuntime.stage !== 'INCOMING_RINGING')
      ) {
        clearInboundCountdownInterval();
        return;
      }
      const nextRem = Math.max(0, (inMemoryCallRuntime.countdownRemainingSec || 1) - 1);
      if (nextRem <= 0) {
        clearInboundCountdownInterval();
        void connectActiveAiCallSession();
      } else {
        persistAndBroadcastCallRuntime({
          ...inMemoryCallRuntime,
          countdownRemainingSec: nextRem,
        });
      }
    }, 1000);
  }

  return inMemoryCallRuntime;
}

/**
 * Transitions a RINGING call (Inbound or Outbound) into STATE_ACTIVE (`AI_CONVERSATION_ACTIVE`)
 * and immediately speaks the localized regional opening greeting at millisecond zero of STATE_ACTIVE.
 */
export async function connectActiveAiCallSession(): Promise<AutonomousCallRuntimeSnapshot> {
  clearOutboundRingTimeout();
  clearInboundCountdownInterval();
  const cfg = await loadAutoPilotState();
  const cur = inMemoryCallRuntime;
  const direction = cur.direction || 'INBOUND';
  const lang = cur.preResolvedLanguage || cur.detectedLanguage || 'hi-IN';

  const openingLine = buildLocalizedInstantOpeningGreeting({
    direction,
    languageCode: lang,
    userName: cfg.userName,
    userHonorific: cfg.userHonorific,
    assistantName: cfg.assistantName,
    conversationGoal: cur.conversationGoal,
  });

  const initialTurn: CallTranscriptTurnItem = {
    speaker: 'JARVIS',
    text: openingLine,
    languageCode: lang,
    timestampMs: Date.now(),
  };

  const activeState: AutonomousCallRuntimeSnapshot = {
    ...cur,
    stage: 'AI_CONVERSATION_ACTIVE',
    aiVoiceState: 'SPEAKING',
    countdownRemainingSec: 0,
    isSilentRecordingActive: true,
    lastSpokenAssistantLine: openingLine,
    lastRecordingPath: `/data/user/0/com.jarvis.assistant/files/call_recordings/JARVIS_CALL_${Date.now()}.wav`,
    transcript: [initialTurn],
  };

  return persistAndBroadcastCallRuntime(activeState);
}

/**
 * One-tap "🤖 Let JARVIS Handle" action for live incoming calls.
 */
export async function letJarvisHandleIncomingCall(): Promise<AutonomousCallRuntimeSnapshot> {
  clearInboundCountdownInterval();
  if (isNativeApp()) {
    try {
      const res = (await AndroidAutomation.letJarvisHandleCall()) as Record<string, unknown>;
      if (res && res.success !== false && res.stage) {
        return persistAndBroadcastCallRuntime(hydrateNativeCallRuntime(res));
      }
    } catch {
      // fall through
    }
  }
  return connectActiveAiCallSession();
}

/**
 * Human Takeover ("Take Over Call"): immediately silences JARVIS TTS/AI loop
 * and routes live call audio back to the user's earpiece/microphone.
 */
export async function takeOverActiveAiCall(): Promise<AutonomousCallRuntimeSnapshot> {
  clearOutboundRingTimeout();
  clearInboundCountdownInterval();
  let nextSnapshot: AutonomousCallRuntimeSnapshot | null = null;
  if (isNativeApp()) {
    try {
      const res = (await AndroidAutomation.takeOverActiveCall()) as Record<string, unknown>;
      if (res && res.success !== false && res.stage) {
        nextSnapshot = persistAndBroadcastCallRuntime(hydrateNativeCallRuntime(res));
      }
    } catch {
      // fall through
    }
  }

  if (!nextSnapshot) {
    nextSnapshot = persistAndBroadcastCallRuntime({
      ...inMemoryCallRuntime,
      stage: 'USER_TAKEN_OVER',
      aiVoiceState: 'USER_CONTROL',
      isUserTakenOver: true,
      isSilentRecordingActive: false,
      speakerphoneActive: false,
    });
  }

  const takeoverEvent: JarvisPhoneUserTakeoverEvent = {
    callId: nextSnapshot.callId || 'active_call',
    callerName: nextSnapshot.callerName || 'Caller',
    phoneNumber: nextSnapshot.phoneNumber || '',
    timestampMs: Date.now(),
  };
  bridgeUserTakeoverSubscribers.forEach((cb) => {
    try {
      cb(takeoverEvent);
    } catch {
      // ignore
    }
  });

  return nextSnapshot;
}

/**
 * Instant Barge-In & Mid-Call Fail-Safe Language Switcher:
 * - If JARVIS is currently SPEAKING when the caller speaks, immediately interrupts TTS (`bargeInCount + 1`).
 * - Detects the caller's actual spoken language; if different from pre-resolved language (e.g. West Bengal `bn-IN` caller replies in Hindi `hi-IN`), switches mid-call and persists the preference in Contact Language Memory DB.
 */
export async function injectCallerTurnWithBargeIn(
  callerUtterance: string
): Promise<AutonomousCallRuntimeSnapshot> {
  const cleanUtterance = (callerUtterance || '').trim();
  if (!cleanUtterance) return inMemoryCallRuntime;

  if (isNativeApp()) {
    try {
      const res = (await AndroidAutomation.triggerCallBargeIn({
        utterance: cleanUtterance,
      })) as Record<string, unknown>;
      if (res && res.success !== false && res.stage) {
        return persistAndBroadcastCallRuntime(hydrateNativeCallRuntime(res));
      }
    } catch {
      // fall through
    }
  }

  const cur = inMemoryCallRuntime;
  const wasSpeaking = cur.aiVoiceState === 'SPEAKING';
  const nextBargeInCount = wasSpeaking ? (cur.bargeInCount || 0) + 1 : cur.bargeInCount || 0;

  const detectedLang = detectCallerUtteranceLanguage(cleanUtterance, cur.detectedLanguage || 'hi-IN');
  const switchedMidCall =
    Boolean(cur.preResolvedLanguage && detectedLang !== cur.preResolvedLanguage) ||
    Boolean(cur.languageSwitchedMidCall);

  if (detectedLang !== cur.detectedLanguage && cur.phoneNumber) {
    saveContactLanguageMemory({
      phoneNumber: cur.phoneNumber,
      contactName: cur.callerName,
      preferredLanguage: detectedLang,
      telecomCircle: cur.telecomCircle,
      lastUsedSimSlot: cur.simSlot,
    });
  }

  const callerTurn: CallTranscriptTurnItem = {
    speaker: 'CALLER',
    text: cleanUtterance,
    languageCode: detectedLang,
    timestampMs: Date.now(),
  };

  // Try Cloud AI `/api/autopilot/call-turn` first, with instant localized fallback
  let replyText = '';
  let detectedEmotion = cur.detectedEmotion || 'CASUAL_FRIENDLY';
  const cfg = await loadAutoPilotState();
  const hiTitle = formatHindiUserTitle(cfg.userName, cfg.userHonorific);
  const enTitle = cfg.formattedUserTitle || formatEnglishUserTitle(cfg.userName, cfg.userHonorific);

  try {
    const resp = await fetch(resolveApiUrl('/api/autopilot/call-turn'), {
      method: 'POST',
      headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({
        userName: cfg.userName,
        userHonorific: cfg.userHonorific,
        assistantName: cfg.assistantName,
        direction: cur.direction || 'INBOUND',
        callerName: cur.callerName,
        phoneNumber: cur.phoneNumber,
        telecomCircle: cur.telecomCircle,
        preResolvedLanguage: cur.preResolvedLanguage,
        conversationGoal: cur.conversationGoal,
        callerUtterance: cleanUtterance,
        detectedLanguage: detectedLang,
        detectedEmotion,
        turnIndex: (cur.transcript?.length || 1) + 1,
        conversationHistory: (cur.transcript || []).slice(-12),
      }),
    });
    if (resp.ok) {
      const data = (await resp.json()) as Record<string, unknown>;
      if (data.ok && typeof data.replyText === 'string' && data.replyText.trim()) {
        replyText = data.replyText.trim();
        if (typeof data.detectedEmotion === 'string') {
          detectedEmotion = data.detectedEmotion;
        }
      }
    }
  } catch {
    // use instant localized offline fallback below
  }

  if (!replyText) {
    if (detectedLang.startsWith('bn')) {
      replyText =
        cur.direction === 'OUTBOUND'
          ? `ধন্যবাদ, আমি আপনার কথাটি নোট করে নিয়েছি এবং ${enTitle}-কে জানিয়ে দেব।`
          : `জি নিশ্চয়ই, আমি আপনার বার্তাটি নোট করে নিয়েছি। ${enTitle} ফিরলেই আপনাকে কল ব্যাক করবেন।`;
    } else if (detectedLang.startsWith('mr')) {
      replyText =
        cur.direction === 'OUTBOUND'
          ? `धन्यवाद, मी तुमचे म्हणणे नोंदवून घेतले आहे आणि ${enTitle} यांना लगेच कळवेन.`
          : `हो नक्कीच, मी तुमचा निरोप नोंदवला आहे. ${enTitle} येताच तुम्हाला कॉल करतील.`;
    } else if (detectedLang.startsWith('as')) {
      replyText =
        cur.direction === 'OUTBOUND'
          ? `ধন্যবাদ, মই আপোনাৰ কথাটো টুকি লৈছোঁ আৰু ${enTitle}-ক জনাই দিম।`
          : `নিশ্চয়, মই আপোনাৰ বাৰ্তাটো টুকি লৈছোঁ। ${enTitle} উভতি আহিলেই আপোনাক কল কৰিব।`;
    } else if (detectedLang.startsWith('en')) {
      replyText =
        cur.direction === 'OUTBOUND'
          ? `Thank you for confirming, I have noted your response for ${enTitle}.`
          : `Understood, I have noted your message and will inform ${enTitle} right away.`;
    } else {
      replyText =
        cur.direction === 'OUTBOUND'
          ? `जी धन्यवाद, मैंने आपकी बात नोट कर ली है और ${hiTitle} को तुरंत बता दूँगा।`
          : `जी बिल्कुल, मैंने आपका संदेश नोट कर लिया है। ${hiTitle} आते ही आपसे बात कर लेंगे।`;
    }
  }

  const jarvisTurn: CallTranscriptTurnItem = {
    speaker: 'JARVIS',
    text: replyText,
    languageCode: detectedLang,
    timestampMs: Date.now(),
  };

  return persistAndBroadcastCallRuntime({
    ...cur,
    stage: 'AI_CONVERSATION_ACTIVE',
    detectedLanguage: detectedLang,
    languageLabel: getRegionalLanguageLabel(detectedLang),
    languageSwitchedMidCall: switchedMidCall,
    detectedEmotion,
    aiVoiceState: 'SPEAKING',
    bargeInCount: nextBargeInCount,
    lastCallerUtterance: cleanUtterance,
    lastSpokenAssistantLine: replyText,
    transcript: [...(cur.transcript || []), callerTurn, jarvisTurn],
  });
}

/**
 * Ends the active autonomous call, saves the pre-answer silent WAV recording path +
 * structured Post-Call Briefing (Summary & Action Items via Cloud AI with offline fallback),
 * and updates Contact Language Memory.
 */
export async function endActiveAiCall(): Promise<AutonomousCallRuntimeSnapshot> {
  clearOutboundRingTimeout();
  clearInboundCountdownInterval();

  // Prevent duplicate recording insertions if endActiveAiCall is invoked when already IDLE or FINALIZED_UNBRIEFED
  if (
    !isNativeApp() &&
    (inMemoryCallRuntime.stage === 'IDLE' ||
      inMemoryCallRuntime.stage === 'FINALIZED_UNBRIEFED')
  ) {
    return inMemoryCallRuntime;
  }

  if (isNativeApp()) {
    try {
      const res = (await AndroidAutomation.endActiveCall()) as Record<string, unknown>;
      if (res && res.success !== false && res.stage) {
        return persistAndBroadcastCallRuntime(hydrateNativeCallRuntime(res));
      }
    } catch {
      // fall through
    }
  }

  const cur = inMemoryCallRuntime;
  if (cur.phoneNumber && cur.detectedLanguage) {
    saveContactLanguageMemory({
      phoneNumber: cur.phoneNumber,
      contactName: cur.callerName,
      preferredLanguage: cur.detectedLanguage,
      telecomCircle: cur.telecomCircle,
      lastUsedSimSlot: cur.simSlot,
    });
  }

  const durationSec = cur.callStartedAtMs
    ? Math.max(8, Math.round((Date.now() - cur.callStartedAtMs) / 1000))
    : 24;

  const recordingPath =
    cur.lastRecordingPath ||
    `/data/user/0/com.jarvis.assistant/files/call_recordings/JARVIS_CALL_${Date.now()}.wav`;

  recordSimulatedAutonomousCallForTesting({
    direction: cur.direction || 'INBOUND',
    callType: cur.direction === 'OUTBOUND' ? 'OUTGOING' : 'INCOMING',
    aiHandled: !cur.isUserTakenOver,
    callerName: cur.callerName || 'Caller',
    phoneNumber: cur.phoneNumber || '',
    telecomCircle: cur.telecomCircle || 'India',
    preResolvedLanguage: cur.preResolvedLanguage || 'hi-IN',
    filePath: recordingPath,
    timestampMs: Date.now(),
    durationSeconds: durationSec,
    detectedLanguage: cur.detectedLanguage || 'hi-IN',
    detectedEmotion: cur.detectedEmotion || 'CASUAL_FRIENDLY',
    simSlot: cur.simSlot || 1,
    recordingMode: 'JARVIS_PHONE_BRIDGE',
    conversationGoal: cur.conversationGoal || '',
    callOutcome: cur.isUserTakenOver ? 'USER_TAKEN_OVER' : 'COMPLETED',
    isBriefed: false,
    transcript: cur.transcript,
  });

  return persistAndBroadcastCallRuntime({
    ...cur,
    stage: 'FINALIZED_UNBRIEFED',
    aiVoiceState: 'IDLE',
    isSilentRecordingActive: false,
    lastRecordingPath: recordingPath,
  });
}



