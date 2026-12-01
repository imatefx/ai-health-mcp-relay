<div align="center">

<img src="docs/images/logo.svg" width="96" height="96" alt="AI Health MCP Relay logo" />

# AI Health MCP Relay

**Ask your AI about your health: steps, sleep, heart rate, workouts. Answers come live from your own phone.**

Works with Claude, ChatGPT and other MCP clients

Galaxy Watch · Samsung Health · Google Fit · Fitbit · anything that writes to **Health Connect**

[![CI (Android)](https://github.com/imatefx/ai-health-mcp-relay/actions/workflows/ci-android.yml/badge.svg)](https://github.com/imatefx/ai-health-mcp-relay/actions/workflows/ci-android.yml)
[![CI (Node)](https://github.com/imatefx/ai-health-mcp-relay/actions/workflows/ci-node.yml/badge.svg)](https://github.com/imatefx/ai-health-mcp-relay/actions/workflows/ci-node.yml)
[![npm](https://img.shields.io/npm/v/@imatefx/health-mcp-relay-core?label=relay-core)](https://www.npmjs.com/package/@imatefx/health-mcp-relay-core)
[![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)

🚀 **[Hosted beta: health.imatefx.com](https://health.imatefx.com)** · [Privacy policy](https://health.imatefx.com/privacy) · [Terms](https://health.imatefx.com/terms) · [Support](https://health.imatefx.com/support) · [Delete account](https://health.imatefx.com/delete-account)

📖 **[Project page](https://stalin-pereira.com/ai-health-mcp-relay/)** · [Getting started](https://stalin-pereira.com/ai-health-mcp-relay/getting-started/) · [Privacy model](https://stalin-pereira.com/ai-health-mcp-relay/privacy/) · [Self-hosting](https://stalin-pereira.com/ai-health-mcp-relay/self-hosting/) · [How I built it](https://stalin-pereira.com/building-ai-health-mcp-relay/)

*"How did I sleep this week compared to last week?"* · *"Was my resting heart rate higher on days I ran?"* · *"How many steps did I average in November?"*

</div>

<p align="center">
  <img src="docs/images/home-connected.png" width="220" alt="Connected to the relay" />
  <img src="docs/images/pair-confirm.png" width="220" alt="Pairing confirmation" />
  <img src="docs/images/permissions.png" width="220" alt="Health Connect permissions" />
</p>

## Why it's different

- 🔒 **Your data never sits on a server.** The phone answers every question live from Health Connect. The relay only forwards the question and the answer; it stores no health data.
- 👀 **You see every request.** The notification shows which tool your AI used and when, never the values. One tap pauses access.
- ⚡ **Works with the AI you already use.** It's a standard [MCP](https://modelcontextprotocol.io) server with OAuth 2.1: paste one URL into claude.ai, Claude Desktop or Claude Code.
- 🧮 **Correct totals.** Uses Health Connect's aggregate API, so steps counted by both your watch and Google Fit aren't double-counted.
- 🛠️ **Open source and self-hostable.** Run your own relay with one Docker container, or use the hosted beta.

## Get started

**Hosted beta (easiest):**
1. Install the Android app: download the APK from the [latest Android release](https://github.com/imatefx/ai-health-mcp-relay/releases?q=android-v&expanded=true) (Play Store listing coming soon).
2. Sign in at **[health.imatefx.com](https://health.imatefx.com)** with Google and choose **Pair a phone**.
3. Scan the QR code with your phone's camera and tap **Pair**.
4. Add `https://health.imatefx.com/mcp` as a connector in your AI client:
   - **claude.ai:** Settings → Connectors → Add custom connector.
   - **ChatGPT:** Plugins → Add → Add custom MCP server (authentication: OAuth).

**Self-hosted:** run the relay below, then in the app open **Self-hosted relay** and enter your relay URL and device token.

<p align="center">
  <img src="docs/images/home-not-paired.png" width="220" alt="Connect your AI" />
  <img src="docs/images/pair-with-code.png" width="220" alt="Pair with code" />
  <img src="docs/images/home-light.png" width="220" alt="Light theme" />
</p>

## How it works

```
 Galaxy Watch ─► Samsung Health ─┐
 Google Fit / Fitbit / … ────────┴─► Health Connect (on the phone)
                                          ▲ live queries + de-duplicating aggregates
                                          │
                                   apps/android  (foreground service)
                                          │ outbound WebSocket, device token
                                          ▼
 Claude ──MCP + OAuth 2.1──► relay  (stores no health data)
```

- **Phone:** does all the querying and processing. It sends its tool list when it connects, so tools are defined only in Kotlin.
- **Relay:** only a communication layer. It handles MCP and OAuth for your AI client and forwards each tool call to the phone over the WebSocket. If the phone is offline, tools return a clear "phone offline" error.
- **Why a relay at all:** Health Connect has no cloud API, and phones can't accept inbound connections. A small public relay solves both.
- **Google Fit:** its APIs are deprecated. Its data reaches this app through Fit's own Health Connect sync.

## Layout

| Path | What |
|------|------|
| `apps/android` | Kotlin/Compose app: Health Connect permissions, the relay foreground service, and the health tools. See its README. |
| `packages/relay-core` | The reusable transport: the protocol schemas, `DeviceHub` (one phone connection), and the MCP bridge over a `RelayBackend` interface. It has no auth, accounts or billing. |
| `services/mcp-relay` | The self-hosted, single-user relay built on relay-core. Moleculer services: `relay` holds the phone connection, and `api` runs Express with the OAuth server, `/mcp` and the `/device/ws` upgrade. |
| `docs/relay-protocol.md` | The WebSocket contract between the phone and the relay. Change both sides together. |

## Run the relay

```bash
pnpm install
cd services/mcp-relay
cp .env.example .env      # set DEVICE_TOKEN (openssl rand -hex 32), ADMIN_PASSWORD, PUBLIC_URL
set -a; source .env; set +a
pnpm dev                  # or: pnpm build && pnpm start
pnpm test
```

### Docker

```bash
docker build -f services/mcp-relay/Dockerfile -t mcp-relay .     # from the repo root
docker run -d --name mcp-relay -p 3000:3000 \
  -e PUBLIC_URL=https://health.example.com \
  -e DEVICE_TOKEN=... -e ADMIN_PASSWORD=... \
  -v mcp-relay-data:/data mcp-relay
```

The image runs as a non-root user, keeps its state in the `/data` volume, and has a health check on `/healthz`.

Deploy it somewhere both the phone and your AI client can reach over **HTTPS**, such as a small VPS behind Caddy, Fly.io, or `tailscale funnel`. Set `PUBLIC_URL` to that origin, and `TRUST_PROXY=1` when behind a reverse proxy. `DATA_DIR` holds only these files: the cached tool list, the OAuth clients and refresh tokens, and the JWT signing key.

## Connect an AI client

The relay is an OAuth 2.1 authorization server. It supports protected-resource metadata, dynamic client registration and PKCE, which is what Claude and other MCP clients expect. You only need the URL:

- **claude.ai / Claude Desktop:** Settings → Connectors → Add custom connector → `https://<your-host>/mcp`.
- **Claude Code:** `claude mcp add --transport http android-health https://<your-host>/mcp`, then run `/mcp` to sign in.

A consent page opens and shows the exact address it will send access to. Enter `ADMIN_PASSWORD`, then click **Allow**. Access tokens last 1 hour. Refresh tokens last 60 days and are rotated on every use.

Other ways to sign in:
- **Other clients:** registration only accepts redirects to `OAUTH_REDIRECT_HOSTS` (default `claude.ai,claude.com`) and loopback addresses. Add hosts such as `chatgpt.com`, or custom schemes through `OAUTH_REDIRECT_SCHEMES`, to allow other clients.
- **Scripts:** set `MCP_TOKEN` and send `Authorization: Bearer $MCP_TOKEN`.

To sign every client out, change `ADMIN_PASSWORD` and restart.

## Tools

The phone defines the tools, and `tools/list` passes them through. The relay adds `get_phone_status` (connected, last seen, device, timezone).

The phone provides overview, daily summaries, sleep, exercise, heart rate and HRV, vitals, body measurements, nutrition, and raw records. All dates are local calendar dates on the phone. Totals use Health Connect's aggregate API, which removes duplicates between apps (for example Samsung Health and Google Fit both counting steps) according to your app priority.

## Changelog

See [CHANGELOG.md](CHANGELOG.md). Every change lands through a pull request; components are versioned and tagged separately (`android-v*`, `relay-core-v*`, `mcp-relay-v*`).

## Testing

| Layer | Command (from the repo root) | Where it runs |
|-------|------------------------------|---------------|
| TS unit | `pnpm test:unit` | `node` job, every PR |
| TS integration (real relay over HTTP/WebSocket) | `pnpm test:integration` | `node` job, every PR |
| All TS unit + integration | `pnpm test` | |
| TS coverage | `pnpm coverage` (reports in `packages/relay-core/coverage/` and `services/mcp-relay/coverage/`) | `node` job, every PR |
| Docker e2e (built image, simulated phone, full OAuth) | `pnpm test:e2e` (needs Docker) | `e2e-docker` job, every PR |
| Android JVM unit + coverage | `cd apps/android && ./gradlew :app:testDebugUnitTest :app:koverHtmlReportDebug :app:koverVerifyDebug` (JDK 21) | `android` job, every PR |
| Android emulator e2e (seeded Health Connect + Docker relay) | `./gradlew :app:connectedDebugAndroidTest` with an API 34 emulator | `e2e-emulator` job, nightly and on manual dispatch |
| Real phone (read-only) | `RELAY_URL=... MCP_TOKEN=... pnpm --filter e2e e2e:device` | local only, see [e2e/README.md](e2e/README.md) |

CI fails when line coverage drops below **80%** in any of `relay-core`, `mcp-relay` or the Android app. Branch coverage is reported but not enforced. Each run puts a lines/branches table in the job summary and uploads the HTML, lcov and JSON (or Kover XML) reports as artifacts. No third-party coverage service is used.

## License

| Part | License |
|------|---------|
| `packages/relay-core`, `docs/relay-protocol.md` | [Apache-2.0](packages/relay-core/LICENSE) |
| Everything else (`apps/android`, `services/mcp-relay`, …) | [AGPL-3.0-only](LICENSE) |

- **Apache-2.0 for the protocol and transport:** anyone can build a compatible phone app or relay.
- **AGPL for the app and self-hosted server:** anyone can run, audit and modify them. Anyone who offers a modified version as a network service must publish their changes.

Copyright © 2026 Stalin Pereira.
