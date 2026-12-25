"""
Wave 5B-1 — Unified Windows Desktop Real-World Guards (`desktop_guards.py`).

Provides zero-external-dep Win32 safety & input primitives (100% injectable for
deterministic Linux CI and Windows testing):
- Single idempotent Per-Monitor V2 DPI bootstrap (`ensure_per_monitor_v2_dpi_awareness`).
- `ctypes.WinDLL(..., use_last_error=True)` + `_get_last_error_safe()` everywhere.
- Exact 64-bit / 32-bit Win32 `INPUT` Union (`sizeof(INPUT) == 40` on 64-bit, `28` on 32-bit).
- Virtual-desktop multi-monitor bounds (`SM_XVIRTUALSCREEN`..`SM_CYVIRTUALSCREEN`) with
  `MOUSEEVENTF_VIRTUALDESK` (`0x4000`) absolute normalization & return-count verification.
- Fail-closed UIPI elevation & integrity-level check (`TokenElevation`,
  `TokenIntegrityLevel`, and `ERROR_ACCESS_DENIED (5)` -> `UIPI_ELEVATED_TARGET`).
- Real `DesktopSecurityStateProbe` (`OpenInputDesktop` + `UOI_NAME` + `WTSSessionInfoEx`)
  eliminating hardcoded `is_secure_desktop=False`.
- `IsHungAppWindow` pre-check (`WINDOW_HUNG`).
- Safe cross-platform `is_process_alive_safe` (NEVER calls `os.kill(pid, 0)` on Windows!).
- Adaptive `wait_until` condition poller (replaces blind `time.sleep(...)`).
"""

from __future__ import annotations

import ctypes
from dataclasses import dataclass
import logging
import os
import sys
import threading
import time
from typing import Any, Callable, Dict, Optional, Protocol, Tuple, runtime_checkable

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.desktop_guards")


def _get_last_error_safe() -> int:
    """Reads `_get_last_error_safe()` on Windows (zero clobber) and returns 0 on non-Windows."""
    getter = getattr(ctypes, "get_last_error", None)
    if callable(getter):
        return int(getter())
    return 0

# Win32 constants
ERROR_ACCESS_DENIED = 5
ERROR_INVALID_PARAMETER = 87

SM_XVIRTUALSCREEN = 76
SM_YVIRTUALSCREEN = 77
SM_CXVIRTUALSCREEN = 78
SM_CYVIRTUALSCREEN = 79

INPUT_MOUSE = 0
INPUT_KEYBOARD = 1
INPUT_HARDWARE = 2

MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x01000
MOUSEEVENTF_VIRTUALDESK = 0x4000
MOUSEEVENTF_ABSOLUTE = 0x8000

PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
SYNCHRONIZE = 0x00100000
TOKEN_QUERY = 0x0008
TOKEN_ELEVATION = 20
TOKEN_INTEGRITY_LEVEL = 25
STILL_ACTIVE = 259

DESKTOP_READOBJECTS = 0x0001
UOI_NAME = 2

WTS_CURRENT_SERVER_HANDLE = 0
WTS_CURRENT_SESSION = -1
WTS_SESSION_INFO_EX = 25
WTS_SESSIONSTATE_LOCK = 0
WTS_SESSIONSTATE_UNLOCK = 1
WTS_SESSIONSTATE_UNKNOWN = 0xFFFFFFFF

CREATE_NO_WINDOW = 0x08000000

# Mandatory integrity RIDs
SECURITY_MANDATORY_LOW_RID = 0x1000
SECURITY_MANDATORY_MEDIUM_RID = 0x2000
SECURITY_MANDATORY_HIGH_RID = 0x3000
SECURITY_MANDATORY_SYSTEM_RID = 0x4000

# Pointer-width unsigned integer matching Win32 ULONG_PTR
ULONG_PTR = ctypes.c_size_t


# ==============================================================================
# Exact Win32 INPUT Union (ABI-matched: 40 bytes on 64-bit, 28 bytes on 32-bit)
# ==============================================================================

class MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", ctypes.c_int32),
        ("dy", ctypes.c_int32),
        ("mouseData", ctypes.c_uint32),
        ("dwFlags", ctypes.c_uint32),
        ("time", ctypes.c_uint32),
        ("dwExtraInfo", ULONG_PTR),
    ]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", ctypes.c_uint16),
        ("wScan", ctypes.c_uint16),
        ("dwFlags", ctypes.c_uint32),
        ("time", ctypes.c_uint32),
        ("dwExtraInfo", ULONG_PTR),
    ]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [
        ("uMsg", ctypes.c_uint32),
        ("wParamL", ctypes.c_uint16),
        ("wParamH", ctypes.c_uint16),
    ]


