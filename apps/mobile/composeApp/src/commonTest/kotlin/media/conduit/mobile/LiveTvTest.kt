package media.conduit.mobile

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import media.conduit.mobile.account.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveTvTest {
    @Test
    fun aMixedSourceKeepsTheOriginalTypeAndCatalogCapabilities() {
        val manifest = Json.parseToJsonElement("""{"catalogs":[{"type":"series","id":"shows"},
            {"type":"tv","id":"channels","extra":[{"name":"skip"},{"name":"search"}]}]}""").jsonObject
        val addon = InstalledAddonSummary("one", "provider", "https://example.test/manifest.json", manifest, 0, true)
        val catalogs = discoverCatalogs(listOf(addon))
        val live = catalogs.single { isLiveType(it.type) }
        assertTrue(live.supportsSearch && live.supportsSkip)
        assertEquals("channels", live.id)
        val channel = CatalogItem("one", "tv", "News", description = "News\n▶️ Now: Briefing\nNext: Weather", liveAddonId = addon.id)
        assertEquals("▶️ Now: Briefing\nNext: Weather", channel.liveInfo())
        assertEquals(listOf(addon), listOf(addon, addon.copy(id = "two")).forLiveSource(channel))
    }

    @Test
    fun aFiniteLiveWindowNeverCreatesAResumePointOrStartsTheQueue() = runTest {
        val request = PlaybackRequest(
            identity = PlaybackIdentity("profile", "tv", "station", "station"),
            url = "https://example.test/live.m3u8", title = "News", mediaName = "News",
        )
        var saves = 0
        val player = PlaybackSessionController(this)
        player.start(request, PlaybackSessionCallbacks(
            persist = { _, _ -> saves++ }, playNext = {}, openEpisodes = {}, minimized = {}, closed = {},
        ))
        player.updatePlayback(PlaybackState(loading = false, playing = true, positionMs = 55_000, durationMs = 60_000))
        player.flush()
        assertEquals(0, saves)
        assertNull(playbackUpNext(request, listOf(PlaybackQueueItem("movie", "film", "film", "Film"))))
    }

    @Test
    fun anM3uPlaylistIsDownloadedOnceAndAnswersLikeAnAddon() = runTest {
        val url = "https://playlist.example/mobile-test.m3u"
        var downloads = 0
        val api = ConduitApi(HttpClient(MockEngine { request ->
            assertEquals(url, request.url.toString())
            downloads++
            respond("#EXTM3U\n#EXTINF:-1 tvg-logo=\"https://img.example/1.png\" group-title=\"News\",One\nhttps://tv.example/1.m3u8\n")
        }))
        val addon = InstalledAddonSummary("list", "conduit.m3u.1", url, Json.parseToJsonElement(
            """{"name":"List","resources":["catalog","meta","stream"],"types":["tv"],"idPrefixes":["m3u:"]}""",
        ).jsonObject, 0, true)
        val channel = api.loadCatalog(url, "tv", "channels", "Channels", "News", 0).single()
        assertEquals("One" to channel.logo, channel.name to channel.poster)
        assertEquals("One", api.loadMeta(listOf(addon), "tv", channel.id).name)
        assertEquals("https://tv.example/1.m3u8", api.loadStreams(listOf(addon), "tv", channel.id).single().stream.url)
        assertEquals(1, downloads)
    }

    @Test
    fun aSearchCoversEveryLiveCatalogAndSurvivesABrokenOne() = runTest {
        val api = ConduitApi(HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val name = when {
                "broken" in path -> return@MockEngine respond("", HttpStatusCode.BadGateway)
                "search=news" in path -> "Evening report"
                else -> "World News"
            }
            respond("""{"metas":[{"id":"$name","type":"tv","name":"$name"},{"id":"film","type":"movie","name":"News"}]}""")
        }))
        fun catalog(id: String, search: Boolean) = DiscoverCatalog(id, "https://$id.example/manifest.json", id, "tv", id, id,
            supportsGenre = false, genres = emptyList(), genreRequired = false, supportsSearch = search)
        val catalogs = listOf(catalog("broken", true), catalog("one", true), catalog("two", false))
        assertEquals(listOf("one" to "Evening report", "two" to "World News"),
            api.searchLive(catalogs, "news").map { it.liveAddonId to it.name })
        assertTrue(runCatching { api.searchLive(catalogs.take(1), "news") }.isFailure)
    }
}
