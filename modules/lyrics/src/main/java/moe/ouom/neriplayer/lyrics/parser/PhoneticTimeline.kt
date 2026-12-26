package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 时间戳、SRT、ASS 和 MicroDVD 的时间、带属性的 XML 标签 */
private val TimingMarkRegex = Regex(
    """[\[<]\s*\d{1,3}\s*:\s*\d|\(\s*\d{1,3}\s*:\s*\d{1,2}[.:]\d|\d\s*-->|""" +
        """^Dialogue:|\{\\[A-Za-z]|^\{\d+\}\{\d+\}|<[A-Za-z][^<>]*=\s*["']"""
)

/** KRC、YRC、QRC 的逐字时间，这些格式每行都有；歌词里偶尔也会有 (1,2,3,4) 这样的数拍 */
private val WordTimeRegex = Regex("""[\[<(]\s*\d+\s*,[-\d\s,]*[\]>)]""")
private val LrcTagLineRegex = Regex("""\[[A-Za-z]+:.*]""")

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
    val lines = untimedLines(text)
    if (lines.isEmpty()) return emptyList()
    val sung = original.filter { it.text.isNotBlank() }.withoutLyricCredits()
        .filterNot { isLyricSectionTag(it.text) }.withoutTranslationLines()
    return pairPhoneticLines(sung.map { it.text }, lines).map { (at, line) ->
        LyricEntry(lines[line], sung[at].startTimeMs, sung[at].endTimeMs)
    }
}

private fun untimedLines(text: String): List<String> {
    val lines = text.removePrefix("\uFEFF").lines().map(String::trim)
        .filter(String::isNotEmpty)
    if (isTtmlLyrics(text) || lines.any(TimingMarkRegex::containsMatchIn)) return emptyList()
    if (lines.count(WordTimeRegex::containsMatchIn) * 2 > lines.size) return emptyList()
    return lines.filterNot { LrcTagLineRegex.matches(it) || isLyricSectionTag(it) }.withoutLyricCredits { it }
}

/**
 * 双语歌词把原文和译文写成同一时间的两行，音译只跟着原文
 *
 * 文字不同的是译文。多数同时的行都换了文字时，剩下那几对也是：日文原文偶尔整行都是汉字，单看分不出来；
 * 否则文字相同的是两个人同时唱，都要留着
 */
private fun List<LyricEntry>.withoutTranslationLines(): List<LyricEntry> {
    val groups = groupBy { it.startTimeMs }.values
    val bilingual = isBilingual(groups.filter { it.size > 1 })
    return groups.flatMap { group ->
        val sung = group.firstOrNull { scriptOf(it) == Script.SPELLED } ?: group.first()
        group.filter { it === sung || (!bilingual && scriptOf(it) == scriptOf(sung)) }
    }
}

private fun isBilingual(together: List<List<LyricEntry>>): Boolean =
    together.count { group -> group.any { scriptOf(it) != scriptOf(group.first()) } } * 2 >= together.size

/** 假名和韩文写明了念什么 */
private enum class Script { SPELLED, HAN, OTHER }

private fun scriptOf(entry: LyricEntry): Script = when {
    hasSpelledSounds(entry.text) -> Script.SPELLED
    entry.text.any(::isHan) -> Script.HAN
    else -> Script.OTHER
}
