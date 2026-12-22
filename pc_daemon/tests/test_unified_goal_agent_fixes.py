from __future__ import annotations

import asyncio
import json
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2]
PC_DAEMON_DIR = ROOT / "pc_daemon"
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from sky.cross_app_chainer import (  # noqa: E402
    CrossAppPlanActVerifyEngine,
    build_canonical_planner_schema_prompt,
)
from sky.pc_model_resolver import (  # noqa: E402
    LANE_LIVE_AFFECTIVE,
    LANE_PLANNING,
    PcGeminiModelResolver,
    PcModelOfflineError,
)
from sky.pending_retry_queue import PcPendingRetryQueue  # noqa: E402
from sky.vision_som_engine import bgra_to_rgba_fast  # noqa: E402


class _FakeListTransport:
    def __init__(self, models):
        self._models = models

    def fetch_models(self, api_key: str, api_version: str = "v1beta"):
        return list(self._models)


class _FlakyPlannerTransport:
    def __init__(self):
        self.calls = []

    def generate_content(self, *, api_key, api_version, model_id, prompt, system_instruction):
        self.calls.append((model_id, system_instruction))
        if len(self.calls) == 1:
            raise PcModelOfflineError("quota hit", reason="HTTP_429")
        return json.dumps({
            "steps": [
                {
                    "stepId": "s1",
                    "action": "sys_get_time",
                    "args": {},
                    "verifyHint": "time returned",
                }
            ]
        })


class _FakeWindowCache:
    def get(self, force_refresh: bool = False):
        return SimpleNamespace(window_title="Notepad - Notes", process_name="notepad.exe")


class _FakeUiaEngine:
    def inspect_window(self, hwnd=None, url="", raw_is_logical=False):
        return SimpleNamespace(
            ok=True,
            privacy_blocked=False,
            nodes=[
                SimpleNamespace(node_id=1, control_type="Button", name="Save"),
                SimpleNamespace(node_id=2, control_type="Edit", name="Document"),
            ],
        )


