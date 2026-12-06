/**
 * Silent Runtime Diagnostic & Blocker Collector (Strictly Read-Only Telemetry)
 *
 * - Zero-overhead background ring buffer capped at 100 deduplicated events.
 * - Persists safely across page reloads in localStorage (scrubbed of any secrets/tokens).
 * - Automatically captures window.onerror, unhandledrejection, failed AI API requests,
 *   tool execution errors, timeout errors, and audio/mic/speech/WebView failures.
 * - Produces live platform, bridge, permission, offline voice pack, and storage blocker snapshots.
 */

import { getCustomApiKey, isNativeApp } from './apiConfig';
import { getPiperEngineSnapshot } from './piperTts';

export type DiagnosticCategory =
  | 'runtime_error'
  | 'unhandled_rejection'
  | 'api_error'
  | 'tool_error'
  | 'timeout_error'
  | 'audio_mic_error'
  | 'speech_error'
  | 'bridge_error'
  | 'webview_error';

export type DiagnosticSeverity = 'error' | 'warn';

export interface DiagnosticEvent {
  id: string;
  fingerprint: string;
  category: DiagnosticCategory;
  severity: DiagnosticSeverity;
  source: string;
  message: string;
  stack?: string;
  viewContext: string;
  count: number;
  firstSeenAt: string;
  lastSeenAt: string;
  details?: Record<string, string | number | boolean | null>;
}

export interface DiagnosticViewContext {
  activePane?: string;
  overlay?: string;
  viewportMode?: string;
}

export interface BridgeHealthProvider {
  getCachedOrQuickHealth: () => Promise<{
    online: boolean;
    url: string;
    latencyMs?: number;
    version?: string;
    platform?: string;
    error?: string;
  }>;
  getNativePermissions?: () => Promise<Record<string, unknown> | null>;
}

const STORAGE_KEY = 'jarvis_diag_ring_v1';
const PENDING_NOTES_STORAGE_KEY = 'jarvis_pending_notes_issues_v1';
const MAX_EVENTS = 100;
const MAX_PENDING_NOTES_ISSUES = 60;
const MAX_MESSAGE_LEN = 360;
const MAX_STACK_LEN = 700;

export interface PendingNotesIssue {
  fingerprint: string;
  category: DiagnosticCategory;
  severity: DiagnosticSeverity;
  source: string;
  message: string;
  viewContext: string;
  count: number;
  firstSeenAt: string;
  lastSeenAt: string;
  synced: boolean;
}

export interface NotesIssueSink {
  recordNativeIssue?: (issue: {
    fingerprint: string;
    category: string;
    severity: string;
    source: string;
    message: string;
    timestamp: string;
  }) => Promise<void>;
  flushIssuesToNotes?: (payload: {
    force?: boolean;
    noteTitle: string;
    noteBody: string;
    fingerprints: string[];
  }) => Promise<{ success: boolean; deferred?: boolean; message?: string }>;
}

let ringBuffer: DiagnosticEvent[] = [];
let pendingNotesIssues: PendingNotesIssue[] = [];
let initializedFromStorage = false;
let initializedNotesQueueFromStorage = false;
let globalListenersInstalled = false;
let persistTimer: ReturnType<typeof setTimeout> | null = null;
let notesPersistTimer: ReturnType<typeof setTimeout> | null = null;
let currentViewContext = 'init';
let bridgeProvider: BridgeHealthProvider | null = null;
let notesSink: NotesIssueSink | null = null;

/**
 * Scrubs API keys, Bearer tokens, OAuth tokens, passwords, and query-param secrets
 * before anything is stored in memory or persisted to localStorage.
 */
