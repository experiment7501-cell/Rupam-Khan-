<#
.SYNOPSIS
  Jovin PC Companion - Zero-Touch Windows 10/11 Installer & Updater (PS 5.1, 7-bit ASCII).
.DESCRIPTION
  Preserves canonical GitHub URL, stages files into _staging_update/, compiles with $SystemPython,
  backs up live files into _backup_prev/ with automatic rollback on failure, verifies live WSS port
  and pairing_config.json health before reporting [OK], renders live QR code on first setup or
  -ShowQR / -ResetPair, configures LocalSubnet Wi-Fi/Hotspot firewall rules (irm-safe UAC), and
  registers a 15-second interactive boot auto-start (no 72h limit, zero double-launch).
  Preserves .venv, pairing keys, DPAPI vault, pc_revision, outbox, and skill cache.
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
    [switch]$NoElevate,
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

$InstallRoot     = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$AppDir          = Join-Path $InstallRoot "app"
$LogsDir         = Join-Path $InstallRoot "logs"
$LogFile         = Join-Path $LogsDir "daemon.log"
$LegacyLogFile   = Join-Path $InstallRoot "daemon.log"
$StagingDir      = Join-Path $InstallRoot "_staging_update"
$BackupDir       = Join-Path $InstallRoot "_backup_prev"
$VenvDir         = Join-Path $InstallRoot ".venv"
$ReqHashFile     = Join-Path $InstallRoot ".requirements_sha256"
$PidFile         = Join-Path $AppDir "jarvis_daemon.pid.json"
$DataPidFile     = Join-Path $InstallRoot "jarvis_daemon.pid.json"
$PairConfigFile  = Join-Path $InstallRoot "pairing_config.json"
$StartupDir      = [Environment]::GetFolderPath("Startup")
$DesktopDir      = [Environment]::GetFolderPath("Desktop")
$StartupLnk      = Join-Path $StartupDir "Jovin_PC_Daemon.lnk"
$LegacyStartupLnk = Join-Path $StartupDir "JARVIS_PC_Daemon.lnk"
$DesktopLnk      = Join-Path $DesktopDir "Jovin.lnk"
$LegacyDesktopLnk = Join-Path $DesktopDir "JARVIS Sky-Mode.lnk"
$WssRuleName     = "Jovin_PC_Daemon_WSS_TCP"
$UdpRuleName     = "Jovin_PC_Daemon_Discovery_UDP"
$LegacyWssRule   = "JARVIS_PC_Daemon_WSS_TCP"
$LegacyUdpRule   = "JARVIS_PC_Daemon_Discovery_UDP"
$AutoStartTask   = "Jovin_PC_Daemon_AutoStart"
$WakeTaskName    = "Jovin_PC_Daemon_WakeRecovery"
$LegacyWakeTask  = "JARVIS_PC_Daemon_WakeRecovery"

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
    "sky/cdp_browser_engine.py",
    "sky/conditional_watchers.py",
    "sky/desktop_guards.py",
    "sky/durable_job_engine.py",
    "sky/execution_ladder.py",
    "sky/pc_privacy_firewall.py",
    "sky/pc_model_resolver.py",
    "sky/procedural_memory.py",
    "sky/uia_engine.py",
    "sky/continuity_engine.py",
    "sky/vision_som_engine.py",
    "sky/hotkey_hub.py",
    "sky/risk_gate_and_undo.py",
    "sky/floating_overlay.py",
    "sky/tray_and_theme.py",
    "sky/cross_app_chainer.py",
    "sky/youtube_smart_engine.py",
    "sky/windows_shortcut_turbo.py",
    "sky/winrt_ocr_backend.py",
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

function Invoke-NativeSafe {
    param(
        [Parameter(Mandatory = $true)][scriptblock]$Command,
        [string]$Description = "native command",
        [switch]$AllowFailure
    )
    $prevEap = $ErrorActionPreference
    $output = $null
    $exitCode = 0
    try {
        $ErrorActionPreference = "Continue"
        $global:LASTEXITCODE = 0
        $output = & $Command 2>&1
        $exitCode = [int]$LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEap
    }
    if (-not $AllowFailure -and $exitCode -ne 0) {
        $detail = if ($output) { ($output | Select-Object -Last 10 | Out-String).Trim() } else { "exit code $exitCode" }
        throw "$Description failed (exit $exitCode): $detail"
    }
    return [pscustomobject]@{
        ExitCode = $exitCode
        Output   = $output
    }
}

