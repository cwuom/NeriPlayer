package moe.ouom.neriplayer.core.player.lyrics.floating.island

import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.metadata.externalLyricTimeMs
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.calculateLineProgress

internal data class SideIslandLine(
    val text: String = "",
    val entry: LyricEntry? = null,
    val offsetMs: Long = 0L,
    val silenceMs: Long? = null
) {
    /** 间隔很短时收起马上又要展开，不如留着上一句 */
    val isShortPause: Boolean get() = text.isEmpty() && silenceMs != null && silenceMs < MIN_FOLDED_MS

    val wordTimed: Boolean get() = !entry?.words.isNullOrEmpty()

    fun sungCharacters(positionMs: Long): Float {
        val line = entry ?: return ALL_SUNG
        val progress = calculateLineProgress(line, externalLyricTimeMs(positionMs, offsetMs))
        if (progress >= 1f) return ALL_SUNG
        return line.text.length * progress - (line.text.length - line.text.trimStart().length)
    }

    companion object {
        const val ALL_SUNG = Float.MAX_VALUE
        private const val MIN_FOLDED_MS = 3_000L

        fun from(content: FloatingLyricsContent) = SideIslandLine(
            text = content.lyric.orEmpty().trim(),
            entry = content.line,
            offsetMs = content.offsetMs,
            silenceMs = content.silenceMs
        )
    }
}
