#Requires -Version 5.1
#Requires -RunAsAdministrator
[CmdletBinding()]
param(
    [uri]$CloudUrl = 'http://pc-control-vm:8080',
    [SecureString]$ApiKey,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Dotnet = 'dotnet.exe',
    [string]$Maven = 'mvn.cmd'
)

$ErrorActionPreference = 'Stop'
$serviceName = 'PCControlCenterCollector'
$taskName = 'PCControlCenterForeground'
$source = Join-Path $PSScriptRoot 'host-collector'
$homeDir = Join-Path $env:ProgramData 'PCControlCenter'
$wrapper = Join-Path $homeDir 'pc-collector.exe'

function Invoke-Native([string]$File, [string[]]$Arguments) {
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$File exited with code $LASTEXITCODE."
    }
}

function Get-ReleaseAsset([string]$Url, [string]$Destination, [string]$Sha256) {
    Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $Destination
    if ((Get-FileHash -LiteralPath $Destination -Algorithm SHA256).Hash -ne $Sha256) {
        throw "SHA256 verification failed for $Url."
    }
    Unblock-File -LiteralPath $Destination
}

function Assert-RegularPath([string]$Path) {
    if (Test-Path -LiteralPath $Path) {
        $item = Get-Item -Force -LiteralPath $Path
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "Expected a regular path: $Path"
        }
    }
}

if (-not [Environment]::Is64BitProcess -or $env:PROCESSOR_ARCHITECTURE -ne 'AMD64') {
    throw 'Run this script in x64 PowerShell on Windows x64.'
}
if (-not $CloudUrl.IsAbsoluteUri -or $CloudUrl.Scheme -notin @('http', 'https') -or
    $CloudUrl.UserInfo -or $CloudUrl.AbsolutePath -ne '/' -or $CloudUrl.Query -or $CloudUrl.Fragment) {
    throw 'CloudUrl must be an HTTP(S) origin such as http://pc-control-vm:8080.'
}
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome 'bin\jlink.exe'))) {
    throw 'Set JAVA_HOME or pass -JavaHome pointing to a Windows x64 JDK 21.'
}
$env:JAVA_HOME = (Resolve-Path -LiteralPath $JavaHome).Path
$jdkRelease = Get-Content -Raw -LiteralPath (Join-Path $env:JAVA_HOME 'release')
if ($jdkRelease -notmatch '(?m)^JAVA_VERSION="21(?:\.|")' -or
    $jdkRelease -notmatch '(?m)^OS_ARCH="(?:amd64|x86_64)"\r?$') {
    throw 'JavaHome must point to a Windows x64 JDK 21.'
}
Get-Command $Maven, $Dotnet -ErrorAction Stop | Out-Null

Assert-RegularPath $homeDir
if ((Test-Path -LiteralPath $homeDir) -and
    (Get-Acl -LiteralPath $homeDir).GetOwner([Security.Principal.SecurityIdentifier]).Value -notin
        @('S-1-5-18', 'S-1-5-32-544', [Security.Principal.WindowsIdentity]::GetCurrent().User.Value)) {
    throw "$homeDir must be owned by Administrators or SYSTEM. Check the existing installation."
}
New-Item -ItemType Directory -Path $homeDir -Force | Out-Null
$acl = Get-Acl -LiteralPath $homeDir
$acl.SetSecurityDescriptorSddlForm('D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;;0x1200a9;;;BU)',
    [Security.AccessControl.AccessControlSections]::Access)
$acl.SetOwner([Security.Principal.SecurityIdentifier]::new('S-1-5-32-544'))
Set-Acl -LiteralPath $homeDir -AclObject $acl

