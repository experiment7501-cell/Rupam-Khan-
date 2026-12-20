"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — 14-Subsystem Preflight Health Check (`preflight_check.py`).

Run directly on Windows or headless CI:
    python -m pc_daemon.sky.preflight_check
    python -m pc_daemon.sky.preflight_check --ci-headless
"""

from __future__ import annotations

import argparse
import importlib
import json
import sys
from typing import Dict, List, Tuple


SUBSYSTEMS: Tuple[Tuple[str, str], ...] = (
    ("uia_engine", "pc_daemon.sky.uia_engine"),
    ("dpi_v2_mapper", "pc_daemon.display_mapper"),
    ("vision_som_engine", "pc_daemon.sky.vision_som_engine"),
    ("privacy_firewall", "pc_daemon.sky.pc_privacy_firewall"),
    ("undo_and_risk_gate", "pc_daemon.sky.risk_gate_and_undo"),
    ("youtube_smart_engine", "pc_daemon.sky.youtube_smart_engine"),
    ("shortcut_turbo", "pc_daemon.sky.windows_shortcut_turbo"),
    ("pc_activity_sensor", "pc_daemon.sky.pc_activity_sensor"),
    ("ritual_bridge", "pc_daemon.sky.ritual_bridge"),
    ("task_watcher", "pc_daemon.sky.task_watcher"),
    ("handoff_engine", "pc_daemon.sky.handoff_engine"),
    ("pc_live_voice_and_vision", "pc_daemon.sky.pc_live_voice_engine"),
    ("visual_spotlight_overlay", "pc_daemon.sky.floating_overlay"),
    ("dpapi_secure_key_vault", "pc_daemon.sky.secure_key_vault"),
)


def run_preflight(ci_headless: bool = False) -> Dict[str, object]:
    results: List[Dict[str, object]] = []
    ok_all = True
    for label, mod_name in SUBSYSTEMS:
        try:
            importlib.import_module(mod_name)
            results.append({"subsystem": label, "module": mod_name, "status": "PASS"})
        except Exception as exc:
            # Also try short import name when executed with cwd == pc_daemon/
            short = mod_name.removeprefix("pc_daemon.")
            try:
                importlib.import_module(short)
                results.append({"subsystem": label, "module": short, "status": "PASS"})
            except Exception as exc2:
                ok_all = False
                results.append(
                    {
                        "subsystem": label,
                        "module": mod_name,
                        "status": "FAIL",
                        "error": f"{exc}; {exc2}",
                    }
                )
    return {
        "ok": ok_all,
        "ci_headless": bool(ci_headless),
        "subsystems_checked": len(SUBSYSTEMS),
        "subsystems_passed": sum(1 for r in results if r["status"] == "PASS"),
        "results": results,
    }


def main(argv: List[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="JARVIS V7.5 Sky-Mode 14-Subsystem Preflight Check")
    parser.add_argument("--ci-headless", action="store_true", help="Headless CI mode (zero GUI/audio probe)")
    args = parser.parse_args(argv)
    report = run_preflight(ci_headless=args.ci_headless)
    print(json.dumps(report, indent=2))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
