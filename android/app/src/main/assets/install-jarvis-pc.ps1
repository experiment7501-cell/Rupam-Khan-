#Requires -Version 5.1
<#
.SYNOPSIS
  JARVIS PC Automation Bridge — One-Command Windows Setup (v4.2)
.DESCRIPTION
  Automatically installs Python 3.12 (if needed), creates an isolated virtual environment
  with all PC automation libraries, configures silent Windows login auto-start, and starts
  the JARVIS PC Bridge with one universal address + security token for both PC Website & Android APK.
#>
param(
    [string]$SourceBaseUrl = 'https://ais-pre-z3zzxe47pyl5yji66pavqz-638226836144.asia-southeast1.run.app',
    [int]$Port = 8765,
    [switch]$LocalOnly,
    [switch]$ResetToken,
    [switch]$NoAutoStart
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

if ($false -and -not $PSBoundParameters.ContainsKey('LocalOnly')) {
    $LocalOnly = [System.Management.Automation.SwitchParameter]::new($true)
}

$InstallDir = Join-Path $env:LOCALAPPDATA 'JarvisPCBridge'
$VenvDir = Join-Path $InstallDir 'venv'
$BridgeScriptPath = Join-Path $InstallDir 'jarvis_os_bridge.py'
$ConfigPath = Join-Path $InstallDir 'config.json'
$PidPath = Join-Path $InstallDir 'bridge.pid'
$VbsLauncherPath = Join-Path $InstallDir 'start-jarvis-bridge.vbs'
$EmbeddedBridgeBase64 = ''
$PythonDownloadVersion = '3.12.10'
$RequiredPackages = @(
    'pyautogui',
    'psutil',
    'pyperclip',
    'pygetwindow',
    'pillow',
    'mss',
    'pycaw',
    'comtypes',
    'screen-brightness-control'
)

function Write-Step([string]$Step, [string]$Message) {
    Write-Host ""
    Write-Host "[$Step] $Message" -ForegroundColor Cyan
}

function Write-Ok([string]$Message) {
    Write-Host "  [OK] $Message" -ForegroundColor Green
}

function Write-Warn([string]$Message) {
    Write-Host "  [!] $Message" -ForegroundColor Yellow
}

function Write-Utf8NoBom([string]$Path, [string]$Content) {
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

function Test-RealCompatiblePython([string]$ExePath) {
    if ([string]::IsNullOrWhiteSpace($ExePath)) { return $false }
    if (-not (Test-Path -LiteralPath $ExePath -PathType Leaf)) { return $false }
    if ($ExePath -match '\\WindowsApps\\') { return $false }
    try {
        $ver = & $ExePath -c "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')" 2>$null
        if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($ver)) { return $false }
        $parts = $ver.Trim().Split('.')
        if ($parts.Length -lt 2) { return $false }
        $maj = [int]$parts[0]
        $min = [int]$parts[1]
        # Pin Python 3.10 - 3.12 for guaranteed pre-built Windows binary wheels (pycaw/comtypes/pillow/mss)
        return ($maj -eq 3 -and $min -ge 10 -and $min -le 12)
    } catch {
        return $false
    }
}

function Find-CompatiblePython {
    # 1. Check Windows py launcher for exact 3.12 first, then 3.11 / 3.10
    if (Get-Command py -ErrorAction SilentlyContinue) {
        foreach ($verFlag in @('-3.12', '-3.11', '-3.10')) {
            try {
                $found = & py $verFlag -c "import sys; print(sys.executable)" 2>$null
                if ($LASTEXITCODE -eq 0 -and (Test-RealCompatiblePython ($found | Select-Object -First 1))) {
                    return ($found | Select-Object -First 1).Trim()
                }
            } catch {}
        }
    }

    # 2. Check standard per-user and system install directories
    $candidatePaths = @(
        (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python312\python.exe'),
        'C:\Program Files\Python312\python.exe',
        (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python311\python.exe'),
        'C:\Program Files\Python311\python.exe',
        (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python310\python.exe'),
        'C:\Program Files\Python310\python.exe'
    )
    foreach ($p in $candidatePaths) {
        if (Test-RealCompatiblePython $p) {
            return $p
        }
    }

    # 3. Check PATH (strictly skipping WindowsApps Store alias stub)
    foreach ($cmdName in @('python', 'python3')) {
        try {
            $cmds = Get-Command $cmdName -All -ErrorAction SilentlyContinue
            foreach ($c in $cmds) {
                if ($c.Source -and (Test-RealCompatiblePython $c.Source)) {
                    return $c.Source
                }
            }
        } catch {}
    }

    return $null
}

function Install-ExactPython312 {
    Write-Warn "Python 3.12 not found. Installing Python $PythonDownloadVersion silently (per-user, no Admin needed)..."

    # Try winget first if present
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        try {
            Write-Host "  Installing via winget (Python.Python.3.12)..." -ForegroundColor DarkGray
            $wgArgs = @(
                'install', '--id', 'Python.Python.3.12', '--exact',
                '--silent', '--scope', 'user',
                '--accept-package-agreements', '--accept-source-agreements'
            )
            $proc = Start-Process -FilePath 'winget' -ArgumentList $wgArgs -Wait -PassThru -NoNewWindow
            if ($proc.ExitCode -eq 0) {
                $detected = Find-CompatiblePython
                if ($detected) { return $detected }
            }
        } catch {
            Write-Warn "winget step skipped; falling back to official python.org installer."
        }
    }

    # Direct official python.org silent per-user installer fallback
    $arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'arm64' } else { 'amd64' }
    $installerName = "python-$PythonDownloadVersion-$arch.exe"
    $installerUrl = "https://www.python.org/ftp/python/$PythonDownloadVersion/$installerName"
    $tempInstaller = Join-Path $env:TEMP $installerName

    Write-Host "  Downloading official Python $PythonDownloadVersion ($arch) from python.org..." -ForegroundColor DarkGray
    Invoke-WebRequest -Uri $installerUrl -OutFile $tempInstaller -UseBasicParsing

    Write-Host "  Running silent per-user Python installation (this takes ~30-60 seconds)..." -ForegroundColor DarkGray
    $installArgs = '/quiet InstallAllUsers=0 PrependPath=1 Include_pip=1 Include_launcher=1 Include_test=0 Shortcuts=0'
    $p = Start-Process -FilePath $tempInstaller -ArgumentList $installArgs -Wait -PassThru
    Remove-Item -LiteralPath $tempInstaller -Force -ErrorAction SilentlyContinue

    if ($p.ExitCode -ne 0) {
        throw "Python $PythonDownloadVersion silent installation exited with code $($p.ExitCode)."
    }

    $detectedAfter = Find-CompatiblePython
    if (-not $detectedAfter) {
        throw "Python $PythonDownloadVersion installed, but python.exe could not be located. Please reopen PowerShell and re-run."
    }
    return $detectedAfter
}

function New-RandomBridgeToken([int]$Length = 24) {
    $chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] $Length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $sb = New-Object System.Text.StringBuilder
    for ($i = 0; $i -lt $Length; $i++) {
        [void]$sb.Append($chars[$bytes[$i] % $chars.Length])
    }
    return $sb.ToString()
}

function Stop-ExistingBridge {
    if (Test-Path -LiteralPath $PidPath) {
        try {
            $oldPid = [int](Get-Content -LiteralPath $PidPath -Raw).Trim()
            if ($oldPid -gt 0) {
                $proc = Get-Process -Id $oldPid -ErrorAction SilentlyContinue
                if ($proc -and $proc.ProcessName -match '^python') {
                    Stop-Process -Id $oldPid -Force -ErrorAction SilentlyContinue
                    Start-Sleep -Milliseconds 300
                }
            }
        } catch {}
    }
    # Also stop any stray jarvis_os_bridge.py process owned by current user
    try {
        $matches = Get-CimInstance Win32_Process -Filter "Name LIKE 'python%'" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -and $_.CommandLine -like '*jarvis_os_bridge.py*' }
        foreach ($m in $matches) {
            Stop-Process -Id $m.ProcessId -Force -ErrorAction SilentlyContinue
        }
        if ($matches) { Start-Sleep -Milliseconds 300 }
    } catch {}
}

