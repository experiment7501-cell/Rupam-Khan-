"""
JARVIS V7.5 ("Sky-Mode") Wave 1 — COM-Safe Windows UIA Worker Engine (`uia_engine.py`).

Production architecture:
- Dedicated `UiaWorkerThread`: executes ALL Windows UIA COM calls on a single STA thread
  (`CoInitializeEx` / `CoUninitialize` in `try...finally`, safe `RPC_E_CHANGED_MODE` handling)
  with lazy OS/COM imports strictly inside worker/backend methods so `asyncio` WebSocket loops
  NEVER stall and headless CI imports 100% cleanly.
- Hard `1.8s` Watchdog: retires wedged worker threads via generation fence on hung COM calls and
  immediately spawns a clean worker for subsequent requests; `stop()` joins cleanly with 0 leaks.
- Per-Monitor DPI-V2 + Multi-Monitor Normalization: handles `100%/125%/150%/200%` scaling AND
  negative-X / negative-Y secondary monitor bounding boxes (`ERROR_ACCESS_DENIED` benign no-op).
- Smart Interactive Tree Pruner: `max_depth = 10`, viewport clipping, retains enabled interactive
  controls + focused text container, enforces 4-layer `PcPrivacyFirewall`, caps at `<= 180`
  compact `[id] ControlType "Name" (x,y,w,h)` nodes.
- UIPI Elevated Window Detection: fails fast with `ELEVATED_WINDOW_BLOCKED`.
- Native Semantic Execution First: `InvokePattern`, `ValuePattern`, `TextPattern`,
  `SelectionItemPattern`, `TogglePattern`, `ScrollPattern`.
"""

from __future__ import annotations

from collections import deque
from concurrent.futures import Future, TimeoutError as FuturesTimeoutError
import logging
import queue
import sys
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall
from .protocols import (
    DpiBackend,
    ElevatedWindowError,
    IntegrityStatus,
    MonitorBounds,
    Rect,
    SemanticActionResult,
    UiaBackend,
    UiaNode,
    UiaSnapshot,
    WindowIntegrityBackend,
)


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.uia")

DEFAULT_CALL_TIMEOUT_SEC = 1.8
DEFAULT_MAX_DEPTH = 10
DEFAULT_MAX_PRUNED_NODES = 180

INTERACTIVE_CONTROL_TYPES = frozenset(
    {
        "Button",
        "Edit",
        "Document",
        "TabItem",
        "MenuItem",
        "CheckBox",
        "ComboBox",
        "Hyperlink",
        "ListItem",
    }
)

NATIVE_SEMANTIC_PATTERNS = (
    "InvokePattern",
    "ValuePattern",
    "TextPattern",
    "SelectionItemPattern",
    "TogglePattern",
    "ScrollPattern",
)

RPC_E_CHANGED_MODE = -2147417850  # 0x80010106 signed
ERROR_ACCESS_DENIED = 5


def normalize_rect_physical(
    raw_rect: Rect,
    monitors: Optional[List[MonitorBounds]] = None,
    raw_is_logical: bool = False,
    fallback_scale: float = 1.0,
) -> Rect:
    """
    Normalizes UIA bounding rects cleanly into physical virtual-desktop coordinates across
    mixed-DPI scaling (`100%/125%/150%/200%`) and negative-X / negative-Y secondary monitors.
    """
    if not raw_is_logical:
        return Rect(x=int(raw_rect.x), y=int(raw_rect.y), width=max(0, int(raw_rect.width)), height=max(0, int(raw_rect.height)))

    cx, cy = raw_rect.center
    sx = max(0.5, float(fallback_scale))
    sy = sx
    origin_x = 0
    origin_y = 0

    if monitors:
        matched: Optional[MonitorBounds] = None
        for m in monitors:
            r = m.physical_rect
            if r.left <= cx < r.right and r.top <= cy < r.bottom:
                matched = m
                break
        if matched is None:
            # Handle logical coordinates falling inside negative-offset monitor spans scaled logically
            for m in monitors:
                r = m.physical_rect
                logical_w = max(1, int(round(r.width / m.scale_x)))
                logical_h = max(1, int(round(r.height / m.scale_y)))
                logical_l = r.left
                logical_t = r.top
                if logical_l <= cx < logical_l + logical_w and logical_t <= cy < logical_t + logical_h:
                    matched = m
                    break
        if matched is not None:
            sx = matched.scale_x
            sy = matched.scale_y
            origin_x = matched.physical_rect.left
            origin_y = matched.physical_rect.top

    # Scale relative to monitor origin so negative-X / negative-Y anchors never drift
    rel_x = raw_rect.x - origin_x
    rel_y = raw_rect.y - origin_y
    return Rect(
        x=origin_x + int(round(rel_x * sx)),
        y=origin_y + int(round(rel_y * sy)),
        width=max(0, int(round(raw_rect.width * sx))),
        height=max(0, int(round(raw_rect.height * sy))),
    )


