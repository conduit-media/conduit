import { PostgreSqlContainer } from "@testcontainers/postgresql"
import type { TestProject } from "vitest/node"

declare module "vitest" {
  export interface ProvidedContext {
    postgresUrl: string
  }
}

/** Starts the one PostgreSQL server that every integration test file shares. */
export default async function setup(project: TestProject) {
  const container = await new PostgreSqlContainer("postgres:16-alpine")
    // Each file opens its own connection pool, and together they can pass the default of 100.
    .withCommand(["postgres", "-c", "max_connections=500"])
    .start()
  project.provide("postgresUrl", container.getConnectionUri())
  return async () => {
    await container.stop()
  }
}
