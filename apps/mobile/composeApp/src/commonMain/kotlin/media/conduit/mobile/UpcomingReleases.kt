package media.conduit.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.notifications.clockTime

/** The date on this device. */
internal fun calendarToday(): CalendarDate =
    parseCalendarDate(Instant.fromEpochMilliseconds(clockTime()).toString().take(10)) ?: CalendarDate(2026, 1, 1)

/** How far back Upcoming reaches, for episodes that were missed. */
internal const val CalendarRecentDays = 7

/** The saved titles that are not On Hold or Dropped, and the series being watched that are not saved. */
internal fun calendarLibrary(snapshot: ProfileSnapshot): List<LibraryItemSummary> {
    val watched = snapshot.continueWatching + snapshot.progress.filter { it.dismissed }
    val unsaved = coreValue(buildJsonObject {
        put("type", "unsavedSeries")
        put("progress", ProtocolJson.encodeToJsonElement(watched))
        put("saved", ProtocolJson.encodeToJsonElement(snapshot.library.map { listOf(it.type, it.id) }))
        put("nowMs", clockTime())
    }).jsonArray.map { watched[it.jsonPrimitive.int] }
    // By id, because the order of watching changes all the time and would load everything again.
    return snapshot.library.filter { it.status == null } + unsaved.sortedBy { it.mediaId }
        .map { LibraryItemSummary(it.mediaId, it.mediaType, it.name, it.poster, updatedAt = "") }
}

/** [calendarLibrary], or null until it is known. */
@Composable
internal fun rememberCalendarLibrary(snapshot: ProfileSnapshot?): List<LibraryItemSummary>? = key(snapshot?.profileId) {
    val library by produceState<List<LibraryItemSummary>?>(null, snapshot?.library, snapshot?.continueWatching, snapshot?.progress) {
        if (snapshot != null) value = withContext(Dispatchers.Default) { calendarLibrary(snapshot) }
    }
    library
}

/** The [library] titles whose metadata could be loaded, or null while they load. Loads only while [active]. */
@Composable
internal fun rememberCalendarTitles(
    snapshot: ProfileSnapshot?,
    library: List<LibraryItemSummary>,
    metadataCache: WatchMetadataCache,
    active: Boolean,
): List<Pair<LibraryItemSummary, MetaItem>>? {
    val key = buildString {
        library.forEach { append("${it.type}:${it.id}:${it.updatedAt}|") }
        snapshot?.addons.orEmpty().forEach { append("${it.id}:${it.enabled}|") }
    }
    var loaded by remember(snapshot?.profileId) {
        mutableStateOf<Pair<String, List<Pair<LibraryItemSummary, MetaItem>>>?>(null)
    }
    LaunchedEffect(active, key, metadataCache, snapshot?.profileId) {
        if (!active || snapshot == null) return@LaunchedEffect
        coroutineScope {
            library.forEach { saved ->
                launch { metadataCache.load(saved.asCatalogItem(), includeMovies = true) }
            }
        }
        loaded = key to library.mapNotNull { saved -> metadataCache.metadataFor(saved.asCatalogItem())?.let { saved to it } }
    }
    return loaded?.takeIf { it.first == key }?.second
}

/** How many titles have a release after [today]. One that is out today is no longer upcoming, as in the calendar. */
internal fun upcomingTitleCount(titles: List<Pair<LibraryItemSummary, MetaItem>>, today: CalendarDate): Int =
    titles.count { title -> buildMobileCalendarReleases(listOf(title)).any { it.date > today.key } }

/** The number of upcoming titles in the calendar, or null while it is not known. */
@Composable
internal fun rememberUpcomingTitleCount(snapshot: ProfileSnapshot?, metadataCache: WatchMetadataCache, active: Boolean): Int? {
    val library = rememberCalendarLibrary(snapshot)
    val allowed = rememberAllowed(library.orEmpty(), LibraryItemSummary::rated)
    val titles = rememberCalendarTitles(snapshot, allowed.items, metadataCache, active)
    val nothingLoaded = titles.isNullOrEmpty() && (allowed.items.isNotEmpty() || allowed.failed)
    val known = titles?.takeUnless { library == null || allowed.checking || nothingLoaded }
    val count by produceState<Int?>(null, known) {
        value = known?.let { withContext(Dispatchers.Default) { upcomingTitleCount(it, calendarToday()) } }
    }
    return count.takeIf { known != null }
}
