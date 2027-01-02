package media.conduit.mobile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import media.conduit.mobile.foundation.ConduitTheme
import media.conduit.mobile.foundation.LocalReducedMotion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerMessagesTest {
    @get:Rule
    val compose = createComposeRule()

    private var sourceTry by mutableStateOf<SourceTry?>(null)

    @Test
    fun theStatusLineFollowsTheTriesAndLeavesWithThem() {
        compose.setContent {
            // Without motion, so the spinner does not keep the test waiting.
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ConduitTheme { PlayerOpeningOverlay(null, null, "Movie", "Finding source...", sourceTry = sourceTry) }
            }
        }
        compose.onNodeWithText("Finding source...").assertIsDisplayed()

        sourceTry = SourceTry(1, 3, "First source")
        compose.onNode(hasText("Trying another source") and hasText("1 of 3") and hasText("First source")).assertIsDisplayed()
        val height = compose.onNodeWithText("First source").fetchSemanticsNode().size.height
        sourceTry = SourceTry(10, 10, "A very long source name ".repeat(20))
        compose.onNodeWithText("10 of 10").assertIsDisplayed()
        assertEquals("a long name stays on one line", height, compose.onNodeWithText("10 of 10").fetchSemanticsNode().size.height)
        compose.onAllNodesWithText("First source").assertCountEquals(0)

        sourceTry = null
        compose.onAllNodesWithText("Trying another source").assertCountEquals(0)
        compose.onNodeWithText("Movie").assertIsDisplayed()
    }

    @Test
    fun everyActionOfTheErrorFitsNextToALongMessage() {
        val done = mutableListOf<String>()
        compose.setContent {
            ConduitTheme {
                // The smallest phone in landscape.
                Box(Modifier.requiredSize(640.dp, 360.dp)) {
                    PlayerErrorCard(
                        "Playback stopped", "A long error from the player. ".repeat(40),
                        onRetry = { done += "Retry" },
                        onNextSource = { done += "Try next source" },
                        onChooseSource = { done += "Choose source" },
                        onSkip = { done += "Skip item" },
                        onClose = { done += "Close player" },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val labels = listOf("Try next source", "Retry", "Choose source", "Skip item")
        for (label in labels) compose.onNode(hasText(label) and hasClickAction())
            .assertHeightIsAtLeast(44.dp).assertWidthIsAtLeast(44.dp).performClick()
        compose.onNodeWithContentDescription("Close player").assertHeightIsAtLeast(44.dp).assertWidthIsAtLeast(44.dp).performClick()
        assertEquals(labels + "Close player", done)
    }

    @Test
    fun actionsThatDoNotApplyAreLeftOut() {
        compose.setContent {
            ConduitTheme { PlayerErrorCard("Couldn't start this video", "Error", {}, null, null, null, {}) }
        }
        compose.onNodeWithText("Retry").assertIsDisplayed()
        for (label in listOf("Try next source", "Choose source", "Skip item")) compose.onAllNodesWithText(label).assertCountEquals(0)
    }
}
