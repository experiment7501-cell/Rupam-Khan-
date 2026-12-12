import type {
  ChatMediaAttachment,
  ChatSessionMode,
  ChatSessionRecord,
  Message,
} from '../types';
import {
  generateFallbackSessionTitle,
  sanitizePreviewText,
} from './sessionTitleGenerator';

const DB_NAME = 'jarvis_chat_vault_db';
const DB_VERSION = 1;

const STORE_SESSIONS = 'chat_sessions';
const STORE_MESSAGES = 'chat_messages';
const STORE_MEDIA_BLOBS = 'media_blobs';

export const ACTIVE_SESSION_STORAGE_KEY = 'jarvis_active_session_id_v1';
export const LEGACY_MESSAGES_STORAGE_KEY = 'jarvis_messages_v2';
export const LEGACY_HISTORY_STORAGE_KEY = 'jarvis_chat_history_v1';
const MIGRATION_FLAG_KEY = 'jarvis_chat_vault_migrated_v1';

interface PersistedMessageRecord extends Message {
  sessionId: string;
}

interface PersistedMediaBlobRecord {
  id: string;
  sessionId: string;
  messageId: string;
  blob: Blob;
  mimeType: string;
  name: string;
  sizeBytes: number;
  createdAt: number;
}

export interface ChatSessionSearchHit {
  session: ChatSessionRecord;
  matchedSnippet?: string;
}

export interface ChatHistoryBackupExport {
  sessionsJson: string;
  messagesJson: string;
  legacyHistoryJson: string;
  sessionsCount: number;
  messagesCount: number;
}

let dbPromise: Promise<IDBDatabase | null> | null = null;
let initPromise: Promise<void> | null = null;

// In-memory fallback store if browser blocks IndexedDB (e.g., strict private mode)
let useMemoryFallback = false;
const memSessions = new Map<string, ChatSessionRecord>();
const memMessages = new Map<string, PersistedMessageRecord>();
const memBlobs = new Map<string, PersistedMediaBlobRecord>();

// Track hydrated blob: Object URLs per session so switching or deleting never leaks memory
const hydratedSessionObjectUrls = new Map<string, Set<string>>();

export function createSessionUuid(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === 'x' ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

export function getSavedActiveSessionId(): string | null {
  try {
    const raw = window.localStorage.getItem(ACTIVE_SESSION_STORAGE_KEY);
    return raw && raw.trim() ? raw.trim() : null;
  } catch {
    return null;
  }
}

export function saveActiveSessionId(sessionId: string | null): void {
  try {
    if (sessionId && sessionId.trim()) {
      window.localStorage.setItem(ACTIVE_SESSION_STORAGE_KEY, sessionId.trim());
    } else {
      window.localStorage.removeItem(ACTIVE_SESSION_STORAGE_KEY);
    }
  } catch {
    // ignore storage errors
  }
}

function registerHydratedObjectUrl(sessionId: string, url: string): void {
  if (!url.startsWith('blob:')) return;
  let set = hydratedSessionObjectUrls.get(sessionId);
  if (!set) {
    set = new Set();
    hydratedSessionObjectUrls.set(sessionId, set);
  }
  set.add(url);
}

export function revokeHydratedUrlsForSession(sessionId: string): void {
  const set = hydratedSessionObjectUrls.get(sessionId);
  if (!set) return;
  for (const url of set) {
    try {
      URL.revokeObjectURL(url);
    } catch {
      // ignore
    }
  }
  set.clear();
  hydratedSessionObjectUrls.delete(sessionId);
}

export function revokeAllHydratedUrls(): void {
  for (const sessionId of Array.from(hydratedSessionObjectUrls.keys())) {
    revokeHydratedUrlsForSession(sessionId);
  }
}

function openDatabase(): Promise<IDBDatabase | null> {
  if (useMemoryFallback) return Promise.resolve(null);
  if (typeof window === 'undefined' || typeof indexedDB === 'undefined') {
    useMemoryFallback = true;
    return Promise.resolve(null);
  }
  if (dbPromise) return dbPromise;

  dbPromise = new Promise<IDBDatabase | null>((resolve) => {
    try {
      const request = indexedDB.open(DB_NAME, DB_VERSION);

      request.onupgradeneeded = () => {
        const db = request.result;
        if (!db.objectStoreNames.contains(STORE_SESSIONS)) {
          const store = db.createObjectStore(STORE_SESSIONS, { keyPath: 'id' });
          store.createIndex('updatedAt', 'updatedAt', { unique: false });
          store.createIndex('isPinned', 'isPinned', { unique: false });
        }

        if (!db.objectStoreNames.contains(STORE_MESSAGES)) {
          const store = db.createObjectStore(STORE_MESSAGES, { keyPath: 'id' });
          store.createIndex('sessionId', 'sessionId', { unique: false });
          store.createIndex('timestamp', 'timestamp', { unique: false });
          store.createIndex('by_session_timestamp', ['sessionId', 'timestamp'], {
            unique: false,
          });
        }

        if (!db.objectStoreNames.contains(STORE_MEDIA_BLOBS)) {
          const store = db.createObjectStore(STORE_MEDIA_BLOBS, { keyPath: 'id' });
          store.createIndex('sessionId', 'sessionId', { unique: false });
          store.createIndex('messageId', 'messageId', { unique: false });
        }
      };

      request.onsuccess = () => {
        const db = request.result;
        db.onversionchange = () => {
          db.close();
          dbPromise = null;
        };
        resolve(db);
      };

      request.onerror = () => {
        useMemoryFallback = true;
        resolve(null);
      };

      request.onblocked = () => {
        useMemoryFallback = true;
        resolve(null);
      };
    } catch {
      useMemoryFallback = true;
      resolve(null);
    }
  });

  return dbPromise;
}

function requestToPromise<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('IndexedDB request failed'));
  });
}

