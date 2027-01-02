package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.ProgressIndex
import media.conduit.mobile.account.ProgressSummary
import media.conduit.mobile.account.VideoItem

class LibraryStatusTest {
    private val show = LibraryItemSummary("show", "series", "Show", updatedAt = "2026-01-01")
    private val first = VideoItem(id = "show:1:1", season = 1, episode = 1, released = "2020-01-01")
    private val second = VideoItem(id = "show:1:2", season = 1, episode = 2, released = "2020-01-08")
    private val upcoming = VideoItem(id = "show:1:3", season = 1, episode = 3, released = "2999-01-01")
    private val watchedFirst = ProgressIndex(
        listOf(
            ProgressSummary(
                videoId = first.id, mediaType = "series", mediaId = "show", name = "Show",
                positionMs = 100, durationMs = 100, watched = true, updatedAt = "2026-01-02",
            ),
        ),
    )

    @Test
    fun theHistoryDecidesUnlessAStatusIsSaved() {
        assertEquals(LibraryStatus.Planning, libraryStatus(show, ProgressIndex(emptyList()), emptyList()))
        assertEquals(LibraryStatus.Watching, libraryStatus(show, watchedFirst, listOf(first, second)))
        assertEquals(LibraryStatus.Completed, libraryStatus(show, watchedFirst, listOf(first, upcoming)))
        assertEquals(LibraryStatus.OnHold, libraryStatus(show.copy(status = "on-hold"), watchedFirst, listOf(first)))
        assertEquals(LibraryStatus.Dropped, libraryStatus(show.copy(status = "dropped"), ProgressIndex(emptyList()), emptyList()))
    }

    @Test
    fun aSeriesWithUnknownEpisodesIsStillBeingWatched() {
        assertEquals(LibraryStatus.Watching, libraryStatus(show, watchedFirst, emptyList()))
    }

    @Test
    fun onlyDroppedTitlesLeaveContinueWatching() {
        val progress = watchedFirst.forTitle("series", "show")
        assertEquals(progress, withoutDropped(progress, emptyList()))
        assertEquals(progress, withoutDropped(progress, listOf(show.copy(status = "on-hold"), show.copy(type = "movie", status = "dropped"))))
        assertEquals(emptyList(), withoutDropped(progress, listOf(show.copy(status = "dropped"))))
    }
}
