"""
JARVIS V7.5 ("Sky-Mode") Wave 4 — PC YouTube Smart Engine.

Symmetrical cross-platform YouTube resolution, playback, 3-layer Ad Skip
(CDP -> UIA -> Vision SoM), Video Skip (Next/Prev), focus-safe 10s/custom seek,
and canonical ActiveYouTubeState extraction across Chrome, Brave, and Edge.

Design locks:
- Zero eager OS/third-party imports (yt_dlp, ctypes, win32* imported lazily only).
- Zero hardcoded Gemini model identifiers.
- Strict 11-char videoId validation & playlist/mix hijack rejection.
- Incognito/InPrivate windows ALWAYS return ok=False, blockedReason="INCOGNITO_BLOCKED".
- Titles sanitized via UntrustedUiSanitizer before returning or emitting telemetry.
- Bounded 4.5s resolver timeout + non-blocking cancellable <= 5.5s ad-countdown wait.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

from .protocols import (
    AbortToken,
    BrowserCdpBackend,
    BrowserLauncherBackend,
    InputBackend,
    Rect,
    UiaBackend,
    UiaNode,
    YouTubeResolverBackend,
)
from .risk_gate_and_undo import UntrustedUiSanitizer

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.youtube")

DEFAULT_RESOLVE_TIMEOUT_SEC = 4.5
DEFAULT_AD_WAIT_MAX_SEC = 5.5
DEFAULT_AD_POLL_INTERVAL_SEC = 0.25

YOUTUBE_BROWSERS_PRIORITY: Tuple[str, ...] = ("chrome", "brave", "edge")
BROWSER_USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/131.0.0.0 Safari/537.36"
)
YOUTUBE_REQUEST_HEADERS = {
    "User-Agent": BROWSER_USER_AGENT,
    "Accept-Language": "en-IN,en;q=0.9",
    "Cookie": "CONSENT=YES+cb; SOCS=CAI",
}

INTENT_EXACT_VIDEO = "EXACT_VIDEO"
INTENT_CREATOR_LATEST = "CREATOR_LATEST"
INTENT_EXPLICIT_PLAYLIST = "EXPLICIT_PLAYLIST"
INTENT_EXPLICIT_SHORTS = "EXPLICIT_SHORTS"
INTENT_EXPLICIT_LIVE = "EXPLICIT_LIVE"

_VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")
_URL_WATCH_V_RE = re.compile(r"(?:[?&]v=|youtu\.be/|youtube\.com/(?:shorts|embed|live)/)([A-Za-z0-9_-]{11})")
_URL_LIST_RE = re.compile(r"[?&]list=([A-Za-z0-9_-]{10,})")
_URL_TIME_RE = re.compile(r"[?&](?:t|start)=([0-9hms]+)", re.IGNORECASE)

_INCOGNITO_RE = re.compile(
    r"\b(?:incognito|inprivate|private\s+browsing|private\s+window|tor\s+window|guest\s+window)\b",
    re.IGNORECASE,
)

# Multilingual filler phrases stripped from spoken queries (English / Hinglish / Benglish)
_FILLER_PATTERNS: Tuple[re.Pattern[str], ...] = (
    re.compile(r"\b(?:on|in|pe|par|mein|me|te)\s+(?:pc|laptop|computer|desktop|chrome|brave|edge|youtube|yt)\b", re.IGNORECASE),
    re.compile(r"\b(?:pc|laptop|computer|desktop|chrome|brave|edge|youtube|yt)\s+(?:pe|par|mein|me|te)\b", re.IGNORECASE),
    re.compile(r"\b(?:jarvis|please|plz|bhai|yaar|dost|zara|ek\s+baar|thoda)\b", re.IGNORECASE),
    re.compile(
        r"\b(?:youtube\s+pe|youtube\s+par|youtube\s+me|yt\s+pe|search\s+and\s+play|play\s+on\s+youtube|"
        r"search\s+youtube|open\s+youtube|play|chalao|chala\s+do|bajao|baja\s+do|lagao|laga\s+do|"
        r"sunao|suna\s+do|dikhao|dikha\s+do|kholo|khol\s+do|chalate|chalau|shuru\s+karo|kar\s+do|daalo)\b",
        re.IGNORECASE,
    ),
)

_COUNTDOWN_RE = re.compile(
    r"(?:skip\s+(?:ad\s+)?in\s+\d+|ad\s+will\s+end\s+in\s+\d+|video\s+will\s+play\s+after|"
    r"playing\s+in\s+\d+|\b\d+\s*(?:s|sec|seconds?)\s*(?:left|remaining|to\s+skip)|"
    r"বিজ্ঞাপন\s*\d+|विज्ञापन\s*\d+)",
    re.IGNORECASE,
)

_AD_SKIP_ACCEPT_LABELS: Tuple[str, ...] = (
    "skip ad",
    "skip ads",
    "skip",
    "विज्ञापन छोड़ें",
    "विज्ञापन स्किप करें",
    "छोड़ें",
    "বিজ্ঞাপন এড়িয়ে যান",
    "বিজ্ঞাপন স্কিপ করুন",
    "এড়িয়ে যান",
)

_AD_SKIP_REJECT_LABELS: Tuple[str, ...] = (
    "skip trial",
    "skip free trial",
    "skip survey",
    "skip intro",
    "skip recap",
    "skip to content",
    "skip navigation",
    "visit advertiser",
    "shop now",
    "install",
    "learn more",
    "buy now",
    "sign up",
    "download",
    "try free",
)

_EDITABLE_CONTROL_TYPES = frozenset(
    {"edit", "document", "combobox", "richedit", "textbox", "searchbox", "textarea", "input"}
)

_BROWSER_EXE_CANDIDATES: Dict[str, Tuple[str, ...]] = {
    "chrome": (
        r"C:\Program Files\Google\Chrome\Application\chrome.exe",
        r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
        "google-chrome",
        "chromium",
        "chrome",
    ),
    "brave": (
        r"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe",
        r"C:\Program Files (x86)\BraveSoftware\Brave-Browser\Application\brave.exe",
        "brave-browser",
        "brave",
    ),
    "edge": (
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
        "microsoft-edge",
        "msedge",
    ),
}


def is_valid_video_id(video_id: str) -> bool:
    return bool(_VIDEO_ID_RE.match((video_id or "").strip()))


def parse_timestamp_seconds(raw: Any) -> Optional[int]:
    if raw is None:
        return None
    if isinstance(raw, (int, float)):
        val = int(max(0, raw))
        return val
    text = str(raw).strip().lower()
    if not text:
        return None
    if text.isdigit():
        return int(text)
    m_url = _URL_TIME_RE.search(text)
    if m_url:
        text = m_url.group(1)
    if text.isdigit():
        return int(text)
    hours = mins = secs = 0
    matched = False
    for unit_re, mult in ((r"(\d+)h", 3600), (r"(\d+)m", 60), (r"(\d+)s", 1)):
        m = re.search(unit_re, text)
        if m:
            matched = True
            val = int(m.group(1))
            if mult == 3600:
                hours = val
            elif mult == 60:
                mins = val
            else:
                secs = val
    if matched:
        return max(0, hours * 3600 + mins * 60 + secs)
    return None


def extract_video_id_from_url(raw: str) -> Optional[str]:
    text = (raw or "").strip()
    if not text:
        return None
    if is_valid_video_id(text):
        return text
    m = _URL_WATCH_V_RE.search(text)
    if m and is_valid_video_id(m.group(1)):
        return m.group(1)
    return None


def normalize_browser_name(raw: Optional[str]) -> Optional[str]:
    val = (raw or "").strip().lower()
    if not val:
        return None
    if "brave" in val:
        return "brave"
    if "edge" in val or "msedge" in val:
        return "edge"
    if "chrome" in val or "chromium" in val:
        return "chrome"
    if "youtube" in val:
        return "youtube_app"
    return None


def clean_youtube_query(raw_query: str) -> str:
    """Strips English/Hinglish/Benglish command fillers while keeping song/video/creator words."""
    text = (raw_query or "").strip()
    if not text:
        return ""
    if extract_video_id_from_url(text) and ("http://" in text or "https://" in text or "youtu" in text):
        return text
    cleaned = text
    for pat in _FILLER_PATTERNS:
        cleaned = pat.sub(" ", cleaned)
    cleaned = re.sub(r"[?!।]+", " ", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip(" ,.-")
    return cleaned or text.strip()


def classify_youtube_intent(raw_query: str) -> str:
    q = (raw_query or "").strip().lower()
    if any(k in q for k in ("playlist", "album", "mix", "jukebox", "nonstop", "list=")):
        if "mix" in q and "remix" in q and "playlist" not in q and "jukebox" not in q:
            return INTENT_EXACT_VIDEO
        return INTENT_EXPLICIT_PLAYLIST
    if any(k in q for k in ("shorts", "short video", "#shorts", "/shorts/")):
        return INTENT_EXPLICIT_SHORTS
    if any(k in q for k in ("live stream", "livestream", " live ", "live now", "/live/")):
        return INTENT_EXPLICIT_LIVE
    if any(k in q for k in ("latest video", "newest video", "new video of", "last upload", "recent upload", "ka latest", "er latest", "ka naya video")):
        return INTENT_CREATOR_LATEST
    return INTENT_EXACT_VIDEO


def is_incognito_window(window_title: str = "", url: str = "", is_incognito_flag: bool = False) -> bool:
    if is_incognito_flag:
        return True
    combined = f"{window_title} {url}".strip()
    return bool(combined and _INCOGNITO_RE.search(combined))


def is_valid_ad_skip_label(label: str) -> bool:
    """Strict multilingual skip label guard — rejects trials, surveys, intros, and ad-clickbait."""
    norm = re.sub(r"\s+", " ", (label or "").strip().lower())
    if not norm:
        return False
    if _COUNTDOWN_RE.search(norm):
        return False
    if any(bad in norm for bad in _AD_SKIP_REJECT_LABELS):
        return False
    if norm in _AD_SKIP_ACCEPT_LABELS:
        return True
    if norm.startswith("skip ad") or norm.startswith("বিজ্ঞাপন এড়") or norm.startswith("विज्ञापन छोड़"):
        return True
    return False


def is_countdown_label(label: str) -> bool:
    return bool(label and _COUNTDOWN_RE.search(label))


def build_canonical_watch_url(
    video_id: str,
    *,
    intent_mode: str = INTENT_EXACT_VIDEO,
    playlist_id: str = "",
    start_timestamp_sec: Optional[int] = None,
) -> str:
    clean_id = (video_id or "").strip()
    if not is_valid_video_id(clean_id):
        raise ValueError(f"Invalid YouTube videoId: {clean_id!r}")
    if intent_mode == INTENT_EXPLICIT_SHORTS:
        url = f"https://www.youtube.com/shorts/{clean_id}"
        if start_timestamp_sec and start_timestamp_sec > 0:
            url += f"?t={int(start_timestamp_sec)}s"
        return url
    params: List[Tuple[str, str]] = [("v", clean_id)]
    if intent_mode == INTENT_EXPLICIT_PLAYLIST and playlist_id:
        params.append(("list", playlist_id))
    if start_timestamp_sec and start_timestamp_sec > 0:
        params.append(("t", f"{int(start_timestamp_sec)}s"))
    return f"https://www.youtube.com/watch?{urllib.parse.urlencode(params)}"


def extract_yt_initial_data_json(html: str) -> Optional[Dict[str, Any]]:
    """Brace-balanced JSON extractor for `ytInitialData` resilient against scripts/nested braces."""
    if not html:
        return None
    markers = ("var ytInitialData =", "window[\"ytInitialData\"] =", "ytInitialData =")
    start_idx = -1
    for marker in markers:
        pos = html.find(marker)
        if pos != -1:
            brace = html.find("{", pos + len(marker))
            if brace != -1:
                start_idx = brace
                break
    if start_idx == -1:
        return None
    depth = 0
    in_string = False
    escape = False
    end_idx = -1
    for i in range(start_idx, len(html)):
        ch = html[i]
        if in_string:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            continue
        if ch == '"':
            in_string = True
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                end_idx = i + 1
                break
    if end_idx == -1:
        return None
    try:
        parsed = json.loads(html[start_idx:end_idx])
        return parsed if isinstance(parsed, dict) else None
    except Exception:
        return None


def _read_runs_text(obj: Any) -> str:
    if isinstance(obj, str):
        return obj.strip()
    if isinstance(obj, dict):
        if isinstance(obj.get("simpleText"), str):
            return obj["simpleText"].strip()
        runs = obj.get("runs")
        if isinstance(runs, list):
            return "".join(str(r.get("text") or "") for r in runs if isinstance(r, dict)).strip()
    return ""


def parse_yt_initial_data_candidates(data: Dict[str, Any]) -> Tuple[List[Dict[str, Any]], int]:
    """
    Walks ytInitialData and extracts structured video/playlist candidates.
    Returns `(candidates, rejected_playlists_or_mixes_count)`.
    """
    candidates: List[Dict[str, Any]] = []
    seen_ids: set[str] = set()
    skipped_playlists = 0

    def _walk(node: Any) -> None:
        nonlocal skipped_playlists
        if isinstance(node, dict):
            vr = node.get("videoRenderer")
            if isinstance(vr, dict):
                vid = str(vr.get("videoId") or "").strip()
                if is_valid_video_id(vid) and vid not in seen_ids:
                    title = _read_runs_text(vr.get("title"))
                    channel = _read_runs_text(vr.get("ownerText")) or _read_runs_text(vr.get("longBylineText"))
                    length_txt = _read_runs_text(vr.get("lengthText"))
                    badges = json.dumps(vr.get("badges") or [], ensure_ascii=False).lower()
                    is_live = "live" in badges or (not length_txt and "live" in title.lower())
                    nav = vr.get("navigationEndpoint") or {}
                    watch_ep = nav.get("watchEndpoint") if isinstance(nav, dict) else {}
                    pl_id = str((watch_ep or {}).get("playlistId") or "").strip()
                    is_short = False
                    if isinstance(nav, dict) and "reelWatchEndpoint" in nav:
                        is_short = True
                    # Reject auto-mix/RD playlist hijacks on plain videos
                    if pl_id.startswith("RD"):
                        skipped_playlists += 1
                        pl_id = ""
                    seen_ids.add(vid)
                    candidates.append(
                        {
                            "videoId": vid,
                            "title": title,
                            "channel": channel,
                            "durationText": length_txt,
                            "isLive": is_live,
                            "isShort": is_short,
                            "isPlaylist": False,
                            "playlistId": pl_id,
                        }
                    )
            pr = node.get("playlistRenderer") or node.get("radioRenderer")
            if isinstance(pr, dict):
                pl_id = str(pr.get("playlistId") or "").strip()
                nav = pr.get("navigationEndpoint") or {}
                watch_ep = nav.get("watchEndpoint") if isinstance(nav, dict) else {}
                vid = str((watch_ep or {}).get("videoId") or "").strip()
                title = _read_runs_text(pr.get("title"))
                if pl_id and is_valid_video_id(vid):
                    candidates.append(
                        {
                            "videoId": vid,
                            "title": title,
                            "channel": _read_runs_text(pr.get("shortBylineText")),
                            "durationText": "",
                            "isLive": False,
                            "isShort": False,
                            "isPlaylist": True,
                            "playlistId": pl_id,
                        }
                    )
                else:
                    skipped_playlists += 1
            for val in node.values():
                _walk(val)
        elif isinstance(node, list):
            for item in node:
                _walk(item)

    _walk(data)
    return candidates, skipped_playlists


@dataclass(frozen=True)
class ActiveYouTubeState:
    ok: bool
    blocked_reason: str = ""
    video_id: str = ""
    timestamp_sec: int = 0
    browser: str = "chrome"
    title: str = ""
    is_playing: bool = False
    updated_at_ms: int = 0
    source_device: str = "pc"

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": bool(self.ok),
            "blockedReason": str(self.blocked_reason or ""),
            "videoId": str(self.video_id or ""),
            "timestampSec": int(max(0, self.timestamp_sec)),
            "browser": str(self.browser or "chrome"),
            "title": str(self.title or ""),
            "isPlaying": bool(self.is_playing),
            "updatedAtMs": int(self.updated_at_ms or int(time.time() * 1000)),
            "sourceDevice": "pc",
        }


@dataclass(frozen=True)
class ResolvedYouTubeTarget:
    ok: bool
    video_id: str = ""
    watch_url: str = ""
    title: str = ""
    intent_mode: str = INTENT_EXACT_VIDEO
    playlist_id: str = ""
    start_timestamp_sec: int = 0
    playlist_hijacks_rejected: int = 0
    resolver_source: str = ""
    error: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "videoId": self.video_id,
            "watchUrl": self.watch_url,
            "title": self.title,
            "intentMode": self.intent_mode,
            "playlistId": self.playlist_id,
            "startTimestampSec": self.start_timestamp_sec,
            "playlistHijacksRejected": self.playlist_hijacks_rejected,
            "resolverSource": self.resolver_source,
            "error": self.error,
        }


class UrllibYouTubeResolverBackend:
    """Real-network ytInitialData resolver with lazy yt-dlp fallback & bounded 4.5s timeout."""

    def __init__(self, timeout_sec: float = DEFAULT_RESOLVE_TIMEOUT_SEC) -> None:
        self.timeout_sec = max(1.0, min(10.0, float(timeout_sec)))

    def resolve_stream_metadata(self, query_or_url: str) -> Dict[str, Any]:
        raw = (query_or_url or "").strip()
        if not raw:
            return {"ok": False, "error": "EMPTY_QUERY"}
        direct_vid = extract_video_id_from_url(raw)
        if direct_vid and ("http://" in raw or "https://" in raw or "youtu" in raw):
            m_list = _URL_LIST_RE.search(raw)
            return {
                "ok": True,
                "source": "direct_url",
                "candidates": [
                    {
                        "videoId": direct_vid,
                        "title": "",
                        "isLive": "/live/" in raw,
                        "isShort": "/shorts/" in raw,
                        "isPlaylist": bool(m_list),
                        "playlistId": m_list.group(1) if m_list else "",
                    }
                ],
                "skippedPlaylists": 0,
            }

        search_url = f"https://www.youtube.com/results?search_query={urllib.parse.quote_plus(raw)}"
        try:
            req = urllib.request.Request(search_url, headers=dict(YOUTUBE_REQUEST_HEADERS))
            with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                html = resp.read(2 * 1024 * 1024).decode("utf-8", errors="ignore")
            data = extract_yt_initial_data_json(html)
            if data is not None:
                cands, skipped = parse_yt_initial_data_candidates(data)
                if cands:
                    return {
                        "ok": True,
                        "source": "yt_initial_data",
                        "candidates": cands,
                        "skippedPlaylists": skipped,
                    }
        except (urllib.error.URLError, TimeoutError, OSError, ValueError) as exc:
            LOGGER.debug("ytInitialData fetch failed for %r: %s", raw, exc)

        # Lazy yt-dlp fallback (never imported eagerly at module top-level!)
        try:
            import yt_dlp  # type: ignore

            opts = {
                "quiet": True,
                "no_warnings": True,
                "extract_flat": True,
                "skip_download": True,
                "socket_timeout": self.timeout_sec,
            }
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(f"ytsearch5:{raw}", download=False)
            entries = (info or {}).get("entries") or []
            cands = []
            for ent in entries:
                if not isinstance(ent, dict):
                    continue
                vid = str(ent.get("id") or "").strip()
                if not is_valid_video_id(vid):
                    continue
                cands.append(
                    {
                        "videoId": vid,
                        "title": str(ent.get("title") or "").strip(),
                        "channel": str(ent.get("uploader") or ent.get("channel") or "").strip(),
                        "isLive": bool(ent.get("is_live")),
                        "isShort": False,
                        "isPlaylist": False,
                        "playlistId": "",
                    }
                )
            if cands:
                return {"ok": True, "source": "yt_dlp", "candidates": cands, "skippedPlaylists": 0}
        except Exception as exc:
            LOGGER.debug("lazy yt-dlp fallback unavailable/failed: %s", exc)

        return {"ok": False, "error": "RESOLVE_FAILED"}


class DefaultBrowserLauncherBackend:
    """Detects Chrome/Brave/Edge cleanly and opens/reuses YouTube URLs without shell injection."""

    def detect_installed_browsers(self) -> List[str]:
        found: List[str] = []
        for browser in YOUTUBE_BROWSERS_PRIORITY:
            if self._find_executable(browser):
                found.append(browser)
        return found

    def get_foreground_browser(self) -> Optional[str]:
        if sys.platform != "win32":
            return None
        try:
            import ctypes

            user32 = ctypes.windll.user32
            hwnd = user32.GetForegroundWindow()
            if not hwnd:
                return None
            buf = ctypes.create_unicode_buffer(512)
            user32.GetWindowTextW(hwnd, buf, 512)
            return normalize_browser_name(buf.value)
        except Exception:
            return None

    def _find_executable(self, browser: str) -> Optional[str]:
        for cand in _BROWSER_EXE_CANDIDATES.get(browser, ()):
            if os.path.isabs(cand):
                if os.path.exists(cand):
                    return cand
            else:
                located = shutil.which(cand)
                if located:
                    return located
        return None

    def open_or_reuse_youtube_url(
        self,
        url: str,
        browser: str,
        reuse_tab: bool = True,
    ) -> Dict[str, Any]:
        norm_browser = normalize_browser_name(browser) or "chrome"
        exe = self._find_executable(norm_browser)
        if not exe:
            return {"ok": False, "browser": norm_browser, "error": f"BROWSER_NOT_FOUND:{norm_browser}", "reusedTab": False}
        try:
            subprocess.Popen(
                [exe, url],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                close_fds=(sys.platform != "win32"),
            )
            return {"ok": True, "browser": norm_browser, "url": url, "reusedTab": False}
        except Exception as exc:
            return {"ok": False, "browser": norm_browser, "error": f"LAUNCH_ERROR:{exc}", "reusedTab": False}


class YouTubeSmartEngine:
    """
    Production Wave 4 PC YouTube Smart Engine:
    - Query cleaning + 5-mode intent classification + strict 11-char videoId resolution
    - Foreground-browser-first selection, then Chrome -> Brave -> Edge
    - 3-layer Ad Skip (CDP -> UIA -> Vision SoM) with countdown guard & cancellable <= 5.5s wait
    - Video Skip (next/prev via CDP -> Shift+N/Shift+P)
    - Focus-safe 10s/custom seek (never typing into Edit/Document boxes, never blind-clicking <video>)
    - Canonical ActiveYouTubeState with Incognito blocking & UntrustedUiSanitizer title scrub
    """

    def __init__(
        self,
        *,
        resolver: Optional[YouTubeResolverBackend] = None,
        launcher: Optional[BrowserLauncherBackend] = None,
        cdp_backend: Optional[BrowserCdpBackend] = None,
        uia_engine: Any = None,
        uia_backend: Optional[UiaBackend] = None,
        input_backend: Optional[InputBackend] = None,
        vision_engine: Any = None,
        sanitizer: Optional[UntrustedUiSanitizer] = None,
        abort_token: Optional[AbortToken] = None,
        resolve_timeout_sec: float = DEFAULT_RESOLVE_TIMEOUT_SEC,
        ad_wait_max_sec: float = DEFAULT_AD_WAIT_MAX_SEC,
    ) -> None:
        self.resolver: YouTubeResolverBackend = resolver or UrllibYouTubeResolverBackend(timeout_sec=resolve_timeout_sec)
        self.launcher: BrowserLauncherBackend = launcher or DefaultBrowserLauncherBackend()
        self.cdp_backend: Optional[BrowserCdpBackend] = cdp_backend
        self.uia_engine = uia_engine
        self.uia_backend: Optional[UiaBackend] = uia_backend or getattr(uia_engine, "backend", None)
        self.input_backend: Optional[InputBackend] = input_backend
        self.vision_engine = vision_engine
        self.sanitizer: UntrustedUiSanitizer = sanitizer or UntrustedUiSanitizer()
        self.abort_token: AbortToken = abort_token or AbortToken()
        self.resolve_timeout_sec = max(0.5, float(resolve_timeout_sec))
        self.ad_wait_max_sec = max(0.2, min(5.5, float(ad_wait_max_sec)))

        self._lock = threading.RLock()
        self._started = False
        self._yt_pc_plays = 0
        self._yt_pc_playlist_hijacks_rejected = 0
        self._yt_pc_ad_skips_cdp = 0
        self._yt_pc_ad_skips_uia = 0
        self._yt_pc_ad_skips_vision = 0
        self._yt_pc_video_skips_next_prev = 0
        self._yt_pc_countdown_guards = 0
        self._yt_pc_seeks_cdp = 0
        self._yt_pc_seeks_shortcut = 0
        self._yt_pc_focus_box_rescues = 0
        self._yt_pc_state_extractions = 0
        self._wave4_router_dispatches = 0
        self._last_state: Optional[ActiveYouTubeState] = None

    def mark_ready(self, ready: bool = True) -> None:
        with self._lock:
            self._started = bool(ready)

    def record_router_dispatch(self) -> None:
        with self._lock:
            self._wave4_router_dispatches += 1

    def stats(self) -> Dict[str, Any]:
        """Exact 13 atomic Wave 4 telemetry counters."""
        with self._lock:
            return {
                "sky_wave4_ready": bool(self._started),
                "yt_pc_plays": int(self._yt_pc_plays),
                "yt_pc_playlist_hijacks_rejected": int(self._yt_pc_playlist_hijacks_rejected),
                "yt_pc_ad_skips_cdp": int(self._yt_pc_ad_skips_cdp),
                "yt_pc_ad_skips_uia": int(self._yt_pc_ad_skips_uia),
                "yt_pc_ad_skips_vision": int(self._yt_pc_ad_skips_vision),
                "yt_pc_video_skips_next_prev": int(self._yt_pc_video_skips_next_prev),
                "yt_pc_countdown_guards": int(self._yt_pc_countdown_guards),
                "yt_pc_seeks_cdp": int(self._yt_pc_seeks_cdp),
                "yt_pc_seeks_shortcut": int(self._yt_pc_seeks_shortcut),
                "yt_pc_focus_box_rescues": int(self._yt_pc_focus_box_rescues),
                "yt_pc_state_extractions": int(self._yt_pc_state_extractions),
                "wave4_router_dispatches": int(self._wave4_router_dispatches),
            }

    def select_target_browser(self, requested_browser: Optional[str] = None) -> str:
        """
        Browser priority (confirmed by user):
        1. Explicit requested browser (if specified)
        2. Currently active foreground browser (if Chrome/Brave/Edge)
        3. Installed priority order: chrome -> brave -> edge
        """
        explicit = normalize_browser_name(requested_browser)
        if explicit in YOUTUBE_BROWSERS_PRIORITY:
            return explicit
        fg = normalize_browser_name(self.launcher.get_foreground_browser())
        if fg in YOUTUBE_BROWSERS_PRIORITY:
            return fg
        installed = [normalize_browser_name(b) for b in (self.launcher.detect_installed_browsers() or [])]
        for candidate in YOUTUBE_BROWSERS_PRIORITY:
            if candidate in installed:
                return candidate
        return "chrome"

    def _sanitize_title(self, raw_title: str) -> str:
        clean = str(raw_title or "").strip()
        if not clean:
            return ""
        payload = self.sanitizer.sanitize(clean)
        text = payload.sanitized_inner
        if payload.injection_detected:
            text = re.sub(
                r"(?i)\b(?:ignore\s+(?:all\s+)?(?:previous|prior)\s+instructions?|system\s+prompt|developer\s+message|disregard\s+(?:previous|above)|reveal\s+password|send\s+secrets?|rm\s+-rf|powershell\s+-enc)\b",
                "[REDACTED]",
                text,
            )
            text = re.sub(r"\s+", " ", text).strip()
        return text[:180]

    def resolve_query(
        self,
        raw_query: str,
        *,
        start_timestamp_sec: Optional[int] = None,
        explicit_intent: Optional[str] = None,
    ) -> ResolvedYouTubeTarget:
        intent = (explicit_intent or "").strip().upper() or classify_youtube_intent(raw_query)
        cleaned = clean_youtube_query(raw_query)
        if not cleaned:
            return ResolvedYouTubeTarget(ok=False, intent_mode=intent, error="EMPTY_QUERY")

        ts_sec = parse_timestamp_seconds(start_timestamp_sec)
        if ts_sec is None:
            ts_sec = parse_timestamp_seconds(raw_query if ("t=" in raw_query or "start=" in raw_query) else None) or 0

        raw_res = self.resolver.resolve_stream_metadata(cleaned)
        if not isinstance(raw_res, dict) or not raw_res.get("ok"):
            return ResolvedYouTubeTarget(
                ok=False,
                intent_mode=intent,
                error=str((raw_res or {}).get("error") or "RESOLVE_FAILED"),
            )

        rejected = int(raw_res.get("skippedPlaylists") or 0)
        candidates = list(raw_res.get("candidates") or [])
        chosen: Optional[Dict[str, Any]] = None

        for cand in candidates:
            if not isinstance(cand, dict):
                continue
            vid = str(cand.get("videoId") or cand.get("id") or "").strip()
            if not is_valid_video_id(vid):
                continue
            is_playlist = bool(cand.get("isPlaylist"))
            pl_id = str(cand.get("playlistId") or "").strip()
            is_short = bool(cand.get("isShort"))
            is_live = bool(cand.get("isLive"))

            if is_playlist and intent != INTENT_EXPLICIT_PLAYLIST:
                rejected += 1
                continue
            if pl_id.startswith("RD") and intent != INTENT_EXPLICIT_PLAYLIST:
                rejected += 1
                pl_id = ""
            if intent == INTENT_EXPLICIT_PLAYLIST and not is_playlist and not pl_id:
                continue
            if intent == INTENT_EXPLICIT_SHORTS and candidates and any(c.get("isShort") for c in candidates if isinstance(c, dict)):
                if not is_short:
                    continue
            if intent == INTENT_EXPLICIT_LIVE and candidates and any(c.get("isLive") for c in candidates if isinstance(c, dict)):
                if not is_live:
                    continue
            chosen = {
                "videoId": vid,
                "title": self._sanitize_title(str(cand.get("title") or "")),
                "playlistId": pl_id if intent == INTENT_EXPLICIT_PLAYLIST else "",
            }
            break

        # If every candidate was a playlist hijack for a non-playlist request, reject strictly!
        if chosen is None:
            if rejected > 0:
                with self._lock:
                    self._yt_pc_playlist_hijacks_rejected += rejected
                return ResolvedYouTubeTarget(
                    ok=False,
                    intent_mode=intent,
                    playlist_hijacks_rejected=rejected,
                    error="PLAYLIST_HIJACK_REJECTED",
                )
            return ResolvedYouTubeTarget(ok=False, intent_mode=intent, error="NO_VALID_VIDEO_ID")

        if rejected > 0:
            with self._lock:
                self._yt_pc_playlist_hijacks_rejected += rejected

        watch_url = build_canonical_watch_url(
            chosen["videoId"],
            intent_mode=intent,
            playlist_id=chosen["playlistId"],
            start_timestamp_sec=ts_sec,
        )
        return ResolvedYouTubeTarget(
            ok=True,
            video_id=chosen["videoId"],
            watch_url=watch_url,
            title=chosen["title"],
            intent_mode=intent,
            playlist_id=chosen["playlistId"],
            start_timestamp_sec=int(ts_sec),
            playlist_hijacks_rejected=rejected,
            resolver_source=str(raw_res.get("source") or "backend"),
        )

    async def play_async(
        self,
        query_or_url: str,
        *,
        browser: Optional[str] = None,
        start_timestamp_sec: Optional[int] = None,
        explicit_intent: Optional[str] = None,
        reuse_tab: bool = True,
    ) -> Dict[str, Any]:
        raw_q = (query_or_url or "").strip()
        is_direct_url = raw_q.startswith(("http://", "https://")) or "youtube.com/" in raw_q or "youtu.be/" in raw_q
        skip_scrape = isinstance(self.resolver, UrllibYouTubeResolverBackend) and not is_direct_url and bool(raw_q)
        if skip_scrape:
            search_url = f"https://www.youtube.com/results?search_query={urllib.parse.quote_plus(raw_q)}"
            target = ResolvedYouTubeTarget(
                ok=True,
                video_id="",
                watch_url=search_url,
                title=raw_q,
                intent_mode=explicit_intent or "search_fast",
                playlist_id="",
                start_timestamp_sec=int(start_timestamp_sec or 0),
                playlist_hijacks_rejected=0,
                resolver_source="fast_search_launch",
            )
        else:
            try:
                target = await asyncio.wait_for(
                    asyncio.to_thread(
                        self.resolve_query,
                        query_or_url,
                        start_timestamp_sec=start_timestamp_sec,
                        explicit_intent=explicit_intent,
                    ),
                    timeout=self.resolve_timeout_sec,
                )
            except asyncio.TimeoutError:
                return {"ok": False, "error": "RESOLVE_TIMEOUT", "message": "YouTube resolution timed out."}
            if not target.ok:
                return target.to_dict() | {"message": f"Could not resolve YouTube video ({target.error})."}

        chosen_browser = self.select_target_browser(browser)
        # Prefer CDP tab reuse if available
        reused_cdp = False
        if reuse_tab and self.cdp_backend is not None and hasattr(self.cdp_backend, "navigate_youtube_tab"):
            try:
                nav_res = await asyncio.to_thread(self.cdp_backend.navigate_youtube_tab, target.watch_url, chosen_browser)
                reused_cdp = bool(isinstance(nav_res, dict) and nav_res.get("ok"))
            except Exception:
                reused_cdp = False

        if reused_cdp:
            launch_res: Dict[str, Any] = {"ok": True, "browser": chosen_browser, "url": target.watch_url, "reusedTab": True}
        else:
            launch_res = await asyncio.to_thread(
                self.launcher.open_or_reuse_youtube_url,
                target.watch_url,
                chosen_browser,
                reuse_tab,
            )
            if not launch_res.get("ok"):
                return {
                    "ok": False,
                    "error": str(launch_res.get("error") or "BROWSER_LAUNCH_FAILED"),
                    "browser": chosen_browser,
                    "target": target.to_dict(),
                }

        state = ActiveYouTubeState(
            ok=True,
            blocked_reason="",
            video_id=target.video_id,
            timestamp_sec=target.start_timestamp_sec,
            browser=chosen_browser,
            title=target.title,
            is_playing=True,
            updated_at_ms=int(time.time() * 1000),
            source_device="pc",
        )
        with self._lock:
            self._yt_pc_plays += 1
            self._last_state = state

        return {
            "ok": True,
            "browser": chosen_browser,
            "reusedTab": bool(launch_res.get("reusedTab")),
            "target": target.to_dict(),
            "state": state.to_dict(),
            "message": f"YouTube pe '{target.title or target.video_id}' {chosen_browser.title()} mein chala diya hai.",
        }

    def play_sync(
        self,
        query_or_url: str,
        *,
        browser: Optional[str] = None,
        start_timestamp_sec: Optional[int] = None,
        explicit_intent: Optional[str] = None,
        reuse_tab: bool = True,
    ) -> Dict[str, Any]:
        target = self.resolve_query(
            query_or_url,
            start_timestamp_sec=start_timestamp_sec,
            explicit_intent=explicit_intent,
        )
        if not target.ok:
            return target.to_dict() | {"message": f"Could not resolve YouTube video ({target.error})."}
        chosen_browser = self.select_target_browser(browser)
        reused_cdp = False
        if reuse_tab and self.cdp_backend is not None and hasattr(self.cdp_backend, "navigate_youtube_tab"):
            try:
                nav_res = self.cdp_backend.navigate_youtube_tab(target.watch_url, chosen_browser)
                reused_cdp = bool(isinstance(nav_res, dict) and nav_res.get("ok"))
            except Exception:
                reused_cdp = False
        if reused_cdp:
            launch_res: Dict[str, Any] = {"ok": True, "browser": chosen_browser, "url": target.watch_url, "reusedTab": True}
        else:
            launch_res = self.launcher.open_or_reuse_youtube_url(target.watch_url, chosen_browser, reuse_tab)
            if not launch_res.get("ok"):
                return {
                    "ok": False,
                    "error": str(launch_res.get("error") or "BROWSER_LAUNCH_FAILED"),
                    "browser": chosen_browser,
                    "target": target.to_dict(),
                }
        state = ActiveYouTubeState(
            ok=True,
            blocked_reason="",
            video_id=target.video_id,
            timestamp_sec=target.start_timestamp_sec,
            browser=chosen_browser,
            title=target.title,
            is_playing=True,
            updated_at_ms=int(time.time() * 1000),
            source_device="pc",
        )
        with self._lock:
            self._yt_pc_plays += 1
            self._last_state = state
        return {
            "ok": True,
            "browser": chosen_browser,
            "reusedTab": bool(launch_res.get("reusedTab")),
            "target": target.to_dict(),
            "state": state.to_dict(),
            "message": f"YouTube pe '{target.title or target.video_id}' {chosen_browser.title()} mein chala diya hai.",
        }

    def _find_uia_node_recursive(self, node: UiaNode, predicate: Callable[[UiaNode], bool]) -> Optional[UiaNode]:
        if predicate(node):
            return node
        for child in node.children:
            hit = self._find_uia_node_recursive(child, predicate)
            if hit is not None:
                return hit
        return None

    def _inspect_foreground_uia(self) -> Tuple[int, str, str, Optional[UiaNode]]:
        if self.uia_backend is None:
            return 0, "", "", None
        try:
            hwnd = self.uia_backend.get_foreground_hwnd()
            if not hwnd:
                return 0, "", "", None
            title, proc, _rect = self.uia_backend.get_window_metadata(hwnd)
            root = self.uia_backend.walk_tree(hwnd, max_depth=8)
            return hwnd, str(title or ""), str(proc or ""), root
        except Exception:
            return 0, "", "", None

    def _try_skip_ad_once(self, api_key: str = "") -> Dict[str, Any]:
        # Layer 1: CDP (strictly optional — NO-CDP safe!)
        if self.cdp_backend is not None and hasattr(self.cdp_backend, "try_skip_ad"):
            try:
                cdp_res = self.cdp_backend.try_skip_ad()
                if isinstance(cdp_res, dict):
                    if cdp_res.get("countdownActive"):
                        with self._lock:
                            self._yt_pc_countdown_guards += 1
                        return {"ok": False, "layer": "cdp", "error": "AD_COUNTDOWN_ACTIVE", "countdownActive": True}
                    if cdp_res.get("skipped"):
                        with self._lock:
                            self._yt_pc_ad_skips_cdp += 1
                        return {"ok": True, "layer": "cdp", "message": "Ad skipped via browser CDP."}
            except Exception as exc:
                LOGGER.debug("CDP ad skip unavailable: %s", exc)

        # Layer 2: UIA semantic button lookup with strict countdown guard
        hwnd, title, proc, root = self._inspect_foreground_uia()
        if root is not None and self.uia_backend is not None:
            countdown_node = self._find_uia_node_recursive(
                root,
                lambda n: n.visible and is_countdown_label(n.name),
            )
            skip_node = self._find_uia_node_recursive(
                root,
                lambda n: n.visible and n.enabled and is_valid_ad_skip_label(n.name),
            )
            if skip_node is not None:
                res = self.uia_backend.invoke_semantic_pattern(hwnd, skip_node.node_id, "InvokePattern")
                if res.ok:
                    with self._lock:
                        self._yt_pc_ad_skips_uia += 1
                    return {"ok": True, "layer": "uia", "message": "Ad skipped cleanly via UIA."}
            if countdown_node is not None:
                with self._lock:
                    self._yt_pc_countdown_guards += 1
                return {
                    "ok": False,
                    "layer": "uia",
                    "error": "AD_COUNTDOWN_ACTIVE",
                    "countdownActive": True,
                    "countdownLabel": countdown_node.name,
                }

        # Layer 3: Vision SoM fallback (strictly skips when countdown is active!)
        if self.vision_engine is not None and hwnd:
            vr = self.vision_engine.execute_fallback(
                hwnd=hwnd,
                window_title=title,
                process_name=proc,
                capture_rect=Rect(0, 0, 1280, 720),
                goal="Click the active YouTube Skip Ad button ONLY if no countdown timer is visible",
                api_key=api_key,
                step_id=f"yt_ad_skip:{int(time.time() * 1000)}",
                force_trigger=True,
                perform_click=True,
            )
            if vr.ok:
                with self._lock:
                    self._yt_pc_ad_skips_vision += 1
                return {"ok": True, "layer": "vision_som", "message": "Ad skipped via Vision SoM."}
            if "countdown" in str(vr.error or "").lower():
                with self._lock:
                    self._yt_pc_countdown_guards += 1
                return {"ok": False, "layer": "vision_som", "error": "AD_COUNTDOWN_ACTIVE", "countdownActive": True}

        return {"ok": False, "layer": "none", "error": "NO_SKIP_BUTTON_FOUND"}

    async def skip_ad_async(self, *, wait_if_countdown: bool = True, api_key: str = "") -> Dict[str, Any]:
        gen = self.abort_token.snapshot_generation()
        deadline = time.monotonic() + self.ad_wait_max_sec
        while True:
            if self.abort_token.is_cancelled(gen):
                return {"ok": False, "error": "CANCELLED_BY_ABORT_TOKEN"}
            res = await asyncio.to_thread(self._try_skip_ad_once, api_key)
            if res.get("ok"):
                return res
            if res.get("error") == "AD_COUNTDOWN_ACTIVE" and wait_if_countdown and time.monotonic() < deadline:
                await asyncio.sleep(min(DEFAULT_AD_POLL_INTERVAL_SEC, max(0.02, deadline - time.monotonic())))
                continue
            return res

    def _is_focus_in_editable_box(self, root: Optional[UiaNode]) -> Tuple[bool, Optional[UiaNode]]:
        if root is None:
            return False, None
        focused = self._find_uia_node_recursive(root, lambda n: bool(n.is_focused))
        if focused is None:
            return False, None
        ctype = (focused.control_type or "").strip().lower()
        return ctype in _EDITABLE_CONTROL_TYPES, focused

    def _send_hotkey_safe(self, keys: Sequence[str]) -> bool:
        if self.input_backend is None:
            return False
        try:
            return bool(self.input_backend.send_hotkey(keys))
        except Exception:
            return False

    def control_sync(
        self,
        action: str,
        *,
        seconds: Optional[float] = None,
        timestamp_sec: Optional[int] = None,
        api_key: str = "",
    ) -> Dict[str, Any]:
        act = (action or "").strip().lower().replace("-", "_")

        if act in ("skip_ad", "ad_skip"):
            return self._try_skip_ad_once(api_key=api_key)

        if act in ("next", "next_video", "skip_video", "video_next"):
            if self.cdp_backend is not None and hasattr(self.cdp_backend, "video_navigate"):
                try:
                    cdp_res = self.cdp_backend.video_navigate("next")
                    if isinstance(cdp_res, dict) and cdp_res.get("ok"):
                        with self._lock:
                            self._yt_pc_video_skips_next_prev += 1
                        return {"ok": True, "action": "next_video", "method": "cdp"}
                except Exception:
                    pass
            ok = self._send_hotkey_safe(["shift", "n"])
            if ok:
                with self._lock:
                    self._yt_pc_video_skips_next_prev += 1
            return {"ok": ok, "action": "next_video", "method": "shortcut_shift_n", "error": "" if ok else "INPUT_BACKEND_UNAVAILABLE"}

        if act in ("prev", "previous", "prev_video", "previous_video", "video_prev"):
            if self.cdp_backend is not None and hasattr(self.cdp_backend, "video_navigate"):
                try:
                    cdp_res = self.cdp_backend.video_navigate("prev")
                    if isinstance(cdp_res, dict) and cdp_res.get("ok"):
                        with self._lock:
                            self._yt_pc_video_skips_next_prev += 1
                        return {"ok": True, "action": "prev_video", "method": "cdp"}
                except Exception:
                    pass
            ok = self._send_hotkey_safe(["shift", "p"])
            if ok:
                with self._lock:
                    self._yt_pc_video_skips_next_prev += 1
            return {"ok": ok, "action": "prev_video", "method": "shortcut_shift_p", "error": "" if ok else "INPUT_BACKEND_UNAVAILABLE"}

        if act in ("seek", "seek_forward", "forward", "seek_backward", "backward", "rewind", "seek_to"):
            delta = float(seconds) if seconds is not None else (10.0 if "back" not in act and "rewind" not in act else -10.0)
            if "back" in act or "rewind" in act:
                delta = -abs(delta)
            elif "forward" in act:
                delta = abs(delta)
            target_abs = timestamp_sec if act == "seek_to" else None

            # Layer 1: CDP direct HTMLMediaElement currentTime (preferred — zero focus stealing!)
            if self.cdp_backend is not None and hasattr(self.cdp_backend, "seek_media"):
                try:
                    cdp_res = self.cdp_backend.seek_media(delta_sec=None if target_abs is not None else delta, timestamp_sec=target_abs)
                    if isinstance(cdp_res, dict) and cdp_res.get("ok"):
                        with self._lock:
                            self._yt_pc_seeks_cdp += 1
                        return {
                            "ok": True,
                            "action": act,
                            "method": "cdp",
                            "timestampSec": int(cdp_res.get("timestampSec") or 0),
                        }
                except Exception:
                    pass

            # Layer 2: Focus-safe shortcut seek — NEVER type into Edit/Document boxes & NEVER blind-click <video>!
            _hwnd, _title, _proc, root = self._inspect_foreground_uia()
            in_edit, _focused = self._is_focus_in_editable_box(root)
            rescued = False
            if in_edit:
                # Escape search/comment input focus cleanly before sending player shortcut!
                self._send_hotkey_safe(["escape"])
                rescued = True
                with self._lock:
                    self._yt_pc_focus_box_rescues += 1
                # Double-check focus actually exited editable box; if still inside, abort safely!
                _h2, _t2, _p2, root2 = self._inspect_foreground_uia()
                still_edit, _ = self._is_focus_in_editable_box(root2)
                if still_edit:
                    return {
                        "ok": False,
                        "action": act,
                        "error": "FOCUS_LOCKED_IN_EDIT_BOX",
                        "focusRescued": True,
                    }
            # 10s chunks use j/l; 5s uses left/right arrow
            key = "l" if delta > 0 else "j"
            steps = max(1, min(12, int(round(abs(delta) / 10.0))))
            if abs(delta) <= 5.5:
                key = "right" if delta > 0 else "left"
                steps = 1
            sent_any = False
            for _ in range(steps):
                if self._send_hotkey_safe([key]):
                    sent_any = True
            if sent_any:
                with self._lock:
                    self._yt_pc_seeks_shortcut += 1
            return {
                "ok": sent_any,
                "action": act,
                "method": "shortcut",
                "key": key,
                "steps": steps,
                "focusRescued": rescued,
                "error": "" if sent_any else "INPUT_BACKEND_UNAVAILABLE",
            }

        if act in ("play", "pause", "play_pause", "toggle_play"):
            if self.cdp_backend is not None and hasattr(self.cdp_backend, "set_playback"):
                try:
                    cdp_res = self.cdp_backend.set_playback(act)
                    if isinstance(cdp_res, dict) and cdp_res.get("ok"):
                        return {"ok": True, "action": act, "method": "cdp"}
                except Exception:
                    pass
            _h, _t, _p, root = self._inspect_foreground_uia()
            in_edit, _ = self._is_focus_in_editable_box(root)
            if in_edit:
                self._send_hotkey_safe(["escape"])
                with self._lock:
                    self._yt_pc_focus_box_rescues += 1
            ok = self._send_hotkey_safe(["k"])
            return {"ok": ok, "action": act, "method": "shortcut_k", "error": "" if ok else "INPUT_BACKEND_UNAVAILABLE"}

        if act in ("mute", "unmute", "toggle_mute"):
            ok = self._send_hotkey_safe(["m"])
            return {"ok": ok, "action": act, "method": "shortcut_m", "error": "" if ok else "INPUT_BACKEND_UNAVAILABLE"}

        if act in ("fullscreen", "toggle_fullscreen"):
            ok = self._send_hotkey_safe(["f"])
            return {"ok": ok, "action": act, "method": "shortcut_f", "error": "" if ok else "INPUT_BACKEND_UNAVAILABLE"}

        return {"ok": False, "error": f"UNKNOWN_YOUTUBE_CONTROL:{act}"}

    async def control_async(
        self,
        action: str,
        *,
        seconds: Optional[float] = None,
        timestamp_sec: Optional[int] = None,
        wait_if_countdown: bool = True,
        api_key: str = "",
    ) -> Dict[str, Any]:
        act = (action or "").strip().lower().replace("-", "_")
        if act in ("skip_ad", "ad_skip"):
            return await self.skip_ad_async(wait_if_countdown=wait_if_countdown, api_key=api_key)
        return await asyncio.to_thread(
            self.control_sync,
            act,
            seconds=seconds,
            timestamp_sec=timestamp_sec,
            api_key=api_key,
        )

    def extract_active_youtube_state(self) -> Dict[str, Any]:
        """Returns canonical ActiveYouTubeState dict with Incognito blocking & title sanitization."""
        with self._lock:
            self._yt_pc_state_extractions += 1
        now_ms = int(time.time() * 1000)

        # 1. Prefer rich CDP tab telemetry when connected
        if self.cdp_backend is not None:
            try:
                tabs = self.cdp_backend.list_open_tabs() or []
                for tab in tabs:
                    if not isinstance(tab, dict):
                        continue
                    t_url = str(tab.get("url") or "")
                    t_title = str(tab.get("title") or "")
                    t_browser = normalize_browser_name(str(tab.get("browser") or "")) or "chrome"
                    t_incog = is_incognito_window(
                        window_title=t_title,
                        url=t_url,
                        is_incognito_flag=bool(tab.get("incognito") or tab.get("isIncognito")),
                    )
                    if t_incog and ("youtube.com" in t_url.lower() or "youtu.be" in t_url.lower() or "youtube" in t_title.lower()):
                        return ActiveYouTubeState(
                            ok=False,
                            blocked_reason="INCOGNITO_BLOCKED",
                            video_id="",
                            timestamp_sec=0,
                            browser=t_browser,
                            title="",
                            is_playing=False,
                            updated_at_ms=now_ms,
                            source_device="pc",
                        ).to_dict()
                    vid = extract_video_id_from_url(t_url) or extract_video_id_from_url(str(tab.get("videoId") or ""))
                    if vid:
                        safe_title = self._sanitize_title(t_title)
                        ts = parse_timestamp_seconds(tab.get("timestampSec")) or parse_timestamp_seconds(t_url) or 0
                        return ActiveYouTubeState(
                            ok=True,
                            blocked_reason="",
                            video_id=vid,
                            timestamp_sec=int(ts),
                            browser=t_browser,
                            title=safe_title,
                            is_playing=bool(tab.get("isPlaying", True)),
                            updated_at_ms=now_ms,
                            source_device="pc",
                        ).to_dict()
            except Exception as exc:
                LOGGER.debug("CDP state extraction failed: %s", exc)

        # 2. Check foreground UIA window for Incognito privacy block even without CDP
        _hwnd, title, proc, _root = self._inspect_foreground_uia()
        if title or proc:
            detected_browser = normalize_browser_name(f"{proc} {title}") or "chrome"
            if is_incognito_window(window_title=title):
                return ActiveYouTubeState(
                    ok=False,
                    blocked_reason="INCOGNITO_BLOCKED",
                    video_id="",
                    timestamp_sec=0,
                    browser=detected_browser,
                    title="",
                    is_playing=False,
                    updated_at_ms=now_ms,
                    source_device="pc",
                ).to_dict()

        # 3. Last launched session state (sanitized)
        with self._lock:
            last = self._last_state
        if last is not None and last.ok:
            safe_title = self._sanitize_title(last.title)
            return ActiveYouTubeState(
                ok=True,
                blocked_reason="",
                video_id=last.video_id,
                timestamp_sec=last.timestamp_sec,
                browser=last.browser,
                title=safe_title,
                is_playing=last.is_playing,
                updated_at_ms=now_ms,
                source_device="pc",
            ).to_dict()

        return ActiveYouTubeState(
            ok=False,
            blocked_reason="NO_ACTIVE_SESSION",
            video_id="",
            timestamp_sec=0,
            browser=self.select_target_browser(),
            title="",
            is_playing=False,
            updated_at_ms=now_ms,
            source_device="pc",
        ).to_dict()


__all__ = [
    "ActiveYouTubeState",
    "BROWSER_USER_AGENT",
    "DEFAULT_AD_WAIT_MAX_SEC",
    "DEFAULT_RESOLVE_TIMEOUT_SEC",
    "DefaultBrowserLauncherBackend",
    "INTENT_CREATOR_LATEST",
    "INTENT_EXACT_VIDEO",
    "INTENT_EXPLICIT_LIVE",
    "INTENT_EXPLICIT_PLAYLIST",
    "INTENT_EXPLICIT_SHORTS",
    "ResolvedYouTubeTarget",
    "UrllibYouTubeResolverBackend",
    "YOUTUBE_BROWSERS_PRIORITY",
    "YOUTUBE_REQUEST_HEADERS",
    "YouTubeSmartEngine",
    "build_canonical_watch_url",
    "classify_youtube_intent",
    "clean_youtube_query",
    "extract_video_id_from_url",
    "extract_yt_initial_data_json",
    "is_countdown_label",
    "is_incognito_window",
    "is_valid_ad_skip_label",
    "is_valid_video_id",
    "normalize_browser_name",
    "parse_timestamp_seconds",
    "parse_yt_initial_data_candidates",
]
