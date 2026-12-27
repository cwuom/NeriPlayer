@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import androidx.media3.common.ParserException
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import java.io.Closeable

internal interface ApeDecoder : Closeable {
    /** 开始解一帧，[blocks] 是这一帧的长度；[data] 从 4 字节一组的开头算起，[skip] 是组内要跳过的字节 */
    fun begin(data: ByteArray, size: Int, skip: Int, blocks: Int): Boolean

    /** 取出这一帧的下一段 PCM，每段不超过 [MAX_BLOCKS]，返回字节数；取完是 0，数据损坏是 -1 */
    fun decode(output: ByteArray): Int

    companion object {
        /** 每次最多取这么多，和 FFmpeg 平时一次解的一样多 */
        const val MAX_BLOCKS = 4608
    }
}

/** native 部分在 tools_pub/ffmpeg-android，编进了应用自带的 FFmpeg 解码库 */
internal class FfmpegApeDecoder(format: ApeFormat) : ApeDecoder {
    private var handle = if (!FfmpegLibrary.isAvailable()) 0L else with(format) {
        nativeCreate(version, level, flags, bitsPerSample, channelCount, sampleRate)
    }

    init {
        if (handle == 0L) throw ParserException.createForUnsupportedContainerFeature("Monkey's Audio: no decoder for $format")
    }

    override fun begin(data: ByteArray, size: Int, skip: Int, blocks: Int): Boolean = nativeBegin(handle, data, size, skip, blocks)

    override fun decode(output: ByteArray): Int = nativeDecode(handle, output)

    override fun close() {
        nativeRelease(handle)
        handle = 0L
    }

    private external fun nativeCreate(version: Int, level: Int, flags: Int, bits: Int, channels: Int, sampleRate: Int): Long
    private external fun nativeBegin(handle: Long, data: ByteArray, size: Int, skip: Int, blocks: Int): Boolean
    private external fun nativeDecode(handle: Long, output: ByteArray): Int
    private external fun nativeRelease(handle: Long)
}
