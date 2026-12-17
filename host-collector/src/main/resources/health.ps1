$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
# Run only the administrator-installed executable, never a PATH lookup from the service.
$smartctl = Join-Path $env:ProgramFiles 'smartmontools\bin\smartctl.exe'
if (!(Test-Path -LiteralPath $smartctl) -and ${env:ProgramFiles(x86)}) {
    $smartctl = Join-Path ${env:ProgramFiles(x86)} 'smartmontools\bin\smartctl.exe'
}
function Read-Smart($disk) {
    if ($disk.MediaType -ne 'SSD' -or !(Test-Path -LiteralPath $smartctl -PathType Leaf)) { return }
    $mapped = @($disk | Get-Disk)
    if ($mapped.Count -ne 1 -or $mapped[0].Number -notmatch '^[0-9]+$') { return }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $smartctl
    $start.Arguments = '-j -i -H -A /dev/pd' + $mapped[0].Number
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $proc = [Diagnostics.Process]::Start($start)
    try {
        $output = $proc.StandardOutput.ReadToEndAsync()
        if (!$proc.WaitForExit(6000)) { $proc.Kill(); return }
        # smartctl returns a bitmask: a failing SMART status can still have valid data.
        if ($proc.ExitCode -band 3) { return }
        $info = $output.Result | ConvertFrom-Json
        if ($info.model_name.Trim() -eq $disk.FriendlyName.Trim()) { return $info }
    } finally { $proc.Dispose() }
}
function Add-SmartCounters($drive, $info) {
    $nvme = $info.nvme_smart_health_information_log
    $attrs = $info.ata_smart_attributes.table
    if (!$nvme -and !$attrs) { return }
    if ($info.smart_status.passed -eq $false -or $nvme.critical_warning -gt 0) { $drive.status = 'SMART warning' }
    if ($null -ne $info.power_on_time.hours) { $drive.hours = $info.power_on_time.hours }
    if ($info.temperature.current -gt 0 -and $info.temperature.current -lt 150) { $drive.temperature = $info.temperature.current }
    $drive.cycles = $info.power_cycle_count
    if ($nvme) {
        $drive.smart = 'NVMe'
        $drive.unsafeShutdowns = $nvme.unsafe_shutdowns
        $drive.mediaErrors = $nvme.media_errors
        # NVMe data units are thousands of 512-byte blocks. Report decimal TB.
        if ($null -ne $nvme.data_units_written) { $drive.writtenTb = $nvme.data_units_written * 512000.0 / 1e12 }
        if ($null -ne $nvme.data_units_read) { $drive.readTb = $nvme.data_units_read * 512000.0 / 1e12 }
        if ($null -ne $nvme.percentage_used) {
            $drive.wear = $nvme.percentage_used
            $drive.remaining = [Math]::Max(0, 100 - [int]$drive.wear)
        }
    } else {
        $drive.smart = 'ATA'
        # ATA attribute IDs and units vary by firmware. Use only named counters.
        foreach ($attr in $attrs) {
            $raw = $attr.raw.value
            if ($null -eq $raw) { continue }
            switch ($attr.name) {
                'Host_Writes_32MiB' { $drive.writtenTb = $raw * 33554432.0 / 1e12 }
                'Host_Reads_32MiB'  { $drive.readTb = $raw * 33554432.0 / 1e12 }
                'Offline_Uncorrectable' { $drive.uncorrectable = $raw }
                'Remaining_Lifetime_Perc' {
                    if ($raw -ge 0 -and $raw -le 100) { $drive.remaining = $raw; $drive.wear = 100 - $raw }
                }
            }
        }
    }
}

$drives = $null
try {
    $drives = @(foreach ($disk in Get-PhysicalDisk) {
        $stats = $null
        try { $stats = $disk | Get-StorageReliabilityCounter } catch {}
        $drive = [ordered]@{
            model = $disk.FriendlyName
            media = [string]$disk.MediaType
            status = [string]$disk.HealthStatus
            temperature  = $(if ($stats.Temperature -gt 0 -and $stats.Temperature -lt 150) { $stats.Temperature } else { $null })
            wear  = $(if ($null -ne $stats.Wear -and $stats.Wear -ge 0 -and $stats.Wear -le 100) { $stats.Wear } else { $null })
            hours  = $(if ($stats.PowerOnHours -gt 0) { $stats.PowerOnHours } else { $null })
        }
        try {
            $info = Read-Smart $disk
            if ($info) { Add-SmartCounters $drive $info }
        } catch { $drive.smart = $null }
        $drive
    })
} catch { $drives = $null }
# Use Kernel-Power 41 rather than also counting EventLog 6008 for the same restart.
$events = $null
try {
    $query = @'
*[System[TimeCreated[timediff(@SystemTime) <= 2592000000] and (Provider[@Name='Microsoft-Windows-WHEA-Logger'] or (Provider[@Name='Microsoft-Windows-Kernel-Power'] and EventID=41) or (Provider[@Name='Microsoft-Windows-WER-SystemErrorReporting'] and EventID=1001) or (Provider[@Name='Display'] and EventID=4101))]]
'@
    $events = @(Get-WinEvent -LogName System -FilterXPath $query -MaxEvents 80 | ForEach-Object {
        [ordered]@{
            at = $_.TimeCreated.ToUniversalTime().ToString('o')
            id = $_.Id
            provider = $_.ProviderName
            level = $_.Level
        }
    })
} catch {
    if ($_.FullyQualifiedErrorId -like 'NoMatchingEventsFound*') { $events = @() }
}
[ordered]@{ drives = $drives; events = $events } | ConvertTo-Json -Depth 4 -Compress
