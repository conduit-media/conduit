import { useState } from "react"
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { Star, Tv } from "lucide-react"
import { api, type InstalledAddon, type Profile } from "../lib/api"
import { loadCatalog, type CatalogItem } from "../lib/core"
import { liveCatalogs, liveInfo, liveKey, searchLive, type LiveFavorite } from "../lib/live-tv"
import { catalogTitle, useAllowedTitles } from "../lib/ratings"
import { RatingLimitNotice } from "./rating-limit"
import { PageHeader, pageClassName } from "./ui/page"
import { Button } from "./ui/button"
import { Select } from "./ui/select"

export function useLiveSettings(profile: Profile) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (changes: Pick<Profile, "liveTv" | "liveFavorites">) =>
      api("/v1/profiles/" + profile.id, { method: "PATCH", body: JSON.stringify(changes) }),
    onSuccess: () => client.invalidateQueries({ queryKey: ["bootstrap"] }),
  })
}

const FAVORITES = "favorites"

export function LiveTv({
  profile,
  addons,
  query,
  onSelect,
  onManage,
}: {
  profile: Profile
  addons: InstalledAddon[]
  /** What the search field in the app's header has. It searches every live catalog. */
  query: string
  onSelect: (item: CatalogItem, addonId: string) => void
  onManage: () => void
}) {
  const catalogs = liveCatalogs(addons)
  const [key, setKey] = useState("")
  const [genre, setGenre] = useState("")
  const save = useLiveSettings(profile)
  const favorites = profile.liveFavorites ?? []
  const pins = new Set(favorites.map(liveKey))
  const searching = !!query
  const pinned = key === FAVORITES
  const source = catalogs.find((c) => c.key === key) ?? catalogs[0]
  const extra = source?.catalog.extra ?? []
  const group = extra.find((e) => e.name === "genre")
  const selectedGroup = group?.options?.includes(genre)
    ? genre
    : group?.isRequired
      ? group.options?.[0]
      : undefined
  const list = useInfiniteQuery({
    queryKey: ["live", profile.id, source?.key, selectedGroup],
    enabled: !!source && !pinned && !searching,
    initialPageParam: 0,
    refetchInterval: 120000,
    queryFn: ({ pageParam }) =>
      loadCatalog(source.addon.manifestUrl, source.catalog.type, source.catalog.id, [
        ...(selectedGroup ? [{ name: "genre", value: selectedGroup }] : []),
        ...(pageParam ? [{ name: "skip", value: String(pageParam) }] : []),
      ]),
    getNextPageParam: (last, pages) => {
      if (!extra.some((e) => e.name === "skip") || !last.length) return
      const seen = new Set(
        pages
          .slice(0, -1)
          .flat()
          .map((i) => i.id),
      )
      if (last.some((i) => !seen.has(i.id))) return pages.flat().length
    },
  })
  const found = useQuery({
    queryKey: ["live-search", profile.id, catalogs.map((c) => c.key), query],
    enabled: searching,
    queryFn: () => searchLive(catalogs, query),
  })
  const result = searching ? found : list
  const local = pinned && !searching
  const rows: (CatalogItem & LiveFavorite)[] = searching
    ? (found.data ?? [])
    : pinned
      ? favorites.filter((f) =>
          catalogs.some((c) => c.addon.id === f.addonId && c.catalog.type === f.type),
        )
      : (list.data?.pages.flat() ?? [])
          .filter((item) => item.type === source?.catalog.type)
          .map((item) => ({ ...item, addonId: source.addon.id }))
  const unique = [...new Map(rows.map((item) => [liveKey(item), item])).values()]
  const allowed = useAllowedTitles(unique, catalogTitle)
  const shown = allowed.items
  return (
    <div className={pageClassName}>
      <PageHeader
        title="Live TV"
        className="mb-5 min-h-10 items-center"
        actions={
          source &&
          !searching && (
            <div className="flex w-full flex-wrap gap-3 sm:w-auto">
              <Select
                label="Live catalog"
                value={pinned ? FAVORITES : source.key}
                onChange={(value) => {
                  setKey(value)
                  setGenre("")
                }}
                options={[
                  ...catalogs.map(
                    (c) =>
                      [
                        c.key,
                        `${c.catalog.name ?? c.catalog.id} · ${c.addon.manifest.name}`,
                      ] as const,
                  ),
                  [FAVORITES, "★ Favorites"],
                ]}
              />
              {!pinned && !!group?.options?.length && (
                <Select
                  label="Channel group"
                  value={selectedGroup ?? ""}
                  onChange={setGenre}
                  options={[
                    ...(group.isRequired ? [] : [["", "All groups"] as const]),
                    ...group.options.map((g) => [g, g] as const),
                  ]}
                />
              )}
            </div>
          )
        }
      />
      {!source ? (
        <div className="grid justify-items-start gap-4">
          <p>Install an add-on with live TV, or an M3U playlist, to get started.</p>
          <Button variant="secondary" onClick={onManage}>
            Manage add-ons
          </Button>
        </div>
      ) : (
        <>
          {save.isError && <p role="alert">Couldn’t save favorites. Try again.</p>}
          {!local && result.isPending ? (
            <p role="status">Loading live TV…</p>
          ) : !local && result.isError && !result.data ? (
            <Button onClick={() => result.refetch()}>Couldn’t load live TV. Retry</Button>
          ) : !shown.length && allowed.limited && unique.length > 0 && !allowed.items.length ? (
            <RatingLimitNotice checking={allowed.checking} error={allowed.error} />
          ) : !shown.length ? (
            <p>
              {local
                ? "Star a channel or event to find it here."
                : searching
                  ? `No channels or events match “${query}”.`
                  : "Nothing here right now."}
            </p>
          ) : null}
          <div className="grid grid-cols-2 gap-x-3 gap-y-5 sm:grid-cols-3 sm:gap-x-4 lg:grid-cols-4 2xl:grid-cols-5 min-[1800px]:grid-cols-6">
            {shown.map((item) => {
              const { addonId, type, id, name } = item
              const { now, next } = liveInfo(item)
              // A playlist only has channel logos. They need room around them, and a background
              // that both black and white ones show on.
              const onlyLogo = !!item.poster && item.logo === item.poster
              const saved = pins.has(liveKey(item))
              const title = name.replace(/^(?:🔴 LIVE: |⏱️ |📺 )/u, "")
              const category =
                item.genres?.[0]?.replace(/^[^\p{L}\p{N}]+/u, "") ||
                addons.find((a) => a.id === addonId)?.manifest.name
              return (
                <div
                  key={liveKey(item)}
                  className="group relative"
                >
                  <button
                    className="block w-full text-left outline-none"
                    title={[title, now, next].filter(Boolean).join(" · ")}
                    onClick={() => onSelect(item, addonId)}
                  >
                    <span className={`grid aspect-video w-full place-items-center overflow-hidden rounded-xl ${onlyLogo ? "bg-zinc-600" : "bg-zinc-900"} ring-1 ring-white/[0.06] transition group-hover:ring-white/30 group-has-[:focus-visible]:ring-2 group-has-[:focus-visible]:ring-amber-400/80`}>
                      {item.poster ? (
                        <img
                          alt=""
                          loading="lazy"
                          referrerPolicy="no-referrer"
                          className={"aspect-video w-full object-contain" + (onlyLogo ? " p-[12%]" : "")}
                          src={item.poster}
                        />
                      ) : (
                        <Tv className="text-zinc-500" />
                      )}
                    </span>
                    <span className="block pt-2">
                      <span className="line-clamp-2 text-sm font-medium leading-5 text-zinc-100">
                        {title}
                      </span>
                      <span className="mt-0.5 flex items-center justify-between gap-2 text-xs text-zinc-400">
                        {now && now !== item.releaseInfo ? (
                          <span className="truncate">{now}</span>
                        ) : (
                          <>
                            <span className="truncate">{category}</span>
                            <span className="shrink-0 tabular-nums">{now}</span>
                          </>
                        )}
                      </span>
                      {next && (
                        <span className="block truncate text-xs text-zinc-400">Next · {next}</span>
                      )}
                    </span>
                  </button>
                  <button
                    className="absolute right-1.5 top-1.5 grid size-8 place-items-center rounded-full bg-black/65 text-white hover:text-amber-300 aria-pressed:text-amber-300 sm:opacity-0 sm:group-hover:opacity-100 sm:focus-visible:opacity-100 sm:aria-pressed:opacity-100"
                    aria-label={"Favorite " + name}
                    aria-pressed={saved}
                    disabled={save.isPending}
                    onClick={() =>
                      save.mutate({
                        liveFavorites: saved
                          ? favorites.filter((f) => liveKey(f) !== liveKey(item))
                          : [...favorites, { addonId, type, id, name }],
                      })
                    }
                  >
                    <Star size={19} fill={saved ? "currentColor" : "none"} />
                  </button>
                </div>
              )
            })}
          </div>
          {!local && !searching && list.hasNextPage && (
            <Button disabled={list.isFetching} onClick={() => list.fetchNextPage()}>
              {list.isFetchNextPageError ? "Retry" : "Load more"}
            </Button>
          )}
        </>
      )}
    </div>
  )
}
