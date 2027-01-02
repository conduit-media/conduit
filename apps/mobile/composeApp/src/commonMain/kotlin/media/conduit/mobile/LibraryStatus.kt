package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.account.ProgressIndex
import media.conduit.mobile.account.ProgressSummary
import media.conduit.mobile.account.VideoItem

/** In the order they are shown. Only those with a [value] are saved. The others follow from the history. */
internal enum class LibraryStatus(val label: String, val value: String? = null) {
    Watching("Watching"),
    Planning("Planning"),
    Completed("Completed"),
    OnHold("On Hold", "on-hold"),
    Dropped("Dropped", "dropped"),
}

internal typealias LibraryShelves = List<Pair<LibraryStatus, List<LibraryItemSummary>>>

internal fun libraryStatus(item: LibraryItemSummary, history: ProgressIndex, videos: List<VideoItem>): LibraryStatus =
    LibraryStatus.entries.firstOrNull { it.value != null && it.value == item.status }
        ?: when (posterWatchState(history.forTitle(item.type, item.id), item.asCatalogItem(), completionEpisodeIds(videos))) {
            PosterWatchState.Unwatched -> LibraryStatus.Planning
            PosterWatchState.Partial -> LibraryStatus.Watching
            PosterWatchState.Complete -> LibraryStatus.Completed
        }

/** The library titles whose releases matter: all but those on hold or dropped. */
@Composable
internal fun followedTitles(snapshot: ProfileSnapshot?): List<LibraryItemSummary> =
    remember(snapshot?.library) { snapshot?.library.orEmpty().filter { it.status == null } }

internal fun withoutDropped(progress: List<ProgressSummary>, library: List<LibraryItemSummary>): List<ProgressSummary> {
    val dropped = library.filter { it.status == LibraryStatus.Dropped.value }.mapTo(HashSet()) { it.type to it.id }
    return if (dropped.isEmpty()) progress else progress.filter { (it.mediaType to it.mediaId) !in dropped }
}

/**
 * The [items], which are in order, by status. Statuses without titles are left out. Null while [enabled]
 * is off, and until the episodes that decide whether a series is complete are known.
 */
@Composable
internal fun rememberLibraryShelves(
    enabled: Boolean,
    items: List<LibraryItemSummary>?,
    snapshot: ProfileSnapshot?,
    metadataCache: WatchMetadataCache,
): LibraryShelves? {
    var shelves by remember(enabled, snapshot?.profileId) { mutableStateOf<LibraryShelves?>(null) }
    LaunchedEffect(enabled, items, snapshot?.progressIndex, metadataCache) {
        val history = snapshot?.progressIndex ?: return@LaunchedEffect
        if (!enabled || items.isNullOrEmpty()) return@LaunchedEffect
        // The first time waits for the episodes. Later, a title counts as Watching until its own are known.
        if (shelves != null) shelves = libraryShelves(items, history, metadataCache)
        coroutineScope {
            items.filter { it.type == "series" && it.status == null && history.forTitle(it.type, it.id).isNotEmpty() }
                .forEach { launch { metadataCache.load(it.asCatalogItem()) } }
        }
        snapshotFlow { metadataCache.loaded }.collect { shelves = libraryShelves(items, history, metadataCache) }
    }
    return shelves
}

private suspend fun libraryShelves(items: List<LibraryItemSummary>, history: ProgressIndex, metadataCache: WatchMetadataCache): LibraryShelves =
    withContext(Dispatchers.Default) {
        val byStatus = items.groupBy { libraryStatus(it, history, metadataCache.videosFor(it.asCatalogItem())) }
        LibraryStatus.entries.mapNotNull { status -> byStatus[status]?.let { status to it } }
    }

/** One row of posters for each status, in place of the grid's posters. */
internal fun LazyGridScope.libraryShelves(shelves: LibraryShelves, poster: @Composable (LibraryItemSummary, Modifier) -> Unit) {
    shelves.forEach { (status, items) ->
        item(key = status.name, span = { GridItemSpan(maxLineSpan) }) {
            // The grid's gutters would cut the row off while it scrolls.
            val edgeToEdge = Modifier.layout { measurable, constraints ->
                val gutter = PageGutter.roundToPx()
                val width = constraints.maxWidth + 2 * gutter
                val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                layout(constraints.maxWidth, placeable.height) { placeable.place(-gutter, 0) }
            }
            Box(edgeToEdge) {
                Shelf("${status.label} · ${items.size}") {
                    LazyRow(contentPadding = PaddingValues(horizontal = PageGutter), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(items, key = { "${it.type}:${it.id}" }) { poster(it, Modifier.width(112.dp)) }
                    }
                }
            }
        }
    }
}
