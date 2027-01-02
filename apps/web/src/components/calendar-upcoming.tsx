import { useLayoutEffect, useMemo, useRef } from "react"
import { CalendarDays, Film, Play } from "lucide-react"
import {
  dayLabel,
  groupReleases,
  upcomingStart,
  type CalendarRelease,
  type ReleaseGroup,
} from "../lib/calendar"
import type { CatalogItem } from "../lib/core"
import { EmptyState } from "./ui/empty-state"

type OnSelect = (item: CatalogItem, videoId?: string) => void

const compactDate = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" })

/** The last days and everything after them, by day. Opens on today. */
export function UpcomingReleases({
  releases,
  today,
  onSelect,
}: {
  releases: CalendarRelease[]
  today: string
  onSelect: OnSelect
}) {
  const listRef = useRef<HTMLDivElement>(null)
  const days = useMemo(() => {
    const start = upcomingStart(today)
    const days = new Map<string, ReleaseGroup[]>()
    for (const group of groupReleases(releases.filter((release) => release.date >= start))) {
      const day = days.get(group.first.date)
      if (day) day.push(group)
      else days.set(group.first.date, [group])
    }
    return [...days]
  }, [releases, today])
  // Today, the next day with a release, or else the last one.
  const openOn = (days.find(([date]) => date >= today) ?? days.at(-1))?.[0]
  const loaded = days.length > 0
  useLayoutEffect(() => {
    const list = listRef.current
    const day = list?.querySelector<HTMLElement>("[data-open-on]")
    if (list && day) list.scrollTop += day.getBoundingClientRect().top - list.getBoundingClientRect().top
  }, [loaded])
  if (!days.length) {
    return (
      <EmptyState
        framed
        icon={CalendarDays}
        title="Nothing new or coming up"
        description="New dates for saved titles and the series you watch show up here."
      />
    )
  }
  return (
    <div
      ref={listRef}
      data-page-scroll
      className="-mr-4 min-h-0 flex-1 overflow-y-auto pb-8 pr-4 sm:-mr-6 sm:pr-6 2xl:-mr-8 2xl:pr-8"
    >
      {days.map(([date, groups]) => (
        <section
          data-open-on={date === openOn || undefined}
          className="grid max-w-6xl gap-3 border-t border-zinc-800/80 py-5 md:grid-cols-[13rem_minmax(0,1fr)] md:gap-6"
          key={date}
        >
          <h2
            className={`self-start text-base font-semibold md:sticky md:top-0 md:pt-3 ${
              date === today ? "text-amber-400" : date < today ? "text-zinc-500" : "text-zinc-100"
            }`}
          >
            {dayLabel(date)}
          </h2>
          <div className="grid gap-2 lg:grid-cols-2">
            {groups.map(({ key, first, subtitle }) => (
              <ReleaseRow key={key} release={first} subtitle={subtitle} onSelect={onSelect} />
            ))}
          </div>
        </section>
      ))}
    </div>
  )
}

export function ReleaseRow({
  release,
  subtitle = release.subtitle,
  showDate = false,
  onSelect,
}: {
  release: CalendarRelease
  subtitle?: string
  showDate?: boolean
  onSelect: OnSelect
}) {
  return (
    <button
      className="group flex w-full min-w-0 items-center gap-3 rounded-xl border border-zinc-800 bg-zinc-900/75 p-3 text-left transition hover:border-amber-400/40 hover:bg-zinc-800"
      onClick={() => onSelect(release.item, release.video?.id)}
    >
      <ReleaseImage
        release={release}
        className={`shrink-0 rounded-md ${showDate ? "h-14 w-10" : "h-[4.5rem] w-12"}`}
      />
      <span className="min-w-0 flex-1">
        {showDate && (
          <span className="mb-1 block text-xs font-semibold text-amber-400">
            {formatDateKey(release.date)}
          </span>
        )}
        <span className="block truncate text-sm font-medium">{release.title}</span>
        <span className="mt-0.5 block truncate text-xs text-zinc-400">{subtitle}</span>
      </span>
      <Play
        className="shrink-0 text-zinc-500 transition group-hover:text-amber-300"
        fill="currentColor"
        size={16}
      />
    </button>
  )
}

export function ReleaseImage({
  release,
  className,
}: {
  release: CalendarRelease
  className: string
}) {
  return release.image ? (
    <img
      className={`${className} object-cover`}
      src={release.image}
      alt=""
      loading="lazy"
      referrerPolicy="no-referrer"
    />
  ) : (
    <span className={`${className} grid place-items-center bg-zinc-800 text-zinc-500`}>
      <Film size={18} />
    </span>
  )
}

function formatDateKey(value: string): string {
  const [year, month, day] = value.split("-").map(Number)
  return compactDate.format(new Date(year!, month! - 1, day))
}
