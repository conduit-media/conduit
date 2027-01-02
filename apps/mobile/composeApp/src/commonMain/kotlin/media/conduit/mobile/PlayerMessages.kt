package media.conduit.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Keeps clear of a display cutout with the same margin on both sides, so that the content stays in the middle. */
@Composable
private fun Modifier.centeredSafePadding(): Modifier {
    val safe = WindowInsets.safeDrawing
    val side = with(LocalDensity.current) {
        maxOf(safe.getLeft(this, LayoutDirection.Ltr), safe.getRight(this, LayoutDirection.Ltr)).toDp()
    }
    return windowInsetsPadding(safe.only(WindowInsetsSides.Vertical)).padding(horizontal = side)
}

/** The status line of the loading cover while another source is tried, until the video starts. */
@Composable
internal fun SourceTryStatus(sourceTry: SourceTry, status: String?, modifier: Modifier = Modifier) {
    Column(
        modifier
            .centeredSafePadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 30.dp)
            .widthIn(max = 440.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(16.dp).clearAndSetSemantics { }, Color.White, strokeWidth = 2.dp, trackColor = Color.White.copy(.24f))
            Text("Trying another source", color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("${sourceTry.number} of ${sourceTry.total}", color = SoftText, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            sourceTry.name,
            Modifier.padding(top = 4.dp),
            color = SoftText,
            style = CreditTextStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // How a torrent is connecting.
        status?.let { Text(it, color = SoftText, style = CreditTextStyle) }
    }
}

/** Why the video stopped or did not start, and what the viewer can do about it. Actions that are null are left out. */
@Composable
internal fun PlayerErrorCard(
    title: String,
    message: String,
    onRetry: () -> Unit,
    onNextSource: (() -> Unit)?,
    onChooseSource: (() -> Unit)?,
    onSkip: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
    Box(
        // The top stays free for the Back button.
        modifier.centeredSafePadding().padding(start = 12.dp, end = 12.dp, top = 72.dp, bottom = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(shown, enter = fadeIn(fadeSpec())) {
            Surface(
                Modifier.widthIn(max = if (onSkip == null) 440.dp else 520.dp).swallowTaps(),
                color = Color(0xE619191B),
                contentColor = Color.White,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, Color.White.copy(.16f)),
            ) {
                Box {
                    Column(Modifier.padding(16.dp)) {
                        Column(
                            Modifier.weight(1f, fill = false).padding(end = 36.dp)
                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            // Long errors from the players scroll, so that the buttons always fit.
                            Text(message, Modifier.padding(top = 2.dp).verticalScroll(rememberScrollState()), color = SoftText, style = MaterialTheme.typography.bodyMedium)
                        }
                        FlowRow(
                            Modifier.padding(top = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // The main action takes the room that the others leave.
                            if (onNextSource != null) ConduitButton(DialogAction("Try next source", onClick = onNextSource), Modifier.weight(1f), main = true)
                            ConduitButton(
                                DialogAction("Retry", onClick = onRetry),
                                if (onNextSource == null) Modifier.weight(1f) else Modifier,
                                main = onNextSource == null,
                            )
                            if (onChooseSource != null) ConduitButton(DialogAction("Choose source", onClick = onChooseSource))
                            if (onSkip != null) ConduitButton(DialogAction("Skip item", onClick = onSkip))
                        }
                    }
                    IconButton(onClose, Modifier.align(Alignment.TopEnd).padding(4.dp).size(48.dp)) {
                        Icon(Icons.Rounded.Close, "Close player", tint = SoftText)
                    }
                }
            }
        }
    }
}