$config = Join-Path $homeDir 'collector.properties'
Assert-RegularPath $config
if (-not $ApiKey) {
    $ApiKey = Read-Host 'Control Center API key' -AsSecureString
}
$plainKey = [System.Net.NetworkCredential]::new('', $ApiKey).Password
if ($plainKey -notmatch '^[\x21-\x7e]+$') {
    throw 'The API key must contain printable ASCII without spaces.'
}
$escapedKey = $plainKey.Replace('\', '\\')
$plainKey = $null

$stage = Join-Path $homeDir ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
$keepStage = $false
try {
    Invoke-Native $Maven @('-B', '-f', (Join-Path $source 'pom.xml'), 'package')
    $stagedBin = Join-Path $stage 'bin'
    Invoke-Native $Dotnet @('publish', (Join-Path $source 'bridge\HardwareSensorBridge.csproj'), '-c', 'Release',
        '-r', 'win-x64', '--self-contained', 'true', '-o', $stagedBin)
    Invoke-Native (Join-Path $env:JAVA_HOME 'bin\jlink.exe') @('--no-header-files', '--no-man-pages',
        '--add-modules', 'java.se,jdk.crypto.ec,jdk.unsupported,jdk.charsets', '--output', (Join-Path $stage 'runtime'))

    Get-ReleaseAsset 'https://github.com/GameTechDev/PresentMon/releases/download/v2.3.1/PresentMon-2.3.1-x64.exe' `
        (Join-Path $stagedBin 'PresentMon.exe') '364e5d98d4d134bd54dd25c22ed2ca2f4883f8bc3ed6502bee0c151e3436d30c'
    Get-ReleaseAsset 'https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW-x64.exe' `
        (Join-Path $stage 'pc-collector.exe') '05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da'
    Copy-Item -LiteralPath (Join-Path $source 'target\pc-collector.jar') -Destination $stage
    Copy-Item -LiteralPath (Join-Path $source 'winsw\pc-collector.xml') -Destination $stage
    $configText = "cloudUrl=$($CloudUrl.GetLeftPart([UriPartial]::Authority))`napiKey=$escapedKey`n"
    [IO.File]::WriteAllText((Join-Path $stage 'collector.properties'), $configText, [Text.UTF8Encoding]::new($false))
    $configText = $null
    $escapedKey = $null
    Invoke-Native 'icacls.exe' @($stage, '/setowner', '*S-1-5-32-544', '/t', '/q')

    $service = Get-CimInstance Win32_Service -Filter "Name='$serviceName'"
    if ($service -and $service.PathName.Trim('"') -ne $wrapper) {
        throw "Service $serviceName already exists with a different executable."
    }
    $parts = @('bin', 'runtime', 'pc-collector.jar', 'pc-collector.exe', 'pc-collector.xml', 'collector.properties')
    foreach ($name in ($parts + @('logs', 'tmp', 'queue.db', 'collector.lock', 'games.json'))) {
        Assert-RegularPath (Join-Path $homeDir $name)
    }
    $task = Get-ScheduledTask -TaskName $taskName -TaskPath '\' -ErrorAction SilentlyContinue
    $binDir = Join-Path $homeDir 'bin'
    $action = New-ScheduledTaskAction -Execute (Join-Path $binDir 'HardwareSensorBridge.exe') -Argument '--foreground' `
        -WorkingDirectory $binDir
    $principal = New-ScheduledTaskPrincipal -GroupId 'S-1-5-4' -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances Parallel `
        -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    $deployed = @()
    $newService = $false
    try {
        if ($task -and $task.State -ne 'Disabled') {
            Disable-ScheduledTask -InputObject $task | Out-Null
            if ($task.State -eq 'Running') {
                Stop-ScheduledTask -InputObject $task
            }
        }
        if ($service -and $service.State -ne 'Stopped') {
            Stop-Service -Name $serviceName
            (Get-Service -Name $serviceName).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
        }
        foreach ($name in $parts) {
            $destination = Join-Path $homeDir $name
            if (Test-Path -LiteralPath $destination) {
                Move-Item -LiteralPath $destination -Destination (Join-Path $stage "previous-$name")
            }
            Move-Item -LiteralPath (Join-Path $stage $name) -Destination $destination
            $deployed += $name
        }
        Invoke-Native 'icacls.exe' @($binDir, '/grant:r', '*S-1-5-32-545:(OI)(CI)(RX)')
        foreach ($name in @('logs', 'tmp')) {
            New-Item -ItemType Directory -Path (Join-Path $homeDir $name) -Force | Out-Null
        }
        if (-not $service) {
            Invoke-Native $wrapper @('install')
            $newService = $true
        }
        Start-Service -Name $serviceName
        Register-ScheduledTask -TaskName $taskName -TaskPath '\' -Action $action `
            -Trigger (New-ScheduledTaskTrigger -AtLogOn) -Principal $principal -Settings $settings -Force | Out-Null
    } catch {
        $deploymentFailure = $_
        try {
            if ($deployed.Count -gt 0 -and (Get-Service -Name $serviceName -ErrorAction SilentlyContinue)) {
                Stop-Service -Name $serviceName
                (Get-Service -Name $serviceName).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
            }
            if ($newService) {
                Invoke-Native $wrapper @('uninstall')
            }
            foreach ($name in $parts) {
                $destination = Join-Path $homeDir $name
                $previous = Join-Path $stage "previous-$name"
                if ($name -in $deployed) {
                    Move-Item -LiteralPath $destination -Destination (Join-Path $stage $name)
                }
                if (Test-Path -LiteralPath $previous) {
                    Move-Item -LiteralPath $previous -Destination $destination
                }
            }
            if ($service -and $service.State -eq 'Running') {
                Start-Service -Name $serviceName
            }
            if ($task -and $task.State -ne 'Disabled') {
                Enable-ScheduledTask -TaskName $taskName -TaskPath '\' | Out-Null
                if ($task.State -eq 'Running') {
                    Start-ScheduledTask -TaskName $taskName -TaskPath '\'
                }
            }
        } catch {
            $keepStage = $true
            Write-Warning "Could not complete rollback. Installation backup remains at $stage. $_"
        }
        throw $deploymentFailure
    }
    try {
        Start-ScheduledTask -TaskName $taskName -TaskPath '\'
    } catch {
        Write-Warning 'The foreground task will start at the next interactive logon.'
    }
} finally {
    if (-not $keepStage) {
        Remove-Item -LiteralPath $stage -Recurse -Force
    }
    $escapedKey = $null
    $configText = $null
}

Write-Host "Collector installed. Logs and queue: $homeDir"
