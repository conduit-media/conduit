import { defineConfig } from "vitest/config"

const integration = "src/**/*.integration.test.ts"

export default defineConfig({
  test: {
    projects: [
      { test: { name: "unit", include: ["src/**/*.test.ts"], exclude: [integration] } },
      // Only these need Docker.
      {
        test: { name: "integration", include: [integration], globalSetup: "src/test/postgres.ts" },
      },
    ],
  },
})
