package media.conduit.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The night mode switch in the audio panel. Engines without the filters for it pass none. */
internal data class NightModeControl(
    val saved: Boolean,
    /** Encoded audio goes straight to a receiver, so the player cannot change it. */
    val passthrough: Boolean,
    val onChange: (Boolean) -> Unit,
) {
    val on get() = saved && !passthrough
    val detail get() = if (passthrough) {
        "Not available while your receiver decodes the audio"
    } else {
        "Makes quiet voices louder and loud sounds quieter"
    }
}

@Composable
internal fun NightModeRow(nightMode: NightModeControl, modifier: Modifier = Modifier) {
    val enabled = !nightMode.passthrough
    Row(
        modifier.fillMaxWidth()
            .focusRing(RoundedCornerShape(12.dp), Color.White)
            .toggleable(nightMode.on, enabled = enabled, role = Role.Switch, onValueChange = nightMode.onChange)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Night mode", color = Color.White.copy(alpha = if (enabled) 1f else .45f), fontWeight = FontWeight.SemiBold)
            Text(nightMode.detail, color = Color.White.copy(alpha = .76f), style = MaterialTheme.typography.bodySmall)
        }
        Switch(nightMode.on, null, enabled = enabled, colors = conduitSwitchColors())
    }
}

/**
 * mpv's `af` for night mode, the same as in the desktop app. It raises quiet sounds, lowers loud ones and keeps peaks
 * below full scale. `link=maximum` treats all channels alike, so surround sound keeps its balance.
 */
internal fun mpvAudioFilter(nightMode: Boolean): String = if (!nightMode) "" else
    "lavfi=[acompressor=threshold=-30dB:ratio=4:attack=20:release=250:makeup=9dB:knee=6dB:link=maximum," +
        "alimiter=limit=0.89:level=0:latency=1,aformat=sample_fmts=fltp]"
