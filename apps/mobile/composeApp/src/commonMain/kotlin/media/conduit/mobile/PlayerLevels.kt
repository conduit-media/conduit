package media.conduit.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a swipe up or down along one side of the player changes. */
internal enum class PlayerLevel { Brightness, Volume }

/** Brightness on the left third, volume on the right one. The middle belongs to the swipe to the mini player. */
internal fun playerLevelAt(x: Float, width: Int): PlayerLevel? = when {
    x < width / 3f -> PlayerLevel.Brightness
    x > width * 2 / 3f -> PlayerLevel.Volume
    else -> null
}

/** The screen brightness and media volume, from 0 to 1. The setters return the level the device took. */
internal interface DeviceLevels {
    fun brightness(): Float
    fun setBrightness(level: Float): Float

    /** Gives the screen back the brightness it has outside the player. */
    fun restoreBrightness()
    fun volume(): Float
    fun setVolume(level: Float): Float
}

/** Null where the levels cannot be changed. */
@Composable
internal expect fun rememberDeviceLevels(): DeviceLevels?

internal data class ShownLevel(val kind: PlayerLevel, val level: Float)

internal class PlayerLevels(private val device: DeviceLevels) {
    /** The level to show while a swipe changes it. */
    var shown by mutableStateOf<ShownLevel?>(null)
        private set

    private var brightness: Float? = null

    fun read(kind: PlayerLevel): Float = when (kind) {
        PlayerLevel.Brightness -> device.brightness()
        PlayerLevel.Volume -> device.volume()
    }

    fun set(kind: PlayerLevel, level: Float) {
        val taken = when (kind) {
            PlayerLevel.Brightness -> device.setBrightness(level).also { brightness = it }
            PlayerLevel.Volume -> device.setVolume(level)
        }
        shown = ShownLevel(kind, taken)
    }

    fun hide() {
        shown = null
    }

    /** Back in the player: puts the brightness the viewer swiped to back. */
    fun enter() {
        brightness?.let(device::setBrightness)
    }

    /** The brightness only applies to the player, not to the rest of the app or the device. */
    fun leave() {
        hide()
        device.restoreBrightness()
    }
}

/**
 * Changes brightness or volume under a finger that swipes along a side of the player. Like the swipe to the mini
 * player, it looks at touches first and takes them over only once they are clearly a swipe. A finger that stays put
 * for [holdToSpeed] speeds the video up instead, and may then move freely.
 */
internal suspend fun PointerInputScope.detectLevelSwipes(levels: PlayerLevels, holdToSpeed: Boolean) {
    // Swipes from the top and bottom edges belong to the system.
    val systemEdge = 48.dp.toPx()
    val longestTravel = 360.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val kind = playerLevelAt(down.position.x, size.width) ?: return@awaitEachGesture
        if (down.position.y < systemEdge || down.position.y > size.height - systemEdge) return@awaitEachGesture
        val travel = (size.height * .7f).coerceIn(1f, longestTravel)
        var moved = Offset.Zero
        var level: Float? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            val step = change.positionChangeIgnoreConsumed()
            val current = level
            if (current == null) {
                if (!change.pressed || event.changes.size > 1) break
                if (holdToSpeed && change.uptimeMillis - down.uptimeMillis >= PlayerHoldToSpeedDelayMs) break
                moved += step
                // A finger drifts a little during a hold or a tap.
                if (moved.getDistance() <= viewConfiguration.touchSlop * 2) continue
                if (abs(moved.y) < abs(moved.x) * 1.5f) break
                level = levels.read(kind)
            } else if (step.y != 0f) {
                level = (current - step.y / travel).coerceIn(0f, 1f).also { levels.set(kind, it) }
            }
            change.consume()
            if (!change.pressed) break
        }
    }
}

@Composable
internal fun PlayerLevelIndicator(levels: PlayerLevels, modifier: Modifier = Modifier) {
    val shown = levels.shown ?: return
    LaunchedEffect(shown) {
        delay(900)
        levels.hide()
    }
    Row(
        modifier
            .background(Color.Black.copy(.72f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clearAndSetSemantics { contentDescription = "${shown.kind.name} ${(shown.level * 100).roundToInt()}%" },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            when {
                shown.kind == PlayerLevel.Brightness -> Icons.Rounded.BrightnessMedium
                shown.level == 0f -> Icons.AutoMirrored.Rounded.VolumeOff
                else -> Icons.AutoMirrored.Rounded.VolumeUp
            },
            null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
        Box(Modifier.width(120.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(.35f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(shown.level).background(MaterialTheme.colorScheme.primary))
        }
    }
}
