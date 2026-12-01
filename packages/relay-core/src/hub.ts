import { randomUUID } from "node:crypto";
import type { ManifestStore } from "./manifest-store.js";
import { CloseCode, helloSchema, MAX_MANIFEST_BYTES, PROTOCOL_VERSION, resultSchema, type CallMessage, type Hello, type PhoneResult, type PhoneTool } from "./protocol.js";

export interface HubOptions {
  /** Persists the last tool manifest so tools stay listed while the phone is offline (default: memory only). */
  manifestStore?: ManifestStore;
  callTimeoutMs?: number;
  maxConcurrentCalls?: number;
  helloTimeoutMs?: number;
  pingIntervalMs?: number;
  /** Close a connection that hasn't answered pings for this long. */
  deadAfterMs?: number;
  log?: Pick<Console, "info" | "warn">;
}

export interface Manifest {
  device: Hello["device"];
  timezone: string | null;
  tools: PhoneTool[];
  receivedAt: string;
}

/**
 * The part of a server-side WebSocket the hub uses. The `ws` package's WebSocket satisfies it, so
 * consumers need neither `ws` nor `@types/ws` to typecheck against this package.
 */
export interface RelaySocket {
  send(data: string, cb?: (err?: Error) => void): void;
  close(code?: number, reason?: string): void;
  terminate(): void;
  ping(): void;
  // Events used: "pong", "message" (data, isBinary), "close", "error" (err).
  on(event: string, listener: (...args: any[]) => void): unknown;
}

export interface HubStatus {
  connected: boolean;
  lastSeenAt: string | null;
  device: Hello["device"] | null;
  timezone: string | null;
  toolCount: number;
  deviceChanged: { at: string; previous: string } | null;
  pendingCalls: number;
}

/** The phone can't be reached right now (offline, busy, timed out, disconnected). Message is model-facing. */
export class PhoneUnavailableError extends Error {}
/** The phone answered, but not in the shape the protocol allows. */
export class PhoneProtocolError extends Error {}

interface Pending {
  resolve: (r: PhoneResult) => void;
  reject: (e: Error) => void;
  timer: NodeJS.Timeout;
}

interface Connection {
  ws: RelaySocket;
  ready: boolean;
  lastPongAt: number;
  /** Last time anything (pong or message) arrived from the phone on this connection. */
  lastHeardAt: number;
  /** Set when the heartbeat terminates the socket because the phone went silent. */
  timedOut: boolean;
  pending: Map<string, Pending>;
}

/** Holds the (single) connected phone, routes tool calls to it and matches results by id. */
export class DeviceHub {
  private conn: Connection | null = null;
  private manifest: Manifest | null = null;
  private lastSeenAt: Date | null = null;
  /** Set when a different device id than the cached one connects (possible stolen DEVICE_TOKEN). */
  private deviceChangedAt: { at: string; previous: string } | null = null;
  private pingTimer: NodeJS.Timeout | null = null;
  private readonly opts: Required<Omit<HubOptions, "manifestStore">> & { manifestStore?: ManifestStore };

  constructor(opts: HubOptions = {}) {
    this.opts = {
      callTimeoutMs: 25_000,
      maxConcurrentCalls: 8,
      helloTimeoutMs: 10_000,
      pingIntervalMs: 25_000,
      deadAfterMs: 60_000,
      log: console,
      ...opts,
    };
  }

  async loadCachedManifest(): Promise<void> {
    try {
      this.manifest = (await this.opts.manifestStore?.load()) ?? null;
    } catch (err) {
      this.opts.log.warn("ignoring unreadable manifest cache", err);
    }
  }

  private async persistManifest(m: Manifest): Promise<void> {
    try {
      await this.opts.manifestStore?.save(m);
    } catch (err) {
      this.opts.log.warn("could not persist manifest", err);
    }
  }

  start(): void {
    this.pingTimer ??= setInterval(() => this.heartbeat(), this.opts.pingIntervalMs);
    this.pingTimer.unref();
  }

  stop(): void {
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.pingTimer = null;
    if (this.conn) this.drop(this.conn, 1001, "server shutting down");
  }

  private heartbeat(): void {
    const c = this.conn;
    if (!c) return;
    if (Date.now() - c.lastPongAt > this.opts.deadAfterMs) {
      this.opts.log.warn("phone stopped answering pings; dropping connection");
      c.timedOut = true;
      c.ws.terminate();
      return;
    }
    c.ws.ping();
  }

