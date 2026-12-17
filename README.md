# Personal PC Control Center

Track a Windows gaming PC from a phone or desktop. Inspect frame times during a game, compare performance across driver updates, and see how much electricity a session used. The live dashboard runs on a private Tailscale network. An optional encrypted cloud dashboard keeps the latest report available when the PC is off.

[Installation](#1-start-the-linux-services) · [Windows collector](host-collector/README.md) · [Cloud dashboard](cloud/README.md) · [Testing](#disposable-local-acceptance-test) · [Recovery](#backups-and-recovery) · [MIT license](LICENSE)

![Live overview showing system load, gaming performance, estimated electricity cost and hardware sensors](docs/images/live.png)

## What you can monitor

- **Gaming:** average FPS, 1% and 0.1% lows, stutter events, CPU and GPU pressure, and comparisons with previous sessions.
- **Hardware:** temperature trends, SSD health, Windows hardware events and background processes competing for resources.
- **Energy:** estimated wall power, daily consumption and projected monthly costs, with adjustable electricity and PSU settings.
- **Remote control:** authenticated shutdown with a countdown, a timer, or a condition such as Steam downloads finishing. A separate control key is required.

## Mobile dashboard

<p align="center">
  <img src="docs/images/cloud.png" width="42%" alt="Cloud snapshot showing last sync, temperatures and seven days of electricity use">
  <img src="docs/images/history.png" width="42%" alt="Game session comparison and CPU, GPU and hotspot temperature history">
</p>

All screenshots use synthetic readings. Both dashboards can be installed on a phone. The green icon opens the private live dashboard; the orange cloud opens the read-only snapshot.

## Architecture

| Component | Responsibility |
| --- | --- |
| [Windows collector](host-collector/) | A Java 21 service combines C#/.NET 8 sensor readings with PresentMon frame data. A local queue holds compressed telemetry batches during outages. |
| [API](backend/) | Spring Boot validates batches, detects game sessions, computes reports and streams live updates over WebSocket. |
| [Storage and notifications](docker-compose.yml) | PostgreSQL with TimescaleDB stores telemetry and reports. Self-hosted ntfy delivers alerts. |
| [Live dashboard](frontend/) | React and TypeScript run behind Nginx. Tailscale Serve provides private HTTPS for the dashboard, API and WebSocket. |
| [Optional cloud snapshot](cloud/) | A systemd timer encrypts selected summaries before upload. A Cloudflare Worker stores one encrypted report in D1. The browser decrypts it locally. |

**Choose a host.** WSL 2 runs the Linux services on the gaming PC. When the PC shuts down, the live dashboard goes offline. A separate Ubuntu VM keeps history accessible and can detect when the PC stops reporting. For either setup, the [optional cloud dashboard](cloud/README.md) shows the last successful sync and cannot issue commands.

**Trying it without hardware?** Run the [disposable replay](#disposable-local-acceptance-test) with Docker Compose and Python. It generates game sessions, an anomaly and an offline event without installing a Windows service.

## 1. Start the Linux services

Use Ubuntu 24.04 with systemd, either in WSL 2 or on a dedicated VM with persistent storage. For a remote VM, preserve SSH access and keep application ports closed in the cloud firewall. Copy this directory to a path such as `/home/ubuntu/pc-center` and run:

```sh
bash deploy-vm.sh
```

The script installs Docker Engine, Compose and Tailscale if needed, prompts for Tailscale login on first use, generates `.env` if absent, builds the services and enables boot recovery. Tailscale runs on the **host** so the private IP exists before Docker publishes ports. PostgreSQL has no published port. Docker stores database and message history in named volumes. Rerun the script from the same path to upgrade; keep `.env` with the installation. If you created it manually, fill all three secrets first. Changing `POSTGRES_PASSWORD` in the file alone won't change an initialized database password.

Join the gaming PC and phone to the same tailnet. Limit tailnet access to your own devices. Use the IP printed by the script or the VM's actual MagicDNS name:

| Client | Address | Authentication |
|---|---|---|
| Windows | `http://pc-control-vm:8080/api/v1/telemetry/ingest/batch` | `CONTROL_CENTER_API_KEY` |
| Browser | `http://pc-control-vm:3000` | Enter the same API key on first use |
| ntfy app | `http://pc-control-vm:2586` | Subscribe to the random `NTFY_TOPIC` from `.env` |

On the private HTTPS dashboard, **Remember this device** saves the verified API key in this browser using IndexedDB and a non-exportable wrapping key. Anyone using this browser can reopen the dashboard. Choose **Forget device** to clear saved access. Without the checkbox, access lasts for this tab only. The separate shutdown key is never saved.

Treat the topic as a shared secret: ntfy uses a separate endpoint with topic-based access, independent of the API key. Enable instant delivery for a self-hosted server on Android. iOS background delivery requires [ntfy's upstream push configuration](https://docs.ntfy.sh/config/#ios-instant-notifications); verify it on a locked phone. A successful HTTP publish alone doesn't prove lock-screen delivery.

### Installable PWA over private HTTPS

WireGuard protects the private HTTP path, but phone browsers generally require HTTPS for service workers. Enable MagicDNS and HTTPS in Tailscale, then on the VM use the loopback targets configured by `deploy-vm.sh`:

```sh
sudo tailscale serve --bg http://127.0.0.1:13000
sudo tailscale serve --bg --https=8443 http://127.0.0.1:12586
sudo tailscale serve status
```

Use the printed tailnet HTTPS URL for the dashboard and its `:8443` origin for ntfy. Open the dashboard and choose **Add to Home Screen**. These are private Serve endpoints. The dashboard proxies the API and WebSocket on its own origin.

### iPhone notifications

After enabling Serve on port 8443, verify `TAILSCALE_HOSTNAME` in `.env` matches the DNS name printed by Serve (no scheme, port or trailing dot). `deploy-vm.sh` detects it automatically. The Compose overlay uses it to set `NTFY_BASE_URL`. Match the ntfy app’s subscription server exactly, without a trailing slash or topic. Apply with:

```sh
sudo docker compose -f docker-compose.yml -f compose.https.yml up -d --no-deps ntfy
```

The overlay sets `https://ntfy.sh` as the upstream. Remove both ntfy environment settings to disable iOS relay delivery. The relay receives a hashed topic URL and message ID. Keep Tailscale connected on the iPhone so it can fetch the content from your VM. Enable Lock Screen and Banners under Settings → Notifications → ntfy and test with a new message while the phone is locked.

## 2. Set up Windows

Follow [the collector instructions](host-collector/README.md) for build dependencies, helper executables, service installation and troubleshooting. Run `setup-windows.ps1` from an elevated PowerShell as documented there. Confirm the PC can resolve the VM and reach port 8080. Keep the system clock synchronized for correct ordering of offline replays.

### Windows startup for the local WSL host

After installing the Ubuntu systemd services, run the following in PowerShell as the Windows owner of the `Ubuntu` distribution. The first command creates a sign-in task. Run the second in an elevated PowerShell under the same account for a separate pre-sign-in task (S4U, no stored password).

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\ops\install-wsl-startup.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\ops\install-wsl-startup.ps1 -AtBoot
```

Each task holds a foreground WSL client open because systemd services alone do not keep WSL running. Docker Engine, Tailscale, Compose and the backup timer start inside Ubuntu. The sign-in task provides a fallback on machines where the user distribution is unavailable before login. Both tasks use the same Ubuntu instance. Stop both tasks before intentional WSL maintenance.

For pre-sign-in telemetry when the collector uses the private Tailscale endpoint, enable unattended mode on **Windows** with `tailscale.exe set --unattended=true` in PowerShell. This keeps the Windows tailnet connection active while signed out. Ubuntu has a separate Tailscale client, so the dashboard can load before the Windows collector can upload. The collector buffers samples locally and retries failed uploads with up to 60 seconds between attempts.

To verify a cold boot, restart Windows and check the private dashboard from the phone **before signing in**. After signing in, check the following **before opening Ubuntu** (running `wsl -d Ubuntu` would itself start the distribution):

```powershell
Get-ScheduledTask -TaskName 'PC Control Center - Ubuntu*' | Select-Object TaskName,State
wsl --list --running
wsl -d Ubuntu -- systemctl is-active docker tailscaled pc-control-center pc-center-backup.timer
wsl -d Ubuntu -u root -- docker compose ls
```

Expect Ubuntu running, four active units and four running Compose services. Check that Live shows fresh Windows samples. For a boot task failure inspect `Get-ScheduledTaskInfo -TaskName 'PC Control Center - Ubuntu (boot)'` and `journalctl -b -u pc-control-center` in Ubuntu.

## 3. Check the installation

```sh
sudo docker compose ps
sudo docker compose logs --tail=80 control-center-api
sudo docker compose exec control-center-db psql -U control_center -c 'TABLE host_status'
sudo docker compose exec control-center-db psql -U control_center -c 'SELECT hypertable_name FROM timescaledb_information.hypertables'
```

1. Start the service. Confirm ONLINE status, CPU/GPU readings, driver version and RAM. Play a recognized game for over five minutes. Check that FPS appears and that the displayed title is correct.
2. Disconnect the PC from the network briefly, then reconnect. Check that queued points arrive in order. After an outage exceeding the 60-second watchdog, the VM can already have finalized the session.
3. Exit the game, allow for the 10-second cooldown and batch delivery, and check the notification and timeline. With a separate VM, power off the PC. Within about 20–25 seconds of the last packet, the phone should show offline status and still load history. With WSL, stop just the collector for this check.
4. To test the orphan path, stop the collector mid-game after five minutes and leave it stopped for at least 65 seconds. Check for `HOST_OFFLINE_TIMEOUT`.

### Disposable local acceptance test

Run only with an **empty, separate** Compose project on a Docker host with free ports 3000, 8080 and 2586. The test creates synthetic historical sessions and sends notifications. Use Bash and Python 3.11+:

```sh
export CONTROL_CENTER_API_KEY=$(openssl rand -hex 32)
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
export NTFY_TOPIC=$(openssl rand -hex 32)
export BIND_IP=127.0.0.1 TEST_BASE=http://127.0.0.1:3000
docker compose -p pc-replay up -d --build --wait
curl -fsS --retry 24 --retry-delay 3 --retry-all-errors -H "X-API-Key: $CONTROL_CENTER_API_KEY" "$TEST_BASE/api/v1/host/status"
python -m pip install websockets==15.0.1
python tests/replay.py
curl -fsS "http://127.0.0.1:2586/$NTFY_TOPIC/json?poll=1"
docker compose -p pc-replay down
```

For a second clean instance, `python tests/boundaries.py` checks heartbeat, failed WebSocket authentication, launcher discard, cooldown recovery and anomaly detection across real two-sample batches.

The replay exercises a six-minute game plus idle samples, a duplicate batch, a 35-second CPU spike, acknowledgement, then a second driver and abrupt disconnect. Expect one spike notification and two reports. The test project retains its volumes on shutdown; use a fresh project name for each run. The GitHub Actions workflow runs the stack on x86-64 and ARM64 Linux and builds native components on Windows.

## Transport contract

All REST routes start with `/api/v1` and require `X-API-Key`. Browser WebSockets connect to `/ws/live` and send the raw key as the first text frame, so credentials stay out of request URLs. `GET /host/status` and live messages include `status`, `lastSeenAt`, `activeDriver` and `lastSnapshot`. Presence uses packet receipt time; recorded samples carry UTC timestamps. Historical routes: `/sessions`, `/sessions/{id}`, `/drivers`, `/drivers/comparison?gameId=…`, `/games`, `/anomalies`, and `PATCH /anomalies/{id}/ack`.

`POST /telemetry/ingest/batch` uses `Content-Encoding: gzip` and `Content-Type: application/json`. Reuse the batch UUID on retries. [The replay fixture](tests/replay.py) shows a complete gaming payload. The server receives per-frame intervals so it can compute session lows without averaging one-second percentiles. Actual WAN traffic depends on frame rate, process lists and compression. Measure it on your hardware before sizing the offline buffer.

## Reporting rules and storage

- Session duration starts at detection. A game must survive 15 seconds of warmup and run for at least five minutes to appear in history. The report excludes warmup from its performance statistics. A return during the ten-second cooldown resumes the session.
- FPS is 1,000 divided by the mean frame interval in milliseconds. Lows use the mean of the slowest 1% and 0.1% of intervals. Deltas weight average FPS at 65% and 1% low at 35%. Without frame events, average FPS falls back to reported buckets and lows remain unavailable.
- A sustained 30-second process average triggers CPU alerts above 15% in games or 45% at idle. RAM alerts cover usage above 3 GiB or growth exceeding 250 MiB in about a minute. In games, 10% GPU and 1 GiB VRAM are the background thresholds. Process alerts have a 15-minute cooldown per name and type.
- Thermal defaults are CPU >90°C, GPU edge >85°C or hotspot >100°C. A drop of at least 10% against the preceding session of the same game after a driver change triggers a regression alert. Treat that as a comparison, not proof of causality.
- TimescaleDB retains one-second samples for 30 days. Older reports, comparisons and alerts survive removal of the underlying chart points. Back up the VM's database volume and `.env` separately. The notification outbox retries failed sends; transport retries can deliver duplicates if a response was lost.

## PC energy estimates

Overview shows current draw (W), average draw, and energy (kWh) since midnight in the viewing device's time zone. The daily total refreshes every minute. Session reports use the same calculation over retained session samples, including warmup. Session estimates depend on raw samples (30 days). The overview uses persistent 15-minute energy summaries via `GET /api/v1/energy/daily?zone=America%2FSao_Paulo`, keeping calendar totals available across 31-day months. Intervals count toward the local date of their ending reading. Delayed samples invalidate affected summaries.

**PC electricity costs** use R$ 0.99588/kWh by default (November 2026: distribution 0.59601 + energy 0.39987, tax inclusive). Lighting, fees and penalties are excluded. Edit the rate under **Estimate settings** with a comma or decimal point. This browser applies the current rate to all recorded periods and sessions. Today, Monday-to-date and calendar month-to-date cover only tracked use. The monthly projection multiplies the average of up to seven prior calendar days by days in the current month, skipping the first observed date and today. Missing days within that window count as zero; telemetry outages can lower the estimate.

`GET /api/v1/energy?since=<UTC instant>` (up to 26 hours ago) or `?sessionId=<id>` returns `seconds`, `cpuWh` and `gpuWh`. Each pair of valid readings up to two seconds apart contributes its mean watts multiplied by elapsed hours. This avoids counting shutdowns and missing measurements as continued use. The browser adds 40 W for unmeasured parts such as motherboard, cooling and storage, then divides by an assumed 90% PSU efficiency. Adjust both in **Estimate settings**; these preferences stay on that device. The monitor and external devices are excluded. A wall meter is necessary for actual billed energy.

## Library, alerts and trends

- **Games → Edit** changes the name used in the library, activity history and future reports. The collector refreshes titles every minute. Executable matching and game IDs stay stable. Pick a JPEG, PNG or WebP; the dashboard crops and compresses the banner to a 640×300 JPEG before saving. A missing Steam cover can be filled automatically by collector 1.1.0+ on the next game launch. Removing a saved cover disables automatic replacement for that game.
- **Alerts → Temperature alerts** changes CPU package, GPU edge and GPU hotspot thresholds for subsequent batches across devices. Limits trigger strictly above the saved temperatures and share a 15-minute thermal cooldown. Initial values: 90/85/100 °C.
- **Sessions → Weekly trends** shows eight Monday-based weeks in the browser's time zone. Tap a week and switch between playtime, average FPS and 1% lows. The game and driver filters also apply to the chart. Sessions crossing Monday count in each week they overlap, with their time split at midnight. FPS values are duration-weighted session statistics, excluding missing readings.

## Backups and recovery

`deploy-vm.sh` installs `ops/install-backup.sh` on Ubuntu with systemd. On an existing deployment use `sudo bash ops/install-backup.sh`. The timer takes a compressed PostgreSQL archive daily at 04:00 UTC and catches up after downtime. The seven most recent successful archives live under `/var/backups/pc-control-center` in Linux, independent of the Docker database volume. Each archive is decoded with `pg_restore` before rotation. This is a local backup: copy archives and credentials separately to an encrypted off-machine destination for protection against disk loss. The archive contains game data, artwork, telemetry and settings, not the Windows queue, `.env`, publisher key or ntfy cache.

```sh
systemctl list-timers pc-center-backup.timer
sudo journalctl -u pc-center-backup.service -n 12
sudo systemctl start pc-center-backup.service
sudo ls -lh /var/backups/pc-control-center
```

Restore into a **new** database using the same TimescaleDB major and extension version. From a root shell on the Docker host:

```sh
set -e
archive=$(ls -t /var/backups/pc-control-center/center-*.dump | head -1)
c=pc-control-center-control-center-db-1
docker exec "$c" createdb -U control_center recovered_center
docker exec "$c" psql -U control_center -d recovered_center -v ON_ERROR_STOP=1 -c 'CREATE EXTENSION IF NOT EXISTS timescaledb; SELECT timescaledb_pre_restore();'
docker exec -i "$c" pg_restore -U control_center --exit-on-error --no-owner -d recovered_center < "$archive"
docker exec "$c" psql -U control_center -d recovered_center -v ON_ERROR_STOP=1 -c 'SELECT timescaledb_post_restore(); SELECT count(*) FROM game_sessions;'
```

Check the recovered data before switching the API datasource. The backup script targets the default database and Compose name; update it if you change either. See [Windows releases](host-collector/README.md#signed-collector-updates) for automated collector updates.

## Gaming analytics

Open **Sessions → a completed session** to see performance after warmup. The timeline includes warmup for context. Drag the marker or jump to the sample containing the slowest captured frame. P99 is the per-sample 99th percentile, so isolated spikes may exceed the chart. A stutter candidate is an individual frame exceeding both 33⅓ ms and twice its sample median. Loads, menus and transitions may produce candidates. Missing frames give unavailable results rather than zero events.

- **FPS/W** divides mean sampled FPS by mean combined CPU package and GPU board watts over the same positive readings. This measures component efficiency; wall-energy settings apply to the separate electricity estimate.
- **Pressure** uses samples with positive FPS and both utilization sensors. GPU ≥95% indicates GPU pressure; busiest core ≥90% with GPU <90% indicates CPU pressure. At least half the measured samples must agree to label a likely limit. FPS caps and V-Sync can affect interpretation.
- **Personal bests** use the highest average FPS, 1% low and FPS/W across completed sessions with FPS for the same game. Gaming summaries survive raw sample expiry. Migration V4 analyzes existing sessions with retained telemetry.
- **Drivers → select a game** compares session means for the two most recently detected builds with sessions. A decrease of at least 10% in average FPS or 1% low is flagged as a possible regression. Different scenes or settings can also explain a change.

## Hardware health

**Health** shows peak or average CPU, GPU edge and hotspot temperatures for the last 24 hours, 7 days or 30 days from retained sensor samples. The graph uses 10-minute, 1-hour or 6-hour buckets respectively. Empty periods indicate missing telemetry. `GET /api/v1/health/hardware?hours=24` requires the same API key as session history.

Collector 1.2.0 runs a read-only Windows probe on startup and every five minutes on a maintenance thread. The latest scan travels through the existing buffered telemetry queue. It includes disk model, media type, Windows health status, temperature, reported endurance consumed and power-on hours where available. A dash means Windows did not supply a usable value. Wear is not a predicted failure date. The scan includes the newest 80 matching System events over 30 days: WHEA hardware reports, Kernel-Power 41 (unexpected restart), WER 1001 (bug check), and Display 4101 (driver recovery). Only event metadata is sent. Kernel-Power 41 and a bug check may refer to the same incident. The dashboard refreshes every five minutes; check the scan timestamp when offline.

Possible thermal throttling is a heuristic on newly received telemetry, independent of configurable temperature alerts. It requires 15 loaded readings (busiest CPU core or GPU at least 85%, no interval over two seconds). The last five must span at least 3.5 seconds, all at least 15% below the first ten readings’ average clock, with CPU at least 88°C or GPU edge at least 85°C or hotspot at least 100°C respectively. A matching signal enters Alerts and the notification outbox, with a 15-minute cooldown per chip. This is not a firmware throttle flag. Workload changes or power limits can affect clocks too.

## Remote shutdown (collector 1.4.0)

In **Live → Remote shutdown**, select now, a 1–1440 minute timer, Steam, or an exact running executable such as `volleyball.exe`. Enter the separate control key, review and confirm. The countdown lasts at least 30 seconds and sends an ntfy notice. Cancel directly from the active dashboard tab; after reloading or on a different device re-enter the control key. Closing the dashboard does not cancel a plan. A cancellation must reach the API before dispatch. Times are approximate because the collector polls. Windows may block shutdown for unsaved changes; the collector never forces applications closed. Once off, this PC and its WSL dashboard are unreachable until powered on locally.

- **Steam**: start the download first. Keep the client open. The collector follows observed queued/running updates in Steam library manifests, requires the tracked games to return to installed state with completed byte counts, and rechecks throughout the countdown. A merely available update is not an active download. Unreadable or missing manifests, an idle queue at setup or a closed client cannot trigger a shutdown. Steam manifest updates may lag the UI.
- **App**: the process must first be observed running. All instances with that executable name must close. A relaunch during the countdown resets it. A missing sensor snapshot cancels tracking.
- One plan at a time. Smart plans expire after about 24 hours. An API or collector restart, or a gap over 15 seconds between authenticated agent checks, disarms a plan. The Windows service uses a fixed shutdown action, never accepts command strings, and authenticates requests and responses using HMAC-SHA256 and fresh nonces. Use the private HTTPS dashboard. The viewing API key alone cannot create or cancel plans.

For new deployments, run `ops/prepare-shutdown.ps1` once from Windows with the deployment `.env` present. Save `%LOCALAPPDATA%\PCControlCenter\shutdown-key.txt` in your password manager. Only its SHA-256 digest and a separate machine credential go into `.env`. Keep that file private. Recreate the API with the existing Compose overlays. After building the signed collector release as described in `host-collector/README.md`, run `ops/enable-shutdown.ps1` from elevated PowerShell. It provisions `%ProgramData%\PCControlCenter\shutdown-agent.key` and runs the publisher. To disable controls remove that agent file and restart the collector service; remove both SHUTDOWN entries and recreate the API to revoke server access. To rotate, disable, remove the old local key file, and repeat provisioning. When migrating, transfer server secrets privately and preserve the agent credential on the PC.

## License

Project source is available under the [MIT License](LICENSE). Third-party libraries, tools and container images retain their own licenses.
