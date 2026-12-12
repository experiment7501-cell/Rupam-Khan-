import { GoogleGenAI, ThinkingLevel } from '@google/genai';
import {
  buildFallbackPlainAnswer,
  fetchLiveWebSearchSnippets,
  formatSnippetsForSynthesis,
} from '../src/lib/webSearchFallback';

export const config = {
  runtime: 'edge',
};

const SEARCH_MODEL_CHAIN = [
  'gemini-3.8-flash',
  'gemini-4-hydrogen',
  'gemini-3.5-flash-lite',
  'gemini-3.1-flash-lite',
] as const;

const NATIVE_CAPACITOR_ORIGINS = new Set([
  'https://localhost',
  'http://localhost',
  'capacitor://localhost',
  'ionic://localhost',
  'null',
]);

function getCorsHeaders(request: Request): Record<string, string> {
  const origin = request.headers.get('origin');
  const host = request.headers.get('host');
  let allowOrigin = '*';
  if (origin) {
    if (NATIVE_CAPACITOR_ORIGINS.has(origin)) {
      allowOrigin = origin;
    } else {
      try {
        const parsed = new URL(origin);
        if (host && parsed.host === host) allowOrigin = origin;
        else if (parsed.hostname.endsWith('.vercel.app') || parsed.hostname.endsWith('.run.app')) {
          allowOrigin = origin;
        }
      } catch {
        allowOrigin = '*';
      }
    }
  }
  return {
    'Access-Control-Allow-Origin': allowOrigin,
    'Access-Control-Allow-Methods': 'POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, x-gemini-api-key',
    Vary: 'Origin',
  };
}

