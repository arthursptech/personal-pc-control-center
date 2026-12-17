#Requires -RunAsAdministrator
$ErrorActionPreference = 'Stop'
$base = Join-Path $env:ProgramData 'PCControlCenter'
$build = Join-Path $PSScriptRoot 'host-collector\target'
$service = 'PCControlCenterCollector'
$task = 'PCControlCenterForeground'
$files = @{
    'pc-collector.jar' = Join-Path $build 'pc-collector.jar'
    'bin\HardwareSensorBridge.dll' = Join-Path $build 'bridge-update\HardwareSensorBridge.dll'
}
$backup = Join-Path $base ('backup-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $backup 'bin') | Out-Null
foreach ($name in $files.Keys) {
    if (!(Test-Path -LiteralPath $files[$name] -PathType Leaf)) { throw "Missing build: $name" }
    Copy-Item -LiteralPath (Join-Path $base $name) -Destination (Join-Path $backup $name)
}
try {
    Stop-ScheduledTask -TaskName $task
    Stop-Service -Name $service
    (Get-Service $service).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
    Get-Process HardwareSensorBridge -ErrorAction SilentlyContinue | Where-Object {
        $_.Path -eq (Join-Path $base 'bin\HardwareSensorBridge.exe')
    } | Wait-Process -Timeout 15
    try {
        foreach ($name in $files.Keys) {
            Copy-Item -LiteralPath $files[$name] -Destination (Join-Path $base $name) -Force
        }
        Start-Service -Name $service
    } catch {
        foreach ($name in $files.Keys) {
            Copy-Item -LiteralPath (Join-Path $backup $name) -Destination (Join-Path $base $name) -Force
        }
        throw
    }
} finally {
    if ((Get-Service $service).Status -eq 'Stopped') { Start-Service $service }
    Start-ScheduledTask -TaskName $task
}
Write-Host "Detection update installed. Backup: $backup"
