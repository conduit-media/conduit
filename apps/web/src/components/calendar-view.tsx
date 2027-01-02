import { useMemo, useState } from "react"
import { useQuery } from "@tanstack/react-query"
import {
  AlertCircle,
  CalendarDays,
  ChevronLeft,
  ChevronRight,
  LoaderCircle,
  Play,
  RotateCcw,
  StretchHorizontal,
} from "lucide-react"
import type { InstalledAddon, WatchProgress } from "../lib/api"
import {
  dateKey,
  daysInMonth,
  groupReleases,
  mondayOffset,
  monthFor,
  monthKey,
  releaseDateKey,
  shiftMonth,
  unsavedSeries,
  type CalendarMonth,
  type CalendarRelease,
  type ReleaseGroup,
} from "../lib/calendar"
import { addonsForResource } from "../lib/addons"
import { loadMeta, type CatalogItem, type MetaItem } from "../lib/core"
import { useLibrary } from "../lib/library"
import { catalogTitle, useAllowedTitles } from "../lib/ratings"
import { episodeLabel, normalizeMetaItem } from "../lib/metadata"
import { readPreferences, writePreferences, type CalendarViewMode } from "../lib/preferences"
import { cn } from "../lib/utils"
import { ReleaseImage, ReleaseRow, UpcomingReleases } from "./calendar-upcoming"
import { useProgressList } from "./progress-view"
import { Card } from "./ui/card"
import { PageHeader, pageClassName } from "./ui/page"
import { EmptyState } from "./ui/empty-state"

const WEEKDAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]

interface ResolvedTitle {
  saved: CatalogItem
  meta: MetaItem
}

const NO_PROGRESS: WatchProgress[] = []

