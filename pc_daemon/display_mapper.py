"""
JARVIS V6 Ultimate — Multi-Monitor Virtual Desktop & Per-Monitor DPI Coordinate Mapper (`display_mapper.py`).

Solves multi-monitor & mixed-DPI click/screenshot drift on Windows 10/11:
- Enumerates all attached displays including left-of-primary monitors with negative X/Y coordinates
  (e.g., left 1920x1080 @ 150% DPI spanning `[-1920, 0)` beside primary 2560x1440 @ 125% DPI).
- Computes exact virtual desktop bounding box `(min_x, min_y, max_x, max_y)`.
- Provides exact bidirectional coordinate conversion:
  * `physical_to_logical(x, y)` and `logical_to_physical(x, y)` per monitor's actual DPI scale factor.
  * `normalized_to_virtual_physical(nx, ny, monitor_id=...)` so Android vision taps map accurately
    onto any monitor regardless of DPI scaling or negative coordinate offset.
- Uses an injectable `DisplayPlatformAdapter` for deterministic headless Windows CI tests.
"""

from __future__ import annotations

from dataclasses import dataclass
import logging
import sys
from typing import Dict, List, Optional, Protocol, Sequence, Tuple

LOGGER = logging.getLogger("jarvis.pc_daemon.display_mapper")

STANDARD_DPI = 96.0


@dataclass(frozen=True)
class MonitorDescriptor:
    monitor_id: str
    left: int
    top: int
    right: int
    bottom: int
    dpi_x: int = 96
    dpi_y: int = 96
    is_primary: bool = False

    @property
    def width(self) -> int:
        return max(1, self.right - self.left)

    @property
    def height(self) -> int:
        return max(1, self.bottom - self.top)

    @property
    def scale_x(self) -> float:
        return max(0.5, float(self.dpi_x) / STANDARD_DPI)

    @property
    def scale_y(self) -> float:
        return max(0.5, float(self.dpi_y) / STANDARD_DPI)

    @property
    def scale_percent(self) -> int:
        return int(round(self.scale_x * 100.0))

    def contains_physical(self, x: int, y: int) -> bool:
        return self.left <= x < self.right and self.top <= y < self.bottom

    def to_dict(self) -> Dict[str, object]:
        return {
            "monitorId": self.monitor_id,
            "left": self.left,
            "top": self.top,
            "right": self.right,
            "bottom": self.bottom,
            "width": self.width,
            "height": self.height,
            "dpiX": self.dpi_x,
            "dpiY": self.dpi_y,
            "scalePercent": self.scale_percent,
            "isPrimary": self.is_primary,
        }


@dataclass(frozen=True)
class VirtualDesktopBounds:
    min_x: int
    min_y: int
    max_x: int
    max_y: int

    @property
    def width(self) -> int:
        return max(1, self.max_x - self.min_x)

    @property
    def height(self) -> int:
        return max(1, self.max_y - self.min_y)

    def to_dict(self) -> Dict[str, int]:
        return {
            "minX": self.min_x,
            "minY": self.min_y,
            "maxX": self.max_x,
            "maxY": self.max_y,
            "width": self.width,
            "height": self.height,
        }


class DisplayPlatformAdapter(Protocol):
    def enumerate_monitors(self) -> List[MonitorDescriptor]:
        ...


class DefaultDisplayPlatformAdapter:
    """Win32 per-monitor DPI-aware enumeration with safe single-display fallback on non-Windows/headless hosts."""

    def enumerate_monitors(self) -> List[MonitorDescriptor]:
        if sys.platform != "win32":
            return [MonitorDescriptor("DISPLAY1", 0, 0, 1920, 1080, dpi_x=96, dpi_y=96, is_primary=True)]

        try:
            import ctypes
            from ctypes import wintypes
            try:
                from sky.desktop_guards import ensure_per_monitor_v2_dpi_awareness
            except ImportError:
                from pc_daemon.sky.desktop_guards import ensure_per_monitor_v2_dpi_awareness

            ensure_per_monitor_v2_dpi_awareness()
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            shcore = None
            try:
                shcore = ctypes.WinDLL("shcore", use_last_error=True)
            except OSError:
                shcore = None

            monitors: List[MonitorDescriptor] = []

            class MONITORINFO(ctypes.Structure):
                _fields_ = [
                    ("cbSize", wintypes.DWORD),
                    ("rcMonitor", wintypes.RECT),
                    ("rcWork", wintypes.RECT),
                    ("dwFlags", wintypes.DWORD),
                ]

            MonitorEnumProc = ctypes.WINFUNCTYPE(
                wintypes.BOOL,
                wintypes.HMONITOR,
                wintypes.HDC,
                ctypes.POINTER(wintypes.RECT),
                wintypes.LPARAM,
            )

            def _cb(hmon, _hdc, _lprect, _lparam) -> bool:
                info = MONITORINFO()
                info.cbSize = ctypes.sizeof(MONITORINFO)
                user32.GetMonitorInfoW(hmon, ctypes.byref(info))
                dpi_x = ctypes.c_uint(96)
                dpi_y = ctypes.c_uint(96)
                if shcore is not None:
                    try:
                        # MDT_EFFECTIVE_DPI = 0
                        shcore.GetDpiForMonitor(hmon, 0, ctypes.byref(dpi_x), ctypes.byref(dpi_y))
                    except (AttributeError, OSError):
                        pass
                idx = len(monitors) + 1
                monitors.append(
                    MonitorDescriptor(
                        monitor_id=f"DISPLAY{idx}",
                        left=int(info.rcMonitor.left),
                        top=int(info.rcMonitor.top),
                        right=int(info.rcMonitor.right),
                        bottom=int(info.rcMonitor.bottom),
                        dpi_x=int(dpi_x.value) or 96,
                        dpi_y=int(dpi_y.value) or 96,
                        is_primary=bool(info.dwFlags & 1),
                    )
                )
                return True

            user32.EnumDisplayMonitors(0, 0, MonitorEnumProc(_cb), 0)
            if monitors:
                return monitors
        except Exception as exc:
            LOGGER.debug("Win32 monitor enumeration fallback: %s", exc)

        return [MonitorDescriptor("DISPLAY1", 0, 0, 1920, 1080, dpi_x=96, dpi_y=96, is_primary=True)]


