import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const VARS = [
  "PORT",
  "PUBLIC_URL",
  "DEVICE_TOKEN",
  "ADMIN_PASSWORD",
  "MCP_TOKEN",
  "DATA_DIR",
  "OAUTH_REDIRECT_HOSTS",
  "OAUTH_REDIRECT_SCHEMES",
  "TRUST_PROXY",
] as const;

const VALID = { DEVICE_TOKEN: "d".repeat(16), ADMIN_PASSWORD: "p".repeat(12) };

/** config.ts reads process.env at import time, so every case loads a fresh copy with a controlled env. */
async function load(env: Partial<Record<(typeof VARS)[number], string>>) {
  for (const k of VARS) vi.stubEnv(k, undefined);
  for (const [k, v] of Object.entries({ ...VALID, ...env })) vi.stubEnv(k, v);
  vi.resetModules();
  return (await import("../../src/config.js")).config;
}

beforeEach(() => vi.resetModules());
afterEach(() => vi.unstubAllEnvs());

describe("config defaults", () => {
  it("uses sensible defaults with only the required secrets set", async () => {
    const c = await load({});
    expect(c.port).toBe(3000);
    expect(c.publicUrl.href).toBe("http://localhost:3000/");
    expect(c.deviceToken).toBe(VALID.DEVICE_TOKEN);
    expect(c.adminPassword).toBe(VALID.ADMIN_PASSWORD);
    expect(c.staticMcpToken).toBeUndefined();
    expect(c.dataDir).toBe("./data");
    expect(c.redirectHosts).toEqual(["claude.ai", "claude.com"]);
    expect(c.redirectSchemes).toEqual([]);
    expect(c.trustProxy).toBe(false);
  });

  it("derives the default PUBLIC_URL from PORT", async () => {
    const c = await load({ PORT: "8123" });
    expect(c.port).toBe(8123);
    expect(c.publicUrl.href).toBe("http://localhost:8123/");
  });
});

describe("required secrets", () => {
  it.each(["DEVICE_TOKEN", "ADMIN_PASSWORD"] as const)("fails fast when %s is missing", async (name) => {
    for (const k of VARS) vi.stubEnv(k, undefined);
    vi.stubEnv(name === "DEVICE_TOKEN" ? "ADMIN_PASSWORD" : "DEVICE_TOKEN", "x".repeat(20));
    vi.resetModules();
    await expect(import("../../src/config.js")).rejects.toThrow(`Missing required env var ${name}`);
  });

  it("treats an empty value as missing", async () => {
    await expect(load({ DEVICE_TOKEN: "" })).rejects.toThrow("Missing required env var DEVICE_TOKEN");
  });

  it("requires DEVICE_TOKEN to be at least 16 characters", async () => {
    await expect(load({ DEVICE_TOKEN: "d".repeat(15) })).rejects.toThrow("DEVICE_TOKEN must be at least 16 characters");
    await expect(load({ DEVICE_TOKEN: "d".repeat(16) })).resolves.toBeTruthy();
  });

  it("requires ADMIN_PASSWORD to be at least 12 characters", async () => {
    await expect(load({ ADMIN_PASSWORD: "p".repeat(11) })).rejects.toThrow("ADMIN_PASSWORD must be at least 12 characters");
    await expect(load({ ADMIN_PASSWORD: "p".repeat(12) })).resolves.toBeTruthy();
  });

  it("makes MCP_TOKEN optional, but at least 16 characters when set", async () => {
    await expect(load({ MCP_TOKEN: "m".repeat(15) })).rejects.toThrow("MCP_TOKEN must be at least 16 characters");
    expect((await load({ MCP_TOKEN: "m".repeat(16) })).staticMcpToken).toBe("m".repeat(16));
  });
});

describe("PUBLIC_URL", () => {
  it.each(["https://health.example.com", "https://health.example.com/", "http://localhost:3000"])("accepts the origin %s", async (raw) => {
    const c = await load({ PUBLIC_URL: raw });
    expect(c.publicUrl.origin).toBe(new URL(raw).origin);
    expect(c.publicUrl.pathname).toBe("/");
  });

  it.each(["https://health.example.com/mcp", "https://health.example.com/?x=1", "https://health.example.com/#frag"])(
    "rejects %s (not a bare origin)",
    async (raw) => {
      await expect(load({ PUBLIC_URL: raw })).rejects.toThrow("PUBLIC_URL must be an origin like https://health.example.com");
    },
  );

  it("rejects a non-URL", async () => {
    await expect(load({ PUBLIC_URL: "health.example.com" })).rejects.toThrow(TypeError);
  });
});

describe("TRUST_PROXY", () => {
  it.each([
    [undefined, false],
    ["", false],
    ["false", false],
    ["true", true],
    ["0", 0],
    ["1", 1],
    ["2", 2],
    ["loopback", "loopback"],
    ["loopback, 10.0.0.0/8", "loopback, 10.0.0.0/8"],
    ["-1", "-1"],
    ["TRUE", "TRUE"],
  ] as const)("parses %j as %j", async (raw, expected) => {
    const c = await load(raw === undefined ? {} : { TRUST_PROXY: raw });
    expect(c.trustProxy).toStrictEqual(expected);
  });
});

describe("lists", () => {
  it("splits, trims and drops empty entries", async () => {
    const c = await load({ OAUTH_REDIRECT_HOSTS: " claude.ai , ,example.com,", OAUTH_REDIRECT_SCHEMES: "cursor, vscode" });
    expect(c.redirectHosts).toEqual(["claude.ai", "example.com"]);
    expect(c.redirectSchemes).toEqual(["cursor", "vscode"]);
  });

  it("an explicitly empty OAUTH_REDIRECT_HOSTS allows no https hosts", async () => {
    expect((await load({ OAUTH_REDIRECT_HOSTS: "" })).redirectHosts).toEqual([]);
  });

  it("takes DATA_DIR verbatim", async () => {
    expect((await load({ DATA_DIR: "/var/lib/relay" })).dataDir).toBe("/var/lib/relay");
  });
});
