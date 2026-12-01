import { randomBytes } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

/** Loads the JWT signing key from DATA_DIR, creating it on first start. Rotating it logs every client out. */
export async function loadSigningKey(dataDir: string): Promise<Uint8Array> {
  const file = path.join(dataDir, "signing.key");
  try {
    const key = Buffer.from((await readFile(file, "utf8")).trim(), "base64");
    if (key.length < 32) throw new Error(`${file} is corrupt or too short (need 32 bytes); delete it to generate a new one (signs everyone out)`);
    return new Uint8Array(key);
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code !== "ENOENT") throw err;
  }
  const key = randomBytes(32);
  await mkdir(dataDir, { recursive: true, mode: 0o700 });
  await writeFile(file, key.toString("base64"), { mode: 0o600, flag: "wx" });
  return new Uint8Array(key);
}