function transactionDone(tx: IDBTransaction): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error ?? new Error('IndexedDB transaction failed'));
    tx.onabort = () => reject(tx.error ?? new Error('IndexedDB transaction aborted'));
  });
}

function base64ToBlob(base64: string, mimeType = 'image/jpeg'): Blob | null {
  try {
    const clean = base64.includes(',') ? base64.slice(base64.indexOf(',') + 1) : base64;
    const binary = atob(clean);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) {
      bytes[i] = binary.charCodeAt(i);
    }
    return new Blob([bytes], { type: mimeType || 'image/jpeg' });
  } catch {
    return null;
  }
}

function normalizeRole(raw: unknown): 'user' | 'ai' | 'system' {
  if (raw === 'user') return 'user';
  if (raw === 'system') return 'system';
  return 'ai';
}

function normalizeMode(raw: unknown): ChatSessionMode {
  if (raw === 'voice' || raw === 'live_call' || raw === 'live_vision') return raw;
  return 'chat';
}

/**
 * Extracts image payloads from a Message into `media_blobs` records and returns a
 * lean, serializable message record without bloated inline base64 strings.
 */
function prepareMessageForStorage(
  sessionId: string,
  msg: Message
): { record: PersistedMessageRecord; blobs: PersistedMediaBlobRecord[] } {
  const blobs: PersistedMediaBlobRecord[] = [];
  let attachments: ChatMediaAttachment[] | undefined;

  if (msg.attachments && msg.attachments.length > 0) {
    attachments = msg.attachments.map((att) => {
      if (att.kind === 'image') {
        const blobId = att.mediaBlobId || `blob-${msg.id}-${att.id}`;
        const sourceBase64 =
          att.dataBase64 ||
          (att.previewUrl?.startsWith('data:image/') ? att.previewUrl : undefined);
        if (sourceBase64) {
          const blob = base64ToBlob(sourceBase64, att.mimeType || 'image/jpeg');
          if (blob) {
            blobs.push({
              id: blobId,
              sessionId,
              messageId: msg.id,
              blob,
              mimeType: att.mimeType || 'image/jpeg',
              name: att.name || 'photo.jpg',
              sizeBytes: blob.size || att.sizeBytes,
              createdAt: msg.timestamp || Date.now(),
            });
          }
        }
        return {
          id: att.id,
          kind: 'image',
          mimeType: att.mimeType || 'image/jpeg',
          name: att.name || 'photo.jpg',
          sizeBytes: att.sizeBytes,
          previewUrl: '',
          uploadMode: att.uploadMode || 'inline',
          mediaBlobId: blobId,
        };
      }

      // Video attachments keep lightweight metadata + optional Gemini fileUri
      return {
        id: att.id,
        kind: 'video',
        mimeType: att.mimeType,
        name: att.name,
        sizeBytes: att.sizeBytes,
        previewUrl: '',
        ...(att.fileUri ? { fileUri: att.fileUri } : {}),
        uploadMode: att.uploadMode,
      };
    });
  } else if (msg.imagePreview) {
    const blobId = `blob-${msg.id}-legacy-img`;
    const blob = base64ToBlob(msg.imagePreview, 'image/jpeg');
    if (blob) {
      blobs.push({
        id: blobId,
        sessionId,
        messageId: msg.id,
        blob,
        mimeType: 'image/jpeg',
        name: 'Captured photo.jpg',
        sizeBytes: blob.size,
        createdAt: msg.timestamp || Date.now(),
      });
      attachments = [
        {
          id: `att-${msg.id}`,
          kind: 'image',
          mimeType: 'image/jpeg',
          name: 'Captured photo.jpg',
          sizeBytes: blob.size,
          previewUrl: '',
          uploadMode: 'inline',
          mediaBlobId: blobId,
        },
      ];
    }
  }

  const { imagePreview: _stripImg, ...rest } = msg;
  const record: PersistedMessageRecord = {
    ...rest,
    sessionId,
    ...(attachments && attachments.length > 0 ? { attachments } : { attachments: undefined }),
  };

  return { record, blobs };
}

function computeSessionSummaryFromMessages(
  messages: Message[],
  fallbackPreview = ''
): { messageCount: number; lastMessagePreview: string; lastTimestamp: number } {
  const nonSystem = messages.filter((m) => m.role !== 'system');
  let lastPreview = fallbackPreview;
  let lastTimestamp = 0;

  for (let i = nonSystem.length - 1; i >= 0; i -= 1) {
    const m = nonSystem[i];
    if (m.timestamp > lastTimestamp) lastTimestamp = m.timestamp;
    if (!lastPreview && m.text.trim()) {
      lastPreview = sanitizePreviewText(m.text);
    } else if (i === nonSystem.length - 1 && m.text.trim()) {
      lastPreview = sanitizePreviewText(m.text);
    }
  }

  if (!lastPreview && nonSystem.length > 0) {
    const last = nonSystem[nonSystem.length - 1];
    if (last.attachments?.length) {
      lastPreview = last.attachments[0].kind === 'video' ? 'Shared a video' : 'Shared a photo';
    }
  }

  return {
    messageCount: nonSystem.length,
    lastMessagePreview: lastPreview,
    lastTimestamp,
  };
}

