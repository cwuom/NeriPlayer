package moe.ouom.neriplayer.core.player.audio.live

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import moe.ouom.neriplayer.core.player.audio.analysis.RealFft

/** [bands] 把 40 Hz 到 16 kHz 分成几段，[waveform] 是波形要几个点，0 表示不要 */
data class SoundRequest(val bands: Int = 32, val framesPerSecond: Int = 20, val waveform: Int = 0)

/** 正在响的这一刻。对象和数组会反复使用，只在回调里有效 */
class SoundFrame internal constructor(bands: Int, points: Int) {
    /** 从低音到高音，0 到 1，起得快落得慢 */
    val bands = FloatArray(bands)

    /** 波形，-1 到 1 */
    val waveform = FloatArray(points)

    /** 从上一帧到现在的平均响度和最高点，0 到 1 */
    var rms = 0f
        internal set
    var peak = 0f
        internal set

    /** 250 Hz 以下、250 Hz 到 4 kHz、4 kHz 以上各有多响，0 到 1 */
    var low = 0f
        internal set
    var mid = 0f
        internal set
    var high = 0f
        internal set

    /** 从上一帧到现在有没有鼓点，0 是没有，越大越重 */
    var beat = 0f
        internal set
}

/** 从 [tap] 里取正在响的那一段来算，[next] 每调用一次给出一帧。只在一条线程上使用 */
internal class SoundAnalyzer(private val tap: SoundTap, private val request: SoundRequest) {
    private val frame = SoundFrame(request.bands, request.waveform)
    private var tools: Tools? = null
    private var start = -1L
    private var shownAt = 0L

    /** 还没有声音可以分析时返回 null */
    fun next(): SoundFrame? {
        val now = tap.audible()
        if (now < 0) return null
        val rate = tap.rate
        val current = toolsFor(rate)
        if (tap.start != start) {
            start = tap.start
            shownAt = now
            current.beats.reset(now)
        }
        val elapsed = (now - shownAt).coerceAtLeast(0L)
        if (!current.spectrum(tap, now, elapsed, frame)) return null
        measure(current, now, elapsed)
        // 这一帧要一直显示到下一帧，所以往后多看半帧，提前或晚到都不超过半帧
        frame.beat = current.beats.until(tap, now + minOf(elapsed, rate / 10L) / 2)
        shownAt = now
        return frame
    }

    private fun toolsFor(rate: Int): Tools = tools?.takeIf { it.rate == rate } ?: Tools(rate, request).also { tools = it }

    /** 隔得再久也从上一帧算到现在，一次读一个窗口那么多。太早的已经被盖掉，读不到就算了 */
    private fun measure(tools: Tools, now: Long, elapsed: Long) {
        val window = tools.window
        var from = now - elapsed.coerceIn(1L, SoundTap.KEPT.toLong())
        var heard = 0
        var sum = 0.0
        var peak = 0f
        while (from < now) {
            val count = minOf(window.size.toLong(), now - from).toInt()
            if (tap.read(from, window, count)) {
                for (index in 0 until count) {
                    val value = window[index]
                    sum += value * value
                    peak = maxOf(peak, abs(value))
                }
                heard += count
            }
            from += count
        }
        if (heard == 0) return
        frame.rms = sqrt(sum / heard).toFloat().coerceAtMost(1f)
        frame.peak = peak.coerceAtMost(1f)
    }

    private class Tools(val rate: Int, request: SoundRequest) {
        private val size = windowFor(rate)
        private val fft = RealFft(size)
        private val power = FloatArray(size / 2 + 1)
        val window = FloatArray(size)
        private val bands = SoundBands(request.bands, SoundBands.LOWEST_HZ, SoundBands.highestFor(rate), rate, size)
        private val energies = FloatArray(request.bands)
        // 分得越细每段的能量越少，按段数补回来，高度才不会跟着段数变。高频天生弱一些，每个八度补一点
        private val weights = FloatArray(request.bands) {
            val octaves = bands.frequencyAt(it + 0.5f) / REFERENCE_HZ
            request.bands / REFERENCE_BANDS * sqrt(octaves)
        }
        private val ranges = arrayOf(range(20f, LOW_HZ), range(LOW_HZ, HIGH_HZ), range(HIGH_HZ, SoundBands.HIGHEST_HZ))
        private val total = FloatArray(1)
        val beats = BeatFollower(rate, size / 4, size / 8)

