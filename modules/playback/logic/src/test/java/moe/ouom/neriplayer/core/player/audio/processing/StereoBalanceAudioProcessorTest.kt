package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class StereoBalanceAudioProcessorTest {
    @Test
    fun `centered pcm16 passes samples and trailing bytes unchanged`() {
        val processor = processor(C.ENCODING_PCM_16BIT, 0f)
        val input = ByteBuffer.allocateDirect(5).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1234).putShort(-2345).put(0x7f)
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(1234, output.short.toInt())
        assertEquals(-2345, output.short.toInt())
        assertEquals(0x7f, output.get().toInt())
        assertEquals(0, input.remaining())
    }

    @Test
    fun `pcm16 balance attenuates one channel and preserves trailing bytes`() {
        val processor = processor(C.ENCODING_PCM_16BIT, -0.5f)
        val input = ByteBuffer.allocateDirect(5).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(2000).putShort(-2000).put(0x7f)
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(2000, output.short.toInt())
        assertEquals(-1000, output.short.toInt())
        assertEquals(0x7f, output.get().toInt())
    }

    @Test
    fun `float balance reads little endian without losing buffer order or trailing bytes`() {
        val processor = processor(C.ENCODING_PCM_FLOAT, 0.5f)
        val input = ByteBuffer.allocateDirect(9).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.8f).putFloat(-0.6f).put(0x7f)
        input.flip()
        input.order(ByteOrder.BIG_ENDIAN)

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(0.4f, output.float, 0.0001f)
        assertEquals(-0.6f, output.float, 0.0001f)
        assertEquals(0x7f, output.get().toInt())
        assertEquals(ByteOrder.BIG_ENDIAN, input.order())
    }

    @Test
    fun `six channels move the same way as two, the voice in the middle included`() {
        val frame = floatArrayOf(0.2f, 0.3f, 0.4f, 0f, 0.1f, 0.05f)
        for (balance in listOf(-0.5f, 0.75f, 1f)) {
            val gains = stereoBalanceGains(balance)
            val out = surround(C.ENCODING_PCM_FLOAT, balance, frame)
            assertEquals("left at $balance", gains.left * folded(frame, 0), folded(out, 0), 1e-4f)
            assertEquals("right at $balance", gains.right * folded(frame, 1), folded(out, 1), 1e-4f)
            assertEquals(0f, out[3], 0f)
        }
        assertEquals("nothing stays in the middle when one side is off", 0f, surround(C.ENCODING_PCM_FLOAT, 1f, frame)[2], 0f)
        val whole = surround(C.ENCODING_PCM_16BIT, -0.5f, floatArrayOf(2000f, 2000f, 1000f, 0f, 500f, 500f))
        assertEquals(listOf(2354f, 1000f, 500f, 0f, 500f, 250f), whole.toList())
    }

    /** 合回两个声道时，中置各给一半功率，环绕也是 */
    private fun folded(frame: FloatArray, side: Int): Float = frame[side] + 0.70710678f * (frame[2] + frame[4 + side])

    private fun surround(encoding: Int, balance: Float, frame: FloatArray): FloatArray {
        val float = encoding == C.ENCODING_PCM_FLOAT
        val input = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder())
        frame.forEach { if (float) input.putFloat(it) else input.putShort(it.toInt().toShort()) }
        input.flip()
        val processor = processor(encoding, balance, channels = 6)
        processor.queueInput(input)
        val output = processor.output
        return FloatArray(6) { if (float) output.float else output.short.toFloat() }
    }

    @Test
    fun `unsupported channel counts and encodings bypass processing`() {
        val processor = StereoBalanceAudioProcessor { 0f }
        assertEquals(AudioFormat.NOT_SET, processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT)))
        assertEquals(AudioFormat.NOT_SET, processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT)))
    }

    private fun processor(encoding: Int, balance: Float, channels: Int = 2): StereoBalanceAudioProcessor =
        StereoBalanceAudioProcessor { balance }.apply {
            configure(AudioFormat(48_000, channels, encoding))
            flush(StreamMetadata.DEFAULT)
        }

    @Test
    fun `center balance keeps both channels at full gain`() {
        val gains = stereoBalanceGains(0f)

        assertEquals(1f, gains.left, 0.0001f)
        assertEquals(1f, gains.right, 0.0001f)
    }

    @Test
    fun `left balance attenuates right channel only`() {
        val gains = stereoBalanceGains(-0.4f)

        assertEquals(1f, gains.left, 0.0001f)
        assertEquals(0.6f, gains.right, 0.0001f)
    }

    @Test
    fun `right balance attenuates left channel only`() {
        val gains = stereoBalanceGains(0.75f)

        assertEquals(0.25f, gains.left, 0.0001f)
        assertEquals(1f, gains.right, 0.0001f)
    }
}
