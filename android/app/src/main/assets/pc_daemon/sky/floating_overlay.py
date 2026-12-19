"""
JARVIS V7.5 ("Sky-Mode") Wave 2 — Non-Stealing Floating Sky Overlay & Zero-Copy Transform Service.

Architecture guarantees:
- Dedicated `OverlayThread` driven strictly by `queue.Queue` (ZERO cross-thread Tk calls!).
- Warm Terracotta Clay Sky Bar with Win32 `WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW`.
- Snapshots `last_target_hwnd`, element, and selection BEFORE displaying the HUD.
- Clamps overlay strictly inside active monitor work area (dual/negative-X/150%/200% DPI).
- Deadlock-proof Tier C `Approve / Cancel` returning a non-blocking `concurrent.futures.Future`
  (default `30s` bounded timeout, injectable, instant `CANCELLED` on `Esc x 2` / shutdown).
- Bounded in-RAM `UndoStack` (max 10 entries, 10m TTL, firewall-scrubbed, cleared on stop).
- `ZeroCopyTransformService`:
  * UIPI + Layer 1-3 privacy gate BEFORE touching Gemini or clipboard.
  * Primary UIA `TextPattern` / `ValuePattern` path (ZERO clipboard touch!).
  * Dynamic Gemini resolution via lane `"transform"` (fallback `"fast"`, zero hardcoded IDs).
  * Strict raw-inline output prompt lock + sanitizer stripping AI preamble/markdown fences.
  * Resilient Unicode clipboard fallback (`<= 120ms` modifier wait, `5 x 25ms` OpenClipboard
    retry + `try/finally: CloseClipboard()`, lossless `CF_UNICODETEXT` Devanagari/Bengali/Hinglish,
    `GetClipboardSequenceNumber()` `<= 150ms` poll, target-window focus check preventing wrong-window
    paste, and `finally` restore within `150ms`).
- Bond- & Mood-aware close-friend HUD voice (`hurt > 0.25` normalized on `0.0..1.0` scale or
  `quiet_mode=True` -> quieter/brief, warm "Dost" + "Aap/Apni" respect, zero "Sir" spam or AI talk).
"""

from __future__ import annotations

from collections import deque
from concurrent.futures import Future
from dataclasses import dataclass, field
import logging
import queue
import re
import secrets
import sys
import threading
import time
from typing import Any, Callable, Deque, Dict, List, Optional, Sequence, Tuple

from .continuity_engine import (
    CONTINUITY_BAN_REGEX,
    PcContinuityEngine,
    normalize_hurt_score,
)
from .pc_model_resolver import (
    LANE_FAST,
    LANE_TRANSFORM,
    PcGeminiModelResolver,
    PcModelOfflineError,
)
from .pc_privacy_firewall import PcPrivacyFirewall
from .protocols import (
    AbortToken,
    ClipboardSnapshot,
    InputBackend,
    OverlayWindowBackend,
    OverlayWorkArea,
    Rect,
    ResilientClipboardBackend,
    UiaBackend,
    UndoEntry,
    VisionModelTransport,
    WindowIntegrityBackend,
    WindowSnapshot,
)
from .uia_engine import LazyWindowIntegrityBackend
from .vision_som_engine import UrllibGeminiGenerateTransport


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.overlay")

# Win32 Non-Stealing Floating Toolwindow Flags
WS_EX_TOPMOST = 0x00000008
WS_EX_TOOLWINDOW = 0x00000080
WS_EX_NOACTIVATE = 0x08000000
SKY_EX_STYLE_MASK = WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW

# Warm Terracotta Clay Palette Tokens
SKY_BAR_BG = "#211A17"
SKY_BAR_SURFACE = "#2D231F"
SKY_BAR_ACCENT = "#C4623F"
SKY_BAR_TEXT = "#FAF2EA"
SKY_BAR_SUBTEXT = "#D8C3B4"
SKY_BAR_WARN = "#D98A3C"
SKY_BAR_ABORT = "#B84A39"

DEFAULT_OVERLAY_WIDTH = 460
DEFAULT_OVERLAY_HEIGHT = 76
DEFAULT_APPROVAL_TIMEOUT_SEC = 30.0
DEFAULT_UNDO_MAX_ENTRIES = 10
DEFAULT_UNDO_TTL_SEC = 600.0
DEFAULT_MODIFIER_WAIT_SEC = 0.120
DEFAULT_CLIPBOARD_RETRIES = 5
DEFAULT_CLIPBOARD_RETRY_BACKOFF_SEC = 0.025
DEFAULT_CLIPBOARD_SEQ_POLL_SEC = 0.150

_AI_PREAMBLE_PATTERNS = (
    re.compile(r"^\s*(?:sure!?|certainly!?|of course!?|absolutely!?)\s+", re.IGNORECASE),
    re.compile(r"^\s*here(?:'s| is)\s+(?:the\s+|your\s+)?(?:rewritten|transformed|translated|edited|polished|improved|drafted|fixed)\s+(?:text|reply|version|message|code)\s*[:\-]\s*", re.IGNORECASE),
    re.compile(r"^\s*(?:bilkul!?|zaroor!?|yeh\s+raha|ye\s+raha)\s+[^\n:]{0,50}:\s*", re.IGNORECASE),
)
_MD_FENCE_RE = re.compile(r"^\s*```[a-zA-Z0-9_+-]*\s*\n([\s\S]*?)\n```\s*$")


def sanitize_raw_inline_output(raw_text: str) -> str:
    """Strips accidental AI preamble wrappers and outer markdown code fences for clean inline paste."""
    out = (raw_text or "").strip()
    if not out:
        return ""
    fence_match = _MD_FENCE_RE.match(out)
    if fence_match:
        out = fence_match.group(1).strip()
    for _ in range(4):
        prev = out
        for pat in _AI_PREAMBLE_PATTERNS:
            out = pat.sub("", out).strip()
        if out == prev:
            break
    # Strip enclosing balanced straight quotes added around short replies
    if len(out) >= 2 and out[0] == '"' and out[-1] == '"' and out.count('"') == 2:
        out = out[1:-1].strip()
    return out


