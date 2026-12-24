package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

private val SupportedEncodings = setOf(
    C.ENCODING_PCM_16BIT,
    C.ENCODING_PCM_FLOAT,
    C.ENCODING_PCM_24BIT,
    C.ENCODING_PCM_32BIT
)

@UnstableApi
internal data class PcmFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: Int,
    val frameBytes: Int
) {
    companion object {
        fun from(format: Format, maxChannels: Int): PcmFormat? {
            if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return null
            if (format.pcmEncoding !in SupportedEncodings) return null
            if (format.channelCount !in 1..maxChannels || format.sampleRate !in 8_000..768_000) return null
            return PcmFormat(
                sampleRate = format.sampleRate,
                channelCount = format.channelCount,
                encoding = format.pcmEncoding,
                frameBytes = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            )
        }
    }
}

/**
 * 处理结果与输入等长、零延迟的 PCM 环节
 *
 * 下游未完全接收前持续提交同一块处理结果，每块只处理一次；
 * 输入缓冲只在全部写出后才标记为已消费
 */
@UnstableApi
internal abstract class PcmTransformSink(
    delegate: AudioSink,
    private val allocateDirect: (Int) -> ByteBuffer
) : ForwardingAudioSink(delegate) {
    private var pendingInput: ByteBuffer? = null
    private var passthroughInput: ByteBuffer? = null
    private val emptyBuffer = ByteBuffer.allocate(0)
    private var processed = emptyBuffer
    private var staging = emptyBuffer

    /** 返回真表示 [render] 已经处理好这一块；返回假时原样交给下游 */
    protected abstract fun processIntoPending(buffer: ByteBuffer): Boolean

    /** 在播放线程上跑 native，两个缓冲都是直接缓冲。负数表示失败 */
    protected abstract fun renderPcm(input: ByteBuffer, output: ByteBuffer, size: Int): Int

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (passthroughInput === buffer) return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pendingInput !== buffer) {
            clearPending()
            if (!processIntoPending(buffer)) return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (!super.handleBuffer(processed, presentationTimeUs, encodedAccessUnitCount)) return false
        buffer.position(buffer.limit())
        pendingInput = null
        return true
    }

    // 下游未完全接收的原始缓冲必须原样重交，处理开关只能在缓冲边界生效
    private fun passThrough(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        passthroughInput = if (handled) null else buffer
        return handled
    }

    /** 处理 [buffer] 里剩下的声音，返回 [renderPcm] 的结果；分不到内存时也是负数，原来的数据还在 */
    protected fun render(buffer: ByteBuffer, frameBytes: Int): Int {
        val size = buffer.remaining()
        val alignedSize = size - size % frameBytes
        val input = directInput(buffer, size) ?: return -1
        val output = processedBuffer(size) ?: return -1
        val status = renderPcm(input, output, alignedSize)
        if (status < 0) return status
        for (index in alignedSize until size) {
            output.put(index, input.get(input.position() + index))
        }
        output.position(0)
        output.limit(size)
        pendingInput = buffer
        return status
    }

    protected fun clearPending() {
        pendingInput = null
        passthroughInput = null
    }

    protected fun releaseBuffers() {
        processed = emptyBuffer
        staging = emptyBuffer
    }

    private fun scratchBuffer(size: Int): ByteBuffer? = try {
        allocateDirect(size).order(ByteOrder.nativeOrder())
    } catch (_: OutOfMemoryError) {
        // 原始 PCM 尚未消费，当前块仍可交给下游
        null
    }

    private fun directInput(buffer: ByteBuffer, size: Int): ByteBuffer? {
        if (buffer.isDirect) return buffer
        if (staging.capacity() < size) {
            staging = scratchBuffer(size) ?: return null
        }
        staging.clear()
        staging.put(buffer.duplicate())
        staging.flip()
        return staging
    }

    private fun processedBuffer(size: Int): ByteBuffer? {
        if (processed.capacity() < size) {
            processed = scratchBuffer(maxOf(size, processed.capacity() * 2)) ?: return null
        }
        processed.clear()
        return processed
    }
}
