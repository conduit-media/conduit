package media.conduit.mobile

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import media.conduit.mobile.account.CatalogItem
import media.conduit.mobile.account.HomeCatalog
import media.conduit.mobile.foundation.LocalReducedMotion
import media.conduit.mobile.foundation.LocalScreenReader
import kotlin.math.roundToInt
import kotlin.time.Clock

/** Whether posters show their IMDb rating. */
internal val LocalPosterRatings = staticCompositionLocalOf { false }

/** Whether Home opens with large titles to swipe through. */
internal val LocalHomeHero = staticCompositionLocalOf { false }

/** How many titles of the first row there are to swipe through. */
private const val HeroTitles = 10

/** How long a title stays before the next one comes, and how long that takes. */
private const val HeroStayMillis = 8_000L
private const val HeroTurnMillis = 700

/** The key of the large titles in Home's list. */
internal const val HeroKey = "hero"

internal fun heroDay(): Long = Clock.System.now().epochSeconds / 86_400

/**
 * The large titles, out of the rows Home already has. Another one comes first each [day]. The [current] ones stay
 * in their places, with the details their row has for them now, so nothing changes while the viewer looks at it.
 * Titles that their row gets later join at the end.
 */
internal fun heroTitles(
    rows: List<HomeCatalog>,
    current: List<CatalogItem> = emptyList(),
    day: Long = heroDay(),
): List<CatalogItem> {
    val pictured = rows.map { row -> row.items.filter { !it.background.isNullOrBlank() }.distinctBy { it.type to it.id } }
    fun List<CatalogItem>.find(item: CatalogItem) = firstOrNull { it.type == item.type && it.id == item.id }
    val first = current.firstOrNull()
    if (first == null) {
        val titles = pictured.firstOrNull { it.isNotEmpty() }?.take(HeroTitles) ?: return emptyList()
        val start = (day % titles.size).toInt()
        return titles.drop(start) + titles.take(start)
    }
    val row = pictured.firstOrNull { it.find(first) != null }.orEmpty()
    val kept = current.map { item -> row.find(item) ?: pictured.firstNotNullOfOrNull { it.find(item) } ?: item }
    return (kept + row.filter { kept.find(it) == null }).take(HeroTitles)
}

/** The large titles, or none when the setting is off. They are picked again each time Home opens. */
@Composable
internal fun rememberHeroTitles(rows: List<HomeCatalog>, active: Boolean): List<CatalogItem> {
    val day = remember(active) { heroDay() }
    var shown by remember(active) { mutableStateOf(emptyList<CatalogItem>()) }
    if (!LocalHomeHero.current) return emptyList()
    val titles = remember(rows, active) { heroTitles(rows, shown, day) }
    SideEffect { shown = titles }
    return titles
}

/** Whether the top of the large titles is in view, where the header makes room for them. */
internal fun LazyListState.isAtHero(slack: Int): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= slack && layoutInfo.visibleItemsInfo.firstOrNull()?.key == HeroKey

/** An IMDb rating as "8.0". Add-ons send 0 or "N/A" for titles without one. */
internal fun ratingLabel(rating: String?): String? {
    val tenths = ((rating?.trim()?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 } ?: return null) * 10).roundToInt()
    return "${tenths / 10}.${tenths % 10}"
}

/** The [ratingLabel] in the corner of a poster, when the setting is on. */
@Composable
internal fun PosterRating(label: String?, modifier: Modifier = Modifier) {
    if (label == null || !LocalPosterRatings.current) return
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = "IMDb rating $label" }
            .background(Color(0xCC09090B), RoundedCornerShape(6.dp)).height(22.dp).padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(Icons.Rounded.Star, null, tint = Color(0xFFD4D4D8), modifier = Modifier.size(12.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Large titles at the top of Home, under the floating header. They follow each other in a circle. [pull] is how
 * far the page is pulled down, in pixels: the picture grows by as much.
 */
@Composable
internal fun HomeHero(
    titles: List<CatalogItem>,
    active: Boolean,
    pull: () -> Float,
    isSaved: (CatalogItem) -> Boolean,
    onOpen: (CatalogItem) -> Unit,
    onSave: suspend (CatalogItem) -> Unit,
) {
    val window = LocalWindowInfo.current.containerSize
    val (width, height) = with(LocalDensity.current) { window.width.toDp() to window.height.toDp() }
    // A phone on its side has room for little more than the name and the buttons between its two bars.
    val short = height < 480.dp
    val wide = width >= 600.dp
    val heroHeight = when {
        short -> 250.dp
        wide -> (height * .54f).coerceIn(320.dp, 520.dp)
        // On a phone the first row below still fits above the navigation.
        else -> (height * .64f).coerceIn(320.dp, 640.dp)
    }
    // The circle starts in the middle, far from both ends. A new number of titles starts it again at the first.
    val pager = key(titles.size) {
        rememberPagerState(if (titles.size > 1) Int.MAX_VALUE / 2 / titles.size * titles.size else 0) {
            if (titles.size > 1) Int.MAX_VALUE else 1
        }
    }
    var touched by remember { mutableStateOf(false) }
    val turns = active && !touched && titles.size > 1 && !LocalReducedMotion.current && !LocalScreenReader.current
    LaunchedEffect(pager, pager.settledPage, turns) {
        if (!turns) return@LaunchedEffect
        // Leaving the page can stop a turn halfway.
        if (!pager.isScrollInProgress && pager.currentPageOffsetFraction != 0f) pager.scrollToPage(pager.currentPage)
        delay(HeroStayMillis)
        pager.animateScrollToPage(pager.settledPage + 1, animationSpec = tween(HeroTurnMillis))
    }
    Box(
        Modifier.fillMaxWidth()
            .layout { measurable, constraints ->
                val full = heroHeight.roundToPx() + pull().roundToInt()
                val placeable = measurable.measure(constraints.copy(minHeight = full, maxHeight = full))
                layout(placeable.width, full) { placeable.place(0, 0) }
            }
            // Only watches, so the page and the titles still get every touch.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) touched = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                }
            },
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), pageSize = HeroPageSize, beyondViewportPageCount = 1) { page ->
            val item = titles[page % titles.size]
            HeroPage(
                item, heroHeight, short, wide, pull,
                offset = { pager.getOffsetDistanceInPages(page) },
                saved = isSaved(item), onOpen = { onOpen(item) }, onSave = { onSave(item) },
            )
        }
        if (titles.size > 1) {
            HeroDots(pager, titles.size, Modifier.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter).padding(horizontal = PageGutter))
        }
    }
}

