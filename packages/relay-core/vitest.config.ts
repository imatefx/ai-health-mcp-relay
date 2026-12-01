import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/**/*.test.ts"],
    coverage: {
      provider: "v8",
      include: ["src/**/*.ts"],
      // No exclusions: src/index.ts is a pure re-export barrel, but tests import through it so it is covered anyway.
      reporter: ["text", "json-summary", "lcov", "html"],
      reportsDirectory: "coverage",
      // Line coverage is the enforced gate (project decision); branch coverage is reported only.
      thresholds: { lines: 80 },
    },
  },
});
