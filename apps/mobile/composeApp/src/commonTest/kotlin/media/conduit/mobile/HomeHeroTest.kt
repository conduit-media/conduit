package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.HomeCatalog

class HomeHeroTest {
    private fun row(key: String, vararg items: CatalogItem) = HomeCatalog(key, key, items.toList(), "addon", "movie", key)
    private fun title(id: String, background: String? = "https://img.example/$id.jpg") = CatalogItem(id, "movie", id, background = background)

    private fun List<CatalogItem>.ids() = joinToString("") { it.id }

    @Test
    fun theFirstRowWithPicturesIsShownAndAnotherTitleComesFirstEachDay() {
        val rows = listOf(row("plain", title("x", background = null)), row("first", title("a"), title("b"), title("c")), row("second", title("d")))
        assertEquals("abc", heroTitles(rows, day = 9).ids())
        assertEquals("bca", heroTitles(rows, day = 10).ids())
        assertEquals(emptyList(), heroTitles(rows.take(1), day = 9))
        val long = row("long", *Array(12) { title(('a' + it).toString()) })
        assertEquals("abcdefghij", heroTitles(listOf(long), day = 10).ids())
    }

    @Test
    fun titlesOnScreenKeepTheirPlacesAndLaterOnesJoinAtTheEnd() {
        val rows = listOf(row("new", title("z")), row("first", title("c"), title("a").copy(name = "A"), title("b")))
        val shown = heroTitles(rows, current = listOf(title("a"), title("gone")), day = 1)
        assertEquals(listOf("a", "gone", "c", "b"), shown.map { it.id })
        assertEquals("A", shown.first().name)
    }

    @Test
    fun ratingsArriveAsTextNumbersOrNothing() {
        val json = Json { ignoreUnknownKeys = true }
        fun rating(value: String) =
            ratingLabel(json.decodeFromString<CatalogItem>("""{"id":"a","type":"movie","name":"A","imdbRating":$value}""").imdbRating)
        assertEquals("8.0", rating("\"8\""))
        assertEquals("7.3", rating("7.3"))
        listOf("\"N/A\"", "0", "\"\"", "null", "{}").forEach { assertNull(rating(it)) }
        assertNull(ratingLabel(null))
    }
}
