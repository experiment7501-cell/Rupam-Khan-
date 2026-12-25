"""
Domain 1: Window & Desktop Management (#001..#012).
Real Win32/OS window management handlers with zero stubs and zero shell=True calls.
"""

from __future__ import annotations

import ctypes
import sys
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    sanitize_untrusted_text,
)

DOMAIN = "WINDOW_DESKTOP"


def _find_window_hwnd(ctx: ExecutionContext, title_query: str) -> Tuple[int, str]:
    needle = title_query.strip().lower()
    windows = ctx.list_windows_os()
    if not needle:
        first = windows[0] if windows else {"hwnd": 0, "title": ctx.active_window_title}
        return int(first["hwnd"]), str(first["title"])
    for win in windows:
        title = str(win.get("title", ""))
        if needle in title.lower():
            return int(win["hwnd"]), title
    return 0, ""


def _win32_show_window(ctx: ExecutionContext, hwnd: int, cmd: int) -> Tuple[bool, str]:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        if not hwnd:
            return (False, "WINDOW_NOT_FOUND")
        try:
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            res = user32.ShowWindow(int(hwnd), int(cmd))
            err = int(ctypes.get_last_error())
            if res == 0 and err != 0:
                return (False, f"SHOW_WINDOW_FAILED:{err}")
            return (True, "")
        except Exception as exc:
            return (False, f"SHOW_WINDOW_ERROR:{type(exc).__name__}")
    return (True, "")


