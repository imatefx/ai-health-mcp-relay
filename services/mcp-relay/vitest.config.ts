import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/unit/**/*.test.ts", "test/integration/**/*.test.ts"],
    testTimeout: 20_000,
    hookTimeout: 30_000,
    // Integration tests start real brokers/servers; run files one at a time to keep them deterministic.
    fileParallelism: false,
    coverage: {
      provider: "v8",
      include: ["src/**/*.ts"],
      // src/index.ts is the pure process entrypoint: it reads env via config.ts and calls createApp(),
      // both of which are covered directly. Importing it would start a real listener on a fixed port.
      exclude: ["src/index.ts"],
      reporter: [["text", { skipFull: false }], "json-summary", "lcov", "html"],
      reportsDirectory: "coverage",
      thresholds: { lines: 80 },
    },
  },
});