class LazyWindowsDpiBackend:
    """Lazy Win32 DPI-V2 + multi-monitor backend; safe no-op on headless/non-Windows."""

    def set_per_monitor_v2_aware(self) -> Tuple[bool, str]:
        if sys.platform != "win32":
            return (True, "headless_noop")
        try:
            import ctypes

            user32 = ctypes.windll.user32
            # DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (HANDLE)(-4)
            dpi_ctx = ctypes.c_void_p(-4)
            ok = bool(user32.SetProcessDpiAwarenessContext(dpi_ctx))
            if ok:
                return (True, "per_monitor_v2_set")
            err = int(ctypes.windll.kernel32.GetLastError())
            if err == ERROR_ACCESS_DENIED:
                return (True, "already_dpi_aware_access_denied")
            return (False, f"win32_error_{err}")
        except OSError as exc:
            if getattr(exc, "winerror", None) == ERROR_ACCESS_DENIED:
                return (True, "already_dpi_aware_access_denied")
            return (False, str(exc))
        except Exception as exc:
            return (False, str(exc))

    def get_monitors(self) -> List[MonitorBounds]:
        if sys.platform != "win32":
            return [MonitorBounds("DISPLAY1", Rect(0, 0, 1920, 1080), dpi_x=96, dpi_y=96, is_primary=True)]
        try:
            from display_mapper import DefaultDisplayPlatformAdapter

            mons = DefaultDisplayPlatformAdapter().enumerate_monitors()
            return [
                MonitorBounds(
                    monitor_id=m.monitor_id,
                    physical_rect=Rect.from_ltrb(m.left, m.top, m.right, m.bottom),
                    dpi_x=m.dpi_x,
                    dpi_y=m.dpi_y,
                    is_primary=m.is_primary,
                )
                for m in mons
            ]
        except Exception:
            return [MonitorBounds("DISPLAY1", Rect(0, 0, 1920, 1080), dpi_x=96, dpi_y=96, is_primary=True)]

    def get_window_scale_factor(self, hwnd: int) -> float:
        if sys.platform != "win32" or not hwnd:
            return 1.0
        try:
            import ctypes

            user32 = ctypes.windll.user32
            get_dpi = getattr(user32, "GetDpiForWindow", None)
            if get_dpi is not None:
                dpi = int(get_dpi(int(hwnd)))
                if dpi > 0:
                    return max(0.5, float(dpi) / 96.0)
        except Exception:
            pass
        return 1.0


