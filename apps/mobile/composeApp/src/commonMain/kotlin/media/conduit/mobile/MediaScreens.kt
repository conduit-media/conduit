package media.conduit.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

import conduit_mobile.composeapp.generated.resources.*
import media.conduit.mobile.account.burnInSubtitles
import media.conduit.mobile.account.sourceSubtitles
import media.conduit.mobile.foundation.LocalReducedMotion
import org.jetbrains.compose.resources.stringResource

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.border
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import androidx.compose.ui.graphics.ColorFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.booleanOrNull
import media.conduit.mobile.account.*
import media.conduit.mobile.downloads.*
import media.conduit.mobile.foundation.*
import media.conduit.mobile.notifications.EpisodeNotificationSettings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

internal val VideoItem.displayTitle: String
    get() = title?.takeIf(String::isNotBlank)
        ?: name?.takeIf(String::isNotBlank)
        ?: overview?.lineSequence()?.firstOrNull()?.take(80)?.takeIf(String::isNotBlank)
        ?: "Episode ${episode ?: ""}".trim()

private const val AUTO_RESUME_TIMEOUT_MS = 8_000L
private const val TARGET_PROGRESS_TIMEOUT_MS = 3_000L
private class AutoResumeTimeoutException : IllegalStateException("Saved source lookup timed out")

private enum class AutoResumeStage {
    Inactive,
    Resolving,
    Starting,
    Picker,
}

@Composable
internal fun MobileLibraryScreen(
    snapshot: ProfileSnapshot?,
    api: ConduitApi,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    onOpenHistory: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenDownloads: () -> Unit,
    onSelect: (CatalogItem) -> Unit,
    onSelectVideo: (CatalogItem, String?) -> Unit,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    modifier: Modifier = Modifier,
    syncState: ProfileSyncState = ProfileSyncState(),
    onRetry: () -> Unit = {},
    byStatus: Boolean = false,
) {
    var filter by remember(snapshot?.profileId) { mutableStateOf(LibraryFilter()) }
    var filtersOpen by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(LibrarySort.LastWatched) }
    var actionTarget by remember { mutableStateOf<MediaActionTarget?>(null) }
    val metadataCache = rememberWatchMetadataCache(api, snapshot?.addons.orEmpty())
    val allowed = rememberAllowed(snapshot?.library.orEmpty(), LibraryItemSummary::rated)
    val filtered = rememberFilteredLibrary(allowed.items, filter, metadataCache, filtersOpen, syncState.offline)
    val filteredItems = filtered.items
    val statusSort = sort == LibrarySort.Watched || sort == LibrarySort.NotWatched
    val statusKey = if (statusSort) {
        filteredItems.joinToString(prefix = sort.name, separator = "|") { "${it.type}:${it.id}:${it.updatedAt}" }
    } else {
        null
    }
    var preparedStatusKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(statusKey, metadataCache) {
        if (statusKey == null) {
            preparedStatusKey = null
            return@LaunchedEffect
        }
        coroutineScope {
            filteredItems.forEach { item -> launch { metadataCache.load(item.asCatalogItem()) } }
        }
        preparedStatusKey = statusKey
    }
    val loadingStatus = statusKey != null && preparedStatusKey != statusKey
    // This tab stays composed behind Home, so ordering runs off the UI thread. Null until the first order is ready.
    var items by remember(snapshot?.profileId) { mutableStateOf<List<LibraryItemSummary>?>(null) }
    LaunchedEffect(snapshot?.progressIndex, filteredItems, sort, metadataCache) {
        val history = snapshot?.progressIndex ?: return@LaunchedEffect
        // Only the watched sorts read episode lists.
        snapshotFlow { if (statusSort) metadataCache.loaded else emptyMap() }.collect { metadata ->
            items = withContext(Dispatchers.Default) {
                orderLibraryItems(filteredItems, history, sort) { item ->
                    completionEpisodeIds(metadata[titleKey(item.type, item.id)]?.videos.orEmpty())
                }
            }
        }
    }
    val shelves = rememberLibraryShelves(byStatus, items, snapshot, metadataCache)
    var shownByStatus by remember { mutableStateOf(byStatus) }
    LaunchedEffect(byStatus) {
        if (shownByStatus != byStatus) gridState.scrollToItem(0)
        shownByStatus = byStatus
    }
    val posterWatches = rememberPosterWatches(items.orEmpty().map { it.asCatalogItem() }, snapshot, metadataCache)
    val windowWidthDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.width.toDp().value.roundToInt()
    }
    val gridColumns = mediaGridColumns(windowWidthDp)

    val filtersTop = headerBottom() + 6.dp
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(44.dp) }
    val gridTop = filtersTop + barHeight + 6.dp
    Box(modifier.fillMaxSize()) {
        // Same header pattern as Discover: filters start on the gutter, page tools end on it.
        // It floats above the grid so posters scroll under the glass filters and the app header.
        LibraryBar(
            Modifier.zIndex(1f).padding(start = PageGutter, end = PageGutter, top = filtersTop)
                .onSizeChanged { if (it.width > 0) barHeight = with(density) { it.height.toDp() } },
        ) {
            LibraryFilterButton(filter) { filtersOpen = true }
            CompactFilterMenu(
                // Without "By", so the page tools fit beside it on a 360dp phone.
                value = sort.label.removePrefix("By ").replaceFirstChar(Char::uppercase),
                options = LibrarySort.entries.map { it.name to it.label },
                selectedKey = sort.name,
                onSelect = { selected -> LibrarySort.entries.firstOrNull { it.name == selected }?.let { sort = it } },
            )
            // Page tools share one glass pill. Their 44dp touch areas reach 2dp past it on every side.
            Box {
                Box(Modifier.matchParentSize().padding(LibraryToolsBleed).glassPill())
                Row {
                    LibraryTool(Icons.Outlined.History, stringResource(Res.string.history_open), 22.dp, onOpenHistory)
                    if (LocalDownloads.current != null) Box {
                        LibraryTool(Icons.Outlined.Download, stringResource(Res.string.downloads_open), 22.dp, onOpenDownloads)
                        DownloadingDot(Modifier.align(Alignment.TopEnd).padding(top = 11.dp, end = 8.dp))
                    }
                    LibraryTool(Icons.Outlined.CalendarMonth, stringResource(Res.string.calendar_open), 20.dp, onOpenCalendar)
                }
            }
        }
        // The sync notice and the filters that are on scroll with the posters.
        val notices = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncStatusRow(syncState, onRetry)
                LibraryFilterSummary(filter) { filter = LibraryFilter() }
            }
        }
        val ordered = items
        val loadingShelves = byStatus && shelves == null && !ordered.isNullOrEmpty()
        if (snapshot == null || loadingStatus || loadingShelves || ordered.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = filtersTop).padding(32.dp), contentAlignment = Alignment.Center) {
                when {
                    snapshot == null -> Text(stringResource(Res.string.sync_loading))
                    loadingStatus || loadingShelves || ordered == null -> LoadingIndicator()
                    else -> Text(
                        when {
                            allowed.items.isNotEmpty() -> stringResource(Res.string.library_no_matches)
                            snapshot.library.isNotEmpty() -> allowed.notice
                            else -> stringResource(Res.string.library_empty)
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.padding(start = PageGutter, end = PageGutter, top = gridTop)) { notices() }
        } else {
            val poster = @Composable { item: LibraryItemSummary, posterModifier: Modifier ->
                val catalogItem = item.asCatalogItem()
                RichPosterCard(
                    item = catalogItem,
                    caption = item.releaseInfo?.takeIf(String::isNotBlank) ?: typeLabel(item.type),
                    watch = posterWatches[titleKey(catalogItem.type, catalogItem.id)],
                    metadataCache = metadataCache,
                    onClick = {
                        onSelectVideo(
                            catalogItem,
                            latestUnfinishedProgress(snapshot.progress, catalogItem)?.videoId,
                        )
                    },
                    onActions = { actionTarget = MediaActionTarget(catalogItem, MediaActionContext.Library, latestProgress(snapshot, catalogItem)) },
                    modifier = posterModifier,
                )
            }
            LazyVerticalGrid(
                state = gridState,
                columns = gridColumns,
                contentPadding = PaddingValues(start = PageGutter, end = PageGutter, top = gridTop - 16.dp, bottom = 112.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Always there, so a notice that appears later pushes the posters down instead of landing out of view.
                item(key = "notices", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.padding(top = if (syncState.issue != null || syncState.offline || filter.labels.isNotEmpty()) 16.dp else 0.dp)) { notices() }
                }
                if (shelves != null) libraryShelves(shelves, poster)
                else items(ordered, key = { "${it.type}:${it.id}" }) { poster(it, Modifier) }
            }
        }
    }
    if (filtersOpen) LibraryFilterSheet(filter, filtered, onChange = { filter = it }, onDismiss = { filtersOpen = false })
    MediaActionSheet(
        target = actionTarget,
        snapshot = snapshot,
        onDismiss = { actionTarget = null },
        onPlay = { onSelect(it.item) },
        onDetails = { onSelect(it.item) },
        onMutation = onMutation,
        canSetStatus = byStatus,
    )
}

@Composable
internal fun MobileContinueWatchingScreen(
    snapshot: ProfileSnapshot?,
    api: ConduitApi,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    active: Boolean,
    onBack: () -> Unit,
    onBackCancelled: (() -> Unit)? = null,
    onSelect: (CatalogItem) -> Unit,
    onSelectVideo: (CatalogItem, String?) -> Unit,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf("all") }
    var sort by remember { mutableStateOf(LibrarySort.LastWatched) }
    var actionTarget by remember { mutableStateOf<MediaActionTarget?>(null) }
    val metadataCache = rememberWatchMetadataCache(api, snapshot?.addons.orEmpty())
    val items = rememberVisibleContinueWatching(snapshot, metadataCache, active)
        ?.filter { filter == "all" || it.progress.mediaType == filter }
        ?.let { entries ->
            when (sort) {
                LibrarySort.LastWatched -> entries.sortedWith(
                    compareByDescending<ContinueWatchingEntry> { it.progress.updatedAt }
                        .thenBy { it.progress.name.lowercase() }
                        .thenBy { it.progress.mediaId },
                )
                LibrarySort.Name -> entries.sortedWith(
                    compareBy<ContinueWatchingEntry> { it.progress.name.lowercase() }
                        .thenBy { it.progress.mediaId },
                )
                LibrarySort.NameDescending -> entries.sortedWith(
                    compareByDescending<ContinueWatchingEntry> { it.progress.name.lowercase() }
                        .thenBy { it.progress.mediaId },
                )
                LibrarySort.Watched,
                LibrarySort.NotWatched,
                -> entries
            }
        }
    val posterWatches = rememberPosterWatches(items.orEmpty().map { it.item }, snapshot, metadataCache)
    val windowWidthDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.width.toDp().value.roundToInt()
    }
    val gridColumns = mediaGridColumns(windowWidthDp)

    PlatformBackHandler(
        enabled = active,
        onBack = onBack,
        onBackCancelled = onBackCancelled,
        interactiveBack = onBackCancelled != null,
    )
    Column(modifier.fillMaxSize()) {
        ProfileHeader("Continue Watching", onBack)
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Movies and series currently in progress", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactFilterMenu(
                    value = when (filter) { "movie" -> "Movies"; "series" -> "Series"; else -> "All types" },
                    options = listOf("all" to "All types", "movie" to "Movies", "series" to "Series"),
                    selectedKey = filter,
                    onSelect = { filter = it },
                    modifier = Modifier.weight(.9f),
                )
                CompactFilterMenu(
                    value = sort.label,
                    options = listOf(LibrarySort.LastWatched, LibrarySort.Name, LibrarySort.NameDescending)
                        .map { it.name to it.label },
                    selectedKey = sort.name,
                    onSelect = { selected ->
                        listOf(LibrarySort.LastWatched, LibrarySort.Name, LibrarySort.NameDescending)
                            .firstOrNull { it.name == selected }
                            ?.let { sort = it }
                    },
                    modifier = Modifier.weight(1.35f),
                )
            }
        }
        if (snapshot == null || items == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        } else if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("Nothing to continue watching yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = gridColumns,
                contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 112.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(items, key = { progressTitleUiKey(it.progress) }) { entry ->
                    val progress = entry.progress
                    val catalogItem = CatalogItem(
                        progress.mediaId,
                        progress.mediaType,
                        progressDisplayTitle(progress),
                        poster = progress.poster,
                    )
                    LaunchedEffect(catalogItem.type, catalogItem.id) {
                        metadataCache.load(catalogItem)
                    }
                    RichPosterCard(
                        item = catalogItem,
                        caption = continueWatchingBadgeLabel(progress, entry.presentation, entry.metadata != null),
                        watch = posterWatches[titleKey(catalogItem.type, catalogItem.id)],
                        metadataCache = metadataCache,
                        onClick = { onSelectVideo(catalogItem, entry.targetVideoId) },
                        onActions = {
                            actionTarget = MediaActionTarget(
                                catalogItem,
                                MediaActionContext.Continue,
                                progress,
                                entry.presentation.video,
                                canPlay = entry.targetVideoId != null,
                                videos = entry.metadata?.videos.orEmpty(),
                            )
                        },
                    )
                }
            }
        }
    }
    MediaActionSheet(
        target = actionTarget,
        snapshot = snapshot,
        metadataCache = metadataCache,
        onDismiss = { actionTarget = null },
        onPlay = { onSelect(it.item) },
        onDetails = { onSelect(it.item) },
        onMutation = onMutation,
    )
}

internal data class DiscoverSelection(
    val addonId: String? = null,
    val type: String? = null,
    val catalogId: String? = null,
    val genre: String? = null,
)

/** A [DiscoverSelection] matched against the catalogs the installed add-ons actually offer. */
internal class ResolvedDiscoverSelection(
    val types: List<String>,
    val type: String,
    val typeCatalogs: List<DiscoverCatalog>,
    val catalog: DiscoverCatalog?,
    val genre: String?,
) {
    val selection get() = DiscoverSelection(catalog?.addonId, type, catalog?.id, genre)
}

/**
 * Falls back to the first available type and catalog when the requested ones
 * are missing, and keeps a genre only when the chosen catalog supports it.
 */
internal fun resolveDiscoverSelection(
    catalogs: List<DiscoverCatalog>,
    selection: DiscoverSelection,
): ResolvedDiscoverSelection {
    val types = catalogs.map(DiscoverCatalog::type).distinct()
    val type = selection.type?.takeIf(types::contains) ?: types.firstOrNull().orEmpty()
    val typeCatalogs = catalogs.filter { it.type == type }
    val explicitlySelected = typeCatalogs.firstOrNull {
        it.addonId == selection.addonId && it.id == selection.catalogId
    }
    val genreSelected = selection.genre?.let { requestedGenre ->
        typeCatalogs.firstOrNull { it.supportsGenre && (it.genres.isEmpty() || requestedGenre in it.genres) }
    }
    val selected = explicitlySelected ?: genreSelected ?: typeCatalogs.firstOrNull()
    val genre = selection.genre?.takeIf {
        selected?.supportsGenre == true && (selected.genres.isEmpty() || it in selected.genres)
    }
        ?: selected?.genres?.firstOrNull()?.takeIf { selected.genreRequired }
    return ResolvedDiscoverSelection(types, type, typeCatalogs, selected, genre)
}

internal sealed interface MobileBrowseTarget {
    data class Discover(val selection: DiscoverSelection) : MobileBrowseTarget
    data class Search(val query: String) : MobileBrowseTarget
}

@Composable
internal fun SearchDiscoverScreen(
    separateLive: Boolean = false,
    addons: List<InstalledAddonSummary>,
    collections: List<MediaCollection>?,
    api: ConduitApi,
    snapshot: ProfileSnapshot?,
    query: String,
    onQueryChange: (String) -> Unit,
    selection: DiscoverSelection,
    onSelectionChange: (DiscoverSelection) -> Unit,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    onSelect: (CatalogItem, String?) -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    modifier: Modifier = Modifier,
) {
    val catalogs = remember(addons, collections, separateLive) {
        discoverCatalogs(addons.withCollections(collections)).filterNot { separateLive && isLiveType(it.type) }
    }
    val resolved = remember(catalogs, selection) { resolveDiscoverSelection(catalogs, selection) }
    val types = resolved.types
    val type = resolved.type
    val typeCatalogs = resolved.typeCatalogs
    val selected = resolved.catalog
    val genre = resolved.genre
    val pages = remember(addons, selected, genre) { selected?.let { CatalogPages(api, addons, it, genre) } }
    val normalizedSelection = resolved.selection
    var results by remember(addons) { mutableStateOf<List<HomeCatalog>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }
    // These belong to one catalog, so the grid cannot ask a new one for more before its first page.
    var discoverItems by remember(pages) { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var discoverLoading by remember(pages) { mutableStateOf(pages != null) }
    var discoverError by remember(pages) { mutableStateOf<String?>(null) }
    var hasMore by remember(pages) { mutableStateOf(true) }
    var actionTarget by remember { mutableStateOf<MediaActionTarget?>(null) }
    val metadataCache = rememberWatchMetadataCache(api, addons)
    val discovered = rememberAllowed(discoverItems, CatalogItem::rated)
    val paging = rememberAgePaging(pages, discovered.items.size)
    val holdPaging = discovered.limited && (discovered.checking || paging.paused)
    val found = rememberAllowedRows(results)
    val shownItems = if (query.isBlank()) discovered.items else remember(found.items) { found.items.flatMap { it.items } }
    val posterWatches = rememberPosterWatches(shownItems, snapshot, metadataCache)
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    LaunchedEffect(normalizedSelection) {
        if (selection != normalizedSelection) onSelectionChange(normalizedSelection)
    }
    LaunchedEffect(query, addons) {
        if (query.isBlank()) { results = emptyList(); searchLoading = false; return@LaunchedEffect }
        delay(350)
        searchLoading = true
        results = runCatching { api.searchCatalogs(addons, query.trim()) }.getOrDefault(emptyList())
        searchLoading = false
    }
    LaunchedEffect(pages) {
        if (pages == null) return@LaunchedEffect
        try {
            discoverItems = pages.load()
            hasMore = pages.hasMore
        } catch (cause: Exception) {
            if (cause is CancellationException) throw cause
            discoverError = cause.message ?: "Unable to load this catalog"
            hasMore = false
        }
        discoverLoading = false
        gridState.scrollToItem(0)
    }

    val filtersTop = headerBottom() + 8.dp
    Box(modifier.fillMaxSize()) {
        if (query.isBlank()) {
            // The filters float above the grid so posters scroll under the glass and the app header.
            Row(
                Modifier.zIndex(1f).fillMaxWidth().padding(start = PageGutter, end = PageGutter, top = filtersTop),
                // Three equal slots with the grid's 10dp gutter, so each filter sits over a column.
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CompactFilterMenu(
                    value = typePluralLabel(type),
                    options = types.map { it to typePluralLabel(it) },
                    selectedKey = type,
                    onSelect = { onSelectionChange(DiscoverSelection(type = it)) },
                    modifier = Modifier.weight(1f),
                )
                CompactFilterMenu(
                    value = selected?.name ?: "Content",
                    options = typeCatalogs.map { catalog ->
                        "${catalog.addonId}:${catalog.id}" to if (typeCatalogs.count { it.name == catalog.name } > 1) {
                            "${catalog.name} · ${catalog.addonName}"
                        } else catalog.name
                    },
                    selectedKey = selected?.let { "${it.addonId}:${it.id}" },
                    onSelect = { key ->
                        val next = typeCatalogs.firstOrNull { "${it.addonId}:${it.id}" == key } ?: return@CompactFilterMenu
                        onSelectionChange(DiscoverSelection(next.addonId, type, next.id))
                    },
                    modifier = Modifier.weight(1f),
                )
                CompactFilterMenu(
                    value = genre ?: "All genres",
                    options = buildList {
                        if (selected?.genreRequired != true) add("" to "All genres")
                        selected?.genres.orEmpty().forEach { add(it to it) }
                    },
                    enabled = selected?.supportsGenre == true,
                    selectedKey = genre ?: "",
                    onSelect = { onSelectionChange(normalizedSelection.copy(genre = it.ifBlank { null })) },
                    modifier = Modifier.weight(1f),
                )
            }
            when {
                discoverLoading -> Box(Modifier.fillMaxSize().padding(top = filtersTop), contentAlignment = Alignment.Center) { LoadingIndicator() }
                selected == null -> EmptyBrowseState("No discover catalogs available.", Modifier.padding(top = filtersTop))
                discoverError != null -> EmptyBrowseState(discoverError!!, Modifier.padding(top = filtersTop))
                discoverItems.isEmpty() -> EmptyBrowseState("This catalog returned no titles.", Modifier.padding(top = filtersTop))
                else -> LazyVerticalGrid(
                    state = gridState,
                    columns = if (windowWidth >= 600.dp) GridCells.Adaptive(150.dp) else EqualColumns(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = PageGutter, end = PageGutter, top = filtersTop + 52.dp, bottom = 112.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(discovered.items, key = { "${it.type}:${it.id}" }) { item ->
                        RichPosterCard(
                            item = item,
                            caption = item.releaseInfo ?: typeLabel(item.type),
                            watch = posterWatches[titleKey(item.type, item.id)],
                            metadataCache = metadataCache,
                            onClick = { onSelect(item, null) },
                            onActions = { actionTarget = MediaActionTarget(item, MediaActionContext.Browse, latestProgress(snapshot, item)) },
                        )
                    }
                    if (hasMore) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                            LaunchedEffect(discoverItems.size, pages, holdPaging) {
                                if (pages == null || holdPaging) return@LaunchedEffect
                                try {
                                    discoverItems = discoverItems + pages.load()
                                    paging.loadedPage()
                                    hasMore = pages.hasMore
                                } catch (cause: Exception) {
                                    // A search or another catalog took over. This page loads again when the grid is back.
                                    if (cause is CancellationException) throw cause
                                    hasMore = false
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                                if (holdPaging && !discovered.checking) TextButton(onClick = paging::lookFurther) { Text("Look further") }
                                else LoadingIndicator(Modifier.size(22.dp))
                            }
                        }
                    } else if (discovered.items.isEmpty()) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { EmptyBrowseState(discovered.notice) }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                // The first group header sits where Home's first shelf title does.
                contentPadding = PaddingValues(top = headerBottom() + 24.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                if (searchLoading) item {
                    // Center horizontally, about 30% down the search area.
                    Box(Modifier.fillParentMaxSize(), contentAlignment = BiasAlignment(0f, -.4f)) {
                        LoadingIndicator()
                    }
                }
                if (!searchLoading && found.items.isEmpty()) item {
                    EmptyBrowseState(if (results.isEmpty()) "No results for “$query”." else found.notice)
                }
                // Name the source add-on only when results come from more than one, and title groups by media
                // type ("Movies") unless two groups share a type, so they read as results, not browsing shelves.
                val multipleSources = found.items.mapNotNullTo(mutableSetOf()) { it.source }.size > 1
                val typeTitles = found.items.map { it.title.substringAfterLast(" · ") }
                val ambiguousTypes = typeTitles.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                found.items.forEach { catalog ->
                    item(key = "search-rail-${catalog.key}-$query") {
                      Shelf(catalog.title.substringAfterLast(" · ").takeUnless { it in ambiguousTypes } ?: catalog.title, source = catalog.source?.takeIf { multipleSources }) {
                        LazyRow(contentPadding = PaddingValues(horizontal = PageGutter), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(catalog.items, key = { "${catalog.key}:${it.type}:${it.id}" }) { item ->
                                RichPosterCard(
                                    item = item, caption = item.releaseInfo ?: item.type,
                                    watch = posterWatches[titleKey(item.type, item.id)], metadataCache = metadataCache,
                                    onClick = { onSelect(item, null) },
                                    onActions = { actionTarget = MediaActionTarget(item, MediaActionContext.Browse, latestProgress(snapshot, item)) },
                                    modifier = Modifier.width(112.dp),
                                )
                            }
                        }
                      }
                    }
                }
            }
        }
    }
    MediaActionSheet(
        target = actionTarget, snapshot = snapshot, onDismiss = { actionTarget = null },
        metadataCache = metadataCache,
        onPlay = { onSelect(it.item, null) }, onDetails = { onSelect(it.item, null) }, onMutation = onMutation,
    )
}

@Composable
internal fun CompactFilterMenu(
    value: String,
    options: List<Pair<String, String>>,
    selectedKey: String? = null,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var pillWidth by remember { mutableStateOf(0.dp) }
    Box(modifier) {
        // A translucent pill with a hairline edge, the same glass as the bottom bar, floating over the grid.
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { pillWidth = with(density) { it.width.toDp() } }
                .height(40.dp)
                .glassPill()
                .clickable(enabled && options.isNotEmpty()) { expanded = true }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                value,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.padding(start = 4.dp).size(18.dp), tint = if (enabled) Color(0xFFD4D4D8) else TertiaryText)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            // Flush under the pill at its width, like Stremio's filter menus, so the two read as one control.
            offset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
            modifier = Modifier.widthIn(min = maxOf(pillWidth, 140.dp)),
            shape = RoundedCornerShape(16.dp),
            containerColor = GlassMenuFill,
            border = BorderStroke(1.dp, GlassEdge),
            tonalElevation = 0.dp,
            shadowElevation = 24.dp,
        ) {
            options.forEach { (key, label) ->
                val chosen = key == selectedKey
                DropdownMenuItem(
                    text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal) },
                    onClick = { expanded = false; onSelect(key) },
                    trailingIcon = if (chosen) {{ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary) }} else null,
                    // Compact rows with the pill's text inset, so options line up under its label.
                    modifier = Modifier.height(40.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                )
            }
        }
    }
}

// The browse filters use the same glass fill and edge as the floating bottom bar.
private val GlassPillShape = RoundedCornerShape(20.dp)
private val GlassMenuFill = Color(0xF2242428)

internal fun Modifier.glassPill(): Modifier = this
    .shadow(10.dp, GlassPillShape)
    .clip(GlassPillShape)
    .background(GlassFill)
    .border(1.dp, GlassEdge, GlassPillShape)

private val LibraryToolsBleed = 2.dp

/** An IconButton only takes taps inside its circle, so a tap on the pill between two of them would open the poster behind. */
@Composable
private fun LibraryTool(icon: ImageVector, label: String, iconSize: Dp, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clickable(
            interactionSource = null,
            indication = ripple(bounded = false, radius = 20.dp),
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = onClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(iconSize))
    }
}

/** Lays out the filter button, the sort filter and the page tools, in that order, as [libraryBarSlots] says. */
@Composable
private fun LibraryBar(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    // Hidden tabs stay composed at zero size. Placing the controls there would draw them over the visible page.
    if (constraints.maxWidth == 0) return@Layout layout(0, 0) {}
    val (filters, sort, tools) = measurables
    val bleed = LibraryToolsBleed.roundToPx()
    val toolsPlaceable = tools.measure(Constraints())
    val slots = libraryBarSlots(
        width = constraints.maxWidth,
        filters = filters.maxIntrinsicWidth(Constraints.Infinity),
        sort = sort.maxIntrinsicWidth(Constraints.Infinity),
        tools = toolsPlaceable.width - 2 * bleed,
        gap = 10.dp.roundToPx(),
        toolsGap = 6.dp.roundToPx(),
    )
    val filtersPlaceable = filters.measure(Constraints.fixedWidth(slots.filters.width))
    val sortPlaceable = sort.measure(Constraints.fixedWidth(slots.sort.width))
    val lineHeight = toolsPlaceable.height
    val linePitch = lineHeight + 2.dp.roundToPx()
    layout(constraints.maxWidth, slots.tools.line * linePitch + lineHeight) {
        fun Placeable.placeIn(slot: LibraryBarSlot, x: Int = slot.x) =
            placeRelative(x, slot.line * linePitch + (lineHeight - height) / 2)
        filtersPlaceable.placeIn(slots.filters)
        sortPlaceable.placeIn(slots.sort)
        toolsPlaceable.placeIn(slots.tools, slots.tools.x - bleed)
    }
}

