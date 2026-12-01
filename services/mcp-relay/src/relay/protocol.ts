// Zod mirror of docs/relay-protocol.md. Change both together.
import { z } from "zod";

export const PROTOCOL_VERSION = 1;

export const CloseCode = {
  Replaced: 4000,
  HelloTimeout: 4001,
  BadHello: 4002,
} as const;

/** MCP Tool definition as sent by the phone; passed through to tools/list. */
// Unknown keys are stripped (not passed through) so a compromised phone can't smuggle extra fields to clients.
export const toolSchema = z.object({
  name: z.string().regex(/^[a-zA-Z0-9_-]{1,64}$/),
  title: z.string().max(128).optional(),
  description: z.string().max(2048).optional(),
  inputSchema: z.looseObject({ type: z.literal("object") }),
  annotations: z
    .object({
      title: z.string().max(128).optional(),
      readOnlyHint: z.boolean().optional(),
      openWorldHint: z.boolean().optional(),
      idempotentHint: z.boolean().optional(),
      destructiveHint: z.boolean().optional(),
    })
    .optional(),
});

/** Upper bound on the serialized tool manifest. */
export const MAX_MANIFEST_BYTES = 256 * 1024;
/** Upper bound on one tool result's text (protocol doc says results stay under ~512 KiB). */
export const MAX_RESULT_TEXT = 600 * 1024;
export type PhoneTool = z.infer<typeof toolSchema>;

export const helloSchema = z.object({
  type: z.literal("hello"),
  protocol: z.number().int(),
  device: z.object({
    id: z.string().min(1).max(128),
    model: z.string().max(128).nullish(),
    appVersion: z.string().max(64).nullish(),
  }),
  timezone: z.string().max(64).nullish(),
  tools: z.array(toolSchema).max(100),
});
export type Hello = z.infer<typeof helloSchema>;

export const resultSchema = z.object({
  type: z.literal("result"),
  id: z.string().max(64),
  // Exactly one text item, as the protocol requires: no images/resources/links from the phone.
  content: z.tuple([z.object({ type: z.literal("text"), text: z.string().max(MAX_RESULT_TEXT) })]),
  isError: z.boolean().optional(),
});
export type PhoneResult = z.infer<typeof resultSchema>;

export interface CallMessage {
  type: "call";
  id: string;
  tool: string;
  arguments: Record<string, unknown>;
  timeoutMs: number;
}
