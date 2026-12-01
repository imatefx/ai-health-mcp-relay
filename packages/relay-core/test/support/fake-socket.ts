import { EventEmitter } from "node:events";
import type { RelaySocket } from "../../src/index.js";

/**
 * In-memory stand-in for a server-side `ws` WebSocket. Records what the hub sends and how it closes
 * the socket, and lets tests play the phone's side (messages, pongs, disconnects).
 *
 * Like `ws`, close()/terminate() end in a single "close" event; later calls are no-ops.
 */
export class FakeSocket extends EventEmitter implements RelaySocket {
  readonly sent: string[] = [];
  closed: { code?: number; reason?: string } | null = null;
  terminated = false;
  pings = 0;
  /** When set, send() reports this error through its callback (like a broken pipe). */
  sendError: Error | null = null;

  send(data: string, cb?: (err?: Error) => void): void {
    this.sent.push(data);
    cb?.(this.sendError ?? undefined);
  }

  close(code?: number, reason?: string): void {
    if (this.closed) return;
    this.closed = { code, reason };
    this.emit("close", code, Buffer.from(reason ?? ""));
  }

  terminate(): void {
    if (this.closed) return;
    this.terminated = true;
    this.closed = { code: 1006, reason: "" };
    this.emit("close", 1006, Buffer.alloc(0));
  }

  ping(): void {
    this.pings++;
  }

  // --- phone side ---

  /** Deliver a JSON text frame from the phone. ws hands listeners a Buffer, so do the same. */
  receive(msg: unknown, isBinary = false): void {
    this.emit("message", Buffer.from(typeof msg === "string" ? msg : JSON.stringify(msg)), isBinary);
  }

  pong(): void {
    this.emit("pong");
  }

  /** Remote side went away (network drop / app killed). */
  disconnect(code = 1006): void {
    if (this.closed) return;
    this.closed = { code, reason: "remote" };
    this.emit("close", code, Buffer.alloc(0));
  }

  /** Parsed frames the hub sent. */
  messages(): Array<Record<string, unknown>> {
    return this.sent.map((s) => JSON.parse(s) as Record<string, unknown>);
  }

  /** Parsed `call` frames the hub sent. */
  calls(): Array<{ type: "call"; id: string; tool: string; arguments: Record<string, unknown>; timeoutMs: number }> {
    return this.messages().filter((m) => m.type === "call") as never;
  }
}

export const tool = (name: string, extra: Record<string, unknown> = {}) => ({ name, inputSchema: { type: "object" }, ...extra });

export function hello(over: Record<string, unknown> = {}) {
  return {
    type: "hello",
    protocol: 1,
    device: { id: "phone-1", model: "SM-S928B", appVersion: "0.2.0" },
    timezone: "Asia/Kolkata",
    tools: [tool("get_sleep_sessions"), tool("get_daily_summaries")],
    ...over,
  };
}

export const textResult = (id: string, text: string, extra: Record<string, unknown> = {}) => ({
  type: "result",
  id,
  content: [{ type: "text", text }],
  ...extra,
});

/** A log sink that records instead of printing. */
export function recordingLog() {
  const info: unknown[][] = [];
  const warn: unknown[][] = [];
  return {
    info: (...a: unknown[]) => void info.push(a),
    warn: (...a: unknown[]) => void warn.push(a),
    infoLines: info,
    warnLines: warn,
  };
}
