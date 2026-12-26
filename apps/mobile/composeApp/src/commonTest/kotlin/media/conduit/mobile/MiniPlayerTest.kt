package media.conduit.mobile

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MiniPlayerTest {
    private val space = MiniPlayerSpace(Size(1000f, 2000f), Size(400f, 225f), side = 20f, top = 60f, bottom = 300f)
    private val whole = Rect(0f, 0f, 1000f, 2000f)
    private val bottomRight = Offset(580f, 1475f)

    @Test
    fun aSlowDragStaysInTheNearestCorner() {
        assertEquals(true to false, space.landing(Offset(200f, 1300f), Offset.Zero))
        assertEquals(false to true, space.landing(Offset(400f, 400f), Offset.Zero))
    }

    @Test
    fun aFlingCarriesThePlayerAcrossTheScreen() {
        assertEquals(true to false, space.landing(bottomRight, Offset(-3000f, 0f)))
        assertEquals(false to true, space.landing(bottomRight, Offset(0f, -6000f)))
    }

    @Test
    fun onlyThrowingThePlayerOffTheBottomDismissesIt() {
        assertTrue(space.dismisses(bottomRight + Offset(0f, 100f), Offset.Zero, flingSpeed = 600f))
        assertTrue(space.dismisses(bottomRight + Offset(0f, 10f), Offset(0f, 900f), flingSpeed = 600f))
        assertFalse(space.dismisses(bottomRight + Offset(0f, 10f), Offset.Zero, flingSpeed = 600f))
        assertFalse(space.dismisses(bottomRight + Offset(0f, 100f), Offset(0f, -900f), flingSpeed = 600f))
        // Flinging down from the top only moves it to the bottom.
        assertFalse(space.dismisses(Offset(580f, 60f), Offset(0f, 5000f), flingSpeed = 600f))
    }

    @Test
    fun thePlayerResistsLeavingTheSidesButFollowsBack() {
        assertEquals(Offset(3f, 10f), space.follow(bottomRight, Offset(10f, 10f)))
        assertEquals(Offset(-10f, 0f), space.follow(bottomRight, Offset(-10f, 0f)))
    }

    @Test
    fun minimizingShrinksFromTheWholeScreenIntoTheCorner() = withMotion(mini = false) { motion, frames ->
        assertEquals(whole, motion.bounds(space))
        motion.settle(mini = true, instantly = false)
        frames(5)
        val between = motion.bounds(space)
        assertTrue(between.width in 401f..999f && between.top > 0f, "$between")
        assertTrue(motion.resizing)
        frames(120)
        assertEquals(Rect(bottomRight, space.mini), motion.bounds(space))
        assertFalse(motion.resizing)
    }

    @Test
    fun anAbandonedSwipeReturnsToTheWholeScreen() = withMotion(mini = false) { motion, frames ->
        motion.swipe(.2f)
        assertFalse(motion.fillsScreen)
        motion.settle(mini = false, instantly = false)
        frames(120)
        assertEquals(whole, motion.bounds(space))
        assertTrue(motion.fillsScreen)
    }

    @Test
    fun aDraggedPlayerSettlesInItsNewCornerWithoutJumping() = withMotion(mini = true) { motion, frames ->
        motion.drag(Offset(-400f, 0f), space)
        val released = motion.bounds(space)
        motion.dock(space, Offset.Zero, instantly = false)
        assertEquals(released, motion.bounds(space))
        frames(180)
        assertEquals(space.corner(left = true, top = false), motion.bounds(space).topLeft)
    }

    @Test
    fun reopeningThePlayerKeepsADismissedOneFromClosing() = withMotion(mini = true) { motion, frames ->
        var closed = false
        motion.drag(Offset(0f, 150f), space)
        motion.dismiss(space, Offset.Zero, instantly = false) { closed = true }
        frames(2)
        motion.settle(mini = false, instantly = false)
        frames(180)
        assertFalse(closed)
        assertEquals(whole, motion.bounds(space))
    }

    @Test
    fun aDismissedPlayerClosesOnceItIsOffTheScreen() = withMotion(mini = true) { motion, frames ->
        var closedAt = 0f
        motion.dismiss(space, Offset(0f, 1200f), instantly = false) { closedAt = motion.bounds(space).top }
        frames(180)
        assertEquals(space.container.height, closedAt)
    }

    @Test
    fun reducedMotionMovesThePlayerAtOnce() = withMotion(mini = false) { motion, frames ->
        motion.settle(mini = true, instantly = true)
        frames(1)
        assertEquals(Rect(bottomRight, space.mini), motion.bounds(space))
    }

    private fun withMotion(mini: Boolean, test: TestScope.(MiniPlayerMotion, (Int) -> Unit) -> Unit) = runTest {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock + Job())
        var now = 0L
        test(MiniPlayerMotion(scope, mini)) { count ->
            repeat(count) {
                runCurrent()
                clock.sendFrame(now)
                now += 16_000_000L
            }
            runCurrent()
        }
        scope.cancel()
    }
}
