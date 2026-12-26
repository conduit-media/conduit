package media.conduit.mobile

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** How far ahead a fling is projected to pick the corner it is heading for. */
private const val FlingProjectionSeconds = .15f

/** How much of a drag past the edges of the screen the mini player follows. */
private const val EdgeResistance = .3f

/** The room the mini player has, in pixels. */
internal data class MiniPlayerSpace(
    val container: Size,
    val mini: Size,
    val side: Float,
    val top: Float,
    val bottom: Float,
) {
    private val right get() = (container.width - mini.width - side).coerceAtLeast(side)
    val floor get() = (container.height - mini.height - bottom).coerceAtLeast(top)

    fun corner(left: Boolean, top: Boolean) = Offset(if (left) side else right, if (top) this.top else floor)

    /** The mini player moves freely inside its corners, sluggishly past them, and freely again down off the screen. */
    fun follow(position: Offset, pan: Offset): Offset {
        val pastSide = (position.x <= side && pan.x < 0) || (position.x >= right && pan.x > 0)
        val pastTop = position.y <= top && pan.y < 0
        return Offset(
            pan.x * if (pastSide) EdgeResistance else 1f,
            pan.y * if (pastTop) EdgeResistance else 1f,
        )
    }

    /** Whether letting go here throws the player off the bottom of the screen. */
    fun dismisses(position: Offset, velocity: Offset, flingSpeed: Float): Boolean {
        val below = position.y - floor
        return below > 0 && velocity.y > -flingSpeed && (below > mini.height * .4f || velocity.y > flingSpeed)
    }

    /** The corner a player let go here ends up in, as whether it is on the left and at the top. */
    fun landing(position: Offset, velocity: Offset): Pair<Boolean, Boolean> {
        val end = position + velocity * FlingProjectionSeconds
        return (end.x < (side + right) / 2) to (end.y < (top + floor) / 2)
    }
}

/**
 * Moves the player between the whole screen and its corner. The video surface reads this while it is laid out,
 * so a moving player never recomposes the screen.
 */
@Stable
internal class MiniPlayerMotion(private val scope: CoroutineScope, mini: Boolean) {
    /** 0 while the player fills the screen, 1 once it is the mini player. */
    var progress by mutableFloatStateOf(if (mini) 1f else 0f)
        private set

    /** How far a finger or a spring holds the mini player from its corner. */
    private var shift by mutableStateOf(Offset.Zero)
    private var dockedLeft by mutableStateOf(false)
    private var dockedTop by mutableStateOf(false)
    private var pinching by mutableStateOf(false)

    /** The width the viewer pinched the mini player to. */
    var widthDp by mutableStateOf<Float?>(null)
        private set

    val fillsScreen by derivedStateOf { progress == 0f }
    val inCorner by derivedStateOf { progress == 1f }
    val resizing by derivedStateOf { pinching || (progress != 0f && progress != 1f) }

    private var resizeJob: Job? = null
    private var moveJob: Job? = null
    private var releaseVelocity = 0f

    fun bounds(space: MiniPlayerSpace): Rect {
        val whole = Rect(Offset.Zero, space.container)
        if (progress == 0f) return whole
        return lerp(whole, Rect(position(space), space.mini), progress)
    }

    private fun position(space: MiniPlayerSpace) = space.corner(dockedLeft, dockedTop) + shift

    /** Carries on from wherever the player is, at the speed a swipe left it with. */
    fun settle(mini: Boolean, instantly: Boolean) {
        val velocity = releaseVelocity
        releaseVelocity = 0f
        resizeJob?.cancel()
        // The mini player may be on its way out, which must not close what now plays on the whole screen.
        if (!mini) release(instantly)
        val target = if (mini) 1f else 0f
        if (instantly || progress == target) {
            progress = target
            if (!mini) dockedTop = false
            return
        }
        resizeJob = scope.launch {
            animate(progress, target, velocity, spring(stiffness = 380f, visibilityThreshold = .001f)) { value, _ ->
                progress = value.coerceIn(0f, 1f)
            }
            progress = target
            // A swipe down always shrinks the player downwards.
            if (!mini) dockedTop = false
        }
    }

    fun swipe(progress: Float) {
        resizeJob?.cancel()
        this.progress = progress.coerceIn(0f, 1f)
    }

    fun endSwipe(velocity: Float) {
        releaseVelocity = velocity
    }

    fun grab() {
        moveJob?.cancel()
    }

    fun drag(pan: Offset, space: MiniPlayerSpace) {
        shift += space.follow(position(space), pan)
    }

    fun pinch(widthDp: Float) {
        pinching = true
        this.widthDp = widthDp
    }

    /** Springs back into the corner it is docked in. */
    fun release(instantly: Boolean, velocity: Offset = Offset.Zero) {
        pinching = false
        val spec: AnimationSpec<Offset> =
            if (instantly) snap() else spring(dampingRatio = .82f, stiffness = 420f, visibilityThreshold = Offset(.5f, .5f))
        move(Offset.Zero, velocity, spec)
    }

    fun dock(space: MiniPlayerSpace, velocity: Offset, instantly: Boolean) {
        val position = position(space)
        val (left, top) = space.landing(position, velocity)
        dockedLeft = left
        dockedTop = top
        shift = position - space.corner(left, top)
        release(instantly, velocity)
    }

