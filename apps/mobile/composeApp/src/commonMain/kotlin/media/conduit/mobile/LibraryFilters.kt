package media.conduit.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import conduit_mobile.composeapp.generated.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.titleKey
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Serializable
internal data class LibraryFilter(
    val type: String? = null,
    val genre: String? = null,
    /** 1990 for 1990 to 1999. */
    val decade: Int? = null,
    /** A year of [decade]. */
    val year: Int? = null,
) {
    /** The filters that are on, in the order the sheet lists them. */
    val labels: List<String>
        get() = listOfNotNull(type?.let(::typePluralLabel), genre, year?.toString() ?: decade?.let { "${it}s" })
}

/** The matching titles, as places in the library, and the values each filter can take with the others as they are. */
@Serializable
internal data class FilteredLibrary(
    val matches: List<Int> = emptyList(),
    val types: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val decades: List<Int> = emptyList(),
    val years: List<Int> = emptyList(),
)

/** Saved titles have no genres, so those come from [metadata], by [titleKey]. */
internal fun filterLibrary(items: List<LibraryItemSummary>, metadata: Map<String, MetaItem>, filter: LibraryFilter): FilteredLibrary =
    ProtocolJson.decodeFromJsonElement(coreValue(buildJsonObject {
        put("type", "filterLibrary")
        putJsonArray("items") {
            items.forEach { item ->
                val meta = metadata[titleKey(item.type, item.id)]
                addJsonObject {
                    put("type", item.type)
                    put("releaseInfo", item.releaseInfo?.takeIf(String::isNotBlank) ?: meta?.releaseInfo)
                    putJsonArray("genres") { meta?.genres.orEmpty().forEach { add(it) } }
                }
            }
        }
        put("filter", ProtocolJson.encodeToJsonElement(filter))
    }))

internal class LibraryFilterResult(val items: List<LibraryItemSummary>, val choices: FilteredLibrary, val loadingGenres: Boolean)

/**
 * Filters [items] off the UI thread. Genres are looked up once the sheet is [open], which asks the add-ons about
 * every saved title, so nothing is looked up for people who do not filter. The result grows as answers arrive.
 */
@Composable
internal fun rememberFilteredLibrary(
    items: List<LibraryItemSummary>,
    filter: LibraryFilter,
    metadataCache: WatchMetadataCache,
    open: Boolean,
    offline: Boolean,
): LibraryFilterResult {
    val idle = !open && filter == LibraryFilter()
    val needsGenres = open || filter.genre != null
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(items, metadataCache, needsGenres, offline) {
        loading = needsGenres && !offline
        if (!loading) return@LaunchedEffect
        coroutineScope { items.forEach { item -> launch { metadataCache.load(item.asCatalogItem(), includeMovies = true) } } }
        loading = false
    }
    var found by remember { mutableStateOf<Pair<List<LibraryItemSummary>, FilteredLibrary>?>(null) }
    LaunchedEffect(items, metadataCache, filter, idle) {
        if (idle) {
            found = null
            return@LaunchedEffect
        }
        snapshotFlow { metadataCache.loaded }.conflate().collect { metadata ->
            found = withContext(Dispatchers.Default) {
                val result = filterLibrary(items, metadata, filter)
                result.matches.map(items::get) to result
            }
            // Many answers arrive at once. One update takes them all.
            delay(150)
        }
    }
    val (matching, choices) = found?.takeUnless { idle } ?: (items to FilteredLibrary())
    return LibraryFilterResult(matching, choices, loading)
}

/** Opens the filters. It has the accent color while any are on. */
@Composable
internal fun LibraryFilterButton(filter: LibraryFilter, onClick: () -> Unit) {
    val on = filter.labels.size
    val name = stringResource(Res.string.library_filters)
    Box(Modifier.size(40.dp).glassPill().clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Rounded.Tune,
            if (on > 0) "$name, $on on" else name,
            Modifier.size(20.dp),
            tint = if (on > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Names the filters that are on, and turns them all off. */
@Composable
internal fun LibraryFilterSummary(filter: LibraryFilter, onClear: () -> Unit) {
    if (filter.labels.isEmpty()) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            filter.labels.joinToString(", "),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ClearButton(onClear)
    }
}

@Composable
private fun ClearButton(onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(Res.string.library_filters_clear)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryFilterSheet(
    filter: LibraryFilter,
    result: LibraryFilterResult,
    onChange: (LibraryFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val choices = result.choices
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF171719),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.library_filters), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (filter.labels.isNotEmpty()) ClearButton { onChange(LibraryFilter()) }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (choices.types.size > 1) Choices(Res.string.library_filter_type, choices.types, filter.type, ::typePluralLabel) {
                    onChange(filter.copy(type = it))
                }
                if (choices.genres.isNotEmpty()) {
                    Choices(Res.string.library_filter_genre, choices.genres, filter.genre, { it }) { onChange(filter.copy(genre = it)) }
                } else {
                    Column {
                        Text(stringResource(Res.string.library_filter_genre), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(if (result.loadingGenres) Res.string.library_genres_loading else Res.string.library_genres_unavailable),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (choices.decades.isNotEmpty()) Choices(Res.string.library_filter_year, choices.decades, filter.decade, { "${it}s" }) {
                    onChange(filter.copy(decade = it, year = null))
                }
                if (choices.years.isNotEmpty()) Choices(null, choices.years, filter.year, Int::toString) { onChange(filter.copy(year = it)) }
            }
            val count = result.items.size
            ConduitButton(DialogAction(if (count == 1) "Show 1 title" else "Show $count titles", onClick = onDismiss), Modifier.fillMaxWidth(), main = true)
        }
    }
}

/** Values to pick one of. Picking the chosen one again turns the filter off. */
@Composable
private fun <T : Any> Choices(label: StringResource?, values: List<T>, chosen: T?, text: (T) -> String, onChoose: (T?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        label?.let { Text(stringResource(it), fontWeight = FontWeight.Medium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            values.forEach { value -> ConduitChip(text(value), value == chosen) { onChoose(value.takeIf { it != chosen }) } }
        }
    }
}
