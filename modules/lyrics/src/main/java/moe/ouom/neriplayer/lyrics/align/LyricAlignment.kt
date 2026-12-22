package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import kotlin.math.abs

/** 一行里每个字唱的时间，按音频的时间轴，单位毫秒；[unitEnds] 是各个字在原文里的终点 */
class AlignedLyricLine(
    val entryIndex: Int,
    val unitEnds: IntArray,
    val startMs: IntArray,
    val endMs: IntArray,
    /** 准到可以逐字显示 */
    val trusted: Boolean
)

class LyricAlignment(
    val lines: List<AlignedLyricLine>,
    /** 歌词自带的时间加上它才是唱的时间；没有自带时间或看不出规律时为空 */
    val offsetMs: Int?,
    /** 歌词原本有没有行时间 */
    val timed: Boolean
) {
    val trustedLines: Int get() = lines.count { it.trusted }

    /** 歌词是不是这首歌的，对齐时已经判断过；这里只排除零星几行碰巧对上的情况 */
    val usable: Boolean get() = trustedLines > 0 && trustedLines >= lines.size * MIN_TRUSTED_SHARE

    /** 知道什么时候唱的行。没有时间戳的歌词里，不够准到逐字显示的行，对齐的位置也比平均分布准得多 */
    internal val placedLines: Map<Int, AlignedLyricLine>
        get() = lines.filter { it.trusted || (!timed && it.startMs.first() >= 0) }.associateBy { it.entryIndex }

    private companion object {
        const val MIN_TRUSTED_SHARE = 0.1f
    }
}

/** 换上逐字时间之后的歌词 */
class AlignedLyrics internal constructor(
    val lyrics: List<LyricEntry>,
    private val original: List<LyricEntry>,
    private val retimed: List<LyricEntry>
) {
    /** 行时间变了，按时间配对的翻译和音译要跟着原文那一行走；本来就配不上的不再保留 */
    fun follow(secondary: List<LyricEntry>): List<LyricEntry> =
        matchTranslationsToLineIndices(original, secondary).entries.sortedBy { it.key }.map { (index, entry) ->
            entry.copy(startTimeMs = retimed[index].startTimeMs, endTimeMs = retimed[index].endTimeMs, words = null)
        }

    private val content get() = listOf(lyrics, original, retimed)

    /** 从存储里再读一遍得到的是同一个结果，界面不用重新排版 */
    override fun equals(other: Any?): Boolean = other is AlignedLyrics && content == other.content

    override fun hashCode(): Int = lyrics.hashCode()
}

/**
 * 把对齐结果合并进歌词
 *
 * [lyricOffsetMs] 是这首歌正在用的歌词偏移，界面按"播放位置加偏移"查歌词。字要在唱到的那一刻亮，
 * 所以写进歌词的时间是唱的时间加上偏移；之后用户再调偏移，照样整体移动。
 *
 * 偏移大于零时，用户习惯歌词比人声早一点出现。行仍然提前亮，但不早于上一行唱完，
 * 否则上一行还没扫完，焦点就被抢走了。
 */
fun applyLyricAlignment(
    entries: List<LyricEntry>,
    alignment: LyricAlignment,
    lyricOffsetMs: Long
): AlignedLyrics {
    val placed = alignment.placedLines
    val shift = (alignment.offsetMs ?: 0).toLong()
    val expected = if (alignment.timed) shiftOnsets(entries, placed, alignment.offsetMs) else estimateOnsets(entries, placed)
    val onsets = inOrder(expected, placed)
    val lead = minOf(lyricOffsetMs, lyricOffsetMs + shift).coerceIn(0L, MAX_LEAD_MS)
    val moved = moveWords(entries, expected, onsets)
    val starts = showTimes(onsets, releases(moved, placed), lead)
    val retimed = entries.mapIndexed { index, entry ->
        val nextStart = starts.getOrNull(index + 1) ?: maxOf(starts[index], entry.endTimeMs)
        placed[index]?.takeIf { it.trusted }?.let { entry.withWords(it, starts[index], lyricOffsetMs) }
            ?: moved[index].movedTo(starts[index], nextStart, lyricOffsetMs)
    }
    return alignedLyrics(entries, retimed, alignment.timed)
}

/**
 * 整份歌词一起挪 [shiftMs]，自带的逐字时间一个都不改；[shiftMs] 来自 [measureLyricShift]
 *
 * [lyricOffsetMs] 的含义，以及行提前多久亮，和 [applyLyricAlignment] 一样
 */
