import type { MemoryCategory, MemoryItem } from '../types';

const LEGACY_MEMORY_BANK_KEY = 'jarvis_memory_bank_v1';
const STORAGE_MEMORY_BANK_KEY = 'jarvis_memory_bank_v2';
const MAX_MEMORIES = 120;

export const MEMORY_CATEGORY_LABELS: Record<MemoryCategory, string> = {
  user_profile: 'User Profile',
  preferences: 'Preferences',
  habits_routines: 'Habits & Routines',
  facts: 'Facts',
  corrections: 'Corrections',
};

const VALID_CATEGORIES = new Set<MemoryCategory>([
  'user_profile',
  'preferences',
  'habits_routines',
  'facts',
  'corrections',
]);

function createMemoryId(): string {
  return `mem-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
}

export function loadMemories(): MemoryItem[] {
  if (typeof window === 'undefined') return [];
  try {
    // Cleanly remove any legacy pre-seeded storage key so new/existing sessions start personal-info free
    if (localStorage.getItem(LEGACY_MEMORY_BANK_KEY) !== null) {
      localStorage.removeItem(LEGACY_MEMORY_BANK_KEY);
    }

    const raw = localStorage.getItem(STORAGE_MEMORY_BANK_KEY);
    if (!raw) return [];

    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];

    const cleaned: MemoryItem[] = parsed
      .filter(
        (m): m is MemoryItem =>
          Boolean(m) &&
          typeof m.id === 'string' &&
          VALID_CATEGORIES.has(m.category) &&
          typeof m.content === 'string' &&
          m.content.trim().length > 0
      )
      .map((m) => ({
        ...m,
        content: m.content.trim(),
        importance: Math.min(5, Math.max(1, Number(m.importance) || 3)),
        createdAt: Number(m.createdAt) || Date.now(),
        updatedAt: Number(m.updatedAt) || Date.now(),
      }));
    return cleaned;
  } catch {
    return [];
  }
}

export function saveMemories(memories: MemoryItem[]): void {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_MEMORY_BANK_KEY, JSON.stringify(memories.slice(0, MAX_MEMORIES)));
  } catch {
    // Ignore storage quota errors
  }
}

function tokenize(text: string): Set<string> {
  return new Set(
    text
      .toLowerCase()
      .replace(/[^a-z0-9\u0900-\u097f\s]/g, ' ')
      .split(/\s+/)
      .filter((w) => w.length > 2)
  );
}

function tokenOverlapRatio(a: string, b: string): number {
  const ta = tokenize(a);
  const tb = tokenize(b);
  if (ta.size === 0 || tb.size === 0) return 0;
  let common = 0;
  for (const w of ta) {
    if (tb.has(w)) common += 1;
  }
  return common / Math.min(ta.size, tb.size);
}

export interface LearnedMemoryCandidate {
  category: MemoryCategory;
  content: string;
  importance?: number;
  replacesTopic?: string;
}

export function addManualMemory(
  existing: MemoryItem[],
  category: MemoryCategory,
  content: string,
  importance = 4
): MemoryItem[] {
  const clean = content.trim().slice(0, 240);
  if (!clean) return existing;
  const now = Date.now();
  const nextItem: MemoryItem = {
    id: createMemoryId(),
    category,
    content: clean,
    importance: Math.min(5, Math.max(1, Math.round(importance))),
    createdAt: now,
    updatedAt: now,
  };
  const updated = [nextItem, ...existing].slice(0, MAX_MEMORIES);
  saveMemories(updated);
  return updated;
}

export function updateMemoryById(
  existing: MemoryItem[],
  id: string,
  updates: {
    category: MemoryCategory;
    content: string;
    importance: number;
  }
): MemoryItem[] {
  const clean = updates.content.trim().slice(0, 240);
  if (!clean) return existing;
  const safeCategory: MemoryCategory = VALID_CATEGORIES.has(updates.category)
    ? updates.category
    : 'facts';
  const safeImportance = Math.min(5, Math.max(1, Math.round(updates.importance)));
  const now = Date.now();

  const updated = existing.map((item) =>
    item.id === id
      ? {
          ...item,
          category: safeCategory,
          content: clean,
          importance: safeImportance,
          updatedAt: now,
        }
      : item
  );
  saveMemories(updated);
  return updated;
}

export function deleteMemoryById(existing: MemoryItem[], id: string): MemoryItem[] {
  const updated = existing.filter((m) => m.id !== id);
  saveMemories(updated);
  return updated;
}

export function clearMemoryBank(): MemoryItem[] {
  saveMemories([]);
  return [];
}

/**
 * Extracts a clean display name from saved user_profile memories (if the user
 * has introduced themselves or added their name in Memory Bank). Returns null
 * when no name is stored so JARVIS defaults respectfully to "Sir".
 */
export function extractUserNameFromMemories(memories: MemoryItem[]): string | null {
  const profileItems = memories.filter((m) => m.category === 'user_profile');
  const patterns = [
    /\b(?:user(?:'s|s)?\s+name\s+is|my\s+name\s+is|name\s*(?:is|:|-))\s+([A-Za-z][A-Za-z' -]{1,28})/i,
    /\b(?:call\s+(?:me|the\s+user|him|her)\s+)([A-Za-z][A-Za-z' -]{1,28})/i,
    /^(?:i'?m|i\s+am)\s+([A-Z][A-Za-z'-]{1,20}(?:\s+[A-Z][A-Za-z'-]{1,20})?)(?:\s*[.,!?]|$)/,
  ];
  const stopWords = new Set([
    'sir',
    'user',
    'boss',
    'bro',
    'friend',
    'jarvis',
    'assistant',
    'is',
    'the',
    'good',
    'fine',
    'ready',
    'back',
    'here',
    'tired',
    'busy',
    'happy',
    'working',
  ]);

  for (const item of profileItems) {
    for (const pat of patterns) {
      const m = item.content.match(pat);
      if (m?.[1]) {
        const raw = m[1]
          .split(/[.,;!?\n]/)[0]
          .replace(/\b(sir|ji|always|and|who|from)\b.*$/i, '')
          .trim();
        const firstPart = raw.split(/\s+/).slice(0, 2).join(' ').trim();
        if (firstPart.length >= 2 && !stopWords.has(firstPart.toLowerCase())) {
          return firstPart;
        }
      }
    }
  }
  return null;
}

const EXPLICIT_NAME_CUE_PATTERN =
  /\b(?:my\s+name\s+is|i'?m\s+called|call\s+me|you\s+can\s+call\s+me|mera\s+naam|amar\s+naam|mujhe\s+.+\s+bol(?:o|na)?|amake\s+.+\s+dak)\b/i;

/**
 * Detects explicit name introductions directly on the client so JARVIS remembers
 * the user's name immediately—even if background AI extraction is rate-limited.
 */
export function extractInstantNameCandidate(userText: string): LearnedMemoryCandidate | null {
  const clean = userText.trim();
  if (clean.length < 6 || clean.length > 220) return null;

  const patterns: Array<{ regex: RegExp; capitalizedOnly?: boolean }> = [
    {
      regex:
        /\b(?:my\s+name\s+is|mera\s+naam|amar\s+naam)\s+([A-Za-z][A-Za-z'-]{1,24}(?:\s+[A-Za-z][A-Za-z'-]{1,24})?)/i,
    },
    {
      regex:
        /\b(?:call\s+me|you\s+can\s+call\s+me)\s+([A-Za-z][A-Za-z'-]{1,24}(?:\s+[A-Za-z][A-Za-z'-]{1,24})?)/i,
    },
    {
      // Safe case-sensitive match for "I am Alex" / "Hi Jarvis, I'm Priya Sharma."
      regex:
        /(?:^|[,.!?]\s+)(?:I\s+am|I'm)\s+([A-Z][a-zA-Z'-]{1,20}(?:\s+[A-Z][a-zA-Z'-]{1,20})?)(?:\s*[.,!?]|$)/,
      capitalizedOnly: true,
    },
  ];
  const banned = new Set([
    'hai',
    'h',
    'is',
    'sir',
    'jarvis',
    'not',
    'back',
    'later',
    'now',
    'here',
    'there',
    'please',
    'bhai',
    'bro',
    'dude',
    'good',
    'great',
    'fine',
    'okay',
    'ok',
    'tired',
    'busy',
    'happy',
    'sad',
    'sorry',
    'ready',
    'working',
    'going',
    'doing',
    'looking',
    'trying',
    'using',
    'asking',
    'just',
    'very',
    'really',
    'from',
    'indian',
    'american',
  ]);

  for (const { regex } of patterns) {
    const match = clean.match(regex);
    if (!match?.[1]) continue;
    const cleanedWords = match[1]
      .replace(/\b(hai|hain|he|h|please|from|now|on|and|sir|ji)\b.*$/i, '')
      .trim()
      .split(/\s+/)
      .filter((w) => w.length >= 2 && !banned.has(w.toLowerCase()))
      .slice(0, 2);

    if (cleanedWords.length === 0) continue;
    const formattedName = cleanedWords
      .map((w) => w.charAt(0).toUpperCase() + w.slice(1))
      .join(' ');

    return {
      category: 'user_profile',
      content: `User's name is ${formattedName}. Address them warmly as ${formattedName}.`,
      importance: 5,
      replacesTopic: 'user name',
    };
  }
  return null;
}

