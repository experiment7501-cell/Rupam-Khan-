"""
Lightweight 0-polling, 1-time Pending Retry Queue for `pc_daemon` (parity with Android PendingRetryQueue).

Safety invariants:
- Strictly allows ONLY read-only/search requests (NEVER calls, messages, orders, file writes/deletes,
  settings mutations, or destructive actions).
- Hard 15-minute expiry (`DEFAULT_TTL_SEC = 900.0`), max 5 queued items, max 1 automatic attempt.
- Pure single-shot `asyncio` timer scheduling (zero background polling loops) and 100% headless-CI safe.
"""

from __future__ import annotations

import asyncio
from collections import deque
from dataclasses import dataclass
import logging
import secrets
import threading
import time
from typing import Any, Awaitable, Callable, Deque, Dict, List, Optional, Set

try:
    from ..bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - direct cwd=pc_daemon launch
    from bridge_security import attach_secret_redaction_filter, redact_secrets


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.pending_retry_queue")
attach_secret_redaction_filter(LOGGER)

READ_ONLY_SAFE_KINDS = frozenset({"web_search", "info_lookup", "weather_lookup", "read_status"})
DEFAULT_TTL_SEC = 900.0  # 15 minutes
DEFAULT_MAX_ENTRIES = 5
MAX_ATTEMPTS = 1
MAX_HISTORY_EVENTS = 32


@dataclass
class PcPendingRetryEntry:
    retry_id: str
    kind: str
    query: str
    language: str
    target_model_id: str
    created_at: float
    due_at: float
    expires_at: float
    attempts: int = 0

    def to_dict(self) -> Dict[str, Any]:
        return {
            "retryId": self.retry_id,
            "kind": self.kind,
            "query": self.query,
            "language": self.language,
            "targetModelId": self.target_model_id,
            "createdAt": self.created_at,
            "dueAt": self.due_at,
            "expiresAt": self.expires_at,
            "attempts": self.attempts,
        }


