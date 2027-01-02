@file:OptIn(ExperimentalForeignApi::class)

package media.conduit.mobile.cast

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionModeMoviePlayback
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.currentRoute
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.allowsExternalPlayback
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.externalPlaybackActive
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.presentationSize
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.usesExternalPlaybackWhileExternalScreenIsActive
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSURL

/** How long the system may take to show the video on the TV after it was picked. */
private const val ConnectTimeoutMs = 10_000L
private const val LoadTimeoutMs = 25_000L

/** The AirPlay device that plays this app's sound, if any. */
internal fun airPlayDevice(): CastDevice? = AVAudioSession.sharedInstance().currentRoute.outputs
    .filterIsInstance<AVAudioSessionPortDescription>()
    .firstOrNull { it.portType == AVAudioSessionPortAirPlay }
    ?.let { CastDevice(it.UID, it.portName, CastKind.AirPlay) }

/**
 * Plays a source on the picked AirPlay device. Only Apple's own player can send video there, so this takes over
 * from the usual one, and needs a source in a format that it reads.
 */
internal class AirPlayPlayer(private val name: String) : RemotePlayer {
    private val player = AVPlayer().apply {
        allowsExternalPlayback = true
        usesExternalPlaybackWhileExternalScreenIsActive = true
    }
    private var live = false
    private var wantsToPlay = false
    private var rate = 1f
    private var startPositionMs = 0L
    private var opened = false
    private var gone = false

    override val status: RemoteStatus
        get() {
            val item = player.currentItem
            val seconds = CMTimeGetSeconds(player.currentTime())
            val length = item?.let { CMTimeGetSeconds(it.duration) } ?: 0.0
            val durationMs = if (length.isFinite() && length > 0) (length * 1000).toLong() else 0L
            val positionMs = if (opened && seconds.isFinite()) (seconds * 1000).toLong().coerceAtLeast(0) else startPositionMs
            val size = item?.presentationSize?.useContents { width.toInt() to height.toInt() } ?: (0 to 0)
            // Choosing this device in the AirPlay list ends it, which the system tells no other way.
            if (opened && airPlayDevice() == null) gone = true
            return RemoteStatus(
                phase = when {
                    item?.status == AVPlayerItemStatusFailed -> RemotePhase.Failed
                    gone -> RemotePhase.Gone
                    !opened -> RemotePhase.Loading
                    durationMs > 0 && positionMs >= durationMs - 500 && player.timeControlStatus == AVPlayerTimeControlStatusPaused -> RemotePhase.Ended
                    player.timeControlStatus == AVPlayerTimeControlStatusPlaying -> RemotePhase.Playing
                    wantsToPlay && player.timeControlStatus != AVPlayerTimeControlStatusPaused -> RemotePhase.Buffering
                    else -> RemotePhase.Paused
                },
                positionMs = positionMs,
                durationMs = durationMs,
                rate = rate.toDouble(),
                width = size.first,
                height = size.second,
            )
        }

    override suspend fun connect() {
        withTimeoutOrNull(ConnectTimeoutMs) {
            while (airPlayDevice() == null) delay(200)
        } ?: throw CastException("Couldn't connect to $name.")
    }

    override suspend fun load(media: CastMedia) {
        opened = false
        live = media.live
        wantsToPlay = media.playing
        startPositionMs = media.positionMs
        claimAudio()
        val url = NSURL.URLWithString(media.url) ?: throw CastException("AirPlay can't play this source. Choose another source.")
        val item = AVPlayerItem(uRL = url)
        player.replaceCurrentItemWithPlayerItem(item)
        val ready = withTimeoutOrNull(LoadTimeoutMs) {
            while (item.status != AVPlayerItemStatusReadyToPlay && item.status != AVPlayerItemStatusFailed) delay(100)
            item.status == AVPlayerItemStatusReadyToPlay
        }
        if (ready != true) throw CastException("AirPlay can't play this source. Choose an MP4 or HLS source.")
        if (!live && media.positionMs > 0) player.seekToTime(CMTimeMakeWithSeconds(media.positionMs / 1000.0, 1000))
        // A receiver is only asked to show the video once it plays.
        player.play()
        withTimeoutOrNull(ConnectTimeoutMs) {
            while (!player.externalPlaybackActive) delay(100)
        } ?: throw CastException("$name only plays sound. Choose a device with a screen.")
        opened = true
        if (!media.playing) player.pause()
    }

    override fun play() {
        wantsToPlay = true
        claimAudio()
        player.play()
        if (rate != 1f) player.rate = rate
    }

    override fun pause() {
        wantsToPlay = false
        player.pause()
    }

    override fun seekTo(positionMs: Long) = player.seekToTime(CMTimeMakeWithSeconds(positionMs / 1000.0, 1000))

    override fun setRate(rate: Float) {
        this.rate = rate
        if (wantsToPlay) player.rate = rate
    }

    override suspend fun close() {
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
    }

    /** The usual player gives the sound up when it closes, which is after this one has started. */
    private fun claimAudio() {
        val session = AVAudioSession.sharedInstance()
        session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeMoviePlayback, 0u, null)
        session.setActive(true, null)
    }
}
