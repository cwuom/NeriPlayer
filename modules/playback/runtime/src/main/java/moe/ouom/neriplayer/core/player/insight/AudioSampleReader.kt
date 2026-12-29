@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import moe.ouom.neriplayer.core.player.engine.PlaybackExtractorsFactory

/**
 * 从头到尾顺序读出一个文件里第一条音轨的压缩数据包。
 *
 * 解封装与播放器用的是同一套实现，播放器能放的文件这里就能读。系统自带的那套
 * 在部分设备上认不出 MP4 里的高采样率 FLAC，而且每一个包都要跨进程往返。
 */
internal class AudioSampleReader(private val source: DataSource, private val uri: Uri) : Closeable {
    private val track = SampleBuffer()
    private val tracks = FirstAudioTrack(track)
    private val position = PositionHolder()
    private var input: ExtractorInput
    private var ended = false
    private val extractor = try {
        input = open(0L)
        recognize().also { it.init(tracks) }
    } catch (error: IOException) {
        // 构造失败时调用方拿不到对象，打开的文件要在这里关上
        source.close()
        throw error
    }

    /** 没有音轨时抛出 [IOException]；中途 [mayContinue] 返回 false 时不再往后读，返回 null。 */
    fun readFormat(mayContinue: () -> Boolean): Format? {
        while (track.format == null && !ended && !tracks.withoutAudio) {
            if (!mayContinue()) return null
            advance()
        }
        return track.format ?: throw IOException("No audio track to analyze")
    }

    /** 移到下一个包并返回字节数，到达末尾时为 -1；声音比画面短得多的视频要找很久，中途被叫停时返回 null。 */
    fun next(mayContinue: () -> Boolean): Int? {
        while (!track.moveToNext()) {
            if (ended) return -1
            if (!mayContinue()) return null
            advance()
        }
        return track.size
    }

    /** 当前包的时间戳 */
    val timeUs: Long get() = track.timeUs

    fun copyTo(target: ByteBuffer) = track.copyTo(target)

    override fun close() {
        runCatching { extractor.release() }
        runCatching { source.close() }
    }

    private fun advance() {
        when (extractor.read(input, position)) {
            Extractor.RESULT_END_OF_INPUT -> ended = true
            Extractor.RESULT_SEEK -> input = open(position.position)
        }
    }

    private fun open(from: Long): ExtractorInput {
        source.close()
        val remaining = source.open(DataSpec.Builder().setUri(uri).setPosition(from).build())
        val length = if (remaining == C.LENGTH_UNSET.toLong()) remaining else from + remaining
        return DefaultExtractorInput(source, from, length)
    }

    private fun recognize(): Extractor =
        PlaybackExtractorsFactory().createExtractors(uri, source.responseHeaders).firstOrNull(::accepts)
            ?: throw IOException("Unrecognized audio container")

    private fun accepts(candidate: Extractor): Boolean = try {
        candidate.sniff(input)
    } catch (_: EOFException) {
        false
    } finally {
        input.resetPeekPosition()
    }
}

/** 视频、封面与字幕轨都丢弃，只留第一条音轨。 */
private class FirstAudioTrack(private val audio: TrackOutput) : ExtractorOutput {
    private var audioId: Int? = null
    private var allFound = false

    /** 轨道都报完了还没有音轨，再往后读也不会有；很大的无声视频因此不用读到底 */
    val withoutAudio: Boolean get() = allFound && audioId == null

    override fun track(id: Int, type: Int): TrackOutput {
        if (type != C.TRACK_TYPE_AUDIO || audioId != null && audioId != id) return DiscardingTrackOutput()
        audioId = id
        return audio
    }

    override fun endTracks() {
        allFound = true
    }

    override fun seekMap(seekMap: SeekMap) = Unit
}

/** 解封装器先写数据、后报边界；这里攒着字节，直到知道一个包从哪到哪。 */
private class SampleBuffer : TrackOutput {
    private class Boundary(val start: Int, val size: Int, val timeUs: Long)

    private var bytes = ByteArray(INITIAL_BYTES)
    private var written = 0
    private val pending = ArrayDeque<Boundary>()
    private var current: Boundary? = null

    var format: Format? = null
        private set
    val size: Int get() = current?.size ?: 0
    val timeUs: Long get() = current?.timeUs ?: 0L

    fun moveToNext(): Boolean {
        val next = pending.removeFirstOrNull()
        if (next == null) discardConsumed()
        current = next
        return next != null
    }

    fun copyTo(target: ByteBuffer) {
        current?.let { target.put(bytes, it.start, it.size) }
    }

    /** 已经报过边界的包都取走了，剩下的字节属于还没写完的那个包，挪到最前面。 */
    private fun discardConsumed() {
        val consumed = current?.let { it.start + it.size } ?: return
        bytes.copyInto(bytes, 0, consumed, written)
        written -= consumed
    }

    private fun reserve(extra: Int) {
        if (written + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, written + extra))
    }

    override fun format(format: Format) {
        this.format = format
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        reserve(length)
        val read = input.read(bytes, written, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return read
            throw EOFException()
        }
        written += read
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        reserve(length)
        data.readBytes(bytes, written, length)
        written += length
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        pending += Boundary(written - offset - size, size, timeUs)
    }

    private companion object {
        const val INITIAL_BYTES = 128 * 1024
    }
}
