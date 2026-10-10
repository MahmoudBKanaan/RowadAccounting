@echo off
setlocal
title Rowad production launcher
set "ROWAD_PWSH="
if exist "%ProgramFiles%\PowerShell\7\pwsh.exe" set "ROWAD_PWSH=%ProgramFiles%\PowerShell\7\pwsh.exe"
if not defined ROWAD_PWSH (
  where pwsh.exe >nul 2>&1
  if not errorlevel 1 set "ROWAD_PWSH=pwsh.exe"
)
if not defined ROWAD_PWSH if exist "%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\native\powershell\pwsh.exe" set "ROWAD_PWSH=%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\native\powershell\pwsh.exe"
if not defined ROWAD_PWSH (
  echo ERROR: PowerShell 7 is required. Install it and try again.
  pause
  exit /b 1
)
"%ROWAD_PWSH%" -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-Rowad-Production.ps1" %*
set "ROWAD_RESULT=%ERRORLEVEL%"
echo.
if "%ROWAD_RESULT%"=="0" echo Requested operation completed. See the readiness report above.
if "%ROWAD_RESULT%"=="2" echo Requested operation completed with backup warnings. See the report above.
if "%ROWAD_RESULT%"=="1" echo Production startup failed. Review the message above.
pause
exit /b %ROWAD_RESULT%
