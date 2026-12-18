package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeNpuSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NpuVocalSeparatorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val npu = KaraokeNpuSpec(File("m.gguf"), File("npu"), "v81")
    private val layout = KaraokeStftLayout(fftSize = 2048, hop = 441, bins = 1025, frames = 8)

    @Test
    fun `running out of memory is reported as a failed load before the npu is opened`() {
        val attempts = File(folder.root, "npu-attempts")

        val separator = NpuVocalSeparator.load(npu, layout, KaraokeNpuGuard(attempts)) { throw OutOfMemoryError("test") }

        assertNull(separator)
        assertFalse(attempts.exists())
    }

    @Test
    fun `loading the npu runtime is recorded as part of the attempt`() {
        val attempts = File(folder.root, "npu-attempts")
        var recorded = ""

        val separator = NpuVocalSeparator.load(npu, layout, KaraokeNpuGuard(attempts), prepare = {
            recorded = attempts.readText()
            false
        })

        assertNull(separator)
        assertEquals("1", recorded)
        // 载入失败是好好返回的，没有让应用退出，不留记录
        assertFalse(attempts.exists())
    }
}
