package media.conduit.mobile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the player's gestures layered the way the app layers them. */
@RunWith(AndroidJUnit4::class)
class PlayerLevelSwipeTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeDevice : DeviceLevels {
        var screen = .5f
        var media = .5f
        override fun brightness() = screen
        override fun setBrightness(level: Float) = level.also { screen = it }
        override fun restoreBrightness() = Unit
        override fun volume() = media
        override fun setVolume(level: Float) = level.also { media = it }
    }

    private val device = FakeDevice()
    private var speed = 1f
    private val speeds = mutableListOf<Float>()
    private var taps = 0
    private var doubleTaps = 0
    private var minimized = false

    private fun showPlayer(holdToSpeed: Boolean = true, levelSwipes: Boolean = true) {
        compose.setContent {
            val motion = MiniPlayerMotion(rememberCoroutineScope(), mini = false)
            val levels = PlayerLevels(device)
            Box(
                Modifier.size(360.dp, 600.dp).testTag("player")
                    .pointerInput(Unit) {
                        detectSwipeToMiniPlayer(motion, levelSwipes, { IntSize(size.width, size.height) }, { true }) { minimized = true }
                    }
                    .pointerInput(Unit) { if (levelSwipes) detectLevelSwipes(levels, holdToSpeed) },
            ) {
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        detectMovementTolerantPlayerGestures(
                            touchGestures = true,
                            holdToSpeed = holdToSpeed,
                            holdToSpeedReady = true,
                            doubleTapSlopPx = 48.dp.toPx(),
                            currentSpeed = { speed },
                            setSpeed = { speed = it; speeds += it },
                            onTemporarySpeedChanged = {},
                            onTap = { taps++ },
                            onDoubleTap = { doubleTaps++ },
                        )
                    },
                )
            }
        }
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag("player").performTouchInput(block)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun TouchInjectionScope.drag(x: Float, from: Float, to: Float, holdFirstMs: Long = 0) {
        down(Offset(width * x, height * from))
        if (holdFirstMs > 0) advanceEventTime(holdFirstMs)
        repeat(20) { moveBy(Offset(0f, height * (to - from) / 20), delayMillis = 10) }
        up()
    }

    @Test
    fun leftSideChangesBrightness() {
        showPlayer()
        touch { drag(x = .15f, from = .6f, to = .4f) }
        assertTrue("${device.screen}", device.screen > .6f)
        assertEquals(.5f, device.media)
        assertEquals(0, taps)
        assertTrue(speeds.isEmpty())
    }

    @Test
    fun rightSideDownLowersVolumeWithoutMinimizing() {
        showPlayer()
        touch { drag(x = .85f, from = .4f, to = .8f) }
        assertTrue("${device.media}", device.media < .3f)
        assertEquals(.5f, device.screen)
        assertFalse(minimized)
    }

    @Test
    fun indicatorFollowsThePhysicalGestureSideAndThenHides() {
        val levels = PlayerLevels(device)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.size(300.dp, 240.dp).testTag("player")) {
                    PlayerLevelIndicator(levels)
                }
            }
        }
        val player = compose.onNodeWithTag("player").fetchSemanticsNode().boundsInRoot
        val brightness = compose.onNodeWithContentDescription("Brightness 60%")
        val volume = compose.onNodeWithContentDescription("Volume 40%")

        compose.runOnIdle { levels.set(PlayerLevel.Brightness, .6f) }
        compose.onNodeWithText("60", useUnmergedTree = true).assertIsDisplayed()
        val left = brightness.fetchSemanticsNode().boundsInRoot
        assertTrue(left.right < player.center.x)
        assertEquals(player.center.y, left.center.y, 1f)

        compose.runOnIdle { levels.set(PlayerLevel.Volume, .4f) }
        brightness.assertDoesNotExist()
        compose.onNodeWithText("40", useUnmergedTree = true).assertIsDisplayed()
        val right = volume.fetchSemanticsNode().boundsInRoot
        assertTrue(right.left > player.center.x)
        assertEquals(player.center.y, right.center.y, 1f)

        compose.mainClock.advanceTimeBy(1_000)
        volume.assertDoesNotExist()
    }

    @Test
    fun aLongSwipeNeverSpeedsTheVideoUp() {
        showPlayer()
        touch {
            down(Offset(width * .85f, height * .6f))
            repeat(100) { moveBy(Offset(0f, -height * .003f), delayMillis = 15) }
            up()
        }
        assertTrue("${device.media}", device.media > .6f)
        assertTrue(speeds.isEmpty())
    }

    @Test
    fun holdingFirstSpeedsUpAndLeavesTheLevelsAlone() {
        showPlayer()
        compose.onNodeWithTag("player").performTouchInput { down(Offset(width * .85f, height * .6f)) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithTag("player").performTouchInput {
            advanceEventTime(600)
            repeat(10) { moveBy(Offset(0f, -height * .03f), delayMillis = 10) }
        }
        assertEquals(2f, speed)
        compose.onNodeWithTag("player").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1f, speed)
        assertEquals(.5f, device.media)
    }

    @Test
    fun withHoldToSpeedOffASwipeMayStartLate() {
        showPlayer(holdToSpeed = false)
        touch { drag(x = .85f, from = .6f, to = .4f, holdFirstMs = 800) }
        assertTrue("${device.media}", device.media > .6f)
        assertTrue(speeds.isEmpty())
    }

    @Test
    fun theMiddleStillMinimizes() {
        showPlayer()
        touch { drag(x = .5f, from = .2f, to = .8f) }
        assertTrue(minimized)
        assertEquals(.5f, device.media)
        assertEquals(.5f, device.screen)
    }

    @Test
    fun withLevelSwipesOffTheSidesMinimizeToo() {
        showPlayer(levelSwipes = false)
        touch { drag(x = .85f, from = .2f, to = .8f) }
        assertTrue(minimized)
        assertEquals(.5f, device.media)
    }

    @Test
    fun tapsAndDoubleTapsOnTheSidesStillWork() {
        showPlayer()
        touch { down(Offset(width * .85f, height * .5f)); moveBy(Offset(0f, 6f)); up() }
        assertEquals(1, taps)
        touch {
            val at = Offset(width * .85f, height * .5f)
            down(at); up(); advanceEventTime(100); down(at); up()
        }
        assertEquals(1, doubleTaps)
        assertEquals(1, taps)
        assertEquals(.5f, device.media)
    }
}
