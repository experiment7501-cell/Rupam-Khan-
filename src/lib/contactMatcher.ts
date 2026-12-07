// Multilingual Indic + English Phonetic & Fuzzy Contact Matcher + Spoken Alias Learner
// Enables spelling-tolerant voice/text lookup across Phonebook, Local Vault, Google Contacts & WhatsApp
// (e.g., "Prabhat" -> "Provat", "Shubham" -> "Shuvam", "Bikash" -> "Vikas", "Abhishek" -> "Avisek").

export type ContactMatchKind = 'alias' | 'exact' | 'prefix' | 'phonetic' | 'fuzzy' | 'phone';

export interface MatchableContact {
  resourceName: string;
  displayName: string;
  givenName?: string;
  familyName?: string;
  nickname?: string;
  phones: Array<{ value: string; type?: string }>;
  emails?: Array<{ value: string; type?: string }>;
  organization?: string;
}

export interface ContactMatchMetadata {
  matchScore: number;
  matchKind: ContactMatchKind;
  matchedAlias?: string;
}

export type RankedContact<T extends MatchableContact> = T & ContactMatchMetadata;

export interface ContactSpokenAlias {
  aliasKey: string;
  spokenLabel: string;
  targetDisplayName: string;
  phoneDigits?: string;
  resourceName?: string;
  updatedAt: number;
  hits: number;
}

const STORAGE_ALIASES_KEY = 'jarvis_contact_aliases_v1';
const MAX_STORED_ALIASES = 120;

const HONORIFIC_NOISE_TOKENS = new Set([
  'da',
  'di',
  'dada',
  'didi',
  'bhai',
  'bhaiya',
  'vai',
  'ji',
  'sir',
  'madam',
  'mam',
  'maam',
  'bro',
  'boss',
  'uncle',
  'aunty',
  'aunt',
  'mr',
  'mrs',
  'ms',
  'dr',
  'office',
  'work',
  'home',
  'mobile',
  'personal',
  'new',
  'old',
  'alt',
  'jio',
  'airtel',
  'vi',
  'bsnl',
]);

export function normalizePhoneDigitsLast10(raw: string): string {
  const digits = String(raw || '').replace(/[^\d]/g, '');
  return digits.length > 10 ? digits.slice(-10) : digits;
}

