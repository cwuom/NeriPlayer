package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** 换算一个点时，两侧各用到这么多个模型采样率的点 */
internal const val RESAMPLE_REACH_FRAMES = 24

/** Kaiser 窗参数，对应约 80 dB 的阻带衰减 */
private const val KAISER_BETA = 7.86
private const val DECIMATE_BLOCK_FRAMES = 1024

private fun besselI0(x: Double): Double {
    var term = 1.0
    var sum = 1.0
    var k = 1
    while (term > sum * 1e-12) {
        term *= (x / (2 * k)) * (x / (2 * k))
        sum += term
        k++
    }
    return sum
}

/**
 * 整数倍换算用的低通滤波器，升采样和降采样共用
 *
 * 系数左右对称，换算前后没有延迟：伴奏等于原曲减去人声，两边错开一个采样点都会留下残余
 * 距离中心整数倍 factor 的系数恰好为零，所以升采样时原有的点保持不变
 */
internal class ResampleKernel(val factor: Int) {
    /** 下标是离中心的距离，单位是高采样率的点；同一相位的系数之和为 1 */
    val taps: FloatArray

    init {
        require(factor >= 2) { "no conversion needed" }
        val reach = RESAMPLE_REACH_FRAMES * factor
        val raw = DoubleArray(reach + 1) { distance ->
            if (distance % factor == 0) return@DoubleArray if (distance == 0) 1.0 else 0.0
            val angle = PI * distance / factor
            val position = distance.toDouble() / reach
            sin(angle) / angle * besselI0(KAISER_BETA * sqrt(1.0 - position * position)) / besselI0(KAISER_BETA)
        }
        val phaseSums = DoubleArray(factor) { phase ->
            if (phase == 0) 1.0 else (-RESAMPLE_REACH_FRAMES until RESAMPLE_REACH_FRAMES).sumOf { raw[abs(phase + it * factor)] }
        }
        taps = FloatArray(reach + 1) { (raw[it] / phaseSums[it % factor]).toFloat() }
    }
}

/** 把源格式 PCM 降到模型的采样率；只在推理线程上使用 */
@UnstableApi
internal class WindowDecimator(private val kernel: ResampleKernel, private val codec: KaraokePcmCodec) {
    private val factor = kernel.factor
    private val reach = RESAMPLE_REACH_FRAMES * factor
    private val block = FloatArray((DECIMATE_BLOCK_FRAMES * factor + 2 * reach) * MODEL_CHANNELS)

    /** source 开头的 sourceFrames 帧降采样成 frames 帧立体声，超出 source 的部分按静音处理 */
    fun decimate(source: ByteBuffer, sourceFrames: Int, target: FloatArray, frames: Int) {
        var done = 0
        while (done < frames) {
            val count = minOf(DECIMATE_BLOCK_FRAMES, frames - done)
            loadBlock(source, sourceFrames, done * factor - reach, count * factor + 2 * reach)
            for (frame in 0 until count) {
                filter((reach + frame * factor) * MODEL_CHANNELS, target, (done + frame) * MODEL_CHANNELS)
            }
            done += count
        }
    }

    private fun loadBlock(source: ByteBuffer, sourceFrames: Int, first: Int, count: Int) {
        val from = first.coerceIn(0, sourceFrames)
        val to = (first + count).coerceIn(from, sourceFrames)
        val offset = from - first
        block.fill(0f, 0, offset * MODEL_CHANNELS)
        codec.decodeStereo(source, codec.byteIndexOf(from), to - from, block, offset * MODEL_CHANNELS)
        block.fill(0f, (offset + to - from) * MODEL_CHANNELS, count * MODEL_CHANNELS)
    }

    private fun filter(center: Int, target: FloatArray, targetIndex: Int) {
        val taps = kernel.taps
        val samples = block
        var left = samples[center]
        var right = samples[center + 1]
        // 距离是 factor 整数倍的系数都是零，直接跳过
        for (phase in 1 until factor) {
            for (distance in phase until taps.size step factor) {
                val tap = taps[distance]
                val before = center - distance * MODEL_CHANNELS
                val after = center + distance * MODEL_CHANNELS
                left += tap * (samples[before] + samples[after])
                right += tap * (samples[before + 1] + samples[after + 1])
            }
        }
        target[targetIndex] = left / factor
        target[targetIndex + 1] = right / factor
    }
}

/**
 * 已经分离好的人声
 *
 * 始终按模型的采样率存放，高采样率的歌也不多占内存，混音时才换算到原曲的采样率
 * start 和 end 以模型采样率的帧计，对外的位置以原曲的帧计；本类不做同步，由持有者加锁
 */
internal class VocalTrack(private val ratio: Int, capacityFrames: Int) {
    private val kernel = if (ratio > 1) ResampleKernel(ratio) else null
    private val reach = if (ratio > 1) RESAMPLE_REACH_FRAMES else 0
    private val samples = SlidingFloats(samplesFor(capacityFrames))
    private val context = FloatArray(if (ratio > 1) (KARAOKE_CHUNK_FRAMES / ratio + 2 + 2 * reach) * MODEL_CHANNELS else 0)
    private val converted = FloatArray(if (ratio > 1) KARAOKE_CHUNK_FRAMES * MODEL_CHANNELS else 0)
    private var start = 0L

