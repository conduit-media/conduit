package media.conduit.mobile.cast

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.serialization.json.jsonObject
import media.conduit.mobile.PlaybackCommand
import media.conduit.mobile.PlaybackIdentity
import media.conduit.mobile.PlaybackRequest
import media.conduit.mobile.PlaybackSessionCallbacks
import media.conduit.mobile.PlaybackSessionController
import media.conduit.mobile.PlaybackState

@OptIn(ExperimentalCoroutinesApi::class)
class CastControllerTest {
    private val saved = mutableListOf<Long>()
    private val callbacks = PlaybackSessionCallbacks(
        persist = { _, playback -> saved += playback.positionMs },
        playNext = {},
        openEpisodes = {},
        minimized = {},
        closed = {},
    )

    private fun request(url: String = "https://cdn.test/one.mp4", video: String = "one", type: String = "movie", startMs: Long = 0) =
        PlaybackRequest(PlaybackIdentity("profile", type, video, video), url, title = video, mediaName = video, startPositionMs = startMs)

    private inner class Setup(val test: TestScope, val receiver: FakeReceiver, first: PlaybackRequest) {
        val session = PlaybackSessionController(test.backgroundScope)
        val cast = CastController(session, test.backgroundScope) { null }
        val lastCommand get() = session.state.command?.command
        val loadedMedia get() = receiver.last("LOAD").getValue("media").jsonObject

        init {
            session.start(first, callbacks)
            playHere(90_000)
        }

        fun playHere(positionMs: Long, durationMs: Long = 600_000) = session.updatePlayback(
            PlaybackState(loading = false, playing = true, positionMs = positionMs, durationMs = durationMs, videoWidth = 1920, videoHeight = 1080),
        )

        fun connect() {
            cast.connect(CastDevice("tv", "Living Room TV", CastKind.GoogleCast)) { scope ->
                GoogleCastPlayer("Living Room TV", scope, test.testTimeSource) { receiver.open() }
            }
            test.runCurrent()
        }

        fun next(request: PlaybackRequest) {
            session.beginTransition(request.title, request.mediaName, null, identity = request.identity)
            session.start(request, callbacks)
            cast.sessionChanged()
        }

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }
    }

    private fun playing(
        first: PlaybackRequest = request(),
        receiver: FakeReceiver = FakeReceiver(),
        test: suspend Setup.() -> Unit,
    ) = runTest { Setup(this, receiver, first).test() }

    @Test
    fun handsOverAtTheCurrentPositionAndFollowsTheReceiver() = playing {
        connect()
        assertTrue(cast.casting)
        assertEquals(PlaybackCommand.Pause, lastCommand)
        assertEquals("90.0", receiver.last("LOAD").string("currentTime"))
        assertEquals("true", receiver.last("LOAD").string("autoplay"))
        assertEquals("video/mp4", loadedMedia.string("contentType"))

        // The receiver only reported the start, so the position is counted on from there.
        pass(3_000)
        assertEquals(93_000, session.state.playback.positionMs)
        assertEquals(600_000, session.state.playback.durationMs)
        assertTrue(session.state.playback.playing)
        session.persist()
        pass(0)
        assertEquals(93_000, saved.last())
    }

    @Test
    fun controlsReachTheReceiver() = playing {
        connect()
        session.send(PlaybackCommand.SeekTo(300_000))
        cast.command(assertNotNull(session.state.command))
        pass(0)
        assertEquals("300.0", receiver.last("SEEK").string("currentTime"))
        cast.pause()
        pass(1_000)
        assertContains(receiver.types, "PAUSE")
        assertFalse(session.state.playback.playing)
        assertEquals(300_000, session.state.playback.positionMs)
    }

    @Test
    fun commandsFromBeforeCastingAreNotRepeated() = playing {
        session.send(PlaybackCommand.SeekTo(10_000))
        connect()
        cast.command(assertNotNull(session.state.command))
        pass(0)
        assertFalse("SEEK" in receiver.types || "PAUSE" in receiver.types)
    }

    @Test
    fun disconnectingContinuesHereFromTheReceiversPosition() = playing {
        connect()
        val before = session.state.sessionId
        receiver.positionSeconds = 120.0
        receiver.push("PLAYING")
        pass(2_000)
        cast.disconnect()
        pass(0)
        assertFalse(cast.casting)
        assertNull(cast.device)
        assertEquals(122_000, session.state.request?.startPositionMs)
        assertEquals(PlaybackCommand.Play, lastCommand)
        assertNotEquals(before, session.state.sessionId, "the local player has to load again")
        assertNull(receiver.app)
    }

    @Test
    fun disconnectingAPausedVideoLeavesItPaused() = playing {
        connect()
        cast.pause()
        pass(500)
        cast.disconnect()
        assertEquals(PlaybackCommand.Pause, lastCommand)
    }

    @Test
    fun aLiveStreamJoinsAtTheLiveEdgeBothWays() = playing(request("https://cdn.test/news.m3u8", type = "tv")) {
        playHere(45_000, durationMs = 120_000)
        connect()
        assertEquals("LIVE", loadedMedia.string("streamType"))
        assertNull(receiver.last("LOAD")["currentTime"])
        pass(5_000)
        assertEquals(0, session.state.playback.durationMs)
        cast.seekBy(-10_000)
        pass(0)
        assertFalse("SEEK" in receiver.types)
        cast.disconnect()
        assertEquals(0, session.state.request?.startPositionMs)
    }

    @Test
    fun aStreamWithoutAnEndIsLiveWhateverItsType() = playing(request("https://cdn.test/stream")) {
        playHere(45_000, durationMs = 0)
        connect()
        assertEquals("LIVE", loadedMedia.string("streamType"))
    }

    @Test
    fun aSourceTheReceiverRefusesKeepsPlayingHere() = playing(receiver = FakeReceiver(refuses = setOf("https://cdn.test/one.mp4"))) {
        val before = session.state.sessionId
        connect()
        assertFalse(cast.casting)
        assertEquals("Living Room TV can't play this source. Choose another source to cast.", cast.problem)
        assertEquals(PlaybackCommand.Play, lastCommand)
        assertEquals(before, session.state.sessionId, "the local player must not load again")
        assertNull(receiver.app)
    }

    @Test
    fun anUnreachableReceiverNeverInterruptsPlayback() = playing {
        receiver.reachable = false
        connect()
        assertEquals("Couldn't connect to Living Room TV. Check that it is on and on the same Wi-Fi.", cast.problem)
        assertNull(session.state.command)
    }

    @Test
    fun theNextEpisodeLoadsOnTheReceiver() = playing {
        connect()
        next(request("https://cdn.test/two.mkv", "two", startMs = 20_000))
        assertTrue(session.state.playback.loading)
        pass(1_000)
        assertTrue(cast.casting)
        assertEquals("https://cdn.test/two.mkv", receiver.contentId)
        assertEquals("video/x-matroska", loadedMedia.string("contentType"))
        assertEquals(21_000, session.state.playback.positionMs)
        assertNull(session.state.transition)
        assertEquals(1, receiver.types.count { it == "LAUNCH" })
    }

    @Test
    fun anEpisodeThatCannotBeCastPlaysHereInstead() = playing {
        connect()
        next(request("http://127.0.0.1:9000/two.mp4", "two", startMs = 20_000))
        assertFalse(cast.casting)
        assertEquals(20_000, session.state.request?.startPositionMs)
        assertEquals(PlaybackCommand.Play, lastCommand)
        assertEquals("Only this device can reach this source. Choose another source to cast.", session.state.notice)
    }

    @Test
    fun anEpisodeTheReceiverRefusesPlaysHereFromItsStart() = playing(receiver = FakeReceiver(refuses = setOf("https://cdn.test/two.mp4"))) {
        connect()
        next(request("https://cdn.test/two.mp4", "two", startMs = 20_000))
        pass(0)
        assertFalse(cast.casting)
        assertEquals(20_000, session.state.request?.startPositionMs)
        assertEquals(PlaybackCommand.Play, lastCommand)
        // The cover stays up for the local load, and goes once it plays.
        assertNotNull(session.state.transition)
        assertFalse(session.state.resolvingReplacement)
        playHere(20_500)
        assertNull(session.state.transition)
    }

    @Test
    fun aLostConnectionIsPickedUpAgain() = playing {
        connect()
        pass(10_000)
        receiver.positionSeconds = 250.0
        receiver.drop()
        pass(1_000)
        assertTrue(cast.casting)
        assertTrue(session.state.playback.playing)
        assertEquals(251_000, session.state.playback.positionMs)
        assertEquals(1, receiver.types.count { it == "LAUNCH" })
    }

    @Test
    fun aReceiverThatStaysAwayIsGivenUpAndTheVideoWaitsHere() = playing {
        connect()
        receiver.reachable = false
        receiver.drop()
        pass(60_000)
        assertFalse(cast.casting)
        assertEquals(PlaybackCommand.Pause, lastCommand)
        assertEquals("Living Room TV disconnected", session.state.notice)
        assertTrue(assertNotNull(session.state.request).startPositionMs >= 90_000)
    }

    @Test
    fun stoppingOnTheTvHandsTheVideoBackPaused() = playing {
        connect()
        receiver.positionSeconds = 100.0
        receiver.push("PLAYING")
        pass(1_000)
        receiver.stopFromTv()
        pass(500)
        assertFalse(cast.casting)
        assertEquals(PlaybackCommand.Pause, lastCommand)
        assertEquals(101_000, session.state.request?.startPositionMs)
    }

    @Test
    fun finishingOnTheReceiverEndsTheSession() = playing {
        connect()
        receiver.positionSeconds = 0.0
        receiver.push("IDLE", "FINISHED")
        pass(500)
        assertTrue(cast.casting)
        assertTrue(session.state.playback.ended)
        assertEquals(600_000, session.state.playback.positionMs)
    }

    @Test
    fun closingThePlayerStopsTheReceiver() = playing {
        connect()
        cast.close()
        assertContains(receiver.types, "STOP")
        assertNull(receiver.app)
    }
}
