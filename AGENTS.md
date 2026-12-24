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
- **Completed Waves:** Wave 1 (`main`); Wave 2A (PR #3); Wave 2B (PR #4); Wave 3A (PR #5); Wave 4A (branch `wave-4a-pc-bridge-security` — shared `pc_daemon/bridge_security.py`, CSWSH `Origin` allowlist keeping missing `Origin` for native Android, constant-time auth + failure rate limiter + payload caps, eliminated `shell=True` in `companion/jarvis_os_bridge.py`, subprocess tree-kill + non-hanging pipe teardown + `CREATE_NO_WINDOW`, OS-independent Windows/POSIX path & archive guards `CVE-2026-3087`/`CVE-2025-4517`/ADS/UNC/reserved names, `[WinError 10054]` + worker-thread-safe shutdown signals, atomic JSON/bytes persistence with `WinError 5`/`32` retries, `SecretRedactingLogFilter`).
- **Next Active Wave:** Wave 4B (Wire & Harden the 6 Unwired PC Sky Modules).
- **Active Security / Build Deferrals:**
  - 6 unwired PC Sky modules (`pc_live_voice_engine`, `pc_live_vision_streamer`, `pending_retry_queue`, `ptt_overlay`, `audio_shield`, `smart_clipboard`) -> Wave 4B (wire, DO NOT delete).
  - GitHub Secrets for release signing: `JARVIS_KEYSTORE_BASE64`, `JARVIS_KEYSTORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`.
  - `JarvisSettingsStore` DataStore/sync-prefs API key hardware wrapping (non-blocking follow-up).
- **Locked Regression Guards:** `PcCapabilityRegistry` (113 PC capabilities), Wave 2A/2B/3A guards intact, Wave 4A guards (`bridge_security.py`: `is_trusted_local_origin`, `constant_time_token_equals`, `AuthFailureRateLimiter`, `redact_secrets`, `SecretRedactingLogFilter`, `run_subprocess_safe`, `drain_and_close_pipes_safe`, `validate_safe_path`, `validate_zip_member`, `validate_tar_member`, `install_win10054_exception_handler`, `install_safe_shutdown_signals`, `atomic_write_json`, `atomic_write_bytes`).
- **Last Verified Build:** Python 3.12.16 (`websockets 14.2`, `fastapi 0.163.2`, `uvicorn 0.54.0`, `cryptography 45.0.7`): `py_compile` PASSED (16/16); `test_wave4a_bridge_security.py` 16/16 passed; asset mirror synced (11/11); full suite **125/126 passed** (0 failures, 1 pre-existing offline DNS error in `test_ssrf_redirect_to_private_ip_and_2mb_cap`).

