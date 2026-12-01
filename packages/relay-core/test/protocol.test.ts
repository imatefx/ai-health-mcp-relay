import { describe, expect, it } from "vitest";
import { CloseCode, helloSchema, MAX_MANIFEST_BYTES, MAX_RESULT_TEXT, PROTOCOL_VERSION, resultSchema, toolSchema } from "../src/index.js";
import { hello, textResult, tool } from "./support/fake-socket.js";

describe("protocol constants", () => {
  it("match docs/relay-protocol.md", () => {
    expect(PROTOCOL_VERSION).toBe(1);
    expect(CloseCode).toEqual({ Replaced: 4000, HelloTimeout: 4001, BadHello: 4002 });
    expect(MAX_MANIFEST_BYTES).toBe(256 * 1024);
    expect(MAX_RESULT_TEXT).toBe(600 * 1024);
  });
});

describe("toolSchema", () => {
  it.each(["a", "get_sleep_sessions", "A-b_9", "x".repeat(64)])("accepts name %j", (name) => {
    expect(toolSchema.safeParse(tool(name)).success).toBe(true);
  });

  it.each(["", "x".repeat(65), "has space", "dot.name", "slash/name", "ünïcode", "semi;colon"])("rejects name %j", (name) => {
    expect(toolSchema.safeParse(tool(name)).success).toBe(false);
  });

  it("enforces title and description length limits", () => {
    expect(toolSchema.safeParse(tool("t", { title: "x".repeat(128) })).success).toBe(true);
    expect(toolSchema.safeParse(tool("t", { title: "x".repeat(129) })).success).toBe(false);
    expect(toolSchema.safeParse(tool("t", { description: "x".repeat(2048) })).success).toBe(true);
    expect(toolSchema.safeParse(tool("t", { description: "x".repeat(2049) })).success).toBe(false);
    expect(toolSchema.safeParse(tool("t", { annotations: { title: "x".repeat(129) } })).success).toBe(false);
  });

  it("requires an object inputSchema but keeps its other keys verbatim", () => {
    expect(toolSchema.safeParse({ name: "t" }).success).toBe(false);
    expect(toolSchema.safeParse({ name: "t", inputSchema: { type: "string" } }).success).toBe(false);
    const schema = { type: "object", properties: { from: { type: "string", format: "date" } }, required: ["from"] };
    expect(toolSchema.parse({ name: "t", inputSchema: schema }).inputSchema).toEqual(schema);
  });

  it("strips unknown top-level and annotation keys", () => {
    const parsed = toolSchema.parse({
      name: "t",
      inputSchema: { type: "object" },
      _meta: { x: 1 },
      annotations: { readOnlyHint: true, openWorldHint: false, idempotentHint: true, destructiveHint: false, title: "T", sneaky: "y" },
    });
    expect(parsed).toEqual({
      name: "t",
      inputSchema: { type: "object" },
      annotations: { readOnlyHint: true, openWorldHint: false, idempotentHint: true, destructiveHint: false, title: "T" },
    });
  });

  it("rejects non-boolean hints", () => {
    expect(toolSchema.safeParse(tool("t", { annotations: { readOnlyHint: "true" } })).success).toBe(false);
  });
});

describe("helloSchema", () => {
  it("accepts the documented example", () => {
    expect(helloSchema.parse(hello())).toMatchObject({ type: "hello", protocol: 1, device: { id: "phone-1" } });
  });

  it("accepts null/absent optional device fields and timezone", () => {
    expect(helloSchema.safeParse(hello({ device: { id: "p", model: null, appVersion: null }, timezone: null })).success).toBe(true);
    expect(helloSchema.safeParse(hello({ device: { id: "p" }, timezone: undefined })).success).toBe(true);
  });

  it("parses any integer protocol (version check is the hub's job)", () => {
    expect(helloSchema.safeParse(hello({ protocol: 99 })).success).toBe(true);
    expect(helloSchema.safeParse(hello({ protocol: "1" })).success).toBe(false);
  });

  it.each([
    ["wrong type", { type: "Hello" }],
    ["device id too long", { device: { id: "x".repeat(129) } }],
    ["model too long", { device: { id: "p", model: "x".repeat(129) } }],
    ["appVersion too long", { device: { id: "p", appVersion: "x".repeat(65) } }],
    ["timezone too long", { timezone: "x".repeat(65) }],
    ["more than 100 tools", { tools: Array.from({ length: 101 }, (_, i) => tool(`t${i}`)) }],
    ["missing tools", { tools: undefined }],
  ])("rejects %s", (_label, over) => {
    expect(helloSchema.safeParse(hello(over)).success).toBe(false);
  });

  it("accepts exactly 100 tools and the length boundaries", () => {
    expect(helloSchema.safeParse(hello({ tools: Array.from({ length: 100 }, (_, i) => tool(`t${i}`)) })).success).toBe(true);
    expect(helloSchema.safeParse(hello({ device: { id: "x".repeat(128), model: "m".repeat(128), appVersion: "v".repeat(64) }, timezone: "z".repeat(64) })).success).toBe(true);
  });
});

describe("resultSchema", () => {
  it("accepts one text item, with and without isError", () => {
    expect(resultSchema.parse(textResult("id", "ok"))).toEqual(textResult("id", "ok"));
    expect(resultSchema.parse(textResult("id", "no", { isError: true })).isError).toBe(true);
  });

  it("accepts text exactly at MAX_RESULT_TEXT and rejects one character more", () => {
    expect(resultSchema.safeParse(textResult("id", "x".repeat(MAX_RESULT_TEXT))).success).toBe(true);
    expect(resultSchema.safeParse(textResult("id", "x".repeat(MAX_RESULT_TEXT + 1))).success).toBe(false);
  });

  it("strips extra keys on the text item so nothing but text reaches the client", () => {
    const parsed = resultSchema.parse({ type: "result", id: "i", content: [{ type: "text", text: "t", annotations: { audience: ["user"] } }] });
    expect(parsed.content[0]).toEqual({ type: "text", text: "t" });
  });

  it.each([
    ["no content", { type: "result", id: "i" }],
    ["zero items", { type: "result", id: "i", content: [] }],
    ["two items", { type: "result", id: "i", content: [{ type: "text", text: "a" }, { type: "text", text: "b" }] }],
    ["resource link", { type: "result", id: "i", content: [{ type: "resource_link", uri: "file:///etc/passwd", name: "x" }] }],
    ["text not a string", { type: "result", id: "i", content: [{ type: "text", text: 1 }] }],
    ["id too long", textResult("x".repeat(65), "t")],
    ["numeric id", { ...textResult("i", "t"), id: 1 }],
    ["wrong type", { ...textResult("i", "t"), type: "call" }],
  ])("rejects %s", (_label, msg) => {
    expect(resultSchema.safeParse(msg).success).toBe(false);
  });
});
