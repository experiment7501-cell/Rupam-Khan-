"""
JARVIS V7.5 ("Sky-Mode") Wave 2 — Single Shared Global Hotkey Hub (`hotkey_hub.py`).

Consolidates ALL global keyboard listening onto ONE single shared `pynput` listener
instance behind `HotkeyBackend` (ZERO duplicate keyboard hooks process-wide):
- Configurable summon hotkey (default `Ctrl+Space`, debounced so key-hold never floods).
- Hardware `Esc x 2` kill-switch (default `<= 450ms`, injectable `clock_fn`).
- UAC / stuck-modifier protection: auto-resets logical modifiers held `> 5.0s` without fresh events.
- Thread-safe `asyncio` bridge via `loop.call_soon_threadsafe(...)`.
- Process-wide kill-switch fan-out: cancels shared `AbortToken`, dismisses overlay,
  triggers optional `kill_switch` & emits `kill_switch_triggered` timeline callback.
- Idempotent `start()` / `stop()` with 0 leaked threads.
"""

from __future__ import annotations

import asyncio
import logging
import sys
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Sequence, Set, Tuple

from .protocols import AbortToken, HotkeyBackend, HotkeyEvent
from .tray_and_theme import validate_hotkey_combo


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.hotkey_hub")

DEFAULT_DOUBLE_TAP_WINDOW_SEC = 0.400
DEFAULT_STALE_MODIFIER_TIMEOUT_SEC = 5.0
DEFAULT_SUMMON_DEBOUNCE_SEC = 0.300

_MODIFIER_KEYS = frozenset({"ctrl", "alt", "shift", "win"})

# Explicit raw Win32 KBDLLHOOKSTRUCT.vkCode map (tracks LEFT & RIGHT modifiers accurately!)
VK_LCONTROL = 0xA2
VK_RCONTROL = 0xA3
VK_CONTROL = 0x11
VK_LMENU = 0xA4
VK_RMENU = 0xA5
VK_MENU = 0x12
VK_LSHIFT = 0xA0
VK_RSHIFT = 0xA1
VK_SHIFT = 0x10
VK_LWIN = 0x5B
VK_RWIN = 0x5C
VK_SPACE = 0x20
VK_ESCAPE = 0x1B

VK_CODE_TO_KEY_NAME: Dict[int, str] = {
    VK_CONTROL: "ctrl",
    VK_LCONTROL: "ctrl",
    VK_RCONTROL: "ctrl",
    VK_MENU: "alt",
    VK_LMENU: "alt",
    VK_RMENU: "alt",
    VK_SHIFT: "shift",
    VK_LSHIFT: "shift",
    VK_RSHIFT: "shift",
    VK_LWIN: "win",
    VK_RWIN: "win",
    VK_SPACE: "space",
    VK_ESCAPE: "esc",
}


def vk_code_to_key_name(vk_code: int) -> str:
    """Maps a raw Win32 `KBDLLHOOKSTRUCT.vkCode` (including left/right modifiers) to canonical key name."""
    code = int(vk_code)
    if code in VK_CODE_TO_KEY_NAME:
        return VK_CODE_TO_KEY_NAME[code]
    if 0x30 <= code <= 0x39 or 0x41 <= code <= 0x5A:
        return chr(code).lower()
    if 0x70 <= code <= 0x7B:
        return f"f{code - 0x6F}"
    return ""


def _normalize_key_name(raw_key: Any) -> str:
    if raw_key is None:
        return ""
    if isinstance(raw_key, str):
        s = raw_key.strip().lower()
    else:
        name = getattr(raw_key, "name", None)
        ch = getattr(raw_key, "char", None)
        s = str(name or ch or raw_key).strip().lower()
    aliases = {
        "ctrl_l": "ctrl",
        "ctrl_r": "ctrl",
        "control": "ctrl",
        "lctrl": "ctrl",
        "rctrl": "ctrl",
        "alt_l": "alt",
        "alt_r": "alt",
        "alt_gr": "alt",
        "menu": "alt",
        "shift_l": "shift",
        "shift_r": "shift",
        "cmd": "win",
        "cmd_l": "win",
        "cmd_r": "win",
        "super": "win",
        "escape": "esc",
        "esc": "esc",
        " ": "space",
        "spacebar": "space",
    }
    return aliases.get(s, s)


