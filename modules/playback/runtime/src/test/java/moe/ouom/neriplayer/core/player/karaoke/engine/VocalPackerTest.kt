package moe.ouom.neriplayer.core.player.karaoke.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class VocalPackerTest {
    @Test
    fun `audio survives packing within half a quantization step`() {
        val samples = voice(frames = 5_000)
        val restored = FloatArray(samples.size)

        val packed = checkNotNull(VocalPacker.pack(samples, 5_000))

        assertTrue(VocalPacker.unpack(packed, restored, 5_000))
        assertTrue(samples.indices.maxOf { abs(samples[it] - restored[it]) } <= HALF_STEP)
        assertTrue("packed to ${packed.size} bytes", packed.size < 5_000 * 2 * Short.SIZE_BYTES / 2)
    }

    @Test
    fun `packing the restored audio again changes nothing`() {
        val first = FloatArray(6_000)
        assertTrue(VocalPacker.unpack(checkNotNull(VocalPacker.pack(voice(3_000), 3_000)), first, 3_000))
        val second = FloatArray(6_000)

        assertTrue(VocalPacker.unpack(checkNotNull(VocalPacker.pack(first, 3_000)), second, 3_000))

        assertTrue(first.contentEquals(second))
    }

    @Test
    fun `silence takes almost no space`() {
        val packed = checkNotNull(VocalPacker.pack(FloatArray(400_000), 200_000))

        assertTrue("packed to ${packed.size} bytes", packed.size < 300)
    }

    @Test
    fun `loud noise and sudden peaks are kept`() {
        val random = Random(7)
        val samples = FloatArray(8_200) { if (it % 2_500 == 0) 7.9f else random.nextFloat() * 1e-3f }
        samples[8_199] = -7.9f
        samples[1] = 20f
        val restored = FloatArray(samples.size)

        assertTrue(VocalPacker.unpack(checkNotNull(VocalPacker.pack(samples, 4_100)), restored, 4_100))

        assertEquals(8f, restored[1], HALF_STEP)
        assertTrue(samples.indices.filter { it != 1 }.maxOf { abs(samples[it] - restored[it]) } <= HALF_STEP)
    }

    @Test
    fun `only the requested frames are stored`() {
        val samples = voice(frames = 100).also { it.fill(Float.NaN, 20) }
        val restored = FloatArray(samples.size)

        assertTrue(VocalPacker.unpack(checkNotNull(VocalPacker.pack(samples, 10)), restored, 10))

        assertEquals(0f, restored[20], 0f)
        assertNull(VocalPacker.pack(samples, 11))
    }

    @Test
    fun `damaged data is rejected`() {
        val packed = checkNotNull(VocalPacker.pack(voice(3_000), 3_000))
        val target = FloatArray(6_000)

        assertFalse(VocalPacker.unpack(packed.copyOf(packed.size / 2), target, 3_000))
        assertFalse(VocalPacker.unpack(packed, target, 2_999))
        assertFalse(VocalPacker.unpack(ByteArray(0), target, 3_000))
        assertFalse(VocalPacker.unpack(packed.copyOf().also { it[0] = 0 }, target, 3_000))
    }

    private fun voice(frames: Int) = FloatArray(frames * MODEL_CHANNELS) {
        val time = it / MODEL_CHANNELS / 44_100.0
        (0.3 * sin(2 * PI * 220 * time) + 0.05 * sin(2 * PI * 3_100 * time + it % MODEL_CHANNELS)).toFloat()
    }

    private companion object {
        const val HALF_STEP = 0.5f / 4096f + 1e-6f
    }
}
