import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CloseCode,
  DeviceHub,
  MAX_MANIFEST_BYTES,
  PhoneProtocolError,
  PhoneUnavailableError,
  type HubOptions,
  type Manifest,
  type ManifestStore,
} from "../src/index.js";
import { FakeSocket, hello, recordingLog, textResult, tool } from "./support/fake-socket.js";

const T0 = new Date("2026-11-30T10:00:00.000Z");

function memoryStore(initial: Manifest | null = null) {
  const saved: Manifest[] = [];
  const store: ManifestStore & { saved: Manifest[] } = {
    saved,
    load: vi.fn(async () => initial),
    save: vi.fn(async (m: Manifest) => void saved.push(structuredClone(m))),
  };
  return store;
}

function makeHub(opts: HubOptions = {}) {
  const log = recordingLog();
  const hub = new DeviceHub({ log, ...opts });
  return { hub, log };
}

/** Attach a socket and complete the hello handshake. */
function connectPhone(hub: DeviceHub, over: Record<string, unknown> = {}) {
  const ws = new FakeSocket();
  hub.attach(ws);
  ws.receive(hello(over));
  return ws;
}

/** Settle a promise without letting an unhandled rejection escape; returns the outcome. */
function track<T>(p: Promise<T>) {
  const out: { value?: T; error?: unknown; done: boolean } = { done: false };
  p.then(
    (v) => Object.assign(out, { value: v, done: true }),
    (e) => Object.assign(out, { error: e, done: true }),
  );
  return out;
}

beforeEach(() => {
  vi.useFakeTimers({ now: T0 });
});
afterEach(() => {
  vi.useRealTimers();
});

