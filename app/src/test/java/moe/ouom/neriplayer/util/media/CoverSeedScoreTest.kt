package moe.ouom.neriplayer.util.media

import kotlin.random.Random
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverSeedScoreTest {
    private fun hue(argb: Int): Float {
        val hsv = FloatArray(3)
        java.awt.Color.RGBtoHSB((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, hsv)
        return hsv[0] * 360f
    }

    /** 模拟一张绿色草地封面，带小块高饱和红色点缀和少量浅色人物 */
    private fun grassCoverWithRedGuitar(redShare: Double): IntArray {
        val random = Random(1)
        return IntArray(96 * 96) { index ->
            val roll = random.nextDouble()
            when {
                roll < redShare -> 0xFFD0202A.toInt()
                roll < redShare + 0.12 -> 0xFFE8E4DC.toInt()
                else -> {
                    // 草地有明暗变化，避免整块单色
                    val g = 150 + (index * 7 % 60)
                    (0xFF shl 24) or (90 shl 16) or (g shl 8) or 60
                }
            }
        }
    }

    @Test
    fun `small vivid accent does not override the dominant cover colour`() {
        listOf(0.02, 0.04, 0.06).forEach { share ->
            val seed = scoreCoverSeedArgb(grassCoverWithRedGuitar(share))
            val seedHue = hue(requireNotNull(seed))
            assertTrue("red share $share picked hue $seedHue", seedHue in 70f..160f)
        }
    }

    @Test
    fun `colour that really dominates still wins`() {
        val seed = scoreCoverSeedArgb(grassCoverWithRedGuitar(0.6))
        val seedHue = hue(requireNotNull(seed))
        assertTrue("dominant red should win, got $seedHue", seedHue < 20f || seedHue > 340f)
    }

    @Test
    fun `grayscale covers have no trustworthy seed`() {
        val random = Random(2)
        val gray = IntArray(96 * 96) {
            val v = random.nextInt(30, 220)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        assertNull(scoreCoverSeedArgb(gray))
    }
}
