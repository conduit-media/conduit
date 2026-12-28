package media.conduit.mobile

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal actual fun FullscreenPlayerDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        // The playback panel supplies its own backdrop. Compose also dims iOS dialogs by default.
        properties = DialogProperties(usePlatformDefaultWidth = false, scrimColor = Color.Transparent),
        content = content,
    )
}