@Composable
private fun EmptyBrowseState(message: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "173 min" becomes "2h 53m"; anything else is shown as the add-on wrote it. */
internal fun compactRuntime(runtime: String): String {
    val minutes = Regex("""^\s*(\d+)\s*min\s*$""", RegexOption.IGNORE_CASE).find(runtime)?.groupValues?.get(1)?.toIntOrNull() ?: return runtime
    return when {
        minutes < 60 -> "${minutes}m"
        minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }
}

/** Plural media type for pickers and group titles, e.g. "Movies". */
internal fun typePluralLabel(type: String): String = when (type.lowercase()) {
    "movie" -> "Movies"
    CollectionType -> "Collections"
    else -> typeLabel(type)
}

internal fun typeLabel(type: String): String = when (type.lowercase()) {
    "movie" -> "Movie"
    "series" -> "Series"
    else -> type.replaceFirstChar(Char::uppercase)
}

private class HeroOverscrollConnection(
    private val atTop: () -> Boolean,
    private val maxPullPx: Float,
    private val pull: MutableFloatState,
    private val pullResistance: Float = HeroMotion.pullResistance,
    private val reducedMotion: Boolean = false,
) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0f || pull.floatValue <= 0f) return Offset.Zero
        val consumed = min(-available.y, pull.floatValue)
        pull.floatValue -= consumed
        return Offset(0f, -consumed)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (reducedMotion || source != NestedScrollSource.UserInput || available.y <= 0f || !atTop()) return Offset.Zero
        val pullDelta = min(available.y * pullResistance, maxPullPx - pull.floatValue)
        if (pullDelta <= 0f) return Offset(0f, available.y)
        pull.floatValue += pullDelta
        return Offset(0f, available.y)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val start = pull.floatValue
        if (reducedMotion) pull.floatValue = 0f
        else if (start > 0f) {
            animate(
                initialValue = start,
                targetValue = 0f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) { value, _ -> pull.floatValue = value }
        }
        return Velocity.Zero
    }
}

/** How long a title's page waits for its details before it shows what is known without them. */
private const val SLOW_DETAILS_MS = 250L

/** A title's logo is [Ready] once it has loaded and [Shown] once it has faded in. */
private enum class TitleLogoState { Loading, Failed, Ready, Shown }

/** How far a page with a picture at its top is pulled down. [connection] goes on its list. */
internal class HeroPull(val pixels: () -> Float, val connection: NestedScrollConnection)

@Composable
internal fun rememberHeroPull(list: LazyListState): HeroPull {
    val maxPull = with(LocalDensity.current) { HeroMotion.maxPull.toPx() }
    val reducedMotion = LocalReducedMotion.current
    return remember(list, maxPull, reducedMotion) {
        val pull = mutableFloatStateOf(0f)
        val atTop = { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 }
        HeroPull({ pull.floatValue }, HeroOverscrollConnection(atTop, maxPull, pull, reducedMotion = reducedMotion))
    }
}

private object HeroMotion {
    val maxPull = 128.dp
    const val pullResistance = .42f
    const val expansionScale = .22f
    const val upwardTranslation = .12f
}

/** Static credit values sit just below the synopsis's white so a long country list doesn't outshine it. */
private val CreditValueColor = Color(0xFFD4D4D8)

/** Credit names search for that person, so they read a step brighter and heavier than static values. */
private val CreditLinkColor = Color(0xFFF4F4F5)

/** Directors, cast, writers, country, and awards as label/value rows. */
@Composable
private fun CreditRows(details: MetaItem?, onBrowse: (MobileBrowseTarget) -> Unit) {
    Column {
        MetadataCreditLinks("Director", "Directors", details?.director.orEmpty(), onBrowse)
        MetadataCreditLinks("Cast", "Cast", details?.cast.orEmpty(), onBrowse)
        MetadataCreditLinks("Writer", "Writers", details?.writer.orEmpty(), onBrowse)
        listOfNotNull(
            details?.country?.trim()?.takeIf(String::isNotBlank)?.let {
                (if (it.split(',').count { part -> part.isNotBlank() } > 1) "Countries" else "Country") to unbreakableNames(it)
            },
            details?.awards?.trim()?.takeIf(String::isNotBlank)?.let { "Awards" to it },
        ).forEach { (label, value) ->
            Row {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = CreditTextStyle, modifier = Modifier.width(68.dp).padding(vertical = 3.dp))
                Text(value, style = CreditTextStyle.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading), color = CreditValueColor, modifier = Modifier.weight(1f).padding(vertical = 3.dp))
            }
        }
    }
}

@Composable
private fun MetadataCreditLinks(
    singular: String,
    plural: String,
    values: List<String>,
    onBrowse: (MobileBrowseTarget) -> Unit,
) {
    val visibleValues = values.map(String::trim).filter(String::isNotBlank).distinct()
    if (visibleValues.isEmpty()) return
    val label = if (visibleValues.size == 1) singular else plural
    // A label column with comma separated names, like a credits table. Each name searches for that person.
    Row {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = CreditTextStyle,
            modifier = Modifier.width(68.dp).padding(vertical = 3.dp),
        )
        CommaSeparatedLinks(visibleValues, onClick = { onBrowse(MobileBrowseTarget.Search(it)) }, modifier = Modifier.weight(1f), color = CreditLinkColor, style = CreditTextStyle.copy(fontWeight = FontWeight.Medium))
    }
}

