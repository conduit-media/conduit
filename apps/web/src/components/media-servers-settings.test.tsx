// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { act } from "react"
import { createRoot, type Root } from "react-dom/client"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { MediaServersSettings } from "./media-servers-settings"

;(
  globalThis as typeof globalThis & {
    IS_REACT_ACT_ENVIRONMENT: boolean
  }
).IS_REACT_ACT_ENVIRONMENT = true

const mocks = vi.hoisted(() => ({ api: vi.fn() }))

vi.mock("../lib/api", async (original) => ({
  ...(await original<object>()),
  api: mocks.api,
}))

const base = "/v1/profiles/profile/media-servers"
const server = {
  id: "one",
  kind: "jellyfin",
  name: "Living Room",
  accountName: "sam",
  listedFirst: false,
  syncProgress: true,
  lastSyncedAt: "2026-12-20T10:00:00.000Z",
  lastError: null,
}

describe("MediaServersSettings", () => {
  let root: Root
  let host: HTMLDivElement
  let client: QueryClient
  /** What the server answers, by method and path. */
  let answers: Record<string, unknown>

  beforeEach(() => {
    vi.useFakeTimers()
    host = document.createElement("div")
    document.body.append(host)
    root = createRoot(host)
    client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    answers = { [`GET ${base}`]: { servers: [] } }
    mocks.api.mockImplementation(async (path: string, init?: RequestInit) => {
      const answer = answers[`${init?.method ?? "GET"} ${path}`]
      if (answer instanceof Error) throw answer
      return answer
    })
  })

  afterEach(async () => {
    await act(async () => root.unmount())
    client.clear()
    host.remove()
    mocks.api.mockReset()
    vi.useRealTimers()
  })

  const wait = (ms = 0) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)))

  async function render() {
    await act(async () => {
      root.render(
        <QueryClientProvider client={client}>
          <MediaServersSettings profileId="profile" />
        </QueryClientProvider>,
      )
    })
    await wait(10)
  }

  async function press(name: string) {
    const button = [...host.querySelectorAll("button")].find((each) => each.textContent === name)
    if (!button) throw new Error(`No button ${name} in: ${host.textContent}`)
    await act(async () => button.click())
    await wait(10)
  }

  async function type(label: string, value: string) {
    const input = host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)
    if (!input) throw new Error(`No field ${label}`)
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, value)
      input.dispatchEvent(new Event("input", { bubbles: true }))
    })
  }

  const sent = (path: string) => {
    const call = mocks.api.mock.calls.find(([target, init]) => target === path && init?.body)
    return call && JSON.parse(call[1].body)
  }

  it("connects with a password and lists the server", async () => {
    await render()
    await press("Jellyfin")
    await type("Server address", "http://192.168.1.20:8096")
    await type("User name", "sam")
    await type("Password", "secret")
    answers[`POST ${base}`] = new Error("Jellyfin rejected that user name or password")
    await press("Connect")
    expect(host.querySelector('[role="alert"]')?.textContent).toContain("rejected")

    answers[`POST ${base}`] = { servers: [server] }
    await press("Connect")
    expect(sent(base)).toEqual({
      kind: "jellyfin",
      address: "http://192.168.1.20:8096",
      username: "sam",
      password: "secret",
    })
    expect(host.textContent).toContain("Jellyfin · Living Room")
    expect(host.querySelector("form")).toBeNull()
  })

  it("signs in to Plex as a Home user with a PIN", async () => {
    answers[`POST ${base}/plex/code`] = { code: "AB12", url: "https://plex.tv/link", handle: "h1" }
    answers[`POST ${base}/plex/users`] = { status: "pending" }
    await render()
    await press("Plex")
    expect(host.textContent).toContain("Enter AB12 at plex.tv/link")

    answers[`POST ${base}/plex/users`] = {
      status: "authorized",
      handle: "h2",
      users: [
        { id: "1", name: "Sam", hasPin: false },
        { id: "2", name: "Robin", hasPin: true },
      ],
    }
    await wait(7_000)
    await press("Robin")
    await type("Plex PIN for Robin", "1234")
    answers[`POST ${base}/plex/servers`] = {
      handle: "h3",
      servers: [
        {
          id: "den",
          name: "Den",
          addresses: [
            { url: "https://remote.example", where: "remote", reachable: true },
            { url: "http://10.0.0.2:32400", where: "local", reachable: false },
          ],
        },
      ],
    }
    await press("Continue")
    expect(sent(`${base}/plex/servers`)).toEqual({ handle: "h2", userId: "2", pin: "1234" })

    answers[`POST ${base}/plex`] = { servers: [{ ...server, kind: "plex", name: "Den" }] }
    await press("Connect")
    expect(sent(`${base}/plex`)).toEqual({
      handle: "h3",
      serverId: "den",
      address: "https://remote.example",
    })
    expect(host.textContent).toContain("Plex · Den")
  })

  it("changes a server's options", async () => {
    answers[`GET ${base}`] = { servers: [server] }
    answers[`PATCH ${base}/one`] = {
      servers: [{ ...server, syncProgress: false, lastSyncedAt: null }],
    }
    await render()
    const option = [...host.querySelectorAll("label")].find((label) =>
      label.textContent?.includes("Sync progress"),
    )
    await act(async () => option?.querySelector("input")?.click())
    await wait(10)
    expect(sent(`${base}/one`)).toEqual({ syncProgress: false })
    expect(host.textContent).toContain("Refresh")
    expect(host.textContent).not.toContain("syncing")
  })

  it("shows an offline server and disconnects it", async () => {
    answers[`GET ${base}`] = {
      servers: [{ ...server, lastError: "Jellyfin could not be reached" }],
    }
    await render()
    expect(host.textContent).toContain("Jellyfin could not be reached")
    await press("Disconnect")
    expect(mocks.api).toHaveBeenCalledWith(`${base}/one`, { method: "DELETE" })
    expect(host.textContent).not.toContain("Living Room")
  })
})
