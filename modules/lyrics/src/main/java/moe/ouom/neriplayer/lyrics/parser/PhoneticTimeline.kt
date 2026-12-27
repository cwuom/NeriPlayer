package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 时间戳、SRT、ASS 和 MicroDVD 的时间、带属性的 XML 标签、KRC 和 YRC 的行时间与逐字时间 */
private val TimingMarkRegex = Regex(
    """[\[<]\s*\d{1,3}\s*:\s*\d|\(\s*\d{1,3}\s*:\s*\d{1,2}[.:]\d|\d\s*-->|""" +
        """^Dialogue:|\{\\[A-Za-z]|^\{\d+\}\{\d+\}|<[A-Za-z][^<>]*=\s*["']|""" +
        """^\[\s*\d+\s*,\s*\d+\s*]|<\s*\d+\s*,[-\d\s,]*>"""
)

/** QRC 跟在每个字后面的时间，还有 (00:01)；歌词里偶尔也会有圆括号里的数字，多数行都带才算是时间 */
private val ParenthesizedTimeRegex = Regex("""\p{L}\(\s*\d+\s*,[-\d\s,]*\)|\(\s*\d{1,3}\s*:\s*\d{1,2}\s*\)""")

/** 只认这几个标签，[A: ...] 是分角色的歌词 */
private val LrcTagLineRegex = Regex(
    """\[(?:ti|ar|al|au|by|re|ver?|la|ly|mu|ma|lr|length|offset|id|hash|sign|qq|total|language|kana|key|tool|encoding)\s*:.*]""",
    RegexOption.IGNORE_CASE
)

/** 音译是不是只有文字，要跟着原文取时间；带着时间标记却没解析出来的是别的格式，不能把标记当成音译显示 */
fun isPlainPhonetic(text: String): Boolean = untimedLines(text).isNotEmpty()

/**
 * 只有文字的音译和 [original] 一行配一行，借用原文的时间
 *
 * 不是 [isPlainPhonetic] 的内容、没有原文可以借时返回空列表
 */
fun timePlainPhonetic(text: String, original: List<LyricEntry>): List<LyricEntry> = pairPlainPhonetic(text, original)
    .map { (at, reading) -> LyricEntry(reading, original[at].startTimeMs, original[at].endTimeMs, borrowsTime = true) }

/** 和 [timePlainPhonetic] 配的一样，给出 [original] 的行号和音译；同一时间有好几行时，只有行号说得清是哪一行 */
fun pairPlainPhonetic(text: String, original: List<LyricEntry>): List<Pair<Int, String>> {
    val lines = if (original.isEmpty()) emptyList() else untimedLines(text)
    if (lines.isEmpty()) return emptyList()
    val sung = original.indices.filter { original[it].text.isNotBlank() }.withoutLyricCredits { original[it].text }
        .filterNot { isLyricSectionTag(original[it].text) }.withoutTranslationLines(original)
    // 占位符也占一行，配好了再去掉，后面的音译才不会提前
    return pairPhoneticLines(sung.map { original[it].text }, lines).filterNot { (_, line) -> isUntranslatedPlaceholderText(lines[line]) }
        .map { (at, line) -> sung[at] to lines[line] }
}

private fun untimedLines(text: String): List<String> {
    val lines = text.removePrefix("\uFEFF").lines().map(String::trim)
        .filterNot { it.isEmpty() || LrcTagLineRegex.matches(it) || isLyricSectionTag(it) }
    if (isTtmlLyrics(text) || lines.any(TimingMarkRegex::containsMatchIn)) return emptyList()
    if (lines.count(ParenthesizedTimeRegex::containsMatchIn) * 2 > lines.size) return emptyList()
    return if (lines.all(::isUntranslatedPlaceholderText)) emptyList() else lines.withoutLyricCredits { it }
}

/**
 * 双语歌词把原文和译文写成同一时间的两行，音译只跟着原文
 *
 * 文字不同的是译文，相同的是两个人同时唱，都要留着。
 * 两行都是汉字时单看分不出来，因为日文原文偶尔整行都是汉字：多数同时的行都换了文字时，第二行也是译文
 */
private fun List<Int>.withoutTranslationLines(original: List<LyricEntry>): List<Int> {
    val groups = groupBy { original[it].startTimeMs }.values.map { group -> group.map { it to scriptOf(original[it]) } }
    val together = groups.filter { it.size > 1 }
    val bilingual = together.count(::isMixed) * 2 >= together.size
    return groups.flatMap { sungLines(it, bilingual) }
}

private fun isMixed(group: List<Pair<Int, Script>>): Boolean = group.any { it.second != group.first().second }

private fun sungLines(group: List<Pair<Int, Script>>, bilingual: Boolean): List<Int> {
    val sung = group.firstOrNull { it.second == Script.SPELLED } ?: group.first()
    val together = if (bilingual && sung.second == Script.HAN) listOf(sung) else group.filter { it.second == sung.second }
    return together.map { it.first }
}

/** 假名和韩文写明了念什么 */
private enum class Script { SPELLED, HAN, OTHER }

private fun scriptOf(entry: LyricEntry): Script = when {
    entry.text.any { plainKana(it) != null || isHangul(it) } -> Script.SPELLED
    entry.text.any(::isHan) -> Script.HAN
    else -> Script.OTHER
}
