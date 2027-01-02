package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import media.conduit.mobile.foundation.SubtitleStyle

/** One audio or subtitle track, from whichever engine is playing. */
data class PlayerTrack(
    /** Stays the same when the video loads again. */
    val key: String,
    val languageKey: String,
    val languageName: String,
    val name: String,
    val detail: String? = null,
    val selected: Boolean,
    val supported: Boolean = true,
    /** From an add-on rather than the video file. */
    val external: Boolean = false,
    /** Made of images, as PGS and VobSub are. */
    val image: Boolean = false,
    val onSelect: () -> Unit,
)

internal fun isImageSubtitle(codec: String?): Boolean = codec?.contains(Regex("pgs|vobsub|dvd_?sub|dvb_?sub", RegexOption.IGNORE_CASE)) == true

/**
 * Subtitles by language, with [preferredLanguage] at the top. The video's own subtitles come before those from
 * add-ons, so choosing a language picks an embedded track when there is one. Images come last.
 */
internal fun subtitleLanguages(tracks: List<PlayerTrack>, preferredLanguage: String?): List<Pair<String, List<PlayerTrack>>> =
    tracks.sortedWith(compareBy({ it.image }, { it.external }, { it.name.lowercase() }))
        .groupBy(PlayerTrack::languageKey)
        .toList()
        .sortedWith(compareBy({ it.first != preferredLanguage }, { it.first == "und" }, { it.second.first().languageName }))

/**
 * [subtitleLanguages] for an open menu: what it lists stays in place, and what add-ons find later goes last, but
 * still before images in the same language.
 */
@Composable
internal fun rememberSubtitleLanguages(tracks: List<PlayerTrack>, preferredLanguage: String?): List<Pair<String, List<PlayerTrack>>> {
    val places = remember { mutableMapOf<String, Int>() }
    return remember(tracks, preferredLanguage) { subtitleLanguages(tracks, preferredLanguage).keepPlaces(places) }
}

internal fun List<Pair<String, List<PlayerTrack>>>.keepPlaces(places: MutableMap<String, Int>): List<Pair<String, List<PlayerTrack>>> {
    fun place(key: String) = places.getOrPut(key) { places.size }
    return map { (language, tracks) ->
        place("language $language")
        language to tracks.onEach { place(it.key) }.sortedWith(compareBy({ it.image }, { place(it.key) }))
    }.sortedBy { place("language ${it.first}") }
}

/** What choosing a language plays. */
internal fun List<PlayerTrack>.firstPlayable(): PlayerTrack = firstOrNull(PlayerTrack::supported) ?: first()

@Composable
internal fun PlayerSubtitlePanel(
    playerTracks: List<PlayerTrack>,
    preferredLanguage: String?,
    /** Add-ons are still being asked for subtitles. */
    loading: Boolean,
    onPlayerOff: () -> Unit,
    style: SubtitleStyle,
    onStyleChange: (SubtitleStyle) -> Unit,
    delayMs: Long,
    onDelayChange: (Long) -> Unit,
    onSyncByEar: () -> Unit,
    onAutoSync: suspend () -> SubtitleAutoSyncResult,
    onDismiss: () -> Unit,
) {
    val burnIn = LocalBurnInMenu.current
    val tracks = burnIn?.tracks(playerTracks) ?: playerTracks
    val onOff = burnIn?.turnOff(onPlayerOff) ?: onPlayerOff
    val languages = rememberSubtitleLanguages(tracks, preferredLanguage)
    // The engine reports a choice a moment later, so the rows follow the tap until then.
    val reported = tracks.firstOrNull(PlayerTrack::selected)?.key
    var chosen by remember(reported) { mutableStateOf(reported) }
    var lastLanguage by remember { mutableStateOf<String?>(null) }
    val language = tracks.firstOrNull { it.key == chosen }?.languageKey
        ?: lastLanguage?.takeIf { last -> languages.any { it.first == last } }
        ?: languages.firstOrNull()?.first
    fun choose(track: PlayerTrack) {
        chosen = track.key
        lastLanguage = track.languageKey
        track.onSelect()
        // The video loads again, or a message says why not.
        if (track.image && track.external) onDismiss()
    }
    Column(Modifier.widthIn(max = 1_100.dp)) {
        PlayerPanelHeader("Subtitles", onDismiss)
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) {
                ColumnLabel("Languages")
                LazyColumn(Modifier.swallowTaps(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        SubtitleRow("Disabled", selected = chosen == null) {
                            lastLanguage = language
                            chosen = null
                            onOff()
                        }
                    }
                    items(languages, key = { it.first }) { (key, choices) ->
                        SubtitleRow(
                            choices.first().languageName,
                            selected = chosen != null && key == language,
                            enabled = choices.any(PlayerTrack::supported),
                        ) { choose(choices.firstPlayable()) }
                    }
                    if (loading || languages.isEmpty()) item {
                        Text(
                            if (loading) "Loading subtitles…" else "No subtitles found",
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            color = Color.White.copy(alpha = .65f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            Column(Modifier.weight(1.2f)) {
                if (languages.isNotEmpty()) ColumnLabel("Variants")
                LazyColumn(Modifier.swallowTaps(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(languages.firstOrNull { it.first == language }?.second.orEmpty(), key = PlayerTrack::key) { track ->
                        SubtitleRow(track.name, selected = track.key == chosen, enabled = track.supported) { choose(track) }
                    }
                }
            }
            Column(Modifier.weight(1.2f)) {
                ColumnLabel("Subtitle settings")
                SubtitleStyleControls(
                    style = style,
                    onChange = onStyleChange,
                    modifier = Modifier.swallowTaps().verticalScroll(rememberScrollState()),
                    contentColor = Color.White,
                    delayMs = delayMs,
                    onDelayChange = onDelayChange,
                    onSyncByEar = onSyncByEar,
                    onAutoSync = onAutoSync,
                )
            }
        }
    }
}

@Composable
private fun ColumnLabel(text: String) {
    Text(
        text,
        Modifier.padding(top = 2.dp, bottom = 8.dp).semantics { heading() },
        color = Color.White.copy(alpha = .65f),
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun SubtitleRow(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.focusRing(shape, Color.White).semantics { this.selected = selected },
        shape = shape,
        color = if (selected) accent.copy(alpha = .18f) else Color.White.copy(alpha = .05f),
        contentColor = Color.White.copy(alpha = if (enabled) 1f else .38f),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = accent)
        }
    }
}
