package moe.ouom.neriplayer.core.player.karaoke.engine

import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.abs

private const val LEGACY_MAGIC = 0x4E565231
private const val MAGIC = 0x4E565232
private const val HEADER_BYTES = 8
private const val CHECKSUM_BYTES = Int.SIZE_BYTES

/** 量化步长是满幅的 1/4096，误差约 -83 dBFS，叠在伴奏上听不出来 */
private const val SCALE = 4096f
private const val MAX_LEVEL = 8f
private const val BLOCK_FRAMES = 2048
private const val HISTORY = 3
private const val ORDER_BITS = 2
private const val PARAMETER_BITS = 5
private const val SILENT_BLOCK = 31
private const val ESCAPE_ZEROS = 24
private const val RAW_BITS = 24

/**
 * 把一段立体声人声压成很小的数据：量化后做中侧变换、逐块线性预测，残差用 Rice 编码
 * 思路与 FLAC 相同。没有人声的段落几乎不占空间
 */
internal object VocalPacker {
    private val maxSample = (MAX_LEVEL * SCALE).toInt()
    private val maxDifference = maxSample * 2
    // 零阶预测始终可选，最优残差的平均绝对值不会超过两声道最大差值
    private val maxParameter = Int.SIZE_BITS - 1 - (2 * maxDifference).countLeadingZeroBits()

    fun fitsWindow(size: Long, frames: Int, sampleCount: Int): Boolean {
        if (frames !in 1..sampleCount / MODEL_CHANNELS) return false
        val blocks = (frames.toLong() + BLOCK_FRAMES - 1) / BLOCK_FRAMES
        val headers = blocks * (ORDER_BITS + PARAMETER_BITS)
        val bitsPerSample = ESCAPE_ZEROS + maxOf(RAW_BITS, maxParameter)
        val bits = MODEL_CHANNELS * (headers + frames.toLong() * bitsPerSample)
        val maximum = HEADER_BYTES + CHECKSUM_BYTES + (bits + Byte.SIZE_BITS - 1) / Byte.SIZE_BITS
        return size in HEADER_BYTES.toLong()..minOf(maximum, Int.MAX_VALUE.toLong())
    }

    /** 含有无效数值时返回 null */
    fun pack(samples: FloatArray, frames: Int): ByteArray? {
        if (frames !in 1..samples.size / MODEL_CHANNELS) return null
        for (index in 0 until frames * MODEL_CHANNELS) if (!samples[index].isFinite()) return null
        val writer = BitWriter(HEADER_BYTES + frames)
        writer.write(MAGIC, Int.SIZE_BITS)
        writer.write(frames, Int.SIZE_BITS)
        val channels = Array(MODEL_CHANNELS) { IntArray(HISTORY + BLOCK_FRAMES) }
        var start = 0
        while (start < frames) {
            val count = minOf(BLOCK_FRAMES, frames - start)
            quantize(samples, start, count, channels)
            channels.forEach { packBlock(it, count, writer) }
            start += count
        }
        return writer.finish()
    }

    /** 数据不完整或长度对不上时返回 false，target 的内容不可用 */
    fun unpack(data: ByteArray, target: FloatArray, frames: Int): Boolean {
        if (!fitsWindow(data.size.toLong(), frames, target.size)) return false
        val header = ByteBuffer.wrap(data)
        if (header.getInt(Int.SIZE_BYTES) != frames) return false
        val end = when (header.getInt(0)) {
            LEGACY_MAGIC -> data.size
            MAGIC -> {
                val offset = data.size - CHECKSUM_BYTES
                if (offset < HEADER_BYTES || checksum(data, offset) != header.getInt(offset)) return false
                offset
            }
            else -> return false
        }
        val reader = BitReader(data, end)
        val channels = Array(MODEL_CHANNELS) { IntArray(HISTORY + BLOCK_FRAMES) }
        var start = 0
        while (start < frames) {
            val count = minOf(BLOCK_FRAMES, frames - start)
            for (channel in channels) if (!unpackBlock(channel, count, reader)) return false
            if (!restore(channels, start, count, target)) return false
            start += count
        }
        return reader.atEnd()
    }

    private fun quantize(samples: FloatArray, start: Int, count: Int, channels: Array<IntArray>) {
        val (middle, side) = channels
        for (frame in 0 until count) {
            val index = (start + frame) * MODEL_CHANNELS
            val left = level(samples[index])
            val right = level(samples[index + 1])
            middle[HISTORY + frame] = (left + right) shr 1
            side[HISTORY + frame] = left - right
        }
    }

    private fun level(sample: Float): Int = Math.round(sample.coerceIn(-MAX_LEVEL, MAX_LEVEL) * SCALE)

    private fun restore(channels: Array<IntArray>, start: Int, count: Int, target: FloatArray): Boolean {
        val (middle, side) = channels
        for (frame in 0 until count) {
            val difference = side[HISTORY + frame]
            // 求平均时丢掉的最低位和差值的奇偶相同，可以还原
            val sum = (middle[HISTORY + frame] shl 1) or (difference and 1)
            val left = (sum + difference) shr 1
            val right = (sum - difference) shr 1
            if (left !in -maxSample..maxSample || right !in -maxSample..maxSample) return false
            val index = (start + frame) * MODEL_CHANNELS
            target[index] = left / SCALE
            target[index + 1] = right / SCALE
        }
        channels.forEach { keepHistory(it, count) }
        return true
    }

