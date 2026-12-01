import { createHash, randomBytes } from "node:crypto";
import type { Response } from "express";
import type { OAuthClientInformationFull } from "@modelcontextprotocol/sdk/shared/auth.js";
import type { AuthorizationParams } from "@modelcontextprotocol/sdk/server/auth/provider.js";
import { RelayOAuthProvider, type ProviderOptions } from "../../src/auth/provider.js";
import { AuthStore } from "../../src/auth/store.js";

export const PASSWORD = "correct horse battery";
export const ISSUER = new URL("https://relay.example.com/");
export const RESOURCE = new URL("https://relay.example.com/mcp");
export const REDIRECT = "http://localhost:9999/callback";

export const sha256 = (s: string) => createHash("sha256").update(s).digest("hex");

export function client(overrides: Partial<OAuthClientInformationFull> = {}): OAuthClientInformationFull {
  return {
    client_id: `client-${randomBytes(6).toString("hex")}`,
    client_name: "Claude",
    redirect_uris: [REDIRECT],
    token_endpoint_auth_method: "none",
    // Recent, so AuthStore.prune() treats it as a fresh registration.
    client_id_issued_at: Math.floor(Date.now() / 1000),
    ...overrides,
  };
}

export async function provider(overrides: Partial<ProviderOptions> = {}) {
  const store = overrides.store ?? (await AuthStore.open(undefined));
  const p = new RelayOAuthProvider({
    store,
    issuer: ISSUER,
    resource: RESOURCE,
    adminPassword: PASSWORD,
    signingKey: new Uint8Array(randomBytes(32)),
    redirectHosts: ["claude.ai"],
    ...overrides,
  });
  return { p, store };
}

/** Minimal stand-in for the chainable subset of express.Response that authorize() uses. */
export function fakeResponse() {
  const r = {
    statusCode: 0,
    headers: {} as Record<string, string>,
    contentType: "",
    body: "",
    status(code: number) {
      r.statusCode = code;
      return r;
    },
    set(h: Record<string, string>) {
      Object.assign(r.headers, h);
      return r;
    },
    type(t: string) {
      r.contentType = t;
      return r;
    },
    send(b: string) {
      r.body = b;
      return r;
    },
  };
  return r;
}

export const requestIdOf = (html: string) => /name="request_id" value="([^"]+)"/.exec(html)![1];

/** Runs authorize() and returns the consent-page request id plus the rendered response. */
export async function startLogin(p: RelayOAuthProvider, c: OAuthClientInformationFull, params: Partial<AuthorizationParams> = {}) {
  const res = fakeResponse();
  await p.authorize(c, { codeChallenge: "challenge-abc", redirectUri: c.redirect_uris[0], ...params }, res as unknown as Response);
  return { requestId: requestIdOf(res.body), res };
}

/** Full login: returns the authorization code from the redirect. */
export async function login(p: RelayOAuthProvider, c: OAuthClientInformationFull, params: Partial<AuthorizationParams> = {}) {
  const { requestId } = await startLogin(p, c, params);
  const out = await p.completeLogin({ requestId, password: PASSWORD, decision: "allow", ip: "203.0.113.1" });
  if (out.kind !== "redirect") throw new Error(`login failed: ${out.kind}`);
  return new URL(out.url).searchParams.get("code")!;
}

/** Login + code exchange; returns the issued tokens. */
export async function tokens(p: RelayOAuthProvider, c: OAuthClientInformationFull) {
  const code = await login(p, c);
  return p.exchangeAuthorizationCode(c, code, undefined, c.redirect_uris[0]);
}
