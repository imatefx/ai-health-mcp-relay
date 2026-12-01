import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["docker/**/*.e2e.test.ts"],
    globalSetup: ["docker/global-setup.ts"],
    // One relay container per file; container start/restart dominates, not CPU.
    testTimeout: 30_000,
    hookTimeout: 120_000,
    fileParallelism: false,
  },
});