        /** 窗口以正在响的那一刻为中心；后面的还没写进来时往前挪 */
        fun spectrum(tap: SoundTap, now: Long, elapsed: Long, into: SoundFrame): Boolean {
            val first = minOf(now + size / 2, tap.end) - size
            if (!tap.read(first, window, size)) return false
            fft.powerSpectrum(window, 0, power)
            val seconds = elapsed.toFloat() / rate
            val rise = 1f - exp(-seconds / RISE_SECONDS)
            val fall = 1f - exp(-seconds / FALL_SECONDS)
            fun follow(shown: Float, target: Float) = shown + (target - shown) * (if (target > shown) rise else fall)
            bands.collect(power, energies)
            for (band in energies.indices) {
                into.bands[band] = follow(into.bands[band], SoundBands.loudness(energies[band] * weights[band]))
            }
            into.low = follow(into.low, rangeLoudness(0))
            into.mid = follow(into.mid, rangeLoudness(1))
            into.high = follow(into.high, rangeLoudness(2))
            wave(into.waveform)
            return true
        }

        /** 采样率太低、这一段一点也表示不出来时为空 */
        private fun range(from: Float, to: Float) =
            if (from < rate / 2f) SoundBands(1, from, minOf(to, rate / 2f), rate, size) else null

        private fun rangeLoudness(index: Int): Float {
            val range = ranges[index] ?: return 0f
            range.collect(power, total)
            return SoundBands.loudness(total[0] * RANGE_WEIGHT)
        }

        /** 从一次向上穿过零的地方开始画，画面才不会左右乱跳 */
        private fun wave(into: FloatArray) {
            if (into.isEmpty()) return
            val length = size / 2
            var from = size / 4
            for (index in 1 until size / 4) {
                if (window[index + from - 1] < 0f && window[index + from] >= 0f) {
                    from += index
                    break
                }
            }
            for (point in into.indices) {
                val first = from + point * length / into.size
                val last = maxOf(first + 1, from + (point + 1) * length / into.size)
                var sum = 0f
                for (index in first until last) sum += window[index]
                into[point] = sum / (last - first)
            }
        }
    }

    internal companion object {
        const val REFERENCE_BANDS = 32f
        const val REFERENCE_HZ = 1_000f
        const val LOW_HZ = 250f
        const val HIGH_HZ = 4_000f
        const val RANGE_WEIGHT = 0.25f
        const val RISE_SECONDS = 0.02f
        const val FALL_SECONDS = 0.16f

        /** 六十毫秒以上，低音才分得开 */
        fun windowFor(rate: Int): Int = (rate * 0.06f).toInt().takeHighestOneBit() * 2
    }
}

/** 按固定的步子往前找鼓点，比画面的帧更密，所以鼓点的时刻不受帧率影响 */
internal class BeatFollower(rate: Int, private val size: Int, private val hop: Int) {
    private val fft = RealFft(size)
    private val samples = FloatArray(size)
    private val power = FloatArray(size / 2 + 1)
    private val meter = OnsetMeter(rate, size, hop)
    private val longest = rate
    private var cursor = 0L

    fun reset(now: Long) {
        cursor = now
        meter.reset()
    }

    /** [time] 之前还没报过的鼓点里最重的一下 */
    fun until(tap: SoundTap, time: Long): Float {
        // 听的人很久没来取，中间的不补了
        if (time - cursor > longest) reset(time - size)
        var strongest = 0f
        // 报的是上一帧，声音刚进到窗口末尾就会冒出来
        while (cursor + size - hop - hop / 2 <= time) {
            if (!tap.read(cursor, samples, size)) break
            fft.powerSpectrum(samples, 0, power)
            strongest = maxOf(strongest, meter.push(power))
            cursor += hop
        }
        return strongest
    }
}
