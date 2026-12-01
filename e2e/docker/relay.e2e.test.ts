// Black-box e2e for the relay Docker image. The container is driven only over the network: a simulated
// phone on /device/ws (docs/relay-protocol.md) and MCP/OAuth clients on HTTP. Tests in this file run in
// order against one container and build on each other (connect -> authorize -> call -> restart).
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { UnauthorizedError } from "@modelcontextprotocol/sdk/client/auth.js";
import {
  docker,
  dockerUnavailableReason,
  logs,
  randomSecret,
  removeContainer,
  removeVolume,
  startRelay,
  waitHealthy,
  type RelayContainer,
} from "../support/docker.js";
import { cannedHandler, MANIFEST, stepsFor, TIMEZONE, VITALS_DENIED } from "../support/fixtures.js";
import { callJson, callText, mcpConnect, mcpTransport, recordingFetch, type FetchRecord } from "../support/mcp.js";
import {
  approveInBrowser,
  LoopbackReceiver,
  MemoryOAuthProvider,
  openConsentPage,
  parseChallenge,
  pkcePair,
  postForm,
  submitConsent,
} from "../support/oauth.js";
import { SimulatedPhone, type CallHandler, type CallMessage, type PhoneOptions } from "../support/phone.js";
import { Client as McpClient } from "@modelcontextprotocol/sdk/client/index.js";

const skipReason = dockerUnavailableReason();
if (skipReason) console.warn(`[e2e:docker] skipped: ${skipReason}`);

interface Tokens {
  access_token: string;
  refresh_token: string;
  token_type: string;
  expires_in: number;
  scope: string;
}

interface PhoneStatus {
  connected: boolean;
  lastSeenAt: string | null;
  device: { id: string; model?: string | null; appVersion?: string | null } | null;
  timezone: string | null;
  toolCount: number;
  deviceChanged: { at: string; previous: string } | null;
}

const PHONE_TOOL_NAMES = MANIFEST.map((t) => t.name);
const decodeJwt = (jwt: string) => JSON.parse(Buffer.from(jwt.split(".")[1], "base64url").toString()) as Record<string, unknown>;

/** Polls [fn] until it returns a truthy value (state that changes asynchronously inside the container). */
async function eventually<T>(fn: () => Promise<T | undefined | false>, what: string, timeoutMs = 10_000): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  let last: unknown;
  while (Date.now() < deadline) {
    try {
      const v = await fn();
      if (v) return v;
    } catch (err) {
      last = err;
    }
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`timed out waiting for ${what}${last ? `: ${String(last)}` : ""}`);
}

