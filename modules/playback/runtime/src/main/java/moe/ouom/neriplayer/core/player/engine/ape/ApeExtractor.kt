@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.engine.ape.ApeHeader.Companion.malformed

/**
 * 读 Monkey's Audio（.ape）文件，直接交出解好的 PCM。
 *
 * 解码放在这里而不是播放器的解码环节：那边一次要拿到一整帧的结果，而一帧 APE 最长有二十几秒，
 * 排队的几帧就要占上百 MB。这里解一小段交一段，占用和播放 WAV 一样。
 */
internal class ApeExtractor(private val openDecoder: (ApeFormat) -> ApeDecoder = ::FfmpegApeDecoder) : Extractor {
    private lateinit var output: ExtractorOutput
    private var song: ApeSong? = null

    override fun sniff(input: ExtractorInput): Boolean = ApeHeaderReader.recognizes(input)

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        song?.let { return it.read(input, seekPosition) }
        val header = ApeHeaderReader(input).read()
        val track = output.track(0, C.TRACK_TYPE_AUDIO)
        song = ApeSong(header, openDecoder(header.format), track)
        output.endTracks()
        track.format(header.outputFormat())
        output.seekMap(ApeSeekMap(header))
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        song?.seek(timeUs)
    }

    override fun release() {
        song?.close()
        song = null
    }

    private fun ApeHeader.outputFormat(): Format = Format.Builder()
        .setContainerMimeType(MIME_TYPE)
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(format.channelCount)
        .setSampleRate(format.sampleRate)
        .setPcmEncoding(Util.getPcmEncoding(format.bitsPerSample))
        .setAverageBitrate(averageBitrate ?: Format.NO_VALUE)
        .setMaxInputSize(ApeDecoder.MAX_BLOCKS * format.bytesPerBlock)
        .build()

    private class ApeSeekMap(private val header: ApeHeader) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = header.durationUs

        /** 读取从帧的开头开始，但交出去的 PCM 正好从要求的时间开始 */
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val block = header.blockAt(timeUs)
            return SeekMap.SeekPoints(SeekPoint(header.timeUs(block), header.readStart(header.frameOf(block))))
        }
    }

    companion object {
        const val MIME_TYPE = "audio/x-ape"
    }
}

/** 每次 [read] 只读一段数据或者交出一段 PCM，播放器随时可以停下 */
private class ApeSong(private val header: ApeHeader, private val decoder: ApeDecoder, private val track: TrackOutput) {
    private val bytesPerBlock = header.format.bytesPerBlock
    private val pcm = ByteArray(ApeDecoder.MAX_BLOCKS * bytesPerBlock)
    private var data = ByteArray(0)
    private var filled = 0

    private var frame = 0
    private var state = State.READING
    private var truncated = false
    private var decodedAny = false

    /** 要播放的位置往后都解不出，已经回到第一帧接着找 */
    private var wrapped = false

    /** 下一段 PCM 的位置；[from] 之前的是跳转后不需要的部分 */
    private var block = 0L
    private var from = 0L

    private enum class State { READING, DECODING, DAMAGED }

    fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (state != State.READING) {
            emit()
            return Extractor.RESULT_CONTINUE
        }
        if (truncated || frame == header.frameCount) {
            if (decodedAny) return Extractor.RESULT_END_OF_INPUT
            if (wrapped || header.frameOf(from) == 0) throw malformed("no frame can be decoded")
            wrapped = true
            openFrame(0)
            return Extractor.RESULT_CONTINUE
        }
        val ahead = header.readStart(frame) + filled - input.position
        if (ahead !in 0..MAX_SKIP_BYTES) {
            seekPosition.position = input.position + ahead
            return Extractor.RESULT_SEEK
        }
        input.skipFully(ahead.toInt())
        readFrame(input)
        return Extractor.RESULT_CONTINUE
    }

    fun seek(timeUs: Long) = startAt(header.blockAt(timeUs))

    private fun startAt(first: Long) {
        from = first
        wrapped = false
        openFrame(header.frameOf(first))
    }

    private fun openFrame(index: Int) {
        frame = index
        block = header.firstBlock(index)
        state = State.READING
        filled = 0
        truncated = false
    }

    fun close() = decoder.close()

    private fun readFrame(input: ExtractorInput) {
        val size = header.readSize(frame)
        if (data.size < size) data = data.copyOf(size)
        val read = input.read(data, filled, size - filled)
        if (read != C.RESULT_END_OF_INPUT) filled += read
        truncated = read == C.RESULT_END_OF_INPUT && frame < header.frameCount - 1
        if (filled == size || read == C.RESULT_END_OF_INPUT) begin()
    }

    private fun begin() {
        val end = header.readStart(frame) + filled
        val accepted = decoder.begin(data, filled and 3.inv(), header.skip(frame), header.blocks(frame))
        state = State.DECODING
        // 两帧交界的那 4 字节同时属于下一帧，留着就不用往回读
        val shared = if (frame == header.frameCount - 1) 0 else (end - header.readStart(frame + 1)).coerceIn(0, 4).toInt()
        data.copyInto(data, 0, filled - shared, filled)
        filled = shared
        if (!accepted) onDamaged()
    }

    private fun emit() {
        if (state == State.DECODING) {
            val size = decoder.decode(pcm)
            if (size <= 0) return onDamaged()
            val skippedDamage = !decodedAny && frame != header.frameOf(from)
            decodedAny = true
            if (skippedDamage) startAt(from) else emit(size / bytesPerBlock)
        } else {
            pcm.fill(if (header.format.bitsPerSample == 8) SILENCE_8_BIT else 0)
            emit(minOf(frameEnd() - block, ApeDecoder.MAX_BLOCKS.toLong()).toInt())
        }
    }

    private fun emit(count: Int) {
        val unwanted = (from - block).coerceIn(0, count.toLong()).toInt()
        if (unwanted < count) {
            val size = (count - unwanted) * bytesPerBlock
            track.sampleData(ParsableByteArray(pcm).apply { position = unwanted * bytesPerBlock }, size)
            track.sampleMetadata(header.timeUs(block + unwanted), C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        }
        block += count
        if (block >= frameEnd()) nextFrame()
    }

    /**
     * 坏掉的一帧用静音补齐，后面的照常播放。还没解出过任何一段时先不出静音，接着试后面的帧，再试前面的：
     * 解得出就回到要播放的位置重来，全都解不出说明整个文件读不了，这时报错而不是放一整首静音。
     */
    private fun onDamaged() {
        NPLogger.w(TAG, "第 ${frame + 1}/${header.frameCount} 帧从 ${header.timeUs(block) / 1000} 毫秒起损坏: truncated=$truncated, playable=$decodedAny")
        if (truncated || !decodedAny) nextFrame() else state = State.DAMAGED
    }

    private fun frameEnd(): Long = header.firstBlock(frame) + header.blocks(frame)

    private fun nextFrame() {
        frame++
        block = header.firstBlock(frame)
        state = State.READING
    }

    private companion object {
        const val TAG = "ApeExtractor"
        const val SILENCE_8_BIT = 0x80.toByte()

        /** 只差一点时读过去，不必重新打开文件或连接 */
        const val MAX_SKIP_BYTES = 256L * 1024
    }
}
