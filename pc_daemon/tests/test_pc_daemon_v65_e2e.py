"""JARVIS V6.5 Sentinel & Studio Pack — Windows CI E2E & Cryptographic Audit Suite.

Covers Pillar 3 (Military-Grade Streaming AES-256-GCM PC Vault + 2-of-2 Phone 2FA +
Decoy Vault + 2048-word BIP-39 24-word recovery + 5-Trigger Auto-Lock & RAM Zeroing),
Pillar 4 (4-Theme 7-Layout PPTX + Overflow Auto-Split + Stateful v1->v2 Edit,
100% Live-Formula Excel, Offline Batch Document Converter, Pillow PNG Preview Renderer),
#109..#120 Handler Dispatch + AST Zero-Stub Audit, Rupam-Khan- Installer Lock,
Byte-for-Byte Asset Mirror Parity, and explicit Windows WinError-32-safe handle cleanup.
"""

from __future__ import annotations

import ast
import base64
import csv
import gc
import io
import json
import os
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

from cryptography.exceptions import InvalidTag
import openpyxl
from PIL import Image
from pptx import Presentation

import handlers
from handlers import ExecutionContext, dispatch_capability
from vault import bip39_recovery, crypto_vault, workspace_guard
from studio import doc_converter, excel_engine, pptx_engine, preview_renderer


