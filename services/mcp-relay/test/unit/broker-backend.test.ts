import { describe, expect, it, vi } from "vitest";
import { Errors, type ServiceBroker } from "moleculer";
import { PhoneUnavailableError } from "@imatefx/health-mcp-relay-core";
import { brokerBackend } from "../../src/services/broker-backend.js";

function fakeBroker(call: (action: string, params?: unknown) => Promise<unknown>) {
  const broker = { call: vi.fn(call), logger: { error: vi.fn() } };
  return { broker, backend: brokerBackend(broker as unknown as ServiceBroker) };
}

describe("brokerBackend", () => {
  it("maps tools/status/call onto the relay.* actions", async () => {
    const { broker, backend } = fakeBroker(async (action) => ({ action }));
    expect(await backend.tools()).toEqual({ action: "relay.tools" });
    expect(await backend.status()).toEqual({ action: "relay.status" });
    expect(await backend.call("get_sleep_sessions", { from: "2026-01-01" })).toEqual({ action: "relay.call" });
    expect(broker.call).toHaveBeenLastCalledWith("relay.call", { tool: "get_sleep_sessions", arguments: { from: "2026-01-01" } });
  });

  it("restores PhoneUnavailableError from the retryable Moleculer error relay.service throws", async () => {
    const { backend } = fakeBroker(async () => {
      throw new Errors.MoleculerRetryableError("Phone is offline", 503, "PHONE_UNAVAILABLE");
    });
    const err = await backend.call("t", {}).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PhoneUnavailableError);
    expect((err as Error).message).toBe("Phone is offline");
  });

  it("also restores it from a protocol failure (502, same type)", async () => {
    const { backend } = fakeBroker(async () => {
      throw new Errors.MoleculerError("bad result frame", 502, "PHONE_UNAVAILABLE");
    });
    await expect(backend.call("t", {})).rejects.toBeInstanceOf(PhoneUnavailableError);
  });

  it("passes any other error through unchanged", async () => {
    const original = new Errors.ValidationError("Invalid relay call", "INVALID_PARAMS", {});
    const { backend } = fakeBroker(async () => {
      throw original;
    });
    await expect(backend.call("t", {})).rejects.toBe(original);
    const plain = new Error("boom");
    const { backend: b2 } = fakeBroker(async () => {
      throw plain;
    });
    await expect(b2.call("t", {})).rejects.toBe(plain);
    const { backend: b3 } = fakeBroker(async () => {
      throw "string thrown";
    });
    await expect(b3.call("t", {})).rejects.toBe("string thrown");
  });

  it("does not map errors from tools/status (only call is mapped)", async () => {
    const err = new Errors.MoleculerRetryableError("x", 503, "PHONE_UNAVAILABLE");
    const { backend } = fakeBroker(async () => {
      throw err;
    });
    await expect(backend.tools()).rejects.toBe(err);
  });

  it("logs through the broker logger", () => {
    const { broker, backend } = fakeBroker(async () => undefined);
    const e = new Error("x");
    backend.logError?.("MCP failed", e);
    expect(broker.logger.error).toHaveBeenCalledWith("MCP failed", e);
  });
});
