// @vitest-environment jsdom

import { act } from "react"
import { createRoot, type Root } from "react-dom/client"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { afterEach, beforeEach, expect, it, vi } from "vitest"
import type { InstalledAddon, WatchProgress } from "../lib/api"
import type { MetaItem } from "../lib/core"
import { offerOpenTitle, takeOpenTitle, useOpenTitle, type OpenTitle } from "../lib/reopen"
import { ReopenPrompt } from "./reopen-prompt"

const mocks = vi.hoisted(() => ({
  api: vi.fn<() => Promise<{ items: WatchProgress[] }>>(),
  loadMeta: vi.fn<() => Promise<MetaItem>>(),
}))
vi.mock("../lib/api", async (original) => ({ ...(await original<object>()), api: mocks.api }))
vi.mock("../lib/core", async (original) => ({
  ...(await original<object>()),
  loadMeta: mocks.loadMeta,
}))

const addons: InstalledAddon[] = [
  {
    id: "addon",
    manifestId: "addon",
    position: 0,
    manifestUrl: "https://addon.example/manifest.json",
    enabled: true,
    manifest: {
      id: "addon",
      version: "1",
      name: "Addon",
      resources: ["meta"],
      types: ["series"],
      catalogs: [],
    },
  },
]
const show: OpenTitle = { profileId: "profile", mediaType: "series", mediaId: "show" }
const KEY = "conduit.open-title.v1"
const PREFERENCES = "conduit.device-preferences.v1"

function progress(watched: boolean): WatchProgress {
  return {
    videoId: "e1",
    mediaType: "series",
    mediaId: "show",
    name: "Show",
    season: 1,
    episode: 1,
    positionMs: watched ? 1_200_000 : 600_000,
    durationMs: 1_200_000,
    watched,
    updatedAt: "2026-10-01T12:00:00Z",
  }
}

let root: Root
let element: HTMLDivElement
const onPlay = vi.fn<(item: unknown, videoId: string) => void>()

beforeEach(() => {
  element = document.createElement("div")
  document.body.append(element)
  root = createRoot(element)
  localStorage.clear()
  localStorage.setItem(PREFERENCES, JSON.stringify({ resumeOnReopen: true }))
  mocks.loadMeta.mockResolvedValue({
    id: "show",
    type: "series",
    name: "Show",
    videos: [
      { id: "e1", title: "One", season: 1, episode: 1, released: "2020-01-01" },
      { id: "e2", title: "Two", season: 1, episode: 2, released: "2020-01-08" },
    ],
  })
})
afterEach(() => {
  act(() => root.unmount())
  element.remove()
  vi.resetAllMocks()
})

async function reopen(saved: OpenTitle, watched: boolean) {
  mocks.api.mockResolvedValue({ items: [progress(watched)] })
  localStorage.setItem(KEY, JSON.stringify(saved))
  await act(async () => {
    await offerOpenTitle()
    root.render(
      <QueryClientProvider client={new QueryClient()}>
        <ReopenPrompt profileId="profile" addons={addons} onPlay={onPlay} />
      </QueryClientProvider>,
    )
  })
  await act(() => new Promise((resolve) => setTimeout(resolve, 40)))
}

const button = (label: string) =>
  element.querySelector<HTMLButtonElement>(`button[aria-label^="${label}"]`)

it("offers the video that was playing, once", async () => {
  await reopen(show, false)
  act(() => button("Resume Show, S1 E1")!.click())
  expect(onPlay).toHaveBeenCalledWith(
    expect.objectContaining({ id: "show" }),
    "e1",
    expect.objectContaining({ videoId: "e1" }),
  )
  expect(localStorage.getItem(KEY)).toBeNull()
})

it("offers the next episode after a finished one, until dismissed", async () => {
  await reopen(show, true)
  expect(button("Play Show, S1 E2 · Two")).not.toBeNull()
  act(() => button("Dismiss")!.click())
  expect(element.textContent).toBe("")
})

it("offers nothing in another profile or unless it is turned on", async () => {
  await reopen({ ...show, profileId: "other" }, false)
  expect(element.textContent).toBe("")
  localStorage.removeItem(PREFERENCES)
  await reopen(show, false)
  expect(element.textContent).toBe("")
})

it("forgets the title when the player closes", () => {
  const Player = ({ playing }: { playing: boolean }) => (useOpenTitle(playing, show), null)
  act(() => root.render(<Player playing />))
  expect(localStorage.getItem(KEY)).not.toBeNull()
  act(() => root.render(<Player playing={false} />))
  expect(localStorage.getItem(KEY)).toBeNull()
})

it("leaves the title of a tab that still plays alone", async () => {
  localStorage.setItem(KEY, JSON.stringify(show))
  const held = [{ name: "conduit-playing" }]
  expect(await takeOpenTitle(localStorage, { query: async () => ({ held }) })).toBeUndefined()
  expect(await takeOpenTitle(localStorage, { query: async () => ({ held: [] }) })).toEqual(show)
})
