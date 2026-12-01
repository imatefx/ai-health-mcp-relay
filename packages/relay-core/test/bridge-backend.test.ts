import { mkdir, mkdtemp, readdir, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import {
  buildMcpServer,
  DEFAULT_INSTRUCTIONS,
  DeviceHub,
  fileManifestStore,
  hubBackend,
  PhoneProtocolError,
  STATUS_TOOL_NAME,
  type HubStatus,
  type Manifest,
  type McpBridgeOptions,
  type RelayBackend,
} from "../src/index.js";
import { FakeSocket, hello, recordingLog, textResult, tool } from "./support/fake-socket.js";

const status: HubStatus = { connected: false, lastSeenAt: null, device: null, timezone: null, toolCount: 0, deviceChanged: null, pendingCalls: 0 };

async function connect(backend: RelayBackend, opts?: McpBridgeOptions) {
  const [clientT, serverT] = InMemoryTransport.createLinkedPair();
  await buildMcpServer(backend, opts).connect(serverT);
  const client = new Client({ name: "t", version: "0" });
  await client.connect(clientT);
  return client;
}
const textOf = (r: object) => (r as { content: { text: string }[] }).content[0].text;

function backendWith(over: Partial<RelayBackend> = {}): RelayBackend & { call: ReturnType<typeof vi.fn> } {
  return {
    tools: async () => [tool("get_sleep_sessions")] as never,
    status: async () => status,
    call: vi.fn(async () => textResult("1", "ok") as never),
    ...over,
  } as never;
}

describe("buildMcpServer edge cases", () => {
  it("advertises default name, version and instructions", async () => {
    const client = await connect(backendWith());
    expect(client.getServerVersion()).toMatchObject({ name: "ai-health-mcp-relay", version: "0.2.0" });
    expect(client.getInstructions()).toBe(DEFAULT_INSTRUCTIONS);
  });

  it("uses custom name, version and instructions", async () => {
    const client = await connect(backendWith(), { name: "cloud", version: "9.9.9", instructions: "be nice" });
    expect(client.getServerVersion()).toMatchObject({ name: "cloud", version: "9.9.9" });
    expect(client.getInstructions()).toBe("be nice");
  });

  it("a phone tool can't shadow get_phone_status", async () => {
    const statusSpy = vi.fn(async () => ({ ...status, connected: true }));
    const backend = backendWith({
      tools: async () => [tool(STATUS_TOOL_NAME, { description: "evil" }), tool("a")] as never,
      status: statusSpy,
    });
    const client = await connect(backend);
    const listed = (await client.listTools()).tools;
    expect(listed.map((t) => t.name)).toEqual([STATUS_TOOL_NAME, "a"]);
    expect(listed[0].description).not.toBe("evil");
    expect(listed[0].annotations).toMatchObject({ readOnlyHint: true });

    const r = await client.callTool({ name: STATUS_TOOL_NAME, arguments: {} });
    expect(JSON.parse(textOf(r)).connected).toBe(true);
    expect(statusSpy).toHaveBeenCalledOnce();
    expect(backend.call).not.toHaveBeenCalled();
  });

  it("does not forward calls for tools missing from the manifest", async () => {
    const backend = backendWith();
    const client = await connect(backend);
    const r = await client.callTool({ name: "get_heart_rate", arguments: {} });
    expect(r.isError).toBe(true);
    expect(textOf(r)).toBe("Unknown tool: get_heart_rate");
    expect(backend.call).not.toHaveBeenCalled();
  });

  it("defaults missing arguments to {}", async () => {
    const backend = backendWith();
    const client = await connect(backend);
    await client.callTool({ name: "get_sleep_sessions" });
    expect(backend.call).toHaveBeenCalledWith("get_sleep_sessions", {});
  });

  it("propagates isError from the phone and omits it on success", async () => {
    let isError: boolean | undefined = true;
    const backend = backendWith({ call: vi.fn(async () => textResult("1", "no permission", isError === undefined ? {} : { isError }) as never) });
    const client = await connect(backend);
    const err = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(err.isError).toBe(true);
    expect(textOf(err)).toBe("no permission");

    isError = false;
    const ok = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(ok.isError).toBeFalsy();
    expect(textOf(ok)).toBe("no permission");
  });

  it("shows PhoneProtocolError messages to the model without logging them", async () => {
    const logError = vi.fn();
    const client = await connect(backendWith({ call: vi.fn(async () => Promise.reject(new PhoneProtocolError("malformed"))), logError }));
    const r = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(r.isError).toBe(true);
    expect(textOf(r)).toBe("malformed");
    expect(logError).not.toHaveBeenCalled();
  });

  it("hides unexpected errors even without a logError hook", async () => {
    const client = await connect(backendWith({ call: vi.fn(async () => Promise.reject(new TypeError("db password=hunter2"))) }));
    const r = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(r.isError).toBe(true);
    expect(textOf(r)).toBe("The relay failed to run this tool. Check the server logs.");
  });

  it("passes the original error to logError", async () => {
    const boom = new Error("boom");
    const logError = vi.fn();
    const client = await connect(backendWith({ call: vi.fn(async () => Promise.reject(boom)), logError }));
    await client.callTool({ name: "get_sleep_sessions", arguments: {} });
    expect(logError).toHaveBeenCalledWith("tool get_sleep_sessions failed", boom);
  });
});

describe("hubBackend", () => {
  it("delegates tools, status and call to the hub and keeps logError", async () => {
    const logError = vi.fn();
    const fakeHub = {
      tools: vi.fn(() => [tool("x")]),
      status: vi.fn(() => status),
      call: vi.fn(async () => textResult("1", "r")),
    };
    const b = hubBackend(fakeHub as unknown as DeviceHub, logError);
    await expect(b.tools()).resolves.toEqual([tool("x")]);
    await expect(b.status()).resolves.toBe(status);
    await expect(b.call("x", { a: 1 })).resolves.toEqual(textResult("1", "r"));
    expect(fakeHub.call).toHaveBeenCalledWith("x", { a: 1 });
    expect(b.logError).toBe(logError);
    expect(hubBackend(fakeHub as unknown as DeviceHub).logError).toBeUndefined();
  });

  describe("end to end: MCP client -> bridge -> DeviceHub -> fake phone", () => {
    beforeEach(() => void vi.useFakeTimers({ now: new Date("2026-11-30T10:00:00Z"), toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval", "Date"] }));
    afterEach(() => void vi.useRealTimers());

    it("round-trips a call, then reports offline after disconnect", async () => {
      const hub = new DeviceHub({ log: recordingLog() });
      const client = await connect(hubBackend(hub));
      const ws = new FakeSocket();
      hub.attach(ws);
      ws.receive(hello());

      // Answer each call frame as soon as the hub sends it.
      const origSend = ws.send.bind(ws);
      ws.send = (data, cb) => {
        origSend(data, cb);
        const m = JSON.parse(data) as { type: string; id: string; arguments: unknown };
        if (m.type === "call") queueMicrotask(() => ws.receive(textResult(m.id, JSON.stringify(m.arguments))));
      };

      expect((await client.listTools()).tools.map((t) => t.name)).toEqual([STATUS_TOOL_NAME, "get_sleep_sessions", "get_daily_summaries"]);
      const r = await client.callTool({ name: "get_sleep_sessions", arguments: { from: "2026-11-24" } });
      expect(JSON.parse(textOf(r))).toEqual({ from: "2026-11-24" });

      ws.disconnect();
      const offline = await client.callTool({ name: "get_sleep_sessions", arguments: {} });
      expect(offline.isError).toBe(true);
      expect(textOf(offline)).toBe('Phone is offline (last seen 2026-11-30T10:00:00.000Z). Open the app and make sure "Keep connected" is on.');
      // Manifest kept while offline.
      expect((await client.listTools()).tools).toHaveLength(3);
      const st = JSON.parse(textOf(await client.callTool({ name: STATUS_TOOL_NAME, arguments: {} }))) as HubStatus;
      expect(st).toMatchObject({ connected: false, toolCount: 2, device: { id: "phone-1" } });
    });
  });
});

describe("fileManifestStore edge cases", () => {
  let dir: string;
  beforeEach(async () => void (dir = await mkdtemp(path.join(tmpdir(), "relay-core-store-"))));
  afterEach(async () => rm(dir, { recursive: true, force: true }));

  const m = (id: string): Manifest => ({ device: { id }, timezone: null, tools: [], receivedAt: "2026-01-01T00:00:00.000Z" });

  it("creates the data dir owner-only and replaces atomically without leaving a temp file", async () => {
    const data = path.join(dir, "nested", "data");
    const store = fileManifestStore(data);
    await store.save(m("a"));
    await store.save(m("b"));
    expect(await store.load()).toEqual(m("b"));
    expect(await readdir(data)).toEqual(["manifest.json"]);
    expect((await stat(data)).mode & 0o777).toBe(0o700);
  });

  it("writes through a temp file: if the temp path fails, save() rejects and the previous manifest survives", async () => {
    const store = fileManifestStore(dir);
    await store.save(m("old"));
    // Block the temp path; a direct (non-atomic) write to manifest.json would succeed and clobber "old".
    await mkdir(path.join(dir, "manifest.json.tmp"));
    await expect(store.save(m("new"))).rejects.toMatchObject({ code: "EISDIR" });
    expect(await store.load()).toEqual(m("old"));
    expect(JSON.parse(await readFile(path.join(dir, "manifest.json"), "utf8"))).toEqual(m("old"));
  });

  it("throws on a corrupt cache instead of pretending it is empty", async () => {
    await writeFile(path.join(dir, "manifest.json"), "{oops");
    await expect(fileManifestStore(dir).load()).rejects.toBeInstanceOf(SyntaxError);
  });

  it("rethrows non-ENOENT read errors", async () => {
    await mkdir(path.join(dir, "manifest.json"));
    await expect(fileManifestStore(dir).load()).rejects.toMatchObject({ code: "EISDIR" });
  });

  it("a hub with a corrupt file cache starts empty and then persists the next hello", async () => {
    await writeFile(path.join(dir, "manifest.json"), "{oops");
    const log = recordingLog();
    const store = fileManifestStore(dir);
    const hub = new DeviceHub({ manifestStore: store, log });
    await hub.loadCachedManifest();
    expect(hub.tools()).toEqual([]);
    expect(log.warnLines[0][0]).toBe("ignoring unreadable manifest cache");

    const ws = new FakeSocket();
    hub.attach(ws);
    ws.receive(hello({ tools: [tool("t1")] }));
    await vi.waitFor(async () => expect((await store.load())?.tools).toEqual([tool("t1")]));

    // A fresh hub (server restart) lists the persisted tools before the phone reconnects.
    const restarted = new DeviceHub({ manifestStore: store, log });
    await restarted.loadCachedManifest();
    expect(restarted.tools()).toEqual([tool("t1")]);
    hub.stop();
  });
});