export function normalizeContactText(raw: string): string {
  return String(raw || '')
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

export function tokenizeContactName(raw: string): string[] {
  const norm = normalizeContactText(raw);
  if (!norm) return [];
  return norm.split(' ').filter(Boolean);
}

function stripNoiseTokens(tokens: string[]): string[] {
  const core = tokens.filter((t) => !HONORIFIC_NOISE_TOKENS.has(t));
  return core.length > 0 ? core : tokens;
}

/**
 * Generates dual Indic + English phonetic keys for a single alphabetic token:
 * - softKey: merges aspirated/labial/sibilant consonant pairs (bh/v/w/b, ph/f, sh/s, th/t, dh/d, kh/k, gh/g, z/j)
 *   and collapses vowel clusters (a/o/u -> a, e/i/y -> i) so "Prabhat" and "Provat" both produce "prabat".
 * - consonantKey: keeps leading vowel anchor (normalized to 'a') + remaining consonant skeleton ("prbt").
 */
export function buildIndicPhoneticKeys(rawToken: string): {
  softKey: string;
  consonantKey: string;
} {
  let s = normalizeContactText(rawToken).replace(/[^a-z]/g, '');
  if (!s) return { softKey: '', consonantKey: '' };

  // Protect 'ch' / 'chh' before normalizing standalone 'c'
  s = s.replace(/chh?/g, 'X');
  // Sanskrit/Indic & English multi-character clusters
  s = s.replace(/ksh/g, 'ks').replace(/x/g, 'ks');
  s = s.replace(/sh/g, 's');
  s = s.replace(/ph/g, 'f');
  s = s.replace(/bh/g, 'b');
  s = s.replace(/kh/g, 'k');
  s = s.replace(/gh/g, 'g');
  s = s.replace(/jh/g, 'j');
  s = s.replace(/th/g, 't');
  s = s.replace(/dh/g, 'd');
  s = s.replace(/rh/g, 'r');
  s = s.replace(/ck/g, 'k').replace(/q/g, 'k');
  // Soft vs hard 'c'
  s = s.replace(/c(?=[eiy])/g, 's').replace(/c/g, 'k');
  // Restore 'ch' -> 'c'
  s = s.replace(/X/g, 'c');

  // Regional Bengali/Hindi/Assamese/English consonant equivalences
  s = s.replace(/[vw]/g, 'b');
  s = s.replace(/z/g, 'j');

  // Drop silent 'h' after consonants or at end of word (e.g., "Amitabh" -> "amitab", "Rohan" -> "roan")
  s = s.replace(/([a-z])h/g, '$1');

  // Collapse repeated letters ("Siddharth" -> "sidart", "Aakash" -> "akas")
  s = s.replace(/(.)\1+/g, '$1');

  // Soft-vowel phonetic key: group back/open vowels (a/o/u -> a) and front vowels (e/i/y -> i)
  const softKey = s
    .replace(/[aou]+/g, 'a')
    .replace(/[eiy]+/g, 'i')
    .replace(/(.)\1+/g, '$1');

  // Consonant skeleton: preserve leading vowel as 'a', strip internal vowels
  let consonantKey = '';
  for (let i = 0; i < softKey.length; i++) {
    const ch = softKey[i];
    const isVowel = ch === 'a' || ch === 'i';
    if (i === 0 && isVowel) {
      consonantKey += 'a';
    } else if (!isVowel) {
      consonantKey += ch;
    }
  }
  consonantKey = consonantKey.replace(/(.)\1+/g, '$1');

  return { softKey, consonantKey };
}

/**
 * Optimal String Alignment (Damerau-Levenshtein) distance handling substitutions,
 * insertions, deletions, and adjacent character transpositions ("Rhaul" <-> "Rahul").
 */
export function damerauLevenshtein(a: string, b: string): number {
  if (a === b) return 0;
  const la = a.length;
  const lb = b.length;
  if (la === 0) return lb;
  if (lb === 0) return la;

  const dp: number[][] = Array.from({ length: la + 1 }, () => new Array<number>(lb + 1).fill(0));
  for (let i = 0; i <= la; i++) dp[i][0] = i;
  for (let j = 0; j <= lb; j++) dp[0][j] = j;

  for (let i = 1; i <= la; i++) {
    for (let j = 1; j <= lb; j++) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1;
      let val = Math.min(
        dp[i - 1][j] + 1,
        dp[i][j - 1] + 1,
        dp[i - 1][j - 1] + cost
      );
      if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) {
        val = Math.min(val, dp[i - 2][j - 2] + 1);
      }
      dp[i][j] = val;
    }
  }
  return dp[la][lb];
}

function normalizedSimilarity(a: string, b: string): number {
  if (!a || !b) return 0;
  if (a === b) return 1;
  const maxLen = Math.max(a.length, b.length);
  const dist = damerauLevenshtein(a, b);
  return Math.max(0, 1 - dist / maxLen);
}

/**
 * Scores similarity (0..100) between a single query token and a single contact name token.
 */