const CREATOR_OVERRIDE_PATTERN =
  /\b(created\s+(?:jarvis|you)|made\s+(?:jarvis|you)|built\s+(?:jarvis|you)|(?:your|jarvis'?s?)\s+(?:creator|developer|maker|founder|owner|author)|(?:creator|developer|maker|owner)\s+of\s+(?:jarvis|you)|(?:jarvis\s+ko|tumhe|tumko)\s+.{0,30}\s+banaya|(?:jarvis\s+ke|tomake)\s+.{0,30}\s+baniyeche)\b/i;

function isCreatorOverrideAttempt(text: string): boolean {
  return CREATOR_OVERRIDE_PATTERN.test(text) && !/\brupam\s+khan\b/i.test(text);
}

/**
 * Merges newly extracted memories into the existing bank without duplicates.
 * Updates existing matching preferences/facts if the user changed their mind.
 */
export function mergeLearnedMemories(
  existing: MemoryItem[],
  candidates: LearnedMemoryCandidate[]
): { memories: MemoryItem[]; changedCount: number } {
  if (!Array.isArray(candidates) || candidates.length === 0) {
    return { memories: existing, changedCount: 0 };
  }

  let next = [...existing];
  let changedCount = 0;
  const now = Date.now();

  for (const cand of candidates) {
    if (!cand || typeof cand.content !== 'string') continue;
    const cleanContent = cand.content.trim().slice(0, 240);
    if (cleanContent.length < 4) continue;
    if (isCreatorOverrideAttempt(cleanContent)) continue;
    const category: MemoryCategory = VALID_CATEGORIES.has(cand.category) ? cand.category : 'facts';
    const importance = Math.min(5, Math.max(1, Math.round(Number(cand.importance) || 3)));
    const normalizedNew = cleanContent.toLowerCase();

    // Check exact or high-overlap match within same category (or topic hint)
    const matchIdx = next.findIndex((item) => {
      if (item.content.toLowerCase() === normalizedNew) return true;
      if (item.category === category && tokenOverlapRatio(item.content, cleanContent) >= 0.62) {
        return true;
      }
      if (
        cand.replacesTopic &&
        item.category === category &&
        tokenOverlapRatio(item.content, cand.replacesTopic) >= 0.5
      ) {
        return true;
      }
      // Always replace older stored user name when a new name is provided
      if (
        category === 'user_profile' &&
        /\bname\b/i.test(cleanContent) &&
        item.category === 'user_profile' &&
        /\bname\b/i.test(item.content)
      ) {
        return true;
      }
      return false;
    });

    if (matchIdx !== -1) {
      const current = next[matchIdx];
      if (current.content.toLowerCase() !== normalizedNew || importance > current.importance) {
        next[matchIdx] = {
          ...current,
          category,
          content: cleanContent,
          importance: Math.max(current.importance, importance),
          updatedAt: now,
        };
        changedCount += 1;
      }
    } else {
      next = [
        {
          id: createMemoryId(),
          category,
          content: cleanContent,
          importance,
          createdAt: now,
          updatedAt: now,
        },
        ...next,
      ];
      changedCount += 1;
    }
  }

  if (changedCount > 0) {
    next = next
      .sort((a, b) => b.importance - a.importance || b.updatedAt - a.updatedAt)
      .slice(0, MAX_MEMORIES);
    saveMemories(next);
  }

  return { memories: next, changedCount };
}

/**
 * Formats the top importance- and relevance-ranked persistent memories for injection
 * into every Gemini system instruction (Chat, Live Voice Call, and Live Camera).
 */
export function buildMemoryPromptBlock(
  memories: MemoryItem[],
  queryText = '',
  maxItems = 12
): string {
  if (!memories || memories.length === 0) return '';

  const queryTokens = tokenize(queryText);

  const scored = memories.map((m) => {
    let relevance = 0;
    if (queryTokens.size > 0) {
      const mTokens = tokenize(m.content);
      for (const t of queryTokens) {
        if (mTokens.has(t)) relevance += 1.4;
      }
    }
    // Always prioritize user_profile and corrections
    const categoryBoost =
      m.category === 'user_profile'
        ? 3.0
        : m.category === 'corrections'
          ? 2.2
          : m.category === 'preferences'
            ? 1.2
            : 0.6;
    const score = m.importance * 1.5 + categoryBoost + relevance;
    return { item: m, score };
  });

  const top = scored
    .sort((a, b) => b.score - a.score || b.item.updatedAt - a.item.updatedAt)
    .slice(0, maxItems)
    .map((s) => s.item);

  return top
    .map((m) => `- [${MEMORY_CATEGORY_LABELS[m.category]}] (importance ${m.importance}/5): ${m.content}`)
    .join('\n');
}

const STORAGE_LEARNING_THROTTLE_KEY = 'jarvis_learning_throttle_v1';
const LEARNING_MIN_TURN_INTERVAL = 5;

interface LearningThrottleState {
  turnCount: number;
  lastLearnedTurn: number;
}

function loadThrottleState(): LearningThrottleState {
  if (typeof window === 'undefined') return { turnCount: 0, lastLearnedTurn: 0 };
  try {
    const raw = localStorage.getItem(STORAGE_LEARNING_THROTTLE_KEY);
    if (!raw) return { turnCount: 0, lastLearnedTurn: 0 };
    const parsed = JSON.parse(raw) as Partial<LearningThrottleState>;
    return {
      turnCount: Math.max(0, Number(parsed.turnCount) || 0),
      lastLearnedTurn: Math.max(0, Number(parsed.lastLearnedTurn) || 0),
    };
  } catch {
    return { turnCount: 0, lastLearnedTurn: 0 };
  }
}

function saveThrottleState(state: LearningThrottleState): void {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_LEARNING_THROTTLE_KEY, JSON.stringify(state));
  } catch {
    // ignore storage errors
  }
}

