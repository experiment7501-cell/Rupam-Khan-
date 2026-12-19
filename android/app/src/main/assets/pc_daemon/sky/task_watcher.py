"""
JARVIS V7.5 ("Sky-Mode") Wave 5 — 3-Mode Deduplicated 3.0s Debounced Task Watcher
(`pc_daemon/sky/task_watcher.py`).

Supports all 3 real-world watch modes (bounded max 8 concurrent, deduped by `(mode, target)`):
1. `download_dir`: dynamically resolves Windows Known Folder Downloads via lazy `ctypes`
   `shell32.SHGetKnownFolderPath` (`FOLDERID_Downloads` + guaranteed `CoTaskMemFree`),
   falling back to `Path.home() / "Downloads"` on POSIX/CI, or accepts any safe directory.
2. `exact_file`: watches a specific export/render path until temp suffix clears, size > 0,
   unchanged for `3.0s`, and lock-free (`WinError 32` check).
3. `process_exit`: PID-reuse-safe `(pid, create_time)` watcher using lazy `psutil` behind
   `ProcessWatcherBackend`.

Guarantees:
- Privacy firewall rejects sensitive/system paths (`.ssh`, `System32`, `.env`, etc.).
- Single-shot auto-disarm immediately after emitting `"sky_task_watcher_event"`.
- Zero leaked threads on `cancel_all()` / `Esc x 2` / daemon stop.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
import logging
import os
from pathlib import Path
import secrets
import sys
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall
from .protocols import ProcessWatcherBackend
from .risk_gate_and_undo import is_sensitive_or_system_path


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.task_watcher")

MAX_CONCURRENT_WATCHERS = 8
DEFAULT_STABILITY_SEC = 3.0
DEFAULT_POLL_INTERVAL_SEC = 0.5
TEMP_PARTIAL_SUFFIXES = (".crdownload", ".part", ".opdownload", ".tmp", ".download", ".partial")
VALID_WATCH_MODES = ("download_dir", "exact_file", "process_exit")


def normalize_watch_path(raw: str) -> str:
    return str(raw or "").strip().replace("\\", "/")


def resolve_downloads_folder_dynamic() -> Path:
    """Dynamically resolves Windows Known Folder Downloads via lazy ctypes; falls back to Path.home()/Downloads."""
    if sys.platform == "win32":
        try:
            import ctypes
            from ctypes import wintypes

            class _GUID(ctypes.Structure):
                _fields_ = [
                    ("Data1", wintypes.DWORD),
                    ("Data2", wintypes.WORD),
                    ("Data3", wintypes.WORD),
                    ("Data4", ctypes.c_ubyte * 8),
                ]

            # FOLDERID_Downloads = {374DE290-123F-4565-9164-39C4925E467B}
            folder_id = _GUID(
                0x374DE290,
                0x123F,
                0x4565,
                (ctypes.c_ubyte * 8)(0x91, 0x64, 0x39, 0xC4, 0x92, 0x5E, 0x46, 0x7B),
            )
            path_ptr = ctypes.c_wchar_p()
            hr = ctypes.windll.shell32.SHGetKnownFolderPath(ctypes.byref(folder_id), 0, None, ctypes.byref(path_ptr))
            if hr == 0 and path_ptr.value:
                try:
                    return Path(str(path_ptr.value))
                finally:
                    ctypes.windll.ole32.CoTaskMemFree(path_ptr)
        except Exception as exc:
            LOGGER.debug("SHGetKnownFolderPath fallback used: %s", exc)
    return Path.home() / "Downloads"


def _is_temp_partial_file(path: Path) -> bool:
    name_low = path.name.lower()
    return any(name_low.endswith(suf) for suf in TEMP_PARTIAL_SUFFIXES)


def _is_file_lock_free(path: Path) -> bool:
    try:
        with open(path, "rb"):
            return True
    except OSError:
        return False


class LazyPsutilProcessBackend:
    """Lazy `psutil` implementation of `ProcessWatcherBackend` (zero top-level OS imports)."""

    def list_processes(self) -> List[Dict[str, Any]]:
        try:
            import psutil  # type: ignore

            out: List[Dict[str, Any]] = []
            for p in psutil.process_iter(["pid", "name", "create_time"]):
                try:
                    info = p.info
                    out.append(
                        {
                            "pid": int(info.get("pid") or 0),
                            "name": str(info.get("name") or ""),
                            "create_time": float(info.get("create_time") or 0.0),
                        }
                    )
                except Exception:
                    continue
            return out
        except Exception:
            return []

    def get_process_create_time(self, pid: int) -> Optional[float]:
        try:
            import psutil  # type: ignore

            return float(psutil.Process(int(pid)).create_time())
        except Exception:
            return None

    def is_process_alive(self, pid: int, expected_create_time: Optional[float] = None) -> bool:
        try:
            import psutil  # type: ignore

            p = psutil.Process(int(pid))
            if not p.is_running() or p.status() == psutil.STATUS_ZOMBIE:
                return False
            if expected_create_time is not None:
                actual = float(p.create_time())
                # Guard against Windows PID reuse!
                if abs(actual - float(expected_create_time)) > 1.0:
                    return False
            return True
        except Exception:
            return False


@dataclass
class _WatcherRecord:
    watcher_id: str
    mode: str
    target: str
    label: str
    dedup_key: Tuple[str, str]
    armed_at_mono: float
    resolved_path: Optional[Path] = None
    baseline_files: Optional[Dict[str, Tuple[int, int]]] = None
    candidate_file: Optional[Path] = None
    candidate_size: int = -1
    candidate_stable_since_mono: float = 0.0
    target_pid: int = 0
    target_create_time: Optional[float] = None
    stop_event: Optional[threading.Event] = None
    thread: Optional[threading.Thread] = None
    fired: bool = False


class DebouncedTaskWatcher:
    """3-mode, deduplicated, single-shot `3.0s`-debounced PC Task Watcher."""

    def __init__(
        self,
        *,
        process_backend: Optional[ProcessWatcherBackend] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        downloads_resolver: Callable[[], Path] = resolve_downloads_folder_dynamic,
        on_event_emit: Optional[Callable[[Dict[str, Any]], Any]] = None,
        stability_sec: float = DEFAULT_STABILITY_SEC,
        poll_interval_sec: float = DEFAULT_POLL_INTERVAL_SEC,
        max_watchers: int = MAX_CONCURRENT_WATCHERS,
        clock_fn: Callable[[], float] = time.monotonic,
        wall_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
    ) -> None:
        self._lock = threading.RLock()
        self.process_backend = process_backend or LazyPsutilProcessBackend()
        self.firewall = firewall or PcPrivacyFirewall()
        self._downloads_resolver = downloads_resolver
        self._on_event_emit = on_event_emit
        self.stability_sec = max(0.05, float(stability_sec))
        self.poll_interval_sec = max(0.02, float(poll_interval_sec))
        self.max_watchers = max(1, int(max_watchers))
        self._clock_fn = clock_fn
        self._wall_ms_fn = wall_ms_fn

        self._watchers: Dict[str, _WatcherRecord] = {}
        self._armed_count: int = 0
        self._fired_count: int = 0
        self._cancelled_count: int = 0

    def set_event_emitter(self, cb: Optional[Callable[[Dict[str, Any]], Any]]) -> None:
        with self._lock:
            self._on_event_emit = cb

    def _emit(self, payload: Dict[str, Any]) -> None:
        with self._lock:
            cb = self._on_event_emit
        if cb is not None:
            try:
                cb(payload)
            except Exception as exc:
                LOGGER.debug("TaskWatcher emit failed: %s", exc)

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "task_watchers_armed": self._armed_count,
                "task_watchers_fired": self._fired_count,
                "task_watchers_cancelled": self._cancelled_count,
            }

    def active_watcher_ids(self) -> List[str]:
        with self._lock:
            return list(self._watchers.keys())

    def _is_path_allowed(self, p: Path) -> bool:
        norm = normalize_watch_path(str(p))
        if is_sensitive_or_system_path(str(p)):
            return False
        low = norm.lower()
        for bad in ("/.ssh", "/.env", "credentials", "/system32", "/windows/system32"):
            if bad in low:
                return False
        return True

    def arm(
        self,
        *,
        mode: str,
        target: str = "",
        label: str = "",
        watcher_id: Optional[str] = None,
        start_thread: bool = True,
    ) -> Dict[str, Any]:
        norm_mode = str(mode or "").strip().lower()
        if norm_mode not in VALID_WATCH_MODES:
            return {"ok": False, "error": "INVALID_WATCH_MODE", "mode": norm_mode}

        raw_target = str(target or "").strip()
        resolved_path: Optional[Path] = None
        target_pid = 0
        target_create_time: Optional[float] = None
        norm_target_key = normalize_watch_path(raw_target).lower()

        if norm_mode == "download_dir":
            if not raw_target or raw_target.lower() == "default":
                resolved_path = self._downloads_resolver()
            else:
                resolved_path = Path(raw_target)
            if not self._is_path_allowed(resolved_path):
                return {"ok": False, "error": "SENSITIVE_OR_SYSTEM_PATH", "target": normalize_watch_path(str(resolved_path))}
            norm_target_key = normalize_watch_path(str(resolved_path)).lower()
            raw_target = normalize_watch_path(str(resolved_path))
        elif norm_mode == "exact_file":
            if not raw_target:
                return {"ok": False, "error": "TARGET_REQUIRED"}
            resolved_path = Path(raw_target)
            if not self._is_path_allowed(resolved_path):
                return {"ok": False, "error": "SENSITIVE_OR_SYSTEM_PATH", "target": normalize_watch_path(str(resolved_path))}
            norm_target_key = normalize_watch_path(str(resolved_path)).lower()
            raw_target = normalize_watch_path(str(resolved_path))
        elif norm_mode == "process_exit":
            if not raw_target:
                return {"ok": False, "error": "TARGET_REQUIRED"}
            if raw_target.isdigit():
                target_pid = int(raw_target)
                target_create_time = self.process_backend.get_process_create_time(target_pid)
                norm_target_key = f"pid:{target_pid}"
            else:
                low_name = raw_target.lower()
                for proc in self.process_backend.list_processes() or []:
                    pname = str(proc.get("name") or "").lower()
                    if low_name in pname:
                        target_pid = int(proc.get("pid") or 0)
                        target_create_time = proc.get("create_time")
                        if target_create_time is not None:
                            target_create_time = float(target_create_time)
                        break
                if target_pid <= 0:
                    return {"ok": False, "error": "PROCESS_NOT_FOUND", "target": raw_target}
                norm_target_key = f"pid:{target_pid}"

        dedup_key = (norm_mode, norm_target_key)
        clean_label = self.firewall.scrub_text(label or os.path.basename(raw_target) or norm_mode).sanitized_text.strip()

        with self._lock:
            # Deduplicate by normalized (mode, target): reuse/update existing watcher instead of duplicating
            for existing in self._watchers.values():
                if existing.dedup_key == dedup_key and not existing.fired:
                    if clean_label:
                        existing.label = clean_label
                    return {
                        "ok": True,
                        "deduplicated": True,
                        "watcher_id": existing.watcher_id,
                        "mode": existing.mode,
                        "target": existing.target,
                        "label": existing.label,
                    }

            if len(self._watchers) >= self.max_watchers:
                return {"ok": False, "error": "MAX_WATCHERS_REACHED", "max": self.max_watchers}

            wid = (watcher_id or f"w_{secrets.token_hex(5)}").strip()
            baseline: Optional[Dict[str, Tuple[int, int]]] = None
            if norm_mode == "download_dir" and resolved_path is not None and resolved_path.is_dir():
                baseline = {}
                try:
                    for entry in resolved_path.iterdir():
                        if entry.is_file() and not _is_temp_partial_file(entry):
                            st = entry.stat()
                            baseline[entry.name] = (int(st.st_size), int(st.st_mtime_ns))
                except OSError:
                    pass

            rec = _WatcherRecord(
                watcher_id=wid,
                mode=norm_mode,
                target=raw_target,
                label=clean_label,
                dedup_key=dedup_key,
                armed_at_mono=float(self._clock_fn()),
                resolved_path=resolved_path,
                baseline_files=baseline,
                target_pid=target_pid,
                target_create_time=target_create_time,
                stop_event=threading.Event(),
            )
            self._watchers[wid] = rec
            self._armed_count += 1

        if start_thread:
            t = threading.Thread(
                target=self._run_watcher_loop,
                args=(rec,),
                name=f"jarvis_task_watcher_{wid}",
                daemon=True,
            )
            rec.thread = t
            t.start()

        return {
            "ok": True,
            "deduplicated": False,
            "watcher_id": wid,
            "mode": norm_mode,
            "target": raw_target,
            "label": clean_label,
        }

    def disarm(self, watcher_id: str) -> Dict[str, Any]:
        wid = str(watcher_id or "").strip()
        if wid == "*":
            cancelled = self.cancel_all(reason="USER_DISARM")
            return {"ok": True, "cancelled": cancelled, "watcher_id": "*"}
        rec: Optional[_WatcherRecord] = None
        with self._lock:
            rec = self._watchers.pop(wid, None)
            if rec is not None and not rec.fired:
                self._cancelled_count += 1
        if rec is None:
            return {"ok": False, "error": "WATCHER_NOT_FOUND", "watcher_id": wid}
        if rec.stop_event is not None:
            rec.stop_event.set()
        if rec.thread is not None and rec.thread.is_alive() and rec.thread is not threading.current_thread():
            rec.thread.join(timeout=1.5)
        return {"ok": True, "cancelled": 1, "watcher_id": wid}

    def cancel_all(self, reason: str = "ESC_DOUBLE_TAP") -> int:
        with self._lock:
            recs = list(self._watchers.values())
            self._watchers.clear()
            for r in recs:
                if not r.fired:
                    self._cancelled_count += 1
        for r in recs:
            if r.stop_event is not None:
                r.stop_event.set()
        for r in recs:
            if r.thread is not None and r.thread.is_alive() and r.thread is not threading.current_thread():
                r.thread.join(timeout=1.5)
        return len(recs)

    def _run_watcher_loop(self, rec: _WatcherRecord) -> None:
        stop = rec.stop_event
        assert stop is not None
        while not stop.is_set():
            ev = self.poll_watcher(rec.watcher_id)
            if ev is not None:
                return
            stop.wait(self.poll_interval_sec)

    def poll_watcher(self, watcher_id: str) -> Optional[Dict[str, Any]]:
        """Single deterministic poll tick (used by background thread AND 0-sleep unit tests)."""
        with self._lock:
            rec = self._watchers.get(watcher_id)
            if rec is None or rec.fired:
                return None

        now_m = float(self._clock_fn())
        fired_summary: Optional[str] = None
        fired_target: str = rec.target

        if rec.mode == "exact_file" and rec.resolved_path is not None:
            p = rec.resolved_path
            if p.exists() and p.is_file() and not _is_temp_partial_file(p):
                try:
                    size = int(p.stat().st_size)
                except OSError:
                    size = 0
                if size > 0 and _is_file_lock_free(p):
                    if rec.candidate_file == p and rec.candidate_size == size:
                        if (now_m - rec.candidate_stable_since_mono) >= self.stability_sec:
                            fired_summary = f"{p.name} ready ({size} bytes)."
                            fired_target = normalize_watch_path(str(p))
                    else:
                        rec.candidate_file = p
                        rec.candidate_size = size
                        rec.candidate_stable_since_mono = now_m
                else:
                    rec.candidate_size = -1
            else:
                rec.candidate_size = -1

        elif rec.mode == "download_dir" and rec.resolved_path is not None and rec.resolved_path.is_dir():
            baseline = rec.baseline_files or {}
            try:
                entries = list(rec.resolved_path.iterdir())
            except OSError:
                entries = []
            # Pick first newly finalized non-temp file
            candidate: Optional[Tuple[Path, int]] = None
            for entry in entries:
                if not entry.is_file() or _is_temp_partial_file(entry):
                    continue
                try:
                    st = entry.stat()
                    size = int(st.st_size)
                    mtime = int(st.st_mtime_ns)
                except OSError:
                    continue
                if size <= 0:
                    continue
                prev = baseline.get(entry.name)
                if prev is not None and prev == (size, mtime):
                    continue
                if _is_file_lock_free(entry):
                    candidate = (entry, size)
                    break
            if candidate is not None:
                cpath, csize = candidate
                if rec.candidate_file == cpath and rec.candidate_size == csize:
                    if (now_m - rec.candidate_stable_since_mono) >= self.stability_sec:
                        fired_summary = f"Download finished: {cpath.name} ({csize} bytes)."
                        fired_target = normalize_watch_path(str(cpath))
                else:
                    rec.candidate_file = cpath
                    rec.candidate_size = csize
                    rec.candidate_stable_since_mono = now_m

        elif rec.mode == "process_exit":
            alive = False
            try:
                alive = bool(
                    self.process_backend.is_process_alive(rec.target_pid, rec.target_create_time)
                )
            except Exception:
                alive = False
            if not alive:
                fired_summary = f"Process completed: {rec.label}."

        if fired_summary is None:
            return None

        # Single-shot auto-disarm!
        with self._lock:
            if rec.fired:
                return None
            rec.fired = True
            self._watchers.pop(watcher_id, None)
            self._fired_count += 1
        if rec.stop_event is not None:
            rec.stop_event.set()

        event = {
            "type": "sky_task_watcher_event",
            "watcher_id": rec.watcher_id,
            "mode": rec.mode,
            "target": fired_target,
            "label": rec.label,
            "status": "completed",
            "summary": self.firewall.scrub_text(fired_summary).sanitized_text,
            "timestamp_ms": int(self._wall_ms_fn()),
        }
        self._emit(event)
        return event
