"""
Domain 6: Communication, Mail & Calendar (#061..#070).
Drafting vs. Tier-B gated sending, calendar event creation (ICS), meeting links, and mic mute toggle.
"""

from __future__ import annotations

import datetime
import urllib.parse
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
        ctx.open_url_os("https://mail.google.com")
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


def handle_comm_send_email(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    to = str(args.get("to") or "").strip()
    subject = str(args.get("subject") or "").strip()
    body = str(args.get("body") or "").strip()
    if not to:
        return ExecutionResult(ok=False, message="Recipient email address ('to') is required.", error="MISSING_RECIPIENT")
    params = urllib.parse.urlencode({"subject": subject, "body": body})
    mailto_uri = f"mailto:{urllib.parse.quote(to)}?{params}"
    if not ctx.dry_run_os_effects:
        ctx.send_hotkey_os(["ctrl", "enter"])
    return ExecutionResult(
        ok=True,
        message=f"Dispatched Tier-B confirmed email send to '{to}'.",
        data={"to": to, "subject": subject, "mailto": mailto_uri},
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
    text = str(args.get("text") or args.get("message") or "").strip()
    if text:
        ctx.write_clipboard_os(text)
        ctx.send_hotkey_os(["ctrl", "v"])
    ctx.send_hotkey_os(["enter"])
    return ExecutionResult(ok=True, message="Sent Tier-B confirmed desktop chat message.", data={"sent": True, "length": len(text)})


def handle_comm_open_calendar(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    url = str(args.get("url") or "https://calendar.google.com")
    ctx.open_url_os(url)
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
    ctx.open_url_os(url)
    return ExecutionResult(ok=True, message=f"Opened Tier-B confirmed meeting link: {url}", data={"url": url})


def handle_comm_toggle_mic_mute_meeting(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    ctx.meeting_mic_muted = not ctx.meeting_mic_muted
    info = ctx.send_hotkey_os(["ctrl", "d"])
    state = "muted" if ctx.meeting_mic_muted else "unmuted"
    return ExecutionResult(ok=True, message=f"Toggled meeting microphone ({state}).", data={"muted": ctx.meeting_mic_muted, **info})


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