function scoreTokenPair(
  qTok: string,
  cTok: string
): { score: number; kind: ContactMatchKind } {
  if (!qTok || !cTok) return { score: 0, kind: 'fuzzy' };
  if (qTok === cTok) return { score: 96, kind: 'exact' };

  if (qTok.length >= 2 && cTok.startsWith(qTok)) {
    const ratio = qTok.length / cTok.length;
    return { score: Math.round(82 + ratio * 11), kind: 'prefix' };
  }
  if (cTok.length >= 3 && qTok.startsWith(cTok)) {
    const ratio = cTok.length / qTok.length;
    if (ratio >= 0.6) {
      return { score: Math.round(74 + ratio * 12), kind: 'prefix' };
    }
  }

  const qPh = buildIndicPhoneticKeys(qTok);
  const cPh = buildIndicPhoneticKeys(cTok);
  const rawSim = normalizedSimilarity(qTok, cTok);
  const softSim = normalizedSimilarity(qPh.softKey, cPh.softKey);
  const consSim = normalizedSimilarity(qPh.consonantKey, cPh.consonantKey);

  // 1. Exact soft-vowel phonetic match (e.g., "Prabhat" <-> "Provat" -> both "prabat")
  if (qPh.softKey.length >= 3 && qPh.softKey === cPh.softKey) {
    return {
      score: Math.min(93, Math.round(87 + rawSim * 6)),
      kind: 'phonetic',
    };
  }

  // 2. Exact consonant skeleton match with length >= 3 (e.g., "Deepak" <-> "Dipak", "Subhadip" <-> "Suvodip")
  if (
    qPh.consonantKey.length >= 3 &&
    qPh.consonantKey === cPh.consonantKey &&
    softSim >= 0.6
  ) {
    return {
      score: Math.min(90, Math.round(81 + softSim * 8)),
      kind: 'phonetic',
    };
  }

  // 3. Short 2-consonant names (e.g., "Rohan" <-> "Ruhan", "Riya" <-> "Ria", "Neha" <-> "Niha")
  // Require strong softKey similarity + matching leading character to avoid false matches like "Rohan" vs "Rina"
  if (
    qPh.consonantKey.length === 2 &&
    qPh.consonantKey === cPh.consonantKey &&
    qPh.softKey[0] === cPh.softKey[0] &&
    softSim >= 0.72
  ) {
    return {
      score: Math.min(86, Math.round(74 + softSim * 12)),
      kind: 'phonetic',
    };
  }

  // 4. Strong phonetic + soft-key prefix match (e.g., "Prabhat" vs "Provatda" or "Abhi" vs "Avi")
  if (
    qPh.softKey.length >= 3 &&
    cPh.softKey.length >= 3 &&
    (cPh.softKey.startsWith(qPh.softKey) || qPh.softKey.startsWith(cPh.softKey))
  ) {
    const ratio =
      Math.min(qPh.softKey.length, cPh.softKey.length) /
      Math.max(qPh.softKey.length, cPh.softKey.length);
    if (ratio >= 0.65) {
      return {
        score: Math.round(72 + ratio * 12),
        kind: 'phonetic',
      };
    }
  }

  // 5. Close phonetic edit distance (handles 1-letter drops/swaps in phonetic space, e.g. "Provatt", "Prahbat")
  const softDist = damerauLevenshtein(qPh.softKey, cPh.softKey);
  const consDist = damerauLevenshtein(qPh.consonantKey, cPh.consonantKey);
  if (
    qPh.softKey.length >= 4 &&
    cPh.softKey.length >= 4 &&
    softDist <= 1 &&
    consDist <= 1 &&
    qPh.softKey[0] === cPh.softKey[0]
  ) {
    return {
      score: Math.min(84, Math.round(74 + Math.max(softSim, consSim) * 10)),
      kind: 'phonetic',
    };
  }

  // 6. General Damerau-Levenshtein fuzzy typo tolerance
  const rawDist = damerauLevenshtein(qTok, cTok);
  const maxAllowedDist = qTok.length >= 7 ? 2 : qTok.length >= 4 ? 1 : 0;
  if (maxAllowedDist > 0 && rawDist <= maxAllowedDist && rawSim >= 0.66) {
    return {
      score: Math.round(64 + rawSim * 18),
      kind: 'fuzzy',
    };
  }

  // 7. Combined phonetic/character blend for longer names with 2 small phonetic drifts
  if (
    qTok.length >= 5 &&
    cTok.length >= 5 &&
    qPh.softKey[0] === cPh.softKey[0] &&
    softSim >= 0.72 &&
    consSim >= 0.7
  ) {
    return {
      score: Math.round(62 + ((softSim + consSim) / 2) * 18),
      kind: 'fuzzy',
    };
  }

  // 8. Substring fallback
  if (qTok.length >= 3 && cTok.includes(qTok)) {
    return { score: 64, kind: 'fuzzy' };
  }

  return { score: 0, kind: 'fuzzy' };
}

