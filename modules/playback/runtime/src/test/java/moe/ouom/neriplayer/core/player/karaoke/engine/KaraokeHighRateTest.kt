package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 88.2 kHz 及以上的歌：降到模型的采样率分离，再换算回来混音 */
class KaraokeHighRateTest {
    private val window = 16_384
    private val hop = 14_000
    private val accompanimentOnly = KaraokeMixTarget(wet = true, gains = MixGains(0f, 1f), holdTimeoutMs = 1_000L)
    private val vocalsOnly = KaraokeMixTarget(wet = true, gains = MixGains(1f, 0f), holdTimeoutMs = 1_000L)

    @Test
    fun `wake the idle worker at the first runnable window after unaligned playback`() {
        for (rate in HighRates) {
            val format = format(rate)
            val ratio = format.modelRatio
            for (consumed in 1 until ratio) {
                var signals = 0
                val stream = KaraokeStream(format, window, 0) { signals++ }
                stream.setSeparating(true)
                assertFalse(stream.prepareWork(hop))
                stream.offer(ByteBuffer.allocate(consumed * format.frameBytes), 0L)
                assertNotNull(stream.nextOutput(accompanimentOnly, 0L))
                stream.commitOutput()
                val before = signals
                val almost = window * ratio + ratio - consumed - 1
                stream.offer(ByteBuffer.allocate(almost * format.frameBytes), 0L)
                assertEquals("premature wake at $rate after $consumed frames", before, signals)

                stream.offer(ByteBuffer.allocate(format.frameBytes), 0L)
                assertEquals("missed wake at $rate after $consumed frames", before + 1, signals)
                assertTrue(stream.prepareWork(hop))
                val work = checkNotNull(stream.takeWork(ByteArray(stream.windowBytes), hop))
                assertEquals(1L, work.step.start)
                assertEquals(window * ratio, work.sourceFrames)
            }
        }
    }

    @Test
    fun `constant signals keep their level in both directions`() {
        for (factor in listOf(2, 4)) {
            val taps = ResampleKernel(factor).taps
            for (phase in 1 until factor) {
                val sum = (-RESAMPLE_REACH_FRAMES until RESAMPLE_REACH_FRAMES).sumOf { taps[abs(phase + it * factor)].toDouble() }
                assertEquals("factor=$factor phase=$phase", 1.0, sum, 1e-6)
            }
            assertEquals(1f, taps[0], 0f)
            assertEquals(0f, taps[factor], 0f)
        }
    }

    @Test
    fun `inaudible content above the model range does not fold back into it`() {
        for (rate in HighRates) {
            val format = format(rate)
            val tone = encode(format, 4 * window) { 0.5 * sin(2 * PI * 30_000.0 * it / rate) }
            val decimated = decimate(format, tone, 4 * window)
            assertTrue("rate=$rate", level(decimated, from = 100, to = decimated.size / 2 - 100) < -75.0)
        }
    }

    @Test
    fun `removing a vocal leaves no residue at any supported rate`() {
        for (rate in HighRates) {
            val format = format(rate)
            // 不是整数倍的长度，末尾凑不满模型的一帧
            val frames = 3 * window * format.modelRatio + 777
            val source = encode(format, frames) { tones(it.toDouble() / rate) }
            val output = play(format, source, accompanimentOnly)

            assertEquals(frames, output.size / 2)
            val margin = 64 * format.modelRatio
            assertTrue("rate=$rate " + level(output, margin, frames - margin), level(output, margin, frames - margin) < -75.0)
        }
    }

    @Test
    fun `the separated vocal comes back in time and at full level`() {
        for (rate in HighRates) {
            val format = format(rate)
            val frames = 2 * window * format.modelRatio
            val source = encode(format, frames) { tones(it.toDouble() / rate) }
            val output = play(format, source, vocalsOnly)
            val expected = decode(format, source, frames)

            val margin = 64 * format.modelRatio
            val error = FloatArray(output.size) { output[it] - expected[it] }
            assertTrue("rate=$rate", level(error, margin, frames - margin) < -75.0)
        }
    }

    @Test
    fun `content beyond the model range stays in the accompaniment`() {
        val format = format(96_000)
        val frames = 2 * window * format.modelRatio
        val source = encode(format, frames) { 0.25 * sin(2 * PI * 35_000.0 * it / 96_000) }

        val output = play(format, source, accompanimentOnly)

        val expected = decode(format, source, frames)
        val error = FloatArray(output.size) { output[it] - expected[it] }
        assertTrue(level(error, 200, frames - 200) < -70.0)
    }

    @Test
    fun `without separation high rate audio passes through untouched`() {
        val format = format(192_000)
        val stream = KaraokeStream(format, window, lookaheadFrames = 0)
        val source = encode(format, 5_000) { tones(it / 192_000.0) }
        val expected = ByteArray(source.remaining()).also { source.duplicate().get(it) }
        stream.offer(source, 2_000_000L)

        val output = ArrayList<Byte>()
        val dry = KaraokeMixTarget(wet = false, gains = MixGains.Unity, holdTimeoutMs = 0L)
        while (true) {
            val chunk = stream.nextOutput(dry, 0L) ?: break
            while (chunk.hasRemaining()) output += chunk.get()
            stream.commitOutput()
        }

        assertArrayEquals(expected, output.toByteArray())
        assertEquals(2_000_000L + 4_096L * 1_000_000L / 192_000L, stream.outputTimeUs)
    }

