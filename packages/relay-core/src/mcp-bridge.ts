import { Server } from "@modelcontextprotocol/sdk/server/index.js";
import { CallToolRequestSchema, ListToolsRequestSchema, type CallToolResult, type Tool } from "@modelcontextprotocol/sdk/types.js";
import { PhoneProtocolError, PhoneUnavailableError, type HubStatus } from "./hub.js";
import type { PhoneResult, PhoneTool } from "./protocol.js";

/**
 * What the MCP bridge needs from whoever owns the phone connection. The self-hosted relay backs this
 * with a single DeviceHub; a multi-tenant deployment resolves the caller's own phone (and can enforce
 * entitlements) before delegating.
 *
 * `call` must reject with PhoneUnavailableError / PhoneProtocolError for conditions the model should
 * see (offline, busy, timeout, malformed answer). Any other error is logged and hidden from the client.
 */
export interface RelayBackend {
  tools(): Promise<PhoneTool[]>;
  status(): Promise<HubStatus>;
  call(tool: string, args: Record<string, unknown>): Promise<PhoneResult>;
  logError?(message: string, err: unknown): void;
}

export const STATUS_TOOL_NAME = "get_phone_status";

const STATUS_TOOL: Tool = {
  name: STATUS_TOOL_NAME,
  title: "Phone connection status",
  description:
    "Whether the user's phone is connected to the relay right now, when it was last seen, its model, timezone, and how many health tools it offers. " +
    "Call this when a health tool reports the phone as offline.",
  inputSchema: { type: "object", properties: {} },
  annotations: { readOnlyHint: true, openWorldHint: false },
};

export const DEFAULT_INSTRUCTIONS =
  "Live personal health data from the user's Android phone via Health Connect (Samsung Health / Galaxy Watch, Google Fit, Fitbit, …). " +
  "Each health tool runs on the phone at call time, so the phone must be online. Dates are local calendar dates in the phone's timezone; " +
  "call get_health_overview first to learn today's date and which data types are permitted. Prefer aggregated tools (daily summaries, heart rate) " +
  "for totals: Health Connect de-duplicates overlapping data from multiple apps there, while raw records can overlap.";

const text = (s: string, isError = false): CallToolResult => ({ content: [{ type: "text", text: s }], ...(isError ? { isError } : {}) });

export interface McpBridgeOptions {
  name?: string;
  version?: string;
  instructions?: string;
}

/**
 * Builds an MCP server whose tools are the phone's manifest plus `get_phone_status`.
 * Create one per request for stateless Streamable HTTP.
 */
export function buildMcpServer(backend: RelayBackend, opts: McpBridgeOptions = {}): Server {
  const server = new Server(
    { name: opts.name ?? "ai-health-mcp-relay", version: opts.version ?? "0.2.0" },
    { capabilities: { tools: {} }, instructions: opts.instructions ?? DEFAULT_INSTRUCTIONS },
  );

  server.setRequestHandler(ListToolsRequestSchema, async () => {
    const phoneTools = await backend.tools();
    return { tools: [STATUS_TOOL, ...phoneTools.filter((t) => t.name !== STATUS_TOOL_NAME)] as Tool[] };
  });

  server.setRequestHandler(CallToolRequestSchema, async (req): Promise<CallToolResult> => {
    const { name, arguments: args = {} } = req.params;
    if (name === STATUS_TOOL_NAME) return text(JSON.stringify(await backend.status()));

    const known = await backend.tools();
    if (!known.some((t) => t.name === name)) return text(`Unknown tool: ${name}`, true);

    try {
      const res = await backend.call(name, args);
      return { content: res.content as CallToolResult["content"], ...(res.isError ? { isError: true } : {}) };
    } catch (err) {
      // Availability/protocol errors are written for the model; anything else stays in the server log.
      if (err instanceof PhoneUnavailableError || err instanceof PhoneProtocolError) return text(err.message, true);
      backend.logError?.(`tool ${name} failed`, err);
      return text("The relay failed to run this tool. Check the server logs.", true);
    }
  });

  return server;
}
