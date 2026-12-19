package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.isLyricCreditOrNoticeLine

/** 歌词里哪些行是唱出来的，哪些只是同一时间的译文 */
internal class LyricLineRoles(
    /** 要对齐的行，按原来的下标 */
    val sung: List<Int>,
    /** 译文行的下标 -> 它翻译的那一行 */
    val translationOf: Map<Int, Int>
)

private enum class LineScript { HAN, KANA, LATIN, OTHER }

private const val SECTION_NAMES = "verse|pre-?chorus|post-?chorus|chorus|bridge|intro|outro|hook|refrain|interlude|" +
    "instrumental|break|solo|主歌|副歌|前奏|间奏|間奏|尾奏|サビ|[ABC]メロ"

/** 方括号里可以带演唱者，圆括号里常常是和声歌词，只认单独的段落名 */
private val SectionTagRegex = Regex(
    """[\[【](?:$SECTION_NAMES)(?:[\s\d:：].*)?[]】]|[(（](?:$SECTION_NAMES)[\s\d]*[)）]""",
    RegexOption.IGNORE_CASE
)

/**
 * [timed] 为 false 时行时间是编的，不能靠它认译文
 *
 * 双语歌词把原文和译文写成时间相同的两行，后一行是译文。只要多数这样的行换了文字，
 * 就把每一对都当成原文加译文：日文原文偶尔整行都是汉字，单看这一对分不出来。
 * 有几行的译文会和原文差几秒，配不成对，也要认出来，否则会去音频里找一句没人唱的中文
 */
internal fun assignLineRoles(entries: List<LyricEntry>, timed: Boolean): LyricLineRoles {
    val lyrics = entries.indices.filter { isLyric(entries[it].text) }
    val pairs = if (timed) sameTimePairs(entries, lyrics) else emptyMap()
    val changed = pairs.filter { (line, original) -> scriptOf(entries[line]) != scriptOf(entries[original]) }
    val paired = if (changed.size * 2 >= pairs.size) pairs else changed
    val translations = paired + strayTranslations(entries, lyrics, paired)
    val sung = lyrics.filter { it !in translations && ScriptCount(entries[it].text).readable }
    return LyricLineRoles(sung, translations)
}

private fun isLyric(text: String): Boolean =
    ScriptCount(text).letters > 0 && !isLyricCreditOrNoticeLine(text) && !SectionTagRegex.matches(text.trim())

/** 和前一行同时开始的行 -> 这一组的第一行 */
private fun sameTimePairs(entries: List<LyricEntry>, lyrics: List<Int>): Map<Int, Int> {
    val pairs = LinkedHashMap<Int, Int>()
    lyrics.zipWithNext { previous, line ->
        if (entries[previous].startTimeMs == entries[line].startTimeMs) {
            pairs[line] = pairs[previous] ?: previous
        }
    }
    return pairs
}

/** 日文、英文歌配中文译文时，没有译文的一行后面单独跟着一行中文，是它的译文 */
private fun strayTranslations(entries: List<LyricEntry>, lyrics: List<Int>, paired: Map<Int, Int>): Map<Int, Int> {
    if (!isTranslatedToChinese(entries, paired.keys)) return emptyMap()
    val settled = paired.keys + paired.values
    return lyrics.zipWithNext()
        .filter { (original, line) -> original !in settled && line !in settled }
        .filter { (original, line) -> isHan(entries[line]) && !isHan(entries[original]) }
        .associate { (original, line) -> line to original }
}

private fun isTranslatedToChinese(entries: List<LyricEntry>, translations: Set<Int>): Boolean =
    translations.size >= MIN_TRANSLATED_LINES && translations.count { isHan(entries[it]) } >= translations.size * MOSTLY

private fun isHan(entry: LyricEntry): Boolean = scriptOf(entry) == LineScript.HAN

private const val MIN_TRANSLATED_LINES = 4
private const val MOSTLY = 0.8

private fun scriptOf(entry: LyricEntry): LineScript {
    val count = ScriptCount(entry.text)
    return when {
        count.other * 2 > count.letters -> LineScript.OTHER
        count.kana > 0 -> LineScript.KANA
        // 一个汉字大约相当于半个英文词的长度
        count.han * LETTERS_PER_HAN >= count.word -> LineScript.HAN
        else -> LineScript.LATIN
    }
}

private const val LETTERS_PER_HAN = 2
