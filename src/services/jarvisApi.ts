import type { AssistantLanguage, ChatContentTurn, GroundingSource, ToolCallItem } from '../types';
import {
  getApiRequestHeaders,
  getCustomApiKey,
  resolveApiUrl,
} from '../lib/apiConfig';
import {
  extractLearnedMemoriesDirect,
  runDirectWebSearch,
  streamChatDirect,
  type DirectWebSearchResult,
} from '../lib/directGemini';
import type { LearnedMemoryCandidate } from '../lib/memoryBank';
import {
  buildJarvisCallTtsStylePrompt,
  buildJarvisTtsStylePrompt,
  getLockedAssistantLanguage,
} from '../lib/assistantPersonality';
import { setNativeReplyAudioDucking } from '../lib/automationBridge';
import { recordDiagnosticEvent } from '../lib/diagnosticCollector';
import { buildRichLocalTimeContext } from '../lib/reminderStore';

export class ChatApiError extends Error {
  status?: number;
  retryAfterSeconds?: number;

  constructor(message: string, status?: number, retryAfterSeconds?: number) {
    super(message);
    this.name = 'ChatApiError';
    this.status = status;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

export interface StreamChatOptions {
  contents: ChatContentTurn[];
  enableSearch: boolean;
  enableHardwareTools: boolean;
  memoryContext?: string;
  language?: AssistantLanguage;
  forceDirect?: boolean;
  signal?: AbortSignal;
  onDelta: (textChunk: string) => void;
  onGrounding?: (urls: GroundingSource[], queries?: string[]) => void;
  onToolCall?: (calls: ToolCallItem[], modelContent: ChatContentTurn | null) => void;
}

function wrapChatError(err: unknown): Error {
  if (err instanceof ChatApiError) return err;
  if ((err as Error)?.name === 'AbortError') return err as Error;
  const typed = err as Error & { status?: number; retryAfterSeconds?: number };
  const msg = typed?.message || 'Unable to reach JARVIS right now.';
  const is429 =
    typed?.status === 429 ||
    msg.includes('429') ||
    msg.toLowerCase().includes('rate limit') ||
    msg.includes('RESOURCE_EXHAUSTED');
  if (is429) {
    return new ChatApiError(msg, 429, typed?.retryAfterSeconds ?? 15);
  }
  return new ChatApiError(msg, typed?.status, typed?.retryAfterSeconds);
}

export async function streamChat(options: StreamChatOptions): Promise<void> {
  const effectiveLanguage: AssistantLanguage = options.language ?? getLockedAssistantLanguage();
  const customKey = getCustomApiKey();

  // When using Gemini Files API URIs uploaded with the user's own key,
  // stream directly via that key to guarantee file ownership and avoid serverless limits.
  if (options.forceDirect && customKey) {
    try {
      await streamChatDirect(customKey, { ...options, language: effectiveLanguage });
      return;
    } catch (err) {
      const wrapped = wrapChatError(err);
      if (wrapped.name !== 'AbortError') {
        recordDiagnosticEvent({
          category: 'api_error',
          source: 'streamChatDirect',
          message: wrapped.message,
          details: wrapped instanceof ChatApiError && wrapped.status ? { status: wrapped.status } : undefined,
        });
      }
      throw wrapped;
    }
  }

  let emittedAnyOutput = false;

  const attemptServerStream = async (): Promise<'ok' | 'fallback_direct'> => {
    const localController = new AbortController();
    let timedOut = false;
    let inactivityTimer: ReturnType<typeof setTimeout> | null = null;

    const resetWatchdog = (ms: number) => {
      if (inactivityTimer) clearTimeout(inactivityTimer);
      inactivityTimer = setTimeout(() => {
        timedOut = true;
        localController.abort();
      }, ms);
    };

    const clearWatchdog = () => {
      if (inactivityTimer) {
        clearTimeout(inactivityTimer);
        inactivityTimer = null;
      }
    };

    const onExternalAbort = () => localController.abort();
    if (options.signal) {
      if (options.signal.aborted) {
        localController.abort();
      } else {
        options.signal.addEventListener('abort', onExternalAbort, { once: true });
      }
    }

    resetWatchdog(35000);

    try {
      const response = await fetch(resolveApiUrl('/api/chat'), {
        method: 'POST',
        headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
        signal: localController.signal,
        body: JSON.stringify({
          contents: options.contents,
          enableSearch: options.enableSearch,
          enableHardwareTools: options.enableHardwareTools,
          memoryContext: options.memoryContext || '',
          language: effectiveLanguage,
          localTime: buildRichLocalTimeContext(),
        }),
      });

      const contentType = (response.headers.get('content-type') || '').toLowerCase();
      const isMissingBackend = response.status === 404 || contentType.includes('text/html');

      if (isMissingBackend && customKey) {
        return 'fallback_direct';
      }

      if (!response.ok || !response.body) {
        let message = `Request failed (${response.status})`;
        let retryAfterSeconds: number | undefined;
        try {
          const json = await response.json();
          if (json?.error || json?.message) message = json.error || json.message;
          if (typeof json?.retryAfterSeconds === 'number') {
            retryAfterSeconds = json.retryAfterSeconds;
          }
        } catch {
          // keep default message
        }
        if (response.status === 413) {
          message =
            'Attachment exceeds the 4 MB server payload limit. Trim your video under 3 MB or add a Gemini API key in Settings.';
        } else if (response.status === 404) {
          message =
            'Backend /api/chat route not found (404). Save your Gemini API key in Settings for automatic direct fallback.';
        }
        throw new ChatApiError(
          message,
          response.status,
          response.status === 429 ? retryAfterSeconds ?? 15 : retryAfterSeconds
        );
      }

      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = '';

      const dispatchEvent = (rawEvent: string) => {
        const lines = rawEvent.split('\n');
        let eventName = 'message';
        const dataLines: string[] = [];

        for (const line of lines) {
          if (line.startsWith('event:')) {
            eventName = line.slice(6).trim();
          } else if (line.startsWith('data:')) {
            dataLines.push(line.slice(5).trim());
          }
        }

        if (dataLines.length === 0) return;
        const payloadStr = dataLines.join('\n');

        let payload: any;
        try {
          payload = JSON.parse(payloadStr);
        } catch {
          return;
        }

        if (eventName === 'delta' && typeof payload.text === 'string') {
          emittedAnyOutput = true;
          options.onDelta(payload.text);
        } else if (
          eventName === 'grounding' &&
          (Array.isArray(payload.urls) || Array.isArray(payload.queries))
        ) {
          options.onGrounding?.(
            Array.isArray(payload.urls) ? payload.urls : [],
            Array.isArray(payload.queries) ? payload.queries : undefined
          );
        } else if (eventName === 'tool_call' && Array.isArray(payload.calls)) {
          emittedAnyOutput = true;
          options.onToolCall?.(payload.calls, payload.modelContent || null);
        } else if (eventName === 'error') {
          const status = typeof payload.status === 'number' ? payload.status : undefined;
          const retrySec =
            typeof payload.retryAfterSeconds === 'number'
              ? payload.retryAfterSeconds
              : status === 429
                ? 15
                : undefined;
          throw new ChatApiError(
            payload.message || 'Streaming response failed.',
            status,
            retrySec
          );
        }
      };

      try {
        while (true) {
          resetWatchdog(35000);
          const { done, value } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');

          let separatorIdx = buffer.indexOf('\n\n');
          while (separatorIdx !== -1) {
            const chunk = buffer.slice(0, separatorIdx).trim();
            buffer = buffer.slice(separatorIdx + 2);
            if (chunk) dispatchEvent(chunk);
            separatorIdx = buffer.indexOf('\n\n');
          }
        }

        if (buffer.trim()) {
          dispatchEvent(buffer.trim());
        }
      } finally {
        reader.releaseLock();
      }

      return 'ok';
    } catch (err) {
      if (timedOut && !options.signal?.aborted) {
        recordDiagnosticEvent({
          category: 'timeout_error',
          source: 'streamChat',
          message: 'Chat stream connection timed out (35s watchdog).',
          details: { status: 504 },
        });
        throw new ChatApiError('Connection timed out. Please try again.', 504);
      }
      throw wrapChatError(err);
    } finally {
      clearWatchdog();
      if (options.signal) {
        options.signal.removeEventListener('abort', onExternalAbort);
      }
    }
  };

  let fallbackToDirect = false;
  let lastErr: unknown = null;

  for (let attempt = 0; attempt < 2; attempt += 1) {
    try {
      const outcome = await attemptServerStream();
      if (outcome === 'fallback_direct') {
        fallbackToDirect = true;
      }
      lastErr = null;
      break;
    } catch (err) {
      if ((err as Error)?.name === 'AbortError' || options.signal?.aborted) {
        throw err;
      }
      lastErr = err;
      if (emittedAnyOutput) {
        throw wrapChatError(err);
      }

      const apiErr = err instanceof ChatApiError ? err : null;
      const status = apiErr?.status;
      const isAuthOrPayloadError = status === 401 || status === 403 || status === 413;

      // Seamless automatic failover to direct Gemini client when backend fails (network/5xx/504/404/429)
      if (customKey && !isAuthOrPayloadError) {
        fallbackToDirect = true;
        lastErr = null;
        break;
      }

      // Without a custom key, retry once on transient network/502/503/504 errors
      const isTransientBackendErr =
        status === undefined || status === 502 || status === 503 || status === 504;
      if (attempt === 0 && isTransientBackendErr) {
        await new Promise((resolve) => setTimeout(resolve, 600));
        if (!options.signal?.aborted) {
          continue;
        }
      }

      const wrapped = wrapChatError(err);
      recordDiagnosticEvent({
        category: wrapped instanceof ChatApiError && wrapped.status === 504 ? 'timeout_error' : 'api_error',
        source: 'streamChat',
        message: wrapped.message,
        details: wrapped instanceof ChatApiError && wrapped.status ? { status: wrapped.status } : undefined,
      });
      throw wrapped;
    }
  }

  if (fallbackToDirect) {
    if (!customKey) {
      recordDiagnosticEvent({
        category: 'api_error',
        source: 'streamChat',
        message: 'Backend /api/chat route not found (404) and no custom Gemini API key is configured.',
        details: { status: 404 },
      });
      throw new ChatApiError(
        'Backend /api/chat route not found (404). Add your Gemini API key in Settings to enable direct chat.',
        404
      );
    }
    try {
      await streamChatDirect(customKey, { ...options, language: effectiveLanguage });
      return;
    } catch (err) {
      const wrapped = wrapChatError(err);
      if (wrapped.name !== 'AbortError') {
        recordDiagnosticEvent({
          category: 'api_error',
          source: 'streamChatDirect.fallback',
          message: wrapped.message,
          details: wrapped instanceof ChatApiError && wrapped.status ? { status: wrapped.status } : undefined,
        });
      }
      throw wrapped;
    }
  }

  if (lastErr) {
    const wrapped = wrapChatError(lastErr);
    recordDiagnosticEvent({
      category: 'api_error',
      source: 'streamChat',
      message: wrapped.message,
      details: wrapped instanceof ChatApiError && wrapped.status ? { status: wrapped.status } : undefined,
    });
    throw wrapped;
  }
}

export async function fetchEmbedding(text: string): Promise<number[] | null> {
  if (!text.trim()) return null;
  try {
    const res = await fetch(resolveApiUrl('/api/embed'), {
      method: 'POST',
      headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ text }),
    });
    if (!res.ok) return null;
    const data = await res.json();
    return Array.isArray(data.embedding) ? data.embedding : null;
  } catch {
    return null;
  }
}

