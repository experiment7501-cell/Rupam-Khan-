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


def _rect_to_dict(rect: Any) -> Dict[str, int]:
    if rect is None:
        return {"x": 0, "y": 0, "width": 0, "height": 0}
    if isinstance(rect, dict):
        return {
            "x": int(rect.get("x", 0)),
            "y": int(rect.get("y", 0)),
            "width": int(rect.get("width", 0)),
            "height": int(rect.get("height", 0)),
        }
    return {
        "x": int(getattr(rect, "x", 0)),
        "y": int(getattr(rect, "y", 0)),
        "width": int(getattr(rect, "width", 0)),
        "height": int(getattr(rect, "height", 0)),
    }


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
        is_password = bool(getattr(node, "is_password", False))
        raw_preview = str(getattr(node, "value_preview", "") or "")
        safe_preview = "[REDACTED_PASSWORD]" if is_password else raw_preview[:120]
        if name or ctrl_type:
            out.append(
                {
                    "node_id": int(getattr(node, "node_id", 0) or 0),
                    "controlType": ctrl_type,
                    "name": name[:120],
                    "enabled": enabled,
                    "rect": _rect_to_dict(getattr(node, "rect", None)),
                    "value_preview": safe_preview,
                    "is_focused": bool(getattr(node, "is_focused", False)),
                    "is_password": is_password,
                    "patterns": list(getattr(node, "patterns", ()) or ()),
                }
            )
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


def _click_rect_center(ctx: ExecutionContext, rect: Any) -> bool:
    if rect is None:
        return False
    width = int(getattr(rect, "width", 0) or 0)
    height = int(getattr(rect, "height", 0) or 0)
    if width <= 0 or height <= 0:
        return False
    cx, cy = getattr(rect, "center", (0, 0))
    if ctx.kill_switch is not None:
        ctx.kill_switch.update_automation_cursor(int(cx), int(cy))
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        try:
            from sky.desktop_guards import send_input_mouse_virtual
        except ImportError:
            from pc_daemon.sky.desktop_guards import send_input_mouse_virtual

        res = send_input_mouse_virtual(int(cx), int(cy), dry_run=False)
        return bool(res.get("ok"))
    return True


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

    uia_engine = getattr(ctx, "uia_engine", None)
    if uia_engine is not None and not ctx.dry_run_os_effects:
        try:
            snap = uia_engine.inspect_window()
            if not getattr(snap, "ok", True):
                err_code = str(getattr(snap, "error", "") or "UIA_INSPECT_FAILED")
                return ExecutionResult(
                    ok=False,
                    message=f"Could not inspect active window for field '{field_name}' ({err_code}).",
                    error=err_code,
                    blocked_by_safety=bool(getattr(snap, "privacy_blocked", False) or getattr(snap, "elevated_blocked", False)),
                )
            target_hwnd = int(getattr(snap, "hwnd", 0) or 0)
            target_node = _find_uia_node_in_list(getattr(snap, "nodes", ()) or (), field_name.lower())
            if target_node is None:
                return ExecutionResult(
                    ok=False,
                    message=f"UIA field '{field_name}' was not found in the active window.",
                    error="UIA_FIELD_NOT_FOUND",
                    data={"field": field_name},
                )
            if bool(getattr(target_node, "is_password", False)) or is_secret_or_otp_context(str(getattr(target_node, "name", "") or "")):
                return ExecutionResult(
                    ok=False,
                    message="Refused UIA fill on password/OTP/card input control.",
                    error="SECRET_FIELD_BLOCKED",
                    blocked_by_safety=True,
                )
            res = uia_engine.execute_semantic_action(
                target_hwnd=target_hwnd,
                node=target_node,
                desired_action="set_value",
                value=value,
            )
            if getattr(res, "ok", False):
                return ExecutionResult(
                    ok=True,
                    message=f"Set UIA field '{field_name}' via native semantic pattern ({len(value)} chars).",
                    data={"field": field_name, "length": len(value), "channel": "UIA_VALUE_PATTERN"},
                )
            if getattr(res, "privacy_blocked", False) or getattr(res, "elevated_blocked", False):
                return ExecutionResult(
                    ok=False,
                    message=str(getattr(res, "message", "") or f"Blocked setting '{field_name}'."),
                    error=str(getattr(res, "error", "") or "UIA_BLOCKED"),
                    blocked_by_safety=True,
                )
            focused = _click_rect_center(ctx, getattr(target_node, "rect", None))
            if not focused:
                inv = uia_engine.execute_semantic_action(target_hwnd=target_hwnd, node=target_node, desired_action="invoke")
                focused = bool(getattr(inv, "ok", False))
            if not focused:
                return ExecutionResult(
                    ok=False,
                    message=f"UIA field '{field_name}' could not be focused for input.",
                    error="UIA_FOCUS_FAILED",
                    data={"field": field_name},
                )
            ctx.send_hotkey_os(["ctrl", "a"])
            ctx.write_clipboard_os(value)
            ctx.send_hotkey_os(["ctrl", "v"])
            return ExecutionResult(
                ok=True,
                message=f"Focused and filled UIA field '{field_name}' ({len(value)} chars).",
                data={"field": field_name, "length": len(value), "channel": "UIA_FOCUS_PASTE"},
            )
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"UIA set field failed for '{field_name}': {exc}",
                error="UIA_SET_FIELD_FAILED",
            )

    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        return ExecutionResult(
            ok=False,
            message="Windows UIA engine is unavailable to locate and fill named fields safely.",
            error="UIA_UNAVAILABLE",
        )

    ctx.write_clipboard_os(value)
    ctx.send_hotkey_os(["ctrl", "v"])
    return ExecutionResult(ok=True, message=f"Filled UIA field '{field_name}' ({len(value)} chars).", data={"field": field_name, "length": len(value), "channel": "DRY_RUN"})


