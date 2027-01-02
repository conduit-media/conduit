package media.conduit.mobile.cast

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import media.conduit.mobile.PlaybackCommand
import media.conduit.mobile.PlaybackRequest
import media.conduit.mobile.PlaybackSessionController
import media.conduit.mobile.PlaybackState
import media.conduit.mobile.SequencedPlaybackCommand
import media.conduit.mobile.account.DiagnosticLogStore
import media.conduit.mobile.playerEpisodeLabel
import media.conduit.mobile.streamKeyForPlayback

private const val StatusIntervalMs = 500L

/**
 * Moves the video between this device and a receiver. While [casting], the receiver's status takes the place of the
 * local player's in [session], so progress, the queue and the next episode work as they always do.
 */
@Stable
internal class CastController(
    private val session: PlaybackSessionController,
    private val scope: CoroutineScope,
    /** Asks the server of a link for its type. */
    private val contentType: suspend (String) -> String?,
) {
    /** The receiver in use, also while still [connecting] to it. */
    var device by mutableStateOf<CastDevice?>(null)
        private set

    /** Whether the receiver plays the video instead of this device. */
    var casting by mutableStateOf(false)
        private set
    val connecting: Boolean get() = device != null && !casting

    /** Why the last attempt to cast didn't work. */
    var problem by mutableStateOf<String?>(null)
        private set

    private var player: RemotePlayer? = null
    private var connectJob: Job? = null
    private var loadJob: Job? = null
    private var statusJob: Job? = null

    /** The load of [session] that the receiver has. */
    private var loaded: String? = null
    private var media: CastMedia? = null
    private var handledCommand = 0L

    /** The video waits here while the receiver opens it. */
    private var pausedForReceiver = false

    /** Whether the receiver plays a stream without an end, where there is nothing to seek in. */
    val live: Boolean get() = media?.live == true

    fun clearProblem() {
        problem = null
    }

    /** Hands the current video to [target]. It keeps playing here until the receiver is ready. */
    fun connect(target: CastDevice, open: (CoroutineScope) -> RemotePlayer) {
        val request = session.state.request ?: return
        if (device != null) return
        problem = castProblem(request, target.kind)
        if (problem != null) return
        val remote = open(scope)
        device = target
        player = remote
        connectJob = scope.launch {
            try {
                remote.connect()
                val current = session.state.request ?: return@launch
                castProblem(current, target.kind)?.let { throw CastException(it) }
                val type = castContentType(current, contentType)
                val playing = session.state.playback.run { playing || buffering }
                pausedForReceiver = playing
                session.send(PlaybackCommand.Pause)
                val key = currentLoad()
                val next = mediaFor(current, type, isLiveStream(session.state), session.state.playback.positionMs, playing)
                media = next
                remote.load(next)
                loaded = key
                pausedForReceiver = false
                handledCommand = session.state.command?.sequence ?: 0
                casting = true
                session.systemPipAvailabilityChanged(false)
                DiagnosticLogStore.info("cast", "handed over kind=${target.kind} live=${next.live} positionMs=${next.positionMs}")
                publishStatus()
                sessionChanged()
            } catch (failure: CastException) {
                DiagnosticLogStore.warn("cast", "could not hand over kind=${target.kind}")
                problem = failure.message
                release()
            }
        }
    }

    /** Takes the video back to this device. */
    fun disconnect() {
        if (casting) handBack(playing = wantsToPlay()) else release()
    }

    /** Loads another video or source on the receiver once the session has moved on to it. */
    fun sessionChanged() {
        val target = device ?: return
        val remote = player ?: return
        val request = session.state.request ?: return
        val key = currentLoad()
        if (!casting || key == loaded) return
        loadJob?.cancel()
        castProblem(request, target.kind)?.let {
            handBack(playing = true, message = it)
            return
        }
        loaded = key
        // Playback has not started, so only its type can tell that a stream is live.
        val live = isLiveStream(session.state.copy(started = false))
        val next = mediaFor(request, "", live, request.startPositionMs, playing = true)
        media = next
        session.updatePlayback(PlaybackState())
        loadJob = scope.launch {
            try {
                remote.load(next.copy(contentType = castContentType(request, contentType)))
            } catch (failure: CastException) {
                loadJob = null
                handBack(playing = true, message = failure.message)
            }
        }
    }

    fun command(next: SequencedPlaybackCommand) {
        if (!casting || next.sequence <= handledCommand) return
        handledCommand = next.sequence
        when (val command = next.command) {
            PlaybackCommand.Play -> play()
            PlaybackCommand.Pause -> pause()
            is PlaybackCommand.SeekTo -> seekTo(command.positionMs)
            // Watch parties, Picture in Picture and the local video output have no counterpart on a receiver.
            else -> Unit
        }
    }

    fun play() = control { play() }
    fun pause() = control { pause() }
    fun seekTo(positionMs: Long) = control { if (!live) seekTo(positionMs.coerceAtLeast(0)) }
    fun seekBy(offsetMs: Long) = control { if (!live) seekTo((status.positionMs + offsetMs).coerceAtLeast(0)) }
    fun setRate(rate: Float) = control { setRate(rate) }

    /** Ends casting because the player closed, so nothing continues here. */
    suspend fun close() {
        connectJob?.cancel()
        loadJob?.cancel()
        statusJob?.cancel()
        casting = false
        device = null
        player?.close()
        player = null
    }

    private fun control(block: RemotePlayer.() -> Unit) {
        val remote = player ?: return
        if (!casting || loadJob?.isActive == true) return
        remote.block()
        publish(remote.status)
    }

    private fun publishStatus() {
        statusJob?.cancel()
        statusJob = scope.launch {
            while (casting) {
                player?.let { publish(it.status) }
                delay(StatusIntervalMs)
            }
        }
    }

    private fun publish(status: RemoteStatus) {
        // Between two videos, the receiver still reports the last one.
        if (loaded != currentLoad() || loadJob?.isActive == true) return
        val name = device?.name ?: return
        when (status.phase) {
            RemotePhase.Gone -> handBack(playing = false, message = "$name disconnected")
            RemotePhase.Failed -> handBack(playing = false, message = "$name stopped playing this source")
            else -> session.updatePlayback(status.asPlaybackState(live))
        }
    }

    private fun wantsToPlay(): Boolean =
        loadJob?.isActive == true || player?.status?.phase.let { it == RemotePhase.Playing || it == RemotePhase.Buffering }

    private fun handBack(playing: Boolean, message: String? = null) {
        val last = player?.status
        val sameVideo = loaded == currentLoad()
        val current = media
        val positionMs = when {
            current == null || current.live || last == null -> 0
            // A receiver that never opened the video has not moved on from where it was to start.
            loadJob?.isActive == true || last.phase == RemotePhase.Loading -> current.positionMs
            else -> last.positionMs
        }
        DiagnosticLogStore.info("cast", "handed back positionMs=$positionMs playing=$playing")
        release()
        // A newer load opens here by itself, at its own position.
        if (sameVideo) session.resumeHere(positionMs, playing) else session.send(PlaybackCommand.Play)
        message?.let(session::showNotice)
    }

    private fun release() {
        statusJob?.cancel()
        val jobs = listOfNotNull(connectJob, loadJob)
        connectJob = null
        loadJob = null
        casting = false
        device = null
        loaded = null
        media = null
        player?.let { remote -> scope.launch { remote.close() } }
        player = null
        if (pausedForReceiver) {
            pausedForReceiver = false
            session.send(PlaybackCommand.Play)
        }
        // Last, because one of them may be running this.
        jobs.forEach { it.cancel() }
    }

    private fun currentLoad(): String? = session.state.request?.let { "${session.state.sessionId}|${it.streamKeyForPlayback()}" }

    private fun mediaFor(request: PlaybackRequest, type: String, live: Boolean, positionMs: Long, playing: Boolean) = CastMedia(
        url = request.playbackUrl,
        contentType = type,
        title = castTitle(request),
        subtitle = playerEpisodeLabel(request),
        artwork = (request.poster ?: request.artwork)?.takeIf { it.startsWith("https://") },
        live = live,
        positionMs = positionMs,
        playing = playing,
    )
}

/** The movie or show. An episode has a label of its own. */
internal fun castTitle(request: PlaybackRequest): String = request.mediaItem?.name ?: request.title

/** What the local player would report for the same video. */
internal fun RemoteStatus.asPlaybackState(live: Boolean) = PlaybackState(
    loading = phase == RemotePhase.Loading,
    buffering = phase == RemotePhase.Buffering,
    playing = phase == RemotePhase.Playing,
    positionMs = positionMs,
    durationMs = if (live) 0 else durationMs,
    rate = rate,
    // A session counts as started once it has a picture, and not every receiver says how large it is.
    videoWidth = width.takeIf { it > 0 } ?: 1920,
    videoHeight = height.takeIf { it > 0 } ?: 1080,
    ended = phase == RemotePhase.Ended,
)
