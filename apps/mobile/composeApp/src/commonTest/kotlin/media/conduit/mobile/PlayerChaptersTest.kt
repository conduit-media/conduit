package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerChaptersTest {
    @Test
    fun readsNamesAndStartsFromMpv() {
        val chapters = parseMpvChapters("""[{"title":"Intro","time":5.0},{"time":60.5},{"title":"(unnamed)","time":90}]""")
        assertEquals(
            listOf(PlayerChapter("Intro", 5_000), PlayerChapter("Chapter 2", 60_500), PlayerChapter("Chapter 3", 90_000)),
            chapters,
        )
    }

    @Test
    fun ordersChaptersByStart() {
        // Media3 lists the chapters of a Matroska file by their IDs.
        assertEquals(
            listOf(PlayerChapter("Intro", 0), PlayerChapter("Chapter 2", 5_000), PlayerChapter("End", 9_000)),
            playerChapters(listOf("End" to 9_000, null to 5_000, "Intro" to 0, "Intro" to 0)),
        )
    }

    @Test
    fun aPositionBelongsToTheChapterThatStartedLast() {
        val chapters = listOf(PlayerChapter("Intro", 5_000), PlayerChapter("Arrival", 60_500))
        assertEquals(-1, chapters.indexAt(2_000))
        assertEquals(0, chapters.indexAt(59_000))
        // A seek to a chapter can land just before it.
        assertEquals(1, chapters.indexAt(60_450))
        assertEquals(1, chapters.indexAt(500_000))
    }

    @Test
    fun filesWithoutUsefulChaptersHaveNone() {
        listOf(null, "", "[]", "not json", """[{"title":"Movie","time":0.0}]""").forEach {
            assertEquals(emptyList(), parseMpvChapters(it))
        }
    }
}
