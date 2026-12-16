# Installs the watcher on a Windows PC as a scheduled task that starts with the computer.
# Run it in PowerShell, inside the folder that holds vigilante.py, config.json and the Firebase service account:
#   powershell -ExecutionPolicy Bypass -File instalar.ps1
# Needs Python 3 and ffmpeg (winget install Python.Python.3.12 Gyan.FFmpeg).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
if (-not (Test-Path config.json)) { throw "config.json is missing (see config.example.json)" }
# Refresh PATH (programs just installed with winget are not in this window's PATH yet)
$env:Path = [Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [Environment]::GetEnvironmentVariable("Path", "User")
function Find-Program($name, $patterns) {
    $cmd = Get-Command $name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($p in $patterns) {
        $hit = Get-ChildItem -Path $p -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($hit) { return $hit.FullName }
    }
    return $null
}
$pythonExe = Find-Program "python" @("C:\Users\*\AppData\Local\Programs\Python\Python3*\python.exe", "C:\Program Files\Python3*\python.exe")
if (-not $pythonExe) { throw "Python is not installed: winget install Python.Python.3.12 (in a normal, non-admin PowerShell)" }
$ffmpegExe = Find-Program "ffmpeg" @("C:\Users\*\AppData\Local\Microsoft\WinGet\Packages\Gyan.FFmpeg*\*\bin\ffmpeg.exe", "C:\Users\*\AppData\Local\Microsoft\WinGet\Links\ffmpeg.exe", "C:\ProgramData\chocolatey\bin\ffmpeg.exe")
if (-not $ffmpegExe) { throw "ffmpeg is not installed: winget install Gyan.FFmpeg (in a normal, non-admin PowerShell)" }
# The task runs as SYSTEM, which does not see your PATH: store the full ffmpeg path in config.json
$config = Get-Content config.json -Raw | ConvertFrom-Json
$config | Add-Member -NotePropertyName ffmpeg -NotePropertyValue $ffmpegExe -Force
[IO.File]::WriteAllText("$PSScriptRoot\config.json", ($config | ConvertTo-Json -Depth 10), (New-Object Text.UTF8Encoding($false)))
& $pythonExe -m venv venv
& .\venv\Scripts\pip.exe install -q -r requirements.txt
$python = Join-Path $PSScriptRoot "venv\Scripts\pythonw.exe"
$action = New-ScheduledTaskAction -Execute $python -Argument "vigilante.py --config config.json" -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -AtStartup
$settings = New-ScheduledTaskSettingsSet -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable
Register-ScheduledTask -TaskName "Mirilla watcher" -Action $action -Trigger $trigger -Settings $settings -RunLevel Highest -User "SYSTEM" -Force | Out-Null
New-NetFirewallRule -DisplayName "Mirilla watcher" -Direction Inbound -Protocol TCP -LocalPort 8771,8081 -Profile Private -Action Allow -ErrorAction SilentlyContinue | Out-Null
Start-ScheduledTask -TaskName "Mirilla watcher"
Write-Host "Done. Check it in a browser: http://localhost:8771/health"
