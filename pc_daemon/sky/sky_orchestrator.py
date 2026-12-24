"""
Wave 4B — Fault-Isolated Sky Lifecycle Orchestrator & Reliability Primitives (`sky_orchestrator.py`).

Production guarantees:
- Pure side-effect-free `__init__`: NEVER spawns threads, calls `asyncio.create_task()`,
  or calls `asyncio.get_running_loop()` during construction.
- Single-flight `time.monotonic()` Circuit Breaker (`closed -> open -> half_open -> closed`)
  with a locked `probe_in_flight` flag preventing concurrent thundering-herd probes.
- Strong-reference `asyncio.Task` registry with `add_done_callback` cleanup and secret-redacted
  exception logging (prevents GC killing fire-and-forget tasks; never swallows `CancelledError`).
- Cooperative shutdown via shared `threading.Event` (`stop_event.set()` BEFORE task cancel)
  and bounded per-module `asyncio.wait_for(...)` teardown so one slow module never hangs exit.
- Sleep/Hibernate timer-storm guard: always reschedules ticks relative to current `time.monotonic()`
  (`next_tick = now + interval`), never catch-up drift loops.
- Windows COM worker-thread guard (`com_worker_guard`): skips main thread (auto-initialized by
  `pythoncom`) and calls `CoUninitialize()` ONLY when HRESULT is `S_OK` (0) or `S_FALSE` (1),
  never on `RPC_E_CHANGED_MODE` (`0x80010106`).
- Windows-safe WAL SQLite helpers (`open_wal_sqlite`, `sqlite_immediate_tx`) ensuring
  `isolation_level=None`, `PRAGMA busy_timeout = 5000`, `PRAGMA journal_mode = WAL` only if needed,
  `conn.close()` on failed init, and explicit `BEGIN IMMEDIATE` / `COMMIT` / `ROLLBACK`.
- Bounded 24x7 in-memory event ring buffers and Wave 4A secret redaction on every error/log string.
"""

from __future__ import annotations

import asyncio
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from dataclasses import dataclass, field
import inspect
import logging
import sqlite3
import sys
import threading
import time
from typing import Any, Callable, Deque, Dict, Iterator, List, Optional, Set, Tuple

try:
    from ..bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - direct cwd=pc_daemon launch without package parent
    from bridge_security import attach_secret_redaction_filter, redact_secrets


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.orchestrator")
attach_secret_redaction_filter(LOGGER)

# Windows COM HRESULT constants
COM_S_OK = 0
COM_S_FALSE = 1
COM_RPC_E_CHANGED_MODE = -2147417850  # 0x80010106 signed 32-bit
COM_COINIT_MULTITHREADED = 0x0

# Orchestrator states
STATE_STOPPED = "stopped"
STATE_ACTIVE = "active"
STATE_DEGRADED = "degraded"
STATE_CIRCUIT_OPEN = "circuit_open"
STATE_HALF_OPEN = "half_open"

# Circuit states
CIRCUIT_CLOSED = "closed"
CIRCUIT_OPEN = "open"
CIRCUIT_HALF_OPEN = "half_open"


def safe_redact(value: Any) -> str:
    """Redacts secrets safely even if value is an Exception or non-string."""
    try:
        return redact_secrets(value)
    except Exception:
        return "<redacted_error>"


@contextmanager
def com_worker_guard(coinit_flags: int = COM_COINIT_MULTITHREADED) -> Iterator[bool]:
    """
    Windows COM init/uninit guard for non-main worker threads only.
    Yields True iff THIS thread initialized COM and will uninitialize it in finally.
    Never touches COM on Linux/macOS, never touches main thread, and never calls
    CoUninitialize() on RPC_E_CHANGED_MODE (0x80010106).
    """
    should_uninit = False
    ole32: Any = None
    if sys.platform == "win32" and threading.current_thread() is not threading.main_thread():
        try:
            import ctypes

            ole32 = ctypes.windll.ole32
            hr = int(ole32.CoInitializeEx(None, int(coinit_flags)))
            if hr in (COM_S_OK, COM_S_FALSE):
                should_uninit = True
            elif hr == COM_RPC_E_CHANGED_MODE:
                # Thread already initialized in a different apartment; MUST NOT uninit!
                should_uninit = False
            else:
                LOGGER.debug("COM CoInitializeEx returned unexpected HRESULT: %s", hex(hr & 0xFFFFFFFF))
        except Exception as exc:
            LOGGER.debug("COM worker init skipped: %s", safe_redact(exc))
            should_uninit = False
    try:
        yield should_uninit
    finally:
        if should_uninit and ole32 is not None:
            try:
                ole32.CoUninitialize()
            except Exception as exc:
                LOGGER.debug("COM CoUninitialize error: %s", safe_redact(exc))


