package moe.ouom.neriplayer.ui.animation

import androidx.compose.ui.geometry.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 唱片中间的圆标签飞去别处：一路转正，任何时候都不能露出封面的角 */
class TurnedCoverFlightTest {
    @Test
    fun theShortWayBackToUpright() {
        assertEquals(20f, uprightTurn(20f), 0.001f)
        assertEquals(-20f, uprightTurn(340f), 0.001f)
        assertEquals(-10f, uprightTurn(-10f), 0.001f)
        assertEquals(10f, uprightTurn(730f), 0.001f)
        assertEquals(180f, abs(uprightTurn(180f)), 0.001f)
    }

    /** 框边上一圈点转回封面自己的方向以后，都要还在封面里面 */
    @Test
    fun theTurnedCoverAlwaysFillsItsFrame() {
        val side = 100f
        for (corner in listOf(0f, 8f, 24f, 40f, 50f)) for (turn in -180..180 step 5) {
            val half = side / 2f * turnedCoverScale(turn.toFloat(), corner, side)
            val angle = -turn * PI.toFloat() / 180f
            val farthest = frameEdge(side, corner).maxOf { (x, y) ->
                max(abs(x * cos(angle) - y * sin(angle)), abs(x * sin(angle) + y * cos(angle)))
            }
            assertTrue("corner $corner turned $turn: $farthest > $half", farthest <= half + 0.05f)
        }
    }

    @Test
    fun nothingIsEnlargedWithoutNeed() {
        assertEquals(1f, turnedCoverScale(0f, 8f, 100f), 0f)
        assertEquals("a circle", 1f, turnedCoverScale(33f, 50f, 100f), 0.001f)
        assertEquals("a quarter turn", 1f, turnedCoverScale(90f, 0f, 100f), 0.001f)
        assertEquals(1f, turnedCoverScale(33f, 0f, 0f), 0f)
    }

    @Test
    fun theFlightEndsAsACircleAtTheAngleOfTheRecord() {
        val state = SharedCoverFlightState()
        state.reportSource(Rect(16f, 700f, 64f, 748f), 8f, null)
        state.reportTarget(Rect(100f, 200f, 300f, 400f), 24f) { uprightTurn(350f) }
        runBlocking { state.progress.snapTo(1f) }
        val end = requireNotNull(state.currentFrame())
        assertEquals(100f, end.cornerPx, 0f)
        assertEquals(0f, end.cornerSmoothing, 0f)
        assertEquals(-10f, end.turn, 0.001f)
        runBlocking { state.progress.snapTo(0.5f) }
        assertEquals(-5f, requireNotNull(state.currentFrame()).turn, 0.001f)
        runBlocking { state.progress.snapTo(0f) }
        assertEquals("upright on the small player", 0f, requireNotNull(state.currentFrame()).turn, 0f)
    }

    @Test
    fun aSquareCoverNeverTurns() {
        val state = SharedCoverFlightState()
        state.reportSource(Rect(16f, 700f, 64f, 748f), 8f, null)
        state.reportTarget(Rect(100f, 200f, 300f, 400f), 24f)
        runBlocking { state.progress.snapTo(1f) }
        val end = requireNotNull(state.currentFrame())
        assertEquals(24f, end.cornerPx, 0f)
        assertEquals(0f, end.turn, 0f)
    }

    private fun frameEdge(side: Float, corner: Float): List<Pair<Float, Float>> {
        val half = side / 2f
        return (0 until 360).map { degrees ->
            val angle = degrees * PI.toFloat() / 180f
            val dx = cos(angle)
            val dy = sin(angle)
            val straight = half / max(abs(dx), abs(dy))
            val inner = half - corner
            val x = abs(dx * straight)
            val y = abs(dy * straight)
            if (x <= inner || y <= inner) return@map dx * straight to dy * straight
            // 落在圆角里，求射线和那段圆弧的交点
            val along = inner * (abs(dx) + abs(dy))
            val reach = along + sqrt(max(0f, along * along - 2f * inner * inner + corner * corner))
            dx * reach to dy * reach
        }
    }
}
