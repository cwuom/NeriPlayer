package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@UnstableApi
class StereoBalanceAudioProcessor(
    private val balanceProvider: () -> Float = PlaybackVolumeBalanceState::current
) : BaseAudioProcessor() {

    private var encoding = C.ENCODING_PCM_16BIT
    private val surround = FloatArray(SURROUND_CHANNEL_COUNT)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount != STEREO_CHANNEL_COUNT && inputAudioFormat.channelCount != SURROUND_CHANNEL_COUNT) {
            return AudioFormat.NOT_SET
        }
        if (
            inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioFormat.NOT_SET
        }
        encoding = inputAudioFormat.encoding
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputSize = inputBuffer.remaining()
        if (inputSize == 0) return

        val outputBuffer = replaceOutputBuffer(inputSize)
        val gains = stereoBalanceGains(balanceProvider())
        if (gains.isCentered) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        when {
            inputAudioFormat.channelCount == SURROUND_CHANNEL_COUNT -> processSurround(inputBuffer, outputBuffer, gains)
            encoding == C.ENCODING_PCM_FLOAT -> processFloat(inputBuffer, outputBuffer, gains)
            else -> processPcm16(inputBuffer, outputBuffer, gains)
        }
        outputBuffer.flip()
    }

    /**
     * 5.1 的顺序是左前、右前、中置、低音、左环绕、右环绕
     *
     * 中置两只耳朵都听得到，不能只调小：少掉的那份改从没被调小的一侧放，听起来和双声道时一样偏
     */
    private fun processSurround(inputBuffer: ByteBuffer, outputBuffer: ByteBuffer, gains: StereoBalanceGains) {
        val float = encoding == C.ENCODING_PCM_FLOAT
        val frameBytes = SURROUND_CHANNEL_COUNT * if (float) BYTES_PER_FLOAT_SAMPLE else BYTES_PER_PCM16_SAMPLE
        val both = minOf(gains.left, gains.right)
        while (inputBuffer.remaining() >= frameBytes) {
            for (channel in surround.indices) surround[channel] = if (float) inputBuffer.float else inputBuffer.short.toFloat()
            val centre = surround[CENTRE] * HALF_POWER
            surround[0] = surround[0] * gains.left + centre * (gains.left - both)
            surround[1] = surround[1] * gains.right + centre * (gains.right - both)
            surround[CENTRE] *= both
            surround[SIDE_LEFT] *= gains.left
            surround[SIDE_RIGHT] *= gains.right
            for (sample in surround) if (float) outputBuffer.putFloat(sample.coerceIn(-1f, 1f)) else outputBuffer.putShort(scalePcm16(sample))
        }
    }

    private fun processPcm16(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        gains: StereoBalanceGains
    ) {
        while (inputBuffer.remaining() >= STEREO_PCM16_FRAME_BYTES) {
            val left = inputBuffer.short
            val right = inputBuffer.short
            outputBuffer.putShort(scalePcm16(left, gains.left))
            outputBuffer.putShort(scalePcm16(right, gains.right))
        }
        while (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer.get())
        }
    }

    private fun processFloat(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        gains: StereoBalanceGains
    ) {
        val order = inputBuffer.order()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        while (inputBuffer.remaining() >= STEREO_FLOAT_FRAME_BYTES) {
            val left = inputBuffer.float
            val right = inputBuffer.float
            outputBuffer.putFloat((left * gains.left).coerceIn(-1f, 1f))
            outputBuffer.putFloat((right * gains.right).coerceIn(-1f, 1f))
        }
        while (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer.get())
        }
        inputBuffer.order(order)
        outputBuffer.order(order)
    }

    private fun scalePcm16(sample: Short, gain: Float): Short = scalePcm16(sample.toInt() * gain)

    private fun scalePcm16(sample: Float): Short {
        return sample
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    companion object {
        private const val STEREO_CHANNEL_COUNT = 2
        private const val SURROUND_CHANNEL_COUNT = 6
        private const val CENTRE = 2
        private const val SIDE_LEFT = 4
        private const val SIDE_RIGHT = 5
        private const val HALF_POWER = 0.70710678f
        private const val BYTES_PER_PCM16_SAMPLE = 2
        private const val BYTES_PER_FLOAT_SAMPLE = 4
        private const val STEREO_PCM16_FRAME_BYTES = STEREO_CHANNEL_COUNT * BYTES_PER_PCM16_SAMPLE
        private const val STEREO_FLOAT_FRAME_BYTES = STEREO_CHANNEL_COUNT * BYTES_PER_FLOAT_SAMPLE
    }
}
