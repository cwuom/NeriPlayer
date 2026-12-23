package moe.ouom.neriplayer.ui.component.lyrics

import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter
import moe.ouom.neriplayer.lyrics.script.convertedTogether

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

private fun List<KaraokeSyllable>.converted(text: TextConversion): List<KaraokeSyllable> =
    zip(map { it.content }.convertedTogether("", text)) { syllable, content -> syllable.copy(content = content) }
