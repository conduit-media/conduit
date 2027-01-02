package media.conduit.mobile

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Night mode for Media3, which has no compressor. It follows the same curve as [mpvAudioFilter]. It stays in the
 * audio chain while off, so that switching it neither restarts nor interrupts playback, and it adds no delay.
 */
@UnstableApi
internal class NightModeAudioProcessor(private val enabled: AtomicBoolean) : BaseAudioProcessor() {
    private var attack = 0f
    private var release = 0f
    private var fade = 0f
    private var limiterRelease = 0f
    /** Mean square level of the loudest channel. */
    private var level = 0f
    /** 0 is off and 1 is on. Moves gradually, so switching does not click. */
    private var mix = 0f
    private var limiterGain = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val sampleRate = inputAudioFormat.sampleRate.takeIf { it > 0 } ?: return
        fun smoothing(milliseconds: Float) = 1f - exp(-1_000f / (milliseconds * sampleRate))
        attack = smoothing(AttackMs)
        release = smoothing(ReleaseMs)
        fade = smoothing(FadeMs)
        limiterRelease = smoothing(LimiterReleaseMs)
        level = 0f
        mix = if (enabled.get()) 1f else 0f
        limiterGain = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val target = if (enabled.get()) 1f else 0f
        if (target == 0f && mix < .001f) {
            mix = 0f
            level = 0f
            limiterGain = 1f
            output.put(inputBuffer)
        } else {
            while (inputBuffer.hasRemaining()) processFrame(inputBuffer, output, target)
        }
        output.flip()
    }

    private fun processFrame(input: ByteBuffer, output: ByteBuffer, target: Float) {
        val start = input.position()
        val channels = inputAudioFormat.channelCount
        var peak = 0f
        for (channel in 0 until channels) peak = maxOf(peak, abs(input.getShort(start + channel * 2) / FullScale))
        val power = peak * peak
        level += (if (power > level) attack else release) * (power - level)
        mix += fade * (target - mix)
        val gain = exp(mix * nightModeGainDb(10f * ln(level + 1e-10f) / Ln10) * Ln10 / 20f)
        // Sounds that start suddenly pass the slow attack, so a limiter catches them at once.
        limiterGain += limiterRelease * (1f - limiterGain)
        val ceiling = 1f + mix * (Ceiling - 1f)
        if (peak * gain * limiterGain > ceiling) limiterGain = ceiling / (peak * gain)
        for (channel in 0 until channels) {
            val sample = input.getShort(start + channel * 2) * gain * limiterGain
            output.putShort(sample.roundToInt().coerceIn(-32768, 32767).toShort())
        }
        input.position(start + inputAudioFormat.frameSize())
    }

    private fun AudioProcessor.AudioFormat.frameSize() = channelCount * 2
}

/** The gain at a level, both in dB: [MakeupDb], less above a soft knee around [ThresholdDb]. */
internal fun nightModeGainDb(levelDb: Float): Float {
    val over = levelDb - ThresholdDb
    val reduction = when {
        over <= -KneeDb / 2 -> 0f
        over >= KneeDb / 2 -> over
        else -> (over + KneeDb / 2).let { it * it / (2 * KneeDb) }
    } * (1f - 1f / Ratio)
    return MakeupDb - reduction
}

private const val ThresholdDb = -30f
private const val Ratio = 4f
private const val KneeDb = 6f
private const val MakeupDb = 9f
private const val AttackMs = 20f
private const val ReleaseMs = 250f
private const val FadeMs = 30f
private const val LimiterReleaseMs = 50f
private const val Ceiling = .89f
private const val FullScale = 32768f
private const val Ln10 = 2.3025851f
