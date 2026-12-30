package media.conduit.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import media.conduit.mobile.foundation.LocalReducedMotion

internal val LocalTranslucentPlayerPanels = staticCompositionLocalOf { true }

/**
 * The Audio, Subtitles, and Playback info panels: content on the dimmed video, or on a solid color, with the player's
 * controls hidden. A tap on an empty part closes it, so groups of controls need [swallowTaps].
 */
@Composable
internal fun PlayerPanel(label: String, onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val reducedMotion = LocalReducedMotion.current
    val translucent = LocalTranslucentPlayerPanels.current
    val shown = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(180)) }
    FullscreenPlayerDialog(onDismiss) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Box(
                Modifier
                    .fillMaxSize()
                    .semantics { paneTitle = label }
                    .graphicsLayer { alpha = shown.value }
                    .drawBehind {
                        if (!translucent) {
                            drawRect(SolidPanelColor)
                            return@drawBehind
                        }
                        // Darkest at the left, where the text starts, so the video stays visible at the right.
                        drawRect(Color.Black.copy(alpha = .4f))
                        drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .85f), Color.Black.copy(alpha = .4f))))
                    }
                    .onTap(onDismiss)
                    .safeDrawingPadding()
                    .padding(horizontal = 30.dp, vertical = 14.dp),
                content = content,
            )
        }
    }
}

@Composable
internal expect fun FullscreenPlayerDialog(onDismiss: () -> Unit, content: @Composable () -> Unit)

/** Keeps a near miss between controls from closing the panel. */
internal fun Modifier.swallowTaps(): Modifier = onTap(NoTap)

private val SolidPanelColor = Color(0xFF0D0C12)

private val NoTap: () -> Unit = {}

@Composable
internal fun PlayerPanelHeader(title: String, onDismiss: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        action()
        IconButton(onClick = onDismiss, modifier = Modifier.focusRing(CircleShape, Color.White)) {
            Icon(Icons.Rounded.Close, "Close ${title.lowercase()}")
        }
    }
}
