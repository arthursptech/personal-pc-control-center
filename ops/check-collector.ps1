#Requires -Version 5.1
#Requires -RunAsAdministrator
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$base = Join-Path $env:ProgramData 'PCControlCenter'
$updates = Join-Path $base 'updates'
$service = 'PCControlCenterCollector'
$foreground = 'PCControlCenterForeground'
$state = Join-Path $updates 'installed.txt'
$log = Join-Path $updates 'last-check.log'
function Status([string]$Message) {
    Set-Content -LiteralPath $log -Value "$(Get-Date -Format o) $Message"
    Write-Output $Message
}
function Download([string]$Name, [string]$Target) {
    Invoke-WebRequest -UseBasicParsing -Uri "$url/$Name" -Headers $headers -OutFile $Target -TimeoutSec 90 -MaximumRedirection 0
}
function Busy {
    return ((Get-Service $service).Status -ne 'Running' -or $null -ne (Get-Process PresentMon -ErrorAction SilentlyContinue))
}
$stage = Join-Path $updates ([guid]::NewGuid().ToString('N'))
try {
    if (Busy) { Status 'Deferred: game capture active or service stopped'; return }
    $config = ConvertFrom-StringData -StringData (Get-Content -Raw -LiteralPath (Join-Path $base 'collector.properties'))
    $url = $config.cloudUrl.TrimEnd('/') + '/api/v1/collector/releases'
    $headers = @{'X-API-Key'=$config.apiKey}
    New-Item -ItemType Directory -Path $stage | Out-Null
    $latest = Join-Path $stage 'latest.json'
    Download 'latest.json' $latest
    $envelope = Get-Content $latest -Raw | ConvertFrom-Json
    $bytes = [Convert]::FromBase64String($envelope.payload)
    $signature = [Convert]::FromBase64String($envelope.signature)
    $cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new((Join-Path $updates 'publisher.cer'))
    $rsa = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($cert)
    if (!$rsa.VerifyData($bytes,$signature,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)) {
        throw 'Release signature invalid'
    }
    $manifest = [Text.Encoding]::UTF8.GetString($bytes) | ConvertFrom-Json
    $version = [string]$manifest.version
    if ($version -notmatch '^[0-9]+[.][0-9]+[.][0-9]+$') { throw 'Invalid release version' }
    $installed = [version](Get-Content -LiteralPath $state -Raw).Trim()
    if ([version]$version -le $installed) { Status "Current: $installed"; return }
    $files = @{jar='pc-collector.jar'; dll='bin\HardwareSensorBridge.dll'}
    foreach ($ext in $files.Keys) {
        $target = Join-Path $stage "new.$ext"
        Download "$version.$ext" $target
        if ((Get-FileHash $target -Algorithm SHA256).Hash -ne $manifest.$ext) { throw "Invalid hash for $ext" }
    }
    if (Busy) { Status 'Deferred: collector busy'; return }
    $backup = Join-Path $updates 'previous'
    New-Item -ItemType Directory -Force -Path $backup | Out-Null
    foreach ($ext in $files.Keys) {
        Copy-Item -LiteralPath (Join-Path $base $files[$ext]) -Destination (Join-Path $backup "previous.$ext") -Force
    }
    Copy-Item $state $backup -Force
    try {
        Stop-ScheduledTask -TaskName $foreground
        Stop-Service $service
        (Get-Service $service).WaitForStatus('Stopped',[TimeSpan]::FromSeconds(30))
        Get-Process HardwareSensorBridge -ErrorAction SilentlyContinue | Where-Object {
            $_.Path -eq (Join-Path $base 'bin\HardwareSensorBridge.exe')
        } | Wait-Process -Timeout 15
        try {
            foreach ($ext in $files.Keys) {
                Copy-Item -LiteralPath (Join-Path $stage "new.$ext") -Destination (Join-Path $base $files[$ext]) -Force
            }
            Start-Service $service
            (Get-Service $service).WaitForStatus('Running',[TimeSpan]::FromSeconds(30))
            $healthy = $false
            for ($attempt = 0; $attempt -lt 15; $attempt++) {
                Start-Sleep -Seconds 1
                try {
                    $sensor = Invoke-RestMethod -Uri http://127.0.0.1:9185/sensors -TimeoutSec 2
                    if ($sensor.processes.Count -gt 0) { $healthy = $true; break }
                } catch { continue }
            }
            if (!$healthy) { throw 'Updated bridge did not become ready' }
            Set-Content -LiteralPath $state -Value $version -Encoding ASCII
        } catch {
            Stop-Service $service
            foreach ($ext in $files.Keys) {
                Copy-Item -LiteralPath (Join-Path $backup "previous.$ext") -Destination (Join-Path $base $files[$ext]) -Force
            }
            throw
        }
    } finally {
        if ((Get-Service $service).Status -eq 'Stopped') { Start-Service $service }
        Start-ScheduledTask -TaskName $foreground
    }
    Status "Installed $version"
} catch {
    Status "Update failed: $($_.Exception.Message)"
    throw
} finally {
    if (Test-Path $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
}
