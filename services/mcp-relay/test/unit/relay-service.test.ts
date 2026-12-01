import { afterEach, describe, expect, it, vi } from "vitest";
import { Errors, ServiceBroker } from "moleculer";
import { PhoneProtocolError, PhoneUnavailableError, type DeviceHub } from "@imatefx/health-mcp-relay-core";
import { createRelayService } from "../../src/services/relay.service.js";
import { brokerBackend } from "../../src/services/broker-backend.js";

/** An in-process broker (no transporter, no HTTP) hosting relay.service over a scripted hub. */
async function setup(call: (tool: string, args: Record<string, unknown>) => Promise<unknown>, requestTimeout = 0) {
  const hub = {
    start: vi.fn(),
    stop: vi.fn(),
    status: vi.fn(() => ({ connected: true })),
    tools: vi.fn(() => [{ name: "t" }]),
    call: vi.fn(call),
  };
  const broker = new ServiceBroker({ logger: false, nodeID: `unit-${Math.random()}`, requestTimeout });
  broker.createService(createRelayService(hub as unknown as DeviceHub));
  await broker.start();
  brokers.push(broker);
  return { broker, hub };
}
const brokers: ServiceBroker[] = [];
afterEach(async () => {
  while (brokers.length) await brokers.pop()!.stop();
});

describe("relay.service", () => {
  it("starts the hub with the broker and stops it with the broker", async () => {
    const { broker, hub } = await setup(async () => ({ content: [] }));
    expect(hub.start).toHaveBeenCalledOnce();
    await broker.stop();
    brokers.pop();
    expect(hub.stop).toHaveBeenCalledOnce();
  });

  it("exposes status and tools", async () => {
    const { broker } = await setup(async () => ({ content: [] }));
    expect(await broker.call("relay.status")).toEqual({ connected: true });
    expect(await broker.call("relay.tools")).toEqual([{ name: "t" }]);
  });

  it("forwards calls, defaulting arguments to {}", async () => {
    const { broker, hub } = await setup(async () => ({ content: [{ type: "text", text: "ok" }] }));
    expect(await broker.call("relay.call", { tool: "get_x" })).toEqual({ content: [{ type: "text", text: "ok" }] });
    expect(hub.call).toHaveBeenCalledWith("get_x", {});
  });

  it.each([
    ["missing tool", { arguments: {} }],
    ["empty tool", { tool: "" }],
    ["non-object arguments", { tool: "t", arguments: [1, 2] }],
  ])("rejects %s with a ValidationError and never reaches the hub", async (_l, params) => {
    const { broker, hub } = await setup(async () => ({ content: [] }));
    const err = await broker.call("relay.call", params).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(Errors.ValidationError);
    expect((err as Errors.MoleculerError).type).toBe("INVALID_PARAMS");
    expect(hub.call).not.toHaveBeenCalled();
  });

  it("maps PhoneUnavailableError to a retryable 503 PHONE_UNAVAILABLE", async () => {
    const { broker } = await setup(async () => {
      throw new PhoneUnavailableError("No phone connected");
    });
    const err = (await broker.call("relay.call", { tool: "t" }).catch((e: unknown) => e)) as Errors.MoleculerError;
    expect(err).toBeInstanceOf(Errors.MoleculerRetryableError);
    expect(err).toMatchObject({ code: 503, type: "PHONE_UNAVAILABLE", message: "No phone connected", retryable: true });
  });

  it("maps PhoneProtocolError to a non-retryable 502 PHONE_UNAVAILABLE", async () => {
    const { broker } = await setup(async () => {
      throw new PhoneProtocolError("Malformed result");
    });
    const err = (await broker.call("relay.call", { tool: "t" }).catch((e: unknown) => e)) as Errors.MoleculerError;
    expect(err).not.toBeInstanceOf(Errors.MoleculerRetryableError);
    expect(err).toMatchObject({ code: 502, type: "PHONE_UNAVAILABLE", message: "Malformed result" });
  });

  it("passes unexpected hub errors through", async () => {
    const { broker } = await setup(async () => {
      throw new Error("kaboom");
    });
    await expect(broker.call("relay.call", { tool: "t" })).rejects.toThrow("kaboom");
  });

  it("round-trips through brokerBackend back to PhoneUnavailableError", async () => {
    const { broker } = await setup(async () => {
      throw new PhoneUnavailableError("offline");
    });
    await expect(brokerBackend(broker).call("t", {})).rejects.toBeInstanceOf(PhoneUnavailableError);
  });

  it("opts relay.call out of the broker-wide request timeout, leaving the hub's per-call timeout in charge", async () => {
    const slow = () => new Promise<{ content: [] }>((r) => setTimeout(() => r({ content: [] }), 60));
    const { broker } = await setup(slow, 10);
    await expect(broker.call("relay.call", { tool: "t" })).resolves.toEqual({ content: [] });
    // Control: the same broker does time out other slow work, so the 10ms limit is really active.
    broker.createService({ name: "slowpoke", actions: { run: () => slow() } });
    await broker.waitForServices("slowpoke");
    await expect(broker.call("slowpoke.run")).rejects.toBeInstanceOf(Errors.RequestTimeoutError);
  });
});