def open_wal_sqlite(db_path: str, *, timeout_sec: float = 5.0, init_retries: int = 3) -> sqlite3.Connection:
    """
    Opens a Windows-safe WAL SQLite connection with `isolation_level=None`.
    Closes the connection on ANY initialization failure so Windows never leaks a
    file descriptor (`WinError 32`).
    """
    conn = sqlite3.connect(str(db_path), timeout=float(timeout_sec), isolation_level=None)
    try:
        busy_ms = max(500, int(float(timeout_sec) * 1000))
        conn.execute(f"PRAGMA busy_timeout = {busy_ms}")
        row = conn.execute("PRAGMA journal_mode").fetchone()
        current_mode = str(row[0] if row else "").strip().lower()
        if current_mode != "wal":
            last_exc: Optional[Exception] = None
            for attempt in range(max(1, int(init_retries))):
                try:
                    conn.execute("PRAGMA journal_mode = WAL")
                    last_exc = None
                    break
                except sqlite3.OperationalError as exc:
                    last_exc = exc
                    if "locked" not in str(exc).lower() or attempt + 1 >= init_retries:
                        raise
                    # Brief bounded wait on cold-start contention without blocking event loops
                    threading.Event().wait(0.05 * (attempt + 1))
            if last_exc is not None:
                raise last_exc
        conn.execute("PRAGMA wal_autocheckpoint = 1000")
        conn.execute("PRAGMA foreign_keys = ON")
        return conn
    except Exception:
        try:
            conn.close()
        except Exception as close_exc:
            LOGGER.debug("SQLite close during init rollback failed: %s", safe_redact(close_exc))
        raise


@contextmanager
def sqlite_immediate_tx(conn: sqlite3.Connection) -> Iterator[sqlite3.Connection]:
    """Explicit short `BEGIN IMMEDIATE` -> `COMMIT` / `ROLLBACK` transaction context."""
    conn.execute("BEGIN IMMEDIATE")
    try:
        yield conn
        conn.execute("COMMIT")
    except Exception:
        try:
            if conn.in_transaction:
                conn.execute("ROLLBACK")
        except Exception as rb_exc:
            LOGGER.debug("SQLite rollback failed: %s", safe_redact(rb_exc))
        raise


