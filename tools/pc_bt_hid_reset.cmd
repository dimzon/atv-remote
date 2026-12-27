@echo off
rem Run as Administrator to restart the Windows Bluetooth HID stack without unpairing.
net session >nul 2>&1
if errorlevel 1 (
    powershell.exe -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0pc_bt_hid_reset.ps1"
echo.
pause
