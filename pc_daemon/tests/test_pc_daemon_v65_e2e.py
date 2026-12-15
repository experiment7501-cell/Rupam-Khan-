"""JARVIS V6.5 Sentinel & Studio Pack — Windows CI E2E & Cryptographic Audit Suite.

Covers Pillar 3 (Military-Grade Streaming AES-256-GCM PC Vault + 2-of-2 Phone 2FA +
Decoy Vault + 2048-word BIP-39 24-word recovery + 5-Trigger Auto-Lock & RAM Zeroing),
Pillar 4 (4-Theme 7-Layout PPTX + Overflow Auto-Split + Stateful v1->v2 Edit,
100% Live-Formula Excel, Offline Batch Document Converter, Pillow PNG Preview Renderer),
#109..#120 Handler Dispatch + AST Zero-Stub Audit, Rupam-Khan- Installer Lock,
Mirror Asset Parity (CRLF-safe on Windows git), and WinError-32-safe handle cleanup.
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
import struct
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

from handlers import ExecutionContext, dispatch_capability, vault_studio_sentinel
from studio import doc_converter, excel_engine, pptx_engine, preview_renderer
from vault import bip39_recovery, crypto_vault, workspace_guard


class TestPcDaemonV65SentinelStudio(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = Path(tempfile.mkdtemp(prefix="jarvis_v65_ci_"))
        self.vault_dir = self.temp_dir / "vault_root"
        self.studio_dir = self.temp_dir / "studio_root"
        self.vault_dir.mkdir(parents=True, exist_ok=True)
        self.studio_dir.mkdir(parents=True, exist_ok=True)
        vault_studio_sentinel.lock_all_active_vaults("TEST_RESET")
        vault_studio_sentinel._VAULT_INSTANCES.clear()

    def tearDown(self) -> None:
        # Windows CI WinError 32 Guard: force lock, zero keys, close GC handles cleanly before rmtree
        try:
            vault_studio_sentinel.lock_all_active_vaults("TEST_TEARDOWN")
            vault_studio_sentinel._VAULT_INSTANCES.clear()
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

        # Multi-chunk (> 2.5 x 64 KiB) payload -> bucket padded to 256 KiB (4 chunks of 64 KiB)
        payload = os.urandom(64 * 1024 * 2 + 13_337)
        src.write_bytes(payload)

        with src.open("rb") as s_fh, enc.open("wb") as e_fh:
            fid = crypto_vault.encrypt_stream_to_jvault(key, s_fh, e_fh, len(payload))
        self.assertTrue(len(fid) >= 32)
        self.assertNotIn("salary", enc.name.lower())

        # Valid decrypt matches byte-for-byte
        with enc.open("rb") as e_fh, out.open("wb") as o_fh:
            dec_fid, dec_size = crypto_vault.decrypt_jvault_to_stream(key, e_fh, o_fh)
        self.assertEqual(dec_fid, fid)
        self.assertEqual(dec_size, len(payload))
        self.assertEqual(out.read_bytes(), payload)

        # Verify filename & bucket-size obfuscation inside JarvisCryptoVault
        vault = crypto_vault.JarvisCryptoVault(self.vault_dir / "obf_test")
        init_res = vault.initialize_vault(real_pin="718293")
        vault.unlock_with_split_key("718293", init_res["share_b_b64"])
        entry = vault.add_file(src, logical_name="salary_secret_2026.bin")
        blob_file = vault.blobs_dir / f"{entry['file_uuid']}.jvault"
        self.assertTrue(blob_file.exists())
        self.assertNotIn("salary", blob_file.name.lower())
        self.assertEqual(entry["padded_size"], 256 * 1024)
        vault.lock("TEST_CLEANUP")

        # Attack 1: 1-byte tamper in ciphertext body -> MUST raise InvalidTag
        tampered = self.temp_dir / "tampered.jvault"
        raw = bytearray(enc.read_bytes())
        raw[-20] ^= 0x55
        tampered.write_bytes(raw)
        with self.assertRaises(InvalidTag):
            with tampered.open("rb") as t_fh, (self.temp_dir / "bad1.bin").open("wb") as b_fh:
                crypto_vault.decrypt_jvault_to_stream(key, t_fh, b_fh)

        # Attack 2: Chunk-swap / reorder between chunk 0 and chunk 1 -> MUST raise InvalidTag (AAD binds index)
        reordered = self.temp_dir / "reordered.jvault"
        data = bytearray(enc.read_bytes())
        pos0 = crypto_vault.HEADER_STRUCT.size
        len0 = struct.unpack(">I", data[pos0 : pos0 + 4])[0]
        c0_end = pos0 + 4 + len0
        pos1 = c0_end
        len1 = struct.unpack(">I", data[pos1 : pos1 + 4])[0]
        c1_end = pos1 + 4 + len1
        chunk0 = bytes(data[pos0:c0_end])
        chunk1 = bytes(data[pos1:c1_end])
        reordered_bytes = bytes(data[:pos0]) + chunk1 + chunk0 + bytes(data[c1_end:])
        reordered.write_bytes(reordered_bytes)
        with self.assertRaises(InvalidTag):
            with reordered.open("rb") as r_fh, (self.temp_dir / "bad2.bin").open("wb") as b_fh:
                crypto_vault.decrypt_jvault_to_stream(key, r_fh, b_fh)

        # Attack 3: Truncated final chunk -> MUST raise InvalidTag (is_final AAD bound)
        truncated = self.temp_dir / "truncated.jvault"
        truncated.write_bytes(bytes(data[:c1_end]))
        with self.assertRaises((InvalidTag, ValueError)):
            with truncated.open("rb") as tr_fh, (self.temp_dir / "bad3.bin").open("wb") as b_fh:
                crypto_vault.decrypt_jvault_to_stream(key, tr_fh, b_fh)

    def test_02_real_bip39_2048_wordlist_checksum_and_split_2fa_decoy_autolock(self) -> None:
        # 1. Verify authentic 2048-word BIP-39 list and checksum validation
        self.assertGreaterEqual(bip39_recovery.get_bip39_wordlist_size(), 2048)

        vault = crypto_vault.JarvisCryptoVault(vault_root=self.vault_dir)
        guard = workspace_guard.VaultWorkspaceGuard(
            vault=vault,
            workspace_dir=self.vault_dir / "_transient_workspace",
            disconnect_grace_seconds=30,
            idle_timeout_minutes=10,
        )
        guard.prepare_hardened_workspace()

        init_res = vault.initialize_vault(real_pin="847291", decoy_pin="192837")
        share_b = init_res["share_b_b64"]
        mnemonic = init_res["recovery_mnemonic_24"]
        words = mnemonic.split()
        self.assertEqual(len(words), 24)
        self.assertTrue(bip39_recovery.validate_24_word_mnemonic(mnemonic))

        # Mutate last checksum word -> MUST fail validation
        wl = bip39_recovery._MNEMONIC.wordlist
        bad_mnemonic = mnemonic
        for candidate in wl:
            if candidate != words[-1]:
                attempt = " ".join(words[:-1] + [candidate])
                if not bip39_recovery.validate_24_word_mnemonic(attempt):
                    bad_mnemonic = attempt
                    break
        self.assertFalse(bip39_recovery.validate_24_word_mnemonic(bad_mnemonic))
        with self.assertRaises(ValueError):
            vault.recover_with_bip39(bad_mnemonic, "999888")

        # 2. Unlock Real Vault via 2-of-2 Phone Share B + Real PIN and add encrypted file
        st_real = vault.unlock_with_split_key(real_pin="847291", share_b_b64=share_b)
        self.assertTrue(st_real.unlocked)
        self.assertEqual(st_real.active_mode, "REAL")
        sample = self.temp_dir / "tax_return_2026.txt"
        sample.write_text("Top secret salary & tax records", encoding="utf-8")
        added = vault.add_file(sample)
        self.assertEqual(added["name"], "tax_return_2026.txt")
        self.assertEqual(len(vault.list_files()), 1)
        guard.lock_and_wipe_workspace("MANUAL")

        # 3. Decoy Vault: plausible isolated set — real encrypted records remain strictly invisible
        st_decoy = vault.unlock_decoy(decoy_pin="192837")
        self.assertTrue(st_decoy.unlocked)
        self.assertEqual(st_decoy.active_mode, "DECOY")
        self.assertEqual(len(vault.list_files()), 0)
        decoy_sample = self.temp_dir / "notes_grocery.txt"
        decoy_sample.write_text("Milk, Bread, Tea", encoding="utf-8")
        vault.add_file(decoy_sample)
        self.assertEqual(len(vault.list_files()), 1)
        guard.lock_and_wipe_workspace("MANUAL_DECOY")

        # 4. 5 Auto-Lock triggers & explicit RAM key zeroing
        # Trigger #1: Disconnect grace (30s)
        vault.unlock_with_split_key(real_pin="847291", share_b_b64=share_b)
        guard.record_pc_activity(now_ts=1000.0)
        guard.on_phone_disconnected(now_ts=1000.0)
        self.assertTrue(vault.is_unlocked())
        self.assertIsNone(guard.evaluate_timers(now_ts=1025.0))
        self.assertEqual(guard.evaluate_timers(now_ts=1031.0), "PHONE_DISCONNECT_GRACE_EXPIRED")
        self.assertFalse(vault.is_unlocked())
        self.assertIsNone(vault._active_kek)

        # Trigger #2: PC idle (10 min = 600s)
        vault.unlock_with_split_key(real_pin="847291", share_b_b64=share_b)
        guard.on_phone_connected()
        guard.record_pc_activity(now_ts=2000.0)
        self.assertIsNone(guard.evaluate_timers(now_ts=2590.0))
        self.assertEqual(guard.evaluate_timers(now_ts=2601.0), "PC_IDLE_TIMEOUT")
        self.assertFalse(vault.is_unlocked())

        # Triggers #3, #4, #5: Windows Lock (Win+L), Sleep (PBT_APMSUSPEND), Panic Lock
        for trig in (guard.on_windows_session_lock, guard.on_system_suspend, lambda: guard.on_panic_lock("PANIC_LOCK")):
            vault.unlock_with_split_key(real_pin="847291", share_b_b64=share_b)
            self.assertTrue(vault.is_unlocked())
            transient = guard.workspace_dir / "temp_preview.txt"
            transient.write_text("decrypted preview", encoding="utf-8")
            self.assertTrue(trig())
            self.assertFalse(vault.is_unlocked())
            self.assertFalse(transient.exists())

        # 5. Offline BIP-39 24-word recovery unlocks Real Vault & issues new Phone Share B
        rec = vault.recover_with_bip39(mnemonic, "556677")
        self.assertTrue(rec["ok"])
        self.assertEqual(rec["file_count"], 1)
        self.assertNotEqual(rec["new_share_b_b64"], share_b)
        files = vault.list_files()
        self.assertEqual(files[0]["name"], "tax_return_2026.txt")
        restored = self.temp_dir / "recovered_tax.txt"
        vault.extract_file(files[0]["file_uuid"], restored)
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
        md_path.write_text("# Executive Memo\n- Zero cloud leak\n- Local AES-256-GCM\n", encoding="utf-8")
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
    # Dispatch #109..#120, Zero-Stub AST Audit, Rupam-Khan- URL & Mirror Parity
    # ------------------------------------------------------------------
    def test_04_handlers_109_to_120_dispatch_ast_zero_stub_installer_and_mirror_parity(self) -> None:
        ctx = ExecutionContext(workspace_root=self.temp_dir, dry_run_os_effects=True)

        r_init = dispatch_capability(ctx, "#109", {"pin": "739184", "decoy_pin": "246810"})
        self.assertTrue(r_init.ok, r_init.message)
        share_b = r_init.data["share_b_b64"]
        mnemonic = r_init.data["recovery_mnemonic_24"]

        r_unlock = dispatch_capability(ctx, "#110", {"pin": "739184", "share_b_b64": share_b})
        self.assertTrue(r_unlock.ok, r_unlock.message)
        self.assertTrue(r_unlock.data["unlocked"])

        r_status_open = dispatch_capability(ctx, "#112", {})
        self.assertTrue(r_status_open.ok, r_status_open.message)
        self.assertTrue(r_status_open.data["unlocked"])
        self.assertEqual(r_status_open.data["mode"], "REAL")

        r_lock = dispatch_capability(ctx, "#111", {"reason": "CI_LOCK"})
        self.assertTrue(r_lock.ok, r_lock.message)
        self.assertFalse(r_lock.data["unlocked"])

        r_decoy = dispatch_capability(ctx, "#113", {"decoy_pin": "246810"})
        self.assertTrue(r_decoy.ok, r_decoy.message)
        self.assertTrue(r_decoy.data["unlocked"])
        self.assertEqual(r_decoy.data["mode"], "DECOY")

        r_rec = dispatch_capability(ctx, "#114", {"mnemonic": mnemonic, "new_pin": "654321"})
        self.assertTrue(r_rec.ok, r_rec.message)
        self.assertTrue(r_rec.data["new_share_b_b64"])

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

        r_alert = dispatch_capability(ctx, "#120", {"event_type": "SOS_SILENT", "battery_percent": 4})
        self.assertTrue(r_alert.ok, r_alert.message)
        self.assertIn("SOS_SILENT", r_alert.message)
        self.assertGreaterEqual(r_alert.data["vaults_locked"], 1)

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

        # Verify mirror parity across all 33 assets (CRLF-safe on Windows git autocrlf checkouts)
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
