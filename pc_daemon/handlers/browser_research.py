"""
Domain 4: Browser & Research Automation (#037..#048).
Safe URL launching, tab/navigation hotkeys, sanitized active-tab inspection,
confined downloads, and immutable Tier-C block on browser password/cookie dumping (#048).
"""

from __future__ import annotations

import http.client
import ipaddress
import socket
import ssl
import urllib.parse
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
SAFE_WEB_PORTS = frozenset({80, 443, 8080, 8443})
MAX_REDIRECTS = 5
MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024  # 2MB streaming cap
HTTP_TIMEOUT_SEC = 10.0
USER_AGENT_V75 = "JARVIS-PC-Daemon/7.5"
_CGNAT_NETWORK = ipaddress.ip_network("100.64.0.0/10")
_LINK_LOCAL_V4 = ipaddress.ip_network("169.254.0.0/16")
_STREAM_CHUNK_BYTES = 65536


def _validate_public_ip(ip_text: str) -> str:
    """Validates a single resolved IP (strips zone ID, unwraps IPv4-mapped IPv6, requires global)."""
    cleaned = ip_text.split("%", 1)[0].strip()
    ip_obj = ipaddress.ip_address(cleaned)
    if isinstance(ip_obj, ipaddress.IPv6Address) and ip_obj.ipv4_mapped is not None:
        ip_obj = ip_obj.ipv4_mapped
    if isinstance(ip_obj, ipaddress.IPv4Address):
        if ip_obj in _CGNAT_NETWORK or ip_obj in _LINK_LOCAL_V4:
            raise ValueError(f"Blocked non-public IPv4 address: {ip_obj}")
    if (
        not ip_obj.is_global
        or ip_obj.is_private
        or ip_obj.is_loopback
        or ip_obj.is_link_local
        or ip_obj.is_multicast
        or ip_obj.is_reserved
        or ip_obj.is_unspecified
    ):
        raise ValueError(f"Blocked non-global target IP: {ip_obj}")
    return str(ip_obj)


def _resolve_and_validate_host(hostname: str, port: int) -> str:
    """
    Resolves hostname via socket.getaddrinfo and validates EVERY returned IPv4/IPv6
    address is strictly global (anti-DNS-rebinding & anti-obfuscated-IP guard).
    Returns the first validated canonical IP string to pin at socket connect time.
    """
    if not hostname or not hostname.strip():
        raise ValueError("URL host cannot be empty")
    host = hostname.strip().split("%", 1)[0]
    if host.lower() == "localhost" or host.lower().endswith(".localhost"):
        raise ValueError(f"Blocked local hostname: {host}")
    # Catch decimal/hex/octal/shortened IPv4 encodings (e.g. 2130706433, 0x7f000001, 0177.0.0.1, 127.1)
    if host.isdigit():
        ip_int = int(host, 10)
        if 0 <= ip_int <= 0xFFFFFFFF:
            _validate_public_ip(str(ipaddress.IPv4Address(ip_int)))
    elif hasattr(socket, "inet_aton"):
        try:
            packed = socket.inet_aton(host)
            _validate_public_ip(socket.inet_ntoa(packed))
        except OSError:
            pass
    infos = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    if not infos:
        raise ValueError(f"Host failed DNS resolution: {host}")
    pinned_ip = ""
    for info in infos:
        sockaddr = info[4]
        if not sockaddr:
            continue
        candidate_ip = str(sockaddr[0])
        canonical = _validate_public_ip(candidate_ip)
        if not pinned_ip:
            pinned_ip = canonical
    if not pinned_ip:
        raise ValueError(f"No valid public IP resolved for host: {host}")
    return pinned_ip