  /** Take ownership of an authenticated WebSocket from the phone. */
  attach(ws: RelaySocket): void {
    const now = Date.now();
    const conn: Connection = { ws, ready: false, lastPongAt: now, lastHeardAt: now, timedOut: false, pending: new Map() };
    const helloTimer = setTimeout(() => {
      if (!conn.ready) ws.close(CloseCode.HelloTimeout, "hello not received");
    }, this.opts.helloTimeoutMs);

    ws.on("pong", () => {
      conn.lastPongAt = conn.lastHeardAt = Date.now();
      if (this.conn === conn) this.lastSeenAt = new Date(conn.lastHeardAt);
    });
    ws.on("message", (raw: { toString(): string }, isBinary: boolean) => {
      conn.lastHeardAt = Date.now();
      if (isBinary) return;
      let msg: unknown;
      try {
        msg = JSON.parse(raw.toString());
      } catch {
        return;
      }
      const type = (msg as { type?: unknown })?.type;
      if (type === "hello") {
        const hello = helloSchema.safeParse(msg);
        if (!hello.success || hello.data.protocol !== PROTOCOL_VERSION) {
          const reason = hello.success ? `unsupported protocol ${hello.data.protocol}` : "invalid hello";
          ws.close(CloseCode.BadHello, reason);
          return;
        }
        if (Buffer.byteLength(JSON.stringify(hello.data.tools)) > MAX_MANIFEST_BYTES) {
          ws.close(CloseCode.BadHello, "tool manifest too large");
          return;
        }
        clearTimeout(helloTimer);
        this.onHello(conn, hello.data);
      } else if (type === "result" && conn.ready) {
        const id = (msg as { id?: unknown }).id;
        const p = typeof id === "string" ? conn.pending.get(id) : undefined;
        if (!p) return; // late or unknown result
        conn.pending.delete(id as string);
        clearTimeout(p.timer);
        const res = resultSchema.safeParse(msg);
        if (res.success) p.resolve(res.data);
        else p.reject(new PhoneProtocolError("The phone returned a malformed result (expected one text item within size limits)."));
      }
      // Unknown message types are ignored (forward compatibility).
    });
    ws.on("close", () => {
      clearTimeout(helloTimer);
      this.failPending(conn, "phone disconnected");
      if (this.conn === conn) {
        this.conn = null;
        // A heartbeat drop means the phone has been silent for deadAfterMs: report when it was last heard
        // from, not when we gave up on it. Any other close was a live socket going away just now.
        this.lastSeenAt = conn.timedOut ? new Date(conn.lastHeardAt) : new Date();
        this.opts.log.info("phone disconnected");
      }
    });
    ws.on("error", (err: Error) => this.opts.log.warn("phone socket error", err.message));
  }

  private onHello(conn: Connection, hello: Hello): void {
    if (this.conn && this.conn !== conn) this.drop(this.conn, CloseCode.Replaced, "replaced by a newer connection");
    conn.ready = true;
    this.conn = conn;
    this.lastSeenAt = new Date();
    const previous = this.manifest?.device.id;
    if (previous && previous !== hello.device.id) {
      this.deviceChangedAt = { at: new Date().toISOString(), previous };
      this.opts.log.warn(`a different device (${hello.device.id}) replaced ${previous}; if this wasn't you, rotate DEVICE_TOKEN`);
    }
    this.manifest = { device: hello.device, timezone: hello.timezone ?? null, tools: hello.tools, receivedAt: new Date().toISOString() };
    void this.persistManifest(this.manifest);
    conn.ws.send(JSON.stringify({ type: "welcome", protocol: PROTOCOL_VERSION }));
    this.opts.log.info(`phone connected: ${hello.device.model ?? hello.device.id} with ${hello.tools.length} tools`);
  }

  private drop(conn: Connection, code: number, reason: string): void {
    this.failPending(conn, reason);
    if (this.conn === conn) this.conn = null;
    conn.ws.close(code, reason);
  }

  private failPending(conn: Connection, reason: string): void {
    for (const p of conn.pending.values()) {
      clearTimeout(p.timer);
      p.reject(new PhoneUnavailableError(reason));
    }
    conn.pending.clear();
  }

  tools(): PhoneTool[] {
    return this.manifest?.tools ?? [];
  }

  status(): HubStatus {
    return {
      connected: this.conn !== null,
      lastSeenAt: this.conn ? new Date().toISOString() : (this.lastSeenAt?.toISOString() ?? null),
      device: this.manifest?.device ?? null,
      timezone: this.manifest?.timezone ?? null,
      toolCount: this.manifest?.tools.length ?? 0,
      deviceChanged: this.deviceChangedAt,
      pendingCalls: this.conn?.pending.size ?? 0,
    };
  }

  /** Forward a tool call to the phone and wait for its result. */
  call(tool: string, args: Record<string, unknown>, timeoutMs = this.opts.callTimeoutMs): Promise<PhoneResult> {
    const conn = this.conn;
    if (!conn) {
      const seen = this.lastSeenAt ? `last seen ${this.lastSeenAt.toISOString()}` : "never connected since server start";
      return Promise.reject(new PhoneUnavailableError(`Phone is offline (${seen}). Open the app and make sure "Keep connected" is on.`));
    }
    if (conn.pending.size >= this.opts.maxConcurrentCalls) {
      return Promise.reject(new PhoneUnavailableError("Phone is busy with other requests; try again shortly."));
    }
    const id = randomUUID();
    const msg: CallMessage = { type: "call", id, tool, arguments: args, timeoutMs };
    return new Promise<PhoneResult>((resolve, reject) => {
      const timer = setTimeout(() => {
        conn.pending.delete(id);
        reject(new PhoneUnavailableError(`Phone did not answer within ${Math.round(timeoutMs / 1000)}s.`));
      }, timeoutMs);
      conn.pending.set(id, { resolve, reject, timer });
      conn.ws.send(JSON.stringify(msg), (err) => {
        if (!err) return;
        clearTimeout(timer);
        conn.pending.delete(id);
        reject(new PhoneUnavailableError(`Could not reach phone: ${err.message}`));
      });
    });
  }
}
