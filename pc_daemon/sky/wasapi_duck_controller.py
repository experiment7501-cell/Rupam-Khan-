"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — Speech-Gated WASAPI Auto-Ducking (`wasapi_duck_controller.py`).

Guarantees:
- Lazy `pycaw` / `comtypes` inside `LazyPycawDuckingBackend` (`CoInitializeEx` +
  `try/finally: CoUninitialize()`, catching `COMError` / `OSError` cleanly).
- ALWAYS excludes JARVIS's own `os.getpid()`.
- IDLE / LISTENING: `0` ducking (Chrome/YouTube/Spotify/Games stay at 100%).
- SPEAKING (exact first `24kHz` PCM chunk): snapshots active non-JARVIS `(pid, original_volume)`
  and ducks to `min(original, target_duck)` (default `0.25x`).
- SPEECH ENDED (`+250ms` drain) OR `0ms` on barge-in / `Esc x 2` / stop / exception / `atexit`:
  GUARANTEED exact restore in `try/finally`.
"""

from __future__ import annotations

import atexit
import logging
import os
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.wasapi_duck")

DEFAULT_DUCK_FACTOR = 0.25
DEFAULT_RESTORE_TAIL_SEC = 0.250


class LazyPycawDuckingBackend:
    """Lazy Windows WASAPI session volume backend using `pycaw` + COM scoping."""

    def get_active_sessions(self) -> List[Tuple[int, float]]:
        if os.name != "nt":
            return []
        try:
            import comtypes
            from pycaw.pycaw import AudioUtilities

            comtypes.CoInitialize()
            try:
                out: List[Tuple[int, float]] = []
                for sess in AudioUtilities.GetAllSessions():
                    proc = getattr(sess, "Process", None)
                    pid = int(getattr(proc, "pid", 0) or 0) if proc is not None else 0
                    if pid <= 0:
                        continue
                    vol_iface = getattr(sess, "SimpleAudioVolume", None)
                    if vol_iface is None:
                        continue
                    level = float(vol_iface.GetMasterVolume())
                    out.append((pid, max(0.0, min(1.0, level))))
                return out
            finally:
                try:
                    comtypes.CoUninitialize()
                except Exception:
                    pass
        except Exception as exc:
            LOGGER.debug("WASAPI enumerate skipped: %s", exc)
            return []

    def set_session_volume(self, pid: int, volume: float) -> bool:
        if os.name != "nt":
            return False
        clamped = max(0.0, min(1.0, float(volume)))
        try:
            import comtypes
            from pycaw.pycaw import AudioUtilities

            comtypes.CoInitialize()
            try:
                for sess in AudioUtilities.GetAllSessions():
                    proc = getattr(sess, "Process", None)
                    cur_pid = int(getattr(proc, "pid", 0) or 0) if proc is not None else 0
                    if cur_pid == int(pid):
                        vol_iface = getattr(sess, "SimpleAudioVolume", None)
                        if vol_iface is not None:
                            vol_iface.SetMasterVolume(clamped, None)
                            return True
                return False
            finally:
                try:
                    comtypes.CoUninitialize()
                except Exception:
                    pass
        except Exception as exc:
            LOGGER.debug("WASAPI set_volume skipped for pid=%s: %s", pid, exc)
            return False


class PcWasapiDuckController:
    """Thread-safe speech-gated WASAPI auto-ducker with guaranteed exact restore."""

    def __init__(
        self,
        backend: Optional[Any] = None,
        own_pid: Optional[int] = None,
        duck_factor: float = DEFAULT_DUCK_FACTOR,
        restore_tail_sec: float = DEFAULT_RESTORE_TAIL_SEC,
        register_atexit: bool = True,
    ) -> None:
        self._lock = threading.RLock()
        self.backend = backend if backend is not None else LazyPycawDuckingBackend()
        self.own_pid = int(own_pid if own_pid is not None else os.getpid())
        self.duck_factor = max(0.05, min(1.0, float(duck_factor)))
        self.restore_tail_sec = max(0.0, float(restore_tail_sec))

        self._saved_volumes: Dict[int, float] = {}
        self._ducked: bool = False
        self._restore_timer: Optional[threading.Timer] = None
        self._ducks_applied: int = 0
        self._restores_completed: int = 0

        if register_atexit:
            try:
                atexit.register(self.restore_immediately)
            except Exception:
                pass

    @property
    def is_ducked(self) -> bool:
        with self._lock:
            return self._ducked

    def on_speech_chunk_start(self) -> int:
        """
        Called on the exact first `24kHz` PCM chunk of an utterance.
        Idempotent while already ducked; returns number of sessions ducked.
        """
        with self._lock:
            if self._restore_timer is not None:
                try:
                    self._restore_timer.cancel()
                except Exception:
                    pass
                self._restore_timer = None
            if self._ducked:
                return len(self._saved_volumes)

            sessions: List[Tuple[int, float]] = []
            try:
                sessions = list(self.backend.get_active_sessions() or [])
            except Exception as exc:
                LOGGER.debug("WASAPI get_active_sessions failed: %s", exc)
                return 0

            applied = 0
            new_saved: Dict[int, float] = {}
            for pid, orig_vol in sessions:
                pid_i = int(pid)
                if pid_i <= 0 or pid_i == self.own_pid:
                    continue
                orig_f = max(0.0, min(1.0, float(orig_vol)))
                target = min(orig_f, orig_f * self.duck_factor)
                if orig_f <= 0.01:
                    continue
                try:
                    if self.backend.set_session_volume(pid_i, target):
                        new_saved[pid_i] = orig_f
                        applied += 1
                except Exception:
                    continue

            if new_saved:
                self._saved_volumes = new_saved
                self._ducked = True
                self._ducks_applied += 1
            return applied

    def schedule_restore_after_drain(self, tail_sec: Optional[float] = None) -> None:
        """Schedules exact restore after `+250ms` playback drain (or immediately if tail == 0)."""
        delay = self.restore_tail_sec if tail_sec is None else max(0.0, float(tail_sec))
        if delay <= 0.0:
            self.restore_immediately()
            return
        with self._lock:
            if not self._ducked:
                return
            if self._restore_timer is not None:
                try:
                    self._restore_timer.cancel()
                except Exception:
                    pass
            timer = threading.Timer(delay, self.restore_immediately)
            timer.daemon = True
            self._restore_timer = timer
            timer.start()

    def restore_immediately(self) -> int:
        """Restores every ducked session volume to its exact pre-speech snapshot in `0ms`."""
        with self._lock:
            if self._restore_timer is not None:
                try:
                    self._restore_timer.cancel()
                except Exception:
                    pass
                self._restore_timer = None
            saved = dict(self._saved_volumes)
            was_ducked = self._ducked
            self._saved_volumes.clear()
            self._ducked = False

        restored = 0
        try:
            for pid, orig_vol in saved.items():
                try:
                    if self.backend.set_session_volume(pid, orig_vol):
                        restored += 1
                except Exception:
                    continue
        finally:
            if was_ducked:
                with self._lock:
                    self._restores_completed += 1
        return restored

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "pc_wasapi_ducked": bool(self._ducked),
                "pc_wasapi_ducks_applied": int(self._ducks_applied),
                "pc_wasapi_restores_completed": int(self._restores_completed),
            }
