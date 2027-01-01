package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeGpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AcceleratedVocalSeparatorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val npu = KaraokeAcceleratorSpec(File("m.gguf"), File("npu"), checkNotNull(KaraokeNpuCatalog.runtime("v81")))
    private val layout = KaraokeStftLayout(fftSize = 2048, hop = 441, bins = 1025, frames = 8)

    @Test
    fun `running out of memory is reported as a failed load before the npu is opened`() {
        val attempts = File(folder.root, "npu-attempts")

        val separator = AcceleratedVocalSeparator.load(npu, layout, KaraokeAcceleratorGuard(attempts)) { throw OutOfMemoryError("test") }

        assertNull(separator)
        assertFalse(attempts.exists())
    }

    @Test
    fun `each generation of the runtime is entered through its own class`() {
        val phone = KaraokeDeviceProfile(List(8) { 4_000_000 }, 8, 16_000, "SM8850", "arm64-v8a")
        val gpu = checkNotNull(KaraokeGpuCatalog.runtimeFor(phone, sdk = 31))

        // 两代可能先后载入同一个进程，同名的入口会落到先载入的那一份里
        assertEquals(
            listOf(NpuNetworkNativeBridge, NpuVocalNativeBridge, GpuNetworkNativeBridge, GpuVocalNativeBridge),
            (npu.runtime.versions + gpu.versions).map(VocalNetworkBridge::of)
        )
    }

    @Test
    fun `loading the npu runtime is recorded as part of the attempt`() {
        val attempts = File(folder.root, "npu-attempts")
        var recorded = ""

        val separator = AcceleratedVocalSeparator.load(npu, layout, KaraokeAcceleratorGuard(attempts), prepare = {
            recorded = attempts.readText()
            false
        })

        assertNull(separator)
        assertEquals("1", recorded)
        // 载入失败是好好返回的，没有让应用退出，不留记录
        assertFalse(attempts.exists())
    }
}
