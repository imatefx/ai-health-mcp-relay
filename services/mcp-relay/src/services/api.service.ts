import type { IncomingMessage, Server as HttpServer } from "node:http";
import { createServer } from "node:http";
import { timingSafeEqual } from "node:crypto";
import type { Duplex } from "node:stream";
import type { ServiceBroker, ServiceSchema } from "moleculer";
import express, { type Request, type Response } from "express";
import { WebSocketServer } from "ws";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { getOAuthProtectedResourceMetadataUrl, mcpAuthRouter } from "@modelcontextprotocol/sdk/server/auth/router.js";
import { requireBearerAuth } from "@modelcontextprotocol/sdk/server/auth/middleware/bearerAuth.js";
import { buildMcpServer, type DeviceHub } from "@imatefx/health-mcp-relay-core";
import { brokerBackend } from "./broker-backend.js";
import { SCOPE, type RelayOAuthProvider } from "../auth/provider.js";
import { messagePage } from "../auth/pages.js";

const MAX_WS_FRAME = 8 * 1024 * 1024;
export const DEVICE_WS_PATH = "/device/ws";
export const MCP_PATH = "/mcp";

export interface ApiOptions {
  port: number;
  /** Public base URL, e.g. https://health.example.com — OAuth issuer and MCP resource derive from it. */
  publicUrl: URL;
  deviceToken: string;
  hub: DeviceHub;
  oauth: RelayOAuthProvider;
  /** Express "trust proxy" setting: hop count, true, or a named/CIDR list (for client IPs / rate limits). */
  trustProxy?: number | boolean | string;
}

function bearerMatches(req: IncomingMessage, expected: string): boolean {
  const m = /^Bearer\s+(.+)$/i.exec(req.headers.authorization ?? "");
  if (!m) return false;
  const a = Buffer.from(m[1].trim());
  const b = Buffer.from(expected);
  return a.length === b.length && timingSafeEqual(a, b);
}

const rpcError = (res: Response, status: number, message: string) =>
  res.status(status).json({ jsonrpc: "2.0", error: { code: -32000, message }, id: null });

export function buildHttpApp(broker: ServiceBroker, opts: ApiOptions): express.Express {
  const app = express();
  app.disable("x-powered-by");
  app.set("trust proxy", opts.trustProxy ?? false);

  const mcpUrl = new URL(MCP_PATH, opts.publicUrl);
  const backend = brokerBackend(broker);

  // OAuth 2.1 authorization server: /.well-known/oauth-authorization-server, /.well-known/oauth-protected-resource/mcp,
  // /authorize, /token, /register (dynamic client registration), /revoke.
  app.use(
    mcpAuthRouter({
      provider: opts.oauth,
      issuerUrl: opts.publicUrl,
      resourceServerUrl: mcpUrl,
      scopesSupported: [SCOPE],
      resourceName: "AI Health MCP Relay",
    }),
  );

  // Consent form submission from the page rendered by provider.authorize().
  app.post("/oauth/login", express.urlencoded({ extended: false, limit: "8kb" }), async (req: Request, res: Response) => {
    const body = req.body as Record<string, string | undefined>;
    const outcome = await opts.oauth.completeLogin({
      requestId: body.request_id ?? "",
      password: body.password ?? "",
      decision: body.decision ?? "",
      ip: req.ip ?? "unknown",
    });
    res.set({ "Cache-Control": "no-store", "X-Frame-Options": "DENY" });
    if (outcome.kind === "redirect") return res.redirect(302, outcome.url);
    if (outcome.kind === "retry") return res.status(outcome.status).type("html").send(outcome.html);
    return res.status(400).type("html").send(messagePage("Request expired", "This sign-in request has expired. Start the connection again from your AI client."));
  });

  // MCP endpoint: bearer auth runs before any body parsing.
  const auth = requireBearerAuth({
    verifier: opts.oauth,
    requiredScopes: [SCOPE],
    resourceMetadataUrl: getOAuthProtectedResourceMetadataUrl(mcpUrl),
  });
  app.post(MCP_PATH, auth, express.json({ limit: "1mb" }), async (req: Request, res: Response) => {
    const server = buildMcpServer(backend);
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined });
    res.on("close", () => {
      void transport.close();
      void server.close();
    });
    try {
      await server.connect(transport);
      await transport.handleRequest(req, res, req.body);
    } catch (err) {
      broker.logger.error("MCP request failed", err);
      if (!res.headersSent) rpcError(res, 500, "Internal server error");
    }
  });
  // Stateless server: no standalone SSE stream, no sessions to delete.
  app.all(MCP_PATH, auth, (_req: Request, res: Response) => {
    res.set("Allow", "POST");
    rpcError(res, 405, "Method not allowed");
  });

  app.get("/healthz", (_req: Request, res: Response) => {
    // Deliberately says nothing about the phone: presence is health-adjacent data.
    res.json({ ok: true });
  });

  return app;
}

/** Moleculer service owning the HTTP server: OAuth + MCP over HTTP, and the phone's WebSocket upgrade. */
export function createApiService(opts: ApiOptions): ServiceSchema {
  let server: HttpServer | null = null;
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_WS_FRAME });

  return {
    name: "api",
    async started() {
      const broker = (this as unknown as { broker: ServiceBroker }).broker;
      server = createServer(buildHttpApp(broker, opts));
      server.on("upgrade", (req: IncomingMessage, socket: Duplex, head: Buffer) => {
        const reject = (status: number, text: string) =>
          socket.end(`HTTP/1.1 ${status} ${text}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
        const pathname = new URL(req.url ?? "/", "http://x").pathname;
        if (pathname !== DEVICE_WS_PATH) return reject(404, "Not Found");
        if (!bearerMatches(req, opts.deviceToken)) return reject(401, "Unauthorized");
        wss.handleUpgrade(req, socket, head, (ws) => opts.hub.attach(ws));
      });
      await new Promise<void>((resolve, reject) => {
        server!.once("error", reject);
        server!.listen(opts.port, () => resolve());
      });
      broker.logger.info(`HTTP listening on :${(server.address() as { port: number }).port}`);
    },
    async stopped() {
      for (const client of wss.clients) client.terminate();
      await new Promise<void>((r) => wss.close(() => r()));
      if (server) {
        server.closeAllConnections();
        await new Promise<void>((r) => server!.close(() => r()));
      }
    },
  };
}
