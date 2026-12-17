package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class KaraokePcmTest {
    @Test
    fun `non finite vocal predictions cannot crash integer conversion or escape float output`() {
        for (encoding in Encodings) {
            val format = checkNotNull(KaraokePcmFormat.of(48_000, 2, encoding))
            val codec = KaraokePcmCodec(format)
            val target = ByteBuffer.allocate(format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            val gains = MixGains(1f, 0f)
            val vocals = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY)
            codec.mix(encode(format, FloatArray(2)), 0, vocals, 0, 1, gains, gains, target)
            if (encoding == C.ENCODING_PCM_FLOAT) {
                assertEquals(0f, target.getFloat(0), 0f)
                assertEquals(0f, target.getFloat(Float.SIZE_BYTES), 0f)
            }
            val decoded = FloatArray(2)
            codec.decodeStereo(target, 0, 1, decoded, 0)
            assertArrayEquals(FloatArray(2), decoded, 0f)
        }
    }

    @Test
    fun `only stereo or mono PCM at a multiple of the trained sample rates is accepted`() {
        assertNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
        assertNotNull(KaraokePcmFormat.of(48_000, 1, C.ENCODING_PCM_FLOAT))
        assertNull(KaraokePcmFormat.of(32_000, 2, C.ENCODING_PCM_16BIT))
        assertNull(KaraokePcmFormat.of(384_000, 2, C.ENCODING_PCM_16BIT))
        assertNull(KaraokePcmFormat.of(44_100, 6, C.ENCODING_PCM_16BIT))
        assertNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_8BIT))
        assertNull(KaraokePcmFormat.from(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()))
        val raw = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(44_100)
            .setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_24BIT).build()
        assertEquals(6, KaraokePcmFormat.from(raw)?.frameBytes)
    }

    @Test
    fun `high sample rates are fed to the model at a whole fraction of their rate`() {
        val expected = mapOf(
            44_100 to 44_100, 48_000 to 48_000, 88_200 to 44_100, 96_000 to 48_000, 176_400 to 44_100, 192_000 to 48_000
        )
        for ((rate, modelRate) in expected) {
            val format = checkNotNull(KaraokePcmFormat.of(rate, 2, C.ENCODING_PCM_24BIT))
            assertEquals(modelRate, format.modelSampleRate)
            assertEquals(rate, format.modelSampleRate * format.modelRatio)
        }
    }

    @Test
    fun `every encoding decodes to the same normalized samples`() {
        val expected = floatArrayOf(0.5f, -0.25f, -1f, 0.125f)
        for (encoding in Encodings) {
            val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, encoding))
            val decoded = FloatArray(4)

            KaraokePcmCodec(format).decodeStereo(encode(format, expected), 0, 2, decoded, 0)

            assertArrayEquals("encoding=$encoding", expected, decoded, 1e-6f)
        }
    }

    @Test
    fun `mono is spread to both channels and mixed back with the averaged vocals`() {
        val format = checkNotNull(KaraokePcmFormat.of(44_100, 1, C.ENCODING_PCM_16BIT))
        val codec = KaraokePcmCodec(format)
        val source = encode(format, floatArrayOf(0.5f, -0.5f))
        val stereo = FloatArray(4)
        codec.decodeStereo(source, 0, 2, stereo, 0)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, -0.5f, -0.5f), stereo, 1e-6f)

        val target = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        val removeVocals = MixGains(vocal = 0f, accompaniment = 1f)
        codec.mix(source, 0, floatArrayOf(0.25f, 0.5f, -0.5f, -0.25f), 0, 2, removeVocals, removeVocals, target)

        assertEquals(4, target.position())
        assertEquals(0.125f, target.getShort(0) / 32768f, 1e-4f)
        assertEquals(-0.125f, target.getShort(2) / 32768f, 1e-4f)
    }

    @Test
    fun `removing the vocals leaves the accompaniment in every encoding`() {
        val mixture = floatArrayOf(0.5f, -0.25f, 0.125f, 0.75f)
        val vocals = floatArrayOf(0.25f, -0.125f, 0.0625f, 0.5f)
        val gains = MixGains(vocal = 0f, accompaniment = 1f)
        for (encoding in Encodings) {
            val format = checkNotNull(KaraokePcmFormat.of(48_000, 2, encoding))
            val codec = KaraokePcmCodec(format)
            val target = ByteBuffer.allocate(2 * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)

            codec.mix(encode(format, mixture), 0, vocals, 0, 2, gains, gains, target)

            val mixed = FloatArray(4)
            codec.decodeStereo(target, 0, 2, mixed, 0)
            assertArrayEquals("encoding=$encoding", floatArrayOf(0.25f, -0.125f, 0.0625f, 0.25f), mixed, 1e-4f)
        }
    }

    @Test
    fun `levels move linearly across one block`() {
        val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_FLOAT))
        val codec = KaraokePcmCodec(format)
        val frames = 4
        val mixture = FloatArray(frames * 2) { 0.5f }
        val target = ByteBuffer.allocate(frames * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)

        codec.mix(
            encode(format, mixture), 0, FloatArray(frames * 2), 0, frames,
            from = MixGains.Unity, to = MixGains(vocal = 1f, accompaniment = 0f), target = target
        )

        val mixed = FloatArray(frames * 2)
        codec.decodeStereo(target, 0, frames, mixed, 0)
        assertArrayEquals(floatArrayOf(0.375f, 0.375f, 0.25f, 0.25f, 0.125f, 0.125f, 0f, 0f), mixed, 1e-6f)
    }

    @Test
    fun `boosted output is limited smoothly instead of clipping`() {
        assertEquals(0.5f, softClip(0.5f), 0f)
        assertEquals(-0.9f, softClip(-0.9f), 0f)
        var previous = softClip(0.9f)
        for (step in 1..200) {
            val value = softClip(0.9f + step * 0.05f)
            assertTrue(value > previous && value < 1f)
            previous = value
        }
        assertEquals(softClip(1.7f), abs(softClip(-1.7f)), 0f)
    }

    @Test
    fun `levels approach their goal at a bounded rate`() {
        val goal = MixGains(vocal = 0f, accompaniment = 1.5f)

        assertEquals(MixGains(0.75f, 1.25f), MixGains.Unity.approach(goal, 0.25f))
        assertEquals(goal, MixGains.Unity.approach(goal, 5f))
        assertTrue(MixGains.Unity.isUnity)
    }

    private fun encode(format: KaraokePcmFormat, samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * format.sampleBytes).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { sample ->
            when (format.encoding) {
                C.ENCODING_PCM_16BIT -> buffer.putShort((sample * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                C.ENCODING_PCM_24BIT -> {
                    val value = (sample * 8388608f).toInt().coerceIn(-8388608, 8388607)
                    buffer.put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
                }
                C.ENCODING_PCM_32BIT ->
                    buffer.putInt((sample.toDouble() * 2147483648.0).toLong().coerceIn(-2147483648L, 2147483647L).toInt())
                else -> buffer.putFloat(sample)
            }
        }
        buffer.flip()
        return buffer
    }

    private companion object {
        val Encodings = intArrayOf(
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT
        )
    }
}
