<#
.SYNOPSIS
  JARVIS V7.5 Sky-Mode - Atomic Staged Windows Installer & Self-Updater (PS 5.1, 7-bit ASCII).
.DESCRIPTION
  Preserves canonical GitHub URL, stages files into _staging_update/, compiles with $SystemPython,
  backs up live files into _backup_prev/ with automatic rollback on failure, creates/updates both
  Startup auto-start and Desktop ON/OFF toggle shortcuts via [Environment]::GetFolderPath, and
  preserves .venv, pairing keys, DPAPI vault, pc_revision, outbox, and Wave 4.5 skill cache.
#>
[CmdletBinding()]
param(
    [string]$SourceBaseUrl = "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon",
    [string]$OfflineDir = "",
    [switch]$OfflineMode,
    [switch]$ShowQR,
    [switch]$ForceRepair,
    [int]$WssPort = 47822,
    [int]$UdpPort = 47821,
    [switch]$Repair,
    [switch]$ResetPair,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

if ($OfflineMode -and -not $OfflineDir) {
    $OfflineDir = Split-Path -Parent $MyInvocation.MyCommand.Path
}
if ($ForceRepair) {
    $Repair = $true
}

$InstallRoot = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$AppDir      = Join-Path $InstallRoot "app"
$StagingDir  = Join-Path $InstallRoot "_staging_update"
$BackupDir   = Join-Path $InstallRoot "_backup_prev"
$VenvDir     = Join-Path $InstallRoot ".venv"
$ReqHashFile = Join-Path $InstallRoot ".requirements_sha256"
$PidFile     = Join-Path $AppDir "jarvis_daemon.pid.json"
$StartupDir  = [Environment]::GetFolderPath("Startup")
$DesktopDir  = [Environment]::GetFolderPath("Desktop")
$StartupLnk  = Join-Path $StartupDir "JARVIS_PC_Daemon.lnk"
$DesktopLnk  = Join-Path $DesktopDir "JARVIS Sky-Mode.lnk"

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
    "pc_diagnostics.py",
    "bridge_security.py",
    "requirements.txt",
    "requirements_sky.txt",
    "toggle_jarvis_pc.ps1",
    "uninstall_jarvis_pc.ps1",
    "sky/__init__.py",
    "sky/protocols.py",
    "sky/active_window_cache.py",
    "sky/browser_turbo.py",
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
    "sky/pending_retry_queue.py",
    "sky/secure_key_vault.py",
    "sky/instance_guard.py",
    "sky/wasapi_duck_controller.py",
    "sky/voice_arbitrator.py",
    "sky/pc_live_vision_streamer.py",
    "sky/pc_live_voice_engine.py",
    "sky/sky_orchestrator.py",
    "sky/preflight_check.py",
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

function Find-SystemPython {
    foreach ($cmd in @("py", "python", "python3")) {
        $found = Get-Command $cmd -ErrorAction SilentlyContinue
        if ($null -ne $found) {
            try {
                if ($cmd -eq "py") {
                    $exe = & py -3 -c "import sys; print(sys.executable if sys.version_info >= (3,10) else '')" 2>$null
                    if ($LASTEXITCODE -eq 0 -and $exe -and $exe.Trim()) {
                        return $exe.Trim()
                    }
                }
                $exe2 = & $found.Source -c "import sys; print(sys.executable if sys.version_info >= (3,10) else '')" 2>$null
                if ($LASTEXITCODE -eq 0 -and $exe2 -and $exe2.Trim()) {
                    return $exe2.Trim()
                }
            } catch {}
        }
    }
    return $null
}

function Ensure-SystemPython {
    $py = Find-SystemPython
    if ($py) {
        Write-Host "[OK] Found Python 3.10+: $py" -ForegroundColor Green
        return $py
    }
    Write-Host "[INFO] Python 3.10+ not found. Installing Python 3.12 via winget..." -ForegroundColor Yellow
    $winget = Get-Command winget -ErrorAction SilentlyContinue
    if ($null -ne $winget) {
        & winget install --id Python.Python.3.12 --scope user --exact --silent --accept-package-agreements --accept-source-agreements
        $env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path", "User")
        $py = Find-SystemPython
        if ($py) { return $py }
    }
    $installerPath = Join-Path $env:TEMP "python-3.12.7-amd64.exe"
    Invoke-WebRequest -Uri "https://www.python.org/ftp/python/3.12.7/python-3.12.7-amd64.exe" -OutFile $installerPath -UseBasicParsing
    Start-Process -FilePath $installerPath -ArgumentList "/quiet InstallAllUsers=0 PrependPath=1 Include_pip=1" -Wait
    Remove-Item -Path $installerPath -Force -ErrorAction SilentlyContinue
    $env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path", "User")
    $py = Find-SystemPython
    if (-not $py) {
        throw "Python 3.10+ installation failed."
    }
    return $py
}

function Stop-VerifiedJarvisProcess {
    $targetPid = 0
    if (Test-Path $PidFile) {
        try {
            $meta = Get-Content -Path $PidFile -Raw | ConvertFrom-Json
            if ($meta.pid) { $targetPid = [int]$meta.pid }
        } catch {}
    }
    if ($targetPid -gt 0) {
        try {
            $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$targetPid" -ErrorAction SilentlyContinue
            if ($proc -and $proc.CommandLine -and $proc.CommandLine -like "*jarvis_pc_daemon*") {
                Stop-Process -Id $targetPid -Force -ErrorAction SilentlyContinue
                Start-Sleep -Milliseconds 600
            }
        } catch {}
    }
}

function Get-ManualEnabled {
    if (Test-Path $PidFile) {
        try {
            $meta = Get-Content -Path $PidFile -Raw | ConvertFrom-Json
            if ($null -ne $meta.manual_enabled) {
                return [bool]$meta.manual_enabled
            }
        } catch {}
    }
    return $true
}

function New-ShortcutFile {
    param(
        [string]$LinkPath,
        [string]$TargetPath,
        [string]$Arguments,
        [string]$WorkingDirectory,
        [int]$WindowStyle = 7,
        [string]$Description = "JARVIS Sky-Mode"
    )
    $wsh = New-Object -ComObject WScript.Shell
    $sc = $wsh.CreateShortcut($LinkPath)
    $sc.TargetPath = $TargetPath
    $sc.Arguments = $Arguments
    $sc.WorkingDirectory = $WorkingDirectory
    $sc.WindowStyle = $WindowStyle
    $sc.Description = $Description
    $sc.Save()
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  JARVIS V7.5 Sky-Mode - Zero-Touch Windows PC Installer & Updater      " -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan

if ($DryRun) {
    Write-Host "[DRY-RUN] InstallRoot    : $InstallRoot"
    Write-Host "[DRY-RUN] SourceBaseUrl  : $SourceBaseUrl"
    Write-Host "[DRY-RUN] OfflineDir     : $(if ($OfflineDir) { $OfflineDir } else { '<online>' })"
    Write-Host "[DRY-RUN] Bundled Files  : $($DaemonFiles.Count) files"
    Write-Host "[DRY-RUN] Startup Link   : $StartupLnk"
    Write-Host "[DRY-RUN] Desktop Toggle : $DesktopLnk"
    Write-Host "[DRY-RUN] Ports          : WSS TCP/$WssPort, UDP/$UdpPort"
    Write-Host "[DRY-RUN] PASS - Zero system modifications performed." -ForegroundColor Green
    exit 0
}

$SystemPython = Ensure-SystemPython
$manualEnabled = Get-ManualEnabled

# Step B: Atomic staged download/copy + py_compile verification with $SystemPython
if (Test-Path $StagingDir) { Remove-Item -Path $StagingDir -Recurse -Force -ErrorAction SilentlyContinue }
New-Item -ItemType Directory -Path $StagingDir -Force | Out-Null
$baseTrim = $SourceBaseUrl.TrimEnd("/")

foreach ($rel in $DaemonFiles) {
    $stageFile = Join-Path $StagingDir ($rel -replace "/", "\")
    $stageParent = Split-Path -Parent $stageFile
    if (-not (Test-Path $stageParent)) {
        New-Item -ItemType Directory -Path $stageParent -Force | Out-Null
    }
    if ($OfflineDir -and (Test-Path (Join-Path $OfflineDir ($rel -replace "/", "\")))) {
        Copy-Item -Path (Join-Path $OfflineDir ($rel -replace "/", "\")) -Destination $stageFile -Force
    } else {
        Invoke-WebRequest -Uri "$baseTrim/$rel" -OutFile $stageFile -UseBasicParsing
    }
    if (-not (Test-Path $stageFile) -or ((Get-Item $stageFile).Length -le 0)) {
        throw "Staging verification failed: missing or empty $rel"
    }
    if ($rel.EndsWith(".py")) {
        & $SystemPython -m py_compile $stageFile
        if ($LASTEXITCODE -ne 0) {
            throw "Staging py_compile failed for $rel"
        }
    }
}
Write-Host "[OK] Staged and compiled all $($DaemonFiles.Count) files cleanly." -ForegroundColor Green

# Step C: Stop verified JARVIS PID, backup previous live install, swap with true rollback
Stop-VerifiedJarvisProcess
if (Test-Path $BackupDir) { Remove-Item -Path $BackupDir -Recurse -Force -ErrorAction SilentlyContinue }
New-Item -ItemType Directory -Path $BackupDir -Force | Out-Null

$swappedOk = $false
try {
    foreach ($rel in $DaemonFiles) {
        $liveFile = Join-Path $AppDir ($rel -replace "/", "\")
        if (Test-Path $liveFile) {
            $bakFile = Join-Path $BackupDir ($rel -replace "/", "\")
            $bakParent = Split-Path -Parent $bakFile
            if (-not (Test-Path $bakParent)) { New-Item -ItemType Directory -Path $bakParent -Force | Out-Null }
            Copy-Item -Path $liveFile -Destination $bakFile -Force
        }
    }
    foreach ($rel in $DaemonFiles) {
        $stageFile = Join-Path $StagingDir ($rel -replace "/", "\")
        $liveFile = Join-Path $AppDir ($rel -replace "/", "\")
        $liveParent = Split-Path -Parent $liveFile
        if (-not (Test-Path $liveParent)) { New-Item -ItemType Directory -Path $liveParent -Force | Out-Null }
        Copy-Item -Path $stageFile -Destination $liveFile -Force
    }
    $swappedOk = $true
} catch {
    Write-Host "[ERROR] Swap failed, rolling back from _backup_prev/..." -ForegroundColor Red
    if (Test-Path $BackupDir) {
        foreach ($rel in $DaemonFiles) {
            $bakFile = Join-Path $BackupDir ($rel -replace "/", "\")
            if (Test-Path $bakFile) {
                $liveFile = Join-Path $AppDir ($rel -replace "/", "\")
                Copy-Item -Path $bakFile -Destination $liveFile -Force
            }
        }
    }
    throw
} finally {
    if (Test-Path $StagingDir) { Remove-Item -Path $StagingDir -Recurse -Force -ErrorAction SilentlyContinue }
}
if (-not $swappedOk) { throw "Update swap did not complete." }

# Step D: Create/reuse .venv and install requirements only when hash changes
$VenvPython = Join-Path $VenvDir "Scripts\python.exe"
$VenvPythonw = Join-Path $VenvDir "Scripts\pythonw.exe"
if (-not (Test-Path $VenvPython) -or $Repair) {
    & $SystemPython -m venv $VenvDir
}
$req1 = Join-Path $AppDir "requirements.txt"
$req2 = Join-Path $AppDir "requirements_sky.txt"
$combinedHash = ((Get-FileHash -Path $req1 -Algorithm SHA256).Hash + "-" + (Get-FileHash -Path $req2 -Algorithm SHA256).Hash)
$prevHash = if (Test-Path $ReqHashFile) { (Get-Content -Path $ReqHashFile -Raw).Trim() } else { "" }
if ($Repair -or ($combinedHash -ne $prevHash)) {
    & $VenvPython -m pip install --upgrade pip --quiet
    & $VenvPython -m pip install --prefer-binary -r $req1 -r $req2
    Set-Content -Path $ReqHashFile -Value $combinedHash -NoNewline -Encoding Ascii
}

# Step E: Run 14-subsystem preflight check
Push-Location $AppDir
try {
    & $VenvPython -m sky.preflight_check
} catch {
    & $VenvPython (Join-Path $AppDir "sky\preflight_check.py")
} finally {
    Pop-Location
}

# Step F: Idempotent Windows Firewall rules (-RemoteAddress LocalSubnet) & wake-recovery task (non-admin safe)
$WssRuleName  = "JARVIS_PC_Daemon_WSS_TCP"
$UdpRuleName  = "JARVIS_PC_Daemon_Discovery_UDP"
$WakeTaskName = "JARVIS_PC_Daemon_WakeRecovery"
try {
    Remove-NetFirewallRule -DisplayName $WssRuleName -ErrorAction SilentlyContinue
    New-NetFirewallRule -DisplayName $WssRuleName -Direction Inbound -Protocol TCP -LocalPort $WssPort -RemoteAddress LocalSubnet -Profile Private,Domain -Action Allow -ErrorAction Stop | Out-Null
    Remove-NetFirewallRule -DisplayName $UdpRuleName -ErrorAction SilentlyContinue
    New-NetFirewallRule -DisplayName $UdpRuleName -Direction Inbound -Protocol UDP -LocalPort $UdpPort -RemoteAddress LocalSubnet -Profile Private,Domain -Action Allow -ErrorAction Stop | Out-Null
    Write-Host "[OK] Firewall rules scoped to LocalSubnet (TCP/$WssPort, UDP/$UdpPort)." -ForegroundColor Green
} catch {
    Write-Host "[WARN] Skipped Windows Firewall rule update (requires Administrator privileges)." -ForegroundColor Yellow
}

$DaemonScript = Join-Path $AppDir "jarvis_pc_daemon.py"
$ToggleScript = Join-Path $AppDir "toggle_jarvis_pc.ps1"

try {
    $wakeAction = New-ScheduledTaskAction -Execute $VenvPythonw -Argument "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
    $cimTriggerClass = Get-CimClass -ClassName MSFT_TaskEventTrigger -Namespace Root/Microsoft/Windows/TaskScheduler
    $wakeTrigger = New-CimInstance -CimClass $cimTriggerClass -ClientOnly
    $wakeTrigger.Enabled = $true
    $wakeTrigger.Subscription = "<QueryList><Query Id='0' Path='System'><Select Path='System'>*[System[Provider[@Name='Microsoft-Windows-Power-Troubleshooter'] and (EventID=1)]]</Select></Query></QueryList>"
    $wakeSettings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
    Register-ScheduledTask -TaskName $WakeTaskName -Action $wakeAction -Trigger $wakeTrigger -Settings $wakeSettings -Force -ErrorAction Stop | Out-Null
} catch {
    Write-Host "[WARN] Skipped wake-recovery scheduled task (Startup link remains active)." -ForegroundColor Yellow
}

# Step G: Create/update Startup auto-start AND Desktop ON/OFF toggle shortcuts
if ($manualEnabled -and $StartupDir) {
    New-ShortcutFile `
        -LinkPath $StartupLnk `
        -TargetPath $VenvPythonw `
        -Arguments "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" `
        -WorkingDirectory $AppDir `
        -WindowStyle 7 `
        -Description "JARVIS Sky-Mode Background Auto-Start"
}
if ($DesktopDir) {
    New-ShortcutFile `
        -LinkPath $DesktopLnk `
        -TargetPath "powershell.exe" `
        -Arguments "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$ToggleScript`"" `
        -WorkingDirectory $AppDir `
        -WindowStyle 7 `
        -Description "JARVIS Sky-Mode ON/OFF Toggle"
}

if ($manualEnabled) {
    Start-Process -FilePath $VenvPythonw -ArgumentList "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
    Write-Host "[OK] JARVIS Sky-Mode started silently. Desktop toggle created." -ForegroundColor Green
} else {
    Write-Host "[OK] Updated successfully (auto-start paused per manual_enabled=false)." -ForegroundColor Yellow
}

$PairConfigFile = Join-Path $InstallRoot "pairing_config.json"
if (Test-Path $PairConfigFile) {
    try {
        $pairCfg = Get-Content -Path $PairConfigFile -Raw | ConvertFrom-Json
        if ($pairCfg.cert_pin_sha256) {
            Write-Host "[PAIR] Full Cert Pin   : $($pairCfg.cert_pin_sha256)" -ForegroundColor Cyan
        }
        if ($pairCfg.pair_uri) {
            Write-Host "[PAIR] 1-Line Pair URI : $($pairCfg.pair_uri)" -ForegroundColor Cyan
        }
    } catch {}
}

if ($ShowQR -or -not (Test-Path $PairConfigFile)) {
    Write-Host "[INFO] Scan pairing QR (or paste Full Cert Pin / 1-Line Pair URI) in JARVIS Android app -> Settings -> Connect PC." -ForegroundColor Cyan
} else {
    Write-Host "[INFO] Existing phone pairing and DPAPI key vault preserved." -ForegroundColor Cyan
}
