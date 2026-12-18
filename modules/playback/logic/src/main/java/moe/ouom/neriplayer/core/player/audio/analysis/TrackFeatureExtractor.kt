package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 流式特征提取：边解码边喂样本，不在内存里保留整首 PCM。
 *
 * 长窗（约 186 ms）负责音高、响度和音色，短窗（约 46 ms）只负责起音。
 */
class TrackFeatureExtractor(inputRate: Int) {
    private val midDecimator = PcmDecimator(inputRate)
    private val sideDecimator = PcmDecimator(inputRate)
    private val rate = midDecimator.outputRate

    private val longFft = RealFft(LONG_WINDOW)
    private val shortFft = RealFft(SHORT_WINDOW)
    private val mid = FloatArray(LONG_WINDOW)
    private val side = FloatArray(LONG_WINDOW)
    private var filled = 0
    private var shortCursor = LONG_WINDOW - SHORT_WINDOW
    private val midPower = FloatArray(LONG_WINDOW / 2 + 1)
    private val sidePower = FloatArray(LONG_WINDOW / 2 + 1)
    private val shortPower = FloatArray(SHORT_WINDOW / 2 + 1)

    private val tables = SpectralTables(rate)
    private val onsetDetector = OnsetEnvelope(rate)
    private val cell = CellAccumulator()
    private val output = FeatureBuffers()
    private var sideEnergy = 0.0
    private var midEnergy = 0.0

    /**
     * 喂入一块样本，[mid] 与 [side] 分别是左右声道的半和与半差，单声道来源的 [side] 全为零。
     *
     * 两个数组会被就地改写；[count] 不得超过 [MAX_BLOCK]。
     */
    fun push(mid: FloatArray, side: FloatArray, count: Int) {
        val kept = midDecimator.process(mid, count)
        sideDecimator.process(side, count)
        var taken = 0
        while (taken < kept) {
            val amount = minOf(kept - taken, nextEvent() - filled)
            midEnergy += append(mid, taken, this.mid, amount)
            sideEnergy += append(side, taken, this.side, amount)
            filled += amount
            taken += amount
            if (filled == shortCursor + SHORT_WINDOW) completeShortFrame()
            if (filled == LONG_WINDOW) completeLongFrame()
        }
    }

    /** 两种窗口中先填满的那个位置 */
    private fun nextEvent(): Int = minOf(LONG_WINDOW, shortCursor + SHORT_WINDOW)

    private fun append(source: FloatArray, from: Int, target: FloatArray, amount: Int): Double {
        var energy = 0f
        for (index in 0 until amount) {
            val value = source[from + index]
            target[filled + index] = value
            energy += value * value
        }
        return energy.toDouble()
    }

    private fun completeShortFrame() {
        shortFft.powerSpectrum(mid, shortCursor, shortPower)
        onsetDetector.push(shortPower)
        shortCursor += SHORT_HOP
    }

    /** 收尾并返回特征；不足一格的尾部直接丢弃。 */
    fun finish(): TrackFeatures = TrackFeatures(
        cellSeconds = FRAMES_PER_CELL * LONG_HOP / rate,
        loudness = output.loudness.toArray(),
        bands = output.bands.toArray(),
        fineChroma = output.chroma.toArray(),
        centroid = output.centroid.toArray(),
        centerRatio = centerRatios(),
        harmonicity = output.harmonicity.toArray(),
        onset = onsetDetector.toArray(),
        onsetRate = rate / SHORT_HOP,
        moodOnset = onsetDetector.relativeOnsets()
    )

    private fun centerRatios(): FloatArray {
        val raw = output.center.toArray()
        val isMono = sideEnergy <= midEnergy * MONO_SIDE_RATIO
        return if (isMono) FloatArray(raw.size) { TrackFeatures.UNKNOWN_CENTER } else raw
    }

    private fun completeLongFrame() {
        longFft.powerSpectrum(mid, 0, midPower)
        longFft.powerSpectrum(side, 0, sidePower)
        cell.addFrame(midPower, sidePower, tables)
        if (cell.frames == FRAMES_PER_CELL) {
            cell.emitTo(output)
        }
        mid.copyInto(mid, 0, LONG_HOP, LONG_WINDOW)
        side.copyInto(side, 0, LONG_HOP, LONG_WINDOW)
        filled = LONG_WINDOW - LONG_HOP
        shortCursor -= LONG_HOP
    }

    companion object {
        /** [push] 单次接受的样本数上限 */
        const val MAX_BLOCK = PcmDecimator.MAX_BLOCK

        internal const val LONG_WINDOW = 4096
        internal const val LONG_HOP = 2048
        internal const val SHORT_WINDOW = 1024
        internal const val SHORT_HOP = 512
        internal const val FRAMES_PER_CELL = 4
        private const val MONO_SIDE_RATIO = 1e-5
    }
}

