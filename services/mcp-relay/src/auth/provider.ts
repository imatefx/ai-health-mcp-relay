import { createHash, createHmac, randomBytes, scrypt as scryptCb, timingSafeEqual } from "node:crypto";
import { promisify } from "node:util";
import type { Response } from "express";
import { jwtVerify, SignJWT } from "jose";
import type { AuthorizationParams, OAuthServerProvider } from "@modelcontextprotocol/sdk/server/auth/provider.js";
import type { OAuthRegisteredClientsStore } from "@modelcontextprotocol/sdk/server/auth/clients.js";
import type { AuthInfo } from "@modelcontextprotocol/sdk/server/auth/types.js";
import type { OAuthClientInformationFull, OAuthTokenRevocationRequest, OAuthTokens } from "@modelcontextprotocol/sdk/shared/auth.js";
import {
  InvalidClientMetadataError,
  InvalidGrantError,
  InvalidScopeError,
  InvalidTargetError,
  InvalidTokenError,
  TemporarilyUnavailableError,
} from "@modelcontextprotocol/sdk/server/auth/errors.js";
import type { AuthStore } from "./store.js";
import { loginPage } from "./pages.js";

const scrypt = promisify(scryptCb) as (pw: string, salt: Buffer, len: number) => Promise<Buffer>;

export const SCOPE = "health:read";

const ACCESS_TOKEN_TTL_S = 60 * 60; // 1 hour
const REFRESH_TOKEN_TTL_S = 60 * 60 * 24 * 60; // 60 days, rotated on every use
const AUTH_CODE_TTL_MS = 5 * 60_000;
const LOGIN_REQUEST_TTL_MS = 10 * 60_000;
const LOGIN_WINDOW_MS = 15 * 60_000;
/** Wrong passwords allowed per client network (/64 for IPv6) per window. */
const LOGIN_MAX_FAILURES_PER_IP = 10;
/** Wrong passwords allowed on one consent page before it is discarded. */
const LOGIN_MAX_FAILURES_PER_REQUEST = 5;
/** Wrong passwords allowed across all clients per window, bounding distributed guessing. */
const LOGIN_MAX_FAILURES_GLOBAL = 50;

