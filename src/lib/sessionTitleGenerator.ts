import { GoogleGenAI, ThinkingLevel } from '@google/genai';
import type { ChatSessionMode, ChatSessionRecord, HistoryTimeBucket } from '../types';
import { getCustomApiKey } from './apiConfig';

const MAX_TITLE_CHARS = 54;
const MAX_PREVIEW_CHARS = 140;

const BUCKET_ORDER: readonly HistoryTimeBucket[] = [
  'Pinned',
  'Today',
  'Yesterday',
  'Previous 7 Days',
  'Older',
];

export interface HistorySessionGroup {
  bucket: HistoryTimeBucket;
  sessions: ChatSessionRecord[];
}

/**
 * Strips markdown syntax, code fences, links, and redundant whitespace to produce
 * a crisp plain-text preview for history list rows and fallback titles.
 */
export function sanitizePreviewText(raw: string, maxLength = MAX_PREVIEW_CHARS): string {
  if (!raw) return '';
  const cleaned = raw
    .replace(/```[\s\S]*?```/g, ' [code] ')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/^\s{0,3}(?:>+|#{1,6}|[-*+]|\d+\.)\s+/gm, '')
    .replace(/(\*\*|__|\*|_|~~)/g, '')
    .replace(/\s+/g, ' ')
    .trim();

  if (cleaned.length <= maxLength) return cleaned;
  const slice = cleaned.slice(0, maxLength - 1);
  const lastSpace = slice.lastIndexOf(' ');
  const cut = lastSpace > Math.floor(maxLength * 0.55) ? slice.slice(0, lastSpace) : slice;
  return `${cut.trimEnd()}…`;
}

/**
 * Generates an instant, zero-latency local fallback title from the first user turn
 * so offline sessions and newly started conversations never appear blank.
 */
export function generateFallbackSessionTitle(
  firstPrompt: string,
  mode: ChatSessionMode = 'chat'
): string {
  const plain = sanitizePreviewText(firstPrompt, 120)
    .replace(/^["'“”‘’]+|["'“”‘’]+$/g, '')
    .replace(/^(?:hey\s+jarvis|jarvis|ok\s+jarvis|hi\s+jarvis|hello\s+jarvis)[,:\s-]*/i, '')
    .trim();

  if (!plain) {
    switch (mode) {
      case 'voice':
        return 'Voice Conversation';
      case 'live_call':
        return 'Live Voice Call';
      case 'live_vision':
        return 'Live Camera Session';
      default:
        return 'New Conversation';
    }
  }

  // Prefer the first natural sentence or clause if concise
  const sentenceSplit = plain.split(/[.!?।\n]+/)[0]?.trim() || plain;
  const candidate = sentenceSplit.length >= 6 ? sentenceSplit : plain;

  if (candidate.length <= MAX_TITLE_CHARS) {
    return capitalizeFirst(candidate);
  }

  const trimmed = candidate.slice(0, MAX_TITLE_CHARS - 1);
  const lastSpace = trimmed.lastIndexOf(' ');
  const cut = lastSpace >= 18 ? trimmed.slice(0, lastSpace) : trimmed;
  return `${capitalizeFirst(cut.trimEnd())}…`;
}

function capitalizeFirst(value: string): string {
  if (!value) return value;
  const first = value.charAt(0);
  const upper = first.toUpperCase();
  return first === upper ? value : `${upper}${value.slice(1)}`;
}

/**
 * Validates and cleans an LLM-generated session title (3–6 words, no quotes or markdown).
 */
export function sanitizeAiTitle(raw: string): string | null {
  if (!raw) return null;
  const firstLine = raw
    .split(/\r?\n/)
    .map((line) => line.trim())
    .find((line) => line.length > 0);
  if (!firstLine) return null;

  const cleaned = firstLine
    .replace(/^[-*•\d.)\s]+/, '')
    .replace(/^(?:title\s*:\s*)/i, '')
    .replace(/^["'`“”‘’]+|["'`“”‘’]+$/g, '')
    .replace(/[*_`#]/g, '')
    .replace(/[.!?।,:;]+$/g, '')
    .replace(/\s+/g, ' ')
    .trim();

  if (cleaned.length < 2 || cleaned.length > 68) return null;
  if (/^(?:untitled|new chat|conversation|chat)$/i.test(cleaned)) return null;

  return cleaned.length > MAX_TITLE_CHARS
    ? `${cleaned.slice(0, MAX_TITLE_CHARS - 1).trimEnd()}…`
    : cleaned;
}

/**
 * Non-blocking, best-effort Gemini Flash-Lite title refiner.
 * Runs silently in the background after the first assistant reply; returns null
 * safely whenever offline, missing a key, rate-limited, or timed out.
 */
export async function refineSessionTitleWithGemini(
  userMessage: string,
  aiReply: string
): Promise<string | null> {
  if (typeof navigator !== 'undefined' && !navigator.onLine) return null;
  const apiKey = getCustomApiKey();
  if (!apiKey) return null;

  const cleanUser = sanitizePreviewText(userMessage, 320);
  const cleanAi = sanitizePreviewText(aiReply, 280);
  if (!cleanUser && !cleanAi) return null;

  const prompt = [
    'Generate a concise, natural 3 to 5 word title for this chat conversation.',
    'Rules:',
    '- Output ONLY the title text. No quotes, no emojis, no markdown, no trailing period.',
    '- Match the primary language/script used by the user (English, Hinglish, or Bengali).',
    '- Capture the concrete topic rather than generic phrases like "User Question".',
    '',
    `User: ${cleanUser || '(shared media)'}`,
    cleanAi ? `Assistant: ${cleanAi}` : '',
  ]
    .filter(Boolean)
    .join('\n');

  let timeoutId: number | null = null;
  try {
    const ai = new GoogleGenAI({ apiKey, apiVersion: 'v1beta' });
    const titlePromise = (async () => {
      const titleModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;
      for (const model of titleModels) {
        try {
          const response = await ai.models.generateContent({
            model,
            contents: prompt,
            config: {
              temperature: 0.25,
              maxOutputTokens: 28,
              thinkingConfig: {
                thinkingLevel:
                  model === 'gemini-4-hydrogen' ? ThinkingLevel.LOW : ThinkingLevel.MINIMAL,
              },
            },
          });
          const refined = sanitizeAiTitle(response.text || '');
          if (refined) return refined;
        } catch {
          continue;
        }
      }
      return null;
    })();

    const timeoutPromise = new Promise<null>((resolve) => {
      timeoutId = window.setTimeout(() => resolve(null), 8000);
    });

    return await Promise.race([titlePromise, timeoutPromise]);
  } catch {
    return null;
  } finally {
    if (timeoutId !== null) {
      window.clearTimeout(timeoutId);
    }
  }
}

function getLocalDayStart(epochMs: number): number {
  const d = new Date(epochMs);
  d.setHours(0, 0, 0, 0);
  return d.getTime();
}

export function resolveHistoryTimeBucket(
  session: ChatSessionRecord,
  nowMs = Date.now()
): HistoryTimeBucket {
  if (session.isPinned) return 'Pinned';

  const todayStart = getLocalDayStart(nowMs);
  const yesterdayStart = todayStart - 24 * 60 * 60 * 1000;
  const sevenDaysStart = todayStart - 7 * 24 * 60 * 60 * 1000;
  const ts = session.updatedAt || session.createdAt;

  if (ts >= todayStart) return 'Today';
  if (ts >= yesterdayStart) return 'Yesterday';
  if (ts >= sevenDaysStart) return 'Previous 7 Days';
  return 'Older';
}

/**
 * Groups sessions into Gemini-style chronological sections:
 * Pinned (sorted by pinnedAt desc), Today, Yesterday, Previous 7 Days, Older (each sorted by updatedAt desc).
 */
export function groupSessionsByTimeBucket(
  sessions: ChatSessionRecord[],
  nowMs = Date.now()
): HistorySessionGroup[] {
  const buckets = new Map<HistoryTimeBucket, ChatSessionRecord[]>();
  for (const b of BUCKET_ORDER) {
    buckets.set(b, []);
  }

  for (const session of sessions) {
    const bucket = resolveHistoryTimeBucket(session, nowMs);
    buckets.get(bucket)?.push(session);
  }

  const result: HistorySessionGroup[] = [];
  for (const bucket of BUCKET_ORDER) {
    const list = buckets.get(bucket);
    if (!list || list.length === 0) continue;

    if (bucket === 'Pinned') {
      list.sort(
        (a, b) =>
          (b.pinnedAt ?? b.updatedAt) - (a.pinnedAt ?? a.updatedAt) ||
          b.updatedAt - a.updatedAt
      );
    } else {
      list.sort((a, b) => b.updatedAt - a.updatedAt);
    }
    result.push({ bucket, sessions: list });
  }

  return result;
}

/**
 * Formats a compact relative timestamp suitable for mono tabular labels in session rows.
 */
export function formatRelativeSessionTime(epochMs: number, nowMs = Date.now()): string {
  if (!Number.isFinite(epochMs) || epochMs <= 0) return '';
  const diffMs = Math.max(0, nowMs - epochMs);
  const diffMin = Math.floor(diffMs / 60_000);
  if (diffMin < 1) return 'Now';
  if (diffMin < 60) return `${diffMin}m`;

  const todayStart = getLocalDayStart(nowMs);
  if (epochMs >= todayStart) {
    const diffHours = Math.floor(diffMin / 60);
    return `${diffHours}h`;
  }

  const yesterdayStart = todayStart - 24 * 60 * 60 * 1000;
  if (epochMs >= yesterdayStart) return 'Yesterday';

  const date = new Date(epochMs);
  const sevenDaysStart = todayStart - 7 * 24 * 60 * 60 * 1000;
  if (epochMs >= sevenDaysStart) {
    return date.toLocaleDateString([], { weekday: 'short' });
  }

  const sameYear = date.getFullYear() === new Date(nowMs).getFullYear();
  return date.toLocaleDateString(
    [],
    sameYear
      ? { month: 'short', day: 'numeric' }
      : { month: 'short', day: 'numeric', year: '2-digit' }
  );
}
