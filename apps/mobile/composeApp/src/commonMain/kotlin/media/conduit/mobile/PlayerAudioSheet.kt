package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class AudioSheetTrack(
    val display: AudioTrackDisplay,
    val selected: Boolean,
    val enabled: Boolean,
    val onSelect: () -> Unit,
)

@Composable
internal fun BoxScope.PlayerAudioSheet(tracks: List<AudioSheetTrack>, nightMode: NightModeControl? = null, onDismiss: () -> Unit) {
    Column(Modifier.align(Alignment.CenterStart).widthIn(max = 400.dp)) {
        PlayerPanelHeader("Audio tracks", onDismiss)
        if (tracks.isEmpty()) {
            Text("No audio tracks", Modifier.padding(10.dp))
        } else {
            LazyColumn(Modifier.weight(1f, fill = false).padding(top = 8.dp).heightIn(max = 300.dp).swallowTaps(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tracks) { AudioSheetRow(it, Modifier.fillMaxWidth()) }
            }
        }
        nightMode?.let { NightModeRow(it, Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun AudioSheetRow(track: AudioSheetTrack, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = track.onSelect,
        enabled = track.enabled,
        modifier = modifier.focusRing(shape, Color.White).initialFocus(track.selected).semantics { selected = track.selected },
        shape = shape,
        color = if (track.selected) accent.copy(alpha = .18f) else Color.White.copy(alpha = .05f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    track.display.title,
                    color = Color.White.copy(alpha = if (track.enabled) 1f else .45f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.display.detail.isNotBlank()) Text(
                    track.display.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = if (track.enabled) .76f else .4f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (track.selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = accent)
        }
    }
}
