package moe.ouom.neriplayer.platform.subsonic.repository

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.convertPlainLyricsToEntries
import org.json.JSONObject

private const val MAX_LYRIC_OFFSET_MS = 86_400_000L
private const val MAX_LYRIC_TIME_MS = 604_800_000L
private const val LAST_LINE_MS = 5000L

/** 原文排在译文和音译前面，同类里带时间的优先；其余保持服务器的顺序 */
internal fun List<JSONObject>.originalLyricsFirst(): List<JSONObject> = sortedWith(
    compareBy({ it.optString("kind").let { kind -> kind.isNotEmpty() && kind != "main" } }, { !it.optBoolean("synced") })
)

internal fun parseStructuredLyrics(track: JSONObject, durationMs: Long): List<LyricEntry> {
    val lines = track.optJSONArray("line").objects()
    if (!track.optBoolean("synced")) {
        val text = lines.joinToString("\n") { it.optString("value") }
        return if (text.isBlank()) emptyList() else convertPlainLyricsToEntries(text, durationMs)
    }
    val offset = track.optLong("offset", 0).coerceIn(-MAX_LYRIC_OFFSET_MS, MAX_LYRIC_OFFSET_MS)
    // 对唱时一行会有多组逐字时间，无法对应到一条时间线，这样的行只按整行显示
    val cues = track.optJSONArray("cueLine").objects().groupBy { it.optInt("index", -1) }
        .mapNotNull { (index, group) -> group.singleOrNull()?.let { index to it } }.toMap()
    val timed = lines.withIndex().filter { (_, line) -> line.optLong("start", -1) >= 0L && line.optString("value").isNotBlank() }
        .map { (index, line) ->
            // 字节位置是按 cueLine 自己的文字算的，和整行不一样时对不上
            val cueLine = cues[index]?.takeIf { it.optString("value", line.optString("value")) == line.optString("value") }
            val words = cueLine?.optJSONArray("cue").objects()
            val start = lyricTime(line, "start", offset)
            val lastStart = maxOf(start, words.lastOrNull()?.let { lyricTime(it, "start", offset) } ?: 0L)
            // 服务器不知道最后一个词唱到什么时候，就把它的开始当作整行的结束，这样的结束时间不能用
            val end = listOfNotNull(cueLine, line).filter { it.has("end") }.map { lyricTime(it, "end", offset) }.firstOrNull { it > lastStart }
            TimedLine(start, lastStart, end, line.optString("value"), words)
        }
        .sortedBy { it.startMs }
    val result = ArrayList<LyricEntry>(timed.size)
    var nextStart: Long? = null
    for (index in timed.indices.reversed()) {
        val line = timed[index]
        if (index < timed.lastIndex && timed[index + 1].startMs > line.startMs) nextStart = timed[index + 1].startMs
        val limit = nextStart ?: durationMs.takeIf { it > line.lastStartMs }
        // 服务器给了结束时间就唱到那时为止，不拖到下一行开始；都不知道时才用估计的长度
        val end = line.endMs?.coerceAtMost(limit ?: Long.MAX_VALUE) ?: limit ?: (line.lastStartMs + LAST_LINE_MS)
        result.add(LyricEntry(line.text, line.startMs, end, wordTimings(line, offset, end)))
    }
    result.reverse()
    return result
}

/** [lastStartMs] 是最后一个词开始的时间；[endMs] 只在服务器给出可用的结束时间时才有 */
private class TimedLine(val startMs: Long, val lastStartMs: Long, val endMs: Long?, val text: String, val cues: List<JSONObject>)

private fun lyricTime(row: JSONObject, key: String, offset: Long): Long =
    (row.optLong(key, 0).coerceIn(0, MAX_LYRIC_TIME_MS) - offset).coerceAtLeast(0)

/**
 * 服务器给的是 UTF-8 字节位置；两个词之间的空格算在前一个词里，没有时间的文字单独成段，亮在前后两个词之间
 *
 * 位置对不上时放弃逐字，不影响整行
 */
private fun wordTimings(line: TimedLine, offset: Long, lineEndMs: Long): List<WordTiming>? {
    val text = line.text
    val cues = line.cues
    if (cues.isEmpty()) return null
    val starts = cues.map { text.charIndexOfByte(it.optInt("byteStart", -1))?.takeIf { index -> index < text.length } ?: return null }
    if (starts.zipWithNext().any { (a, b) -> b <= a }) return null
    val times = cues.map { lyricTime(it, "start", offset) }
    if (times.zipWithNext().any { (a, b) -> b < a }) return null
    val words = ArrayList<WordTiming>(cues.size)
    val untimedStart = starts.first().takeIf { text.substring(0, it).isNotBlank() } ?: 0
    if (untimedStart > 0) words += WordTiming(minOf(line.startMs, times.first()), times.first(), charCount = untimedStart)
    cues.forEachIndexed { index, cue ->
        val from = if (index == 0) untimedStart else starts[index]
        val next = starts.getOrNull(index + 1) ?: text.length
        val nextTime = times.getOrNull(index + 1) ?: lineEndMs
        val end = (if (cue.has("end")) lyricTime(cue, "end", offset) else nextTime).coerceAtLeast(times[index])
        val sungTo = text.cueEnd(cue, next) ?: return null
        if (sungTo <= starts[index]) return null
        val untimed = text.substring(sungTo, next).isNotBlank()
        words += WordTiming(times[index], end, charCount = (if (untimed) sungTo else next) - from)
        if (untimed) words += WordTiming(end, nextTime.coerceAtLeast(end), charCount = next - sungTo)
    }
    return words
}

/** `byteEnd` 指向词的最后一个字节；有的服务器给的是词后面那个字节。没有这个字段时一直算到下一个词，盖住下一个词的位置不可信 */
private fun String.cueEnd(cue: JSONObject, next: Int): Int? {
    if (!cue.has("byteEnd")) return next
    val last = cue.optInt("byteEnd", -1)
    return listOfNotNull(charIndexOfByte(last + 1), charIndexOfByte(last)).firstOrNull { it <= next }
}

/** 正好落在字符边界上才有结果，允许落在末尾 */
private fun String.charIndexOfByte(target: Int): Int? {
    var bytes = 0
    var index = 0
    while (index < length && bytes < target) {
        val point = codePointAt(index)
        bytes += when { point < 0x80 -> 1; point < 0x800 -> 2; point < 0x10000 -> 3; else -> 4 }
        index += Character.charCount(point)
    }
    return index.takeIf { bytes == target }
}
