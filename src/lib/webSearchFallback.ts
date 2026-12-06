/**
 * Resilient Multi-Source Live Web Search Fetcher (Node.js & Edge Runtime Compatible)
 *
 * Used automatically by `/api/web-search` whenever Gemini's native `{ googleSearch: {} }`
 * grounding hits free-tier quota limits or model restrictions, ensuring Web Search stays
 * genuinely live, factual, and source-backed whenever the user's Web Search toggle is ON.
 */

export interface LiveWebSnippet {
  title: string;
  uri: string;
  snippet: string;
  publishedAt?: string;
  provider: 'bing_web' | 'google_news' | 'wikipedia' | 'open_meteo';
}

function decodeXmlEntities(raw: string): string {
  return raw
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&#x27;/gi, "'")
    .replace(/&#(\d+);/g, (_m, code) => {
      const n = Number(code);
      return Number.isFinite(n) && n > 0 && n < 0x10ffff ? String.fromCodePoint(n) : '';
    })
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function extractTag(block: string, tag: string): string {
  const re = new RegExp(`<${tag}(?:\\s[^>]*)?>([\\s\\S]*?)<\\/${tag}>`, 'i');
  const m = block.match(re);
  return m?.[1] ? decodeXmlEntities(m[1]) : '';
}

function parseRssItems(
  xml: string,
  provider: 'bing_web' | 'google_news',
  maxItems = 5
): LiveWebSnippet[] {
  const items: LiveWebSnippet[] = [];
  const itemMatches = xml.match(/<item\b[\s\S]*?<\/item>/gi) || [];
  for (const rawItem of itemMatches) {
    if (items.length >= maxItems) break;
    const title = extractTag(rawItem, 'title');
    const link = extractTag(rawItem, 'link');
    const desc = extractTag(rawItem, 'description');
    const pubDate = extractTag(rawItem, 'pubDate');
    if (!title || !link || !/^https?:\/\//i.test(link)) continue;
    items.push({
      title: title.slice(0, 180),
      uri: link.trim(),
      snippet: (desc || title).slice(0, 320),
      ...(pubDate ? { publishedAt: pubDate.slice(0, 48) } : {}),
      provider,
    });
  }
  return items;
}

async function fetchWithTimeout(
  url: string,
  headers: Record<string, string>,
  timeoutMs = 5500
): Promise<Response | null> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method: 'GET',
      headers,
      signal: controller.signal,
    });
    return res.ok ? res : null;
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

async function fetchBingWebRss(query: string): Promise<LiveWebSnippet[]> {
  const url = `https://www.bing.com/search?q=${encodeURIComponent(query)}&format=rss`;
  const res = await fetchWithTimeout(url, {
    'User-Agent':
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36',
    Accept: 'application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8',
  });
  if (!res) return [];
  const xml = await res.text();
  return parseRssItems(xml, 'bing_web', 5);
}

async function fetchGoogleNewsRss(query: string): Promise<LiveWebSnippet[]> {
  const url = `https://news.google.com/rss/search?q=${encodeURIComponent(query)}&hl=en-IN&gl=IN&ceid=IN:en`;
  const res = await fetchWithTimeout(url, {
    'User-Agent':
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36',
    Accept: 'application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8',
  });
  if (!res) return [];
  const xml = await res.text();
  return parseRssItems(xml, 'google_news', 5);
}

async function fetchWikipediaSnippets(query: string): Promise<LiveWebSnippet[]> {
  const url = `https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(
    query
  )}&format=json&srlimit=3`;
  const res = await fetchWithTimeout(url, {
    'User-Agent': 'JarvisPersonalAssistant/1.0 (https://jarvis.local)',
    Accept: 'application/json',
  });
  if (!res) return [];
  try {
    const data = (await res.json()) as {
      query?: { search?: Array<{ title?: string; snippet?: string; pageid?: number }> };
    };
    const rows = data.query?.search || [];
    return rows
      .filter((r) => r.title && r.snippet)
      .slice(0, 3)
      .map((r) => ({
        title: String(r.title),
        uri: `https://en.wikipedia.org/wiki/${encodeURIComponent(String(r.title).replace(/\s+/g, '_'))}`,
        snippet: decodeXmlEntities(String(r.snippet)).slice(0, 320),
        provider: 'wikipedia' as const,
      }));
  } catch {
    return [];
  }
}

const WEATHER_CODE_LABELS: Record<number, string> = {
  0: 'Clear sky',
  1: 'Mainly clear',
  2: 'Partly cloudy',
  3: 'Overcast',
  45: 'Fog',
  48: 'Depositing rime fog',
  51: 'Light drizzle',
  53: 'Moderate drizzle',
  55: 'Dense drizzle',
  61: 'Slight rain',
  63: 'Moderate rain',
  65: 'Heavy rain',
  71: 'Slight snow',
  80: 'Rain showers',
  81: 'Moderate rain showers',
  82: 'Heavy rain showers',
  95: 'Thunderstorm',
};

