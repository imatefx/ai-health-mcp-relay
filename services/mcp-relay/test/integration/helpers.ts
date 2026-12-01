import { createServer, type AddressInfo } from "node:net";
import { randomBytes } from "node:crypto";
import { WebSocket } from "ws";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { createApp, type AppOptions } from "../../src/broker.js";

export const DEVICE_TOKEN = "device-token-0123456789abcdef";
export const STATIC_MCP_TOKEN = "static-mcp-token-0123456789ab";
export const PASSWORD = "correct horse battery";

/**
 * An OS-assigned free port. A computed range is unsafe: it can land on ports fetch() refuses
 * (the Fetch spec's "bad ports", e.g. 4190) or collide with other processes.
 */
async function freePort(): Promise<number> {
  const srv = createServer();
  await new Promise<void>((resolve) => srv.listen(0, "127.0.0.1", resolve));
  const { port } = srv.address() as AddressInfo;
  await new Promise<void>((resolve) => srv.close(() => resolve()));
  return port;
}

export async function startRelay(overrides: Partial<AppOptions> = {}) {
  const port = await freePort();
  const base = `http://localhost:${port}`;
  const app = await createApp({
    port,
    publicUrl: new URL(base),
    deviceToken: DEVICE_TOKEN,
    adminPassword: PASSWORD,
    staticMcpToken: STATIC_MCP_TOKEN,
    signingKey: new Uint8Array(randomBytes(32)),
    broker: { logger: false },
    ...overrides,
  });
  await app.broker.start();
  return { ...app, base, stop: () => app.broker.stop() };
}

export const sampleTools = [
  {
    name: "get_daily_summaries",
    title: "Daily summaries",
    description: "Per-day totals",
    inputSchema: { type: "object", properties: { from: { type: "string" }, to: { type: "string" } } },
    annotations: { readOnlyHint: true, openWorldHint: false },
  },
  { name: "get_sleep_sessions", description: "Sleep", inputSchema: { type: "object", properties: {} } },
];

type CallMsg = { type: "call"; id: string; tool: string; arguments: Record<string, unknown>; timeoutMs: number };

/** A scripted fake phone speaking docs/relay-protocol.md. */
export async function connectPhone(
  base: string,
  opts: { token?: string; tools?: unknown[]; onCall?: (c: CallMsg, ws: WebSocket) => void; hello?: Record<string, unknown> | null } = {},
): Promise<{ ws: WebSocket; calls: CallMsg[]; welcomed: Promise<void>; closed: Promise<{ code: number; reason: string }> }> {
  const ws = new WebSocket(`${base.replace("http", "ws")}/device/ws`, { headers: { authorization: `Bearer ${opts.token ?? DEVICE_TOKEN}` } });
  const calls: CallMsg[] = [];
  const closed = new Promise<{ code: number; reason: string }>((r) => ws.on("close", (code, reason) => r({ code, reason: reason.toString() })));
  let welcomedResolve!: () => void;
  const welcomed = new Promise<void>((r) => (welcomedResolve = r));
  ws.on("message", (raw) => {
    const msg = JSON.parse(raw.toString());
    if (msg.type === "welcome") welcomedResolve();
    if (msg.type === "call") {
      calls.push(msg);
      (opts.onCall ?? ((c, s) => s.send(JSON.stringify({ type: "result", id: c.id, content: [{ type: "text", text: JSON.stringify({ echo: c.tool, args: c.arguments }) }] }))))(msg, ws);
    }
  });
  await new Promise<void>((resolve, reject) => {
    ws.once("open", () => resolve());
    ws.once("unexpected-response", (_req, res) => reject(new Error(`upgrade rejected: ${res.statusCode}`)));
    ws.once("error", reject);
  });
  if (opts.hello !== null) {
    ws.send(
      JSON.stringify(
        opts.hello ?? {
          type: "hello",
          protocol: 1,
          device: { id: "phone-1", model: "SM-S928B", appVersion: "0.2.0" },
          timezone: "Asia/Kolkata",
          tools: opts.tools ?? sampleTools,
        },
      ),
    );
  }
  return { ws, calls, welcomed, closed };
}

export async function mcpClient(base: string, token = STATIC_MCP_TOKEN) {
  const client = new Client({ name: "test", version: "0.0.0" });
  await client.connect(new StreamableHTTPClientTransport(new URL(`${base}/mcp`), { requestInit: { headers: { authorization: `Bearer ${token}` } } }));
  return client;
}

export const textOf = (res: object) => ((res as { content: unknown }).content as { type: string; text: string }[])[0].text;
