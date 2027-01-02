import { useEffect, useMemo, useState } from "react"
import { useMutation, useQueries, useQueryClient } from "@tanstack/react-query"
import { api, type InstalledAddon, type LibraryItem, type WatchProgress } from "./api"
import type { CatalogItem } from "./core"
import { libraryQueryKey } from "./library"
import { posterStatusMetaQuery } from "./poster-status-meta"
import { completionEpisodeIds, posterWatchState } from "./watch-status"

/** In the order they are shown. */
export const libraryStatuses = {
  watching: "Watching",
  planning: "Planning",
  completed: "Completed",
  "on-hold": "On Hold",
  dropped: "Dropped",
}
export type LibraryStatus = keyof typeof libraryStatuses
export type ChosenStatus = NonNullable<LibraryItem["status"]>

const fromWatchState = {
  partial: "watching",
  unwatched: "planning",
  complete: "completed",
} as const

export function libraryStatus(
  item: LibraryItem,
  progress: WatchProgress[],
  episodeIds: string[],
): LibraryStatus {
  return item.status ?? fromWatchState[posterWatchState(progress, item, episodeIds)]
}

export function withoutDropped(progress: WatchProgress[], library: LibraryItem[]): WatchProgress[] {
  const dropped = new Set(
    library.filter((item) => item.status === "dropped").map((item) => `${item.type}:${item.id}`),
  )
  return progress.filter((entry) => !dropped.has(`${entry.mediaType}:${entry.mediaId}`))
}

/** The status of each title by `type:id`, or nothing until the episodes that decide it are known. */
export function useLibraryStatuses(
  items: LibraryItem[],
  progress: WatchProgress[] | undefined,
  addons: InstalledAddon[],
  enabled: boolean,
): ReadonlyMap<string, LibraryStatus> | undefined {
  const progressByMedia = useMemo(() => {
    const grouped = new Map<string, WatchProgress[]>()
    for (const entry of progress ?? []) {
      const key = `${entry.mediaType}:${entry.mediaId}`
      const entries = grouped.get(key)
      if (entries) entries.push(entry)
      else grouped.set(key, [entry])
    }
    return grouped
  }, [progress])
  // Only a series that was started can be complete or not, so only those need their episodes.
  const series = enabled
    ? items.filter(
        (item) =>
          item.type === "series" && !item.status && progressByMedia.has(`${item.type}:${item.id}`),
      )
    : []
  const episodes = useQueries({
    queries: series.map((item) => posterStatusMetaQuery(item, addons)),
    combine: (results) => ({
      loading: results.some((result) => result.isLoading),
      videos: results.map((result) => result.data?.videos ?? []),
    }),
  })
  // A title that is marked later counts as Watching while its episodes load.
  const [settled, setSettled] = useState(false)
  const ready = enabled && progress !== undefined && (settled || !episodes.loading)
  useEffect(() => setSettled(ready), [ready])
  if (!ready) return undefined
  const episodeIds = new Map(
    series.map((item, index) => [item.id, completionEpisodeIds(episodes.videos[index] ?? [])]),
  )
  return new Map(
    items.map((item) => {
      const key = `${item.type}:${item.id}`
      const ids = item.type === "series" ? episodeIds.get(item.id) : undefined
      return [key, libraryStatus(item, progressByMedia.get(key) ?? [], ids ?? [])]
    }),
  )
}

export function useSetLibraryStatus(profileId: string, item: CatalogItem) {
  const queryClient = useQueryClient()
  const queryKey = libraryQueryKey(profileId)
  return useMutation({
    mutationFn: (status: ChosenStatus | null) =>
      api(
        `/v1/profiles/${profileId}/library/${encodeURIComponent(item.type)}/${encodeURIComponent(item.id)}/status`,
        { method: "PUT", body: JSON.stringify({ status }) },
      ),
    onMutate: async (status) => {
      await queryClient.cancelQueries({ queryKey })
      const previous = queryClient.getQueryData<{ items: LibraryItem[] }>(queryKey)
      if (previous) {
        queryClient.setQueryData(queryKey, {
          ...previous,
          items: previous.items.map((saved) =>
            saved.type === item.type && saved.id === item.id
              ? { ...saved, status: status ?? undefined }
              : saved,
          ),
        })
      }
      return { previous }
    },
    onError: (_error, _status, context) => {
      if (context?.previous) queryClient.setQueryData(queryKey, context.previous)
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey }),
  })
}
