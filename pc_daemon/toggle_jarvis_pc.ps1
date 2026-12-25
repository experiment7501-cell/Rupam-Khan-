<#
.SYNOPSIS
  Jovin PC Companion - Desktop Home-Screen Manual ON/OFF Toggle (PS 5.1, 7-bit ASCII).
.DESCRIPTION
  Stops ONLY Jovin's verified PID + CommandLine match, toggles manual_enabled in
  jarvis_daemon.pid.json, updates interactive auto-start / Startup link cleanly,
  and displays a clean ASCII status notification.
#>
[CmdletBinding()]
param(
    [switch]$DryRun,
    [int]$WssPort = 47822,
    [int]$UdpPort = 47821
)

$ErrorActionPreference = "Stop"

$InstallRoot      = Join-Path $env:LOCALAPPDATA "JarvisPcDaemon"
$AppDir           = Join-Path $InstallRoot "app"
$VenvPythonw      = Join-Path $InstallRoot ".venv\Scripts\pythonw.exe"
$DaemonScript     = Join-Path $AppDir "jarvis_pc_daemon.py"
$PidFile          = Join-Path $AppDir "jarvis_daemon.pid.json"
$DataPidFile      = Join-Path $InstallRoot "jarvis_daemon.pid.json"
$StartupDir       = [Environment]::GetFolderPath("Startup")
$StartupLnk       = Join-Path $StartupDir "Jovin_PC_Daemon.lnk"
$LegacyStartupLnk = Join-Path $StartupDir "JARVIS_PC_Daemon.lnk"
$AutoStartTask    = "Jovin_PC_Daemon_AutoStart"

function Show-StatusMessage {
    param([string]$Text)
    Write-Host $Text
    if (-not $DryRun) {
        try {
            $wsh = New-Object -ComObject WScript.Shell
            [void]$wsh.Popup($Text, 3, "Jovin PC Companion", 64)
        } catch {}
    }
}

function Find-RunningJovinPids {
    $pids = New-Object System.Collections.Generic.HashSet[int]
    foreach ($pf in @($PidFile, $DataPidFile)) {
        if (Test-Path $pf) {
            try {
                $raw = Get-Content -Path $pf -Raw | ConvertFrom-Json
                if ($raw.pid -and ([int]$raw.pid -gt 0)) { [void]$pids.Add([int]$raw.pid) }
            } catch {}
        }
    }
    try {
        $procs = Get-CimInstance Win32_Process -Filter "CommandLine LIKE '%jarvis_pc_daemon.py%'" -ErrorAction SilentlyContinue
        foreach ($p in $procs) {
            if ($p.ProcessId -and ([int]$p.ProcessId -ne $PID)) {
                [void]$pids.Add([int]$p.ProcessId)
            }
        }
    } catch {}
    $verified = @()
    foreach ($cand in $pids) {
        try {
            $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$cand" -ErrorAction SilentlyContinue
            if ($proc -and $proc.CommandLine -and ($proc.CommandLine -like "*jarvis_pc_daemon.py*")) {
                $verified += [int]$cand
            }
        } catch {}
    }
    return $verified
}

if ($DryRun) {
    Write-Host "[DRY-RUN] Toggle Script OK | StartupLink=$StartupLnk | Task=$AutoStartTask | PidFile=$PidFile"
    exit 0
}

if (-not (Test-Path $VenvPythonw)) {
    Show-StatusMessage "Jovin needs repair (.venv missing). Please re-run the Jovin PC installer."
    exit 1
}

$meta = @{}
if (Test-Path $PidFile) {
    try {
        $raw = Get-Content -Path $PidFile -Raw | ConvertFrom-Json
        $raw.PSObject.Properties | ForEach-Object { $meta[$_.Name] = $_.Value }
    } catch {}
}

$runningPids = Find-RunningJovinPids
if ($runningPids.Count -gt 0) {
    foreach ($rp in $runningPids) {
        try { Stop-Process -Id $rp -Force -ErrorAction SilentlyContinue } catch {}
    }
    $meta["pid"] = 0
    $meta["create_time"] = 0
    $meta["install_dir"] = $AppDir
    $meta["manual_enabled"] = $false
    ($meta | ConvertTo-Json -Depth 4) | Set-Content -Path $PidFile -Encoding Ascii
    foreach ($lnk in @($StartupLnk, $LegacyStartupLnk)) {
        if (Test-Path $lnk) { Remove-Item -Path $lnk -Force -ErrorAction SilentlyContinue }
    }
    try { Disable-ScheduledTask -TaskName $AutoStartTask -ErrorAction SilentlyContinue | Out-Null } catch {}
    Show-StatusMessage "Jovin: OFF (Auto-start paused)"
} else {
    $meta["install_dir"] = $AppDir
    $meta["manual_enabled"] = $true
    ($meta | ConvertTo-Json -Depth 4) | Set-Content -Path $PidFile -Encoding Ascii
    if (Test-Path $LegacyStartupLnk) { Remove-Item -Path $LegacyStartupLnk -Force -ErrorAction SilentlyContinue }
    $taskEnabled = $false
    try {
        $t = Get-ScheduledTask -TaskName $AutoStartTask -ErrorAction SilentlyContinue
        if ($t) {
            Enable-ScheduledTask -TaskName $AutoStartTask -ErrorAction Stop | Out-Null
            $taskEnabled = $true
        }
    } catch {}
    if (-not $taskEnabled -and $StartupDir) {
        $wsh = New-Object -ComObject WScript.Shell
        $sc = $wsh.CreateShortcut($StartupLnk)
        $sc.TargetPath = $VenvPythonw
        $sc.Arguments = "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort --boot-delay 15"
        $sc.WorkingDirectory = $AppDir
        $sc.WindowStyle = 7
        $sc.Description = "Jovin PC Companion Auto-Start (15s Boot Delay)"
        $sc.Save()
    }
    Start-Process -FilePath $VenvPythonw -ArgumentList "`"$DaemonScript`" --data-dir `"$InstallRoot`" --port $WssPort --udp-port $UdpPort" -WorkingDirectory $AppDir
    Show-StatusMessage "Jovin: ON (Running silently in System Tray)"
}
