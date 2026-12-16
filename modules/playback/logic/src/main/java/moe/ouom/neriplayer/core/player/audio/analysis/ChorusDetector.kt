package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus

/**
 * 高潮识别，分三步：
 *
 * 1. 哪一段是副歌：给每个候选窗口的声音与歌词证据打分，取最高者；
 * 2. 哪一遍是主高潮：找出它的各次重唱，在证据与位置之间权衡；
 * 3. 还有哪些：其余各遍，加上证据相近的其他段落，一并标出。
 *
 * 第一步的权重由带标注的真实歌曲拟合而来。旋律是否复现不参与第一步的打分：
 * 主歌同样会复现，它只能回答“这段还在哪里出现过”，答不了“这段是不是副歌”。
 */
internal class ChorusDetector(
    private val features: TrackFeatures,
    private val curve: IntensityCurve,
    private val matrix: RefrainMatrix,
    private val sheet: LyricSheet?,
    private val checkpoint: () -> Unit = {}
) {
    private val cellTotal = features.cellCount
    private val levelSums = curve.level.prefixSums(1)
    private val brightSums = features.centroid.robustScale(floor = 180f).prefixSums(1)
    private val rankedLevels = curve.level.sortedArray()
    private val windows = ChorusWindows.list(features, sheet)
    private val scores = FloatArray(windows.size) { checkpoint(); score(windows[it]) }

    fun detect(): TrackChorus? {
        if (features.durationSeconds < MIN_TRACK_SECONDS || windows.isEmpty()) return null
        // 从头到尾没有一处段落变化，例如静音或白噪声
        if (curve.novelty.max() <= 0f) return null
        val best = scores.indices.maxBy { scores[it] }
        val passes = passesOf(best)
        val main = mainOf(passes)
        val marks = withRivals(passes).sortedBy { windows[it].start }
        val confidence = confidenceIn(windows[best])
        return TrackChorus(
            main = spanOf(windows[main], confidence),
            others = marks.filter { it != main }.map { index ->
                // 同一副歌的各遍一样可信，其他段落按证据差距打折
                val strength = if (index in passes) 1f else exp(scores[index] - scores[best])
                spanOf(windows[index], confidence * strength)
            },
            source = InsightSource.Local
        )
    }

    private fun score(window: ChorusWindow): Float {
        val start = cellAt(window.start).coerceAtMost(cellTotal - 2)
        val end = cellAt(window.end).coerceIn(start + 1, cellTotal)
        val edge = cellsFor(EDGE_SECONDS, features)
        val opening = mean(levelSums, start, minOf(end, start + edge))
        val before = if (start == 0) opening else mean(levelSums, max(0, start - edge), start)
        val standing = standing(opening)
        val lift = (opening - before).coerceIn(0f, 0.5f) * ((standing - 0.4f) / 0.3f).coerceIn(0f, 1f)
        val octaves = ln(window.length / TYPICAL_SECONDS)
        return 16.5f * lift + 1.85f * standing + 5.2f * mean(brightSums, start, end) +
            4.45f * boundaryNear(minOf(cellTotal - 1, end)) - 1.85f * straddle(start, end) -
            4.5f * octaves * octaves - 3.9f * ((window.start / features.durationSeconds - 0.6f) / 0.4f).coerceIn(0f, 1f) +
            (sheet?.takeIf { window.followsLyrics }?.let { lyricScore(it, window) } ?: 0f)
    }

    /** 重唱块从这里开始、与重唱块重合、唱到歌名、唱完有停顿，都说明边界取对了。 */
    private fun lyricScore(sheet: LyricSheet, window: ChorusWindow): Float {
        var overlap = 0f
        var opening = 0
        for (block in sheet.blocks) {
            overlap = max(overlap, window.overlap(block.start, block.end))
            if (abs(block.start - window.start) < SAME_START_SECONDS) opening = max(opening, block.lines)
        }
        val titled = (window.firstLine until window.endLine).count { sheet.titled[it] }
        return 4.1f * minOf(opening, 4) / 4f + ((overlap - 0.3f) / 0.7f).coerceAtLeast(0f) +
            1.5f * minOf(titled, 2) + (sheet.pauseBefore(window.endLine) - 1f).coerceAtLeast(0f)
    }

    /**
     * 窗口中间藏着一道向上的分界，说明它框住了“主歌尾 + 副歌头”，真正的开头在那道分界上。
     */
    private fun straddle(start: Int, end: Int): Float {
        val margin = cellsFor(STRADDLE_MARGIN_SECONDS, features)
        var deepest = 0f
        for (cell in start + margin until end - margin) {
            val rise = mean(levelSums, cell, cell + margin) - mean(levelSums, cell - margin, cell)
            deepest = max(deepest, curve.novelty[cell] * (rise / STRADDLE_RISE).coerceAtMost(1f))
        }
        return deepest
    }

    /** 这个强度在全曲里站得多高，0..1；前奏进主歌也会突然变满，但满到的只是中游水平。 */
    private fun standing(level: Float): Float {
        val found = rankedLevels.binarySearch(level)
        return (if (found >= 0) found else -found - 1).toFloat() / cellTotal
    }

    private fun boundaryNear(cell: Int): Float {
        var best = 0f
        for (index in max(0, cell - 2)..minOf(cellTotal - 1, cell + 2)) best = max(best, curve.novelty[index])
        return best
    }

    /**
     * [best] 与它在别处的每一遍，互不重叠。
     *
     * 只拿开头一截去找：各遍的结尾常有增减，最后一遍还可能被歌曲结尾截断。
     */
    private fun passesOf(best: Int): List<Int> {
        val window = windows[best]
        val start = cellAt(window.start)
        val length = minOf(cellAt(window.end) - start, cellsFor(OPENING_SECONDS, features))
        val passes = arrayListOf(best)
        for (recurrence in matrix.recurrences(start, length)) {
            if (recurrence.strength < MIN_RECURRENCE) continue
            val pass = windowNear(window.start + recurrence.offset * features.cellSeconds, window.length) ?: continue
            if (passes.all { windows[it].overlap(windows[pass].start, windows[pass].end) < MAX_PASS_OVERLAP }) passes += pass
        }
        return passes
    }

    /**
     * 再加上证据与最佳段落相差无几的其他段落。
     *
     * 有的歌有两处性格不同的高潮，有的歌主副歌难分高下；只押一处不如都标出来，由听众挑。
     */
    private fun withRivals(passes: List<Int>): List<Int> {
        val marks = ArrayList(passes)
        val lowest = scores.max() - RIVAL_MARGIN
        val ranked = scores.indices.filter { scores[it] >= lowest }.sortedByDescending { scores[it] }
        for (index in ranked) {
            if (marks.size >= MAX_MARKS) break
            if (marks.none { windows[it].collidesWith(windows[index]) }) marks += index
        }
        return marks
    }

    /** 复现的位置只精确到几秒，真正的起点取附近同样长短的窗口里得分最高的一个。 */
    private fun windowNear(start: Float, length: Float): Int? {
        var best: Int? = null
        var bestScore = Float.NEGATIVE_INFINITY
        val expected = minOf(length, features.durationSeconds - start)
        for (index in windows.indices) {
            val distance = abs(windows[index].start - start)
            if (distance > PASS_START_SECONDS || abs(windows[index].length - expected) > length * 0.25f) continue
            val score = scores[index] - 0.2f * distance
            if (score > bestScore) { bestScore = score; best = index }
        }
        return best
    }

    /**
     * 同一段副歌唱了好几遍，哪一遍算主高潮。
     *
     * 太靠前的一遍往往只是预告，末尾的重唱又晚于听众心里的那个时刻；
     * 证据相当时，取最接近全曲四成处的一遍。
     */
    private fun mainOf(passes: List<Int>): Int = passes.maxBy { index ->
        val position = windows[index].start / features.durationSeconds
        scores[index] - 15f * abs(position - TYPICAL_POSITION)
    }

    /** 支持这一段的候选占了多少份额；几段不相上下时自然偏低。 */
    private fun confidenceIn(best: ChorusWindow): Float {
        val top = scores.max()
        var agreeing = 0.0
        var total = 0.0
        for (index in windows.indices) {
            val share = exp((scores[index] - top).toDouble())
            total += share
            if (windows[index].overlap(best.start, best.end) >= 0.5f) agreeing += share
        }
        return (agreeing / total).toFloat()
    }

    private fun spanOf(window: ChorusWindow, confidence: Float): ChorusSpan {
        // 滑窗的边界只是网格点，挪到附近变化最陡处；歌词行本身就是准确的边界
        val start = if (window.followsLyrics) window.start else steepestNear(window.start, rising = true)
        val end = if (window.followsLyrics) window.end else steepestNear(window.end, rising = false)
        val from = cellAt(start).coerceAtMost(cellTotal - 1)
        val until = cellAt(end).coerceIn(from + 1, cellTotal)
        val peak = (from until until).maxBy { curve.level[it] }
        return ChorusSpan(
            startMs = (start * 1000).toLong(),
            endMs = (minOf(end, features.durationSeconds) * 1000).toLong(),
            peakMs = ((peak + 0.5f) * features.cellSeconds * 1000).toLong(),
            confidence = confidence
        )
    }

    private fun steepestNear(seconds: Float, rising: Boolean): Float {
        val cell = cellAt(seconds)
        val radius = cellsFor(SNAP_SECONDS, features)
        var best = cell
        var bestScore = Float.NEGATIVE_INFINITY
        for (index in max(1, cell - radius)..minOf(cellTotal - 1, cell + radius)) {
            val step = curve.level[minOf(cellTotal - 1, index + 2)] - curve.level[max(0, index - 2)]
            val score = curve.novelty[index] + (if (rising) step else -step) - 0.25f * abs(index - cell) / radius
            if (score > bestScore) { bestScore = score; best = index }
        }
        return best * features.cellSeconds
    }

    private fun cellAt(seconds: Float): Int = (seconds / features.cellSeconds).roundToInt()

    private fun mean(sums: DoubleArray, from: Int, until: Int): Float =
        if (until <= from) 0f else ((sums[until] - sums[from]) / (until - from)).toFloat()

    private companion object {
        const val MIN_TRACK_SECONDS = 45f
        const val EDGE_SECONDS = 7f
        const val TYPICAL_SECONDS = 28f
        const val SAME_START_SECONDS = 0.6f
        const val STRADDLE_MARGIN_SECONDS = 5f
        const val STRADDLE_RISE = 0.12f
        const val SNAP_SECONDS = 3f

        const val OPENING_SECONDS = 15f
        const val MIN_RECURRENCE = 0.3f
        const val MAX_PASS_OVERLAP = 0.05f
        const val PASS_START_SECONDS = 3f
        const val TYPICAL_POSITION = 0.37f

        const val RIVAL_MARGIN = 3f
        const val MAX_MARKS = 4
    }
}
