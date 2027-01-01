package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SpatialAudioDebugTest {
    private val previous = PlayerManager.playbackPositionFlow.value

    @After
    fun restore() = play(previous)

    /** 系统会先存下一段声音再放，页面要说耳朵正听到的，不能说刚交出去的 */
    @Test
    fun `the page names the place that is heard now`() {
        val seats = listOf(0L, 1_999L, 2_000L, 4_500L, 6_001L, 8_000L).map {
            play(it)
            SpatialAudioDebug.seat
        }
        assertEquals(listOf(0, 0, 1, 2, 3, 0), seats)
    }

    private fun play(positionMs: Long) = PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, positionMs)
}
