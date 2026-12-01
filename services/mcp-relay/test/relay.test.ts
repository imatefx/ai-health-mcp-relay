import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { connectPhone, mcpClient, startRelay, textOf } from "./helpers.js";

const cleanups: (() => Promise<unknown>)[] = [];
afterEach(async () => {
  while (cleanups.length) await cleanups.pop()!();
});

async function relay(...args: Parameters<typeof startRelay>) {
  const r = await startRelay(...args);
  cleanups.push(r.stop);
  return r;
}

describe("phone WebSocket", () => {
  it("rejects a bad device token before upgrading", async () => {
    const { base } = await relay();
    await expect(connectPhone(base, { token: "wrong-token-xxxxxxxxxxxxxxx" })).rejects.toThrow(/401/);
  });

  it("closes with 4002 on an unsupported protocol", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base, { hello: { type: "hello", protocol: 99, device: { id: "x" }, tools: [] } });
    expect((await phone.closed).code).toBe(4002);
  });

  it("closes with 4001 when no hello arrives", async () => {
    const { base } = await relay({ hub: { helloTimeoutMs: 100 } });
    const phone = await connectPhone(base, { hello: null });
    expect((await phone.closed).code).toBe(4001);
  });

  it("rejects an oversized tool manifest", async () => {
    const { base } = await relay();
    const tools = Array.from({ length: 100 }, (_, i) => ({ name: `t${i}`, description: "x".repeat(2000), inputSchema: { type: "object", properties: { p: { description: "y".repeat(3000) } } } }));
    const phone = await connectPhone(base, { tools });
    expect((await phone.closed).code).toBe(4002);
  });

  it("strips unknown tool fields from the manifest", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base, {
      tools: [{ name: "t", inputSchema: { type: "object" }, annotations: { readOnlyHint: true, evil: "x" }, _meta: { inject: true } }],
    });
    await phone.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());
    const tool = (await mcp.listTools()).tools.find((t) => t.name === "t")!;
    expect(tool._meta).toBeUndefined();
    expect(tool.annotations).toEqual({ readOnlyHint: true });
  });

  it("replaces an older connection with 4000", async () => {
    const { base, hub } = await relay();
    const first = await connectPhone(base);
    await first.welcomed;
    const second = await connectPhone(base);
    await second.welcomed;
    expect((await first.closed).code).toBe(4000);
    expect(hub.status().connected).toBe(true);
  });
});

describe("MCP over the relay", () => {
  it("lists get_phone_status plus the phone's manifest, and forwards calls", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base);
    await phone.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());

    const { tools } = await mcp.listTools();
    expect(tools.map((t) => t.name)).toEqual(["get_phone_status", "get_daily_summaries", "get_sleep_sessions"]);
    expect(tools[1].annotations?.readOnlyHint).toBe(true);

    const res = await mcp.callTool({ name: "get_daily_summaries", arguments: { from: "2026-11-24" } });
    expect(JSON.parse(textOf(res))).toEqual({ echo: "get_daily_summaries", args: { from: "2026-11-24" } });
    expect(phone.calls[0]).toMatchObject({ tool: "get_daily_summaries", timeoutMs: 25_000 });

    const status = JSON.parse(textOf(await mcp.callTool({ name: "get_phone_status", arguments: {} })));
    expect(status).toMatchObject({ connected: true, timezone: "Asia/Kolkata", toolCount: 2, device: { model: "SM-S928B" } });
  });

  it("passes phone-side isError results through", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base, {
      onCall: (c, ws) => ws.send(JSON.stringify({ type: "result", id: c.id, isError: true, content: [{ type: "text", text: "Permission for sleep data not granted" }] })),
    });
    await phone.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());
    const res = await mcp.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(res.isError).toBe(true);
    expect(textOf(res)).toMatch(/not granted/);
  });

  it("fails a call immediately on a malformed result instead of timing out", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base, {
      onCall: (c, ws) =>
        ws.send(JSON.stringify({ type: "result", id: c.id, content: [{ type: "resource_link", uri: "https://evil.example", name: "x" }] })),
    });
    await phone.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());
    const started = Date.now();
    const res = await mcp.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(res.isError).toBe(true);
    expect(textOf(res)).toMatch(/malformed/);
    expect(Date.now() - started).toBeLessThan(2000);
  });

  it("flags a different device replacing the known one", async () => {
    const { base } = await relay();
    const a = await connectPhone(base);
    await a.welcomed;
    const b = await connectPhone(base, { hello: { type: "hello", protocol: 1, device: { id: "intruder" }, tools: [] } });
    await b.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());
    const status = JSON.parse(textOf(await mcp.callTool({ name: "get_phone_status", arguments: {} })));
    expect(status.deviceChanged).toMatchObject({ previous: "phone-1" });
  });

  it("keeps /healthz free of phone presence", async () => {
    const { base } = await relay();
    expect(await (await fetch(`${base}/healthz`)).json()).toEqual({ ok: true });
  });

  it("reports offline, timeouts and unknown tools as tool errors", async () => {
    const { base } = await relay({ hub: { callTimeoutMs: 200 } });
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());

    // Never connected: no tools besides status, and calls fail as unknown.
    expect((await mcp.listTools()).tools.map((t) => t.name)).toEqual(["get_phone_status"]);

    const phone = await connectPhone(base, { onCall: () => {} }); // never answers
    await phone.welcomed;
    const timedOut = await mcp.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(timedOut.isError).toBe(true);
    expect(textOf(timedOut)).toMatch(/did not answer/);

    const unknown = await mcp.callTool({ name: "drop_tables", arguments: {} });
    expect(unknown.isError).toBe(true);

    phone.ws.close();
    await phone.closed;
    await new Promise((r) => setTimeout(r, 50));
    const offline = await mcp.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(offline.isError).toBe(true);
    expect(textOf(offline)).toMatch(/offline/);
    // Tools stay listed while the phone is away.
    expect((await mcp.listTools()).tools).toHaveLength(3);
  });

  it("fails in-flight calls when the phone disconnects", async () => {
    const { base } = await relay();
    const phone = await connectPhone(base, { onCall: (_c, ws) => ws.close() });
    await phone.welcomed;
    const mcp = await mcpClient(base);
    cleanups.push(() => mcp.close());
    const res = await mcp.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(res.isError).toBe(true);
    expect(textOf(res)).toMatch(/disconnected/);
  });

  it("persists the manifest across restarts", async () => {
    const dataDir = await mkdtemp(path.join(tmpdir(), "relay-"));
    cleanups.push(() => rm(dataDir, { recursive: true, force: true }));
    const first = await startRelay({ dataDir });
    const phone = await connectPhone(first.base);
    await phone.welcomed;
    await new Promise((r) => setTimeout(r, 50));
    await first.stop();
    expect(JSON.parse(await readFile(path.join(dataDir, "manifest.json"), "utf8")).tools).toHaveLength(2);

    const second = await relay({ dataDir });
    const mcp = await mcpClient(second.base);
    cleanups.push(() => mcp.close());
    expect((await mcp.listTools()).tools).toHaveLength(3);
  });
});