describe("DeviceHub hello handshake", () => {
  it("accepts a valid hello, replies welcome and exposes the manifest", () => {
    const { hub, log } = makeHub();
    expect(hub.status().connected).toBe(false);
    const ws = connectPhone(hub);

    expect(ws.messages()).toEqual([{ type: "welcome", protocol: 1 }]);
    expect(ws.closed).toBeNull();
    expect(hub.tools().map((t) => t.name)).toEqual(["get_sleep_sessions", "get_daily_summaries"]);
    expect(hub.status()).toEqual({
      connected: true,
      lastSeenAt: T0.toISOString(),
      device: { id: "phone-1", model: "SM-S928B", appVersion: "0.2.0" },
      timezone: "Asia/Kolkata",
      toolCount: 2,
      deviceChanged: null,
      pendingCalls: 0,
    });
    expect(log.infoLines.at(-1)?.[0]).toBe("phone connected: SM-S928B with 2 tools");
  });

  it("falls back to the device id in the log and null timezone when optional fields are absent", () => {
    const { hub, log } = makeHub();
    connectPhone(hub, { device: { id: "bare" }, timezone: undefined, tools: [] });
    expect(hub.status()).toMatchObject({ connected: true, timezone: null, toolCount: 0, device: { id: "bare" } });
    expect(log.infoLines.at(-1)?.[0]).toBe("phone connected: bare with 0 tools");
  });

  it("strips unknown keys from tool definitions so a phone can't smuggle fields to clients", () => {
    const { hub } = makeHub();
    connectPhone(hub, { tools: [tool("t1", { secret: "x", annotations: { readOnlyHint: true, evil: 1 } })] });
    expect(hub.tools()).toEqual([{ name: "t1", inputSchema: { type: "object" }, annotations: { readOnlyHint: true } }]);
  });

  it("closes with 4002 for an unsupported protocol version and stays offline", () => {
    const { hub } = makeHub();
    const ws = new FakeSocket();
    hub.attach(ws);
    ws.receive(hello({ protocol: 2 }));
    expect(ws.closed).toEqual({ code: CloseCode.BadHello, reason: "unsupported protocol 2" });
    expect(ws.sent).toEqual([]);
    expect(hub.status().connected).toBe(false);
    expect(hub.tools()).toEqual([]);
  });

  it.each([
    ["missing device", { device: undefined }],
    ["empty device id", { device: { id: "" } }],
    ["non-integer protocol", { protocol: 1.5 }],
    ["bad tool name", { tools: [tool("has space")] }],
    ["tool without object inputSchema", { tools: [{ name: "t", inputSchema: { type: "array" } }] }],
    ["tools not an array", { tools: {} }],
  ])("closes with 4002 'invalid hello' for %s", (_label, over) => {
    const { hub } = makeHub();
    const ws = new FakeSocket();
    hub.attach(ws);
    ws.receive(hello(over));
    expect(ws.closed).toEqual({ code: CloseCode.BadHello, reason: "invalid hello" });
    expect(hub.status().connected).toBe(false);
  });

  it("closes with 4002 when the serialized manifest exceeds MAX_MANIFEST_BYTES", () => {
    const { hub } = makeHub();
    const ws = new FakeSocket();
    hub.attach(ws);
    // inputSchema is a loose object, so size is only bounded by the manifest cap.
    const big = tool("big", { inputSchema: { type: "object", description: "x".repeat(MAX_MANIFEST_BYTES) } });
    ws.receive(hello({ tools: [big] }));
    expect(ws.closed).toEqual({ code: CloseCode.BadHello, reason: "tool manifest too large" });
    expect(hub.tools()).toEqual([]);
  });

  it("accepts a manifest just under the size cap", () => {
    const { hub } = makeHub();
    const ws = new FakeSocket();
    hub.attach(ws);
    const base = Buffer.byteLength(JSON.stringify([tool("big", { inputSchema: { type: "object", d: "" } })]));
    const fits = tool("big", { inputSchema: { type: "object", d: "x".repeat(MAX_MANIFEST_BYTES - base) } });
    expect(Buffer.byteLength(JSON.stringify([fits]))).toBe(MAX_MANIFEST_BYTES);
    ws.receive(hello({ tools: [fits] }));
    expect(ws.closed).toBeNull();
    expect(hub.status().connected).toBe(true);
  });

  it("closes with 4001 if no hello arrives within helloTimeoutMs", () => {
    const { hub } = makeHub({ helloTimeoutMs: 5_000 });
    const ws = new FakeSocket();
    hub.attach(ws);
    vi.advanceTimersByTime(4_999);
    expect(ws.closed).toBeNull();
    vi.advanceTimersByTime(1);
    expect(ws.closed).toEqual({ code: CloseCode.HelloTimeout, reason: "hello not received" });
  });

  it("does not close a connection whose hello arrived in time", () => {
    const { hub } = makeHub({ helloTimeoutMs: 5_000 });
    const ws = new FakeSocket();
    hub.attach(ws);
    vi.advanceTimersByTime(4_000);
    ws.receive(hello());
    vi.advanceTimersByTime(60_000);
    expect(ws.closed).toBeNull();
    expect(hub.status().connected).toBe(true);
  });

  it("ignores binary frames, non-JSON text and unknown message types", () => {
    const { hub } = makeHub({ helloTimeoutMs: 1_000 });
    const ws = new FakeSocket();
    hub.attach(ws);
    ws.receive(hello(), true); // binary: ignored, so no hello yet
    ws.receive("{not json");
    ws.receive("null");
    ws.receive({ type: "telemetry", x: 1 });
    expect(ws.closed).toBeNull();
    expect(hub.status().connected).toBe(false);
    vi.advanceTimersByTime(1_000);
    expect(ws.closed?.code).toBe(CloseCode.HelloTimeout);
  });

  it("ignores results that arrive before hello", () => {
    const { hub } = makeHub();
    const ws = new FakeSocket();
    hub.attach(ws);
    ws.receive(textResult("x", "early"));
    expect(ws.closed).toBeNull();
    expect(ws.sent).toEqual([]);
  });

  it("a repeated hello on the same connection replaces the manifest without dropping it", () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    ws.receive(hello({ tools: [tool("only_one")] }));
    expect(ws.closed).toBeNull();
    expect(hub.tools().map((t) => t.name)).toEqual(["only_one"]);
    expect(ws.messages().filter((m) => m.type === "welcome")).toHaveLength(2);
    expect(hub.status().deviceChanged).toBeNull();
  });
});