def handle_window_list_open(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw_windows = ctx.list_windows_os()
    cleaned_windows: List[Dict[str, Any]] = []
    injection_flagged = False
    for w in raw_windows:
        clean_title, flagged = sanitize_untrusted_text(str(w.get("title", "")))
        injection_flagged = injection_flagged or flagged
        cleaned_windows.append({"hwnd": int(w.get("hwnd", 0)), "title": clean_title})
    return ExecutionResult(
        ok=True,
        message=f"Found {len(cleaned_windows)} open desktop window(s).",
        data={"windows": cleaned_windows, "injectionFiltered": injection_flagged},
    )


def handle_window_focus_by_title(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("title") or args.get("window") or args.get("goal") or "").strip()
    hwnd, matched_title = _find_window_hwnd(ctx, query)
    if not matched_title:
        return ExecutionResult(ok=False, message=f"No open window matching '{query}'.", error="WINDOW_NOT_FOUND")
    if sys.platform == "win32" and not ctx.dry_run_os_effects and hwnd:
        try:
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            user32.ShowWindow(int(hwnd), 9)  # SW_RESTORE
            focused = bool(user32.SetForegroundWindow(int(hwnd)))
            if not focused:
                return ExecutionResult(
                    ok=False,
                    message=f"Windows refused focus for '{matched_title}'.",
                    error="SET_FOREGROUND_FAILED",
                    data={"hwnd": hwnd, "title": matched_title},
                )
        except Exception as exc:
            return ExecutionResult(ok=False, message="Failed to focus window.", error=str(exc))
    ctx.active_window_title = matched_title
    return ExecutionResult(ok=True, message=f"Focused window '{matched_title}'.", data={"hwnd": hwnd, "title": matched_title})


def handle_window_minimize(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("title") or "").strip()
    hwnd, title = _find_window_hwnd(ctx, query)
    if query and not title:
        return ExecutionResult(ok=False, message=f"No open window matching '{query}'.", error="WINDOW_NOT_FOUND")
    ok, err = _win32_show_window(ctx, hwnd, 6)  # SW_MINIMIZE
    if not ok:
        return ExecutionResult(ok=False, message=f"Failed to minimize window '{title or query}'.", error=err, data={"hwnd": hwnd})
    return ExecutionResult(ok=True, message=f"Minimized window '{title or ctx.active_window_title}'.", data={"hwnd": hwnd, "state": "minimized"})


def handle_window_maximize(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("title") or "").strip()
    hwnd, title = _find_window_hwnd(ctx, query)
    if query and not title:
        return ExecutionResult(ok=False, message=f"No open window matching '{query}'.", error="WINDOW_NOT_FOUND")
    ok, err = _win32_show_window(ctx, hwnd, 3)  # SW_MAXIMIZE
    if not ok:
        return ExecutionResult(ok=False, message=f"Failed to maximize window '{title or query}'.", error=err, data={"hwnd": hwnd})
    return ExecutionResult(ok=True, message=f"Maximized window '{title or ctx.active_window_title}'.", data={"hwnd": hwnd, "state": "maximized"})


def handle_window_restore(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("title") or "").strip()
    hwnd, title = _find_window_hwnd(ctx, query)
    if query and not title:
        return ExecutionResult(ok=False, message=f"No open window matching '{query}'.", error="WINDOW_NOT_FOUND")
    ok, err = _win32_show_window(ctx, hwnd, 9)  # SW_RESTORE
    if not ok:
        return ExecutionResult(ok=False, message=f"Failed to restore window '{title or query}'.", error=err, data={"hwnd": hwnd})
    return ExecutionResult(ok=True, message=f"Restored window '{title or ctx.active_window_title}'.", data={"hwnd": hwnd, "state": "restored"})


def handle_window_snap_left(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["win", "left"])
    return ExecutionResult(ok=True, message="Snapped active window to left half.", data={"snap": "left", **info})


def handle_window_snap_right(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["win", "right"])
    return ExecutionResult(ok=True, message="Snapped active window to right half.", data={"snap": "right", **info})


def handle_window_move_monitor(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    direction = str(args.get("direction") or "right").strip().lower()
    arrow = "left" if direction == "left" else "right"
    info = ctx.send_hotkey_os(["win", "shift", arrow])
    return ExecutionResult(ok=True, message=f"Moved active window to {arrow} monitor.", data={"direction": arrow, **info})


def handle_window_close_graceful(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("title") or "").strip()
    hwnd, title = _find_window_hwnd(ctx, query)
    if query and not title:
        return ExecutionResult(ok=False, message=f"No open window matching '{query}'.", error="WINDOW_NOT_FOUND")
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        if not hwnd:
            return ExecutionResult(ok=False, message="No valid target window handle to close.", error="WINDOW_NOT_FOUND")
        try:
            wm_close = 0x0010
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            posted = bool(user32.PostMessageW(int(hwnd), wm_close, 0, 0))
            if not posted:
                err = int(ctypes.get_last_error())
                return ExecutionResult(
                    ok=False,
                    message=f"PostMessageW(WM_CLOSE) failed for '{title or hwnd}' (winerr={err}).",
                    error="WM_CLOSE_FAILED",
                    data={"hwnd": hwnd, "closed": False, "winError": err},
                )
        except Exception as exc:
            return ExecutionResult(ok=False, message="Failed to post WM_CLOSE.", error=str(exc))
    else:
        ctx.send_hotkey_os(["alt", "f4"])
    return ExecutionResult(ok=True, message=f"Sent graceful close request to '{title or ctx.active_window_title}'.", data={"hwnd": hwnd, "closed": True})


def handle_desktop_show_all(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["win", "d"])
    return ExecutionResult(ok=True, message="Toggled Show Desktop.", data=info)


def handle_desktop_switch_virtual(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    direction = str(args.get("direction") or "right").strip().lower()
    arrow = "left" if direction in ("left", "prev", "previous") else "right"
    info = ctx.send_hotkey_os(["ctrl", "win", arrow])
    delta = -1 if arrow == "left" else 1
    ctx.virtual_desktop_index = max(1, min(ctx.virtual_desktop_count, ctx.virtual_desktop_index + delta))
    return ExecutionResult(
        ok=True,
        message=f"Switched virtual desktop ({arrow}) -> desktop #{ctx.virtual_desktop_index}.",
        data={"desktopIndex": ctx.virtual_desktop_index, **info},
    )


def handle_desktop_create_virtual(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "win", "d"])
    ctx.virtual_desktop_count += 1
    ctx.virtual_desktop_index = ctx.virtual_desktop_count
    return ExecutionResult(
        ok=True,
        message=f"Created virtual desktop #{ctx.virtual_desktop_count}.",
        data={"desktopCount": ctx.virtual_desktop_count, **info},
    )


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#001", "window_list_open", "List Open Windows", DOMAIN, TIER_A_AUTO, True), handle_window_list_open),
    (CapabilitySpec("#002", "window_focus_by_title", "Focus Window by Title", DOMAIN, TIER_A_AUTO, True), handle_window_focus_by_title),
    (CapabilitySpec("#003", "window_minimize", "Minimize Window", DOMAIN, TIER_A_AUTO, True), handle_window_minimize),
    (CapabilitySpec("#004", "window_maximize", "Maximize Window", DOMAIN, TIER_A_AUTO, True), handle_window_maximize),
    (CapabilitySpec("#005", "window_restore", "Restore Window", DOMAIN, TIER_A_AUTO, True), handle_window_restore),
    (CapabilitySpec("#006", "window_snap_left", "Snap Window Left Half", DOMAIN, TIER_A_AUTO, True), handle_window_snap_left),
    (CapabilitySpec("#007", "window_snap_right", "Snap Window Right Half", DOMAIN, TIER_A_AUTO, True), handle_window_snap_right),
    (CapabilitySpec("#008", "window_move_monitor", "Move Window to Monitor", DOMAIN, TIER_A_AUTO, True), handle_window_move_monitor),
    (CapabilitySpec("#009", "window_close_graceful", "Close Window Gracefully", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_window_close_graceful),
    (CapabilitySpec("#010", "desktop_show_all", "Show Desktop", DOMAIN, TIER_A_AUTO, True), handle_desktop_show_all),
    (CapabilitySpec("#011", "desktop_switch_virtual", "Switch Virtual Desktop", DOMAIN, TIER_A_AUTO, True), handle_desktop_switch_virtual),
    (CapabilitySpec("#012", "desktop_create_virtual", "Create Virtual Desktop", DOMAIN, TIER_A_AUTO, True), handle_desktop_create_virtual),
]
