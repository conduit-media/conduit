package media.conduit.mobile

import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.LibraryItemSummary
import media.conduit.mobile.account.MetaItem
import media.conduit.mobile.account.VideoItem
import media.conduit.mobile.account.titleKey
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal data class CalendarMonth(val year: Int, val month: Int)

internal data class CalendarDate(val year: Int, val month: Int, val day: Int) {
    val calendarMonth: CalendarMonth get() = CalendarMonth(year, month)
    val key: String get() = calendarDateKey(calendarMonth, day)

    fun plusDays(days: Int): CalendarDate {
        val parts = (Instant.parse("${key}T00:00:00Z") + days.days).toString().take(10).split('-')
        return CalendarDate(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
    }
}

internal data class MobileCalendarRelease(
    val key: String,
    val date: String,
    val item: CatalogItem,
    val video: VideoItem? = null,
    /** The movie or series, for finding its other releases. */
    val titleKey: String,
    /** A wide picture, of the episode if there is one. */
    val image: String? = null,
    val poster: String? = null,
    val title: String,
    val subtitle: String,
) {
    val videoId: String? get() = video?.id
}

internal fun buildMobileCalendarReleases(
    items: List<Pair<LibraryItemSummary, MetaItem>>,
): List<MobileCalendarRelease> = items.flatMap { (saved, meta) ->
    val item = meta.asCatalogItem()
    if (saved.type == "movie") {
        releaseDateKey(meta.released)?.let { date ->
            listOf(
                MobileCalendarRelease(
                    key = "movie:${saved.id}:$date",
                    date = date,
                    item = item,
                    titleKey = titleKey(saved.type, saved.id),
                    image = meta.background ?: meta.poster,
                    poster = meta.poster ?: meta.background,
                    title = meta.name,
                    subtitle = "Movie release",
                ),
            )
        }.orEmpty()
    } else {
        meta.videos.mapNotNull { video ->
            val date = releaseDateKey(video.released) ?: return@mapNotNull null
            MobileCalendarRelease(
                key = "series:${saved.id}:${video.id}:$date",
                date = date,
                item = item,
                video = video,
                titleKey = titleKey(saved.type, saved.id),
                image = video.thumbnail ?: meta.background ?: meta.poster,
                poster = meta.poster ?: video.thumbnail ?: meta.background,
                title = meta.name,
                subtitle = buildString {
                    val season = video.season
                    val episode = video.episode
                    if (season != null) append("S$season")
                    if (episode != null) append("E$episode")
                    val videoTitle = video.title ?: video.name
                    if (!videoTitle.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(videoTitle)
                    }
                }.ifBlank { "Episode release" },
            )
        }
    }
}.sortedWith(
    compareBy<MobileCalendarRelease>(MobileCalendarRelease::date)
        .thenBy { it.title.lowercase() }
        .thenBy { it.video?.season ?: 0 }
        .thenBy { it.video?.episode ?: 0 }
        .thenBy(MobileCalendarRelease::key),
)

/** A title's [releases] on one day, such as a whole season, as one entry that opens the first. */
internal data class CalendarReleaseGroup(val releases: List<MobileCalendarRelease>) {
    val first: MobileCalendarRelease get() = releases.first()
    val key: String get() = "${first.date}:${first.titleKey}"
    val subtitle: String get() {
        val season = first.video?.season
        val episode = first.video?.episode
        val inARow = season != null && season > 0 && episode != null &&
            releases.withIndex().all { (index, it) -> it.video?.season == season && it.video.episode == episode + index }
        return when {
            releases.size == 1 -> first.subtitle
            inARow -> "S${season}E$episode–E${episode!! + releases.size - 1}"
            else -> "${releases.size} episodes"
        }
    }
}

/** Keeps the order of [releases]. */
internal fun groupCalendarReleases(releases: List<MobileCalendarRelease>): List<CalendarReleaseGroup> =
    releases.groupBy { it.date to it.titleKey }.values.map(::CalendarReleaseGroup)

internal val CalendarMonthNames = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)
private val WeekdayNames = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

/** "Yesterday", "Today", "Tomorrow" or the date, with the year if it is a later one. */
internal fun calendarDayLabel(date: CalendarDate, today: CalendarDate): String {
    if (date == today.plusDays(-1)) return "Yesterday"
    if (date == today) return "Today"
    if (date == today.plusDays(1)) return "Tomorrow"
    val weekday = WeekdayNames[(calendarMonthOffset(date.calendarMonth) + date.day - 1) % 7]
    val year = if (date.year <= today.year) "" else ", ${date.year}"
    return "$weekday, ${CalendarMonthNames[date.month - 1]} ${date.day}$year"
}

internal fun parseCalendarDate(value: String): CalendarDate? {
    val key = releaseDateKey(value) ?: return null
    val parts = key.split('-')
    return CalendarDate(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
}

internal fun releaseDateKey(value: String?): String? {
    return coreValue(buildJsonObject {
        put("type", "releaseDateKey")
        put("value", value)
    }).let { result -> if (result === JsonNull) null else result.jsonPrimitive.content }
}

internal fun shiftCalendarMonth(value: CalendarMonth, amount: Int): CalendarMonth {
    val index = value.year * 12 + value.month - 1 + amount
    val year = if (index >= 0) index / 12 else (index - 11) / 12
    return CalendarMonth(year, index - year * 12 + 1)
}

internal fun daysInCalendarMonth(value: CalendarMonth): Int = when (value.month) {
    2 -> if (value.year % 400 == 0 || value.year % 4 == 0 && value.year % 100 != 0) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

internal fun calendarMonthOffset(value: CalendarMonth): Int {
    val offsets = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
    val adjustedYear = value.year - if (value.month < 3) 1 else 0
    return (adjustedYear + adjustedYear / 4 - adjustedYear / 100 + adjustedYear / 400 + offsets[value.month - 1] + 1) % 7
}

internal fun calendarMonthKey(value: CalendarMonth): String =
    "${value.year.toString().padStart(4, '0')}-${value.month.toString().padStart(2, '0')}"

internal fun calendarDateKey(value: CalendarMonth, day: Int): String =
    "${calendarMonthKey(value)}-${day.toString().padStart(2, '0')}"