function sortSessionsList(sessions: ChatSessionRecord[]): ChatSessionRecord[] {
  return [...sessions].sort((a, b) => {
    if (a.isPinned !== b.isPinned) return a.isPinned ? -1 : 1;
    if (a.isPinned && b.isPinned) {
      return (b.pinnedAt ?? b.updatedAt) - (a.pinnedAt ?? a.updatedAt);
    }
    return b.updatedAt - a.updatedAt;
  });
}

function readLegacyMessagesFromLocalStorage(): Message[] {
  try {
    const rawV2 = window.localStorage.getItem(LEGACY_MESSAGES_STORAGE_KEY);
    const rawV1 = window.localStorage.getItem(LEGACY_HISTORY_STORAGE_KEY);
    const raw = rawV2 || rawV1;
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
      .map((item, idx) => ({
        id:
          typeof item.id === 'string' && item.id.trim()
            ? item.id
            : `legacy-${Date.now().toString(36)}-${idx}`,
        role: normalizeRole(item.role),
        text: typeof item.text === 'string' ? item.text : '',
        timestamp:
          typeof item.timestamp === 'number' && Number.isFinite(item.timestamp)
            ? item.timestamp
            : Date.now() - (parsed.length - idx) * 1000,
        ...(typeof item.imagePreview === 'string' ? { imagePreview: item.imagePreview } : {}),
        ...(Array.isArray(item.attachments)
          ? { attachments: item.attachments as ChatMediaAttachment[] }
          : {}),
        ...(Array.isArray(item.groundingUrls) ? { groundingUrls: item.groundingUrls } : {}),
        ...(Array.isArray(item.webSearchQueries)
          ? { webSearchQueries: item.webSearchQueries.filter((q): q is string => typeof q === 'string') }
          : {}),
        ...(Array.isArray(item.automationLogs) ? { automationLogs: item.automationLogs } : {}),
        ...(typeof item.isError === 'boolean' ? { isError: item.isError } : {}),
      }))
      .filter((m) => Boolean(m.text.trim() || m.imagePreview || m.attachments?.length));
  } catch {
    return [];
  }
}

/**
 * Initializes the IndexedDB vault and performs a one-time non-destructive migration
 * of any pre-existing legacy localStorage chat messages into "Previous Conversation".
 */
export async function initChatHistoryVault(): Promise<void> {
  if (initPromise) return initPromise;

  initPromise = (async () => {
    await openDatabase();
    const existingSessions = await listSessions();
    let alreadyMigrated = false;
    try {
      alreadyMigrated = window.localStorage.getItem(MIGRATION_FLAG_KEY) === '1';
    } catch {
      alreadyMigrated = false;
    }

    if (existingSessions.length === 0 && !alreadyMigrated) {
      const legacyMessages = readLegacyMessagesFromLocalStorage();
      if (legacyMessages.length > 0) {
        const firstTs = legacyMessages[0]?.timestamp || Date.now();
        const lastTs = legacyMessages[legacyMessages.length - 1]?.timestamp || firstTs;
        const summary = computeSessionSummaryFromMessages(legacyMessages);
        const session: ChatSessionRecord = {
          id: createSessionUuid(),
          title: 'Previous Conversation',
          isTitleCustom: false,
          isPinned: false,
          pinnedAt: null,
          mode: 'chat',
          lastMessagePreview: summary.lastMessagePreview,
          messageCount: summary.messageCount,
          createdAt: firstTs,
          updatedAt: Math.max(firstTs, lastTs),
        };
        await putSessionRecord(session);
        await syncSessionMessages(session.id, legacyMessages, {
          title: session.title,
          createdAt: session.createdAt,
          updatedAt: session.updatedAt,
        });
        saveActiveSessionId(session.id);
      }
      try {
        window.localStorage.setItem(MIGRATION_FLAG_KEY, '1');
      } catch {
        // ignore
      }
    }
  })();

  return initPromise;
}

async function putSessionRecord(session: ChatSessionRecord): Promise<void> {
  const db = await openDatabase();
  if (!db) {
    memSessions.set(session.id, session);
    return;
  }
  const tx = db.transaction(STORE_SESSIONS, 'readwrite');
  tx.objectStore(STORE_SESSIONS).put(session);
  await transactionDone(tx);
}

export async function listSessions(): Promise<ChatSessionRecord[]> {
  const db = await openDatabase();
  if (!db) {
    return sortSessionsList(Array.from(memSessions.values()));
  }
  const tx = db.transaction(STORE_SESSIONS, 'readonly');
  const all = await requestToPromise(tx.objectStore(STORE_SESSIONS).getAll());
  return sortSessionsList((all as ChatSessionRecord[]) || []);
}

export async function getSessionById(sessionId: string): Promise<ChatSessionRecord | null> {
  if (!sessionId) return null;
  const db = await openDatabase();
  if (!db) {
    return memSessions.get(sessionId) ?? null;
  }
  const tx = db.transaction(STORE_SESSIONS, 'readonly');
  const found = await requestToPromise(tx.objectStore(STORE_SESSIONS).get(sessionId));
  return (found as ChatSessionRecord | undefined) ?? null;
}