// ============================================================================
// Persistent Spoken Alias Learner (On-Device localStorage, bounded LRU)
// ============================================================================

export function getStoredContactAliases(): ContactSpokenAlias[] {
  if (typeof window === 'undefined') return [];
  try {
    const raw = localStorage.getItem(STORAGE_ALIASES_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as unknown;
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (item): item is ContactSpokenAlias =>
        Boolean(item) &&
        typeof item === 'object' &&
        typeof (item as ContactSpokenAlias).aliasKey === 'string' &&
        typeof (item as ContactSpokenAlias).targetDisplayName === 'string'
    );
  } catch {
    return [];
  }
}

function persistContactAliases(aliases: ContactSpokenAlias[]): void {
  if (typeof window === 'undefined') return;
  try {
    const bounded = [...aliases]
      .sort((a, b) => b.updatedAt - a.updatedAt)
      .slice(0, MAX_STORED_ALIASES);
    localStorage.setItem(STORAGE_ALIASES_KEY, JSON.stringify(bounded));
  } catch {
    // Ignore storage quota errors
  }
}

const BLOCKED_GENERIC_ALIAS_WORDS = new Set([
  'call',
  'dial',
  'phone',
  'karo',
  'lagao',
  'koro',
  'friend',
  'dost',
  'bhai',
  'bhaiya',
  'bro',
  'yaar',
  'someone',
  'anyone',
  'number',
  'contact',
  'him',
  'her',
  'them',
  'jarvis',
]);

export function findLearnedContactAlias(rawSpokenQuery: string): ContactSpokenAlias | null {
  const key = normalizeContactText(rawSpokenQuery);
  if (!key || key.length < 3 || /^\d+$/.test(key)) return null;
  if (BLOCKED_GENERIC_ALIAS_WORDS.has(key)) return null;
  const all = getStoredContactAliases();
  return all.find((a) => a.aliasKey === key) || null;
}

export function learnContactAlias(
  rawSpokenQuery: string,
  contact: MatchableContact
): ContactSpokenAlias | null {
  const spokenLabel = String(rawSpokenQuery || '').trim();
  const aliasKey = normalizeContactText(spokenLabel);
  const targetNorm = normalizeContactText(contact.displayName);

  // Skip pure numbers, short strings, generic call words, or multi-word command sentences
  const aliasTokens = aliasKey.split(' ').filter(Boolean);
  if (aliasKey.length < 3 || /^\d+$/.test(aliasKey)) return null;
  if (aliasTokens.length > 3 || aliasTokens.some((t) => BLOCKED_GENERIC_ALIAS_WORDS.has(t))) {
    return null;
  }
  if (!targetNorm || aliasKey === targetNorm) return null;

  const primaryDigits = contact.phones[0]?.value
    ? normalizePhoneDigitsLast10(contact.phones[0].value)
    : undefined;

  const existing = getStoredContactAliases();
  const prev = existing.find((a) => a.aliasKey === aliasKey);
  const nextEntry: ContactSpokenAlias = {
    aliasKey,
    spokenLabel,
    targetDisplayName: contact.displayName,
    phoneDigits: primaryDigits || prev?.phoneDigits,
    resourceName: contact.resourceName || prev?.resourceName,
    updatedAt: Date.now(),
    hits: (prev?.hits || 0) + 1,
  };

  const updated = [nextEntry, ...existing.filter((a) => a.aliasKey !== aliasKey)];
  persistContactAliases(updated);
  return nextEntry;
}

export function removeContactAlias(aliasKey: string): ContactSpokenAlias[] {
  const normKey = normalizeContactText(aliasKey);
  const next = getStoredContactAliases().filter((a) => a.aliasKey !== normKey);
  persistContactAliases(next);
  return next;
}

