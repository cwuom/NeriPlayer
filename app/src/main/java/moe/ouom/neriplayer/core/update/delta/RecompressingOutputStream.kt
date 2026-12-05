package moe.ouom.neriplayer.core.update.delta

import java.io.OutputStream
import java.util.zip.Deflater

/**
 * Turns the patched blob back into APK bytes: ranges listed in the plan are deflated
 * with the recorded level, everything else passes through unchanged.
 */
internal class RecompressingOutputStream(
    private val sink: OutputStream,
    private val ranges: List<DeflateRange>,
    bufferSize: Int = 64 * 1024
) : OutputStream() {
    private val buffer = ByteArray(bufferSize)
    private var position = 0L
    private var index = 0
    private var deflater: Deflater? = null
    private var produced = 0L

    override fun write(value: Int) {
        write(byteArrayOf(value.toByte()), 0, 1)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        var cursor = offset
        var remaining = length
        while (remaining > 0) {
            finishEmptyRangesAtPosition()
            val range = ranges.getOrNull(index)
            val count = if (range == null || position < range.blobOffset) {
                passThrough(bytes, cursor, remaining, range)
            } else {
                compress(bytes, cursor, remaining, range)
            }
            cursor += count
            remaining -= count
        }
    }

    /** 所有压缩区间都必须恰好写完，否则说明补丁与目标布局不一致 */
    fun finishPlan() {
        finishEmptyRangesAtPosition()
        if (index != ranges.size || deflater != null) {
            throw ApkDeltaException("Patched data ended inside a compressed entry")
        }
    }

    override fun flush() = sink.flush()

    override fun close() {
        deflater?.end()
        deflater = null
        sink.close()
    }

    private fun passThrough(bytes: ByteArray, offset: Int, length: Int, next: DeflateRange?): Int {
        val count = if (next == null) length else minOf(length.toLong(), next.blobOffset - position).toInt()
        sink.write(bytes, offset, count)
        position += count
        return count
    }

    private fun compress(bytes: ByteArray, offset: Int, length: Int, range: DeflateRange): Int {
        val count = minOf(length.toLong(), range.end - position).toInt()
        val active = deflater ?: Deflater(range.level, true).also { deflater = it }
        active.setInput(bytes, offset, count)
        while (!active.needsInput()) drain(active, range)
        position += count
        if (position == range.end) finishRange(range)
        return count
    }

    private fun finishEmptyRangesAtPosition() {
        while (true) {
            val range = ranges.getOrNull(index) ?: return
            if (range.uncompressedSize != 0L || range.blobOffset != position) return
            deflater = Deflater(range.level, true)
            finishRange(range)
        }
    }

    private fun finishRange(range: DeflateRange) {
        val active = checkNotNull(deflater)
        active.finish()
        while (!active.finished()) drain(active, range)
        active.end()
        deflater = null
        if (produced != range.compressedSize) {
            throw ApkDeltaException("Recompressed entry size differs from the target")
        }
        produced = 0L
        index++
    }

    private fun drain(active: Deflater, range: DeflateRange) {
        val count = active.deflate(buffer)
        produced += count
        // 设备的 zlib 与发布端输出不同时尽早失败，不必压完整个条目
        if (produced > range.compressedSize) {
            throw ApkDeltaException("Recompressed entry is larger than the target")
        }
        sink.write(buffer, 0, count)
    }
}
