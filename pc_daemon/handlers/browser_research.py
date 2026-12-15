"""
Domain 4: Browser & Research Automation (#037..#048).
Safe URL launching, tab/navigation hotkeys, sanitized active-tab inspection,
confined downloads, and immutable Tier-C block on browser password/cookie dumping (#048).
"""

from __future__ import annotations

import urllib.parse
import urllib.request
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    TIER_C_BLOCK,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    block_tier_c,
    sanitize_untrusted_text,
)

DOMAIN = "BROWSER_RESEARCH"


def _normalize_http_url(raw: str) -> str:
    cleaned = raw.strip()
    if not cleaned:
        return "https://www.google.com"
    if not cleaned.startswith(("http://", "https://")):
        cleaned = "https://" + cleaned
    parsed = urllib.parse.urlparse(cleaned)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ValueError(f"Invalid HTTP(S) URL: {raw}")
    return cleaned


def handle_browser_open_url(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("url") or args.get("site") or "https://www.google.com")
    url = ctx.open_url_os(_normalize_http_url(raw))
    return ExecutionResult(ok=True, message=f"Opened URL in browser: {url}", data={"url": url})


def handle_browser_search_web(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    query = str(args.get("query") or args.get("q") or args.get("goal") or "").strip()
    if not query:
        return ExecutionResult(ok=False, message="Search query cannot be empty.", error="EMPTY_QUERY")
    url = f"https://www.google.com/search?q={urllib.parse.quote_plus(query)}"
    ctx.open_url_os(url)
    return ExecutionResult(ok=True, message=f"Opened browser search for '{query}'.", data={"url": url, "query": query})


def handle_browser_new_tab(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "t"])
    return ExecutionResult(ok=True, message="Opened new browser tab.", data=info)


def handle_browser_switch_tab(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    direction = str(args.get("direction") or "next").strip().lower()
    keys = ["ctrl", "shift", "tab"] if direction in ("prev", "previous") else ["ctrl", "tab"]
    info = ctx.send_hotkey_os(keys)
    return ExecutionResult(ok=True, message=f"Switched browser tab ({direction}).", data={"direction": direction, **info})


def handle_browser_close_tab(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "w"])
    return ExecutionResult(ok=True, message="Closed current browser tab.", data=info)


def handle_browser_reopen_closed_tab(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "shift", "t"])
    return ExecutionResult(ok=True, message="Reopened last closed browser tab.", data=info)


def handle_browser_scroll_page(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    direction = str(args.get("direction") or "down").strip().lower()
    steps = max(1, min(10, int(args.get("steps", 3))))
    key = "up" if direction == "up" else "down"
    for _ in range(steps):
        ctx.send_hotkey_os([key])
    return ExecutionResult(ok=True, message=f"Scrolled active page {key} ({steps} step(s)).", data={"direction": key, "steps": steps})


def handle_browser_bookmark_page(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["ctrl", "d"])
    return ExecutionResult(ok=True, message="Triggered bookmark dialog for current page.", data=info)


def handle_browser_read_active_url(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    clean_title, f1 = sanitize_untrusted_text(ctx.get_foreground_window_title())
    clean_url, f2 = sanitize_untrusted_text(ctx.active_url)
    return ExecutionResult(
        ok=True,
        message=f"Active browser tab: '{clean_title}' ({clean_url}).",
        data={"title": clean_title, "url": clean_url, "injectionFiltered": f1 or f2},
    )


def handle_browser_download_file(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    url = _normalize_http_url(str(args.get("url") or ""))
    filename = str(args.get("filename") or urllib.parse.urlparse(url).path.rsplit("/", 1)[-1] or "download.bin")
    dst = ctx.resolve_safe_path(filename)
    dst.parent.mkdir(parents=True, exist_ok=True)
    if ctx.dry_run_os_effects:
        dst.write_bytes(b"JARVIS_DOWNLOAD_VALIDATED")
        return ExecutionResult(ok=True, message=f"Validated safe download target '{dst.name}'.", data={"path": str(dst), "dryRun": True})
    req = urllib.request.Request(url, headers={"User-Agent": "JARVIS-PC-Daemon/5.6"})
    with urllib.request.urlopen(req, timeout=12) as resp:
        data = resp.read(25 * 1024 * 1024)
    dst.write_bytes(data)
    return ExecutionResult(ok=True, message=f"Downloaded {len(data)} bytes to '{dst.name}'.", data={"path": str(dst), "bytes": len(data)})


def handle_browser_submit_web_form(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    info = ctx.send_hotkey_os(["enter"])
    return ExecutionResult(ok=True, message="Submitted focused web form after Tier-B confirmation.", data=info)


SPEC_048 = CapabilitySpec("#048", "browser_export_saved_passwords", "Dump Browser Passwords or Cookies", DOMAIN, TIER_C_BLOCK, False)


def handle_browser_export_saved_passwords(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_048)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#037", "browser_open_url", "Open URL in Default Browser", DOMAIN, TIER_A_AUTO, True), handle_browser_open_url),
    (CapabilitySpec("#038", "browser_search_web", "Search Query in Browser", DOMAIN, TIER_A_AUTO, True), handle_browser_search_web),
    (CapabilitySpec("#039", "browser_new_tab", "Open New Browser Tab", DOMAIN, TIER_A_AUTO, True), handle_browser_new_tab),
    (CapabilitySpec("#040", "browser_switch_tab", "Switch Browser Tab", DOMAIN, TIER_A_AUTO, True), handle_browser_switch_tab),
    (CapabilitySpec("#041", "browser_close_tab", "Close Current Browser Tab", DOMAIN, TIER_A_AUTO, True), handle_browser_close_tab),
    (CapabilitySpec("#042", "browser_reopen_closed_tab", "Reopen Last Closed Tab", DOMAIN, TIER_A_AUTO, True), handle_browser_reopen_closed_tab),
    (CapabilitySpec("#043", "browser_scroll_page", "Scroll Active Page", DOMAIN, TIER_A_AUTO, True), handle_browser_scroll_page),
    (CapabilitySpec("#044", "browser_bookmark_page", "Bookmark Current Page", DOMAIN, TIER_A_AUTO, True), handle_browser_bookmark_page),
    (CapabilitySpec("#045", "browser_read_active_url", "Read Active Tab Title & URL", DOMAIN, TIER_A_AUTO, True), handle_browser_read_active_url),
    (CapabilitySpec("#046", "browser_download_file", "Download Linked File", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_browser_download_file),
    (CapabilitySpec("#047", "browser_submit_web_form", "Submit Web Form or Checkout", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_browser_submit_web_form),
    (SPEC_048, handle_browser_export_saved_passwords),
]