export async function createSession(params: {
  id?: string;
  firstPrompt?: string;
  title?: string;
  isTitleCustom?: boolean;
  mode?: ChatSessionMode;
  createdAt?: number;
}): Promise<ChatSessionRecord> {
  const now = params.createdAt ?? Date.now();
  const mode: ChatSessionMode = params.mode ?? 'chat';
  const title =
    params.title?.trim() || generateFallbackSessionTitle(params.firstPrompt || '', mode);

  const session: ChatSessionRecord = {
    id: params.id || createSessionUuid(),
    title,
    isTitleCustom: Boolean(params.isTitleCustom),
    isPinned: false,
    pinnedAt: null,
    mode,
    lastMessagePreview: sanitizePreviewText(params.firstPrompt || ''),
    messageCount: 0,
    createdAt: now,
    updatedAt: now,
  };

  await putSessionRecord(session);
  return session;
}

/**
 * Loads all messages for a session sorted chronologically and hydrates any stored
 * image Blobs into fresh `blob:` object URLs managed for that session's lifecycle.
 */
export async function loadSessionMessages(sessionId: string): Promise<Message[]> {
  if (!sessionId) return [];
  revokeHydratedUrlsForSession(sessionId);

  const db = await openDatabase();
  let rawMessages: PersistedMessageRecord[] = [];
  const blobMap = new Map<string, PersistedMediaBlobRecord>();

  if (!db) {
    rawMessages = Array.from(memMessages.values())
      .filter((m) => m.sessionId === sessionId)
      .sort((a, b) => a.timestamp - b.timestamp);
    for (const rec of memBlobs.values()) {
      if (rec.sessionId === sessionId) {
        blobMap.set(rec.id, rec);
      }
    }
  } else {
    const tx = db.transaction([STORE_MESSAGES, STORE_MEDIA_BLOBS], 'readonly');
    const msgStore = tx.objectStore(STORE_MESSAGES);
    const blobStore = tx.objectStore(STORE_MEDIA_BLOBS);

    const [fetchedMsgs, fetchedBlobs] = await Promise.all([
      requestToPromise(msgStore.index('sessionId').getAll(sessionId)),
      requestToPromise(blobStore.index('sessionId').getAll(sessionId)),
    ]);

    rawMessages = ((fetchedMsgs as PersistedMessageRecord[]) || []).sort(
      (a, b) => a.timestamp - b.timestamp
    );
    for (const b of (fetchedBlobs as PersistedMediaBlobRecord[]) || []) {
      blobMap.set(b.id, b);
    }
  }

  return rawMessages.map((msg) => {
    if (!msg.attachments || msg.attachments.length === 0) return msg;
    const hydratedAttachments: ChatMediaAttachment[] = msg.attachments.map((att) => {
      if (att.kind === 'image' && att.mediaBlobId) {
        const blobRec = blobMap.get(att.mediaBlobId);
        if (blobRec?.blob) {
          const url = URL.createObjectURL(blobRec.blob);
          registerHydratedObjectUrl(sessionId, url);
          return {
            ...att,
            previewUrl: url,
          };
        }
      }
      return att;
    });
    return {
      ...msg,
      attachments: hydratedAttachments,
    };
  });
}

/**
 * Syncs a session's complete message array to IndexedDB, persisting new image Blobs
 * and pruning any dropped messages + their orphaned Blobs (e.g. after Edit or Retry).
 */
export async function syncSessionMessages(
  sessionId: string,
  messages: Message[],
  sessionPatch?: Partial<ChatSessionRecord>
): Promise<ChatSessionRecord | null> {
  if (!sessionId) return null;

  const existingSession = await getSessionById(sessionId);
  const now = Date.now();
  const summary = computeSessionSummaryFromMessages(
    messages,
    existingSession?.lastMessagePreview || ''
  );

  const prepared = messages.map((m) => prepareMessageForStorage(sessionId, m));
  const nextMessageIds = new Set(prepared.map((p) => p.record.id));
  const nextBlobIds = new Set<string>();
  for (const p of prepared) {
    for (const att of p.record.attachments || []) {
      if (att.mediaBlobId) nextBlobIds.add(att.mediaBlobId);
    }
  }

  const nextSession: ChatSessionRecord = {
    id: sessionId,
    title: sessionPatch?.title ?? existingSession?.title ?? 'New Conversation',
    isTitleCustom: sessionPatch?.isTitleCustom ?? existingSession?.isTitleCustom ?? false,
    isPinned: sessionPatch?.isPinned ?? existingSession?.isPinned ?? false,
    pinnedAt:
      sessionPatch?.pinnedAt !== undefined
        ? sessionPatch.pinnedAt
        : existingSession?.pinnedAt ?? null,
    mode: sessionPatch?.mode ?? existingSession?.mode ?? 'chat',
    lastMessagePreview:
      sessionPatch?.lastMessagePreview ??
      (summary.lastMessagePreview || existingSession?.lastMessagePreview || ''),
    messageCount: summary.messageCount,
    createdAt: sessionPatch?.createdAt ?? existingSession?.createdAt ?? now,
    updatedAt:
      sessionPatch?.updatedAt ??
      Math.max(
        existingSession?.updatedAt ?? 0,
        summary.lastTimestamp || existingSession?.updatedAt || now
      ),
  };

  const db = await openDatabase();
  if (!db) {
    memSessions.set(sessionId, nextSession);
    for (const [id, rec] of Array.from(memMessages.entries())) {
      if (rec.sessionId === sessionId && !nextMessageIds.has(id)) {
        memMessages.delete(id);
      }
    }
    for (const [id, blobRec] of Array.from(memBlobs.entries())) {
      if (blobRec.sessionId === sessionId && !nextBlobIds.has(id)) {
        memBlobs.delete(id);
      }
    }
    for (const p of prepared) {
      memMessages.set(p.record.id, p.record);
      for (const b of p.blobs) {
        memBlobs.set(b.id, b);
      }
    }
    return nextSession;
  }

  const tx = db.transaction(
    [STORE_SESSIONS, STORE_MESSAGES, STORE_MEDIA_BLOBS],
    'readwrite'
  );
  const sessionStore = tx.objectStore(STORE_SESSIONS);
  const msgStore = tx.objectStore(STORE_MESSAGES);
  const blobStore = tx.objectStore(STORE_MEDIA_BLOBS);

  const [existingMsgs, existingBlobs] = await Promise.all([
    requestToPromise(msgStore.index('sessionId').getAllKeys(sessionId)),
    requestToPromise(blobStore.index('sessionId').getAllKeys(sessionId)),
  ]);

  for (const key of (existingMsgs as IDBValidKey[]) || []) {
    if (typeof key === 'string' && !nextMessageIds.has(key)) {
      msgStore.delete(key);
    }
  }
  for (const key of (existingBlobs as IDBValidKey[]) || []) {
    if (typeof key === 'string' && !nextBlobIds.has(key)) {
      blobStore.delete(key);
    }
  }

  for (const p of prepared) {
    msgStore.put(p.record);
    for (const b of p.blobs) {
      blobStore.put(b);
    }
  }
  sessionStore.put(nextSession);

  await transactionDone(tx);
  return nextSession;
}

