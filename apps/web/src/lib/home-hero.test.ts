import { expect, it } from "vitest"
import type { CatalogItem } from "./core"
import { heroTitles, ratingOf } from "./home-hero"

const title = (id: string, background?: string): CatalogItem => ({
  id,
  type: "movie",
  name: id,
  background,
})

it("shows the pictured titles of the first row that has any, another one first each day", () => {
  const rows = [[title("plain")], [title("bare"), title("a", "a.jpg"), title("b", "b.jpg")]]
  const on = (day: number, hour: number) =>
    heroTitles(rows, new Date(2026, 0, day, hour))
      .map(({ id }) => id)
      .join("")
  expect(on(1, 1)).toBe(on(1, 23))
  expect([on(1, 12), on(2, 12)].sort()).toEqual(["ab", "ba"])
  expect(heroTitles([[title("plain")]])).toEqual([])
  const long = Array.from({ length: 12 }, (_, index) => title(`${index}`, "picture.jpg"))
  expect(heroTitles([long])).toHaveLength(10)
})

it("only shows real ratings", () => {
  const ratings = ["8.4", 9, "0", "N/A", undefined, null, "", true, {}]
  expect(ratings.map((imdbRating) => ratingOf({ imdbRating }))).toEqual([
    "8.4",
    "9.0",
    ...Array(7).fill(undefined),
  ])
})
