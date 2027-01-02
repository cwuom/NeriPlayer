package moe.ouom.neriplayer.core.player.karaoke.assets

import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val ANDROID_12 = 31

class KaraokeAcceleratorRuntimeTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `each snapdragon generation downloads the npu library built for it`() {
        val chips = mapOf("SM8550" to "v73", "SM8650" to "v75", "SM8750" to "v79", "SM8850" to "v81")

        chips.forEach { (chip, expected) ->
            val runtime = checkNotNull(KaraokeNpuCatalog.runtimeFor(profile(chip), ANDROID_12))
            assertEquals(expected, runtime.variant)
            // 处理器这边的库要排第一个，载入时只载入它
            assertEquals(listOf("libnvsnpu.so", "libnvs4-htp-$expected.so"), runtime.libraries.map { it.fileName })
            // 芯片按名字认库，两代同名的话会拿到先载入的那一份
            assertEquals("libggml-htp-$expected.so", runtime.previous?.libraries?.last()?.fileName)
        }
        assertNull(KaraokeNpuCatalog.runtime("v85"))
        assertNull(KaraokeNpuCatalog.runtimeFor(profile("SM8450"), ANDROID_12))
        assertNull(KaraokeNpuCatalog.runtimeFor(profile("MT6991"), ANDROID_12))
        assertNull(KaraokeNpuCatalog.runtimeFor(profile("SM8850"), ANDROID_12 - 1))
        assertNull(KaraokeNpuCatalog.runtimeFor(profile("SM8850", abi = null), ANDROID_12))
    }

    @Test
    fun `dimensity 9300 to 9500 phones get one runtime that waits to be chosen`() {
        val runtime = checkNotNull(KaraokeDimensityCatalog.runtimeFor(profile("MT6991"), ANDROID_12))
        assertEquals(listOf("libnvsnpu.so"), runtime.libraries.map { it.fileName })
        assertNotNull(runtime.archive)
        assertNotNull(runtime.setup)
        assertFalse(runtime.automatic)
        // 加强版的型号后面带字母
        for (chip in listOf("MT6989", "MT6989Z", "MT6993")) assertEquals(runtime, KaraokeDimensityCatalog.runtimeFor(profile(chip), ANDROID_12))
        for (chip in listOf("MT6985", "MT6897", "SM8850", "")) assertNull(KaraokeDimensityCatalog.runtimeFor(profile(chip), ANDROID_12))
        assertNull(KaraokeDimensityCatalog.runtimeFor(profile("MT6991"), ANDROID_12 - 1))
        assertNull(KaraokeDimensityCatalog.runtimeFor(profile("MT6991", abi = null), ANDROID_12))
        assertTrue(checkNotNull(KaraokeNpuCatalog.runtime("v81")).automatic)
    }

    @Test
    fun `the gpu runtime is offered to snapdragon 8 phones including those without a supported npu`() {
        val runtime = checkNotNull(KaraokeGpuCatalog.runtimeFor(profile("SM8450"), ANDROID_12))
        assertEquals(listOf("libnvsgpu.so"), runtime.libraries.map { it.fileName })
        // 清单没有它的地址，应用要自带
        assertNotNull(runtime.archive)
        assertEquals(runtime, KaraokeGpuCatalog.runtimeFor(profile("SM8850"), ANDROID_12))
        assertNull(KaraokeGpuCatalog.runtimeFor(profile("MT6991"), ANDROID_12))
        assertNull(KaraokeGpuCatalog.runtimeFor(profile("SM8450"), ANDROID_12 - 1))
        assertNull(KaraokeGpuCatalog.runtimeFor(profile("SM8450", abi = "armeabi-v7a"), ANDROID_12))
    }

    @Test
    fun `every accelerator still knows the runtime of the last release and only uses it for the ultra model`() {
        val runtimes = mapOf("SM8850" to "nvs-npu-3", "MT6991" to "nvs-mtk-1", "SM8450" to "nvs-gpu-1").map { (chip, old) ->
            old to listOfNotNull(
                KaraokeNpuCatalog.runtimeFor(profile(chip), ANDROID_12),
                KaraokeDimensityCatalog.runtimeFor(profile(chip), ANDROID_12),
                KaraokeGpuCatalog.runtimeFor(profile(chip), ANDROID_12)
            ).first()
        }
        for ((old, runtime) in runtimes) {
            val previous = checkNotNull(runtime.previous)
            assertEquals(old, previous.id)
            assertEquals(old, runtime.family)
            assertEquals(runtime.automatic, previous.automatic)
            assertEquals(runtime.variant, previous.variant)
            assertTrue(KaraokeModelTier.entries.all(runtime::computes))
            assertEquals(listOf(KaraokeModelTier.ULTRA), KaraokeModelTier.entries.filter(previous::computes))
            // 内容变了就要换版本，旧手机上的目录才不会被当成新的
            assertTrue(runtime.libraries.none { library -> previous.libraries.any { it.sha256 == library.sha256 } })
        }
    }

    @Test
    fun `a network compiled on the phone needs room in proportion to its weights`() {
        val setup = checkNotNull(KaraokeDimensityCatalog.runtimeFor(profile("MT6991"), ANDROID_12)?.setup)

        assertEquals(900.0, setup.memoryMb(210_359_392L).toDouble(), 20.0)
        assertEquals(315_539_088.0, setup.storageBytes(210_359_392L).toDouble(), 100.0)
        assertTrue(setup.memoryMb(13_292_480L) < 300)
        assertTrue(setup.storageBytes(13_292_480L) < 25_000_000L)
    }

    @Test
    fun `repeated attempts that never finish keep the npu off until it is allowed again`() {
        val file = File(folder.root, "karaoke/npu-attempts")
        KaraokeAcceleratorGuard(file).begin()
        // 只有一次时也可能是应用恰好被系统关闭
        assertFalse(KaraokeAcceleratorGuard(file).blocked)
        KaraokeAcceleratorGuard(file).begin()

        val afterRestart = KaraokeAcceleratorGuard(file)
        assertTrue(afterRestart.blocked)
        afterRestart.passed()
        assertFalse(KaraokeAcceleratorGuard(file).blocked)
    }

    @Test
    fun `an unreadable attempt record does not block the npu`() {
        val file = File(folder.root, "npu-attempts").apply { writeText("?") }

        assertFalse(KaraokeAcceleratorGuard(file).blocked)
    }

    @Test
    fun `the npu is not opened when the attempt cannot be recorded`() {
        // 上一级是文件，写不进去
        val guard = KaraokeAcceleratorGuard(File(folder.newFile("full"), "npu-attempts"))
        var opened = false

        val handle = guard.open { opened = true; 7L }

        assertEquals(0L, handle)
        assertFalse(opened)
    }

    @Test
    fun `an npu that opens stays on record until the first window is done`() {
        val file = File(folder.root, "npu-attempts")
        val guard = KaraokeAcceleratorGuard(file)

        assertEquals(0L, guard.open { 0L })
        assertFalse(file.exists())
        assertEquals(7L, guard.open { 7L })
        assertTrue(file.isFile)
    }

    private fun profile(chipset: String, abi: String? = "arm64-v8a") =
        KaraokeDeviceProfile(List(8) { 4_000_000 }, 8, 16_000, chipset, abi)
}
