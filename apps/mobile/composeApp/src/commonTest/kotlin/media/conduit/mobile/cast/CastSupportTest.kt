package media.conduit.mobile.cast

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import media.conduit.mobile.PlaybackIdentity
import media.conduit.mobile.PlaybackRequest
import media.conduit.mobile.account.PlaybackSource

class CastSupportTest {
    private fun request(url: String, filename: String? = null) = PlaybackRequest(
        PlaybackIdentity("profile", "movie", "one", "one"),
        url,
        title = "One",
        mediaName = "One",
        source = PlaybackSource("addon", "key", "url", filename = filename),
    )

    private fun problem(url: String, kind: CastKind = CastKind.GoogleCast, filename: String? = null) = castProblem(request(url, filename), kind)

    private fun assertProblem(start: String, problem: String?) = assertTrue(assertNotNull(problem).startsWith(start), problem)

    @Test
    fun explainsSourcesThatNoReceiverCanOpen() {
        val direct = request("https://cdn.test/one.mp4")
        assertProblem("Downloads can't be cast", problem("file:///data/one.mp4"))
        assertProblem("Torrents can't be cast", castProblem(direct.copy(p2pRequestId = "torrent"), CastKind.GoogleCast))
        assertProblem("This source only works inside", castProblem(direct.copy(requestHeaders = mapOf("Referer" to "x")), CastKind.GoogleCast))
        listOf("http://localhost:8080/one.mp4", "http://127.0.0.1/one.mp4", "http://[::1]:80/one.mp4", "rtsp://cdn.test/one").forEach {
            assertProblem("Only this device can reach", problem(it))
        }
    }

    @Test
    fun allowsServersOnTheHomeNetwork() {
        assertNull(problem("http://192.168.1.20:8096/one.mp4"))
        assertNull(problem("https://cdn.test/one.mp4"))
    }

    @Test
    fun knowsWhichFormatsEachKindRefuses() {
        assertEquals("Google Cast can't play AVI video. Choose another source.", problem("https://cdn.test/one.avi"))
        assertNull(problem("https://cdn.test/one.mkv"))
        assertEquals("AirPlay can't play MKV video. Choose another source.", problem("https://cdn.test/play/1", CastKind.AirPlay, "One.2024.mkv"))
        assertNull(problem("http://192.168.1.20/one.mp4", CastKind.AirPlay))
        assertNull(problem("https://cdn.test/live.m3u8?token=a.mkv", CastKind.AirPlay))
    }

    @Test
    fun findsTheTypeByNameBeforeAskingTheServer() = runTest {
        suspend fun type(url: String, filename: String? = null, server: String? = null) = castContentType(request(url, filename)) { server }
        assertEquals("application/x-mpegURL", type("https://cdn.test/a.m3u8?x=1"))
        assertEquals("video/x-matroska", type("https://cdn.test/play/1", "One.mkv", server = "video/mp4"))
        assertEquals("video/webm", type("https://cdn.test/play/1", server = "video/webm; charset=utf-8"))
        assertEquals("application/vnd.apple.mpegurl", type("https://cdn.test/live", server = "application/vnd.apple.mpegurl"))
        assertEquals("video/mp4", type("https://cdn.test/play/1", server = "application/octet-stream"))
    }

    @Test
    fun leavesOutSpeakers() {
        assertTrue(castDeviceShowsVideo("4101"))
        assertTrue(castDeviceShowsVideo(null))
        assertFalse(castDeviceShowsVideo("2052"))
    }

    @Test
    fun formatsTimes() {
        assertEquals("1:05", formatCastTime(65_000))
        assertEquals("2:03:09", formatCastTime(7_389_000))
    }
}