describe("DeviceHub calls", () => {
  it("sends a call frame and resolves with the matching result", async () => {
    const { hub } = makeHub({ callTimeoutMs: 10_000 });
    const ws = connectPhone(hub);
    const p = hub.call("get_sleep_sessions", { from: "2026-11-24" });
    const [call] = ws.calls();
    expect(call).toEqual({ type: "call", id: expect.any(String), tool: "get_sleep_sessions", arguments: { from: "2026-11-24" }, timeoutMs: 10_000 });
    expect(hub.status().pendingCalls).toBe(1);
    ws.receive(textResult(call.id, '{"nights":[]}'));
    await expect(p).resolves.toEqual(textResult(call.id, '{"nights":[]}'));
    expect(hub.status().pendingCalls).toBe(0);
  });

  it("uses a per-call timeout override in the frame", () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    void hub.call("t", {}, 3_000).catch(() => {});
    expect(ws.calls()[0].timeoutMs).toBe(3_000);
  });

  it("matches out-of-order results by id", async () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const a = hub.call("a", {});
    const b = hub.call("b", {});
    const c = hub.call("c", {});
    const [ca, cb, cc] = ws.calls();
    expect(new Set([ca.id, cb.id, cc.id]).size).toBe(3);
    ws.receive(textResult(cc.id, "C"));
    ws.receive(textResult(ca.id, "A"));
    ws.receive(textResult(cb.id, "B"));
    expect((await a).content[0].text).toBe("A");
    expect((await b).content[0].text).toBe("B");
    expect((await c).content[0].text).toBe("C");
  });

  it("passes isError through from tool-level failures", async () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const p = hub.call("a", {});
    ws.receive(textResult(ws.calls()[0].id, "Permission not granted", { isError: true }));
    await expect(p).resolves.toMatchObject({ isError: true, content: [{ text: "Permission not granted" }] });
  });

  it("ignores unknown and duplicate result ids", async () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const out = track(hub.call("a", {}));
    const id = ws.calls()[0].id;
    ws.receive(textResult("not-a-real-id", "nope"));
    ws.receive({ type: "result", id: 42, content: [{ type: "text", text: "numeric id" }] });
    await vi.advanceTimersByTimeAsync(0);
    expect(out.done).toBe(false);
    ws.receive(textResult(id, "first"));
    ws.receive(textResult(id, "second")); // duplicate: ignored
    await vi.advanceTimersByTimeAsync(0);
    expect(out.value?.content[0].text).toBe("first");
    expect(ws.closed).toBeNull();
  });

  it("times out a call with PhoneUnavailableError and ignores the late result", async () => {
    const { hub } = makeHub({ callTimeoutMs: 25_000 });
    const ws = connectPhone(hub);
    const out = track(hub.call("slow", {}));
    const id = ws.calls()[0].id;
    await vi.advanceTimersByTimeAsync(24_999);
    expect(out.done).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(out.error).toBeInstanceOf(PhoneUnavailableError);
    expect((out.error as Error).message).toBe("Phone did not answer within 25s.");
    expect(hub.status().pendingCalls).toBe(0);

    ws.receive(textResult(id, "too late"));
    expect(ws.closed).toBeNull();
    expect(hub.status().connected).toBe(true);
  });

  it("rounds the timeout in the error message to whole seconds", async () => {
    const { hub } = makeHub();
    connectPhone(hub);
    const out = track(hub.call("slow", {}, 1_400));
    await vi.advanceTimersByTimeAsync(1_400);
    expect((out.error as Error).message).toBe("Phone did not answer within 1s.");
  });

  it("rejects with a busy error beyond maxConcurrentCalls without sending a frame", async () => {
    const { hub } = makeHub({ maxConcurrentCalls: 2 });
    const ws = connectPhone(hub);
    const a = hub.call("a", {});
    void hub.call("b", {}).catch(() => {});
    const busy = hub.call("c", {});
    await expect(busy).rejects.toBeInstanceOf(PhoneUnavailableError);
    await expect(busy).rejects.toThrow("Phone is busy with other requests; try again shortly.");
    expect(ws.calls().map((c) => c.tool)).toEqual(["a", "b"]);

    // A slot frees up once a result arrives.
    ws.receive(textResult(ws.calls()[0].id, "A"));
    await a;
    const d = track(hub.call("d", {}));
    await vi.advanceTimersByTimeAsync(0);
    expect(d.error).toBeUndefined();
    expect(ws.calls().map((c) => c.tool)).toEqual(["a", "b", "d"]);
  });

  it.each([
    ["two content items", { content: [{ type: "text", text: "a" }, { type: "text", text: "b" }] }],
    ["an image item", { content: [{ type: "image", data: "AAAA", mimeType: "image/png" }] }],
    ["empty content", { content: [] }],
    ["non-boolean isError", { content: [{ type: "text", text: "a" }], isError: "yes" }],
  ])("fails the call immediately with PhoneProtocolError for %s", async (_label, body) => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const out = track(hub.call("a", {}));
    ws.receive({ type: "result", id: ws.calls()[0].id, ...body });
    await vi.advanceTimersByTimeAsync(0); // no timer needs to fire
    expect(out.error).toBeInstanceOf(PhoneProtocolError);
    expect((out.error as Error).message).toMatch(/malformed result/);
    expect(hub.status().pendingCalls).toBe(0);
  });

  it("fails all in-flight calls when the phone disconnects", async () => {
    const { hub, log } = makeHub();
    const ws = connectPhone(hub);
    const a = track(hub.call("a", {}));
    const b = track(hub.call("b", {}));
    vi.setSystemTime(new Date(T0.getTime() + 5_000));
    ws.disconnect();
    await vi.advanceTimersByTimeAsync(0);
    for (const o of [a, b]) {
      expect(o.error).toBeInstanceOf(PhoneUnavailableError);
      expect((o.error as Error).message).toBe("phone disconnected");
    }
    expect(hub.status()).toMatchObject({ connected: false, pendingCalls: 0, lastSeenAt: new Date(T0.getTime() + 5_000).toISOString() });
    expect(log.infoLines.at(-1)?.[0]).toBe("phone disconnected");
    // The manifest outlives the connection so tools stay listed.
    expect(hub.tools()).toHaveLength(2);
  });

  it("rejects with PhoneUnavailableError when the frame can't be sent", async () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    ws.sendError = new Error("socket hang up");
    await expect(hub.call("a", {})).rejects.toThrow(new PhoneUnavailableError("Could not reach phone: socket hang up"));
    expect(hub.status().pendingCalls).toBe(0);
    // The send failure's timer was cleared: nothing fires later.
    expect(vi.getTimerCount()).toBe(0);
  });

  it("says 'never connected' when offline before any phone connected", async () => {
    const { hub } = makeHub();
    const err = await hub.call("a", {}).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PhoneUnavailableError);
    expect((err as Error).message).toBe('Phone is offline (never connected since server start). Open the app and make sure "Keep connected" is on.');
  });

  it("includes the last-seen time in the offline message after a disconnect", async () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const gone = new Date(T0.getTime() + 90_000);
    vi.setSystemTime(gone);
    ws.disconnect();
    vi.setSystemTime(new Date(gone.getTime() + 3_600_000));
    await expect(hub.call("a", {})).rejects.toThrow(`Phone is offline (last seen ${gone.toISOString()}).`);
    expect(hub.status().lastSeenAt).toBe(gone.toISOString());
  });
});

