import type { DeviceHub } from "./hub.js";
import type { RelayBackend } from "./mcp-bridge.js";

/** The simplest RelayBackend: one DeviceHub in the same process. */
export function hubBackend(hub: DeviceHub, logError?: RelayBackend["logError"]): RelayBackend {
  return {
    tools: async () => hub.tools(),
    status: async () => hub.status(),
    call: (tool, args) => hub.call(tool, args),
    logError,
  };
}
