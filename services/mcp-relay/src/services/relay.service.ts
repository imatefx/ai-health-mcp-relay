import type { Context, ServiceSchema } from "moleculer";
import { Errors } from "moleculer";
import { z } from "zod";
import { PhoneProtocolError, PhoneUnavailableError, type DeviceHub } from "@imatefx/health-mcp-relay-core";

const callParams = z.object({
  tool: z.string().min(1),
  arguments: z.record(z.string(), z.unknown()).default({}),
});

/** Moleculer face of the DeviceHub: other services reach the phone through `relay.*` actions. */
export function createRelayService(hub: DeviceHub): ServiceSchema {
  return {
    name: "relay",
    actions: {
      status: { handler: () => hub.status() },
      tools: { handler: () => hub.tools() },
      call: {
        // The hub enforces its own per-call timeout; disable Moleculer's so it can't fire first.
        timeout: 0,
        async handler(ctx: Context<unknown>) {
          const p = callParams.safeParse(ctx.params);
          if (!p.success) throw new Errors.ValidationError("Invalid relay call", "INVALID_PARAMS", z.treeifyError(p.error));
          try {
            return await hub.call(p.data.tool, p.data.arguments);
          } catch (err) {
            if (err instanceof PhoneUnavailableError) throw new Errors.MoleculerRetryableError(err.message, 503, "PHONE_UNAVAILABLE");
            if (err instanceof PhoneProtocolError) throw new Errors.MoleculerError(err.message, 502, "PHONE_UNAVAILABLE");
            throw err;
          }
        },
      },
    },
    started() {
      hub.start();
    },
    stopped() {
      hub.stop();
    },
  } as ServiceSchema;
}