@Composable
private fun HeroDots(pager: PagerState, count: Int, modifier: Modifier) {
    Row(
        modifier.height(HeroDotsHeight).semantics(mergeDescendants = true) { contentDescription = "Title ${pager.currentPage % count + 1} of $count" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            Box(Modifier.size(6.dp).background(Color.White.copy(alpha = if (index == pager.currentPage % count) 1f else .35f), CircleShape))
        }
    }
}

private val HeroDotsHeight = 30.dp

/**
 * Fills the width. Home has no size behind another tab, and there the pager would never stop adding pages
 * that have no width either.
 */
private val HeroPageSize = object : PageSize {
    override fun Density.calculateMainAxisPageSize(availableSpace: Int, pageSpacing: Int): Int = availableSpace.coerceAtLeast(1)
}

/** How much slower than its page a picture moves, as a part of the width. */
private const val HeroParallax = .25f

/** One of the titles. [offset] is how many pages it is away from the middle. */
@Composable
private fun HeroPage(
    item: CatalogItem,
    height: Dp,
    short: Boolean,
    wide: Boolean,
    pull: () -> Float,
    offset: () -> Float,
    saved: Boolean,
    onOpen: () -> Unit,
    onSave: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val parallax = if (LocalReducedMotion.current) 0f else HeroParallax
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().clipToBounds()) {
        FadingArtwork(
            item.background, null,
            Modifier.fillMaxWidth().height(height).graphicsLayer {
                val grown = 1f + pull() / size.height
                scaleX = grown
                scaleY = grown
                transformOrigin = TransformOrigin(.5f, 0f)
                translationX = -offset() * size.width * parallax
            },
        )
        if (wide) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(.65f), .6f to Color.Transparent)))
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(.45f to Color.Transparent, .78f to background.copy(alpha = .72f), 1f to background),
            ),
        )
        Column(
            Modifier.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter).widthIn(max = 520.dp)
                .padding(start = PageGutter, end = PageGutter, bottom = HeroDotsHeight),
            horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HeroName(item, wide, if (short) 48.dp else 84.dp)
            // A phone on its side has no room under the header for more than the name and buttons.
            if (!short) HeroFacts(item)
            item.description?.takeIf { !short }?.let(::tidyTruncatedText)?.takeIf(String::isNotBlank)?.let {
                Text(
                    it,
                    color = Color(0xFFD4D4D8),
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                    textAlign = if (wide) TextAlign.Start else TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onOpen, Modifier.height(44.dp), shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 28.dp)) {
                    Text("Details", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                FilledTonalIconButton(
                    onClick = { scope.launch { onSave() } },
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(
                        if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        if (saved) "Remove from library" else "Add to library",
                        Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** The title's logo, or its name when it has none. */
@Composable
private fun HeroName(item: CatalogItem, wide: Boolean, logoHeight: Dp) {
    val logo = item.logo?.takeIf(String::isNotBlank)
    var analysis by remember(logo) { mutableStateOf<LogoAnalysis?>(null) }
    var failed by remember(logo) { mutableStateOf(false) }
    if (logo == null || failed) {
        Text(
            item.name,
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            textAlign = if (wide) TextAlign.Start else TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        // The logo's height is known only once it loads, so its space is held to keep the title from jumping.
        Box(Modifier.height(logoHeight), contentAlignment = if (wide) Alignment.BottomStart else Alignment.BottomCenter) {
            AsyncImage(
                model = rememberLogoRequest(logo),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                colorFilter = if (analysis?.dark == true) ColorFilter.tint(Color.White) else null,
                onSuccess = { analysis = runCatching { it.analyzeLogo() }.getOrNull() },
                onError = { failed = true },
                modifier = Modifier.logoBox(analysis, .66f, logoHeight),
            )
        }
    }
}

@Composable
private fun HeroFacts(item: CatalogItem) {
    val year = item.releaseInfo?.let(::detailYears)?.takeIf(String::isNotBlank)
    val rating = ratingLabel(item.imdbRating)
    if (year == null && rating == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        year?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
        rating?.let {
            Row(
                Modifier.semantics(mergeDescendants = true) { contentDescription = "IMDb rating $it" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Rounded.Star, null, tint = Color(0xFFD4D4D8), modifier = Modifier.size(15.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
        }
    }
}
