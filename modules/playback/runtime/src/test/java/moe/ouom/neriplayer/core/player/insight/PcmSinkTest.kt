package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sin
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PcmSinkTest {
    /** 同一段声音换一种采样格式，听到的响度必须一样。 */
    @Test
    fun everySampleFormatCarriesTheSameSignal() {
        val reference = SampleFormat.Int16.loudness()
        SampleFormat.entries.forEach { assertEquals(it.name, reference, it.loudness(), 0.1f) }
    }

    /** 真实文件的采样格式由 Media3 的解封装器给出，必须与这里认识的是同一套常量。 */
    @Test
    fun wavFilesOfEverySampleFormatAreRead() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reference = SampleFormat.Int16.loudness()
        SampleFormat.entries.forEach { format ->
            val file = File.createTempFile("insight", ".wav", context.cacheDir)
            try {
                file.writeBytes(format.wav())
                val features = requireNotNull(TrackAudioDecoder(context).decodeFeatures(TrackAudio.Local(file.path)) { true })
                assertEquals(format.name, reference, features.middleLoudness(), 0.1f)
            } finally {
                file.delete()
            }
        }
    }

    private enum class SampleFormat(val encoding: Int, val bytes: Int, val wavTag: Short, val write: ByteBuffer.(Float) -> Unit) {
        Int8(AudioFormat.ENCODING_PCM_8BIT, 1, WAV_PCM, { put((it * 127 + 128).roundToInt().toByte()) }),
        Int16(AudioFormat.ENCODING_PCM_16BIT, 2, WAV_PCM, { putShort((it * 32_767).roundToInt().toShort()) }),
        Int24(AudioFormat.ENCODING_PCM_24BIT_PACKED, 3, WAV_PCM, {
            val value = (it * 8_388_607).roundToInt()
            put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
        }),
        Int32(AudioFormat.ENCODING_PCM_32BIT, 4, WAV_PCM, { putInt((it * 2_147_483_000f).toInt()) }),
        Float32(AudioFormat.ENCODING_PCM_FLOAT, 4, WAV_FLOAT, { putFloat(it) });

        private fun samples(): ByteArray = ByteBuffer.allocate(RATE * SECONDS * bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(RATE * SECONDS) { write(0.5f * sin(it * 0.12f)) }
        }.array()

        fun loudness(): Float {
            val format = Format.Builder().setChannelCount(1).setSampleRate(RATE).setPcmEncoding(encoding).build()
            return PcmSink(format, ::FeatureConsumer).apply { accept(ByteBuffer.wrap(samples())) }.finish().middleLoudness()
        }

        fun wav(): ByteArray {
            val samples = samples()
            return ByteBuffer.allocate(WAV_HEADER_BYTES + samples.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(WAV_HEADER_BYTES - 8 + samples.size).put("WAVE".toByteArray())
                .put("fmt ".toByteArray()).putInt(16).putShort(wavTag).putShort(1)
                .putInt(RATE).putInt(RATE * bytes).putShort(bytes.toShort()).putShort((bytes * 8).toShort())
                .put("data".toByteArray()).putInt(samples.size).put(samples)
                .array()
        }
    }

    private companion object {
        const val RATE = 22_050
        const val SECONDS = 4
        const val WAV_HEADER_BYTES = 44
        const val WAV_PCM: Short = 1
        const val WAV_FLOAT: Short = 3

        fun TrackFeatures.middleLoudness(): Float = loudness[loudness.size / 2]
    }
}
