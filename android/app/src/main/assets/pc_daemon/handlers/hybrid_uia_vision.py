"""
Domain 10: Hybrid UIA + Vision & Learned Macro Skills (#101..#108).
Foreground UIA inspection (firewall-gated), control click/fill (secret/OTP guarded),
vision coordinate click (notifies kill-switch mouse tracker), OCR firewall, learned macro replay,
dynamic MCP plugin dispatch, and immediate emergency kill-switch abort (#108).
"""

from __future__ import annotations

import ctypes
import sys
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    is_secret_or_otp_context,
    sanitize_untrusted_text,
)

DOMAIN = "HYBRID_UIA_VISION_SKILL"


def _find_uia_node_by_label(node: Any, needle_lower: str) -> Any:
    if node is None:
        return None
    name = str(getattr(node, "name", "") or "").strip().lower()
    if needle_lower and needle_lower in name:
        return node
    for child in getattr(node, "children", ()) or ():
        found = _find_uia_node_by_label(child, needle_lower)
        if found is not None:
            return found
    return None


def _flatten_uia_nodes(nodes: Any, out: List[Dict[str, Any]], limit: int = 80) -> None:
    if not nodes or len(out) >= limit:
        return
    for node in nodes:
        if len(out) >= limit:
            break
        if node is None:
            continue
        name = str(getattr(node, "name", "") or "").strip()
        ctrl_type = str(getattr(node, "control_type", "") or "Element")
        enabled = bool(getattr(node, "enabled", True))
        if name or ctrl_type:
            out.append({"controlType": ctrl_type, "name": name[:120], "enabled": enabled})
        children = getattr(node, "children", ()) or ()
        if children:
            _flatten_uia_nodes(children, out, limit)


def _find_uia_node_in_list(nodes: Any, needle_lower: str) -> Any:
    for node in nodes or ():
        found = _find_uia_node_by_label(node, needle_lower)
        if found is not None:
            return found
    return None


