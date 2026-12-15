<#
.SYNOPSIS
  JARVIS V6 Ultimate — Clean PC Daemon Uninstaller.
.DESCRIPTION
  Gracefully stops any running jarvis_pc_daemon.py process, unregisters the
  JARVIS_PC_Daemon Scheduled Task, removes LocalSubnet Windows Firewall rules,
  and deletes %LOCALAPPDATA%\JarvisPcDaemon (including keys, certs, and .venv).
#>
[CmdletBinding()]
param(
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

$InstallRoot = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$TaskName    = "JARVIS_PC_Daemon"
$RuleNames   = @(
    "JARVIS_PC_Daemon_WSS_TCP",
    "JARVIS_PC_Daemon_Discovery_UDP"
)

if ($DryRun) {
    Write-Host "[DRY-RUN] Would stop running jarvis_pc_daemon.py processes."
    Write-Host "[DRY-RUN] Would unregister Scheduled Task: $TaskName"
    Write-Host "[DRY-RUN] Would remove Firewall rules: $($RuleNames -join ', ')"
    Write-Host "[DRY-RUN] Would delete directory: $InstallRoot"
    Write-Host "[DRY-RUN] PASS — Zero system modifications performed."
    exit 0
}

Write-Host "[INFO] Stopping JARVIS PC Daemon processes..." -ForegroundColor Cyan
try {
    Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine -like "*jarvis_pc_daemon.py*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
} catch {}

Write-Host "[INFO] Removing Scheduled Task '$TaskName'..." -ForegroundColor Cyan
try {
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction SilentlyContinue
} catch {}

Write-Host "[INFO] Removing Windows Firewall rules..." -ForegroundColor Cyan
foreach ($rule in $RuleNames) {
    try {
        Remove-NetFirewallRule -DisplayName $rule -ErrorAction SilentlyContinue
    } catch {}
}

if (Test-Path $InstallRoot) {
    Write-Host "[INFO] Removing $InstallRoot..." -ForegroundColor Cyan
    Remove-Item -Path $InstallRoot -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host "[OK] JARVIS V6.5 Sentinel & Studio PC Daemon completely uninstalled." -ForegroundColor Green
