package media.conduit.mobile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import media.conduit.mobile.account.StreamItem
import media.conduit.mobile.account.SubtitleItem
import media.conduit.mobile.account.burnInSubtitles
import media.conduit.mobile.account.sourceSubtitles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BurnInTest {
    private val german = BurnInSubtitle("5", "https://conduit.test/v.m3u8?subtitle=5", "ger")
    private val text = PlayerTrack("2", "en", "English", "English", selected = true, onSelect = {})
    private val original = "https://conduit.test/v.m3u8"
    private val request = PlaybackRequest(
        identity = PlaybackIdentity("profile", "movie", "media", "video"), url = original,
        title = "Movie", mediaName = "Movie", burnInSubtitles = listOf(german),
    )
    private val playing = PlaybackState(
        loading = false, playing = true, positionMs = 90_000, durationMs = 600_000, videoWidth = 1920, videoHeight = 1080,
    )

    private fun TestScope.play() = PlaybackSessionController(this).apply {
        start(
            request,
            PlaybackSessionCallbacks(persist = { _, _ -> }, playNext = {}, openEpisodes = {}, minimized = {}, closed = {}),
        )
        updatePlayback(playing)
    }

    @Test
    fun imagesPlayAConvertedVersionFromTheSamePosition() = runTest {
        val controller = play()
        var shown = false
        controller.burnIn(german, listOf(text), onShown = { shown = true }) {}
        advanceUntilIdle()
        val request = controller.state.request!!
        assertEquals(german.burnIn, request.playbackUrl)
        assertEquals(original, request.url)
        assertEquals(90_000, request.startPositionMs)

        controller.updatePlayback(playing.copy(loading = true))
        assertFalse(shown, "before it shows")
        controller.updatePlayback(playing.copy(positionMs = 120_000))
        assertTrue(shown)
        controller.stopBurnIn(text)
        val back = controller.state.request!!
        assertEquals(original, back.playbackUrl)
        assertEquals(120_000, back.startPositionMs)
        assertEquals("2", back.burnIn?.picked?.key)
    }

    @Test
    fun aRefusalChangesNothingButSaysWhy() = runTest {
        val controller = play()
        val before = controller.state.request
        var shown = false
        controller.burnIn(german, emptyList(), onShown = { shown = true }) { error("Not allowed") }
        advanceUntilIdle()
        assertEquals(before, controller.state.request)
        assertEquals("Not allowed", controller.state.notice)
        assertEquals(false, shown)
    }

    @Test
    fun anotherPickWhileTheServerAnswersWins() = runTest {
        val controller = play()
        val answer = CompletableDeferred<Unit>()
        controller.burnIn(german, emptyList()) { answer.await() }
        testScheduler.runCurrent()
        controller.cancelBurnIn()
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals(original, controller.state.request?.playbackUrl)
    }

    @Test
    fun aVersionThatFailsGoesBackToTheOneBefore() = runTest {
        val controller = play()
        var shown = false
        controller.updatePlayback(playing.copy(audioTrack = 1))
        controller.burnIn(german, listOf(text), onShown = { shown = true }) {}
        advanceUntilIdle()
        controller.updatePlayback(playing.copy(loading = true, error = "Source failed"))
        assertFalse(shown)
        assertEquals(1, controller.state.request?.burnIn?.audio)
        assertEquals(original, controller.state.request?.playbackUrl)
        assertEquals(BurnInFailed, controller.state.notice)
        assertEquals(text, controller.state.request?.burnIn?.picked)
        assertNull(controller.state.playback.error)
    }

    @Test
    fun aVersionThatFailsGoesBackToNoSubtitles() = runTest {
        val controller = play()
        controller.burnIn(german, listOf(text.copy(selected = false))) {}
        advanceUntilIdle()
        // By now its language is saved, which must not choose others.
        controller.updatePlayback(playing)
        assertEquals(false, controller.state.request?.burnIn?.backToNone)
        controller.updatePlayback(playing.copy(error = "Source failed"))
        assertEquals(true, controller.state.request?.burnIn?.backToNone)
    }

    @Test
    fun anAudioPickSurvivesLoadingTheTracksAgain() {
        val scores = mapOf("film" to 1_240, "commentary" to 700)
        assertEquals("film", audioToPlay(scores, selected = "commentary", wanted = null, kept = null))
        assertEquals("film", audioToPlay(scores, selected = null, wanted = null, kept = "not playable"))
        assertEquals("commentary", audioToPlay(scores, selected = "film", wanted = null, kept = "commentary"))
        // Attaching separate subtitles first reports no tracks at all.
        val wanted = audioToPlay(emptyMap(), selected = null, wanted = "commentary", kept = "film")
        assertEquals("commentary", audioToPlay(scores, selected = "film", wanted = wanted, kept = "film"))
    }

    @Test
    fun theSameTracksComeBackOnce() = runTest {
        val controller = play()
        fun menu() = BurnInMenu(controller.state.request!!, { _, _ -> }, {})
        controller.updatePlayback(playing.copy(audioTrack = 1))
        controller.burnIn(german, listOf(text)) {}
        advanceUntilIdle()
        assertEquals("${german.burnIn}&audio=1", controller.state.request?.playbackUrl)
        // That version has only one audio track, so another one in the picture still goes by the first.
        controller.updatePlayback(playing)
        controller.burnIn(german.copy(id = "6"), listOf(text)) {}
        advanceUntilIdle()
        assertEquals("${german.burnIn}&audio=1", controller.state.request?.playbackUrl)
        assertNull(menu().audio, "the player must not look for it here")

        controller.updatePlayback(playing)
        controller.stopBurnIn(text)
        assertEquals(1, menu().audio)
        assertEquals(text, menu().picked)
        // What is picked after that must not be replaced when the video loads again.
        controller.updatePlayback(playing.copy(audioTrack = 1))
        assertNull(controller.state.request?.burnIn)
        assertEquals(original, controller.state.request?.playbackUrl)
    }

    @Test
    fun aPausedVideoStaysPausedAtItsSpeed() = runTest {
        val controller = play()
        controller.burnIn(german, emptyList()) {}
        advanceUntilIdle()
        assertNull(controller.state.command)
        controller.updatePlayback(playing.copy(playing = false, rate = 1.5))
        controller.stopBurnIn(null)
        assertEquals(PlaybackCommand.PartyState(null, 1.5f, false), controller.state.command?.command)
    }

    @Test
    fun theMenuStaysThatOfTheVersionBefore() {
        var stopped: PlayerTrack? = null
        fun menu(request: PlaybackRequest) = BurnInMenu(request, { _, _ -> }, { stopped = it })
        assertEquals(listOf(true, false), menu(request).tracks(listOf(text)).map { it.selected })
        val burned = menu(request.copy(burnIn = BurnIn(german, listOf(text)))).tracks(emptyList())
        assertEquals(listOf("2" to false, "burn-in:5" to true), burned.map { it.key to it.selected })
        burned.first().onSelect()
        assertEquals("2", stopped?.key)
        // An add-on that answers later is listed as well.
        val file = SubtitleItem(id = "1", url = "https://a.test/1.srt", lang = "ger", addonName = "A")
        val later = menu(request.copy(burnIn = BurnIn(german, listOf(text)), subtitles = listOf(file))).tracks(emptyList())
        assertEquals(listOf("2", file.url, "burn-in:5"), later.map { it.key })
        assertEquals(listOf(file.url, "burn-in:5"), subtitleLanguages(later, "de").first().second.map { it.key })
    }

    @Test
    fun imagesAreReadApartFromFiles() {
        val list = """[{"id":"5","burnIn":"https://a.test/5","lang":"ger"},{"id":"1","url":"https://a.test/1.srt","lang":"eng"}]"""
        val stream = StreamItem(subtitles = Json.parseToJsonElement(list))
        assertEquals(listOf("5"), stream.burnInSubtitles("Emby").map { it.id })
        assertEquals(listOf("1"), stream.sourceSubtitles("Emby").map { it.id })
    }
}
