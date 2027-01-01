import { expect, it, vi } from "vitest"
import type { InstalledAddon } from "./api"
import { loadCatalog } from "./core"
import { liveCatalogs, liveKey, liveInfo, searchLive } from "./live-tv"

vi.mock("./core", () => ({ loadCatalog: vi.fn() }))

it("separates live catalogs without moving movies or series from a mixed add-on", () => {
  const addon: InstalledAddon = {
    id: "a",
    manifestId: "test",
    manifestUrl: "https://example.com/manifest.json",
    position: 0,
    enabled: true,
    manifest: {
      id: "test",
      name: "Test",
      version: "1",
      resources: [],
      types: ["movie", "series", "tv"],
      catalogs: [
        { type: "movie", id: "movie" },
        { type: "series", id: "series" },
        { type: "tv", id: "live-now" },
        { type: "tv", id: "channels", extra: [{ name: "skip" }, { name: "search" }] },
      ],
    },
  }
  expect(liveCatalogs([addon, { ...addon, enabled: false }]).map((s) => s.catalog.id)).toEqual([
    "live-now",
    "channels",
  ])
  expect(addon.manifest.catalogs).toHaveLength(4)
})
it("recognizes provider schedule lines without inventing a guide", () => {
  const item = { id: "channel:1", type: "tv", name: "Channel", releaseInfo: "24/7" }
  expect(
    liveInfo({ ...item, description: "News\n▶️ Now: Evening news — until 18:00\nNext: Weather" }),
  ).toEqual({ now: "Evening news — until 18:00", next: "Weather" })
  expect(liveInfo(item).now).toBe("24/7")
  expect(liveKey({ ...item, addonId: "a" })).not.toBe(liveKey({ ...item, addonId: "b" }))
})
it("searches every live catalog, also when one is down or cannot search", async () => {
  const addon = (id: string, extra?: { name: string }[]) =>
    ({
      id,
      enabled: true,
      manifestUrl: id,
      manifest: { name: id, catalogs: [{ type: "tv", id: "all", extra }] },
    }) as unknown as InstalledAddon
  const search = [{ name: "search" }]
  const catalogs = liveCatalogs([addon("down", search), addon("one", search), addon("two")])
  vi.mocked(loadCatalog).mockImplementation(async (url) => {
    if (url === "down") throw new Error("offline")
    return ["World News", "Sports"].map((name) => ({ id: name, type: "tv", name }))
  })
  const found = await searchLive(catalogs, "news")
  expect(loadCatalog).toHaveBeenCalledWith("one", "tv", "all", [{ name: "search", value: "news" }])
  expect(found.map((item) => [item.addonId, item.name])).toEqual([
    ["one", "World News"],
    ["one", "Sports"],
    ["two", "World News"],
  ])
  await expect(searchLive(catalogs.slice(0, 1), "news")).rejects.toThrow("offline")
})
