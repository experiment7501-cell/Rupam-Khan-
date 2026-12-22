import asyncio
import os
import sys
import unittest

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from sky import pc_live_vision_streamer, pc_model_resolver


class _StubTransport:
    def __init__(self, rows):
        self._rows = rows

    def fetch_models(self, api_key, api_ver):
        return self._rows


class _StubCaptureBackend:
    def __init__(self, frames):
        self._frames = list(frames)
        self._idx = 0

    def capture_jpeg(self, max_width, quality):
        if self._idx >= len(self._frames):
            return None
        val = self._frames[self._idx]
        self._idx += 1
        return val


class V75SkyVisionAndHeliumUpgradeTests(unittest.TestCase):
    def test_vision_streamer_caps_768_jpeg_60_and_hidpi_mapping(self):
        self.assertEqual(pc_live_vision_streamer.MAX_FRAME_WIDTH, 768)
        self.assertEqual(pc_live_vision_streamer.MAX_FRAME_LONG_EDGE, 768)
        self.assertEqual(pc_live_vision_streamer.JPEG_QUALITY, 60)
        x, y = pc_live_vision_streamer.map_frame_coord_to_display(
            frame_x=384, frame_y=216, frame_width=768, frame_height=432,
            display_width=3840, display_height=2160, origin_x=100, origin_y=50,
        )
        self.assertEqual((x, y), (2020, 1130))

    def test_vision_streamer_adaptive_fps_secure_desktop_and_lease_reset(self):
        now = [100.0]
        backend = _StubCaptureBackend([
            (b"A" * 512, "hash_a"),
            (b"A" * 512, "hash_a"),
            (b"\xff" * 512, "hash_b"),
        ])
        sent = []
        streamer = pc_live_vision_streamer.PcLiveVisionStreamer(
            capture_backend=backend,
            secure_desktop_check_fn=lambda: (False, ""),
            send_frame_fn=lambda data, mime: sent.append((len(data), mime)),
            clock_fn=lambda: now[0],
        )

        with streamer.automation_lease("test_task", duration_sec=30.0):
            # First frame -> diff=1.0 (> 2.5%) -> 2.0 FPS
            self.assertEqual(asyncio.run(streamer.tick_once()), "sent")
            self.assertEqual(streamer.current_fps, 2.0)

            # Static duplicate frame -> 0 frames sent ("skipped_static"), drops to idle poll FPS
            now[0] += 1.0
            self.assertEqual(asyncio.run(streamer.tick_once()), "skipped_static")
            self.assertEqual(len(sent), 1)
            self.assertEqual(streamer.current_fps, 1.0)

            # Changed frame -> emits frame and returns to 2.0 FPS
            now[0] += 1.5
            self.assertEqual(asyncio.run(streamer.tick_once()), "sent")
            self.assertEqual(len(sent), 2)
            self.assertEqual(streamer.current_fps, 2.0)

        # Exiting lease unconditionally resets FPS to 0
        self.assertEqual(streamer.current_fps, 0.0)
        self.assertEqual(streamer.active_lease_id, 0)

        # Locked / UAC secure desktop blocks capture immediately with 0 FPS
        locked_streamer = pc_live_vision_streamer.PcLiveVisionStreamer(
            capture_backend=backend,
            secure_desktop_check_fn=lambda: (True, "SECURE_DESKTOP_WINLOGON"),
            clock_fn=lambda: now[0],
        )
        locked_streamer.activate_for_task(duration_sec=10.0)
        self.assertEqual(asyncio.run(locked_streamer.tick_once()), "privacy_blanked")
        self.assertEqual(locked_streamer.current_fps, 0.0)

    def test_pc_model_resolver_ranks_helium_stable_above_preview_and_hydrogen(self):
        rows = [
            {"name": "models/gemini-4-hydrogen", "supportedGenerationMethods": ["generateContent"]},
            {"name": "models/gemini-4-helium-preview", "supportedGenerationMethods": ["generateContent"]},
            {"name": "models/gemini-4-helium", "supportedGenerationMethods": ["generateContent"]},
            {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
        ]
        resolver = pc_model_resolver.PcGeminiModelResolver(transport=_StubTransport(rows))
        plan_models = resolver.resolve_lane(pc_model_resolver.LANE_PLANNING, api_key="k")
        self.assertEqual(plan_models[0].model_id, "models/gemini-4-helium")
        self.assertEqual(plan_models[1].model_id, "models/gemini-4-helium-preview")
        self.assertEqual(plan_models[2].model_id, "models/gemini-4-hydrogen")

        fast_models = resolver.resolve_lane(pc_model_resolver.LANE_FAST, api_key="k")
        self.assertEqual(fast_models[0].model_id, "models/gemini-2.5-flash-lite")


if __name__ == "__main__":
    unittest.main()
