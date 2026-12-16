package moe.ouom.neriplayer.core.player.audio.analysis

/**
 * 一段候选高潮，单位秒。
 *
 * [firstLine] 到 [endLine]（不含）是它覆盖的歌词行；没有歌词时两者相等。
 */
internal class ChorusWindow(val start: Float, val end: Float, val firstLine: Int = 0, val endLine: Int = 0) {
    val length: Float get() = end - start
    val followsLyrics: Boolean get() = endLine > firstLine

    /** 与另一段的交并比。 */
    fun overlap(otherStart: Float, otherEnd: Float): Float {
        val shared = shared(otherStart, otherEnd)
        return shared / (length + otherEnd - otherStart - shared)
    }

    /** 重合超过较短一段的 15%，不能当作两处。 */
    fun collidesWith(other: ChorusWindow): Boolean =
        shared(other.start, other.end) > COLLIDING_SHARE * minOf(length, other.length)

    private fun shared(otherStart: Float, otherEnd: Float): Float =
        (minOf(end, otherEnd) - maxOf(start, otherStart)).coerceAtLeast(0f)

    private companion object {
        const val COLLIDING_SHARE = 0.15f
    }
}

/**
 * 列出所有值得考虑的窗口。
 *
 * 人们标记的高潮十有八九正好从某一句歌词开始，因此有歌词时只在歌词行上取边界；
 * 没有歌词，或歌词挤在一小段里取不出窗口时，退回等距滑窗。
 */
internal object ChorusWindows {
    private const val SHORTEST_SECONDS = 11f
    private const val LONGEST_SECONDS = 62f
    private const val LAST_LINE_SECONDS = 9f
    private const val LONG_PAUSE_LINES = 2.2f
    private const val SUNG_LINES = 1.6f
    private const val GRID_STEP_CELLS = 2
    private val GRID_SECONDS = floatArrayOf(14f, 18f, 23f, 28f, 34f, 42f, 50f)

    fun list(features: TrackFeatures, sheet: LyricSheet?): List<ChorusWindow> =
        sheet?.let { alongLyrics(it, features.durationSeconds) }.orEmpty().ifEmpty { sliding(features) }

    private fun alongLyrics(sheet: LyricSheet, duration: Float): List<ChorusWindow> =
        (1..sheet.starts.size).flatMap { endLine ->
            endsAfter(sheet, endLine).filter { it <= duration + 1f }.flatMap { windowsEndingAt(it, endLine, sheet) }
        }

    private fun windowsEndingAt(end: Float, endLine: Int, sheet: LyricSheet): List<ChorusWindow> =
        (0 until endLine).map { ChorusWindow(sheet.starts[it], end, it, endLine) }
            .filter { it.length in SHORTEST_SECONDS..LONGEST_SECONDS }

    /** 唱完就接下一句时止于下一句；后面空着一段时，止于唱完处或带上尾奏都有可能。 */
    private fun endsAfter(sheet: LyricSheet, endLine: Int): FloatArray {
        val last = sheet.starts[endLine - 1]
        val next = if (endLine < sheet.starts.size) sheet.starts[endLine] else last + LAST_LINE_SECONDS
        if (next - last <= LONG_PAUSE_LINES * sheet.lineSeconds) return floatArrayOf(next)
        return floatArrayOf(last + SUNG_LINES * sheet.lineSeconds, minOf(next, last + LAST_LINE_SECONDS))
    }

    private fun sliding(features: TrackFeatures): List<ChorusWindow> = buildList {
        for (seconds in GRID_SECONDS) {
            val length = cellsFor(seconds, features)
            if (length * 2 > features.cellCount) continue
            for (cell in 0..features.cellCount - length step GRID_STEP_CELLS) {
                add(ChorusWindow(cell * features.cellSeconds, (cell + length) * features.cellSeconds))
            }
        }
    }
}
