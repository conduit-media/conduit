@file:OptIn(ExperimentalForeignApi::class)

package media.conduit.mobile.cast

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import media.conduit.mobile.PlaybackState
import platform.AVKit.AVRoutePickerView
import platform.AVKit.AVRoutePickerViewDelegateProtocol
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIColor
import platform.darwin.NSObject

@Composable
internal actual fun rememberCastPlatform(): CastPlatform? = remember { CastPlatform(IosCastDiscovery(), IosAirPlayPicker) }

private object IosAirPlayPicker : AirPlayPicker {
    @Composable
    override fun Button(onPicked: (CastDevice, (CoroutineScope) -> RemotePlayer) -> Unit, modifier: Modifier) {
        val picked by rememberUpdatedState(onPicked)
        val scope = rememberCoroutineScope()
        // Kept here, because the view does not hold on to its delegate.
        val delegate = remember {
            PickerDelegate {
                scope.launch {
                    // The list closes before the sound has moved to the device.
                    val device = withTimeoutOrNull(5_000) {
                        var found = airPlayDevice()
                        while (found == null) {
                            delay(200)
                            found = airPlayDevice()
                        }
                        found
                    }
                    if (device != null) picked(device) { AirPlayPlayer(device.name) }
                }
            }
        }
        UIKitView(
            factory = {
                AVRoutePickerView(frame = CGRectMake(0.0, 0.0, 48.0, 48.0)).apply {
                    prioritizesVideoDevices = true
                    tintColor = UIColor.whiteColor
                    this.delegate = delegate
                }
            },
            modifier = modifier,
        )
    }
}

private class PickerDelegate(private val onClosed: () -> Unit) : NSObject(), AVRoutePickerViewDelegateProtocol {
    override fun routePickerViewDidEndPresentingRoutes(routePickerView: AVRoutePickerView) = onClosed()
}

/** iOS suspends the app soon after it leaves the screen. The receiver plays on, and is asked again on return. */
@Composable
internal actual fun CastBackgroundControls(title: String, subtitle: String?, artwork: String?, cast: CastController, playback: () -> PlaybackState) = Unit
