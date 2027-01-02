package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.ProgressIndex
import media.conduit.mobile.account.ProgressSummary
import media.conduit.mobile.account.VideoItem
import media.conduit.mobile.foundation.MemorySecureStore

class ReopenPromptTest {
    private val show = OpenTitle("profile", "series", "show")

    @Test
    fun aTitleLeftInThePlayerIsReturnedOnce() {
        val store = MemorySecureStore()
        OpenTitleStore(store).save(show)

        val reopened = OpenTitleStore(store)
        assertEquals(show, reopened.take())
        assertNull(reopened.take())
    }

    @Test
    fun leavingThePlayerForgetsTheTitle() {
        val titles = OpenTitleStore(MemorySecureStore())
        titles.save(show)
        titles.save(null)

        assertNull(titles.take())
    }

    @Test
    fun offersTheSameVideoUntilItIsFinished() {
        assertEquals("s1e1", show.playable(entries(progress("s1e1", 1, watched = false)))?.targetVideoId)
    }

    @Test
    fun offersTheNextReleasedEpisodeAfterAFinishedOne() {
        assertEquals("s1e2", show.playable(entries(progress("s1e1", 1, watched = true)))?.targetVideoId)
        // Episode 3 is not out yet.
        assertNull(show.playable(entries(progress("s1e2", 2, watched = true))))
    }

    @Test
    fun offersNothingForAnotherTitleOrBeforeTheRowIsReady() {
        assertNull(show.copy(mediaId = "other").playable(entries(progress("s1e1", 1, watched = false))))
        assertNull(show.playable(null))
    }

    private fun entries(progress: ProgressSummary): List<ContinueWatchingEntry> {
        val videos = listOf(
            VideoItem("s1e1", season = 1, episode = 1, released = "2026-08-01T10:00:00Z"),
            VideoItem("s1e2", season = 1, episode = 2, released = "2026-08-08T10:00:00Z"),
            VideoItem("s1e3", season = 1, episode = 3, released = "2026-08-15T10:00:00Z"),
        )
        return continueWatchingEntries(
            listOf(progress), ProgressIndex(listOf(progress)),
            mapOf("series:show" to MetaItem("show", "series", "Show", videos = videos)),
            Instant.parse("2026-08-12T12:00:00Z"),
        )
    }

    private fun progress(videoId: String, episode: Int, watched: Boolean) = ProgressSummary(
        videoId = videoId, mediaType = "series", mediaId = "show", name = "Show", season = 1, episode = episode,
        positionMs = if (watched) 1_440_000 else 600_000, durationMs = 1_440_000, watched = watched, updatedAt = "2026-08-10T12:00:00Z",
    )
}
