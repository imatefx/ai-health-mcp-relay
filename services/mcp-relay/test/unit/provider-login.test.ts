import type { Response } from "express";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { InvalidScopeError, InvalidTargetError } from "@modelcontextprotocol/sdk/server/auth/errors.js";
import type { RelayOAuthProvider } from "../../src/auth/provider.js";
import { client, fakeResponse, PASSWORD, provider, RESOURCE, startLogin } from "./fixtures.js";

const T0 = new Date("2026-06-01T00:00:00Z");
const MIN = 60_000;

beforeEach(() => {
  // Only Date is faked: scrypt runs on the libuv threadpool and must keep resolving normally.
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(T0);
});
afterEach(() => vi.useRealTimers());

const wrong = (p: RelayOAuthProvider, requestId: string, ip: string) => p.completeLogin({ requestId, password: "nope", decision: "allow", ip });
const right = (p: RelayOAuthProvider, requestId: string, ip: string) => p.completeLogin({ requestId, password: PASSWORD, decision: "allow", ip });

/** Burns `n` wrong-password attempts from `ip`, opening a fresh consent request every 4 (below the per-request cap of 5). */
async function burn(p: RelayOAuthProvider, ip: string, n: number) {
  const c = client();
  for (let done = 0; done < n; ) {
    const { requestId } = await startLogin(p, c);
    for (let i = 0; i < 4 && done < n; i++, done++) expect((await wrong(p, requestId, ip)).kind).toBe("retry");
  }
}

describe("authorize (consent page)", () => {
  it("renders an escaped, non-cacheable, non-frameable consent page", async () => {
    const { p } = await provider();
    const c = client({ client_name: "O'Brien (dev)", redirect_uris: ["http://localhost:8080/cb/<x>"] });
    const { res } = await startLogin(p, c);
    expect(res.statusCode).toBe(200);
    expect(res.contentType).toBe("html");
    expect(res.headers["Cache-Control"]).toBe("no-store");
    expect(res.headers["X-Frame-Options"]).toBe("DENY");
    expect(res.headers["Content-Security-Policy"]).toContain("frame-ancestors 'none'");
    expect(res.headers["Content-Security-Policy"]).toContain("default-src 'none'");
    expect(res.body).toContain("<b>O&#39;Brien (dev)</b>");
    expect(res.body).not.toContain("O'Brien");
    // URL parsing percent-encodes the path; the page shows host prominently.
    expect(res.body).toContain("http://<b>localhost:8080</b>/cb/%3Cx%3E");
  });

  it("labels a client with no name as unnamed", async () => {
    const { p } = await provider();
    const { res } = await startLogin(p, client({ client_name: undefined }));
    expect(res.body).toContain("<b>Unnamed client</b>");
  });

  it("issues a distinct request id per authorization", async () => {
    const { p } = await provider();
    const c = client();
    const a = await startLogin(p, c);
    const b = await startLogin(p, c);
    expect(a.requestId).not.toBe(b.requestId);
    expect(a.requestId).toMatch(/^[A-Za-z0-9_-]{43}$/);
  });

  it("rejects a foreign resource indicator and unknown scopes before rendering", async () => {
    const { p } = await provider();
    const c = client();
    const res = fakeResponse();
    const base = { codeChallenge: "x", redirectUri: c.redirect_uris[0] };
    await expect(p.authorize(c, { ...base, resource: new URL("https://other.example/mcp") }, res as unknown as Response)).rejects.toBeInstanceOf(
      InvalidTargetError,
    );
    await expect(p.authorize(c, { ...base, scopes: ["health:read", "health:write"] }, res as unknown as Response)).rejects.toBeInstanceOf(
      InvalidScopeError,
    );
    expect(res.body).toBe("");
    await expect(p.authorize(c, { ...base, resource: new URL(RESOURCE.href), scopes: ["health:read"] }, res as unknown as Response)).resolves.toBeUndefined();
  });
});

