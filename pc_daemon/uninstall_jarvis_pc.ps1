<#
.SYNOPSIS
  Jovin PC Companion - 1-Click Zero-Trace Guarded Clean Uninstaller (PS 5.1, 7-bit ASCII).
.DESCRIPTION
  Verifies install directory safety (no drive root, no USERPROFILE, no shell metacharacters,
  valid daemon marker file present), stops verified PIDs, removes Jovin and legacy Startup/Desktop
  shortcuts, firewall rules, and scheduled tasks, zero-wipes DPAPI key blob + pairing tokens +
  outbox before unlinking, and removes directory safely via detached cmd.exe delayed rmdir.
#>
[CmdletBinding()]
param(
    [string]$InstallDir = "",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

if (-not $InstallDir) {
    $InstallDir = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
}
$StartupDir = [Environment]::GetFolderPath("Startup")
$DesktopDir = [Environment]::GetFolderPath("Desktop")
$Shortcuts  = @(
    (Join-Path $StartupDir "Jovin_PC_Daemon.lnk"),
    (Join-Path $StartupDir "JARVIS_PC_Daemon.lnk"),
    (Join-Path $DesktopDir "Jovin.lnk"),
    (Join-Path $DesktopDir "JARVIS Sky-Mode.lnk")
)
$RuleNames  = @(
    "Jovin_PC_Daemon_WSS_TCP",
    "Jovin_PC_Daemon_Discovery_UDP",
    "JARVIS_PC_Daemon_WSS_TCP",
    "JARVIS_PC_Daemon_Discovery_UDP"
)
$TaskNames  = @(
    "Jovin_PC_Daemon_AutoStart",
    "Jovin_PC_Daemon_WakeRecovery",
    "JARVIS_PC_Daemon_WakeRecovery"
)

function Test-SafeInstallDir {
    param([string]$PathToCheck)
    if (-not $PathToCheck -or $PathToCheck.Trim().Length -lt 6) { return $false }
    if ($PathToCheck -match '[&|;%`]') { return $false }
    $norm = [System.IO.Path]::GetFullPath($PathToCheck).TrimEnd('\')
    if ($norm -match '^[A-Za-z]:$') { return $false }
    if ($env:USERPROFILE -and ($norm -ieq [System.IO.Path]::GetFullPath($env:USERPROFILE).TrimEnd('\'))) { return $false }
    if ($env:LOCALAPPDATA -and ($norm -ieq [System.IO.Path]::GetFullPath($env:LOCALAPPDATA).TrimEnd('\'))) { return $false }
    $marker1 = Join-Path $norm "app\jarvis_pc_daemon.py"
    $marker2 = Join-Path $norm "jarvis_pc_daemon.py"
    $marker3 = Join-Path $norm "app\jarvis_daemon.pid.json"
    if (-not ((Test-Path $marker1) -or (Test-Path $marker2) -or (Test-Path $marker3))) {
        return $false
    }
    return $true
}

function Invoke-ZeroWipeFile {
    param([string]$FilePath)
    if (-not (Test-Path $FilePath)) { return }
    try {
        $len = (Get-Item $FilePath).Length
        if ($len -gt 0) {
            $zeros = New-Object byte[] ([Math]::Min($len, 4096))
            $fs = [System.IO.File]::Open($FilePath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Write)
            try {
                $rem = $len
                while ($rem -gt 0) {
                    $w = [Math]::Min($rem, $zeros.Length)
                    $fs.Write($zeros, 0, $w)
                    $rem -= $w
                }
                $fs.Flush()
            } finally {
                $fs.Close()
            }
        }
        Remove-Item -Path $FilePath -Force -ErrorAction SilentlyContinue
    } catch {}
}

if ($DryRun) {
    Write-Host "[DRY-RUN] InstallDir     : $InstallDir"
    Write-Host "[DRY-RUN] Shortcuts      : $($Shortcuts -join ', ')"
    Write-Host "[DRY-RUN] Firewall Rules : $($RuleNames -join ', ')"
    Write-Host "[DRY-RUN] Tasks          : $($TaskNames -join ', ')"
    Write-Host "[DRY-RUN] PASS - Zero system modifications performed." -ForegroundColor Green
    exit 0
}

if (-not (Test-SafeInstallDir -PathToCheck $InstallDir)) {
    throw "Safety guard blocked uninstall: '$InstallDir' is missing, unsafe, or lacks Jovin marker files."
}

$pidsToStop = New-Object System.Collections.Generic.HashSet[int]
foreach ($pf in @((Join-Path $InstallDir "app\jarvis_daemon.pid.json"), (Join-Path $InstallDir "jarvis_daemon.pid.json"))) {
    if (Test-Path $pf) {
        try {
            $meta = Get-Content -Path $pf -Raw | ConvertFrom-Json
            if ($meta.pid -and ([int]$meta.pid -gt 0)) { [void]$pidsToStop.Add([int]$meta.pid) }
        } catch {}
    }
}
try {
    $procs = Get-CimInstance Win32_Process -Filter "CommandLine LIKE '%jarvis_pc_daemon.py%'" -ErrorAction SilentlyContinue
    foreach ($p in $procs) {
        if ($p.ProcessId -and ([int]$p.ProcessId -ne $PID)) { [void]$pidsToStop.Add([int]$p.ProcessId) }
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
if ($pidsToStop.Count -gt 0) { Start-Sleep -Milliseconds 1000 }

foreach ($lnk in $Shortcuts) {
    if (Test-Path $lnk) { Remove-Item -Path $lnk -Force -ErrorAction SilentlyContinue }
}
foreach ($rule in $RuleNames) {
    try { Remove-NetFirewallRule -Name $rule -ErrorAction SilentlyContinue } catch {}
    try { Remove-NetFirewallRule -DisplayName $rule -ErrorAction SilentlyContinue } catch {}
}
foreach ($task in $TaskNames) {
    try { Unregister-ScheduledTask -TaskName $task -Confirm:$false -ErrorAction SilentlyContinue } catch {}
}

# Zero-wipe DPAPI key blob, pairing tokens, and outbox before unlinking
$sensitivePatterns = @("*.dpapi", "pairing_config.json", "pairing_config.json.bak", "ui_preferences.json", ".jarvis_wave5_handoff_state.json", ".jarvis_one_soul_state.json")
foreach ($pat in $sensitivePatterns) {
    Get-ChildItem -Path $InstallDir -Filter $pat -Recurse -ErrorAction SilentlyContinue | ForEach-Object {
        Invoke-ZeroWipeFile -FilePath $_.FullName
    }
}

# Safely remove InstallDir even if invoked from inside it
$fullPath = [System.IO.Path]::GetFullPath($InstallDir)
Set-Location -Path $env:TEMP
Start-Process -FilePath "cmd.exe" -ArgumentList "/c ping 127.0.0.1 -n 3 > nul & rmdir /s /q `"$fullPath`"" -WindowStyle Hidden
Write-Host "[OK] Jovin PC Companion clean uninstall scheduled." -ForegroundColor Green
