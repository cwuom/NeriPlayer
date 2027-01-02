package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeNormalizationAudioProcessorTest {
    @Test
    fun `normalization preserves input when no complete valid frame exists`() {
        val cases = listOf(
            Triple(byteArrayOf(), 48_000, 2),
            Triple(byteArrayOf(1, 2), 0, 1),
            Triple(byteArrayOf(1, 2), 48_000, 0),
            Triple(byteArrayOf(1, 2), 48_000, 2)
        )
        cases.forEach { (bytes, rate, channels) ->
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val output = ByteBuffer.allocate(bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            Pcm16VolumeNormalizer().process(input, output, rate, channels)
            assertArrayEquals(bytes, output.array())
            assertEquals(input.limit(), input.position())
        }
    }

    @Test
    fun `normalization preserves incomplete trailing pcm bytes`() {
        val input = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 35)).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        Pcm16VolumeNormalizer().process(input, output, 48_000, 2)
        assertEquals(5, output.position())
        assertEquals(35, output.get(4).toInt())
    }

    @Test
    fun `normalization can reconfigure both pcm formats without dropping activity`() {
        val processor = VolumeNormalizationAudioProcessor {
            PlaybackVolumeNormalizationSnapshot(true, 1L)
        }
        val formats = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        formats.forEach { encoding ->
            val format = AudioFormat(48_000, 2, encoding)
            assertEquals(format, processor.configure(format))
            assertTrue(processor.isActive)
        }
    }
    /** 放到一半打开空间音频，调音量的换了一个；接手的第一下就该和前面一样响，关回来也一样 */
    @Test
    fun `switching to the other processor keeps the gain`() {
        val snapshot = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 7L)
        val loudness = LoudnessHandOver()
        var spatial = false
        val usual = VolumeNormalizationAudioProcessor({ _, _ -> }, { spatial }, loudness) { snapshot }
        val surround = VolumeNormalizationAudioProcessor({ _, _ -> }, handOver = loudness) { snapshot }
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        fun VolumeNormalizationAudioProcessor.open() {
            configure(format)
            flush(StreamMetadata.DEFAULT)
        }
        // 很响的歌，要压 8 dB 左右
        fun VolumeNormalizationAudioProcessor.level(): Float {
            queueInput(pcm16Buffer(*IntArray(960) { if (it / 2 % 2 == 0) 10_000 else -10_000 }))
            return output.getShort(0) / 10_000f
        }

        usual.open()
        val first = usual.level()
        repeat(300) { usual.level() }
        val settled = usual.level()
        assertTrue("$first to $settled", first > 0.9f && settled < 0.45f)

        spatial = true
        assertEquals(AudioFormat.NOT_SET, usual.configure(format))
        surround.open()
        assertEquals(settled, surround.level(), 0.01f)
        surround.reset()

        spatial = false
        usual.open()
        assertEquals(settled, usual.level(), 0.01f)
    }

    /** 还没听到声音、只有静音、格式没定好时，都没有东西可以交给下一个 */
    @Test
    fun `only a real measurement is handed over`() {
        fun known(level: Int, rate: Int, channels: Int): LoudnessMeasurement? {
            val normalizer = Pcm16VolumeNormalizer()
            val samples = pcm16Buffer(*IntArray(9_600) { level })
            normalizer.process(samples, ByteBuffer.allocate(samples.remaining()).order(ByteOrder.LITTLE_ENDIAN), 48_000, 2)
            return normalizer.knownLoudness(rate, channels)
        }
        assertNull(Pcm16VolumeNormalizer().knownLoudness(48_000, 2))
        assertNull(known(level = 0, rate = 48_000, channels = 2))
        assertNull(known(level = 8_192, rate = 0, channels = 2))
        assertNull(known(level = 8_192, rate = 48_000, channels = 0))

        val heard = requireNotNull(known(level = 8_192, rate = 48_000, channels = 2))
        assertEquals(0.25f, heard.rms, 1e-4f)
        assertEquals(0.25f, heard.peak, 1e-4f)
        assertEquals(0.1f, heard.durationSeconds, 1e-6f)
    }

    /** 换了歌就不能再用上一首的 */
    @Test
    fun `another song does not inherit the loudness`() {
        var snapshot = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 7L)
        val loudness = LoudnessHandOver()
        loudness.leave(7L, LoudnessMeasurement(rms = 0.5f, peak = 1f, durationSeconds = 60f))
        val processor = VolumeNormalizationAudioProcessor({ _, _ -> }, handOver = loudness) { snapshot }
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        fun start(): Float {
            processor.configure(format)
            processor.flush(StreamMetadata.DEFAULT)
            processor.queueInput(pcm16Buffer(*IntArray(960) { 1_000 }))
            return processor.output.getShort(0) / 1_000f
        }
        assertTrue(start() < 0.3f)
        snapshot = snapshot.copy(generation = 8L)
        assertEquals(1f, start(), 0.02f)
    }

    @Test
    fun `pcm analysis returns rms peak and sample count`() {
        val buffer = pcm16Buffer(16_384, -16_384, 0, 8_192)

        val stats = analyzePcm16(buffer)

        assertEquals(4, stats.sampleCount)
        assertEquals(0.5f, stats.peak, 0.0001f)
        assertEquals(0.375f, stats.rms, 0.0001f)
    }

    @Test
    fun `quiet tracks are boosted by no more than six decibels`() {
        val normalizer = Pcm16VolumeNormalizer()

        val gain = normalizer.observeAndResolveTargetGain(
            Pcm16LevelStats(rms = 0.01f, peak = 0.02f, sampleCount = 48_000)
        )

        assertEquals(1.9952623f, gain, 0.0001f)
    }

    @Test
    fun `loud tracks are attenuated toward target rms`() {
        val normalizer = Pcm16VolumeNormalizer()

        val gain = normalizer.observeAndResolveTargetGain(
            Pcm16LevelStats(rms = 0.5f, peak = 0.7f, sampleCount = 48_000)
        )

        assertEquals(0.251785f, gain, 0.0001f)
    }

    @Test
    fun `peak ceiling limits boost before clipping`() {
        val normalizer = Pcm16VolumeNormalizer()

        val gain = normalizer.observeAndResolveTargetGain(
            Pcm16LevelStats(rms = 0.08f, peak = 0.8f, sampleCount = 48_000)
        )

        assertEquals(0.9929103f, gain, 0.0001f)
    }

    @Test
    fun `actual output respects peak ceiling after quiet boost`() {
        val normalizer = Pcm16VolumeNormalizer()
        val quietInput = repeatedPcm16Buffer(sample = 320, count = 2_000)
        normalizer.process(
            inputBuffer = quietInput,
            outputBuffer = ByteBuffer.allocate(quietInput.capacity()).order(ByteOrder.LITTLE_ENDIAN),
            sampleRate = 100,
            channelCount = 1
        )
        val loudInput = repeatedPcm16Buffer(sample = Short.MAX_VALUE.toInt(), count = 100)
        val loudOutput = ByteBuffer.allocate(loudInput.capacity()).order(ByteOrder.LITTLE_ENDIAN)

        normalizer.process(
            inputBuffer = loudInput,
            outputBuffer = loudOutput,
            sampleRate = 100,
            channelCount = 1
        )
        loudOutput.flip()

        val peakCeilingSample = (32_768f * 0.7943282f).roundToInt()
        assertTrue(maxAbsoluteSample(loudOutput) <= peakCeilingSample)
    }

    @Test
    fun `future peak does not duck the start of the next block`() {
        val normalizer = Pcm16VolumeNormalizer()
        val quietInput = repeatedPcm16Buffer(sample = 320, count = 20_000)
        normalizer.process(
            inputBuffer = quietInput,
            outputBuffer = ByteBuffer.allocate(quietInput.capacity()).order(ByteOrder.LITTLE_ENDIAN),
            sampleRate = 1_000,
            channelCount = 1
        )
        val transitionInput = ByteBuffer.allocate(200)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                repeat(99) { putShort(320) }
                putShort(Short.MAX_VALUE)
                flip()
            }
        val transitionOutput = ByteBuffer.allocate(transitionInput.capacity())
            .order(ByteOrder.LITTLE_ENDIAN)

        normalizer.process(
            inputBuffer = transitionInput,
            outputBuffer = transitionOutput,
            sampleRate = 1_000,
            channelCount = 1
        )
        transitionOutput.flip()

        assertTrue(abs(transitionOutput.short.toInt()) > 500)
        assertTrue(maxAbsoluteSample(transitionOutput) <= (32_768f * 0.7943282f).roundToInt())
    }

    @Test
    fun `silence keeps unity gain`() {
        val normalizer = Pcm16VolumeNormalizer()

        val gain = normalizer.observeAndResolveTargetGain(
            Pcm16LevelStats(rms = 0.0001f, peak = 0.0002f, sampleCount = 48_000)
        )

        assertEquals(1f, gain, 0.0001f)
    }

    @Test
    fun `smoothing factor stays within stable bounds`() {
        assertEquals(0f, smoothingFactor(0f, 1f), 0f)
        assertEquals(1f, smoothingFactor(1f, 0f), 0f)
        assertTrue(smoothingFactor(0.1f, 1f) in 0f..1f)
    }

    @Test
    fun `disabled processor keeps pcm bit exact`() {
        val processor = configuredProcessor(enabled = false)
        val input = directPcm16Buffer(1_024, -2_048, Short.MAX_VALUE.toInt(), Short.MIN_VALUE.toInt())
        val expected = input.duplicate().order(ByteOrder.nativeOrder())

        processor.queueInput(input)
        val output = processor.getOutput()

        assertEquals(expected.remaining(), output.remaining())
        while (expected.hasRemaining()) {
            assertEquals(expected.get(), output.get())
        }
    }

    @Test
    fun `flush preserves current track gain estimate`() {
        val processor = configuredProcessor(enabled = true)
        val warmup = repeatedDirectPcm16Buffer(sample = 320, count = 2_000)
        processor.queueInput(warmup)
        processor.getOutput()
        processor.flush(StreamMetadata.DEFAULT)
        val input = repeatedDirectPcm16Buffer(sample = 320, count = 100)

        processor.queueInput(input)
        val output = processor.getOutput()

        assertTrue(averageAbsoluteSample(output) > 500f)
    }

    @Test
    fun `new generation resets accumulated track gain`() {
        var state = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L)
        val processor = VolumeNormalizationAudioProcessor { state }
        processor.configure(AudioFormat(100, 1, C.ENCODING_PCM_16BIT))
        processor.flush(StreamMetadata.DEFAULT)
        processor.queueInput(repeatedDirectPcm16Buffer(sample = 320, count = 2_000))
        processor.getOutput()
        state = state.copy(generation = 2L)

        processor.queueInput(repeatedDirectPcm16Buffer(sample = 320, count = 10))
        val output = processor.getOutput()

        assertTrue(averageAbsoluteSample(output) < 400f)
    }

    @Test
    fun `configure accepts pcm16 and pcm float but rejects other encodings`() {
        val processor = VolumeNormalizationAudioProcessor {
            PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L)
        }

        processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertTrue(processor.isActive)

        processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertTrue(processor.isActive)

        processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
        assertFalse(processor.isActive)

        processor.configure(AudioFormat(48_000, 0, C.ENCODING_PCM_FLOAT))
        assertFalse(processor.isActive)
    }

    @Test
    fun `float analysis returns rms peak and sample count`() {
        val buffer = floatBuffer(0.5f, -0.5f, 0f, 0.25f)

        val stats = analyzePcmFloat(buffer)

        assertEquals(4, stats.sampleCount)
        assertEquals(0.5f, stats.peak, 0.0001f)
        assertEquals(0.375f, stats.rms, 0.0001f)
    }

    @Test
    fun `float quiet input is amplified`() {
        val normalizer = FloatVolumeNormalizer()
        val warmup = repeatedFloatBuffer(sample = 0.01f, count = 2_000)
        normalizer.process(
            inputBuffer = warmup,
            outputBuffer = ByteBuffer.allocate(warmup.capacity()).order(ByteOrder.LITTLE_ENDIAN),
            sampleRate = 100,
            channelCount = 1
        )
        val input = repeatedFloatBuffer(sample = 0.01f, count = 100)
        val output = ByteBuffer.allocate(input.capacity()).order(ByteOrder.LITTLE_ENDIAN)

        normalizer.process(
            inputBuffer = input,
            outputBuffer = output,
            sampleRate = 100,
            channelCount = 1
        )
        output.flip()

        assertTrue(maxAbsoluteFloatSample(output) > 0.015f)
    }

    @Test
    fun `float output respects peak ceiling after quiet boost`() {
        val normalizer = FloatVolumeNormalizer()
        val quietInput = repeatedFloatBuffer(sample = 0.01f, count = 2_000)
        normalizer.process(
            inputBuffer = quietInput,
            outputBuffer = ByteBuffer.allocate(quietInput.capacity()).order(ByteOrder.LITTLE_ENDIAN),
            sampleRate = 100,
            channelCount = 1
        )
        val loudInput = repeatedFloatBuffer(sample = 1.0f, count = 100)
        val loudOutput = ByteBuffer.allocate(loudInput.capacity()).order(ByteOrder.LITTLE_ENDIAN)

        normalizer.process(
            inputBuffer = loudInput,
            outputBuffer = loudOutput,
            sampleRate = 100,
            channelCount = 1
        )
        loudOutput.flip()

        assertTrue(maxAbsoluteFloatSample(loudOutput) <= 0.7943282f + 0.0001f)
    }

    @Test
    fun `disabled processor keeps float bit exact`() {
        val processor = configuredFloatProcessor(enabled = false)
        val input = directFloatBuffer(0.5f, -0.25f, 1.0f, -1.0f, 0f)
        val expected = input.duplicate().order(ByteOrder.nativeOrder())

        processor.queueInput(input)
        val output = processor.getOutput()

        assertEquals(expected.remaining(), output.remaining())
        while (expected.hasRemaining()) {
            assertEquals(expected.get(), output.get())
        }
    }

    private fun pcm16Buffer(vararg samples: Int): ByteBuffer {
        return ByteBuffer.allocate(samples.size * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                samples.forEach { putShort(it.toShort()) }
                flip()
            }
    }

    private fun repeatedPcm16Buffer(sample: Int, count: Int): ByteBuffer {
        return ByteBuffer.allocate(count * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                repeat(count) { putShort(sample.toShort()) }
                flip()
            }
    }

    private fun directPcm16Buffer(vararg samples: Int): ByteBuffer {
        return ByteBuffer.allocateDirect(samples.size * 2)
            .order(ByteOrder.nativeOrder())
            .apply {
                samples.forEach { putShort(it.toShort()) }
                flip()
            }
    }

    private fun repeatedDirectPcm16Buffer(sample: Int, count: Int): ByteBuffer {
        return ByteBuffer.allocateDirect(count * 2)
            .order(ByteOrder.nativeOrder())
            .apply {
                repeat(count) { putShort(sample.toShort()) }
                flip()
            }
    }

    private fun configuredProcessor(enabled: Boolean): VolumeNormalizationAudioProcessor {
        val processor = VolumeNormalizationAudioProcessor {
            PlaybackVolumeNormalizationSnapshot(enabled = enabled, generation = 1L)
        }
        processor.configure(AudioFormat(100, 1, C.ENCODING_PCM_16BIT))
        processor.flush(StreamMetadata.DEFAULT)
        return processor
    }

    private fun configuredFloatProcessor(enabled: Boolean): VolumeNormalizationAudioProcessor {
        val processor = VolumeNormalizationAudioProcessor {
            PlaybackVolumeNormalizationSnapshot(enabled = enabled, generation = 1L)
        }
        processor.configure(AudioFormat(100, 1, C.ENCODING_PCM_FLOAT))
        processor.flush(StreamMetadata.DEFAULT)
        return processor
    }

    private fun floatBuffer(vararg samples: Float): ByteBuffer {
        return ByteBuffer.allocate(samples.size * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                samples.forEach { putFloat(it) }
                flip()
            }
    }

    private fun repeatedFloatBuffer(sample: Float, count: Int): ByteBuffer {
        return ByteBuffer.allocate(count * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                repeat(count) { putFloat(sample) }
                flip()
            }
    }

    private fun directFloatBuffer(vararg samples: Float): ByteBuffer {
        return ByteBuffer.allocateDirect(samples.size * 4)
            .order(ByteOrder.nativeOrder())
            .apply {
                samples.forEach { putFloat(it) }
                flip()
            }
    }

    private fun maxAbsoluteFloatSample(buffer: ByteBuffer): Float {
        val samples = buffer.duplicate().order(buffer.order())
        var peak = 0f
        while (samples.remaining() >= 4) {
            peak = maxOf(peak, abs(samples.float))
        }
        return peak
    }

    private fun maxAbsoluteSample(buffer: ByteBuffer): Int {
        val samples = buffer.duplicate().order(buffer.order())
        var peak = 0
        while (samples.remaining() >= 2) {
            peak = maxOf(peak, abs(samples.short.toInt()))
        }
        return peak
    }

    private fun averageAbsoluteSample(buffer: ByteBuffer): Float {
        val samples = buffer.duplicate().order(buffer.order())
        var sum = 0L
        var count = 0
        while (samples.remaining() >= 2) {
            sum += abs(samples.short.toInt())
            count++
        }
        return if (count == 0) 0f else sum.toFloat() / count
    }
}
