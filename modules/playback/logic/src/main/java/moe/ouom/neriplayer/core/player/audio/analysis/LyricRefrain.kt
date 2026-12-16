package moe.ouom.neriplayer.core.player.audio.analysis

import java.text.Normalizer
import kotlin.math.abs

/** 一行带时间的歌词。 */
data class TimedLyric(val startMs: Long, val text: String)

/** 在别处按同样顺序重唱过的连续几行。 */
internal class LyricBlock(val start: Float, val end: Float, val lines: Int)

/**
 * 歌词给出的结构：每行何时开始、哪里换气、哪几行是重唱。
 *
 * @property starts 各行起始时刻，单位秒，升序
 * @property titled 该行是否唱到了歌名
 */
internal class LyricSheet(val starts: FloatArray, val titled: BooleanArray, val blocks: List<LyricBlock>) {
    /** 这首歌平常一行有多长 */
    val lineSeconds: Float =
        FloatArray(starts.size - 1) { starts[it + 1] - starts[it] }.quantile(0.5f).coerceAtLeast(0.5f)

    /** [line] 之前隔了几行的工夫；唱到结尾视为一次长停顿。 */
    fun pauseBefore(line: Int): Float =
        if (line >= starts.size) LONG_PAUSE else ((starts[line] - starts[line - 1]) / lineSeconds).coerceAtMost(LONG_PAUSE)

    private companion object {
        const val LONG_PAUSE = 3f
    }
}

internal object LyricSheetReader {
    private const val MIN_LINES = 8
    private const val SAME_LINE = 0.72f
    private const val MIN_DISTANCE_SECONDS = 12f
    private const val MAX_LINE_SECONDS = 9f
    private const val MIN_BLOCK_LINES = 2

    private class Line(val start: Float, val key: String) {
        val grams: Set<String> = if (key.length < 2) setOf(key) else key.windowed(2).toSet()
    }

    /** 歌词太少、没有时间轴时返回 null，由声音独立判断。 */
    fun read(lyrics: List<TimedLyric>, title: String, duration: Float): LyricSheet? {
        val lines = lyrics.map { Line(it.startMs / 1000f, normalize(it.text)) }
            .filter { it.key.isNotEmpty() && it.start < duration }
            .sortedBy(Line::start)
        if (lines.size < MIN_LINES) return null
        val titleKey = normalize(title.substringBefore('(').substringBefore('（'))
        return LyricSheet(
            starts = FloatArray(lines.size) { lines[it].start },
            titled = BooleanArray(lines.size) { titleKey.length >= 2 && titleKey in lines[it].key },
            blocks = blocks(lines)
        )
    }

    /** 固定相隔 [lag] 行逐行对照，把连续对得上的一串收成一块，原处与重唱处各记一块。 */
    private fun blocks(lines: List<Line>): List<LyricBlock> {
        val found = LinkedHashMap<IntRange, LyricBlock>()
        for (lag in 1 until lines.size) {
            var first = 0
            while (first + lag < lines.size) {
                val length = matchingRun(lines, first, lag)
                if (length >= MIN_BLOCK_LINES) {
                    for (start in intArrayOf(first, first + lag)) {
                        found[start until start + length] = blockOf(lines, start, length)
                    }
                }
                first += length + 1
            }
        }
        return found.values.toList()
    }

    private fun matchingRun(lines: List<Line>, first: Int, lag: Int): Int {
        var length = 0
        while (first + length + lag < lines.size && same(lines[first + length], lines[first + length + lag])) length++
        return length
    }

    private fun blockOf(lines: List<Line>, first: Int, length: Int): LyricBlock {
        val last = lines[first + length - 1].start
        val next = if (first + length < lines.size) lines[first + length].start else last + MAX_LINE_SECONDS
        return LyricBlock(lines[first].start, minOf(next, last + MAX_LINE_SECONDS), length)
    }

    /** 同一段里的叠字叠句不算重唱。 */
    private fun same(left: Line, right: Line): Boolean {
        if (abs(left.start - right.start) < MIN_DISTANCE_SECONDS) return false
        val shared = left.grams.count { it in right.grams }
        return 2f * shared / (left.grams.size + right.grams.size) >= SAME_LINE
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filter(Char::isLetterOrDigit)
}
