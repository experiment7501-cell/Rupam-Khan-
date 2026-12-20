<#
.SYNOPSIS
  JARVIS V7.5 Sky-Mode - Desktop Home-Screen Manual ON/OFF Toggle (PS 5.1, 7-bit ASCII).
.DESCRIPTION
  Stops ONLY JARVIS's verified PID + CommandLine match, toggles manual_enabled in
  jarvis_daemon.pid.json, adds/removes the Startup shortcut via [Environment]::GetFolderPath,
  and displays a clean ASCII status notification.
#>
[CmdletBinding()]
param(
    [switch]$DryRun,
    [int]$WssPort = 47822,
    [int]$UdpPort = 47821
)

$ErrorActionPreference = "Stop"

$InstallRoot  = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$AppDir       = Join-Path $InstallRoot "app"
$VenvPythonw  = Join-Path $InstallRoot ".venv\Scripts\pythonw.exe"
$DaemonScript = Join-Path $AppDir "jarvis_pc_daemon.py"
$PidFile      = Join-Path $AppDir "jarvis_daemon.pid.json"
$StartupDir   = [Environment]::GetFolderPath("Startup")
$StartupLnk   = Join-Path $StartupDir "JARVIS_PC_Daemon.lnk"

function Show-StatusMessage {
    param([string]$Text)
    Write-Host $Text
    if (-not $DryRun) {
        try {
            $wsh = New-Object -ComObject WScript.Shell
            [void]$wsh.Popup($Text, 3, "JARVIS Sky-Mode", 64)
        } catch {}
    }
}

if ($DryRun) {
    Write-Host "[DRY-RUN] Toggle Script OK | StartupLink=$StartupLnk | PidFile=$PidFile"
    exit 0
}

if (-not (Test-Path $VenvPythonw)) {
    Show-StatusMessage "JARVIS Sky-Mode needs repair (.venv missing). Please re-run install_jarvis_pc.ps1."
    exit 1
}

$runningPid = 0
$meta = @{}
if (Test-Path $PidFile) {
    try {
        $raw = Get-Content -Path $PidFile -Raw | ConvertFrom-Json
        if ($raw.pid) { $runningPid = [int]$raw.pid }
        $raw.PSObject.Properties | ForEach-Object { $meta[$_.Name] = $_.Value }
    } catch {}
}

$isRunning = $false
if ($runningPid -gt 0) {
    try {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$runningPid" -ErrorAction SilentlyContinue
        if ($proc -and $proc.CommandLine -and $proc.CommandLine -like "*jarvis_pc_daemon*") {
            $isRunning = $true
        }
    } catch {}
}

if ($isRunning) {
    try { Stop-Process -Id $runningPid -Force -ErrorAction SilentlyContinue } catch {}
    $meta["pid"] = 0
    $meta["create_time"] = 0
    $meta["install_dir"] = $AppDir
    $meta["manual_enabled"] = $false
    ($meta | ConvertTo-Json -Depth 4) | Set-Content -Path $PidFile -Encoding Ascii
    if (Test-Path $StartupLnk) { Remove-Item -Path $StartupLnk -Force -ErrorAction SilentlyContinue }
    Show-StatusMessage "JARVIS Sky-Mode: OFF (Auto-start paused)"
} else {
    $meta["install_dir"] = $AppDir
    $meta["manual_enabled"] = $true
    ($meta | ConvertTo-Json -Depth 4) | Set-Content -Path $PidFile -Encoding Ascii
    if ($StartupDir) {
        $wsh = New-Object -ComObject WScript.Shell
        $sc = $wsh.CreateShortcut($StartupLnk)
        $sc.TargetPath = $VenvPythonw
        $sc.Arguments = "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort"
        $sc.WorkingDirectory = $AppDir
        $sc.WindowStyle = 7
        $sc.Description = "JARVIS Sky-Mode Background Auto-Start"
        $sc.Save()
    }
    Start-Process -FilePath $VenvPythonw -ArgumentList "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
    Show-StatusMessage "JARVIS Sky-Mode: ON (Auto-connecting to Phone)"
}