export function sanitizeDiagnosticText(input: unknown, maxLength = MAX_MESSAGE_LEN): string {
  if (input == null) return '';
  let text = typeof input === 'string' ? input : String(input);

  // Redact common API keys and tokens
  text = text
    .replace(/AIza[0-9A-Za-z_-]{20,}/g, '[REDACTED_GOOGLE_KEY]')
    .replace(/\bsk-[A-Za-z0-9_-]{16,}/g, '[REDACTED_SECRET_KEY]')
    .replace(/\bgh[pousr]_[A-Za-z0-9]{20,}/g, '[REDACTED_GH_TOKEN]')
    .replace(/\bya29\.[A-Za-z0-9._-]{16,}/g, '[REDACTED_OAUTH_TOKEN]')
    .replace(/\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, '[REDACTED_JWT]')
    .replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]{12,}/gi, '$1[REDACTED_TOKEN]')
    .replace(
      /([?&](?:key|api_key|apikey|token|access_token|secret|password|auth)=)[^&\s]+/gi,
      '$1[REDACTED]'
    )
    .replace(
      /((?:api[_-]?key|x-bridge-token|x-gemini-api-key|authorization|password|secret|token)\s*[:=]\s*["']?)[^\s"',;}]{6,}/gi,
      '$1[REDACTED]'
    )
    .replace(/-----BEGIN [A-Z ]+PRIVATE KEY-----[\s\S]*?-----END [A-Z ]+PRIVATE KEY-----/g, '[REDACTED_PRIVATE_KEY]');

  text = text.replace(/\s+/g, ' ').trim();
  if (text.length > maxLength) {
    return `${text.slice(0, maxLength - 3)}...`;
  }
  return text;
}

function sanitizeStack(rawStack: unknown): string | undefined {
  if (typeof rawStack !== 'string' || !rawStack.trim()) return undefined;
  const lines = rawStack
    .split('\n')
    .map((line) => sanitizeDiagnosticText(line, 180))
    .filter(Boolean)
    .slice(0, 6);
  if (lines.length === 0) return undefined;
  const joined = lines.join('\n');
  return joined.length > MAX_STACK_LEN ? `${joined.slice(0, MAX_STACK_LEN - 3)}...` : joined;
}

function sanitizeDetails(
  details?: Record<string, unknown>
): Record<string, string | number | boolean | null> | undefined {
  if (!details || typeof details !== 'object') return undefined;
  const out: Record<string, string | number | boolean | null> = {};
  let count = 0;
  for (const [rawKey, rawVal] of Object.entries(details)) {
    if (count >= 10) break;
    const key = rawKey.trim().slice(0, 48);
    if (!key) continue;
    if (/key|token|secret|password|auth|credential/i.test(key)) {
      out[key] = '[REDACTED]';
      count++;
      continue;
    }
    if (rawVal === null) {
      out[key] = null;
    } else if (typeof rawVal === 'boolean' || typeof rawVal === 'number') {
      out[key] = rawVal;
    } else if (typeof rawVal === 'string') {
      out[key] = sanitizeDiagnosticText(rawVal, 160);
    } else if (rawVal !== undefined) {
      out[key] = sanitizeDiagnosticText(JSON.stringify(rawVal), 160);
    }
    count++;
  }
  return Object.keys(out).length > 0 ? out : undefined;
}

function loadRingFromStorage(): void {
  if (initializedFromStorage) return;
  initializedFromStorage = true;
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') return;
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return;
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return;
    ringBuffer = parsed
      .filter(
        (item): item is DiagnosticEvent =>
          Boolean(item) &&
          typeof item === 'object' &&
          typeof item.fingerprint === 'string' &&
          typeof item.message === 'string' &&
          typeof item.category === 'string'
      )
      .slice(-MAX_EVENTS);
  } catch {
    ringBuffer = [];
  }
}

function loadPendingNotesFromStorage(): void {
  if (initializedNotesQueueFromStorage) return;
  initializedNotesQueueFromStorage = true;
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') return;
  try {
    const raw = localStorage.getItem(PENDING_NOTES_STORAGE_KEY);
    if (!raw) return;
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return;
    pendingNotesIssues = parsed
      .filter(
        (item): item is PendingNotesIssue =>
          Boolean(item) &&
          typeof item === 'object' &&
          typeof item.fingerprint === 'string' &&
          typeof item.message === 'string'
      )
      .slice(-MAX_PENDING_NOTES_ISSUES);
  } catch {
    pendingNotesIssues = [];
  }
}

function schedulePersist(): void {
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') return;
  if (persistTimer !== null) return;
  persistTimer = setTimeout(() => {
    persistTimer = null;
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(ringBuffer.slice(-MAX_EVENTS)));
    } catch {
      // Storage quota exceeded or unavailable; keep in-memory ring intact
    }
  }, 350);
}

function schedulePersistPendingNotes(): void {
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') return;
  if (notesPersistTimer !== null) return;
  notesPersistTimer = setTimeout(() => {
    notesPersistTimer = null;
    try {
      localStorage.setItem(
        PENDING_NOTES_STORAGE_KEY,
        JSON.stringify(pendingNotesIssues.slice(-MAX_PENDING_NOTES_ISSUES))
      );
    } catch {
      // ignore storage errors
    }
  }, 250);
}

