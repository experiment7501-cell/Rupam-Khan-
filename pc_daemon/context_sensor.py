"""
JARVIS V6 Ultimate — Ambient PC Context Sensor with 4-Layer Privacy Hard-Block (`context_sensor.py`).

Classifies high-level desktop context (`IDE`, `BROWSER`, `MEDIA`, `COMMUNICATION`, `OFFICE`, `IDLE`)
so JARVIS adapts tone/brevity without spying on private content:
- **Hard-Block Privacy Shield (0 Bytes Captured)**:
  Immediately blocks and returns `privacy_blocked=True` with empty sanitized title whenever the active
  window is:
  * Banking, netbanking, UPI, Razorpay/Stripe checkout, payment gateway
  * Password manager (`Bitwarden`, `1Password`, `KeePass`, `LastPass`, `Dashlane`, `Windows Credential`)
  * Windows UAC / `consent.exe` / secure desktop / lock screen
  * Any focused `IsPassword` UIA control
  * Browser Incognito / InPrivate / Private Browsing window
- Never reads keystrokes, clipboard secrets, or private window pixels.
"""

from __future__ import annotations

from dataclasses import dataclass
import sys
from typing import Dict, Optional, Protocol

try:
    from sky.pc_privacy_firewall import PcPrivacyFirewall
except ImportError:
    from pc_daemon.sky.pc_privacy_firewall import PcPrivacyFirewall


SENSITIVE_PROCESSES = frozenset(
    {
        "keepass.exe",
        "keepassxc.exe",
        "bitwarden.exe",
        "1password.exe",
        "lastpass.exe",
        "dashlane.exe",
        "consent.exe",  # Windows UAC
        "logonui.exe",  # Windows Lock Screen
        "credentialuibroker.exe",
    }
)

SENSITIVE_TITLE_KEYWORDS = (
    "netbanking",
    "online banking",
    "hdfc bank",
    "icici bank",
    "sbi online",
    "axis bank",
    "kotak bank",
    "upi",
    "google pay",
    "phonepe",
    "paytm",
    "checkout",
    "payment gateway",
    "razorpay",
    "stripe",
    "inprivate",
    "incognito",
    "private browsing",
    "bitwarden",
    "1password",
    "keepass",
    "lastpass",
    "dashlane",
    "password vault",
    "user account control",
    "enter your password",
    "two-factor",
    "2fa verification",
    "verify otp",
)

IDE_PROCESSES = ("code.exe", "studio64.exe", "pycharm64.exe", "idea64.exe", "devenv.exe", "cursor.exe", "windsurf.exe")
BROWSER_PROCESSES = ("chrome.exe", "msedge.exe", "firefox.exe", "brave.exe", "opera.exe", "arc.exe")
MEDIA_PROCESSES = ("vlc.exe", "spotify.exe", "mpv.exe", "obs64.exe")
COMM_PROCESSES = ("teams.exe", "zoom.exe", "slack.exe", "discord.exe", "whatsapp.exe", "telegram.exe")
OFFICE_PROCESSES = ("winword.exe", "excel.exe", "powerpnt.exe", "onenote.exe", "notion.exe", "obsidian.exe")


@dataclass(frozen=True)
class RawDesktopContext:
    process_name: str
    window_title: str
    idle_seconds: float = 0.0
    is_password_field_focused: bool = False
    is_uac_or_secure_desktop: bool = False


@dataclass(frozen=True)
class SafePcContextSnapshot:
    category: str  # IDE | BROWSER | MEDIA | COMMUNICATION | OFFICE | IDLE | PRIVACY_BLOCKED
    privacy_blocked: bool
    block_reason: str
    captured_bytes: int
    app_label: str
    idle_seconds: float

    def to_dict(self) -> Dict[str, object]:
        return {
            "category": self.category,
            "privacyBlocked": self.privacy_blocked,
            "blockReason": self.block_reason,
            "capturedBytes": self.captured_bytes,
            "appLabel": self.app_label,
            "idleSeconds": round(self.idle_seconds, 1),
        }


class ContextSensorAdapter(Protocol):
    def sample_raw_context(self) -> RawDesktopContext:
        ...


class DefaultContextSensorAdapter:
    """Safe cross-platform foreground sampler."""

    def sample_raw_context(self) -> RawDesktopContext:
        if sys.platform != "win32":
            return RawDesktopContext(process_name="", window_title="", idle_seconds=0.0)
        try:
            import ctypes
            from ctypes import wintypes

            user32 = ctypes.windll.user32
            hwnd = user32.GetForegroundWindow()
            if not hwnd:
                return RawDesktopContext(process_name="", window_title="", idle_seconds=0.0)
            length = user32.GetWindowTextLengthW(hwnd)
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            title = buf.value or ""

            pid = wintypes.DWORD(0)
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            proc_name = ""
            if pid.value:
                try:
                    import psutil  # type: ignore

                    proc_name = psutil.Process(int(pid.value)).name()
                except Exception:
                    proc_name = ""

            return RawDesktopContext(process_name=proc_name, window_title=title, idle_seconds=0.0)
        except Exception:
            return RawDesktopContext(process_name="", window_title="", idle_seconds=0.0)


