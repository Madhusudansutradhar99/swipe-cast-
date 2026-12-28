$ErrorActionPreference = 'Stop'
$Host.UI.RawUI.WindowTitle = 'SwipeCast Pro + OmniPad Pro - Instant Installer'
Write-Host ''
Write-Host '========================================================' -ForegroundColor Cyan
Write-Host '   SwipeCast Pro Studio + OmniPad Pro (Warning-Free)    ' -ForegroundColor White
Write-Host '========================================================' -ForegroundColor Cyan
Write-Host ''

$destRoot = Join-Path $env:LOCALAPPDATA 'SwipeCastPro'
$zipUrl   = 'https://swipe-cast.vercel.app/SwipeCastPro_PC.zip'
$zipFile  = Join-Path $env:TEMP 'SwipeCastPro_PC.zip'

Write-Host '[1/4] Downloading SwipeCast Pro bundle...' -ForegroundColor Yellow
New-Item -ItemType Directory -Force -Path $destRoot | Out-Null
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType](3072 -bor 12288) } catch { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 }
Invoke-WebRequest -Uri $zipUrl -OutFile $zipFile -UseBasicParsing

Write-Host '[2/4] Extracting files to ' $destRoot '...' -ForegroundColor Yellow
Expand-Archive -Path $zipFile -DestinationPath $destRoot -Force
Remove-Item -Path $zipFile -Force -ErrorAction SilentlyContinue

# Unblock extracted files just in case any Zone.Identifier exists
Get-ChildItem -Path $destRoot -Recurse -File -ErrorAction SilentlyContinue | Unblock-File -ErrorAction SilentlyContinue

$swipeDir = Join-Path $destRoot 'swipecast-pro'
$omniDir  = Join-Path $destRoot 'omnipad-pro'

Write-Host '[3/4] Checking Python & Glassmorphic UI packages...' -ForegroundColor Yellow
$pyCandidates = @(
    "$env:USERPROFILE\anaconda3\python.exe",
    "$env:USERPROFILE\miniconda3\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python313\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python311\python.exe",
    "$env:LOCALAPPDATA\Programs\Python\Python310\python.exe"
)
$py = $pyCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $py) {
    $cmdPy = Get-Command python -ErrorAction SilentlyContinue
    if ($cmdPy) { $py = $cmdPy.Source }
}
if (-not $py) {
    Write-Host '  Python not found. Installing Python 3.12 via winget...' -ForegroundColor DarkYellow
    try {
        winget install -e --id Python.Python.3.12 --silent --accept-package-agreements --accept-source-agreements | Out-Null
        $py = "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe"
        if (-not (Test-Path $py)) { $py = $null }
    } catch {}
}
if ($py) {
    Write-Host "  Using Python: $py" -ForegroundColor Green
    & $py -c "import PySide6, aiohttp, qrcode, PIL" 2>$null
    if ($LASTEXITCODE -ne 0) {
        Write-Host '  Installing UI packages (PySide6, aiohttp, qrcode, pillow, psutil)...' -ForegroundColor Yellow
        & $py -m pip install --quiet --disable-pip-version-check PySide6 aiohttp qrcode pillow psutil
    }
}

Write-Host '[4/4] Creating Desktop Shortcuts & Launching SwipeCast Pro...' -ForegroundColor Yellow
$desktop = [Environment]::GetFolderPath('Desktop')
$programs = [Environment]::GetFolderPath('Programs')
$ws = New-Object -ComObject WScript.Shell

$exePath = Join-Path $swipeDir 'SwipeCastPro.exe'
$icoPath = Join-Path $swipeDir 'assets\swipecast.ico'
foreach ($dir in @($desktop, $programs)) {
    $sc = $ws.CreateShortcut((Join-Path $dir 'SwipeCast Pro.lnk'))
    $sc.TargetPath = $exePath
    $sc.WorkingDirectory = $swipeDir
    if (Test-Path $icoPath) { $sc.IconLocation = $icoPath }
    $sc.Save()
}

$omniBat = Join-Path $omniDir 'Start_OmniPad_Admin.bat'
if (Test-Path $omniBat) {
    $sc2 = $ws.CreateShortcut((Join-Path $desktop 'OmniPad Pro.lnk'))
    $sc2.TargetPath = $omniBat
    $sc2.WorkingDirectory = $omniDir
    $sc2.IconLocation = 'C:\Windows\System32\imageres.dll,109'
    $sc2.Save()
}

Write-Host ''
Write-Host 'Setup Complete! Launching SwipeCast Pro Studio...' -ForegroundColor Green
if (Test-Path $exePath) {
    Start-Process -FilePath $exePath -WorkingDirectory $swipeDir
} else {
    Start-Process -FilePath (Join-Path $swipeDir 'start_swipecast.bat') -WorkingDirectory $swipeDir
}
Start-Sleep -Seconds 2
