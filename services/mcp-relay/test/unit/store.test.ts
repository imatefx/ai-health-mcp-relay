import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuthStore, type RefreshTokenRecord } from "../../src/auth/store.js";
import { client } from "./fixtures.js";

const T0 = new Date("2026-06-01T00:00:00Z");
const NOW_S = T0.getTime() / 1000;
const DAY_S = 86_400;

let dir: string;
beforeEach(async () => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(T0);
  dir = await mkdtemp(path.join(tmpdir(), "auth-store-"));
});
afterEach(async () => {
  vi.useRealTimers();
  await rm(dir, { recursive: true, force: true });
});

const rec = (over: Partial<RefreshTokenRecord> = {}): RefreshTokenRecord => ({
  clientId: "c1",
  scopes: ["health:read"],
  familyId: "fam-1",
  epoch: "ep",
  expiresAt: NOW_S + DAY_S,
  ...over,
});

const mode = async (p: string) => (await stat(p)).mode & 0o777;

describe("AuthStore persistence", () => {
  it("creates the data dir 0700 and the file 0600, and reloads everything", async () => {
    const dataDir = path.join(dir, "nested", "data");
    const store = await AuthStore.open(dataDir);
    const c = client({ client_id: "c1" });
    expect(await store.saveClient(c)).toBe(true);
    await store.putRefreshToken("h1", rec());
    await store.putRefreshToken("h2", rec({ familyId: "fam-2" }));
    await store.rotateRefreshToken("h2", "h3", rec({ familyId: "fam-2" }));

    const file = path.join(dataDir, "oauth.json");
    expect(await mode(dataDir)).toBe(0o700);
    expect(await mode(file)).toBe(0o600);
    await expect(stat(`${file}.tmp`)).rejects.toMatchObject({ code: "ENOENT" });

    const reloaded = await AuthStore.open(dataDir);
    expect(reloaded.getClient("c1")).toEqual(c);
    expect(reloaded.getRefreshToken("h1")).toEqual(rec());
    expect(reloaded.getRefreshToken("h2")).toBeUndefined();
    expect(reloaded.spentFamily("h2")).toBe("fam-2");
    expect(reloaded.getRefreshToken("h3")).toEqual(rec({ familyId: "fam-2" }));
  });

  it("never writes raw keys other than the hashes it is given", async () => {
    const store = await AuthStore.open(dir);
    await store.putRefreshToken("sha-of-token", rec());
    const json = JSON.parse(await readFile(path.join(dir, "oauth.json"), "utf8"));
    expect(Object.keys(json)).toEqual(["clients", "refreshTokens", "spentTokens"]);
    expect(Object.keys(json.refreshTokens)).toEqual(["sha-of-token"]);
  });

  it("serializes concurrent writes so the last mutation always lands", async () => {
    const store = await AuthStore.open(dir);
    await Promise.all(Array.from({ length: 25 }, (_, i) => store.putRefreshToken(`h${i}`, rec())));
    const json = JSON.parse(await readFile(path.join(dir, "oauth.json"), "utf8"));
    expect(Object.keys(json.refreshTokens)).toHaveLength(25);
  });

  it("starts empty when the file does not exist", async () => {
    const store = await AuthStore.open(dir);
    expect(store.getClient("x")).toBeUndefined();
  });

  it("refuses to start on a corrupt file rather than silently wiping state", async () => {
    await writeFile(path.join(dir, "oauth.json"), "{not json");
    await expect(AuthStore.open(dir)).rejects.toThrow(SyntaxError);
  });

  it("tolerates a file missing some sections", async () => {
    await writeFile(path.join(dir, "oauth.json"), JSON.stringify({ refreshTokens: { h: rec() } }));
    const store = await AuthStore.open(dir);
    expect(store.getRefreshToken("h")).toEqual(rec());
    expect(store.spentFamily("h")).toBeUndefined();
  });

  it("is memory-only without a data dir", async () => {
    const store = await AuthStore.open(undefined);
    await store.putRefreshToken("h", rec());
    expect(store.getRefreshToken("h")).toEqual(rec());
  });
});

