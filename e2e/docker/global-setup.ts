// Builds (or reuses) the relay image once per run, before any test file is collected.
import { buildImage, dockerUnavailableReason, IMAGE, imageExists } from "../support/docker.js";

export default function setup(): void {
  const reason = dockerUnavailableReason();
  if (reason) {
    if (process.env.E2E_REQUIRE_DOCKER === "1") throw new Error(`E2E_REQUIRE_DOCKER=1 but ${reason}`);
    console.warn(`\n[e2e:docker] SKIPPING the Docker suite: ${reason}. Set E2E_REQUIRE_DOCKER=1 to fail instead.\n`);
    return;
  }
  // E2E_SKIP_BUILD=1 reuses an image built elsewhere (CI builds it with a layer cache first).
  if (process.env.E2E_SKIP_BUILD === "1") {
    if (!imageExists(IMAGE)) throw new Error(`E2E_SKIP_BUILD=1 but image ${IMAGE} does not exist`);
    console.log(`[e2e:docker] reusing image ${IMAGE}`);
    return;
  }
  console.log(`[e2e:docker] building ${IMAGE} from services/mcp-relay/Dockerfile`);
  buildImage(IMAGE);
}
