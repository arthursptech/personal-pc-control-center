# Generate private credentials without putting them on a command line or in console output.
$ErrorActionPreference='Stop'
$dir=Join-Path $env:LOCALAPPDATA 'PCControlCenter'
$keyFile=Join-Path $dir 'shutdown-key.txt'
$envFile=Join-Path (Split-Path $PSScriptRoot) '.env'
if ((Test-Path $keyFile) -or (Select-String -Path $envFile -Pattern '^SHUTDOWN_')) { throw 'Shutdown credentials already exist' }
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$random=[Security.Cryptography.RandomNumberGenerator]::Create()
function Secret([int]$n) {
    $bytes=New-Object byte[] $n
    $random.GetBytes($bytes)
    return [Convert]::ToBase64String($bytes).Replace('+','-').Replace('/','_')
}
$key=Secret 15
$agent=Secret 33
$sha=[Security.Cryptography.SHA256]::Create()
$hash=[BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($key))).Replace('-','')
[IO.File]::WriteAllText($keyFile,$key)
[IO.File]::AppendAllText($envFile,"`nSHUTDOWN_KEY_HASH=$hash`nSHUTDOWN_AGENT_KEY=$agent`n")