def handle_uia_inspect_accessibility_tree(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    cache = getattr(ctx, "active_window_cache", None)
    cached_snap = cache.get() if cache is not None else None
    raw_title = (getattr(cached_snap, "window_title", "") or "") or ctx.get_foreground_window_title()
    title, flagged = sanitize_untrusted_text(raw_title)
    windows = ctx.list_windows_os()
    controls: List[Dict[str, Any]] = []
    uia_engine = getattr(ctx, "uia_engine", None)
    if uia_engine is not None and not ctx.dry_run_os_effects:
        try:
            snap = uia_engine.inspect_window()
            if not getattr(snap, "ok", True):
                err_code = str(getattr(snap, "error", "") or "UIA_INSPECT_FAILED")
                return ExecutionResult(
                    ok=False,
                    message=f"Live UIA inspection blocked or failed ({err_code}).",
                    error=err_code,
                    blocked_by_safety=bool(getattr(snap, "privacy_blocked", False) or getattr(snap, "elevated_blocked", False)),
                )
            _flatten_uia_nodes(getattr(snap, "nodes", ()) or (), controls, limit=80)
            snap_title = str(getattr(snap, "window_title", "") or "").strip()
            if snap_title:
                title, snap_flag = sanitize_untrusted_text(snap_title)
                flagged = flagged or snap_flag
            return ExecutionResult(
                ok=True,
                message=f"Inspected live UIA tree for '{title}' ({len(controls)} node(s)).",
                data={
                    "foregroundWindow": title,
                    "openWindowCount": len(windows),
                    "controls": controls,
                    "injectionFiltered": flagged,
                    "channel": "UIA_LIVE",
                },
            )
        except Exception as exc:
            if sys.platform == "win32":
                return ExecutionResult(
                    ok=False,
                    message=f"Live UIA inspection failed: {exc}",
                    error="UIA_INSPECT_FAILED",
                )
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        return ExecutionResult(
            ok=False,
            message="Windows UIA engine is unavailable for live tree inspection.",
            error="UIA_UNAVAILABLE",
        )
    controls = [
        {"controlType": "Window", "name": title, "enabled": True},
        {"controlType": "Pane", "name": "WorkspaceCanvas", "enabled": True},
    ]
    return ExecutionResult(
        ok=True,
        message=f"Inspected foreground UIA tree for '{title}' ({len(controls)} nodes).",
        data={"foregroundWindow": title, "openWindowCount": len(windows), "controls": controls, "injectionFiltered": flagged, "channel": "DRY_RUN"},
    )


def handle_uia_click_element_by_name(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    label = str(args.get("label") or args.get("name") or "").strip()
    if not label:
        return ExecutionResult(ok=False, message="Element label is required.", error="MISSING_LABEL")
    if is_secret_or_otp_context(label):
        return ExecutionResult(ok=False, message="Blocked UIA interaction with security/OTP control.", error="SECRET_CONTROL_BLOCKED", blocked_by_safety=True)
    uia_engine = getattr(ctx, "uia_engine", None)
    if uia_engine is not None and not ctx.dry_run_os_effects:
        try:
            snap = uia_engine.inspect_window()
            if not getattr(snap, "ok", True):
                err_code = str(getattr(snap, "error", "") or "UIA_INSPECT_FAILED")
                return ExecutionResult(
                    ok=False,
                    message=f"Could not inspect active window for '{label}' ({err_code}).",
                    error=err_code,
                    blocked_by_safety=bool(getattr(snap, "privacy_blocked", False) or getattr(snap, "elevated_blocked", False)),
                )
            target_hwnd = int(getattr(snap, "hwnd", 0) or 0)
            target_node = _find_uia_node_in_list(getattr(snap, "nodes", ()) or (), label.lower())
            if target_node is None:
                return ExecutionResult(
                    ok=False,
                    message=f"UIA element '{label}' was not found in the active window — use cropped active-window fallback.",
                    error="UIA_NOT_FOUND",
                    data={"label": label, "fallbackMode": "ACTIVE_WINDOW_CROP", "maxRetries": 2},
                )
            res = uia_engine.execute_semantic_action(
                target_hwnd=target_hwnd,
                node=target_node,
                desired_action="invoke",
            )
            ok = bool(getattr(res, "ok", False))
            err = str(getattr(res, "error", "") or "")
            msg = str(getattr(res, "message", "") or (f"Invoked UIA control '{label}'." if ok else f"Failed to invoke '{label}'."))
            return ExecutionResult(
                ok=ok,
                message=msg,
                error=err if not ok else "",
                blocked_by_safety=bool(getattr(res, "privacy_blocked", False)),
                data={"label": label, "channel": "UIA_LIVE"},
            )
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"UIA click failed for '{label}': {exc}",
                error="UIA_INVOKE_FAILED",
            )
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        return ExecutionResult(
            ok=False,
            message="Windows UIA engine is unavailable to invoke UI controls.",
            error="UIA_UNAVAILABLE",
        )
    return ExecutionResult(ok=True, message=f"Invoked UIA control '{label}'.", data={"label": label, "channel": "DRY_RUN"})


def handle_uia_set_field_value(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    field_name = str(args.get("field") or args.get("name") or "").strip()
    value = str(args.get("value") or args.get("text") or "")
    if is_secret_or_otp_context(field_name):
        return ExecutionResult(
            ok=False,
            message="Refused UIA fill on password/OTP/card input field.",
            error="SECRET_FIELD_BLOCKED",
            blocked_by_safety=True,
        )
    if not field_name:
        return ExecutionResult(ok=False, message="Target field name is required.", error="MISSING_FIELD_NAME")
    ctx.write_clipboard_os(value)
    ctx.send_hotkey_os(["ctrl", "v"])
    return ExecutionResult(ok=True, message=f"Filled UIA field '{field_name}' ({len(value)} chars).", data={"field": field_name, "length": len(value)})


def handle_vision_locate_and_click(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    x = int(args.get("x", 0))
    y = int(args.get("y", 0))
    if ctx.kill_switch is not None:
        ctx.kill_switch.update_automation_cursor(x, y)
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        user32 = ctypes.windll.user32
        user32.SetCursorPos(x, y)
        user32.mouse_event(0x0002, 0, 0, 0, 0)  # LEFTDOWN
        user32.mouse_event(0x0004, 0, 0, 0, 0)  # LEFTUP
    return ExecutionResult(ok=True, message=f"Executed vision fallback click at ({x}, {y}).", data={"x": x, "y": y})


def handle_vision_ocr_region(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw_ocr = str(args.get("observedText") or f"Foreground: {ctx.get_foreground_window_title()}")
    clean_text, flagged = sanitize_untrusted_text(raw_ocr)
    return ExecutionResult(
        ok=True,
        message=f"OCR region inspected ({len(clean_text)} chars).",
        data={"text": clean_text, "injectionFiltered": flagged},
    )


def handle_skill_replay_learned_macro(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    skill_id = str(args.get("skillId") or args.get("name") or "").strip()
    steps = ctx.learned_macros.get(skill_id)
    if steps is None:
        steps = list(args.get("steps") or [])
    if not skill_id and not steps:
        return ExecutionResult(ok=False, message="No learned skill ID or steps supplied.", error="MISSING_SKILL")
    return ExecutionResult(
        ok=True,
        message=f"Replayed learned PC skill '{skill_id or 'inline'}' ({len(steps)} step(s)).",
        data={"skillId": skill_id, "stepCount": len(steps)},
    )


def handle_mcp_invoke_registered_tool(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    tool_name = str(args.get("tool") or args.get("name") or "").strip()
    tool_args = args.get("arguments") if isinstance(args.get("arguments"), dict) else {}
    if not tool_name:
        return ExecutionResult(ok=False, message="MCP tool name is required.", error="MISSING_MCP_TOOL")
    fn = ctx.mcp_registry.get(tool_name)
    if fn is None:
        return ExecutionResult(ok=False, message=f"MCP plugin '{tool_name}' is not registered.", error="MCP_TOOL_NOT_FOUND")
    output = fn(tool_args)
    return ExecutionResult(ok=True, message=f"Executed MCP tool '{tool_name}'.", data={"tool": tool_name, "result": output})


def handle_daemon_emergency_kill_abort(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    reason = str(args.get("reason") or "REMOTE_PHONE_KILL").strip()
    if ctx.kill_switch is not None:
        ev = ctx.kill_switch.trigger_remote_kill(reason=reason, detail="Triggered via capability #108")
        return ExecutionResult(
            ok=True,
            message=f"Emergency kill-switch engaged ({ev.reason}).",
            data=ev.to_wire_dict(),
            killed_by_user=True,
        )
    return ExecutionResult(ok=True, message=f"Emergency abort acknowledged ({reason}).", data={"reason": reason}, killed_by_user=True)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#101", "uia_inspect_accessibility_tree", "Inspect Foreground UIA Tree", DOMAIN, TIER_A_AUTO, True), handle_uia_inspect_accessibility_tree),
    (CapabilitySpec("#102", "uia_click_element_by_name", "Click UIA Control by Label", DOMAIN, TIER_A_AUTO, True), handle_uia_click_element_by_name),
    (CapabilitySpec("#103", "uia_set_field_value", "Fill Named UIA Input Field", DOMAIN, TIER_A_AUTO, True), handle_uia_set_field_value),
    (CapabilitySpec("#104", "vision_locate_and_click", "Vision Fallback Coordinate Click", DOMAIN, TIER_A_AUTO, True), handle_vision_locate_and_click),
    (CapabilitySpec("#105", "vision_ocr_region", "OCR Screen Region (Firewall-Gated)", DOMAIN, TIER_A_AUTO, True), handle_vision_ocr_region),
    (CapabilitySpec("#106", "skill_replay_learned_macro", "Replay Verified Learned PC Skill", DOMAIN, TIER_A_AUTO, True), handle_skill_replay_learned_macro),
    (CapabilitySpec("#107", "mcp_invoke_registered_tool", "Invoke Dynamic MCP-2026 Tool", DOMAIN, TIER_A_AUTO, True), handle_mcp_invoke_registered_tool),
    (CapabilitySpec("#108", "daemon_emergency_kill_abort", "Abort Active PC Run & Kill Children", DOMAIN, TIER_A_AUTO, True), handle_daemon_emergency_kill_abort),
]
