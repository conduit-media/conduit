package media.conduit.mobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.math.min
import kotlin.math.roundToInt
import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.ConduitApi
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.foundation.CalendarViewMode

private val CalendarWeekdays = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

@Composable
internal fun MobileCalendarScreen(
    snapshot: ProfileSnapshot?,
    api: ConduitApi,
    active: Boolean,
    onBack: () -> Unit,
    onBackCancelled: (() -> Unit)? = null,
    onSelect: (CatalogItem, String?) -> Unit,
    view: CalendarViewMode,
    onViewChanged: (CalendarViewMode) -> Unit,
    modifier: Modifier = Modifier,
    metadataCache: WatchMetadataCache = rememberWatchMetadataCache(api, snapshot?.addons.orEmpty()),
    backLabel: String = "Back to library",
) {
    PlatformBackHandler(
        enabled = active,
        onBack = onBack,
        onBackCancelled = onBackCancelled,
        interactiveBack = onBackCancelled != null,
    )
    val today = remember { calendarToday() }
    var month by remember(snapshot?.profileId) { mutableStateOf(today.calendarMonth) }
    var selectedDay by remember(snapshot?.profileId) { mutableStateOf(today.day) }
    val calendarLibrary = rememberCalendarLibrary(snapshot)
    val library = rememberAllowed(calendarLibrary.orEmpty(), LibraryItemSummary::rated).items
    val titles = rememberCalendarTitles(snapshot, library, metadataCache, active)
    val loading = calendarLibrary == null || titles == null
    val releases = remember(titles) { buildMobileCalendarReleases(titles.orEmpty()) }
    val monthReleases = remember(releases, month) { releases.filter { it.date.startsWith(calendarMonthKey(month)) } }
    val releasesByDay = remember(monthReleases) {
        groupCalendarReleases(monthReleases).groupBy { it.first.date.takeLast(2).toInt() }
    }
    val selectedDate = calendarDateKey(month, selectedDay)
    val selectedReleases = monthReleases.filter { it.date == selectedDate }

    val showMonth = { shown: CalendarMonth ->
        month = shown
        selectedDay = min(selectedDay, daysInCalendarMonth(shown))
    }
    val header = @Composable { CalendarHeader(backLabel, onBack, view, onViewChanged) }
    BoxWithConstraints(modifier.fillMaxSize().statusBarsPadding()) {
        // Beside each other also on a phone on its side, where the month alone would fill the screen.
        val sideBySide = maxWidth >= 600.dp && maxWidth > maxHeight
        val gridHeight = if (sideBySide) maxHeight - 250.dp else null
        val monthCard = @Composable { cardModifier: Modifier ->
            CalendarMonthCard(
                modifier = cardModifier,
                month = month,
                today = today,
                selectedDay = selectedDay,
                releasesByDay = releasesByDay,
                releaseCount = monthReleases.size,
                gridHeight = gridHeight,
                onPrevious = { showMonth(shiftCalendarMonth(month, -1)) },
                onNext = { showMonth(shiftCalendarMonth(month, 1)) },
                onToday = {
                    month = today.calendarMonth
                    selectedDay = today.day
                },
                onSelectDay = { selectedDay = it },
            )
        }
        if (view == CalendarViewMode.Upcoming) {
            UpcomingCalendar(releases, loading, today, onSelect, header)
        } else if (sideBySide) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(start = 14.dp, end = 14.dp, top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                header()
                Row(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = CalendarBottomSpace)) {
                        monthCard(Modifier)
                    }
                    CalendarAgenda(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        month = month,
                        selectedDay = selectedDay,
                        selectedReleases = selectedReleases,
                        loading = loading,
                        today = today,
                        onSelect = onSelect,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = CalendarBottomSpace),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { header() }
                item { monthCard(Modifier) }
                item {
                    CalendarAgendaHeader(
                        month = month,
                        selectedDay = selectedDay,
                        releaseCount = selectedReleases.size,
                    )
                }
                if (loading) {
                    item {
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            LoadingIndicator()
                        }
                    }
                } else if (selectedReleases.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                            Text("No releases scheduled for this day.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    items(selectedReleases, key = MobileCalendarRelease::key) { release ->
                        CalendarReleaseRow(
                            release = release,
                            available = release.date <= today.key,
                            onClick = { onSelect(release.item, release.videoId) },
                        )
                    }
                }
            }
        }
    }
}

internal val CalendarBottomSpace = 44.dp

/** The episode's picture, or the title's until there is one. Add-ons list them before they exist. */
@Composable
internal fun CalendarReleaseImage(release: MobileCalendarRelease) {
    var failed by remember(release.image) { mutableStateOf(false) }
    AsyncImage(
        model = if (failed) release.item.background ?: release.poster else release.image,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        onError = { failed = true },
    )
}

@Composable
private fun CalendarHeader(
    backLabel: String,
    onBack: () -> Unit,
    view: CalendarViewMode,
    onViewChanged: (CalendarViewMode) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.focusRing(CircleShape)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, backLabel)
        }
        Text(
            "Calendar",
            Modifier.weight(1f),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // The icon is the view that a tap opens.
        val upcoming = view == CalendarViewMode.Upcoming
        IconButton(
            onClick = { onViewChanged(if (upcoming) CalendarViewMode.Month else CalendarViewMode.Upcoming) },
            modifier = Modifier.focusRing(CircleShape),
        ) {
            if (upcoming) Icon(Icons.Rounded.CalendarMonth, "Show month")
            else Icon(Icons.Rounded.ViewAgenda, "Show upcoming")
        }
    }
}

