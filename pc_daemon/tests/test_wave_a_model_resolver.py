"""
Wave A Verification Suite — Dynamic Pool-Isolated `PcGeminiModelResolver`.

Runs cleanly under BOTH `python3 -m unittest` and `pytest`.
Covers:
1. Strict pool isolation (Chat excludes media/embedding/tts/gemma/robotics/live tokens;
   Live requires `bidiGenerateContent`).
2. Dynamic numeric (`gemini-2.5-flash` < `gemini-3.0-flash`) AND future codename
   (`gemini-4-aurora-flash`) version ranking + non-Gemini (`-1000`) exclusion.
3. Offline cache resilience across expired TTL when `ListModels` is temporarily unreachable,
   plus `PcModelOfflineError` when no catalog exists.
4. Byte-for-byte mirror parity with `android/app/src/main/assets/pc_daemon/sky/pc_model_resolver.py`.
"""

from __future__ import annotations

import hashlib
from pathlib import Path
import sys
import unittest
from typing import Any, Dict, List

PC_DAEMON_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PC_DAEMON_DIR.parent
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from sky.pc_model_resolver import (
    LANE_FAST,
    LANE_LIVE_AFFECTIVE,
    LANE_PLANNING,
    LANE_TRANSFORM,
    LANE_VISION,
    PcGeminiModelResolver,
    PcModelOfflineError,
    _parse_version_weight,
)


class _StubListModelsTransport:
    def __init__(self, rows_by_ver: Dict[str, List[Dict[str, Any]]]) -> None:
        self.rows_by_ver = rows_by_ver
        self.calls = 0
        self.fail_offline = False

    def fetch_models(self, api_key: str, api_version: str) -> List[Dict[str, Any]]:
        self.calls += 1
        if self.fail_offline:
            raise PcModelOfflineError("Simulated network unreachable", reason="OFFLINE_UNREACHABLE")
        return list(self.rows_by_ver.get(api_version, []))


