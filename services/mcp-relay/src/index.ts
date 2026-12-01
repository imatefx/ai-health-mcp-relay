import { createApp } from "./broker.js";
import { config } from "./config.js";
import { loadSigningKey } from "./auth/signing-key.js";

const { broker } = await createApp({
  port: config.port,
  publicUrl: config.publicUrl,
  deviceToken: config.deviceToken,
  adminPassword: config.adminPassword,
  staticMcpToken: config.staticMcpToken,
  signingKey: await loadSigningKey(config.dataDir),
  dataDir: config.dataDir,
  trustProxy: config.trustProxy,
  redirectHosts: config.redirectHosts,
  redirectSchemes: config.redirectSchemes,
});
await broker.start();
broker.logger.info(`mcp-relay ready — MCP: ${new URL("/mcp", config.publicUrl).href}  phone: ${new URL("/device/ws", config.publicUrl).href}`);
