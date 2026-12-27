@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import androidx.media3.common.C
import androidx.media3.common.ParserException

/** 解码器需要的参数；[version] 是压缩时所用版本的一千倍，[flags] 原样来自文件头 */
internal data class ApeFormat(
    val version: Int,
    val level: Int,
    val flags: Int,
    val bitsPerSample: Int,
    val channelCount: Int,
    val sampleRate: Int
) {
    val bytesPerBlock: Int get() = channelCount * bitsPerSample / 8
}

/**
 * 音频由一帧一帧组成，每帧有几秒到二十几秒，除最后一帧外长度都一样。这里的 block 指各声道同一时刻的一组采样。
 *
 * [frameStarts] 是每一帧在文件里的位置，[dataEnd] 是最后一帧的结尾，不知道时为负数。
 */
internal class ApeHeader(
    val format: ApeFormat,
    private val blocksPerFrame: Int,
    private val finalFrameBlocks: Int,
    private val frameStarts: LongArray,
    private val dataEnd: Long
) {
    init {
        if (format.sampleRate <= 0 || blocksPerFrame <= 0 || finalFrameBlocks !in 1..blocksPerFrame) {
            throw malformed("${format.sampleRate} Hz, $finalFrameBlocks of $blocksPerFrame blocks in the last frame")
        }
    }

    val frameCount: Int get() = frameStarts.size
    val totalBlocks: Long get() = firstBlock(frameCount - 1) + finalFrameBlocks
    val durationUs: Long get() = timeUs(totalBlocks)
    val averageBitrate: Int?
        get() = (dataEnd - frameStarts[0]).takeIf { it > 0 }
            ?.let { (it * C.BITS_PER_BYTE * format.sampleRate / totalBlocks).toInt() }

    fun firstBlock(frame: Int): Long = frame.toLong() * blocksPerFrame
    fun blocks(frame: Int): Int = if (frame == frameCount - 1) finalFrameBlocks else blocksPerFrame
    fun frameOf(block: Long): Int = (block / blocksPerFrame).toInt().coerceAtMost(frameCount - 1)
    fun timeUs(block: Long): Long = block * C.MICROS_PER_SECOND / format.sampleRate

    /** 不早于 [timeUs] 的第一个 block */
    fun blockAt(timeUs: Long): Long =
        ((timeUs * format.sampleRate + C.MICROS_PER_SECOND - 1) / C.MICROS_PER_SECOND).coerceIn(0, totalBlocks)

    /** 压缩数据从第一帧起每 4 字节一组，组内倒序存放；一帧可能从组的中间开始，要退到组的开头去读 */
    fun readStart(frame: Int): Long = frameStarts[frame] - skip(frame)
    fun skip(frame: Int): Int = ((frameStarts[frame] - frameStarts[0]) and 3).toInt()

    /** 这一帧要读的字节数，总是 4 的倍数 */
    fun readSize(frame: Int): Int {
        val end = if (frame < frameCount - 1) frameStarts[frame + 1] else dataEnd
        // 不知道结尾时按原始 PCM 的两倍读，压缩后不会有这么大，实际会先读到文件末尾
        val bytes = if (end > frameStarts[frame]) end - readStart(frame) else 2L * blocks(frame) * format.bytesPerBlock
        if (bytes > MAX_FRAME_BYTES) throw malformed("frame $frame has $bytes bytes")
        return (bytes.toInt() + 3) and 3.inv()
    }

    companion object {
        private const val MAX_FRAME_BYTES = 64 * 1024 * 1024

        fun malformed(message: String): ParserException =
            ParserException.createForMalformedContainer("Monkey's Audio: $message", null)
    }
}
