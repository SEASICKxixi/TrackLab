@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -File "%~dp0tools\Check-Phone.ps1"
set "result=%errorlevel%"
echo.
pause
exit /b %result%
