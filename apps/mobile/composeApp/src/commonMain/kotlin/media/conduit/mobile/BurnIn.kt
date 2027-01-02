package media.conduit.mobile

import androidx.compose.runtime.staticCompositionLocalOf
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import media.conduit.mobile.account.createPlatformHttpClient
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Subtitles made of images. A media server can draw them into a converted version of the video. */
@Serializable
data class BurnInSubtitle(
    val id: String,
    /** The playlist of that version. */
    val burnIn: String,
    val lang: String? = null,
    val label: String? = null,
    val addonName: String? = null,
)

/** What a request plays instead of its own stream, or goes back from. */
data class BurnIn(
    /** Null on the way back. */
    val subtitle: BurnInSubtitle?,
    /** The menu of the version without them, which lists more than the converted one. */
    val tracks: List<PlayerTrack>,
    /** What to show after going back, or null for none. */
    val picked: PlayerTrack? = null,
    /** Which audio track of the version without them was playing. The converted one has only this one. */
    val audio: Int? = null,
) {
    val backToNone: Boolean get() = subtitle == null && picked == null
    val playlist: String? get() = subtitle?.burnIn?.let { if (audio == null) it else "$it&audio=$audio" }
}

/** Which of several tracks plays, from whether each one does. */
internal fun List<Boolean>.playingTrack(): Int? = takeIf { it.size > 1 }?.indexOf(true)?.takeIf { it >= 0 }

/**
 * The key of the audio track to play, out of those the device can play, with their scores. [wanted] is the one
 * from before, which stays while the tracks load again, and [kept] the one to start with.
 */
internal fun audioToPlay(scores: Map<String, Int>, selected: String?, wanted: String?, kept: String?): String? {
    if (scores.isEmpty()) return wanted
    val best = scores.maxBy { it.value }.key
    return wanted?.takeIf(scores::containsKey)
        ?: kept?.takeIf(scores::containsKey)
        ?: selected?.takeIf { scores[it] == scores[best] }
        ?: best
}

/** Adds the image subtitles to what a player lists. */
internal class BurnInMenu(
    private val request: PlaybackRequest,
    /** Starts one, with what the player lists now. */
    private val start: (BurnInSubtitle, List<PlayerTrack>) -> Unit,
    /** Goes back to the version without them, and to one of its tracks. */
    private val stop: (PlayerTrack?) -> Unit,
    /** One of the player's own tracks was picked, or none. */
    val onOtherPicked: () -> Unit = {},
) {
    private val playing get() = request.burnIn?.subtitle

    /** What the player selects when it is back in the version without them. */
    val picked: PlayerTrack? get() = request.burnIn?.picked
    val audio: Int? get() = request.burnIn?.takeIf { it.subtitle == null }?.audio

    fun tracks(own: List<PlayerTrack>): List<PlayerTrack> {
        val before = request.burnIn?.takeIf { playing != null }?.tracks
        val text = if (before == null) own else {
            // Add-ons may have answered since.
            val later = request.subtitles.filter { subtitle -> before.none { it.key == subtitle.url } }
                .map { row(it.url, it.lang, null, it.addonName ?: "Add-on subtitle") }
            (before + later).map { track -> track.copy(selected = false, onSelect = { stop(track) }) }
        }
        return text + request.burnInSubtitles.map { subtitle ->
            val name = listOfNotNull(subtitle.label?.takeIf(String::isNotBlank), "Image", subtitle.addonName).joinToString(" · ")
            row("burn-in:${subtitle.id}", subtitle.lang, subtitle.label, name).copy(selected = subtitle == playing, image = true) {
                if (subtitle != playing) start(subtitle, before ?: own)
            }
        }
    }

    private fun row(key: String, language: String?, label: String?, name: String): PlayerTrack {
        val code = trackLanguageCode(language, label)
        return PlayerTrack(key, code ?: "und", code?.let(::languageName) ?: language ?: "Unknown language", name, selected = false, external = true) {}
    }

    fun turnOff(own: () -> Unit): () -> Unit = if (playing == null) own else ({ stop(null) })
}

internal val LocalBurnInMenu = staticCompositionLocalOf<BurnInMenu?> { null }

/** Asks for the converted version, which fails with a message when the server does not allow it. */
internal suspend fun checkBurnIn(playlist: String) = createPlatformHttpClient().use { client ->
    val response = client.get(playlist)
    if (response.status.isSuccess()) return@use
    val message = runCatching {
        Json.parseToJsonElement(response.bodyAsText()).jsonObject["message"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()
    error(message ?: BurnInFailed)
}

internal const val BurnInFailed = "The media server could not show these subtitles."