/** Inline, wrapping text links separated by commas. Used for credits and genres instead of chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommaSeparatedLinks(
    values: List<String>,
    onClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    separator: String = ",",
    style: androidx.compose.ui.text.TextStyle = CreditTextStyle,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
) {
    FlowRow(modifier, horizontalArrangement = horizontalArrangement) {
        values.forEachIndexed { index, value ->
            Text(
                if (index < values.lastIndex) "$value$separator" else value,
                color = color,
                style = style,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { onClick(value) }.padding(vertical = 3.dp).padding(end = if (index < values.lastIndex) 3.dp else 0.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaDetailsScreen(
    item: CatalogItem,
    initialVideoId: String?,
    addons: List<InstalledAddonSummary>,
    api: ConduitApi,
    progressOutbox: PlaybackProgressOutbox,
    profile: ProfileSummary?,
    snapshot: ProfileSnapshot?,
    baseUrl: String,
    token: String,
    accountId: String,
    preferences: DevicePreferences,
    onPreferencesChanged: (DevicePreferences) -> Unit,
    onProgressChanged: (ProgressSummary) -> Unit,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    onBrowse: (MobileBrowseTarget) -> Unit,
    onPlayQueueItem: (PlaybackQueueItem) -> Unit,
    onReturnToPlayer: () -> Unit,
    onBack: () -> Unit,
    onInteractiveBack: (() -> Unit)? = null,
    onBackCancelled: (() -> Unit)? = null,
    returnToHomeOnStreamBack: Boolean,
    openMode: MediaOpenMode,
    playbackSession: PlaybackSessionController,
) {
    var meta by remember(item.id, item.type) { mutableStateOf(api.cachedMeta(addons, item.type, item.id)) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var selectedVideo by remember(item.id) { mutableStateOf<VideoItem?>(null) }
    var streams by remember(item.id) { mutableStateOf<List<StreamSource>?>(null) }
    var streamPageOpen by remember(item.id) { mutableStateOf(false) }
    var streamEpisodesOpen by remember(item.id) { mutableStateOf(false) }
    var openingPlayback by remember(item.id) { mutableStateOf(false) }
    var streamsLoading by remember(item.id) { mutableStateOf(false) }
    var streamsError by remember(item.id) { mutableStateOf<String?>(null) }
    var selectedStreamAddonId by remember(item.id) { mutableStateOf(preferences.lastStreamAddonId) }
    var playing by remember(item.id) { mutableStateOf<StreamItem?>(null) }
    val p2pEnvironment = rememberP2pEnvironment()
    val profileDownloads = LocalDownloads.current
    val askForNotifications = rememberDownloadPermission()
    val externalPlayer = rememberExternalPlayerLauncher()
    var torrentFiles by remember(item.id) { mutableStateOf<Pair<StreamItem, List<P2pMediaFile>>?>(null) }
    var playbackAttemptId by remember(item.id) { mutableStateOf(playbackSession.currentAttemptId) }
    var streamVideoId by remember(item.id) { mutableStateOf<String?>(null) }
    var resumePosition by remember(item.id) { mutableStateOf(0L) }
    var explicitResume by remember(item.id) { mutableStateOf(openMode == MediaOpenMode.AutoResume || openMode == MediaOpenMode.Reopen) }
    var resumePrompt by remember(item.id) { mutableStateOf<Pair<Long, CompletableDeferred<Long?>>?>(null) }
    var resolvedResumeAttempt by remember(item.id) { mutableStateOf<Triple<PlaybackIdentity, Long?, Long>?>(null) }
    var currentAddonId by remember(item.id) { mutableStateOf<String?>(null) }
    var currentAddonName by remember(item.id) { mutableStateOf<String?>(null) }
    var externalSubtitles by remember(item.id) { mutableStateOf<List<SubtitleItem>>(emptyList()) }
    var externalSubtitlesVideo by remember(item.id) { mutableStateOf<String?>(null) }
    var externalSubtitlesLoaded by remember(item.id) { mutableStateOf(false) }
    var selectedSeason by remember(item.id) { mutableStateOf<Int?>(null) }
    var detailsSeasonManuallySelected by remember(item.id) { mutableStateOf(false) }
    var autoResumeAttemptedKey by remember(item.id) { mutableStateOf<String?>(null) }
    var selectedPlaybackSources by remember(item.id) { mutableStateOf<Map<String, PlaybackSource>>(emptyMap()) }
    var autoRecoveryVideoIds by remember(item.id) { mutableStateOf<Set<String>>(emptySet()) }
    var autoRecoverySavedSourceVideoIds by remember(item.id) { mutableStateOf<Set<String>>(emptySet()) }
    var autoResumeStage by remember(item.id) { mutableStateOf(AutoResumeStage.Inactive) }
    var autoFallbackStreams by remember(item.id) { mutableStateOf<Map<String, List<StreamSource>>>(emptyMap()) }
    var streamSelectionReturnsHome by remember(item.id) { mutableStateOf(returnToHomeOnStreamBack) }
    var streamRequestVersion by remember(item.id) { mutableIntStateOf(0) }
    var streamRequestJob by remember(item.id) { mutableStateOf<Job?>(null) }
    var playerStreamPicker by remember(item.id) { mutableStateOf<PlaybackStreamPickerState?>(null) }
    var playerStreamRequestVersion by remember(item.id) { mutableIntStateOf(0) }
    var playerStreamRequestJob by remember(item.id) { mutableStateOf<Job?>(null) }
    // Continues from the live session, so a reload from a reopened screen still counts as a new load.
    var playbackReloadKey by remember(item.id) { mutableLongStateOf(playbackSession.state.request?.reloadKey ?: 0L) }
    var manualSourceSwitchVideoIds by remember(item.id) { mutableStateOf<Set<String>>(emptySet()) }
    var manualSourceFallbacks by remember(item.id) { mutableStateOf<Map<String, Pair<StreamSource, PlaybackSource?>>>(emptyMap()) }
    var prefetchedStreams by remember(item.id) { mutableStateOf<Map<String, Result<List<StreamSource>>>>(emptyMap()) }
    var prefetchedStreamVideoIds by remember(item.id) { mutableStateOf<Set<String>>(emptySet()) }
    var interactiveBackRestore by remember(item.id) { mutableStateOf<(() -> Unit)?>(null) }
    val autoResumeRequested = openMode != MediaOpenMode.Details
    val effectiveInitialVideoId = effectiveResumeVideoId(
        initialVideoId,
        snapshot?.progress.orEmpty(),
        item,
    )
    val detailsListState = rememberLazyListState()
    val reducedMotion = LocalReducedMotion.current
    val heroPull = remember { mutableFloatStateOf(0f) }
    val maxHeroPullPx = with(LocalDensity.current) { HeroMotion.maxPull.toPx() }
    val heroPullConnection = remember(detailsListState, maxHeroPullPx, reducedMotion) {
        HeroOverscrollConnection(
            atTop = {
                detailsListState.firstVisibleItemIndex == 0 &&
                    detailsListState.firstVisibleItemScrollOffset == 0
            },
            maxPullPx = maxHeroPullPx,
            pull = heroPull,
            reducedMotion = reducedMotion,
        )
    }
    val detailsSeasonListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val titles = LocalTitlePreloader.current.takeIf { item.liveAddonId == null }
    val uriHandler = LocalUriHandler.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var actionTarget by remember(item.id) { mutableStateOf<MediaActionTarget?>(null) }
    val tv = LocalTvPresentation.current
    val rating = rememberTitleRating(api, baseUrl, token, profile?.id, item)

    fun cancelStreamRequest() {
        streamRequestVersion += 1
        streamRequestJob?.cancel()
        streamRequestJob = null
        streamsLoading = false
    }

    fun clearPlayerStreamPickerState() {
        playerStreamRequestVersion += 1
        playerStreamRequestJob?.cancel()
        playerStreamRequestJob = null
        playerStreamPicker = null
    }

    fun resetPlaybackForVideoChange(
        saveProgress: Boolean = true,
        keepPlayerVisible: Boolean = false,
    ) {
        if (!keepPlayerVisible) playbackSession.close(saveProgress = saveProgress)
        clearPlayerStreamPickerState()
        cancelStreamRequest()
        streams = null
        streamPageOpen = false
        streamEpisodesOpen = false
        streamsLoading = false
        streamsError = null
        playing = null
        streamVideoId = null
        resumePosition = 0L
        currentAddonId = null
        currentAddonName = null
        externalSubtitles = emptyList()
        externalSubtitlesLoaded = false
        autoResumeAttemptedKey = null
        autoResumeStage = AutoResumeStage.Inactive
        autoFallbackStreams = emptyMap()
        autoRecoveryVideoIds = emptySet()
        autoRecoverySavedSourceVideoIds = emptySet()
    }

    LaunchedEffect(item.id, item.type, addons) {
        (titles?.load(item)?.await() ?: runCatching { api.loadMeta(addons, item.type, item.id) })
            .onSuccess {
                meta = it
                api.completeMeta(addons, item.type, item.id)?.let { completed -> meta = completed }
            }.onFailure { error = it.message }
    }
    // The catalog's artwork is often not the one the details name, so no picture shows until they are known.
    val settled = meta != null || error != null
    // A quick answer lets the whole page fade in at once. During a slow one, what is known so far shows.
    var slow by remember(item.id, item.type) { mutableStateOf(false) }
    LaunchedEffect(item.id, item.type) {
        delay(SLOW_DETAILS_MS)
        slow = meta == null
    }
    val requestedProgress = snapshot?.progress.orEmpty()
        .filter { progress ->
            progress.mediaType == item.type &&
                progress.mediaId == item.id &&
                progress.videoId == effectiveInitialVideoId
        }
        .maxByOrNull(ProgressSummary::updatedAt)
    LaunchedEffect(
        item.id,
        effectiveInitialVideoId,
        requestedProgress?.updatedAt,
        meta?.videos,
        snapshot?.profileId,
    ) {
        if (effectiveInitialVideoId == null || selectedVideo != null) return@LaunchedEffect
        if (
            item.type == "series" &&
            meta?.videos?.none { it.id == effectiveInitialVideoId } == true &&
            requestedProgress == null &&
            snapshot == null
        ) {
            return@LaunchedEffect
        }
        val selection = reconcileRequestedVideo(
            selectedVideo,
            meta?.videos.orEmpty(),
            effectiveInitialVideoId,
            requestedProgress,
        )
        val requestedVideo = selection.video ?: return@LaunchedEffect
        if (selectedVideo?.id == requestedVideo.id) return@LaunchedEffect
        if (selection.shouldResetPlayback) resetPlaybackForVideoChange()
        selectedVideo = requestedVideo
    }
    fun savedPlaybackSourceFor(videoId: String): PlaybackSource? {
        val selected = selectedPlaybackSources[videoId]
        if (selected?.automatic == false) return selected
        return savedPlaybackSourceForVideo(
            snapshot?.progress.orEmpty(),
            item,
            meta?.videos.orEmpty(),
            videoId,
        ) ?: selected
    }

    /** The source the viewer picked for this video, or else the one playing of the same title. */
    fun chosenSourceFor(videoId: String): PlaybackSource? = listOfNotNull(
        savedPlaybackSourceFor(videoId),
        playbackSession.state.request?.takeIf { it.identity.mediaId == item.id }?.source,
    ).firstOrNull { !it.automatic }

    suspend fun loadStreamsForRequest(
        videoId: String,
        requestedAddons: List<InstalledAddonSummary>,
        autoResume: Boolean,
    ): Result<List<StreamSource>> {
        suspend fun load(): List<StreamSource> = api.loadStreams(
            requestedAddons,
            item.type,
            videoId,
            debugLogging = preferences.debugLogging,
        )
        fun Result<List<StreamSource>>.ordered() = map { orderStreams(it, chosenSourceFor(videoId)) }

        return if (autoResume) {
            // The up-next banner prefetches with the same all-addons request the
            // automatic path uses, so its warm result can replace the network hop.
            val prefetched = prefetchedStreams[videoId]
            if (prefetched != null) {
                prefetchedStreams = prefetchedStreams - videoId
                return prefetched.ordered()
            }
            loadStreamsWithRetry(
                load = ::load,
                timeoutMillis = AUTO_RESUME_TIMEOUT_MS,
                timeoutFailure = ::AutoResumeTimeoutException,
            ).ordered()
        } else {
            loadStreamsWithRetry(::load).ordered()
        }
    }

    /** Resolves streams ahead of time so the next episode can start immediately. */
    fun prefetchStreamsFor(video: VideoItem?) {
        val videoId = video?.id.orEmpty()
        if (videoId.isEmpty() || videoId in prefetchedStreamVideoIds) return
        prefetchedStreamVideoIds = prefetchedStreamVideoIds + videoId
        val compatibleAddons = addons.filter { it.enabled && it.supportsResource("stream", item.type, videoId) }
        scope.launch {
            val result = runCatching {
                api.loadStreams(
                    compatibleAddons,
                    item.type,
                    videoId,
                    debugLogging = preferences.debugLogging,
                )
            }
            if (result.isSuccess && result.getOrThrow().isNotEmpty()) {
                prefetchedStreams = prefetchedStreams + (videoId to result)
            }
        }
    }

    fun progressForVideoId(videoId: String): ProgressSummary? {
        val matching = snapshot?.progress.orEmpty().filter {
            it.mediaType == item.type && it.mediaId == item.id
        }
        matching.firstOrNull { it.videoId == videoId }?.let { return it }
        val video = meta?.videos?.firstOrNull { it.id == videoId } ?: return null
        return matching
            .filter { progressMatchesVideo(it, video) }
            .maxByOrNull(ProgressSummary::updatedAt)
    }

    suspend fun loadPlaybackProgressFor(videoId: String): ProgressSummary? {
        if (isLiveType(item.type)) return null
        progressForVideoId(videoId)?.let { return it }
        val activeProfile = profile ?: return null
        return withTimeoutOrNull(TARGET_PROGRESS_TIMEOUT_MS) {
            runCatching {
                api.loadProgress(baseUrl, token, activeProfile.id, videoId)
            }.getOrNull()?.takeIf { it.videoId == videoId }
        }
    }

    fun autoResumeSourceFor(videoId: String): PlaybackSource? {
        val video = meta?.videos?.firstOrNull { it.id == videoId }
        return savedAutoResumeSource(snapshot?.progress.orEmpty(), item, videoId, video)
            ?: savedPlaybackSourceFor(videoId)
    }

    val addonSignature = addons.joinToString("|") { "${it.id}:${it.enabled}:${it.manifestUrl}" }
    fun autoResumeAttemptKey(source: PlaybackSource): String =
        "$addonSignature:${source.addonId}:${source.sourceKey}:${preferences.autoSelectSavedStreams}"

    fun streamAddonChoicesFor(videoId: String): List<StreamAddonChoice> = addons
        .filter { it.enabled && it.supportsResource("stream", item.type, videoId) }
        .map { addon ->
            StreamAddonChoice(
                id = addon.id,
                name = addon.manifest["name"]?.jsonPrimitive?.contentOrNull ?: addon.manifestId,
            )
        }

    fun updatePlayerStreamPicker(picker: PlaybackStreamPickerState) {
        playerStreamPicker = picker
        playbackSession.updateStreamPicker(picker)
    }

    fun loadPlayerStreamChoices(video: VideoItem, addonId: String? = null) {
        playerStreamRequestVersion += 1
        playerStreamRequestJob?.cancel()
        playerStreamRequestJob = null
        val requestVersion = playerStreamRequestVersion
        val attemptId = playbackSession.currentAttemptId
        playbackSession.resolving(attemptId)
        val addonChoices = streamAddonChoicesFor(video.id)
        val effectiveAddonId = effectiveStreamAddonId(addonId, addonChoices)
        val requestedAddons = effectiveAddonId?.let { selectedId ->
            addons.filter { it.enabled && it.id == selectedId }
        } ?: addons.filter { it.enabled && it.supportsResource("stream", item.type, video.id) }
        val picker = (playerStreamPicker ?: PlaybackStreamPickerState(episode = video)).copy(
            episode = video,
            streams = emptyList(),
            addonChoices = addonChoices,
            selectedAddonId = effectiveAddonId,
            loading = true,
            error = null,
        )
        updatePlayerStreamPicker(picker)
        val requestJob = playbackSession.launchStreamLookup {
            val result = loadStreamsForRequest(video.id, requestedAddons, autoResume = false)
            if (requestVersion != playerStreamRequestVersion || !playbackSession.isCurrentAttempt(attemptId)) return@launchStreamLookup
            val updatedPicker = playerStreamPicker ?: return@launchStreamLookup
            val nextPicker = result.fold(
                onSuccess = { choices ->
                    updatedPicker.copy(
                        streams = choices,
                        loading = false,
                        error = if (choices.isEmpty()) "No streams were returned." else null,
                    )
                },
                onFailure = { cause ->
                    updatedPicker.copy(
                        streams = emptyList(),
                        loading = false,
                        error = cause.message ?: "Unable to load streams",
                    )
                },
            )
            updatePlayerStreamPicker(nextPicker)
            playerStreamRequestJob = null
            // With no source from any add-on, the picker has nothing to offer a load that is
            // waiting for one. Closing it shows the error panel, which can skip or retry.
            if (nextPicker.streams.isEmpty() && effectiveAddonId == null &&
                playbackSession.state.transition?.let { it.loadingSessionId == null } == true
            ) {
                playbackSession.closeStreamPicker()
            }
        }
        playerStreamRequestJob = requestJob
        requestJob.start()
    }

    fun openPlayerStreamPicker(
        video: VideoItem,
        movie: Boolean = false,
        resumePositionMs: Long? = null,
        addonId: String? = selectedStreamAddonId,
    ) {
        clearPlayerStreamPickerState()
        val addonChoices = streamAddonChoicesFor(video.id)
        val targetResumePosition = resumePositionMs ?: playbackStartPosition(progressForVideoId(video.id))
        val picker = PlaybackStreamPickerState(
            episode = video,
            movie = movie,
            addonChoices = addonChoices,
            selectedAddonId = effectiveStreamAddonId(addonId, addonChoices),
            resumeFrom = resumePositionLabel(targetResumePosition),
            resumePositionMs = targetResumePosition,
            loading = true,
        )
        playerStreamPicker = picker
        playbackSession.showStreamPicker(picker)
        loadPlayerStreamChoices(video, picker.selectedAddonId)
    }

    fun requestStreams(
        video: VideoItem?,
        autoPlaySavedSource: Boolean = false,
        rankAllAutomaticStreams: Boolean = false,
        addonId: String? = null,
        preferredSource: PlaybackSource? = null,
        streamBackToHome: Boolean? = null,
        videoIdOverride: String? = null,
    ) {
        DiagnosticLogStore.info(
            "streams/request",
            "video=${video?.id ?: videoIdOverride ?: item.id} autoPlay=$autoPlaySavedSource transition=${playbackSession.state.transition != null}",
        )
        val videoId = video?.id ?: videoIdOverride ?: item.id
        val identity = profile?.let { PlaybackIdentity(it.id, item.type, item.id, videoId) }
        playbackAttemptId = playbackSession.beginTransition(
            title = playbackTitle(video?.displayTitle, meta?.name ?: item.name, video?.season, video?.episode),
            mediaName = meta?.name ?: item.name,
            artwork = meta?.background ?: item.background ?: meta?.poster ?: item.poster,
            logo = meta?.logo,
            identity = identity,
        )
        val attemptId = playbackAttemptId
        playbackSession.resolving(attemptId)
        cancelStreamRequest()
        if (!autoPlaySavedSource) {
            streamPageOpen = true
            autoResumeStage = AutoResumeStage.Inactive
            autoFallbackStreams = emptyMap()
        } else {
            streamPageOpen = false
            autoResumeStage = AutoResumeStage.Resolving
            autoFallbackStreams = emptyMap()
        }
        streamBackToHome?.let { streamSelectionReturnsHome = it }
        streamsLoading = true
        if (!autoPlaySavedSource) streamsError = null
        val requestVersion = ++streamRequestVersion
        val transitionRequest = playbackSession.state.transition != null
        streams = null
        streamVideoId = videoId
        if (transitionRequest && !autoPlaySavedSource) {
            streamPageOpen = false
            streamsLoading = false
            val pickerVideo = video ?: meta?.videos?.firstOrNull { it.id == videoId }
                ?: VideoItem(videoId, title = meta?.name ?: item.name)
            openPlayerStreamPicker(pickerVideo, movie = item.type == "movie" || isLiveType(item.type))
            return
        }
        val requestJob = scope.launch(start = CoroutineStart.LAZY) {
            val compatibleAddons = addons.filter { it.enabled && it.supportsResource("stream", item.type, videoId) }
            val requestedAddonId = if (autoPlaySavedSource) null else addonId ?: selectedStreamAddonId
            val effectiveAddonId = requestedAddonId?.takeIf { selectedId ->
                compatibleAddons.size > 1 && compatibleAddons.any { it.id == selectedId }
            }
            val requestedAddons = effectiveAddonId?.let { selectedId -> compatibleAddons.filter { it.id == selectedId } }
                ?: compatibleAddons
            val (result, targetProgress) = coroutineScope {
                val progress = if (autoPlaySavedSource) {
                    async { loadPlaybackProgressFor(videoId) }
                } else {
                    null
                }
                val streams = async {
                    loadStreamsForRequest(
                        videoId,
                        requestedAddons,
                        autoResume = autoPlaySavedSource,
                    )
                }
                streams.await() to progress?.await()
            }
            if (requestVersion != streamRequestVersion || !playbackSession.isCurrentAttempt(attemptId)) return@launch
            val pickerVideo = video
                ?: meta?.videos?.firstOrNull { it.id == videoId }
                ?: VideoItem(videoId, title = meta?.name ?: item.name)
            result
                .onSuccess { choices ->
                    DiagnosticLogStore.info(
                        "streams/result",
                        "video=$videoId count=${choices.size} autoPlay=$autoPlaySavedSource",
                    )
                    streams = choices
                    if (!autoPlaySavedSource) streamsError = null
                    if (autoPlaySavedSource) {
                        val saved = savedPlaybackSourceFor(videoId)
                        val savedChoice = listOfNotNull(
                            preferredSource,
                            saved,
                        ).sortedBy { it.automatic }.firstNotNullOfOrNull { source -> selectResumedStream(choices, source) }
                        val rankedChoices = if (rankAllAutomaticStreams) {
                            rankAutomaticStreams(
                                choices,
                                previousSource = preferredSource,
                                savedSource = saved,
                            )
                        } else {
                            listOfNotNull(savedChoice ?: selectSingleAutoStream(choices))
                        }
                        // Retry may still load a source that failed, when there is nothing else.
                        val choice = rankedChoices.firstOrNull { !playbackSession.sourceFallback.hasFailed(it) }
                            ?: rankedChoices.firstOrNull()
                        if (choice != null) {
                            currentAddonId = choice.addonId
                            currentAddonName = choice.addonName
                            val chosen = listOfNotNull(saved, preferredSource).firstOrNull { !it.automatic }
                            val selectedSource = automaticSource(choice, chosen)
                            selectedPlaybackSources = selectedPlaybackSources + (videoId to selectedSource)
                            autoRecoveryVideoIds = autoRecoveryVideoIds + videoId
                            autoRecoverySavedSourceVideoIds = if (savedChoice != null) {
                                autoRecoverySavedSourceVideoIds + videoId
                            } else {
                                autoRecoverySavedSourceVideoIds - videoId
                            }
                            autoFallbackStreams = autoFallbackStreams + (videoId to choices)
                            if (autoPlaySavedSource) autoResumeAttemptedKey = autoResumeAttemptKey(selectedSource)
                            resumePosition = playbackStartPosition(targetProgress)
                            autoResumeStage = AutoResumeStage.Starting
                            playing = choice.stream
                        } else {
                            streamsError = if (isLiveType(item.type) && choices.isNotEmpty()) {
                                null
                            } else if (choices.isEmpty()) {
                                "No sources were returned. Choose another source below."
                            } else {
                                "Saved source unavailable. Choose another source below."
                            }
                            autoResumeStage = AutoResumeStage.Picker
                            if (transitionRequest) {
                                streamPageOpen = false
                                openPlayerStreamPicker(
                                    pickerVideo,
                                    movie = item.type == "movie" || isLiveType(item.type),
                                    resumePositionMs = playbackStartPosition(targetProgress),
                                    // Recovery searches every add-on, not only the remembered one.
                                    addonId = null,
                                )
                            } else {
                                streamPageOpen = true
                            }
                        }
                    }
                }
                .onFailure { cause ->
                    DiagnosticLogStore.warn(
                        "streams/result",
                        "video=$videoId outcome=failure type=${cause::class.simpleName}",
                    )
                    streamsError = if (autoPlaySavedSource) {
                        when (cause) {
                            is AutoResumeTimeoutException ->
                                "The saved source took too long to respond. Choose another source below."
                            is ServerRequestException ->
                                "The saved source provider could not be reached. Choose another source below."
                            else ->
                                "The saved source could not be loaded. Choose another source below."
                        }
                    } else {
                        cause.message ?: "Unable to load streams"
                    }
                    if (autoPlaySavedSource) {
                        autoResumeStage = AutoResumeStage.Picker
                        if (transitionRequest) {
                            streamPageOpen = false
                            openPlayerStreamPicker(
                                pickerVideo,
                                movie = item.type == "movie" || isLiveType(item.type),
                                resumePositionMs = playbackStartPosition(targetProgress),
                                // Recovery searches every add-on, not only the remembered one.
                                addonId = null,
                            )
                        } else {
                            streamPageOpen = true
                        }
                    }
                }
            if (requestVersion == streamRequestVersion) {
                streamsLoading = false
                streamRequestJob = null
            }
        }
        streamRequestJob = requestJob
        requestJob.start()
    }

    fun selectVideo(
        video: VideoItem?,
        autoPlaySavedSource: Boolean? = null,
        rankAllAutomaticStreams: Boolean = false,
        preferredSource: PlaybackSource? = null,
        streamBackToHome: Boolean? = null,
        resumeExplicitly: Boolean = false,
    ) {
        explicitResume = resumeExplicitly
        val shouldAutoPlay = autoPlaySavedSource ?: (preferredSource != null && preferences.autoSelectSavedStreams)
        DiagnosticLogStore.info(
            "playback/video",
            "select video=${video?.id ?: item.id} autoPlay=$shouldAutoPlay",
        )
        if (streamBackToHome != null) streamSelectionReturnsHome = streamBackToHome
        if (selectedVideo?.id != video?.id) {
            resetPlaybackForVideoChange(
                keepPlayerVisible = true,
            )
        }
        selectedVideo = video
        requestStreams(
            video,
            autoPlaySavedSource = shouldAutoPlay,
            rankAllAutomaticStreams = rankAllAutomaticStreams,
            addonId = if (shouldAutoPlay) null else selectedStreamAddonId,
            preferredSource = preferredSource,
            streamBackToHome = streamBackToHome,
        )
    }

    val watchParty = LocalWatchParty.current
    LaunchedEffect(watchParty?.media?.videoId, meta?.id) {
        val media = watchParty?.media ?: return@LaunchedEffect
        if (watchParty.isGuest && media.mediaId == item.id && meta != null && playbackSession.state.request?.identity?.videoId != media.videoId) {
            val video = meta?.videos?.firstOrNull { it.id == media.videoId }
            selectVideo(video, autoPlaySavedSource = true, rankAllAutomaticStreams = true)
        }
    }
    val playingVideoId = selectedVideo?.id ?: streamVideoId ?: effectiveInitialVideoId ?: item.id
    val streamAddonChoices = remember(addons, item.type, playingVideoId) {
        addons
            .filter { it.enabled && it.supportsResource("stream", item.type, playingVideoId) }
            .map { addon ->
                StreamAddonChoice(
                    id = addon.id,
                    name = addon.manifest["name"]?.jsonPrimitive?.contentOrNull ?: addon.manifestId,
                )
            }
    }
    LaunchedEffect(playingVideoId, streamAddonChoices) {
        if (selectedStreamAddonId == null || streamAddonChoices.none { it.id == selectedStreamAddonId }) {
            selectedStreamAddonId = preferences.lastStreamAddonId?.takeIf { rememberedId ->
                streamAddonChoices.any { it.id == rememberedId }
            }
        }
    }
    LaunchedEffect(playingVideoId, addons, playbackReloadKey) {
        externalSubtitlesLoaded = false
        // Another episode starts without those of the last one.
        if (externalSubtitlesVideo != playingVideoId) externalSubtitles = emptyList()
        externalSubtitlesVideo = playingVideoId
        // Asking again must not take away what is already listed.
        val known = externalSubtitles
        val found = runCatching {
            api.loadSubtitles(addons, item.type, playingVideoId) { externalSubtitles = (it + known).distinctBy(SubtitleItem::url) }
        }.getOrDefault(emptyList())
        // A cancelled lookup must not answer for the one that replaced it.
        ensureActive()
        externalSubtitles = found
        externalSubtitlesLoaded = true
    }
    LaunchedEffect(playingVideoId, profile?.id) {
        val savedPosition = playbackStartPosition(loadPlaybackProgressFor(playingVideoId))
        // Populate the source picker without racing the decision for a selected stream.
        if (playing == null) {
            resumePosition = if (preferences.resumeBehavior == ResumeBehavior.Restart && !explicitResume) 0L else savedPosition
        }
    }
    val savedPlaybackSource = (selectedVideo?.id ?: effectiveInitialVideoId)?.let(::autoResumeSourceFor)
    val currentAutoResumeAttemptKey = savedPlaybackSource?.let(::autoResumeAttemptKey)
    LaunchedEffect(meta?.id, selectedVideo?.id, effectiveInitialVideoId, savedPlaybackSource, addonSignature, preferences.autoSelectSavedStreams, autoResumeRequested) {
        if (watchParty?.isGuest == true && watchParty.media?.mediaId == item.id) return@LaunchedEffect
        if (
            !shouldRunAutomaticStreamResolution(
                openMode = openMode,
                addonsAvailable = addons.isNotEmpty(),
                transitionActive = playbackSession.state.transition != null,
                transitionOwnedByTarget = playbackSession.state.transition?.let { transition ->
                    !transition.resolutionStarted && transition.loadingSessionId == null && transition.identity?.let { identity ->
                        identity.profileId == profile?.id && identity.mediaId == item.id && identity.mediaType == item.type &&
                            (identity.videoId == item.id || identity.videoId == selectedVideo?.id || identity.videoId == effectiveInitialVideoId)
                    } == true
                } == true,
            )
        ) return@LaunchedEffect
        if (item.type == "series" && effectiveInitialVideoId == null && selectedVideo == null) return@LaunchedEffect
        val targetVideoId = selectedVideo?.id ?: effectiveInitialVideoId ?: item.id
        val ownsTargetPlayback = playbackSession.state.request?.identity?.let { identity ->
            identity.mediaId == item.id && identity.videoId == targetVideoId
        } == true
        if (ownsTargetPlayback) return@LaunchedEffect
        if (isLiveType(item.type) && openMode == MediaOpenMode.AutoResume) {
            if (autoResumeAttemptedKey == "live:$targetVideoId") return@LaunchedEffect
            autoResumeAttemptedKey = "live:$targetVideoId"
            requestStreams(null, autoPlaySavedSource = true, streamBackToHome = true, videoIdOverride = targetVideoId)
            return@LaunchedEffect
        }
        if (openMode == MediaOpenMode.Queue) {
            if (preferences.autoSelectNextStreams) {
                if (autoResumeAttemptedKey == "queue:$targetVideoId") return@LaunchedEffect
                autoResumeAttemptedKey = "queue:$targetVideoId"
                requestStreams(
                    selectedVideo,
                    autoPlaySavedSource = true,
                    rankAllAutomaticStreams = true,
                    // The outgoing episode's source, when this is the next episode of the same title.
                    preferredSource = playbackSession.state.request?.takeIf { it.identity.mediaId == item.id }?.source,
                    streamBackToHome = true,
                    videoIdOverride = effectiveInitialVideoId,
                )
            } else {
                requestStreams(
                    selectedVideo,
                    streamBackToHome = true,
                    videoIdOverride = effectiveInitialVideoId,
                )
            }
            return@LaunchedEffect
        }
        if (shouldOpenStreamSelectionImmediately(openMode, preferences.autoSelectSavedStreams, savedPlaybackSource)) {
            requestStreams(
                selectedVideo,
                streamBackToHome = true,
                videoIdOverride = effectiveInitialVideoId,
            )
            return@LaunchedEffect
        }
        if (currentAutoResumeAttemptKey == null || autoResumeAttemptedKey == currentAutoResumeAttemptKey) return@LaunchedEffect
        autoResumeAttemptedKey = currentAutoResumeAttemptKey
        requestStreams(
            selectedVideo,
            autoPlaySavedSource = true,
            streamBackToHome = true,
            videoIdOverride = effectiveInitialVideoId,
        )
    }
    val waitingForSavedPlayback =
        autoResumeStage == AutoResumeStage.Resolving || autoResumeStage == AutoResumeStage.Starting
    LaunchedEffect(
        autoResumeStage,
        playbackSession.state.sessionId,
        playbackSession.state.playback.playing,
        playbackSession.state.playback.loading,
        playbackSession.state.playback.buffering,
        playbackSession.state.playback.videoWidth,
        playbackSession.state.playback.videoHeight,
    ) {
        val playback = playbackSession.state.playback
        val playbackMatchesSelectedStream = playbackRequestMatchesStream(
            request = playbackSession.state.request,
            mediaId = item.id,
            videoId = playingVideoId,
            url = playing?.url,
        )
        if (
            playbackMatchesSelectedStream &&
                !playback.loading &&
                playback.videoWidth > 0 &&
                playback.videoHeight > 0
        ) {
            streamsError = null
            autoRecoverySavedSourceVideoIds = autoRecoverySavedSourceVideoIds - playingVideoId
            // Links can expire, so a source that fails later is replaced from a new lookup.
            autoFallbackStreams = autoFallbackStreams - playingVideoId
            autoResumeStage = AutoResumeStage.Inactive
        }
    }
    fun currentPlaybackSource(): PlaybackSource? =
        currentAddonId?.let { addonId ->
            val automatic = selectedPlaybackSources[playingVideoId]?.automatic == true
            playing?.let { playbackSourceForStream(addonId, it).copy(automatic = automatic) }
        }

    fun currentPlayingSource(): StreamSource? {
        val addonId = currentAddonId ?: return null
        return StreamSource(addonId, currentAddonName ?: return null, playing ?: return null)
    }

    fun selectPlayerStream(source: StreamSource) {
        val picker = playerStreamPicker ?: return
        if (!media.conduit.mobile.account.isPlayableStream(source.stream)) return
        playbackAttemptId = playbackSession.state.transition?.attemptId
        DiagnosticLogStore.info(
            "playback/source",
            "drawer source selected video=${picker.episode.id} addon=${source.addonId}",
        )
        val switchingCurrentSource = playbackSession.state.request?.identity ==
            profile?.let { PlaybackIdentity(it.id, item.type, item.id, picker.episode.id) }
        val previousResumePosition = resumePosition
        val retainedPosition = sourceSwitchStartPosition(
            session = playbackSession.state,
            target = profile?.let { PlaybackIdentity(it.id, item.type, item.id, picker.episode.id) },
            savedPositionMs = if (switchingCurrentSource) previousResumePosition else picker.resumePositionMs,
        )
        // A source that failed is not worth going back to.
        val former = currentPlayingSource()?.takeIf {
            switchingCurrentSource && !playbackSession.sourceFallback.hasFailed(it)
        }
        playbackSession.sourceFallback.restart()
        if (former != null) {
            manualSourceSwitchVideoIds = manualSourceSwitchVideoIds + picker.episode.id
            manualSourceFallbacks = manualSourceFallbacks + (picker.episode.id to (former to currentPlaybackSource()))
        } else {
            manualSourceSwitchVideoIds = manualSourceSwitchVideoIds - picker.episode.id
            manualSourceFallbacks = manualSourceFallbacks - picker.episode.id
        }
        clearPlayerStreamPickerState()
        resetPlaybackForVideoChange(saveProgress = false, keepPlayerVisible = true)
        selectedVideo = picker.episode.takeUnless { picker.movie }
        streamVideoId = picker.episode.id
        currentAddonId = source.addonId
        currentAddonName = source.addonName
        selectedPlaybackSources = selectedPlaybackSources + (
            picker.episode.id to playbackSourceForStream(source.addonId, source.stream)
        )
        autoRecoveryVideoIds = autoRecoveryVideoIds - picker.episode.id
        autoRecoverySavedSourceVideoIds = autoRecoverySavedSourceVideoIds - picker.episode.id
        autoFallbackStreams = autoFallbackStreams - picker.episode.id
        autoResumeStage = AutoResumeStage.Inactive
        playing = source.stream
        resumePosition = retainedPosition
        playbackReloadKey += 1L
        openingPlayback = true
    }

    val orderedVideos = orderedEpisodePickerVideos(
        meta?.videos.orEmpty(),
    )
    val playableVideos = orderedPlayableEpisodes(meta?.videos.orEmpty())
    val nextVideo = selectedVideo?.let { current ->
        playableVideos.firstOrNull { compareEpisodeCoordinates(it, current) > 0 }
    }
    val playerContentTitle = selectedVideo?.let { video ->
        playbackTitle(
            title = video.displayTitle,
            fallback = meta?.name ?: item.name,
            season = video.season,
            episode = video.episode,
        )
    } ?: (meta?.name ?: item.name)
    val activeProfile = profile
    val selectedStream = playing
    val requestIdentity = activeProfile?.let {
        PlaybackIdentity(it.id, item.type, item.id, playingVideoId)
    }
    val sessionCallbacks = requestIdentity?.let { identity ->
        PlaybackSessionCallbacks(
            persist = { _, _ -> },
            persistCheckpoint = { request, state, checkpointIdentity ->
                val existing = snapshot?.progress?.firstOrNull {
                    it.mediaType == request.identity.mediaType &&
                        it.mediaId == request.identity.mediaId &&
                        it.videoId == request.identity.videoId
                }
                resolveProgressState(state, existing)?.let { resolved ->
                    progressOutbox.enqueue(
                        baseUrl = baseUrl,
                        token = token,
                        accountId = accountId,
                        request = request,
                        playback = state.copy(
                            positionMs = resolved.positionMs,
                            durationMs = resolved.durationMs,
                        ),
                        identity = checkpointIdentity,
                        existing = existing,
                        watchedOverride = resolved.watched,
                    )?.let { outcome -> onProgressChanged(outcome.progress) }
                }
            },
            playNext = {
                nextVideo?.let { video ->
                    playbackSession.beginTransition(
                        title = playbackTitle(
                            title = video.displayTitle,
                            fallback = meta?.name ?: item.name,
                            season = video.season,
                            episode = video.episode,
                        ),
                        mediaName = meta?.name ?: item.name,
                        artwork = meta?.background ?: item.background ?: meta?.poster ?: item.poster,
                        logo = meta?.logo,
                    )
                    selectVideo(
                        video = video,
                        autoPlaySavedSource = true,
                        rankAllAutomaticStreams = true,
                        preferredSource = currentPlaybackSource() ?: playbackSession.state.request?.source,
                    )
                }
            },
            prefetchUpNext = {
                prefetchStreamsFor(nextVideo)
            },
            openEpisodes = {},
            openSources = {
                openPlayerStreamPicker(
                    selectedVideo ?: VideoItem(playingVideoId, title = meta?.name ?: item.name),
                    movie = item.type == "movie" || isLiveType(item.type),
                )
            },
            playQueueItem = onPlayQueueItem,
            retryLoad = {
                val pickedByHand = playing != null && playingVideoId !in autoRecoveryVideoIds
                val source = currentPlaybackSource() ?: playbackSession.state.request?.source
                // The same URL would otherwise resume the stalled session instead of loading again.
                playbackReloadKey += 1L
                if (!pickedByHand) {
                    playing = null
                    requestStreams(
                        selectedVideo,
                        autoPlaySavedSource = true,
                        rankAllAutomaticStreams = true,
                        preferredSource = source,
                        videoIdOverride = playingVideoId,
                    )
                }
            },
            manualSourceSwitchFailed = {
                val (fallback, source) = manualSourceFallbacks[playingVideoId] ?: (null to null)
                manualSourceSwitchVideoIds = manualSourceSwitchVideoIds - playingVideoId
                manualSourceFallbacks = manualSourceFallbacks - playingVideoId
                if (fallback != null && source != null) {
                    currentAddonId = fallback.addonId
                    currentAddonName = fallback.addonName
                    selectedPlaybackSources = selectedPlaybackSources + (playingVideoId to source)
                    playing = fallback.stream
                    playbackReloadKey += 1L
                    playbackSession.showNotice("Couldn't switch source")
                }
            },
            selectEpisode = { videoId ->
                orderedVideos.firstOrNull { it.id == videoId }?.let { video ->
                    openPlayerStreamPicker(video)
                }
            },
            closeStreamPicker = ::clearPlayerStreamPickerState,
            backToEpisodes = ::clearPlayerStreamPickerState,
            selectStreamAddon = { addonId ->
                playerStreamPicker?.let { picker ->
                    val currentEffective = effectiveStreamAddonId(picker.selectedAddonId, picker.addonChoices)
                    val nextEffective = effectiveStreamAddonId(addonId, picker.addonChoices)
                    selectedStreamAddonId = addonId
                    onPreferencesChanged(preferences.copy(lastStreamAddonId = addonId))
                    if (currentEffective != nextEffective) {
                        loadPlayerStreamChoices(picker.episode, addonId)
                    }
                }
            },
            retryStreams = {
                playerStreamPicker?.let { picker ->
                    loadPlayerStreamChoices(picker.episode, picker.selectedAddonId)
                }
            },
            selectStream = ::selectPlayerStream,
            autoRecoveryFailed = { message ->
                val failedVideoId = playingVideoId
                val failedProgress = progressForVideoId(failedVideoId)
                val fallback = playbackSession.sourceFallback
                val savedSourceWasUsed = failedVideoId in autoRecoverySavedSourceVideoIds
                val failedSource = currentPlaybackSource() ?: playbackSession.state.request?.source
                val chosen = listOfNotNull(failedSource, savedPlaybackSourceFor(failedVideoId)).firstOrNull { !it.automatic }
                fallback.markFailed(identity, failedSource)
                autoRecoverySavedSourceVideoIds = autoRecoverySavedSourceVideoIds - failedVideoId
                if (fallback.canTry) {
                    val position = sourceSwitchStartPosition(playbackSession.state, identity, resumePosition)
                    val known = autoFallbackStreams[failedVideoId]
                    playbackAttemptId = playbackSession.beginTransition(
                        title = playerContentTitle,
                        mediaName = meta?.name ?: item.name,
                        artwork = meta?.background ?: item.background ?: meta?.poster ?: item.poster,
                        logo = meta?.logo,
                        identity = identity,
                    )
                    val attemptId = playbackAttemptId
                    playbackSession.resolving(attemptId)
                    cancelStreamRequest()
                    selectedPlaybackSources = selectedPlaybackSources - failedVideoId
                    streamsError = null
                    playing = null
                    autoRecoveryVideoIds = autoRecoveryVideoIds + failedVideoId
                    autoResumeStage = AutoResumeStage.Resolving
                    streamRequestJob = scope.launch {
                        val choices = known ?: loadStreamsForRequest(
                            failedVideoId,
                            addons.filter { it.enabled && it.supportsResource("stream", item.type, failedVideoId) },
                            autoResume = false,
                        ).getOrDefault(emptyList())
                        if (!playbackSession.isCurrentAttempt(attemptId)) return@launch
                        val next = fallback.next(choices, failedSource)
                        if (next == null) {
                            openingPlayback = false
                            playbackSession.failLoad(fallback.exhaustedMessage(message))
                            autoResumeStage = AutoResumeStage.Picker
                            return@launch
                        }
                        // Phones and tablets show the try on the loading cover.
                        if (tv != null) playbackSession.showNotice("Source failed. Trying ${sourceLabel(next)}")
                        currentAddonId = next.addonId
                        currentAddonName = next.addonName
                        selectedPlaybackSources = selectedPlaybackSources + (failedVideoId to automaticSource(next, chosen))
                        autoFallbackStreams = autoFallbackStreams + (failedVideoId to choices)
                        autoResumeStage = AutoResumeStage.Starting
                        playing = next.stream
                        resumePosition = position
                        // Two add-ons can offer the same URL, which still needs its own load and time limit.
                        playbackReloadKey += 1L
                        resolvedResumeAttempt = Triple(identity, attemptId, playbackReloadKey)
                    }
                } else {
                    if (playbackSession.state.transition != null || !playbackSession.state.started) {
                        playing = null
                        openingPlayback = false
                    }
                    playbackSession.failLoad(fallback.exhaustedMessage(message))
                    autoResumeStage = AutoResumeStage.Picker
                }
                if (savedSourceWasUsed && failedProgress?.playbackSource != null) {
                    scope.launch {
                        progressOutbox.enqueue(
                            baseUrl = baseUrl,
                            token = token,
                            accountId = accountId,
                            request = PlaybackRequest(
                                identity = PlaybackIdentity(activeProfile.id, failedProgress.mediaType, failedProgress.mediaId, failedProgress.videoId),
                                url = "",
                                title = failedProgress.videoTitle ?: failedProgress.name,
                                mediaName = failedProgress.name,
                                poster = failedProgress.poster,
                                episodeTitle = failedProgress.videoTitle,
                                season = failedProgress.season,
                                episode = failedProgress.episode,
                                source = null,
                            ),
                            playback = PlaybackState(loading = false, positionMs = failedProgress.positionMs, durationMs = failedProgress.durationMs),
                            identity = PlaybackCheckpointIdentity("clear-source:${failedProgress.videoId}", 1),
                            existing = failedProgress,
                            watchedOverride = failedProgress.watched,
                        )?.progress?.let(onProgressChanged)
                    }
                }
            },
            minimized = onBack,
            closed = {
                cancelStreamRequest()
                playing = null
                openingPlayback = false
                autoResumeStage = AutoResumeStage.Inactive
                autoFallbackStreams = emptyMap()
                autoRecoveryVideoIds = emptySet()
                autoRecoverySavedSourceVideoIds = emptySet()
                clearPlayerStreamPickerState()
            },
        )
    }
    LaunchedEffect(
        selectedStream,
        requestIdentity,
        playerContentTitle,
        nextVideo?.id,
        playbackReloadKey,
    ) {
        val sourceStream = selectedStream ?: return@LaunchedEffect
        val torrent = sourceStream.isTorrent
        if (playbackAttemptId != null && !playbackSession.isCurrentAttempt(playbackAttemptId)) return@LaunchedEffect
        val identity = requestIdentity ?: return@LaunchedEffect
        val callbacks = sessionCallbacks ?: return@LaunchedEffect
        val attemptKey = Triple(identity, playbackAttemptId, playbackReloadKey)
        val currentRequest = playbackSession.state.request?.takeIf { it.identity == identity }
        // Reopening the same mounted player must keep its original start argument.
        // Changing that argument would make the iOS bridge load the file again.
        if (currentRequest != null && currentRequest.reloadKey == playbackReloadKey &&
            (if (torrent) currentRequest.source == currentPlaybackSource() else currentRequest.url == sourceStream.url)) {
            resumePosition = currentRequest.startPositionMs
        }
        val retainedPosition = resumePosition.takeIf { currentRequest != null || resolvedResumeAttempt == attemptKey }
        val savedPosition = if (retainedPosition == null) playbackStartPosition(loadPlaybackProgressFor(identity.videoId)) else 0L
        val decision = playbackResumeDecision(
            preferences.resumeBehavior,
            savedPosition,
            explicitPositionMs = savedPosition.takeIf { retainedPosition == null && (explicitResume || watchParty?.isGuest == true) },
            retainedPositionMs = retainedPosition,
        )
        val position = when (decision) {
            is PlaybackResumeDecision.Start -> decision.positionMs
            is PlaybackResumeDecision.Ask -> {
                val answer = CompletableDeferred<Long?>()
                val askedAttemptId = playbackAttemptId
                resumePrompt = decision.positionMs to answer
                playbackSession.setAwaitingViewer(askedAttemptId, true)
                try {
                    answer.await()
                } finally {
                    if (resumePrompt?.second === answer) resumePrompt = null
                    playbackSession.setAwaitingViewer(askedAttemptId, false)
                }
            }
        }
        if (position == null) {
            playing = null
            openingPlayback = false
            autoResumeStage = AutoResumeStage.Inactive
            val outgoing = playbackSession.returnToOutgoing() ?: return@LaunchedEffect
            if (outgoing.identity.mediaType == item.type && outgoing.identity.mediaId == item.id) {
                // Point this screen back at the playing episode, so Next and Sources act on it.
                resetPlaybackForVideoChange(keepPlayerVisible = true)
                selectedVideo = meta?.videos?.firstOrNull { it.id == outgoing.identity.videoId }
                streamVideoId = outgoing.identity.videoId
            } else if (playbackSession.state.presentation == PlaybackPresentation.FullScreen) {
                onReturnToPlayer()
            }
            return@LaunchedEffect
        }
        if (playbackAttemptId != null && !playbackSession.isCurrentAttempt(playbackAttemptId)) return@LaunchedEffect
        resumePosition = position
        resolvedResumeAttempt = attemptKey
        val prior = playbackSession.state.request
        val prepared = if (torrent && prior != null && prior.source == currentPlaybackSource() && prior.reloadKey == playbackReloadKey) {
            prior.p2pRequestId?.let { PreparedP2p(prior.url, it) }
        } else if (torrent) {
            try {
                playbackSession.p2p.prepare(sourceStream, p2pEnvironment)
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: P2pFileSelectionRequired) {
                torrentFiles = sourceStream to cause.files
                openingPlayback = false
                playing = null
                playbackSession.cancelTransition()
                return@LaunchedEffect
            } catch (cause: Throwable) {
                val message = cause.message ?: "Unable to stream this torrent"
                if (identity.videoId in autoRecoveryVideoIds) {
                    callbacks.autoRecoveryFailed(message)
                    return@LaunchedEffect
                }
                val failedSource = currentPlaybackSource()
                streamsError = message
                openingPlayback = false
                playing = null
                playbackSession.sourceFallback.markFailed(identity, failedSource)
                if (playbackSession.state.transition != null) playbackSession.failLoad(message) else streamPageOpen = true
                return@LaunchedEffect
            }
        } else null
        val streamUrl = prepared?.url ?: sourceStream.url ?: return@LaunchedEffect
        if (playbackAttemptId != null && !playbackSession.isCurrentAttempt(playbackAttemptId)) {
            prepared?.let { playbackSession.p2p.release(it.requestId) }
            return@LaunchedEffect
        }
        val requestHeaders = if (torrent) emptyMap() else sourceStream.requestHeaders()
        val mediaName = if (selectedVideo != null) {
            "${meta?.name ?: item.name}  ·  ${selectedVideo?.displayTitle}"
        } else {
            meta?.name ?: item.name
        }
        // Torrents need Conduit's P2P engine and watch parties need its player, so both stay in-app.
        if (preferences.externalPlayer && externalPlayer != null && !torrent && watchParty?.party == null) {
            val launched = externalPlayer(ExternalPlayerRequest(streamUrl, mediaName, requestHeaders, position))
            playing = null
            openingPlayback = false
            autoResumeStage = AutoResumeStage.Inactive
            playbackSession.cancelTransition()
            if (!launched) {
                streamsError = "No installed app can play this source"
                streamPageOpen = true
            }
            return@LaunchedEffect
        }
        val request = PlaybackRequest(
            identity = identity,
            url = streamUrl,
            p2pRequestId = prepared?.requestId,
            requestHeaders = requestHeaders,
            subtitles = (sourceStream.sourceSubtitles(currentAddonName) + externalSubtitles).distinctBy { it.url },
            sourceSubtitles = sourceStream.sourceSubtitles(currentAddonName),
            subtitlesResolved = externalSubtitlesLoaded,
            burnInSubtitles = sourceStream.burnInSubtitles(currentAddonName),
            title = playerContentTitle,
            mediaName = mediaName,
            mediaAliases = meta?.progressAliases().orEmpty(),
            artwork = meta?.background ?: item.background ?: meta?.poster ?: item.poster,
            logo = meta?.logo,
            poster = meta?.poster ?: item.poster,
            episodeTitle = selectedVideo?.displayTitle,
            season = selectedVideo?.season,
            episode = selectedVideo?.episode,
            startPositionMs = resumePosition,
            source = currentPlaybackSource(),
            autoRecoveryAttempt = playingVideoId in autoRecoveryVideoIds,
            manualSourceSwitch = playingVideoId in manualSourceSwitchVideoIds,
            reloadKey = playbackReloadKey,
            hasNextEpisode = nextVideo != null,
            nextEpisodeTitle = nextVideo?.let { "S${it.season ?: 0}E${it.episode ?: 0} · ${it.displayTitle}" },
            nextEpisodeArtwork = nextVideo?.thumbnail ?: meta?.background,
            nextItemQueued = false,
            hasEpisodes = orderedVideos.isNotEmpty(),
            mediaItem = item,
            episodes = orderedVideos,
            metadata = meta,
            streamDescription = sourceStream.description,
        )
        DiagnosticLogStore.info(
            "playback/request",
            "video=${identity.videoId} startMs=${request.startPositionMs} reload=${request.reloadKey} source=${request.source?.addonId ?: "none"} " +
                "filename=${sourceStream.behaviorHints?.filename?.take(300)} fileIdx=${sourceStream.fileIdx} " +
                "streamName=${sourceStream.name?.take(300)} streamTitle=${(sourceStream.title ?: sourceStream.description)?.take(600)}",
        )
        playbackSession.start(request, callbacks, playbackAttemptId)
        openingPlayback = false
    }
    LaunchedEffect(requestIdentity, externalSubtitlesLoaded, externalSubtitles) {
        // Until an add-on answers, a video this screen returned to keeps the subtitles it already has.
        if (externalSubtitlesLoaded || externalSubtitles.isNotEmpty()) requestIdentity?.let {
            playbackSession.addSubtitles(it, externalSubtitles, externalSubtitlesLoaded)
        }
    }
    val playbackOwner = remember { Any() }
    SideEffect {
        if (requestIdentity != null && sessionCallbacks != null) {
            playbackSession.attach(requestIdentity, sessionCallbacks, playbackOwner)
            playbackSession.attachTransition(requestIdentity, sessionCallbacks, playbackOwner)
        }
    }
    DisposableEffect(playbackSession) {
        onDispose { playbackSession.releaseOwner(playbackOwner) }
    }
    fun closeStreamSelection() {
        if (playbackSession.state.transition != null) playbackSession.close()
        cancelStreamRequest()
        streamEpisodesOpen = false
        streamPageOpen = false
        streams = null
        if (streamSelectionReturnsHome) onBack()
    }
    fun cancelAutoResume() {
        if (playbackSession.state.transition != null) playbackSession.close()
        cancelStreamRequest()
        autoResumeStage = AutoResumeStage.Inactive
        autoFallbackStreams = emptyMap()
        autoRecoveryVideoIds = emptySet()
        autoRecoverySavedSourceVideoIds = emptySet()
        onBack()
    }
    fun selectStreamPageAddon(addonId: String?) {
        val currentEffective = effectiveStreamAddonId(selectedStreamAddonId, streamAddonChoices)
        val nextEffective = effectiveStreamAddonId(addonId, streamAddonChoices)
        selectedStreamAddonId = addonId
        onPreferencesChanged(preferences.copy(lastStreamAddonId = addonId))
        if (currentEffective != nextEffective) requestStreams(selectedVideo, addonId = addonId)
    }

    /** Starts playback of a source chosen on the stream selection page. */
    fun selectStreamFromPage(source: StreamSource) {
        if (media.conduit.mobile.account.isPlayableStream(source.stream)) {
            val videoId = selectedVideo?.id ?: streamVideoId ?: item.id
            val switchingCurrentSource = playbackSession.state.request?.identity ==
                profile?.let { PlaybackIdentity(it.id, item.type, item.id, videoId) }
            val previousResumePosition = resumePosition
            val retainedPosition = sourceSwitchStartPosition(
                session = playbackSession.state,
                target = profile?.let { PlaybackIdentity(it.id, item.type, item.id, videoId) },
                savedPositionMs = if (switchingCurrentSource) previousResumePosition else playbackStartPosition(progressForVideoId(videoId)),
            )
            if (playbackSession.state.request != null) {
                playbackAttemptId = playbackSession.beginTransition(
                    title = playbackTitle(
                        title = selectedVideo?.displayTitle,
                        fallback = meta?.name ?: item.name,
                        season = selectedVideo?.season,
                        episode = selectedVideo?.episode,
                    ),
                    mediaName = meta?.name ?: item.name,
                    artwork = meta?.background ?: item.background ?: meta?.poster ?: item.poster,
                    logo = meta?.logo,
                    identity = profile?.let { PlaybackIdentity(it.id, item.type, item.id, videoId) },
                )
            }
            currentAddonId = source.addonId
            currentAddonName = source.addonName
            val selectedSource = playbackSourceForStream(source.addonId, source.stream)
            selectedPlaybackSources = selectedPlaybackSources + (videoId to selectedSource)
            autoRecoveryVideoIds = autoRecoveryVideoIds - videoId
            autoRecoverySavedSourceVideoIds = autoRecoverySavedSourceVideoIds - videoId
            playbackSession.sourceFallback.restart()
            if (videoId == effectiveInitialVideoId) autoResumeAttemptedKey = autoResumeAttemptKey(selectedSource)
            streamPageOpen = false
            // The sources stay loaded, so another one can be picked if this one fails.
            streamsError = null
            openingPlayback = true
            playing = source.stream
            resumePosition = retainedPosition
            playbackReloadKey += 1L
        }
    }
    torrentFiles?.let { (source, files) ->
        ConduitDialog("Select a torrent file", onDismiss = { torrentFiles = null }) {
            LazyColumn {
                items(files) { file ->
                    DialogChoice(file.name, selected = false) {
                        torrentFiles = null
                        playing = source.copy(fileIdx = JsonPrimitive(file.index))
                        openingPlayback = true
                        playbackReloadKey += 1L
                    }
                }
            }
        }
    }
    val ownsPlayback = requestIdentity != null && playbackSession.state.request?.identity == requestIdentity
    val interactiveBackAvailable = !waitingForSavedPlayback &&
        !openingPlayback &&
        onInteractiveBack != null

    // Runs only while the full-screen player does not cover this screen.
    fun performNativeBack() {
        when {
            streamEpisodesOpen -> {
                interactiveBackRestore = { streamEpisodesOpen = true }
                streamEpisodesOpen = false
            }
            streamPageOpen -> {
                val previousStreams = streams
                val previousLoading = streamsLoading
                val previousError = streamsError
                val previousVideoId = streamVideoId
                interactiveBackRestore = {
                    streamPageOpen = true
                    streams = previousStreams
                    streamsLoading = previousLoading
                    streamsError = previousError
                    streamVideoId = previousVideoId
                }
                closeStreamSelection()
            }
            waitingForSavedPlayback -> cancelAutoResume()
            else -> {
                interactiveBackRestore = onBackCancelled
                if (interactiveBackAvailable) requireNotNull(onInteractiveBack).invoke() else onBack()
            }
        }
    }
    fun cancelNativeBack() {
        interactiveBackRestore?.invoke()
        interactiveBackRestore = null
    }
    val openingStatus = if (openingPlayback && playbackSession.torrentLoading) {
        torrentLoadStatus(playbackSession.p2p.status)
    } else {
        "Starting playback…"
    }
    PlayerOrientationLock(
        active = waitingForSavedPlayback ||
            (playing != null && !ownsPlayback) ||
            (ownsPlayback && playbackSession.state.presentation == PlaybackPresentation.FullScreen),
    )
    PlatformBackHandler(
        // A lambda, because equal function references would keep the first one and its old values.
        onBack = { performNativeBack() },
        onBackCancelled = ::cancelNativeBack,
        interactiveBack = interactiveBackAvailable,
    )
    val details = meta
    val actionItem = details?.asCatalogItem() ?: item
    val detailSeasons = details?.videos.orEmpty()
        .mapNotNull(VideoItem::season)
        .distinct()
        .sortedWith(compareBy<Int> { if (it == 0) Int.MAX_VALUE else it })
    val globalPlayTarget = detailsPlayTarget(
        actionItem,
        snapshot?.progress.orEmpty(),
        details?.videos.orEmpty(),
        details?.defaultVideoId,
    )
    val playTarget = selectedVideo?.let { video ->
        val selectedProgress = progressForVideo(snapshot?.progress.orEmpty(), actionItem, video)
        DetailsPlayTarget(video, detailsPlayLabel(actionItem, selectedProgress, video))
    } ?: globalPlayTarget
    LaunchedEffect(details?.id, playTarget.video?.season, detailSeasons, snapshot?.profileId) {
        val targetSeason = playTarget.video?.season?.takeIf(detailSeasons::contains)
            ?: detailSeasons.firstOrNull()
        if (
            selectedSeason == null ||
            (snapshot != null && !detailsSeasonManuallySelected && selectedSeason != targetSeason)
        ) {
            selectedSeason = targetSeason
        }
    }
    val saved = snapshot?.library.orEmpty().any { it.type == actionItem.type && it.id == actionItem.id }
    resumePrompt?.let { (position, answer) ->
        PlaybackResumeDialog(
            positionMs = position,
            onResume = { answer.complete(position) },
            onRestart = { answer.complete(0L) },
            onDismiss = { answer.complete(null) },
            title = ResumeTitle(
                name = meta?.name ?: item.name,
                video = selectedVideo,
                durationMs = progressForVideoId(playingVideoId)?.durationMs ?: 0L,
                artwork = listOfNotNull(selectedVideo?.thumbnail, meta?.background ?: item.background, meta?.poster ?: item.poster),
            ),
        )
    }
    val pageArtwork = if (settled) meta?.background ?: item.background ?: meta?.poster ?: item.poster else null
    if (tv != null) {
        tv.Details(
            TvDetailsModel(
                item = actionItem,
                artwork = pageArtwork,
                meta = details,
                error = error,
                snapshot = snapshot,
                saved = saved,
                playLabel = playTarget.label,
                playVideoId = playTarget.video?.id,
                onPlay = {
                    selectVideo(
                        playTarget.video,
                        autoPlaySavedSource = false,
                        resumeExplicitly = playbackStartPosition(progressForVideoId(playTarget.video?.id ?: item.id)) > 0L,
                    )
                },
                seasons = detailSeasons,
                selectedSeason = selectedSeason,
                onSelectSeason = { season ->
                    detailsSeasonManuallySelected = true
                    selectedSeason = season
                },
                onSelectEpisode = { video ->
                    selectVideo(
                        video,
                        preferredSource = savedPlaybackSourceFor(video.id) ?: currentPlaybackSource(),
                        streamBackToHome = false,
                    )
                },
                streams = if (streamPageOpen) {
                    TvStreamsModel(
                        episode = selectedVideo,
                        streams = streams.orEmpty(),
                        addonChoices = streamAddonChoices,
                        selectedAddonId = selectedStreamAddonId,
                        resumeFrom = resumePositionLabel(resumePosition),
                        loading = streamsLoading,
                        error = streamsError,
                        lastSource = playingVideoId.let { selectedPlaybackSources[it] ?: progressForVideoId(it)?.playbackSource },
                        onSelectAddon = ::selectStreamPageAddon,
                        onRetry = { requestStreams(selectedVideo, addonId = selectedStreamAddonId) },
                        onSelect = ::selectStreamFromPage,
                    )
                } else {
                    null
                },
                openingStatus = when {
                    waitingForSavedPlayback -> "Finding source…"
                    openingPlayback -> openingStatus
                    else -> null
                },
                rating = rating,
                onMutation = onMutation,
                onBrowse = onBrowse,
                onBack = ::performNativeBack,
            ),
        )
        return
    }
    val steps = rememberScreenTransition(
        when {
            waitingForSavedPlayback || openingPlayback -> "opening"
            streamPageOpen -> "streams"
            else -> "details"
        },
    ) { from, to ->
        when {
            from == "details" && to == "streams" -> ScreenMotion.Push
            from == "streams" && to == "details" -> ScreenMotion.Pop
            else -> ScreenMotion.Fade
        }
    }
    if (waitingForSavedPlayback || openingPlayback) {
        Box(Modifier.fillMaxSize().moveBetween(steps)) {
            PlayerOpeningOverlay(
                artwork = pageArtwork,
                logo = meta?.logo,
                title = meta?.name ?: item.name,
                status = if (waitingForSavedPlayback) "Finding source…" else openingStatus,
                modifier = Modifier.fillMaxSize(),
                sourceTry = playbackSession.sourceFallback.tryFor(requestIdentity),
            )
            IconButton(
                onClick = if (waitingForSavedPlayback) {
                    ::cancelAutoResume
                } else {
                    { openingPlayback = false; onBack() }
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    // Same center as the pinned header's back arrow, so it doesn't hop when the header pins.
                    .padding(start = 6.dp, top = 5.dp)
                    .drawBehind { drawCircle(Color.Black.copy(alpha = .58f), radius = 20.dp.toPx()) },
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
            }
        }
        return
    }
    if (streamPageOpen) {
        val closeStreamPage = { closeStreamSelection() }
        Box(Modifier.fillMaxSize().moveBetween(steps)) {
            StreamSelectionScreen(
                videoId = selectedVideo?.id ?: streamVideoId ?: item.id,
                mediaId = item.id,
                onDownload = profileDownloads?.let { saved ->
                    { source ->
                        askForNotifications()
                        saved.download(source, item, meta, selectedVideo, selectedVideo?.id ?: streamVideoId ?: item.id, addons, api)
                    }
                },
                title = meta?.name ?: item.name,
                artwork = pageArtwork,
                episode = selectedVideo,
                streams = streams.orEmpty(),
                addonChoices = streamAddonChoices,
                selectedAddonId = selectedStreamAddonId,
                resumeFrom = resumePositionLabel(resumePosition),
                loading = streamsLoading,
                error = streamsError,
                onSelectAddon = ::selectStreamPageAddon,
                onRetry = { requestStreams(selectedVideo, addonId = selectedStreamAddonId) },
                onSelect = ::selectStreamFromPage,
            )
            MobileBackButton(
                onClick = {
                    if (streamEpisodesOpen) streamEpisodesOpen = false else closeStreamPage()
                },
                modifier = Modifier.align(Alignment.TopStart),
                background = MaterialTheme.colorScheme.background.copy(alpha = .96f),
                safeArea = true,
            )
            if (orderedVideos.isNotEmpty()) {
                IconButton(
                    onClick = { streamEpisodesOpen = true },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(12.dp)
                        .background(MaterialTheme.colorScheme.background.copy(alpha = .96f), CircleShape),
                ) {
                    Icon(Icons.Rounded.VideoLibrary, contentDescription = "Episodes")
                }
            }
            if (streamEpisodesOpen) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    PlayerEpisodeDrawer(
                        videos = orderedVideos,
                        current = selectedVideo,
                        snapshot = snapshot,
                        actionItem = item,
                        onMutation = onMutation,
                        fullscreen = maxWidth < 600.dp,
                        onDismiss = { streamEpisodesOpen = false },
                        onSelect = { video ->
                            streamEpisodesOpen = false
                            selectVideo(
                                video,
                                autoPlaySavedSource = false,
                                streamBackToHome = false,
                            )
                        },
                    )
                }
            }
        }
        return
    }

    val heroPullDp = with(LocalDensity.current) { heroPull.floatValue.toDp() }
    val heroScale = 1f + (heroPull.floatValue / maxHeroPullPx) * HeroMotion.expansionScale
    val heroHeight = HeroHeight
    val pageAlpha by animateFloatAsState(if (settled || slow) 1f else 0f, fadeSpec(), label = "title-page")
    val detailsAlpha by animateFloatAsState(if (details != null) 1f else 0f, fadeSpec(), label = "title-details")
    val titleLogo = details?.logo?.takeIf(String::isNotBlank)
    var titleLogoAnalysis by remember(titleLogo) { mutableStateOf<LogoAnalysis?>(null) }
    var titleLogoState by remember(titleLogo) { mutableStateOf(TitleLogoState.Loading) }
    val logoExpected = titleLogo != null && titleLogoState != TitleLogoState.Failed
    val titleLogoFilter = if (titleLogoAnalysis?.dark == true) ColorFilter.tint(Color.White) else null
    val detailHeaderCollapseOffset = with(LocalDensity.current) { (heroHeight - 72.dp).roundToPx() }
    val detailHeaderCollapsed by remember(detailsListState, detailHeaderCollapseOffset) {
        derivedStateOf {
            detailsListState.firstVisibleItemIndex > 0 ||
                detailsListState.firstVisibleItemScrollOffset >= detailHeaderCollapseOffset
        }
    }
    // The in-list season tabs are item 3 (hero, body, spacer, tabs); pin a copy once they pass under the bar.
    val seasonPinThresholdPx = with(LocalDensity.current) { (WindowInsets.statusBars.getTop(this).toDp() + 58.dp).roundToPx() }
    val seasonTabsPinned by remember(detailsListState, seasonPinThresholdPx) {
        derivedStateOf {
            val tabs = detailsListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "season-chips" }
            if (tabs != null) tabs.offset < seasonPinThresholdPx else detailsListState.firstVisibleItemIndex > 3
        }
    }
    // Blank room below a season that does not fill the screen, so the tabs stay where they were tapped.
    var seasonRoom by remember { mutableIntStateOf(0) }
    LaunchedEffect(detailsListState) {
        snapshotFlow { detailsListState.layoutInfo }.collect { layout ->
            if (seasonRoom == 0) return@collect
            // Only what is on the screen stays, so it is gone once the viewer scrolls up.
            val room = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.key == "season-room" }
            val visible = if (room == null) 0 else layout.viewportEndOffset - layout.afterContentPadding - room.offset
            seasonRoom = visible.coerceIn(0, seasonRoom)
        }
    }
    // How far the episodes still have to slide: 1 from the right for a later season, -1 from the left for an earlier one.
    var seasonShift by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(selectedSeason) {
        if (seasonShift != 0f) animate(seasonShift, 0f, animationSpec = tween(FadeMillis)) { value, _ -> seasonShift = value }
    }
    val selectSeason: (Int) -> Unit = { season ->
        detailsSeasonManuallySelected = true
        if (season != selectedSeason) {
            if (!reducedMotion) seasonShift = if (detailSeasons.indexOf(season) > detailSeasons.indexOf(selectedSeason)) 1f else -1f
            selectedSeason = season
            seasonRoom = detailsListState.layoutInfo.viewportSize.height
            // Below pinned tabs a season starts at its first episode.
            if (seasonTabsPinned) detailsListState.requestScrollToItem(3, 1 - seasonPinThresholdPx)
        }
    }
    val imdbId = listOfNotNull(details?.id, item.id).firstOrNull { id ->
        id.length > 2 && id.startsWith("tt") && id.drop(2).all(Char::isDigit)
    }
    val metadataFacts = listOfNotNull(
        (details?.releaseInfo ?: details?.released?.take(4))?.let(::detailYears),
        details?.runtime?.let(::compactRuntime),
        details?.contentRating,
    ).map(String::trim).filter(String::isNotBlank)
    Box(Modifier.fillMaxSize().moveBetween(steps)) {
        LazyColumn(
            state = detailsListState,
            modifier = Modifier.fillMaxSize().nestedScroll(heroPullConnection),
            overscrollEffect = null,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
        item {
            Box(Modifier.fillMaxWidth().height(heroHeight + 48.dp + heroPullDp)) {
                Box(Modifier.fillMaxWidth().height(heroHeight + heroPullDp).clipToBounds()) {
                    FadingArtwork(
                        url = pageArtwork,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = heroScale
                            scaleY = heroScale
                            translationY = -heroPull.floatValue * HeroMotion.upwardTranslation
                        },
                    )
                    // Keep the artwork bright and fade into the page only behind the title and meta. A short
                    // static scrim at the very top keeps the status bar and back button legible on bright art.
                    val heroBackground = MaterialTheme.colorScheme.background
                    if (slow && !settled) LoadingIndicator(Modifier.align(Alignment.Center))
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.6f), .18f to Color.Black.copy(.35f), .32f to Color.Transparent, .70f to Color.Transparent, .89f to heroBackground.copy(alpha = .5f), 1f to heroBackground)))
                }
                // Logo (or title) and facts share one bottom-aligned column, so their gap is fixed rather than
                // set by the logo's box. Centered under a logo, as in Infuse and Plex.
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = PageGutter, end = PageGutter, bottom = 8.dp)
                        .graphicsLayer { alpha = pageAlpha },
                    horizontalAlignment = if (logoExpected) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                // The name stands in for a logo that is slow or missing, but does not flash before a quick one.
                val logoAlpha = remember(titleLogo) { Animatable(if (titleLogoState == TitleLogoState.Shown) 1f else 0f) }
                val logoFade = fadeSpec<Float>()
                LaunchedEffect(titleLogo, titleLogoState) {
                    if (titleLogoState == TitleLogoState.Ready) {
                        logoAlpha.animateTo(1f, logoFade)
                        titleLogoState = TitleLogoState.Shown
                    }
                }
                Box(Modifier.fillMaxWidth()) {
                if (!logoExpected || slow && titleLogoState != TitleLogoState.Shown) {
                    Text(
                        details?.name ?: item.name,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomStart).graphicsLayer { alpha = 1f - logoAlpha.value }.clickable {
                            onBrowse(MobileBrowseTarget.Search(details?.name ?: item.name))
                        },
                    )
                }
                if (logoExpected) {
                    AsyncImage(
                        model = rememberLogoRequest(titleLogo),
                        contentDescription = details.name,
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.BottomCenter,
                        colorFilter = titleLogoFilter,
                        onSuccess = {
                            if (titleLogoState != TitleLogoState.Loading) return@AsyncImage
                            titleLogoAnalysis = runCatching { it.analyzeLogo() }.getOrNull()
                            val instant = !slow && it.result.dataSource == coil3.decode.DataSource.MEMORY_CACHE
                            titleLogoState = if (instant) TitleLogoState.Shown else TitleLogoState.Ready
                        },
                        onError = { titleLogoState = TitleLogoState.Failed },
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .graphicsLayer { alpha = if (titleLogoState == TitleLogoState.Shown) 1f else logoAlpha.value }
                            .logoBox(titleLogoAnalysis, .62f, 96.dp, wideWidthFraction = .74f),
                    )
                }
                }
                // Facts on one line, genres on a quieter second line right under them.
                Column(
                    // Room for both lines, so the name does not move up when they arrive.
                    Modifier.heightIn(min = if (settled) 0.dp else 46.dp).graphicsLayer { alpha = detailsAlpha },
                    horizontalAlignment = if (logoExpected) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                TitleFactsRow(
                    facts = metadataFacts,
                    rating = details?.imdbRating?.trim()?.takeIf(String::isNotBlank),
                    onRatingClick = imdbId?.let { id -> { uriHandler.openUri("https://www.imdb.com/title/$id/") } },
                )
                // Genres live in one place for every title: a quiet, tappable line under the facts.
                details?.genres?.map(String::trim)?.filter(String::isNotBlank)?.distinct()?.takeIf { it.isNotEmpty() }?.let { genres ->
                    CommaSeparatedLinks(
                        genres,
                        onClick = { genre -> onBrowse(MobileBrowseTarget.Discover(DiscoverSelection(type = details.type, genre = genre))) },
                        // A tier below the facts line: tertiary gray.
                        color = TertiaryText,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        // Middots, like the facts line above.
                        separator = " ·",
                        horizontalArrangement = if (titleLogo != null) Arrangement.Center else Arrangement.Start,
                    )
                }
                }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = PageGutter).graphicsLayer { alpha = pageAlpha }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = {
                        selectVideo(
                            playTarget.video,
                            autoPlaySavedSource = false,
                            resumeExplicitly = playbackStartPosition(progressForVideoId(playTarget.video?.id ?: item.id)) > 0L,
                        )
                    },
                    // The most air sits above Play (about 24dp from genres), so it starts the actions block.
                    modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(PrimaryButtonHeight),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    // The arrow glyph carries ~3dp more empty space on its left; the offset centers the group optically.
                    Row(Modifier.offset(x = (-3).dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(playTarget.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                }
                val movieProgress = snapshot?.progress.orEmpty().firstOrNull { it.videoId == actionItem.id }
                val trailerId = details?.trailerStreams?.firstNotNullOfOrNull {
                    it.youtubeId?.trim()?.takeIf(String::isNotBlank)
                } ?: details?.trailers?.firstNotNullOfOrNull {
                    it.source?.trim()?.takeIf(String::isNotBlank)
                }
                // Secondary actions share one row under Play, without boxes of their own, so up to four fit on a phone.
                // Play stays the only filled button.
                Row(Modifier.fillMaxWidth()) {
                    DetailAction(
                        label = if (saved) "Saved" else "Library",
                        icon = if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        actionDescription = if (saved) "Remove from library" else "Add to library",
                        active = saved,
                        onClick = { scope.launch { onMutation(ProfileMutation.SetLibrary(actionItem, !saved, details?.runtime)) } },
                    )
                    if (actionItem.type == "movie") {
                        val watched = movieProgress?.watched == true
                        DetailAction(
                            // Like "Library"/"Saved": the inactive label names the action, the active one the state.
                            label = if (watched) "Watched" else "Mark watched",
                            icon = if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline,
                            actionDescription = if (watched) "Mark as unwatched" else "Mark as watched",
                            active = watched,
                            onClick = { scope.launch { onMutation(ProfileMutation.SetWatched(actionItem, movieProgress, watched = !watched)) } },
                        )
                    }
                    val trailerSlot = trailerId?.takeIf { id -> id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' } }
                    trailerSlot?.let { id ->
                        DetailAction(
                            label = "Trailer",
                            icon = Icons.Rounded.PlayCircleOutline,
                            actionDescription = "Watch trailer",
                            active = false,
                            onClick = { uriHandler.openUri("https://www.youtube.com/watch?v=$id") },
                        )
                    }
                    if (rating.offered) {
                        val rated = rating.saved.rating != null
                        DetailAction(
                            label = rating.label,
                            icon = if (rated) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            actionDescription = rating.description,
                            active = rated,
                            onClick = rating::show,
                        )
                    }
                }
                details?.description?.let(::tidyTruncatedText)?.takeIf(String::isNotBlank)?.let { synopsis ->
                    // Long synopses stop at four lines with a "More" link that expands in place.
                    // Saved, or the page moves when it scrolls back here and the link comes a frame later.
                    var expanded by rememberSaveable(synopsis) { mutableStateOf(false) }
                    var overflows by rememberSaveable(synopsis) { mutableStateOf(false) }
                    Column(Modifier.graphicsLayer { alpha = detailsAlpha }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            synopsis,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .86f),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                            maxLines = if (expanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow || it.isLineEllipsized(it.lineCount - 1) },
                        )
                        if (overflows && !expanded) Text(
                            "More",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Show full synopsis") { expanded = true }.padding(vertical = 6.dp),
                        )
                    }
                }
                // One label/value table for genres, credits, and country, with even row spacing.
                val hasEpisodes = !details?.videos.isNullOrEmpty()
                // Series keep credits below the episode list so seasons stay within the first screen.
                if (!hasEpisodes) Box(Modifier.padding(top = 4.dp).graphicsLayer { alpha = detailsAlpha }) { CreditRows(details, onBrowse) }

            }
        }
        details?.videos?.takeIf { it.isNotEmpty() }?.let { videos ->
            val seasons = detailSeasons
            item(key = "season-selector-spacing") {
                Spacer(Modifier.height(16.dp))
            }
            item(key = "season-chips") {
                Column(Modifier.graphicsLayer { alpha = detailsAlpha }) {
                    LaunchedEffect(selectedSeason, seasons) { seasons.indexOf(selectedSeason).takeIf { it >= 0 }?.let { if (reducedMotion) detailsSeasonListState.scrollToItem(it) else detailsSeasonListState.animateScrollToItem(it) } }
                    LazyRow(state = detailsSeasonListState, contentPadding = PaddingValues(horizontal = PageGutter), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(seasons) { season ->
                            WatchableSeasonChip(
                                selected = selectedSeason == season,
                                label = if (season == 0) "Specials" else "Season $season",
                                onClick = { selectSeason(season) },
                                onLongClick = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    actionTarget = MediaActionTarget(
                                        actionItem,
                                        MediaActionContext.Season,
                                        season = season,
                                        videos = videos,
                                    )
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            val seasonVideos = videos
                .filter { it.season == selectedSeason }
                .sortedWith(compareBy<VideoItem> { it.episode ?: 0 })
            items(seasonVideos, key = VideoItem::id) { video ->
                val progress = progressForVideo(snapshot?.progress.orEmpty(), actionItem, video)
                val watchState = episodeWatchState(progress)
                val percent = episodeProgressFraction(progress)
                val showProgress = watchState == EpisodeWatchState.Watched || percent > 0f
                val namedTitle = video.title?.takeIf(String::isNotBlank)
                    ?: video.name?.takeIf(String::isNotBlank)
                val episodeTitle =
                    if (namedTitle != null && video.episode != null) "${video.episode}. $namedTitle"
                    else video.displayTitle
                Column(
                    // The last season's episodes stay a moment longer, to fade and slide out ahead of the new ones.
                    Modifier.animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = fadeSpec(150))
                        .graphicsLayer {
                            val leaving = video.season != selectedSeason
                            translationX = (if (leaving) seasonShift - sign(seasonShift) else seasonShift) * size.width / 5
                            alpha = if (leaving) detailsAlpha else detailsAlpha * (1f - abs(seasonShift))
                        }
                        .fillMaxWidth().padding(start = PageGutter, end = PageGutter, top = 6.dp, bottom = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().combinedClickable(
                            onClickLabel = "Play ${video.displayTitle}",
                            onLongClickLabel = "More actions for ${video.displayTitle}",
                            onClick = {
                                selectVideo(
                                    video,
                                    preferredSource = savedPlaybackSourceFor(video.id)
                                        ?: currentPlaybackSource(),
                                    streamBackToHome = false,
                                )
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                actionTarget = MediaActionTarget(actionItem, MediaActionContext.Episode, progress, video, videos = videos)
                            },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .width(112.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, ArtworkEdge, RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                        ) {
                            // The icon tile sits underneath, so a missing or failed still never leaves a blank box.
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Movie, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .45f), modifier = Modifier.size(24.dp))
                            }
                            if (!video.thumbnail.isNullOrBlank()) {
                                AsyncImage(
                                    video.thumbnail,
                                    null,
                                    Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }

                            if (watchState == EpisodeWatchState.Watched) {
                                // White like the movie's Watched state; the dark disc keeps it legible on bright stills.
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    null,
                                    tint = Color.White,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).background(Color.Black.copy(alpha = .45f), CircleShape),
                                )
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            // A short gray line ("E3 · Apr 13, 2025") above the name, so the title starts flush.
                            val meta = listOfNotNull(
                                video.episode?.takeIf { namedTitle != null }?.let { "E$it" },
                                video.released?.let { episodeReleaseDateLabel(it) ?: it },
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) Text(
                                meta,
                                color = TertiaryText,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            )
                            Text(
                                namedTitle ?: episodeTitle,
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            (video.overview ?: video.description)?.let(::tidyTruncatedText)?.takeIf(String::isNotBlank)?.let {
                                TidyEllipsisText(
                                    it,
                                    maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                    if (showProgress) {
                        Spacer(Modifier.height(8.dp))
                        ConduitProgress(
                            {
                                if (watchState == EpisodeWatchState.Watched) 1f
                                else percent
                            },
                            height = 3.dp,
                            trackAlpha = .14f,
                        )
                    }
                }
            }
        }
        if (!details?.videos.isNullOrEmpty()) item(key = "series-credits") {
            Column(Modifier.padding(start = PageGutter, end = PageGutter, top = 20.dp)) { CreditRows(details, onBrowse) }
        }
        if (seasonRoom > 0) item(key = "season-room") {
            Spacer(Modifier.height(with(LocalDensity.current) { seasonRoom.toDp() }))
        }
        }
        if (detailHeaderCollapsed) {
            // A short static fade under the bar so rows (and season tabs) recede instead of being sliced.
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                        }
                        Box(Modifier.weight(1f).height(42.dp), contentAlignment = Alignment.Center) {
                            if (titleLogo != null) {
                                AsyncImage(
                                    model = rememberLogoRequest(titleLogo),
                                    contentDescription = details.name,
                                    contentScale = ContentScale.Fit,
                                    colorFilter = titleLogoFilter,
                                    // Same visible-ink rule as the hero logo: lettering up to 22dp tall and half the width.
                                    modifier = Modifier.logoBox(titleLogoAnalysis, .5f, 22.dp),
                                )
                            } else {
                                Text(
                                    details?.name ?: item.name,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = {
                            scope.launch { onMutation(ProfileMutation.SetLibrary(actionItem, !saved, details?.runtime)) }
                        }) {
                            Icon(
                                if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                if (saved) "Remove from library" else "Add to library",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                // Once the in-list season tabs scroll under the bar, a pinned copy keeps the season in view.
                val tabsPinned = seasonTabsPinned && detailSeasons.size > 1
                if (tabsPinned) {
                    val selectedSeasonIndex = detailSeasons.indexOf(selectedSeason).coerceAtLeast(0)
                    val pinnedSeasonState = rememberLazyListState(selectedSeasonIndex)
                    LaunchedEffect(selectedSeasonIndex) {
                        if (reducedMotion) pinnedSeasonState.scrollToItem(selectedSeasonIndex) else pinnedSeasonState.animateScrollToItem(selectedSeasonIndex)
                    }
                    LazyRow(
                        state = pinnedSeasonState,
                        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(bottom = 4.dp),
                        contentPadding = PaddingValues(horizontal = PageGutter),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(detailSeasons) { season ->
                            WatchableSeasonChip(
                                selected = selectedSeason == season,
                                label = if (season == 0) "Specials" else "Season $season",
                                onClick = { selectSeason(season) },
                                onLongClick = {},
                            )
                        }
                    }
                }
                val fadeColor = MaterialTheme.colorScheme.background
                // Below the tabs it ends above a season's first episode.
                Box(Modifier.fillMaxWidth().height(if (tabsPinned) 12.dp else 24.dp).background(Brush.verticalGradient(0f to fadeColor, .5f to fadeColor, .75f to fadeColor.copy(alpha = .5f), 1f to Color.Transparent)))
            }
        } else {
            MobileBackButton(
                onClick = onBack,
                modifier = Modifier.align(Alignment.TopStart),
                background = Color.Black.copy(alpha = .55f),
                tint = Color.White,
                safeArea = true,
            )
        }
        BottomGestureFade(Modifier.align(Alignment.BottomCenter))
    }
    MediaActionSheet(
        target = actionTarget,
        snapshot = snapshot,
        onDismiss = { actionTarget = null },
        onPlay = { target ->
            selectVideo(
                target.video,
                preferredSource = target.video?.let { savedPlaybackSourceFor(it.id) }
                    ?: currentPlaybackSource(),
                streamBackToHome = false,
            )
        },
        onDetails = {},
        onMutation = onMutation,
    )
}

@Composable
internal fun PlayerOpeningOverlay(
    artwork: String?,
    logo: String?,
    /** Null leaves the logo and title out. */
    title: String?,
    status: String? = null,
    modifier: Modifier = Modifier,
    sourceTry: SourceTry? = null,
) {
    Box(modifier.background(Color.Black)) {
        FadingArtwork(artwork, null, Modifier.fillMaxSize())
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .64f)))
        val indicator = logo?.takeIf(String::isNotBlank) ?: artwork
        if (title != null && indicator != null) {
            AsyncImage(
                model = indicator,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(.28f)
                    .heightIn(max = 100.dp),
            )
        } else if (title != null) {
            Text(
                title,
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center),
            )
        }
        if (sourceTry != null) {
            SourceTryStatus(sourceTry, status, Modifier.align(Alignment.BottomCenter))
        } else status?.let {
            Text(
                it,
                color = Color.White.copy(alpha = .78f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 44.dp),
            )
        }
    }
}

@Composable
internal fun PlayerBufferingOverlay(modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        LoadingIndicator(
            modifier = Modifier.size(32.dp),
            color = Color.White,
            trackColor = Color.White.copy(.24f),
            strokeWidth = 3.dp,
        )
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun PlayerEpisodeDrawer(
    videos: List<VideoItem>,
    current: VideoItem?,
    snapshot: ProfileSnapshot?,
    actionItem: CatalogItem,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    onDismiss: () -> Unit,
    onSelect: (VideoItem) -> Unit,
    fullscreen: Boolean = false,
    onPlayQueuedItem: (PlaybackQueueItem) -> Unit = {},
) {
    val seasons = videos.mapNotNull(VideoItem::season)
        .distinct()
        .sortedWith(compareBy<Int> { if (it == 0) Int.MAX_VALUE else it })
    var season by remember(current?.id, videos) {
        mutableStateOf(current?.season?.takeIf(seasons::contains) ?: seasons.firstOrNull() ?: 1)
    }
    var actionTarget by remember(current?.id, videos) { mutableStateOf<MediaActionTarget?>(null) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val activeSeason = season.takeIf(seasons::contains) ?: seasons.firstOrNull() ?: 1
    val reducedMotion = LocalReducedMotion.current
    val seasonListState = rememberLazyListState()
    val episodeListState = rememberLazyListState()
    var episodeAutoPositioned by remember(current?.id, videos) { mutableStateOf(false) }
    var episodeManualInteraction by remember(videos) { mutableStateOf(false) }
    var episodeAutoPositioning by remember(videos) { mutableStateOf(false) }
    LaunchedEffect(episodeListState) {
        snapshotFlow { episodeListState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && !episodeAutoPositioning) episodeManualInteraction = true
        }
    }
    LaunchedEffect(activeSeason, seasons) {
        seasons.indexOf(activeSeason).takeIf { it >= 0 }?.let { if (reducedMotion) seasonListState.scrollToItem(it) else seasonListState.animateScrollToItem(it) }
    }
    LaunchedEffect(current?.id, activeSeason, videos) {
        if (episodeManualInteraction) return@LaunchedEffect
        if (episodeAutoPositioned) return@LaunchedEffect
        val target = current ?: return@LaunchedEffect
        if (target.season == null || target.episode == null) return@LaunchedEffect
        if (seasons.isNotEmpty() && target.season != activeSeason) return@LaunchedEffect
        val seasonVideos = (if (seasons.isEmpty()) {
            videos
        } else {
            videos.filter { it.season == activeSeason }
        })
            .sortedWith(compareBy<VideoItem> { it.episode ?: 0 })
        val index = seasonVideos.indexOfFirst { it.id == target.id }
        if (index >= 0) {
            episodeAutoPositioning = true
            try {
                episodeListState.scrollToItem(index)
            } finally {
                episodeAutoPositioning = false
            }
            episodeAutoPositioned = true
        }
    }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val queueItems = snapshot?.queue.orEmpty()
    var confirmClearQueue by remember { mutableStateOf(false) }
    val queueScope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.Black.copy(if (fullscreen) .72f else .32f))
                .then(if (fullscreen) Modifier else Modifier.clickable(onClick = onDismiss)),
        )
        val surfaceModifier = if (fullscreen) {
            Modifier
                .align(Alignment.Center)
                .fillMaxSize()
        } else {
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(if (queueItems.isEmpty()) .68f else .84f)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (dragDistance > 100f) onDismiss(); dragDistance = 0f },
                        onDragCancel = { dragDistance = 0f },
                    ) { change, amount ->
                        change.consume()
                        dragDistance += amount
                    }
                }
        }
        Surface(
            modifier = surfaceModifier,
            color = Color(0xF21A1A1D),
            shape = if (fullscreen) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
            shadowElevation = if (fullscreen) 0.dp else 20.dp,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
            val queueWidth = when {
                fullscreen -> 200.dp
                queueItems.isNotEmpty() -> (maxWidth * .23f).coerceIn(112.dp, 180.dp)
                else -> (maxWidth * .34f).coerceIn(136.dp, 220.dp)
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(if (fullscreen) 16.dp else 18.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Episodes",
                        color = Color.White,
                        style = if (fullscreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, "Close", tint = Color.White)
                    }
                }
                Row(Modifier.weight(1f)) {
                AnimatedVisibility(
                    visible = queueItems.isNotEmpty(),
                    enter = if (reducedMotion) androidx.compose.animation.EnterTransition.None else slideInHorizontally { -it / 4 } + fadeIn(),
                    exit = if (reducedMotion) androidx.compose.animation.ExitTransition.None else slideOutHorizontally { -it / 4 } + fadeOut(),
                    modifier = Modifier.fillMaxHeight(),
                ) {
                    Column(
                        Modifier
                            .width(queueWidth)
                            .fillMaxHeight()
                            .padding(end = 12.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Queue",
                                color = Color.White.copy(.9f),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                " · ${queueItems.size}",
                                color = Color.White.copy(.5f),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = { confirmClearQueue = true },
                                modifier = Modifier.height(28.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("Clear", color = Color.White.copy(.75f), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        QueueList(
                            items = queueItems,
                            compact = true,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(top = 6.dp),
                            onPlay = { queued ->
                                onDismiss()
                                onPlayQueuedItem(queued)
                            },
                            onCommit = { changed -> onMutation(ProfileMutation.SetQueue(changed)) },
                        )
                    }
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                val episodeThumbWidth = (maxWidth * .44f).coerceIn(56.dp, if (fullscreen) 128.dp else 120.dp)
                Column(Modifier.fillMaxSize()) {
                LazyRow(
                    state = seasonListState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(seasons) { value ->
                        WatchableSeasonChip(
                            selected = activeSeason == value,
                            label = if (value == 0) "Specials" else "Season $value",
                            onClick = {
                                episodeManualInteraction = true
                                if (value != activeSeason) episodeListState.requestScrollToItem(0)
                                season = value
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                actionTarget = MediaActionTarget(
                                    actionItem,
                                    MediaActionContext.Season,
                                    season = value,
                                    videos = videos,
                                )
                            },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    state = episodeListState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    val seasonVideos = (if (seasons.isEmpty()) {
                        videos
                    } else {
                        videos.filter { it.season == activeSeason }
                    })
                        .sortedWith(compareBy<VideoItem> { it.episode ?: 0 })
                    items(seasonVideos, key = VideoItem::id) { video ->
                        val progress = progressForVideo(snapshot?.progress.orEmpty(), actionItem, video)
                        val watchState = episodeWatchState(progress)
                        val episodeNumber = listOfNotNull(
                            video.season?.let { "S$it" },
                            video.episode?.let { "E$it" },
                        ).joinToString(" ")
                        Surface(
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                onClickLabel = "Choose a stream for ${video.displayTitle}",
                                onLongClickLabel = "More actions for ${video.displayTitle}",
                                onClick = { onSelect(video) },
                                onLongClick = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    actionTarget = MediaActionTarget(
                                        actionItem,
                                        MediaActionContext.Episode,
                                        progress,
                                        video,
                                        videos = videos,
                                    )
                                },
                            ),
                            color = if (video.id == current?.id) MaterialTheme.colorScheme.primary.copy(.14f) else Color.White.copy(.05f),
                            shape = RoundedCornerShape(12.dp),
                            border = if (video.id == current?.id) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(if (fullscreen) 12.dp else 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .width(episodeThumbWidth)
                                            .aspectRatio(16f / 9f)
                                            .clip(RoundedCornerShape(12.dp)),
                                    ) {
                                        AsyncImage(video.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                        Box(
                                            Modifier.fillMaxSize().background(
                                                Brush.verticalGradient(
                                                    listOf(Color.Transparent, Color.Black.copy(.82f)),
                                                ),
                                            ),
                                        )
                                        if (watchState == EpisodeWatchState.Watched) {
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                null,
                                                tint = Color.White,
                                                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).background(Color.Black.copy(alpha = .45f), CircleShape),
                                            )
                                        }
                                        if (episodeNumber.isNotBlank()) {
                                            Surface(
                                                Modifier.align(Alignment.BottomStart).padding(5.dp),
                                                color = Color.Black.copy(.7f),
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Text(
                                                    episodeNumber,
                                                    color = Color.White,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            video.displayTitle,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth().height(22.dp),
                                        )
                                        Box(
                                            Modifier.fillMaxWidth().height(18.dp),
                                            contentAlignment = Alignment.CenterStart,
                                        ) {
                                            video.released?.let { released ->
                                                Text(
                                                    episodeReleaseDateLabel(released) ?: released,
                                                    color = Color.White.copy(.72f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                        Box(Modifier.fillMaxWidth().height(34.dp)) {
                                            (video.overview ?: video.description)?.let {
                                                Text(
                                                    it,
                                                    color = Color.White.copy(.55f),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                        }
                                    }
                                }
                                ConduitProgress(
                                    {
                                        if (watchState == EpisodeWatchState.Watched) 1f
                                        else episodeProgressFraction(progress)
                                    },
                                    trackAlpha = .16f,
                                )
                            }
                        }
                    }
                }
                }
                }
                }
                }
            }
        }
        ClearQueueDialog(
            visible = confirmClearQueue,
            onConfirm = {
                confirmClearQueue = false
                QueueToasts.emit("Queue cleared")
                queueScope.launch { onMutation(ProfileMutation.SetQueue(emptyList())) }
            },
            onDismiss = { confirmClearQueue = false },
        )
        MediaActionSheet(
            target = actionTarget,
            snapshot = snapshot,
            onDismiss = { actionTarget = null },
            onPlay = { target -> target.video?.let(onSelect) },
            onDetails = {},
            onMutation = onMutation,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchableSeasonChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.combinedClickable(
            onClickLabel = "Select $label",
            onLongClickLabel = "More actions for $label",
            onClick = onClick,
            onLongClick = onLongClick,
        ),
        shape = CircleShape,
        color = if (selected) Color.White.copy(alpha = .12f) else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.heightIn(min = 36.dp).wrapContentHeight().padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** Year, runtime, and a neutral IMDb rating on one line; shared by details and streams so they match. */
@Composable
private fun TitleFactsRow(facts: List<String>, rating: String?, onRatingClick: (() -> Unit)?) {
    // 4dp is about one space at 14sp, so the dot before the rating spaces like the ones in the text.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (facts.isNotEmpty()) Text(
            facts.joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (facts.isNotEmpty() && rating != null) Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        // A neutral rating instead of IMDb's yellow badge, so amber stays reserved for Play.
        rating?.let {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .then(if (onRatingClick != null) Modifier.clickable(onClickLabel = "Open on IMDb", onClick = onRatingClick) else Modifier)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Rounded.Star, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                Text(it, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("IMDb", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** A short static fade over the gesture-navigation inset, so scrolling text never runs under the handle. */
@Composable
private fun BottomGestureFade(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    // A 12dp fade, then solid background behind the gesture handle so no text shows through it.
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(12.dp).background(Brush.verticalGradient(0f to Color.Transparent, 1f to background)))
        Box(Modifier.fillMaxWidth().background(background).navigationBarsPadding())
    }
}

/** Icon-over-label secondary action on the details page. */
@Composable
private fun RowScope.DetailAction(
    label: String,
    icon: ImageVector,
    actionDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    // Inactive actions are an outlined icon and label in gray; an active one is the filled icon and label in white.
    val contentColor = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = actionDescription, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = actionDescription }
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = contentColor, modifier = Modifier.size(24.dp))
        Text(label, color = contentColor, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun effectiveStreamAddonId(selectedAddonId: String?, choices: List<StreamAddonChoice>): String? =
    selectedAddonId?.takeIf { selectedId -> choices.size > 1 && choices.any { it.id == selectedId } }

internal data class StreamCardCopy(val headline: String, val detailLines: List<String>)

internal fun StreamItem.streamCardCopy(): StreamCardCopy {
    val lines = listOfNotNull(name, title, description)
        .flatMap { value -> value.lineSequence().map { it.trim() }.filter(String::isNotBlank).toList() }
    val headline = lines.firstOrNull()
        ?: behaviorHints?.filename?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
        ?: "Stream"
    val detailLines = lines
        .drop(1)
        .distinct()
        .ifEmpty {
            behaviorHints?.filename
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter(String::isNotBlank)
                ?.toList()
                .orEmpty()
        }
        .take(8)
    return StreamCardCopy(headline, detailLines)
}

private fun streamCardIcon(text: String): ImageVector {
    val normalized = text.lowercase()
    return when {
        normalized.contains("sub") || normalized.contains("dub") -> Icons.Rounded.Description
        normalized.contains("gb") || normalized.contains("mb") || normalized.contains("mbps") -> Icons.Rounded.Tune
        normalized.contains("en") || normalized.contains("ja") || normalized.contains("multi") -> Icons.Rounded.Public
        else -> Icons.Rounded.Info
    }
}

private fun streamCardDetailRows(lines: List<String>): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        val next = lines.getOrNull(index + 1)
        if (line.length > 34 || next == null || next.length > 34) {
            rows += listOf(line)
            index += 1
        } else {
            rows += listOf(line, next)
            index += 2
        }
    }
    return rows
}

@Composable
private fun StreamCardDetailLine(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            streamCardIcon(text),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StreamSourceCard(
    source: StreamSource,
    modifier: Modifier = Modifier,
    detailMaxLines: Int = 1,
    onDownload: ((StreamSource) -> Unit)? = null,
    /** Why this source can't be saved. */
    downloadObstacle: String? = null,
    /** The download made from this source. */
    saved: Download? = null,
    onSelect: (StreamSource) -> Unit,
) {
    val copy = source.stream.streamCardCopy()
    val detailRows = streamCardDetailRows(copy.detailLines)
    Surface(
        color = Color.White.copy(alpha = .05f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = .06f)),
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = media.conduit.mobile.account.isPlayableStream(source.stream)) { onSelect(source) },
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            // As tall as the download button, so the list stays put when a download starts and the buttons go.
            val height = if (LocalDownloads.current != null && downloadObstacle == null) 32.dp else 0.dp
            Row(Modifier.heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    copy.headline,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (saved != null) {
                    SourceDownloadProgress(saved, source, onDownload)
                    Spacer(Modifier.width(8.dp))
                } else if (onDownload != null && downloadObstacle == null) {
                    SourceDownloadButton(source, onDownload)
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    if (media.conduit.mobile.account.isPlayableStream(source.stream)) Icons.Rounded.PlayArrow else Icons.Rounded.Link,
                    contentDescription = if (media.conduit.mobile.account.isPlayableStream(source.stream)) "Play stream" else "Open stream link",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            detailRows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { line ->
                        StreamCardDetailLine(line, Modifier.weight(1f), detailMaxLines)
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    source.addonName,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // A download that failed says why itself.
                downloadObstacle?.takeIf { saved?.error == null }?.let {
                    Text(
                        it,
                        color = TertiaryText,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                source.stream.fileIdx?.let { fileIndex ->
                    Text(
                        "File ${fileIndex.toString().trim('"')}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            saved?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
internal fun PlayerStreamDrawer(
    episode: VideoItem,
    streams: List<StreamSource>,
    addonChoices: List<StreamAddonChoice>,
    selectedAddonId: String?,
    resumeFrom: String?,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    onSelectAddon: (String?) -> Unit,
    onRetry: () -> Unit,
    onSelect: (StreamSource) -> Unit,
    fullscreen: Boolean = false,
) {
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val episodeLabel = "S${episode.season ?: 0}E${episode.episode ?: 0} · ${episode.displayTitle}"
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.Black.copy(if (fullscreen) .72f else .32f))
                .then(if (fullscreen) Modifier else Modifier.clickable(onClick = onDismiss)),
        )
        val surfaceModifier = if (fullscreen) {
            Modifier
                .align(Alignment.Center)
                .fillMaxSize()
        } else {
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(.68f)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (dragDistance > 100f) onDismiss(); dragDistance = 0f },
                        onDragCancel = { dragDistance = 0f },
                    ) { change, amount ->
                        change.consume()
                        dragDistance += amount
                    }
                }
        }
        Surface(
            modifier = surfaceModifier,
            color = Color(0xF21A1A1D),
            shape = if (fullscreen) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
            shadowElevation = if (fullscreen) 0.dp else 20.dp,
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(if (fullscreen) 16.dp else 18.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Streams",
                        color = Color.White,
                        style = if (fullscreen) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, "Close", tint = Color.White)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Back")
                    }
                    FilledTonalIconButton(onClick = onRetry) {
                        Icon(Icons.Rounded.Refresh, "Reload streams")
                    }
                    Text(
                        episodeLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedAddonId == null,
                            onClick = { onSelectAddon(null) },
                            label = { Text("All") },
                        )
                    }
                    items(addonChoices, key = StreamAddonChoice::id) { addon ->
                        FilterChip(
                            selected = selectedAddonId == addon.id,
                            onClick = { onSelectAddon(addon.id) },
                            label = { Text(addon.name) },
                        )
                    }
                }
                resumeFrom?.let { position ->
                    Surface(
                        modifier = Modifier.padding(bottom = 8.dp),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = Color.White,
                    ) {
                        Text(
                            "Resume from $position",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(top = if (resumeFrom == null) 8.dp else 0.dp, bottom = 12.dp),
                ) {
                    if (error != null && streams.isNotEmpty()) {
                        item(key = "error") {
                            Text(
                                error,
                                Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    when {
                        loading -> item(key = "loading") {
                            Box(
                                Modifier.fillParentMaxHeight(.72f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    LoadingIndicator()
                                    Text("Finding streams…", color = Color.White.copy(alpha = .72f))
                                }
                            }
                        }
                        streams.isEmpty() -> item(key = if (error != null) "empty-error" else "empty") {
                            Box(
                                Modifier.fillParentMaxHeight(.72f).fillMaxWidth().padding(20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(
                                        error ?: "No streams were returned.",
                                        color = error?.let { MaterialTheme.colorScheme.error }
                                            ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (error != null) ConduitButton(DialogAction("Try again", onClick = onRetry), main = true)
                                }
                            }
                        }
                        else -> items(streams) { source ->
                            StreamSourceCard(
                                source = source,
                                detailMaxLines = 2,
                                onSelect = onSelect,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StreamSelectionScreen(
    videoId: String,
    mediaId: String,
    onDownload: ((StreamSource) -> Unit)?,
    title: String,
    artwork: String?,
    episode: VideoItem?,
    streams: List<StreamSource>,
    addonChoices: List<StreamAddonChoice>,
    selectedAddonId: String?,
    resumeFrom: String?,
    loading: Boolean,
    error: String?,
    onSelectAddon: (String?) -> Unit,
    onRetry: () -> Unit,
    onSelect: (StreamSource) -> Unit,
) {
    val downloads = LocalDownloads.current?.downloads
    val listState = rememberLazyListState()
    val reducedMotion = LocalReducedMotion.current
    val heroPull = remember { mutableFloatStateOf(0f) }
    val maxHeroPullPx = with(LocalDensity.current) { HeroMotion.maxPull.toPx() }
    val heroPullConnection = remember(listState, maxHeroPullPx, reducedMotion) {
        HeroOverscrollConnection(
            atTop = {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            },
            maxPullPx = maxHeroPullPx,
            pull = heroPull,
            reducedMotion = reducedMotion,
        )
    }
    val heroPullDp = with(LocalDensity.current) { heroPull.floatValue.toDp() }
    val heroScale = 1f + (heroPull.floatValue / maxHeroPullPx) * HeroMotion.expansionScale
    val collapsed by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val saved = rememberSavedDownload(mediaId, videoId)
    // Its own source shows how a download that starts here is doing. A row added above would move the list.
    val savedBefore = remember(mediaId, videoId) { saved != null }
    val savedSource = remember(streams, saved?.url, saved?.source) { saved?.let { savedSource(it, streams) } }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().nestedScroll(heroPullConnection),
        overscrollEffect = null,
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        artwork?.let { image ->
            item(key = "artwork") {
                Box(Modifier.fillMaxWidth().height(170.dp + heroPullDp).clipToBounds()) {
                    FadingArtwork(
                        image,
                        null,
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = heroScale
                            scaleY = heroScale
                            translationY = -heroPull.floatValue * HeroMotion.upwardTranslation
                        },
                    )
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(.08f), MaterialTheme.colorScheme.background))))
                }
            }
        }
        stickyHeader(key = "stream-header") {
            Surface(color = MaterialTheme.colorScheme.background.copy(alpha = .96f), shadowElevation = if (collapsed) 8.dp else 0.dp) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = if (collapsed) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(48.dp))
                    Column(Modifier.weight(1f)) { Text("Choose a stream", style = if (collapsed) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); if (!collapsed) Text(listOfNotNull(title, episode?.let { "S${it.season ?: 0}E${it.episode ?: 0} · ${it.displayTitle}" }).joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.width(48.dp))
                }
            }
        }
        resumeFrom?.let { position ->
            item(key = "resume") {
                Surface(
                    modifier = Modifier.padding(start = 16.dp),
                    shape = RoundedCornerShape(50),
                    color = Color(0xFF1B1B1D),
                    contentColor = Color.White,
                ) {
                    Text(
                        "Resume from $position",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        saved?.takeIf { savedBefore || !loading && savedSource == null }?.let { item(key = "download") { SavedDownloadRow(it, Modifier.padding(horizontal = 16.dp)) } }
        item(key = "addon-filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilledTonalIconButton(onClick = onRetry) {
                        Icon(Icons.Rounded.Refresh, "Refresh sources")
                    }
                }
                item {
                    FilterChip(
                        selected = selectedAddonId == null,
                        onClick = { onSelectAddon(null) },
                        label = { Text("All") },
                    )
                }
                items(addonChoices, key = StreamAddonChoice::id) { addon ->
                    FilterChip(
                        selected = selectedAddonId == addon.id,
                        onClick = { onSelectAddon(addon.id) },
                        label = { Text(addon.name) },
                    )
                }
            }
        }
        when {
            loading -> item(key = "loading") {
                Box(
                    Modifier.height(200.dp).fillMaxWidth().background(Color.Black.copy(alpha = .62f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        LoadingIndicator()
                        Text("Finding streams…", color = Color.White.copy(alpha = .72f))
                    }
                }
            }
            streams.isEmpty() -> item(key = if (error != null) "error" else "empty") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        error ?: "No streams were returned.",
                        color = error?.let { MaterialTheme.colorScheme.error } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (error != null) ConduitButton(DialogAction("Try again", onClick = onRetry), main = true)
                }
            }
            else -> {
                if (error != null) {
                    item(key = "error") {
                        Text(error, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                items(streams) { source ->
                    StreamSourceCard(
                        source = source,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        // One copy per video. A failed one can be renewed from any source.
                        onDownload = onDownload.takeIf { saved == null || saved.state == DownloadState.Failed },
                        downloadObstacle = onDownload?.let { downloads?.obstacle(source.stream) },
                        saved = saved.takeIf { source === savedSource },
                        onSelect = onSelect,
                    )
                }
            }
        }
    }
}

internal enum class ProfileLaunchTarget { Settings, Addons, Manage, History }

internal data class ProfileLaunchRequest(
    val target: ProfileLaunchTarget,
    val sequence: Int,
    val returnToLibrary: Boolean = false,
)

@Composable
internal fun ProfileSettingsScreen(
    state: AppState,
    platform: PlatformInfo,
    account: AccountStatus.SignedIn,
    activeProfile: ProfileSummary?,
    profileSync: ProfileSyncState,
    api: ConduitApi,
    active: Boolean,
    dispatch: (AppAction) -> Unit,
    onSignOut: () -> Unit,
    onProfilesChanged: (String?) -> Unit,
    onProfileFlowChanged: (Boolean) -> Unit,
    onProfileDataChanged: () -> Unit,
    onProfileMutation: suspend (ProfileMutation) -> Result<Unit>,
    onSelectMedia: (CatalogItem, String?) -> Unit,
    preferences: DevicePreferences,
    onPreferencesChanged: (DevicePreferences) -> Unit,
    shareText: (String) -> Unit = {},
    settingsListState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    launchRequest: ProfileLaunchRequest? = null,
    modifier: Modifier = Modifier,
) {
    var route by remember { mutableStateOf<ProfileRoute>(ProfileRoute.Settings) }
    val search = LocalSettingsSearch.current
    // The page that was opened from the menu or from a search result, which Back leaves for there.
    var openedRoute by remember { mutableStateOf<ProfileRoute?>(null) }
    // True while watch history was opened from the library header, so Back
    // returns to Library instead of the settings root.
    var historyFromLibrary by remember { mutableStateOf(false) }
    var interactiveBackRoute by remember { mutableStateOf<ProfileRoute?>(null) }
    var interactiveBackHistoryFromLibrary by remember { mutableStateOf(false) }
    var interactiveBackDestination by remember { mutableStateOf<AppDestination?>(null) }
    val closeHistory: () -> Unit = {
        val wasFromLibrary = historyFromLibrary
        historyFromLibrary = false
        if (wasFromLibrary) dispatch(AppAction.Navigate(AppDestination.Library)) else route = ProfileRoute.Settings
    }
    // Done while composing, so that the page before does not show for a frame.
    var handledRequest by remember { mutableStateOf<ProfileLaunchRequest?>(null) }
    val launched = launchRequest != handledRequest
    if (launched) {
        handledRequest = launchRequest
        openedRoute = null
        if (route != ProfileRoute.Settings || launchRequest?.target != ProfileLaunchTarget.Settings) search.query = ""
        when (launchRequest?.target) {
            ProfileLaunchTarget.Addons -> route = ProfileRoute.Addons
            ProfileLaunchTarget.Manage -> route = ProfileRoute.Switcher
            ProfileLaunchTarget.History -> {
                historyFromLibrary = launchRequest.returnToLibrary
                route = ProfileRoute.History
            }
            ProfileLaunchTarget.Settings, null -> {
                if (route == ProfileRoute.History) historyFromLibrary = false
                route = ProfileRoute.Settings
            }
        }
    }
    fun leave() {
        // The user went on to a page outside the opened one.
        if (generateSequence(route) { it.parent() }.none { it == openedRoute }) openedRoute = null
        route = if (route == openedRoute) ProfileRoute.Settings else route.parent() ?: return
    }
    fun enter(next: ProfileRoute) {
        openedRoute = next
        route = next
    }
    LaunchedEffect(route) { onProfileFlowChanged(route != ProfileRoute.Settings) }
    DisposableEffect(Unit) { onDispose { onProfileFlowChanged(false) } }
    val licenseNotices = licenseNotices(platform.name)
    fun navigateBack() {
        interactiveBackRoute = route
        interactiveBackHistoryFromLibrary = historyFromLibrary
        interactiveBackDestination = state.destination
        if (route == ProfileRoute.History) closeHistory() else leave()
    }
    fun cancelInteractiveBack() {
        interactiveBackDestination?.let { destination ->
            if (state.destination != destination) dispatch(AppAction.Navigate(destination))
        }
        interactiveBackRoute?.let { route = it }
        historyFromLibrary = interactiveBackHistoryFromLibrary
        interactiveBackRoute = null
        interactiveBackDestination = null
    }
    PlatformBackHandler(
        enabled = active && route != ProfileRoute.Settings,
        onBack = ::navigateBack,
        onBackCancelled = ::cancelInteractiveBack,
        interactiveBack = true,
    )
    val pages = rememberScreenTransition(route) { from, to ->
        when {
            launched -> ScreenMotion.None
            to in generateSequence(from.parent()) { it.parent() } -> ScreenMotion.Pop
            else -> ScreenMotion.Push
        }
    }
    @Suppress("NAME_SHADOWING")
    val modifier = modifier.moveBetween(pages)
    // Shared, so that the calendar shows at once what the profile page has loaded.
    val calendarMetadata = rememberWatchMetadataCache(api, profileSync.snapshot?.addons.orEmpty())
    // Kept while the calendar is open, so that the number is still there on the way back.
    val upcomingTitles = if (route == ProfileRoute.Overview || route == ProfileRoute.Calendar) {
        rememberUpcomingTitleCount(profileSync.snapshot, calendarMetadata, active && route == ProfileRoute.Overview)
    } else null
    val support = remember(platform, preferences, activeProfile, account.bootstrap) { SettingsSupport(platform, preferences, activeProfile, account.bootstrap) }
    when (val current = route) {
        ProfileRoute.Overview -> return ProfileOverviewScreen(activeProfile, profileSync.snapshot, upcomingTitles, ::leave, { route = ProfileRoute.Switcher }, { activeProfile?.let { route = ProfileRoute.Edit(it) } }, { route = ProfileRoute.Calendar }, modifier)
        ProfileRoute.Calendar -> return MobileCalendarScreen(
            profileSync.snapshot, api, active, ::navigateBack, ::cancelInteractiveBack, onSelectMedia,
            preferences.calendarView, { onPreferencesChanged(preferences.copy(calendarView = it)) },
            modifier, calendarMetadata, backLabel = "Back to profile",
        )
        ProfileRoute.Switcher -> return ProfileSwitcherScreen(account.bootstrap.households.flatMap { it.profiles }, activeProfile, ::leave, { route = ProfileRoute.Edit(it) }, { route = ProfileRoute.Create }, { dispatch(AppAction.SelectProfile(it.id)); enter(ProfileRoute.Overview) }, modifier)
        ProfileRoute.Create -> return ProfileEditorScreen(null, activeProfile, api, state, account, ::leave, onProfilesChanged, onProfileDataChanged, modifier)
        is ProfileRoute.Edit -> return ProfileEditorScreen(current.profile, activeProfile, api, state, account, ::leave, onProfilesChanged, onProfileDataChanged, modifier)
        ProfileRoute.Addons -> return AddonManagerScreen(activeProfile, profileSync, api, state, account, ::leave, onProfileDataChanged, { onProfilesChanged(null) }, modifier)
        ProfileRoute.Data -> return activeProfile?.let { profile ->
            ProfileTransferScreen(profile, requireNotNull(state.endpoint).baseUrl, account.session.token, api,
                onBack = ::leave,
                onImported = { onProfilesChanged(profile.id); onProfileDataChanged() }, modifier = modifier)
        } ?: Unit
        ProfileRoute.History -> return WatchHistoryScreen(profileSync.snapshot, api, closeHistory, onSelectMedia, onProfileMutation, modifier, profileSync, onProfileDataChanged)
        ProfileRoute.Account -> return AccountSettingsScreen(state, account, api, onSignOut, ::leave, modifier)
        ProfileRoute.Appearance -> return AppearanceSettingsScreen(platform, preferences, onPreferencesChanged, ::leave, modifier)
        ProfileRoute.Content -> return ContentSettingsScreen(::leave, { route = ProfileRoute.Addons }, { route = ProfileRoute.HomeRows }, { route = ProfileRoute.Collections }.takeIf { support.has(Setting.Collections) }, preferences, onPreferencesChanged, modifier)
        ProfileRoute.Collections -> return CollectionsSettingsScreen(activeProfile?.collections.orEmpty(), { route = ProfileRoute.EditCollection(it) }, ::leave, modifier)
        is ProfileRoute.EditCollection -> return activeProfile?.let { profile ->
            val baseUrl = requireNotNull(state.endpoint).baseUrl
            CollectionEditorScreen(
                collection = current.collection,
                isNew = profile.collections.orEmpty().none { it.id == current.collection.id },
                addons = profileSync.snapshot?.addons.orEmpty(),
                onFindTmdbLists = api::findTmdbLists.takeIf { account.bootstrap.tmdbListsEnabled },
                onSave = { api.saveCollection(baseUrl, account.session.token, profile.id, it); onProfilesChanged(null) },
                onDelete = { api.deleteCollection(baseUrl, account.session.token, profile.id, current.collection.id); onProfilesChanged(null) },
                onBack = ::leave,
                modifier = modifier,
            )
        } ?: Unit
        ProfileRoute.HomeRows -> return HomeRowsSettingsScreen(activeProfile, remember(profileSync.snapshot?.addons, activeProfile?.collections) { profileSync.snapshot?.addons.orEmpty().withCollections(activeProfile?.collections) }, api, state, account, ::leave, onProfilesChanged, modifier)
        ProfileRoute.Playback -> return PlaybackSettingsScreen(platform, preferences, onPreferencesChanged, ::leave, modifier)
        ProfileRoute.Advanced -> return AdvancedSettingsScreen(platform, preferences, onPreferencesChanged, ::leave, { route = ProfileRoute.Diagnostics }, modifier)
        ProfileRoute.Integrations -> return IntegrationsScreen(activeProfile?.id, requireNotNull(state.endpoint).baseUrl, account.session.token, api, ::leave, onProfileDataChanged, modifier)
        ProfileRoute.Supporters -> return InformationalSettingsScreen("Supporters & contributors", "conduit is open source", listOf("Contributors are acknowledged through the project repository.", "https://github.com/conduit-media/conduit", "A server-funding goal will appear here once a verified funding source is configured."), ::leave, modifier)
        ProfileRoute.Privacy -> return InformationalSettingsScreen("Privacy policy", "Your server, your data", listOf("conduit stores account, profile, library, and viewing data on the server you choose.", "https://github.com/conduit-media/conduit#data-and-privacy-model"), ::leave, modifier)
        ProfileRoute.Licenses -> return InformationalSettingsScreen("Licenses & attribution", "Open-source software", licenseNotices, ::leave, modifier, showTmdb = account.bootstrap.tmdbEnabled)
        ProfileRoute.Diagnostics -> return DebugLogsScreen(
            platform = platform,
            server = state.endpoint?.baseUrl,
            profile = activeProfile?.name,
            addonCount = profileSync.snapshot?.addons?.size ?: 0,
            debugLogging = preferences.debugLogging,
            shareText = shareText,
            onBack = ::leave,
            modifier = modifier,
        )
        ProfileRoute.Settings -> Unit
    }
    val sections = remember {
        listOf(
            SettingSection("Account", listOf(
                Setting.Profile to Icons.Outlined.Person,
                Setting.Account to Icons.Outlined.Lock,
            )),
            SettingSection("General", listOf(
                Setting.History to Icons.Outlined.History,
                Setting.Appearance to Icons.Outlined.Tune,
                Setting.Content to Icons.Outlined.Explore,
                Setting.Playback to Icons.Outlined.Movie,
                Setting.ProfileData to Icons.Outlined.Inventory2,
                Setting.Integrations to Icons.Outlined.Link,
            )),
            SettingSection("About", listOf(
                Setting.Supporters to Icons.Outlined.FavoriteBorder,
                Setting.Privacy to Icons.Outlined.PrivacyTip,
                Setting.Licenses to Icons.Outlined.Description,
            )),
            SettingSection("Advanced", listOf(
                Setting.Advanced to Icons.Outlined.Build,
            )),
        )
    }
    val searching = search.query.searchWords().isNotEmpty()
    val results = remember(search.query, support) {
        val icons = sections.flatMap { it.entries }.toMap()
        searchSettings(search.query, support).map { it to icons.getValue(it.withPages.last()) }
    }
    fun routeOf(setting: Setting): ProfileRoute? = when (setting) {
        Setting.Profile -> ProfileRoute.Overview
        Setting.SwitchProfile -> ProfileRoute.Switcher
        Setting.AddProfile -> ProfileRoute.Create
        Setting.EditProfile -> activeProfile?.let { ProfileRoute.Edit(it) }
        Setting.Account -> ProfileRoute.Account
        Setting.History -> ProfileRoute.History
        Setting.Appearance -> ProfileRoute.Appearance
        Setting.Content -> ProfileRoute.Content
        Setting.Addons -> ProfileRoute.Addons
        Setting.Collections -> ProfileRoute.Collections
        Setting.HomeRows -> ProfileRoute.HomeRows
        Setting.Playback -> ProfileRoute.Playback
        Setting.ProfileData -> ProfileRoute.Data
        Setting.Integrations -> ProfileRoute.Integrations
        Setting.Supporters -> ProfileRoute.Supporters
        Setting.Privacy -> ProfileRoute.Privacy
        Setting.Licenses -> ProfileRoute.Licenses
        Setting.Advanced -> ProfileRoute.Advanced
        Setting.DebugLogs -> ProfileRoute.Diagnostics
        else -> null
    }
    /** Opens the page of [setting], and has it point out the row that leads there. */
    fun open(setting: Setting) {
        historyFromLibrary = false
        search.target = setting.withPages.takeWhile { routeOf(it) == null }.lastOrNull()
        enter(setting.withPages.firstNotNullOf(::routeOf))
    }
    LazyColumn(
        state = settingsListState,
        modifier = modifier.statusBarsPadding(),
        // The header row centers on the same line as the top bar on Home, Discover and Library.
        contentPadding = PaddingValues(start = PageGutter, end = PageGutter, top = 5.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                ProfileAvatar(activeProfile, 44, Modifier.clip(CircleShape).clickable { enter(ProfileRoute.Overview) })
                Spacer(Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(activeProfile?.name ?: "Profile", style = PageTitleStyle.copy(fontSize = 22.sp, lineHeight = 28.sp), fontWeight = FontWeight.SemiBold)
                    Text(state.endpoint?.label.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        stickyHeader {
            PillSearchField(
                value = search.query,
                onValueChange = {
                    // New results start at the top, below this field.
                    if (it != search.query && settingsListState.firstVisibleItemIndex > 1) settingsListState.requestScrollToItem(1)
                    search.query = it
                },
                placeholder = "Search settings",
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(vertical = 8.dp).height(mainTopBarHeight(LocalDensity.current.fontScale)),
            )
        }
        // One grouped surface per section, rows split by hairlines, matching the settings sub-pages.
        if (!searching) sections.forEach { section ->
            item(key = "section-${section.title}") {
                Column(Modifier.padding(top = if (section == sections.first()) 8.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(section.title, style = SectionLabelStyle)
                    SettingsMenu(section.entries, ::open)
                }
            }
        } else if (results.isNotEmpty()) {
            item(key = "results") { SettingsMenu(results, ::open, Modifier.padding(top = 8.dp)) }
        } else {
            item { Text("No settings match “${search.query}”.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
        }
        item {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ConduitButton(DialogAction("Sign out", destructive = true, onClick = onSignOut), Modifier.fillMaxWidth(), quiet = true)
                Text("${platform.name} ${platform.version} · ${profileSync.snapshot?.addons?.size ?: 0} add-ons", modifier = Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** The pages of a section, or search results, which also say where they are. */
@Composable
private fun SettingsMenu(entries: List<Pair<Setting, ImageVector>>, onOpen: (Setting) -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier, color = SettingsGroupColor, shape = RoundedCornerShape(12.dp)) {
        Column {
            entries.forEachIndexed { index, (setting, icon) ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 54.dp), color = Color.White.copy(.06f))
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(setting) }.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Single-line pages, like Infuse; what is on them is in [Setting].
                    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(setting.title, style = SettingsTitleStyle)
                        if (setting.page != null) Text(setting.path, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = TertiaryText, modifier = Modifier.size(20.dp).offset(x = 7.dp))
                }
            }
        }
    }
}

@Composable
internal fun SettingsPage(title: String, onBack: () -> Unit, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val viewport = remember(scroll) { SettingsViewport(scroll) }
    Column(modifier.fillMaxSize()) {
        ProfileHeader(title, onBack)
        CompositionLocalProvider(LocalSettingsViewport provides viewport) { Column(Modifier.weight(1f).onPlaced { viewport.coordinates = it }.verticalScroll(scroll).padding(horizontal = PageGutter).navigationBarsPadding().padding(bottom = 112.dp), verticalArrangement = Arrangement.spacedBy(24.dp), content = content) }
    }
}

/** Fill shared by every grouped settings surface; a little stronger on pure black so group edges stay visible. */
internal val SettingsGroupColor: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.surfaceContainer

/** A labeled settings surface. With [divided], a hairline separates every row so dividers stay consistent. */
@Composable
internal fun SettingsGroup(title: String, divided: Boolean = true, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = SectionLabelStyle)
        Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp)) {
            val inner = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
            if (divided) DividedColumn(inner, content = content) else Column(inner) { content() }
        }
    }
}

/** Stacks children vertically and draws a hairline between each pair. */
@Composable
private fun DividedColumn(modifier: Modifier = Modifier, lineStart: Dp = 0.dp, lineEndOverhang: Dp = 16.dp, content: @Composable () -> Unit) {
    val color = Color.White.copy(alpha = .06f)
    // Written during placement and read during drawing, which always follows layout.
    val dividerOffsets = remember { mutableListOf<Int>() }
    Layout(
        content = content,
        modifier = modifier.drawWithContent {
            drawContent()
            val stroke = 1.dp.toPx()
            // Lines start at the text column and run to the card's edge, past this column's end padding.
            val start = lineStart.toPx()
            val end = size.width + lineEndOverhang.toPx()
            dividerOffsets.forEach { y -> drawLine(color, Offset(start, y.toFloat()), Offset(end, y.toFloat()), stroke) }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeables.maxOfOrNull { it.width } ?: 0
        layout(width, placeables.sumOf { it.height }) {
            dividerOffsets.clear()
            var y = 0
            placeables.forEachIndexed { index, placeable ->
                if (index > 0) dividerOffsets += y
                placeable.placeRelative(0, y)
                y += placeable.height
            }
        }
    }
}

/** Switch colors that keep the off state visible on dark grouped surfaces. */
@Composable
internal fun conduitSwitchColors() = SwitchDefaults.colors(
    // A dark thumb on amber, as in Material 3, keeps a column of on switches from glaring.
    checkedThumbColor = MaterialTheme.colorScheme.primaryContainer,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    checkedBorderColor = Color.Transparent,
    // Off reads as "off", not "disabled": a quiet outlined track with a mid-gray thumb.
    uncheckedTrackColor = Color(0xFF27272A),
    uncheckedBorderColor = Color(0xFF71717A),
    uncheckedThumbColor = Color(0xFFA1A1AA),
)

/**
 * Switch drawn at 85% (about 44x27dp visible) for rows where the whole row is the touch target. A column of them
 * stays lighter, and the visible track ends on the same edge as row chevrons and trailing values.
 */
@Composable
private fun ConduitSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    Switch(checked, onCheckedChange, enabled = enabled, colors = conduitSwitchColors(), modifier = Modifier.graphicsLayer {
        scaleX = .85f
        scaleY = .85f
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, .5f)
    })
}

@Composable
internal fun SettingsToggle(setting: Setting, description: String, checked: Boolean, enabled: Boolean = true, onChanged: (Boolean) -> Unit) =
    UnlistedToggle(setting.title, description, checked, enabled, Modifier.searchTarget(setting), onChanged)

/** A [SettingsToggle] that search can't find, for what depends on the server's answer. */
@Composable
internal fun UnlistedToggle(title: String, description: String, checked: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onChanged: (Boolean) -> Unit) {
    // The whole row toggles, so the switch can drop its own 48dp touch padding and every row keeps one height.
    Row(
        modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChanged)
            .heightIn(min = 60.dp).padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(title, style = SettingsTitleStyle, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant); Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp)) }
        Spacer(Modifier.width(16.dp))
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            ConduitSwitch(checked, null, enabled = enabled)
        }
    }
}

/** A picker row: one line, the current value in gray at the trailing edge, then a chevron. */
@Composable
internal fun SettingsValueAction(setting: Setting, value: String, onClick: () -> Unit) {
    Row(Modifier.searchTarget(setting).fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(setting.title, style = SettingsTitleStyle, modifier = Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp), maxLines = 1, modifier = Modifier.padding(start = 12.dp))
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Rounded.ChevronRight, null, tint = TertiaryText, modifier = Modifier.size(20.dp).offset(x = 7.dp))
    }
}

/** An action row with a description line under its title. */
@Composable
internal fun SettingsAction(setting: Setting, description: String, title: String = setting.title, onClick: () -> Unit) =
    UnlistedAction(title, description, modifier = Modifier.searchTarget(setting), onClick = onClick)

/** A [SettingsAction] that search can't find, for what the user made or what depends on the server's answer. */
@Composable
internal fun UnlistedAction(title: String, description: String, destructive: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(title, style = SettingsTitleStyle, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface); Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp)) }
        // The glyph has about 8dp of empty space on its right; shift it so its stroke ends on the same edge as switches and values.
        Icon(Icons.Rounded.ChevronRight, null, tint = TertiaryText, modifier = Modifier.size(20.dp).offset(x = 7.dp))
    }
}

@Composable
private fun AccountSettingsScreen(state: AppState, account: AccountStatus.SignedIn, api: ConduitApi, onSignOut: () -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var methods by remember { mutableStateOf<AuthenticationMethods?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var changingPassword by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var currentPassword by remember { mutableStateOf("") }
    var recoveryCodes by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(account.session.token) { methods = runCatching { api.authenticationMethods(state.endpoint!!.baseUrl, account.session.token) }.getOrElse { message = it.message; null } }
    SettingsPage("Sign-in & security", onBack, modifier) {
        SettingsGroup("Status") {
            ListItem(headlineContent = { Text("Signed in", fontWeight = FontWeight.SemiBold) }, supportingContent = { Text(account.bootstrap.user?.email ?: "conduit account") }, leadingContent = { Icon(Icons.Rounded.VerifiedUser, null, tint = Color(0xFF34D399)) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            ListItem(headlineContent = { Text("Server") }, supportingContent = { Text(state.endpoint?.baseUrl.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
        }
        SettingsGroup("Security") {
            SettingsAction(Setting.ChangePassword, if (methods == null) "Loading authentication methods…" else "Use email and password to sign in", if (methods?.passwordEnabled == true) Setting.ChangePassword.title else "Enable password") { changingPassword = true }
            if (methods?.passwordEnabled == true) {
                UnlistedAction("Disable password", if (methods?.linkedProviders?.isNotEmpty() == true) "Continue signing in with ${methods?.configuredProviderName ?: "your linked provider"}" else "Link another provider before disabling", destructive = true) {
                    scope.launch { runCatching { api.setPasswordMode(state.endpoint!!.baseUrl, account.session.token, false) }.onSuccess { methods = methods?.copy(passwordEnabled = it); message = "Password disabled" }.onFailure { message = it.message } }
                }
            }
            SettingsAction(Setting.RecoveryCodes, "Old unused codes will stop working") { scope.launch { runCatching { api.generateRecoveryCodes(state.endpoint!!.baseUrl, account.session.token) }.onSuccess { recoveryCodes = it }.onFailure { message = it.message } } }
        }
        message?.let { Text(it, color = if (it.contains("disabled")) Color(0xFF34D399) else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 6.dp)) }
        ConduitButton(DialogAction(Setting.SignOut.title, icon = Icons.Rounded.Logout, destructive = true, onClick = onSignOut), Modifier.searchTarget(Setting.SignOut).fillMaxWidth(), quiet = true)
    }
    if (changingPassword) ConduitDialog(
        if (methods?.passwordEnabled == true) "Change password" else "Enable password",
        onDismiss = { changingPassword = false },
        confirm = DialogAction("Save", enabled = password.length >= 8) { scope.launch { runCatching { api.setPasswordMode(state.endpoint!!.baseUrl, account.session.token, true, password, currentPassword.takeIf { methods?.passwordEnabled == true && it.isNotEmpty() }) }.onSuccess { methods = methods?.copy(passwordEnabled = it); changingPassword = false; password = ""; currentPassword = ""; message = "Password updated" }.onFailure { message = it.message } } },
    ) {
        if (methods?.passwordEnabled == true) ConduitField(currentPassword, { currentPassword = it }, "Current password", Modifier.fillMaxWidth().padding(bottom = 12.dp), visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        ConduitField(password, { password = it }, "New password", Modifier.fillMaxWidth(), visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
    }
    if (recoveryCodes.isNotEmpty()) ConduitDialog(
        "Save your recovery codes",
        onDismiss = {},
        message = "Each code can be used once. Store them somewhere safe.",
        confirm = DialogAction("I saved them") { recoveryCodes = emptyList() },
        cancel = DialogAction("Copy all") { clipboard.setText(AnnotatedString(recoveryCodes.joinToString("\n"))) },
    ) {
        LazyColumn {
            items(recoveryCodes) { code -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(code, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)); IconButton({ clipboard.setText(AnnotatedString(code)) }) { Icon(Icons.Rounded.ContentCopy, "Copy code") } } }
        }
    }
}

@Composable
private fun AppearanceSettingsScreen(platform: PlatformInfo, preferences: DevicePreferences, update: (DevicePreferences) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    var showNavigation by remember { mutableStateOf(false) }
    var showPlacement by remember { mutableStateOf(false) }
    val isIos = platform.name.isIosPlatformName()
    val isIpad = platform.isIpad()
    val navigationStyles = if (isIos) {
        listOf(NavigationStyle.Adaptive, NavigationStyle.Expanded, NavigationStyle.Classic)
    } else {
        NavigationStyle.entries
    }
    val effectiveNavigationStyle = preferences.navigationStyle.takeUnless {
        isIos && it == NavigationStyle.Compact
    } ?: NavigationStyle.Adaptive
    val displayedNavigationStyle = if (isIpad && effectiveNavigationStyle == NavigationStyle.Adaptive) {
        NavigationStyle.Classic
    } else {
        effectiveNavigationStyle
    }
    SettingsPage("Appearance & layout", onBack, modifier) {
        SettingsGroup("Color") {
            // Informational: the value sits in the trailing slot so the row doesn't look like a dead link.
            Row(Modifier.searchTarget(Setting.Theme).fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Setting.Theme.title, style = SettingsTitleStyle, modifier = Modifier.weight(1f))
                Text("Dark", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp))
                Spacer(Modifier.width(28.dp))
            }
            SettingsToggle(Setting.AmoledBlack, "Pure black backgrounds for OLED screens", preferences.amoledBlack) { update(preferences.copy(amoledBlack = it)) }
            AccentColorRow(preferences.accentColor) { update(preferences.copy(accentColor = it)) }
            SettingsToggle(Setting.ReduceAnimations, "Simpler transitions and motion", preferences.reduceAnimations) { update(preferences.copy(reduceAnimations = it)) }
        }
        SettingsGroup("Display") {
            Row(Modifier.searchTarget(Setting.AppLanguage).fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Setting.AppLanguage.title, style = SettingsTitleStyle, modifier = Modifier.weight(1f))
                Text("System default", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp))
                Spacer(Modifier.width(28.dp))
            }
            SettingsToggle(Setting.PosterTitles, "Show titles under posters", preferences.posterTitles) { update(preferences.copy(posterTitles = it)) }
            SettingsToggle(Setting.PosterRatings, "Show the IMDb rating when a catalog includes it", preferences.posterRatings) { update(preferences.copy(posterRatings = it)) }
            SettingsToggle(Setting.HomeBanner, "Show large titles at the top of Home", preferences.homeHero) { update(preferences.copy(homeHero = it)) }
            SettingsValueAction(Setting.NavigationStyle, displayedNavigationStyle.label) { showNavigation = true }
            SettingsValueAction(Setting.NavigationPlacement, if (preferences.railOnTablets) "Left rail" else "Bottom bar") { showPlacement = true }
        }
        SettingsGroup("Continue Watching") {
            SettingsToggle(Setting.PosterCards, "Show posters instead of wide pictures on Home", preferences.continuePosters) { update(preferences.copy(continuePosters = it)) }
            SettingsToggle(Setting.UpcomingRow, "Move episodes that are not out yet to their own row on Home", preferences.upcomingRow) { update(preferences.copy(upcomingRow = it)) }
            SettingsToggle(Setting.BlurEpisodes, "Hide the picture of an episode until you start it. Posters stay clear", preferences.blurEpisodes) { update(preferences.copy(blurEpisodes = it)) }
        }
    }
    if (showNavigation) ConduitDialog("Navigation style", onDismiss = { showNavigation = false }, cancel = null) {
        navigationStyles.forEach { style -> DialogChoice(style.label, style == displayedNavigationStyle, style.description) { update(preferences.copy(navigationStyle = style)); showNavigation = false } }
    }
    if (showPlacement) ConduitDialog("Navigation placement", onDismiss = { showPlacement = false }, message = "Applies on tablets and other large screens. Small windows always use the bottom bar.", cancel = null) {
        listOf(
            false to "Bottom bar",
            true to "Left rail",
        ).forEach { (rail, label) ->
            DialogChoice(label, rail == preferences.railOnTablets) { update(preferences.copy(railOnTablets = rail)); showPlacement = false }
        }
    }
}

@Composable
private fun ContentSettingsScreen(onBack: () -> Unit, onAddons: () -> Unit, onHomeRows: () -> Unit, onCollections: (() -> Unit)?, preferences: DevicePreferences, update: (DevicePreferences) -> Unit, modifier: Modifier) = SettingsPage("Content & discovery", onBack, modifier) {
    SettingsGroup("Sources") { SettingsAction(Setting.Addons, "Install, order, and manage Stremio add-ons", onClick = onAddons) }
    SettingsGroup("Discovery") {
        onCollections?.let { SettingsAction(Setting.Collections, "Put catalogs and titles together in one row", onClick = it) }
        SettingsAction(Setting.HomeRows, "Order, rename, and hide catalogs on Home", onClick = onHomeRows)
    }
    EpisodeNotificationSettings(preferences, update)
}

/** Edits the profile's home catalog rows locally; Save sends them to the server. */
@Composable
private fun HomeRowsSettingsScreen(
    profile: ProfileSummary?,
    addons: List<InstalledAddonSummary>,
    api: ConduitApi,
    state: AppState,
    account: AccountStatus.SignedIn,
    onBack: () -> Unit,
    onProfilesChanged: (String?) -> Unit,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val saved = profile?.homeRows.orEmpty()
    val savedRows = remember(addons, saved) { arrangeHomeRows(addons, saved) }
    var rows by remember(profile?.id, addons) { mutableStateOf(savedRows) }
    var renaming by remember { mutableStateOf<HomeRow?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var liveTv by remember(profile?.id, profile?.liveTv) { mutableStateOf(profile?.liveTv) }
    val dirty = liveTv != profile?.liveTv || homeRowSettings(rows, saved) != homeRowSettings(savedRows, saved)
    fun move(index: Int, offset: Int) {
        rows = rows.toMutableList().apply { add(index + offset, removeAt(index)) }
    }
    val shown = rows.count { it.enabled }

    SettingsPage("Home rows", onBack, modifier) {
        liveTv?.let { SettingsToggle(Setting.ShowLiveTv, "Move live catalogs into a separate tab", it) { value -> liveTv = value } }
        SettingsGroup("Home rows", divided = false) {
            // The buttons go below the count when the text is large.
            FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text("$shown of ${rows.size} shown", Modifier.weight(1f).padding(end = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConduitButton(DialogAction(Setting.ShowAllRows.title, enabled = shown < rows.size) { rows = rows.map { it.copy(enabled = true) } }, Modifier.searchTarget(Setting.ShowAllRows), small = true)
                    ConduitButton(DialogAction(Setting.HideAllRows.title, enabled = shown > 0) { rows = rows.map { it.copy(enabled = false) } }, Modifier.searchTarget(Setting.HideAllRows), small = true)
                    ConduitButton(DialogAction(Setting.ResetRows.title) { rows = arrangeHomeRows(addons) }, Modifier.searchTarget(Setting.ResetRows), small = true)
                }
            }
            if (rows.isEmpty()) Text("No enabled add-on offers home catalogs.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            LookaheadScope { Column { rows.forEachIndexed { index, row -> key(row.key) {
                HorizontalDivider(color = Color.White.copy(.06f))
                Row(Modifier.slideInOrder(this@LookaheadScope).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { move(index, -1) }, enabled = index > 0) { Icon(Icons.Rounded.ArrowUpward, "Move ${row.title} up") }
                    IconButton(onClick = { move(index, 1) }, enabled = index < rows.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Move ${row.title} down") }
                    Column(Modifier.weight(1f).clickable(onClickLabel = "Rename") { renaming = row }.padding(vertical = 10.dp)) {
                        Text(row.title, fontWeight = FontWeight.Medium, color = if (row.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (row.title == row.defaultTitle) row.addonName else "${row.addonName} · ${row.defaultTitle}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ConduitSwitch(checked = row.enabled, onCheckedChange = { enabled -> rows = rows.map { if (it.key == row.key) it.copy(enabled = enabled) else it } })
                }
            } } } }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        ConduitButton(
            DialogAction("Save", enabled = dirty, busy = saving) {
                val endpoint = state.endpoint ?: return@DialogAction
                val profileId = profile?.id ?: return@DialogAction
                scope.launch {
                    saving = true
                    error = null
                    runCatching { api.updateHomeRows(endpoint.baseUrl, account.session.token, profileId, homeRowSettings(rows, saved), liveTv) }
                        .onSuccess { onProfilesChanged(null) }
                        .onFailure { error = it.message ?: "Unable to save home rows" }
                    saving = false
                }
            },
            Modifier.fillMaxWidth(), main = true, minHeight = PrimaryButtonHeight,
        )
    }
    renaming?.let { target ->
        var title by remember(target.key) { mutableStateOf(target.title) }
        ConduitDialog(
            "Rename row",
            onDismiss = { renaming = null },
            confirm = DialogAction("Done") {
                rows = rows.map { if (it.key == target.key) it.copy(title = title.trim().ifEmpty { target.defaultTitle }) else it }
                renaming = null
            },
        ) {
            ConduitField(title, { title = it.take(120) }, "Name", Modifier.fillMaxWidth(), placeholder = target.defaultTitle, note = "Leave empty to use ${target.defaultTitle}", showLabel = false)
        }
    }
}

@Composable
internal fun PlaybackSettingsScreen(platform: PlatformInfo, preferences: DevicePreferences, update: (DevicePreferences) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    var picker by remember { mutableStateOf<String?>(null) }
    var enginePicker by remember { mutableStateOf(false) }
    var resumePicker by remember { mutableStateOf(false) }
    var sourceFallbackPicker by remember { mutableStateOf(false) }
    var showSkipButtonPosition by remember { mutableStateOf(false) }
    val support = SettingsSupport(platform, preferences)
    SettingsPage("Playback", onBack, modifier) {
        SettingsGroup("Player") {
            if (support.has(Setting.PlayerEngine)) {
                SettingsToggle(Setting.ExternalPlayer, "Open direct sources in VLC, mpv, or another app", preferences.externalPlayer) { update(preferences.copy(externalPlayer = it)) }
                SettingsValueAction(Setting.PlayerEngine, preferences.androidPlaybackEngine.label) { enginePicker = true }
            }
            SettingsValueAction(Setting.ResumeBehavior, preferences.resumeBehavior.label) { resumePicker = true }
            SettingsToggle(Setting.ResumeOnReopen, "After the app closes during playback", preferences.resumeOnReopen) { update(preferences.copy(resumeOnReopen = it)) }
            if (support.has(Setting.MixAudio)) {
                SettingsToggle(
                    Setting.MixAudio,
                    "Lock screen and Control Center controls are unavailable while enabled.",
                    preferences.mixAudioWithOtherApps,
                ) { update(preferences.copy(mixAudioWithOtherApps = it)) }
            }
        }
        SettingsGroup("Streams") {
            SettingsValueAction(Setting.SourceFallback, sourceFallbackLabel(preferences.sourceFallbackTries)) { sourceFallbackPicker = true }
            SettingsToggle(Setting.ReuseStream, "Start with the stream you picked last time", preferences.autoSelectSavedStreams) { update(preferences.copy(autoSelectSavedStreams = it)) }
            SettingsToggle(Setting.AutoPickNext, "Choose sources for Next and queued items", preferences.autoSelectNextStreams) { update(preferences.copy(autoSelectNextStreams = it)) }
        }
        SettingsGroup("Controls") {
            SettingsToggle(Setting.TranslucentPanels, "Show the video behind Audio, Subtitles, and Playback info", preferences.translucentPlayerPanels) { update(preferences.copy(translucentPlayerPanels = it)) }
            SettingsToggle(Setting.CompactControls, "Keep track controls in an expandable strip", preferences.compactPlayerControls) { update(preferences.copy(compactPlayerControls = it)) }
            SettingsToggle(Setting.SkipSegments, "Show skip buttons when timestamps exist", preferences.skipSegments) { update(preferences.copy(skipSegments = it)) }
            if (support.has(Setting.SkipButtonPosition)) {
                SettingsValueAction(Setting.SkipButtonPosition, preferences.skipButtonPosition.label) { showSkipButtonPosition = true }
            }
            SettingsToggle(Setting.MiniplayerOnBack, "Minimize instead of closing on Back", preferences.miniplayerOnBack) { update(preferences.copy(miniplayerOnBack = it)) }
            SettingsToggle(Setting.TouchGestures, "Double-tap seeking and player gestures", preferences.touchGestures) { update(preferences.copy(touchGestures = it)) }
            SettingsToggle(Setting.BrightnessVolumeSwipes, "Left side for brightness, right side for volume", preferences.brightnessVolumeSwipes, enabled = preferences.touchGestures) { update(preferences.copy(brightnessVolumeSwipes = it)) }
            SettingsToggle(Setting.HoldToSpeed, "Hold the video to play faster", preferences.holdToSpeed) { update(preferences.copy(holdToSpeed = it)) }
        }
        SettingsGroup("Audio & subtitles") {
            SettingsValueAction(Setting.AudioLanguage, languagePreferenceLabel(preferences.preferredAudioLanguage)) { picker = "audio" }
            SettingsValueAction(Setting.SubtitleLanguage, languagePreferenceLabel(preferences.preferredSubtitleLanguage)) { picker = "subtitle" }
            SettingsValueAction(Setting.SecondarySubtitleLanguage, preferences.secondarySubtitleLanguage?.let(::languagePreferenceLabel) ?: "None") { picker = "secondary-subtitle" }
            SettingsToggle(Setting.ForcedSubtitles, "Only show subtitles for dialogue in another language", preferences.forcedSubtitlesOnly) { update(preferences.copy(forcedSubtitlesOnly = it)) }
            SubtitleStyleControls(
                style = preferences.subtitleStyle,
                onChange = { update(preferences.copy(subtitleStyle = it)) },
                modifier = Modifier.padding(vertical = 10.dp),
            )
        }
        SettingsGroup("Autoplay") {
            SettingsToggle(Setting.ContinuePlayback, "Start the next queued item or episode when playback ends", preferences.autoplayNextEpisode) { update(preferences.copy(autoplayNextEpisode = it)) }
            SettingsToggle(Setting.StillWatching, "Stop after three episodes in a row with no input", preferences.askIfStillWatching) { update(preferences.copy(askIfStillWatching = it)) }
        }
        SettingsGroup("P2P streaming") {
            SettingsToggle(Setting.AllowP2p, if (p2pAvailable) "Master permission for peer-to-peer playback and downloads on this device" else "Not available in this build", preferences.p2pEnabled && p2pAvailable, enabled = p2pAvailable) { update(preferences.copy(p2pEnabled = it)) }
            if (support.has(Setting.TorrentCache)) TorrentSettings(support, update)
            if (!p2pAvailable) Text("This distribution does not include a P2P engine. Builds that permit P2P can expose this switch without changing the rest of the playback settings.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 12.dp))
        }
    }
    if (resumePicker) ResumeBehaviorDialog(
        selected = preferences.resumeBehavior,
        onSelect = { update(preferences.copy(resumeBehavior = it)); resumePicker = false },
        onDismiss = { resumePicker = false },
    )
    if (sourceFallbackPicker) ConduitDialog("Try other sources when one fails", onDismiss = { sourceFallbackPicker = false }, cancel = null) {
        SourceFallbackChoices.forEach { tries ->
            DialogChoice(sourceFallbackLabel(tries), tries == preferences.sourceFallbackTries) {
                update(preferences.copy(sourceFallbackTries = tries))
                sourceFallbackPicker = false
            }
        }
    }
    if (showSkipButtonPosition) ConduitDialog("Skip button position", onDismiss = { showSkipButtonPosition = false }, cancel = null) {
        SkipButtonPosition.entries.forEach { position ->
            DialogChoice(position.label, position == preferences.skipButtonPosition, position.description) {
                update(preferences.copy(skipButtonPosition = position))
                showSkipButtonPosition = false
            }
        }
    }
    picker?.let { activePicker ->
        val title = when (activePicker) {
            "audio" -> "Preferred audio language"
            "subtitle" -> "Primary subtitle language"
            else -> "Secondary subtitle language"
        }
        val selected = when (activePicker) {
            "audio" -> preferences.preferredAudioLanguage
            "subtitle" -> preferences.preferredSubtitleLanguage
            else -> preferences.secondarySubtitleLanguage ?: "None"
        }
        ConduitDialog(title, onDismiss = { picker = null }, cancel = null) {
            val options = if (activePicker == "secondary-subtitle") listOf("None" to "None") + languagePreferenceOptions else languagePreferenceOptions
            val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
            LazyColumn(Modifier.heightIn(max = 360.dp), state = rememberLazyListState(selectedIndex)) {
                items(options.size) { index ->
                    val (language, label) = options[index]
                    DialogChoice(label, selected == language) {
                        update(when (activePicker) {
                            "audio" -> preferences.copy(preferredAudioLanguage = language)
                            "subtitle" -> preferences.copy(preferredSubtitleLanguage = language)
                            else -> preferences.copy(secondarySubtitleLanguage = language.takeUnless { it == "None" })
                        })
                        picker = null
                    }
                }
            }
        }
    }
    if (enginePicker) ConduitDialog("Player engine", onDismiss = { enginePicker = false }, cancel = null) {
        AndroidPlaybackEngine.entries.forEach { engine ->
            DialogChoice(engine.label, engine == preferences.androidPlaybackEngine, engine.description) {
                update(preferences.copy(androidPlaybackEngine = engine))
                enginePicker = false
            }
        }
    }
}

@Composable
internal fun AdvancedSettingsScreen(platform: PlatformInfo, preferences: DevicePreferences, update: (DevicePreferences) -> Unit, onBack: () -> Unit, onDiagnostics: () -> Unit, modifier: Modifier) = SettingsPage("Advanced settings", onBack, modifier) {
    var readAheadPicker by remember { mutableStateOf(false) }
    SettingsGroup("Playback") {
        SettingsValueAction(Setting.ReadAhead, preferences.readAheadSeconds?.let { "$it seconds" } ?: "Automatic") { readAheadPicker = true }
        if (SettingsSupport(platform, preferences).has(Setting.HardwareDecoding)) {
            SettingsToggle(
                Setting.HardwareDecoding,
                if (platform.name.isIosPlatformName()) "Use the device video decoder. Applies to the next playback." else "Applies to libmpv, including automatic fallback. Changes apply to the next playback.",
                preferences.hardwareDecoding,
            ) { update(preferences.copy(hardwareDecoding = it)) }
        }
    }
    if (readAheadPicker) ReadAheadDialog(
        seconds = preferences.readAheadSeconds,
        onSave = { update(preferences.copy(readAheadSeconds = it)); readAheadPicker = false },
        onDismiss = { readAheadPicker = false },
    )
    SettingsGroup("Startup") { SettingsToggle(Setting.RememberProfile, "Return to the profile used on this device", preferences.rememberLastProfile) { update(preferences.copy(rememberLastProfile = it)) } }
    SettingsGroup("Cache") { ListItem(modifier = Modifier.searchTarget(Setting.ContinueWatchingCache), headlineContent = { Text(Setting.ContinueWatchingCache.title) }, supportingContent = { Text("Viewing progress currently comes directly from your server; there is no separate local cache to clear") }, colors = ListItemDefaults.colors(containerColor = Color.Transparent)) }
    SettingsGroup("Diagnostics") { SettingsToggle(Setting.DebugLogging, "Collect additional local diagnostic information", preferences.debugLogging) { update(preferences.copy(debugLogging = it)) }; SettingsAction(Setting.DebugLogs, "Playback, stream, and app diagnostics", onClick = onDiagnostics) }
}

@Composable
private fun DebugLogsScreen(
    platform: PlatformInfo,
    server: String?,
    profile: String?,
    addonCount: Int,
    debugLogging: Boolean,
    shareText: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) = SettingsPage("Debug Logs", onBack, modifier) {
    val clipboard = LocalClipboardManager.current
    val entries by DiagnosticLogStore.entries.collectAsState()
    var categoryFilter by remember { mutableStateOf("All") }
    var levelFilter by remember { mutableStateOf<DiagnosticLevel?>(null) }
    val categories = remember(entries) {
        listOf("All") + entries.asSequence().map(DiagnosticLogEntry::categoryGroup).distinct().sorted()
    }
    val filtered = remember(entries, categoryFilter, levelFilter) {
        entries.filter { entry ->
            (categoryFilter == "All" || entry.categoryGroup == categoryFilter) &&
                (levelFilter == null || entry.level == levelFilter)
        }
    }
    val visibleEntries = remember(filtered) { filtered.takeLast(80) }
    val reproductionText = {
        buildString {
            appendLine("Conduit mobile diagnostic export")
            appendLine("Platform: ${platform.name} ${platform.version} (${platform.device})")
            appendLine("Debug logging: ${if (debugLogging) "enabled" else "disabled"}")
            appendLine("Filters: category=$categoryFilter level=${levelFilter?.label ?: "All"}")
            appendLine()
            append(DiagnosticLogStore.copyText(filtered))
        }
    }

    SettingsGroup("Category", divided = false) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
            items(categories) { category ->
                FilterChip(
                    selected = categoryFilter == category,
                    onClick = { categoryFilter = category },
                    label = { Text(category) },
                )
            }
        }
        HorizontalDivider(color = Color.White.copy(.06f))
        Text("LEVEL", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
            item {
                FilterChip(
                    selected = levelFilter == null,
                    onClick = { levelFilter = null },
                    label = { Text("All") },
                )
            }
            items(DiagnosticLevel.entries) { level ->
                FilterChip(
                    selected = levelFilter == level,
                    onClick = { levelFilter = level },
                    label = { Text(level.label) },
                )
            }
        }
    }

    SettingsGroup("Logs", divided = false) {
        UnlistedAction(
            title = "Copy Logs to Clipboard",
            description = "Copy filtered current logs and previous sessions",
            onClick = { clipboard.setText(AnnotatedString(DiagnosticLogStore.copyText(filtered))) },
        )
        HorizontalDivider(color = Color.White.copy(.06f))
        UnlistedAction(
            title = "Share Logs",
            description = "Send filtered current logs and previous sessions",
            onClick = { shareText(DiagnosticLogStore.copyText(filtered)) },
        )
        HorizontalDivider(color = Color.White.copy(.06f))
        UnlistedAction(
            title = "Copy Reproduction",
            description = "Copy device context and the filtered logs",
            onClick = { clipboard.setText(AnnotatedString(reproductionText())) },
        )
        HorizontalDivider(color = Color.White.copy(.06f))
        UnlistedAction(
            title = "Clear Logs",
            description = "Clear current and previous session logs",
            destructive = true,
            onClick = { DiagnosticLogStore.clear() },
        )
        if (visibleEntries.isNotEmpty()) {
            HorizontalDivider(color = Color.White.copy(.06f))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                visibleEntries.forEach { entry ->
                    Text(
                        entry.formatted,
                        color = if (entry.level == DiagnosticLevel.Error) {
                            MaterialTheme.colorScheme.error
                        } else if (entry.level == DiagnosticLevel.Warn) {
                            Color(0xFFFFC857)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        }
        Text(
            "Showing latest ${visibleEntries.size} of ${filtered.size} filtered logs · ${entries.size}/${DiagnosticLogStore.maxEntries} retained",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "UTC timestamps. Current and two previous sessions are stored locally. Debug logging is ${if (debugLogging) "enabled" else "disabled"}.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    SettingsGroup("App context") {
        listOf(
            "Device" to "${platform.name} ${platform.version} · ${platform.device}",
            "Server" to (server ?: "Not connected"),
            "Profile" to (profile ?: "None"),
            "Add-ons" to addonCount.toString(),
        ).forEachIndexed { index, (label, value) ->
            ListItem(
                headlineContent = { Text(label) },
                supportingContent = { Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
    }
}

@Composable
private fun InformationalSettingsScreen(title: String, heading: String, paragraphs: List<String>, onBack: () -> Unit, modifier: Modifier, showTmdb: Boolean = false) = SettingsPage(title, onBack, modifier) {
    val uriHandler = LocalUriHandler.current
    SettingsGroup(heading) { paragraphs.forEachIndexed { index, paragraph ->
        val isLink = paragraph.startsWith("https://")
        Row(Modifier.fillMaxWidth().then(if (isLink) Modifier.clickable { uriHandler.openUri(paragraph) } else Modifier).padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(paragraph.removePrefix("https://"), color = if (isLink) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, textDecoration = if (isLink) androidx.compose.ui.text.style.TextDecoration.Underline else null)
            if (isLink) Icon(Icons.Rounded.OpenInNew, "Open externally", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 10.dp))
        }
    } }
    if (showTmdb) SettingsGroup("Movie and TV data") {
        Column(Modifier.fillMaxWidth().clickable { uriHandler.openUri("https://www.themoviedb.org") }.padding(vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TmdbLogo()
            Text(TMDB_NOTICE, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private sealed interface ProfileRoute {
    data object Settings : ProfileRoute
    data object Overview : ProfileRoute
    data object Calendar : ProfileRoute
    data object Switcher : ProfileRoute
    data object Create : ProfileRoute
    data object Addons : ProfileRoute
    data object History : ProfileRoute
    data object Account : ProfileRoute
    data object Appearance : ProfileRoute
    data object Content : ProfileRoute
    data object Playback : ProfileRoute
    data object Advanced : ProfileRoute
    data object Integrations : ProfileRoute
    data object Supporters : ProfileRoute
    data object Privacy : ProfileRoute
    data object Licenses : ProfileRoute
    data object Data : ProfileRoute
    data object Diagnostics : ProfileRoute
    data object HomeRows : ProfileRoute
    data object Collections : ProfileRoute
    data class EditCollection(val collection: MediaCollection) : ProfileRoute
    data class Edit(val profile: ProfileSummary) : ProfileRoute
}

/** Where Back leads, or null from the settings page itself. */
private fun ProfileRoute.parent(): ProfileRoute? = when (this) {
    ProfileRoute.Settings -> null
    ProfileRoute.Calendar,
    ProfileRoute.Switcher,
    is ProfileRoute.Edit -> ProfileRoute.Overview
    ProfileRoute.Create -> ProfileRoute.Switcher
    ProfileRoute.Diagnostics -> ProfileRoute.Advanced
    ProfileRoute.HomeRows,
    ProfileRoute.Collections -> ProfileRoute.Content
    is ProfileRoute.EditCollection -> ProfileRoute.Collections
    ProfileRoute.Overview,
    ProfileRoute.History,
    ProfileRoute.Data,
    ProfileRoute.Addons,
    ProfileRoute.Account,
    ProfileRoute.Appearance,
    ProfileRoute.Content,
    ProfileRoute.Playback,
    ProfileRoute.Advanced,
    ProfileRoute.Integrations,
    ProfileRoute.Supporters,
    ProfileRoute.Privacy,
    ProfileRoute.Licenses -> ProfileRoute.Settings
}

@Composable
private fun WatchHistoryScreen(
    snapshot: ProfileSnapshot?,
    api: ConduitApi,
    onBack: () -> Unit,
    onSelect: (CatalogItem, String?) -> Unit,
    onMutation: suspend (ProfileMutation) -> Result<Unit>,
    modifier: Modifier,
    syncState: ProfileSyncState,
    onRetry: () -> Unit,
) {
    var actionTarget by remember { mutableStateOf<MediaActionTarget?>(null) }
    val watched = snapshot?.history.orEmpty()
    val allowed = rememberAllowed(watched, ProgressSummary::rated)
    val history = progressHistoryForDisplay(allowed.items)
    val metadataCache = rememberWatchMetadataCache(api, snapshot?.addons.orEmpty())
    Column(modifier.fillMaxSize()) {
        ProfileHeader(stringResource(Res.string.history_title), onBack)
        SyncStatusRow(syncState, onRetry)
        when {
            snapshot == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            history.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(if (watched.isEmpty()) stringResource(Res.string.history_empty) else allowed.notice, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(170.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                items(history, key = ::progressEpisodeUiKey) { progress ->
                    val item = CatalogItem(progress.mediaId, progress.mediaType, progress.name, poster = progress.poster)
                    RichProgressCard(
                        progress = progress,
                        metadataCache = metadataCache,
                        offline = syncState.offline,
                        onClick = { onSelect(item, progress.videoId) },
                        onActions = { actionTarget = MediaActionTarget(item, MediaActionContext.History, progress) },
                    )
                }
            }
        }
    }
    MediaActionSheet(
        target = actionTarget,
        snapshot = snapshot,
        onDismiss = { actionTarget = null },
        onPlay = { onSelect(it.item, it.progress?.videoId) },
        onDetails = { onSelect(it.item, null) },
        onMutation = onMutation,
    )
}

@Composable
private fun MobileBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    safeArea: Boolean = false,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            // In the safe area it shares the pinned header's arrow position; the scrim is a 40dp circle inside the 48dp target.
            .then(if (safeArea) Modifier.statusBarsPadding().padding(start = 6.dp, top = 5.dp) else Modifier)
            .drawBehind { drawCircle(background, radius = 20.dp.toPx()) },
    ) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = tint)
    }
}

@Composable
internal fun ProfileHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 0.dp, end = PageGutter, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // The arrow glyph's own inset puts its stroke on the 16dp gutter.
        MobileBackButton(onClick = onBack)
        Spacer(Modifier.width(8.dp))
        // Inline with the back arrow, so a step below the 26sp flush-left titles.
        Text(title, style = PageTitleStyle.copy(fontSize = 22.sp, lineHeight = 28.sp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ProfileAvatar(profile: ProfileSummary?, size: Int, modifier: Modifier = Modifier, edit: Boolean = false) {
    val color = profile?.avatarColor?.let(::profileColor) ?: MaterialTheme.colorScheme.primary
    Box(modifier.size(size.dp)) {
        Surface(shape = CircleShape, color = color, contentColor = if (color.luminance() > .45f) Color.Black else Color.White, modifier = Modifier.fillMaxSize()) {
            if (!profile?.avatarUrl.isNullOrBlank()) AsyncImage(profile?.avatarUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Box(contentAlignment = Alignment.Center) { Text(profile?.name?.take(1)?.uppercase() ?: "P", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        }
        if (edit) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.BottomEnd).size(28.dp)) {
            Icon(Icons.Rounded.Edit, null, Modifier.padding(6.dp), tint = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

internal fun profileColor(hex: String): Color = runCatching {
    Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt())
}.getOrDefault(Color(0xFFFFC107))

@Composable
private fun ProfileOverviewScreen(profile: ProfileSummary?, snapshot: ProfileSnapshot?, upcomingTitles: Int?, onBack: () -> Unit, onSwitch: () -> Unit, onEdit: () -> Unit, onOpenCalendar: () -> Unit, modifier: Modifier) {
    val upcoming = upcomingTitles?.toString() ?: "—"
    val openCalendar = Modifier.focusRing().clip(RoundedCornerShape(12.dp))
        .clickable(onClickLabel = stringResource(Res.string.calendar_open), role = Role.Button, onClick = onOpenCalendar)
    val continued = snapshot?.continueWatching?.distinctBy { "${it.mediaType}:${it.mediaId}" }?.size ?: 0
    val library = snapshot?.library?.size ?: 0
    val completed = snapshot?.progress?.filter { it.watched }?.distinctBy { "${it.mediaType}:${it.mediaId}" }?.size ?: 0
    val trackedMs = snapshot?.progress.orEmpty()
        .distinctBy { it.videoId }
        .sumOf { progress ->
            val validDuration = progress.durationMs.takeIf { it in 1..21_600_000 }
            when {
                progress.watched && validDuration != null -> validDuration
                validDuration != null -> progress.positionMs.coerceIn(0, validDuration)
                else -> 0L
            }
        }
    val trackedTime = when {
        trackedMs <= 0 -> "—"
        trackedMs >= 3_600_000 -> "${trackedMs / 3_600_000} h"
        else -> "${trackedMs / 60_000} m"
    }
    Column(modifier.fillMaxSize()) {
        ProfileHeader("Profile", onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 130.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Row(Modifier.padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ConduitButton(DialogAction(Setting.SwitchProfile.title, icon = Icons.Rounded.People, onClick = onSwitch), Modifier.weight(1f), main = true, minHeight = PrimaryButtonHeight)
            ConduitButton(DialogAction(Setting.EditProfile.title, icon = Icons.Rounded.Edit, onClick = onEdit), Modifier.weight(1f), minHeight = PrimaryButtonHeight)
        } }
        item { Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(horizontal = 10.dp).fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) { ProfileAvatar(profile, 76); Spacer(Modifier.width(16.dp)); Column { Text("${profile?.name ?: "Your"}'s profile", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text("Your viewing activity and saved content", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(Triple("$continued", "Continue", Modifier), Triple("$library", "Library", Modifier), Triple(upcoming, "Upcoming", openCalendar)).forEach { (value, label, tap) -> Surface(color = Color.White.copy(.07f), shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).then(tap)) { Column(Modifier.padding(12.dp)) { Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Text(label, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) } } } }
            }
        } }
        item { Text("Overview", modifier = Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                listOf(StatCardData("$continued", "Continue watching", "Titles currently in progress", Icons.Rounded.PlayArrow), StatCardData("$completed", "Completed", "Movies and series you finished", Icons.Rounded.Favorite)),
                listOf(StatCardData("$library", "Library", "Titles saved to your library", Icons.Rounded.VideoLibrary), StatCardData(trackedTime, "Tracked progress", "Unique video checkpoints", Icons.Rounded.AutoAwesome)),
                listOf(StatCardData("${snapshot?.progress?.take(7)?.size ?: 0}", "Recent activity", "Latest history entries", Icons.Rounded.Notifications), StatCardData(upcoming, "Upcoming", "Titles with releases to come", Icons.Rounded.Event, openCalendar)),
            ).forEach { pair -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { pair.forEach { StatCard(it, Modifier.weight(1f).then(it.tap)) } } }
        } }
        }
    }
}

private data class StatCardData(val value: String, val title: String, val detail: String, val icon: ImageVector, val tap: Modifier = Modifier)
@Composable private fun StatCard(data: StatCardData, modifier: Modifier) { Surface(color = Color.White.copy(.065f), shape = RoundedCornerShape(12.dp), modifier = modifier.height(154.dp)) { Column(Modifier.padding(16.dp)) { Row(verticalAlignment = Alignment.CenterVertically) { Text(data.value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); Icon(data.icon, null, tint = MaterialTheme.colorScheme.primary) }; Spacer(Modifier.height(12.dp)); Text(data.title, style = MaterialTheme.typography.titleMedium); Text(data.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) } } }

@Composable
private fun ProfileSwitcherScreen(profiles: List<ProfileSummary>, active: ProfileSummary?, onBack: () -> Unit, onEdit: (ProfileSummary) -> Unit, onCreate: () -> Unit, onSelect: (ProfileSummary) -> Unit, modifier: Modifier) {
    var managing by remember { mutableStateOf(false) }
    Column(modifier.background(Brush.verticalGradient(listOf(Color(0xFF171706), Color.Black)))) {
        ProfileHeader("Who's watching?", onBack)
        LazyVerticalGrid(columns = GridCells.Fixed(2), modifier = Modifier.weight(1f), contentPadding = PaddingValues(28.dp), horizontalArrangement = Arrangement.spacedBy(26.dp), verticalArrangement = Arrangement.spacedBy(30.dp)) {
            items(profiles, key = { it.id }) { profile -> Column(Modifier.clickable { if (managing) onEdit(profile) else onSelect(profile) }, horizontalAlignment = Alignment.CenterHorizontally) { ProfileAvatar(profile, 116, edit = managing); Spacer(Modifier.height(10.dp)); Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Text(profile.name, fontWeight = if (profile.id == active?.id) FontWeight.Bold else FontWeight.Medium, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false)); if (profile.lock != null) ProfileLockIcon(size = 14.dp) } } }
            item { Column(Modifier.clickable(onClick = onCreate), horizontalAlignment = Alignment.CenterHorizontally) { Surface(shape = CircleShape, color = Color.White.copy(.06f), border = BorderStroke(2.dp, Color.White.copy(.18f)), modifier = Modifier.size(116.dp)) { Icon(Icons.Rounded.Add, Setting.AddProfile.title, Modifier.padding(35.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }; Spacer(Modifier.height(10.dp)); Text(Setting.AddProfile.title, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium) } }
        }
        ConduitButton(DialogAction(if (managing) "Done" else Setting.ManageProfiles.title) { managing = !managing }, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 112.dp).searchTarget(Setting.ManageProfiles).widthIn(min = 210.dp))
    }
}

@Composable
private fun ProfileEditorScreen(profile: ProfileSummary?, active: ProfileSummary?, api: ConduitApi, state: AppState, account: AccountStatus.SignedIn, onBack: () -> Unit, onSaved: (String?) -> Unit, onProfileDataChanged: () -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope(); var name by remember { mutableStateOf(profile?.name.orEmpty()) }; var kids by remember { mutableStateOf(profile?.isKids ?: false) }; var ageLimit by remember { mutableStateOf(profile?.ratingLimit) }; var color by remember { mutableStateOf(profile?.avatarColor ?: "#FFC107") }; var url by remember { mutableStateOf(profile?.avatarUrl.orEmpty()) }; var avatarMode by remember { mutableStateOf(if (profile?.avatarUrl.isNullOrBlank()) "color" else "image") }; var saving by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    val colors = listOf("#FFC107", "#FF8F00", "#E53935", "#8E24AA", "#3949AB", "#039BE5", "#00897B", "#43A047")
    val profiles = account.bootstrap.addonProfiles(profile)
    // The route holds the profile as it was opened; a link or copy changes the one on the server.
    val target = profile?.let { opened -> profiles.firstOrNull { it.id == opened.id } ?: opened }
    var newAddons by remember { mutableStateOf<AddonChoice?>(null) }
    val locks = LocalProfileLocks.current
    var parentalPin by remember { mutableStateOf("") }
    val limitFields = ratingLimitFields(account.bootstrap, target, kids, ageLimit)
    val asksForPin = needsParentalPin(account.bootstrap, target, kids, limitFields.isNotEmpty())
    val preview = ProfileSummary(profile?.id ?: "new", name.ifBlank { "P" }, kids, false, color.takeIf { avatarMode == "color" }, url.trim().ifBlank { null }.takeIf { avatarMode == "image" })
    Column(modifier.fillMaxSize()) {
        ProfileHeader(if (profile == null) "Add Profile" else "Edit Profile", onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 130.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Column(Modifier.padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) { ProfileAvatar(preview, 104); Spacer(Modifier.height(10.dp)); Text(name.ifBlank { "New profile" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) } }
        item { Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(horizontal = 10.dp).fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ConduitField(name, { name = it }, Setting.ProfileName.title, Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(Setting.KidsProfile.title, fontWeight = FontWeight.Medium); Text(KIDS_DESCRIPTION, color = MaterialTheme.colorScheme.onSurfaceVariant) }; ConduitSwitch(kids, { kids = it; ageLimit = limitForKids(it) }) }
            AgeLimitField(ageLimit, kids, account.bootstrap.canLimitRatings()) { ageLimit = it }
            if (asksForPin) PinField(parentalPin, "Parental PIN", Modifier.fillMaxWidth()) { parentalPin = it }
            AddonSourceRow(target, profiles, newAddons, api, requireNotNull(state.endpoint).baseUrl, account.session.token) { choice ->
                if (target == null) newAddons = choice
                else { onSaved(null); onProfileDataChanged() }
            }
        } } }
        item { Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(horizontal = 10.dp).fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { Text(Setting.Avatar.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ConduitChip("Profile color", avatarMode == "color") { avatarMode = "color" }; ConduitChip("Custom image", avatarMode == "image") { avatarMode = "image" } }; if (avatarMode == "color") { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { colors.forEach { option -> Surface(shape = CircleShape, color = profileColor(option), border = if (color.equals(option, ignoreCase = true)) BorderStroke(3.dp, Color.White) else null, modifier = Modifier.size(32.dp).clickable { color = option }) {} } }; CustomProfileColorPicker(color = color, onColorChange = { color = it }) } else { ConduitField(url, { url = it }, "Enter an HTTP or HTTPS image link.", Modifier.fillMaxWidth(), placeholder = "https://example.com/avatar.png") } } } }
        item { PinSettingsCard(account, target, active?.id, api, { onSaved(null) }, Modifier.padding(horizontal = 10.dp)) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 18.dp)) } }
        item { ConduitButton(DialogAction(if (profile == null) "Create profile" else "Save changes", busy = saving) { scope.launch { saving = true; error = null; runCatching { val endpoint = requireNotNull(state.endpoint); val pin = parentalPin.takeIf { asksForPin }; require(pin == null || pin.length == PIN_LENGTH) { "Enter the parental PIN" }; val cleanUrl = url.trim().ifBlank { null }.takeIf { avatarMode == "image" }; val cleanColor = color.takeIf { avatarMode == "color" }; require(cleanUrl == null || cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) { "Avatar URL must begin with http:// or https://" }; require(avatarMode != "image" || cleanUrl != null) { "Enter a custom image URL" }; require(name.isNotBlank()) { "Enter a profile name" }; if (profile == null) { val household = account.bootstrap.households.first(); api.createProfile(endpoint.baseUrl, account.session.token, household.id, name, kids, newProfileAddonFields(newAddons, profiles), cleanColor, cleanUrl, pin, limitFields) } else api.updateProfile(endpoint.baseUrl, account.session.token, profile.id, name, kids, cleanColor, cleanUrl, pin, limitFields) }.onSuccess { if (asksForPin) locks?.markOpen(it); onSaved(it.id); onBack() }.onFailure { error = it.message ?: "Unable to save profile" }; saving = false } }, Modifier.padding(horizontal = 10.dp).fillMaxWidth(), main = true, minHeight = PrimaryButtonHeight) }
        }
    }
}

private data class ProfileHsv(val hue: Float, val saturation: Float, val value: Float)

@Composable
private fun CustomProfileColorPicker(color: String, onColorChange: (String) -> Unit) {
    val selected = profileColor(color)
    var hsv by remember(color) { mutableStateOf(selected.toProfileHsv()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Custom color", style = MaterialTheme.typography.labelLarge)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(112.dp)
                .clip(RoundedCornerShape(12.dp))
                .pointerInput(hsv) {
                    detectTapGestures { position ->
                        val saturation = (position.x / size.width).coerceIn(0f, 1f)
                        val value = (1f - position.y / size.height).coerceIn(0f, 1f)
                        hsv = hsv.copy(saturation = saturation, value = value)
                        onColorChange(hsv.toColor().toHex())
                    }
                },
        ) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, hsvToColor(hsv.hue, 1f, 1f))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            val selector = Offset(size.width * hsv.saturation, size.height * (1f - hsv.value))
            drawCircle(Color.Black, radius = 8.dp.toPx(), center = selector)
            drawCircle(Color.White, radius = 6.dp.toPx(), center = selector, style = Stroke(width = 2.dp.toPx()))
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(20.dp)
                .clip(RoundedCornerShape(50))
                .pointerInput(hsv) {
                    detectTapGestures { position ->
                        val hue = (position.x / size.width * 360f).coerceIn(0f, 360f)
                        hsv = hsv.copy(hue = hue)
                        onColorChange(hsv.toColor().toHex())
                    }
                },
        ) {
            drawRect(Brush.horizontalGradient(profileHueColors))
            drawCircle(Color.White, radius = size.height / 2f, center = Offset(size.width * hsv.hue / 360f, size.height / 2f))
            drawCircle(Color.Black, radius = size.height / 2f - 2.dp.toPx(), center = Offset(size.width * hsv.hue / 360f, size.height / 2f), style = Stroke(width = 2.dp.toPx()))
        }
        Text(color.uppercase(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

private val profileHueColors = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)

private fun Color.toProfileHsv(): ProfileHsv {
    val maxChannel = max(red, max(green, blue))
    val minChannel = min(red, min(green, blue))
    val delta = maxChannel - minChannel
    val hue = when {
        delta == 0f -> 0f
        maxChannel == red -> 60f * (((green - blue) / delta) % 6f)
        maxChannel == green -> 60f * ((blue - red) / delta + 2f)
        else -> 60f * ((red - green) / delta + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return ProfileHsv(hue, if (maxChannel == 0f) 0f else delta / maxChannel, maxChannel)
}

private fun ProfileHsv.toColor(): Color = hsvToColor(hue, saturation, value)

private fun hsvToColor(hue: Float, saturation: Float, value: Float): Color {
    val chroma = value * saturation
    val x = chroma * (1f - abs((hue / 60f % 2f) - 1f))
    val match = value - chroma
    val channels = when {
        hue < 60f -> Triple(chroma, x, 0f)
        hue < 120f -> Triple(x, chroma, 0f)
        hue < 180f -> Triple(0f, chroma, x)
        hue < 240f -> Triple(0f, x, chroma)
        hue < 300f -> Triple(x, 0f, chroma)
        else -> Triple(chroma, 0f, x)
    }
    return Color(channels.first + match, channels.second + match, channels.third + match)
}

private fun Color.toHex(): String = "#${hexChannel(red)}${hexChannel(green)}${hexChannel(blue)}"

private fun hexChannel(value: Float): String = (value * 255f).roundToInt().toString(16).uppercase().padStart(2, '0')

internal fun normalizeManifestUrl(value: String): String = value.trim()

/** Open-source notices shown in settings; the Apple build ships a different player stack and license. */
internal fun licenseNotices(platformName: String): List<String> = if (platformName.isIosPlatformName()) {
    listOf(
        "conduit Apple mobile application - GNU GPLv3",
        "MPVKit and bundled libmpv/FFmpeg libraries - see upstream notices",
        "Ktor - Apache License 2.0",
        "Compose Multiplatform - Apache License 2.0",
        "https://www.gnu.org/licenses/gpl-3.0.html",
        "https://github.com/conduit-media/conduit/blob/main/apps/mobile/iosApp/LICENSE",
        "https://github.com/conduit-media/conduit/blob/main/THIRD_PARTY_NOTICES.md",
    )
} else {
    listOf(
        "conduit - MIT License",
        "AndroidX Media3 - Apache License 2.0",
        "Ktor - Apache License 2.0",
        "Compose Multiplatform - Apache License 2.0",
        "Coil - Apache License 2.0",
        "https://github.com/conduit-media/conduit/blob/main/THIRD_PARTY_NOTICES.md",
    )
}

@Composable
private fun AddonManagerScreen(
    profile: ProfileSummary?, sync: ProfileSyncState, api: ConduitApi,
    state: AppState, account: AccountStatus.SignedIn, onBack: () -> Unit,
    onChanged: () -> Unit, onProfilesChanged: () -> Unit, modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val initialAddons = sync.snapshot?.addons.orEmpty()
    var addons by remember(initialAddons) { mutableStateOf(initialAddons) }
    var manifestUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var removeTarget by remember { mutableStateOf<InstalledAddonSummary?>(null) }
    val profiles = account.bootstrap.addonProfiles(profile)
    val source = profile?.let { addonSource(it, profiles) }
    val linked = source != null
    fun runMutation(onSuccess: () -> Unit = {}, block: suspend (String, String, String) -> Unit) {
        val endpoint = state.endpoint ?: return
        val profileId = profile?.id ?: return
        scope.launch {
            busy = true; error = null
            runCatching {
                block(endpoint.baseUrl, account.session.token, profileId)
                addons = api.synchronizeProfile(endpoint.baseUrl, account.session.token, profileId).addons
                onChanged()
                onSuccess()
            }.onFailure { error = it.message ?: "Unable to update add-ons" }
            busy = false
        }
    }
    removeTarget?.let { target ->
        ConduitDialog(
            "Remove add-on?",
            onDismiss = { removeTarget = null },
            message = "${target.manifest["name"]?.jsonPrimitive?.contentOrNull ?: target.manifestId} will stop providing catalogs and streams for this profile.",
            confirm = DialogAction("Remove", destructive = true) { removeTarget = null; runMutation { base, token, id -> api.removeAddon(base, token, id, target.id) } },
        )
    }
    val listed = addons.filter { it.mediaServer == null }
    val activeCount = listed.count { it.enabled }
    val catalogCount = listed.filter { it.enabled }.sumOf { it.manifest["catalogs"]?.let { value -> runCatching { value.jsonArray.size }.getOrDefault(0) } ?: 0 }
    Column(modifier.fillMaxSize()) {
        ProfileHeader("Add-ons", onBack)
        SyncStatusRow(sync, onChanged)
        val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 112.dp + systemBottom), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { AddonSectionLabel("Overview") }
        item { Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(listed.size to "Add-ons", activeCount to "Active", catalogCount to "Catalogs").forEachIndexed { index, stat ->
                    if (index > 0) VerticalDivider(Modifier.height(54.dp), color = Color.White.copy(.1f))
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Text("${stat.first}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text(stat.second, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        } }
        if (profile != null) item {
            Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                AddonSourceRow(profile, profiles, null, api, requireNotNull(state.endpoint).baseUrl, account.session.token, Modifier.padding(16.dp)) {
                    onProfilesChanged(); onChanged()
                }
            }
        }
        if (!linked) {
            item { AddonSectionLabel("Add add-on") }
            item { Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ConduitField(manifestUrl, { manifestUrl = it }, Setting.AddonUrl.title, Modifier.fillMaxWidth(), placeholder = Setting.AddonUrl.title, showLabel = false)
                ConduitButton(
                    DialogAction(if (busy) "Verifying…" else "Install add-on", enabled = !busy && normalizeManifestUrl(manifestUrl).isNotBlank()) {
                        val url = normalizeManifestUrl(manifestUrl)
                        runMutation(onSuccess = { manifestUrl = "" }) { base, token, id ->
                            api.installAddon(base, token, id, url)
                        }
                    },
                    Modifier.fillMaxWidth(), main = true, minHeight = PrimaryButtonHeight,
                )
            } } }
        }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) } }
        item { AddonSectionLabel("Installed add-ons") }
        // Without a snapshot the list is unknown, not empty.
        if (listed.isEmpty() && sync.snapshot != null) item { Text("No add-ons installed.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp)) }
        items(listed, key = { it.id }) { addon ->
            val index = addons.indexOfFirst { it.id == addon.id }
            val name = addon.manifest["name"]?.jsonPrimitive?.contentOrNull ?: addon.manifestId
            val description = addon.manifest["description"]?.jsonPrimitive?.contentOrNull ?: addon.manifestUrl
            val version = addon.manifest["version"]?.jsonPrimitive?.contentOrNull
            val logo = addon.manifest["logo"]?.jsonPrimitive?.contentOrNull
            val resources = addon.manifest["resources"]?.let { runCatching { it.jsonArray.size }.getOrDefault(0) } ?: 0
            val catalogs = addon.manifest["catalogs"]?.let { runCatching { it.jsonArray.size }.getOrDefault(0) } ?: 0
            val types = addon.manifest["types"]?.let { value -> runCatching { value.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList()) } ?: emptyList()
            val hints = addon.manifest["behaviorHints"]?.let { runCatching { it.jsonObject }.getOrNull() }
            val configurable = hints?.get("configurable")?.jsonPrimitive?.booleanOrNull == true || hints?.get("configurationRequired")?.jsonPrimitive?.booleanOrNull == true
            Surface(color = SettingsGroupColor, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(14.dp), color = Color.White.copy(.045f), modifier = Modifier.size(62.dp)) {
                            if (!logo.isNullOrBlank()) AsyncImage(logo, "$name logo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else Icon(Icons.Rounded.Extension, null, Modifier.padding(16.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) { Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis); version?.let { Text("Version $it", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                        ConduitSwitch(addon.enabled, { enabled -> runMutation { base, token, id -> api.setAddonEnabled(base, token, id, addon.id, enabled) } }, enabled = !linked && !busy)
                    }
                    if (!linked) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        IconButton(onClick = { runMutation { base, token, id -> api.moveAddon(base, token, id, addon.id, index - 1) } }, enabled = addon != listed.first() && !busy) { Icon(Icons.Rounded.ArrowUpward, "Move $name up") }
                        IconButton(onClick = { runMutation { base, token, id -> api.moveAddon(base, token, id, addon.id, index + 1) } }, enabled = addon != listed.last() && !busy) { Icon(Icons.Rounded.ArrowDownward, "Move $name down") }
                        IconButton(onClick = { runMutation { base, token, id -> api.installAddon(base, token, id, addon.manifestUrl) } }, enabled = !busy) { Icon(Icons.Rounded.Refresh, "Refresh $name") }
                        if (configurable) Icon(Icons.Rounded.Settings, "Configurable", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(12.dp))
                        IconButton(onClick = { removeTarget = addon }, enabled = !busy) { Icon(Icons.Rounded.DeleteOutline, "Remove $name", tint = MaterialTheme.colorScheme.error) }
                    }
                    HorizontalDivider(color = Color.White.copy(.08f))
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) { AddonBadge(if (addon.enabled) "Active" else "Disabled"); AddonBadge("$resources resources"); AddonBadge("$catalogs catalogs") }
                    if (configurable) AddonBadge("Configurable")
                    Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val capability = (types + listOfNotNull(addon.manifest["resources"]?.let { "resources" })).distinct().joinToString(" / ")
                    if (capability.isNotBlank()) Text(capability, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (busy) item { LoadingIndicator(Modifier.padding(horizontal = 10.dp)) }
        }
    }
}

@Composable private fun AddonSectionLabel(text: String) { Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, start = 2.dp)) }
@Composable private fun AddonBadge(text: String) { Surface(color = Color.White.copy(.06f), shape = RoundedCornerShape(50)) { Text(text, Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }

private data class SettingSection(val title: String, val entries: List<Pair<Setting, ImageVector>>)