const appendTurnQueues = new Map<string, Promise<unknown>>();

/**
 * Atomically appends a completed turn (used by Live Voice Call, Background Voice,
 * and Live Camera) to an existing or newly created session without touching other sessions.
 * Serialized per sessionId so rapid back-to-back Live Voice/Camera turns never race.
 */
export async function appendTurnToSession(params: {
  sessionId: string | null;
  mode: ChatSessionMode;
  userText: string;
  aiText: string;
  timestamp: number;
}): Promise<{ session: ChatSessionRecord; isNewSession: boolean; userMsg: Message | null; aiMsg: Message | null } | null> {
  const cleanUser = params.userText.trim();
  const cleanAi = params.aiText.trim();
  if (!cleanUser && !cleanAi) return null;

  const targetId = params.sessionId || createSessionUuid();
  const prevChain = appendTurnQueues.get(targetId) ?? Promise.resolve();

  const task = prevChain
    .catch(() => {})
    .then(async () => {
      let existing = await getSessionById(targetId);
      const isNewSession = !existing;
      if (!existing) {
        existing = await createSession({
          id: targetId,
          firstPrompt: cleanUser || cleanAi,
          mode: params.mode,
          createdAt: params.timestamp,
        });
      }

      const additions: PersistedMessageRecord[] = [];
      let userMsg: Message | null = null;
      let aiMsg: Message | null = null;

      if (cleanUser) {
        userMsg = {
          id: `turn-u-${params.timestamp.toString(36)}-${Math.random().toString(36).slice(2, 7)}`,
          sessionId: existing.id,
          role: 'user',
          text: cleanUser,
          timestamp: params.timestamp,
        };
        additions.push(userMsg as PersistedMessageRecord);
      }
      if (cleanAi) {
        aiMsg = {
          id: `turn-a-${(params.timestamp + 1).toString(36)}-${Math.random().toString(36).slice(2, 7)}`,
          sessionId: existing.id,
          role: 'ai',
          text: cleanAi,
          timestamp: params.timestamp + 1,
        };
        additions.push(aiMsg as PersistedMessageRecord);
      }

      const nextPreview = sanitizePreviewText(cleanAi || cleanUser) || existing.lastMessagePreview;
      const updatedSession: ChatSessionRecord = {
        ...existing,
        lastMessagePreview: nextPreview,
        messageCount: existing.messageCount + additions.length,
        updatedAt: Math.max(existing.updatedAt, params.timestamp + 1),
      };

      const db = await openDatabase();
      if (!db) {
        memSessions.set(updatedSession.id, updatedSession);
        for (const rec of additions) memMessages.set(rec.id, rec);
        return { session: updatedSession, isNewSession, userMsg, aiMsg };
      }

      const tx = db.transaction([STORE_SESSIONS, STORE_MESSAGES], 'readwrite');
      const msgStore = tx.objectStore(STORE_MESSAGES);
      for (const rec of additions) {
        msgStore.put(rec);
      }
      tx.objectStore(STORE_SESSIONS).put(updatedSession);
      await transactionDone(tx);

      return { session: updatedSession, isNewSession, userMsg, aiMsg };
    });

  appendTurnQueues.set(targetId, task);
  try {
    return await task;
  } finally {
    if (appendTurnQueues.get(targetId) === task) {
      appendTurnQueues.delete(targetId);
    }
  }
}

export async function renameSession(
  sessionId: string,
  newTitle: string,
  isCustom = true
): Promise<ChatSessionRecord | null> {
  const cleanTitle = newTitle.trim().slice(0, 80);
  if (!sessionId || !cleanTitle) return null;
  const existing = await getSessionById(sessionId);
  if (!existing) return null;

  // Never let an async AI auto-title overwrite a user-customized title
  if (!isCustom && existing.isTitleCustom) {
    return existing;
  }

  const updated: ChatSessionRecord = {
    ...existing,
    title: cleanTitle,
    isTitleCustom: isCustom ? true : existing.isTitleCustom,
  };
  await putSessionRecord(updated);
  return updated;
}

