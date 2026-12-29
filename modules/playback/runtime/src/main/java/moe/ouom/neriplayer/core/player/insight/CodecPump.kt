package moe.ouom.neriplayer.core.player.insight

import android.media.MediaCodec

/** 同步驱动一条系统解码链，直到解码器吐完最后一帧；只用于内置解码器不支持的格式。 */
internal class CodecPump<R>(
    private val reader: AudioSampleReader,
    private val codec: MediaCodec,
    private val sink: PcmSink<R>
) {
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var stopped = false

    /** 中途被叫停，或解码器长时间没有任何动静时返回 null。 */
    fun run(mayContinue: () -> Boolean): R? {
        var stalled = 0
        while (stalled <= MAX_STALLED_POLLS) {
            if (!mayContinue()) return null
            // 先把空闲的输入缓冲全部喂满：一帧一帧地往返，大半时间会花在等线程调度上
            var fed = false
            while (!inputDone && feed(mayContinue)) fed = true
            if (stopped) return null
            when (pull()) {
                Pulled.End -> return sink.finish()
                Pulled.Nothing -> if (fed) stalled = 0 else stalled++
                Pulled.Progress -> stalled = 0
            }
        }
        // 有的解码器不发结束标志；输入已经喂完时输出也已取尽，是否完整由调用方按时长核对
        return if (inputDone) sink.finish() else null
    }

    /** 等到第一块输出，再顺手取走已经解好的其余部分。 */
    private fun pull(): Pulled {
        var result = Pulled.Nothing
        var wait = TIMEOUT_US
        while (true) {
            val index = codec.dequeueOutputBuffer(info, wait)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return result
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) sink.onFormat(codec.outputFormat)
            if (index >= 0 && drain(index)) return Pulled.End
            result = Pulled.Progress
            wait = 0L
        }
    }

    /** 返回是否喂进了一块；没有空闲输入缓冲时立即返回。 */
    private fun feed(mayContinue: () -> Boolean): Boolean {
        val index = codec.dequeueInputBuffer(0L)
        if (index < 0) return false
        val size = reader.next(mayContinue)
        if (size == null) {
            stopped = true
            return false
        }
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
        } else {
            TrackAudioDecoder.rejectTooLong(reader.timeUs)
            reader.copyTo(requireNotNull(codec.getInputBuffer(index)))
            codec.queueInputBuffer(index, 0, size, reader.timeUs, 0)
        }
        return true
    }

    /** 返回是否已经到达流尾。 */
    private fun drain(index: Int): Boolean {
        if (info.size > 0) {
            codec.getOutputBuffer(index)?.let { buffer ->
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                sink.accept(buffer)
            }
        }
        codec.releaseOutputBuffer(index, false)
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    private enum class Pulled { Nothing, Progress, End }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_STALLED_POLLS = 500
    }
}
