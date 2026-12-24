"""
JARVIS V6 Ultimate — Windows PC Push-to-Talk (PTT) Floating Pill (`ptt_overlay.py`).

Implements Confirmed User Decision 3:
- Default hotkey: `Ctrl+Space` supporting BOTH:
  * **Hold-to-Talk**: hold `Ctrl+Space` >= 260ms -> active while held, releases cleanly on key-up.
  * **Tap-to-Toggle**: quick tap (< 260ms) -> latches active until next tap or `Escape`.
- **Fullscreen Auto-Hide**: automatically hides the floating pill when a fullscreen game, video,
  or active video/voice call window occupies the monitor, restoring cleanly on exit.
- **One-Soul Sync**: reflects the Android-synced `LanguageMode`, active register (`Hinglish`,
  `Banglish`, `English`), and companion mood state directly on the pill state.
- **Headless CI Safe**: uses an injectable `PttPlatformAdapter` so Windows CI runs without
  creating any blocking Tk/Win32 GUI window.
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass, field
import logging
import sys
import threading
import time
from typing import Callable, Deque, Dict, List, Optional, Protocol, Tuple

try:
    from bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - imported as package pc_daemon.ptt_overlay
    from .bridge_security import attach_secret_redaction_filter, redact_secrets

LOGGER = logging.getLogger("jarvis.pc_daemon.ptt_overlay")
attach_secret_redaction_filter(LOGGER)

MAX_TRANSITION_HISTORY = 32
HOLD_THRESHOLD_SEC = 0.26
FULLSCREEN_CALL_KEYWORDS = (
    "zoom meeting",
    "microsoft teams",
    "google meet",
    "discord",
    "obs studio",
    "valorant",
    "counter-strike",
    "cyberpunk",
    "vlc media player",
    "netflix",
    "youtube - fullscreen",
)


@dataclass(frozen=True)
class ForegroundWindowInfo:
    title: str
    process_name: str
    is_fullscreen: bool = False
    monitor_bounds: Tuple[int, int, int, int] = (0, 0, 1920, 1080)


class PttPlatformAdapter(Protocol):
    """Injectable OS adapter for foreground fullscreen detection and optional UI rendering."""

    def get_foreground_window(self) -> ForegroundWindowInfo:
        ...

    def render_pill_state(self, state: Dict[str, object]) -> None:
        ...


class DefaultPttPlatformAdapter:
    """Best-effort Win32 fullscreen detector; safe no-op renderer in headless environments."""

    def get_foreground_window(self) -> ForegroundWindowInfo:
        if sys.platform != "win32":
            return ForegroundWindowInfo(title="", process_name="", is_fullscreen=False)
        try:
            import ctypes
            from ctypes import wintypes

            user32 = ctypes.windll.user32
            hwnd = user32.GetForegroundWindow()
            if not hwnd:
                return ForegroundWindowInfo(title="", process_name="", is_fullscreen=False)
            length = user32.GetWindowTextLengthW(hwnd)
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            title = buf.value or ""

            rect = wintypes.RECT()
            user32.GetWindowRect(hwnd, ctypes.byref(rect))
            screen_w = int(user32.GetSystemMetrics(0))
            screen_h = int(user32.GetSystemMetrics(1))
            is_fs = (
                rect.left <= 0
                and rect.top <= 0
                and (rect.right - rect.left) >= screen_w
                and (rect.bottom - rect.top) >= screen_h
            )
            return ForegroundWindowInfo(
                title=title,
                process_name="",
                is_fullscreen=is_fs,
                monitor_bounds=(rect.left, rect.top, rect.right, rect.bottom),
            )
        except Exception as exc:
            LOGGER.debug("Foreground fullscreen check fallback: %s", redact_secrets(exc))
            return ForegroundWindowInfo(title="", process_name="", is_fullscreen=False)

    def render_pill_state(self, state: Dict[str, object]) -> None:
        LOGGER.debug("PTT pill state update: %s", state)


@dataclass
class PttPillSnapshot:
    hotkey: str = "Ctrl+Space"
    listening: bool = False
    trigger_mode: str = "IDLE"  # IDLE | HOLD | TOGGLE
    visible: bool = True
    hidden_reason: str = ""
    language_mode: str = "auto"
    active_register: str = "HINGLISH"
    mood_label: str = "Steady"
    last_transition_ms: int = 0

    def to_dict(self) -> Dict[str, object]:
        return {
            "hotkey": self.hotkey,
            "listening": self.listening,
            "triggerMode": self.trigger_mode,
            "visible": self.visible,
            "hiddenReason": self.hidden_reason,
            "languageMode": self.language_mode,
            "activeRegister": self.active_register,
            "moodLabel": self.mood_label,
            "lastTransitionMs": self.last_transition_ms,
        }


class PttOverlayController:
    """
    Deterministic Push-to-Talk floating pill controller implementing `Ctrl+Space`
    hold-to-talk + tap-to-toggle dual semantics and fullscreen/call auto-hide.
    """

    def __init__(
        self,
        hotkey: str = "Ctrl+Space",
        hold_threshold_sec: float = HOLD_THRESHOLD_SEC,
        adapter: Optional[PttPlatformAdapter] = None,
        on_listening_changed: Optional[Callable[[bool, str], None]] = None,
    ) -> None:
        self.hotkey = hotkey
        self.hold_threshold_sec = max(0.05, float(hold_threshold_sec))
        self.adapter: PttPlatformAdapter = adapter or DefaultPttPlatformAdapter()
        self._on_listening_changed = on_listening_changed
        self._lock = threading.RLock()
        self._key_down_ts: Optional[float] = None
        self._was_latched_before_down: bool = False
        self._snapshot = PttPillSnapshot(hotkey=hotkey)
        self._running: bool = False
        self._stop_event: threading.Event = threading.Event()
        self._history: Deque[Dict[str, object]] = deque(maxlen=MAX_TRANSITION_HISTORY)

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def start(self) -> None:
        """Idempotent lifecycle start."""
        with self._lock:
            self._running = True

    def stop(self) -> None:
        """Idempotent lifecycle stop cancelling any active PTT session."""
        with self._lock:
            self._running = False
        self.cancel_listening(reason="daemon_stop")

    def _record_transition_locked(self, event: str) -> None:
        self._history.append(
            {
                "event": event,
                "listening": self._snapshot.listening,
                "triggerMode": self._snapshot.trigger_mode,
                "visible": self._snapshot.visible,
                "hiddenReason": self._snapshot.hidden_reason,
            }
        )

    def stats(self) -> Dict[str, object]:
        with self._lock:
            return {
                "running": self._running,
                "listening": self._snapshot.listening,
                "triggerMode": self._snapshot.trigger_mode,
                "visible": self._snapshot.visible,
                "hiddenReason": self._snapshot.hidden_reason,
                "historyCount": len(self._history),
            }

    @property
    def snapshot(self) -> PttPillSnapshot:
        with self._lock:
            return PttPillSnapshot(**self._snapshot.__dict__)

    def apply_one_soul_state(
        self,
        language_mode: Optional[str] = None,
        active_register: Optional[str] = None,
        mood_label: Optional[str] = None,
    ) -> PttPillSnapshot:
        with self._lock:
            if language_mode:
                self._snapshot.language_mode = str(language_mode)
            if active_register:
                self._snapshot.active_register = str(active_register)
            if mood_label:
                self._snapshot.mood_label = str(mood_label)
            self._record_transition_locked("one_soul_update")
            snap = PttPillSnapshot(**self._snapshot.__dict__)
        self.adapter.render_pill_state(snap.to_dict())
        return snap

    def evaluate_visibility(self, window: Optional[ForegroundWindowInfo] = None) -> PttPillSnapshot:
        """Auto-hides pill during fullscreen apps/games or active calls unless actively listening."""
        info = window if window is not None else self.adapter.get_foreground_window()
        lower_title = (info.title or "").lower()
        lower_proc = (info.process_name or "").lower()
        in_call_or_media = any(k in lower_title or k in lower_proc for k in FULLSCREEN_CALL_KEYWORDS)

        with self._lock:
            prev_vis = (self._snapshot.visible, self._snapshot.hidden_reason)
            if self._snapshot.listening:
                self._snapshot.visible = True
                self._snapshot.hidden_reason = ""
            elif info.is_fullscreen:
                self._snapshot.visible = False
                self._snapshot.hidden_reason = "fullscreen_app"
            elif in_call_or_media:
                self._snapshot.visible = False
                self._snapshot.hidden_reason = "active_call_or_media"
            else:
                self._snapshot.visible = True
                self._snapshot.hidden_reason = ""
            if (self._snapshot.visible, self._snapshot.hidden_reason) != prev_vis:
                self._record_transition_locked("visibility_change")
            snap = PttPillSnapshot(**self._snapshot.__dict__)
        self.adapter.render_pill_state(snap.to_dict())
        return snap

    def on_hotkey_down(self, now_monotonic: Optional[float] = None) -> PttPillSnapshot:
        """Handles `Ctrl+Space` key-down (starts listening immediately; distinguishes hold vs tap on key-up)."""
        now = time.monotonic() if now_monotonic is None else float(now_monotonic)
        notify: Optional[Tuple[bool, str]] = None
        with self._lock:
            if self._key_down_ts is not None:
                return PttPillSnapshot(**self._snapshot.__dict__)
            self._key_down_ts = now
            self._was_latched_before_down = (
                self._snapshot.listening and self._snapshot.trigger_mode == "TOGGLE"
            )
            if not self._was_latched_before_down:
                self._snapshot.listening = True
                self._snapshot.trigger_mode = "HOLD"
                self._snapshot.visible = True
                self._snapshot.hidden_reason = ""
                self._snapshot.last_transition_ms = int(time.time() * 1000)
                self._record_transition_locked("hotkey_down_hold")
                notify = (True, "HOLD")
            snap = PttPillSnapshot(**self._snapshot.__dict__)

        self.adapter.render_pill_state(snap.to_dict())
        if notify and self._on_listening_changed:
            self._on_listening_changed(notify[0], notify[1])
        return snap

    def on_hotkey_up(self, now_monotonic: Optional[float] = None) -> PttPillSnapshot:
        """
        Handles `Ctrl+Space` key-up:
        - If held >= `hold_threshold_sec`: releases hold-to-talk -> IDLE.
        - If tapped < `hold_threshold_sec`: toggles latched TOGGLE mode ON or OFF.
        """
        now = time.monotonic() if now_monotonic is None else float(now_monotonic)
        notify: Optional[Tuple[bool, str]] = None
        with self._lock:
            down_ts = self._key_down_ts
            self._key_down_ts = None
            if down_ts is None:
                return PttPillSnapshot(**self._snapshot.__dict__)
            held_sec = max(0.0, now - down_ts)

            if self._was_latched_before_down:
                # A tap or release while already latched turns listening OFF cleanly
                self._snapshot.listening = False
                self._snapshot.trigger_mode = "IDLE"
                self._snapshot.last_transition_ms = int(time.time() * 1000)
                self._record_transition_locked("hotkey_up_toggle_off")
                notify = (False, "TOGGLE_OFF")
            elif held_sec >= self.hold_threshold_sec:
                # Hold-to-talk completed -> stop listening
                self._snapshot.listening = False
                self._snapshot.trigger_mode = "IDLE"
                self._snapshot.last_transition_ms = int(time.time() * 1000)
                self._record_transition_locked("hotkey_up_hold_release")
                notify = (False, "HOLD_RELEASE")
            else:
                # Quick tap -> latch ON in tap-to-toggle mode
                self._snapshot.listening = True
                self._snapshot.trigger_mode = "TOGGLE"
                self._snapshot.visible = True
                self._snapshot.hidden_reason = ""
                self._snapshot.last_transition_ms = int(time.time() * 1000)
                self._record_transition_locked("hotkey_up_toggle_on")
                notify = (True, "TOGGLE_ON")
            snap = PttPillSnapshot(**self._snapshot.__dict__)

        self.adapter.render_pill_state(snap.to_dict())
        if notify and self._on_listening_changed:
            self._on_listening_changed(notify[0], notify[1])
        return snap

    def cancel_listening(self, reason: str = "cancel") -> PttPillSnapshot:
        """Force-stops active PTT session (e.g., Escape key or Kill-Switch)."""
        notify = False
        with self._lock:
            self._key_down_ts = None
            self._was_latched_before_down = False
            if self._snapshot.listening:
                self._snapshot.listening = False
                self._snapshot.trigger_mode = "IDLE"
                self._snapshot.last_transition_ms = int(time.time() * 1000)
                self._record_transition_locked(f"cancel:{reason}")
                notify = True
            snap = PttPillSnapshot(**self._snapshot.__dict__)
        self.adapter.render_pill_state(snap.to_dict())
        if notify and self._on_listening_changed:
            self._on_listening_changed(False, reason)
        return snap
