package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.PhoneEdge
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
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
        assertEquals(0f, (card.phone.topLeft - Offset(0f, size.height * 0.14f)).getDistance(), 0.01f)
        assertEquals(0f, (card.phone.bottomRight - Offset(size.width, size.height * 0.86f)).getDistance(), 0.01f)
        // 飘着的两只也整只都在画面里，柄不会被底边切掉
        for (at in listOf(closed.leftAway, closed.rightAway)) assertTrue(at.y + closed.bud * 1.05f < size.height)
        for (open in listOf(0f, 0.3f, 0.7f, 1f)) CalibrationGeometry(size, open).run {
            assertTrue(plot.left > phone.left && plot.right < phone.right && plot.bottom < phone.bottom && plot.top >= 0)
        }
    }

    /** 贴着边缘滑：出声口一直在手机的边上，也一直正对着手机 */
    @Test
    fun `the earbud slides along the edge of the phone`() {
        val geometry = CalibrationGeometry(size, 0f)
        assertEquals(geometry.microphone, geometry.edgeAt(0f).first)
        assertEquals(0f, geometry.edgeAt(0f).second, 0f)
        for (way in listOf(-1f, 1f)) {
            val places = List(50) { geometry.edgeAt(way * it / 49f) }
            val (end, turned) = places.last()
            assertEquals(if (way < 0) geometry.phone.left else geometry.phone.right, end.x, 0.5f)
            assertTrue(end.y in 0f..geometry.phone.bottom - size.height * 0.2f)
            assertEquals(-way * 90f, turned, 0.5f)
            assertTrue("no jumps", places.zipWithNext().all { (a, b) -> (a.first - b.first).getDistance() < size.width * 0.03f })
        }
    }

    /** 麦克风在哪条边，耳机就从哪边贴过来；整只都在画面里，量完以后都是同一张卡片 */
    @Test
    fun `the picture turns to the edge where the microphone is`() {
        val card = CalibrationGeometry(size, 1f)
        for ((edge, towards) in mapOf(PhoneEdge.BOTTOM to Offset(0f, 1f), PhoneEdge.TOP to Offset(0f, -1f), PhoneEdge.LEFT to Offset(-1f, 0f), PhoneEdge.RIGHT to Offset(1f, 0f))) {
            val closed = CalibrationGeometry(size, 0f, MicrophonePlace(edge))
            val hole = closed.onScreen(closed.microphone)
            val body = closed.onScreen(closed.microphone + Offset(0f, closed.bud)) - hole
            assertEquals("$edge", towards, body / closed.bud)
            val whole = hole + towards * (closed.bud * 1.05f)
            assertTrue("$edge $whole", whole.x in 0f..size.width && whole.y in 0f..size.height)
            assertTrue("$edge ${closed.plot}", closed.plot.width > size.width * 0.2f && closed.plot.height > size.height * 0.2f)
            assertTrue("$edge ring", closed.plot.inflate(closed.ringRadius).contains(closed.onScreen(closed.ring)))
            val opened = CalibrationGeometry(size, 1f, MicrophonePlace(edge))
            for ((a, b) in listOf(card.plot.topLeft to opened.plot.topLeft, card.plot.bottomRight to opened.plot.bottomRight)) assertEquals("$edge", 0f, (a - b).getDistance(), 0.01f)
        }
    }

    /** 正对着屏幕看，偏左的麦克风在哪条边上都画在左边，偏上的画在上面 */
    @Test
    fun `a microphone off the middle is drawn where it is`() {
        fun hole(edge: PhoneEdge, along: Float) = CalibrationGeometry(size, 0f, MicrophonePlace(edge, along)).run { onScreen(microphone) }
        for (edge in listOf(PhoneEdge.BOTTOM, PhoneEdge.TOP)) assertTrue("$edge", hole(edge, 0.1f).x < hole(edge, 0.9f).x - 50)
        for (edge in listOf(PhoneEdge.LEFT, PhoneEdge.RIGHT)) assertTrue("$edge", hole(edge, 0.1f).y < hole(edge, 0.9f).y - 50)
    }

    /** 找麦克风时屏幕左上角曾经多出一截横线 */
    @Test
    fun `curves are only drawn once it really measures`() {
        for (round in CalibrationRound.entries) assertEquals("$round", round != CalibrationRound.TRY, isDrawing(CalibrationPhase.MEASURING, CalibrationProgress(round = round)))
        for (phase in listOf(CalibrationPhase.READY, CalibrationPhase.DONE)) assertEquals(false, isDrawing(phase, CalibrationProgress(round = CalibrationRound.FIRST)))
    }

    @Test
    fun `each hint has its own picture`() {
        fun act(hint: CalibrationHint) = actOf(CalibrationPhase.MEASURING, CalibrationProgress(round = CalibrationRound.TRY, hint = hint))
        assertEquals(CalibrationAct.SHOW, actOf(CalibrationPhase.READY, CalibrationProgress()))
        assertEquals(CalibrationAct.REVEAL, actOf(CalibrationPhase.DONE, CalibrationProgress()))
        assertEquals(CalibrationAct.LISTEN, actOf(CalibrationPhase.MEASURING, CalibrationProgress(round = CalibrationRound.CHECK)))
        assertEquals(
            listOf(CalibrationAct.LOOP, CalibrationAct.NUDGE, CalibrationAct.BACK, CalibrationAct.STAY, CalibrationAct.AGAIN, CalibrationAct.FOUND, CalibrationAct.LISTEN),
            listOf(CalibrationHint.LOOP, CalibrationHint.CLOSER, CalibrationHint.BACK, CalibrationHint.HOLD, CalibrationHint.WRONG_SIDE, CalibrationHint.FOUND, CalibrationHint.TRYING).map(::act)
        )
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