export async function togglePinSession(sessionId: string): Promise<ChatSessionRecord | null> {
  if (!sessionId) return null;
  const existing = await getSessionById(sessionId);
  if (!existing) return null;

  const nextPinned = !existing.isPinned;
  const updated: ChatSessionRecord = {
    ...existing,
    isPinned: nextPinned,
    pinnedAt: nextPinned ? Date.now() : null,
  };
  await putSessionRecord(updated);
  return updated;
}

/**
 * Hard-deletes a session along with all its messages and associated media blobs.
 * NEVER touches JARVIS Long-Term Memory, Navigation Guides, Contacts, or API keys.
 */
export async function deleteSessionCascade(sessionId: string): Promise<void> {
  if (!sessionId) return;
  revokeHydratedUrlsForSession(sessionId);

  const db = await openDatabase();
  if (!db) {
    memSessions.delete(sessionId);
    for (const [id, rec] of Array.from(memMessages.entries())) {
      if (rec.sessionId === sessionId) memMessages.delete(id);
    }
    for (const [id, rec] of Array.from(memBlobs.entries())) {
      if (rec.sessionId === sessionId) memBlobs.delete(id);
    }
    return;
  }

  const tx = db.transaction(
    [STORE_SESSIONS, STORE_MESSAGES, STORE_MEDIA_BLOBS],
    'readwrite'
  );
  const sessionStore = tx.objectStore(STORE_SESSIONS);
  const msgStore = tx.objectStore(STORE_MESSAGES);
  const blobStore = tx.objectStore(STORE_MEDIA_BLOBS);

  const [msgKeys, blobKeys] = await Promise.all([
    requestToPromise(msgStore.index('sessionId').getAllKeys(sessionId)),
    requestToPromise(blobStore.index('sessionId').getAllKeys(sessionId)),
  ]);

  for (const key of (msgKeys as IDBValidKey[]) || []) {
    msgStore.delete(key);
  }
  for (const key of (blobKeys as IDBValidKey[]) || []) {
    blobStore.delete(key);
  }
  sessionStore.delete(sessionId);

  await transactionDone(tx);
}

/**
 * Deletes every unpinned session and cascades their messages & image blobs.
 * Strictly preserves pinned chats and NEVER touches Long-Term Memory or user settings.
 */
export async function deleteAllUnpinnedSessions(): Promise<number> {
  const all = await listSessions();
  const unpinned = all.filter((s) => !s.isPinned);
  for (const session of unpinned) {
    await deleteSessionCascade(session.id);
  }
  return unpinned.length;
}

/**
 * Clears ALL chat sessions, chat messages, and chat media blobs from IndexedDB
 * plus legacy chat storage keys. NEVER touches Long-Term Memory, Guides, Contacts,
 * Reminders, or Gemini API keys.
 */
export async function clearAllChatHistory(): Promise<number> {
  const all = await listSessions();
  revokeAllHydratedUrls();

  const db = await openDatabase();
  if (!db) {
    memSessions.clear();
    memMessages.clear();
    memBlobs.clear();
  } else {
    const tx = db.transaction(
      [STORE_SESSIONS, STORE_MESSAGES, STORE_MEDIA_BLOBS],
      'readwrite'
    );
    tx.objectStore(STORE_SESSIONS).clear();
    tx.objectStore(STORE_MESSAGES).clear();
    tx.objectStore(STORE_MEDIA_BLOBS).clear();
    await transactionDone(tx);
  }

  saveActiveSessionId(null);
  try {
    window.localStorage.removeItem(LEGACY_MESSAGES_STORAGE_KEY);
    window.localStorage.removeItem(LEGACY_HISTORY_STORAGE_KEY);
  } catch {
    // ignore
  }
  return all.length;
}

/**
 * Searches across both session titles and full message bodies locally in IndexedDB.
 */
export async function searchSessions(
  rawQuery: string,
  excludeSessionIds?: Set<string>
): Promise<ChatSessionSearchHit[]> {
  const query = rawQuery.trim().toLowerCase();
  const allSessions = (await listSessions()).filter((s) => !excludeSessionIds?.has(s.id));

  if (!query) {
    return allSessions.map((session) => ({ session }));
  }

  const hits = new Map<string, ChatSessionSearchHit>();
  const sessionMap = new Map<string, ChatSessionRecord>();

  for (const s of allSessions) {
    sessionMap.set(s.id, s);
    if (
      s.title.toLowerCase().includes(query) ||
      s.lastMessagePreview.toLowerCase().includes(query)
    ) {
      hits.set(s.id, { session: s });
    }
  }

  // Also scan message bodies so deep historical matches surface with a contextual snippet
  const db = await openDatabase();
  let allMessages: PersistedMessageRecord[] = [];
  if (!db) {
    allMessages = Array.from(memMessages.values());
  } else {
    const tx = db.transaction(STORE_MESSAGES, 'readonly');
    allMessages = ((await requestToPromise(tx.objectStore(STORE_MESSAGES).getAll())) ||
      []) as PersistedMessageRecord[];
  }

  // Sort newest first so the snippet reflects the most recent matching turn
  allMessages.sort((a, b) => b.timestamp - a.timestamp);

  for (const msg of allMessages) {
    if (msg.role === 'system' || !msg.text) continue;
    const session = sessionMap.get(msg.sessionId);
    if (!session) continue;

    const existingHit = hits.get(msg.sessionId);
    if (existingHit?.matchedSnippet) continue;

    const plain = sanitizePreviewText(msg.text, 500);
    const matchIdx = plain.toLowerCase().indexOf(query);
    if (matchIdx === -1) continue;

    const start = Math.max(0, matchIdx - 28);
    const end = Math.min(plain.length, matchIdx + query.length + 68);
    const snippet = `${start > 0 ? '…' : ''}${plain.slice(start, end).trim()}${
      end < plain.length ? '…' : ''
    }`;

    hits.set(msg.sessionId, {
      session,
      matchedSnippet: snippet,
    });
  }

  const sortedSessions = sortSessionsList(
    Array.from(hits.values()).map((h) => h.session)
  );
  return sortedSessions
    .map((s) => hits.get(s.id))
    .filter((item): item is ChatSessionSearchHit => Boolean(item));
}

