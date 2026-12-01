import { randomBytes } from "node:crypto";
import { decodeJwt, decodeProtectedHeader, SignJWT } from "jose";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { InvalidGrantError, InvalidScopeError, InvalidTargetError, InvalidTokenError } from "@modelcontextprotocol/sdk/server/auth/errors.js";
import { SCOPE } from "../../src/auth/provider.js";
import { AuthStore } from "../../src/auth/store.js";
import { client, ISSUER, login, PASSWORD, provider, RESOURCE, sha256, tokens } from "./fixtures.js";

const T0 = new Date("2026-06-01T00:00:00Z");
const T0_S = T0.getTime() / 1000;

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(T0);
});
afterEach(() => vi.useRealTimers());

describe("authorization codes", () => {
  it("exposes the PKCE challenge only to the client the code was issued to", async () => {
    const { p } = await provider();
    const c = client();
    const code = await login(p, c, { codeChallenge: "the-challenge" });
    expect(await p.challengeForAuthorizationCode(c, code)).toBe("the-challenge");
    await expect(p.challengeForAuthorizationCode(client(), code)).rejects.toBeInstanceOf(InvalidGrantError);
    await expect(p.challengeForAuthorizationCode(c, "unknown")).rejects.toBeInstanceOf(InvalidGrantError);
  });

  it("is single use", async () => {
    const { p } = await provider();
    const c = client();
    const code = await login(p, c);
    await expect(p.exchangeAuthorizationCode(c, code, undefined, c.redirect_uris[0])).resolves.toHaveProperty("access_token");
    await expect(p.exchangeAuthorizationCode(c, code, undefined, c.redirect_uris[0])).rejects.toBeInstanceOf(InvalidGrantError);
  });

  it("rejects another client's code without consuming it", async () => {
    const { p } = await provider();
    const c = client();
    const code = await login(p, c);
    await expect(p.exchangeAuthorizationCode(client(), code)).rejects.toBeInstanceOf(InvalidGrantError);
    await expect(p.exchangeAuthorizationCode(c, code)).resolves.toHaveProperty("access_token");
  });

  it("expires 5 minutes after issue", async () => {
    const { p } = await provider();
    const c = client();
    const a = await login(p, c);
    const b = await login(p, c);
    vi.setSystemTime(T0.getTime() + 5 * 60_000);
    await expect(p.exchangeAuthorizationCode(c, a)).resolves.toHaveProperty("access_token");
    vi.setSystemTime(T0.getTime() + 5 * 60_000 + 1);
    await expect(p.exchangeAuthorizationCode(c, b)).rejects.toThrow(/Invalid or expired authorization code/);
  });

  it("rejects a redirect_uri that differs from the authorization request, and burns the code", async () => {
    const { p } = await provider();
    const c = client({ redirect_uris: ["http://localhost:1/a", "http://localhost:1/b"] });
    const code = await login(p, c, { redirectUri: "http://localhost:1/a" });
    await expect(p.exchangeAuthorizationCode(c, code, undefined, "http://localhost:1/b")).rejects.toThrow(/redirect_uri does not match/);
    await expect(p.exchangeAuthorizationCode(c, code, undefined, "http://localhost:1/a")).rejects.toBeInstanceOf(InvalidGrantError);
  });

  it("rejects a foreign resource indicator and accepts the relay's own", async () => {
    const { p } = await provider();
    const c = client();
    await expect(p.exchangeAuthorizationCode(c, await login(p, c), undefined, undefined, new URL("https://other.example/mcp"))).rejects.toBeInstanceOf(
      InvalidTargetError,
    );
    await expect(p.exchangeAuthorizationCode(c, await login(p, c), undefined, undefined, new URL(RESOURCE.href))).resolves.toHaveProperty("access_token");
  });

  it("issues a bearer JWT bound to issuer, audience, client, scope and a hashed-at-rest refresh token", async () => {
    const { p, store } = await provider();
    const c = client();
    const t = await tokens(p, c);
    expect(t).toMatchObject({ token_type: "Bearer", expires_in: 3600, scope: SCOPE });
    expect(decodeProtectedHeader(t.access_token)).toEqual({ alg: "HS256", typ: "at+jwt" });
    const claims = decodeJwt(t.access_token);
    expect(claims).toMatchObject({ iss: ISSUER.href, aud: RESOURCE.href, sub: "owner", client_id: c.client_id, scope: SCOPE, iat: T0_S, exp: T0_S + 3600 });
    const record = store.getRefreshToken(sha256(t.refresh_token!));
    expect(record).toMatchObject({ clientId: c.client_id, scopes: [SCOPE], expiresAt: T0_S + 60 * 24 * 3600 });
    expect(store.getRefreshToken(t.refresh_token!)).toBeUndefined();
  });
});

