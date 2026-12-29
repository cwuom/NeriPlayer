package moe.ouom.neriplayer.platform.recognition.fingerprint

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/** 指纹里的一个点：第 [frame] 帧的第 [bin] 个频点，[level] 是比整段平均高出多少（自然对数） */
internal data class SpectrumPeak(val bin: Int, val frame: Int, val level: Float)

private const val FFT_SIZE = 2048
private const val HOP = 160

/** 100 Hz 到 4 kHz，手机外放和麦克风都留得住的频段 */
private const val FIRST_BIN = 25
private const val BAND = 999
private const val SMALLEST_LEVEL = 1.1920929E-6f

/** 取谱峰的近邻、背景和压制范围，数值都与曲库一侧相同，改了就对不上 */
private const val PEAK_REACH = 1
private const val BACKGROUND_BINS = 10
private const val BACKGROUND_FRAMES = 5
private const val RIVAL_BINS = 30
private const val RIVAL_FRAMES = 8

/** [samples] 必须是 8 kHz 单声道；不足一帧时没有谱峰 */
internal fun findSpectrumPeaks(samples: FloatArray): List<SpectrumPeak> {
    if (samples.size < FFT_SIZE) return emptyList()
    val spectrum = LevelMap.of(samples)
    return spectrum.localMaxima()
        .filter(spectrum::standsOut)
        .filterNot(spectrum::hasLouderRival)
        .map { it.copy(bin = it.bin + FIRST_BIN) }
        .sortedWith(compareBy(SpectrumPeak::frame, SpectrumPeak::bin))
}

/** 每个频点、每一帧比整段平均响多少；同一频点的各帧连续存放 */
private class LevelMap(private val levels: FloatArray, private val frames: Int) {

    fun localMaxima(): List<SpectrumPeak> = buildList {
        for (bin in 0 until BAND) {
            var frame = 0
            while (frame < frames) {
                val level = levels[bin * frames + frame]
                if (hasLouder(bin, frame, PEAK_REACH, PEAK_REACH, level)) {
                    frame++
                } else {
                    add(SpectrumPeak(bin, frame, level))
                    // 紧挨着谱峰的下一帧不再考虑，静音这种全平的地方才不会每一帧都算
                    frame += 2
                }
            }
        }
    }

    /** 比周围明显响才算数，稳定的底噪不进指纹 */
    fun standsOut(peak: SpectrumPeak): Boolean {
        if (peak.level <= 0f) return false
        var sum = 0f
        var count = 0
        for (bin in around(peak.bin, BACKGROUND_BINS, BAND)) {
            for (frame in around(peak.frame, BACKGROUND_FRAMES, frames)) {
                sum += levels[bin * frames + frame]
                count++
            }
        }
        val background = sum / count
        return background > 2f || peak.level - background > 1f
    }

    fun hasLouderRival(peak: SpectrumPeak): Boolean =
        hasLouder(peak.bin, peak.frame, RIVAL_BINS, RIVAL_FRAMES, peak.level)

    private fun hasLouder(bin: Int, frame: Int, binReach: Int, frameReach: Int, level: Float): Boolean {
        val near = around(frame, frameReach, frames)
        for (row in around(bin, binReach, BAND)) {
            for (column in near) {
                if (levels[row * frames + column] > level) return true
            }
        }
        return false
    }

    private fun around(center: Int, reach: Int, size: Int): IntRange =
        maxOf(0, center - reach)..minOf(size - 1, center + reach)

    companion object {
        private val window = FloatArray(FFT_SIZE) { (0.54 - 0.46 * cos(2 * PI * it / (FFT_SIZE - 1))).toFloat() }

        fun of(samples: FloatArray): LevelMap {
            val frames = 1 + (samples.size - FFT_SIZE) / HOP
            val levels = FloatArray(BAND * frames)
            val fft = RealFft(FFT_SIZE)
            val windowed = FloatArray(FFT_SIZE)
            val power = FloatArray(FIRST_BIN + BAND)
            for (frame in 0 until frames) {
                for (index in windowed.indices) windowed[index] = samples[frame * HOP + index] * window[index]
                fft.powerSpectrum(windowed, power)
                for (bin in 0 until BAND) levels[bin * frames + frame] = levelOf(power[FIRST_BIN + bin])
            }
            val mean = (levels.sumOf(Float::toDouble) / levels.size).toFloat()
            for (index in levels.indices) levels[index] -= mean
            return LevelMap(levels, frames)
        }

        private fun levelOf(power: Float): Float = naturalLog(maxOf(sqrt(power), SMALLEST_LEVEL))
    }
}