    /** 最近一次 [read] 的数据在数组里的起始下标 */
    var readOffset = 0
        private set

    /** 人声已经定稿到这里（不含） */
    var end = 0L
        private set

    fun reset(origin: Long) {
        samples.clear()
        start = origin
        end = origin
    }

    /** 按原曲 capacityFrames 帧重新分配空间，已有的人声保留 */
    fun resize(capacityFrames: Int) = samples.resize(maxOf(samplesFor(capacityFrames), samples.size))

    fun append(data: FloatArray, offsetFrames: Int, frames: Int) {
        samples.append(data, offsetFrames * MODEL_CHANNELS, frames * MODEL_CHANNELS)
        end += frames
    }

    /**
     * 从 from 帧起改用 data 里的人声，原来的开头 fadeFrames 帧淡出，之后的全部丢弃
     * from 要落在已有人声的范围内或紧接在末尾；位置以模型的采样率计
     */
    fun replaceFrom(from: Long, data: FloatArray, offsetFrames: Int, frames: Int, fadeFrames: Int) {
        val fade = minOf(fadeFrames.toLong(), frames.toLong(), end - from).toInt()
        val old = samples.offsetOf(((from - start) * MODEL_CHANNELS).toInt())
        for (frame in 0 until fade) {
            val rising = (frame + 1f) / (fade + 1f)
            for (channel in 0 until MODEL_CHANNELS) {
                val index = (offsetFrames + frame) * MODEL_CHANNELS + channel
                data[index] = data[index] * rising + samples.array[old + frame * MODEL_CHANNELS + channel] * (1f - rising)
            }
        }
        samples.dropLast(((end - from) * MODEL_CHANNELS).toInt())
        end = from
        append(data, offsetFrames, frames)
    }

    /** 从 position 起有多少帧可以混音；complete 表示后面不会再有人声，不必留出换算用的余量 */
    fun readableFrom(position: Long, complete: Boolean): Long {
        val usable = if (complete) end else end - reach
        return (usable * ratio - position).coerceAtLeast(0L)
    }

    /** 丢弃 position 之前不再需要的人声 */
    fun trimTo(position: Long) {
        val stale = minOf(position / ratio - reach, end) - start
        if (stale <= 0L) return
        samples.drop((stale * MODEL_CHANNELS).toInt())
        start += stale
    }

    /** 取原曲采样率下 [position, position + frames) 的人声，数据从返回数组的 [readOffset] 开始 */
    fun read(position: Long, frames: Int): FloatArray {
        if (kernel == null) {
            readOffset = samples.offsetOf(((position - start) * MODEL_CHANNELS).toInt())
            return samples.array
        }
        interpolate(kernel, position, frames)
        readOffset = 0
        return converted
    }

    private fun samplesFor(capacityFrames: Int): Int =
        (capacityFrames / ratio + 1 + reach + KARAOKE_CHUNK_FRAMES) * MODEL_CHANNELS

    private fun interpolate(table: ResampleKernel, position: Long, frames: Int) {
        val base = position / ratio
        val phaseOffset = (position % ratio).toInt()
        loadContext(base - reach + 1, (phaseOffset + frames - 1) / ratio + 2 * reach)
        for (frame in 0 until frames) {
            val point = phaseOffset + frame
            val center = (point / ratio + reach - 1) * MODEL_CHANNELS
            val phase = point % ratio
            val out = frame * MODEL_CHANNELS
            if (phase == 0) {
                converted[out] = context[center]
                converted[out + 1] = context[center + 1]
            } else {
                filter(table.taps, center, phase, out)
            }
        }
    }

    private fun filter(taps: FloatArray, center: Int, phase: Int, out: Int) {
        var left = 0f
        var right = 0f
        for (step in 0 until reach) {
            val before = center - step * MODEL_CHANNELS
            val after = center + (step + 1) * MODEL_CHANNELS
            val beforeTap = taps[step * ratio + phase]
            val afterTap = taps[(step + 1) * ratio - phase]
            left += beforeTap * context[before] + afterTap * context[after]
            right += beforeTap * context[before + 1] + afterTap * context[after + 1]
        }
        converted[out] = left
        converted[out + 1] = right
    }

    // 还没有或已经丢弃的人声按静音处理
    private fun loadContext(first: Long, count: Int) {
        val from = first.coerceIn(start, end)
        val to = (first + count).coerceIn(from, end)
        val offset = if (to > from) (from - first).toInt() else count
        val available = (to - from).toInt()
        context.fill(0f, 0, offset * MODEL_CHANNELS)
        if (available == 0) return
        val source = samples.offsetOf(((from - start) * MODEL_CHANNELS).toInt())
        System.arraycopy(samples.array, source, context, offset * MODEL_CHANNELS, available * MODEL_CHANNELS)
        context.fill(0f, (offset + available) * MODEL_CHANNELS, count * MODEL_CHANNELS)
    }
}
