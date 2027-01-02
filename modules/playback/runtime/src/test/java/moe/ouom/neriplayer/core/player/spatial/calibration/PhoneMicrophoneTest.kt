package moe.ouom.neriplayer.core.player.spatial.calibration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneMicrophoneTest {
    private val width = 0.071f
    private val height = 0.152f

    private fun place(x: Float, y: Float) = MicrophonePlace.of(x, y, width, height)

    @Test
    fun `the nearest edge is where the microphone is`() {
        assertEquals(PhoneEdge.BOTTOM, place(0.05f, 0f)?.edge)
        assertEquals(PhoneEdge.BOTTOM, place(0.012f, -0.003f)?.edge)
        assertEquals(PhoneEdge.TOP, place(0.02f, 0.153f)?.edge)
        assertEquals(PhoneEdge.LEFT, place(0.001f, 0.08f)?.edge)
        assertEquals(PhoneEdge.RIGHT, place(0.07f, 0.04f)?.edge)
    }

    @Test
    fun `how far along is counted from the left and from the top`() {
        assertEquals(0.05f / width, requireNotNull(place(0.05f, 0f)).along, 0.001f)
        assertEquals(0.25f, requireNotNull(place(0f, height * 0.75f)).along, 0.001f)
        assertEquals("a little outside is still the end", MicrophonePlace(PhoneEdge.TOP, 1f), place(0.0715f, 0.153f))
    }

    /** 不少手机没填，或者填成了毫米 */
    @Test
    fun `numbers that make no sense are not used`() {
        assertNull(place(0f, 0f))
        assertNull(place(35f, 0f))
        assertNull(place(0.03f, 152f))
        assertNull(place(Float.NaN, 0f))
        assertNull(place(-Float.MAX_VALUE, -Float.MAX_VALUE))
    }
}
