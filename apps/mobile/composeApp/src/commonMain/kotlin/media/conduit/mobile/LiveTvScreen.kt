package media.conduit.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import media.conduit.mobile.account.*

internal fun CatalogItem.liveInfo(): String {
    val schedule = description.orEmpty().lineSequence().filter {
        it.trimStart { c -> !c.isLetter() }.let { line ->
            line.startsWith("Now:", true) || line.startsWith("Next:", true)
        }
    }.joinToString("\n")
    return schedule.ifBlank { releaseInfo.orEmpty() }
}

/** A playlist only has channel logos. Both black and white ones show on this. */
private val LogoBackground = Color(0xFF52525B)

/** That of [CompactFilterMenu]. */
private val FilterHeight = 40.dp

@Composable
internal fun LiveTvScreen(
    profile: ProfileSummary,
    addons: List<InstalledAddonSummary>,
    api: ConduitApi,
    baseUrl: String?,
    token: String,
    refresh: (String?) -> Unit,
    open: (CatalogItem, String?) -> Unit,
    modifier: Modifier,
    /** What the app header's search field has, or null on TV, where this screen has its own. */
    query: String?,
) {
    val catalogs = remember(addons) { discoverCatalogs(addons).filter { isLiveType(it.type) } }
    if (catalogs.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Install an add-on with live TV, or an M3U playlist, to get started.")
        }
        return
    }
    val scope = rememberCoroutineScope()
    var selected by remember(profile.id, catalogs) { mutableIntStateOf(0) }
    val catalog = catalogs.getOrNull(selected)
    var genre by remember(catalog) { mutableStateOf(if (catalog?.genreRequired == true) catalog.genres.firstOrNull() else null) }
    var filter by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    val search = (query ?: filter).trim()
    var found by remember(catalogs, search) { mutableStateOf<List<CatalogItem>?>(null) }
    val list = rememberLazyGridState()
    var entries by remember(catalog, genre, search) { mutableStateOf(emptyList<CatalogItem>()) }
    var loaded by remember(catalog, genre, search) { mutableIntStateOf(0) }
    var skip by remember(catalog, genre, search) { mutableIntStateOf(0) }
    var more by remember(catalog, genre, search) { mutableStateOf(false) }
    var loading by remember(catalog, genre, search) { mutableStateOf(false) }
    var failed by remember(catalog, genre, search) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    LaunchedEffect(catalogs, search, retry) {
        if (search.isEmpty()) return@LaunchedEffect
        list.scrollToItem(0)
        failed = false
        delay(350)
        try {
            found = api.searchLive(catalogs, search)
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            failed = true
        }
    }
    LaunchedEffect(catalog, genre, search.isEmpty(), skip, retry) {
        if (search.isNotEmpty()) return@LaunchedEffect
        if (skip == 0) list.scrollToItem(0)
        if (catalog == null) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val page = api.loadCatalog(catalog.manifestUrl, catalog.type, catalog.id, catalog.name, genre, skip)
            val merged = (entries + page.filter { it.type == catalog.type }).distinctBy { it.id }
            more = catalog.supportsSkip && merged.size > entries.size
            loaded = skip + page.size
            entries = merged
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }
    val favorites = profile.liveFavorites.filter { pin -> catalogs.any { it.addonId == pin.addonId && it.type == pin.type } }
    val rows = when {
        search.isNotEmpty() -> found.orEmpty()
        catalog == null -> favorites.map { CatalogItem(it.id, it.type, it.name, liveAddonId = it.addonId) }
        else -> entries.map { it.copy(liveAddonId = catalog.addonId) }
    }
    val shown = rememberAllowed(rows, CatalogItem::rated).items
    val tv = LocalTvPresentation.current != null
    // A TV page already has its own margins.
    val gutter = if (tv) 0.dp else PageGutter
    val filtersTop = if (tv) 0.dp else headerBottom() + 8.dp
    // On a phone a search covers everything, so there is nothing to filter.
    val showFilters = tv || search.isEmpty()
    val gridTop = if (showFilters) filtersTop + FilterHeight + 12.dp else filtersTop
    Box(modifier.fillMaxSize()) {
        // On a phone the filters float above the grid as on Discover, so cards scroll under them and the app header.
        if (showFilters) Row(
            Modifier.zIndex(1f).fillMaxWidth().padding(start = gutter, end = gutter, top = filtersTop),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (searchOpen) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                PillSearchField(filter, { filter = it }, "Search live TV",
                    Modifier.weight(1f).height(FilterHeight).focusRequester(focus))
            } else {
                CompactFilterMenu(catalog?.name ?: "Favorites",
                    catalogs.mapIndexed { i, c -> i.toString() to "${c.addonName} · ${c.name}" } + ("-1" to "★ Favorites"),
                    selected.toString(), { selected = it.toInt() }, Modifier.weight(1f))
                if (catalog != null && catalog.genres.isNotEmpty()) {
                    val groups = if (catalog.genreRequired) catalog.genres else listOf("") + catalog.genres
                    CompactFilterMenu(genre ?: "All groups", groups.map { it to it.ifBlank { "All groups" } },
                        genre.orEmpty(), { genre = it.ifBlank { null } }, Modifier.weight(1f))
                }
            }
            if (query == null) Box(
                Modifier.size(FilterHeight).glassPill().clickable {
                    searchOpen = !searchOpen
                    filter = ""
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                    if (searchOpen) "Close search" else "Search live TV", Modifier.size(20.dp))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (tv) 192.dp else 148.dp),
            state = list,
            // A remote scrolls a focused card only just into view, so on TV nothing may cover the grid.
            modifier = if (tv) Modifier.padding(top = gridTop) else Modifier,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(start = gutter, end = gutter, top = if (tv) 4.dp else gridTop, bottom = 112.dp),
        ) {
            if (saveFailed) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Unable to save favorites", color = MaterialTheme.colorScheme.error)
            }
            items(shown) { item ->
                val favorite = LiveFavorite(item.liveAddonId.orEmpty(), item.type, item.id, item.name)
                val saved = profile.liveFavorites.firstOrNull { it.addonId == favorite.addonId && it.type == item.type && it.id == item.id }
                val onlyLogo = item.poster != null && item.poster == item.logo
                var focused by remember(favorite) { mutableStateOf(false) }
                val shape = RoundedCornerShape(8.dp)
                val title = item.name.removePrefix("🔴 LIVE: ").removePrefix("⏱️ ").removePrefix("📺 ")
                val category = item.genres.firstOrNull()?.trimStart { !it.isLetterOrDigit() }?.ifBlank { null }
                    ?: catalogs.firstOrNull { it.addonId == favorite.addonId }?.addonName.orEmpty()
                Box(Modifier.onFocusChanged { focused = it.hasFocus }) {
                    Column(
                        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Watch $title") {
                            open(item, item.id)
                        },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(if (onlyLogo) LogoBackground else MaterialTheme.colorScheme.surfaceContainer)
                                .border(if (focused) 2.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else ArtworkEdge, shape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (item.poster != null) AsyncImage(item.poster, null, Modifier.fillMaxSize().padding(if (onlyLogo) 18.dp else 0.dp), contentScale = ContentScale.Fit)
                            else Text(title, Modifier.padding(12.dp), color = TertiaryText, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text(title, Modifier.padding(top = 4.dp), fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val info = item.liveInfo()
                            if (info == item.releaseInfo || info.isBlank()) Text(
                                if (category == "American Football") "Am. Football" else category, Modifier.weight(1f),
                                fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TertiaryText)
                            Text(info, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TertiaryText)
                        }
                    }
                    IconButton(modifier = Modifier.align(Alignment.TopEnd), enabled = !saving && baseUrl != null, onClick = {
                        val updated = if (saved != null) profile.liveFavorites - saved else profile.liveFavorites + favorite
                        scope.launch {
                            saving = true
                            saveFailed = false
                            try {
                                api.updateLiveFavorites(baseUrl ?: return@launch, token, profile.id, updated)
                                refresh(null)
                            } catch (cause: CancellationException) {
                                throw cause
                            } catch (_: Exception) {
                                saveFailed = true
                            } finally {
                                saving = false
                            }
                        }
                    }) {
                        Icon(if (saved == null) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                            if (saved == null) "Add to favorites" else "Remove from favorites", modifier = Modifier.background(Color.Black.copy(.68f), RoundedCornerShape(20.dp)).padding(4.dp).size(17.dp),
                            tint = if (saved == null) Color.White else MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    failed -> TextButton(onClick = { retry++ }) { Text("Couldn’t load live TV. Retry") }
                    (if (search.isEmpty()) loading else found == null) -> Text("Loading live TV…")
                    search.isEmpty() && more -> TextButton(onClick = { skip = loaded }) { Text("Load more") }
                    shown.isEmpty() -> Text(
                        when {
                            search.isNotEmpty() -> "No channels or events match “$search”."
                            catalog == null -> "Star a channel or event to find it here."
                            else -> "Nothing here right now."
                        },
                    )
                }
            }
        }
    }
}

/** Searches every live catalog. Those that cannot search are filtered here. */
internal suspend fun ConduitApi.searchLive(catalogs: List<DiscoverCatalog>, query: String): List<CatalogItem> = coroutineScope {
    val answers = catalogs.map { catalog ->
        async {
            try {
                Result.success(loadCatalog(catalog.manifestUrl, catalog.type, catalog.id, catalog.name,
                    if (catalog.genreRequired) catalog.genres.firstOrNull() else null, 0, search = query.takeIf { catalog.supportsSearch })
                    .filter { it.type == catalog.type }
                    .filter { catalog.supportsSearch || it.name.contains(query, true) || it.description.orEmpty().contains(query, true) }
                    .map { it.copy(liveAddonId = catalog.addonId) })
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                Result.failure(cause)
            }
        }
    }.awaitAll()
    if (answers.all { it.isFailure }) answers.first().getOrThrow()
    answers.flatMap { it.getOrDefault(emptyList()) }.distinctBy { Triple(it.liveAddonId, it.type, it.id) }
}

internal fun List<InstalledAddonSummary>.forLiveSource(item: CatalogItem): List<InstalledAddonSummary> =
    item.liveAddonId?.let { source -> filter { it.id == source } } ?: this
