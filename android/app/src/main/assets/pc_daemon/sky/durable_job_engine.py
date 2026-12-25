"""
Wave 5B-1 — Durable SQLite WAL `job_id` Orchestrator (`durable_job_engine.py`).

Production SQLite WAL Concurrency Rules:
- Every connection configures:
  `PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=5000;
   PRAGMA foreign_keys=ON; PRAGMA wal_autocheckpoint=1000;`
- `isolation_level=None` with explicit `BEGIN IMMEDIATE` / `COMMIT` / `ROLLBACK`
  serialized under a writer lock (NEVER held across slow network/CDP/UIA I/O!).
- Additive `CREATE TABLE/INDEX IF NOT EXISTS` executed once at init (never inside active txn).
- `PRAGMA wal_checkpoint(TRUNCATE)` on clean close + bounded retention pruning.

Lifecycle:
  QUEUED -> RUNNING -> COMPLETED | FAILED | CANCELLED
                    -> PAUSED_FOR_APPROVAL (resumable via approve_job)
                    -> PAUSED_DESKTOP_LOCKED (resumable when unlocked)
                    -> INTERRUPTED_RECOVERABLE (orphaned RUNNING on daemon restart!)
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
import json
import logging
import os
from pathlib import Path
import secrets
import sqlite3
import subprocess
import sys
import threading
import time
import weakref
from typing import Any, Awaitable, Callable, Dict, List, Optional

from .pc_privacy_firewall import PcPrivacyFirewall
from .desktop_guards import CREATE_NO_WINDOW

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.durable_jobs")

JOB_QUEUED = "QUEUED"
JOB_RUNNING = "RUNNING"
JOB_PAUSED_FOR_APPROVAL = "PAUSED_FOR_APPROVAL"
JOB_PAUSED_DESKTOP_LOCKED = "PAUSED_DESKTOP_LOCKED"
JOB_INTERRUPTED_RECOVERABLE = "INTERRUPTED_RECOVERABLE"
JOB_COMPLETED = "COMPLETED"
JOB_FAILED = "FAILED"
JOB_CANCELLED = "CANCELLED"

TERMINAL_JOB_STATES = frozenset({JOB_COMPLETED, JOB_FAILED, JOB_CANCELLED})
DEFAULT_MAX_RETAINED_JOBS = 200


def configure_wal_connection(db_path: Path) -> sqlite3.Connection:
    db_path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(db_path), timeout=5.0, isolation_level=None, check_same_thread=False)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA synchronous=NORMAL;")
    conn.execute("PRAGMA busy_timeout=5000;")
    conn.execute("PRAGMA foreign_keys=ON;")
    conn.execute("PRAGMA wal_autocheckpoint=1000;")
    return conn


def _close_sqlite_holder(holder: Dict[str, Any], lock: threading.Lock) -> None:
    """Safely checkpoints WAL and closes a lazily opened SQLite connection without retaining self."""
    with lock:
        if holder.get("closed"):
            return
        holder["closed"] = True
        conn = holder.get("conn")
        holder["conn"] = None
        if conn is None:
            return
        try:
            conn.execute("PRAGMA wal_checkpoint(TRUNCATE);")
        except sqlite3.Error as exc:
            LOGGER.debug("WAL checkpoint on close skipped: %s", exc)
        try:
            conn.close()
        except sqlite3.Error:
            pass


def kill_process_tree_by_pid(pid: int, *, timeout_sec: float = 3.0) -> bool:
    """
    TRUE process-tree kill switch:
    - On Windows: `taskkill /PID <pid> /T /F` with `CREATE_NO_WINDOW` (`0x08000000`).
    - On POSIX: `os.killpg` / `os.kill(SIGKILL)`.
    """
    target = int(pid or 0)
    if target <= 0 or target == os.getpid():
        return False
    if sys.platform == "win32":
        try:
            res = subprocess.run(
                ["taskkill", "/PID", str(target), "/T", "/F"],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=CREATE_NO_WINDOW,
                shell=False,
                timeout=max(0.5, float(timeout_sec)),
            )
            return res.returncode == 0
        except (OSError, subprocess.SubprocessError):
            return False
    import signal

    try:
        os.killpg(os.getpgid(target), signal.SIGKILL)
        return True
    except OSError:
        try:
            os.kill(target, signal.SIGKILL)
            return True
        except OSError:
            return False


@dataclass
class DurableJobRecord:
    job_id: str
    kind: str
    goal: str
    status: str
    step_index: int = 0
    total_steps: int = 0
    progress_pct: float = 0.0
    state_fingerprint: str = ""
    pending_question: str = ""
    error_code: str = ""
    message: str = ""
    artifacts: Dict[str, Any] = field(default_factory=dict)
    payload: Dict[str, Any] = field(default_factory=dict)
    created_at_ms: int = 0
    updated_at_ms: int = 0

    def to_dict(self) -> Dict[str, Any]:
        return {
            "job_id": self.job_id,
            "kind": self.kind,
            "goal": self.goal,
            "status": self.status,
            "step_index": self.step_index,
            "total_steps": self.total_steps,
            "progress_pct": round(float(self.progress_pct), 1),
            "state_fingerprint": self.state_fingerprint,
            "pending_question": self.pending_question,
            "error_code": self.error_code,
            "message": self.message,
            "artifacts": dict(self.artifacts),
            "created_at_ms": self.created_at_ms,
            "updated_at_ms": self.updated_at_ms,
        }


class DurableJobEngine:
    """
    Disconnect-surviving durable SQLite WAL job engine.
    Tracks active asyncio tasks and spawned child PIDs per `job_id`, checkpoints
    every step atomically with `BEGIN IMMEDIATE`, pushes live progress events,
    and buffers unacked summaries in `outboundPackets` for One-Soul reconnect sync.
    """

    def __init__(
        self,
        db_path: Path,
        *,
        firewall: Optional[PcPrivacyFirewall] = None,
        progress_emitter: Optional[Callable[[Dict[str, Any]], Any]] = None,
        max_retained_jobs: int = DEFAULT_MAX_RETAINED_JOBS,
        process_tree_killer: Callable[[int], bool] = kill_process_tree_by_pid,
    ) -> None:
        self.db_path = Path(db_path)
        self.firewall = firewall or PcPrivacyFirewall()
        self._progress_emitter = progress_emitter
        self.max_retained_jobs = max(10, int(max_retained_jobs))
        self._process_tree_killer = process_tree_killer

        self._write_lock = threading.Lock()
        self._runtime_lock = threading.RLock()
        self._tasks: Dict[str, asyncio.Task[Any]] = {}
        self._cancel_events: Dict[str, threading.Event] = {}
        self._child_pids: Dict[str, List[int]] = {}
        self._unacked_events: List[Dict[str, Any]] = []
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
            self._init_schema_and_recover_locked(conn)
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
                result = fn(conn)
                conn.execute("COMMIT")
                return result
            except BaseException:
                try:
                    conn.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
                raise

    def _init_schema_and_recover_locked(self, conn: sqlite3.Connection) -> None:
        # Run additive DDL outside active BEGIN IMMEDIATE transactions
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS jobs (
                job_id TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                goal TEXT NOT NULL,
                status TEXT NOT NULL,
                step_index INTEGER NOT NULL DEFAULT 0,
                total_steps INTEGER NOT NULL DEFAULT 0,
                progress_pct REAL NOT NULL DEFAULT 0.0,
                state_fingerprint TEXT NOT NULL DEFAULT '',
                pending_question TEXT NOT NULL DEFAULT '',
                error_code TEXT NOT NULL DEFAULT '',
                message TEXT NOT NULL DEFAULT '',
                artifacts_json TEXT NOT NULL DEFAULT '{}',
                payload_json TEXT NOT NULL DEFAULT '{}',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS job_checkpoints (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                job_id TEXT NOT NULL,
                step_index INTEGER NOT NULL,
                step_status TEXT NOT NULL,
                state_fingerprint TEXT NOT NULL DEFAULT '',
                artifacts_json TEXT NOT NULL DEFAULT '{}',
                progress_pct REAL NOT NULL DEFAULT 0.0,
                updated_at_ms INTEGER NOT NULL,
                FOREIGN KEY (job_id) REFERENCES jobs(job_id) ON DELETE CASCADE
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_jobs_status_updated ON jobs(status, updated_at_ms DESC)"
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_job_ckpt_job ON job_checkpoints(job_id, step_index)"
        )

        # Recover any orphaned RUNNING jobs from a prior crash/restart
        now_ms = int(time.time() * 1000)
        conn.execute("BEGIN IMMEDIATE")
        try:
            conn.execute(
                """
                UPDATE jobs
                   SET status = ?, error_code = 'DAEMON_RESTARTED',
                       message = 'Interrupted by daemon restart; eligible for job_resume.',
                       updated_at_ms = ?
                 WHERE status = ?
                """,
                (JOB_INTERRUPTED_RECOVERABLE, now_ms, JOB_RUNNING),
            )
            conn.execute("COMMIT")
        except BaseException:
            try:
                conn.execute("ROLLBACK")
            except sqlite3.Error:
                pass
            raise
        self._prune_retention_locked(conn)

    def _prune_retention_locked(self, conn: sqlite3.Connection) -> None:
        conn.execute("BEGIN IMMEDIATE")
        try:
            row = conn.execute("SELECT COUNT(*) FROM jobs").fetchone()
            total = int(row[0]) if row else 0
            if total > self.max_retained_jobs:
                excess = total - self.max_retained_jobs
                conn.execute(
                    """
                    DELETE FROM jobs
                     WHERE job_id IN (
                        SELECT job_id FROM jobs
                         WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')
                         ORDER BY updated_at_ms ASC
                         LIMIT ?
                     )
                    """,
                    (excess,),
                )
            conn.execute("COMMIT")
        except BaseException:
            try:
                conn.execute("ROLLBACK")
            except sqlite3.Error:
                pass
            raise

    def _prune_retention(self) -> None:
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is not None:
                self._prune_retention_locked(conn)

    def _row_to_record(self, row: sqlite3.Row) -> DurableJobRecord:
        try:
            artifacts = json.loads(row["artifacts_json"] or "{}")
        except json.JSONDecodeError:
            artifacts = {}
        try:
            payload = json.loads(row["payload_json"] or "{}")
        except json.JSONDecodeError:
            payload = {}
        return DurableJobRecord(
            job_id=str(row["job_id"]),
            kind=str(row["kind"]),
            goal=str(row["goal"]),
            status=str(row["status"]),
            step_index=int(row["step_index"]),
            total_steps=int(row["total_steps"]),
            progress_pct=float(row["progress_pct"]),
            state_fingerprint=str(row["state_fingerprint"]),
            pending_question=str(row["pending_question"]),
            error_code=str(row["error_code"]),
            message=str(row["message"]),
            artifacts=artifacts if isinstance(artifacts, dict) else {},
            payload=payload if isinstance(payload, dict) else {},
            created_at_ms=int(row["created_at_ms"]),
            updated_at_ms=int(row["updated_at_ms"]),
        )

    def _emit_event(self, record: DurableJobRecord) -> Dict[str, Any]:
        ev = {
            "type": "pc_job_progress",
            "job": record.to_dict(),
            "timestamp_ms": int(time.time() * 1000),
        }
        with self._runtime_lock:
            self._unacked_events.append(ev)
            if len(self._unacked_events) > 100:
                self._unacked_events = self._unacked_events[-100:]
            emitter = self._progress_emitter
        if emitter is not None:
            try:
                emitter(ev)
            except Exception as exc:
                LOGGER.debug("Job progress emitter error: %s", exc)
        return ev

    def set_progress_emitter(self, emitter: Optional[Callable[[Dict[str, Any]], Any]]) -> None:
        with self._runtime_lock:
            self._progress_emitter = emitter

    def drain_unacked_events(self) -> List[Dict[str, Any]]:
        with self._runtime_lock:
            out = list(self._unacked_events)
            self._unacked_events.clear()
            return out

    def create_job(
        self,
        *,
        kind: str,
        goal: str,
        payload: Optional[Dict[str, Any]] = None,
        total_steps: int = 0,
        job_id: Optional[str] = None,
        initial_status: str = JOB_QUEUED,
    ) -> DurableJobRecord:
        jid = (job_id or f"job_{secrets.token_hex(6)}").strip()
        clean_goal = self.firewall.scrub_text(str(goal or "")).sanitized_text[:500]
        now_ms = int(time.time() * 1000)
        safe_payload = self.firewall.scrub_payload(dict(payload or {}))
        payload_json = json.dumps(safe_payload, separators=(",", ":"))

        def _insert(c: sqlite3.Connection) -> None:
            c.execute(
                """
                INSERT INTO jobs (job_id, kind, goal, status, step_index, total_steps,
                                  progress_pct, payload_json, created_at_ms, updated_at_ms)
                VALUES (?, ?, ?, ?, 0, ?, 0.0, ?, ?, ?)
                """,
                (jid, str(kind), clean_goal, str(initial_status), int(total_steps), payload_json, now_ms, now_ms),
            )

        self._run_write_txn(_insert)
        self._prune_retention()
        rec = self.get_job(jid)
        assert rec is not None
        with self._runtime_lock:
            self._cancel_events[jid] = threading.Event()
        self._emit_event(rec)
        return rec

    def register_child_pid(self, job_id: str, pid: int) -> None:
        if pid <= 0:
            return
        with self._runtime_lock:
            pids = self._child_pids.setdefault(job_id, [])
            if int(pid) not in pids:
                pids.append(int(pid))

    def unregister_child_pid(self, job_id: str, pid: int) -> None:
        with self._runtime_lock:
            pids = self._child_pids.get(job_id)
            if pids and int(pid) in pids:
                pids.remove(int(pid))

    def is_cancelled(self, job_id: str) -> bool:
        with self._runtime_lock:
            ev = self._cancel_events.get(job_id)
            return bool(ev is not None and ev.is_set())

    def record_checkpoint(
        self,
        job_id: str,
        *,
        step_index: int,
        step_status: str,
        total_steps: Optional[int] = None,
        state_fingerprint: str = "",
        artifacts: Optional[Dict[str, Any]] = None,
        progress_pct: Optional[float] = None,
        status: Optional[str] = None,
        message: str = "",
        error_code: str = "",
        pending_question: str = "",
    ) -> Optional[DurableJobRecord]:
        now_ms = int(time.time() * 1000)
        safe_artifacts = self.firewall.scrub_payload(dict(artifacts or {}))
        art_json = json.dumps(safe_artifacts, separators=(",", ":"))
        clean_msg = self.firewall.scrub_text(str(message or "")).sanitized_text[:400]
        clean_q = self.firewall.scrub_text(str(pending_question or "")).sanitized_text[:300]

        def _update(c: sqlite3.Connection) -> bool:
            cur = c.execute("SELECT total_steps, status FROM jobs WHERE job_id = ?", (job_id,)).fetchone()
            if cur is None:
                return False
            eff_total = int(total_steps) if total_steps is not None else int(cur["total_steps"])
            if progress_pct is not None:
                eff_pct = max(0.0, min(100.0, float(progress_pct)))
            elif eff_total > 0:
                eff_pct = max(0.0, min(100.0, (float(step_index) / float(eff_total)) * 100.0))
            else:
                eff_pct = 0.0
            eff_status = str(status) if status is not None else str(cur["status"])
            c.execute(
                """
                INSERT INTO job_checkpoints (job_id, step_index, step_status, state_fingerprint,
                                             artifacts_json, progress_pct, updated_at_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (job_id, int(step_index), str(step_status), str(state_fingerprint), art_json, eff_pct, now_ms),
            )
            c.execute(
                """
                UPDATE jobs
                   SET status = ?, step_index = ?, total_steps = ?, progress_pct = ?,
                       state_fingerprint = ?, pending_question = ?, error_code = ?,
                       message = ?, artifacts_json = ?, updated_at_ms = ?
                 WHERE job_id = ?
                """,
                (
                    eff_status,
                    int(step_index),
                    eff_total,
                    eff_pct,
                    str(state_fingerprint),
                    clean_q,
                    str(error_code),
                    clean_msg,
                    art_json,
                    now_ms,
                    job_id,
                ),
            )
            return True

        updated = self._run_write_txn(_update)
        if not updated:
            return None
        rec = self.get_job(job_id)
        if rec is not None:
            self._emit_event(rec)
        return rec

    def transition_status(
        self,
        job_id: str,
        status: str,
        *,
        message: str = "",
        error_code: str = "",
        pending_question: str = "",
        progress_pct: Optional[float] = None,
    ) -> Optional[DurableJobRecord]:
        now_ms = int(time.time() * 1000)
        clean_msg = self.firewall.scrub_text(str(message or "")).sanitized_text[:400]
        clean_q = self.firewall.scrub_text(str(pending_question or "")).sanitized_text[:300]

        def _upd(c: sqlite3.Connection) -> bool:
            cur = c.execute("SELECT progress_pct FROM jobs WHERE job_id = ?", (job_id,)).fetchone()
            if cur is None:
                return False
            eff_pct = float(progress_pct) if progress_pct is not None else float(cur["progress_pct"])
            if status == JOB_COMPLETED:
                eff_pct = 100.0
            c.execute(
                """
                UPDATE jobs
                   SET status = ?, progress_pct = ?, error_code = ?, message = ?,
                       pending_question = ?, updated_at_ms = ?
                 WHERE job_id = ?
                """,
                (str(status), eff_pct, str(error_code), clean_msg, clean_q, now_ms, job_id),
            )
            return True

        if not self._run_write_txn(_upd):
            return None
        rec = self.get_job(job_id)
        if rec is not None:
            self._emit_event(rec)
        return rec

    def get_job(self, job_id: str) -> Optional[DurableJobRecord]:
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is None:
                return None
            row = conn.execute("SELECT * FROM jobs WHERE job_id = ?", (str(job_id),)).fetchone()
            return self._row_to_record(row) if row is not None else None

    def get_checkpoints(self, job_id: str) -> List[Dict[str, Any]]:
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is None:
                return []
            rows = conn.execute(
                "SELECT * FROM job_checkpoints WHERE job_id = ? ORDER BY step_index ASC, id ASC",
                (str(job_id),),
            ).fetchall()
        out: List[Dict[str, Any]] = []
        for r in rows:
            try:
                art = json.loads(r["artifacts_json"] or "{}")
            except json.JSONDecodeError:
                art = {}
            out.append(
                {
                    "step_index": int(r["step_index"]),
                    "step_status": str(r["step_status"]),
                    "state_fingerprint": str(r["state_fingerprint"]),
                    "artifacts": art,
                    "progress_pct": float(r["progress_pct"]),
                    "updated_at_ms": int(r["updated_at_ms"]),
                }
            )
        return out

    def list_jobs(self, *, status: Optional[str] = None, limit: int = 50) -> List[DurableJobRecord]:
        cap = max(1, min(200, int(limit)))
        with self._write_lock:
            conn = self._ensure_conn_locked()
            if conn is None:
                return []
            if status:
                rows = conn.execute(
                    "SELECT * FROM jobs WHERE status = ? ORDER BY updated_at_ms DESC LIMIT ?",
                    (str(status), cap),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM jobs ORDER BY updated_at_ms DESC LIMIT ?",
                    (cap,),
                ).fetchall()
            return [self._row_to_record(r) for r in rows]

    def _launch_job_task(
        self,
        job_id: str,
        runner: Callable[[str, threading.Event], Awaitable[Dict[str, Any]]],
    ) -> None:
        with self._runtime_lock:
            cancel_ev = self._cancel_events.get(job_id)
            if cancel_ev is None or cancel_ev.is_set():
                cancel_ev = threading.Event()
                self._cancel_events[job_id] = cancel_ev

        async def _execute() -> None:
            self.transition_status(job_id, JOB_RUNNING, message="Running.")
            try:
                result = await runner(job_id, cancel_ev)
                if cancel_ev.is_set():
                    self.transition_status(job_id, JOB_CANCELLED, error_code="CANCELLED", message="Cancelled by user.")
                    return
                status = str((result or {}).get("status") or (JOB_COMPLETED if (result or {}).get("ok") else JOB_FAILED))
                self.transition_status(
                    job_id,
                    status,
                    message=str((result or {}).get("message") or ""),
                    error_code=str((result or {}).get("error_code") or (result or {}).get("error") or ""),
                    pending_question=str((result or {}).get("pending_question") or ""),
                )
            except asyncio.CancelledError:
                self.transition_status(job_id, JOB_CANCELLED, error_code="CANCELLED", message="Job task cancelled.")
                raise
            except Exception as exc:
                self.transition_status(
                    job_id,
                    JOB_FAILED,
                    error_code=f"JOB_EXCEPTION:{type(exc).__name__}",
                    message=str(exc)[:300],
                )
            finally:
                with self._runtime_lock:
                    self._tasks.pop(job_id, None)
                    self._child_pids.pop(job_id, None)

        task = asyncio.create_task(_execute(), name=f"jarvis_job_{job_id}")
        with self._runtime_lock:
            self._tasks[job_id] = task

    def submit_job(
        self,
        *,
        kind: str,
        goal: str,
        runner: Callable[[str, threading.Event], Awaitable[Dict[str, Any]]],
        payload: Optional[Dict[str, Any]] = None,
        total_steps: int = 0,
        job_id: Optional[str] = None,
    ) -> DurableJobRecord:
        rec = self.create_job(kind=kind, goal=goal, payload=payload, total_steps=total_steps, job_id=job_id)
        self._launch_job_task(rec.job_id, runner)
        return rec

    def resume_job(
        self,
        job_id: str,
        runner: Callable[[str, threading.Event], Awaitable[Dict[str, Any]]],
    ) -> Optional[DurableJobRecord]:
        """Actually resumes & executes remaining steps for a paused/interrupted job_id."""
        jid = str(job_id or "").strip()
        rec = self.get_job(jid)
        if rec is None:
            return None
        with self._runtime_lock:
            existing = self._tasks.get(jid)
            if existing is not None and not existing.done():
                return rec
        updated = self.transition_status(jid, JOB_QUEUED, message="Resuming from checkpoint.")
        self._launch_job_task(jid, runner)
        return updated or rec

    async def cancel_job(self, job_id: str, *, reason: str = "USER_CANCEL") -> Dict[str, Any]:
        jid = str(job_id or "").strip()
        with self._runtime_lock:
            ev = self._cancel_events.get(jid)
            if ev is not None:
                ev.set()
            task = self._tasks.get(jid)
            pids = list(self._child_pids.get(jid) or [])

        killed_pids: List[int] = []
        for pid in pids:
            if self._process_tree_killer(pid):
                killed_pids.append(pid)

        if task is not None and not task.done():
            task.cancel()
            try:
                await asyncio.wait_for(asyncio.gather(task, return_exceptions=True), timeout=3.0)
            except asyncio.TimeoutError:
                pass

        rec = self.transition_status(jid, JOB_CANCELLED, error_code=reason, message="Job cancelled and child process tree terminated.")
        if rec is None:
            return {"ok": False, "error_code": "JOB_NOT_FOUND", "job_id": jid}
        return {"ok": True, "job": rec.to_dict(), "killedPids": killed_pids}

    async def shutdown_async(self) -> None:
        with self._runtime_lock:
            tasks = list(self._tasks.values())
            for ev in self._cancel_events.values():
                ev.set()
        for t in tasks:
            if not t.done():
                t.cancel()
        if tasks:
            try:
                await asyncio.wait_for(asyncio.gather(*tasks, return_exceptions=True), timeout=2.0)
            except asyncio.TimeoutError:
                pass
        self.close()

    def close(self) -> None:
        self._closed = True
        self._conn = None
        _close_sqlite_holder(self._db_holder, self._write_lock)
        if getattr(self, "_finalizer", None) is not None and self._finalizer.alive:
            self._finalizer.detach()
