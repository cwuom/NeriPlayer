package moe.ouom.neriplayer.mod.live

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec

/** 编出来的声音，每分钟 120 拍。没有歌在播放时，试运行和预览图用它 */
object LiveSamples {
    private const val BEATS_PER_SECOND = 2

    /** [place] 从低音到高音是 0 到 1 */
    fun band(place: Float, seconds: Float, level: Float, beat: Float): Float {
        val slope = 1f - 0.55f * place
        val ripple = 0.72f + 0.16f * sin(place * 23f + seconds * 2.3f) + 0.12f * sin(place * 61f - seconds * 3.7f)
        val kick = beat * exp(-place * 8f) * 0.35f
        return (slope * ripple * level * 1.25f + kick).coerceIn(0f, 1f)
    }

    /** [place] 从左到右是 0 到 1 */
    fun wave(place: Float, seconds: Float, level: Float): Float {
        val turn = 2f * PI.toFloat() * place
        return (level * (0.6f * sin(turn * 2f) + 0.25f * sin(turn * 5f + seconds) + 0.1f * sin(turn * 11f - seconds * 2f))).coerceIn(-1f, 1f)
    }

    internal fun frame(index: Int, spec: ModLiveSpec): ModLiveFrame {
        val seconds = index.toFloat() / spec.fps
        val beats = index * BEATS_PER_SECOND / spec.fps
        val isBeat = index == 0 || beats != (index - 1) * BEATS_PER_SECOND / spec.fps
        val pulse = exp(-(seconds - beats.toFloat() / BEATS_PER_SECOND) * 7f)
        val level = 0.4f + 0.3f * pulse
        fun average(from: Float, to: Float) = (0..4).map { band(from + (to - from) * it / 4, seconds, level, pulse) }.average().toFloat()
        return ModLiveFrame(
            positionMs = (seconds * 1_000).toLong(),
            bands = FloatArray(spec.bands) { band((it + 0.5f) / spec.bands, seconds, level, pulse) },
            low = average(0f, 0.3f), mid = average(0.3f, 0.77f), high = average(0.77f, 1f),
            rms = level * 0.4f, peak = level, beat = if (isBeat) 0.8f else 0f,
            waveform = FloatArray(spec.waveform) { wave(it.toFloat() / spec.waveform, seconds, level) }
        )
    }
}