export function CalendarView({
  profileId,
  addons,
  onSelect,
}: {
  profileId: string
  addons: InstalledAddon[]
  onSelect: (item: CatalogItem, videoId?: string) => void
}) {
  const [month, setMonth] = useState<CalendarMonth>(() => monthFor(new Date()))
  const currentMonth = monthFor(new Date())
  const library = useLibrary(profileId)
  const progress = useProgressList(profileId, "continue")
  const recent = useProgressList(profileId, "status", 1000)
  const [view, setView] = useState(() => readPreferences().calendarView)
  // Saved titles that are not On Hold or Dropped, and series that are only being watched.
  const titles = useMemo((): CatalogItem[] => {
    const saved = library.data?.items ?? []
    const dismissed = (recent.data ?? NO_PROGRESS).filter((row) => row.dismissed)
    return [
      ...saved.filter((item) => !item.status),
      ...unsavedSeries([...(progress.data ?? NO_PROGRESS), ...dismissed], saved),
    ]
  }, [library.data, progress.data, recent.data])
  const { items } = useAllowedTitles(titles, catalogTitle)
  const metadata = useQuery({
    queryKey: [
      "calendar-metadata",
      profileId,
      items.map((item) => `${item.type}:${item.id}`).sort(),
      addons.map((addon) => [addon.id, addon.enabled]),
    ],
    enabled: Boolean(library.data) && !progress.isPending && !recent.isPending,
    queryFn: async (): Promise<ResolvedTitle[]> =>
      Promise.all(
        items.map(async (saved) => ({
          saved,
          meta: await resolveMetadata(addons, saved),
        })),
      ),
  })
  const allReleases = useMemo(() => buildReleases(metadata.data ?? []), [metadata.data])
  const releases = useMemo(
    () => allReleases.filter((release) => release.date.startsWith(monthKey(month))),
    [allReleases, month],
  )
  const groups = useMemo(() => groupReleases(releases), [releases])
  const groupsByDate = useMemo(() => {
    const grouped = new Map<string, ReleaseGroup[]>()
    for (const group of groups) {
      const values = grouped.get(group.first.date) ?? []
      values.push(group)
      grouped.set(group.first.date, values)
    }
    return grouped
  }, [groups])
  const cells = useMemo(
    () => [
      ...Array.from({ length: mondayOffset(month) }, () => undefined),
      ...Array.from({ length: daysInMonth(month) }, (_, index) => index + 1),
    ],
    [month],
  )
  // Pad the last week so every row has seven bordered cells.
  const paddedCells = [...cells, ...Array.from({ length: (7 - (cells.length % 7)) % 7 }, () => undefined)]
  const weekCount = Math.ceil(cells.length / 7)
  const monthLabel = new Intl.DateTimeFormat(undefined, {
    month: "long",
    year: "numeric",
  }).format(new Date(month.year, month.month, 1))
  const isCurrentMonth = monthKey(month) === monthKey(currentMonth)
  const today = dateKey(currentMonth, new Date().getDate())
  const error = library.error ?? progress.error ?? recent.error ?? metadata.error

  return (
    <main
      className={cn(
        pageClassName,
        view === "month"
          ? "xl:flex xl:h-[calc(100vh-4rem-1px)] xl:flex-col xl:overflow-hidden xl:pb-8"
          : "flex h-full flex-col pb-0",
      )}
    >
      {/* One top row on xl: title, month switcher over the grid, release count and view over the rail. */}
      <div
        className={cn(
          "mb-5 grid shrink-0 grid-cols-[minmax(0,1fr)_auto] items-end gap-5",
          view === "month" && "xl:grid-cols-[auto_minmax(0,1fr)_20rem]",
        )}
      >
        <PageHeader
          className="mb-0"
          title="Calendar"
          description="Releases from your library and the series you watch."
        />
        <div className="flex items-center gap-3 xl:order-last">
          {view === "month" && <div className="hidden flex-1 xl:block">
            <ReleaseRailHeader releaseCount={releases.length} />
          </div>}
          <ViewSwitch
            view={view}
            onChange={(calendarView) => {
              setView(calendarView)
              writePreferences({ ...readPreferences(), calendarView })
            }}
          />
        </div>
        {view === "month" && <div className="col-span-2 flex xl:col-span-1 xl:justify-center">
          <MonthControl
            monthLabel={monthLabel}
            isCurrentMonth={isCurrentMonth}
            onPrevious={() => setMonth((value) => shiftMonth(value, -1))}
            onNext={() => setMonth((value) => shiftMonth(value, 1))}
            onToday={() => setMonth(currentMonth)}
          />
        </div>}
      </div>

      {(library.isLoading || progress.isLoading || recent.isLoading || metadata.isLoading) && (
        <div className="flex min-h-96 items-center justify-center gap-3 text-zinc-400">
          <LoaderCircle className="animate-spin text-amber-400" /> Building your calendar…
        </div>
      )}
      {error && (
        <Card className="mb-5 border-red-900/70 bg-red-950/30 p-5 text-red-200">
          <AlertCircle className="mr-2 inline" size={18} />
          {error.message}
        </Card>
      )}
      {metadata.data && view === "upcoming" && (
        <UpcomingReleases releases={allReleases} today={today} onSelect={onSelect} />
      )}
      {metadata.data && view === "month" && (
        <div className="grid items-start gap-5 xl:min-h-0 xl:flex-1 xl:grid-cols-[minmax(0,1fr)_20rem]">
          <div className="min-w-0 xl:h-full xl:min-h-0">
            <section className="min-w-0 overflow-hidden rounded-2xl border border-zinc-800 bg-zinc-900 xl:h-full">
              <div className="h-full overflow-x-auto">
                <div className="flex h-full min-w-[760px] flex-col">
                  <div className="grid grid-cols-7 border-b border-zinc-800 bg-zinc-900/90">
                    {WEEKDAYS.map((day) => (
                      <div
                        className="px-3 py-3 text-xs font-semibold text-zinc-400"
                        key={day}
                      >
                        {day}
                      </div>
                    ))}
                  </div>
                  <div
                    className="grid flex-1 grid-cols-7 xl:min-h-0"
                    style={{ gridTemplateRows: `repeat(${weekCount}, minmax(0, 1fr))` }}
                  >
                    {paddedCells.map((day, index) =>
                      day ? (
                        <CalendarDay
                          key={day}
                          day={day}
                          today={today === dateKey(month, day)}
                          groups={groupsByDate.get(dateKey(month, day)) ?? []}
                          onSelect={onSelect}
                        />
                      ) : (
                        <div
                          className="min-h-32 border-b border-r border-zinc-800/80 bg-zinc-950/35 xl:min-h-0"
                          key={`blank-${index}`}
                        />
                      ),
                    )}
                  </div>
                </div>
              </div>
            </section>
          </div>

          <aside className="xl:flex xl:h-full xl:min-h-0 xl:flex-col">
            <div className="mb-3 shrink-0 xl:hidden">
              <ReleaseRailHeader releaseCount={releases.length} />
            </div>
            <div data-page-scroll className="max-h-[calc(100vh-10rem)] space-y-2 overflow-y-auto pr-1 xl:min-h-0 xl:flex-1 xl:max-h-none">
              {groups.length ? (
                groups.map(({ key, first, subtitle }) => (
                  <ReleaseRow key={key} release={first} subtitle={subtitle} showDate onSelect={onSelect} />
                ))
              ) : (
                <EmptyState
                  framed
                  icon={CalendarDays}
                  title="No releases this month"
                  description="Save a title, watch a series, or try another month."
                />
              )}
            </div>
          </aside>
        </div>
      )}
    </main>
  )
}

