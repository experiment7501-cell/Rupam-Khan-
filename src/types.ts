export interface GroundingSource {
  uri: string;
  title: string;
}

export type MemoryCategory =
  | 'user_profile'
  | 'preferences'
  | 'habits_routines'
  | 'facts'
  | 'corrections';

export interface MemoryItem {
  id: string;
  category: MemoryCategory;
  content: string;
  importance: number; // 1 (low) to 5 (critical)
  createdAt: number;
  updatedAt: number;
}

export interface NavigationGuide {
  id: string;
  appName: string;
  taskTitle: string;
  triggerPhrases: string[];
  steps: string[];
  notes?: string;
  usageCount: number;
  createdAt: number;
  updatedAt: number;
}

export type AutomationTier = 'web' | 'android' | 'pc_bridge';

export type ActionVerificationMode = 'fast' | 'strict' | 'off';

export type VerificationState =
  | 'VERIFIED'
  | 'CORRECTED_AND_VERIFIED'
  | 'UNVERIFIED'
  | 'FAILED';

export interface VerificationReport {
  mode: ActionVerificationMode;
  state: VerificationState;
  attempts: number;
  autoCorrected: boolean;
  preCheckPassed: boolean;
  inActionPassed: boolean;
  postActionPassed: boolean;
  trace: string[];
  failureReason?: string;
  replyHonestyDirective: string;
}

export type AutomationStatus =
  | 'pending_confirm'
  | 'running'
  | 'success'
  | 'error'
  | 'cancelled';

export interface AutomationLaunchAction {
  uri: string;
  label: string;
  appName?: string;
  packageName?: string;
  requiresTap?: boolean;
  actionType?: 'native_uri' | 'open_settings' | 'open_contacts' | 'web_url';
}

export interface AutomationLogEntry {
  id: string;
  action: string;
  tier: AutomationTier;
  params: Record<string, unknown>;
  status: AutomationStatus;
  summary: string;
  timestamp: number;
  launchAction?: AutomationLaunchAction;
  verification?: VerificationReport;
}

export interface ActiveTimerItem {
  id: string;
  label: string;
  endsAt: number;
  durationSeconds: number;
  completed?: boolean;
}

export interface ChatMediaAttachment {
  id: string;
  kind: 'image' | 'video';
  mimeType: string;
  name: string;
  sizeBytes: number;
  previewUrl: string;
  dataBase64?: string;
  fileUri?: string;
  uploadMode?: 'inline' | 'files_api';
  rawFile?: File;
  /** References a persisted Blob inside IndexedDB `media_blobs` for cross-reload rendering */
  mediaBlobId?: string;
}

export type ChatSessionMode = 'chat' | 'voice' | 'live_call' | 'live_vision';

export type HistoryTimeBucket =
  | 'Pinned'
  | 'Today'
  | 'Yesterday'
  | 'Previous 7 Days'
  | 'Older';

export interface ChatSessionRecord {
  id: string;
  title: string;
  isTitleCustom: boolean;
  isPinned: boolean;
  pinnedAt: number | null;
  mode: ChatSessionMode;
  lastMessagePreview: string;
  messageCount: number;
  createdAt: number;
  updatedAt: number;
}

export interface PendingSessionDelete {
  session: ChatSessionRecord;
  wasActive: boolean;
  expiresAt: number;
}

export interface Message {
  id: string;
  sessionId?: string;
  role: 'user' | 'ai' | 'system';
  text: string;
  timestamp: number;
  imagePreview?: string;
  attachments?: ChatMediaAttachment[];
  embedding?: number[];
  groundingUrls?: GroundingSource[];
  webSearchQueries?: string[];
  automationLogs?: AutomationLogEntry[];
  isError?: boolean;
  isRateLimited?: boolean;
  retryAfterSeconds?: number;
  retryReadyAt?: number;
  metadataJson?: string;
}

export type VoiceEngineType = 'piper' | 'browser' | 'gemini';
export type AssistantLanguage = 'hinglish' | 'english' | 'benglish';

export interface AppSettings {
  language: AssistantLanguage;
  webSearch: boolean;
  memory: boolean;
  hardwareTools: boolean;
  spokenReplies: boolean;
  voiceEngine: VoiceEngineType;
  haptics: boolean;
  introSound: boolean;
  wakeWord: boolean;
  keepAwake: boolean;
  actionVerificationMode: ActionVerificationMode;
}

export interface ToolCallItem {
  id?: string;
  name?: string;
  args?: Record<string, unknown>;
}

export interface ChatContentPart {
  text?: string;
  inlineData?: { data: string; mimeType: string };
  fileData?: { fileUri: string; mimeType: string };
  functionCall?: { id?: string; name?: string; args?: Record<string, unknown> };
  functionResponse?: { id?: string; name: string; response: Record<string, unknown> };
  [key: string]: unknown;
}

export interface ChatContentTurn {
  role: 'user' | 'model';
  parts: ChatContentPart[];
}
