# android-health-mcp

Let Claude (or any MCP client) query your phone's health data **live**: Galaxy Watch / Samsung Health, Google Fit, Fitbit, and anything else that writes to **Health Connect**.

```
 Galaxy Watch ─► Samsung Health ─┐
 Google Fit / Fitbit / … ────────┴─► Health Connect (on the phone)
                                          ▲ live queries + de-duplicating aggregates
                                          │
                                   apps/android  (foreground service)
                                          │ outbound WebSocket, Bearer DEVICE_TOKEN
                                          ▼
 Claude ──MCP + OAuth 2.1──► services/mcp-relay  (Moleculer + Express, stores no health data)
```

- **Phone:** does all the querying and processing. It sends its tool list when it connects, so tools are defined only in Kotlin.
- **Relay:** only a communication layer. It handles MCP and OAuth for Claude and forwards each tool call to the phone over the WebSocket. If the phone is offline, tools return a clear "phone offline" error.
- **Why a relay at all:** Health Connect has no cloud API, and phones can't accept inbound connections. A small public relay solves both.
- **Google Fit:** its APIs are deprecated. Its data reaches this app through Fit's own Health Connect sync.

## Layout

| Path | What |
|------|------|
| `apps/android` | Kotlin/Compose app: Health Connect permissions, the relay foreground service, and the health tools. See its README. |
| `services/mcp-relay` | Moleculer services. `relay` holds the phone connection and routes calls. `api` runs Express with the OAuth server, `/mcp`, and the `/device/ws` upgrade. |
| `docs/relay-protocol.md` | The WebSocket contract between the two. Change both sides together. |

## Run the relay

```bash
pnpm install
cd services/mcp-relay
cp .env.example .env      # set DEVICE_TOKEN (openssl rand -hex 32), ADMIN_PASSWORD, PUBLIC_URL
set -a; source .env; set +a
pnpm dev                  # or: pnpm build && pnpm start
pnpm test
```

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
