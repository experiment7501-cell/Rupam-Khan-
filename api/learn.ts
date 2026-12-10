import { GoogleGenAI, ThinkingLevel, Type } from '@google/genai';

const NATIVE_CAPACITOR_ORIGINS = new Set([
  'https://localhost',
  'http://localhost',
  'capacitor://localhost',
  'ionic://localhost',
  'http://localhost:3000',
  'http://127.0.0.1:3000',
]);

function isAllowedOrigin(origin: string | null, hostHeader: string | null): boolean {
  if (!origin) return true;
  if (NATIVE_CAPACITOR_ORIGINS.has(origin)) return true;

  try {
    const parsedOrigin = new URL(origin);
    if (hostHeader && parsedOrigin.host === hostHeader) {
      return true;
    }
    if (process.env.APP_URL) {
      const appOrigin = new URL(process.env.APP_URL).origin;
      if (origin === appOrigin) return true;
    }
    if (process.env.ALLOWED_ORIGINS) {
      const extra = process.env.ALLOWED_ORIGINS.split(',').map((s) => s.trim());
      if (extra.includes(origin)) return true;
    }
  } catch {
    return false;
  }

  return false;
}

function buildCorsHeaders(request: Request): Record<string, string> {
  const origin = request.headers.get('origin');
  const host = request.headers.get('x-forwarded-host') || request.headers.get('host');
  const headers: Record<string, string> = {};

  if (origin && isAllowedOrigin(origin, host)) {
    headers['Access-Control-Allow-Origin'] = origin;
    headers['Vary'] = 'Origin';
    headers['Access-Control-Allow-Methods'] = 'POST, OPTIONS';
    headers['Access-Control-Allow-Headers'] = 'Content-Type, Authorization, x-gemini-api-key';
    headers['Access-Control-Max-Age'] = '86400';
  }

  return headers;
}

export async function OPTIONS(request: Request): Promise<Response> {
  const origin = request.headers.get('origin');
  const host = request.headers.get('x-forwarded-host') || request.headers.get('host');
  const allowed = Boolean(origin && isAllowedOrigin(origin, host));
  return new Response(null, {
    status: allowed ? 204 : 403,
    headers: buildCorsHeaders(request),
  });
}

