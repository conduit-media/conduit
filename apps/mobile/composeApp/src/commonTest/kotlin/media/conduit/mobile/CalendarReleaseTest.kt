package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.account.ProgressSummary
import media.conduit.mobile.account.VideoItem

class CalendarReleaseTest {
    @Test
    fun shiftsMonthsAcrossYearBoundaries() {
        assertEquals(CalendarMonth(2025, 12), shiftCalendarMonth(CalendarMonth(2026, 1), -1))
        assertEquals(CalendarMonth(2027, 1), shiftCalendarMonth(CalendarMonth(2026, 12), 1))
    }

    @Test
    fun buildsASundayFirstCalendar() {
        assertEquals(1, calendarMonthOffset(CalendarMonth(2026, 6)))
        assertEquals(29, daysInCalendarMonth(CalendarMonth(2024, 2)))
        assertEquals("2026-06-03", calendarDateKey(CalendarMonth(2026, 6), 3))
    }

    @Test
    fun preservesExactReleaseDatesAndRejectsInvalidValues() {
        assertEquals("2026-06-03", releaseDateKey("2026-06-03T00:00:00.000Z"))
        assertNull(releaseDateKey("2026-02-30"))
        assertNull(releaseDateKey("sometime"))
    }

    @Test
    fun buildsMovieAndEpisodeReleasesInDateOrder() {
        val movie = LibraryItemSummary("movie", "movie", "Movie", updatedAt = "2026-01-01")
        val series = LibraryItemSummary("show", "series", "Show", updatedAt = "2026-01-01")
        val releases = buildMobileCalendarReleases(
            listOf(
                movie to MetaItem("movie", "movie", "Movie", released = "2026-08-20"),
                series to MetaItem(
                    "show",
                    "series",
                    "Show",
                    background = "background.jpg",
                    videos = listOf(
                        VideoItem("episode-2", title = "Second", season = 1, episode = 2, released = "2026-08-12"),
                        VideoItem("unknown", title = "Unknown"),
                    ),
                ),
            ),
        )

        assertEquals(listOf("2026-08-12", "2026-08-20"), releases.map { it.date })
        assertEquals("S1E2 · Second", releases.first().subtitle)
        assertEquals("background.jpg", releases.first().image)
        assertEquals("episode-2", releases.first().videoId)
    }

    private fun releases(vararg episodes: Triple<Int, Int, String>) = buildMobileCalendarReleases(
        listOf(
            LibraryItemSummary("show", "series", "Show", updatedAt = "") to MetaItem(
                "show", "series", "Show",
                videos = episodes.map { (season, episode, date) -> VideoItem("show:$season:$episode", season = season, episode = episode, released = date) },
            ),
        ),
    )

    @Test
    fun showsASeasonThatComesOutAtOnceAsOneEntry() {
        val season = (1..12).map { Triple(2, it, "2026-08-12") }.toTypedArray()
        val groups = groupCalendarReleases(releases(*season, Triple(3, 1, "2026-08-19")))

        assertEquals(listOf("S2E1–E12", "S3E1"), groups.map { it.subtitle })
        assertEquals("show:2:1", groups.first().first.videoId)
    }

    @Test
    fun countsEpisodesThatAreNotInARow() {
        val groups = groupCalendarReleases(releases(Triple(1, 10, "2026-08-12"), Triple(2, 1, "2026-08-12")))

        assertEquals(listOf("2 episodes"), groups.map { it.subtitle })
    }

    @Test
    fun namesDays() {
        val today = CalendarDate(2026, 12, 31)
        assertEquals("Today", calendarDayLabel(today, today))
        assertEquals("Tomorrow", calendarDayLabel(CalendarDate(2027, 1, 1), today))
        assertEquals("Saturday, January 2, 2027", calendarDayLabel(CalendarDate(2027, 1, 2), today))
        assertEquals("Yesterday", calendarDayLabel(CalendarDate(2026, 12, 30), today))
        assertEquals("Tuesday, December 29", calendarDayLabel(CalendarDate(2026, 12, 29), today))
        assertEquals("Saturday, December 26", calendarDayLabel(CalendarDate(2026, 12, 26), CalendarDate(2027, 1, 1)))
    }

    @Test
    fun addsWatchedSeriesThatAreNotSaved() {
        fun watched(type: String, id: String) = ProgressSummary(
            videoId = "$id:1:1", mediaType = type, mediaId = id, name = id, poster = "$id.jpg",
            positionMs = 1, durationMs = 2, watched = true, continueWatching = true, updatedAt = "2026-08-01T00:00:00Z",
        )
        val saved = LibraryItemSummary("saved", "series", "Saved", updatedAt = "2026-01-01")
        val held = saved.copy(id = "held", status = "on-hold")
        val library = calendarLibrary(
            ProfileSnapshot(
                "profile", emptyList(), listOf(saved, held), emptyList(),
                continueWatching = listOf("saved", "held", "other").map { watched("series", it) } + watched("movie", "film"),
            ),
        )

        // What is on hold stays out, also when it was being watched.
        assertEquals(listOf(saved, LibraryItemSummary("other", "series", "other", "other.jpg", updatedAt = "")), library)
    }
}