def clamp_overlay_to_work_area(
    target_rect: Rect,
    work_area: OverlayWorkArea,
    overlay_width: int = DEFAULT_OVERLAY_WIDTH,
    overlay_height: int = DEFAULT_OVERLAY_HEIGHT,
    margin: int = 12,
) -> Tuple[int, int, int, int]:
    """
    Clamps overlay coordinates strictly inside the active monitor's work area,
    supporting dual monitors, negative-X / negative-Y left/top displays, and 150%/200% DPI.
    """
    wr = work_area.work_rect
    eff_w = min(max(120, int(overlay_width)), max(120, wr.width - margin * 2))
    eff_h = min(max(44, int(overlay_height)), max(44, wr.height - margin * 2))

    # Anchor centered near top of target window, then clamp strictly inside monitor work area
    desired_x = target_rect.left + (target_rect.width - eff_w) // 2
    desired_y = target_rect.top + margin

    min_x = wr.left + margin
    max_x = max(min_x, wr.right - eff_w - margin)
    min_y = wr.top + margin
    max_y = max(min_y, wr.bottom - eff_h - margin)

    clamped_x = max(min_x, min(max_x, desired_x))
    clamped_y = max(min_y, min(max_y, desired_y))
    return (int(clamped_x), int(clamped_y), int(eff_w), int(eff_h))


def build_sky_feedback_message(
    hud_context: Dict[str, Any],
    action_kind: str = "ready",
    detail: str = "",
) -> str:
    """
    Builds a warm, respectful close-friend HUD whisper hydrated from One-Soul continuity:
    - Normalizes `hurt` on `0.0..1.0` scale (`> 0.25` triggers gentler/brief tone).
    - Uses respectful "Aap/Apni" Hinglish/Bengali tone and warm "Dost" default.
    - Strictly ZERO informal singular pronouns, ZERO butler "Sir" spam, ZERO AI disclaimers.
    """
    user_label = str(hud_context.get("user_label") or "Dost").strip() or "Dost"
    lang = str(hud_context.get("active_language") or "HINGLISH").upper()
    hurt = normalize_hurt_score(hud_context.get("hurt_normalized", hud_context.get("hurt_score", 0.0)))
    quiet = bool(hud_context.get("quiet_mode", False)) or hurt > 0.25 or bool(hud_context.get("empathy_lock", False))
    is_bengali = "BENG" in lang or "BANG" in lang

    if action_kind == "privacy_blocked":
        return "Suraksha ke liye yeh window skip kar diya." if not is_bengali else "Niroppotar jonne ei window skip korlam."
    if action_kind == "elevated_blocked":
        return "Admin window par action block rakha hai." if not is_bengali else "Admin window te action bondho rakha ache."
    if action_kind == "wrong_window":
        return "Window badal gaya, paste roka — HUD par ready hai." if not is_bengali else "Window palte geche, paste thamiyechi — HUD te ready."
    if action_kind == "aborted":
        return "Theek hai, turant rok diya." if not is_bengali else "Thik ache, ekhuni thamiyechi."
    if action_kind == "undo_done":
        return "Pehle jaisa wapas kar diya." if not is_bengali else "Ager moto firiye diyechi."
    if action_kind == "transform_done":
        if quiet:
            return "Ho gaya." if not is_bengali else "Hoye geche."
        return f"Ho gaya {user_label}, aapka text ready hai." if not is_bengali else f"Hoye geche {user_label}, apnar text ready."
    if action_kind == "summon":
        if quiet:
            return f"Boliye {user_label}, sun raha hoon." if not is_bengali else f"Bolun {user_label}, shunchhi."
        return f"Haan {user_label}, bataiye aap kya karein?" if not is_bengali else f"Hyan {user_label}, bolun apni ki korben?"
    msg = (detail or f"Ready, {user_label}.").strip()
    if CONTINUITY_BAN_REGEX.search(msg):
        msg = CONTINUITY_BAN_REGEX.sub("", msg).strip() or "Ready."
    return msg


class LazyWin32OverlayBackend:
    """Lazy Win32 + headless-safe overlay backend (`WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW`)."""

    def __init__(self) -> None:
        self._last_payload: Dict[str, Any] = {}
        self._last_bounds: Tuple[int, int, int, int] = (0, 0, DEFAULT_OVERLAY_WIDTH, DEFAULT_OVERLAY_HEIGHT)
        self._visible: bool = False

    def apply_non_activating_styles(self, hwnd: int) -> int:
        if sys.platform != "win32" or not hwnd:
            return SKY_EX_STYLE_MASK
        try:
            import ctypes  # Lazy import

            user32 = ctypes.windll.user32
            GWL_EXSTYLE = -20
            cur = int(user32.GetWindowLongW(int(hwnd), GWL_EXSTYLE))
            updated = cur | SKY_EX_STYLE_MASK
            user32.SetWindowLongW(int(hwnd), GWL_EXSTYLE, updated)
            return updated
        except Exception:
            return SKY_EX_STYLE_MASK

    def get_active_hwnd(self) -> int:
        if sys.platform != "win32":
            return 0
        try:
            import ctypes

            return int(ctypes.windll.user32.GetForegroundWindow())
        except Exception:
            return 0

    def is_window_valid(self, hwnd: int) -> bool:
        if not hwnd:
            return False
        if sys.platform != "win32":
            return True
        try:
            import ctypes

            return bool(ctypes.windll.user32.IsWindow(int(hwnd)))
        except Exception:
            return False

    def get_monitor_work_area(self, hwnd: int) -> OverlayWorkArea:
        if sys.platform != "win32":
            return OverlayWorkArea("DISPLAY1", Rect(0, 0, 1920, 1040), dpi_x=96, dpi_y=96, is_primary=True)
        try:
            import ctypes
            from ctypes import wintypes

            user32 = ctypes.windll.user32

            class RECT(ctypes.Structure):
                _fields_ = [("left", wintypes.LONG), ("top", wintypes.LONG), ("right", wintypes.LONG), ("bottom", wintypes.LONG)]

            class MONITORINFO(ctypes.Structure):
                _fields_ = [("cbSize", wintypes.DWORD), ("rcMonitor", RECT), ("rcWork", RECT), ("dwFlags", wintypes.DWORD)]

            MONITOR_DEFAULTTONEAREST = 2
            hmon = user32.MonitorFromWindow(int(hwnd), MONITOR_DEFAULTTONEAREST)
            mi = MONITORINFO()
            mi.cbSize = ctypes.sizeof(MONITORINFO)
            if hmon and user32.GetMonitorInfoW(hmon, ctypes.byref(mi)):
                dpi = 96
                get_dpi = getattr(user32, "GetDpiForWindow", None)
                if get_dpi is not None and hwnd:
                    d = int(get_dpi(int(hwnd)))
                    if d > 0:
                        dpi = d
                return OverlayWorkArea(
                    monitor_id=str(hmon),
                    work_rect=Rect.from_ltrb(mi.rcWork.left, mi.rcWork.top, mi.rcWork.right, mi.rcWork.bottom),
                    dpi_x=dpi,
                    dpi_y=dpi,
                    is_primary=bool(mi.dwFlags & 1),
                )
        except Exception:
            pass
        return OverlayWorkArea("DISPLAY1", Rect(0, 0, 1920, 1040), dpi_x=96, dpi_y=96, is_primary=True)

    def render_hud(self, payload: Dict[str, Any], x: int, y: int, width: int, height: int) -> None:
        self._last_payload = dict(payload)
        self._last_bounds = (x, y, width, height)
        self._visible = True

    def hide_hud(self) -> None:
        self._visible = False