const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "[::1]"]);
const CLIENT_NAME_RE = /^[\p{L}\p{N} ._()'-]{1,48}$/u;

interface PendingLogin {
  client: OAuthClientInformationFull;
  params: AuthorizationParams;
  expiresAt: number;
  failures: number;
}

interface AuthCode {
  clientId: string;
  codeChallenge: string;
  redirectUri: string;
  scopes: string[];
  expiresAt: number;
}

export type LoginOutcome =
  | { kind: "redirect"; url: string }
  | { kind: "retry"; html: string; status: number }
  | { kind: "expired" };

const sha256 = (s: string) => createHash("sha256").update(s).digest("hex");
const token = () => randomBytes(32).toString("base64url");

/** Rate-limit key: the /64 for IPv6 (one subscriber typically controls a whole /64), else the address. */
function networkKey(ip: string): string {
  const v4mapped = /^::ffff:(\d+\.\d+\.\d+\.\d+)$/i.exec(ip);
  if (v4mapped) return v4mapped[1];
  if (!ip.includes(":")) return ip;
  const [head] = ip.split("::");
  const groups = head.split(":").filter(Boolean);
  const tail = ip.includes("::") ? ip.split("::")[1].split(":").filter(Boolean) : [];
  const full = [...groups, ...Array(Math.max(0, 8 - groups.length - tail.length)).fill("0"), ...tail];
  return `${full.slice(0, 4).join(":")}::/64`;
}

export interface ProviderOptions {
  store: AuthStore;
  issuer: URL;
  /** The protected MCP endpoint; access tokens are audience-bound to it (RFC 8707). */
  resource: URL;
  adminPassword: string;
  signingKey: Uint8Array;
  /**
   * Hosts allowed in registered https redirect URIs (exact match). Loopback http redirects
   * (native clients such as Claude Code) are always allowed.
   */
  redirectHosts: string[];
  /** Custom URI schemes allowed for native clients, e.g. "cursor". */
  redirectSchemes?: string[];
  /** Optional long-lived static token, accepted alongside OAuth tokens (scripts, quick tests). */
  staticToken?: string;
}

/**
 * Single-user OAuth 2.1 authorization server for the relay. Allow-listed clients (Claude, other MCP
 * clients) register dynamically; the human authorizes them with the relay password on a consent page.
 * Access tokens are short-lived JWTs; refresh tokens are opaque, hashed at rest, rotated, and revoked
 * as a family on replay. Changing the admin password invalidates every issued token.
 */
export class RelayOAuthProvider implements OAuthServerProvider {
  private readonly pendingLogins = new Map<string, PendingLogin>();
  private readonly codes = new Map<string, AuthCode>();
  private readonly failures = new Map<string, { count: number; since: number }>();
  private globalFailures = { count: 0, since: Date.now() };
  private readonly passwordSalt = randomBytes(16);
  private passwordHash: Promise<Buffer>;
  /** Fingerprint of the admin password, bound into every token. */
  private readonly epoch: string;
  private readonly redirectHosts: Set<string>;
  private readonly redirectSchemes: Set<string>;

  constructor(private readonly opts: ProviderOptions) {
    this.passwordHash = scrypt(opts.adminPassword, this.passwordSalt, 32);
    this.epoch = createHmac("sha256", opts.signingKey).update(`password-epoch:${opts.adminPassword}`).digest("base64url").slice(0, 16);
    this.redirectHosts = new Set(opts.redirectHosts.map((h) => h.toLowerCase()));
    this.redirectSchemes = new Set((opts.redirectSchemes ?? []).map((s) => s.toLowerCase().replace(/:$/, "")));
  }

  private checkRedirectUri(raw: string): void {
    let url: URL;
    try {
      url = new URL(raw);
    } catch {
      throw new InvalidClientMetadataError(`Invalid redirect_uri: ${raw}`);
    }
    const scheme = url.protocol.replace(/:$/, "");
    const ok =
      (scheme === "http" && LOOPBACK_HOSTS.has(url.hostname)) ||
      (scheme === "https" && (LOOPBACK_HOSTS.has(url.hostname) || this.redirectHosts.has(url.hostname))) ||
      this.redirectSchemes.has(scheme);
    if (!ok) {
      throw new InvalidClientMetadataError(
        `redirect_uri ${url.protocol}//${url.host} is not allowed on this relay. The owner can allow it with OAUTH_REDIRECT_HOSTS.`,
      );
    }
  }

  get clientsStore(): OAuthRegisteredClientsStore {
    const store = this.opts.store;
    return {
      getClient: (id) => store.getClient(id),
      registerClient: async (client) => {
        const full = client as OAuthClientInformationFull; // SDK has already assigned client_id
        if (!full.redirect_uris?.length || full.redirect_uris.length > 5) throw new InvalidClientMetadataError("Provide 1-5 redirect_uris");
        full.redirect_uris.forEach((u) => this.checkRedirectUri(u));
        if (full.client_name !== undefined && !CLIENT_NAME_RE.test(full.client_name)) {
          throw new InvalidClientMetadataError("client_name must be 1-48 letters, digits, spaces or ._()'-");
        }
        if (!(await store.saveClient(full))) throw new TemporarilyUnavailableError("Too many registered clients; try again later");
        return full;
      },
    };
  }

  private checkResource(resource: URL | undefined): void {
    if (resource && resource.href !== this.opts.resource.href) {
      throw new InvalidTargetError(`This server only issues tokens for ${this.opts.resource.href}`);
    }
  }

  private checkScopes(requested: string[] | undefined): string[] {
    const scopes = requested?.length ? requested : [SCOPE];
    const unknown = scopes.filter((s) => s !== SCOPE);
    if (unknown.length) throw new InvalidScopeError(`Unsupported scope(s): ${unknown.join(" ")}`);
    return scopes;
  }

  private sweep(): void {
    const now = Date.now();
    for (const [k, v] of this.pendingLogins) if (v.expiresAt < now) this.pendingLogins.delete(k);
    for (const [k, v] of this.codes) if (v.expiresAt < now) this.codes.delete(k);
    for (const [k, v] of this.failures) if (now - v.since > LOGIN_WINDOW_MS) this.failures.delete(k);
    if (now - this.globalFailures.since > LOGIN_WINDOW_MS) this.globalFailures = { count: 0, since: now };
  }

  private consent(requestId: string, p: PendingLogin, error?: string) {
    return loginPage({ requestId, clientName: p.client.client_name ?? "Unnamed client", redirectUri: p.params.redirectUri, error });
  }

  /** GET /authorize (after SDK validation of client, redirect_uri and PKCE params): show the consent page. */
  async authorize(client: OAuthClientInformationFull, params: AuthorizationParams, res: Response): Promise<void> {
    this.checkResource(params.resource);
    this.checkScopes(params.scopes);
    this.sweep();
    const requestId = token();
    const pending: PendingLogin = { client, params, expiresAt: Date.now() + LOGIN_REQUEST_TTL_MS, failures: 0 };
    this.pendingLogins.set(requestId, pending);
    res
      .status(200)
      .set({ "Cache-Control": "no-store", "X-Frame-Options": "DENY", "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'" })
      .type("html")
      .send(this.consent(requestId, pending));
  }

  /** POST /oauth/login from the consent page. */
  async completeLogin(input: { requestId: string; password: string; decision: string; ip: string }): Promise<LoginOutcome> {
    this.sweep();
    const pending = this.pendingLogins.get(input.requestId);
    if (!pending) return { kind: "expired" };
    const { client, params } = pending;
    const redirect = (q: Record<string, string>) => {
      const url = new URL(params.redirectUri);
      for (const [k, v] of Object.entries(q)) url.searchParams.set(k, v);
      if (params.state) url.searchParams.set("state", params.state);
      return url.href;
    };
    const retry = (error: string, status: number): LoginOutcome => ({ kind: "retry", status, html: this.consent(input.requestId, pending, error) });

    if (input.decision === "deny") {
      this.pendingLogins.delete(input.requestId);
      return { kind: "redirect", url: redirect({ error: "access_denied", error_description: "The user denied access" }) };
    }

    const key = networkKey(input.ip);
    const f = this.failures.get(key);
    if (this.globalFailures.count >= LOGIN_MAX_FAILURES_GLOBAL) return retry("Sign-in is temporarily disabled after too many failed attempts. Try again in 15 minutes.", 429);
    if (f && f.count >= LOGIN_MAX_FAILURES_PER_IP) return retry("Too many failed attempts. Try again in 15 minutes.", 429);

    const candidate = await scrypt(input.password ?? "", this.passwordSalt, 32);
    if (!timingSafeEqual(candidate, await this.passwordHash)) {
      this.failures.set(key, { count: (f?.count ?? 0) + 1, since: f?.since ?? Date.now() });
      this.globalFailures.count++;
      if (++pending.failures >= LOGIN_MAX_FAILURES_PER_REQUEST) {
        this.pendingLogins.delete(input.requestId);
        return { kind: "expired" };
      }
      return retry("Wrong password.", 401);
    }

    this.failures.delete(key);
    this.pendingLogins.delete(input.requestId);
    const code = token();
    this.codes.set(code, {
      clientId: client.client_id,
      codeChallenge: params.codeChallenge,
      redirectUri: params.redirectUri,
      scopes: this.checkScopes(params.scopes),
      expiresAt: Date.now() + AUTH_CODE_TTL_MS,
    });
    return { kind: "redirect", url: redirect({ code }) };
  }

  private liveCode(client: OAuthClientInformationFull, code: string): AuthCode {
    const c = this.codes.get(code);
    if (!c || c.expiresAt < Date.now() || c.clientId !== client.client_id) throw new InvalidGrantError("Invalid or expired authorization code");
    return c;
  }

  async challengeForAuthorizationCode(client: OAuthClientInformationFull, code: string): Promise<string> {
    return this.liveCode(client, code).codeChallenge;
  }

  async exchangeAuthorizationCode(
    client: OAuthClientInformationFull,
    code: string,
    _codeVerifier?: string,
    redirectUri?: string,
    resource?: URL,
  ): Promise<OAuthTokens> {
    const c = this.liveCode(client, code);
    this.codes.delete(code); // single use
    if (redirectUri && redirectUri !== c.redirectUri) throw new InvalidGrantError("redirect_uri does not match the authorization request");
    this.checkResource(resource);
    const refreshToken = token();
    const tokens = await this.accessToken(client.client_id, c.scopes, refreshToken);
    await this.opts.store.putRefreshToken(sha256(refreshToken), this.refreshRecord(client.client_id, c.scopes, token()));
    return tokens;
  }

  async exchangeRefreshToken(client: OAuthClientInformationFull, refreshToken: string, scopes?: string[], resource?: URL): Promise<OAuthTokens> {
    const hash = sha256(refreshToken);
    const store = this.opts.store;
    const record = store.getRefreshToken(hash);
    if (!record) {
      // Replay of a rotated-away token means it leaked: revoke everything descended from it.
      const family = store.spentFamily(hash);
      if (family) await store.revokeFamily(family);
      throw new InvalidGrantError("Invalid or expired refresh token");
    }
    if (record.clientId !== client.client_id || record.epoch !== this.epoch) throw new InvalidGrantError("Invalid or expired refresh token");
    this.checkResource(resource);
    const granted = scopes?.length ? scopes : record.scopes;
    if (granted.some((s) => !record.scopes.includes(s))) throw new InvalidScopeError("Cannot widen scopes on refresh");
    const next = token();
    const tokens = await this.accessToken(client.client_id, granted, next);
    await store.rotateRefreshToken(hash, sha256(next), this.refreshRecord(client.client_id, granted, record.familyId));
    return tokens;
  }

  private refreshRecord(clientId: string, scopes: string[], familyId: string) {
    return { clientId, scopes, familyId, epoch: this.epoch, expiresAt: Math.floor(Date.now() / 1000) + REFRESH_TOKEN_TTL_S };
  }

  private async accessToken(clientId: string, scopes: string[], refreshToken: string): Promise<OAuthTokens> {
    const accessToken = await new SignJWT({ scope: scopes.join(" "), client_id: clientId, ep: this.epoch })
      .setProtectedHeader({ alg: "HS256", typ: "at+jwt" })
      .setIssuer(this.opts.issuer.href)
      .setAudience(this.opts.resource.href)
      .setSubject("owner")
      .setJti(token())
      .setIssuedAt()
      .setExpirationTime(`${ACCESS_TOKEN_TTL_S}s`)
      .sign(this.opts.signingKey);
    return { access_token: accessToken, token_type: "Bearer", expires_in: ACCESS_TOKEN_TTL_S, refresh_token: refreshToken, scope: scopes.join(" ") };
  }

  async verifyAccessToken(tokenValue: string): Promise<AuthInfo> {
    const { staticToken } = this.opts;
    if (staticToken) {
      const a = Buffer.from(tokenValue);
      const b = Buffer.from(staticToken);
      if (a.length === b.length && timingSafeEqual(a, b)) {
        // Static tokens don't expire, but the SDK's bearer middleware requires an expiry; use a rolling one.
        return { token: tokenValue, clientId: "static-token", scopes: [SCOPE], resource: this.opts.resource, expiresAt: Math.floor(Date.now() / 1000) + 3600 };
      }
    }
    try {
      const { payload } = await jwtVerify(tokenValue, this.opts.signingKey, {
        issuer: this.opts.issuer.href,
        audience: this.opts.resource.href,
        typ: "at+jwt",
        algorithms: ["HS256"],
      });
      if (payload.ep !== this.epoch) throw new Error("password changed");
      return {
        token: tokenValue,
        clientId: String(payload.client_id),
        scopes: String(payload.scope ?? "").split(" ").filter(Boolean),
        expiresAt: payload.exp,
        resource: this.opts.resource,
      };
    } catch {
      throw new InvalidTokenError("Invalid or expired access token");
    }
  }

  async revokeToken(client: OAuthClientInformationFull, request: OAuthTokenRevocationRequest): Promise<void> {
    // Access tokens are short-lived JWTs and expire on their own; refresh tokens are revoked here.
    const hash = sha256(request.token);
    const record = this.opts.store.getRefreshToken(hash);
    if (record && record.clientId === client.client_id) await this.opts.store.deleteRefreshToken(hash);
  }
}
