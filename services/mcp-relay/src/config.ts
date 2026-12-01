function required(name: string, minLength = 16): string {
  const v = process.env[name];
  if (!v) throw new Error(`Missing required env var ${name}`);
  if (v.length < minLength) throw new Error(`${name} must be at least ${minLength} characters`);
  return v;
}

function publicUrl(): URL {
  const raw = process.env.PUBLIC_URL ?? `http://localhost:${process.env.PORT ?? 3000}`;
  const url = new URL(raw);
  if (url.pathname !== "/" || url.search || url.hash) throw new Error("PUBLIC_URL must be an origin like https://health.example.com");
  return url;
}

function list(v: string): string[] {
  return v.split(",").map((s) => s.trim()).filter(Boolean);
}

/** TRUST_PROXY: unset → false; "2" → hop count; "true"/"false"; otherwise an Express name/CIDR list ("loopback"). */
function trustProxy(v: string | undefined): number | boolean | string {
  if (v === undefined || v === "" || v === "false") return false;
  if (v === "true") return true;
  if (/^\d+$/.test(v)) return Number(v);
  return v;
}

export const config = {
  port: Number(process.env.PORT ?? 3000),
  /** Public origin Claude and the phone use; the OAuth issuer. Must be https unless localhost. */
  publicUrl: publicUrl(),
  /** Bearer token the phone uses to open the relay WebSocket. */
  deviceToken: required("DEVICE_TOKEN"),
  /** Password you type on the consent page when connecting Claude (or another MCP client). */
  adminPassword: required("ADMIN_PASSWORD", 12),
  /** Optional static bearer token for /mcp alongside OAuth (scripts, `claude mcp add --header`). */
  staticMcpToken: process.env.MCP_TOKEN ? required("MCP_TOKEN") : undefined,
  /** Holds the cached tool manifest, OAuth clients/refresh tokens, and the signing key. No health data. */
  dataDir: process.env.DATA_DIR ?? "./data",
  /** Hosts allowed as https OAuth redirect targets (loopback http is always allowed for native clients). */
  redirectHosts: list(process.env.OAUTH_REDIRECT_HOSTS ?? "claude.ai,claude.com"),
  /** Custom URI schemes allowed for native MCP clients, e.g. "cursor,vscode". */
  redirectSchemes: list(process.env.OAUTH_REDIRECT_SCHEMES ?? ""),
  trustProxy: trustProxy(process.env.TRUST_PROXY),

};