export function doesAliasMatchContact(
  alias: ContactSpokenAlias,
  contact: MatchableContact
): boolean {
  if (alias.resourceName && contact.resourceName && alias.resourceName === contact.resourceName) {
    return true;
  }
  if (alias.phoneDigits && alias.phoneDigits.length >= 7) {
    const hasPhone = contact.phones.some(
      (p) => normalizePhoneDigitsLast10(p.value) === alias.phoneDigits
    );
    if (hasPhone) return true;
  }
  return (
    normalizeContactText(alias.targetDisplayName) === normalizeContactText(contact.displayName)
  );
}

export function getAliasesForContact(
  contact: MatchableContact,
  allAliases?: ContactSpokenAlias[]
): ContactSpokenAlias[] {
  const list = allAliases ?? getStoredContactAliases();
  return list.filter((alias) => doesAliasMatchContact(alias, contact));
}

// ============================================================================
// Contact Scoring & Ranking Engine
// ============================================================================

export function scoreContactMatch(
  contact: MatchableContact,
  rawQuery: string,
  preloadedAlias?: ContactSpokenAlias | null
): ContactMatchMetadata {
  const queryNorm = normalizeContactText(rawQuery);
  const digitsNeedle = String(rawQuery || '').replace(/[^\d]/g, '');
  if (!queryNorm && digitsNeedle.length < 3) {
    return { matchScore: 0, matchKind: 'fuzzy' };
  }

  // Tier 0: Exact learned spoken alias match
  const alias = preloadedAlias !== undefined ? preloadedAlias : findLearnedContactAlias(rawQuery);
  if (alias && doesAliasMatchContact(alias, contact)) {
    return {
      matchScore: 100,
      matchKind: 'alias',
      matchedAlias: alias.spokenLabel,
    };
  }

  // Tier 0.5: User-configured Nickname match (exact, prefix, phonetic, or fuzzy)
  let bestNicknameMeta: ContactMatchMetadata | null = null;
  if (contact.nickname && queryNorm) {
    const rawNicknames = contact.nickname
      .split(/[,/|;]+/)
      .map((n) => n.trim())
      .filter(Boolean);
    const qTokensForNick = tokenizeContactName(rawQuery);
    const qCoreForNick = stripNoiseTokens(qTokensForNick);
    const queryCoreNorm = qCoreForNick.join(' ');

    for (const nickLabel of rawNicknames) {
      const nickNorm = normalizeContactText(nickLabel);
      if (!nickNorm) continue;
      const nickTokens = tokenizeContactName(nickLabel);
      const nickCoreNorm = stripNoiseTokens(nickTokens).join(' ');

      if (
        nickNorm === queryNorm ||
        (nickCoreNorm.length >= 2 && nickCoreNorm === queryCoreNorm)
      ) {
        return {
          matchScore: 100,
          matchKind: 'alias',
          matchedAlias: nickLabel,
        };
      }

      if (queryNorm.length >= 2 && nickNorm.startsWith(queryNorm)) {
        const candidateScore = 94;
        if (!bestNicknameMeta || candidateScore > bestNicknameMeta.matchScore) {
          bestNicknameMeta = {
            matchScore: candidateScore,
            matchKind: 'alias',
            matchedAlias: nickLabel,
          };
        }
      }

      // Phonetic & fuzzy token comparison against nickname tokens (e.g. spoken "Chhotu" vs saved nickname "Chotu")
      const singleQueryTok = qCoreForNick[0] || qTokensForNick[0] || '';
      if (singleQueryTok) {
        for (const nTok of nickTokens) {
          const pairRes = scoreTokenPair(singleQueryTok, nTok);
          if (pairRes.score >= 72) {
            const boostedScore = Math.min(96, pairRes.score + 4);
            if (!bestNicknameMeta || boostedScore > bestNicknameMeta.matchScore) {
              bestNicknameMeta = {
                matchScore: boostedScore,
                matchKind: 'alias',
                matchedAlias: nickLabel,
              };
            }
          }
        }
      }
    }
  }

  // Phone digits match
  if (digitsNeedle.length >= 3) {
    const phoneMatch = contact.phones.some((p) => {
      const d = p.value.replace(/[^\d]/g, '');
      return d.includes(digitsNeedle) || (digitsNeedle.length >= 10 && d.endsWith(digitsNeedle.slice(-10)));
    });
    if (phoneMatch) {
      return { matchScore: 95, matchKind: 'phone' };
    }
  }

  const nameNorm = normalizeContactText(contact.displayName);
  if (queryNorm && nameNorm) {
    if (nameNorm === queryNorm) {
      return { matchScore: 98, matchKind: 'exact' };
    }
    if (queryNorm.length >= 2 && nameNorm.startsWith(queryNorm)) {
      return { matchScore: 91, matchKind: 'prefix' };
    }
  }

  if (bestNicknameMeta && bestNicknameMeta.matchScore >= 90) {
    return bestNicknameMeta;
  }

  const qTokens = tokenizeContactName(rawQuery);
  const cTokensRaw = tokenizeContactName(contact.displayName);
  const cTokensCore = stripNoiseTokens(cTokensRaw);

  let bestScore = 0;
  let bestKind: ContactMatchKind = 'fuzzy';

  if (qTokens.length === 1) {
    const qTok = qTokens[0];
    // Compare against every token in displayName (favoring core/first tokens slightly over honorifics)
    for (let i = 0; i < cTokensRaw.length; i++) {
      const res = scoreTokenPair(qTok, cTokensRaw[i]);
      const positionBonus = i === 0 ? 2 : 0;
      const candidateScore = res.score > 0 ? Math.min(97, res.score + positionBonus) : 0;
      if (candidateScore > bestScore) {
        bestScore = candidateScore;
        bestKind = res.kind;
      }
    }
    // Also test collapsed full core name in case saved name had spaces removed/added ("Pro Vat" vs "Prabhat")
    if (cTokensCore.length > 1) {
      const joinedCore = cTokensCore.join('');
      const joinedRes = scoreTokenPair(qTok, joinedCore);
      if (joinedRes.score > bestScore) {
        bestScore = joinedRes.score;
        bestKind = joinedRes.kind;
      }
    }
  } else if (qTokens.length > 1) {
    // Multi-word query (e.g., "Prabhat Da" or "Prabhat Kumar"): every query token should match some contact token
    const qCore = stripNoiseTokens(qTokens);
    const activeQ = qCore.length > 0 ? qCore : qTokens;
    let sum = 0;
    let matchedCount = 0;
    let weakestKind: ContactMatchKind = 'exact';
    const kindRank: Record<ContactMatchKind, number> = {
      alias: 5,
      exact: 4,
      phone: 4,
      prefix: 3,
      phonetic: 2,
      fuzzy: 1,
    };

    for (const qt of activeQ) {
      let tokenBest = 0;
      let tokenKind: ContactMatchKind = 'fuzzy';
      for (const ct of cTokensRaw) {
        const res = scoreTokenPair(qt, ct);
        if (res.score > tokenBest) {
          tokenBest = res.score;
          tokenKind = res.kind;
        }
      }
      if (tokenBest >= 62) {
        matchedCount += 1;
        sum += tokenBest;
        if (kindRank[tokenKind] < kindRank[weakestKind]) {
          weakestKind = tokenKind;
        }
      }
    }

    if (matchedCount > 0) {
      const coverage = matchedCount / activeQ.length;
      const avg = sum / matchedCount;
      bestScore = Math.round(avg * (0.45 + 0.55 * coverage));
      bestKind = weakestKind;
    }

    // Also try joined form in case query had extra space ("Pro vat" vs "Provat")
    const joinedQ = activeQ.join('');
    for (const ct of cTokensCore) {
      const res = scoreTokenPair(joinedQ, ct);
      if (res.score > bestScore) {
        bestScore = res.score;
        bestKind = res.kind;
      }
    }
  }

  // Secondary check: email or organization substring match
  if (bestScore < 60 && queryNorm.length >= 3) {
    const emailMatch = (contact.emails || []).some((e) =>
      e.value.toLowerCase().includes(queryNorm)
    );
    const orgMatch = Boolean(
      contact.organization && normalizeContactText(contact.organization).includes(queryNorm)
    );
    if (emailMatch || orgMatch) {
      bestScore = 62;
      bestKind = 'fuzzy';
    }
  }

  if (bestNicknameMeta && bestNicknameMeta.matchScore > bestScore) {
    return bestNicknameMeta;
  }

  return { matchScore: bestScore, matchKind: bestKind };
}

