"""
JARVIS V7.5 ("Sky-Mode") Wave 5 — Live PC Activity Sensor, WASAPI Peak Monitor
& Dynamic Sustained-App Pattern Loop (`pc_daemon/sky/pc_activity_sensor.py`).

Guarantees:
- Zero eager OS/COM imports (`pycaw`, `comtypes`, `pywin32`, `win32*`, `psutil`) at module top-level.
- 32-bit `GetLastInputInfo()` wraparound safe: `(tick_count - dw_time) & 0xFFFFFFFF`.
- Zero `HDESK` handle leaks on `OpenInputDesktop` check (`try/finally: CloseDesktop`).
- Accurate WASAPI peak check: ignores silent/paused tabs (`peak <= 0.001` or muted or non-ACTIVE)
  and excludes JARVIS's own daemon PID + actively tracked ritual-spawned media PIDs.
- Single cancellable `2.0s` `asyncio.Task` offloaded via `asyncio.to_thread`; emits
  canonical `"pc_activity_snapshot"` immediately on state transitions and throttles
  steady-state heartbeats to `>= 30.0s`.
- Feeds sustained active focus (`>= 10.0s`) for ANY non-private foreground app dynamically
  to `PcRitualBridge.observe_app_session(...)` (zero hardcoded app allowlist).
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
import logging
import os
import sys
import threading
import time
from typing import Any, Awaitable, Callable, Dict, List, Optional, Set, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall
from .protocols import ActivityTelemetryBackend, AudioSessionBackend


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.pc_activity_sensor")

WASAPI_ACTIVE_STATE = 1  # AudioSessionStateActive
WASAPI_PEAK_THRESHOLD = 0.001
DEFAULT_POLL_INTERVAL_SEC = 2.0
DEFAULT_HEARTBEAT_THROTTLE_SEC = 30.0
DEFAULT_SUSTAINED_APP_SEC = 10.0


def compute_idle_seconds_wrap_safe(tick_count_ms: int, last_input_ms: int) -> float:
    """Computes idle seconds safely across 32-bit Windows GetTickCount wraparound (> 49.7 days)."""
    delta_ms = (int(tick_count_ms) - int(last_input_ms)) & 0xFFFFFFFF
    return max(0.0, float(delta_ms) / 1000.0)


@dataclass(frozen=True)
class PcActivitySnapshot:
    idle_seconds: float
    pc_unlocked: bool
    pc_audio_busy: bool
    active_audio_apps: Tuple[str, ...]
    pc_voice_endpoint_active: bool
    active_window_app: str
    timestamp_ms: int

    def to_envelope(self) -> Dict[str, Any]:
        return {
            "type": "pc_activity_snapshot",
            "idle_seconds": round(max(0.0, float(self.idle_seconds)), 2),
            "pc_unlocked": bool(self.pc_unlocked),
            "pc_audio_busy": bool(self.pc_audio_busy),
            "active_audio_apps": list(self.active_audio_apps),
            "pc_voice_endpoint_active": bool(self.pc_voice_endpoint_active),
            "active_window_app": str(self.active_window_app or ""),
            "timestamp_ms": int(self.timestamp_ms),
        }


class LazyWin32ActivityBackend:
    """Lazy ctypes/Win32 implementation of `ActivityTelemetryBackend` (zero top-level OS imports)."""

    def sample_idle_seconds(self) -> float:
        if sys.platform != "win32":
            return 0.0
        try:
            import ctypes
            from ctypes import wintypes

            class _LASTINPUTINFO(ctypes.Structure):
                _fields_ = [("cbSize", wintypes.UINT), ("dwTime", wintypes.DWORD)]

            info = _LASTINPUTINFO()
            info.cbSize = ctypes.sizeof(_LASTINPUTINFO)
            if not ctypes.windll.user32.GetLastInputInfo(ctypes.byref(info)):
                return 0.0
            tick = int(ctypes.windll.kernel32.GetTickCount()) & 0xFFFFFFFF
            return compute_idle_seconds_wrap_safe(tick, int(info.dwTime))
        except Exception:
            return 0.0

    def is_desktop_unlocked(self) -> bool:
        if sys.platform != "win32":
            return True
        hdesk = None
        user32 = None
        try:
            import ctypes

            user32 = ctypes.windll.user32
            # DESKTOP_SWITCHDESKTOP = 0x0100
            hdesk = user32.OpenInputDesktop(0, False, 0x0100)
            if not hdesk:
                return False
            buf = ctypes.create_unicode_buffer(64)
            needed = ctypes.c_ulong(0)
            ok = user32.GetUserObjectInformationW(hdesk, 2, buf, ctypes.sizeof(buf), ctypes.byref(needed))
            if not ok:
                return False
            return buf.value.strip().lower() == "default"
        except Exception:
            return False
        finally:
            if hdesk and user32 is not None:
                try:
                    user32.CloseDesktop(hdesk)
                except Exception:
                    pass

    def get_active_window_info(self) -> Tuple[str, str]:
        if sys.platform != "win32":
            return ("", "")
        try:
            import ctypes

            user32 = ctypes.windll.user32
            kernel32 = ctypes.windll.kernel32
            hwnd = user32.GetForegroundWindow()
            if not hwnd:
                return ("", "")
            length = user32.GetWindowTextLengthW(hwnd)
            title = ""
            if length > 0:
                tbuf = ctypes.create_unicode_buffer(length + 1)
                user32.GetWindowTextW(hwnd, tbuf, length + 1)
                title = tbuf.value.strip()
            pid = ctypes.c_ulong(0)
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            app_name = ""
            if pid.value:
                handle = kernel32.OpenProcess(0x1000, False, pid.value)  # PROCESS_QUERY_LIMITED_INFORMATION
                if handle:
                    try:
                        pbuf = ctypes.create_unicode_buffer(512)
                        plen = ctypes.c_ulong(512)
                        if kernel32.QueryFullProcessImageNameW(handle, 0, pbuf, ctypes.byref(plen)):
                            app_name = os.path.basename(pbuf.value)
                    finally:
                        kernel32.CloseHandle(handle)
            return (app_name, title)
        except Exception:
            return ("", "")


class LazyWasapiAudioSessionBackend:
    """Lazy COM-safe WASAPI `AudioSessionBackend` using `pycaw` only when invoked on Windows."""

    def set_media_ducking(self, ducked: bool, reason: str = "") -> bool:
        return True

    def list_active_audio_sessions(self) -> List[Dict[str, Any]]:
        if sys.platform != "win32":
            return []
        com_initialized = False
        comtypes_mod: Any = None
        try:
            import comtypes  # type: ignore
            from pycaw.pycaw import AudioUtilities, IAudioMeterInformation  # type: ignore

            comtypes_mod = comtypes
            comtypes.CoInitialize()
            com_initialized = True
            results: List[Dict[str, Any]] = []
            for session in AudioUtilities.GetAllSessions():
                try:
                    proc = session.Process
                    pid = int(proc.pid) if proc is not None else 0
                    app_name = str(proc.name()) if proc is not None else "unknown"
                    state = int(getattr(session, "State", 0))
                    muted = False
                    vol = getattr(session, "SimpleAudioVolume", None)
                    if vol is not None:
                        muted = bool(vol.GetMute())
                    meter = session._ctl.QueryInterface(IAudioMeterInformation)
                    peak = float(meter.GetPeakValue())
                    results.append(
                        {
                            "pid": pid,
                            "app_name": app_name,
                            "state": state,
                            "peak": peak,
                            "muted": muted,
                        }
                    )
                except Exception:
                    continue
            return results
        except Exception as exc:
            LOGGER.debug("WASAPI session query degraded gracefully: %s", exc)
            return []
        finally:
            if com_initialized and comtypes_mod is not None:
                try:
                    comtypes_mod.CoUninitialize()
                except Exception:
                    pass


class PcActivitySensor:
    """
    Samples real PC idle time, desktop lock state, active WASAPI audio peak sessions,
    and scrubbed foreground app focus. Runs one cancellable `2.0s` background loop.
    """

    def __init__(
        self,
        *,
        activity_backend: Optional[ActivityTelemetryBackend] = None,
        audio_backend: Optional[AudioSessionBackend] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        own_pid: Optional[int] = None,
        poll_interval_sec: float = DEFAULT_POLL_INTERVAL_SEC,
        heartbeat_throttle_sec: float = DEFAULT_HEARTBEAT_THROTTLE_SEC,
        sustained_app_sec: float = DEFAULT_SUSTAINED_APP_SEC,
        clock_fn: Callable[[], float] = time.monotonic,
        wall_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
        on_snapshot_emit: Optional[Callable[[Dict[str, Any]], Any]] = None,
        on_sustained_app: Optional[Callable[[str, str, float], Any]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self.activity_backend = activity_backend or LazyWin32ActivityBackend()
        self.audio_backend = audio_backend or LazyWasapiAudioSessionBackend()
        self.firewall = firewall or PcPrivacyFirewall()
        self.own_pid = int(os.getpid() if own_pid is None else own_pid)
        self.poll_interval_sec = max(0.05, float(poll_interval_sec))
        self.heartbeat_throttle_sec = max(0.1, float(heartbeat_throttle_sec))
        self.sustained_app_sec = max(0.5, float(sustained_app_sec))
        self._clock_fn = clock_fn
        self._wall_ms_fn = wall_ms_fn
        self._on_snapshot_emit = on_snapshot_emit
        self._on_sustained_app = on_sustained_app

        self._excluded_ritual_pids: Set[int] = set()
        self._pc_voice_endpoint_active: bool = False
        self._last_snapshot: Optional[PcActivitySnapshot] = None
        self._last_emit_mono: float = -1e9
        self._focus_app: str = ""
        self._focus_title: str = ""
        self._focus_started_mono: float = 0.0
        self._focus_reported_for_streak: bool = False
        self._snapshots_sent: int = 0
        self._loop_task: Optional[asyncio.Task[None]] = None

    def set_callbacks(
        self,
        *,
        on_snapshot_emit: Optional[Callable[[Dict[str, Any]], Any]] = None,
        on_sustained_app: Optional[Callable[[str, str, float], Any]] = None,
    ) -> None:
        with self._lock:
            if on_snapshot_emit is not None:
                self._on_snapshot_emit = on_snapshot_emit
            if on_sustained_app is not None:
                self._on_sustained_app = on_sustained_app

    def register_ritual_media_pid(self, pid: int) -> None:
        if pid > 0:
            with self._lock:
                self._excluded_ritual_pids.add(int(pid))

    def unregister_ritual_media_pid(self, pid: int) -> None:
        with self._lock:
            self._excluded_ritual_pids.discard(int(pid))

    def set_voice_endpoint_active(self, active: bool) -> None:
        with self._lock:
            self._pc_voice_endpoint_active = bool(active)

    def get_last_snapshot(self) -> Optional[PcActivitySnapshot]:
        with self._lock:
            return self._last_snapshot

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {"pc_activity_snapshots_sent": self._snapshots_sent}

    def sample(self) -> PcActivitySnapshot:
        """Performs one synchronous, COM-safe sample (safe inside `asyncio.to_thread`)."""
        try:
            idle_sec = float(self.activity_backend.sample_idle_seconds())
            if idle_sec < 0.0:
                idle_sec = 0.0
        except Exception:
            idle_sec = 0.0

        try:
            unlocked = bool(self.activity_backend.is_desktop_unlocked())
        except Exception:
            unlocked = False

        try:
            raw_app, raw_title = self.activity_backend.get_active_window_info()
        except Exception:
            raw_app, raw_title = ("", "")

        clean_app = ""
        clean_title = ""
        if unlocked and (raw_app or raw_title):
            win_dec = self.firewall.evaluate_context(
                process_name=str(raw_app or ""),
                window_title=str(raw_title or ""),
            )
            if win_dec.allowed:
                clean_app = self.firewall.scrub_text(str(raw_app or "")).sanitized_text.strip()
                clean_title = self.firewall.scrub_text(str(raw_title or "")).sanitized_text.strip()

        with self._lock:
            excluded_pids = set(self._excluded_ritual_pids)
            excluded_pids.add(self.own_pid)
            voice_active = self._pc_voice_endpoint_active

        active_apps: List[str] = []
        try:
            sessions = self.audio_backend.list_active_audio_sessions() or []
        except Exception as exc:
            LOGGER.debug("Audio session poll ignored after error: %s", exc)
            sessions = []

        for sess in sessions:
            if not isinstance(sess, dict):
                continue
            pid = int(sess.get("pid", 0) or 0)
            if pid and pid in excluded_pids:
                continue
            state = int(sess.get("state", 0) or 0)
            muted = bool(sess.get("muted", False))
            try:
                peak = float(sess.get("peak", 0.0) or 0.0)
            except (TypeError, ValueError):
                peak = 0.0
            if state == WASAPI_ACTIVE_STATE and not muted and peak > WASAPI_PEAK_THRESHOLD:
                app_label = str(sess.get("app_name", "") or "audio").strip()
                if app_label and app_label not in active_apps:
                    active_apps.append(app_label)

        snap = PcActivitySnapshot(
            idle_seconds=idle_sec,
            pc_unlocked=unlocked,
            pc_audio_busy=len(active_apps) > 0,
            active_audio_apps=tuple(active_apps),
            pc_voice_endpoint_active=voice_active,
            active_window_app=clean_app,
            timestamp_ms=int(self._wall_ms_fn()),
        )

        # Track sustained non-private focus streak dynamically
        now_m = float(self._clock_fn())
        sustained_cb: Optional[Callable[[str, str, float], Any]] = None
        sustained_payload: Optional[Tuple[str, str, float]] = None
        with self._lock:
            self._last_snapshot = snap
            if clean_app and unlocked:
                if clean_app.lower() == self._focus_app.lower():
                    elapsed = max(0.0, now_m - self._focus_started_mono)
                    if elapsed >= self.sustained_app_sec and not self._focus_reported_for_streak:
                        self._focus_reported_for_streak = True
                        sustained_cb = self._on_sustained_app
                        sustained_payload = (clean_app, clean_title, elapsed)
                else:
                    self._focus_app = clean_app
                    self._focus_title = clean_title
                    self._focus_started_mono = now_m
                    self._focus_reported_for_streak = False
            else:
                self._focus_app = ""
                self._focus_title = ""
                self._focus_started_mono = now_m
                self._focus_reported_for_streak = False

        if sustained_cb is not None and sustained_payload is not None:
            try:
                sustained_cb(*sustained_payload)
            except Exception as exc:
                LOGGER.debug("Sustained app observer callback error: %s", exc)

        return snap

    def poll_once(self, *, force_emit: bool = False) -> Tuple[PcActivitySnapshot, bool]:
        """Samples once and emits snapshot if state flipped, forced, or throttle window elapsed."""
        with self._lock:
            prev = self._last_snapshot
            emit_cb = self._on_snapshot_emit
        snap = self.sample()
        now_m = float(self._clock_fn())
        flipped = (
            prev is None
            or prev.pc_unlocked != snap.pc_unlocked
            or prev.pc_audio_busy != snap.pc_audio_busy
        )
        throttled_due = (now_m - self._last_emit_mono) >= self.heartbeat_throttle_sec
        should_emit = force_emit or flipped or throttled_due
        if should_emit:
            with self._lock:
                self._last_emit_mono = now_m
                self._snapshots_sent += 1
            if emit_cb is not None:
                try:
                    emit_cb(snap.to_envelope())
                except Exception as exc:
                    LOGGER.debug("Activity snapshot emit failed: %s", exc)
        return (snap, should_emit)

    def mark_snapshot_sent(self) -> None:
        with self._lock:
            self._snapshots_sent += 1
            self._last_emit_mono = float(self._clock_fn())

    def start_monitor_loop(self) -> Optional[asyncio.Task[None]]:
        """Starts the single cancellable background `2.0s` monitor task."""
        with self._lock:
            if self._loop_task is not None and not self._loop_task.done():
                return self._loop_task

        async def _runner() -> None:
            try:
                while True:
                    await asyncio.sleep(self.poll_interval_sec)
                    await asyncio.to_thread(self.poll_once)
            except asyncio.CancelledError:
                return
            except Exception as exc:
                LOGGER.debug("Activity monitor loop stopped: %s", exc)

        task = asyncio.create_task(_runner(), name="jarvis_sky_pc_activity_loop")
        with self._lock:
            self._loop_task = task
        return task

    async def stop_monitor_loop(self) -> None:
        with self._lock:
            task = self._loop_task
            self._loop_task = None
        if task is None:
            return
        task.cancel()
        try:
            await task
        except (asyncio.CancelledError, Exception):
            pass

    @property
    def is_loop_running(self) -> bool:
        with self._lock:
            return self._loop_task is not None and not self._loop_task.done()