def _validate_ssrf_url(raw: str, allow_default_scheme: bool = False) -> Tuple[str, urllib.parse.SplitResult, int]:
    cleaned = str(raw or "").strip()
    if not cleaned:
        if allow_default_scheme:
            cleaned = "https://www.google.com"
        else:
            raise ValueError("URL cannot be empty")
    # Block explicit disallowed schemes (case-insensitive) BEFORE considering default https://
    if "://" in cleaned:
        scheme_prefix = cleaned.split("://", 1)[0].strip().lower()
        if scheme_prefix not in ("http", "https"):
            raise ValueError(f"Disallowed URL scheme: {scheme_prefix}")
    elif ":" in cleaned.split("/", 1)[0] and cleaned.split(":", 1)[0].strip().lower() in (
        "file", "ftp", "gopher", "data", "javascript", "vbscript", "dict", "ldap", "ldaps", "jar", "chrome",
    ):
        raise ValueError(f"Disallowed URL scheme: {cleaned.split(':', 1)[0]}")
    elif allow_default_scheme:
        cleaned = "https://" + cleaned
    else:
        raise ValueError(f"URL must start with http:// or https://: {raw}")

    parsed = urllib.parse.urlsplit(cleaned)
    scheme = (parsed.scheme or "").lower()
    if scheme not in ("http", "https"):
        raise ValueError(f"Disallowed URL scheme: {scheme}")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("Embedded URL credentials are strictly prohibited")
    if not parsed.hostname:
        raise ValueError(f"Invalid HTTP(S) URL host: {raw}")
    host_l = parsed.hostname.strip().split("%", 1)[0].lower()
    if host_l == "localhost" or host_l.endswith(".localhost"):
        raise ValueError(f"Blocked local hostname: {host_l}")
    if host_l.isdigit():
        ip_int = int(host_l, 10)
        if 0 <= ip_int <= 0xFFFFFFFF:
            _validate_public_ip(str(ipaddress.IPv4Address(ip_int)))
    else:
        try:
            _validate_public_ip(host_l)
        except ValueError as exc:
            if "Blocked" in str(exc) or "Invalid" in str(exc):
                if "Blocked" in str(exc):
                    raise
        if hasattr(socket, "inet_aton"):
            try:
                packed = socket.inet_aton(host_l)
                _validate_public_ip(socket.inet_ntoa(packed))
            except OSError:
                pass
    port = parsed.port if parsed.port is not None else (443 if scheme == "https" else 80)
    if port not in SAFE_WEB_PORTS:
        raise ValueError(f"Blocked non-web target port: {port}")
    return cleaned, parsed, port


def _normalize_http_url(raw: str) -> str:
    cleaned, parsed, port = _validate_ssrf_url(raw, allow_default_scheme=True)
    # Enforce public/safe host check even for browser_open_url
    host_l = (parsed.hostname or "").strip().lower()
    if host_l in ("localhost", "127.0.0.1", "::1") or host_l.endswith(".localhost"):
        raise ValueError(f"Blocked local host: {host_l}")
    try:
        ip_obj = ipaddress.ip_address(host_l.split("%", 1)[0])
        _validate_public_ip(str(ip_obj))
    except ValueError as exc:
        if "Blocked" in str(exc):
            raise
    if port not in SAFE_WEB_PORTS:
        raise ValueError(f"Blocked non-web target port: {port}")
    return cleaned


class _PinnedHttpConnection(http.client.HTTPConnection):
    """HTTP connection pinned to a pre-validated IP while preserving the original Host header."""

    def __init__(self, pinned_ip: str, port: int, timeout: float = HTTP_TIMEOUT_SEC) -> None:
        super().__init__(host=pinned_ip, port=port, timeout=timeout)
        self._pinned_ip = pinned_ip

    def connect(self) -> None:
        self.sock = socket.create_connection((self._pinned_ip, self.port), self.timeout, self.source_address)


class _PinnedHttpsConnection(http.client.HTTPSConnection):
    """
    HTTPS connection pinned to a pre-validated IP at socket connect time while preserving
    original TLS SNI (`server_hostname`) and certificate hostname verification (anti-TOCTOU).
    """

    def __init__(self, pinned_ip: str, original_host: str, port: int, timeout: float = HTTP_TIMEOUT_SEC) -> None:
        ctx = ssl.create_default_context()
        super().__init__(host=original_host, port=port, timeout=timeout, context=ctx)
        self._pinned_ip = pinned_ip
        self._original_host = original_host

    def connect(self) -> None:
        raw_sock = socket.create_connection((self._pinned_ip, self.port), self.timeout, self.source_address)
        try:
            self.sock = self._context.wrap_socket(raw_sock, server_hostname=self._original_host)
        except Exception:
            raw_sock.close()
            raise