describe("AuthStore pruning", () => {
  it("drops expired refresh/spent tokens and stale unused clients on open", async () => {
    await writeFile(
      path.join(dir, "oauth.json"),
      JSON.stringify({
        clients: {
          fresh: client({ client_id: "fresh", client_id_issued_at: NOW_S - DAY_S + 60 }),
          staleUnused: client({ client_id: "staleUnused", client_id_issued_at: NOW_S - 2 * DAY_S }),
          staleButActive: client({ client_id: "staleButActive", client_id_issued_at: NOW_S - 30 * DAY_S }),
          staleExpiredOnly: client({ client_id: "staleExpiredOnly", client_id_issued_at: NOW_S - 30 * DAY_S }),
          noIssuedAt: client({ client_id: "noIssuedAt", client_id_issued_at: undefined }),
        },
        refreshTokens: {
          live: rec({ clientId: "staleButActive" }),
          dead: rec({ clientId: "staleExpiredOnly", expiresAt: NOW_S - 1 }),
        },
        spentTokens: { liveSpent: { familyId: "f", expiresAt: NOW_S + 10 }, deadSpent: { familyId: "f", expiresAt: NOW_S - 10 } },
      }),
    );
    const store = await AuthStore.open(dir);
    expect(store.getClient("fresh")).toBeDefined();
    expect(store.getClient("staleButActive")).toBeDefined();
    expect(store.getClient("staleUnused")).toBeUndefined();
    expect(store.getClient("staleExpiredOnly")).toBeUndefined();
    expect(store.getClient("noIssuedAt")).toBeUndefined();
    expect(store.getRefreshToken("live")).toBeDefined();
    expect(store.getRefreshToken("dead")).toBeUndefined();
    expect(store.spentFamily("liveSpent")).toBe("f");
    expect(store.spentFamily("deadSpent")).toBeUndefined();
  });

  it("hides an expired refresh token even before it is pruned", async () => {
    const store = await AuthStore.open(undefined);
    await store.putRefreshToken("h", rec({ expiresAt: NOW_S + 10 }));
    expect(store.getRefreshToken("h")).toBeDefined();
    vi.setSystemTime(T0.getTime() + 11_000);
    expect(store.getRefreshToken("h")).toBeUndefined();
  });

  it("caps registrations at 200, but stale unused clients make room again", async () => {
    const store = await AuthStore.open(dir);
    for (let i = 0; i < 200; i++) expect(await store.saveClient(client({ client_id: `c${i}` }))).toBe(true);
    expect(await store.saveClient(client({ client_id: "over" }))).toBe(false);
    expect(store.getClient("over")).toBeUndefined();
    // Keep one client alive with a token; the rest go stale after 24h.
    await store.putRefreshToken("h", rec({ clientId: "c0", expiresAt: NOW_S + 30 * DAY_S }));
    vi.setSystemTime(T0.getTime() + (DAY_S + 1) * 1000);
    expect(await store.saveClient(client({ client_id: "late" }))).toBe(true);
    expect(store.getClient("c0")).toBeDefined();
    expect(store.getClient("c1")).toBeUndefined();
    const reloaded = await AuthStore.open(dir);
    expect(reloaded.getClient("late")).toBeDefined();
  });
});

describe("AuthStore token operations", () => {
  it("rotation records the old hash as spent in the same family and stores the successor", async () => {
    const store = await AuthStore.open(undefined);
    await store.putRefreshToken("old", rec({ familyId: "F" }));
    await store.rotateRefreshToken("old", "new", rec({ familyId: "F" }));
    expect(store.getRefreshToken("old")).toBeUndefined();
    expect(store.spentFamily("old")).toBe("F");
    expect(store.getRefreshToken("new")?.familyId).toBe("F");
  });

  it("rotating an unknown hash stores the successor without inventing a spent entry", async () => {
    const store = await AuthStore.open(undefined);
    await store.rotateRefreshToken("ghost", "new", rec());
    expect(store.spentFamily("ghost")).toBeUndefined();
    expect(store.getRefreshToken("new")).toBeDefined();
  });

  it("revokeFamily removes only that family", async () => {
    const store = await AuthStore.open(dir);
    await store.putRefreshToken("a1", rec({ familyId: "A" }));
    await store.putRefreshToken("a2", rec({ familyId: "A" }));
    await store.putRefreshToken("b1", rec({ familyId: "B" }));
    await store.revokeFamily("A");
    expect(store.getRefreshToken("a1")).toBeUndefined();
    expect(store.getRefreshToken("a2")).toBeUndefined();
    expect(store.getRefreshToken("b1")).toBeDefined();
    expect((await AuthStore.open(dir)).getRefreshToken("a1")).toBeUndefined();
  });

  it("deleteRefreshToken reports whether anything was deleted", async () => {
    const store = await AuthStore.open(undefined);
    await store.putRefreshToken("h", rec());
    expect(await store.deleteRefreshToken("h")).toBe(true);
    expect(await store.deleteRefreshToken("h")).toBe(false);
  });
});

describe("AuthStore prototype-pollution safety", () => {
  const protoKeys = ["__proto__", "constructor", "toString", "hasOwnProperty", "valueOf"];

  it.each(protoKeys)("lookups of %s return nothing on an empty store", async (k) => {
    const store = await AuthStore.open(undefined);
    expect(store.getClient(k)).toBeUndefined();
    expect(store.getRefreshToken(k)).toBeUndefined();
    expect(store.spentFamily(k)).toBeUndefined();
    expect(await store.deleteRefreshToken(k)).toBe(false);
  });

  it("loading a file with __proto__ keys does not pollute Object.prototype", async () => {
    await writeFile(
      path.join(dir, "oauth.json"),
      '{"clients":{"__proto__":{"polluted":true}},"refreshTokens":{"__proto__":{"polluted":true}},"spentTokens":{"__proto__":{"familyId":"x","expiresAt":1}}}',
    );
    const store = await AuthStore.open(dir);
    expect(({} as Record<string, unknown>).polluted).toBeUndefined();
    expect(Object.prototype).not.toHaveProperty("polluted");
    expect(Object.prototype).not.toHaveProperty("familyId");
    expect(store.spentFamily("__proto__")).toBeUndefined();
  });

  it("a client registered with id __proto__ is stored as data, not as a prototype", async () => {
    const store = await AuthStore.open(dir);
    const c = client({ client_id: "__proto__" });
    expect(await store.saveClient(c)).toBe(true);
    expect(store.getClient("__proto__")).toEqual(c);
    expect(store.getClient("client_name")).toBeUndefined();
    expect(Object.prototype).not.toHaveProperty("client_name");
  });
});
