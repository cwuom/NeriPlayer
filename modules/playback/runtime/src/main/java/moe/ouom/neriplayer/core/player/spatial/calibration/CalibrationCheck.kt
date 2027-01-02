@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.calibration

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.sink.NativeSurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialRoute
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialWay

/** 按刚量到的结果，把扫频校正成播放时会送出去的样子；做不到时为空 */
internal fun interface CalibrationTone {
    fun corrected(sweep: FloatArray, ears: List<Float>): FloatArray?
}

/** 用的就是放歌时的那个渲染器，复测的才是真的会听到的 */
internal object PlayerTone : CalibrationTone {
    private const val FLOAT_BYTES = 4
    private val stereo = PcmFormat(CalibrationSweep.RATE, channelCount = 2, encoding = C.ENCODING_PCM_FLOAT, frameBytes = 2 * FLOAT_BYTES)

    override fun corrected(sweep: FloatArray, ears: List<Float>): FloatArray? {
        // 左右放一样的，原样铺开时各去各的音箱，取左前那一路
        val placed = placed(FloatArray(sweep.size * stereo.channelCount) { sweep[it / stereo.channelCount] }, ears) ?: return null
        val channels = placed.size / sweep.size
        return FloatArray(sweep.size) { placed[it * channels] }
    }

    /** [sound] 左右交错，铺开以后各声道交错，帧数不变 */
    fun placed(sound: FloatArray, ears: List<Float>): FloatArray? {
        val renderer = NativeSurroundRenderer.create(null, stereo, SpatialRoute.SYSTEM, { PLAIN }, { ears }) ?: return null
        try {
            return through(renderer, sound)
        } finally {
            renderer.release()
        }
    }

    internal fun through(renderer: SurroundRenderer, sound: FloatArray): FloatArray {
        val input = ByteBuffer.allocateDirect(sound.size * FLOAT_BYTES).order(ByteOrder.nativeOrder())
        input.asFloatBuffer().put(sound)
        val out = FloatArray(sound.size / stereo.channelCount * renderer.channels)
        var at = 0
        fun drain() {
            while (true) {
                val block = renderer.pull()?.asFloatBuffer() ?: return
                val count = minOf(block.remaining(), out.size - at)
                block.get(out, at, count)
                at += count
            }
        }
        renderer.start(0.0)
        while (input.hasRemaining()) {
            renderer.push(input)
            drain()
        }
        renderer.finish()
        drain()
        return out
    }

    private val PLAIN = SpatialTaste(way = SpatialWay.PLAIN)
}

/** 校准前后，整首歌比没经过空间音频时高低多少。[checked] 是复测出来的，没复测过时按做法推算 */
class CalibrationEffect(private val ears: List<Float>, checked: List<Float>? = null) {
    /** 再低就没量到 */
    private val first = (0 until HEADPHONE_BANDS).first { it == HEADPHONE_BANDS - 1 || ears[it * HEADPHONE_PARTS + FRONT] > 0f }

    val before: List<Float> = curve { band -> ears[band * HEADPHONE_PARTS + FRONT] + USUAL_SAME * ears[band * HEADPHONE_PARTS + FRONT_PAIR].toDouble() }

    /** 推算时高出来的压平，凹陷只补一点，和核心库的做法一样 */
    val after: List<Float> = checked ?: before.map { it - it.coerceIn(-MOST_LIFT, MOST_CUT) }

    /** 校准前后平均偏了多少分贝；没复测过的说不准，为空 */
    val apart: Pair<Float, Float>? = checked?.let { apartOf(before) to apartOf(it) }

    /** 复测出来反而更偏，不如不校正 */
    internal val worse: Boolean get() = apart?.let { (was, now) -> now > was + NOISE } ?: false

    private fun curve(power: (band: Int) -> Double): List<Float> = CalibrationCurve.around { decibels(power(maxOf(it, first))) }

    /** [heard] 是校正好以后再放的 [CalibrationStep.check]，[plain] 是普通立体声的参照 */
    internal fun checkedWith(plain: HeardStep, heard: CalibrationTakes): CalibrationEffect = CalibrationEffect(ears, curve { band ->
        val (near, far, both) = CalibrationStep.check.map { heard.first(it).power(band) / plain.power(band) }
        val most = sqrt(near * far)
        (near + far) / 2 + USUAL_SAME * ((both - near - far) / 2).coerceIn(-most, most)
    })

    private companion object {
        /** 平常的歌左右有六成是一样的，和核心库在 1 kHz 以上用的差不多 */
        const val USUAL_SAME = 0.6f
        const val FRONT = 1
        const val FRONT_PAIR = 3
        const val MOST_LIFT = 2f
        const val MOST_CUT = 6f

        /** 同一副耳机量两次也会差这么多 */
        const val NOISE = 0.5f

        fun apartOf(curve: List<Float>): Float = sqrt(curve.map { it * it }.average()).toFloat()
    }
}