function makeFingerprint(category: DiagnosticCategory, source: string, message: string): string {
  const normalizedMsg = message
    .toLowerCase()
    .replace(/\b\d{4,}\b/g, '#')
    .replace(/0x[0-9a-f]+/gi, '0x#')
    .slice(0, 140);
  return `${category}|${source.toLowerCase().slice(0, 48)}|${normalizedMsg}`;
}

function shouldIgnoreBenignBrowserNoise(message: string): boolean {
  const lower = message.toLowerCase();
  // Benign Chromium ResizeObserver or disabled Vite HMR websocket noise
  if (lower.includes('resizeobserver loop')) return true;
  if (lower.includes('vite') && lower.includes('websocket')) return true;
  if (lower.includes('aborterror') && lower.includes('user aborted')) return true;
  return false;
}

export function registerDiagnosticBridgeProvider(provider: BridgeHealthProvider): void {
  bridgeProvider = provider;
}

export function registerNotesIssueSink(sink: NotesIssueSink): void {
  notesSink = sink;
}

export function setDiagnosticViewContext(ctx: DiagnosticViewContext): void {
  const parts = [ctx.viewportMode, ctx.activePane, ctx.overlay && ctx.overlay !== 'none' ? `overlay:${ctx.overlay}` : '']
    .filter(Boolean);
  if (parts.length > 0) {
    currentViewContext = parts.join('/');
  }
}