export function rankContactsForQuery<T extends MatchableContact>(
  contacts: T[],
  rawQuery: string,
  minScore = 62
): Array<RankedContact<T>> {
  const trimmed = rawQuery.trim();
  if (!trimmed) {
    return contacts.map((c) => ({ ...c, matchScore: 100, matchKind: 'exact' as const }));
  }

  const learnedAlias = findLearnedContactAlias(trimmed);
  const scored: Array<RankedContact<T>> = [];

  for (const contact of contacts) {
    const meta = scoreContactMatch(contact, trimmed, learnedAlias);
    if (meta.matchScore >= minScore) {
      scored.push({
        ...contact,
        matchScore: meta.matchScore,
        matchKind: meta.matchKind,
        ...(meta.matchedAlias ? { matchedAlias: meta.matchedAlias } : {}),
      });
    }
  }

  scored.sort((a, b) => {
    if (b.matchScore !== a.matchScore) return b.matchScore - a.matchScore;
    // Prefer contacts that actually have a phone number on ties
    const aHasPhone = a.phones.length > 0 ? 1 : 0;
    const bHasPhone = b.phones.length > 0 ? 1 : 0;
    if (bHasPhone !== aHasPhone) return bHasPhone - aHasPhone;
    return a.displayName.localeCompare(b.displayName);
  });

  return scored;
}

