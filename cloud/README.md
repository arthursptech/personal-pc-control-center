# Encrypted read-only dashboard

The existing WSL host stays authoritative. Once a minute while Ubuntu is running, a systemd job reads the local API and sends one AES-256-GCM encrypted snapshot over HTTPS. A Cloudflare Worker replaces one D1 row. An unlocked, visible browser checks once per minute. The cloud site has no access to shutdown, the collector, raw samples, event logs or the local API key. Its public assets contain no PC data. A separate random 256-bit key unlocks the report in the browser; a derived bearer token authorizes reads, and an independent token authorizes writes. By default the key stays in memory until Lock or page exit. Use the deployed URL only and protect the Cloudflare account that serves the JavaScript.

Use **Workers Free** and **D1 Free** only, on `workers.dev`. No paid plan, domain or R2 subscription is required. At continuous uptime expect about 1,440 uploads per day plus 1,440 reads per continuously visible tab. Free quotas are shared with other applications on the account. Quota exhaustion can interrupt updates. See [Workers pricing](https://developers.cloudflare.com/workers/platform/pricing/) and [D1 pricing](https://developers.cloudflare.com/d1/platform/pricing/).

The snapshot includes last-seen and sensor timestamps, 24 hours of 10-minute peak and average temperatures, the latest drive scan summary, up to 50 completed sessions and 31 recorded energy days (São Paulo). Costs use the default R$0.99588/kWh, 40 W overhead and 90% efficiency. After 150 seconds without a sync, the page shows **No recent sync**: a shutdown and lost connectivity look the same. Recent activity can be missing after shutdown. The snapshot is not a backup.

## Using the mobile dashboard

On iPhone open the deployed URL in Safari, choose **Share → Add to Home Screen**, then open the installed app before saving access. Safari and standalone apps may use separate local storage. The shell is cached for offline use. The snapshot endpoint bypasses the service worker. An encrypted copy of the last valid report is saved in IndexedDB only with saved access, for use if the network is unavailable. Browser data can be evicted; keep the snapshot key separately.

- **Remember me** saves a wrapped key and its non-exportable wrapping key in this browser. Anyone using this browser can open reports. Lock clears this convenience sign-in.
- **Set up passkey lock** under Device access replaces convenience sign-in with a key wrapped using WebAuthn PRF. Confirm the prompts to create and verify the passkey. Protected access requires user verification and locks on leaving the app. If unsupported or cancelled, the previous setting remains. The original snapshot key always works for recovery.
- **Forget this device** clears the local key record and encrypted report. The OS may retain its passkey entry; remove that separately in the password manager if desired.

Tap or slide across a graph for exact readings. Energy shows the last 7 or 31 São Paulo calendar days. Gaming compares the selected session with the preceding session for the same game among the latest 50. Temperatures use the 24 hours ending at sync, with gaps for missing samples. When changing shell assets also bump the cache version in `public/sw.js`.

## First deployment

In PowerShell, from this `cloud` directory, use Node 22+ and the existing Ubuntu distribution with `python3-cryptography`. The preparation step reads the project's `.env`, creates keys once under `/etc/pc-center-cloud` (root only) and generates ignored `wrangler.json` containing verifier hashes. Set `TAILSCALE_HOSTNAME` in `.env` to the Linux host’s full MagicDNS name without a scheme, port or trailing dot. `deploy-vm.sh` sets this automatically. Repeat preparation after an address, hostname or API key change.

```powershell
npm.cmd ci
wsl.exe -d Ubuntu -u root -- python3 setup.py prepare
npm.cmd test
npx.cmd wrangler login
npx.cmd wrangler d1 create pc-center-summary --binding DB --update-config
npx.cmd wrangler d1 execute DB --remote --file=schema.sql
npx.cmd wrangler deploy
```

Check that `wrangler.json` has the returned D1 binding before executing the schema. Choose a free `workers.dev` subdomain when prompted. Use the actual deployed URL below. Display the key privately; save it to a password manager. Do not paste it into chat or use the local dashboard key.

```powershell
wsl.exe -d Ubuntu -u root -- python3 setup.py enable https://pc-center-summary.YOUR-SUBDOMAIN.workers.dev
wsl.exe -d Ubuntu -u root -- python3 setup.py key
```

Open the URL on your phone and unlock it. Compare timestamps and summaries to the private dashboard. On subsequent updates keep the existing D1 binding, skip database creation and run `wrangler deploy` via `npx.cmd`, then repeat `enable` to install any publisher changes. `enable` installs a copy of `sync.py` and the systemd units. The timer retries after failures. For troubleshooting or to stop uploads:

```powershell
wsl.exe -d Ubuntu -u root -- journalctl -u pc-center-cloud.service -n 20
wsl.exe -d Ubuntu -u root -- systemctl disable --now pc-center-cloud.timer
```

Stopping uploads leaves the last encrypted snapshot available. To remove cloud access entirely, delete the `pc-center-summary` Worker and its D1 database from the Cloudflare dashboard. Local telemetry and backups are independent.
