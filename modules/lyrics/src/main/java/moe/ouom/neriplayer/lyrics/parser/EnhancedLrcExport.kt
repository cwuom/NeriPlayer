package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/**
 * Serialize the whole original lyric, keeping line-timed rows as ordinary LRC lines.
 *
 * Playback looks up lyrics at position + offset; exported files use the audio timeline, so other players
 * show them at the right moment. The first line tells [parseNeteaseLrc] how to undo that.
 */
fun List<LyricEntry>.toEnhancedLrcText(lyricOffsetMs: Long = 0L): String = buildString {
    if (lyricOffsetMs != 0L) append(EXPORTED_LRC_SHIFT_TAG).append(lyricOffsetMs).append("]\n")
    this@toEnhancedLrcText.forEachIndexed { index, entry ->
        if (index > 0) append('\n')
        append('[').append(lrcTimestamp(entry.startTimeMs, lyricOffsetMs)).append(']')
        val text = entry.text.replace('\r', ' ').replace('\n', ' ')
        if (text.isBlank()) return@forEachIndexed
        if (entry.words.isNullOrEmpty()) append(text) else appendWords(entry.copy(text = text), lyricOffsetMs)
    }
}

private fun StringBuilder.appendWords(line: LyricEntry, offsetMs: Long) {
    var previousEnd: String? = null
    line.forEachTimedWord { word, start, end ->
        val onset = lrcTimestamp(word.startTimeMs, offsetMs)
        if (previousEnd != onset) append('<').append(onset).append('>')
        append(line.text, start, end)
        previousEnd = lrcTimestamp(word.endTimeMs, offsetMs)
        append('<').append(previousEnd).append('>')
    }
}

private fun lrcTimestamp(timeMs: Long, offsetMs: Long): String {
    val time = if (offsetMs < 0L && timeMs > Long.MAX_VALUE + offsetMs) Long.MAX_VALUE
        else if (offsetMs > 0L && timeMs < Long.MIN_VALUE + offsetMs) 0L
        else (timeMs - offsetMs).coerceAtLeast(0L)
    val minutes = time / 60_000L
    val seconds = (time / 1_000L % 60L).toInt()
    val centis = (time / 10L % 100L).toInt()
    return buildString(8) {
        if (minutes < 10L) append('0')
        append(minutes)
        append(':')
        append(('0'.code + seconds / 10).toChar())
        append(('0'.code + seconds % 10).toChar())
        append('.')
        append(('0'.code + centis / 10).toChar())
        append(('0'.code + centis % 10).toChar())
    }
}
