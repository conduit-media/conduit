package media.conduit.mobile

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import media.conduit.mobile.foundation.AppDestination
import media.conduit.mobile.foundation.LocalReducedMotion
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** When the system last moved a screen away itself, as the swipe from the left edge does on iOS. */
private var systemMovedScreen: TimeMark? = null

internal fun systemMovesScreen() { systemMovedScreen = TimeSource.Monotonic.markNow() }

/** How a screen takes the place of the last one. */
internal enum class ScreenMotion {
    /** At once, as between tabs. */
    None,

    /** Fades in over the last screen, for one that is neither above nor below it. */
    Fade,

    /** Slides in from the right, for a screen that Back leaves again. */
    Push,

    /** Slides the last screen away to the right, for Back. */
    Pop,
}

/** A page of the app, or the [title] opened over it. Back on the page leads to [parent]; a tab has none. */
internal data class AppScreen(
    val page: AppDestination,
    val title: MediaDetailsInstanceKey? = null,
    val parent: AppDestination? = when (page) {
        AppDestination.Calendar, AppDestination.Downloads -> AppDestination.Library
        AppDestination.ContinueWatching -> AppDestination.Home
        else -> null
    },
)

internal fun appScreenMotion(from: AppScreen, to: AppScreen): ScreenMotion = when {
    to.title != null -> when {
        from.title == to.title -> ScreenMotion.None
        // Every other mode starts playback, which is not a step deeper into the app. Nor is Back from Downloads to a title.
        from.title == null && from.page == to.page && to.title.openMode == MediaOpenMode.Details -> ScreenMotion.Push
        else -> ScreenMotion.Fade
    }
    from.title != null -> if (from.page == to.page) ScreenMotion.Pop else ScreenMotion.Fade
    from.page == to.page -> ScreenMotion.None
    from.parent == to.page -> ScreenMotion.Pop
    to.parent != null -> ScreenMotion.Push
    else -> ScreenMotion.None
}

/** How far the lower of two sliding screens moves, as a part of its width, and how much of it dims away. */
internal const val LowerScreenShift = .25f
private const val LowerScreenDim = .35f
private val SlideEasing = CubicBezierEasing(.3f, .5f, .1f, 1f)

/** Moves each new screen into the place of the [last] one, which stays until the move is over. */
@Stable
internal class ScreenTransition<T>(screen: T, live: GraphicsLayer, private var gone: GraphicsLayer) {
    // State, because a drawing that recorded into the old layer has to move on to the new one.
    private var live by mutableStateOf(live)

    var current = screen
        private set

    /** The screen being left, or null. */
    var last by mutableStateOf<T?>(null)
        private set

    /** Of the change that has just been made or is still running. */
    var motion = ScreenMotion.Fade
        private set
    var progress by mutableFloatStateOf(1f)
        private set

    /** The screen being left covers the new one only while it slides away. */
    val lastOnTop get() = last != null && motion == ScreenMotion.Pop

    fun change(screen: T, motion: ScreenMotion) {
        val instantly = motion == ScreenMotion.None
        // Back during a slide turns it around where it is.
        val turnsAround = screen == last && setOf(this.motion, motion) == setOf(ScreenMotion.Push, ScreenMotion.Pop)
        last = if (instantly) null else current
        progress = if (instantly) 1f else if (turnsAround) 1f - progress else 0f
        this.motion = motion
        current = screen
        live = gone.also { gone = live }
    }

    suspend fun run() {
        if (last != null) {
            val easing = if (motion == ScreenMotion.Fade) FastOutSlowInEasing else SlideEasing
            animate(progress, 1f, animationSpec = tween(ScreenMillis, easing = easing)) { value, _ -> progress = value }
            last = null
        }
        motion = ScreenMotion.Fade
    }

    /** Where a screen is, as a part of its width. */
    private fun shift(entering: Boolean): Float = when (motion) {
        ScreenMotion.Push -> if (entering) 1f - progress else -LowerScreenShift * progress
        ScreenMotion.Pop -> if (entering) -LowerScreenShift * (1f - progress) else progress
        else -> 0f
    }

    private fun opacity(entering: Boolean): Float = when (motion) {
        ScreenMotion.Push -> if (entering) 1f else 1f - LowerScreenDim * progress
        ScreenMotion.Pop -> if (entering) 1f - LowerScreenDim * (1f - progress) else 1f
        else -> if (entering) progress else 1f
    }

    private fun Modifier.moving(entering: Boolean): Modifier = graphicsLayer {
        translationX = shift(entering) * size.width
        alpha = opacity(entering)
    }

    /** For a screen that stays composed. The caller keeps it laid out while it is the [last]. */
    fun Modifier.staying(entering: Boolean, background: Color): Modifier =
        moving(entering).drawBehind { drawRect(background) }

    /** For a screen that is gone once it is left. Its last drawing is kept for [withGone]. */
    fun Modifier.leaving(background: Color): Modifier = moving(entering = true).drawWithContent {
        live.record {
            drawRect(background)
            this@drawWithContent.drawContent()
        }
        live.alpha = 1f
        live.translationX = 0f
        drawLayer(live)
    }

    /** Draws a screen that is gone, below or above the new one. Belongs around both. */
    fun Modifier.withGone(isGone: (T) -> Boolean = { true }): Modifier = clipToBounds().drawWithContent {
        val drawn = last?.let(isGone) == true
        if (drawn && !lastOnTop) drawGone()
        drawContent()
        if (drawn && lastOnTop) drawGone()
    }

    private fun DrawScope.drawGone() {
        gone.alpha = opacity(entering = false)
        gone.translationX = shift(entering = false) * size.width
        drawLayer(gone)
    }

    /** Frees what the last screen drew. */
    fun forget(density: Density) {
        if (last == null) gone.record(density, LayoutDirection.Ltr, IntSize(1, 1)) {}
    }
}

@Composable
internal fun <T> rememberScreenTransition(
    screen: T,
    motion: (from: T, to: T) -> ScreenMotion = { _, _ -> ScreenMotion.Fade },
): ScreenTransition<T> {
    val live = rememberGraphicsLayer()
    val gone = rememberGraphicsLayer()
    val transition = remember { ScreenTransition(screen, live, gone) }
    if (transition.current != screen) {
        val moved = systemMovedScreen?.let { it.elapsedNow() < 250.milliseconds } == true
        val instantly = moved || LocalReducedMotion.current
        transition.change(screen, if (instantly) ScreenMotion.None else motion(transition.current, screen))
    }
    val density = LocalDensity.current
    LaunchedEffect(screen) {
        transition.run()
        transition.forget(density)
    }
    return transition
}

/** Moves between screens of which only one is composed at a time. Belongs on the root of each. */
@Composable
internal fun Modifier.moveBetween(transition: ScreenTransition<*>): Modifier {
    val background = MaterialTheme.colorScheme.background
    return with(transition) { this@moveBetween.withGone().leaving(background) }
}
