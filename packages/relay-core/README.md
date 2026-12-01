# @imatefx/health-mcp-relay-core

The transport between MCP clients (Claude, etc.) and a phone that runs health tools live against Health Connect.

relay-core has no authentication, accounts or billing. Deployments add those around it. The self-hosted relay in [`services/mcp-relay`](https://github.com/imatefx/ai-health-mcp-relay/tree/main/services/mcp-relay) is a complete example.

## Install

```sh
npm install @imatefx/health-mcp-relay-core
```

Requires Node.js 22 or later. The package is ESM; on Node.js 22.12 and later, CommonJS code can also `require()` it.

relay-core does not depend on any WebSocket library. You create the WebSocket server yourself and hand each authenticated socket to `DeviceHub.attach()`. It accepts anything that matches the exported `RelaySocket` interface (`send`, `close`, `terminate`, `ping`, `on`). The [`ws`](https://github.com/websockets/ws) package's `WebSocket` matches it, and that is what the example below uses (`npm install ws`).

## What it exports

- **Protocol** (`PROTOCOL_VERSION`, `CloseCode`, `toolSchema`, `helloSchema`, `resultSchema`, `MAX_MANIFEST_BYTES`, `MAX_RESULT_TEXT`, and the types `PhoneTool`, `Hello`, `PhoneResult`, `CallMessage`): zod schemas and limits for the phone ⇄ relay WebSocket contract ([docs/relay-protocol.md](https://github.com/imatefx/ai-health-mcp-relay/blob/main/docs/relay-protocol.md)).
- **`DeviceHub`**: owns one phone's WebSocket (any `RelaySocket`). It handles hello and manifest, heartbeats, call/result matching, timeouts, the concurrency cap, and replacing an older connection. Options are typed as `HubOptions`; `hub.status()` returns a `HubStatus`.
- **`PhoneUnavailableError`**, **`PhoneProtocolError`**: what `hub.call()` rejects with when the phone is offline, busy or timed out, or answers in a shape the protocol does not allow. Their messages are written for the model to read.
- **`buildMcpServer(backend, opts?)`**: an MCP server (`Server` from `@modelcontextprotocol/sdk`) exposing the phone's tool manifest plus `get_phone_status` (`STATUS_TOOL_NAME`). It talks to a `RelayBackend`, so a deployment decides how to find the caller's phone. `opts` (`McpBridgeOptions`) can override the server name, version and `DEFAULT_INSTRUCTIONS`.
- **`hubBackend(hub)`**: the simplest `RelayBackend`, backed by one `DeviceHub` in the same process.
- **`fileManifestStore(dir)`**: keeps the last `Manifest` on disk (`<dir>/manifest.json`) so tools stay listed while the phone is offline. Implement `ManifestStore` to keep it elsewhere.

## Usage

A minimal single-phone relay. It imports `ws` and `@modelcontextprotocol/sdk` directly, so add both to your own dependencies. Authenticate both the phone's WebSocket upgrade and the MCP endpoint before using this in anything reachable from a network.

```ts
import { createServer } from "node:http";
import { WebSocketServer } from "ws";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { DeviceHub, buildMcpServer, hubBackend, fileManifestStore } from "@imatefx/health-mcp-relay-core";

const hub = new DeviceHub({ manifestStore: fileManifestStore("./data") });
await hub.loadCachedManifest(); // list the last known tools before the phone connects
hub.start(); // heartbeats

const backend = hubBackend(hub);
const wss = new WebSocketServer({ noServer: true });

const server = createServer(async (req, res) => {
  // One MCP server per request (stateless Streamable HTTP).
  const mcp = buildMcpServer(backend);
  const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined });
  res.on("close", () => void mcp.close());
  await mcp.connect(transport);
  await transport.handleRequest(req, res);
});

server.on("upgrade", (req, socket, head) => {
  // Check the phone's credentials here, then hand the socket to the hub.
  wss.handleUpgrade(req, socket, head, (ws) => hub.attach(ws));
});

server.listen(3000);
```

A multi-tenant deployment keeps one `DeviceHub` per user (or per device). It implements `RelayBackend` to pick the caller's hub and to check entitlements before calling `hub.call`.

## License

Apache-2.0. See [LICENSE](./LICENSE).