_SYSTEM_HOOK_PATCH_LOCK = threading.RLock()
_SYSTEM_HOOK_PATCHED = False


def wrap_hook_callback_int(fn: Callable[..., Any]) -> Callable[..., int]:
    """Wraps a ctypes HOOKPROC/SystemHook._handler so it NEVER returns None or raises unhandled errors."""
    def _safe_hook_handler(*args: Any, **kwargs: Any) -> int:
        try:
            res = fn(*args, **kwargs)
            if res is None:
                return 0
            return int(res)
        except Exception:
            return 0

    setattr(_safe_hook_handler, "_jarvis_int_guarded", True)
    return _safe_hook_handler


def _install_pynput_system_hook_int_guard() -> bool:
    global _SYSTEM_HOOK_PATCHED
    with _SYSTEM_HOOK_PATCH_LOCK:
        if _SYSTEM_HOOK_PATCHED:
            return True
        try:
            from pynput._util import win32 as pynput_win32  # type: ignore

            hook_cls = getattr(pynput_win32, "SystemHook", None)
            orig_handler = getattr(hook_cls, "_handler", None) if hook_cls is not None else None
            if callable(orig_handler) and not getattr(orig_handler, "_jarvis_int_guarded", False):
                setattr(hook_cls, "_handler", wrap_hook_callback_int(orig_handler))
            _SYSTEM_HOOK_PATCHED = True
            return True
        except Exception:
            return False


