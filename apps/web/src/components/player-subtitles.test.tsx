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
  return { id: "", language, label: language, mode: "disabled", cues: [] } as unknown as TextTrack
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
  async function render(tracks: TextTrack[], providers: InstalledAddon[] = [], own?: core.Subtitle[], url = "https://example.test/video.mp4") {
    await act(async () => {
      root.render(
        <Player
          url={url}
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

  describe("images that the media server draws into the video", () => {
    const image = { id: "5", lang: "ger", burnIn: "https://server.test/burned.mp4?subtitle=5" } as core.Subtitle
    const source = () => host.querySelector("video")!.src

    const remembered = () =>
      (JSON.parse(localStorage.getItem("conduit.title-playback.v1") ?? "{}") as Record<string, { subtitleLanguage?: string }>)["profile:movie"]
        ?.subtitleLanguage
    /** What a browser does with another address: it starts over, and then knows how long the video is. */
    const load = async (video: HTMLVideoElement) => {
      video.currentTime = 0
      Object.defineProperty(video, "duration", { value: 600, configurable: true })
      await act(async () => video.dispatchEvent(new Event("durationchange")))
    }

    it("plays the version with them, and the one from before when turned off", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      const video = await render([nativeTracks[1]!], [], [image])
      await load(video)
      video.currentTime = 90
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      expect(source()).toBe(image.burnIn)
      await render([], [], [image])
      await load(video)
      expect(video.currentTime).toBe(90)
      expect(remembered(), "before it shows").toBeUndefined()
      await act(async () => video.dispatchEvent(new Event("canplay")))
      expect(remembered()).toBe("de")
      video.currentTime = 120
      // The browser finds no tracks in this version, but the menu still has the others.
      await act(async () => click("English1"))
      expect(source()).toBe("https://example.test/video.mp4")
      await render([nativeTracks[1]!], [], [image])
      await load(video)
      expect(video.currentTime).toBe(120)
      expect(nativeTracks[1]!.mode).toBe("showing")
    })
    it("plays on and says why when the server refuses", async () => {
      const message = "Jellyfin does not let this account convert video"
      vi.mocked(fetch).mockResolvedValue(new Response(JSON.stringify({ message }), { status: 400 }))
      await render([nativeTracks[1]!], [], [image])
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      expect(host.textContent).toContain(message)
      expect(source()).toBe("https://example.test/video.mp4")
      expect(nativeTracks[1]!.mode).toBe("showing")
    })
    it("does not return to an old position when the source is chosen again", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      const video = await render([nativeTracks[1]!], [], [image])
      Object.defineProperty(video, "duration", { value: 600, configurable: true })
      await act(async () => video.dispatchEvent(new Event("durationchange")))
      video.currentTime = 90
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      await act(async () => click("Off"))
      await render([], [], [], "https://example.test/other.mp4")
      await act(async () => video.dispatchEvent(new Event("durationchange")))
      video.currentTime = 300
      await render([nativeTracks[1]!], [], [image])
      await act(async () => video.dispatchEvent(new Event("durationchange")))
      expect(source()).toBe("https://example.test/video.mp4")
      expect(video.currentTime).toBe(300)
    })
    it("keeps a pick that is made on the way back", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      await render([nativeTracks[1]!], [], [image])
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      await render([], [], [image])
      await act(async () => click("English1"))
      await act(async () => click("Off"))
      await render([nativeTracks[1]!], [], [image])
      expect(nativeTracks[1]!.mode).toBe("disabled")
    })
    it("plays the image picked on the way back to text", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      const other = { id: "6", lang: "fre", burnIn: "https://server.test/burned.mp4?subtitle=6" } as core.Subtitle
      await render([nativeTracks[1]!], [], [image, other])
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      await render([], [], [image, other])
      await act(async () => click("English1"))
      const answer = deferred<Response>()
      vi.mocked(fetch).mockReturnValue(answer.promise)
      click("French1")
      await render([nativeTracks[1]!], [], [image, other])
      expect(nativeTracks[1]!.mode).toBe("showing")
      await act(async () => answer.resolve(new Response("#EXTM3U")))
      expect(source()).toBe(other.burnIn)
    })
    it("goes back to the subtitles from before when the converted version fails", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      const video = await render([nativeTracks[1]!], [], [image])
      click(/^Subtitles:/)
      await act(async () => click("German1"))
      await act(async () => video.dispatchEvent(new Event("error")))
      expect(source()).toBe("https://example.test/video.mp4")
      await render([nativeTracks[1]!], [], [image])
      expect(nativeTracks[1]!.mode).toBe("showing")
      expect(remembered()).toBeUndefined()
    })
    it("keeps the audio track, and stays paused", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response("#EXTM3U"))
      const audio = [true, false].map((enabled) => ({ enabled, language: "en", label: "" }))
      Object.defineProperty(HTMLMediaElement.prototype, "audioTracks", { value: audio, configurable: true })
      try {
        const video = await render([nativeTracks[1]!], [], [image])
        await act(async () => video.dispatchEvent(new Event("play")))
        audio.forEach((track, index) => (track.enabled = index === 1))
        await act(async () => video.dispatchEvent(new Event("loadedmetadata")))
        click(/^Subtitles:/)
        await act(async () => click("German1"))
        expect(source()).toBe(`${image.burnIn}&audio=1`)
        expect(video.autoplay).toBe(false)
        audio.forEach((track, index) => (track.enabled = index === 0))
        await act(async () => click("English1"))
        await render([nativeTracks[1]!], [], [image])
        expect(audio.map((track) => track.enabled)).toEqual([false, true])
      } finally {
        Reflect.deleteProperty(HTMLMediaElement.prototype, "audioTracks")
      }
    })
    it("takes the audio track that plays when the server agrees", async () => {
      const answer = deferred<Response>()
      vi.mocked(fetch).mockReturnValue(answer.promise)
      const audio = [true, false].map((enabled) => ({ enabled, language: "en", label: "" }))
      Object.defineProperty(HTMLMediaElement.prototype, "audioTracks", { value: audio, configurable: true })
      try {
        const video = await render([nativeTracks[1]!], [], [image])
        await act(async () => video.dispatchEvent(new Event("loadedmetadata")))
        click(/^Subtitles:/)
        click("German1")
        audio.forEach((track, index) => (track.enabled = index === 1))
        await act(async () => video.dispatchEvent(new Event("loadedmetadata")))
        await act(async () => answer.resolve(new Response("#EXTM3U")))
        expect(source()).toBe(`${image.burnIn}&audio=1`)
      } finally {
        Reflect.deleteProperty(HTMLMediaElement.prototype, "audioTracks")
      }
    })
    it.each(["before", "after"])("still shows text that arrives %s a refusal", async (when) => {
      const lookup = deferred<core.Subtitle[]>()
      vi.spyOn(core, "loadSubtitles").mockReturnValue(lookup.promise)
      const answer = deferred<Response>()
      const text = "https://example.test/en.vtt"
      vi.spyOn(URL, "createObjectURL").mockReturnValue("blob:text")
      vi.mocked(fetch).mockImplementation((url) =>
        url === text ? Promise.resolve(new Response("WEBVTT")) : answer.promise,
      )
      const video = await render([], [addon], [image])
      click(/^Subtitles:/)
      click("German1")
      const refuse = () => act(async () => answer.resolve(new Response("{}", { status: 400 })))
      if (when === "after") await refuse()
      await act(async () => lookup.resolve([{ id: "1", lang: "en", url: text }]))
      if (when === "before") await refuse()
      expect(video.querySelectorAll("track")).toHaveLength(1)
    })
    it.each([{}, { forcedSubtitlesOnly: true }])("never chooses them by itself (%o)", async (settings) => {
      localStorage.setItem(
        "conduit.device-preferences.v1",
        JSON.stringify({ subtitleLanguage: "de", secondarySubtitleLanguage: null, ...settings }),
      )
      localStorage.setItem("conduit.title-playback.v1", JSON.stringify({ "profile:movie": { subtitleLanguage: "de" } }))
      await render([], [], [{ ...image, label: "Forced" }])
      expect(source()).toBe("https://example.test/video.mp4")
      expect(fetch).not.toHaveBeenCalled()
    })
    it("puts text that arrives later first, also when the language is chosen", async () => {
      const lookup = deferred<core.Subtitle[]>()
      vi.spyOn(core, "loadSubtitles").mockReturnValue(lookup.promise)
      vi.mocked(fetch).mockResolvedValue(new Response("WEBVTT"))
      await render([nativeTracks[1]!], [addon], [image])
      click(/^Subtitles:/)
      await act(async () => lookup.resolve([{ id: "1", lang: "de", url: "https://example.test/de.vtt" }]))
      await act(async () => click("German2"))
      expect(vi.mocked(fetch).mock.calls).toEqual([["https://example.test/de.vtt"]])
      expect(source()).toBe("https://example.test/video.mp4")
    })
  })

  it("turns an unrelated native track off when neither language is available", async () => {
    const unrelated = track("ja")
    unrelated.mode = "showing"
    await render([unrelated])
    expect(unrelated.mode).toBe("disabled")
  })
})