/** Its icon is the view that it opens. */
function ViewSwitch({
  view,
  onChange,
}: {
  view: CalendarViewMode
  onChange: (view: CalendarViewMode) => void
}) {
  const next = view === "month" ? "upcoming" : "month"
  const Icon = next === "month" ? CalendarDays : StretchHorizontal
  return (
    <button
      aria-label={`Show ${next}`}
      className="grid size-10 place-items-center rounded-lg border border-zinc-800 bg-zinc-900 text-zinc-300 transition hover:bg-zinc-800 hover:text-white"
      onClick={() => onChange(next)}
      title={`Show ${next}`}
    >
      <Icon size={18} />
    </button>
  )
}

function MonthControl({
  monthLabel,
  isCurrentMonth,
  onPrevious,
  onNext,
  onToday,
}: {
  monthLabel: string
  isCurrentMonth: boolean
  onPrevious: () => void
  onNext: () => void
  onToday: () => void
}) {
  return (
    <div className="flex h-10 items-center rounded-lg border border-zinc-800 bg-zinc-900 p-1">
      <MonthButton label="Previous month" onClick={onPrevious}>
        <ChevronLeft size={18} />
      </MonthButton>
      <div className="min-w-40 px-3 text-center">
        <p className="text-sm font-semibold text-zinc-100">{monthLabel}</p>
      </div>
      <MonthButton label="Next month" onClick={onNext}>
        <ChevronRight size={18} />
      </MonthButton>
      {!isCurrentMonth && (
        <button
          className="ml-1 flex h-8 items-center gap-2 rounded-md px-3 text-xs font-semibold text-zinc-400 transition hover:bg-zinc-800 hover:text-white"
          onClick={onToday}
        >
          <RotateCcw size={14} /> Today
        </button>
      )}
    </div>
  )
}

function ReleaseRailHeader({ releaseCount }: { releaseCount: number }) {
  return (
    <div className="flex h-10 w-full items-center justify-between px-1">
      <p className="text-sm font-semibold text-zinc-100">This month</p>
      <p className="text-xs tabular-nums text-zinc-400">
        {releaseCount} {releaseCount === 1 ? "release" : "releases"}
      </p>
    </div>
  )
}

function MonthButton({
  label,
  onClick,
  children,
}: {
  label: string
  onClick: () => void
  children: React.ReactNode
}) {
  return (
    <button
      aria-label={label}
      className="grid size-8 place-items-center rounded-md text-zinc-400 transition hover:bg-zinc-800 hover:text-white"
      onClick={onClick}
    >
      {children}
    </button>
  )
}