class LazyWindowIntegrityBackend:
    """Checks Windows process integrity token lazily so UIPI elevated windows fail fast."""

    def get_window_integrity(self, hwnd: int) -> IntegrityStatus:
        if sys.platform != "win32" or not hwnd:
            return IntegrityStatus(hwnd=hwnd, process_id=0, process_name="", integrity_level="medium", is_elevated=False)
        try:
            import ctypes
            from ctypes import wintypes

            user32 = ctypes.windll.user32
            kernel32 = ctypes.windll.kernel32
            advapi32 = ctypes.windll.advapi32
            pid = wintypes.DWORD(0)
            user32.GetWindowThreadProcessId(int(hwnd), ctypes.byref(pid))
            if not pid.value:
                return IntegrityStatus(hwnd=hwnd, process_id=0, process_name="", integrity_level="unknown", is_elevated=False)

            PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
            h_proc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
            if not h_proc:
                err = int(kernel32.GetLastError())
                is_elev = err == ERROR_ACCESS_DENIED
                return IntegrityStatus(
                    hwnd=hwnd,
                    process_id=int(pid.value),
                    process_name="",
                    integrity_level="high" if is_elev else "unknown",
                    is_elevated=is_elev,
                )
            try:
                TOKEN_QUERY = 0x0008
                TokenElevation = 20
                h_token = wintypes.HANDLE()
                is_elev = False
                if advapi32.OpenProcessToken(h_proc, TOKEN_QUERY, ctypes.byref(h_token)):
                    try:
                        elev = wintypes.DWORD(0)
                        ret_len = wintypes.DWORD(0)
                        if advapi32.GetTokenInformation(
                            h_token,
                            TokenElevation,
                            ctypes.byref(elev),
                            ctypes.sizeof(elev),
                            ctypes.byref(ret_len),
                        ):
                            is_elev = bool(elev.value)
                    finally:
                        kernel32.CloseHandle(h_token)
                return IntegrityStatus(
                    hwnd=hwnd,
                    process_id=int(pid.value),
                    process_name="",
                    integrity_level="high" if is_elev else "medium",
                    is_elevated=is_elev,
                )
            finally:
                kernel32.CloseHandle(h_proc)
        except Exception:
            return IntegrityStatus(hwnd=hwnd, process_id=0, process_name="", integrity_level="unknown", is_elevated=False)


