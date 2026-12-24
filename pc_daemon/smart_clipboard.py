"""
JARVIS V6 Ultimate — Smart E2EE Clipboard Sync with Secret Hard-Blocker (`smart_clipboard.py`).

Provides bidirectional Android <-> PC clipboard synchronization over the pinned TLS 1.3 WSS tunnel
while strictly blocking sensitive secrets BEFORE any byte leaves the machine:
- Blocks 4–8 digit OTPs (in OTP/verification context).
- Blocks 13–19 digit payment card numbers passing the **Luhn checksum** (and CVV / UPI PINs).
- Blocks API keys & tokens (`AIza...`, `sk-...`, `ghp_...`, `github_pat_...`, `xoxb-...`, `AKIA...`).
- Blocks PEM / SSH private keys and explicit `password=...` / `secret=...` strings.
- Blocks high-Shannon-entropy single-token secrets (>= 24 chars, entropy >= 4.2 bits/char) so
  copied password-manager secrets NEVER leak over LAN sync.
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass
import hashlib
import logging
import math
import re
import threading
import time
from typing import Callable, Deque, Dict, Optional, Tuple

try:
    from bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - imported as package pc_daemon.smart_clipboard
    from .bridge_security import attach_secret_redaction_filter, redact_secrets


LOGGER = logging.getLogger("jarvis.pc_daemon.smart_clipboard")
attach_secret_redaction_filter(LOGGER)

MAX_SCAN_CHARS = 65536
MAX_CLIPBOARD_HISTORY = 32


OTP_RE = re.compile(
    r"(?:\b(?:otp|one[- ]?time\s+pass(?:word|code)?|verification\s+code|auth\s+code)\b[^\d]{0,20}(\d{4,8})\b"
    r"|\b(\d{4,8})\b[^\n]{0,20}\b(?:is\s+your\s+otp|otp|verification\s+code)\b)",
    re.IGNORECASE,
)
CARD_CANDIDATE_RE = re.compile(r"\b(?:\d[ -]?){13,19}\b")
CVV_OR_PIN_RE = re.compile(
    r"\b(?:cvv|cvc|upi\s*pin|mpin|atm\s*pin|card\s*pin)\b\s*[:=#-]?\s*\d{3,6}",
    re.IGNORECASE,
)
API_KEY_OR_SECRET_RE = re.compile(
    r"(?:AIza[0-9A-Za-z\-_]{30,}"
    r"|sk-(?:proj-)?[A-Za-z0-9\-_]{20,}"
    r"|ghp_[A-Za-z0-9]{25,}"
    r"|github_pat_[A-Za-z0-9_]{25,}"
    r"|xox[baprs]-[A-Za-z0-9\-]{16,}"
    r"|AKIA[0-9A-Z]{16}"
    r"|-----BEGIN\s+(?:RSA\s+|EC\s+|OPENSSH\s+)?PRIVATE\s+KEY-----"
    r"|\b(?:password|passwd|passphrase|secret\s*key|api\s*key|bearer)\b\s*[:=]\s*\S{4,})",
    re.IGNORECASE,
)
URL_RE = re.compile(r"^https?://", re.IGNORECASE)


def passes_luhn(digits: str) -> bool:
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


def shannon_entropy(text: str) -> float:
    if not text:
        return 0.0
    counts: Dict[str, int] = {}
    for ch in text:
        counts[ch] = counts.get(ch, 0) + 1
    length = float(len(text))
    entropy = 0.0
    for count in counts.values():
        p = count / length
        entropy -= p * math.log2(p)
    return entropy


def classify_secret_clipboard(text: str) -> Tuple[bool, str]:
    """
    Returns `(is_blocked, reason)`. Any sensitive payload returns `(True, reason)` with zero leak.
    Rejects oversized payloads before running regexes to prevent ReDoS/CPU spikes.
    """
    if not text or not text.strip():
        return (True, "empty_clipboard")
    if len(text) > MAX_SCAN_CHARS:
        return (True, "payload_too_large")
    clean = text.strip()

    if API_KEY_OR_SECRET_RE.search(clean):
        return (True, "api_key_or_password_secret")
    if CVV_OR_PIN_RE.search(clean):
        return (True, "cvv_or_upi_pin")
    if OTP_RE.search(clean):
        return (True, "otp_code")

    for match in CARD_CANDIDATE_RE.finditer(clean):
        digits = "".join(ch for ch in match.group(0) if ch.isdigit())
        if passes_luhn(digits):
            return (True, "payment_card_luhn")

    # Detect single-token high-entropy password/secret copied from a password manager
    if (
        len(clean) >= 24
        and " " not in clean
        and "\n" not in clean
        and not URL_RE.match(clean)
        and "/" not in clean
        and "\\" not in clean
    ):
        has_upper = any(c.isupper() for c in clean)
        has_lower = any(c.islower() for c in clean)
        has_digit = any(c.isdigit() for c in clean)
        has_symbol = any(not c.isalnum() for c in clean)
        char_classes = int(has_upper) + int(has_lower) + int(has_digit) + int(has_symbol)
        if char_classes >= 3 and shannon_entropy(clean) >= 4.2:
            return (True, "high_entropy_secret_token")

    return (False, "clean")


@dataclass(frozen=True)
class ClipboardSyncOutcome:
    allowed: bool
    reason: str
    content_hash: str
    payload_text: str  # Empty string whenever blocked!
    timestamp_ms: int
    source: str

    def to_wire_dict(self) -> Dict[str, object]:
        return {
            "allowed": self.allowed,
            "reason": self.reason,
            "contentHash": self.content_hash,
            "text": self.payload_text if self.allowed else "",
            "timestampMs": self.timestamp_ms,
            "source": self.source,
        }


class SmartClipboardGuard:
    """Thread-safe deduplicating bidirectional E2EE clipboard filter that never transmits secrets."""

    def __init__(self, max_chars: int = 8192) -> None:
        self._lock = threading.RLock()
        self.max_chars = max(256, min(MAX_SCAN_CHARS, int(max_chars)))
        self._last_hash: str = ""
        self._blocked_count: int = 0
        self._synced_count: int = 0
        self._running: bool = False
        self._stop_event: threading.Event = threading.Event()
        self._history: Deque[Dict[str, object]] = deque(maxlen=MAX_CLIPBOARD_HISTORY)

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def start(self) -> None:
        """Idempotent lifecycle start."""
        with self._lock:
            self._running = True

    def stop(self) -> None:
        """Idempotent lifecycle stop clearing last hash without retaining clipboard text."""
        with self._lock:
            self._running = False
            self._last_hash = ""

    def _record_meta_locked(self, outcome: ClipboardSyncOutcome) -> None:
        # Store strictly metadata — NEVER raw clipboard text!
        self._history.append(
            {
                "allowed": outcome.allowed,
                "reason": outcome.reason,
                "contentHash": outcome.content_hash,
                "source": outcome.source,
                "timestampMs": outcome.timestamp_ms,
            }
        )

    def prepare_outbound(self, raw_text: str, source: str = "pc") -> ClipboardSyncOutcome:
        now_ms = int(time.time() * 1000)
        blocked, reason = classify_secret_clipboard(raw_text)
        with self._lock:
            if blocked:
                self._blocked_count += 1
                out = ClipboardSyncOutcome(False, reason, "", "", now_ms, source)
                self._record_meta_locked(out)
                return out

            clipped = raw_text[: self.max_chars]
            digest = hashlib.sha256(clipped.encode("utf-8")).hexdigest()[:16]
            if digest == self._last_hash:
                out = ClipboardSyncOutcome(False, "duplicate_unchanged", digest, "", now_ms, source)
                self._record_meta_locked(out)
                return out

            self._last_hash = digest
            self._synced_count += 1
            out = ClipboardSyncOutcome(True, "clean", digest, clipped, now_ms, source)
            self._record_meta_locked(out)
            return out

    def accept_inbound(self, raw_text: str, source: str = "android") -> ClipboardSyncOutcome:
        """Applies identical secret hard-blocker on inbound payloads from Android."""
        return self.prepare_outbound(raw_text, source=source)

    def filter_outbound_with_reader(
        self,
        reader_fn: Callable[[], str],
        *,
        source: str = "pc",
    ) -> ClipboardSyncOutcome:
        """Reads clipboard text via `reader_fn` and runs the secret hard-blocker safely."""
        try:
            raw = str(reader_fn() or "")
        except Exception as exc:
            LOGGER.debug("Outbound clipboard read skipped: %s", redact_secrets(exc))
            return ClipboardSyncOutcome(False, "read_error", "", "", int(time.time() * 1000), source)
        return self.prepare_outbound(raw, source=source)

    def stats(self) -> Dict[str, object]:
        with self._lock:
            return {
                "syncedCount": self._synced_count,
                "blockedCount": self._blocked_count,
                "running": self._running,
                "historyCount": len(self._history),
            }
