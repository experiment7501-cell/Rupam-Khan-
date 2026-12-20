"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — Single-Instance Guard (`instance_guard.py`).

Uses a Windows Named Mutex (`Local\\JARVIS_PC_Daemon_SingleInstance_V75`, lazy `ctypes`)
plus atomic `jarvis_daemon.pid.json` containing `(pid, create_time, install_dir, manual_enabled)`.
On non-Windows headless CI, falls back cleanly to a non-blocking atomic PID lockfile
so unit tests verify duplicate-launch prevention deterministically.
"""

from __future__ import annotations

import json
import os
from pathlib import Path
import threading
import time
from typing import Any, Callable, Dict, Optional


MUTEX_NAME = r"Local\JARVIS_PC_Daemon_SingleInstance_V75"
ERROR_ALREADY_EXISTS = 183


class InstanceGuard:
    """Guarantees strictly one live JARVIS PC daemon instance and tracks `manual_enabled`."""

    def __init__(
        self,
        pid_file: Optional[Path] = None,
        install_dir: Optional[Path] = None,
        mutex_name: str = MUTEX_NAME,
        pid_alive_fn: Optional[Callable[[int, float], bool]] = None,
        clock_fn: Callable[[], float] = time.time,
    ) -> None:
        self._lock = threading.RLock()
        self.install_dir = Path(install_dir) if install_dir is not None else Path(__file__).resolve().parent.parent
        self.pid_file = Path(pid_file) if pid_file is not None else (self.install_dir / "jarvis_daemon.pid.json")
        self.mutex_name = mutex_name
        self._pid_alive_fn = pid_alive_fn
        self._clock_fn = clock_fn
        self._mutex_handle: Optional[int] = None
        self._acquired: bool = False
        self._create_time: float = float(self._clock_fn())

    def _is_pid_alive(self, pid: int, create_time: float) -> bool:
        if self._pid_alive_fn is not None:
            return bool(self._pid_alive_fn(pid, create_time))
        if pid <= 0 or pid == os.getpid():
            return False
        try:
            import psutil

            if not psutil.pid_exists(pid):
                return False
            proc = psutil.Process(pid)
            if create_time > 0.0 and abs(float(proc.create_time()) - create_time) > 3.0:
                return False
            return True
        except Exception:
            try:
                os.kill(pid, 0)
                return True
            except OSError:
                return False

    def read_metadata(self) -> Dict[str, Any]:
        try:
            if self.pid_file.exists():
                data = json.loads(self.pid_file.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    return data
        except Exception:
            pass
        return {}

    def is_manual_enabled(self, default: bool = True) -> bool:
        meta = self.read_metadata()
        val = meta.get("manual_enabled")
        return default if val is None else bool(val)

    def _write_metadata_atomic(self, payload: Dict[str, Any]) -> None:
        self.pid_file.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.pid_file.with_suffix(".pid.json.tmp")
        text = json.dumps(payload, indent=2, sort_keys=True)
        with open(tmp, "w", encoding="utf-8") as fh:
            fh.write(text)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp, self.pid_file)

    def acquire(self, manual_enabled: Optional[bool] = None) -> bool:
        with self._lock:
            if self._acquired:
                return True

            # Check existing live PID metadata first (cross-platform duplicate guard)
            existing = self.read_metadata()
            existing_pid = int(existing.get("pid") or 0)
            existing_ct = float(existing.get("create_time") or 0.0)
            if existing_pid > 0 and existing_pid != os.getpid() and self._is_pid_alive(existing_pid, existing_ct):
                return False

            # Acquire Windows named mutex lazily when on NT
            if os.name == "nt":
                try:
                    import ctypes

                    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
                    kernel32.CreateMutexW.argtypes = [ctypes.c_void_p, ctypes.c_bool, ctypes.c_wchar_p]
                    kernel32.CreateMutexW.restype = ctypes.c_void_p
                    handle = kernel32.CreateMutexW(None, False, self.mutex_name)
                    last_err = ctypes.get_last_error()
                    if not handle:
                        return False
                    if last_err == ERROR_ALREADY_EXISTS:
                        kernel32.CloseHandle(handle)
                        return False
                    self._mutex_handle = int(handle)
                except Exception:
                    return False

            keep_manual = bool(existing.get("manual_enabled", True)) if manual_enabled is None else bool(manual_enabled)
            self._create_time = float(self._clock_fn())
            self._write_metadata_atomic(
                {
                    "pid": os.getpid(),
                    "create_time": self._create_time,
                    "install_dir": str(self.install_dir),
                    "manual_enabled": keep_manual,
                }
            )
            self._acquired = True
            return True

    def set_manual_enabled(self, enabled: bool) -> None:
        with self._lock:
            meta = self.read_metadata()
            meta.setdefault("pid", os.getpid() if self._acquired else 0)
            meta.setdefault("create_time", self._create_time if self._acquired else 0.0)
            meta.setdefault("install_dir", str(self.install_dir))
            meta["manual_enabled"] = bool(enabled)
            self._write_metadata_atomic(meta)

    def release(self, clear_pid: bool = True) -> None:
        with self._lock:
            if clear_pid and self._acquired:
                meta = self.read_metadata()
                if int(meta.get("pid") or 0) == os.getpid():
                    meta["pid"] = 0
                    meta["create_time"] = 0.0
                    meta.setdefault("install_dir", str(self.install_dir))
                    meta.setdefault("manual_enabled", True)
                    try:
                        self._write_metadata_atomic(meta)
                    except OSError:
                        pass
            if os.name == "nt" and self._mutex_handle:
                try:
                    import ctypes

                    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
                    kernel32.CloseHandle(ctypes.c_void_p(self._mutex_handle))
                except Exception:
                    pass
                self._mutex_handle = None
            self._acquired = False
