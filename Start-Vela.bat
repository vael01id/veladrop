@echo off
setlocal
set "ROOT=%~dp0"
set "DESKTOP=%ROOT%desktop"
set "ELECTRON=%DESKTOP%\node_modules\electron\dist\electron.exe"
set "MAIN=%DESKTOP%\dist-electron\main.cjs"

if not exist "%ELECTRON%" (
  echo [Vela] Electron tidak ditemukan di "%ELECTRON%". Jalankan npm install di folder desktop.
  pause
  exit /b 1
)
if not exist "%MAIN%" (
  echo [Vela] Build tidak ditemukan di "%MAIN%". Jalankan npm run build di folder desktop.
  pause
  exit /b 1
)

REM Stop ONLY previous Vela processes (never touch other Electron apps or Explorer)
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-CimInstance Win32_Process | Where-Object { ($_.Name -ieq 'electron.exe' -and $_.CommandLine -like '*Vela*dist-electron*main.cjs*') -or ($_.Name -ieq 'vela-win32.exe' -and $_.CommandLine -like '*Vela*') } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }" >nul 2>&1

REM Launch Vela cleanly detached (no /B console lock)
start "" /D "%DESKTOP%" "%ELECTRON%" "%MAIN%"
exit /b 0