export interface ContactResolutionDecision<T extends MatchableContact> {
  mode: 'auto_proceed' | 'disambiguate' | 'none';
  bestMatch: RankedContact<T> | null;
  candidates: Array<RankedContact<T>>;
}

/**
 * Decides whether a ranked contact list has one clear winner (auto-proceed immediately)
 * or multiple close candidates (ask the user which one to call/message).
 */
export function evaluateContactResolution<T extends MatchableContact>(
  ranked: Array<RankedContact<T>>,
  options?: { requirePhone?: boolean }
): ContactResolutionDecision<T> {
  const pool = options?.requirePhone
    ? ranked.filter((c) => c.phones.length > 0)
    : ranked;

  if (pool.length === 0) {
    return { mode: 'none', bestMatch: null, candidates: [] };
  }

  const top = pool[0];
  if (pool.length === 1) {
    if (top.matchScore >= 72) {
      return { mode: 'auto_proceed', bestMatch: top, candidates: pool };
    }
    return { mode: 'disambiguate', bestMatch: top, candidates: pool };
  }

  const second = pool[1];

  // Exact learned alias always wins immediately
  if (top.matchKind === 'alias' && second.matchKind !== 'alias') {
    return { mode: 'auto_proceed', bestMatch: top, candidates: pool.slice(0, 5) };
  }

  // Exact full-name match beats non-exact fuzzy/phonetic neighbors
  if (top.matchKind === 'exact' && second.matchKind !== 'exact' && top.matchScore >= 95) {
    return { mode: 'auto_proceed', bestMatch: top, candidates: pool.slice(0, 5) };
  }

  // High-confidence single leader clearly ahead of runner-up
  if (top.matchScore >= 78 && top.matchScore - second.matchScore >= 12) {
    return { mode: 'auto_proceed', bestMatch: top, candidates: pool.slice(0, 5) };
  }

  // Otherwise multiple close matches exist — return close contenders for user choice
  const closeCandidates = pool
    .filter((c) => c.matchScore >= Math.max(66, top.matchScore - 14))
    .slice(0, 5);
  return {
    mode: 'disambiguate',
    bestMatch: top,
    candidates: closeCandidates.length > 0 ? closeCandidates : pool.slice(0, 5),
  };
}