export async function getChatVaultStats(): Promise<{
  sessionsCount: number;
  pinnedCount: number;
  unpinnedCount: number;
  messagesCount: number;
}> {
  const sessions = await listSessions();
  const pinnedCount = sessions.filter((s) => s.isPinned).length;
  const messagesCount = sessions.reduce((acc, s) => acc + Math.max(0, s.messageCount), 0);
  return {
    sessionsCount: sessions.length,
    pinnedCount,
    unpinnedCount: sessions.length - pinnedCount,
    messagesCount,
  };
}

/**
 * Exports all IndexedDB sessions and messages in the exact v2 JSON schema shared
 * with Native Android `BackupVaultManager.kt` (`jarvis_chat_sessions_v2`,
 * `jarvis_chat_messages_v2`, plus backward-compatible `jarvis_chat_history_v1`).
 */
export async function exportChatHistoryForBackup(): Promise<ChatHistoryBackupExport> {
  await initChatHistoryVault();
  const sessions = await listSessions();

  const db = await openDatabase();
  let allMessages: PersistedMessageRecord[] = [];
  if (!db) {
    allMessages = Array.from(memMessages.values());
  } else {
    const tx = db.transaction(STORE_MESSAGES, 'readonly');
    allMessages = ((await requestToPromise(tx.objectStore(STORE_MESSAGES).getAll())) ||
      []) as PersistedMessageRecord[];
  }
  allMessages.sort((a, b) => a.timestamp - b.timestamp);

  const sessionsPayload = sessions.map((s) => ({
    id: s.id,
    title: s.title,
    isTitleCustom: s.isTitleCustom,
    isPinned: s.isPinned,
    ...(s.pinnedAt !== null ? { pinnedAt: s.pinnedAt } : {}),
    mode: s.mode,
    lastMessagePreview: s.lastMessagePreview,
    messageCount: s.messageCount,
    createdAt: s.createdAt,
    updatedAt: s.updatedAt,
  }));

  const v2MessagesPayload = allMessages
    .filter((m) => m.role !== 'system')
    .slice(-1000)
    .map((m) => ({
      id: m.id,
      sessionId: m.sessionId,
      role: m.role,
      text: m.text,
      timestamp: m.timestamp,
      ...(m.metadataJson ? { metadataJson: m.metadataJson } : {}),
    }));

  const legacyV1Payload = v2MessagesPayload.slice(-120).map((m) => ({
    id: m.id,
    sessionId: m.sessionId,
    role: m.role,
    text: m.text,
    timestamp: m.timestamp,
  }));

  return {
    sessionsJson: JSON.stringify(sessionsPayload),
    messagesJson: JSON.stringify(v2MessagesPayload),
    legacyHistoryJson: JSON.stringify(legacyV1Payload),
    sessionsCount: sessionsPayload.length,
    messagesCount: v2MessagesPayload.length,
  };
}

/**
 * Restores multi-session chat history into IndexedDB from a JARVIS backup bundle's
 * `storage` map. Supports both two-way v2 (`jarvis_chat_sessions_v2` + `jarvis_chat_messages_v2`)
 * from Android Phase A / Web Phase B and graceful v1 flat fallback (`jarvis_chat_history_v1`).
 */
