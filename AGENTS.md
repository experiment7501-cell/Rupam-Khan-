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
- **Completed Waves:** Wave 1 (`main`); Wave 2A (PR #3); Wave 2B (PR #4); Wave 3A (PR #5); Wave 4A (PR #6); Wave 4B (PR #7); Wave 5A (PR #8); Wave 5B-1 (branch `wave-5b1-pc-agentic-engine` — `desktop_guards.py` unified PMv2 DPI bootstrap, 64-bit `INPUT`/`MOUSEEVENTF_VIRTUALDESK` `SendInput`, fail-closed UIPI `TokenElevation`+RID+`ERROR_ACCESS_DENIED`, `DesktopSecurityStateProbe` locked/UAC, `IsHungAppWindow`, safe Win32 `is_process_alive_safe`, `wait_until`; UIA 4 P0 fixes + COM MTA worker + `IUIAutomation2` 2s/5s timeouts + `CacheRequest` + `WINDOW_HUNG` + `"[REDACTED_PASSWORD]"` masking; `cdp_browser_engine.py` Chrome 136+/144+ read-only `DevToolsActivePort` direct-WS persistent loopback attach + managed profile fallback + SPA-safe `fill_element`/quad click; `winrt_ocr_backend.py` PowerShell 5.1 `CREATE_NO_WINDOW` temp-file UTF-8 JSON + `MaxImageDimension` back-projection; `execution_ladder.py` 4-tier ladder + stuck-loop escalation + safety gate; `durable_job_engine.py` SQLite WAL `BEGIN IMMEDIATE` `job_id` + restart recovery + process-tree kill switch; `procedural_memory.py`; `conditional_watchers.py` Defender retry + download inspector; WS disconnect survival decoupled from `session_tasks`; `DeadManSwitchMonitor.check_timeout()` watchdog; fake-success handlers fixed in `window_desktop.py`/`app_lifecycle.py`/`communication_mail.py`; 20/20 asset mirrors synced).
- **Next Active Wave:** Wave 5B-2 (40% Android Agentic Engine & Android 15/16 Survival), then Wave 5C (`Jarvis` → `Jovin` rebrand & keystore).
- **Active Security / Build Deferrals:**
  - GitHub Secrets for release signing: `JARVIS_KEYSTORE_BASE64`, `JARVIS_KEYSTORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`.
  - Offline sandbox lacks cached `org.robolectric:nativeruntime-dist-compat:1.0.16` (Gradle unit-test execution blocked offline; compilation passes).
- **Locked Regression Guards:** 114 Android + 113 PC capabilities preserved; Wave 2A–5A guards intact; Wave 5B-1 guard (`test_wave5b1_pc_agentic_engine.py`, 22 tests).
- **Last Verified Build:** Python 3.12.16: `py_compile` PASSED, `unittest` **160/161 passed** (0 failures, 1 pre-existing offline DNS error in `test_ssrf_redirect_to_private_ip_and_2mb_cap`), `test_08_pc_daemon_mirror_parity_is_exact` **PASSED** (100% SHA-256 exact). Android Kotlin/Gradle untouched in Wave 5B-1.
