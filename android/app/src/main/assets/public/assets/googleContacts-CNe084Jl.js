import "./vendor-firebase-tmRaF8-O.js";
import { i as isNativeApp, ax as requestNativeContactsPermission, ay as listNativePhonebookContacts, az as learnContactAlias, aA as findLearnedContactAlias, aB as searchNativePhonebookContacts, at as rankContactsForQuery, aC as evaluateContactResolution } from "./index-BOxz7WYs.js";
import "./vendor-motion-DP5w9-55.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-icons-BS2iD42h.js";
import "./vendor-markdown-Ck1ooA-F.js";
let inMemoryAccessToken = null;
let tokenExpiresAt = 0;
const listeners = /* @__PURE__ */ new Set();
let currentAuthState = {
  user: null,
  hasAccessToken: false,
  ready: false
};
function notifyListeners() {
  const snapshot = { ...currentAuthState };
  listeners.forEach((cb) => cb(snapshot));
}
function getGoogleAccessToken() {
  if (!inMemoryAccessToken) return null;
  if (Date.now() >= tokenExpiresAt) {
    inMemoryAccessToken = null;
    tokenExpiresAt = 0;
    currentAuthState = {
      ...currentAuthState,
      hasAccessToken: false
    };
    notifyListeners();
    return null;
  }
  return inMemoryAccessToken;
}
function clearGoogleAccessToken() {
  inMemoryAccessToken = null;
  tokenExpiresAt = 0;
  currentAuthState = {
    ...currentAuthState,
    hasAccessToken: false
  };
  notifyListeners();
}
const PEOPLE_API_BASE = "https://people.googleapis.com/v1";
const STORAGE_LOCAL_CONTACTS_KEY = "jarvis_local_contacts_v1";
const STORAGE_CONTACTS_SYNCED_FLAG_KEY = "jarvis_contacts_synced_v1";
const GOOGLE_CACHE_TTL_MS = 3 * 60 * 1e3;
let googleContactsCache = null;
function isContactsSynced() {
  if (typeof window === "undefined") return false;
  try {
    return localStorage.getItem(STORAGE_CONTACTS_SYNCED_FLAG_KEY) === "true";
  } catch {
    return false;
  }
}
function setContactsSyncedFlag(synced) {
  if (typeof window === "undefined") return;
  try {
    if (synced) {
      localStorage.setItem(STORAGE_CONTACTS_SYNCED_FLAG_KEY, "true");
    } else {
      localStorage.removeItem(STORAGE_CONTACTS_SYNCED_FLAG_KEY);
    }
  } catch {
  }
}
class ContactsAuthError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "ContactsAuthError";
    this.code = code;
  }
}
function normalizePerson(raw, source = "contacts") {
  var _a, _b, _c, _d, _e, _f, _g, _h, _i, _j, _k, _l, _m, _n;
  const primaryName = (_a = raw.names) == null ? void 0 : _a[0];
  const givenName = ((primaryName == null ? void 0 : primaryName.givenName) || "").trim();
  const familyName = ((primaryName == null ? void 0 : primaryName.familyName) || "").trim();
  const phones = (raw.phoneNumbers || []).filter((p) => {
    var _a2;
    return Boolean((_a2 = p.value) == null ? void 0 : _a2.trim());
  }).map((p) => ({
    value: (p.value || "").trim(),
    type: p.formattedType || p.type || void 0
  }));
  const emails = (raw.emailAddresses || []).filter((e) => {
    var _a2;
    return Boolean((_a2 = e.value) == null ? void 0 : _a2.trim());
  }).map((e) => ({
    value: (e.value || "").trim(),
    type: e.formattedType || e.type || void 0
  }));
  const displayName = ((primaryName == null ? void 0 : primaryName.displayName) || "").trim() || [givenName, familyName].filter(Boolean).join(" ") || ((_b = phones[0]) == null ? void 0 : _b.value) || ((_c = emails[0]) == null ? void 0 : _c.value) || "Unnamed Contact";
  const org = (_d = raw.organizations) == null ? void 0 : _d[0];
  const addr = (_g = (_f = (_e = raw.addresses) == null ? void 0 : _e[0]) == null ? void 0 : _f.formattedValue) == null ? void 0 : _g.trim();
  const bday = (_h = raw.birthdays) == null ? void 0 : _h[0];
  let birthday;
  if (bday == null ? void 0 : bday.text) {
    birthday = bday.text;
  } else if (((_i = bday == null ? void 0 : bday.date) == null ? void 0 : _i.month) && ((_j = bday == null ? void 0 : bday.date) == null ? void 0 : _j.day)) {
    const m = String(bday.date.month).padStart(2, "0");
    const d = String(bday.date.day).padStart(2, "0");
    birthday = bday.date.year ? `${bday.date.year}-${m}-${d}` : `${m}-${d}`;
  }
  const photo = ((_k = raw.photos) == null ? void 0 : _k.find((p) => p.url && !p.default)) || ((_l = raw.photos) == null ? void 0 : _l[0]);
  return {
    resourceName: raw.resourceName || "",
    etag: raw.etag,
    displayName,
    givenName: givenName || displayName.split(" ")[0] || "",
    familyName,
    phones,
    emails,
    organization: ((_m = org == null ? void 0 : org.name) == null ? void 0 : _m.trim()) || void 0,
    jobTitle: ((_n = org == null ? void 0 : org.title) == null ? void 0 : _n.trim()) || void 0,
    address: addr || void 0,
    birthday,
    photoUrl: (photo == null ? void 0 : photo.url) || void 0,
    source
  };
}
async function peopleApiFetch(path, init = {}) {
  var _a;
  const token = getGoogleAccessToken();
  if (!token) {
    throw new ContactsAuthError(
      "not_signed_in",
      "Sync your phone contacts in the Contacts panel so JARVIS can find numbers."
    );
  }
  const res = await fetch(`${PEOPLE_API_BASE}${path}`, {
    ...init,
    headers: {
      Authorization: `Bearer ${token}`,
      ...init.body ? { "Content-Type": "application/json" } : {},
      ...init.headers || {}
    }
  });
  if (res.status === 401) {
    clearGoogleAccessToken();
    throw new ContactsAuthError(
      "token_expired",
      "Your session expired."
    );
  }
  if (!res.ok) {
    const errPayload = await res.json().catch(() => null);
    throw new Error(
      ((_a = errPayload == null ? void 0 : errPayload.error) == null ? void 0 : _a.message) || `Contacts request failed (HTTP ${res.status}).`
    );
  }
  if (res.status === 204) {
    return {};
  }
  return await res.json();
}
async function fetchMyGoogleProfile() {
  var _a, _b;
  const fields = "names,emailAddresses,phoneNumbers,addresses,birthdays,organizations,photos";
  const raw = await peopleApiFetch(`/people/me?personFields=${fields}`);
  const normalized = normalizePerson(raw, "contacts");
  return {
    displayName: normalized.displayName,
    email: (_a = normalized.emails[0]) == null ? void 0 : _a.value,
    phone: (_b = normalized.phones[0]) == null ? void 0 : _b.value,
    address: normalized.address,
    birthday: normalized.birthday,
    organization: normalized.organization,
    photoUrl: normalized.photoUrl
  };
}
async function listGoogleContacts(pageSize = 100) {
  const fields = "names,emailAddresses,phoneNumbers,addresses,birthdays,organizations,photos";
  const clampedSize = Math.min(500, Math.max(10, pageSize));
  const data = await peopleApiFetch(
    `/people/me/connections?personFields=${fields}&pageSize=${clampedSize}&sortOrder=FIRST_NAME_ASCENDING`
  );
  const normalized = (data.connections || []).map((p) => normalizePerson(p, "contacts"));
  if (clampedSize >= 200) {
    googleContactsCache = { fetchedAt: Date.now(), contacts: normalized };
  }
  return normalized;
}
async function getCachedGoogleContactsForFuzzyScan() {
  if (googleContactsCache && Date.now() - googleContactsCache.fetchedAt < GOOGLE_CACHE_TTL_MS) {
    return googleContactsCache.contacts;
  }
  const all = await listGoogleContacts(500);
  googleContactsCache = { fetchedAt: Date.now(), contacts: all };
  return all;
}
async function searchGoogleContacts(rawQuery) {
  var _a, _b;
  const query = rawQuery.trim();
  if (!query) {
    return listGoogleContacts(50);
  }
  const learnedAlias = findLearnedContactAlias(query);
  const apiQuery = (learnedAlias == null ? void 0 : learnedAlias.targetDisplayName) || query;
  const readMask = "names,emailAddresses,phoneNumbers,addresses,organizations,photos";
  const encoded = encodeURIComponent(apiQuery);
  const [primaryRes, otherRes] = await Promise.allSettled([
    peopleApiFetch(
      `/people:searchContacts?query=${encoded}&readMask=${readMask}&pageSize=20`
    ),
    peopleApiFetch(
      `/otherContacts:search?query=${encoded}&readMask=names,emailAddresses,phoneNumbers,photos&pageSize=10`
    )
  ]);
  const combined = [];
  const seen = /* @__PURE__ */ new Set();
  if (primaryRes.status === "fulfilled") {
    for (const item of primaryRes.value.results || []) {
      if (((_a = item.person) == null ? void 0 : _a.resourceName) && !seen.has(item.person.resourceName)) {
        seen.add(item.person.resourceName);
        combined.push(normalizePerson(item.person, "contacts"));
      }
    }
  } else if (primaryRes.reason instanceof ContactsAuthError) {
    throw primaryRes.reason;
  }
  if (otherRes.status === "fulfilled") {
    for (const item of otherRes.value.results || []) {
      if (((_b = item.person) == null ? void 0 : _b.resourceName) && !seen.has(item.person.resourceName)) {
        seen.add(item.person.resourceName);
        combined.push(normalizePerson(item.person, "other"));
      }
    }
  }
  const rankedDirect = rankContactsForQuery(combined, query);
  const hasStrongDirect = rankedDirect.some((c) => c.matchScore >= 86);
  if (!hasStrongDirect) {
    try {
      const all = await getCachedGoogleContactsForFuzzyScan();
      for (const item of all) {
        if (!seen.has(item.resourceName)) {
          seen.add(item.resourceName);
          combined.push(item);
        }
      }
    } catch {
    }
  }
  return rankContactsForQuery(combined, query);
}
async function createGoogleContact(input) {
  return saveLocalContact(input);
}
async function updateGoogleContact(resourceName, _etag, input) {
  return saveLocalContact(input, resourceName);
}
async function deleteGoogleContact(resourceName) {
  deleteLocalContact(resourceName);
}
class ContactsTopFrameError extends Error {
  constructor(message = "Direct phone picker requires a top-level browser tab.") {
    super(message);
    this.name = "ContactsTopFrameError";
  }
}
function isTopLevelWindow() {
  if (typeof window === "undefined") return true;
  try {
    return window.self === window.top;
  } catch {
    return false;
  }
}
function isEmbeddedIframe() {
  return !isTopLevelWindow();
}
function hasWebContactPickerApi() {
  if (typeof navigator === "undefined") return false;
  const contactsApi = navigator.contacts;
  return Boolean(contactsApi && typeof contactsApi.select === "function");
}
function getPhoneContactImportMode() {
  if (isNativeApp()) return "native_android";
  if (hasWebContactPickerApi() && isTopLevelWindow()) return "web_picker";
  return "vcf_file";
}
function isPhoneContactPickerSupported() {
  return true;
}
function getLocalContacts() {
  if (typeof window === "undefined") return [];
  try {
    const raw = localStorage.getItem(STORAGE_LOCAL_CONTACTS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (item) => Boolean(item) && typeof item === "object" && typeof item.resourceName === "string" && typeof item.displayName === "string"
    ).map((item) => ({
      ...item,
      source: item.source === "device" ? "device" : "local"
    })).sort((a, b) => a.displayName.localeCompare(b.displayName));
  } catch {
    return [];
  }
}
function persistLocalContacts(contacts) {
  if (typeof window === "undefined") return;
  try {
    localStorage.setItem(STORAGE_LOCAL_CONTACTS_KEY, JSON.stringify(contacts));
  } catch {
  }
}
function unsyncPhoneContacts() {
  setContactsSyncedFlag(false);
  persistLocalContacts([]);
  return [];
}
function saveLocalContact(input, existingResourceName) {
  const givenName = input.givenName.trim();
  const familyName = (input.familyName || "").trim();
  const nickname = (input.nickname || "").trim() || void 0;
  const displayName = [givenName, familyName].filter(Boolean).join(" ") || "Unnamed Contact";
  const phone = (input.phone || "").trim();
  const email = (input.email || "").trim();
  const organization = (input.organization || "").trim() || void 0;
  const jobTitle = (input.jobTitle || "").trim() || void 0;
  const resourceName = existingResourceName && (existingResourceName.startsWith("local/") || existingResourceName.startsWith("device/")) ? existingResourceName : `local/${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
  const record = {
    resourceName,
    displayName,
    givenName: givenName || displayName.split(" ")[0] || "",
    familyName,
    nickname,
    phones: phone ? [{ value: phone, type: "mobile" }] : [],
    emails: email ? [{ value: email, type: "home" }] : [],
    organization,
    jobTitle,
    source: "local"
  };
  if (nickname) {
    const nicknameParts = nickname.split(/[,/|;]+/).map((n) => n.trim()).filter(Boolean);
    for (const part of nicknameParts) {
      learnContactAlias(part, record);
    }
  }
  const current = getLocalContacts();
  const existsIdx = current.findIndex((c) => c.resourceName === resourceName);
  const next = existsIdx >= 0 ? current.map((c, idx) => idx === existsIdx ? record : c) : [record, ...current];
  next.sort((a, b) => a.displayName.localeCompare(b.displayName));
  persistLocalContacts(next);
  setContactsSyncedFlag(true);
  return record;
}
function deleteLocalContact(resourceName) {
  const next = getLocalContacts().filter((c) => c.resourceName !== resourceName);
  persistLocalContacts(next);
  if (next.length === 0) {
    setContactsSyncedFlag(false);
  }
}
function normalizePhoneDigits(phone) {
  return phone.replace(/[^\d]/g, "").slice(-10);
}
function mergePickedContactsIntoLocalVault(items, replaceDeviceSynced = false) {
  var _a, _b, _c, _d;
  const existing = replaceDeviceSynced ? getLocalContacts().filter((c) => !c.resourceName.startsWith("device/")) : getLocalContacts();
  const seenPhones = /* @__PURE__ */ new Set();
  const seenNames = /* @__PURE__ */ new Set();
  for (const c of existing) {
    seenNames.add(c.displayName.trim().toLowerCase());
    for (const p of c.phones) {
      const d = normalizePhoneDigits(p.value);
      if (d) seenPhones.add(d);
    }
  }
  let imported = 0;
  const added = [];
  for (const item of items) {
    const rawName = (item.name || "").trim();
    const phones = (item.phones || []).map((v) => String(v || "").trim()).filter(Boolean).map((value) => ({ value, type: "mobile" }));
    const emails = (item.emails || []).map((v) => String(v || "").trim()).filter(Boolean).map((value) => ({ value, type: "home" }));
    const displayName = rawName || ((_a = phones[0]) == null ? void 0 : _a.value) || ((_b = emails[0]) == null ? void 0 : _b.value) || "";
    if (!displayName) continue;
    const primaryDigits = ((_c = phones[0]) == null ? void 0 : _c.value) ? normalizePhoneDigits(phones[0].value) : "";
    const lowerName = displayName.toLowerCase();
    if (primaryDigits && seenPhones.has(primaryDigits) || !primaryDigits && seenNames.has(lowerName)) {
      continue;
    }
    const parts = displayName.split(/\s+/);
    const givenName = parts[0] || displayName;
    const familyName = parts.slice(1).join(" ");
    added.push({
      resourceName: `local/${Date.now()}_${Math.random().toString(36).slice(2, 7)}_${imported}`,
      displayName,
      givenName,
      familyName,
      phones,
      emails,
      organization: ((_d = item.organization) == null ? void 0 : _d.trim()) || void 0,
      source: "local"
    });
    if (primaryDigits) seenPhones.add(primaryDigits);
    seenNames.add(lowerName);
    imported += 1;
  }
  const merged = [...added, ...existing].sort(
    (a, b) => a.displayName.localeCompare(b.displayName)
  );
  persistLocalContacts(merged);
  if (merged.length > 0) {
    setContactsSyncedFlag(true);
  }
  return { imported, contacts: merged };
}
function decodeQuotedPrintable(input) {
  const unfolded = input.replace(/=\r?\n/g, "");
  const bytes = [];
  for (let i = 0; i < unfolded.length; i++) {
    if (unfolded[i] === "=" && i + 2 < unfolded.length && /^[0-9A-Fa-f]{2}$/.test(unfolded.slice(i + 1, i + 3))) {
      bytes.push(parseInt(unfolded.slice(i + 1, i + 3), 16));
      i += 2;
    } else {
      bytes.push(unfolded.charCodeAt(i));
    }
  }
  try {
    return new TextDecoder("utf-8").decode(new Uint8Array(bytes));
  } catch {
    return unfolded;
  }
}
function parseVcfContent(rawText) {
  const unfolded = rawText.replace(/\r\n[ \t]/g, "").replace(/\n[ \t]/g, "");
  const cards = unfolded.split(/BEGIN:VCARD/i).slice(1);
  const parsed = [];
  for (const card of cards) {
    const lines = card.split(/\r?\n/);
    let fullName = "";
    let structuredName = "";
    let org = "";
    const phones = [];
    const emails = [];
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line || /^END:VCARD/i.test(line)) continue;
      const colonIdx = line.indexOf(":");
      if (colonIdx <= 0) continue;
      const meta = line.slice(0, colonIdx).toUpperCase();
      let val = line.slice(colonIdx + 1).trim();
      if (!val) continue;
      if (meta.includes("ENCODING=QUOTED-PRINTABLE")) {
        val = decodeQuotedPrintable(val).trim();
      }
      val = val.replace(/\\,/g, ",").replace(/\\;/g, ";").replace(/\\n/gi, " ").trim();
      const key = meta.split(";")[0].replace(/^ITEM\d+\./i, "");
      if (key === "FN") {
        fullName = val;
      } else if (key === "N" && !structuredName) {
        const parts = val.split(";").map((p) => p.trim());
        const composed = [parts[1], parts[2], parts[0]].filter(Boolean).join(" ").trim();
        if (composed) structuredName = composed;
      } else if (key === "TEL") {
        const cleanPhone = val.replace(/^tel:/i, "").trim();
        if (cleanPhone && !phones.includes(cleanPhone)) phones.push(cleanPhone);
      } else if (key === "EMAIL") {
        if (val && !emails.includes(val)) emails.push(val);
      } else if (key === "ORG" && !org) {
        org = val.split(";")[0].trim();
      }
    }
    const name = fullName || structuredName || phones[0] || emails[0] || "";
    if (name && (phones.length > 0 || emails.length > 0 || fullName || structuredName)) {
      parsed.push({ name, phones, emails, organization: org || void 0 });
    }
  }
  return parsed;
}
function parseCsvLine(line) {
  const result = [];
  let current = "";
  let inQuotes = false;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (ch === '"') {
      if (inQuotes && line[i + 1] === '"') {
        current += '"';
        i++;
      } else {
        inQuotes = !inQuotes;
      }
    } else if (ch === "," && !inQuotes) {
      result.push(current.trim());
      current = "";
    } else {
      current += ch;
    }
  }
  result.push(current.trim());
  return result;
}
function parseCsvContacts(rawText) {
  var _a;
  const lines = rawText.replace(/^\uFEFF/, "").split(/\r?\n/).filter((l) => l.trim().length > 0);
  if (lines.length < 2) return [];
  const headers = parseCsvLine(lines[0]).map((h) => h.toLowerCase());
  const findCol = (patterns) => headers.findIndex((h) => patterns.some((re) => re.test(h)));
  const fullNameIdx = findCol([/^name$/, /^full\s*name$/, /^display\s*name$/]);
  const firstIdx = findCol([/^first\s*name$/, /^given\s*name$/]);
  const lastIdx = findCol([/^last\s*name$/, /^family\s*name$/]);
  const orgIdx = findCol([/^organization/, /^company/]);
  const phoneCols = headers.map((h, i) => /phone|mobile|tel/.test(h) && !/type|label/.test(h) ? i : -1).filter((i) => i >= 0);
  const emailCols = headers.map((h, i) => /e-?mail/.test(h) && !/type|label/.test(h) ? i : -1).filter((i) => i >= 0);
  const parsed = [];
  for (const rowLine of lines.slice(1)) {
    const cols = parseCsvLine(rowLine);
    const name = (fullNameIdx >= 0 ? cols[fullNameIdx] : "") || [firstIdx >= 0 ? cols[firstIdx] : "", lastIdx >= 0 ? cols[lastIdx] : ""].filter(Boolean).join(" ").trim();
    const phones = phoneCols.map((i) => cols[i] || "").flatMap((v) => v.split(":::")).map((v) => v.trim()).filter(Boolean);
    const emails = emailCols.map((i) => cols[i] || "").flatMap((v) => v.split(":::")).map((v) => v.trim()).filter(Boolean);
    const org = orgIdx >= 0 ? (_a = cols[orgIdx]) == null ? void 0 : _a.trim() : void 0;
    if (name || phones.length > 0 || emails.length > 0) {
      parsed.push({
        name: name || phones[0] || emails[0] || "",
        phones,
        emails,
        organization: org || void 0
      });
    }
  }
  return parsed;
}
async function importContactsFromFile(file) {
  const text = await file.text();
  const isVcf = /\.vcf$|\.vcard$/i.test(file.name) || /BEGIN:VCARD/i.test(text);
  const items = isVcf ? parseVcfContent(text) : parseCsvContacts(text);
  if (items.length === 0) {
    throw new Error("No readable contacts found in that file. Export a .vcf or .csv file from your Contacts app.");
  }
  const res = mergePickedContactsIntoLocalVault(items);
  setContactsSyncedFlag(true);
  return {
    imported: res.imported,
    totalParsed: items.length,
    contacts: res.contacts
  };
}
async function importFromPhoneContactPicker() {
  if (isNativeApp()) {
    const granted = await requestNativeContactsPermission();
    if (!granted) {
      throw new Error("Allow Contacts permission on your phone so JARVIS can sync your phonebook.");
    }
    const nativeList = await listNativePhonebookContacts(500);
    const mapped = nativeList.contacts.map((c) => ({
      name: c.displayName,
      phones: c.phones || [],
      emails: []
    }));
    const res = mergePickedContactsIntoLocalVault(mapped, true);
    setContactsSyncedFlag(true);
    return { ...res, source: "native_android" };
  }
  if (isEmbeddedIframe()) {
    throw new ContactsTopFrameError();
  }
  if (!hasWebContactPickerApi()) {
    throw new ContactsTopFrameError("Use a .vcf or .csv contact export file on this browser.");
  }
  try {
    const contactsApi = navigator.contacts;
    const picked = await contactsApi.select(["name", "tel", "email"], { multiple: true });
    const mapped = (picked || []).map((item) => {
      var _a;
      return {
        name: (((_a = item.name) == null ? void 0 : _a[0]) || "").trim(),
        phones: (item.tel || []).map((v) => String(v || "").trim()).filter(Boolean),
        emails: (item.email || []).map((v) => String(v || "").trim()).filter(Boolean)
      };
    });
    const res = mergePickedContactsIntoLocalVault(mapped);
    setContactsSyncedFlag(true);
    return { ...res, source: "web_picker" };
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    if (/top\s*frame|SecurityError|InvalidStateError|NotAllowedError/i.test(msg)) {
      throw new ContactsTopFrameError();
    }
    throw err;
  }
}
function mergeContactsLists(primary, secondary, sortAlphabetically = true) {
  const result = [];
  const seenResource = /* @__PURE__ */ new Set();
  const seenKey = /* @__PURE__ */ new Set();
  const pushIfUnique = (contact) => {
    var _a;
    if (seenResource.has(contact.resourceName)) return;
    const primaryDigits = ((_a = contact.phones[0]) == null ? void 0 : _a.value) ? normalizePhoneDigits(contact.phones[0].value) : "";
    const dedupeKey = `${contact.displayName.trim().toLowerCase()}|${primaryDigits}`;
    if (seenKey.has(dedupeKey)) return;
    seenResource.add(contact.resourceName);
    seenKey.add(dedupeKey);
    result.push(contact);
  };
  for (const c of primary) pushIfUnique(c);
  for (const c of secondary) pushIfUnique(c);
  return sortAlphabetically ? result.sort((a, b) => a.displayName.localeCompare(b.displayName)) : result;
}
function filterContactsLocally(list, rawQuery) {
  const trimmed = rawQuery.trim();
  if (!trimmed) return list;
  return rankContactsForQuery(list, trimmed);
}
function mapNativePhonebookContact(c) {
  const parts = (c.displayName || "").trim().split(/\s+/);
  return {
    resourceName: `device/${c.id}`,
    displayName: c.displayName || c.phones[0] || "Unnamed Contact",
    givenName: parts[0] || c.displayName || "",
    familyName: parts.slice(1).join(" "),
    phones: (c.phones || []).map((value) => ({ value, type: "mobile" })),
    emails: [],
    source: "device"
  };
}
async function listAllAvailableContacts(_pageSize = 150) {
  const local = getLocalContacts();
  if (local.length > 0) {
    return local;
  }
  throw new ContactsAuthError(
    "not_signed_in",
    "Open Contacts and tap Sync Contacts so JARVIS can access your phonebook."
  );
}
async function searchAllAvailableContacts(rawQuery) {
  const trimmed = rawQuery.trim();
  const learnedAlias = findLearnedContactAlias(trimmed);
  const local = getLocalContacts();
  const localMatches = filterContactsLocally(local, trimmed);
  let deviceMatches = [];
  if (isNativeApp() && isContactsSynced()) {
    const effectiveNativeQuery = (learnedAlias == null ? void 0 : learnedAlias.targetDisplayName) || trimmed;
    const nativeRes = await searchNativePhonebookContacts(effectiveNativeQuery, 25);
    const devicePermissionRequired = Boolean(nativeRes.permissionRequired);
    deviceMatches = nativeRes.contacts.map(mapNativePhonebookContact);
    if (!devicePermissionRequired && learnedAlias && learnedAlias.targetDisplayName.toLowerCase() !== trimmed.toLowerCase()) {
      const rawNativeRes = await searchNativePhonebookContacts(trimmed, 15);
      deviceMatches = mergeContactsLists(
        deviceMatches,
        rawNativeRes.contacts.map(mapNativePhonebookContact),
        false
      );
    }
  }
  const combinedLocal = mergeContactsLists(localMatches, deviceMatches, false);
  const rankedLocal = rankContactsForQuery(combinedLocal, trimmed);
  if (rankedLocal.length > 0) return rankedLocal;
  if (local.length > 0 || isContactsSynced()) return [];
  throw new ContactsAuthError(
    "not_signed_in",
    "Open Contacts and tap Sync Contacts so JARVIS can call or message your contacts."
  );
}
async function resolveContactForAction(rawQuery, options) {
  const trimmed = rawQuery.trim();
  if (!trimmed) {
    return { mode: "none", bestMatch: null, candidates: [] };
  }
  const ranked = await searchAllAvailableContacts(trimmed);
  const decision = evaluateContactResolution(ranked, {
    requirePhone: (options == null ? void 0 : options.requirePhone) ?? true
  });
  if (decision.mode === "auto_proceed" && decision.bestMatch && (options == null ? void 0 : options.autoLearn) !== false) {
    learnContactAlias(trimmed, decision.bestMatch);
  }
  return decision;
}
export {
  ContactsAuthError,
  ContactsTopFrameError,
  createGoogleContact,
  deleteGoogleContact,
  deleteLocalContact,
  fetchMyGoogleProfile,
  getLocalContacts,
  getPhoneContactImportMode,
  hasWebContactPickerApi,
  importContactsFromFile,
  importFromPhoneContactPicker,
  isContactsSynced,
  isEmbeddedIframe,
  isPhoneContactPickerSupported,
  isTopLevelWindow,
  listAllAvailableContacts,
  listGoogleContacts,
  resolveContactForAction,
  saveLocalContact,
  searchAllAvailableContacts,
  searchGoogleContacts,
  setContactsSyncedFlag,
  unsyncPhoneContacts,
  updateGoogleContact
};
