package media.conduit.mobile

import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.Chapter

/** Media3 attaches a file's chapters to its tracks. Each track can repeat the same ones. */
@UnstableApi
internal fun Tracks.chapters(): List<PlayerChapter> {
    val formats = groups.asSequence().flatMap { group -> (0 until group.length).asSequence().map(group::getTrackFormat) }
    val found = formats
        .map { it.metadata?.getEntriesOfType(Chapter::class.java).orEmpty() }
        .firstOrNull { it.isNotEmpty() }.orEmpty()
    return playerChapters(
        found.filter { !it.isHidden && it.startTimeMs != C.TIME_UNSET }.map { it.title?.value to it.startTimeMs },
    )
}
