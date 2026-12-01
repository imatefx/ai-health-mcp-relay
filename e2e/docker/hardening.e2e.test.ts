// Black-box hardening checks for the relay Docker image, on a container of their own (fresh volume, a
// static MCP_TOKEN so no OAuth dance is needed). Like relay.e2e.test.ts it talks to the relay only over
// the network. Covers what the main suite's ordering hides: device-change detection for the SAME device,
// in-flight calls failing fast when the phone's socket goes away, and constant-time token comparison
// against same-length near-miss tokens.
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import WebSocket from "ws";
import type { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { docker, dockerUnavailableReason, freePort, IMAGE, logs, randomSecret, removeContainer, removeVolume, waitHealthy, type RelayContainer } from "../support/docker.js";
import { cannedHandler, MANIFEST, TIMEZONE } from "../support/fixtures.js";
import { callJson, callText, mcpConnect } from "../support/mcp.js";
import { SimulatedPhone, type PhoneOptions } from "../support/phone.js";

const skipReason = dockerUnavailableReason();

/** The relay's per-call timeout (hub default). A disconnect must fail a call far sooner than this. */
const CALL_TIMEOUT_MS = 25_000;
const FAST_MS = 5_000;

interface PhoneStatus {
  connected: boolean;
  device: { id: string } | null;
  deviceChanged: { at: string; previous: string } | null;
}

/** [s] with the character at [index] replaced by a different hex-safe character (same length). */
function flipChar(s: string, index: number): string {
  const i = index < 0 ? s.length + index : index;
  const c = s[i] === "a" ? "b" : "a";
  return `${s.slice(0, i)}${c}${s.slice(i + 1)}`;
}

/** Status code of a WebSocket upgrade to /device/ws (101 = accepted), closing the socket either way. */
function upgradeStatus(baseUrl: string, headers: Record<string, string>): Promise<number> {
  return new Promise((ok, fail) => {
    const ws = new WebSocket(`${baseUrl.replace(/^http/, "ws")}/device/ws`, { headers });
    ws.on("unexpected-response", (_req, res) => {
      ok(res.statusCode ?? 0);
      ws.terminate();
    });
    ws.on("open", () => {
      ok(101);
      ws.terminate();
    });
    ws.on("error", (err) => fail(err));
  });
}

/** Status of a raw MCP tools/list POST with the given headers. */
async function mcpStatus(baseUrl: string, headers: Record<string, string>): Promise<number> {
  const res = await fetch(`${baseUrl}/mcp`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json, text/event-stream", ...headers },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list", params: {} }),
  });
  await res.arrayBuffer();
  return res.status;
}

/**
 * A bare phone that sends a valid hello and never answers calls, so a test can hold a call in flight and
 * then drop the socket in a chosen way.
 */
class SilentPhone {
  readonly ws: WebSocket;
  readonly calls: { id: string; tool: string }[] = [];
  readonly welcomed: Promise<void>;

  constructor(baseUrl: string, token: string, deviceId: string) {
    this.ws = new WebSocket(`${baseUrl.replace(/^http/, "ws")}/device/ws`, { headers: { Authorization: `Bearer ${token}` } });
    this.welcomed = new Promise((ok, fail) => {
      this.ws.on("open", () =>
        this.ws.send(JSON.stringify({ type: "hello", protocol: 1, device: { id: deviceId, model: "SM-S928B", appVersion: "0.2.0" }, timezone: TIMEZONE, tools: MANIFEST })),
      );
      this.ws.on("message", (raw) => {
        const msg = JSON.parse(raw.toString()) as { type?: string; id?: string; tool?: string };
        if (msg.type === "welcome") ok();
        else if (msg.type === "call") this.calls.push({ id: msg.id!, tool: msg.tool! });
      });
      this.ws.on("error", fail);
      this.ws.on("close", (code) => fail(new Error(`closed before welcome: ${code}`)));
    });
  }

  closed(): Promise<void> {
    if (this.ws.readyState === WebSocket.CLOSED) return Promise.resolve();
    return new Promise((r) => this.ws.once("close", () => r()));
  }
}

async function eventually<T>(fn: () => Promise<T | undefined | false>, what: string, timeoutMs = 10_000): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const v = await fn().catch(() => undefined);
    if (v) return v;
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`timed out waiting for ${what}`);
}

