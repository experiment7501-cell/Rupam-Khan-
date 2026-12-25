# JARVIS ENGINEERING CONSTITUTION (MANDATORY FOR EVERY THREAD)

## 1. PROJECT IDENTITY & NON-NEGOTIABLE PARITY
- **Architecture:** Hybrid Native Android (`android/`, Kotlin + Jetpack Compose + Accessibility + Live Voice/Vision) + Windows PC Daemon (`pc_daemon/`, `pc_daemon/sky/`, `pc_daemon/studio/`, Python).
- **Zero Feature Loss:** Preserve all **114 Android** and **113 Windows PC** capabilities. Never delete an unwired feature scheduled for a later Wave—wire it when its Wave arrives.

## 2. THE 7 UNBREAKABLE LAWS (ZERO EXCEPTIONS)

### Law 1 — ZERO MOCK, ZERO FAKE, ZERO DUMMY, ZERO PLACEHOLDER
- NEVER fabricate fallback numbers, strings, or content (e.g., fake KPIs, dummy PDF/PPTX text, hardcoded screen coordinates). Omit empty optional blocks cleanly or fail honestly.
- NEVER report `ok = true`, `VERIFIED_SUCCESS`, or `"Done"` before verifying the actual OS, UI, file, or API outcome.
- NEVER leave `TODO`, `NotImplemented`, no-op `return true/false` stubs, or fake/mock-only tests that pass even when real production code is broken.
- NEVER emit `PASSED` if test/CI output is missing, corrupt, or skipped.

### Law 2 — ZERO PATCHES (ROOT-CAUSE ONLY)
- Never wrap broken logic with band-aid patches or duplicate split-brain paths. Fix the root cause and maintain one clean source of truth.
- NEVER swallow real errors with empty `catch {}`, `except Exception: pass`, or silent fallbacks that hide crashes/firewalls/missing files.

### Law 3 — END-TO-END WIRING (NO 0-CALLER GHOSTS)
- A feature or fix is INCOMPLETE until repo-wide grep proves real runtime callers in `android/app/src/main` or `pc_daemon/jarvis_pc_daemon.py` (button/voice -> real execution -> verified result).
- Before deleting ANY file, dependency, or symbol, grep across the ENTIRE repo (`src/main`, `src/test`, `src/androidTest`, `res/`, `proguard-rules.pro`, `AndroidManifest.xml`, `build.gradle*`, `settings.gradle*`, `gradle/`, `pc_daemon/`, `.github/workflows/`).

### Law 4 — STRICT WAVE SCOPE LOCK
- Edit ONLY files belonging to the active Wave or explicitly requested task.
- If you discover a bug outside the active Wave, DO NOT silently edit it—report it under "Out-of-Scope Findings" so it is scheduled cleanly.

### Law 5 — SECURITY, PRIVACY & RESOURCE SAFETY
- NEVER store API keys, tokens, or vault backups in plaintext; NEVER commit signing keystores or secrets.
- NEVER leak raw `throwable.message`, stack traces, or secrets into production UI toasts, spoken output, or logs.
- NEVER edit password fields (`node.isPassword`), bypass Privacy Firewall / banking guards, or match contact/memory names via loose substring containment (`"Ram"` matching `"Ramesh"`).
- NEVER block Main/suspend threads with `Thread.sleep` or synchronous `.commit()`, never load multi-MB media into RAM Base64 strings, and always recycle pre-API 34 `AccessibilityNodeInfo` / release camera & socket resources cleanly.

### Law 6 — REAL-LIFE VOICE & MULTILINGUAL PARITY
- All safety gates, confirmations, negations, and voice controls must handle **English, Hindi, Hinglish, and Bengali**.
- Negation ALWAYS overrides confirmation (e.g., `"haan mat bhejo"`, `"okay no cancel"` = CANCEL).
- Never drop valid short confirmations (`"haan"`, `"ok"`, `"yes"`) and never use wall-clock `System.currentTimeMillis()` for elapsed call/timer durations.

