# Windows host collector

The collector runs at boot as the `PCControlCenterCollector` Windows service. Its C# bridge samples LibreHardwareMonitor sensors and Windows process counters on the PC. The Java process sends telemetry to the VM over the private network and uses Intel PresentMon only when it has a game PID.

## Install

1. On Windows 10/11 x64, install a **JDK 21**, Maven, and the **.NET 8 SDK**. Install [PawnIO](https://pawnio.eu/) for LibreHardwareMonitor's privileged Ryzen readings. Install the x64 Microsoft Visual C++ Redistributable if PresentMon cannot start because of a missing runtime.
2. Install and sign in to **Tailscale** on Windows (enable Run Unattended for boot-time connectivity). From the PC, verify `Test-NetConnection pc-control-vm -Port 8080`. Use the VM's Tailscale address or MagicDNS name.
3. In an elevated Windows PowerShell from `personal-pc-control-center`, run:

   ```powershell
   $env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21'
   .\setup-windows.ps1 -CloudUrl http://pc-control-vm:8080
   ```

   Enter the VM's `CONTROL_CENTER_API_KEY` when prompted. The script builds the shaded JAR and self-contained bridge, downloads checksum-pinned PresentMon 2.3.1 and WinSW 2.12.0, copies a Java 21 runtime, and starts the service. Configuration and logs are under `%ProgramData%\PCControlCenter`, restricted to SYSTEM and Administrators. The signed-in desktop needs read/execute access to the `bin` directory for the foreground reporter. Rerunning setup updates the binaries and key and preserves `queue.db`.

4. Sign in at the physical console. The `PCControlCenterForeground` logon task runs in that desktop (Windows services cannot see foreground windows in session 0). It sends only the foreground PID over a local named pipe. The bridge verifies that the pipe client and PID are in the active console session. Sensor-only collection continues before logon. RDP sessions are not foreground game sources.

## Behavior

- The bridge serves `GET http://127.0.0.1:9185/sensors`. Hardware fields are flat and in the documented units; unavailable readings are `null`. Process CPU is normalized across logical cores, GPU percent is the busiest Windows GPU engine for the process, and VRAM is dedicated GPU memory. The collector ships the five highest-pressure background processes.
- The authenticated `GET /api/v1/games` catalog refreshes every minute and the latest successful catalog is retained on disk. The game detector uses catalog rules, game-library paths, and the loaded DirectX/Vulkan module plus dedicated VRAM heuristic for the foreground process. Switching to a non-game window keeps tracking a still-running game. AMD version values come from the AMD display adapter's Windows registry key at startup and every five minutes.
- Each ~1 second bucket uses positive PresentMon frame intervals from the most active swap chain. `current_fps` is frames divided by summed frame time and `frametime_p99_ms` uses nearest rank. The collector tracks a histogram while each capture is running; raw frame times go to the server so its session logic can calculate exact statistics over the accepted frames, including across PID restarts.
- Samples are grouped in two-sample gaming batches or ten-sample idle batches (the idle batches are also host heartbeats). Each GZIP batch carries a stable UUID and is committed to SQLite before upload. Only a successful response advances the queue. Retries back off from one second to one minute and replay in insertion order. The `queue.db` file is capped at **500 MiB**, excluding temporary SQLite rollback journal space; at capacity, the oldest batches are evicted. Abrupt power loss can lose the current in-memory batch. Normal service shutdown attempts to persist it.

## Verify

```powershell
mvn -f .\host-collector\pom.xml test
dotnet publish .\host-collector\bridge\HardwareSensorBridge.csproj -c Release -r win-x64 --self-contained true
Get-Service PCControlCenterCollector
Get-ScheduledTask PCControlCenterForeground
Invoke-RestMethod http://127.0.0.1:9185/sensors | Select-Object cpu_temp_tctl_c,gpu_temp_edge_c,ram_used_mb,foregroundPid
```

The Java tests exercise FIFO persistence and the disk cap, a failed GZIP upload followed by ordered replay with the same UUID, the PresentMon v2 CSV schema, and the foreground game rules.

On the gaming PC, temporarily disconnect Tailscale or block access to the VM and leave the collector running for at least 20 seconds. If you have `sqlite3.exe`, from elevated PowerShell inspect `sqlite3.exe "$env:ProgramData\PCControlCenter\queue.db" "SELECT seq, length(gzip) FROM batches ORDER BY seq;"`. Otherwise inspect the upload retry messages in `%ProgramData%\PCControlCenter\logs`. Restart the service while disconnected to verify persistence, then restore access. The query should empty after replay; verify the recorded timeline is continuous on the VM. SQLite keeps allocated pages for reuse, so an empty queue does not imply an empty file.

For the end-to-end check, play a recognized game for at least six minutes, confirm live FPS on the VM, then close the game. Check that the session finalizes and the report reaches ntfy. After Windows shuts down, verify the VM marks the PC offline and the session chart remains available.

## Signed collector updates

The API exposes an authenticated, read-only release feed from `collector-releases/`. Only releases published by the owner of this project can be installed. There is no third-party update service. For an installed collector, first build from the repository root, using an elevated Windows PowerShell with Java 21, Maven and the .NET 8 SDK:

```powershell
mvn -B -f host-collector/pom.xml package
if ($LASTEXITCODE) { throw 'Collector build failed' }
dotnet publish host-collector/bridge/HardwareSensorBridge.csproj -c Release -r win-x64 --self-contained true -o host-collector/target/bridge-update
if ($LASTEXITCODE) { throw 'Bridge build failed' }
.\publish-collector.ps1 -EnableUpdates
```

This creates a local, non-exportable signing key in the machine certificate store, pins its public certificate in the protected installation, stages an RSA/SHA-256 signed manifest plus the JAR and bridge DLL, and registers `PCControlCenterUpdates` hourly as SYSTEM. The first check runs immediately. The updater checks hashes and increasing versions, defers while PresentMon is running or the service is stopped, and keeps a rollback copy of the last pair under `%ProgramData%\PCControlCenter\updates\previous`. Failed health checks restore the previous binaries. The service config, queue and API key are separate from updates.

For future releases, bump the three-part version in `host-collector/pom.xml`, run both builds, then run `.\publish-collector.ps1` from elevated PowerShell on the signing PC. With the shared WSL deployment the feed is already mounted. For a remote deployment copy both versioned files to the VM’s `collector-releases/` first, then `latest.json`. Never distribute the signing key. Runtime changes, new dependencies, WinSW, PresentMon and changes to the scheduled updater itself require a manual installation. To inspect or pause checks use elevated PowerShell:

```powershell
Get-ScheduledTaskInfo -TaskName PCControlCenterUpdates
Get-Content "$env:ProgramData\PCControlCenter\updates\last-check.log"
Disable-ScheduledTask -TaskName PCControlCenterUpdates
# Enable-ScheduledTask -TaskName PCControlCenterUpdates
```

## Optional direct SMART readings (1.3.0+)

Install smartmontools 7.5 for Windows in the machine-wide default directory (`winget install --exact --id smartmontools.smartmontools --source winget`). The service checks both Program Files locations at each five-minute scan. It runs `smartctl -j -i -H -A /dev/pdN` for each mapped SSD and verifies the returned model against Windows. No drive tests, firmware or settings changes are requested. Windows remains the fallback if the utility is missing, access fails, or identification does not match. Only selected measurements are included in telemetry, never the SMART dump or drive serial number.

NVMe read/write units represent 512,000 bytes each. ATA firmware varies, so only explicitly named `Host_Writes_32MiB` and `Host_Reads_32MiB` counters are converted. Host totals use decimal GB/TB. Remaining endurance is the reported ATA lifetime percentage or the complement of NVMe percentage used, floored at zero. NVMe unsafe shutdowns are lifetime controller events, distinct from Windows restart events. ATA power-off retracts are not treated as unsafe shutdowns. Media errors and ATA offline uncorrectable counts are labeled separately. Missing readings appear as a dash.
