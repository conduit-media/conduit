// @vitest-environment jsdom

import { act, type ComponentProps } from "react"
import { createRoot } from "react-dom/client"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { afterEach, describe, expect, it, vi } from "vitest"
import type { InstalledAddon, WatchProgress } from "../lib/api"
import { loadStreams } from "../lib/core"
import { playbackSourceForStream } from "../lib/stream-selection"
import { MediaDetails } from "./media-details"

;(
  globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }
).IS_REACT_ACT_ENVIRONMENT = true

vi.mock("../lib/api", async (original) => ({
  ...(await original<object>()),
  api: vi.fn(async () => ({ items: [] })),
}))

vi.mock("../lib/core", async (original) => ({
  ...(await original<object>()),
  loadStreams: vi.fn(),
  loadMeta: vi.fn(async (_url: string, type: string, id: string) => ({
    id,
    type,
    name: "Show",
    description: "Cut sho...",
    background: "https://art.example/wide.jpg",
    fromCinemeta: true,
    videos: [
      { id: "e1", title: "First", season: 1, episode: 1 },
      { id: "e2", title: "Second", season: 1, episode: 2 },
    ],
  })),
}))

const addons: InstalledAddon[] = [
  {
    id: "cinemeta",
    manifestId: "cinemeta",
    position: 0,
    enabled: true,
    manifestUrl: "https://v3-cinemeta.strem.io/manifest.json",
    manifest: {
      id: "cinemeta",
      version: "1.0.0",
      name: "Cinemeta",
      resources: ["meta"],
      types: ["series"],
      catalogs: [],
    },
  },
]

const streamAddon: InstalledAddon = {
  ...addons[0]!,
  id: "streams",
  manifestId: "streams",
  manifestUrl: "https://streams.example/manifest.json",
  manifest: { ...addons[0]!.manifest, name: "Streams", resources: ["stream"], types: ["movie"] },
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  localStorage.clear()
})

async function open(id: string, props: Partial<ComponentProps<typeof MediaDetails>> = {}) {
  const container = document.createElement("div")
  const root = createRoot(container)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  await act(async () =>
    root.render(
      <QueryClientProvider client={client}>
        <MediaDetails
          item={{ id, type: "series", name: "Show" }}
          addons={addons}
          profileId="profile"
          onClose={() => undefined}
          onPlayQueued={() => undefined}
          {...props}
        />
      </QueryClientProvider>,
    ),
  )
  const settle = () =>
    act(async () => void (await new Promise((resolve) => setTimeout(resolve, 30))))
  await settle()
  const close = async () => {
    await act(async () => root.unmount())
    client.clear()
  }
  return { container, settle, close }
}

it("shows the title first and fills in Cinemeta's gaps without moving the page", async () => {
  let answer: (response: Response) => void = () => undefined
  const fetchMock = vi.fn(() => new Promise<Response>((resolve) => (answer = resolve)))
  vi.stubGlobal("fetch", fetchMock)

  const { container, settle, close } = await open("tt-gaps")
  expect(container.textContent).toContain("Cut sho...")
  const artwork = container.querySelector('img[src="https://art.example/wide.jpg"]')
  expect(artwork).not.toBeNull()

  const episode = [...container.querySelectorAll("button")].find((button) =>
    button.textContent?.includes("Second"),
  )
  await act(async () => episode!.click())
  expect(container.textContent).toContain("Show · S1 E2")
  const episodeArtwork = container.querySelector("img")

  await act(async () =>
    answer(
      Response.json({
        meta: {
          name: "Other",
          description: "Whole description.",
          imdbRating: "8.4",
          background: "https://art.example/other.jpg",
        },
      }),
    ),
  )
  await settle()
  expect(container.textContent).toContain("Show · S1 E2")
  expect(container.querySelector("img")).toBe(episodeArtwork)
  await close()

  // Opened again, with a new query cache, it is complete without asking.
  const again = await open("tt-gaps")
  expect(again.container.textContent).toContain("Whole description.")
  expect(again.container.textContent).toContain("8.4")
  expect(again.container.textContent).not.toContain("Other")
  expect(again.container.querySelector('img[src="https://art.example/wide.jpg"]')).not.toBeNull()
  expect(fetchMock).toHaveBeenCalledTimes(1)
  await again.close()
})

it("keeps the title as it was when the live host fails", async () => {
  const fetchMock = vi.fn(async () => Promise.reject(new TypeError("offline")))
  vi.stubGlobal("fetch", fetchMock)

  const { container, close } = await open("tt-offline")
  expect(container.textContent).toContain("Cut sho...")
  expect(fetchMock).toHaveBeenCalledTimes(1)
  await close()
})

describe("when the playing source fails", () => {
  const streams = ["Broken", "Working", "Spare"].map((name) => ({
    name,
    url: `https://video.example/${name}.mp4`,
  }))

  async function playMovie(sourceFallbackTries: number) {
    localStorage.setItem(
      "conduit.device-preferences.v1",
      JSON.stringify({ autoSelectSavedStreams: true, sourceFallbackTries }),
    )
    vi.stubGlobal("matchMedia", () => ({ addEventListener() {}, removeEventListener() {} }))
    vi.spyOn(HTMLMediaElement.prototype, "textTracks", "get").mockReturnValue(
      Object.assign(new EventTarget(), { length: 0 }) as TextTrackList,
    )
    vi.spyOn(HTMLMediaElement.prototype, "pause").mockImplementation(() => undefined)
    vi.spyOn(HTMLMediaElement.prototype, "play").mockResolvedValue(undefined)
    vi.spyOn(HTMLMediaElement.prototype, "load").mockImplementation(() => undefined)
    vi.mocked(loadStreams).mockResolvedValue(streams)
    const view = await open("movie", {
      item: { id: "movie", type: "movie", name: "Movie" },
      addons: [streamAddon],
      initialProgress: {
        mediaType: "movie",
        mediaId: "movie",
        videoId: "movie",
        name: "Movie",
        positionMs: 60_000,
        durationMs: 600_000,
        watched: false,
        playbackSource: playbackSourceForStream({
          ...streams[0],
          key: "broken",
          addonId: "streams",
          addonName: "Streams",
        }),
      } as WatchProgress,
    })
    const video = () => view.container.querySelector("video")!
    const fire = async (type: string) => {
      await act(async () => void video().dispatchEvent(new Event(type)))
      await view.settle()
    }
    return { ...view, video, fire }
  }

  it("goes on with the next one from the same place", async () => {
    const { container, video, fire, close } = await playMovie(1)
    expect(video().src).toContain("Broken")
    await fire("playing")
    Object.defineProperty(video(), "duration", { configurable: true, value: 600 })
    await fire("durationchange")
    video().currentTime = 123

    await fire("error")
    expect(video().src).toContain("Working")
    expect(container.textContent).toContain("Source failed. Trying Working")
    video().currentTime = 0
    await fire("durationchange")
    expect(video().currentTime).toBe(123)

    await fire("error")
    expect(container.querySelector("video")).toBeNull()
    expect(container.textContent).toContain("Stopped after trying 1 other source.")
    await close()
  })

  it("stays on the failed source when turned off", async () => {
    const { container, video, fire, close } = await playMovie(0)
    await fire("playing")
    await fire("error")
    expect(video().src).toContain("Broken")
    expect(container.textContent).toContain("Could not play this stream")
    expect(container.textContent).not.toContain("Try next source")
    await close()
  })
})
