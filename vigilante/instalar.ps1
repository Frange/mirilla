# Installs the watcher on a Windows PC as a scheduled task that starts with the computer.
# Run it in PowerShell, inside the folder that holds vigilante.py, config.json and the Firebase service account:
#   powershell -ExecutionPolicy Bypass -File instalar.ps1
# Needs Python 3 and ffmpeg (winget install Python.Python.3.12 Gyan.FFmpeg).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
if (-not (Test-Path config.json)) { throw "config.json is missing (see config.example.json)" }
if (-not (Get-Command python -ErrorAction SilentlyContinue)) { throw "Python is not installed: winget install Python.Python.3.12" }
if (-not (Get-Command ffmpeg -ErrorAction SilentlyContinue)) { throw "ffmpeg is not installed: winget install Gyan.FFmpeg" }
python -m venv venv
& .\venv\Scripts\pip.exe install -q -r requirements.txt
$python = Join-Path $PSScriptRoot "venv\Scripts\pythonw.exe"
$action = New-ScheduledTaskAction -Execute $python -Argument "vigilante.py --config config.json" -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -AtStartup
$settings = New-ScheduledTaskSettingsSet -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable
Register-ScheduledTask -TaskName "Mirilla watcher" -Action $action -Trigger $trigger -Settings $settings -RunLevel Highest -User "SYSTEM" -Force | Out-Null
New-NetFirewallRule -DisplayName "Mirilla watcher" -Direction Inbound -Protocol TCP -LocalPort 8771 -Profile Private -Action Allow -ErrorAction SilentlyContinue | Out-Null
Start-ScheduledTask -TaskName "Mirilla watcher"
Write-Host "Done. Check it in a browser: http://localhost:8771/health"
