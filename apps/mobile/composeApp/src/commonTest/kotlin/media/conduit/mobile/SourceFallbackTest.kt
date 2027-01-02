package media.conduit.mobile

import kotlinx.coroutines.test.TestScope
import media.conduit.mobile.account.PlaybackSource
import media.conduit.mobile.account.StreamItem
import media.conduit.mobile.account.StreamSource
import media.conduit.mobile.account.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceFallbackTest {
    private val movie = PlaybackIdentity("profile", "movie", "movie", "movie")
    private val playing = PlaybackState(
        loading = false, playing = true, positionMs = 600_000, durationMs = 1_200_000, videoWidth = 1920, videoHeight = 1080,
    )

    private fun stream(name: String) = StreamSource("addon", "Add-on", StreamItem(url = "https://example.test/$name.mp4", name = name))
    private fun source(name: String) = PlaybackSource("addon", sourceKey = name, kind = "url")
    private fun fallback(limit: Int) = SourceFallback({ source(it.stream.name!!) }, { streams, _ -> streams }).apply { this.limit = limit }

    private fun session(automatic: Boolean, failures: MutableList<String>) = PlaybackSessionController(TestScope()).apply {
        val callbacks = PlaybackSessionCallbacks(
            persist = { _, _ -> }, playNext = {}, openEpisodes = {}, minimized = {}, closed = {},
            autoRecoveryFailed = { failures += it },
        )
        start(
            PlaybackRequest(movie, "https://example.test/a.mp4", title = "Movie", mediaName = "Movie", source = source("a"), autoRecoveryAttempt = automatic),
            callbacks,
        )
        attach(movie, callbacks, owner = this@SourceFallbackTest)
        updatePlayback(playing)
    }

    @Test
    fun everySourceIsTriedOnceUntilTheLimit() {
        val streams = listOf("a", "b", "c", "d").map(::stream)
        val fallback = fallback(limit = 2)
        fallback.markFailed(movie, source("a"))
        assertEquals("b", fallback.next(streams, source("a"))?.stream?.name)
        fallback.markFailed(movie, source("b"))
        assertEquals("c", fallback.next(streams, source("b"))?.stream?.name)
        fallback.markFailed(movie, source("c"))
        assertFalse(fallback.canTry)
        assertEquals("Stopped after trying 2 other sources.", fallback.exhaustedMessage("Error"))

        // The viewer asks for more: the count starts over, but failed sources stay out.
        assertTrue(fallback.offered)
        fallback.restart()
        assertEquals("d", fallback.next(streams, source("c"))?.stream?.name)
        fallback.markFailed(movie, source("d"))
        assertNull(fallback.next(streams, source("d")))
        assertFalse(fallback.offered)
        assertEquals("Tried 1 other source. There are no more to try.", fallback.exhaustedMessage("Error"))
    }

    @Test
    fun theCoverShowsEachTryOfThisVideo() {
        val streams = listOf("a", "b", "c", "d", "e").map(::stream)
        val fallback = fallback(limit = 3)
        fallback.markFailed(movie, source("a"))
        assertNull(fallback.tryFor(movie), "nothing else was tried yet")

        fallback.next(streams, source("a"))
        assertEquals(SourceTry(1, 3, "b"), fallback.tryFor(movie))
        fallback.markFailed(movie, source("b"))
        assertEquals(SourceTry(1, 3, "b"), fallback.tryFor(movie), "it stays until the next one is found")
        fallback.next(streams, source("b"))
        fallback.markFailed(movie, source("c"))
        fallback.next(streams, source("c"))
        assertEquals(SourceTry(3, 3, "d"), fallback.tryFor(movie))

        assertNull(fallback.tryFor(movie.copy(videoId = "other")))
        assertNull(fallback.tryFor(null))
        fallback.restart()
        assertNull(fallback.tryFor(movie), "the viewer chose what happens next")
    }

    @Test
    fun aHighLimitCountsOnlyTheSourcesThereAre() {
        // Two add-ons offer b, which counts once.
        val streams = listOf("a", "b", "b", "c").map(::stream)
        val fallback = fallback(limit = 10)
        fallback.markFailed(movie, source("a"))
        fallback.next(streams, source("a"))
        assertEquals(SourceTry(1, 2, "b"), fallback.tryFor(movie))
        fallback.markFailed(movie, source("b"))
        fallback.next(streams, source("b"))
        assertEquals(SourceTry(2, 2, "c"), fallback.tryFor(movie))
        assertEquals(SourceTry(1, 10, "1"), fallback(limit = 10).run {
            markFailed(movie, source("0"))
            next((0..20).map { stream("$it") }, source("0"))
            tryFor(movie)
        })
    }

    @Test
    fun aMediaServerThatFailedComesLast() {
        fun onServer(name: String) = stream(name).copy(addonId = "jellyfin", mediaServer = true)
        val streams = listOf(onServer("1080p"), onServer("720p"), stream("a"))
        val fallback = fallback(limit = 5)
        fallback.markFailed(movie, source("1080p"))
        assertEquals("a", fallback.next(streams, source("1080p"))?.stream?.name)
        fallback.markFailed(movie, source("a"))
        assertEquals("720p", fallback.next(streams, source("a"))?.stream?.name)
    }

    @Test
    fun anotherVideoForgetsTheFailedSources() {
        val fallback = fallback(limit = 1)
        fallback.markFailed(movie, source("a"))
        assertTrue(fallback.hasFailed(stream("a")))
        fallback.follow(movie)
        assertTrue(fallback.hasFailed(stream("a")))
        fallback.follow(movie.copy(videoId = "other"))
        assertFalse(fallback.hasFailed(stream("a")))
    }

    @Test
    fun anAutomaticSourceThatStopsIsReplacedFromWhereItStopped() {
        val failures = mutableListOf<String>()
        val controller = session(automatic = true, failures)
        repeat(3) { controller.updatePlayback(PlaybackState(error = "Source failed")) }
        assertEquals(listOf("Source failed"), failures, "the same error is reported on every update")
        assertEquals(600_000, sourceSwitchStartPosition(controller.state, movie, savedPositionMs = 0))
    }

    @Test
    fun aStalledSourceIsReplacedOrOffersTheNextOne() {
        val failures = mutableListOf<String>()
        session(automatic = true, failures).run { sourceFailed(state.sessionId, "Stalled") }
        assertEquals(listOf("Stalled"), failures)

        failures.clear()
        val picked = session(automatic = false, failures)
        picked.sourceFailed(picked.state.sessionId, "Stalled")
        assertEquals(emptyList(), failures, "a source picked by hand is not replaced without asking")
        assertEquals("Stalled", picked.state.presentedError)
        assertTrue(picked.nextSourceOffered)
        picked.updatePlayback(playing.copy(positionMs = 601_000))
        assertNull(picked.state.presentedError, "it went on by itself")

        picked.sourceFailed(picked.state.sessionId, "Stalled")
        picked.tryNextSource()
        assertEquals(listOf("Stalled"), failures)
    }

    @Test
    fun nothingIsReplacedWhenTurnedOffClosedOrWhileChoosing() {
        val failures = mutableListOf<String>()
        val off = session(automatic = true, failures)
        off.sourceFallback.limit = 0
        off.updatePlayback(playing.copy(error = "Source failed"))
        assertEquals("Source failed", off.state.presentedError)
        assertFalse(off.nextSourceOffered)

        val closed = session(automatic = true, failures)
        val sessionId = closed.state.sessionId
        closed.close()
        closed.sourceFailed(sessionId, "Source failed")

        val choosing = session(automatic = true, failures)
        choosing.showStreamPicker(PlaybackStreamPickerState(episode = VideoItem("movie")))
        choosing.updatePlayback(playing.copy(error = "Source failed"))
        assertNotNull(choosing.state.streamPicker)
        assertEquals(emptyList(), failures)
    }
}
