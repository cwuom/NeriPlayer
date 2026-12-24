package moe.ouom.neriplayer.core.player.lyrics.floating.island

import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.metadata.externalLyricTimeMs
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.calculateLineProgress

internal data class SideIslandLine(
    val text: String = "",
    val entry: LyricEntry? = null,
    val offsetMs: Long = 0L
) {
    val wordTimed: Boolean get() = !entry?.words.isNullOrEmpty()

    fun sungCharacters(positionMs: Long): Float {
        val line = entry ?: return ALL_SUNG
        val progress = calculateLineProgress(line, externalLyricTimeMs(positionMs, offsetMs))
        if (progress >= 1f) return ALL_SUNG
        return line.text.length * progress - (line.text.length - line.text.trimStart().length)
    }

    companion object {
        const val ALL_SUNG = Float.MAX_VALUE

        fun from(content: FloatingLyricsContent): SideIslandLine {
            val entry = content.islandLine
            return SideIslandLine(
                text = (content.lyric.takeUnless { content.skippedPastLine } ?: entry?.text).orEmpty().trim(),
                entry = entry,
                offsetMs = content.offsetMs
            )
        }
    }
}
