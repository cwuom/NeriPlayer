package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylArmTest {
    /** 照图层的转法算唱针到圆心的距离：绕转轴顺时针转 [degrees] 度 */
    private fun needleRadius(degrees: Float): Float {
        val angle = degrees * PI.toFloat() / 180f
        val x = -0.05f
        val y = 0.614f
        val needleX = 0.91f + x * cos(angle) - y * sin(angle)
        val needleY = 0.07f + x * sin(angle) + y * cos(angle)
        return hypot(needleX - 0.5f, needleY - 0.5f)
    }

    @Test
    fun theNeedleLandsInTheGrooveItWasAskedFor() = listOf(0.45f, 0.41f, 0.355f).forEach { radius ->
        assertEquals(radius, needleRadius(vinylArmAngle(radius)), 0.001f)
    }

    @Test
    fun itMovesInwardsWithTheSongAndStaysOffTheLabel() {
        val angles = (0..100).map { vinylArmAngleAt(it / 100f) }
        assertEquals(angles.sorted(), angles)
        assertTrue("it moves at all", angles.last() - angles.first() > 5f)
        assertTrue("the label is never touched", needleRadius(angles.last()) > VINYL_LABEL_FRACTION / 2f)
        assertTrue("the needle is on the record", needleRadius(angles.first()) < 0.5f)
        assertEquals("past the end", angles.last(), vinylArmAngleAt(3f), 0f)
    }

    @Test
    fun aSongWithoutALengthStaysAtTheFirstGroove() {
        assertEquals(0f, vinylProgress(90_000L, 0L), 0f)
        assertEquals(0.5f, vinylProgress(90_000L, 180_000L), 0f)
        assertEquals(1f, vinylProgress(190_000L, 180_000L), 0f)
    }
}