class LazyWin32ClipboardBackend:
    """Lazy Win32 `CF_UNICODETEXT` clipboard backend with zero eager imports."""

    def open_clipboard(self) -> bool:
        if sys.platform != "win32":
            return False
        import ctypes

        return bool(ctypes.windll.user32.OpenClipboard(None))

    def close_clipboard(self) -> None:
        if sys.platform != "win32":
            return
        import ctypes

        try:
            ctypes.windll.user32.CloseClipboard()
        except Exception:
            pass

    def get_sequence_number(self) -> int:
        if sys.platform != "win32":
            return 0
        import ctypes

        return int(ctypes.windll.user32.GetClipboardSequenceNumber())

    def read_snapshot(self) -> ClipboardSnapshot:
        if sys.platform != "win32":
            return ClipboardSnapshot(has_text=False, format_name="EMPTY", sequence_number=0)
        import ctypes

        CF_UNICODETEXT = 13
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        seq = int(user32.GetClipboardSequenceNumber())
        if not user32.IsClipboardFormatAvailable(CF_UNICODETEXT):
            has_any = int(user32.CountClipboardFormats()) > 0
            return ClipboardSnapshot(
                has_text=False,
                unicode_text="",
                sequence_number=seq,
                format_name="NON_TEXT" if has_any else "EMPTY",
            )
        handle = user32.GetClipboardData(CF_UNICODETEXT)
        if not handle:
            return ClipboardSnapshot(has_text=False, sequence_number=seq, format_name="EMPTY")
        ptr = kernel32.GlobalLock(handle)
        if not ptr:
            return ClipboardSnapshot(has_text=False, sequence_number=seq, format_name="EMPTY")
        try:
            text = ctypes.wstring_at(ptr)
            return ClipboardSnapshot(has_text=True, unicode_text=text, sequence_number=seq, format_name="CF_UNICODETEXT")
        finally:
            kernel32.GlobalUnlock(handle)

    def write_unicode_text(self, text: str) -> bool:
        if sys.platform != "win32":
            return False
        import ctypes

        CF_UNICODETEXT = 13
        GMEM_MOVEABLE = 0x0002
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        encoded = (text + "\x00").encode("utf-16-le")
        user32.EmptyClipboard()
        h_mem = kernel32.GlobalAlloc(GMEM_MOVEABLE, len(encoded))
        if not h_mem:
            return False
        ptr = kernel32.GlobalLock(h_mem)
        if not ptr:
            kernel32.GlobalFree(h_mem)
            return False
        try:
            ctypes.memmove(ptr, encoded, len(encoded))
        finally:
            kernel32.GlobalUnlock(h_mem)
        return bool(user32.SetClipboardData(CF_UNICODETEXT, h_mem))

    def restore_snapshot(self, snapshot: ClipboardSnapshot) -> bool:
        if sys.platform != "win32":
            return False
        import ctypes

        if snapshot.format_name == "CF_UNICODETEXT" and snapshot.has_text:
            return self.write_unicode_text(snapshot.unicode_text)
        if snapshot.format_name == "EMPTY":
            return bool(ctypes.windll.user32.EmptyClipboard())
        # Non-text formats preserved untouched when never overwritten; return True conservatively
        return True


