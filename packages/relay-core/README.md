# @imatefx/relay-core

The transport between MCP clients (Claude, etc.) and a phone that runs health tools live against Health Connect. Apache-2.0.

- **`protocol`**: zod schemas and limits for the phone ⇄ relay WebSocket contract ([docs/relay-protocol.md](../../docs/relay-protocol.md)).
- **`DeviceHub`**: owns one phone's WebSocket. It handles hello and manifest, heartbeats, call/result matching, timeouts, the concurrency cap, and replacing an older connection.
- **`buildMcpServer(backend)`**: an MCP server exposing the phone's tool manifest plus `get_phone_status`. It talks to a `RelayBackend`, so a deployment decides how to find the caller's phone.
- **`fileManifestStore(dir)`**: keeps the last manifest on disk so tools stay listed while the phone is offline. Implement `ManifestStore` to keep it elsewhere.

relay-core has no authentication, accounts or billing. Deployments add those around it.

```ts
import { DeviceHub, buildMcpServer, hubBackend, fileManifestStore } from "@imatefx/relay-core";

const hub = new DeviceHub({ manifestStore: fileManifestStore("./data") });
hub.start();
// After authenticating the phone's WebSocket upgrade:  hub.attach(ws)
// For each MCP request (stateless Streamable HTTP):     buildMcpServer(hubBackend(hub)).connect(transport)
```

A multi-tenant deployment keeps one `DeviceHub` per user (or per device). It implements `RelayBackend` to pick the caller's hub and to check entitlements before calling `hub.call`.
