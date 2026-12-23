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
- **Completed Waves:** Wave 1 (merged `main`); Wave 2A (merged `main` — PR #3); Wave 2B (branch `wave-2b-audio-soul-memory` — turn-boundary stale-transcript reset, AudioFX OEM DSP/release & API 31+ BT routing fallback/call-guard/teardown, ported `SpeechConfidenceFilter`, FGS crash/zombie guards, `MoodContagionEngine` SQLite persistence, SQLite WAL/SQL-cache/`onOpen` DDL hardening, deterministic JVM unit tests).
- **Next Active Wave:** Wave 3A (Keystore/Security & Reliability Hardening — move `android/app/jarvis-signing.keystore.base64` safely to GitHub Secrets).
- **Active Security / Build Deferrals:**
  - `android/app/jarvis-signing.keystore.base64` -> Wave 3A (move safely to GitHub Secrets).
  - `companion/jarvis_os_bridge.py` -> Wave 4A (lock/retire unauthenticated bridge).
  - 6 unwired PC Sky modules (`pc_live_voice_engine`, `pc_live_vision_streamer`, `pending_retry_queue`, `ptt_overlay`, `audio_shield`, `smart_clipboard`) -> Wave 4B (wire into production, DO NOT delete).
- **Locked Regression Guards:** `PcCapabilityRegistry` (113 PC capabilities), Wave 2A guards (`tryStripUnsupportedOptionalFieldOnReject()`, `buildGapAwareSessionOpener()`, `lastSpeechDetectedAtMs`, `IGNORE_SHORT_BACKCHANNEL`, `setFrameIntervalMs()`, `hasFlashHardware()`, `getLatestCachedFrameBase64()`, `abortedForIncomingCall`, `VocalMicroExpressionWindow`), Wave 2B guards (`SpeechConfidenceFilter`, `clearActivePartialTranscript()`, `shouldAttachSoftwareNoiseAndAgc()`, `shouldFallbackBluetoothToSpeaker()`, `isExternalPhoneCallActive()`, `applyOutcomeToAffectiveState()`, `lastStartFailureReason`).
- **Last Verified Build:** Gradle/Kotlin unit tests blocked locally (offline sandbox: AGP 8.7.2 transitive deps not cached offline; `compileSdk=35`, `targetSdk=35`, `minSdk=26`); strict static audit passed on all 13 touched/added Kotlin files (`net_braces=0 net_parens=0`); Python unittest: 109/110 passed (0 failures, 1 env-only DNS error in `test_ssrf_redirect_to_private_ip_and_2mb_cap`).
