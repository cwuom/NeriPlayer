package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 模型固定处理立体声 */
internal const val MODEL_CHANNELS = 2

private const val PCM_16_SCALE = 32768f
private const val PCM_24_SCALE = 8388608f
private const val PCM_32_SCALE = 2147483648f
private const val PCM_24_MAX = 8388607
private const val PCM_24_MIN = -8388608
private const val SOFT_CLIP_KNEE = 0.9f

// 44.1 和 48 kHz 各用一套频谱布局送入同一个模型，不需要重采样
// 更高的采样率先按整数倍降到这两档，表里是降的倍数
private val SampleRateRatios = mapOf(
    44_100 to 1,
    48_000 to 1,
    88_200 to 2,
    96_000 to 2,
    176_400 to 4,
    192_000 to 4
)
private val SupportedEncodings = setOf(
    C.ENCODING_PCM_16BIT,
    C.ENCODING_PCM_24BIT,
    C.ENCODING_PCM_32BIT,
    C.ENCODING_PCM_FLOAT
)

@UnstableApi
internal data class KaraokePcmFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: Int,
    val frameBytes: Int
) {
    val sampleBytes: Int get() = frameBytes / channelCount

    /** 原曲的采样率是送入模型时的多少倍 */
    val modelRatio: Int get() = SampleRateRatios.getValue(sampleRate)
    val modelSampleRate: Int get() = sampleRate / modelRatio

    companion object {
        fun from(format: Format): KaraokePcmFormat? {
            if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return null
            return of(format.sampleRate, format.channelCount, format.pcmEncoding)
        }

        fun of(sampleRate: Int, channelCount: Int, encoding: Int): KaraokePcmFormat? {
            if (encoding !in SupportedEncodings || sampleRate !in SampleRateRatios) return null
            if (channelCount !in 1..MODEL_CHANNELS) return null
            return KaraokePcmFormat(sampleRate, channelCount, encoding, Util.getPcmFrameSize(encoding, channelCount))
        }
    }
}

/** 两路响度，1 表示原始响度 */
internal data class MixGains(val vocal: Float, val accompaniment: Float) {
    val isUnity: Boolean get() = vocal == 1f && accompaniment == 1f
    val isUniform: Boolean get() = vocal == accompaniment

    /** 没有人声可用时的响度：两路只能一起调，取较响的一路，不会比用户设的更响 */
    fun withoutVocals(): MixGains = if (isUniform) this else maxOf(vocal, accompaniment).let { MixGains(it, it) }

    /** 朝目标移动，每一路最多变化 maxDelta */
    fun approach(goal: MixGains, maxDelta: Float): MixGains = MixGains(
        vocal = vocal + (goal.vocal - vocal).coerceIn(-maxDelta, maxDelta),
        accompaniment = accompaniment + (goal.accompaniment - accompaniment).coerceIn(-maxDelta, maxDelta)
    )

    companion object {
        val Unity = MixGains(1f, 1f)
    }
}

/** 只在超过拐点后才起作用的软限幅，避免加大某一路响度时出现削波 */
internal fun softClip(value: Float): Float {
    if (!value.isFinite()) return 0f
    val magnitude = abs(value)
    if (magnitude <= SOFT_CLIP_KNEE) return value
    val over = (magnitude - SOFT_CLIP_KNEE) / (1f - SOFT_CLIP_KNEE)
    if (!over.isFinite()) return if (value < 0f) -1f else 1f
    val shaped = SOFT_CLIP_KNEE + (1f - SOFT_CLIP_KNEE) * (over / (1f + over))
    return if (value < 0f) -shaped else shaped
}

/** 源格式 PCM 与模型使用的立体声 float 之间的转换；source 必须是小端序 */
@UnstableApi
internal class KaraokePcmCodec(private val format: KaraokePcmFormat) {
    private val channels = format.channelCount
    private val sampleBytes = format.sampleBytes

    fun byteIndexOf(frame: Int): Int = frame * format.frameBytes

