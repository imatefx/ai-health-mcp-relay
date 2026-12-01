import { createHash, randomBytes } from "node:crypto";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { connectPhone, mcpClient, PASSWORD, startRelay, textOf } from "./helpers.js";

let r: Awaited<ReturnType<typeof startRelay>>;
const REDIRECT = "http://localhost:9999/callback";

beforeAll(async () => {
  r = await startRelay();
  const phone = await connectPhone(r.base);
  await phone.welcomed;
});
afterAll(() => r.stop());

const pkce = () => {
  const verifier = randomBytes(32).toString("base64url");
  return { verifier, challenge: createHash("sha256").update(verifier).digest("base64url") };
};

async function register() {
  const res = await fetch(`${r.base}/register`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ client_name: "Claude", redirect_uris: [REDIRECT], token_endpoint_auth_method: "none", grant_types: ["authorization_code", "refresh_token"], response_types: ["code"] }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as { client_id: string };
}

async function startAuthorize(clientId: string, challenge: string) {
  const url = new URL(`${r.base}/authorize`);
  Object.entries({
    response_type: "code",
    client_id: clientId,
    redirect_uri: REDIRECT,
    code_challenge: challenge,
    code_challenge_method: "S256",
    state: "xyz",
    scope: "health:read",
    resource: `${r.base}/mcp`,
  }).forEach(([k, v]) => url.searchParams.set(k, v));
  const res = await fetch(url, { redirect: "manual" });
  expect(res.status).toBe(200);
  const html = await res.text();
  expect(html).toContain("Claude");
  return /name="request_id" value="([^"]+)"/.exec(html)![1];
}

const login = (requestId: string, password: string, decision = "allow") =>
  fetch(`${r.base}/oauth/login`, {
    method: "POST",
    redirect: "manual",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ request_id: requestId, password, decision }),
  });

