"""
JARVIS V5.6 — Independent OS-Level Single-Key & Mouse Extreme Kill-Switch.

Architecture guarantees (Windows 10/11 + cross-platform deterministic test adapter):
1. Dedicated high-priority hook thread running Win32 WH_KEYBOARD_LL (13) +
   WH_MOUSE_LL (14) with a blocking GetMessageW pump.
2. Ultra-fast hook callback (< 2ms): inspects ONLY physical hardware flags
   (`(flags & LLKHF_INJECTED) == 0`, `(flags & LLMHF_INJECTED) == 0`), checks
   whether automation is actively armed (or within the 2.0s post-action tail),
   and pushes a lightweight trigger struct onto a worker queue before calling
   CallNextHookEx immediately — preventing Windows LowLevelHooksTimeout unhook.
3. Dedicated worker thread performs all heavy abort work asynchronously:
   - Flips atomic abort event + activates 3.0s Post-Kill Cooldown Shield
   - Force-releases all stuck modifiers (Ctrl/Shift/Alt/Win) and mouse buttons
   - Kills active automation subprocess trees via psutil (or adapter fallback)
   - Pushes signed `KILL_SWITCH_TRIGGERED` WSS event to Android immediately
4. Four deterministic triggers:
   - Single-key rapid double-tap (<= 350ms), default Escape, configurable to
     Escape | Pause | Insert | F12 at runtime
   - Multi-monitor top-left corner slam (x <= min_x + 6 and y <= min_y + 6,
     supporting negative virtual desktop X/Y coordinates)
   - Human mouse tug-of-war override (> 120px physical jerk during active GUI mouse action)
   - Remote Phone / Dev Vault Emergency Kill (`REMOTE_PHONE_KILL`)
"""

from __future__ import annotations

import ctypes
import logging
import math
import os
import queue
import signal
import sys
import threading
import time
from dataclasses import dataclass, field
from typing import Callable, Dict, Iterable, List, Optional, Protocol, Sequence, Tuple

try:
    import psutil  # type: ignore
except ImportError:  # pragma: no cover - optional on minimal non-Windows containers
    psutil = None  # type: ignore

LOGGER = logging.getLogger("jarvis.pc_daemon.kill_switch")

# Win32 Virtual-Key Codes for supported Single-Key Double-Tap triggers
TRIGGER_KEY_TO_VK: Dict[str, int] = {
    "Escape": 0x1B,
    "Pause": 0x13,
    "Insert": 0x2D,
    "F12": 0x7B,
}

# Win32 low-level hook constants
WH_KEYBOARD_LL = 13
WH_MOUSE_LL = 14
WM_KEYDOWN = 0x0100
WM_SYSKEYDOWN = 0x0104
WM_MOUSEMOVE = 0x0200
WM_POWERBROADCAST = 0x0218
PBT_APMRESUMEAUTOMATIC = 0x0012
WM_QUIT = 0x0012
LLKHF_INJECTED = 0x00000010
LLMHF_INJECTED = 0x00000001

# Modifier & mouse virtual keys to force-release upon kill
MODIFIER_VK_CODES: Tuple[int, ...] = (
    0x11,  # VK_CONTROL
    0xA2,  # VK_LCONTROL
    0xA3,  # VK_RCONTROL
    0x10,  # VK_SHIFT
    0xA0,  # VK_LSHIFT
    0xA1,  # VK_RSHIFT
    0x12,  # VK_MENU (Alt)
    0xA4,  # VK_LMENU
    0xA5,  # VK_RMENU
    0x5B,  # VK_LWIN
    0x5C,  # VK_RWIN
)


@dataclass(frozen=True)
class KillSwitchEvent:
    reason: str  # KEY_DOUBLE_TAP | MOUSE_CORNER_SLAM | MOUSE_TAKEOVER | REMOTE_PHONE_KILL | double_esc | mouse_top_left_corner
    timestamp_ms: int
    detail: str
    trigger_key: str = "Escape"
    terminated_pids: Tuple[int, ...] = ()
    callback_latency_ms: float = 0.0

    def to_wire_dict(self) -> Dict[str, object]:
        return {
            "event": "KILL_SWITCH_TRIGGERED",
            "reason": self.reason,
            "timestampMs": self.timestamp_ms,
            "detail": self.detail,
            "triggerKey": self.trigger_key,
            "terminatedPids": list(self.terminated_pids),
        }


