package moe.ouom.neriplayer.core.player.lan.timing

import kotlin.math.abs

internal class LanPrerollTimestampWindow(val sampleRate: Int) {
    private val samples = ArrayDeque<LanPrerollStamp>()

    init {
        require(sampleRate > 0)
    }

    fun add(sample: LanPrerollStamp) {
        if (samples.any { it.frame == sample.frame }) return
        samples.addLast(sample)
        val newestMs = samples.maxOf { it.elapsedMs }
        samples.removeAll { newestMs - it.elapsedMs > WINDOW_MS }
        while (samples.size > MAX_SAMPLES) samples.removeFirst()
    }

    fun reference(nowMs: Double): LanPrerollStamp? {
        if (!nowMs.isFinite()) return null
        val current = samples.filter { nowMs - it.elapsedMs <= WINDOW_MS }
        if (current.size < MIN_INLIERS) return null
        val phases = current.map(::phase)
        val center = median(phases)
        val inliers = current.filter { abs(phase(it) - center) <= MAX_PHASE_ERROR_MS }
        if (inliers.size < MIN_INLIERS || inliers.size * 5 < current.size * 4 ||
            median(phases.map { abs(it - center) }) > MAX_MEDIAN_DEVIATION_MS ||
            inliers.maxOf { it.elapsedMs } - inliers.minOf { it.elapsedMs } < MIN_SPAN_MS) return null
        val latest = inliers.maxBy { it.frame }
        val elapsedMs = center + latest.frame * 1000.0 / sampleRate
        if (nowMs - elapsedMs > 250.0 ||
            inliers.none { center + it.frame * 1000.0 / sampleRate <= nowMs }) return null
        return latest.copy(elapsedMs = elapsedMs)
    }

    private fun phase(sample: LanPrerollStamp): Double = sample.elapsedMs - sample.frame * 1000.0 / sampleRate

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
    }

    private companion object {
        const val WINDOW_MS = 1_000.0
        const val MAX_SAMPLES = 64
        const val MIN_INLIERS = 5
        const val MIN_SPAN_MS = 500.0
        const val MAX_PHASE_ERROR_MS = 5.0
        const val MAX_MEDIAN_DEVIATION_MS = 2.0
    }
}
