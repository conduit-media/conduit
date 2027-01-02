package media.conduit.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlin.math.abs

data class PlayerChapter(val title: String, val startMs: Long)

@Serializable
private data class MpvChapter(val title: String? = null, val time: Double)

/** A seek to the start of a chapter can land a little before it. */
private const val ChapterToleranceMs = 100L

/** Half a Material slider handle and the gap next to it. */
private val HandleSpace = 8.dp

/** What mpv calls a Matroska chapter without a name. */
private const val UnnamedChapter = "(unnamed)"

/**
 * Chapters from their names and starts. A single chapter says nothing about the video, so it
 * counts as none.
 */
internal fun playerChapters(found: List<Pair<String?, Long>>): List<PlayerChapter> =
    found.sortedBy { it.second }.distinctBy { it.second }
        .takeIf { it.size > 1 }.orEmpty()
        .mapIndexed { index, (title, startMs) ->
            PlayerChapter(
                title = title?.trim()?.takeUnless { it.isEmpty() || it == UnnamedChapter } ?: "Chapter ${index + 1}",
                startMs = startMs.coerceAtLeast(0),
            )
        }

/** Reads mpv's `chapter-list`. */
internal fun parseMpvChapters(json: String?): List<PlayerChapter> {
    if (json.isNullOrBlank()) return emptyList()
    val chapters = runCatching { ProtocolJson.decodeFromString<List<MpvChapter>>(json) }.getOrDefault(emptyList())
    return playerChapters(chapters.map { it.title to (it.time * 1000).toLong() })
}

/** The index of the chapter that plays at [positionMs], or -1 before the first one. */
internal fun List<PlayerChapter>.indexAt(positionMs: Long): Int =
    indexOfLast { it.startMs <= positionMs + ChapterToleranceMs }

/**
 * Cuts the timeline where chapters start. The start of the video needs no mark, and neither
 * does a place under a handle that is drawn below the marks, at [handleMs].
 */
@Composable
internal fun ChapterMarks(chapters: List<PlayerChapter>, durationMs: Long, modifier: Modifier, handleMs: Float? = null) {
    val starts = chapters.map(PlayerChapter::startMs).filter { it in 1..<durationMs }
    if (starts.isEmpty()) return
    Canvas(modifier) {
        val width = 2.dp.toPx()
        starts.forEach { start ->
            if (handleMs != null && abs(start - handleMs) / durationMs * size.width < HandleSpace.toPx()) return@forEach
            val fraction = start.toFloat() / durationMs
            val x = size.width * if (layoutDirection == LayoutDirection.Ltr) fraction else 1f - fraction
            drawRect(Color.Black, Offset(x - width / 2, 0f), Size(width, size.height))
        }
    }
}

/** The name of the chapter at [positionMs], at that place along a timeline and never past its ends. */
@Composable
internal fun BoxScope.ChapterName(chapters: List<PlayerChapter>, positionMs: Long, durationMs: Long, modifier: Modifier) {
    val chapter = chapters.getOrNull(chapters.indexAt(positionMs)) ?: return
    val fraction = (positionMs.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    Text(
        chapter.title,
        modifier
            .align(BiasAlignment(fraction * 2 - 1, -1f))
            .widthIn(max = 320.dp)
            .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        color = Color.White,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
internal fun BoxScope.PlayerChapterSheet(
    chapters: List<PlayerChapter>,
    positionMs: Long,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = chapters.indexAt(positionMs)
    Column(Modifier.align(Alignment.CenterStart).widthIn(max = 400.dp)) {
        PlayerPanelHeader("Chapters", onDismiss)
        LazyColumn(
            Modifier.padding(top = 8.dp).heightIn(max = 300.dp).swallowTaps(),
            state = rememberLazyListState(current.coerceAtLeast(0)),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(chapters) { index, chapter ->
                ChapterRow(chapter, index == current) { onSeek(chapter.startMs); onDismiss() }
            }
        }
    }
}

@Composable
private fun ChapterRow(chapter: PlayerChapter, current: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().focusRing(shape, Color.White).semantics { selected = current },
        shape = shape,
        color = if (current) MaterialTheme.colorScheme.primary.copy(alpha = .18f) else Color.White.copy(alpha = .05f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                chapter.title,
                Modifier.weight(1f),
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                formatPlayerTime(chapter.startMs),
                color = Color.White.copy(alpha = .76f),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}
