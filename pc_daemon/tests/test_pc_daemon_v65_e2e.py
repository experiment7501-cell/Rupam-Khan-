"""JARVIS V7 Executive Studio Pack — Windows CI E2E & Mirror Parity Suite.

Covers Executive Studio (#115..#119: 4-Theme 7-Layout PPTX + Overflow Auto-Split +
Stateful v1->v2 Edit, 100% Live-Formula Excel, Offline Batch Document Converter,
Pillow PNG Preview Renderer), AST Zero-Stub Audit, Rupam-Khan- Installer Lock,
Verification that purged PC Vault (#109..#114) & #120 are cleanly absent,
Mirror Asset Parity (CRLF-safe on Windows git), and WinError-32-safe handle cleanup.
"""

from __future__ import annotations

import ast
import base64
import csv
import gc
import io
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

PC_DAEMON_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PC_DAEMON_DIR.parent
ANDROID_ASSET_MIRROR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"
CANONICAL_BASE_URL = "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"

if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

import openpyxl
from PIL import Image
from pptx import Presentation

from handlers import CAPABILITY_SPECS, ExecutionContext, dispatch_capability
from studio import doc_converter, excel_engine, pptx_engine, preview_renderer


class TestPcDaemonV65SentinelStudio(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = Path(tempfile.mkdtemp(prefix="jarvis_v7_studio_ci_"))
        self.studio_dir = self.temp_dir / "studio_root"
        self.studio_dir.mkdir(parents=True, exist_ok=True)

    def tearDown(self) -> None:
        gc.collect()
        shutil.rmtree(self.temp_dir, ignore_errors=True)

    # ------------------------------------------------------------------
    # Executive Studio PPTX (4 themes + overflow + v1->v2 edit),
    # Live-Formula Excel, Offline Doc Converter & Pillow PNG Previews
    # ------------------------------------------------------------------
    def test_01_executive_studio_pptx_overflow_stateful_edit_excel_live_formulas_and_converter(self) -> None:
        # 1. PPTX generation with Terracotta Clay default + 11 bullets (triggers overflow auto-split!)
        res = pptx_engine.generate_executive_presentation(
            output_dir=self.studio_dir,
            title="AI Roadmap 2026",
            subtitle="Executive Strategy Brief",
            theme="terracotta_clay",
            slides=[
                {"layout": "hero_title", "title": "AI Roadmap 2026", "subtitle": "Executive Strategy Brief"},
                {
                    "title": "Executive Summary",
                    "layout": "kpi_stat_cards",
                    "metrics": [
                        {"label": "ARR", "value": "₹18.4 Cr", "delta": "+42% YoY"},
                        {"label": "NPS", "value": "74", "delta": "Top decile"},
                    ],
                },
                {
                    "title": "Deep Architectural Milestones",
                    "layout": "key_takeaways",
                    "bullets": [f"Milestone detail #{i} with concise strategic context" for i in range(1, 12)],
                },
                {
                    "title": "Revenue Growth",
                    "layout": "native_chart",
                    "chart_type": "line",
                    "categories": ["Q1", "Q2", "Q3", "Q4"],
                    "series": [{"name": "Growth", "values": [22, 34, 48, 66]}],
                },
            ],
        )
        pptx_path = Path(res["pptx_path"])
        self.assertTrue(pptx_path.exists())
        self.assertGreaterEqual(res["overflow_splits_applied"], 1)
        prs_v1 = Presentation(str(pptx_path))
        # Hero + KPI + 2 split bullet slides (overflow split!) + chart slide = 5 slides
        self.assertEqual(len(prs_v1.slides), 5)

        previews = preview_renderer.render_deck_previews(
            slides=res["slides_rendered"],
            theme_key=res["theme"],
            version=res["version"],
            output_dir=self.studio_dir / "previews",
            deck_id=res["deck_id"],
        )
        self.assertEqual(len(previews), 5)
        for pv in previews:
            img_bytes = base64.b64decode(pv["png_base64"])
            with Image.open(io.BytesIO(img_bytes)) as im:
                self.assertEqual(im.format, "PNG")
                self.assertGreater(im.width, 300)

        # Stateful edit v1 -> v2 ("midnight_navy" theme + slide 4 switched to bar chart)
        edit_res = pptx_engine.edit_executive_presentation(
            output_dir=self.studio_dir,
            deck_id=res["deck_id"],
            edits={
                "theme": "midnight_navy",
                "replace_chart_type": {"slide_index": 4, "chart_type": "bar"},
            },
        )
        self.assertEqual(edit_res["version"], 2)
        self.assertEqual(edit_res["theme"], "midnight_navy")
        self.assertTrue(Path(edit_res["pptx_path"]).exists())

        # 2. Live-Formula Excel Workbook (ZERO hardcoded totals)
        xl_res = excel_engine.generate_executive_workbook(
            output_dir=self.studio_dir,
            title="Monthly Budget Q4",
            sheet_name="Summary",
            headers=["Category", "Amount", "Budget"],
            rows=[
                ["Cloud Infra", 42000, 45000],
                ["Security Audit", 28000, 25000],
                ["Team Offsite", 15000, 20000],
            ],
            chart_type="bar",
            currency_symbol="₹",
            category_summary_column=1,
        )
        wb = openpyxl.load_workbook(xl_res["xlsx_path"], data_only=False)
        try:
            ws = wb["Summary"]
            formulas = [
                str(cell.value)
                for row in ws.iter_rows()
                for cell in row
                if isinstance(cell.value, str) and cell.value.startswith("=")
            ]
            self.assertTrue(any(f.startswith("=SUM(") for f in formulas))
            self.assertTrue(any(f.startswith("=AVERAGE(") for f in formulas))
            self.assertTrue(any(f.startswith("=IF(") for f in formulas))
            self.assertTrue(any(f.startswith("=SUMIF(") for f in formulas))
            self.assertGreaterEqual(xl_res["live_formulas_count"], 6)
        finally:
            wb.close()

        xl_preview = preview_renderer.render_workbook_preview(
            title="Monthly Budget Q4",
            headers=["Category", "Amount", "Budget"],
            row_count=xl_res["row_count"],
            live_formulas_count=xl_res["live_formulas_count"],
            output_dir=self.studio_dir / "previews",
            workbook_id=xl_res["workbook_id"],
        )
        self.assertTrue(xl_preview["png_base64"])

        # 3. Offline Batch Document Converter (CSV <-> XLSX, MD/JSON/PNG/PPTX/XLSX -> PDF)
        csv_path = self.studio_dir / "ledger.csv"
        with csv_path.open("w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(["Item", "Cost"])
            w.writerow(["Hosting", 1200])
            w.writerow(["Domain", 900])

        conv_xlsx = doc_converter.batch_convert_documents([csv_path], "xlsx", output_dir=self.studio_dir)
        self.assertTrue(conv_xlsx["ok"])
        self.assertTrue(Path(conv_xlsx["outputs"][0]["output_path"]).exists())

        md_path = self.studio_dir / "memo.md"
        md_path.write_text("# Executive Memo\n- Zero cloud leak\n- Local Smart Guards\n", encoding="utf-8")
        json_path = self.studio_dir / "metrics.json"
        json_path.write_text(json.dumps({"users": 1200, "uptime": "99.98%"}), encoding="utf-8")
        png_path = self.studio_dir / "diagram.png"
        Image.new("RGB", (320, 200), (214, 87, 59)).save(png_path, format="PNG")

        conv_pdfs = doc_converter.batch_convert_documents(
            [md_path, json_path, png_path, pptx_path, Path(xl_res["xlsx_path"])],
            "pdf",
            output_dir=self.studio_dir,
        )
        self.assertTrue(conv_pdfs["ok"])
        self.assertEqual(len(conv_pdfs["outputs"]), 5)
        for out_item in conv_pdfs["outputs"]:
            p = Path(out_item["output_path"])
            self.assertTrue(p.exists())
            self.assertTrue(p.read_bytes().startswith(b"%PDF-"))

    # ------------------------------------------------------------------
    # Dispatch #115..#119, Vault/Sentinel Purge Verification, AST & Mirror Parity
    # ------------------------------------------------------------------
    def test_02_studio_handlers_115_to_119_vault_purged_ast_installer_and_mirror_parity(self) -> None:
        self.assertEqual(len(CAPABILITY_SPECS), 113)
        self.assertFalse((PC_DAEMON_DIR / "vault").exists(), "pc_daemon/vault/ must be purged")
        self.assertFalse((ANDROID_ASSET_MIRROR / "vault").exists(), "assets/pc_daemon/vault/ must be purged")

        ctx = ExecutionContext(workspace_root=self.temp_dir, dry_run_os_effects=True)

        # Verify purged PC Vault & Sentinel PC Alert handlers cleanly do not exist
        for purged_id in ("#109", "#110", "#111", "#112", "#113", "#114", "#120"):
            res = dispatch_capability(ctx, purged_id, {})
            self.assertFalse(res.ok)
            self.assertEqual(res.error, "CAPABILITY_NOT_FOUND")

        r_pptx = dispatch_capability(
            ctx,
            "#115",
            {"title": "CI Deck", "slides": [{"title": "Overview", "bullets": ["Point A", "Point B"]}]},
        )
        self.assertTrue(r_pptx.ok, r_pptx.message)

        r_edit = dispatch_capability(
            ctx,
            "#116",
            {"deck_id": r_pptx.data["deck_id"], "edits": {"theme": "clean_minimal"}},
        )
        self.assertTrue(r_edit.ok, r_edit.message)
        self.assertEqual(r_edit.data["version"], 2)

        r_xl = dispatch_capability(
            ctx,
            "#117",
            {"title": "CI Budget", "headers": ["Item", "Amount", "Budget"], "rows": [["Ops", 500, 600]]},
        )
        self.assertTrue(r_xl.ok, r_xl.message)

        r_conv = dispatch_capability(
            ctx,
            "#118",
            {"paths": [r_xl.data["xlsx_path"]], "target_format": "pdf"},
        )
        self.assertTrue(r_conv.ok, r_conv.message)

        r_pv = dispatch_capability(ctx, "#119", {"deck_id": r_pptx.data["deck_id"]})
        self.assertTrue(r_pv.ok, r_pv.message)
        self.assertTrue(r_pv.data["previews"][0]["png_base64"])

        # AST zero-stub audit across ALL studio/ modules + vault_studio_sentinel.py
        checked_files = (
            list((PC_DAEMON_DIR / "studio").glob("*.py"))
            + [PC_DAEMON_DIR / "handlers" / "vault_studio_sentinel.py"]
        )
        for pyf in checked_files:
            src = pyf.read_text(encoding="utf-8")
            self.assertNotIn("TODO", src)
            self.assertNotIn("NotImplementedError", src)
            self.assertNotIn("shell=True", src)
            ast.parse(src, filename=str(pyf))

        # Verify install_jarvis_pc.ps1 creates studio/, excludes purged vault/, & locks Rupam-Khan-
        ps1 = (PC_DAEMON_DIR / "install_jarvis_pc.ps1").read_text(encoding="utf-8")
        self.assertIn(CANONICAL_BASE_URL, ps1)
        self.assertNotIn("Jarvis-chat-bot-", ps1)
        self.assertNotIn("vercel.app", ps1)
        self.assertNotIn("vault/", ps1)
        for required in (
            "handlers/vault_studio_sentinel.py",
            "studio/pptx_engine.py",
            "studio/excel_engine.py",
            "studio/doc_converter.py",
            "studio/preview_renderer.py",
        ):
            self.assertIn(required, ps1)

        # Verify mirror parity across all assets (CRLF-safe on Windows git autocrlf checkouts)
        text_exts = {".py", ".ps1", ".txt", ".json", ".md"}
        for item in PC_DAEMON_DIR.rglob("*"):
            rel = item.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] in ("tests", "__pycache__") or "__pycache__" in rel.parts or item.suffix == ".pyc":
                continue
            if item.is_file():
                mirrored = ANDROID_ASSET_MIRROR / rel
                self.assertTrue(mirrored.exists(), f"Missing mirrored file: {rel}")
                src_bytes = item.read_bytes()
                dst_bytes = mirrored.read_bytes()
                if item.suffix.lower() in text_exts:
                    src_bytes = src_bytes.replace(b"\r\n", b"\n")
                    dst_bytes = dst_bytes.replace(b"\r\n", b"\n")
                self.assertEqual(src_bytes, dst_bytes, f"Mirror drift: {rel}")


if __name__ == "__main__":
    unittest.main()
