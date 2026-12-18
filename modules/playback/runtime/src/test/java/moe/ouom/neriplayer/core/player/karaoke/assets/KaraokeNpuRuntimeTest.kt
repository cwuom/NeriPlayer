package moe.ouom.neriplayer.core.player.karaoke.assets

import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val ANDROID_12 = 31

class KaraokeNpuRuntimeTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `each snapdragon generation downloads the npu library built for it`() {
        val chips = mapOf("SM8550" to "v73", "SM8650" to "v75", "SM8750" to "v79", "SM8850" to "v81")

        chips.forEach { (chip, expected) ->
            val architecture = KaraokeNpuCatalog.architectureFor(profile(chip), ANDROID_12)
            assertEquals(expected, architecture)
            val names = checkNotNull(KaraokeNpuCatalog.librariesFor(expected)).map { it.fileName }
            // 处理器这边的库要排第一个，载入时只载入它
            assertEquals(listOf("libnvsnpu.so", "libggml-htp-$expected.so"), names)
        }
        assertNull(KaraokeNpuCatalog.librariesFor("v85"))
        assertNull(KaraokeNpuCatalog.architectureFor(profile("SM8450"), ANDROID_12))
        assertNull(KaraokeNpuCatalog.architectureFor(profile("MT6991"), ANDROID_12))
        assertNull(KaraokeNpuCatalog.architectureFor(profile("SM8850"), ANDROID_12 - 1))
        assertNull(KaraokeNpuCatalog.architectureFor(profile("SM8850", abi = null), ANDROID_12))
    }

    @Test
    fun `repeated attempts that never finish keep the npu off until it is allowed again`() {
        val file = File(folder.root, "karaoke/npu-attempts")
        KaraokeNpuGuard(file).begin()
        // 只有一次时也可能是应用恰好被系统关闭
        assertFalse(KaraokeNpuGuard(file).blocked)
        KaraokeNpuGuard(file).begin()

        val afterRestart = KaraokeNpuGuard(file)
        assertTrue(afterRestart.blocked)
        afterRestart.passed()
        assertFalse(KaraokeNpuGuard(file).blocked)
    }

    @Test
    fun `an unreadable attempt record does not block the npu`() {
        val file = File(folder.root, "npu-attempts").apply { writeText("?") }

        assertFalse(KaraokeNpuGuard(file).blocked)
    }

    @Test
    fun `the npu is not opened when the attempt cannot be recorded`() {
        // 上一级是文件，写不进去
        val guard = KaraokeNpuGuard(File(folder.newFile("full"), "npu-attempts"))
        var opened = false

        val handle = guard.open { opened = true; 7L }

        assertEquals(0L, handle)
        assertFalse(opened)
    }

    @Test
    fun `an npu that opens stays on record until the first window is done`() {
        val file = File(folder.root, "npu-attempts")
        val guard = KaraokeNpuGuard(file)

        assertEquals(0L, guard.open { 0L })
        assertFalse(file.exists())
        assertEquals(7L, guard.open { 7L })
        assertTrue(file.isFile)
    }

    private fun profile(chipset: String, abi: String? = "arm64-v8a") =
        KaraokeDeviceProfile(List(8) { 4_000_000 }, 8, 16_000, chipset, abi)
}