export function recordDiagnosticEvent(input: {
  category: DiagnosticCategory;
  source: string;
  message: unknown;
  stack?: unknown;
  severity?: DiagnosticSeverity;
  details?: Record<string, unknown>;
}): void {
  loadRingFromStorage();

  const cleanMessage = sanitizeDiagnosticText(input.message, MAX_MESSAGE_LEN);
  if (!cleanMessage || shouldIgnoreBenignBrowserNoise(cleanMessage)) return;

  const cleanSource = sanitizeDiagnosticText(input.source || 'app', 64) || 'app';
  const cleanStack = sanitizeStack(input.stack);
  const cleanDetails = sanitizeDetails(input.details);
  const fingerprint = makeFingerprint(input.category, cleanSource, cleanMessage);
  const nowIso = new Date().toISOString();

  const existingIdx = ringBuffer.findIndex((item) => item.fingerprint === fingerprint);
  if (existingIdx !== -1) {
    const existing = ringBuffer[existingIdx];
    const updated: DiagnosticEvent = {
      ...existing,
      count: existing.count + 1,
      lastSeenAt: nowIso,
      viewContext: currentViewContext,
      ...(cleanStack && !existing.stack ? { stack: cleanStack } : {}),
      ...(cleanDetails ? { details: cleanDetails } : {}),
    };
    ringBuffer.splice(existingIdx, 1);
    ringBuffer.push(updated);
  } else {
    const entry: DiagnosticEvent = {
      id: `diag-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
      fingerprint,
      category: input.category,
      severity: input.severity ?? 'error',
      source: cleanSource,
      message: cleanMessage,
      ...(cleanStack ? { stack: cleanStack } : {}),
      viewContext: currentViewContext,
      count: 1,
      firstSeenAt: nowIso,
      lastSeenAt: nowIso,
      ...(cleanDetails ? { details: cleanDetails } : {}),
    };
    ringBuffer.push(entry);
    if (ringBuffer.length > MAX_EVENTS) {
      ringBuffer = ringBuffer.slice(-MAX_EVENTS);
    }
  }

  schedulePersist();

  // Synchronously record/deduplicate into silent external Notes export queue
  loadPendingNotesFromStorage();
  const noteIdx = pendingNotesIssues.findIndex((item) => item.fingerprint === fingerprint);
  let pendingEntry: PendingNotesIssue;
  if (noteIdx !== -1) {
    const prev = pendingNotesIssues[noteIdx];
    pendingEntry = {
      ...prev,
      count: prev.count + 1,
      lastSeenAt: nowIso,
      viewContext: currentViewContext,
      synced: false,
    };
    pendingNotesIssues.splice(noteIdx, 1);
    pendingNotesIssues.push(pendingEntry);
  } else {
    pendingEntry = {
      fingerprint,
      category: input.category,
      severity: input.severity ?? 'error',
      source: cleanSource,
      message: cleanMessage,
      viewContext: currentViewContext,
      count: 1,
      firstSeenAt: nowIso,
      lastSeenAt: nowIso,
      synced: false,
    };
    pendingNotesIssues.push(pendingEntry);
    if (pendingNotesIssues.length > MAX_PENDING_NOTES_ISSUES) {
      pendingNotesIssues = pendingNotesIssues.slice(-MAX_PENDING_NOTES_ISSUES);
    }
  }
  schedulePersistPendingNotes();

  if (isNativeApp() && notesSink?.recordNativeIssue) {
    void notesSink
      .recordNativeIssue({
        fingerprint: pendingEntry.fingerprint,
        category: pendingEntry.category,
        severity: pendingEntry.severity,
        source: pendingEntry.source,
        message: pendingEntry.message,
        timestamp: pendingEntry.lastSeenAt,
      })
      .catch(() => {});
  }
}

export function getPendingNotesIssueCount(): number {
  loadPendingNotesFromStorage();
  let count = 0;
  for (const item of pendingNotesIssues) {
    if (!item.synced) count++;
  }
  return count;
}

export function formatUnsyncedIssuesForNotes(): {
  title: string;
  body: string;
  fingerprints: string[];
  count: number;
} {
  loadPendingNotesFromStorage();
  const unsynced = pendingNotesIssues.filter((item) => !item.synced);
  if (unsynced.length === 0) {
    return { title: '', body: '', fingerprints: [], count: 0 };
  }
  const now = new Date();
  const dateTag = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(
    now.getDate()
  ).padStart(2, '0')} ${String(now.getHours()).padStart(2, '0')}:${String(
    now.getMinutes()
  ).padStart(2, '0')}`;
  const title = `JARVIS Diagnostics — ${dateTag}`;
  const lines: string[] = [];
  const fingerprints: string[] = [];
  unsynced.forEach((item, idx) => {
    fingerprints.push(item.fingerprint);
    const repeatSuffix = item.count > 1 ? ` x${item.count}` : '';
    lines.push(
      `[${idx + 1}] ${item.category} (${item.source})${repeatSuffix}\n${item.message}\nContext: ${item.viewContext} | Last: ${item.lastSeenAt}`
    );
  });
  return {
    title,
    body: lines.join('\n\n'),
    fingerprints,
    count: unsynced.length,
  };
}

export function markPendingNotesIssuesSynced(fingerprints: string[]): void {
  loadPendingNotesFromStorage();
  if (!fingerprints || fingerprints.length === 0) return;
  const targetSet = new Set(fingerprints);
  let changed = false;
  pendingNotesIssues = pendingNotesIssues.map((item) => {
    if (targetSet.has(item.fingerprint) && !item.synced) {
      changed = true;
      return { ...item, synced: true };
    }
    return item;
  });
  if (changed) {
    try {
      if (typeof window !== 'undefined' && typeof localStorage !== 'undefined') {
        localStorage.setItem(
          PENDING_NOTES_STORAGE_KEY,
          JSON.stringify(pendingNotesIssues.slice(-MAX_PENDING_NOTES_ISSUES))
        );
      }
    } catch {
      schedulePersistPendingNotes();
    }
  }
}

export async function flushPendingIssuesToExternalNotes(force = false): Promise<{
  flushed: boolean;
  deferred?: boolean;
  count: number;
  message?: string;
}> {
  const formatted = formatUnsyncedIssuesForNotes();
  if (!notesSink?.flushIssuesToNotes) {
    return { flushed: false, count: formatted.count, message: 'Notes sink unavailable.' };
  }
  try {
    const res = await notesSink.flushIssuesToNotes({
      force,
      noteTitle: formatted.title,
      noteBody: formatted.body,
      fingerprints: formatted.fingerprints,
    });
    if (res.success && formatted.fingerprints.length > 0) {
      markPendingNotesIssuesSynced(formatted.fingerprints);
    }
    return {
      flushed: Boolean(res.success),
      deferred: Boolean(res.deferred),
      count: formatted.count,
      message: res.message,
    };
  } catch (err) {
    return {
      flushed: false,
      count: formatted.count,
      message: err instanceof Error ? err.message : 'Flush failed.',
    };
  }
}

export function getDiagnosticEvents(limit = 35): DiagnosticEvent[] {
  loadRingFromStorage();
  const safeLimit = Math.max(1, Math.min(MAX_EVENTS, Math.floor(limit)));
  return ringBuffer.slice(-safeLimit).reverse();
}

export function getDiagnosticEventCount(): { uniqueEvents: number; totalOccurrences: number } {
  loadRingFromStorage();
  let totalOccurrences = 0;
  for (const item of ringBuffer) {
    totalOccurrences += item.count;
  }
  return { uniqueEvents: ringBuffer.length, totalOccurrences };
}

export function clearDiagnosticEvents(): void {
  ringBuffer = [];
  initializedFromStorage = true;
  if (typeof window !== 'undefined' && typeof localStorage !== 'undefined') {
    try {
      localStorage.removeItem(STORAGE_KEY);
    } catch {
      // ignore
    }
  }
}

export function installGlobalDiagnosticListeners(): void {
  loadRingFromStorage();
  if (globalListenersInstalled || typeof window === 'undefined') return;
  globalListenersInstalled = true;

  window.addEventListener('error', (event: ErrorEvent) => {
    const err = event.error as Error | undefined;
    const location = event.filename
      ? `${event.filename.split('/').slice(-2).join('/')}:${event.lineno || 0}:${event.colno || 0}`
      : 'window.onerror';
    recordDiagnosticEvent({
      category: 'runtime_error',
      source: location,
      message: err?.message || event.message || 'Unhandled runtime error',
      stack: err?.stack,
      details: {
        line: event.lineno || 0,
        col: event.colno || 0,
      },
    });
  });

  window.addEventListener('unhandledrejection', (event: PromiseRejectionEvent) => {
    const reason = event.reason;
    const isErr = reason instanceof Error;
    const msg = isErr
      ? reason.message
      : typeof reason === 'string'
        ? reason
        : reason && typeof reason === 'object' && 'message' in reason
          ? String((reason as { message: unknown }).message)
          : String(reason || 'Unhandled promise rejection');
    const isTimeout = /timeout|timed out|deadline/i.test(msg);
    recordDiagnosticEvent({
      category: isTimeout ? 'timeout_error' : 'unhandled_rejection',
      source: 'unhandledrejection',
      message: msg,
      stack: isErr ? reason.stack : undefined,
    });
  });

  // Expose strictly read-only debug accessor on window for developer console verification
  try {
    const debugHandle = Object.freeze({
      getEvents: (limit = 35) => getDiagnosticEvents(limit),
      getCounts: () => getDiagnosticEventCount(),
      getSnapshot: () => collectLiveCapabilitySnapshot(),
    });
    (window as unknown as Record<string, unknown>).__JARVIS_DIAGNOSTICS__ = debugHandle;
  } catch {
    // ignore
  }
}

async function queryBrowserPermission(name: string): Promise<string> {
  if (typeof navigator === 'undefined' || !navigator.permissions?.query) {
    return 'unknown';
  }
  try {
    const status = await navigator.permissions.query({ name: name as PermissionName });
    return status.state || 'unknown';
  } catch {
    return 'unsupported_or_unknown';
  }
}

function estimateLocalStorageStatus(): {
  available: boolean;
  keyCount: number;
  approxBytes: number;
  memoryCount: number;
  navigationGuideCount: number;
  savedMessageCount: number;
} {
  if (typeof window === 'undefined' || typeof localStorage === 'undefined') {
    return {
      available: false,
      keyCount: 0,
      approxBytes: 0,
      memoryCount: 0,
      navigationGuideCount: 0,
      savedMessageCount: 0,
    };
  }
  try {
    let approxBytes = 0;
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (!k) continue;
      const v = localStorage.getItem(k) || '';
      approxBytes += (k.length + v.length) * 2;
    }
    const safeCountArray = (key: string): number => {
      try {
        const raw = localStorage.getItem(key);
        if (!raw) return 0;
        const parsed = JSON.parse(raw);
        return Array.isArray(parsed) ? parsed.length : 0;
      } catch {
        return 0;
      }
    };
    return {
      available: true,
      keyCount: localStorage.length,
      approxBytes,
      memoryCount: safeCountArray('jarvis_memories_v2'),
      navigationGuideCount: safeCountArray('jarvis_navigation_guides_v1'),
      savedMessageCount: safeCountArray('jarvis_messages_v2'),
    };
  } catch {
    return {
      available: false,
      keyCount: 0,
      approxBytes: 0,
      memoryCount: 0,
      navigationGuideCount: 0,
      savedMessageCount: 0,
    };
  }
}

export interface LiveCapabilitySnapshot {
  capturedAt: string;
  platform: {
    runtime: 'android_capacitor_apk' | 'web_browser';
    viewportShell: 'mobile' | 'desktop_command_center';
    viewportWidth: number;
    viewportHeight: number;
    online: boolean;
    activeViewContext: string;
    hasCustomGeminiKey: boolean;
  };
  pcBridge: {
    online: boolean;
    url: string;
    latencyMs?: number;
    version?: string;
    platform?: string;
    error?: string;
  };
  permissions: {
    microphone: string;
    camera: string;
    notifications: string;
    nativeAndroid: Record<string, unknown> | null;
  };
  offlineVoicePack: {
    voiceId: string;
    status: string;
    progressPercent: number;
    errorMessage: string | null;
  };
  storage: {
    available: boolean;
    keyCount: number;
    approxBytes: number;
    memoryCount: number;
    navigationGuideCount: number;
    savedMessageCount: number;
  };
  activeBlockers: string[];
}

export async function collectLiveCapabilitySnapshot(): Promise<LiveCapabilitySnapshot> {
  const native = isNativeApp();
  const width = typeof window !== 'undefined' ? window.innerWidth : 0;
  const height = typeof window !== 'undefined' ? window.innerHeight : 0;
  const isMobileShell = width < 768 || (native && width < 900);
  const online = typeof navigator !== 'undefined' ? navigator.onLine : true;

  const [micPerm, camPerm, notifPerm, bridgeStatus, nativePerms] = await Promise.all([
    queryBrowserPermission('microphone'),
    queryBrowserPermission('camera'),
    queryBrowserPermission('notifications'),
    bridgeProvider
      ? bridgeProvider.getCachedOrQuickHealth().catch((err) => ({
          online: false,
          url: 'unconfigured',
          error: sanitizeDiagnosticText(err, 120),
        }))
      : Promise.resolve({ online: false, url: 'unregistered' }),
    native && bridgeProvider?.getNativePermissions
      ? bridgeProvider.getNativePermissions().catch(() => null)
      : Promise.resolve(null),
  ]);

  const piper = getPiperEngineSnapshot();
  const storage = estimateLocalStorageStatus();

  const activeBlockers: string[] = [];
  if (!online) {
    activeBlockers.push('Device is currently offline: cloud AI and web search are unavailable.');
  }
  if (!bridgeStatus.online) {
    activeBlockers.push(
      'Local PC Bridge is offline: Windows/desktop OS automation is unavailable, and PC-side source inspection is offline.'
    );
  }
  if (micPerm === 'denied') {
    activeBlockers.push('Microphone permission is denied: voice dictation and Live Voice cannot capture audio.');
  }
  if (camPerm === 'denied') {
    activeBlockers.push('Camera permission is denied: Live Camera Vision and camera snapshots are blocked.');
  }
  if (native && nativePerms) {
    if (nativePerms.accessibilityEnabled === false) {
      activeBlockers.push(
        'Android Accessibility Service is disabled: on-screen UI automation, WhatsApp/Instagram/Telegram sending, and screen inspection are blocked.'
      );
    }
    if (nativePerms.callPhoneGranted === false) {
      activeBlockers.push('Android CALL_PHONE permission is not granted: direct phone calling is blocked.');
    }
    if (nativePerms.readContactsGranted === false) {
      activeBlockers.push('Android READ_CONTACTS permission is not granted: native phonebook lookup is unavailable.');
    }
  }
  if (!native) {
    activeBlockers.push(
      'Running in web browser (not native Android APK): native Android Accessibility, PackageManager app control, and Android foreground voice service are unavailable.'
    );
  }
  if (piper.status === 'error' && piper.errorMessage) {
    activeBlockers.push(`Offline Piper TTS error: ${sanitizeDiagnosticText(piper.errorMessage, 140)}`);
  }

  return {
    capturedAt: new Date().toISOString(),
    platform: {
      runtime: native ? 'android_capacitor_apk' : 'web_browser',
      viewportShell: isMobileShell ? 'mobile' : 'desktop_command_center',
      viewportWidth: width,
      viewportHeight: height,
      online,
      activeViewContext: currentViewContext,
      hasCustomGeminiKey: Boolean(getCustomApiKey()),
    },
    pcBridge: bridgeStatus,
    permissions: {
      microphone: micPerm,
      camera: camPerm,
      notifications: notifPerm,
      nativeAndroid: nativePerms,
    },
    offlineVoicePack: {
      voiceId: piper.voiceId,
      status: piper.status,
      progressPercent: piper.progressPercent,
      errorMessage: piper.errorMessage ? sanitizeDiagnosticText(piper.errorMessage, 160) : null,
    },
    storage,
    activeBlockers,
  };
}