class PcPendingRetryQueue:
    """Single-shot event-driven retry queue for safe read-only PC lookups after transient 429 cooldowns."""

    def __init__(
        self,
        *,
        max_entries: int = DEFAULT_MAX_ENTRIES,
        ttl_sec: float = DEFAULT_TTL_SEC,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._max_entries = max(1, int(max_entries))
        self._ttl_sec = max(1.0, float(ttl_sec))
        self._clock = clock_fn
        self._lock = threading.RLock()
        self._entries: Dict[str, PcPendingRetryEntry] = {}
        self._scheduled_handles: Dict[str, asyncio.TimerHandle] = {}
        self._active_tasks: Set[asyncio.Task[Any]] = set()
        self._history: Deque[Dict[str, Any]] = deque(maxlen=MAX_HISTORY_EVENTS)
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._stop_event: threading.Event = threading.Event()
        self._running: bool = False
        self._dispatched_count: int = 0
        self._failure_count: int = 0
        self._last_error: str = ""

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def start(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> None:
        """Idempotent lifecycle start attaching the active event loop."""
        target_loop = loop
        if target_loop is None:
            try:
                target_loop = asyncio.get_running_loop()
            except RuntimeError:
                target_loop = None
        with self._lock:
            self._loop = target_loop
            self._running = True

    async def stop(self, timeout_sec: float = 1.5) -> None:
        """Idempotent async shutdown cancelling scheduled timers and strong-ref callback tasks."""
        with self._lock:
            self._running = False
            self._loop = None
            handles = list(self._scheduled_handles.values())
            self._scheduled_handles.clear()
            tasks = [t for t in self._active_tasks if not t.done()]
        for handle in handles:
            try:
                handle.cancel()
            except Exception as exc:
                LOGGER.debug("Retry timer cancel warning: %s", redact_secrets(exc))
        for task in tasks:
            task.cancel()
        if tasks:
            try:
                await asyncio.wait_for(
                    asyncio.gather(*tasks, return_exceptions=True),
                    timeout=max(0.2, float(timeout_sec)),
                )
            except asyncio.TimeoutError:
                LOGGER.warning("Timed out cancelling %d pending retry callback task(s)", len(tasks))
        with self._lock:
            self._active_tasks.clear()

    def _track_callback_task(self, loop: asyncio.AbstractEventLoop, coro: Awaitable[Any], retry_id: str) -> None:
        if loop.is_closed() or self._stop_event.is_set():
            if asyncio.iscoroutine(coro):
                coro.close()
            return
        task = loop.create_task(coro)  # type: ignore[arg-type]
        with self._lock:
            self._active_tasks.add(task)

        def _done(t: asyncio.Task[Any]) -> None:
            with self._lock:
                self._active_tasks.discard(t)
            if t.cancelled():
                return
            try:
                exc = t.exception()
            except asyncio.CancelledError:
                return
            if exc is not None:
                safe_msg = redact_secrets(exc)[:200]
                with self._lock:
                    self._failure_count += 1
                    self._last_error = safe_msg
                    self._history.append({"retryId": retry_id, "status": "error", "error": safe_msg})
                LOGGER.warning("Pending retry '%s' async callback failed: %s", retry_id, safe_msg)

        task.add_done_callback(_done)

    @staticmethod
    def _dedupe_key(kind: str, query: str) -> str:
        return f"{kind.strip().lower()}|{' '.join(query.strip().lower().split())}"

    def _prune_expired_locked(self, now: float) -> None:
        dead = [
            key
            for key, entry in self._entries.items()
            if now > entry.expires_at or entry.attempts >= MAX_ATTEMPTS
        ]
        for key in dead:
            entry = self._entries.pop(key, None)
            if entry is not None:
                handle = self._scheduled_handles.pop(entry.retry_id, None)
                if handle is not None:
                    handle.cancel()

    def enqueue_if_allowed(
        self,
        *,
        kind: str,
        query: str,
        cooldown_delay_sec: float = 60.0,
        language: str = "hinglish",
        target_model_id: str = "",
        loop: Optional[asyncio.AbstractEventLoop] = None,
        callback: Optional[Callable[[PcPendingRetryEntry], Awaitable[Any] | Any]] = None,
    ) -> Optional[PcPendingRetryEntry]:
        clean_kind = str(kind or "").strip().lower()
        clean_query = str(query or "").strip()
        if clean_kind not in READ_ONLY_SAFE_KINDS or not clean_query:
            return None

        now = float(self._clock())
        key = self._dedupe_key(clean_kind, clean_query)
        delay = max(0.05, min(self._ttl_sec, float(cooldown_delay_sec) + 2.0))

        with self._lock:
            self._prune_expired_locked(now)
            if key in self._entries:
                return self._entries[key]
            while len(self._entries) >= self._max_entries:
                oldest_key = next(iter(self._entries.keys()))
                dropped = self._entries.pop(oldest_key, None)
                if dropped is not None:
                    old_handle = self._scheduled_handles.pop(dropped.retry_id, None)
                    if old_handle is not None:
                        old_handle.cancel()
            entry = PcPendingRetryEntry(
                retry_id=f"pc_rq_{secrets.token_hex(5)}",
                kind=clean_kind,
                query=clean_query[:512],
                language=str(language or "hinglish")[:32],
                target_model_id=str(target_model_id or "")[:128],
                created_at=now,
                due_at=now + delay,
                expires_at=now + self._ttl_sec,
                attempts=0,
            )
            self._entries[key] = entry
            self._history.append({"retryId": entry.retry_id, "kind": clean_kind, "status": "enqueued"})
            target_loop = loop or self._loop

        if target_loop is not None and not target_loop.is_closed() and callback is not None:
            def _fire() -> None:
                with self._lock:
                    self._scheduled_handles.pop(entry.retry_id, None)
                    if self._stop_event.is_set():
                        return
                due_list = self.drain_due_entries()
                for item in due_list:
                    if item.retry_id != entry.retry_id:
                        continue
                    try:
                        res = callback(item)
                        with self._lock:
                            self._dispatched_count += 1
                            self._history.append({"retryId": item.retry_id, "kind": item.kind, "status": "dispatched"})
                        if asyncio.iscoroutine(res):
                            self._track_callback_task(target_loop, res, item.retry_id)
                    except Exception as exc:
                        safe_msg = redact_secrets(exc)[:200]
                        with self._lock:
                            self._failure_count += 1
                            self._last_error = safe_msg
                            self._history.append({"retryId": item.retry_id, "status": "error", "error": safe_msg})
                        LOGGER.warning("Pending retry '%s' callback failed: %s", item.retry_id, safe_msg)

            handle = target_loop.call_later(delay, _fire)
            with self._lock:
                self._scheduled_handles[entry.retry_id] = handle

        return entry

    def drain_due_entries(self, now: Optional[float] = None) -> List[PcPendingRetryEntry]:
        ts = float(self._clock()) if now is None else float(now)
        due: List[PcPendingRetryEntry] = []
        with self._lock:
            self._prune_expired_locked(ts)
            remove_keys: List[str] = []
            for key, entry in self._entries.items():
                if ts >= entry.due_at and entry.attempts < MAX_ATTEMPTS:
                    entry.attempts += 1
                    due.append(entry)
                    remove_keys.append(key)
            for key in remove_keys:
                self._entries.pop(key, None)
        return due

    def list_entries(self, now: Optional[float] = None) -> List[Dict[str, Any]]:
        ts = float(self._clock()) if now is None else float(now)
        with self._lock:
            self._prune_expired_locked(ts)
            return [entry.to_dict() for entry in self._entries.values()]

    def active_count(self, now: Optional[float] = None) -> int:
        ts = float(self._clock()) if now is None else float(now)
        with self._lock:
            self._prune_expired_locked(ts)
            return len(self._entries)

    def clear(self) -> None:
        with self._lock:
            handles = list(self._scheduled_handles.values())
            self._scheduled_handles.clear()
            tasks = [t for t in self._active_tasks if not t.done()]
            self._entries.clear()
        for handle in handles:
            try:
                handle.cancel()
            except Exception as exc:
                LOGGER.debug("Retry handle cancel warning: %s", redact_secrets(exc))
        for task in tasks:
            task.cancel()

    def stats(self) -> Dict[str, Any]:
        ts = float(self._clock())
        with self._lock:
            self._prune_expired_locked(ts)
            return {
                "running": self._running,
                "activeEntries": len(self._entries),
                "scheduledTimers": len(self._scheduled_handles),
                "activeCallbackTasks": len(self._active_tasks),
                "dispatchedCount": self._dispatched_count,
                "failureCount": self._failure_count,
                "lastError": self._last_error,
                "historyCount": len(self._history),
            }
