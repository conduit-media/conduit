package media.conduit.mobile

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import media.conduit.mobile.account.PlaybackSource
import media.conduit.mobile.account.StreamSource
import media.conduit.mobile.account.playbackSourceForStream
import media.conduit.mobile.account.rankAutomaticStreams

/** How many other sources may be tried after one fails. 0 turns it off. */
val SourceFallbackChoices = listOf(0, 1, 2, 3, 5, 10)
const val DefaultSourceFallbackTries = 3

fun sourceFallbackLabel(tries: Int): String = when (tries) {
    0 -> "Off"
    1 -> "1 source"
    else -> "$tries sources"
}

/** How long a video that was playing may wait with nothing arriving before its source counts as failed. */
internal fun sourceStallTimeoutMs(torrent: Boolean): Long = if (torrent) 60_000L else 20_000L

/** Another source that is being tried: the [number]th of at most [total]. */
data class SourceTry(val number: Int, val total: Int, val name: String)

/** Which sources failed for the current video, and how many others were tried in their place. */
@Stable
class SourceFallback internal constructor(
    private val sourceOf: (StreamSource) -> PlaybackSource = { playbackSourceForStream(it.addonId, it.stream) },
    private val rank: (List<StreamSource>, PlaybackSource?) -> List<StreamSource> = { streams, failed ->
        rankAutomaticStreams(streams, previousSource = failed)
    },
) {
    /** The viewer's setting. */
    var limit by mutableIntStateOf(DefaultSourceFallbackTries)
    private var identity: PlaybackIdentity? = null
    private val failed = mutableSetOf<String>()
    private var tries = 0
    private var noneLeft by mutableStateOf(false)
    private var latest by mutableStateOf<SourceTry?>(null)

    val canTry: Boolean get() = tries < limit

    /** Whether the error panel offers the next source. */
    val offered: Boolean get() = limit > 0 && !noneLeft

    /** The latest try for [identity], for the loading cover. */
    fun tryFor(identity: PlaybackIdentity?): SourceTry? = latest.takeIf { identity != null && identity == this.identity }

    /** Sources that failed for one video say nothing about another one. */
    fun follow(identity: PlaybackIdentity) {
        if (this.identity != identity) clear()
        this.identity = identity
    }

    fun clear() {
        identity = null
        failed.clear()
        restart()
    }

    /** The viewer chose what happens next, so the count starts over. Failed sources stay excluded. */
    fun restart() {
        tries = 0
        noneLeft = false
        latest = null
    }

    fun markFailed(identity: PlaybackIdentity, source: PlaybackSource?) {
        follow(identity)
        source?.let { failed += it.sourceKey }
    }

    fun hasFailed(source: StreamSource): Boolean = sourceOf(source).sourceKey in failed

    /**
     * The source most like [like] that has not failed yet, counted as one try. A media server that
     * failed is probably down, so its other qualities come last.
     */
    fun next(streams: List<StreamSource>, like: PlaybackSource?): StreamSource? {
        val servers = streams.filter { it.mediaServer && hasFailed(it) }.map { it.addonId }.toSet()
        val left = rank(streams, like).filterNot(::hasFailed)
        val next = left.firstOrNull { it.addonId !in servers } ?: left.firstOrNull()
        if (next == null) noneLeft = true else {
            val sources = left.map { sourceOf(it).sourceKey }.distinct().size
            latest = SourceTry(tries + 1, minOf(limit, tries + sources), sourceLabel(next))
            tries += 1
        }
        return next
    }

    /** Why there is no automatic source anymore. [error] is what the last one said. */
    fun exhaustedMessage(error: String): String = when {
        limit == 0 -> error
        tries == 0 -> "There are no other sources to try."
        else -> {
            val sources = if (tries == 1) "1 other source" else "$tries other sources"
            if (noneLeft) "Tried $sources. There are no more to try." else "Stopped after trying $sources."
        }
    }
}

/** What a source is called in a sentence. Add-ons spread the name over several lines. */
internal fun sourceLabel(source: StreamSource): String =
    (source.stream.name ?: source.stream.title).orEmpty().split(Regex("\\s+")).joinToString(" ").trim()
        .ifEmpty { source.addonName }