export async function extractLearnedMemories(params: {
  userText: string;
  aiText?: string;
  existingMemories?: string[];
}): Promise<LearnedMemoryCandidate[]> {
  if (!params.userText.trim()) return [];

  try {
    const res = await fetch(resolveApiUrl('/api/learn'), {
      method: 'POST',
      headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({
        userText: params.userText,
        aiText: params.aiText || '',
        existingMemories: params.existingMemories || [],
      }),
    });

    const contentType = (res.headers.get('content-type') || '').toLowerCase();
    if ((res.status === 404 || contentType.includes('text/html')) && getCustomApiKey()) {
      return extractLearnedMemoriesDirect(getCustomApiKey(), params);
    }
    if (!res.ok) return [];
    const data = (await res.json()) as { memories?: LearnedMemoryCandidate[] };
    return Array.isArray(data.memories) ? data.memories : [];
  } catch {
    const customKey = getCustomApiKey();
    if (customKey) {
      return extractLearnedMemoriesDirect(customKey, params);
    }
    return [];
  }
}

// Clean, Zero-Latency Pipelined WAV Audio TTS Player & Live Streaming Speech Queue
// Supports Offline Piper (`hi_IN-pratham-medium`), Gemini Cloud TTS (`/api/tts`),
// and Browser Built-in (`speechSynthesis`), with persistent Web Audio API AudioContext,
// pre-decoded AudioBuffer 3-chunk lookahead, and real-time streaming speech playback.
import type { VoiceEngineType } from '../types';
import {
  cleanTextForSpeech,
  extractCompletedStreamingSpeechChunks,
  getPiperEngineSnapshot,
  prewarmOfflinePiperSentence,
  splitSpeechIntoProgressiveChunks,
  synthesizeWithOfflinePiper,
  synthesizeWithOfflinePiperPcm,
} from '../lib/piperTts';

let sharedTtsAudioContext: AudioContext | null = null;
const activeScheduledSources = new Set<AudioBufferSourceNode>();
const activeTimelineCancelers = new Set<() => void>();
let activeAudioElement: HTMLAudioElement | null = null;
let activeAudioObjectUrl: string | null = null;
let activeTtsAbort: AbortController | null = null;
let activePlaybackResolver: (() => void) | null = null;
let activePlaybackWatchdog: ReturnType<typeof setTimeout> | null = null;
let activeBrowserKeepAliveTimer: ReturnType<typeof setInterval> | null = null;
let activeStreamingSessionAbort: (() => void) | null = null;
let ttsRateLimitedUntil = 0;
let replyDuckActive = false;
let replyDuckWatchdog: ReturnType<typeof setTimeout> | null = null;

function clearReplyDuckWatchdog(): void {
  if (replyDuckWatchdog !== null) {
    clearTimeout(replyDuckWatchdog);
    replyDuckWatchdog = null;
  }
}

function engageReplyDucking(maxDurationMs = 45_000): void {
  clearReplyDuckWatchdog();
  replyDuckWatchdog = setTimeout(() => {
    replyDuckWatchdog = null;
    releaseReplyDucking();
  }, Math.max(8_000, maxDurationMs));
  if (replyDuckActive) return;
  replyDuckActive = true;
  void setNativeReplyAudioDucking(true);
}

function releaseReplyDucking(): void {
  clearReplyDuckWatchdog();
  if (!replyDuckActive) return;
  replyDuckActive = false;
  void setNativeReplyAudioDucking(false);
}

