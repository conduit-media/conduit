package media.conduit.mobile

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val CompactTimelineHeight = 44.dp
private val RestingTrackHeight = 4.dp
private val ExpandedTrackHeight = 9.dp

// Captions clear the visible track by 6 dp. The rest of the seek touch area
// remains available for gestures without pushing captions higher.
internal val CompactSubtitleClearanceAdjustment = 6.dp - (CompactTimelineHeight - ExpandedTrackHeight) / 2

@Composable
internal fun PlayerTimeline(
    compact: Boolean,
    bufferedPositionMs: Long,
    value: Float,
    durationMs: Long,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    chapters: List<PlayerChapter> = emptyList(),
    seeking: Boolean = false,
) {
    Box {
        PlayerSlider(compact, bufferedPositionMs, value, durationMs, enabled, chapters, onValueChange, onValueChangeFinished)
        if (seeking) ChapterName(chapters, value.toLong(), durationMs, Modifier.offset(y = if (compact) (-24).dp else (-34).dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoxScope.PlayerSlider(
    compact: Boolean,
    bufferedPositionMs: Long,
    value: Float,
    durationMs: Long,
    enabled: Boolean,
    chapters: List<PlayerChapter>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val end = durationMs.coerceAtLeast(1).toFloat()
    val accent = MaterialTheme.colorScheme.primary
    val inactive = Color.White.copy(alpha = .35f)
    if (!compact) {
        Slider(
            value = value,
            enabled = enabled,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..end,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = inactive),
            modifier = Modifier.height(30.dp),
        )
        ChapterMarks(chapters, durationMs, Modifier.align(Alignment.Center).fillMaxWidth().height(16.dp), handleMs = value)
        return
    }

    val buffered = (bufferedPositionMs / end).coerceIn(0f, 1f)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val thickness by animateDpAsState(if (pressed || dragged) ExpandedTrackHeight else RestingTrackHeight)
    Slider(
        value = value,
        enabled = enabled && durationMs > 0,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 0f..end,
        modifier = Modifier.semantics { contentDescription = "Playback position" },
        interactionSource = interaction,
        thumb = {},
        track = { state ->
            val progress = (state.value / end).coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxWidth().height(CompactTimelineHeight).drawWithContent {
                    drawContent()
                    if (durationMs > 0) {
                        val trackExpansion = thickness - RestingTrackHeight
                        val handleWidth = (20.dp + trackExpansion * .8f).toPx().coerceAtMost(size.width)
                        val handleHeight = (11.dp + trackExpansion * .8f).toPx()
                        val fraction = if (layoutDirection == LayoutDirection.Ltr) progress else 1f - progress
                        val left = size.width * fraction - handleWidth / 2
                        val top = (size.height - handleHeight) / 2
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.White.copy(alpha = .96f), Color.White.copy(alpha = .60f)),
                                startY = top,
                                endY = top + handleHeight,
                            ),
                            topLeft = Offset(left, top),
                            size = Size(handleWidth, handleHeight),
                            cornerRadius = CornerRadius(minOf(handleWidth, handleHeight) / 2),
                        )
                    }
                },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(thickness).background(inactive, CircleShape))
                Box(Modifier.fillMaxWidth(buffered).height(thickness).background(Color.White.copy(alpha = .42f), CircleShape))
                Box(Modifier.fillMaxWidth(progress).height(thickness).background(accent, CircleShape))
                ChapterMarks(chapters, durationMs, Modifier.fillMaxWidth().height(thickness))
            }
        },
    )
}
