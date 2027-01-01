import type { InstalledAddon, Profile } from "./api"
import { loadCatalog, type CatalogItem } from "./core"

export function isLiveType(type: string) {
  return ["tv", "live", "iptv"].includes(type.toLowerCase())
}

export function liveCatalogs(addons: InstalledAddon[]) {
  return addons
    .filter((a) => a.enabled)
    .flatMap((addon) =>
      addon.manifest.catalogs
        .filter(
          (c) => isLiveType(c.type) && !c.extra?.some((e) => e.isRequired && e.name !== "genre"),
        )
        .map((catalog) => ({
          addon,
          catalog,
          key: JSON.stringify([addon.id, catalog.type, catalog.id]),
        })),
    )
}

export type LiveFavorite = NonNullable<Profile["liveFavorites"]>[number]
export function liveKey(item: LiveFavorite) {
  return JSON.stringify([item.addonId, item.type, item.id])
}

/** Searches every live catalog. Those that cannot search are filtered here. */
export async function searchLive(catalogs: ReturnType<typeof liveCatalogs>, query: string) {
  const answers = await Promise.allSettled(
    catalogs.map(async ({ addon, catalog }) => {
      const extra = catalog.extra ?? []
      const searchable = extra.some((e) => e.name === "search")
      const group = extra.find((e) => e.name === "genre" && e.isRequired)?.options?.[0]
      const items = await loadCatalog(addon.manifestUrl, catalog.type, catalog.id, [
        ...(group ? [{ name: "genre", value: group }] : []),
        ...(searchable ? [{ name: "search", value: query }] : []),
      ])
      return items
        .filter((item) => item.type === catalog.type)
        .filter(
          (item) =>
            searchable ||
            `${item.name} ${item.description ?? ""}`.toLowerCase().includes(query.toLowerCase()),
        )
        .map((item) => ({ ...item, addonId: addon.id }))
    }),
  )
  const failed = answers.find((answer) => answer.status === "rejected")
  if (failed && answers.every((answer) => answer.status === "rejected")) throw failed.reason
  return answers.flatMap((answer) => (answer.status === "fulfilled" ? answer.value : []))
}

export function liveInfo(item: CatalogItem) {
  // Some providers put programme details in human-readable lines instead of a guide.
  const lines = item.description?.split("\n") ?? []
  const field = (label: string) =>
    lines
      .find((line) => line.match(/^[^\p{L}]*([a-z]+):/iu)?.[1]?.toLowerCase() === label)
      ?.replace(/^[^:]+:\s*/, "")
  return { now: field("now") || item.releaseInfo, next: field("next") }
}
