package moe.ouom.neriplayer.ui.bigscreen.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class BigPageTravelTest {
    private val sections = BigSection.entries

    @Test
    fun `going in comes from the right and going back from the left`() {
        val travel = BigPageTravel(sections[0], 1)
        assertEquals(1, travel.moveTo(sections[0], 2))
        assertEquals(1, travel.moveTo(sections[0], 3))
        assertEquals(-1, travel.moveTo(sections[0], 2))
        assertEquals(0, travel.moveTo(sections[0], 2))
    }

    @Test
    fun `another section comes from its side of the bar, however deep it is`() {
        val travel = BigPageTravel(sections[1], 3)
        assertEquals(1, travel.moveTo(sections[2], 1))
        assertEquals(-1, travel.moveTo(sections[0], 4))
        assertEquals(1, travel.moveTo(sections.last(), 1))
    }
}