// Client-side LRU cache for Gemini TTS sentence WAV blobs (including in-flight promises for pre-warming)
const geminiTtsBlobCache = new Map<string, Blob>();
const geminiTtsInFlight = new Map<string, Promise<Blob | null>>();
const GEMINI_TTS_CACHE_MAX = 60;

interface PreparedAudioChunk {
  wavBlob: Blob | null;
  audioBuffer: AudioBuffer | null;
}

function getOrCreateTtsAudioContext(): AudioContext | null {
  if (typeof window === 'undefined') return null;
  if (!sharedTtsAudioContext) {
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (AudioCtx) {
      try {
        sharedTtsAudioContext = new AudioCtx();
      } catch {
        sharedTtsAudioContext = null;
      }
    }
  }
  if (sharedTtsAudioContext && sharedTtsAudioContext.state === 'suspended') {
    void sharedTtsAudioContext.resume().catch(() => {});
  }
  return sharedTtsAudioContext;
}

// Unlock AudioContext on user interactions so async TTS playback never hits autoplay blocks
if (typeof window !== 'undefined') {
  const unlockAudio = () => {
    const ctx = getOrCreateTtsAudioContext();
    if (ctx && ctx.state === 'suspended') {
      void ctx.resume().catch(() => {});
    }
  };
  window.addEventListener('pointerdown', unlockAudio, { passive: true });
  window.addEventListener('keydown', unlockAudio, { passive: true });
  window.addEventListener('touchstart', unlockAudio, { passive: true });
}

function clearPlaybackWatchdog(): void {
  if (activePlaybackWatchdog !== null) {
    clearTimeout(activePlaybackWatchdog);
    activePlaybackWatchdog = null;
  }
}

function clearBrowserKeepAlive(): void {
  if (activeBrowserKeepAliveTimer !== null) {
    clearInterval(activeBrowserKeepAliveTimer);
    activeBrowserKeepAliveTimer = null;
  }
}

function revokeActiveAudioObjectUrl(): void {
  if (activeAudioObjectUrl) {
    try {
      URL.revokeObjectURL(activeAudioObjectUrl);
    } catch {
      // ignore
    }
    activeAudioObjectUrl = null;
  }
}

function resolveActivePlayback(): void {
  clearPlaybackWatchdog();
  clearBrowserKeepAlive();
  revokeActiveAudioObjectUrl();
  if (activePlaybackResolver) {
    const fn = activePlaybackResolver;
    activePlaybackResolver = null;
    fn();
  }
}

export function stopSpokenReply(): void {
  clearPlaybackWatchdog();
  clearBrowserKeepAlive();
  if (activeStreamingSessionAbort) {
    const cancelStream = activeStreamingSessionAbort;
    activeStreamingSessionAbort = null;
    cancelStream();
  }
  if (activeTtsAbort) {
    activeTtsAbort.abort();
    activeTtsAbort = null;
  }
  for (const cancelTimeline of Array.from(activeTimelineCancelers)) {
    try {
      cancelTimeline();
    } catch {
      // ignore
    }
  }
  activeTimelineCancelers.clear();
  for (const source of Array.from(activeScheduledSources)) {
    try {
      source.onended = null;
      source.stop();
      source.disconnect();
    } catch {
      // ignore
    }
  }
  activeScheduledSources.clear();
  if (activeAudioElement) {
    activeAudioElement.onended = null;
    activeAudioElement.onerror = null;
    activeAudioElement.pause();
    activeAudioElement.src = '';
    activeAudioElement = null;
  }
  revokeActiveAudioObjectUrl();
  if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
    try {
      if (window.speechSynthesis.speaking || window.speechSynthesis.pending) {
        window.speechSynthesis.cancel();
      }
    } catch {
      // ignore
    }
  }
  releaseReplyDucking();
  resolveActivePlayback();
}

/**
 * Pre-decodes a WAV Blob into a Web Audio `AudioBuffer` in parallel while the previous
 * sentence is still playing, so sentence-to-sentence transitions start in 0.0ms.
 */
async function decodeWavBlobToAudioBuffer(
  wavBlob: Blob | null,
  signal?: AbortSignal
): Promise<PreparedAudioChunk> {
  if (!wavBlob || wavBlob.size <= 44 || signal?.aborted) {
    return { wavBlob: null, audioBuffer: null };
  }
  const ctx = getOrCreateTtsAudioContext();
  if (!ctx) {
    return { wavBlob, audioBuffer: null };
  }
  try {
    const rawBuffer = await wavBlob.arrayBuffer();
    if (signal?.aborted) return { wavBlob: null, audioBuffer: null };
    const audioBuffer = await ctx.decodeAudioData(rawBuffer.slice(0));
    if (signal?.aborted) return { wavBlob: null, audioBuffer: null };
    return { wavBlob, audioBuffer };
  } catch {
    return { wavBlob, audioBuffer: null };
  }
}

function computeInterChunkGapSec(text: string): number {
  const trimmed = text.trim();
  if (!trimmed) return 0.015;
  if (/[.!?।॥]$/.test(trimmed)) return 0.045;
  if (/[,;:—]$/.test(trimmed)) return 0.012;
  return 0.018;
}

class GaplessAudioTimeline {
  private scheduledEndTime = 0;
  private pendingGapSec = 0;
  private pendingNodes = 0;
  private drainWaiters: Array<() => void> = [];
  private timelineWatchdog: ReturnType<typeof setTimeout> | null = null;
  private readonly sessionSources = new Set<AudioBufferSourceNode>();
  private cancelled = false;

  constructor(private readonly signal?: AbortSignal) {
    activeTimelineCancelers.add(this.cancel);
  }

  private clearWatchdog(): void {
    if (this.timelineWatchdog !== null) {
      clearTimeout(this.timelineWatchdog);
      this.timelineWatchdog = null;
    }
  }

  private resolveWaitersIfIdle(): void {
    if (this.pendingNodes > 0 && !this.cancelled) return;
    this.clearWatchdog();
    const waiters = this.drainWaiters.splice(0);
    for (const w of waiters) {
      w();
    }
  }

  public bufferedAheadSeconds(): number {
    const ctx = getOrCreateTtsAudioContext();
    if (!ctx || this.scheduledEndTime <= ctx.currentTime) return 0;
    return this.scheduledEndTime - ctx.currentTime;
  }

  public readonly cancel = (): void => {
    this.cancelled = true;
    this.clearWatchdog();
    for (const src of Array.from(this.sessionSources)) {
      activeScheduledSources.delete(src);
      try {
        src.onended = null;
        src.stop();
        src.disconnect();
      } catch {
        // ignore
      }
    }
    this.sessionSources.clear();
    this.pendingNodes = 0;
    this.scheduledEndTime = 0;
    this.pendingGapSec = 0;
    activeTimelineCancelers.delete(this.cancel);
    this.resolveWaitersIfIdle();
  };