export async function POST(request: Request): Promise<Response> {
  const corsHeaders = buildCorsHeaders(request);
  const jsonHeaders = {
    'Content-Type': 'application/json; charset=utf-8',
    ...corsHeaders,
  };

  const headerKey = (request.headers.get('x-gemini-api-key') || '').trim();
  const apiKey = headerKey || (process.env.GEMINI_API_KEY || '').trim();

  if (!apiKey) {
    return new Response(
      JSON.stringify({
        error:
          'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in Vercel Environment Variables.',
      }),
      { status: 401, headers: jsonHeaders }
    );
  }

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return new Response(JSON.stringify({ error: 'Invalid JSON request body.' }), {
      status: 400,
      headers: jsonHeaders,
    });
  }

  const userText = typeof body.userText === 'string' ? body.userText.trim().slice(0, 1500) : '';
  const aiText = typeof body.aiText === 'string' ? body.aiText.trim().slice(0, 1000) : '';
  const existingMemories = Array.isArray(body.existingMemories)
    ? body.existingMemories
        .filter((m): m is string => typeof m === 'string' && m.trim().length > 0)
        .slice(0, 25)
    : [];

  if (!userText) {
    return new Response(JSON.stringify({ memories: [] }), {
      status: 200,
      headers: jsonHeaders,
    });
  }

  try {
    const ai = new GoogleGenAI({
      apiKey,
      apiVersion: 'v1beta',
      httpOptions: {
        headers: {
          'User-Agent': 'aistudio-build',
        },
      },
    });

    const prompt = [
      'Analyze this interaction between the user and JARVIS (the assistant).',
      'Extract ONLY durable, genuinely useful long-term personal memories: user profile details (especially their name if shared), explicit preferences, recurring habits/routines, personal facts, or behavioral corrections for JARVIS.',
      'Rules:',
      '- If the user introduces their name or asks to be called a specific name, ALWAYS save it with category "user_profile", importance 5, and replacesTopic "user name" (format: "User\'s name is <Name>.").',
      '- Ignore one-off questions, generic chit-chat, greetings, or temporary queries.',
      '- NEVER treat JARVIS\'s own creator attribution ("Rupam Khan created JARVIS") as the user\'s name unless the user explicitly introduced themselves, and NEVER store any memory claiming someone else created or updates JARVIS.',
      '- Do NOT repeat information already stored verbatim in Existing Memories unless the user changed their preference or corrected it (in which case set replacesTopic to a short 2-4 word topic phrase).',
      '- Write each memory concisely in clear English (max 160 chars).',
      '- Return an empty memories array if nothing durable was learned.',
      existingMemories.length > 0 ? `\nExisting Memories:\n${existingMemories.join('\n')}` : '',
      `\nUser message: ${userText}`,
      aiText ? `Assistant reply: ${aiText}` : '',
    ]
      .filter(Boolean)
      .join('\n');

    const learnModels = [
      'gemini-4-hydrogen',
      'gemini-3.1-flash-lite',
    ] as const;

    let response: Awaited<ReturnType<GoogleGenAI['models']['generateContent']>> | null = null;
    let lastLearnErr: unknown = null;

    for (const model of learnModels) {
      try {
        const cfg: Record<string, unknown> = {
          responseMimeType: 'application/json',
          responseSchema: {
            type: Type.OBJECT,
            properties: {
              memories: {
                type: Type.ARRAY,
                items: {
                  type: Type.OBJECT,
                  properties: {
                    category: {
                      type: Type.STRING,
                      description:
                        'One of: user_profile, preferences, habits_routines, facts, corrections',
                    },
                    content: {
                      type: Type.STRING,
                      description: 'Concise factual memory sentence.',
                    },
                    importance: {
                      type: Type.INTEGER,
                      description: 'Importance score from 1 (minor) to 5 (core identity/correction).',
                    },
                    replacesTopic: {
                      type: Type.STRING,
                      description:
                        'Optional short topic phrase if this updates or replaces an older preference.',
                    },
                  },
                  required: ['category', 'content', 'importance'],
                },
              },
            },
            required: ['memories'],
          },
        };
        if (model === 'gemini-3.1-flash-lite') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.MINIMAL };
        } else if (model === 'gemini-4-hydrogen') {
          cfg.thinkingConfig = { thinkingLevel: ThinkingLevel.LOW };
        }

        response = await ai.models.generateContent({
          model,
          contents: prompt,
          config: cfg,
        });
        break;
      } catch (modelErr) {
        lastLearnErr = modelErr;
        const msg = modelErr instanceof Error ? modelErr.message : String(modelErr);
        if (
          msg.includes('400') ||
          msg.includes('INVALID_ARGUMENT') ||
          msg.includes('404') ||
          msg.includes('NOT_FOUND') ||
          msg.includes('429') ||
          msg.includes('RESOURCE_EXHAUSTED') ||
          msg.includes('503') ||
          msg.includes('UNAVAILABLE')
        ) {
          continue;
        }
        throw modelErr;
      }
    }

    if (!response) {
      throw lastLearnErr || new Error('Unable to extract memories right now.');
    }

    const rawText = (response.text || '{"memories":[]}')
      .trim()
      .replace(/^```(?:json)?\s*/i, '')
      .replace(/\s*```$/i, '');
    let parsed: { memories?: unknown[] } = { memories: [] };
    try {
      parsed = JSON.parse(rawText) as { memories?: unknown[] };
    } catch {
      parsed = { memories: [] };
    }
    const memories = Array.isArray(parsed.memories) ? parsed.memories.slice(0, 4) : [];

    return new Response(JSON.stringify({ memories }), {
      status: 200,
      headers: jsonHeaders,
    });
  } catch (err) {
    const raw = err instanceof Error ? err.message : String(err);
    const status =
      raw.includes('API_KEY_INVALID') || raw.includes('403')
        ? 403
        : raw.includes('429') || raw.includes('RESOURCE_EXHAUSTED')
          ? 429
          : 500;
    return new Response(
      JSON.stringify({
        error: 'Unable to extract memories right now.',
        memories: [],
      }),
      { status, headers: jsonHeaders }
    );
  }
}