describe("DeviceHub replacement", () => {
  it("closes the old connection with 4000 and fails its in-flight calls", async () => {
    const { hub } = makeHub();
    const old = connectPhone(hub);
    const inflight = track(hub.call("a", {}));

    const fresh = connectPhone(hub);
    await vi.advanceTimersByTimeAsync(0);
    expect(old.closed).toEqual({ code: CloseCode.Replaced, reason: "replaced by a newer connection" });
    expect(inflight.error).toBeInstanceOf(PhoneUnavailableError);
    expect((inflight.error as Error).message).toBe("replaced by a newer connection");
    expect(fresh.closed).toBeNull();
    expect(hub.status().connected).toBe(true);

    // New calls go to the new socket; the old socket's late "close" didn't clear the new connection.
    void hub.call("b", {}).catch(() => {});
    expect(fresh.calls().map((c) => c.tool)).toEqual(["b"]);
    expect(old.calls().map((c) => c.tool)).toEqual(["a"]);
  });

  it("a second socket that never says hello does not replace the live one", () => {
    const { hub } = makeHub({ helloTimeoutMs: 1_000 });
    const live = connectPhone(hub);
    const lurker = new FakeSocket();
    hub.attach(lurker);
    vi.advanceTimersByTime(1_000);
    expect(lurker.closed?.code).toBe(CloseCode.HelloTimeout);
    expect(live.closed).toBeNull();
    expect(hub.status().connected).toBe(true);
  });

  it("results from the replaced socket do not resolve calls on the new one", async () => {
    const { hub } = makeHub();
    const old = connectPhone(hub);
    const fresh = connectPhone(hub);
    const out = track(hub.call("a", {}));
    const id = fresh.calls()[0].id;
    old.receive(textResult(id, "from old socket"));
    await vi.advanceTimersByTimeAsync(0);
    expect(out.done).toBe(false);
    fresh.receive(textResult(id, "from new socket"));
    await vi.advanceTimersByTimeAsync(0);
    expect(out.value?.content[0].text).toBe("from new socket");
  });
});

