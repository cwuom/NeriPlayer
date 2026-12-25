package moe.ouom.neriplayer.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteFadeBudgetTest {
    private var now = 0L
    private val budget = PaletteFadeBudget { now }

    @Test
    fun `building the page for the first time says nothing about a palette change`() {
        budget.paletteChanges()
        now += 900 * Millis
        budget.recomposed()
        budget.recomposed()
        assertTrue(budget.affordsFade)
    }

    @Test
    fun `two slow palettes in a row end the fade and a fast one brings it back`() {
        budget.recomposed()
        change(40)
        assertTrue("one slow frame is not a slow phone", budget.affordsFade)
        change(40)
        assertFalse(budget.affordsFade)
        change(3)
        assertTrue(budget.affordsFade)
        change(40)
        assertTrue(budget.affordsFade)
    }

    @Test
    fun `recomposing for any other reason is not counted`() {
        budget.recomposed()
        change(40)
        change(40)
        now += 5 * Millis
        budget.recomposed()
        assertFalse(budget.affordsFade)
    }

    private fun change(costMs: Long) {
        budget.paletteChanges()
        now += costMs * Millis
        budget.recomposed()
    }

    private companion object {
        const val Millis = 1_000_000L
    }
}
