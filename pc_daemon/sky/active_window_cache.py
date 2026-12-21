"""
Ultra-Light Foreground Active-Window Context Cache (Sky-style zero scan lag).

Maintains a non-blocking, TTL-backed snapshot of the current foreground window
(hwnd, process name, window title, browser flag, optional cached URL) so incoming
Windows PC & Browser commands execute immediately (<0.1ms cache read) instead of
wasting 1-2 seconds scanning the entire desktop first.

Safety:
- Zero `shell=True` subprocesses.
- Non-Windows safe fallback for Linux CI.
- Thread-safe with `threading.RLock`.
"""

from __future__ import annotations

import sys
import threading
import time
from dataclasses import dataclass
from typing import Any, Callable, Dict, Optional

BROWSER_PROCESSES = frozenset({
    "chrome.exe", "msedge.exe", "brave.exe", "firefox.exe", "opera.exe",
    "google-chrome", "chromium", "microsoft-edge", "firefox", "brave",
})


@dataclass(frozen=True)
class ActiveWindowSnapshot:
    hwnd: int = 0
    process_name: str = ""
    window_title: str = ""
    browser_url: str = ""
    is_browser: bool = False
    is_explorer: bool = False
    updated_at_ms: int = 0

    def age_ms(self, now_ms: Optional[int] = None) -> int:
        ref = int(now_ms if now_ms is not None else time.time() * 1000)
        return max(0, ref - self.updated_at_ms) if self.updated_at_ms > 0 else 10**9

    def is_fresh(self, ttl_ms: int = 1_500, now_ms: Optional[int] = None) -> bool:
        return self.updated_at_ms > 0 and self.age_ms(now_ms) <= ttl_ms

    def to_dict(self) -> Dict[str, Any]:
        return {
            "hwnd": self.hwnd,
            "processName": self.process_name,
            "windowTitle": self.window_title,
            "browserUrl": self.browser_url,
            "isBrowser": self.is_browser,
            "isExplorer": self.is_explorer,
            "updatedAtMs": self.updated_at_ms,
        }


def _default_probe_foreground() -> ActiveWindowSnapshot:
    now_ms = int(time.time() * 1000)
    if sys.platform != "win32":
        return ActiveWindowSnapshot(updated_at_ms=now_ms)
    try:
        import ctypes

        user32 = ctypes.windll.user32
        hwnd = int(user32.GetForegroundWindow() or 0)
        if not hwnd:
            return ActiveWindowSnapshot(updated_at_ms=now_ms)
        length = int(user32.GetWindowTextLengthW(hwnd) or 0)
        title = ""
        if length > 0:
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            title = str(buf.value or "").strip()
        pid = ctypes.c_ulong(0)
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        proc_name = ""
        if pid.value:
            try:
                import psutil  # type: ignore

                proc_name = str(psutil.Process(pid.value).name() or "").strip().lower()
            except Exception:
                proc_name = ""
        is_browser = proc_name in BROWSER_PROCESSES or any(
            tok in title.lower() for tok in ("google chrome", "microsoft edge", "brave", "mozilla firefox")
        )
        is_explorer = proc_name in ("explorer.exe", "explorer") or title.lower().endswith("file explorer")
        return ActiveWindowSnapshot(
            hwnd=hwnd,
            process_name=proc_name,
            window_title=title[:240],
            is_browser=is_browser,
            is_explorer=is_explorer,
            updated_at_ms=now_ms,
        )
    except Exception:
        return ActiveWindowSnapshot(updated_at_ms=now_ms)


class ActiveWindowContextCache:
    """Thread-safe TTL cache serving `<0.1ms` foreground window context."""

    def __init__(
        self,
        ttl_ms: int = 1_500,
        probe_fn: Optional[Callable[[], ActiveWindowSnapshot]] = None,
    ) -> None:
        self._ttl_ms = max(150, int(ttl_ms))
        self._probe_fn = probe_fn or _default_probe_foreground
        self._lock = threading.RLock()
        self._snapshot: ActiveWindowSnapshot = ActiveWindowSnapshot()

    def get(self, *, force_refresh: bool = False, now_ms: Optional[int] = None) -> ActiveWindowSnapshot:
        with self._lock:
            if not force_refresh and self._snapshot.is_fresh(self._ttl_ms, now_ms=now_ms):
                return self._snapshot
        snap = self._probe_fn()
        with self._lock:
            self._snapshot = snap
            return snap

    def update(self, snapshot: ActiveWindowSnapshot) -> ActiveWindowSnapshot:
        with self._lock:
            self._snapshot = snapshot
            return snapshot

    def invalidate(self) -> None:
        with self._lock:
            self._snapshot = ActiveWindowSnapshot()
