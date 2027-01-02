package media.conduit.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import media.conduit.mobile.account.titleKey
import media.conduit.mobile.foundation.LocalReducedMotion
import media.conduit.mobile.foundation.LocalScreenReader
import media.conduit.mobile.foundation.SecureStore

private const val AutoDismissMs = 15_000L

@Serializable
internal data class OpenTitle(val profileId: String, val mediaType: String, val mediaId: String)

/** Keeps which title is in the player. One that is still there at launch means the app closed during playback. */
internal class OpenTitleStore(private val store: SecureStore) {
    fun save(title: OpenTitle?) {
        if (title == null) store.remove(Key) else store.put(Key, ProtocolJson.encodeToString(title))
    }

    /** Forgets the title, so that it is only offered once. */
    fun take(): OpenTitle? = store.get(Key)
        ?.also { store.remove(Key) }
        ?.let { runCatching { ProtocolJson.decodeFromString<OpenTitle>(it) }.getOrNull() }

    private companion object { const val Key = "playback.open-title.v1" }
}

/** What Continue Watching would play for this title: the same video, or the next released one once that is finished. */
internal fun OpenTitle.playable(entries: List<ContinueWatchingEntry>?): ContinueWatchingEntry? = entries?.firstOrNull {
    titleKey(it.progress.mediaType, it.progress.mediaId) == titleKey(mediaType, mediaId) && it.targetVideoId != null
}

/** The title to offer now, if any, and what ends the offer. */
internal class ReopenOffer(val entry: ContinueWatchingEntry?, val onPlay: () -> Unit, val onDismiss: () -> Unit)

/**
 * Offers to go on with the title that was playing when the app closed. The offer ends after a while,
 * when dismissed, and as soon as the viewer opens anything else.
 */
@Composable
internal fun rememberReopenOffer(
    store: SecureStore,
    session: PlaybackSessionController,
    profileId: String?,
    entries: List<ContinueWatchingEntry>?,
    enabled: Boolean,
    /** Whether the page on screen has room for the offer. */
    visible: Boolean,
    titleOpen: Boolean,
    onPlay: (ContinueWatchingEntry) -> Unit,
): ReopenOffer {
    val openTitles = remember(store) { OpenTitleStore(store) }
    // Read before the effect below forgets it.
    var offered by remember { mutableStateOf(openTitles.take().takeIf { enabled }) }
    val playing = session.state.request?.identity?.let { OpenTitle(it.profileId, it.mediaType, it.mediaId) }
    LaunchedEffect(playing) { openTitles.save(playing) }

    val movedOn = titleOpen || session.state.targetIdentity != null
    LaunchedEffect(movedOn, enabled) { if (movedOn || !enabled) offered = null }

    val found = remember(offered, profileId, entries) { offered?.takeIf { it.profileId == profileId }?.playable(entries) }
    val entry = rememberAllowed(remember(found) { listOfNotNull(found) }) { it.progress.rated() }.items.firstOrNull()
        .takeIf { visible && !movedOn }

    var seen by remember { mutableStateOf(false) }
    val screenReader = LocalScreenReader.current
    LaunchedEffect(entry != null) { if (entry != null) seen = true }
    LaunchedEffect(seen, screenReader) {
        if (!seen || screenReader) return@LaunchedEffect
        delay(AutoDismissMs)
        offered = null
    }
    return ReopenOffer(entry, onPlay = { offered = null; entry?.let(onPlay) }, onDismiss = { offered = null })
}

/** The offer on phones and tablets. A swipe down dismisses it. */
@Composable
internal fun ReopenPrompt(offer: ReopenOffer, visible: Boolean, aboveNavigation: Boolean, modifier: Modifier = Modifier) {
    val entry = offer.entry.takeIf { visible }
    // The card still needs its title while it leaves.
    var last by remember { mutableStateOf<ContinueWatchingEntry?>(null) }
    SideEffect { if (entry != null) last = entry }
    AnimatedVisibility(
        entry != null,
        // Above the navigation bar, whose height does not include the system's own bar.
        modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(start = 12.dp, end = 12.dp, bottom = if (aboveNavigation) 92.dp else 12.dp),
        enter = fadeIn(fadeSpec(ScreenMillis)) + slideInVertically(fadeSpec(ScreenMillis)) { it },
        exit = fadeOut(fadeSpec()) + slideOutVertically(fadeSpec()) { it },
    ) {
        (entry ?: last)?.let { title ->
            ReopenCard(title, offer.onPlay, offer.onDismiss)
        }
    }
}

@Composable
private fun ReopenCard(entry: ContinueWatchingEntry, onPlay: () -> Unit, onDismiss: () -> Unit) {
    val progress = entry.progress
    val resuming = entry.presentation.kind == ContinueWatchingKind.InProgress

    var dragged by remember { mutableFloatStateOf(0f) }
    val dismissDistance = with(LocalDensity.current) { 32.dp.toPx() }
    val flingSpeed = with(LocalDensity.current) { 400.dp.toPx() }
    val reducedMotion = LocalReducedMotion.current
    Surface(
        modifier = Modifier
            .widthIn(max = 480.dp)
            .offset { IntOffset(0, dragged.roundToInt()) }
            .draggable(
                rememberDraggableState { dragged = (dragged + it).coerceAtLeast(0f) },
                Orientation.Vertical,
                onDragStopped = { speed ->
                    if (dragged > dismissDistance || speed > flingSpeed) onDismiss()
                    else if (reducedMotion) dragged = 0f
                    else animate(dragged, 0f) { value, _ -> dragged = value }
                },
            )
            .semantics {
                liveRegion = LiveRegionMode.Polite
                dismiss("Dismiss") { onDismiss(); true }
            },
        color = Color(0xFF151518),
        contentColor = Color.White,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = .16f)),
        shadowElevation = 12.dp,
    ) {
        Column(
            Modifier.clickable(onClickLabel = if (resuming) "Resume" else "Play the next episode", role = Role.Button, onClick = onPlay),
        ) {
            ReopenCardContent(entry)
        }
    }
}

/** Picture, title, episode and how far it got, for the phone and TV cards. */
@Composable
internal fun ColumnScope.ReopenCardContent(entry: ContinueWatchingEntry) {
    val progress = entry.progress
    val blurred = LocalContinueWatchingDisplay.current.blurEpisodes && entry.spoils
    val episodeTitle = entry.episodeTitle?.takeIf { progress.mediaType == "series" && it.isNotBlank() }
    val episodeLine = listOfNotNull(entry.episodeLabel, episodeTitle).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clearAndSetSemantics { },
        ) { WideArtwork(entry.item.name, entry.picture, entry.metadata, entry.item.poster, blurred) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(entry.item.name, style = SettingsTitleStyle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (episodeLine.isNotEmpty()) Text(episodeLine, color = SoftText, style = CreditTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(continueWatchingBadgeLabel(progress, entry.presentation, metadataReady = true), color = SoftText, style = CreditTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = 4.dp).size(32.dp), tint = MaterialTheme.colorScheme.primary)
    }
    if (entry.presentation.kind == ContinueWatchingKind.InProgress && progress.durationMs > 0) {
        ConduitProgress({ (progress.positionMs.toFloat() / progress.durationMs).coerceIn(0f, 1f) }, Modifier.clearAndSetSemantics { }, height = 3.dp)
    }
}
