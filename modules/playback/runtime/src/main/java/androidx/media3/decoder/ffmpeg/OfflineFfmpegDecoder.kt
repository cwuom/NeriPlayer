package androidx.media3.decoder.ffmpeg

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

/**
 * 在调用线程上逐包解码，供离线分析使用，输出 16 位 PCM。
 *
 * [FfmpegAudioDecoder] 只对同包可见，因此放在这个包里；直接调用它的解码方法，
 * 不经过它自带的工作线程，省去逐包的线程切换。
 */
@UnstableApi
class OfflineFfmpegDecoder(format: Format) : Closeable {
    // Media3 的解码异常不是 IOException，原样抛出去没有人接得住
    private val decoder = try {
        FfmpegAudioDecoder(format, 1, 1, INITIAL_INPUT_BYTES, false)
    } catch (error: FfmpegDecoderException) {
        throw IOException("FFmpeg decoder could not be opened", error)
    }
    private val input = DecoderInputBuffer(
        DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT,
        FfmpegLibrary.getInputBufferPaddingSize()
    )
    private val output = SimpleDecoderOutputBuffer { }

    /** 解出第一块 PCM 之后才有意义 */
    val channelCount: Int get() = decoder.channelCount
    val sampleRate: Int get() = decoder.sampleRate

    /**
     * 解码一个 [size] 字节的数据包，[fill] 负责写入内容。
     *
     * 损坏或只含头信息的包没有输出，返回 null；返回的缓冲只在下一次调用前有效。
     */
    fun decode(size: Int, fill: (ByteBuffer) -> Unit): ByteBuffer? {
        input.clear()
        input.ensureSpaceForWrite(size)
        val packet = requireNotNull(input.data)
        fill(packet)
        packet.position(0)
        packet.limit(size)
        output.clear()
        decoder.decode(input, output, false)?.let { throw IOException("FFmpeg decoder failed", it) }
        return output.data.takeUnless { output.shouldBeSkipped }
    }

    override fun close() = decoder.release()

    companion object {
        private const val INITIAL_INPUT_BYTES = 16_384

        fun supports(mimeType: String): Boolean = FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType)
    }
}