/** 可增长的浮点缓冲，避免逐帧装箱。 */
internal class FloatBuffer(initialCapacity: Int = 1024) {
    private var values = FloatArray(initialCapacity)
    var size = 0
        private set

    fun add(value: Float) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    fun toArray(): FloatArray = values.copyOf(size)
}

private class FeatureBuffers {
    val loudness = FloatBuffer()
    val bands = FloatBuffer(16_384)
    val chroma = FloatBuffer(32_768)
    val centroid = FloatBuffer()
    val center = FloatBuffer()
    val harmonicity = FloatBuffer()
}

/** 频点到频带、音级和响度计权的查找表，只依赖采样率。 */
internal class SpectralTables(rate: Float) {
    val binHz = rate / TrackFeatureExtractor.LONG_WINDOW
    private val binCount = TrackFeatureExtractor.LONG_WINDOW / 2 + 1
    val loudnessWeight = FloatArray(binCount) { kWeight(it * binHz) }
    val bandOfBin = IntArray(binCount) { bandOf(it * binHz) }
    val pitchBins = binsWithin(MIN_PITCH_HZ, MAX_PITCH_HZ)
    val vocalBins = binsWithin(VOCAL_LOW_HZ, VOCAL_HIGH_HZ)
    val fineClass = IntArray(binCount) { bin ->
        if (bin == 0) 0 else finePitchClass(bin * binHz)
    }

    /** 找谱峰要看左右相邻的频点；采样率很低的录音频带会伸出频谱之外，只取有的那部分。 */
    private fun binsWithin(lowHz: Float, highHz: Float): IntRange =
        (lowHz / binHz).roundToInt().coerceAtLeast(1)..(highHz / binHz).roundToInt().coerceAtMost(binCount - 2)

    private companion object {
        const val MIN_PITCH_HZ = 110f
        const val MAX_PITCH_HZ = 2_100f
        const val VOCAL_LOW_HZ = 300f
        const val VOCAL_HIGH_HZ = 3_400f
        const val BAND_LOW_HZ = 40f
        const val BAND_HIGH_HZ = 10_000f

        fun bandOf(hz: Float): Int {
            if (hz < BAND_LOW_HZ || hz >= BAND_HIGH_HZ) return -1
            val position = ln(hz / BAND_LOW_HZ) / ln(BAND_HIGH_HZ / BAND_LOW_HZ)
            return (position * TrackFeatures.BAND_COUNT).toInt().coerceIn(0, TrackFeatures.BAND_COUNT - 1)
        }

        fun finePitchClass(hz: Float): Int {
            val semitones = 12f * ln(hz / 440f) / ln(2f) + 69f
            val fine = (semitones * 3f).roundToInt()
            return Math.floorMod(fine, TrackFeatures.FINE_CHROMA)
        }

        /** BS.1770 K 计权幅频响应的平方近似：38 Hz 二阶高通加 1.5 kHz 以上 4 dB 高架。 */
        fun kWeight(hz: Float): Float {
            if (hz <= 0f) return 0f
            val highPass = (hz / 38f).pow(4) / (1f + (hz / 38f).pow(4))
            val shelf = 1f + 1.51f / (1f + (1_500f / hz).pow(4))
            return highPass * shelf
        }
    }
}

/** 把 [TrackFeatureExtractor.FRAMES_PER_CELL] 帧汇成一格。 */
private class CellAccumulator {
    var frames = 0
        private set
    private var loudnessPower = 0.0
    private val bandPower = DoubleArray(TrackFeatures.BAND_COUNT)
    private val chroma = DoubleArray(TrackFeatures.FINE_CHROMA)
    private var centroidSum = 0.0
    private var centroidWeight = 0.0
    private var vocalMid = 0.0
    private var vocalSide = 0.0
    private var harmonicitySum = 0.0

    fun addFrame(mid: FloatArray, side: FloatArray, tables: SpectralTables) {
        for (bin in 1 until mid.size) {
            val total = mid[bin] + side[bin]
            loudnessPower += total * tables.loudnessWeight[bin]
            val band = tables.bandOfBin[bin]
            if (band >= 0) bandPower[band] += total.toDouble()
            val magnitude = sqrt(total)
            centroidSum += magnitude * bin * tables.binHz
            centroidWeight += magnitude
        }
        addPitch(mid, tables)
        addVocal(mid, side, tables)
        frames++
    }

    /** 只累计局部谱峰，鼓和噪声的宽带能量不会糊住和声。 */
    private fun addPitch(power: FloatArray, tables: SpectralTables) {
        for (bin in tables.pitchBins) {
            val value = power[bin]
            if (value <= power[bin - 1] || value < power[bin + 1]) continue
            chroma[tables.fineClass[bin]] += sqrt(sqrt(value)).toDouble()
        }
    }

