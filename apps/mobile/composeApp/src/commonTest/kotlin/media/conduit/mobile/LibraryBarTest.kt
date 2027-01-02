package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryBarTest {
    // The filter button and "Last watched" at the default text size, in dp.
    private fun bar(width: Int, sort: Int = 127) =
        libraryBarSlots(width, filters = 40, sort, tools = 128, gap = 10, toolsGap = 6)

    @Test
    fun sharesOneLineOnPhones() {
        for (width in listOf(328, 361, 379)) {
            val bar = bar(width)
            assertEquals(LibraryBarSlot(0, 40, 0), bar.filters)
            assertEquals(LibraryBarSlot(50, 127, 0), bar.sort)
            assertEquals(LibraryBarSlot(width - 128, 128, 0), bar.tools)
        }
    }

    @Test
    fun movesTheToolsDownWhenTheyDoNotFit() {
        val bar = bar(width = 288)
        assertEquals(0, bar.sort.line)
        assertEquals(LibraryBarSlot(160, 128, 1), bar.tools)
    }

    @Test
    fun neverOverlapsOrShrinksAControlBelowWhatItNeeds() {
        for (width in 288..1000) for (scale in 10..20) {
            for (sort in listOf(107, 132).map { it * scale / 10 + 46 }) {
                val bar = bar(width, sort)
                val slots = listOf(bar.filters, bar.sort, bar.tools)
                val case = "width $width, scale $scale, sort $sort: $bar"
                assertTrue(bar.filters.width == 40 && bar.sort.width >= minOf(sort, width) && bar.tools.width == 128, case)
                assertTrue(slots.all { it.x >= 0 && it.x + it.width <= width }, case)
                slots.zipWithNext { a, b -> assertTrue(b.line > a.line || b.x >= a.x + a.width + 6, case) }
            }
        }
    }
}