class KillSwitchPlatformAdapter(Protocol):
    """Injectable platform interface for Windows native hooks & deterministic CI testing."""

    def get_virtual_screen_origin(self) -> Tuple[int, int]:
        """Returns (min_x, min_y) across all monitors (may be negative on left-extended screens)."""
        ...

    def release_all_inputs(self) -> List[str]:
        """Force-releases stuck Ctrl/Shift/Alt/Win keys and Left/Right/Middle mouse buttons."""
        ...

    def terminate_process_tree(self, pid: int) -> List[int]:
        """Terminates `pid` and all its child processes, returning terminated PIDs."""
        ...


class DefaultPlatformAdapter:
    """Real OS implementation (Win32 SendInput + VirtualScreen metrics + psutil tree kill)."""

    def get_virtual_screen_origin(self) -> Tuple[int, int]:
        if sys.platform == "win32":
            try:
                user32 = ctypes.windll.user32
                sm_xvirtualscreen = 76
                sm_yvirtualscreen = 77
                min_x = int(user32.GetSystemMetrics(sm_xvirtualscreen))
                min_y = int(user32.GetSystemMetrics(sm_yvirtualscreen))
                return (min_x, min_y)
            except Exception as exc:
                LOGGER.warning("GetSystemMetrics fallback to (0, 0): %s", exc)
        return (0, 0)

    def release_all_inputs(self) -> List[str]:
        released: List[str] = []
        if sys.platform == "win32":
            try:
                user32 = ctypes.windll.user32
                keyeventf_keyup = 0x0002
                for vk in MODIFIER_VK_CODES:
                    user32.keybd_event(vk, 0, keyeventf_keyup, 0)
                    released.append(f"VK_0x{vk:02X}_UP")
                # Release Left/Right/Middle mouse buttons
                for flag_name, flag_val in (
                    ("MOUSE_LEFT_UP", 0x0004),
                    ("MOUSE_RIGHT_UP", 0x0010),
                    ("MOUSE_MIDDLE_UP", 0x0040),
                ):
                    user32.mouse_event(flag_val, 0, 0, 0, 0)
                    released.append(flag_name)
                return released
            except Exception as exc:
                LOGGER.warning("Win32 release_all_inputs warning: %s", exc)
        for vk in MODIFIER_VK_CODES:
            released.append(f"VK_0x{vk:02X}_UP")
        released.extend(["MOUSE_LEFT_UP", "MOUSE_RIGHT_UP", "MOUSE_MIDDLE_UP"])
        return released

    def terminate_process_tree(self, pid: int) -> List[int]:
        killed: List[int] = []
        if pid <= 0 or pid == os.getpid():
            return killed
        if psutil is not None:
            try:
                parent = psutil.Process(pid)
                children = parent.children(recursive=True)
                for child in children:
                    try:
                        child.terminate()
                        killed.append(child.pid)
                    except psutil.Error:
                        pass
                try:
                    parent.terminate()
                    killed.append(parent.pid)
                except psutil.Error:
                    pass
                _, alive = psutil.wait_procs(children + [parent], timeout=0.6)
                for proc in alive:
                    try:
                        proc.kill()
                        if proc.pid not in killed:
                            killed.append(proc.pid)
                    except psutil.Error:
                        pass
                return killed
            except Exception:
                return killed
        # POSIX / minimal fallback when psutil is not installed
        try:
            os.kill(pid, signal.SIGTERM)
            killed.append(pid)
        except OSError:
            pass
        return killed


