package media.conduit.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import media.conduit.mobile.foundation.LocalReducedMotion

internal data class AudioSheetTrack(
    val display: AudioTrackDisplay,
    val selected: Boolean,
    val enabled: Boolean,
    val onSelect: () -> Unit,
)

@Composable
internal fun BoxScope.TranslucentAudioSheet(tracks: List<AudioSheetTrack>, onDismiss: () -> Unit) {
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .22f)).clickable(
        onClickLabel = "Dismiss audio tracks",
        onClick = onDismiss,
    ))
    val reduceMotion = LocalReducedMotion.current
    AnimatedVisibility(
        visibleState = remember { MutableTransitionState(false).apply { targetState = true } },
        modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(horizontal = 20.dp, vertical = 14.dp),
        enter = slideInVertically(tween(if (reduceMotion) 0 else 240)) { it / 2 } +
            fadeIn(tween(if (reduceMotion) 0 else 180)),
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 500.dp).fillMaxWidth(),
            color = Color(0x73191C23),
            contentColor = Color.White,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, Color.White.copy(alpha = .16f)),
        ) {
            Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Audio tracks",
                        Modifier.weight(1f).padding(start = 2.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close audio tracks") }
                }
                if (tracks.isEmpty()) {
                    Text("No audio tracks", Modifier.padding(10.dp))
                } else {
                    LazyColumn(Modifier.heightIn(max = 176.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(tracks) { TranslucentAudioTrackRow(it, Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslucentAudioTrackRow(track: AudioSheetTrack, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = track.onSelect,
        enabled = track.enabled,
        modifier = modifier.semantics { selected = track.selected },
        shape = RoundedCornerShape(12.dp),
        color = if (track.selected) accent.copy(alpha = .17f) else Color.Black.copy(alpha = .18f),
        border = BorderStroke(1.dp, if (track.selected) accent.copy(alpha = .75f) else Color.White.copy(alpha = .14f)),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    track.display.primary.substringBefore(" ("),
                    color = Color.White.copy(alpha = if (track.enabled) 1f else .45f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val format = track.display.primary.substringAfter(" (", "").removeSuffix(")")
                Text(
                    format.ifBlank { track.display.secondary },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = if (track.enabled) .76f else .4f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (track.selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = accent)
        }
    }
}
