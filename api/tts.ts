import { GoogleGenAI } from '@google/genai';
import {
  buildJarvisTtsStylePrompt,
  normalizeAssistantLanguage,
} from '../src/lib/assistantPersonality';

const NATIVE_CAPACITOR_ORIGINS = new Set([
  'https://localhost',
  'http://localhost',
  'capacitor://localhost',
  'ionic://localhost',
  'http://localhost:3000',
  'http://127.0.0.1:3000',
]);

const ttsCache = new Map<string, { audio: string; mimeType: string }>();
const TTS_CACHE_MAX = 25;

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

function ensureWavAudioPayload(
  base64Data: string,
  rawMimeType?: string
): { audio: string; mimeType: string } {
  const buf = Buffer.from(base64Data, 'base64');
  if (
    buf.length >= 44 &&
    buf.toString('ascii', 0, 4) === 'RIFF' &&
    buf.toString('ascii', 8, 12) === 'WAVE'
  ) {
    return { audio: base64Data, mimeType: 'audio/wav' };
  }

  const rateMatch = (rawMimeType || '').match(/rate=(\d+)/i);
  const sampleRate = rateMatch ? Number(rateMatch[1]) || 24000 : 24000;
  const numChannels = 1;
  const bitsPerSample = 16;
  const byteRate = (sampleRate * numChannels * bitsPerSample) / 8;
  const blockAlign = (numChannels * bitsPerSample) / 8;
  const dataSize = buf.length;

  const header = Buffer.alloc(44);
  header.write('RIFF', 0, 'ascii');
  header.writeUInt32LE(36 + dataSize, 4);
  header.write('WAVE', 8, 'ascii');
  header.write('fmt ', 12, 'ascii');
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20);
  header.writeUInt16LE(numChannels, 22);
  header.writeUInt32LE(sampleRate, 24);
  header.writeUInt32LE(byteRate, 28);
  header.writeUInt16LE(blockAlign, 32);
  header.writeUInt16LE(bitsPerSample, 34);
  header.write('data', 36, 'ascii');
  header.writeUInt32LE(dataSize, 40);

  const wavBuffer = Buffer.concat([header, buf]);
  return { audio: wavBuffer.toString('base64'), mimeType: 'audio/wav' };
}

