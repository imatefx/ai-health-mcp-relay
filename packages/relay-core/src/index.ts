/**
 * relay-core: the transport between MCP clients and a phone running health tools.
 *
 * - protocol: the phone ⇄ relay WebSocket contract (docs/relay-protocol.md)
 * - DeviceHub: holds one phone connection, forwards calls, matches results
 * - buildMcpServer: an MCP server exposing a RelayBackend's tools
 *
 * It knows nothing about accounts, auth or billing; deployments wrap it with those.
 */
export * from "./protocol.js";
export { DeviceHub, PhoneProtocolError, PhoneUnavailableError, type HubOptions, type HubStatus, type Manifest, type RelaySocket } from "./hub.js";
export { fileManifestStore, type ManifestStore } from "./manifest-store.js";
export { buildMcpServer, DEFAULT_INSTRUCTIONS, STATUS_TOOL_NAME, type McpBridgeOptions, type RelayBackend } from "./mcp-bridge.js";
export { hubBackend } from "./hub-backend.js";