fun applyLyricShift(entries: List<LyricEntry>, shiftMs: Long, lyricOffsetMs: Long): AlignedLyrics {
    val moved = entries.map { entry -> entry.copy(words = entry.words?.map { it.movedBy(shiftMs) }) }
    val lead = minOf(lyricOffsetMs, lyricOffsetMs + shiftMs).coerceIn(0L, MAX_LEAD_MS)
    val starts = showTimes(entries.map { it.startTimeMs + shiftMs }, moved.map { it.words?.lastOrNull()?.endTimeMs }, lead)
    val retimed = moved.mapIndexed { index, entry ->
        val nextStart = starts.getOrNull(index + 1) ?: maxOf(starts[index], entry.endTimeMs + shiftMs)
        entry.movedTo(starts[index], nextStart, lyricOffsetMs)
    }
    return alignedLyrics(entries, retimed, timed = true)
}

private fun alignedLyrics(entries: List<LyricEntry>, retimed: List<LyricEntry>, timed: Boolean) =
    AlignedLyrics(foldTranslations(retimed, assignLineRoles(entries, timed).translationOf), entries, retimed)

/** 行最多比人声早这么久出现 */
private const val MAX_LEAD_MS = 1_500L

private val AlignedLyricLine.onset: Long get() = startMs.first().toLong()
private val AlignedLyricLine.release: Long get() = endMs.last().toLong()

/**
 * 没对上的行按歌词自带的时间，加上整体偏移
 *
 * 自带逐字时间的歌词，行和字的时间一样准，跟着最近的那行对上的走；从中间断开过的歌词，前后两段才都对得上。
 * 只有行时间时，单独一行可能写错，附近几行都和整体偏移差得远，才说明这里是另一段
 */
private fun shiftOnsets(entries: List<LyricEntry>, placed: Map<Int, AlignedLyricLine>, offsetMs: Int?): List<Long> {
    val known = placed.mapValues { (index, line) -> line.shiftFrom(entries[index]) }
    val shiftAt: (Int) -> Long = { index ->
        if (entries[index].words.isNullOrEmpty()) lineShift(known, index, offsetMs) else wordShift(known, index, offsetMs)
    }
    return entries.mapIndexed { index, entry -> placed[index]?.onset ?: (entry.startTimeMs + shiftAt(index)) }
}

private fun wordShift(known: Map<Int, Long>, index: Int, offsetMs: Int?): Long =
    known.nearest(index, 1).singleOrNull() ?: (offsetMs ?: 0).toLong()

private fun lineShift(known: Map<Int, Long>, index: Int, offsetMs: Int?): Long {
    val song = (offsetMs ?: return 0L).toLong()
    val nearby = known.nearest(index, PASSAGE_LINES).sorted()
    if (nearby.size < PASSAGE_LINES) return song
    return nearby[PASSAGE_LINES / 2].takeIf { abs(it - song) >= MIN_PASSAGE_GAP_MS } ?: song
}

/** 键离 [index] 最近的几个值 */
private fun Map<Int, Long>.nearest(index: Int, count: Int): List<Long> = keys.sortedBy { abs(it - index) }.take(count).map(::getValue)

private const val PASSAGE_LINES = 3

/** 和原生层判断音频剪过一段的门槛相同 */
private const val MIN_PASSAGE_GAP_MS = 2_000L

/** 没有时间戳、又没对上的行（作者、段落名之类），在前后两个对上的行之间均匀分布 */
private fun estimateOnsets(entries: List<LyricEntry>, placed: Map<Int, AlignedLyricLine>): List<Long> {
    val onsets = LongArray(entries.size)
    val songEnd = entries.lastOrNull()?.endTimeMs ?: 0L
    var index = 0
    var from = 0L
    while (index < entries.size) {
        val known = placed[index]
        if (known != null) {
            onsets[index++] = known.onset
            from = known.release
            continue
        }
        val end = (index until entries.size).firstOrNull { it in placed } ?: entries.size
        val to = maxOf(from, placed[end]?.onset ?: songEnd)
        for (line in index until end) onsets[line] = from + (to - from) * (line - index) / (end - index)
        index = end
    }
    return onsets.asList()
}

/** 没对上的行夹在前后两个对上的行之间 */
private fun inOrder(onsets: List<Long>, placed: Map<Int, AlignedLyricLine>): List<Long> {
    val latest = LongArray(onsets.size)
    var nextKnown = Long.MAX_VALUE
    for (index in onsets.indices.reversed()) {
        nextKnown = placed[index]?.onset ?: nextKnown
        latest[index] = minOf(onsets[index], nextKnown)
    }
    var earliest = 0L
    return latest.mapIndexed { index, onset -> (placed[index]?.onset ?: maxOf(onset, earliest)).also { earliest = it } }
}

