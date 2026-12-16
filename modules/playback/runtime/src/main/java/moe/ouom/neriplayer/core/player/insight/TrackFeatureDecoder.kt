package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.net.toUri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatureExtractor
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer

/** 可供离线解码的音频；两种都不需要网络。 */
internal sealed interface TrackAudio {
    data class Local(val uri: String) : TrackAudio
    class Cached(val source: MediaDataSource) : TrackAudio
}

/** 把整首歌解码成特征；边解码边提取，不落盘也不在内存里留整首 PCM。 */
internal class TrackFeatureDecoder(private val context: Context) {

    /**
     * 解码器数量有限，系统随时可能收走后台任务的那一个，也可能迟迟不给缓冲区。这些都与歌曲无关，
     * 返回 null 表示这次没轮上；文件本身读不了才抛异常。
     *
     * 每处理一小段就调用 [mayContinue]，返回 false 时立即停下并返回 null。
     */
    fun decode(audio: TrackAudio, mayContinue: () -> Boolean): TrackFeatures? {
        val extractor = MediaExtractor()
        try {
            extractor.open(audio)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track to analyze")
            extractor.selectTrack(track)
            return decodeTrack(extractor, extractor.getTrackFormat(track), mayContinue)
        } catch (reclaimed: MediaCodec.CodecException) {
            NPLogger.w(TAG, "解码器不可用，留待下次播放: ${reclaimed.diagnosticInfo}")
            return null
        } finally {
            runCatching { extractor.release() }
            if (audio is TrackAudio.Cached) runCatching { audio.source.close() }
        }
    }

    private fun MediaExtractor.open(audio: TrackAudio) {
        when (audio) {
            is TrackAudio.Cached -> setDataSource(audio.source)
            is TrackAudio.Local -> {
                val uri = audio.uri.toUri()
                if (uri.scheme.isNullOrEmpty()) setDataSource(audio.uri) else setDataSource(context, uri, null)
            }
        }
    }

    private fun decodeTrack(
        extractor: MediaExtractor,
        format: MediaFormat,
        mayContinue: () -> Boolean
    ): TrackFeatures? {
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            format.setInteger(MediaFormat.KEY_PRIORITY, NON_REALTIME_PRIORITY)
            codec.configure(format, null, null, 0)
            codec.start()
            return CodecPump(extractor, codec, PcmFeatureSink(format)).run(mayContinue)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private companion object {
        const val TAG = "TrackInsight"

        /** 让系统优先照顾正在播放的解码器 */
        const val NON_REALTIME_PRIORITY = 1
    }
}

/** 同步驱动一条解码链，直到解码器吐完最后一帧。 */
private class CodecPump(
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val sink: PcmFeatureSink
) {
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false

    /** 中途被叫停，或解码器长时间没有任何动静时返回 null。 */
    fun run(mayContinue: () -> Boolean): TrackFeatures? {
        var stalled = 0
        while (stalled <= MAX_STALLED_POLLS) {
            if (!mayContinue()) return null
            // 先把空闲的输入缓冲全部喂满：一帧一帧地往返，大半时间会花在等线程调度上
            var fed = false
            while (!inputDone && feed()) fed = true
            when (pull(TIMEOUT_US)) {
                Pulled.End -> return sink.finish()
                Pulled.Nothing -> if (fed) stalled = 0 else stalled++
                Pulled.Progress -> stalled = 0
            }
        }
        // 有的解码器不发结束标志；输入已经喂完时输出也已取尽，是否完整由调用方按时长核对
        return if (inputDone) sink.finish() else null
    }

    /** 等到第一块输出，再顺手取走已经解好的其余部分。 */
    private fun pull(timeoutUs: Long): Pulled {
        var result = Pulled.Nothing
        var wait = timeoutUs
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
    private fun feed(): Boolean {
        val index = codec.dequeueInputBuffer(0L)
        if (index < 0) return false
        val size = extractor.readSampleData(requireNotNull(codec.getInputBuffer(index)), 0)
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
        } else {
            // 封装里没写时长的长音频，只有读到这里才知道太长
            if (extractor.sampleTime > MAX_DURATION_US) throw IOException("Audio is too long to analyze")
            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
            extractor.advance()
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
        const val MAX_DURATION_US = TrackInsightAnalyzer.MAX_SECONDS * 1_000_000L
    }
}

/** 把解码器输出的各种 PCM 编码统一成浮点立体声，喂给特征提取器。 */
internal class PcmFeatureSink(initial: MediaFormat) {
    private var channels = initial.integer(MediaFormat.KEY_CHANNEL_COUNT, 2)
    private var sampleRate = initial.integer(MediaFormat.KEY_SAMPLE_RATE, 44_100)
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private var extractor: TrackFeatureExtractor? = null

    fun onFormat(format: MediaFormat) {
        channels = format.integer(MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
        encoding = format.integer(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        val rate = format.integer(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
        // 中途换采样率的流极少见，时间轴会错位，宁可放弃也不给出错误的高潮点
        if (rate != sampleRate && extractor != null) throw IOException("Sample rate changed while analyzing")
        sampleRate = rate
    }

    fun accept(buffer: ByteBuffer) {
        val target = extractor ?: TrackFeatureExtractor(sampleRate).also { extractor = it }
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val bytesPerSample = bytesPerSample()
        val frames = buffer.remaining() / (bytesPerSample * channels)
        repeat(frames) {
            val left = buffer.nextSample()
            val right = if (channels > 1) buffer.nextSample() else left
            // 多声道内容只取前两声道，其余声道对结构判断没有帮助
            if (channels > 2) buffer.position(buffer.position() + (channels - 2) * bytesPerSample)
            target.push(left, right)
        }
    }

    fun finish(): TrackFeatures = extractor?.finish() ?: throw IOException("Decoder produced no audio")

    private fun bytesPerSample(): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> throw IOException("Unsupported PCM encoding: $encoding")
    }

    private fun ByteBuffer.nextSample(): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> short / 32_768f
        AudioFormat.ENCODING_PCM_FLOAT -> float
        AudioFormat.ENCODING_PCM_32BIT -> int / 2_147_483_648f
        else -> {
            val low = get().toInt() and 0xFF
            val middle = get().toInt() and 0xFF
            (get().toInt() shl 16 or (middle shl 8) or low) / 8_388_608f
        }
    }

    private fun MediaFormat.integer(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback
}
