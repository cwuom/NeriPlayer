package moe.ouom.neriplayer.core.player.audio.live

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** 假装在播放：声音提前 [aheadSeconds] 写进来，时钟由测试拨动 */
internal class PlayedSound(
    private val rate: Int = 48_000, private val channels: Int = 2, private val encoding: Int = C.ENCODING_PCM_16BIT,
    private val aheadSeconds: Double = 0.5, private val signal: (seconds: Double) -> Double
) {
    var nanos = 5_000_000_000L
    val tap = SoundTap { nanos }
    private var written = 0L
    private var seconds = 0.0

    fun start() = apply {
        tap.open()
        tap.configure(rate, channels, encoding)
        tap.setPlaying(true)
        advance(0.0)
    }

    /** 播放线程每十毫秒来一次，先写够提前量再报进度 */
    fun advance(by: Double) {
        val target = seconds + by
        do {
            val step = minOf(0.01, target - seconds)
            seconds += step
            nanos += (step * 1e9).toLong()
            while (written < (seconds + aheadSeconds) * rate) write(1_024)
            tap.onPosition(BASE_US + (seconds * 1e6).toLong(), 1f)
        } while (target - seconds > 1e-9)
    }

    fun write(frames: Int) {
        val bytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_8BIT -> 1
            else -> 4
        }
        val buffer = ByteBuffer.allocateDirect(frames * channels * bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { index ->
            val value = signal((written + index).toDouble() / rate)
            repeat(channels) { buffer.sample(value) }
        }
        buffer.flip()
        tap.write(buffer, BASE_US + written * 1_000_000 / rate)
        check(buffer.position() == 0) { "只能看，不能消费" }
        written += frames
    }

    private fun ByteBuffer.sample(value: Double) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> putShort((value * 32_767).toInt().toShort())
            C.ENCODING_PCM_FLOAT -> putFloat(value.toFloat())
            C.ENCODING_PCM_8BIT -> put((value * 127 + 128).toInt().toByte())
            C.ENCODING_PCM_32BIT -> putInt((value * Int.MAX_VALUE).toInt())
            else -> (value * 8_388_607).toInt().let { put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
        }
    }

    companion object {
        /** Media3 的时间线不从零开始 */
        const val BASE_US = 1_000_000_000_000L

        fun sine(hertz: Double, amplitude: Double = 0.5): (Double) -> Double = { amplitude * sin(2 * PI * hertz * it) }

        /** 每隔 [interval] 秒敲一下的短促低音 */
        fun kicks(interval: Double, first: Double = 0.0): (Double) -> Double = { time ->
            val since = (time - first).mod(interval)
            if (time < first) 0.0 else 0.8 * exp(-since * 30) * sin(2 * PI * 90 * since)
        }
    }
}
