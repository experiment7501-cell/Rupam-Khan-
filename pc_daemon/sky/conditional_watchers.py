"""
Wave 5B-1 — Real-Time Download Inspector & Background Conditional Watchers (`conditional_watchers.py`).

Supports:
- `inspect_active_downloads(directory)`: Tier 0 instant `.crdownload`/`.part`/`.tmp`/`.opdownload`
  inspector returning real-time byte counts, growth rate, stall state, and completed files.
- `watch_download`: tracks completion with 2 consecutive stable-size polls AND transient
  `PermissionError` post-rename retry (Windows Defender scan lock resilience!).
- `watch_file`: file created / modified / pattern matched.
- `watch_process_exit`: uses `is_process_alive_safe` (NEVER `os.kill(pid, 0)` on Windows!).
- `watch_window`: waits for a window title matching substring/pattern.
- `watch_page_change`: waits for browser page text/URL change via injectable probe.
Emits structured one-shot events back to One-Soul / optional chained follow-up job callback.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import logging
from pathlib import Path
import secrets
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall
from .risk_gate_and_undo import is_sensitive_or_system_path
from .desktop_guards import is_process_alive_safe

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.watchers")

PARTIAL_DOWNLOAD_SUFFIXES = (".crdownload", ".part", ".tmp", ".opdownload", ".partial", ".download")
VALID_WATCH_KINDS = ("watch_download", "watch_file", "watch_process_exit", "watch_window", "watch_page_change")


def is_partial_download_file(path: Path) -> bool:
    name = path.name.lower()
    return any(name.endswith(s) for s in PARTIAL_DOWNLOAD_SUFFIXES)


def inspect_active_downloads(
    directory: Path,
    *,
    previous_sizes: Optional[Dict[str, Tuple[int, float]]] = None,
    stall_after_sec: float = 20.0,
    now_mono: Optional[float] = None,
) -> Dict[str, Any]:
    """
    Tier 0 real-time download inspector (zero browser UI overhead).
    Returns active partial downloads with byte counts, bytes/sec growth rate, stall flags,
    and finalized non-partial files.
    """
    target_dir = Path(directory)
    if not target_dir.is_dir():
        return {"ok": False, "error_code": "DIR_NOT_FOUND", "active": [], "completed": []}
    now = time.monotonic() if now_mono is None else float(now_mono)
    prev = previous_sizes or {}
    active: List[Dict[str, Any]] = []
    completed: List[Dict[str, Any]] = []
    snapshot_sizes: Dict[str, Tuple[int, float]] = {}
    try:
        entries = list(target_dir.iterdir())
    except OSError as exc:
        return {"ok": False, "error_code": "DIR_READ_ERROR", "message": str(exc), "active": [], "completed": []}

    for entry in entries:
        if not entry.is_file():
            continue
        try:
            st = entry.stat()
            size = int(st.st_size)
        except OSError:
            continue
        snapshot_sizes[entry.name] = (size, now)
        if is_partial_download_file(entry):
            prev_size, prev_t = prev.get(entry.name, (size, now))
            dt = max(0.001, now - prev_t)
            rate = max(0.0, float(size - prev_size) / dt) if entry.name in prev else 0.0
            stalled = (entry.name in prev) and (size == prev_size) and ((now - prev_t) >= stall_after_sec)
            active.append(
                {
                    "name": entry.name,
                    "path": str(entry),
                    "bytes": size,
                    "bytesPerSec": round(rate, 1),
                    "stalled": stalled,
                }
            )
        else:
            completed.append({"name": entry.name, "path": str(entry), "bytes": size})
    return {
        "ok": True,
        "directory": str(target_dir),
        "active": active,
        "completed": completed,
        "snapshot": snapshot_sizes,
    }


def verify_file_readable_with_retry(
    path: Path,
    *,
    retries: int = 5,
    retry_delay_sec: float = 0.08,
    opener: Callable[[Path], Any] = lambda p: open(p, "rb"),
) -> bool:
    """Handles transient Windows Defender post-rename `PermissionError` locks cleanly."""
    ev = threading.Event()
    for attempt in range(max(1, int(retries))):
        try:
            fh = opener(path)
            try:
                fh.read(1)
            finally:
                fh.close()
            return True
        except PermissionError:
            if attempt + 1 >= retries:
                return False
            ev.wait(retry_delay_sec * (attempt + 1))
        except OSError:
            return False
    return False


@dataclass
class _CondWatcher:
    watcher_id: str
    kind: str
    target: str
    label: str
    stop_event: threading.Event
    thread: Optional[threading.Thread] = None
    fired: bool = False
    meta: Dict[str, Any] = field(default_factory=dict)
    baseline_files: Dict[str, Tuple[int, int]] = field(default_factory=dict)
    candidate_name: str = ""
    candidate_size: int = -1
    stable_polls: int = 0
    initial_page_fingerprint: str = ""
    expected_create_time: Optional[float] = None


class ConditionalWatcherManager:
    """Lightweight cancellable background event watchers for real-life automation triggers."""

    def __init__(
        self,
        *,
        firewall: Optional[PcPrivacyFirewall] = None,
        on_event: Optional[Callable[[Dict[str, Any]], Any]] = None,
        on_chain_trigger: Optional[Callable[[Dict[str, Any]], Any]] = None,
        poll_interval_sec: float = 0.25,
        process_alive_fn: Callable[[int, Optional[float]], bool] = is_process_alive_safe,
        window_titles_fn: Optional[Callable[[], List[str]]] = None,
        page_fingerprint_fn: Optional[Callable[[str], str]] = None,
        file_readable_fn: Callable[[Path], bool] = verify_file_readable_with_retry,
    ) -> None:
        self._lock = threading.RLock()
        self.firewall = firewall or PcPrivacyFirewall()
        self._on_event = on_event
        self._on_chain_trigger = on_chain_trigger
        self.poll_interval_sec = max(0.02, float(poll_interval_sec))
        self._process_alive_fn = process_alive_fn
        self._window_titles_fn = window_titles_fn
        self._page_fingerprint_fn = page_fingerprint_fn
        self._file_readable_fn = file_readable_fn
        self._watchers: Dict[str, _CondWatcher] = {}

    def arm(
        self,
        *,
        kind: str,
        target: str,
        label: str = "",
        watcher_id: Optional[str] = None,
        follow_up_job: Optional[Dict[str, Any]] = None,
        expected_create_time: Optional[float] = None,
        pattern: str = "",
        start_thread: bool = True,
    ) -> Dict[str, Any]:
        norm_kind = str(kind or "").strip().lower()
        if norm_kind not in VALID_WATCH_KINDS:
            return {"ok": False, "error_code": "INVALID_WATCH_KIND", "kind": norm_kind}
        if norm_kind in ("watch_download", "watch_file") and is_sensitive_or_system_path(target):
            return {"ok": False, "error_code": "SENSITIVE_OR_SYSTEM_PATH", "target": target}

        wid = (watcher_id or f"cw_{secrets.token_hex(5)}").strip()
        baseline: Dict[str, Tuple[int, int]] = {}
        if norm_kind == "watch_download":
            p = Path(target)
            if p.is_dir():
                for e in p.iterdir():
                    if e.is_file() and not is_partial_download_file(e):
                        try:
                            st = e.stat()
                            baseline[e.name] = (int(st.st_size), int(st.st_mtime_ns))
                        except OSError:
                            pass
        elif norm_kind == "watch_file":
            p = Path(target)
            if p.is_file():
                try:
                    st = p.stat()
                    baseline[p.name] = (int(st.st_size), int(st.st_mtime_ns))
                except OSError:
                    pass

        init_fp = ""
        if norm_kind == "watch_page_change" and self._page_fingerprint_fn is not None:
            try:
                init_fp = str(self._page_fingerprint_fn(target) or "")
            except Exception:
                init_fp = ""

        w = _CondWatcher(
            watcher_id=wid,
            kind=norm_kind,
            target=str(target),
            label=self.firewall.scrub_text(label or target).sanitized_text[:160],
            stop_event=threading.Event(),
            meta={"followUpJob": follow_up_job, "pattern": str(pattern or "")},
            baseline_files=baseline,
            initial_page_fingerprint=init_fp,
            expected_create_time=expected_create_time,
        )
        with self._lock:
            self._watchers[wid] = w

        if start_thread:
            t = threading.Thread(target=self._loop, args=(w,), name=f"jarvis_cw_{wid}", daemon=True)
            w.thread = t
            t.start()

        return {"ok": True, "watcher_id": wid, "kind": norm_kind, "target": str(target)}

    def list_active(self) -> List[Dict[str, Any]]:
        with self._lock:
            return [
                {"watcher_id": w.watcher_id, "kind": w.kind, "target": w.target, "label": w.label}
                for w in self._watchers.values()
                if not w.fired
            ]

    def cancel(self, watcher_id: str) -> bool:
        with self._lock:
            w = self._watchers.pop(str(watcher_id), None)
        if w is None:
            return False
        w.stop_event.set()
        if w.thread is not None and w.thread.is_alive() and w.thread is not threading.current_thread():
            w.thread.join(timeout=1.0)
        return True

    def cancel_all(self) -> int:
        with self._lock:
            items = list(self._watchers.values())
            self._watchers.clear()
        for w in items:
            w.stop_event.set()
        for w in items:
            if w.thread is not None and w.thread.is_alive() and w.thread is not threading.current_thread():
                w.thread.join(timeout=1.0)
        return len(items)

    def _loop(self, w: _CondWatcher) -> None:
        while not w.stop_event.is_set():
            ev = self.poll_once(w.watcher_id)
            if ev is not None:
                return
            w.stop_event.wait(self.poll_interval_sec)

    def poll_once(self, watcher_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            w = self._watchers.get(watcher_id)
            if w is None or w.fired:
                return None

        summary = ""
        artifact_path = ""
        if w.kind == "watch_download":
            p = Path(w.target)
            if p.is_dir():
                for entry in sorted(p.iterdir(), key=lambda x: x.name):
                    if not entry.is_file() or is_partial_download_file(entry):
                        continue
                    try:
                        st = entry.stat()
                        size = int(st.st_size)
                        mtime = int(st.st_mtime_ns)
                    except OSError:
                        continue
                    if size <= 0:
                        continue
                    if w.baseline_files.get(entry.name) == (size, mtime):
                        continue
                    if w.candidate_name == entry.name and w.candidate_size == size:
                        w.stable_polls += 1
                    else:
                        w.candidate_name = entry.name
                        w.candidate_size = size
                        w.stable_polls = 1
                    if w.stable_polls >= 2 and self._file_readable_fn(entry):
                        summary = f"Download complete: {entry.name} ({size} bytes)."
                        artifact_path = str(entry)
                    break

        elif w.kind == "watch_file":
            p = Path(w.target)
            pat = str(w.meta.get("pattern") or "")
            if p.is_file():
                try:
                    st = p.stat()
                    prev = w.baseline_files.get(p.name)
                    if prev != (int(st.st_size), int(st.st_mtime_ns)):
                        if not pat:
                            summary = f"File ready: {p.name} ({st.st_size} bytes)."
                            artifact_path = str(p)
                        else:
                            txt = p.read_text(encoding="utf-8", errors="replace")
                            if pat in txt:
                                summary = f"Pattern '{pat}' matched in {p.name}."
                                artifact_path = str(p)
                except OSError:
                    pass

        elif w.kind == "watch_process_exit":
            try:
                pid = int(w.target)
            except ValueError:
                pid = 0
            if pid > 0 and not self._process_alive_fn(pid, w.expected_create_time):
                summary = f"Process {pid} exited ({w.label})."

        elif w.kind == "watch_window":
            if self._window_titles_fn is not None:
                needle = w.target.lower()
                for title in self._window_titles_fn() or []:
                    if needle in str(title).lower():
                        summary = f"Window appeared: {title}."
                        break

        elif w.kind == "watch_page_change":
            if self._page_fingerprint_fn is not None:
                cur_fp = str(self._page_fingerprint_fn(w.target) or "")
                if cur_fp and cur_fp != w.initial_page_fingerprint:
                    summary = f"Page changed for target '{w.target}'."

        if not summary:
            return None

        with self._lock:
            if w.fired:
                return None
            w.fired = True
            self._watchers.pop(watcher_id, None)
        w.stop_event.set()

        event = {
            "type": "conditional_watcher_event",
            "watcher_id": w.watcher_id,
            "kind": w.kind,
            "target": w.target,
            "label": w.label,
            "summary": self.firewall.scrub_text(summary).sanitized_text,
            "artifactPath": artifact_path,
            "followUpJob": w.meta.get("followUpJob"),
            "timestamp_ms": int(time.time() * 1000),
        }
        if self._on_event is not None:
            try:
                self._on_event(event)
            except Exception as exc:
                LOGGER.debug("Watcher event emit error: %s", exc)
        if w.meta.get("followUpJob") and self._on_chain_trigger is not None:
            try:
                self._on_chain_trigger(event)
            except Exception as exc:
                LOGGER.debug("Watcher follow-up trigger error: %s", exc)
        return event
