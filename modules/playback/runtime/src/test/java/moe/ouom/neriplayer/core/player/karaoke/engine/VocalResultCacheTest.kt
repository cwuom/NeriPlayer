package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorRuntime
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDimensityCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeGpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class VocalResultCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "vocals") }
    private val target = FloatArray(FRAMES * MODEL_CHANNELS)

    @Test
    fun `a stored result is found again after a restart`() {
        val first = cache()
        assertFalse(first.hasResults)
        assertFalse(first.load("a", target, FRAMES))

        first.save("a", noise(1), FRAMES)

        assertTrue(first.hasResults)
        val restarted = cache()
        assertTrue(restarted.hasResults)
        assertTrue(restarted.load("a", target, FRAMES))
        assertEquals(noise(1)[10], target[10], 1e-3f)
    }

    @Test
    fun `phones with plenty of storage keep more results`() {
        val gigabyte = 1L shl 30

        assertEquals(gigabyte / 4, vocalCacheLimit(freeBytes = 2 * gigabyte))
        assertEquals(gigabyte / 2, vocalCacheLimit(freeBytes = 16 * gigabyte))
        assertEquals(gigabyte, vocalCacheLimit(freeBytes = 600 * gigabyte))
    }

    @Test
    fun `the oldest unused results go first when space runs out`() {
        val size = fileSize()
        val cache = cache(limitBytes = size * 2 + size / 2)
        cache.save("a", noise(1), FRAMES)
        cache.save("b", noise(1), FRAMES)
        assertTrue(cache.load("a", target, FRAMES))

        cache.save("c", noise(1), FRAMES)

        assertFalse(cache.load("b", target, FRAMES))
        assertTrue(cache.load("a", target, FRAMES))
        assertTrue(cache.load("c", target, FRAMES))
        assertEquals(2, directory.list()?.size)
    }

    @Test
    fun `results removed or damaged by others are computed again`() {
        val cache = cache()
        cache.save("gone", noise(1), FRAMES)
        cache.save("broken", noise(2), FRAMES)
        File(directory, "gone.vocal").delete()
        File(directory, "broken.vocal").writeText("x")

        assertFalse(cache.load("gone", target, FRAMES))
        assertFalse(cache.load("broken", target, FRAMES))

        assertFalse(cache.hasResults)
        assertFalse(File(directory, "broken.vocal").exists())
        cache.save("gone", noise(1), FRAMES)
        assertTrue(cache.load("gone", target, FRAMES))
    }

    @Test
    fun `a file growing after indexing becomes a miss and can be replaced`() {
        val cache = cache()
        cache.save("a", noise(1), FRAMES)
        val file = File(directory, "a.vocal")
        file.appendBytes(ByteArray(16_384))
        assertFalse(cache.load("a", target, FRAMES))
        assertFalse(cache.hasResults)
        assertFalse(file.exists())
        cache.save("a", noise(2), FRAMES)
        assertTrue(cache.load("a", target, FRAMES))
    }

    @Test
    fun `unavailable storage cannot fail the separator and later writes still work`() {
        var denied = true
        val cache = VocalResultCache(directory, reservedBytes = 0L) {
            if (denied) throw SecurityException("storage unavailable")
            1L shl 30
        }
        cache.save("a", noise(1), FRAMES)
        assertFalse(cache.hasResults)
        denied = false
        cache.save("a", noise(1), FRAMES)
        assertTrue(cache.load("a", target, FRAMES))
    }

    @Test
    fun `a seek or disabling reuse before the write cancels publication`() {
        var wanted = true
        val cache = VocalResultCache(directory, reservedBytes = 0L) {
            wanted = false
            1L shl 30
        }
        cache.save("a", noise(1), FRAMES) { wanted }
        assertFalse(cache.hasResults)
        assertFalse(File(directory, "a.vocal").exists())
        assertFalse(File(directory, "a.tmp").exists())
    }

    @Test
    fun `nothing is written when storage is nearly full or the result is invalid`() {
        val full = VocalResultCache(directory, reservedBytes = 1_000L) { 1_000L }
        full.save("a", noise(1), FRAMES)
        cache().save("b", FloatArray(FRAMES * MODEL_CHANNELS) { Float.NaN }, FRAMES)

        assertFalse(cache().hasResults)
    }

    @Test
    fun `a late clearing keeps the results when saving was turned on again`() {
        val cache = cache()
        cache.save("a", noise(1), FRAMES)

        cache.clear { true }
        assertTrue(cache.load("a", target, FRAMES))

        cache.clear { false }
        assertFalse(cache.hasResults)
    }

    @Test
    fun `files left behind by an interrupted write are removed`() {
        cache().save("a", noise(1), FRAMES)
        val unfinished = File(directory, "b.tmp").apply { writeText("half") }

        assertTrue(cache().hasResults)

        assertFalse(unfinished.exists())
        assertEquals(1, directory.list()?.size)
    }

    @Test
    fun `a directory that cannot be created is ignored`() {
        directory.writeText("a file is in the way")
        val cache = cache()

        cache.save("a", noise(1), FRAMES)

        assertFalse(cache.hasResults)
    }

    @Test
    fun `clearing deletes everything and storing works again`() {
        val cache = cache()
        cache.save("a", noise(1), FRAMES)

        cache.clear()

        assertFalse(cache.hasResults)
        assertFalse(directory.exists())
        cache.save("a", noise(1), FRAMES)
        assertTrue(cache.load("a", target, FRAMES))
    }

    @Test
    fun `a result finished after saving was turned off leaves nothing behind`() {
        val cache = cache()
        var wanted = true
        cache.save("a", noise(1), FRAMES) { wanted }
        wanted = false
        cache.clear()

        cache.save("b", noise(2), FRAMES) { wanted }

        assertFalse(cache.hasResults)
        assertFalse(directory.exists())
    }

    @Test
    fun `the key depends on everything that changes the result`() {
        val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
        val model = KaraokeModelSpec("m", File("abc-m.pte"), KaraokeStftLayout(), File("runtime"))
        val pcm = ByteArray(64) { it.toByte() }
        fun work(frames: Int, start: Long = 0L) =
            KaraokeWork(generation = 0, step = VocalStreamAssembler.Step.Run(start, frames, last = false), sourceFrames = frames)
        val key = vocalResultKey(model, format, work(8), pcm)

        // 同一段内容在歌曲的哪个位置、用哪个模型 id 都不影响结果
        assertEquals(key, vocalResultKey(model.copy(id = "renamed"), format, work(8, start = 99L), pcm))
        // 窗口之外的残留数据不参与
        assertEquals(key, vocalResultKey(model, format, work(8), pcm.copyOf().also { it[40] = 0 }))
        assertNotEquals(key, vocalResultKey(model, format, work(8), pcm.copyOf().also { it[5] = 0 }))
        assertNotEquals(key, vocalResultKey(model, format, work(7), pcm))
        assertNotEquals(key, vocalResultKey(model.copy(file = File("def-m.pte")), format, work(8), pcm))
        // 同一份权重在两种处理器上算出来的也略有差别
        val onNpu = model.copy(accelerated = accelerated(checkNotNull(KaraokeNpuCatalog.runtime("v81"))))
        fun phone(chip: String) = KaraokeDeviceProfile(List(8) { 4_000_000 }, 8, 16_000, chip, "arm64-v8a")
        val onGpu = model.copy(accelerated = accelerated(checkNotNull(KaraokeGpuCatalog.runtimeFor(phone("SM8450"), sdk = 31))))
        val onDimensity = model.copy(accelerated = accelerated(checkNotNull(KaraokeDimensityCatalog.runtimeFor(phone("MT6991"), sdk = 31))))
        assertEquals(4, (listOf(onNpu, onGpu, onDimensity).map { vocalResultKey(it, format, work(8), pcm) } + key).toSet().size)
        // 换了新一代的运行库，以前保存的结果接着用
        for (spec in listOf(onNpu, onGpu, onDimensity)) {
            val before = spec.copy(accelerated = accelerated(checkNotNull(spec.accelerated?.runtime?.previous)))
            assertEquals(vocalResultKey(before, format, work(8), pcm), vocalResultKey(spec, format, work(8), pcm))
        }
        assertNotEquals(key, vocalResultKey(model.copy(layout = model.layout.copy(fftSize = 8_192)), format, work(8), pcm))
        val faster = checkNotNull(KaraokePcmFormat.of(48_000, 2, C.ENCODING_PCM_16BIT))
        assertNotEquals(key, vocalResultKey(model, faster, work(8), pcm))
    }

    private fun accelerated(runtime: KaraokeAcceleratorRuntime) = KaraokeAcceleratorSpec(File("ef-m.gguf"), File("runtime"), runtime)

    private fun cache(limitBytes: Long = 1L shl 20) = VocalResultCache(directory, { limitBytes }, reservedBytes = 0L) { 1L shl 30 }

    private fun fileSize(): Long = checkNotNull(VocalPacker.pack(noise(1), FRAMES)).size.toLong()

    private fun noise(seed: Int): FloatArray {
        val random = Random(seed)
        return FloatArray(FRAMES * MODEL_CHANNELS) { random.nextFloat() - 0.5f }
    }

    private companion object {
        const val FRAMES = 500
    }
}
