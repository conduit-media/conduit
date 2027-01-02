package media.conduit.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal typealias PlayerOption = @Composable () -> Unit

/** The [hidden] actions only show behind the arrow at the end. */
@Composable
internal fun PlayerOptionsRow(
    compact: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    time: @Composable () -> Unit,
    actions: List<PlayerOption>,
    hidden: List<PlayerOption> = emptyList(),
) {
    val all = actions + hidden
    if (!compact) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            (if (expanded) all else actions).forEach { it() }
            if (hidden.isNotEmpty()) MoreOptionsButton(expanded, onExpandedChange)
        }
        return
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val cell = if (maxWidth >= 360.dp) 56.dp else 48.dp
            val slots = (maxWidth / cell).toInt()
            val hasMore = hidden.isNotEmpty() || actions.size > minOf(slots, 5)
            val shown = if (hasMore && !expanded) {
                actions.take((slots - 1).coerceIn(0, 5))
            } else {
                all
            }
            val scroll = rememberScrollState()
            LaunchedEffect(expanded, scroll.maxValue) {
                if (expanded && scroll.maxValue > 0) scroll.animateScrollTo(scroll.maxValue)
                if (!expanded) scroll.scrollTo(0)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f, fill = false).horizontalScroll(scroll),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    shown.forEach { action ->
                        Box(Modifier.width(cell), contentAlignment = Alignment.Center) { action() }
                    }
                }
                if (hasMore) MoreOptionsButton(expanded, onExpandedChange, Modifier.width(cell))
            }
        }
        time()
    }
}

@Composable
private fun MoreOptionsButton(expanded: Boolean, onExpandedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = { onExpandedChange(!expanded) }, modifier = modifier) {
        Icon(
            if (expanded) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = if (expanded) "Fewer playback options" else "More playback options",
            tint = Color.White,
        )
    }
}

@Composable
internal fun CompactPlayerTime(
    elapsed: String,
    end: String,
    showsRemaining: Boolean,
    onToggle: () -> Unit,
) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = if (showsRemaining) "Show total duration" else "Show time remaining",
                onClick = onToggle,
            )
            .padding(start = 12.dp, end = 4.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Text(
            text = "$elapsed / $end",
            color = Color.White,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
}