class _INPUT_UNION(ctypes.Union):
    _fields_ = [
        ("mi", MOUSEINPUT),
        ("ki", KEYBDINPUT),
        ("hi", HARDWAREINPUT),
    ]


class INPUT(ctypes.Structure):
    _anonymous_ = ("_union",)
    _fields_ = [
        ("type", ctypes.c_uint32),
        ("_union", _INPUT_UNION),
    ]


# ==============================================================================
# Unified Idempotent Per-Monitor V2 DPI Bootstrap
# ==============================================================================

_DPI_LOCK = threading.Lock()
_DPI_STATE: Dict[str, Any] = {"initialized": False, "ok": False, "mode": "uninitialized"}


def reset_dpi_bootstrap_state_for_tests() -> None:
    with _DPI_LOCK:
        _DPI_STATE["initialized"] = False
        _DPI_STATE["ok"] = False
        _DPI_STATE["mode"] = "uninitialized"


def ensure_per_monitor_v2_dpi_awareness(
    *,
    platform_name: Optional[str] = None,
    set_context_fn: Optional[Callable[[Any], bool]] = None,
    set_awareness_fn: Optional[Callable[[int], int]] = None,
    get_last_error_fn: Optional[Callable[[], int]] = None,
) -> Tuple[bool, str]:
    """
    Single idempotent process-wide PMv2 DPI initialization helper.
    Must be invoked once at daemon startup before pyautogui/UIA/screen capture.
    Always reads Win32 errors via `_get_last_error_safe()` (with `use_last_error=True`).
    """
    with _DPI_LOCK:
        if _DPI_STATE["initialized"] and set_context_fn is None and set_awareness_fn is None:
            return bool(_DPI_STATE["ok"]), str(_DPI_STATE["mode"])

        plat = platform_name if platform_name is not None else sys.platform
        if plat != "win32" and set_context_fn is None and set_awareness_fn is None:
            _DPI_STATE.update({"initialized": True, "ok": True, "mode": "non_windows_noop"})
            return True, "non_windows_noop"

        err_fn = get_last_error_fn or _get_last_error_safe
        try:
            if set_context_fn is None and plat == "win32":
                user32 = ctypes.WinDLL("user32", use_last_error=True)
                user32.SetProcessDpiAwarenessContext.argtypes = [ctypes.c_void_p]
                user32.SetProcessDpiAwarenessContext.restype = ctypes.c_int

                def _default_ctx(val: Any) -> bool:
                    return bool(user32.SetProcessDpiAwarenessContext(val))

                set_context_fn = _default_ctx

            if set_context_fn is not None:
                # DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (HANDLE)(-4)
                if bool(set_context_fn(ctypes.c_void_p(-4))):
                    res = (True, "per_monitor_v2_set")
                    if platform_name is None:
                        _DPI_STATE.update({"initialized": True, "ok": res[0], "mode": res[1]})
                    return res
                err = int(err_fn())
                if err == ERROR_ACCESS_DENIED:
                    res = (True, "already_dpi_aware_access_denied")
                    if platform_name is None:
                        _DPI_STATE.update({"initialized": True, "ok": res[0], "mode": res[1]})
                    return res
        except (AttributeError, OSError) as exc:
            if getattr(exc, "winerror", None) == ERROR_ACCESS_DENIED:
                res = (True, "already_dpi_aware_access_denied")
                if platform_name is None:
                    _DPI_STATE.update({"initialized": True, "ok": res[0], "mode": res[1]})
                return res
            LOGGER.debug("SetProcessDpiAwarenessContext unavailable, trying PMv1 fallback: %s", exc)

        # Fallback for older Windows builds: shcore.SetProcessDpiAwareness(2)
        try:
            if set_awareness_fn is None and plat == "win32":
                shcore = ctypes.WinDLL("shcore", use_last_error=True)
                shcore.SetProcessDpiAwareness.argtypes = [ctypes.c_int]
                shcore.SetProcessDpiAwareness.restype = ctypes.c_long

                def _default_aw(val: int) -> int:
                    return int(shcore.SetProcessDpiAwareness(val))

                set_awareness_fn = _default_aw

            if set_awareness_fn is not None:
                hr = int(set_awareness_fn(2))  # PROCESS_PER_MONITOR_DPI_AWARE
                if hr == 0:
                    res = (True, "per_monitor_v1_fallback")
                elif (hr & 0xFFFFFFFF) == 0x80070005:  # E_ACCESSDENIED
                    res = (True, "already_dpi_aware_access_denied")
                else:
                    res = (False, f"dpi_hresult_0x{hr & 0xFFFFFFFF:08x}")
                if platform_name is None:
                    _DPI_STATE.update({"initialized": True, "ok": res[0], "mode": res[1]})
                return res
        except Exception as exc:
            res = (False, f"dpi_error:{type(exc).__name__}")
            if platform_name is None:
                _DPI_STATE.update({"initialized": True, "ok": res[0], "mode": res[1]})
            return res

        return (False, "dpi_api_unavailable")