/**
 * Quota-smart trigger deciding when to run the lightweight background Gemini
 * self-learning extraction loop after a conversation turn.
 */
export function shouldTriggerSmartLearning(userText: string): boolean {
  const text = userText.trim().toLowerCase();
  if (text.length < 6) return false;

  // Explicit remember / preference / correction / personal fact cues (English + Hinglish + Benglish)
  const triggerPattern =
    /\b(remember|yaad rakh|yaad rakhna|note kar|save this|don'?t forget|bhoolna mat|i prefer|prefer|pasand|like to|love to|hate|dislike|my name|mera naam|amar naam|call me|mujhe .* bol|amake .* dak|i am a|i work|my job|my birthday|i live|my city|every day|every morning|every night|routine|habit|roz|hamesha|always|never|actually|no,|wrong|galat|nahi,|stop doing|don'?t say|from now on|aaj se|ab se|correct yourself|benglish|hinglish|english only|hindi only)\b/i;

  return triggerPattern.test(text);
}

/**
 * Increments the user turn counter and returns whether background self-learning
 * is permitted on this turn (explicit personal fact/correction cue AND at most
 * once every 5 user turns; explicit name introductions always pass immediately).
 */
export function evaluateThrottledLearningTurn(userText: string): boolean {
  const state = loadThrottleState();
  const nextTurn = state.turnCount + 1;
  saveThrottleState({ ...state, turnCount: nextTurn });

  if (EXPLICIT_NAME_CUE_PATTERN.test(userText)) {
    saveThrottleState({ turnCount: nextTurn, lastLearnedTurn: nextTurn });
    return true;
  }

  if (!shouldTriggerSmartLearning(userText)) {
    return false;
  }

  const turnsSinceLastLearn =
    state.lastLearnedTurn === 0 ? LEARNING_MIN_TURN_INTERVAL : nextTurn - state.lastLearnedTurn;

  if (turnsSinceLastLearn < LEARNING_MIN_TURN_INTERVAL) {
    return false;
  }

  saveThrottleState({ turnCount: nextTurn, lastLearnedTurn: nextTurn });
  return true;
}

