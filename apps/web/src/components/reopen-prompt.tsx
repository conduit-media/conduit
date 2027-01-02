import { useEffect, useMemo } from "react"
import { Play, X } from "lucide-react"
import type { InstalledAddon, WatchProgress } from "../lib/api"
import type { CatalogItem } from "../lib/core"
import { readPreferences } from "../lib/preferences"
import { useAllowedTitles } from "../lib/ratings"
import { endReopenOffer, useReopenOffer, type OpenTitle } from "../lib/reopen"
import {
  continueWatchingTarget,
  NO_PROGRESS,
  PreviewImage,
  progressTitle,
  useContinueWatchingEntries,
  useProgressList,
} from "./progress-view"

const AUTO_DISMISS_MS = 15_000

interface ReopenPromptProps {
  profileId: string
  addons: InstalledAddon[]
  onPlay: (item: CatalogItem, videoId: string, progress: WatchProgress) => void
}

/** Offers to go on with the title that was playing when the page closed. */
export function ReopenPrompt(props: ReopenPromptProps) {
  const title = useReopenOffer()
  return title?.profileId === props.profileId ? <Offer {...props} title={title} /> : null
}

function Offer({ profileId, addons, onPlay, title }: ReopenPromptProps & { title: OpenTitle }) {
  const progress = useProgressList(profileId, "continue", 50)
  const watched = useProgressList(profileId, "status", 1000)
  const ofTitle = useMemo(
    () =>
      (progress.data ?? NO_PROGRESS).filter(
        (item) => item.mediaId === title.mediaId && item.mediaType === title.mediaType,
      ),
    [progress.data, title],
  )
  const allowed = useAllowedTitles(ofTitle, progressTitle)
  const [entry] = useContinueWatchingEntries(allowed.items, addons, watched.data ?? NO_PROGRESS)
  const target = entry && continueWatchingTarget(entry, readPreferences().blurEpisodes)
  const videoId = target?.videoId
  const shown = videoId !== undefined

  useEffect(() => {
    if (!shown) return
    const timer = window.setTimeout(endReopenOffer, AUTO_DISMISS_MS)
    return () => window.clearTimeout(timer)
  }, [shown])

  if (!entry || !target || videoId === undefined) return null
  const { item } = entry
  const episode = [
    target.season != null && target.episode != null && `S${target.season} E${target.episode}`,
    target.episodeTitle,
  ]
  const detail = item.mediaType === "series" ? episode.filter(Boolean).join(" · ") : ""
  return (
    <section
      aria-label="Continue where you left off"
      className="fixed inset-x-3 bottom-24 z-20 mx-auto max-w-[400px] overflow-hidden rounded-xl border border-white/15 bg-zinc-900 shadow-2xl shadow-black/60 md:bottom-6 md:left-auto md:right-6 md:w-[400px]"
    >
      <button
        type="button"
        className="flex w-full items-center gap-3 p-2 pr-12 text-left outline-none transition hover:bg-white/5 focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-amber-300"
        aria-label={`${target.percent > 0 ? "Resume" : "Play"} ${item.name}${detail && `, ${detail}`}`}
        onClick={() => onPlay(target.catalogItem, videoId, item)}
      >
        <span className="relative block aspect-video w-28 shrink-0 overflow-hidden rounded-lg bg-zinc-800">
          <PreviewImage sources={target.images} alt="" />
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold text-white">{item.name}</span>
          {detail && <span className="block truncate text-xs text-zinc-400">{detail}</span>}
          <span className="block truncate text-xs text-zinc-400">{target.badge}</span>
        </span>
        <Play className="shrink-0 fill-amber-400 text-amber-400" size={20} />
      </button>
      <button
        type="button"
        className="absolute right-2 top-1/2 grid size-8 -translate-y-1/2 place-items-center rounded-lg text-zinc-400 outline-none transition hover:bg-white/10 hover:text-white focus-visible:ring-2 focus-visible:ring-amber-300"
        aria-label="Dismiss"
        onClick={endReopenOffer}
      >
        <X size={16} />
      </button>
      {target.percent > 0 && (
        <span className="absolute inset-x-0 bottom-0 h-[3px] bg-white/20">
          <span className="block h-full bg-amber-400" style={{ width: `${target.percent}%` }} />
        </span>
      )}
    </section>
  )
}