export async function importChatHistoryFromBackup(
  storageObj: Record<string, unknown>
): Promise<{ sessionsCount: number; messagesCount: number }> {
  await openDatabase();

  const rawSessions =
    typeof storageObj.jarvis_chat_sessions_v2 === 'string'
      ? storageObj.jarvis_chat_sessions_v2
      : null;
  const rawMessagesV2 =
    typeof storageObj.jarvis_chat_messages_v2 === 'string'
      ? storageObj.jarvis_chat_messages_v2
      : null;
  const rawLegacyV1 =
    typeof storageObj.jarvis_chat_history_v1 === 'string'
      ? storageObj.jarvis_chat_history_v1
      : typeof storageObj.jarvis_messages_v2 === 'string'
        ? storageObj.jarvis_messages_v2
        : null;

  let parsedSessions: ChatSessionRecord[] = [];
  let parsedMessages: PersistedMessageRecord[] = [];

  if (rawSessions) {
    try {
      const arr = JSON.parse(rawSessions);
      if (Array.isArray(arr)) {
        const now = Date.now();
        parsedSessions = arr
          .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
          .map((item) => {
            const id =
              typeof item.id === 'string' && item.id.trim() ? item.id.trim() : createSessionUuid();
            const createdAt =
              typeof item.createdAt === 'number' && Number.isFinite(item.createdAt)
                ? item.createdAt
                : now;
            const updatedAt =
              typeof item.updatedAt === 'number' && Number.isFinite(item.updatedAt)
                ? item.updatedAt
                : createdAt;
            return {
              id,
              title:
                typeof item.title === 'string' && item.title.trim()
                  ? item.title.trim()
                  : 'Restored Conversation',
              isTitleCustom: Boolean(item.isTitleCustom),
              isPinned: Boolean(item.isPinned),
              pinnedAt:
                typeof item.pinnedAt === 'number' && Number.isFinite(item.pinnedAt)
                  ? item.pinnedAt
                  : null,
              mode: normalizeMode(item.mode),
              lastMessagePreview:
                typeof item.lastMessagePreview === 'string' ? item.lastMessagePreview : '',
              messageCount:
                typeof item.messageCount === 'number' && Number.isFinite(item.messageCount)
                  ? Math.max(0, Math.floor(item.messageCount))
                  : 0,
              createdAt,
              updatedAt,
            };
          });
      }
    } catch {
      parsedSessions = [];
    }
  }

  const rawMsgSource = rawMessagesV2 || rawLegacyV1;
  if (rawMsgSource) {
    try {
      const arr = JSON.parse(rawMsgSource);
      if (Array.isArray(arr)) {
        const now = Date.now();
        parsedMessages = arr
          .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
          .map((item, idx) => ({
            id:
              typeof item.id === 'string' && item.id.trim()
                ? item.id.trim()
                : `restored-${now.toString(36)}-${idx}`,
            sessionId:
              typeof item.sessionId === 'string' && item.sessionId.trim()
                ? item.sessionId.trim()
                : '',
            role: normalizeRole(item.role),
            text: typeof item.text === 'string' ? item.text : '',
            timestamp:
              typeof item.timestamp === 'number' && Number.isFinite(item.timestamp)
                ? item.timestamp
                : now - (arr.length - idx) * 1000,
            ...(typeof item.metadataJson === 'string' ? { metadataJson: item.metadataJson } : {}),
          }))
          .filter((m) => Boolean(m.text.trim()));
      }
    } catch {
      parsedMessages = [];
    }
  }

  if (parsedSessions.length === 0 && parsedMessages.length === 0) {
    return { sessionsCount: 0, messagesCount: 0 };
  }

  // Ensure every restored message points to a valid session (v1 fallback -> "Previous Conversation")
  const sessionById = new Map<string, ChatSessionRecord>();
  for (const s of parsedSessions) {
    sessionById.set(s.id, s);
  }

  let fallbackSessionId: string | null = null;
  for (const m of parsedMessages) {
    if (!m.sessionId || !sessionById.has(m.sessionId)) {
      if (!fallbackSessionId) {
        const existingFallback = parsedSessions.find((s) => s.title === 'Previous Conversation');
        if (existingFallback) {
          fallbackSessionId = existingFallback.id;
        } else {
          const newFallback: ChatSessionRecord = {
            id: createSessionUuid(),
            title: 'Previous Conversation',
            isTitleCustom: false,
            isPinned: false,
            pinnedAt: null,
            mode: 'chat',
            lastMessagePreview: sanitizePreviewText(m.text),
            messageCount: 0,
            createdAt: m.timestamp,
            updatedAt: m.timestamp,
          };
          parsedSessions.push(newFallback);
          sessionById.set(newFallback.id, newFallback);
          fallbackSessionId = newFallback.id;
        }
      }
      m.sessionId = fallbackSessionId;
    }
  }

  // Reconcile messageCount and lastMessagePreview accurately from imported messages
  const msgsBySession = new Map<string, PersistedMessageRecord[]>();
  for (const m of parsedMessages) {
    const list = msgsBySession.get(m.sessionId) || [];
    list.push(m);
    msgsBySession.set(m.sessionId, list);
  }
  for (const s of parsedSessions) {
    const msgs = (msgsBySession.get(s.id) || []).sort((a, b) => a.timestamp - b.timestamp);
    if (msgs.length > 0) {
      const summary = computeSessionSummaryFromMessages(msgs, s.lastMessagePreview);
      s.messageCount = summary.messageCount;
      if (summary.lastMessagePreview) s.lastMessagePreview = summary.lastMessagePreview;
      if (summary.lastTimestamp > s.updatedAt) s.updatedAt = summary.lastTimestamp;
    }
  }

  const db = await openDatabase();
  if (!db) {
    for (const s of parsedSessions) memSessions.set(s.id, s);
    for (const m of parsedMessages) memMessages.set(m.id, m);
  } else {
    const tx = db.transaction([STORE_SESSIONS, STORE_MESSAGES], 'readwrite');
    const sessionStore = tx.objectStore(STORE_SESSIONS);
    const msgStore = tx.objectStore(STORE_MESSAGES);
    for (const s of parsedSessions) sessionStore.put(s);
    for (const m of parsedMessages) msgStore.put(m);
    await transactionDone(tx);
  }

  const sorted = sortSessionsList(parsedSessions);
  if (sorted[0]) {
    saveActiveSessionId(sorted[0].id);
  }
  try {
    window.localStorage.setItem(MIGRATION_FLAG_KEY, '1');
  } catch {
    // ignore
  }

  return {
    sessionsCount: parsedSessions.length,
    messagesCount: parsedMessages.length,
  };
}