export default async function handler(request: Request): Promise<Response> {
  const corsHeaders = getCorsHeaders(request);

  if (request.method === 'OPTIONS') {
    return new Response(null, { status: 204, headers: corsHeaders });
  }

  if (request.method !== 'POST') {
    return new Response(JSON.stringify({ ok: false, error: 'Method not allowed' }), {
      status: 405,
      headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
    });
  }

  const headerKey = (request.headers.get('x-gemini-api-key') || '').trim();
  const envKey = (process.env.GEMINI_API_KEY || '').trim();
  const keysToTry: string[] = [];
  if (headerKey) keysToTry.push(headerKey);
  if (envKey && envKey !== headerKey) keysToTry.push(envKey);

  if (keysToTry.length === 0) {
    return new Response(
      JSON.stringify({
        ok: false,
        error: 'No Gemini API key configured for web search.',
      }),
      {
        status: 401,
        headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
      }
    );
  }

  let body: { query?: unknown; localTime?: unknown } = {};
  try {
    body = (await request.json()) as { query?: unknown; localTime?: unknown };
  } catch {
    return new Response(JSON.stringify({ ok: false, error: 'Invalid JSON request body.' }), {
      status: 400,
      headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
    });
  }

  const query = typeof body.query === 'string' ? body.query.trim().slice(0, 400) : '';
  const localTime = typeof body.localTime === 'string' ? body.localTime.trim() : new Date().toLocaleString();

  if (!query) {
    return new Response(JSON.stringify({ ok: false, error: 'Missing search query.' }), {
      status: 400,
      headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
    });
  }

  let lastErrorMessage = 'Web search failed across available models.';

  for (const apiKey of keysToTry) {
    const ai = new GoogleGenAI({
      apiKey,
      apiVersion: 'v1beta',
      httpOptions: {
        headers: { 'User-Agent': 'aistudio-build' },
      },
    });

    for (const model of SEARCH_MODEL_CHAIN) {
      const attemptAbort = new AbortController();
      const timeout = setTimeout(() => attemptAbort.abort(), 14000);
      try {
        const cfg: Record<string, unknown> = {
          tools: [{ googleSearch: {} }],
          abortSignal: attemptAbort.signal,
          systemInstruction: [
            `Current local time: ${localTime}.`,
            'You are a factual real-time Google Web Search engine helper for JARVIS.',
            'ALWAYS use Google Search to verify live information for the query.',
            'Return a crisp, accurate, high-signal summary (max 6 short sentences or bullet points) with concrete facts, dates, figures, and live details.',
            'NEVER fabricate facts. If Google Search returns no relevant live result, state that clearly.',
          ].join('\n'),
        };
        if (model === 'gemini-3.1-flash-lite' || model === 'gemini-3.5-flash-lite') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
        } else if (model === 'gemini-4-hydrogen' || model === 'gemini-3.8-flash') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
        }

        const response = await ai.models.generateContent({
          model,
          contents: query,
          config: cfg,
        });

        clearTimeout(timeout);

        const answer = (response.text || '').trim();
        const sources: Array<{ uri: string; title: string }> = [];
        const seen = new Set<string>();
        const groundingMeta = response.candidates?.[0]?.groundingMetadata as
          | { groundingChunks?: Array<{ web?: { uri?: string; title?: string } }>; webSearchQueries?: string[] }
          | undefined;
        const chunks = groundingMeta?.groundingChunks;
        if (Array.isArray(chunks)) {
          for (const c of chunks) {
            const web = c.web;
            if (web?.uri && !seen.has(web.uri)) {
              seen.add(web.uri);
              sources.push({ uri: web.uri, title: web.title || web.uri });
            }
          }
        }
        const webSearchQueries = Array.isArray(groundingMeta?.webSearchQueries)
          ? Array.from(
              new Set(
                groundingMeta.webSearchQueries
                  .map((q) => (typeof q === 'string' ? q.trim() : ''))
                  .filter(Boolean)
              )
            )
          : [];

        if (answer) {
          return new Response(
            JSON.stringify({
              ok: true,
              query,
              answer,
              sources: sources.slice(0, 8),
              webSearchQueries,
              grounded: sources.length > 0 || webSearchQueries.length > 0,
              model,
            }),
            {
              status: 200,
              headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
            }
          );
        }
        lastErrorMessage = 'Web search returned an empty response.';
      } catch (err) {
        clearTimeout(timeout);
        const msg = err instanceof Error ? err.message : String(err);
        console.error(`[api/web-search] Model ${model} failed:`, msg);
        lastErrorMessage =
          msg.includes('AbortError') || msg.includes('aborted')
            ? 'Web search timed out.'
            : msg.includes('429') || msg.includes('RESOURCE_EXHAUSTED')
              ? 'Web search quota temporarily reached.'
              : msg.slice(0, 220);
      }
    }
  }

  // Tier 2 Fallback: Real live web search (Bing Web RSS + Google News RSS + Open-Meteo + Wikipedia)
  // synthesized strictly from fetched snippets using regular Gemini generateContent.
  try {
    const liveSnippets = await fetchLiveWebSearchSnippets(query);
    if (liveSnippets.length > 0) {
      const sources = liveSnippets.slice(0, 8).map((s) => ({
        uri: s.uri,
        title: s.title,
      }));
      const formattedSnippets = formatSnippetsForSynthesis(liveSnippets);
      const synthModels = ['gemini-4-hydrogen', 'gemini-3.1-flash-lite'] as const;

      for (const apiKey of keysToTry) {
        const ai = new GoogleGenAI({
          apiKey,
          apiVersion: 'v1beta',
          httpOptions: { headers: { 'User-Agent': 'aistudio-build' } },
        });
        for (const model of synthModels) {
          const synthAbort = new AbortController();
          const synthTimer = setTimeout(() => synthAbort.abort(), 9000);
          try {
            const synthRes = await ai.models.generateContent({
              model,
              contents: `User search query: "${query}"\nCurrent local time: ${localTime}\n\nLive Web Search Results:\n${formattedSnippets}`,
              config: {
                abortSignal: synthAbort.signal,
                thinkingConfig: {
                  thinkingLevel:
                    model === 'gemini-4-hydrogen' ? ThinkingLevel.LOW : ThinkingLevel.MINIMAL,
                },
                systemInstruction: [
                  'You are a factual web search summarizer for JARVIS.',
                  'Answer the user query concisely (max 5 short sentences) using ONLY the Live Web Search Results provided above.',
                  'Include concrete dates, figures, scores, or facts from the snippets. NEVER invent facts not present in the results.',
                ].join('\n'),
              },
            });
            clearTimeout(synthTimer);
            const synthesized = (synthRes.text || '').trim();
            if (synthesized) {
              return new Response(
                JSON.stringify({
                  ok: true,
                  query,
                  answer: synthesized,
                  sources,
                  grounded: true,
                  model: `${model}+live_web`,
                }),
                {
                  status: 200,
                  headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
                }
              );
            }
          } catch {
            clearTimeout(synthTimer);
          }
        }
      }

      return new Response(
        JSON.stringify({
          ok: true,
          query,
          answer: buildFallbackPlainAnswer(liveSnippets),
          sources,
          grounded: true,
          model: 'live_web_direct',
        }),
        {
          status: 200,
          headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
        }
      );
    }
  } catch {
    // Fall through to honest failure response below
  }

  return new Response(
    JSON.stringify({
      ok: false,
      query,
      error: lastErrorMessage,
      sources: [],
    }),
    {
      status: 502,
      headers: { 'Content-Type': 'application/json; charset=utf-8', ...corsHeaders },
    }
  );
}
