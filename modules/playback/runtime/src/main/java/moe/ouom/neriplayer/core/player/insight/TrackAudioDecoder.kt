@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.decoder.ffmpeg.OfflineFfmpegDecoder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer

/** 可供离线解码的音频；两种都不需要网络。 */
internal sealed interface TrackAudio {
    /** 区分同一首歌的不同音频：缓存里读不了的，换成下载的文件可能就能读 */
    val identity: String

    data class Local(val uri: String) : TrackAudio {
        override val identity get() = uri
    }

    class Cached(val cache: Cache, val key: String) : TrackAudio {
        override val identity get() = key
    }
}

/** 把整首歌解码一遍，边解码边交给 [PcmConsumer]，不落盘也不在内存里留整首 PCM。 */
internal class TrackAudioDecoder(private val context: Context) {

    /**
     * 系统随时可能收走后台任务的解码器，也可能迟迟不给缓冲区。这些都与歌曲无关，
     * 返回 null 表示这次没轮上；文件本身读不了才抛异常。
     *
     * 每处理一小段就调用 [mayContinue]，返回 false 时立即停下并返回 null。
     */
    fun <R> decode(audio: TrackAudio, consumer: (sampleRate: Int) -> PcmConsumer<R>, mayContinue: () -> Boolean): R? = try {
        AudioSampleReader(audio.dataSource(), audio.mediaUri()).use { reader ->
            val format = reader.readFormat(mayContinue) ?: return@use null
            decodeTrack(reader, format, PcmSink(format, consumer), mayContinue)
        }
    } catch (reclaimed: MediaCodec.CodecException) {
        NPLogger.w(TAG, "解码器不可用，留待下次播放: ${reclaimed.diagnosticInfo}")
        null
    }

    private fun TrackAudio.mediaUri(): Uri = when (this) {
        is TrackAudio.Local -> uri.toUri().takeUnless { it.scheme.isNullOrEmpty() } ?: Uri.fromFile(File(uri))
        // 内容完全由缓存键决定，地址只是占位
        is TrackAudio.Cached -> Uri.Builder().scheme("cache").authority("track").build()
    }

    private fun TrackAudio.dataSource(): DataSource = when (this) {
        is TrackAudio.Local -> DefaultDataSource.Factory(context).createDataSource()
        // 没有上游数据源，读不到的字节直接报错，因此这条路径不可能产生网络流量
        is TrackAudio.Cached -> CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory { key }
            .setUpstreamDataSourceFactory(null)
            .createDataSource()
    }

    private fun <R> decodeTrack(
        reader: AudioSampleReader,
        format: Format,
        sink: PcmSink<R>,
        mayContinue: () -> Boolean
    ): R? {
        val mimeType = format.sampleMimeType ?: throw IOException("Unknown audio codec")
        return when {
            OfflineFfmpegDecoder.supports(mimeType) -> OfflineFfmpegDecoder(format).use { decoder ->
                reader.forEachPacket(sink, mayContinue) { size ->
                    decoder.decode(size, reader::copyTo)?.let { pcm ->
                        sink.onPcm16(decoder.sampleRate, decoder.channelCount)
                        sink.accept(pcm)
                    }
                }
            }
            // WAV 之类本来就是 PCM，不需要解码
            mimeType == MimeTypes.AUDIO_RAW -> {
                val packet = PacketBuffer()
                reader.forEachPacket(sink, mayContinue) { size -> sink.accept(packet.fill(size, reader::copyTo)) }
            }
            else -> decodeWithCodec(reader, format, sink, mayContinue)
        }
    }

    private inline fun <R> AudioSampleReader.forEachPacket(
        sink: PcmSink<R>,
        noinline mayContinue: () -> Boolean,
        handle: (Int) -> Unit
    ): R? {
        while (mayContinue()) {
            val size = next(mayContinue) ?: return null
            if (size < 0) return sink.finish()
            rejectTooLong(timeUs)
            handle(size)
        }
        return null
    }

    private fun <R> decodeWithCodec(
        reader: AudioSampleReader,
        format: Format,
        sink: PcmSink<R>,
        mayContinue: () -> Boolean
    ): R? {
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.sampleMimeType))
        try {
            val configuration = MediaFormatUtil.createMediaFormatFromFormat(format)
            configuration.setInteger(MediaFormat.KEY_PRIORITY, NON_REALTIME_PRIORITY)
            codec.configure(configuration, null, null, 0)
            codec.start()
            return CodecPump(reader, codec, sink).run(mayContinue)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    internal companion object {
        private const val TAG = "TrackInsight"

        /** 让系统优先照顾正在播放的解码器 */
        private const val NON_REALTIME_PRIORITY = 1
        private const val MAX_DURATION_US = TrackInsightAnalyzer.MAX_SECONDS * 1_000_000L

        /** 封装里没写时长的长音频，只有读到这里才知道太长 */
        fun rejectTooLong(timeUs: Long) {
            if (timeUs > MAX_DURATION_US) throw IOException("Audio is too long to analyze")
        }
    }
}

/** 高潮和情绪识别用的特征；[mayContinue] 的含义同 [TrackAudioDecoder.decode]。 */
internal fun TrackAudioDecoder.decodeFeatures(audio: TrackAudio, mayContinue: () -> Boolean): TrackFeatures? =
    decode(audio, ::FeatureConsumer, mayContinue)

/** 反复使用的直接缓冲，按需变大。 */
private class PacketBuffer {
    private var buffer = ByteBuffer.allocateDirect(INITIAL_BYTES)

    fun fill(size: Int, copy: (ByteBuffer) -> Unit): ByteBuffer {
        if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size * 2)
        buffer.clear()
        copy(buffer)
        buffer.flip()
        return buffer
    }

    private companion object {
        const val INITIAL_BYTES = 65_536
    }
}