class CircuitBreaker:
    """
    Thread-safe single-flight circuit breaker using strictly `time.monotonic()`.
    Guarantees at most ONE probe call executes while in `half_open` state via
    locked `_probe_in_flight`.
    """

    def __init__(
        self,
        *,
        failure_threshold: int = 3,
        base_cooldown_sec: float = 15.0,
        max_cooldown_sec: float = 300.0,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.Lock()
        self._failure_threshold = max(1, int(failure_threshold))
        self._base_cooldown_sec = max(0.5, float(base_cooldown_sec))
        self._max_cooldown_sec = max(self._base_cooldown_sec, float(max_cooldown_sec))
        self._clock_fn = clock_fn

        self._state: str = CIRCUIT_CLOSED
        self._consecutive_failures: int = 0
        self._total_failures: int = 0
        self._total_successes: int = 0
        self._open_until_mono: float = 0.0
        self._current_cooldown_sec: float = self._base_cooldown_sec
        self._probe_in_flight: bool = False
        self._last_error: str = ""
        self._last_transition_mono: float = float(clock_fn())

    def before_call(self) -> Tuple[bool, str, bool]:
        """
        Checks whether a call is permitted right now.
        Returns `(allowed, circuit_state, is_probe)`.
        """
        now = float(self._clock_fn())
        with self._lock:
            if self._state == CIRCUIT_CLOSED:
                return True, CIRCUIT_CLOSED, False
            if self._state == CIRCUIT_OPEN:
                if now >= self._open_until_mono:
                    self._state = CIRCUIT_HALF_OPEN
                    self._probe_in_flight = True
                    self._last_transition_mono = now
                    return True, CIRCUIT_HALF_OPEN, True
                return False, CIRCUIT_OPEN, False
            # HALF_OPEN: strictly single-flight probe
            if self._probe_in_flight:
                return False, CIRCUIT_HALF_OPEN, False
            self._probe_in_flight = True
            return True, CIRCUIT_HALF_OPEN, True

    def record_success(self, is_probe: bool = False) -> None:
        now = float(self._clock_fn())
        with self._lock:
            self._total_successes += 1
            self._consecutive_failures = 0
            self._current_cooldown_sec = self._base_cooldown_sec
            self._last_error = ""
            if is_probe or self._state != CIRCUIT_CLOSED:
                self._state = CIRCUIT_CLOSED
                self._probe_in_flight = False
                self._open_until_mono = 0.0
                self._last_transition_mono = now

    def record_failure(self, error: Any, is_probe: bool = False) -> str:
        now = float(self._clock_fn())
        redacted = safe_redact(error)
        with self._lock:
            self._total_failures += 1
            self._consecutive_failures += 1
            self._last_error = redacted[:240]
            if is_probe:
                self._probe_in_flight = False
            if is_probe or self._consecutive_failures >= self._failure_threshold:
                if self._state == CIRCUIT_OPEN or is_probe:
                    self._current_cooldown_sec = min(
                        self._max_cooldown_sec,
                        self._current_cooldown_sec * 2.0,
                    )
                self._state = CIRCUIT_OPEN
                self._open_until_mono = now + self._current_cooldown_sec
                self._last_transition_mono = now
            return self._state

    def reset(self) -> None:
        now = float(self._clock_fn())
        with self._lock:
            self._state = CIRCUIT_CLOSED
            self._consecutive_failures = 0
            self._open_until_mono = 0.0
            self._current_cooldown_sec = self._base_cooldown_sec
            self._probe_in_flight = False
            self._last_error = ""
            self._last_transition_mono = now

    def snapshot(self) -> Dict[str, Any]:
        now = float(self._clock_fn())
        with self._lock:
            remaining = max(0.0, self._open_until_mono - now) if self._state == CIRCUIT_OPEN else 0.0
            return {
                "circuitState": self._state,
                "probeInFlight": bool(self._probe_in_flight),
                "consecutiveFailures": int(self._consecutive_failures),
                "totalFailures": int(self._total_failures),
                "totalSuccesses": int(self._total_successes),
                "cooldownRemainingSec": round(remaining, 2),
                "lastError": self._last_error,
            }


@dataclass
class SkyModuleSlot:
    name: str
    instance: Any
    start_fn: Optional[Callable[[], Any]] = None
    stop_fn: Optional[Callable[[], Any]] = None
    tick_fn: Optional[Callable[[], Any]] = None
    tick_interval_sec: float = 5.0
    health_fn: Optional[Callable[[], Dict[str, Any]]] = None
    breaker: CircuitBreaker = field(default_factory=CircuitBreaker)
    status: str = STATE_STOPPED
    started_at_mono: Optional[float] = None
    next_tick_mono: float = 0.0
    tick_count: int = 0
    last_error: str = ""
    recent_events: Deque[Dict[str, Any]] = field(default_factory=lambda: deque(maxlen=20))


class SkyLifecycleOrchestrator:
    """
    Fault-isolated lifecycle & supervision orchestrator for the 6 Sky/V6 PC modules.
    Pure `__init__`, idempotent `start()` / `stop()`, strong-reference task registry,
    cooperative `stop_event`, bounded shutdown, sleep-safe relative tick scheduling,
    and single-flight `time.monotonic()` circuit breakers.
    """

    def __init__(
        self,
        *,
        clock_fn: Callable[[], float] = time.monotonic,
        supervisor_poll_sec: float = 0.5,
        module_stop_timeout_sec: float = 1.5,
        failure_threshold: int = 3,
        base_cooldown_sec: float = 15.0,
        max_cooldown_sec: float = 300.0,
    ) -> None:
        self._clock_fn = clock_fn
        self._supervisor_poll_sec = max(0.05, float(supervisor_poll_sec))
        self._module_stop_timeout_sec = max(0.1, float(module_stop_timeout_sec))
        self._failure_threshold = max(1, int(failure_threshold))
        self._base_cooldown_sec = max(0.5, float(base_cooldown_sec))
        self._max_cooldown_sec = max(self._base_cooldown_sec, float(max_cooldown_sec))

        self._lock = threading.RLock()
        self._slots: Dict[str, SkyModuleSlot] = {}
        self._tasks: Set[asyncio.Task[Any]] = set()
        self._supervisor_task: Optional[asyncio.Task[Any]] = None
        self._stop_event = threading.Event()
        self._running: bool = False
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._last_supervisor_mono: float = 0.0
        self._executor: Optional[ThreadPoolExecutor] = None
        self._event_log: Deque[Dict[str, Any]] = deque(maxlen=64)

    @property
    def stop_event(self) -> threading.Event:
        return self._stop_event

    @property
    def is_running(self) -> bool:
        with self._lock:
            return self._running

    @property
    def tracked_task_count(self) -> int:
        with self._lock:
            return len(self._tasks)

    def register_module(
        self,
        name: str,
        instance: Any,
        *,
        start_fn: Optional[Callable[[], Any]] = None,
        stop_fn: Optional[Callable[[], Any]] = None,
        tick_fn: Optional[Callable[[], Any]] = None,
        tick_interval_sec: float = 5.0,
        health_fn: Optional[Callable[[], Dict[str, Any]]] = None,
    ) -> None:
        clean = str(name or "").strip()
        if not clean:
            raise ValueError("Sky module name must be non-empty")
        breaker = CircuitBreaker(
            failure_threshold=self._failure_threshold,
            base_cooldown_sec=self._base_cooldown_sec,
            max_cooldown_sec=self._max_cooldown_sec,
            clock_fn=self._clock_fn,
        )
        with self._lock:
            self._slots[clean] = SkyModuleSlot(
                name=clean,
                instance=instance,
                start_fn=start_fn,
                stop_fn=stop_fn,
                tick_fn=tick_fn,
                tick_interval_sec=max(0.2, float(tick_interval_sec)),
                health_fn=health_fn,
                breaker=breaker,
            )

    def _record_event(self, module_name: str, event: str, detail: str = "") -> None:
        entry = {
            "module": module_name,
            "event": event,
            "detail": safe_redact(detail)[:200] if detail else "",
            "mono": round(float(self._clock_fn()), 3),
        }
        with self._lock:
            self._event_log.append(entry)
            slot = self._slots.get(module_name)
            if slot is not None:
                slot.recent_events.append(entry)

    def spawn_task(
        self,
        coro: Any,
        *,
        label: str = "sky_task",
        loop: Optional[asyncio.AbstractEventLoop] = None,
    ) -> Optional[asyncio.Task[Any]]:
        """
        Strong-reference task launcher (Anti-GC Guard):
        stores task in `self._tasks`, removes it on completion, logs unexpected errors
        with secret redaction, and never swallows `asyncio.CancelledError`.
        """
        target_loop = loop or self._loop
        if target_loop is None:
            try:
                target_loop = asyncio.get_running_loop()
            except RuntimeError:
                if inspect.iscoroutine(coro):
                    coro.close()
                return None
        if target_loop.is_closed():
            if inspect.iscoroutine(coro):
                coro.close()
            return None

        task = target_loop.create_task(coro)
        with self._lock:
            self._tasks.add(task)

        def _on_done(done_task: asyncio.Task[Any]) -> None:
            with self._lock:
                self._tasks.discard(done_task)
            if done_task.cancelled():
                return
            try:
                exc = done_task.exception()
            except asyncio.CancelledError:
                return
            if exc is not None:
                safe_msg = safe_redact(exc)
                LOGGER.warning("Sky background task '%s' failed: %s", label, safe_msg)
                self._record_event(label, "task_error", safe_msg)

        task.add_done_callback(_on_done)
        return task

    async def _invoke_maybe_async(self, fn: Callable[[], Any]) -> Any:
        res = fn()
        if inspect.isawaitable(res):
            return await res
        return res

    async def start(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> Dict[str, str]:
        """
        Idempotent async start: starts every registered module with strict fault isolation.
        One failing module degrades cleanly without preventing the others from running.
        """
        target_loop = loop or asyncio.get_running_loop()
        with self._lock:
            if self._running:
                return {name: slot.status for name, slot in self._slots.items()}
            self._running = True
            self._loop = target_loop
            self._stop_event.clear()
            now = float(self._clock_fn())
            self._last_supervisor_mono = now
            slots = list(self._slots.values())

        outcomes: Dict[str, str] = {}
        for slot in slots:
            if hasattr(slot.instance, "bind_stop_event"):
                try:
                    slot.instance.bind_stop_event(self._stop_event)
                except Exception as exc:
                    LOGGER.debug("bind_stop_event failed for %s: %s", slot.name, safe_redact(exc))

            if slot.start_fn is None:
                with self._lock:
                    slot.status = STATE_ACTIVE
                    slot.started_at_mono = now
                    slot.next_tick_mono = now + slot.tick_interval_sec
                    slot.last_error = ""
                outcomes[slot.name] = STATE_ACTIVE
                self._record_event(slot.name, "started")
                continue

            allowed, c_state, is_probe = slot.breaker.before_call()
            if not allowed:
                with self._lock:
                    slot.status = STATE_HALF_OPEN if c_state == CIRCUIT_HALF_OPEN else STATE_CIRCUIT_OPEN
                outcomes[slot.name] = slot.status
                continue

            try:
                await asyncio.wait_for(self._invoke_maybe_async(slot.start_fn), timeout=self._module_stop_timeout_sec)
                slot.breaker.record_success(is_probe=is_probe)
                with self._lock:
                    slot.status = STATE_ACTIVE
                    slot.started_at_mono = now
                    slot.next_tick_mono = now + slot.tick_interval_sec
                    slot.last_error = ""
                outcomes[slot.name] = STATE_ACTIVE
                self._record_event(slot.name, "started")
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                redacted = safe_redact(exc)
                next_cs = slot.breaker.record_failure(redacted, is_probe=is_probe)
                with self._lock:
                    slot.last_error = redacted[:240]
                    slot.started_at_mono = None
                    slot.next_tick_mono = now + slot.tick_interval_sec
                    slot.status = STATE_CIRCUIT_OPEN if next_cs == CIRCUIT_OPEN else STATE_DEGRADED
                outcomes[slot.name] = slot.status
                LOGGER.warning("Sky module '%s' start degraded: %s", slot.name, redacted)
                self._record_event(slot.name, "start_failed", redacted)

        # Start single lightweight supervisor task in strong-reference registry
        with self._lock:
            if any(s.tick_fn is not None for s in slots) and (
                self._supervisor_task is None or self._supervisor_task.done()
            ):
                self._supervisor_task = self.spawn_task(
                    self._supervisor_loop(),
                    label="sky_supervisor",
                    loop=target_loop,
                )
        return outcomes

    async def stop(self, timeout_sec: Optional[float] = None) -> Dict[str, str]:
        """
        Idempotent bounded shutdown:
        1. Signals shared `stop_event` BEFORE cancelling tasks (CPython #111358 guard).
        2. Cancels and awaits all strong-referenced tasks with bounded timeout.
        3. Calls every module's `stop_fn` independently inside `asyncio.wait_for`.
        4. Shuts down any dedicated executor with `wait=False, cancel_futures=True` fallback.
        """
        per_mod_timeout = float(timeout_sec if timeout_sec is not None else self._module_stop_timeout_sec)
        self._stop_event.set()
        with self._lock:
            self._running = False
            pending_tasks = [t for t in self._tasks if not t.done()]
            self._supervisor_task = None
            slots = list(self._slots.values())
            executor = self._executor
            self._executor = None

        for task in pending_tasks:
            task.cancel()
        if pending_tasks:
            try:
                await asyncio.wait_for(
                    asyncio.gather(*pending_tasks, return_exceptions=True),
                    timeout=max(0.2, per_mod_timeout),
                )
            except asyncio.TimeoutError:
                LOGGER.warning("Sky orchestrator timed out waiting for %d background tasks", len(pending_tasks))
        with self._lock:
            self._tasks.clear()

        outcomes: Dict[str, str] = {}
        for slot in slots:
            if slot.stop_fn is not None:
                try:
                    await asyncio.wait_for(
                        self._invoke_maybe_async(slot.stop_fn),
                        timeout=per_mod_timeout,
                    )
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    redacted = safe_redact(exc)
                    LOGGER.warning("Sky module '%s' stop warning: %s", slot.name, redacted)
                    self._record_event(slot.name, "stop_warning", redacted)
            with self._lock:
                slot.status = STATE_STOPPED
                slot.started_at_mono = None
            outcomes[slot.name] = STATE_STOPPED
            self._record_event(slot.name, "stopped")

        if executor is not None:
            try:
                executor.shutdown(wait=False, cancel_futures=True)
            except Exception as exc:
                LOGGER.debug("Sky executor shutdown fallback: %s", safe_redact(exc))

        with self._lock:
            self._loop = None
        return outcomes

    async def tick_due_modules(self, now_mono: Optional[float] = None) -> Dict[str, str]:
        """
        Runs at most ONE tick per due module (NEVER a catch-up drift loop!).
        Handles +28,800s Windows sleep/hibernate jumps cleanly by rescheduling
        every due slot relative to `now + slot.tick_interval_sec`.
        """
        now = float(self._clock_fn()) if now_mono is None else float(now_mono)
        with self._lock:
            if not self._running or self._stop_event.is_set():
                return {}
            # Clamp huge monotonic sleep jump or clock reset safely
            if now < self._last_supervisor_mono:
                for s in self._slots.values():
                    s.next_tick_mono = now + s.tick_interval_sec
            self._last_supervisor_mono = now
            due_slots = [s for s in self._slots.values() if s.tick_fn is not None and now >= s.next_tick_mono]

        results: Dict[str, str] = {}
        for slot in due_slots:
            if self._stop_event.is_set():
                break
            # Always reschedule relative to NOW (strictly zero catch-up timer storm!)
            with self._lock:
                slot.next_tick_mono = now + slot.tick_interval_sec

            assert slot.tick_fn is not None
            allowed, c_state, is_probe = slot.breaker.before_call()
            if not allowed:
                with self._lock:
                    slot.status = STATE_HALF_OPEN if c_state == CIRCUIT_HALF_OPEN else STATE_CIRCUIT_OPEN
                results[slot.name] = f"skipped_{c_state}"
                continue

            try:
                await asyncio.wait_for(
                    self._invoke_maybe_async(slot.tick_fn),
                    timeout=self._module_stop_timeout_sec,
                )
                slot.breaker.record_success(is_probe=is_probe)
                with self._lock:
                    slot.tick_count += 1
                    slot.status = STATE_ACTIVE
                    slot.last_error = ""
                results[slot.name] = "ok"
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                redacted = safe_redact(exc)
                next_cs = slot.breaker.record_failure(redacted, is_probe=is_probe)
                with self._lock:
                    slot.last_error = redacted[:240]
                    slot.status = STATE_CIRCUIT_OPEN if next_cs == CIRCUIT_OPEN else STATE_DEGRADED
                results[slot.name] = f"error_{next_cs}"
                LOGGER.warning("Sky module '%s' tick degraded: %s", slot.name, redacted)
                self._record_event(slot.name, "tick_failed", redacted)

        return results

    async def _supervisor_loop(self) -> None:
        try:
            while not self._stop_event.is_set():
                await self.tick_due_modules()
                await asyncio.sleep(self._supervisor_poll_sec)
        except asyncio.CancelledError:
            raise

    async def call_module_async(
        self,
        name: str,
        fn: Callable[..., Any],
        *args: Any,
        **kwargs: Any,
    ) -> Tuple[bool, Any, str]:
        """
        Executes a dispatch call into a registered module under its single-flight
        circuit breaker. Returns `(ok, result_or_none, status_or_error)`.
        """
        with self._lock:
            slot = self._slots.get(name)
        if slot is None:
            return False, None, f"MODULE_NOT_REGISTERED:{name}"

        allowed, c_state, is_probe = slot.breaker.before_call()
        if not allowed:
            return False, None, f"CIRCUIT_{c_state.upper()}"

        try:
            res = fn(*args, **kwargs)
            if inspect.isawaitable(res):
                res = await res
            slot.breaker.record_success(is_probe=is_probe)
            with self._lock:
                if self._running:
                    slot.status = STATE_ACTIVE
                slot.last_error = ""
            return True, res, "ok"
        except asyncio.CancelledError:
            # Never swallow CancelledError; release probe flag safely
            if is_probe:
                slot.breaker.record_failure("cancelled", is_probe=True)
            raise
        except Exception as exc:
            redacted = safe_redact(exc)
            next_cs = slot.breaker.record_failure(redacted, is_probe=is_probe)
            with self._lock:
                slot.last_error = redacted[:240]
                if self._running:
                    slot.status = STATE_CIRCUIT_OPEN if next_cs == CIRCUIT_OPEN else STATE_DEGRADED
            self._record_event(name, "dispatch_failed", redacted)
            return False, None, redacted[:240]

    def call_module_sync(
        self,
        name: str,
        fn: Callable[..., Any],
        *args: Any,
        **kwargs: Any,
    ) -> Tuple[bool, Any, str]:
        """Synchronous single-flight circuit-breaker wrapper for thread/sync callers."""
        with self._lock:
            slot = self._slots.get(name)
        if slot is None:
            return False, None, f"MODULE_NOT_REGISTERED:{name}"

        allowed, c_state, is_probe = slot.breaker.before_call()
        if not allowed:
            return False, None, f"CIRCUIT_{c_state.upper()}"

        try:
            res = fn(*args, **kwargs)
            slot.breaker.record_success(is_probe=is_probe)
            with self._lock:
                if self._running:
                    slot.status = STATE_ACTIVE
                slot.last_error = ""
            return True, res, "ok"
        except Exception as exc:
            redacted = safe_redact(exc)
            next_cs = slot.breaker.record_failure(redacted, is_probe=is_probe)
            with self._lock:
                slot.last_error = redacted[:240]
                if self._running:
                    slot.status = STATE_CIRCUIT_OPEN if next_cs == CIRCUIT_OPEN else STATE_DEGRADED
            self._record_event(name, "dispatch_failed", redacted)
            return False, None, redacted[:240]

    def health_report(self) -> Dict[str, Any]:
        now = float(self._clock_fn())
        with self._lock:
            running = self._running
            slots = list(self._slots.values())
            task_count = len(self._tasks)

        modules_out: Dict[str, Dict[str, Any]] = {}
        active_count = 0
        degraded_count = 0
        open_count = 0
        for slot in slots:
            snap = slot.breaker.snapshot()
            status = slot.status
            if status == STATE_ACTIVE:
                active_count += 1
            elif status == STATE_CIRCUIT_OPEN:
                open_count += 1
            elif status in (STATE_DEGRADED, STATE_HALF_OPEN):
                degraded_count += 1
            uptime = max(0.0, now - slot.started_at_mono) if slot.started_at_mono is not None and running else 0.0
            details: Dict[str, Any] = {}
            if slot.health_fn is not None:
                try:
                    raw_details = slot.health_fn()
                    if isinstance(raw_details, dict):
                        details = dict(raw_details)
                except Exception as exc:
                    details = {"healthError": safe_redact(exc)[:160]}
            modules_out[slot.name] = {
                "status": status,
                "circuitState": snap["circuitState"],
                "probeInFlight": snap["probeInFlight"],
                "failureCount": snap["totalFailures"],
                "consecutiveFailures": snap["consecutiveFailures"],
                "tickCount": int(slot.tick_count),
                "uptimeSec": round(uptime, 2),
                "lastError": slot.last_error or snap["lastError"],
                "details": details,
            }

        overall = STATE_STOPPED
        if running:
            if open_count > 0 or degraded_count > 0:
                overall = STATE_DEGRADED
            else:
                overall = STATE_ACTIVE

        return {
            "orchestratorState": overall,
            "running": running,
            "modulesCount": len(slots),
            "activeCount": active_count,
            "degradedCount": degraded_count,
            "openCircuitCount": open_count,
            "trackedTasks": task_count,
            "stopSignaled": self._stop_event.is_set(),
            "modules": modules_out,
        }
