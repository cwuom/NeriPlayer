package moe.ouom.neriplayer.core.player.audio.analysis

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** 一个乐段：和弦根音、旋律、编配厚度都由参数给定，测试因此知道高潮真正在哪里。 */
internal class SongSection(
    val bars: Int,
    val chords: List<Int>,
    val melody: List<Int>,
    val energy: Float,
    val drums: Boolean,
    val minor: Boolean = false
)

/** 合成有明确段落结构的歌曲，只依赖正弦与噪声，结果逐次一致。 */
internal class SyntheticSong(private val bpm: Float, private val sections: List<SongSection>) {
    private val beat = 60f / bpm
    val barSeconds = beat * 4

    fun startOf(index: Int): Float = sections.take(index).sumOf { it.bars }.toFloat() * barSeconds

    fun features(rate: Int = 22_050, gain: Float = 1f): TrackFeatures {
        val extractor = TrackFeatureExtractor(rate)
        val noise = Random(7)
        for (section in sections) {
            val total = (section.bars * barSeconds * rate).toInt()
            for (start in 0 until total step TrackFeatureExtractor.MAX_BLOCK) {
                val count = minOf(TrackFeatureExtractor.MAX_BLOCK, total - start)
                val samples = FloatArray(count) { section.sampleAt((start + it).toFloat() / rate, noise) * gain }
                // 左声道略轻一点，声场不是完全居中
                extractor.push(FloatArray(count) { samples[it] * 0.99f }, FloatArray(count) { samples[it] * -0.01f }, count)
            }
        }
        return extractor.finish()
    }

    private fun SongSection.sampleAt(time: Float, noise: Random): Float {
        val beatIndex = (time / beat).toInt()
        val inBeat = time - beatIndex * beat
        val root = chords[(beatIndex / 4) % chords.size]
        val third = if (minor) 3 else 4
        val pad = tone(root, time) + tone(root + third, time) + tone(root + 7, time)
        val lead = tone(melody[beatIndex % melody.size] + 12, time) * exp(-inBeat * 2.5f)
        var value = 0.10f * pad + 0.22f * lead
        if (drums) {
            value += 0.75f * sin(2 * PI.toFloat() * 58f * inBeat) * exp(-inBeat * 16f)
            val half = inBeat % (beat / 2)
            value += 0.22f * noise.nextGaussian().toFloat() * exp(-half * 55f)
        }
        return (value * energy).coerceIn(-1f, 1f)
    }

    private fun tone(semitone: Int, time: Float): Float {
        val frequency = 220f * 2f.pow(semitone / 12f)
        return sin(2 * PI.toFloat() * frequency * time) + 0.4f * sin(4 * PI.toFloat() * frequency * time)
    }
}