  public async schedulePreparedChunk(
    prepared: PreparedAudioChunk,
    chunkText: string
  ): Promise<boolean> {
    if (this.cancelled || this.signal?.aborted) return false;
    if (!prepared.audioBuffer && (!prepared.wavBlob || prepared.wavBlob.size <= 44)) {
      return false;
    }

    const ctx = getOrCreateTtsAudioContext();
    if (!ctx) return false;

    try {
      if (ctx.state === 'suspended') {
        await Promise.race([
          ctx.resume().catch(() => {}),
          new Promise<void>((resolve) => setTimeout(resolve, 400)),
        ]);
      }
      if (this.cancelled || this.signal?.aborted || ctx.state !== 'running') {
        return false;
      }

      let audioBuffer = prepared.audioBuffer;
      if (!audioBuffer && prepared.wavBlob) {
        const rawBuffer = await prepared.wavBlob.arrayBuffer();
        if (this.cancelled || this.signal?.aborted) return false;
        audioBuffer = await ctx.decodeAudioData(rawBuffer.slice(0));
      }
      if (this.cancelled || this.signal?.aborted || !audioBuffer) {
        return false;
      }

      const source = ctx.createBufferSource();
      source.buffer = audioBuffer;
      source.connect(ctx.destination);

      const now = ctx.currentTime;
      const startTime = Math.max(
        now + 0.008,
        this.scheduledEndTime > 0 ? this.scheduledEndTime + this.pendingGapSec : 0
      );
      const endTime = startTime + audioBuffer.duration;
      this.scheduledEndTime = endTime;
      this.pendingGapSec = computeInterChunkGapSec(chunkText);

      this.pendingNodes += 1;
      this.sessionSources.add(source);
      activeScheduledSources.add(source);

      source.onended = () => {
        source.onended = null;
        this.sessionSources.delete(source);
        activeScheduledSources.delete(source);
        this.pendingNodes = Math.max(0, this.pendingNodes - 1);
        this.resolveWaitersIfIdle();
      };

      const totalRemainingMs = Math.max(5000, Math.ceil((endTime - now) * 1000) + 3500);
      this.clearWatchdog();
      this.timelineWatchdog = setTimeout(() => {
        if (this.pendingNodes > 0) {
          this.cancel();
        }
      }, totalRemainingMs);

      engageReplyDucking(Math.max(15_000, totalRemainingMs + 6_000));
      source.start(startTime);
      return true;
    } catch {
      return false;
    }
  }

  public async waitUntilDrained(): Promise<void> {
    if (this.pendingNodes <= 0 || this.cancelled || this.signal?.aborted) {
      return;
    }
    await new Promise<void>((resolve) => {
      this.drainWaiters.push(resolve);
    });
  }

  public dispose(): void {
    this.clearWatchdog();
    activeTimelineCancelers.delete(this.cancel);
    this.resolveWaitersIfIdle();
  }
}

/**
 * Plays a pre-decoded `AudioBuffer` (or falls back to decoding / `HTMLAudioElement`)
 * using the persistent unlocked Web Audio API `AudioContext` for zero-gap playback.
 */
async function playPreparedAudioChunk(
  prepared: PreparedAudioChunk,
  signal?: AbortSignal
): Promise<boolean> {
  if (signal?.aborted) return false;
  if (!prepared.audioBuffer && (!prepared.wavBlob || prepared.wavBlob.size <= 44)) return false;

  const ctx = getOrCreateTtsAudioContext();
  if (ctx) {
    try {
      if (ctx.state === 'suspended') {
        await Promise.race([
          ctx.resume().catch(() => {}),
          new Promise<void>((resolve) => setTimeout(resolve, 400)),
        ]);
      }
      if (signal?.aborted) return false;
      if (ctx.state === 'running') {
        let audioBuffer = prepared.audioBuffer;
        if (!audioBuffer && prepared.wavBlob) {
          const rawBuffer = await prepared.wavBlob.arrayBuffer();
          if (signal?.aborted) return false;
          audioBuffer = await ctx.decodeAudioData(rawBuffer.slice(0));
        }
        if (signal?.aborted || !audioBuffer) return false;

        return await new Promise<boolean>((resolve) => {
          let settled = false;
          const source = ctx.createBufferSource();
          source.buffer = audioBuffer;
          source.connect(ctx.destination);
          activeScheduledSources.add(source);

          const done = (ok = true) => {
            if (settled) return;
            settled = true;
            clearPlaybackWatchdog();
            source.onended = null;
            activeScheduledSources.delete(source);
            if (activePlaybackResolver === resolveVoid) {
              activePlaybackResolver = null;
            }
            resolve(ok);
          };

          const resolveVoid = () => done(true);
          activePlaybackResolver = resolveVoid;
          source.onended = () => done(true);

          const durationMs = Math.ceil(audioBuffer.duration * 1000) + 2500;
          clearPlaybackWatchdog();
          activePlaybackWatchdog = setTimeout(() => {
            try {
              source.stop();
            } catch {
              // ignore
            }
            done(true);
          }, Math.max(5000, durationMs));

          try {
            // Engage native reply ducking right at playback start (never during silent synthesis)
            engageReplyDucking(Math.max(15_000, durationMs + 6_000));
            source.start(0);
          } catch {
            done(false);
          }
        });
      }
    } catch {
      // Fall through to HTMLAudioElement fallback
    }
  }

  if (signal?.aborted || !prepared.wavBlob) return false;
  const objectUrl = URL.createObjectURL(prepared.wavBlob);
  return playAudioSourceUrl(objectUrl, true);
}

function playAudioSourceUrl(audioSrc: string, isObjectUrl = false): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    let settled = false;
    if (isObjectUrl) {
      activeAudioObjectUrl = audioSrc;
    }
    const audio = new Audio(audioSrc);
    activeAudioElement = audio;

    const done = (ok = true) => {
      if (settled) return;
      settled = true;
      clearPlaybackWatchdog();
      if (activeAudioElement === audio) {
        audio.onended = null;
        audio.onerror = null;
        activeAudioElement = null;
      }
      revokeActiveAudioObjectUrl();
      if (activePlaybackResolver === resolveVoid) activePlaybackResolver = null;
      resolve(ok);
    };

    const resolveVoid = () => done(true);
    activePlaybackResolver = resolveVoid;
    audio.onended = () => done(true);
    audio.onerror = () => done(false);

    clearPlaybackWatchdog();
    activePlaybackWatchdog = setTimeout(() => {
      try {
        audio.pause();
        audio.src = '';
      } catch {
        // ignore
      }
      done(true);
    }, 60_000);

    engageReplyDucking(65_000);
    audio.play().catch(() => done(false));
  });
}

function speakSingleSentenceWithBrowser(spoken: string, signal?: AbortSignal): Promise<void> {
  if (typeof window === 'undefined' || !('speechSynthesis' in window) || !spoken || signal?.aborted) {
    return Promise.resolve();
  }

  return new Promise<void>((resolve) => {
    let settled = false;
    const utterance = new SpeechSynthesisUtterance(spoken);
    const lockedLang = getLockedAssistantLanguage();
    utterance.lang = lockedLang === 'english' ? 'en-GB' : lockedLang === 'benglish' ? 'en-IN' : 'hi-IN';
    utterance.rate = 1.03;

    try {
      const voices = window.speechSynthesis.getVoices();
      const preferred =
        lockedLang === 'english'
          ? voices.find((v) => /en[-_]GB/i.test(v.lang)) ||
            voices.find((v) => /en[-_]IN/i.test(v.lang)) ||
            voices.find((v) => /en[-_]US/i.test(v.lang))
          : lockedLang === 'benglish'
            ? voices.find((v) => /en[-_]IN/i.test(v.lang)) ||
              voices.find((v) => /bn[-_]IN/i.test(v.lang)) ||
              voices.find((v) => /hi[-_]IN/i.test(v.lang)) ||
              voices.find((v) => /en[-_](GB|US)/i.test(v.lang))
            : voices.find((v) => /hi[-_]IN/i.test(v.lang)) ||
              voices.find((v) => /en[-_]IN/i.test(v.lang)) ||
              voices.find((v) => /en[-_](GB|US)/i.test(v.lang));
      if (preferred) {
        utterance.voice = preferred;
        utterance.lang = preferred.lang;
      } else {
        utterance.lang = lockedLang === 'english' ? 'en-GB' : 'en-IN';
      }
    } catch {
      utterance.lang = lockedLang === 'english' ? 'en-GB' : 'en-IN';
    }

    const done = () => {
      if (settled) return;
      settled = true;
      clearPlaybackWatchdog();
      clearBrowserKeepAlive();
      if (activePlaybackResolver === done) activePlaybackResolver = null;
      resolve();
    };

    activePlaybackResolver = done;
    utterance.onend = done;
    utterance.onerror = done;

    // Chrome bug workaround: periodically call resume() every 4s so long utterances never freeze at 14s
    clearBrowserKeepAlive();
    activeBrowserKeepAliveTimer = setInterval(() => {
      try {
        if (window.speechSynthesis.speaking && window.speechSynthesis.paused) {
          window.speechSynthesis.resume();
        }
      } catch {
        // ignore
      }
    }, 4000);

    const watchdogMs = Math.max(8000, Math.min(35000, spoken.length * 115));
    clearPlaybackWatchdog();
    activePlaybackWatchdog = setTimeout(() => {
      try {
        if (window.speechSynthesis.speaking) {
          window.speechSynthesis.cancel();
        }
      } catch {
        // ignore
      }
      done();
    }, watchdogMs);

    try {
      if (window.speechSynthesis.paused) {
        window.speechSynthesis.resume();
      }
      engageReplyDucking(watchdogMs + 5_000);
      window.speechSynthesis.speak(utterance);
    } catch {
      done();
    }
  });
}

