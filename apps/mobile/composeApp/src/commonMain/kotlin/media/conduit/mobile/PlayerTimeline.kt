package media.conduit.mobile

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerTimeline(
    compact: Boolean,
    value: Float,
    durationMs: Long,
    enabled: Boolean,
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
        return
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val thickness by animateDpAsState(if (pressed || dragged) 9.dp else 4.dp)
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
                Modifier.fillMaxWidth().height(44.dp).drawWithContent {
                    drawContent()
                    if (durationMs > 0) {
                        val tickWidth = 3.dp.toPx().coerceAtMost(size.width)
                        val tickHeight = (thickness + 8.dp).toPx()
                        val fraction = if (layoutDirection == LayoutDirection.Ltr) progress else 1f - progress
                        val left = (size.width * fraction - tickWidth / 2).coerceIn(0f, size.width - tickWidth)
                        drawRoundRect(
                            color = Color.White,
                            topLeft = Offset(left, (size.height - tickHeight) / 2),
                            size = Size(tickWidth, tickHeight),
                            cornerRadius = CornerRadius(tickWidth / 2),
                        )
                    }
                },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(thickness).background(inactive, CircleShape))
                Box(Modifier.fillMaxWidth(progress).height(thickness).background(accent, CircleShape))
            }
        },
    )
}