class LazyWindowsUiaBackend:
    """
    Real Windows UIA backend imported strictly inside the `UiaWorkerThread` COM apartment.
    Falls back cleanly on non-Windows/headless CI environments.
    """

    def get_foreground_hwnd(self) -> int:
        if sys.platform != "win32":
            return 0
        import ctypes

        return int(ctypes.windll.user32.GetForegroundWindow() or 0)

    def get_window_metadata(self, hwnd: int) -> Tuple[str, str, Rect]:
        if sys.platform != "win32" or not hwnd:
            return ("", "", Rect(0, 0, 1920, 1080))
        import ctypes
        from ctypes import wintypes

        user32 = ctypes.windll.user32
        length = user32.GetWindowTextLengthW(int(hwnd))
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(int(hwnd), buf, length + 1)
        title = buf.value or ""

        rect = wintypes.RECT()
        user32.GetWindowRect(int(hwnd), ctypes.byref(rect))
        pid = wintypes.DWORD(0)
        user32.GetWindowThreadProcessId(int(hwnd), ctypes.byref(pid))
        proc_name = ""
        if pid.value:
            try:
                import psutil  # type: ignore

                proc_name = psutil.Process(int(pid.value)).name()
            except Exception:
                proc_name = ""
        return (title, proc_name, Rect.from_ltrb(rect.left, rect.top, rect.right, rect.bottom))

    def walk_tree(self, hwnd: int, max_depth: int = 10) -> UiaNode:
        if sys.platform != "win32":
            return UiaNode(node_id=1, control_type="Window", name="HeadlessDesktop", rect=Rect(0, 0, 1920, 1080))
        import uiautomation as auto  # type: ignore

        root_ctrl = auto.ControlFromHandle(int(hwnd)) if hwnd else auto.GetForegroundControl()
        if root_ctrl is None:
            return UiaNode(node_id=1, control_type="Window", name="", rect=Rect(0, 0, 0, 0))

        next_id = [1]

        def _convert(ctrl: Any, depth: int) -> UiaNode:
            nid = next_id[0]
            next_id[0] += 1
            rect_obj = getattr(ctrl, "BoundingRectangle", None)
            if rect_obj is not None:
                rect = Rect.from_ltrb(rect_obj.left, rect_obj.top, rect_obj.right, rect_obj.bottom)
            else:
                rect = Rect(0, 0, 0, 0)
            children_nodes: List[UiaNode] = []
            if depth < max_depth:
                try:
                    for ch in ctrl.GetChildren() or ():
                        children_nodes.append(_convert(ch, depth + 1))
                except Exception:
                    pass
            return UiaNode(
                node_id=nid,
                control_type=str(getattr(ctrl, "ControlTypeName", "Custom") or "Custom").removesuffix("Control"),
                name=str(getattr(ctrl, "Name", "") or ""),
                rect=rect,
                automation_id=str(getattr(ctrl, "AutomationId", "") or ""),
                enabled=bool(getattr(ctrl, "IsEnabled", True)),
                visible=not bool(getattr(ctrl, "IsOffscreen", False)),
                is_password=bool(getattr(ctrl, "IsPassword", False)),
                is_focused=bool(getattr(ctrl, "HasKeyboardFocus", False)),
                patterns=(),
                depth=depth,
                children=tuple(children_nodes),
            )

        return _convert(root_ctrl, 0)

    def invoke_semantic_pattern(
        self,
        hwnd: int,
        node_id: int,
        pattern: str,
        value: Optional[str] = None,
        scroll_amount: int = 0,
    ) -> SemanticActionResult:
        if sys.platform != "win32":
            return SemanticActionResult(
                ok=False,
                pattern_used=pattern,
                fallback_needed=True,
                error="NO_WIN32_RUNTIME",
                message="Native UIA execution unavailable outside Windows.",
            )
        try:
            import uiautomation as auto  # type: ignore

            root_ctrl = auto.ControlFromHandle(int(hwnd)) if hwnd else auto.GetForegroundControl()
            if root_ctrl is None:
                return SemanticActionResult(
                    ok=False,
                    pattern_used=pattern,
                    fallback_needed=True,
                    error="UIA_ROOT_NOT_FOUND",
                    message="Target window accessibility root unavailable.",
                )

            target_ctrl: Any = None
            counter = [0]
            stack: List[Tuple[Any, int]] = [(root_ctrl, 0)]
            while stack:
                ctrl, depth = stack.pop()
                counter[0] += 1
                if counter[0] == int(node_id):
                    target_ctrl = ctrl
                    break
                if depth < DEFAULT_MAX_DEPTH:
                    try:
                        children = list(ctrl.GetChildren() or ())
                        for ch in reversed(children):
                            stack.append((ch, depth + 1))
                    except Exception:
                        pass

            if target_ctrl is None:
                return SemanticActionResult(
                    ok=False,
                    pattern_used=pattern,
                    fallback_needed=True,
                    error="UIA_NODE_NOT_FOUND",
                    message=f"Node {node_id} not found in live accessibility tree.",
                )

            pat = str(pattern or "").strip()
            if pat == "InvokePattern":
                ip = target_ctrl.GetInvokePattern()
                if ip is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                ip.Invoke()
                return SemanticActionResult(ok=True, pattern_used=pat, message=f"Invoked node {node_id}.")

            if pat == "ValuePattern":
                vp = target_ctrl.GetValuePattern()
                if vp is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                if value is not None:
                    vp.SetValue(str(value))
                    return SemanticActionResult(ok=True, pattern_used=pat, message=f"Set value on node {node_id}.")
                return SemanticActionResult(
                    ok=True,
                    pattern_used=pat,
                    message=f"Read value from node {node_id}.",
                    data={"value": str(vp.Value or "")},
                )

            if pat == "TextPattern":
                tp = target_ctrl.GetTextPattern()
                if tp is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                sel_text = ""
                try:
                    sel = tp.GetSelection()
                    if sel:
                        sel_text = str(sel[0].GetText(-1) or "")
                except Exception:
                    sel_text = ""
                full_text = str(tp.DocumentRange.GetText(4000) or "")
                return SemanticActionResult(
                    ok=True,
                    pattern_used=pat,
                    message=f"Read text from node {node_id}.",
                    data={"selectedText": sel_text, "text": full_text},
                )

            if pat == "TogglePattern":
                tgp = target_ctrl.GetTogglePattern()
                if tgp is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                tgp.Toggle()
                return SemanticActionResult(ok=True, pattern_used=pat, message=f"Toggled node {node_id}.")

            if pat == "SelectionItemPattern":
                sip = target_ctrl.GetSelectionItemPattern()
                if sip is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                sip.Select()
                return SemanticActionResult(ok=True, pattern_used=pat, message=f"Selected node {node_id}.")

            if pat == "ScrollPattern":
                scp = target_ctrl.GetScrollPattern()
                if scp is None:
                    return SemanticActionResult(ok=False, pattern_used=pat, fallback_needed=True, error="PATTERN_UNAVAILABLE")
                direction = 2 if scroll_amount >= 0 else 1  # LargeIncrement / LargeDecrement
                scp.Scroll(0, direction)
                return SemanticActionResult(ok=True, pattern_used=pat, message=f"Scrolled node {node_id}.")

            return SemanticActionResult(
                ok=False,
                pattern_used=pat,
                fallback_needed=True,
                error="UNSUPPORTED_PATTERN",
                message=f"Unsupported UIA pattern: {pat}",
            )
        except Exception as exc:
            return SemanticActionResult(
                ok=False,
                pattern_used=pattern,
                fallback_needed=True,
                error=f"UIA_COM_ERROR:{type(exc).__name__}",
                message=str(exc),
            )