    @Test
    fun `playback overtaking the separation restarts it on the next model frame`() {
        val format = format(96_000)
        val stream = KaraokeStream(format, window, lookaheadFrames = 0)
        stream.setSeparating(true)
        stream.offer(encode(format, 101) { 0.1 }, 0L)
        val dry = KaraokeMixTarget(wet = false, gains = MixGains.Unity, holdTimeoutMs = 0L)
        assertNotNull(stream.nextOutput(dry, 0L))
        stream.commitOutput()
        stream.offer(encode(format, 3 * window) { 0.1 }, 0L)

        val work = checkNotNull(stream.takeWork(ByteArray(stream.windowBytes), hop))

        assertEquals(51L, work.step.start)
        assertEquals(window * 2, work.sourceFrames)
        assertTrue(stream.publish(work, FloatArray(window * MODEL_CHANNELS)))
        // 换算需要后面的几帧，最后这一小段要等下一个窗口
        assertEquals((51L + hop - RESAMPLE_REACH_FRAMES) * 2 - 101, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `very dense audio shortens the lookahead instead of growing the buffer`() {
        val format = checkNotNull(KaraokePcmFormat.of(192_000, 2, C.ENCODING_PCM_FLOAT))
        val stream = KaraokeStream(format, window, lookaheadFrames = 40 * 192_000)
        val limit = (24 shl 20) / format.frameBytes

        val block = ByteBuffer.allocate(192_000 * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        var accepted = 0
        while (true) {
            block.clear()
            stream.offer(block, 0L)
            accepted += block.position() / format.frameBytes
            if (block.hasRemaining()) break
        }

        assertEquals(limit, accepted)
        assertFalse(limit >= 40 * 192_000)
        assertNull(stream.takeWork(ByteArray(stream.windowBytes), hop))
    }

    private fun format(rate: Int) = checkNotNull(KaraokePcmFormat.of(rate, 2, C.ENCODING_PCM_FLOAT))

    /** 两个声道相位不同，频率覆盖到模型能处理的高端 */
    private fun tones(seconds: Double): Double =
        0.2 * sin(2 * PI * 220.0 * seconds) + 0.15 * sin(2 * PI * 5_000.0 * seconds + 1) + 0.1 * sin(2 * PI * 18_000.0 * seconds + 2)

    private fun encode(format: KaraokePcmFormat, frames: Int, sample: (Int) -> Double): ByteBuffer {
        val buffer = ByteBuffer.allocate(frames * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            buffer.putFloat(sample(it).toFloat())
            buffer.putFloat(-0.5f * sample(it).toFloat())
        }
        buffer.flip()
        return buffer
    }

    private fun decode(format: KaraokePcmFormat, source: ByteBuffer, frames: Int): FloatArray =
        FloatArray(frames * MODEL_CHANNELS).also { KaraokePcmCodec(format).decodeStereo(source, 0, frames, it, 0) }

    private fun decimate(format: KaraokePcmFormat, source: ByteBuffer, frames: Int): FloatArray {
        val target = FloatArray(frames / format.modelRatio * MODEL_CHANNELS)
        WindowDecimator(ResampleKernel(format.modelRatio), KaraokePcmCodec(format))
            .decimate(source, frames, target, frames / format.modelRatio)
        return target
    }

    /** 用“输出等于输入”的假分离器放完整段音频 */
    private fun play(format: KaraokePcmFormat, source: ByteBuffer, target: KaraokeMixTarget): FloatArray {
        val frames = source.remaining() / format.frameBytes
        val stream = KaraokeStream(format, window, lookaheadFrames = frames)
        stream.flush(holdForVocals = true)
        stream.setSeparating(true)
        stream.offer(source.duplicate().order(ByteOrder.LITTLE_ENDIAN), 0L)
        stream.markEnded()
        val scratch = ByteArray(stream.windowBytes)
        val view = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        val samples = FloatArray(window * MODEL_CHANNELS)
        while (true) {
            val work = stream.takeWork(scratch, hop) ?: break
            stream.decodeWindow(view, work, samples)
            assertTrue(stream.publish(work, samples))
        }
        val output = FloatArray(frames * MODEL_CHANNELS)
        var written = 0
        while (true) {
            val chunk = stream.nextOutput(target, 0L) ?: break
            while (chunk.hasRemaining()) output[written++] = chunk.getFloat()
            stream.commitOutput()
        }
        assertEquals(output.size, written)
        assertTrue(stream.isDrained)
        return output
    }

    /** [from, to) 帧的均方根，单位 dBFS */
    private fun level(samples: FloatArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (index in from * MODEL_CHANNELS until to * MODEL_CHANNELS) sum += samples[index].toDouble() * samples[index]
        return 20 * log10(max(sqrt(sum / ((to - from) * MODEL_CHANNELS)), 1e-12))
    }

    private companion object {
        val HighRates = listOf(88_200, 96_000, 176_400, 192_000)
    }
}
