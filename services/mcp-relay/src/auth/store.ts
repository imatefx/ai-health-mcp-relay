import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import path from "node:path";
import type { OAuthClientInformationFull } from "@modelcontextprotocol/sdk/shared/auth.js";

export interface RefreshTokenRecord {
  clientId: string;
  scopes: string[];
  /** All tokens descended from one authorization share a family; reuse of a spent token revokes it. */
  familyId: string;
  /** Fingerprint of the admin password at issue time; changing the password invalidates the token. */
  epoch: string;
  expiresAt: number; // epoch seconds
}

interface SpentToken {
  familyId: string;
  expiresAt: number;
}

interface StoreData {
  clients: Record<string, OAuthClientInformationFull>;
  /** Keyed by sha256(refresh token); raw tokens are never stored. */
  refreshTokens: Record<string, RefreshTokenRecord>;
  /** Rotated-away refresh tokens, kept until they would have expired, to detect replay. */
  spentTokens: Record<string, SpentToken>;
}

const MAX_CLIENTS = 200;
/** Registered clients that never obtained a token are dropped after this long. */
const UNUSED_CLIENT_TTL_S = 24 * 3600;

/**
 * Tiny JSON-file store for OAuth state. Single-user scale: every mutation rewrites the file atomically.
 * With no dataDir it is memory-only (tests).
 */
export class AuthStore {
  private data: StoreData = { clients: Object.create(null), refreshTokens: Object.create(null), spentTokens: Object.create(null) };
  private writeChain: Promise<void> = Promise.resolve();

  constructor(private readonly file: string | null) {}

  static async open(dataDir: string | undefined): Promise<AuthStore> {
    const store = new AuthStore(dataDir ? path.join(dataDir, "oauth.json") : null);
    if (store.file) {
      try {
        const loaded = JSON.parse(await readFile(store.file, "utf8")) as Partial<StoreData>;
        for (const key of ["clients", "refreshTokens", "spentTokens"] as const) {
          Object.assign(store.data[key], loaded[key] ?? {});
        }
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code !== "ENOENT") throw err;
      }
    }
    store.prune();
    return store;
  }

  private persist(): Promise<void> {
    const file = this.file;
    if (!file) return Promise.resolve();
    const snapshot = JSON.stringify(this.data);
    // Serialize writes so an older snapshot can never land after a newer one.
    this.writeChain = this.writeChain.then(async () => {
      await mkdir(path.dirname(file), { recursive: true, mode: 0o700 });
      await writeFile(`${file}.tmp`, snapshot, { mode: 0o600 });
      await rename(`${file}.tmp`, file);
    });
    return this.writeChain;
  }

  private prune(): void {
    const now = Date.now() / 1000;
    const { clients, refreshTokens, spentTokens } = this.data;
    for (const [k, v] of Object.entries(refreshTokens)) if (v.expiresAt < now) delete refreshTokens[k];
    for (const [k, v] of Object.entries(spentTokens)) if (v.expiresAt < now) delete spentTokens[k];
    const active = new Set(Object.values(refreshTokens).map((r) => r.clientId));
    for (const [id, c] of Object.entries(clients)) {
      if (!active.has(id) && now - (c.client_id_issued_at ?? 0) > UNUSED_CLIENT_TTL_S) delete clients[id];
    }
  }

  getClient(id: string): OAuthClientInformationFull | undefined {
    return Object.hasOwn(this.data.clients, id) ? this.data.clients[id] : undefined;
  }

  /** Returns false when the client cap is reached. */
  async saveClient(client: OAuthClientInformationFull): Promise<boolean> {
    this.prune();
    if (Object.keys(this.data.clients).length >= MAX_CLIENTS) return false;
    this.data.clients[client.client_id] = client;
    await this.persist();
    return true;
  }

  getRefreshToken(hash: string): RefreshTokenRecord | undefined {
    if (!Object.hasOwn(this.data.refreshTokens, hash)) return undefined;
    const r = this.data.refreshTokens[hash];
    return r.expiresAt < Date.now() / 1000 ? undefined : r;
  }

  /** Family id of a rotated-away token, if `hash` is one (replay detection). */
  spentFamily(hash: string): string | undefined {
    return Object.hasOwn(this.data.spentTokens, hash) ? this.data.spentTokens[hash].familyId : undefined;
  }

  async putRefreshToken(hash: string, record: RefreshTokenRecord): Promise<void> {
    this.prune();
    this.data.refreshTokens[hash] = record;
    await this.persist();
  }

  /** Rotation: retire `oldHash` (remembering it as spent) and store the successor atomically. */
  async rotateRefreshToken(oldHash: string, newHash: string, record: RefreshTokenRecord): Promise<void> {
    const old = this.data.refreshTokens[oldHash];
    delete this.data.refreshTokens[oldHash];
    if (old) this.data.spentTokens[oldHash] = { familyId: old.familyId, expiresAt: old.expiresAt };
    this.data.refreshTokens[newHash] = record;
    await this.persist();
  }

  async revokeFamily(familyId: string): Promise<void> {
    for (const [k, v] of Object.entries(this.data.refreshTokens)) if (v.familyId === familyId) delete this.data.refreshTokens[k];
    await this.persist();
  }

  async deleteRefreshToken(hash: string): Promise<boolean> {
    if (!Object.hasOwn(this.data.refreshTokens, hash)) return false;
    delete this.data.refreshTokens[hash];
    await this.persist();
    return true;
  }
}
