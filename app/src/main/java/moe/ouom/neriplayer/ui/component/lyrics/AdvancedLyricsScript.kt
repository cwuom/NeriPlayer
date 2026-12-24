package moe.ouom.neriplayer.ui.component.lyrics

import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter

// 高级歌词直接解析 TTML 和逐字原文，这些文字没有经过歌词列表，要在解析以后单独换
internal fun SyncedLyrics.inScript(converter: ChineseScriptConverter): SyncedLyrics {
    val entries = lines.flatMap { listOf(it) + it.accompaniments() }.map { it.toEntry() }
    val shown = converter.convert(entries)
    if (shown === entries) return this
    val remaining = shown.iterator()
    return copy(lines = lines.map { it.showing(remaining) })
}

private fun ISyncedLine.accompaniments(): List<ISyncedLine> =
    (this as? KaraokeLine.MainKaraokeLine)?.accompanimentLines.orEmpty()

private fun ISyncedLine.toEntry(): LyricEntry = when (this) {
    is KaraokeLine -> LyricEntry(syllables.joinToString("") { it.content }, start.toLong(), end.toLong(), translation = translation)
    is SyncedLine -> LyricEntry(content, start.toLong(), end.toLong(), translation = translation)
    else -> LyricEntry("", start.toLong(), end.toLong())
}

/** [remaining] 和 [inScript] 收集时的顺序一样：主唱一行，接着是它的和声 */
private fun ISyncedLine.showing(remaining: Iterator<LyricEntry>): ISyncedLine {
    val shown = remaining.next()
    return when (this) {
        is KaraokeLine.MainKaraokeLine -> copy(
            syllables = syllables.showing(shown.text),
            translation = shown.translation,
            accompanimentLines = accompanimentLines?.map { it.showing(remaining.next()) }
        )
        is KaraokeLine.AccompanimentKaraokeLine -> showing(shown)
        is SyncedLine -> copy(content = shown.text, translation = shown.translation)
        else -> this
    }
}

private fun KaraokeLine.AccompanimentKaraokeLine.showing(shown: LyricEntry) =
    copy(syllables = syllables.showing(shown.text), translation = shown.translation)

private fun List<KaraokeSyllable>.showing(text: String): List<KaraokeSyllable> {
    var end = 0
    return map { syllable ->
        val start = end
        end += syllable.content.length
        syllable.copy(content = text.substring(start, end))
    }
}
