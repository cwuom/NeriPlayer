package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.CharacterKind
import moe.ouom.neriplayer.lyrics.align.characterKind

class ChineseScriptConverter internal constructor(private val table: ChineseScriptTable) {

    fun forLyrics(texts: List<String>): ((String) -> String)? {
        val lines = texts.flatMapTo(LinkedHashSet()) { it.split('\n') }
        val chinese = lines.filter(::isChinese)
        // 日语歌也有整行都是汉字的句子，不能当成繁体中文；夹在日文里的中文翻译行数和日文差不多
        if (chinese.size * 2 <= lines.count { it.contains(CharacterKind.KANA) }) return null
        val leanings = chinese.map(table::leaning)
        if (leanings.none { it > 0 }) return null
        val mostlySource = leanings.sum() > 0
        return { text -> text.split('\n').joinToString("\n") { convertLine(it, mostlySource) } }
    }

    fun convert(lyrics: List<LyricEntry>): List<LyricEntry> {
        val text = forLyrics(lyrics.map(LyricEntry::text))
        val translation = forLyrics(lyrics.mapNotNull(LyricEntry::translation))
        if (text == null && translation == null) return lyrics
        return lyrics.map { entry ->
            entry.copy(
                text = text?.invoke(entry.text) ?: entry.text,
                translation = entry.translation?.let { translation?.invoke(it) ?: it }
            )
        }
    }

    private fun convertLine(line: String, mostlySource: Boolean): String {
        if (!isChinese(line)) return line
        val leaning = table.leaning(line)
        return if (leaning > 0 || leaning == 0 && mostlySource) table.convert(line) else line
    }
}

private fun isChinese(line: String): Boolean =
    line.contains(CharacterKind.HAN) && !line.contains(CharacterKind.KANA) && line.none { it in '가'..'힣' }

private fun String.contains(kind: CharacterKind): Boolean = any { characterKind(it) == kind }
