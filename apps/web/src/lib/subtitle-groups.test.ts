import { describe, expect, it } from "vitest"
import { groupSubtitles, keepPlaces, normalizeSubtitleLanguage } from "./subtitle-groups"

describe("subtitle language groups", () => {
  it("normalizes codes, locale tags, names, and aliases", () => {
    expect(["en", "eng", "en-US", "English"].map(normalizeSubtitleLanguage)).toEqual([
      "en", "en", "en", "en",
    ])
  })

  it("keeps variants and puts the preferred language first and unknown last", () => {
    const tracks = [
      { id: 1, language: undefined },
      { id: 2, language: "es" },
      { id: 3, language: "eng" },
      { id: 4, language: "English" },
    ]
    const groups = groupSubtitles(tracks, (track) => track.language, "en-US")
    expect(groups.map((group) => [group.code, group.tracks.map((track) => track.id)])).toEqual([
      ["en", [3, 4]],
      ["es", [2]],
      ["und", [1]],
    ])
  })

  it("keeps images after text that is found later", () => {
    const places = new Map<string, number>()
    const image = { key: "image", language: "de", image: true }
    const list = (tracks: Array<{ key: string; language: string; image?: boolean }>) =>
      keepPlaces(groupSubtitles(tracks, (track) => track.language), places)[0]!.tracks.map(({ key }) => key)
    expect(list([image])).toEqual(["image"])
    expect(list([image, { key: "first", language: "de" }])).toEqual(["first", "image"])
    expect(list([image, { key: "second", language: "de" }, { key: "first", language: "de" }])).toEqual([
      "first",
      "second",
      "image",
    ])
  })
})
