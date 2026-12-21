"""Unit tests for Sky-level ActiveWindowContextCache and BrowserTurboEngine."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from sky.active_window_cache import ActiveWindowContextCache, ActiveWindowSnapshot
from sky.browser_turbo import (
    MAX_BROWSER_RETRIES,
    BrowserTurboEngine,
    build_safe_url,
    is_destructive_ui_label,
)


class _FakeUiaEngine:
    def __init__(self, *, inspect_ok: bool = True, nodes=(), invoke_ok: bool = True) -> None:
        self._inspect_ok = inspect_ok
        self._nodes = nodes
        self._invoke_ok = invoke_ok
        self.invoked = []

    def inspect_window(self):
        return SimpleNamespace(ok=self._inspect_ok, hwnd=42, nodes=self._nodes, error="MOCK_FAIL")

    def execute_semantic_action(self, *, target_hwnd: int, node, desired_action: str):
        self.invoked.append((target_hwnd, node.name, desired_action))
        return SimpleNamespace(ok=self._invoke_ok, message="Clicked ok", error="" if self._invoke_ok else "INVOKE_ERR")


class ActiveWindowCacheAndBrowserTurboTests(unittest.TestCase):
    def test_cache_serves_fresh_snapshot_and_refreshes_after_ttl(self) -> None:
        calls = 0

        def probe() -> ActiveWindowSnapshot:
            nonlocal calls
            calls += 1
            return ActiveWindowSnapshot(
                hwnd=calls,
                process_name="chrome.exe",
                window_title=f"Tab {calls}",
                is_browser=True,
                updated_at_ms=1000 * calls,
            )

        cache = ActiveWindowContextCache(ttl_ms=500, probe_fn=probe)
        first = cache.get(now_ms=1000)
        self.assertEqual(calls, 1)
        self.assertEqual(first.window_title, "Tab 1")

        # Within TTL -> cache hit (no extra probe)
        second = cache.get(now_ms=1200)
        self.assertEqual(calls, 1)
        self.assertEqual(second.hwnd, 1)

        # Past TTL -> fresh probe
        third = cache.get(now_ms=1800)
        self.assertEqual(calls, 2)
        self.assertEqual(third.window_title, "Tab 2")

        # Explicit invalidation forces next read to probe
        cache.invalidate()
        fourth = cache.get(now_ms=1900)
        self.assertEqual(calls, 3)
        self.assertEqual(fourth.window_title, "Tab 3")

    def test_build_safe_url_blocks_dangerous_schemes(self) -> None:
        self.assertEqual(build_safe_url("openai.com"), "https://openai.com")
        self.assertEqual(
            build_safe_url("lo fi beats", search_engine="youtube"),
            "https://www.youtube.com/results?search_query=lo+fi+beats",
        )
        self.assertEqual(
            build_safe_url("weather kolkata"),
            "https://www.google.com/search?q=weather+kolkata",
        )
        for bad in ("file:///etc/passwd", "javascript:alert(1)", "data:text/html,hi", "ftp://host"):
            with self.assertRaises(ValueError):
                build_safe_url(bad)

    def test_batched_navigate_find_and_tab_shortcuts(self) -> None:
        hotkeys = []
        typed = []
        engine = BrowserTurboEngine(
            hotkey_fn=lambda keys: hotkeys.append(list(keys)),
            type_text_fn=lambda text: typed.append(text),
            step_delay_sec=0.0,
        )
        nav = engine.execute_batched_navigate("github.com", new_tab=True)
        self.assertTrue(nav.ok)
        self.assertEqual(nav.tier_used, "TIER_2_BATCH_SHORTCUT")
        self.assertEqual(hotkeys, [["ctrl", "t"], ["ctrl", "l"], ["enter"]])
        self.assertEqual(typed, ["https://github.com"])

        hotkeys.clear()
        typed.clear()
        find_res = engine.execute_find_in_page("Releases")
        self.assertTrue(find_res.ok)
        self.assertEqual(hotkeys, [["ctrl", "f"], ["enter"]])
        self.assertEqual(typed, ["Releases"])

        hotkeys.clear()
        tab_res = engine.execute_tab_shortcut("reopen_tab")
        self.assertTrue(tab_res.ok)
        self.assertEqual(hotkeys, [["ctrl", "shift", "t"]])

    def test_direct_url_tier1_preferred_when_open_url_fn_provided(self) -> None:
        opened = []
        engine = BrowserTurboEngine(
            hotkey_fn=lambda _: self.fail("Should not send hotkeys for Tier 1 direct launch"),
            type_text_fn=lambda _: self.fail("Should not type URL for Tier 1 direct launch"),
            open_url_fn=lambda u: opened.append(u),
            step_delay_sec=0.0,
        )
        res = engine.execute_batched_navigate("youtube.com", new_tab=True)
        self.assertTrue(res.ok)
        self.assertEqual(res.tier_used, "TIER_1_DIRECT_URL")
        self.assertEqual(opened, ["https://youtube.com"])

    def test_destructive_gate_uia_click_and_anti_stuck_fallback(self) -> None:
        self.assertTrue(is_destructive_ui_label("Delete account"))
        self.assertTrue(is_destructive_ui_label("Pay now"))
        self.assertFalse(is_destructive_ui_label("Play video"))

        btn = SimpleNamespace(name="Sign In", children=())
        uia = _FakeUiaEngine(inspect_ok=True, nodes=(btn,), invoke_ok=True)
        engine = BrowserTurboEngine(
            hotkey_fn=lambda _: None,
            type_text_fn=lambda _: None,
            uia_engine=uia,
            step_delay_sec=0.0,
        )

        # Destructive label blocked until confirmed=True
        blocked = engine.click_semantic_element("Delete file", confirmed=False)
        self.assertFalse(blocked.ok)
        self.assertTrue(blocked.needs_confirmation)
        self.assertEqual(blocked.error, "CONFIRMATION_REQUIRED")

        # Organic UIA click succeeds at Tier 3 with zero screenshots
        clicked = engine.click_semantic_element("Sign In")
        self.assertTrue(clicked.ok)
        self.assertEqual(clicked.tier_used, "TIER_3_UIA")
        self.assertEqual(uia.invoked, [(42, "Sign In", "invoke")])

        # Missing control triggers Tier 4 ACTIVE_WINDOW_CROP fallback
        missed = engine.click_semantic_element("Missing Button", retries_used=0)
        self.assertFalse(missed.ok)
        self.assertTrue(missed.fallback_needed)
        self.assertEqual(missed.fallback_mode, "ACTIVE_WINDOW_CROP")
        self.assertEqual(missed.retry_count, 1)

        # Strict 2-retry anti-stuck stop
        stopped = engine.click_semantic_element("Missing Button", retries_used=MAX_BROWSER_RETRIES)
        self.assertFalse(stopped.ok)
        self.assertFalse(stopped.fallback_needed)
        self.assertEqual(stopped.tier_used, "ANTI_STUCK_STOP")
        self.assertEqual(stopped.error, "MAX_RETRIES_EXCEEDED")


if __name__ == "__main__":
    unittest.main()
