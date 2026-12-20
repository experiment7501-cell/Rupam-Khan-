"""
JARVIS V7.5 Wave D — PC Diagnostics, Secret Redaction & Safe Windows UTF-8 Logging (`pc_diagnostics.py`).

Provides:
- `redact_secrets(text)` scrubbing Gemini API keys, Bearer tokens, and auth/pairing token values.
- `log_non_fatal(component, message, exc=None)` with rate-limiting/dedup and bounded 50-item ring.
- `safe_close(resource)` for deterministic socket/file/handle teardown.
- `SafeUtf8RotatingFileHandler` swallowing Windows `PermissionError` / WinError 32 rotation locks cleanly
  and enforcing `errors="replace"` for non-BMP emoji / Indic text safety under `pythonw.exe`.
- `cleanup_orphan_temp_files(data_dir, max_age_sec=86400)` removing stale `*.tmp` leftovers >24h old.
- `detect_sleep_wake_jump(prev_wall_s, prev_mono_s, now_wall_s, now_mono_s, threshold_s=30.0)`.
"""

from __future__ import annotations

from collections import deque
import logging
from logging.handlers import RotatingFileHandler
from pathlib import Path
import re
import threading
import time
from typing import Any, Deque, Dict, List, Optional, Tuple


MAX_DIAGNOSTIC_RING = 50
NON_FATAL_DEDUP_WINDOW_SEC = 10.0

_SECRET_PATTERNS: Tuple[Tuple[re.Pattern[str], str], ...] = (
    (re.compile(r"AIza[0-9A-Za-z_\-]{12,}"), "AIza***REDACTED***"),
    (re.compile(r"(?i)(bearer\s+)[A-Za-z0-9\-._~+/]+=*"), r"\1***REDACTED***"),
    (
        re.compile(r"""(?i)((?:api[_-]?key|token|secret|password|auth[_-]?token|pairing[_-]?token)\s*[:=]\s*["']?)[^\s"',;}]+"""),
        r"\1***REDACTED***",
    ),
)

_LOCK = threading.RLock()
_RING: Deque[Dict[str, Any]] = deque(maxlen=MAX_DIAGNOSTIC_RING)
_DEDUP_TIMESTAMPS: Dict[str, float] = {}


def redact_secrets(raw: str) -> str:
    text = str(raw or "")
    for pattern, repl in _SECRET_PATTERNS:
        text = pattern.sub(repl, text)
    return text


def log_non_fatal(
    component: str,
    message: str,
    exc: Optional[BaseException] = None,
    now_monotonic: Optional[float] = None,
    logger: Optional[logging.Logger] = None,
) -> bool:
    """
    Records a secret-redacted, rate-limited non-fatal diagnostic event into the bounded
    50-item ring and emits a warning log. Returns True if recorded, False if deduplicated.
    """
    clean_comp = (component or "PcDaemon").strip()[:48]
    clean_msg = redact_secrets(re.sub(r"\s+", " ", (message or "")).strip())[:180]
    exc_type = type(exc).__name__ if exc is not None else ""
    exc_msg = redact_secrets(str(exc))[:140] if exc is not None else ""
    dedup_key = f"{clean_comp}|{exc_type}|{clean_msg}"
    ts_mono = time.monotonic() if now_monotonic is None else float(now_monotonic)

    with _LOCK:
        prev = _DEDUP_TIMESTAMPS.get(dedup_key)
        if prev is not None and 0.0 <= (ts_mono - prev) < NON_FATAL_DEDUP_WINDOW_SEC:
            return False
        _DEDUP_TIMESTAMPS[dedup_key] = ts_mono
        while len(_DEDUP_TIMESTAMPS) > 128:
            oldest = next(iter(_DEDUP_TIMESTAMPS))
            _DEDUP_TIMESTAMPS.pop(oldest, None)
        entry = {
            "ts": round(time.time(), 3),
            "component": clean_comp,
            "message": clean_msg,
            "exceptionType": exc_type,
            "detail": exc_msg,
        }
        _RING.append(entry)

    target_logger = logger or logging.getLogger(f"jarvis.diag.{clean_comp}")
    if exc_msg:
        target_logger.warning("%s (%s: %s)", clean_msg, exc_type, exc_msg)
    else:
        target_logger.warning("%s", clean_msg)
    return True


def get_recent_diagnostics() -> List[Dict[str, Any]]:
    with _LOCK:
        return list(reversed(_RING))


def clear_diagnostics_for_testing() -> None:
    with _LOCK:
        _RING.clear()
        _DEDUP_TIMESTAMPS.clear()


def safe_close(resource: Any, component: str = "safe_close") -> None:
    if resource is None:
        return
    try:
        close_fn = getattr(resource, "close", None)
        if callable(close_fn):
            close_fn()
    except Exception as exc:
        log_non_fatal(component, "Resource close warning", exc)


class SafeUtf8RotatingFileHandler(RotatingFileHandler):
    """
    Windows-hardened RotatingFileHandler:
    - Opens log files with `encoding="utf-8"` and `errors="replace"` (zero UnicodeEncodeError).
    - Catches `PermissionError` (e.g., WinError 32 AV/log-viewer lock) during rollover without crashing.
    """

    def __init__(
        self,
        filename: str,
        maxBytes: int = 2 * 1024 * 1024,
        backupCount: int = 3,
    ) -> None:
        super().__init__(
            filename=filename,
            maxBytes=maxBytes,
            backupCount=backupCount,
            encoding="utf-8",
            errors="replace",
        )

    def doRollover(self) -> None:
        try:
            super().doRollover()
        except (PermissionError, OSError):
            # Another Windows handle briefly holds the log file; skip rollover cleanly until next write
            if self.stream is None:
                try:
                    self.stream = self._open()
                except OSError:
                    pass


def cleanup_orphan_temp_files(data_dir: Path, max_age_sec: float = 86_400.0, now_ts: Optional[float] = None) -> int:
    """Removes stale `*.tmp` orphan files older than `max_age_sec` inside `data_dir`."""
    if not data_dir.exists():
        return 0
    now_val = time.time() if now_ts is None else float(now_ts)
    removed = 0
    for candidate in data_dir.glob("*.tmp"):
        try:
            if not candidate.is_file():
                continue
            age = now_val - candidate.stat().st_mtime
            if age >= max_age_sec:
                candidate.unlink(missing_ok=True)
                removed += 1
        except OSError as exc:
            log_non_fatal("cleanup_tmp", f"Skipped locked temp file {candidate.name}", exc)
    return removed


def detect_sleep_wake_jump(
    prev_wall_s: float,
    prev_mono_s: float,
    now_wall_s: float,
    now_mono_s: float,
    threshold_s: float = 30.0,
) -> bool:
    """
    Returns True when wall-clock time jumped relative to monotonic time beyond `threshold_s`,
    indicating Windows Sleep/Hibernate resume or NTP clock step.
    """
    wall_delta = now_wall_s - prev_wall_s
    mono_delta = now_mono_s - prev_mono_s
    return abs(wall_delta - mono_delta) > threshold_s
