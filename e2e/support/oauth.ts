// OAuth helpers for black-box tests: a loopback redirect receiver (like a native MCP client), a scripted
// "browser" for the consent page, PKCE, and an in-memory OAuthClientProvider for the MCP SDK client.
import { createHash, randomBytes } from "node:crypto";
import { createServer, type Server } from "node:http";
import type { OAuthClientProvider } from "@modelcontextprotocol/sdk/client/auth.js";
import type { OAuthClientInformationMixed, OAuthClientMetadata, OAuthTokens } from "@modelcontextprotocol/sdk/shared/auth.js";

export const b64url = (b: Buffer) => b.toString("base64url");

export function pkcePair(): { verifier: string; challenge: string } {
  const verifier = b64url(randomBytes(32));
  return { verifier, challenge: b64url(createHash("sha256").update(verifier).digest()) };
}

/** Parses `Bearer realm=..., resource_metadata="..."` style challenges into a param map. */
export function parseChallenge(header: string | null): Record<string, string> {
  const out: Record<string, string> = {};
  if (!header) return out;
  for (const m of header.matchAll(/(\w+)="([^"]*)"/g)) out[m[1]] = m[2];
  return out;
}

/** A loopback HTTP server on an OS-assigned port that records every redirect it receives. */
export class LoopbackReceiver {
  private server: Server | null = null;
  readonly hits: URL[] = [];
  private waiters: ((u: URL) => void)[] = [];
  port = 0;

  get redirectUri(): string {
    return `http://127.0.0.1:${this.port}/callback`;
  }

  async start(): Promise<void> {
    this.server = createServer((req, res) => {
      const url = new URL(req.url ?? "/", this.redirectUri);
      this.hits.push(url);
      this.waiters.splice(0).forEach((w) => w(url));
      res.writeHead(200, { "Content-Type": "text/plain" }).end("You can close this window.");
    });
    await new Promise<void>((r) => this.server!.listen(0, "127.0.0.1", () => r()));
    this.port = (this.server.address() as { port: number }).port;
  }

  next(): Promise<URL> {
    return new Promise((r) => this.waiters.push(r));
  }

  async stop(): Promise<void> {
    if (!this.server) return;
    this.server.closeAllConnections();
    await new Promise<void>((r) => this.server!.close(() => r()));
  }
}

export interface ConsentPage {
  status: number;
  html: string;
  headers: Headers;
  requestId: string;
}

/** GET the authorization URL like a browser would and pull the hidden request_id out of the form. */
export async function openConsentPage(authorizationUrl: URL | string): Promise<ConsentPage> {
  const res = await fetch(authorizationUrl, { redirect: "manual" });
  const html = await res.text();
  const m = /name="request_id" value="([^"]+)"/.exec(html);
  if (!m) throw new Error(`no consent form (HTTP ${res.status}): ${html.slice(0, 500)}`);
  return { status: res.status, html, headers: res.headers, requestId: m[1] };
}

/** POST the consent form. Returns the raw response (302 to the client on success/deny, HTML otherwise). */
export function submitConsent(baseUrl: string, requestId: string, password: string, decision: "allow" | "deny" = "allow"): Promise<Response> {
  return fetch(`${baseUrl}/oauth/login`, {
    method: "POST",
    redirect: "manual",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ request_id: requestId, password, decision }),
  });
}

/** Full browser leg: open consent, allow with [password], follow the 302 to the loopback receiver. */
export async function approveInBrowser(authorizationUrl: URL, baseUrl: string, password: string, receiver: LoopbackReceiver): Promise<URL> {
  const page = await openConsentPage(authorizationUrl);
  const res = await submitConsent(baseUrl, page.requestId, password);
  const location = res.headers.get("location");
  if (res.status !== 302 || !location) throw new Error(`consent not accepted: HTTP ${res.status} ${await res.text()}`);
  const arrived = receiver.next();
  await fetch(location);
  return arrived;
}

export async function postForm(url: string, params: Record<string, string>): Promise<{ status: number; body: Record<string, unknown> }> {
  const res = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(params),
  });
  return { status: res.status, body: (await res.json()) as Record<string, unknown> };
}

/** In-memory OAuthClientProvider: what a native MCP client (e.g. Claude Code) keeps on disk. */
export class MemoryOAuthProvider implements OAuthClientProvider {
  client?: OAuthClientInformationMixed;
  savedTokens?: OAuthTokens;
  verifier?: string;
  lastAuthorizationUrl?: URL;
  readonly stateValue = b64url(randomBytes(16));

  constructor(private readonly redirect: string, private readonly name = "E2E Test Client") {}

  get redirectUrl(): string {
    return this.redirect;
  }
  get clientMetadata(): OAuthClientMetadata {
    return {
      client_name: this.name,
      redirect_uris: [this.redirect],
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "none",
    };
  }
  state(): string {
    return this.stateValue;
  }
  clientInformation() {
    return this.client;
  }
  saveClientInformation(info: OAuthClientInformationMixed) {
    this.client = info;
  }
  tokens() {
    return this.savedTokens;
  }
  saveTokens(tokens: OAuthTokens) {
    this.savedTokens = tokens;
  }
  redirectToAuthorization(url: URL) {
    this.lastAuthorizationUrl = url;
  }
  saveCodeVerifier(v: string) {
    this.verifier = v;
  }
  codeVerifier() {
    if (!this.verifier) throw new Error("no code verifier saved");
    return this.verifier;
  }
}
