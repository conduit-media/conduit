package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.downloads.isDownload
import kotlin.math.roundToInt

@Composable
internal fun PlayerStreamInfoDialog(
    request: PlaybackRequest,
    playback: PlaybackState,
    snapshot: ProfileSnapshot?,
    onShowDetails: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val source = request.source
    val addon = snapshot?.addons?.firstOrNull { it.id == source?.addonId }
    val provider = (addon?.manifest?.get("name") as? JsonPrimitive)?.contentOrNull ?: addon?.manifestId
    val tech = playback.streamDetails
    val engine = when (playback.engine) {
        NativePlaybackEngine.Media3 -> "Media3"
        NativePlaybackEngine.Libmpv -> "mpv"
        NativePlaybackEngine.MPVKit -> "MPVKit"
    }
    val connection = when {
        request.isDownload -> "Download"
        request.p2pRequestId != null -> "Peer-to-peer"
        source?.kind == "url" -> "Direct stream"
        else -> null
    }
    val sections = listOf(
        "Source" to listOf(
            "Add-on" to (provider ?: source?.name),
            "Delivery" to connection,
            "Player" to engine,
            "File" to source?.filename,
        ),
        "Video" to listOf(
            "Codec" to videoCodecName(tech?.videoCodec),
            "Resolution" to if (playback.videoWidth > 0 && playback.videoHeight > 0) "${playback.videoWidth} × ${playback.videoHeight}" else null,
            "Frame rate" to tech?.frameRate?.takeIf { it.isFinite() && it > 0 }
                ?.let { "${((it * 1000).roundToInt() / 1000.0).toString().removeSuffix(".0")} fps" },
            "Bitrate" to tech?.videoBitrate?.takeIf { it >= 1000 }?.let(::formatBitrate),
        ),
        "Audio" to listOf(
            "Track" to tech?.audio,
            "Codec" to audioFormat(codec = tech?.audioCodec),
            "Channels" to audioFormat(channelCount = tech?.audioChannels),
        ),
        "Subtitles" to listOf("Track" to tech?.let { it.subtitle ?: "Off" }),
    ).map { (title, fields) -> title to fields.filter { !it.second.isNullOrBlank() } }.filter { it.second.isNotEmpty() }

    PlayerPanel("Playback info", onDismiss) {
        Column {
            PlayerPanelHeader("Playback info", onDismiss) {
                onShowDetails?.let { TextButton(onClick = it) { Text("Full details") } }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                sections.forEach { (title, fields) -> InfoSection(title, fields) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoSection(title: String, fields: List<Pair<String, String?>>) {
    val muted = Color.White.copy(alpha = .65f)
    Column {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fields.forEach { (label, value) ->
                Column {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = muted)
                    Text(value.orEmpty(), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** The engines name codecs differently: a MIME subtype from Media3, a long description from mpv. */
internal fun videoCodecName(codec: String?): String? {
    val name = codec?.lowercase() ?: return null
    return when {
        "avc" in name || "h264" in name || "h.264" in name -> "H.264"
        "hevc" in name || "h265" in name || "h.265" in name -> "HEVC"
        "av1" in name || "av01" in name -> "AV1"
        "vp9" in name -> "VP9"
        "vp8" in name -> "VP8"
        "dolby-vision" in name -> "Dolby Vision"
        else -> codec
    }
}

internal fun formatBitrate(bitsPerSecond: Long): String =
    if (bitsPerSecond >= 1_000_000) "${(bitsPerSecond / 100_000.0).roundToInt() / 10.0} Mbps" else "${bitsPerSecond / 1000} kbps"

/** Named like the rows of the audio panel. */
private fun audioFormat(codec: String? = null, channelCount: Int? = null): String? =
    if (codec == null && channelCount == null) null
    else audioTrackDisplay(AudioTrackDisplayInfo(title = "", languageName = "", codec = codec, channelCount = channelCount?.takeIf { it > 0 }), "").format

internal fun playbackTrackName(label: String?, language: String?): String? {
    val name = label?.takeIf(String::isNotBlank)
    val languageLabel = trackLanguageCode(language, label)?.let { languageName(it) ?: it }
    return when {
        name == null -> languageLabel
        languageLabel == null || name.contains(languageLabel, ignoreCase = true) -> name
        else -> "$name · $languageLabel"
    }
}
