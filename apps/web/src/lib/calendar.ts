import type { WatchProgress } from "./api"
import { coreValue, type CatalogItem, type Video } from "./core"

export interface CalendarMonth {
  year: number
  month: number
}

export function monthFor(date: Date): CalendarMonth {
  return { year: date.getFullYear(), month: date.getMonth() }
}

export function shiftMonth(value: CalendarMonth, amount: number): CalendarMonth {
  const date = new Date(value.year, value.month + amount, 1)
  return monthFor(date)
}

export function monthKey(value: CalendarMonth): string {
  return `${value.year}-${String(value.month + 1).padStart(2, "0")}`
}

export function releaseDateKey(value?: string): string | undefined {
  return coreValue<string | null>({ type: "releaseDateKey", value: value ?? null }) ?? undefined
}

export function daysInMonth(value: CalendarMonth): number {
  return new Date(value.year, value.month + 1, 0).getDate()
}

export function mondayOffset(value: CalendarMonth): number {
  return (new Date(value.year, value.month, 1).getDay() + 6) % 7
}

export function dateKey(value: CalendarMonth, day: number): string {
  return `${monthKey(value)}-${String(day).padStart(2, "0")}`
}

export interface CalendarRelease {
  key: string
  /** The movie or series, for finding its other releases. */
  titleKey: string
  date: string
  item: CatalogItem
  video?: Video
  image?: string
  title: string
  subtitle: string
}

/** A title's releases on one day, such as a whole season, as one entry that opens the first. */
export interface ReleaseGroup {
  key: string
  first: CalendarRelease
  subtitle: string
}

/** Expects releases in order of date. */
export function groupReleases(releases: CalendarRelease[]): ReleaseGroup[] {
  const groups = new Map<string, CalendarRelease[]>()
  for (const release of releases) {
    const key = `${release.date}:${release.titleKey}`
    const group = groups.get(key)
    if (group) group.push(release)
    else groups.set(key, [release])
  }
  return [...groups].map(([key, group]) => ({ key, first: group[0]!, subtitle: groupSubtitle(group) }))
}

function groupSubtitle(group: CalendarRelease[]): string {
  const first = group[0]!
  if (group.length === 1) return first.subtitle
  const { season, episode } = first.video ?? {}
  const inARow =
    season && episode != null &&
    group.every(({ video }, index) => video?.season === season && video.episode === episode + index)
  return inARow
    ? `S${season} E${episode}–E${episode + group.length - 1}`
    : `${group.length} episodes`
}

/**
 * The series being watched that are not saved. The calendar shows them too. `progress` is Continue
 * Watching and the rows dismissed from it.
 */
export function unsavedSeries(
  progress: WatchProgress[],
  saved: Pick<CatalogItem, "type" | "id">[],
  nowMs = Date.now(),
): CatalogItem[] {
  return coreValue<number[]>({
    type: "unsavedSeries",
    progress,
    saved: saved.map(({ type, id }) => [type, id]),
    nowMs,
  }).map((index) => {
    const { mediaId, mediaType, name, poster } = progress[index]!
    return { id: mediaId, type: mediaType, name, poster }
  })
}

/** How far back Upcoming reaches, for episodes that were missed. */
const RECENT_DAYS = 7

/** The first day in Upcoming. */
export function upcomingStart(today: string): string {
  const [year, month, day] = today.split("-").map(Number)
  const start = new Date(year!, month! - 1, day! - RECENT_DAYS)
  return dateKey(monthFor(start), start.getDate())
}

/** "Yesterday", "Today", "Tomorrow" or the date, with the year if it is a later one. */
export function dayLabel(key: string, now = new Date()): string {
  const [year, month, day] = key.split("-").map(Number)
  const date = new Date(year!, month! - 1, day)
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  if (date.getTime() === today.getTime()) return "Today"
  today.setDate(today.getDate() - 1)
  if (date.getTime() === today.getTime()) return "Yesterday"
  today.setDate(today.getDate() + 2)
  if (date.getTime() === today.getTime()) return "Tomorrow"
  return new Intl.DateTimeFormat(undefined, {
    weekday: "long",
    month: "long",
    day: "numeric",
    ...(date.getFullYear() > now.getFullYear() && { year: "numeric" }),
  }).format(date)
}
