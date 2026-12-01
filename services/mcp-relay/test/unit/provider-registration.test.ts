import { describe, expect, it } from "vitest";
import { InvalidClientMetadataError, TemporarilyUnavailableError } from "@modelcontextprotocol/sdk/server/auth/errors.js";
import { client, provider } from "./fixtures.js";

async function register(opts: Parameters<typeof provider>[0], overrides: Parameters<typeof client>[0]) {
  const { p, store } = await provider(opts);
  const c = client(overrides);
  const saved = await p.clientsStore.registerClient!(c);
  return { p, store, c, saved };
}

describe("RelayOAuthProvider client registration: redirect_uri allowlist", () => {
  it.each([
    "http://localhost:33418/callback",
    "http://127.0.0.1:8080/cb",
    "http://[::1]:5000/cb",
    "https://localhost/cb",
    "https://127.0.0.1:9443/cb",
    "https://[::1]/cb",
  ])("always accepts loopback %s", async (uri) => {
    const { p, saved, c } = await register({ redirectHosts: [] }, { redirect_uris: [uri] });
    expect(saved.redirect_uris).toEqual([uri]);
    expect(await p.clientsStore.getClient(c.client_id)).toEqual(saved);
  });

  it("accepts an allow-listed https host, case-insensitively", async () => {
    const { saved } = await register({ redirectHosts: ["Claude.AI"] }, { redirect_uris: ["https://claude.ai/api/mcp/auth_callback"] });
    expect(saved.redirect_uris[0]).toBe("https://claude.ai/api/mcp/auth_callback");
  });

  it.each([
    ["https host not on the allowlist", "https://evil.example/cb"],
    ["allow-listed host over plain http", "http://claude.ai/cb"],
    ["suffix of an allow-listed host", "https://claude.ai.evil.example/cb"],
    ["subdomain of an allow-listed host", "https://x.claude.ai/cb"],
    ["non-loopback http", "http://192.168.1.10/cb"],
    ["localhost lookalike", "http://localhost.evil.example/cb"],
    ["javascript: scheme", "javascript:alert(1)"],
    ["data: scheme", "data:text/html,hi"],
  ])("rejects %s", async (_label, uri) => {
    const { p, store } = await provider({ redirectHosts: ["claude.ai"] });
    const c = client({ redirect_uris: [uri] });
    await expect(p.clientsStore.registerClient!(c)).rejects.toBeInstanceOf(InvalidClientMetadataError);
    expect(store.getClient(c.client_id)).toBeUndefined();
  });

  it("names the rejected origin and the env var that would allow it", async () => {
    const { p } = await provider({ redirectHosts: ["claude.ai"] });
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["https://evil.example:8443/cb?x=1"] }))).rejects.toThrow(
      /https:\/\/evil\.example:8443 is not allowed.*OAUTH_REDIRECT_HOSTS/,
    );
  });

  it("rejects an unparseable redirect_uri", async () => {
    const { p } = await provider({});
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["not a url"] }))).rejects.toThrow(/Invalid redirect_uri: not a url/);
  });

  it("accepts configured custom schemes (normalized: case and trailing colon)", async () => {
    const { p } = await provider({ redirectSchemes: ["Cursor:", "vscode"] });
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["cursor://anysphere.cursor-mcp/oauth/callback"] }))).resolves.toBeTruthy();
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["vscode://ms-vscode.mcp/cb"] }))).resolves.toBeTruthy();
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["zed://cb"] }))).rejects.toBeInstanceOf(InvalidClientMetadataError);
  });

  it("rejects custom schemes when none are configured", async () => {
    const { p } = await provider({});
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: ["cursor://cb"] }))).rejects.toBeInstanceOf(InvalidClientMetadataError);
  });

  it("rejects the whole registration if any one redirect_uri is disallowed", async () => {
    const { p, store } = await provider({});
    const c = client({ redirect_uris: ["http://localhost/cb", "https://evil.example/cb"] });
    await expect(p.clientsStore.registerClient!(c)).rejects.toBeInstanceOf(InvalidClientMetadataError);
    expect(store.getClient(c.client_id)).toBeUndefined();
  });

  it("requires 1-5 redirect_uris", async () => {
    const { p } = await provider({});
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: [] }))).rejects.toThrow(/1-5 redirect_uris/);
    const six = Array.from({ length: 6 }, (_, i) => `http://localhost/cb${i}`);
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: six }))).rejects.toThrow(/1-5 redirect_uris/);
    await expect(p.clientsStore.registerClient!(client({ redirect_uris: six.slice(0, 5) }))).resolves.toBeTruthy();
  });
});

describe("RelayOAuthProvider client registration: client_name", () => {
  it.each([["Claude"], ["Claude Code (v2.1)"], ["O'Brien_s-client.app"], ["Zoë 東京"], ["a".repeat(48)]])("accepts %j", async (name) => {
    const { saved } = await register({}, { client_name: name });
    expect(saved.client_name).toBe(name);
  });

  it("accepts a missing client_name", async () => {
    const { saved } = await register({}, { client_name: undefined });
    expect(saved.client_name).toBeUndefined();
  });

  it.each([
    ["empty", ""],
    ["too long", "a".repeat(49)],
    ["HTML", "<script>alert(1)</script>"],
    ["quote", 'say "hi"'],
    ["newline", "Claude\nSecurity notice"],
    ["slash (looks like a URL)", "claude.ai/official"],
    ["colon", "https:"],
  ])("rejects %s", async (_label, name) => {
    const { p, store } = await provider({});
    const c = client({ client_name: name });
    await expect(p.clientsStore.registerClient!(c)).rejects.toThrow(/client_name must be 1-48/);
    expect(store.getClient(c.client_id)).toBeUndefined();
  });
});

describe("RelayOAuthProvider client registration: cap", () => {
  it("returns temporarily_unavailable once MAX_CLIENTS (200) fresh clients exist", async () => {
    const { p } = await provider({});
    for (let i = 0; i < 200; i++) await p.clientsStore.registerClient!(client());
    const over = client();
    await expect(p.clientsStore.registerClient!(over)).rejects.toBeInstanceOf(TemporarilyUnavailableError);
    expect(await p.clientsStore.getClient(over.client_id)).toBeUndefined();
  });
});
