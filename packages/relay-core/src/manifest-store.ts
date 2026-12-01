import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import path from "node:path";
import type { Manifest } from "./hub.js";

/** Where a DeviceHub keeps the last tool manifest it received. */
export interface ManifestStore {
  load(): Promise<Manifest | null>;
  save(manifest: Manifest): Promise<void>;
}

/** Stores the manifest as `<dir>/manifest.json` (owner-only permissions, atomic replace). */
export function fileManifestStore(dir: string): ManifestStore {
  const file = path.join(dir, "manifest.json");
  return {
    async load() {
      try {
        return JSON.parse(await readFile(file, "utf8")) as Manifest;
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code === "ENOENT") return null;
        throw err;
      }
    },
    async save(manifest) {
      await mkdir(dir, { recursive: true, mode: 0o700 });
      await writeFile(`${file}.tmp`, JSON.stringify(manifest), { mode: 0o600 });
      await rename(`${file}.tmp`, file);
    },
  };
}
