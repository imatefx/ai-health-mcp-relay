// Thin wrappers around the docker CLI. The suite only ever talks to the relay over the network;
// docker is used solely to build, start, stop and inspect the container.
import { execFile, execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { createServer } from "node:net";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const execFileP = promisify(execFile);

export const REPO_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
export const IMAGE = process.env.E2E_IMAGE ?? "mcp-relay:e2e";

/** Why docker can't be used here, or null when it can. Synchronous so `describe.skipIf` can use it. */
export function dockerUnavailableReason(): string | null {
  try {
    execFileSync("docker", ["info", "--format", "{{.ServerVersion}}"], { stdio: "pipe", timeout: 15_000 });
    return null;
  } catch (err) {
    const e = err as NodeJS.ErrnoException & { stderr?: Buffer };
    if (e.code === "ENOENT") return "the docker CLI is not installed";
    return `the docker daemon is not reachable (${(e.stderr?.toString() || e.message).trim().split("\n")[0]})`;
  }
}

export async function docker(args: string[], timeoutMs = 120_000): Promise<string> {
  try {
    const { stdout } = await execFileP("docker", args, { timeout: timeoutMs, maxBuffer: 64 * 1024 * 1024 });
    return stdout.trim();
  } catch (err) {
    const e = err as Error & { stderr?: string };
    throw new Error(`docker ${args.join(" ")} failed: ${(e.stderr || e.message).trim()}`);
  }
}

export function imageExists(image: string): boolean {
  try {
    execFileSync("docker", ["image", "inspect", image], { stdio: "pipe", timeout: 15_000 });
    return true;
  } catch {
    return false;
  }
}

export function buildImage(image: string): void {
  execFileSync("docker", ["build", "-f", "services/mcp-relay/Dockerfile", "-t", image, "."], {
    cwd: REPO_ROOT,
    stdio: ["ignore", "inherit", "inherit"],
    timeout: 15 * 60_000,
  });
}

/** An OS-assigned free TCP port on 127.0.0.1 (bind port 0, read it back, release it). */
export async function freePort(): Promise<number> {
  return new Promise((ok, fail) => {
    const srv = createServer();
    srv.once("error", fail);
    srv.listen(0, "127.0.0.1", () => {
      const { port } = srv.address() as { port: number };
      srv.close(() => ok(port));
    });
  });
}

export const randomSecret = (bytes: number) => randomBytes(bytes).toString("hex");

export interface RelaySecrets {
  deviceToken: string;
  adminPassword: string;
}

export interface RelayContainer {
  name: string;
  volume: string;
  port: number;
  baseUrl: string;
}

/**
 * Starts the relay image with its DATA_DIR on [volume]. The host port is chosen by the OS (port 0) and
 * passed as PUBLIC_URL so OAuth issuer/resource URLs match what the client dials. A named volume (not a
 * bind mount) is used so the image's non-root `node` user owns /data on every host.
 */
export async function startRelay(opts: { volume: string; secrets: RelaySecrets; port?: number }): Promise<RelayContainer> {
  let lastErr: unknown;
  for (let attempt = 0; attempt < 3; attempt++) {
    const port = opts.port ?? (await freePort());
    const name = `mcp-relay-e2e-test-${randomSecret(4)}`;
    const baseUrl = `http://127.0.0.1:${port}`;
    try {
      await docker([
        "run", "-d",
        "--name", name,
        "--label", "e2e.mcp-relay=1",
        "-e", `DEVICE_TOKEN=${opts.secrets.deviceToken}`,
        "-e", `ADMIN_PASSWORD=${opts.secrets.adminPassword}`,
        "-e", `PUBLIC_URL=${baseUrl}`,
        "-v", `${opts.volume}:/data`,
        "-p", `127.0.0.1:${port}:3000`,
        IMAGE,
      ]);
      const c = { name, volume: opts.volume, port, baseUrl };
      await waitHealthy(c);
      return c;
    } catch (err) {
      lastErr = err;
      await removeContainer(name);
      // Only a lost race for the port is worth retrying, and only when we chose the port.
      if (opts.port !== undefined || !/already allocated|address already in use/i.test(String(err))) throw err;
    }
  }
  throw lastErr;
}

export async function waitHealthy(c: RelayContainer, timeoutMs = 45_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`${c.baseUrl}/healthz`, { signal: AbortSignal.timeout(2_000) });
      if (res.ok && (await res.json()).ok === true) return;
    } catch {
      // not listening yet
    }
    const running = await docker(["inspect", "-f", "{{.State.Running}}", c.name]).catch(() => "false");
    if (running !== "true") throw new Error(`container ${c.name} exited before becoming healthy:\n${await logs(c.name)}`);
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`relay ${c.name} not healthy within ${timeoutMs}ms:\n${await logs(c.name)}`);
}

export async function logs(name: string): Promise<string> {
  return docker(["logs", "--tail", "200", name]).catch((e) => String(e));
}

export async function removeContainer(name: string): Promise<void> {
  await docker(["rm", "-f", "-v", name]).catch(() => undefined);
}

export async function removeVolume(name: string): Promise<void> {
  await docker(["volume", "rm", "-f", name]).catch(() => undefined);
}