private fun List<Long>.around(index: Int): LongRange = (getOrNull(index - 1) ?: 0L)..(getOrNull(index + 1) ?: Long.MAX_VALUE)

/** 歌词自带的逐字时间挪到唱的时间上，对不上的去掉；行时间还没有动 */
private fun moveWords(entries: List<LyricEntry>, expected: List<Long>, onsets: List<Long>): List<LyricEntry> =
    entries.mapIndexed { index, entry -> entry.shiftedWords(expected[index] - entry.startTimeMs, onsets.around(index)) }

private fun releases(moved: List<LyricEntry>, placed: Map<Int, AlignedLyricLine>): List<Long?> =
    moved.mapIndexed { index, entry -> placed[index]?.release ?: entry.words?.last()?.endTimeMs }

/** 每一行开始显示的时间，按音频的时间轴；[releases] 是每一行唱完的时间，只按行显示的行不知道 */
private fun showTimes(onsets: List<Long>, releases: List<Long?>, lead: Long): List<Long> {
    var previousStart = 0L
    var previousRelease = 0L
    return onsets.mapIndexed { index, onset ->
        previousStart = maxOf(previousStart, minOf(onset, maxOf(onset - lead, previousRelease)))
        previousRelease = maxOf(previousRelease, releases[index] ?: previousStart)
        previousStart
    }
}

private fun LyricEntry.withWords(line: AlignedLyricLine, showAt: Long, lyricOffsetMs: Long): LyricEntry {
    var from = 0
    val words = line.unitEnds.mapIndexed { index, end ->
        WordTiming(
            startTimeMs = (line.startMs[index] + lyricOffsetMs).coerceAtLeast(0L),
            endTimeMs = (line.endMs[index] + lyricOffsetMs).coerceAtLeast(0L),
            charCount = end - from
        ).also { from = end }
    }
    val start = (showAt + lyricOffsetMs).coerceAtLeast(0L)
    return copy(startTimeMs = start, endTimeMs = maxOf(words.last().endTimeMs, start), words = words)
}

/** 没对上的行自带的逐字时间跟着一起挪；挪完和前后两行的先后对不上（有字不在 [between] 里），就只按行显示。尾音不拖进后一行 */
private fun LyricEntry.shiftedWords(shift: Long, between: LongRange): LyricEntry = copy(
    words = words?.map { it.movedBy(shift) }?.takeIf { it.startWithin(between) }?.map { it.copy(endTimeMs = minOf(it.endTimeMs, between.last)) }
)

private fun List<WordTiming>.startWithin(range: LongRange): Boolean =
    isNotEmpty() && range.holds(first()) && range.holds(last())

private fun LongRange.holds(word: WordTiming): Boolean = word.startTimeMs in this

private fun WordTiming.movedBy(shift: Long) = copy(startTimeMs = startTimeMs + shift, endTimeMs = endTimeMs + shift)

private fun LyricEntry.movedTo(showAt: Long, nextShowAt: Long, lyricOffsetMs: Long): LyricEntry {
    val words = words?.map {
        val moved = it.movedBy(lyricOffsetMs)
        moved.copy(startTimeMs = moved.startTimeMs.coerceAtLeast(0L), endTimeMs = moved.endTimeMs.coerceAtLeast(0L))
    }
    val start = minOf((showAt + lyricOffsetMs).coerceAtLeast(0L), words?.first()?.startTimeMs ?: Long.MAX_VALUE)
    val end = words?.last()?.endTimeMs?.coerceAtLeast(start) ?: (nextShowAt + lyricOffsetMs).coerceAtLeast(0L)
    return copy(startTimeMs = start, endTimeMs = end, words = words)
}

/** 译文并进逐字的那一行，和带逐字时间的歌词文件一样显示；原文没有逐字时间时保持两行，由界面合并 */
private fun foldTranslations(retimed: List<LyricEntry>, translationOf: Map<Int, Int>): List<LyricEntry> {
    val folded = translationOf.filterValues { retimed[it].words != null }
    val textOf = folded.entries.groupBy({ it.value }, { retimed[it.key].text })
    return retimed.mapIndexedNotNull { index, entry ->
        entry.takeIf { index !in folded }?.translatedBy(textOf[index])?.startingWith(translationOf[index]?.let(retimed::get))
    }
}

/** 歌词里已经给了译文的，以它为准 */
private fun LyricEntry.translatedBy(lines: List<String>?): LyricEntry =
    if (lines == null || !translation.isNullOrBlank()) this else copy(translation = lines.joinToString("\n"))

private fun LyricEntry.startingWith(sung: LyricEntry?): LyricEntry =
    if (sung == null) this else copy(startTimeMs = sung.startTimeMs)
