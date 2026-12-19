"""
JARVIS V7.5 ("Sky-Mode") Wave 1 — 4-Layer Windows Privacy Firewall & RAM-Only Secret Guard.

Enforces ALL 4 privacy layers BEFORE any UIA snapshot, selected text, clipboard
snippet, PC pattern signal, or Vision frame leaves the PC:
- Layer 1 (Context Hard-Block): Banking, UPI, payment gateways, password managers,
  Incognito/InPrivate/Private Browsing, UAC/lock screen, and `.env`/private-key editor tabs.
- Layer 2 (Password Field Hard-Mask): UIA `IsPassword == True` or password/PIN/OTP/CVV/
  passphrase `AutomationId`/`Name` hard-masked to `[REDACTED_SECRET]` and blocked from AI/screen.
- Layer 3 (Deep Secret Scrubber): Redacts 4-8 digit OTPs (English + Hindi/Hinglish),
  13-19 digit card numbers (continuous, spaced, or hyphenated), UPI PINs, and
  `AIza...` / `sk-...` / Bearer tokens from BOTH text payloads and Vision metadata/buffers.
- Layer 4 (True RAM-Only Zero-Disk Guard): `SecureRamBuffer` backed by mutable `bytearray` /
  `memoryview` (NEVER writes temp PNG/JPG files on disk) and zeros every byte with `0x00`
  in `__exit__` / `finally`.
"""

from __future__ import annotations

import copy
import re
import threading
from typing import Any, Dict, Iterable, List, Optional, Tuple

from .protocols import PrivacyDecision, UiaNode


REDACTED_SECRET = "[REDACTED_SECRET]"
REDACTED_OTP = "[REDACTED_OTP]"
REDACTED_CARD = "[REDACTED_CARD]"
REDACTED_PIN = "[REDACTED_PIN]"
REDACTED_API_KEY = "[REDACTED_API_KEY]"

SENSITIVE_PROCESSES = frozenset(
    {
        "keepass.exe",
        "keepassxc.exe",
        "bitwarden.exe",
        "1password.exe",
        "lastpass.exe",
        "dashlane.exe",
        "consent.exe",
        "logonui.exe",
        "credentialuibroker.exe",
        "mstsc.exe",
    }
)

BANKING_UPI_PAYMENT_KEYWORDS = (
    "netbanking",
    "online banking",
    "hdfc bank",
    "icici bank",
    "sbi online",
    "onlinesbi",
    "axis bank",
    "kotak bank",
    "upi",
    "bhim",
    "google pay",
    "gpay",
    "phonepe",
    "paytm",
    "checkout",
    "payment gateway",
    "razorpay",
    "stripe",
    "paypal",
    "cashfree",
)

PRIVATE_BROWSING_KEYWORDS = (
    "inprivate",
    "incognito",
    "private browsing",
)

PASSWORD_MANAGER_KEYWORDS = (
    "bitwarden",
    "1password",
    "keepass",
    "lastpass",
    "dashlane",
    "windows credential",
    "credential manager",
    "password vault",
    "user account control",
)

SECRET_EDITOR_TAB_RE = re.compile(
    r"(?:^|[/\\\s\"'(\[])(?:\.env(?:\.[a-z0-9_-]+)?|secrets?\.(?:ya?ml|json|txt|properties)"
    r"|credentials?\.(?:json|xml)|id_rsa(?:\.pub)?|id_ed25519(?:\.pub)?|[a-z0-9_.-]+\.(?:pem|key|pfx|p12|jks|keystore))\b",
    re.IGNORECASE,
)

PASSWORD_UI_ATTR_RE = re.compile(
    r"\b(?:password|passwd|passcode|passphrase|pin|mpin|otp|cvv|cvc|secret|api[-_\s]?key|auth[-_\s]?token)\b",
    re.IGNORECASE,
)