# ==============================================================================
# Virtual Desktop Bounds & 64-bit SendInput (MOUSEEVENTF_VIRTUALDESK)
# ==============================================================================

def get_virtual_desktop_bounds_win32(
    *,
    get_system_metrics_fn: Optional[Callable[[int], int]] = None,
) -> Tuple[int, int, int, int]:
    """Returns `(vx, vy, vw, vh)` supporting negative multi-monitor coordinates."""
    if get_system_metrics_fn is None:
        if sys.platform != "win32":
            return (0, 0, 1920, 1080)
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        user32.GetSystemMetrics.argtypes = [ctypes.c_int]
        user32.GetSystemMetrics.restype = ctypes.c_int
        get_system_metrics_fn = lambda idx: int(user32.GetSystemMetrics(idx))
    vx = int(get_system_metrics_fn(SM_XVIRTUALSCREEN))
    vy = int(get_system_metrics_fn(SM_YVIRTUALSCREEN))
    vw = max(1, int(get_system_metrics_fn(SM_CXVIRTUALSCREEN)))
    vh = max(1, int(get_system_metrics_fn(SM_CYVIRTUALSCREEN)))
    return (vx, vy, vw, vh)


def normalize_virtual_desktop_coord(x: int, y: int, vx: int, vy: int, vw: int, vh: int) -> Tuple[int, int]:
    """Maps physical virtual desktop `(x, y)` (incl. negative coords) into `[0, 65535]`."""
    nx = int(round((int(x) - int(vx)) * 65535.0 / float(max(1, int(vw) - 1))))
    ny = int(round((int(y) - int(vy)) * 65535.0 / float(max(1, int(vh) - 1))))
    return (max(0, min(65535, nx)), max(0, min(65535, ny)))


def is_point_in_virtual_bounds(x: int, y: int, vx: int, vy: int, vw: int, vh: int) -> bool:
    return int(vx) <= int(x) < int(vx) + max(1, int(vw)) and int(vy) <= int(y) < int(vy) + max(1, int(vh))


def build_virtual_mouse_inputs(
    x: Optional[int],
    y: Optional[int],
    vx: int,
    vy: int,
    vw: int,
    vh: int,
    *,
    button_flags: Tuple[int, ...] = (),
    mouse_data: int = 0,
) -> Tuple[INPUT, ...]:
    events = []
    if x is not None and y is not None:
        nx, ny = normalize_virtual_desktop_coord(x, y, vx, vy, vw, vh)
        ev = INPUT(type=INPUT_MOUSE)
        ev.mi = MOUSEINPUT(
            dx=nx,
            dy=ny,
            mouseData=0,
            dwFlags=MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
            time=0,
            dwExtraInfo=0,
        )
        events.append(ev)
    for flag in button_flags:
        ev = INPUT(type=INPUT_MOUSE)
        ev.mi = MOUSEINPUT(
            dx=0,
            dy=0,
            mouseData=int(mouse_data) & 0xFFFFFFFF,
            dwFlags=int(flag),
            time=0,
            dwExtraInfo=0,
        )
        events.append(ev)
    return tuple(events)


