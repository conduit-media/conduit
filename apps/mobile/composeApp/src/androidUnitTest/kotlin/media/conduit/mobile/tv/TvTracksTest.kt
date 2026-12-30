package media.conduit.mobile.tv

import media.conduit.mobile.PlayerTrack
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class TvTracksTest {
    @Test
    fun numbersOnlyTheNamesThatRepeat() {
        val tracks = listOf("OpenSubtitles", "Embedded", "OpenSubtitles").mapIndexed { index, name ->
            PlayerTrack("$index", "en", "English", name, selected = index == 2, onSelect = {})
        }

        val numbered = numberRepeatedNames(tracks)

        assertEquals(listOf("OpenSubtitles  ·  1", "Embedded", "OpenSubtitles  ·  2"), numbered.map(PlayerTrack::name))
        assertEquals(listOf("0", "1", "2"), numbered.map(PlayerTrack::key))
        assertEquals(listOf(false, false, true), numbered.map(PlayerTrack::selected))
    }

    @Test
    fun namesCalendarDaysAroundToday() {
        val today = LocalDate.of(2026, 12, 23)

        assertEquals("Yesterday", calendarDayLabel(today.minusDays(1), today))
        assertEquals("Today", calendarDayLabel(today, today))
        assertEquals("Tomorrow", calendarDayLabel(today.plusDays(1), today))
        assertEquals("Friday, January 1, 2027", calendarDayLabel(LocalDate.of(2027, 1, 1), today))
    }
}
