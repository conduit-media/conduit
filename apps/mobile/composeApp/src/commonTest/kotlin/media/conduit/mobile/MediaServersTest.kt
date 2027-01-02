package media.conduit.mobile

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import media.conduit.mobile.account.ConduitApi
import media.conduit.mobile.account.InstalledAddonSummary
import media.conduit.mobile.account.MediaServer
import media.conduit.mobile.account.PlexAddress
import media.conduit.mobile.account.PlexUser
import media.conduit.mobile.account.PlexUsers
import media.conduit.mobile.account.ServerRequestException
import media.conduit.mobile.account.StreamItem
import media.conduit.mobile.account.SubtitleItem
import media.conduit.mobile.account.sourceSubtitles

class MediaServersTest {
    private val seen = mutableListOf<String>()

    private fun api(answer: String, status: HttpStatusCode = HttpStatusCode.OK) = ConduitApi(
        HttpClient(MockEngine { request ->
            seen += "${request.method.value} ${request.url.encodedPath} ${request.body.toByteArray().decodeToString()}"
            respond(answer, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } },
    )

    @Test
    fun connectsAndChangesServers() = runTest {
        val api = api("""{"servers":[{"id":"s1","kind":"jellyfin","name":"Den","accountName":"sam","listedFirst":false,"syncProgress":true,"lastSyncedAt":null,"lastError":null}]}""")
        val server = api.connectMediaServer("http://conduit", "token", "p1", "jellyfin", "den:8096", "sam", "pw").single()
        assertEquals("Jellyfin · Den", server.label)
        assertTrue(server.isFirstSync)
        api.configureMediaServer("http://conduit", "token", "p1", "s1", listedFirst = true)
        api.disconnectMediaServer("http://conduit", "token", "p1", "s1")
        assertEquals(
            listOf(
                """POST /v1/profiles/p1/media-servers {"kind":"jellyfin","address":"den:8096","username":"sam","password":"pw"}""",
                """PATCH /v1/profiles/p1/media-servers/s1 {"listedFirst":true}""",
                "DELETE /v1/profiles/p1/media-servers/s1 ",
            ),
            seen,
        )
    }

    @Test
    fun showsWhatTheServerSaysWentWrong() = runTest {
        val api = api("""{"message":"Jellyfin rejected that user name or password"}""", HttpStatusCode.BadRequest)
        val error = assertFailsWith<ServerRequestException> { api.mediaServers("http://conduit", "token", "p1") }
        assertEquals("Jellyfin rejected that user name or password", error.message)
    }

    @Test
    fun oneSlowAddOnDoesNotCostTheOthersTheirSubtitles() = runTest {
        val api = ConduitApi(HttpClient(MockEngine { request ->
            if (request.url.host == "slow") delay(60_000)
            val body = """{"subtitles":[{"id":"2","url":"http://den/2.srt","lang":"eng","label":"SDH"}]}"""
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } })
        val addons = listOf("slow", "jellyfin").map(::subtitleAddon)
        // In real time, because the test clock would not wait for the answer.
        val found = withContext(Dispatchers.Default) { api.loadSubtitles(addons, "movie", "tt1", timeoutMs = 2_000) }
        assertEquals(listOf("SDH · jellyfin"), found.map { it.addonName })
    }

    @Test
    fun subtitlesShowAsEachAddOnAnswersInTheOrderOfTheAddOns() = runTest {
        val api = ConduitApi(HttpClient(MockEngine { request ->
            val name = request.url.host
            delay(when (name) { "first" -> 600; "second" -> 300; else -> 0 })
            val body = if (name == "none") """{"subtitles":[]}""" else """{"subtitles":[{"id":"1","url":"http://$name/1.srt","lang":"eng"}]}"""
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } })
        val seen = mutableListOf<List<String?>>()
        val found = withContext(Dispatchers.Default.limitedParallelism(1)) {
            api.loadSubtitles(listOf("first", "second", "third", "none").map(::subtitleAddon), "movie", "tt1") { seen.add(it.map(SubtitleItem::addonName)) }
        }
        assertEquals(listOf<List<String?>>(listOf("third"), listOf("second", "third"), listOf("first", "second", "third")), seen.toList())
        assertEquals(seen.last(), found.map { it.addonName })
    }

    private fun subtitleAddon(name: String): InstalledAddonSummary {
        val manifest = """{"id":"$name","name":"$name","version":"1.0.0","resources":["subtitles"],"types":["movie"],"catalogs":[]}"""
        return InstalledAddonSummary(name, name, "http://$name/manifest.json", Json.parseToJsonElement(manifest).jsonObject, 0, true)
    }

    @Test
    fun aSourceNamesItsOwnSubtitles() {
        val subtitles = """[{"id":"2","url":"http://den/2.srt","lang":"eng","label":"Forced"},{"id":"3"},{"id":"4","url":"http://den/4.srt"}]"""
        val found = StreamItem(subtitles = Json.parseToJsonElement(subtitles)).sourceSubtitles("Jellyfin")
        assertEquals(listOf("Forced · Jellyfin", "Jellyfin"), found.map { it.addonName })
    }

    @Test
    fun saysWhenItLastSynced() {
        val now = Instant.parse("2026-05-02T12:00:00Z")
        val server = MediaServer("s1", "emby", "Emby", "sam")
        assertEquals("Emby", server.label)
        assertEquals("sam · syncing", server.status(now))
        assertEquals("sam", server.copy(syncProgress = false).status(now))
        assertFalse(server.copy(lastError = "Offline").isFirstSync)
        fun status(at: String) = server.copy(lastSyncedAt = at).status(now)
        assertEquals("sam · synced just now", status("2026-05-02T12:00:03.123Z"))
        assertEquals("sam · synced 5 min ago", status("2026-05-02T11:54:30.000Z"))
        assertEquals("sam · synced 3 h ago", status("2026-05-02T08:30:00.000Z"))
        assertEquals("sam · synced yesterday", status("2026-05-01T08:30:00.000Z"))
    }

    @Test
    fun waitsForThePlexCodeThroughLostConnections() = runTest {
        val users = listOf(PlexUser("1", "Sam"))
        var asked = 0
        val answer = awaitPlexUsers {
            when (++asked) {
                1 -> PlexUsers()
                2 -> error("Connection lost")
                else -> PlexUsers("next", users)
            }
        }
        assertEquals("next" to users, answer)
        assertFailsWith<ServerRequestException> { awaitPlexUsers { throw ServerRequestException("Refused", 400) } }
        val expired = assertFailsWith<IllegalStateException> { awaitPlexUsers { PlexUsers() } }
        assertEquals("The code expired. Connect again to get a new one.", expired.message)
    }

    @Test
    fun tellsPlexAddressesApart() {
        assertEquals("Anywhere", PlexAddress("https://a", "remote", true).label)
        assertEquals("Home network", PlexAddress("https://a", "local", true).label)
        assertEquals("Home network, without HTTPS", PlexAddress("http://a", "local", true).label)
    }
}