describe("completeLogin", () => {
  it("redirects with a code and the original state on the right password", async () => {
    const { p } = await provider();
    const c = client({ redirect_uris: ["http://localhost:9999/cb?keep=1"] });
    const { requestId } = await startLogin(p, c, { state: "s t&ate" });
    const out = await right(p, requestId, "203.0.113.9");
    expect(out.kind).toBe("redirect");
    const url = new URL((out as { url: string }).url);
    expect(url.origin + url.pathname).toBe("http://localhost:9999/cb");
    expect(url.searchParams.get("keep")).toBe("1");
    expect(url.searchParams.get("state")).toBe("s t&ate");
    expect(url.searchParams.get("code")).toMatch(/^[A-Za-z0-9_-]{43}$/);
    // The request is single use.
    expect(await right(p, requestId, "203.0.113.9")).toEqual({ kind: "expired" });
  });

  it("omits state when the client sent none", async () => {
    const { p } = await provider();
    const { requestId } = await startLogin(p, client());
    const out = (await right(p, requestId, "203.0.113.9")) as { url: string };
    expect(new URL(out.url).searchParams.has("state")).toBe(false);
  });

  it("deny redirects with access_denied + state, without checking the password, and consumes the request", async () => {
    const { p } = await provider();
    const { requestId } = await startLogin(p, client(), { state: "xyz" });
    const out = await p.completeLogin({ requestId, password: "", decision: "deny", ip: "203.0.113.9" });
    expect(out.kind).toBe("redirect");
    const url = new URL((out as { url: string }).url);
    expect(url.searchParams.get("error")).toBe("access_denied");
    expect(url.searchParams.get("error_description")).toBe("The user denied access");
    expect(url.searchParams.get("state")).toBe("xyz");
    expect(url.searchParams.has("code")).toBe(false);
    expect(await right(p, requestId, "203.0.113.9")).toEqual({ kind: "expired" });
  });

  it("reports an unknown request id as expired", async () => {
    const { p } = await provider();
    expect(await right(p, "no-such-request", "203.0.113.9")).toEqual({ kind: "expired" });
  });

  it("expires a consent request after 10 minutes", async () => {
    const { p } = await provider();
    const c = client();
    const a = await startLogin(p, c);
    const b = await startLogin(p, c);
    vi.setSystemTime(T0.getTime() + 10 * MIN);
    expect((await right(p, a.requestId, "203.0.113.9")).kind).toBe("redirect");
    vi.setSystemTime(T0.getTime() + 10 * MIN + 1);
    expect(await right(p, b.requestId, "203.0.113.9")).toEqual({ kind: "expired" });
  });

  it("re-renders the same request with a 401 and an escaped error on a wrong password", async () => {
    const { p } = await provider();
    const { requestId } = await startLogin(p, client());
    const out = await wrong(p, requestId, "203.0.113.9");
    expect(out.kind).toBe("retry");
    const r = out as { status: number; html: string };
    expect(r.status).toBe(401);
    expect(r.html).toContain('role="alert">Wrong password.</p>');
    expect(r.html).toContain(`name="request_id" value="${requestId}"`);
    // The request is still usable after a single failure.
    expect((await right(p, requestId, "203.0.113.9")).kind).toBe("redirect");
  });

  it("treats a missing password as wrong", async () => {
    const { p } = await provider();
    const { requestId } = await startLogin(p, client());
    const out = await p.completeLogin({ requestId, password: undefined as unknown as string, decision: "allow", ip: "203.0.113.9" });
    expect(out).toMatchObject({ kind: "retry", status: 401 });
  });

  it("discards a consent request on its 5th wrong password", async () => {
    const { p } = await provider();
    const { requestId } = await startLogin(p, client());
    for (let i = 0; i < 4; i++) expect(await wrong(p, requestId, "203.0.113.9")).toMatchObject({ kind: "retry", status: 401 });
    expect(await wrong(p, requestId, "203.0.113.9")).toEqual({ kind: "expired" });
    // Even the right password can no longer use it.
    expect(await right(p, requestId, "203.0.113.9")).toEqual({ kind: "expired" });
  });

  it("locks out a network after 10 wrong passwords, even with the right one, for 15 minutes", async () => {
    const { p } = await provider();
    const c = client();
    await burn(p, "198.51.100.7", 10);
    const { requestId } = await startLogin(p, c);
    const locked = await right(p, requestId, "198.51.100.7");
    expect(locked).toMatchObject({ kind: "retry", status: 429 });
    expect((locked as { html: string }).html).toContain("Too many failed attempts");
    // Another network is unaffected.
    expect((await right(p, requestId, "198.51.100.8")).kind).toBe("redirect");
    // The window is anchored at the first failure: still locked at 15 min, released just after.
    vi.setSystemTime(T0.getTime() + 15 * MIN);
    const again = await startLogin(p, c);
    expect(await right(p, again.requestId, "198.51.100.7")).toMatchObject({ kind: "retry", status: 429 });
    vi.setSystemTime(T0.getTime() + 15 * MIN + 1);
    expect((await right(p, again.requestId, "198.51.100.7")).kind).toBe("redirect");
  });

  it("allows 9 failures from a network, and a success resets its counter", async () => {
    const { p } = await provider();
    const c = client();
    await burn(p, "198.51.100.7", 9);
    const ok = await startLogin(p, c);
    expect((await right(p, ok.requestId, "198.51.100.7")).kind).toBe("redirect");
    await burn(p, "198.51.100.7", 9);
    const ok2 = await startLogin(p, c);
    expect((await right(p, ok2.requestId, "198.51.100.7")).kind).toBe("redirect");
  });

  it("groups IPv6 clients by /64 (compressed forms included)", async () => {
    const { p } = await provider();
    const c = client();
    await burn(p, "2001:db8:1:2::1", 5);
    await burn(p, "2001:db8:1:2:aaaa:bbbb:cccc:dddd", 5);
    const { requestId } = await startLogin(p, c);
    expect(await right(p, requestId, "2001:db8:1:2::ffff")).toMatchObject({ kind: "retry", status: 429 });
    // A neighbouring /64 is a different network.
    expect((await right(p, requestId, "2001:db8:1:3::1")).kind).toBe("redirect");
  });

  it("expands '::' in the network prefix so 2001:db8::x and 2001:db8:0:0:y share a /64", async () => {
    const { p } = await provider();
    await burn(p, "2001:db8::1", 10);
    const { requestId } = await startLogin(p, client());
    expect(await right(p, requestId, "2001:db8:0:0:1:2:3:4")).toMatchObject({ kind: "retry", status: 429 });
  });

  it("counts IPv4-mapped IPv6 addresses against the plain IPv4 address", async () => {
    const { p } = await provider();
    await burn(p, "::ffff:192.0.2.44", 5);
    await burn(p, "192.0.2.44", 5);
    const { requestId } = await startLogin(p, client());
    expect(await right(p, requestId, "::FFFF:192.0.2.44")).toMatchObject({ kind: "retry", status: 429 });
    expect(await right(p, requestId, "192.0.2.44")).toMatchObject({ kind: "retry", status: 429 });
    expect((await right(p, requestId, "192.0.2.45")).kind).toBe("redirect");
  });

  it("disables sign-in globally after 50 failures across networks, until the window passes", async () => {
    const { p } = await provider();
    // 5 networks x 10 failures = 50, spread out so no single network is the trigger on a fresh IP.
    for (let n = 0; n < 5; n++) await burn(p, `198.51.100.${n + 1}`, 10);
    const { requestId } = await startLogin(p, client());
    const out = await right(p, requestId, "203.0.113.200");
    expect(out).toMatchObject({ kind: "retry", status: 429 });
    expect((out as { html: string }).html).toContain("temporarily disabled");
    vi.setSystemTime(T0.getTime() + 15 * MIN + 1);
    const fresh = await startLogin(p, client());
    expect((await right(p, fresh.requestId, "203.0.113.200")).kind).toBe("redirect");
  }, 30_000);

  it("is not globally locked at 49 failures", async () => {
    const { p } = await provider();
    for (let n = 0; n < 4; n++) await burn(p, `198.51.100.${n + 1}`, 10);
    await burn(p, "198.51.100.99", 9);
    const { requestId } = await startLogin(p, client());
    expect((await right(p, requestId, "203.0.113.200")).kind).toBe("redirect");
  }, 30_000);
});
