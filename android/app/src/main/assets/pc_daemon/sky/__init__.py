"""
JARVIS V7.5 ("Sky-Mode") Wave 1 Package (`pc_daemon/sky`).

Exports COM-safe Windows UIA primitives, 4-layer privacy firewall, dynamic
zero-hardcode Gemini model resolver, and 2-way single-timeline continuity engine.
Works cleanly when imported as either `sky` or `pc_daemon.sky`.
"""

from __future__ import annotations

from .protocols import (
    ActivityTelemetryBackend,
    AudioSessionBackend,
    BrowserCdpBackend,
    ClipboardBackend,
    DpiBackend,
    ElevatedWindowError,
    InputBackend,
    IntegrityStatus,
    ListModelsTransport,
    MonitorBounds,
    OverlayBackend,
    PrivacyDecision,
    ProcessWatcherBackend,
    Rect,
    ScreenCaptureBackend,
    SemanticActionResult,
    UiaBackend,
    UiaNode,
    UiaSnapshot,
    WindowIntegrityBackend,
    YouTubeResolverBackend,
)
from .pc_privacy_firewall import PcPrivacyFirewall, SecureRamBuffer
from .pc_model_resolver import (
    LANE_FAST,
    LANE_LIVE_AFFECTIVE,
    LANE_PLANNING,
    LANE_TRANSFORM,
    LANE_VISION,
    PcGeminiModelResolver,
    PcModelOfflineError,
    ResolvedModelCandidate,
)
from .uia_engine import UiaWorkerThread, WindowsUiaEngine, normalize_rect_physical
from .continuity_engine import (
    CONTINUITY_BAN_REGEX,
    CONTINUITY_PROTOCOL_VERSION,
    PC_CLOSE_FRIEND_RESPECT_PROMPT,
    PcContinuityEngine,
)

__all__ = [
    "ActivityTelemetryBackend",
    "AudioSessionBackend",
    "BrowserCdpBackend",
    "CONTINUITY_BAN_REGEX",
    "CONTINUITY_PROTOCOL_VERSION",
    "ClipboardBackend",
    "DpiBackend",
    "ElevatedWindowError",
    "InputBackend",
    "IntegrityStatus",
    "LANE_FAST",
    "LANE_LIVE_AFFECTIVE",
    "LANE_PLANNING",
    "LANE_TRANSFORM",
    "LANE_VISION",
    "ListModelsTransport",
    "MonitorBounds",
    "OverlayBackend",
    "PC_CLOSE_FRIEND_RESPECT_PROMPT",
    "PcContinuityEngine",
    "PcGeminiModelResolver",
    "PcModelOfflineError",
    "PcPrivacyFirewall",
    "PrivacyDecision",
    "ProcessWatcherBackend",
    "Rect",
    "ResolvedModelCandidate",
    "ScreenCaptureBackend",
    "SecureRamBuffer",
    "SemanticActionResult",
    "UiaBackend",
    "UiaNode",
    "UiaSnapshot",
    "UiaWorkerThread",
    "WindowIntegrityBackend",
    "WindowsUiaEngine",
    "YouTubeResolverBackend",
    "normalize_rect_physical",
]