export async function POST(request: Request): Promise<Response> {
  const corsHeaders = buildCorsHeaders(request);

  const headerKey = (request.headers.get('x-gemini-api-key') || '').trim();
  const apiKey = headerKey || (process.env.GEMINI_API_KEY || '').trim();

  if (!apiKey) {
    return new Response(
      JSON.stringify({
        error:
          'No Gemini API key configured. Add your key in Settings or set GEMINI_API_KEY in Vercel Environment Variables.',
      }),
      {
        status: 401,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          ...corsHeaders,
        },
      }
    );
  }

  let body: { text?: unknown; voiceName?: unknown; language?: unknown };
  try {
    body = (await request.json()) as { text?: unknown; voiceName?: unknown; language?: unknown };
  } catch {
    return new Response(JSON.stringify({ error: 'Invalid JSON request body.' }), {
      status: 400,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  const text = typeof body.text === 'string' ? body.text : '';
  const voiceName =
    typeof body.voiceName === 'string' && body.voiceName.trim() ? body.voiceName.trim() : 'Puck';
  const normalizedLang = normalizeAssistantLanguage(body.language) ?? 'hinglish';
  const ttsStylePrompt = buildJarvisTtsStylePrompt(normalizedLang);

  if (!text.trim()) {
    return new Response(JSON.stringify({ error: 'Text is required for speech synthesis.' }), {
      status: 400,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  const cleaned = text
    .replace(/```[\s\S]*?```/g, ' code snippet ')
    .replace(/https?:\/\/\S+/g, ' link ')
    .replace(/[#*_`>[\]()]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 600);

  if (!cleaned) {
    return new Response(JSON.stringify({ audio: null }), {
      status: 200,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  const cacheKey = `${voiceName}:${normalizedLang}:${cleaned}`;
  const cached = ttsCache.get(cacheKey);
  if (cached) {
    return new Response(JSON.stringify(cached), {
      status: 200,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  }

  try {
    const envKey = (process.env.GEMINI_API_KEY || '').trim();
    const keysToTry: string[] = [];
    if (headerKey) keysToTry.push(headerKey);
    if (envKey && envKey !== headerKey) keysToTry.push(envKey);
    if (keysToTry.length === 0) keysToTry.push(apiKey);

    const ttsModels = [
      'gemini-3.8-flash-lite-tts',
      'gemini-3.8-flash-tts',
    ] as const;

    const synthesizeWithModel = async (
      client: GoogleGenAI,
      model: string,
      withStyle: boolean,
      withTemperature: boolean
    ) =>
      client.models.generateContent({
        model,
        contents: [
          {
            role: 'user',
            parts: [
              withStyle
                ? ({
                    text: cleaned,
                    speechMetadata: {
                      style: ttsStylePrompt,
                    },
                  } as any)
                : { text: cleaned },
            ],
          },
        ],
        config: {
          ...(withTemperature ? { temperature: 0.35 } : {}),
          responseModalities: ['AUDIO'],
          speechConfig: {
            voiceConfig: {
              prebuiltVoiceConfig: { voiceName },
            },
          },
        },
      });

    let response: Awaited<ReturnType<typeof synthesizeWithModel>> | null = null;
    let lastErr: unknown = null;

    outerLoop: for (const candidateKey of keysToTry) {
      const ai = new GoogleGenAI({
        apiKey: candidateKey,
        apiVersion: 'v1beta',
        httpOptions: {
          headers: {
            'User-Agent': 'aistudio-build',
          },
        },
      });

      for (const model of ttsModels) {
        const supportsStyle = model.startsWith('gemini-3.8-');
        for (let retry = 0; retry < (supportsStyle ? 2 : 1); retry += 1) {
          try {
            try {
              response = await synthesizeWithModel(ai, model, supportsStyle, true);
            } catch (styleErr) {
              const msg = styleErr instanceof Error ? styleErr.message : String(styleErr);
              if (msg.includes('400') || msg.includes('INVALID_ARGUMENT')) {
                response = await synthesizeWithModel(ai, model, false, false);
              } else {
                throw styleErr;
              }
            }
            break outerLoop;
          } catch (err) {
            lastErr = err;
            const msg = err instanceof Error ? err.message : String(err);
            const isTransient = msg.includes('503') || msg.includes('UNAVAILABLE');
            if (supportsStyle && retry === 0 && isTransient) {
              await new Promise((r) => setTimeout(r, 280));
              continue;
            }
            if (
              msg.includes('429') ||
              msg.includes('RESOURCE_EXHAUSTED') ||
              isTransient ||
              msg.includes('404') ||
              msg.includes('NOT_FOUND') ||
              msg.includes('ACCESS_TOKEN_SCOPE_INSUFFICIENT')
            ) {
              break;
            }
            continue outerLoop;
          }
        }
      }
    }

    if (!response) {
      throw lastErr || new Error('Unable to synthesize speech right now.');
    }

    const responseParts = response.candidates?.[0]?.content?.parts ?? [];
    const audioPart = responseParts.find((p) => Boolean(p?.inlineData?.data))?.inlineData;
    const rawBase64 = audioPart?.data ?? null;
    const rawMimeType = audioPart?.mimeType || 'audio/wav';

    if (!rawBase64) {
      return new Response(JSON.stringify({ audio: null, mimeType: 'audio/wav' }), {
        status: 200,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          ...corsHeaders,
        },
      });
    }

    const normalized = ensureWavAudioPayload(rawBase64, rawMimeType);

    if (ttsCache.size >= TTS_CACHE_MAX) {
      const firstKey = ttsCache.keys().next().value;
      if (firstKey) ttsCache.delete(firstKey);
    }
    ttsCache.set(cacheKey, normalized);

    return new Response(JSON.stringify(normalized), {
      status: 200,
      headers: {
        'Content-Type': 'application/json; charset=utf-8',
        ...corsHeaders,
      },
    });
  } catch (err) {
    const raw = err instanceof Error ? err.message : String(err);
    const status =
      raw.includes('429') || raw.includes('RESOURCE_EXHAUSTED')
        ? 429
        : raw.includes('403') || raw.includes('API_KEY_INVALID')
          ? 403
          : 500;
    return new Response(
      JSON.stringify({
        error:
          status === 403
            ? 'Invalid Gemini API key.'
            : status === 429
              ? 'Rate limit reached. Please wait a moment and try again.'
              : 'Unable to synthesize speech right now.',
      }),
      {
        status,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          ...corsHeaders,
        },
      }
    );
  }
}