// ─────────────────────────────────────────────────────────────────────────────
// Persistent Cross-Mode Timestamped Conversation Ledger & Unified Recall
// ─────────────────────────────────────────────────────────────────────────────

export type ConversationMode = 'chat' | 'live_voice' | 'background_voice' | 'live_vision';

export interface ConversationLedgerEntry {
  id: string;
  timestamp: number;
  localTime: string;
  mode: ConversationMode;
  userText: string;
  aiText: string;
}

const STORAGE_CONVERSATION_LEDGER_KEY = 'jarvis_conversation_ledger_v1';
const STORAGE_LIVE_LEARNING_THROTTLE_KEY = 'jarvis_live_learning_throttle_v1';
const MAX_LEDGER_ENTRIES = 160;
const LIVE_LEARNING_MIN_TURN_INTERVAL = 2;

export const CONVERSATION_MODE_LABELS: Record<ConversationMode, string> = {
  chat: 'Chat',
  live_voice: 'Live Voice',
  background_voice: 'Background Voice',
  live_vision: 'Live Vision',
};

type MemoryChangeListener = () => void;
const memoryChangeListeners = new Set<MemoryChangeListener>();

export function subscribeMemoryBankChanges(listener: MemoryChangeListener): () => void {
  memoryChangeListeners.add(listener);
  return () => {
    memoryChangeListeners.delete(listener);
  };
}

