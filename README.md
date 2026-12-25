<p align="center">
  <a href="../../releases/latest/download/JARVIS-AI-Assistant-latest.apk">
    <img src="docs/assets/jarvis-hero-banner.svg" alt="Jovin — Universal Native Android &amp; Windows PC Agentic Companion created by Rupam Khan" width="100%" />
  </a>
</p>

<p align="center">
  <a href="../../releases/latest/download/JARVIS-AI-Assistant-latest.apk">
    <img src="docs/assets/jarvis-download-apk.svg" alt="Download Jovin for Android — Official Signed APK" width="668" />
  </a>
</p>

<p align="center">
  <a href="../../releases">
    <img src="docs/assets/jarvis-action-releases.svg" alt="Release Notes &amp; Builds" width="326" />
  </a>
  &nbsp;&nbsp;
  <a href="#windows-pc-companion-pc_daemon">
    <img src="docs/assets/jarvis-action-pc-setup.svg" alt="Windows PC Setup (1-Click)" width="326" />
  </a>
</p>

<p align="center">
  <sub>Created &amp; Engineered by <strong>Rupam Khan</strong> &nbsp;·&nbsp; Package: <code>com.jarvis.assistant</code> &nbsp;·&nbsp; Direct Signed Release</sub>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-V7.5.0-185A56?style=flat-square&amp;labelColor=131B1C" alt="Version V7.5.0" />
  <img src="https://img.shields.io/badge/Android-8.0%E2%80%9315%20%7C%2017%20Ready-21706B?style=flat-square&amp;labelColor=131B1C" alt="Android 8.0 to 15 and 17 ready" />
  <img src="https://img.shields.io/badge/Windows-10%20%2F%2011%20(pc__daemon)-C86F43?style=flat-square&amp;labelColor=131B1C" alt="Windows 10 and 11" />
  <img src="https://img.shields.io/badge/Stack-Kotlin%20%C2%B7%20Compose%20%C2%B7%20Python-2B4C49?style=flat-square&amp;labelColor=131B1C" alt="Kotlin, Jetpack Compose, Python" />
  <img src="https://img.shields.io/badge/Audio-24kHz%20Native%20Live-D15333?style=flat-square&amp;labelColor=131B1C" alt="24kHz Native Live Audio" />
  <img src="https://img.shields.io/badge/Security-E2EE%20%2B%20Privacy%20Shield-185A56?style=flat-square&amp;labelColor=131B1C" alt="E2EE and Local Privacy Shield" />
</p>

---

## What is Jovin?

**Jovin** is a **Universal Native Android & Windows PC Agentic Companion** created by **Rupam Khan**. Unlike passive chat apps that only answer inside a text box, Jovin lives seamlessly across your phone and desktop with real OS execution, adaptive screen and camera vision, natural **24kHz live voice**, and encrypted long-term memory.

Built from the ground up for real-world multilingual life — fluent across **English, Hindi, Hinglish, and Bengali** — Jovin responds like a sharp, honest real-human friend (never a robotic call-center PA), verifies every tool result before saying *"Done"*, and stops instantaneously the millisecond you double-tap `Esc` or park the mouse at the top-left corner during an active task.

---

## What Makes Jovin Truly Unique?

| Capability | Ordinary AI Chatbots | Jovin |
| :--- | :--- | :--- |
| **OS Execution** | Text-only suggestions inside one app | **114 Android capabilities**, **113 Windows PC capabilities**, and **18 Sky RPCs** |
| **4-Tier Execution Ladder** | Blind guesses or premature *"Done!"* replies | **Tier 0 (Native OS/CLI) → Tier 1 (UIA / CDP) → Tier 2 (Offline WinRT OCR) → Tier 3 (Vision SoM)** with honest verification and centralized safety gates |
| **Durable Jobs & Watchers** | Drops everything on disconnect or restart | **SQLite WAL Durable Jobs** (`job_submit`/`approve`/`resume`/`cancel`), **Procedural Memory**, and **Conditional Watchers** (download, file, process, window, page change) |
| **PC Glass Command Pill & Tray** | Cluttered floating windows that steal focus | **Top-Center Glass Command Pill** (auto Windows **Light/Dark** theme, non-activating `WS_EX_NOACTIVATE`, clickable Approve/Cancel/Stop) + **`pystray` System Tray** |
| **Safe `<1ms` Global Controls** | Hijacks `Space` or freezes games | **`Ctrl+Space`** dual-mode (**Tap = Hands-Free / Hold ≥300ms = Walkie-Talkie**), **Double-`Esc` (`≤400ms`)**, and **active-job-only Top-Left Mouse Corner (`≤4px`, `150ms` dwell)** |
| **1-Click Setup & Pairing** | Manual Python, firewall, and cloud relays | **Single PowerShell command**, live scannable **QR popup**, **15s interactive boot auto-start**, direct local **Wi-Fi / Mobile Hotspot** E2EE |
| **Privacy & Security** | Streams raw screens to cloud relays | Zero-Trust **Privacy Firewall**, offline **ML Kit / WinRT OCR**, `FLAG_SECURE` / `Win+L` / UAC pause, password field redaction, **DPAPI / Keystore** key vault |