async function speakWithBrowserSynthesis(rawText: string, signal?: AbortSignal): Promise<void> {
  if (typeof window === 'undefined' || !('speechSynthesis' in window)) {
    return;
  }
  const chunks = splitSpeechIntoProgressiveChunks(rawText);
  if (chunks.length === 0) return;

  for (const chunk of chunks) {
    if (signal?.aborted) return;
    await speakSingleSentenceWithBrowser(chunk, signal);
  }
}

export function base64ToWavBlob(base64Data: string, rawMimeType?: string): Blob {
  const binaryStr = atob(base64Data);
  const len = binaryStr.length;
  const bytes = new Uint8Array(len);
  for (let i = 0; i < len; i += 1) {
    bytes[i] = binaryStr.charCodeAt(i);
  }

  // Check if already a valid RIFF/WAVE file
  if (
    len >= 44 &&
    bytes[0] === 0x52 && // R
    bytes[1] === 0x49 && // I
    bytes[2] === 0x46 && // F
    bytes[3] === 0x46 && // F
    bytes[8] === 0x57 && // W
    bytes[9] === 0x41 && // A
    bytes[10] === 0x56 && // V
    bytes[11] === 0x45 // E
  ) {
    return new Blob([bytes], { type: 'audio/wav' });
  }

  // Wrap raw 16-bit mono PCM (e.g., audio/L16;codec=pcm;rate=24000) in a 44-byte RIFF WAV header
  const rateMatch = (rawMimeType || '').match(/rate=(\d+)/i);
  const sampleRate = rateMatch ? Number(rateMatch[1]) || 24000 : 24000;
  const numChannels = 1;
  const bitsPerSample = 16;
  const byteRate = (sampleRate * numChannels * bitsPerSample) / 8;
  const blockAlign = (numChannels * bitsPerSample) / 8;

  const wavBuffer = new ArrayBuffer(44 + len);
  const view = new DataView(wavBuffer);
  view.setUint32(0, 0x52494646, false); // "RIFF"
  view.setUint32(4, 36 + len, true);
  view.setUint32(8, 0x57415645, false); // "WAVE"
  view.setUint32(12, 0x666d7420, false); // "fmt "
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true); // PCM
  view.setUint16(22, numChannels, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, byteRate, true);
  view.setUint16(32, blockAlign, true);
  view.setUint16(34, bitsPerSample, true);
  view.setUint32(36, 0x64617461, false); // "data"
  view.setUint32(40, len, true);

  new Uint8Array(wavBuffer, 44).set(bytes);
  return new Blob([wavBuffer], { type: 'audio/wav' });
}