def send_input_mouse_virtual(
    x: Optional[int],
    y: Optional[int],
    *,
    button_flags: Tuple[int, ...] = (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
    mouse_data: int = 0,
    bounds: Optional[Tuple[int, int, int, int]] = None,
    send_input_fn: Optional[Callable[[int, Any, int], int]] = None,
    dry_run: bool = False,
) -> Dict[str, Any]:
    """
    Injects virtual-desktop-aware Win32 mouse events via `SendInput` with exact 64-bit `INPUT`
    ABI struct and strict return-count verification (`SENDINPUT_BLOCKED_BY_UIPI` if dropped).
    """
    vx, vy, vw, vh = bounds if bounds is not None else get_virtual_desktop_bounds_win32()
    if x is not None and y is not None and not is_point_in_virtual_bounds(x, y, vx, vy, vw, vh):
        return {
            "ok": False,
            "error_code": "INVALID_COORDS",
            "message": f"Coordinates ({x}, {y}) outside virtual desktop ({vx},{vy},{vw}x{vh}).",
        }
    events = build_virtual_mouse_inputs(x, y, vx, vy, vw, vh, button_flags=button_flags, mouse_data=mouse_data)
    if not events:
        return {"ok": False, "error_code": "EMPTY_INPUT_EVENTS", "message": "No mouse events to send."}
    if dry_run or (sys.platform != "win32" and send_input_fn is None):
        return {
            "ok": True,
            "dryRun": True,
            "expectedCount": len(events),
            "sentCount": len(events),
            "inputSize": ctypes.sizeof(INPUT),
            "virtualBounds": [vx, vy, vw, vh],
            "normalized": [events[0].mi.dx, events[0].mi.dy] if (x is not None and y is not None) else None,
        }

    arr = (INPUT * len(events))(*events)
    if send_input_fn is None:
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        user32.SendInput.argtypes = [ctypes.c_uint, ctypes.POINTER(INPUT), ctypes.c_int]
        user32.SendInput.restype = ctypes.c_uint
        sent = int(user32.SendInput(len(events), arr, ctypes.sizeof(INPUT)))
        last_err = int(_get_last_error_safe())
    else:
        sent = int(send_input_fn(len(events), arr, ctypes.sizeof(INPUT)))
        last_err = int(_get_last_error_safe())

    if sent < len(events):
        return {
            "ok": False,
            "error_code": "SENDINPUT_BLOCKED_BY_UIPI",
            "message": f"SendInput injected {sent}/{len(events)} event(s) (winerr={last_err}). Target may be elevated or protected.",
            "sentCount": sent,
            "expectedCount": len(events),
            "winError": last_err,
        }
    return {
        "ok": True,
        "sentCount": sent,
        "expectedCount": len(events),
        "inputSize": ctypes.sizeof(INPUT),
    }


# ==============================================================================
# Fail-Closed UIPI Elevation & Integrity-Level Check
# ==============================================================================

@dataclass(frozen=True)
class UipiCheckResult:
    allowed: bool
    hwnd: int = 0
    target_pid: int = 0
    target_elevated: bool = False
    target_integrity_rid: int = 0
    daemon_elevated: bool = False
    daemon_integrity_rid: int = 0
    error_code: str = ""
    message: str = ""


def evaluate_uipi_policy(
    *,
    hwnd: int,
    target_pid: int,
    target_elevated: bool,
    target_integrity_rid: int,
    daemon_elevated: bool,
    daemon_integrity_rid: int,
    access_denied: bool = False,
) -> UipiCheckResult:
    """Pure fail-closed UIPI policy evaluator (testable on all platforms)."""
    if access_denied:
        return UipiCheckResult(
            allowed=False,
            hwnd=hwnd,
            target_pid=target_pid,
            target_elevated=True,
            target_integrity_rid=SECURITY_MANDATORY_HIGH_RID,
            daemon_elevated=daemon_elevated,
            daemon_integrity_rid=daemon_integrity_rid,
            error_code="UIPI_ELEVATED_TARGET",
            message="Target process denied token inspection (ERROR_ACCESS_DENIED); failing closed to prevent silent UIPI click drop.",
        )
    if not daemon_elevated:
        if target_elevated:
            return UipiCheckResult(
                allowed=False,
                hwnd=hwnd,
                target_pid=target_pid,
                target_elevated=True,
                target_integrity_rid=target_integrity_rid,
                daemon_elevated=False,
                daemon_integrity_rid=daemon_integrity_rid,
                error_code="UIPI_ELEVATED_TARGET",
                message="Target window runs elevated (Administrator) while daemon is non-elevated. Run as Administrator or complete manually.",
            )
        if target_integrity_rid > 0 and daemon_integrity_rid > 0 and target_integrity_rid > daemon_integrity_rid:
            return UipiCheckResult(
                allowed=False,
                hwnd=hwnd,
                target_pid=target_pid,
                target_elevated=target_elevated,
                target_integrity_rid=target_integrity_rid,
                daemon_elevated=False,
                daemon_integrity_rid=daemon_integrity_rid,
                error_code="UIPI_ELEVATED_TARGET",
                message=f"Target integrity RID (0x{target_integrity_rid:x}) exceeds daemon RID (0x{daemon_integrity_rid:x}).",
            )
    return UipiCheckResult(
        allowed=True,
        hwnd=hwnd,
        target_pid=target_pid,
        target_elevated=target_elevated,
        target_integrity_rid=target_integrity_rid,
        daemon_elevated=daemon_elevated,
        daemon_integrity_rid=daemon_integrity_rid,
    )


def _read_process_elevation_and_rid(
    h_proc: Any,
    kernel32: Any,
    advapi32: Any,
) -> Tuple[bool, int, bool]:
    """Returns `(is_elevated, integrity_rid, access_denied)`. Always closes token handle."""
    h_token = ctypes.c_void_p()
    if not advapi32.OpenProcessToken(h_proc, TOKEN_QUERY, ctypes.byref(h_token)):
        err = int(_get_last_error_safe())
        return (False, 0, err == ERROR_ACCESS_DENIED)
    try:
        elev = ctypes.c_uint32(0)
        ret_len = ctypes.c_uint32(0)
        is_elev = False
        if advapi32.GetTokenInformation(
            h_token,
            TOKEN_ELEVATION,
            ctypes.byref(elev),
            ctypes.sizeof(elev),
            ctypes.byref(ret_len),
        ):
            is_elev = bool(elev.value)

        # TokenIntegrityLevel -> TOKEN_MANDATORY_LABEL { SID_AND_ATTRIBUTES { PSID Sid; DWORD Attributes; } }
        rid = 0
        needed = ctypes.c_uint32(0)
        advapi32.GetTokenInformation(h_token, TOKEN_INTEGRITY_LEVEL, None, 0, ctypes.byref(needed))
        if needed.value > 0:
            buf = ctypes.create_string_buffer(needed.value)
            if advapi32.GetTokenInformation(
                h_token,
                TOKEN_INTEGRITY_LEVEL,
                buf,
                needed.value,
                ctypes.byref(needed),
            ):
                sid_ptr = ctypes.c_void_p.from_buffer(buf).value
                if sid_ptr:
                    count_ptr = advapi32.GetSidSubAuthorityCount(ctypes.c_void_p(sid_ptr))
                    if count_ptr:
                        sub_count = ctypes.cast(count_ptr, ctypes.POINTER(ctypes.c_ubyte)).contents.value
                        if sub_count > 0:
                            rid_ptr = advapi32.GetSidSubAuthority(ctypes.c_void_p(sid_ptr), sub_count - 1)
                            if rid_ptr:
                                rid = int(ctypes.cast(rid_ptr, ctypes.POINTER(ctypes.c_uint32)).contents.value)
        return (is_elev, rid, False)
    finally:
        if h_token.value:
            kernel32.CloseHandle(h_token)


def inspect_target_uipi(hwnd: int) -> UipiCheckResult:
    """Inspects target HWND elevation & integrity RID vs current daemon process (fail-closed)."""
    if sys.platform != "win32" or not hwnd:
        return UipiCheckResult(allowed=True, hwnd=int(hwnd or 0))
    try:
        from ctypes import wintypes

        user32 = ctypes.WinDLL("user32", use_last_error=True)
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        advapi32 = ctypes.WinDLL("advapi32", use_last_error=True)

        user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
        user32.GetWindowThreadProcessId.restype = wintypes.DWORD
        kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel32.OpenProcess.restype = ctypes.c_void_p
        kernel32.GetCurrentProcess.restype = ctypes.c_void_p
        kernel32.CloseHandle.argtypes = [ctypes.c_void_p]
        kernel32.CloseHandle.restype = wintypes.BOOL
        advapi32.OpenProcessToken.argtypes = [ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(ctypes.c_void_p)]
        advapi32.OpenProcessToken.restype = wintypes.BOOL
        advapi32.GetTokenInformation.argtypes = [
            ctypes.c_void_p,
            ctypes.c_int,
            ctypes.c_void_p,
            wintypes.DWORD,
            ctypes.POINTER(wintypes.DWORD),
        ]
        advapi32.GetTokenInformation.restype = wintypes.BOOL
        advapi32.GetSidSubAuthorityCount.argtypes = [ctypes.c_void_p]
        advapi32.GetSidSubAuthorityCount.restype = ctypes.POINTER(ctypes.c_ubyte)
        advapi32.GetSidSubAuthority.argtypes = [ctypes.c_void_p, wintypes.DWORD]
        advapi32.GetSidSubAuthority.restype = ctypes.POINTER(wintypes.DWORD)

        daemon_elev, daemon_rid, _ = _read_process_elevation_and_rid(
            kernel32.GetCurrentProcess(), kernel32, advapi32
        )

        pid = wintypes.DWORD(0)
        user32.GetWindowThreadProcessId(wintypes.HWND(int(hwnd)), ctypes.byref(pid))
        if not pid.value:
            return UipiCheckResult(allowed=True, hwnd=int(hwnd), daemon_elevated=daemon_elev, daemon_integrity_rid=daemon_rid)

        h_proc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
        if not h_proc:
            err = int(_get_last_error_safe())
            return evaluate_uipi_policy(
                hwnd=int(hwnd),
                target_pid=int(pid.value),
                target_elevated=(err == ERROR_ACCESS_DENIED),
                target_integrity_rid=0,
                daemon_elevated=daemon_elev,
                daemon_integrity_rid=daemon_rid,
                access_denied=(err == ERROR_ACCESS_DENIED),
            )
        try:
            tgt_elev, tgt_rid, denied = _read_process_elevation_and_rid(h_proc, kernel32, advapi32)
            return evaluate_uipi_policy(
                hwnd=int(hwnd),
                target_pid=int(pid.value),
                target_elevated=tgt_elev,
                target_integrity_rid=tgt_rid,
                daemon_elevated=daemon_elev,
                daemon_integrity_rid=daemon_rid,
                access_denied=denied,
            )
        finally:
            kernel32.CloseHandle(h_proc)
    except Exception as exc:
        LOGGER.debug("UIPI inspection error (failing closed): %s", exc)
        return UipiCheckResult(
            allowed=False,
            hwnd=int(hwnd),
            error_code="UIPI_ELEVATED_TARGET",
            message=f"Could not verify target window privilege level ({type(exc).__name__}).",
        )


def is_window_hung(hwnd: int) -> bool:
    """Checks `IsHungAppWindow` before walking a window tree so hung apps never stall automation."""
    if sys.platform != "win32" or not hwnd:
        return False
    try:
        from ctypes import wintypes

        user32 = ctypes.WinDLL("user32", use_last_error=True)
        user32.IsHungAppWindow.argtypes = [wintypes.HWND]
        user32.IsHungAppWindow.restype = wintypes.BOOL
        return bool(user32.IsHungAppWindow(wintypes.HWND(int(hwnd))))
    except Exception:
        return False


# ==============================================================================
# Real Locked Desktop & UAC Secure Desktop Probe
# ==============================================================================

@dataclass(frozen=True)
class DesktopSecurityState:
    is_locked: bool = False
    is_secure_desktop: bool = False
    desktop_name: str = "Default"
    session_flag: int = WTS_SESSIONSTATE_UNLOCK
    error_code: str = ""

    @property
    def is_blocked(self) -> bool:
        return bool(self.is_locked or self.is_secure_desktop)

    @property
    def status(self) -> str:
        return "PAUSED_DESKTOP_LOCKED" if self.is_blocked else "READY"


@runtime_checkable
class DesktopSecurityProbeProtocol(Protocol):
    def probe(self) -> DesktopSecurityState:
        ...


class _WTSINFOEX_LEVEL1_W(ctypes.Structure):
    _fields_ = [
        ("SessionId", ctypes.c_ulong),
        ("SessionState", ctypes.c_int),
        ("SessionFlags", ctypes.c_long),
        ("WinStationName", ctypes.c_wchar * 33),
        ("UserName", ctypes.c_wchar * 21),
        ("DomainName", ctypes.c_wchar * 18),
        ("LogonTime", ctypes.c_longlong),
        ("ConnectTime", ctypes.c_longlong),
        ("DisconnectTime", ctypes.c_longlong),
        ("LastInputTime", ctypes.c_longlong),
        ("CurrentTime", ctypes.c_longlong),
        ("IncomingBytes", ctypes.c_ulong),
        ("OutgoingBytes", ctypes.c_ulong),
        ("IncomingFrames", ctypes.c_ulong),
        ("OutgoingFrames", ctypes.c_ulong),
        ("IncomingCompressedBytes", ctypes.c_ulong),
        ("OutgoingCompressedBytes", ctypes.c_ulong),
    ]


class _WTSINFOEX_LEVEL_W(ctypes.Union):
    _fields_ = [("WTSInfoExLevel1", _WTSINFOEX_LEVEL1_W)]


class _WTSINFOEXW(ctypes.Structure):
    _fields_ = [("Level", ctypes.c_ulong), ("Data", _WTSINFOEX_LEVEL_W)]


class DesktopSecurityStateProbe:
    """
    Real Windows locked-desktop and UAC secure-desktop probe.
    1. Calls `OpenInputDesktop(0, False, DESKTOP_READOBJECTS)` + `GetUserObjectInformationW(UOI_NAME)`
       (`NULL` with `ERROR_ACCESS_DENIED (5)` or name != `"Default"` => `is_secure_desktop=True`).
    2. Calls `WTSQuerySessionInformationW(..., WTSSessionInfoEx)` (`Level == 1`, `SessionFlags == 0`
       => locked, `1` => unlocked, `0xFFFFFFFF` => unknown cleanly handled).
    All handles & WTS memory buffers are released strictly in `finally`.
    """

    def __init__(
        self,
        *,
        desktop_check_fn: Optional[Callable[[], Tuple[bool, str]]] = None,
        wts_session_flag_fn: Optional[Callable[[], Optional[int]]] = None,
    ) -> None:
        self._desktop_check_fn = desktop_check_fn
        self._wts_session_flag_fn = wts_session_flag_fn

    def _default_desktop_check(self) -> Tuple[bool, str]:
        if sys.platform != "win32":
            return (False, "Default")
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        user32.OpenInputDesktop.argtypes = [ctypes.c_uint32, ctypes.c_int, ctypes.c_uint32]
        user32.OpenInputDesktop.restype = ctypes.c_void_p
        user32.GetUserObjectInformationW.argtypes = [
            ctypes.c_void_p,
            ctypes.c_int,
            ctypes.c_void_p,
            ctypes.c_uint32,
            ctypes.POINTER(ctypes.c_uint32),
        ]
        user32.GetUserObjectInformationW.restype = ctypes.c_int
        user32.CloseDesktop.argtypes = [ctypes.c_void_p]
        user32.CloseDesktop.restype = ctypes.c_int

        h_desk = user32.OpenInputDesktop(0, False, DESKTOP_READOBJECTS)
        if not h_desk:
            err = int(_get_last_error_safe())
            if err == ERROR_ACCESS_DENIED:
                return (True, "SecureDesktop")
            return (True, f"Unavailable({err})")
        try:
            buf = ctypes.create_unicode_buffer(128)
            needed = ctypes.c_uint32(0)
            ok = user32.GetUserObjectInformationW(h_desk, UOI_NAME, buf, ctypes.sizeof(buf), ctypes.byref(needed))
            if not ok:
                return (True, "Unknown")
            name = (buf.value or "").strip()
            is_secure = name.lower() != "default"
            return (is_secure, name)
        finally:
            user32.CloseDesktop(h_desk)

    def _default_wts_session_flag(self) -> Optional[int]:
        if sys.platform != "win32":
            return WTS_SESSIONSTATE_UNLOCK
        try:
            wtsapi32 = ctypes.WinDLL("wtsapi32", use_last_error=True)
            wtsapi32.WTSQuerySessionInformationW.argtypes = [
                ctypes.c_void_p,
                ctypes.c_uint32,
                ctypes.c_int,
                ctypes.POINTER(ctypes.c_void_p),
                ctypes.POINTER(ctypes.c_uint32),
            ]
            wtsapi32.WTSQuerySessionInformationW.restype = ctypes.c_int
            wtsapi32.WTSFreeMemory.argtypes = [ctypes.c_void_p]
            wtsapi32.WTSFreeMemory.restype = None

            buf_ptr = ctypes.c_void_p()
            bytes_ret = ctypes.c_uint32(0)
            ok = wtsapi32.WTSQuerySessionInformationW(
                ctypes.c_void_p(WTS_CURRENT_SERVER_HANDLE),
                ctypes.c_uint32(WTS_CURRENT_SESSION & 0xFFFFFFFF),
                WTS_SESSION_INFO_EX,
                ctypes.byref(buf_ptr),
                ctypes.byref(bytes_ret),
            )
            if not ok or not buf_ptr.value:
                return None
            try:
                if bytes_ret.value < ctypes.sizeof(_WTSINFOEXW):
                    return None
                info = ctypes.cast(buf_ptr, ctypes.POINTER(_WTSINFOEXW)).contents
                if info.Level != 1:
                    return None
                return int(info.Data.WTSInfoExLevel1.SessionFlags) & 0xFFFFFFFF
            finally:
                wtsapi32.WTSFreeMemory(buf_ptr)
        except Exception as exc:
            LOGGER.debug("WTSQuerySessionInformationW unavailable: %s", exc)
            return None

    def probe(self) -> DesktopSecurityState:
        desk_fn = self._desktop_check_fn or self._default_desktop_check
        wts_fn = self._wts_session_flag_fn or self._default_wts_session_flag
        try:
            is_secure, desk_name = desk_fn()
        except Exception:
            is_secure, desk_name = (True, "ProbeError")

        sess_flag: Optional[int]
        try:
            sess_flag = wts_fn()
        except Exception:
            sess_flag = None

        is_locked = False
        if sess_flag is not None:
            flag_u = int(sess_flag) & 0xFFFFFFFF
            if flag_u == WTS_SESSIONSTATE_LOCK:
                is_locked = True
            elif flag_u == WTS_SESSIONSTATE_UNKNOWN:
                is_locked = False
            else:
                sess_flag = flag_u
        else:
            sess_flag = WTS_SESSIONSTATE_UNKNOWN

        blocked = is_secure or is_locked
        return DesktopSecurityState(
            is_locked=is_locked,
            is_secure_desktop=is_secure,
            desktop_name=desk_name,
            session_flag=int(sess_flag) & 0xFFFFFFFF,
            error_code="DESKTOP_LOCKED_OR_UAC" if blocked else "",
        )


# ==============================================================================
# Safe Cross-Platform Process Liveness (NEVER os.kill(pid, 0) on Windows!)
# ==============================================================================

def is_process_alive_safe(
    pid: int,
    expected_create_time: Optional[float] = None,
    *,
    platform_name: Optional[str] = None,
) -> bool:
    """
    Windows-safe process liveness probe:
    - On Windows: uses `OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE)` +
      `GetExitCodeProcess` (`STILL_ACTIVE == 259`) + `GetProcessTimes` creation-time check
      (treating `ERROR_ACCESS_DENIED (5)` as alive and closing handle in `finally`).
      NEVER calls `os.kill(pid, 0)` on Windows (which sends CTRL_C_EVENT!).
    - On POSIX: uses `os.kill(pid, 0)`.
    """
    target_pid = int(pid or 0)
    if target_pid <= 0:
        return False
    plat = platform_name if platform_name is not None else sys.platform
    if plat == "win32":
        try:
            from ctypes import wintypes

            kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
            kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
            kernel32.OpenProcess.restype = ctypes.c_void_p
            kernel32.GetExitCodeProcess.argtypes = [ctypes.c_void_p, ctypes.POINTER(wintypes.DWORD)]
            kernel32.GetExitCodeProcess.restype = wintypes.BOOL
            kernel32.GetProcessTimes.argtypes = [
                ctypes.c_void_p,
                ctypes.POINTER(wintypes.FILETIME),
                ctypes.POINTER(wintypes.FILETIME),
                ctypes.POINTER(wintypes.FILETIME),
                ctypes.POINTER(wintypes.FILETIME),
            ]
            kernel32.GetProcessTimes.restype = wintypes.BOOL
            kernel32.CloseHandle.argtypes = [ctypes.c_void_p]
            kernel32.CloseHandle.restype = wintypes.BOOL

            h_proc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, False, target_pid)
            if not h_proc:
                err = int(_get_last_error_safe())
                # Access denied means process exists at a higher privilege / protected level
                return err == ERROR_ACCESS_DENIED
            try:
                exit_code = wintypes.DWORD(0)
                if not kernel32.GetExitCodeProcess(h_proc, ctypes.byref(exit_code)):
                    return False
                if int(exit_code.value) != STILL_ACTIVE:
                    return False
                if expected_create_time is not None and float(expected_create_time) > 0.0:
                    ct = wintypes.FILETIME()
                    et = wintypes.FILETIME()
                    kt = wintypes.FILETIME()
                    ut = wintypes.FILETIME()
                    if kernel32.GetProcessTimes(h_proc, ctypes.byref(ct), ctypes.byref(et), ctypes.byref(kt), ctypes.byref(ut)):
                        ft_100ns = (int(ct.dwHighDateTime) << 32) | int(ct.dwLowDateTime)
                        # Windows FILETIME epoch (1601-01-01) -> Unix epoch (1970-01-01)
                        unix_ct = (ft_100ns / 10_000_000.0) - 11644473600.0
                        if abs(unix_ct - float(expected_create_time)) > 2.0:
                            return False
                return True
            finally:
                kernel32.CloseHandle(h_proc)
        except Exception:
            return False

    try:
        os.kill(target_pid, 0)
        return True
    except PermissionError:
        return True
    except OSError:
        return False


# ==============================================================================
# Adaptive Condition Poller (Replaces blind time.sleep loops)
# ==============================================================================

def wait_until(
    predicate: Callable[[], Any],
    *,
    timeout_s: float = 5.0,
    poll_interval_s: float = 0.05,
    cancel_check: Optional[Callable[[], bool]] = None,
    clock_fn: Callable[[], float] = time.monotonic,
) -> Tuple[bool, Any]:
    """
    Adaptively polls `predicate()` until it returns a truthy value, timeout expires,
    or `cancel_check()` becomes True. Returns `(matched, last_value)`.
    """
    deadline = float(clock_fn()) + max(0.0, float(timeout_s))
    interval = max(0.005, float(poll_interval_s))
    wait_ev = threading.Event()
    last_val: Any = None
    while True:
        if cancel_check is not None and bool(cancel_check()):
            return (False, last_val)
        last_val = predicate()
        if last_val:
            return (True, last_val)
        now = float(clock_fn())
        if now >= deadline:
            return (False, last_val)
        wait_ev.wait(min(interval, max(0.0, deadline - now)))
