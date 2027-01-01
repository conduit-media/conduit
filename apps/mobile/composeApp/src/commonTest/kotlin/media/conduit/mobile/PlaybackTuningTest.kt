package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackTuningTest {
    @Test
    fun automaticPreservesEngineDefaultsAndCustomReadAheadKeepsMemoryLimits() {
        assertEquals(emptyMap(), PlaybackTuning().mpvBufferOptions(256 * MiB))
        assertEquals("10", PlaybackTuning(readAheadSeconds = -5).mpvBufferOptions(256 * MiB)["cache-secs"])
        val options = PlaybackTuning(readAheadSeconds = 900).mpvBufferOptions(256 * MiB)
        assertEquals("120", options["cache-secs"])
        assertEquals("120", options["demuxer-readahead-secs"])
        assertEquals((256 * MiB).toString(), options["demuxer-max-bytes"])
    }

    @Test
    fun libmpvLimitFollowsDeviceMemory() {
        fun limit(deviceMiB: Long) = mpvReadAheadBytes(deviceMiB * MiB, backBytes = 64 * MiB, minBytes = 64 * MiB) / MiB
        assertEquals(64, limit(1024))
        assertEquals(192, limit(2048))
        assertEquals(448, limit(4096))
        assertEquals(512, limit(16384))
    }

    @Test
    fun media3LimitFollowsTheJavaHeapAndDeviceMemory() {
        fun limit(heapMiB: Long, deviceMiB: Long) = media3ReadAheadBytes(heapMiB * MiB, deviceMiB * MiB) / MiB
        assertEquals(48, limit(heapMiB = 96, deviceMiB = 1024))
        assertEquals(128, limit(heapMiB = 512, deviceMiB = 1024))
        assertEquals(64, limit(heapMiB = 512, deviceMiB = 256))
        assertEquals(256, limit(heapMiB = 512, deviceMiB = 8192))
        assertEquals(512, limit(heapMiB = 4096, deviceMiB = 16384))
    }

    private companion object {
        const val MiB = 1024L * 1024
    }
}
