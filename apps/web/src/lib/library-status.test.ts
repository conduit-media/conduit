import { expect, test } from "vitest"
import type { LibraryItem, WatchProgress } from "./api"
import { libraryStatus, withoutDropped } from "./library-status"

const show = { id: "show", type: "series", name: "Show" } as LibraryItem
const watched = {
  videoId: "show:1:1",
  mediaType: "series",
  mediaId: "show",
  season: 1,
  episode: 1,
  watched: true,
  positionMs: 100,
  durationMs: 100,
} as WatchProgress

test("the history decides unless a status is saved", () => {
  expect(libraryStatus(show, [], [])).toBe("planning")
  expect(libraryStatus(show, [watched], ["show:1:1", "show:1:2"])).toBe("watching")
  expect(libraryStatus(show, [watched], ["show:1:1"])).toBe("completed")
  expect(libraryStatus({ ...show, status: "on-hold" }, [watched], ["show:1:1"])).toBe("on-hold")
  expect(libraryStatus({ ...show, status: "dropped" }, [], [])).toBe("dropped")
})

test("a series with unknown episodes is still being watched", () => {
  expect(libraryStatus(show, [watched], [])).toBe("watching")
})

test("only dropped titles leave Continue Watching", () => {
  expect(withoutDropped([watched], [])).toEqual([watched])
  expect(withoutDropped([watched], [{ ...show, status: "on-hold" }])).toEqual([watched])
  expect(withoutDropped([watched], [{ ...show, type: "movie", status: "dropped" }])).toEqual([watched])
  expect(withoutDropped([watched], [{ ...show, status: "dropped" }])).toEqual([])
})