describe("DeviceHub heartbeat", () => {
  it("pings every pingIntervalMs and drops a connection that stops answering", async () => {
    const { hub, log } = makeHub({ pingIntervalMs: 10_000, deadAfterMs: 25_000 });
    hub.start();
    const ws = connectPhone(hub);
    const inflight = track(hub.call("a", {}, 120_000));

    vi.advanceTimersByTime(10_000);
    expect(ws.pings).toBe(1);
    ws.pong();
    vi.advanceTimersByTime(10_000); // 20s, last pong at 10s
    expect(ws.pings).toBe(2);
    vi.advanceTimersByTime(10_000); // 30s: 20s since pong, still alive
    expect(ws.pings).toBe(3);
    expect(ws.terminated).toBe(false);
    vi.advanceTimersByTime(10_000); // 40s: 30s since pong > 25s
    expect(ws.terminated).toBe(true);
    expect(ws.pings).toBe(3); // no ping to a socket being dropped
    expect(log.warnLines.at(-1)?.[0]).toBe("phone stopped answering pings; dropping connection");
    expect(hub.status().connected).toBe(false);
    await vi.advanceTimersByTimeAsync(0);
    expect(inflight.error).toBeInstanceOf(PhoneUnavailableError);
    hub.stop();
  });

  it("after a heartbeat drop, lastSeenAt is the last pong, not the drop time", async () => {
    const { hub } = makeHub({ pingIntervalMs: 10_000, deadAfterMs: 25_000 });
    hub.start();
    const ws = connectPhone(hub);
    vi.advanceTimersByTime(10_000);
    const lastPong = new Date(T0.getTime() + 10_000);
    ws.pong();
    vi.advanceTimersByTime(30_000); // drop happens at 40s
    expect(ws.terminated).toBe(true);
    expect(Date.now()).toBe(T0.getTime() + 40_000);
    expect(hub.status()).toMatchObject({ connected: false, lastSeenAt: lastPong.toISOString() });
    vi.setSystemTime(new Date(T0.getTime() + 3_600_000));
    await expect(hub.call("a", {})).rejects.toThrow(`Phone is offline (last seen ${lastPong.toISOString()}).`);
    expect(hub.status().lastSeenAt).toBe(lastPong.toISOString());
    hub.stop();
  });

  it("after a heartbeat drop, lastSeenAt is the last message when it came after the last pong", async () => {
    const { hub } = makeHub({ pingIntervalMs: 10_000, deadAfterMs: 25_000 });
    hub.start();
    const ws = connectPhone(hub);
    const out = track(hub.call("a", {}, 120_000));
    vi.advanceTimersByTime(10_000);
    ws.pong(); // 10s
    vi.advanceTimersByTime(8_000);
    const lastMessage = new Date(T0.getTime() + 18_000);
    ws.receive(textResult(ws.calls()[0].id, "ok"));
    await vi.advanceTimersByTimeAsync(0);
    expect(out.value?.content[0].text).toBe("ok");
    // The heartbeat only trusts pongs: 10s + 25s < 40s, so the phone is dropped at 40s.
    vi.advanceTimersByTime(22_000);
    expect(ws.terminated).toBe(true);
    expect(hub.status().lastSeenAt).toBe(lastMessage.toISOString());
    await expect(hub.call("b", {})).rejects.toThrow(`Phone is offline (last seen ${lastMessage.toISOString()}).`);
    hub.stop();
  });

  it("after a heartbeat drop with no pong ever, lastSeenAt is the hello time", () => {
    const { hub } = makeHub({ pingIntervalMs: 10_000, deadAfterMs: 25_000 });
    hub.start();
    const ws = new FakeSocket();
    hub.attach(ws);
    vi.setSystemTime(new Date(T0.getTime() + 2_000));
    ws.receive(hello());
    vi.advanceTimersByTime(30_000); // drop at 30s (30s since attach > 25s)
    expect(ws.terminated).toBe(true);
    expect(hub.status().lastSeenAt).toBe(new Date(T0.getTime() + 2_000).toISOString());
    hub.stop();
  });

  it("keeps a connection alive while pongs keep arriving", () => {
    const { hub } = makeHub({ pingIntervalMs: 10_000, deadAfterMs: 25_000 });
    hub.start();
    const ws = connectPhone(hub);
    for (let i = 0; i < 20; i++) {
      vi.advanceTimersByTime(10_000);
      ws.pong();
    }
    expect(ws.pings).toBe(20);
    expect(ws.terminated).toBe(false);
    hub.stop();
  });

  it("a pong on the active connection updates lastSeenAt; one on a pre-hello socket doesn't", () => {
    const { hub } = makeHub();
    const ws = connectPhone(hub);
    const lurker = new FakeSocket();
    hub.attach(lurker);
    const t = new Date(T0.getTime() + 42_000);
    vi.setSystemTime(t);
    ws.pong();
    vi.setSystemTime(new Date(T0.getTime() + 50_000));
    lurker.pong();
    // stop() detaches before closing, so the close handler doesn't re-stamp: lastSeenAt is the pong time.
    vi.setSystemTime(new Date(T0.getTime() + 60_000));
    hub.stop();
    expect(hub.status().lastSeenAt).toBe(t.toISOString());
  });

  it("does nothing while no phone is connected, and start() is idempotent", () => {
    const { hub } = makeHub({ pingIntervalMs: 1_000 });
    hub.start();
    hub.start();
    expect(vi.getTimerCount()).toBe(1);
    vi.advanceTimersByTime(5_000);
    hub.stop();
    expect(vi.getTimerCount()).toBe(0);
  });

  it("stop() closes the phone with 1001 and fails pending calls", async () => {
    const { hub } = makeHub();
    hub.start();
    const ws = connectPhone(hub);
    const inflight = track(hub.call("a", {}));
    hub.stop();
    await vi.advanceTimersByTimeAsync(0);
    expect(ws.closed).toEqual({ code: 1001, reason: "server shutting down" });
    expect((inflight.error as Error).message).toBe("server shutting down");
    expect(hub.status().connected).toBe(false);
    vi.advanceTimersByTime(120_000);
    expect(ws.pings).toBe(0);
  });

  it("logs socket errors without dropping the connection", () => {
    const { hub, log } = makeHub();
    const ws = connectPhone(hub);
    ws.emit("error", new Error("ECONNRESET"));
    expect(log.warnLines).toContainEqual(["phone socket error", "ECONNRESET"]);
    expect(hub.status().connected).toBe(true);
  });
});

