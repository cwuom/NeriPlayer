package moe.ouom.neriplayer.lyrics.lyricon

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

internal data class TimedLyricWord(val text: String, val startTimeMs: Long, val endTimeMs: Long)

/** 按每个字的长度切开整行文字，超出这一行的字丢掉 */
internal fun LyricEntry.timedWords(): List<TimedLyricWord> {
    var begin = 0
    return words.orEmpty().mapNotNull { timing ->
        val end = begin + timing.charCount
        if (end > text.length) return@mapNotNull null
        TimedLyricWord(text.substring(begin, end), timing.startTimeMs, timing.endTimeMs).also { begin = end }
    }
}
