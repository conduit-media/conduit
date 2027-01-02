// @vitest-environment jsdom
import { act } from "react"
import { createRoot, type Root } from "react-dom/client"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import type { InstalledAddon } from "../lib/api"
import * as core from "../lib/core"
import { Player } from "./player"

vi.mock("../lib/progress", () => ({
  usePlaybackProgress: () => ({ progress: { isSuccess: true, data: null }, save: vi.fn() }),
}))
vi.mock("../lib/desktop", async (original) => ({
  ...(await original<typeof import("../lib/desktop")>()),
  isDesktop: () => false,
}))

;(
  globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }
).IS_REACT_ACT_ENVIRONMENT = true

const addon: InstalledAddon = {
  id: "subs",
  manifestId: "subs",
  manifestUrl: "https://example.test/manifest.json",
  enabled: true,
  position: 0,
  manifest: {
    id: "subs",
    version: "1",
    name: "Provider",
    resources: ["subtitles"],
    types: ["movie"],
    catalogs: [],
  },
}
function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((done) => {
    resolve = done
  })
  return { promise, resolve }
}
function track(language: string): TextTrack {
  return { language, label: language, mode: "disabled", cues: [] } as unknown as TextTrack
}

describe("browser subtitle selection", () => {
  let host: HTMLDivElement
  let root: Root
  const nativeTracks = [track("es"), track("en")]
  beforeEach(() => {
    vi.useFakeTimers()
    localStorage.setItem(
      "conduit.device-preferences.v1",
      JSON.stringify({ subtitleLanguage: "en", secondarySubtitleLanguage: "es" }),
    )
    host = document.createElement("div")
    document.body.append(host)
    root = createRoot(host)
    vi.spyOn(HTMLMediaElement.prototype, "textTracks", "get").mockReturnValue(
      Object.assign([], {
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      }) as unknown as TextTrackList,
    )
    vi.spyOn(HTMLMediaElement.prototype, "load").mockImplementation(() => undefined)
    vi.spyOn(HTMLMediaElement.prototype, "pause").mockImplementation(() => undefined)
    vi.stubGlobal("fetch", vi.fn())
    nativeTracks.forEach((item) => {
      item.mode = "disabled"
    })
  })
  afterEach(() => {
    act(() => root.unmount())
    host.remove()
    localStorage.clear()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })
  async function render(tracks: TextTrack[], providers: InstalledAddon[] = [], own?: core.Subtitle[]) {
    await act(async () => {
      root.render(
        <Player
          url="https://example.test/video.mp4"
          type="movie"
          videoId="movie"
          profileId="profile"
          progressMetadata={{ mediaType: "movie", mediaId: "movie", name: "Movie" }}
          addons={providers}
          sourceSubtitles={own}
          sourceName="Jellyfin"
          onClose={() => undefined}
        />,
      )
    })
    const video = host.querySelector("video")!
    Object.defineProperty(video, "textTracks", {
      value: Object.assign(tracks, { addEventListener: vi.fn(), removeEventListener: vi.fn() }),
      configurable: true,
    })
    Object.defineProperty(video, "readyState", { value: 1, configurable: true })
    await act(async () => {
      video.dispatchEvent(new Event("loadedmetadata"))
    })
    return video
  }
  function click(label: string | RegExp) {
    const matches = (text: string | null | undefined) =>
      typeof label === "string" ? text === label : label.test(text ?? "")
    const button = [...host.querySelectorAll("button")].find(
      (button) => matches(button.textContent?.trim()) || matches(button.getAttribute("aria-label")),
    )
    expect(button, String(label)).toBeTruthy()
    act(() => button!.click())
  }
  it("selects a primary embedded track", async () => {
    await render(nativeTracks)
    expect(nativeTracks.map((item) => item.mode)).toEqual(["disabled", "showing"])
  })
  it("updates an automatic choice when embedded tracks appear after metadata", async () => {
    const tracks = [nativeTracks[0]!]
    const video = await render(tracks)
    expect(nativeTracks[0]!.mode).toBe("showing")
    tracks.push(nativeTracks[1]!)
    await act(async () => video.dispatchEvent(new Event("loadedmetadata")))
    expect(nativeTracks.map((item) => item.mode)).toEqual(["disabled", "showing"])
  })
  it("waits for delayed add-on lookup before choosing secondary", async () => {
    const lookup = deferred<core.Subtitle[]>()
    vi.spyOn(core, "loadSubtitles").mockReturnValue(lookup.promise)
    await render([nativeTracks[0]!], [addon])
    expect(nativeTracks[0]!.mode).toBe("disabled")
    await act(async () => lookup.resolve([]))
    expect(nativeTracks[0]!.mode).toBe("showing")
  })
  it("lists what each add-on found without waiting for the others", async () => {
    const answers = { slow: deferred<core.Subtitle[]>(), fast: deferred<core.Subtitle[]>() }
    vi.spyOn(core, "loadSubtitles").mockImplementation((url) =>
      url.includes("slow") ? answers.slow.promise : answers.fast.promise,
    )
    const providers = (["slow", "fast"] as const).map((id) => ({
      ...addon,
      id,
      manifestUrl: `https://${id}.test/manifest.json`,
      manifest: { ...addon.manifest, name: id },
    }))
    const fetched = vi.mocked(fetch).mockResolvedValue(new Response("WEBVTT"))
    await render([], providers)
    click(/^Subtitles:/)
    const languages = () =>
      [...host.querySelectorAll('[aria-label="Subtitle languages"] button')].map(
        (button) => button.textContent,
      )
    await act(async () =>
      answers.fast.resolve([
        { id: "1", url: "https://fast.test/fr", lang: "fr" },
        { id: "2", url: "https://fast.test/en", lang: "en" },
      ]),
    )
    expect(languages()).toEqual(["Off", "English1", "French1"])
    expect(fetched, "the first add-on may still have a better one").not.toHaveBeenCalled()
    await act(async () =>
      answers.slow.resolve([
        // Odd entries must not cost the others.
        null as unknown as core.Subtitle,
        { id: "1", url: "https://slow.test/da", lang: "da" },
        { id: "2", url: "https://slow.test/en", lang: "en" },
      ]),
    )
    expect(languages(), "listed rows stay in place").toEqual(["Off", "English2", "French1", "Danish1"])
    expect(fetched.mock.calls).toEqual([["https://slow.test/en"]])
  })
  it("keeps a picked subtitle when a slower add-on finds the preferred language", async () => {
    const slow = deferred<core.Subtitle[]>()
    vi.spyOn(core, "loadSubtitles").mockImplementation((url) =>
      url.includes("slow")
        ? slow.promise
        : Promise.resolve([{ id: "1", url: "https://fast.test/fr", lang: "fr" }]),
    )
    const fetched = vi.mocked(fetch).mockResolvedValue(new Response("WEBVTT"))
    await render([], [
      { ...addon, id: "slow", manifestUrl: "https://slow.test/manifest.json" },
      addon,
    ])
    click(/^Subtitles:/)
    click("French1")
    await act(async () => slow.resolve([{ id: "1", url: "https://slow.test/en", lang: "en" }]))
    expect(fetched.mock.calls).toEqual([["https://fast.test/fr"]])
  })
  it("preserves explicit Off when lookup finishes", async () => {
    const lookup = deferred<core.Subtitle[]>()
    vi.spyOn(core, "loadSubtitles").mockReturnValue(lookup.promise)
    await render([nativeTracks[0]!], [addon])
    click(/^Subtitles:/)
    click("Off")
    await act(async () => lookup.resolve([]))
    expect(nativeTracks[0]!.mode).toBe("disabled")
  })
  it("preserves a manual language when a primary add-on arrives", async () => {
    const lookup = deferred<core.Subtitle[]>()
    vi.spyOn(core, "loadSubtitles").mockReturnValue(lookup.promise)
    await render([nativeTracks[0]!], [addon])
    click(/^Subtitles:/)
    click("Spanish1")
    await act(async () =>
      lookup.resolve([{ id: "en", lang: "eng", url: "https://example.test/en.vtt" }]),
    )
    expect(nativeTracks[0]!.mode).toBe("showing")
    expect(fetch).not.toHaveBeenCalled()
  })
  it("lists odd results from an add-on without breaking", async () => {
    const odd = [
      null,
      { id: "1", url: 7, lang: "en" },
      { id: "2", url: "https://example.test/2.vtt", lang: 5, label: {} },
      { id: "3", url: "https://example.test/3.vtt", lang: "da" },
    ]
    vi.spyOn(core, "loadSubtitles").mockResolvedValue(odd as unknown as core.Subtitle[])
    await render([nativeTracks[0]!], [addon])
    click(/^Subtitles:/)
    expect(host.textContent).toContain("Danish1")
    expect(host.textContent).toContain("Unknown")
  })
  it("discards an automatic subtitle download completed after manual Off", async () => {
    vi.spyOn(core, "loadSubtitles").mockResolvedValue([
      { id: "en", lang: "en", url: "https://example.test/en.vtt" },
    ])
    const download = deferred<Response>()
    vi.mocked(fetch).mockReturnValue(download.promise)
    const video = await render([nativeTracks[0]!], [addon])
    expect(fetch).toHaveBeenCalledWith("https://example.test/en.vtt")
    click(/^Subtitles:/)
    click("Off")
    await act(async () =>
      download.resolve(new Response("WEBVTT\n\n00:00.000 --> 00:02.000\nHello")),
    )
    expect(video.querySelector("track")).toBeNull()
    expect(nativeTracks[0]!.mode).toBe("disabled")
  })

  it("offers the source's own subtitles without waiting for add-ons", async () => {
    vi.spyOn(core, "loadSubtitles").mockReturnValue(new Promise(() => {}))
    vi.mocked(fetch).mockReturnValue(new Promise(() => {}))
    const own = { id: "2", lang: "eng", label: "SDH", url: "https://server.test/2.srt", embedded: true }
    await render([], [addon], [own])
    expect(fetch).toHaveBeenCalledWith(own.url)
    click(/^Subtitles:/)
    expect(host.textContent).toContain("SDH")
  })
  it("lists subtitles once when the browser or an add-on has them too", async () => {
    const inside = { id: "2", lang: "eng", label: "Copy", url: "https://server.test/2.srt", embedded: true }
    const beside = { id: "3", lang: "eng", label: "Beside", url: "https://server.test/3.srt" }
    vi.spyOn(core, "loadSubtitles").mockResolvedValue([beside])
    await render([nativeTracks[1]!], [addon], [inside, beside])
    expect(nativeTracks[1]!.mode).toBe("showing")
    click(/^Subtitles:/)
    expect(host.textContent).not.toContain("Copy")
    expect(host.textContent!.match(/Beside/g)).toHaveLength(1)
  })
  it("plays a source with odd subtitles", async () => {
    const odd = JSON.parse('[null,{"id":"2","lang":"eng","label":{},"url":"https://server.test/2.srt"}]')
    await render([], [], odd)
    click(/^Subtitles:/)
    expect(host.textContent).toContain("English1")
  })
  it("keeps a picked copy when the browser finds embedded tracks later", async () => {
    vi.mocked(fetch).mockReturnValue(new Promise(() => {}))
    const inside = { id: "2", lang: "eng", label: "Copy", url: "https://server.test/2.srt", embedded: true }
    const tracks: TextTrack[] = []
    const video = await render(tracks, [], [inside])
    click(/^Subtitles:/)
    click("CopyJellyfin")
    tracks.push(nativeTracks[1]!)
    await act(async () => video.dispatchEvent(new Event("loadedmetadata")))
    expect(host.querySelector('[aria-label^="Subtitles:"]')!.getAttribute("aria-label")).toContain("Copy")
  })

  it("turns an unrelated native track off when neither language is available", async () => {
    const unrelated = track("ja")
    unrelated.mode = "showing"
    await render([unrelated])
    expect(unrelated.mode).toBe("disabled")
  })
})
