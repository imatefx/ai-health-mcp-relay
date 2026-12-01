import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { loadSigningKey } from "../../src/auth/signing-key.js";

let dir: string;
beforeEach(async () => {
  dir = await mkdtemp(path.join(tmpdir(), "signing-key-"));
});
afterEach(() => rm(dir, { recursive: true, force: true }));

describe("loadSigningKey", () => {
  it("creates a 32-byte key file with 0600 perms inside a new 0700 data dir", async () => {
    const dataDir = path.join(dir, "data");
    const key = await loadSigningKey(dataDir);
    expect(key).toBeInstanceOf(Uint8Array);
    expect(key.length).toBe(32);
    const file = path.join(dataDir, "signing.key");
    expect((await stat(file)).mode & 0o777).toBe(0o600);
    expect((await stat(dataDir)).mode & 0o777).toBe(0o700);
    expect(Buffer.from(await readFile(file, "utf8"), "base64")).toEqual(Buffer.from(key));
  });

  it("reuses the existing key across restarts", async () => {
    const a = await loadSigningKey(dir);
    const b = await loadSigningKey(dir);
    expect(Buffer.from(b)).toEqual(Buffer.from(a));
  });

  it("generates different keys for different data dirs", async () => {
    const a = await loadSigningKey(path.join(dir, "a"));
    const b = await loadSigningKey(path.join(dir, "b"));
    expect(Buffer.from(a).equals(Buffer.from(b))).toBe(false);
  });

  it("accepts an operator-provided key longer than 32 bytes, ignoring surrounding whitespace", async () => {
    const raw = Buffer.alloc(48, 7);
    await writeFile(path.join(dir, "signing.key"), `\n${raw.toString("base64")}\n`);
    expect(Buffer.from(await loadSigningKey(dir))).toEqual(raw);
  });

  it("rejects a short or corrupt key instead of replacing it", async () => {
    const file = path.join(dir, "signing.key");
    await writeFile(file, Buffer.alloc(16, 1).toString("base64"));
    await expect(loadSigningKey(dir)).rejects.toThrow(/corrupt or too short/);
    // The bad file is left for the operator to inspect.
    expect(await readFile(file, "utf8")).toBe(Buffer.alloc(16, 1).toString("base64"));
  });

  it("rethrows filesystem errors other than a missing file", async () => {
    const notADir = path.join(dir, "file");
    await writeFile(notADir, "x");
    await expect(loadSigningKey(notADir)).rejects.toMatchObject({ code: "ENOTDIR" });
  });
});
