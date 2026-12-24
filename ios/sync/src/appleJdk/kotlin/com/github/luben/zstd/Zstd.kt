@file:Suppress("PackageDirectoryMismatch")

package com.github.luben.zstd

import com.squareup.zstd.ZSTD_e_end
import com.squareup.zstd.getErrorName
import com.squareup.zstd.zstdCompressor
import com.squareup.zstd.zstdDecompressor
import java.io.IOException
import java.io.InputStream
import java.io.checkRange

private const val COMPRESSION_LEVEL = 100
private const val WINDOW_LOG = 101
private const val CHECKSUM_FLAG = 201

class ZstdException(message: String) : RuntimeException(message)

private fun check(result: Long): Long {
    getErrorName(result)?.let { throw ZstdException(it) }
    return result
}

/** 一次压缩一整块；参数名和安卓用的 zstd-jni 相同 */
class ZstdCompressCtx : AutoCloseable {
    private val compressor = zstdCompressor()

    fun setLevel(level: Int): ZstdCompressCtx = apply { check(compressor.setParameter(COMPRESSION_LEVEL, level)) }
    fun setWindowLog(log: Int): ZstdCompressCtx = apply { check(compressor.setParameter(WINDOW_LOG, log)) }
    fun setChecksum(enabled: Boolean): ZstdCompressCtx = apply { check(compressor.setParameter(CHECKSUM_FLAG, if (enabled) 1 else 0)) }

    fun compress(bytes: ByteArray): ByteArray {
        // 输出一次放得下时，压缩库会把原始大小写进帧头，结果与安卓一致
        val output = ByteArray(bound(bytes.size))
        val left = check(compressor.compressStream2(output, output.size, 0, bytes, bytes.size, 0, ZSTD_e_end))
        if (left != 0L) throw ZstdException("compressed data does not fit")
        return output.copyOf(compressor.outputBytesProcessed)
    }

    override fun close() = compressor.close()

    private fun bound(size: Int): Int = size + (size ushr 8) + (if (size < 131072) (131072 - size) ushr 11 else 0) + 64
}

class ZstdInputStreamNoFinalizer(private val source: InputStream) : InputStream() {
    private val decompressor = zstdDecompressor()
    private val input = ByteArray(64 * 1024)
    private var position = 0
    private var limit = 0
    private var frameDone = true
    private var maximumWindow = 1L shl 27
    private var sourceDone = false
    private val single = ByteArray(1)

    fun setLongMax(log: Int): ZstdInputStreamNoFinalizer = apply { maximumWindow = 1L shl log }

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (length == 0) return 0
        while (true) {
            if (frameDone) {
                if (!prepareFrame()) return -1
                frameDone = false
            }
            if (position == limit && !fill() && sourceDone) {
                // 输入用完但帧没结束，可能还有没吐完的内容，先问一次再判定损坏
                val produced = step(bytes, offset, length)
                if (produced > 0) return produced
                if (!frameDone) throw IOException("Truncated source")
                continue
            }
            val produced = step(bytes, offset, length)
            if (produced > 0) return produced
        }
    }

    private fun step(bytes: ByteArray, offset: Int, length: Int): Int {
        val result = decompressor.decompressStream(bytes, offset + length, offset, input, limit, position)
        getErrorName(result)?.let { throw IOException(it) }
        position += decompressor.inputBytesProcessed
        if (result == 0L) frameDone = true
        return decompressor.outputBytesProcessed
    }

    private fun fill(): Boolean {
        if (sourceDone) return false
        position = 0
        limit = source.read(input, 0, input.size).coerceAtLeast(0)
        if (limit == 0) sourceDone = true
        return limit > 0
    }

    /** 帧头不一定一次读全，凑够再看；窗口超过上限的数据直接拒绝，免得恶意归档撑爆内存 */
    private fun prepareFrame(): Boolean {
        input.copyInto(input, 0, position, limit)
        limit -= position
        position = 0
        while (limit < FRAME_HEADER && !sourceDone) {
            val count = source.read(input, limit, input.size - limit)
            if (count < 0) sourceDone = true else limit += count
        }
        if (limit == 0) return false
        if (limit >= 6 && number(0, 4) == MAGIC && window() > maximumWindow) throw IOException("Frame requires too much memory for decoding")
        return true
    }

    private fun window(): Long {
        val descriptor = input[4].toInt() and 0xff
        val singleSegment = descriptor and 0x20 != 0
        if (!singleSegment) {
            val value = input[5].toInt() and 0xff
            val base = 1L shl (10 + (value shr 3))
            return base + (base shr 3) * (value and 7)
        }
        val start = 5 + intArrayOf(0, 1, 2, 4)[descriptor and 3]
        val size = intArrayOf(1, 2, 4, 8)[descriptor shr 6]
        if (limit < start + size) return 0L
        return number(start, size) + if (size == 2) 256 else 0
    }

    private fun number(start: Int, size: Int): Long {
        var value = 0L
        for (index in size - 1 downTo 0) value = (value shl 8) or (input[start + index].toLong() and 0xff)
        return value
    }

    override fun close() {
        decompressor.close()
        source.close()
    }

    private companion object {
        const val FRAME_HEADER = 18
        const val MAGIC = 0xFD2FB528L
    }
}
