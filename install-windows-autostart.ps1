<#
.SYNOPSIS
  1-Click Windows Boot Auto-Start Installer for Vela Desktop + Syncthing.
  Adds hidden/tray startup shortcuts to the current user's Windows Startup folder.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\install-windows-autostart.ps1
  powershell -ExecutionPolicy Bypass -File .\install-windows-autostart.ps1 -Remove
#>
param(
  [switch]$Remove
)

$ErrorActionPreference = 'Stop'

$rootDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$desktopDir = Join-Path $rootDir 'desktop'
$startBat = Join-Path $rootDir 'Start-Vela.bat'
$mainCjs = Join-Path $desktopDir 'dist-electron\main.cjs'
$electronExe = Join-Path $desktopDir 'node_modules\electron\dist\electron.exe'
$syncthingExe = Join-Path $env:LOCALAPPDATA 'Syncthing\syncthing.exe'

$startupDir = [Environment]::GetFolderPath('Startup')
$velaLnk = Join-Path $startupDir 'Vela.lnk'
$legacyFluxbeamLnk = Join-Path $startupDir 'FluxBeam.lnk'
$syncthingLnk = Join-Path $startupDir 'Syncthing-Vela.lnk'
$legacySyncthingLnk = Join-Path $startupDir 'Syncthing-FluxBeam.lnk'

if ($Remove) {
  foreach ($lnk in @($velaLnk, $legacyFluxbeamLnk, $syncthingLnk, $legacySyncthingLnk)) {
    if (Test-Path $lnk) {
      Remove-Item $lnk -Force
      Write-Host "Removed startup shortcut: $lnk"
    }
  }
  Write-Host 'Auto-start removal complete.'
  exit 0
}

$wsh = New-Object -ComObject WScript.Shell

# Clean up any legacy FluxBeam shortcuts before creating Vela shortcuts
foreach ($old in @($legacyFluxbeamLnk, $legacySyncthingLnk)) {
  if (Test-Path $old) { Remove-Item $old -Force }
}

# 1. Vela Desktop (Electron tray overlay via Start-Vela.bat / main.cjs)
if (-not (Test-Path $electronExe)) {
  throw "Electron binary not found at $electronExe. Run 'npm install' and 'npm run build' in $desktopDir first."
}
$sc = $wsh.CreateShortcut($velaLnk)
if (Test-Path $startBat) {
  $sc.TargetPath = $startBat
  $sc.Arguments = ''
  $sc.WorkingDirectory = $rootDir
} else {
  $sc.TargetPath = $electronExe
  $sc.Arguments = "`"$mainCjs`""
  $sc.WorkingDirectory = $desktopDir
}
$sc.WindowStyle = 7
$sc.Description = 'Vela Desktop — Celestial P2P File & Clipboard Bridge'
$sc.Save()
Write-Host "Installed Vela Desktop auto-start -> $velaLnk"

# 2. Syncthing (headless background sync service)
if (Test-Path $syncthingExe) {
  $st = $wsh.CreateShortcut($syncthingLnk)
  $st.TargetPath = $syncthingExe
  $st.Arguments = 'serve --no-browser --no-console'
  $st.WorkingDirectory = Split-Path -Parent $syncthingExe
  $st.WindowStyle = 7
  $st.Description = 'Syncthing Background Sync for Vela'
  $st.Save()
  Write-Host "Installed Syncthing auto-start -> $syncthingLnk"
} else {
  Write-Warning "Syncthing binary not found at $syncthingExe; skipped Syncthing shortcut."
}

Write-Host 'Done! Vela Desktop will launch silently on Windows sign-in.'