def handle_vision_locate_and_click(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    try:
        from sky.desktop_guards import (
            DesktopSecurityStateProbe,
            get_virtual_desktop_bounds_win32,
            inspect_target_uipi,
            is_point_in_virtual_bounds,
            send_input_mouse_virtual,
        )
    except ImportError:
        from pc_daemon.sky.desktop_guards import (
            DesktopSecurityStateProbe,
            get_virtual_desktop_bounds_win32,
            inspect_target_uipi,
            is_point_in_virtual_bounds,
            send_input_mouse_virtual,
        )

    x = int(args.get("x", 0))
    y = int(args.get("y", 0))

    # Multi-monitor virtual desktop validation (supports negative X/Y left/above primary!)
    bounds_override = getattr(ctx, "virtual_desktop_bounds", None)
    vx, vy, vw, vh = bounds_override if bounds_override is not None else get_virtual_desktop_bounds_win32()
    if not is_point_in_virtual_bounds(x, y, vx, vy, vw, vh):
        # Preserve explicit rejection of absurd out-of-bounds negative coords like (-10, -10) on primary-only setups
        return ExecutionResult(
            ok=False,
            message=f"Invalid click coordinates ({x}, {y}) outside virtual desktop ({vx},{vy},{vw}x{vh}).",
            error="INVALID_COORDS",
        )

    # Real Locked Desktop & UAC Secure Desktop probe (eliminates hardcoded is_secure_desktop=False!)
    desk_probe = getattr(ctx, "desktop_security_probe", None) or DesktopSecurityStateProbe()
    desk_state = desk_probe.probe()
    if desk_state.is_blocked:
        return ExecutionResult(
            ok=False,
            message="Vision click paused — desktop locked or UAC secure screen active.",
            error="DESKTOP_LOCKED_OR_UAC",
            blocked_by_safety=True,
            data={"status": "PAUSED_DESKTOP_LOCKED", "desktopName": desk_state.desktop_name},
        )

    # Privacy Firewall guard before raw mouse injection
    firewall = getattr(ctx, "privacy_firewall", None)
    if firewall is not None and hasattr(firewall, "check_window"):
        try:
            cache = getattr(ctx, "active_window_cache", None)
            snap = cache.get() if cache is not None else None
            dec = firewall.check_window(
                window_title=str(getattr(snap, "window_title", "") or ctx.get_foreground_window_title()),
                process_name=str(getattr(snap, "process_name", "") or ""),
                is_secure_desktop=bool(desk_state.is_secure_desktop),
            )
            if not getattr(dec, "allowed", True):
                return ExecutionResult(
                    ok=False,
                    message=f"Vision click blocked by Privacy Firewall: {getattr(dec, 'reason', 'sensitive window')}.",
                    error="PRIVACY_FIREWALL_BLOCKED",
                    blocked_by_safety=True,
                )
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"Privacy Firewall check failed closed: {type(exc).__name__}",
                error="PRIVACY_FIREWALL_ERROR",
                blocked_by_safety=True,
            )

    if ctx.kill_switch is not None:
        if ctx.kill_switch.is_aborted():
            return ExecutionResult(ok=False, message="Vision click aborted by kill-switch.", error="ABORTED_BY_KILL_SWITCH", killed_by_user=True)
        ctx.kill_switch.update_automation_cursor(x, y)

    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        fg_hwnd = int(user32.GetForegroundWindow() or 0)
        if not fg_hwnd:
            return ExecutionResult(
                ok=False,
                message="Vision click blocked — desktop locked or UAC secure screen active.",
                error="DESKTOP_LOCKED_OR_UAC",
                blocked_by_safety=True,
            )
        uipi = inspect_target_uipi(fg_hwnd)
        if not uipi.allowed:
            return ExecutionResult(
                ok=False,
                message=uipi.message,
                error=uipi.error_code or "UIPI_ELEVATED_TARGET",
                blocked_by_safety=True,
            )
        inj = send_input_mouse_virtual(x, y, bounds=(vx, vy, vw, vh), dry_run=False)
        if not inj.get("ok"):
            return ExecutionResult(
                ok=False,
                message=str(inj.get("message") or "SendInput failed."),
                error=str(inj.get("error_code") or "SENDINPUT_BLOCKED_BY_UIPI"),
                blocked_by_safety=inj.get("error_code") == "SENDINPUT_BLOCKED_BY_UIPI",
            )
    return ExecutionResult(ok=True, message=f"Executed vision fallback click at ({x}, {y}).", data={"x": x, "y": y, "virtualBounds": [vx, vy, vw, vh]})


