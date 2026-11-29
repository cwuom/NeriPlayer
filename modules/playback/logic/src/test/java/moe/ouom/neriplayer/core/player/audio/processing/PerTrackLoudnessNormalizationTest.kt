package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerTrackLoudnessNormalizationTest {
    private val quietPrior = LoudnessMeasurement(rms = 0.01f, peak = 0.02f, durationSeconds = 200f)
    private val loudPrior = LoudnessMeasurement(rms = 0.5f, peak = 0.9f, durationSeconds = 200f)

    @Test
    fun `seeded track starts at its converged gain instead of ramping from unity`() {
        val seeded = Pcm16VolumeNormalizer().apply { reset(quietPrior, SAMPLE_RATE, 1) }
        val unseeded = Pcm16VolumeNormalizer().apply { reset(null, SAMPLE_RATE, 1) }

        val seededFirst = firstSample(seeded.processBlock(QUIET_SAMPLE))
        val unseededFirst = firstSample(unseeded.processBlock(QUIET_SAMPLE))

        assertTrue("seeded=$seededFirst", seededFirst >= 600)
        assertTrue("unseeded=$unseededFirst", unseededFirst <= 340)
    }

    @Test
    fun `reduce only mode never raises quiet audio`() {
        val normalizer = Pcm16VolumeNormalizer().apply {
            updateTuning(sourceGain = 1f, maxGain = 1f)
            reset(quietPrior, SAMPLE_RATE, 1)
        }

        repeat(200) {
            val output = normalizer.processBlock(QUIET_SAMPLE)
            assertTrue(maxAbsoluteSample(output) <= QUIET_SAMPLE)
        }
    }

    @Test
    fun `raised boost limit lets very quiet sources reach the target`() {
        val defaultLimit = Pcm16VolumeNormalizer().apply { reset(null, SAMPLE_RATE, 1) }
        val raisedLimit = Pcm16VolumeNormalizer().apply {
            updateTuning(sourceGain = 1f, maxGain = decibelsToGain(15))
            reset(null, SAMPLE_RATE, 1)
        }

        var defaultLast = 0
        var raisedLast = 0
        repeat(400) {
            defaultLast = lastSample(defaultLimit.processBlock(QUIET_SAMPLE))
            raisedLast = lastSample(raisedLimit.processBlock(QUIET_SAMPLE))
        }

        assertTrue("default=$defaultLast", defaultLast <= 640)
        assertTrue("raised=$raisedLast", raisedLast >= 1_500)
    }

    @Test
    fun `source offset applies from the first frame before anything is measured`() {
        val normalizer = Pcm16VolumeNormalizer().apply {
            updateTuning(sourceGain = decibelsToGain(4), maxGain = VolumeNormalizer.DEFAULT_MAX_GAIN)
            reset(null, SAMPLE_RATE, 1)
        }

        val first = firstSample(normalizer.processBlock(QUIET_SAMPLE))

        assertEquals(QUIET_SAMPLE * 10f.pow(4f / 20f), first.toFloat(), 15f)
    }

    @Test
    fun `prior is ignored until the output format is known`() {
        val normalizer = Pcm16VolumeNormalizer().apply { reset(quietPrior, 0, 0) }

        assertTrue(firstSample(normalizer.processBlock(QUIET_SAMPLE)) <= 340)
    }

    @Test
    fun `measurement validity rejects nan infinite and non positive values`() {
        val valid = LoudnessMeasurement(rms = 0.1f, peak = 0f, durationSeconds = 30f)

        assertTrue(valid.isUsable)
        assertTrue(valid.copy(peak = 0.4f).isUsable)
        listOf(
            valid.copy(rms = Float.NaN),
            valid.copy(rms = Float.POSITIVE_INFINITY),
            valid.copy(rms = 0f),
            valid.copy(peak = -0.1f),
            valid.copy(peak = Float.NaN),
            valid.copy(durationSeconds = 0f)
        ).forEach { assertEquals(it.toString(), false, it.isUsable) }
    }

    @Test
    fun `fresh measurement excludes the prior used to seed the track`() {
        val normalizer = Pcm16VolumeNormalizer().apply { reset(loudPrior, SAMPLE_RATE, 1) }

        repeat(300) { normalizer.processBlock(QUIET_SAMPLE) }
        val fresh = requireNotNull(normalizer.freshMeasurement())

        assertEquals(QUIET_SAMPLE / 32_768f, fresh.rms, 0.0005f)
        assertEquals(30f, fresh.durationSeconds, 0.01f)
    }

    @Test
    fun `processor reports the finished track under its own key when the next track starts`() {
        val reports = mutableListOf<Pair<String, LoudnessMeasurement>>()
        var state = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L, trackKey = "a")
        val processor = configuredProcessor({ state }) { key, measurement ->
            if (key != null && measurement != null) reports += key to measurement
        }

        repeat(250) { processor.feed(QUIET_SAMPLE) }
        state = state.copy(generation = 2L, trackKey = "b")
        processor.feed(QUIET_SAMPLE)

        assertEquals(listOf("a"), reports.map { it.first })
        assertEquals(25f, reports.single().second.durationSeconds, 0.01f)
    }

    @Test
    fun `processor reports periodically during long playback`() {
        val reports = mutableListOf<LoudnessMeasurement>()
        val state = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L, trackKey = "a")
        val processor = configuredProcessor({ state }) { key, measurement ->
            if (key == "a" && measurement != null) reports += measurement
        }

        repeat(650) { processor.feed(QUIET_SAMPLE) }

        assertEquals(2, reports.size)
        assertTrue(reports[1].durationSeconds > reports[0].durationSeconds)
    }

    @Test
    fun `late seed is adopted only right after the track starts`() {
        val lateSeed = { state: PlaybackVolumeNormalizationSnapshot ->
            state.copy(seed = loudPrior, seedRevision = state.seedRevision + 1L)
        }

        var early = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L, trackKey = "a")
        val earlyProcessor = configuredProcessor({ early }) { _, _ -> }
        repeat(10) { earlyProcessor.feed(QUIET_SAMPLE) }
        early = lateSeed(early)
        val earlyFirst = firstSample(earlyProcessor.feed(QUIET_SAMPLE))

        var late = PlaybackVolumeNormalizationSnapshot(enabled = true, generation = 1L, trackKey = "a")
        val lateProcessor = configuredProcessor({ late }) { _, _ -> }
        repeat(50) { lateProcessor.feed(QUIET_SAMPLE) }
        late = lateSeed(late)
        val lateFirst = firstSample(lateProcessor.feed(QUIET_SAMPLE))

        assertTrue("early=$earlyFirst", earlyFirst <= 200)
        assertTrue("late=$lateFirst", lateFirst >= 400)
    }

    @Test
    fun `replay gain maps onto the rms target and keeps the tag peak`() {
        val measurement = requireNotNull(LoudnessMeasurement.fromReplayGain(-6f, 0.95f))

        assertEquals(VolumeNormalizer.TARGET_RMS * 10f.pow(6f / 20f), measurement.rms, 0.0001f)
        assertEquals(0.95f, measurement.peak, 0f)
        assertEquals(null, LoudnessMeasurement.fromReplayGain(Float.NaN, null))
        assertEquals(0f, requireNotNull(LoudnessMeasurement.fromReplayGain(0f, -1f)).peak, 0f)
    }

    @Test
    fun `partial listens do not replace a fuller measurement`() {
        val full = LoudnessMeasurement(rms = 0.1f, peak = 0.5f, durationSeconds = 200f)
        val partial = LoudnessMeasurement(rms = 0.2f, peak = 0.5f, durationSeconds = 40f)
        val longEnough = LoudnessMeasurement(rms = 0.2f, peak = 0.5f, durationSeconds = 130f)

        assertTrue(partial.shouldReplace(null))
        assertEquals(false, partial.shouldReplace(full))
        assertTrue(longEnough.shouldReplace(full))
        assertEquals(false, LoudnessMeasurement(0f, 0f, 30f).shouldReplace(null))
    }

    private fun VolumeNormalizer.processBlock(sample: Int): ByteBuffer {
        val input = repeatedPcm16Buffer(sample, BLOCK_SAMPLES)
        val output = ByteBuffer.allocate(input.capacity()).order(ByteOrder.LITTLE_ENDIAN)
        process(input, output, SAMPLE_RATE, 1)
        output.flip()
        return output
    }

    private fun configuredProcessor(
        state: () -> PlaybackVolumeNormalizationSnapshot,
        reporter: (String?, LoudnessMeasurement?) -> Unit
    ): VolumeNormalizationAudioProcessor {
        val processor = VolumeNormalizationAudioProcessor(measurementReporter = reporter, stateProvider = state)
        processor.configure(AudioFormat(SAMPLE_RATE, 1, C.ENCODING_PCM_16BIT))
        processor.flush(StreamMetadata.DEFAULT)
        return processor
    }

    private fun VolumeNormalizationAudioProcessor.feed(sample: Int): ByteBuffer {
        val input = ByteBuffer.allocateDirect(BLOCK_SAMPLES * 2).order(ByteOrder.nativeOrder()).apply {
            repeat(BLOCK_SAMPLES) { putShort(sample.toShort()) }
            flip()
        }
        queueInput(input)
        return output
    }

    private fun repeatedPcm16Buffer(sample: Int, count: Int): ByteBuffer {
        return ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(count) { putShort(sample.toShort()) }
            flip()
        }
    }

    private fun firstSample(buffer: ByteBuffer): Int = abs(buffer.getShort(buffer.position()).toInt())

    private fun lastSample(buffer: ByteBuffer): Int = abs(buffer.getShort(buffer.limit() - 2).toInt())

    private fun maxAbsoluteSample(buffer: ByteBuffer): Int {
        val samples = buffer.duplicate().order(buffer.order())
        var peak = 0
        while (samples.remaining() >= 2) peak = maxOf(peak, abs(samples.short.toInt()))
        return peak
    }

    private companion object {
        const val SAMPLE_RATE = 1_000
        const val BLOCK_SAMPLES = 100
        const val QUIET_SAMPLE = 320
    }
}