describe("verifyAccessToken", () => {
  it("accepts its own token and reports client, scopes, expiry and resource", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    expect(await p.verifyAccessToken(t.access_token)).toEqual({
      token: t.access_token,
      clientId: c.client_id,
      scopes: [SCOPE],
      expiresAt: T0_S + 3600,
      resource: RESOURCE,
    });
  });

  it("rejects a token after it expires", async () => {
    const { p } = await provider();
    const t = await tokens(p, client());
    vi.setSystemTime(T0.getTime() + 3600_000 - 1000);
    await expect(p.verifyAccessToken(t.access_token)).resolves.toBeTruthy();
    vi.setSystemTime(T0.getTime() + 3601_000);
    await expect(p.verifyAccessToken(t.access_token)).rejects.toBeInstanceOf(InvalidTokenError);
  });

  it("rejects tokens minted for another audience or issuer with the same key", async () => {
    const key = new Uint8Array(randomBytes(32));
    const { p } = await provider({ signingKey: key });
    const { p: otherAud } = await provider({ signingKey: key, resource: new URL("https://relay.example.com/other") });
    const { p: otherIss } = await provider({ signingKey: key, issuer: new URL("https://evil.example/") });
    // Positive control: the same key and settings verify, so the rejections below are about aud/iss.
    await expect(p.verifyAccessToken((await tokens(p, client())).access_token)).resolves.toBeTruthy();
    await expect(p.verifyAccessToken((await tokens(otherAud, client())).access_token)).rejects.toBeInstanceOf(InvalidTokenError);
    await expect(p.verifyAccessToken((await tokens(otherIss, client())).access_token)).rejects.toBeInstanceOf(InvalidTokenError);
  });

  it("rejects a token signed with a different key", async () => {
    const { p } = await provider();
    const { p: other } = await provider();
    await expect(p.verifyAccessToken((await tokens(other, client())).access_token)).rejects.toThrow(/Invalid or expired access token/);
  });

  it("rejects every token once the admin password changes (same key)", async () => {
    const key = new Uint8Array(randomBytes(32));
    const { p: before } = await provider({ signingKey: key });
    const { p: after } = await provider({ signingKey: key, adminPassword: "a brand new password" });
    const { p: restarted } = await provider({ signingKey: key });
    const t = await tokens(before, client());
    await expect(after.verifyAccessToken(t.access_token)).rejects.toBeInstanceOf(InvalidTokenError);
    // A restart with the same password and key keeps tokens valid (epoch is deterministic).
    await expect(restarted.verifyAccessToken(t.access_token)).resolves.toBeTruthy();
  });

  it("rejects a correctly signed token without the at+jwt type or with the wrong epoch claim", async () => {
    const key = new Uint8Array(randomBytes(32));
    const { p } = await provider({ signingKey: key });
    const good = decodeJwt((await tokens(p, client())).access_token);
    const sign = (header: { alg: string; typ?: string }, claims: Record<string, unknown>) =>
      new SignJWT(claims).setProtectedHeader(header).setIssuer(ISSUER.href).setAudience(RESOURCE.href).setIssuedAt().setExpirationTime("1h").sign(key);
    await expect(p.verifyAccessToken(await sign({ alg: "HS256", typ: "JWT" }, { ep: good.ep, scope: SCOPE }))).rejects.toBeInstanceOf(InvalidTokenError);
    await expect(p.verifyAccessToken(await sign({ alg: "HS256", typ: "at+jwt" }, { ep: "forged", scope: SCOPE }))).rejects.toBeInstanceOf(InvalidTokenError);
    // Positive control: the same construction with the real epoch passes, so the rejections above are about typ/ep.
    const ok = await p.verifyAccessToken(await sign({ alg: "HS256", typ: "at+jwt" }, { ep: good.ep, scope: SCOPE, client_id: "c" }));
    expect(ok.clientId).toBe("c");
  });

  it("rejects garbage", async () => {
    const { p } = await provider();
    await expect(p.verifyAccessToken("not.a.jwt")).rejects.toBeInstanceOf(InvalidTokenError);
    await expect(p.verifyAccessToken("")).rejects.toBeInstanceOf(InvalidTokenError);
  });

  it("accepts the static token with a rolling expiry, and nothing similar", async () => {
    const staticToken = "static-mcp-token-0123456789ab";
    const { p } = await provider({ staticToken });
    expect(await p.verifyAccessToken(staticToken)).toEqual({
      token: staticToken,
      clientId: "static-token",
      scopes: [SCOPE],
      resource: RESOURCE,
      expiresAt: T0_S + 3600,
    });
    await expect(p.verifyAccessToken(`${staticToken.slice(0, -1)}X`)).rejects.toBeInstanceOf(InvalidTokenError);
    await expect(p.verifyAccessToken(staticToken.slice(0, -1))).rejects.toBeInstanceOf(InvalidTokenError);
    await expect(p.verifyAccessToken(`${staticToken}x`)).rejects.toBeInstanceOf(InvalidTokenError);
  });

  it("has no static token unless configured", async () => {
    const { p } = await provider();
    await expect(p.verifyAccessToken("static-mcp-token-0123456789ab")).rejects.toBeInstanceOf(InvalidTokenError);
  });
});