# Layer 3 Deep Scrubber Patterns (English + Hinglish OTPs, Cards, UPI PINs, API Keys)
OTP_SCRUB_PATTERNS = (
    re.compile(
        r"(\b(?:otp|one[- ]?time\s+pass(?:word|code)?|verification\s+code|auth\s+code|security\s+code)\b"
        r"(?:\s+(?:is|hai|h|ka|ke|ki|number|no|code))?\s*[:=#-]?\s*)(\d{4,8})\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(\d{4,8})(\s+(?:hai|is|aapka|apka|your|mera)\s+(?:otp|verification\s+code|code)\b)",
        re.IGNORECASE,
    ),
    re.compile(
        r"(\botp\b[^\d\n]{0,20})(\d{4,8})\b",
        re.IGNORECASE,
    ),
)

CARD_SCRUB_RE = re.compile(r"\b(?:\d[ -]?){12,18}\d\b")

UPI_PIN_SCRUB_RE = re.compile(
    r"(\b(?:upi\s*pin|m-?pin|atm\s*pin|card\s*pin|cvv|cvc|tx\s*pin)\b"
    r"(?:\s+(?:is|hai|h|ka))?\s*[:=#-]?\s*)(\d{3,8})\b",
    re.IGNORECASE,
)

API_KEY_SCRUB_RE = re.compile(
    r"(?:AIza[0-9A-Za-z\-_]{20,}"
    r"|sk-(?:proj-|live-|test-)?[A-Za-z0-9\-_]{16,}"
    r"|ghp_[A-Za-z0-9]{20,}"
    r"|github_pat_[A-Za-z0-9_]{20,}"
    r"|AKIA[0-9A-Z]{16}"
    r"|Bearer\s+[A-Za-z0-9\-_.~+/]+=*"
    r"|-----BEGIN\s+(?:RSA\s+|EC\s+|OPENSSH\s+)?PRIVATE\s+KEY-----[\s\S]*?-----END\s+(?:RSA\s+|EC\s+|OPENSSH\s+)?PRIVATE\s+KEY-----)",
    re.IGNORECASE,
)


def _passes_luhn(digits: str) -> bool:
    if not digits.isdigit() or not (13 <= len(digits) <= 19):
        return False
    total = 0
    alt = False
    for ch in reversed(digits):
        n = ord(ch) - 48
        if alt:
            n *= 2
            if n > 9:
                n -= 9
        total += n
        alt = not alt
    return (total % 10) == 0


class SecureRamBuffer:
    """
    Layer 4 RAM-Only Zero-Disk Buffer (`SecureRamBuffer`).

    Holds sensitive Vision frames / buffers strictly inside mutable `bytearray` + `memoryview`
    RAM with ZERO temp PNG/JPG files written to disk, explicitly overwriting every byte with `0x00`
    inside `__exit__` / `wipe()`.
    """

    def __init__(self, initial_data: Optional[bytes] = None, capacity: int = 0) -> None:
        if initial_data is not None:
            self._buf = bytearray(initial_data)
        elif capacity > 0:
            self._buf = bytearray(capacity)
        else:
            self._buf = bytearray()
        self._views: List[memoryview] = []
        self._wiped = False

    def __enter__(self) -> "SecureRamBuffer":
        return self

    def __exit__(self, exc_type: Any, exc_val: Any, exc_tb: Any) -> None:
        self.wipe()

    @property
    def is_wiped(self) -> bool:
        return self._wiped

    @property
    def size(self) -> int:
        return len(self._buf)

    @property
    def backing_bytearray(self) -> bytearray:
        """Exposed strictly for zero-copy checks & RAM-zero verification in tests."""
        return self._buf

    def write_bytes(self, data: bytes | bytearray | memoryview) -> None:
        if self._wiped:
            raise ValueError("Cannot write to a wiped SecureRamBuffer.")
        self._buf[:] = data

    def view(self) -> memoryview:
        if self._wiped:
            raise ValueError("Cannot access a wiped SecureRamBuffer.")
        mv = memoryview(self._buf)
        self._views.append(mv)
        return mv

    def wipe(self) -> int:
        n = len(self._buf)
        for mv in self._views:
            try:
                mv.release()
            except Exception:
                pass
        self._views.clear()
        for i in range(n):
            self._buf[i] = 0
        self._wiped = True
        return n