---

## Windows PC Companion (`pc_daemon`)

### 1-Click Zero-Touch Install (Windows 10/11)

Paste this single command into **PowerShell** on any Windows 10/11 PC (Wi-Fi or Phone Mobile Hotspot — no cloud relay required):

```powershell
& ([scriptblock]::Create((irm 'https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon/install_jarvis_pc.ps1')))
```

What the installer does automatically:
1. Finds real **Python 3.10+** (filters out Microsoft Store `WindowsApps` stubs) or installs Python 3.12 automatically.
2. Stages, compiles (`py_compile`), and atomically swaps every runtime file with automatic rollback (`_backup_prev/`) and 3x download retries.
3. Creates/updates `.venv`, installs dependencies (`pystray`, `Pillow`, `qrcode`, etc.), and runs the 14-subsystem preflight check.
4. Configures **`LocalSubnet`** Windows Firewall rules across **`Private,Public,Domain`** profiles (works seamlessly on both Home Wi-Fi and Phone Mobile Hotspot!) with safe optional one-time UAC elevation.
5. Registers a **15-second boot-delay interactive auto-start** (`Jovin_PC_Daemon_AutoStart` with no 72-hour kill limit, falling back cleanly to Startup shortcut `--boot-delay 15` on restricted accounts — zero double-launch).
6. Starts `pythonw.exe` silently, verifies live **TCP port `47822`** health + valid `pairing_config.json` before reporting `[OK]`, creates the **`Jovin.lnk`** Desktop ON/OFF toggle, and displays a crisp high-contrast **Jovin Pairing QR Popup** (plus console QR & cert pin).

Useful installer flags: `-ShowQR` (re-open pairing QR), `-ResetPair` (generate fresh pairing token/cert while keeping `.venv` and vault), `-Repair`, `-NoElevate`, `-DryRun`.

### Everyday PC Controls & Presence
- **Top-Center Glass Command Pill:** Hidden and click-through when idle. Appears cleanly (without stealing focus from games/browsers/typing) to show **Listening**, **Speaking**, **Running: `<step>`**, **Approval Required** (1-click **Approve** / **Cancel**), or **Jovin • Stopped**, automatically adapting to **Windows Light or Dark Mode**.
- **System Tray Icon:** Crisp generated Jovin icon with live tooltip and menu for **Start / Pause Listening (`Ctrl+Space`)**, **Show Pairing QR Code**, **Open Chrome for Jovin Control (CDP)**, **Hotkey Settings** (customizable, persisted in `ui_preferences.json`), **Pause / Resume Jovin**, **Restart Daemon**, **Open Logs Folder**, and **Quit Jovin**.
- **Global Walkie-Talkie & Emergency Kill Switches (`<1ms` Win32 hooks):**
  - **`Ctrl + Space`:** Quick tap (`<300ms`) toggles Hands-Free listening; Press & Hold (`≥300ms`) activates Walkie-Talkie mode and sends immediately on release. Never hijacks bare `Space`!
  - **Double-Tap `Esc` (`≤400ms`):** Immediately cancels active autonomous jobs, aborts UI automation steps, silences voice playback, releases held modifiers, flashes **Jovin • Stopped**, and notifies Android. Single `Esc` passes through untouched.
  - **Top-Left Mouse Corner (`≤4px`, `150ms` dwell):** Strictly armed **only while an autonomous PC job is running** — zero false kills when clicking Back or File menus during normal work.

---

## Android Companion (`android/`)

