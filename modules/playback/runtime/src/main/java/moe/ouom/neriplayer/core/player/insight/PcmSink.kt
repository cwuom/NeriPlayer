@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.media.AudioFormat
import android.media.MediaFormat
import androidx.media3.common.Format
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatureExtractor
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures

/** 按顺序接收整首歌的声音，最后给出结果。 */
internal interface PcmConsumer<out R> {
    /** [mid] 与 [side] 是左右声道的半和与半差，可以就地改写，返回后不能再引用 */
    fun push(mid: FloatArray, side: FloatArray, count: Int)

    /** 只在整首都送完之后调用一次 */
    fun finish(): R
}

/** 同一次解码给两边用；[second] 可能就地改写数组，所以总是后给它 */
internal class SharedPcm<R>(private val first: PcmConsumer<R>, private val second: PcmConsumer<*>) : PcmConsumer<R> {
    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        first.push(mid, side, count)
        second.push(mid, side, count)
    }

    override fun finish(): R {
        second.finish()
        return first.finish()
    }
}

internal class FeatureConsumer(sampleRate: Int) : PcmConsumer<TrackFeatures> {
    private val extractor = TrackFeatureExtractor(sampleRate)

    override fun push(mid: FloatArray, side: FloatArray, count: Int) = extractor.push(mid, side, count)

    override fun finish(): TrackFeatures = extractor.finish()
}

/** 把各种 PCM 编码统一成半和与半差两路浮点，整块交给 [PcmConsumer]；知道采样率之后才创建它。 */
internal class PcmSink<R>(declared: Format, private val open: (sampleRate: Int) -> PcmConsumer<R>) {
    private var channels = declared.channelCount.coerceAtLeast(1)
    private var sampleRate = declared.sampleRate
    private var encoding = declared.pcmEncoding.takeUnless { it == Format.NO_VALUE } ?: AudioFormat.ENCODING_PCM_16BIT
    private var consumer: PcmConsumer<R>? = null

    private val mid = FloatArray(TrackFeatureExtractor.MAX_BLOCK)
    private val side = FloatArray(TrackFeatureExtractor.MAX_BLOCK)
    private var shorts = ShortArray(0)

    fun onFormat(format: MediaFormat) = update(
        format.integer(MediaFormat.KEY_SAMPLE_RATE, sampleRate),
        format.integer(MediaFormat.KEY_CHANNEL_COUNT, channels),
        format.integer(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
    )

    fun onPcm16(rate: Int, channelCount: Int) = update(rate, channelCount, AudioFormat.ENCODING_PCM_16BIT)

    private fun update(rate: Int, channelCount: Int, pcmEncoding: Int) {
        channels = channelCount.coerceAtLeast(1)
        encoding = pcmEncoding
        // 中途换采样率的流极少见，时间轴会错位，宁可放弃也不给出错误的高潮点
        if (rate != sampleRate && consumer != null) throw IOException("Sample rate changed while analyzing")
        sampleRate = rate
    }

    fun accept(buffer: ByteBuffer) {
        val target = consumer ?: newConsumer().also { consumer = it }
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        var frames = buffer.remaining() / (bytesPerSample() * channels)
        while (frames > 0) {
            val count = minOf(frames, mid.size)
            if (encoding == AudioFormat.ENCODING_PCM_16BIT) splitShorts(buffer, count) else splitSamples(buffer, count)
            target.push(mid, side, count)
            frames -= count
        }
    }

    private fun newConsumer(): PcmConsumer<R> {
        if (sampleRate <= 0) throw IOException("Unknown sample rate")
        return open(sampleRate)
    }

    fun finish(): R = consumer?.finish() ?: throw IOException("Decoder produced no audio")

    /** 绝大多数解码器都输出 16 位，先整块搬进数组再算，比逐个读取快得多。 */
    private fun splitShorts(buffer: ByteBuffer, count: Int) {
        val total = count * channels
        if (shorts.size < total) shorts = ShortArray(total)
        buffer.asShortBuffer().get(shorts, 0, total)
        buffer.position(buffer.position() + total * Short.SIZE_BYTES)
        val source = shorts
        val second = if (channels > 1) 1 else 0
        var position = 0
        for (index in 0 until count) {
            val left = source[position].toInt()
            // 多声道内容只取前两声道，其余声道对结构判断没有帮助
            val right = source[position + second].toInt()
            mid[index] = (left + right) * HALF_SHORT
            side[index] = (left - right) * HALF_SHORT
            position += channels
        }
    }

    private fun splitSamples(buffer: ByteBuffer, count: Int) {
        val skipped = (channels - 2).coerceAtLeast(0) * bytesPerSample()
        for (index in 0 until count) {
            val left = buffer.nextSample()
            val right = if (channels > 1) buffer.nextSample() else left
            buffer.position(buffer.position() + skipped)
            mid[index] = (left + right) * 0.5f
            side[index] = (left - right) * 0.5f
        }
    }

    private fun bytesPerSample(): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> throw IOException("Unsupported PCM encoding: $encoding")
    }

    private fun ByteBuffer.nextSample(): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> float
        // 只有 8 位用无符号数，128 才是零点
        AudioFormat.ENCODING_PCM_8BIT -> ((get().toInt() and 0xFF) - 128) / 128f
        AudioFormat.ENCODING_PCM_32BIT -> int / 2_147_483_648f
        else -> {
            val low = get().toInt() and 0xFF
            val middle = get().toInt() and 0xFF
            (get().toInt() shl 16 or (middle shl 8) or low) / 8_388_608f
        }
    }

    private fun MediaFormat.integer(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback

    private companion object {
        const val HALF_SHORT = 1f / 65_536f
    }
}