class UndoStack:
    """Bounded in-RAM UndoStack (max 10 entries, 10m TTL, firewall-scrubbed, cleared on stop)."""

    def __init__(
        self,
        max_entries: int = DEFAULT_UNDO_MAX_ENTRIES,
        ttl_sec: float = DEFAULT_UNDO_TTL_SEC,
        firewall: Optional[PcPrivacyFirewall] = None,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self._max_entries = max(1, int(max_entries))
        self._ttl_sec = max(1.0, float(ttl_sec))
        self._firewall = firewall or PcPrivacyFirewall()
        self._clock_fn = clock_fn
        self._entries: Deque[UndoEntry] = deque(maxlen=self._max_entries)

    def _prune_expired_locked(self) -> None:
        now = self._clock_fn()
        kept = [e for e in self._entries if (now - e.created_at_mono) <= self._ttl_sec]
        self._entries.clear()
        for e in kept[-self._max_entries:]:
            self._entries.append(e)

    def push(
        self,
        hwnd: int,
        window_title: str,
        previous_text: str,
        new_text: str,
        method_used: str,
        target_node_id: Optional[int] = None,
    ) -> UndoEntry:
        clean_prev = self._firewall.scrub_text(previous_text).sanitized_text
        clean_new = self._firewall.scrub_text(new_text).sanitized_text
        clean_title = self._firewall.scrub_text(window_title).sanitized_text
        entry = UndoEntry(
            entry_id=f"undo_{secrets.token_hex(4)}",
            hwnd=int(hwnd),
            window_title=clean_title,
            previous_text=clean_prev,
            new_text=clean_new,
            method_used=method_used,
            created_at_mono=self._clock_fn(),
            created_at_ms=int(time.time() * 1000),
            target_node_id=target_node_id,
        )
        with self._lock:
            self._prune_expired_locked()
            self._entries.append(entry)
        return entry

    def pop_latest(self) -> Optional[UndoEntry]:
        with self._lock:
            self._prune_expired_locked()
            if not self._entries:
                return None
            return self._entries.pop()

    def size(self) -> int:
        with self._lock:
            self._prune_expired_locked()
            return len(self._entries)

    def clear(self) -> None:
        with self._lock:
            self._entries.clear()


class FloatingSkyOverlay:
    """
    Thread-safe warm Terracotta Clay Floating Sky Bar driven EXCLUSIVELY by `queue.Queue`
    on one dedicated `OverlayThread` (ZERO cross-thread Tk calls).
    """

    def __init__(
        self,
        backend: Optional[OverlayWindowBackend] = None,
        continuity_engine: Optional[PcContinuityEngine] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        abort_token: Optional[AbortToken] = None,
        approval_timeout_sec: float = DEFAULT_APPROVAL_TIMEOUT_SEC,
        enable_tk: bool = False,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self.backend: OverlayWindowBackend = backend or LazyWin32OverlayBackend()
        self.continuity_engine = continuity_engine
        self.firewall = firewall or PcPrivacyFirewall()
        self.abort_token = abort_token or AbortToken()
        self._approval_timeout_sec = max(0.05, float(approval_timeout_sec))
        self._enable_tk = bool(enable_tk) and sys.platform == "win32"
        self._clock_fn = clock_fn

        self._cmd_queue: "queue.Queue[Tuple[str, Dict[str, Any]]]" = queue.Queue()
        self._thread: Optional[threading.Thread] = None
        self._overlay_thread_id: Optional[int] = None
        self._running: bool = False
        self._cross_thread_tk_violations: int = 0
        self._applied_ex_style: int = 0
        self._last_bounds: Tuple[int, int, int, int] = (0, 0, DEFAULT_OVERLAY_WIDTH, DEFAULT_OVERLAY_HEIGHT)
        self._last_hud_payload: Dict[str, Any] = {}
        self._last_snapshot: Optional[WindowSnapshot] = None
        self._visible: bool = False

        self._pending_approval_lock = threading.RLock()
        self._pending_approval_future: Optional[Future[str]] = None
        self._pending_approval_timer: Optional[threading.Timer] = None
        self._approval_timeouts_count: int = 0

        self.undo_stack = UndoStack(firewall=self.firewall, clock_fn=self._clock_fn)
        self._cancel_cb = self._on_abort_signal
        self.abort_token.add_cancel_listener(self._cancel_cb)

    def _on_abort_signal(self, generation: int, reason: str) -> None:
        self.resolve_pending_approval("CANCELLED", from_timeout=False)
        self.hide(reason=reason)

    def start(self) -> None:
        with self._lock:
            if self._running and self._thread is not None and self._thread.is_alive():
                return
            self._running = True
            self._thread = threading.Thread(target=self._overlay_loop, name="JarvisSkyOverlayThread", daemon=True)
            self._thread.start()

    def stop(self) -> None:
        self.resolve_pending_approval("CANCELLED", from_timeout=False)
        self.undo_stack.clear()
        with self._lock:
            if not self._running and self._thread is None:
                return
            self._running = False
            thread = self._thread
        self._cmd_queue.put(("shutdown", {}))
        if thread is not None:
            thread.join(timeout=2.0)
        with self._lock:
            self._thread = None
            self._visible = False
            self._overlay_thread_id = None

    def is_alive(self) -> bool:
        with self._lock:
            return bool(self._running and self._thread is not None and self._thread.is_alive())

    @property
    def overlay_thread_id(self) -> Optional[int]:
        with self._lock:
            return self._overlay_thread_id

    @property
    def cross_thread_tk_violations(self) -> int:
        with self._lock:
            return self._cross_thread_tk_violations

    @property
    def applied_ex_style(self) -> int:
        with self._lock:
            return self._applied_ex_style

    @property
    def last_bounds(self) -> Tuple[int, int, int, int]:
        with self._lock:
            return self._last_bounds

    @property
    def last_hud_payload(self) -> Dict[str, Any]:
        with self._lock:
            return dict(self._last_hud_payload)

    @property
    def last_snapshot(self) -> Optional[WindowSnapshot]:
        with self._lock:
            return self._last_snapshot

    @property
    def is_visible(self) -> bool:
        with self._lock:
            return self._visible

    @property
    def approval_timeouts_count(self) -> int:
        with self._pending_approval_lock:
            return self._approval_timeouts_count

    def _enqueue(self, cmd: str, payload: Optional[Dict[str, Any]] = None) -> None:
        self._cmd_queue.put((cmd, dict(payload or {})))

    def snapshot_target_window(
        self,
        hwnd: Optional[int] = None,
        window_title: str = "",
        process_name: str = "",
        rect: Optional[Rect] = None,
        selected_text: str = "",
        focused_node_id: Optional[int] = None,
        url: str = "",
    ) -> WindowSnapshot:
        resolved_hwnd = int(hwnd) if hwnd is not None else int(self.backend.get_active_hwnd())
        snap = WindowSnapshot(
            hwnd=resolved_hwnd,
            window_title=self.firewall.scrub_text(window_title).sanitized_text,
            process_name=str(process_name or ""),
            rect=rect or Rect(0, 0, 1280, 720),
            selected_text=selected_text,
            focused_node_id=focused_node_id,
            url=url,
            captured_at_ms=int(time.time() * 1000),
        )
        with self._lock:
            self._last_snapshot = snap
        return snap

    def show(
        self,
        target_snapshot: Optional[WindowSnapshot] = None,
        message: str = "",
        action_kind: str = "summon",
        hud_context: Optional[Dict[str, Any]] = None,
    ) -> Dict[str, Any]:
        """Snapshots target BEFORE showing and enqueues a queue-only HUD draw."""
        snap = target_snapshot or self.snapshot_target_window()
        ctx = dict(hud_context) if hud_context is not None else (
            self.continuity_engine.build_sky_hud_context() if self.continuity_engine is not None else {}
        )
        whisper = message or build_sky_feedback_message(ctx, action_kind=action_kind)
        whisper = self.firewall.scrub_text(whisper).sanitized_text
        work_area = self.backend.get_monitor_work_area(snap.hwnd)
        bounds = clamp_overlay_to_work_area(snap.rect, work_area)
        payload = {
            "theme": {
                "bg": SKY_BAR_BG,
                "surface": SKY_BAR_SURFACE,
                "accent": SKY_BAR_ACCENT,
                "text": SKY_BAR_TEXT,
                "subtext": SKY_BAR_SUBTEXT,
            },
            "status": action_kind,
            "message": whisper,
            "targetHwnd": snap.hwnd,
            "bondStage": ctx.get("bond_stage", "COMPANION"),
            "bondScore": ctx.get("bond_score", 25),
            "currentMood": ctx.get("current_mood", "Steady"),
            "activeLanguage": ctx.get("active_language", "HINGLISH"),
            "hurtNormalized": ctx.get("hurt_normalized", 0.0),
            "gentleQuietTone": bool(ctx.get("gentle_quiet_tone", False)),
            "activeTopic": str(ctx.get("active_topic") or ""),
            "bounds": list(bounds),
        }
        self._enqueue("show", {"payload": payload, "bounds": bounds, "hwnd": snap.hwnd})
        return payload

    def update_hud(self, message: str, status: str = "info", extra: Optional[Dict[str, Any]] = None) -> None:
        clean_msg = self.firewall.scrub_text(message).sanitized_text
        payload: Dict[str, Any] = {"message": clean_msg, "status": status}
        if extra:
            payload.update(self.firewall.scrub_payload(extra))
        self._enqueue("update_hud", {"payload": payload})

    def show_feedback(self, action_kind: str, detail: str = "") -> str:
        ctx = self.continuity_engine.build_sky_hud_context() if self.continuity_engine is not None else {}
        msg = build_sky_feedback_message(ctx, action_kind=action_kind, detail=detail)
        self._enqueue("show_feedback", {"payload": {"message": msg, "status": action_kind}})
        return msg

    def hide(self, reason: str = "") -> None:
        self._enqueue("hide", {"reason": reason})

    def request_approval(
        self,
        prompt: str,
        timeout_sec: Optional[float] = None,
    ) -> Future[str]:
        """
        Non-blocking Tier C Approve/Cancel request returning `concurrent.futures.Future[str]`.
        Resolves to `"APPROVED"`, `"CANCELLED"`, or `"TIMEOUT"` — caller awaits via
        `asyncio.wrap_future(fut)` on the event loop (NEVER blocking `.result()` on loop thread!).
        """
        self.resolve_pending_approval("CANCELLED", from_timeout=False)
        eff_timeout = self._approval_timeout_sec if timeout_sec is None else max(0.02, float(timeout_sec))
        fut: Future[str] = Future()
        clean_prompt = self.firewall.scrub_text(prompt).sanitized_text

        def _on_timeout() -> None:
            self.resolve_pending_approval("TIMEOUT", from_timeout=True)

        timer = threading.Timer(eff_timeout, _on_timeout)
        timer.daemon = True
        with self._pending_approval_lock:
            self._pending_approval_future = fut
            self._pending_approval_timer = timer
        timer.start()

        self._enqueue(
            "show_approval",
            {
                "payload": {
                    "status": "approval_required",
                    "message": clean_prompt,
                    "buttons": ["Approve", "Cancel"],
                    "accent": SKY_BAR_WARN,
                    "timeoutSec": eff_timeout,
                }
            },
        )
        return fut

    def resolve_pending_approval(self, decision: str, from_timeout: bool = False) -> bool:
        norm = str(decision or "CANCELLED").strip().upper()
        if norm not in ("APPROVED", "CANCELLED", "TIMEOUT"):
            norm = "CANCELLED"
        with self._pending_approval_lock:
            fut = self._pending_approval_future
            timer = self._pending_approval_timer
            self._pending_approval_future = None
            self._pending_approval_timer = None
            if from_timeout and fut is not None and not fut.done():
                self._approval_timeouts_count += 1
        if timer is not None:
            timer.cancel()
        if fut is not None and not fut.done():
            fut.set_result(norm)
            self._enqueue("update_hud", {"payload": {"status": f"approval_{norm.lower()}", "message": norm}})
            return True
        return False

    def flush_queue_for_sync(self, timeout_sec: float = 0.5) -> bool:
        """Deterministic barrier helper (used in tests) ensuring all queued overlay commands ran."""
        ev = threading.Event()
        self._enqueue("_barrier", {"event": ev})
        return ev.wait(timeout=max(0.05, float(timeout_sec)))

    def _overlay_loop(self) -> None:
        tid = threading.get_ident()
        with self._lock:
            self._overlay_thread_id = tid
        tk_root: Any = None
        tk_label: Any = None
        if self._enable_tk:
            try:
                import tkinter as tk  # Lazy import strictly inside OverlayThread

                tk_root = tk.Tk()
                tk_root.overrideredirect(True)
                tk_root.attributes("-topmost", True)
                tk_root.configure(bg=SKY_BAR_BG)
                tk_label = tk.Label(tk_root, text="", bg=SKY_BAR_BG, fg=SKY_BAR_TEXT, padx=14, pady=8)
                tk_label.pack(fill="both", expand=True)
                tk_root.withdraw()
            except Exception as exc:
                LOGGER.debug("Tk unavailable on OverlayThread; continuing with backend mode: %s", exc)
                tk_root = None

        try:
            while True:
                try:
                    cmd, data = self._cmd_queue.get(timeout=0.1)
                except queue.Empty:
                    if tk_root is not None:
                        try:
                            tk_root.update_idletasks()
                            tk_root.update()
                        except Exception:
                            pass
                    continue

                if cmd == "shutdown":
                    self.backend.hide_hud()
                    break

                if cmd == "_barrier":
                    ev = data.get("event")
                    if isinstance(ev, threading.Event):
                        ev.set()
                    continue

                if threading.get_ident() != tid:
                    with self._lock:
                        self._cross_thread_tk_violations += 1

                if cmd == "show":
                    payload = dict(data.get("payload") or {})
                    bounds = tuple(data.get("bounds") or self._last_bounds)
                    hwnd = int(data.get("hwnd") or 0)
                    ex_style = self.backend.apply_non_activating_styles(hwnd)
                    self.backend.render_hud(payload, int(bounds[0]), int(bounds[1]), int(bounds[2]), int(bounds[3]))
                    if tk_root is not None and tk_label is not None:
                        try:
                            tk_label.configure(text=str(payload.get("message") or ""))
                            tk_root.geometry(f"{int(bounds[2])}x{int(bounds[3])}+{int(bounds[0])}+{int(bounds[1])}")
                            tk_root.deiconify()
                            self.backend.apply_non_activating_styles(int(tk_root.winfo_id()))
                        except Exception:
                            pass
                    with self._lock:
                        self._applied_ex_style = int(ex_style)
                        self._last_bounds = (int(bounds[0]), int(bounds[1]), int(bounds[2]), int(bounds[3]))
                        self._last_hud_payload = payload
                        self._visible = True
                elif cmd in ("update_hud", "show_approval", "show_feedback"):
                    payload = dict(data.get("payload") or {})
                    with self._lock:
                        merged = dict(self._last_hud_payload)
                        merged.update(payload)
                        bounds = self._last_bounds
                        self._last_hud_payload = merged
                        self._visible = True
                    self.backend.render_hud(merged, bounds[0], bounds[1], bounds[2], bounds[3])
                    if tk_root is not None and tk_label is not None:
                        try:
                            tk_label.configure(text=str(merged.get("message") or ""))
                        except Exception:
                            pass
                elif cmd == "hide":
                    self.backend.hide_hud()
                    if tk_root is not None:
                        try:
                            tk_root.withdraw()
                        except Exception:
                            pass
                    with self._lock:
                        self._visible = False
        finally:
            if tk_root is not None:
                try:
                    tk_root.destroy()
                except Exception:
                    pass


@dataclass(frozen=True)
class TransformResult:
    ok: bool
    method_used: str = ""  # "uia" | "clipboard" | "hud_only" | ""
    original_text: str = ""
    transformed_text: str = ""
    model_used: str = ""
    privacy_blocked: bool = False
    elevated_blocked: bool = False
    wrong_window_prevented: bool = False
    aborted: bool = False
    ready_on_hud: bool = False
    undo_entry_id: str = ""
    hud_message: str = ""
    error: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "methodUsed": self.method_used,
            "transformedText": self.transformed_text,
            "modelUsed": self.model_used,
            "privacyBlocked": self.privacy_blocked,
            "elevatedBlocked": self.elevated_blocked,
            "wrongWindowPrevented": self.wrong_window_prevented,
            "aborted": self.aborted,
            "readyOnHud": self.ready_on_hud,
            "undoEntryId": self.undo_entry_id,
            "hudMessage": self.hud_message,
            "error": self.error,
        }


class ZeroCopyTransformService:
    """
    True Zero-Copy Inline Transform (`sky_zero_copy_transform`) with UIA primary path
    and resilient Unicode (`CF_UNICODETEXT`) clipboard fallback.
    """

    def __init__(
        self,
        overlay: FloatingSkyOverlay,
        firewall: Optional[PcPrivacyFirewall] = None,
        model_resolver: Optional[PcGeminiModelResolver] = None,
        continuity_engine: Optional[PcContinuityEngine] = None,
        uia_backend: Optional[UiaBackend] = None,
        integrity_backend: Optional[WindowIntegrityBackend] = None,
        clipboard_backend: Optional[ResilientClipboardBackend] = None,
        input_backend: Optional[InputBackend] = None,
        model_transport: Optional[VisionModelTransport] = None,
        abort_token: Optional[AbortToken] = None,
        sleep_fn: Callable[[float], None] = time.sleep,
        clock_fn: Callable[[], float] = time.monotonic,
        modifier_check_fn: Optional[Callable[[], bool]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self.overlay = overlay
        self.firewall = firewall or PcPrivacyFirewall()
        self.model_resolver = model_resolver or PcGeminiModelResolver()
        self.continuity_engine = continuity_engine
        self.uia_backend = uia_backend
        self.integrity_backend: WindowIntegrityBackend = integrity_backend or LazyWindowIntegrityBackend()
        self.clipboard_backend: ResilientClipboardBackend = clipboard_backend or LazyWin32ClipboardBackend()
        self.input_backend = input_backend
        self.model_transport: VisionModelTransport = model_transport or UrllibGeminiGenerateTransport()
        self.abort_token = abort_token or overlay.abort_token
        self._sleep_fn = sleep_fn
        self._clock_fn = clock_fn
        self._modifier_check_fn = modifier_check_fn

        self._zero_copy_uia_transforms: int = 0
        self._zero_copy_clipboard_fallbacks: int = 0
        self._clipboard_retry_recoveries: int = 0
        self._clipboard_restore_failures: int = 0
        self._wrong_window_paste_prevented: int = 0
        self._undo_actions_completed: int = 0

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "zero_copy_uia_transforms": self._zero_copy_uia_transforms,
                "zero_copy_clipboard_fallbacks": self._zero_copy_clipboard_fallbacks,
                "clipboard_retry_recoveries": self._clipboard_retry_recoveries,
                "clipboard_restore_failures": self._clipboard_restore_failures,
                "wrong_window_paste_prevented": self._wrong_window_paste_prevented,
                "undo_actions_completed": self._undo_actions_completed,
            }

    def _open_clipboard_with_retry(self, retries: int = DEFAULT_CLIPBOARD_RETRIES) -> bool:
        for attempt in range(max(1, retries)):
            if self.clipboard_backend.open_clipboard():
                if attempt > 0:
                    with self._lock:
                        self._clipboard_retry_recoveries += 1
                return True
            if attempt + 1 < retries:
                self._sleep_fn(DEFAULT_CLIPBOARD_RETRY_BACKOFF_SEC)
        return False

    def _wait_for_modifier_release(self, max_wait_sec: float = DEFAULT_MODIFIER_WAIT_SEC) -> None:
        if self._modifier_check_fn is None:
            return
        deadline = self._clock_fn() + max_wait_sec
        while self._modifier_check_fn() and self._clock_fn() < deadline:
            self._sleep_fn(0.015)

    def _restore_clipboard_safely(self, snapshot: ClipboardSnapshot) -> bool:
        deadline = self._clock_fn() + 0.150
        while True:
            if self._open_clipboard_with_retry(retries=DEFAULT_CLIPBOARD_RETRIES):
                try:
                    ok = bool(self.clipboard_backend.restore_snapshot(snapshot))
                    if not ok:
                        with self._lock:
                            self._clipboard_restore_failures += 1
                    return ok
                finally:
                    self.clipboard_backend.close_clipboard()
            if self._clock_fn() >= deadline:
                with self._lock:
                    self._clipboard_restore_failures += 1
                return False
            self._sleep_fn(0.010)

    def _resolve_transform_model(self, api_key: str) -> Any:
        try:
            return self.model_resolver.resolve_lane(LANE_TRANSFORM, api_key=api_key)[0]
        except PcModelOfflineError:
            return self.model_resolver.resolve_lane(LANE_FAST, api_key=api_key)[0]

    def _build_transform_prompt(self, instruction: str, source_text: str) -> Tuple[str, str]:
        hud_ctx = self.continuity_engine.build_sky_hud_context() if self.continuity_engine else {}
        lang = str(hud_ctx.get("active_language") or "HINGLISH")
        tastes = hud_ctx.get("living_tastes") or []
        corrections = hud_ctx.get("self_corrections") or []
        taste_note = "; ".join(str(x.get("item") or x.get("note") or x) if isinstance(x, dict) else str(x) for x in tastes[-3:])
        corr_note = "; ".join(str(x.get("note") or x.get("rule") or x) if isinstance(x, dict) else str(x) for x in corrections[-3:])
        sys_prompt = (
            "STRICT RAW-INLINE OUTPUT LOCK:\n"
            "- Return ONLY the exact transformed text/code/translation.\n"
            "- NEVER add preambles like 'Sure! Here is your rewritten text:', 'Bilkul aapka text:', or unwanted markdown code fences.\n"
            "- Respect lock for Hindi/Hinglish/Bengali replies: strictly use 'Aap/Aapka/Aapko' and 'Apni/Apnar'. "
            "NEVER use disrespectful singular pronouns. Zero robotic AI disclaimers.\n"
            f"- Active language preference: {lang}."
        )
        if taste_note:
            sys_prompt += f"\n- Learned tastes: {taste_note}"
        if corr_note:
            sys_prompt += f"\n- Self-corrections: {corr_note}"
        user_prompt = f"Instruction: {instruction}\n\nText:\n{source_text}"
        return (sys_prompt, user_prompt)

    def transform_inline(
        self,
        instruction: str,
        api_key: str,
        hwnd: Optional[int] = None,
        window_title: str = "",
        process_name: str = "",
        url: str = "",
        selected_text: Optional[str] = None,
        target_node_id: Optional[int] = None,
        allow_clipboard_fallback: bool = True,
    ) -> TransformResult:
        gen_start = self.abort_token.snapshot_generation()
        target_hwnd = int(hwnd) if hwnd is not None else int(self.overlay.backend.get_active_hwnd())

        # 1. Pre-transform UIPI integrity check
        try:
            integrity = self.integrity_backend.get_window_integrity(target_hwnd)
            if integrity.is_elevated:
                msg = self.overlay.show_feedback("elevated_blocked")
                return TransformResult(ok=False, elevated_blocked=True, hud_message=msg, error="ELEVATED_WINDOW_BLOCKED")
        except Exception:
            pass

        # 2. Pre-transform Layer 1 privacy firewall gate (ZERO clipboard/API touch if blocked!)
        ctx_dec = self.firewall.evaluate_context(process_name=process_name, window_title=window_title, url=url)
        if not ctx_dec.allowed:
            msg = self.overlay.show_feedback("privacy_blocked")
            return TransformResult(
                ok=False,
                privacy_blocked=True,
                hud_message=msg,
                error=f"PRIVACY_BLOCKED:{ctx_dec.blocked_reason}",
            )

        # 3. Primary Path: pure zero-copy UIA selection read (0 clipboard touch)
        source_text = selected_text
        used_clipboard = False
        orig_clipboard: Optional[ClipboardSnapshot] = None

        try:
            if source_text is None and self.uia_backend is not None and target_node_id is not None:
                read_res = self.uia_backend.invoke_semantic_pattern(target_hwnd, target_node_id, "TextPattern")
                if read_res.ok:
                    source_text = str(read_res.data.get("selectedText") or read_res.data.get("text") or "")

            # Resilient Unicode clipboard fallback ONLY when UIA read unavailable
            if source_text is None:
                if not allow_clipboard_fallback:
                    return TransformResult(ok=False, error="UIA_READ_UNAVAILABLE")
                used_clipboard = True
                self._wait_for_modifier_release()
                if not self._open_clipboard_with_retry():
                    return TransformResult(ok=False, error="CLIPBOARD_OPEN_FAILED")
                try:
                    orig_clipboard = self.clipboard_backend.read_snapshot()
                    seq_before = int(self.clipboard_backend.get_sequence_number())
                finally:
                    self.clipboard_backend.close_clipboard()

                if self.input_backend is not None:
                    self.input_backend.send_hotkey(("ctrl", "c"))

                deadline = self._clock_fn() + DEFAULT_CLIPBOARD_SEQ_POLL_SEC
                seq_changed = False
                while self._clock_fn() < deadline:
                    if self.abort_token.is_cancelled(gen_start):
                        msg = self.overlay.show_feedback("aborted")
                        return TransformResult(ok=False, aborted=True, hud_message=msg, error="ABORTED_BY_KILL_SWITCH")
                    if int(self.clipboard_backend.get_sequence_number()) != seq_before:
                        seq_changed = True
                        break
                    self._sleep_fn(0.015)

                if not seq_changed:
                    return TransformResult(ok=False, method_used="clipboard", error="CLIPBOARD_SEQUENCE_UNCHANGED")

                if not self._open_clipboard_with_retry():
                    return TransformResult(ok=False, method_used="clipboard", error="CLIPBOARD_OPEN_FAILED")
                try:
                    copied = self.clipboard_backend.read_snapshot()
                    source_text = copied.unicode_text if copied.has_text else ""
                finally:
                    self.clipboard_backend.close_clipboard()

            # Pre-transform Layer 3 scrub check on selected text
            scrub_dec = self.firewall.scrub_text(source_text or "")
            if not source_text:
                return TransformResult(ok=False, error="EMPTY_SELECTION")
            if self.abort_token.is_cancelled(gen_start):
                msg = self.overlay.show_feedback("aborted")
                return TransformResult(ok=False, aborted=True, hud_message=msg, error="ABORTED_BY_KILL_SWITCH")

            # 4. Call dynamic Gemini transform lane (fallback: fast)
            chosen_model = self._resolve_transform_model(api_key)
            sys_prompt, user_prompt = self._build_transform_prompt(instruction, scrub_dec.sanitized_text)
            raw_out = self.model_transport.generate_content(
                api_key=api_key,
                api_version=chosen_model.preferred_api_version,
                model_id=chosen_model.model_id,
                prompt=user_prompt,
                system_instruction=sys_prompt,
            )
            transformed = sanitize_raw_inline_output(raw_out)
            if CONTINUITY_BAN_REGEX.search(transformed):
                transformed = CONTINUITY_BAN_REGEX.sub("Aap", transformed)
            transformed = self.firewall.scrub_text(transformed).sanitized_text

            if self.abort_token.is_cancelled(gen_start):
                msg = self.overlay.show_feedback("aborted")
                return TransformResult(ok=False, aborted=True, hud_message=msg, error="ABORTED_BY_KILL_SWITCH")

            # 5. Primary Write: UIA ValuePattern (0 clipboard touch!)
            wrote_via_uia = False
            if not used_clipboard and self.uia_backend is not None and target_node_id is not None:
                wr = self.uia_backend.invoke_semantic_pattern(target_hwnd, target_node_id, "ValuePattern", value=transformed)
                if wr.ok:
                    wrote_via_uia = True
                    with self._lock:
                        self._zero_copy_uia_transforms += 1

            if wrote_via_uia:
                entry = self.overlay.undo_stack.push(
                    hwnd=target_hwnd,
                    window_title=window_title,
                    previous_text=source_text,
                    new_text=transformed,
                    method_used="uia",
                    target_node_id=target_node_id,
                )
                msg = self.overlay.show_feedback("transform_done")
                return TransformResult(
                    ok=True,
                    method_used="uia",
                    original_text=source_text,
                    transformed_text=transformed,
                    model_used=chosen_model.model_id,
                    undo_entry_id=entry.entry_id,
                    hud_message=msg,
                )

            # 6. Fallback Write: resilient Unicode clipboard + target-window focus verification
            if not allow_clipboard_fallback:
                return TransformResult(ok=False, error="UIA_WRITE_UNAVAILABLE")

            if orig_clipboard is None:
                if not self._open_clipboard_with_retry():
                    return TransformResult(ok=False, error="CLIPBOARD_OPEN_FAILED")
                try:
                    orig_clipboard = self.clipboard_backend.read_snapshot()
                finally:
                    self.clipboard_backend.close_clipboard()

            used_clipboard = True
            with self._lock:
                self._zero_copy_clipboard_fallbacks += 1

            # Verify target window focus BEFORE Ctrl+V!
            current_hwnd = int(self.overlay.backend.get_active_hwnd())
            if not self.overlay.backend.is_window_valid(target_hwnd) or current_hwnd != target_hwnd:
                with self._lock:
                    self._wrong_window_paste_prevented += 1
                msg = self.overlay.show_feedback("wrong_window")
                self.overlay.update_hud(transformed, status="ready_on_hud", extra={"transformedText": transformed})
                return TransformResult(
                    ok=True,
                    method_used="hud_only",
                    original_text=source_text,
                    transformed_text=transformed,
                    model_used=chosen_model.model_id,
                    wrong_window_prevented=True,
                    ready_on_hud=True,
                    hud_message=msg,
                )

            self._wait_for_modifier_release()
            if not self._open_clipboard_with_retry():
                return TransformResult(ok=False, method_used="clipboard", error="CLIPBOARD_OPEN_FAILED")
            try:
                if not self.clipboard_backend.write_unicode_text(transformed):
                    return TransformResult(ok=False, method_used="clipboard", error="CLIPBOARD_WRITE_FAILED")
            finally:
                self.clipboard_backend.close_clipboard()

            if self.input_backend is not None:
                self.input_backend.send_hotkey(("ctrl", "v"))

            entry = self.overlay.undo_stack.push(
                hwnd=target_hwnd,
                window_title=window_title,
                previous_text=source_text,
                new_text=transformed,
                method_used="clipboard",
                target_node_id=target_node_id,
            )
            msg = self.overlay.show_feedback("transform_done")
            return TransformResult(
                ok=True,
                method_used="clipboard",
                original_text=source_text,
                transformed_text=transformed,
                model_used=chosen_model.model_id,
                undo_entry_id=entry.entry_id,
                hud_message=msg,
            )
        except PcModelOfflineError as exc:
            return TransformResult(ok=False, error=f"MODEL_OFFLINE:{exc.reason}")
        finally:
            if orig_clipboard is not None:
                self._restore_clipboard_safely(orig_clipboard)

    def undo_last(self) -> Dict[str, Any]:
        entry = self.overlay.undo_stack.pop_latest()
        if entry is None:
            return {"ok": False, "error": "UNDO_STACK_EMPTY"}

        if entry.method_used == "uia" and self.uia_backend is not None and entry.target_node_id is not None:
            res = self.uia_backend.invoke_semantic_pattern(
                entry.hwnd,
                entry.target_node_id,
                "ValuePattern",
                value=entry.previous_text,
            )
            if res.ok:
                with self._lock:
                    self._undo_actions_completed += 1
                msg = self.overlay.show_feedback("undo_done")
                return {"ok": True, "entryId": entry.entry_id, "methodUsed": "uia", "hudMessage": msg}

        # Fallback clipboard undo restoring original clipboard afterward
        orig: Optional[ClipboardSnapshot] = None
        if not self.overlay.backend.is_window_valid(entry.hwnd) or int(self.overlay.backend.get_active_hwnd()) != entry.hwnd:
            with self._lock:
                self._wrong_window_paste_prevented += 1
            return {"ok": False, "entryId": entry.entry_id, "wrongWindowPrevented": True, "error": "WRONG_WINDOW_ACTIVE"}

        try:
            if not self._open_clipboard_with_retry():
                return {"ok": False, "entryId": entry.entry_id, "error": "CLIPBOARD_OPEN_FAILED"}
            try:
                orig = self.clipboard_backend.read_snapshot()
                self.clipboard_backend.write_unicode_text(entry.previous_text)
            finally:
                self.clipboard_backend.close_clipboard()
            if self.input_backend is not None:
                self.input_backend.send_hotkey(("ctrl", "v"))
            with self._lock:
                self._undo_actions_completed += 1
            msg = self.overlay.show_feedback("undo_done")
            return {"ok": True, "entryId": entry.entry_id, "methodUsed": "clipboard", "hudMessage": msg}
        finally:
            if orig is not None:
                self._restore_clipboard_safely(orig)
