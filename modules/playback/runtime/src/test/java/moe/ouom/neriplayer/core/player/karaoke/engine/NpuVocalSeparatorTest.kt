package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeNpuSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NpuVocalSeparatorTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `running out of memory is reported as a failed load before the npu is opened`() {
        val attempts = File(folder.root, "npu-attempts")
        val npu = KaraokeNpuSpec(File("m.gguf"), File("npu"), "v81")
        val layout = KaraokeStftLayout(fftSize = 2048, hop = 441, bins = 1025, frames = 8)

        val separator = NpuVocalSeparator.load(npu, layout, KaraokeNpuGuard(attempts)) { throw OutOfMemoryError("test") }

        assertNull(separator)
        assertFalse(attempts.exists())
    }
}
