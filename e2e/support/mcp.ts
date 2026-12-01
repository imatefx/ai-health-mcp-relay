import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import type { OAuthClientProvider } from "@modelcontextprotocol/sdk/client/auth.js";
import type { CallToolResult } from "@modelcontextprotocol/sdk/types.js";

export interface FetchRecord {
  method: string;
  path: string;
  status: number;
}

/** A fetch that records method/path/status of every request the SDK makes (MCP and OAuth alike). */
export function recordingFetch(log: FetchRecord[]): typeof fetch {
  return async (input, init) => {
    const req = new Request(input, init);
    const res = await fetch(req);
    log.push({ method: req.method, path: new URL(req.url).pathname, status: res.status });
    return res;
  };
}

export interface McpConnectOptions {
  token?: string;
  authProvider?: OAuthClientProvider;
  fetch?: typeof fetch;
}

export function mcpTransport(baseUrl: string, opts: McpConnectOptions = {}): StreamableHTTPClientTransport {
  return new StreamableHTTPClientTransport(new URL("/mcp", baseUrl), {
    authProvider: opts.authProvider,
    fetch: opts.fetch,
    requestInit: opts.token ? { headers: { Authorization: `Bearer ${opts.token}` } } : undefined,
  });
}

export async function mcpConnect(baseUrl: string, opts: McpConnectOptions = {}): Promise<Client> {
  const client = new Client({ name: "e2e", version: "0.0.0" });
  await client.connect(mcpTransport(baseUrl, opts));
  return client;
}

export interface ToolText {
  isError: boolean;
  text: string;
}

/** Calls a tool and returns its single text item; fails if the result is not exactly one text item. */
export async function callText(client: Client, name: string, args: Record<string, unknown> = {}): Promise<ToolText> {
  const res = (await client.callTool({ name, arguments: args })) as CallToolResult;
  if (res.content.length !== 1 || res.content[0].type !== "text") {
    throw new Error(`expected exactly one text item from ${name}, got ${JSON.stringify(res.content)}`);
  }
  return { isError: res.isError === true, text: res.content[0].text };
}

export async function callJson<T = Record<string, unknown>>(client: Client, name: string, args: Record<string, unknown> = {}): Promise<T> {
  const r = await callText(client, name, args);
  if (r.isError) throw new Error(`${name} returned isError: ${r.text}`);
  return JSON.parse(r.text) as T;
}
