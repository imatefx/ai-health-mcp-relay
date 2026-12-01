import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["device/**/*.device.test.ts"],
    // Real Health Connect reads on a phone over the network: allow for slow aggregates.
    testTimeout: 60_000,
    hookTimeout: 60_000,
    fileParallelism: false,
  },
});