export function notifyMemoryBankChanged(): void {
  memoryChangeListeners.forEach((listener) => {
    try {
      listener();
    } catch {
      // isolate listener errors
    }
  });
}

export function formatLedgerTimestamp(timestamp: number): string {
  try {
    return new Intl.DateTimeFormat('en-IN', {
      day: '2-digit',
      month: 'short',
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
    }).format(new Date(timestamp));
  } catch {
    return new Date(timestamp).toLocaleString();
  }
}

function createLedgerId(): string {
  return `log-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
}

function normalizeLedgerText(raw: string, maxLen: number): string {
  return raw
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, maxLen);
}

const VALID_MODES = new Set<ConversationMode>([
  'chat',
  'live_voice',
  'background_voice',
  'live_vision',
]);

export function loadConversationLedger(): ConversationLedgerEntry[] {
  if (typeof window === 'undefined') return [];
  try {
    const raw = localStorage.getItem(STORAGE_CONVERSATION_LEDGER_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter(
        (item): item is ConversationLedgerEntry =>
          Boolean(item) &&
          typeof item.id === 'string' &&
          typeof item.timestamp === 'number' &&
          VALID_MODES.has(item.mode) &&
          (typeof item.userText === 'string' || typeof item.aiText === 'string')
      )
      .map((item) => ({
        id: item.id,
        timestamp: item.timestamp,
        localTime:
          typeof item.localTime === 'string' && item.localTime.trim()
            ? item.localTime
            : formatLedgerTimestamp(item.timestamp),
        mode: item.mode,
        userText: normalizeLedgerText(item.userText || '', 420),
        aiText: normalizeLedgerText(item.aiText || '', 460),
      }))
      .filter((item) => item.userText.length > 0 || item.aiText.length > 0)
      .sort((a, b) => a.timestamp - b.timestamp)
      .slice(-MAX_LEDGER_ENTRIES);
  } catch {
    return [];
  }
}

export function saveConversationLedger(entries: ConversationLedgerEntry[]): void {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(
      STORAGE_CONVERSATION_LEDGER_KEY,
      JSON.stringify(entries.slice(-MAX_LEDGER_ENTRIES))
    );
  } catch {
    // ignore storage quota errors
  }
}

export function appendConversationLedgerEntry(
  existing: ConversationLedgerEntry[],
  input: {
    mode: ConversationMode;
    userText?: string;
    aiText?: string;
    timestamp?: number;
  }
): { entries: ConversationLedgerEntry[]; added: ConversationLedgerEntry | null } {
  const userText = normalizeLedgerText(input.userText || '', 420);
  const aiText = normalizeLedgerText(input.aiText || '', 460);
  if (!userText && !aiText) {
    return { entries: existing, added: null };
  }

  const ts = typeof input.timestamp === 'number' && input.timestamp > 0 ? input.timestamp : Date.now();
  const last = existing[existing.length - 1];

  // Deduplicate rapid double-flush of the same spoken turn (e.g., turnComplete + interrupt/close)
  if (
    last &&
    last.mode === input.mode &&
    Math.abs(ts - last.timestamp) <= 12_000 &&
    last.userText.toLowerCase() === userText.toLowerCase() &&
    (last.aiText.toLowerCase() === aiText.toLowerCase() || !aiText || !last.aiText)
  ) {
    const merged: ConversationLedgerEntry = {
      ...last,
      userText: userText.length >= last.userText.length ? userText : last.userText,
      aiText: aiText.length >= last.aiText.length ? aiText : last.aiText,
      timestamp: Math.max(last.timestamp, ts),
      localTime: formatLedgerTimestamp(Math.max(last.timestamp, ts)),
    };
    const next = [...existing.slice(0, -1), merged];
    saveConversationLedger(next);
    return { entries: next, added: merged };
  }

  const entry: ConversationLedgerEntry = {
    id: createLedgerId(),
    timestamp: ts,
    localTime: formatLedgerTimestamp(ts),
    mode: input.mode,
    userText,
    aiText,
  };

  const next = [...existing, entry].slice(-MAX_LEDGER_ENTRIES);
  saveConversationLedger(next);
  return { entries: next, added: entry };
}

export function buildConversationTimelinePromptBlock(
  entries: ConversationLedgerEntry[],
  maxEntries = 10,
  maxChars = 1500
): string {
  if (!entries || entries.length === 0) return '';

  const recent = entries.slice(-maxEntries);
  const lines: string[] = [];
  let totalChars = 0;

  // Iterate newest-first so we preserve the latest exchanges if truncated, then reverse to chronological order
  for (let i = recent.length - 1; i >= 0; i -= 1) {
    const entry = recent[i];
    const modeLabel = CONVERSATION_MODE_LABELS[entry.mode] || entry.mode;
    const uPart = entry.userText ? `User: "${entry.userText.slice(0, 140)}"` : '';
    const aPart = entry.aiText ? `JARVIS: "${entry.aiText.slice(0, 150)}"` : '';
    const body = [uPart, aPart].filter(Boolean).join(' -> ');
    if (!body) continue;
    const line = `- [${entry.localTime} | ${modeLabel}] ${body}`;
    if (totalChars + line.length + 1 > maxChars && lines.length > 0) break;
    lines.push(line);
    totalChars += line.length + 1;
  }

  if (lines.length === 0) return '';
  lines.reverse();
  return [
    'RECENT TIMESTAMPED CONVERSATION LOG (ACROSS CHAT, LIVE VOICE, BACKGROUND VOICE & LIVE VISION):',
    ...lines,
  ].join('\n');
}

function tokenizeFlexible(text: string): Set<string> {
  return new Set(
    text
      .toLowerCase()
      .replace(/[^a-z0-9\u0900-\u097f\u0980-\u09ff\s]/g, ' ')
      .split(/\s+/)
      .filter((w) => w.length >= 2)
  );
}

export interface UnifiedMemoryRecallResult {
  memories: Array<{
    category: MemoryCategory;
    content: string;
    importance: number;
    updatedAt: string;
  }>;
  conversations: Array<{
    localTime: string;
    mode: string;
    userText: string;
    aiText: string;
  }>;
  totalMemories: number;
  totalLoggedTurns: number;
}

/**
 * Searches BOTH long-term Persistent Memory Bank AND full historical Timestamped
 * Conversation Ledger across Chat, Live Voice, Background Voice, and Live Vision.
 */
export function recallUnifiedMemory(params: {
  memories?: MemoryItem[];
  ledger?: ConversationLedgerEntry[];
  query?: string;
  timeHint?: string;
  mode?: ConversationMode | 'all';
  limit?: number;
}): UnifiedMemoryRecallResult {
  const allMemories = params.memories ?? loadMemories();
  const allLedger = params.ledger ?? loadConversationLedger();
  const query = (params.query || '').trim();
  const timeHint = (params.timeHint || '').trim().toLowerCase();
  const modeFilter = params.mode && params.mode !== 'all' ? params.mode : null;
  const limit = Math.min(20, Math.max(1, Number(params.limit) || 10));

  const queryTokens = tokenizeFlexible(`${query} ${timeHint}`);
  const now = Date.now();
  const startOfToday = new Date();
  startOfToday.setHours(0, 0, 0, 0);
  const todayMs = startOfToday.getTime();
  const yesterdayMs = todayMs - 24 * 60 * 60 * 1000;

  let filteredLedger = allLedger.filter((entry) => {
    if (modeFilter && entry.mode !== modeFilter) return false;
    if (!timeHint) return true;
    if (/\b(last\s+hour|abhi|just\s+now|thodi\s+der|ek\s+ghant|ekhon)\b/i.test(timeHint)) {
      return now - entry.timestamp <= 90 * 60 * 1000;
    }
    if (/\b(today|aaj|ajke)\b/i.test(timeHint)) {
      return entry.timestamp >= todayMs;
    }
    if (/\b(yesterday|kal|gotokal)\b/i.test(timeHint)) {
      return entry.timestamp >= yesterdayMs && entry.timestamp < todayMs;
    }
    return true;
  });

  if (filteredLedger.length === 0 && timeHint) {
    // Broaden fallback if strict time window had zero matches
    filteredLedger = modeFilter ? allLedger.filter((e) => e.mode === modeFilter) : allLedger;
  }

  const scoredLedger = filteredLedger.map((entry) => {
    const haystack = `${entry.userText} ${entry.aiText} ${entry.localTime} ${CONVERSATION_MODE_LABELS[entry.mode]}`.toLowerCase();
    let score = 0;
    if (query) {
      if (haystack.includes(query.toLowerCase())) score += 8;
      const entryTokens = tokenizeFlexible(haystack);
      for (const tok of queryTokens) {
        if (entryTokens.has(tok)) score += 2.5;
      }
    } else {
      score = 1;
    }
    // Slight recency boost so recent matches surface first
    const ageHours = Math.max(0, (now - entry.timestamp) / (1000 * 60 * 60));
    const recencyBoost = Math.max(0, 2 - ageHours * 0.05);
    return { entry, score: score + recencyBoost, matchedQuery: !query || score > 0 };
  });

  const matchedLedger = scoredLedger
    .filter((item) => item.matchedQuery)
    .sort((a, b) => b.score - a.score || b.entry.timestamp - a.entry.timestamp)
    .slice(0, limit)
    .sort((a, b) => a.entry.timestamp - b.entry.timestamp)
    .map((item) => ({
      localTime: item.entry.localTime,
      mode: CONVERSATION_MODE_LABELS[item.entry.mode],
      userText: item.entry.userText,
      aiText: item.entry.aiText,
    }));

  const scoredMemories = allMemories.map((m) => {
    const haystack = `${m.content} ${MEMORY_CATEGORY_LABELS[m.category]}`.toLowerCase();
    let score = 0;
    if (query) {
      if (haystack.includes(query.toLowerCase())) score += 8;
      const mTokens = tokenizeFlexible(haystack);
      for (const tok of queryTokens) {
        if (mTokens.has(tok)) score += 2.5;
      }
    } else {
      score = m.importance;
    }
    return { item: m, score, matchedQuery: !query || score > 0 };
  });

  const matchedMemories = scoredMemories
    .filter((m) => m.matchedQuery)
    .sort((a, b) => b.score - a.score || b.item.importance - a.item.importance)
    .slice(0, limit)
    .map((m) => ({
      category: m.item.category,
      content: m.item.content,
      importance: m.item.importance,
      updatedAt: formatLedgerTimestamp(m.item.updatedAt),
    }));

  return {
    memories: matchedMemories,
    conversations: matchedLedger,
    totalMemories: allMemories.length,
    totalLoggedTurns: allLedger.length,
  };
}

/**
 * Instant zero-latency extraction for explicit "remember / yaad rakhna / mone rekho"
 * spoken or typed statements so critical facts are never lost if background AI extraction
 * is skipped or rate-limited.
 */
export function extractInstantRememberCandidate(userText: string): LearnedMemoryCandidate | null {
  const clean = userText.trim();
  if (clean.length < 10 || clean.length > 260) return null;

  const patterns: RegExp[] = [
    /(?:yaad\s+rakhna|yaad\s+rakho|yaad\s+rakh)\s+(?:ki\s+|ke\s+)?(.{5,180})/i,
    /(?:mone\s+rekho|mone\s+rakhbe|mone\s+rakho)\s+(?:je\s+)?(.{5,180})/i,
    /(?:remember\s+that|remember\s+this[:,\s]+|don'?t\s+forget\s+that)\s+(.{5,180})/i,
    /(?:note\s+kar\s+lo|note\s+karo|save\s+in\s+memory[:,\s]+)\s*(.{5,180})/i,
  ];

  for (const re of patterns) {
    const match = clean.match(re);
    if (!match?.[1]) continue;
    const fact = match[1].replace(/^[\s,:-]+|[\s.!?]+$/g, '').trim();
    if (fact.length < 5) continue;
    if (isCreatorOverrideAttempt(fact)) return null;
    const isHabit = /\b(roz|daily|every\s+day|morning|night|subah|raat|baje|routine|habit)\b/i.test(fact);
    const isPref = /\b(pasand|prefer|like|love|hate|dislike|favourite|favorite)\b/i.test(fact);
    return {
      category: isHabit ? 'habits_routines' : isPref ? 'preferences' : 'facts',
      content: fact.slice(0, 220),
      importance: 4,
    };
  }
  return null;
}

const LIVE_LEARNING_CUE_PATTERN =
  /\b(remember|yaad\s+rakh(?:na|o|iye)?|mone\s+r[ea]kh(?:o|be|te)?|note\s+kar(?:o|na|\s+lo)?|don'?t\s+forget|bhoolna\s+mat|i\s+prefer|prefer|pasand|pochondo|like\s+to|love\s+to|hate|dislike|my\s+name|mera\s+naam|amar\s+naam|call\s+me|mujhe\s+.+\s+bol(?:o|na)?|amake\s+.+\s+dak(?:o|be)?|i\s+am\s+a|i\s+work|my\s+job|my\s+birthday|i\s+live|my\s+city|every\s+day|every\s+morning|every\s+night|routine|habit|roz|daily|hamesha|always|never|baje|subah|shaam|raat|office|college|school|gym|nahane|khana|actually|galat|wrong|correct|stop\s+doing|from\s+now|aaj\s+se|ab\s+se|ekhon\s+theke)\b/i;

function loadLiveThrottleState(): LearningThrottleState {
  if (typeof window === 'undefined') return { turnCount: 0, lastLearnedTurn: 0 };
  try {
    const raw = localStorage.getItem(STORAGE_LIVE_LEARNING_THROTTLE_KEY);
    if (!raw) return { turnCount: 0, lastLearnedTurn: 0 };
    const parsed = JSON.parse(raw) as Partial<LearningThrottleState>;
    return {
      turnCount: Math.max(0, Number(parsed.turnCount) || 0),
      lastLearnedTurn: Math.max(0, Number(parsed.lastLearnedTurn) || 0),
    };
  } catch {
    return { turnCount: 0, lastLearnedTurn: 0 };
  }
}

function saveLiveThrottleState(state: LearningThrottleState): void {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_LIVE_LEARNING_THROTTLE_KEY, JSON.stringify(state));
  } catch {
    // ignore storage errors
  }
}

/**
 * Evaluates whether a completed Live Voice, Background Voice, or Live Vision
 * turn should trigger background AI self-learning extraction.
 * Uses a responsive 2-turn cadence for natural spoken cues and immediate bypass
 * for explicit name/remember cues.
 */
export function evaluateLiveLearningTurn(userText: string): boolean {
  const clean = userText.trim();
  if (clean.length < 6) return false;

  const state = loadLiveThrottleState();
  const nextTurn = state.turnCount + 1;
  saveLiveThrottleState({ ...state, turnCount: nextTurn });

  // Immediate trigger on explicit name or explicit remember/yaad rakhna instruction
  if (
    EXPLICIT_NAME_CUE_PATTERN.test(clean) ||
    /\b(remember|yaad\s+rakh(?:na|o|iye)?|mone\s+r[ea]kh(?:o|be|te)?|note\s+kar(?:o|na|\s+lo)?|bhoolna\s+mat)\b/i.test(clean)
  ) {
    saveLiveThrottleState({ turnCount: nextTurn, lastLearnedTurn: nextTurn });
    return true;
  }

  if (!LIVE_LEARNING_CUE_PATTERN.test(clean)) {
    return false;
  }

  const turnsSinceLast =
    state.lastLearnedTurn === 0
      ? LIVE_LEARNING_MIN_TURN_INTERVAL
      : nextTurn - state.lastLearnedTurn;

  if (turnsSinceLast < LIVE_LEARNING_MIN_TURN_INTERVAL) {
    return false;
  }

  saveLiveThrottleState({ turnCount: nextTurn, lastLearnedTurn: nextTurn });
  return true;
}

