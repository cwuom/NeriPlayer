package moe.ouom.neriplayer.ui.component.lyrics

import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter

private typealias TextConversion = (String) -> String

// 高级歌词直接解析 TTML 和逐字原文，这些文字没有经过歌词列表，要在解析以后单独换
internal fun SyncedLyrics.inScript(converter: ChineseScriptConverter): SyncedLyrics {
    val everyLine = lines.flatMap { listOf(it) + it.accompaniments() }
    val text = converter.forLyrics(everyLine.map { it.sungText() })
    val translation = converter.forLyrics(everyLine.mapNotNull { it.translationText() })
    if (text == null && translation == null) return this
    return copy(lines = lines.map { it.converted(text ?: { it }, translation ?: { it }) })
}

private fun ISyncedLine.accompaniments(): List<ISyncedLine> =
    (this as? KaraokeLine.MainKaraokeLine)?.accompanimentLines.orEmpty()

private fun ISyncedLine.sungText(): String = when (this) {
    is KaraokeLine -> syllables.joinToString("") { it.content }
    is SyncedLine -> content
    else -> ""
}

private fun ISyncedLine.translationText(): String? = when (this) {
    is KaraokeLine -> translation
    is SyncedLine -> translation
    else -> null
}

private fun ISyncedLine.converted(text: TextConversion, translate: TextConversion): ISyncedLine = when (this) {
    is KaraokeLine.MainKaraokeLine -> copy(
        syllables = syllables.converted(text),
        translation = translation?.let(translate),
        accompanimentLines = accompanimentLines?.map { it.converted(text, translate) }
    )
    is KaraokeLine.AccompanimentKaraokeLine -> converted(text, translate)
    is SyncedLine -> copy(content = text(content), translation = translation?.let(translate))
    else -> this
}

private fun KaraokeLine.AccompanimentKaraokeLine.converted(text: TextConversion, translate: TextConversion) =
    copy(syllables = syllables.converted(text), translation = translation?.let(translate))

// 一个词常被拆成几个音节，连起来才选得对字；转换前后长度不变，可以按原来的位置切回去
private fun List<KaraokeSyllable>.converted(text: TextConversion): List<KaraokeSyllable> {
    val line = text(joinToString("") { it.content })
    var start = 0
    return map { syllable ->
        val end = start + syllable.content.length
        syllable.copy(content = line.substring(start, end)).also { start = end }
    }
}
