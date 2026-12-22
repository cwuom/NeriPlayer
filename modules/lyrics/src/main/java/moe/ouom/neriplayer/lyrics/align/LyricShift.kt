package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.forEachTimedWord
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * 歌词写的时间加上它就是唱的时间；前后错开得不一样，一个数对不齐时返回 null
 *
 * 对齐时也估过一个偏移，那是给找行用的，只看行时间。这里用上歌词自带的每个字的时间，准到几十毫秒
 */
fun measureLyricShift(entries: List<LyricEntry>, alignment: LyricAlignment): Long? {
    if (!alignment.timed || !alignment.heardThroughout) return null
    val shifts = alignment.lines.filter { it.trusted }.map { it.shiftFrom(entries[it.entryIndex]) }
    val agreed = agreedShifts(shifts) ?: return null
    return agreed.median().takeUnless { stepsInside(agreed) }
}

/** 对上的行要跨过大半首歌，只听清开头几行时不知道后面差多少 */
private val LyricAlignment.heardThroughout: Boolean
    get() {
        val first = lines.indexOfFirst { it.trusted }
        val last = lines.indexOfLast { it.trusted }
        return trustedLines >= MIN_MEASURED_LINES && last - first + 1 >= lines.size * MIN_REACH
    }

/** 去掉错得很远的行，顺序不变；多数行都说不到一起，或者另有一批行自己聚在一起时为空 */
private fun agreedShifts(shifts: List<Long>): List<Long>? {
    val sorted = shifts.sorted()
    val agreed = densestRun(sorted)
    val others = sorted.take(agreed.first) + sorted.drop(agreed.last + 1)
    if (agreed.count() < shifts.size * MIN_AGREED_SHARE || agreeApart(others, shifts.size)) return null
    return shifts.filter { it in sorted[agreed.first]..sorted[agreed.last] }
}

/** 剩下的行也聚在一起，说明歌词从中间断开过，两段各错各的；单独一行错得远不算 */
private fun agreeApart(others: List<Long>, total: Int): Boolean {
    if (others.isEmpty()) return false
    val apart = densestRun(others).count()
    return apart > 1 && apart >= total * MIN_APART_SHARE
}

/** 中间断开过一小段，或者越来越偏：从某一行分开，前后各自一致，彼此却明显差着一截 */
private fun stepsInside(shifts: List<Long>): Boolean {
    val shortest = maxOf(MIN_MEASURED_LINES, ceil(shifts.size * MIN_APART_SHARE).toInt())
    return (shortest..shifts.size - shortest).any { cut ->
        val before = shifts.take(cut)
        val after = shifts.drop(cut)
        val middles = before.median() to after.median()
        val noise = (before.map { abs(it - middles.first) } + after.map { abs(it - middles.second) }).median()
        val certain = STEP_CERTAINTY * noise * sqrt(1.0 / before.size + 1.0 / after.size)
        abs(middles.first - middles.second).let { it >= MIN_STEP_MS && it > certain }
    }
}

/**
 * 这一行自己错开多少。歌词带逐字时间时看每个字，否则只有行首可以比
 *
 * 括号里的垫词没唱出来时，时间是按前后的字估的，不参加比较
 */
internal fun AlignedLyricLine.shiftFrom(entry: LyricEntry): Long {
    val written = entry.wordStarts()
    val asides = bracketedUnits(entry.text, unitEnds)
    val shifts = startMs.indices.filter { !asides[it] || asides.all { aside -> aside } }.mapNotNull { unit ->
        val from = if (unit == 0) 0 else unitEnds[unit - 1]
        written[entry.text.firstSungCharacter(from, unitEnds[unit])]?.let { startMs[unit] - it }
    }
    return if (shifts.isEmpty()) startMs.first() - entry.startTimeMs else shifts.median()
}

/** 两边切分的粗细不一样，也不一定把空格和标点放在同一边，只比从同一个字开始的 */
private fun LyricEntry.wordStarts(): Map<Int, Long> = buildMap {
    forEachTimedWord { word, start, end -> text.firstSungCharacter(start, end)?.let { putIfAbsent(it, word.startTimeMs) } }
}

/** 只有空格和标点时为空 */
private fun String.firstSungCharacter(from: Int, until: Int): Int? = (from until until).firstOrNull { this[it].isLetterOrDigit() }

/** 从小到大排好的 [shifts] 里最密集的一段 */
private fun densestRun(shifts: List<Long>): IntRange {
    var best = 0..0
    var start = 0
    shifts.forEachIndexed { index, shift ->
        while (shift - shifts[start] > AGREED_SPREAD_MS) start++
        if (index - start > best.last - best.first) best = start..index
    }
    return best
}

private fun List<Long>.median(): Long = sorted().let { (it[(size - 1) / 2] + it[size / 2]) / 2 }

private const val MIN_MEASURED_LINES = 3
private const val MIN_REACH = 0.5
private const val AGREED_SPREAD_MS = 500L
private const val MIN_AGREED_SHARE = 0.6
private const val MIN_APART_SHARE = 0.15

/** 差得比这小听不出来 */
private const val MIN_STEP_MS = 200L

/** 差别要超过两个中位数合起来误差的四倍；误差从偏离中位数的中位数换算，所以是 4 × 1.253 × 1.483 */
private const val STEP_CERTAINTY = 7.4
