# e2e

Black-box end-to-end suites. Neither imports relay code: they talk to a running relay over HTTP and WebSocket only.

## `pnpm --filter e2e e2e:docker` (also `test`)

1. Builds `services/mcp-relay/Dockerfile` as `mcp-relay:e2e`.
2. Starts the image on an OS-assigned port with random secrets and a fresh named volume.
3. Drives it with:
   - a simulated phone that speaks [docs/relay-protocol.md](../docs/relay-protocol.md) and sends the real 9-tool manifest (`fixtures/manifest.json`);
   - an MCP SDK client that runs the full OAuth flow (401 challenge, protected-resource metadata, AS metadata, dynamic registration with a loopback redirect, consent page, `POST /oauth/login`, PKCE token exchange).
4. Covers tool calls, offline and busy phones, replacement (4000), bad hello (4002), refresh-token rotation and family revocation, a fresh container on the same volume, and the phone reconnecting after `docker restart`.

Containers and volumes are labelled `e2e.mcp-relay=1` and are removed in `afterAll`. Without Docker the suite is skipped with a message.

| Env | Effect |
|---|---|
| `E2E_IMAGE` | Image tag to test. Default `mcp-relay:e2e`. |
| `E2E_SKIP_BUILD=1` | Reuse an existing image instead of building one. CI uses this. |
| `E2E_REQUIRE_DOCKER=1` | Fail, instead of skipping, when Docker is unavailable. |

## `pnpm --filter e2e e2e:device`

Runs against a real relay with a real phone connected. It is read-only: it only lists and calls tools.

```sh
RELAY_URL=http://localhost:3000 MCP_TOKEN=... pnpm --filter e2e e2e:device
```

The suite:

- validates every phone tool's response against `device/schemas.ts`;
- checks argument errors;
- checks cross-tool invariants on real Health Connect data:
  - a day's totals are the same whatever the range start (the first-bucket regression);
  - daily `sleepMinutes` equals the summed asleep minutes of that day's single-source sessions, within 1 minute;
  - hourly heart-rate buckets roll up to the daily min and max;
  - nutrition totals match the daily summary.

The relay needs a static `MCP_TOKEN`.
