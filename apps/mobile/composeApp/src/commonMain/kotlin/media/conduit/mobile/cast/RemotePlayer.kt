package media.conduit.mobile.cast

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.StateFlow

internal enum class CastKind { GoogleCast, AirPlay }

internal data class CastDevice(val id: String, val name: String, val kind: CastKind)

/** What a receiver needs to play a source by itself. */
internal data class CastMedia(
    val url: String,
    val contentType: String,
    val title: String,
    val subtitle: String?,
    val artwork: String?,
    /** Joins at the live edge, so [positionMs] is not used. */
    val live: Boolean,
    val positionMs: Long,
    val playing: Boolean,
)

internal enum class RemotePhase {
    Loading,
    Buffering,
    Playing,
    Paused,
    Ended,

    /** The receiver can't play the source. */
    Failed,

    /** The receiver was turned off, unreachable, or taken over by another app. */
    Gone,
}

internal data class RemoteStatus(
    val phase: RemotePhase = RemotePhase.Loading,
    val positionMs: Long = 0,
    /** 0 for a live stream. */
    val durationMs: Long = 0,
    val rate: Double = 1.0,
    val width: Int = 0,
    val height: Int = 0,
)

/** The message is shown to the viewer. */
internal class CastException(message: String) : Exception(message)

/** A receiver that plays a source while Conduit only controls it. */
internal interface RemotePlayer {
    /** The status right now, with the position the receiver has reached. */
    val status: RemoteStatus

    suspend fun connect()

    /** Returns once the receiver shows the video, and throws [CastException] when it can't. */
    suspend fun load(media: CastMedia)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setRate(rate: Float)

    /** Stops the video on the receiver and lets it go. */
    suspend fun close()
}

/** A connection to a Cast device. [incoming] closes when the connection does. */
internal interface CastSocket {
    val incoming: ReceiveChannel<ByteArray>
    suspend fun send(bytes: ByteArray)
    fun close()
}

/** Finds Cast devices on the local network, only between [start] and [stop]. */
internal interface CastDiscovery {
    val devices: StateFlow<List<CastDevice>>
    fun start()
    fun stop()
    suspend fun open(device: CastDevice): CastSocket
}

internal interface AirPlayPicker {
    /** The system's own button for its list of AirPlay devices, which apps can't read. */
    @Composable
    fun Button(onPicked: (CastDevice, (CoroutineScope) -> RemotePlayer) -> Unit, modifier: Modifier)
}

internal class CastPlatform(val googleCast: CastDiscovery, val airPlay: AirPlayPicker? = null)

/** Null where casting is not offered, such as on a TV. */
@Composable
internal expect fun rememberCastPlatform(): CastPlatform?

/** Whether a Cast device has a screen, from the capabilities it announces. Unknown ones are kept. */
internal fun castDeviceShowsVideo(capabilities: String?): Boolean =
    (capabilities?.toLongOrNull() ?: return true) and 1L == 1L
