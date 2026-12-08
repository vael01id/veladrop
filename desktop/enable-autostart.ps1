<#
.SYNOPSIS
  Creates or removes a Windows Startup shortcut so Vela Desktop launches automatically on login.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\enable-autostart.ps1
  powershell -ExecutionPolicy Bypass -File .\enable-autostart.ps1 -Remove
#>
param(
  [switch]$Remove
)

$ErrorActionPreference = 'Stop'

$desktopDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$rootDir = Split-Path -Parent $desktopDir
$startBat = Join-Path $rootDir 'Start-Vela.bat'
$electronExe = Join-Path $desktopDir 'node_modules\electron\dist\electron.exe'
$startupDir = [Environment]::GetFolderPath('Startup')
$shortcutPath = Join-Path $startupDir 'Vela.lnk'
$legacyShortcutPath = Join-Path $startupDir 'FluxBeam.lnk'

if ($Remove) {
  foreach ($p in @($shortcutPath, $legacyShortcutPath)) {
    if (Test-Path $p) {
      Remove-Item $p -Force
      Write-Host "Removed Vela startup shortcut: $p"
    }
  }
  exit 0
}

if (-not (Test-Path $electronExe)) {
  throw "Electron binary not found at $electronExe. Run 'npm install' and 'npm run build' in $desktopDir first."
}
if (Test-Path $legacyShortcutPath) {
  Remove-Item $legacyShortcutPath -Force
}

$ws = New-Object -ComObject WScript.Shell
$shortcut = $ws.CreateShortcut($shortcutPath)
if (Test-Path $startBat) {
  $shortcut.TargetPath = $startBat
  $shortcut.Arguments = ''
  $shortcut.WorkingDirectory = $rootDir
} else {
  $shortcut.TargetPath = $electronExe
  $shortcut.Arguments = "`"$desktopDir`""
  $shortcut.WorkingDirectory = $desktopDir
}
$shortcut.WindowStyle = 7
$shortcut.Description = 'Vela Desktop — Celestial P2P File & Clipboard Bridge'
$shortcut.Save()

Write-Host "Vela autostart enabled -> $shortcutPath"
