package moe.ouom.neriplayer.ui.screen.host

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 从「继续播放」点开卡片后，只有真的开始播放才把卡片排到最前 */
class ContinuePlaybackOrderTest {

    @Test
    fun `playing another song counts as starting playback`() = runTest {
        val song = MutableStateFlow<String?>("old")
        val playing = MutableStateFlow(true)
        val started = async {
            playbackStartedFlow(song, playing, songBefore = "old", playingBefore = true).first { it }
        }

        runCurrent()
        assertFalse("只是点开列表不算播放", started.isCompleted)

        song.value = "new"
        runCurrent()
        assertTrue(started.await())
    }

    @Test
    fun `resuming from pause counts as starting playback`() = runTest {
        val song = MutableStateFlow<String?>("same")
        val playing = MutableStateFlow(false)
        val started = async {
            playbackStartedFlow(song, playing, songBefore = "same", playingBefore = false).first { it }
        }

        runCurrent()
        assertFalse(started.isCompleted)

        playing.value = true
        runCurrent()
        assertTrue(started.await())
    }
}
