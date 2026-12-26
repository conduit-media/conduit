@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package media.conduit.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.outputVolume
import platform.CoreGraphics.CGRectMake
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIScreen
import platform.UIKit.UISlider
import platform.UIKit.UIWindowScene

@Composable
internal actual fun rememberDeviceLevels(): DeviceLevels? = remember { IosDeviceLevels() }

private class IosDeviceLevels : DeviceLevels {
    /** Outlives the player, so closing it right after a swipe still removes [volumeView]. */
    private val scope = MainScope()

    /** What the screen had before the player changed it. iOS keeps an app's brightness after the app is left. */
    private var outsideBrightness: Double? = null

    /** The slider in here is the only way for an app to set the volume. */
    private val volumeView = MPVolumeView(CGRectMake(-1000.0, -1000.0, 100.0, 40.0))
    private var removeVolumeView: Job? = null

    override fun brightness(): Float = UIScreen.mainScreen.brightness.toFloat()

    override fun setBrightness(level: Float): Float {
        val screen = UIScreen.mainScreen
        if (outsideBrightness == null) outsideBrightness = screen.brightness
        screen.brightness = level.toDouble()
        return level
    }

    override fun restoreBrightness() {
        outsideBrightness?.let { UIScreen.mainScreen.brightness = it }
        outsideBrightness = null
    }

    override fun volume(): Float = AVAudioSession.sharedInstance().outputVolume

    override fun setVolume(level: Float): Float {
        val slider = volumeView.subviews.firstNotNullOfOrNull { it as? UISlider } ?: return volume()
        // iOS leaves out its own volume indicator while this view is in a window. The volume buttons still need it, so
        // the view goes again after the swipe.
        if (volumeView.superview == null) {
            UIApplication.sharedApplication.connectedScenes
                .firstNotNullOfOrNull { (it as? UIWindowScene)?.keyWindow }
                ?.addSubview(volumeView)
        }
        removeVolumeView?.cancel()
        removeVolumeView = scope.launch {
            delay(1_500)
            volumeView.removeFromSuperview()
        }
        slider.value = level
        slider.sendActionsForControlEvents(UIControlEventValueChanged)
        return level
    }
}
