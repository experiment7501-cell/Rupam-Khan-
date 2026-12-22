"""
Domain 8: Productivity, Office & Clipboard (#081..#090).
Safe clipboard read/write (with secret/OTP redaction), typing, hotkeys, notes, PDF export,
Tier-B printing, and safe AST-based math evaluation (zero eval()).
"""

from __future__ import annotations

import datetime
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    is_secret_or_otp_context,
    safe_eval_math,
    sanitize_untrusted_text,
)

DOMAIN = "PRODUCTIVITY_OFFICE"


def handle_clip_read_text(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = ctx.read_clipboard_os()
    if is_secret_or_otp_context(raw):
        return ExecutionResult(
            ok=False,
            message="Clipboard appears to contain a secret/password/OTP and was blocked by safety policy.",
            error="SECRET_CLIPBOARD_BLOCKED",
            blocked_by_safety=True,
        )
    cleaned, flagged = sanitize_untrusted_text(raw[:4096])
    return ExecutionResult(
        ok=True,
        message=f"Read {len(cleaned)} char(s) from clipboard.",
        data={"text": cleaned, "injectionFiltered": flagged},
    )


def handle_clip_write_text(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    text = str(args.get("text") or "")
    if not text:
        return ExecutionResult(ok=False, message="Clipboard text cannot be empty.", error="EMPTY_TEXT")
    ctx.write_clipboard_os(text)
    return ExecutionResult(ok=True, message=f"Copied {len(text)} char(s) to PC clipboard.", data={"length": len(text)})


def handle_input_type_text(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    text = str(args.get("text") or "")
    target_field = str(args.get("field") or ctx.get_foreground_window_title())
    if is_secret_or_otp_context(target_field):
        return ExecutionResult(
            ok=False,
            message="Refused automated typing into password/OTP/secret input context.",
            error="SECRET_FIELD_BLOCKED",
            blocked_by_safety=True,
        )
    if not text:
        return ExecutionResult(ok=False, message="No text provided to type.", error="EMPTY_TEXT")
    ctx.write_clipboard_os(text)
    ctx.send_hotkey_os(["ctrl", "v"])
    return ExecutionResult(ok=True, message=f"Typed {len(text)} char(s) into focused input.", data={"length": len(text)})


def handle_input_send_hotkey(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw_keys = args.get("keys") or args.get("hotkey") or ["ctrl", "s"]
    if isinstance(raw_keys, str):
        keys = [k.strip() for k in raw_keys.replace("+", " ").split() if k.strip()]
    else:
        keys = [str(k).strip() for k in raw_keys if str(k).strip()]
    info = ctx.send_hotkey_os(keys)
    return ExecutionResult(ok=True, message=f"Sent hotkey {'+'.join(info['keys'])}.", data=info)


def handle_doc_save_active(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "s"])
    return ExecutionResult(ok=True, message="Saved active document (Ctrl+S).", data=info)


def handle_doc_create_note(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    title = str(args.get("title") or "quick_note").strip().replace(" ", "_")
    body = str(args.get("text") or args.get("body") or "").strip()
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d_%H%M%S")
    note_path = ctx.resolve_safe_path(f"{title}_{stamp}.md")
    note_path.write_text(f"# {title}\n\n{body}\n", encoding="utf-8")
    return ExecutionResult(ok=True, message=f"Created desktop note '{note_path.name}'.", data={"path": str(note_path)})


def handle_doc_export_pdf(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw_path = str(args.get("path") or args.get("input_path") or "").strip()
    if raw_path:
        safe_path = ctx.resolve_safe_path(raw_path, must_exist=True)
        from .vault_studio_sentinel import handle_studio_convert_batch

        conv_args: Dict[str, Any] = {
            "input_paths": [str(safe_path)],
            "target_format": "pdf",
        }
        if args.get("output_dir"):
            conv_args["output_dir"] = str(args.get("output_dir"))
        res = handle_studio_convert_batch(ctx, conv_args)
        return ExecutionResult(
            ok=res.ok,
            message=res.message,
            data={**res.data, "method": "batch_pdf_convert", "sourcePath": str(safe_path)},
            error=res.error,
        )

    cache = getattr(ctx, "active_window_cache", None)
    snap = cache.get() if cache is not None else None
    proc = str(getattr(snap, "process_name", "") or "").lower()
    title = str(getattr(snap, "window_title", "") or "") or ctx.get_foreground_window_title()
    hay = f"{proc} {title}".lower()

    if any(tok in hay for tok in ("winword", "word", "excel", "powerpnt", "powerpoint", "wps")):
        info = ctx.send_hotkey_os(["f12"])
        return ExecutionResult(
            ok=False,
            message="Opened Office Save-As dialog (F12). Please choose PDF and confirm save.",
            error="NEEDS_USER_TAP",
            data={**info, "method": "office_save_as_f12", "status": "DIALOG_OPENED", "needsUserTap": True},
        )
    if any(tok in hay for tok in ("chrome", "msedge", "edge", "brave", "firefox")):
        info = ctx.send_hotkey_os(["ctrl", "p"])
        uia_engine = getattr(ctx, "uia_engine", None)
        if uia_engine is not None and not ctx.dry_run_os_effects:
            try:
                u_snap = uia_engine.inspect_window()
                if getattr(u_snap, "ok", False):
                    for node in getattr(u_snap, "nodes", ()) or ():
                        name = str(getattr(node, "name", "") or "").strip().lower()
                        ctrl_type = str(getattr(node, "control_type", "") or "").lower()
                        if ctrl_type == "button" and name in ("save", "save as pdf"):
                            uia_engine.execute_semantic_action(int(getattr(u_snap, "hwnd", 0) or 0), node, desired_action="invoke")
                            return ExecutionResult(
                                ok=True,
                                message="Triggered browser Save-as-PDF export.",
                                data={**info, "method": "browser_uia_save_pdf"},
                            )
            except Exception:
                pass
        return ExecutionResult(
            ok=False,
            message="Opened browser print/PDF dialog. Please tap Save to finish PDF export.",
            error="NEEDS_USER_TAP",
            data={**info, "method": "browser_save_as_pdf", "status": "DIALOG_OPENED", "needsUserTap": True},
        )

    info = ctx.send_hotkey_os(["ctrl", "shift", "s"])
    return ExecutionResult(
        ok=False,
        message="Opened Save-As dialog (Ctrl+Shift+S). Please select PDF and tap Save.",
        error="NEEDS_USER_TAP",
        data={**info, "method": "save_as_shortcut", "status": "DIALOG_OPENED", "needsUserTap": True},
    )


def handle_doc_find_in_document(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("query") or "").strip()
    ctx.send_hotkey_os(["ctrl", "f"])
    if query:
        ctx.write_clipboard_os(query)
        ctx.send_hotkey_os(["ctrl", "v"])
        ctx.send_hotkey_os(["enter"])
    return ExecutionResult(ok=True, message=f"Searched active document for '{query or 'query'}'.", data={"query": query})


def handle_doc_print_document(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "p"])
    return ExecutionResult(
        ok=False,
        message="Opened Print dialog (Ctrl+P). Please confirm printer and tap Print.",
        error="NEEDS_USER_TAP",
        data={**info, "status": "DIALOG_OPENED", "needsUserTap": True},
    )


def handle_calc_evaluate_expression(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    expr = str(args.get("expression") or args.get("expr") or "2+2").strip()
    try:
        value = safe_eval_math(expr)
    except Exception as exc:
        return ExecutionResult(ok=False, message=f"Could not evaluate expression '{expr}': {exc}", error="INVALID_EXPRESSION")
    display = str(int(value)) if value.is_integer() else f"{value:.6g}"
    return ExecutionResult(ok=True, message=f"{expr} = {display}", data={"expression": expr, "result": value, "formatted": display})


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#081", "clip_read_text", "Read Safe Clipboard Text", DOMAIN, TIER_A_AUTO, True), handle_clip_read_text),
    (CapabilitySpec("#082", "clip_write_text", "Copy Text to PC Clipboard", DOMAIN, TIER_A_AUTO, True), handle_clip_write_text),
    (CapabilitySpec("#083", "input_type_text", "Type Text at Focused Cursor", DOMAIN, TIER_A_AUTO, True), handle_input_type_text),
    (CapabilitySpec("#084", "input_send_hotkey", "Trigger Keyboard Shortcut", DOMAIN, TIER_A_AUTO, True), handle_input_send_hotkey),
    (CapabilitySpec("#085", "doc_save_active", "Save Active Document (Ctrl+S)", DOMAIN, TIER_A_AUTO, True), handle_doc_save_active),
    (CapabilitySpec("#086", "doc_create_note", "Create Quick Desktop Note", DOMAIN, TIER_A_AUTO, True), handle_doc_create_note),
    (CapabilitySpec("#087", "doc_export_pdf", "Export Active Document to PDF", DOMAIN, TIER_A_AUTO, True), handle_doc_export_pdf),
    (CapabilitySpec("#088", "doc_find_in_document", "Find Text in Active Document", DOMAIN, TIER_A_AUTO, True), handle_doc_find_in_document),
    (CapabilitySpec("#089", "doc_print_document", "Send Document to Printer", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_doc_print_document),
    (CapabilitySpec("#090", "calc_evaluate_expression", "Evaluate Math/Unit Expression", DOMAIN, TIER_A_AUTO, True), handle_calc_evaluate_expression),
]
