"""
JARVIS V7.5 ("Sky-Mode") Wave 1 — Shared Normalized Dataclasses & Lazy OS Protocols.

Zero eager OS/COM imports (`uiautomation`, `comtypes`, `pywin32`, `win32*`, `mss`,
`tkinter`, `pycaw`, `pynput`) are permitted at module top-level so headless CI and
asyncio servers stay 100% non-blocking and deterministic.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional, Protocol, Sequence, Tuple, runtime_checkable


class ElevatedWindowError(PermissionError):
    """Raised/returned when target HWND runs at a higher integrity level (UIPI blocked)."""

    def __init__(self, message: str = "Target window is elevated above daemon integrity level.", hwnd: int = 0) -> None:
        super().__init__(message)
        self.error_code = "ELEVATED_WINDOW_BLOCKED"
        self.hwnd = int(hwnd)


@dataclass(frozen=True)
class Rect:
    x: int
    y: int
    width: int
    height: int

    @property
    def left(self) -> int:
        return self.x

    @property
    def top(self) -> int:
        return self.y

    @property
    def right(self) -> int:
        return self.x + max(0, self.width)

    @property
    def bottom(self) -> int:
        return self.y + max(0, self.height)

    @property
    def is_empty(self) -> bool:
        return self.width <= 0 or self.height <= 0

    @property
    def center(self) -> Tuple[int, int]:
        return (self.x + max(0, self.width) // 2, self.y + max(0, self.height) // 2)

    @classmethod
    def from_ltrb(cls, left: int, top: int, right: int, bottom: int) -> "Rect":
        return cls(x=int(left), y=int(top), width=max(0, int(right) - int(left)), height=max(0, int(bottom) - int(top)))

    def clip_to(self, viewport: "Rect") -> "Rect":
        nx = max(self.left, viewport.left)
        ny = max(self.top, viewport.top)
        nr = min(self.right, viewport.right)
        nb = min(self.bottom, viewport.bottom)
        return Rect(x=nx, y=ny, width=max(0, nr - nx), height=max(0, nb - ny))

    def to_compact_str(self) -> str:
        return f"({self.x},{self.y},{self.width},{self.height})"

    def to_dict(self) -> Dict[str, int]:
        return {"x": self.x, "y": self.y, "width": self.width, "height": self.height}


@dataclass(frozen=True)
class MonitorBounds:
    monitor_id: str
    physical_rect: Rect
    dpi_x: int = 96
    dpi_y: int = 96
    is_primary: bool = False

    @property
    def scale_x(self) -> float:
        return max(0.5, float(self.dpi_x) / 96.0)

    @property
    def scale_y(self) -> float:
        return max(0.5, float(self.dpi_y) / 96.0)


@dataclass(frozen=True)
class IntegrityStatus:
    hwnd: int
    process_id: int
    process_name: str
    integrity_level: str  # low | medium | high | system | unknown
    is_elevated: bool


@dataclass(frozen=True)
class PrivacyDecision:
    allowed: bool
    blocked_reason: str = ""
    layer: str = ""
    redactions_count: int = 0
    sanitized_text: str = ""


@dataclass(frozen=True)
class UiaNode:
    node_id: int
    control_type: str
    name: str
    rect: Rect
    automation_id: str = ""
    enabled: bool = True
    visible: bool = True
    is_password: bool = False
    is_focused: bool = False
    patterns: Tuple[str, ...] = ()
    value_preview: str = ""
    depth: int = 0
    children: Tuple["UiaNode", ...] = ()

    def to_compact_line(self) -> str:
        safe_name = (self.name or "").replace('"', "'").replace("\n", " ").strip()[:80]
        return f'[{self.node_id}] {self.control_type} "{safe_name}" {self.rect.to_compact_str()}'

    def to_dict(self) -> Dict[str, Any]:
        return {
            "id": self.node_id,
            "controlType": self.control_type,
            "name": self.name,
            "rect": self.rect.to_dict(),
            "automationId": self.automation_id,
            "enabled": self.enabled,
            "isPassword": self.is_password,
            "isFocused": self.is_focused,
            "patterns": list(self.patterns),
            "valuePreview": self.value_preview,
        }


@dataclass(frozen=True)
class UiaSnapshot:
    ok: bool
    hwnd: int
    window_title: str
    process_name: str
    viewport: Rect
    nodes: Tuple[UiaNode, ...] = ()
    compact_lines: Tuple[str, ...] = ()
    total_raw_nodes: int = 0
    privacy_blocked: bool = False
    elevated_blocked: bool = False
    error: str = ""
    elapsed_ms: float = 0.0

    def to_compact_map(self) -> str:
        return "\n".join(self.compact_lines)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "hwnd": self.hwnd,
            "windowTitle": self.window_title,
            "processName": self.process_name,
            "viewport": self.viewport.to_dict(),
            "nodeCount": len(self.nodes),
            "totalRawNodes": self.total_raw_nodes,
            "privacyBlocked": self.privacy_blocked,
            "elevatedBlocked": self.elevated_blocked,
            "error": self.error,
            "elapsedMs": round(self.elapsed_ms, 2),
            "compactMap": self.to_compact_map(),
            "nodes": [n.to_dict() for n in self.nodes],
        }


@dataclass(frozen=True)
class SemanticActionResult:
    ok: bool
    pattern_used: str = ""
    fallback_needed: bool = False
    privacy_blocked: bool = False
    elevated_blocked: bool = False
    error: str = ""
    message: str = ""
    data: Dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "patternUsed": self.pattern_used,
            "fallbackNeeded": self.fallback_needed,
            "privacyBlocked": self.privacy_blocked,
            "elevatedBlocked": self.elevated_blocked,
            "error": self.error,
            "message": self.message,
            "data": dict(self.data),
        }


@runtime_checkable
class UiaBackend(Protocol):
    def get_foreground_hwnd(self) -> int:
        ...

    def get_window_metadata(self, hwnd: int) -> Tuple[str, str, Rect]:
        """Returns `(window_title, process_name, raw_bounds)`."""
        ...

    def walk_tree(self, hwnd: int, max_depth: int = 10) -> UiaNode:
        ...

    def invoke_semantic_pattern(
        self,
        hwnd: int,
        node_id: int,
        pattern: str,
        value: Optional[str] = None,
        scroll_amount: int = 0,
    ) -> SemanticActionResult:
        ...


@runtime_checkable
class WindowIntegrityBackend(Protocol):
    def get_window_integrity(self, hwnd: int) -> IntegrityStatus:
        ...


@runtime_checkable
class DpiBackend(Protocol):
    def set_per_monitor_v2_aware(self) -> Tuple[bool, str]:
        ...

    def get_monitors(self) -> List[MonitorBounds]:
        ...

    def get_window_scale_factor(self, hwnd: int) -> float:
        ...


@runtime_checkable
class ScreenCaptureBackend(Protocol):
    def capture_rect_rgba(self, rect: Optional[Rect] = None) -> Tuple[bytes, int, int]:
        ...


@runtime_checkable
class OverlayBackend(Protocol):
    def show_badge(self, text: str, status: str) -> None:
        ...

    def hide_badge(self) -> None:
        ...


@runtime_checkable
class InputBackend(Protocol):
    def click(self, x: int, y: int) -> bool:
        ...

    def type_text(self, text: str) -> bool:
        ...

    def send_hotkey(self, keys: Sequence[str]) -> bool:
        ...


@runtime_checkable
class ClipboardBackend(Protocol):
    def read_text(self) -> str:
        ...

    def write_text(self, text: str) -> bool:
        ...


@runtime_checkable
class ProcessWatcherBackend(Protocol):
    def list_processes(self) -> List[Dict[str, Any]]:
        ...


@runtime_checkable
class ActivityTelemetryBackend(Protocol):
    def sample_idle_seconds(self) -> float:
        ...


@runtime_checkable
class AudioSessionBackend(Protocol):
    def set_media_ducking(self, ducked: bool, reason: str = "") -> bool:
        ...


@runtime_checkable
class YouTubeResolverBackend(Protocol):
    def resolve_stream_metadata(self, query_or_url: str) -> Dict[str, Any]:
        ...


@runtime_checkable
class BrowserCdpBackend(Protocol):
    def list_open_tabs(self) -> List[Dict[str, str]]:
        ...


@runtime_checkable
class ListModelsTransport(Protocol):
    def fetch_models(self, api_key: str, api_version: str) -> List[Dict[str, Any]]:
        ...
