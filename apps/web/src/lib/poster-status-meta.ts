import { queryOptions } from "@tanstack/react-query"
import { addonsForResource } from "./addons"
import type { InstalledAddon } from "./api"
import { loadMeta, type CatalogItem, type MetaItem } from "./core"

/** A title's details, for the episodes that decide whether a series is complete. */
export function posterStatusMetaQuery(
  item: Pick<CatalogItem, "type" | "id">,
  addons: InstalledAddon[],
) {
  return queryOptions({
    queryKey: ["poster-status-meta", item.type, item.id, addons.map((addon) => addon.id)],
    queryFn: async () => {
      const candidates = addonsForResource(addons, "meta", item.type, item.id)
      const results = await Promise.allSettled(
        candidates.map((addon) => loadMeta(addon.manifestUrl, item.type, item.id)),
      )
      const found = results.find(
        (result): result is PromiseFulfilledResult<MetaItem> => result.status === "fulfilled",
      )
      return found?.value ?? null
    },
  })
}