describe.skipIf(skipReason !== null)("relay Docker image, driven over the network", () => {
  const secrets = { deviceToken: randomSecret(24), adminPassword: randomSecret(16) };
  const volume = `mcp-relay-e2e-${randomSecret(4)}`;
  const containers: string[] = [];
  const phones: SimulatedPhone[] = [];
  const receiver = new LoopbackReceiver();
  let relay: RelayContainer;
  let base: string;

  /** Swappable behaviour for the main phone; null = canned fixtures. */
  let override: CallHandler | null = null;
  const handler: CallHandler = (call) => (override ?? cannedHandler)(call);

  let phone: SimulatedPhone;
  let manualClientId: string;
  let manualTokens: Tokens;
  let sdkProvider: MemoryOAuthProvider;
  let sdk: Client;

  const newPhone = (over: Partial<PhoneOptions> = {}) => {
    const p = new SimulatedPhone({
      baseUrl: base,
      token: secrets.deviceToken,
      deviceId: "e2e-device-1",
      model: "SM-S928B",
      appVersion: "0.2.0",
      timezone: TIMEZONE,
      tools: MANIFEST,
      handler,
      ...over,
    });
    phones.push(p);
    return p;
  };
  const status = async (client: Client = sdk) => callJson<PhoneStatus>(client, "get_phone_status");

  beforeAll(async () => {
    await docker(["volume", "create", "--label", "e2e.mcp-relay=1", volume]);
    relay = await startRelay({ volume, secrets });
    containers.push(relay.name);
    base = relay.baseUrl;
    await receiver.start();
  });

  afterAll(async () => {
    // Runs even when tests fail: no container, volume, socket or listener may outlive the suite.
    await Promise.all(phones.map((p) => p.stop().catch(() => undefined)));
    await receiver.stop().catch(() => undefined);
    for (const name of containers) await removeContainer(name);
    await removeVolume(volume);
  });

  beforeEach(({ onTestFailed }) => {
    onTestFailed(async () => {
      if (relay) console.error(`--- docker logs ${relay.name} ---\n${await logs(relay.name)}`);
    });
  });

  describe("unauthenticated surface", () => {
    it("serves /healthz without revealing anything about the phone", async () => {
      const res = await fetch(`${base}/healthz`);
      expect(res.status).toBe(200);
      expect(await res.json()).toEqual({ ok: true });
    });

    it("rejects POST /mcp without a token with 401 and a resource_metadata challenge", async () => {
      const res = await fetch(`${base}/mcp`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
        body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list", params: {} }),
      });
      expect(res.status).toBe(401);
      const challenge = res.headers.get("www-authenticate");
      expect(challenge).toMatch(/^Bearer /);
      expect(parseChallenge(challenge).resource_metadata).toBe(`${base}/.well-known/oauth-protected-resource/mcp`);
    });

    it("rejects a phone with the wrong device token at the HTTP upgrade (401)", async () => {
      const bad = newPhone({ token: `${secrets.deviceToken}x` });
      await expect(bad.connect()).rejects.toThrow(/HTTP 401/);
      expect(bad.unexpected).toBe(401);
    });
  });

  describe("phone connection (relay protocol)", () => {
    it("answers a valid hello with welcome", async () => {
      phone = newPhone({ reconnect: true });
      await phone.connect();
      expect(phone.welcomes).toBe(1);
      expect(phone.connected).toBe(true);
    });

    it("closes an unsupported protocol version with 4002 and leaves the current phone connected", async () => {
      const bad = newPhone({ deviceId: "e2e-bad", hello: () => ({ ...(phone.hello() as object), protocol: 2 }) });
      await expect(bad.connect()).rejects.toThrow(/4002/);
      expect(bad.closes[0]).toEqual({ code: 4002, reason: "unsupported protocol 2" });
      expect(phone.connected).toBe(true);
      expect(phone.closes).toEqual([]);
    });

    it("closes a hello with an invalid tool name with 4002 (invalid hello)", async () => {
      const bad = newPhone({ deviceId: "e2e-bad", tools: [{ ...MANIFEST[0], name: "bad name!" }] });
      await expect(bad.connect()).rejects.toThrow(/4002/);
      expect(bad.closes[0]).toEqual({ code: 4002, reason: "invalid hello" });
      expect(phone.connected).toBe(true);
    });
  });

  describe("OAuth 2.1, step by step over raw HTTP", () => {
    const pkce = pkcePair();
    const state = randomSecret(8);
    let asMeta: Record<string, string | string[]>;

    it("discovers protected-resource then authorization-server metadata from the 401 challenge", async () => {
      const unauth = await fetch(`${base}/mcp`, { method: "POST", headers: { "Content-Type": "application/json" }, body: "{}" });
      const prmUrl = parseChallenge(unauth.headers.get("www-authenticate")).resource_metadata;
      const prm = (await (await fetch(prmUrl)).json()) as { resource: string; authorization_servers: string[]; scopes_supported: string[] };
      expect(prm.resource).toBe(`${base}/mcp`);
      expect(prm.scopes_supported).toEqual(["health:read"]);
      expect(prm.authorization_servers).toHaveLength(1);
      const issuer = new URL(prm.authorization_servers[0]);
      expect(issuer.origin).toBe(base);

      asMeta = await (await fetch(new URL("/.well-known/oauth-authorization-server", issuer))).json();
      expect(new URL(asMeta.issuer as string).origin).toBe(base);
      expect(asMeta.authorization_endpoint).toBe(`${base}/authorize`);
      expect(asMeta.token_endpoint).toBe(`${base}/token`);
      expect(asMeta.registration_endpoint).toBe(`${base}/register`);
      expect(asMeta.code_challenge_methods_supported).toContain("S256");
      expect(asMeta.grant_types_supported).toEqual(expect.arrayContaining(["authorization_code", "refresh_token"]));
    });

    it("refuses dynamic registration for a non-allow-listed redirect host", async () => {
      const res = await fetch(asMeta.registration_endpoint as string, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ client_name: "Evil", redirect_uris: ["https://evil.example/cb"], token_endpoint_auth_method: "none" }),
      });
      expect(res.status).toBe(400);
      expect(((await res.json()) as { error: string }).error).toBe("invalid_client_metadata");
    });

    it("registers a public client with a loopback redirect", async () => {
      const res = await fetch(asMeta.registration_endpoint as string, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          client_name: "Bob's e2e (raw)",
          redirect_uris: [receiver.redirectUri],
          grant_types: ["authorization_code", "refresh_token"],
          response_types: ["code"],
          token_endpoint_auth_method: "none",
        }),
      });
      expect(res.status).toBe(201);
      const client = (await res.json()) as { client_id: string; client_secret?: string; redirect_uris: string[] };
      expect(client.client_id).toMatch(/\S{8,}/);
      expect(client.client_secret).toBeUndefined();
      expect(client.redirect_uris).toEqual([receiver.redirectUri]);
      manualClientId = client.client_id;
    });

    const authorizeUrl = () => {
      const u = new URL(asMeta.authorization_endpoint as string);
      u.search = new URLSearchParams({
        response_type: "code",
        client_id: manualClientId,
        redirect_uri: receiver.redirectUri,
        code_challenge: pkce.challenge,
        code_challenge_method: "S256",
        state,
        scope: "health:read",
        resource: `${base}/mcp`,
      }).toString();
      return u;
    };

    it("a deny on the consent page redirects back with access_denied and the state", async () => {
      const page = await openConsentPage(authorizeUrl());
      const res = await submitConsent(base, page.requestId, "", "deny");
      expect(res.status).toBe(302);
      const loc = new URL(res.headers.get("location")!);
      expect(`${loc.origin}${loc.pathname}`).toBe(receiver.redirectUri);
      expect(loc.searchParams.get("error")).toBe("access_denied");
      expect(loc.searchParams.get("state")).toBe(state);
      expect(loc.searchParams.has("code")).toBe(false);
    });

    let code: string;
    it("shows an escaped, unframeable consent page; a wrong password retries; the right one issues a code", async () => {
      const page = await openConsentPage(authorizeUrl());
      expect(page.status).toBe(200);
      expect(page.headers.get("x-frame-options")).toBe("DENY");
      expect(page.headers.get("cache-control")).toBe("no-store");
      expect(page.headers.get("content-security-policy")).toContain("frame-ancestors 'none'");
      expect(page.html).toContain("Bob&#39;s e2e (raw)");
      expect(page.html).not.toContain("Bob's e2e");
      expect(page.html).toContain(`<b>127.0.0.1:${receiver.port}</b>`);

      const wrong = await submitConsent(base, page.requestId, `${secrets.adminPassword}-wrong`);
      expect(wrong.status).toBe(401);
      expect(await wrong.text()).toContain("Wrong password.");

      const ok = await submitConsent(base, page.requestId, secrets.adminPassword);
      expect(ok.status).toBe(302);
      const arrived = receiver.next();
      await fetch(ok.headers.get("location")!);
      const cb = await arrived;
      expect(cb.pathname).toBe("/callback");
      expect(cb.searchParams.get("state")).toBe(state);
      code = cb.searchParams.get("code")!;
      expect(code).toMatch(/\S{20,}/);

      // The consent request is single-use.
      const again = await submitConsent(base, page.requestId, secrets.adminPassword);
      expect(again.status).toBe(400);
    });

    it("exchanges the code only with the matching PKCE verifier, exactly once", async () => {
      const tokenUrl = asMeta.token_endpoint as string;
      const params = { grant_type: "authorization_code", code, client_id: manualClientId, redirect_uri: receiver.redirectUri, resource: `${base}/mcp` };

      const badVerifier = await postForm(tokenUrl, { ...params, code_verifier: pkcePair().verifier });
      expect(badVerifier.status).toBe(400);
      expect(badVerifier.body.error).toBe("invalid_grant");

      const good = await postForm(tokenUrl, { ...params, code_verifier: pkce.verifier });
      expect(good.status).toBe(200);
      manualTokens = good.body as unknown as Tokens;
      expect(manualTokens.token_type).toBe("Bearer");
      expect(manualTokens.expires_in).toBe(3600);
      expect(manualTokens.scope).toBe("health:read");
      expect(manualTokens.refresh_token).toMatch(/\S{20,}/);
      const claims = decodeJwt(manualTokens.access_token);
      expect(claims.aud).toBe(`${base}/mcp`);
      expect(new URL(claims.iss as string).origin).toBe(base);
      expect(claims.client_id).toBe(manualClientId);
      expect((claims.exp as number) - (claims.iat as number)).toBe(3600);

      const replay = await postForm(tokenUrl, { ...params, code_verifier: pkce.verifier });
      expect(replay.status).toBe(400);
      expect(replay.body.error).toBe("invalid_grant");
    });

    it("the access token opens /mcp; a tampered one does not", async () => {
      const client = await mcpConnect(base, { token: manualTokens.access_token });
      expect((await client.listTools()).tools.map((t) => t.name)).toContain("get_phone_status");
      await client.close();

      const [h, p, s] = manualTokens.access_token.split(".");
      const tampered = `${h}.${p}.${s.slice(0, -2)}${s.endsWith("AA") ? "BB" : "AA"}`;
      const res = await fetch(`${base}/mcp`, {
        method: "POST",
        headers: { Authorization: `Bearer ${tampered}`, "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
        body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list", params: {} }),
      });
      expect(res.status).toBe(401);
    });
  });

  describe("MCP SDK client performing the full OAuth flow", () => {
    it("discovers, registers, authorizes via the consent page, exchanges with PKCE and connects", async () => {
      const log: FetchRecord[] = [];
      const f = recordingFetch(log);
      sdkProvider = new MemoryOAuthProvider(receiver.redirectUri, "E2E SDK Client");

      const first = new McpClient({ name: "e2e", version: "0.0.0" });
      const t1 = mcpTransport(base, { authProvider: sdkProvider, fetch: f });
      await expect(first.connect(t1)).rejects.toBeInstanceOf(UnauthorizedError);

      const authUrl = sdkProvider.lastAuthorizationUrl!;
      expect(authUrl).toBeDefined();
      expect(authUrl.origin + authUrl.pathname).toBe(`${base}/authorize`);
      expect(authUrl.searchParams.get("code_challenge_method")).toBe("S256");
      expect(authUrl.searchParams.get("redirect_uri")).toBe(receiver.redirectUri);
      expect(authUrl.searchParams.get("resource")).toBe(`${base}/mcp`);
      expect(authUrl.searchParams.get("state")).toBe(sdkProvider.stateValue);

      const cb = await approveInBrowser(authUrl, base, secrets.adminPassword, receiver);
      expect(cb.searchParams.get("state")).toBe(sdkProvider.stateValue);
      await t1.finishAuth(cb.searchParams.get("code")!);
      expect(sdkProvider.savedTokens?.access_token).toBeTruthy();
      expect(sdkProvider.savedTokens?.refresh_token).toBeTruthy();

      sdk = new McpClient({ name: "e2e", version: "0.0.0" });
      await sdk.connect(mcpTransport(base, { authProvider: sdkProvider, fetch: f }));

      // The discovery chain the client walked, in order, starting from the 401 on /mcp.
      const steps = log.map((r) => `${r.method} ${r.path} ${r.status}`);
      const expected = [
        "POST /mcp 401",
        "GET /.well-known/oauth-protected-resource/mcp 200",
        "GET /.well-known/oauth-authorization-server 200",
        "POST /register 201",
        "POST /token 200",
        "POST /mcp 200",
      ];
      let at = -1;
      for (const step of expected) {
        const idx = steps.findIndex((s, i) => i > at && s === step);
        expect(idx, `expected "${step}" after position ${at} in:\n${steps.join("\n")}`).toBeGreaterThan(at);
        at = idx;
      }
    });
  });

  describe("tools over MCP", () => {
    it("lists get_phone_status plus the phone's 9 tools with schemas passed through verbatim", async () => {
      const { tools } = await sdk.listTools();
      expect(tools.map((t) => t.name)).toEqual(["get_phone_status", ...PHONE_TOOL_NAMES]);
      for (const def of MANIFEST) {
        const listed = tools.find((t) => t.name === def.name)!;
        expect(listed.inputSchema).toEqual(def.inputSchema);
        expect(listed.title).toBe(def.title);
        expect(listed.description).toBe(def.description);
        expect(listed.annotations).toEqual(def.annotations);
      }
    });

    it("get_phone_status reports the connected device from the hello", async () => {
      const s = await status();
      expect(s.connected).toBe(true);
      expect(s.device).toEqual({ id: "e2e-device-1", model: "SM-S928B", appVersion: "0.2.0" });
      expect(s.timezone).toBe(TIMEZONE);
      expect(s.toolCount).toBe(9);
      expect(s.deviceChanged).toBeNull();
      expect(Number.isNaN(Date.parse(s.lastSeenAt!))).toBe(false);
    });

    it("forwards arguments verbatim to the phone and returns its result verbatim", async () => {
      const before = phone.calls.length;
      const args = { from: "2026-11-24", to: "2026-11-26" };
      const r = await callText(sdk, "get_daily_summaries", args);
      expect(r.isError).toBe(false);

      const sent = phone.calls.slice(before);
      expect(sent).toHaveLength(1);
      expect(sent[0]).toMatchObject({ type: "call", tool: "get_daily_summaries", arguments: args, timeoutMs: 25_000 });
      expect(sent[0].id).toMatch(/^.{1,64}$/);

      const body = JSON.parse(r.text) as { days: { date: string; steps: number }[] };
      expect(body.days).toEqual([
        { date: "2026-11-24", steps: stepsFor("2026-11-24"), sleepMinutes: 412, dataOrigins: ["com.sec.android.app.shealth"] },
        { date: "2026-11-25", steps: stepsFor("2026-11-25"), sleepMinutes: 412, dataOrigins: ["com.sec.android.app.shealth"] },
        { date: "2026-11-26", steps: stepsFor("2026-11-26"), sleepMinutes: 412, dataOrigins: ["com.sec.android.app.shealth"] },
      ]);
    });

    it("calls several tools and each answer belongs to its own call", async () => {
      const overview = await callJson<{ timezone: string; healthConnect: string }>(sdk, "get_health_overview");
      expect(overview).toMatchObject({ timezone: TIMEZONE, healthConnect: "available" });
      const sleep = await callJson<{ sessions: { asleepMinutes: number }[] }>(sdk, "get_sleep_sessions", { from: "2026-11-29", to: "2026-11-30" });
      expect(sleep.sessions[0].asleepMinutes).toBe(412);
      const hr = await callJson<{ bucket: string }>(sdk, "get_heart_rate", { bucket: "hour", from: "2026-11-30", to: "2026-11-30" });
      expect(hr.bucket).toBe("hour");
      const raw = await callJson<{ echo: Record<string, unknown> }>(sdk, "get_raw_records", { type: "steps", limit: 5 });
      expect(raw.echo).toEqual({ type: "steps", limit: 5 });
    });

    it("passes a phone-side tool error through as isError with the phone's text", async () => {
      const r = await callText(sdk, "get_vitals", {});
      expect(r).toEqual({ isError: true, text: VITALS_DENIED });
    });

    it("answers a tool missing from the manifest itself, without bothering the phone", async () => {
      const before = phone.calls.length;
      const r = await callText(sdk, "get_steps_forever", {});
      expect(r).toEqual({ isError: true, text: "Unknown tool: get_steps_forever" });
      expect(phone.calls.length).toBe(before);
    });

    it("matches results arriving out of order to the right calls by id", async () => {
      const delays: Record<string, number> = { "2026-11-01": 450, "2026-11-02": 250, "2026-11-03": 0 };
      override = (call) => ({ text: JSON.stringify({ from: call.arguments.from }), delayMs: delays[call.arguments.from as string] });
      try {
        const froms = Object.keys(delays);
        const results = await Promise.all(froms.map((from) => callJson<{ from: string }>(sdk, "get_daily_summaries", { from, to: from })));
        expect(results.map((r) => r.from)).toEqual(froms);
      } finally {
        override = null;
      }
    });

    it("fails a malformed phone result (two content items) as isError without dropping the phone", async () => {
      override = (call) => ({
        raw: { type: "result", id: call.id, content: [{ type: "text", text: "a" }, { type: "text", text: "b" }] },
      });
      try {
        const r = await callText(sdk, "get_nutrition", {});
        expect(r.isError).toBe(true);
        expect(r.text).toMatch(/malformed/i);
      } finally {
        override = null;
      }
      expect(phone.connected).toBe(true);
      expect((await callText(sdk, "get_nutrition", {})).isError).toBe(false);
    });

    it("ignores unknown message types from the phone (forward compatibility)", async () => {
      phone.send({ type: "telemetry", battery: 0.42 });
      phone.send({ type: "result", id: "no-such-call", content: [{ type: "text", text: "late" }] });
      expect((await callText(sdk, "get_health_overview")).isError).toBe(false);
      expect(phone.closes).toEqual([]);
    });

    it("allows 8 concurrent calls and answers a 9th with 'busy' without forwarding it", async () => {
      let release!: () => void;
      const gate = new Promise<void>((r) => (release = r));
      override = () => ({ hold: gate, text: JSON.stringify({ ok: true }) });
      try {
        const before = phone.calls.length;
        const inflight = Array.from({ length: 8 }, () => callText(sdk, "get_body_measurements", {}));
        await eventually(async () => phone.calls.length - before === 8, "8 calls at the phone");
        const ninth = await callText(sdk, "get_body_measurements", {});
        expect(ninth.isError).toBe(true);
        expect(ninth.text).toMatch(/busy/i);
        expect(phone.calls.length - before).toBe(8);
        release();
        const done = await Promise.all(inflight);
        expect(done.every((r) => !r.isError && r.text === '{"ok":true}')).toBe(true);
      } finally {
        release();
        override = null;
      }
    });
  });

  describe("phone offline", () => {
    it("keeps listing the manifest and answers phone tools with isError 'offline'", async () => {
      await phone.stop();
      const s = await eventually(async () => {
        const v = await status();
        return v.connected ? undefined : v;
      }, "relay to notice the phone left");
      expect(s.toolCount).toBe(9);
      expect(s.device?.id).toBe("e2e-device-1");

      expect((await sdk.listTools()).tools).toHaveLength(10);
      const r = await callText(sdk, "get_daily_summaries", {});
      expect(r.isError).toBe(true);
      expect(r.text).toMatch(/offline/i);
    });

    it("works again as soon as the phone reconnects", async () => {
      phone = newPhone({ reconnect: true });
      await phone.connect();
      expect((await status()).connected).toBe(true);
      expect((await callText(sdk, "get_health_overview")).isError).toBe(false);
    });
  });

  describe("replacement by a newer connection", () => {
    it("closes the old socket with 4000, fails its in-flight call, adopts the new manifest and flags the device change", async () => {
      let release!: () => void;
      const gate = new Promise<void>((r) => (release = r));
      override = () => ({ hold: gate, text: "{}" });
      const before = phone.calls.length;
      const inflight = callText(sdk, "get_exercise_sessions", {});
      await eventually(async () => phone.calls.length > before, "call at the old phone");

      const extra = {
        name: "get_extra",
        inputSchema: { type: "object" as const, properties: {} },
        annotations: { readOnlyHint: true, "x-smuggled": "leak" },
        _meta: { secret: true },
      };
      const newer = newPhone({ deviceId: "e2e-device-2", handler: cannedHandler, tools: [...MANIFEST, extra] });
      const replaced = phone.waitFor<{ code: number; reason: string }>("close");
      await newer.connect();
      expect(await replaced).toEqual({ code: 4000, reason: "replaced by a newer connection" });

      const r = await inflight;
      expect(r.isError).toBe(true);
      expect(r.text).toMatch(/replaced/i);
      release();
      override = null;

      const s = await status();
      expect(s.device?.id).toBe("e2e-device-2");
      expect(s.toolCount).toBe(10);
      expect(s.deviceChanged?.previous).toBe("e2e-device-1");

      const listed = (await sdk.listTools()).tools.find((t) => t.name === "get_extra")!;
      expect(listed.annotations).toEqual({ readOnlyHint: true });
      expect(listed).not.toHaveProperty("_meta");

      // A replaced app must not fight back by reconnecting on its own.
      expect(phone.welcomes).toBe(1);
      await newer.stop();

      phone = newPhone({ reconnect: true });
      await phone.connect();
      expect((await status()).toolCount).toBe(9);
    });
  });

  describe("refresh tokens", () => {
    it("rotate on every use, and replaying a spent one revokes the whole family", async () => {
      const tokenUrl = `${base}/token`;
      const refresh = (rt: string) => postForm(tokenUrl, { grant_type: "refresh_token", refresh_token: rt, client_id: manualClientId });

      const r1 = manualTokens.refresh_token;
      const a = await refresh(r1);
      expect(a.status).toBe(200);
      const r2 = a.body.refresh_token as string;
      expect(r2).not.toBe(r1);
      expect(a.body.access_token).not.toBe(manualTokens.access_token);
      const client = await mcpConnect(base, { token: a.body.access_token as string });
      expect((await callJson<PhoneStatus>(client, "get_phone_status")).connected).toBe(true);
      await client.close();

      const b = await refresh(r2);
      expect(b.status).toBe(200);
      const r3 = b.body.refresh_token as string;
      expect(new Set([r1, r2, r3]).size).toBe(3);

      const replay = await refresh(r1);
      expect(replay.status).toBe(400);
      expect(replay.body.error).toBe("invalid_grant");
      // r3 was never used, but it descends from the leaked r1: it must be dead too.
      const descendant = await refresh(r3);
      expect(descendant.status).toBe(400);
      expect(descendant.body.error).toBe("invalid_grant");
    });

    it("a refresh token is bound to the client it was issued to", async () => {
      const res = await postForm(`${base}/token`, {
        grant_type: "refresh_token",
        refresh_token: sdkProvider.savedTokens!.refresh_token!,
        client_id: manualClientId,
      });
      expect(res.status).toBe(400);
      expect(res.body.error).toBe("invalid_grant");
    });
  });

  describe("restarts", () => {
    it("a fresh container on the same volume keeps the manifest, the client, and issued tokens", async () => {
      await phone.stop();
      await removeContainer(relay.name);
      relay = await startRelay({ volume, secrets, port: relay.port });
      containers.push(relay.name);

      // Old access token still verifies: the signing key lives in the volume.
      const client = await mcpConnect(base, { authProvider: sdkProvider });
      const { tools } = await client.listTools();
      expect(tools.map((t) => t.name)).toEqual(["get_phone_status", ...PHONE_TOOL_NAMES]);
      const s = await callJson<PhoneStatus>(client, "get_phone_status");
      expect(s).toMatchObject({ connected: false, toolCount: 9, timezone: TIMEZONE });
      expect(s.device?.id).toBe("e2e-device-1");
      const offline = await callText(client, "get_sleep_sessions", {});
      expect(offline.isError).toBe(true);
      expect(offline.text).toMatch(/offline/i);
      await client.close();

      // Registered client and refresh-token store survived too.
      const refreshed = await postForm(`${base}/token`, {
        grant_type: "refresh_token",
        refresh_token: sdkProvider.savedTokens!.refresh_token!,
        client_id: (sdkProvider.client as { client_id: string }).client_id,
      });
      expect(refreshed.status).toBe(200);
      sdkProvider.saveTokens(refreshed.body as unknown as Tokens);
      sdk = await mcpConnect(base, { authProvider: sdkProvider });
    });

    it("a restarted relay gets the phone back through its own reconnect", async () => {
      phone = newPhone({ reconnect: true });
      await phone.connect();
      const welcomed = phone.waitFor("welcome", () => true, 60_000);
      await docker(["restart", "-t", "10", relay.name]);
      await waitHealthy(relay);
      await welcomed;
      expect(phone.welcomes).toBe(2);
      // The server said goodbye properly (1001 on SIGTERM) rather than vanishing; any later closes are
      // the phone's refused reconnect attempts while the container was down.
      expect(phone.closes[0]).toEqual({ code: 1001, reason: "server shutting down" });
      expect(phone.closes.slice(1).every((c) => c.code === 1006)).toBe(true);

      const s = await eventually(async () => {
        const v = await status();
        return v.connected ? v : undefined;
      }, "phone connected after restart");
      expect(s.toolCount).toBe(9);
      const before = phone.calls.length;
      const days = await callJson<{ days: { date: string; steps: number }[] }>(sdk, "get_daily_summaries", { from: "2026-11-30", to: "2026-11-30" });
      expect(days.days).toEqual([{ date: "2026-11-30", steps: stepsFor("2026-11-30"), sleepMinutes: 412, dataOrigins: ["com.sec.android.app.shealth"] }]);
      expect(phone.calls.slice(before).map((c: CallMessage) => c.tool)).toEqual(["get_daily_summaries"]);
    });
  });
});