### Law 7 — ANTI-CHEATING VERIFICATION & HONESTY GATE
- NEVER delete, skip, ignore, or weaken a real test to force a green build.
- Every repaired bug MUST be locked with a real behavior/contract test (testing real production logic, not mocks) so it can never silently regress.
- Before claiming completion, run relevant checks honestly:
  - Android: `cd android && ./gradlew assembleDebug compileReleaseKotlin testDebugUnitTest compileDebugAndroidTestKotlin`
  - Python: `python3 -m pytest pc_daemon/tests`
  - Workflows (if edited): YAML syntax validation.
- NEVER claim a check passed if it was skipped or failed—report exact pass/fail/skip counts.
- ALWAYS print `git status` and `git diff --stat`, then **STOP AND ASK FOR EXPLICIT APPROVAL** before `git commit` or `git push`.

## 3. MANDATORY SELF-UPDATING HANDOFF LEDGER
**Rule:** At the end of EVERY completed Wave/Micro-Wave (after verification passes and BEFORE asking for commit approval), update ONLY the `## LIVE PROJECT STATE` section below. Keep it strictly under 20 lines—concise, factual, zero verbose history—so every new thread starts with 100% accurate memory and minimal token cost.

## LIVE PROJECT STATE
- **Forensic Audit:** 35/35 batches complete (479 files audited).
- **Completed Waves:** Wave 1 (`main`); Wave 2A–5A (PR #3–#8); Wave 5B-1 (PR #9, CI flake fix PR #10); Wave 5B-2 (PR #11); Wave 5C-1 (branch `wave-5c1-pc-polish-installer-rebrand` — 1-click PS 5.1 7-bit ASCII installer w/ complete `$DaemonFiles`, `Invoke-NativeSafe`, `WindowsApps` filter, 3x download retry, `irm`-safe `-EncodedCommand` UAC `Private,Public,Domain`+`LocalSubnet` firewall, zero Tailscale, interactive `PT15S` auto-start w/ no 72h limit & `--boot-delay 15` fallback, `-ResetPair`, live TCP `47822` + `pairing_config.json` health check & live QR popup; `sky/tray_and_theme.py` auto Windows Light/Dark theme, `ui_preferences.json`, single-Tk-thread QR `Toplevel`, `pystray` tray, non-destructive Chrome CDP launcher; `floating_overlay.py` Glass Pill approval/stopped states + `DurableJobEngine` callbacks; `kill_switch.py`+`hotkey_hub.py` 64-bit ctypes, strong refs, lock-free `SimpleQueue`, `WM_POWERBROADCAST`, `VK_LCONTROL`/`VK_RCONTROL`+`VK_SPACE` tap/hold Walkie-Talkie, `400ms` double-`Esc`, active-job `4px/150ms` top-left dwell; `pythonw` early stream guard + `logs/daemon.log`; `Jovin` PC persona w/ Rupam Khan creator separation + `README.md`/SVG rebrand; 70-file SHA-256 mirror parity).
- **Next Active Wave:** Wave 5C-2 (Android Micro-Pill, Developer Vault Sync, Power-Button Assistant, Smart Slot-Filling & Android `Jovin` Rebrand) → Wave 5C-3 (Final Whole-Repo Forensic Audit).
- **Active Security / Build Deferrals:**
  - GitHub Secrets for release signing: `JARVIS_KEYSTORE_BASE64`, `JARVIS_KEYSTORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`.
  - Pre-existing offline sandbox failures: `test_wave_c_parity_and_ssrf.py::test_ssrf_redirect_to_private_ip_and_2mb_cap` (baseline `socket.gaierror` due to default-arg `resolver_fn` binding in `browser_research.py` + no DNS); no `pwsh` on Linux VM (PowerShell validated via static Python ASCII/structure tests).
- **Locked Regression Guards:** 114 Android + 113 PC capabilities preserved; Wave 2A–5B-2 guards intact; Wave 5C-1 guard (`test_wave5c1_pc_polish_and_installer.py`, 8/8 tests including 3-way parity).
- **Last Verified Build:** `py_compile` ALL PC `.py` **PASSED**; 3-way parity & 70-file SHA-256 mirror **100% PASSED**; `python3 -m pytest pc_daemon/tests -q`: **169 passed, 1 pre-existing failed** (baseline: 161 passed, 1 failed). Android source untouched in Wave 5C-1.