async function synthesizeGeminiTtsDirect(
  apiKey: string,
  cleanedText: string,
  language: AssistantLanguage,
  signal?: AbortSignal,
  styleMode: 'chat' | 'call' = 'chat'
): Promise<{ audio: string; mimeType: string } | null> {
  const ttsModels = [
    'gemini-3.8-flash-lite-tts',
    'gemini-3.8-flash-tts',
  ] as const;
  const ttsStylePrompt =
    styleMode === 'call'
      ? buildJarvisCallTtsStylePrompt(language)
      : buildJarvisTtsStylePrompt(language);

  for (const model of ttsModels) {
    if (signal?.aborted) return null;
    const supportsStyle = model.startsWith('gemini-3.8-');
    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(
      apiKey
    )}`;

    const attemptRequest = async (withStyle: boolean) =>
      fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal,
        body: JSON.stringify({
          contents: [
            {
              role: 'user',
              parts: [
                withStyle
                  ? {
                      text: cleanedText,
                      speechMetadata: { style: ttsStylePrompt },
                    }
                  : { text: cleanedText },
              ],
            },
          ],
          generationConfig: {
            responseModalities: ['AUDIO'],
            speechConfig: {
              voiceConfig: {
                prebuiltVoiceConfig: { voiceName: 'Puck' },
              },
            },
          },
        }),
      });

    for (let retry = 0; retry < (supportsStyle ? 2 : 1); retry += 1) {
      if (signal?.aborted) return null;
      try {
        let res = await attemptRequest(supportsStyle);
        if (res.status === 400 && supportsStyle) {
          res = await attemptRequest(false);
        }
        if (res.status === 503 && supportsStyle && retry === 0) {
          await new Promise((r) => setTimeout(r, 280));
          continue;
        }
        if (!res.ok) break;
        const json = await res.json();
        const parts = json?.candidates?.[0]?.content?.parts || [];
        const inline = parts.find((p: any) => p?.inlineData?.data)?.inlineData;
        if (inline?.data) {
          return {
            audio: inline.data,
            mimeType: inline.mimeType || 'audio/wav',
          };
        }
        break;
      } catch (err) {
        if ((err as Error)?.name === 'AbortError') return null;
        if (supportsStyle && retry === 0) {
          await new Promise((r) => setTimeout(r, 260));
          continue;
        }
        break;
      }
    }
  }
  return null;
}

async function fetchGeminiTtsWavBlob(
  cleanedChunk: string,
  signal?: AbortSignal,
  styleMode: 'chat' | 'call' = 'chat',
  forceBypassCooldown = false
): Promise<Blob | null> {
  const key = cleanedChunk.trim();
  if (!key) return null;

  const language = getLockedAssistantLanguage();
  const cacheKey = `${styleMode}:${language}:${key}`;

  const cached = geminiTtsBlobCache.get(cacheKey);
  if (cached) return cached;

  const existingInFlight = geminiTtsInFlight.get(cacheKey);
  if (existingInFlight) {
    return existingInFlight;
  }

  const customKey = getCustomApiKey();
  if (!customKey && !forceBypassCooldown && Date.now() < ttsRateLimitedUntil) {
    return null;
  }

  const storeCache = (wavBlob: Blob) => {
    if (geminiTtsBlobCache.size >= GEMINI_TTS_CACHE_MAX) {
      const first = geminiTtsBlobCache.keys().next().value;
      if (first) geminiTtsBlobCache.delete(first);
    }
    geminiTtsBlobCache.set(cacheKey, wavBlob);
  };

  const promise = (async (): Promise<Blob | null> => {
    try {
      for (let attempt = 0; attempt < 2; attempt += 1) {
        if (signal?.aborted) return null;
        try {
          const res = await fetch(resolveApiUrl('/api/tts'), {
            method: 'POST',
            headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
            signal,
            body: JSON.stringify({
              text: key,
              voiceName: 'Puck',
              language,
              styleMode,
            }),
          });

          if (res.ok) {
            const data = await res.json();
            if (data?.audio) {
              ttsRateLimitedUntil = 0;
              const wavBlob = base64ToWavBlob(data.audio, data.mimeType);
              storeCache(wavBlob);
              return wavBlob;
            }
          } else if (res.status === 429 && !customKey) {
            if (attempt === 0) {
              await new Promise((r) => setTimeout(r, 550));
              continue;
            }
            ttsRateLimitedUntil = Date.now() + 2_500;
            break;
          } else if (res.status >= 500 && attempt === 0 && !customKey) {
            await new Promise((r) => setTimeout(r, 320));
            continue;
          }
          break;
        } catch (err) {
          if ((err as Error)?.name === 'AbortError' || signal?.aborted) return null;
          if (attempt === 0 && !customKey) {
            await new Promise((r) => setTimeout(r, 320));
            continue;
          }
          break;
        }
      }

      if (customKey && !signal?.aborted) {
        const directAudio = await synthesizeGeminiTtsDirect(
          customKey,
          key,
          language,
          signal,
          styleMode
        );
        if (directAudio?.audio) {
          ttsRateLimitedUntil = 0;
          const wavBlob = base64ToWavBlob(directAudio.audio, directAudio.mimeType);
          storeCache(wavBlob);
          return wavBlob;
        }
      }
      return null;
    } finally {
      geminiTtsInFlight.delete(cacheKey);
    }
  })();

  geminiTtsInFlight.set(cacheKey, promise);
  return promise;
}

/**
 * Pre-warms (synthesizes into RAM cache) completed sentence(s) of a streaming chat reply
 * in the background while the rest of the text is still streaming from `/api/chat`.
 */
export function prewarmSpeechChunk(
  rawChunkText: string,
  voiceEngine: VoiceEngineType = 'gemini'
): void {
  const cleaned = cleanTextForSpeech(rawChunkText);
  if (!cleaned || cleaned.length < 2) return;

  if (voiceEngine === 'piper') {
    const piperSnapshot = getPiperEngineSnapshot();
    if (piperSnapshot.status === 'cached') {
      void prewarmOfflinePiperSentence(cleaned).catch(() => {});
    } else {
      void fetchGeminiTtsWavBlob(cleaned).catch(() => {});
    }
  } else if (voiceEngine === 'gemini') {
    void fetchGeminiTtsWavBlob(cleaned).catch(() => {});
  }
}

async function prepareSingleChunkForEngine(
  chunkText: string,
  voiceEngine: VoiceEngineType,
  signal: AbortSignal,
  awaitModelDownload?: boolean,
  immediate?: boolean,
  styleMode: 'chat' | 'call' = 'chat'
): Promise<{
  mode: 'audio' | 'browser' | 'skip' | 'error';
  prepared?: PreparedAudioChunk;
  text: string;
}> {
  const cleaned = cleanTextForSpeech(chunkText);
  if (!cleaned) return { mode: 'skip', text: '' };

  if (voiceEngine === 'browser') {
    return { mode: 'browser', text: cleaned };
  }

  // Offline Piper (`hi_IN-pratham-medium`) now converts Hinglish, Benglish, English, and
  // Bengali script internally to crisp Devanagari in <0.5ms and plays Float32 PCM directly
  // into Web Audio AudioBuffer (0ms WAV decode overhead) for instant, fluent offline speech!
  if (voiceEngine === 'piper') {
    const ctx = getOrCreateTtsAudioContext();
    if (ctx) {
      const pcmResult = await synthesizeWithOfflinePiperPcm(cleaned, {
        awaitDownload: awaitModelDownload,
        immediate,
      });
      if (signal.aborted) return { mode: 'skip', text: cleaned };
      if (pcmResult && pcmResult.pcm.length > 0) {
        const audioBuffer = ctx.createBuffer(1, pcmResult.pcm.length, pcmResult.sampleRate);
        audioBuffer.getChannelData(0).set(pcmResult.pcm);
        return {
          mode: 'audio',
          prepared: { wavBlob: null, audioBuffer },
          text: cleaned,
        };
      }
    } else {
      const piperBlob = await synthesizeWithOfflinePiper(cleaned, {
        awaitDownload: awaitModelDownload,
        immediate,
      });
      if (signal.aborted) return { mode: 'skip', text: cleaned };
      if (piperBlob && piperBlob.size > 44) {
        const prepared = await decodeWavBlobToAudioBuffer(piperBlob, signal);
        return { mode: 'audio', prepared, text: cleaned };
      }
    }

    // If Piper model is already cached and this tiny fragment had no phonemes, skip cleanly
    if (getPiperEngineSnapshot().status === 'cached') {
      return { mode: 'skip', text: cleaned };
    }
    // Otherwise Piper is still downloading -> cascade to Gemini Cloud TTS
  }

  let geminiBlob = await fetchGeminiTtsWavBlob(cleaned, signal, styleMode, false);
  if (!geminiBlob && !signal.aborted && voiceEngine === 'gemini') {
    // Smart retry once for strict Gemini voice mode before surfacing error (never fall back to robotic browser TTS)
    await new Promise((r) => setTimeout(r, 300));
    if (!signal.aborted) {
      geminiBlob = await fetchGeminiTtsWavBlob(cleaned, signal, styleMode, true);
    }
  }
  if (signal.aborted) return { mode: 'skip', text: cleaned };
  if (geminiBlob && geminiBlob.size > 44) {
    const prepared = await decodeWavBlobToAudioBuffer(geminiBlob, signal);
    if (prepared.audioBuffer || (prepared.wavBlob && prepared.wavBlob.size > 44)) {
      return { mode: 'audio', prepared, text: cleaned };
    }
  }

  if (voiceEngine === 'gemini') {
    return { mode: 'error', text: cleaned };
  }

  return { mode: 'browser', text: cleaned };
}

async function speakChunksWithLookaheadPipeline(
  chunks: string[],
  voiceEngine: VoiceEngineType,
  signal: AbortSignal,
  awaitModelDownload?: boolean,
  styleMode: 'chat' | 'call' = 'chat'
): Promise<void> {
  if (chunks.length === 0 || signal.aborted) return;

  if (voiceEngine === 'browser') {
    for (const chunk of chunks) {
      if (signal.aborted) return;
      await speakSingleSentenceWithBrowser(chunk, signal);
    }
    return;
  }

  const LOOKAHEAD = 3;
  const timeline = new GaplessAudioTimeline(signal);
  const preparedPromises = new Map<
    number,
    Promise<{
      mode: 'audio' | 'browser' | 'skip' | 'error';
      prepared?: PreparedAudioChunk;
      text: string;
    }>
  >();

  const ensureScheduled = (index: number) => {
    if (index >= chunks.length || preparedPromises.has(index) || signal.aborted) return;
    preparedPromises.set(
      index,
      prepareSingleChunkForEngine(
        chunks[index],
        voiceEngine,
        signal,
        index === 0 ? awaitModelDownload : false,
        index === 0,
        styleMode
      )
    );
  };

  for (let k = 0; k < Math.min(LOOKAHEAD, chunks.length); k += 1) {
    ensureScheduled(k);
  }

  try {
    for (let i = 0; i < chunks.length; i += 1) {
      if (signal.aborted) return;

      // Schedule lookahead chunks (i + 1 .. i + LOOKAHEAD) BEFORE awaiting current chunk
      for (let ahead = 1; ahead <= LOOKAHEAD; ahead += 1) {
        ensureScheduled(i + ahead);
      }

      const currentTask = preparedPromises.get(i);
      preparedPromises.delete(i);
      if (!currentTask) continue;

      const item = await currentTask;
      if (signal.aborted) return;

      if (item.mode === 'skip') {
        continue;
      }

      if (item.mode === 'error') {
        await timeline.waitUntilDrained();
        throw new Error('JARVIS Gemini voice is temporarily unreachable. Check network or Gemini API key.');
      }

      if (item.mode === 'audio' && item.prepared) {
        const scheduledOnTimeline = await timeline.schedulePreparedChunk(
          item.prepared,
          item.text
        );
        if (signal.aborted) return;
        if (scheduledOnTimeline) {
          // Keep memory bounded while maintaining generous pre-scheduled audio ahead
          if (timeline.bufferedAheadSeconds() > 10) {
            await timeline.waitUntilDrained();
          }
          continue;
        }
        await timeline.waitUntilDrained();
        const played = await playPreparedAudioChunk(item.prepared, signal);
        if (played || signal.aborted) continue;
        if (voiceEngine === 'gemini') {
          throw new Error('Unable to play JARVIS Gemini voice audio in this browser view.');
        }
      } else {
        await timeline.waitUntilDrained();
      }

      if (voiceEngine === 'gemini') {
        throw new Error('JARVIS Gemini voice is temporarily unreachable. Check network or Gemini API key.');
      }

      // Seamless per-chunk fallback to Browser speechSynthesis (non-Gemini modes only)
      await speakSingleSentenceWithBrowser(item.text, signal);
    }

    await timeline.waitUntilDrained();
  } finally {
    timeline.dispose();
  }
}

export interface StreamingSpeechSession {
  /** Feed the latest accumulated streaming text from `onDelta` to start speaking completed sentences immediately. */
  pushStreamingText: (accumulatedText: string) => void;
  /** Call when `streamChat` finishes to enqueue the final sentence(s) and await completion of all speech. */
  finalizeAndAwait: (finalFullText: string) => Promise<void>;
  /** Abort speech immediately. */
  cancel: () => void;
}

/**
 * Creates a live streaming speech session that starts speaking the first completed
 * sentence/clause as soon as it arrives during LLM streaming, while pipelining and
 * pre-decoding subsequent sentences 3 chunks ahead for smooth, uninterrupted long-reply reading.
 */
export function createStreamingSpeechSession(
  voiceEngine: VoiceEngineType = 'gemini',
  callbacks?: {
    onStartSpeaking?: () => void;
    onStopSpeaking?: () => void;
    onError?: (message: string) => void;
    styleMode?: 'chat' | 'call';
  }
): StreamingSpeechSession {
  stopSpokenReply();
  getOrCreateTtsAudioContext();

  const styleMode = callbacks?.styleMode ?? 'chat';
  const controller = new AbortController();
  activeTtsAbort = controller;
  const { signal } = controller;

  const LOOKAHEAD = 3;
  const queuedChunks: string[] = [];
  const preparedPromises = new Map<
    number,
    Promise<{
      mode: 'audio' | 'browser' | 'skip' | 'error';
      prepared?: PreparedAudioChunk;
      text: string;
    }>
  >();

  let playIndex = 0;
  let isFinalized = false;
  let hasNotifiedStart = false;
  let reportedError = false;
  let wakeConsumer: (() => void) | null = null;

  const scheduleLookaheadFrom = (baseIdx: number) => {
    if (signal.aborted) return;
    const limit = Math.min(queuedChunks.length, baseIdx + LOOKAHEAD + 1);
    for (let idx = baseIdx; idx < limit; idx += 1) {
      if (!preparedPromises.has(idx)) {
        preparedPromises.set(
          idx,
          prepareSingleChunkForEngine(queuedChunks[idx], voiceEngine, signal, false, idx === 0, styleMode)
        );
      }
    }
  };

  const enqueueChunks = (newChunksList: string[]) => {
    if (signal.aborted) return;
    let added = false;
    for (let i = queuedChunks.length; i < newChunksList.length; i += 1) {
      const candidate = newChunksList[i]?.trim();
      if (candidate) {
        queuedChunks.push(candidate);
        added = true;
      }
    }
    if (added) {
      scheduleLookaheadFrom(playIndex);
      if (wakeConsumer) {
        const wake = wakeConsumer;
        wakeConsumer = null;
        wake();
      }
    }
  };

  const timeline = new GaplessAudioTimeline(signal);

  const consumerPromise = (async () => {
    try {
      while (!signal.aborted) {
        if (playIndex < queuedChunks.length) {
          scheduleLookaheadFrom(playIndex);
          const currentIdx = playIndex;
          playIndex += 1;

          let task = preparedPromises.get(currentIdx);
          if (!task) {
            task = prepareSingleChunkForEngine(
              queuedChunks[currentIdx],
              voiceEngine,
              signal,
              false,
              currentIdx === 0,
              styleMode
            );
          }
          preparedPromises.delete(currentIdx);

          const item = await task;
          if (signal.aborted) break;

          // Keep lookahead warm while current sentence plays
          scheduleLookaheadFrom(playIndex);

          if (item.mode === 'skip') {
            continue;
          }

          if (item.mode === 'error') {
            await timeline.waitUntilDrained();
            if (!reportedError) {
              reportedError = true;
              const errMsg = 'JARVIS Gemini voice is temporarily unreachable. Check network or API key.';
              recordDiagnosticEvent({
                category: 'audio_mic_error',
                source: 'createStreamingSpeechSession',
                message: errMsg,
              });
              callbacks?.onError?.(errMsg);
            }
            break;
          }

          if (!hasNotifiedStart) {
            hasNotifiedStart = true;
            callbacks?.onStartSpeaking?.();
          }

          if (item.mode === 'audio' && item.prepared) {
            const scheduledOnTimeline = await timeline.schedulePreparedChunk(
              item.prepared,
              item.text
            );
            if (signal.aborted) break;
            if (scheduledOnTimeline) {
              if (timeline.bufferedAheadSeconds() > 10) {
                await timeline.waitUntilDrained();
              }
              continue;
            }
            await timeline.waitUntilDrained();
            const played = await playPreparedAudioChunk(item.prepared, signal);
            if (played || signal.aborted) continue;
            if (voiceEngine === 'gemini') {
              if (!reportedError) {
                reportedError = true;
                callbacks?.onError?.('Unable to play JARVIS Gemini voice audio.');
              }
              break;
            }
          } else {
            await timeline.waitUntilDrained();
          }

          if (voiceEngine === 'gemini') {
            if (!reportedError) {
              reportedError = true;
              callbacks?.onError?.('JARVIS Gemini voice is temporarily unreachable.');
            }
            break;
          }

          await speakSingleSentenceWithBrowser(item.text, signal);
          continue;
        }

        if (isFinalized) {
          break;
        }

        await new Promise<void>((resolve) => {
          wakeConsumer = resolve;
        });
      }

      if (!signal.aborted) {
        await timeline.waitUntilDrained();
      }
    } finally {
      timeline.dispose();
      if (activeStreamingSessionAbort === cancelSession) {
        activeStreamingSessionAbort = null;
      }
      releaseReplyDucking();
      if (hasNotifiedStart) {
        callbacks?.onStopSpeaking?.();
      }
    }
  })();

  const cancelSession = () => {
    isFinalized = true;
    timeline.cancel();
    if (!controller.signal.aborted) {
      controller.abort();
    }
    if (wakeConsumer) {
      const wake = wakeConsumer;
      wakeConsumer = null;
      wake();
    }
  };

  const appendTailChunks = (tailChunks: string[]) => {
    if (signal.aborted || tailChunks.length === 0) return;
    let added = false;
    for (const raw of tailChunks) {
      const candidate = raw.trim();
      if (candidate) {
        queuedChunks.push(candidate);
        added = true;
      }
    }
    if (added) {
      scheduleLookaheadFrom(playIndex);
      if (wakeConsumer) {
        const wake = wakeConsumer;
        wakeConsumer = null;
        wake();
      }
    }
  };

  activeStreamingSessionAbort = cancelSession;

  return {
    pushStreamingText: (accumulatedText: string) => {
      if (signal.aborted || isFinalized) return;
      const completed = extractCompletedStreamingSpeechChunks(accumulatedText);
      if (completed.length === 0) return;

      if (queuedChunks.length === 0) {
        enqueueChunks(completed);
        return;
      }

      const completedJoined = cleanTextForSpeech(completed.join(' '));
      const queuedJoined = cleanTextForSpeech(queuedChunks.join(' '));
      if (
        completedJoined.length > queuedJoined.length + 1 &&
        completedJoined.toLowerCase().startsWith(queuedJoined.toLowerCase())
      ) {
        const remainingDelta = completedJoined.slice(queuedJoined.length).trim();
        if (remainingDelta) {
          appendTailChunks(splitSpeechIntoProgressiveChunks(remainingDelta));
        }
      } else if (completed.length > queuedChunks.length) {
        enqueueChunks(completed);
      }
    },
    finalizeAndAwait: async (finalFullText: string) => {
      if (signal.aborted) return;
      const allChunks = splitSpeechIntoProgressiveChunks(finalFullText);
      const cleanedFull = cleanTextForSpeech(finalFullText);
      const queuedJoined = cleanTextForSpeech(queuedChunks.join(' '));

      if (queuedChunks.length === 0) {
        if (allChunks.length > 0) {
          enqueueChunks(allChunks);
        } else if (cleanedFull) {
          appendTailChunks([cleanedFull]);
        }
      } else if (
        cleanedFull.length > queuedJoined.length + 1 &&
        cleanedFull.toLowerCase().startsWith(queuedJoined.toLowerCase())
      ) {
        const remainingTail = cleanedFull.slice(queuedJoined.length).trim();
        if (remainingTail) {
          appendTailChunks(splitSpeechIntoProgressiveChunks(remainingTail));
        }
      } else if (allChunks.length > queuedChunks.length) {
        enqueueChunks(allChunks);
      }

      isFinalized = true;
      if (wakeConsumer) {
        const wake = wakeConsumer;
        wakeConsumer = null;
        wake();
      }
      await consumerPromise;
    },
    cancel: () => {
      stopSpokenReply();
    },
  };
}

export async function speakReply(
  text: string,
  voiceEngine: VoiceEngineType = 'gemini',
  options?: {
    awaitModelDownload?: boolean;
    styleMode?: 'chat' | 'call';
    onError?: (message: string) => void;
  }
): Promise<void> {
  stopSpokenReply();
  getOrCreateTtsAudioContext();

  const cleanedText = cleanTextForSpeech(text);
  if (!cleanedText) return;

  const chunks = splitSpeechIntoProgressiveChunks(cleanedText);
  if (chunks.length === 0) return;

  const controller = new AbortController();
  activeTtsAbort = controller;

  try {
    await speakChunksWithLookaheadPipeline(
      chunks,
      voiceEngine,
      controller.signal,
      options?.awaitModelDownload,
      options?.styleMode ?? 'chat'
    );
  } catch (err) {
    if (controller.signal.aborted) return;
    if (voiceEngine === 'gemini') {
      const msg =
        err instanceof Error
          ? err.message
          : 'JARVIS Gemini voice is temporarily unreachable. Check network or Gemini API key.';
      recordDiagnosticEvent({
        category: 'audio_mic_error',
        source: 'speakReply',
        message: msg,
      });
      options?.onError?.(msg);
      return;
    }
    await speakWithBrowserSynthesis(cleanedText, controller.signal);
  } finally {
    if (activeTtsAbort === controller) {
      releaseReplyDucking();
    }
  }
}

export type WebSearchExecutionResult = DirectWebSearchResult;

/**
 * Executes a real-time grounded Google Web Search via server /api/web-search
 * (with automatic direct Gemini API fallback when a custom key is saved).
 * Always returns explicit `{ ok: false, error }` on failure — never fabricates results.
 */
export async function executeWebSearch(query: string): Promise<WebSearchExecutionResult> {
  const cleanQuery = query.trim().slice(0, 400);
  if (!cleanQuery) {
    return {
      ok: false,
      query: cleanQuery,
      answer: '',
      sources: [],
      grounded: false,
      error: 'Missing search query.',
    };
  }

  const customKey = getCustomApiKey();
  const localTime = buildRichLocalTimeContext();
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), 18000);

  let serverErrMsg = 'Web search service unreachable.';

  try {
    const res = await fetch(resolveApiUrl('/api/web-search'), {
      method: 'POST',
      headers: getApiRequestHeaders({ 'Content-Type': 'application/json' }),
      signal: controller.signal,
      body: JSON.stringify({ query: cleanQuery, localTime }),
    });
    window.clearTimeout(timer);

    const contentType = (res.headers.get('content-type') || '').toLowerCase();
    if (contentType.includes('application/json')) {
      const json = (await res.json()) as Partial<WebSearchExecutionResult>;
      if (res.ok && json.ok && typeof json.answer === 'string' && json.answer.trim()) {
        return {
          ok: true,
          query: cleanQuery,
          answer: json.answer.trim(),
          sources: Array.isArray(json.sources) ? json.sources : [],
          webSearchQueries: Array.isArray(json.webSearchQueries) ? json.webSearchQueries : [],
          grounded: Boolean(
            json.grounded ||
              (Array.isArray(json.sources) && json.sources.length > 0) ||
              (Array.isArray(json.webSearchQueries) && json.webSearchQueries.length > 0)
          ),
          model: json.model,
        };
      }
      console.error(`[executeWebSearch] Server /api/web-search failed (${res.status}):`, json);
      serverErrMsg =
        typeof json.error === 'string' && json.error.trim()
          ? json.error.trim()
          : `Web search failed (${res.status}).`;
    } else {
      serverErrMsg = `Web search endpoint unavailable (${res.status}).`;
    }
  } catch (err) {
    window.clearTimeout(timer);
    const raw = err instanceof Error ? err.message : String(err);
    serverErrMsg =
      raw.includes('AbortError') || raw.includes('aborted')
        ? 'Web search timed out.'
        : 'Network error while reaching web search service.';
  }

  if (customKey) {
    try {
      const direct = await runDirectWebSearch(customKey, cleanQuery, localTime);
      if (direct.ok) return direct;
      return {
        ...direct,
        error: direct.error || serverErrMsg,
      };
    } catch (err) {
      return {
        ok: false,
        query: cleanQuery,
        answer: '',
        sources: [],
        grounded: false,
        error: err instanceof Error ? err.message : serverErrMsg,
      };
    }
  }

  recordDiagnosticEvent({
    category: 'api_error',
    source: 'executeWebSearch',
    message: serverErrMsg,
    details: { query: cleanQuery },
  });

  return {
    ok: false,
    query: cleanQuery,
    answer: '',
    sources: [],
    grounded: false,
    error: serverErrMsg,
  };
}