function Invoke-DownloadWithRetry {
    param(
        [Parameter(Mandatory = $true)][string]$Uri,
        [Parameter(Mandatory = $true)][string]$OutFile,
        [int]$MaxAttempts = 3
    )
    $delaySec = 1
    $lastErr = $null
    for ($attempt = 1; $attempt -le $MaxAttempts; $attempt++) {
        try {
            Invoke-WebRequest -Uri $Uri -OutFile $OutFile -UseBasicParsing -TimeoutSec 30
            if ((Test-Path $OutFile) -and ((Get-Item $OutFile).Length -gt 0)) {
                return
            }
            throw "Downloaded file is missing or empty: $OutFile"
        } catch {
            $lastErr = $_
            if ($attempt -lt $MaxAttempts) {
                Write-Host "[WARN] Download attempt $attempt/$MaxAttempts failed for $Uri. Retrying in ${delaySec}s..." -ForegroundColor Yellow
                Start-Sleep -Seconds $delaySec
                $delaySec = $delaySec * 2
            }
        }
    }
    throw "Download failed after $MaxAttempts attempts for $Uri : $lastErr"
}

function Test-IsAdministrator {
    try {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    } catch {
        return $false
    }
}

function Test-FirewallRulePresent {
    param([string]$RuleName)
    try {
        $existing = Get-NetFirewallRule -Name $RuleName -ErrorAction SilentlyContinue
        return ($null -ne $existing)
    } catch {
        return $false
    }
}

function Find-SystemPython {
    foreach ($cmd in @("py", "python", "python3")) {
        $found = Get-Command $cmd -ErrorAction SilentlyContinue
        if ($null -eq $found) { continue }
        $src = [string]$found.Source
        if ($src -like "*WindowsApps*") { continue }
        try {
            if ($cmd -eq "py") {
                $r = Invoke-NativeSafe -AllowFailure -Description "py probe" -Command {
                    & py -3 -c "import sys; print(sys.executable if sys.version_info >= (3,10) else '')"
                }
                if ($r.ExitCode -eq 0 -and $r.Output) {
                    $exe = (($r.Output | Where-Object { $_ -is [string] -or $_.ToString } | Select-Object -Last 1).ToString()).Trim()
                    if ($exe -and ($exe -notlike "*WindowsApps*") -and (Test-Path $exe)) {
                        return $exe
                    }
                }
            }
            $r2 = Invoke-NativeSafe -AllowFailure -Description "$cmd probe" -Command {
                & $src -c "import sys; print(sys.executable if sys.version_info >= (3,10) else '')"
            }
            if ($r2.ExitCode -eq 0 -and $r2.Output) {
                $exe2 = (($r2.Output | Where-Object { $_ -is [string] -or $_.ToString } | Select-Object -Last 1).ToString()).Trim()
                if ($exe2 -and ($exe2 -notlike "*WindowsApps*") -and (Test-Path $exe2)) {
                    return $exe2
                }
            }
        } catch {}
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
        Invoke-NativeSafe -AllowFailure -Description "winget install Python 3.12" -Command {
            & winget install --id Python.Python.3.12 --scope user --exact --silent --accept-package-agreements --accept-source-agreements
        } | Out-Null
        $env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path", "User")
        $py = Find-SystemPython
        if ($py) { return $py }
    }
    $installerPath = Join-Path $env:TEMP "python-3.12.7-amd64.exe"
    Invoke-DownloadWithRetry -Uri "https://www.python.org/ftp/python/3.12.7/python-3.12.7-amd64.exe" -OutFile $installerPath -MaxAttempts 3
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
    $pidsToStop = New-Object System.Collections.Generic.HashSet[int]
    foreach ($pf in @($PidFile, $DataPidFile)) {
        if (Test-Path $pf) {
            try {
                $meta = Get-Content -Path $pf -Raw | ConvertFrom-Json
                if ($meta.pid -and ([int]$meta.pid -gt 0)) {
                    [void]$pidsToStop.Add([int]$meta.pid)
                }
            } catch {}
        }
    }
    try {
        $procs = Get-CimInstance Win32_Process -Filter "CommandLine LIKE '%jarvis_pc_daemon.py%'" -ErrorAction SilentlyContinue
        foreach ($p in $procs) {
            if ($p.ProcessId -and ([int]$p.ProcessId -ne $PID)) {
                [void]$pidsToStop.Add([int]$p.ProcessId)
            }
        }
    } catch {}

    foreach ($targetPid in $pidsToStop) {
        try {
            $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$targetPid" -ErrorAction SilentlyContinue
            if ($proc -and $proc.CommandLine -and ($proc.CommandLine -like "*jarvis_pc_daemon.py*")) {
                Stop-Process -Id $targetPid -Force -ErrorAction SilentlyContinue
            }
        } catch {}
    }
    if ($pidsToStop.Count -gt 0) {
        Start-Sleep -Milliseconds 700
    }
}

