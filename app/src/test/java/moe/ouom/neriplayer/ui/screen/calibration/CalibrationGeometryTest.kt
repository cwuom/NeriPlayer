package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], manifest = Config.NONE)
class CalibrationGeometryTest {
    private val size = Size(360f, 460f)

    /** 手机从头到尾是同一个框，长成卡片后整张都看得见 */
    @Test
    fun `the phone grows into a card`() {
        val closed = CalibrationGeometry(size, 0f)
        val card = CalibrationGeometry(size, 1f)
        assertTrue(closed.phone.top < 0 && closed.phone.bottom < size.height * 0.6f)
        assertEquals(closed.phone.bottom, closed.microphone.y)
        assertEquals(Rect(0f, size.height * 0.14f, size.width, size.height * 0.86f), card.phone)
        // 飘着的两只也整只都在画面里，柄不会被底边切掉
        for (at in listOf(closed.leftAway, closed.rightAway)) assertTrue(at.y + closed.bud * 1.05f < size.height)
        for (open in listOf(0f, 0.3f, 0.7f, 1f)) CalibrationGeometry(size, open).run {
            assertTrue(plot.left > phone.left && plot.right < phone.right && plot.bottom < phone.bottom && plot.top >= 0)
        }
    }

    /** 声音越来越高，圈就越来越密，走远的不再画 */
    @Test
    fun `waves get closer as the sound gets higher`() {
        val early = CalibrationWaves.ages(0.5, 1.0, 10.0)
        val late = CalibrationWaves.ages(1.0, 1.0, 10.0)
        assertTrue(late.size > early.size * 2)
        val gaps = late.zipWithNext { a, b -> a - b }
        assertTrue(gaps.zipWithNext().all { (a, b) -> b < a })
        assertTrue(CalibrationWaves.ages(1.2, 1.0, 0.3).all { it <= 0.3 })
        // 声音停了以后不再有新的
        assertEquals(CalibrationWaves.ages(1.0, 1.0, 10.0).size, CalibrationWaves.ages(3.0, 1.0, 10.0).size)
    }

    @Test
    fun `a curve is drawn as far as it has come`() {
        val plot = Rect(0f, 0f, 100f, 50f)
        val path = Path()
        assertEquals(Offset(50f, 25f), curvePath(path, plot, 11, 0.5f) { 0f })
        assertEquals(Offset(100f, 0f), curvePath(path, plot, 11, 1f) { 1f })
        assertEquals(Offset(0f, 25f), curvePath(path, plot, 11, 0f) { 0f })
        // 一路往上的直线，画到哪里都在线上，不会一级一级的
        for (until in listOf(0.13f, 0.47f, 0.91f)) {
            val end = curvePath(path, plot, 11, until) { it / 10f }
            assertEquals(100f * until, end.x, 0.01f)
            assertEquals(25f - 25f * until, end.y, 0.01f)
        }
    }

    @Test
    fun `the remaining time counts down`() {
        assertEquals(26, secondsLeft(0f))
        assertEquals(1, secondsLeft(20f))
        assertEquals("three steps are played again", 5, secondsLeft(20f, CalibrationProgress(extra = 3).all))
    }
}
