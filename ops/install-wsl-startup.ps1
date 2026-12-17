# Run as the Windows account that owns the Ubuntu distribution.
[CmdletBinding()]
param([switch]$AtBoot)
$ErrorActionPreference = 'Stop'
$name = 'PC Control Center - Ubuntu'
$user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$wsl = "$env:SystemRoot\System32\wsl.exe"
$units = 'docker.service','tailscaled.service','pc-control-center.service','pc-center-backup.timer'
foreach ($unit in $units) {
    & $wsl -d Ubuntu --exec systemctl is-enabled --quiet $unit
    if ($LASTEXITCODE) { throw "Check Ubuntu: $unit is missing or disabled." }
}
# Systemd daemons alone do not keep WSL alive. Keep one foreground client open.
$action = New-ScheduledTaskAction -Execute $wsl -Argument '-d Ubuntu --exec /usr/bin/sleep infinity'
if ($AtBoot) {
    $name += ' (boot)'
    $trigger = New-ScheduledTaskTrigger -AtStartup
    $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Limited
} else {
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
    $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
}
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew `
    -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Principal $principal `
    -Settings $settings -Force | Out-Null
Start-ScheduledTask -TaskName $name
