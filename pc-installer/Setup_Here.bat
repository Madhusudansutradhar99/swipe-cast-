@echo off
title SwipeCast Pro + OmniPad Pro - PC Installer
echo =======================================================
echo   SwipeCast Pro + OmniPad Pro - Auto PC Setup
echo =======================================================
cd /d "%~dp0"
set "PY="
for %%P in (
    "%UserProfile%\anaconda3\python.exe"
    "%LocalAppData%\Programs\Python\Python313\python.exe"
    "%LocalAppData%\Programs\Python\Python312\python.exe"
    "%LocalAppData%\Programs\Python\Python311\python.exe"
    "%LocalAppData%\Programs\Python\Python310\python.exe"
) do if exist %%P set "PY=%%~P"
if not defined PY (
    where python >nul 2>&1 && for /f "delims=" %%i in ('where python') do if not defined PY set "PY=%%i"
)
if not defined PY (
    echo Python not found. Installing Python 3.12 via winget...
    winget install -e --id Python.Python.3.12 --silent --accept-package-agreements --accept-source-agreements
    for %%P in ("%LocalAppData%\Programs\Python\Python312\python.exe") do if exist %%P set "PY=%%~P"
)
if defined PY (
    echo Using Python: %PY%
    echo Checking/Installing required packages (PySide6, aiohttp, qrcode, pillow, psutil)...
    "%PY%" -m pip install --quiet --disable-pip-version-check PySide6 aiohttp qrcode pillow psutil
) else (
    echo Running with built-in standalone SwipeCastPro.exe launcher!
)

echo Creating Desktop shortcuts...
powershell -NoProfile -Command "$d=[Environment]::GetFolderPath('Desktop'); $w=New-Object -ComObject WScript.Shell; $s1=$w.CreateShortcut((Join-Path $d 'SwipeCast Pro.lnk')); $s1.TargetPath='%~dp0swipecast-pro\SwipeCastPro.exe'; $s1.WorkingDirectory='%~dp0swipecast-pro'; $s1.IconLocation='%~dp0swipecast-pro\assets\swipecast.ico'; $s1.Save(); if (Test-Path '%~dp0omnipad-pro\Start_OmniPad_Admin.bat') { $s2=$w.CreateShortcut((Join-Path $d 'OmniPad Pro.lnk')); $s2.TargetPath='%~dp0omnipad-pro\Start_OmniPad_Admin.bat'; $s2.WorkingDirectory='%~dp0omnipad-pro'; $s2.IconLocation='C:\Windows\System32\imageres.dll,109'; $s2.Save() }"

echo Launching SwipeCast Pro!
start "" "%~dp0swipecast-pro\SwipeCastPro.exe"
echo Setup Complete! Shortcuts added to your Desktop.
timeout /t 2 >nul
