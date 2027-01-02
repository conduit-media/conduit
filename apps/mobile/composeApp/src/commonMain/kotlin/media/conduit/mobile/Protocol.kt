package media.conduit.mobile

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val ProtocolVersion = 2
const val TestStreamUrl =
    "https://archive.org/download/BigBuckBunny_124/Content/big_buck_bunny_720p_surround.mp4"

const val FixtureManifest = """
{"id":"media.conduit.fixture","version":"1.0.0","name":"Conduit Fixture",
"resources":[{"name":"stream","types":["movie"],"idPrefixes":["conduit:"]}],
"types":["movie"]}
"""
const val FixtureStreams = """
{"streams":[{"url":"$TestStreamUrl","title":"Big Buck Bunny"}]}
"""

@Serializable
sealed interface EngineAction {
    val protocolVersion: Int

    @Serializable
    @SerialName("p2pCapabilities")
    data class P2pCapabilities(override val protocolVersion: Int = ProtocolVersion) : EngineAction

    @Serializable
    @SerialName("startP2p")
    data class StartP2p(
        override val protocolVersion: Int = ProtocolVersion,
        val requestId: String,
        val source: P2pSource,
        val cacheDirectory: String,
        val metered: Boolean = false,
        val cacheBytes: Long? = null,
        val connections: String? = null,
        /** Save the whole video here, instead of streaming it. */
        val saveTo: String? = null,
    ) : EngineAction

    @Serializable
    @SerialName("p2pCache")
    data class P2pCache(override val protocolVersion: Int = ProtocolVersion, val cacheDirectory: String, val clear: Boolean) : EngineAction

    @Serializable
    @SerialName("p2pStatus")
    data class P2pStatus(override val protocolVersion: Int = ProtocolVersion, val requestId: String) : EngineAction

    @Serializable
    @SerialName("pauseP2p")
    data class PauseP2p(override val protocolVersion: Int = ProtocolVersion, val requestId: String, val paused: Boolean) : EngineAction

    @Serializable
    @SerialName("stopP2p")
    data class StopP2p(override val protocolVersion: Int = ProtocolVersion, val requestId: String) : EngineAction

    @Serializable
    @SerialName("resolveStreams")
    data class ResolveStreams(
        override val protocolVersion: Int = ProtocolVersion,
        val requestId: String,
        val manifestUrl: String = "https://fixture.conduit.invalid/manifest.json",
        val manifestJson: String = FixtureManifest,
        val streamsJson: String = FixtureStreams,
        val mediaType: String = "movie",
        val id: String = "conduit:for-bigger-blazes",
    ) : EngineAction

    @Serializable
    @SerialName("cancel")
    data class Cancel(
        override val protocolVersion: Int = ProtocolVersion,
        val requestId: String,
    ) : EngineAction

    @Serializable
    @SerialName("close")
    data class Close(override val protocolVersion: Int = ProtocolVersion) : EngineAction
}

@Serializable
sealed interface EngineState {
    val protocolVersion: Int

    @Serializable
    @SerialName("p2pCapabilities")
    data class P2pCapabilities(override val protocolVersion: Int, val available: Boolean) : EngineState

    @Serializable
    @SerialName("p2pSession")
    data class P2pSession(
        override val protocolVersion: Int,
        val requestId: String,
        val generation: Long,
        val status: P2pStatus,
    ) : EngineState

    @Serializable
    @SerialName("p2pCache")
    data class P2pCache(override val protocolVersion: Int, val usedBytes: Long) : EngineState

    @Serializable
    @SerialName("resolved")
    data class Resolved(
        override val protocolVersion: Int,
        val requestId: String,
        val generation: Long,
        val addonName: String,
        val requestUrl: String,
        val streamUrl: String,
        val streamTitle: String,
    ) : EngineState

    @Serializable
    @SerialName("cancelled")
    data class Cancelled(
        override val protocolVersion: Int,
        val requestId: String,
        val generation: Long,
    ) : EngineState

    @Serializable
    @SerialName("closed")
    data class Closed(override val protocolVersion: Int) : EngineState

    @Serializable
    @SerialName("error")
    data class Error(
        override val protocolVersion: Int,
        val requestId: String? = null,
        val code: String,
        val message: String,
        val recoverable: Boolean,
    ) : EngineState
}

@Serializable
data class PlaybackState(
    val loading: Boolean = true,
    val buffering: Boolean = false,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val rate: Double = 1.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val ended: Boolean = false,
    val error: String? = null,
    val pipReady: Boolean = false,
    val engine: NativePlaybackEngine = NativePlaybackEngine.Media3,
    val fallbackReason: String? = null,
    val bufferedPositionMs: Long = 0,
    /** Playback should be moving, but the source has not sent enough. Never true while paused. */
    val waitingForData: Boolean = false,
    @kotlinx.serialization.Transient val streamDetails: PlaybackStreamDetails? = null,
    /** In the order they play. Empty for most files, and always with Media3. */
    @kotlinx.serialization.Transient val chapters: List<PlayerChapter> = emptyList(),
    /** Which of several audio tracks plays, counted from 0. */
    @kotlinx.serialization.Transient val audioTrack: Int? = null,
)

data class PlaybackStreamDetails(
    val videoCodec: String? = null,
    val frameRate: Double? = null,
    val videoBitrate: Long? = null,
    val audio: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val subtitle: String? = null,
)
