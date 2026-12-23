package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.CharacterKind
import moe.ouom.neriplayer.lyrics.align.characterKind

class ChineseScriptConverter internal constructor(private val table: ChineseScriptTable) {

    /** 每一项是同一时刻显示的文字，原文和译文各占一行 */
    fun forLyrics(texts: List<String>): ((String) -> String)? {
        val moments = texts.distinct().map { it.split('\n') }
        val lines = moments.flatten().distinct()
        val chinese = lines.filter(::isChinese)
        if (isForeignSong(chinese, foreignLines = lines.count(::isForeign))) return null
        val leanings = chinese.map(table::leaning)
        if (leanings.none { it > 0 }) return null
        val mostlySource = leanings.sum() > 0
        val originalsLead = moments.sumOf { originalsLead(it) }
        return { text ->
            val moment = text.split('\n')
            val original = hanOnlyOriginal(moment, originalsLead)
            moment.mapIndexed { index, line -> if (index == original) line else convertLine(line, mostlySource) }.joinToString("\n")
        }
    }

    fun convert(lyrics: List<LyricEntry>): List<LyricEntry> {
        val moments = lyrics.sameTimeRuns()
        val text = forLyrics(moments.map { moment -> moment.joinToString("\n") { it.text } })
        val translation = forLyrics(lyrics.mapNotNull(LyricEntry::translation))
        if (text == null && translation == null) return lyrics
        val texts = moments.flatMap { moment -> moment.map(LyricEntry::text).convertedTogether("\n", text ?: { it }) }
        return lyrics.zip(texts) { entry, shown ->
            entry.copy(text = shown, translation = entry.translation?.let { translation?.invoke(it) ?: it })
        }
    }

    private fun convertLine(line: String, mostlySource: Boolean): String {
        if (!isChinese(line)) return line
        val leaning = table.leaning(line)
        return if (leaning > 0 || leaning == 0 && mostlySource) table.convert(line) else line
    }
}

/** 连起来才选得对字；转换前后长度不变，可以按原来的位置切回去 */
fun List<String>.convertedTogether(separator: String, convert: (String) -> String): List<String> {
    val converted = convert(joinToString(separator))
    var start = 0
    return map { part -> converted.substring(start, start + part.length).also { start += part.length + separator.length } }
}

// “運命”“東京”这样只有汉字的日文，单看分不出是不是中文。歌里夹着译文时，译文的行数和原文差不多，也总会用到日文不写的字
private const val CHINESE_ONLY_CHARACTERS = "你妳您们們这這吗嗎吧呢啊她它什麼很怎"

private fun isForeignSong(hanOnly: List<String>, foreignLines: Int): Boolean = foreignLines > 0 &&
    (hanOnly.size * 2 <= foreignLines || hanOnly.none { line -> line.any { it in CHINESE_ONLY_CHARACTERS } })

/** 大于零表示原文排在译文前面，小于零表示排在后面 */
private fun originalsLead(moment: List<String>): Int =
    (if (isForeign(moment.first())) 1 else 0) - (if (isForeign(moment.last())) 1 else 0)

/** 原文和译文都只有汉字时，照其他句子的先后顺序认出哪一行是原文 */
private fun hanOnlyOriginal(moment: List<String>, originalsLead: Int): Int? = when {
    moment.size < 2 || originalsLead == 0 || moment.any(::isForeign) -> null
    originalsLead > 0 -> 0
    else -> moment.lastIndex
}

private fun List<LyricEntry>.sameTimeRuns(): List<List<LyricEntry>> {
    val runs = ArrayList<MutableList<LyricEntry>>()
    forEach { entry ->
        val run = runs.lastOrNull()?.takeIf { it[0].startTimeMs == entry.startTimeMs }
        if (run == null) runs += mutableListOf(entry) else run += entry
    }
    return runs
}

private fun isForeign(line: String): Boolean = line.any { characterKind(it) == CharacterKind.KANA || it in '가'..'힣' }

private fun isChinese(line: String): Boolean = !isForeign(line) && line.any { characterKind(it) == CharacterKind.HAN }
