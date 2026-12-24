"""Wave 5A regression tests: delta_sync_v56 key parity, model-safe Live API setup, resumption expiry, toolCallCancellation, and persona cleanup."""

from __future__ import annotations

import asyncio
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from sky.continuity_engine import PC_CLOSE_FRIEND_RESPECT_PROMPT, PcContinuityEngine
from sky.pc_live_voice_engine import (
    RESUMPTION_HANDLE_MAX_AGE_SEC,
    PcLiveVoiceEngine,
    build_exact_gemini_live_setup_payload,
    is_affective_dialog_supported_model,
)


class Wave5AOneSoulHumanCoreTests(unittest.TestCase):
    def test_model_safe_affective_and_thinking_config_matrix(self) -> None:
        self.assertTrue(is_affective_dialog_supported_model("gemini-2.5-flash-native-audio-preview-12-2025"))
        self.assertTrue(is_affective_dialog_supported_model("models/gemini-2.5-flash-latest"))
        self.assertFalse(is_affective_dialog_supported_model("gemini-live-1"))
        self.assertFalse(is_affective_dialog_supported_model("gemini-4-live"))
        self.assertFalse(is_affective_dialog_supported_model("gemini-3.8-live"))
        self.assertFalse(is_affective_dialog_supported_model("gemini-3.1-flash-live-preview"))

        # gemini-live-1: MUST omit enableAffectiveDialog and thinkingConfig, emit sessionResumption: {}
        p_live1 = build_exact_gemini_live_setup_payload(
            model_id="gemini-live-1",
            system_instruction="Be helpful.",
            enable_affective_dialog=True,
            thinking_level="",
        )["setup"]
        self.assertNotIn("enableAffectiveDialog", p_live1)
        self.assertNotIn("enableAffectiveDialog", p_live1["generationConfig"])
        self.assertNotIn("thinkingConfig", p_live1["generationConfig"])
        self.assertEqual(p_live1["sessionResumption"], {})

        # gemini-2.5-flash-*: enableAffectiveDialog inside generationConfig ONLY; never send thinkingLevel
        p_25 = build_exact_gemini_live_setup_payload(
            model_id="gemini-2.5-flash-native-audio-preview-12-2025",
            system_instruction="Be helpful.",
            enable_affective_dialog=True,
            thinking_level="MINIMAL",
        )["setup"]
        self.assertNotIn("enableAffectiveDialog", p_25)
        self.assertTrue(p_25["generationConfig"]["enableAffectiveDialog"])
        self.assertNotIn("thinkingConfig", p_25["generationConfig"])

        # XHIGH must never be emitted on Live Voice
        p_xhigh = build_exact_gemini_live_setup_payload(
            model_id="gemini-3.8-live",
            system_instruction="Be helpful.",
            enable_affective_dialog=True,
            thinking_level="XHIGH",
        )["setup"]
        self.assertNotIn("thinkingConfig", p_xhigh["generationConfig"])

        # Conservative server VAD defaults
        vad = p_live1["realtimeInputConfig"]["automaticActivityDetection"]
        self.assertEqual(vad["startOfSpeechSensitivity"], "START_SENSITIVITY_LOW")
        self.assertEqual(vad["endOfSpeechSensitivity"], "END_SENSITIVITY_LOW")
        self.assertEqual(vad["prefixPaddingMs"], 300)
        self.assertEqual(vad["silenceDurationMs"], 850)

    def test_resumption_update_requires_resumable_true_and_expires_after_55m(self) -> None:
        now = [100.0]
        eng = PcLiveVoiceEngine(clock_fn=lambda: now[0])

        async def _noop_send(_msg: dict) -> None:
            pass

        async def _run() -> None:
            await eng._handle_live_server_message(
                {"sessionResumptionUpdate": {"resumable": False, "newHandle": "should_ignore"}},
                _noop_send,
            )
            self.assertIsNone(eng._get_valid_resumption_handle())

            await eng._handle_live_server_message(
                {"sessionResumptionUpdate": {"resumable": True, "newHandle": "valid_h1"}},
                _noop_send,
            )
            self.assertEqual(eng._get_valid_resumption_handle(), "valid_h1")

            now[0] += RESUMPTION_HANDLE_MAX_AGE_SEC + 1.0
            self.assertIsNone(eng._get_valid_resumption_handle())

        asyncio.run(_run())

    def test_tool_call_cancellation_blocks_stale_tool_response(self) -> None:
        sent_payloads: list[dict] = []

        async def _send(msg: dict) -> None:
            sent_payloads.append(msg)

        async def _slow_tool(_name: str, _args: dict) -> dict:
            await asyncio.sleep(0.2)
            return {"ok": True}

        eng = PcLiveVoiceEngine(tool_router_fn=_slow_tool)

        async def _run() -> None:
            task = asyncio.create_task(
                eng._handle_live_server_message(
                    {"toolCall": {"functionCalls": [{"id": "c_cancel", "name": "test_tool", "args": {}}]}},
                    _send,
                )
            )
            await asyncio.sleep(0.02)
            await eng._handle_live_server_message({"toolCallCancellation": {"ids": ["c_cancel"]}}, _send)
            await task
            self.assertEqual(sent_payloads, [])

        asyncio.run(_run())

    def test_continuity_persona_removes_bond_stage_and_roast_tolerance(self) -> None:
        engine = PcContinuityEngine()
        prompt = engine.build_pc_continuity_prompt_context()
        self.assertNotIn("Bond Stage:", prompt)
        self.assertNotIn("Roast Tolerance:", prompt)
        self.assertNotIn("Dost", PC_CLOSE_FRIEND_RESPECT_PROMPT)
        self.assertIn("Aap / Aapka", PC_CLOSE_FRIEND_RESPECT_PROMPT)
        self.assertIn("Apni / Apnar", PC_CLOSE_FRIEND_RESPECT_PROMPT)


if __name__ == "__main__":
    unittest.main()
