package media.conduit.mobile

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NightModeAudioProcessorTest {
    private val enabled = AtomicBoolean(true)
    private val processor = NightModeAudioProcessor(enabled).apply {
        configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        flush()
    }

    @Test
    fun raisesQuietSoundsAndLowersLoudOnes() {
        val quiet = tone(amplitude = .015)
        assertEquals(9.0, gainDb(quiet, process(quiet)), .5)
        val loud = tone(amplitude = .7)
        assertTrue(gainDb(loud, process(loud)) < -6)
    }

    @Test
    fun keepsPeaksBelowFullScaleWhenLoudSoundsStartSuddenly() {
        process(tone(amplitude = .01))
        assertTrue(process(tone(amplitude = 1.0)).maxOf { abs(it.toInt()) } <= (.9 * 32768).toInt())
    }

    @Test
    fun leavesSoundAloneWhileOffAndSwitchesDuringPlayback() {
        enabled.set(false)
        processor.flush()
        val quiet = tone(amplitude = .015)
        assertContentEquals(quiet, process(quiet))
        enabled.set(true)
        val raised = process(quiet)
        assertEquals(quiet.size, raised.size)
        assertEquals(9.0, gainDb(quiet, raised), .5)
        enabled.set(false)
        process(quiet)
        assertContentEquals(quiet, process(quiet))
    }

    private fun tone(amplitude: Double) = ShortArray(48_000 * 2) { index ->
        (amplitude * 32767 * sin(2 * PI * 440 * (index / 2) / 48_000)).toInt().toShort()
    }

    private fun process(samples: ShortArray): ShortArray {
        val output = ArrayList<Short>(samples.size)
        for (chunk in samples.toList().chunked(2048)) {
            val input = ByteBuffer.allocateDirect(chunk.size * 2).order(ByteOrder.nativeOrder())
            chunk.forEach(input::putShort)
            input.flip()
            processor.queueInput(input)
            val processed = processor.output
            while (processed.hasRemaining()) output += processed.getShort()
        }
        return output.toShortArray()
    }

    /** Of the second half, after the level has settled. */
    private fun gainDb(before: ShortArray, after: ShortArray) = 20 * log10(rms(after) / rms(before))

    private fun rms(samples: ShortArray) =
        sqrt(samples.drop(samples.size / 2).sumOf { it.toDouble() * it } / (samples.size / 2))
}