function extractWeatherCity(query: string): string | null {
  if (!/\b(weather|temperature|temp|mausam|forecast|rain|barish|abohawa)\b/i.test(query)) {
    return null;
  }
  const m = query.match(
    /\b(?:in|at|of|for|mein|me)\s+([A-Za-z][A-Za-z\s'-]{1,36}?)(?:\s+(?:today|now|tomorrow|aaj|kal|weather|mausam|temperature)\b|[?!.,]|$)/i
  );
  if (m?.[1]) return m[1].trim();
  const lead = query.match(
    /^([A-Za-z][A-Za-z\s'-]{1,30}?)\s+(?:ka\s+|er\s+)?(?:weather|mausam|temperature|forecast)\b/i
  );
  if (lead?.[1] && !/^(today|current|live|aaj|what|whats|tell|check|get|show)$/i.test(lead[1].trim())) {
    return lead[1].trim();
  }
  return null;
}

async function fetchLiveWeatherSnippet(query: string): Promise<LiveWebSnippet | null> {
  const city = extractWeatherCity(query);
  if (!city) return null;

  const geoRes = await fetchWithTimeout(
    `https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(city)}&count=1&language=en&format=json`,
    { 'User-Agent': 'JarvisPersonalAssistant/1.0', Accept: 'application/json' },
    4000
  );
  if (!geoRes) return null;
  try {
    const geo = (await geoRes.json()) as {
      results?: Array<{
        name: string;
        country?: string;
        admin1?: string;
        latitude: number;
        longitude: number;
      }>;
    };
    const place = geo.results?.[0];
    if (!place) return null;

    const wxRes = await fetchWithTimeout(
      `https://api.open-meteo.com/v1/forecast?latitude=${place.latitude}&longitude=${place.longitude}&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1`,
      { 'User-Agent': 'JarvisPersonalAssistant/1.0', Accept: 'application/json' },
      4000
    );
    if (!wxRes) return null;
    const wx = (await wxRes.json()) as {
      current?: {
        temperature_2m?: number;
        apparent_temperature?: number;
        relative_humidity_2m?: number;
        wind_speed_10m?: number;
        weather_code?: number;
      };
      daily?: {
        temperature_2m_max?: number[];
        temperature_2m_min?: number[];
      };
    };
    const cur = wx.current;
    if (!cur || typeof cur.temperature_2m !== 'number') return null;

    const cond =
      typeof cur.weather_code === 'number'
        ? WEATHER_CODE_LABELS[cur.weather_code] || `Weather code ${cur.weather_code}`
        : 'Current conditions';
    const placeLabel = [place.name, place.admin1, place.country].filter(Boolean).join(', ');
    const high = wx.daily?.temperature_2m_max?.[0];
    const low = wx.daily?.temperature_2m_min?.[0];
    const rangeStr =
      typeof high === 'number' && typeof low === 'number'
        ? ` Today's High: ${high}°C, Low: ${low}°C.`
        : '';

    return {
      title: `Live Weather — ${placeLabel} (Open-Meteo)`,
      uri: `https://open-meteo.com/`,
      snippet: `Current weather in ${placeLabel}: ${cur.temperature_2m}°C (feels like ${cur.apparent_temperature ?? cur.temperature_2m}°C), ${cond}, Humidity: ${cur.relative_humidity_2m ?? 'N/A'}%, Wind: ${cur.wind_speed_10m ?? 'N/A'} km/h.${rangeStr}`,
      provider: 'open_meteo',
    };
  } catch {
    return null;
  }
}

/**
 * Fetches live web search results across Bing Web RSS, Google News RSS,
 * Open-Meteo (for weather queries), and Wikipedia in parallel.
 */
export async function fetchLiveWebSearchSnippets(query: string): Promise<LiveWebSnippet[]> {
  const clean = query.trim().slice(0, 300);
  if (!clean) return [];

  const [weather, bing, news, wiki] = await Promise.all([
    fetchLiveWeatherSnippet(clean),
    fetchBingWebRss(clean),
    fetchGoogleNewsRss(clean),
    fetchWikipediaSnippets(clean),
  ]);

  const combined: LiveWebSnippet[] = [];
  const seen = new Set<string>();

  const pushUnique = (item: LiveWebSnippet | null) => {
    if (!item || !item.uri) return;
    const key = item.uri.toLowerCase();
    if (seen.has(key)) return;
    seen.add(key);
    combined.push(item);
  };

  pushUnique(weather);
  for (const item of bing) pushUnique(item);
  for (const item of news) pushUnique(item);
  for (const item of wiki) pushUnique(item);

  return combined.slice(0, 8);
}

export function formatSnippetsForSynthesis(snippets: LiveWebSnippet[]): string {
  return snippets
    .map((s, idx) => {
      const datePart = s.publishedAt ? ` (${s.publishedAt})` : '';
      return `[${idx + 1}] ${s.title}${datePart}\nURL: ${s.uri}\nSnippet: ${s.snippet}`;
    })
    .join('\n\n');
}

export function buildFallbackPlainAnswer(snippets: LiveWebSnippet[]): string {
  return snippets
    .slice(0, 4)
    .map((s) => `- ${s.title}: ${s.snippet}`)
    .join('\n');
}
