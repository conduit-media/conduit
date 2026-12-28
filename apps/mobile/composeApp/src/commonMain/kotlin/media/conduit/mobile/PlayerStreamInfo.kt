package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import media.conduit.mobile.account.ProfileSnapshot
import media.conduit.mobile.downloads.isDownload
import media.conduit.mobile.foundation.PlaybackInfoTransparencyRange
import kotlin.math.roundToInt

@Composable
internal fun PlayerStreamInfoDialog(
    request: PlaybackRequest,
    playback: PlaybackState,
    snapshot: ProfileSnapshot?,
    transparency: Int,
    onShowDetails: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val source = request.source
    val addon = snapshot?.addons?.firstOrNull { it.id == source?.addonId }
    val provider = (addon?.manifest?.get("name") as? JsonPrimitive)?.contentOrNull ?: addon?.manifestId
    val media = request.metadata
    val tech = playback.streamDetails
    val resolution = if (playback.videoWidth > 0 && playback.videoHeight > 0) {
        "${playback.videoWidth} × ${playback.videoHeight}"
    } else null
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
    val title = media?.name ?: request.mediaItem?.name ?: request.title
    val showSection = if (request.identity.mediaType == "series") "Show" else "Title"
    val overview = media?.description ?: request.mediaItem?.description
    val episodeOverview = request.episodes.firstOrNull { it.id == request.identity.videoId }
        ?.let { it.overview ?: it.description }
    val streamDescription = request.streamDescription?.takeUnless { it == source?.title || it == source?.name }
    val runtime = media?.runtime?.takeIf(String::isNotBlank) ?: playback.durationMs.takeIf { it >= 60_000 }?.let {
        val minutes = it / 60_000
        if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
    }

    val sourceInfo: @Composable () -> Unit = {
        PlaybackInfoSection(
            title = "Source",
            "Delivery" to connection,
            "Player" to engine,
            heading = provider ?: source?.name,
            description = listOfNotNull(
                source?.name?.takeUnless { it == provider },
                source?.title?.takeUnless { it == source.name },
                streamDescription,
                source?.filename?.takeUnless { it == source.title || it == source.name || it == streamDescription },
            ).filter(String::isNotBlank).joinToString("\n"),
        )
    }
    val showInfo: @Composable () -> Unit = {
        PlaybackInfoSection(
            title = showSection,
            "Released" to (media?.releaseInfo ?: request.mediaItem?.releaseInfo),
            "Runtime" to runtime,
            "Genres" to media?.genres?.joinToString(", "),
            "Rating" to media?.contentRating,
            "IMDb" to (media?.imdbRating ?: request.mediaItem?.imdbRating),
            "Cast" to media?.cast?.take(5)?.joinToString(", "),
            description = episodeOverview ?: overview,
        )
    }
    val playbackInfo: @Composable () -> Unit = {
        PlaybackInfoSection(
            title = "Video",
            "Codec" to tech?.videoCodec,
            "Resolution" to resolution,
            "Frame rate" to tech?.frameRate?.takeIf { it.isFinite() && it > 0 }
                ?.let { "${(it * 1000).roundToInt() / 1000.0} fps" },
            "Bitrate" to tech?.videoBitrate?.takeIf { it >= 1000 }?.let { "${it / 1000} kb/s" },
        )
        PlaybackInfoSection(
            title = "Audio",
            "Codec" to tech?.audioCodec,
            "Track" to tech?.audio,
            "Channels" to tech?.audioChannels?.takeIf { it > 0 }?.let {
                when (it) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    else -> "$it channels"
                }
            },
        )
        PlaybackInfoSection(title = "Subtitles", heading = tech?.let { it.subtitle ?: "Off" })
    }

    val window = LocalWindowInfo.current.containerSize
    val sidePadding = if (window.width > window.height) 40.dp else 20.dp
    DialogFrame(
        label = "Playback info",
        onDismiss = onDismiss,
        fullscreen = true,
        containerColor = MaterialTheme.colorScheme.background.copy(
            alpha = 1f - transparency.coerceIn(PlaybackInfoTransparencyRange) / 100f,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = sidePadding, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                onShowDetails?.let { TextButton(onClick = it) { Text("Full details") } }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close playback info") }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(end = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                playerEpisodeLabel(request)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 600.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                sourceInfo()
                                showInfo()
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                playbackInfo()
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            sourceInfo()
                            playbackInfo()
                            showInfo()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackInfoSection(
    title: String,
    vararg fields: Pair<String, String?>,
    heading: String? = null,
    description: String? = null,
) {
    val rows = fields.filter { !it.second.isNullOrBlank() }
    if (rows.isEmpty() && description.isNullOrBlank() && heading.isNullOrBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title, Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        heading?.takeIf(String::isNotBlank)?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        }
        description?.takeIf(String::isNotBlank)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (rows.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rows.forEach { (label, value) ->
                    Column(Modifier.widthIn(max = 260.dp)) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value.orEmpty(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

internal fun playbackTrackName(label: String?, language: String?): String? {
    val name = label?.takeIf(String::isNotBlank)
    val languageLabel = trackLanguageCode(language, label)?.let { languageName(it) ?: it }
    return when {
        name == null -> languageLabel
        languageLabel == null || name.contains(languageLabel, ignoreCase = true) -> name
        else -> "$name · $languageLabel"
    }
}