    private fun addVocal(mid: FloatArray, side: FloatArray, tables: SpectralTables) {
        var peak = 0.0
        var sum = 0.0
        for (bin in tables.vocalBins) {
            vocalMid += mid[bin]
            vocalSide += side[bin]
            sum += mid[bin]
            if (mid[bin] > mid[bin - 1] && mid[bin] >= mid[bin + 1]) {
                peak += mid[bin] + mid[bin - 1] + mid[bin + 1]
            }
        }
        if (sum > 0.0) harmonicitySum += peak / sum
    }

    fun emitTo(output: FeatureBuffers) {
        output.loudness.add(decibels(loudnessPower / frames))
        for (band in bandPower) output.bands.add(decibels(band / frames))
        val chromaPeak = chroma.max().coerceAtLeast(1e-9)
        for (value in chroma) output.chroma.add((value / chromaPeak).toFloat())
        output.centroid.add(if (centroidWeight > 0) (centroidSum / centroidWeight).toFloat() else 0f)
        output.center.add((vocalMid / (vocalMid + vocalSide + 1e-12)).toFloat())
        output.harmonicity.add((harmonicitySum / frames).toFloat())
        reset()
    }

    private fun reset() {
        frames = 0
        loudnessPower = 0.0
        bandPower.fill(0.0)
        chroma.fill(0.0)
        centroidSum = 0.0
        centroidWeight = 0.0
        vocalMid = 0.0
        vocalSide = 0.0
        harmonicitySum = 0.0
    }

    private fun decibels(power: Double): Float = max(10.0 * log10(power), TrackFeatures.SILENCE_DB.toDouble()).toFloat()
}

/** 分频带半波整流的谱通量，输出去掉局部均值后的起音包络。 */
internal class OnsetEnvelope(rate: Float) {
    private val edges = IntArray(BANDS + 1) { index ->
        val hz = 60f * exp(ln(9_000f / 60f) * index / BANDS)
        (hz / (rate / TrackFeatureExtractor.SHORT_WINDOW)).roundToInt().coerceAtLeast(1)
    }
    private val previous = FloatArray(BANDS)
    private val buffer = FloatBuffer(16_384)
    private val previousPower = FloatArray(BANDS)
    private val powerByBand = FloatArray(BANDS)
    private val relative = FloatBuffer(16_384)
    private val decay = exp(-TrackFeatureExtractor.SHORT_HOP / (rate * PEAK_SECONDS))
    private var peak = 0f
    private var started = false

    fun push(power: FloatArray) {
        var flux = 0f
        peak *= decay
        for (band in 0 until BANDS) {
            var sum = 0f
            val end = max(edges[band] + 1, edges[band + 1]).coerceAtMost(power.size)
            for (bin in edges[band] until end) sum += power[bin]
            powerByBand[band] = sum
            peak = max(peak, sum)
            val level = ln(1f + 1e6f * sum)
            if (started) flux += max(0f, level - previous[band])
            previous[band] = level
        }
        relative.add(if (started) relativeFlux() else 0f)
        powerByBand.copyInto(previousPower)
        started = true
        buffer.add(flux / BANDS)
    }

    // 前后两帧共用一个相对噪声底，整体增益在比值中抵消，副歌定位仍用原包络
    private fun relativeFlux(): Float {
        val floor = max(peak * NOISE_FRACTION, java.lang.Float.MIN_NORMAL)
        var sum = 0f
        for (band in 0 until BANDS) {
            val current = powerByBand[band]
            val previous = previousPower[band]
            if (current > previous) sum += ln((current + floor) / (previous + floor))
        }
        return sum / BANDS
    }

    fun toArray(): FloatArray = centered(buffer.toArray())

    fun relativeOnsets(): FloatArray = centered(relative.toArray())

    private fun centered(raw: FloatArray): FloatArray {
        if (raw.isEmpty()) return raw
        val result = FloatArray(raw.size)
        val radius = LOCAL_MEAN_RADIUS
        var sum = 0.0
        for (index in 0 until minOf(radius, raw.size)) sum += raw[index]
        for (index in raw.indices) {
            if (index + radius < raw.size) sum += raw[index + radius]
            if (index - radius - 1 >= 0) sum -= raw[index - radius - 1]
            val count = minOf(index + radius, raw.size - 1) - max(index - radius, 0) + 1
            val centered = raw[index] - (sum / count).toFloat()
            result[index] = if (centered > 0f) centered else 0f
        }
        return result
    }

    private companion object {
        const val BANDS = 12
        const val LOCAL_MEAN_RADIUS = 21
        const val PEAK_SECONDS = 2f
        const val NOISE_FRACTION = 0.0001f
    }
}