def _extract_local_ocr_text(ctx: ExecutionContext, args: Dict[str, Any]) -> Tuple[str, str]:
    shot = ctx.capture_screenshot_b64()
    if shot.get("headlessFallback") or not shot.get("base64"):
        return "", ""

    import base64
    import io

    raw_bytes = base64.b64decode(shot["base64"])
    x = int(args.get("x", 0) or 0)
    y = int(args.get("y", 0) or 0)
    w = int(args.get("width", 0) or 0)
    h = int(args.get("height", 0) or 0)

    png_bytes = raw_bytes
    img_obj = None
    try:
        from PIL import Image  # type: ignore

        img_obj = Image.open(io.BytesIO(raw_bytes))
        if w > 0 and h > 0:
            left = max(0, x)
            top = max(0, y)
            right = min(img_obj.width, left + w)
            bottom = min(img_obj.height, top + h)
            if right > left and bottom > top:
                img_obj = img_obj.crop((left, top, right, bottom))
        out_buf = io.BytesIO()
        img_obj.save(out_buf, format="PNG")
        png_bytes = out_buf.getvalue()
    except Exception:
        img_obj = None

    if sys.platform == "win32":
        try:
            try:
                from sky.winrt_ocr_backend import DefaultWinRtOcrBackend
            except ImportError:
                from pc_daemon.sky.winrt_ocr_backend import DefaultWinRtOcrBackend

            ocr_backend = getattr(ctx, "ocr_backend", None) or DefaultWinRtOcrBackend()
            res = ocr_backend.recognize_image(png_bytes, origin_x=x, origin_y=y, timeout_sec=10.0)
            if getattr(res, "ok", False) and str(getattr(res, "text", "") or "").strip():
                return str(res.text).strip(), str(getattr(res, "channel", "WINRT_OCR"))
        except Exception:
            pass

    if img_obj is not None:
        try:
            import pytesseract  # type: ignore

            text = str(pytesseract.image_to_string(img_obj) or "").strip()
            if text:
                return text, "TESSERACT_OCR"
        except Exception:
            pass

    return "", ""


