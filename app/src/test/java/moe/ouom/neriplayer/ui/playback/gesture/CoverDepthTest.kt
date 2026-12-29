package moe.ouom.neriplayer.ui.playback.gesture

import kotlin.math.abs
import kotlin.math.cos
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 封面和唱片自己的两套动效，只看数，不画 */
class CoverDepthTest {
    private val motions = mapOf("cover" to TurntableMotion, "record" to VinylMotion)

    private fun CoverMotion.at(place: Float) = CoverPose().also { pose(place, it) }

    private fun CoverPose.values() = listOf(x, y, scale, rotate, rotateX, rotateY, alpha)

    @Test
    fun `one cover is seen at rest and it is not changed at all`() {
        for ((name, motion) in motions) {
            assertEquals(name, CoverPose().values(), motion.at(0f).values())
            for (side in listOf(-1f, 1f)) assertEquals(name, 0f, motion.at(side).alpha, 0f)
        }
    }

    @Test
    fun `leaving means smaller, further out and turned away, without a step back`() {
        for ((name, motion) in motions) {
            var before = motion.at(0f)
            for (step in 1..100) {
                val now = motion.at(step / 100f)
                assertTrue("$name at $step", now.x > before.x && now.scale <= before.scale + TINY && now.rotateY >= before.rotateY - TINY && now.alpha <= before.alpha + TINY)
                assertTrue("$name jumps at $step", now.x - before.x < 0.03f && before.scale - now.scale < 0.01f && now.rotateY - before.rotateY < 2f)
                val mirror = motion.at(step / -100f)
                val opposite = listOf(-mirror.x, mirror.scale, -mirror.rotateY, mirror.alpha)
                listOf(now.x, now.scale, now.rotateY, now.alpha).zip(opposite) { right, left -> assertEquals("$name at $step", right, left, 0.001f) }
                before = now
            }
            assertTrue("$name turns enough to look solid", before.rotateY > 35f && before.scale < 0.8f)
        }
    }

    /** 弹簧到位时会冲过头一点点，再下一首不能跟着露出来 */
    @Test
    fun `the cover after the next one stays out of sight when the spring runs over`() {
        for ((name, motion) in motions) {
            var place = -0.85f
            var speed = 9f
            var furthest = 0f
            repeat(4_000) {
                speed += (-motion.stiffness * place - 2f * motion.damping * kotlin.math.sqrt(motion.stiffness) * speed) / 2_000f
                place += speed / 2_000f
                furthest = maxOf(furthest, place)
            }
            assertTrue("$name shows ${motion.at(1f - furthest).alpha} after running over by $furthest", motion.at(1f - furthest).alpha < 0.12f)
        }
    }

    @Test
    fun `two covers side by side never run into each other`() {
        for ((name, motion) in motions) for (step in 5..95) {
            val left = motion.at(step / 100f - 1f)
            val right = motion.at(step / 100f)
            val room = right.x - left.x - (left.width() + right.width()) / 2f
            assertTrue("$name at $step: $room", room > 0f)
        }
    }

    private fun CoverPose.width() = scale * cos(abs(rotateY) * Math.PI.toFloat() / 180f)

    private companion object {
        const val TINY = 1e-5f
    }
}