class LazyPynputHotkeyBackend:
    """Lazy `pynput.keyboard.Listener` backend — ZERO top-level OS/hook imports."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._listener: Any = None
        self._running: bool = False

    def start(self, on_event: Callable[[HotkeyEvent], None]) -> bool:
        with self._lock:
            if self._running:
                return True
            if sys.platform != "win32":
                self._running = True
                return True
            try:
                _install_pynput_system_hook_int_guard()
                from pynput import keyboard  # Lazy import strictly inside start()

                def _on_press(key: Any) -> None:
                    on_event(HotkeyEvent(kind="press", key=_normalize_key_name(key), timestamp=time.monotonic()))

                def _on_release(key: Any) -> None:
                    on_event(HotkeyEvent(kind="release", key=_normalize_key_name(key), timestamp=time.monotonic()))

                listener = keyboard.Listener(on_press=_on_press, on_release=_on_release)
                listener.daemon = True
                listener.start()
                self._listener = listener
                self._running = True
                return True
            except Exception as exc:
                LOGGER.warning("pynput listener unavailable; hotkey hub staying inactive: %s", exc)
                self._running = False
                return False

    def stop(self) -> None:
        with self._lock:
            listener = self._listener
            self._listener = None
            self._running = False
        if listener is not None:
            try:
                listener.stop()
            except Exception:
                pass
            try:
                listener.join(timeout=1.5)
            except Exception:
                pass

    def is_running(self) -> bool:
        with self._lock:
            return self._running


class GlobalHotkeyHub:
    """
    Single shared keyboard hotkey hub coordinating Sky Overlay summon (`Ctrl+Space`)
    and hardware abort (`Esc x 2`) across threads safely.
    """

    def __init__(
        self,
        backend: Optional[HotkeyBackend] = None,
        abort_token: Optional[AbortToken] = None,
        summon_combo: Sequence[str] = ("ctrl", "space"),
        kill_key: str = "esc",
        double_tap_window_sec: float = DEFAULT_DOUBLE_TAP_WINDOW_SEC,
        stale_modifier_timeout_sec: float = DEFAULT_STALE_MODIFIER_TIMEOUT_SEC,
        summon_debounce_sec: float = DEFAULT_SUMMON_DEBOUNCE_SEC,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self.backend: HotkeyBackend = backend or LazyPynputHotkeyBackend()
        self.abort_token = abort_token or AbortToken()
        self._summon_combo: Tuple[str, ...] = tuple(_normalize_key_name(k) for k in summon_combo if k)
        self._kill_key: str = _normalize_key_name(kill_key) or "esc"
        self._double_tap_window_sec = max(0.1, float(double_tap_window_sec))
        self._stale_modifier_timeout_sec = max(0.5, float(stale_modifier_timeout_sec))
        self._summon_debounce_sec = max(0.05, float(summon_debounce_sec))
        self._clock_fn = clock_fn

        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._running: bool = False
        self._active_modifiers: Dict[str, float] = {}  # mod_name -> last_press_mono
        self._summon_key_held: bool = False
        self._combo_physically_held: bool = False
        self._combo_press_mono: float = -999.0
        self._hold_threshold_sec: float = 0.300
        self._hold_ptt_active: bool = False
        self._last_summon_mono: float = -999.0
        self._last_kill_tap_mono: float = -999.0

        self._summon_listeners: List[Callable[[], Any]] = []
        self._tap_toggle_listeners: List[Callable[[], Any]] = []
        self._hold_ptt_active_listeners: List[Callable[[], Any]] = []
        self._hold_ptt_release_listeners: List[Callable[[float], Any]] = []
        self._kill_listeners: List[Callable[[str], Any]] = []
        self._raw_key_observers: List[Callable[[str, int, bool], None]] = []
        self._overlay_dismiss_cb: Optional[Callable[[], Any]] = None
        self._timeline_kill_cb: Optional[Callable[[str], Any]] = None

        self._ctrl_space_count: int = 0
        self._tap_toggle_count: int = 0
        self._hold_ptt_count: int = 0
        self._kill_switch_count: int = 0
        self._stale_modifier_resets: int = 0

    def attach_loop(self, loop: Optional[asyncio.AbstractEventLoop]) -> None:
        with self._lock:
            self._loop = loop

    def set_summon_combo(self, combo: Sequence[str]) -> None:
        cleaned = tuple(_normalize_key_name(k) for k in combo if _normalize_key_name(k))
        if not cleaned:
            return
        ok, ordered, err = validate_hotkey_combo("+".join(cleaned))
        if not ok:
            raise ValueError(err)
        with self._lock:
            self._summon_combo = ordered

    def get_summon_combo_str(self) -> str:
        with self._lock:
            return "+".join(self._summon_combo)

    def handle_win32_vk_event(
        self,
        vk_code: int,
        is_key_down: bool,
        timestamp: Optional[float] = None,
        injected: bool = False,
    ) -> Optional[str]:
        """Handles raw Win32 `KBDLLHOOKSTRUCT.vkCode` including left/right modifier keys."""
        key_name = vk_code_to_key_name(vk_code)
        if not key_name:
            return None
        return self.handle_event(
            HotkeyEvent(
                kind="press" if is_key_down else "release",
                key=key_name,
                timestamp=self._clock_fn() if timestamp is None else float(timestamp),
                injected=bool(injected),
            )
        )

    def set_kill_key(self, key: str) -> None:
        norm = _normalize_key_name(key)
        if norm:
            with self._lock:
                self._kill_key = norm

    def add_summon_listener(self, cb: Callable[[], Any]) -> None:
        with self._lock:
            if cb not in self._summon_listeners:
                self._summon_listeners.append(cb)

    def add_tap_toggle_listener(self, cb: Callable[[], Any]) -> None:
        with self._lock:
            if cb not in self._tap_toggle_listeners:
                self._tap_toggle_listeners.append(cb)

    def add_hold_ptt_active_listener(self, cb: Callable[[], Any]) -> None:
        with self._lock:
            if cb not in self._hold_ptt_active_listeners:
                self._hold_ptt_active_listeners.append(cb)

    def add_hold_ptt_release_listener(self, cb: Callable[[float], Any]) -> None:
        with self._lock:
            if cb not in self._hold_ptt_release_listeners:
                self._hold_ptt_release_listeners.append(cb)

    def add_kill_listener(self, cb: Callable[[str], Any]) -> None:
        with self._lock:
            if cb not in self._kill_listeners:
                self._kill_listeners.append(cb)

    def add_raw_key_observer(self, cb: Callable[[str, int, bool], None]) -> None:
        with self._lock:
            if cb not in self._raw_key_observers:
                self._raw_key_observers.append(cb)

    def set_overlay_dismiss_callback(self, cb: Optional[Callable[[], Any]]) -> None:
        with self._lock:
            self._overlay_dismiss_cb = cb

    def set_timeline_kill_callback(self, cb: Optional[Callable[[str], Any]]) -> None:
        with self._lock:
            self._timeline_kill_cb = cb

    @property
    def is_running(self) -> bool:
        with self._lock:
            return self._running

    @property
    def active_keyboard_hooks_count(self) -> int:
        return 1 if self.is_running else 0

    def active_modifiers(self) -> Set[str]:
        with self._lock:
            self._expire_stale_modifiers_locked(self._clock_fn())
            return set(self._active_modifiers.keys())

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "hotkey_hub_running": bool(self._running),
                "hotkey_ctrl_space_count": int(self._ctrl_space_count),
                "hotkey_tap_toggle_count": int(self._tap_toggle_count),
                "hotkey_hold_ptt_count": int(self._hold_ptt_count),
                "hotkey_kill_switch_count": int(self._kill_switch_count),
                "hotkey_stale_modifier_resets": int(self._stale_modifier_resets),
                "active_keyboard_hooks_count": 1 if self._running else 0,
            }

    def start(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> bool:
        with self._lock:
            if loop is not None:
                self._loop = loop
            if self._running:
                return True
            ok = bool(self.backend.start(self.handle_event))
            self._running = ok
            return ok

    def stop(self) -> None:
        with self._lock:
            self._running = False
            self._active_modifiers.clear()
            self._summon_key_held = False
            self._last_kill_tap_mono = -999.0
        self.backend.stop()

    def _expire_stale_modifiers_locked(self, now: float) -> int:
        stale = [
            mod for mod, ts in self._active_modifiers.items()
            if (now - ts) > self._stale_modifier_timeout_sec
        ]
        for mod in stale:
            self._active_modifiers.pop(mod, None)
            self._stale_modifier_resets += 1
        return len(stale)

    def _dispatch_threadsafe(self, fn: Callable[..., Any], *args: Any) -> None:
        with self._lock:
            loop = self._loop
        if loop is not None and not loop.is_closed() and loop.is_running():
            def _invoke() -> None:
                res = fn(*args)
                if asyncio.iscoroutine(res):
                    asyncio.ensure_future(res, loop=loop)

            try:
                loop.call_soon_threadsafe(_invoke)
                return
            except RuntimeError:
                pass
        # Direct synchronous fallback when no running loop is attached (e.g. unit test without loop)
        try:
            fn(*args)
        except Exception as exc:
            LOGGER.warning("Hotkey callback error: %s", exc)

    def handle_event(self, event: HotkeyEvent) -> Optional[str]:
        """
        Processes a single normalized press/release event.
        Returns `"summon"`, `"kill_switch"`, or `None`.
        """
        if event.injected:
            return None
        key = _normalize_key_name(event.key)
        if not key:
            return None
        now = float(event.timestamp if event.timestamp is not None else self._clock_fn())
        # If event.timestamp came from default monotonic while custom clock_fn is used, respect clock_fn caller
        trigger: Optional[str] = None
        summon_cbs: List[Callable[[], Any]] = []
        kill_cbs: List[Callable[[str], Any]] = []
        dismiss_cb: Optional[Callable[[], Any]] = None
        timeline_cb: Optional[Callable[[str], Any]] = None

        with self._lock:
            self._expire_stale_modifiers_locked(now)
            summon_mods = {k for k in self._summon_combo if k in _MODIFIER_KEYS}
            summon_main = next((k for k in self._summon_combo if k not in _MODIFIER_KEYS), "space")

            if event.kind == "release":
                released_from_combo = False
                hold_duration_ms = 0.0
                was_hold_ptt = False
                tap_cbs: List[Callable[[], Any]] = []
                rel_cbs: List[Callable[[float], Any]] = []
                if key in _MODIFIER_KEYS:
                    self._active_modifiers.pop(key, None)
                if key == summon_main:
                    self._summon_key_held = False
                # Order-of-release safety: end hold cleanly when EITHER Ctrl OR Space is released
                if self._combo_physically_held and (key == summon_main or key in summon_mods):
                    self._combo_physically_held = False
                    hold_duration_ms = max(0.0, (now - self._combo_press_mono) * 1000.0)
                    was_hold_ptt = self._hold_ptt_active or (hold_duration_ms >= (self._hold_threshold_sec * 1000.0))
                    self._hold_ptt_active = False
                    released_from_combo = True
                    if was_hold_ptt:
                        self._hold_ptt_count += 1
                        rel_cbs = list(self._hold_ptt_release_listeners)
                    else:
                        self._tap_toggle_count += 1
                        tap_cbs = list(self._tap_toggle_listeners)
                if released_from_combo:
                    if was_hold_ptt:
                        for cb in rel_cbs:
                            self._dispatch_threadsafe(cb, hold_duration_ms)
                        return "HOTKEY_HOLD_PTT_RELEASE"
                    for cb in tap_cbs:
                        self._dispatch_threadsafe(cb)
                    return "HOTKEY_TAP_LIVE_TOGGLE"
                return None

            # Key press path
            raw_obs = list(self._raw_key_observers)
            if key in _MODIFIER_KEYS:
                self._active_modifiers[key] = now
                if raw_obs:
                    for obs in raw_obs:
                        try:
                            obs(key, 0, False)
                        except Exception:
                            pass
                return None

            # Exact chord check (Ctrl+Space with NO Alt, Shift, or Win held!)
            is_exact_summon_chord = (
                key == summon_main
                and set(self._active_modifiers.keys()) == summon_mods
            )
            if not is_exact_summon_chord and raw_obs:
                for obs in raw_obs:
                    try:
                        obs(key, 0, False)
                    except Exception:
                        pass

            # 1. Double-tap Esc hardware kill-switch
            if key == self._kill_key:
                delta = now - self._last_kill_tap_mono
                if 0.0 <= delta <= self._double_tap_window_sec:
                    self._last_kill_tap_mono = -999.0
                    self._active_modifiers.clear()
                    self._summon_key_held = False
                    self._combo_physically_held = False
                    self._hold_ptt_active = False
                    self._kill_switch_count += 1
                    trigger = "kill_switch"
                    kill_cbs = list(self._kill_listeners)
                    dismiss_cb = self._overlay_dismiss_cb
                    timeline_cb = self._timeline_kill_cb
                else:
                    self._last_kill_tap_mono = now
            # 2. Exact dual-mode Ctrl+Space chord (immune to OS key-repeat floods!)
            elif is_exact_summon_chord:
                if self._combo_physically_held:
                    # OS auto-repeat while held -> promote to HOLD_PTT_ACTIVE once >= 300ms
                    if not self._hold_ptt_active and (now - self._combo_press_mono) >= self._hold_threshold_sec:
                        self._hold_ptt_active = True
                        hold_cbs = list(self._hold_ptt_active_listeners)
                        for cb in hold_cbs:
                            self._dispatch_threadsafe(cb)
                        return "HOTKEY_HOLD_PTT_ACTIVE"
                    return None
                if not self._summon_key_held and (now - self._last_summon_mono) >= self._summon_debounce_sec:
                    self._summon_key_held = True
                    self._combo_physically_held = True
                    self._combo_press_mono = now
                    self._hold_ptt_active = False
                    self._last_summon_mono = now
                    self._ctrl_space_count += 1
                    trigger = "summon"
                    summon_cbs = list(self._summon_listeners)

        if trigger == "kill_switch":
            self.abort_token.cancel(reason="ESC_DOUBLE_TAP")
            if dismiss_cb is not None:
                self._dispatch_threadsafe(dismiss_cb)
            for cb in kill_cbs:
                self._dispatch_threadsafe(cb, "ESC_DOUBLE_TAP")
            if timeline_cb is not None:
                self._dispatch_threadsafe(timeline_cb, "ESC_DOUBLE_TAP")
            return "kill_switch"

        if trigger == "summon":
            for cb in summon_cbs:
                self._dispatch_threadsafe(cb)
            return "summon"

        return None

    def force_reset_modifiers(self) -> int:
        with self._lock:
            n = len(self._active_modifiers)
            self._active_modifiers.clear()
            self._stale_modifier_resets += n
            return n