def safe_fetch_url_bytes(
    raw_url: str,
    max_bytes: int = MAX_DOWNLOAD_BYTES,
    timeout_sec: float = HTTP_TIMEOUT_SEC,
    max_redirects: int = MAX_REDIRECTS,
    headers: Dict[str, str] | None = None,
    resolver_fn: Callable[[str, int], str] = _resolve_and_validate_host,
    connection_factory: Callable[[str, str, str, int, float], http.client.HTTPConnection] | None = None,
) -> bytes:
    """
    Performs an anti-TOCTOU SSRF-safe HTTP(S) GET with:
    - strict scheme/credential/port allowlist,
    - per-hop DNS validation + socket IP pinning (preserving TLS SNI & Host),
    - proxy bypass disabled (no env HTTP_PROXY/HTTPS_PROXY used),
    - bounded manual redirect loop stripping sensitive headers cross-origin,
    - strict incremental streaming body cap (`<= 2MB`).
    """
    eff_timeout = min(HTTP_TIMEOUT_SEC, max(0.5, float(timeout_sec)))
    eff_max_bytes = min(MAX_DOWNLOAD_BYTES, max(1, int(max_bytes)))
    cur_url = raw_url
    req_headers: Dict[str, str] = {"User-Agent": USER_AGENT_V75, "Accept": "*/*"}
    if headers:
        req_headers.update(headers)
    prev_origin: Tuple[str, str, int] | None = None

    for hop in range(max(0, int(max_redirects)) + 1):
        cur_url, parsed, port = _validate_ssrf_url(cur_url, allow_default_scheme=False)
        scheme = (parsed.scheme or "").lower()
        orig_host = parsed.hostname or ""
        origin = (scheme, orig_host.lower(), port)
        if prev_origin is not None and origin != prev_origin:
            for sensitive_hdr in list(req_headers.keys()):
                if sensitive_hdr.lower() in ("authorization", "cookie", "proxy-authorization"):
                    req_headers.pop(sensitive_hdr, None)
        prev_origin = origin

        pinned_ip = resolver_fn(orig_host, port)
        path_and_query = parsed.path or "/"
        if parsed.query:
            path_and_query = f"{path_and_query}?{parsed.query}"

        if connection_factory is not None:
            conn = connection_factory(scheme, pinned_ip, orig_host, port, eff_timeout)
        elif scheme == "https":
            conn = _PinnedHttpsConnection(pinned_ip, orig_host, port, eff_timeout)
        else:
            conn = _PinnedHttpConnection(pinned_ip, port, eff_timeout)

        host_header = orig_host if (scheme == "https" and port == 443) or (scheme == "http" and port == 80) else f"{orig_host}:{port}"
        send_headers = dict(req_headers)
        send_headers["Host"] = host_header
        try:
            conn.request("GET", path_and_query, headers=send_headers)
            resp = conn.getresponse()
            status = int(resp.status)
            if status in (301, 302, 303, 307, 308):
                loc = resp.getheader("Location")
                if not loc:
                    raise ValueError(f"Redirect HTTP {status} missing Location header")
                if hop >= max_redirects:
                    raise ValueError(f"Exceeded max redirect hops ({max_redirects})")
                cur_url = urllib.parse.urljoin(cur_url, loc.strip())
                continue
            if status < 200 or status >= 300:
                raise ValueError(f"HTTP fetch failed with status {status}")
            buf = bytearray()
            while True:
                chunk = resp.read(_STREAM_CHUNK_BYTES)
                if not chunk:
                    break
                buf.extend(chunk)
                if len(buf) > eff_max_bytes:
                    raise ValueError(f"Response body exceeded max cap ({eff_max_bytes} bytes)")
            return bytes(buf)
        finally:
            try:
                conn.close()
            except Exception:
                pass
    raise ValueError("Failed to fetch URL within redirect budget")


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
    data = safe_fetch_url_bytes(url, max_bytes=MAX_DOWNLOAD_BYTES, timeout_sec=HTTP_TIMEOUT_SEC)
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