function Get-PrimaryLanIp {
    try {
        $udp = New-Object System.Net.Sockets.UdpClient
        $udp.Connect('8.8.8.8', 80)
        $ip = $udp.Client.LocalEndPoint.Address.IPAddressToString
        $udp.Close()
        if ($ip -and $ip -notlike '127.*' -and $ip -notlike '169.254.*') {
            return $ip
        }
    } catch {}
    return $null
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  JARVIS PC AUTOMATION BRIDGE — ONE-COMMAND SETUP (v4.2)" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan

New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null

# STEP 1: Python 3.12 Verification / Auto-Install
Write-Step "1/5" "Checking exact Python runtime (3.10 - 3.12)..."
$VenvPython = Join-Path $VenvDir 'Scripts\python.exe'
$VenvPythonw = Join-Path $VenvDir 'Scripts\pythonw.exe'
$BasePython = Find-CompatiblePython
if (-not $BasePython) {
    $BasePython = Install-ExactPython312
}
$pyVersionStr = (& $BasePython --version 2>&1) -join ' '
Write-Ok "Using $pyVersionStr ($BasePython)"

# STEP 2: Isolated Virtual Environment + Automation Packages
Write-Step "2/5" "Preparing isolated virtual environment & PC automation packages..."
if (-not (Test-RealCompatiblePython $VenvPython)) {
    if (Test-Path -LiteralPath $VenvDir) {
        Remove-Item -LiteralPath $VenvDir -Recurse -Force -ErrorAction SilentlyContinue
    }
    & $BasePython -m venv $VenvDir
    if (-not (Test-Path -LiteralPath $VenvPython)) {
        throw "Failed to create virtual environment at $VenvDir."
    }
}
Write-Ok "Virtual environment ready at $VenvDir"

Write-Host "  Installing all PC automation packages (pyautogui, mss, pillow, pycaw, psutil, brightness)..." -ForegroundColor DarkGray
& $VenvPython -m pip install --upgrade pip --disable-pip-version-check --quiet 2>$null | Out-Null
& $VenvPython -m pip install --upgrade --disable-pip-version-check --quiet @RequiredPackages
if ($LASTEXITCODE -ne 0) {
    Write-Warn "Batch install had a warning; installing packages individually for resilience..."
    foreach ($pkg in $RequiredPackages) {
        & $VenvPython -m pip install --upgrade --disable-pip-version-check --quiet $pkg
        if ($LASTEXITCODE -ne 0) {
            Write-Warn "Optional package '$pkg' could not be installed (core Windows fallback will still work)."
        }
    }
}
Write-Ok "PC automation libraries installed."

# STEP 3: Write jarvis_os_bridge.py + persistent config.json + helper scripts
Write-Step "3/5" "Installing JARVIS OS Bridge v4.2 & persistent configuration..."
if (-not [string]::IsNullOrWhiteSpace($EmbeddedBridgeBase64)) {
    $scriptBytes = [System.Convert]::FromBase64String($EmbeddedBridgeBase64)
    [System.IO.File]::WriteAllBytes($BridgeScriptPath, $scriptBytes)
    Write-Ok "Extracted embedded jarvis_os_bridge.py (v4.2)."
} else {
    $bridgeDownloadUrl = ($SourceBaseUrl.TrimEnd('/')) + '/jarvis_os_bridge.py'
    Write-Host "  Downloading jarvis_os_bridge.py from $bridgeDownloadUrl..." -ForegroundColor DarkGray
    $downloadedScript = Invoke-RestMethod -Uri $bridgeDownloadUrl -UseBasicParsing
    if ([string]::IsNullOrWhiteSpace($downloadedScript) -or ($downloadedScript -notmatch 'BRIDGE_VERSION')) {
        throw "Downloaded bridge script from $bridgeDownloadUrl appears invalid. Please try downloading the standalone .ps1 installer from JARVIS Settings."
    }
    Write-Utf8NoBom $BridgeScriptPath $downloadedScript
    Write-Ok "Downloaded latest jarvis_os_bridge.py."
}

# Preserve existing token across updates unless -ResetToken is explicitly passed
$ExistingToken = ''
if ((Test-Path -LiteralPath $ConfigPath) -and (-not $ResetToken)) {
    try {
        $prevCfg = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
        if ($prevCfg -and $prevCfg.token) {
            $ExistingToken = [string]$prevCfg.token
        }
    } catch {}
}

$UseUniversalLan = -not $LocalOnly.IsPresent
$BindHost = if ($UseUniversalLan) { '0.0.0.0' } else { '127.0.0.1' }
$FinalToken = ''
if ($UseUniversalLan) {
    $FinalToken = if ([string]::IsNullOrWhiteSpace($ExistingToken)) { New-RandomBridgeToken 24 } else { $ExistingToken }
}

$ConfigObj = [ordered]@{
    host             = $BindHost
    port             = $Port
    token            = $FinalToken
    universalLanMode = $UseUniversalLan
    bridgeVersion    = '4.2'
    installedAt      = (Get-Date).ToString('o')
}
Write-Utf8NoBom $ConfigPath ($ConfigObj | ConvertTo-Json -Depth 4)
Write-Ok "Saved config.json ($(if ($UseUniversalLan) { 'Universal PC + Android Wi-Fi Mode' } else { 'Localhost Only Mode' }))."

# Silent VBS launcher (zero visible black terminal window)
$PythonRunner = if (Test-Path -LiteralPath $VenvPythonw) { $VenvPythonw } else { $VenvPython }
$vbsContent = @"
Set WshShell = CreateObject("WScript.Shell")
WshShell.CurrentDirectory = "$InstallDir"
WshShell.Run """$PythonRunner"" ""$BridgeScriptPath""", 0, False
"@
Write-Utf8NoBom $VbsLauncherPath $vbsContent

# Helper batch & uninstall scripts
$startBat = "@echo off`r`nwscript.exe `"$VbsLauncherPath`"`r`necho JARVIS PC Bridge started silently in the background.`r`n"
Write-Utf8NoBom (Join-Path $InstallDir 'Start-JarvisBridge.bat') $startBat

$stopBat = @"
@echo off
powershell -NoProfile -ExecutionPolicy Bypass -Command "if (Test-Path '$PidPath') { `$p = Get-Content '$PidPath' -Raw; Stop-Process -Id ([int]`$p.Trim()) -Force -ErrorAction SilentlyContinue }; Get-CimInstance Win32_Process -Filter `"Name LIKE 'python%'`" | Where-Object { `$_.CommandLine -like '*jarvis_os_bridge.py*' } | ForEach-Object { Stop-Process -Id `$_.ProcessId -Force -ErrorAction SilentlyContinue }"
echo JARVIS PC Bridge stopped.
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Stop-JarvisBridge.bat') $stopBat

$showInfoBat = @"
@echo off
powershell -NoProfile -ExecutionPolicy Bypass -Command "`$c = Get-Content '$ConfigPath' -Raw | ConvertFrom-Json; `$hdr = @{}; if (`$c.token) { `$hdr['X-Bridge-Token'] = `$c.token }; `$h = Invoke-RestMethod -Uri ('http://127.0.0.1:' + `$c.port + '/health') -Headers `$hdr -ErrorAction SilentlyContinue; `$addr = if (`$h -and `$h.universalUrl) { `$h.universalUrl } else { 'http://127.0.0.1:' + `$c.port }; Write-Host ''; Write-Host 'JARVIS PC Bridge Info' -ForegroundColor Cyan; Write-Host ('  Address : ' + `$addr) -ForegroundColor Green; if (`$c.token) { Write-Host ('  Token   : ' + `$c.token) -ForegroundColor Yellow }; Write-Host ''; Pause"
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Show-JarvisAddress.bat') $showInfoBat

$uninstallPs1 = @"
Write-Host 'Stopping JARVIS PC Bridge...' -ForegroundColor Yellow
if (Test-Path '$PidPath') {
    try { Stop-Process -Id ([int](Get-Content '$PidPath' -Raw).Trim()) -Force -ErrorAction SilentlyContinue } catch {}
}
Get-CimInstance Win32_Process -Filter "Name LIKE 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { `$_.CommandLine -like '*jarvis_os_bridge.py*' } |
    ForEach-Object { Stop-Process -Id `$_.ProcessId -Force -ErrorAction SilentlyContinue }
Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'JarvisPCBridge' -ErrorAction SilentlyContinue
try { Remove-NetFirewallRule -DisplayName 'JARVIS PC Bridge (TCP $Port)' -ErrorAction SilentlyContinue } catch {}
Write-Host 'Removed startup entry. Deleting $InstallDir...' -ForegroundColor Yellow
Start-Sleep -Milliseconds 400
Remove-Item -LiteralPath '$InstallDir' -Recurse -Force -ErrorAction SilentlyContinue
Write-Host 'JARVIS PC Bridge uninstalled cleanly.' -ForegroundColor Green
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Uninstall-JarvisBridge.ps1') $uninstallPs1

# STEP 4: Silent Windows Login Auto-Start + Private Network Firewall Check
Write-Step "4/5" "Configuring silent Windows login auto-start..."
if (-not $NoAutoStart.IsPresent) {
    $runKeyPath = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
    $startupCmd = "wscript.exe `"$VbsLauncherPath`""
    Set-ItemProperty -Path $runKeyPath -Name 'JarvisPCBridge' -Value $startupCmd
    Write-Ok "Silent Windows login auto-start registered (HKCU Run -> pythonw.exe)."
} else {
    Write-Warn "Skipped Windows login auto-start (-NoAutoStart)."
}

$FirewallConfigured = $false
if ($UseUniversalLan) {
    $isAdmin = ([Security.Principal.WindowsPrincipal] [Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    $ruleName = "JARVIS PC Bridge (TCP $Port)"
    $existingRule = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue
    if ($existingRule) {
        $FirewallConfigured = $true
        Write-Ok "Windows Firewall Private-network rule already active for TCP $Port."
    } elseif ($isAdmin) {
        try {
            New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Protocol TCP -LocalPort $Port -Profile Private -Action Allow -ErrorAction Stop | Out-Null
            $FirewallConfigured = $true
            Write-Ok "Added Windows Firewall rule for Private Wi-Fi (TCP $Port)."
        } catch {
            Write-Warn "Could not add Firewall rule automatically. Allow Python when Windows Firewall prompts."
        }
    } else {
        Write-Warn "Non-admin shell: if Windows Firewall pops up, allow 'Private networks' so your Android APK on Wi-Fi can connect."
    }
}

# STEP 5: Restart Bridge Silently & Verify Live /health
Write-Step "5/5" "Starting JARVIS PC Bridge silently & verifying connection..."
Stop-ExistingBridge
Start-Process -FilePath 'wscript.exe' -ArgumentList "`"$VbsLauncherPath`"" -WorkingDirectory $InstallDir

$healthResp = $null
$healthHeaders = @{}
if (-not [string]::IsNullOrWhiteSpace($FinalToken)) {
    $healthHeaders['X-Bridge-Token'] = $FinalToken
}

for ($attempt = 1; $attempt -le 24; $attempt++) {
    Start-Sleep -Milliseconds 500
    try {
        $healthResp = Invoke-RestMethod -Uri "http://127.0.0.1:${Port}/health" -Headers $healthHeaders -TimeoutSec 2 -UseBasicParsing
        if ($healthResp -and $healthResp.status -eq 'ok') {
            break
        }
    } catch {}
}

if (-not $healthResp -or $healthResp.status -ne 'ok') {
    $logFile = Join-Path $InstallDir 'bridge.log'
    Write-Host ""
    Write-Host "  [ERROR] Bridge did not respond on http://127.0.0.1:${Port}/health within 12 seconds." -ForegroundColor Red
    if (Test-Path -LiteralPath $logFile) {
        Write-Host "  Recent log output ($logFile):" -ForegroundColor Yellow
        Get-Content -LiteralPath $logFile -Tail 20 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray }
    }
    throw "Bridge failed to start. Check $logFile."
}

$PrimaryLanIp = if ($healthResp.localIps -and $healthResp.localIps.Count -gt 0) {
    $healthResp.localIps[0]
} else {
    Get-PrimaryLanIp
}

$UniversalAddress = if ($UseUniversalLan -and $PrimaryLanIp) {
    "http://${PrimaryLanIp}:${Port}"
} else {
    "http://127.0.0.1:${Port}"
}

$capNames = @()
if ($healthResp.capabilities) {
    if ($healthResp.capabilities.screenVision) { $capNames += 'Screen Vision' }
    if ($healthResp.capabilities.windowControl) { $capNames += 'Windows' }
    if ($healthResp.capabilities.mouseKeyboard) { $capNames += 'Mouse & Keyboard' }
    if ($healthResp.capabilities.audioControl) { $capNames += 'Audio' }
    if ($healthResp.capabilities.brightnessControl) { $capNames += 'Brightness' }
    if ($healthResp.capabilities.systemStats) { $capNames += 'System Stats' }
    if ($healthResp.capabilities.mcp) { $capNames += 'MCP' }
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  JARVIS PC AUTOMATION BRIDGE IS READY (v$($healthResp.version))" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
if ($UseUniversalLan) {
    Write-Host "  ONE ADDRESS (Paste in BOTH PC Website & Android APK):" -ForegroundColor White
    Write-Host "    $UniversalAddress" -ForegroundColor Cyan
    Write-Host ""
    Write-Host "  BRIDGE TOKEN (Paste in BOTH PC Website & Android APK):" -ForegroundColor White
    Write-Host "    $FinalToken" -ForegroundColor Yellow
} else {
    Write-Host "  PC LOCALHOST ADDRESS:" -ForegroundColor White
    Write-Host "    http://127.0.0.1:${Port}" -ForegroundColor Cyan
}
Write-Host ""
Write-Host "  Auto-Start on Windows Login : $(if (-not $NoAutoStart.IsPresent) { 'ENABLED (Silent Background)' } else { 'Manual' })" -ForegroundColor Gray
Write-Host "  Active Capabilities         : $($capNames -join ', ')" -ForegroundColor Gray
Write-Host "  Install Folder              : $InstallDir" -ForegroundColor DarkGray
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
Write-Host "Next step: Paste the Address$(if ($UseUniversalLan) { ' and Bridge Token' } else { '' }) into JARVIS Settings -> Desktop PC Automation and tap 'Test Bridge'." -ForegroundColor White
Write-Host ""