/**
 * Generates ordered phonetic & transliteration spelling candidates for a spoken Telegram recipient name
 * (e.g., "Prabhat" -> ["Prabhat", "Provat", "Pravat"], "Rupam" -> ["Rupam", "Roopam"],
 * "Bikash" -> ["Bikash", "Vikash", "Vikas"], "Suman" -> ["Suman", "Sumon"])
 * so Telegram chat-list matching and fallback Search work even when spoken spelling differs from saved Telegram name.
 */
export function buildTelegramCandidateNames(rawRecipient: string): string[] {
  const clean = String(rawRecipient || '').trim();
  if (!clean) return [];
  if (clean.startsWith('@') || (!/[a-zA-Z]/.test(clean) && clean.replace(/[^\d]/g, '').length >= 7)) {
    return [clean.replace(/^@+/, '')];
  }

  const seen = new Set<string>();
  const candidates: string[] = [];
  const pushCandidate = (val: string) => {
    const trimmed = val.replace(/\s+/g, ' ').trim();
    if (!trimmed) return;
    const key = trimmed.toLowerCase();
    if (seen.has(key)) return;
    seen.add(key);
    candidates.push(trimmed);
  };

  pushCandidate(clean);

  // Check if user has a learned spoken alias for this name
  const learned = findLearnedContactAlias(clean);
  if (learned?.targetDisplayName) {
    pushCandidate(learned.targetDisplayName);
  }

  const tokens = tokenizeContactName(clean);
  const coreTokens = stripNoiseTokens(tokens);
  if (coreTokens.length > 0 && coreTokens.join(' ').toLowerCase() !== clean.toLowerCase()) {
    pushCandidate(coreTokens.join(' '));
  }

  const generateWordVariants = (word: string): string[] => {
    const w = word.toLowerCase();
    if (w.length < 3) return [w];
    const out = new Set<string>([w]);

    // Indic / Bengali / Hindi common phonetic transliteration swaps
    if (w.includes('bh')) {
      out.add(w.replace(/bh/g, 'v'));
      out.add(w.replace(/bh/g, 'b'));
      out.add(w.replace(/abhat/g, 'ovat').replace(/abha/g, 'ova'));
    }
    if (w.includes('v')) {
      out.add(w.replace(/v/g, 'bh'));
      out.add(w.replace(/v/g, 'b'));
      out.add(w.replace(/ovat/g, 'abhat'));
    }
    if (w.startsWith('b') && !w.startsWith('bh')) {
      out.add('v' + w.slice(1));
    }
    if (w.startsWith('v')) {
      out.add('b' + w.slice(1));
    }
    if (w.includes('sh')) {
      out.add(w.replace(/sh/g, 's'));
    } else if (w.includes('s')) {
      out.add(w.replace(/s/g, 'sh'));
    }
    if (w.includes('oo')) {
      out.add(w.replace(/oo/g, 'u'));
    } else if (w.includes('u')) {
      out.add(w.replace(/u/, 'oo'));
    }
    if (w.includes('ee')) {
      out.add(w.replace(/ee/g, 'i'));
    } else if (w.includes('i')) {
      out.add(w.replace(/i/, 'ee'));
    }
    if (w.includes('a')) {
      out.add(w.replace(/a([^a]+)$/, 'o$1'));
      out.add(w.replace(/pra/, 'pro'));
      out.add(w.replace(/subh/, 'shuv').replace(/shubh/, 'shuv'));
    }
    if (w.includes('o')) {
      out.add(w.replace(/o/g, 'a'));
    }
    return Array.from(out).slice(0, 5);
  };

  if (coreTokens.length >= 1) {
    const firstWordVariants = generateWordVariants(coreTokens[0]);
    const rest = coreTokens.slice(1).join(' ');
    for (const v of firstWordVariants) {
      pushCandidate(rest ? `${v} ${rest}` : v);
      if (rest) {
        pushCandidate(v);
      }
    }
  }

  return candidates.slice(0, 6);
}

