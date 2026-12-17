#Requires -RunAsAdministrator
# Publish a previously built collector to the local authenticated API feed.
[CmdletBinding()]
param([switch]$EnableUpdates)
$ErrorActionPreference = 'Stop'
$homeDir = Join-Path $env:ProgramData 'PCControlCenter'
$updates = Join-Path $homeDir 'updates'
$build = Join-Path $PSScriptRoot 'host-collector\target'
$feed = Join-Path $PSScriptRoot 'collector-releases'
$version = ([xml](Get-Content (Join-Path $PSScriptRoot 'host-collector\pom.xml') -Raw)).project.version
if ($version -notmatch '^[0-9]+[.][0-9]+[.][0-9]+$') { throw 'Expected a three-part release version' }
$files = @{jar=(Join-Path $build 'pc-collector.jar'); dll=(Join-Path $build 'bridge-update\HardwareSensorBridge.dll')}
$public = Join-Path $updates 'publisher.cer'
$taskName = 'PCControlCenterUpdates'
if (!(Test-Path (Join-Path $homeDir 'pc-collector.exe'))) { throw 'Install the collector first' }
if (!(Test-Path $public)) {
    if (!$EnableUpdates) { throw 'Use -EnableUpdates for first installation' }
    New-Item -ItemType Directory -Path $updates -Force | Out-Null
    $cert = New-SelfSignedCertificate -Type CodeSigningCert -Subject 'CN=PC Control Center Local Releases' -KeyAlgorithm RSA -KeyLength 3072 -KeyExportPolicy NonExportable -CertStoreLocation Cert:\LocalMachine\My -NotAfter (Get-Date).AddYears(5)
    Export-Certificate -Cert $cert -FilePath $public | Out-Null
    Set-Content (Join-Path $updates 'installed.txt') '1.0.0' -Encoding ASCII
}
$pin = [Security.Cryptography.X509Certificates.X509Certificate2]::new($public)
$cert = Get-Item "Cert:\LocalMachine\My\$($pin.Thumbprint)"
$key = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($cert)
$manifest = @{version=$version}
foreach ($ext in $files.Keys) {
    $manifest[$ext] = (Get-FileHash $files[$ext] -Algorithm SHA256).Hash
    Copy-Item -LiteralPath $files[$ext] -Destination (Join-Path $feed "$version.$ext") -Force
}
$payload = [Text.Encoding]::UTF8.GetBytes(($manifest | ConvertTo-Json -Compress))
$signature = $key.SignData($payload,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
@{payload=[Convert]::ToBase64String($payload);signature=[Convert]::ToBase64String($signature)} | ConvertTo-Json | Set-Content (Join-Path $feed 'latest.tmp') -Encoding ASCII
Move-Item (Join-Path $feed 'latest.tmp') (Join-Path $feed 'latest.json') -Force
if ($EnableUpdates) {
    $script = Join-Path $updates 'check-collector.ps1'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'ops\check-collector.ps1') -Destination $script -Force
    $action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoProfile -NonInteractive -File `"$script`""
    $trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddHours(1) -RepetitionInterval (New-TimeSpan -Hours 1)
    $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 15)
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -User SYSTEM -RunLevel Highest -Force | Out-Null
    & $script
}
Write-Host "Published collector $version"
