package media.conduit.mobile

import androidx.compose.runtime.Composable
import platform.Foundation.NSURL
import platform.Foundation.NSURLComponents
import platform.Foundation.NSURLQueryItem
import platform.UIKit.UIApplication

@Composable
internal actual fun rememberExternalPlayerLauncher(allowVlc: Boolean): ((ExternalPlayerRequest) -> Boolean)? {
    if (!allowVlc) return null
    val app = UIApplication.sharedApplication
    val vlc = NSURL.URLWithString("vlc-x-callback://x-callback-url/stream") ?: return null
    if (!app.canOpenURL(vlc)) return null

    return { request ->
        val url = NSURLComponents().apply {
            scheme = "vlc-x-callback"
            host = "x-callback-url"
            path = "/stream"
            queryItems = listOf(NSURLQueryItem(name = "url", value = request.url))
        }.URL
        if (url != null && request.requestHeaders.isEmpty()) {
            app.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
            true
        } else {
            false
        }
    }
}