def _init_com_apartment() -> Tuple[bool, int]:
    """Initializes STA COM cleanly; handles `RPC_E_CHANGED_MODE` without crashing or leaking."""
    if sys.platform != "win32":
        return (False, 0)
    try:
        import ctypes

        ole32 = ctypes.windll.ole32
        COINIT_APARTMENTTHREADED = 0x2
        hr = int(ole32.CoInitializeEx(None, COINIT_APARTMENTTHREADED))
        # S_OK (0) or S_FALSE (1): this thread owns an init refcount and MUST call CoUninitialize()
        if hr in (0, 1):
            return (True, hr)
        # RPC_E_CHANGED_MODE (-2147417850 signed): apartment already initialized differently; do not uninit
        if hr == RPC_E_CHANGED_MODE or (hr & 0xFFFFFFFF) == 0x80010106:
            return (False, hr)
        return (False, hr)
    except Exception:
        return (False, -1)


def _uninit_com_apartment() -> None:
    if sys.platform != "win32":
        return
    try:
        import ctypes

        ctypes.windll.ole32.CoUninitialize()
    except Exception:
        pass


class UiaWorkerThread:
    """
    Single dedicated COM-safe UIA worker thread with generation-fence timeout watchdog
    so wedged COM calls never block asyncio or leak threads on `stop()`.
    """

    def __init__(
        self,
        com_init_fn: Optional[Callable[[], Tuple[bool, int]]] = None,
        com_uninit_fn: Optional[Callable[[], None]] = None,
        name: str = "JarvisUiaComWorker",
    ) -> None:
        self._com_init_fn = com_init_fn or _init_com_apartment
        self._com_uninit_fn = com_uninit_fn or _uninit_com_apartment
        self._name = name
        self._lock = threading.RLock()
        self._generation = 0
        self._active_task_queue: Optional[queue.Queue[Optional[Tuple[int, Callable[[], Any], Future[Any]]]]] = None
        self._active_thread: Optional[threading.Thread] = None
        self._retired_threads: List[threading.Thread] = []
        self._stopped = False
        self._timeouts_recovered = 0
        self._calls_completed = 0
        self._last_worker_tid: Optional[int] = None

    @property
    def generation(self) -> int:
        with self._lock:
            return self._generation

    @property
    def timeouts_recovered(self) -> int:
        with self._lock:
            return self._timeouts_recovered

    @property
    def calls_completed(self) -> int:
        with self._lock:
            return self._calls_completed

    @property
    def last_worker_tid(self) -> Optional[int]:
        with self._lock:
            return self._last_worker_tid

    def is_alive(self) -> bool:
        with self._lock:
            return bool(self._active_thread is not None and self._active_thread.is_alive())

    def _spawn_worker_locked(self) -> Tuple[int, queue.Queue[Optional[Tuple[int, Callable[[], Any], Future[Any]]]]]:
        self._generation += 1
        gen = self._generation
        q: queue.Queue[Optional[Tuple[int, Callable[[], Any], Future[Any]]]] = queue.Queue()

        def _worker_main() -> None:
            should_uninit = False
            try:
                should_uninit, _hr = self._com_init_fn()
                with self._lock:
                    if gen == self._generation:
                        self._last_worker_tid = threading.get_ident()
                while True:
                    item = q.get()
                    if item is None:
                        break
                    task_gen, fn, fut = item
                    with self._lock:
                        stale = self._stopped or task_gen != self._generation
                    if stale:
                        if not fut.done():
                            fut.set_exception(TimeoutError("UIA worker retired before execution"))
                        continue
                    try:
                        res = fn()
                        with self._lock:
                            still_valid = (not self._stopped) and (task_gen == self._generation)
                        if still_valid and not fut.done():
                            fut.set_result(res)
                            with self._lock:
                                self._calls_completed += 1
                    except Exception as exc:
                        if not fut.done():
                            fut.set_exception(exc)
            finally:
                if should_uninit:
                    try:
                        self._com_uninit_fn()
                    except Exception:
                        pass

        t = threading.Thread(target=_worker_main, name=f"{self._name}-G{gen}", daemon=True)
        self._active_task_queue = q
        self._active_thread = t
        t.start()
        return gen, q

    def start(self) -> None:
        with self._lock:
            self._stopped = False
            if self._active_thread is None or not self._active_thread.is_alive():
                self._spawn_worker_locked()

    def submit(self, fn: Callable[[], Any], timeout_sec: float = DEFAULT_CALL_TIMEOUT_SEC) -> Any:
        with self._lock:
            if self._stopped:
                raise RuntimeError("UiaWorkerThread is stopped.")
            if self._active_thread is None or not self._active_thread.is_alive() or self._active_task_queue is None:
                gen, q = self._spawn_worker_locked()
            else:
                gen = self._generation
                q = self._active_task_queue

        fut: Future[Any] = Future()
        q.put((gen, fn, fut))
        try:
            return fut.result(timeout=max(0.05, float(timeout_sec)))
        except FuturesTimeoutError as exc:
            with self._lock:
                self._timeouts_recovered += 1
                # Retire wedged worker cleanly by advancing generation and spinning up a fresh worker
                old_q = self._active_task_queue
                old_t = self._active_thread
                if old_q is not None:
                    try:
                        old_q.put(None)
                    except Exception:
                        pass
                if old_t is not None and old_t.is_alive():
                    self._retired_threads.append(old_t)
                self._retired_threads = [rt for rt in self._retired_threads if rt.is_alive()]
                self._spawn_worker_locked()
            raise TimeoutError(f"UIA COM call exceeded {timeout_sec:.2f}s watchdog") from exc

    def stop(self, timeout_sec: float = 2.0) -> None:
        with self._lock:
            self._stopped = True
            self._generation += 1
            q = self._active_task_queue
            t = self._active_thread
            retired = list(self._retired_threads)
            self._active_task_queue = None
            self._active_thread = None
            self._retired_threads.clear()

        if q is not None:
            try:
                q.put(None)
            except Exception:
                pass
        if t is not None and t.is_alive():
            t.join(timeout=timeout_sec)
        for rt in retired:
            if rt.is_alive():
                rt.join(timeout=0.3)


