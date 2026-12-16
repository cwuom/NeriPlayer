package moe.ouom.neriplayer.core.player.insight

import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PcmFeatureSinkTest {
    /** 同一段声音换一种采样格式，听到的响度必须一样。 */
    @Test
    fun everySampleFormatCarriesTheSameSignal() {
        val reference = loudnessOf(AudioFormat.ENCODING_PCM_16BIT, 2) { putShort((it * 32_767).roundToInt().toShort()) }
        val others = mapOf(
            "8 位" to loudnessOf(AudioFormat.ENCODING_PCM_8BIT, 1) { put((it * 127 + 128).roundToInt().toByte()) },
            "24 位" to loudnessOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, 3) {
                val value = (it * 8_388_607).roundToInt()
                put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
            },
            "32 位" to loudnessOf(AudioFormat.ENCODING_PCM_32BIT, 4) { putInt((it * 2_147_483_000f).toInt()) },
            "浮点" to loudnessOf(AudioFormat.ENCODING_PCM_FLOAT, 4) { putFloat(it) }
        )
        others.forEach { (name, loudness) -> assertEquals(name, reference, loudness, 0.1f) }
    }

    private fun loudnessOf(encoding: Int, bytes: Int, write: ByteBuffer.(Float) -> Unit): Float {
        val format = Format.Builder().setChannelCount(1).setSampleRate(RATE).setPcmEncoding(encoding).build()
        val buffer = ByteBuffer.allocate(RATE * SECONDS * bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(RATE * SECONDS) { buffer.write(0.5f * sin(it * 0.12f)) }
        buffer.flip()
        val loudness = PcmFeatureSink(format).apply { accept(buffer) }.finish().loudness
        return loudness[loudness.size / 2]
    }

    private companion object {
        const val RATE = 22_050
        const val SECONDS = 4
    }
}
