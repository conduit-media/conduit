package media.conduit.mobile

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.ConduitApi
import media.conduit.mobile.account.ServerRequestException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TitleRatingTest {
    private val rated = SavedRating(7.0, listOf("Trakt", "Simkl"))
    private val sent = mutableListOf<Int?>()

    private suspend fun TestScope.rating(saved: SavedRating = rated, save: suspend (Int?) -> SavedRating = { saved.copy(rating = it?.toDouble()) }) =
        TitleRating(this, expected = false, load = { saved }, save = { sent += it; save(it) })
            .also { it.refresh(); it.show() }

    @Test
    fun changesAndRemovesTheRating() = runTest {
        val rating = rating()
        assertEquals("7/10", rating.label)
        rating.choose(9)
        rating.save()
        // It waits for the answer, and a second press does nothing.
        rating.choose(3)
        rating.save()
        rating.dismiss()
        assertTrue(rating.open)
        assertEquals(listOf<Int?>(), sent)
        runCurrent()
        assertFalse(rating.open)
        assertEquals("Your rating: 9/10", rating.description)

        rating.show()
        rating.remove()
        runCurrent()
        assertFalse(rating.open)
        assertEquals(listOf(9, null), sent)
        assertEquals("Rate", rating.description)
    }

    @Test
    fun aFailedChangeKeepsThePreviousRating() = runTest {
        val rating = rating {
            when (sent.size) {
                1 -> error("Request timeout has expired [url=…]")
                2 -> throw ServerRequestException("No connected service can rate this title", 400)
                else -> rated.copy(error = "Trakt did not save the change. Try again.")
            }
        }
        rating.choose(2)
        for (error in listOf("The rating was not saved. Try again.", "No connected service can rate this title", "Trakt did not save the change. Try again.")) {
            rating.save()
            runCurrent()
            assertEquals(error, rating.error)
            assertTrue(rating.open)
            assertEquals(2.0, rating.score)
            assertEquals("7/10", rating.label)
        }
        rating.dismiss()
        rating.show()
        assertEquals(null, rating.error)
        assertEquals(7.0, rating.score)
    }

    @Test
    fun arrowKeysStayOnTheScale() = runTest {
        fun TitleRating.steps(up: Boolean, count: Int) = List(count) { step(up); score }
        assertEquals(listOf<Double?>(1.0, 2.0), rating(rated.copy(rating = null)).steps(up = true, 2))
        assertEquals(listOf<Double?>(10.0, 9.0), rating(rated.copy(rating = null)).steps(up = false, 2))
        assertEquals(listOf<Double?>(10.0, 10.0), rating(rated.copy(rating = 9.0)).steps(up = true, 2))
        // Trackers only take whole points.
        val half = rating(rated.copy(rating = 8.5))
        assertFalse(half.canSave)
        assertEquals(listOf<Double?>(8.0), half.steps(up = false, 1))
        assertTrue(half.canSave)
    }

    @Test
    fun isNotOfferedWithoutATrackerOrOnOlderServers() = runTest {
        val none = TitleRating(this, expected = true, load = { SavedRating() }, save = { rated })
        assertTrue(none.offered)
        none.refresh()
        assertFalse(none.offered)
        val older = TitleRating(this, expected = true, load = { throw ServerRequestException("Not Found", 404) }, save = { rated })
        older.refresh()
        assertFalse(older.offered)
        assertTrue(canRate(CatalogItem("tt0113277", "movie", "Heat")))
        assertFalse(canRate(CatalogItem("kitsu:1", "series", "Anime")))
        assertFalse(canRate(CatalogItem("tt0113277", "channel", "Heat")))
    }

    @Test
    fun theApiSendsWhatTheServerExpects() = runTest {
        val bodies = mutableListOf<String>()
        val api = ConduitApi(HttpClient(MockEngine { request ->
            if (request.method == HttpMethod.Get) {
                assertEquals("/v1/profiles/p/integrations/rating?mediaType=movie&mediaId=tt0113277", request.url.encodedPathAndQuery)
            } else {
                assertEquals("/v1/profiles/p/integrations/rating", request.url.encodedPathAndQuery)
                bodies += request.body.toByteArray().decodeToString()
            }
            respond(
                """{"rating":8.5,"services":["MDBList"],"error":null}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }) {
            install(ContentNegotiation) { json() }
            install(HttpTimeout)
        })
        val saved = SavedRating(8.5, listOf("MDBList"))
        assertEquals(saved, api.titleRating("https://server.example", "token", "p", "movie", "tt0113277"))
        assertEquals(saved, api.rateTitle("https://server.example", "token", "p", "movie", "tt0113277", 9))
        api.rateTitle("https://server.example", "token", "p", "movie", "tt0113277", null)
        assertEquals(
            listOf(
                """{"mediaType":"movie","mediaId":"tt0113277","rating":9}""",
                """{"mediaType":"movie","mediaId":"tt0113277","rating":null}""",
            ),
            bodies,
        )
    }
}