describe("refresh tokens", () => {
  it("rotates: the new pair works and the old refresh token is spent", async () => {
    const { p, store } = await provider();
    const c = client();
    const t1 = await tokens(p, c);
    const t2 = await p.exchangeRefreshToken(c, t1.refresh_token!);
    expect(t2.refresh_token).not.toBe(t1.refresh_token);
    expect(t2.access_token).not.toBe(t1.access_token);
    await expect(p.verifyAccessToken(t2.access_token)).resolves.toMatchObject({ clientId: c.client_id });
    expect(store.getRefreshToken(sha256(t1.refresh_token!))).toBeUndefined();
    // Same family is carried forward.
    expect(store.spentFamily(sha256(t1.refresh_token!))).toBe(store.getRefreshToken(sha256(t2.refresh_token!))!.familyId);
    await expect(p.exchangeRefreshToken(c, t2.refresh_token!)).resolves.toHaveProperty("access_token");
  });

  it("renews the refresh token lifetime on every rotation", async () => {
    const { p, store } = await provider();
    const c = client();
    const t1 = await tokens(p, c);
    vi.setSystemTime(T0.getTime() + 30 * 86_400_000);
    const t2 = await p.exchangeRefreshToken(c, t1.refresh_token!);
    expect(store.getRefreshToken(sha256(t2.refresh_token!))!.expiresAt).toBe(T0_S + 90 * 86_400);
  });

  it("rejects an expired refresh token", async () => {
    const { p } = await provider();
    const c = client();
    const t1 = await tokens(p, c);
    vi.setSystemTime(T0.getTime() + 60 * 86_400_000 + 1000);
    await expect(p.exchangeRefreshToken(c, t1.refresh_token!)).rejects.toBeInstanceOf(InvalidGrantError);
  });

  it("revokes the whole family when a spent token is replayed, leaving other families alone", async () => {
    const { p } = await provider();
    const c = client();
    const t1 = await tokens(p, c);
    const other = await tokens(p, c);
    const t2 = await p.exchangeRefreshToken(c, t1.refresh_token!);
    await expect(p.exchangeRefreshToken(c, t1.refresh_token!)).rejects.toThrow(/Invalid or expired refresh token/);
    // The legitimate holder's successor is now dead too.
    await expect(p.exchangeRefreshToken(c, t2.refresh_token!)).rejects.toBeInstanceOf(InvalidGrantError);
    await expect(p.exchangeRefreshToken(c, other.refresh_token!)).resolves.toHaveProperty("access_token");
  });

  it("rejects an unknown refresh token without revoking anything", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await expect(p.exchangeRefreshToken(c, "never-issued")).rejects.toBeInstanceOf(InvalidGrantError);
    await expect(p.exchangeRefreshToken(c, t.refresh_token!)).resolves.toHaveProperty("access_token");
  });

  it("rejects use by another client without consuming the token", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await expect(p.exchangeRefreshToken(client(), t.refresh_token!)).rejects.toBeInstanceOf(InvalidGrantError);
    await expect(p.exchangeRefreshToken(c, t.refresh_token!)).resolves.toHaveProperty("access_token");
  });

  it("rejects refresh tokens issued before an admin password change", async () => {
    const key = new Uint8Array(randomBytes(32));
    const store = await AuthStore.open(undefined);
    const { p: before } = await provider({ signingKey: key, store });
    const { p: after } = await provider({ signingKey: key, store, adminPassword: "a brand new password" });
    const c = client();
    const t = await tokens(before, c);
    await expect(after.exchangeRefreshToken(c, t.refresh_token!)).rejects.toBeInstanceOf(InvalidGrantError);
    expect(PASSWORD).not.toBe("a brand new password");
  });

  it("rejects a foreign resource indicator", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await expect(p.exchangeRefreshToken(c, t.refresh_token!, undefined, new URL("https://other.example/mcp"))).rejects.toBeInstanceOf(InvalidTargetError);
    await expect(p.exchangeRefreshToken(c, t.refresh_token!, undefined, new URL(RESOURCE.href))).resolves.toHaveProperty("access_token");
  });

  it("refuses to widen scopes", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await expect(p.exchangeRefreshToken(c, t.refresh_token!, [SCOPE, "health:write"])).rejects.toBeInstanceOf(InvalidScopeError);
    // The failed attempt did not rotate the token.
    await expect(p.exchangeRefreshToken(c, t.refresh_token!, [SCOPE])).resolves.toMatchObject({ scope: SCOPE });
  });

  it("narrows scopes when asked, and the narrowed grant sticks", async () => {
    const { p, store } = await provider();
    const c = client();
    const t = await tokens(p, c);
    // Only one scope exists today, so plant a wider grant in the store to exercise narrowing.
    const rec = store.getRefreshToken(sha256(t.refresh_token!))!;
    const wide = "wide-refresh-token";
    await store.putRefreshToken(sha256(wide), { ...rec, scopes: [SCOPE, "health:extra"] });
    const narrowed = await p.exchangeRefreshToken(c, wide, [SCOPE]);
    expect(narrowed.scope).toBe(SCOPE);
    expect(decodeJwt(narrowed.access_token).scope).toBe(SCOPE);
    expect(store.getRefreshToken(sha256(narrowed.refresh_token!))!.scopes).toEqual([SCOPE]);
    await expect(p.exchangeRefreshToken(c, narrowed.refresh_token!, ["health:extra"])).rejects.toBeInstanceOf(InvalidScopeError);
    // With no scopes requested the original grant carries over.
    const kept = await p.exchangeRefreshToken(c, t.refresh_token!);
    expect(kept.scope).toBe(SCOPE);
  });
});

describe("revokeToken", () => {
  it("deletes the caller's own refresh token", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await p.revokeToken(c, { token: t.refresh_token! });
    await expect(p.exchangeRefreshToken(c, t.refresh_token!)).rejects.toBeInstanceOf(InvalidGrantError);
  });

  it("ignores another client's token and unknown tokens", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await expect(p.revokeToken(client(), { token: t.refresh_token! })).resolves.toBeUndefined();
    await expect(p.revokeToken(c, { token: "unknown" })).resolves.toBeUndefined();
    await expect(p.exchangeRefreshToken(c, t.refresh_token!)).resolves.toHaveProperty("access_token");
  });

  it("does not affect access tokens (they expire on their own)", async () => {
    const { p } = await provider();
    const c = client();
    const t = await tokens(p, c);
    await p.revokeToken(c, { token: t.access_token });
    await expect(p.verifyAccessToken(t.access_token)).resolves.toBeTruthy();
  });
});
