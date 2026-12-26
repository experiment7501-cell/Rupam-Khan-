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
- **Completed Waves:** Wave 1 (`main`); Wave 2A–5A (PR #3–#8); Wave 5B-1 (PR #9, PR #10); Wave 5B-2 (PR #11); Wave 5C-1 (PR #12); Wave 5C-2 (branch `wave-5c2-android-agent-audio-ui-rebrand` — Option B `TYPE_BUILTIN_SPEAKER` + earpiece anti-revert + Android 15+ AudioFocus + 200ms buffer + `OfflineEyesFreeTts` + haptics; model-gated `enableAffectiveDialog=true`, `300ms`/`1100ms` VAD, `2.5s` heartbeat, `toolCallCancellation` -> `AgentSteeringMailbox`; dead/invalid model purge, `gemini-helium` ranking, 24h `404` quarantine, grounding cache, zero-jargon errors; full Module 4 Universal Agent: `<queries>`+`SET_ALARM`, `FLAG_ACTIVITY_NEW_TASK` Tier-1 intents, BAL-safe `VoiceInteractionSession`/foreground/PI launch, tightened app match (`660`/`90`), semantic-first `smartTapElement` (`node.refresh()`, `<=4` ancestors, `>85%` backdrop reject, `onCancelled` pause), genuine IME threshold + silent `ACTION_SET_TEXT`/replace-before-paste w/ clipboard restore + `ACTION_IME_ENTER`, scroll container scoring + volatile-timestamp-safe fingerprint, `AgentSteeringMailbox` w/ confirmation precedence, call/lock halt, `12`-step/`60s` budget, 4-way recovery, `VisionSoM` null-safe `HardwareBuffer` + exact pixel bounds, slot-filling + fare/recipient pre-commit; `SYSTEM` theme default; `JovinMicroPill`, Home Guided Setup Card, live Dev Vault w/ `YouTube Auto-Ad-Skip` preserved, 2-way PC sync, `Jovin` rebrand + Rupam Khan creator lock, 38 unused `assets/public/` deleted).
- **Next Active Wave:** Wave 5C-3 (Final Whole-Repository Forensic Audit & Release `Jovin` APK).
- **Active Security / Build Deferrals:**
  - GitHub Secrets for release signing: `JARVIS_KEYSTORE_BASE64`, `JARVIS_KEYSTORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`.
  - Pre-existing PC offline sandbox failure: `test_wave_c_parity_and_ssrf.py::test_ssrf_redirect_to_private_ip_and_2mb_cap`; no `pwsh` on Linux VM.
  - `:app:lintDebug` skipped in this VM pass (Debug/Release Kotlin + full Robolectric suite verified).
- **Locked Regression Guards:** 114 Android + 113 PC capabilities preserved; Wave 2A–5C-1 guards intact; Wave 5C-2 guard (`Wave5c2AndroidPolishAndReliabilityTest.kt`, 9/9 tests).
- **Last Verified Build:** Android `:app:compileDebugKotlin` **PASSED**, `:app:compileReleaseKotlin` **PASSED**, `:app:testDebugUnitTest --max-workers=1`: **425 passed, 0 failed, 0 skipped** across 66 suites (baseline: 416 passed, 0 failed across 65 suites). PC/workflows/README/companion untouched.
