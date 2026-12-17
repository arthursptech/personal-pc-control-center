#Requires -RunAsAdministrator
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
$agent=(Get-Content (Join-Path $root '.env') | Where-Object { $_ -match '^SHUTDOWN_AGENT_KEY=' }) -replace '^SHUTDOWN_AGENT_KEY=',''
if ($agent -notmatch '^[A-Za-z0-9_-]{44}$') { throw 'Missing shutdown agent credential' }
[IO.File]::WriteAllText((Join-Path $env:ProgramData 'PCControlCenter\shutdown-agent.key'),$agent)
& (Join-Path $root 'publish-collector.ps1') -EnableUpdates
