# Control Center frontend

React 19, TypeScript, Tailwind CSS, and Vite power a dark dashboard sized for both desktop and a 390 × 844 phone viewport.

- **Live overview:** CPU/GPU utilization and system RAM, active game and FPS, frame timing, hardware sensors, and the five highest-priority processes reported by the agent. An offline host shows its last active time, driver, and latest completed session report.
- **Game sessions:** filter and browse history, inspect synchronized FPS and temperature samples, and compare the report with the previous completed session.
- **Drivers:** browse detected builds and compare the latest two benchmarks for a selected game. The table includes all returned builds and the number of sessions behind each aggregate.
- **Anomalies and games:** filter and acknowledge diagnostic events, and inspect known executables and tracking status.

## Develop locally

Use Node.js 22.12 or later. Start the API on port 8080, then run from this directory:

```sh
npm ci
npm run dev
```

Open the URL printed by Vite and enter `CONTROL_CENTER_API_KEY`. Dev and preview proxy `/api` and `/ws` to `http://localhost:8080`. For another local API address, put `API_PROXY_TARGET=http://127.0.0.1:18080` in `.env.local`; the browser still connects only to the frontend origin. Never put the API key in a Vite environment variable.

```sh
npm run build     # Type-check and build into dist/
npm run preview   # Serve the production bundle locally
```

To smoke-test a build, sign in and verify the Live view updates over WebSocket, switch between the session timeline and previous-session comparison, select a game in Drivers, and acknowledge a test anomaly. At 390 × 844, check that the navigation stays accessible and wide tables scroll within their panels. To verify the offline report, stop the collector while keeping the API running.

## Container and PWA

From the project root, `docker compose up -d --build control-center-ui` builds this Dockerfile and exposes the UI on port 3000 by default. The final container serves HTTP on port **80**. On the Compose network, Nginx forwards `/api` and `/ws` to `control-center-api:8080`, keeping request paths and query strings intact and upgrading WebSockets. To build just the image from this directory, run `docker build -t control-center-ui .`.

If TLS terminates in front of Nginx, preserve the public `Host` and forward `X-Forwarded-Proto: https` so Nginx can match the browser’s WebSocket origin. For installation, open the production UI over HTTPS (or localhost) and use the browser’s install or **Add to Home Screen** option. The service worker caches the app shell for offline launch. API responses and telemetry are not cached by the service worker; the API must be reachable to load live and historical data. An offline **PC** can still be viewed when the VM is reachable.

## Authentication and transport

REST requests to `/api/v1` use `X-API-Key`. `/ws/live` uses the same origin (`ws:` over HTTP or `wss:` over HTTPS) and sends the raw API key as the first text frame. On disconnect, the dashboard retries the socket and refreshes the last known state over REST. The key stays in browser session storage until the tab session ends or you choose **Change API key**.
