package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 时间戳、SRT、ASS 和 MicroDVD 的时间、带属性的 XML 标签 */
private val TimingMarkRegex = Regex(
    """[\[<]\s*\d{1,3}\s*:\s*\d|\(\s*\d{1,3}\s*:\s*\d{1,2}[.:]\d|\d\s*-->|""" +
        """^Dialogue:|\{\\[A-Za-z]|^\{\d+\}\{\d+\}|<[A-Za-z][^<>]*=\s*["']"""
)

/** KRC、YRC、QRC 的逐字时间和 (00:01)，这些格式每行都有；歌词里偶尔也会有 (1,2,3,4) 这样的数拍 */
private val BracketedTimeRegex = Regex("""[\[<(]\s*\d+\s*,[-\d\s,]*[\]>)]|\(\s*\d{1,3}\s*:\s*\d{1,2}\s*\)""")

/** 只认这几个标签，[A: ...] 是分角色的歌词 */
private val LrcTagLineRegex = Regex(
    """\[(?:ti|ar|al|au|by|re|ve|la|length|offset|id|hash|sign|qq|total|language|kana|key|tool|encoding)\s*:.*]""",
    RegexOption.IGNORE_CASE
)

/** 平台给没有音译的行填的占位符 */
private const val EMPTY_LINE_MARK = "//"

/** 解析音译；网上的罗马音常常只有文字，这时借用 [original] 的时间 */
fun parsePhoneticTimeline(text: String, original: List<LyricEntry>): List<LyricEntry> =
    parsePlaybackLyricTimeline(text).ifEmpty { timePlainPhonetic(text, original) }

/** 音译是不是只有文字，要跟着原文取时间；带着时间标记却没解析出来的是别的格式，不能把标记当成音译显示 */
fun isPlainPhonetic(text: String): Boolean = untimedLines(text).isNotEmpty()

/**
 * 只有文字的音译和 [original] 一行配一行，借用原文的时间
 *
 * 不是 [isPlainPhonetic] 的内容、没有原文可以借时返回空列表
 */
fun timePlainPhonetic(text: String, original: List<LyricEntry>): List<LyricEntry> {
    val lines = if (original.isEmpty()) emptyList() else untimedLines(text)
    if (lines.isEmpty()) return emptyList()
    val sung = original.filter { it.text.isNotBlank() }.withoutLyricCredits()
        .filterNot { isLyricSectionTag(it.text) }.withoutTranslationLines()
    return pairPhoneticLines(sung.map { it.text }, lines).map { (at, line) ->
        LyricEntry(lines[line], sung[at].startTimeMs, sung[at].endTimeMs)
    }
}

private fun untimedLines(text: String): List<String> {
    val lines = text.removePrefix("\uFEFF").lines().map(String::trim)
        .filterNot { it.isEmpty() || it == EMPTY_LINE_MARK || LrcTagLineRegex.matches(it) }
    if (isTtmlLyrics(text) || lines.any(TimingMarkRegex::containsMatchIn)) return emptyList()
    if (lines.count(::hasBracketedTime) * 2 > lines.size) return emptyList()
    return lines.filterNot(::isLyricSectionTag).withoutLyricCredits { it }
}

/** 整行只有数字的是数拍 */
private fun hasBracketedTime(line: String): Boolean = line.any(Char::isLetter) && BracketedTimeRegex.containsMatchIn(line)

/**
 * 双语歌词把原文和译文写成同一时间的两行，音译只跟着原文
 *
 * 文字不同的是译文；都写明了念什么的是两个人同时唱，都要留着。
 * 剩下的看整首：多数同时的行都换了文字时，它们也是译文，因为日文原文偶尔整行都是汉字，单看分不出来
 */
private fun List<LyricEntry>.withoutTranslationLines(): List<LyricEntry> {
    val groups = groupBy { it.startTimeMs }.values.map { group -> group.map { it to scriptOf(it) } }
    val together = groups.filter { it.size > 1 }
    val bilingual = together.count(::isMixed) * 2 >= together.size
    return groups.flatMap { sungLines(it, bilingual) }
}

private fun isMixed(group: List<Pair<LyricEntry, Script>>): Boolean = group.any { it.second != group.first().second }

private fun sungLines(group: List<Pair<LyricEntry, Script>>, bilingual: Boolean): List<LyricEntry> {
    val sung = group.firstOrNull { it.second.isSpelled } ?: group.first()
    val together = if (sung.second.isSpelled || !bilingual) group.filter { it.second == sung.second } else listOf(sung)
    return together.map { it.first }
}

/** 假名和韩文写明了念什么 */
private enum class Script(val isSpelled: Boolean) { KANA(true), HANGUL(true), HAN(false), OTHER(false) }

private fun scriptOf(entry: LyricEntry): Script = when {
    entry.text.any { plainKana(it) != null } -> Script.KANA
    entry.text.any(::isHangul) -> Script.HANGUL
    entry.text.any(::isHan) -> Script.HAN
    else -> Script.OTHER
}
