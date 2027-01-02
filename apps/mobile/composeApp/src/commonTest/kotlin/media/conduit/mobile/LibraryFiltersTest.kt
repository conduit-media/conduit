package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.titleKey

class LibraryFiltersTest {
    private fun saved(id: String, type: String, releaseInfo: String?) =
        LibraryItemSummary(id, type, id, releaseInfo = releaseInfo, updatedAt = "2026-01-01")

    private val items = listOf(saved("a", "movie", "1994"), saved("b", "movie", null), saved("c", "series", "2019-2023"))
    private val metadata = mapOf(
        titleKey("movie", "a") to MetaItem(id = "a", type = "movie", name = "a", genres = listOf("Drama", "Crime")),
        titleKey("movie", "b") to MetaItem(id = "b", type = "movie", name = "b", releaseInfo = "1999", genres = listOf("Sci-Fi")),
    )

    @Test
    fun combinesFiltersAndOffersWhatIsLeft() {
        assertEquals(listOf(0, 1, 2), filterLibrary(items, metadata, LibraryFilter()).matches)
        assertEquals(
            FilteredLibrary(listOf(0, 1), listOf("movie", "series"), listOf("Crime", "Drama", "Sci-Fi"), listOf(1990), listOf(1999, 1994)),
            filterLibrary(items, metadata, LibraryFilter(type = "movie", decade = 1990)),
        )
        assertEquals(listOf(0), filterLibrary(items, metadata, LibraryFilter(genre = "Drama")).matches)
    }

    @Test
    fun namesTheFiltersThatAreOn() {
        assertEquals(emptyList(), LibraryFilter().labels)
        assertEquals(listOf("Series", "Drama", "1990s"), LibraryFilter("series", "Drama", 1990).labels)
        assertEquals(listOf("1994"), LibraryFilter(decade = 1990, year = 1994).labels)
    }
}
