package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.CharacterKind
import moe.ouom.neriplayer.lyrics.align.characterKind

class ChineseScriptConverter internal constructor(private val table: ChineseScriptTable) {

    /** 单个字的写法，不看上下文。两边都这样转换时可以用来比较，不能用来显示 */
    internal fun convert(character: Char): Char = table.convert(character)

    /** 每一行转换前后长度不变，逐字时间仍然对得上 */
    fun convert(lyrics: List<LyricEntry>): List<LyricEntry> {
        val opens = lyrics.indices.map { it == 0 || lyrics[it].startTimeMs != lyrics[it - 1].startTimeMs }
        val texts = convertTexts(lyrics.map { it.text }, opens)
        val translations = convertTexts(lyrics.map { it.translation.orEmpty() }, lyrics.map { true })
        val shown = lyrics.mapIndexed { index, entry ->
            entry.copy(text = texts[index], translation = entry.translation?.let { translations[index] })
        }
        return if (shown == lyrics) lyrics else shown
    }

    /** [opens] 表示这一项是不是所在时刻的第一项 */
    private fun convertTexts(texts: List<String>, opens: List<Boolean>): List<String> {
        val lines = texts.mapIndexed { index, text ->
            text.split('\n').mapIndexed { row, line -> ShownLine(line, opensMoment = opens[index] && row == 0) }
        }
        val (first, rest) = lines.flatten().distinct().partition { it.opensMoment }.toList().map(::LyricPart)
        val chinese = first.chinese(beside = rest) + rest.chinese(beside = first)
        val leanings = chinese.associateWith { table.leaning(it.text) }
        val mostlySource = leanings.values.sum() > 0
        val converted = leanings.filterValues { it > 0 || it == 0 && mostlySource }.mapValues { table.convert(it.key.text) }
        return lines.map { shown -> shown.joinToString("\n") { converted[it] ?: it.text } }
    }
}

private data class ShownLine(val text: String, val opensMoment: Boolean)

/** 同一时刻的第一行是一份，后面的行是另一份。原文和译文的先后整首歌都一样，分开判断才认得出只有汉字的日文原文 */
private class LyricPart(lines: List<ShownLine>) {
    private val foreignLines = lines.count { isForeign(it.text) }
    private val hanOnly = lines.filter { isChinese(it.text) }
    private val surelyChinese = hanOnly.filter { line -> line.text.any { it in CHINESE_ONLY_CHARACTERS } }
    private val foreign = foreignLines > 0 && (surelyChinese.isEmpty() || isSparseBeside(foreignLines))

    fun chinese(beside: LyricPart): List<ShownLine> {
        val backingVocals = surelyChinese.isEmpty() && beside.foreign && isSparseBeside(beside.foreignLines)
        return if (foreign || backingVocals) surelyChinese else hanOnly
    }

    private fun isSparseBeside(foreignLines: Int): Boolean = hanOnly.size * 2 <= foreignLines
}

// 日文不写这些字，出现了就一定是中文；“運命”“東京”这样的句子单看分不出来，跟着所在的那一份走
private const val CHINESE_ONLY_CHARACTERS = "你妳您们們这這吗嗎吧呢啊她它什麼很怎"

private fun isForeign(line: String): Boolean = line.any { characterKind(it) == CharacterKind.KANA || it in '가'..'힣' }

private fun isChinese(line: String): Boolean = !isForeign(line) && line.any { characterKind(it) == CharacterKind.HAN }