    fun dismiss(space: MiniPlayerSpace, velocity: Offset, instantly: Boolean, onDismissed: () -> Unit) {
        pinching = false
        val away = Offset(shift.x, space.container.height - space.corner(dockedLeft, dockedTop).y)
        val spec: AnimationSpec<Offset> =
            if (instantly) snap() else spring(stiffness = 700f, visibilityThreshold = Offset(8f, 8f))
        move(away, Offset(0f, velocity.y), spec, onDismissed)
    }

    private fun move(target: Offset, velocity: Offset, spec: AnimationSpec<Offset>, onEnd: () -> Unit = {}) {
        moveJob?.cancel()
        moveJob = scope.launch {
            animate(Offset.VectorConverter, shift, target, velocity, spec) { value, _ -> shift = value }
            onEnd()
        }
    }
}

/** Lays the player out where [motion] has it. Everything after this modifier only covers the player itself. */
internal fun Modifier.miniPlayerBounds(
    motion: MiniPlayerMotion,
    space: (IntSize) -> MiniPlayerSpace,
): Modifier = layout { measurable, constraints ->
    val container = IntSize(constraints.maxWidth, constraints.maxHeight)
    val bounds = motion.bounds(space(container)).roundToIntRect()
    val player = measurable.measure(Constraints.fixed(bounds.width.coerceAtLeast(0), bounds.height.coerceAtLeast(0)))
    layout(container.width, container.height) { player.place(bounds.topLeft) }
}.graphicsLayer {
    clip = !motion.fillsScreen
    shape = RoundedCornerShape(12.dp * motion.progress)
}

/** Moves the mini player with one finger, resizes it with two, and throws it into a corner or off the screen. */
internal suspend fun PointerInputScope.detectMiniPlayerGestures(
    motion: MiniPlayerMotion,
    space: () -> MiniPlayerSpace,
    /** The new width for a pinch, given its zoom. */
    zoomedWidthDp: (Float) -> Float,
    reducedMotion: () -> Boolean,
    onDismissed: () -> Unit,
) {
    val flingSpeed = 600.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val tracker = VelocityTracker()
        var moved = Offset.Zero
        var dragging = false
        var pinched = false
        var released = false
        tracker.addPosition(down.uptimeMillis, moved)
        motion.grab()
        try {
            do {
                val event = awaitPointerEvent()
                val pan = event.calculatePan()
                moved += pan
                if (event.changes.count { it.pressed } > 1) pinched = true
                if (dragging || pinched) {
                    if (pinched) motion.pinch(zoomedWidthDp(event.calculateZoom()))
                    motion.drag(pan, space())
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
                // Up to here it can still be a tap, which opens the player.
                if (moved.getDistance() > viewConfiguration.touchSlop) dragging = true
                tracker.addPosition(event.changes.maxOf { it.uptimeMillis }, moved)
            } while (event.changes.any { it.pressed })
            released = true
        } finally {
            if (!released || !(dragging || pinched)) motion.release(reducedMotion())
        }
        if (!dragging && !pinched) return@awaitEachGesture
        val velocity = if (pinched) Offset.Zero else tracker.calculateVelocity().let { Offset(it.x, it.y) }
        val room = space()
        val position = motion.bounds(room).topLeft
        if (!pinched && room.dismisses(position, velocity, flingSpeed)) {
            motion.dismiss(room, velocity, reducedMotion(), onDismissed)
        } else {
            motion.dock(room, velocity, reducedMotion())
        }
    }
}

/**
 * Shrinks the full-screen player towards its corner under a finger that swipes down. It looks at touches before the
 * player does, and takes them over only once they are clearly a swipe, so taps, holds and seeking keep working.
 * With [levelSwipes] the sides of the player change brightness and volume, which leaves the middle.
 */
internal suspend fun PointerInputScope.detectSwipeToMiniPlayer(
    motion: MiniPlayerMotion,
    levelSwipes: Boolean,
    container: () -> IntSize,
    reducedMotion: () -> Boolean,
    onMinimize: () -> Unit,
) {
    // The system's own swipe from the top edge.
    val systemEdge = 24.dp.toPx()
    val flingSpeed = 500.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.y < systemEdge) return@awaitEachGesture
        if (levelSwipes && playerLevelAt(down.position.x, size.width) != null) return@awaitEachGesture
        val travel = container().toSize().height.coerceAtLeast(1f) * .8f
        val tracker = VelocityTracker()
        var moved = Offset.Zero
        var from = 0f
        var swiping = false
        var minimizes = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                moved += change.positionChangeIgnoreConsumed()
                tracker.addPosition(change.uptimeMillis, moved)
                if (!swiping) {
                    if (!change.pressed || event.changes.size > 1) break
                    // Holding still speeds the video up instead.
                    if (change.uptimeMillis - down.uptimeMillis >= PlayerHoldToSpeedDelayMs) break
                    if (moved.getDistance() <= viewConfiguration.touchSlop) continue
                    if (moved.y < abs(moved.x) * 1.5f) break
                    swiping = true
                    from = motion.progress - moved.y / travel
                }
                change.consume()
                motion.swipe(from + moved.y / travel)
                if (!change.pressed) {
                    val speed = tracker.calculateVelocity().y
                    minimizes = speed > flingSpeed || (motion.progress > .3f && speed > -flingSpeed)
                    motion.endSwipe(speed / travel)
                    break
                }
            }
        } finally {
            if (swiping && !minimizes) motion.settle(mini = false, instantly = reducedMotion())
        }
        if (minimizes) onMinimize()
    }
}
