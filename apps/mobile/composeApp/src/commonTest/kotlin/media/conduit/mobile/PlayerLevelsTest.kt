package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerLevelsTest {
    private class FakeDevice : DeviceLevels {
        val outside = .4f
        var screen = outside
        var media = .5f
        override fun brightness() = screen
        override fun setBrightness(level: Float) = level.also { screen = it }
        override fun restoreBrightness() { screen = outside }
        override fun volume() = media
        override fun setVolume(level: Float) = level.also { media = it }
    }

    private val device = FakeDevice()
    private val levels = PlayerLevels(device)

    @Test
    fun theMiddleThirdStaysFreeForTheMiniPlayer() {
        assertEquals(PlayerLevel.Brightness, playerLevelAt(0f, 900))
        assertEquals(PlayerLevel.Brightness, playerLevelAt(299f, 900))
        assertNull(playerLevelAt(301f, 900))
        assertNull(playerLevelAt(599f, 900))
        assertEquals(PlayerLevel.Volume, playerLevelAt(601f, 900))
    }

    @Test
    fun brightnessOnlyAppliesInsideThePlayer() {
        levels.enter()
        assertEquals(device.outside, device.screen)

        levels.set(PlayerLevel.Brightness, .9f)
        levels.leave()
        assertEquals(device.outside, device.screen)
        assertNull(levels.shown)

        levels.enter()
        assertEquals(.9f, device.screen)
    }

    @Test
    fun volumeStaysAfterLeavingThePlayer() {
        levels.set(PlayerLevel.Volume, .2f)
        assertEquals(ShownLevel(PlayerLevel.Volume, .2f), levels.shown)
        levels.leave()
        assertEquals(.2f, device.media)
    }
}
