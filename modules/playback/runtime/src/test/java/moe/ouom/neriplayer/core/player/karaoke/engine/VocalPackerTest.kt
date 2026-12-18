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
    fun `invalid frame counts and incomplete destinations are rejected without writing`() {
        val samples = floatArrayOf(0.5f, 0.5f)
        val packed = checkNotNull(VocalPacker.pack(samples, 1))
        val short = floatArrayOf(0.25f)
        assertFalse(VocalPacker.unpack(packed, short, 1))
        assertEquals(0.25f, short.single(), 0f)
        assertNull(VocalPacker.pack(short, 1))
        assertNull(VocalPacker.pack(samples, -1))
        assertNull(VocalPacker.pack(samples, 0))
    }

    @Test
    fun `the packed size stays bounded across predictor blocks and extreme stereo values`() {
        val random = Random(73)
        for (frames in listOf(1, 2, 3, 2_047, 2_048, 2_049, 4_098, 16_385)) {
            val extreme = FloatArray(frames * MODEL_CHANNELS) { if (it % 2 == 0) -8f else 8f }
            val noise = FloatArray(extreme.size) { random.nextFloat() * 16f - 8f }
            for (samples in listOf(extreme, noise)) {
                val packed = checkNotNull(VocalPacker.pack(samples, frames))
                val target = FloatArray(samples.size)
                assertTrue(VocalPacker.fitsWindow(packed.size.toLong(), frames, target.size))
                assertFalse(VocalPacker.fitsWindow(Long.MAX_VALUE, frames, target.size))
                assertTrue(VocalPacker.unpack(packed, target, frames))
                assertTrue(samples.indices.all { abs(samples[it] - target[it]) <= HALF_STEP })
                val legacy = packed.copyOf(packed.size - Int.SIZE_BYTES).also { it[3] = 0x31 }
                assertTrue(VocalPacker.unpack(legacy, target, frames))
                assertTrue(samples.indices.all { abs(samples[it] - target[it]) <= HALF_STEP })
            }
        }
    }

    @Test
    fun `valid old entries remain readable but invalid padding and trailing bytes are rejected`() {
        val silence = legacyWindow("00111110011111")
        val target = FloatArray(2)
        assertTrue(VocalPacker.unpack(silence, target, 1))
        assertFalse(VocalPacker.unpack(silence + 0, target, 1))
        assertFalse(VocalPacker.unpack(silence.also { it[it.lastIndex] = 0x7d }, target, 1))
    }

    @Test
    fun `legacy residuals cannot produce out of range stereo or invalid predictor state`() {
        val target = FloatArray(2)
        val side = "0011111"
        for (value in listOf(65_538, 131_072, 16_777_215)) {
            val middle = "0000000" + "0".repeat(24) + value.toString(2).padStart(24, '0')
            assertFalse(VocalPacker.unpack(legacyWindow(middle + side), target, 1))
        }
        assertFalse(VocalPacker.unpack(legacyWindow("0011110" + "1" + "0".repeat(30) + side), target, 1))
    }

    @Test
    fun `single bit damage in new entries is detected even for a valid looking residual`() {
        val samples = floatArrayOf(0.25f, -0.25f, 8f, -8f, -8f, 8f)
        val target = FloatArray(samples.size)
        val packed = checkNotNull(VocalPacker.pack(samples, 3))
        assertTrue(VocalPacker.unpack(packed, target, 3))
        assertTrue(samples.contentEquals(target))
        for (index in packed.indices) {
            val broken = packed.copyOf()
            broken[index] = (broken[index].toInt() xor 1).toByte()
            assertFalse("byte $index", VocalPacker.unpack(broken, target, 3))
        }
    }

    private fun legacyWindow(bits: String): ByteArray {
        val header = byteArrayOf(0x4e, 0x56, 0x52, 0x31, 0, 0, 0, 1)
        return header + bits.chunked(8).map { it.padEnd(8, '0').toInt(2).toByte() }.toByteArray()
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
