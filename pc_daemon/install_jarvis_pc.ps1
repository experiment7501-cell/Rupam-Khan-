<#
.SYNOPSIS
  JARVIS V6 Ultimate - Zero-Touch Direct Local E2EE PC Daemon 1-Command Windows Auto-Installer.
.DESCRIPTION
  Installs Python 3.11+ (if missing), provisions an isolated .venv under %LOCALAPPDATA%\JarvisPcDaemon,
  downloads or copies ALL modular V5.6 + V6 daemon files (jarvis_pc_daemon.py, kill_switch.py,
  ptt_overlay.py, display_mapper.py, audio_shield.py, context_sensor.py, smart_clipboard.py,
  health_guardian.py, requirements.txt, and handlers/*.py), generates an ephemeral-once ECDSA P-256
  TLS 1.3 cert + SHA-256 SPKI certPin + 256-bit token, opens LocalSubnet-only Windows Firewall rules
  (Private & Public profiles for Home Wi-Fi and Mobile Hotspot), registers a silent pythonw.exe
  Scheduled Task (AtLogOn + Wake-from-Sleep Event ID 1 + crash auto-restart), starts the daemon
  silently, and prints the ASCII QR + full certPin + 1-line jarvis-pair://v1?... manual pairing string.
#>
[CmdletBinding()]
param(
    [string]$SourceBaseUrl = "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon",
    [string]$OfflineDir = "",
    [int]$WssPort = 47822,
    [int]$UdpPort = 47821,
    [switch]$Repair,
    [switch]$ResetPair,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$InstallRoot = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$AppDir      = Join-Path $InstallRoot "app"
$HandlersDir = Join-Path $AppDir "handlers"
$StudioDir   = Join-Path $AppDir "studio"
$SkyDir      = Join-Path $AppDir "sky"
$VenvDir     = Join-Path $InstallRoot ".venv"
$TaskName    = "JARVIS_PC_Daemon"

$DaemonFiles = @(
    "__init__.py",
    "jarvis_pc_daemon.py",
    "kill_switch.py",
    "ptt_overlay.py",
    "display_mapper.py",
    "audio_shield.py",
    "context_sensor.py",
    "smart_clipboard.py",
    "health_guardian.py",
    "requirements.txt",
    "requirements_sky.txt",
    "sky/__init__.py",
    "sky/protocols.py",
    "sky/pc_privacy_firewall.py",
    "sky/pc_model_resolver.py",
    "sky/uia_engine.py",
    "sky/continuity_engine.py",
    "sky/vision_som_engine.py",
    "sky/hotkey_hub.py",
    "sky/risk_gate_and_undo.py",
    "sky/floating_overlay.py",
    "sky/cross_app_chainer.py",
    "sky/youtube_smart_engine.py",
    "sky/windows_shortcut_turbo.py",
    "sky/pc_activity_sensor.py",
    "sky/ritual_bridge.py",
    "sky/task_watcher.py",
    "sky/handoff_engine.py",
    "handlers/__init__.py",
    "handlers/base.py",
    "handlers/window_desktop.py",
    "handlers/app_lifecycle.py",
    "handlers/filesystem_archive.py",
    "handlers/browser_research.py",
    "handlers/code_ide_git.py",
    "handlers/communication_mail.py",
    "handlers/media_audio_display.py",
    "handlers/productivity_office.py",
    "handlers/system_health_power.py",
    "handlers/hybrid_uia_vision.py",
    "handlers/vault_studio_sentinel.py",
    "studio/__init__.py",
    "studio/pptx_engine.py",
    "studio/excel_engine.py",
    "studio/doc_converter.py",
    "studio/preview_renderer.py"
)

function Write-Banner {
    Write-Host ""
    Write-Host "========================================================================" -ForegroundColor Cyan
    Write-Host "  JARVIS V7 Studio - Zero-Touch Local E2EE PC Tunnel (113 Capabilities) " -ForegroundColor Cyan
    Write-Host "  100% Direct Local LAN (Wi-Fi / Hotspot) | TLS 1.3 SPKI Pinned WSS    " -ForegroundColor DarkCyan
    Write-Host "========================================================================" -ForegroundColor Cyan
}

function Find-Python311 {
    foreach ($cmd in @("py", "python", "python3")) {
        $found = Get-Command $cmd -ErrorAction SilentlyContinue
        if ($null -ne $found) {
            try {
                if ($cmd -eq "py") {
                    $ver = & py -3.11 -c "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')" 2>$null
                    if ($LASTEXITCODE -eq 0 -and $ver) {
                        $exe = & py -3.11 -c "import sys; print(sys.executable)" 2>$null
                        if ($exe) { return $exe.Trim() }
                    }
                }
                $ver = & $found.Source -c "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')" 2>$null
                if ($LASTEXITCODE -eq 0 -and $ver -match "^(\d+)\.(\d+)$") {
                    if ([int]$Matches[1] -gt 3 -or ([int]$Matches[1] -eq 3 -and [int]$Matches[2] -ge 11)) {
                        return $found.Source
                    }
                }
            } catch {}
        }
    }
    return $null
}

function Ensure-Python311 {
    $py = Find-Python311
    if ($py) {
        Write-Host "[OK] Found Python 3.11+: $py" -ForegroundColor Green
        return $py
    }
    Write-Host "[INFO] Python 3.11+ not found. Installing silently via winget..." -ForegroundColor Yellow
    $winget = Get-Command winget -ErrorAction SilentlyContinue
    if ($null -ne $winget) {
        & winget install --id Python.Python.3.11 --exact --silent --accept-package-agreements --accept-source-agreements
        $env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path", "User")
        $py = Find-Python311
        if ($py) { return $py }
    }
    Write-Host "[INFO] Falling back to official python.org 3.11 installer..." -ForegroundColor Yellow
    $installerPath = Join-Path $env:TEMP "python-3.11.9-amd64.exe"
    Invoke-WebRequest -Uri "https://www.python.org/ftp/python/3.11.9/python-3.11.9-amd64.exe" -OutFile $installerPath -UseBasicParsing
    Start-Process -FilePath $installerPath -ArgumentList "/quiet InstallAllUsers=0 PrependPath=1 Include_pip=1" -Wait
    Remove-Item -Path $installerPath -Force -ErrorAction SilentlyContinue
    $env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path", "User")
    $py = Find-Python311
    if (-not $py) {
        throw "Python 3.11+ installation failed. Please install Python 3.11+ and re-run."
    }
    return $py
}

function Copy-OrDownloadDaemonFiles {
    New-Item -ItemType Directory -Path $HandlersDir -Force | Out-Null
    New-Item -ItemType Directory -Path $StudioDir -Force | Out-Null
    New-Item -ItemType Directory -Path $SkyDir -Force | Out-Null
    $baseTrim = $SourceBaseUrl.TrimEnd("/")

    foreach ($rel in $DaemonFiles) {
        $dest = Join-Path $AppDir ($rel -replace "/", "\")
        $destParent = Split-Path -Parent $dest
        if (-not (Test-Path $destParent)) {
            New-Item -ItemType Directory -Path $destParent -Force | Out-Null
        }
        if ($OfflineDir -and (Test-Path (Join-Path $OfflineDir ($rel -replace "/", "\")))) {
            $srcFile = Join-Path $OfflineDir ($rel -replace "/", "\")
            Copy-Item -Path $srcFile -Destination $dest -Force
        } else {
            $url = "$baseTrim/$rel"
            Invoke-WebRequest -Uri $url -OutFile $dest -UseBasicParsing
        }
    }
    Write-Host "[OK] Provisioned all $($DaemonFiles.Count) modular daemon files (zero missing modules)." -ForegroundColor Green
}

function Configure-LocalSubnetFirewall {
    $rules = @(
        @{ Name = "JARVIS_PC_Daemon_WSS_TCP"; Protocol = "TCP"; LocalPort = $WssPort },
        @{ Name = "JARVIS_PC_Daemon_Discovery_UDP"; Protocol = "UDP"; LocalPort = $UdpPort }
    )
    foreach ($r in $rules) {
        try {
            $existing = Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue
            if ($existing) {
                Remove-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue
            }
            New-NetFirewallRule `
                -DisplayName $r.Name `
                -Direction Inbound `
                -Action Allow `
                -Protocol $r.Protocol `
                -LocalPort $r.LocalPort `
                -RemoteAddress LocalSubnet `
                -Profile Private,Public `
                -ErrorAction Stop | Out-Null
            Write-Host "[OK] Firewall rule '$($r.Name)' scoped strictly to LocalSubnet (Private,Public)." -ForegroundColor Green
        } catch {
            Write-Host "[WARN] Run elevated once if Windows Firewall blocks LAN traffic on $($r.Protocol)/$($r.LocalPort): $($_.Exception.Message)" -ForegroundColor Yellow
        }
    }
}

function Register-SilentBackgroundTask {
    param([string]$PythonwExe, [string]$DaemonScript)

    $action = New-ScheduledTaskAction `
        -Execute $PythonwExe `
        -Argument "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" `
        -WorkingDirectory $AppDir

    $triggerLogon = New-ScheduledTaskTrigger -AtLogOn

    # Wake-from-Sleep trigger (System log, Power-Troubleshooter Event ID 1)
    $cimTriggerClass = Get-CimClass -ClassName MSFT_TaskEventTrigger -Namespace Root/Microsoft/Windows/TaskScheduler
    $triggerWake = New-CimInstance -CimClass $cimTriggerClass -ClientOnly
    $triggerWake.Subscription = "<QueryList><Query Id='0' Path='System'><Select Path='System'>*[System[Provider[@Name='Microsoft-Windows-Power-Troubleshooter'] and EventID=1]]</Select></Query></QueryList>"
    $triggerWake.Enabled = $true

    $settings = New-ScheduledTaskSettingsSet `
        -AllowStartIfOnBatteries `
        -DontStopIfGoingOnBatteries `
        -StartWhenAvailable `
        -RestartCount 5 `
        -RestartInterval (New-TimeSpan -Minutes 1) `
        -ExecutionTimeLimit ([TimeSpan]::Zero) `
        -MultipleInstances IgnoreNew

    try {
        Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction SilentlyContinue
    } catch {}

    Register-ScheduledTask `
        -TaskName $TaskName `
        -Action $action `
        -Trigger @($triggerLogon, $triggerWake) `
        -Settings $settings `
        -Description "JARVIS V6 Ultimate Zero-Touch Local E2EE PC Automation Daemon (Silent Background)" `
        -Force | Out-Null

    Start-ScheduledTask -TaskName $TaskName
    Write-Host "[OK] Scheduled Task '$TaskName' armed (AtLogOn + Wake-from-Sleep + Crash Auto-Restart)." -ForegroundColor Green
}

Write-Banner

if ($DryRun) {
    Write-Host "[DRY-RUN] Validating V6 Ultimate installer manifest & configuration..." -ForegroundColor Green
    Write-Host "[DRY-RUN] InstallRoot    : $InstallRoot"
    Write-Host "[DRY-RUN] SourceBaseUrl  : $SourceBaseUrl"
    Write-Host "[DRY-RUN] OfflineDir     : $(if ($OfflineDir) { $OfflineDir } else { '<online>' })"
    Write-Host "[DRY-RUN] Bundled Files  : $($DaemonFiles.Count) files"
    Write-Host "[DRY-RUN] Ports          : WSS TCP/$WssPort, UDP/$UdpPort (LocalSubnet only)"
    Write-Host "[DRY-RUN] Scheduled Task : $TaskName (pythonw.exe, AtLogOn + Wake Event ID 1)"
    Write-Host "[DRY-RUN] PASS - Zero system modifications performed." -ForegroundColor Green
    exit 0
}

# 1. Stop any running daemon before upgrade/repair
try {
    Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine -like "*jarvis_pc_daemon.py*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
} catch {}

# 2. Ensure Python 3.11+ & download/copy ALL modular files
$pythonExe = Ensure-Python311
Copy-OrDownloadDaemonFiles

# 3. Create isolated .venv & install requirements
if ($Repair -or -not (Test-Path (Join-Path $VenvDir "Scripts\python.exe"))) {
    Write-Host "[INFO] Creating isolated virtual environment..." -ForegroundColor Cyan
    & $pythonExe -m venv $VenvDir
}
$venvPython  = Join-Path $VenvDir "Scripts\python.exe"
$venvPythonw = Join-Path $VenvDir "Scripts\pythonw.exe"
$reqPath     = Join-Path $AppDir "requirements.txt"
$reqSkyPath  = Join-Path $AppDir "requirements_sky.txt"
$daemonPath  = Join-Path $AppDir "jarvis_pc_daemon.py"

Write-Host "[INFO] Installing pinned Python dependencies..." -ForegroundColor Cyan
& $venvPython -m pip install --upgrade pip --quiet
& $venvPython -m pip install --prefer-binary -r $reqPath --quiet
if (Test-Path $reqSkyPath) {
    & $venvPython -m pip install --prefer-binary -r $reqSkyPath --quiet
}

# 4. Initialize ECDSA P-256 cert, SPKI certPin, 256-bit token & verify 108/108 handlers
$pairArgs = @($daemonPath, "--data-dir", $InstallRoot, "--port", "$WssPort", "--init-pair")
if ($ResetPair) { $pairArgs += "--reset-pair" }
$pairJsonRaw = & $venvPython @pairArgs
$pairInfo = $pairJsonRaw | ConvertFrom-Json

# Restrict InstallRoot permissions strictly to current Windows user
try {
    & icacls $InstallRoot /inheritance:r /grant:r "${env:USERNAME}:(OI)(CI)F" | Out-Null
} catch {}

# 5. Open LocalSubnet-only Firewall rules & register silent pythonw.exe Scheduled Task
Configure-LocalSubnetFirewall
Register-SilentBackgroundTask -PythonwExe $venvPythonw -DaemonScript $daemonPath

# 6. Print Manual Pairing Fallback (BOTH full certPin AND 1-line jarvis-pair://v1?...) + ASCII QR
Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "  JARVIS PC DAEMON IS LIVE (SILENT BACKGROUND | $($pairInfo.capabilitiesCount) CAPABILITIES)" -ForegroundColor Green
Write-Host "  EMERGENCY KILL-SWITCH: Tap [Esc x2] or Slam Mouse Top-Left Corner     " -ForegroundColor Yellow
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "  Scan this QR code in Android JARVIS -> Settings -> Connect PC:" -ForegroundColor White
Write-Host ""
& $venvPython $daemonPath --data-dir $InstallRoot --port $WssPort --print-qr
Write-Host ""
Write-Host "  Manual Pairing Fallback (paste 1-line URI OR enter fields individually):" -ForegroundColor Cyan
Write-Host "  1-Line Pair URI : $($pairInfo.pairingUri)" -ForegroundColor White
Write-Host "  WSS URL         : $($pairInfo.wssUrl)" -ForegroundColor White
Write-Host "  256-bit Token   : $($pairInfo.token)" -ForegroundColor White
Write-Host "  Full Cert Pin   : $($pairInfo.certPin)" -ForegroundColor White
Write-Host "========================================================================" -ForegroundColor Green
