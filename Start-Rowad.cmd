@echo off
setlocal
where pwsh.exe >nul 2>&1
if errorlevel 1 (
  echo PowerShell 7 is required to start the local Rowad development stack.
  pause
  exit /b 1
)
pwsh.exe -NoProfile -File "%~dp0Start-Rowad.ps1"
if errorlevel 1 (
  echo Rowad did not start. Review the error above; no success was assumed.
  pause
  exit /b 1
)
endlocal
