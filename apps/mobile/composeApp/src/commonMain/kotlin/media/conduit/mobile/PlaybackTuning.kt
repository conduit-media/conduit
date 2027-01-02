package media.conduit.mobile

/** Buffer and decoder settings are captured per session; audio mixing and night mode can update during playback. */
data class PlaybackTuning(
    val readAheadSeconds: Int? = null,
    val hardwareDecoding: Boolean = true,
    val mixAudioWithOtherApps: Boolean = false,
    val nightMode: Boolean = false,
) {
    val boundedReadAheadSeconds: Int? get() = readAheadSeconds?.coerceIn(10, 120)
}

private const val MaxReadAheadBytes = 512L * 1024 * 1024

/**
 * Most a custom read-ahead may hold in libmpv, which buffers in native memory. Read-ahead and
 * [backBytes] together stay within an eighth of the device's memory, but never below [minBytes].
 * iOS applies the same rule in MPVPlayerBridge.swift.
 */
internal fun mpvReadAheadBytes(deviceMemoryBytes: Long, backBytes: Long, minBytes: Long): Long =
    (deviceMemoryBytes / 8 - backBytes).coerceIn(minBytes, MaxReadAheadBytes)

/**
 * Most a custom read-ahead may hold in Media3, which buffers on the Java heap: an eighth of the
 * device's memory, or half of [maxHeapBytes] if that is less.
 */
internal fun media3ReadAheadBytes(maxHeapBytes: Long, deviceMemoryBytes: Long): Int =
    minOf(maxHeapBytes / 2, (deviceMemoryBytes / 8).coerceIn(64L * 1024 * 1024, MaxReadAheadBytes)).toInt()

/** Duration is a target; [maxBytes] still bounds memory for high-bitrate streams. */
internal fun PlaybackTuning.mpvBufferOptions(maxBytes: Long): Map<String, String> =
    boundedReadAheadSeconds?.let { seconds ->
        mapOf(
            "cache-secs" to seconds.toString(),
            "demuxer-readahead-secs" to seconds.toString(),
            "demuxer-max-bytes" to maxBytes.toString(),
        )
    }.orEmpty()