describe("DeviceHub manifest persistence and device change", () => {
  const cached: Manifest = {
    device: { id: "phone-1", model: "SM-S928B" },
    timezone: "Europe/Berlin",
    tools: [{ name: "cached_tool", inputSchema: { type: "object" } }],
    receivedAt: "2026-11-01T00:00:00.000Z",
  };

  it("loads the cached manifest so tools are listed while offline", async () => {
    const store = memoryStore(cached);
    const { hub } = makeHub({ manifestStore: store });
    await hub.loadCachedManifest();
    expect(hub.tools().map((t) => t.name)).toEqual(["cached_tool"]);
    expect(hub.status()).toMatchObject({ connected: false, timezone: "Europe/Berlin", toolCount: 1, device: { id: "phone-1" }, lastSeenAt: null });
  });

  it("persists the manifest from each hello", () => {
    const store = memoryStore();
    const { hub } = makeHub({ manifestStore: store });
    connectPhone(hub);
    expect(store.saved).toEqual([
      {
        device: { id: "phone-1", model: "SM-S928B", appVersion: "0.2.0" },
        timezone: "Asia/Kolkata",
        tools: [
          { name: "get_sleep_sessions", inputSchema: { type: "object" } },
          { name: "get_daily_summaries", inputSchema: { type: "object" } },
        ],
        receivedAt: T0.toISOString(),
      },
    ]);
  });

  it("without a store, loadCachedManifest leaves the hub empty", async () => {
    const { hub } = makeHub();
    await hub.loadCachedManifest();
    expect(hub.tools()).toEqual([]);
    expect(hub.status().device).toBeNull();
  });

  it("warns and starts empty when the cache can't be read", async () => {
    const store = memoryStore();
    store.load = vi.fn(async () => {
      throw new SyntaxError("Unexpected token");
    });
    const { hub, log } = makeHub({ manifestStore: store });
    await expect(hub.loadCachedManifest()).resolves.toBeUndefined();
    expect(hub.tools()).toEqual([]);
    expect(log.warnLines[0][0]).toBe("ignoring unreadable manifest cache");
  });

  it("warns but keeps the connection when the manifest can't be saved", async () => {
    const store = memoryStore();
    store.save = vi.fn(async () => {
      throw new Error("EACCES");
    });
    const { hub, log } = makeHub({ manifestStore: store });
    const ws = connectPhone(hub);
    await vi.advanceTimersByTimeAsync(0);
    expect(log.warnLines.map((l) => l[0])).toContain("could not persist manifest");
    expect(ws.closed).toBeNull();
    expect(hub.status().connected).toBe(true);
  });

  it("reports a different device id than the cached one in status().deviceChanged", async () => {
    const { hub, log } = makeHub({ manifestStore: memoryStore(cached) });
    await hub.loadCachedManifest();
    connectPhone(hub, { device: { id: "intruder" } });
    expect(hub.status().deviceChanged).toEqual({ at: T0.toISOString(), previous: "phone-1" });
    expect(String(log.warnLines.at(-1)?.[0])).toContain("a different device (intruder) replaced phone-1");
  });

  it("does not flag the same device reconnecting", async () => {
    const { hub } = makeHub({ manifestStore: memoryStore(cached) });
    await hub.loadCachedManifest();
    const ws = connectPhone(hub);
    ws.disconnect();
    connectPhone(hub);
    expect(hub.status().deviceChanged).toBeNull();
  });

  it("does not flag the first device ever (no cache)", () => {
    const { hub } = makeHub();
    connectPhone(hub, { device: { id: "first" } });
    expect(hub.status().deviceChanged).toBeNull();
  });

  it("detects a device swap between live connections", () => {
    const { hub } = makeHub();
    connectPhone(hub, { device: { id: "a" } });
    vi.setSystemTime(new Date(T0.getTime() + 1_000));
    connectPhone(hub, { device: { id: "b" } });
    expect(hub.status().deviceChanged).toEqual({ at: new Date(T0.getTime() + 1_000).toISOString(), previous: "a" });
  });
});
