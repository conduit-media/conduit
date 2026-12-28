package media.conduit.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import media.conduit.mobile.account.ProfileSnapshot

@Composable
internal fun PlayerStreamInfoDialog(
    request: PlaybackRequest,
    playback: PlaybackState,
    snapshot: ProfileSnapshot?,
    onDismiss: () -> Unit,
) {
    val source = request.source
    val addon = snapshot?.addons?.firstOrNull { it.id == source?.addonId }
    val provider = (addon?.manifest?.get("name") as? JsonPrimitive)?.contentOrNull ?: addon?.manifestId
    val resolution = if (playback.videoWidth > 0 && playback.videoHeight > 0) {
        "${playback.videoWidth} × ${playback.videoHeight}"
    } else null
    val engine = when (playback.engine) {
        NativePlaybackEngine.Media3 -> "Media3"
        NativePlaybackEngine.Libmpv -> "mpv"
        NativePlaybackEngine.MPVKit -> "MPVKit"
    }
    val details = listOfNotNull(
        provider?.let { "Add-on" to it },
        source?.name?.takeIf(String::isNotBlank)?.let { "Source" to it },
        source?.title?.takeIf { it.isNotBlank() && it != source.name }?.let { "Stream" to it },
        source?.filename?.takeIf { it.isNotBlank() && it != source.title && it != source.name }?.let { "File" to it },
        resolution?.let { "Resolution" to it },
        "Player" to engine,
    )

    ConduitDialog(
        title = "Stream info",
        onDismiss = onDismiss,
        confirm = DialogAction("Done", onClick = onDismiss),
        cancel = null,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            details.forEach { (label, value) ->
                Column {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