class PcContextSensor:
    """Evaluates high-level PC activity category while enforcing strict 0-byte 4-layer privacy firewall blocks."""

    def __init__(
        self,
        adapter: Optional[ContextSensorAdapter] = None,
        idle_threshold_sec: float = 180.0,
        firewall: Optional[PcPrivacyFirewall] = None,
    ) -> None:
        self._adapter: ContextSensorAdapter = adapter or DefaultContextSensorAdapter()
        self.idle_threshold_sec = float(idle_threshold_sec)
        self.firewall: PcPrivacyFirewall = firewall or PcPrivacyFirewall()
        self._sensor_redactions: int = 0
        self._sensor_blocks: int = 0

    @property
    def redactions_count(self) -> int:
        return self._sensor_redactions + self.firewall.redactions_count

    @property
    def blocks_count(self) -> int:
        return self._sensor_blocks + self.firewall.blocks_count

    def stats(self) -> Dict[str, int]:
        return {
            "blocksCount": self.blocks_count,
            "redactionsCount": self.redactions_count,
            "sensorBlocksCount": self._sensor_blocks,
            "sensorRedactionsCount": self._sensor_redactions,
        }

    def scrub_snippet(self, text: str) -> str:
        """Applies Layer 3 deep secret scrubbing to any optional text snippet before context projection."""
        dec = self.firewall.scrub_text(text)
        if dec.redactions_count > 0:
            self._sensor_redactions += dec.redactions_count
        return dec.sanitized_text

    def inspect(self, raw: Optional[RawDesktopContext] = None) -> SafePcContextSnapshot:
        sample = raw if raw is not None else self._adapter.sample_raw_context()
        proc = (sample.process_name or "").strip().lower()
        title = (sample.window_title or "").strip()
        lower_title = title.lower()

        # Hard-block privacy checks BEFORE capturing or summarizing any bytes (4-layer firewall + sensor guards)
        fw_dec = self.firewall.evaluate_context(
            process_name=proc,
            window_title=title,
            is_password_focused=sample.is_password_field_focused,
            is_uac_or_secure_desktop=sample.is_uac_or_secure_desktop,
        )
        if not fw_dec.allowed:
            self._sensor_blocks += 1
            return SafePcContextSnapshot("PRIVACY_BLOCKED", True, fw_dec.blocked_reason, 0, "", sample.idle_seconds)

        if fw_dec.redactions_count > 0:
            self._sensor_redactions += fw_dec.redactions_count

        if proc in SENSITIVE_PROCESSES:
            self._sensor_blocks += 1
            return SafePcContextSnapshot("PRIVACY_BLOCKED", True, f"sensitive_process:{proc}", 0, "", sample.idle_seconds)
        for kw in SENSITIVE_TITLE_KEYWORDS:
            if kw in lower_title:
                self._sensor_blocks += 1
                return SafePcContextSnapshot("PRIVACY_BLOCKED", True, f"sensitive_window:{kw}", 0, "", sample.idle_seconds)

        if sample.idle_seconds >= self.idle_threshold_sec:
            return SafePcContextSnapshot("IDLE", False, "", 0, "Idle", sample.idle_seconds)

        sanitized_lower = (fw_dec.sanitized_text or lower_title).lower()
        category = self._classify_non_sensitive(proc, sanitized_lower)
        # Emit ONLY a coarse application label — never raw private document content
        raw_label = proc.removesuffix(".exe").title() if proc else category.title()
        safe_label = self.firewall.scrub_text(raw_label).sanitized_text
        return SafePcContextSnapshot(
            category=category,
            privacy_blocked=False,
            block_reason="",
            captured_bytes=len(safe_label.encode("utf-8")),
            app_label=safe_label,
            idle_seconds=sample.idle_seconds,
        )

    def _classify_non_sensitive(self, proc: str, lower_title: str) -> str:
        if any(p in proc for p in IDE_PROCESSES) or any(k in lower_title for k in ("visual studio", "android studio", "pycharm", "intellij")):
            return "IDE"
        if any(p in proc for p in COMM_PROCESSES) or any(k in lower_title for k in ("slack", "discord", "teams", "zoom", "whatsapp")):
            return "COMMUNICATION"
        if any(p in proc for p in MEDIA_PROCESSES) or any(k in lower_title for k in ("spotify", "youtube", "vlc", "netflix")):
            return "MEDIA"
        if any(p in proc for p in OFFICE_PROCESSES) or any(k in lower_title for k in ("word", "excel", "powerpoint", "notion", "obsidian")):
            return "OFFICE"
        if any(p in proc for p in BROWSER_PROCESSES):
            return "BROWSER"
        return "GENERAL"
