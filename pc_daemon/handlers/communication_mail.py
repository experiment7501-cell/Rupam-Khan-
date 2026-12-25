"""
Domain 6: Communication, Mail & Calendar (#061..#070).
Drafting vs. Tier-B gated sending, calendar event creation (ICS), meeting links, and mic mute toggle.
"""

from __future__ import annotations

import datetime
import os
import sys
import urllib.parse
import webbrowser
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
)
from .app_lifecycle import handle_app_launch_by_name

DOMAIN = "COMMUNICATION_MAIL"


def handle_comm_open_mail_client(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = str(args.get("client") or "outlook").strip().lower()
    if target == "gmail":
        try:
            ctx.open_url_os("https://mail.google.com")
        except Exception as exc:
            return ExecutionResult(ok=False, message=f"Failed to open Gmail: {exc}", error="OPEN_URL_FAILED")
        return ExecutionResult(ok=True, message="Opened Gmail in browser.", data={"client": "gmail"})
    return handle_app_launch_by_name(ctx, {"app": "outlook"})


def handle_comm_draft_email(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    to = str(args.get("to") or "").strip()
    subject = str(args.get("subject") or "Draft from JARVIS").strip()
    body = str(args.get("body") or "").strip()
    draft_file = ctx.resolve_safe_path("jarvis_email_draft.txt")
    draft_file.write_text(f"To: {to}\nSubject: {subject}\n\n{body}\n", encoding="utf-8")
    return ExecutionResult(
        ok=True,
        message=f"Prepared email draft (not sent) to '{to or 'recipient'}'.",
        data={"draftPath": str(draft_file), "to": to, "subject": subject, "sent": False},
    )


def _active_window_context(ctx: ExecutionContext) -> Tuple[str, str]:
    cache = getattr(ctx, "active_window_cache", None)
    snap = cache.get() if cache is not None else None
    proc = str(getattr(snap, "process_name", "") or "").lower()
    title = str(getattr(snap, "window_title", "") or "") or ctx.get_foreground_window_title()
    return proc, title.lower()


def _is_email_client_foreground(ctx: ExecutionContext) -> bool:
    proc, title = _active_window_context(ctx)
    hay = f"{proc} {title}"
    return any(tok in hay for tok in ("outlook", "thunderbird", "gmail", "proton", "mail", "compose", "hxmail"))


def handle_comm_send_email(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    to = str(args.get("to") or "").strip()
    subject = str(args.get("subject") or "").strip()
    body = str(args.get("body") or "").strip()
    if not to:
        return ExecutionResult(ok=False, message="Recipient email address ('to') is required.", error="MISSING_RECIPIENT")
    params = urllib.parse.urlencode({"subject": subject, "body": body})
    mailto_uri = f"mailto:{urllib.parse.quote(to)}?{params}"

    if not ctx.dry_run_os_effects:
        try:
            if sys.platform == "win32" and hasattr(os, "startfile"):
                os.startfile(mailto_uri)  # type: ignore[attr-defined]
            else:
                webbrowser.open(mailto_uri, new=2)
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"Failed to launch email composer for '{to}': {exc}",
                error="EMAIL_COMPOSER_FAILED",
                data={"to": to, "subject": subject, "mailto": mailto_uri, "sent": False},
            )

    if args.get("confirmed") is True and _is_email_client_foreground(ctx):
        uia_engine = getattr(ctx, "uia_engine", None)
        if uia_engine is not None and not ctx.dry_run_os_effects:
            try:
                snap = uia_engine.inspect_window()
                if getattr(snap, "ok", False):
                    for node in getattr(snap, "nodes", ()) or ():
                        name = str(getattr(node, "name", "") or "").strip().lower()
                        ctrl_type = str(getattr(node, "control_type", "") or "").lower()
                        if ctrl_type == "button" and (name == "send" or name.startswith("send ")):
                            inv = uia_engine.execute_semantic_action(
                                target_hwnd=int(getattr(snap, "hwnd", 0) or 0),
                                node=node,
                                desired_action="invoke",
                            )
                            if getattr(inv, "ok", False):
                                return ExecutionResult(
                                    ok=True,
                                    message=f"Verified and sent confirmed email to '{to}'.",
                                    data={"to": to, "subject": subject, "mailto": mailto_uri, "sent": True, "channel": "UIA_SEND"},
                                )
            except Exception:
                pass
        if ctx.dry_run_os_effects:
            return ExecutionResult(
                ok=True,
                message=f"Dispatched confirmed email send to '{to}'.",
                data={"to": to, "subject": subject, "mailto": mailto_uri, "sent": True, "channel": "DRY_RUN"},
            )

    return ExecutionResult(
        ok=False,
        message=f"Opened email draft for '{to}' — please review and tap Send.",
        error="NEEDS_USER_TAP",
        data={"to": to, "subject": subject, "mailto": mailto_uri, "sent": False, "needsUserConfirmation": True},
    )


def handle_comm_open_desktop_chat(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    app = str(args.get("app") or "whatsapp").strip().lower()
    if app not in ("whatsapp", "slack", "discord"):
        app = "whatsapp"
    return handle_app_launch_by_name(ctx, {"app": app})


def handle_comm_draft_chat_message(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    text = str(args.get("text") or args.get("message") or "").strip()
    if not text:
        return ExecutionResult(ok=False, message="Draft message text cannot be empty.", error="EMPTY_DRAFT")
    ctx.write_clipboard_os(text)
    ctx.send_hotkey_os(["ctrl", "v"])
    return ExecutionResult(ok=True, message="Pasted chat draft into active input box (not sent).", data={"length": len(text), "sent": False})


def handle_comm_send_chat_message(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    expected_app = str(args.get("app") or args.get("target_app") or "").strip().lower()
    proc, title = _active_window_context(ctx)
    hay = f"{proc} {title}".lower()
    known_chat_apps = ("whatsapp", "telegram", "discord", "slack", "teams", "ms-teams", "signal", "messages", "messenger")
    if not ctx.dry_run_os_effects:
        if expected_app and expected_app not in hay:
            return ExecutionResult(
                ok=False,
                message=f"Expected chat window '{expected_app}' is not focused (active: '{title or proc or 'unknown'}'). Focus it and tap send.",
                error="NEEDS_USER_TAP",
                data={"sent": False, "status": "NEEDS_USER_TAP", "expectedApp": expected_app, "activeWindow": title},
            )
        if not expected_app and not any(app in hay for app in known_chat_apps):
            return ExecutionResult(
                ok=False,
                message=f"Active window '{title or proc or 'unknown'}' is not a recognized chat app. Draft only — please confirm send.",
                error="NEEDS_USER_TAP",
                data={"sent": False, "status": "NEEDS_USER_TAP", "activeWindow": title},
            )
    text = str(args.get("text") or args.get("message") or "").strip()
    if text:
        ctx.write_clipboard_os(text)
        ctx.send_hotkey_os(["ctrl", "v"])
    ctx.send_hotkey_os(["enter"])
    return ExecutionResult(ok=True, message="Sent Tier-B confirmed desktop chat message.", data={"sent": True, "length": len(text), "activeWindow": title})


def handle_comm_open_calendar(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    url = str(args.get("url") or "https://calendar.google.com")
    try:
        ctx.open_url_os(url)
    except Exception as exc:
        return ExecutionResult(ok=False, message=f"Failed to open calendar: {exc}", error="OPEN_URL_FAILED")
    return ExecutionResult(ok=True, message="Opened desktop calendar.", data={"url": url})


def handle_comm_create_calendar_event(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    title = str(args.get("title") or "JARVIS Meeting").strip()
    start_iso = str(args.get("startIso") or datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ"))
    ics_name = f"jarvis_event_{int(datetime.datetime.now(datetime.timezone.utc).timestamp())}.ics"
    ics_path = ctx.resolve_safe_path(ics_name)
    ics_content = (
        "BEGIN:VCALENDAR\r\n"
        "VERSION:2.0\r\n"
        "PRODID:-//JARVIS//V5.6//EN\r\n"
        "BEGIN:VEVENT\r\n"
        f"DTSTART:{start_iso}\r\n"
        f"SUMMARY:{title}\r\n"
        "END:VEVENT\r\n"
        "END:VCALENDAR\r\n"
    )
    ics_path.write_text(ics_content, encoding="utf-8")
    return ExecutionResult(ok=True, message=f"Created calendar invite '{title}'.", data={"icsPath": str(ics_path), "title": title})


def handle_comm_join_video_call(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    url = str(args.get("url") or args.get("link") or "").strip()
    if not url.startswith(("https://", "http://")):
        return ExecutionResult(ok=False, message="Valid http(s) meeting URL is required.", error="INVALID_MEETING_URL")
    try:
        ctx.open_url_os(url)
    except Exception as exc:
        return ExecutionResult(ok=False, message=f"Failed to open meeting link: {exc}", error="OPEN_URL_FAILED")
    return ExecutionResult(ok=True, message=f"Opened Tier-B confirmed meeting link: {url}", data={"url": url})


def handle_comm_toggle_mic_mute_meeting(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    proc, title = _active_window_context(ctx)
    explicit_app = str(args.get("app") or "").strip().lower()
    hay = f"{explicit_app} {proc} {title}"

    if "zoom" in hay:
        detected_app, keys = "zoom", ["alt", "a"]
    elif "teams" in hay or "ms-teams" in hay:
        detected_app, keys = "teams", ["ctrl", "shift", "m"]
    elif "discord" in hay:
        detected_app, keys = "discord", ["ctrl", "shift", "m"]
    elif "slack" in hay:
        detected_app, keys = "slack", ["ctrl", "shift", "space"]
    elif any(b in hay for b in ("meet", "chrome", "msedge", "edge", "brave", "firefox")):
        detected_app, keys = "browser_meet", ["ctrl", "d"]
    else:
        detected_app, keys = "generic_meeting", ["ctrl", "d"]

    uia_engine = getattr(ctx, "uia_engine", None)
    if detected_app == "generic_meeting" and uia_engine is not None and not ctx.dry_run_os_effects:
        try:
            snap = uia_engine.inspect_window()
            if getattr(snap, "ok", False):
                for node in getattr(snap, "nodes", ()) or ():
                    name = str(getattr(node, "name", "") or "").strip().lower()
                    ctrl_type = str(getattr(node, "control_type", "") or "").lower()
                    if ctrl_type == "button" and any(k in name for k in ("mute", "unmute", "turn off microphone", "turn on microphone")):
                        inv = uia_engine.execute_semantic_action(
                            target_hwnd=int(getattr(snap, "hwnd", 0) or 0),
                            node=node,
                            desired_action="invoke",
                        )
                        if getattr(inv, "ok", False):
                            ctx.meeting_mic_muted = not ctx.meeting_mic_muted
                            state = "muted" if ctx.meeting_mic_muted else "unmuted"
                            return ExecutionResult(
                                ok=True,
                                message=f"Toggled meeting microphone via UIA ({state}).",
                                data={"muted": ctx.meeting_mic_muted, "detectedApp": "uia_button", "channel": "UIA_LIVE"},
                            )
        except Exception:
            pass

    info = ctx.send_hotkey_os(keys)
    return ExecutionResult(
        ok=True,
        message=f"Sent mute hotkey for {detected_app} (OS/app mute state unverified).",
        data={
            "verified": False,
            "status": "HOTKEY_DISPATCHED_UNVERIFIED",
            "detectedApp": detected_app,
            **info,
        },
    )


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#061", "comm_open_mail_client", "Open Desktop Mail App", DOMAIN, TIER_A_AUTO, True), handle_comm_open_mail_client),
    (CapabilitySpec("#062", "comm_draft_email", "Compose Email Draft (No Send)", DOMAIN, TIER_A_AUTO, True), handle_comm_draft_email),
    (CapabilitySpec("#063", "comm_send_email", "Send Email", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_comm_send_email),
    (CapabilitySpec("#064", "comm_open_desktop_chat", "Open WhatsApp/Slack/Discord Desktop", DOMAIN, TIER_A_AUTO, True), handle_comm_open_desktop_chat),
    (CapabilitySpec("#065", "comm_draft_chat_message", "Type Desktop Chat Draft", DOMAIN, TIER_A_AUTO, True), handle_comm_draft_chat_message),
    (CapabilitySpec("#066", "comm_send_chat_message", "Send Desktop Chat Message", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_comm_send_chat_message),
    (CapabilitySpec("#067", "comm_open_calendar", "Open Desktop Calendar", DOMAIN, TIER_A_AUTO, True), handle_comm_open_calendar),
    (CapabilitySpec("#068", "comm_create_calendar_event", "Create Calendar Meeting", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_comm_create_calendar_event),
    (CapabilitySpec("#069", "comm_join_video_call", "Join Active Meeting Link", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_comm_join_video_call),
    (CapabilitySpec("#070", "comm_toggle_mic_mute_meeting", "Toggle Meeting Mic Mute", DOMAIN, TIER_A_AUTO, True), handle_comm_toggle_mic_mute_meeting),
]
