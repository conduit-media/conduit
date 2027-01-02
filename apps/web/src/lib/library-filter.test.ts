import { describe, expect, it } from "vitest"
import { filterLabels, filterLibrary } from "./library-filter"

const items = [
  { type: "movie", releaseInfo: "1994", genres: ["Drama", "Crime"] },
  { type: "movie", releaseInfo: "1999", genres: ["Sci-Fi"] },
  { type: "series", releaseInfo: "2019-2023", genres: ["Drama"] },
  { type: "series" },
]

describe("library filters", () => {
  it("combines filters and offers what is left", () => {
    expect(filterLibrary(items, {}).matches).toEqual([0, 1, 2, 3])
    expect(filterLibrary(items, { type: "movie", decade: 1990 })).toEqual({
      matches: [0, 1],
      types: ["movie", "series"],
      genres: ["Crime", "Drama", "Sci-Fi"],
      decades: [1990],
      years: [1999, 1994],
    })
    expect(filterLibrary(items, { genre: "Drama", decade: 2010, year: 2019 }).matches).toEqual([2])
  })

  it("names the filters that are on", () => {
    expect(filterLabels({})).toEqual([])
    expect(filterLabels({ type: "series", genre: "Drama", decade: 1990 })).toEqual(["Series", "Drama", "1990s"])
    expect(filterLabels({ decade: 1990, year: 1994 })).toEqual(["1994"])
  })
})