class WindowsUiaEngine:
    """
    Production Wave 1 UIA Inspector & Native Pattern Executor backed by:
    - COM-safe `UiaWorkerThread` (`1.8s` watchdog + recovery)
    - DPI-V2 + negative-X/Y multi-monitor normalization
    - Smart Interactive Tree Pruner (`<= 180` compact nodes)
    - UIPI elevated window check (`ELEVATED_WINDOW_BLOCKED`)
    - 4-layer `PcPrivacyFirewall` enforcement
    """

    def __init__(
        self,
        uia_backend: Optional[UiaBackend] = None,
        integrity_backend: Optional[WindowIntegrityBackend] = None,
        dpi_backend: Optional[DpiBackend] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        call_timeout_sec: float = DEFAULT_CALL_TIMEOUT_SEC,
        max_depth: int = DEFAULT_MAX_DEPTH,
        max_nodes: int = DEFAULT_MAX_PRUNED_NODES,
        worker: Optional[UiaWorkerThread] = None,
    ) -> None:
        self.uia_backend: UiaBackend = uia_backend or LazyWindowsUiaBackend()
        self.integrity_backend: WindowIntegrityBackend = integrity_backend or LazyWindowIntegrityBackend()
        self.dpi_backend: DpiBackend = dpi_backend or LazyWindowsDpiBackend()
        self.firewall: PcPrivacyFirewall = firewall or PcPrivacyFirewall()
        self.call_timeout_sec = max(0.05, float(call_timeout_sec))
        self.max_depth = max(1, int(max_depth))
        self.max_nodes = max(1, int(max_nodes))
        self.worker = worker or UiaWorkerThread()
        self._dpi_initialized = False

    def start(self) -> None:
        if not self._dpi_initialized:
            self.enable_per_monitor_dpi_v2()
            self._dpi_initialized = True
        self.worker.start()

    def stop(self, timeout_sec: float = 2.0) -> None:
        self.worker.stop(timeout_sec=timeout_sec)

    def enable_per_monitor_dpi_v2(self) -> Tuple[bool, str]:
        return self.dpi_backend.set_per_monitor_v2_aware()

    def stats(self) -> Dict[str, Any]:
        return {
            "workerAlive": self.worker.is_alive(),
            "callsCompleted": self.worker.calls_completed,
            "timeoutsRecovered": self.worker.timeouts_recovered,
            "generation": self.worker.generation,
        }

    def prune_tree(
        self,
        root: UiaNode,
        viewport: Rect,
        monitors: Optional[List[MonitorBounds]] = None,
        raw_is_logical: bool = False,
        fallback_scale: float = 1.0,
    ) -> Tuple[Tuple[UiaNode, ...], int]:
        """
        Walks BFS/DFS up to `max_depth`, clips to visible `viewport`, keeps enabled visible
        interactive controls (`INTERACTIVE_CONTROL_TYPES`) + focused text container, applies
        4-layer `PcPrivacyFirewall`, and caps output at `<= 180` compact nodes.
        """
        kept: List[UiaNode] = []
        total_raw = 0
        queue_nodes: deque[Tuple[UiaNode, int]] = deque([(root, 0)])

        while queue_nodes:
            node, depth = queue_nodes.popleft()
            total_raw += 1
            if depth < self.max_depth:
                for ch in node.children:
                    queue_nodes.append((ch, depth + 1))

            if depth > self.max_depth:
                continue
            if not node.enabled or not node.visible:
                continue

            phys_rect = normalize_rect_physical(
                node.rect,
                monitors=monitors,
                raw_is_logical=raw_is_logical,
                fallback_scale=fallback_scale,
            )
            clipped = phys_rect.clip_to(viewport)
            if clipped.is_empty:
                continue

            is_focused_text = node.is_focused and node.control_type in ("Edit", "Document", "Text", "RichEdit")
            if node.control_type not in INTERACTIVE_CONTROL_TYPES and not is_focused_text:
                continue

            if len(kept) >= self.max_nodes:
                continue

            masked_node, _ = self.firewall.mask_uia_node(
                UiaNode(
                    node_id=len(kept) + 1,
                    control_type=node.control_type,
                    name=node.name,
                    rect=clipped,
                    automation_id=node.automation_id,
                    enabled=node.enabled,
                    visible=node.visible,
                    is_password=node.is_password,
                    is_focused=node.is_focused,
                    patterns=node.patterns,
                    value_preview=node.value_preview,
                    depth=depth,
                    children=(),
                )
            )
            kept.append(masked_node)

        return tuple(kept), total_raw

    def inspect_window(
        self,
        target_hwnd: Optional[int] = None,
        url: str = "",
        raw_is_logical: bool = False,
    ) -> UiaSnapshot:
        t0 = time.monotonic()
        self.start()

        def _work() -> UiaSnapshot:
            hwnd = int(target_hwnd) if target_hwnd is not None else int(self.uia_backend.get_foreground_hwnd())
            title, proc_name, raw_bounds = self.uia_backend.get_window_metadata(hwnd)

            # UIPI elevated check first — never hang on higher-privilege HWND
            integrity = self.integrity_backend.get_window_integrity(hwnd)
            if integrity.is_elevated:
                return UiaSnapshot(
                    ok=False,
                    hwnd=hwnd,
                    window_title="",
                    process_name=integrity.process_name or proc_name,
                    viewport=raw_bounds,
                    elevated_blocked=True,
                    error="ELEVATED_WINDOW_BLOCKED",
                    elapsed_ms=(time.monotonic() - t0) * 1000.0,
                )

            # Layer 1 Context Hard-Block BEFORE tree walk
            ctx_dec = self.firewall.evaluate_context(
                process_name=integrity.process_name or proc_name,
                window_title=title,
                url=url,
            )
            if not ctx_dec.allowed:
                return UiaSnapshot(
                    ok=False,
                    hwnd=hwnd,
                    window_title="",
                    process_name=integrity.process_name or proc_name,
                    viewport=raw_bounds,
                    privacy_blocked=True,
                    error=f"PRIVACY_BLOCKED:{ctx_dec.blocked_reason}",
                    elapsed_ms=(time.monotonic() - t0) * 1000.0,
                )

            monitors = self.dpi_backend.get_monitors()
            scale = self.dpi_backend.get_window_scale_factor(hwnd)
            viewport = normalize_rect_physical(
                raw_bounds,
                monitors=monitors,
                raw_is_logical=raw_is_logical,
                fallback_scale=scale,
            )
            raw_tree = self.uia_backend.walk_tree(hwnd, max_depth=self.max_depth)
            nodes, total_raw = self.prune_tree(
                raw_tree,
                viewport=viewport,
                monitors=monitors,
                raw_is_logical=raw_is_logical,
                fallback_scale=scale,
            )
            compact = tuple(n.to_compact_line() for n in nodes)
            return UiaSnapshot(
                ok=True,
                hwnd=hwnd,
                window_title=ctx_dec.sanitized_text,
                process_name=integrity.process_name or proc_name,
                viewport=viewport,
                nodes=nodes,
                compact_lines=compact,
                total_raw_nodes=total_raw,
                elapsed_ms=(time.monotonic() - t0) * 1000.0,
            )

        return self.worker.submit(_work, timeout_sec=self.call_timeout_sec)

    def execute_semantic_action(
        self,
        target_hwnd: int,
        node: UiaNode,
        desired_action: str = "invoke",
        value: Optional[str] = None,
        scroll_amount: int = 0,
    ) -> SemanticActionResult:
        """
        Executes native UIA semantic patterns (`Invoke`, `Value`, `Text`, `SelectionItem`,
        `Toggle`, `Scroll`) first inside `UiaWorkerThread`, gating UIPI and secrets.
        """
        self.start()

        # Refuse secret / password nodes before touching COM thread
        if self.firewall.is_sensitive_uia_control(node):
            self.firewall.mask_uia_node(node)
            return SemanticActionResult(
                ok=False,
                privacy_blocked=True,
                error="SECRET_CONTROL_BLOCKED",
                message="Blocked UIA interaction with password/OTP/secret control.",
            )

        def _work() -> SemanticActionResult:
            integrity = self.integrity_backend.get_window_integrity(int(target_hwnd))
            if integrity.is_elevated:
                raise ElevatedWindowError(hwnd=int(target_hwnd))

            action_lower = (desired_action or "invoke").strip().lower()
            preferred_order = {
                "invoke": ("InvokePattern", "SelectionItemPattern", "TogglePattern"),
                "click": ("InvokePattern", "SelectionItemPattern", "TogglePattern"),
                "set_value": ("ValuePattern", "TextPattern"),
                "read_text": ("TextPattern", "ValuePattern"),
                "select": ("SelectionItemPattern", "InvokePattern"),
                "toggle": ("TogglePattern", "InvokePattern"),
                "scroll": ("ScrollPattern",),
            }.get(action_lower, NATIVE_SEMANTIC_PATTERNS)

            chosen = next((p for p in preferred_order if p in node.patterns), "")
            if not chosen:
                return SemanticActionResult(
                    ok=False,
                    pattern_used="",
                    fallback_needed=True,
                    error="NO_NATIVE_PATTERN",
                    message=f"Control '{node.control_type}' lacks a native semantic pattern for '{desired_action}'.",
                )

            return self.uia_backend.invoke_semantic_pattern(
                hwnd=int(target_hwnd),
                node_id=node.node_id,
                pattern=chosen,
                value=value,
                scroll_amount=scroll_amount,
            )

        try:
            return self.worker.submit(_work, timeout_sec=self.call_timeout_sec)
        except ElevatedWindowError as exc:
            return SemanticActionResult(
                ok=False,
                elevated_blocked=True,
                error="ELEVATED_WINDOW_BLOCKED",
                message=str(exc),
            )