    // 两路响度相同时人声项抵消，衰减时不经过软限幅，也不把 32 位整数先转成 float
    fun scale(source: ByteBuffer, sourceIndex: Int, frames: Int, from: Float, to: Float, target: ByteBuffer) {
        val step = (to - from) / frames
        var index = sourceIndex
        var writeIndex = target.position()
        for (frame in 1..frames) {
            val gain = from + step * frame
            repeat(channels) {
                if (gain <= 1f && format.encoding == C.ENCODING_PCM_32BIT) {
                    target.putInt(writeIndex, (source.getInt(index) * gain.toDouble()).roundToInt())
                } else {
                    val value = readSample(source, index) * gain
                    writeSample(target, writeIndex, if (gain > 1f) softClip(value) else value)
                }
                index += sampleBytes
                writeIndex += sampleBytes
            }
        }
        target.position(writeIndex)
    }

    /** 读出 frames 帧并展开成立体声；单声道复制到两个声道 */
    fun decodeStereo(source: ByteBuffer, sourceIndex: Int, frames: Int, target: FloatArray, targetOffset: Int) {
        var index = sourceIndex
        var out = targetOffset
        repeat(frames) {
            val left = readSample(source, index)
            val right = if (channels == 1) left else readSample(source, index + sampleBytes)
            target[out] = left
            target[out + 1] = right
            index += format.frameBytes
            out += MODEL_CHANNELS
        }
    }

    /**
     * 输出 = 伴奏响度 × 原曲 + (人声响度 − 伴奏响度) × 人声
     * 响度在这一段内从 from 线性过渡到 to，结果写到 target 的当前位置
     */
    fun mix(
        source: ByteBuffer,
        sourceIndex: Int,
        vocals: FloatArray,
        vocalsOffset: Int,
        frames: Int,
        from: MixGains,
        to: MixGains,
        target: ByteBuffer
    ) {
        val vocalStep = (to.vocal - from.vocal) / frames
        val accompanimentStep = (to.accompaniment - from.accompaniment) / frames
        var index = sourceIndex
        var vocalIndex = vocalsOffset
        var writeIndex = target.position()
        for (frame in 0 until frames) {
            val accompaniment = from.accompaniment + accompanimentStep * (frame + 1)
            val difference = from.vocal + vocalStep * (frame + 1) - accompaniment
            if (channels == 1) {
                val vocal = 0.5f * (vocals[vocalIndex] + vocals[vocalIndex + 1])
                writeSample(target, writeIndex, softClip(accompaniment * readSample(source, index) + difference * vocal))
            } else {
                val left = accompaniment * readSample(source, index) + difference * vocals[vocalIndex]
                val right = accompaniment * readSample(source, index + sampleBytes) + difference * vocals[vocalIndex + 1]
                writeSample(target, writeIndex, softClip(left))
                writeSample(target, writeIndex + sampleBytes, softClip(right))
            }
            index += format.frameBytes
            writeIndex += format.frameBytes
            vocalIndex += MODEL_CHANNELS
        }
        target.position(writeIndex)
    }

    private fun readSample(source: ByteBuffer, index: Int): Float = when (format.encoding) {
        C.ENCODING_PCM_16BIT -> source.getShort(index) / PCM_16_SCALE
        C.ENCODING_PCM_24BIT -> readInt24(source, index) / PCM_24_SCALE
        C.ENCODING_PCM_32BIT -> source.getInt(index) / PCM_32_SCALE
        else -> source.getFloat(index).takeIf { it.isFinite() } ?: 0f
    }

    private fun writeSample(target: ByteBuffer, index: Int, value: Float) {
        when (format.encoding) {
            C.ENCODING_PCM_16BIT ->
                target.putShort(index, (value * PCM_16_SCALE).roundToInt().coerceIn(-32768, 32767).toShort())
            C.ENCODING_PCM_24BIT ->
                writeInt24(target, index, (value * PCM_24_SCALE).roundToInt().coerceIn(PCM_24_MIN, PCM_24_MAX))
            C.ENCODING_PCM_32BIT -> target.putInt(
                index,
                (value.toDouble() * PCM_32_SCALE).roundToLong()
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            )
            else -> target.putFloat(index, value)
        }
    }

    private fun readInt24(source: ByteBuffer, index: Int): Int {
        val low = source.get(index).toInt() and 0xFF
        val middle = source.get(index + 1).toInt() and 0xFF
        val high = source.get(index + 2).toInt()
        return (high shl 16) or (middle shl 8) or low
    }

    private fun writeInt24(target: ByteBuffer, index: Int, value: Int) {
        target.put(index, value.toByte())
        target.put(index + 1, (value shr 8).toByte())
        target.put(index + 2, (value shr 16).toByte())
    }
}
