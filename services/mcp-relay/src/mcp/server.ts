import type { ServiceBroker } from "moleculer";
import { Server } from "@modelcontextprotocol/sdk/server/index.js";
import { CallToolRequestSchema, ListToolsRequestSchema, type CallToolResult, type Tool } from "@modelcontextprotocol/sdk/types.js";
import type { PhoneResult, PhoneTool } from "../relay/protocol.js";

const STATUS_TOOL: Tool = {
  name: "get_phone_status",
  title: "Phone connection status",
  description:
    "Whether the user's phone is connected to the relay right now, when it was last seen, its model, timezone, and how many health tools it offers. " +
    "Call this when a health tool reports the phone as offline.",
  inputSchema: { type: "object", properties: {} },
  annotations: { readOnlyHint: true, openWorldHint: false },
};

const INSTRUCTIONS =
  "Live personal health data from the user's Android phone via Health Connect (Samsung Health / Galaxy Watch, Google Fit, Fitbit, …). " +
  "Each health tool runs on the phone at call time, so the phone must be online. Dates are local calendar dates in the phone's timezone; " +
  "call get_health_overview first to learn today's date and which data types are permitted. Prefer aggregated tools (daily summaries, heart rate) " +
  "for totals: Health Connect de-duplicates overlapping data from multiple apps there, while raw records can overlap.";

const text = (s: string, isError = false): CallToolResult => ({ content: [{ type: "text", text: s }], ...(isError ? { isError } : {}) });

/** A fresh MCP server per request (stateless Streamable HTTP) bridging to `relay.*` actions. */
export function buildMcpServer(broker: ServiceBroker): Server {
  const server = new Server(
    { name: "android-health-relay", version: "0.2.0" },
    { capabilities: { tools: {} }, instructions: INSTRUCTIONS },
  );

  server.setRequestHandler(ListToolsRequestSchema, async () => {
    const phoneTools = await broker.call<PhoneTool[]>("relay.tools");
    return { tools: [STATUS_TOOL, ...phoneTools.filter((t) => t.name !== STATUS_TOOL.name)] as Tool[] };
  });

  server.setRequestHandler(CallToolRequestSchema, async (req): Promise<CallToolResult> => {
    const { name, arguments: args = {} } = req.params;
    if (name === STATUS_TOOL.name) return text(JSON.stringify(await broker.call("relay.status")));

    const known = await broker.call<PhoneTool[]>("relay.tools");
    if (!known.some((t) => t.name === name)) return text(`Unknown tool: ${name}`, true);

    try {
      const res = await broker.call<PhoneResult, { tool: string; arguments: Record<string, unknown> }>("relay.call", { tool: name, arguments: args });
      return { content: res.content as CallToolResult["content"], ...(res.isError ? { isError: true } : {}) };
    } catch (err) {
      const e = err as { code?: unknown; type?: unknown; message?: string };
      // Phone-availability errors are written for the model; anything else stays in the server log.
      if (e.type === "PHONE_UNAVAILABLE") return text(e.message ?? "Phone unavailable", true);
      broker.logger.error(`tool ${name} failed`, err);
      return text("The relay failed to run this tool. Check the server logs.", true);
    }
  });

  return server;
}