function Get-ManualEnabled {
    foreach ($pf in @($PidFile, $DataPidFile)) {
        if (Test-Path $pf) {
            try {
                $meta = Get-Content -Path $pf -Raw | ConvertFrom-Json
                if ($null -ne $meta.manual_enabled) {
                    return [bool]$meta.manual_enabled
                }
            } catch {}
        }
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
        [string]$Description = "Jovin PC Companion"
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

function Test-LocalTcpPort {
    param([int]$Port, [int]$TimeoutMs = 400)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $ar = $client.BeginConnect("127.0.0.1", $Port, $null, $null)
        $connected = $ar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)
        if (-not $connected) { return $false }
        $client.EndConnect($ar)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

function Show-DaemonLogTail {
    param([int]$Lines = 25)
    foreach ($candidate in @($LogFile, $LegacyLogFile)) {
        if (Test-Path $candidate) {
            Write-Host "[DIAG] Last $Lines lines of $candidate :" -ForegroundColor Yellow
            Get-Content -Path $candidate -Tail $Lines -ErrorAction SilentlyContinue | ForEach-Object {
                Write-Host "  $_"
            }
            return
        }
    }
    Write-Host "[DIAG] No daemon.log found yet under $InstallRoot" -ForegroundColor Yellow
}

function Configure-FirewallRules {
    $rulesScript = @"
`$ErrorActionPreference = 'Stop'
Remove-NetFirewallRule -Name '$LegacyWssRule' -ErrorAction SilentlyContinue
Remove-NetFirewallRule -Name '$LegacyUdpRule' -ErrorAction SilentlyContinue
Remove-NetFirewallRule -DisplayName '$LegacyWssRule' -ErrorAction SilentlyContinue
Remove-NetFirewallRule -DisplayName '$LegacyUdpRule' -ErrorAction SilentlyContinue
Remove-NetFirewallRule -Name '$WssRuleName' -ErrorAction SilentlyContinue
Remove-NetFirewallRule -Name '$UdpRuleName' -ErrorAction SilentlyContinue
New-NetFirewallRule -Name '$WssRuleName' -DisplayName 'Jovin PC Daemon (WSS TCP/$WssPort)' -Direction Inbound -Protocol TCP -LocalPort $WssPort -RemoteAddress LocalSubnet -Profile Private,Public,Domain -Action Allow | Out-Null
New-NetFirewallRule -Name '$UdpRuleName' -DisplayName 'Jovin PC Daemon (Discovery UDP/$UdpPort)' -Direction Inbound -Protocol UDP -LocalPort $UdpPort -RemoteAddress LocalSubnet -Profile Private,Public,Domain -Action Allow | Out-Null
"@
    if (Test-IsAdministrator) {
        Invoke-Expression $rulesScript
        Write-Host "[OK] Firewall rules active for Wi-Fi & Hotspot (LocalSubnet, Private/Public/Domain: TCP/$WssPort, UDP/$UdpPort)." -ForegroundColor Green
        return
    }
    if ((Test-FirewallRulePresent -RuleName $WssRuleName) -and (Test-FirewallRulePresent -RuleName $UdpRuleName)) {
        Write-Host "[OK] Existing Jovin firewall rules verified (TCP/$WssPort, UDP/$UdpPort)." -ForegroundColor Green
        return
    }
    if ($NoElevate) {
        Write-Host "[WARN] Non-admin mode (-NoElevate): skipped Windows Firewall rule creation." -ForegroundColor Yellow
        return
    }
    try {
        $bytes = [System.Text.Encoding]::Unicode.GetBytes($rulesScript)
        $encoded = [Convert]::ToBase64String($bytes)
        Write-Host "[INFO] Requesting one-time UAC approval for local Wi-Fi/Hotspot firewall rules..." -ForegroundColor Cyan
        $uacProc = Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile -ExecutionPolicy Bypass -EncodedCommand $encoded" -Verb RunAs -Wait -PassThru
        if ($uacProc -and ($uacProc.ExitCode -eq 0)) {
            Write-Host "[OK] Firewall rules active for Wi-Fi & Hotspot (LocalSubnet, Private/Public/Domain)." -ForegroundColor Green
        } else {
            Write-Host "[WARN] Firewall elevation did not complete (exit $($uacProc.ExitCode)). You can allow TCP/$WssPort and UDP/$UdpPort later." -ForegroundColor Yellow
        }
    } catch {
        Write-Host "[WARN] Firewall elevation cancelled or skipped by user. Local loopback continues working." -ForegroundColor Yellow
    }
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  Jovin PC Companion - Zero-Touch Windows 10/11 Installer & Updater     " -ForegroundColor Cyan
Write-Host "  Created by Rupam Khan | Direct Local Wi-Fi & Mobile Hotspot           " -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan

if ($DryRun) {
    Write-Host "[DRY-RUN] InstallRoot    : $InstallRoot"
    Write-Host "[DRY-RUN] SourceBaseUrl  : $SourceBaseUrl"
    Write-Host "[DRY-RUN] OfflineDir     : $(if ($OfflineDir) { $OfflineDir } else { '<online>' })"
    Write-Host "[DRY-RUN] Bundled Files  : $($DaemonFiles.Count) files"
    Write-Host "[DRY-RUN] AutoStart Task : $AutoStartTask (PT15S Interactive)"
    Write-Host "[DRY-RUN] Startup Link   : $StartupLnk (fallback --boot-delay 15)"
    Write-Host "[DRY-RUN] Desktop Toggle : $DesktopLnk"
    Write-Host "[DRY-RUN] Firewall Rules : $WssRuleName, $UdpRuleName (Private,Public,Domain / LocalSubnet)"
    Write-Host "[DRY-RUN] Ports          : WSS TCP/$WssPort, UDP/$UdpPort"
    Write-Host "[DRY-RUN] ResetPair      : $ResetPair"
    Write-Host "[DRY-RUN] PASS - Zero system modifications performed." -ForegroundColor Green
    exit 0
}

$hadPairConfigBefore = Test-Path $PairConfigFile
New-Item -ItemType Directory -Path $LogsDir -Force | Out-Null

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
        Invoke-DownloadWithRetry -Uri "$baseTrim/$rel" -OutFile $stageFile -MaxAttempts 3
    }
    if (-not (Test-Path $stageFile) -or ((Get-Item $stageFile).Length -le 0)) {
        throw "Staging verification failed: missing or empty $rel"
    }
    if ($rel.EndsWith(".py")) {
        Invoke-NativeSafe -Description "py_compile $rel" -Command {
            & $SystemPython -m py_compile $stageFile
        } | Out-Null
    }
}
Write-Host "[OK] Staged and compiled all $($DaemonFiles.Count) files cleanly." -ForegroundColor Green

# Step C: Stop verified Jovin daemon PIDs, backup previous live install, swap with true rollback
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
$VenvPython  = Join-Path $VenvDir "Scripts\python.exe"
$VenvPythonw = Join-Path $VenvDir "Scripts\pythonw.exe"
if (-not (Test-Path $VenvPython) -or $Repair) {
    Invoke-NativeSafe -Description "python -m venv" -Command {
        & $SystemPython -m venv $VenvDir
    } | Out-Null
}
$req1 = Join-Path $AppDir "requirements.txt"
$req2 = Join-Path $AppDir "requirements_sky.txt"
$combinedHash = ((Get-FileHash -Path $req1 -Algorithm SHA256).Hash + "-" + (Get-FileHash -Path $req2 -Algorithm SHA256).Hash)
$prevHash = if (Test-Path $ReqHashFile) { (Get-Content -Path $ReqHashFile -Raw).Trim() } else { "" }
if ($Repair -or ($combinedHash -ne $prevHash)) {
    Invoke-NativeSafe -AllowFailure -Description "pip upgrade" -Command {
        & $VenvPython -m pip install --upgrade pip --quiet
    } | Out-Null
    Invoke-NativeSafe -Description "pip install requirements" -Command {
        & $VenvPython -m pip install --prefer-binary -r $req1 -r $req2
    } | Out-Null
    Set-Content -Path $ReqHashFile -Value $combinedHash -NoNewline -Encoding Ascii
    Write-Host "[OK] Python dependencies verified and cached." -ForegroundColor Green
} else {
    Write-Host "[OK] Existing .venv dependencies up to date." -ForegroundColor Green
}

# Step E: Run 14-subsystem preflight check
Push-Location $AppDir
try {
    $pf = Invoke-NativeSafe -AllowFailure -Description "preflight_check" -Command {
        & $VenvPython -m sky.preflight_check
    }
    if ($pf.ExitCode -ne 0) {
        Invoke-NativeSafe -Description "preflight_check script" -Command {
            & $VenvPython (Join-Path $AppDir "sky\preflight_check.py")
        } | Out-Null
    }
} finally {
    Pop-Location
}

$DaemonScript = Join-Path $AppDir "jarvis_pc_daemon.py"
$ToggleScript = Join-Path $AppDir "toggle_jarvis_pc.ps1"

# Step F: Optional -ResetPair (preserves .venv, DPAPI vault, skills)
if ($ResetPair) {
    if (Test-Path $PairConfigFile) {
        Copy-Item -Path $PairConfigFile -Destination "$PairConfigFile.bak" -Force -ErrorAction SilentlyContinue
        Remove-Item -Path $PairConfigFile -Force -ErrorAction SilentlyContinue
    }
    Invoke-NativeSafe -Description "reset pairing state" -Command {
        & $VenvPython $DaemonScript --data-dir $InstallRoot --port $WssPort --udp-port $UdpPort --reset-pair
    } | Out-Null
    Write-Host "[OK] Pairing credentials reset cleanly (.venv and key vault preserved)." -ForegroundColor Green
}

# Step G: Idempotent Wi-Fi + Hotspot Windows Firewall rules (irm-safe optional UAC)
Configure-FirewallRules

# Step H: Remove legacy shortcuts/tasks and configure 15s interactive boot auto-start (ZERO double-launch)
foreach ($oldLnk in @($LegacyStartupLnk, $LegacyDesktopLnk)) {
    if (Test-Path $oldLnk) { Remove-Item -Path $oldLnk -Force -ErrorAction SilentlyContinue }
}
try { Unregister-ScheduledTask -TaskName $LegacyWakeTask -Confirm:$false -ErrorAction SilentlyContinue } catch {}

$scheduledAutoStartOk = $false
if ($manualEnabled) {
    try {
        $currentUser = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $bootAction = New-ScheduledTaskAction -Execute $VenvPythonw -Argument "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
        $bootTrigger = New-ScheduledTaskTrigger -AtLogOn -User $currentUser
        $bootTrigger.Delay = "PT15S"
        $bootPrincipal = New-ScheduledTaskPrincipal -UserId $currentUser -LogonType Interactive -RunLevel Limited
        $bootSettings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
        Register-ScheduledTask -TaskName $AutoStartTask -Action $bootAction -Trigger $bootTrigger -Principal $bootPrincipal -Settings $bootSettings -Force -ErrorAction Stop | Out-Null
        $scheduledAutoStartOk = $true
        Write-Host "[OK] Registered interactive 15s boot auto-start task: $AutoStartTask (no 72h limit)." -ForegroundColor Green
    } catch {
        Write-Host "[WARN] Scheduled task auto-start unavailable; falling back to Startup folder shortcut (--boot-delay 15)." -ForegroundColor Yellow
    }

    try {
        $currentUser = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $wakeAction = New-ScheduledTaskAction -Execute $VenvPythonw -Argument "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
        $cimTriggerClass = Get-CimClass -ClassName MSFT_TaskEventTrigger -Namespace Root/Microsoft/Windows/TaskScheduler
        $wakeTrigger = New-CimInstance -CimClass $cimTriggerClass -ClientOnly
        $wakeTrigger.Enabled = $true
        $wakeTrigger.Subscription = "<QueryList><Query Id='0' Path='System'><Select Path='System'>*[System[Provider[@Name='Microsoft-Windows-Power-Troubleshooter'] and (EventID=1)]]</Select></Query></QueryList>"
        $wakePrincipal = New-ScheduledTaskPrincipal -UserId $currentUser -LogonType Interactive -RunLevel Limited
        $wakeSettings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero)
        Register-ScheduledTask -TaskName $WakeTaskName -Action $wakeAction -Trigger $wakeTrigger -Principal $wakePrincipal -Settings $wakeSettings -Force -ErrorAction Stop | Out-Null
    } catch {
        Write-Host "[WARN] Skipped wake-recovery scheduled task." -ForegroundColor Yellow
    }

    if ($scheduledAutoStartOk) {
        if (Test-Path $StartupLnk) { Remove-Item -Path $StartupLnk -Force -ErrorAction SilentlyContinue }
    } elseif ($StartupDir) {
        New-ShortcutFile `
            -LinkPath $StartupLnk `
            -TargetPath $VenvPythonw `
            -Arguments "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort --boot-delay 15" `
            -WorkingDirectory $AppDir `
            -WindowStyle 7 `
            -Description "Jovin PC Companion Auto-Start (15s Boot Delay)"
    }
}

if ($DesktopDir) {
    New-ShortcutFile `
        -LinkPath $DesktopLnk `
        -TargetPath "powershell.exe" `
        -Arguments "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$ToggleScript`"" `
        -WorkingDirectory $AppDir `
        -WindowStyle 7 `
        -Description "Jovin ON/OFF Toggle"
}

# Step I: Launch immediately (no --boot-delay!) and verify real live health for up to 15s
$shouldShowQr = $ShowQR -or $ResetPair -or (-not $hadPairConfigBefore)
if ($manualEnabled) {
    $launchArgs = "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort"
    if ($shouldShowQr) {
        $launchArgs = "$launchArgs --show-qr"
    }
    $daemonProc = Start-Process -FilePath $VenvPythonw -ArgumentList $launchArgs -WorkingDirectory $AppDir -PassThru
    $healthy = $false
    $deadline = (Get-Date).AddSeconds(15)
    while ((Get-Date) -lt $deadline) {
        if ($daemonProc -and $daemonProc.HasExited) {
            break
        }
        $portOpen = Test-LocalTcpPort -Port $WssPort -TimeoutMs 400
        $pairValid = $false
        if (Test-Path $PairConfigFile) {
            try {
                $null = Get-Content -Path $PairConfigFile -Raw | ConvertFrom-Json
                $pairValid = $true
            } catch {}
        }
        if ($portOpen -and $pairValid) {
            $healthy = $true
            break
        }
        Start-Sleep -Milliseconds 400
    }
    if (-not $healthy) {
        Show-DaemonLogTail -Lines 25
        throw "Jovin daemon failed live health verification on 127.0.0.1:$WssPort (check logs above)."
    }
    Write-Host "[OK] Jovin PC Companion is live and verified on WSS TCP/$WssPort. Desktop toggle: Jovin.lnk" -ForegroundColor Green
} else {
    Write-Host "[OK] Updated successfully (auto-start paused per manual_enabled=false)." -ForegroundColor Yellow
}

# Step J: Print Full Cert Pin, 1-Line Pair URI, and live console QR code
if (Test-Path $PairConfigFile) {
    try {
        $pairCfg = Get-Content -Path $PairConfigFile -Raw | ConvertFrom-Json
        if ($pairCfg.certPin) {
            Write-Host "[PAIR] Full Cert Pin   : $($pairCfg.certPin)" -ForegroundColor Cyan
        } elseif ($pairCfg.cert_pin_sha256) {
            Write-Host "[PAIR] Full Cert Pin   : $($pairCfg.cert_pin_sha256)" -ForegroundColor Cyan
        }
        if ($pairCfg.pair_uri) {
            Write-Host "[PAIR] 1-Line Pair URI : $($pairCfg.pair_uri)" -ForegroundColor Cyan
        }
    } catch {}
}

if ($shouldShowQr) {
    Write-Host ""
    Write-Host "[QR] Scan this QR code in Jovin Android app -> Settings -> Connect PC:" -ForegroundColor Cyan
    try {
        $qrOut = Invoke-NativeSafe -AllowFailure -Description "print QR" -Command {
            & $VenvPython $DaemonScript --data-dir $InstallRoot --port $WssPort --print-qr
        }
        if ($qrOut.Output) {
            $qrOut.Output | ForEach-Object { Write-Host $_ }
        }
    } catch {}
    Write-Host "[INFO] A high-contrast Jovin Pairing QR window should also appear on screen." -ForegroundColor Cyan
} else {
    Write-Host "[INFO] Existing phone pairing and DPAPI key vault preserved. Re-run with -ShowQR anytime." -ForegroundColor Cyan
}