    private fun packBlock(values: IntArray, count: Int, writer: BitWriter) {
        val (order, total) = bestOrder(values, count)
        if (total == 0L) {
            writer.write(order, ORDER_BITS)
            writer.write(SILENT_BLOCK, PARAMETER_BITS)
        } else {
            val mean = (2 * total / count).toInt()
            val parameter = if (mean <= 1) 0 else Int.SIZE_BITS - 1 - mean.countLeadingZeroBits()
            writer.write(order, ORDER_BITS)
            writer.write(parameter, PARAMETER_BITS)
            for (index in HISTORY until HISTORY + count) {
                writer.writeRice(zigzag(values[index] - predict(values, index, order)), parameter)
            }
        }
        keepHistory(values, count)
    }

    private fun unpackBlock(values: IntArray, count: Int, reader: BitReader): Boolean {
        val order = reader.read(ORDER_BITS)
        val parameter = reader.read(PARAMETER_BITS)
        if (parameter > maxParameter && parameter != SILENT_BLOCK) return false
        for (index in HISTORY until HISTORY + count) {
            val residual = if (parameter == SILENT_BLOCK) 0 else unzigzag(reader.readRice(parameter))
            // 无效值参与下一帧预测会放大误差，必须在写入历史之前拦截
            val value = residual + predict(values, index, order)
            if (reader.overrun || value !in -maxDifference..maxDifference) return false
            values[index] = value
        }
        return true
    }

    private fun bestOrder(values: IntArray, count: Int): Pair<Int, Long> {
        var best = 0
        var bestTotal = Long.MAX_VALUE
        for (order in 0..HISTORY) {
            var total = 0L
            for (index in HISTORY until HISTORY + count) total += abs(values[index] - predict(values, index, order))
            if (total < bestTotal) {
                best = order
                bestTotal = total
            }
        }
        return best to bestTotal
    }

    private fun predict(values: IntArray, index: Int, order: Int): Int = when (order) {
        0 -> 0
        1 -> values[index - 1]
        2 -> 2 * values[index - 1] - values[index - 2]
        else -> 3 * (values[index - 1] - values[index - 2]) + values[index - 3]
    }

    // 下一块的预测要用到这一块末尾的几个值；末块可能比历史还短，所以从后往前数
    private fun keepHistory(values: IntArray, count: Int) = values.copyInto(values, 0, count, count + HISTORY)

    private fun zigzag(value: Int): Int = (value shl 1) xor (value shr (Int.SIZE_BITS - 1))

    private fun unzigzag(value: Int): Int = (value ushr 1) xor -(value and 1)
}

private fun checksum(data: ByteArray, length: Int): Int =
    CRC32().apply { update(data, 0, length) }.value.toInt()

private class BitWriter(expectedBytes: Int) {
    private var bytes = ByteArray(expectedBytes)
    private var size = 0
    private var pending = 0L
    private var pendingBits = 0

    fun write(value: Int, bits: Int) {
        pending = (pending shl bits) or (value.toLong() and ((1L shl bits) - 1))
        pendingBits += bits
        while (pendingBits >= Byte.SIZE_BITS) {
            pendingBits -= Byte.SIZE_BITS
            append((pending shr pendingBits).toByte())
        }
    }

    fun writeRice(value: Int, parameter: Int) {
        val quotient = value ushr parameter
        if (quotient < ESCAPE_ZEROS) {
            write(1, quotient + 1)
            write(value, parameter)
        } else {
            write(0, ESCAPE_ZEROS)
            write(value, RAW_BITS)
        }
    }

    fun finish(): ByteArray {
        if (pendingBits > 0) write(0, Byte.SIZE_BITS - pendingBits)
        val data = bytes.copyOf(size + CHECKSUM_BYTES)
        ByteBuffer.wrap(data).putInt(size, checksum(data, size))
        return data
    }

    private fun append(value: Byte) {
        if (size == bytes.size) bytes = bytes.copyOf(size + size / 2 + HEADER_BYTES)
        bytes[size++] = value
    }
}

private class BitReader(private val bytes: ByteArray, private val end: Int) {
    private var position = HEADER_BYTES
    private var pending = 0L
    private var pendingBits = 0

    /** 读过了头；之后读到的都是 0 */
    var overrun = false
        private set

    fun atEnd(): Boolean = position == end && pending and ((1L shl pendingBits) - 1) == 0L

    fun read(bits: Int): Int {
        fill(bits)
        pendingBits -= bits
        return ((pending ushr pendingBits) and ((1L shl bits) - 1)).toInt()
    }

    fun readRice(parameter: Int): Int {
        var zeros = 0
        while (zeros < ESCAPE_ZEROS && read(1) == 0) zeros++
        return if (zeros == ESCAPE_ZEROS) read(RAW_BITS) else (zeros shl parameter) or read(parameter)
    }

    private fun fill(bits: Int) {
        while (pendingBits < bits) {
            val next = if (position < end) bytes[position].toLong() and 0xFF else 0L
            if (position++ >= end) overrun = true
            pending = (pending shl Byte.SIZE_BITS) or next
            pendingBits += Byte.SIZE_BITS
        }
    }
}
