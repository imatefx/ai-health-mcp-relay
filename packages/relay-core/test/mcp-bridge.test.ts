import { mkdtemp, rm, stat } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { buildMcpServer, fileManifestStore, PhoneUnavailableError, type HubStatus, type Manifest, type RelayBackend } from "../src/index.js";

const tools = [{ name: "get_sleep_sessions", inputSchema: { type: "object" as const }, annotations: { readOnlyHint: true } }];
const status: HubStatus = { connected: true, lastSeenAt: null, device: { id: "p1" }, timezone: "UTC", toolCount: 1, deviceChanged: null, pendingCalls: 0 };

async function connect(backend: RelayBackend) {
  const [clientT, serverT] = InMemoryTransport.createLinkedPair();
  await buildMcpServer(backend).connect(serverT);
  const client = new Client({ name: "t", version: "0" });
  await client.connect(clientT);
  return client;
}
const textOf = (r: object) => ((r as { content: { text: string }[] }).content)[0].text;

describe("buildMcpServer", () => {
  it("lists the status tool plus the backend's tools and forwards calls", async () => {
    const calls: unknown[] = [];
    const client = await connect({
      tools: async () => tools,
      status: async () => status,
      call: async (tool, args) => {
        calls.push({ tool, args });
        return { type: "result", id: "1", content: [{ type: "text", text: '{"nights":[]}' }] };
      },
    });
    expect((await client.listTools()).tools.map((t) => t.name)).toEqual(["get_phone_status", "get_sleep_sessions"]);
    expect(textOf(await client.callTool({ name: "get_sleep_sessions", arguments: { from: "2026-11-01" } }))).toBe('{"nights":[]}');
    expect(calls).toEqual([{ tool: "get_sleep_sessions", args: { from: "2026-11-01" } }]);
    expect(JSON.parse(textOf(await client.callTool({ name: "get_phone_status", arguments: {} })))).toMatchObject({ connected: true });
  });

  it("shows availability errors to the model but hides unexpected ones", async () => {
    const logged: string[] = [];
    let fail: Error = new PhoneUnavailableError("Phone is offline (last seen never).");
    const client = await connect({
      tools: async () => tools,
      status: async () => status,
      call: async () => {
        throw fail;
      },
      logError: (m) => logged.push(m),
    });
    const offline = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(offline.isError).toBe(true);
    expect(textOf(offline)).toBe("Phone is offline (last seen never).");

    fail = new Error("connection string postgres://secret@db");
    const hidden = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(hidden.isError).toBe(true);
    expect(textOf(hidden)).not.toContain("secret");
    expect(logged).toEqual(["tool get_sleep_sessions failed"]);

    const unknown = await client.callTool({ name: "nope", arguments: {} });
    expect(unknown.isError).toBe(true);
  });
});

describe("fileManifestStore", () => {
  it("round-trips the manifest with owner-only permissions", async () => {
    const dir = await mkdtemp(path.join(tmpdir(), "relay-core-"));
    try {
      const store = fileManifestStore(path.join(dir, "data"));
      expect(await store.load()).toBeNull();
      const m: Manifest = { device: { id: "p1" }, timezone: "UTC", tools, receivedAt: new Date(0).toISOString() };
      await store.save(m);
      expect(await store.load()).toEqual(m);
      expect((await stat(path.join(dir, "data", "manifest.json"))).mode & 0o777).toBe(0o600);
    } finally {
      await rm(dir, { recursive: true, force: true });
    }
  });
});