- **Universal OODA Agent (Wave 5B-2):** Dynamic device discovery (`DynamicDeviceDirectory` via `PackageManager`/`Intent`/`ContactsContract`), BAL-safe API 34–36 app launching, multi-window tree pruning with password redaction (`[REDACTED_PASSWORD]`), clickable ancestor climbing, live `WindowMetrics` + insets, sensitive `ACTION_PASTE` + clipboard clearing, screenshot rate limiting (`≥1050ms`), mutating-tool dedup, and `END_OF_LIST` scroll detection.
- **Audio & Background Survival:** Unified Bluetooth/Audio routing (`BLE > SCO > USB > Wired > Speaker`) with `MODE_IN_COMMUNICATION` Call-AEC, silence primer, clean yield, foreground service `onTimeout` overrides (API 34–36+), and Android 17 `BG_AUDIO_HARDENING_BLOCKED` volume verification.
- **100% Overlay-Free on Android:** Runs silently using Tier 1 OS Intents, Tier 2 Accessibility actions, and Tier 3 Vision SoM fallback with `0 FPS` static suppression and offline ML Kit OCR + `FLAG_SECURE` Privacy Shield.
- **One-Soul Continuity & Multilingual Core:** Seamless English, Hindi, Hinglish, and Bengali parity with bounded **SQLite v23** local memory, **Warm Cotton & Sculpted 3D Clay** Jetpack Compose UI, and direct E2EE sync to your Windows PC.

---

## System Architecture & Zero-Trust Privacy Model

<p align="center">
  <img src="docs/assets/jarvis-architecture.svg" alt="Jovin — System Architecture and Zero-Trust Privacy Flow" width="100%" />
</p>

1. **BYOK Local Key Storage:** Your Gemini API key lives locally inside **Android Keystore (`EncryptedSharedPreferences`)** and **Windows DPAPI** — never baked into APKs or sent to developer servers.
2. **Direct Local E2EE Pairing:** Phone-to-PC communication runs over **TLS 1.3 WSS** with ECDSA P-256 certificate SPKI pinning and mutual HMAC-SHA256 challenge-response over local Wi-Fi or Phone Mobile Hotspot.
3. **Offline Privacy Shield (`0 FPS` Blackout):** ML Kit OCR, `FLAG_SECURE`, password-field redaction, and Windows secure-desktop (`Win+L` / UAC) probes immediately pause automation and frame capture on sensitive screens.
4. **In-Place Updates & Data Preservation:** Android release APKs share one signing identity with incrementing `versionCode`, and Windows updates preserve `%LOCALAPPDATA%\JarvisPcDaemon\.venv`, pairing config, DPAPI vault, and SQLite databases.

---

## Quick Start Guide (Under 2 Minutes)

### Android (3 Steps)
1. **Download & Install:** Tap [**Download Jovin for Android**](../../releases/latest/download/JARVIS-AI-Assistant-latest.apk) and install the APK.
2. **Add Your API Key:** Open **Settings → API Key**, tap **`Create Key`**, generate a Gemini key, paste it in, and tap **Save Key**.
3. **Enable Core Permissions:** Turn on **Battery Unrestricted**, **Exact Alarms**, and **Accessibility / Notification Access**.

### Windows PC Companion (2 Steps)
1. **Run the 1-Click Installer:** Paste the PowerShell command above on Windows 10/11 and press Enter.
2. **Scan the Live QR Code:** Scan the **Jovin Pairing QR Popup** from **Settings → Connect PC** on your phone (same Wi-Fi or Mobile Hotspot).

---

<details>
<summary><strong>Repository Structure</strong></summary>

<br />

| Path | Description |
| :--- | :--- |
| `android/` | Native Android app (`com.jarvis.assistant`, Kotlin, Jetpack Compose, **114 capabilities**, **18 Sky RPCs**, SQLite v23, Universal OODA Agent, BT/AEC audio, FGS survival) |
| `pc_daemon/` | Windows PC Companion (`pc_daemon`, **113 capabilities**, **18 Sky RPCs**, 4-Tier Execution Ladder, Chrome CDP, WinRT OCR, Durable WAL Jobs, Conditional Watchers, Glass Command Pill, System Tray, `<1ms` Win32 hooks, 1-Click PS 5.1 Installer) |
| `docs/assets/` | Inline SVG showcase visuals |
| `.github/workflows/` | Automated CI verification, Android builds, and Windows `pc_daemon` checks |

</details>

<details>
<summary><strong>Repository Metadata</strong></summary>

<br />

- **Creator:** Rupam Khan (`rupamkhan753` · `experiment7501-cell`)
- **Product:** Jovin — Universal Android & Windows PC Agentic Companion (`versionName 7.5.0`, `DAEMON_VERSION 7.5.0`)
- **Android Application ID:** `com.jarvis.assistant` (preserved for seamless in-place updates)
- **Windows Data Directory:** `%LOCALAPPDATA%\JarvisPcDaemon` (preserved for seamless upgrades)

</details>

---

<p align="center">
  <strong>Created &amp; Engineered by Rupam Khan</strong><br />
  <sub>Jovin &nbsp;·&nbsp; Universal Android &amp; Windows PC Agentic Companion &nbsp;·&nbsp; Built for Real-World Multilingual Life</sub>
</p>