class TestPcDaemonV65SentinelStudio(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = Path(tempfile.mkdtemp(prefix="jarvis_v65_ci_"))
        self.vault_dir = self.temp_dir / "vault_root"
        self.studio_dir = self.temp_dir / "studio_root"
        self.vault_dir.mkdir(parents=True, exist_ok=True)
        self.studio_dir.mkdir(parents=True, exist_ok=True)
        workspace_guard.VAULT_INSTANCE.force_lock("TEST_RESET")

    def tearDown(self) -> None:
        # Windows CI WinError 32 Guard: force lock, zero keys, close GC file handles cleanly before rmtree
        try:
            workspace_guard.VAULT_INSTANCE.force_lock("TEST_TEARDOWN")
        finally:
            gc.collect()
            shutil.rmtree(self.temp_dir, ignore_errors=True)

    # ------------------------------------------------------------------
    # Pillar 3: Streaming AES-256-GCM + Integrity + Obfuscation + BIP-39 + 5 Triggers
    # ------------------------------------------------------------------
    def test_01_streaming_aes_gcm_roundtrip_tamper_reorder_truncate_and_obfuscation(self) -> None:
        key = os.urandom(32)
        src = self.temp_dir / "confidential_salary_sheet.bin"
        out = self.temp_dir / "restored.bin"
        enc = self.temp_dir / "vault_obj.jvault"

        # Multi-chunk (> 2.5 x 64 KiB) payload to exercise multi-chunk AES-256-GCM framing
        payload = os.urandom(64 * 1024 * 2 + 13_337)
        src.write_bytes(payload)

        meta = crypto_vault.encrypt_file_streaming(src, enc, key, "secret_doc.pdf")
        self.assertEqual(meta["original_name"], "secret_doc.pdf")
        self.assertEqual(meta["original_size"], len(payload))
        self.assertTrue(meta["vault_filename"].endswith(".jvault"))
        self.assertNotIn("salary", enc.name.lower())

        # Valid decrypt matches byte-for-byte
        crypto_vault.decrypt_file_streaming(enc, out, key)
        self.assertEqual(out.read_bytes(), payload)

        # Attack 1: 1-byte tamper in ciphertext body -> MUST raise InvalidTag
        tampered = self.temp_dir / "tampered.jvault"
        raw = bytearray(enc.read_bytes())
        raw[-20] ^= 0x55
        tampered.write_bytes(raw)
        with self.assertRaises(InvalidTag):
            crypto_vault.decrypt_file_streaming(tampered, self.temp_dir / "bad1.bin", key)

        # Attack 2: Chunk-swap / reorder between chunk 0 and chunk 1 -> MUST raise InvalidTag (AAD binds index)
        reordered = self.temp_dir / "reordered.jvault"
        data = bytearray(enc.read_bytes())
        hdr_len = int.from_bytes(data[12:16], "big")
        pos0 = 16 + hdr_len
        len0 = int.from_bytes(data[pos0 : pos0 + 4], "big")
        c0_end = pos0 + 4 + len0
        pos1 = c0_end
        len1 = int.from_bytes(data[pos1 : pos1 + 4], "big")
        c1_end = pos1 + 4 + len1
        chunk0 = bytes(data[pos0:c0_end])
        chunk1 = bytes(data[pos1:c1_end])
        reordered_bytes = bytes(data[:pos0]) + chunk1 + chunk0 + bytes(data[c1_end:])
        reordered.write_bytes(reordered_bytes)
        with self.assertRaises(InvalidTag):
            crypto_vault.decrypt_file_streaming(reordered, self.temp_dir / "bad2.bin", key)

        # Attack 3: Truncated final chunk -> MUST raise InvalidTag (is_final AAD bound)
        truncated = self.temp_dir / "truncated.jvault"
        # Strip final chunk entirely, leaving earlier non-final chunks -> missing is_final=True
        truncated.write_bytes(bytes(data[:c1_end]))
        with self.assertRaises((InvalidTag, ValueError)):
            crypto_vault.decrypt_file_streaming(truncated, self.temp_dir / "bad3.bin", key)

    def test_02_real_bip39_2048_wordlist_checksum_and_split_2fa_decoy_autolock(self) -> None:
        # 1. Verify authentic 2048-word BIP-39 list and checksum validation
        self.assertGreaterEqual(len(bip39_recovery.load_wordlist()), 2048)

        mgr = workspace_guard.JarvisPcVaultManager(vault_root=self.vault_dir)
        init_res = mgr.init_vault(real_pin="847291", decoy_pin="192837", disconnect_grace_sec=30, idle_timeout_min=10)
        share_b = init_res["share_b_b64"]
        mnemonic = init_res["recovery_mnemonic_24"]
        words = mnemonic.split()
        self.assertEqual(len(words), 24)
        self.assertTrue(bip39_recovery.validate_mnemonic_checksum(mnemonic))

        # Mutate last checksum word -> MUST fail validation
        wl = bip39_recovery.load_wordlist()
        alt_word = wl[0] if words[-1] != wl[0] else wl[1]
        bad_mnemonic = " ".join(words[:-1] + [alt_word])
        self.assertFalse(bip39_recovery.validate_mnemonic_checksum(bad_mnemonic))
        with self.assertRaises(ValueError):
            mgr.recover_with_bip39(bad_mnemonic, "999888")

        # 2. Unlock Real Vault via 2-of-2 Phone Share B + Real PIN and add encrypted file
        unlock_real = mgr.unlock_with_split_2fa(pin="847291", share_b_b64=share_b)
        self.assertTrue(unlock_real["ok"])
        self.assertEqual(unlock_real["mode"], "REAL")
        sample = self.temp_dir / "tax_return_2026.txt"
        sample.write_text("Top secret salary & tax records", encoding="utf-8")
        added = mgr.add_file(sample, delete_source=False)
        self.assertEqual(added["mode"], "REAL")
        real_files = mgr.list_files()
        self.assertEqual(len(real_files), 1)
        mgr.force_lock("MANUAL")

        # 3. Decoy Vault: plausible isolated set — real encrypted records remain strictly invisible
        unlock_decoy = mgr.unlock_with_split_2fa(pin="192837", share_b_b64=share_b)
        self.assertTrue(unlock_decoy["ok"])
        self.assertEqual(unlock_decoy["mode"], "DECOY")
        decoy_files = mgr.list_files()
        self.assertEqual(len(decoy_files), 0)
        decoy_sample = self.temp_dir / "notes_grocery.txt"
        decoy_sample.write_text("Milk, Bread, Tea", encoding="utf-8")
        mgr.add_file(decoy_sample, delete_source=False)
        self.assertEqual(len(mgr.list_files()), 1)

        # 4. 5 Auto-Lock triggers & explicit RAM key zeroing
        # Disconnect grace (30s)
        mgr.on_phone_disconnected(now=1000.0)
        self.assertTrue(mgr.is_unlocked)
        self.assertFalse(mgr.tick_auto_lock(now=1025.0))
        self.assertTrue(mgr.tick_auto_lock(now=1031.0))
        self.assertFalse(mgr.is_unlocked)
        self.assertIsNone(mgr._active_kek)

        # PC idle (10 min = 600s)
        mgr.unlock_with_split_2fa(pin="847291", share_b_b64=share_b)
        mgr._last_activity_at = 2000.0
        self.assertFalse(mgr.tick_auto_lock(now=2590.0))
        self.assertTrue(mgr.tick_auto_lock(now=2601.0))

        # Windows Lock (Win+L) & Sleep (PBT_APMSUSPEND) & Panic Lock
        for trig in (mgr.on_windows_session_lock, mgr.on_system_suspend, lambda: mgr.force_lock("PANIC_LOCK")):
            mgr.unlock_with_split_2fa(pin="847291", share_b_b64=share_b)
            self.assertTrue(mgr.is_unlocked)
            trig()
            self.assertFalse(mgr.is_unlocked)

        # 5. Offline BIP-39 24-word recovery unlocks Real Vault & issues new Phone Share B
        rec = mgr.recover_with_bip39(mnemonic, "556677")
        self.assertTrue(rec["ok"])
        self.assertEqual(len(rec["files"]), 1)
        self.assertEqual(rec["files"][0]["original_name"], "tax_return_2026.txt")
        self.assertNotEqual(rec["new_share_b_b64"], share_b)
        # Re-open file with recovered key to confirm end-to-end cryptographic recovery
        restored = self.temp_dir / "recovered_tax.txt"
        mgr.open_file_copy(rec["files"][0]["file_id"], restored)
        self.assertEqual(restored.read_text(encoding="utf-8"), "Top secret salary & tax records")

        # Explicit RAM zeroing helper check
        buf = bytearray(b"sensitive_key_material_32_bytes!")
        crypto_vault.secure_zero_bytearray(buf)
        self.assertTrue(all(b == 0 for b in buf))

    # ------------------------------------------------------------------
    # Pillar 4: Executive Studio PPTX (4 themes + overflow + v1->v2 edit),
    # Live-Formula Excel, Offline Doc Converter & Pillow PNG Previews
    # ------------------------------------------------------------------
    def test_03_executive_studio_pptx_overflow_stateful_edit_excel_live_formulas_and_converter(self) -> None:
        # 1. PPTX generation with Terracotta Clay default + 11 bullets (triggers overflow auto-split!)
        res = pptx_engine.create_presentation(
            title="AI Roadmap 2026",
            subtitle="Executive Strategy Brief",
            theme="terracotta_clay",
            slides=[
                {
                    "title": "Executive Summary",
                    "layout": "kpi_cards",
                    "kpis": [("ARR", "₹18.4 Cr", "+42% YoY"), ("NPS", "74", "Top decile")],
                },
                {
                    "title": "Deep Architectural Milestones",
                    "layout": "bullet_list",
                    "bullets": [f"Milestone detail #{i} with concise strategic context" for i in range(1, 12)],
                },
                {
                    "title": "Revenue Growth",
                    "layout": "chart_slide",
                    "chart_type": "line",
                    "categories": ["Q1", "Q2", "Q3", "Q4"],
                    "values": [22, 34, 48, 66],
                },
            ],
            output_dir=self.studio_dir,
        )
        pptx_path = Path(res["pptx_path"])
        self.assertTrue(pptx_path.exists())
        prs_v1 = Presentation(str(pptx_path))
        # Cover + KPI + 2 split bullet slides (overflow split!) + chart slide = 5 slides
        self.assertEqual(len(prs_v1.slides), 5)
        self.assertEqual(len(res["previews"]), 5)
        for pv in res["previews"]:
            img_bytes = base64.b64decode(pv["png_base64"])
            with Image.open(io.BytesIO(img_bytes)) as im:
                self.assertEqual(im.format, "PNG")
                self.assertGreater(im.width, 300)

        # Stateful edit v1 -> v2 ("midnight_navy" theme + slide 5 switched to bar chart)
        edit_res = pptx_engine.edit_presentation(
            deck_id=res["deck_id"],
            edits={
                "theme": "midnight_navy",
                "slide_updates": [{"slide_index": 5, "layout": "chart_slide", "chart_type": "bar"}],
            },
        )
        self.assertEqual(edit_res["version"], 2)
        self.assertEqual(edit_res["theme"], "midnight_navy")
        self.assertTrue(Path(edit_res["pptx_path"]).exists())

        # 2. Live-Formula Excel Workbook (ZERO hardcoded totals)
        xl_res = excel_engine.create_excel_workbook(
            title="Monthly Budget Q4",
            headers=["Category", "Amount", "Budget"],
            rows=[
                ["Cloud Infra", 42000, 45000],
                ["Security Audit", 28000, 25000],
                ["Team Offsite", 15000, 20000],
            ],
            chart_type="bar",
            currency_symbol="₹",
            output_dir=self.studio_dir,
        )
        wb = openpyxl.load_workbook(xl_res["xlsx_path"], data_only=False)
        ws = wb["Summary"]
        formulas = [str(cell.value) for row in ws.iter_rows() for cell in row if isinstance(cell.value, str) and cell.value.startswith("=")]
        self.assertTrue(any(f.startswith("=SUM(") for f in formulas))
        self.assertTrue(any(f.startswith("=AVERAGE(") for f in formulas))
        self.assertTrue(any(f.startswith("=IF(") for f in formulas))
        self.assertTrue(any(f.startswith("=SUMIF(") for f in formulas))
        self.assertGreaterEqual(xl_res["live_formulas_count"], 6)
        self.assertTrue(xl_res["preview"]["png_base64"])
        wb.close()

        # 3. Offline Batch Document Converter (CSV <-> XLSX, MD/JSON/PNG/PPTX/XLSX -> PDF)
        csv_path = self.studio_dir / "ledger.csv"
        with csv_path.open("w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(["Item", "Cost"])
            w.writerow(["Hosting", 1200])
            w.writerow(["Domain", 900])

        conv_xlsx = doc_converter.batch_convert([str(csv_path)], "xlsx", output_dir=self.studio_dir)
        self.assertTrue(Path(conv_xlsx["outputs"][0]).exists())

        md_path = self.studio_dir / "memo.md"
        md_path.write_text("# Executive Memo\n- Zero cloud leak\n- Local AES-256-GCM\n", encoding="utf-8")
        json_path = self.studio_dir / "metrics.json"
        json_path.write_text(json.dumps({"users": 1200, "uptime": "99.98%"}), encoding="utf-8")
        png_path = self.studio_dir / "diagram.png"
        Image.new("RGB", (320, 200), (214, 87, 59)).save(png_path, format="PNG")

        conv_pdfs = doc_converter.batch_convert(
            [str(md_path), str(json_path), str(png_path), str(pptx_path), xl_res["xlsx_path"]],
            "pdf",
            output_dir=self.studio_dir,
        )
        self.assertEqual(len(conv_pdfs["outputs"]), 5)
        for out_pdf in conv_pdfs["outputs"]:
            p = Path(out_pdf)
            self.assertTrue(p.exists())
            self.assertTrue(p.read_bytes().startswith(b"%PDF-"))

    # ------------------------------------------------------------------
    # Dispatch #109..#120, Zero-Stub AST Audit, Rupam-Khan- URL & Mirror Parity
    # ------------------------------------------------------------------
    def test_04_handlers_109_to_120_dispatch_ast_zero_stub_installer_and_mirror_parity(self) -> None:
        ctx = ExecutionContext(workspace_root=self.temp_dir, dry_run_os_effects=True)
        workspace_guard.VAULT_INSTANCE = workspace_guard.JarvisPcVaultManager(vault_root=self.vault_dir)

        r_init = dispatch_capability(ctx, "#109", {"pin": "739184", "decoy_pin": "246810"})
        self.assertTrue(r_init.ok)
        share_b = r_init.data["share_b_b64"]
        mnemonic = r_init.data["recovery_mnemonic_24"]

        r_unlock = dispatch_capability(ctx, "#110", {"pin": "739184", "share_b_b64": share_b})
        self.assertTrue(r_unlock.ok)

        sample = self.temp_dir / "report.txt"
        sample.write_text("Q4 board notes", encoding="utf-8")
        r_add = dispatch_capability(ctx, "#111", {"source_path": str(sample), "delete_source": False})
        self.assertTrue(r_add.ok)

        r_list = dispatch_capability(ctx, "#112", {})
        self.assertTrue(r_list.ok)
        self.assertEqual(r_list.data["count"], 1)

        out_open = self.temp_dir / "decrypted_report.txt"
        r_open = dispatch_capability(ctx, "#112", {"file_id": r_add.data["file_id"], "output_path": str(out_open)})
        self.assertTrue(r_open.ok)
        self.assertEqual(out_open.read_text(encoding="utf-8"), "Q4 board notes")

        r_lock = dispatch_capability(ctx, "#113", {"reason": "CI_LOCK"})
        self.assertTrue(r_lock.ok)

        r_rec = dispatch_capability(ctx, "#114", {"mnemonic": mnemonic, "new_pin": "654321"})
        self.assertTrue(r_rec.ok)

        r_pptx = dispatch_capability(
            ctx,
            "#115",
            {"title": "CI Deck", "slides": [{"title": "Overview", "bullets": ["Point A", "Point B"]}]},
        )
        self.assertTrue(r_pptx.ok)

        r_edit = dispatch_capability(
            ctx,
            "#116",
            {"deck_id": r_pptx.data["deck_id"], "edits": {"theme": "clean_minimal"}},
        )
        self.assertTrue(r_edit.ok)
        self.assertEqual(r_edit.data["version"], 2)

        r_xl = dispatch_capability(
            ctx,
            "#117",
            {"title": "CI Budget", "headers": ["Item", "Amount", "Budget"], "rows": [["Ops", 500, 600]]},
        )
        self.assertTrue(r_xl.ok)

        r_conv = dispatch_capability(
            ctx,
            "#118",
            {"paths": [r_xl.data["xlsx_path"]], "target_format": "pdf"},
        )
        self.assertTrue(r_conv.ok)

        r_pv = dispatch_capability(ctx, "#119", {"path": r_pptx.data["pptx_path"], "slide_index": 1})
        self.assertTrue(r_pv.ok)
        self.assertTrue(r_pv.data["previews"][0]["png_base64"])

        r_alert = dispatch_capability(ctx, "#120", {"event_type": "SOS_SILENT", "battery_percent": 4})
        self.assertTrue(r_alert.ok)
        self.assertIn("SOS_SILENT", r_alert.output_summary)

        # AST zero-stub audit across ALL vault/ and studio/ modules + vault_studio_sentinel.py
        checked_files = (
            list((PC_DAEMON_DIR / "vault").glob("*.py"))
            + list((PC_DAEMON_DIR / "studio").glob("*.py"))
            + [PC_DAEMON_DIR / "handlers" / "vault_studio_sentinel.py"]
        )
        for pyf in checked_files:
            src = pyf.read_text(encoding="utf-8")
            self.assertNotIn("TODO", src)
            self.assertNotIn("NotImplementedError", src)
            self.assertNotIn("shell=True", src)
            ast.parse(src, filename=str(pyf))

        # Verify install_jarvis_pc.ps1 creates vault/ & studio/, lists all V6.5 files & locks Rupam-Khan-
        ps1 = (PC_DAEMON_DIR / "install_jarvis_pc.ps1").read_text(encoding="utf-8")
        self.assertIn(CANONICAL_BASE_URL, ps1)
        self.assertNotIn("Jarvis-chat-bot-", ps1)
        self.assertNotIn("vercel.app", ps1)
        for required in (
            "handlers/vault_studio_sentinel.py",
            "vault/crypto_vault.py",
            "vault/bip39_recovery.py",
            "vault/workspace_guard.py",
            "studio/pptx_engine.py",
            "studio/excel_engine.py",
            "studio/doc_converter.py",
            "studio/preview_renderer.py",
        ):
            self.assertIn(required, ps1)

        # Verify byte-for-byte mirror parity across all 33 assets
        for item in PC_DAEMON_DIR.rglob("*"):
            rel = item.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] in ("tests", "__pycache__") or "__pycache__" in rel.parts or item.suffix == ".pyc":
                continue
            if item.is_file():
                mirrored = ANDROID_ASSET_MIRROR / rel
                self.assertTrue(mirrored.exists(), f"Missing mirrored file: {rel}")
                self.assertEqual(item.read_bytes(), mirrored.read_bytes(), f"Mirror drift: {rel}")


if __name__ == "__main__":
    unittest.main()
