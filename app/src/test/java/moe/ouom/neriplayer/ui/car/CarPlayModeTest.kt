package moe.ouom.neriplayer.ui.car

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class CarPlayModeTest {
    private var shuffle = false
    private var repeat = Player.REPEAT_MODE_OFF

    private fun press(): CarPlayMode {
        stepPlayMode(shuffle, repeat, setShuffle = { shuffle = it }) {
            repeat = when (repeat) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
        return CarPlayMode.of(shuffle, repeat)
    }

    @Test
    fun `one button walks through every way to play`() {
        assertEquals(listOf(CarPlayMode.Shuffle, CarPlayMode.RepeatAll, CarPlayMode.RepeatOne, CarPlayMode.Plain), List(4) { press() })
    }

    @Test
    fun `every combination set on another screen leads to the mode that was announced`() {
        for (on in listOf(false, true)) for (mode in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)) {
            shuffle = on
            repeat = mode
            val announced = CarPlayMode.of(on, mode).next
            assertEquals("shuffle=$on repeat=$mode", announced, press())
        }
    }

    @Test
    fun `repeating one song shows even while shuffle is on`() =
        assertEquals(CarPlayMode.RepeatOne, CarPlayMode.of(shuffle = true, repeat = Player.REPEAT_MODE_ONE))
}