function CalendarDay({
  day,
  today,
  groups,
  onSelect,
}: {
  day: number
  today: boolean
  groups: ReleaseGroup[]
  onSelect: (item: CatalogItem, videoId?: string) => void
}) {
  return (
    <div className="min-h-32 overflow-hidden border-b border-r border-zinc-800/80 p-2.5 xl:min-h-0">
      <div className="flex items-center justify-between">
        <span
          className={`grid size-6 place-items-center rounded-full text-xs font-medium tabular-nums ${
            today ? "bg-amber-400 font-semibold text-zinc-950" : "text-zinc-400"
          }`}
        >
          {day}
        </span>
        {/* Not all of them may fit. The list has the rest. */}
        {groups.length > 1 && (
          <span className="text-xs tabular-nums text-zinc-400">{groups.length} titles</span>
        )}
      </div>
      <div className="mt-2 flex h-[calc(100%-2rem)] gap-1.5 overflow-hidden">
        {groups.map(({ key, first, subtitle }) => (
          <button
            aria-label={`${first.title}, ${subtitle}`}
            className="group relative h-full max-h-[7.1rem] w-auto shrink-0 aspect-[2/3] overflow-hidden rounded-lg border border-zinc-700 bg-zinc-900 text-left shadow-md transition hover:z-10 hover:-translate-y-0.5 hover:border-amber-400/70 hover:shadow-xl hover:shadow-black/50 focus-visible:outline-2 focus-visible:outline-amber-400"
            key={key}
            title={`${first.title} · ${subtitle}`}
            onClick={() => onSelect(first.item, first.video?.id)}
          >
            <ReleaseImage release={first} className="h-full w-full" />
            <span className="absolute inset-0 grid place-items-center bg-zinc-950/65 opacity-0 transition group-hover:opacity-100 group-focus-visible:opacity-100">
              <span className="grid size-9 place-items-center rounded-full bg-amber-400 text-zinc-950 shadow-lg">
                <Play fill="currentColor" size={16} />
              </span>
            </span>
            <span className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black via-black/75 to-transparent px-1.5 pb-1.5 pt-5 text-[10px] font-semibold leading-tight">
              {/* Without the episode's title, which would cover a small poster. */}
              {subtitle.split(" · ", 1)[0]}
            </span>
          </button>
        ))}
      </div>
    </div>
  )
}

async function resolveMetadata(
  addons: InstalledAddon[],
  saved: CatalogItem,
): Promise<MetaItem> {
  const candidates = addonsForResource(addons, "meta", saved.type, saved.id)
  const attempts = await Promise.allSettled(
    candidates.map((addon) => loadMeta(addon.manifestUrl, saved.type, saved.id)),
  )
  const match = attempts.find(
    (result): result is PromiseFulfilledResult<MetaItem> => result.status === "fulfilled",
  )
  return normalizeMetaItem(match?.value, saved)
}

function buildReleases(items: ResolvedTitle[]): CalendarRelease[] {
  const releases: CalendarRelease[] = items.flatMap(({ saved, meta }): CalendarRelease[] => {
      const item: CatalogItem = meta
      if (saved.type === "movie") {
        const date = releaseDateKey(meta.released)
        return date
          ? [{
              key: `movie:${saved.id}:${date}`,
              titleKey: `movie:${saved.id}`,
              date,
              item,
              image: meta.poster,
              title: meta.name,
              subtitle: "Movie release",
            }]
          : []
      }

      return (meta.videos ?? []).flatMap((video) => {
        const date = releaseDateKey(video.released)
        return date
          ? [{
              key: `series:${saved.id}:${video.id}:${date}`,
              titleKey: `series:${saved.id}`,
              date,
              item,
              video,
              image: meta.poster ?? video.thumbnail,
              title: meta.name,
              subtitle: `${episodeLabel(video)}${video.title ? ` · ${video.title}` : ""}`,
            }]
          : []
      })
    })
  return releases.sort((a, b) =>
      a.date.localeCompare(b.date) ||
      a.title.localeCompare(b.title) ||
      (a.video?.season ?? 0) - (b.video?.season ?? 0) ||
      (a.video?.episode ?? 0) - (b.video?.episode ?? 0),
  )
}
