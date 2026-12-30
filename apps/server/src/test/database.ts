import { randomUUID } from "node:crypto"
import pg from "pg"
import { inject } from "vitest"

/** Creates an empty database for one test file and returns its URL. */
export async function createTestDatabase(): Promise<string> {
  const url = new URL(inject("postgresUrl"))
  const name = `test_${randomUUID().replaceAll("-", "")}`
  const client = new pg.Client({ connectionString: url.toString() })
  await client.connect()
  try {
    await client.query(`CREATE DATABASE ${name}`)
  } finally {
    await client.end()
  }
  url.pathname = `/${name}`
  return url.toString()
}
