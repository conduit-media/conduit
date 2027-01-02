package media.conduit.mobile

import media.conduit.mobile.foundation.AppDestination
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenMotionTest {
    private val home = AppScreen(AppDestination.Home)
    private val library = AppScreen(AppDestination.Library)
    private val calendar = AppScreen(AppDestination.Calendar)

    private fun title(id: String = "tt1", mode: MediaOpenMode = MediaOpenMode.Details) =
        MediaDetailsInstanceKey("series", id, null, mode)

    private fun assertMotion(expected: ScreenMotion, from: AppScreen, to: AppScreen) =
        assertEquals(expected, appScreenMotion(from, to))

    @Test
    fun tabsChangeAtOnce() {
        val tabs = AppDestination.entries.filter(AppDestination::showInNavigation).map { AppScreen(it) }
        for (from in tabs) for (to in tabs) assertMotion(ScreenMotion.None, from, to)
    }

    @Test
    fun aTitleSlidesOverItsPageAndBack() {
        for (page in listOf(home, library, calendar)) {
            assertMotion(ScreenMotion.Push, page, page.copy(title = title()))
            assertMotion(ScreenMotion.Pop, page.copy(title = title()), page)
        }
    }

    @Test
    fun aTitleThatStartsPlaybackFadesIn() {
        assertMotion(ScreenMotion.Fade, home, home.copy(title = title(mode = MediaOpenMode.AutoResume)))
        assertMotion(ScreenMotion.Fade, home, home.copy(title = title(mode = MediaOpenMode.Queue)))
    }

    @Test
    fun aTitleFadesToWhatIsNotBelowIt() {
        assertMotion(ScreenMotion.Fade, home.copy(title = title()), home.copy(title = title("tt2")))
        assertMotion(ScreenMotion.Fade, home.copy(title = title()), AppScreen(AppDestination.Search))
        assertMotion(ScreenMotion.Fade, AppScreen(AppDestination.Downloads), home.copy(title = title()))
    }

    @Test
    fun aPageWithBackSlidesAndItsOwnTabComesBack() {
        assertMotion(ScreenMotion.Push, library, calendar)
        assertMotion(ScreenMotion.Pop, calendar, library)
        assertMotion(ScreenMotion.Push, home, AppScreen(AppDestination.ContinueWatching))
        assertMotion(ScreenMotion.None, calendar, home)
    }

    @Test
    fun watchHistoryOpenedFromTheLibraryLeadsBackThere() {
        val history = AppScreen(AppDestination.Profile, parent = AppDestination.Library)
        assertMotion(ScreenMotion.Push, library, history)
        assertMotion(ScreenMotion.Pop, history, library)
        assertMotion(ScreenMotion.None, history, home)
    }
}
