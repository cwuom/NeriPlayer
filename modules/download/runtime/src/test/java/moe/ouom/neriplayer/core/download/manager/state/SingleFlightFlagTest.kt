package moe.ouom.neriplayer.core.download.manager.state

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleFlightFlagTest {
    @Test
    fun `only one caller begins until the flag is finished`() {
        val flag = SingleFlightFlag()
        assertFalse(flag.isActive)

        assertTrue(flag.tryBegin())
        assertTrue(flag.isActive)
        assertFalse(flag.tryBegin())

        flag.finish()
        assertFalse(flag.isActive)
        assertTrue(flag.tryBegin())
    }
}