const tokenRequest = (params: Record<string, string>) =>
  fetch(`${r.base}/token`, { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" }, body: new URLSearchParams(params) });

describe("client registration", () => {
  it("only accepts allow-listed redirect hosts and sane client names", async () => {
    const reg = (body: Record<string, unknown>) =>
      fetch(`${r.base}/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ token_endpoint_auth_method: "none", ...body }) });
    expect((await reg({ client_name: "Claude", redirect_uris: ["https://claude.ai/api/mcp/auth_callback"] })).status).toBe(201);
    expect((await reg({ client_name: "Claude Code", redirect_uris: ["http://127.0.0.1:53682/callback"] })).status).toBe(201);
    const evil = await reg({ client_name: "Claude", redirect_uris: ["https://claude.ai.evil.example/api/mcp/auth_callback"] });
    expect(evil.status).toBe(400);
    expect(await evil.text()).toContain("not allowed");
    expect((await reg({ client_name: "Claude", redirect_uris: ["http://claude.ai/cb"] })).status).toBe(400);
    expect((await reg({ client_name: "x".repeat(200), redirect_uris: [REDIRECT] })).status).toBe(400);
    expect((await reg({ client_name: "Claude</b> (trusted)", redirect_uris: [REDIRECT] })).status).toBe(400);
  });

  it("shows the full redirect URI on the consent page", async () => {
    const { client_id } = await register();
    const url = new URL(`${r.base}/authorize`);
    Object.entries({ response_type: "code", client_id, redirect_uri: REDIRECT, code_challenge: pkce().challenge, code_challenge_method: "S256" }).forEach(([k, v]) => url.searchParams.set(k, v));
    const html = await (await fetch(url)).text();
    expect(html).toContain("<b>localhost:9999</b>/callback");
  });
});

describe("OAuth discovery", () => {
  it("challenges unauthenticated MCP requests with resource metadata", async () => {
    const res = await fetch(`${r.base}/mcp`, { method: "POST", headers: { "content-type": "application/json" }, body: "{}" });
    expect(res.status).toBe(401);
    expect(res.headers.get("www-authenticate")).toContain(`resource_metadata="${r.base}/.well-known/oauth-protected-resource/mcp"`);
  });

  it("serves protected-resource and authorization-server metadata", async () => {
    const prm = await (await fetch(`${r.base}/.well-known/oauth-protected-resource/mcp`)).json();
    expect(prm).toMatchObject({ resource: `${r.base}/mcp`, authorization_servers: [`${r.base}/`], scopes_supported: ["health:read"] });
    const as = await (await fetch(`${r.base}/.well-known/oauth-authorization-server`)).json();
    expect(as).toMatchObject({ registration_endpoint: `${r.base}/register`, code_challenge_methods_supported: ["S256"] });
  });
});

async function fullFlow(base: string) {
  const reg = await fetch(`${base}/register`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ client_name: "Claude", redirect_uris: [REDIRECT], token_endpoint_auth_method: "none" }),
  });
  const { client_id } = (await reg.json()) as { client_id: string };
  const { verifier, challenge } = pkce();
  const url = new URL(`${base}/authorize`);
  Object.entries({ response_type: "code", client_id, redirect_uri: REDIRECT, code_challenge: challenge, code_challenge_method: "S256" }).forEach(([k, v]) => url.searchParams.set(k, v));
  const requestId = /name="request_id" value="([^"]+)"/.exec(await (await fetch(url)).text())![1];
  const loginRes = await fetch(`${base}/oauth/login`, {
    method: "POST",
    redirect: "manual",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ request_id: requestId, password: PASSWORD, decision: "allow" }),
  });
  const code = new URL(loginRes.headers.get("location")!).searchParams.get("code")!;
  const tok = await fetch(`${base}/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "authorization_code", client_id, code, code_verifier: verifier, redirect_uri: REDIRECT }),
  });
  return { client_id, ...((await tok.json()) as { access_token: string; refresh_token: string }) };
}

describe("token lifecycle", () => {
  it("revokes the whole token family when a rotated-away refresh token is replayed", async () => {
    const { client_id, refresh_token: rt1 } = await fullFlow(r.base);
    const rt2 = ((await (await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: rt1 })).json()) as { refresh_token: string }).refresh_token;
    // Attacker replays the stolen, already-rotated rt1 → rejected, and the legitimate rt2 dies too.
    expect((await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: rt1 })).status).toBe(400);
    expect((await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: rt2 })).status).toBe(400);
  });

  it("invalidates all tokens when ADMIN_PASSWORD changes", async () => {
    const dataDir = await mkdtemp(path.join(tmpdir(), "relay-oauth-"));
    const signingKey = new Uint8Array(randomBytes(32));
    const a = await startRelay({ dataDir, signingKey });
    const { client_id, access_token, refresh_token } = await fullFlow(a.base);
    await a.stop();
    const b = await startRelay({ dataDir, signingKey, adminPassword: "a brand new password" });
    try {
      const mcp = await fetch(`${b.base}/mcp`, { method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${access_token}` }, body: "{}" });
      expect(mcp.status).toBe(401); // also a different issuer/port here, so check refresh explicitly:
      const refresh = await fetch(`${b.base}/token`, {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({ grant_type: "refresh_token", client_id, refresh_token }),
      });
      expect(refresh.status).toBe(400);
    } finally {
      await b.stop();
      await rm(dataDir, { recursive: true, force: true });
    }
  });
});

describe("authorization code + PKCE flow", () => {
  it("issues tokens after the password consent and they work on /mcp", async () => {
    const { client_id } = await register();
    const { verifier, challenge } = pkce();
    const requestId = await startAuthorize(client_id, challenge);

    const bad = await login(requestId, "wrong password!!");
    expect(bad.status).toBe(401);
    expect(await bad.text()).toContain("Wrong password");

    const ok = await login(requestId, PASSWORD);
    expect(ok.status).toBe(302);
    const location = new URL(ok.headers.get("location")!);
    expect(location.origin + location.pathname).toBe(REDIRECT);
    expect(location.searchParams.get("state")).toBe("xyz");
    const code = location.searchParams.get("code")!;

    // Wrong verifier is rejected; the right one gets tokens; the code is single-use.
    expect((await tokenRequest({ grant_type: "authorization_code", client_id, code, code_verifier: pkce().verifier, redirect_uri: REDIRECT })).status).toBe(400);
    const tokRes = await tokenRequest({ grant_type: "authorization_code", client_id, code, code_verifier: verifier, redirect_uri: REDIRECT, resource: `${r.base}/mcp` });
    expect(tokRes.status).toBe(200);
    const tokens = (await tokRes.json()) as { access_token: string; refresh_token: string; expires_in: number; scope: string };
    expect(tokens).toMatchObject({ expires_in: 3600, scope: "health:read" });
    expect((await tokenRequest({ grant_type: "authorization_code", client_id, code, code_verifier: verifier, redirect_uri: REDIRECT })).status).toBe(400);

    const mcp = await mcpClient(r.base, tokens.access_token);
    const res = await mcp.callTool({ name: "get_daily_summaries", arguments: {} });
    expect(JSON.parse(textOf(res)).echo).toBe("get_daily_summaries");
    await mcp.close();

    // Refresh rotates: the new refresh token works, the old one is dead.
    const refreshed = await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: tokens.refresh_token });
    expect(refreshed.status).toBe(200);
    const next = (await refreshed.json()) as { refresh_token: string; access_token: string };
    expect(next.refresh_token).not.toBe(tokens.refresh_token);
    expect((await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: tokens.refresh_token })).status).toBe(400);

    // Revoking the refresh token kills it.
    await fetch(`${r.base}/revoke`, { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" }, body: new URLSearchParams({ client_id, token: next.refresh_token }) });
    expect((await tokenRequest({ grant_type: "refresh_token", client_id, refresh_token: next.refresh_token })).status).toBe(400);
  });

  it("redirects with access_denied when the user denies", async () => {
    const { client_id } = await register();
    const requestId = await startAuthorize(client_id, pkce().challenge);
    const res = await login(requestId, "", "deny");
    expect(res.status).toBe(302);
    const loc = new URL(res.headers.get("location")!);
    expect(loc.searchParams.get("error")).toBe("access_denied");
    expect(loc.searchParams.get("state")).toBe("xyz");
  });

  it("rejects forged, foreign-audience and garbage tokens", async () => {
    const res = await fetch(`${r.base}/mcp`, {
      method: "POST",
      headers: { "content-type": "application/json", accept: "application/json, text/event-stream", authorization: "Bearer eyJhbGciOiJub25lIn0.e30." },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list" }),
    });
    expect(res.status).toBe(401);
    const other = await startRelay(); // different signing key
    try {
      const { client_id } = await register();
      const { verifier, challenge } = pkce();
      const code = new URL((await login(await startAuthorize(client_id, challenge), PASSWORD)).headers.get("location")!).searchParams.get("code")!;
      const { access_token } = (await (await tokenRequest({ grant_type: "authorization_code", client_id, code, code_verifier: verifier, redirect_uri: REDIRECT })).json()) as { access_token: string };
      const cross = await fetch(`${other.base}/mcp`, { method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${access_token}` }, body: "{}" });
      expect(cross.status).toBe(401);
    } finally {
      await other.stop();
    }
  });

  it("discards a consent page after 5 wrong passwords, and locks the network out after 10", async () => {
    const { client_id } = await register();
    const first = await startAuthorize(client_id, pkce().challenge);
    for (let i = 0; i < 4; i++) expect((await login(first, `nope-${i}-xxxxxx`)).status).toBe(401);
    expect((await login(first, "nope-4-xxxxxx")).status).toBe(400); // request discarded
    expect((await login(first, PASSWORD)).status).toBe(400); // even with the right password

    const second = await startAuthorize(client_id, pkce().challenge);
    for (let i = 0; i < 4; i++) await login(second, `nope-b${i}-xxxxx`);
    const third = await startAuthorize(client_id, pkce().challenge);
    expect((await login(third, "nope-c-xxxxxxx")).status).toBe(401); // 10th failure from this network
    expect((await login(third, PASSWORD)).status).toBe(429);
  });
});
