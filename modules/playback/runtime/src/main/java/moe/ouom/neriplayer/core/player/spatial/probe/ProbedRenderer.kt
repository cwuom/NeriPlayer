@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.probe

import android.os.SystemClock
import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.sink.SURROUND_CHANNELS
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** 调试页和播放线程之间传话 */
internal class SurroundProbe(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    /** 整首歌并成一个声道，绕着头一圈一圈地换位置 */
    @Volatile
    var circling = false

    /** 声音现在在 [SEATS] 里的第几个 */
    @Volatile
    var seat = 0

    @Volatile
    private var lastHeard = Long.MIN_VALUE / 2

    /** 正在放六声道；暂停一会儿以后也算没在放 */
    val playing: Boolean get() = clock() - lastHeard < IDLE_MS

    fun heard() {
        lastHeard = clock()
    }

    companion object {
        /** 依次是左前、右前、右后、左后在 5.1 里的声道号 */
        val SEATS = intArrayOf(0, 1, 5, 4)
        private const val IDLE_MS = 2_000L
    }
}

/** 平时原样转交，只在调试页打开转圈时改写声音 */
internal class ProbedRenderer(
    private val inner: SurroundRenderer,
    private val format: PcmFormat,
    private val probe: SurroundProbe
) : SurroundRenderer by inner {
    private val blockFrameBytes = SURROUND_CHANNELS * format.frameBytes / format.channelCount
    private val turn = format.sampleRate * SECONDS_PER_SEAT
    private val fade = turn / 40
    private val frame = FloatArray(SURROUND_CHANNELS)
    private var played = 0L

    override fun start(songSeconds: Double) {
        played = 0L
        inner.start(songSeconds)
    }

    override fun pull(): ByteBuffer? {
        val block = inner.pull() ?: return null
        val frames = block.remaining() / blockFrameBytes
        probe.heard()
        if (probe.circling) repeat(frames) { circle(block, it) }
        played += frames
        return block
    }

    private fun circle(block: ByteBuffer, index: Int) {
        val at = played + index
        val inside = (at % turn).toInt()
        val seat = (at / turn % SurroundProbe.SEATS.size).toInt()
        if (index == 0) probe.seat = seat
        val start = block.position() + index * blockFrameBytes
        for (channel in frame.indices) frame[channel] = read(block, start, channel)
        // 低音声道不算，它的内容别的声道里都有；换位置的前后淡出淡入，免得有咔嗒声
        val whole = (frame[0] + frame[1] + frame[4] + frame[5]) / 2 + frame[2] * CENTER
        val gain = minOf(1f, minOf(inside, turn - inside) / fade.toFloat())
        for (channel in frame.indices) write(block, start, channel, if (channel == SurroundProbe.SEATS[seat]) whole * gain else 0f)
    }

    private fun read(block: ByteBuffer, start: Int, channel: Int): Float = when (format.encoding) {
        C.ENCODING_PCM_FLOAT -> block.getFloat(start + channel * Float.SIZE_BYTES)
        C.ENCODING_PCM_16BIT -> block.getShort(start + channel * Short.SIZE_BYTES) / SHORT_SCALE
        else -> 0f
    }

    private fun write(block: ByteBuffer, start: Int, channel: Int, value: Float) {
        when (format.encoding) {
            C.ENCODING_PCM_FLOAT -> block.putFloat(start + channel * Float.SIZE_BYTES, value)
            C.ENCODING_PCM_16BIT -> block.putShort(
                start + channel * Short.SIZE_BYTES, (value * SHORT_SCALE).roundToInt().coerceIn(-32_768, 32_767).toShort()
            )
        }
    }

    private companion object {
        const val SECONDS_PER_SEAT = 2
        const val SHORT_SCALE = 32_768f
        const val CENTER = 0.707f
    }
}
