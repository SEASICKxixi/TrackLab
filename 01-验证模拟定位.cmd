@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -File "%~dp0Start-Test.ps1" -Example
if errorlevel 1 (
    echo.
    echo TrackLab could not start. See details above.
    pause
    exit /b 1
)
exit /b 0
