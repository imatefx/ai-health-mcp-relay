# Relay protocol (phone ⇄ relay server)

> Licensed under [Apache-2.0](../packages/relay-core/LICENSE). Implementations of this protocol may use any license.

The phone runs every health query live against Health Connect. The relay server terminates MCP for Claude and forwards tool calls to the phone over one WebSocket. The server stores no health data.

```
Claude ──MCP (Streamable HTTP, Bearer MCP_TOKEN)──► relay /mcp
                                                     │ tools/list → phone's manifest
                                                     │ tools/call → {"type":"call"} ──► phone
phone ──WebSocket (Bearer DEVICE_TOKEN, outbound)──► relay /device/ws
```

Change this doc, `services/health-server/src/relay/protocol.ts`, and `apps/android/.../relay/` together.

## Connection

```
GET wss://<host>/device/ws
Authorization: Bearer <DEVICE_TOKEN>
```

- The server rejects the upgrade with HTTP 401 for a bad token, before any WebSocket is created.
- **One phone at a time.** A new authenticated connection replaces the old one. The old socket is closed with code `4000` ("replaced"). Calls in flight on the old socket fail.
- **Revoked:** a server that supports pairing (see *Pairing (optional)*) closes the socket with code `4003` ("revoked") when the device is removed or its account is deleted.
- **Keepalive:** the server sends a WebSocket ping every 25 s and closes the connection if no pong arrives within 60 s. The phone should also set a client ping interval (OkHttp `pingInterval(20s)`).
- **Reconnect:** the phone reconnects with exponential backoff (1 s doubling to a 60 s cap, with jitter), and immediately when the network comes back.
- **Size limit:** the maximum frame is 8 MiB. Tools must keep results well under this (see *Result size*).
- **Encoding:** every frame is one JSON text message.

## Messages

### phone → server: `hello` (must be the first message, within 10 s)

```jsonc
{
  "type": "hello",
  "protocol": 1,
  "device": { "id": "stable-uuid", "model": "SM-S928B", "appVersion": "0.2.0" },
  "timezone": "Asia/Kolkata",            // IANA zone of the phone
  "tools": [                              // MCP Tool definitions, passed through verbatim to tools/list
    {
      "name": "get_daily_summaries",
      "title": "Daily summaries",
      "description": "…",
      "inputSchema": { "type": "object", "properties": { "from": { "type": "string", "format": "date" } } },
      "annotations": { "readOnlyHint": true, "openWorldHint": false }
    }
  ]
}
```

The server replies `{"type":"welcome","protocol":1}`. It closes with code `4002` and a reason if any of these hold:

- `protocol` is unsupported.
- The hello is invalid.
- The serialized `tools` array is over **256 KiB**.

Tool limits:

| Field | Limit |
|---|---|
| `name` | `[a-zA-Z0-9_-]{1,64}` |
| `title` | 128 characters |
| `description` | 2048 characters |

`annotations` may contain only `title`, `readOnlyHint`, `openWorldHint`, `idempotentHint` and `destructiveHint`. The server strips any other keys before passing tools to clients.

If a different `device.id` connects than the cached one, the server logs a warning and reports it in `get_phone_status.deviceChanged`.

The phone may send `hello` again at any time, e.g. after permissions change. The new manifest replaces the old one.

### server → phone: `call`

```jsonc
{ "type": "call", "id": "c0f1…", "tool": "get_sleep_sessions", "arguments": { "from": "2026-11-24" }, "timeoutMs": 25000 }
```

### phone → server: `result`

Success. `content` is the MCP `CallToolResult.content` array, passed through verbatim:

```jsonc
{ "type": "result", "id": "c0f1…", "content": [ { "type": "text", "text": "{\"nights\":[…]}" } ] }
```

`content` must be **exactly one** `text` item of at most 600 KiB. A result with any other shape fails that call straight away as "malformed".

Tool-level failure, shown to Claude as `isError: true`. Use this for things like a missing Health Connect permission, a bad argument or an unknown tool:

```jsonc
{ "type": "result", "id": "c0f1…", "isError": true, "content": [ { "type": "text", "text": "Permission for sleep data not granted on the phone" } ] }
```

