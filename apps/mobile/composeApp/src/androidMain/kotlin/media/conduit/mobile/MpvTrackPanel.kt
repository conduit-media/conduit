package media.conduit.mobile

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.media3.common.C
import media.conduit.mobile.foundation.SubtitleStyle
import media.conduit.mobile.tv.TvAudioDrawer
import media.conduit.mobile.tv.TvSubtitleDrawer

@Composable
internal fun BoxScope.MpvTrackPanel(
    view: ConduitMpvView,
    type: Int,
    revision: Int,
    preferredSubtitleLanguage: String,
    subtitleStyle: SubtitleStyle,
    onSubtitleStyleChanged: (SubtitleStyle) -> Unit,
    subtitleDelayMs: Long,
    onSubtitleDelayChanged: (Long) -> Unit,
    onSyncByEar: () -> Unit,
    onAutoSync: suspend () -> SubtitleAutoSyncResult,
    onSubtitleSelectionChanged: (String?, String?, String?, Boolean) -> Unit,
    onAudioSelected: (MpvTrack) -> Unit,
    subtitlesLoading: Boolean,
    nightMode: NightModeControl,
    onDismiss: () -> Unit,
) {
    val tracks = remember(view, type, revision) {
        view.tracks(if (type == C.TRACK_TYPE_AUDIO) "audio" else "sub")
    }
    val onTv = LocalPlayerEngineBridge.current != null
    if (type != C.TRACK_TYPE_AUDIO) {
        val subtitles = tracks.map { track ->
            val name = if (onTv && !track.isEmbeddedSubtitle()) track.label.substringAfter('·').trim().ifBlank { "Add-on subtitle" } else track.mpvVariantName()
            track.asPlayerTrack(name, null) {
                view.selectSubtitle(track.id, track.selectionKey, true)
                onSubtitleSelectionChanged(track.selectionKey, track.language, track.label, true)
            }
        }
        val preferredLanguage = devicePreferredLanguageCode(preferredSubtitleLanguage)
        val turnOff = {
            view.selectSubtitle(null, null, false)
            onSubtitleSelectionChanged(null, null, null, false)
        }
        if (onTv) {
            TvSubtitleDrawer(subtitles, preferredLanguage, turnOff) {
                SubtitleStyleControls(
                    subtitleStyle, onSubtitleStyleChanged, Modifier.verticalScroll(rememberScrollState()), contentColor = Color.White,
                    delayMs = subtitleDelayMs, onDelayChange = onSubtitleDelayChanged, onSyncByEar = onSyncByEar, onAutoSync = onAutoSync,
                )
            }
        } else {
            PlayerSubtitlePanel(
                subtitles, preferredLanguage, subtitlesLoading, turnOff, subtitleStyle, onSubtitleStyleChanged,
                subtitleDelayMs, onSubtitleDelayChanged, onSyncByEar, onAutoSync, onDismiss,
            )
        }
        return
    }
    if (onTv) {
        TvAudioDrawer(
            tracks.map { track ->
                track.asPlayerTrack(track.label.ifBlank { "Audio ${track.id}" }, track.audioDetail()) { view.selectAudio(track.id); onAudioSelected(track) }
            },
            nightMode,
            onDismiss,
        )
        return
    }
    PlayerAudioSheet(
        tracks = tracks.map { track ->
            AudioSheetTrack(
                display = AudioTrackDisplay(track.label.ifBlank { "Audio ${track.id}" }, track.audioDetail()),
                selected = track.selected,
                enabled = true,
                onSelect = {
                    view.selectAudio(track.id)
                    onAudioSelected(track)
                    onDismiss()
                },
            )
        },
        nightMode = nightMode,
        onDismiss = onDismiss,
    )
}

private fun MpvTrack.audioDetail(): String = listOfNotNull(
    language?.takeIf(String::isNotBlank)?.let { mpvLanguageName(mpvSubtitleLanguageKey(it, it)) },
    if (forced) "Forced" else null,
).joinToString(" · ")

private fun MpvTrack.asPlayerTrack(name: String, detail: String?, onSelect: () -> Unit) = PlayerTrack(
    // An add-on subtitle gets another id once it is loaded.
    selectionKey ?: id.toString(), mpvSubtitleLanguageKey(language, label), mpvLanguageName(), name, detail, selected,
    external = type == "sub" && !isEmbeddedSubtitle(), image = image, onSelect = onSelect,
)

private fun MpvTrack.isEmbeddedSubtitle(): Boolean = selectionKey?.startsWith("embedded:") == true

private fun MpvTrack.mpvLanguageName(): String = mpvLanguageName(mpvSubtitleLanguageKey(language, label))

private fun MpvTrack.mpvVariantName(): String {
    val title = label.ifBlank { "Subtitle $id" }
    return if (isEmbeddedSubtitle()) {
        val normalized = mpvSubtitleLanguageKey(null, title)
        if (normalized == mpvSubtitleLanguageKey(language, title)) "Embedded" else "$title · Embedded"
    } else {
        "$title · External"
    }
}

private fun mpvSubtitleLanguageKey(language: String?, label: String): String =
    trackLanguageCode(language, label) ?: "und"

private fun mpvLanguageName(key: String): String =
    languageName(key) ?: key.takeUnless { it == "und" }?.uppercase() ?: "Unknown language"
