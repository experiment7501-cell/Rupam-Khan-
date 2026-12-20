import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from handlers import browser_research
from sky import continuity_engine, pc_live_vision_streamer, pc_live_voice_engine


class WaveCParityAndSsrfTests(unittest.TestCase):
    def test_pc_live_wire_uses_camel_case_realtime_input_no_media_chunks(self):
        pcm = b"\x01\x02" * 320
        audio_msg = pc_live_voice_engine.build_live_audio_chunk_payload(pcm)
        video_msg = pc_live_voice_engine.build_live_video_frame_payload(b"\xff\xd8\xff\xd9")

        self.assertNotIn("mediaChunks", json.dumps(audio_msg))
        self.assertNotIn("mediaChunks", json.dumps(video_msg))
        self.assertEqual(
            audio_msg["realtimeInput"]["audio"]["mimeType"],
            "audio/pcm;rate=16000",
        )
        self.assertTrue(audio_msg["realtimeInput"]["audio"]["data"])
        self.assertEqual(
            video_msg["realtimeInput"]["video"]["mimeType"],
            "image/jpeg",
        )
        self.assertTrue(video_msg["realtimeInput"]["video"]["data"])

    def test_desktop_vision_caps_long_edge_and_jpeg_quality(self):
        self.assertEqual(pc_live_vision_streamer.MAX_FRAME_LONG_EDGE, 1024)
        self.assertLessEqual(pc_live_vision_streamer.MAX_FRAME_WIDTH, 1024)
        self.assertGreaterEqual(pc_live_vision_streamer.JPEG_QUALITY, 70)
        self.assertLessEqual(pc_live_vision_streamer.JPEG_QUALITY, 80)

    def test_continuity_and_pc_live_actively_consume_soul_state(self):
        with tempfile.TemporaryDirectory() as tmp:
            ce = continuity_engine.PcContinuityEngine(state_path=Path(tmp) / "state.json")
            ce.apply_inbound_android_sync(
                {
                    "schema": "jarvis_one_soul_v7",
                    "valence": 0.72,
                    "arousal": 0.61,
                    "attachment": 0.85,
                    "hurt_score": 0.15,
                    "current_mood": "warm_playful",
                    "active_arcs": ["playful_tease"],
                    "afterglow": "quiet_care",
                    "momentum": "rising",
                    "empathy_lock": True,
                    "opinions": [{"topic_key": "chai", "stance": "Cutting chai wins"}],
                    "friendly_bets": [{"id": "b1", "topic": "Release green first try"}],
                    "parked_threads": [{"id": "p1", "summary": "Finish PC shortcut setup"}],
                    "chapters": [{"chapter_num": 3, "period": "Dec 2026", "summary": "Late-night debug win"}],
                }
            )
            ctx = ce.build_pc_continuity_prompt_context()
            self.assertIn("Human-Realism Core", ctx)
            self.assertIn("Cutting chai wins", ctx)
            self.assertIn("Release green first try", ctx)
            self.assertIn("Finish PC shortcut setup", ctx)
            self.assertIn("Late-night debug win", ctx)

            engine = pc_live_voice_engine.PcLiveVoiceEngine(continuity_engine=ce)
            prompt = engine.build_active_system_instruction()
            self.assertIn("Human-Realism Core", prompt)
            delta = engine.maybe_build_delta_whisper()
            self.assertTrue(delta is None or isinstance(delta, str))

    def test_unicode_safe_streaming_transcript_assembly_and_barge_in_clear(self):
        merged = pc_live_voice_engine.merge_streaming_transcript_delta("Main", " toh theek")
        self.assertEqual(merged, "Main toh theek")
        # Combining mark preserved without inserting stray space
        dev_merged = pc_live_voice_engine.merge_streaming_transcript_delta("क", "\u0947")
        self.assertEqual(dev_merged, "के")

        engine = pc_live_voice_engine.PcLiveVoiceEngine()
        engine.ingest_user_transcript_chunk("Main")
        engine.ingest_user_transcript_chunk(" toh theek hoon.")
        self.assertEqual(engine._user_transcript_buffer, "Main toh theek hoon.")
        engine._model_transcript_buffer = "Partial reply before interrupt"
        engine.interrupt_playback()
        self.assertEqual(engine._model_transcript_buffer, "")

        first = engine.commit_user_turn_to_continuity()
        self.assertIsNotNone(first)
        engine.ingest_user_transcript_chunk("Main toh theek hoon.")
        dup = engine.commit_user_turn_to_continuity()
        self.assertIsNone(dup)

    def test_user_agent_updated_to_v75(self):
        self.assertEqual(browser_research.USER_AGENT_V75, "JARVIS-PC-Daemon/7.5")

    def test_ssrf_and_toctou_matrix(self):
        blocked_urls = [
            "file:///etc/passwd",
            "FILE:///etc/passwd",
            "ftp://example.com/file",
            "javascript:alert(1)",
            "https://user:pass@example.com/",
            "http://example.com:22/",
            "http://example.com:6379/",
            "http://example.com:8765/",
            "http://127.0.0.1/",
            "http://2130706433/",
            "http://0x7f000001/",
            "http://0177.0.0.1/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/",
            "http://[::1]/",
            "http://[::ffff:127.0.0.1]/",
        ]
        for url in blocked_urls:
            with self.subTest(url=url):
                with self.assertRaises(Exception):
                    browser_research._validate_ssrf_url(url)

    def test_ssrf_redirect_to_private_ip_and_2mb_cap(self):
        class _MockResp:
            def __init__(self, status, headers, body=b""):
                self.status = status
                self._headers = headers
                self._body = body
                self._offset = 0

            def getheader(self, name, default=None):
                return self._headers.get(name, default)

            def read(self, size=-1):
                if self._offset >= len(self._body):
                    return b""
                chunk = self._body[self._offset : self._offset + size]
                self._offset += len(chunk)
                return chunk

            def close(self):
                pass

        class _MockConnRedirect:
            def __init__(self, *args, **kwargs):
                pass

            def request(self, *args, **kwargs):
                pass

            def getresponse(self):
                return _MockResp(302, {"Location": "http://127.0.0.1/secret"})

            def close(self):
                pass

        with patch.object(browser_research, "_resolve_and_validate_host", return_value=["93.184.216.34"]), \
             patch.object(browser_research, "_PinnedHttpsConnection", _MockConnRedirect):
            with self.assertRaises(Exception):
                browser_research.safe_fetch_url_bytes("https://example.com/start")

        class _MockConnOversize:
            def __init__(self, *args, **kwargs):
                pass

            def request(self, *args, **kwargs):
                pass

            def getresponse(self):
                big = b"A" * (browser_research.MAX_DOWNLOAD_BYTES + 128 * 1024)
                return _MockResp(200, {"Content-Type": "text/plain"}, big)

            def close(self):
                pass

        with patch.object(browser_research, "_resolve_and_validate_host", return_value=["93.184.216.34"]), \
             patch.object(browser_research, "_PinnedHttpsConnection", _MockConnOversize):
            with self.assertRaises(ValueError):
                browser_research.safe_fetch_url_bytes("https://example.com/huge")


if __name__ == "__main__":
    unittest.main()
