package moe.ouom.neriplayer.core.player.spatial.sink

import moe.ouom.neriplayer.core.player.spatial.values
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SurroundRendererTest {
    /** 各家系统怎么渲染不知道，耳机没校准过就不补音色；应用自己渲染时知道，总是补足 */
    @Test
    fun `tone is only corrected where the rendering is known`() {
        val mine = SpatialTaste(voice = 2f, tone = 0.5f, room = 0.5f)
        assertEquals(0f, mine.heardBy(SpatialRoute.SYSTEM, calibrated = false).values()[TONE])
        assertEquals(0.5f, mine.heardBy(SpatialRoute.SYSTEM, calibrated = true).values()[TONE])
        assertEquals(1f, SpatialTaste().heardBy(SpatialRoute.SYSTEM, calibrated = true).values()[TONE])
        for (calibrated in listOf(false, true)) {
            assertArrayEquals(mine.copy(tone = 1f).values(), mine.heardBy(SpatialRoute.APP, calibrated).values(), 0f)
        }
    }

    private companion object {
        /** 核心库里音色校正排在第几个 */
        const val TONE = 12
    }
}
