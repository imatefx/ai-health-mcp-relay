import type { ServiceBroker } from "moleculer";
import { PhoneUnavailableError, type HubStatus, type PhoneResult, type PhoneTool, type RelayBackend } from "@imatefx/health-mcp-relay-core";

/** RelayBackend over the `relay.*` Moleculer actions, so MCP requests can be served by any node. */
export function brokerBackend(broker: ServiceBroker): RelayBackend {
  return {
    tools: () => broker.call<PhoneTool[]>("relay.tools"),
    status: () => broker.call<HubStatus>("relay.status"),
    async call(tool, args) {
      try {
        return await broker.call<PhoneResult, { tool: string; arguments: Record<string, unknown> }>("relay.call", { tool, arguments: args });
      } catch (err) {
        // relay.service maps hub availability/protocol errors to this type; restore them for the bridge.
        if ((err as { type?: unknown }).type === "PHONE_UNAVAILABLE") throw new PhoneUnavailableError((err as Error).message);
        throw err;
      }
    },
    logError: (message, err) => broker.logger.error(message, err),
  };
}
