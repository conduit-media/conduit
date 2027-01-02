import { describe, expect, it } from "vitest"
import type { WatchProgress } from "./api"
import {
  dateKey,
  dayLabel,
  daysInMonth,
  groupReleases,
  mondayOffset,
  monthKey,
  releaseDateKey,
  shiftMonth,
  unsavedSeries,
  upcomingStart,
  type CalendarRelease,
} from "./calendar"

describe("calendar dates", () => {
  it("navigates across year boundaries", () => {
    expect(shiftMonth({ year: 2026, month: 0 }, -1)).toEqual({ year: 2025, month: 11 })
    expect(shiftMonth({ year: 2026, month: 11 }, 1)).toEqual({ year: 2027, month: 0 })
  })

  it("builds a Monday-first calendar", () => {
    expect(mondayOffset({ year: 2026, month: 5 })).toBe(0)
    expect(daysInMonth({ year: 2024, month: 1 })).toBe(29)
    expect(monthKey({ year: 2026, month: 5 })).toBe("2026-06")
    expect(dateKey({ year: 2026, month: 5 }, 3)).toBe("2026-06-03")
  })

  it("preserves release calendar dates and rejects invalid values", () => {
    expect(releaseDateKey("2026-06-03T00:00:00.000Z")).toBe("2026-06-03")
    expect(releaseDateKey("2026-02-30")).toBeUndefined()
    expect(releaseDateKey("sometime")).toBeUndefined()
  })
})

describe("upcoming releases", () => {
  const release = (date: string, show: string, season: number, episode: number): CalendarRelease => ({
    key: `${show}:${season}:${episode}`,
    titleKey: show,
    date,
    item: { id: show, type: "series", name: show },
    video: { id: `${show}:${season}:${episode}`, season, episode },
    title: show,
    subtitle: `S${season} E${episode}`,
  })

  it("shows a title once per day", () => {
    const groups = groupReleases([
      release("2026-06-03", "a", 2, 1),
      release("2026-06-03", "a", 2, 2),
      release("2026-06-03", "a", 2, 3),
      release("2026-06-03", "b", 1, 9),
      release("2026-06-10", "a", 2, 4),
    ])
    expect(groups.map(({ first, subtitle }) => [first.key, subtitle])).toEqual([
      ["a:2:1", "S2 E1–E3"],
      ["b:1:9", "S1 E9"],
      ["a:2:4", "S2 E4"],
    ])
  })

  it("counts episodes that are not in a row", () => {
    const groups = groupReleases([
      release("2026-06-03", "a", 1, 10),
      release("2026-06-03", "a", 2, 1),
    ])
    expect(groups.map(({ subtitle }) => subtitle)).toEqual(["2 episodes"])
  })

  it("names days", () => {
    const now = new Date(2026, 11, 31, 23)
    expect(dayLabel("2026-12-30", now)).toBe("Yesterday")
    expect(dayLabel("2026-12-31", now)).toBe("Today")
    expect(dayLabel("2027-01-01", now)).toBe("Tomorrow")
    expect(dayLabel("2027-01-02", now)).toContain("2027")
    expect(dayLabel("2026-12-26", new Date(2027, 0, 1))).not.toContain("2026")
  })

  it("starts Upcoming a week back", () => {
    expect(upcomingStart("2027-01-03")).toBe("2026-12-27")
  })

  it("adds the series being watched that are not saved", () => {
    const row = (mediaType: string, mediaId: string): WatchProgress => ({
      videoId: `${mediaId}:1:1`,
      mediaType,
      mediaId,
      name: mediaId,
      positionMs: 1,
      durationMs: 2,
      watched: false,
      updatedAt: "2026-06-01T00:00:00.000Z",
    })
    const progress = [row("series", "saved"), row("series", "watched"), row("movie", "film")]
    expect(unsavedSeries(progress, [{ type: "series", id: "saved" }])).toEqual([
      { id: "watched", type: "series", name: "watched", poster: undefined },
    ])
  })
})
