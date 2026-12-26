package media.conduit.mobile

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
internal actual fun rememberDeviceLevels(): DeviceLevels? {
    val activity = LocalContext.current as? Activity ?: return null
    return remember(activity) { AndroidDeviceLevels(activity) }
}

private class AndroidDeviceLevels(private val activity: Activity) : DeviceLevels {
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Android takes the brightness as emitted light. The eye, and the system's own slider, notice changes in the dark
    // far more, so a level is the square root of it.
    override fun brightness(): Float {
        val light = activity.window.attributes.screenBrightness.takeIf { it >= 0f }
            ?: (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
        return sqrt(light.coerceIn(0f, 1f))
    }

    override fun setBrightness(level: Float): Float {
        setWindowBrightness(level * level)
        return level
    }

    override fun restoreBrightness() = setWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)

    private fun setWindowBrightness(light: Float) {
        val window = activity.window
        if (window.attributes.screenBrightness == light) return
        window.attributes = window.attributes.apply { screenBrightness = light }
    }

    override fun volume(): Float =
        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    override fun setVolume(level: Float): Float {
        val step = (level * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
        if (step != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
        // The system may refuse part of it, such as a loud volume on headphones.
        return volume()
    }
}