class MultiMonitorDisplayMapper:
    """Computes virtual desktop bounds and converts physical <-> logical coordinates per monitor DPI."""

    def __init__(
        self,
        adapter: Optional[DisplayPlatformAdapter] = None,
        monitors_override: Optional[Sequence[MonitorDescriptor]] = None,
    ) -> None:
        self._adapter: DisplayPlatformAdapter = adapter or DefaultDisplayPlatformAdapter()
        self._monitors_override: Optional[List[MonitorDescriptor]] = (
            list(monitors_override) if monitors_override is not None else None
        )

    def get_monitors(self) -> List[MonitorDescriptor]:
        if self._monitors_override is not None:
            return list(self._monitors_override)
        mons = self._adapter.enumerate_monitors()
        return mons or [MonitorDescriptor("DISPLAY1", 0, 0, 1920, 1080, is_primary=True)]

    def get_virtual_bounds(self) -> VirtualDesktopBounds:
        mons = self.get_monitors()
        return VirtualDesktopBounds(
            min_x=min(m.left for m in mons),
            min_y=min(m.top for m in mons),
            max_x=max(m.right for m in mons),
            max_y=max(m.bottom for m in mons),
        )

    def monitor_for_physical_point(self, x: int, y: int) -> MonitorDescriptor:
        mons = self.get_monitors()
        for m in mons:
            if m.contains_physical(x, y):
                return m
        # Fallback to nearest monitor center (clamps out-of-range coordinates safely)
        return min(
            mons,
            key=lambda m: (x - (m.left + m.width / 2.0)) ** 2 + (y - (m.top + m.height / 2.0)) ** 2,
        )

    def monitor_by_id(self, monitor_id: Optional[str]) -> MonitorDescriptor:
        mons = self.get_monitors()
        if monitor_id:
            for m in mons:
                if m.monitor_id.lower() == monitor_id.strip().lower():
                    return m
        for m in mons:
            if m.is_primary:
                return m
        return mons[0]

    def physical_to_logical(self, phys_x: int, phys_y: int, monitor_id: Optional[str] = None) -> Tuple[float, float, str]:
        """Converts physical desktop pixel `(phys_x, phys_y)` into monitor-local DIP/logical `(lx, ly)`."""
        m = self.monitor_by_id(monitor_id) if monitor_id else self.monitor_for_physical_point(phys_x, phys_y)
        local_px_x = phys_x - m.left
        local_px_y = phys_y - m.top
        return (round(local_px_x / m.scale_x, 2), round(local_px_y / m.scale_y, 2), m.monitor_id)

    def logical_to_physical(self, logical_x: float, logical_y: float, monitor_id: Optional[str] = None) -> Tuple[int, int]:
        """Converts monitor-local logical DIP `(logical_x, logical_y)` into clamped virtual physical pixel `(px, py)`."""
        m = self.monitor_by_id(monitor_id)
        px = m.left + int(round(logical_x * m.scale_x))
        py = m.top + int(round(logical_y * m.scale_y))
        px = max(m.left, min(m.right - 1, px))
        py = max(m.top, min(m.bottom - 1, py))
        return (px, py)

    def normalized_to_physical(self, norm_x: float, norm_y: float, monitor_id: Optional[str] = None) -> Tuple[int, int]:
        """
        Converts normalized `[0.0, 1.0]` vision coordinates into exact physical desktop coordinates:
        - When `monitor_id` is specified: maps within that monitor's rectangle.
        - When `monitor_id` is None: maps across the full virtual desktop (supporting negative X/Y).
        """
        nx = max(0.0, min(1.0, float(norm_x)))
        ny = max(0.0, min(1.0, float(norm_y)))
        if monitor_id:
            m = self.monitor_by_id(monitor_id)
            px = m.left + int(round(nx * (m.width - 1)))
            py = m.top + int(round(ny * (m.height - 1)))
            return (px, py)
        vb = self.get_virtual_bounds()
        px = vb.min_x + int(round(nx * (vb.width - 1)))
        py = vb.min_y + int(round(ny * (vb.height - 1)))
        return (px, py)

    def describe_topology(self) -> Dict[str, object]:
        mons = self.get_monitors()
        vb = self.get_virtual_bounds()
        return {
            "monitorCount": len(mons),
            "virtualBounds": vb.to_dict(),
            "monitors": [m.to_dict() for m in mons],
        }
