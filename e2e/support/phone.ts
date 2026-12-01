// A simulated phone speaking docs/relay-protocol.md over a real WebSocket. It owns no relay internals:
// everything it knows comes from the wire.
import { EventEmitter } from "node:events";
import WebSocket from "ws";

export interface PhoneToolDef {
  name: string;
  title?: string;
  description?: string;
  inputSchema: { type: "object"; [k: string]: unknown };
  annotations?: Record<string, unknown>;
}

export interface CallMessage {
  type: "call";
  id: string;
  tool: string;
  arguments: Record<string, unknown>;
  timeoutMs: number;
}

/** What the phone sends back for a call. `raw` bypasses the normal result framing (malformed results). */
export type PhoneReply = { text: string; isError?: boolean; delayMs?: number } | { raw: unknown; delayMs?: number } | { hold: Promise<void>; text: string };

export type CallHandler = (call: CallMessage) => PhoneReply;

export interface PhoneOptions {
  /** http(s) base URL of the relay; the WebSocket URL is derived from it. */
  baseUrl: string;
  token: string;
  deviceId: string;
  model?: string;
  appVersion?: string;
  timezone?: string;
  tools: PhoneToolDef[];
  handler: CallHandler;
  /** Reconnect with backoff after an unexpected close (like the app's RelayConnection). Default false. */
  reconnect?: boolean;
  /** Override the hello (e.g. to send an invalid one). */
  hello?: () => unknown;
}

export interface CloseEvent {
  code: number;
  reason: string;
}

/** Close codes after which the app must not reconnect on its own (protocol: replaced / rejected). */
const TERMINAL_CODES = new Set([4000, 4002]);

export class SimulatedPhone extends EventEmitter {
  readonly calls: CallMessage[] = [];
  readonly closes: CloseEvent[] = [];
  welcomes = 0;
  unexpected: number | null = null;
  private ws: WebSocket | null = null;
  private stopped = false;
  private backoffMs = 100;

  constructor(private readonly opts: PhoneOptions) {
    super();
  }

  get wsUrl(): string {
    return `${this.opts.baseUrl.replace(/^http/, "ws")}/device/ws`;
  }

  hello(): unknown {
    if (this.opts.hello) return this.opts.hello();
    return {
      type: "hello",
      protocol: 1,
      device: { id: this.opts.deviceId, model: this.opts.model ?? "SM-S928B", appVersion: this.opts.appVersion ?? "0.2.0" },
      timezone: this.opts.timezone ?? "Asia/Kolkata",
      tools: this.opts.tools,
    };
  }

  /** Opens the socket and resolves on the server's `welcome` (or rejects on an upgrade failure/close). */
  connect(): Promise<void> {
    this.stopped = false;
    return new Promise((ok, fail) => {
      const ws = new WebSocket(this.wsUrl, { headers: { Authorization: `Bearer ${this.opts.token}` } });
      this.ws = ws;
      let welcomed = false;
      ws.on("unexpected-response", (_req, res) => {
        this.unexpected = res.statusCode ?? 0;
        fail(new Error(`upgrade rejected with HTTP ${res.statusCode}`));
        ws.terminate();
      });
      ws.on("error", (err) => {
        if (!welcomed) fail(err);
      });
      ws.on("open", () => ws.send(JSON.stringify(this.hello())));
      ws.on("message", (raw) => {
        const msg = JSON.parse(raw.toString()) as { type?: string };
        if (msg.type === "welcome") {
          welcomed = true;
          this.welcomes++;
          this.backoffMs = 100;
          this.emit("welcome", msg);
          ok();
        } else if (msg.type === "call") {
          const call = msg as CallMessage;
          this.calls.push(call);
          this.emit("call", call);
          void this.answer(ws, call);
        }
        // Unknown types are ignored, as the protocol requires.
      });
      ws.on("close", (code, reasonBuf) => {
        const ev = { code, reason: reasonBuf.toString() };
        this.closes.push(ev);
        this.emit("close", ev);
        if (this.ws === ws) this.ws = null;
        if (!welcomed) fail(new Error(`closed before welcome: ${code} ${ev.reason}`));
        if (this.opts.reconnect && !this.stopped && !TERMINAL_CODES.has(code)) this.scheduleReconnect();
      });
    });
  }

  private scheduleReconnect(): void {
    const delay = this.backoffMs;
    this.backoffMs = Math.min(this.backoffMs * 2, 1_000);
    setTimeout(() => {
      if (this.stopped) return;
      this.connect().catch(() => {
        // close handler schedules the next attempt
      });
    }, delay).unref();
  }

  private async answer(ws: WebSocket, call: CallMessage): Promise<void> {
    const reply = this.opts.handler(call);
    if ("hold" in reply) await reply.hold;
    if ("delayMs" in reply && reply.delayMs) await new Promise((r) => setTimeout(r, reply.delayMs));
    if (ws.readyState !== WebSocket.OPEN) return;
    if ("raw" in reply) return ws.send(JSON.stringify(reply.raw));
    ws.send(
      JSON.stringify({
        type: "result",
        id: call.id,
        content: [{ type: "text", text: reply.text }],
        ...("isError" in reply && reply.isError ? { isError: true } : {}),
      }),
    );
  }

  /** Sends an arbitrary frame (e.g. a forward-compatible unknown message type). */
  send(msg: unknown): void {
    this.ws?.send(JSON.stringify(msg));
  }

  get connected(): boolean {
    return this.ws?.readyState === WebSocket.OPEN;
  }

  /** Waits for the next event of [name] matching [pred]. */
  waitFor<T>(name: string, pred: (v: T) => boolean = () => true, timeoutMs = 15_000): Promise<T> {
    return new Promise((ok, fail) => {
      const timer = setTimeout(() => {
        this.off(name, on);
        fail(new Error(`timed out waiting for phone event '${name}'`));
      }, timeoutMs);
      const on = (v: T) => {
        if (!pred(v)) return;
        clearTimeout(timer);
        this.off(name, on);
        ok(v);
      };
      this.on(name, on);
    });
  }

  /** Closes the socket for good (no reconnect) and waits for the close to complete. */
  async stop(): Promise<void> {
    this.stopped = true;
    const ws = this.ws;
    if (!ws || ws.readyState === WebSocket.CLOSED) return;
    const closed = new Promise<void>((r) => ws.once("close", () => r()));
    ws.close(1000, "bye");
    await closed;
  }
}