- **Ordering:** results may arrive in any order. The server matches them by `id`.
- **Timeouts:** if no result arrives within `timeoutMs`, the server fails the call. A late result is ignored.
- **Unexpected messages:** unknown `type`s are ignored by both sides, to stay forward compatible.

## Server-side behaviour

- **`tools/list`:**
  - Returns the server's own `get_phone_status` tool, plus the manifest from the most recent `hello`.
  - The manifest is kept after the phone disconnects, in memory and in `DATA_DIR/manifest.json`, so Claude still sees the tools while the phone is offline.
- **`tools/call`:**
  - For a phone tool while the phone is offline, the server returns `isError: true` with "phone offline, last seen …".
  - The server allows at most 8 concurrent calls. Beyond that it returns `isError: true` ("phone busy").
- **`get_phone_status`:**
  - Answered by the server itself.
  - Returns `{ connected, lastSeenAt, device, timezone, toolCount }`.

## Close codes

| Code | Meaning | Phone behaviour |
|---|---|---|
| `4000` | Replaced by a newer connection for the same account | Stop reconnecting until the user starts the relay again |
| `4002` | Invalid `hello` (or, on a hosted relay, a different `device.id` than the paired one) | Stop reconnecting |
| `4003` | Revoked: the device was removed or its account deleted (pairing servers only) | Clear the device token, stop reconnecting, turn auto-connect off and tell the user to pair again |

Any other close, and network errors, are retried with backoff. HTTP 401 at the upgrade stops reconnecting; if the token came from pairing, the phone treats it like `4003`.

## Pairing (optional)

A self-hosted relay is configured by typing its URL and a shared `DEVICE_TOKEN` into the phone. A hosted, multi-user relay can instead hand out one-time pairing codes, so each phone gets its own device token without the user ever seeing it. The self-host relay does not implement pairing; the phone supports both.

### Pairing link

The relay's dashboard shows the code and a link (also as a QR code):

```
aihealthmcp://pair?relay=<url-encoded relay base URL>&code=XXXX-XXXX
```

The phone:

- accepts only `https://` relay URLs (debug builds also allow `http://` to `localhost`, `127.0.0.1` and `10.0.2.2`), and rejects URLs with credentials, a query or a fragment;
- always shows the relay host and asks the user to confirm before redeeming, so a link can't silently re-point the phone;
- also offers manual entry of the relay URL and the code.

Codes are 8 characters of Crockford base32, shown as `XXXX-XXXX`. Both sides normalise them: upper case, dashes removed, `I`/`L` → `1`, `O` → `0`.

### Redeem

```
POST <relay>/api/pair/redeem
Content-Type: application/json

{ "code": "XXXX-XXXX", "device": { "installationId": "stable-uuid", "model": "SM-S928B", "appVersion": "0.2.0" } }
```

- `installationId` is the same stable id the phone sends as `hello.device.id`.
- No cookies or other credentials are sent.

| Response | Meaning |
|---|---|
| `200 { "deviceId", "deviceToken", "relayUrl" }` | Paired. `deviceToken` is shown only once; the phone stores it and connects to `relayUrl`'s `/device/ws` with it. |
| `400 { "error": "invalid_code" }` | Unknown, expired or already used code (all indistinguishable) |
| `429` | Too many attempts (rate limited per IP) |

The phone uses the returned `relayUrl` only when it has the same scheme and host as the URL the user confirmed; otherwise it keeps the confirmed URL. After pairing it stores the URL and token and turns on auto-connect.

### Revocation

When a paired device is removed, the server closes its live socket with `4003` and rejects later upgrades with HTTP 401. The phone clears its token, stops reconnecting and shows "This phone was removed from your account. Pair again."

## Phone-side tool conventions

- **Dates:** every date argument and output is a local calendar date (`YYYY-MM-DD`) in the phone's timezone. Ranges are inclusive: `from`/`to`.
- **Totals:** these come from Health Connect's aggregate API (`aggregate` / `aggregateGroupByPeriod` / `aggregateGroupByDuration`). It removes duplicate data between apps using the user's app priority. Raw records from different apps can overlap and must never be summed.
- **Result size:** results are JSON text in a single `text` content item. Tools enforce maximum ranges and limits so a result stays under about 512 KiB.
