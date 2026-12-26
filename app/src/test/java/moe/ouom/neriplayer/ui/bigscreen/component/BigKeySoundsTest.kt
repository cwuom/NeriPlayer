package moe.ouom.neriplayer.ui.bigscreen.component

import org.junit.Assert.assertEquals
import org.junit.Test

class BigKeySoundsTest {
    private var time = 10_000L
    private val played = mutableListOf<BigKeySound>()
    private val levels = mutableListOf<Float>()
    private val sounds = BigKeySounds({ time }) { sound, level ->
        played += sound
        levels += level
    }

    @Test
    fun movingWithTheArrowKeysMakesASound() {
        sounds.onArrow()
        time += 20
        sounds.onFocusMoved()
        assertEquals(listOf(BigKeySound.Move), played)
    }

    @Test
    fun focusThatMovesByItselfIsSilent() {
        sounds.onFocusMoved()
        sounds.onArrow()
        time += 1_000
        sounds.onFocusMoved()
        assertEquals(emptyList<BigKeySound>(), played)
    }

    @Test
    fun aJumpRightAfterAnArrowKeyIsSilent() {
        sounds.onArrow()
        time += 50
        sounds.onJump()
        sounds.onFocusMoved()
        assertEquals(emptyList<BigKeySound>(), played)
    }

    @Test
    fun theEndOfAListIsSilent() {
        repeat(5) {
            sounds.onArrow()
            time += 200
        }
        assertEquals(emptyList<BigKeySound>(), played)
    }

    @Test
    fun selectingDoesNotAlsoSoundLikeMoving() {
        sounds.onArrow()
        time += 100
        sounds.onSelect()
        time += 50
        sounds.onFocusMoved()
        sounds.onArrow()
        sounds.onBack()
        sounds.onFocusMoved()
        assertEquals(listOf(BigKeySound.Select, BigKeySound.Back), played)
    }

    @Test
    fun holdingAKeyDownDoesNotBlurIntoNoise() {
        repeat(20) {
            sounds.onArrow()
            sounds.onFocusMoved()
            time += 25
        }
        // 500 毫秒里最多每 70 毫秒一声
        assertEquals(7, played.size)
    }

    @Test
    fun runningThroughAListGetsQuieterAndAFreshPressIsFullAgain() {
        repeat(3) {
            sounds.onArrow()
            sounds.onFocusMoved()
            time += 100
        }
        time += 400
        sounds.onArrow()
        sounds.onFocusMoved()
        sounds.onSelect()
        assertEquals(listOf(1f, 0.5f, 0.5f, 1f, 1f), levels)
    }
}