class UnifiedGoalAgentFixesTest(unittest.TestCase):
    def test_bgra_to_rgba_fast_exact_bytes(self) -> None:
        # 2x1 image: pixel 1 = (B=10, G=20, R=30, A=255), pixel 2 = (B=1, G=2, R=3, A=128)
        bgra = bytes([10, 20, 30, 255, 1, 2, 3, 128])
        expected = bytes([30, 20, 10, 255, 3, 2, 1, 128])
        actual = bgra_to_rgba_fast(bgra, 2, 1)
        self.assertEqual(actual, expected)

    def test_pc_pending_retry_queue_allowlist_ttl_and_single_shot_timer(self) -> None:
        async def _run():
            clock = [1000.0]
            q = PcPendingRetryQueue(max_entries=5, ttl_sec=900.0, clock_fn=lambda: clock[0])

            # Reject mutating / destructive kinds
            self.assertIsNone(q.enqueue_if_allowed(kind="file_delete", query="notes.txt"))
            self.assertIsNone(q.enqueue_if_allowed(kind="send_message", query="hi"))
            self.assertIsNone(q.enqueue_if_allowed(kind="shell_exec", query="rm"))
            self.assertEqual(q.active_count(), 0)

            fired = []
            loop = asyncio.get_running_loop()
            entry = q.enqueue_if_allowed(
                kind="web_search",
                query="Kolkata weather",
                cooldown_delay_sec=0.05,
                loop=loop,
                callback=lambda item: fired.append(item.query),
            )
            self.assertIsNotNone(entry)
            # Dedupe check
            dup = q.enqueue_if_allowed(kind="web_search", query="  kolkata weather  ")
            self.assertEqual(dup.retry_id, entry.retry_id)
            self.assertEqual(q.active_count(), 1)

            # Advance fake clock past due_at (0.05 + 2.0s) and verify manual drain works once
            clock[0] += 3.0
            due = q.drain_due_entries()
            self.assertEqual(len(due), 1)
            self.assertEqual(due[0].attempts, 1)
            self.assertEqual(q.drain_due_entries(), [])

            # Expiry check (15m TTL)
            q.enqueue_if_allowed(kind="info_lookup", query="status", cooldown_delay_sec=10.0)
            clock[0] += 901.0
            self.assertEqual(q.active_count(), 0)
            q.clear()

        asyncio.run(_run())

    def test_pc_model_resolver_prunes_dead_rest_keeps_live_and_prefers_flash_planning(self) -> None:
        raw_models = [
            {
                "name": "models/gemini-4-argon",
                "displayName": "Gemini 4 Argon",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/gemini-2.5-flash",
                "displayName": "Gemini 2.5 Flash",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/gemini-2.5-flash-native-audio-preview",
                "displayName": "Gemini Live Native Audio",
                "supportedGenerationMethods": ["bidiGenerateContent"],
            },
            {
                "name": "models/gemini-3.5-pro-preview",
                "displayName": "Gemini 3.5 Pro",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/gemini-3.5-flash",
                "displayName": "Gemini 3.5 Flash",
                "supportedGenerationMethods": ["generateContent"],
            },
        ]
        resolver = PcGeminiModelResolver(transport=_FakeListTransport(raw_models))

        plan_candidates = resolver.resolve_lane(LANE_PLANNING, api_key="AIzaDummyKey1234567890")
        plan_ids = [c.model_id for c in plan_candidates]
        self.assertNotIn("gemini-4-argon", plan_ids)
        self.assertNotIn("models/gemini-4-argon", plan_ids)
        self.assertIn("models/gemini-3.5-flash", plan_ids)
        self.assertLess(plan_ids.index("models/gemini-3.5-flash"), plan_ids.index("models/gemini-2.5-flash"))
        self.assertLess(plan_ids.index("models/gemini-3.5-pro-preview"), plan_ids.index("models/gemini-2.5-flash"))

        live_candidates = resolver.resolve_lane(LANE_LIVE_AFFECTIVE, api_key="AIzaDummyKey1234567890")
        live_ids = [c.model_id for c in live_candidates]
        self.assertIn("models/gemini-2.5-flash-native-audio-preview", live_ids)

    def test_cross_app_chainer_schema_topk_live_ui_capture_and_2_model_failover(self) -> None:
        prompt = build_canonical_planner_schema_prompt(
            sanitized_context_xml="<ui>test</ui>",
            goal="take screenshot and check system time",
        )
        self.assertIn("Most relevant capabilities for this goal:", prompt)

        raw_models = [
            {"name": "models/gemini-3.5-flash", "supportedGenerationMethods": ["generateContent"]},
            {"name": "models/gemini-3.6-flash", "supportedGenerationMethods": ["generateContent"]},
        ]
        resolver = PcGeminiModelResolver(transport=_FakeListTransport(raw_models))
        transport = _FlakyPlannerTransport()
        chainer = CrossAppPlanActVerifyEngine(
            model_resolver=resolver,
            planner_transport=transport,
            active_window_cache=_FakeWindowCache(),
        )
        chainer.uia_engine = _FakeUiaEngine()

        captured = chainer._capture_live_ui_context_if_missing("")
        self.assertIn("ActiveWindow: Notepad - Notes (notepad.exe)", captured)
        self.assertIn("UIElements:", captured)
        self.assertIn("Save", captured)

        steps, used_model = chainer._plan_steps_online(
            goal="check system time",
            api_key="AIzaDummyKey1234567890",
            sanitized_context_xml="<ui>Notepad</ui>",
        )
        self.assertEqual(len(transport.calls), 2)
        self.assertEqual(len(steps), 1)
        self.assertEqual(steps[0].action, "sys_get_time")
        self.assertNotEqual(used_model, transport.calls[0][0])


if __name__ == "__main__":
    unittest.main()