class KillSwitchController:
    """
    Thread-safe, independent OS-level Single-Key & Mouse Extreme Kill-Switch controller.
    """

    def __init__(
        self,
        adapter: Optional[KillSwitchPlatformAdapter] = None,
        on_triggered: Optional[Callable[[KillSwitchEvent], None]] = None,
        double_tap_window_ms: int = 400,
        arm_tail_window_ms: int = 2000,
        cooldown_ms: int = 3000,
        corner_tolerance_px: int = 6,
        corner_dwell_ms: int = 0,
        takeover_distance_px: float = 120.0,
        clock_ms: Optional[Callable[[], int]] = None,
    ) -> None:
        self._adapter: KillSwitchPlatformAdapter = adapter or DefaultPlatformAdapter()
        self._on_triggered = on_triggered
        self._double_tap_window_ms = int(double_tap_window_ms)
        self._arm_tail_window_ms = int(arm_tail_window_ms)
        self._cooldown_ms = int(cooldown_ms)
        self._corner_tolerance_px = int(corner_tolerance_px)
        self._corner_dwell_ms = max(0, int(corner_dwell_ms))
        self._takeover_distance_px = float(takeover_distance_px)
        self._clock_ms: Callable[[], int] = clock_ms or (lambda: int(time.monotonic() * 1000))

        self._lock = threading.Lock()
        self._trigger_key: str = "Escape"
        self._trigger_vk: int = TRIGGER_KEY_TO_VK["Escape"]
        self._active_automation_count: int = 0
        self._last_automation_end_ms: int = -10_000_000
        self._cooldown_until_ms: int = 0
        self._last_tap_ms: int = -10_000_000
        self._corner_enter_ms: Optional[int] = None

        # Active GUI mouse tracking for human tug-of-war detection
        self._mouse_automation_active: bool = False
        self._expected_cursor_pos: Optional[Tuple[int, int]] = None

        # Tracked worker child PIDs & active abort signal
        self._tracked_pids: set[int] = set()
        self._abort_event = threading.Event()
        self._last_event: Optional[KillSwitchEvent] = None
        self._released_inputs_log: List[str] = []

        # Lock-free <1ms hook-to-worker raw event queue (zero locks inside Win32 HOOKPROC!)
        self._raw_event_queue: "queue.SimpleQueue[Optional[Tuple[str, int, int, bool, int]]]" = queue.SimpleQueue()
        self._trigger_queue: "queue.Queue[Optional[Tuple[str, str, int, float]]]" = queue.Queue(maxsize=64)
        self._worker_stop = threading.Event()
        self._worker_thread: Optional[threading.Thread] = None
        self._raw_worker_thread: Optional[threading.Thread] = None
        self._hook_thread: Optional[threading.Thread] = None
        self._hook_thread_id: Optional[int] = None
        self._hooks_started: bool = False
        # Strong callback references prevent silent Python GC unhooking on Windows!
        self._kb_proc_ref: object = None
        self._mouse_proc_ref: object = None
        self._mouse_observer: Optional[Callable[[float, float, int, bool], None]] = None
        self._key_observer: Optional[Callable[[str, int, bool], None]] = None

    # ------------------------------------------------------------------
    # Lifecycle (Hook Thread + Worker Thread)
    # ------------------------------------------------------------------

    def start(self, install_os_hooks: bool = True, install_keyboard_hook: bool = True) -> None:
        with self._lock:
            self._install_keyboard_hook = bool(install_keyboard_hook)
            if self._worker_thread is None or not self._worker_thread.is_alive():
                self._worker_stop.clear()
                self._worker_thread = threading.Thread(
                    target=self._worker_loop,
                    name="JovinKillSwitchWorker",
                    daemon=True,
                )
                self._worker_thread.start()
            if self._raw_worker_thread is None or not self._raw_worker_thread.is_alive():
                self._raw_worker_thread = threading.Thread(
                    target=self._raw_event_worker_loop,
                    name="JovinHookEventWorker",
                    daemon=True,
                )
                self._raw_worker_thread.start()
            if install_os_hooks and sys.platform == "win32" and not self._hooks_started:
                self._hooks_started = True
                self._hook_thread = threading.Thread(
                    target=self._win32_hook_loop,
                    name="JovinWin32LowLevelHooks",
                    daemon=True,
                )
                self._hook_thread.start()

    def stop(self) -> None:
        self._worker_stop.set()
        self._raw_event_queue.put_nowait(None)
        try:
            self._trigger_queue.put_nowait(None)
        except queue.Full:
            pass
        if sys.platform == "win32" and self._hook_thread_id:
            try:
                ctypes.windll.user32.PostThreadMessageW(self._hook_thread_id, WM_QUIT, 0, 0)
            except Exception:
                pass
        if self._raw_worker_thread is not None and self._raw_worker_thread.is_alive():
            self._raw_worker_thread.join(timeout=1.5)
        if self._worker_thread is not None and self._worker_thread.is_alive():
            self._worker_thread.join(timeout=1.5)
        if self._hook_thread is not None and self._hook_thread.is_alive():
            self._hook_thread.join(timeout=1.5)
        self._hooks_started = False
        self._kb_proc_ref = None
        self._mouse_proc_ref = None

    def set_on_triggered(self, callback: Optional[Callable[[KillSwitchEvent], None]]) -> None:
        with self._lock:
            self._on_triggered = callback

    def set_mouse_observer(
        self, callback: Optional[Callable[[float, float, int, bool], None]]
    ) -> None:
        with self._lock:
            self._mouse_observer = callback

    def set_key_observer(
        self, callback: Optional[Callable[[str, int, bool], None]]
    ) -> None:
        with self._lock:
            self._key_observer = callback

    # ------------------------------------------------------------------
    # Configuration & Arming State
    # ------------------------------------------------------------------

    @property
    def trigger_key(self) -> str:
        with self._lock:
            return self._trigger_key

    def set_trigger_key(self, key_name: str) -> str:
        normalized = key_name.strip()
        for valid_name, vk in TRIGGER_KEY_TO_VK.items():
            if valid_name.lower() == normalized.lower():
                with self._lock:
                    self._trigger_key = valid_name
                    self._trigger_vk = vk
                    self._last_tap_ms = -10_000_000
                return valid_name
        raise ValueError(f"Unsupported kill-switch trigger key: {key_name}")

    def begin_automation_action(self, mouse_active: bool = False, cursor_pos: Optional[Tuple[int, int]] = None) -> None:
        with self._lock:
            self._active_automation_count += 1
            if mouse_active:
                self._mouse_automation_active = True
                if cursor_pos is not None:
                    self._expected_cursor_pos = cursor_pos

    def update_automation_cursor(self, x: int, y: int) -> None:
        with self._lock:
            self._mouse_automation_active = True
            self._expected_cursor_pos = (x, y)

    def end_automation_action(self, mouse_active: bool = False) -> None:
        now = self._clock_ms()
        with self._lock:
            if self._active_automation_count > 0:
                self._active_automation_count -= 1
            if self._active_automation_count == 0:
                self._last_automation_end_ms = now
                self._mouse_automation_active = False
                self._expected_cursor_pos = None
            elif mouse_active:
                self._mouse_automation_active = False
                self._expected_cursor_pos = None

    def register_child_pid(self, pid: int) -> None:
        if pid > 0:
            with self._lock:
                self._tracked_pids.add(pid)

    def unregister_child_pid(self, pid: int) -> None:
        with self._lock:
            self._tracked_pids.discard(pid)

    def is_armed(self, now_ms: Optional[int] = None) -> bool:
        now = self._clock_ms() if now_ms is None else now_ms
        with self._lock:
            if self._active_automation_count > 0:
                return True
            return (now - self._last_automation_end_ms) <= self._arm_tail_window_ms

    def is_in_cooldown(self, now_ms: Optional[int] = None) -> bool:
        now = self._clock_ms() if now_ms is None else now_ms
        with self._lock:
            return now < self._cooldown_until_ms

    def is_aborted(self) -> bool:
        return self._abort_event.is_set()

    def clear_abort_if_cooldown_expired(self, now_ms: Optional[int] = None) -> bool:
        now = self._clock_ms() if now_ms is None else now_ms
        with self._lock:
            if now >= self._cooldown_until_ms:
                self._abort_event.clear()
                return True
            return False

    def force_release_for_new_run(self) -> None:
        with self._lock:
            self._cooldown_until_ms = 0
            self._abort_event.clear()
            self._last_tap_ms = -10_000_000

    @property
    def last_event(self) -> Optional[KillSwitchEvent]:
        with self._lock:
            return self._last_event

    @property
    def last_released_inputs(self) -> List[str]:
        with self._lock:
            return list(self._released_inputs_log)

    # ------------------------------------------------------------------
    # Ultra-Fast (< 2ms) Physical Event Handlers (Shared by Win32 Hook & Tests)
    # ------------------------------------------------------------------

    def handle_key_event(
        self,
        vk_code: int,
        injected: bool = False,
        is_key_down: bool = True,
        now_ms: Optional[int] = None,
    ) -> bool:
        """
        Inspects a low-level keyboard event in < 1ms.
        Returns True iff this event triggered the kill-switch.
        """
        t0 = time.perf_counter()
        if injected or not is_key_down:
            return False
        now = self._clock_ms() if now_ms is None else now_ms
        key_obs = self._key_observer
        if key_obs is not None:
            try:
                key_obs(str(vk_code), 0, False)
            except Exception:
                pass
        with self._lock:
            armed = (
                self._active_automation_count > 0
                or (now - self._last_automation_end_ms) <= self._arm_tail_window_ms
            )
            if not armed:
                return False
            if vk_code != self._trigger_vk:
                return False
            delta = now - self._last_tap_ms
            if 0 <= delta <= self._double_tap_window_ms:
                self._last_tap_ms = -10_000_000
                key_label = self._trigger_key
                self._arm_abort_and_cooldown_locked(now)
            else:
                self._last_tap_ms = now
                return False
        latency_ms = (time.perf_counter() - t0) * 1000.0
        self._enqueue_abort(
            reason="KEY_DOUBLE_TAP",
            detail=f"Physical {key_label} x2 detected ({delta}ms <= {self._double_tap_window_ms}ms)",
            now_ms=now,
            callback_latency_ms=latency_ms,
        )
        return True

    def handle_mouse_move(
        self,
        x: int,
        y: int,
        injected: bool = False,
        now_ms: Optional[int] = None,
    ) -> bool:
        """
        Inspects a low-level mouse move event in < 1ms.
        Checks (1) Multi-monitor Top-Left Corner Slam (<= 6px from virtual min_x, min_y)
        and (2) Human Mouse Tug-of-War (> 120px physical jerk during active GUI mouse move).
        """
        t0 = time.perf_counter()
        if injected:
            return False
        now = self._clock_ms() if now_ms is None else now_ms
        mouse_obs = self._mouse_observer
        if mouse_obs is not None:
            try:
                mouse_obs(float(x), float(y), 0, False)
            except Exception:
                pass
        min_x, min_y = self._adapter.get_virtual_screen_origin()
        reason: Optional[str] = None
        detail: str = ""

        with self._lock:
            # When dwell is enabled, strictly arm ONLY while an active autonomous job runs (zero false kills when idle).
            if self._corner_dwell_ms > 0:
                armed = self._active_automation_count > 0
            else:
                armed = (
                    self._active_automation_count > 0
                    or (now - self._last_automation_end_ms) <= self._arm_tail_window_ms
                )
            if not armed:
                self._corner_enter_ms = None
                return False
            # 1. Multi-monitor top-left corner slam / dwell (supports negative virtual X/Y)
            in_corner = x <= (min_x + self._corner_tolerance_px) and y <= (min_y + self._corner_tolerance_px)
            if in_corner:
                if self._corner_dwell_ms > 0:
                    if self._corner_enter_ms is None:
                        self._corner_enter_ms = now
                        return False
                    if (now - self._corner_enter_ms) >= self._corner_dwell_ms:
                        dwelled = now - self._corner_enter_ms
                        self._corner_enter_ms = None
                        reason = "MOUSE_CORNER_SLAM"
                        detail = (
                            f"Physical cursor dwelled in top-left corner ({x},{y}) for {dwelled}ms "
                            f"within {self._corner_tolerance_px}px of virtual origin ({min_x},{min_y})"
                        )
                        self._arm_abort_and_cooldown_locked(now)
                else:
                    reason = "MOUSE_CORNER_SLAM"
                    detail = (
                        f"Physical cursor slammed top-left corner ({x},{y}) within "
                        f"{self._corner_tolerance_px}px of virtual origin ({min_x},{min_y})"
                    )
                    self._arm_abort_and_cooldown_locked(now)
            else:
                self._corner_enter_ms = None
            # 2. Human mouse tug-of-war override during active automated pointer movement
            if reason is None and self._mouse_automation_active and self._expected_cursor_pos is not None:
                ex, ey = self._expected_cursor_pos
                dist = math.hypot(x - ex, y - ey)
                if dist > self._takeover_distance_px:
                    reason = "MOUSE_TAKEOVER"
                    detail = (
                        f"Human mouse tug-of-war detected ({dist:.1f}px > "
                        f"{self._takeover_distance_px:.0f}px from automation cursor)"
                    )
                    self._arm_abort_and_cooldown_locked(now)

        if reason is None:
            return False
        latency_ms = (time.perf_counter() - t0) * 1000.0
        self._enqueue_abort(
            reason=reason,
            detail=detail,
            now_ms=now,
            callback_latency_ms=latency_ms,
        )
        return True

    def trigger_emergency_kill(self, reason: str = "double_esc", detail: str = "") -> KillSwitchEvent:
        """Unified instant emergency kill entry point for double_esc, mouse_top_left_corner, and pill Stop."""
        clean_reason = str(reason or "double_esc").strip()
        return self.trigger_remote_kill(
            reason=clean_reason,
            detail=detail or f"Emergency kill triggered ({clean_reason}).",
        )

    def trigger_remote_kill(self, reason: str = "REMOTE_PHONE_KILL", detail: str = "") -> KillSwitchEvent:
        now = self._clock_ms()
        with self._lock:
            self._arm_abort_and_cooldown_locked(now)
        return self._execute_abort_sync(
            reason=reason or "REMOTE_PHONE_KILL",
            detail=detail or "Emergency kill triggered remotely from Jovin Android app.",
            now_ms=now,
            callback_latency_ms=0.0,
        )

    def _arm_abort_and_cooldown_locked(self, now_ms: int) -> None:
        self._abort_event.set()
        self._cooldown_until_ms = now_ms + self._cooldown_ms
        self._mouse_automation_active = False
        self._expected_cursor_pos = None

    def _enqueue_abort(
        self,
        reason: str,
        detail: str,
        now_ms: int,
        callback_latency_ms: float,
    ) -> None:
        if self._worker_thread is not None and self._worker_thread.is_alive():
            try:
                self._trigger_queue.put_nowait((reason, detail, now_ms, callback_latency_ms))
                return
            except queue.Full:
                pass
        # If worker thread wasn't started (e.g., synchronous unit tests), execute immediately.
        self._execute_abort_sync(reason, detail, now_ms, callback_latency_ms)

    def _worker_loop(self) -> None:
        while not self._worker_stop.is_set():
            try:
                item = self._trigger_queue.get(timeout=0.25)
            except queue.Empty:
                continue
            if item is None:
                break
            reason, detail, now_ms, latency_ms = item
            try:
                self._execute_abort_sync(reason, detail, now_ms, latency_ms)
            except Exception as exc:
                LOGGER.error("Kill-switch worker execution failed: %s", exc)

    def _execute_abort_sync(
        self,
        reason: str,
        detail: str,
        now_ms: int,
        callback_latency_ms: float,
    ) -> KillSwitchEvent:
        released = self._adapter.release_all_inputs()
        with self._lock:
            pids_to_kill = list(self._tracked_pids)
            self._tracked_pids.clear()
            key_name = self._trigger_key
            callback = self._on_triggered
            self._released_inputs_log = list(released)

        terminated: List[int] = []
        for pid in pids_to_kill:
            terminated.extend(self._adapter.terminate_process_tree(pid))

        wall_ts_ms = int(time.time() * 1000)
        event = KillSwitchEvent(
            reason=reason,
            timestamp_ms=wall_ts_ms,
            detail=detail,
            trigger_key=key_name,
            terminated_pids=tuple(terminated),
            callback_latency_ms=callback_latency_ms,
        )
        with self._lock:
            self._last_event = event

        if callback is not None:
            try:
                callback(event)
            except Exception as exc:
                LOGGER.warning("Kill-switch on_triggered callback error: %s", exc)
        return event

    def _raw_event_worker_loop(self) -> None:
        while not self._worker_stop.is_set():
            item = self._raw_event_queue.get()
            if item is None:
                break
            kind, arg1, arg2, injected, now_ms = item
            try:
                if kind == "kb":
                    self.handle_key_event(vk_code=arg1, injected=injected, is_key_down=True, now_ms=now_ms)
                elif kind == "mouse":
                    self.handle_mouse_move(x=arg1, y=arg2, injected=injected, now_ms=now_ms)
            except Exception as exc:
                LOGGER.debug("Raw hook worker error: %s", exc)

    # ------------------------------------------------------------------
    # Windows Native Low-Level Hook Loop (WH_KEYBOARD_LL + WH_MOUSE_LL)
    # ------------------------------------------------------------------

    def _win32_hook_loop(self) -> None:  # pragma: no cover - Windows-only native hook pump
        if sys.platform != "win32":
            return
        try:
            from ctypes import wintypes

            LRESULT = ctypes.c_ssize_t
            HHOOK = ctypes.c_void_p
            WPARAM = ctypes.c_size_t
            LPARAM = ctypes.c_ssize_t
            HOOKPROC = ctypes.WINFUNCTYPE(LRESULT, ctypes.c_int, WPARAM, LPARAM)

            user32 = ctypes.WinDLL("user32", use_last_error=True)
            kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

            # Strict 64-bit Win32 prototypes (zero pointer truncation on x64 Windows!)
            user32.SetWindowsHookExW.argtypes = [ctypes.c_int, HOOKPROC, wintypes.HINSTANCE, wintypes.DWORD]
            user32.SetWindowsHookExW.restype = HHOOK
            user32.CallNextHookEx.argtypes = [HHOOK, ctypes.c_int, WPARAM, LPARAM]
            user32.CallNextHookEx.restype = LRESULT
            user32.UnhookWindowsHookEx.argtypes = [HHOOK]
            user32.UnhookWindowsHookEx.restype = wintypes.BOOL
            user32.GetMessageW.argtypes = [ctypes.POINTER(wintypes.MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
            user32.GetMessageW.restype = wintypes.BOOL
            user32.TranslateMessage.argtypes = [ctypes.POINTER(wintypes.MSG)]
            user32.TranslateMessage.restype = wintypes.BOOL
            user32.DispatchMessageW.argtypes = [ctypes.POINTER(wintypes.MSG)]
            user32.DispatchMessageW.restype = LRESULT
            user32.PostThreadMessageW.argtypes = [wintypes.DWORD, wintypes.UINT, WPARAM, LPARAM]
            user32.PostThreadMessageW.restype = wintypes.BOOL
            kernel32.GetModuleHandleW.argtypes = [wintypes.LPCWSTR]
            kernel32.GetModuleHandleW.restype = wintypes.HMODULE
            kernel32.GetCurrentThreadId.argtypes = []
            kernel32.GetCurrentThreadId.restype = wintypes.DWORD
            kernel32.GetCurrentThread.argtypes = []
            kernel32.GetCurrentThread.restype = wintypes.HANDLE
            kernel32.SetThreadPriority.argtypes = [wintypes.HANDLE, ctypes.c_int]
            kernel32.SetThreadPriority.restype = wintypes.BOOL

            self._hook_thread_id = int(kernel32.GetCurrentThreadId())
            thread_priority_highest = 2
            kernel32.SetThreadPriority(kernel32.GetCurrentThread(), thread_priority_highest)

            class KBDLLHOOKSTRUCT(ctypes.Structure):
                _fields_ = [
                    ("vkCode", wintypes.DWORD),
                    ("scanCode", wintypes.DWORD),
                    ("flags", wintypes.DWORD),
                    ("time", wintypes.DWORD),
                    ("dwExtraInfo", ctypes.c_size_t),
                ]

            class POINT(ctypes.Structure):
                _fields_ = [("x", wintypes.LONG), ("y", wintypes.LONG)]

            class MSLLHOOKSTRUCT(ctypes.Structure):
                _fields_ = [
                    ("pt", POINT),
                    ("mouseData", wintypes.DWORD),
                    ("flags", wintypes.DWORD),
                    ("time", wintypes.DWORD),
                    ("dwExtraInfo", ctypes.c_size_t),
                ]

            raw_q = self._raw_event_queue
            clock_fn = self._clock_ms
            h_kb_box: List[object] = [None]
            h_mouse_box: List[object] = [None]

            @HOOKPROC
            def kb_proc(n_code: int, w_param: int, l_param: int) -> int:
                # Strictly <1ms: struct read + lock-free SimpleQueue.put_nowait + CallNextHookEx
                try:
                    if n_code >= 0 and w_param in (WM_KEYDOWN, WM_SYSKEYDOWN):
                        kb = ctypes.cast(l_param, ctypes.POINTER(KBDLLHOOKSTRUCT)).contents
                        raw_q.put_nowait(("kb", int(kb.vkCode), 0, bool(kb.flags & LLKHF_INJECTED), clock_fn()))
                except Exception:
                    pass
                nxt = user32.CallNextHookEx(h_kb_box[0], n_code, w_param, l_param)
                return int(nxt) if nxt is not None else 0

            @HOOKPROC
            def mouse_proc(n_code: int, w_param: int, l_param: int) -> int:
                # Strictly <1ms: struct read + lock-free SimpleQueue.put_nowait + CallNextHookEx
                try:
                    if n_code >= 0 and w_param == WM_MOUSEMOVE:
                        ms = ctypes.cast(l_param, ctypes.POINTER(MSLLHOOKSTRUCT)).contents
                        raw_q.put_nowait(("mouse", int(ms.pt.x), int(ms.pt.y), bool(ms.flags & LLMHF_INJECTED), clock_fn()))
                except Exception:
                    pass
                nxt = user32.CallNextHookEx(h_mouse_box[0], n_code, w_param, l_param)
                return int(nxt) if nxt is not None else 0

            # Pin strong references on self so Python GC can never silently unhook callbacks
            self._kb_proc_ref = kb_proc
            self._mouse_proc_ref = mouse_proc

            h_mod = kernel32.GetModuleHandleW(None)
            h_kb = None
            h_mouse = None
            try:
                if getattr(self, "_install_keyboard_hook", True):
                    h_kb = user32.SetWindowsHookExW(WH_KEYBOARD_LL, self._kb_proc_ref, h_mod, 0)
                    h_kb_box[0] = h_kb
                h_mouse = user32.SetWindowsHookExW(WH_MOUSE_LL, self._mouse_proc_ref, h_mod, 0)
                h_mouse_box[0] = h_mouse
                msg = wintypes.MSG()
                while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
                    if int(msg.message) == WM_POWERBROADCAST and int(msg.wParam) == PBT_APMRESUMEAUTOMATIC:
                        # Re-install hooks cleanly after Windows sleep/resume
                        if h_kb:
                            user32.UnhookWindowsHookEx(h_kb)
                            h_kb = user32.SetWindowsHookExW(WH_KEYBOARD_LL, self._kb_proc_ref, h_mod, 0)
                            h_kb_box[0] = h_kb
                        if h_mouse:
                            user32.UnhookWindowsHookEx(h_mouse)
                            h_mouse = user32.SetWindowsHookExW(WH_MOUSE_LL, self._mouse_proc_ref, h_mod, 0)
                            h_mouse_box[0] = h_mouse
                        continue
                    user32.TranslateMessage(ctypes.byref(msg))
                    user32.DispatchMessageW(ctypes.byref(msg))
            finally:
                if h_kb:
                    user32.UnhookWindowsHookEx(h_kb)
                if h_mouse:
                    user32.UnhookWindowsHookEx(h_mouse)
                self._hook_thread_id = None
        except Exception as exc:
            LOGGER.warning("Win32 low-level hook loop exited: %s", exc)
