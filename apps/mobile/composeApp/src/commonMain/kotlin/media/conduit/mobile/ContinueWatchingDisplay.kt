package media.conduit.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Precision

/** How Home shows Continue Watching. */
internal data class ContinueWatchingDisplay(
    val posters: Boolean = false,
    val upcomingRow: Boolean = false,
    val blurEpisodes: Boolean = false,
)

internal val LocalContinueWatchingDisplay = staticCompositionLocalOf { ContinueWatchingDisplay() }

/** Whether the next episode is not out yet. Without a date it has a "Caught up" badge. */
private val ContinueWatchingEntry.isUpcoming: Boolean
    get() = presentation.kind == ContinueWatchingKind.Scheduled ||
        (presentation.kind == ContinueWatchingKind.CaughtUp && presentation.video != null)

/** What can be watched, and the episodes that are not out yet: the soonest first, and ones without a date last. */
internal fun splitUpcoming(
    entries: List<ContinueWatchingEntry>,
): Pair<List<ContinueWatchingEntry>, List<ContinueWatchingEntry>> {
    val (upcoming, ready) = entries.partition { it.isUpcoming }
    return ready to upcoming.sortedWith(compareBy(nullsLast()) { it.presentation.video?.released?.takeIf(String::isNotBlank) })
}

/** The poster of a title with the same badge as its wide card. A TV names the focused title above the rows instead. */
@Composable
internal fun ContinueWatchingPoster(entry: ContinueWatchingEntry, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, ArtworkEdge, shape),
        ) {
            AsyncImage(
                model = entry.item.poster,
                contentDescription = entry.item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            ContinueWatchingBadge(entry, Modifier.align(Alignment.TopEnd).padding(6.dp))
            if (entry.presentation.kind == ContinueWatchingKind.InProgress) {
                ProgressRail(entry.progress, Modifier.align(Alignment.BottomCenter))
            }
        }
        if (LocalTvPresentation.current == null) Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            TidyEllipsisText(
                entry.item.name,
                maxLines = 1,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                listOfNotNull(entry.episodeLabel, entry.episodeTitle).joinToString(" · ").ifEmpty { "Movie" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = TertiaryText,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * A picture that only shows its colors. Android before 12 has no blur, so the picture is also decoded too small
 * to make anything out.
 */
@Composable
internal fun BlurredArtwork(
    url: String,
    contentDescription: String?,
    onSuccess: (AsyncImagePainter.State.Success) -> Unit,
    onError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    AsyncImage(
        model = remember(url, context) {
            ImageRequest.Builder(context).data(url).size(16, 9).precision(Precision.EXACT)
                // A larger copy in memory would be sharp.
                .memoryCacheKeyExtra("blurred", "true").build()
        },
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.blur(12.dp),
        onSuccess = onSuccess,
        onError = { onError() },
    )
}
