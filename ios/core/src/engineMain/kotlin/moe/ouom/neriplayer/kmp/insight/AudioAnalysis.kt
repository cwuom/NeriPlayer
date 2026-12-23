package moe.ouom.neriplayer.kmp.insight

import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatureExtractor
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures

private const val BLOCK = TrackFeatureExtractor.MAX_BLOCK

/** 一首歌边解码边送进来，不在内存里留整首音频。只能在一个线程上用 */
class AudioAnalysis(sampleRate: Int) {
    private val extractor = TrackFeatureExtractor(sampleRate)
    private val mid = FloatArray(BLOCK)
    private val side = FloatArray(BLOCK)

    /** [left] 和 [right] 按下标取采样；单声道时两个取同一份 */
    internal inline fun push(frames: Int, left: (Int) -> Float, right: (Int) -> Float) {
        var done = 0
        while (done < frames) {
            val count = minOf(mid.size, frames - done)
            for (index in 0 until count) {
                val first = left(done + index)
                val second = right(done + index)
                mid[index] = (first + second) * 0.5f
                side[index] = (first - second) * 0.5f
            }
            extractor.push(mid, side, count)
            done += count
        }
    }

    internal fun finish(): TrackFeatures = extractor.finish()
}
