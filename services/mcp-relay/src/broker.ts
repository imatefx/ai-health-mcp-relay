import { ServiceBroker, type BrokerOptions } from "moleculer";
import { DeviceHub, fileManifestStore, type HubOptions } from "@imatefx/health-mcp-relay-core";
import { createApiService, MCP_PATH } from "./services/api.service.js";
import { createRelayService } from "./services/relay.service.js";
import { RelayOAuthProvider } from "./auth/provider.js";
import { AuthStore } from "./auth/store.js";

export interface AppOptions {
  port: number;
  publicUrl: URL;
  deviceToken: string;
  adminPassword: string;
  signingKey: Uint8Array;
  staticMcpToken?: string;
  /** Persist manifest + OAuth state here; omit for memory-only (tests). */
  dataDir?: string;
  trustProxy?: number | boolean | string;
  /** Allowed https redirect hosts for OAuth clients (default claude.ai, claude.com). */
  redirectHosts?: string[];
  redirectSchemes?: string[];
  hub?: HubOptions;
  broker?: BrokerOptions;
}

export async function createApp(opts: AppOptions) {
  const broker = new ServiceBroker({
    nodeID: `mcp-relay-${process.pid}`,
    logger: { type: "Console", options: { level: process.env.LOG_LEVEL ?? "info", formatter: "short" } },
    ...opts.broker,
  });
  const hub = new DeviceHub({
    manifestStore: opts.dataDir ? fileManifestStore(opts.dataDir) : undefined,
    log: { info: (m) => broker.logger.info(m), warn: (...a) => broker.logger.warn(...a) },
    ...opts.hub,
  });
  await hub.loadCachedManifest();
  const oauth = new RelayOAuthProvider({
    store: await AuthStore.open(opts.dataDir),
    issuer: opts.publicUrl,
    resource: new URL(MCP_PATH, opts.publicUrl),
    adminPassword: opts.adminPassword,
    signingKey: opts.signingKey,
    staticToken: opts.staticMcpToken,
    redirectHosts: opts.redirectHosts ?? ["claude.ai", "claude.com"],
    redirectSchemes: opts.redirectSchemes,
  });
  broker.createService(createRelayService(hub));
  broker.createService(
    createApiService({ port: opts.port, publicUrl: opts.publicUrl, deviceToken: opts.deviceToken, hub, oauth, trustProxy: opts.trustProxy }),
  );
  return { broker, hub, oauth };
}