class TestWaveAPcModelResolver(unittest.TestCase):
    def test_pool_isolation_excludes_media_tts_live_and_non_gemini_from_chat_and_fast_lanes(self) -> None:
        transport = _StubListModelsTransport(
            {
                "v1alpha": [
                    {
                        "name": "models/gemini-2.5-flash-native-audio-preview-12-2025",
                        "displayName": "Gemini 2.5 Native Audio",
                        "supportedGenerationMethods": ["bidiGenerateContent", "generateContent"],
                    },
                    {
                        "name": "models/gemini-2.0-flash-live-001",
                        "displayName": "Retired Live",
                        "supportedGenerationMethods": ["bidiGenerateContent"],
                    },
                    {
                        "name": "models/gemma-3-27b-it",
                        "displayName": "Gemma 3",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                ],
                "v1beta": [
                    {
                        "name": "models/gemini-2.5-flash",
                        "displayName": "Gemini 2.5 Flash",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-flash-lite",
                        "displayName": "Gemini 2.5 Flash Lite",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-pro",
                        "displayName": "Gemini 2.5 Pro",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-flash-preview-tts",
                        "displayName": "Gemini 2.5 TTS",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-flash-image",
                        "displayName": "Gemini Image",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-3.0-nano-banana-preview",
                        "displayName": "Nano Banana",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/lyria-realtime-exp",
                        "displayName": "Lyria Music",
                        "supportedGenerationMethods": ["generateContent", "bidiGenerateContent"],
                    },
                    {
                        "name": "models/imagen-4.0-generate-001",
                        "displayName": "Imagen",
                        "supportedGenerationMethods": ["predict"],
                    },
                    {
                        "name": "models/veo-3.0-generate-001",
                        "displayName": "Veo",
                        "supportedGenerationMethods": ["predict"],
                    },
                    {
                        "name": "models/gemini-embedding-001",
                        "displayName": "Embedding",
                        "supportedGenerationMethods": ["embedContent", "generateContent"],
                    },
                    {
                        "name": "models/gemini-robotics-er-1.5-preview",
                        "displayName": "Robotics",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-computer-use-preview",
                        "displayName": "Computer Use",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-deep-research-preview",
                        "displayName": "Deep Research",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-2.5-flash-live",
                        "displayName": "Live Suffix",
                        "supportedGenerationMethods": ["generateContent", "bidiGenerateContent"],
                    },
                ],
            }
        )
        resolver = PcGeminiModelResolver(transport=transport)
        lanes = resolver.resolve_all_lanes(api_key="AIzaSyTestKey12345")

        fast_ids = {c.model_id for c in lanes[LANE_FAST]}
        planning_ids = {c.model_id for c in lanes[LANE_PLANNING]}
        transform_ids = {c.model_id for c in lanes[LANE_TRANSFORM]}
        vision_ids = {c.model_id for c in lanes[LANE_VISION]}

        expected_allowed = {
            "models/gemini-2.5-flash",
            "models/gemini-2.5-flash-lite",
            "models/gemini-2.5-pro",
        }
        self.assertEqual(fast_ids, expected_allowed)
        self.assertEqual(planning_ids, expected_allowed)
        self.assertEqual(transform_ids, expected_allowed)
        self.assertEqual(vision_ids, expected_allowed)

        live_ids = [c.model_id for c in lanes[LANE_LIVE_AFFECTIVE]]
        self.assertIn("models/gemini-2.5-flash-native-audio-preview-12-2025", live_ids)
        self.assertNotIn("models/gemini-2.0-flash-live-001", live_ids)
        self.assertNotIn("models/lyria-realtime-exp", live_ids)
        self.assertNotIn("models/gemma-3-27b-it", live_ids)

    def test_numeric_and_future_codename_ranking_and_non_gemini_penalty(self) -> None:
        self.assertEqual(_parse_version_weight("gemma-3-27b-it"), -1000)
        self.assertEqual(_parse_version_weight("lyria-realtime-exp"), -1000)
        self.assertGreater(
            _parse_version_weight("gemini-4-aurora-flash"),
            _parse_version_weight("gemini-2.5-flash"),
        )
        self.assertGreater(
            _parse_version_weight("gemini-3.0-flash"),
            _parse_version_weight("gemini-2.5-flash"),
        )

        transport = _StubListModelsTransport(
            {
                "v1beta": [
                    {
                        "name": "models/gemini-2.5-flash",
                        "displayName": "Gemini 2.5 Flash",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                    {
                        "name": "models/gemini-4-aurora-flash",
                        "displayName": "Gemini 4 Aurora Flash",
                        "supportedGenerationMethods": ["generateContent"],
                    },
                ]
            }
        )
        resolver = PcGeminiModelResolver(transport=transport)
        fast = resolver.resolve_lane(LANE_FAST, api_key="AIzaSyTestKey12345")
        self.assertEqual(fast[0].model_id, "models/gemini-4-aurora-flash")

    def test_offline_retains_cached_catalog_after_ttl_expiry_and_errors_when_empty(self) -> None:
        now = [1000.0]
        transport = _StubListModelsTransport(
            {
                "v1beta": [
                    {
                        "name": "models/gemini-3.0-flash",
                        "displayName": "Gemini 3.0 Flash",
                        "supportedGenerationMethods": ["generateContent"],
                    }
                ]
            }
        )
        resolver = PcGeminiModelResolver(
            transport=transport,
            cache_ttl_sec=60.0,
            clock=lambda: now[0],
        )

        first = resolver.resolve_lane(LANE_FAST, api_key="AIzaSyTestKey12345")
        self.assertEqual(first[0].model_id, "models/gemini-3.0-flash")

        # Advance clock past TTL and simulate offline failure -> retain cached catalog
        now[0] += 120.0
        transport.fail_offline = True
        cached_fallback = resolver.resolve_lane(LANE_FAST, api_key="AIzaSyTestKey12345")
        self.assertEqual(cached_fallback[0].model_id, "models/gemini-3.0-flash")
        self.assertEqual(resolver.offline_fallbacks, 1)

        # Fresh empty resolver fails honestly offline
        empty_resolver = PcGeminiModelResolver(transport=transport, clock=lambda: now[0])
        with self.assertRaises(PcModelOfflineError):
            empty_resolver.resolve_lane(LANE_FAST, api_key="AIzaSyTestKey12345")

    def test_mirror_parity_with_android_assets(self) -> None:
        src = PC_DAEMON_DIR / "sky" / "pc_model_resolver.py"
        dst = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon" / "sky" / "pc_model_resolver.py"
        self.assertTrue(dst.exists(), f"Missing Android mirror: {dst}")
        self.assertEqual(
            hashlib.sha256(src.read_bytes()).hexdigest(),
            hashlib.sha256(dst.read_bytes()).hexdigest(),
        )


if __name__ == "__main__":
    unittest.main()
