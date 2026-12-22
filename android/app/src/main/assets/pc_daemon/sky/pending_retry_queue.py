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
from dataclasses import dataclass
import secrets
import threading
import time
from typing import Any, Awaitable, Callable, Dict, List, Optional


READ_ONLY_SAFE_KINDS = frozenset({"web_search", "info_lookup", "weather_lookup", "read_status"})
DEFAULT_TTL_SEC = 900.0  # 15 minutes
DEFAULT_MAX_ENTRIES = 5
MAX_ATTEMPTS = 1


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
        clock_fn: Callable[[], float] = time.time,
    ) -> None:
        self._max_entries = max(1, int(max_entries))
        self._ttl_sec = max(1.0, float(ttl_sec))
        self._clock = clock_fn
        self._lock = threading.RLock()
        self._entries: Dict[str, PcPendingRetryEntry] = {}
        self._scheduled_handles: Dict[str, asyncio.TimerHandle] = {}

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
            self._entries.pop(key, None)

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
        delay = max(0.05, float(cooldown_delay_sec) + 2.0)

        with self._lock:
            self._prune_expired_locked(now)
            if key in self._entries:
                return self._entries[key]
            while len(self._entries) >= self._max_entries:
                oldest_key = next(iter(self._entries.keys()))
                self._entries.pop(oldest_key, None)
            entry = PcPendingRetryEntry(
                retry_id=f"pc_rq_{secrets.token_hex(5)}",
                kind=clean_kind,
                query=clean_query,
                language=str(language or "hinglish"),
                target_model_id=str(target_model_id or ""),
                created_at=now,
                due_at=now + delay,
                expires_at=now + self._ttl_sec,
                attempts=0,
            )
            self._entries[key] = entry

        if loop is not None and not loop.is_closed() and callback is not None:
            def _fire() -> None:
                with self._lock:
                    self._scheduled_handles.pop(entry.retry_id, None)
                due_list = self.drain_due_entries()
                for item in due_list:
                    if item.retry_id != entry.retry_id:
                        continue
                    try:
                        res = callback(item)
                        if asyncio.iscoroutine(res):
                            loop.create_task(res)
                    except Exception:
                        pass

            handle = loop.call_later(delay, _fire)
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

    def active_count(self, now: Optional[float] = None) -> int:
        ts = float(self._clock()) if now is None else float(now)
        with self._lock:
            self._prune_expired_locked(ts)
            return len(self._entries)

    def clear(self) -> None:
        with self._lock:
            for handle in self._scheduled_handles.values():
                try:
                    handle.cancel()
                except Exception:
                    pass
            self._scheduled_handles.clear()
            self._entries.clear()
