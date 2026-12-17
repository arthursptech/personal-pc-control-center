#Requires -RunAsAdministrator
$ErrorActionPreference = 'Stop'
$task = 'PCControlCenterUpdates'
$dir = Join-Path $env:ProgramData 'PCControlCenter'
$state = Join-Path $dir 'updates\installed.txt'
$version = (Get-Content $state -Raw).Trim()
$releases = Join-Path (Split-Path $PSScriptRoot) 'collector-releases'
if ((Get-FileHash (Join-Path $dir 'pc-collector.jar')).Hash -ne (Get-FileHash (Join-Path $releases "$version.jar")).Hash) { exit 11 }
if ((Get-FileHash (Join-Path $dir 'bin\HardwareSensorBridge.dll')).Hash -ne (Get-FileHash (Join-Path $releases "$version.dll")).Hash) { exit 12 }
$info = Get-ScheduledTaskInfo $task
if (!$info.NextRunTime) { exit 13 }
$previous = $info.LastRunTime
Start-ScheduledTask -TaskName $task
$deadline = (Get-Date).AddSeconds(30)
do {
    Start-Sleep -Milliseconds 300
    $info = Get-ScheduledTaskInfo $task
    if ((Get-Date) -gt $deadline) { exit 14 }
} until ($info.LastRunTime -gt $previous -and (Get-ScheduledTask -TaskName $task).State -eq 'Ready')
if ($info.LastTaskResult -ne 0) { exit 15 }
if ((Get-Content (Join-Path $dir 'updates\last-check.log') -Raw) -notmatch "Current: $version") { exit 16 }
Write-Host "Collector $version verified. Next check: $($info.NextRunTime)"
