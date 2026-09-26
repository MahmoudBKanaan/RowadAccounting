@echo off
setlocal
title Rowad development launcher
echo Starting Rowad. This window will show progress and stay open.
echo.
set "ROWAD_PWSH="
if exist "%ProgramFiles%\PowerShell\7\pwsh.exe" set "ROWAD_PWSH=%ProgramFiles%\PowerShell\7\pwsh.exe"
if not defined ROWAD_PWSH (
  where pwsh.exe >nul 2>&1
  if not errorlevel 1 set "ROWAD_PWSH=pwsh.exe"
)
if not defined ROWAD_PWSH if exist "%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\native\powershell\pwsh.exe" set "ROWAD_PWSH=%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\native\powershell\pwsh.exe"
if not defined ROWAD_PWSH (
  echo ERROR: PowerShell 7 was not found. Install PowerShell 7 or launch Rowad from Codex.
  echo.
  pause
  exit /b 1
)
"%ROWAD_PWSH%" -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-Rowad.ps1" %*
set "ROWAD_RESULT=%ERRORLEVEL%"
if not "%ROWAD_RESULT%"=="0" (
  echo.
  echo Rowad did not start. Review the error above.
) else (
  echo.
  echo Rowad is ready. Press any key to close this launcher; the service stays running.
)
echo.
pause
exit /b %ROWAD_RESULT%
endlocal