class PcPrivacyFirewall:
    """Thread-safe 4-Layer Windows Privacy Firewall with live telemetry counters."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._blocks_count: int = 0
        self._redactions_count: int = 0
        self._bytes_wiped_count: int = 0

    @property
    def blocks_count(self) -> int:
        with self._lock:
            return self._blocks_count

    @property
    def redactions_count(self) -> int:
        with self._lock:
            return self._redactions_count

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "blocksCount": self._blocks_count,
                "redactionsCount": self._redactions_count,
                "bytesWipedCount": self._bytes_wiped_count,
            }

    def record_ram_wipe(self, bytes_wiped: int) -> None:
        with self._lock:
            self._bytes_wiped_count += max(0, int(bytes_wiped))

    # ------------------------------------------------------------------
    # Layer 1: Context Hard-Block (Processes, Titles, URLs, Private Tabs)
    # ------------------------------------------------------------------
    def evaluate_context(
        self,
        process_name: str = "",
        window_title: str = "",
        url: str = "",
        is_password_focused: bool = False,
        is_uac_or_secure_desktop: bool = False,
    ) -> PrivacyDecision:
        proc = (process_name or "").strip().lower()
        title = (window_title or "").strip()
        url_str = (url or "").strip()
        combined_lower = f"{title} {url_str}".lower()

        reason = ""
        if is_uac_or_secure_desktop:
            reason = "uac_or_secure_desktop"
        elif is_password_focused:
            reason = "password_field_focused"
        elif proc in SENSITIVE_PROCESSES:
            reason = f"sensitive_process:{proc}"
        elif any(kw in combined_lower for kw in PASSWORD_MANAGER_KEYWORDS):
            reason = "password_manager_context"
        elif any(kw in combined_lower for kw in PRIVATE_BROWSING_KEYWORDS):
            reason = "private_browsing_context"
        elif any(kw in combined_lower for kw in BANKING_UPI_PAYMENT_KEYWORDS):
            reason = "banking_or_payment_context"
        elif SECRET_EDITOR_TAB_RE.search(title) or SECRET_EDITOR_TAB_RE.search(url_str):
            reason = "secret_file_or_env_tab"

        if reason:
            with self._lock:
                self._blocks_count += 1
            return PrivacyDecision(
                allowed=False,
                blocked_reason=reason,
                layer="LAYER_1_CONTEXT_HARD_BLOCK",
                redactions_count=0,
                sanitized_text="",
            )

        scrub_res = self.scrub_text(title)
        return PrivacyDecision(
            allowed=True,
            blocked_reason="",
            layer="",
            redactions_count=scrub_res.redactions_count,
            sanitized_text=scrub_res.sanitized_text,
        )

    # ------------------------------------------------------------------
    # Layer 2: UIA Password Field Hard-Mask
    # ------------------------------------------------------------------
    def is_sensitive_uia_control(self, node: UiaNode) -> bool:
        if node.is_password:
            return True
        combined = f"{node.automation_id} {node.name} {node.control_type}".strip()
        return bool(PASSWORD_UI_ATTR_RE.search(combined))

    def mask_uia_node(self, node: UiaNode) -> Tuple[UiaNode, int]:
        """Masks any password/PIN/OTP/CVV/passphrase control or embedded Layer 3 secret."""
        redactions = 0
        is_sensitive = self.is_sensitive_uia_control(node)
        if is_sensitive:
            with self._lock:
                self._redactions_count += 1
            return (
                UiaNode(
                    node_id=node.node_id,
                    control_type=node.control_type,
                    name=REDACTED_SECRET if node.name else "",
                    rect=node.rect,
                    automation_id=node.automation_id,
                    enabled=node.enabled,
                    visible=node.visible,
                    is_password=True,
                    is_focused=node.is_focused,
                    patterns=(),
                    value_preview=REDACTED_SECRET,
                    depth=node.depth,
                    children=(),
                ),
                1,
            )

        name_dec = self.scrub_text(node.name)
        val_dec = self.scrub_text(node.value_preview)
        redactions = name_dec.redactions_count + val_dec.redactions_count
        if redactions == 0:
            return node, 0
        return (
            UiaNode(
                node_id=node.node_id,
                control_type=node.control_type,
                name=name_dec.sanitized_text,
                rect=node.rect,
                automation_id=node.automation_id,
                enabled=node.enabled,
                visible=node.visible,
                is_password=node.is_password,
                is_focused=node.is_focused,
                patterns=node.patterns,
                value_preview=val_dec.sanitized_text,
                depth=node.depth,
                children=node.children,
            ),
            redactions,
        )

    # ------------------------------------------------------------------
    # Layer 3: Deep Secret Scrubber (Text + Vision Payloads)
    # ------------------------------------------------------------------
    def scrub_text(self, text: str) -> PrivacyDecision:
        if not text:
            return PrivacyDecision(allowed=True, sanitized_text="")

        out = text
        redactions = 0

        # 1. API Keys / Bearer / PEM blocks
        out, n_keys = API_KEY_SCRUB_RE.subn(REDACTED_API_KEY, out)
        redactions += n_keys

        # 2. UPI / ATM / CVV / MPIN PINs
        def _pin_repl(m: re.Match[str]) -> str:
            return f"{m.group(1)}{REDACTED_PIN}"

        out, n_pins = UPI_PIN_SCRUB_RE.subn(_pin_repl, out)
        redactions += n_pins

        # 3. English & Hinglish 4-8 digit OTPs
        for pat in OTP_SCRUB_PATTERNS:
            def _otp_repl(m: re.Match[str]) -> str:
                g1, g2 = m.group(1), m.group(2)
                if g1.isdigit():
                    return f"{REDACTED_OTP}{g2}"
                return f"{g1}{REDACTED_OTP}"

            out, n_otp = pat.subn(_otp_repl, out)
            redactions += n_otp

        # 4. 16-digit / Luhn payment cards (continuous, spaced, or hyphenated)
        def _card_repl(m: re.Match[str]) -> str:
            nonlocal redactions
            raw_cand = m.group(0)
            digits = "".join(ch for ch in raw_cand if ch.isdigit())
            if len(digits) == 16 or _passes_luhn(digits):
                redactions += 1
                return REDACTED_CARD
            return raw_cand

        out = CARD_SCRUB_RE.sub(_card_repl, out)

        if redactions > 0:
            with self._lock:
                self._redactions_count += redactions

        return PrivacyDecision(
            allowed=True,
            layer="LAYER_3_DEEP_SCRUBBER" if redactions > 0 else "",
            redactions_count=redactions,
            sanitized_text=out,
        )

    def scrub_payload(self, payload: Any) -> Any:
        """Recursively scrubs strings, lists, and dicts (including Vision OCR/metadata)."""
        if isinstance(payload, str):
            return self.scrub_text(payload).sanitized_text
        if isinstance(payload, list):
            return [self.scrub_payload(item) for item in payload]
        if isinstance(payload, tuple):
            return tuple(self.scrub_payload(item) for item in payload)
        if isinstance(payload, dict):
            cleaned: Dict[str, Any] = {}
            for k, v in payload.items():
                key_lower = str(k).lower()
                if any(secret_key in key_lower for secret_key in ("password", "passwd", "secret", "otp", "cvv", "upi_pin")):
                    cleaned[k] = REDACTED_SECRET
                    with self._lock:
                        self._redactions_count += 1
                else:
                    cleaned[k] = self.scrub_payload(copy.copy(v))
            return cleaned
        return payload

    def scrub_vision_frame(
        self,
        frame_bytes: bytes | bytearray,
        window_title: str = "",
        process_name: str = "",
        url: str = "",
        metadata: Optional[Dict[str, Any]] = None,
        is_password_focused: bool = False,
    ) -> Tuple[PrivacyDecision, Optional[SecureRamBuffer], Dict[str, Any]]:
        """
        Enforces Layer 1 context hard-block, Layer 3 metadata scrub, and wraps pixels strictly
        in Layer 4 RAM-only `SecureRamBuffer` (zero disk writes).
        """
        ctx_dec = self.evaluate_context(
            process_name=process_name,
            window_title=window_title,
            url=url,
            is_password_focused=is_password_focused,
        )
        if not ctx_dec.allowed:
            return ctx_dec, None, {"privacyBlocked": True, "blockReason": ctx_dec.blocked_reason}

        clean_meta = self.scrub_payload(dict(metadata or {}))
        ram_buf = SecureRamBuffer(initial_data=bytes(frame_bytes))
        return ctx_dec, ram_buf, clean_meta
