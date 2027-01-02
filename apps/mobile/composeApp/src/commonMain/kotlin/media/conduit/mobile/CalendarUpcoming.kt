package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import media.conduit.mobile.account.CatalogItem

/**
 * The last days and everything after them, by day. Opens on [today], so [header] stays in place.
 * Wide screens show several releases beside each other.
 */
@Composable
internal fun UpcomingCalendar(
    releases: List<MobileCalendarRelease>,
    loading: Boolean,
    today: CalendarDate,
    onSelect: (CatalogItem, String?) -> Unit,
    header: @Composable () -> Unit,
) {
    val days = remember(releases, today) {
        val start = today.plusDays(-CalendarRecentDays).key
        groupCalendarReleases(releases.filter { it.date >= start }).groupBy { it.first.date }.toList()
    }
    Column(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
        header()
        if (loading || days.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) LoadingIndicator() else Text("Nothing new or coming up.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        // Today, the next day with a release, or else the last one. Each day is a heading and its titles.
        val openOn = days.indexOfFirst { it.first >= today.key }.takeIf { it >= 0 } ?: days.lastIndex
        LazyVerticalGrid(
            columns = GridCells.Adaptive(340.dp),
            state = rememberLazyGridState(days.take(openOn).sumOf { it.second.size + 1 }),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = CalendarBottomSpace),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            days.forEach { (date, titles) ->
                item(key = date, span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        parseCalendarDate(date)?.let { calendarDayLabel(it, today) } ?: date,
                        Modifier.padding(top = 10.dp).semantics { heading() },
                        color = when {
                            date == today.key -> MaterialTheme.colorScheme.primary
                            date < today.key -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                items(titles, key = CalendarReleaseGroup::key) { title ->
                    CalendarReleaseRow(title.first, available = null, subtitle = title.subtitle) {
                        onSelect(title.first.item, title.first.videoId)
                    }
                }
            }
        }
    }
}