def handle_vision_ocr_region(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if ctx.dry_run_os_effects:
        raw_ocr = str(args.get("observedText") or f"Foreground: {ctx.get_foreground_window_title()}")
        clean_text, flagged = sanitize_untrusted_text(raw_ocr)
        return ExecutionResult(
            ok=True,
            message=f"OCR region inspected ({len(clean_text)} chars).",
            data={"text": clean_text, "injectionFiltered": flagged, "channel": "DRY_RUN"},
        )

    extracted, channel = _extract_local_ocr_text(ctx, args)
    if not extracted:
        uia_engine = getattr(ctx, "uia_engine", None)
        if uia_engine is not None:
            try:
                snap = uia_engine.inspect_window()
                if getattr(snap, "ok", False):
                    lines: List[str] = []
                    for node in getattr(snap, "nodes", ()) or ():
                        val = str(getattr(node, "value_preview", "") or "").strip()
                        name = str(getattr(node, "name", "") or "").strip()
                        piece = val or name
                        if piece:
                            lines.append(piece)
                    if lines:
                        extracted = "\n".join(lines[:40])
                        channel = "UIA_TEXT_FALLBACK"
            except Exception:
                pass

    if not extracted:
        return ExecutionResult(
            ok=False,
            message="No text could be extracted because local OCR and UIA text backends are unavailable.",
            error="OCR_UNAVAILABLE",
        )

    clean_text, flagged = sanitize_untrusted_text(extracted)
    return ExecutionResult(
        ok=True,
        message=f"OCR region inspected via {channel} ({len(clean_text)} chars).",
        data={"text": clean_text, "injectionFiltered": flagged, "channel": channel},
    )


def handle_skill_replay_learned_macro(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from . import dispatch_capability

    action = str(args.get("action") or "replay").strip().lower()
    skill_id = str(args.get("skillId") or args.get("name") or "").strip()

    if action in ("save", "save_macro", "record"):
        raw_steps = list(args.get("steps") or [])
        saved, err = ctx.save_learned_macro(skill_id, raw_steps)
        if not saved:
            return ExecutionResult(
                ok=False,
                message=f"Could not save learned macro '{skill_id}': {err}.",
                error=err or "MACRO_SAVE_FAILED",
                blocked_by_safety=err in ("BLOCKED_BY_SAFETY", "SENSITIVE_PATH_BLOCKED"),
            )
        return ExecutionResult(
            ok=True,
            message=f"Saved learned PC macro '{skill_id}' ({len(raw_steps)} steps).",
            data={"skillId": skill_id, "stepCount": len(raw_steps), "persisted": True},
        )

    steps = ctx.learned_macros.get(skill_id) if skill_id else None
    if steps is None:
        steps = list(args.get("steps") or [])
    if not skill_id and not steps:
        return ExecutionResult(ok=False, message="No learned skill ID or steps supplied.", error="MISSING_SKILL")
    if not steps:
        return ExecutionResult(
            ok=False,
            message=f"Learned skill '{skill_id}' has no recorded steps to replay.",
            error="EMPTY_SKILL_STEPS",
            data={"skillId": skill_id, "stepCount": 0},
        )
    # Re-validate persisted/inline steps against TIER_C & sensitive paths before replay
    validated_steps, val_err = ctx._validate_macro_steps(steps)
    if val_err is not None:
        from .base import TIER_C_BLOCKED_IDS, is_sensitive_path
        failed_idx = 0
        eff_err = val_err
        for i, st in enumerate(steps):
            if isinstance(st, str):
                ck = st.strip()
                sa: Dict[str, Any] = {}
            elif isinstance(st, dict):
                ck = str(st.get("capabilityId") or st.get("codeName") or st.get("action") or "").strip()
                raw_sa = st.get("arguments") if isinstance(st.get("arguments"), dict) else st.get("args")
                sa = dict(raw_sa) if isinstance(raw_sa, dict) else {}
            else:
                failed_idx = i
                break
            nk = ck.lower().removeprefix("pc_")
            if ck == "#106" or nk == "skill_replay_learned_macro":
                failed_idx = i
                eff_err = "RECURSIVE_MACRO_BLOCKED"
                break
            if ck in TIER_C_BLOCKED_IDS or any(isinstance(v, str) and is_sensitive_path(v) for v in sa.values()):
                failed_idx = i
                break
        return ExecutionResult(
            ok=False,
            message=f"Learned skill '{skill_id or 'inline'}' blocked by safety validation ({eff_err}).",
            error=eff_err,
            blocked_by_safety=eff_err in ("BLOCKED_BY_SAFETY", "SENSITIVE_PATH_BLOCKED", "RECURSIVE_MACRO_BLOCKED"),
            data={"skillId": skill_id, "stepCount": len(steps), "failedStepIndex": failed_idx},
        )
    steps = validated_steps

    step_results: List[Dict[str, Any]] = []
    for idx, step in enumerate(steps):
        if ctx.kill_switch is not None and ctx.kill_switch.is_aborted():
            return ExecutionResult(
                ok=False,
                message="Learned skill replay aborted by PC Kill-Switch.",
                error="ABORTED_BY_KILL_SWITCH",
                killed_by_user=True,
                data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "stepResults": step_results},
            )
        if isinstance(step, str):
            cap_key = step.strip()
            step_args: Dict[str, Any] = {}
        elif isinstance(step, dict):
            cap_key = str(step.get("capabilityId") or step.get("codeName") or step.get("action") or "").strip()
            raw_step_args = step.get("arguments") if isinstance(step.get("arguments"), dict) else step.get("args")
            step_args = dict(raw_step_args) if isinstance(raw_step_args, dict) else {}
        else:
            return ExecutionResult(
                ok=False,
                message=f"Invalid macro step format at index {idx}.",
                error="INVALID_MACRO_STEP",
                data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "failedStepIndex": idx},
            )

        norm_key = cap_key.lower().removeprefix("pc_")
        if cap_key == "#106" or norm_key == "skill_replay_learned_macro":
            return ExecutionResult(
                ok=False,
                message="Recursive learned-skill invocation is blocked.",
                error="RECURSIVE_MACRO_BLOCKED",
                blocked_by_safety=True,
                data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "failedStepIndex": idx},
            )

        res = dispatch_capability(ctx, cap_key, step_args)
        step_results.append({
            "stepIndex": idx,
            "capability": cap_key,
            "ok": res.ok,
            "message": res.message,
            "error": res.error,
        })
        if res.killed_by_user:
            return ExecutionResult(
                ok=False,
                message=res.message or "Learned skill replay killed by user.",
                error=res.error or "ABORTED_BY_KILL_SWITCH",
                killed_by_user=True,
                data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "failedStepIndex": idx, "stepResults": step_results},
            )
        if not res.ok:
            return ExecutionResult(
                ok=False,
                message=f"Learned skill '{skill_id or 'inline'}' failed at step {idx + 1}: {res.message}",
                error=res.error or "MACRO_STEP_FAILED",
                blocked_by_safety=res.blocked_by_safety,
                data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "failedStepIndex": idx, "stepResults": step_results},
            )

    return ExecutionResult(
        ok=True,
        message=f"Replayed learned PC skill '{skill_id or 'inline'}' ({len(step_results)}/{len(steps)} step(s) executed).",
        data={"skillId": skill_id, "stepCount": len(steps), "executedSteps": len(step_results), "stepResults": step_results},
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
