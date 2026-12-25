"""
Wave 5B-1 — Persistent Procedural Memory ("Verified Tips & Shortcuts" in SQLite WAL).

Stores verified multi-step PC workflow recipes (`domain_app`, normalized `goal_key`,
`steps_json`, `tier_used`, `success_count`, `failure_count`, `last_verified_at_ms`)
with:
- Explicit SQLite WAL `BEGIN IMMEDIATE` / `COMMIT` / `ROLLBACK` transactions.
- Automatic staleness decay / invalidation after consecutive failures (`>= 2`).
- Strict secret/password scrubbing BEFORE write.
- Precondition verification callback requirement before reuse (never blindly replays
  outdated fixed coordinates!).
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import logging
from pathlib import Path
import re
import sqlite3
import threading
import time
import weakref
from typing import Any, Callable, Dict, List, Optional, Sequence

from .durable_job_engine import _close_sqlite_holder, configure_wal_connection
from .pc_privacy_firewall import PcPrivacyFirewall

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.procedural_memory")

DEFAULT_FAILURE_INVALIDATION_THRESHOLD = 2
DEFAULT_STALE_AFTER_SEC = 14 * 24 * 3600  # 14 days
DEFAULT_MAX_RECIPES = 200

_SECRET_ARG_KEYS = frozenset(
    {"password", "passwd", "pwd", "token", "secret", "api_key", "apikey", "otp", "cvv", "pin", "authorization"}
)


def normalize_goal_key(goal: str, domain_app: str = "") -> str:
    norm_goal = re.sub(r"\s+", " ", str(goal or "").strip().lower())
    norm_app = re.sub(r"\s+", " ", str(domain_app or "").strip().lower())
    raw = f"{norm_app}::{norm_goal}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:24]


@dataclass(frozen=True)
class ProceduralRecipe:
    goal_key: str
    domain_app: str
    goal_text: str
    steps: List[Dict[str, Any]]
    tier_used: str
    success_count: int
    failure_count: int
    consecutive_failures: int
    last_verified_at_ms: int
    preconditions: Dict[str, Any]

    def to_dict(self) -> Dict[str, Any]:
        return {
            "goal_key": self.goal_key,
            "domain_app": self.domain_app,
            "goal_text": self.goal_text,
            "steps": list(self.steps),
            "tier_used": self.tier_used,
            "success_count": self.success_count,
            "failure_count": self.failure_count,
            "consecutive_failures": self.consecutive_failures,
            "last_verified_at_ms": self.last_verified_at_ms,
            "preconditions": dict(self.preconditions),
        }


class ProceduralMemoryStore:
    """SQLite WAL store for verified, secret-scrubbed, precondition-checked workflow recipes."""

    def __init__(
        self,
        db_path: Path,
        *,
        firewall: Optional[PcPrivacyFirewall] = None,
        failure_threshold: int = DEFAULT_FAILURE_INVALIDATION_THRESHOLD,
        stale_after_sec: float = DEFAULT_STALE_AFTER_SEC,
        max_recipes: int = DEFAULT_MAX_RECIPES,
        clock_ms_fn: Optional[Callable[[], int]] = None,
    ) -> None:
        self.db_path = Path(db_path)
        self.firewall = firewall or PcPrivacyFirewall()
        self.failure_threshold = max(1, int(failure_threshold))
        self.stale_after_ms = int(max(60.0, float(stale_after_sec)) * 1000.0)
        self.max_recipes = max(10, int(max_recipes))
        self._clock_ms_fn = clock_ms_fn or (lambda: int(time.time() * 1000))
        self._write_lock = threading.Lock()
        self._closed = False
        self._db_holder: Dict[str, Any] = {"conn": None, "closed": False}
        self._conn: Optional[sqlite3.Connection] = None
        self._finalizer = weakref.finalize(self, _close_sqlite_holder, self._db_holder, self._write_lock)

    def _ensure_conn_locked(self) -> Optional[sqlite3.Connection]:
        if self._closed or self._db_holder.get("closed"):
            return None
        conn = self._db_holder.get("conn")
        if conn is None:
            conn = configure_wal_connection(self.db_path)
            self._db_holder["conn"] = conn
            self._conn = conn
            self._init_schema_locked(conn)
        return conn

    def _ensure_conn(self) -> Optional[sqlite3.Connection]:
        with self._write_lock:
            return self._ensure_conn_locked()

    @property
    def has_open_connection(self) -> bool:
        with self._write_lock:
            return self._db_holder.get("conn") is not None and not self._db_holder.get("closed")

    def _run_write_txn(self, fn: Callable[[sqlite3.Connection], Any]) -> Any:
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is None:
                return None
            conn.execute("BEGIN IMMEDIATE")
            try:
                res = fn(conn)
                conn.execute("COMMIT")
                return res
            except BaseException:
                try:
                    conn.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
                raise

    def _init_schema_locked(self, conn: sqlite3.Connection) -> None:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS procedural_recipes (
                goal_key TEXT PRIMARY KEY,
                domain_app TEXT NOT NULL,
                goal_text TEXT NOT NULL,
                steps_json TEXT NOT NULL,
                preconditions_json TEXT NOT NULL DEFAULT '{}',
                tier_used TEXT NOT NULL DEFAULT 'TIER_1',
                success_count INTEGER NOT NULL DEFAULT 1,
                failure_count INTEGER NOT NULL DEFAULT 0,
                consecutive_failures INTEGER NOT NULL DEFAULT 0,
                last_verified_at_ms INTEGER NOT NULL
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_proc_app ON procedural_recipes(domain_app, last_verified_at_ms DESC)"
        )

    def _scrub_steps(self, steps: Sequence[Dict[str, Any]]) -> List[Dict[str, Any]]:
        safe: List[Dict[str, Any]] = []
        for s in steps:
            if not isinstance(s, dict):
                continue
            action = str(s.get("action") or "").strip()
            if not action:
                continue
            raw_args = s.get("arguments") if isinstance(s.get("arguments"), dict) else {}
            clean_args: Dict[str, Any] = {}
            for k, v in raw_args.items():
                kl = str(k).lower()
                if kl in _SECRET_ARG_KEYS or "password" in kl or "secret" in kl or "token" in kl:
                    clean_args[k] = "[REDACTED]"
                elif kl in ("x", "y", "cx", "cy"):
                    # Never persist hardcoded screen coordinates into reusable recipes!
                    continue
                elif isinstance(v, str):
                    clean_args[k] = self.firewall.scrub_text(v).sanitized_text
                else:
                    clean_args[k] = v
            safe.append({"action": action, "arguments": clean_args})
        return safe

    def record_verified(
        self,
        *,
        domain_app: str,
        goal: str,
        steps: Sequence[Dict[str, Any]],
        tier_used: str = "TIER_1",
        preconditions: Optional[Dict[str, Any]] = None,
    ) -> Optional[ProceduralRecipe]:
        safe_steps = self._scrub_steps(steps)
        if not safe_steps or not str(goal or "").strip():
            return None
        key = normalize_goal_key(goal, domain_app)
        now_ms = int(self._clock_ms_fn())
        clean_goal = self.firewall.scrub_text(str(goal)).sanitized_text[:300]
        clean_app = str(domain_app or "").strip().lower()[:120]
        steps_json = json.dumps(safe_steps, separators=(",", ":"))
        pre_json = json.dumps(self.firewall.scrub_payload(dict(preconditions or {})), separators=(",", ":"))

        def _upsert(c: sqlite3.Connection) -> None:
            row = c.execute("SELECT success_count, failure_count FROM procedural_recipes WHERE goal_key = ?", (key,)).fetchone()
            if row is not None:
                c.execute(
                    """
                    UPDATE procedural_recipes
                       SET domain_app = ?, goal_text = ?, steps_json = ?, preconditions_json = ?,
                           tier_used = ?, success_count = ?, consecutive_failures = 0,
                           last_verified_at_ms = ?
                     WHERE goal_key = ?
                    """,
                    (clean_app, clean_goal, steps_json, pre_json, str(tier_used), int(row["success_count"]) + 1, now_ms, key),
                )
            else:
                c.execute(
                    """
                    INSERT INTO procedural_recipes
                        (goal_key, domain_app, goal_text, steps_json, preconditions_json,
                         tier_used, success_count, failure_count, consecutive_failures, last_verified_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, 1, 0, 0, ?)
                    """,
                    (key, clean_app, clean_goal, steps_json, pre_json, str(tier_used), now_ms),
                )
            # Prune oldest recipes if over cap
            cnt = int(c.execute("SELECT COUNT(*) FROM procedural_recipes").fetchone()[0])
            if cnt > self.max_recipes:
                c.execute(
                    """
                    DELETE FROM procedural_recipes
                     WHERE goal_key IN (
                        SELECT goal_key FROM procedural_recipes
                         ORDER BY last_verified_at_ms ASC LIMIT ?
                     )
                    """,
                    (cnt - self.max_recipes,),
                )

        self._run_write_txn(_upsert)
        return self.lookup(goal=goal, domain_app=domain_app)

    def record_failure(self, *, domain_app: str, goal: str) -> bool:
        """Increments failure count; auto-invalidates (deletes) after `failure_threshold` consecutive misses."""
        key = normalize_goal_key(goal, domain_app)
        invalidated = [False]

        def _fail(c: sqlite3.Connection) -> None:
            row = c.execute(
                "SELECT failure_count, consecutive_failures FROM procedural_recipes WHERE goal_key = ?",
                (key,),
            ).fetchone()
            if row is None:
                return
            next_consec = int(row["consecutive_failures"]) + 1
            if next_consec >= self.failure_threshold:
                c.execute("DELETE FROM procedural_recipes WHERE goal_key = ?", (key,))
                invalidated[0] = True
            else:
                c.execute(
                    "UPDATE procedural_recipes SET failure_count = ?, consecutive_failures = ? WHERE goal_key = ?",
                    (int(row["failure_count"]) + 1, next_consec, key),
                )

        self._run_write_txn(_fail)
        return invalidated[0]

    def lookup(
        self,
        *,
        goal: str,
        domain_app: str = "",
        precondition_checker: Optional[Callable[[Dict[str, Any]], bool]] = None,
    ) -> Optional[ProceduralRecipe]:
        key = normalize_goal_key(goal, domain_app)
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is None:
                return None
            row = conn.execute("SELECT * FROM procedural_recipes WHERE goal_key = ?", (key,)).fetchone()
        if row is None:
            return None
        now_ms = int(self._clock_ms_fn())
        last_ms = int(row["last_verified_at_ms"])
        if now_ms - last_ms > self.stale_after_ms:
            # Stale recipe decays automatically
            self._run_write_txn(lambda c: c.execute("DELETE FROM procedural_recipes WHERE goal_key = ?", (key,)))
            return None
        try:
            steps = json.loads(row["steps_json"] or "[]")
            pre = json.loads(row["preconditions_json"] or "{}")
        except json.JSONDecodeError:
            return None
        if precondition_checker is not None:
            try:
                if not bool(precondition_checker(pre)):
                    return None
            except Exception:
                return None
        return ProceduralRecipe(
            goal_key=str(row["goal_key"]),
            domain_app=str(row["domain_app"]),
            goal_text=str(row["goal_text"]),
            steps=steps if isinstance(steps, list) else [],
            tier_used=str(row["tier_used"]),
            success_count=int(row["success_count"]),
            failure_count=int(row["failure_count"]),
            consecutive_failures=int(row["consecutive_failures"]),
            last_verified_at_ms=last_ms,
            preconditions=pre if isinstance(pre, dict) else {},
        )

    def close(self) -> None:
        self._closed = True
        self._conn = None
        _close_sqlite_holder(self._db_holder, self._write_lock)
        if getattr(self, "_finalizer", None) is not None and self._finalizer.alive:
            self._finalizer.detach()