/** Resolves [p], or rejects once [ms] have passed (so a hung call fails the test long before 25s). */
function within<T>(p: Promise<T>, ms: number, what: string): Promise<T> {
  let timer!: NodeJS.Timeout;
  const t = new Promise<never>((_, fail) => (timer = setTimeout(() => fail(new Error(`${what} did not settle within ${ms}ms`)), ms)));
  return Promise.race([p, t]).finally(() => clearTimeout(timer));
}

describe.skipIf(skipReason !== null)("relay Docker image: hardening (own container, static MCP token)", () => {
  // Fixed-length secrets: the near-miss tokens below keep the length and change one character.
  const deviceToken = randomSecret(24);
  const mcpToken = randomSecret(20);
  const adminPassword = randomSecret(16);
  const volume = `mcp-relay-e2e-hard-${randomSecret(4)}`;
  let relay: RelayContainer | undefined;
  let base: string;
  let mcp: Client;
  const phones: SimulatedPhone[] = [];
  const silents: SilentPhone[] = [];

  const newPhone = (over: Partial<PhoneOptions> = {}) => {
    const p = new SimulatedPhone({ baseUrl: base, token: deviceToken, deviceId: "hard-device-A", timezone: TIMEZONE, tools: MANIFEST, handler: cannedHandler, ...over });
    phones.push(p);
    return p;
  };
  const status = () => callJson<PhoneStatus>(mcp, "get_phone_status");
  const connectedAs = (id: string) =>
    eventually(async () => {
      const s = await status();
      return s.connected && s.device?.id === id ? s : undefined;
    }, `relay to report ${id} connected`);
  const disconnected = () =>
    eventually(async () => {
      const s = await status();
      return s.connected ? undefined : s;
    }, "relay to notice the phone left");

  beforeAll(async () => {
    await docker(["volume", "create", "--label", "e2e.mcp-relay=1", volume]);
    const port = await freePort();
    const name = `mcp-relay-e2e-hard-${randomSecret(4)}`;
    relay = { name, volume, port, baseUrl: `http://127.0.0.1:${port}` };
    base = relay.baseUrl;
    await docker([
      "run", "-d",
      "--name", name,
      "--label", "e2e.mcp-relay=1",
      "-e", `DEVICE_TOKEN=${deviceToken}`,
      "-e", `ADMIN_PASSWORD=${adminPassword}`,
      "-e", `MCP_TOKEN=${mcpToken}`,
      "-e", `PUBLIC_URL=${base}`,
      "-v", `${volume}:/data`,
      "-p", `127.0.0.1:${port}:3000`,
      IMAGE,
    ]);
    await waitHealthy(relay);
    mcp = await mcpConnect(base, { token: mcpToken });
  });

  afterAll(async () => {
    await mcp?.close().catch(() => undefined);
    await Promise.all(phones.map((p) => p.stop().catch(() => undefined)));
    for (const s of silents) s.ws.terminate();
    if (relay) await removeContainer(relay.name);
    await removeVolume(volume);
  });

  beforeEach(({ onTestFailed }) => {
    onTestFailed(async () => {
      if (relay) console.error(`--- docker logs ${relay.name} ---\n${await logs(relay.name)}`);
    });
  });

  describe("token comparison (same-length near misses)", () => {
    it("accepts the exact DEVICE_TOKEN at the upgrade (control)", async () => {
      expect(await upgradeStatus(base, { Authorization: `Bearer ${deviceToken}` })).toBe(101);
    });

    it.each([
      ["only the last character changed", -1],
      ["only the first character changed", 0],
    ])("rejects a same-length DEVICE_TOKEN with %s with HTTP 401", async (_label, index) => {
      const wrong = flipChar(deviceToken, index);
      expect(wrong).toHaveLength(deviceToken.length);
      expect(wrong).not.toBe(deviceToken);
      expect(await upgradeStatus(base, { Authorization: `Bearer ${wrong}` })).toBe(401);
      // Through the simulated phone too: no welcome, no connection.
      const bad = newPhone({ token: wrong, deviceId: "hard-intruder" });
      await expect(bad.connect()).rejects.toThrow(/HTTP 401/);
      expect(bad.unexpected).toBe(401);
    });

    it("rejects a device upgrade with no Authorization header (401), or a non-Bearer one", async () => {
      expect(await upgradeStatus(base, {})).toBe(401);
      expect(await upgradeStatus(base, { Authorization: deviceToken })).toBe(401);
      expect(await upgradeStatus(base, { Authorization: `Basic ${deviceToken}` })).toBe(401);
    });

    it("accepts the exact static MCP_TOKEN on /mcp (control)", async () => {
      expect(await mcpStatus(base, { Authorization: `Bearer ${mcpToken}` })).toBe(200);
    });

    it.each([
      ["only the last character changed", -1],
      ["only the first character changed", 0],
    ])("rejects a same-length static MCP token with %s on /mcp with HTTP 401", async (_label, index) => {
      const wrong = flipChar(mcpToken, index);
      expect(wrong).toHaveLength(mcpToken.length);
      expect(wrong).not.toBe(mcpToken);
      expect(await mcpStatus(base, { Authorization: `Bearer ${wrong}` })).toBe(401);
    });

    it("rejects /mcp with no Authorization header (401)", async () => {
      expect(await mcpStatus(base, {})).toBe(401);
    });

    it("does not accept the DEVICE_TOKEN on /mcp, nor the MCP token at the device upgrade", async () => {
      expect(await mcpStatus(base, { Authorization: `Bearer ${deviceToken}` })).toBe(401);
      expect(await upgradeStatus(base, { Authorization: `Bearer ${mcpToken}` })).toBe(401);
    });
  });

  // Runs on the fresh volume: nothing is cached before device A's first hello.
  describe("device change detection", () => {
    it("is null on the first device ever seen", async () => {
      const a = newPhone();
      await a.connect();
      const s = await connectedAs("hard-device-A");
      expect(s.deviceChanged).toBeNull();
      await a.stop();
      await disconnected();
    });

    it("stays null when the SAME device id reconnects", async () => {
      const again = newPhone();
      await again.connect();
      const s = await connectedAs("hard-device-A");
      expect(s.deviceChanged).toBeNull();
      // And when the same device replaces its own live connection (app restart before the old socket died).
      const twin = newPhone();
      const replaced = again.waitFor<{ code: number }>("close");
      await twin.connect();
      expect((await replaced).code).toBe(4000);
      expect((await connectedAs("hard-device-A")).deviceChanged).toBeNull();
      await twin.stop();
      await disconnected();
    });

    it("is set, naming the previous id, when a DIFFERENT device id connects", async () => {
      // deviceChanged is never cleared, so first prove it is unset right now: whatever is set below
      // can then only come from B's hello (otherwise a flag left by an earlier test would pass this).
      expect((await status()).deviceChanged).toBeNull();
      const startedAt = Date.now();
      const b = newPhone({ deviceId: "hard-device-B" });
      await b.connect();
      const s = await connectedAs("hard-device-B");
      expect(s.deviceChanged).not.toBeNull();
      expect(s.deviceChanged!.previous).toBe("hard-device-A");
      const at = Date.parse(s.deviceChanged!.at);
      expect(Number.isNaN(at)).toBe(false);
      // Host and container share one clock; 2 s allows for timestamp rounding, not stale values.
      expect(at).toBeGreaterThanOrEqual(startedAt - 2_000);
      expect(at).toBeLessThanOrEqual(Date.now() + 2_000);
      await b.stop();
      await disconnected();
    });
  });

  describe("phone socket lost mid-call", () => {
    it.each([
      ["closes normally (1000)", (ws: WebSocket) => ws.close(1000, "bye")],
      ["is terminated (no close frame)", (ws: WebSocket) => ws.terminate()],
    ])("fails the in-flight call fast with isError 'disconnected' when the phone %s", async (_label, drop) => {
      const phone = new SilentPhone(base, deviceToken, "hard-device-B");
      silents.push(phone);
      await phone.welcomed;
      await connectedAs("hard-device-B");

      const inflight = callText(mcp, "get_daily_summaries", { from: "2026-11-30", to: "2026-11-30" });
      await eventually(async () => phone.calls.length === 1, "the call to reach the phone");
      expect(phone.calls[0].tool).toBe("get_daily_summaries");

      const droppedAt = Date.now();
      drop(phone.ws);
      await phone.closed();
      const r = await within(inflight, FAST_MS, "the in-flight call");
      const elapsed = Date.now() - droppedAt;
      expect(r.isError).toBe(true);
      expect(r.text).toMatch(/disconnected/i);
      expect(elapsed).toBeLessThan(CALL_TIMEOUT_MS / 5);

      // The relay is not left wedged: it reports offline and answers the next call as such.
      await disconnected();
      const next = await callText(mcp, "get_daily_summaries", {});
      expect(next.isError).toBe(true);
      expect(next.text).toMatch(/offline/i);
    });
  });
});
