package moe.ouom.neriplayer.mod.ui

import kotlin.math.abs
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverMotionTest {
    private fun CoverMotion.at(place: Float) = CoverPose().also { pose(place, it) }

    private fun CoverPose.values() = listOf(x, y, scale, rotate, rotateX, rotateY, alpha)

    private fun styles() = CoverStyle.entries.associateWith { CoverMotion(ModCoverMotion(it.id)) }

    @Test
    fun aRestingCoverIsLeftAloneInEveryStyle() {
        for ((style, motion) in styles()) {
            assertEquals(style.id, CoverPose().values(), motion.at(0f).values())
            assertTrue("${style.id} spans ${motion.span}", motion.span in 0.4f..1.5f)
        }
    }

    @Test
    fun noStyleJumpsBetweenTwoFrames() {
        for ((style, motion) in styles()) {
            var before = motion.at(-2f)
            var place = -2f
            while (place < 2f) {
                place += STEP
                val now = motion.at(place)
                // 透明度可以突然变，那时封面被另一张挡着，或者正好侧面朝人
                val moved = before.values().dropLast(1).zip(now.values().dropLast(1)) { a, b -> abs(a - b) }
                assertTrue("${style.id} at $place moved by $moved", moved[0] < 0.02f && moved[1] < 0.02f && moved[2] < 0.02f)
                assertTrue("${style.id} at $place turned by $moved", moved.drop(3).all { it < 2f })
                assertTrue("${style.id} at $place", now.alpha in 0f..1f && now.scale > 0f)
                before = now
            }
        }
    }

    @Test
    fun onlyTheStyleThatSaysSoShowsTheOtherSongsAtRest() {
        for ((style, motion) in styles()) for (side in listOf(-1f, 1f)) {
            val seen = motion.at(side).alpha
            if (style == CoverStyle.Flow) assertTrue(seen > 0.5f) else assertEquals(style.id, 0f, seen, 0f)
            assertEquals("${style.id}: the one after that is out of sight", 0f, motion.at(side * 2f).alpha, 0f)
        }
    }

    @Test
    fun theCoverStaysUnderTheFinger() {
        val motion = CoverMotion(ModCoverMotion("slide"))
        assertEquals(1.2f, motion.span, 0.001f)
        for (place in listOf(-0.9f, -0.35f, 0.1f, 0.5f, 0.99f)) assertEquals(place * 1.2f, motion.at(place).x, 0.002f)
        assertEquals("a cover that turns in place follows its own width", 1f, CoverMotion(ModCoverMotion("fade")).span, 0f)
    }

    @Test
    fun oneSideIsMirroredAndTwoSidesAreKept() {
        val right = ModCoverPose(1f, x = 1f, y = 0.2f, rotate = 8f, rotateX = 5f, rotateY = 30f, alpha = 0.5f, pivotX = 0f)
        val mirrored = CoverMotion(ModCoverMotion(poses = listOf(right)))
        assertEquals(listOf(1f, 0.2f, 1f, 8f, 5f, 30f, 0.5f), mirrored.at(1f).values())
        assertEquals(listOf(-1f, 0.2f, 1f, -8f, 5f, -30f, 0.5f), mirrored.at(-1f).values())
        assertEquals(0f to 1f, mirrored.at(0.4f).pivotX to mirrored.at(-0.4f).pivotX)

        val left = ModCoverPose(-1f, scale = 0.5f)
        val both = CoverMotion(ModCoverMotion(poses = listOf(right, left), top = "next"))
        assertEquals(0f to 0.5f, both.at(-1f).let { it.x to it.scale })
        assertEquals(CoverTop.Next, both.top)
        assertEquals(CoverTop.Near, mirrored.top)
        assertEquals(CoverTop.Previous, CoverMotion(ModCoverMotion("stack")).top)
    }

    @Test
    fun theCurveIsRoundAtRestAndNeverOvershoots() {
        val motion = CoverMotion(ModCoverMotion(poses = listOf(ModCoverPose(0.4f, scale = 0.6f), ModCoverPose(1f, scale = 0.5f, alpha = 0f))))
        assertTrue("no corner where the cover rests", 1f - motion.at(0.01f).scale < 0.001f)
        var place = 0f
        var before = 1f
        while (place < 1f) {
            place += STEP
            val scale = motion.at(place).scale
            assertTrue("$scale after $before at $place", scale <= before + 1e-5f && scale >= 0.5f - 1e-5f)
            before = scale
        }
    }

    @Test
    fun numbersTheScriptShouldNotSendAreHarmless() {
        val odd = ModCoverMotion(
            style = "some-later-style", stiffness = Float.NaN, damping = 99f, top = "?",
            poses = listOf(ModCoverPose(0f, x = 9f), ModCoverPose(7f, x = 9f), ModCoverPose(1f, x = Float.NaN))
        )
        val motion = CoverMotion(odd)
        assertEquals(CoverMotion(ModCoverMotion("slide")).at(0.6f).values(), motion.at(0.6f).values())
        assertEquals(CoverMotion.STIFFNESS to 2f, motion.stiffness to motion.damping)
        val many = CoverMotion(ModCoverMotion(poses = List(40) { ModCoverPose(0.01f * (it + 1), x = it.toFloat()) }))
        assertTrue(many.at(1f).values().all(Float::isFinite))
    }

    private companion object {
        /** 弹簧最快时，120 Hz 屏幕上一帧走过的距离大约是这么多张的好几倍，这里取得更细 */
        const val STEP = 0.005f
    }
}
