package moe.ouom.neriplayer.ui.playback.visual.mod

import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.live.SoundRequest
import moe.ouom.neriplayer.mod.live.LiveSamples

/** 着色器里那两条图的数值：画面每走一帧就往听到的声音靠过去一点，怎么交给显卡由各自的平台做 */
internal class ModLiveStrips(private val drawsWaveform: Boolean) {
    private class Latest(val bands: FloatArray, val waveform: FloatArray)

    @Volatile
    private var latest: Latest? = null
    val bands = FloatArray(BANDS)

    /** 每一段刚才到过的最高处，慢慢落下来 */
    val peaks = FloatArray(BANDS)
    private val target = FloatArray(BANDS)
    val wave = FloatArray(POINTS)
    private val targetWave = FloatArray(POINTS)
    private var updatedNanos = 0L

    /** 一直运行到被取消 */
    suspend fun listen() = LiveSound.listen(SoundRequest(BANDS, FRAMES_PER_SECOND, if (drawsWaveform) POINTS else 0)) {
        latest = Latest(it.bands.copyOf(), it.waveform.copyOf())
    }

    /** 画面比分析快，中间的几帧往新的值靠过去；没有新的声音就慢慢落到零 */
    fun advance(now: Long) {
        val heard = latest
        latest = null
        if (heard != null) updatedNanos = now
        val silent = now - updatedNanos > SILENT_NANOS
        if (heard != null) {
            heard.bands.copyInto(target)
            heard.waveform.copyInto(targetWave)
        } else if (silent) {
            target.fill(0f)
            targetWave.fill(0f)
        }
        for (band in 0 until BANDS) {
            bands[band] += (target[band] - bands[band]) * if (silent) FADE else FOLLOW
            peaks[band] = maxOf(bands[band], peaks[band] - PEAK_FALL)
        }
        for (point in 0 until POINTS) wave[point] += (targetWave[point] - wave[point]) * FOLLOW
    }

    /** 画一张不动的图时，用编出来的声音 */
    fun freeze(seconds: Float, level: Float, beat: Float) {
        for (band in 0 until BANDS) {
            bands[band] = LiveSamples.band((band + 0.5f) / BANDS, seconds, level, beat)
            peaks[band] = (bands[band] + 0.04f).coerceAtMost(1f)
        }
        for (point in 0 until POINTS) wave[point] = LiveSamples.wave(point.toFloat() / POINTS, seconds, level)
    }

    companion object {
        const val SPECTRUM = "spectrum"
        const val WAVEFORM = "waveform"
        const val BANDS = 64
        const val POINTS = 128
        private const val FRAMES_PER_SECOND = 30
        private const val FOLLOW = 0.55f
        private const val FADE = 0.12f
        private const val PEAK_FALL = 0.006f
        private const val SILENT_NANOS = 250_000_000L
    }
}