@Composable
private fun CalendarAgenda(
    modifier: Modifier,
    month: CalendarMonth,
    selectedDay: Int,
    selectedReleases: List<MobileCalendarRelease>,
    loading: Boolean,
    today: CalendarDate,
    onSelect: (CatalogItem, String?) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CalendarAgendaHeader(month = month, selectedDay = selectedDay, releaseCount = selectedReleases.size)
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            selectedReleases.isEmpty() -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text("No releases scheduled for this day.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = CalendarBottomSpace),
            ) {
                items(selectedReleases, key = MobileCalendarRelease::key) { release ->
                    CalendarReleaseRow(
                        release = release,
                        available = release.date <= today.key,
                        onClick = { onSelect(release.item, release.videoId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarAgendaHeader(
    month: CalendarMonth,
    selectedDay: Int,
    releaseCount: Int,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text("Release agenda", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "${CalendarMonthNames[month.month - 1]} $selectedDay, ${month.year}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(50)) {
            Text(
                "${releaseCount} ${if (releaseCount == 1) "release" else "releases"}",
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun CalendarMonthCard(
    modifier: Modifier = Modifier,
    month: CalendarMonth,
    today: CalendarDate,
    selectedDay: Int,
    releasesByDay: Map<Int, List<CalendarReleaseGroup>>,
    releaseCount: Int,
    /** The height to fit the weeks into, or null when the page scrolls. */
    gridHeight: Dp?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    onSelectDay: (Int) -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = SettingsGroupColor,
        border = BorderStroke(1.dp, Color.White.copy(alpha = .12f)),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPrevious, modifier = Modifier.focusRing(CircleShape)) { Icon(Icons.Rounded.ChevronLeft, "Previous month") }
                Column(Modifier.weight(1f)) {
                    Text(
                        "${CalendarMonthNames[month.month - 1]} ${month.year}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "$releaseCount ${if (releaseCount == 1) "release" else "releases"}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                ConduitButton(DialogAction("Today", onClick = onToday))
                IconButton(onClick = onNext, modifier = Modifier.focusRing(CircleShape)) { Icon(Icons.Rounded.ChevronRight, "Next month") }
            }

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                CalendarWeekdays.forEach { weekday ->
                    Text(
                        weekday,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.height(7.dp))

            val cells = buildList<Int?> {
                repeat(calendarMonthOffset(month)) { add(null) }
                (1..daysInCalendarMonth(month)).forEach(::add)
                while (size % 7 != 0) add(null)
            }
            val weeks = cells.chunked(7)
            BoxWithConstraints {
                val dayWidth = maxWidth / 7
                // A poster's shape where there is room. Lower days crop it, or show several side by side.
                val limit = gridHeight?.let { (it / weeks.size).coerceAtLeast(56.dp) } ?: 140.dp
                val dayHeight = minOf(dayWidth * 1.5f, limit)
                val postersPerDay = (dayWidth / (dayHeight * (2f / 3f))).roundToInt().coerceIn(1, 3)
                Column {
                    weeks.forEach { week ->
                        Row(Modifier.fillMaxWidth().height(dayHeight)) {
                            week.forEach { day ->
                                if (day == null) {
                                    Spacer(Modifier.weight(1f))
                                } else {
                                    CalendarDay(
                                        label = "${CalendarMonthNames[month.month - 1]} $day",
                                        day = day,
                                        selected = day == selectedDay,
                                        today = month == today.calendarMonth && day == today.day,
                                        titles = releasesByDay[day].orEmpty(),
                                        maxPosters = postersPerDay,
                                        onClick = { onSelectDay(day) },
                                        modifier = Modifier.weight(1f),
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

/** A day, filled with the posters of what comes out. */
@Composable
private fun CalendarDay(
    label: String,
    day: Int,
    selected: Boolean,
    today: Boolean,
    titles: List<CalendarReleaseGroup>,
    maxPosters: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.fillMaxHeight().padding(1.5.dp).focusRing(shape).clip(shape)
            .selectable(selected, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = if (titles.isEmpty()) label else "$label: ${titles.joinToString { it.first.title }}"
                this.selected = selected
                role = Role.Button
                onClick { onClick(); true }
            },
    ) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            titles.take(maxPosters).forEach { title ->
                AsyncImage(
                    model = title.first.poster,
                    contentDescription = null,
                    modifier = Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        // Keeps the number readable on a light poster.
        if (titles.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(30.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .8f), Color.Transparent))))
        }
        Box(
            Modifier.padding(3.dp).sizeIn(minWidth = 20.dp, minHeight = 20.dp)
                .background(if (today) Color.White else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "$day",
                color = when {
                    today -> Color(0xFF111113)
                    titles.isNotEmpty() || selected -> Color.White
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (today || titles.isNotEmpty()) FontWeight.Bold else FontWeight.Normal,
            )
        }
        if (titles.size > maxPosters) {
            Text(
                "+${titles.size - maxPosters}",
                Modifier.align(Alignment.BottomEnd).padding(3.dp)
                    .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(5.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        if (selected) Box(Modifier.fillMaxSize().border(2.dp, Color.White, shape))
    }
}

@Composable
internal fun CalendarReleaseRow(
    release: MobileCalendarRelease,
    /** Whether it is out, or null where that is already clear. */
    available: Boolean?,
    subtitle: String = release.subtitle,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.focusRing(RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        color = SettingsGroupColor,
        border = BorderStroke(1.dp, Color.White.copy(alpha = .12f)),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(width = 104.dp, height = 66.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                CalendarReleaseImage(release)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(release.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (available != null) Text(
                    if (available) "Available now" else "Coming soon",
                    color = if (available) Color(0xFF39D98A) else Color(0xFFFFBD00),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
