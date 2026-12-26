package media.conduit.mobile

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A red page with a white bar over it, and a blue page that is opened from it. */
@RunWith(AndroidJUnit4::class)
class ScreenTransitionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var opened by mutableStateOf(false)
    private var motions = ScreenMotion.Push to ScreenMotion.Pop

    private fun show() = compose.setContent {
        val screens = rememberScreenTransition(opened) { _, to -> if (to) motions.first else motions.second }
        Box(Modifier.fillMaxSize().testTag("root")) {
            if (opened) Box(Modifier.fillMaxSize().moveBetween(screens).background(Color.Blue))
            else Box(Modifier.fillMaxSize().moveBetween(screens).background(Color.Red))
            FadingChrome(!opened, screens = screens) { Box(Modifier.fillMaxWidth().height(40.dp).background(Color.White)) }
        }
    }

    private fun change(to: Boolean, after: Long) {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { opened = to }
        compose.mainClock.advanceTimeByFrame()
        if (after > 0) compose.mainClock.advanceTimeBy(after)
    }

    /** What is seen along a row of the screen: which colour dominates at each tenth of the width. */
    private fun row(y: Float): String {
        val image = compose.onNodeWithTag("root").captureToImage().asAndroidBitmap()
        return (0..9).map { step ->
            val pixel = image.getPixel((image.width * (step + .5f) / 10).toInt(), (image.height * y).toInt())
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            if (green > 120) 'W' else if (red > blue) 'R' else 'B'
        }.joinToString("")
    }

    private val page = .5f
    private val bar = .005f

    @Test
    fun aPageSlidesInFromTheRightAndCoversTheBar() {
        show()
        change(true, after = 60)
        val middle = row(page)
        assertTrue(middle, Regex("R+B+").matches(middle))
        val covered = row(bar)
        assertTrue(covered, Regex("W+B+").matches(covered))
        assertEquals(middle.indexOf('B'), covered.indexOf('B'))
        compose.mainClock.advanceTimeBy(500)
        assertEquals("BBBBBBBBBB", row(page))
        assertEquals("BBBBBBBBBB", row(bar))
    }

    @Test
    fun backSlidesThePageAwayAndUncoversTheBar() {
        opened = true
        show()
        change(false, after = 60)
        val middle = row(page)
        assertTrue(middle, Regex("R+B+").matches(middle))
        val uncovered = row(bar)
        assertTrue(uncovered, Regex("W+B+").matches(uncovered))
        assertEquals(middle.indexOf('B'), uncovered.indexOf('B'))
        compose.mainClock.advanceTimeBy(500)
        assertEquals("RRRRRRRRRR", row(page))
        assertEquals("WWWWWWWWWW", row(bar))
    }

    @Test
    fun backDuringTheSlideTurnsItAround() {
        show()
        change(true, after = 30)
        val before = row(page).indexOf('B')
        compose.runOnUiThread { opened = false }
        compose.mainClock.advanceTimeByFrame()
        val after = row(page).indexOf('B')
        assertTrue("$before then $after", after in before - 1..before + 2)
        compose.mainClock.advanceTimeBy(500)
        assertEquals("RRRRRRRRRR", row(page))
    }

    @Test
    fun tabsAndTheirBarsChangeAtOnce() {
        motions = ScreenMotion.None to ScreenMotion.None
        show()
        change(true, after = 0)
        assertEquals("BBBBBBBBBB", row(page))
        assertEquals("BBBBBBBBBB", row(bar))
        compose.runOnUiThread { opened = false }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("RRRRRRRRRR", row(page))
        assertEquals("WWWWWWWWWW", row(bar))
    }
}
